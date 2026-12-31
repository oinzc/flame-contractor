package io.github.oinzc.flamecontractor.ui.today

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.execution.ActiveRunSummary
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.ExecutionRequestPhase
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import io.github.oinzc.flamecontractor.ui.components.readSystemReducedMotion
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import java.time.Instant
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// 只跟踪本次前台实际见过的批次。运行快照、回执和 Room 今日计数会分开到达。
internal class SimpleCompletionTracker(private val visibleSinceMs: Long) {
    private var observed: ActiveRunSummary? = null

    fun confirmedRequest(state: TodayUiState, nowMs: Long): String? {
        val execution = state.accountExecution
        val account = state.account
        if (account == null || account.id != execution.accountId || state.isLoading ||
            state.showForceAllConfirmDialog || state.isResolvingAction || state.progressUnknownTodayCount != 0 ||
            state.todayUnknownReviewJobs.isNotEmpty()
        ) {
            observed = null
            return null
        }
        val active = execution.active
        if (active != null) {
            // 服务先发布回执再撤下 active。已有回执的快照不能单独证明本页见过执行过程。
            observed = active.takeIf {
                it.accountId == account.id && it.requestId.isNotBlank() && it.progressTotal > 0 &&
                    (it.requestId == observed?.requestId || execution.receiptFor(it.requestId) == null)
            }
            return null
        }
        val run = observed ?: return null
        val receipt = execution.receiptFor(run.requestId) ?: return null
        val batch = when (run.kind) {
            ExecutionCommandKind.MANUAL_RESUME_BATCH, ExecutionCommandKind.SCHEDULED_SEND -> true
            ExecutionCommandKind.MANUAL_FORCE_BATCH -> run.progressTotal == state.enabledTargetCount
            // 登录复检恢复后可在同一请求内执行定时续火，单纯复检和单发测试均不触发。
            ExecutionCommandKind.AUTH_RECHECK -> receipt.batchMode == ExecutionForegroundService.BATCH_MODE_SCHEDULED
            else -> false
        }
        if (!batch || receipt.requestId != run.requestId || receipt.accountId != account.id ||
            run.accountId != account.id || receipt.kind != run.kind || receipt.phase != ExecutionRequestPhase.COMPLETED ||
            receipt.finishedAtEpochMs !in maxOf(visibleSinceMs, run.startedAtEpochMs)..nowMs ||
            receipt.successCount != run.progressTotal || receipt.skippedCount != 0 ||
            receipt.failedCount != 0 || receipt.unknownReviewCount != 0 ||
            !receipt.skipSummary.isNullOrBlank() || !receipt.errorSummary.isNullOrBlank()
        ) {
            observed = null
            return null
        }
        val total = state.enabledTargetCount
        if (!account.enabled || account.status != AccountStatus.HEALTHY || execution.isBusy ||
            state.executionState.running || state.hasBlockingTodayJob || state.pendingTargetCount != 0 ||
            total < 1 || run.progressTotal > total || state.localSucceededTodayCount != total ||
            state.progressLocalSucceededTodayCount != total || state.succeededTodayCount != total ||
            state.officialLitOnlyTodayCount != 0 || state.progressOfficialLitOnlyTodayCount != 0
        ) return null
        val zone = DailySchedulePlanner.resolveZoneId(account.timezone)
        fun onBusinessDay(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString() == state.businessDate
        return run.requestId.takeIf { onBusinessDay(run.startedAtEpochMs) && onBusinessDay(nowMs) }
    }
}

internal class SimpleDotSweep(count: Int) {
    private val steps = (count - 1).coerceIn(1, SIMPLE_MAX_VISIBLE_DOTS - 1)
    private val travelMs = (steps * 28).coerceIn(86, 500)
    val durationMs = travelMs + 200
    var elapsedMs by mutableFloatStateOf(0f)

