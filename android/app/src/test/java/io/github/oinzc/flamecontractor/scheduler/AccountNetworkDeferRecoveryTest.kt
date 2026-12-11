package io.github.oinzc.flamecontractor.scheduler

import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountNetworkDeferRecoveryTest {
    private val day = "2026-12-10"
    private val account = AccountEntity(
        id = "offline",
        status = AccountStatus.HEALTHY,
        timezone = "UTC",
        sendWindowStart = "05:00",
        sendWindowEnd = "07:00",
        jitterMaxMinutes = 0,
        createdAt = 0L,
        updatedAt = 0L,
    )
    private val friends = (1..19).map { number ->
        ContractTargetEntity(
            id = "friend-$number", accountId = account.id, nicknameSnapshot = "好友 $number",
            createdAt = number.toLong(), updatedAt = 0L,
        )
    }

    @Test fun sixOfflineBatchesBackOffTogetherAndEveryFriendRemainsEligibleAfterAuth() {
        val store = AccountNetworkDeferStore()
        val ids = friends.map { it.id }.toSet()
        val evening = friends.first().copy(id = "evening", sendTimeHhmm = "21:00")
        val targets = friends + evening
        fun evaluate(now: Instant, restored: Boolean = false) = DailySchedulePlanner.evaluateNow(
            now, account, targets, emptyList(), ZoneOffset.UTC,
            accountNetworkDefer = store.stateForScheduling(day, account.id, restored),
        )

        var now = requireNotNull(evaluate(Instant.parse("2026-12-10T01:00:00Z")).nextWakeAt)
        for ((index, minutes) in listOf(10L, 20L, 30L, 30L, 30L, 30L).withIndex()) {
            val failedBatch = evaluate(now).dueTargets
            assertEquals(ids, failedBatch.map { it.target.id }.toSet())
            val state = store.recordScheduledNetworkDeferForTargets(
                day, account.id, failedBatch, now.toEpochMilli(),
            )
            assertEquals(index + 1, state.deferCount)
            assertEquals(ids, state.offlineTargetIds)
            now = now.plusSeconds(minutes * 60)
            val waiting = evaluate(now.minusSeconds(1))
            assertEquals(now, waiting.nextWakeAt)
            assertEquals(19, waiting.pendingTargets.count { it.isNetworkRetry })
            assertTrue(waiting.dueTargets.isEmpty())
            assertTrue(waiting.expiredTargets.isEmpty())
        }

        val reconnected = Instant.parse("2026-12-10T07:19:00Z")
        assertTrue(evaluate(reconnected).dueTargets.isEmpty())
        val restored = evaluate(reconnected, restored = true)
        assertEquals(ids, restored.dueTargets.map { it.target.id }.toSet())
        assertTrue(restored.dueTargets.all { it.isOfflineCatchup })
        assertEquals(Instant.parse("2026-12-10T21:00:00Z"), restored.nextWakeAt)

        store.clearOnNetworkRecovered(day, account.id)
        val midnight = Instant.parse("2026-12-11T00:00:00Z")
        for ((index, original) in restored.dueTargets.withIndex()) {
            val beforeClick = reconnected.plusSeconds(index * 8L)
            val reevaluated = evaluate(beforeClick).dueTargets.single { it.target.id == original.target.id }
            assertTrue(reevaluated.isOfflineCatchup)
            val live = DailySchedulePlanner.verifyLiveScheduledBoundary(
                beforeClick, LocalDate.parse(day), original, account, targets,
            )
            assertTrue(live.allowed)
            assertEquals(midnight, live.effectiveCutoffAt)
            store.removeOfflineTargets(day, account.id, listOf(original.target.id))
        }
        assertTrue(store.state(day, account.id).offlineTargetIds.isEmpty())
    }

    @Test fun reschedulingOfflineTargetToExpiredSlotDoesNotGrantOutOfWindowCatchup() {
        val store = AccountNetworkDeferStore()
        val fixedAtSeven = friends.first().copy(sendTimeHhmm = "07:00")
        val offlineAt = Instant.parse("2026-12-10T07:05:00Z")
        val dueBatch = DailySchedulePlanner.evaluateNow(
            offlineAt, account, listOf(fixedAtSeven), emptyList(), ZoneOffset.UTC,
        ).dueTargets
        assertEquals(1, dueBatch.size)
        store.recordScheduledNetworkDeferForTargets(day, account.id, dueBatch, offlineAt.toEpochMilli())

        // 1) 联网恢复时（08:30），若用户已将该好友改到今日更早且已过期的 05:00，旧 07:00 的断网证明绝不能越权放行
        val editedToFive = fixedAtSeven.copy(sendTimeHhmm = "05:00")
        val afterWindowAt = Instant.parse("2026-12-10T08:30:00Z")
        val evalAfterEdit = DailySchedulePlanner.evaluateNow(
            afterWindowAt, account, listOf(editedToFive), emptyList(), ZoneOffset.UTC,
            accountNetworkDefer = store.stateForScheduling(day, account.id, networkRestored = true),
        )
        assertTrue(evalAfterEdit.dueTargets.isEmpty())
        assertEquals(listOf(editedToFive.id), evalAfterEdit.expiredTargets.map { it.target.id })

        // 2) 即便批处理已在 07:00 计划下拿到 isOfflineCatchup 入场，执行中途用户把计划改回已过期 05:00 也必须在点击前拦截
        val originalCatchup = DailySchedulePlanner.evaluateNow(
            afterWindowAt, account, listOf(fixedAtSeven), emptyList(), ZoneOffset.UTC,
            accountNetworkDefer = store.stateForScheduling(day, account.id, networkRestored = true),
        ).dueTargets.single()
        assertTrue(originalCatchup.isOfflineCatchup)
        val liveCheck = DailySchedulePlanner.verifyLiveScheduledBoundary(
            now = afterWindowAt,
            expectedBusinessDate = LocalDate.parse(day),
            original = originalCatchup,
            liveAccount = account,
            liveEnabledTargets = listOf(editedToFive),
        )
        assertFalse(liveCheck.allowed)
        assertEquals(LiveScheduledBoundaryFailure.WINDOW_EXPIRED, liveCheck.failure)
    }

    @Test fun onlineNetworkErrorBacksOffWithinWindowWithoutGrantingAfterWindowCatchup() {
        val store = AccountNetworkDeferStore()
        // 06:55 设备在线但 WebView 鉴权返回 NETWORK_ERROR：只记录账号退避 (+10m -> 07:05)，不记录断网证明
        val errAt = Instant.parse("2026-12-10T06:55:00Z")
        store.recordScheduledNetworkDefer(
            businessDate = day,
            accountId = account.id,
            dueProofs = emptyMap(),
            nowEpochMs = errAt.toEpochMilli(),
            waitingForConnectivity = false,
        )
        val afterCutoff = Instant.parse("2026-12-10T07:05:00Z")
        val eval = DailySchedulePlanner.evaluateNow(
            afterCutoff, account, friends, emptyList(), ZoneOffset.UTC,
            accountNetworkDefer = store.stateForScheduling(day, account.id, networkRestored = true),
        )
        assertTrue(eval.dueTargets.isEmpty())
        assertEquals(19, eval.expiredTargets.size)
    }

    @Test fun markConnectivityRestoredAndShortHandoffRetryPreservePreMidnightCatchup() {
        val store = AccountNetworkDeferStore()
        val lateFriend = friends.first().copy(sendTimeHhmm = "22:30")
        val offlineAt1 = Instant.parse("2026-12-10T23:40:00Z")
        val initialCatchupAt = Instant.parse("2026-12-10T22:35:00Z")
        val dueAt2235 = DailySchedulePlanner.evaluateNow(
            initialCatchupAt, account, listOf(lateFriend), emptyList(), ZoneOffset.UTC,
        ).dueTargets
        store.recordScheduledNetworkDeferForTargets(day, account.id, dueAt2235, offlineAt1.toEpochMilli())
        // 第 2 次退避 (+20m) 跨过零点落到 00:10
        val offlineAt2 = Instant.parse("2026-12-10T23:50:00Z")
        store.recordScheduledNetworkDefer(day, account.id, emptyMap(), offlineAt2.toEpochMilli(), waitingForConnectivity = true)
        assertEquals(Instant.parse("2026-12-11T00:10:00Z").toEpochMilli(), store.state(day, account.id).nextRetryAtEpochMs)

        // 23:57:00 联网恢复：即使此时命中安装互斥锁或 FGS 启动受限，markConnectivityRestored 也已将退避钳回 <= 23:57:00 落盘
        val restoredAt = Instant.parse("2026-12-10T23:57:00Z")
        store.markConnectivityRestored(restoredAt.toEpochMilli())
        assertFalse(store.state(day, account.id).waitingForConnectivity)
        assertEquals(restoredAt.toEpochMilli(), store.state(day, account.id).nextRetryAtEpochMs)

        // 随后常规重评（networkRestored = false）依然能在零点前派发补发
        val normalEval = DailySchedulePlanner.evaluateNow(
            restoredAt.plusSeconds(10), account, listOf(lateFriend), emptyList(), ZoneOffset.UTC,
            accountNetworkDefer = store.stateForScheduling(day, account.id, networkRestored = false),
        )
        assertEquals(1, normalEval.dueTargets.size)
        assertTrue(normalEval.dueTargets.single().isOfflineCatchup)

        // FGS 被拒后的 15 秒短重试最多触发 3 次，且严格钳制在午夜前
        val midnightMs = Instant.parse("2026-12-11T00:00:00Z").toEpochMilli()
        val r1 = store.scheduleShortHandoffRetry(day, account.id, restoredAt.toEpochMilli(), midnightMs)
        val r2 = store.scheduleShortHandoffRetry(day, account.id, restoredAt.plusSeconds(20).toEpochMilli(), midnightMs)
        val r3 = store.scheduleShortHandoffRetry(day, account.id, restoredAt.plusSeconds(40).toEpochMilli(), midnightMs)
        val r4 = store.scheduleShortHandoffRetry(day, account.id, restoredAt.plusSeconds(60).toEpochMilli(), midnightMs)
        assertNotNull(r1)
        assertNotNull(r2)
        assertNotNull(r3)
        assertNull(r4)
    }

    @Test fun deniedForegroundStartRetriesThroughNormalSchedulingWithoutReplacingNewerDefers() {
        val store = AccountNetworkDeferStore()
        val offlineAt = Instant.parse("2026-12-10T06:58:00Z").toEpochMilli()
        val reconnectedAt = offlineAt + 60_000L
        val alarmAt = reconnectedAt + 15_000L
        val proof = OfflineTargetProof(dueAtEpochMs = offlineAt - 60_000L, cutoffAtEpochMs = offlineAt + 120_000L)
        store.recordScheduledNetworkDefer(day, account.id, mapOf(friends.first().id to proof), offlineAt)
        store.retryAfterDeniedNetworkRestoredWake(day, account.id, reconnectedAt, alarmAt)
        assertEquals(alarmAt, store.state(day, account.id).nextRetryAtEpochMs)
        assertEquals(1, store.state(day, account.id).deferCount)
        val newDefer = store.recordScheduledNetworkDefer(day, account.id, emptyMap(), alarmAt + 1L)
        store.retryAfterDeniedNetworkRestoredWake(day, account.id, reconnectedAt, alarmAt)
        assertEquals(newDefer, store.state(day, account.id))
    }

    @Test fun persistedDefersArePrunedAndRecoveryLeavesOnlyUnprocessedProof() {
        var persisted = emptyMap<String, AccountNetworkDeferState>()
        val store = AccountNetworkDeferStore(onPersist = { persisted = it })
        val yesterday = LocalDate.parse(day).minusDays(32)
        val proof = OfflineTargetProof(dueAtEpochMs = 1_000L, cutoffAtEpochMs = 2_000L, windowStartAtEpochMs = 500L)
        for (offset in 0L..32L) {
            val date = yesterday.plusDays(offset).toString()
            store.recordScheduledNetworkDefer(
                date, account.id, mapOf("" to proof, "first" to proof, "second" to proof), 0L,
            )
        }
        assertEquals(32, persisted.size)
        assertEquals(AccountNetworkDeferState(), store.state(yesterday.toString(), account.id))
        val restored = AccountNetworkDeferStore(persisted)
        restored.clearOnNetworkRecovered(day, account.id)
        restored.removeOfflineTargets(day, account.id, listOf("first"))
        assertEquals(setOf("second"), restored.state(day, account.id).offlineTargetIds)
        assertEquals(proof, restored.state(day, account.id).offlineProofs["second"])
        assertEquals(0, restored.state(day, account.id).deferCount)
        assertNull(restored.state(day, account.id).nextRetryAtEpochMs)
        restored.clearAllForAccountDate(day, account.id)
        assertFalse(restored.state(day, account.id).offlineTargetIds.isNotEmpty())
    }
}
