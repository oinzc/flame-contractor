package io.github.oinzc.flamecontractor.ui.settings

import android.graphics.Bitmap
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oinzc.flamecontractor.core.support.EncodedFeedbackImage
import io.github.oinzc.flamecontractor.core.support.FeedbackAuthorRole
import io.github.oinzc.flamecontractor.core.support.FeedbackCommentItem
import io.github.oinzc.flamecontractor.core.support.FeedbackCommentPostResult
import io.github.oinzc.flamecontractor.core.support.FeedbackDraftStore
import io.github.oinzc.flamecontractor.core.support.FeedbackImageAttachment
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.ui.theme.FlameTheme
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 只操作模拟工单，提交回调在本地替身中结束。 */
class FeedbackReplyComposerTest {
    @get:Rule val compose = createComposeRule()
    private val first = 2_100_000_062
    private val second = first + 1
    private val selected = mutableStateOf<Int?>(first)
    private val field get() = compose.onNode(hasSetTextAction())
    private fun draft(number: Int) =
        FeedbackDraftStore.forReply(InstrumentationRegistry.getInstrumentation().targetContext, number)

    @Before
    @After
    fun resetDrafts() {
        runBlocking {
            for (number in listOf(first, second)) {
                draft(number).clearDraftAsync()
                draft(number).loadImagesAsync()
            }
        }
    }

    private fun select(number: Int?) {
        compose.runOnIdle { selected.value = number }
        compose.waitForIdle()
        if (number != null) {
            compose.waitUntil(timeoutMillis = 5_000) {
                !compose.onNodeWithText("发送回复").fetchSemanticsNode().config
                    .contains(SemanticsProperties.Disabled)
            }
        }
    }

    @Test
    fun backAndReopenKeepsTextAndImagesSeparateUntilConfirmedSuccess() {
        val bytes = ByteArrayOutputStream().use { stream ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, stream)
            stream.toByteArray()
        }
        val image = FeedbackImageAttachment("test.png", "image/png", Base64.getEncoder().encodeToString(bytes), bytes.size)
        draft(first).saveImagesAsync(listOf(EncodedFeedbackImage("mock", image, bytes, 8, 8)))
        var attempts = 0
        var posted = 0
        compose.setContent {
            FlameTheme(ThemePreference(mode = ThemeMode.DARK)) {
                selected.value?.let { number ->
                    key(number) {
                        FeedbackReplyComposer(
                            issueNumber = number,
                            postReply = { text, images ->
                                assertEquals("工单一补充", text)
                                assertEquals(listOf(image), images)
                                if (++attempts == 1) {
                                    FeedbackCommentPostResult.Failure("模拟离线")
                                } else {
                                    FeedbackCommentPostResult.Success(
                                        FeedbackCommentItem(1L, FeedbackAuthorRole.USER, "用户", text),
                                        "成功",
                                    )
                                }
                            },
                            onReplyPosted = { posted++ },
                            onShowNotice = {},
                        )
                    }
                }
            }
        }
        select(first)
        field.performTextInput("工单一补充")
        select(null)
        select(second)
        compose.onNodeWithContentDescription("移除图片").assertDoesNotExist()
        field.performTextInput("另一个工单")
        select(first)
        field.assertTextEquals("工单一补充")
        compose.onNodeWithContentDescription("移除图片").assertExists()
        compose.onNodeWithText("发送回复").performClick()
        compose.onNodeWithText("模拟离线").assertExists()
        select(null)
        select(first)
        field.assertTextEquals("工单一补充")
        compose.onNodeWithText("发送回复").performClick()
        compose.waitForIdle()
        assertEquals(1, posted)
        assertEquals(2, attempts)
        select(null)
        select(first)
        assertTrue(draft(first).loadTextDraft().content.isEmpty())
        assertTrue(runBlocking { draft(first).loadImagesAsync() }.isEmpty())
        compose.onNodeWithContentDescription("移除图片").assertDoesNotExist()
        select(second)
        field.assertTextEquals("另一个工单")
    }
}
