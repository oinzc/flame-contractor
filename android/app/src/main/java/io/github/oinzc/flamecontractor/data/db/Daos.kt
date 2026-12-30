package io.github.oinzc.flamecontractor.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import io.github.oinzc.flamecontractor.domain.LocalStreakCounter
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow

data class TargetSucceededJobCounts(
    @ColumnInfo(name = "target_id")
    val targetId: String,
    @ColumnInfo(name = "total_succeeded")
    val totalSucceeded: Int,
    @ColumnInfo(name = "distinct_business_dates")
    val distinctBusinessDates: Int,
)

data class AccountCountRow(
    val accountId: String,
    val count: Int,
)

data class AccountEnabledTargetRow(
    val accountId: String,
    val targetId: String,
)

data class AccountTargetDateRow(
    val accountId: String,
    val targetId: String,
    val businessDate: String,
)

data class AccountDailyHeatmapRow(
    val accountId: String,
    val businessDate: String,
    val batchSucceededTargetCount: Int,
    val allSucceededTargetCount: Int,
    val manualSucceededTargetCount: Int,
    val failedJobCount: Int,
    val unknownJobCount: Int,
)

@Dao
interface AccountDao {

    @Query("SELECT * FROM accounts WHERE id = :accountId LIMIT 1")
    fun observeAccount(accountId: String = DEFAULT_ACCOUNT_ID): Flow<AccountEntity?>

    @Query("SELECT * FROM accounts WHERE id = :accountId LIMIT 1")
    suspend fun getAccount(accountId: String = DEFAULT_ACCOUNT_ID): AccountEntity?

    @Query("SELECT * FROM accounts ORDER BY created_at ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY created_at ASC")
    suspend fun listAll(): List<AccountEntity>

    @Query("DELETE FROM accounts WHERE id = :accountId")
    suspend fun deleteById(accountId: String)

    @Upsert
    suspend fun upsert(account: AccountEntity)

    @Update
    suspend fun update(account: AccountEntity)

