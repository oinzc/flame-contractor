import type { Account, ContractTarget, MessageTemplate, SchedulerStatus, SendJob } from '../types.ts'

interface AccountJobs {
  accountJobs: SendJob[]
  unresolvedReviewJobs: SendJob[]
}

export interface WorkspaceSnapshot extends AccountJobs {
  accounts: Account[]
  targets: ContractTarget[]
  templates: MessageTemplate[]
  schedulerStatus: SchedulerStatus | null
  jobsAccountId: string | null
  refreshRevision: number
}

const emptyJobs: AccountJobs = { accountJobs: [], unresolvedReviewJobs: [] }

export function createWorkspaceSnapshot(): WorkspaceSnapshot {
  return {
    accounts: [],
    targets: [],
    templates: [],
    schedulerStatus: null,
    jobsAccountId: null,
    refreshRevision: 0,
    ...emptyJobs,
  }
}

export function getAccountJobs(snapshot: WorkspaceSnapshot, accountId: string | null): AccountJobs {
  return snapshot.jobsAccountId === accountId ? snapshot : emptyJobs
}

function sameValue(previous: unknown, next: unknown): boolean {
  if (Object.is(previous, next)) return true
  if (!previous || !next || typeof previous !== 'object' || typeof next !== 'object') return false
  if (Array.isArray(previous) || Array.isArray(next)) {
    return Array.isArray(previous) && Array.isArray(next) &&
      previous.length === next.length && previous.every((value, index) => sameValue(value, next[index]))
  }
  const before = previous as Record<string, unknown>
  const after = next as Record<string, unknown>
  const keys = Object.keys(before)
  return keys.length === Object.keys(after).length &&
    keys.every((key) => Object.hasOwn(after, key) && sameValue(before[key], after[key]))
}

export function mergeWorkspaceSnapshot(
  previous: WorkspaceSnapshot,
  patch: Partial<WorkspaceSnapshot>,
  invalidateJobs = false,
): WorkspaceSnapshot {
  const next = { ...previous }
  function mergeField<K extends keyof WorkspaceSnapshot>(key: K) {
    const value = patch[key]
    if (value !== undefined && !sameValue(previous[key], value)) next[key] = value
  }
  for (const key of Object.keys(patch) as (keyof WorkspaceSnapshot)[]) mergeField(key)
  if (invalidateJobs || next.accountJobs !== previous.accountJobs ||
      next.unresolvedReviewJobs !== previous.unresolvedReviewJobs) {
    next.refreshRevision = previous.refreshRevision + 1
  }
  return (Object.keys(next) as (keyof WorkspaceSnapshot)[]).some((key) => next[key] !== previous[key])
    ? next
    : previous
}

export function createRequestSequence() {
  let requestSeq = 0
  let active: AbortController | null = null

  function cancel() {
    requestSeq += 1
    active?.abort()
    active = null
  }

  return {
    get pending() { return active !== null },
    cancel,
    start() {
      cancel()
      const seq = requestSeq
      const controller = new AbortController()
      active = controller
      return {
        signal: controller.signal,
        isCurrent: () => seq === requestSeq && !controller.signal.aborted,
        finish() {
          if (active === controller) active = null
        },
      }
    },
  }
}

export function getWorkspacePollIntervals(
  running: boolean,
  lastActivityAt: number | null,
  now: number,
) {
  const active = running || (lastActivityAt !== null && now - lastActivityAt < 30_000)
  return active
    ? { scheduler: 3_000, workspace: 15_000 }
    : { scheduler: 30_000, workspace: 90_000 }
}
