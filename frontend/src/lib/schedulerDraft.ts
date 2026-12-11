import type { SchedulerStatus } from '../types.ts'

interface SchedulerDraft {
  scanInterval: string
  graceMinutes: string
  alwaysSend: boolean
  skipOfficialLitToday: boolean
}

interface SchedulerDraftState {
  server: SchedulerDraft
  values: SchedulerDraft
}

export function schedulerDraftFromStatus(status: SchedulerStatus | null): SchedulerDraft {
  return {
    scanInterval: String(status?.autoScanIntervalHours ?? 6),
    graceMinutes: String(status?.fixedTimeGraceMinutes ?? 30),
    alwaysSend: Boolean(status?.scheduledAlwaysSend),
    skipOfficialLitToday: Boolean(status?.scheduledSkipOfficialLitToday),
  }
}

export function syncSchedulerDraft(
  current: SchedulerDraftState,
  server: SchedulerDraft,
  submitted?: SchedulerDraft,
): SchedulerDraftState {
  const previous = current.server
  if (
    !submitted &&
    previous.scanInterval === server.scanInterval &&
    previous.graceMinutes === server.graceMinutes &&
    previous.alwaysSend === server.alwaysSend &&
    previous.skipOfficialLitToday === server.skipOfficialLitToday
  ) {
    return current
  }
  const baseline = submitted ?? previous
  const { values } = current
  return {
    server,
    values: {
      scanInterval: values.scanInterval === baseline.scanInterval ? server.scanInterval : values.scanInterval,
      graceMinutes: values.graceMinutes === baseline.graceMinutes ? server.graceMinutes : values.graceMinutes,
      alwaysSend: values.alwaysSend === baseline.alwaysSend ? server.alwaysSend : values.alwaysSend,
      skipOfficialLitToday: values.skipOfficialLitToday === baseline.skipOfficialLitToday
        ? server.skipOfficialLitToday
        : values.skipOfficialLitToday,
    },
  }
}
