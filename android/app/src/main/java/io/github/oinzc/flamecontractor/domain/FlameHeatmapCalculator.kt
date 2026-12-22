package io.github.oinzc.flamecontractor.domain

import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitRecord
import io.github.oinzc.flamecontractor.data.db.AccountDailyHeatmapRow
import io.github.oinzc.flamecontractor.data.db.AccountEnabledTargetRow
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.AccountTargetDateRow
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val ALERT_ACCOUNT_STATUSES = setOf(
    AccountStatus.AUTH_EXPIRED,
    AccountStatus.VERIFICATION_REQUIRED,
    AccountStatus.DOM_BROKEN,
    AccountStatus.COOLDOWN,
)

data class HeatmapDayCell(
    val date: LocalDate,
    val dateIso: String,
    val localBatchCount: Int,
    val localAllCount: Int,
    val localManualCount: Int,
    val localEffectiveCount: Int,
    val officialLitOnlyCount: Int,
    val failedCount: Int,
    val unknownCount: Int,
    val level: Int,
    val isToday: Boolean,
    val isFuture: Boolean,
) {
    val displayTotalCount: Int get() = localEffectiveCount + officialLitOnlyCount
    val shortDateLabel: String get() = String.format(Locale.ROOT, "%02d-%02d", date.monthValue, date.dayOfMonth)
}

data class AccountHeatmapSnapshot(
    val accountId: String,
    val displayName: String,
    val status: AccountStatus,
    val today: LocalDate,
    val enabledTargetCount: Int,
    val denominator: Int,
    val unknownTotalCount: Int,
    val todayLocalSucceededCount: Int,
    val todayOfficialLitOnlyCount: Int,
    val todayLevel: Int,
    val weeksGrid: List<List<HeatmapDayCell>>,
    val recent14Days: List<HeatmapDayCell>,
    val activeDaysInGrid: Int,
) {
    val hasAttention: Boolean
        get() = unknownTotalCount > 0 || status in ALERT_ACCOUNT_STATUSES
}

data class MultiAccountRowSlice(
    val visible: List<AccountHeatmapSnapshot>,
    val hiddenCount: Int,
)

object FlameHeatmapCalculator {
    const val DEFAULT_WEEKS = 12
    const val RECENT_ROW_DAYS = 14

    fun tierFromRatio(count: Int, denominator: Int): Int {
        if (count <= 0) return 0
        val ratio = count.toFloat() / denominator.coerceAtLeast(1)
        return when {
            ratio >= 0.85f -> 3
            ratio >= 0.45f -> 2
            else -> 1
        }
    }

    fun earliestQueryDate(
        accounts: List<AccountEntity>,
        now: Instant = Instant.now(),
        weeks: Int = DEFAULT_WEEKS,
    ): String {
        val today = earliestToday(accounts, now)
        return minOf(firstGridMonday(today, weeks.coerceAtLeast(1)), firstRecentDate(today)).toString()
    }

    fun earliestTodayDedupeDate(
        accounts: List<AccountEntity>,
        now: Instant = Instant.now(),
    ): String = earliestToday(accounts, now).toString()

    /**
     * 计算距离任意账号下一个本地自然日零点（默认附带 [bufferMillis] 缓冲）的最小毫秒数，
     * 供前台常驻时精准刷新热力图「今日」与查询下界，避免跨零点滞留昨日。
     */
    fun millisUntilNextMidnightRollover(
        accounts: List<AccountEntity>,
        now: Instant = Instant.now(),
        bufferMillis: Long = 1_000L,
    ): Long {
        val safeBuffer = bufferMillis.coerceAtLeast(0L)
        val zones = if (accounts.isEmpty()) {
            listOf(DailySchedulePlanner.resolveZoneId(null))
        } else {
            accounts.map { DailySchedulePlanner.resolveZoneId(it.timezone) }.distinct()
        }
        val minDelay = zones.minOf { zone ->
            val nextMidnight = now.atZone(zone)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(zone)
                .toInstant()
            Duration.between(now, nextMidnight).toMillis() + safeBuffer
        }
        return minDelay.coerceAtLeast(1_000L)
    }

