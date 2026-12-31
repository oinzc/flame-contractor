package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.identity.ConversationMatch
import io.github.oinzc.flamecontractor.core.identity.IdentityMatch
import io.github.oinzc.flamecontractor.core.identity.MatchStatus
import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import io.github.oinzc.flamecontractor.data.db.AccountDao
import io.github.oinzc.flamecontractor.data.db.AccountCountRow
import io.github.oinzc.flamecontractor.data.db.AccountDailyHeatmapRow
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.AccountTargetDateRow
import io.github.oinzc.flamecontractor.data.db.AttemptStatus
import io.github.oinzc.flamecontractor.data.db.ContractTargetEntity
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.data.db.FailureClass
import io.github.oinzc.flamecontractor.data.db.JobStatus
import io.github.oinzc.flamecontractor.data.db.SendAttemptEntity
import io.github.oinzc.flamecontractor.data.db.SendJobDao
import io.github.oinzc.flamecontractor.data.db.SendJobEntity
import io.github.oinzc.flamecontractor.data.db.TargetSucceededJobCounts
import io.github.oinzc.flamecontractor.domain.AuthProbeOutcome
import io.github.oinzc.flamecontractor.domain.SendGuard
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinJsScriptsTest {
    @Test
    fun lookupFailuresRecordOnlyFixedCodesAndRuntimeVersionsWithoutEnablingRetries() {
        val cases = mapOf(
            "input_missing" to "no_input", "input_reset" to "reset", "no_panel" to "no_panel",
            "scroll_stuck" to "incomplete", "page_pending" to "incomplete", "not_found" to "not_found",
            "uid_mismatch" to "identity", "unexpectedPrivateName" to "identity", "duplicate_rows" to "ambiguous",
        )
        val appVersion = io.github.oinzc.flamecontractor.BuildConfig.VERSION_NAME.substringBefore('-')
        for ((reason, code) in cases) {
            val failure = DouyinWebExecutor.OpenConversationResult(
                opened = false, exact = false, ambiguous = reason == "duplicate_rows", reason = reason,
            ).lookupFailure()
            assertEquals(JobStatus.FAILED_TERMINAL, failure.jobStatus)
            assertEquals(FailureClass.TARGET_UNCERTAIN, failure.failureClass)
            assertEquals("lookup.$code.$appVersion.w133", failure.attemptErrorCode("133.0.6943.137"))
            assertEquals("lookup.$code.$appVersion.w0", failure.attemptErrorCode("unknown"))
        }
        assertEquals(FailureClass.NETWORK.wireValue, SendExecutionResult(
            JobStatus.FAILED_RETRYABLE, FailureClass.NETWORK,
        ).attemptErrorCode("133"))
    }


    @Test
    fun indexedDbScriptUsesPerStoreClosureAndEventTargetResultWithoutSharedVar() {
        val script = DouyinJsScripts.buildReadIndexedDbIdentitiesJs()

        assertTrue(script.contains("stores.forEach"))
        assertTrue(script.contains("ev.target.result"))
        assertTrue(script.contains("onCachedIdentityRecords"))
        assertFalse(script.contains("bridge.onIdentityRecords"))
        assertTrue(script.contains("onGroupRecords"))
        assertTrue(script.contains("inspectNodeForGroup"))
        assertTrue(script.contains("(u.sec_uid || '') + '|' + (u.uid || '')"))
        assertFalse(script.contains("var allReq"))
        assertFalse(Regex("""for\s*\(\s*var\b""").containsMatchIn(script))
    }

    @Test
    fun stickerCategoryAndEvidenceScriptsEnforceGuardsUrlNormalizationAndSendEventLatch() {
        val bundle = SelectorBundle.defaults()
        val docStartJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()
        assertTrue(docStartJs.contains("__flameSendEvents"))
        assertTrue(docStartJs.contains("parseJsonPreservingLargeIds"))
        assertTrue(docStartJs.contains("Number.isSafeInteger"))
        assertTrue(docStartJs.contains("sticker.onNetEvent"))
        assertTrue(
            docStartJs.contains("(!this.responseType || this.responseType === 'text') && typeof this.responseText === 'string' && this.responseText"),
        )
        assertTrue(docStartJs.contains("else if (this.responseType === 'json' && this.response)"))

        val switchJs = DouyinJsScripts.buildSwitchStickerCategoryJs(bundle, "收藏")
        assertTrue(switchJs.contains("__flameFindStickerCategoryControl"))
        assertTrue(switchJs.contains("mediaBefore.sameChat()"))
        assertTrue(switchJs.contains("mediaBefore.sticker.canBegin()"))
        assertTrue(switchJs.contains("dispatchedAnyClick"))

        val clickJs = DouyinJsScripts.buildClickStickerJs(
            bundle = bundle,
            stickerName = "比心",
            stickerCategory = "收藏",
            fallbackIndex = 0,
            clickWallMs = 1234L,
        )
        assertTrue(clickJs.indexOf("mediaBefore.sameChat()") < clickJs.indexOf("var catControl = __flameFindStickerCategoryControl(panel"))
        assertFalse(clickJs.contains("dispatchSticker(slotTarget, null)"))

        val baselineJs = DouyinJsScripts.buildStickerBaselineJs(
            bundle = bundle,
            selfUid = "101",
            peerUid = "202",
            groupId = null,
            historySettled = true,
            targetType = "friend",
            peerConflict = false,
            cachedPeerUid = "202",
            foreignPeerUids = listOf("999"),
        )
        assertTrue(baselineJs.contains("isCurrentFiber"))
        assertTrue(baselineJs.contains("normalizeImageUrl"))
        assertTrue(baselineJs.contains("lockedServerId"))
        assertTrue(baselineJs.contains("beginPublish"))
        assertTrue(baselineJs.contains("__flameIsInQuoteSubtree"))
        assertTrue(baselineJs.contains("verifiedModelGrowth"))
        assertTrue(baselineJs.contains("modelPresent"))
        assertTrue(baselineJs.contains("Number.isNaN"))
        assertTrue(baselineJs.contains("foreignPeerSet"))

        val publishJs = DouyinJsScripts.buildClickSendButtonJs(
            bundle = bundle,
            stickerClickWallMs = 1000L,
            publishWallMs = 2000L,
        )
        assertTrue(publishJs.contains("matchesFirstClick(1000)"))
        assertTrue(publishJs.contains("beginPublish(2000)"))
        assertTrue(publishJs.contains("captureLocal()"))
    }

    @Test
    fun documentStartAndScanScriptsSupportChunkedProtoMultiEndpointsAndReactGroupFallback() {
        val docStartJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()
        assertTrue(docStartJs.contains("/v1/message/get_message_by_init"))
        assertTrue(docStartJs.contains("/v1/conversation/get_info_list_v2"))
        assertTrue(docStartJs.contains("/v1/conversation/get_user_conversation_list"))
        assertTrue(docStartJs.contains("onInitProtoChunk"))
        assertTrue(docStartJs.contains("PROTO_BRIDGE_CHUNK_SIZE"))
        assertTrue(docStartJs.contains("ArrayBuffer.isView"))

        val bundle = SelectorBundle.defaults()
        val scanJs = DouyinJsScripts.buildScrollAndCollectChatsJs(bundle)
        assertTrue(scanJs.contains("__flameInspectRowReactGroup"))
        assertTrue(scanJs.contains("domConversationType"))
        assertTrue(scanJs.contains("domGroupId"))
        assertTrue(scanJs.contains("domGroupTitle"))

        val visibleGroupJs = DouyinJsScripts.buildCollectVisibleGroupIdentitiesJs(bundle)
        assertTrue(visibleGroupJs.contains("__flameInspectRowReactGroup"))
        assertTrue(visibleGroupJs.contains("platform_conversation_id"))
    }

    @Test
    fun flameBridgeChunkedProtoAndIndexedDbGroupIngestionValidateStrictlyAndDetectAmbiguity() = runBlocking {
        val store = DouyinWebExecutor.IdentityStore()
        val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val bridge = DouyinWebExecutor.FlameBridge(store, bridgeScope)

            // 1) 分片 protobuf（乱序到达）重组后准确解析群聊 ID
            val protoPayload = buildTestGroupProto(
                "7310000000000000101" to "测试群甲",
                "7310000000000000102" to "测试群乙",
            )
            val b64 = Base64.getEncoder().encodeToString(protoPayload)
            val mid = b64.length / 2
            bridge.onInitProtoChunk("tx-1", 1, 2, b64.substring(mid))
            bridge.onInitProtoChunk("tx-1", 0, 2, b64.substring(0, mid))
            bridge.awaitPendingJobs(2_000L)

            val matchA = store.matchGroup("测试群甲")
            assertEquals(MatchStatus.BOUND, matchA.status)
            assertEquals("7310000000000000101", matchA.platformConversationId)
            assertEquals(setOf("7310000000000000102"), store.groupIdsForLabel("测试群乙"))

            // 2) IndexedDB 结构化 { users, groups } 注入：接受有效群与 0:2:<id>，拒绝 0:1:<id> 单聊和短 ID
            val idbJson = """
                {
                  "users": [
                    {"sec_uid": "sec_friend_1", "nickname": "老友甲", "remark_name": "铁哥们"}
                  ],
                  "groups": [
                    {"platform_conversation_id": "0:2:7310000000000000201", "title": "车友会", "conversation_type": "group"},
                    {"platform_conversation_id": "0:1:7310000000000000202", "title": "伪装群聊", "conversation_type": "group"},
                    {"platform_conversation_id": "12345", "title": "过短编号群", "conversation_type": "group"},
                    {"platform_conversation_id": "7310000000000000203", "title": "车友会", "conversation_type": "friend"}
                  ]
                }
            """.trimIndent()
            store.ingestIdentityJson(idbJson)

            assertEquals(MatchStatus.BOUND, store.matchUser("铁哥们").status)
            val clubMatch = store.matchGroup("车友会")
            assertEquals(MatchStatus.BOUND, clubMatch.status)
            assertEquals("7310000000000000201", clubMatch.platformConversationId)
            assertEquals(MatchStatus.NOT_OBSERVED, store.matchGroup("伪装群聊").status)
            assertEquals(MatchStatus.NOT_OBSERVED, store.matchGroup("过短编号群").status)

            // 3) DOM React 补充同名不同 ID 群聊时仍严格触发 AMBIGUOUS，绝不猜测绑定
            assertTrue(store.ingestGroupRecord("7310000000000000299", "车友会", fromDom = true))
            val ambigClub = store.matchGroup("车友会")
            assertEquals(MatchStatus.AMBIGUOUS, ambigClub.status)
            assertNull(ambigClub.platformConversationId)

            val stats = store.stats()
            assertEquals(1, stats.users)
            assertEquals(4, stats.groups)
            assertEquals(1, stats.protoHits)
            assertEquals(1, stats.idbGroups)
            assertEquals(1, stats.domGroups)
        } finally {
            bridgeScope.cancel()
        }
    }

    @Test
    fun resolveCandidateIdentityDoesNotMislabelUnobservedGroupAsFriend() {
        val noUser = IdentityMatch(status = MatchStatus.NOT_OBSERVED, detail = "未观察到用户")
        val noGroup = ConversationMatch(status = MatchStatus.NOT_OBSERVED, detail = "未观察到群")

        // 双方均未观察到且无 DOM 线索 -> conversationType = "unknown"（不再错误标为 friend）
        val unknown = DouyinWebExecutor.resolveCandidateIdentity(noUser, noGroup, domConversationType = null)
        assertEquals("unknown", unknown.conversationType)
        assertEquals(MatchStatus.NOT_OBSERVED, unknown.matchStatus)
        assertNull(unknown.platformUserId)
        assertNull(unknown.platformConversationId)

        // DOM 明确观察到群聊但无稳定 ID -> conversationType = "group" + NOT_OBSERVED
        val unobservedGroup = DouyinWebExecutor.resolveCandidateIdentity(noUser, noGroup, domConversationType = "group")
        assertEquals("group", unobservedGroup.conversationType)
        assertEquals(MatchStatus.NOT_OBSERVED, unobservedGroup.matchStatus)
        assertTrue(unobservedGroup.matchDetail.orEmpty().contains("群聊"))

        // 群聊唯一匹配 -> conversationType = "group" + BOUND
        val boundGroup = DouyinWebExecutor.resolveCandidateIdentity(
            noUser,
            ConversationMatch(
                status = MatchStatus.BOUND,
                platformConversationId = "7310000000000000301",
                conversationType = "group",
                candidateCount = 1,
                detail = "通过群会话 ID 唯一匹配群聊",
            ),
        )
        assertEquals("group", boundGroup.conversationType)
        assertEquals(MatchStatus.BOUND, boundGroup.matchStatus)
        assertEquals("7310000000000000301", boundGroup.platformConversationId)

        // 同名同时命中好友与群聊 -> AMBIGUOUS
        val bothBound = DouyinWebExecutor.resolveCandidateIdentity(
            IdentityMatch(status = MatchStatus.BOUND, platformUserId = "sec_u1", candidateCount = 1),
            ConversationMatch(status = MatchStatus.BOUND, platformConversationId = "7310000000000000302", candidateCount = 1),
        )
        assertEquals(MatchStatus.AMBIGUOUS, bothBound.matchStatus)
        assertEquals("unknown", bothBound.conversationType)
        assertNull(bothBound.platformUserId)
        assertNull(bothBound.platformConversationId)
    }

    private fun buildTestGroupProto(vararg groups: Pair<String, String>): ByteArray {
        fun encodeVarint(v: BigInteger): ByteArray {
            val out = ByteArrayOutputStream()
            var rem = v
            val mask = BigInteger.valueOf(0x7FL)
            val threshold = BigInteger.valueOf(0x80L)
            while (rem >= threshold) {
                out.write(rem.and(mask).toInt() or 0x80)
                rem = rem.shiftRight(7)
            }
            out.write(rem.toInt())
            return out.toByteArray()
        }
        fun bytesField(fieldNo: Int, bytes: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(encodeVarint(BigInteger.valueOf((fieldNo.toLong() shl 3) or 2L)))
            out.write(encodeVarint(BigInteger.valueOf(bytes.size.toLong())))
            out.write(bytes)
            return out.toByteArray()
        }
        fun varintField(fieldNo: Int, value: BigInteger): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(encodeVarint(BigInteger.valueOf(fieldNo.toLong() shl 3)))
            out.write(encodeVarint(value))
            return out.toByteArray()
        }
        val out = ByteArrayOutputStream()
        for ((id, title) in groups) {
            val rec = ByteArrayOutputStream().apply {
                write(bytesField(1, id.toByteArray(Charsets.US_ASCII)))
                write(varintField(2, BigInteger(id)))
                write(varintField(3, BigInteger.TWO))
                write(bytesField(5, title.toByteArray(Charsets.UTF_8)))
            }.toByteArray()
            out.write(bytesField(50, rec))
        }
        return out.toByteArray()
    }

    @Test
    fun loginCaptureScriptIncludesFocusGuardAndQrPollAccelerationOnlyWhenCaptureEnabled() {
        val loginJs = DouyinJsScripts.buildLoginCaptureDocumentStartJs()
        val normalJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()

        assertTrue(loginJs.contains("Document.prototype.hasFocus"))
        assertTrue(loginJs.contains("__flameKeepAliveActive"))
        assertTrue(loginJs.contains("visibilitychange"))
        assertTrue(loginJs.contains("__flameLastQrPollAt"))
        assertTrue(loginJs.contains("nextDelay = 850"))

        assertFalse(normalJs.contains("__flameKeepAliveActive"))
        assertFalse(normalJs.contains("__flameLastQrPollAt"))
    }

    @Test
    fun textScriptsContainZeroWidthStripRegexAndExecCommand() {
        val bundle = SelectorBundle.defaults()
        val insertScript = DouyinJsScripts.buildInsertTextExecCommandJs(
            bundle = bundle,
            text = "第一行 \"引号\" \\斜杠\n第二行",
        )
        val checkEmptyScript = DouyinJsScripts.buildCheckEditorEmptyJs(bundle)
        val confirmScript = DouyinJsScripts.buildSampleTextConfirmJs(bundle, "第一行\"引号\"\\斜杠第二行")

        assertTrue(DouyinJsScripts.ZERO_WIDTH_REGEX_PATTERN.contains("\\u200B"))
        assertTrue(insertScript.contains("document.execCommand('insertText'"))
        assertTrue(insertScript.contains("""[\s\u200B\u200C\u200D\uFEFF]+"""))
        assertTrue(insertScript.contains("""\"引号\""""))
        assertTrue(insertScript.contains("""\\斜杠"""))
        assertTrue(checkEmptyScript.contains("""[\s\u200B\u200C\u200D\uFEFF]+"""))
        assertTrue(confirmScript.contains("""[\s\u200B\u200C\u200D\uFEFF]+"""))
        assertTrue(confirmScript.contains("isFromMe"))
    }

    @Test
    fun scanReconciliationCodecRoundTripsAndPreservesPreselectedAndAmbiguousFields() {
        val rawCandidates = listOf(
            ScannedChatCandidate(
                displayName = "无火花普通好友",
                conversationType = "friend",
                sparkDays = null,
                sparkKind = null,
                sparkLabel = "无火花",
                matchStatus = MatchStatus.BOUND,
                platformUserId = "uid_plain",
                platformHandle = "handle_plain",
                platformConversationId = null,
                matchDetail = "通过平台昵称唯一匹配",
                alreadyImported = false,
                existingTargetId = null,
                preselected = false,
            ),
            ScannedChatCandidate(
                displayName = "同名冲突火花好友",
                conversationType = "friend",
                sparkDays = 300,
                sparkKind = "normal",
                sparkLabel = null,
                matchStatus = MatchStatus.AMBIGUOUS,
                platformUserId = null,
                platformHandle = null,
                platformConversationId = null,
                matchDetail = "同名对应多个平台用户，已阻止自动绑定",
                alreadyImported = false,
                existingTargetId = null,
                preselected = false,
            ),
            ScannedChatCandidate(
                displayName = "唯一火花群聊",
                conversationType = "group",
                sparkDays = 120,
                sparkKind = "normal",
                sparkLabel = null,
                matchStatus = MatchStatus.BOUND,
                platformUserId = null,
                platformHandle = null,
                platformConversationId = "7310000000000000001",
                matchDetail = "通过抖音会话 protobuf 唯一匹配群聊",
                alreadyImported = false,
                existingTargetId = null,
                preselected = true,
            ),
            ScannedChatCandidate(
                displayName = "已导入高火花",
                conversationType = "friend",
                sparkDays = 500,
                sparkKind = "couple",
                sparkLabel = null,
                matchStatus = MatchStatus.BOUND,
                platformUserId = "uid_imported",
                platformHandle = null,
                platformConversationId = null,
                matchDetail = "通过备注名唯一匹配",
                alreadyImported = true,
                existingTargetId = "target-1",
                preselected = false,
            ),
        )

        val sorted = ScanReconciliationBuilder.sortAndComputePreselection(rawCandidates)
        assertEquals(
            listOf("同名冲突火花好友", "唯一火花群聊", "已导入高火花", "无火花普通好友"),
            sorted.map { it.displayName },
        )
        assertFalse(sorted[0].preselected)
        assertTrue(sorted[1].preselected)
        assertFalse(sorted[2].preselected)
        assertFalse(sorted[3].preselected)

        val snapshot = ScanReconciliationSnapshot(
            scanRunId = "scan-001",
            scannedAtEpochMs = 1_763_760_000_000L,
            discoveredCount = sorted.size,
            sparkCount = 3,
            candidates = sorted,
        )

        val encoded = ScanReconciliationCodec.encode(snapshot)
        val decoded = ScanReconciliationCodec.decode(encoded)

        assertEquals(snapshot, decoded)
        assertEquals(MatchStatus.AMBIGUOUS, decoded.candidates[0].matchStatus)
        assertFalse(decoded.candidates[0].preselected)
        assertTrue(decoded.candidates[1].preselected)
        assertEquals("7310000000000000001", decoded.candidates[1].platformConversationId)
        assertEquals("target-1", decoded.candidates[2].existingTargetId)
        assertNull(ScanReconciliationCodec.decodeOrNull("{}"))
    }

    @Test
    fun executionMutexRejectsContentionWithinTimeout() = runTest {
        val token = ExecutionMutex.tryAcquireSession("login_test")
        assertTrue(token != null)
        try {
            val blockedResult = ExecutionMutex.tryWithLock("scheduled_test", timeoutMs = 50L) {
                "should_not_run"
            }
            assertNull(blockedResult)
        } finally {
            ExecutionMutex.releaseSession(token)
        }
        val ran = ExecutionMutex.tryWithLock("scheduled_test", timeoutMs = 100L) {
            "ok"
        }
        assertEquals("ok", ran)
    }

    @Test
    fun networkDeferThenRetrySendDoesNotCollideAttemptNoUniqueConstraint() = runTest {
        val sendJobDao = InMemoryStrictSendJobDao()
        val target = ContractTargetEntity(
            id = "target-net-1",
            accountId = DEFAULT_ACCOUNT_ID,
            nicknameSnapshot = "测试对象",
            templateId = "tpl-1",
        )

        // 1) 前置断网：记录第 1 条 attempt (attemptNo = 1)，但不增加 job.attemptCount (保持 0)
        val netAttempt = ExecutionServiceStoreOps.recordNetworkDeferAttempt(
            accountId = DEFAULT_ACCOUNT_ID,
            target = target,
            todayStr = "2026-11-22",
            sendJobDao = sendJobDao,
            nowMs = 10_000L,
        )
        assertEquals(1, netAttempt.attemptNo)
        val afterNetJob = sendJobDao.getJobBySlot(
            DEFAULT_ACCOUNT_ID,
            target.id,
            "2026-11-22",
            SendGuard.DAILY_SLOT_ID,
        )!!
        assertEquals(0, afterNetJob.attemptCount)
        assertEquals(JobStatus.FAILED_RETRYABLE, afterNetJob.status)
        assertEquals(FailureClass.NETWORK, afterNetJob.failureClass)

        // 2) 10 分钟后网络恢复：分配真实发送尝试时 attemptNo 必须自增为 2（不触发唯一约束冲突），
        // 且用于 RETRY_MAX_COUNT 的 job.attemptCount 为 1
        val firstSend = ExecutionServiceStoreOps.allocateJobAndAttemptForSend(
            accountId = DEFAULT_ACCOUNT_ID,
            target = target,
            templateId = "tpl-1",
            businessDate = "2026-11-22",
            slotId = SendGuard.DAILY_SLOT_ID,
            sendJobDao = sendJobDao,
            nowMs = 20_000L,
        )
        assertNotNull(firstSend)
        assertEquals(2, firstSend!!.attempt.attemptNo)
        assertEquals(2, firstSend.nextAttemptRowNo)
        assertEquals(1, firstSend.nextRetryAttemptCount)
        assertEquals(1, firstSend.job.attemptCount)

        // 3) 若首次发送仍遇到可重试错误，再次重试时 attemptNo 为 3，job.attemptCount 为 2
        sendJobDao.updateJob(firstSend.job.copy(status = JobStatus.FAILED_RETRYABLE))
        val secondSend = ExecutionServiceStoreOps.allocateJobAndAttemptForSend(
            accountId = DEFAULT_ACCOUNT_ID,
            target = target,
            templateId = "tpl-1",
            businessDate = "2026-11-22",
            slotId = SendGuard.DAILY_SLOT_ID,
            sendJobDao = sendJobDao,
            nowMs = 30_000L,
        )
        assertNotNull(secondSend)
        assertEquals(3, secondSend!!.attempt.attemptNo)
        assertEquals(2, secondSend.nextRetryAttemptCount)
        assertEquals(
            JobStatus.FAILED_RETRYABLE,
            SendGuard.classifyRetryableFailure(secondSend.nextRetryAttemptCount),
        )
    }

    @Test
    fun leftoverRunningAccountAndSendingJobRecoverCleanlyOnStartupAndBatchCancel() = runTest {
        val accountDao = InMemoryAccountDao()
        val sendJobDao = InMemoryStrictSendJobDao()

        // 场景 A：批处理异常/硬超时取消时 finally 必须收口 RUNNING -> HEALTHY
        accountDao.upsert(
            AccountEntity(
                id = DEFAULT_ACCOUNT_ID,
                status = AccountStatus.RUNNING,
                updatedAt = 1_000L,
            ),
        )
        val finalized = ExecutionServiceStoreOps.finalizeBatchAccountIfRunning(
            accountId = DEFAULT_ACCOUNT_ID,
            accountDao = accountDao,
            outcomes = emptyList(),
            nowMs = 2_000L,
        )
        assertNotNull(finalized)
        assertEquals(AccountStatus.HEALTHY, finalized!!.status)
        assertEquals(AccountStatus.HEALTHY, accountDao.getAccount(DEFAULT_ACCOUNT_ID)?.status)

        // 场景 B：进程在 RUNNING + SENDING 状态被系统强杀，重启恢复必须双收敛
        accountDao.upsert(
            AccountEntity(
                id = DEFAULT_ACCOUNT_ID,
                status = AccountStatus.RUNNING,
                updatedAt = 3_000L,
            ),
        )
        val sendingJob = SendJobEntity(
            id = "job-crash-sending",
            accountId = DEFAULT_ACCOUNT_ID,
            targetId = "target-1",
            businessDate = "2026-11-22",
            messageSlotId = SendGuard.DAILY_SLOT_ID,
            status = JobStatus.SENDING,
            attemptCount = 1,
        )
        sendJobDao.insertIgnore(sendingJob)
        sendJobDao.insertAttempt(
            SendAttemptEntity(
                id = "att-crash-1",
                jobId = sendingJob.id,
                attemptNo = 1,
                stage = "sending",
                status = AttemptStatus.RUNNING,
            ),
        )

        // 若互斥锁仍被占用，不抢先改写 RUNNING
        ExecutionServiceStoreOps.recoverInterruptedAccountAndJobs(
            accountId = DEFAULT_ACCOUNT_ID,
            accountDao = accountDao,
            sendJobDao = sendJobDao,
            nowMs = 4_000L,
            isMutexLocked = true,
        )
        assertEquals(AccountStatus.RUNNING, accountDao.getAccount(DEFAULT_ACCOUNT_ID)?.status)
        assertEquals(JobStatus.UNKNOWN_REQUIRES_REVIEW, sendJobDao.getJobById(sendingJob.id)?.status)
        assertEquals(AttemptStatus.FAILED, sendJobDao.listAttemptsForJob(sendingJob.id).first().status)

        // 互斥锁空闲时恢复 RUNNING -> HEALTHY
        ExecutionServiceStoreOps.recoverInterruptedAccountAndJobs(
            accountId = DEFAULT_ACCOUNT_ID,
            accountDao = accountDao,
            sendJobDao = sendJobDao,
            nowMs = 5_000L,
            isMutexLocked = false,
        )
        assertEquals(AccountStatus.HEALTHY, accountDao.getAccount(DEFAULT_ACCOUNT_ID)?.status)
    }

    @Test
    fun authProbeScriptSeparatesAboutBlankFromChromeErrorPage() {
        val script = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(SelectorBundle.defaults())

        assertTrue(script.contains("var isBlankPage = !href || href === 'about:blank';"))
        assertTrue(script.contains("var isErrorPage = href.indexOf('chrome-error://') === 0;"))
        assertTrue(script.contains("isBlankPage: isBlankPage,"))
    }

    @Test
    fun authPollWaitsThroughInitialAboutBlankAndFailsOnChromeErrorPage() {
        val initialBlankProbe = mapOf<String, Any?>(
            "isDouyinHost" to false,
            "isBlankPage" to true,
            "isErrorPage" to false,
            "loggedIn" to false,
            "verificationRequired" to false,
            "hasLocalStorageUserInfo" to false,
            "hasQrOrLoginSignal" to false,
        )
        assertEquals(
            DouyinWebExecutor.AuthPollDecision.CONTINUE,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = initialBlankProbe,
                mainErr = null,
                pageFinished = false,
                elapsedMs = 50L,
                consecutiveVerificationSignals = 0,
                consecutiveLoginSignals = 0,
            ),
        )

        val chromeErrorProbe = mapOf<String, Any?>(
            "isDouyinHost" to false,
            "isBlankPage" to false,
            "isErrorPage" to true,
            "loggedIn" to false,
            "verificationRequired" to false,
            "hasLocalStorageUserInfo" to false,
            "hasQrOrLoginSignal" to false,
        )
        assertEquals(
            DouyinWebExecutor.AuthPollDecision.NETWORK_ERROR,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = chromeErrorProbe,
                mainErr = null,
                pageFinished = false,
                elapsedMs = 500L,
                consecutiveVerificationSignals = 0,
                consecutiveLoginSignals = 0,
            ),
        )

        assertEquals(
            DouyinWebExecutor.AuthPollDecision.NETWORK_ERROR,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = initialBlankProbe,
                mainErr = -2 to "ERR_INTERNET_DISCONNECTED",
                pageFinished = false,
                elapsedMs = 1_600L,
                consecutiveVerificationSignals = 0,
                consecutiveLoginSignals = 0,
            ),
        )
    }

    @Test
    fun authPollDoesNotFalseFailUnauthenticatedOnSingleTransientLoginFlash() {
        val loginFlashProbe = mapOf<String, Any?>(
            "isDouyinHost" to true,
            "isBlankPage" to false,
            "isErrorPage" to false,
            "loggedIn" to false,
            "verificationRequired" to false,
            "hasLocalStorageUserInfo" to false,
            "hasQrOrLoginSignal" to true,
        )

        assertEquals(
            DouyinWebExecutor.AuthPollDecision.CONTINUE,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = loginFlashProbe,
                mainErr = null,
                pageFinished = false,
                elapsedMs = 500L,
                consecutiveVerificationSignals = 0,
                consecutiveLoginSignals = 1,
            ),
        )
        assertEquals(
            DouyinWebExecutor.AuthPollDecision.CONTINUE,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = loginFlashProbe,
                mainErr = null,
                pageFinished = true,
                elapsedMs = 1_500L,
                consecutiveVerificationSignals = 0,
                consecutiveLoginSignals = 1,
            ),
        )
        assertEquals(
            DouyinWebExecutor.AuthPollDecision.UNAUTHENTICATED,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = loginFlashProbe,
                mainErr = null,
                pageFinished = true,
                elapsedMs = 3_000L,
                consecutiveVerificationSignals = 0,
                consecutiveLoginSignals = 3,
            ),
        )
    }

    @Test
    fun stickerClickScriptResolvesInnerImageTargetAndDispatchesSingleClick() {
        val bundle = SelectorBundle.defaults()
        val script = DouyinJsScripts.buildClickStickerJs(
            bundle = bundle,
            stickerName = "比心",
            clickWallMs = 1234L,
        )

        assertTrue(script.contains("__flameResolveClickTarget"))
        assertTrue(script.contains("__flameIsVisible(item)"))
        assertTrue(script.contains("targetTag"))
        assertTrue(script.contains("__flameResolveClickTarget(item, true)"))
        assertTrue(script.contains("el.dispatchEvent(new MouseEvent('click', upOpts))"))
        assertTrue(script.contains("if (!clickSent)"))
        assertTrue(
            Regex("""if\s*\(!clickSent\)\s*\{\s*try\s*\{\s*if\s*\(typeof el\.click === 'function'\)\s*el\.click\(\);""")
                .containsMatchIn(script),
        )
        assertFalse(script.contains("__flameDispatchClick(item)"))
    }

    @Test
    fun outgoingMediaMultisetScriptPrefersAttributeSrcAndSkipsEmptyPendingImages() {
        val bundle = SelectorBundle.defaults()
        val script = DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle)

        assertTrue(script.contains("getAttribute('src')"))
        assertTrue(script.contains("pendingImgCount"))
        assertTrue(script.contains("totalBoxes"))
        assertTrue(script.contains("if (!ownContent && String(box.className || '').indexOf('isFromMe') !== -1)"))
    }

    @Test
    fun messageListSettleLogicWaitsForPendingImagesAndStablePolls() {
        val empty = DouyinWebExecutor.MediaSettleSample(
            totalBoxes = 0,
            pendingImgCount = 0,
            signatures = emptyList(),
        )
        val pending = DouyinWebExecutor.MediaSettleSample(
            totalBoxes = 3,
            pendingImgCount = 1,
            signatures = listOf("sig1"),
        )
        val settledV1 = DouyinWebExecutor.MediaSettleSample(
            totalBoxes = 3,
            pendingImgCount = 0,
            signatures = listOf("sig1"),
        )
        val settledV2 = DouyinWebExecutor.MediaSettleSample(
            totalBoxes = 4,
            pendingImgCount = 0,
            signatures = listOf("sig1", "sig2"),
        )

        // 首轮无 previous
        assertFalse(
            DouyinWebExecutor.isMessageListSettled(
                previous = null,
                current = settledV1,
                stablePolls = 1,
                elapsedMs = 900L,
                minWaitMs = 700L,
            ),
        )
        // 尚有未就绪图片 (pendingImgCount > 0)
        assertFalse(
            DouyinWebExecutor.isMessageListSettled(
                previous = pending,
                current = pending,
                stablePolls = 3,
                elapsedMs = 1_200L,
                minWaitMs = 700L,
            ),
        )
        // 签名/气泡总数发生变化
        assertFalse(
            DouyinWebExecutor.isMessageListSettled(
                previous = settledV1,
                current = settledV2,
                stablePolls = 1,
                elapsedMs = 1_200L,
                minWaitMs = 700L,
            ),
        )
        // 连续稳定次数不足 2
        assertFalse(
            DouyinWebExecutor.isMessageListSettled(
                previous = settledV1,
                current = settledV1,
                stablePolls = 1,
                elapsedMs = 1_200L,
                minWaitMs = 700L,
            ),
        )
        // 空列表未满 emptyMinWaitMs 时继续等待懒加载
        assertFalse(
            DouyinWebExecutor.isMessageListSettled(
                previous = empty,
                current = empty,
                stablePolls = 3,
                elapsedMs = 1_000L,
                minWaitMs = 700L,
            ),
        )
        // 空列表达到 emptyMinWaitMs 后放行
        assertTrue(
            DouyinWebExecutor.isMessageListSettled(
                previous = empty,
                current = empty,
                stablePolls = 3,
                elapsedMs = 1_500L,
                minWaitMs = 700L,
            ),
        )
        // 有消息列表连续稳定 2 轮且达到 minWaitMs 后放行
        assertTrue(
            DouyinWebExecutor.isMessageListSettled(
                previous = settledV2,
                current = settledV2,
                stablePolls = 2,
                elapsedMs = 700L,
                minWaitMs = 700L,
            ),
        )
    }

    @Test
    fun imageUploadProbeAndDataTransferScriptsCoverTriggerInputsAndValueTracker() {
        val bundle = SelectorBundle.defaults()
        val probeJs = DouyinJsScripts.buildProbeImageUploadDomJs(bundle)
        assertTrue(probeJs.contains(".semi-upload-add"))
        assertTrue(probeJs.contains("input[type=\\\"file\\\"]"))
        assertTrue(probeJs.contains("centerX"))
        assertTrue(probeJs.contains("centerY"))
        assertTrue(probeJs.contains("fileInputCount"))
        assertTrue(probeJs.contains("hasUploadEntry"))

        val injectJs = DouyinJsScripts.buildInjectImageDataTransferJs(
            bundle = bundle,
            imageBase64 = "AQID",
            fileName = "sample.png",
            mimeType = "image/png",
        )
        assertTrue(injectJs.contains("DataTransfer"))
        assertTrue(injectJs.contains("new File("))
        assertTrue(injectJs.contains("input.files"))
        assertTrue(injectJs.contains("_valueTracker"))
        assertTrue(injectJs.contains("setValue"))
        assertTrue(injectJs.contains("new Event('input'"))
        assertTrue(injectJs.contains("new Event('change'"))
        assertTrue(injectJs.contains("AQID"))
        assertTrue(injectJs.contains("sample.png"))
        assertTrue(injectJs.contains("image/png"))
    }

    @Test
    fun imageConfirmModalScriptsMaskHiddenModalsAndFallbackToSendCountRegex() {
        val bundle = SelectorBundle.defaults()
        val inspectJs = DouyinJsScripts.buildInspectImageConfirmModalJs(bundle)
        val clickJs = DouyinJsScripts.buildClickImageModalSendJs(bundle)
        val dismissJs = DouyinJsScripts.buildDismissImageModalJs()

        for (script in listOf(inspectJs, clickJs)) {
            assertTrue(script.contains(".semi-modal, [role=\"dialog\"]"))
            assertTrue(script.contains("__flameIsModalTrulyVisible"))
            assertTrue(script.contains("aria-hidden"))
            assertTrue(script.contains("st.display === 'none'"))
            assertTrue(script.contains("st.visibility === 'hidden'"))
            assertTrue(script.contains("st.opacity === '0'"))
            assertTrue(script.contains("__flameFindTopVisibleModal"))
            assertTrue(script.contains("cand.z > best.z"))
            assertTrue(script.contains("topModal.contains(c)"))
            assertTrue(script.contains("topModal.querySelectorAll('button, [role=\"button\"]')"))
            assertTrue(script.contains("""/^发送(?:\s*[（(]\d+[)）])?$/"""))
        }

        assertTrue(inspectJs.contains("hasImgPreview"))
        assertTrue(inspectJs.contains("sendButtonFound"))
        assertTrue(inspectJs.contains("sendButtonEnabled"))
        assertTrue(clickJs.contains("__flameDispatchClick(sendHit.el)"))
        assertTrue(clickJs.contains("send_button_disabled"))

        assertTrue(dismissJs.contains("__flameFindTopVisibleModal"))
        assertTrue(dismissJs.contains("'取消'"))
        assertTrue(dismissJs.contains("Escape"))
        assertFalse(dismissJs.contains("IMAGE_DIALOG_SEND"))
        assertFalse(dismissJs.contains("""/^发送"""))

        val sendBtnRegex = Regex("""^发送(?:\s*[（(]\d+[)）])?$""")
        assertTrue(sendBtnRegex.matches("发送"))
        assertTrue(sendBtnRegex.matches("发送（1）"))
        assertTrue(sendBtnRegex.matches("发送(1)"))
        assertTrue(sendBtnRegex.matches("发送 (12)"))
        assertFalse(sendBtnRegex.matches("取消"))
        assertFalse(sendBtnRegex.matches("发送给好友"))
        assertFalse(sendBtnRegex.matches("重新发送"))
    }

    @Test
    fun outgoingMediaMultisetScriptSeparatesRemoteAndLocalPreviewAndTracksModalAndSendingState() {
        val bundle = SelectorBundle.defaults()
        val script = DouyinJsScripts.buildSampleOutgoingMediaMultisetJs(bundle, netSinceEpochMs = 987_654L)

        assertTrue(script.contains("remoteSignatures"))
        assertTrue(script.contains("localPreviewSignatures"))
        assertTrue(script.contains("settledLocalSignatures"))
        assertTrue(script.contains("tempPreviewSignatures"))
        assertTrue(script.contains("imSendSucceeded"))
        assertTrue(script.contains("uploadOrSendInFlight"))
        assertTrue(script.contains("uploadOrSendFailed"))
        assertTrue(script.contains("/message/send"))
        assertTrue(script.contains("isTempUploadImg"))
        assertTrue(script.contains("987654"))
        assertTrue(script.contains("modalVisible"))
        assertTrue(script.contains("hasSendingIndicator"))
        assertTrue(script.contains("sanitizedImgSummary"))
        assertTrue(script.contains("blob:"))
        assertTrue(script.contains("data:"))
        assertTrue(script.contains("__flameFindTopVisibleModal"))
    }

    @Test
    fun identityCaptureAndNetEventsScriptsStaySanitizedWithoutQueryOrBody() {
        val docStartJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()
        val netReadJs = DouyinJsScripts.buildReadRecentUploadNetEventsJs(123_456L)

        assertTrue(docStartJs.contains("__flameNetEvents"))
        assertTrue(docStartJs.contains("sanitizeNetTarget"))
        assertTrue(docStartJs.contains("u.pathname"))
        assertFalse(docStartJs.contains("u.search"))
        assertTrue(netReadJs.contains("window.__flameNetEvents"))
        assertTrue(netReadJs.contains("123456"))
    }

    @Test
    fun loginCaptureAndHelperScriptsExposeQrHooksDomFallbackAndModalActionsSafely() {
        val bundle = SelectorBundle.defaults()
        val loginDocStartJs = DouyinJsScripts.buildLoginCaptureDocumentStartJs("FlameBridge")
        val authProbeJs = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(bundle)
        val refreshQrJs = DouyinJsScripts.buildRefreshLoginQrCodeJs()
        val switchSmsJs = DouyinJsScripts.buildSwitchToSmsLoginTabJs()

        assertTrue(loginDocStartJs.contains("/passport/web/get_qrcode"))
        assertTrue(loginDocStartJs.contains("/passport/web/check_qrconnect"))
        assertTrue(loginDocStartJs.contains("onQrCodePayload"))
        assertTrue(loginDocStartJs.contains("onQrStatusPayload"))
        assertTrue(loginDocStartJs.contains("onIdentityRecords"))
        assertTrue(loginDocStartJs.contains("Document.prototype, 'hidden'"))
        assertTrue(loginDocStartJs.contains("Document.prototype, 'visibilityState'"))
        assertFalse(loginDocStartJs.contains("u.search"))

        val offscreenDocStartJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()
        assertFalse(offscreenDocStartJs.contains("Document.prototype, 'hidden'"))
        assertFalse(offscreenDocStartJs.contains("Document.prototype, 'visibilityState'"))

        assertTrue(authProbeJs.contains("qrImageDataUrl"))
        assertTrue(authProbeJs.contains("data:image/png;base64,"))
        assertTrue(authProbeJs.contains("qrDomExpired"))
        assertTrue(authProbeJs.contains("二维码已失效"))

        assertTrue(refreshQrJs.contains("clicked"))
        assertTrue(refreshQrJs.contains("刷新"))
        assertTrue(switchSmsJs.contains("验证码登录"))
        assertTrue(switchSmsJs.contains("clicked"))
    }

    @Test
    fun authProbeScriptDetectsCaptchaIframesDomContainersChatRouteAndFlameIconVariants() {
        val bundle = SelectorBundle.defaults()
        val authJs = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(bundle)
        assertTrue(authJs.contains("iframe[src*=\"verify\"]"))
        assertTrue(authJs.contains("iframe[src*=\"captcha\"]"))
        assertTrue(authJs.contains("iframe[src*=\"bdturing\"]"))
        assertTrue(authJs.contains("iframe[src*=\"rmc.bytedance\"]"))
        assertTrue(authJs.contains("[id*=\"captcha\"]"))
        assertTrue(authJs.contains("[class*=\"captcha_verify\"]"))
        assertTrue(authJs.contains("[class*=\"secsdk-captcha\"]"))
        assertTrue(authJs.contains("[class*=\"bdturing\"]"))
        assertTrue(authJs.contains("拖动滑块"))
        assertTrue(authJs.contains("请先完成验证"))
        assertTrue(authJs.contains("滑动拼图"))
        assertTrue(authJs.contains("按顺序点击"))
        assertTrue(authJs.contains("verificationSignal:"))
        assertTrue(authJs.contains("isChatRoute:"))
        assertTrue(authJs.contains("pageTitleLen:"))

        val scanJs = DouyinJsScripts.buildScrollAndCollectChatsJs(bundle)
        assertTrue(scanJs.contains("streakIconVariant"))
        assertTrue(scanJs.contains("streakLitToday"))
        assertTrue(scanJs.contains("hasStreakIcon"))
        assertTrue(scanJs.contains("flame_icon/"))
        assertTrue(scanJs.contains("'/couple/'"))
        assertTrue(scanJs.contains("'/family/'"))
        assertTrue(scanJs.contains("'/soulmate/'"))
        assertTrue(scanJs.contains("'/mate/'"))
        assertTrue(scanJs.contains("'/bosom/'"))
        assertTrue(scanJs.contains("'/normal/'"))
        assertTrue(scanJs.contains("'gray_'"))
        assertTrue(scanJs.contains("'重燃'"))
        assertTrue(scanJs.contains("'消失'"))
        assertTrue(scanJs.contains("'点亮中'"))
        // 严禁读取消息预览文本兜底制造官方火花
        assertFalse(scanJs.contains("hasSparkInPreview"))
        assertFalse(scanJs.contains("previewText"))
        assertFalse(scanJs.contains("indexOf('火花')"))
        assertFalse(scanJs.contains("indexOf(\"火花\")"))
    }

    @Test
    fun officialSparkParsingNeverUsesMessagePreviewAndRecognizesAllRealContainerSignals() {
        // (a) 无 StreakstreakContainer，即使消息预览含「已读 · [续火花]」/「记得续火花」或旧式 hasSparkInPreview=true，绝不识别为官方火花
        val previewOnlyCases = listOf(
            mapOf<String, Any?>(
                "title" to "仅预览续火花表情好友",
                "streakDays" to null,
                "streakKind" to null,
                "streakLabel" to null,
                "streakIconVariant" to null,
                "streakLitToday" to null,
                "hasStreakIcon" to false,
                "hasSparkInPreview" to true,
                "preview" to "已读 · [续火花]",
            ),
            mapOf<String, Any?>(
                "title" to "仅预览文字续火花好友",
                "hasSparkInPreview" to true,
                "preview" to "记得续火花",
            ),
            mapOf<String, Any?>(
                "title" to "空容器零天异常行",
                "streakDays" to 0,
                "streakKind" to null,
                "streakLabel" to "0",
                "hasStreakIcon" to false,
            ),
            mapOf<String, Any?>(
                "title" to "明确无火花行",
                "streakDays" to null,
                "streakKind" to null,
                "streakLabel" to "无火花",
                "hasStreakIcon" to false,
            ),
        )
        for (rawRow in previewOnlyCases) {
            val parsed = DouyinWebExecutor.parseScannedRowSpark(rawRow)
            assertNull("preview-only row must have null sparkDays: $rawRow", parsed.sparkDays)
            assertNull("preview-only row must have null sparkKind: $rawRow", parsed.sparkKind)
            assertNull("preview-only row must have null sparkLabel: $rawRow", parsed.sparkLabel)
            assertNull("preview-only row must have null sparkLitToday: $rawRow", parsed.sparkLitToday)
            assertFalse(
                "preview-only row must not have official spark: $rawRow",
                ScanReconciliationBuilder.hasOfficialSpark(parsed.sparkDays, parsed.sparkKind, parsed.sparkLabel),
            )
            val candidate = ScannedChatCandidate(
                displayName = rawRow["title"] as String,
                conversationType = "friend",
                sparkDays = parsed.sparkDays,
                sparkKind = parsed.sparkKind,
                sparkLabel = parsed.sparkLabel,
                matchStatus = MatchStatus.BOUND,
                platformUserId = "uid_${rawRow["title"]}",
                platformHandle = null,
                platformConversationId = null,
                matchDetail = null,
                alreadyImported = false,
                existingTargetId = null,
                preselected = false,
                sparkLitToday = parsed.sparkLitToday,
            )
            val sorted = ScanReconciliationBuilder.sortAndComputePreselection(listOf(candidate))
            assertFalse("preview-only candidate must never be preselected", sorted.single().preselected)
        }

        // (b) 真实 StreakstreakContainer 内的确定信号全部正常识别
        val numericLit = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakDays" to 42,
                "streakKind" to "couple",
                "streakIconVariant" to "couple/couple_normal.png",
                "hasStreakIcon" to true,
            ),
        )
        assertEquals(42, numericLit.sparkDays)
        assertEquals("couple", numericLit.sparkKind)
        assertNull(numericLit.sparkLabel)
        assertEquals(true, numericLit.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(numericLit.sparkDays, numericLit.sparkKind, numericLit.sparkLabel))

        val numericGray = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakDays" to 18,
                "streakKind" to "soulmate",
                "streakIconVariant" to "soulmate/gray_soulmate.png",
                "hasStreakIcon" to true,
            ),
        )
        assertEquals(18, numericGray.sparkDays)
        assertEquals("soulmate", numericGray.sparkKind)
        assertEquals(false, numericGray.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(numericGray.sparkDays, numericGray.sparkKind, numericGray.sparkLabel))

        val rekindlingGray = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakLabel" to "重燃中 1/3",
                "streakKind" to "normal",
                "streakIconVariant" to "normal/gray_normal.png",
                "hasStreakIcon" to true,
            ),
        )
        assertNull(rekindlingGray.sparkDays)
        assertEquals("normal", rekindlingGray.sparkKind)
        assertEquals("重燃中 1/3", rekindlingGray.sparkLabel)
        assertEquals(false, rekindlingGray.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(rekindlingGray.sparkDays, rekindlingGray.sparkKind, rekindlingGray.sparkLabel))

        val lightingProgress = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakLabel" to "点亮中 1/3",
                "streakKind" to "mate",
                "streakIconVariant" to "mate/mate_normal.png",
                "hasStreakIcon" to true,
            ),
        )
        assertNull(lightingProgress.sparkDays)
        assertEquals("mate", lightingProgress.sparkKind)
        assertEquals("点亮中 1/3", lightingProgress.sparkLabel)
        assertNull(lightingProgress.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(lightingProgress.sparkDays, lightingProgress.sparkKind, lightingProgress.sparkLabel))

        val expiringCountdown = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakLabel" to "2天后消失",
                "streakKind" to "family",
                "streakIconVariant" to "family/family_normal.png",
                "hasStreakIcon" to true,
            ),
        )
        assertNull(expiringCountdown.sparkDays)
        assertEquals("family", expiringCountdown.sparkKind)
        assertEquals("2天后消失", expiringCountdown.sparkLabel)
        assertNull(expiringCountdown.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(expiringCountdown.sparkDays, expiringCountdown.sparkKind, expiringCountdown.sparkLabel))

        // 仅图标（已知 6 类之一，无天数无文案）
        val knownIconOnly = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakIconVariant" to "bosom/gray_bosom.png",
                "hasStreakIcon" to true,
            ),
        )
        assertNull(knownIconOnly.sparkDays)
        assertEquals("bosom", knownIconOnly.sparkKind)
        assertNull(knownIconOnly.sparkLabel)
        assertEquals(false, knownIconOnly.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(knownIconOnly.sparkDays, knownIconOnly.sparkKind, knownIconOnly.sparkLabel))

        // 仅图标（未知种类路径，无天数无文案）-> 仍识别为官方火花，且不伪造「火花」文案
        val unknownIconOnly = DouyinWebExecutor.parseScannedRowSpark(
            mapOf(
                "streakIconVariant" to "special/custom_flame.png",
                "hasStreakIcon" to true,
            ),
        )
        assertNull(unknownIconOnly.sparkDays)
        assertEquals(ScanReconciliationBuilder.UNKNOWN_SPARK_KIND, unknownIconOnly.sparkKind)
        assertNull(unknownIconOnly.sparkLabel)
        assertNull(unknownIconOnly.sparkLitToday)
        assertTrue(ScanReconciliationBuilder.hasOfficialSpark(unknownIconOnly.sparkDays, unknownIconOnly.sparkKind, unknownIconOnly.sparkLabel))

        // 重叠滚屏合并：首轮未水合 -> 次轮水合出官方火花时自动补全，且真实类型可覆盖 unknown 占位
        val emptyRow = DouyinWebExecutor.ParsedScannedRowSpark()
        assertEquals(numericLit, DouyinWebExecutor.mergeScannedRowSpark(emptyRow, numericLit))
        val upgraded = DouyinWebExecutor.mergeScannedRowSpark(unknownIconOnly, numericLit)
        assertEquals(42, upgraded.sparkDays)
        assertEquals("couple", upgraded.sparkKind)
        assertEquals(true, upgraded.sparkLitToday)
    }

    @Test
    fun authPollAndTimeoutAvoidFalseDomBrokenWhenOffChatRouteAndProtectNormalChatPage() {
        // 1) 正常聊天页即使消息预览里包含「安全验证」文字，也不应误杀正常聊天页
        val normalChatWithVerifyWord = mapOf<String, Any?>(
            "isDouyinHost" to true,
            "isBlankPage" to false,
            "isErrorPage" to false,
            "isChatRoute" to true,
            "loggedIn" to true,
            "verificationRequired" to true,
            "verificationSignal" to "text_verify",
            "hasLocalStorageUserInfo" to true,
            "hasQrOrLoginSignal" to false,
        )
        assertEquals(
            DouyinWebExecutor.AuthPollDecision.AUTHENTICATED,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = normalChatWithVerifyWord,
                mainErr = null,
                pageFinished = true,
                elapsedMs = 2_000L,
                consecutiveVerificationSignals = 3,
                consecutiveLoginSignals = 0,
            ),
        )

        // 2) 若出现真实可见验证码 iframe 遮罩，即使 conversationList 仍在 DOM 后方也必须识别为 VERIFICATION_REQUIRED
        val chatWithCaptchaIframe = normalChatWithVerifyWord + mapOf(
            "verificationSignal" to "iframe_verify",
        )
        assertEquals(
            DouyinWebExecutor.AuthPollDecision.VERIFICATION_REQUIRED,
            DouyinWebExecutor.evaluateAuthPollDecision(
                probe = chatWithCaptchaIframe,
                mainErr = null,
                pageFinished = true,
                elapsedMs = 2_000L,
                consecutiveVerificationSignals = 1,
                consecutiveLoginSignals = 0,
            ),
        )

        // 3) 超时时若页面已跳离 /chat 路由，不得误判 DOM_BROKEN（skeletonMissingDespiteSession 必须为 false）
        val offChatTimeout = DouyinWebExecutor.classifyAuthTimeout(
            probe = mapOf(
                "isDouyinHost" to true,
                "isBlankPage" to false,
                "isErrorPage" to false,
                "isChatRoute" to false,
                "verificationRequired" to false,
                "hasLocalStorageUserInfo" to true,
                "hasQrOrLoginSignal" to false,
            ),
            mainErr = null,
            httpErr = null,
            webViewVersion = "135.0.0.0",
        )
        assertEquals(AuthProbeOutcome.UNAUTHENTICATED, offChatTimeout.outcome)
        assertFalse(offChatTimeout.skeletonMissingDespiteSession)
        assertTrue(offChatTimeout.detail.orEmpty().contains("跳离聊天页"))

        // 4) 仍在 /chat 路由且有 user_info 但无会话列表骨架，保持 skeletonMissingDespiteSession = true
        val onChatSkeletonBroken = DouyinWebExecutor.classifyAuthTimeout(
            probe = mapOf(
                "isDouyinHost" to true,
                "isBlankPage" to false,
                "isErrorPage" to false,
                "isChatRoute" to true,
                "verificationRequired" to false,
                "hasLocalStorageUserInfo" to true,
                "hasQrOrLoginSignal" to false,
            ),
            mainErr = null,
            httpErr = null,
            webViewVersion = "135.0.0.0",
        )
        assertEquals(AuthProbeOutcome.UNAUTHENTICATED, onChatSkeletonBroken.outcome)
        assertTrue(onChatSkeletonBroken.skeletonMissingDespiteSession)

        // 5) 超时瞬间命中验证码也归类为 VERIFICATION_REQUIRED
        val verifyAtTimeout = DouyinWebExecutor.classifyAuthTimeout(
            probe = mapOf(
                "isDouyinHost" to true,
                "isBlankPage" to false,
                "isErrorPage" to false,
                "isChatRoute" to false,
                "verificationRequired" to true,
                "hasLocalStorageUserInfo" to true,
                "hasQrOrLoginSignal" to false,
            ),
            mainErr = null,
            httpErr = null,
            webViewVersion = "135.0.0.0",
        )
        assertEquals(AuthProbeOutcome.VERIFICATION_REQUIRED, verifyAtTimeout.outcome)
    }

    @Test
    fun scanScrollPolicyComputesOverlapStepAndWaitsForLateProtoPagination() {
        // 1) 动态重叠步长：小视口 454px -> 272px，避免 900px 跳漏虚拟列表行
        assertEquals(272, DouyinWebExecutor.computeScanScrollStepPx(454))
        assertEquals(120, DouyinWebExecutor.computeScanScrollStepPx(200))
        assertEquals(1, DouyinWebExecutor.computeScanScrollStepPx(1))
        assertEquals(520, DouyinWebExecutor.computeScanScrollStepPx(1000))
        assertEquals(450, DouyinWebExecutor.computeScanScrollStepPx(0))

        // 2) 首次触底（第 1 包 20 条）不得立刻结束，应执行触底轻推并等待后续分页
        var state = DouyinWebExecutor.ScanScrollState()
        val r1 = DouyinWebExecutor.decideNextScanScrollStep(
            state = state,
            round = 1,
            newItemsAdded = 11,
            atBottom = false,
            scrollTop = 0,
            scrollHeight = 1340,
            clientHeight = 454,
            elapsedMs = 300L,
        )
        assertTrue(r1.shouldContinue)
        assertEquals(272, r1.stepPx)
        assertFalse(r1.nudgeBottom)
        assertEquals(DouyinWebExecutor.SCAN_STEP_DELAY_MS, r1.delayMs)
        state = r1.nextState

        // 到达第 1 包底部且仍有 proto 在途：必须继续等待，不得递增停滞计数
        val r2 = DouyinWebExecutor.decideNextScanScrollStep(
            state = state,
            round = 2,
            newItemsAdded = 0,
            atBottom = true,
            scrollTop = 886,
            scrollHeight = 1340,
            clientHeight = 454,
            elapsedMs = 1_200L,
            protoInFlight = 1,
            protoQuietMs = 100,
        )
        assertTrue(r2.shouldContinue)
        assertTrue(r2.nudgeBottom)
        assertEquals(0, r2.nextState.bottomStagnantRounds)
        assertEquals(DouyinWebExecutor.SCAN_BOTTOM_SETTLE_DELAY_MS, r2.delayMs)
        state = r2.nextState

        // 第 2 包 2.07MB 到达导致 scrollHeight 从 1340 增长到 2881：记录增长并恢复正常步进
        val r3 = DouyinWebExecutor.decideNextScanScrollStep(
            state = state,
            round = 3,
            newItemsAdded = 4,
            atBottom = false,
            scrollTop = 886,
            scrollHeight = 2881,
            clientHeight = 454,
            elapsedMs = 2_300L,
            protoInFlight = 0,
            protoQuietMs = 1_200,
        )
        assertTrue(r3.shouldContinue)
        assertFalse(r3.nudgeBottom)
        assertEquals(1, r3.nextState.scrollHeightGrowths)
        assertEquals(2881, r3.nextState.maxScrollHeight)
        state = r3.nextState

        // 到达最终底部后连续 3 轮无新增、无高度增长且无在途 proto -> bottom_settled 收敛退出
        val b1 = DouyinWebExecutor.decideNextScanScrollStep(
            state = state,
            round = 10,
            newItemsAdded = 0,
            atBottom = true,
            scrollTop = 2427,
            scrollHeight = 2881,
            clientHeight = 454,
            elapsedMs = 6_000L,
            protoInFlight = 0,
            protoQuietMs = 2_000,
        )
        assertTrue(b1.shouldContinue)
        assertEquals(1, b1.nextState.bottomStagnantRounds)

        val b2 = DouyinWebExecutor.decideNextScanScrollStep(
            state = b1.nextState,
            round = 11,
            newItemsAdded = 0,
            atBottom = true,
            scrollTop = 2427,
            scrollHeight = 2881,
            clientHeight = 454,
            elapsedMs = 7_000L,
            protoInFlight = 0,
            protoQuietMs = 3_000,
        )
        assertTrue(b2.shouldContinue)
        assertEquals(2, b2.nextState.bottomStagnantRounds)

        val b3 = DouyinWebExecutor.decideNextScanScrollStep(
            state = b2.nextState,
            round = 12,
            newItemsAdded = 0,
            atBottom = true,
            scrollTop = 2427,
            scrollHeight = 2881,
            clientHeight = 454,
            elapsedMs = 8_000L,
            protoInFlight = 0,
            protoQuietMs = 4_000,
        )
        assertFalse(b3.shouldContinue)
        assertEquals("bottom_settled", b3.stopReason)

        // 3) 脚本契约校验：在途 proto 标记 + 滚动容器解析 + 同步静置检测
        val bundle = SelectorBundle.defaults()
        val docJs = DouyinJsScripts.buildIdentityCaptureDocumentStartJs()
        assertTrue(docJs.contains("__flameProtoInFlight"))
        assertTrue(docJs.contains("__flameLastProtoAt"))
        val syncJs = DouyinJsScripts.buildReadConversationSyncStateJs(bundle)
        assertTrue(syncJs.contains("__flameResolveConversationScroller"))
        assertTrue(syncJs.contains("protoInFlight"))
        assertTrue(syncJs.contains("protoQuietMs"))
        val collectJs = DouyinJsScripts.buildScrollAndCollectChatsJs(bundle)
        assertTrue(collectJs.contains("protoInFlight"))
        assertTrue(collectJs.contains("protoQuietMs"))
        assertTrue(collectJs.contains("scrollerSource"))
    }

    @Test
    fun lookupNamesUseOnlyUniqueAccountScopedAliasesAndDoNotTrustStaleCache() {
        val store = DouyinWebExecutor.IdentityStore()
        store.ingestIdentityJson("""[{"uid":"u1","nickname":"新名","remark_name":"甲"},{"uid":"u2","nickname":"乙"}]""")
        store.ingestIdentityJson("""[{"uid":"u1","nickname":"旧名"}]""", fromCache = true)
        assertEquals(listOf("甲", "新名", "原名"), store.lookupNames("原名", "u1", null))
        assertEquals(listOf("甲", "新名"), store.lookupNames("乙", "u1", null))
        assertTrue(store.lookupNames("甲", "u9", null).isEmpty())
        assertEquals(listOf("甲", "新名"), store.lookupNames("甲", "u1", null))
        assertEquals(listOf("原名"), DouyinWebExecutor.IdentityStore().lookupNames("原名", "u1", null))
        store.ingestIdentityJson("""[{"uid":"u3","nickname":"甲"}]""")
        assertEquals(listOf("新名", "原名"), store.lookupNames("原名", "u1", null))
        val group = "7310000000000000101"
        store.ingestGroupRecord(group, "新名")
        assertEquals(listOf("原名"), store.lookupNames("原名", "u1", null))
        assertEquals(listOf("旧群名"), store.lookupNames("旧群名", null, group))
        store.ingestGroupRecord(group, "新群名")
        assertEquals(listOf("新群名", "旧群名"), store.lookupNames("旧群名", null, group))
        assertTrue(store.lookupNames("旧名", "u1", group).isEmpty())
    }

    @Test
    fun openConversationListScrollPolicyProbesBottomAndResetsReactSearchState() {
        // 1) 未触底时按可见高度 60%（454 -> 272）推进，避免 900px 跳过中间行或遗漏最底屏
        var state = DouyinWebExecutor.OpenListScrollState()
        val s0 = DouyinWebExecutor.decideNextOpenListScrollStep(
            state = state,
            scrollRound = 0,
            probedAtBottom = false,
            scrollTop = 0,
            clientHeight = 454,
            scrollHeight = 2881,
        )
        assertTrue(s0.shouldContinue)
        assertEquals(272, s0.stepPx)
        state = s0.nextState

        // 2) 当且仅当已经探测过触底屏且高度未再增长时才以 bottom_probed 收敛退出
        val sBottomGrew = DouyinWebExecutor.decideNextOpenListScrollStep(
            state = state,
            scrollRound = 4,
            probedAtBottom = true,
            scrollTop = 2427,
            clientHeight = 454,
            scrollHeight = 3600,
        )
        assertTrue(sBottomGrew.shouldContinue)
        assertEquals(272, sBottomGrew.stepPx)

        val sBottomDone = DouyinWebExecutor.decideNextOpenListScrollStep(
            state = sBottomGrew.nextState,
            scrollRound = 5,
            probedAtBottom = true,
            scrollTop = 3146,
            clientHeight = 454,
            scrollHeight = 3600,
        )
        assertTrue(sBottomDone.shouldContinue)
        assertTrue(sBottomDone.waitForPage)
        val pending = DouyinWebExecutor.decideNextOpenListScrollStep(
            sBottomDone.nextState, 6, true, 3146, 454, 3600, protoInFlight = 1,
        )
        assertTrue(pending.shouldContinue)
        val paged = DouyinWebExecutor.decideNextOpenListScrollStep(
            pending.nextState, 7, false, 3146, 454, 4200,
        )
        assertTrue(paged.shouldContinue)
        assertFalse(paged.waitForPage)
        val settled = DouyinWebExecutor.decideNextOpenListScrollStep(
            sBottomDone.nextState, 6, true, 3146, 454, 3600,
        )
        assertFalse(settled.shouldContinue)
        assertEquals("bottom_probed", settled.stopReason)
        val capped = DouyinWebExecutor.decideNextOpenListScrollStep(
            pending.nextState, 39, true, 3146, 454, 3600, protoInFlight = 1,
        )
        assertEquals("max_scrolls", capped.stopReason)

        // 3) 连续卡死在相同 scrollTop（非底且无高度增长）2 轮 -> scroll_stuck 安全退出
        val stuck1 = DouyinWebExecutor.decideNextOpenListScrollStep(
            state = DouyinWebExecutor.OpenListScrollState(lastScrollTop = 500, maxScrollHeight = 2881),
            scrollRound = 2,
            probedAtBottom = false,
            scrollTop = 500,
            clientHeight = 454,
            scrollHeight = 2881,
        )
        assertTrue(stuck1.shouldContinue)
        val stuck2 = DouyinWebExecutor.decideNextOpenListScrollStep(
            state = stuck1.nextState,
            scrollRound = 3,
            probedAtBottom = false,
            scrollTop = 500,
            clientHeight = 454,
            scrollHeight = 2881,
        )
        assertFalse(stuck2.shouldContinue)
        assertEquals("scroll_stuck", stuck2.stopReason)

        // 4) 搜索框清零、React _valueTracker 重置、未读角标标题归一化与底屏指标返回契约
        val bundle = SelectorBundle.defaults()
        val clearJs = DouyinJsScripts.buildClearSearchInputIfNonEmptyJs(bundle)
        assertTrue(clearJs.contains("_valueTracker"))
        assertTrue(clearJs.contains("semi-input-clearbtn"))
        val fillJs = DouyinJsScripts.buildFillSearchInputJs(bundle, "测试好友")
        assertTrue(fillJs.contains("_valueTracker"))
        assertTrue(fillJs.contains("InputEvent"))
        val searchJs = DouyinJsScripts.buildSearchAndOpenJs(bundle, "测试好友", 0)
        assertTrue(searchJs.contains("__flameNormalizeMatchTitle"))
        assertTrue(searchJs.contains("searchNoResult"))
        val clickListJs = DouyinJsScripts.buildClickListItemByTitleJs(bundle, "测试好友", 0)
        assertTrue(clickListJs.contains("__flameNormalizeMatchTitle"))
        assertTrue(clickListJs.contains("atBottom:"))
        assertTrue(clickListJs.contains("clientHeight:"))
    }

    @Test
    fun flameIconVariantAndRouteFeatureSanitizersRejectDomainsQueriesAndIds() {
        assertEquals(
            "normal/light.png",
            DouyinWebExecutor.sanitizeFlameIconVariant("https://lf3-cdn.douyin.com/obj/flame_icon/normal/light.png?x-expires=12345&uid=999"),
        )
        assertEquals(
            "couple/level_2.webp",
            DouyinWebExecutor.sanitizeFlameIconVariant("couple/level_2.webp"),
        )
        assertNull(DouyinWebExecutor.sanitizeFlameIconVariant("https://evil.example.com/other/icon.png"))
        assertNull(DouyinWebExecutor.sanitizeFlameIconVariant("../secret/file.png"))
        assertNull(DouyinWebExecutor.sanitizeFlameIconVariant("normal/包含中文昵称.png"))

        assertEquals("/chat", DouyinWebExecutor.sanitizeRouteFeature("https://www.douyin.com/chat?uid=1234567890"))
        assertEquals("/user/id", DouyinWebExecutor.sanitizeRouteFeature("https://www.douyin.com/user/MS4wLjABAAAA_LongSecretUidValue"))
        assertEquals("/verify/id", DouyinWebExecutor.sanitizeRouteFeature("https://www.douyin.com/verify/739876543210"))
    }

    @Test
    fun batchSkipAndErrorSummaryFormattingSurfacesTransparentReasons() {
        val counts = linkedMapOf<String, Int>()
        repeat(3) {
            ExecutionServiceStoreOps.incrementReasonCount(
                counts,
                ExecutionServiceStoreOps.normalizeSkipReason("未绑定可用模板或文案池今日无候选"),
            )
        }
        val skipSummary = ExecutionServiceStoreOps.formatSkipSummary(counts)
        assertEquals("3 位未绑定可用模板，请到「好友」页绑定", skipSummary)

        val batchSummary = ExecutionServiceStoreOps.formatBatchSummary(
            succeededCount = 0,
            skippedCount = 3,
            failedCount = 0,
            unknownCount = 0,
            skipSummary = skipSummary,
        )
        assertEquals(
            "今日续火完成：成功 0 / 跳过 3 / 失败 0（3 位未绑定可用模板，请到「好友」页绑定）",
            batchSummary,
        )

        val errCounts = linkedMapOf<String, Int>()
        ExecutionServiceStoreOps.incrementReasonCount(
            errCounts,
            ExecutionServiceStoreOps.formatFailureClassLabel(FailureClass.TARGET_UNCERTAIN),
        )
        assertEquals("目标会话定位或核验失败 ×1", ExecutionServiceStoreOps.formatErrorSummary(errCounts))

        assertEquals(
            ExecutionServiceStoreOps.SKIP_REASON_OFFICIAL_LIT_TODAY,
            ExecutionServiceStoreOps.normalizeSkipReason("今日抖音已点亮火花"),
        )
    }

    @Test
    fun loginVerificationScriptsExposeUcUiSelectorsSetterAndExcludeCancelButton() {
        val bundle = SelectorBundle.defaults()
        val authProbeJs = DouyinJsScripts.buildAuthAndSelfIdentityProbeJs(bundle)
        assertTrue(authProbeJs.contains("captchaRequired:"))
        assertTrue(authProbeJs.contains("uc-ui-verify_sms-verify_button"))
        assertTrue(authProbeJs.contains("#captcha-verify-image"))
        assertTrue(authProbeJs.contains("验证码中间页"))

        val inspectJs = DouyinJsScripts.buildInspectLoginVerificationJs()
        assertTrue(inspectJs.contains("captchaRequired:"))
        assertTrue(inspectJs.contains("verifyIframeOnly:"))
        assertTrue(inspectJs.contains("smsOptionText:"))
        assertTrue(inspectJs.contains("hasCodeInput:"))
        assertTrue(inspectJs.contains("hasSendCodeButton:"))
        assertTrue(inspectJs.contains("maskedPhone:"))
        assertTrue(inspectJs.contains("resendAfterSeconds:"))
        assertTrue(inspectJs.contains("手机验证码验证"))
        assertTrue(inspectJs.contains("接收短信验证码"))
        assertTrue(inspectJs.contains("手机刷脸验证"))
        assertTrue(inspectJs.contains("发送短信验证"))
        assertTrue(inspectJs.contains("uc-ui-input_right"))

        val clickOptionJs = DouyinJsScripts.buildClickVerificationOptionJs(
            listOf("接收短信验证码", "手机验证码验证"),
        )
        assertTrue(clickOptionJs.contains("pointerover"))
        assertTrue(clickOptionJs.contains("pointerdown"))
        assertTrue(clickOptionJs.contains("接收短信验证码"))

        val sendJs = DouyinJsScripts.buildClickVerificationSendCodeJs(allowResend = true)
        assertTrue(sendJs.contains("获取验证码"))
        assertTrue(sendJs.contains("重新发送验证码"))
        assertTrue(sendJs.contains("重新发送"))
        assertTrue(sendJs.contains("cooldown"))

        val fillJs = DouyinJsScripts.buildFillVerificationCodeJs("654321")
        assertTrue(fillJs.contains("HTMLInputElement.prototype"))
        assertTrue(fillJs.contains("InputEvent"))
        assertTrue(fillJs.contains("654321"))

        val submitJs = DouyinJsScripts.buildClickVerificationSubmitJs()
        assertTrue(submitJs.contains(".uc-ui-verify_sms-verify_button.primary:not(.second)"))
        assertTrue(submitJs.contains("""[class*="uc_verification_component_btn"][class*="primary"]:not([class*="secondary"])"""))
        assertTrue(submitJs.contains("验证并登录"))
        assertTrue(submitJs.contains("__flameIsCancelControl"))
        assertTrue(submitJs.contains("取消"))
        assertTrue(submitJs.contains("button_disabled"))
        assertTrue(submitJs.contains("enter_fallback"))

        // 回归：抖音新版验证弹窗含 <p class="uc-ui-verify_footer"> 与背景区号框，
        // 必须优先定位外层 uc_verification_component_layout 容器（并可按需扩展到紧邻验证 dialog 页脚），
        // 排除 _footer 叶子节点与 area-code 输入框，且提交按钮限定在验证弹窗内并过滤非提交文案。
        assertTrue(inspectJs.contains("uc_verification_component_layout"))
        assertTrue(inspectJs.contains("__flameIsVerifySubPartClass"))
        assertTrue(inspectJs.contains("__flameExpandToVerifyDialog"))
        assertTrue(inspectJs.contains("__flameContainsBackgroundLoginForm"))
        assertTrue(inspectJs.contains("_footer"))
        assertTrue(inspectJs.contains("area-code"))
        assertTrue(fillJs.contains("_valueTracker"))
        assertTrue(sendJs.contains("uc_verification_component_button_input"))
        assertTrue(submitJs.contains("__flameIsNonSubmitButtonText"))
    }

    private class InMemoryAccountDao : io.github.oinzc.flamecontractor.data.db.TargetedAccountDaoFake() {
        private val accounts = LinkedHashMap<String, AccountEntity>()

        override fun observeAccount(accountId: String): Flow<AccountEntity?> = emptyFlow()
        override fun observeAll(): Flow<List<AccountEntity>> = emptyFlow()
        override suspend fun getAccount(accountId: String): AccountEntity? = accounts[accountId]
        override suspend fun listAll(): List<AccountEntity> = accounts.values.toList()
        override suspend fun upsert(account: AccountEntity) {
            accounts[account.id] = account
        }
        override suspend fun deleteById(accountId: String) {
            accounts.remove(accountId)
        }

        override suspend fun update(account: AccountEntity) {
            accounts[account.id] = account
        }

        override suspend fun updateHealthState(
            accountId: String,
            status: AccountStatus,
            authFailCount: Int,
            failureStreak: Int,
            updatedAt: Long,
        ) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(
                    status = status,
                    authFailCount = authFailCount,
                    failureStreak = failureStreak,
                    updatedAt = updatedAt,
                )
            }
        }

        override suspend fun updateLoginIdentity(
            accountId: String,
            selfUid: String?,
            douyinNickname: String?,
            verifiedAt: Long,
        ) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(
                    selfUid = selfUid,
                    douyinNickname = douyinNickname,
                    lastVerifiedAt = verifiedAt,
                    updatedAt = verifiedAt,
                )
            }
        }

        override suspend fun updateLastSuccessAt(accountId: String, successAt: Long) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(lastSuccessAt = successAt, updatedAt = successAt)
            }
        }

        override suspend fun updateLastAutoScanAttemptAt(
            accountId: String,
            attemptAt: Long,
            updatedAt: Long,
        ) {
            accounts[accountId]?.let {
                accounts[accountId] = it.copy(
                    lastAutoScanAttemptAt = attemptAt,
                    updatedAt = updatedAt,
                )
            }
        }
    }

    private class InMemoryStrictSendJobDao : SendJobDao {
        override suspend fun listJobsSince(accountId: String, sinceDate: String): List<SendJobEntity> = error("Not needed")
        override suspend fun countJobsByStatus(accountId: String, status: JobStatus): Int = error("Not needed")
        override suspend fun countNetworkDefersForDate(accountId: String, businessDate: String): Int = error("Not needed")
        override suspend fun listRecentAttemptsByAccount(accountId: String, recentJobLimit: Int, limit: Int): List<SendAttemptEntity> = error("Not needed")

        override fun observeUnknownCountsByAccount(): Flow<List<AccountCountRow>> = flowOf(emptyList())

        override fun observeDailyHeatmapAggregatesSince(sinceDate: String): Flow<List<AccountDailyHeatmapRow>> =
            flowOf(emptyList())

        override fun observeSucceededTargetsSince(sinceDate: String): Flow<List<AccountTargetDateRow>> =
            flowOf(emptyList())

        private val jobs = LinkedHashMap<String, SendJobEntity>()
        private val attempts = mutableListOf<SendAttemptEntity>()

        override fun observeJobsForDate(accountId: String, businessDate: String): Flow<List<SendJobEntity>> = emptyFlow()

        override suspend fun listJobsForDate(accountId: String, businessDate: String): List<SendJobEntity> =
            jobs.values.filter { it.accountId == accountId && it.businessDate == businessDate }

        override suspend fun listJobsForTargetDate(
            accountId: String,
            targetId: String,
            businessDate: String,
        ): List<SendJobEntity> = jobs.values.filter {
            it.accountId == accountId && it.targetId == targetId && it.businessDate == businessDate
        }

        override suspend fun getJobBySlot(
            accountId: String,
            targetId: String,
            businessDate: String,
            slotId: String,
        ): SendJobEntity? = jobs.values.firstOrNull {
            it.accountId == accountId &&
                it.targetId == targetId &&
                it.businessDate == businessDate &&
                it.messageSlotId == slotId
        }

        override suspend fun getJobById(id: String): SendJobEntity? = jobs[id]

        override fun observeJobsByStatus(accountId: String, status: JobStatus): Flow<List<SendJobEntity>> = emptyFlow()

        override suspend fun listJobsByStatuses(
            accountId: String,
            statuses: List<JobStatus>,
        ): List<SendJobEntity> = jobs.values.filter { it.accountId == accountId && it.status in statuses }

        override fun observeRecentJobs(accountId: String, limit: Int): Flow<List<SendJobEntity>> = emptyFlow()

        override fun observeJobsSince(accountId: String, sinceDate: String): Flow<List<SendJobEntity>> = emptyFlow()

        override suspend fun listAllJobs(accountId: String): List<SendJobEntity> =
            jobs.values
                .filter { it.accountId == accountId }
                .sortedWith(compareBy<SendJobEntity> { it.businessDate }.thenBy { it.createdAt })

        override suspend fun listAllAttemptsForAccount(accountId: String): List<SendAttemptEntity> {
            val accountJobIds = jobs.values.filter { it.accountId == accountId }.mapTo(HashSet()) { it.id }
            return attempts
                .filter { it.jobId in accountJobIds }
                .sortedWith(compareBy<SendAttemptEntity> { it.startedAt }.thenBy { it.attemptNo })
        }

        override suspend fun upsertJob(job: SendJobEntity) {
            jobs[job.id] = job
        }

        override suspend fun upsertAttempt(attempt: SendAttemptEntity) {
            val idx = attempts.indexOfFirst { it.id == attempt.id }
            if (idx >= 0) {
                attempts[idx] = attempt
            } else {
                attempts.add(attempt)
            }
        }

        override suspend fun insertIgnore(job: SendJobEntity): Long {
            val dup = getJobBySlot(job.accountId, job.targetId, job.businessDate, job.messageSlotId)
            if (dup != null || jobs.containsKey(job.id)) return -1L
            jobs[job.id] = job
            return 1L
        }

        override suspend fun updateJob(job: SendJobEntity) {
            jobs[job.id] = job
        }

        override suspend fun updateJobOutcome(
            id: String,
            status: JobStatus,
            failureClass: FailureClass?,
            summaryDetail: String?,
            confirmedAt: Long?,
            updatedAt: Long,
        ) {
            jobs[id]?.let {
                jobs[id] = it.copy(
                    status = status,
                    failureClass = failureClass,
                    summaryDetail = summaryDetail,
                    confirmedAt = confirmedAt,
                    updatedAt = updatedAt,
                )
            }
        }

        override suspend fun deleteAllByAccount(accountId: String) {
            val toRemove = jobs.values.filter { it.accountId == accountId }.map { it.id }
            toRemove.forEach { id ->
                jobs.remove(id)
                attempts.removeAll { it.jobId == id }
            }
        }

        override suspend fun insertAttempt(attempt: SendAttemptEntity) {
            if (attempts.any { it.jobId == attempt.jobId && it.attemptNo == attempt.attemptNo }) {
                throw IllegalStateException("UNIQUE constraint failed: uq_attempt_job_no(${attempt.jobId}, ${attempt.attemptNo})")
            }
            attempts.add(attempt)
        }

        override suspend fun updateAttempt(attempt: SendAttemptEntity) {
            val idx = attempts.indexOfFirst { it.id == attempt.id }
            if (idx >= 0) {
                attempts[idx] = attempt
            }
        }

        override suspend fun listAttemptsForJob(jobId: String): List<SendAttemptEntity> =
            attempts.filter { it.jobId == jobId }.sortedBy { it.attemptNo }

        override fun observeAttemptsForJob(jobId: String): Flow<List<SendAttemptEntity>> = emptyFlow()

        override suspend fun listSucceededJobCountsByTarget(status: JobStatus): List<TargetSucceededJobCounts> =
            jobs.values.filter { it.status == status }
                .groupBy { it.targetId }
                .map { (tid, list) ->
                    TargetSucceededJobCounts(
                        targetId = tid,
                        totalSucceeded = list.size,
                        distinctBusinessDates = list.map { it.businessDate }.distinct().size,
                    )
                }
    }
}
