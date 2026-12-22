package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry
import io.github.oinzc.flamecontractor.core.update.AppUpdatePreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 进程内 WebView 执行互斥锁（按 WebView Profile 隔离，同时保留全局排他能力）：
 * - 当设备 WebView 支持 `MULTI_PROFILE` 时，按 `WebViewProfileRegistry.profileNameForAccount(accountId)` 分锁，
 *   不同账号的扫码登录、续火发送与会话扫描互不阻塞；同一账号内严格互斥；
 * - 当设备不支持 `MULTI_PROFILE` 时，退化为统一 `GLOBAL_SCOPE` 单锁，防止并发抢占共享 CookieManager / WebStorage；
 * - `GLOBAL_SCOPE`（如冷启动崩溃恢复）与所有具体 scope 严格排他：持有全局锁期间阻塞全部 scope，
 *   任意 scope 活跃期间拒绝获取全局锁。
 */
object ExecutionMutex {

    const val GLOBAL_SCOPE: String = "__global__"
    const val INSTALL_HANDOFF_MESSAGE = "正在安装应用更新，请稍后再试"
    private const val INSTALL_HANDOFF_TTL_MS = 120_000L

    class SessionToken internal constructor(
        val owner: String,
        val scopeKey: String = GLOBAL_SCOPE,
    ) {
        internal var released: Boolean = false
    }

    private val stateLock = Any()
    private var globalToken: SessionToken? = null
    private val scopedTokens = LinkedHashMap<String, SessionToken>()
    private val waiters = ArrayList<CompletableDeferred<Unit>>()
    private var handoffStore: AppUpdatePreferencesStore? = null
    private var installHandoffUntilEpochMs = 0L
    private var activeDispatches = 0
    private var installSessionAliveCheck: ((Int) -> Boolean)? = null
    private var installSessionAbandon: ((Int) -> Unit)? = null

    internal fun attachInstallHandoffStore(
        store: AppUpdatePreferencesStore,
        isSessionAlive: ((Int) -> Boolean)? = null,
        abandonSession: ((Int) -> Unit)? = null,
    ) = synchronized(stateLock) {
        handoffStore = store
        installHandoffUntilEpochMs = store.preferences.value.installHandoffUntilEpochMs
        installSessionAliveCheck = isSessionAlive
        installSessionAbandon = abandonSession
    }

    fun armInstallHandoffIfIdle(
        owner: String,
        ttlMs: Long = INSTALL_HANDOFF_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
        canArm: () -> Boolean = { true },
    ): Boolean = synchronized(stateLock) {
        // Keep the alarm check inside the same global exclusion used to admit executions.
        if (activeDispatches != 0 || !canAcquireLocked(GLOBAL_SCOPE, nowMs = nowMs)) return false
        val token = allocateTokenLocked(owner, GLOBAL_SCOPE)
        try {
            if (!canArm()) return false
            val until = nowMs + ttlMs.coerceIn(1L, INSTALL_HANDOFF_TTL_MS)
            handoffStore?.setInstallHandoffUntil(until)
            installHandoffUntilEpochMs = until
            true
        } finally {
            globalToken = null
            token.released = true
        }
    }

    fun isInstallHandoffActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        installHandoffRemainingMs(nowMs) > 0L

    fun installHandoffRemainingMs(nowMs: Long = System.currentTimeMillis()): Long = synchronized(stateLock) {
        val ttlRemaining = (installHandoffUntilEpochMs - nowMs).takeIf { it in 1L..INSTALL_HANDOFF_TTL_MS } ?: 0L
        val sessionId = handoffStore?.preferences?.value?.installSessionId ?: return@synchronized ttlRemaining
        if (ttlRemaining > 0L) return@synchronized ttlRemaining
        // TTL 到期后若已提交的 PackageInstaller Session 仍存活（用户停留在确认页超过 2 分钟），
        // 必须先尝试撤销并确认该 Session 确实不再存活后才允许放行发送，防止换包中断在途续火。
        runCatching { installSessionAbandon?.invoke(sessionId) }
        val stillAlive = runCatching { installSessionAliveCheck?.invoke(sessionId) ?: false }.getOrDefault(false)
        if (stillAlive) {
            return@synchronized 30_000L
        }
        handoffStore?.setInstallHandoffUntil(0L)
        installHandoffUntilEpochMs = 0L
        0L
    }

    fun clearInstallHandoff(): Boolean {
        val signals = synchronized(stateLock) {
            if (installHandoffUntilEpochMs == 0L) return false
            handoffStore?.setInstallHandoffUntil(0L)
            installHandoffUntilEpochMs = 0L
            ArrayList(waiters).also { waiters.clear() }
        }
        signals.forEach { it.complete(Unit) }
        return true
    }

