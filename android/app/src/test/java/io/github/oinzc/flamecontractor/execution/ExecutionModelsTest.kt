package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.core.storage.OfficialSparkLitStore
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.StickerObservation
import io.github.oinzc.flamecontractor.domain.BatchTargetOutcome
import io.github.oinzc.flamecontractor.domain.SendGuard
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionModelsTest {

    @Test
    fun stickerSuccessCannotCreditAnotherBusinessDay() {
        val date = LocalDate.of(2026, 12, 31)
        val zone = ZoneId.of("Asia/Shanghai")
        val midnight = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        fun check(result: SendExecutionResult, at: Long) =
            ExecutionServiceStoreOps.checkStickerConfirmationDate(result, date, zone, at)
        val sent = SendExecutionResult(JobStatus.SUCCEEDED, inputMethodUsed = "sticker_click")
        assertEquals(sent, check(sent, midnight - 1))
        val reviewed = check(sent, midnight)
        assertEquals(JobStatus.UNKNOWN_REQUIRES_REVIEW, reviewed.jobStatus)
        assertEquals(FailureClass.UNKNOWN_OUTCOME, reviewed.failureClass)
        assertEquals("unknown_outcome", reviewed.attemptErrorCode("130"))
        val failed = reviewed.copy(stickerObservation = StickerObservation.FAILURE_SIGNAL)
        assertEquals(failed, check(failed, midnight))
        val text = sent.copy(inputMethodUsed = "js_execCommand")
        assertEquals(text, check(text, midnight))
    }

    @Test
    fun stickerPeerMustHaveAnUnambiguousLiveUid() {
        val store = DouyinWebExecutor.IdentityStore()
        assertEquals("202", store.stickerPeerUid("202"))
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Resolved("202"),
            store.resolveStickerPeerUid("202"),
        )
        assertNull(store.stickerPeerUid("peer"))
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Missing,
            store.resolveStickerPeerUid("peer"),
        )
        val pair = """[{"sec_uid":"peer","uid":"202"}]"""
        store.ingestIdentityJson(pair, fromCache = true)
        assertNull(store.stickerPeerUid("peer"))
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Missing,
            store.resolveStickerPeerUid("peer"),
        )
        store.ingestIdentityJson(pair)
        assertEquals("202", store.stickerPeerUid("peer"))
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Resolved("202"),
            store.resolveStickerPeerUid("peer"),
        )
        store.ingestIdentityJson("""[{"sec_uid":"peer","uid":"303"}]""")
        store.ingestIdentityJson(pair)
        assertNull(store.stickerPeerUid("peer"))
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
            store.resolveStickerPeerUid("peer"),
        )
        store.clear()
        assertNull(store.stickerPeerUid("peer"))
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Missing,
            store.resolveStickerPeerUid("peer"),
        )
    }

    @Test
    fun cachedIdentityChannelNeverPollutesLivePeerUidsAndDetectsUidConflictsRegardlessOfCallbackOrder() = runBlocking {
        val cachedPayload = """{"users":[{"sec_uid":"peerA","uid":"202","remark_name":"甲"}],"groups":[]}"""
        val usersOnlyJson = """[{"sec_uid":"peerA","uid":"202","remark_name":"甲"}]"""
        val conflictingUsersJson = """[
            {"sec_uid":"peerConflict","uid":"202","remark_name":"乙","nickname":"乙"},
            {"sec_uid":"peerConflict","uid":"303","remark_name":"乙","nickname":"乙"}
        ]"""

        // 回调顺序 1：onCachedIdentityRecords 先完成，再 onAsyncResult
        val store1 = DouyinWebExecutor.IdentityStore()
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val bridge1 = DouyinWebExecutor.FlameBridge(store1, scope1)
            val call1 = bridge1.registerAsyncCall("c1")
            bridge1.onCachedIdentityRecords(usersOnlyJson)
            bridge1.awaitPendingJobs(2_000L)
            bridge1.onAsyncResult("c1", cachedPayload)
            store1.ingestIdentityJson(call1.await(), fromCache = true)
            assertEquals(
                DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Missing,
                store1.resolveStickerPeerUid("peerA"),
            )
            assertNull(store1.stickerPeerUid("peerA"))
        } finally {
            scope1.cancel()
        }

        // 回调顺序 2：onAsyncResult 先完成，再 onCachedIdentityRecords
        val store2 = DouyinWebExecutor.IdentityStore()
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val bridge2 = DouyinWebExecutor.FlameBridge(store2, scope2)
            val call2 = bridge2.registerAsyncCall("c2")
            bridge2.onAsyncResult("c2", cachedPayload)
            store2.ingestIdentityJson(call2.await(), fromCache = true)
            bridge2.onCachedIdentityRecords(usersOnlyJson)
            bridge2.awaitPendingJobs(2_000L)
            assertEquals(
                DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Missing,
                store2.resolveStickerPeerUid("peerA"),
            )
            // 同键不同 UID 在缓存中保留冲突，区分 Conflict 与 Missing
            bridge2.onCachedIdentityRecords(conflictingUsersJson)
            bridge2.awaitPendingJobs(2_000L)
            assertEquals(
                DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
                store2.resolveStickerPeerUid("peerConflict"),
            )
            // 两个不同 sec_uid 指向同一实时数字 UID 也必须判定冲突
            store2.ingestIdentityJson("""[{"sec_uid":"s1","uid":"909"}]""")
            store2.ingestIdentityJson("""[{"sec_uid":"s2","uid":"909"}]""")
            assertEquals(
                DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
                store2.resolveStickerPeerUid("s1"),
            )
            assertEquals(
                DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
                store2.resolveStickerPeerUid("s2"),
            )
            assertEquals(
                DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
                store2.resolveStickerPeerUid("909"),
            )
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun cachedHintsAndForeignPeerUidsDetectCrossFriendConflictsWithoutExcludingSelf() {
        val store = DouyinWebExecutor.IdentityStore()
        store.ingestIdentityJson(
            """[
                {"sec_uid":"self_sec","uid":"101","nickname":"本人"},
                {"sec_uid":"target_sec","uid":"202","remark_name":"甲"},
                {"sec_uid":"other_sec","uid":"999","remark_name":"甲"},
                {"uid":"888","nickname":"纯数字好友"}
            ]""",
            fromCache = true,
        )
        // 缓存不建立实时 peerUid，但提供只读冲突比对提示与异友 UID 集合（排除本人 101）
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Missing,
            store.resolveStickerPeerUid("target_sec"),
        )
        assertEquals("202", store.cachedStickerPeerUidHint("target_sec"))
        val foreign = store.foreignPeerUids(targetUserId = "target_sec", selfUid = "self_sec")
        assertTrue("999" in foreign)
        assertTrue("888" in foreign)
        assertFalse("202" in foreign)
        assertFalse("101" in foreign)

        // 实时映射到达后不再使用缓存提示
        store.ingestIdentityJson("""[{"sec_uid":"target_sec","uid":"202","remark_name":"甲"}]""")
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Resolved("202"),
            store.resolveStickerPeerUid("target_sec"),
        )
        assertNull(store.cachedStickerPeerUidHint("target_sec"))

        // 缓存中两个不同 sec_uid 共享同一 UID 时判定冲突
        val conflictStore = DouyinWebExecutor.IdentityStore()
        conflictStore.ingestIdentityJson(
            """[
                {"sec_uid":"dup_a","uid":"777"},
                {"sec_uid":"dup_b","uid":"777"}
            ]""",
            fromCache = true,
        )
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
            conflictStore.resolveStickerPeerUid("dup_a"),
        )
        assertEquals(
            DouyinWebExecutor.IdentityStore.StickerPeerUidStatus.Conflict,
            conflictStore.resolveStickerPeerUid("dup_b"),
        )
    }

    @Test
    fun flameBridgeAwaitPendingJobsNeverThrowsNoSuchElementUnderConcurrentCompletion() = runBlocking {
        val store = DouyinWebExecutor.IdentityStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val bridge = DouyinWebExecutor.FlameBridge(store, scope)
            val payload = """[{"sec_uid":"stress_peer","uid":"555","nickname":"压测"}]"""
            val producer = launch(Dispatchers.Default) {
                repeat(4_000) {
                    bridge.onIdentityRecords(payload)
                    if (it % 16 == 0) Thread.yield()
                }
            }
            val waiter = launch(Dispatchers.Default) {
                repeat(4_000) {
                    bridge.awaitPendingJobs(600L)
                    if (it % 16 == 0) Thread.yield()
                }
            }
            producer.join()
            waiter.join()
            bridge.awaitPendingJobs(2_000L)
            assertEquals("555", store.stickerPeerUid("stress_peer"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun stickerObservationsOnlySupplementTheAttemptAndBatchCodes() {
        val result = SendExecutionResult(
            jobStatus = JobStatus.UNKNOWN_REQUIRES_REVIEW,
            failureClass = FailureClass.UNKNOWN_OUTCOME,
            inputMethodUsed = "sticker_click",
            stickerObservation = StickerObservation.NO_GROWTH,
        )
        assertEquals("unknown_outcome", result.attemptErrorCode("130.0"))
        val unrelated = listOf(
            BatchTargetOutcome(JobStatus.SUCCEEDED, stickerObservation = StickerObservation.SAMPLE_MISSING),
            BatchTargetOutcome(JobStatus.UNKNOWN_REQUIRES_REVIEW, FailureClass.UNKNOWN_OUTCOME),
            BatchTargetOutcome(JobStatus.FAILED_TERMINAL, FailureClass.OTHER),
        )
        assertEquals("", ExecutionServiceStoreOps.batchStickerDetail(unrelated))
        val reviewed = BatchTargetOutcome(result.jobStatus, result.failureClass, stickerObservation = result.stickerObservation)
        assertEquals(
            " stickerObs=no_growth:2,pending:1",
            ExecutionServiceStoreOps.batchStickerDetail(
                unrelated + reviewed + reviewed.copy(stickerObservation = StickerObservation.PENDING) + reviewed,
            ),
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun accountObservationEmitsOnlyChangesForTheSelectedAccount() = runTest {
        val bus = ExecutionRuntimeBus
        bus.resetForTest()
        try {
            val seen = mutableListOf<AccountExecutionSnapshot>()
            val collection = launch(start = CoroutineStart.UNDISPATCHED) {
                bus.observeAccount("a").take(3).toList(seen)
            }
            bus.markSubmitting("b", "b1", ExecutionCommandKind.MANUAL_SCAN, nowMs = 10L)
            runCurrent()
            assertEquals(listOf(AccountExecutionSnapshot("a")), seen)
            bus.markSubmitting("a", "a1", ExecutionCommandKind.MANUAL_SCAN, nowMs = 11L)
            runCurrent()
            assertTrue(seen.last().isSubmitting)
            val active = ActiveRunSummary("a1", "a", ExecutionCommandKind.MANUAL_SCAN, startedAtEpochMs = 12L)
            bus.applyCoordinatorState(mapOf("a" to active), emptyMap(), ExecutionSummary(runningAccountCount = 1), 12L)
            collection.join()
            assertTrue(seen.last().isRunning)
            assertFalse(seen.last().isSubmitting)
            assertTrue(bus.currentAccount("b").isSubmitting)
            assertFalse(bus.rejectSubmitting("a", "a1", "已超时", 13L))
            assertEquals("a", bus.state.value.activeAccountId)
        } finally {
            bus.resetForTest()
        }
    }

    @Test
    fun queuedAcknowledgementReceiptAndProgressMatchRequestIdentity() {
        val bus = ExecutionRuntimeBus
        bus.resetForTest()
        try {
            val kind = ExecutionCommandKind.MANUAL_SINGLE_SEND
            bus.markSubmitting("a", "first", kind, nowMs = 20L)
            val queued = QueuedTaskInfo("first", "a", kind, enqueuedAtEpochMs = 21L)
            bus.applyCoordinatorState(emptyMap(), mapOf("a" to listOf(queued)), ExecutionSummary(queuedTaskCount = 1), 21L)
            assertEquals(queued, bus.currentAccount("a").primaryQueued)
            assertFalse(bus.currentAccount("a").isSubmitting)
            val active = ActiveRunSummary("first", "a", kind, startedAtEpochMs = 22L)
            bus.applyCoordinatorState(mapOf("a" to active), emptyMap(), ExecutionSummary(runningAccountCount = 1), 22L)
            assertFalse(bus.updateActiveProgress("a", "old", stage = ExecutionRunStage.SENDING, nowMs = 23L))
            assertTrue(bus.updateActiveProgress("a", "first", stage = ExecutionRunStage.CONFIRMING, progressTotal = 2, nowMs = 24L))
            bus.applyCoordinatorState(mapOf("a" to active), emptyMap(), ExecutionSummary(runningAccountCount = 1), 25L)
            assertEquals(ExecutionRunStage.CONFIRMING, bus.currentAccount("a").active?.stage)
            assertEquals(2, bus.state.value.progressTotal)
            val receipt = ExecutionReceipt("first", "a", kind, ExecutionRequestPhase.COMPLETED, "发送成功", successCount = 1, finishedAtEpochMs = 26L)
            bus.recordReceipt(receipt)
            bus.applyCoordinatorState(emptyMap(), emptyMap(), ExecutionSummary(), 27L)
            assertEquals(receipt, bus.currentAccount("a").lastReceipt)
            assertFalse(bus.state.value.running)
            assertEquals("发送成功", bus.state.value.lastMessage)
        } finally {
            bus.resetForTest()
        }
    }

    @Test
    fun rejectionBlocksLateSubmissionAndLeavesOtherAccountsUntouched() {
        val bus = ExecutionRuntimeBus
        bus.resetForTest()
        try {
            val kind = ExecutionCommandKind.MANUAL_SCAN
            assertTrue(bus.markSubmitting("a", "late", kind, nowMs = 10L))
            assertTrue(bus.markSubmitting("b", "valid", kind, nowMs = 11L))
            assertTrue(bus.rejectSubmitting("a", "late", "未收到服务确认", 12L))
            assertFalse(bus.markSubmitting("a", "late", kind, nowMs = 13L))
            assertFalse(bus.clearSubmitting("b", "late"))
            assertTrue(bus.isRequestStaleOrRejected("late"))
            assertEquals(ExecutionRequestPhase.REJECTED, bus.currentAccount("a").lastReceipt?.phase)
            assertTrue(bus.currentAccount("b").isSubmitting)
        } finally {
            bus.resetForTest()
        }
    }

    @Test
    fun scanProbeAndLoginPromptCanBeClearedByAccountOrThroughLegacyApi() {
        val bus = ExecutionRuntimeBus
        bus.resetForTest()
        try {
            val scanA = ScanReconciliationSnapshot("scan-a", 10L, 1, 1, emptyList())
            val scanB = scanA.copy(scanRunId = "scan-b")
            val probeA = StructureProbeReport(10L, true, true, "digest", "version", emptyList(), "A")
            val probeB = probeA.copy(summary = "B")
            bus.recordAccountScanSnapshot("a", scanA, 10L)
            bus.recordAccountScanSnapshot("b", scanB, 11L)
            bus.recordAccountProbeReport("a", probeA, 12L)
            bus.recordAccountProbeReport("b", probeB, 13L)
            bus.setLoginChoicePrompt("a", true, 14L)
            bus.setLoginChoicePrompt("b", true, 15L)
            assertEquals("b", bus.state.value.latestScanSnapshotAccountId)
            assertEquals(probeB, bus.state.value.latestProbeReport)
            bus.clearScanSnapshot("a")
            bus.clearProbeReport("a")
            bus.clearLoginChoicePrompt("a")
            assertNull(bus.currentAccount("a").latestScanSnapshot)
            assertNull(bus.currentAccount("a").latestProbeReport)
            assertFalse(bus.currentAccount("a").needsLoginChoicePrompt)
            assertEquals(scanB, bus.currentAccount("b").latestScanSnapshot)
            assertEquals(probeB, bus.currentAccount("b").latestProbeReport)
            assertTrue(bus.currentAccount("b").needsLoginChoicePrompt)
            bus.clearScanSnapshot()
            bus.clearProbeReport()
            bus.clearLoginChoicePrompt()
            assertNull(bus.state.value.latestScanSnapshot)
            assertNull(bus.state.value.latestProbeReport)
            assertFalse(bus.state.value.needsLoginChoicePrompt)

            val legacy = ExecutionLiveState(running = true, activeAccountId = "legacy", latestScanSnapshot = scanA)
            bus.update { legacy }
            assertEquals(legacy, bus.state.value)
            bus.clearScanSnapshot()
            assertEquals(legacy.copy(latestScanSnapshot = null), bus.state.value)
        } finally {
            bus.resetForTest()
        }
    }

    @Test
    fun inferSparkLitTodayDistinguishesGrayIconsLitIconsAndConservativeUnknownCases() {
        val grayVariants = listOf(
            "couple/gray_couple.png",
            "normal/gray_normal.png",
            "family/gray_family.png",
            "soulmate/gray_soulmate.png",
            "mate/gray_mate.png",
            "bosom/gray_bosom.png",
            "normal/GRAY_normal.png",
            "https://lf3-cdn.douyin.com/obj/flame_icon/bosom/gray_bosom.png?x-expires=123",
        )
        for (variant in grayVariants) {
            assertEquals(
                "Expected gray icon $variant -> false",
                false,
                ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                    iconVariant = variant,
                    sparkDays = 42,
                    sparkLabel = null,
                ),
            )
        }

        val litVariants = listOf(
            "normal/normal_normal.png",
            "couple/couple_normal.png",
            "family/family_normal.png",
            "soulmate/soulmate_normal.png",
            "mate/mate_normal.png",
            "bosom/bosom_normal.png",
            "https://lf3-cdn.douyin.com/obj/flame_icon/normal/normal_normal.png?sig=abc",
        )
        for (variant in litVariants) {
            assertEquals(
                "Expected lit icon $variant -> true",
                true,
                ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                    iconVariant = variant,
                    sparkDays = 18,
                    sparkLabel = null,
                ),
            )
        }

        // 保守回退 null：无图标、天数为 0 / null、异常文本（重燃/消失）、非法路径
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = null,
                sparkDays = 18,
                sparkLabel = null,
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/normal_normal.png",
                sparkDays = 0,
                sparkLabel = null,
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/normal_normal.png",
                sparkDays = null,
                sparkLabel = null,
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/normal_normal.png",
                sparkDays = 12,
                sparkLabel = "重燃中 1/3",
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/normal_normal.png",
                sparkDays = 12,
                sparkLabel = "2天后消失",
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/normal_normal.png",
                sparkDays = 12,
                sparkLabel = "点亮中 1/3",
            ),
        )
        assertEquals(
            false,
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/gray_normal.png",
                sparkDays = null,
                sparkLabel = "点亮中 1/3",
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "https://example.com/no_marker/normal.png",
                sparkDays = 12,
                sparkLabel = null,
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "../secret/normal.png",
                sparkDays = 12,
                sparkLabel = null,
            ),
        )
        assertNull(
            ScanReconciliationBuilder.inferSparkLitTodayFromIconVariant(
                iconVariant = "normal/",
                sparkDays = 12,
                sparkLabel = null,
            ),
        )
    }

    @Test
    fun inferSparkKindRecognizesAllSixDouyinSparkKindsWithoutSoulmateMateCollision() {
        assertEquals("couple", ScanReconciliationBuilder.inferSparkKindFromIconVariant("couple/gray_couple.png"))
        assertEquals("family", ScanReconciliationBuilder.inferSparkKindFromIconVariant("family/gray_family.png"))
        assertEquals("normal", ScanReconciliationBuilder.inferSparkKindFromIconVariant("normal/normal_normal.png"))
        assertEquals("soulmate", ScanReconciliationBuilder.inferSparkKindFromIconVariant("soulmate/gray_soulmate.png"))
        assertEquals("mate", ScanReconciliationBuilder.inferSparkKindFromIconVariant("mate/gray_mate.png"))
        assertEquals("bosom", ScanReconciliationBuilder.inferSparkKindFromIconVariant("bosom/gray_bosom.png"))
        assertNull(ScanReconciliationBuilder.inferSparkKindFromIconVariant("unknown/icon.png"))

        // hasOfficialSpark 严格边界：仅正整数天数 / 官方状态文案 / 容器内火花类型（含仅图标占位）成立
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(1, null, null))
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(null, null, "重燃中 1/3"))
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(null, null, "点亮中 1/3"))
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(null, null, "3天后消失"))
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(null, "couple", null))
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(null, ScanReconciliationBuilder.UNKNOWN_SPARK_KIND, null))
        assertFalse(ScanReconciliationBuilder.hasOfficialSpark(null, null, null))
        assertFalse(ScanReconciliationBuilder.hasOfficialSpark(0, null, null))
        assertFalse(ScanReconciliationBuilder.hasOfficialSpark(null, null, "无火花"))
        assertFalse(ScanReconciliationBuilder.hasOfficialSpark(10, "normal", "无火花"))
    }

    @Test
    fun codecRoundTripsSparkLitTodayAndDecodesLegacyJsonWithoutFieldAsNull() {
        val snapshot = ScanReconciliationSnapshot(
            scanRunId = "scan-lit-1",
            scannedAtEpochMs = 1_764_000_000_000L,
            discoveredCount = 3,
            sparkCount = 3,
            candidates = listOf(
                candidate(name = "已亮好友", sparkKind = "normal", sparkDays = 20, litToday = true),
                candidate(name = "灰火知己", sparkKind = "soulmate", sparkDays = 88, litToday = false),
                candidate(name = "未知搭子", sparkKind = "mate", sparkDays = null, sparkLabel = "重燃中", litToday = null),
            ),
        )

        val encoded = ScanReconciliationCodec.encode(snapshot)
        val decoded = ScanReconciliationCodec.decode(encoded)
        assertEquals(snapshot, decoded)
        assertEquals(true, decoded.candidates[0].sparkLitToday)
        assertEquals(false, decoded.candidates[1].sparkLitToday)
        assertNull(decoded.candidates[2].sparkLitToday)

        // 兼容老版本无 sparkLitToday 字段的持久化 JSON
        val legacyJson = """
            {
              "scanRunId": "scan-legacy",
              "scannedAtEpochMs": 1764000000000,
              "discoveredCount": 1,
              "sparkCount": 1,
              "candidates": [
                {
                  "displayName": "旧快照好友",
                  "conversationType": "friend",
                  "sparkDays": 15,
                  "sparkKind": "bosom",
                  "sparkLabel": null,
                  "matchStatus": "BOUND",
                  "platformUserId": "uid_1",
                  "platformHandle": null,
                  "platformConversationId": null,
                  "matchDetail": null,
                  "alreadyImported": true,
                  "existingTargetId": "t1",
                  "preselected": false
                }
              ]
            }
        """.trimIndent()
        val legacyDecoded = ScanReconciliationCodec.decode(legacyJson)
        assertEquals(1, legacyDecoded.candidates.size)
        assertNull(legacyDecoded.candidates[0].sparkLitToday)
        assertEquals("bosom", legacyDecoded.candidates[0].sparkKind)
    }

    @Test
    fun extractOfficialSparkLitUpdatesMatchesActiveImportedTargetsAndSkipsAmbiguous() {
        val activeTarget1 = target("t1", "好友A")
        val activeTarget2 = target("t2", "好友B")
        val activeTarget3 = target("t3", "同名好友")
        val activeTarget4 = target("t4", "无官方火花好友")
        val deletedTarget = target("t_del", "已删好友", deletedAt = 999L)

        val candidates = listOf(
            candidate(name = "好友A", sparkKind = "normal", sparkDays = 10, litToday = true, alreadyImported = true, existingTargetId = "t1"),
            candidate(name = "好友B", sparkKind = "couple", sparkDays = 20, litToday = false, alreadyImported = true, existingTargetId = "t2"),
            candidate(
                name = "同名好友",
                sparkKind = "family",
                sparkDays = 30,
                litToday = true,
                matchStatus = MatchStatus.AMBIGUOUS,
                alreadyImported = true,
                existingTargetId = "t3",
            ),
            candidate(
                name = "无官方火花好友",
                sparkKind = null,
                sparkDays = null,
                sparkLabel = null,
                litToday = true,
                alreadyImported = true,
                existingTargetId = "t4",
            ),
            candidate(name = "未导入好友", sparkKind = "bosom", sparkDays = 5, litToday = true, alreadyImported = false, existingTargetId = null),
            candidate(name = "已删好友", sparkKind = "mate", sparkDays = 5, litToday = true, alreadyImported = true, existingTargetId = "t_del"),
        )

        val updates = ExecutionServiceStoreOps.extractOfficialSparkLitUpdates(
            existingTargets = listOf(activeTarget1, activeTarget2, activeTarget3, activeTarget4, deletedTarget),
            candidates = candidates,
        )
        assertEquals(mapOf("t1" to true, "t2" to false, "t4" to null), updates)
    }

    @Test
    fun makeupBatchSkipsOfficiallyLitTargetsWhileKeepingUnknownBlockedAndGrayPending() {
        val businessDate = "2026-11-25"
        val litStore = OfficialSparkLitStore()
        litStore.recordScanResults(
            accountId = DEFAULT_ACCOUNT_ID,
            businessDate = businessDate,
            updates = mapOf(
                "t_lit" to true,
                "t_gray" to false,
                "t_unknown_lit" to true,
            ),
            scannedAtEpochMs = 1_000L,
        )

        val tLocalDone = target("t_local_done", "本机已发")
        val tLit = target("t_lit", "抖音已亮")
        val tGray = target("t_gray", "抖音灰火")
        val tUnknownLit = target("t_unknown_lit", "待核对即使亮火也拦截")

        val jobsByTarget = mapOf(
            tLocalDone.id to listOf(job(tLocalDone.id, businessDate, JobStatus.SUCCEEDED)),
            tUnknownLit.id to listOf(job(tUnknownLit.id, businessDate, JobStatus.UNKNOWN_REQUIRES_REVIEW)),
        )

        val plan = ExecutionServiceStoreOps.planManualMakeupBatch(
            enabledTargets = listOf(tLocalDone, tLit, tGray, tUnknownLit),
            jobsByTarget = jobsByTarget,
            businessDate = businessDate,
            officialSparkLitStore = litStore,
        )

        assertEquals(listOf(tGray), plan.targetsToRun)
        assertEquals(listOf(tLit), plan.officialLitSkippedTargets)
        // tUnknownLit 即使在 OfficialSparkLitStore 为 true 也绝不能归入 officialLitSkippedTargets 或 targetsToRun
        assertFalse(plan.targetsToRun.any { it.id == tUnknownLit.id })
        assertFalse(plan.officialLitSkippedTargets.any { it.id == tUnknownLit.id })

        // 全部已发或抖音已点亮时的 noop 提示语
        val allCoveredMessage = ExecutionServiceStoreOps.resolveManualBatchNoopMessage(
            enabledTargets = listOf(tLocalDone, tLit),
            jobsByTarget = mapOf(tLocalDone.id to listOf(job(tLocalDone.id, businessDate, JobStatus.SUCCEEDED))),
            businessDate = businessDate,
            forceAll = false,
            preSkippedCount = 1,
            preSkipSummary = "1 位${ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY}",
            officialSparkLitStore = litStore,
        )
        assertEquals("今日启用好友已全部续过火（含抖音已点亮），无需补发", allCoveredMessage)

        // 若存在 UNKNOWN_REQUIRES_REVIEW，即使该好友抖音已点亮，仍必须优先报待核对拦截
        val blockedMessage = ExecutionServiceStoreOps.resolveManualBatchNoopMessage(
            enabledTargets = listOf(tLocalDone, tLit, tUnknownLit),
            jobsByTarget = jobsByTarget,
            businessDate = businessDate,
            forceAll = false,
            preSkippedCount = 1,
            preSkipSummary = "1 位${ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY}",
            officialSparkLitStore = litStore,
        )
        assertTrue(blockedMessage.contains("待核对"))
    }

    private fun candidate(
        name: String,
        sparkKind: String? = "normal",
        sparkDays: Int? = 10,
        sparkLabel: String? = null,
        litToday: Boolean? = null,
        matchStatus: MatchStatus = MatchStatus.BOUND,
        alreadyImported: Boolean = false,
        existingTargetId: String? = null,
    ): ScannedChatCandidate = ScannedChatCandidate(
        displayName = name,
        conversationType = "friend",
        sparkDays = sparkDays,
        sparkKind = sparkKind,
        sparkLabel = sparkLabel,
        matchStatus = matchStatus,
        platformUserId = if (matchStatus == MatchStatus.BOUND) "uid_$name" else null,
        platformHandle = null,
        platformConversationId = null,
        matchDetail = null,
        alreadyImported = alreadyImported,
        existingTargetId = existingTargetId,
        preselected = false,
        sparkLitToday = litToday,
    )

    private fun target(
        id: String,
        name: String,
        deletedAt: Long? = null,
    ): ContractTargetEntity = ContractTargetEntity(
        id = id,
        accountId = DEFAULT_ACCOUNT_ID,
        nicknameSnapshot = name,
        templateId = "tpl_1",
        deletedAt = deletedAt,
    )

    private fun job(
        targetId: String,
        businessDate: String,
        status: JobStatus,
    ): SendJobEntity = SendJobEntity(
        id = "job_$targetId",
        accountId = DEFAULT_ACCOUNT_ID,
        targetId = targetId,
        businessDate = businessDate,
        messageSlotId = SendGuard.DAILY_SLOT_ID,
        status = status,
    )

    @Test
    fun recentReceiptsPreservesEarlierScanReceiptAfterSubsequentAccountReceipts() {
        ExecutionRuntimeBus.resetForTest()
        try {
            val scanReceipt = ExecutionReceipt(
                requestId = "scan-1",
                accountId = "acct-a",
                kind = ExecutionCommandKind.MANUAL_SCAN,
                phase = ExecutionRequestPhase.FAILED,
                message = "服务中断，未开始",
                finishedAtEpochMs = 1_000L,
            )
            val sendReceipt = ExecutionReceipt(
                requestId = "send-2",
                accountId = "acct-a",
                kind = ExecutionCommandKind.MANUAL_SINGLE_SEND,
                phase = ExecutionRequestPhase.FAILED,
                message = "服务中断，未开始",
                finishedAtEpochMs = 1_001L,
            )
            ExecutionRuntimeBus.recordReceipt(scanReceipt)
            ExecutionRuntimeBus.recordReceipt(sendReceipt)

            val snap = ExecutionRuntimeBus.currentAccount("acct-a")
            assertEquals("send-2", snap.lastReceipt?.requestId)
            assertEquals(scanReceipt, snap.receiptFor("scan-1"))
            assertEquals(sendReceipt, snap.receiptFor("send-2"))
            assertNull(snap.receiptFor("missing"))
        } finally {
            ExecutionRuntimeBus.resetForTest()
        }
    }

    @Test
    fun requestAliasResolvesDeduplicatedScanReceiptAndClearsSubmitting() {
        ExecutionRuntimeBus.resetForTest()
        try {
            assertTrue(
                ExecutionRuntimeBus.markSubmitting(
                    accountId = "acct-a",
                    requestId = "scan-dup",
                    kind = ExecutionCommandKind.MANUAL_SCAN,
                    nowMs = 1_000L,
                ),
            )
            ExecutionRuntimeBus.recordRequestAlias(
                accountId = "acct-a",
                duplicateRequestId = "scan-dup",
                existingRequestId = "scan-orig",
                nowMs = 1_100L,
            )
            assertFalse(ExecutionRuntimeBus.currentAccount("acct-a").isSubmitting)
            assertNull(ExecutionRuntimeBus.currentAccount("acct-a").receiptFor("scan-dup"))

            val completed = ExecutionReceipt(
                requestId = "scan-orig",
                accountId = "acct-a",
                kind = ExecutionCommandKind.MANUAL_SCAN,
                phase = ExecutionRequestPhase.COMPLETED,
                message = "扫描完成",
                scanRunId = "run-42",
                finishedAtEpochMs = 2_000L,
            )
            ExecutionRuntimeBus.recordReceipt(completed)

            val snap = ExecutionRuntimeBus.currentAccount("acct-a")
            assertEquals(completed, snap.receiptFor("scan-dup"))
            assertEquals("run-42", snap.receiptFor("scan-dup")?.scanRunId)

            // Guard against cyclic aliases
            ExecutionRuntimeBus.recordRequestAlias("acct-a", "cycle-a", "cycle-b", nowMs = 2_100L)
            ExecutionRuntimeBus.recordRequestAlias("acct-a", "cycle-b", "cycle-a", nowMs = 2_101L)
            assertNull(ExecutionRuntimeBus.currentAccount("acct-a").receiptFor("cycle-a"))
        } finally {
            ExecutionRuntimeBus.resetForTest()
        }
    }
}
