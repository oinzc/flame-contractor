package io.github.oinzc.flamecontractor.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.ImportExport
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.BuildConfig
import io.github.oinzc.flamecontractor.core.support.ProjectLinks
import io.github.oinzc.flamecontractor.core.theme.ThemePreference
import io.github.oinzc.flamecontractor.core.theme.UiDisplayMode
import io.github.oinzc.flamecontractor.core.update.AppUpdateStatus
import io.github.oinzc.flamecontractor.core.update.AppUpdateUiState
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestRecord
import io.github.oinzc.flamecontractor.scheduler.WakeSelfTestStatus
import io.github.oinzc.flamecontractor.ui.components.FlameAlertStrip
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameGroupedSection
import io.github.oinzc.flamecontractor.ui.components.FlameListRow
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameRowAvatar
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameSubpageScaffold
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.LocalFlameChromeHandlesGlobalNav
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessBuilder
import io.github.oinzc.flamecontractor.ui.setup.SetupReadinessSnapshot
import io.github.oinzc.flamecontractor.ui.shell.SettingsSection
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.update.formatPrefixedVersion

@Composable
internal fun SettingsHubScreen(
    uiState: SettingsUiState,
    themePreference: ThemePreference,
    onSelectSection: (SettingsSection) -> Unit,
    onStartOnboardingWizard: () -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    updateUiState: AppUpdateUiState? = null,
    onOpenUpdateDialog: () -> Unit = {},
    onSwitchToStandardMode: () -> Unit = {},
    unreadFeedbackCount: Int = 0,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val palette = FlameThemeTokens.palette
    val statusTone = settingsAccountStatusTone(uiState.accountStatus)
    val statusLabel = settingsAccountStatusLabel(uiState.accountStatus)
    val chromeHandlesGlobalNav = LocalFlameChromeHandlesGlobalNav.current

    FlameSubpageScaffold(
        title = "设置与维护",
        onBack = onBack,
        modifier = modifier,
        embeddedInSplitPane = false,
        trailingAction = {
            if (uiState.accountDisplayName.isNotBlank()) {
                Text(
                    text = uiState.accountDisplayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 88.dp),
                )
            }
            FlameStatusPill(
                text = statusLabel,
                tone = statusTone,
            )
        },
    ) { innerPadding ->
        SettingsPageScrollColumn(contentPadding = innerPadding) {
            if (uiState.accountStatus == AccountStatus.DOM_BROKEN) {
                FlameAlertStrip(
                    title = "页面结构异常（DOM_BROKEN）",
                    subtitle = "自动续火已暂停，建议运行只读结构体检或保存定位器覆写",
                    tone = FlameTone.DANGER,
                    actionLabel = "去诊断",
                    icon = Icons.Outlined.WarningAmber,
                    onClick = { onSelectSection(SettingsSection.DIAGNOSTICS) },
                )
            }

            // 0. 上手与配置状态（集中展示全部权限与业务就绪完成度）
            val readiness = SetupReadinessBuilder.build(
                survivalSnapshot = uiState.survivalSnapshot,
                accountStatus = uiState.accountStatus,
                enabledTargetCount = uiState.enabledTargetCount,
            )
            val readinessTone = when {
                readiness.allCompleted -> FlameTone.HEALTHY
                !readiness.allRequiredCompleted -> FlameTone.WARNING
                else -> FlameTone.NEUTRAL
            }
            val readinessSummary = formatSurvivalHubSubtitle(
                readiness = readiness,
                wakeSelfTestRecord = uiState.wakeSelfTestRecord,
                compact = false,
            )
            val onboardingEntry = formatOnboardingEntryCopy(readiness)

            FlameGroupedSection(title = "上手与配置状态") {
                FlameListRow(
                    title = SettingsSection.SURVIVAL.title,
                    subtitle = readinessSummary,
                    leading = {
                        FlameRowAvatar(tone = readinessTone) {
                            Icon(
                                imageVector = if (readiness.allCompleted) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.Security
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FlameStatusPill(
                                text = "${readiness.completedCount}/${readiness.totalCount} 完成",
                                tone = readinessTone,
                                showDot = false,
                            )
                            HubChevron()
                        }
                    },
                    showDivider = onboardingEntry != null,
                    onClick = { onSelectSection(SettingsSection.SURVIVAL) },
                )

                if (onboardingEntry != null) {
                    FlameListRow(
                        title = onboardingEntry.title,
                        subtitle = onboardingEntry.subtitle,
                        leading = {
                            FlameRowAvatar(tone = FlameTone.EMBER) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayCircleOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        trailing = { HubChevron() },
                        showDivider = false,
                        onClick = {
                            haptics.performFlameLightTick()
                            onStartOnboardingWizard()
                        },
                    )
                }
            }

            // 快捷醒目入口：问题反馈与建议（紧跟上手清单，首屏可见）
            ProminentFeedbackHubCard(
                unreadFeedbackCount = unreadFeedbackCount,
                onClick = {
                    haptics.performFlameLightTick()
                    onSelectSection(SettingsSection.ABOUT)
                },
            )

            // 1. 个性化
            val appearanceSummary =
                "${themeModeLabel(themePreference.mode)} · ${themePreference.heatmapPalette.displayName} · ${themePreference.homeHeatmapStyle.shortLabel}"

            FlameGroupedSection(title = "个性化") {
                FlameListRow(
                    title = SettingsSection.APPEARANCE.title,
                    subtitle = appearanceSummary,
                    leading = {
                        FlameRowAvatar(tone = FlameTone.NEUTRAL) {
                            Icon(
                                imageVector = Icons.Outlined.Palette,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { HubChevron() },
                    showDivider = true,
                    onClick = { onSelectSection(SettingsSection.APPEARANCE) },
                )

                FlameListRow(
                    title = SettingsSection.WIDGETS.title,
                    subtitle = "5 款多尺寸桌面卡片 · 独立外观 · 一键添加到桌面",
                    titleTag = { FlameMiniTag(text = "5 款", tone = FlameTone.EMBER) },
                    leading = {
                        FlameRowAvatar(tone = FlameTone.EMBER) {
                            Icon(
                                imageVector = Icons.Outlined.Widgets,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { HubChevron() },
                    showDivider = false,
                    onClick = { onSelectSection(SettingsSection.WIDGETS) },
                )
            }

            // 2. 自动执行
            val scheduleSummary = buildString {
                if (!uiState.enabledInput) {
                    append("每日调度已暂停")
                } else {
                    val fixed = uiState.sendTimeHhmmInput.trim()
                    if (fixed.isNotEmpty()) {
                        append("每日 $fixed 固定发送")
                    } else {
                        append("每日 ${uiState.sendWindowStartInput}–${uiState.sendWindowEndInput}")
                    }
                    if (uiState.skipScheduledOfficialLitInput) {
                        append(" · 跳过已亮")
                    }
                }
                append(" · ")
                if (uiState.autoScanEnabledInput) {
                    val hours = uiState.autoScanIntervalHoursInput.trim().ifEmpty { "24" }
                    append("每 ${hours}h 扫描")
                } else {
                    append("自动扫描已关")
                }
            }
            val hasScheduleDraft = uiState.hasUnsavedScheduleChanges || uiState.hasUnsavedAutoScanChanges

            val survival = uiState.survivalSnapshot
            val notifSummary = buildString {
                append(if (survival.notificationsGranted) "本机通知已授权" else "本机通知未授权")
                append(" · ")
                append(if (uiState.barkConfigured) "Bark 已配置" else "Bark 未配置")
            }
            val notifTone = when {
                !survival.notificationsGranted -> FlameTone.WARNING
                uiState.barkConfigured -> FlameTone.HEALTHY
                else -> FlameTone.NEUTRAL
            }

            FlameGroupedSection(title = "自动执行") {
                FlameListRow(
                    title = SettingsSection.SCHEDULE.title,
                    subtitle = scheduleSummary,
                    titleTag = if (hasScheduleDraft) {
                        { FlameMiniTag(text = "未保存", tone = FlameTone.WARNING) }
                    } else {
                        null
                    },
                    leading = {
                        FlameRowAvatar(
                            tone = if (uiState.enabledInput) FlameTone.HEALTHY else FlameTone.NEUTRAL,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { HubChevron() },
                    showDivider = true,
                    onClick = { onSelectSection(SettingsSection.SCHEDULE) },
                )

                FlameListRow(
                    title = SettingsSection.NOTIFICATIONS.title,
                    subtitle = notifSummary,
                    leading = {
                        FlameRowAvatar(tone = notifTone) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { HubChevron() },
                    showDivider = false,
                    onClick = { onSelectSection(SettingsSection.NOTIFICATIONS) },
                )
            }

            // 3. 数据与高级维护
            val backupSummary = uiState.lastBackupImportReport?.let { report ->
                "最近已导入 ${report.sourceAccountName} · JSON 脱敏互迁"
            } ?: "JSON 脱敏导出与跨端无损迁移"

            val probe = uiState.latestProbeReport
            val diagnosticsTone = when {
                uiState.accountStatus == AccountStatus.DOM_BROKEN -> FlameTone.DANGER
                probe != null && !probe.coreSkeletonOk -> FlameTone.WARNING
                else -> FlameTone.NEUTRAL
            }
            val diagnosticsSummary = buildString {
                append("摘要 ")
                append(uiState.selectorDigest.ifEmpty { "加载中" })
                append(" · ")
                append(if (uiState.hasSelectorOverrides) "已覆写" else "默认基线")
                append(" · ")
                append(
                    when {
                        uiState.isProbeRunning -> "体检中"
                        probe == null -> "未体检"
                        probe.coreSkeletonOk -> "体检正常"
                        else -> "体检异常"
                    },
                )
            }

            FlameGroupedSection(title = "数据与高级维护") {
                FlameListRow(
                    title = SettingsSection.BACKUP.title,
                    subtitle = backupSummary,
                    leading = {
                        FlameRowAvatar(tone = FlameTone.NEUTRAL) {
                            Icon(
                                imageVector = Icons.Outlined.ImportExport,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { HubChevron() },
                    showDivider = true,
                    onClick = { onSelectSection(SettingsSection.BACKUP) },
                )

                FlameListRow(
                    title = SettingsSection.DIAGNOSTICS.title,
                    subtitle = diagnosticsSummary,
                    leading = {
                        FlameRowAvatar(tone = diagnosticsTone) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { HubChevron() },
                    showDivider = false,
                    onClick = { onSelectSection(SettingsSection.DIAGNOSTICS) },
                )
            }

            // 4. 关于与开源源码
            val versionTag = ProjectLinks.formatVersionLabel(BuildConfig.VERSION_NAME, versionCode = 0)
            val hasAvailableUpdate = updateUiState?.hasAvailableUpdate == true
            val updateRowSubtitle = when (val updateStatus = updateUiState?.status) {
                is AppUpdateStatus.UpdateAvailable ->
                    "发现新版本 ${formatPrefixedVersion(updateStatus.release.versionName)}"

                is AppUpdateStatus.Downloading -> {
                    val v = formatPrefixedVersion(updateStatus.release.versionName)
                    val pct = updateStatus.progressPercent?.coerceIn(0, 100)
                    if (pct != null) "正在下载 $v · $pct%" else "正在下载 $v…"
                }

                is AppUpdateStatus.Verifying ->
                    "正在校验 ${formatPrefixedVersion(updateStatus.release.versionName)} 安装包…"

                is AppUpdateStatus.ReadyToInstall ->
                    "发现新版本 ${formatPrefixedVersion(updateStatus.release.versionName)} · 已就绪待安装"

                AppUpdateStatus.Checking -> "正在检查更新…"
                AppUpdateStatus.UpToDate -> "当前版本 $versionTag · 已是最新版本"
                else -> "当前版本 $versionTag"
            }
            FlameGroupedSection(title = "版本与开源") {
                FlameListRow(
                    title = SettingsSection.UPDATES.title,
                    subtitle = updateRowSubtitle,
                    leading = {
                        FlameRowAvatar(
                            tone = if (hasAvailableUpdate) FlameTone.EMBER else FlameTone.NEUTRAL,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.SystemUpdate,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (hasAvailableUpdate) {
                                FlameStatusPill(
                                    text = "可更新",
                                    tone = FlameTone.EMBER,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable {
                                            haptics.performFlameLightTick()
                                            onOpenUpdateDialog()
                                        },
                                )
                            }
                            HubChevron()
                        }
                    },
                    showDivider = true,
                    onClick = {
                        haptics.performFlameLightTick()
                        onSelectSection(SettingsSection.UPDATES)
                    },
                )

                FlameListRow(
                    title = "GitHub 项目源码",
                    subtitle = "${ProjectLinks.REPO_DISPLAY_PATH} · $versionTag",
                    leading = {
                        FlameRowAvatar(tone = FlameTone.NEUTRAL) {
                            Icon(
                                imageVector = Icons.Outlined.Code,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    trailing = { ExternalLinkTrailingIcon() },
                    showDivider = false,
                    onClick = {
                        haptics.performFlameLightTick()
                        openExternalUrlOrCopyToast(context, ProjectLinks.REPO_URL)
                    },
                )
            }
        }
    }
}

@Composable
private fun ProminentFeedbackHubCard(
    unreadFeedbackCount: Int = 0,
    onClick: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    FlameCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        containerColor = palette.surface,
        borderColor = palette.emberBorder,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 13.dp),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FlameRowAvatar(tone = FlameTone.EMBER) {
                Icon(
                    imageVector = Icons.Outlined.Feedback,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "问题反馈与建议",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    FlameMiniTag(
                        text = if (unreadFeedbackCount > 0) "$unreadFeedbackCount 条新回复" else "可传截图",
                        tone = FlameTone.EMBER,
                    )
                }
                Text(
                    text = if (unreadFeedbackCount > 0) {
                        "开发者回复了你的反馈，点击查看对话并继续追评"
                    } else {
                        "支持传截图 · 查看作者回复 · 遇到问题或有建议随时告诉我"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = palette.emberContainer,
                contentColor = palette.ember,
                border = BorderStroke(1.dp, palette.emberBorder),
            ) {
                Text(
                    text = "去反馈",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
internal fun SettingsMasterDirectoryPane(
    uiState: SettingsUiState,
    themePreference: ThemePreference,
    selectedSection: SettingsSection,
    onSelectSection: (SettingsSection) -> Unit,
    onStartOnboardingWizard: () -> Unit,
    updateUiState: AppUpdateUiState? = null,
    onOpenUpdateDialog: () -> Unit = {},
    onSwitchToStandardMode: () -> Unit = {},
    unreadFeedbackCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val scrollState = rememberScrollState()

    val readiness = SetupReadinessBuilder.build(
        survivalSnapshot = uiState.survivalSnapshot,
        accountStatus = uiState.accountStatus,
        enabledTargetCount = uiState.enabledTargetCount,
    )
    val hasScheduleDraft = uiState.hasUnsavedScheduleChanges || uiState.hasUnsavedAutoScanChanges
    val hasAvailableUpdate = updateUiState?.hasAvailableUpdate == true
    val versionTag = ProjectLinks.formatVersionLabel(BuildConfig.VERSION_NAME, versionCode = 0)

    Column(
        modifier = modifier
            .background(palette.surface)
            .verticalScroll(scrollState)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (uiState.accountStatus == AccountStatus.DOM_BROKEN) {
            Surface(
                onClick = {
                    haptics.performFlameLightTick()
                    onSelectSection(SettingsSection.DIAGNOSTICS)
                },
                shape = RoundedCornerShape(14.dp),
                color = semantics.dangerContainer,
                border = BorderStroke(1.dp, semantics.dangerBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = semantics.danger,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "页面结构异常，点此诊断恢复",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = semantics.onDangerContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        val directoryOnboardingEntry = formatOnboardingEntryCopy(readiness)
        SettingsDirectoryGroupLabel("上手与配置")
        SettingsDirectoryItem(
            title = SettingsSection.SURVIVAL.title,
            subtitle = formatSurvivalHubSubtitle(
                readiness = readiness,
                wakeSelfTestRecord = uiState.wakeSelfTestRecord,
                compact = true,
            ),
            icon = if (readiness.allCompleted) Icons.Outlined.CheckCircle else Icons.Outlined.Security,
            selected = selectedSection == SettingsSection.SURVIVAL,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.SURVIVAL)
            },
        )
        if (directoryOnboardingEntry != null) {
            SettingsDirectoryItem(
                title = directoryOnboardingEntry.compactTitle,
                subtitle = directoryOnboardingEntry.compactSubtitle,
                icon = Icons.Outlined.PlayCircleOutline,
                selected = false,
                onClick = {
                    haptics.performFlameLightTick()
                    onStartOnboardingWizard()
                },
            )
        }

        SettingsDirectoryGroupLabel("个性化与执行")
        SettingsDirectoryItem(
            title = SettingsSection.APPEARANCE.title,
            subtitle = "${themeModeLabel(themePreference.mode)} · ${themePreference.heatmapPalette.displayName} · ${themePreference.homeHeatmapStyle.shortLabel}",
            icon = Icons.Outlined.Palette,
            selected = selectedSection == SettingsSection.APPEARANCE,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.APPEARANCE)
            },
        )
        SettingsDirectoryItem(
            title = SettingsSection.WIDGETS.title,
            subtitle = "5 款多尺寸桌面卡片",
            icon = Icons.Outlined.Widgets,
            selected = selectedSection == SettingsSection.WIDGETS,
            badgeText = "5 款",
            badgeTone = FlameTone.EMBER,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.WIDGETS)
            },
        )
        SettingsDirectoryItem(
            title = SettingsSection.SCHEDULE.title,
            subtitle = if (hasScheduleDraft) "存在未保存修改" else if (uiState.enabledInput) "每日自动调度开启" else "每日调度已暂停",
            icon = Icons.Outlined.Schedule,
            selected = selectedSection == SettingsSection.SCHEDULE,
            badgeText = if (hasScheduleDraft) "未保存" else null,
            badgeTone = FlameTone.WARNING,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.SCHEDULE)
            },
        )
        SettingsDirectoryItem(
            title = SettingsSection.NOTIFICATIONS.title,
            subtitle = if (uiState.barkConfigured) "本机通知 · Bark 已配置" else "本机通知与通道",
            icon = Icons.Outlined.NotificationsActive,
            selected = selectedSection == SettingsSection.NOTIFICATIONS,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.NOTIFICATIONS)
            },
        )

        SettingsDirectoryGroupLabel("数据与维护")
        SettingsDirectoryItem(
            title = SettingsSection.BACKUP.title,
            subtitle = "JSON 脱敏导出与迁移",
            icon = Icons.Outlined.ImportExport,
            selected = selectedSection == SettingsSection.BACKUP,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.BACKUP)
            },
        )
        SettingsDirectoryItem(
            title = SettingsSection.DIAGNOSTICS.title,
            subtitle = if (uiState.hasSelectorOverrides) "已启用定位器覆写" else "网页体检与脱敏日志",
            icon = Icons.Outlined.Tune,
            selected = selectedSection == SettingsSection.DIAGNOSTICS,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.DIAGNOSTICS)
            },
        )

        SettingsDirectoryGroupLabel("反馈与版本")
        SettingsDirectoryItem(
            title = SettingsSection.ABOUT.title,
            subtitle = if (unreadFeedbackCount > 0) "收到 $unreadFeedbackCount 条新回复" else "问题反馈与我的讨论",
            icon = Icons.Outlined.Feedback,
            selected = selectedSection == SettingsSection.ABOUT,
            badgeText = if (unreadFeedbackCount > 0) "$unreadFeedbackCount 新" else "可传截图",
            badgeTone = FlameTone.EMBER,
            onClick = {
                haptics.performFlameLightTick()
                onSelectSection(SettingsSection.ABOUT)
            },
        )
        SettingsDirectoryItem(
            title = SettingsSection.UPDATES.title,
            subtitle = versionTag,
            icon = Icons.Outlined.SystemUpdate,
            selected = selectedSection == SettingsSection.UPDATES,
            badgeText = if (hasAvailableUpdate) "可更新" else null,
            badgeTone = FlameTone.EMBER,
            onClick = {
                haptics.performFlameLightTick()
                if (hasAvailableUpdate && selectedSection == SettingsSection.UPDATES) {
                    onOpenUpdateDialog()
                } else {
                    onSelectSection(SettingsSection.UPDATES)
                }
            },
        )
        SettingsDirectoryItem(
            title = "GitHub 项目源码",
            subtitle = ProjectLinks.REPO_DISPLAY_PATH,
            icon = Icons.Outlined.Code,
            selected = false,
            onClick = {
                haptics.performFlameLightTick()
                openExternalUrlOrCopyToast(context, ProjectLinks.REPO_URL)
            },
        )
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun SettingsDirectoryGroupLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = FlameThemeTokens.palette.inkTertiary,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun SettingsDirectoryItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    badgeText: String? = null,
    badgeTone: FlameTone = FlameTone.NEUTRAL,
) {
    val palette = FlameThemeTokens.palette
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(13.dp),
        color = if (selected) palette.surfaceSubtle else palette.surface,
        border = if (selected) BorderStroke(1.dp, palette.hairlineStrong) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) palette.ink else palette.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) palette.ink else palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (badgeText != null) {
                FlameMiniTag(text = badgeText, tone = badgeTone)
            }
        }
    }
}

@Composable
private fun HubChevron() {
    Icon(
        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        contentDescription = null,
        tint = FlameThemeTokens.palette.inkTertiary,
        modifier = Modifier.size(20.dp),
    )
}

internal data class OnboardingEntryCopy(
    val title: String,
    val subtitle: String,
    val compactTitle: String,
    val compactSubtitle: String,
)

internal fun formatOnboardingEntryCopy(readiness: SetupReadinessSnapshot): OnboardingEntryCopy? {
    if (readiness.allCompleted) return null
    val remaining = (readiness.totalCount - readiness.completedCount).coerceAtLeast(1)
    return if (readiness.allRequiredCompleted) {
        OnboardingEntryCopy(
            title = "完善推荐设置（还差 $remaining 项）",
            subtitle = "必选项均已就绪，点击直接从推荐项继续",
            compactTitle = "完善推荐设置",
            compactSubtitle = "还差 $remaining 项 · 从未完成处继续",
        )
    } else {
        OnboardingEntryCopy(
            title = "继续未完成引导（还差 $remaining 项）",
            subtitle = "跳过已就绪项，直接从未完成步骤继续配置",
            compactTitle = "继续未完成引导",
            compactSubtitle = "还差 $remaining 项 · 从未完成处继续",
        )
    }
}

internal fun formatSurvivalHubSubtitle(
    readiness: SetupReadinessSnapshot,
    wakeSelfTestRecord: WakeSelfTestRecord?,
    compact: Boolean,
): String {
    val selfTestLabel = when (wakeSelfTestRecord?.status) {
        WakeSelfTestStatus.SCHEDULED -> if (compact) {
            "唤醒自测等待中"
        } else {
            val activeDelayLabel = formatWakeSelfTestDurationLabel(
                wakeSelfTestConfiguredDelaySeconds(wakeSelfTestRecord),
            )
            "${activeDelayLabel}唤醒自测等待中"
        }
        WakeSelfTestStatus.PASSED_COLD_START -> "上滑冷启自测通过"
        WakeSelfTestStatus.PASSED_WARM_PROCESS -> if (compact) "温进程自测通过" else "温进程自测通过（可补测冷启）"
        WakeSelfTestStatus.FAILED_FORCE_STOPPED,
        WakeSelfTestStatus.FAILED_NOT_TRIGGERED,
        WakeSelfTestStatus.FAILED_FGS_DENIED,
        WakeSelfTestStatus.FAILED_HANDOFF_INCOMPLETE,
        WakeSelfTestStatus.FAILED_ALARM_DENIED,
        -> if (compact) "上次自测未通过" else "上次唤醒自测未通过"

        WakeSelfTestStatus.INVALIDATED_ENV_CHANGE,
        WakeSelfTestStatus.CANCELLED,
        null,
        -> "可做 30 秒唤醒自测"
    }

    return if (readiness.allCompleted) {
        if (compact) {
            "${readiness.completedCount}/${readiness.totalCount} 项已完成 · $selfTestLabel"
        } else {
            "${readiness.vendorFamily.displayName} · 全部就绪 · $selfTestLabel"
        }
    } else {
        if (compact) {
            if (wakeSelfTestRecord?.status == WakeSelfTestStatus.SCHEDULED) {
                "${readiness.completedCount}/${readiness.totalCount} 项 · 唤醒自测等待中"
            } else {
                val pending = readiness.totalCount - readiness.completedCount
                "${readiness.completedCount}/${readiness.totalCount} 项 · 待补齐 $pending 项"
            }
        } else {
            val pendingName = readiness.nextPendingItem?.title ?: "查看未完成项"
            "${readiness.vendorFamily.displayName} · 下一项：$pendingName"
        }
    }
}
