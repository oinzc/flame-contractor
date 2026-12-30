package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.data.db.StickerObservation
import kotlin.math.max
import kotlinx.coroutines.delay

enum class ConfirmOutcome {
    CONFIRMING_PENDING,
    SUCCEEDED,
    RETRYABLE_FAILURE,
    UNKNOWN_REQUIRES_REVIEW,
}

enum class ClickDispatchOutcome {
    PROCEED_TO_CONFIRM,
    ABORT_RETRYABLE,
}

data class TextPollSample(
    val failureMarkerHit: Boolean,
    val outgoingTextMatched: Boolean,
    val editorEmpty: Boolean,
)

data class StickerPollSample(
    val failureMarkerHit: Boolean,
    val afterMultiset: Map<String, Int>,
    val pending: Boolean = false,
    val sendObserved: Boolean = false,
    val sampleMissing: Boolean = false,
)

data class StickerConfirmation(
    val outcome: ConfirmOutcome,
    val observation: StickerObservation? = null,
)

/**
 * 输入框清空、单帧乐观气泡都不能独立证明已发送。两项证据必须连续同时出现，
 * 期间任一项消失即重新计数。点击后的失败提示可能属于历史消息，不能据此自动重发。
 */
class TextConfirmTracker {
    private var consecutiveMatches = 0

    fun evaluateTextPoll(
        failureMarkerHit: Boolean,
        outgoingTextMatched: Boolean,
        editorEmpty: Boolean,
        timedOut: Boolean,
    ): ConfirmOutcome {
        if (failureMarkerHit) return ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW
        consecutiveMatches = if (outgoingTextMatched && editorEmpty) consecutiveMatches + 1 else 0
        return when {
            consecutiveMatches >= SendConfirmer.REQUIRED_STABLE_POLLS -> ConfirmOutcome.SUCCEEDED
            timedOut -> ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW
            else -> ConfirmOutcome.CONFIRMING_PENDING
        }
    }
}

/** 表情或图片只能由同一个稳定的新增气泡确认，加载、消失或切换候选都重新观察。 */
internal class MediaConfirmTracker {
    private var lastCandidate: Map<String, Int>? = null
    private var stablePolls = 0

    fun confirmed(candidate: Map<String, Int>?): Boolean {
        stablePolls = when {
            candidate.isNullOrEmpty() -> 0
            lastCandidate != candidate -> 1
            else -> stablePolls + 1
        }
        lastCandidate = candidate
        return stablePolls >= SendConfirmer.REQUIRED_STABLE_POLLS
    }
}

object SendConfirmer {

    // 默认每 500ms 采样一次，含首次采样至少观察 1.5 秒，给延迟失败提示留出时间。
    const val REQUIRED_STABLE_POLLS = 4
    const val DEFAULT_CONFIRM_TIMEOUT_MS = 15_000L
    const val DEFAULT_POLL_INTERVAL_MS = 500L

    /**
     * 不可逆点击求值结果判定：
     * - 仅当 JS 明确回报 `clicked == false`（尚未触发点击）时才允许回退为可重试；
     * - 若求值超时或异常返回 `null`（点击结果未知），绝不退回可重试，必须进入确认轮询并在未证实时落 `UNKNOWN_REQUIRES_REVIEW`。
     */
    fun classifyIrreversibleClickResult(clickResult: Map<String, Any?>?): ClickDispatchOutcome {
        if (clickResult != null && clickResult["clicked"] == false) {
            return ClickDispatchOutcome.ABORT_RETRYABLE
        }
        return ClickDispatchOutcome.PROCEED_TO_CONFIRM
    }

    suspend fun confirmTextAfterClick(
        clickResult: Map<String, Any?>?,
        timeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        clockMs: () -> Long = { System.currentTimeMillis() },
        delayFn: (suspend (Long) -> Unit)? = null,
        baselineAvailable: Boolean = true,
        pollSample: suspend () -> TextPollSample,
    ): ConfirmOutcome {
        if (classifyIrreversibleClickResult(clickResult) == ClickDispatchOutcome.ABORT_RETRYABLE) {
            return ConfirmOutcome.RETRYABLE_FAILURE
        }
        if (!baselineAvailable) return ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW
        val tracker = TextConfirmTracker()
        val deadline = clockMs() + timeoutMs
        while (true) {
            val timedOut = clockMs() >= deadline
            val sample = pollSample()
            val outcome = tracker.evaluateTextPoll(
                failureMarkerHit = sample.failureMarkerHit,
                outgoingTextMatched = sample.outgoingTextMatched,
                editorEmpty = sample.editorEmpty,
                timedOut = timedOut,
            )
            if (outcome != ConfirmOutcome.CONFIRMING_PENDING) {
                return outcome
            }
            if (delayFn != null) delayFn(pollIntervalMs) else delay(pollIntervalMs)
        }
    }

