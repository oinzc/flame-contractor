package io.github.oinzc.flamecontractor.scheduler

import android.content.Context
import android.content.SharedPreferences
import java.time.Instant

object WindowRecoveryPolicy {
    const val MAX_WINDOW_RECOVERY_ATTEMPTS = 3
    fun nextRecoveryAt(now: Instant, cutoffAt: Instant?, attempts: Int = 0, lastAttemptAt: Instant? = null): Instant? {
        if (cutoffAt == null || attempts >= MAX_WINDOW_RECOVERY_ATTEMPTS) return null
        val next = maxOf(now.plusSeconds(300), lastAttemptAt?.plusSeconds(300) ?: now)
        return next.takeIf { it.isBefore(cutoffAt.minusSeconds(60)) }
    }
    fun prearmedRecoveryAt(nextWakeAt: Instant?, cutoffAt: Instant?): Instant? {
        if (nextWakeAt == null || cutoffAt == null) return null
        return nextWakeAt.plusSeconds(600).takeIf { it.isBefore(cutoffAt.minusSeconds(60)) }
    }
    fun safeSource(source: String): String =
        source.takeIf { it == ScheduleCoordinator.INSTALL_HANDOFF_CANCELLED_SOURCE || Regex("[a-z0-9_]{1,24}").matches(it) } ?: "other"

    internal fun candidates(snapshot: ScheduleReadSnapshot, now: Instant, store: WindowRecoveryBudgetStore): List<Pair<String, Instant>> {
        val e = snapshot.evaluation
        val result = mutableListOf<Pair<String, Instant>>()
        fun add(key: String, cutoff: Instant?, proposed: (WindowRecoveryBudget) -> Instant?, keepEarlier: Boolean) {
            val b = store.budget(key)
            if (b.attempts >= MAX_WINDOW_RECOVERY_ATTEMPTS) return
            val validExisting = b.recoveryAtEpochMs?.let(Instant::ofEpochMilli)?.takeIf {
                b.armed && it.isAfter(now) && cutoff != null && it.isBefore(cutoff.minusSeconds(60))
            }
            if (keepEarlier && validExisting != null) {
                result += key to validExisting
                return
            }
            val planned = proposed(b) ?: return
            val chosen = if (validExisting != null && validExisting == planned) validExisting else planned
            result += key to chosen
        }
        if (e.dueTargets.isNotEmpty()) add("${e.businessDate}/${snapshot.accountId}", e.earliestDueCutoffAt,
            { b -> nextRecoveryAt(now, e.earliestDueCutoffAt, b.attempts, b.lastAttemptAtEpochMs?.let(Instant::ofEpochMilli)) }, true)
        if (e.nextWakeAt?.isAfter(now) == true) {
            val date = e.nextWakeAt.atZone(DailySchedulePlanner.resolveZoneId(snapshot.timezone)).toLocalDate()
            add("$date/${snapshot.accountId}", e.nextWakeCutoffAt,
                { prearmedRecoveryAt(e.nextWakeAt, e.nextWakeCutoffAt) }, false)
        }
        return result
    }

    internal data class PlannedWindowRecovery(
        val triggerAt: Instant,
        val armedKeys: Set<String>,
        val preservedRunningKeys: Set<String> = emptySet(),
    )

    /**
     * 计算多账号补救闹钟：保护仍在 `RUNNING` 账号已预武装的未来保险闹钟，同时不阻塞其余
     * `HEALTHY` 账号继续参与最早补救闹钟计算；当其他账号需要更早闹钟时，保留 `RUNNING`
     * 账号未到期的记录不被撤销，以便在补救触发或单账号收尾重排时继续接力。
     */
    internal fun planNextRecovery(
        aggregation: MultiAccountScheduleAggregation,
        now: Instant,
        store: WindowRecoveryBudgetStore,
    ): PlannedWindowRecovery? {
        val runningAccountIds = aggregation.snapshots
            .asSequence()
            .filter { it.accountStatus == io.github.oinzc.flamecontractor.data.db.AccountStatus.RUNNING }
            .map { it.accountId }
            .toSet()
        val candidates = ArrayList<Pair<String, Instant>>()
        for (snapshot in aggregation.schedulableSnapshots) {
            candidates += candidates(snapshot, now, store)
        }
        val runningArmedKeys = LinkedHashSet<String>()
        if (runningAccountIds.isNotEmpty()) {
            for ((key, armedAt) in store.armedEntries()) {
                val accountId = key.substringAfter('/', missingDelimiterValue = "")
                if (accountId in runningAccountIds && armedAt.isAfter(now)) {
                    candidates += key to armedAt
                    runningArmedKeys += key
                }
            }
        }
        val earliest = candidates.minOfOrNull { it.second } ?: return null
        val armedKeys = candidates.filter { it.second == earliest }.map { it.first }.toSet()
        val preserved = runningArmedKeys - armedKeys
        return PlannedWindowRecovery(
            triggerAt = earliest,
            armedKeys = armedKeys,
            preservedRunningKeys = preserved,
        )
    }
}

data class WindowRecoveryBudget(
    val attempts: Int = 0,
    val lastAttemptAtEpochMs: Long? = null,
    val armed: Boolean = false,
    val recoveryAtEpochMs: Long? = null,
    val armedGeneration: Long? = null,
)

