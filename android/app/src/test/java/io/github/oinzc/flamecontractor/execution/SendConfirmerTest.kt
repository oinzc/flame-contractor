package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.data.db.StickerObservation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SendConfirmerTest {

    @Test
    fun stickerReviewDistinguishesNoGrowthFromPending() = runTest {
        val before = mapOf("same.png" to 1)
        suspend fun confirm(pending: Boolean) = SendConfirmer.confirmStickerAfterClick(
            clickResult = mapOf("clicked" to true),
            beforeMultiset = before,
            timeoutMs = 0L,
            clockMs = { 0L },
        ) { StickerPollSample(false, before, pending = pending) }

        assertEquals(review(StickerObservation.NO_GROWTH), confirm(false))
        assertEquals(review(StickerObservation.PENDING), confirm(true))
    }

    private fun review(observation: StickerObservation) =
        StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, observation)

    private val ready: Map<String, Any?> = mapOf(
        "failureMarkerHit" to false,
        "signatures" to listOf("m1"),
        "stickerGeneration" to 1,
        "verifiedReplacement" to false,
        "imSendSucceeded" to false,
        "hasSendingIndicator" to false,
        "uploadOrSendInFlight" to false,
        "uploadOrSendFailed" to false,
        "tempPreviewSignatures" to emptyList<String>(),
        "messageActivity" to false,
    )

    private fun stickerFrame(
        generation: Int,
        count: Int = 1,
        replacement: Boolean = false,
    ) = SendConfirmer.stickerPollSample(
        ready + mapOf(
            "signatures" to List(count) { "m1" },
            "stickerGeneration" to generation,
            "verifiedReplacement" to replacement,
            "imSendSucceeded" to true,
        ),
    )

    private suspend fun replay(
        vararg frames: StickerPollSample,
        click: Map<String, Any?>? = mapOf("clicked" to true),
    ): StickerConfirmation {
        var now = 0L
        var index = 0
        return SendConfirmer.confirmStickerAfterClick(
            clickResult = click,
            beforeMultiset = mapOf("m1" to 1),
            timeoutMs = (frames.size - 1) * 500L,
            clockMs = { now },
            delayFn = { now += it },
        ) { frames[index++] }
    }

    @Test
    fun onlyVerifiedRecycledStickerCanConfirmWithoutGrowth() = runTest {
        val bound = stickerFrame(1, replacement = true)
        val unbound = stickerFrame(1)
        val missing = SendConfirmer.stickerPollSample(null)
        val success = StickerConfirmation(ConfirmOutcome.SUCCEEDED)
        assertEquals(success, replay(bound, bound, bound, bound))
        assertEquals(review(StickerObservation.SEND_HTTP_2XX), replay(unbound, unbound, unbound, unbound))
        assertEquals(review(StickerObservation.SEND_HTTP_2XX), replay(bound, bound, bound, bound, click = null))
        assertEquals(review(StickerObservation.UNSTABLE), replay(bound, bound, bound, unbound))
        assertEquals(review(StickerObservation.PENDING), replay(bound, bound, bound, bound.copy(pending = true)))
        assertEquals(review(StickerObservation.SAMPLE_MISSING), replay(bound, missing, bound, bound))
        assertEquals(review(StickerObservation.FAILURE_SIGNAL), replay(bound, bound, bound, bound.copy(failureMarkerHit = true)))
        assertEquals(success, replay(bound, bound.copy(pending = true), bound, bound, bound, bound))
    }

    @Test
    fun verifiedReplacementSupportsMultiRowRecyclingWhileRejectingUnverifiedRedraws() = runTest {
        suspend fun replayWithBefore(
            before: Map<String, Int>,
            vararg frames: StickerPollSample,
        ): StickerConfirmation {
            var now = 0L
            var index = 0
            return SendConfirmer.confirmStickerAfterClick(
                clickResult = mapOf("clicked" to true),
                beforeMultiset = before,
                timeoutMs = (frames.size - 1) * 500L,
                clockMs = { now },
                delayFn = { now += it },
            ) { frames[index++] }
        }

        val success = StickerConfirmation(ConfirmOutcome.SUCCEEDED)
        // 2 -> 2 回收一条旧行并新增一条绑定新行
        val boundTwo = stickerFrame(1, count = 2, replacement = true)
        assertEquals(success, replayWithBefore(mapOf("m1" to 2), boundTwo, boundTwo, boundTwo, boundTwo))
        // 2 -> 1 回收两条旧行仅保留一条绑定新行
        val boundOne = stickerFrame(1, count = 1, replacement = true)
        assertEquals(success, replayWithBefore(mapOf("m1" to 2), boundOne, boundOne, boundOne, boundOne))
        // 2 -> 2 无绑定历史重绘仍必须待核对
        val unboundTwo = stickerFrame(1, count = 2, replacement = false)
        assertEquals(
            review(StickerObservation.SEND_HTTP_2XX),
            replayWithBefore(mapOf("m1" to 2), unboundTwo, unboundTwo, unboundTwo, unboundTwo),
        )
    }

    @Test
    fun identityConflictImmediatelyLocksAttemptToReviewAndBlocksDraftPublish() = runTest {
        val conflicting = SendConfirmer.stickerPollSample(
            ready + mapOf(
                "signatures" to emptyList<String>(),
                "stickerGeneration" to 2,
                "verifiedReplacement" to false,
                "identityConflict" to true,
            ),
        )
        assertEquals(true, conflicting.identityConflict)
        assertEquals(true, conflicting.blocksDraftPublish)
        val bound = stickerFrame(1, replacement = true)
        assertEquals(
            review(StickerObservation.UNSTABLE),
            replay(bound, conflicting, bound, bound, bound, bound),
        )
    }

    @Test
    fun modelPresentRequiresVerifiedModelGrowthForNetGrowthAndVerifiedReplacementForRecycling() = runTest {
        val asyncGrowthFrame = SendConfirmer.stickerPollSample(
            ready + mapOf(
                "signatures" to listOf("m1", "m1"),
                "stickerGeneration" to 2,
                "verifiedReplacement" to false,
                "verifiedModelGrowth" to true,
                "modelPresent" to true,
            ),
        )
        val unverifiedModelGrowth = SendConfirmer.stickerPollSample(
            ready + mapOf(
                "signatures" to listOf("m1", "m1"),
                "stickerGeneration" to 2,
                "verifiedReplacement" to false,
                "verifiedModelGrowth" to false,
                "modelPresent" to true,
            ),
        )
        val asyncRecycledFrame = SendConfirmer.stickerPollSample(
            ready + mapOf(
                "signatures" to listOf("m1"),
                "stickerGeneration" to 2,
                "verifiedReplacement" to false,
                "verifiedModelGrowth" to true,
                "modelPresent" to true,
            ),
        )

        var capturedGen = -1
        var capturedMultiset: Map<String, Int> = emptyMap()
        var now = 0L
        var idx = 0
        val frames = listOf(asyncGrowthFrame, asyncGrowthFrame, asyncGrowthFrame, asyncGrowthFrame)
        val res = SendConfirmer.confirmStickerAfterClick(
            clickResult = mapOf("clicked" to true),
            beforeMultiset = mapOf("m1" to 1),
            timeoutMs = 2_000L,
            clockMs = { now },
            delayFn = { now += it },
            onConfirmedCandidate = { gen, multiset ->
                capturedGen = gen
                capturedMultiset = multiset
            },
        ) { frames[idx++] }
        assertEquals(StickerConfirmation(ConfirmOutcome.SUCCEEDED), res)
        assertEquals(2, capturedGen)
        assertEquals(mapOf("m1" to 2), capturedMultiset)

        // 有会话模型但未通过模型净增校验（例如异步跨端同步）不得确认
        assertEquals(
            review(StickerObservation.NO_GROWTH),
            replay(unverifiedModelGrowth, unverifiedModelGrowth, unverifiedModelGrowth, unverifiedModelGrowth),
        )
        // 有会话模型且未同步绑定（verifiedReplacement=false），1 -> 1 替换即使 verifiedModelGrowth=true 也不得确认
        assertEquals(
            review(StickerObservation.NO_GROWTH),
            replay(asyncRecycledFrame, asyncRecycledFrame, asyncRecycledFrame, asyncRecycledFrame),
        )
        // 非布尔 modelPresent / verifiedModelGrowth 按样本缺失处理
        assertEquals(
            StickerPollSample(false, emptyMap(), pending = true, sampleMissing = true),
            SendConfirmer.stickerPollSample(ready + ("modelPresent" to "true")),
        )
        assertEquals(
            StickerPollSample(false, emptyMap(), pending = true, sampleMissing = true),
            SendConfirmer.stickerPollSample(ready + ("verifiedModelGrowth" to 1)),
        )
    }

    @Test
    fun dispatchedAnyClickNeverFallsBackToRetryableEvenWhenClickedIsFalse() = runTest {
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(
                mapOf("clicked" to false, "dispatchedAnyClick" to true, "reason" to "sticker_not_found"),
            ),
        )
        assertEquals(
            ClickDispatchOutcome.ABORT_RETRYABLE,
            SendConfirmer.classifyIrreversibleClickResult(
                mapOf("clicked" to false, "dispatchedAnyClick" to false, "reason" to "sticker_not_found"),
            ),
        )
    }

    @Test
    fun rotatingStickerIdentitiesCannotPoolStablePollsEvenWithNetGrowth() = runTest {
        for (count in 2 downTo 1) {
            val frames = (1..6).map { stickerFrame(it, count, replacement = count == 1) }
            assertEquals(review(StickerObservation.UNSTABLE), replay(*frames.toTypedArray()))
            val (first, second) = frames
            assertEquals(review(StickerObservation.UNSTABLE), replay(first, first, second, second, second))
            assertEquals(StickerConfirmation(ConfirmOutcome.SUCCEEDED), replay(first, second, second, second, second))
        }
    }

    @Test
    fun fourthMatchingPollFinishingOutsideWindowIsTooLate() = runTest {
        var now = 0L
        var count = 0
        val result = SendConfirmer.confirmStickerAfterClick(
            clickResult = mapOf("clicked" to true),
            beforeMultiset = mapOf("m1" to 1),
            timeoutMs = 1_500L,
            clockMs = { now },
            delayFn = { now += it },
        ) {
            if (++count == 4) now++
            stickerFrame(1, replacement = true)
        }
        assertEquals(4, count)
        assertEquals(review(StickerObservation.UNSTABLE), result)
    }

    @Test
    fun partialOrReusedStickerBaselineCannotBeTreatedAsAnEmptyChat() {
        val baseline = ready + ("stickerGeneration" to 0)
        assertEquals(mapOf("m1" to 1), SendConfirmer.stickerBaseline(baseline))
        assertEquals(emptyMap<String, Int>(), SendConfirmer.stickerBaseline(baseline + ("signatures" to emptyList<String>())))
        assertEquals(null, SendConfirmer.stickerBaseline(ready))
        for (key in baseline.keys) assertEquals(null, SendConfirmer.stickerBaseline(baseline - key))
    }

    @Test
    fun stickerSampleDecodingKeepsMissingDistinctFromPendingAndNeverExportsInput() = runTest {
        val sample = ready + ("signatures" to listOf("private-fixture.png"))
        suspend fun confirm(snapshot: Map<String, Any?>?) = SendConfirmer.confirmStickerAfterClick(
            clickResult = null,
            beforeMultiset = emptyMap(),
            timeoutMs = 0L,
            clockMs = { 0L },
        ) { SendConfirmer.stickerPollSample(snapshot) }

        val malformed = listOf(
            null, emptyMap(), sample + ("signatures" to listOf(9)), sample + ("signatures" to listOf("")),
            sample + ("stickerGeneration" to 0), sample + ("stickerGeneration" to 1.5),
            sample + ("stickerGeneration" to (1L shl 32) + 1L),
        )
        for (missing in malformed + sample.keys.map { sample - it }) {
            assertEquals(
                StickerPollSample(false, emptyMap(), pending = true, sampleMissing = true),
                SendConfirmer.stickerPollSample(missing),
            )
            assertEquals(review(StickerObservation.SAMPLE_MISSING), confirm(missing))
        }
        for (flag in listOf("hasSendingIndicator", "uploadOrSendInFlight")) {
            assertEquals(review(StickerObservation.PENDING), confirm(sample + (flag to true)))
        }
        assertEquals(review(StickerObservation.PENDING), confirm(sample + ("tempPreviewSignatures" to listOf("temp"))))
        assertEquals(review(StickerObservation.FAILURE_SIGNAL), confirm(sample + ("uploadOrSendFailed" to true)))
        val empty = sample + ("signatures" to emptyList<String>())
        assertEquals(review(StickerObservation.NO_CANDIDATE), confirm(empty))
        assertEquals(review(StickerObservation.SEND_HTTP_2XX), confirm(empty + ("imSendSucceeded" to true)))
        assertEquals(review(StickerObservation.UNSTABLE), confirm(sample))
        assertEquals(review(StickerObservation.FAILURE_SIGNAL), confirm(mapOf("uploadOrSendFailed" to true)))
    }

    @Test
    fun explicitlyMissedStickerClickDoesNotPollOrRecordAReview() = runTest {
        val result = SendConfirmer.confirmStickerAfterClick(
            clickResult = mapOf("clicked" to false),
            beforeMultiset = emptyMap(),
            postClickSettleMs = 800L,
            delayFn = { error("unexpected wait") },
        ) { error("unexpected poll") }
        assertEquals(StickerConfirmation(ConfirmOutcome.RETRYABLE_FAILURE), result)
    }

    @Test
    fun emptyEditorAloneNeverConfirmsEvenWhenClickReturnsOrTimesOut() = runTest {
        for (click in listOf(mapOf("clicked" to true), null)) {
            var now = 0L
            val result = SendConfirmer.confirmTextAfterClick(
                clickResult = click,
                clockMs = { now },
                delayFn = { now += it },
            ) { TextPollSample(failureMarkerHit = false, outgoingTextMatched = false, editorEmpty = true) }
            assertEquals(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, result)
            assertEquals(SendConfirmer.DEFAULT_CONFIRM_TIMEOUT_MS, now)
        }
    }

    @Test
    fun stableOutgoingBubbleAndClearedEditorMustCoexist() {
        val tracker = TextConfirmTracker()
        fun poll(bubble: Boolean = true, empty: Boolean = true) =
            tracker.evaluateTextPoll(false, bubble, empty, timedOut = false)

        repeat(3) { assertEquals(ConfirmOutcome.CONFIRMING_PENDING, poll()) }
        assertEquals(ConfirmOutcome.CONFIRMING_PENDING, poll(bubble = false))
        repeat(3) { assertEquals(ConfirmOutcome.CONFIRMING_PENDING, poll()) }
        assertEquals(ConfirmOutcome.CONFIRMING_PENDING, poll(empty = false))
        repeat(3) { assertEquals(ConfirmOutcome.CONFIRMING_PENDING, poll()) }
        assertEquals(ConfirmOutcome.SUCCEEDED, poll())
    }

    @Test
    fun delayedFailureAfterOptimisticBubbleNeverTriggersAutomaticResend() = runTest {
        var polls = 0
        val result = SendConfirmer.confirmTextAfterClick(
            clickResult = mapOf("clicked" to true),
            clockMs = { polls * 500L },
            delayFn = {},
        ) {
            polls++
            TextPollSample(failureMarkerHit = polls == 4, outgoingTextMatched = true, editorEmpty = true)
        }
        assertEquals(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, result)
        assertEquals(4, polls)
    }

    @Test
    fun stickerMustStaySettledAndDelayedFailureCannotRetry() = runTest {
        suspend fun confirm(vararg polls: StickerPollSample): StickerConfirmation {
            var index = 0
            var now = 0L
            val interval = SendConfirmer.DEFAULT_POLL_INTERVAL_MS
            val outcome = SendConfirmer.confirmStickerAfterClick(
                clickResult = mapOf("clicked" to true),
                beforeMultiset = mapOf("old.png" to 1),
                timeoutMs = interval * (polls.size - 1),
                clockMs = { now },
                delayFn = { now += it },
            ) { polls[index++] }
            assertEquals(polls.size, index)
            return outcome
        }
        val shown = StickerPollSample(false, mapOf("old.png" to 2))
        val another = StickerPollSample(false, mapOf("wave.png" to 1))
        val pending = shown.copy(pending = true)
        val failed = shown.copy(failureMarkerHit = true)
        val missing = StickerPollSample(false, emptyMap())
        val gap = SendConfirmer.stickerPollSample(null)
        assertEquals(review(StickerObservation.FAILURE_SIGNAL), confirm(shown, shown, failed))
        assertEquals(review(StickerObservation.FAILURE_SIGNAL), confirm(gap, shown, failed))
        assertEquals(review(StickerObservation.UNSTABLE), confirm(shown, shown, shown, missing))
        assertEquals(review(StickerObservation.UNSTABLE), confirm(shown, shown, shown, another))
        assertEquals(review(StickerObservation.UNSTABLE), confirm(shown, shown, pending, shown))
        assertEquals(review(StickerObservation.SAMPLE_MISSING), confirm(shown, shown, gap, shown))
        val success = StickerConfirmation(ConfirmOutcome.SUCCEEDED)
        assertEquals(success, confirm(pending, shown, shown, shown, shown))
        assertEquals(success, confirm(shown, shown, gap, shown, shown, shown, shown))
    }

    @Test
    fun returnsUnknownRequiresReviewOnTimeoutWithoutRetrying() {
        val tracker = TextConfirmTracker()
        repeat(3) {
            assertEquals(ConfirmOutcome.CONFIRMING_PENDING, tracker.evaluateTextPoll(false, true, true, false))
        }
        assertEquals(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, tracker.evaluateTextPoll(false, false, false, true))
    }

    @Test
    fun detectsNewStickerMediaBubbleViaMultisetCounterDiffEvenWhenNodeCountConstant() {
        val before = SendConfirmer.toMultiset(listOf("old.png", "heart.png", "wave.png"))
        val after = SendConfirmer.toMultiset(listOf("heart.png", "heart.png", "wave.png"))
        val recycledOnly = SendConfirmer.toMultiset(listOf("heart.png", "wave.png"))
        assertEquals(1, SendConfirmer.diffMediaMultiset(before, after))
        assertEquals(0, SendConfirmer.diffMediaMultiset(before, recycledOnly))
    }

    @Test
    fun clickEvalTimeoutNullNeverReturnsRetryableAndTurnsUnknownOnTimeout() = runTest {
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(null),
        )
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(mapOf("clicked" to true)),
        )
        assertEquals(
            ClickDispatchOutcome.ABORT_RETRYABLE,
            SendConfirmer.classifyIrreversibleClickResult(mapOf("clicked" to false)),
        )
        // 非空但缺少明确 clicked == false（例如空对象、报错对象、null 或非布尔值）绝不可退回可重试
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(emptyMap()),
        )
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(mapOf("error" to "timeout")),
        )
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(mapOf("clicked" to null)),
        )
        assertEquals(
            ClickDispatchOutcome.PROCEED_TO_CONFIRM,
            SendConfirmer.classifyIrreversibleClickResult(mapOf("clicked" to "false")),
        )

        // 1) 文本发送：clickResult == null（求值超时）且未出现成功证据时必须落 UNKNOWN_REQUIRES_REVIEW，绝不重发
        var fakeNow = 1_000L
        var textPolls = 0
        val textTimeoutOutcome = SendConfirmer.confirmTextAfterClick(
            clickResult = null,
            timeoutMs = 1_500L,
            pollIntervalMs = 500L,
            clockMs = { fakeNow },
            delayFn = { ms -> fakeNow += ms },
        ) {
            textPolls += 1
            TextPollSample(failureMarkerHit = false, outgoingTextMatched = false, editorEmpty = false)
        }
        assertEquals(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, textTimeoutOutcome)
        assertEquals(4, textPolls)

        // 2) 点击求值超时，后续持续观察到新增气泡且编辑器已清空，才可判成功
        fakeNow = 1_000L
        val textSucceededOutcome = SendConfirmer.confirmTextAfterClick(
            clickResult = null,
            timeoutMs = 1_500L,
            pollIntervalMs = 500L,
            clockMs = { fakeNow },
            delayFn = { ms -> fakeNow += ms },
        ) {
            TextPollSample(failureMarkerHit = false, outgoingTextMatched = true, editorEmpty = true)
        }
        assertEquals(ConfirmOutcome.SUCCEEDED, textSucceededOutcome)

        // 3) 文本发送：JS 明确回报 clicked == false 时不轮询直接判 RETRYABLE_FAILURE
        var abortedPolls = 0
        val abortedOutcome = SendConfirmer.confirmTextAfterClick(
            clickResult = mapOf("clicked" to false),
            clockMs = { 0L },
            delayFn = {},
        ) {
            abortedPolls += 1
            TextPollSample(failureMarkerHit = false, outgoingTextMatched = false, editorEmpty = false)
        }
        assertEquals(ConfirmOutcome.RETRYABLE_FAILURE, abortedOutcome)
        assertEquals(0, abortedPolls)

        // 4) 表情发送：clickResult == null 且媒体差集未增长时必须落 UNKNOWN_REQUIRES_REVIEW
        val beforeMedia = SendConfirmer.toMultiset(listOf("10:00\u001fsticker:old.png\u001f"))
        fakeNow = 2_000L
        val stickerTimeoutOutcome = SendConfirmer.confirmStickerAfterClick(
            clickResult = null,
            beforeMultiset = beforeMedia,
            postClickSettleMs = 800L,
            timeoutMs = 1_000L,
            pollIntervalMs = 500L,
            clockMs = { fakeNow },
            delayFn = { ms -> fakeNow += ms },
        ) {
            StickerPollSample(failureMarkerHit = false, afterMultiset = beforeMedia)
        }
        assertEquals(review(StickerObservation.NO_GROWTH), stickerTimeoutOutcome)
        assertEquals(3_800L, fakeNow)
    }
}
