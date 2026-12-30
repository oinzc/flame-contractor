package io.github.oinzc.flamecontractor.domain

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.StickerObservation

enum class AuthProbeOutcome {
    AUTHENTICATED,
    UNAUTHENTICATED,
    VERIFICATION_REQUIRED,
    NETWORK_ERROR,
}

data class AuthTransitionResult(
    val account: AccountEntity,
    val recheckDelayMinutes: Long? = null,
    val shouldNotifyUrgent: Boolean = false,
)

data class BatchTargetOutcome(
    val status: JobStatus,
    val failureClass: FailureClass? = null,
    val coreSkeletonBroken: Boolean = false,
    val stickerObservation: StickerObservation? = null,
)

/**
 * 账号健康状态机：
 * - 连续鉴权容忍 AUTH_CHECK_TOLERANCE = 2；NETWORK_ERROR 不计数不判失效；
 *   VERIFICATION_REQUIRED 跳过容忍立即锁停。
 * - failureStreak 按批次粒度最多 +1（仅全员非网络 FAILED_TERMINAL 且无成功/待复核/鉴权失败），
 *   任意目标 SUCCEEDED 立即清零；>= FAILURE_STREAK_LIMIT (3) 转 COOLDOWN。
 * - 仅已确认的核心控件损坏转 DOM_BROKEN。会话列表加载超时只做只读复查，不允许未通过验证就发送。
 */
object AccountHealthReducer {

    const val AUTH_CHECK_TOLERANCE = 2
    const val AUTH_RECHECK_DELAY_MINUTES = 10L
    const val FAILURE_STREAK_LIMIT = 3

    private val pageRecheckMinutes = listOf(10L, 20L, 30L, 60L, 180L)

    fun onAuthProbeResult(
        account: AccountEntity,
        outcome: AuthProbeOutcome,
        nowEpochMs: Long = System.currentTimeMillis(),
        skeletonMissingDespiteSession: Boolean = false,
        deferNetworkRecheck: Boolean = false,
    ): AuthTransitionResult =
        when (outcome) {
            AuthProbeOutcome.NETWORK_ERROR -> {
                // 系统网络可用但复查请求失败，保留原复查类型和计数。断网时由联网回调立即接手。
                if (deferNetworkRecheck && account.enabled && account.status == AccountStatus.HEALTHY &&
                    (account.pageRecheckAt != null || account.authFailCount == 1)
                ) {
                    AuthTransitionResult(
                        account.copy(
                            pageRecheckAt = account.pageRecheckAt?.let {
                                maxOf(it, nowEpochMs + AUTH_RECHECK_DELAY_MINUTES * 60_000L)
                            },
                            updatedAt = nowEpochMs,
                        ),
                        recheckDelayMinutes = AUTH_RECHECK_DELAY_MINUTES,
                    )
                } else AuthTransitionResult(account)
            }

            AuthProbeOutcome.VERIFICATION_REQUIRED -> AuthTransitionResult(
                account = account.copy(
                    status = AccountStatus.VERIFICATION_REQUIRED,
                    pageLoadFailures = 0,
                    pageRecheckAt = null,
                    updatedAt = nowEpochMs,
                ),
                shouldNotifyUrgent = true,
            )

            AuthProbeOutcome.UNAUTHENTICATED -> when {
                account.status != AccountStatus.HEALTHY && account.status != AccountStatus.RUNNING ->
                    AuthTransitionResult(account)

                skeletonMissingDespiteSession -> {
                    // 仅重新打开页面，不重试发送。每次复查都有独立的 WebView，会话信息保留在本账号 Profile。
                    val index = account.pageLoadFailures.coerceIn(0, pageRecheckMinutes.lastIndex)
                    val delay = pageRecheckMinutes[index]
                    AuthTransitionResult(
                        account = account.copy(
                            status = AccountStatus.HEALTHY,
                            authFailCount = 0,
                            pageLoadFailures = index + 1,
                            pageRecheckAt = nowEpochMs + delay * 60_000L,
                            updatedAt = nowEpochMs,
                        ),
                        recheckDelayMinutes = delay,
                        shouldNotifyUrgent = index == 2,
                    )
                }

                else -> {
                    val nextFailCount = account.authFailCount + 1
                    val expired = nextFailCount >= AUTH_CHECK_TOLERANCE
                    AuthTransitionResult(
                        account = account.copy(
                            status = if (expired) AccountStatus.AUTH_EXPIRED else AccountStatus.HEALTHY,
                            authFailCount = nextFailCount,
                            pageLoadFailures = 0,
                            pageRecheckAt = null,
                            updatedAt = nowEpochMs,
                        ),
                        recheckDelayMinutes = if (expired) null else AUTH_RECHECK_DELAY_MINUTES,
                        shouldNotifyUrgent = expired,
                    )
                }
            }

            AuthProbeOutcome.AUTHENTICATED -> {
                val nextStatus = when (account.status) {
                    AccountStatus.PENDING_LOGIN,
                    AccountStatus.AUTH_EXPIRED,
                    AccountStatus.VERIFICATION_REQUIRED,
                    AccountStatus.RUNNING,
                    -> AccountStatus.HEALTHY

                    AccountStatus.HEALTHY,
                    AccountStatus.PAUSED,
                    AccountStatus.DOM_BROKEN,
                    AccountStatus.COOLDOWN,
                    -> account.status
                }
                AuthTransitionResult(
                    account = account.copy(
                        status = nextStatus,
                        authFailCount = 0,
                        pageLoadFailures = 0,
                        pageRecheckAt = null,
                        lastVerifiedAt = nowEpochMs,
                        updatedAt = nowEpochMs,
                    ),
                )
            }
        }

