package io.github.oinzc.flamecontractor.core.support

sealed interface FeedbackMarkdownBlock {
    data class Heading(val level: Int, val inlines: List<FeedbackInlineNode>) : FeedbackMarkdownBlock
    data class Paragraph(val inlines: List<FeedbackInlineNode>) : FeedbackMarkdownBlock
    data class BulletListItem(val inlines: List<FeedbackInlineNode>) : FeedbackMarkdownBlock
    data class OrderedListItem(val marker: String, val inlines: List<FeedbackInlineNode>) : FeedbackMarkdownBlock
    data class Quote(val lines: List<List<FeedbackInlineNode>>) : FeedbackMarkdownBlock
    data class CodeBlock(val code: String) : FeedbackMarkdownBlock
    data object Divider : FeedbackMarkdownBlock
}

sealed interface FeedbackInlineNode {
    data class Text(val text: String) : FeedbackInlineNode
    data class Bold(val children: List<FeedbackInlineNode>) : FeedbackInlineNode
    data class Italic(val children: List<FeedbackInlineNode>) : FeedbackInlineNode
    data class Code(val text: String) : FeedbackInlineNode
    data class Link(val label: String, val url: String) : FeedbackInlineNode
}

private const val MAX_INLINE_NESTING_DEPTH = 4
internal const val MAX_MARKDOWN_PARSE_LENGTH = 24_000

private val WHITESPACE_RUN_REGEX = Regex("""\s+""")
private val TRUNCATED_LINK_TAIL_REGEX = Regex("""\[([^\[\]\n]+)\]\(https?://[^\s)]*…?\s*$""")
private val TRAILING_TRUNCATED_MARKERS_REGEX = Regex("""\*\*|__|`""")

/**
 * 面向「问题反馈与建议」讨论气泡的零依赖安全 Markdown 解析器：
 * - 支持标题（#～####）、加粗（**text** / __text__）、斜体（*text*）、行内代码、安全 http(s) 链接、无序/有序列表、引用块、分隔线与围栏代码块；
 * - 显式拦截 javascript:/data:/file: 等非 HTTP(S) 链接协议；
 * - 全程采用线性扫描（无回溯正则、无二次方行内扫描），并为超长正文提供解析预算上限与纯文本降级。
 */
