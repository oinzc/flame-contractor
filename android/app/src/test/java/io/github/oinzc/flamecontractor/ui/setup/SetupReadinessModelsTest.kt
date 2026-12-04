package io.github.oinzc.flamecontractor.ui.setup

import android.content.SharedPreferences
import io.github.oinzc.flamecontractor.core.setup.SetupOnboardingState
import io.github.oinzc.flamecontractor.core.setup.SetupOnboardingStore
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestRecord
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestStatus
import io.github.oinzc.flamecontractor.ui.settings.OemVendorFamily
import io.github.oinzc.flamecontractor.ui.settings.RomSurvivalChecker
import io.github.oinzc.flamecontractor.ui.settings.SurvivalCheckId
import io.github.oinzc.flamecontractor.ui.settings.formatOnboardingEntryCopy
import io.github.oinzc.flamecontractor.ui.settings.formatSurvivalHubSubtitle
import io.github.oinzc.flamecontractor.ui.settings.formatWakeSelfTestDurationLabel
import io.github.oinzc.flamecontractor.ui.settings.wakeSelfTestConfiguredDelaySeconds
import io.github.oinzc.flamecontractor.ui.today.resolveSimpleSetupHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReadinessModelsTest {

    @Test
    fun detectVendorFamilyRecognizesAllMajorAndroidOems() {
        assertEquals(OemVendorFamily.XIAOMI, RomSurvivalChecker.detectVendorFamily("Xiaomi", "Xiaomi"))
        assertEquals(OemVendorFamily.XIAOMI, RomSurvivalChecker.detectVendorFamily("Xiaomi", "Redmi"))
        assertEquals(OemVendorFamily.XIAOMI, RomSurvivalChecker.detectVendorFamily("Xiaomi", "POCO"))
        assertEquals(OemVendorFamily.XIAOMI, RomSurvivalChecker.detectVendorFamily("blackshark", "blackshark"))

        assertEquals(OemVendorFamily.HUAWEI_HONOR, RomSurvivalChecker.detectVendorFamily("HUAWEI", "HUAWEI"))
        assertEquals(OemVendorFamily.HUAWEI_HONOR, RomSurvivalChecker.detectVendorFamily("HONOR", "HONOR"))

        assertEquals(OemVendorFamily.OPPO_ONEPLUS_REALME, RomSurvivalChecker.detectVendorFamily("OPPO", "OPPO"))
        assertEquals(OemVendorFamily.OPPO_ONEPLUS_REALME, RomSurvivalChecker.detectVendorFamily("OnePlus", "OnePlus"))
        assertEquals(OemVendorFamily.OPPO_ONEPLUS_REALME, RomSurvivalChecker.detectVendorFamily("realme", "realme"))

        assertEquals(OemVendorFamily.VIVO_IQOO, RomSurvivalChecker.detectVendorFamily("vivo", "vivo"))
        assertEquals(OemVendorFamily.VIVO_IQOO, RomSurvivalChecker.detectVendorFamily("vivo", "iQOO"))

        assertEquals(OemVendorFamily.SAMSUNG, RomSurvivalChecker.detectVendorFamily("samsung", "samsung"))
        assertEquals(OemVendorFamily.MEIZU, RomSurvivalChecker.detectVendorFamily("Meizu", "meizu"))

        assertEquals(OemVendorFamily.GENERIC_ANDROID, RomSurvivalChecker.detectVendorFamily("Google", "google"))
        assertEquals(OemVendorFamily.GENERIC_ANDROID, RomSurvivalChecker.detectVendorFamily("Nothing", "Nothing"))
    }

    @Test
    fun romSurvivalSnapshotIncludesOverlayAutoReturnAndVendorSpecificSecondaryActions() {
        val xiaomiSnapshot = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 1_000L,
            isXiaomiOrHyperOs = true,
            manufacturer = "Xiaomi",
            notificationsGranted = true,
            batteryOptimizationIgnored = true,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = false,
            overlayAutoReturnAllowed = false,
            vendorFamily = OemVendorFamily.XIAOMI,
        )
        assertEquals(5, xiaomiSnapshot.totalCount)
        assertEquals(3, xiaomiSnapshot.passedCount)
        assertTrue(xiaomiSnapshot.coreAllPassed)

        val xiaomiOverlay = xiaomiSnapshot.items.first { it.id == SurvivalCheckId.OVERLAY_AUTO_RETURN }
        assertFalse(xiaomiOverlay.passed)
        assertEquals("后台弹出界面", xiaomiOverlay.secondaryActionLabel)

        val samsungSnapshot = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 2_000L,
            isXiaomiOrHyperOs = false,
            manufacturer = "samsung",
            notificationsGranted = true,
            batteryOptimizationIgnored = true,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = true,
            overlayAutoReturnAllowed = true,
            vendorFamily = OemVendorFamily.SAMSUNG,
        )
        assertEquals(5, samsungSnapshot.passedCount)
        val samsungOverlay = samsungSnapshot.items.first { it.id == SurvivalCheckId.OVERLAY_AUTO_RETURN }
        assertTrue(samsungOverlay.passed)
        assertNull(samsungOverlay.secondaryActionLabel)
    }

    @Test
    fun setupReadinessBuilderAggregatesAllSevenItemsAndPrioritizesRequiredNextPending() {
        val partialSurvival = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 5_000L,
            isXiaomiOrHyperOs = false,
            manufacturer = "OPPO",
            notificationsGranted = true,
            batteryOptimizationIgnored = false,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = false,
            overlayAutoReturnAllowed = false,
            vendorFamily = OemVendorFamily.OPPO_ONEPLUS_REALME,
        )
        val partial = SetupReadinessBuilder.build(
            survivalSnapshot = partialSurvival,
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )

        assertEquals(7, partial.totalCount)
        assertEquals(2, partial.completedCount)
        assertEquals(6, partial.requiredTotalCount)
        assertEquals(2, partial.requiredCompletedCount)
        assertFalse(partial.allCompleted)
        assertFalse(partial.allRequiredCompleted)
        // AUTO_RETURN_OVERLAY 是 RECOMMENDED，因此优先提示第一个未完成的 REQUIRED 项（BATTERY_OPTIMIZATION）
        assertEquals(SetupItemId.BATTERY_OPTIMIZATION, partial.nextPendingItem?.id)
        assertTrue(partial.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART).needsManualConfirmation)

        // 当全部必选项通过但推荐悬浮窗未开时，allRequiredCompleted=true，nextPendingItem=AUTO_RETURN_OVERLAY
        val requiredDoneSurvival = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 6_000L,
            isXiaomiOrHyperOs = false,
            manufacturer = "Google",
            notificationsGranted = true,
            batteryOptimizationIgnored = true,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = true,
            overlayAutoReturnAllowed = false,
            vendorFamily = OemVendorFamily.GENERIC_ANDROID,
        )
        val requiredDone = SetupReadinessBuilder.build(
            survivalSnapshot = requiredDoneSurvival,
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 3,
        )
        assertEquals(6, requiredDone.completedCount)
        assertTrue(requiredDone.allRequiredCompleted)
        assertFalse(requiredDone.allCompleted)
        assertEquals(SetupItemId.AUTO_RETURN_OVERLAY, requiredDone.nextPendingItem?.id)
        assertFalse(requiredDone.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART).needsManualConfirmation)

        // 全 7 项完成
        val allDone = SetupReadinessBuilder.build(
            survivalSnapshot = requiredDoneSurvival.copy(overlayAutoReturnAllowed = true),
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 2,
        )
        assertEquals(7, allDone.completedCount)
        assertTrue(allDone.allCompleted)
        assertNull(allDone.nextPendingItem)
    }

    @Test
    fun setupOnboardingStoreAutoLaunchPolicyAndSharedPreferencesRoundTrip() {
        // 1. 全新用户自动弹出
        assertTrue(
            SetupOnboardingStore.shouldAutoLaunchOnboarding(
                onboardingCompleted = false,
                accountStatus = AccountStatus.PENDING_LOGIN,
                enabledTargetCount = 0,
                allCoreSystemReady = false,
            ),
        )
        // 2. 老用户已全部配置就绪，升级后不强弹打扰
        assertFalse(
            SetupOnboardingStore.shouldAutoLaunchOnboarding(
                onboardingCompleted = false,
                accountStatus = AccountStatus.HEALTHY,
                enabledTargetCount = 4,
                allCoreSystemReady = true,
            ),
        )
        // 3. 已经完成或跳过引导，不再自动弹出
        assertFalse(
            SetupOnboardingStore.shouldAutoLaunchOnboarding(
                onboardingCompleted = true,
                accountStatus = AccountStatus.PENDING_LOGIN,
                enabledTargetCount = 0,
                allCoreSystemReady = false,
            ),
        )

        // 4. SharedPreferences 持久化读写验证
        val prefs = InMemorySharedPreferences()
        val store1 = SetupOnboardingStore.fromSharedPreferences(prefs)
        assertEquals(SetupOnboardingState(onboardingCompleted = false, lastStepIndex = 0), store1.state.value)

        store1.setLastStepIndex(3)
        store1.markCompleted()

        val store2 = SetupOnboardingStore.fromSharedPreferences(prefs)
        assertTrue(store2.state.value.onboardingCompleted)
        assertEquals(3, store2.state.value.lastStepIndex)

        store2.resetForReplay()
        val store3 = SetupOnboardingStore.fromSharedPreferences(prefs)
        assertFalse(store3.state.value.onboardingCompleted)
        assertEquals(0, store3.state.value.lastStepIndex)
    }

    @Test
    fun onboardingGatePolicyLocksStepsUntilPriorCorePermissionsCompleted() {
        val noneReady = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 1_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = false,
                batteryOptimizationIgnored = false,
                exactAlarmAllowed = false,
                autostartGuidanceConfirmed = false,
                overlayAutoReturnAllowed = false,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        // 通知未开时只解锁第 0 步，不能跳到第 1..5 步
        assertEquals(0, OnboardingGatePolicy.maxUnlockedStepIndex(noneReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(0, noneReady))
        assertFalse(OnboardingGatePolicy.canSelectStep(1, noneReady))
        assertEquals(0, OnboardingGatePolicy.clampInitialStepIndex(4, noneReady))
        assertEquals(0, OnboardingGatePolicy.completedCoreStepCount(noneReady))
        assertTrue(OnboardingGatePolicy.missingCorePermissionTitles(noneReady).contains("系统通知权限"))

        // 通知完成后，AUTO_RETURN 为推荐项不卡死，直接解锁到第 2 步（电池+闹钟），不能跳到第 3 步
        val firstTwoReady = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 2_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = false,
                autostartGuidanceConfirmed = false,
                overlayAutoReturnAllowed = false,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        assertEquals(2, OnboardingGatePolicy.maxUnlockedStepIndex(firstTwoReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(0, firstTwoReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(1, firstTwoReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(2, firstTwoReady))
        assertFalse(OnboardingGatePolicy.canSelectStep(3, firstTwoReady))
        assertEquals(1, OnboardingGatePolicy.completedCoreStepCount(firstTwoReady))
        assertEquals(3, OnboardingGatePolicy.totalCoreStepCount(firstTwoReady))
        assertFalse(OnboardingGatePolicy.missingCorePermissionTitles(firstTwoReady).contains("悬浮窗自动跳回"))

        // 必选核心权限全部就绪后，即使推荐悬浮窗未开，也解锁登录、选择好友与界面模式（索引 6）
        val allCoreReady = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 3_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = false,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        assertEquals(7, OnboardingStep.entries.size)
        assertEquals(OnboardingStep.CHOOSE_MODE, OnboardingStep.entries.last())
        assertEquals("界面模式", OnboardingStep.CHOOSE_MODE.shortTitle)
        assertEquals("选择适合你的界面模式", OnboardingStep.CHOOSE_MODE.headline)
        assertFalse(OnboardingStep.CHOOSE_MODE.isCorePermissionGate)
        assertEquals(3, OnboardingGatePolicy.totalCoreStepCount(allCoreReady))
        assertEquals(OnboardingStep.entries.lastIndex, OnboardingGatePolicy.maxUnlockedStepIndex(allCoreReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(4, allCoreReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(5, allCoreReady))
        assertTrue(OnboardingGatePolicy.canSelectStep(6, allCoreReady))
        assertFalse(OnboardingGatePolicy.canSelectStep(6, noneReady))
        assertTrue(OnboardingGatePolicy.isStepCompleted(OnboardingStep.CHOOSE_MODE, allCoreReady))
        assertEquals(3, OnboardingGatePolicy.completedCoreStepCount(allCoreReady))
        assertTrue(OnboardingGatePolicy.missingCorePermissionTitles(allCoreReady).isEmpty())
    }

    @Test
    fun xiaomiTracksOverlayAndBackgroundPopupWithoutHardBlockingRequiredSteps() {
        val overlayOnly = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 4_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = true,
                backgroundPopupAllowed = false,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        val autoReturnItem = overlayOnly.itemById(SetupItemId.AUTO_RETURN_OVERLAY)
        assertFalse(autoReturnItem.completed)
        assertEquals("还差后台弹出", autoReturnItem.statusLabel)
        assertEquals("开启后台弹出界面", autoReturnItem.primaryActionLabel)
        assertEquals("查看悬浮窗权限", autoReturnItem.secondaryActionLabel)
        // AUTO_RETURN_OVERLAY 属于推荐项（RECOMMENDED），不应卡死后续必选步骤
        assertFalse(OnboardingGatePolicy.isRequiredPermissionGate(OnboardingStep.AUTO_RETURN, overlayOnly))
        assertEquals(OnboardingStep.entries.lastIndex, OnboardingGatePolicy.maxUnlockedStepIndex(overlayOnly))
        assertTrue(OnboardingGatePolicy.canSelectStep(2, overlayOnly))

        val bothReady = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 5_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = true,
                backgroundPopupAllowed = true,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        assertTrue(bothReady.itemById(SetupItemId.AUTO_RETURN_OVERLAY).completed)
        assertEquals(OnboardingStep.entries.lastIndex, OnboardingGatePolicy.maxUnlockedStepIndex(bothReady))
    }

    @Test
    fun xiaomiSystemDetectedAutostartReplacesManualCheckboxAndKeepsPowerStrategyShortcut() {
        val deniedSnapshot = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 6_000L,
            isXiaomiOrHyperOs = true,
            manufacturer = "Xiaomi",
            notificationsGranted = true,
            batteryOptimizationIgnored = true,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = false,
            overlayAutoReturnAllowed = true,
            backgroundPopupAllowed = true,
            autostartDetectedBySystem = false,
            backgroundPopupDetectedBySystem = null,
            vendorFamily = OemVendorFamily.XIAOMI,
        )
        assertEquals("system", deniedSnapshot.autostartDetectionSource)
        assertNull(deniedSnapshot.backgroundPopupDetectedBySystem)

        val deniedReadiness = SetupReadinessBuilder.build(
            survivalSnapshot = deniedSnapshot,
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        val deniedOem = deniedReadiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART)
        assertFalse(deniedOem.completed)
        assertFalse(deniedOem.needsManualConfirmation)
        assertNull(deniedOem.confirmCheckboxLabel)
        // 小米机型即使电池优化白名单为 true，仍必须保留独立「省电 / 神隐策略」直达入口
        assertEquals("省电 / 神隐策略", deniedOem.secondaryActionLabel)
        assertFalse(deniedOem.howToHint.contains("无需重复设置省电策略"))
        assertEquals("未开启", deniedOem.statusLabel)
        assertEquals(3, OnboardingGatePolicy.maxUnlockedStepIndex(deniedReadiness))
        assertTrue(OnboardingGatePolicy.missingCorePermissionTitles(deniedReadiness).contains("厂商自启动与后台"))

        val allowedSnapshot = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 7_000L,
            isXiaomiOrHyperOs = true,
            manufacturer = "Xiaomi",
            notificationsGranted = true,
            batteryOptimizationIgnored = true,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = false,
            overlayAutoReturnAllowed = true,
            backgroundPopupAllowed = true,
            autostartDetectedBySystem = true,
            backgroundPopupDetectedBySystem = true,
            vendorFamily = OemVendorFamily.XIAOMI,
        )
        assertEquals("system", allowedSnapshot.autostartDetectionSource)
        assertEquals(true, allowedSnapshot.backgroundPopupDetectedBySystem)
        val allowedReadiness = SetupReadinessBuilder.build(
            survivalSnapshot = allowedSnapshot,
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        val allowedOem = allowedReadiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART)
        assertTrue(allowedOem.completed)
        assertFalse(allowedOem.needsManualConfirmation)
        assertEquals("省电 / 神隐策略", allowedOem.secondaryActionLabel)
        assertFalse(allowedOem.howToHint.contains("无需重复设置省电策略"))
        assertEquals("已开启", allowedOem.statusLabel)
        assertEquals(OnboardingStep.entries.lastIndex, OnboardingGatePolicy.maxUnlockedStepIndex(allowedReadiness))
        assertTrue(OnboardingGatePolicy.missingCorePermissionTitles(allowedReadiness).isEmpty())
    }

    @Test
    fun genericAndroidExplicitlySatisfiesAutostartAndUsesUnifiedCoreCount() {
        val rawSnapshot = RomSurvivalChecker.buildSnapshot(
            checkedAtEpochMs = 8_000L,
            isXiaomiOrHyperOs = false,
            manufacturer = "Google",
            notificationsGranted = true,
            batteryOptimizationIgnored = true,
            exactAlarmAllowed = true,
            autostartGuidanceConfirmed = false,
            overlayAutoReturnAllowed = true,
            vendorFamily = OemVendorFamily.GENERIC_ANDROID,
        ).copy(autostartGuidanceConfirmed = false)

        val readiness = SetupReadinessBuilder.build(
            survivalSnapshot = rawSnapshot,
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 2,
        )
        val oemItem = readiness.itemById(SetupItemId.OEM_BACKGROUND_AUTOSTART)
        assertTrue(oemItem.completed)
        assertEquals(SetupItemImportance.RECOMMENDED, oemItem.importance)
        assertEquals("无需额外配置", oemItem.statusLabel)
        assertTrue(readiness.allCompleted)
        assertEquals(2, OnboardingGatePolicy.totalCoreStepCount(readiness))
        assertEquals(2, OnboardingGatePolicy.completedCoreStepCount(readiness))
        assertNull(OnboardingGatePolicy.resolveInitialStepIndex(readiness, OnboardingEntryMode.RESUME_INCOMPLETE))
    }

    @Test
    fun smartResumePrioritizesRequiredStepsSkipsCompletedAndBlocksWhenAllCompleted() {
        // 1. 全部完成 -> RESUME_INCOMPLETE 禁止进入（返回 null），Hub/极简页提示均隐藏
        val allDone = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 9_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = true,
                backgroundPopupAllowed = true,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 3,
        )
        assertNull(OnboardingGatePolicy.resolveInitialStepIndex(allDone, OnboardingEntryMode.RESUME_INCOMPLETE))
        assertNull(formatOnboardingEntryCopy(allDone))
        assertNull(resolveSimpleSetupHint(allDone))
        assertFalse(SetupOnboardingStore.shouldAutoLaunchOnboarding(onboardingCompleted = false, readiness = allDone))

        // 2. 同时缺少推荐项（AUTO_RETURN）和必选项（SELECT_TARGETS）时，RESUME_INCOMPLETE 优先落到 SELECT_TARGETS
        val targetAndOverlayMissing = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 10_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = false,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 0,
        )
        assertEquals(
            OnboardingStep.SELECT_TARGETS.ordinal,
            OnboardingGatePolicy.resolveInitialStepIndex(targetAndOverlayMissing, OnboardingEntryMode.RESUME_INCOMPLETE),
        )
        // 从 SELECT_TARGETS 跳过后，会前往剩余推荐项 AUTO_RETURN；若两者均已跳过则直接返回 null（绝不强落 CHOOSE_MODE）
        assertEquals(
            OnboardingStep.AUTO_RETURN.ordinal,
            OnboardingGatePolicy.resolveNextStepIndex(
                readiness = targetAndOverlayMissing,
                currentIndex = OnboardingStep.SELECT_TARGETS.ordinal,
                entryMode = OnboardingEntryMode.RESUME_INCOMPLETE,
                skippedIndices = setOf(OnboardingStep.SELECT_TARGETS.ordinal),
            ),
        )
        assertNull(
            OnboardingGatePolicy.resolveNextStepIndex(
                readiness = targetAndOverlayMissing,
                currentIndex = OnboardingStep.AUTO_RETURN.ordinal,
                entryMode = OnboardingEntryMode.RESUME_INCOMPLETE,
                skippedIndices = setOf(
                    OnboardingStep.SELECT_TARGETS.ordinal,
                    OnboardingStep.AUTO_RETURN.ordinal,
                ),
            ),
        )
        val requiredHint = resolveSimpleSetupHint(targetAndOverlayMissing)
        assertEquals("初始化待补齐 · 还差 2 项", requiredHint?.text)
        assertEquals(true, requiredHint?.isRequiredPending)
        assertTrue(SetupOnboardingStore.shouldAutoLaunchOnboarding(onboardingCompleted = false, readiness = targetAndOverlayMissing))

        // 3. 仅缺少推荐项（AUTO_RETURN）时：RESUME_INCOMPLETE 落到 AUTO_RETURN，且 FIRST_RUN 自动弹出不打扰
        val onlyOverlayMissing = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 11_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = false,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 2,
        )
        assertEquals(
            OnboardingStep.AUTO_RETURN.ordinal,
            OnboardingGatePolicy.resolveInitialStepIndex(onlyOverlayMissing, OnboardingEntryMode.RESUME_INCOMPLETE),
        )
        assertNull(
            OnboardingGatePolicy.resolveNextStepIndex(
                readiness = onlyOverlayMissing,
                currentIndex = OnboardingStep.AUTO_RETURN.ordinal,
                entryMode = OnboardingEntryMode.RESUME_INCOMPLETE,
                skippedIndices = setOf(OnboardingStep.AUTO_RETURN.ordinal),
            ),
        )
        val recommendedHint = resolveSimpleSetupHint(onlyOverlayMissing)
        assertEquals("推荐设置未开启 · 1 项", recommendedHint?.text)
        assertEquals(false, recommendedHint?.isRequiredPending)
        val recommendedEntry = formatOnboardingEntryCopy(onlyOverlayMissing)
        assertEquals("完善推荐设置（还差 1 项）", recommendedEntry?.title)
        assertFalse(SetupOnboardingStore.shouldAutoLaunchOnboarding(onboardingCompleted = false, readiness = onlyOverlayMissing))

        // 4. FIRST_RUN 模式下在原生 Android 跳过已自动满足的 OEM_BACKGROUND，最终落到 CHOOSE_MODE
        val genericFirstRun = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 12_000L,
                isXiaomiOrHyperOs = false,
                manufacturer = "Google",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = false,
                overlayAutoReturnAllowed = true,
                vendorFamily = OemVendorFamily.GENERIC_ANDROID,
            ),
            accountStatus = AccountStatus.PENDING_LOGIN,
            enabledTargetCount = 0,
        )
        assertEquals(
            OnboardingStep.DOUYIN_LOGIN.ordinal,
            OnboardingGatePolicy.resolveInitialStepIndex(genericFirstRun, OnboardingEntryMode.FIRST_RUN),
        )
        assertEquals(
            OnboardingStep.CHOOSE_MODE.ordinal,
            OnboardingGatePolicy.resolveNextStepIndex(
                readiness = genericFirstRun,
                currentIndex = OnboardingStep.SELECT_TARGETS.ordinal,
                entryMode = OnboardingEntryMode.FIRST_RUN,
                skippedIndices = setOf(OnboardingStep.SELECT_TARGETS.ordinal),
            ),
        )
    }

    @Test
    fun hubSubtitleAndSelfTestDurationFormattersReflectStatusAndConfiguredDelay() {
        val allDone = SetupReadinessBuilder.build(
            survivalSnapshot = RomSurvivalChecker.buildSnapshot(
                checkedAtEpochMs = 13_000L,
                isXiaomiOrHyperOs = true,
                manufacturer = "Xiaomi",
                notificationsGranted = true,
                batteryOptimizationIgnored = true,
                exactAlarmAllowed = true,
                autostartGuidanceConfirmed = true,
                overlayAutoReturnAllowed = true,
                backgroundPopupAllowed = true,
                vendorFamily = OemVendorFamily.XIAOMI,
            ),
            accountStatus = AccountStatus.HEALTHY,
            enabledTargetCount = 2,
        )
        assertTrue(formatSurvivalHubSubtitle(allDone, null, compact = false).contains("可做 30 秒唤醒自测"))
        assertTrue(formatSurvivalHubSubtitle(allDone, null, compact = true).contains("7/7 项已完成 · 可做 30 秒唤醒自测"))

        val coldPassed = WakeSelfTestRecord(
            generationId = 1L,
            status = WakeSelfTestStatus.PASSED_COLD_START,
            scheduledAtEpochMs = 1_000L,
            targetTriggerAtEpochMs = 31_000L,
            scheduledProcessSessionId = "s1",
            receiverArrivedAtEpochMs = 31_050L,
            servicePromotedAtEpochMs = 31_200L,
            notificationPosted = true,
        )
        assertTrue(formatSurvivalHubSubtitle(allDone, coldPassed, compact = false).contains("上滑冷启自测通过"))
        assertTrue(formatSurvivalHubSubtitle(allDone, coldPassed, compact = true).contains("上滑冷启自测通过"))
        assertEquals(30L, wakeSelfTestConfiguredDelaySeconds(coldPassed))
        assertEquals("30 秒", formatWakeSelfTestDurationLabel(30L))
        assertEquals("90 秒", formatWakeSelfTestDurationLabel(90L))
        assertEquals("2 分钟", formatWakeSelfTestDurationLabel(120L))
        assertEquals("3 分钟", formatWakeSelfTestDurationLabel(180L))

        val scheduled30s = WakeSelfTestRecord(
            generationId = 2L,
            status = WakeSelfTestStatus.SCHEDULED,
            scheduledAtEpochMs = 1_000L,
            targetTriggerAtEpochMs = 31_000L,
            scheduledProcessSessionId = "s2",
        )
        assertTrue(formatSurvivalHubSubtitle(allDone, scheduled30s, compact = false).contains("30 秒唤醒自测等待中"))
        val legacyScheduled120s = scheduled30s.copy(targetTriggerAtEpochMs = 121_000L)
        assertTrue(formatSurvivalHubSubtitle(allDone, legacyScheduled120s, compact = false).contains("2 分钟唤醒自测等待中"))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals += key
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                staged.forEach { (k, v) -> data[k] = v }
            }
        }
    }
}
