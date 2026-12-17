package io.github.oinzc.flamecontractor.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.oinzc.flamecontractor.domain.CleanupBlocked
import io.github.oinzc.flamecontractor.domain.HistoryCleanup
import io.github.oinzc.flamecontractor.domain.HistoryCleanupPlan
import io.github.oinzc.flamecontractor.ui.components.FlameModalSheet
import io.github.oinzc.flamecontractor.ui.components.FlameSheetActionRow
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassRollingCounter
import io.github.oinzc.flamecontractor.ui.theme.liquidglass.LiquidGlassSlideToConfirm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun HistoryCleanupSheet(
    accountId: String,
    cleanup: HistoryCleanup,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val palette = FlameThemeTokens.palette
    val danger = FlameThemeTokens.semanticColors.danger
    var revision by remember { mutableIntStateOf(0) }
    var plan by remember { mutableStateOf<HistoryCleanupPlan?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(accountId, revision) {
        error = null
        plan = try {
            cleanup.preview(accountId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = (failure as? CleanupBlocked)?.message ?: "暂时无法读取历史记录，请重试"
            null
        }
    }

    // 预览完成再创建面板，避免进场途中内容增高，确认滑块留在屏幕外。
    val preview = plan
    val failure = error
    if (preview == null && failure == null) {
        LaunchedEffect(accountId, revision) {
            delay(250)
            snackbarHostState.showSnackbar(
                message = "正在核对记录和截图…",
                actionLabel = "取消",
                duration = SnackbarDuration.Indefinite,
            )
            onDismiss()
        }
        return
    }

    FlameModalSheet(
        title = "批量清理历史记录",
        subtitle = "仅清理当前账号 30 天前已结束的记录",
        onDismissRequest = { if (!busy) onDismiss() },
        dismissOnBackPress = !busy,
        dismissOnClickOutside = !busy,
        showCloseButton = !busy,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (failure != null) {
                Text(failure, color = danger, style = MaterialTheme.typography.bodyMedium)
                FlameSheetActionRow(text = "重新预览", onClick = { revision++ })
            } else if (preview != null) {
                Text(
                    text = "${preview.accountName} · ${preview.before} 之前（不含当天）",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.ink,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CleanupCount("历史记录", "${preview.jobIds.size} 条", Modifier.weight(1f))
                    CleanupCount("关联截图（含副本）", "${preview.files.size} 张", Modifier.weight(1f))
                }
                Text(
                    text = "保留今天、执行中、待重试和待核对的记录及截图。好友和本机累计天数不变。",
                    color = palette.inkSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (preview.jobIds.isEmpty()) {
                    FlameSheetActionRow(text = "暂无可清理的记录", onClick = onDismiss, trailingText = "关闭")
                } else {
                    Text(
                        text = "清理后无法撤销，历史统计将按剩余记录计算。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = danger,
                    )
                    LiquidGlassSlideToConfirm(
                        label = "右滑确认清理",
                        confirmedLabel = "正在清理…",
                        leadingIcon = Icons.Outlined.DeleteOutline,
                        accentColor = danger,
                        resetKey = revision,
                        enabled = !busy,
                        onConfirmed = {
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    val deleted = try {
                                        cleanup.confirm(preview)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        error = (failure as? CleanupBlocked)?.message ?: "清理未完成，请重新预览"
                                        plan = null
                                        busy = false
                                        return@launch
                                    }
                                    val partial = if (deleted < preview.files.size) "，部分截图未删除" else ""
                                    onDone("已清理 ${preview.jobIds.size} 条记录、$deleted 张截图$partial")
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CleanupCount(label: String, value: String, modifier: Modifier) {
    val palette = FlameThemeTokens.palette
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = palette.inkSecondary)
        LiquidGlassRollingCounter(text = value, style = MaterialTheme.typography.headlineSmall, color = palette.ink)
    }
}
