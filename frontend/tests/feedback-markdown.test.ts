import test from 'node:test'
import assert from 'node:assert/strict'
import {
  flattenInlineNodes,
  parseFeedbackMarkdown,
  stripMarkdownForPreview,
} from '../src/lib/feedbackMarkdown.ts'
import { isAllowedDesktopProjectUrl } from '../src/lib/desktop.ts'
import { applyFeedbackThreadDetailToStore, type FeedbackDraftStorageLike } from '../src/lib/feedback.ts'

test('parseFeedbackMarkdown handles headings, nested bold links/code, lists, quotes, and blocks unsafe URLs', () => {
  const sample = [
    '原因查清楚了，已在 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.3)** 中彻底修好！',
    '',
    '### 1. 为什么偏偏是这个号？',
    '- 只要**有一次**超时，就进入 `10 分钟` 复判。',
    '1. **给后台加载留足耐心**：延长到 30 秒。',
    '> 升级到 **`v0.11.3`**，拒绝 [恶意链接](javascript:alert(1))。',
    '---',
  ].join('\n')

  const blocks = parseFeedbackMarkdown(sample)
  assert.equal(blocks[0].type, 'paragraph')
  if (blocks[0].type === 'paragraph') {
    assert.ok(
      blocks[0].inlines.some(
        (node) =>
          node.type === 'bold' &&
          node.children.length === 1 &&
          node.children[0].type === 'link' &&
          node.children[0].label === 'v0.11.3',
      ),
    )
  }

  assert.equal(blocks[1].type, 'heading')
  if (blocks[1].type === 'heading') {
    assert.equal(blocks[1].level, 3)
    assert.equal(flattenInlineNodes(blocks[1].inlines), '1. 为什么偏偏是这个号？')
  }

  assert.equal(blocks[2].type, 'bullet')
  assert.equal(blocks[3].type, 'ordered')
  assert.equal(blocks[4].type, 'quote')
  if (blocks[4].type === 'quote') {
    const flat = blocks[4].lines.flat()
    assert.equal(
      flat.some((n) => n.type === 'link' && n.url.startsWith('javascript:')),
      false,
    )
  }
  assert.equal(blocks[5].type, 'divider')

  const preview = stripMarkdownForPreview(sample)
  assert.equal(preview.includes('###'), false)
  assert.equal(preview.includes('**'), false)
  assert.equal(preview.includes('`'), false)
  assert.equal(preview.includes('https://'), false)
  assert.ok(preview.includes('已在 v0.11.3 中彻底修好！'))
})

test('parseFeedbackMarkdown supports nested fences, stays linear on adversarial input, and caps oversized bodies', () => {
  const nestedFence = ['````markdown', '```text', 'hello', '```', '````'].join('\n')
  const blocks = parseFeedbackMarkdown(nestedFence)
  assert.equal(blocks.length, 1)
  assert.equal(blocks[0].type, 'codeblock')
  if (blocks[0].type === 'codeblock') {
    assert.ok(blocks[0].code.includes('```text'))
  }

  const start = performance.now()
  parseFeedbackMarkdown('# ' + ' '.repeat(12_000) + '# ' + ' '.repeat(2_000))
  parseFeedbackMarkdown('['.repeat(8_000) + 'label](https://example.com')
  parseFeedbackMarkdown('[a](https://x'.repeat(1_500))
  parseFeedbackMarkdown('**'.repeat(4_000) + 'tail')
  assert.ok(performance.now() - start < 1_500)

  const oversized =
    '### 顶部标题\n\n请看 **[v0.11.4](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.4)** 与 [说明](https://example.com/a_(b))\n\n' +
    '**a** '.repeat(6_000)
  const oversizedBlocks = parseFeedbackMarkdown(oversized)
  assert.equal(oversizedBlocks.length, 3)
  assert.equal(oversizedBlocks[0].type, 'paragraph')

  const oversizedPreview = stripMarkdownForPreview(oversized, 80)
  assert.equal(oversizedPreview.includes('###'), false)
  assert.equal(oversizedPreview.includes('**'), false)
  assert.equal(oversizedPreview.includes('https://'), false)
  assert.ok(oversizedPreview.includes('顶部标题 请看 v0.11.4 与 说明'))
})

test('stripMarkdownForPreview and store writeback clean full-body and pre-truncated relay previews', () => {
  const preTruncated =
    '原因查清楚了，已在刚刚发布的 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/ta…'
  const cleaned = stripMarkdownForPreview(preTruncated)
  assert.equal(cleaned.includes('**'), false)
  assert.equal(cleaned.includes('https://'), false)
  assert.ok(cleaned.includes('v0.11.3'))

  const mem = new Map<string, string>()
  const storage: FeedbackDraftStorageLike = {
    getItem: (k) => mem.get(k) ?? null,
    setItem: (k, v) => {
      mem.set(k, v)
    },
    removeItem: (k) => {
      mem.delete(k)
    },
  }
  const threads = applyFeedbackThreadDetailToStore(
    {
      issue: {
        issueNumber: 45,
        issueUrl: 'https://github.com/oinzc/flame-contractor/issues/45',
        title: '测试标题',
        kind: 'bug',
        state: 'closed',
        locked: false,
        canReply: false,
        bodyText: '原始描述',
        images: [],
        hasDiagnosticLog: false,
        createdAt: '2026-12-12T00:00:00Z',
        updatedAt: '2026-12-12T00:01:00Z',
      },
      comments: [
        {
          id: 99,
          authorRole: 'maintainer',
          authorLabel: '作者',
          bodyText:
            '### 已修复\n\n请升级至 **[v0.11.4](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.4)** 并重新进入 `设置 → 应用版本与更新`。' +
            '补充说明。'.repeat(40),
          images: [],
          createdAt: '2026-12-12T00:02:00Z',
        },
      ],
    },
    { followIfMissing: true, storage },
  )
  const preview = threads[0]?.latestOtherCommentPreview ?? ''
  assert.equal(preview.includes('###'), false)
  assert.equal(preview.includes('**'), false)
  assert.equal(preview.includes('https://'), false)
  assert.ok(preview.includes('v0.11.4'))
})

test('isAllowedDesktopProjectUrl mirrors Tauri desktop external link allowlist', () => {
  assert.equal(isAllowedDesktopProjectUrl('https://github.com/oinzc/flame-contractor/releases/tag/v0.11.3'), true)
  assert.equal(isAllowedDesktopProjectUrl('https://flame.20190415.cloud/'), true)
  assert.equal(isAllowedDesktopProjectUrl('https://dl.20190415.cloud/windows/Flame.exe'), true)
  assert.equal(isAllowedDesktopProjectUrl('https://github.com/oinzc/flame-contractor-evil'), false)
  assert.equal(isAllowedDesktopProjectUrl('https://example.com/help'), false)
  assert.equal(isAllowedDesktopProjectUrl('https://dl.20190415.cloud/windows/Flame.exe?x=1'), false)
  assert.equal(isAllowedDesktopProjectUrl('javascript:alert(1)'), false)
})
