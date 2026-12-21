package io.github.oinzc.flamecontractor.scheduler

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.domain.AccountHealthReducer
import io.github.oinzc.flamecontractor.domain.SendGuard
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

data class TargetDueSchedule(
    val targetId: String,
    val businessDate: LocalDate,
    val isFixedTime: Boolean,
    val baseDueAt: Instant,
    val dueAt: Instant,
    val cutoffAt: Instant,
    val windowStartAt: Instant? = null,
)

enum class LiveScheduledBoundaryFailure {
    CROSSED_MIDNIGHT,
    CONFIG_DISABLED,
    WINDOW_NOT_STARTED,
    WINDOW_EXPIRED,
    RESCHEDULED_FUTURE,
}

data class LiveScheduledBoundaryCheck(
    val allowed: Boolean,
    val effectiveWindowStartAt: Instant? = null,
    val effectiveCutoffAt: Instant? = null,
    val failure: LiveScheduledBoundaryFailure? = null,
)

data class ScheduledTarget(
    val target: ContractTargetEntity,
    val schedule: TargetDueSchedule,
    val effectiveDueAt: Instant,
    val cutoffAt: Instant,
    val isRetry: Boolean = false,
    val isNetworkRetry: Boolean = false,
    val attemptCount: Int = 0,
    val isOfflineCatchup: Boolean = false,
)

data class ScheduleEvaluation(
    val businessDate: LocalDate,
    val evaluatedAt: Instant,
    val shouldTriggerAuthRecheck: Boolean = false,
    val authRecheckAt: Instant? = null,
    val dueTargets: List<ScheduledTarget> = emptyList(),
    val pendingTargets: List<ScheduledTarget> = emptyList(),
    val expiredTargets: List<ScheduledTarget> = emptyList(),
    val nextWakeAt: Instant? = null,
    val earliestDueCutoffAt: Instant? = null,
    val nextWakeCutoffAt: Instant? = null,
)

/**
 * 纯 JVM 每日同日防过窗调度规划器（零 android.* 依赖）。
 *
 * 规则：
 * 1. 禁止跨午夜窗口，严格约束 00:00 <= start < end <= 23:55；
 * 2. 窗口目标按账号级确定性取点 + 0..15m 抖动，在 [windowStart, windowEnd - safetyMargin] 内无末端堆积分布
 *    （按同账号启用窗口好友数与冷却上限自动预留 >= 2m 的批处理余量；同账号未单独设固定时刻的好友共享当日窗口时刻一次唤醒连续续火，
 *    且 5 分钟合批绝不把窗口好友提前拉到 windowStart 之前发出）；
 * 3. 固定时刻享有 60 分钟宽限窗；仅有当日纯断网证据的目标可补发至次日零点前；
 * 4. 仅处理当日 businessDate，跨午夜昨日遗留单据直接失效；
 * 5. FAILED_RETRYABLE 退避 5m / 15m 且严格受 RETRY_MAX_COUNT = 2 与 cutoffAt 限制；
 *    旧单据 NETWORK 顺延 10m 最多 5 次；断网、登录失败和聊天页加载超时分开处理。
 */
object DailySchedulePlanner {

    const val FIXED_TIME_GRACE_MINUTES = 60L
    const val WINDOW_END_SAFETY_MARGIN_MINUTES = 2L
    const val WINDOW_BATCH_STARTUP_BUFFER_SECONDS = 30L
    const val WINDOW_BATCH_PER_TARGET_BUFFER_SECONDS = 10L
    val MAX_WINDOW_END: LocalTime = LocalTime.of(23, 55)
    val RETRY_BACKOFF_MINUTES: List<Long> = listOf(5L, 15L)
    const val NETWORK_DEFER_INTERVAL_MINUTES = 10L
    const val NETWORK_DEFER_MAX_COUNT = 5
    const val AUTH_RECHECK_DELAY_MINUTES = AccountHealthReducer.AUTH_RECHECK_DELAY_MINUTES
    const val BATCH_COALESCE_WINDOW_MINUTES = 5L

    private const val MAX_JITTER_MINUTES = 15
    private val DEFAULT_WINDOW_START: LocalTime = LocalTime.of(20, 0)
    private val DEFAULT_WINDOW_END: LocalTime = LocalTime.of(22, 0)
    private val HHMM_REGEX = Regex("^\\d{2}:\\d{2}$")

