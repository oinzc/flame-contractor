package io.github.oinzc.flamecontractor.ui.shell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.core.account.AccountManager
import io.github.oinzc.flamecontractor.data.db.AccountEntity
import io.github.oinzc.flamecontractor.data.db.AccountStatus
import io.github.oinzc.flamecontractor.data.db.DEFAULT_ACCOUNT_ID
import io.github.oinzc.flamecontractor.domain.AccountHeatmapSnapshot
import io.github.oinzc.flamecontractor.execution.AccountExecutionSnapshot
import io.github.oinzc.flamecontractor.execution.ExecutionSnapshot
import io.github.oinzc.flamecontractor.ui.components.CompactAccount14DayStrip
import io.github.oinzc.flamecontractor.ui.components.FlameCard
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameModalSheet
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.FlameTopPillButton
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AccountStatusStyle(
    val label: String,
    val dotColor: Color,
    val fg: Color,
    val bg: Color,
)

internal fun isAccountAlertStatus(status: AccountStatus): Boolean = status in setOf(
    AccountStatus.AUTH_EXPIRED,
    AccountStatus.VERIFICATION_REQUIRED,
    AccountStatus.DOM_BROKEN,
    AccountStatus.COOLDOWN,
)

internal fun hasAccountAttention(
    account: AccountEntity,
    unknownCount: Int,
): Boolean = unknownCount > 0 || isAccountAlertStatus(account.status)

internal fun accountStatusTone(status: AccountStatus): FlameTone = when (status) {
    AccountStatus.HEALTHY -> FlameTone.HEALTHY
    AccountStatus.RUNNING -> FlameTone.EMBER
    AccountStatus.PENDING_LOGIN,
    AccountStatus.VERIFICATION_REQUIRED,
    AccountStatus.COOLDOWN,
    -> FlameTone.WARNING

    AccountStatus.PAUSED -> FlameTone.NEUTRAL

    AccountStatus.AUTH_EXPIRED,
    AccountStatus.DOM_BROKEN,
    -> FlameTone.DANGER
}

@Composable
internal fun accountStatusStyle(status: AccountStatus): AccountStatusStyle {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    return when (status) {
        AccountStatus.HEALTHY -> AccountStatusStyle(
            label = "健康",
            dotColor = semantics.healthy,
            fg = semantics.onHealthyContainer,
            bg = semantics.healthyContainer,
        )

        AccountStatus.RUNNING -> AccountStatusStyle(
            label = "执行中",
            dotColor = palette.ember,
            fg = palette.ember,
            bg = palette.emberContainer,
        )

        AccountStatus.PENDING_LOGIN -> AccountStatusStyle(
            label = "待扫码",
            dotColor = semantics.warning,
            fg = semantics.onWarningContainer,
            bg = semantics.warningContainer,
        )

        AccountStatus.PAUSED -> AccountStatusStyle(
            label = "已暂停",
            dotColor = semantics.neutral,
            fg = semantics.onNeutralContainer,
            bg = semantics.neutralContainer,
        )

        AccountStatus.AUTH_EXPIRED -> AccountStatusStyle(
            label = "登录失效",
            dotColor = semantics.danger,
            fg = semantics.onDangerContainer,
            bg = semantics.dangerContainer,
        )

        AccountStatus.VERIFICATION_REQUIRED -> AccountStatusStyle(
            label = "需验证",
            dotColor = semantics.warning,
            fg = semantics.onWarningContainer,
            bg = semantics.warningContainer,
        )

        AccountStatus.DOM_BROKEN -> AccountStatusStyle(
            label = "结构异常",
            dotColor = semantics.danger,
            fg = semantics.onDangerContainer,
            bg = semantics.dangerContainer,
        )

        AccountStatus.COOLDOWN -> AccountStatusStyle(
            label = "已熔断",
            dotColor = semantics.warning,
            fg = semantics.onWarningContainer,
            bg = semantics.warningContainer,
        )
    }
}

