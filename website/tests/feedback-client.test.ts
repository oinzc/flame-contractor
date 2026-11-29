import test from 'node:test'
import assert from 'node:assert/strict'
import { formatByteSize } from '../src/release.ts'
import { submitFeedback, validateFeedbackInput, type FeedbackSubmission } from '../src/feedback.ts'

test('formatByteSize formats megabytes, kilobytes, and nullable inputs cleanly', () => {
  assert.equal(formatByteSize(null), '')
  assert.equal(formatByteSize(0), '')
  assert.equal(formatByteSize(512), '1 KB')
  assert.equal(formatByteSize(15_097_824), '14.4 MB')
  assert.equal(formatByteSize(46_902_274), '44.7 MB')
  assert.equal(formatByteSize(63_401_531), '60.5 MB')
})

test('validateFeedbackInput enforces bounds matching docs/feedback-relay spec', () => {
  assert.ok(validateFeedbackInput({ kind: 'bug', title: '', content: '太短了', imageCount: 0 }))
  assert.ok(
    validateFeedbackInput({
      kind: 'feature',
      title: 'x'.repeat(101),
      content: '这是一段足够长的建议描述内容',
      imageCount: 0,
    }),
  )
  assert.ok(
    validateFeedbackInput({
      kind: 'question',
      title: '有效标题',
      content: '这是一段足够长的提问内容',
      imageCount: 4,
    }),
  )
  assert.equal(
    validateFeedbackInput({
      kind: 'bug',
      title: '桌面小组件不刷新',
      content: '小米手机锁屏后桌面小组件未按整点刷新进度，已在 7 步向导开启自启动。',
      imageCount: 2,
    }),
    null,
  )
})

test('submitFeedback posts expected web client schema without contact field and handles errors', async () => {
  const payload: FeedbackSubmission = {
    kind: 'bug',
    title: 'Android 小组件提示异常',
    content: '在小米桌面添加 4x2 小组件后，点亮圆环颜色显示正确但角标数字偏小。',
    client: 'web',
    version: 'website',
    environment: 'surface: website',
    includeEnv: true,
    website: '',
    images: [],
  }

  let capturedBody = ''
  const okResult = await submitFeedback('https://feedback.20190415.cloud/v1/feedback', payload, async (_url, init) => {
    capturedBody = String(init?.body || '')
    return Response.json(
      {
        ok: true,
        issueNumber: 88,
        issueUrl: 'https://github.com/oinzc/flame-contractor/issues/88',
        message: '反馈已提交（#88），感谢你的帮助！',
      },
      { status: 201 },
    )
  })

  assert.equal(okResult.ok, true)
  if (okResult.ok) {
    assert.equal(okResult.data.issueNumber, 88)
  }
  const parsedSent = JSON.parse(capturedBody) as Record<string, unknown>
  assert.equal(parsedSent.client, 'web')
  assert.equal('contact' in parsedSent, false)

  const rateLimited = await submitFeedback('https://feedback.20190415.cloud/v1/feedback', payload, async () => {
    return Response.json({ error: '请 10 分钟后再试' }, { status: 429 })
  })
  assert.equal(rateLimited.ok, false)
  if (!rateLimited.ok) {
    assert.match(rateLimited.error, /10 分钟/)
  }

  const netErr = await submitFeedback('https://feedback.20190415.cloud/v1/feedback', payload, async () => {
    throw new Error('offline')
  })
  assert.equal(netErr.ok, false)
})