    fun validateWindow(startHhmm: String, endHhmm: String): Boolean {
        val start = parseStrictHhmm(startHhmm) ?: return false
        val end = parseStrictHhmm(endHhmm) ?: return false
        return start.isBefore(end) && !end.isAfter(MAX_WINDOW_END)
    }

    fun resolveZoneId(timezone: String?): ZoneId {
        val cleaned = timezone?.trim().orEmpty()
        if (cleaned.isEmpty()) return ZoneId.systemDefault()
        return try {
            ZoneId.of(cleaned)
        } catch (_: Exception) {
            ZoneId.systemDefault()
        }
    }

    fun isWindowTarget(account: AccountEntity, target: ContractTargetEntity): Boolean =
        parseStrictHhmm(target.sendTimeHhmm ?: account.sendTimeHhmm) == null

    internal fun computeWindowSafetyMarginSeconds(
        account: AccountEntity,
        windowBatchTargetCount: Int = 1,
    ): Long {
        val baseMarginSec = WINDOW_END_SAFETY_MARGIN_MINUTES * 60L
        val count = windowBatchTargetCount.coerceAtLeast(1)
        if (count <= 1) return baseMarginSec
        val minCooldown = account.cooldownMinSec.coerceIn(0, 60)
        val maxCooldown = account.cooldownMaxSec.coerceIn(minCooldown, 120).toLong()
        val estimatedBatchSec = WINDOW_BATCH_STARTUP_BUFFER_SECONDS +
            count * WINDOW_BATCH_PER_TARGET_BUFFER_SECONDS +
            (count - 1L) * maxCooldown
        return maxOf(baseMarginSec, estimatedBatchSec)
    }

    fun computeTargetDueTime(
        businessDate: LocalDate,
        account: AccountEntity,
        target: ContractTargetEntity,
        zoneId: ZoneId = ZoneId.systemDefault(),
        windowBatchTargetCount: Int = 1,
    ): TargetDueSchedule {
        val fixedTime = parseStrictHhmm(target.sendTimeHhmm ?: account.sendTimeHhmm)
        if (fixedTime != null) {
            val fixedInstant = ZonedDateTime.of(businessDate, fixedTime, zoneId).toInstant()
            val graceLimit = fixedInstant.plus(Duration.ofMinutes(FIXED_TIME_GRACE_MINUTES))
            val dayLatest = ZonedDateTime.of(businessDate.plusDays(1), LocalTime.MIDNIGHT, zoneId).toInstant()
            val cutoffAt = if (graceLimit.isBefore(dayLatest)) graceLimit else dayLatest
            return TargetDueSchedule(
                targetId = target.id,
                businessDate = businessDate,
                isFixedTime = true,
                baseDueAt = fixedInstant,
                dueAt = fixedInstant,
                cutoffAt = cutoffAt,
                windowStartAt = null,
            )
        }

        val (startTime, endTime) = resolveClampedWindow(account.sendWindowStart, account.sendWindowEnd)
        val startInstant = ZonedDateTime.of(businessDate, startTime, zoneId).toInstant()
        val endInstant = ZonedDateTime.of(businessDate, endTime, zoneId).toInstant()
        val safetyMarginSec = computeWindowSafetyMarginSeconds(account, windowBatchTargetCount)
        val safeMarginCeiling = endInstant.minusSeconds(safetyMarginSec)
            .let { if (it.isBefore(startInstant)) startInstant else it }
        val usableSeconds = Duration.between(startInstant, safeMarginCeiling).seconds.coerceAtLeast(0L)

        // 账号级确定性取点：同账号未单独设固定时刻的好友共享当日同一窗口时刻，避免拆散多次唤醒，
        // 同时按当日窗口目标数与冷却上限预留足够执行余量，先在可用区间内拆分基础跨度与抖动跨度，避免集中堆积在窗口末端。
        val digest = sha256("$businessDate:${account.id}")
        val baseBits = bytesToPositiveLong(digest, 0)
        val jitterBits = bytesToPositiveLong(digest, 8)

        val jitterMaxSec = account.jitterMaxMinutes.coerceIn(0, MAX_JITTER_MINUTES) * 60L
        val effectiveJitterMaxSec = minOf(jitterMaxSec, usableSeconds)
        val baseSpanSec = (usableSeconds - effectiveJitterMaxSec).coerceAtLeast(0L)

        val baseOffsetSec = if (baseSpanSec > 0L) baseBits % (baseSpanSec + 1L) else 0L
        val baseDueAt = startInstant.plusSeconds(baseOffsetSec)

        val jitterSec = if (effectiveJitterMaxSec > 0L) jitterBits % (effectiveJitterMaxSec + 1L) else 0L
        val dueAt = baseDueAt.plusSeconds(jitterSec)

        return TargetDueSchedule(
            targetId = target.id,
            businessDate = businessDate,
            isFixedTime = false,
            baseDueAt = baseDueAt,
            dueAt = dueAt,
            cutoffAt = endInstant,
            windowStartAt = startInstant,
        )
    }

