package io.github.oinzc.flamecontractor.ui.today

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.ui.components.LocalFlameReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SimplePrimaryButtonTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun completedToExecutingClosesArrowGap() = checkExecutionButton(reducedMotion = false)

    @Test
    fun reducedMotionAlsoClosesArrowGap() = checkExecutionButton(reducedMotion = true)

    private fun checkExecutionButton(reducedMotion: Boolean) {
        val completed = SimpleActionState.AllCompletedToday(19, 19, true)
        val action = mutableStateOf<SimpleActionState>(completed)
        compose.setContent {
            FlameTheme(ThemePreference(mode = ThemeMode.DARK)) {
                CompositionLocalProvider(LocalFlameReducedMotion provides reducedMotion) {
                    Box(Modifier.background(Color.Blue).padding(16.dp)) {
                        SimpleBottomPrimaryButton(
                            actionState = action.value,
                            state = TodayUiState(),
                            minHeightDp = 48,
                            fillWidth = false,
                            onClick = {},
                            modifier = Modifier.width(220.dp).testTag("cta"),
                        )
                    }
                }
            }
        }
        val button = compose.onNodeWithTag("cta")
        // 在文字下方横向取样。只有分离的箭头与主体之间会透出蓝色背景。
        fun hasArrowGap(): Boolean {
            val pixels = button.captureToImage().toPixelMap()
            val y = pixels.height * 3 / 4
            val radius = pixels.height / 2
            return (radius until pixels.width - radius).any { x ->
                val color = pixels[x, y]
                color.blue > maxOf(color.red, color.green) + 0.4f
            }
        }

        button.assertIsEnabled()
        assertTrue("完成态应显示独立箭头", hasArrowGap())
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { action.value = SimpleActionState.Executing(0, 19, "0 / 19") }
        compose.mainClock.advanceTimeByFrame()
        button.assertIsNotEnabled().assertTextEquals("正在续火（0 / 19）")
        assertFalse("进度居中的第一帧不能保留缺口", hasArrowGap())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertFalse("执行中按钮应保持完整", hasArrowGap())

        compose.runOnIdle { action.value = completed }
        button.assertIsEnabled()
        assertTrue("执行结束后应恢复独立箭头", hasArrowGap())
    }
}
