package io.github.oinzc.flamecontractor.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestManager
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestRecord
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestStatus
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameGroupedSection
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameRowAvatar
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameSubpageScaffold
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.FlameTopPillButton
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.components.resolveFlameToneColors
import io.github.oinzc.flamecontractor.ui.setup.SetupChecklistItem
import io.github.oinzc.flamecontractor.ui.setup.SetupItemId
import io.github.oinzc.flamecontractor.ui.setup.SetupItemImportance
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessBuilder
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import java.util.Locale
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSurvivalPage(
    uiState: SettingsUiState,
    onOpenSurvivalAction: (SurvivalCheckId) -> Unit,
    onOpenBackgroundPopupSettings: () -> Unit,
    onOpenOemPowerSettings: () -> Unit,
    onAutostartConfirmedChanged: (Boolean) -> Unit,
    onRefreshSurvivalChecks: () -> Unit,
    onStartWakeSelfTest: () -> Unit = {},
    onCancelWakeSelfTest: () -> Unit = {},
    onReconcileWakeSelfTest: () -> Unit = {},
    onOpenLogin: () -> Unit,
    onOpenTargets: () -> Unit,
    onStartOnboardingWizard: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSplitPane: Boolean = false,
) {
    val palette = FlameThemeTokens.palette
    val reducedMotion = rememberReducedMotion()
    val readiness = SetupReadinessBuilder.build(
        survivalSnapshot = uiState.survivalSnapshot,
        accountStatus = uiState.accountStatus,
        enabledTargetCount = uiState.enabledTargetCount,
    )

    val summaryTone = when {
        readiness.allCompleted -> FlameTone.HEALTHY
        !readiness.allRequiredCompleted -> FlameTone.WARNING
        else -> FlameTone.NEUTRAL
    }
    val summaryToneColors = resolveFlameToneColors(summaryTone)
    val targetProgress = if (readiness.totalCount > 0) {
        readiness.completedCount.toFloat() / readiness.totalCount.toFloat()
    } else {
        0f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress.coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 200,
            easing = FlameMotionSpec.easeOut,
        ),
        label = "setup_readiness_progress",
    )

    val systemItems = readiness.systemItems
    val workflowItems = readiness.workflowItems
    val systemCompleted = systemItems.count { it.completed }
    val workflowCompleted = workflowItems.count { it.completed }

    val needsBgPopupOnly = readiness.overlayAutoReturnAllowed && !readiness.backgroundPopupAllowed

    val triggerPrimaryAction: (SetupItemId) -> Unit = { id ->
        when (id) {
            SetupItemId.NOTIFICATIONS -> onOpenSurvivalAction(SurvivalCheckId.NOTIFICATIONS)
            SetupItemId.AUTO_RETURN_OVERLAY -> if (needsBgPopupOnly) {
                onOpenBackgroundPopupSettings()
            } else {
                onOpenSurvivalAction(SurvivalCheckId.OVERLAY_AUTO_RETURN)
            }
            SetupItemId.BATTERY_OPTIMIZATION -> onOpenSurvivalAction(SurvivalCheckId.BATTERY_OPTIMIZATION)
            SetupItemId.EXACT_ALARM -> onOpenSurvivalAction(SurvivalCheckId.EXACT_ALARM)
            SetupItemId.OEM_BACKGROUND_AUTOSTART -> onOpenSurvivalAction(SurvivalCheckId.OEM_BACKGROUND_AUTOSTART)
            SetupItemId.DOUYIN_LOGIN -> onOpenLogin()
            SetupItemId.SELECT_TARGETS -> onOpenTargets()
        }
    }

    val triggerSecondaryAction: (SetupItemId) -> (() -> Unit)? = { id ->
        when (id) {
            SetupItemId.AUTO_RETURN_OVERLAY -> if (needsBgPopupOnly) {
                { onOpenSurvivalAction(SurvivalCheckId.OVERLAY_AUTO_RETURN) }
            } else {
                onOpenBackgroundPopupSettings
            }
            SetupItemId.OEM_BACKGROUND_AUTOSTART -> onOpenOemPowerSettings
            else -> null
        }
    }

    FlameSubpageScaffold(
        title = SettingsSection.SURVIVAL.title,
        onBack = onBack,
        modifier = modifier,
        embeddedInSplitPane = embeddedInSplitPane,
        trailingAction = {
            FlameTopPillButton(
                text = "刷新",
                leadingIcon = Icons.Outlined.Refresh,
                onClick = onRefreshSurvivalChecks,
            )
        },
    ) { innerPadding ->
        SettingsPageScrollColumn(
            contentPadding = innerPadding,
            fullWidthInPane = embeddedInSplitPane,
        ) {
            // 1. 顶部整体完成度摘要卡
            FlameCard(contentPadding = PaddingValues(15.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "配置完成总览",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.ink,
                            )
                            FlameMiniTag(
                                text = readiness.vendorFamily.displayName,
                                tone = FlameTone.NEUTRAL,
                            )
                        }
                        Text(
                            text = if (readiness.allCompleted) {
                                "当前设备（${readiness.manufacturer}）全部 ${readiness.totalCount} 项系统权限与续火准备已就绪。"
                            } else {
                                val remaining = readiness.totalCount - readiness.completedCount
                                val nextTitle = readiness.nextPendingItem?.title
                                if (nextTitle != null) {
                                    "当前设备：${readiness.manufacturer} · 还有 $remaining 项未完成，建议优先处理「$nextTitle」"
                                } else {
                                    "当前设备：${readiness.manufacturer} · 还有 $remaining 项待核对"
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                    FlameStatusPill(
                        text = "${readiness.completedCount}/${readiness.totalCount} 完成",
                        tone = summaryTone,
                    )
                }

                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .height(7.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = summaryToneColors.fg,
                    trackColor = palette.surfaceSubtle,
                    strokeCap = StrokeCap.Round,
                )

                if (!readiness.allCompleted) {
                    val remaining = (readiness.totalCount - readiness.completedCount).coerceAtLeast(1)
                    val guideButtonText = if (readiness.allRequiredCompleted) {
                        "完善推荐设置（还差 $remaining 项）"
                    } else {
                        "继续未完成引导（还差 $remaining 项）"
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SettingsPrimaryButton(
                            text = guideButtonText,
                            leadingIcon = Icons.Outlined.PlayCircleOutline,
                            onClick = onStartOnboardingWizard,
                        )
                    }
                }

                if (readiness.checkedAtEpochMs > 0L) {
                    Text(
                        text = "最近检测：${formatSettingsEpochMs(readiness.checkedAtEpochMs)}（返回前台自动刷新）",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            // 2. 上滑清后台唤醒自测（30 秒真机验活，紧跟总览卡，手机/平板首屏即可见）
            WakeSelfTestSection(
                record = uiState.wakeSelfTestRecord,
                isBusy = uiState.isWakeSelfTestBusy,
                actionError = uiState.wakeSelfTestError,
                isXiaomi = readiness.vendorFamily == OemVendorFamily.XIAOMI,
                onStartTest = onStartWakeSelfTest,
                onCancelTest = onCancelWakeSelfTest,
                onReconcile = onReconcileWakeSelfTest,
                onOpenOemPowerSettings = onOpenOemPowerSettings,
                onOpenNotificationSettings = { onOpenSurvivalAction(SurvivalCheckId.NOTIFICATIONS) },
                onOpenExactAlarmSettings = { onOpenSurvivalAction(SurvivalCheckId.EXACT_ALARM) },
            )

            // 3. 系统权限与自动回跳清单（5 项）
            FlameGroupedSection(
                title = "系统权限与自动回跳（$systemCompleted/${systemItems.size}）",
            ) {
                systemItems.forEachIndexed { index, item ->
                    SetupChecklistItemRow(
                        item = item,
                        showDivider = index < systemItems.lastIndex,
                        alwaysShowHint = item.id == SetupItemId.OEM_BACKGROUND_AUTOSTART &&
                            readiness.vendorFamily == OemVendorFamily.XIAOMI,
                        onPrimaryAction = { triggerPrimaryAction(item.id) },
                        onSecondaryAction = item.secondaryActionLabel?.let { triggerSecondaryAction(item.id) },
                        onManualConfirmChanged = if (item.needsManualConfirmation) {
                            onAutostartConfirmedChanged
                        } else {
                            null
                        },
                    )
                }
            }

            // 4. 账号与续火业务就绪清单（2 项）
            FlameGroupedSection(
                title = "账号与续火就绪（$workflowCompleted/${workflowItems.size}）",
            ) {
                workflowItems.forEachIndexed { index, item ->
                    SetupChecklistItemRow(
                        item = item,
                        showDivider = index < workflowItems.lastIndex,
                        onPrimaryAction = { triggerPrimaryAction(item.id) },
                        onSecondaryAction = null,
                        onManualConfirmChanged = null,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WakeSelfTestSection(
    record: WakeSelfTestRecord?,
    isBusy: Boolean,
    actionError: String?,
    isXiaomi: Boolean,
    onStartTest: () -> Unit,
    onCancelTest: () -> Unit,
    onReconcile: () -> Unit,
    onOpenOemPowerSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val lifecycleOwner = LocalLifecycleOwner.current
    val status = record?.status
    var nowMs by remember(record?.generationId, status, record?.receiverArrivedAtEpochMs) {
        mutableLongStateOf(System.currentTimeMillis())
    }

    LaunchedEffect(lifecycleOwner, record?.generationId, status, record?.receiverArrivedAtEpochMs) {
        val activeRecord = record ?: return@LaunchedEffect
        if (activeRecord.status != WakeSelfTestStatus.SCHEDULED) return@LaunchedEffect
        val deadlineMs = wakeSelfTestReconcileDeadlineMs(activeRecord)
        var lastReconcileAttemptMs = 0L
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val current = System.currentTimeMillis()
                nowMs = current
                if (current > deadlineMs && current - lastReconcileAttemptMs >= WAKE_SELF_TEST_RECONCILE_RETRY_MS) {
                    lastReconcileAttemptMs = current
                    onReconcile()
                }
                delay(1_000L)
            }
        }
    }

    val configuredDelaySec = record?.let(::wakeSelfTestConfiguredDelaySeconds)
        ?: WakeSelfTestManager.DEFAULT_DELAY_SECONDS
    val configuredDelayLabel = formatWakeSelfTestDurationLabel(configuredDelaySec)
    val missedAlarmWaitLabel = formatWakeSelfTestDurationLabel(
        configuredDelaySec + WakeSelfTestManager.UNRECEIVED_GRACE_MS / 1_000L,
    )

    val (pillLabel, pillTone) = when (status) {
        null -> "未验证" to FlameTone.NEUTRAL
        WakeSelfTestStatus.SCHEDULED -> "等待触发" to FlameTone.WARNING
        WakeSelfTestStatus.PASSED_COLD_START -> "冷启动通过" to FlameTone.HEALTHY
        WakeSelfTestStatus.PASSED_WARM_PROCESS -> "温进程通过" to FlameTone.NEUTRAL
        WakeSelfTestStatus.FAILED_FORCE_STOPPED -> "被系统强停" to FlameTone.DANGER
        WakeSelfTestStatus.FAILED_NOT_TRIGGERED -> "未按时唤醒" to FlameTone.WARNING
        WakeSelfTestStatus.FAILED_FGS_DENIED -> "服务提权受限" to FlameTone.DANGER
        WakeSelfTestStatus.FAILED_HANDOFF_INCOMPLETE -> "服务交接超时" to FlameTone.WARNING
        WakeSelfTestStatus.FAILED_ALARM_DENIED -> "闹钟权限受限" to FlameTone.WARNING
        WakeSelfTestStatus.INVALIDATED_ENV_CHANGE -> "环境变更作废" to FlameTone.NEUTRAL
        WakeSelfTestStatus.CANCELLED -> "已取消" to FlameTone.NEUTRAL
    }

    val defaultDelayLabel = formatWakeSelfTestDurationLabel(WakeSelfTestManager.DEFAULT_DELAY_SECONDS)
    val activeTitleDelayLabel = if (status == WakeSelfTestStatus.SCHEDULED) {
        configuredDelayLabel
    } else {
        defaultDelayLabel
    }

    FlameGroupedSection(
        title = "上滑清后台唤醒自测（$activeTitleDelayLabel）",
        trailingHeader = {
            FlameStatusPill(
                text = pillLabel,
                tone = pillTone,
                showDot = status == WakeSelfTestStatus.SCHEDULED,
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "复用与每日自动续火完全一致的系统闹钟与服务交接链路，${activeTitleDelayLabel}后仅弹出一条测试通知，绝不向任何好友发送消息。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )

            actionError?.let { err ->
                SettingsFeedbackBanner(message = err, tone = FlameTone.DANGER)
            }

            if (record != null) {
                Surface(
                    color = palette.surfaceSubtle,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, palette.hairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        when (record.status) {
                            WakeSelfTestStatus.SCHEDULED -> {
                                val arrivedAt = record.receiverArrivedAtEpochMs
                                if (arrivedAt != null) {
                                    Text(
                                        text = "已收到闹钟入口，等待后台服务完成确认…",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                    )
                                    Text(
                                        text = "闹钟广播已到达（${formatSettingsEpochMs(arrivedAt)}），若超过 2 分钟仍未完成确认，本页将自动归因为服务交接超时。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.inkSecondary,
                                    )
                                } else {
                                    val remainingSec = ((record.targetTriggerAtEpochMs - nowMs).coerceAtLeast(0L) + 999L) / 1_000L
                                    val countdown = if (remainingSec > 0L) {
                                        String.format(Locale.ROOT, "%02d:%02d", remainingSec / 60L, remainingSec % 60L)
                                    } else {
                                        "00:00（等待确认…）"
                                    }
                                    Text(
                                        text = "目标唤醒：${formatSettingsEpochMs(record.targetTriggerAtEpochMs)} · 剩余 $countdown",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.ink,
                                    )
                                    Text(
                                        text = "现在请直接按平时习惯上滑清掉本应用卡片并锁屏（期间请勿提前重新打开本应用），到点后观察是否收到测试通知；若超出 $missedAlarmWaitLabel 未收到，重新打开本页即可查看归因。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.inkSecondary,
                                    )
                                }
                            }

                            WakeSelfTestStatus.PASSED_COLD_START -> {
                                val promotedAt = record.servicePromotedAtEpochMs ?: record.targetTriggerAtEpochMs
                                Text(
                                    text = "本次划卡后的冷启动唤醒实测通过（${formatSettingsEpochMs(promotedAt)}）",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "系统在进程重启后成功拉起定时闹钟与执行服务。${configuredDelayLabel}验证通过不代表可替代整晚长锁屏，首次跨夜自动续火后可再复核一次记录。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.PASSED_WARM_PROCESS -> {
                                val promotedAt = record.servicePromotedAtEpochMs ?: record.targetTriggerAtEpochMs
                                Text(
                                    text = "本次闹钟唤醒成功，但进程未退出（${formatSettingsEpochMs(promotedAt)}）",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "当前结果仅说明温进程状态触发正常；如需确认划卡杀进程后也能唤醒，请重新自测并彻底上滑清掉最近任务卡片。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.FAILED_FORCE_STOPPED -> {
                                Text(
                                    text = "检测到上次退出被系统标记为「强行停止」",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "当前系统将上滑或清理行为视为强行停止应用，并撤销了已预约的定时闹钟，纯应用代码无法自主解除。请核对厂商独立「省电策略 = 无限制」、关闭锁屏清理内存；若本机固件始终如此，可在最近任务加锁或改用 Windows / Docker 端运行。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.FAILED_FGS_DENIED -> {
                                Text(
                                    text = "已收到闹钟入口，但后台执行服务提权被系统拒绝",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "请核对下方「电池优化白名单」与厂商独立「省电策略 = 无限制」，完成后可重新自测。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.FAILED_HANDOFF_INCOMPLETE -> {
                                Text(
                                    text = "已收到闹钟入口，但后台执行服务未在规定时间内完成交接",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "系统已触发定时广播，但服务启动或确认超时（未记录到明确提权拒绝）。建议核对「电池优化白名单」与厂商独立「省电策略 = 无限制」，完成后重新发起 30 秒自测。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.FAILED_ALARM_DENIED -> {
                                Text(
                                    text = "系统拒绝注册精确闹钟",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "请前往系统设置确认已允许「闹钟和提醒」权限后再试。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.FAILED_NOT_TRIGGERED -> {
                                Text(
                                    text = "超过约定时间仍未收到唤醒入口（原因未确认）",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "建议核对厂商自启动、独立省电策略「无限制」及锁屏清理/夜间省电设置；如需协助排查，可前往「诊断与定位器」导出脱敏诊断包反馈。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.INVALIDATED_ENV_CHANGE -> {
                                Text(
                                    text = "期间发生重启、改时或应用升级，上次自测已作废",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.ink,
                                )
                                Text(
                                    text = "直接点击下方按钮重新发起一次 30 秒自测即可。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }

                            WakeSelfTestStatus.CANCELLED -> {
                                Text(
                                    text = "已取消上次唤醒自测",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }
                        }

                        if ((status == WakeSelfTestStatus.PASSED_COLD_START ||
                                status == WakeSelfTestStatus.PASSED_WARM_PROCESS) &&
                            record.notificationPosted == false
                        ) {
                            Text(
                                text = "提醒：唤醒链路已成功，但测试通知未能发出，请检查系统通知权限与通知通道是否开启。",
                                style = MaterialTheme.typography.labelSmall,
                                color = resolveFlameToneColors(FlameTone.WARNING).fg,
                            )
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (status == WakeSelfTestStatus.SCHEDULED) {
                    SettingsSecondaryButton(
                        text = if (isBusy) "正在取消…" else "取消自测",
                        enabled = !isBusy,
                        onClick = onCancelTest,
                    )
                } else {
                    SettingsPrimaryButton(
                        text = when {
                            isBusy -> "正在预约…"
                            record == null -> "开始 30 秒上滑自测"
                            else -> "重新自测（30 秒）"
                        },
                        leadingIcon = Icons.Outlined.Alarm,
                        loading = isBusy,
                        enabled = !isBusy,
                        onClick = onStartTest,
                    )
                }

                if (isXiaomi && status in setOf(
                        WakeSelfTestStatus.FAILED_FORCE_STOPPED,
                        WakeSelfTestStatus.FAILED_NOT_TRIGGERED,
                        WakeSelfTestStatus.FAILED_FGS_DENIED,
                        WakeSelfTestStatus.FAILED_HANDOFF_INCOMPLETE,
                    )
                ) {
                    SettingsSecondaryButton(
                        text = "核对小米省电策略",
                        onClick = onOpenOemPowerSettings,
                    )
                }

                if (status == WakeSelfTestStatus.FAILED_ALARM_DENIED) {
                    SettingsSecondaryButton(
                        text = "查看精确闹钟权限",
                        onClick = onOpenExactAlarmSettings,
                    )
                }

                if ((status == WakeSelfTestStatus.PASSED_COLD_START ||
                        status == WakeSelfTestStatus.PASSED_WARM_PROCESS) &&
                    record?.notificationPosted == false
                ) {
                    SettingsSecondaryButton(
                        text = "核对通知设置",
                        onClick = onOpenNotificationSettings,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupChecklistItemRow(
    item: SetupChecklistItem,
    showDivider: Boolean,
    alwaysShowHint: Boolean = false,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: (() -> Unit)?,
    onManualConfirmChanged: ((Boolean) -> Unit)?,
) {
    val palette = FlameThemeTokens.palette
    val itemTone = when {
        item.completed -> FlameTone.HEALTHY
        item.importance == SetupItemImportance.REQUIRED -> FlameTone.WARNING
        else -> FlameTone.NEUTRAL
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlameRowAvatar(tone = itemTone) {
                Icon(
                    imageVector = if (item.completed) {
                        Icons.Outlined.CheckCircle
                    } else {
                        Icons.Outlined.WarningAmber
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.ink,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlameMiniTag(
                        text = if (item.importance == SetupItemImportance.REQUIRED) "必选" else "推荐",
                        tone = if (item.importance == SetupItemImportance.REQUIRED && !item.completed) {
                            FlameTone.WARNING
                        } else {
                            FlameTone.NEUTRAL
                        },
                    )
                }
            }
            FlameStatusPill(
                text = item.statusLabel,
                tone = itemTone,
                showDot = false,
            )
        }

        Text(
            text = "为什么需要：${item.whyNeeded}",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )

        if (!item.completed || alwaysShowHint) {
            Text(
                text = item.howToHint,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkTertiary,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!item.completed) {
                SettingsPrimaryButton(
                    text = item.primaryActionLabel,
                    onClick = onPrimaryAction,
                )
            } else {
                SettingsSecondaryButton(
                    text = item.primaryActionLabel,
                    onClick = onPrimaryAction,
                )
            }

            if (item.secondaryActionLabel != null && onSecondaryAction != null) {
                SettingsSecondaryButton(
                    text = item.secondaryActionLabel,
                    onClick = onSecondaryAction,
                )
            }
        }

        if (item.needsManualConfirmation && onManualConfirmChanged != null && !item.confirmCheckboxLabel.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onManualConfirmChanged(!item.completed) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Checkbox(
                    checked = item.completed,
                    onCheckedChange = onManualConfirmChanged,
                    colors = CheckboxDefaults.colors(
                        checkedColor = palette.monoCtaContainer,
                        checkmarkColor = palette.monoCtaContent,
                        uncheckedColor = palette.hairlineStrong,
                    ),
                )
                Text(
                    text = item.confirmCheckboxLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.ink,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (showDivider) {
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 14.dp),
            thickness = 1.dp,
            color = palette.hairline,
        )
    }
}

private const val WAKE_SELF_TEST_RECONCILE_RETRY_MS = 5_000L

internal fun wakeSelfTestReconcileDeadlineMs(record: WakeSelfTestRecord): Long =
    record.receiverArrivedAtEpochMs?.let { it + WakeSelfTestManager.HANDOFF_GRACE_MS }
        ?: (record.targetTriggerAtEpochMs + WakeSelfTestManager.UNRECEIVED_GRACE_MS)

internal fun wakeSelfTestConfiguredDelaySeconds(record: WakeSelfTestRecord): Long =
    ((record.targetTriggerAtEpochMs - record.scheduledAtEpochMs).coerceAtLeast(1_000L) + 999L) / 1_000L

internal fun formatWakeSelfTestDurationLabel(seconds: Long): String {
    val safeSec = seconds.coerceAtLeast(1L)
    return if (safeSec >= 60L && safeSec % 60L == 0L) {
        "${safeSec / 60L} 分钟"
    } else {
        "$safeSec 秒"
    }
}