    /**
     * 不可逆发送点击前的实时调度边界复核（不检查当前执行中 job 的每日槽位占用）：
     * 防止在会话定位或准备期间用户缩短/推迟发送窗口、切为未来固定时刻、跨日或停用对象后仍按旧快照点发。
     */
    fun verifyLiveScheduledBoundary(
        now: Instant,
        expectedBusinessDate: LocalDate,
        original: ScheduledTarget,
        liveAccount: AccountEntity?,
        liveEnabledTargets: List<ContractTargetEntity>,
        validTemplateIds: Set<String>? = null,
    ): LiveScheduledBoundaryCheck {
        if (liveAccount == null ||
            !liveAccount.enabled ||
            (liveAccount.status != AccountStatus.RUNNING && liveAccount.status != AccountStatus.HEALTHY)
        ) {
            return LiveScheduledBoundaryCheck(allowed = false, failure = LiveScheduledBoundaryFailure.CONFIG_DISABLED)
        }
        val liveZoneId = resolveZoneId(liveAccount.timezone)
        val liveDate = ZonedDateTime.ofInstant(now, liveZoneId).toLocalDate()
        if (liveDate != expectedBusinessDate) {
            return LiveScheduledBoundaryCheck(allowed = false, failure = LiveScheduledBoundaryFailure.CROSSED_MIDNIGHT)
        }
        if (original.schedule.windowStartAt != null && now.isBefore(original.schedule.windowStartAt)) {
            return LiveScheduledBoundaryCheck(allowed = false, failure = LiveScheduledBoundaryFailure.WINDOW_NOT_STARTED)
        }
        if (!now.isBefore(original.cutoffAt)) {
            return LiveScheduledBoundaryCheck(allowed = false, failure = LiveScheduledBoundaryFailure.WINDOW_EXPIRED)
        }

        val activeTargets = liveEnabledTargets.filter { target ->
            target.enabled &&
                target.deletedAt == null &&
                (validTemplateIds == null || target.templateId?.trim()?.takeIf { it.isNotEmpty() } in validTemplateIds)
        }
        val liveTarget = activeTargets.firstOrNull { it.id == original.target.id }
            ?: return LiveScheduledBoundaryCheck(allowed = false, failure = LiveScheduledBoundaryFailure.CONFIG_DISABLED)

        val activeWindowTargetCount = activeTargets.count { isWindowTarget(liveAccount, it) }
        val liveSchedule = computeTargetDueTime(
            businessDate = expectedBusinessDate,
            account = liveAccount,
            target = liveTarget,
            zoneId = liveZoneId,
            windowBatchTargetCount = activeWindowTargetCount,
        )

        val preservedOriginalSlot = liveSchedule.dueAt == original.schedule.dueAt &&
            liveSchedule.cutoffAt == original.schedule.cutoffAt &&
            liveSchedule.windowStartAt == original.schedule.windowStartAt
        val effectiveCutoffAt = if (original.isOfflineCatchup && preservedOriginalSlot) {
            minOf(original.cutoffAt, expectedBusinessDate.plusDays(1).atStartOfDay(liveZoneId).toInstant())
        } else {
            minOf(original.cutoffAt, liveSchedule.cutoffAt)
        }
        val effectiveWindowStartAt = listOfNotNull(original.schedule.windowStartAt, liveSchedule.windowStartAt).maxOrNull()
        if (effectiveWindowStartAt != null && now.isBefore(effectiveWindowStartAt)) {
            return LiveScheduledBoundaryCheck(
                allowed = false,
                effectiveWindowStartAt = effectiveWindowStartAt,
                effectiveCutoffAt = effectiveCutoffAt,
                failure = LiveScheduledBoundaryFailure.WINDOW_NOT_STARTED,
            )
        }
        if (!now.isBefore(effectiveCutoffAt)) {
            return LiveScheduledBoundaryCheck(
                allowed = false,
                effectiveWindowStartAt = effectiveWindowStartAt,
                effectiveCutoffAt = effectiveCutoffAt,
                failure = LiveScheduledBoundaryFailure.WINDOW_EXPIRED,
            )
        }

        if (liveSchedule.dueAt.isAfter(now) && !preservedOriginalSlot) {
            return LiveScheduledBoundaryCheck(
                allowed = false,
                effectiveWindowStartAt = effectiveWindowStartAt,
                effectiveCutoffAt = effectiveCutoffAt,
                failure = LiveScheduledBoundaryFailure.RESCHEDULED_FUTURE,
            )
        }

        return LiveScheduledBoundaryCheck(
            allowed = true,
            effectiveWindowStartAt = effectiveWindowStartAt,
            effectiveCutoffAt = effectiveCutoffAt,
        )
    }

