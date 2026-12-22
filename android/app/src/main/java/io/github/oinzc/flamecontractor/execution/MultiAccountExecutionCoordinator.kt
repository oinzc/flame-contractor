package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CoordinatorConfig(
    val maxConcurrency: Int = 2,
    val maxAutomaticConcurrency: Int = 1,
    val urgentScheduleDeadlineWindowMs: Long = 5 * 60_000L,
    val coldStartStaggerMs: Long = 800L,
    val secondSlotMinHeadroomBytes: Long = 256L * 1024L * 1024L,
    val rendererCrashCooldownMs: Long = 180_000L,
) {
    init {
        require(maxAutomaticConcurrency >= 0)
        require(urgentScheduleDeadlineWindowMs >= 0L)
        require(coldStartStaggerMs >= 0L)
        require(secondSlotMinHeadroomBytes >= 0L)
        require(rendererCrashCooldownMs >= 0L)
    }
}

data class CapacitySignals(
    val multiProfileSupported: Boolean = true,
    val isLowRamDevice: Boolean = false,
    val lowMemory: Boolean = false,
    val availMemBytes: Long = -1L,
    val thresholdBytes: Long = -1L,
)

data class EffectiveCapacity(val limit: Int, val degradedReason: QueueReason? = null)

data class CoordinatorRequest<T : Any>(
    val requestId: String,
    val accountId: String,
    val kind: ExecutionCommandKind,
    val payload: T,
    val targetId: String? = null,
    val dedupKey: String = kind.name + ":" + targetId.orEmpty(),
    val selfUid: String? = null,
    val windowEndEpochMs: Long? = null,
    val enqueuedAtEpochMs: Long = System.currentTimeMillis(),
    val queuedBusinessDate: String? = null,
    val label: String = kind.defaultLabel,
)

sealed interface EnqueueOutcome {
    data object ENQUEUED : EnqueueOutcome
    data class DEDUPLICATED(val existingRequestId: String, val isRunning: Boolean) : EnqueueOutcome
    data object REJECTED_STALE : EnqueueOutcome
    data object REJECTED_NO_MULTI_PROFILE : EnqueueOutcome
    data object REJECTED_CLOSED : EnqueueOutcome
}

sealed interface CancelQueuedOutcome<out T : Any> {
    data class CANCELLED<T : Any>(val request: CoordinatorRequest<T>) : CancelQueuedOutcome<T>
    data object ALREADY_RUNNING : CancelQueuedOutcome<Nothing>
    data object NOT_FOUND : CancelQueuedOutcome<Nothing>
}

data class DispatchedRun<T : Any>(
    val request: CoordinatorRequest<T>,
    val generation: Long,
    val webViewColdStartDelayMs: Long,
    val startedAtElapsedMs: Long,
    val startedAtEpochMs: Long,
) {
    fun toSummary() = ActiveRunSummary(
        requestId = request.requestId,
        accountId = request.accountId,
        kind = request.kind,
        label = request.label,
        startedAtEpochMs = startedAtEpochMs,
    )
}

private fun monotonicMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

/**
 * Shared capacity and wake-ups, independent of a foreground service instance.
 * Activity and Service must use the same registry and reserve before creating a WebView.
 */
