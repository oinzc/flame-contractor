package io.github.oinzc.flamecontractor.ui.settings

import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.oinzc.flamecontractor.BuildConfig
import io.github.oinzc.flamecontractor.core.support.EncodedFeedbackImage
import io.github.oinzc.flamecontractor.core.support.FeedbackAuthorRole
import io.github.oinzc.flamecontractor.core.support.FeedbackCommentItem
import io.github.oinzc.flamecontractor.core.support.FeedbackCommentPostResult
import io.github.oinzc.flamecontractor.core.support.FeedbackDraftStore
import io.github.oinzc.flamecontractor.core.support.FeedbackImageAttachment
import io.github.oinzc.flamecontractor.core.support.FeedbackImageEncoder
import io.github.oinzc.flamecontractor.core.support.FeedbackInlineNode
import io.github.oinzc.flamecontractor.core.support.FeedbackKind
import io.github.oinzc.flamecontractor.core.support.FeedbackMarkdownBlock
import io.github.oinzc.flamecontractor.core.support.FeedbackSubmitter
import io.github.oinzc.flamecontractor.core.support.FeedbackSyncResult
import io.github.oinzc.flamecontractor.core.support.FeedbackTextDraft
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadDetail
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadFetchResult
import io.github.oinzc.flamecontractor.core.support.FeedbackThreadManager
import io.github.oinzc.flamecontractor.core.support.LocalFeedbackThread
import io.github.oinzc.flamecontractor.core.support.parseFeedbackMarkdown
import io.github.oinzc.flamecontractor.core.support.stripMarkdownForPreview
import io.github.oinzc.flamecontractor.ui.components.FlameMiniTag
import io.github.oinzc.flamecontractor.ui.components.FlameMotionSpec
import io.github.oinzc.flamecontractor.ui.components.FlameRowAvatar
import io.github.oinzc.flamecontractor.ui.components.FlameStatusPill
import io.github.oinzc.flamecontractor.ui.components.FlameTone
import io.github.oinzc.flamecontractor.ui.components.performFlameLightTick
import io.github.oinzc.flamecontractor.ui.components.rememberReducedMotion
import io.github.oinzc.flamecontractor.ui.theme.FlameThemeTokens
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

private data class ReplyImageUiItem(
    val encoded: EncodedFeedbackImage,
    val thumbnail: ImageBitmap?,
)

private fun EncodedFeedbackImage.toReplyImageUiItem() = ReplyImageUiItem(
    encoded = this,
    thumbnail = FeedbackImageEncoder.decodePreviewThumbnail(previewBytes, maxEdgePx = 240)?.asImageBitmap(),
)