    internal fun authRecheckAt(account: AccountEntity): Instant? =
        account.pageRecheckAt?.let(Instant::ofEpochMilli)
            ?: if (account.authFailCount == 1) {
                Instant.ofEpochMilli(account.updatedAt).plus(Duration.ofMinutes(AUTH_RECHECK_DELAY_MINUTES))
            } else null

    fun evaluateNow(
        now: Instant,
        account: AccountEntity,
        targets: List<ContractTargetEntity>,
        todayJobs: List<SendJobEntity>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        networkDeferCountToday: Int = 0,
        skipOfficialLitTargetIds: Set<String> = emptySet(),
        validTemplateIds: Set<String>? = null,
        accountNetworkDefer: AccountNetworkDeferState? = null,
    ): ScheduleEvaluation {
        val today = ZonedDateTime.ofInstant(now, zoneId).toLocalDate()
        val todayStr = today.toString()

        if (!account.enabled || account.status != AccountStatus.HEALTHY) {
            return ScheduleEvaluation(
                businessDate = today,
                evaluatedAt = now,
                nextWakeAt = null,
            )
        }

        val authRecheckAt = authRecheckAt(account)
        if (authRecheckAt != null) {
            return if (now.isBefore(authRecheckAt)) {
                ScheduleEvaluation(
                    businessDate = today,
                    evaluatedAt = now,
                    shouldTriggerAuthRecheck = false,
                    authRecheckAt = authRecheckAt,
                    nextWakeAt = authRecheckAt,
                )
            } else {
                ScheduleEvaluation(
                    businessDate = today,
                    evaluatedAt = now,
                    shouldTriggerAuthRecheck = true,
                    authRecheckAt = authRecheckAt,
                    nextWakeAt = null,
                )
            }
        }

        if (account.authFailCount > 1) {
            return ScheduleEvaluation(
                businessDate = today,
                evaluatedAt = now,
                nextWakeAt = null,
            )
        }

        val jobsForToday = todayJobs.filter { it.businessDate == todayStr }
        val jobsByTarget = jobsForToday.groupBy { it.targetId }
        val activeTargets = targets.filter { target ->
            target.enabled &&
                target.deletedAt == null &&
                (validTemplateIds == null || target.templateId?.trim()?.takeIf { it.isNotEmpty() } in validTemplateIds)
        }
        val activeWindowTargetCount = activeTargets.count { isWindowTarget(account, it) }

        val candidates = mutableListOf<ScheduledTarget>()
        val expiredTargets = mutableListOf<ScheduledTarget>()
        val accountRetryAt = accountNetworkDefer?.nextRetryAtEpochMs?.let(Instant::ofEpochMilli)
        val dayLatest = today.plusDays(1).atStartOfDay(zoneId).toInstant()

        for (target in activeTargets) {
            val targetJobsToday = jobsByTarget[target.id].orEmpty()
            if (!SendGuard.canDispatchDaily(targetJobsToday)) {
                continue
            }
            // 可选策略「定时跳过今日抖音已亮火花」开启且已确认今日点亮时跳过，避免重复唤醒循环；
            // 安全顺序：SendGuard 在前，绝不绕过 UNKNOWN_REQUIRES_REVIEW 等硬拦截边界。
            if (target.id in skipOfficialLitTargetIds) {
                continue
            }

            val baseSchedule = computeTargetDueTime(today, account, target, zoneId, activeWindowTargetCount)
            val dailyJob = targetJobsToday.firstOrNull { it.messageSlotId == SendGuard.DAILY_SLOT_ID }

            var scheduledEntry = buildCandidateEntry(
                target = target,
                baseSchedule = baseSchedule,
                dailyJob = dailyJob,
                networkDeferCountToday = networkDeferCountToday,
            ) ?: continue

            val hasOfflineProof = accountNetworkDefer?.matchesSchedule(target.id, baseSchedule) == true
            if (accountRetryAt != null && (hasOfflineProof || !baseSchedule.dueAt.isAfter(now) ||
                    baseSchedule.dueAt.isBefore(accountRetryAt))
            ) {
                scheduledEntry = scheduledEntry.copy(
                    effectiveDueAt = maxOf(scheduledEntry.effectiveDueAt, accountRetryAt),
                    isRetry = true,
                    isNetworkRetry = true,
                )
            }
            if (hasOfflineProof && (!now.isBefore(baseSchedule.cutoffAt) ||
                    !scheduledEntry.effectiveDueAt.isBefore(baseSchedule.cutoffAt))
            ) {
                var catchupAt = maxOf(scheduledEntry.effectiveDueAt, baseSchedule.dueAt, accountRetryAt ?: baseSchedule.cutoffAt)
                if (!catchupAt.isBefore(dayLatest)) {
                    val lastSameDayAttempt = dayLatest.minusSeconds(120)
                    val deferredAt = accountNetworkDefer?.lastDeferredAtEpochMs?.let(Instant::ofEpochMilli) ?: now
                    if (lastSameDayAttempt.isAfter(deferredAt) && !baseSchedule.dueAt.isAfter(lastSameDayAttempt)) {
                        catchupAt = lastSameDayAttempt
                    }
                }
                if (now.isBefore(dayLatest) && catchupAt.isBefore(dayLatest)) {
                    scheduledEntry = scheduledEntry.copy(
                        cutoffAt = dayLatest,
                        effectiveDueAt = catchupAt,
                        isRetry = true,
                        isNetworkRetry = true,
                        isOfflineCatchup = true,
                    )
                }
            }
            if (!now.isBefore(scheduledEntry.cutoffAt) || !scheduledEntry.effectiveDueAt.isBefore(scheduledEntry.cutoffAt)) {
                expiredTargets += scheduledEntry
                continue
            }

            candidates += scheduledEntry
        }

        val sortedCandidates = candidates.sortedWith(
            compareBy<ScheduledTarget>(
                { it.effectiveDueAt },
                { it.target.createdAt },
                { it.target.id },
            ),
        )

        fun isDueOrCoalescable(candidate: ScheduledTarget, at: Instant): Boolean {
            val winStart = candidate.schedule.windowStartAt
            if (winStart != null && at.isBefore(winStart)) return false
            if (!candidate.effectiveDueAt.isAfter(at)) return true
            if (candidate.isOfflineCatchup || (candidate.isNetworkRetry && accountRetryAt?.isAfter(at) == true)) return false
            return !candidate.effectiveDueAt.isAfter(at.plusSeconds(BATCH_COALESCE_WINDOW_MINUTES * 60))
        }
        val hasAnyDueNow = sortedCandidates.any { !it.effectiveDueAt.isAfter(now) && isDueOrCoalescable(it, now) }
        val dueTargets: List<ScheduledTarget>
        val pendingTargets: List<ScheduledTarget>

        if (hasAnyDueNow) {
            dueTargets = sortedCandidates.filter { isDueOrCoalescable(it, now) }
            pendingTargets = sortedCandidates.filterNot { isDueOrCoalescable(it, now) }
        } else {
            dueTargets = emptyList()
            pendingTargets = sortedCandidates
        }

        val nextWakeAt = if (pendingTargets.isNotEmpty()) {
            pendingTargets.minOf { it.effectiveDueAt }
        } else {
            computeNextDayWakeAt(
                tomorrow = today.plusDays(1),
                account = account,
                activeTargets = activeTargets,
                zoneId = zoneId,
                windowBatchTargetCount = activeWindowTargetCount,
            )
        }

        return ScheduleEvaluation(
            businessDate = today,
            evaluatedAt = now,
            shouldTriggerAuthRecheck = false,
            authRecheckAt = null,
            dueTargets = dueTargets,
            pendingTargets = pendingTargets,
            expiredTargets = expiredTargets,
            nextWakeAt = nextWakeAt,
            earliestDueCutoffAt = dueTargets.minOfOrNull { it.cutoffAt },
            nextWakeCutoffAt = if (pendingTargets.isNotEmpty()) {
                val wake = nextWakeAt!!
                pendingTargets.filter { isDueOrCoalescable(it, wake) }.minOfOrNull { it.cutoffAt }
            } else if (nextWakeAt != null) {
                activeTargets.map { computeTargetDueTime(today.plusDays(1), account, it, zoneId, activeWindowTargetCount) }
                    .filter { schedule ->
                        !schedule.dueAt.isAfter(nextWakeAt.plusSeconds(BATCH_COALESCE_WINDOW_MINUTES * 60)) &&
                            (schedule.windowStartAt == null || !nextWakeAt.isBefore(schedule.windowStartAt))
                    }
                    .minOfOrNull { it.cutoffAt }
            } else null,
        )
    }