    fun buildSnapshots(
        accounts: List<AccountEntity>,
        dailyRows: List<AccountDailyHeatmapRow>,
        enabledTargets: List<AccountEnabledTargetRow>,
        recentSucceededTargets: List<AccountTargetDateRow>,
        officialLitRecords: Map<String, OfficialSparkLitRecord>,
        unknownCountsByAccount: Map<String, Int>,
        now: Instant = Instant.now(),
        weeks: Int = DEFAULT_WEEKS,
    ): List<AccountHeatmapSnapshot> {
        val safeWeeks = weeks.coerceAtLeast(1)
        val dailyByAccount = dailyRows.groupBy { it.accountId }
        val enabledByAccount = enabledTargets.groupBy({ it.accountId }, { it.targetId })
        val successesByAccount = recentSucceededTargets.groupBy { it.accountId }

        return accounts.map { account ->
            val today = localToday(now, account.timezone)
            val todayIso = today.toString()
            val startMonday = firstGridMonday(today, safeWeeks)
            val recentStart = firstRecentDate(today)
            val windowStartIso = minOf(startMonday, recentStart).toString()
            val accountRows = dailyByAccount[account.id].orEmpty().associateBy { it.businessDate }
            val enabledIds = enabledByAccount[account.id].orEmpty().toSet()
            val todayLocalSucceededEnabledIds = successesByAccount[account.id].orEmpty()
                .filter { it.businessDate == todayIso && it.targetId in enabledIds }
                .mapTo(HashSet()) { it.targetId }
            val todayOfficialLitOnlyCount = enabledIds.count { id ->
                val record = officialLitRecords[id]
                id !in todayLocalSucceededEnabledIds && record != null &&
                    record.accountId == account.id && record.businessDate == todayIso && record.litToday
            }
            val denominator = if (enabledIds.isNotEmpty()) {
                enabledIds.size
            } else {
                val historicalPeak = accountRows.values
                    .filter { it.businessDate in windowStartIso..todayIso }
                    .maxOfOrNull { it.batchSucceededTargetCount } ?: 0
                historicalPeak.coerceAtLeast(1)
            }

            val cellsByDate = mutableMapOf<LocalDate, HeatmapDayCell>()
            fun cellFor(date: LocalDate): HeatmapDayCell = cellsByDate.getOrPut(date) {
                val dateIso = date.toString()
                val isToday = date == today
                val isFuture = date.isAfter(today)
                val row = if (isFuture) null else accountRows[dateIso]
                val localBatchCount = row?.batchSucceededTargetCount ?: 0
                val localEffectiveCount = if (isToday && enabledIds.isNotEmpty()) {
                    todayLocalSucceededEnabledIds.size
                } else {
                    localBatchCount
                }
                val officialLitOnlyCount = if (isToday) todayOfficialLitOnlyCount else 0
                HeatmapDayCell(
                    date = date,
                    dateIso = dateIso,
                    localBatchCount = localBatchCount,
                    localAllCount = row?.allSucceededTargetCount ?: 0,
                    localManualCount = row?.manualSucceededTargetCount ?: 0,
                    localEffectiveCount = localEffectiveCount,
                    officialLitOnlyCount = officialLitOnlyCount,
                    failedCount = row?.failedJobCount ?: 0,
                    unknownCount = row?.unknownJobCount ?: 0,
                    level = tierFromRatio(localEffectiveCount + officialLitOnlyCount, denominator),
                    isToday = isToday,
                    isFuture = isFuture,
                )
            }

            val weeksGrid = List(safeWeeks) { weekIndex ->
                val monday = startMonday.plusWeeks(weekIndex.toLong())
                List(7) { dayIndex -> cellFor(monday.plusDays(dayIndex.toLong())) }
            }
            val recentDays = List(RECENT_ROW_DAYS) { dayIndex -> cellFor(recentStart.plusDays(dayIndex.toLong())) }

            AccountHeatmapSnapshot(
                accountId = account.id,
                displayName = account.displayName,
                status = account.status,
                today = today,
                enabledTargetCount = enabledIds.size,
                denominator = denominator,
                unknownTotalCount = unknownCountsByAccount[account.id] ?: 0,
                todayLocalSucceededCount = todayLocalSucceededEnabledIds.size,
                todayOfficialLitOnlyCount = todayOfficialLitOnlyCount,
                todayLevel = recentDays.last().level,
                weeksGrid = weeksGrid,
                recent14Days = recentDays,
                activeDaysInGrid = weeksGrid.sumOf { week ->
                    week.count { !it.isFuture && it.displayTotalCount > 0 }
                },
            )
        }
    }

