package io.github.oinzc.flamecontractor.data.db

/** In-memory column ownership shared by JVM fakes; production Room methods remain abstract SQL. */
abstract class TargetedAccountDaoFake : AccountDao {
    override suspend fun updateScheduleConfig(
        accountId: String,
        enabled: Boolean,
        sendWindowStart: String,
        sendWindowEnd: String,
        sendTimeHhmm: String?,
        jitterMaxMinutes: Int,
        cooldownMinSec: Int,
        cooldownMaxSec: Int,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(enabled = enabled, sendWindowStart = sendWindowStart, sendWindowEnd = sendWindowEnd, sendTimeHhmm = sendTimeHhmm, jitterMaxMinutes = jitterMaxMinutes, cooldownMinSec = cooldownMinSec, cooldownMaxSec = cooldownMaxSec, updatedAt = updatedAt))
    }
    override suspend fun updateAutoScanConfig(
        accountId: String,
        autoScanEnabled: Boolean,
        autoScanIntervalHours: Int,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(autoScanEnabled = autoScanEnabled, autoScanIntervalHours = autoScanIntervalHours, updatedAt = updatedAt))
    }
    override suspend fun updateScheduleAndAutoScanConfig(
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
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(enabled = enabled, sendWindowStart = sendWindowStart, sendWindowEnd = sendWindowEnd, sendTimeHhmm = sendTimeHhmm, jitterMaxMinutes = jitterMaxMinutes, cooldownMinSec = cooldownMinSec, cooldownMaxSec = cooldownMaxSec, autoScanEnabled = autoScanEnabled, autoScanIntervalHours = autoScanIntervalHours, updatedAt = updatedAt))
    }
    override suspend fun updateDisplayName(
        accountId: String,
        displayName: String,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(displayName = displayName, updatedAt = updatedAt))
    }
    override suspend fun updateEnabled(
        accountId: String,
        enabled: Boolean,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(enabled = enabled, updatedAt = updatedAt))
    }
    override suspend fun updateStatus(
        accountId: String,
        status: AccountStatus,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(status = status, updatedAt = updatedAt))
    }
    override suspend fun updateStatusIfMatches(
        accountId: String,
        expectedStatus: AccountStatus,
        nextStatus: AccountStatus,
        updatedAt: Long,
    ): Int {
        val latest = getAccount(accountId) ?: return 0
        if (latest.status != expectedStatus) return 0
        upsert(latest.copy(status = nextStatus, updatedAt = updatedAt))
        return 1
    }
    override suspend fun updateAuthProbeTransition(
        accountId: String,
        status: AccountStatus,
        authFailCount: Int,
        lastVerifiedAt: Long?,
        updatedAt: Long,
        pageLoadFailures: Int,
        pageRecheckAt: Long?,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(status = status, authFailCount = authFailCount, lastVerifiedAt = lastVerifiedAt,
            updatedAt = updatedAt, pageLoadFailures = pageLoadFailures, pageRecheckAt = pageRecheckAt))
    }
    override suspend fun updateBatchOutcomeHealth(
        accountId: String,
        status: AccountStatus,
        failureStreak: Int,
        lastSuccessAt: Long?,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(status = status, failureStreak = failureStreak, lastSuccessAt = lastSuccessAt, updatedAt = updatedAt))
    }
    override suspend fun updateLoginIdentitySync(
        accountId: String,
        displayName: String,
        selfUid: String?,
        douyinNickname: String?,
        lastVerifiedAt: Long,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(displayName = displayName, selfUid = selfUid, douyinNickname = douyinNickname, lastVerifiedAt = lastVerifiedAt, updatedAt = updatedAt))
    }
    override suspend fun updateLoginAuthenticatedSync(
        accountId: String,
        displayName: String,
        status: AccountStatus,
        authFailCount: Int,
        selfUid: String?,
        douyinNickname: String?,
        lastVerifiedAt: Long,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(displayName = displayName, status = status, authFailCount = authFailCount, pageLoadFailures = 0, pageRecheckAt = null, selfUid = selfUid, douyinNickname = douyinNickname, lastVerifiedAt = lastVerifiedAt, updatedAt = updatedAt))
    }
    override suspend fun updateAccountSwitchReset(
        accountId: String,
        displayName: String,
        status: AccountStatus,
        authFailCount: Int,
        failureStreak: Int,
        selfUid: String?,
        douyinNickname: String?,
        lastVerifiedAt: Long,
        updatedAt: Long,
    ) {
        val latest = getAccount(accountId) ?: return
        upsert(latest.copy(displayName = displayName, status = status, authFailCount = authFailCount, pageLoadFailures = 0, pageRecheckAt = null, failureStreak = failureStreak, selfUid = selfUid, douyinNickname = douyinNickname, lastVerifiedAt = lastVerifiedAt, updatedAt = updatedAt))
    }
}
