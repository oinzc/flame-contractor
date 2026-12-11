export function shouldSyncDrawerDraft(
  initializedRevision: string | null,
  incomingRevision: string,
  dirty: boolean,
): boolean {
  return initializedRevision !== incomingRevision && !dirty
}