    private fun buildCandidateEntry(
        target: ContractTargetEntity,
        baseSchedule: TargetDueSchedule,
        dailyJob: SendJobEntity?,
        networkDeferCountToday: Int,
    ): ScheduledTarget? {
        fun clampAfterWindowStart(candidateAt: Instant): Instant =
            baseSchedule.windowStartAt?.let { winStart -> maxOf(candidateAt, winStart) } ?: candidateAt

        if (dailyJob != null && dailyJob.status == JobStatus.FAILED_RETRYABLE) {
            if (dailyJob.failureClass == FailureClass.NETWORK) {
                if (networkDeferCountToday >= NETWORK_DEFER_MAX_COUNT) {
                    return null
                }
                val retryAt = clampAfterWindowStart(
                    Instant.ofEpochMilli(dailyJob.updatedAt)
                        .plus(Duration.ofMinutes(NETWORK_DEFER_INTERVAL_MINUTES)),
                )
                return ScheduledTarget(
                    target = target,
                    schedule = baseSchedule,
                    effectiveDueAt = retryAt,
                    cutoffAt = baseSchedule.cutoffAt,
                    isRetry = true,
                    isNetworkRetry = true,
                    attemptCount = dailyJob.attemptCount,
                )
            }

            if (dailyJob.attemptCount > SendGuard.RETRY_MAX_COUNT) {
                return null
            }
            val backoffIndex = (dailyJob.attemptCount - 1).coerceIn(0, RETRY_BACKOFF_MINUTES.lastIndex)
            val backoffMinutes = RETRY_BACKOFF_MINUTES[backoffIndex]
            val retryAt = clampAfterWindowStart(
                Instant.ofEpochMilli(dailyJob.updatedAt)
                    .plus(Duration.ofMinutes(backoffMinutes)),
            )
            return ScheduledTarget(
                target = target,
                schedule = baseSchedule,
                effectiveDueAt = retryAt,
                cutoffAt = baseSchedule.cutoffAt,
                isRetry = true,
                isNetworkRetry = false,
                attemptCount = dailyJob.attemptCount,
            )
        }

        return ScheduledTarget(
            target = target,
            schedule = baseSchedule,
            effectiveDueAt = baseSchedule.dueAt,
            cutoffAt = baseSchedule.cutoffAt,
            isRetry = false,
            isNetworkRetry = false,
            attemptCount = dailyJob?.attemptCount ?: 0,
        )
    }

