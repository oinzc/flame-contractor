package io.github.oinzc.flamecontractor.core.support

import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.appendEscapedJsonString
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.asJsonArray
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.asJsonObject
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optBoolean
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optInt
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optLong
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optString
import io.github.oinzc.flamecontractor.core.support.SimpleJsonCodec.optStringList
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

enum class FeedbackKind(
    val wireValue: String,
    val label: String,
    val placeholder: String,
) {
    BUG(
        wireValue = "bug",
        label = "Bug 反馈",
        placeholder = "描述你遇到的问题、出现时机与看到的提示信息（至少 5 个字）…",
    ),
    FEATURE(
        wireValue = "feature",
        label = "功能建议",
        placeholder = "描述希望新增的功能或希望优化的使用场景（至少 5 个字）…",
    ),
    QUESTION(
        wireValue = "question",
        label = "使用疑问",
        placeholder = "写下你在使用或配置过程中遇到的疑问（至少 5 个字）…",
    ),
}

data class FeedbackImageAttachment(
    val name: String,
    val mimeType: String,
    val dataBase64: String,
    val sizeBytes: Int,
)

data class FeedbackSubmissionRequest(
    val kind: FeedbackKind,
    val title: String,
    val content: String,
    val contact: String = "",
    val version: String,
    val environment: String,
    val includeEnv: Boolean,
    val client: String = "android",
    val images: List<FeedbackImageAttachment> = emptyList(),
    val diagnosticLog: String = "",
)

data class FeedbackPreFillDraft(
    val kind: FeedbackKind = FeedbackKind.BUG,
    val title: String = "",
    val content: String = "",
    val attachDiagnosticLog: Boolean = true,
    val nonce: Long = System.currentTimeMillis(),
)

sealed class FeedbackSubmitResult {
    data class Success(
        val issueNumber: Int?,
        val issueUrl: String?,
        val message: String,
        val imageCount: Int = 0,
        val hasDiagnosticLog: Boolean = false,
        val threadToken: String? = null,
        val createdAt: String? = null,
    ) : FeedbackSubmitResult()

    data class Failure(
        val message: String,
        val retryable: Boolean = true,
    ) : FeedbackSubmitResult()
}

/**
 * 应用内直连反馈提交客户端（基于 OkHttp，纯 JVM 可单测，零隐私外泄）。
 */
