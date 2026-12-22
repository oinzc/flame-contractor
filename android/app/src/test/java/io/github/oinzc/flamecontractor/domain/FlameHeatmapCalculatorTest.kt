package io.github.oinzc.flamecontractor.domain

import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitRecord
import io.github.oinzc.flamecontractor.data.db.AccountDailyHeatmapRow
import io.github.oinzc.flamecontractor.data.db.AccountEnabledTargetRow
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.AccountTargetDateRow
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ActiveRunSummary
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.QueuedTaskInfo
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FlameHeatmapCalculatorTest {
    private val monday = Instant.parse("2026-12-07T12:00:00Z")
    private val mondayIso = "2026-12-07"
    private val sundayIso = "2026-12-06"

    @Test
    fun mondayStartsLastWeekWithSixEmptyFutureCells() {
        val snapshot = snapshots(dailyRows = listOf(row("a", "2026-12-08", batch = 8, failed = 2))).single()
        assertEquals(12, snapshot.weeksGrid.size)
        assertTrue(snapshot.weeksGrid.all { it.size == 7 })
        assertEquals("2026-09-21", snapshot.weeksGrid.first().first().dateIso)
        val lastWeek = snapshot.weeksGrid.last()
        assertEquals(mondayIso, lastWeek.first().dateIso)
        assertTrue(lastWeek.first().isToday)
        assertFalse(lastWeek.first().isFuture)
        assertEquals("2026-12-13", lastWeek.last().dateIso)
        for (cell in lastWeek.drop(1)) {
            assertEquals(
                HeatmapDayCell(
                    date = cell.date, dateIso = cell.date.toString(),
                    localBatchCount = 0, localAllCount = 0, localManualCount = 0,
                    localEffectiveCount = 0, officialLitOnlyCount = 0, failedCount = 0,
                    unknownCount = 0, level = 0, isToday = false, isFuture = true,
                ),
                cell,
            )
        }
        assertEquals(0, snapshot.activeDaysInGrid)
    }

    @Test
    fun sundayEndsGridAndRecentSliceReusesTheLastTwoWeeks() {
        val snapshot = snapshots(
            now = Instant.parse("2026-12-06T12:00:00Z"),
            dailyRows = listOf(row("a", "2026-11-23", batch = 1), row("a", sundayIso, batch = 2)),
        ).single()
        assertTrue(snapshot.weeksGrid.flatten().none { it.isFuture })
        assertTrue(snapshot.weeksGrid.last().last().isToday)
        assertEquals(sundayIso, snapshot.weeksGrid.last().last().dateIso)
        assertEquals(2, snapshot.activeDaysInGrid)
        val recentGridCells = snapshot.weeksGrid.takeLast(2).flatten()
        assertEquals(14, snapshot.recent14Days.size)
        assertEquals("2026-11-23", snapshot.recent14Days.first().dateIso)
        for ((gridCell, recentCell) in recentGridCells.zip(snapshot.recent14Days)) {
            assertSame(gridCell, recentCell)
        }
    }

    @Test
    fun eachAccountReachesLevelThreeAtItsOwnFullCapacity() {
        val enabled = listOf(AccountEnabledTargetRow("a", "a-1")) +
            (1..16).map { AccountEnabledTargetRow("b", "b-$it") }
        val results = snapshots(
            accounts = listOf(account("a"), account("b")),
            enabled = enabled,
            succeeded = enabled.map { AccountTargetDateRow(it.accountId, it.targetId, mondayIso) },
        )

        assertEquals(listOf(1, 16), results.map { it.denominator })
        assertEquals(listOf(1, 16), results.map { it.todayLocalSucceededCount })
        assertEquals(listOf(3, 3), results.map { it.todayLevel })
        assertEquals(0, FlameHeatmapCalculator.tierFromRatio(0, 0))
        assertEquals(0, FlameHeatmapCalculator.tierFromRatio(-1, 1))
        assertEquals(1, FlameHeatmapCalculator.tierFromRatio(44, 100))
        assertEquals(2, FlameHeatmapCalculator.tierFromRatio(45, 100))
        assertEquals(2, FlameHeatmapCalculator.tierFromRatio(84, 100))
        assertEquals(3, FlameHeatmapCalculator.tierFromRatio(85, 100))
    }

    @Test
    fun todayCountsDistinctEnabledSuccessesAndOnlyUnmatchedOfficialLights() {
        val snapshot = snapshots(
            enabled = listOf("local", "official", "stale", "foreign", "gray")
                .map { AccountEnabledTargetRow("a", it) },
            succeeded = listOf(
                AccountTargetDateRow("a", "local", mondayIso),
                AccountTargetDateRow("a", "local", mondayIso),
                AccountTargetDateRow("a", "disabled", mondayIso),
                AccountTargetDateRow("a", "stale", sundayIso),
                AccountTargetDateRow("b", "foreign", mondayIso),
            ),
            official = listOf(
                lit("local"), lit("official"), lit("disabled"), lit("stale", date = sundayIso),
                lit("foreign", accountId = "b"), lit("gray").copy(litToday = false),
            ).associateBy { it.targetId },
            dailyRows = listOf(
                row("a", mondayIso, batch = 1, all = 2, manual = 1, failed = 2, unknown = 1),
                row("a", sundayIso, batch = 2, all = 3, manual = 1),
            ),
        ).single()

        val today = snapshot.recent14Days.last()
        assertEquals(1, snapshot.todayLocalSucceededCount)
        assertEquals(1, snapshot.todayOfficialLitOnlyCount)
        assertEquals(1, snapshot.todayLevel)
        assertEquals(2, today.localAllCount)
        assertEquals(1, today.localManualCount)
        assertEquals(1, today.localEffectiveCount)
        assertEquals(2, today.displayTotalCount)
        assertEquals(2, today.failedCount)
        assertEquals(1, today.unknownCount)

        val yesterday = snapshot.recent14Days[12]
        assertEquals(2, yesterday.localEffectiveCount)
        assertEquals(1, yesterday.localManualCount)
        assertEquals(0, yesterday.officialLitOnlyCount)
    }

    @Test
    fun noEnabledTargetsUsesPeakAcrossBothWindowsAndIgnoresFutureOrOlderRows() {
        val snapshot = snapshots(
            weeks = 0,
            dailyRows = listOf(
                row("a", "2026-11-23", batch = 98),
                row("a", "2026-11-24", batch = 10),
                row("a", mondayIso, batch = 5),
                row("a", "2026-12-08", batch = 99),
            ),
        ).single()

        assertEquals(1, snapshot.weeksGrid.size)
        assertEquals(10, snapshot.denominator)
        assertEquals(0, snapshot.todayLocalSucceededCount)
        assertEquals(5, snapshot.recent14Days.last().localEffectiveCount)
        assertEquals(2, snapshot.todayLevel)
        assertEquals(1, snapshot.activeDaysInGrid)
        assertEquals(1, snapshots().single().denominator)
    }

    @Test
    fun localDatesAndQueryBoundsUseEachAccountsTimezone() {
        val accounts = listOf(account("a", "Asia/Shanghai"), account("b", "America/Los_Angeles"))
        val now = Instant.parse("2026-12-07T01:00:00Z")
        assertEquals("2026-09-14", FlameHeatmapCalculator.earliestQueryDate(accounts, now))
        assertEquals("2026-11-23", FlameHeatmapCalculator.earliestQueryDate(accounts, now, weeks = 1))
        assertEquals(sundayIso, FlameHeatmapCalculator.earliestTodayDedupeDate(accounts, now))
        val systemToday = now.atZone(ZoneId.systemDefault()).toLocalDate()
        assertEquals(systemToday.toString(), FlameHeatmapCalculator.earliestTodayDedupeDate(emptyList(), now))
        assertEquals(systemToday.minusDays(13).toString(), FlameHeatmapCalculator.earliestQueryDate(emptyList(), now, weeks = 1))

        val results = snapshots(
            accounts = accounts, now = now,
            enabled = listOf(AccountEnabledTargetRow("a", "a-1"), AccountEnabledTargetRow("b", "b-1")),
            succeeded = listOf(
                AccountTargetDateRow("a", "a-1", mondayIso),
                AccountTargetDateRow("b", "b-1", sundayIso),
            ),
        )
        assertEquals(listOf(mondayIso, sundayIso), results.map { it.today.toString() })
        assertEquals(listOf(6, 0), results.map { it.weeksGrid.last().count { cell -> cell.isFuture } })
        assertEquals(listOf(1, 1), results.map { it.todayLocalSucceededCount })
    }

    @Test
    fun overflowPinsActiveAndSortsRunningQueuedSubmittingAndAttentionStably() {
        val rows = snapshots(
            accounts = listOf(
                account("idle"), account("attention").copy(status = AccountStatus.DOM_BROKEN),
                account("queued"), account("submitting"), account("running"),
                account("active"), account("unknown"),
            ),
            unknownCounts = mapOf("unknown" to 2),
        )
        val kind = ExecutionCommandKind.MANUAL_RESUME_BATCH
        val execution = ExecutionSnapshot(
            byAccount = mapOf(
                "running" to AccountExecutionSnapshot("running", active = ActiveRunSummary("r", "running", kind)),
                "queued" to AccountExecutionSnapshot("queued", queued = listOf(QueuedTaskInfo("q", "queued", kind))),
                "submitting" to AccountExecutionSnapshot(
                    "submitting", submitting = QueuedTaskInfo("s", "submitting", kind, phase = ExecutionRequestPhase.SUBMITTING),
                ),
            ),
        )

        val belowThreshold = FlameHeatmapCalculator.selectVisibleMultiAccountRows(rows.take(4), "queued", execution)
        assertEquals(rows.take(4), belowThreshold.visible)
        assertEquals(0, belowThreshold.hiddenCount)
        val atThreshold = FlameHeatmapCalculator.selectVisibleMultiAccountRows(rows.take(5), "idle", execution)
        assertEquals(listOf("idle", "running", "queued"), atThreshold.visible.map { it.accountId })
        assertEquals(2, atThreshold.hiddenCount)
        val overflow = FlameHeatmapCalculator.selectVisibleMultiAccountRows(rows, "active", execution, maxVisibleWhenOverflow = 6)
        assertEquals(listOf("active", "running", "queued", "submitting", "attention", "unknown"), overflow.visible.map { it.accountId })
        assertEquals(1, overflow.hiddenCount)
        assertEquals(2, rows.last().unknownTotalCount)
        val healthy = rows.first()
        for (status in listOf(AccountStatus.AUTH_EXPIRED, AccountStatus.VERIFICATION_REQUIRED, AccountStatus.DOM_BROKEN, AccountStatus.COOLDOWN)) {
            assertTrue(healthy.copy(status = status).hasAttention)
        }
        assertFalse(healthy.hasAttention)
    }

    @Test
    fun inspectorFormatsHistoryTodayAndFutureSeparately() {
        val snapshot = snapshots(
            dailyRows = listOf(row("a", sundayIso, batch = 2, all = 3, manual = 1, failed = 1, unknown = 2)),
            enabled = listOf(AccountEnabledTargetRow("a", "official"), AccountEnabledTargetRow("a", "local")),
            succeeded = listOf(AccountTargetDateRow("a", "local", mondayIso)),
            official = mapOf("official" to lit("official")),
        ).single()
        val today = snapshot.recent14Days.last()
        assertEquals("今日 · 账号 A · 本机 1 · 官方已亮 1", FlameHeatmapCalculator.formatCellInspectorSummary("账号 A", today))
        assertEquals(
            "今日 · 账号 A · 本机成功 1",
            FlameHeatmapCalculator.formatCellInspectorSummary("账号 A", today.copy(officialLitOnlyCount = 0)),
        )
        assertEquals(
            "12-06 · 账号 A · 本机成功 2 · 单发 1 · 失败 1 · 待核对 2",
            FlameHeatmapCalculator.formatCellInspectorSummary("账号 A", snapshot.recent14Days[12]),
        )
        assertEquals("", FlameHeatmapCalculator.formatCellInspectorSummary("账号 A", snapshot.weeksGrid.last()[1]))
    }

    @Test
    fun topSquarePillPrioritizesRunningAndQueuedOverOverflow() {
        assertEquals("2·4", FlameHeatmapCalculator.formatTopSquarePillCount(2, 4, 6))
        assertEquals("2执行", FlameHeatmapCalculator.formatTopSquarePillCount(2, 0, 6))
        assertEquals("4排队", FlameHeatmapCalculator.formatTopSquarePillCount(0, 4, 6))
        assertEquals("+6", FlameHeatmapCalculator.formatTopSquarePillCount(0, 0, 6))
        assertNull(FlameHeatmapCalculator.formatTopSquarePillCount(0, 0, 0))
    }

    private fun snapshots(
        accounts: List<AccountEntity> = listOf(account("a")),
        dailyRows: List<AccountDailyHeatmapRow> = emptyList(),
        enabled: List<AccountEnabledTargetRow> = emptyList(),
        succeeded: List<AccountTargetDateRow> = emptyList(),
        official: Map<String, OfficialSparkLitRecord> = emptyMap(),
        unknownCounts: Map<String, Int> = emptyMap(),
        now: Instant = monday,
        weeks: Int = FlameHeatmapCalculator.DEFAULT_WEEKS,
    ): List<AccountHeatmapSnapshot> = FlameHeatmapCalculator.buildSnapshots(
        accounts, dailyRows, enabled, succeeded, official, unknownCounts, now, weeks,
    )

    @Test
    fun `millisUntilNextMidnightRollover chooses earliest account midnight across timezones`() {
        val utcNow = Instant.parse("2026-12-07T15:59:30Z") // Asia/Shanghai = 2026-12-07 23:59:30
        val accounts = listOf(
            account("utc", "UTC"),
            account("cn", "Asia/Shanghai"),
        )
        val delayMs = FlameHeatmapCalculator.millisUntilNextMidnightRollover(
            accounts = accounts,
            now = utcNow,
            bufferMillis = 1_000L,
        )
        assertEquals(31_000L, delayMs)
    }

    private fun account(id: String, timezone: String = "UTC") =
        AccountEntity(id = id, displayName = id, status = AccountStatus.HEALTHY, timezone = timezone)

    private fun row(
        accountId: String,
        date: String,
        batch: Int,
        all: Int = batch,
        manual: Int = 0,
        failed: Int = 0,
        unknown: Int = 0,
    ) = AccountDailyHeatmapRow(accountId, date, batch, all, manual, failed, unknown)

    private fun lit(targetId: String, accountId: String = "a", date: String = mondayIso) =
        OfficialSparkLitRecord(targetId, accountId, date, litToday = true, scannedAtEpochMs = monday.toEpochMilli())
}
