package io.github.oinzc.flamecontractor.core.support

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackMarkdownTest {

    @Test
    fun parsesMaintainerReplyHeadingsBoldLinksCodeListsAndQuotes() {
        val sample = """
            原因查清楚了，已在刚刚发布的 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.3)** 中彻底修好！

            ### 1. 为什么偏偏是这个号总弹出「前往页面诊断」？
            并不是抖音改版了：
            - 只要**有一次**没在 20 秒内刷出聊天列表，就会直接锁停。
            - 你的主号设的是 `02:22` 固定时刻。

            ### 2. 新版本 `v0.11.3` 帮做了哪些改进？
            1. **给后台加载留足耐心**：等待上限延长到了 30 秒。
            2. **偶发超时会自动复查**：**10 分钟后自己悄悄再查一次**。

            > 升级路径：**「设置 → 应用版本与更新 → 检查更新」**，升级到 **`v0.11.3`** 即可。

            ---
        """.trimIndent()

        val blocks = parseFeedbackMarkdown(sample)

        // 1) 首段含嵌套加粗超链接 **[v0.11.3](https://...)**
        val intro = blocks[0] as FeedbackMarkdownBlock.Paragraph
        assertTrue(
            intro.inlines.any { node ->
                node is FeedbackInlineNode.Bold &&
                    node.children.singleOrNull() == FeedbackInlineNode.Link(
                        label = "v0.11.3",
                        url = "https://github.com/oinzc/flame-contractor/releases/tag/v0.11.3",
                    )
            },
        )

        // 2) ### 标题不含原始 # 符号且保留清晰层级
        val heading1 = blocks[1] as FeedbackMarkdownBlock.Heading
        assertEquals(3, heading1.level)
        assertEquals(
            "1. 为什么偏偏是这个号总弹出「前往页面诊断」？",
            flattenInlineNodes(heading1.inlines),
        )

        // 3) 段落 + 无序列表项（含中文紧贴加粗与行内代码）
        assertTrue(blocks[2] is FeedbackMarkdownBlock.Paragraph)
        val bullet1 = blocks[3] as FeedbackMarkdownBlock.BulletListItem
        assertTrue(
            bullet1.inlines.any {
                it is FeedbackInlineNode.Bold && flattenInlineNodes(it.children) == "有一次"
            },
        )
        val bullet2 = blocks[4] as FeedbackMarkdownBlock.BulletListItem
        assertTrue(bullet2.inlines.contains(FeedbackInlineNode.Code("02:22")))

        // 4) 第二个标题内含行内代码
        val heading2 = blocks[5] as FeedbackMarkdownBlock.Heading
        assertTrue(heading2.inlines.contains(FeedbackInlineNode.Code("v0.11.3")))

        // 5) 有序列表项
        val ordered1 = blocks[6] as FeedbackMarkdownBlock.OrderedListItem
        assertEquals("1.", ordered1.marker)
        assertTrue(
            ordered1.inlines.any {
                it is FeedbackInlineNode.Bold && flattenInlineNodes(it.children) == "给后台加载留足耐心"
            },
        )
        val ordered2 = blocks[7] as FeedbackMarkdownBlock.OrderedListItem
        assertEquals("2.", ordered2.marker)

        // 6) 引用块支持嵌套加粗代码 **`v0.11.3`**
        val quote = blocks[8] as FeedbackMarkdownBlock.Quote
        val quoteNodes = quote.lines.flatten()
        assertTrue(
            quoteNodes.any {
                it is FeedbackInlineNode.Bold && it.children.singleOrNull() == FeedbackInlineNode.Code("v0.11.3")
            },
        )

        // 7) 分隔线
        assertTrue(blocks[9] is FeedbackMarkdownBlock.Divider)
    }

    @Test
    fun blocksUnsafeLinkProtocolsAndPreservesCodeBlocks() {
        val raw = """
            点击 [危险脚本](javascript:alert(1)) 或 [安全发布页](https://flame.20190415.cloud)。

            ```text
            version=0.11.3
            **not bold inside fence**
            ```
        """.trimIndent()

        val blocks = parseFeedbackMarkdown(raw)
        val para = blocks[0] as FeedbackMarkdownBlock.Paragraph
        assertFalse(
            para.inlines.any { it is FeedbackInlineNode.Link && it.url.startsWith("javascript", ignoreCase = true) },
        )
        assertTrue(
            para.inlines.contains(FeedbackInlineNode.Link("安全发布页", "https://flame.20190415.cloud")),
        )

        val code = blocks[1] as FeedbackMarkdownBlock.CodeBlock
        assertEquals("version=0.11.3\n**not bold inside fence**", code.code)
    }

    @Test
    fun stripsMarkdownSyntaxCleanlyForListAndNotificationPreviews() {
        val raw = "原因查清楚了，已在 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.3)** 修好！\n\n### 1. 为什么？\n- 只要**有一次**超时，就进入 `10 分钟` 复判。"
        val preview = stripMarkdownForPreview(raw)
        assertFalse(preview.contains("**"))
        assertFalse(preview.contains("###"))
        assertFalse(preview.contains("`"))
        assertFalse(preview.contains("https://"))
        assertTrue(preview.contains("已在 v0.11.3 修好！"))
        assertTrue(preview.contains("1. 为什么？"))
        assertTrue(preview.contains("只要有一次超时，就进入 10 分钟 复判。"))

        // 模拟线上旧 Relay 先截断到 80 字导致 URL/加粗未闭合的摘要
        val preTruncated = "原因查清楚了，已在刚刚发布的 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/ta…"
        val cleanedTruncated = stripMarkdownForPreview(preTruncated)
        assertFalse(cleanedTruncated.contains("**"))
        assertFalse(cleanedTruncated.contains("https://"))
        assertTrue(cleanedTruncated.contains("v0.11.3"))

        // 全文先清洗再截断不应露出半截标记
        val limited = stripMarkdownForPreview(raw, maxLength = 30)
        assertTrue(limited.length <= 31)
        assertFalse(limited.contains("**"))
        assertFalse(limited.contains("https://"))
    }

    @Test
    fun respectsOpeningFenceLengthAndStaysLinearOnAdversarialInputs() {
        val nestedFence = """
            ````markdown
            示例：
            ```text
            hello
            ```
            ````
        """.trimIndent()
        val fenceBlocks = parseFeedbackMarkdown(nestedFence)
        assertEquals(1, fenceBlocks.size)
        val codeBlock = fenceBlocks[0] as FeedbackMarkdownBlock.CodeBlock
        assertTrue(codeBlock.code.contains("```text"))
        assertTrue(codeBlock.code.contains("hello"))

        // 对抗长空白标题、大量未闭合 [、多个重复未闭合 [label](url 与 **，应在极短时间内线性完成
        val adversarialHeading = "# " + " ".repeat(12_000) + "# " + " ".repeat(2_000)
        val adversarialBrackets = "[".repeat(8_000) + "label](https://example.com"
        val adversarialRepeatedUnclosedLinks = "[a](https://x".repeat(1_500)
        val adversarialStars = "**".repeat(4_000) + "tail"
        val startMs = System.currentTimeMillis()
        parseFeedbackMarkdown(adversarialHeading)
        parseFeedbackMarkdown(adversarialBrackets)
        parseFeedbackMarkdown(adversarialRepeatedUnclosedLinks)
        parseFeedbackMarkdown(adversarialStars)
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Expected linear-time parsing, took ${elapsedMs}ms", elapsedMs < 1_500L)

        // 超出详情渲染预算的正文：详情安全降级为纯文本段落，但摘要生成仍独立清洗开头 Markdown
        val oversized = "### 顶部标题\n\n请看 **[v0.11.4](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.4)** 与 [说明](https://example.com/a_(b))\n\n" + "**a** ".repeat(6_000)
        val oversizedBlocks = parseFeedbackMarkdown(oversized)
        assertEquals(3, oversizedBlocks.size)
        assertTrue(oversizedBlocks[0] is FeedbackMarkdownBlock.Paragraph)

        val oversizedPreview = stripMarkdownForPreview(oversized, maxLength = 80)
        assertFalse(oversizedPreview.contains("###"))
        assertFalse(oversizedPreview.contains("**"))
        assertFalse(oversizedPreview.contains("https://"))
        assertTrue(oversizedPreview.contains("顶部标题 请看 v0.11.4 与 说明"))
    }
}