    @Query("UPDATE accounts SET enabled = :enabled, send_window_start = :sendWindowStart, send_window_end = :sendWindowEnd, send_time_hhmm = :sendTimeHhmm, jitter_max_minutes = :jitterMaxMinutes, cooldown_min_sec = :cooldownMinSec, cooldown_max_sec = :cooldownMaxSec, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateScheduleConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET auto_scan_enabled = :autoScanEnabled, auto_scan_interval_hours = :autoScanIntervalHours, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateAutoScanConfig(
        accountId: String,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET enabled = :enabled, send_window_start = :sendWindowStart, send_window_end = :sendWindowEnd, send_time_hhmm = :sendTimeHhmm, jitter_max_minutes = :jitterMaxMinutes, cooldown_min_sec = :cooldownMinSec, cooldown_max_sec = :cooldownMaxSec, auto_scan_enabled = :autoScanEnabled, auto_scan_interval_hours = :autoScanIntervalHours, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateScheduleAndAutoScanConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET display_name = :displayName, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateDisplayName(
        accountId: String,
        displayName: String,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET enabled = :enabled, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateEnabled(
        accountId: String,
        enabled: Boolean,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET status = :status, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateStatus(
        accountId: String,
        status: AccountStatus,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET status = :nextStatus, updated_at = :updatedAt WHERE id = :accountId AND status = :expectedStatus")
    suspend fun updateStatusIfMatches(
        accountId: String,
        expectedStatus: AccountStatus,
        nextStatus: AccountStatus,
        updatedAt: Long,
    ): Int

    @Query("UPDATE accounts SET status = :status, auth_fail_count = :authFailCount, page_load_failures = :pageLoadFailures, page_recheck_at = :pageRecheckAt, last_verified_at = :lastVerifiedAt, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateAuthProbeTransition(
        accountId: String,
        status: AccountStatus,
        authFailCount: Int,
        lastVerifiedAt: Long?,
        updatedAt: Long,
        pageLoadFailures: Int = 0,
        pageRecheckAt: Long? = null,
    )

    @Query("UPDATE accounts SET status = :status, failure_streak = :failureStreak, last_success_at = :lastSuccessAt, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateBatchOutcomeHealth(
        accountId: String,
        status: AccountStatus,
        failureStreak: Int,
        lastSuccessAt: Long?,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET display_name = :displayName, self_uid = :selfUid, douyin_nickname = :douyinNickname, last_verified_at = :lastVerifiedAt, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateLoginIdentitySync(
        accountId: String,
        displayName: String,
        selfUid: String?,
        douyinNickname: String?,
        lastVerifiedAt: Long,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET display_name = :displayName, status = :status, auth_fail_count = :authFailCount, page_load_failures = 0, page_recheck_at = NULL, self_uid = :selfUid, douyin_nickname = :douyinNickname, last_verified_at = :lastVerifiedAt, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateLoginAuthenticatedSync(
        accountId: String,
        displayName: String,
        status: AccountStatus,
        authFailCount: Int,
        selfUid: String?,
        douyinNickname: String?,
        lastVerifiedAt: Long,
        updatedAt: Long,
    )

    @Query("UPDATE accounts SET display_name = :displayName, status = :status, auth_fail_count = :authFailCount, page_load_failures = 0, page_recheck_at = NULL, failure_streak = :failureStreak, self_uid = :selfUid, douyin_nickname = :douyinNickname, last_verified_at = :lastVerifiedAt, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateAccountSwitchReset(
        accountId: String,
        displayName: String,
        status: AccountStatus,
        authFailCount: Int,
        failureStreak: Int,
        selfUid: String?,
        douyinNickname: String?,
        lastVerifiedAt: Long,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE accounts
        SET status = :status,
            auth_fail_count = :authFailCount,
            failure_streak = :failureStreak,
            updated_at = :updatedAt
        WHERE id = :accountId
        """,
    )
    suspend fun updateHealthState(
        accountId: String,
        status: AccountStatus,
        authFailCount: Int,
        failureStreak: Int,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE accounts
        SET self_uid = :selfUid,
            douyin_nickname = :douyinNickname,
            last_verified_at = :verifiedAt,
            updated_at = :verifiedAt
        WHERE id = :accountId
        """,
    )
    suspend fun updateLoginIdentity(
        accountId: String,
        selfUid: String?,
        douyinNickname: String?,
        verifiedAt: Long,
    )

    @Query("UPDATE accounts SET last_success_at = :successAt, updated_at = :successAt WHERE id = :accountId")
    suspend fun updateLastSuccessAt(accountId: String, successAt: Long)

    @Query("UPDATE accounts SET last_auto_scan_attempt_at = :attemptAt, updated_at = :updatedAt WHERE id = :accountId")
    suspend fun updateLastAutoScanAttemptAt(accountId: String, attemptAt: Long, updatedAt: Long)
}

@Dao
interface TargetDao {

    @Query(
        """
        SELECT * FROM contract_targets
        WHERE account_id = :accountId AND deleted_at IS NULL
        ORDER BY created_at ASC
        """,
    )
    fun observeActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): Flow<List<ContractTargetEntity>>

    @Query(
        """
        SELECT account_id AS accountId, id AS targetId
        FROM contract_targets
        WHERE enabled = 1 AND deleted_at IS NULL
        """,
    )
    fun observeEnabledTargetsByAccount(): Flow<List<AccountEnabledTargetRow>>

    @Query(
        """
        SELECT * FROM contract_targets
        WHERE account_id = :accountId AND deleted_at IS NULL
        ORDER BY created_at ASC
        """,
    )
    suspend fun listActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): List<ContractTargetEntity>

    @Query("SELECT * FROM contract_targets WHERE account_id = :accountId ORDER BY created_at ASC")
    suspend fun listAllTargetsIncludingDeleted(accountId: String = DEFAULT_ACCOUNT_ID): List<ContractTargetEntity>

    @Query(
        """
        SELECT * FROM contract_targets
        WHERE account_id = :accountId AND enabled = 1 AND deleted_at IS NULL
        ORDER BY created_at ASC
        """,
    )
    suspend fun listEnabledTargets(accountId: String = DEFAULT_ACCOUNT_ID): List<ContractTargetEntity>

    @Query("SELECT * FROM contract_targets WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ContractTargetEntity?

    @Query(
        """
        SELECT * FROM contract_targets
        WHERE account_id = :accountId AND nickname_snapshot = :nickname
        LIMIT 1
        """,
    )
    suspend fun findByNicknameIncludingDeleted(
        accountId: String,
        nickname: String,
    ): ContractTargetEntity?

    @Query(
        """
        SELECT * FROM contract_targets
        WHERE account_id = :accountId AND platform_user_id = :platformUserId
        LIMIT 1
        """,
    )
    suspend fun findByPlatformUserIdIncludingDeleted(
        accountId: String,
        platformUserId: String,
    ): ContractTargetEntity?

    @Query(
        """
        SELECT * FROM contract_targets
        WHERE account_id = :accountId AND platform_conversation_id = :platformConversationId
        LIMIT 1
        """,
    )
    suspend fun findByPlatformConversationIdIncludingDeleted(
        accountId: String,
        platformConversationId: String,
    ): ContractTargetEntity?

    @Query("SELECT COUNT(*) FROM contract_targets WHERE account_id = :accountId AND deleted_at IS NULL")
    suspend fun countActiveTargets(accountId: String = DEFAULT_ACCOUNT_ID): Int

    @Query("SELECT COUNT(*) FROM contract_targets WHERE template_id = :templateId AND deleted_at IS NULL")
    suspend fun countActiveByTemplate(templateId: String): Int

    @Upsert
    suspend fun upsert(target: ContractTargetEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(target: ContractTargetEntity)

    @Update
    suspend fun update(target: ContractTargetEntity)

    @Query(
        """
        UPDATE contract_targets
        SET deleted_at = :deletedAt,
            enabled = 0,
            updated_at = :deletedAt
        WHERE id = :id
        """,
    )
    suspend fun softDelete(id: String, deletedAt: Long)

    @Query(
        """
        UPDATE contract_targets
        SET deleted_at = NULL,
            enabled = :enabled,
            nickname_snapshot = :nicknameSnapshot,
            platform_user_id = :platformUserId,
            platform_handle = :platformHandle,
            platform_conversation_id = :platformConversationId,
            conversation_type = :conversationType,
            updated_at = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun reviveTarget(
        id: String,
        nicknameSnapshot: String,
        platformUserId: String?,
        platformHandle: String?,
        platformConversationId: String?,
        conversationType: String?,
        enabled: Boolean,
        updatedAt: Long,
    )

    /**
     * 仅更新抖音官方火花快照，严禁修改本机维护的 streak_days。
     */
    @Query(
        """
        UPDATE contract_targets
        SET spark_days = :sparkDays,
            spark_kind = :sparkKind,
            spark_label = :sparkLabel,
            spark_scanned_at = :scannedAt,
            updated_at = :scannedAt
        WHERE id = :id
        """,
    )
    suspend fun updateOfficialSparkSnapshot(
        id: String,
        sparkDays: Int?,
        sparkKind: String?,
        sparkLabel: String?,
        scannedAt: Long,
    )

    @Query(
        """
        UPDATE contract_targets
        SET streak_days = streak_days + 1,
            last_sent_at = :confirmedAt,
            last_confirmed_at = :confirmedAt,
            updated_at = :confirmedAt
        WHERE id = :id
        """,
    )
    suspend fun recordSendConfirmed(id: String, confirmedAt: Long)

    @Query(
        """
        UPDATE contract_targets
        SET last_sent_at = :confirmedAt,
            last_confirmed_at = :confirmedAt,
            updated_at = :confirmedAt
        WHERE id = :id
        """,
    )
    suspend fun touchSendConfirmedTimestampsOnly(id: String, confirmedAt: Long)

    @Query(
        """
        UPDATE contract_targets
        SET streak_days = :streakDays,
            updated_at = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun updateStreakDays(id: String, streakDays: Int, updatedAt: Long)

    @Transaction
    suspend fun recordSendConfirmedOncePerDay(
        id: String,
        confirmedAt: Long,
        zoneId: ZoneId,
    ): Boolean {
        val current = getById(id) ?: return false
        return if (LocalStreakCounter.shouldIncrementStreakForConfirmation(
                previousConfirmedAtEpochMs = current.lastConfirmedAt,
                newConfirmedAtEpochMs = confirmedAt,
                zoneId = zoneId,
            )
        ) {
            recordSendConfirmed(id, confirmedAt)
            true
        } else {
            touchSendConfirmedTimestampsOnly(id, confirmedAt)
            false
        }
    }

    @Query(
        """
        UPDATE contract_targets
        SET platform_user_id = NULL,
            platform_handle = NULL,
            platform_conversation_id = NULL,
            enabled = 0,
            updated_at = :updatedAt
        WHERE account_id = :accountId AND deleted_at IS NULL
        """,
    )
    suspend fun unbindIdentitiesAndDisableAll(accountId: String, updatedAt: Long)

    @Query("DELETE FROM contract_targets WHERE account_id = :accountId")
    suspend fun deleteAllByAccount(accountId: String)
}

@Dao
interface TemplateDao {

    @Query("SELECT * FROM message_templates WHERE account_id = :accountId ORDER BY created_at ASC")
    fun observeTemplates(accountId: String = DEFAULT_ACCOUNT_ID): Flow<List<MessageTemplateEntity>>

    @Query("SELECT * FROM message_templates WHERE account_id = :accountId ORDER BY created_at ASC")
    suspend fun listTemplates(accountId: String = DEFAULT_ACCOUNT_ID): List<MessageTemplateEntity>

    @Query("SELECT * FROM message_templates WHERE id = :id LIMIT 1")
    suspend fun getTemplateById(id: String): MessageTemplateEntity?

    @Query("SELECT COUNT(*) FROM message_templates WHERE account_id = :accountId")
    suspend fun countTemplates(accountId: String = DEFAULT_ACCOUNT_ID): Int

    @Upsert
    suspend fun upsertTemplate(template: MessageTemplateEntity)

    @Update
    suspend fun updateTemplate(template: MessageTemplateEntity)

    @Query("DELETE FROM message_templates WHERE id = :id")
    suspend fun deleteTemplateById(id: String)

    @Query("DELETE FROM message_templates WHERE account_id = :accountId")
    suspend fun deleteAllByAccount(accountId: String)

    @Query("SELECT image_path FROM message_templates WHERE image_path IS NOT NULL AND image_path != ''")
    suspend fun listAllReferencedImagePaths(): List<String>

    @Query("SELECT * FROM template_pool_items WHERE template_id = :templateId ORDER BY created_at ASC, id ASC")
    fun observePoolItems(templateId: String): Flow<List<TemplatePoolItemEntity>>

    @Query("SELECT * FROM template_pool_items WHERE template_id = :templateId ORDER BY created_at ASC, id ASC")
    suspend fun listPoolItems(templateId: String): List<TemplatePoolItemEntity>

    @Query("SELECT * FROM template_pool_items WHERE template_id = :templateId AND enabled = 1")
    suspend fun listEnabledPoolItems(templateId: String): List<TemplatePoolItemEntity>

    @Upsert
    suspend fun upsertPoolItem(item: TemplatePoolItemEntity)

    @Update
    suspend fun updatePoolItem(item: TemplatePoolItemEntity)

    @Query("DELETE FROM template_pool_items WHERE id = :id")
    suspend fun deletePoolItemById(id: String)

    @Query("UPDATE template_pool_items SET last_used_at = :nowEpochMs, updated_at = :nowEpochMs WHERE id = :id")
    suspend fun markPoolItemUsed(id: String, nowEpochMs: Long)
}

@Dao
interface SendJobDao {

    @Query(
        """
        SELECT * FROM send_jobs
        WHERE account_id = :accountId AND business_date = :businessDate
        ORDER BY created_at DESC
        """,
    )
    fun observeJobsForDate(
        accountId: String,
        businessDate: String,
    ): Flow<List<SendJobEntity>>

    @Query(
        """
        SELECT * FROM send_jobs
        WHERE account_id = :accountId AND business_date = :businessDate
        ORDER BY created_at ASC
        """,
    )
    suspend fun listJobsForDate(
        accountId: String,
        businessDate: String,
    ): List<SendJobEntity>

    @Query(
        """
        SELECT * FROM send_jobs
        WHERE account_id = :accountId
          AND target_id = :targetId
          AND business_date = :businessDate
        ORDER BY created_at ASC
        """,
    )
    suspend fun listJobsForTargetDate(
        accountId: String,
        targetId: String,
        businessDate: String,
    ): List<SendJobEntity>

    @Query(
        """
        SELECT * FROM send_jobs
        WHERE account_id = :accountId
          AND target_id = :targetId
          AND business_date = :businessDate
          AND message_slot_id = :slotId
        LIMIT 1
        """,
    )
    suspend fun getJobBySlot(
        accountId: String,
        targetId: String,
        businessDate: String,
        slotId: String,
    ): SendJobEntity?

    @Query("SELECT * FROM send_jobs WHERE id = :id LIMIT 1")
    suspend fun getJobById(id: String): SendJobEntity?

    @Query(
        """
        SELECT * FROM send_jobs
        WHERE account_id = :accountId AND status = :status
        ORDER BY updated_at DESC
        """,
    )
    fun observeJobsByStatus(
        accountId: String,
        status: JobStatus,
    ): Flow<List<SendJobEntity>>

    @Query(
        """
        SELECT * FROM send_jobs
        WHERE account_id = :accountId AND status IN (:statuses)
        ORDER BY updated_at ASC
        """,
    )
    suspend fun listJobsByStatuses(
        accountId: String,
        statuses: List<JobStatus>,
    ): List<SendJobEntity>

    @Query("SELECT * FROM send_jobs WHERE account_id = :accountId ORDER BY created_at DESC LIMIT :limit")
    fun observeRecentJobs(
        accountId: String = DEFAULT_ACCOUNT_ID,
        limit: Int = 50,
    ): Flow<List<SendJobEntity>>

    @Query("SELECT * FROM send_jobs WHERE account_id = :accountId AND business_date >= :sinceDate ORDER BY business_date DESC, created_at DESC")
    fun observeJobsSince(accountId: String, sinceDate: String): Flow<List<SendJobEntity>>

    @Query("SELECT * FROM send_jobs WHERE account_id = :accountId AND business_date >= :sinceDate ORDER BY business_date DESC, created_at DESC")
    suspend fun listJobsSince(accountId: String, sinceDate: String): List<SendJobEntity>

    @Query("SELECT COUNT(*) FROM send_jobs WHERE account_id = :accountId AND status = :status")
    suspend fun countJobsByStatus(accountId: String, status: JobStatus): Int

    @Query(COUNT_NETWORK_DEFERS_FOR_DATE_SQL)
    suspend fun countNetworkDefersForDate(accountId: String, businessDate: String): Int

    @Query(
        """
        SELECT account_id AS accountId, COUNT(*) AS count
        FROM send_jobs
        WHERE status = 'unknown_requires_review'
        GROUP BY account_id
        """,
    )
    fun observeUnknownCountsByAccount(): Flow<List<AccountCountRow>>

    @Query(
        """
        SELECT
            account_id AS accountId,
            business_date AS businessDate,
            COUNT(DISTINCT CASE
                WHEN status = 'succeeded'
                 AND (message_slot_id = 'daily' OR message_slot_id LIKE 'manual_batch:%')
                THEN target_id
            END) AS batchSucceededTargetCount,
            COUNT(DISTINCT CASE
                WHEN status = 'succeeded'
                THEN target_id
            END) AS allSucceededTargetCount,
            COUNT(DISTINCT CASE
                WHEN status = 'succeeded'
                 AND message_slot_id LIKE 'manual:%'
                THEN target_id
            END) AS manualSucceededTargetCount,
            COALESCE(SUM(CASE WHEN status IN ('failed_retryable', 'failed_terminal') THEN 1 ELSE 0 END), 0) AS failedJobCount,
            COALESCE(SUM(CASE WHEN status = 'unknown_requires_review' THEN 1 ELSE 0 END), 0) AS unknownJobCount
        FROM send_jobs
        WHERE business_date >= :sinceDate
        GROUP BY account_id, business_date
        """,
    )
    fun observeDailyHeatmapAggregatesSince(sinceDate: String): Flow<List<AccountDailyHeatmapRow>>

    @Query(
        """
        SELECT DISTINCT account_id AS accountId, target_id AS targetId, business_date AS businessDate
        FROM send_jobs
        WHERE business_date >= :sinceDate
          AND status = 'succeeded'
        """,
    )
    fun observeSucceededTargetsSince(sinceDate: String): Flow<List<AccountTargetDateRow>>

    @Query("SELECT * FROM send_jobs WHERE account_id = :accountId ORDER BY business_date ASC, created_at ASC")
    suspend fun listAllJobs(accountId: String = DEFAULT_ACCOUNT_ID): List<SendJobEntity>

    @Query("SELECT a.* FROM send_attempts a INNER JOIN send_jobs j ON a.job_id = j.id WHERE j.account_id = :accountId ORDER BY a.started_at ASC, a.attempt_no ASC")
    suspend fun listAllAttemptsForAccount(accountId: String = DEFAULT_ACCOUNT_ID): List<SendAttemptEntity>

    @Query(
        """
        SELECT a.*
        FROM (
            SELECT id, created_at
            FROM send_jobs
            WHERE account_id = :accountId
            ORDER BY created_at DESC, id
            LIMIT :recentJobLimit
        ) j
        JOIN send_attempts a ON a.job_id = j.id
        ORDER BY a.started_at DESC, j.created_at DESC, j.id, a.attempt_no
        LIMIT :limit
        """,
    )
    suspend fun listRecentAttemptsByAccount(accountId: String, recentJobLimit: Int, limit: Int): List<SendAttemptEntity>

    @Upsert
    suspend fun upsertJob(job: SendJobEntity)

    @Upsert
    suspend fun upsertAttempt(attempt: SendAttemptEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(job: SendJobEntity): Long

    @Update
    suspend fun updateJob(job: SendJobEntity)

    @Query(
        """
        UPDATE send_jobs
        SET status = :status,
            failure_class = :failureClass,
            summary_detail = :summaryDetail,
            confirmed_at = :confirmedAt,
            updated_at = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun updateJobOutcome(
        id: String,
        status: JobStatus,
        failureClass: FailureClass?,
        summaryDetail: String?,
        confirmedAt: Long?,
        updatedAt: Long,
    )

    // Room wraps these defaults in a real transaction. Reuse the mapped queries so existing
    // SendJobDao implementations can still implement the original set of abstract methods.
    @Transaction
    suspend fun updateJobOutcomeIfStatus(
        accountId: String,
        id: String,
        expectedStatuses: List<JobStatus>,
        status: JobStatus,
        failureClass: FailureClass?,
        summaryDetail: String?,
        confirmedAt: Long?,
        updatedAt: Long,
    ): Int {
        matchingJob(accountId, id, expectedStatuses) ?: return 0
        updateJobOutcome(id, status, failureClass, summaryDetail, confirmedAt, updatedAt)
        return 1
    }

    @Transaction
    suspend fun updateJobStatusIfExpected(
        accountId: String,
        id: String,
        expectedStatuses: List<JobStatus>,
        status: JobStatus,
        updatedAt: Long,
    ): Int {
        val job = matchingJob(accountId, id, expectedStatuses) ?: return 0
        updateJob(job.copy(status = status, updatedAt = updatedAt))
        return 1
    }

    @Transaction
    suspend fun updateAttemptOutcomeIfStatus(
        accountId: String,
        jobId: String,
        attemptNo: Int,
        expectedStatuses: List<AttemptStatus>,
        status: AttemptStatus,
        failureClass: FailureClass?,
        inputMethodUsed: String?,
        errorCode: String?,
        finishedAt: Long?,
        stage: String? = null,
    ): Int {
        if (getJobById(jobId)?.accountId != accountId) return 0
        val attempt = listAttemptsForJob(jobId).firstOrNull {
            it.attemptNo == attemptNo && it.status in expectedStatuses
        } ?: return 0
        updateAttempt(attempt.copy(
            stage = stage ?: attempt.stage,
            status = status,
            failureClass = failureClass,
            inputMethodUsed = inputMethodUsed ?: attempt.inputMethodUsed,
            errorCode = errorCode,
            finishedAt = finishedAt,
        ))
        return 1
    }

    @Transaction
    suspend fun transitionJobAndAttemptToConfirming(
        accountId: String,
        jobId: String,
        attemptNo: Int,
        expectedStatuses: List<JobStatus>,
        inputMethodUsed: String,
        updatedAt: Long,
    ): Boolean {
        require(JobStatus.CONFIRMING !in expectedStatuses)
        val job = matchingJob(accountId, jobId, expectedStatuses) ?: return false
        val attempt = latestRunningAttempt(jobId, attemptNo) ?: return false
        updateJob(job.copy(status = JobStatus.CONFIRMING, updatedAt = updatedAt))
        updateAttempt(attempt.copy(stage = "confirming", inputMethodUsed = inputMethodUsed))
        return true
    }

    @Transaction
    suspend fun finalizeJobAndAttemptCas(
        accountId: String,
        jobId: String,
        attemptNo: Int,
        expectedStatuses: List<JobStatus>,
        status: JobStatus,
        failureClass: FailureClass?,
        summaryDetail: String?,
        updatedAt: Long,
        inputMethodUsed: String? = null,
        errorCode: String? = failureClass?.wireValue,
        stickerObservation: StickerObservation? = null,
    ): Boolean {
        require(status == JobStatus.FAILED_RETRYABLE || status == JobStatus.FAILED_TERMINAL ||
            status == JobStatus.UNKNOWN_REQUIRES_REVIEW || status == JobStatus.CANCELLED)
        val attempt = latestRunningAttempt(jobId, attemptNo) ?: return false
        return finalizeMatchedAttempt(
            accountId, attempt, expectedStatuses, status, failureClass, summaryDetail,
            confirmedAt = null, updatedAt = updatedAt, inputMethodUsed = inputMethodUsed, errorCode = errorCode,
            stickerObservation = stickerObservation,
        )
    }

    /**
     * 不可逆发送点击前因窗口推迟或计划顺延而取消本次尝试时，事务性将 `daily` 槽位恢复到本次分配前的
     * 可调度状态与重试计数，避免写入终态 `CANCELLED` 导致当天新窗口到来时被 SendGuard 永久跳过。
     */
    @Transaction
    suspend fun deferJobAndAttemptCas(
        accountId: String,
        jobId: String,
        attemptNo: Int,
        expectedStatuses: List<JobStatus>,
        restoreStatus: JobStatus,
        restoreAttemptCount: Int,
        restoreFailureClass: FailureClass?,
        restoreUpdatedAt: Long,
        summaryDetail: String?,
        errorCode: String?,
        finishedAt: Long,
    ): Boolean {
        require(restoreStatus == JobStatus.SCHEDULED || restoreStatus == JobStatus.FAILED_RETRYABLE)
        val job = matchingJob(accountId, jobId, expectedStatuses) ?: return false
        val attempt = latestRunningAttempt(jobId, attemptNo) ?: return false
        updateJob(
            job.copy(
                status = restoreStatus,
                attemptCount = restoreAttemptCount,
                failureClass = restoreFailureClass,
                summaryDetail = summaryDetail,
                updatedAt = restoreUpdatedAt,
            ),
        )
        updateAttempt(
            attempt.copy(
                status = AttemptStatus.FAILED,
                failureClass = null,
                errorCode = errorCode,
                finishedAt = finishedAt,
            ),
        )
        return true
    }

    /** `targetDao` must come from the same FlameDatabase instance as this DAO. */
    @Transaction
    suspend fun finalizeConfirmedSuccessCas(
        accountId: String,
        jobId: String,
        attemptNo: Int,
        expectedStatuses: List<JobStatus>,
        summaryDetail: String?,
        confirmedAt: Long,
        zoneId: ZoneId,
        targetDao: TargetDao,
        updatedAt: Long = confirmedAt,
        inputMethodUsed: String? = null,
    ): Boolean {
        val job = matchingJob(accountId, jobId, expectedStatuses) ?: return false
        val attempt = latestRunningAttempt(jobId, attemptNo) ?: return false
        if (targetDao.getById(job.targetId)?.accountId != accountId) return false
        if (!finalizeMatchedAttempt(
                accountId, attempt, expectedStatuses, JobStatus.SUCCEEDED, failureClass = null, summaryDetail,
                confirmedAt, updatedAt, inputMethodUsed, errorCode = null,
            )
        ) return false
        targetDao.recordSendConfirmedOncePerDay(job.targetId, confirmedAt, zoneId)
        return true
    }

    private suspend fun matchingJob(accountId: String, id: String, expectedStatuses: List<JobStatus>): SendJobEntity? =
        getJobById(id)?.takeIf { it.accountId == accountId && it.status in expectedStatuses }

    private suspend fun latestRunningAttempt(jobId: String, attemptNo: Int): SendAttemptEntity? =
        listAttemptsForJob(jobId).lastOrNull()?.takeIf {
            it.attemptNo == attemptNo && it.status == AttemptStatus.RUNNING && it.finishedAt == null
        }

    private suspend fun finalizeMatchedAttempt(
        accountId: String,
        attempt: SendAttemptEntity,
        expectedStatuses: List<JobStatus>,
        status: JobStatus,
        failureClass: FailureClass?,
        summaryDetail: String?,
        confirmedAt: Long?,
        updatedAt: Long,
        inputMethodUsed: String?,
        errorCode: String?,
        stickerObservation: StickerObservation? = null,
    ): Boolean {
        if (updateJobOutcomeIfStatus(
                accountId, attempt.jobId, expectedStatuses, status, failureClass, summaryDetail, confirmedAt, updatedAt,
            ) != 1
        ) return false
        val method = inputMethodUsed ?: attempt.inputMethodUsed
        updateAttempt(attempt.copy(
            status = if (status == JobStatus.SUCCEEDED) AttemptStatus.SUCCEEDED else AttemptStatus.FAILED,
            failureClass = failureClass,
            inputMethodUsed = method,
            errorCode = errorCode,
            stickerObservation = stickerObservation?.takeIf {
                status == JobStatus.UNKNOWN_REQUIRES_REVIEW &&
                    failureClass == FailureClass.UNKNOWN_OUTCOME && method == "sticker_click"
            },
            finishedAt = updatedAt,
        ))
        return true
    }

    @Query("DELETE FROM send_jobs WHERE account_id = :accountId")
    suspend fun deleteAllByAccount(accountId: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAttempt(attempt: SendAttemptEntity)

    @Update
    suspend fun updateAttempt(attempt: SendAttemptEntity)

    @Query("SELECT * FROM send_attempts WHERE job_id = :jobId ORDER BY attempt_no ASC")
    suspend fun listAttemptsForJob(jobId: String): List<SendAttemptEntity>

    @Query("SELECT * FROM send_attempts WHERE job_id = :jobId ORDER BY attempt_no ASC")
    fun observeAttemptsForJob(jobId: String): Flow<List<SendAttemptEntity>>

    @Query(
        """
        SELECT target_id,
               COUNT(*) AS total_succeeded,
               COUNT(DISTINCT business_date) AS distinct_business_dates
        FROM send_jobs
        WHERE status = :status
        GROUP BY target_id
        """,
    )
    suspend fun listSucceededJobCountsByTarget(
        status: JobStatus = JobStatus.SUCCEEDED,
    ): List<TargetSucceededJobCounts>
}

internal const val COUNT_NETWORK_DEFERS_FOR_DATE_SQL = """
    SELECT COALESCE(SUM(
        CASE
            WHEN failed_network_attempts > 0 THEN failed_network_attempts
            WHEN status = 'failed_retryable' AND failure_class = 'network' THEN 1
            ELSE 0
        END
    ), 0)
    FROM (
        SELECT j.status, j.failure_class, COUNT(a.job_id) AS failed_network_attempts
        FROM send_jobs j
        LEFT JOIN send_attempts a ON a.job_id = j.id
            AND a.status = 'failed' AND a.failure_class = 'network'
        WHERE j.account_id = :accountId AND j.business_date = :businessDate
        GROUP BY j.id
    )
"""

@Dao
interface ScanRunDao {

    @Query(
        """
        UPDATE scan_runs
        SET status = 'interrupted', finished_at = :finishedAt
        WHERE account_id = :accountId AND status = 'running'
        """,
    )
    suspend fun markRunningScansInterrupted(accountId: String, finishedAt: Long): Int

    @Query("SELECT * FROM scan_runs WHERE account_id = :accountId ORDER BY started_at DESC LIMIT 1")
    fun observeLatestScanRun(accountId: String = DEFAULT_ACCOUNT_ID): Flow<ScanRunEntity?>

    @Query("SELECT * FROM scan_runs WHERE account_id = :accountId ORDER BY started_at DESC LIMIT 1")
    suspend fun getLatestScanRun(accountId: String = DEFAULT_ACCOUNT_ID): ScanRunEntity?

    @Query("SELECT * FROM scan_runs WHERE account_id = :accountId AND status = 'completed' ORDER BY COALESCE(finished_at, started_at) DESC LIMIT 1")
    suspend fun getLatestCompletedScanRun(accountId: String = DEFAULT_ACCOUNT_ID): ScanRunEntity?

    @Query("SELECT * FROM scan_runs WHERE account_id = :accountId AND source = 'automatic' ORDER BY started_at DESC LIMIT 1")
    suspend fun getLatestAutoScanRun(accountId: String = DEFAULT_ACCOUNT_ID): ScanRunEntity?

    @Query("SELECT * FROM scan_runs WHERE account_id = :accountId AND source = 'automatic' ORDER BY started_at DESC LIMIT 1")
    fun observeLatestAutoScanRun(accountId: String = DEFAULT_ACCOUNT_ID): Flow<ScanRunEntity?>

    @Query("SELECT * FROM scan_runs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ScanRunEntity?

    @Query("SELECT * FROM scan_runs WHERE account_id = :accountId ORDER BY started_at DESC LIMIT :limit")
    suspend fun listRecent(
        accountId: String = DEFAULT_ACCOUNT_ID,
        limit: Int = 20,
    ): List<ScanRunEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(scanRun: ScanRunEntity)

    @Update
    suspend fun update(scanRun: ScanRunEntity)

    @Query("DELETE FROM scan_runs WHERE account_id = :accountId")
    suspend fun deleteAllByAccount(accountId: String)
}
