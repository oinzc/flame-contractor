package io.github.oinzc.flamecontractor.domain

import androidx.room.withTransaction
import io.github.oinzc.flamecontractor.core.storage.DiagnosticScreenshotStore
import io.github.oinzc.flamecontractor.core.storage.HistoryScreenshot
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.HistoryCleanupDao
import io.github.oinzc.flamecontractor.data.db.HistoryCleanupRow
import io.github.oinzc.flamecontractor.scheduler.DailySchedulePlanner
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal data class HistoryCleanupPlan(
    val accountId: String,
    val accountName: String,
    val timezone: String,
    val before: LocalDate,
    val rows: List<HistoryCleanupRow>,
    val files: Set<HistoryScreenshot>,
) {
    val jobIds = rows.mapTo(linkedSetOf()) { it.jobId }
}

internal class CleanupBlocked(message: String) : IllegalStateException(message)

internal class HistoryCleanup(
    private val database: FlameDatabase,
    private val screenshots: DiagnosticScreenshotStore,
    private val currentAccountId: () -> String,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val dao = database.historyCleanupDao()

    suspend fun preview(accountId: String): HistoryCleanupPlan = withContext(Dispatchers.IO) {
        database.withTransaction { readPlan(accountId) }
    }

    private suspend fun readPlan(accountId: String): HistoryCleanupPlan {
        val account = database.accountDao().getAccount(accountId)
        if (account == null || currentAccountId() != accountId) throw CleanupBlocked("账号已切换，请重新预览")
        return planHistoryCleanup(account, dao, screenshots, clock)
    }

    /** 先提交数据库。即使文件删除失败，也不能让界面误报为记录未清理。 */
    suspend fun confirm(preview: HistoryCleanupPlan): Int = withContext(Dispatchers.IO) {
        database.withTransaction {
            val fresh = readPlan(preview.accountId)
            if (currentAccountId() != preview.accountId || fresh != preview || fresh.jobIds.isEmpty()) {
                throw CleanupBlocked("清理范围已变化，请重新预览后再确认")
            }
            fresh.jobIds.chunked(400).forEach { ids ->
                val deleted = dao.deleteJobs(fresh.accountId, fresh.before.toString(), ids)
                if (deleted != ids.size) throw CleanupBlocked("记录已变化，请重新预览")
            }
            if (currentAccountId() != preview.accountId) throw CleanupBlocked("账号已切换，请重新预览")
        }
        if (preview.files.isEmpty()) return@withContext 0
        withContext(NonCancellable) {
            try {
                database.withTransaction {
                    val unused = dao.unreferencedFiles(preview.files, emptySet(), emptySet())
                    screenshots.deleteHistoryFiles(unused)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            }
        }
    }
}

internal suspend fun planHistoryCleanup(
    account: AccountEntity,
    dao: HistoryCleanupDao,
    screenshots: DiagnosticScreenshotStore,
    clock: Clock,
): HistoryCleanupPlan {
    if (account.status == AccountStatus.RUNNING) throw CleanupBlocked("账号正在执行任务，请结束后再清理")
    val today = clock.instant().atZone(DailySchedulePlanner.resolveZoneId(account.timezone)).toLocalDate()
    val before = today.minusDays(30)
    val rows = dao.candidates(account.id, before.toString()).filter { row ->
        // 旧备份中的非标准日期不能仅按字符串大小判断。
        try {
            LocalDate.parse(row.businessDate).isBefore(before)
        } catch (_: DateTimeParseException) {
            false
        }
    }
    val candidates = if (rows.isEmpty()) emptySet() else screenshots.historyFiles()
    val files = if (candidates.isEmpty()) {
        emptySet()
    } else {
        val jobIds = rows.mapTo(hashSetOf()) { it.jobId }
        val attemptIds = rows.mapNotNullTo(hashSetOf()) { it.attemptId }
        val names = jobIds.mapTo(hashSetOf(), DiagnosticScreenshotStore::jobLatestFileName)
        attemptIds.mapTo(names, DiagnosticScreenshotStore::attemptFileName)
        dao.unreferencedFiles(candidates.filterTo(mutableSetOf()) { it.name in names }, jobIds, attemptIds)
    }
    return HistoryCleanupPlan(account.id, account.displayName, account.timezone, before, rows, files)
}

private suspend fun HistoryCleanupDao.unreferencedFiles(
    candidates: Set<HistoryScreenshot>,
    removedJobs: Set<String>,
    removedAttempts: Set<String>,
): Set<HistoryScreenshot> {
    if (candidates.isEmpty()) return emptySet()
    val remaining = candidates.associateByTo(mutableMapOf()) { it.name }
    for (id in jobIds()) {
        if (id !in removedJobs) remaining.remove(DiagnosticScreenshotStore.jobLatestFileName(id))
    }
    for (id in attemptIds()) {
        if (id !in removedAttempts) remaining.remove(DiagnosticScreenshotStore.attemptFileName(id))
    }
    return remaining.values.toSet()
}
