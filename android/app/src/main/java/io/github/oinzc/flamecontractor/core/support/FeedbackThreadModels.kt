package io.github.oinzc.flamecontractor.core.support

enum class FeedbackAuthorRole(val wireValue: String, val defaultLabel: String) {
    USER(wireValue = "user", defaultLabel = "我"),
    MAINTAINER(wireValue = "maintainer", defaultLabel = "作者"),
    COMMUNITY(wireValue = "community", defaultLabel = "社区用户"),
    ;

    companion object {
        fun fromWire(raw: String?): FeedbackAuthorRole = when (raw?.trim()?.lowercase()) {
            "user" -> USER
            "maintainer" -> MAINTAINER
            else -> COMMUNITY
        }
    }
}

data class FeedbackCommentItem(
    val id: Long,
    val authorRole: FeedbackAuthorRole,
    val authorLabel: String,
    val bodyText: String,
    val images: List<String> = emptyList(),
    val createdAt: String = "",
)

data class FeedbackIssueDetail(
    val issueNumber: Int,
    val issueUrl: String? = null,
    val title: String,
    val kind: FeedbackKind = FeedbackKind.BUG,
    val state: String = "open",
    val locked: Boolean = false,
    val canReply: Boolean = false,
    val bodyText: String = "",
    val images: List<String> = emptyList(),
    val hasDiagnosticLog: Boolean = false,
    val createdAt: String = "",
    val updatedAt: String = "",
)

data class FeedbackThreadDetail(
    val issue: FeedbackIssueDetail,
    val comments: List<FeedbackCommentItem> = emptyList(),
)

data class FeedbackSyncQueryItem(
    val issueNumber: Int,
    val threadToken: String,
)

data class FeedbackSyncSummary(
    val issueNumber: Int,
    val title: String,
    val state: String,
    val locked: Boolean,
    val commentCount: Int,
    val latestCommentId: Long? = null,
    val latestCommentAt: String? = null,
    val latestCommentRole: FeedbackAuthorRole? = null,
    val latestCommentPreview: String? = null,
    val latestOtherCommentId: Long? = null,
    val latestOtherCommentAt: String? = null,
    val latestOtherCommentRole: FeedbackAuthorRole? = null,
    val latestOtherCommentPreview: String? = null,
)

data class LocalFeedbackThread(
    val issueNumber: Int,
    val threadToken: String? = null,
    val title: String,
    val kind: FeedbackKind = FeedbackKind.BUG,
    val issueUrl: String? = null,
    val state: String = "open",
    val locked: Boolean = false,
    val createdAt: String = "",
    val updatedAt: String = "",
    val lastSyncedAtEpochMs: Long = 0L,
    val commentCount: Int = 0,
    val lastSeenOtherCommentId: Long = 0L,
    val latestOtherCommentId: Long = 0L,
    val latestOtherCommentRole: FeedbackAuthorRole? = null,
    val latestOtherCommentPreview: String? = null,
    val latestOtherCommentAt: String? = null,
    val notifiedOtherCommentId: Long = 0L,
) {
    val hasUnread: Boolean
        get() = latestOtherCommentId > lastSeenOtherCommentId

    val canReply: Boolean
        get() = !threadToken.isNullOrBlank() && state == "open" && !locked

    val isTrackableOpen: Boolean
        get() = !threadToken.isNullOrBlank() && state.equals("open", ignoreCase = true)

    val isReadOnlyFollowed: Boolean
        get() = threadToken.isNullOrBlank()
}

sealed class FeedbackThreadFetchResult {
    data class Success(val detail: FeedbackThreadDetail) : FeedbackThreadFetchResult()
    data class Failure(
        val message: String,
        val retryable: Boolean = true,
        val notFound: Boolean = false,
        val forbidden: Boolean = false,
    ) : FeedbackThreadFetchResult()
}

sealed class FeedbackCommentPostResult {
    data class Success(
        val comment: FeedbackCommentItem,
        val message: String,
    ) : FeedbackCommentPostResult()

    data class Failure(
        val message: String,
        val retryable: Boolean = true,
        val closedOrLocked: Boolean = false,
    ) : FeedbackCommentPostResult()
}

sealed class FeedbackSyncResult {
    data class Success(val items: List<FeedbackSyncSummary>) : FeedbackSyncResult()
    data class Failure(
        val message: String,
        val retryable: Boolean = true,
    ) : FeedbackSyncResult()
}

/**
 * 零外部依赖的纯 Kotlin JSON 解析与编码器（规避 Android JVM 单测下 org.json 空桩问题）。
 */
internal object SimpleJsonCodec {

    fun parseObjectOrNull(raw: String): Map<String, Any?>? =
        parseOrNull(raw).asJsonObject()

    fun parseArrayOrNull(raw: String): List<Any?>? =
        parseOrNull(raw).asJsonArray()

    fun parseOrNull(raw: String): Any? {
        val parser = Parser(raw)
        return runCatching {
            val value = parser.readValue()
            parser.skipWhitespace()
            if (parser.isAtEnd()) value else null
        }.getOrNull()
    }

    fun StringBuilder.appendEscapedJsonString(value: String) {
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

    fun Any?.asJsonObject(): Map<String, Any?>? {
        @Suppress("UNCHECKED_CAST")
        return this as? Map<String, Any?>
    }

    fun Any?.asJsonArray(): List<Any?>? {
        @Suppress("UNCHECKED_CAST")
        return this as? List<Any?>
    }

    fun Map<String, Any?>.optString(key: String): String? =
        this[key] as? String

    fun Map<String, Any?>.optInt(key: String): Int? = when (val v = this[key]) {
        is Long -> v.toInt()
        is Int -> v
        is Double -> v.toInt()
        else -> null
    }

    fun Map<String, Any?>.optLong(key: String): Long? = when (val v = this[key]) {
        is Long -> v
        is Int -> v.toLong()
        is Double -> v.toLong()
        else -> null
    }

    fun Map<String, Any?>.optBoolean(key: String): Boolean? =
        this[key] as? Boolean

    fun Map<String, Any?>.optStringList(key: String): List<String> =
        this[key].asJsonArray()?.mapNotNull { it as? String }.orEmpty()

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) {
                pos++
            }
        }

        fun readValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) error("Unexpected EOF")
            return when (val ch = src[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> error("Unexpected char '$ch' at $pos")
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') error("Expected key at $pos")
                val key = readString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') error("Expected ':' at $pos")
                pos++
                val value = readValue()
                map[key] = value
                skipWhitespace()
                if (pos >= src.length) error("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
            error("Unterminated object")
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list.add(readValue())
                skipWhitespace()
                if (pos >= src.length) error("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
            error("Unterminated array")
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) error("Invalid unicode escape")
                                val code = src.substring(pos, pos + 4).toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun readLiteral(token: String, value: Any?): Any? {
            if (!src.startsWith(token, startIndex = pos)) error("Expected $token")
            pos += token.length
            return value
        }

        private fun readNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            var isFloat = false
            while (pos < src.length) {
                val ch = src[pos]
                when {
                    ch in '0'..'9' -> pos++
                    ch == '.' || ch == 'e' || ch == 'E' -> {
                        isFloat = true
                        pos++
                        if ((ch == 'e' || ch == 'E') && pos < src.length && (src[pos] == '+' || src[pos] == '-')) {
                            pos++
                        }
                    }
                    else -> break
                }
            }
            val rawNum = src.substring(start, pos)
            return if (isFloat) rawNum.toDouble() else rawNum.toLong()
        }
    }
}