    fun onBatchFinished(
        account: AccountEntity,
        outcomes: List<BatchTargetOutcome>,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): AccountEntity {
        val baseStatus = if (account.status == AccountStatus.RUNNING) {
            AccountStatus.HEALTHY
        } else {
            account.status
        }
        if (outcomes.isEmpty()) {
            return if (baseStatus != account.status) {
                account.copy(status = baseStatus, updatedAt = nowEpochMs)
            } else {
                account
            }
        }

        val hasSuccess = outcomes.any { it.status == JobStatus.SUCCEEDED }
        val hasCoreDomBroken = outcomes.any {
            it.coreSkeletonBroken || it.failureClass == FailureClass.DOM_CHANGED
        }

        if (hasCoreDomBroken) {
            return account.copy(
                status = AccountStatus.DOM_BROKEN,
                failureStreak = if (hasSuccess) 0 else account.failureStreak,
                lastSuccessAt = if (hasSuccess) nowEpochMs else account.lastSuccessAt,
                updatedAt = nowEpochMs,
            )
        }

        if (hasSuccess) {
            return account.copy(
                status = baseStatus,
                failureStreak = 0,
                lastSuccessAt = nowEpochMs,
                updatedAt = nowEpochMs,
            )
        }

        val accountBlockedByAuth = baseStatus == AccountStatus.AUTH_EXPIRED ||
            baseStatus == AccountStatus.VERIFICATION_REQUIRED
        val hasExcludedOutcome = accountBlockedByAuth || outcomes.any { outcome ->
            outcome.status != JobStatus.FAILED_TERMINAL ||
                outcome.failureClass == FailureClass.NETWORK ||
                outcome.failureClass == FailureClass.AUTH ||
                outcome.failureClass == FailureClass.VERIFICATION ||
                outcome.failureClass == FailureClass.UNKNOWN_OUTCOME
        }

        if (hasExcludedOutcome) {
            return if (baseStatus != account.status) {
                account.copy(status = baseStatus, updatedAt = nowEpochMs)
            } else {
                account
            }
        }

        val nextStreak = account.failureStreak + 1
        val nextStatus = if (nextStreak >= FAILURE_STREAK_LIMIT) {
            AccountStatus.COOLDOWN
        } else {
            baseStatus
        }
        return account.copy(
            status = nextStatus,
            failureStreak = nextStreak,
            updatedAt = nowEpochMs,
        )
    }

    fun onSingleSendSucceeded(
        account: AccountEntity,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): AccountEntity = onBatchFinished(
        account = account,
        outcomes = listOf(BatchTargetOutcome(status = JobStatus.SUCCEEDED)),
        nowEpochMs = nowEpochMs,
    )

    fun recoverFromCooldown(
        account: AccountEntity,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): AccountEntity {
        if (account.status != AccountStatus.COOLDOWN) return account
        return account.copy(
            status = AccountStatus.HEALTHY,
            failureStreak = 0,
            updatedAt = nowEpochMs,
        )
    }

    fun recoverFromDomBroken(
        account: AccountEntity,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): AccountEntity {
        if (account.status != AccountStatus.DOM_BROKEN) return account
        return account.copy(
            status = AccountStatus.HEALTHY,
            updatedAt = nowEpochMs,
        )
    }
}
