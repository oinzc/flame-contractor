package io.github.oinzc.flamecontractor.data.db

import androidx.room.Query
import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexedSendJobSqlTest {

    @Test
    fun migration4To5AddsAllCompositeIndexesAndNormalizesLegacyCase() {
        val executedSql = mutableListOf<String>()
        val sqliteDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            check(method.name == "execSQL") { "Unexpected method: ${method.name}" }
            executedSql += (args[0] as String).trim()
            null
        } as SupportSQLiteDatabase

        val migration = FlameDatabase.MIGRATION_4_5
        assertEquals(4, migration.startVersion)
        assertEquals(5, migration.endVersion)
        migration.migrate(sqliteDb)

        val expectedIndexStatements = listOf(
            "CREATE INDEX IF NOT EXISTS index_send_jobs_account_id_business_date_created_at ON send_jobs (account_id, business_date, created_at)",
            "CREATE INDEX IF NOT EXISTS index_send_jobs_account_id_status_updated_at ON send_jobs (account_id, status, updated_at)",
            "CREATE INDEX IF NOT EXISTS index_send_jobs_account_id_created_at ON send_jobs (account_id, created_at)",
            "CREATE INDEX IF NOT EXISTS index_send_jobs_status_account_id ON send_jobs (status, account_id)",
            "CREATE INDEX IF NOT EXISTS index_contract_targets_account_id_deleted_at_enabled ON contract_targets (account_id, deleted_at, enabled)",
            "CREATE INDEX IF NOT EXISTS index_contract_targets_enabled_deleted_at ON contract_targets (enabled, deleted_at)",
            "CREATE INDEX IF NOT EXISTS index_scan_runs_account_id_started_at ON scan_runs (account_id, started_at)",
            "CREATE INDEX IF NOT EXISTS index_scan_runs_account_id_source_started_at ON scan_runs (account_id, source, started_at)",
        )
        for (stmt in expectedIndexStatements) {
            assertTrue("Missing index migration statement: $stmt", executedSql.contains(stmt))
        }
        assertTrue(
            executedSql.any { it.startsWith("UPDATE send_jobs SET status = LOWER(status)") },
        )
        assertTrue(
            executedSql.any { it.startsWith("UPDATE send_attempts SET failure_class = 'network'") },
        )
    }

    @Test
    fun countNetworkDefersUsesAggregatedIndexedSqlWithoutLowerStatus() {
        val normalized = COUNT_NETWORK_DEFERS_FOR_DATE_SQL.replace(Regex("\\s+"), " ").trim()
        assertTrue(normalized.contains("LEFT JOIN send_attempts a ON a.job_id = j.id"))
        assertTrue(normalized.contains("WHERE j.account_id = :accountId AND j.business_date = :businessDate"))
        assertTrue(normalized.contains("WHEN status = 'failed_retryable' AND failure_class = 'network' THEN 1"))
        assertTrue(normalized.contains("GROUP BY j.id"))
        assertFalse(normalized.contains("LOWER(", ignoreCase = true))
    }
}
