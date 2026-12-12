import test from 'node:test'
import assert from 'node:assert/strict'
import {
  flattenInlineNodes,
  parseFeedbackMarkdown,
  stripMarkdownForPreview,
} from '../src/feedbackMarkdown.ts'
import { markThreadDetailSeen } from '../src/feedback.ts'

test('website parseFeedbackMarkdown parses headings, nested bold links/code, lists, quotes, and strips previews', () => {
  const sample = [
    '原因查清楚了，已在 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.3)** 中彻底修好！',
    '',
    '### 1. 为什么总弹出诊断？',
    '- 只要**有一次**超时就会锁停。',
    '1. **给后台加载留足耐心**：等满 `30 秒`。',
    '> 请升级到 **`v0.11.3`**，禁止 [脚本](javascript:alert(1))。',
  ].join('\n')

  const blocks = parseFeedbackMarkdown(sample)
  assert.equal(blocks[1].type, 'heading')
  if (blocks[1].type === 'heading') {
    assert.equal(flattenInlineNodes(blocks[1].inlines), '1. 为什么总弹出诊断？')
  }
  assert.equal(blocks[4].type, 'quote')
  if (blocks[4].type === 'quote') {
    assert.equal(
      blocks[4].lines.flat().some((n) => n.type === 'link' && n.url.startsWith('javascript:')),
      false,
    )
  }

  const preview = stripMarkdownForPreview(sample)
  assert.equal(preview.includes('###'), false)
  assert.equal(preview.includes('**'), false)
  assert.equal(preview.includes('`'), false)
  assert.ok(preview.includes('已在 v0.11.3 中彻底修好！'))
})

test('website parser respects fence length, stays linear on adversarial inputs, and cleans full-body & truncated previews', () => {
  const nestedFence = ['````markdown', '```text', 'hello', '```', '````'].join('\n')
  const blocks = parseFeedbackMarkdown(nestedFence)
  assert.equal(blocks.length, 1)
  assert.equal(blocks[0].type, 'codeblock')

  const start = performance.now()
  parseFeedbackMarkdown('# ' + ' '.repeat(12_000) + '# ' + ' '.repeat(2_000))
  parseFeedbackMarkdown('['.repeat(8_000) + 'label](https://example.com')
  parseFeedbackMarkdown('[a](https://x'.repeat(1_500))
  parseFeedbackMarkdown('**'.repeat(4_000) + 'tail')
  assert.ok(performance.now() - start < 1_500)

  const oversized =
    '### 顶部标题\n\n请看 **[v0.11.4](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.4)** 与 [说明](https://example.com/a_(b))\n\n' +
    '**a** '.repeat(6_000)
  const oversizedPreview = stripMarkdownForPreview(oversized, 80)
  assert.equal(oversizedPreview.includes('###'), false)
  assert.equal(oversizedPreview.includes('**'), false)
  assert.equal(oversizedPreview.includes('https://'), false)
  assert.ok(oversizedPreview.includes('顶部标题 请看 v0.11.4 与 说明'))

  const preTruncated =
    '原因查清楚了，已在刚刚发布的 **[v0.11.3](https://github.com/oinzc/flame-contractor/releases/ta…'
  const cleaned = stripMarkdownForPreview(preTruncated)
  assert.equal(cleaned.includes('**'), false)
  assert.equal(cleaned.includes('https://'), false)
  assert.ok(cleaned.includes('v0.11.3'))

  const updated = markThreadDetailSeen(
    [],
    {
      issue: {
        issueNumber: 45,
        issueUrl: 'https://github.com/oinzc/flame-contractor/issues/45',
        title: '诊断提示',
        kind: 'bug',
        state: 'closed',
        locked: false,
        canReply: false,
        bodyText: '原帖',
        images: [],
        hasDiagnosticLog: false,
        createdAt: '2026-12-12T00:00:00Z',
        updatedAt: '2026-12-12T00:01:00Z',
      },
      comments: [
        {
          id: 101,
          authorRole: 'maintainer',
          authorLabel: '作者',
          bodyText:
            '### 已修复\n\n请前往 **[v0.11.4](https://github.com/oinzc/flame-contractor/releases/tag/v0.11.4)** 升级。' +
            '更多细节。'.repeat(30),
          images: [],
          createdAt: '2026-12-12T00:02:00Z',
        },
      ],
    },
    null,
    1_700_000_000_000,
  )
  const storedPreview = updated[0]?.latestOtherCommentPreview ?? ''
  assert.equal(storedPreview.includes('###'), false)
  assert.equal(storedPreview.includes('**'), false)
  assert.equal(storedPreview.includes('https://'), false)
  assert.ok(storedPreview.includes('v0.11.4'))
})
