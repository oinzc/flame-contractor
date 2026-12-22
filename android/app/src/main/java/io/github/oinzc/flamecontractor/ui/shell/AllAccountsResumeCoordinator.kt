package io.github.oinzc.flamecontractor.ui.shell

import android.content.Context
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitStore
import io.github.oinzc.flamecontractor.core.storage.SchedulePreferencesStore
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionCommandKind
import io.github.oinzc.flamecontractor.execution.ExecutionForegroundService
import io.github.oinzc.flamecontractor.execution.ExecutionRuntimeBus
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import java.time.Instant
import java.time.ZonedDateTime
import java.util.UUID

data class AllAccountsResumePreviewItem(
    val accountId: String,
    val displayName: String,
    val businessDate: String,
    val pendingCount: Int,
    val enabledTargetCount: Int,
    val eligible: Boolean,
    val skipReason: String? = null,
)

data class AllAccountsResumeDispatchResult(
    val submittedCount: Int,
    val failedAccountNames: List<String>,
    val submittedRequests: List<Pair<String, String>> = emptyList(),
)

/**
 * 「一键全账号补发未完成」纯评估与独立派发协调器：
 * - 为每个账号独立评估当日待补好友数与跳过原因（绝不使用全量强制槽位）；
 * - 一次确认后拆分为各账号独立的 `MANUAL_RESUME_BATCH` 请求（各自 `requestId`、各自 `queuedBusinessDate`、
 *   可独立排队与取消排队）。
 */
object AllAccountsResumeCoordinator {

    internal fun evaluateAccount(
        account: AccountEntity,
        businessDate: String,
        enabledTargetCount: Int,
        boundEnabledTargetCount: Int,
        pendingTargetCount: Int,
        hasBlockingTodayJob: Boolean,
        todayUnknownCount: Int,
        execution: AccountExecutionSnapshot,
        isMultiProfileSupported: Boolean,
    ): AllAccountsResumePreviewItem {
        val skipReason = when {
            !isMultiProfileSupported && account.id != DEFAULT_ACCOUNT_ID ->
                "当前 WebView 不支持多账号隔离"
            execution.isRunning || account.status == AccountStatus.RUNNING ->
                "正在执行中"
            execution.isQueued ->
                "已在排队中"
            execution.isSubmitting ->
                "正在提交"
            todayUnknownCount > 0 ->
                "$todayUnknownCount 位今日待核对"
            hasBlockingTodayJob ->
                "存在等待确认的发送"
            account.status == AccountStatus.PENDING_LOGIN ->
                "尚未登录抖音"
            account.status == AccountStatus.AUTH_EXPIRED ->
                "登录态已失效"
            account.status == AccountStatus.VERIFICATION_REQUIRED ->
                "需本人安全验证"
            account.status == AccountStatus.COOLDOWN ->
                "连续失败已熔断"
            account.status == AccountStatus.DOM_BROKEN ->
                "页面结构异常"
            account.status == AccountStatus.PAUSED ->
                "账号已暂停"
            !account.enabled ->
                "续火总开关已关"
            enabledTargetCount == 0 ->
                "暂无启用好友"
            boundEnabledTargetCount == 0 ->
                "启用好友未绑模板"
            pendingTargetCount <= 0 ->
                "今日已全部完成"
            else -> null
        }
        return AllAccountsResumePreviewItem(
            accountId = account.id,
            displayName = account.displayName.ifBlank { "默认抖音号" },
            businessDate = businessDate,
            pendingCount = pendingTargetCount.coerceAtLeast(0),
            enabledTargetCount = enabledTargetCount.coerceAtLeast(0),
            eligible = skipReason == null,
            skipReason = skipReason,
        )
    }