    fun selectVisibleMultiAccountRows(
        snapshots: List<AccountHeatmapSnapshot>,
        activeAccountId: String,
        executionSnapshot: ExecutionSnapshot,
        maxVisibleWhenOverflow: Int = 3,
        overflowThreshold: Int = 5,
    ): MultiAccountRowSlice {
        if (snapshots.size < overflowThreshold) return MultiAccountRowSlice(snapshots, hiddenCount = 0)

        val visible = snapshots.sortedWith(
            compareByDescending<AccountHeatmapSnapshot> { it.accountId == activeAccountId }
                .thenByDescending { snapshot ->
                    val execution = executionSnapshot.account(snapshot.accountId)
                    when {
                        execution.isRunning -> 3
                        execution.isQueued || execution.isSubmitting -> 2
                        snapshot.hasAttention -> 1
                        else -> 0
                    }
                },
        ).take(maxVisibleWhenOverflow.coerceAtLeast(0))
        return MultiAccountRowSlice(visible, hiddenCount = snapshots.size - visible.size)
    }

    fun formatCellInspectorSummary(accountName: String, cell: HeatmapDayCell): String {
        if (cell.isFuture) return ""

        return buildList {
            add(if (cell.isToday) "今日" else cell.shortDateLabel)
            add(accountName)
            if (cell.isToday && cell.officialLitOnlyCount > 0) {
                add("本机 ${cell.localEffectiveCount}")
                add("官方已亮 ${cell.officialLitOnlyCount}")
            } else {
                add("本机成功 ${cell.localEffectiveCount}")
            }
            if (!cell.isToday && cell.localManualCount > 0) add("单发 ${cell.localManualCount}")
            if (cell.failedCount > 0) add("失败 ${cell.failedCount}")
            if (cell.unknownCount > 0) add("待核对 ${cell.unknownCount}")
        }.joinToString(" · ")
    }

    fun formatTopSquarePillCount(
        runningAccountCount: Int,
        queuedTaskCount: Int,
        overflowAccountCount: Int,
    ): String? = when {
        runningAccountCount > 0 && queuedTaskCount > 0 -> "$runningAccountCount·$queuedTaskCount"
        runningAccountCount > 0 -> "${runningAccountCount}执行"
        queuedTaskCount > 0 -> "${queuedTaskCount}排队"
        overflowAccountCount > 0 -> "+$overflowAccountCount"
        else -> null
    }

    private fun earliestToday(accounts: List<AccountEntity>, now: Instant): LocalDate =
        accounts.minOfOrNull { localToday(now, it.timezone) } ?: localToday(now, null)

    private fun localToday(now: Instant, timezone: String?): LocalDate =
        now.atZone(DailySchedulePlanner.resolveZoneId(timezone)).toLocalDate()

    private fun firstGridMonday(today: LocalDate, weeks: Int): LocalDate =
        today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks((weeks - 1).toLong())

    private fun firstRecentDate(today: LocalDate): LocalDate =
        today.minusDays((RECENT_ROW_DAYS - 1).toLong())
}