@Composable
fun AccountManagerDialog(
    accounts: List<AccountEntity>,
    activeAccountId: String,
    unknownCountByAccount: Map<String, Int>,
    isMultiProfileSupported: Boolean,
    accountManager: AccountManager,
    onSelectAccount: (String) -> Unit,
    onOpenLoginForAccount: (String) -> Unit,
    onDismiss: () -> Unit,
    executionSnapshot: ExecutionSnapshot = ExecutionSnapshot(),
    heatmapSnapshotsByAccount: Map<String, AccountHeatmapSnapshot> = emptyMap(),
    onCancelQueuedRequest: (accountId: String, requestId: String) -> Unit = { _, _ -> },
    onLoadAllAccountsResumePreview: (suspend () -> List<AllAccountsResumePreviewItem>)? = null,
    onDispatchAllAccountsResume: ((List<AllAccountsResumePreviewItem>) -> AllAccountsResumeDispatchResult)? = null,
) {
    AccountManagerSheet(
        accounts = accounts,
        activeAccountId = activeAccountId,
        unknownCountByAccount = unknownCountByAccount,
        isMultiProfileSupported = isMultiProfileSupported,
        accountManager = accountManager,
        onSelectAccount = onSelectAccount,
        onOpenLoginForAccount = onOpenLoginForAccount,
        onDismiss = onDismiss,
        executionSnapshot = executionSnapshot,
        heatmapSnapshotsByAccount = heatmapSnapshotsByAccount,
        onCancelQueuedRequest = onCancelQueuedRequest,
        onLoadAllAccountsResumePreview = onLoadAllAccountsResumePreview,
        onDispatchAllAccountsResume = onDispatchAllAccountsResume,
    )
}