class FeedbackSubmitter(
    private val endpointProvider: () -> String,
    client: OkHttpClient = defaultHttpClient(),
) {
    private val effectiveClient: OkHttpClient = client.newBuilder()
        .callTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
        .connectTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    val isConfigured: Boolean
        get() = normalizeEndpoint(endpointProvider()) != null

    suspend fun submit(input: FeedbackSubmissionRequest): FeedbackSubmitResult {
        val validationError = validateInput(
            title = input.title,
            content = input.content,
            contact = input.contact,
            images = input.images,
            diagnosticLog = input.diagnosticLog,
        )
        if (validationError != null) {
            return FeedbackSubmitResult.Failure(validationError, retryable = false)
        }

        val endpoint = normalizeEndpoint(endpointProvider())
            ?: return FeedbackSubmitResult.Failure(
                message = "当前构建尚未配置直连反馈中转地址，请先复制脱敏反馈文本或前往 GitHub 提交。",
                retryable = false,
            )

        val payloadJson = encodeRequestJson(input)

        return try {
            withContext(Dispatchers.IO) {
                val httpReq = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "application/json")
                    .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                effectiveClient.newCall(httpReq).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    parseRelayResponse(resp.code, resp.isSuccessful, bodyStr)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            FeedbackSubmitResult.Failure(
                message = "网络连接失败，请检查网络后重试（已为你保留填写内容与截图）",
                retryable = true,
            )
        } catch (_: Throwable) {
            FeedbackSubmitResult.Failure(
                message = "提交时发生异常，请稍后重试或复制反馈内容",
                retryable = true,
            )
        }
    }

    suspend fun fetchThread(
        issueNumber: Int,
        threadToken: String? = null,
        readonly: Boolean = false,
    ): FeedbackThreadFetchResult {
        if (issueNumber <= 0) {
            return FeedbackThreadFetchResult.Failure("反馈编号无效", retryable = false)
        }
        val baseUrl = resolveFeedbackBaseUrl(endpointProvider())
            ?: return FeedbackThreadFetchResult.Failure(
                message = "当前构建尚未配置直连反馈中转地址",
                retryable = false,
            )
        val cleanToken = threadToken?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanToken == null && !readonly) {
            return FeedbackThreadFetchResult.Failure("缺少反馈访问凭据", retryable = false, forbidden = true)
        }
        val targetUrl = if (cleanToken == null) {
            "$baseUrl/$issueNumber?readonly=1"
        } else {
            "$baseUrl/$issueNumber"
        }

        return try {
            withContext(Dispatchers.IO) {
                val builder = Request.Builder()
                    .url(targetUrl)
                    .header("Accept", "application/json")
                    .get()
                if (cleanToken != null) {
                    builder.header("X-Feedback-Token", cleanToken)
                }
                effectiveClient.newCall(builder.build()).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    parseThreadDetailResponse(resp.code, resp.isSuccessful, bodyStr)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            FeedbackThreadFetchResult.Failure("网络连接失败，请稍后重试", retryable = true)
        } catch (_: Throwable) {
            FeedbackThreadFetchResult.Failure("读取反馈详情失败，请稍后重试", retryable = true)
        }
    }

    suspend fun postComment(
        issueNumber: Int,
        threadToken: String,
        content: String,
        version: String,
        images: List<FeedbackImageAttachment> = emptyList(),
        client: String = "android",
    ): FeedbackCommentPostResult {
        if (issueNumber <= 0) {
            return FeedbackCommentPostResult.Failure("反馈编号无效", retryable = false)
        }
        val cleanToken = threadToken.trim()
        if (cleanToken.isEmpty()) {
            return FeedbackCommentPostResult.Failure("缺少反馈凭据，仅支持只读查看", retryable = false)
        }
        val cleanContent = content.trim()
        if (cleanContent.length < MIN_REPLY_LEN) {
            return FeedbackCommentPostResult.Failure("请至少输入 $MIN_REPLY_LEN 个字的回复内容", retryable = false)
        }
        if (cleanContent.length > MAX_CONTENT_LEN) {
            return FeedbackCommentPostResult.Failure("回复内容请控制在 $MAX_CONTENT_LEN 字以内", retryable = false)
        }
        validateImages(images)?.let { err ->
            return FeedbackCommentPostResult.Failure(err, retryable = false)
        }
        val baseUrl = resolveFeedbackBaseUrl(endpointProvider())
            ?: return FeedbackCommentPostResult.Failure("当前构建尚未配置直连反馈中转地址", retryable = false)

        val payloadJson = encodeCommentRequestJson(
            content = cleanContent,
            version = version,
            client = client,
            images = images,
        )

        return try {
            withContext(Dispatchers.IO) {
                val httpReq = Request.Builder()
                    .url("$baseUrl/$issueNumber/comments")
                    .header("Accept", "application/json")
                    .header("X-Feedback-Token", cleanToken)
                    .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                effectiveClient.newCall(httpReq).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    parseCommentPostResponse(resp.code, resp.isSuccessful, bodyStr)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            FeedbackCommentPostResult.Failure("网络连接失败，请检查网络后重试", retryable = true)
        } catch (_: Throwable) {
            FeedbackCommentPostResult.Failure("发送回复失败，请稍后重试", retryable = true)
        }
    }

    suspend fun syncThreads(items: List<FeedbackSyncQueryItem>): FeedbackSyncResult {
        val cleaned = items
            .filter { it.issueNumber > 0 && it.threadToken.isNotBlank() }
            .distinctBy { it.issueNumber }
            .take(MAX_SYNC_ITEMS)
        if (cleaned.isEmpty()) {
            return FeedbackSyncResult.Success(emptyList())
        }
        val baseUrl = resolveFeedbackBaseUrl(endpointProvider())
            ?: return FeedbackSyncResult.Failure("当前构建尚未配置直连反馈中转地址", retryable = false)
        val payloadJson = encodeSyncRequestJson(cleaned)

        return try {
            withContext(Dispatchers.IO) {
                val httpReq = Request.Builder()
                    .url("$baseUrl/sync")
                    .header("Accept", "application/json")
                    .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                effectiveClient.newCall(httpReq).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    parseSyncResponse(resp.code, resp.isSuccessful, bodyStr)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            FeedbackSyncResult.Failure("网络连接失败，同步未完成", retryable = true)
        } catch (_: Throwable) {
            FeedbackSyncResult.Failure("同步反馈状态失败", retryable = true)
        }
    }

    companion object {
        const val MIN_CONTENT_LEN: Int = 5
        const val MIN_REPLY_LEN: Int = 2
        const val MAX_CONTENT_LEN: Int = 2000
        const val MAX_SYNC_ITEMS: Int = 20
        const val MAX_TITLE_LEN: Int = 100
        const val MAX_CONTACT_LEN: Int = 100
        const val MAX_DIAGNOSTIC_LOG_LEN: Int = 16_000
        const val MAX_IMAGE_COUNT: Int = 3
        const val MAX_IMAGE_BYTES: Int = 800 * 1024
        val ALLOWED_IMAGE_MIMES: Set<String> = setOf(
            "image/jpeg",
            "image/png",
            "image/webp",
        )
        internal const val TIMEOUT_SEC: Long = 30L
        private const val MAX_IMAGE_BASE64_CHARS: Int = ((MAX_IMAGE_BYTES + 2) / 3) * 4
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
            .connectTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()

        fun normalizeEndpoint(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val parsed = trimmed.toHttpUrlOrNull() ?: return null
            if (parsed.scheme != "https" && parsed.scheme != "http") return null
            return parsed.toString()
        }

        fun resolveFeedbackBaseUrl(raw: String?): String? {
            val normalized = normalizeEndpoint(raw) ?: return null
            val parsed = normalized.toHttpUrlOrNull() ?: return null
            val cleanBase = normalized.trimEnd('/')
            val path = parsed.encodedPath.trimEnd('/')
            return when {
                path.isEmpty() -> "$cleanBase/v1/feedback"
                path.endsWith("/v1/feedback") -> cleanBase
                else -> cleanBase
            }
        }

        fun validateInput(
            title: String,
            content: String,
            contact: String = "",
            images: List<FeedbackImageAttachment> = emptyList(),
            diagnosticLog: String = "",
        ): String? {
            val cleanContent = content.trim()
            if (cleanContent.length < MIN_CONTENT_LEN) {
                return "请至少输入 $MIN_CONTENT_LEN 个字的反馈内容"
            }
            if (cleanContent.length > MAX_CONTENT_LEN) {
                return "反馈内容请控制在 $MAX_CONTENT_LEN 字以内"
            }
            if (title.trim().length > MAX_TITLE_LEN) {
                return "标题请控制在 $MAX_TITLE_LEN 字以内"
            }
            if (contact.trim().length > MAX_CONTACT_LEN) {
                return "联系方式请控制在 $MAX_CONTACT_LEN 字以内"
            }
            if (diagnosticLog.trim().length > MAX_DIAGNOSTIC_LOG_LEN) {
                return "诊断日志请控制在 $MAX_DIAGNOSTIC_LOG_LEN 字以内"
            }
            validateImages(images)?.let { return it }
            return null
        }

        fun validateImages(images: List<FeedbackImageAttachment>): String? {
            if (images.size > MAX_IMAGE_COUNT) {
                return "最多只能上传 $MAX_IMAGE_COUNT 张截图"
            }
            val maxKb = MAX_IMAGE_BYTES / 1024
            images.forEachIndexed { index, img ->
                val label = "第 ${index + 1} 张截图"
                val mime = img.mimeType.trim().lowercase(Locale.ROOT)
                if (mime !in ALLOWED_IMAGE_MIMES) {
                    return "$label 格式不支持，仅支持 JPG、PNG 或 WebP 图片"
                }
                if (img.sizeBytes <= 0) {
                    return "$label 内容为空，请重新选择"
                }
                if (img.sizeBytes > MAX_IMAGE_BYTES) {
                    return "$label 超过 $maxKb KB 上限，请换一张较小的图片"
                }
                val rawBase64 = img.dataBase64.trim()
                if (rawBase64.isEmpty()) {
                    return "$label 数据为空，请重新选择"
                }
                if (rawBase64.startsWith("data:", ignoreCase = true)) {
                    return "$label 编码格式无效，请重新选择"
                }
                if (rawBase64.length > MAX_IMAGE_BASE64_CHARS) {
                    return "$label 超过 $maxKb KB 上限，请换一张较小的图片"
                }
                val decoded = try {
                    Base64.getDecoder().decode(rawBase64)
                } catch (_: IllegalArgumentException) {
                    return "$label 编码数据损坏，请移除后重新选择"
                }
                if (decoded.isEmpty()) {
                    return "$label 内容为空，请重新选择"
                }
                if (decoded.size > MAX_IMAGE_BYTES) {
                    return "$label 超过 $maxKb KB 上限，请换一张较小的图片"
                }
            }
            return null
        }

        fun buildClipboardFallbackText(input: FeedbackSubmissionRequest): String = buildString {
            appendLine("【${input.kind.label}】${input.title.trim().ifEmpty { "应用内反馈" }}")
            appendLine()
            appendLine(input.content.trim())
            if (input.images.isNotEmpty()) {
                appendLine()
                appendLine("（本地已选择 ${input.images.size} 张截图，复制文本不含图片，请手动补充截图）")
            }
            if (input.includeEnv && input.environment.isNotBlank()) {
                appendLine()
                appendLine("--- 运行环境（已脱敏）---")
                appendLine(input.environment.trim())
            }
            if (input.diagnosticLog.isNotBlank()) {
                appendLine()
                appendLine("--- 脱敏诊断日志 ---")
                appendLine(input.diagnosticLog.trim())
            }
            if (input.contact.isNotBlank()) {
                appendLine()
                append("联系方式：${input.contact.trim()}")
            }
        }

        internal fun encodeRequestJson(input: FeedbackSubmissionRequest): String = buildString {
            append('{')
            append("\"kind\":"); appendJsonString(input.kind.wireValue); append(',')
            append("\"title\":"); appendJsonString(input.title.trim()); append(',')
            append("\"content\":"); appendJsonString(input.content.trim()); append(',')
            append("\"contact\":"); appendJsonString(input.contact.trim()); append(',')
            append("\"client\":"); appendJsonString(input.client.trim().ifEmpty { "android" }); append(',')
            append("\"version\":"); appendJsonString(input.version.trim()); append(',')
            append("\"environment\":"); appendJsonString(if (input.includeEnv) input.environment.trim() else ""); append(',')
            append("\"includeEnv\":"); append(if (input.includeEnv) "true" else "false"); append(',')
            append("\"website\":\"\"")
            val cleanDiagnosticLog = input.diagnosticLog.trim()
            if (cleanDiagnosticLog.isNotEmpty()) {
                append(",\"diagnosticLog\":"); appendJsonString(cleanDiagnosticLog)
            }
            if (input.images.isNotEmpty()) {
                append(",\"images\":[")
                input.images.forEachIndexed { index, img ->
                    if (index > 0) append(',')
                    val mime = img.mimeType.trim().lowercase(Locale.ROOT)
                    val ext = extensionForMime(mime)
                    val safeName = img.name.trim().take(80).ifEmpty { "screenshot_${index + 1}.$ext" }
                    append('{')
                    append("\"name\":"); appendJsonString(safeName); append(',')
                    append("\"mimeType\":"); appendJsonString(mime); append(',')
                    append("\"dataBase64\":"); appendJsonString(img.dataBase64.trim())
                    append('}')
                }
                append(']')
            }
            append('}')
        }

        internal fun parseRelayResponse(
            statusCode: Int,
            isSuccessful: Boolean,
            bodyStr: String,
        ): FeedbackSubmitResult {
            val obj = SimpleJsonCodec.parseObjectOrNull(bodyStr)
            val message = obj?.optString("message") ?: extractJsonString(bodyStr, "message")
            val error = obj?.optString("error") ?: extractJsonString(bodyStr, "error")
            val issueNumber = obj?.optInt("issueNumber") ?: extractJsonInt(bodyStr, "issueNumber")
            val issueUrl = obj?.optString("issueUrl") ?: extractJsonString(bodyStr, "issueUrl")
            val threadToken = obj?.optString("threadToken")?.trim()?.takeIf { it.isNotEmpty() }
            val createdAt = obj?.optString("createdAt")?.trim()?.takeIf { it.isNotEmpty() }
            val imageCount = (obj?.optInt("imageCount") ?: extractJsonInt(bodyStr, "imageCount") ?: 0).coerceAtLeast(0)
            val hasDiagnosticLog = obj?.optBoolean("hasDiagnosticLog") ?: extractJsonBoolean(bodyStr, "hasDiagnosticLog") ?: false

            if (isSuccessful) {
                val okMessage = message?.takeIf { it.isNotBlank() }
                    ?: when {
                        issueNumber != null && imageCount > 0 ->
                            "反馈已提交（#$issueNumber，含 $imageCount 张截图），感谢你的帮助！"

                        issueNumber != null ->
                            "反馈已提交（#$issueNumber），感谢你的帮助！"

                        imageCount > 0 ->
                            "反馈已提交成功（含 $imageCount 张截图），感谢你的帮助！"

                        else ->
                            "反馈已提交成功，感谢你的帮助！"
                    }
                return FeedbackSubmitResult.Success(
                    issueNumber = issueNumber,
                    issueUrl = issueUrl,
                    message = okMessage,
                    imageCount = imageCount,
                    hasDiagnosticLog = hasDiagnosticLog,
                    threadToken = threadToken,
                    createdAt = createdAt,
                )
            }

            val errMessage = error?.takeIf { it.isNotBlank() } ?: when (statusCode) {
                400 -> "提交内容或截图格式不符合要求，请检查后重试"
                413 -> "提交内容或截图体积过大，请减少截图或精简内容后重试"
                429 -> "提交过于频繁，请稍后再试"
                503 -> "反馈服务暂未就绪，请稍后再试"
                else -> "提交失败（HTTP $statusCode），请稍后重试"
            }
            return FeedbackSubmitResult.Failure(
                message = errMessage,
                retryable = statusCode >= 500 || statusCode == 429,
            )
        }

        internal fun encodeCommentRequestJson(
            content: String,
            version: String,
            client: String = "android",
            images: List<FeedbackImageAttachment> = emptyList(),
        ): String = buildString {
            append('{')
            append("\"content\":"); appendEscapedJsonString(content.trim()); append(',')
            append("\"client\":"); appendEscapedJsonString(client.trim().ifEmpty { "android" }); append(',')
            append("\"version\":"); appendEscapedJsonString(version.trim()); append(',')
            append("\"website\":\"\"")
            if (images.isNotEmpty()) {
                append(",\"images\":[")
                images.forEachIndexed { index, img ->
                    if (index > 0) append(',')
                    val mime = img.mimeType.trim().lowercase(Locale.ROOT)
                    val ext = extensionForMime(mime)
                    val safeName = img.name.trim().take(80).ifEmpty { "reply_${index + 1}.$ext" }
                    append('{')
                    append("\"name\":"); appendEscapedJsonString(safeName); append(',')
                    append("\"mimeType\":"); appendEscapedJsonString(mime); append(',')
                    append("\"dataBase64\":"); appendEscapedJsonString(img.dataBase64.trim())
                    append('}')
                }
                append(']')
            }
            append('}')
        }

        internal fun encodeSyncRequestJson(items: List<FeedbackSyncQueryItem>): String = buildString {
            append("{\"items\":[")
            items.forEachIndexed { index, item ->
                if (index > 0) append(',')
                append("{\"issueNumber\":"); append(item.issueNumber)
                append(",\"threadToken\":"); appendEscapedJsonString(item.threadToken.trim())
                append('}')
            }
            append("]}")
        }

        internal fun parseThreadDetailResponse(
            statusCode: Int,
            isSuccessful: Boolean,
            bodyStr: String,
        ): FeedbackThreadFetchResult {
            val root = SimpleJsonCodec.parseObjectOrNull(bodyStr)
            if (!isSuccessful || root == null) {
                val err = root?.optString("error")?.takeIf { it.isNotBlank() } ?: when (statusCode) {
                    401, 403 -> "无权访问该反馈凭据"
                    404 -> "未找到对应的反馈记录"
                    429 -> "查询过于频繁，请稍后再试"
                    else -> "读取反馈失败（HTTP $statusCode）"
                }
                return FeedbackThreadFetchResult.Failure(
                    message = err,
                    retryable = statusCode >= 500 || statusCode == 429,
                    notFound = statusCode == 404,
                    forbidden = statusCode == 401 || statusCode == 403,
                )
            }
            val issueObj = root["issue"].asJsonObject()
                ?: return FeedbackThreadFetchResult.Failure("服务端返回格式无效", retryable = false)
            val issueNumber = issueObj.optInt("issueNumber") ?: 0
            if (issueNumber <= 0) {
                return FeedbackThreadFetchResult.Failure("服务端返回缺少工单编号", retryable = false)
            }
            val kind = when (issueObj.optString("kind")?.lowercase(Locale.ROOT)) {
                "feature" -> FeedbackKind.FEATURE
                "question" -> FeedbackKind.QUESTION
                else -> FeedbackKind.BUG
            }
            val issue = FeedbackIssueDetail(
                issueNumber = issueNumber,
                issueUrl = issueObj.optString("issueUrl"),
                title = issueObj.optString("title").orEmpty(),
                kind = kind,
                state = issueObj.optString("state") ?: "open",
                locked = issueObj.optBoolean("locked") ?: false,
                canReply = issueObj.optBoolean("canReply") ?: false,
                bodyText = issueObj.optString("bodyText").orEmpty(),
                images = issueObj.optStringList("images"),
                hasDiagnosticLog = issueObj.optBoolean("hasDiagnosticLog") ?: false,
                createdAt = issueObj.optString("createdAt").orEmpty(),
                updatedAt = issueObj.optString("updatedAt").orEmpty(),
            )
            val comments = root["comments"].asJsonArray()
                ?.mapNotNull { parseCommentObject(it.asJsonObject()) }
                .orEmpty()
            return FeedbackThreadFetchResult.Success(FeedbackThreadDetail(issue = issue, comments = comments))
        }

        internal fun parseCommentPostResponse(
            statusCode: Int,
            isSuccessful: Boolean,
            bodyStr: String,
        ): FeedbackCommentPostResult {
            val root = SimpleJsonCodec.parseObjectOrNull(bodyStr)
            if (!isSuccessful || root == null) {
                val err = root?.optString("error")?.takeIf { it.isNotBlank() } ?: when (statusCode) {
                    401, 403 -> "反馈凭据无效，无法追加回复"
                    409 -> "该反馈已关闭，如有新问题请提交新反馈"
                    413 -> "截图或回复内容体积过大"
                    429 -> "回复过于频繁，请稍后再试"
                    503 -> "当前反馈服务暂不支持追评或图片存储未就绪"
                    else -> "发送回复失败（HTTP $statusCode）"
                }
                return FeedbackCommentPostResult.Failure(
                    message = err,
                    retryable = statusCode >= 500 || statusCode == 429,
                    closedOrLocked = statusCode == 409,
                )
            }
            val comment = parseCommentObject(root["comment"].asJsonObject())
                ?: return FeedbackCommentPostResult.Failure("回复已提交但响应解析失败", retryable = false)
            val message = root.optString("message")?.takeIf { it.isNotBlank() } ?: "回复已发送"
            return FeedbackCommentPostResult.Success(comment = comment, message = message)
        }

        internal fun parseSyncResponse(
            statusCode: Int,
            isSuccessful: Boolean,
            bodyStr: String,
        ): FeedbackSyncResult {
            val root = SimpleJsonCodec.parseObjectOrNull(bodyStr)
            if (!isSuccessful || root == null) {
                val err = root?.optString("error")?.takeIf { it.isNotBlank() } ?: "同步失败（HTTP $statusCode）"
                return FeedbackSyncResult.Failure(
                    message = err,
                    retryable = statusCode >= 500 || statusCode == 429,
                )
            }
            val items = root["items"].asJsonArray()?.mapNotNull { raw ->
                val obj = raw.asJsonObject() ?: return@mapNotNull null
                val issueNumber = obj.optInt("issueNumber") ?: return@mapNotNull null
                if (issueNumber <= 0) return@mapNotNull null
                FeedbackSyncSummary(
                    issueNumber = issueNumber,
                    title = obj.optString("title").orEmpty(),
                    state = obj.optString("state") ?: "open",
                    locked = obj.optBoolean("locked") ?: false,
                    commentCount = (obj.optInt("commentCount") ?: 0).coerceAtLeast(0),
                    latestCommentId = obj.optLong("latestCommentId"),
                    latestCommentAt = obj.optString("latestCommentAt"),
                    latestCommentRole = obj.optString("latestCommentRole")?.let { FeedbackAuthorRole.fromWire(it) },
                    latestCommentPreview = obj.optString("latestCommentPreview"),
                    latestOtherCommentId = obj.optLong("latestOtherCommentId"),
                    latestOtherCommentAt = obj.optString("latestOtherCommentAt"),
                    latestOtherCommentRole = obj.optString("latestOtherCommentRole")?.let { FeedbackAuthorRole.fromWire(it) },
                    latestOtherCommentPreview = obj.optString("latestOtherCommentPreview"),
                )
            }.orEmpty()
            return FeedbackSyncResult.Success(items)
        }

        private fun parseCommentObject(obj: Map<String, Any?>?): FeedbackCommentItem? {
            obj ?: return null
            val role = FeedbackAuthorRole.fromWire(obj.optString("authorRole"))
            return FeedbackCommentItem(
                id = obj.optLong("id") ?: 0L,
                authorRole = role,
                authorLabel = obj.optString("authorLabel")?.takeIf { it.isNotBlank() } ?: role.defaultLabel,
                bodyText = obj.optString("bodyText").orEmpty(),
                images = obj.optStringList("images"),
                createdAt = obj.optString("createdAt").orEmpty(),
            )
        }

        private fun extensionForMime(mimeType: String): String = when (mimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }

        private fun StringBuilder.appendJsonString(value: String) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            append("\\u")
                            append(ch.code.toString(16).padStart(4, '0'))
                        } else {
                            append(ch)
                        }
                    }
                }
            }
            append('"')
        }

        private fun extractJsonString(json: String, key: String): String? {
            val keyToken = "\"$key\""
            val keyIndex = json.indexOf(keyToken)
            if (keyIndex < 0) return null
            val colonIndex = json.indexOf(':', keyIndex + keyToken.length)
            if (colonIndex < 0) return null
            var i = colonIndex + 1
            while (i < json.length && json[i].isWhitespace()) i++
            if (i >= json.length || json[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < json.length) {
                val ch = json[i]
                if (ch == '\\' && i + 1 < json.length) {
                    val next = json[i + 1]
                    when (next) {
                        '"' -> { sb.append('"'); i += 2 }
                        '\\' -> { sb.append('\\'); i += 2 }
                        '/' -> { sb.append('/'); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'u' -> {
                            if (i + 5 < json.length) {
                                val hex = json.substring(i + 2, i + 6).toIntOrNull(16)
                                if (hex != null) sb.append(hex.toChar())
                                i += 6
                            } else {
                                i += 2
                            }
                        }
                        else -> { sb.append(next); i += 2 }
                    }
                } else if (ch == '"') {
                    return sb.toString()
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return null
        }

        private fun extractJsonInt(json: String, key: String): Int? {
            val keyToken = "\"$key\""
            val keyIndex = json.indexOf(keyToken)
            if (keyIndex < 0) return null
            val colonIndex = json.indexOf(':', keyIndex + keyToken.length)
            if (colonIndex < 0) return null
            var i = colonIndex + 1
            while (i < json.length && json[i].isWhitespace()) i++
            val start = i
            while (i < json.length && json[i].isDigit()) i++
            if (i == start) return null
            return json.substring(start, i).toIntOrNull()
        }

        private fun extractJsonBoolean(json: String, key: String): Boolean? {
            val keyToken = "\"$key\""
            val keyIndex = json.indexOf(keyToken)
            if (keyIndex < 0) return null
            val colonIndex = json.indexOf(':', keyIndex + keyToken.length)
            if (colonIndex < 0) return null
            var i = colonIndex + 1
            while (i < json.length && json[i].isWhitespace()) i++
            return when {
                json.startsWith("true", startIndex = i) -> true
                json.startsWith("false", startIndex = i) -> false
                else -> null
            }
        }
    }
}
