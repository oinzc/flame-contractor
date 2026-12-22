package io.github.oinzc.flamecontractor.scheduler

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

val ACCOUNT_NETWORK_DEFER_BACKOFF_MINUTES = listOf(10L, 20L, 30L)

data class OfflineTargetProof(
    val dueAtEpochMs: Long,
    val cutoffAtEpochMs: Long,
    val windowStartAtEpochMs: Long? = null,
) {
    fun matchesSchedule(schedule: TargetDueSchedule): Boolean =
        schedule.dueAt.toEpochMilli() == dueAtEpochMs &&
            schedule.cutoffAt.toEpochMilli() == cutoffAtEpochMs &&
            schedule.windowStartAt?.toEpochMilli() == windowStartAtEpochMs

    companion object {
        fun fromSchedule(schedule: TargetDueSchedule): OfflineTargetProof = OfflineTargetProof(
            dueAtEpochMs = schedule.dueAt.toEpochMilli(),
            cutoffAtEpochMs = schedule.cutoffAt.toEpochMilli(),
            windowStartAtEpochMs = schedule.windowStartAt?.toEpochMilli(),
        )
    }
}

data class AccountNetworkDeferState(
    val deferCount: Int = 0,
    val lastDeferredAtEpochMs: Long? = null,
    val nextRetryAtEpochMs: Long? = null,
    val offlineProofs: Map<String, OfflineTargetProof> = emptyMap(),
    val waitingForConnectivity: Boolean = false,
    val handoffRetryCount: Int = 0,
) {
    val offlineTargetIds: Set<String>
        get() = offlineProofs.keys

    fun matchesSchedule(targetId: String, schedule: TargetDueSchedule): Boolean =
        offlineProofs[targetId]?.matchesSchedule(schedule) == true
}

