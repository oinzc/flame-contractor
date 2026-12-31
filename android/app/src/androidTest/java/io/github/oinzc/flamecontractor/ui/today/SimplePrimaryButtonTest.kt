package io.github.oinzc.flamecontractor.ui.today

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.ui.components.LocalFlameReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SimplePrimaryButtonTest {
    @get:Rule
    val compose = createComposeRule()

    private val ready = SimpleActionState.ReadyToSend(0, 19, 19)
    private val completed = SimpleActionState.AllCompletedToday(19, 19, true)
    private val action = mutableStateOf<SimpleActionState>(ready)
    private val state = mutableStateOf(TodayUiState(isLoading = false, businessDate = "2026-12-30"))
    private var activations = 0

    private fun render(
        reduced: Boolean = false,
        rtl: Boolean = false,
        fontScale: Float = 1f,
        widthDp: Int = 220,
        heightDp: Int = 48,
    ): SemanticsNodeInteraction {
        compose.setContent {
            FlameTheme(ThemePreference(mode = if (reduced) ThemeMode.LIGHT else ThemeMode.DARK)) {
                CompositionLocalProvider(
                    LocalFlameReducedMotion provides reduced,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.background(Color.Blue).padding(16.dp)) {
                        SimpleBottomPrimaryButton(
                            actionState = action.value,
                            state = state.value,
                            minHeightDp = heightDp,
                            fillWidth = false,
                            onClick = { activations++ },
                            modifier = Modifier.width(widthDp.dp).testTag("cta"),
                        )
                    }
                }
            }
        }
        return compose.onNodeWithTag("cta")
    }

    private fun SemanticsNodeInteraction.slide(fraction: Float = 1f) = performTouchInput {
        val start = Offset(height / 2f, centerY)
        swipe(start, start + Offset((width - height) * fraction, 0f), durationMillis = 240)
    }

    // 文案由 Canvas 绘制，语义节点本身占满整条轨道。检查实际字形，排除左侧滑块和圆角。
    private fun SemanticsNodeInteraction.assertLightLabelCentered() {
        val pixels = captureToImage().toPixelMap()
        var left = pixels.width
        var right = -1
        var top = pixels.height
        var bottom = -1
        for (x in pixels.height until pixels.width - pixels.height / 2) {
            for (y in 0 until pixels.height) {
                val color = pixels[x, y]
                if (maxOf(color.red, color.green, color.blue) >= 0.5f) continue
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }
        assertTrue("未绘制滑杆文案", right >= left)
        val tolerance = with(compose.density) { 2.dp.toPx() }
        assertEquals("文案水平居中", pixels.width / 2f, (left + right + 1) / 2f, tolerance)
        assertEquals("文案垂直居中", pixels.height / 2f, (top + bottom + 1) / 2f, tolerance)
    }

    @Test
    fun sendAndResendLabelsAreCenteredOnTheWholeTrack() {
        val slider = render(reduced = true, widthDp = 320, heightDp = 64)
        slider.assertLightLabelCentered()
        compose.runOnIdle { action.value = completed }
        slider.assertLightLabelCentered()
    }

    @Test
    fun narrowTrackKeepsLargeResendLabelCentered() {
        action.value = completed
        val slider = render(reduced = true, fontScale = 2f)
        slider.assertTextEquals("今日已续完 · 滑动重发").assertLightLabelCentered()
    }

    @Test
    fun rollingProgressKeepsTheSlashAndTotalFixedAcrossFramesAndDigitCounts() {
        val count = mutableStateOf(9)
        val total = mutableStateOf(16)
        compose.setContent {
            FlameTheme(ThemePreference(mode = ThemeMode.LIGHT)) {
                CompositionLocalProvider(LocalFlameReducedMotion provides false) {
                    Box(Modifier.fillMaxWidth().background(Color.White), contentAlignment = Alignment.Center) {
                        SimpleProgressCount(count.value, total.value, 76.sp, 28.sp)
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        val label = compose.onNodeWithText("/ 16")
        val fixedBounds = label.fetchSemanticsNode().boundsInRoot
        for (next in listOf(10, 13, 14, 15, 16)) {
            compose.runOnIdle { count.value = next }
            repeat(4) { frame ->
                compose.mainClock.advanceTimeBy(32)
                assertEquals("进度 $next 时总数移动", fixedBounds, label.fetchSemanticsNode().boundsInRoot)
                if (next == 10 && frame == 2) {
                    val pixels = compose.onNodeWithContentDescription("10").captureToImage().toPixelMap()
                    val half = pixels.width / 2
                    fun bottom(xs: IntRange) = (pixels.height - 1 downTo 0).first { y ->
                        xs.any { x -> pixels[x, y].red < 0.5f }
                    }
                    val tens = bottom(0 until half)
                    val ones = bottom(half until pixels.width)
                    assertEquals("进位时两位必须同步", tens.toFloat(), ones.toFloat(), with(compose.density) { 3.dp.toPx() })
                }
            }
        }
        compose.mainClock.advanceTimeBy(800)
        assertEquals(fixedBounds, label.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { total.value = 17 }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("/ 17").assertExists()
    }

    @Test
    fun onlyConfirmedSlidesLaunchTheWaveAndReducedMotionSkipsIt() {
        val reduced = mutableStateOf(false)
        var observed: SendWave? = null
        var accelerated = false
        compose.setContent {
            FlameTheme(ThemePreference(mode = ThemeMode.LIGHT)) {
                CompositionLocalProvider(LocalFlameReducedMotion provides reduced.value) {
                    val wave = rememberSendWave()
                    val view = LocalView.current
                    SideEffect {
                        observed = wave
                        accelerated = view.isHardwareAccelerated
                    }
                    CompositionLocalProvider(LocalSendWave provides wave) {
                        Box(
                            Modifier.width(300.dp).height(320.dp).sendWaveSurface(wave).background(Color.White),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            SimpleBottomPrimaryButton(
                                actionState = ready,
                                state = state.value,
                                onClick = { activations++ },
                                modifier = Modifier.testTag("cta"),
                            )
                        }
                    }
                }
            }
        }
        val slider = compose.onNodeWithTag("cta")
        val wave = compose.runOnIdle { checkNotNull(observed) }
        if (accelerated && Build.VERSION.SDK_INT >= 33) assertTrue("水波着色器未启用", wave.hasLens)
        compose.mainClock.autoAdvance = false
        slider.slide(0.6f)
        compose.mainClock.advanceTimeBy(240)
        assertEquals(1f, wave.clock.value)
        assertEquals(0, activations)
        slider.slide()
        compose.mainClock.advanceTimeBy(480)
        assertEquals(1, activations)
        assertTrue(wave.clock.value in 0.01f..0.99f)
        assertTrue(wave.origin.x > with(compose.density) { 150.dp.toPx() })
        compose.mainClock.advanceTimeBy(1800)
        assertEquals(1f, wave.clock.value)
        compose.runOnIdle { reduced.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertNull(observed) }
        slider.slide()
        compose.runOnIdle { assertEquals(2, activations) }
    }

    @Test
    fun tapsShortSlidesAndReversalsNeverSend() {
        val slider = render()
        slider.assertIsEnabled().assertTextEquals("滑动续火 · 还差 19 位")
        slider.performTouchInput {
            click(center)
            click(Offset(height / 2f, centerY))
            swipe(center, centerRight, 180)
        }
        slider.slide(0.89f)
        slider.performTouchInput {
            down(Offset(height / 2f, centerY))
            moveTo(centerRight, 120)
            moveTo(center, 120)
            up()
        }
        slider.performTouchInput {
            down(Offset(height / 2f, centerY))
            moveTo(centerRight, 100)
            cancel()
        }
        compose.runOnIdle { assertEquals(0, activations) }
        slider.slide(0.91f)
        compose.runOnIdle { assertEquals(1, activations) }
    }

    @Test
    fun twoFingersOrVerticalScrollCancelEvenPastThreshold() {
        val slider = render(reduced = true)
        slider.performTouchInput {
            down(0, Offset(height / 2f, centerY))
            down(1, center)
            moveTo(0, centerRight)
            up(1)
            up(0)
        }
        slider.performTouchInput {
            down(Offset(height / 2f, centerY))
            moveBy(Offset(0f, height * 0.45f))
            moveTo(centerRight)
            up()
        }
        compose.runOnIdle { assertEquals(0, activations) }
        slider.slide()
        compose.runOnIdle { assertEquals(1, activations) }
    }

    @Test
    fun actionOrBusinessDayChangeInvalidatesAnInFlightGesture() {
        val slider = render()
        fun hold() = slider.performTouchInput {
            down(Offset(height / 2f, centerY))
            moveTo(centerRight, 160)
        }
        hold()
        compose.runOnIdle { action.value = completed }
        slider.performTouchInput { up() }
        hold()
        compose.runOnIdle { state.value = state.value.copy(businessDate = "2026-12-31") }
        slider.performTouchInput { up() }
        compose.runOnIdle { assertEquals(0, activations) }
        slider.assertTextEquals("今日已续完 · 滑动重发").slide()
        compose.runOnIdle { assertEquals(1, activations) }
        compose.runOnIdle { state.value = state.value.copy(showForceAllConfirmDialog = true) }
        slider.assertIsNotEnabled().slide()
        compose.runOnIdle { state.value = state.value.copy(showForceAllConfirmDialog = false) }
        slider.assertIsEnabled().slide()
        compose.runOnIdle { assertEquals(2, activations) }
    }

    @Test
    fun switchingAccountsAndRefreshingBlockStaleGestures() {
        val account = AccountEntity(
            id = "first", displayName = "测试", status = AccountStatus.HEALTHY, enabled = true,
            timezone = "Asia/Shanghai", sendWindowStart = "08:00", sendWindowEnd = "22:00", updatedAt = 1L,
        )
        state.value = state.value.copy(account = account)
        val slider = render()
        slider.performTouchInput {
            down(Offset(height / 2f, centerY))
            moveTo(centerRight, 160)
        }
        compose.runOnIdle { state.value = state.value.copy(account = account.copy(id = "second")) }
        slider.performTouchInput { up() }
        compose.runOnIdle { state.value = state.value.copy(isLoading = true) }
        slider.assertIsNotEnabled().slide()
        compose.runOnIdle { state.value = state.value.copy(isLoading = false, isResolvingAction = true) }
        slider.assertIsNotEnabled().slide()
        compose.runOnIdle { assertEquals(0, activations) }
        compose.runOnIdle { state.value = state.value.copy(isResolvingAction = false) }
        slider.assertIsEnabled().slide()
        compose.runOnIdle { assertEquals(1, activations) }
    }

    @Test
    fun incompleteResultNeverShowsSuccessAndLargeTextKeepsResendAvailable() {
        action.value = SimpleActionState.Executing(18, 19, "18 / 19")
        val slider = render(fontScale = 2f)
        slider.assertIsNotEnabled()
        compose.runOnIdle { action.value = SimpleActionState.AllCompletedToday(18, 19, false) }
        slider.assertTextEquals("今日已处理 · 滑动重发").assertIsEnabled()
        slider.performTouchInput { click() }
        compose.runOnIdle { assertEquals(0, activations) }
        slider.slide()
        compose.runOnIdle { assertEquals(1, activations) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun rtlAndAccessibleAlternativesUseSameAction() {
        val slider = render(reduced = true, rtl = true)
        slider.slide()
        compose.runOnIdle { assertEquals(0, activations) }
        slider.performTouchInput { swipe(Offset(width - height / 2f, centerY), centerLeft, 240) }
        compose.runOnIdle { assertEquals(1, activations) }
        compose.mainClock.advanceTimeBy(700)
        slider.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, activations) }
        compose.mainClock.advanceTimeBy(700)
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        slider.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(3, activations) }
    }

    @Test
    fun executionOwnsTheEndOfTheTrackAndCannotBeResubmitted() {
        val slider = render()
        // 进度文本和滑块共用同一轨道，静止时不得有原先的分离缺口。
        val pixels = slider.captureToImage().toPixelMap()
        val y = pixels.height * 3 / 4
        val radius = pixels.height / 2
        assertFalse((radius until pixels.width - radius).any { x ->
            val color = pixels[x, y]
            color.blue > maxOf(color.red, color.green) + 0.4f
        })
        compose.mainClock.autoAdvance = false
        slider.slide()
        compose.mainClock.advanceTimeByFrame()
        slider.slide()
        compose.runOnIdle { action.value = SimpleActionState.Submitting() }
        compose.mainClock.advanceTimeByFrame()
        slider.assertIsNotEnabled().assertTextEquals("正在提交…")
        compose.runOnIdle { action.value = SimpleActionState.Executing(0, 19, "0 / 19") }
        compose.mainClock.advanceTimeBy(320)
        slider.assertIsNotEnabled().assertTextEquals("正在续火（0 / 19）").slide()
        compose.runOnIdle { action.value = completed }
        compose.mainClock.advanceTimeBy(120)
        // 只有今日累计，没有实际批次的回执，不应显示成功对勾或锁住重发。
        slider.assertIsEnabled().assertTextEquals("今日已续完 · 滑动重发")
        compose.mainClock.advanceTimeBy(1200)
        slider.assertIsEnabled().assertTextEquals("今日已续完 · 滑动重发")
        compose.runOnIdle { assertEquals(1, activations) }
    }

    @Test
    fun reviewAndQueueRemainTapActions() {
        action.value = SimpleActionState.NeedsUnknownReview(2, "job")
        val button = render()
        button.assertTextEquals("去核对结果（2 位）").performTouchInput { click() }
        compose.runOnIdle { action.value = SimpleActionState.Queued("queue", "续火", "等待中") }
        button.assertTextEquals("取消排队").performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, activations) }
    }
}