    // 每格 60 ms 升亮、140 ms 回落，长队列只缩短相邻两格的间隔。
    fun intensity(index: Int): Float {
        val t = elapsedMs - travelMs.toFloat() * index / steps
        if (t <= 0f || t >= 200f) return 0f
        val x = if (t < 60f) t / 60f else (200f - t) / 140f
        return x * x * (3f - 2f * x)
    }
}

internal val LocalSimpleCompletion = staticCompositionLocalOf<SimpleCompletionFeedback?> { null }

// 页面只消费一次成功回执。对勾和方块共用这次确认，各自保留原来的时长。
internal class SimpleCompletionFeedback {
    var showCheck by mutableStateOf(false)
        private set
    var sweep by mutableStateOf<SimpleDotSweep?>(null)
        private set

    suspend fun play(dotCount: Int, onSweepEnd: () -> Unit) = coroutineScope {
        launch {
            showCheck = true
            try {
                delay(650)
            } finally {
                showCheck = false
            }
        }
        // 单好友或隐藏方块时仅显示对勾，不新增收尾触感。
        if (dotCount < 2) return@coroutineScope
        val animation = SimpleDotSweep(dotCount)
        sweep = animation
        try {
            animate(0f, animation.durationMs.toFloat(), animationSpec = tween(animation.durationMs, easing = LinearEasing)) { ms, _ ->
                animation.elapsedMs = ms
            }
            withFrameNanos { }
            onSweepEnd()
        } finally {
            sweep = null
        }
    }
}

@Composable
internal fun rememberSimpleCompletion(state: TodayUiState, showDots: Boolean): SimpleCompletionFeedback? {
    if (state.enabledTargetCount < 1 || rememberReducedMotion() || !LocalWindowInfo.current.isWindowFocused) return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    val latest by rememberUpdatedState(state)
    val current = remember(state.account?.id, state.account?.timezone, state.businessDate, state.enabledTargetCount, showDots) {
        SimpleCompletionFeedback()
    }
    LaunchedEffect(current, lifecycle, view) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val tracker = SimpleCompletionTracker(System.currentTimeMillis())
            var played: String? = null
            snapshotFlow { latest }
                .map { tracker.confirmedRequest(it, System.currentTimeMillis()) }
                .distinctUntilChanged()
                .collectLatest { request ->
                    if (request == null || request == played) return@collectLatest
                    played = request
                    current.play(if (showDots) latest.enabledTargetCount else 0) {
                        // 最后一格恢复成功色后再轻触一次。中断、退后台和移除动画都不补震。
                        if (view.isHapticFeedbackEnabled && view.hasWindowFocus() && !readSystemReducedMotion(view.context) &&
                            tracker.confirmedRequest(latest, System.currentTimeMillis()) == request
                        ) {
                            // TEXT_HANDLE_MOVE 在部分系统会被忽略。只请求一次系统轻点，不绕过触感设置。
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
        }
    }
    return current
}

// 仅在绘制阶段读同一个时钟，保留原有格子、底色和点击区域。柔光在格子裁剪层之外绘制。
internal fun Modifier.simpleDotHighlight(sweep: SimpleDotSweep?, index: Int, color: Color, dark: Boolean): Modifier {
    if (sweep == null) return this
    return drawWithCache {
        val highlight = if (color.red > color.green && color.green > color.blue) {
            if (dark) Color(0xFFFFF1BC) else Color(0xFFFFCF58)
        } else {
            lerp(color, Color.White, if (dark) 0.85f else 0.6f)
        }
        val radius = size.minDimension * 1.05f
        val glow = Brush.radialGradient(
            0.4f to color.copy(alpha = if (dark) 0.52f else 0.34f),
            1f to Color.Transparent,
            radius = radius,
        )
        val corner = CornerRadius(2.dp.toPx())
        onDrawWithContent {
            val strength = sweep.intensity(index)
            if (strength > 0f) drawCircle(glow, radius, alpha = strength)
            drawContent()
            if (strength > 0f) drawRoundRect(highlight, cornerRadius = corner, alpha = strength)
        }
    }
}