    /** Reserve entry before schedule evaluation or SQL claims that precede the account lock. */
    internal fun tryEnterExecutionDispatch(): Boolean = synchronized(stateLock) {
        if (isInstallHandoffActive()) return false
        activeDispatches++
        true
    }

    internal fun leaveExecutionDispatch() = synchronized(stateLock) {
        if (activeDispatches > 0) activeDispatches--
    }

    internal fun activeDispatchCount(): Int = synchronized(stateLock) { activeDispatches }

    fun activeScopedKeys(): Set<String> = synchronized(stateLock) { scopedTokens.keys.toSet() }

    fun hasActiveDispatchOrLock(): Boolean = synchronized(stateLock) {
        activeDispatches > 0 || globalToken != null || scopedTokens.isNotEmpty()
    }

    fun scopeKeyForAccount(
        accountId: String,
        multiProfileSupported: Boolean = WebViewProfileRegistry.isMultiProfileSupported(),
    ): String {
        if (!multiProfileSupported) return GLOBAL_SCOPE
        return WebViewProfileRegistry.profileNameForAccount(accountId)
    }

    fun isAccountDeletionAllowed(
        accountId: String,
        multiProfileSupported: Boolean = WebViewProfileRegistry.isMultiProfileSupported(),
    ): Boolean = synchronized(stateLock) {
        canDeleteAccountLocked(scopeKeyForAccount(accountId, multiProfileSupported))
    }

    /** Hold this token until account and Profile cleanup both finish. */
    fun tryAcquireAccountDeletionLock(
        accountId: String,
        owner: String,
        multiProfileSupported: Boolean = WebViewProfileRegistry.isMultiProfileSupported(),
    ): SessionToken? = synchronized(stateLock) {
        val scope = scopeKeyForAccount(accountId, multiProfileSupported)
        if (!canDeleteAccountLocked(scope)) return null
        allocateTokenLocked(owner, scope)
    }

    fun isAnyLocked(): Boolean = isLocked(null)

    /**
     * 查询锁占用状态：
     * - `scopeKey == null`：是否存在任意活跃锁（全局或任意账号 scope）；
     * - `scopeKey == GLOBAL_SCOPE`：全局锁是否不可立即获取（全局锁或任意 scope 已占用）；
     * - 具体 `scopeKey`：该 scope 是否被全局锁或同 scope 占用。
     */
    fun isLocked(scopeKey: String? = null): Boolean = synchronized(stateLock) {
        if (scopeKey == null) {
            globalToken != null || scopedTokens.isNotEmpty()
        } else {
            val normalized = normalizeScopeKey(scopeKey)
            if (normalized == GLOBAL_SCOPE) {
                globalToken != null || scopedTokens.isNotEmpty()
            } else {
                globalToken != null || scopedTokens.containsKey(normalized)
            }
        }
    }

    fun currentOwner(scopeKey: String? = null): String? = synchronized(stateLock) {
        if (scopeKey == null) {
            globalToken?.owner ?: scopedTokens.values.firstOrNull()?.owner
        } else {
            val normalized = normalizeScopeKey(scopeKey)
            if (normalized == GLOBAL_SCOPE) {
                globalToken?.owner
            } else {
                globalToken?.owner ?: scopedTokens[normalized]?.owner
            }
        }
    }

    fun tryAcquireGlobalSession(owner: String): SessionToken? =
        tryAcquireSession(owner = owner, scopeKey = GLOBAL_SCOPE)

    internal suspend fun <T> withColdStartRecoveryLock(owner: String, block: suspend () -> T): T {
        val token = checkNotNull(acquireSession(owner, timeoutMs = 5_000L, allowDuringInstallHandoff = true)) {
            "Cold-start recovery could not acquire the global execution lock"
        }
        try {
            return block()
        } finally {
            releaseSession(token)
        }
    }

    fun tryAcquireSession(
        owner: String,
        scopeKey: String = GLOBAL_SCOPE,
    ): SessionToken? {
        val normalizedScope = normalizeScopeKey(scopeKey)
        return synchronized(stateLock) {
            if (!canAcquireLocked(normalizedScope)) {
                return@synchronized null
            }
            allocateTokenLocked(owner = owner, normalizedScope = normalizedScope)
        }
    }

