import test from 'node:test'
import assert from 'node:assert/strict'
import { formatByteSize } from '../src/release.ts'
import {
  applySyncSummariesToThreads,
  fetchFeedbackThreadDetail,
  getUnreadThreadCount,
  hasUnreadReplies,
  loadLocalThreads,
  markThreadDetailSeen,
  parseIssueNumberInput,
  postFeedbackReply,
  saveLocalThreads,
  submitFeedback,
  syncFeedbackThreads,
  upsertLocalThread,
  validateFeedbackInput,
  validateReplyInput,
  type FeedbackSubmission,
  type StorageLike,
} from '../src/feedback.ts'

function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>()
  return {
    getItem(key: string) {
      return map.get(key) ?? null
    },
    setItem(key: string, value: string) {
      map.set(key, value)
    },
  }
}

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

test('validateReplyInput and parseIssueNumberInput handle valid and invalid inputs', () => {
  assert.ok(validateReplyInput('a', 0))
  assert.ok(validateReplyInput('有效回复内容', 4))
  assert.equal(validateReplyInput('收到，已升级验证', 1), null)

  assert.equal(parseIssueNumberInput('29'), 29)
  assert.equal(parseIssueNumberInput('#30'), 30)
  assert.equal(parseIssueNumberInput('https://github.com/oinzc/flame-contractor/issues/31'), 31)
  assert.equal(parseIssueNumberInput('https://github.com/oinzc/flame-contractor/issues/31#issuecomment-1'), 31)
  assert.equal(parseIssueNumberInput('0'), null)
  assert.equal(parseIssueNumberInput('abc'), null)
})

test('submitFeedback posts expected web client schema without contact field and returns threadToken', async () => {
  const payload: FeedbackSubmission = {
    kind: 'bug',
    title: 'Android 小组件提示异常',
    content: '在小米桌面添加 4x2 小组件后，点亮圆环颜色显示正确但角标数字偏小。',
    client: 'web',
    version: 'website-v0.9.6',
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
        threadToken: 'tok_abc123',
        createdAt: '2026-12-01T10:00:00Z',
        message: '反馈已提交（#88），感谢你的帮助！',
      },
      { status: 201 },
    )
  })

  assert.equal(okResult.ok, true)
  if (okResult.ok) {
    assert.equal(okResult.data.issueNumber, 88)
    assert.equal(okResult.data.threadToken, 'tok_abc123')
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

test('local feedback thread store tracks unread sync summaries and seen state', () => {
  const storage = createMemoryStorage()
  let threads = upsertLocalThread([], {
    issueNumber: 42,
    threadToken: 'tok_42',
    title: '息屏定时唤醒咨询',
    kind: 'question',
  })
  saveLocalThreads(threads, storage)
  threads = loadLocalThreads(storage)
  assert.equal(threads.length, 1)
  assert.equal(getUnreadThreadCount(threads), 0)

  threads = applySyncSummariesToThreads(threads, [
    {
      issueNumber: 42,
      title: '息屏定时唤醒咨询',
      state: 'open',
      locked: false,
      commentCount: 1,
      latestCommentId: 501,
      latestCommentAt: '2026-12-01T11:00:00Z',
      latestCommentRole: 'maintainer',
      latestCommentPreview: 'v0.9.6 已升级为 setAlarmClock',
      latestOtherCommentId: 501,
      latestOtherCommentAt: '2026-12-01T11:00:00Z',
      latestOtherCommentRole: 'maintainer',
      latestOtherCommentPreview: 'v0.9.6 已升级为 setAlarmClock',
    },
  ])
  assert.equal(hasUnreadReplies(threads[0]), true)
  assert.equal(getUnreadThreadCount(threads), 1)

  threads = markThreadDetailSeen(
    threads,
    {
      issue: {
        issueNumber: 42,
        issueUrl: 'https://github.com/oinzc/flame-contractor/issues/42',
        title: '息屏定时唤醒咨询',
        kind: 'question',
        state: 'open',
        locked: false,
        canReply: true,
        bodyText: '请问小米息屏如何保活',
        images: [],
        hasDiagnosticLog: false,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-01T11:00:00Z',
      },
      comments: [
        {
          id: 501,
          authorRole: 'maintainer',
          authorLabel: '作者',
          bodyText: 'v0.9.6 已升级为 setAlarmClock',
          images: [],
          createdAt: '2026-12-01T11:00:00Z',
        },
      ],
    },
    'tok_42',
  )
  assert.equal(hasUnreadReplies(threads[0]), false)
  assert.equal(getUnreadThreadCount(threads), 0)
})

test('two-way feedback endpoints send token header, readonly query, replies, and sync batches', async () => {
  const requests: Array<{ url: string; method: string; token: string | null }> = []

  const fetchFn: typeof fetch = async (input, init) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url
    const headers = new Headers(init?.headers)
    requests.push({
      url,
      method: init?.method || 'GET',
      token: headers.get('X-Feedback-Token'),
    })

    if (url.endsWith('/v1/feedback/29?readonly=1')) {
      return Response.json({
        ok: true,
        issue: {
          issueNumber: 29,
          issueUrl: 'https://github.com/oinzc/flame-contractor/issues/29',
          title: 'HyperOS 唤醒',
          kind: 'bug',
          state: 'closed',
          locked: false,
          canReply: false,
          bodyText: '正文',
          images: [],
          hasDiagnosticLog: false,
          createdAt: '2026-11-30T00:00:00Z',
          updatedAt: '2026-11-30T10:00:00Z',
        },
        comments: [],
      })
    }

    if (url.endsWith('/v1/feedback/42/comments')) {
      return Response.json(
        {
          ok: true,
          comment: {
            id: 601,
            authorRole: 'user',
            authorLabel: '我',
            bodyText: '已验证修复',
            images: [],
            createdAt: '2026-12-01T12:00:00Z',
          },
          message: '回复已发送',
        },
        { status: 201 },
      )
    }

    if (url.endsWith('/v1/feedback/sync')) {
      return Response.json({ ok: true, items: [] })
    }

    return Response.json({ ok: false, error: 'not found' }, { status: 404 })
  }

  const roRes = await fetchFeedbackThreadDetail('https://feedback.20190415.cloud/v1/feedback', 29, null, fetchFn)
  assert.equal(roRes.ok, true)
  assert.equal(requests[0].url, 'https://feedback.20190415.cloud/v1/feedback/29?readonly=1')
  assert.equal(requests[0].token, null)

  const replyRes = await postFeedbackReply(
    'https://feedback.20190415.cloud/v1/feedback',
    42,
    'tok_42',
    { content: '已验证修复', images: [] },
    fetchFn,
  )
  assert.equal(replyRes.ok, true)
  assert.equal(requests[1].token, 'tok_42')

  const syncRes = await syncFeedbackThreads(
    'https://feedback.20190415.cloud/v1/feedback',
    upsertLocalThread([], { issueNumber: 42, threadToken: 'tok_42', title: 't', kind: 'bug' }),
    fetchFn,
  )
  assert.equal(syncRes.ok, true)
  assert.equal(requests[2].url, 'https://feedback.20190415.cloud/v1/feedback/sync')
})