class ProcessWebViewSlotRegistry(
    val config: CoordinatorConfig = CoordinatorConfig(),
    internal val elapsedMs: () -> Long = ::monotonicMs,
) {
    companion object {
        val shared = ProcessWebViewSlotRegistry()
        private const val RECENT_STALE_REQUEST_LIMIT = 1024
    }

    internal val lock = Any()
    internal val activeOffscreen = linkedMapOf<String, DispatchedRun<*>>()
    internal val activeLogins = linkedMapOf<String, String>()
    private val waitingLogins = linkedMapOf<String, String>()
    private val staleRequestIds = linkedSetOf<String>()
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()
    internal val waitingLoginCount: Int get() = waitingLogins.size
    internal var runGeneration = 0L
    private var lastColdStartReservationMs: Long? = null
    private var lastRendererCrashMs: Long? = null

    fun effectiveCapacity(signals: CapacitySignals, nowElapsedMs: Long = elapsedMs()): EffectiveCapacity =
        synchronized(lock) {
            when {
                !signals.multiProfileSupported -> EffectiveCapacity(1, QueueReason.NO_MULTI_PROFILE)
                signals.isLowRamDevice || signals.lowMemory ||
                    (signals.availMemBytes >= 0L && signals.thresholdBytes >= 0L &&
                        signals.availMemBytes - signals.thresholdBytes < config.secondSlotMinHeadroomBytes) ->
                    EffectiveCapacity(1, QueueReason.LOW_MEMORY)
                rendererCooldownRemainingMs(nowElapsedMs) > 0L -> EffectiveCapacity(1, QueueReason.RENDERER_COOLDOWN)
                else -> EffectiveCapacity(config.maxConcurrency.coerceAtLeast(1))
            }
        }

    fun rendererCooldownRemainingMs(nowElapsedMs: Long = elapsedMs()): Long = synchronized(lock) {
        val crash = lastRendererCrashMs ?: return 0L
        (config.rendererCrashCooldownMs - (nowElapsedMs - crash).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    fun registerLoginWaiter(waiterId: String, accountId: String): Boolean {
        synchronized(lock) {
            activeLogins[waiterId]?.let { return it == accountId }
            waitingLogins[waiterId]?.let { return it == accountId }
            waitingLogins[waiterId] = accountId
        }
        notifyChange()
        return true
    }

    /**
     * The optional callback tries the Profile token synchronously. A failed acquisition leaves
     * the waiter queued and consumes no capacity. Pass the same lock predicate on both sides.
     */
    fun tryClaimLoginSlot(
        waiterId: String,
        accountId: String,
        signals: CapacitySignals,
        isAccountLoginLocked: (String) -> Boolean = { false },
        onBeforeAcquireToken: () -> Boolean = { true },
    ): Boolean {
        synchronized(lock) {
            activeLogins[waiterId]?.let { return it == accountId }
            if (waitingLogins[waiterId] != accountId) return false
            val freeSlots = freeSlots(effectiveCapacity(signals))
            if (freeSlots <= 0) return false
            if (waiterId !in eligibleLoginWaiterIds(signals, isAccountLoginLocked).take(freeSlots)) return false
            if (!onBeforeAcquireToken()) return false
            waitingLogins.remove(waiterId)
            activeLogins[waiterId] = accountId
        }
        notifyChange()
        return true
    }

    fun releaseLoginSlot(waiterId: String): Boolean {
        synchronized(lock) {
            if (activeLogins.remove(waiterId) == null) return false
        }
        notifyChange()
        return true
    }

    fun cancelLoginWaiter(waiterId: String): Boolean {
        synchronized(lock) {
            if (waitingLogins.remove(waiterId) == null) return false
        }
        notifyChange()
        return true
    }

    fun recordRenderProcessGone(nowElapsedMs: Long = elapsedMs()) {
        synchronized(lock) {
            lastRendererCrashMs = maxOf(lastRendererCrashMs ?: nowElapsedMs, nowElapsedMs)
        }
        notifyChange()
    }

    internal fun freeSlots(capacity: EffectiveCapacity): Int =
        capacity.limit - activeOffscreen.size - activeLogins.size

    internal fun eligibleLoginWaiterIds(
        signals: CapacitySignals,
        isAccountLoginLocked: (String) -> Boolean,
    ): List<String> {
        val eligibleAccounts = hashSetOf<String>()
        return waitingLogins.mapNotNull { (waiter, account) ->
            waiter.takeIf {
                supportsAccount(account, signals) && account !in activeOffscreen &&
                    account !in activeLogins.values && !isAccountLoginLocked(account) &&
                    eligibleAccounts.add(account)
            }
        }
    }

    internal fun reserveColdStartDelayMs(nowElapsedMs: Long): Long {
        val previous = lastColdStartReservationMs
        val reserved = if (previous == null) nowElapsedMs else maxOf(nowElapsedMs, previous + config.coldStartStaggerMs)
        lastColdStartReservationMs = reserved
        return reserved - nowElapsedMs
    }

    internal fun isStale(requestId: String): Boolean = requestId in staleRequestIds

    internal fun rememberStale(requestId: String) {
        staleRequestIds.add(requestId)
        if (staleRequestIds.size > RECENT_STALE_REQUEST_LIMIT) staleRequestIds.remove(staleRequestIds.first())
    }

    internal fun notifyChange() {
        _changes.update { it + 1L }
    }
}

private fun supportsAccount(accountId: String, signals: CapacitySignals): Boolean =
    signals.multiProfileSupported || accountId == DEFAULT_ACCOUNT_ID

/**
 * The registry monitor serializes queue ownership, Profile token attempts and physical slot
 * reservations. External callbacks run synchronously and must not re-enter the registry.
 */
class MultiAccountExecutionCoordinator<T : Any>(
    val slotRegistry: ProcessWebViewSlotRegistry,
    private val wallMs: () -> Long = System::currentTimeMillis,
    initialCapacitySignals: CapacitySignals = CapacitySignals(),
    private val isRequestStaleOrRejected: (String) -> Boolean = ExecutionRuntimeBus::isRequestStaleOrRejected,
    private val acknowledgeRequest: (String) -> Boolean = ExecutionRuntimeBus::acknowledgeRequest,
) {
    constructor(
        config: CoordinatorConfig = CoordinatorConfig(),
        elapsedMs: () -> Long = ::monotonicMs,
        wallMs: () -> Long = System::currentTimeMillis,
        initialCapacitySignals: CapacitySignals = CapacitySignals(),
    ) : this(ProcessWebViewSlotRegistry(config, elapsedMs), wallMs, initialCapacitySignals)

    private data class QueuedRequest<T : Any>(val request: CoordinatorRequest<T>, val sequence: Long)

    private val config = slotRegistry.config
    private val lock = slotRegistry.lock
    private val queues = linkedMapOf<String, ArrayDeque<QueuedRequest<T>>>()
    private val running = linkedMapOf<String, DispatchedRun<T>>()
    private var capacitySignals = initialCapacitySignals
    private var closed = false
    private var generation = 0L

    fun enqueue(request: CoordinatorRequest<T>, signals: CapacitySignals? = null): EnqueueOutcome = synchronized(lock) {
        if (signals != null) capacitySignals = signals
        if (closed) return EnqueueOutcome.REJECTED_CLOSED
        if (slotRegistry.isStale(request.requestId) || isRequestStaleOrRejected(request.requestId)) {
            return EnqueueOutcome.REJECTED_STALE
        }
        if (!supportsAccount(request.accountId, capacitySignals)) return EnqueueOutcome.REJECTED_NO_MULTI_PROFILE
        val processActive = slotRegistry.activeOffscreen[request.accountId]?.request
        if (processActive != null && processActive.requestId == request.requestId) {
            return EnqueueOutcome.DEDUPLICATED(processActive.requestId, true)
        }
        val active = running[request.accountId]?.request
        if (active != null && (active.dedupKey == request.dedupKey || active.requestId == request.requestId)) {
            return EnqueueOutcome.DEDUPLICATED(active.requestId, true)
        }
        val duplicate = queues[request.accountId]?.firstOrNull {
            it.request.dedupKey == request.dedupKey || it.request.requestId == request.requestId
        }
        if (duplicate != null) return EnqueueOutcome.DEDUPLICATED(duplicate.request.requestId, false)
        if (!acknowledgeRequest(request.requestId)) return EnqueueOutcome.REJECTED_STALE
        queues.getOrPut(request.accountId) { ArrayDeque() }.addLast(QueuedRequest(request, ++generation))
        EnqueueOutcome.ENQUEUED
    }

    fun cancelQueued(requestId: String): CancelQueuedOutcome<T> = synchronized(lock) {
        if (slotRegistry.activeOffscreen.values.any { it.request.requestId == requestId }) {
            return CancelQueuedOutcome.ALREADY_RUNNING
        }
        slotRegistry.rememberStale(requestId)
        val iterator = queues.iterator()
        while (iterator.hasNext()) {
            val (_, queue) = iterator.next()
            val index = queue.indexOfFirst { it.request.requestId == requestId }
            if (index < 0) continue
            val item = queue.removeAt(index)
            if (queue.isEmpty()) iterator.remove()
            generation++
            return CancelQueuedOutcome.CANCELLED(item.request)
        }
        CancelQueuedOutcome.NOT_FOUND
    }

    /**
     * The service can acquire and retain its Profile token inside the callback. On failure
     * the head stays in place and the next eligible account gets a chance.
     */
    fun tryDispatchNext(
        signals: CapacitySignals,
        isAccountLoginLocked: (String) -> Boolean = { false },
        onBeforeAcquireToken: (CoordinatorRequest<T>) -> Boolean = { true },
    ): DispatchedRun<T>? {
        val run = synchronized(lock) {
            capacitySignals = signals
            if (closed) return null
            val capacity = slotRegistry.effectiveCapacity(signals)
            val freeSlots = slotRegistry.freeSlots(capacity)
            if (freeSlots <= 0 || freeSlots <= slotRegistry.eligibleLoginWaiterIds(signals, isAccountLoginLocked).size) return null

            val nowWallMs = wallMs()
            val order = dispatchOrder(nowWallMs)
            val candidates = queues.values.map { it.first() }.sortedWith(order)
            val selected = candidates.firstOrNull { entry ->
                val request = entry.request
                headBlockReason(request, signals, isAccountLoginLocked) == null && onBeforeAcquireToken(request)
            } ?: return null

            val request = selected.request
            val queue = queues.getValue(request.accountId)
            queue.removeFirst()
            if (queue.isEmpty()) queues.remove(request.accountId)
            val nowElapsedMs = slotRegistry.elapsedMs()
            val delay = if (request.kind == ExecutionCommandKind.WAKE_SELF_TEST) {
                0L
            } else {
                slotRegistry.reserveColdStartDelayMs(nowElapsedMs)
            }
            val dispatched = DispatchedRun(request, ++slotRegistry.runGeneration, delay, nowElapsedMs, nowWallMs)
            running[request.accountId] = dispatched
            slotRegistry.activeOffscreen[request.accountId] = dispatched
            generation++
            dispatched
        }
        slotRegistry.notifyChange()
        return run
    }

    fun completeRun(accountId: String, requestId: String, generation: Long): Boolean {
        synchronized(lock) {
            val run = running[accountId] ?: return false
            if (run.request.requestId != requestId || run.generation != generation) return false
            running.remove(accountId)
            slotRegistry.activeOffscreen.remove(accountId)
            slotRegistry.rememberStale(requestId)
            this.generation++
        }
        slotRegistry.notifyChange()
        return true
    }

    fun registerLoginWaiter(waiterId: String, accountId: String): Boolean = slotRegistry.registerLoginWaiter(waiterId, accountId)

    fun tryClaimLoginSlot(
        waiterId: String,
        accountId: String,
        signals: CapacitySignals,
        isAccountLoginLocked: (String) -> Boolean = { false },
        onBeforeAcquireToken: () -> Boolean = { true },
    ): Boolean = slotRegistry.tryClaimLoginSlot(waiterId, accountId, signals, isAccountLoginLocked, onBeforeAcquireToken)

    fun releaseLoginSlot(waiterId: String): Boolean = slotRegistry.releaseLoginSlot(waiterId)

    fun cancelLoginWaiter(waiterId: String): Boolean = slotRegistry.cancelLoginWaiter(waiterId)

    fun recordRenderProcessGone(elapsedMs: Long = slotRegistry.elapsedMs()) = slotRegistry.recordRenderProcessGone(elapsedMs)

    fun closeAdmissionAndDrainPending(): List<CoordinatorRequest<T>> = synchronized(lock) {
        if (closed) return emptyList()
        closed = true
        val pending = queues.values.flatten().sortedBy { it.sequence }.map { it.request }
        pending.forEach { slotRegistry.rememberStale(it.requestId) }
        queues.clear()
        generation++
        pending
    }

    /** Service-local idle excludes process-owned interactive login and any older service instance. */
    fun isIdle(): Boolean = synchronized(lock) { running.isEmpty() && queues.isEmpty() }

    fun currentGeneration(): Long = synchronized(lock) { generation }

    fun buildSnapshot(
        signals: CapacitySignals,
        isAccountLoginLocked: (String) -> Boolean = { false },
        wallMs: Long = this.wallMs(),
    ): ExecutionSnapshot = synchronized(lock) {
        val capacity = slotRegistry.effectiveCapacity(signals)
        val freeSlots = slotRegistry.freeSlots(capacity)
        val eligibleLoginCount = slotRegistry.eligibleLoginWaiterIds(signals, isAccountLoginLocked).size
        val order = dispatchOrder(wallMs)
        val headReasons = queues.mapValues { (_, queue) -> headBlockReason(queue.first().request, signals, isAccountLoginLocked) }
        val eligibleHeads = queues.values.map { it.first() }.filter { headReasons[it.request.accountId] == null }
        val active = slotRegistry.activeOffscreen
        val accounts = (active.keys + queues.keys).associateWith { account ->
            val queue = queues[account]
            val queued = queue?.mapIndexed { index, entry ->
                val request = entry.request
                val headReason = headReasons[account]
                val reason = when {
                    index > 0 -> QueueReason.SAME_ACCOUNT_BUSY
                    headReason == QueueReason.SAME_ACCOUNT_BUSY || headReason == QueueReason.ACCOUNT_LOGIN_ACTIVE ||
                        headReason == QueueReason.NO_MULTI_PROFILE -> headReason
                    freeSlots <= 0 -> capacity.degradedReason ?: QueueReason.SLOTS_FULL
                    freeSlots <= eligibleLoginCount -> QueueReason.LOGIN_WAITING_PRIORITY
                    else -> headReason
                }
                val ahead = index + eligibleHeads.count { head ->
                    head.request.accountId != account && priority(head.request, wallMs) == priority(request, wallMs) &&
                        order.compare(head, entry) < 0
                }
                QueuedTaskInfo(
                    requestId = request.requestId,
                    accountId = account,
                    kind = request.kind,
                    label = request.label,
                    queueReason = reason,
                    aheadCount = ahead,
                    enqueuedAtEpochMs = request.enqueuedAtEpochMs,
                    queuedBusinessDate = request.queuedBusinessDate,
                    targetId = request.targetId,
                )
            }.orEmpty()
            val warning = queue?.firstOrNull()?.request?.takeIf { account !in active }
                ?.let { identityBlockReason(it) }
                ?.takeIf { it == QueueReason.DUPLICATE_SELF_UID }?.userMessage
            AccountExecutionSnapshot(
                accountId = account,
                active = active[account]?.toSummary(),
                queued = Collections.unmodifiableList(queued),
                duplicateSelfUidWarning = warning,
                lastUpdatedAtEpochMs = wallMs,
            )
        }
        ExecutionSnapshot(
            byAccount = Collections.unmodifiableMap(accounts),
            summary = ExecutionSummary(
                runningAccountCount = active.size,
                queuedTaskCount = queues.values.sumOf { it.size },
                activeLoginCount = slotRegistry.activeLogins.size,
                waitingLoginCount = slotRegistry.waitingLoginCount,
                effectiveCapacity = capacity.limit,
                capacityDegradedReason = capacity.degradedReason,
            ),
            updatedAtEpochMs = wallMs,
        )
    }

    private fun headBlockReason(
        request: CoordinatorRequest<T>,
        signals: CapacitySignals,
        isAccountLoginLocked: (String) -> Boolean,
    ): QueueReason? {
        val account = request.accountId
        return when {
            account in slotRegistry.activeOffscreen -> QueueReason.SAME_ACCOUNT_BUSY
            account in slotRegistry.activeLogins.values || isAccountLoginLocked(account) -> QueueReason.ACCOUNT_LOGIN_ACTIVE
            !supportsAccount(account, signals) -> QueueReason.NO_MULTI_PROFILE
            request.kind.isAutomatic && slotRegistry.activeOffscreen.values.count {
                it.request.kind.isAutomatic
            } >= config.maxAutomaticConcurrency -> QueueReason.AUTO_SLOT_LIMIT
            else -> identityBlockReason(request)
        }
    }

    private fun identityBlockReason(request: CoordinatorRequest<*>): QueueReason? {
        if (request.kind == ExecutionCommandKind.WAKE_SELF_TEST) return null
        val otherUids = slotRegistry.activeOffscreen.values
            .filter { it.request.kind != ExecutionCommandKind.WAKE_SELF_TEST }
            .map { it.request.selfUid?.trim() }
        if (otherUids.isEmpty()) return null
        val uid = request.selfUid?.trim()
        return when {
            !uid.isNullOrBlank() && uid in otherUids -> QueueReason.DUPLICATE_SELF_UID
            uid.isNullOrBlank() || otherUids.any { it.isNullOrBlank() } -> QueueReason.IDENTITY_UNVERIFIED
            else -> null
        }
    }

    private fun dispatchOrder(nowMs: Long): Comparator<QueuedRequest<T>> =
        compareBy<QueuedRequest<T>> { priority(it.request, nowMs) }
            // Within the top tier, urgent schedules precede manual sends. Among scheduled
            // requests, earliest deadline wins, then enqueue time and the FIFO sequence.
            .thenBy { entry ->
                entry.request.windowEndEpochMs?.takeIf { entry.request.kind == ExecutionCommandKind.SCHEDULED_SEND }
                    ?: Long.MAX_VALUE
            }
            .thenBy { it.request.enqueuedAtEpochMs }
            .thenBy { it.sequence }

    private fun priority(request: CoordinatorRequest<T>, nowMs: Long): Int = when {
        request.kind == ExecutionCommandKind.SCHEDULED_SEND -> {
            val end = request.windowEndEpochMs
            if (end != null && end - nowMs <= config.urgentScheduleDeadlineWindowMs) 0 else 1
        }
        request.kind.isSend -> 0
        request.kind == ExecutionCommandKind.AUTO_SCAN -> 3
        else -> 2
    }
}
