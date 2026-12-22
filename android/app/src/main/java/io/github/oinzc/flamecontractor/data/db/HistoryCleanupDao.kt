package io.github.oinzc.flamecontractor.data.db

import androidx.room.Dao
import androidx.room.Query

data class HistoryCleanupRow(
    val jobId: String,
    val businessDate: String,
    val status: JobStatus,
    val updatedAt: Long,
    val attemptId: String?,
)

private const val CLEANABLE_HISTORY = """
    send_jobs.account_id = :accountId AND send_jobs.business_date < :before
    AND send_jobs.status IN ('succeeded', 'failed_terminal', 'cancelled')
    AND NOT EXISTS (
        SELECT 1 FROM send_attempts AS active
        WHERE active.job_id = send_jobs.id AND active.status = 'running'
    )
"""

@Dao
interface HistoryCleanupDao {
    @Query(
        """
        SELECT send_jobs.id AS jobId, business_date AS businessDate, send_jobs.status AS status,
               send_jobs.updated_at AS updatedAt, a.id AS attemptId
        FROM send_jobs LEFT JOIN send_attempts AS a ON a.job_id = send_jobs.id
        WHERE """ + CLEANABLE_HISTORY + " ORDER BY send_jobs.id, a.id",
    )
    suspend fun candidates(accountId: String, before: String): List<HistoryCleanupRow>

    @Query("DELETE FROM send_jobs WHERE " + CLEANABLE_HISTORY + " AND id IN (:ids)")
    suspend fun deleteJobs(accountId: String, before: String, ids: List<String>): Int

    // 截图文件名会截断和替换字符，跨账号仅取 ID 检查同名文件。
    @Query("SELECT id FROM send_jobs")
    suspend fun jobIds(): List<String>

    @Query("SELECT id FROM send_attempts")
    suspend fun attemptIds(): List<String>
}
