package io.github.oinzc.flamecontractor.execution.webview

import android.os.Looper
import android.webkit.CookieManager
import io.github.oinzc.flamecontractor.core.account.WebViewProfileRegistry
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 按 Profile 去重并合并 Cookie 落盘请求的有界异步协调器：
 * - `CookieManager` 仅在 UI/Main 线程解析（满足 AndroidX `Profile.getCookieManager()` 线程约束）；
 * - 实际 `flush()` 在单线程有界后台 IO 队列串行执行，避免双账号并发 `onPageFinished` / 停服时同步卡住主线程；
 * - 同一 Profile 在排队中的多次请求自动合并为一次，正在落盘时新到的请求只追加一次尾随落盘。
 */
internal class ProfileCookieFlushCoalescer<T : Any>(
    private val scope: CoroutineScope,
    private val flushDispatcher: CoroutineDispatcher,
    private val resolveOnMain: suspend (String) -> T?,
    private val performFlush: (String, T) -> Unit,
) {
    private val lock = Any()
    private val pending = LinkedHashMap<String, T?>()
    private val pendingWaiters = LinkedHashMap<String, MutableList<CompletableDeferred<Unit>>>()
    private var drainJob: Job? = null

    fun enqueue(
        profileName: String,
        preResolved: T? = null,
    ): CompletableDeferred<Unit> {
        val key = profileName.trim().ifEmpty { WebViewProfileRegistry.DEFAULT_PROFILE_NAME }
        val waiter = CompletableDeferred<Unit>()
        synchronized(lock) {
            val existing = pending[key]
            pending[key] = preResolved ?: existing
            pendingWaiters.getOrPut(key) { ArrayList(2) }.add(waiter)
            if (drainJob?.isActive != true) {
                drainJob = scope.launch(flushDispatcher) {
                    drainLoop()
                }
            }
        }
        return waiter
    }

    private suspend fun drainLoop() {
        while (true) {
            val next = synchronized(lock) {
                val iter = pending.entries.iterator()
                if (!iter.hasNext()) {
                    drainJob = null
                    null
                } else {
                    val entry = iter.next()
                    val key = entry.key
                    val preResolved = entry.value
                    iter.remove()
                    val waiters = pendingWaiters.remove(key).orEmpty()
                    Triple(key, preResolved, waiters)
                }
            } ?: return

            val (profileName, preResolved, waiters) = next
            try {
                val manager = preResolved ?: runCatching { resolveOnMain(profileName) }.getOrNull()
                if (manager != null) {
                    runCatching { performFlush(profileName, manager) }
                }
            } catch (ce: CancellationException) {
                waiters.forEach { it.complete(Unit) }
                throw ce
            } catch (_: Throwable) {
            } finally {
                waiters.forEach { it.complete(Unit) }
            }
        }
    }
}

object CookieFlushCoordinator {

    private const val DEFAULT_FLUSH_TIMEOUT_MS = 1_500L

    private val flushDispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "flame-cookie-flush").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val flushScope = CoroutineScope(SupervisorJob() + flushDispatcher)

    private val coalescer = ProfileCookieFlushCoalescer<CookieManager>(
        scope = flushScope,
        flushDispatcher = flushDispatcher,
        resolveOnMain = { profileName ->
            withContext(Dispatchers.Main.immediate) {
                runCatching { WebViewProfileRegistry.cookieManagerForProfileName(profileName) }.getOrNull()
            }
        },
        performFlush = { _, manager ->
            manager.flush()
        },
    )

    fun requestFlush(
        profileName: String,
        preResolvedCookieManager: CookieManager? = null,
    ) {
        val resolved = preResolvedCookieManager ?: tryResolveIfOnMainThread(profileName)
        coalescer.enqueue(profileName = profileName, preResolved = resolved)
    }

    fun requestFlushForAccount(
        accountId: String,
        preResolvedCookieManager: CookieManager? = null,
    ) {
        requestFlush(
            profileName = WebViewProfileRegistry.profileNameForAccount(accountId),
            preResolvedCookieManager = preResolvedCookieManager,
        )
    }

    fun requestFlushProfiles(profileNames: Collection<String>) {
        if (profileNames.isEmpty()) return
        val unique = LinkedHashSet<String>(profileNames.size)
        for (raw in profileNames) {
            unique.add(raw.trim().ifEmpty { WebViewProfileRegistry.DEFAULT_PROFILE_NAME })
        }
        for (profile in unique) {
            requestFlush(profile)
        }
    }

    suspend fun flushNow(
        profileName: String,
        preResolvedCookieManager: CookieManager? = null,
        timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS,
    ): Boolean {
        val resolved = preResolvedCookieManager ?: tryResolveIfOnMainThread(profileName)
        val deferred = coalescer.enqueue(profileName = profileName, preResolved = resolved)
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            deferred.await()
            true
        } ?: false
    }

    suspend fun flushAccountNow(
        accountId: String,
        preResolvedCookieManager: CookieManager? = null,
        timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS,
    ): Boolean = flushNow(
        profileName = WebViewProfileRegistry.profileNameForAccount(accountId),
        preResolvedCookieManager = preResolvedCookieManager,
        timeoutMs = timeoutMs,
    )

    private fun tryResolveIfOnMainThread(profileName: String): CookieManager? {
        return try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                WebViewProfileRegistry.cookieManagerForProfileName(profileName)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