fun parseFeedbackMarkdown(raw: String): List<FeedbackMarkdownBlock> {
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
    if (normalized.isBlank()) return emptyList()

    if (normalized.length > MAX_MARKDOWN_PARSE_LENGTH) {
        return normalized
            .split("\n\n")
            .mapNotNull { chunk ->
                val trimmed = chunk.trim()
                if (trimmed.isEmpty()) null else FeedbackMarkdownBlock.Paragraph(listOf(FeedbackInlineNode.Text(trimmed)))
            }
    }

    val lines = normalized.split('\n')
    val blocks = mutableListOf<FeedbackMarkdownBlock>()
    val paragraphBuffer = mutableListOf<String>()

    fun flushParagraph() {
        if (paragraphBuffer.isEmpty()) return
        val joined = paragraphBuffer.joinToString("\n").trim()
        paragraphBuffer.clear()
        if (joined.isNotEmpty()) {
            blocks.add(FeedbackMarkdownBlock.Paragraph(parseFeedbackInlines(joined)))
        }
    }

    var idx = 0
    while (idx < lines.size) {
        val line = lines[idx]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            flushParagraph()
            idx++
            continue
        }

        val openFence = parseCodeFenceLine(line)
        if (openFence != null) {
            flushParagraph()
            val codeLines = mutableListOf<String>()
            idx++
            while (idx < lines.size) {
                val closeFence = parseCodeFenceLine(lines[idx])
                if (closeFence != null && closeFence.length >= openFence.length && closeFence.info.isEmpty()) {
                    idx++
                    break
                }
                codeLines.add(lines[idx])
                idx++
            }
            val codeText = codeLines.joinToString("\n").trimEnd()
            if (codeText.isNotEmpty()) {
                blocks.add(FeedbackMarkdownBlock.CodeBlock(codeText))
            }
            continue
        }

        if (isDividerLine(line)) {
            flushParagraph()
            blocks.add(FeedbackMarkdownBlock.Divider)
            idx++
            continue
        }

        val heading = parseHeadingLine(line)
        if (heading != null) {
            flushParagraph()
            blocks.add(FeedbackMarkdownBlock.Heading(heading.first, parseFeedbackInlines(heading.second)))
            idx++
            continue
        }

        val quoteFirst = parseQuoteLine(line)
        if (quoteFirst != null) {
            flushParagraph()
            val quoteLines = mutableListOf<List<FeedbackInlineNode>>()
            while (idx < lines.size) {
                val quoteText = parseQuoteLine(lines[idx]) ?: break
                if (quoteText.isNotEmpty()) {
                    quoteLines.add(parseFeedbackInlines(quoteText))
                }
                idx++
            }
            if (quoteLines.isNotEmpty()) {
                blocks.add(FeedbackMarkdownBlock.Quote(quoteLines))
            }
            continue
        }

        val bulletText = parseBulletListLine(line)
        if (bulletText != null) {
            flushParagraph()
            blocks.add(FeedbackMarkdownBlock.BulletListItem(parseFeedbackInlines(bulletText)))
            idx++
            continue
        }

        val ordered = parseOrderedListLine(line)
        if (ordered != null) {
            flushParagraph()
            blocks.add(FeedbackMarkdownBlock.OrderedListItem(ordered.first, parseFeedbackInlines(ordered.second)))
            idx++
            continue
        }

        paragraphBuffer.add(line)
        idx++
    }

    flushParagraph()
    return blocks
}

private data class CodeFenceInfo(val length: Int, val info: String)

private fun skipLeadingSpaces(line: String, maxSpaces: Int): Int {
    var i = 0
    val limit = minOf(line.length, maxSpaces)
    while (i < limit && line[i] == ' ') i++
    return i
}

private fun parseCodeFenceLine(line: String): CodeFenceInfo? {
    var i = skipLeadingSpaces(line, 3)
    val start = i
    while (i < line.length && line[i] == '`') i++
    val fenceLen = i - start
    if (fenceLen < 3) return null
    val info = line.substring(i).trim()
    return CodeFenceInfo(fenceLen, info)
}

private fun isDividerLine(line: String): Boolean {
    var i = skipLeadingSpaces(line, 3)
    if (i >= line.length) return false
    val marker = line[i]
    if (marker != '-' && marker != '*' && marker != '_') return false
    var count = 0
    while (i < line.length && line[i] == marker) {
        count++
        i++
    }
    if (count < 3) return false
    while (i < line.length) {
        if (!line[i].isWhitespace()) return false
        i++
    }
    return true
}

private fun parseHeadingLine(line: String): Pair<Int, String>? {
    var i = skipLeadingSpaces(line, 3)
    val hashStart = i
    while (i < line.length && line[i] == '#' && i - hashStart < 6) i++
    val level = i - hashStart
    if (level == 0 || i >= line.length || (line[i] != ' ' && line[i] != '\t')) return null
    while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
    var end = line.length
    while (end > i && line[end - 1].isWhitespace()) end--
    if (end <= i) return null
    var hashTail = end
    while (hashTail > i && line[hashTail - 1] == '#') hashTail--
    if (hashTail < end && (hashTail == i || line[hashTail - 1] == ' ' || line[hashTail - 1] == '\t')) {
        end = hashTail
        while (end > i && line[end - 1].isWhitespace()) end--
    }
    if (end <= i) return null
    return level to line.substring(i, end)
}

