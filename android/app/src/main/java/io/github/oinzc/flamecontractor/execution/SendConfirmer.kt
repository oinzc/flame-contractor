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
    // 只在本次点击内递增的候选序号。原始消息身份留在页面内。
    val generation: Int = 0,
    val verifiedReplacement: Boolean = false,
    val messageActivity: Boolean = false,
    val identityConflict: Boolean = false,
    val modelPresent: Boolean = false,
    val verifiedModelGrowth: Boolean = false,
) {
    val blocksDraftPublish: Boolean
        get() = sendObserved || pending || failureMarkerHit || sampleMissing || messageActivity ||
            identityConflict || afterMultiset.isNotEmpty()
}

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
    private var lastGeneration = 0
    private var stablePolls = 0

    fun confirmed(candidate: Map<String, Int>?, generation: Int = 0): Boolean {
        stablePolls = when {
            candidate.isNullOrEmpty() -> 0
            lastCandidate != candidate || lastGeneration != generation -> 1
            else -> stablePolls + 1
        }
        lastCandidate = candidate
        lastGeneration = generation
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
        if (clickResult != null &&
            clickResult["clicked"] == false &&
            clickResult["dispatchedAnyClick"] != true
        ) {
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

    internal fun isStickerSampleConfirmed(
        sample: StickerPollSample,
        beforeMultiset: Map<String, Int>,
        clickResult: Map<String, Any?>?,
    ): Boolean {
        if (sample.failureMarkerHit || sample.identityConflict || sample.pending || sample.sampleMissing) {
            return false
        }
        // 同款旧行回收（1->1、2->2、2->1 等）须由页面将本次点击的本地消息与已确认末行绑定；
        // 有会话模型时的净增（0->1、1->2）须通过同步或异步本地新建归因（verifiedReplacement || verifiedModelGrowth）。
        val after = sample.afterMultiset
        val replaced = sample.verifiedReplacement && sample.generation > 0 && clickResult?.get("clicked") == true &&
            after.size == 1 && after.entries.single().let { (signature, count) ->
                count >= 1 && (beforeMultiset[signature] ?: 0) >= 1
            }
        val growth = diffMediaMultiset(beforeMultiset, after) > 0 &&
            (!sample.modelPresent || sample.verifiedReplacement || sample.verifiedModelGrowth)
        return replaced || growth
    }

    suspend fun confirmStickerAfterClick(
        clickResult: Map<String, Any?>?,
        beforeMultiset: Map<String, Int>,
        postClickSettleMs: Long = 0L,
        timeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        clockMs: () -> Long = { System.currentTimeMillis() },
        delayFn: (suspend (Long) -> Unit)? = null,
        onConfirmedCandidate: ((generation: Int, multiset: Map<String, Int>) -> Unit)? = null,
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
        var sawCandidate = false
        var sawSendResponse = false
        while (true) {
            val sample = pollSample()
            if (sample.failureMarkerHit) {
                return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.FAILURE_SIGNAL)
            }
            if (sample.identityConflict) {
                return StickerConfirmation(ConfirmOutcome.UNKNOWN_REQUIRES_REVIEW, StickerObservation.UNSTABLE)
            }
            val after = sample.afterMultiset
            val matches = isStickerSampleConfirmed(sample, beforeMultiset, clickResult)
            val now = clockMs()
            if (tracker.confirmed(after.takeIf { matches }, sample.generation) && now <= deadline) {
                onConfirmedCandidate?.invoke(sample.generation, after)
                return StickerConfirmation(ConfirmOutcome.SUCCEEDED)
            }
            // 只复用本轮采样。会话校验中断与求值缺失不可区分，回执也不能替代连续气泡证据。
            sawMissingSample = sawMissingSample || sample.sampleMissing
            sawCandidate = sawCandidate || matches
            sawSendResponse = sawSendResponse || sample.sendObserved
            if (now >= deadline) {
                val observation = when {
                    sawMissingSample -> StickerObservation.SAMPLE_MISSING
                    sample.pending -> StickerObservation.PENDING
                    sawCandidate -> StickerObservation.UNSTABLE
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

    internal fun stickerBaseline(sample: Map<String, Any?>?): Map<String, Int>? =
        decodeStickerSample(sample, baseline = true).takeUnless { it.sampleMissing }?.afterMultiset

    internal fun stickerPollSample(sample: Map<String, Any?>?): StickerPollSample =
        decodeStickerSample(sample, baseline = false)

    private fun decodeStickerSample(sample: Map<String, Any?>?, baseline: Boolean): StickerPollSample {
        val failed = sample?.get("failureMarkerHit") == true || sample?.get("uploadOrSendFailed") == true
        val signatures = sample?.get("signatures") as? List<*>
        val previews = sample?.get("tempPreviewSignatures") as? List<*>
        val rawGeneration = sample?.get("stickerGeneration") as? Number
        val generation = rawGeneration?.toInt()?.takeIf { it.toDouble() == rawGeneration.toDouble() }
        val rawIdentityConflict = sample?.get("identityConflict")
        val rawModelPresent = sample?.get("modelPresent")
        val rawVerifiedModelGrowth = sample?.get("verifiedModelGrowth")
        if (sample == null || signatures == null || signatures.any { it !is String || it.isBlank() } ||
            generation == null || generation < 0 || (baseline && generation != 0) ||
            (!baseline && signatures.isNotEmpty() && generation == 0) ||
            previews == null || sample["failureMarkerHit"] !is Boolean || sample["hasSendingIndicator"] !is Boolean ||
            sample["uploadOrSendInFlight"] !is Boolean || sample["uploadOrSendFailed"] !is Boolean ||
            sample["imSendSucceeded"] !is Boolean || sample["verifiedReplacement"] !is Boolean ||
            sample["messageActivity"] !is Boolean ||
            (rawIdentityConflict != null && rawIdentityConflict !is Boolean) ||
            (rawModelPresent != null && rawModelPresent !is Boolean) ||
            (rawVerifiedModelGrowth != null && rawVerifiedModelGrowth !is Boolean)
        ) {
            return StickerPollSample(failed, emptyMap(), pending = true, sampleMissing = true)
        }
        return StickerPollSample(
            failureMarkerHit = failed,
            afterMultiset = toMultiset(sample.stringListOrEmpty("signatures")),
            pending = sample.boolOrDefault("hasSendingIndicator") || sample.boolOrDefault("uploadOrSendInFlight") ||
                previews.isNotEmpty(),
            sendObserved = sample.boolOrDefault("imSendSucceeded"),
            generation = generation,
            verifiedReplacement = sample.boolOrDefault("verifiedReplacement"),
            messageActivity = sample.boolOrDefault("messageActivity"),
            identityConflict = rawIdentityConflict == true,
            modelPresent = rawModelPresent == true,
            verifiedModelGrowth = rawVerifiedModelGrowth == true,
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
     * 同款替换的差值为零，不能从数量推断是否为本次新消息。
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
