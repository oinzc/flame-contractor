package io.github.oinzc.flamecontractor.ui.today

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ActiveRunSummary
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionReceipt
import io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase
import io.github.oinzc.flamecontractor.ui.components.LocalFlameReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameTheme
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SimpleDotSweepComposeTest {
    @get:Rule val compose = createComposeRule()

    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private val account = AccountEntity(
        id = "offline", displayName = "离线", status = AccountStatus.HEALTHY, enabled = true,
        timezone = "UTC", sendWindowStart = "08:00", sendWindowEnd = "22:00", updatedAt = 1L,
    )
    private val today = LocalDate.now(ZoneOffset.UTC)
    private val done = TodayUiState(
        isLoading = false, businessDate = today.toString(), account = account,
        enabledTargetCount = 16, boundEnabledTargetCount = 16,
        succeededTodayCount = 16, localSucceededTodayCount = 16,
        accountExecution = AccountExecutionSnapshot(account.id),
    )
    private val state = mutableStateOf(done)
    private val reduced = mutableStateOf(false)
    private val ticks = mutableListOf<Int>()
    private val strip get() = compose.onNodeWithContentDescription("查看续火好友列表")
    private lateinit var owner: Owner
    private lateinit var host: View
    private var clicks = 0

    private fun render(dark: Boolean = false, rtl: Boolean = false) {
        owner = compose.runOnUiThread { Owner().apply { lifecycle.currentState = Lifecycle.State.RESUMED } }
        compose.setContent {
            val view = LocalView.current
            val recorder = remember(view) {
                object : View(view.context) {
                    override fun hasWindowFocus() = view.hasWindowFocus()

                    override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                        ticks.add(feedbackConstant)
                        return true
                    }
                }
            }
            SideEffect { host = recorder }
            FlameTheme(ThemePreference(mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides owner,
                    LocalView provides recorder,
                    LocalFlameReducedMotion provides reduced.value,
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.background(if (dark) Color.Black else Color.White)) {
                        val ui = state.value
                        SimpleProgressDotStrip(
                            state = ui,
                            allCompleted = resolveSimpleActionState(ui) is SimpleActionState.AllCompletedToday,
                            isTablet = false,
                            leftAligned = false,
                            onClick = { clicks++ },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun running(id: String) = done.copy(
        accountExecution = done.accountExecution.copy(
            active = ActiveRunSummary(
                id, account.id, ExecutionCommandKind.MANUAL_FORCE_BATCH,
                progressCurrent = 16, progressTotal = 16, startedAtEpochMs = System.currentTimeMillis(),
            ),
        ),
    )

    private fun receipt(id: String) = ExecutionReceipt(
        id, account.id, ExecutionCommandKind.MANUAL_FORCE_BATCH, ExecutionRequestPhase.COMPLETED,
        successCount = 16, finishedAtEpochMs = System.currentTimeMillis(),
    )

    private fun finished(id: String) = done.copy(accountExecution = done.accountExecution.copy(lastReceipt = receipt(id)))

    private fun show(next: TodayUiState, ms: Long = 48) {
        compose.runOnIdle { state.value = next }
        compose.mainClock.advanceTimeBy(ms)
    }

    // 按实际布局像素取样，不读取动效内部状态。16 格均分为两行，每行 8 格。
    private fun pixels(): List<Color> {
        val map = strip.captureToImage().toPixelMap()
        val step = with(compose.density) { 7.dp.roundToPx() + 5.dp.roundToPx() }
        return List(16) { i ->
            val x = map.width / 2 + (2 * (i % 8) - 7) * step / 2
            val y = map.height / 2 + (if (i < 8) -step else step) / 2
            map[x, y]
        }
    }

    private fun checkSweep(dark: Boolean, rtl: Boolean) {
        render(dark, rtl)
        val bounds = strip.fetchSemanticsNode().boundsInRoot
        val original = pixels()
        show(running("first"))
        val result = finished("first")
        show(result.copy(accountExecution = result.accountExecution.copy(active = state.value.accountExecution.active)), 800)
        assertEquals(original, pixels())
        assertTrue(ticks.isEmpty())

        fun assertPeak(expected: IntRange) {
            val frame = pixels()
            val gain = frame.indices.map { frame[it].green - original[it].green }
            val peak = gain.indices.maxBy { gain[it] }
            assertTrue("亮点位置 $peak，增量 $gain", peak in expected && gain[peak] > 0.23f)
            assertTrue("已完成格子变灰", frame.all { it.red > 0.86f && it.red - it.blue > 0.2f })
            assertEquals(bounds, strip.fetchSemanticsNode().boundsInRoot)
            assertTrue(ticks.isEmpty())
        }

        show(result, 112)
        assertPeak(if (rtl) 5..7 else 0..2)
        show(result.copy(maxLocalStreakDays = 7), 208)
        assertPeak(if (rtl) 13..15 else 8..10)
        compose.mainClock.advanceTimeBy(176)
        assertPeak(if (rtl) 8..10 else 13..15)
        compose.mainClock.advanceTimeBy(112)
        assertTrue(ticks.isEmpty())
        compose.mainClock.advanceTimeBy(112)
        assertEquals(original, pixels())
        assertEquals(listOf(HapticFeedbackConstants.CLOCK_TICK), ticks)
        show(result, 800)
        show(result.copy(showForceAllConfirmDialog = true))
        show(result, 800)
        assertEquals(1, ticks.size)
        show(running("second"))
        show(finished("second"), 800)
        assertEquals(List(2) { HapticFeedbackConstants.CLOCK_TICK }, ticks)
        strip.performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun lightSweepRestoresBothRowsBeforeOneTickPerRequest() = checkSweep(dark = false, rtl = false)

    @Test fun darkSweepFollowsRightToLeftReadingOrder() = checkSweep(dark = true, rtl = true)

    @Test
    fun initialHistoryCancelledResendUnconfirmedFailedSkippedAndPartialNeverSweep() {
        state.value = finished("history")
        render()
        val original = pixels()
        show(done.copy(showForceAllConfirmDialog = true))
        show(done, 800)
        for (id in listOf("missing", "failed", "partial", "unknown", "skipped", "cancelled")) {
            show(running(id))
            val r = receipt(id)
            val result = when (id) {
                "failed" -> r.copy(failedCount = 1)
                "partial" -> r.copy(successCount = 15)
                "unknown" -> r.copy(unknownReviewCount = 1)
                "skipped" -> r.copy(skippedCount = 1)
                "cancelled" -> r.copy(phase = ExecutionRequestPhase.CANCELLED)
                else -> null
            }
            show(done.copy(accountExecution = done.accountExecution.copy(lastReceipt = result)), 160)
            assertEquals(id, original, pixels())
            compose.mainClock.advanceTimeBy(800)
        }
        show(running("official"))
        show(finished("official").copy(
            localSucceededTodayCount = 0, officialLitOnlyTodayCount = 16,
            progressLocalSucceededTodayCount = 0, progressOfficialLitOnlyTodayCount = 16,
        ), 800)
        assertTrue(ticks.isEmpty())
    }

    @Test
    fun changingAccountDayOrGoingToBackgroundCancelsTheTickAndNeverReplays() {
        render()
        val original = pixels()
        show(running("account"))
        show(done.copy(account = account.copy(id = "other"), accountExecution = AccountExecutionSnapshot("other")))
        show(finished("account"), 800)
        show(running("date"))
        show(finished("date"), 144)
        show(done.copy(businessDate = today.plusDays(1).toString()))
        show(finished("date"), 800)
        for (pausedDuringSweep in listOf(false, true)) {
            val id = "pause-$pausedDuringSweep"
            show(running(id))
            val result = finished(id)
            if (pausedDuringSweep) show(result, 144)
            compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
            show(result, 800)
            compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
            compose.mainClock.advanceTimeBy(144)
            assertEquals(original, pixels())
            compose.mainClock.advanceTimeBy(800)
        }
        assertTrue(ticks.isEmpty())
        show(running("new"))
        show(finished("new"), 800)
        assertEquals(listOf(HapticFeedbackConstants.CLOCK_TICK), ticks)
    }

    @Test
    fun reducedMotionSuppressesTheEntireEffectAndDisabledHapticsKeepTheLightOnly() {
        reduced.value = true
        render()
        val original = pixels()
        show(running("reduced"))
        show(finished("reduced"), 144)
        assertEquals(original, pixels())
        compose.mainClock.advanceTimeBy(800)
        val wasEnabled = compose.runOnIdle { host.isHapticFeedbackEnabled }
        try {
            compose.runOnIdle {
                reduced.value = false
                host.isHapticFeedbackEnabled = false
            }
            compose.mainClock.advanceTimeBy(800)
            show(running("quiet"))
            show(finished("quiet"), 144)
            assertTrue(pixels() != original)
            compose.mainClock.advanceTimeBy(800)
            assertEquals(original, pixels())
            assertTrue(ticks.isEmpty())
        } finally {
            compose.runOnIdle { host.isHapticFeedbackEnabled = wasEnabled }
        }
    }
}