/** Account-wide backoff plus schedule-bound proof of a pre-send offline interruption, scoped to the local business day. */
class AccountNetworkDeferStore(
    initial: Map<String, AccountNetworkDeferState> = emptyMap(),
    private val onPersist: ((Map<String, AccountNetworkDeferState>) -> Unit)? = null,
) {
    private val entries = initial.mapValues { (_, state) ->
        state.copy(
            deferCount = state.deferCount.coerceAtLeast(0),
            offlineProofs = cleanProofs(state.offlineProofs),
            handoffRetryCount = state.handoffRetryCount.coerceIn(0, MAX_HANDOFF_SHORT_RETRIES),
        )
    }.toMutableMap().also { prune(it) }

    @Synchronized
    fun state(businessDate: String, accountId: String): AccountNetworkDeferState =
        entries["$businessDate/$accountId"] ?: AccountNetworkDeferState()

    internal fun stateForScheduling(
        businessDate: String,
        accountId: String,
        networkRestored: Boolean,
    ): AccountNetworkDeferState {
        val state = state(businessDate, accountId)
        return if (networkRestored && state.waitingForConnectivity) {
            state.copy(nextRetryAtEpochMs = null)
        } else {
            state
        }
    }

    @Synchronized
    fun recordScheduledNetworkDefer(
        businessDate: String,
        accountId: String,
        dueProofs: Map<String, OfflineTargetProof> = emptyMap(),
        nowEpochMs: Long,
        waitingForConnectivity: Boolean = true,
    ): AccountNetworkDeferState {
        val previous = state(businessDate, accountId)
        val count = previous.deferCount.coerceAtMost(Int.MAX_VALUE - 1) + 1
        val backoff = ACCOUNT_NETWORK_DEFER_BACKOFF_MINUTES[
            (count - 1).coerceAtMost(ACCOUNT_NETWORK_DEFER_BACKOFF_MINUTES.lastIndex)
        ]
        val mergedProofs = LinkedHashMap<String, OfflineTargetProof>(previous.offlineProofs.size + dueProofs.size).apply {
            putAll(previous.offlineProofs)
            putAll(dueProofs)
        }
        val next = AccountNetworkDeferState(
            deferCount = count,
            lastDeferredAtEpochMs = nowEpochMs,
            nextRetryAtEpochMs = nowEpochMs + backoff * 60_000L,
            offlineProofs = cleanProofs(mergedProofs),
            waitingForConnectivity = waitingForConnectivity,
            handoffRetryCount = 0,
        )
        update("$businessDate/$accountId", next)
        return next
    }

    @Synchronized
    fun recordScheduledNetworkDeferForTargets(
        businessDate: String,
        accountId: String,
        dueTargets: Collection<ScheduledTarget>,
        nowEpochMs: Long,
        waitingForConnectivity: Boolean = true,
    ): AccountNetworkDeferState = recordScheduledNetworkDefer(
        businessDate = businessDate,
        accountId = accountId,
        dueProofs = dueTargets.associate { it.target.id to OfflineTargetProof.fromSchedule(it.schedule) },
        nowEpochMs = nowEpochMs,
        waitingForConnectivity = waitingForConnectivity,
    )

    @Synchronized
    fun markConnectivityRestored(nowEpochMs: Long) {
        val snapshot = entries.toMap()
        var changed = false
        for ((key, state) in snapshot) {
            if (!state.waitingForConnectivity) continue
            val clampedRetry = state.nextRetryAtEpochMs?.let { minOf(it, nowEpochMs) }
            val updated = state.copy(
                nextRetryAtEpochMs = clampedRetry,
                waitingForConnectivity = false,
            )
            if (updated != state) {
                entries[key] = updated
                changed = true
            }
        }
        if (changed) {
            prune(entries)
            onPersist?.invoke(entries.toMap())
        }
    }

    @Synchronized
    internal fun retryAfterDeniedNetworkRestoredWake(
        businessDate: String,
        accountId: String,
        evaluatedAt: Long,
        retryAt: Long,
    ) {
        val previous = entries["$businessDate/$accountId"] ?: return
        val lastDeferred = previous.lastDeferredAtEpochMs
        if (lastDeferred != null && lastDeferred > evaluatedAt) return
        if (previous.handoffRetryCount >= MAX_HANDOFF_SHORT_RETRIES) return
        update(
            "$businessDate/$accountId",
            previous.copy(
                nextRetryAtEpochMs = retryAt,
                waitingForConnectivity = false,
                handoffRetryCount = previous.handoffRetryCount + 1,
            ),
        )
    }

    @Synchronized
    internal fun scheduleShortHandoffRetry(
        businessDate: String,
        accountId: String,
        nowEpochMs: Long,
        cutoffAtEpochMs: Long,
    ): Long? {
        val previous = entries["$businessDate/$accountId"] ?: return null
        if (previous.handoffRetryCount >= MAX_HANDOFF_SHORT_RETRIES) return null
        val latestAllowed = cutoffAtEpochMs - 5_000L
        if (latestAllowed <= nowEpochMs + 1_000L) return null
        val retryAt = minOf(nowEpochMs + SHORT_HANDOFF_RETRY_DELAY_MS, latestAllowed)
        val existing = previous.nextRetryAtEpochMs
        if (existing != null && existing in (nowEpochMs + 1)..retryAt) return existing
        update(
            "$businessDate/$accountId",
            previous.copy(
                nextRetryAtEpochMs = retryAt,
                waitingForConnectivity = false,
                handoffRetryCount = previous.handoffRetryCount + 1,
            ),
        )
        return retryAt
    }

    @Synchronized
    fun clearOnNetworkRecovered(businessDate: String, accountId: String) {
        val previous = state(businessDate, accountId)
        update(
            "$businessDate/$accountId",
            if (previous.offlineProofs.isEmpty()) {
                null
            } else {
                AccountNetworkDeferState(offlineProofs = previous.offlineProofs)
            },
        )
    }

    @Synchronized
    fun removeOfflineTargets(businessDate: String, accountId: String, targetIds: Collection<String>) {
        val previous = entries["$businessDate/$accountId"] ?: return
        val remaining = previous.offlineProofs - targetIds.toSet()
        update(
            "$businessDate/$accountId",
            previous.copy(offlineProofs = remaining).takeIf { remaining.isNotEmpty() || it.deferCount > 0 },
        )
    }

    @Synchronized
    fun clearAllForAccountDate(businessDate: String, accountId: String) {
        update("$businessDate/$accountId", null)
    }

    private fun update(key: String, next: AccountNetworkDeferState?) {
        if (entries[key] == next) return
        if (next == null) entries.remove(key) else entries[key] = next
        prune(entries)
        onPersist?.invoke(entries.toMap())
    }

    private constructor(prefs: SharedPreferences) : this(
        initial = prefs.all.mapNotNull { (key, value) ->
            val encoded = value as? String ?: return@mapNotNull null
            kotlin.runCatching {
                val json = JSONObject(encoded)
                val proofsObj = json.optJSONObject("proofs")
                val proofs = LinkedHashMap<String, OfflineTargetProof>()
                if (proofsObj != null) {
                    val iter = proofsObj.keys()
                    while (iter.hasNext()) {
                        val targetId = iter.next()
                        val arr = proofsObj.optJSONArray(targetId) ?: continue
                        if (arr.length() < 2) continue
                        proofs[targetId] = OfflineTargetProof(
                            dueAtEpochMs = arr.getLong(0),
                            cutoffAtEpochMs = arr.getLong(1),
                            windowStartAtEpochMs = if (arr.length() >= 3 && !arr.isNull(2)) arr.getLong(2) else null,
                        )
                    }
                }
                key to AccountNetworkDeferState(
                    deferCount = json.getInt("count"),
                    lastDeferredAtEpochMs = if (json.isNull("last")) null else json.getLong("last"),
                    nextRetryAtEpochMs = if (json.isNull("retry")) null else json.getLong("retry"),
                    offlineProofs = cleanProofs(proofs),
                    waitingForConnectivity = json.optBoolean("waiting"),
                    handoffRetryCount = json.optInt("handoffRetries", 0),
                )
            }.getOrNull()
        }.toMap(),
        onPersist = { snapshot ->
            prefs.edit().clear().apply {
                snapshot.forEach { (key, state) ->
                    val proofsJson = JSONObject()
                    state.offlineProofs.forEach { (targetId, proof) ->
                        proofsJson.put(
                            targetId,
                            JSONArray().apply {
                                put(proof.dueAtEpochMs)
                                put(proof.cutoffAtEpochMs)
                                put(proof.windowStartAtEpochMs ?: JSONObject.NULL)
                            },
                        )
                    }
                    putString(key, JSONObject().apply {
                        put("count", state.deferCount)
                        put("last", state.lastDeferredAtEpochMs)
                        put("retry", state.nextRetryAtEpochMs)
                        put("proofs", proofsJson)
                        put("waiting", state.waitingForConnectivity)
                        put("handoffRetries", state.handoffRetryCount)
                    }.toString())
                }
            }.commit()
        },
    )

    companion object {
        private const val PREFS_NAME = "flame_account_network_defer"
        private const val MAX_ENTRIES = 32
        private const val MAX_TARGET_IDS = 4096
        private const val MAX_TARGET_ID_LENGTH = 256
        internal const val MAX_HANDOFF_SHORT_RETRIES = 3
        internal const val SHORT_HANDOFF_RETRY_DELAY_MS = 15_000L

        @Volatile private var global: AccountNetworkDeferStore? = null

        fun resolve(context: Context): AccountNetworkDeferStore = global ?: synchronized(this) {
            global ?: AccountNetworkDeferStore(
                (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            ).also { global = it }
        }

        @Synchronized fun globalOrNull(): AccountNetworkDeferStore? = global
        @Synchronized fun attachGlobalForTest(store: AccountNetworkDeferStore) { global = store }
        @Synchronized fun detachGlobalForTest() { global = null }

        private fun cleanProofs(proofs: Map<String, OfflineTargetProof>): Map<String, OfflineTargetProof> {
            if (proofs.isEmpty()) return emptyMap()
            val clean = LinkedHashMap<String, OfflineTargetProof>()
            for ((id, proof) in proofs) {
                if (id.length in 1..MAX_TARGET_ID_LENGTH && id.isNotBlank()) {
                    clean[id] = proof
                }
                if (clean.size == MAX_TARGET_IDS) break
            }
            return clean
        }

        private fun prune(entries: MutableMap<String, AccountNetworkDeferState>) {
            entries.keys.sorted().dropLast(MAX_ENTRIES).forEach { entries.remove(it) }
        }
    }
}
