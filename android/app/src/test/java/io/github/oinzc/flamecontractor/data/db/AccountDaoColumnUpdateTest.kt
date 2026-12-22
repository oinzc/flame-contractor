package io.github.oinzc.flamecontractor.data.db

import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import java.util.concurrent.Executor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Exercises Room-generated SQL and bindings using a small recording statement executor.
 * This verifies column ownership without pretending JVM Android stubs provide a real SQLite engine.
 */
class AccountDaoColumnUpdateTest {
    @Test fun healthIdentityRenameAndAutoScanNeverWriteSavedScheduleColumns() = runTest {
        val database = StatementDatabase()
        val dao: AccountDao = AccountDao_Impl(database)
        dao.updateScheduleConfig("a", true, "18:10", "21:40", "23:59", 7, 4, 9, 1)
        val schedule = database.row.filterKeys { it in scheduleColumns }
        dao.updateAuthProbeTransition("a", AccountStatus.HEALTHY, 0, null, 2, 3, 123456L)
        assertEquals(3L, database.row["page_load_failures"])
        assertEquals(123456L, database.row["page_recheck_at"])
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        dao.updateAuthProbeTransition("a", AccountStatus.AUTH_EXPIRED, 2, null, 2)
        assertEquals(0L, database.row["page_load_failures"])
        assertEquals(null, database.row["page_recheck_at"])
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        dao.updateBatchOutcomeHealth("a", AccountStatus.COOLDOWN, 3, 4, 3)
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        dao.updateLoginIdentitySync("a", "identity", "uid", "nick", 4, 4)
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        dao.updateLoginAuthenticatedSync("a", "login", AccountStatus.HEALTHY, 0, "uid2", "nick2", 5, 5)
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        dao.updateAccountSwitchReset("a", "switched", AccountStatus.PAUSED, 0, 0, "uid3", "nick3", 6, 6)
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        dao.updateDisplayName("a", "renamed", 7)
        dao.updateAutoScanConfig("a", false, 12, 8)
        dao.updateEnabled("a", true, 9)
        assertEquals(schedule, database.row.filterKeys { it in scheduleColumns })
        assertEquals("renamed", database.row["display_name"])
        assertEquals(12L, database.row["auto_scan_interval_hours"])
        assertEquals("18:10", database.row["send_window_start"])
        assertEquals("21:40", database.row["send_window_end"])
        assertEquals("23:59", database.row["send_time_hhmm"])
    }

    @Test fun statusCompareAndSetCannotRecoverAnAccountThatWasPausedMeanwhile() = runTest {
        val database = StatementDatabase()
        val dao: AccountDao = AccountDao_Impl(database)
        dao.updateStatus("a", AccountStatus.RUNNING, 1)
        dao.updateStatus("a", AccountStatus.PAUSED, 2)
        assertEquals(0, dao.updateStatusIfMatches("a", AccountStatus.RUNNING, AccountStatus.HEALTHY, 3))
        assertEquals(1, dao.updateStatusIfMatches("a", AccountStatus.PAUSED, AccountStatus.HEALTHY, 4))
        assertEquals(0, dao.updateStatusIfMatches("missing", AccountStatus.HEALTHY, AccountStatus.RUNNING, 5))
    }

    @Test fun combinedUpdateWritesBothConfigurationsAndPreservesHealthAndIdentity() = runTest {
        val database = StatementDatabase()
        val dao: AccountDao = AccountDao_Impl(database)
        dao.updateAuthProbeTransition("a", AccountStatus.AUTH_EXPIRED, 2, 42, 1)
        dao.updateLoginIdentitySync("a", "custom", "uid", "nick", 42, 2)
        val healthAndIdentity = database.row.toMap()
        dao.updateScheduleAndAutoScanConfig("a", false, "18:00", "21:00", null, 0, 2, 5, false, 6, 3)
        for ((key, value) in healthAndIdentity) if (key != "updated_at") assertEquals(value, database.row[key])
        assertEquals(6L, database.row["auto_scan_interval_hours"])
        assertEquals("18:00", database.row["send_window_start"])
        assertEquals(null, database.row["send_time_hhmm"])
    }

    private val scheduleColumns = setOf("enabled", "send_window_start", "send_window_end", "send_time_hhmm",
        "jitter_max_minutes", "cooldown_min_sec", "cooldown_max_sec")

    private class StatementDatabase : FlameDatabase() {
        val row = linkedMapOf<String, Any?>("id" to "a")
        override val transactionExecutor: Executor = Executor { it.run() }
        override fun compileStatement(sql: String): SupportSQLiteStatement = object : SupportSQLiteStatement {
            private val bindings = linkedMapOf<Int, Any?>()
            override fun bindNull(index: Int) { bindings[index] = null }
            override fun bindLong(index: Int, value: Long) { bindings[index] = value }
            override fun bindDouble(index: Int, value: Double) { bindings[index] = value }
            override fun bindString(index: Int, value: String) { bindings[index] = value }
            override fun bindBlob(index: Int, value: ByteArray) { bindings[index] = value }
            override fun clearBindings() = bindings.clear()
            override fun close() {}
            override fun executeUpdateDelete(): Int {
                val normalized = sql.replace("`", "")
                val set = normalized.substringAfter(" SET ").substringBefore(" WHERE ")
                val where = normalized.substringAfter(" WHERE ")
                val updates = Regex("([a-z_]+) = \\?").findAll(set).map { it.groupValues[1] }.toList()
                val conditions = Regex("([a-z_]+) = \\?").findAll(where).map { it.groupValues[1] }.toList()
                check(updates.isNotEmpty() && conditions.isNotEmpty()) { "Unsupported update: $sql" }
                if (conditions.withIndex().any { (i, column) -> row[column] != bindings[updates.size + i + 1] }) return 0
                updates.forEachIndexed { i, column -> row[column] = bindings[i + 1] }
                return 1
            }
            override fun execute() { executeUpdateDelete() }
            override fun executeInsert(): Long = error("Unexpected insert")
            override fun simpleQueryForLong(): Long = error("Unexpected query")
            override fun simpleQueryForString(): String = error("Unexpected query")
        }
        override fun accountDao(): AccountDao = error("Not needed")
        override fun targetDao(): TargetDao = error("Not needed")
        override fun templateDao(): TemplateDao = error("Not needed")
        override fun historyCleanupDao(): HistoryCleanupDao = error("Not needed")
        override fun sendJobDao(): SendJobDao = error("Not needed")
        override fun scanRunDao(): ScanRunDao = error("Not needed")
        override fun createInvalidationTracker() = InvalidationTracker(this, emptyMap(), emptyMap(), "accounts")
        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper = error("Not needed")
        override fun clearAllTables() = row.clear()
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") override fun beginTransaction() {}
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") override fun setTransactionSuccessful() {}
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") override fun endTransaction() {}
        override fun inTransaction(): Boolean = true
        override fun assertNotMainThread() {}
    }
}
