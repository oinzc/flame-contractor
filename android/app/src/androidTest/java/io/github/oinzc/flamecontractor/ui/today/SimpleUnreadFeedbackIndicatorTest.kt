package io.github.oinzc.flamecontractor.ui.today

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.oinzc.flamecontractor.core.support.FeedbackAuthorRole
import io.github.oinzc.flamecontractor.core.support.FeedbackDraftStorage
import io.github.oinzc.flamecontractor.core.support.FeedbackKind
import io.github.oinzc.flamecontractor.core.support.FeedbackSyncSummary
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadStore
import io.github.oinzc.flamecontractor.core.theme.ThemeMode
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.ui.components.FlameFormFactor
import io.github.oinzc.flamecontractor.ui.components.FlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.LocalFlameReducedMotion
import io.github.oinzc.flamecontractor.ui.components.LocalFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.components.resolveFlameWindowLayout
import io.github.oinzc.flamecontractor.ui.theme.FlameTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SimpleUnreadFeedbackIndicatorTest {
    @get:Rule
    val compose = createComposeRule()

    private class MemoryStorage : FeedbackDraftStorage {
        private val strings = LinkedHashMap<String, String>()
        private val booleans = LinkedHashMap<String, Boolean>()

        override fun getString(key: String): String? = strings[key]
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = booleans[key] ?: defaultValue
        override fun contains(key: String): Boolean = strings.containsKey(key) || booleans.containsKey(key)
        override fun edit(block: FeedbackDraftStorage.Editor.() -> Unit) {
            object : FeedbackDraftStorage.Editor {
                override fun putString(key: String, value: String) { strings[key] = value }
                override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
                override fun remove(key: String) { strings.remove(key); booleans.remove(key) }
                override fun clear() { strings.clear(); booleans.clear() }
            }.apply(block)
        }
    }

    private fun sampleState(): TodayUiState = TodayUiState(
        isLoading = false,
        businessDate = "2026-12-29",
        account = AccountEntity(
            id = "default",
            displayName = "测试号",
            status = AccountStatus.HEALTHY,
            enabled = true,
            timezone = "Asia/Shanghai",
            sendWindowStart = "08:00",
            sendWindowEnd = "22:00",
            updatedAt = 1_000L,
        ),
        enabledTargetCount = 3,
        boundEnabledTargetCount = 3,
        succeededTodayCount = 1,
        pendingTargetCount = 2,
    )

    private fun windowLayoutFor(formFactor: FlameFormFactor): FlameWindowLayout = when (formFactor) {
        FlameFormFactor.COMPACT_PORTRAIT -> resolveFlameWindowLayout(390, 844)
        FlameFormFactor.TABLET_LANDSCAPE -> resolveFlameWindowLayout(1024, 720)
        FlameFormFactor.COMPACT_HEIGHT_LANDSCAPE -> resolveFlameWindowLayout(873, 393)
        FlameFormFactor.TABLET_PORTRAIT -> resolveFlameWindowLayout(720, 1024)
    }

    @Test
    fun compactPortraitShowsSettingsDotAndReminderAndClearsAfterMarkRead() {
        val store = FeedbackThreadStore(storage = MemoryStorage(), clockMs = { 10_000_000L })
        store.recordSubmitted(
            issueNumber = 66,
            threadToken = "tok-66",
            title = "收不到回复通知",
            kind = FeedbackKind.BUG,
            issueUrl = null,
            createdAt = "2026-12-29T08:00:00Z",
        )
        store.applySyncSummaries(
            listOf(
                FeedbackSyncSummary(
                    issueNumber = 66,
                    title = "收不到回复通知",
                    state = "open",
                    locked = false,
                    commentCount = 1,
                    latestCommentId = 901L,
                    latestCommentRole = FeedbackAuthorRole.MAINTAINER,
                    latestOtherCommentId = 901L,
                    latestOtherCommentRole = FeedbackAuthorRole.MAINTAINER,
                    latestOtherCommentPreview = "已收到，正在修复",
                ),
            ),
        )
        var openFeedbackClicks = 0

        compose.setContent {
            val unreadCount by store.unreadCount.collectAsState()
            FlameTheme(ThemePreference(mode = ThemeMode.DARK)) {
                CompositionLocalProvider(
                    LocalFlameReducedMotion provides true,
                    LocalFlameWindowLayout provides windowLayoutFor(FlameFormFactor.COMPACT_PORTRAIT),
                ) {
                    SimpleTodayScreen(
                        state = sampleState(),
                        snackbarHostState = remember { SnackbarHostState() },
                        onReloginClick = {},
                        onDismissReloginChoice = {},
                        onChoosePreserveSessionLogin = {},
                        onChooseClearAndRelogin = {},
                        onOpenUnknownReview = {},
                        onDismissUnknownReview = {},
                        onResolveUnknownAsSucceeded = {},
                        onResolveUnknownAsCancelled = {},
                        onOpenCooldownDetail = {},
                        onDismissCooldownDetail = {},
                        onClearCooldown = {},
                        onDismissDomBrokenDialog = {},
                        onDismissUrgentAuthPrompt = {},
                        onConfirmUrgentAuthPrompt = {},
                        onTriggerManualBatch = {},
                        onDismissManualBatchFeedback = {},
                        onOpenTab = {},
                        onOpenFeedback = { openFeedbackClicks++ },
                        unreadFeedbackCount = unreadCount,
                        showTopBar = true,
                    )
                }
            }
        }

        compose.onNodeWithTag(SIMPLE_SETTINGS_UNREAD_DOT_TAG).assertExists()
        compose.onNodeWithContentDescription("设置，有 1 条反馈新回复").assertExists()
        compose.onNodeWithTag(SIMPLE_UNREAD_FEEDBACK_REMINDER_TAG).assertIsDisplayed()
        compose.onNodeWithText("反馈有 1 条新回复 · 查看").assertIsDisplayed().performClick()
        assertEquals(1, openFeedbackClicks)

        // 模拟进入查看并标记已读后立即消除红点与提醒
        compose.runOnIdle { store.markThreadRead(66) }
        compose.waitForIdle()
        compose.onNodeWithTag(SIMPLE_SETTINGS_UNREAD_DOT_TAG).assertDoesNotExist()
        compose.onNodeWithTag(SIMPLE_UNREAD_FEEDBACK_REMINDER_TAG).assertDoesNotExist()
        compose.onNodeWithContentDescription("设置").assertExists()
    }

    @Test
    fun tabletLandscapeHidesDuplicateSettingsDotWhileKeepingInlineReminder() {
        compose.setContent {
            FlameTheme(ThemePreference(mode = ThemeMode.LIGHT)) {
                CompositionLocalProvider(
                    LocalFlameReducedMotion provides true,
                    LocalFlameWindowLayout provides windowLayoutFor(FlameFormFactor.TABLET_LANDSCAPE),
                ) {
                    SimpleTodayScreen(
                        state = sampleState(),
                        snackbarHostState = remember { SnackbarHostState() },
                        onReloginClick = {},
                        onDismissReloginChoice = {},
                        onChoosePreserveSessionLogin = {},
                        onChooseClearAndRelogin = {},
                        onOpenUnknownReview = {},
                        onDismissUnknownReview = {},
                        onResolveUnknownAsSucceeded = {},
                        onResolveUnknownAsCancelled = {},
                        onOpenCooldownDetail = {},
                        onDismissCooldownDetail = {},
                        onClearCooldown = {},
                        onDismissDomBrokenDialog = {},
                        onDismissUrgentAuthPrompt = {},
                        onConfirmUrgentAuthPrompt = {},
                        onTriggerManualBatch = {},
                        onDismissManualBatchFeedback = {},
                        onOpenTab = {},
                        unreadFeedbackCount = 3,
                        showTopBar = true,
                    )
                }
            }
        }

        compose.onNodeWithTag(SIMPLE_SETTINGS_UNREAD_DOT_TAG).assertDoesNotExist()
        compose.onNodeWithContentDescription("问题反馈，有 3 条新回复").assertExists()
        compose.onNodeWithTag(SIMPLE_UNREAD_FEEDBACK_REMINDER_TAG).assertIsDisplayed()
        compose.onNodeWithText("反馈有 3 条新回复 · 查看").assertIsDisplayed()
    }
}