    suspend fun acquireSession(
        owner: String,
        timeoutMs: Long = 10_000L,
        scopeKey: String = GLOBAL_SCOPE,
        allowDuringInstallHandoff: Boolean = false,
    ): SessionToken? {
        val normalizedScope = normalizeScopeKey(scopeKey)
        synchronized(stateLock) {
            if (canAcquireLocked(normalizedScope, allowDuringInstallHandoff)) {
                return allocateTokenLocked(owner, normalizedScope)
            }
        }
        if (timeoutMs <= 0L) return null

        var acquired: SessionToken? = null
        try {
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    var waiter: CompletableDeferred<Unit>? = null
                    var handoffRemaining = 0L
                    val token = synchronized(stateLock) {
                        if (canAcquireLocked(normalizedScope, allowDuringInstallHandoff)) {
                            allocateTokenLocked(owner = owner, normalizedScope = normalizedScope)
                        } else {
                            waiter = CompletableDeferred<Unit>().also { waiters.add(it) }
                            handoffRemaining = installHandoffRemainingMs()
                            null
                        }
                    }
                    if (token != null) {
                        acquired = token
                        return@withTimeoutOrNull
                    }
                    val signal = waiter ?: continue
                    try {
                        awaitAvailability(signal, handoffRemaining)
                    } finally {
                        synchronized(stateLock) {
                            waiters.remove(signal)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            acquired?.let {
                releaseSession(it)
                acquired = null
            }
            throw ce
        }
        return acquired
    }

    fun releaseSession(token: SessionToken?) {
        if (token == null) return
        val toNotify: List<CompletableDeferred<Unit>> = synchronized(stateLock) {
            if (token.released) return
            var removed = false
            if (token.scopeKey == GLOBAL_SCOPE) {
                if (globalToken === token) {
                    globalToken = null
                    removed = true
                }
            } else {
                if (scopedTokens[token.scopeKey] === token) {
                    scopedTokens.remove(token.scopeKey)
                    removed = true
                }
            }
            token.released = true
            if (!removed || waiters.isEmpty()) {
                emptyList()
            } else {
                ArrayList(waiters).also { waiters.clear() }
            }
        }
        for (waiter in toNotify) {
            waiter.complete(Unit)
        }
    }

    suspend fun <T> withLock(
        owner: String,
        scopeKey: String = GLOBAL_SCOPE,
        block: suspend () -> T,
    ): T {
        val normalizedScope = normalizeScopeKey(scopeKey)
        val token = acquireIndefinitely(owner = owner, normalizedScope = normalizedScope)
        try {
            return block()
        } finally {
            releaseSession(token)
        }
    }

    suspend fun <T> tryWithLock(
        owner: String,
        timeoutMs: Long,
        scopeKey: String = GLOBAL_SCOPE,
        block: suspend () -> T,
    ): T? {
        val token = acquireSession(
            owner = owner,
            timeoutMs = timeoutMs,
            scopeKey = scopeKey,
        ) ?: return null
        try {
            return block()
        } finally {
            releaseSession(token)
        }
    }

    private suspend fun acquireIndefinitely(
        owner: String,
        normalizedScope: String,
    ): SessionToken {
        while (true) {
            var waiter: CompletableDeferred<Unit>? = null
            var handoffRemaining = 0L
            val token = synchronized(stateLock) {
                if (canAcquireLocked(normalizedScope)) {
                    allocateTokenLocked(owner = owner, normalizedScope = normalizedScope)
                } else {
                    waiter = CompletableDeferred<Unit>().also { waiters.add(it) }
                    handoffRemaining = installHandoffRemainingMs()
                    null
                }
            }
            if (token != null) return token
            val signal = waiter ?: continue
            try {
                awaitAvailability(signal, handoffRemaining)
            } finally {
                synchronized(stateLock) {
                    waiters.remove(signal)
                }
            }
        }
    }

    private suspend fun awaitAvailability(signal: CompletableDeferred<Unit>, handoffRemainingMs: Long) {
        if (handoffRemainingMs > 0L) withTimeoutOrNull(handoffRemainingMs) { signal.await() }
        else signal.await()
    }

    private fun normalizeScopeKey(scopeKey: String): String =
        scopeKey.trim().ifEmpty { GLOBAL_SCOPE }

    private fun canAcquireLocked(
        normalizedScope: String,
        allowDuringInstallHandoff: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (globalToken != null || (!allowDuringInstallHandoff && isInstallHandoffActive(nowMs))) return false
        if (normalizedScope == GLOBAL_SCOPE) {
            return scopedTokens.isEmpty()
        }
        return !scopedTokens.containsKey(normalizedScope)
    }

    private fun canDeleteAccountLocked(scope: String): Boolean =
        (scope != GLOBAL_SCOPE || activeDispatches == 0) && canAcquireLocked(scope)

    private fun allocateTokenLocked(
        owner: String,
        normalizedScope: String,
    ): SessionToken {
        val token = SessionToken(owner = owner, scopeKey = normalizedScope)
        if (normalizedScope == GLOBAL_SCOPE) {
            globalToken = token
        } else {
            scopedTokens[normalizedScope] = token
        }
        return token
    }
}