private object RemoteFeedbackImageCache {
    private val cache = object : LruCache<String, ImageBitmap>(24) {}
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun load(url: String): ImageBitmap? {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return null
        }
        synchronized(cache) {
            cache.get(trimmed)?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder().url(trimmed).get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@runCatching null
                    val bytes = response.body?.bytes() ?: return@runCatching null
                    if (bytes.size > 6 * 1024 * 1024) return@runCatching null
                    decodeSampledBitmap(bytes, maxEdgePx = 1200)?.asImageBitmap()?.also { bmp ->
                        synchronized(cache) { cache.put(trimmed, bmp) }
                    }
                }
            }.getOrNull()
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxEdgePx: Int): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        if (longest > maxEdgePx) {
            while (longest / sampleSize > maxEdgePx) {
                sampleSize *= 2
            }
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize.coerceAtLeast(1)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedbackThreadsSection(
    manager: FeedbackThreadManager?,
    selectedIssueNumber: Int?,
    onSelectIssue: (Int?) -> Unit,
    onSwitchToSubmitTab: () -> Unit,
    onShowNotice: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val reducedMotion = rememberReducedMotion()

    if (manager == null) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = palette.surfaceSubtle,
            border = BorderStroke(1.dp, palette.hairline),
        ) {
            Text(
                text = "当前运行模式未挂载反馈管理器，请从主页反馈入口打开。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
                modifier = Modifier.padding(14.dp),
            )
        }
        return
    }

    val threads by manager.threads.collectAsState()
    val isSyncing by manager.isSyncing.collectAsState()
    var showLookupBox by remember { mutableStateOf(false) }
    var lookupInput by remember { mutableStateOf("") }
    var lookupBusy by remember { mutableStateOf(false) }
    var lookupError by remember { mutableStateOf<String?>(null) }

    var detailIssueNumber by remember(selectedIssueNumber) { mutableStateOf(selectedIssueNumber) }
    var detailState by remember { mutableStateOf<FeedbackThreadDetail?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf<String?>(null) }
    var detailRefreshTick by remember { mutableStateOf(0) }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedIssueNumber) {
        if (selectedIssueNumber != null) {
            detailIssueNumber = selectedIssueNumber
        }
    }

    LaunchedEffect(selectedIssueNumber, detailRefreshTick) {
        val issueNum = selectedIssueNumber ?: return@LaunchedEffect
        detailLoading = true
        detailError = null
        val result = manager.fetchDetail(
            issueNumber = issueNum,
            readonlyFallback = true,
            markAsRead = true,
        )
        detailLoading = false
        when (result) {
            is FeedbackThreadFetchResult.Success -> {
                detailState = result.detail
                manager.markRead(issueNum)
            }
            is FeedbackThreadFetchResult.Failure -> {
                detailError = result.message
            }
        }
    }

    if (previewImageUrl != null) {
        RemoteImagePreviewDialog(
            imageUrl = previewImageUrl!!,
            onDismiss = { previewImageUrl = null },
        )
    }

    if (selectedIssueNumber == null) {
        // 列表视图
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        haptics.performFlameLightTick()
                        coroutineScope.launch {
                            when (val res = manager.syncIfDue(force = true)) {
                                is FeedbackSyncResult.Success -> onShowNotice("已同步 ${res.items.size} 条反馈状态")
                                is FeedbackSyncResult.Failure -> onShowNotice(res.message)
                                null -> onShowNotice("暂无需要从云端同步的工单")
                            }
                        }
                    },
                    enabled = !isSyncing,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = palette.inkSecondary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isSyncing) "同步中…" else "刷新状态",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }

                OutlinedButton(
                    onClick = {
                        haptics.performFlameLightTick()
                        showLookupBox = !showLookupBox
                        lookupError = null
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "按编号查看",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            AnimatedVisibility(
                visible = showLookupBox,
                enter = if (reducedMotion) {
                    fadeIn(tween(0))
                } else {
                    fadeIn(tween(150, easing = FlameMotionSpec.easeOut)) +
                        expandVertically(tween(180, easing = FlameMotionSpec.easeOut))
                },
                exit = if (reducedMotion) {
                    fadeOut(tween(0))
                } else {
                    fadeOut(tween(120, easing = FlameMotionSpec.easeOut)) +
                        shrinkVertically(tween(150, easing = FlameMotionSpec.easeOut))
                },
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = palette.surfaceSubtle,
                    border = BorderStroke(1.dp, palette.hairline),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "输入反馈工单编号（如 29 或 #29）追踪旧版本提交的工单（只读）",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val triggerLookup: () -> Unit = {
                                val parsed = lookupInput.trim().removePrefix("#").toIntOrNull()
                                if (parsed == null || parsed <= 0) {
                                    lookupError = "请输入有效的正整数工单编号"
                                } else {
                                    lookupBusy = true
                                    lookupError = null
                                    coroutineScope.launch {
                                        val res = manager.fetchDetail(
                                            issueNumber = parsed,
                                            readonlyFallback = true,
                                            markAsRead = true,
                                        )
                                        lookupBusy = false
                                        when (res) {
                                            is FeedbackThreadFetchResult.Success -> {
                                                detailState = res.detail
                                                showLookupBox = false
                                                lookupInput = ""
                                                onSelectIssue(parsed)
                                            }
                                            is FeedbackThreadFetchResult.Failure -> {
                                                lookupError = res.message
                                            }
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = lookupInput,
                                onValueChange = {
                                    lookupInput = it
                                    if (lookupError != null) lookupError = null
                                },
                                singleLine = true,
                                placeholder = { Text("例如：29", style = MaterialTheme.typography.bodySmall) },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Search,
                                ),
                                keyboardActions = KeyboardActions(onSearch = { triggerLookup() }),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = palette.ink,
                                    unfocusedBorderColor = palette.hairlineStrong,
                                    focusedTextColor = palette.ink,
                                    unfocusedTextColor = palette.ink,
                                    cursorColor = palette.ink,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = triggerLookup,
                                enabled = !lookupBusy,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.monoCtaContainer,
                                    contentColor = palette.monoCtaContent,
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                if (lookupBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp,
                                        color = palette.monoCtaContent,
                                    )
                                } else {
                                    Text("查看", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        lookupError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.labelSmall,
                                color = FlameThemeTokens.semanticColors.danger,
                            )
                        }
                    }
                }
            }

            if (threads.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = palette.surfaceSubtle,
                    border = BorderStroke(1.dp, palette.hairline),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FlameRowAvatar(tone = FlameTone.NEUTRAL) {
                            Icon(
                                imageVector = Icons.Outlined.Forum,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = "本机暂无已提交的反馈记录",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.ink,
                        )
                        Text(
                            text = "在这里提交新反馈后会自动保存追踪凭证；若你在旧版本提交过，可点上方「按编号查看」关注进展。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                        TextButton(onClick = onSwitchToSubmitTab) {
                            Text("去提交一条新反馈", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    threads.forEach { thread ->
                        FeedbackThreadListCard(
                            thread = thread,
                            onClick = {
                                haptics.performFlameLightTick()
                                if (detailIssueNumber != thread.issueNumber) {
                                    detailState = null
                                    detailError = null
                                }
                                onSelectIssue(thread.issueNumber)
                            },
                            onRemove = {
                                haptics.performFlameLightTick()
                                manager.removeThread(thread.issueNumber)
                                onShowNotice("已从本机移除 #${thread.issueNumber}（GitHub 原工单保留）")
                            },
                        )
                    }
                }
            }
        }
        return
    }

    // 会话详情视图
    val localThread = threads.firstOrNull { it.issueNumber == selectedIssueNumber }
    val detail = detailState?.takeIf { it.issue.issueNumber == selectedIssueNumber }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 顶栏导航与刷新
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = {
                    haptics.performFlameLightTick()
                    onSelectIssue(null)
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "返回我的反馈列表",
                    tint = palette.ink,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = detail?.issue?.title ?: localThread?.title ?: "反馈 #$selectedIssueNumber",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "#$selectedIssueNumber",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                    )
                    val stateStr = detail?.issue?.state ?: localThread?.state ?: "open"
                    val isOpen = stateStr == "open"
                    FlameStatusPill(
                        text = if (isOpen) "处理中" else "已关闭",
                        tone = if (isOpen) FlameTone.HEALTHY else FlameTone.NEUTRAL,
                    )
                    if (localThread?.isReadOnlyFollowed == true || detail?.issue?.canReply == false && localThread?.threadToken.isNullOrBlank()) {
                        FlameMiniTag(text = "只读关注", tone = FlameTone.NEUTRAL)
                    }
                }
            }
            val issueUrl = detail?.issue?.issueUrl ?: localThread?.issueUrl
            if (!issueUrl.isNullOrBlank()) {
                IconButton(
                    onClick = { onOpenExternalUrl(issueUrl) },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = "在 GitHub 打开",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            IconButton(
                onClick = {
                    haptics.performFlameLightTick()
                    detailRefreshTick += 1
                },
                enabled = !detailLoading,
                modifier = Modifier.size(34.dp),
            ) {
                if (detailLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = palette.inkSecondary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "刷新对话",
                        tint = palette.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (detailLoading && detail == null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = palette.surfaceSubtle,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = palette.inkSecondary,
                    )
                    Text(
                        text = "正在加载反馈正文与讨论记录…",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        }

        detailError?.let { err ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = FlameThemeTokens.semanticColors.dangerContainer,
                border = BorderStroke(1.dp, FlameThemeTokens.semanticColors.dangerBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = FlameThemeTokens.semanticColors.onDangerContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { detailRefreshTick += 1 }) {
                        Text("重试", color = FlameThemeTokens.semanticColors.onDangerContainer)
                    }
                }
            }
        }

        if (detail != null) {
            // 原文主卡片
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = palette.surfaceSubtle,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FlameMiniTag(text = detail.issue.kind.label, tone = FlameTone.EMBER)
                        if (detail.issue.hasDiagnosticLog) {
                            FlameMiniTag(text = "含脱敏诊断日志", tone = FlameTone.HEALTHY)
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = formatThreadTimestamp(detail.issue.createdAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkTertiary,
                        )
                    }
                    if (detail.issue.bodyText.isNotBlank()) {
                        FeedbackMarkdownContent(
                            markdown = detail.issue.bodyText,
                            accentColor = palette.inkSecondary,
                        )
                    }
                    if (detail.issue.images.isNotEmpty()) {
                        RemoteImageThumbRow(
                            urls = detail.issue.images,
                            onOpenImage = { previewImageUrl = it },
                        )
                    }
                }
            }

            // 讨论时间轴
            Text(
                text = "讨论记录（${detail.comments.size}）",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.inkSecondary,
            )

            if (detail.comments.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = palette.surface,
                    border = BorderStroke(1.dp, palette.hairline),
                ) {
                    Text(
                        text = "暂无回复，作者回复后会通过系统通知与未读红点提醒你。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkTertiary,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    detail.comments.forEach { comment ->
                        FeedbackCommentBubble(
                            comment = comment,
                            onOpenImage = { previewImageUrl = it },
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = palette.hairline)

            // 底部追评区域
            when {
                localThread?.threadToken.isNullOrBlank() || !detail.issue.canReply -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surfaceSubtle,
                        border = BorderStroke(1.dp, palette.hairline),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = palette.inkTertiary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "历史或按编号关注的反馈处于只读模式，不支持在 App 内追加回复。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                    }
                }

                detail.issue.state != "open" || detail.issue.locked -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surfaceSubtle,
                        border = BorderStroke(1.dp, palette.hairline),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = palette.inkTertiary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (detail.issue.locked) {
                                    "该反馈已被锁定，无法继续回复。"
                                } else {
                                    "该反馈已关闭解决，如仍有新问题可切换到「提交新反馈」。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                    }
                }

                else -> key(selectedIssueNumber) {
                    FeedbackReplyComposer(
                        issueNumber = selectedIssueNumber,
                        postReply = { text, images ->
                            manager.postReply(
                                issueNumber = selectedIssueNumber,
                                content = text,
                                version = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                images = images,
                            )
                        },
                        onReplyPosted = {
                            detailRefreshTick += 1
                            onShowNotice("追评已发送")
                        },
                        onShowNotice = onShowNotice,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedbackThreadListCard(
    thread: LocalFeedbackThread,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isOpen = thread.state == "open"
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (thread.hasUnread) {
            palette.emberContainer.copy(alpha = if (FlameThemeTokens.isDark) 0.45f else 0.55f)
        } else {
            palette.surfaceSubtle
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (thread.hasUnread) palette.emberBorder else palette.hairline,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (thread.hasUnread) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(palette.ember),
                    )
                }
                Text(
                    text = "#${thread.issueNumber}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = palette.inkSecondary,
                )
                Text(
                    text = thread.title.ifBlank { "反馈工单 #${thread.issueNumber}" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                FlameStatusPill(
                    text = if (isOpen) "处理中" else "已关闭",
                    tone = if (isOpen) FlameTone.HEALTHY else FlameTone.NEUTRAL,
                )
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "从本机列表移除",
                        tint = palette.inkTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            val previewText = thread.latestOtherCommentPreview
                ?.let(::stripMarkdownForPreview)
                ?.takeIf { it.isNotBlank() }
                ?.let { prev ->
                    val roleLabel = thread.latestOtherCommentRole?.defaultLabel ?: "新回复"
                    "$roleLabel：$prev"
                } ?: if (thread.commentCount > 0) {
                "共 ${thread.commentCount} 条讨论，点击查看详情"
            } else {
                "已提交至 GitHub Issues，点击查看状态"
            }
            Text(
                text = previewText,
                style = MaterialTheme.typography.bodySmall,
                color = if (thread.hasUnread) palette.ink else palette.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (thread.isReadOnlyFollowed) {
                    FlameMiniTag(text = "只读关注", tone = FlameTone.NEUTRAL)
                }
                if (thread.hasUnread) {
                    FlameMiniTag(text = "有新回复", tone = FlameTone.EMBER)
                }
                Spacer(modifier = Modifier.weight(1f))
                val ts = thread.latestOtherCommentAt?.takeIf { it.isNotBlank() }
                    ?: thread.updatedAt.takeIf { it.isNotBlank() }
                    ?: thread.createdAt
                Text(
                    text = formatThreadTimestamp(ts),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                )
            }
        }
    }
}

@Composable
private fun FeedbackCommentBubble(
    comment: FeedbackCommentItem,
    onOpenImage: (String) -> Unit,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val containerColor = when (comment.authorRole) {
        FeedbackAuthorRole.MAINTAINER -> palette.emberContainer.copy(alpha = if (isDark) 0.55f else 0.72f)
        FeedbackAuthorRole.USER -> palette.surfaceSubtle
        FeedbackAuthorRole.COMMUNITY -> palette.surface
    }
    val borderColor = when (comment.authorRole) {
        FeedbackAuthorRole.MAINTAINER -> palette.emberBorder
        FeedbackAuthorRole.USER,
        FeedbackAuthorRole.COMMUNITY,
        -> palette.hairline
    }
    val roleTone = when (comment.authorRole) {
        FeedbackAuthorRole.MAINTAINER -> FlameTone.EMBER
        FeedbackAuthorRole.USER -> FlameTone.HEALTHY
        FeedbackAuthorRole.COMMUNITY -> FlameTone.NEUTRAL
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FlameMiniTag(
                    text = comment.authorLabel.ifBlank { comment.authorRole.defaultLabel },
                    tone = roleTone,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatThreadTimestamp(comment.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                )
            }
            if (comment.bodyText.isNotBlank()) {
                FeedbackMarkdownContent(
                    markdown = comment.bodyText,
                    accentColor = if (comment.authorRole == FeedbackAuthorRole.MAINTAINER) {
                        palette.ember
                    } else {
                        palette.inkSecondary
                    },
                )
            }
            if (comment.images.isNotEmpty()) {
                RemoteImageThumbRow(
                    urls = comment.images,
                    onOpenImage = onOpenImage,
                )
            }
        }
    }
}

@Composable
internal fun FeedbackMarkdownContent(
    markdown: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val palette = FlameThemeTokens.palette
    val isDark = FlameThemeTokens.isDark
    val blocks = remember(markdown) { parseFeedbackMarkdown(markdown) }
    if (blocks.isEmpty()) return

    val bodyColor = palette.ink.copy(alpha = if (isDark) 0.90f else 0.92f)
    val strongColor = palette.ink
    val codeBackground = if (isDark) {
        Color.White.copy(alpha = 0.09f)
    } else {
        Color.Black.copy(alpha = 0.06f)
    }
    val quoteBackground = if (isDark) {
        Color.White.copy(alpha = 0.05f)
    } else {
        Color.Black.copy(alpha = 0.035f)
    }
    val linkColor = palette.ember
    val bodyStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = 13.5.sp,
        lineHeight = 21.sp,
    )

    SelectionContainer(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            blocks.forEachIndexed { index, block ->
                when (block) {
                    is FeedbackMarkdownBlock.Heading -> {
                        val headingStyle = if (block.level <= 2) {
                            MaterialTheme.typography.titleSmall.copy(
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            MaterialTheme.typography.titleSmall.copy(
                                fontSize = 14.sp,
                                lineHeight = 20.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        val annotated = remember(block.inlines, strongColor, codeBackground, linkColor) {
                            buildFeedbackAnnotatedString(
                                nodes = block.inlines,
                                strongColor = strongColor,
                                codeBackground = codeBackground,
                                linkColor = linkColor,
                            )
                        }
                        Text(
                            text = annotated,
                            style = headingStyle,
                            color = strongColor,
                            modifier = Modifier.padding(
                                top = if (index > 0) 6.dp else 0.dp,
                                bottom = 1.dp,
                            ),
                        )
                    }

                    is FeedbackMarkdownBlock.Paragraph -> {
                        val annotated = remember(block.inlines, strongColor, codeBackground, linkColor) {
                            buildFeedbackAnnotatedString(
                                nodes = block.inlines,
                                strongColor = strongColor,
                                codeBackground = codeBackground,
                                linkColor = linkColor,
                            )
                        }
                        Text(
                            text = annotated,
                            style = bodyStyle,
                            color = bodyColor,
                        )
                    }

                    is FeedbackMarkdownBlock.BulletListItem -> {
                        val annotated = remember(block.inlines, strongColor, codeBackground, linkColor) {
                            buildFeedbackAnnotatedString(
                                nodes = block.inlines,
                                strongColor = strongColor,
                                codeBackground = codeBackground,
                                linkColor = linkColor,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = "•",
                                style = bodyStyle,
                                fontWeight = FontWeight.Bold,
                                color = accentColor,
                            )
                            Text(
                                text = annotated,
                                style = bodyStyle,
                                color = bodyColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is FeedbackMarkdownBlock.OrderedListItem -> {
                        val annotated = remember(block.inlines, strongColor, codeBackground, linkColor) {
                            buildFeedbackAnnotatedString(
                                nodes = block.inlines,
                                strongColor = strongColor,
                                codeBackground = codeBackground,
                                linkColor = linkColor,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = block.marker,
                                style = bodyStyle.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor,
                            )
                            Text(
                                text = annotated,
                                style = bodyStyle,
                                color = bodyColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is FeedbackMarkdownBlock.Quote -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(8.dp))
                                .background(quoteBackground),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(accentColor.copy(alpha = 0.72f)),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                block.lines.forEach { quoteLine ->
                                    val annotated = remember(quoteLine, strongColor, codeBackground, linkColor) {
                                        buildFeedbackAnnotatedString(
                                            nodes = quoteLine,
                                            strongColor = strongColor,
                                            codeBackground = codeBackground,
                                            linkColor = linkColor,
                                        )
                                    }
                                    Text(
                                        text = annotated,
                                        style = bodyStyle.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                                        color = palette.inkSecondary,
                                    )
                                }
                            }
                        }
                    }

                    is FeedbackMarkdownBlock.CodeBlock -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = codeBackground,
                            border = BorderStroke(1.dp, palette.hairline),
                        ) {
                            Text(
                                text = block.code,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                ),
                                color = palette.ink,
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }

                    FeedbackMarkdownBlock.Divider -> {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = palette.hairline,
                            modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun buildFeedbackAnnotatedString(
    nodes: List<FeedbackInlineNode>,
    strongColor: Color,
    codeBackground: Color,
    linkColor: Color,
): AnnotatedString = buildAnnotatedString {
    appendFeedbackInlineNodes(
        nodes = nodes,
        strongColor = strongColor,
        codeBackground = codeBackground,
        linkColor = linkColor,
    )
}

private fun AnnotatedString.Builder.appendFeedbackInlineNodes(
    nodes: List<FeedbackInlineNode>,
    strongColor: Color,
    codeBackground: Color,
    linkColor: Color,
) {
    for (node in nodes) {
        when (node) {
            is FeedbackInlineNode.Text -> append(node.text)
            is FeedbackInlineNode.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = strongColor)) {
                    appendFeedbackInlineNodes(node.children, strongColor, codeBackground, linkColor)
                }
            }
            is FeedbackInlineNode.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendFeedbackInlineNodes(node.children, strongColor, codeBackground, linkColor)
                }
            }
            is FeedbackInlineNode.Code -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = strongColor,
                        background = codeBackground,
                    ),
                ) {
                    append(" ")
                    append(node.text)
                    append(" ")
                }
            }
            is FeedbackInlineNode.Link -> {
                withLink(
                    LinkAnnotation.Url(
                        url = node.url,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                fontWeight = FontWeight.SemiBold,
                                textDecoration = TextDecoration.Underline,
                            ),
                        ),
                    ),
                ) {
                    append(node.label)
                }
            }
        }
    }
}

@Composable
internal fun FeedbackReplyComposer(
    issueNumber: Int,
    postReply: suspend (String, List<FeedbackImageAttachment>) -> FeedbackCommentPostResult,
    onReplyPosted: () -> Unit,
    onShowNotice: (String) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val palette = FlameThemeTokens.palette
    val semantics = FlameThemeTokens.semanticColors

    val draft = remember(context, issueNumber) { FeedbackDraftStore.forReply(context, issueNumber) }
    var replyText by remember(draft) { mutableStateOf(draft.loadTextDraft().content) }
    var attachedImages by remember(draft) { mutableStateOf<List<ReplyImageUiItem>>(emptyList()) }
    var restoringImages by remember(draft) { mutableStateOf(true) }
    var encodingImages by remember(draft) { mutableStateOf(false) }
    var submitting by remember(draft) { mutableStateOf(false) }
    var errorMsg by remember(draft) { mutableStateOf<String?>(null) }

    LaunchedEffect(draft) {
        try {
            attachedImages = withContext(Dispatchers.IO) {
                draft.loadImagesAsync().map { it.toReplyImageUiItem() }
            }
        } finally {
            restoringImages = false
        }
    }

    fun updateImages(images: List<ReplyImageUiItem>) {
        attachedImages = images
        draft.saveImagesAsync(images.map { it.encoded })
    }

    fun handlePickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val remaining = FeedbackSubmitter.MAX_IMAGE_COUNT - attachedImages.size
        if (remaining <= 0) {
            errorMsg = "单条追评最多只能附带 ${FeedbackSubmitter.MAX_IMAGE_COUNT} 张截图"
            return
        }
        val toProcess = uris.take(remaining)
        val startIndex = attachedImages.size
        encodingImages = true
        errorMsg = null
        coroutineScope.launch {
            val added = mutableListOf<ReplyImageUiItem>()
            val failures = mutableListOf<String>()
            try {
                toProcess.forEachIndexed { idx, uri ->
                    try {
                        val item = withContext(Dispatchers.IO) {
                            val encoded = FeedbackImageEncoder.encodeFromUri(
                                context = context,
                                uri = uri,
                                indexHint = startIndex + added.size + 1,
                            )
                            encoded.toReplyImageUiItem()
                        }
                        added += item
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        failures += err.message ?: "第 ${idx + 1} 张图片处理失败"
                    }
                }
            } finally {
                encodingImages = false
            }
            if (added.isNotEmpty()) {
                updateImages((attachedImages + added).take(FeedbackSubmitter.MAX_IMAGE_COUNT))
            }
            if (failures.isNotEmpty()) {
                errorMsg = failures.joinToString("；")
            }
        }
    }

    val pickMultiple3Launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(FeedbackSubmitter.MAX_IMAGE_COUNT),
    ) { uris -> handlePickedUris(uris) }
    val pickSingleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) handlePickedUris(listOf(uri)) }
    val fallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents(),
    ) { uris -> handlePickedUris(uris) }

    fun launchPicker() {
        if (submitting || encodingImages || restoringImages) return
        val remaining = FeedbackSubmitter.MAX_IMAGE_COUNT - attachedImages.size
        if (remaining <= 0) {
            errorMsg = "单条追评最多附带 ${FeedbackSubmitter.MAX_IMAGE_COUNT} 张截图"
            return
        }
        val available = runCatching {
            ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context)
        }.getOrDefault(false)
        val req = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        val launched = if (available) {
            runCatching {
                if (remaining >= 2) pickMultiple3Launcher.launch(req) else pickSingleLauncher.launch(req)
                true
            }.getOrDefault(false)
        } else {
            false
        }
        if (!launched) {
            try {
                fallbackLauncher.launch("image/*")
            } catch (_: ActivityNotFoundException) {
                errorMsg = "当前系统未找到图片选择器"
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "补充说明 / 回复",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.ink,
        )
        OutlinedTextField(
            value = replyText,
            enabled = !submitting,
            onValueChange = {
                if (it.length <= FeedbackSubmitter.MAX_CONTENT_LEN) {
                    replyText = it
                    draft.saveTextDraft(FeedbackTextDraft(content = it))
                    if (errorMsg != null) errorMsg = null
                }
            },
            minLines = 2,
            maxLines = 5,
            placeholder = {
                Text(
                    text = "补充复现细节、截图或回复作者的问题（至少 2 个字）…",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = palette.ink,
                unfocusedBorderColor = palette.hairlineStrong,
                focusedTextColor = palette.ink,
                unfocusedTextColor = palette.ink,
                cursorColor = palette.ink,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        if (attachedImages.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                attachedImages.forEachIndexed { idx, img ->
                    Box(modifier = Modifier.size(68.dp)) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            shape = RoundedCornerShape(10.dp),
                            color = palette.surfaceSubtle,
                            border = BorderStroke(1.dp, palette.hairline),
                        ) {
                            if (img.thumbnail != null) {
                                Image(
                                    bitmap = img.thumbnail,
                                    contentDescription = img.encoded.attachment.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Surface(
                            onClick = {
                                updateImages(attachedImages.filterIndexed { i, _ -> i != idx })
                            },
                            enabled = !submitting && !encodingImages,
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.65f),
                            contentColor = Color.White,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(3.dp)
                                .size(20.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "移除图片",
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        errorMsg?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                color = semantics.danger,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            OutlinedButton(
                onClick = { launchPicker() },
                enabled = !submitting && !encodingImages && !restoringImages &&
                    attachedImages.size < FeedbackSubmitter.MAX_IMAGE_COUNT,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
            ) {
                if (encodingImages) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = palette.inkSecondary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.AddPhotoAlternate,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (encodingImages) "压缩中…" else "附图(${attachedImages.size}/${FeedbackSubmitter.MAX_IMAGE_COUNT})",
                    style = MaterialTheme.typography.labelMedium,
                )
            }

            Button(
                onClick = {
                    val trimmed = replyText.trim()
                    if (trimmed.length < 2) {
                        errorMsg = "回复内容请至少填写 2 个字"
                        return@Button
                    }
                    haptics.performFlameLightTick()
                    submitting = true
                    errorMsg = null
                    coroutineScope.launch {
                        val res = postReply(trimmed, attachedImages.map { it.encoded.attachment })
                        submitting = false
                        when (res) {
                            is FeedbackCommentPostResult.Success -> {
                                draft.clearDraftAsync()
                                replyText = ""
                                attachedImages = emptyList()
                                onReplyPosted()
                            }
                            is FeedbackCommentPostResult.Failure -> {
                                errorMsg = res.message
                                onShowNotice(res.message)
                            }
                        }
                    }
                },
                enabled = !submitting && !encodingImages && !restoringImages,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.monoCtaContainer,
                    contentColor = palette.monoCtaContent,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                if (submitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = palette.monoCtaContent,
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Send,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (submitting) "发送中…" else "发送回复",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun RemoteImageThumbRow(
    urls: List<String>,
    onOpenImage: (String) -> Unit,
) {
    val palette = FlameThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        urls.forEach { url ->
            var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(url) {
                bitmap = RemoteFeedbackImageCache.load(url)
            }
            Surface(
                modifier = Modifier
                    .size(78.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Image, onClick = { onOpenImage(url) }),
                shape = RoundedCornerShape(10.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!,
                        contentDescription = "反馈附带图片",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.inkTertiary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteImagePreviewDialog(
    imageUrl: String,
    onDismiss: () -> Unit,
) {
    var bitmap by remember(imageUrl) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(imageUrl) {
        bitmap = RemoteFeedbackImageCache.load(imageUrl)
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.88f))
                .clickable(onClick = onDismiss)
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = "图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CircularProgressIndicator(color = Color.White)
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 16.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "关闭预览",
                    tint = Color.White,
                )
            }
        }
    }
}

private val THREAD_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())

private fun formatThreadTimestamp(rawIso: String): String {
    val trimmed = rawIso.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        THREAD_TIME_FORMATTER.format(Instant.parse(trimmed))
    }.getOrDefault(trimmed.take(16))
}