@Composable
fun AccountManagerSheet(
    accounts: List<AccountEntity>,
    activeAccountId: String,
    unknownCountByAccount: Map<String, Int>,
    isMultiProfileSupported: Boolean,
    accountManager: AccountManager,
    onSelectAccount: (String) -> Unit,
    onOpenLoginForAccount: (String) -> Unit,
    onDismiss: () -> Unit,
    executionSnapshot: ExecutionSnapshot = ExecutionSnapshot(),
    heatmapSnapshotsByAccount: Map<String, AccountHeatmapSnapshot> = emptyMap(),
    onCancelQueuedRequest: (accountId: String, requestId: String) -> Unit = { _, _ -> },
    onLoadAllAccountsResumePreview: (suspend () -> List<AllAccountsResumePreviewItem>)? = null,
    onDispatchAllAccountsResume: ((List<AllAccountsResumePreviewItem>) -> AllAccountsResumeDispatchResult)? = null,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val coroutineScope = rememberCoroutineScope()

    var isBusy by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var showCreateDialog by remember { mutableStateOf(false) }
    var createNameInput by remember { mutableStateOf("") }
    var createError by remember { mutableStateOf<String?>(null) }

    var renamingAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }

    var deletingAccount by remember { mutableStateOf<AccountEntity?>(null) }

    var allResumePreview by remember { mutableStateOf<List<AllAccountsResumePreviewItem>?>(null) }
    var selectedResumeIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val execSummary = executionSnapshot.summary
    val sheetSubtitle = buildString {
        append("共 ${accounts.size} 个账号")
        when {
            execSummary.runningAccountCount > 0 && execSummary.queuedTaskCount > 0 ->
                append(" · ${execSummary.runningAccountCount} 执行中 · ${execSummary.queuedTaskCount} 排队中")
            execSummary.runningAccountCount > 0 ->
                append(" · ${execSummary.runningAccountCount} 执行中")
            execSummary.queuedTaskCount > 0 ->
                append(" · ${execSummary.queuedTaskCount} 排队中")
            isMultiProfileSupported ->
                append(" · 独立环境隔离（自动并行上限 ${execSummary.effectiveCapacity}）")
            else ->
                append(" · 仅支持默认账号串行")
        }
        if (execSummary.capacityDegradedReason != null && execSummary.hasAnyActiveOrQueued) {
            append(" · 临时单路")
        }
    }

    FlameModalSheet(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = "多账号管理与切换",
        subtitle = sheetSubtitle,
        trailingHeader = {
            FlameTopPillButton(
                text = "新增",
                leadingIcon = Icons.Default.Add,
                primary = true,
                enabled = !isBusy && isMultiProfileSupported,
                onClick = {
                    createNameInput = AccountManager.suggestNextDefaultAccountName(
                        accounts.map { it.displayName },
                    )
                    createError = null
                    showCreateDialog = true
                },
            )
        },
    ) {
        if (isBusy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
            )
        }

        if (errorMessage != null) {
            Surface(
                color = semantics.dangerContainer,
                border = BorderStroke(1.dp, semantics.dangerBorder),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
            ) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onDangerContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }

        if (feedbackMessage != null) {
            Surface(
                color = semantics.healthyContainer,
                border = BorderStroke(1.dp, semantics.healthy.copy(alpha = 0.28f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
            ) {
                Text(
                    text = feedbackMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onHealthyContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }

        if (!isMultiProfileSupported) {
            Surface(
                color = semantics.warningContainer,
                border = BorderStroke(1.dp, semantics.warningBorder),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = semantics.warning,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "当前系统 WebView 不支持多环境隔离，已禁用新增抖音号，仅保留默认账号运行。",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantics.onWarningContainer,
                    )
                }
            }
        }

        if (accounts.size > 1 &&
            onLoadAllAccountsResumePreview != null &&
            onDispatchAllAccountsResume != null
        ) {
            Surface(
                color = palette.surfaceSubtle,
                border = BorderStroke(1.dp, palette.hairline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "一键全账号补发未完成",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.ink,
                        )
                        Text(
                            text = "先预览可补发账号与跳过原因，分别独立入队（不含强制重发）",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkSecondary,
                        )
                    }
                    FlameTopPillButton(
                        text = "预览补发",
                        primary = false,
                        enabled = !isBusy,
                        onClick = {
                            errorMessage = null
                            feedbackMessage = null
                            isBusy = true
                            coroutineScope.launch {
                                try {
                                    val preview = withContext(Dispatchers.IO) {
                                        onLoadAllAccountsResumePreview()
                                    }
                                    allResumePreview = preview
                                    selectedResumeIds = preview
                                        .filter { it.eligible }
                                        .map { it.accountId }
                                        .toSet()
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (ex: Throwable) {
                                    errorMessage = ex.message ?: "生成全账号补发预览失败"
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 4.dp),
        ) {
            items(items = accounts, key = { it.id }) { acc ->
                val unknownCount = unknownCountByAccount[acc.id] ?: 0
                val accountExecution = executionSnapshot.account(acc.id)
                val deleteNotice = buildAccountDeleteNotice(acc.id, accounts.size)
                AccountSheetItemCard(
                    account = acc,
                    isActive = acc.id == activeAccountId,
                    unknownCount = unknownCount,
                    accountExecution = accountExecution,
                    heatmapSnapshot = heatmapSnapshotsByAccount[acc.id],
                    canDelete = deleteNotice.canDelete && !accountExecution.isBusy,
                    busy = isBusy,
                    onCancelQueued = { reqId ->
                        onCancelQueuedRequest(acc.id, reqId)
                    },
                    onSelect = {
                        onSelectAccount(acc.id)
                        onDismiss()
                    },
                    onToggleEnabled = { nextEnabled ->
                        errorMessage = null
                        feedbackMessage = null
                        isBusy = true
                        coroutineScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    accountManager.setAccountEnabled(acc.id, nextEnabled)
                                }
                                feedbackMessage = if (nextEnabled) {
                                    "已启用「${acc.displayName}」自动调度"
                                } else {
                                    "已停用「${acc.displayName}」自动调度"
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (ex: Throwable) {
                                errorMessage = ex.message ?: "更新账号状态失败"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                    onOpenLogin = {
                        onSelectAccount(acc.id)
                        onDismiss()
                        onOpenLoginForAccount(acc.id)
                    },
                    onRequestRename = {
                        renamingAccount = acc
                        renameInput = acc.displayName
                        renameError = null
                    },
                    onRequestDelete = {
                        deletingAccount = acc
                    },
                )
            }
        }

        if (accounts.size <= 1) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = buildAccountDeleteNotice(DEFAULT_ACCOUNT_ID, accounts.size).detailMessage,
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkTertiary,
            )
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showCreateDialog = false },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.inkSecondary,
            title = { Text("添加抖音号") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "系统将为新账号分配独立 WebView 环境并初始化默认模板；保留默认名即可，登录成功后会自动同步为绑定的抖音昵称。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                    if (createError != null) {
                        Text(
                            text = createError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.danger,
                        )
                    }
                    OutlinedTextField(
                        value = createNameInput,
                        onValueChange = {
                            createNameInput = it
                            createError = null
                        },
                        label = { Text("账号备注名称") },
                        placeholder = { Text("例如：副号 / 备用号") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.monoCtaContainer,
                        contentColor = palette.monoCtaContent,
                    ),
                    onClick = {
                        isBusy = true
                        createError = null
                        coroutineScope.launch {
                            try {
                                val created = withContext(Dispatchers.IO) {
                                    accountManager.createAccount(createNameInput)
                                }
                                showCreateDialog = false
                                errorMessage = null
                                feedbackMessage = "已创建「${created.displayName}」并自动切换为当前账号"
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (ex: Throwable) {
                                createError = ex.message ?: "创建账号失败"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                ) {
                    Text("创建并切换")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { showCreateDialog = false },
                ) {
                    Text("取消")
                }
            },
        )
    }

    renamingAccount?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) renamingAccount = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.inkSecondary,
            title = { Text("重命名账号") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (renameError != null) {
                        Text(
                            text = renameError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.danger,
                        )
                    }
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = {
                            renameInput = it
                            renameError = null
                        },
                        label = { Text("新备注名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.monoCtaContainer,
                        contentColor = palette.monoCtaContent,
                    ),
                    onClick = {
                        isBusy = true
                        renameError = null
                        coroutineScope.launch {
                            try {
                                val updated = withContext(Dispatchers.IO) {
                                    accountManager.renameAccount(target.id, renameInput)
                                }
                                renamingAccount = null
                                errorMessage = null
                                feedbackMessage = "已重命名为「${updated.displayName}」"
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (ex: Throwable) {
                                renameError = ex.message ?: "重命名失败"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { renamingAccount = null },
                ) {
                    Text("取消")
                }
            },
        )
    }

    deletingAccount?.let { target ->
        val deleteNotice = buildAccountDeleteNotice(target.id, accounts.size)
        AlertDialog(
            onDismissRequest = { if (!isBusy) deletingAccount = null },
            containerColor = palette.surface,
            titleContentColor = palette.ink,
            textContentColor = palette.inkSecondary,
            icon = {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = semantics.danger,
                )
            },
            title = { Text("确认删除账号「${target.displayName}」？") },
            text = {
                Text(
                    text = deleteNotice.detailMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && deleteNotice.canDelete,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantics.danger,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        isBusy = true
                        errorMessage = null
                        feedbackMessage = null
                        coroutineScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    accountManager.deleteAccount(target.id)
                                }
                                deletingAccount = null
                                feedbackMessage = "已删除账号「${target.displayName}」并清理关联数据"
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (ex: Throwable) {
                                deletingAccount = null
                                errorMessage = ex.message ?: "删除账号失败"
                            } finally {
                                isBusy = false
                            }
                        }
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { deletingAccount = null },
                ) {
                    Text("取消")
                }
            },
        )
    }

    val previewItems = allResumePreview
    if (previewItems != null && onDispatchAllAccountsResume != null) {
        val eligibleItems = previewItems.filter { it.eligible }
        val checkedItems = eligibleItems.filter { it.accountId in selectedResumeIds }
        AlertDialog(
            onDismissRequest = { allResumePreview = null },
            title = { Text("一键补发未完成预览") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (eligibleItems.isEmpty()) {
                            "当前没有可补发的账号，下方列出各账号跳过原因："
                        } else {
                            "共 ${eligibleItems.size} 个账号可补发；确认后各自生成独立请求，最多 ${execSummary.effectiveCapacity} 个并行，其余自动排队。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(items = previewItems, key = { it.accountId }) { item ->
                            val isChecked = item.eligible && item.accountId in selectedResumeIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .toggleable(
                                        value = isChecked,
                                        enabled = item.eligible,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            selectedResumeIds = if (checked) {
                                                selectedResumeIds + item.accountId
                                            } else {
                                                selectedResumeIds - item.accountId
                                            }
                                        },
                                    )
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier.size(36.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        enabled = item.eligible,
                                        onCheckedChange = null,
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = if (item.eligible) palette.ink else palette.inkTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (item.eligible) {
                                            "待补发 ${item.pendingCount} / ${item.enabledTargetCount} 位好友"
                                        } else {
                                            "跳过：${item.skipReason ?: "暂不可执行"}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (item.eligible) palette.inkSecondary else palette.inkTertiary,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = checkedItems.isNotEmpty(),
                    onClick = {
                        val result = onDispatchAllAccountsResume(checkedItems)
                        allResumePreview = null
                        if (result.failedAccountNames.isEmpty()) {
                            feedbackMessage = "已提交 ${result.submittedCount} 个账号独立补发，可随时在各账号查看进度或取消排队"
                        } else if (result.submittedCount > 0) {
                            feedbackMessage = "已提交 ${result.submittedCount} 个账号补发"
                            errorMessage = "以下账号未能启动服务：${result.failedAccountNames.joinToString("、")}"
                        } else {
                            errorMessage = "未能启动执行服务，请检查前台状态与后台权限"
                        }
                    },
                ) {
                    Text(if (checkedItems.isEmpty()) "无可选账号" else "补发已选（${checkedItems.size}）")
                }
            },
            dismissButton = {
                TextButton(onClick = { allResumePreview = null }) {
                    Text("关闭")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountSheetItemCard(
    account: AccountEntity,
    isActive: Boolean,
    unknownCount: Int,
    accountExecution: AccountExecutionSnapshot,
    heatmapSnapshot: AccountHeatmapSnapshot?,
    canDelete: Boolean,
    busy: Boolean,
    onCancelQueued: (String) -> Unit,
    onSelect: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenLogin: () -> Unit,
    onRequestRename: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors
    val style = accountStatusStyle(account.status)
    val tone = accountStatusTone(account.status)

    FlameCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        containerColor = if (isActive) palette.surfaceSubtle else palette.surface,
        borderColor = if (isActive) palette.monoCtaContainer.copy(alpha = 0.45f) else palette.hairline,
        contentPadding = PaddingValues(13.dp),
        onClick = if (!busy) onSelect else null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (isActive) {
                    Icons.Filled.CheckCircle
                } else {
                    Icons.Outlined.RadioButtonUnchecked
                },
                contentDescription = if (isActive) "当前激活账号" else "切换至该账号",
                tint = if (isActive) palette.monoCtaContainer else palette.hairlineStrong,
                modifier = Modifier.size(21.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(style.dotColor),
                    )
                    Text(
                        text = account.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isActive) {
                        FlameMiniTag(text = "当前", tone = FlameTone.NEUTRAL)
                    }
                }
                val sub = account.douyinNickname?.takeIf { it.isNotBlank() }?.let {
                    "已绑：$it"
                } ?: "尚未绑定抖音账号昵称"
                Text(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassSwitch(
                checked = account.enabled,
                enabled = !busy,
                onCheckedChange = onToggleEnabled,
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlameStatusPill(
                text = style.label,
                tone = tone,
            )
            accountExecution.active?.let { run ->
                val tagText = if (run.progressTotal > 0) {
                    "${run.stage.userMessage} ${run.progressCurrent}/${run.progressTotal}"
                } else {
                    run.stage.userMessage
                }
                FlameMiniTag(text = tagText, tone = FlameTone.EMBER)
            }
            if (accountExecution.isSubmitting && !accountExecution.isRunning) {
                FlameMiniTag(text = "正在提交", tone = FlameTone.NEUTRAL)
            }
            accountExecution.primaryQueued?.let { queued ->
                val qText = when {
                    accountExecution.queued.size > 1 -> "排队中 ×${accountExecution.queued.size}"
                    queued.aheadCount > 0 -> "排队中 · 前方${queued.aheadCount}"
                    else -> "排队中"
                }
                if (isActive) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.surface,
                        border = BorderStroke(1.dp, palette.hairlineStrong),
                    ) {
                        Text(
                            text = qText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = palette.inkSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                } else {
                    FlameMiniTag(text = qText, tone = FlameTone.NEUTRAL)
                }
            }
            if (!accountExecution.duplicateSelfUidWarning.isNullOrBlank()) {
                FlameMiniTag(text = "疑似重复绑定", tone = FlameTone.WARNING)
            }
            if (!account.enabled) {
                FlameMiniTag(text = "自动调度已停用", tone = FlameTone.NEUTRAL)
            }
            if (unknownCount > 0) {
                FlameMiniTag(text = "$unknownCount 条待核对", tone = FlameTone.DANGER)
            }
        }
        if (heatmapSnapshot != null && heatmapSnapshot.recent14Days.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isActive) palette.surface else palette.surfaceSubtle)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "近 14 天",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                    maxLines = 1,
                    modifier = Modifier.padding(end = 10.dp),
                )
                BoxWithConstraints(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    val count = heatmapSnapshot.recent14Days.size.coerceAtLeast(1)
                    val gap = 2.6.dp
                    val cellSize = ((maxWidth - gap * (count - 1)) / count)
                        .coerceIn(7.dp, 12.dp)
                    CompactAccount14DayStrip(
                        days = heatmapSnapshot.recent14Days,
                        execution = accountExecution,
                        hasAttention = heatmapSnapshot.hasAttention,
                        cellSize = cellSize,
                        gap = gap,
                    )
                }
            }
        }

        if (accountExecution.queued.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = if (isActive) palette.surface else palette.surfaceSubtle,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    accountExecution.queued.forEachIndexed { qIndex, queued ->
                        if (qIndex > 0) {
                            HorizontalDivider(thickness = 0.8.dp, color = palette.hairline)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Text(
                                    text = "#${qIndex + 1} · ${queued.label}",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFeatureSettings = "tnum",
                                    ),
                                    fontWeight = FontWeight.Medium,
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val detail = buildString {
                                    append(queued.queueReason?.userMessage ?: "等待空位自动执行")
                                    if (queued.aheadCount > 0) {
                                        append(" · 前方 ${queued.aheadCount} 项")
                                    }
                                }
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkTertiary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(enabled = !busy) { onCancelQueued(queued.requestId) },
                                shape = RoundedCornerShape(999.dp),
                                color = palette.surfaceSubtle,
                                contentColor = palette.inkSecondary,
                                border = BorderStroke(1.dp, palette.hairlineStrong),
                            ) {
                                Text(
                                    text = "取消",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(thickness = 1.dp, color = palette.hairline)
        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = !busy, onClick = onOpenLogin),
                    shape = RoundedCornerShape(999.dp),
                    color = palette.surface,
                    contentColor = palette.ink,
                    border = BorderStroke(1.dp, palette.hairline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "账号登录",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRequestRename,
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "重命名账号",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(
                    onClick = onRequestDelete,
                    enabled = !busy && canDelete,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "删除账号",
                        tint = if (canDelete) semantics.danger else palette.hairlineStrong,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