private fun parseQuoteLine(line: String): String? {
    var i = skipLeadingSpaces(line, 3)
    if (i >= line.length || line[i] != '>') return null
    i++
    if (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
    return line.substring(i).trim()
}

private fun parseBulletListLine(line: String): String? {
    var i = skipLeadingSpaces(line, 4)
    if (i >= line.length) return null
    val marker = line[i]
    if (marker != '-' && marker != '*' && marker != '•') return null
    i++
    if (i >= line.length || (line[i] != ' ' && line[i] != '\t')) return null
    val content = line.substring(i + 1).trim()
    return content.takeIf { it.isNotEmpty() }
}

private fun parseOrderedListLine(line: String): Pair<String, String>? {
    var i = skipLeadingSpaces(line, 4)
    val digitStart = i
    while (i < line.length && line[i] in '0'..'9') i++
    if (i == digitStart || i >= line.length || line[i] != '.') return null
    val marker = line.substring(digitStart, i + 1)
    i++
    if (i >= line.length || (line[i] != ' ' && line[i] != '\t')) return null
    val content = line.substring(i + 1).trim()
    if (content.isEmpty()) return null
    return marker to content
}

fun parseFeedbackInlines(text: String, depth: Int = 0): List<FeedbackInlineNode> {
    if (text.isEmpty()) return emptyList()
    if (depth >= MAX_INLINE_NESTING_DEPTH) return listOf(FeedbackInlineNode.Text(text))

    val nodes = mutableListOf<FeedbackInlineNode>()
    val plain = StringBuilder()

    fun flushPlain() {
        if (plain.isNotEmpty()) {
            nodes.add(FeedbackInlineNode.Text(plain.toString()))
            plain.clear()
        }
    }

    var i = 0
    val n = text.length
    var nextNewline = -1
    var nextRightBracket = -1
    var nextOpenBracket = -1
    var matchingCloseParen: IntArray? = null
    var matchingCloseParenComputed = false
    var noCodeUntil = -1
    var noDoubleStarUntil = -1
    var noDoubleUnderscoreUntil = -1
    var noSingleStarUntil = -1

    fun ensureMatchingCloseParen(): IntArray? {
        if (!matchingCloseParenComputed) {
            matchingCloseParenComputed = true
            if (text.indexOf("](") >= 0) {
                matchingCloseParen = buildLinkParenCloseMap(text)
            }
        }
        return matchingCloseParen
    }

    fun currentLineEnd(pos: Int): Int {
        if (nextNewline <= pos) {
            val found = text.indexOf('\n', startIndex = pos + 1)
            nextNewline = if (found < 0) n else found
        }
        return nextNewline
    }

    while (i < n) {
        val ch = text[i]

        // 1) 行内代码 `code`
        if (ch == '`' && i >= noCodeUntil) {
            val lineEnd = currentLineEnd(i)
            val close = text.indexOf('`', startIndex = i + 1)
            if (close < 0 || close >= lineEnd) {
                noCodeUntil = lineEnd
            } else if (close > i + 1) {
                flushPlain()
                nodes.add(FeedbackInlineNode.Code(text.substring(i + 1, close)))
                i = close + 1
                continue
            }
        }

        // 2) 加粗 **...** 或 __...__
        if ((ch == '*' && i + 1 < n && text[i + 1] == '*') || (ch == '_' && i + 1 < n && text[i + 1] == '_')) {
            val isStar = ch == '*'
            val blockedUntil = if (isStar) noDoubleStarUntil else noDoubleUnderscoreUntil
            if (i >= blockedUntil) {
                val lineEnd = currentLineEnd(i)
                val marker = if (isStar) "**" else "__"
                val close = findClosingMarker(text, marker, startIndex = i + 2, limit = lineEnd)
                if (close < 0) {
                    if (isStar) noDoubleStarUntil = lineEnd else noDoubleUnderscoreUntil = lineEnd
                } else if (close > i + 2) {
                    val inner = text.substring(i + 2, close)
                    if (inner.isNotBlank()) {
                        flushPlain()
                        nodes.add(FeedbackInlineNode.Bold(parseFeedbackInlines(inner, depth + 1)))
                        i = close + 2
                        continue
                    }
                }
            }
        }

        // 3) 链接 [label](url)（单调指针确保未闭合 `[` 场景严格 O(n)）
        if (ch == '[') {
            val lineEnd = currentLineEnd(i)
            if (nextRightBracket <= i) {
                val found = text.indexOf(']', startIndex = i + 1)
                nextRightBracket = if (found < 0) n else found
            }
            if (nextOpenBracket <= i) {
                val found = text.indexOf('[', startIndex = i + 1)
                nextOpenBracket = if (found < 0) n else found
            }
            if (nextRightBracket > i + 1 &&
                nextRightBracket < lineEnd &&
                nextRightBracket < nextOpenBracket &&
                nextRightBracket + 1 < lineEnd &&
                text[nextRightBracket + 1] == '('
            ) {
                val closeMap = ensureMatchingCloseParen()
                val closeParen = closeMap?.get(nextRightBracket + 1) ?: -1
                if (closeParen > nextRightBracket + 2 && closeParen < lineEnd) {
                    val labelRaw = text.substring(i + 1, nextRightBracket)
                    val urlRaw = text.substring(nextRightBracket + 2, closeParen).trim()
                    if (urlRaw.isNotEmpty()) {
                        flushPlain()
                        val safeUrl = sanitizeFeedbackLinkUrl(urlRaw)
                        val cleanLabel =
                            flattenInlineNodes(parseFeedbackInlines(labelRaw, depth + 1)).ifBlank { labelRaw }
                        if (safeUrl != null) {
                            nodes.add(FeedbackInlineNode.Link(label = cleanLabel, url = safeUrl))
                        } else {
                            nodes.add(FeedbackInlineNode.Text(cleanLabel))
                        }
                        i = closeParen + 1
                        continue
                    }
                }
            }
        }

        // 4) 斜体 *...*（避免匹配裸星号或空白包围）
        if (ch == '*' && i >= noSingleStarUntil && (i + 1 < n && text[i + 1] != '*' && !text[i + 1].isWhitespace())) {
            val lineEnd = currentLineEnd(i)
            val close = findClosingSingleStar(text, startIndex = i + 1, limit = lineEnd)
            if (close < 0) {
                noSingleStarUntil = lineEnd
            } else if (close > i + 1) {
                val inner = text.substring(i + 1, close)
                if (inner.isNotBlank()) {
                    flushPlain()
                    nodes.add(FeedbackInlineNode.Italic(parseFeedbackInlines(inner, depth + 1)))
                    i = close + 1
                    continue
                }
            }
        }

        plain.append(ch)
        i++
    }

    flushPlain()
    return nodes
}

private fun findClosingMarker(text: String, marker: String, startIndex: Int, limit: Int): Int {
    var cursor = startIndex
    var inCode = false
    while (cursor <= limit - 2) {
        val c = text[cursor]
        if (c == '`') {
            inCode = !inCode
            cursor++
            continue
        }
        if (!inCode && text.startsWith(marker, cursor)) {
            return cursor
        }
        cursor++
    }
    return -1
}

private fun findClosingSingleStar(text: String, startIndex: Int, limit: Int): Int {
    var cursor = startIndex
    while (cursor < limit) {
        if (text[cursor] == '*') {
            val prev = text[cursor - 1]
            val nextIsStar = cursor + 1 < limit && text[cursor + 1] == '*'
            if (!prev.isWhitespace() && !nextIsStar) {
                return cursor
            }
        }
        cursor++
    }
    return -1
}

/**
 * 线性预计算所有空白/换行分隔的括号配对表：遇到空白或换行立即清空栈，确保 `matching[openParenIdx]`
 * 直接 O(1) 返回同段内闭合右括号下标（支持 URL 内的成对括号），彻底消除重复未闭合链接引发的 O(n²) 扫描。
 */
private fun buildLinkParenCloseMap(text: String): IntArray {
    val n = text.length
    val closeMap = IntArray(n) { -1 }
    val stack = IntArray(n)
    var top = 0
    for (k in 0 until n) {
        val c = text[k]
        if (c == '\n' || c.isWhitespace()) {
            top = 0
        } else if (c == '(') {
            stack[top++] = k
        } else if (c == ')' && top > 0) {
            closeMap[stack[--top]] = k
        }
    }
    return closeMap
}

internal fun sanitizeFeedbackLinkUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase()
    return if (lower.startsWith("https://") || lower.startsWith("http://")) trimmed else null
}