/** Counts received recovery wakes, not reschedule calls. Keys are local businessDate/accountId pairs. */
class WindowRecoveryBudgetStore(
    initial: Map<String, WindowRecoveryBudget> = emptyMap(),
    initialGeneration: Long = 0L,
    private val onPersist: ((Map<String, WindowRecoveryBudget>, Long) -> Unit)? = null,
) {
    constructor(
        initial: Map<String, WindowRecoveryBudget> = emptyMap(),
        onPersist: ((Map<String, WindowRecoveryBudget>) -> Unit)? = null,
    ) : this(
        initial = initial,
        initialGeneration = 0L,
        onPersist = onPersist?.let { callback -> { map, _ -> callback(map) } },
    )

    private val state = initial.toMutableMap()
    private var generationCounter: Long = maxOf(
        initialGeneration,
        initial.values.mapNotNull { it.armedGeneration }.maxOrNull() ?: 0L,
    )

    @Synchronized fun budget(key: String): WindowRecoveryBudget = state[key] ?: WindowRecoveryBudget()

    @Synchronized fun armedEntries(): List<Pair<String, Instant>> =
        state.entries.mapNotNull { (key, value) ->
            val at = value.recoveryAtEpochMs?.takeIf { value.armed } ?: return@mapNotNull null
            key to Instant.ofEpochMilli(at)
        }

    @Synchronized fun arm(
        keys: Set<String>,
        recoveryAtEpochMs: Long? = null,
        preserveKeys: Set<String> = emptySet(),
    ): Long {
        if (keys.isEmpty()) {
            var changed = false
            state.keys.toList().forEach { key ->
                if (key in preserveKeys) return@forEach
                val old = state.getValue(key)
                if (old.armed || old.armedGeneration != null) {
                    state[key] = old.copy(armed = false, armedGeneration = null)
                    changed = true
                }
            }
            if (changed) onPersist?.invoke(state.toMap(), generationCounter)
            return 0L
        }

        val expectedArmed = keys + preserveKeys.filter { state[it]?.armed == true }
        val currentArmedKeys = state.filterValues { it.armed }.keys
        if (currentArmedKeys == expectedArmed) {
            val existingGens = keys.mapNotNull { state[it]?.armedGeneration }.toSet()
            val allSameTarget = keys.all { state[it]?.recoveryAtEpochMs == recoveryAtEpochMs }
            if (allSameTarget && existingGens.size == 1) {
                return existingGens.single()
            }
        }

        generationCounter += 1L
        val nextGeneration = generationCounter
        state.keys.toList().forEach { key ->
            if (key !in keys && key !in preserveKeys) {
                val old = state.getValue(key)
                if (old.armed || old.armedGeneration != null) {
                    state[key] = old.copy(armed = false, armedGeneration = null)
                }
            }
        }
        keys.forEach { key ->
            state[key] = budget(key).copy(
                armed = true,
                recoveryAtEpochMs = recoveryAtEpochMs,
                armedGeneration = nextGeneration,
            )
        }
        // Retain bounded recent local budget history; no identifiers are exported to diagnostics.
        state.keys.sorted().dropLast(256).filter { it !in keys && it !in preserveKeys }.forEach { state.remove(it) }
        onPersist?.invoke(state.toMap(), generationCounter)
        return nextGeneration
    }

    @Synchronized fun recordAlarmReceived(nowEpochMs: Long, generation: Long? = null): Boolean {
        val strictGeneration = generation?.takeIf { it > 0L }
        var matched = false
        state.keys.toList().forEach { key ->
            val old = state.getValue(key)
            val generationMatches = if (strictGeneration == null) {
                old.armedGeneration == null
            } else {
                old.armedGeneration == strictGeneration
            }
            if (old.armed && generationMatches) {
                state[key] = old.copy(
                    attempts = (old.attempts + 1).coerceAtMost(WindowRecoveryPolicy.MAX_WINDOW_RECOVERY_ATTEMPTS),
                    lastAttemptAtEpochMs = nowEpochMs,
                    armed = false,
                    armedGeneration = null,
                )
                matched = true
            }
        }
        if (matched) onPersist?.invoke(state.toMap(), generationCounter)
        return matched
    }

    private constructor(prefs: SharedPreferences) : this(
        initial = prefs.all.mapNotNull { (key, value) ->
            if (key.startsWith(META_KEY_PREFIX)) return@mapNotNull null
            val parts = (value as? String)?.split('|') ?: return@mapNotNull null
            if (parts.size != 4 && parts.size != 5) return@mapNotNull null
            key to WindowRecoveryBudget(
                attempts = parts[0].toIntOrNull()?.coerceIn(0, WindowRecoveryPolicy.MAX_WINDOW_RECOVERY_ATTEMPTS) ?: 0,
                lastAttemptAtEpochMs = parts[1].toLongOrNull(),
                armed = parts[2] == "true",
                recoveryAtEpochMs = parts[3].toLongOrNull(),
                armedGeneration = parts.getOrNull(4)?.toLongOrNull(),
            )
        }.toMap(),
        initialGeneration = prefs.getLong(KEY_GENERATION_COUNTER, 0L),
        onPersist = { s, gen ->
            check(prefs.edit().clear().apply {
                putLong(KEY_GENERATION_COUNTER, gen)
                s.forEach { (key, b) ->
                    putString(
                        key,
                        "${b.attempts}|${b.lastAttemptAtEpochMs ?: ""}|${b.armed}|${b.recoveryAtEpochMs ?: ""}|${b.armedGeneration ?: ""}",
                    )
                }
            }.commit()) { "Recovery budget persistence failed" }
        },
    )

    companion object {
        private const val META_KEY_PREFIX = "__"
        private const val KEY_GENERATION_COUNTER = "__recovery_gen__"

        @Volatile private var global: WindowRecoveryBudgetStore? = null
        fun resolve(context: Context): WindowRecoveryBudgetStore = global ?: synchronized(this) {
            global ?: WindowRecoveryBudgetStore(context.getSharedPreferences("flame_window_recovery", Context.MODE_PRIVATE)).also { global = it }
        }
    }
}
