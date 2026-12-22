package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSwitchGuardTest {
    @Test fun pageRecoveryRequiresComparableAccountIdentity() {
        val bound = AccountEntity(selfUid = "u1", douyinNickname = "同名")
        val partial = AuthCheckResult(AuthProbeOutcome.AUTHENTICATED, douyinNickname = "同名")
        val waiting = AccountSwitchGuard.requireComparableIdentity(bound, partial)
        assertEquals(AuthProbeOutcome.UNAUTHENTICATED, waiting.outcome)
        assertTrue(waiting.skeletonMissingDespiteSession)
        val nickOnly = bound.copy(selfUid = null)
        assertEquals(partial, AccountSwitchGuard.requireComparableIdentity(nickOnly, partial))
        assertTrue(AccountSwitchGuard.requireComparableIdentity(nickOnly, partial.copy(douyinNickname = null)).skeletonMissingDespiteSession)
        for (uid in listOf("u1", "u2")) {
            val observed = partial.copy(selfUid = uid)
            assertEquals(observed, AccountSwitchGuard.requireComparableIdentity(bound, observed))
        }
        for (outcome in listOf(AuthProbeOutcome.VERIFICATION_REQUIRED, AuthProbeOutcome.NETWORK_ERROR, AuthProbeOutcome.UNAUTHENTICATED)) {
            val blocked = AuthCheckResult(outcome)
            assertEquals(blocked, AccountSwitchGuard.requireComparableIdentity(bound, blocked))
        }
    }


    @Test
    fun requiresUserChoiceWhenSelfUidChangesWithExistingTargets() {
        val decision = AccountSwitchGuard.checkLoginIdentity(
            prevUid = "sec_uid_account_a",
            newUid = "sec_uid_account_b",
            prevNick = "测试账号A",
            newNick = "测试账号A",
            hasTargets = true,
        )

        assertEquals(SwitchDecision.REQUIRE_USER_CHOICE, decision)
    }

    @Test
    fun allowsSeamlessReloginWhenSameSelfUidMatches() {
        val decision = AccountSwitchGuard.checkLoginIdentity(
            prevUid = "sec_uid_account_a",
            newUid = "sec_uid_account_a",
            prevNick = "旧昵称",
            newNick = "改名后的新昵称",
            hasTargets = true,
        )

        assertEquals(SwitchDecision.SAME_ACCOUNT_OR_FIRST_BIND, decision)
    }

    @Test
    fun allowsSwitchWhenNoTargetsOrNoPreviousIdentity() {
        val noTargets = AccountSwitchGuard.checkLoginIdentity(
            prevUid = "sec_uid_account_a",
            newUid = "sec_uid_account_b",
            prevNick = "账号A",
            newNick = "账号B",
            hasTargets = false,
        )
        val firstBind = AccountSwitchGuard.checkLoginIdentity(
            prevUid = null,
            newUid = "sec_uid_account_b",
            prevNick = null,
            newNick = "账号B",
            hasTargets = true,
        )

        assertEquals(SwitchDecision.SAME_ACCOUNT_OR_FIRST_BIND, noTargets)
        assertEquals(SwitchDecision.SAME_ACCOUNT_OR_FIRST_BIND, firstBind)
    }

    @Test
    fun fallsBackToNormalizedNicknameWhenUidMissing() {
        val sameNormalized = AccountSwitchGuard.checkLoginIdentity(
            prevUid = null,
            newUid = null,
            prevNick = "测试　账号  Alpha",
            newNick = " 测试 账号 Alpha ",
            hasTargets = true,
        )
        val differentNickname = AccountSwitchGuard.checkLoginIdentity(
            prevUid = "sec_uid_account_a",
            newUid = null,
            prevNick = "测试账号A",
            newNick = "测试账号B",
            hasTargets = true,
        )

        assertEquals(SwitchDecision.SAME_ACCOUNT_OR_FIRST_BIND, sameNormalized)
        assertEquals(SwitchDecision.REQUIRE_USER_CHOICE, differentNickname)
    }
}