fun flattenInlineNodes(nodes: List<FeedbackInlineNode>): String = buildString {
    for (node in nodes) {
        when (node) {
            is FeedbackInlineNode.Text -> append(node.text)
            is FeedbackInlineNode.Bold -> append(flattenInlineNodes(node.children))
            is FeedbackInlineNode.Italic -> append(flattenInlineNodes(node.children))
            is FeedbackInlineNode.Code -> append(node.text)
            is FeedbackInlineNode.Link -> append(node.label)
        }
    }
}

/**
 * 将 Markdown 文本清洗为适合列表两行摘要或系统通知栏展示的干净纯文本，彻底去除 `###`、`**`、`` ` `` 与原始 URL；
 * 同时兼容远端 Relay 提前截断导致的半截 Markdown 链接与未闭合加粗符号。
 */
fun stripMarkdownForPreview(raw: String, maxLength: Int? = null): String {
    val previewBudget = if (maxLength != null && maxLength > 0) {
        maxOf(maxLength * 16, 2_048).coerceAtMost(MAX_MARKDOWN_PARSE_LENGTH)
    } else {
        MAX_MARKDOWN_PARSE_LENGTH
    }
    val trimmedRaw = raw.trim()
    val bounded = if (trimmedRaw.length > previewBudget) {
        "${trimmedRaw.take(previewBudget)}…"
    } else {
        trimmedRaw
    }
    val prepared = TRUNCATED_LINK_TAIL_REGEX.replace(bounded) { match ->
        val label = match.groupValues[1].trim()
        if (label.isNotEmpty()) "$label…" else ""
    }
    val blocks = parseFeedbackMarkdown(prepared)
    val base = if (blocks.isEmpty()) {
        WHITESPACE_RUN_REGEX.replace(prepared, " ").trim()
    } else {
        blocks.mapNotNull { block ->
            when (block) {
                is FeedbackMarkdownBlock.Heading -> flattenInlineNodes(block.inlines)
                is FeedbackMarkdownBlock.Paragraph -> flattenInlineNodes(block.inlines)
                is FeedbackMarkdownBlock.BulletListItem -> flattenInlineNodes(block.inlines)
                is FeedbackMarkdownBlock.OrderedListItem -> "${block.marker} ${flattenInlineNodes(block.inlines)}"
                is FeedbackMarkdownBlock.Quote -> block.lines.joinToString(" ") { flattenInlineNodes(it) }
                is FeedbackMarkdownBlock.CodeBlock -> block.code
                FeedbackMarkdownBlock.Divider -> null
            }?.let { WHITESPACE_RUN_REGEX.replace(it, " ").trim() }?.takeIf { it.isNotEmpty() }
        }.joinToString(" ")
    }
    val cleaned = WHITESPACE_RUN_REGEX.replace(
        TRAILING_TRUNCATED_MARKERS_REGEX.replace(base, ""),
        " ",
    ).trim()
    if (maxLength == null || maxLength <= 0 || cleaned.length <= maxLength) {
        return cleaned
    }
    return "${cleaned.take(maxLength).trimEnd()}…"
}