    suspend fun buildPreview(
        database: FlameDatabase,
        accounts: List<AccountEntity>,
        executionSnapshot: ExecutionSnapshot,
        isMultiProfileSupported: Boolean,
        officialSparkLitStore: OfficialSparkLitStore? = OfficialSparkLitStore.globalOrNull(),
        schedulePreferencesStore: SchedulePreferencesStore? = SchedulePreferencesStore.globalOrNull(),
        now: Instant = Instant.now(),
    ): List<AllAccountsResumePreviewItem> {
        val targetDao = database.targetDao()
        val templateDao = database.templateDao()
        val sendJobDao = database.sendJobDao()
        return accounts.map { account ->
            val zoneId = DailySchedulePlanner.resolveZoneId(account.timezone)
            val businessDate = ZonedDateTime.ofInstant(now, zoneId).toLocalDate().toString()
            val enabledTargets = targetDao.listEnabledTargets(account.id)
            val enabledTemplateIds = templateDao.listTemplates(account.id)
                .asSequence()
                .filter { it.enabled }
                .map { it.id }
                .toHashSet()
            val boundTargets = enabledTargets.filter { target ->
                val tplId = target.templateId
                !tplId.isNullOrBlank() && tplId in enabledTemplateIds
            }
            val todayJobs = sendJobDao.listJobsForDate(account.id, businessDate)
            val jobsByTarget = todayJobs.groupBy { it.targetId }
            // 与服务端手动补发（ExecutionServiceStoreOps.planManualMakeupBatch）保持完全一致：
            // 手动补发始终跳过抖音今日已点亮的好友，不受「定时跳过官方已亮」开关影响。
            val makeupPlan = io.github.oinzc.flamecontractor.execution.ExecutionServiceStoreOps
                .planManualMakeupBatch(
                    enabledTargets = boundTargets,
                    jobsByTarget = jobsByTarget,
                    businessDate = businessDate,
                    officialSparkLitStore = officialSparkLitStore,
                )
            var hasBlocking = false
            var unknownCount = 0
            for (target in enabledTargets) {
                val targetJobs = jobsByTarget[target.id].orEmpty()
                if (SendGuard.hasBlockingUnknownOrInflight(targetJobs)) {
                    hasBlocking = true
                }
                if (targetJobs.any { it.status == io.github.oinzc.flamecontractor.data.db.JobStatus.UNKNOWN_REQUIRES_REVIEW }) {
                    unknownCount += 1
                }
            }
            val pendingCount = makeupPlan.targetsToRun.size
            evaluateAccount(
                account = account,
                businessDate = businessDate,
                enabledTargetCount = enabledTargets.size,
                boundEnabledTargetCount = boundTargets.size,
                pendingTargetCount = pendingCount,
                hasBlockingTodayJob = hasBlocking,
                todayUnknownCount = unknownCount,
                execution = executionSnapshot.account(account.id),
                isMultiProfileSupported = isMultiProfileSupported,
            )
        }
    }

    fun dispatchSelected(
        context: Context,
        selectedItems: List<AllAccountsResumePreviewItem>,
        nowMs: Long = System.currentTimeMillis(),
        markSubmitting: (AllAccountsResumePreviewItem, String) -> Boolean = { item, requestId ->
            ExecutionRuntimeBus.markSubmitting(
                accountId = item.accountId,
                requestId = requestId,
                kind = ExecutionCommandKind.MANUAL_RESUME_BATCH,
                label = "补发未完成",
                nowMs = nowMs,
                queuedBusinessDate = item.businessDate,
            )
        },
        rejectSubmitting: (AllAccountsResumePreviewItem, String, String) -> Unit = { item, requestId, msg ->
            ExecutionRuntimeBus.rejectSubmitting(item.accountId, requestId, msg, nowMs)
        },
        submit: (AllAccountsResumePreviewItem, String) -> String? = { item, requestId ->
            ExecutionForegroundService.submitManualResumeBatch(
                context = context,
                accountId = item.accountId,
                reason = "ui_all_accounts_resume",
                requestId = requestId,
                queuedBusinessDate = item.businessDate,
            )
        },
    ): AllAccountsResumeDispatchResult {
        var submitted = 0
        val failedNames = mutableListOf<String>()
        val submittedRequests = mutableListOf<Pair<String, String>>()
        for (item in selectedItems) {
            if (!item.eligible) continue
            val requestId = UUID.randomUUID().toString()
            val marked = markSubmitting(item, requestId)
            val resultId = submit(item, requestId)
            if (resultId != null) {
                submitted += 1
                if (marked) {
                    submittedRequests += item.accountId to requestId
                }
            } else {
                if (marked) {
                    rejectSubmitting(item, requestId, "未能启动执行服务")
                }
                failedNames += item.displayName
            }
        }
        return AllAccountsResumeDispatchResult(
            submittedCount = submitted,
            failedAccountNames = failedNames,
            submittedRequests = submittedRequests,
        )
    }
}