    private fun computeNextDayWakeAt(
        tomorrow: LocalDate,
        account: AccountEntity,
        activeTargets: List<ContractTargetEntity>,
        zoneId: ZoneId,
        windowBatchTargetCount: Int,
    ): Instant? {
        if (activeTargets.isEmpty()) return null
        return activeTargets
            .map { computeTargetDueTime(tomorrow, account, it, zoneId, windowBatchTargetCount) }
            .filter { it.dueAt.isBefore(it.cutoffAt) }
            .minOfOrNull { it.dueAt }
    }

    private fun resolveClampedWindow(startHhmm: String, endHhmm: String): Pair<LocalTime, LocalTime> {
        val start = parseStrictHhmm(startHhmm)
        val end = parseStrictHhmm(endHhmm)
        if (start != null && end != null) {
            val clampedEnd = if (end.isAfter(MAX_WINDOW_END)) MAX_WINDOW_END else end
            if (start.isBefore(clampedEnd)) {
                return start to clampedEnd
            }
        }
        return DEFAULT_WINDOW_START to DEFAULT_WINDOW_END
    }

    private fun parseStrictHhmm(raw: String?): LocalTime? {
        val text = raw?.trim() ?: return null
        if (!HHMM_REGEX.matches(text)) return null
        val hour = text.substring(0, 2).toIntOrNull() ?: return null
        val minute = text.substring(3, 5).toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    private fun sha256(input: String): ByteArray =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))

    private fun bytesToPositiveLong(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        return value and Long.MAX_VALUE
    }
}
