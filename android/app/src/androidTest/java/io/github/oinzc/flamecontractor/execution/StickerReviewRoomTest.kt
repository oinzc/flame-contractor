package io.github.oinzc.flamecontractor.execution

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AttemptStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.FlameDatabase
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendAttemptEntity
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.StickerObservation
import io.github.oinzc.flamecontractor.domain.ManualSendDecision
import io.github.oinzc.flamecontractor.domain.SendGuard
import io.github.oinzc.flamecontractor.ui.settings.RawDiagnosticsContext
import io.github.oinzc.flamecontractor.ui.settings.SanitizedDiagnosticsBuilder
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerReviewRoomTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun seed(db: FlameDatabase, account: String): SendAttemptEntity {
        db.accountDao().upsert(AccountEntity(id = account))
        val target = ContractTargetEntity(accountId = account, nicknameSnapshot = "合成目标")
        db.targetDao().insert(target)
        val job = SendJobEntity(
            accountId = account, targetId = target.id, businessDate = "2026-01-01",
            messageSlotId = SendGuard.DAILY_SLOT_ID, status = JobStatus.CONFIRMING, attemptCount = 1,
        )
        db.sendJobDao().upsertJob(job)
        return SendAttemptEntity(
            jobId = job.id, attemptNo = 1, stage = "confirming", inputMethodUsed = "sticker_click", startedAt = 1L,
        ).also { db.sendJobDao().insertAttempt(it) }
    }

    @Test
    @SdkSuppress(minSdkVersion = 34) // 仅构造旧库的 DROP COLUMN 需要新版 SQLite。
    fun roomUpgradesOldColumnsWithoutChangingAttemptHistory() = runBlocking {
        for (start in 1..6) {
            val name = "fixture-${UUID.randomUUID()}.db"
            fun open() = Room.databaseBuilder(context, FlameDatabase::class.java, name)
                .addMigrations(*FlameDatabase.MIGRATIONS).build()
            try {
                val fixture = open()
                val history = try {
                    val attempt = seed(fixture, DEFAULT_ACCOUNT_ID).copy(
                        status = AttemptStatus.FAILED, failureClass = FailureClass.UNKNOWN_OUTCOME,
                        errorCode = "unknown_outcome", finishedAt = 2L,
                    )
                    fixture.sendJobDao().updateAttempt(attempt)
                    // 只在全新测试库还原旧版列与索引，重开时由 Room 走实际迁移链并校验结构。
                    val sql = fixture.openHelper.writableDatabase
                    sql.execSQL("ALTER TABLE send_attempts DROP COLUMN sticker_observation")
                    if (start < 6) {
                        sql.execSQL("ALTER TABLE accounts DROP COLUMN page_load_failures")
                        sql.execSQL("ALTER TABLE accounts DROP COLUMN page_recheck_at")
                    }
                    if (start < 5) {
                        sql.execSQL("DROP INDEX index_send_jobs_account_id_business_date_created_at")
                        sql.execSQL("DROP INDEX index_send_jobs_account_id_status_updated_at")
                        sql.execSQL("DROP INDEX index_send_jobs_account_id_created_at")
                        sql.execSQL("DROP INDEX index_send_jobs_status_account_id")
                        sql.execSQL("DROP INDEX index_contract_targets_account_id_deleted_at_enabled")
                        sql.execSQL("DROP INDEX index_contract_targets_enabled_deleted_at")
                        sql.execSQL("DROP INDEX index_scan_runs_account_id_started_at")
                        sql.execSQL("DROP INDEX index_scan_runs_account_id_source_started_at")
                    }
                    if (start < 4) sql.execSQL("ALTER TABLE message_templates DROP COLUMN image_path")
                    if (start < 3) {
                        sql.execSQL("ALTER TABLE accounts DROP COLUMN auto_scan_enabled")
                        sql.execSQL("ALTER TABLE accounts DROP COLUMN auto_scan_interval_hours")
                        sql.execSQL("ALTER TABLE accounts DROP COLUMN last_auto_scan_attempt_at")
                        sql.execSQL("ALTER TABLE scan_runs DROP COLUMN alert_summary")
                    }
                    sql.version = start
                    attempt
                } finally {
                    fixture.close()
                }
                val upgraded = open()
                try {
                    assertEquals("v$start", history, upgraded.sendJobDao().listAttemptsForJob(history.jobId).single())
                    assertEquals(7, upgraded.openHelper.readableDatabase.version)
                } finally {
                    upgraded.close()
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun unrelatedAttemptKeepsItsOwnErrorCodeAndNoStickerObservation() = runBlocking {
        val db = FlameDatabase.createInMemory(context)
        try {
            val dao = db.sendJobDao()
            val attempt = seed(db, "fixture")
            val committed = dao.finalizeJobAndAttemptCas(
                accountId = "fixture", jobId = attempt.jobId, attemptNo = 1,
                expectedStatuses = listOf(JobStatus.CONFIRMING), status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                failureClass = FailureClass.UNKNOWN_OUTCOME, summaryDetail = null, updatedAt = 2L,
                inputMethodUsed = "js_execCommand", errorCode = "existing_code",
                stickerObservation = StickerObservation.NO_GROWTH,
            )
            assertTrue(committed)
            val saved = dao.listAttemptsForJob(attempt.jobId).single()
            assertEquals("existing_code", saved.errorCode)
            assertNull(saved.stickerObservation)
        } finally {
            db.close()
        }
    }

    @Test
    fun onlyCommittedAttemptIsCountedForItsAccountAndUnknownNeverResends() = runBlocking {
        val db = FlameDatabase.createInMemory(context)
        try {
            val dao = db.sendJobDao()
            val a = seed(db, "account-a")
            val b = seed(db, "account-b")
            suspend fun finish(account: String, attempt: SendAttemptEntity, signal: StickerObservation) =
                dao.finalizeJobAndAttemptCas(
                    accountId = account, jobId = attempt.jobId, attemptNo = attempt.attemptNo,
                    expectedStatuses = listOf(JobStatus.CONFIRMING), status = JobStatus.UNKNOWN_REQUIRES_REVIEW,
                    failureClass = FailureClass.UNKNOWN_OUTCOME, summaryDetail = null, updatedAt = 2L,
                    stickerObservation = signal,
                )

            assertFalse(finish("account-b", a, StickerObservation.PENDING))
            assertFalse(finish("account-a", a.copy(attemptNo = 2), StickerObservation.PENDING))
            val rollback = IllegalStateException("fixture rollback")
            val caught = runCatching {
                db.withTransaction {
                    assertTrue(finish("account-a", a, StickerObservation.PENDING))
                    throw rollback
                }
            }.exceptionOrNull()
            assertSame(rollback, caught)
            assertEquals(a, dao.listAttemptsForJob(a.jobId).single())
            assertEquals(JobStatus.CONFIRMING, dao.getJobById(a.jobId)?.status)

            assertTrue(finish("account-a", a, StickerObservation.NO_GROWTH))
            assertTrue(finish("account-b", b, StickerObservation.SAMPLE_MISSING))
            assertFalse(finish("account-a", a, StickerObservation.PENDING))
            val attempts = dao.listRecentAttemptsByAccount("account-a", recentJobLimit = 25, limit = 50)
            assertEquals(a.copy(
                status = AttemptStatus.FAILED, failureClass = FailureClass.UNKNOWN_OUTCOME,
                errorCode = "unknown_outcome", finishedAt = 2L, stickerObservation = StickerObservation.NO_GROWTH,
            ), attempts.single())
            val report = SanitizedDiagnosticsBuilder.build(RawDiagnosticsContext(
                appVersionName = "0.12.5", appVersionCode = 1205, androidSdkInt = 35, androidRelease = "15",
                selectorDigest = "abcdef123456", hasSelectorOverrides = false,
                account = db.accountDao().getAccount("account-a"), recentAttempts = attempts,
            ))
            assertEquals(mapOf("no_growth" to 1), report.stickerReviewCounts)
            assertFalse(report.jsonReport.contains("sample_missing"))
            val jobs = dao.listAllJobs("account-a")
            assertEquals(JobStatus.UNKNOWN_REQUIRES_REVIEW, jobs.single().status)
            assertFalse(SendGuard.canDispatchDaily(jobs))
            assertFalse(SendGuard.canDispatchManualBatchForceAll(jobs))
            assertEquals(ManualSendDecision.BLOCKED_UNKNOWN_OR_INFLIGHT, SendGuard.checkManualSend(jobs))
        } finally {
            db.close()
        }
    }
}
