package io.github.oinzc.flamecontractor.domain

import io.github.oinzc.flamecontractor.core.storage.DiagnosticScreenshotStore
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.HistoryCleanupDao
import io.github.oinzc.flamecontractor.data.db.HistoryCleanupRow
import io.github.oinzc.flamecontractor.data.db.JobStatus
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryCleanupTest {
    @get:Rule val temp = TemporaryFolder()
    private val clock = Clock.fixed(Instant.parse("2026-12-16T16:10:00Z"), ZoneOffset.UTC)
    private val account = AccountEntity(id = "a", timezone = "Asia/Shanghai")
    private val old = HistoryCleanupRow("old:job", "2026-11-16", JobStatus.SUCCEEDED, 1L, "attempt")
    private val dao = object : HistoryCleanupDao {
        override suspend fun candidates(accountId: String, before: String): List<HistoryCleanupRow> {
            assertEquals("a", accountId)
            assertEquals("2026-11-17", before)
            return listOf(
                old, old.copy(attemptId = "no-file"), old.copy(jobId = "invalid", businessDate = "0000"),
                old.copy(jobId = "boundary", businessDate = before), old.copy(jobId = "today", businessDate = "2026-12-17"),
            )
        }
        override suspend fun jobIds() = listOf(old.jobId, "old/job", "other")
        override suspend fun attemptIds() = listOf("attempt", "other")
        override suspend fun deleteJobs(accountId: String, before: String, ids: List<String>): Int =
            error("A preview must not delete records")
    }

    @Test
    fun previewUsesAccountDayDeduplicatesJobsAndKeepsSharedFiles() = runTest {
        val screenshots = DiagnosticScreenshotStore(temp.newFolder())
        screenshots.writePngBytes(old.jobId, "attempt", byteArrayOf(1))
        screenshots.writePngBytes("other", "other", byteArrayOf(2))
        val plan = planHistoryCleanup(account, dao, screenshots, clock)
        assertEquals(setOf(old.jobId), plan.jobIds)
        assertEquals(listOf("attempt_attempt.png"), plan.files.map { it.name })
        assertEquals(4, screenshots.historyFiles().size)
    }

    @Test
    fun busyAccountCannotBeCleaned() = runTest {
        val failure = runCatching {
            planHistoryCleanup(account.copy(status = AccountStatus.RUNNING), dao, DiagnosticScreenshotStore(temp.newFolder()), clock)
        }.exceptionOrNull()
        assertTrue(failure is CleanupBlocked)
    }
}