    suspend fun confirmStickerAfterClick(
        clickResult: Map<String, Any?>?,
        beforeMultiset: Map<String, Int>,
        postClickSettleMs: Long = 0L,
        timeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        clockMs: () -> Long = { System.currentTimeMillis() },
        delayFn: (suspend (Long) -> Unit)? = null,
        pollSample: suspend () -> StickerPollSample,
    ): StickerConfirmation {
        if (classifyIrreversibleClickResult(clickResult) == ClickDispatchOutcome.ABORT_RETRYABLE) {
            return StickerConfirmation(ConfirmOutcome.RETRYABLE_FAILURE)
        }
        if (postClickSettleMs > 0L) {
            if (delayFn != null) delayFn(postClickSettleMs) else delay(postClickSettleMs)
        }
        val deadline = clockMs() + timeoutMs
        val tracker = MediaConfirmTracker()
        var sawMissingSample = false
        var sawGrowth = false
        var sawSendResponse = false
        while (true) {
            val sample = pollSample()
            if (sample.failureMarkerHit) {
                return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.FAILURE_SIGNAL)
            }
            val matches = !sample.pending && diffMediaMultiset(beforeMultiset, sample.afterMultiset) > 0
            if (tracker.confirmed(sample.afterMultiset.takeIf { matches })) {
                return StickerConfirmation(ConfirmOutcome.SUCCEEDED)
            }
            val timedOut = clockMs() >= deadline
            // 只复用本轮采样。会话校验中断与求值缺失不可区分，回执也不能替代连续气泡证据。
            sawMissingSample = sawMissingSample || sample.sampleMissing
            sawGrowth = sawGrowth || matches
            sawSendResponse = sawSendResponse || sample.sendObserved
            if (timedOut) {
                val observation = when {
                    sawMissingSample -> StickerObservation.SAMPLE_MISSING
                    sample.pending -> StickerObservation.PENDING
                    sawGrowth -> StickerObservation.UNSTABLE
                    sawSendResponse -> StickerObservation.SEND_HTTP_2XX
                    sample.afterMultiset.isNotEmpty() -> StickerObservation.NO_GROWTH
                    else -> StickerObservation.NO_CANDIDATE
                }
                return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, observation)
            }
            if (delayFn != null) delayFn(pollIntervalMs) else delay(pollIntervalMs)
        }
    }

    fun toMultiset(signatures: Iterable<String>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (sig in signatures) {
            counts[sig] = (counts[sig] ?: 0) + 1
        }
        return counts
    }

    internal fun hasMediaBaseline(snapshot: Map<String, Any?>?): Boolean {
        if (snapshot?.get("failureMarkerHit") !is Boolean) return false
        val values = snapshot["signatures"] ?: snapshot["remoteSignatures"]
        return values is List<*> && values.all { it is String }
    }

    internal fun stickerPollSample(sample: Map<String, Any?>?): StickerPollSample {
        if (sample == null || !hasMediaBaseline(sample)) {
            return StickerPollSample(false, emptyMap(), pending = true, sampleMissing = true)
        }
        return StickerPollSample(
            failureMarkerHit = sample.boolOrDefault("failureMarkerHit") || sample.boolOrDefault("uploadOrSendFailed"),
            afterMultiset = toMultiset(sample.stringListOrEmpty("signatures")),
            pending = sample.boolOrDefault("hasSendingIndicator") || sample.boolOrDefault("uploadOrSendInFlight") ||
                sample.stringListOrEmpty("tempPreviewSignatures").isNotEmpty(),
            sendObserved = sample.boolOrDefault("imSendSucceeded"),
        )
    }

    internal fun textPollSample(snapshot: Map<String, Any?>?): TextPollSample {
        // 缺字段、页面切换或 JS 求值超时都要打断连续确认，不能把未知解释为无失败。
        return TextPollSample(
            failureMarkerHit = snapshot?.get("failureMarkerHit") == true,
            outgoingTextMatched = snapshot?.get("failureMarkerHit") == false &&
                snapshot["outgoingTextMatched"] == true,
            editorEmpty = snapshot?.get("editorEmpty") == true,
        )
    }

    /**
     * 计算发送前后 `isFromMe` 非头像媒体签名多重集的新增条数差集，
     * 即使虚拟列表回收旧节点导致图片总数不变也能精准识别新增气泡。
     */
    fun diffMediaMultiset(
        before: Map<String, Int>,
        after: Map<String, Int>,
    ): Int {
        var added = 0
        for ((signature, afterCount) in after) {
            val beforeCount = before[signature] ?: 0
            added += max(0, afterCount - beforeCount)
        }
        return added
    }
}
