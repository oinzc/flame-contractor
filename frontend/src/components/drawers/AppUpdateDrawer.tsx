import { useLayoutEffect, useMemo, useRef, useState, type MouseEvent } from 'react'
import type { AppUpdateController } from '../../hooks/useAppUpdate.ts'
import { useDrawerLifetime } from '../../hooks/useDrawerLifetime.ts'
import { isTauriDesktop, openDesktopExternalUrl } from '../../lib/desktop.ts'
import { formatDateTime } from '../../lib/format.ts'
import { PROJECT_LINKS, formatProjectVersion } from '../../lib/links.ts'
import {
  formatUpdateBytes,
  normalizeVersionBare,
  partitionSkippedReleases,
  resolveDockerUpgradeGuide,
} from '../../lib/update.ts'
import { DrawerShell } from '../ui/DrawerShell.tsx'
import { CheckIcon, CopyIcon, DownloadIcon, ExternalLinkIcon, ShieldAlertIcon } from '../ui/Icons.tsx'
import { StatusPill } from '../ui/StatusPill.tsx'

export interface AppUpdateDrawerProps {
  open: boolean
  canManageWebSettings: boolean
  update: AppUpdateController
  onClose: () => void
}

function environmentBadgeText(update: AppUpdateController): string {
  if (update.mode === 'desktop') {
    if (update.distributionKind === 'installed') return 'Windows 标准安装版'
    if (update.distributionKind === 'portable') return 'Windows 绿色便携版'
    return 'Windows 桌面端'
  }
  if (update.deployFlavor === 'docker-official') return 'Docker 官方预构建镜像'
  if (update.deployFlavor === 'docker-custom') return 'Docker 源码自建容器'
  return '源码自托管环境'
}

export function AppUpdateDrawer(props: AppUpdateDrawerProps) {
  return props.open ? <AppUpdateContent {...props} /> : null
}

function AppUpdateContent({
  canManageWebSettings,
  update,
  onClose,
}: AppUpdateDrawerProps) {
  const lifetime = useDrawerLifetime()
  const copyTimer = useRef<number | undefined>(undefined)
  const [copiedKey, setCopiedKey] = useState<'primary' | 'pinned' | null>(null)
  const [showEarlier, setShowEarlier] = useState(false)
  const [confirmForceQuit, setConfirmForceQuit] = useState(false)
  const [confirmForceInstall, setConfirmForceInstall] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)

  useLayoutEffect(() => () => window.clearTimeout(copyTimer.current), [])

  const currentLabel = formatProjectVersion(update.currentVersion)
  const targetLabel = update.targetVersion ? formatProjectVersion(update.targetVersion) : null
  const isIgnored =
    Boolean(update.targetVersion) &&
    normalizeVersionBare(update.ignoredVersion ?? '') === normalizeVersionBare(update.targetVersion ?? '')

  const { skipped, earlier } = useMemo(() => {
    const history =
      update.recentReleases.length > 0
        ? update.recentReleases
        : update.targetVersion && update.changelog
          ? [
              {
                versionName: update.targetVersion,
                publishedAt: update.publishedAt,
                changelog: update.changelog,
              },
            ]
          : []
    return partitionSkippedReleases(
      update.currentVersion,
      update.targetVersion ?? update.currentVersion,
      history,
    )
  }, [update.changelog, update.currentVersion, update.publishedAt, update.recentReleases, update.targetVersion])

  const dockerGuide = useMemo(
    () =>
      resolveDockerUpgradeGuide(
        update.deployFlavor,
        update.configuredImage,
        update.dockerStableTag ?? targetLabel ?? currentLabel,
        update.dockerImage,
      ),
    [currentLabel, targetLabel, update.configuredImage, update.deployFlavor, update.dockerImage, update.dockerStableTag],
  )

  const dState = update.desktopState
  const isDownloading = dState?.status === 'downloading' || dState?.status === 'verifying'
  const isReady = dState?.status === 'ready' && Boolean(dState.downloadedFilePath)
  const downloadPercent =
    dState && dState.totalBytes > 0
      ? Math.min(100, Math.max(0, Math.round((dState.downloadedBytes / dState.totalBytes) * 100)))
      : null

  function handleExternalClick(event: MouseEvent<HTMLAnchorElement>, url: string) {
    if (!isTauriDesktop()) return
    event.preventDefault()
    const signal = lifetime.current
    setActionError(null)
    void openDesktopExternalUrl(url).catch(() => {
      if (!signal?.aborted) setActionError('无法打开外部链接，请重试。')
    })
  }

  async function copyCommand(text: string, key: 'primary' | 'pinned') {
    if (!text) return
    const signal = lifetime.current
    if (!signal || signal.aborted) return
    try {
      await navigator.clipboard.writeText(text)
      if (signal.aborted) return
      window.clearTimeout(copyTimer.current)
      setCopiedKey(key)
      copyTimer.current = window.setTimeout(() => setCopiedKey(null), 1800)
    } catch {
      // ignore clipboard restriction
    }
  }

  async function handleSafeQuit(force = false) {
    const signal = lifetime.current
    const res = await update.safeQuitForUpdate(force)
    if (signal?.aborted) return
    if (!res.exiting && res.activeTasksCount > 0) {
      setConfirmForceQuit(true)
    } else if (res.exiting) {
      setConfirmForceQuit(false)
    }
  }

  async function handleInPlaceInstall(force = false) {
    const signal = lifetime.current
    const res = await update.installDesktopUpdateNow(force)
    if (signal?.aborted) return
    if (!res.exiting && res.activeTasksCount > 0) {
      setConfirmForceInstall(true)
    } else if (res.exiting) {
      setConfirmForceInstall(false)
    }
  }

  const releaseUrl = update.releasePageUrl || PROJECT_LINKS.releasesUrl
  const preferredDesktopAsset = update.distributionKind === 'installed' ? 'installer' : 'portable'
  const alternateDesktopAsset = preferredDesktopAsset === 'installer' ? 'portable' : 'installer'

  return (
    <DrawerShell
      open
      wide
      title="应用版本与更新"
      subtitle={`当前版本 ${currentLabel} · ${environmentBadgeText(update)}`}
      headerActions={
        (update.mode === 'desktop' || canManageWebSettings) &&
        update.configured && (
          <button
            type="button"
            className="fc-btn fc-btn-secondary fc-btn-sm"
            disabled={update.busyAction || update.status === 'checking' || isDownloading}
            onClick={() => void update.checkNow()}
          >
            {update.status === 'checking' || update.busyAction ? '检查中…' : '立即检查'}
          </button>
        )
      }
      onClose={onClose}
    >
      <div className="fc-update-drawer-stack">
        {/* Version summary card */}
        <section className="fc-update-hero">
          <div className="fc-update-hero-row">
            <div>
              <div className="fc-update-hero-title">
                {update.updateAvailable && targetLabel ? (
                  <>
                    <span>{currentLabel}</span>
                    <span className="fc-update-arrow" aria-hidden="true">→</span>
                    <strong>{targetLabel}</strong>
                  </>
                ) : (
                  <strong>当前版本 {currentLabel}</strong>
                )}
              </div>
              <p className="fc-hint" style={{ marginTop: 4 }}>
                {!update.configured
                  ? '当前构建未配置自动更新源，可随时前往官网或 GitHub Releases 获取最新版。'
                  : update.lastCheckedAt
                    ? `最近检查：${formatDateTime(update.lastCheckedAt)}`
                    : '等待首次静默检查，或点击右上角手动检查。'}
              </p>
            </div>
            <StatusPill
              tone={
                isReady
                  ? 'ok'
                  : update.updateAvailable
                    ? 'warn'
                    : update.status === 'error'
                      ? 'err'
                      : 'neutral'
              }
              dot
            >
              {isReady
                ? update.canAutoInstall
                  ? '验签通过 · 可原地安装'
                  : '已校验就绪'
                : isDownloading
                  ? dState?.status === 'verifying'
                    ? '完整性与签名校验中'
                    : downloadPercent !== null
                      ? `下载中 ${downloadPercent}%`
                      : '下载中'
                  : update.updateAvailable
                    ? isIgnored
                      ? '有新版（已忽略）'
                      : '发现新版本'
                    : update.status === 'up_to_date'
                      ? '已是最新'
                      : update.status === 'error'
                        ? '检查异常'
                        : '待检查'}
            </StatusPill>
          </div>

          {update.publishedAt && update.updateAvailable && (
            <div className="fc-update-meta-row">
              <span>发布时间：{formatDateTime(update.publishedAt)}</span>
              {update.mode === 'web' && update.dockerArchitectures.length > 0 && (
                <span>已验证架构：{update.dockerArchitectures.join(' / ')}</span>
              )}
            </div>
          )}
        </section>

        {/* Active tasks safety guard */}
        {update.activeTasksCount > 0 && (
          <div className="fc-update-guard-banner" role="alert">
            <ShieldAlertIcon width={16} height={16} />
            <div>
              <strong>当前有 {update.activeTasksCount} 个续火 / 扫描任务正在执行</strong>
              <p>为避免中断发送产生待人工复核记录，请等待当前任务完成后再退出或重启升级。</p>
            </div>
          </div>
        )}

        {(actionError || update.errorMessage) && (
          <div className="fc-feedback-status is-err" role="alert">
            {actionError || update.errorMessage}
          </div>
        )}

        {update.noticeMessage && (
          <div className="fc-feedback-status is-ok">{update.noticeMessage}</div>
        )}

        {/* Action area by platform */}
        {update.mode === 'desktop' && update.updateAvailable && dState?.latestRelease && (
          <section className="fc-update-section">
            <div className="fc-update-section-head">
              <h3>
                {update.distributionKind === 'installed'
                  ? 'Windows 标准安装版升级'
                  : 'Windows 绿色便携版升级'}
              </h3>
              <span className="fc-hint">国内 R2 通道 · 下载后自动校验 SHA-256</span>
            </div>

            {isDownloading && (
              <div className="fc-update-progress-box">
                <div className="fc-update-progress-meta">
                  <span>
                    {dState.status === 'verifying'
                      ? '正在计算 SHA-256 完整性校验…'
                      : `正在下载 ${dState.downloadedAssetKind === 'portable' ? dState.latestRelease.portable.filename : dState.latestRelease.installer.filename}`}
                  </span>
                  <span className="fc-mono">
                    {formatUpdateBytes(dState.downloadedBytes)}
                    {dState.totalBytes > 0 ? ` / ${formatUpdateBytes(dState.totalBytes)}` : ''}
                  </span>
                </div>
                <div className="fc-update-progress-track" role="progressbar" aria-valuenow={downloadPercent ?? 0} aria-valuemin={0} aria-valuemax={100}>
                  <div
                    className="fc-update-progress-fill"
                    style={{ transform: `scaleX(${(downloadPercent ?? 0) / 100})` }}
                  />
                </div>
                <div className="fc-update-btn-row">
                  <button
                    type="button"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    onClick={() => void update.cancelDesktopDownload()}
                  >
                    取消下载
                  </button>
                </div>
              </div>
            )}

            {isReady && dState.downloadedFilePath && (
              <div className="fc-update-ready-box">
                <div className="fc-update-ready-title">
                  <CheckIcon width={15} height={15} />
                  <span>
                    {update.canAutoInstall
                      ? '已通过 SHA-256 与 Ed25519 数字签名双重校验，可安全原地升级'
                      : '已通过 SHA-256 完整性校验，可安全升级'}
                  </span>
                </div>
                <code className="fc-update-path fc-mono">{dState.downloadedFilePath}</code>
                <ol className="fc-update-steps">
                  {update.canAutoInstall ? (
                    <>
                      <li>点击下方「安全重启并原地安装更新」，系统会先封锁新发送并等待在途任务安全落库（最多 90 秒）。</li>
                      <li>内置引擎干净退出后将自动拉起新版安装程序原地覆盖并重启，所有账号与数据完整保留。</li>
                    </>
                  ) : (dState.downloadedAssetKind ?? preferredDesktopAsset) === 'installer' ? (
                    <>
                      <li>点击下方「安全退出托盘」，系统会先封锁新发送并等待在途任务落库后退出。</li>
                      <li>在打开的文件夹中双击新版 <code>.exe</code> 覆盖安装，所有账号与数据完整保留。</li>
                    </>
                  ) : (
                    <>
                      <li>点击「安全退出托盘」，确保后台发送任务与 SQLite 干净落盘。</li>
                      <li>解压新版 <code>.zip</code> 后，将旧目录中的 <code>data/</code> 文件夹保留/拷入新目录即可。</li>
                    </>
                  )}
                </ol>
                <div className="fc-update-btn-row">
                  {update.canAutoInstall ? (
                    <>
                      <button
                        type="button"
                        className="fc-btn fc-btn-primary fc-btn-sm"
                        disabled={update.installing || update.quitting}
                        onClick={() => void handleInPlaceInstall(false)}
                      >
                        {update.installing ? '正在等待任务空闲并准备安装…' : '安全重启并原地安装更新'}
                      </button>
                      <button
                        type="button"
                        className="fc-btn fc-btn-secondary fc-btn-sm"
                        disabled={update.installing || update.quitting}
                        onClick={() => void update.revealDownloadedFile()}
                      >
                        打开安装包所在文件夹
                      </button>
                    </>
                  ) : (
                    <>
                      <button
                        type="button"
                        className="fc-btn fc-btn-primary fc-btn-sm"
                        onClick={() => void update.revealDownloadedFile()}
                      >
                        打开安装包所在文件夹
                      </button>
                      {update.distributionKind !== 'installed' && (
                        <button
                          type="button"
                          className="fc-btn fc-btn-secondary fc-btn-sm"
                          onClick={() => void update.openDataDir()}
                        >
                          打开当前数据目录
                        </button>
                      )}
                    </>
                  )}
                  <button
                    type="button"
                    className="fc-btn fc-btn-secondary fc-btn-sm"
                    disabled={update.quitting || update.installing}
                    onClick={() => void handleSafeQuit(false)}
                  >
                    {update.quitting ? '正在等待任务空闲并退出…' : '安全退出托盘'}
                  </button>
                </div>
                {confirmForceInstall && update.canAutoInstall && (
                  <div className="fc-update-force-row">
                    <span className="fc-hint">当前仍有进行中任务；如确认需中止等待并立即升级，也可强制安装：</span>
                    <button
                      type="button"
                      className="fc-btn fc-btn-ghost fc-btn-sm"
                      disabled={update.installing || update.quitting}
                      onClick={() => void handleInPlaceInstall(true)}
                    >
                      强制安装
                    </button>
                  </div>
                )}
                {confirmForceQuit && (
                  <div className="fc-update-force-row">
                    <span className="fc-hint">若确认需强制中止当前等待，也可强制退出：</span>
                    <button
                      type="button"
                      className="fc-btn fc-btn-ghost fc-btn-sm"
                      disabled={update.quitting || update.installing}
                      onClick={() => void handleSafeQuit(true)}
                    >
                      强制退出
                    </button>
                  </div>
                )}
              </div>
            )}

            {!isDownloading && !isReady && (
              <div className="fc-update-btn-row">
                <button
                  type="button"
                  className="fc-btn fc-btn-primary"
                  disabled={update.busyAction}
                  onClick={() => void update.startDesktopDownload(preferredDesktopAsset)}
                >
                  <DownloadIcon width={15} height={15} />
                  <span>
                    {preferredDesktopAsset === 'installer'
                      ? `下载新版安装程序 (.exe${formatUpdateBytes(dState.latestRelease.installer.fileSize) ? ` · ${formatUpdateBytes(dState.latestRelease.installer.fileSize)}` : ''})`
                      : `下载新版便携包 (.zip${formatUpdateBytes(dState.latestRelease.portable.fileSize) ? ` · ${formatUpdateBytes(dState.latestRelease.portable.fileSize)}` : ''})`}
                  </span>
                </button>
                <button
                  type="button"
                  className="fc-btn fc-btn-secondary fc-btn-sm"
                  disabled={update.busyAction}
                  onClick={() => void update.startDesktopDownload(alternateDesktopAsset)}
                >
                  {alternateDesktopAsset === 'portable' ? '改为下载便携包 (.zip)' : '改为下载安装版 (.exe)'}
                </button>
                {update.distributionKind === 'portable' && (
                  <button
                    type="button"
                    className="fc-btn fc-btn-ghost fc-btn-sm"
                    onClick={() => void update.openDataDir()}
                  >
                    打开数据目录
                  </button>
                )}
              </div>
            )}
          </section>
        )}

        {update.mode === 'web' && update.updateAvailable && (
          <section className="fc-update-section">
            <div className="fc-update-section-head">
              <h3>服务端升级指引</h3>
              {update.dockerDigest && (
                <code className="fc-hint fc-mono" title={update.dockerDigest}>
                  {update.dockerDigest.slice(0, 19)}…
                </code>
              )}
            </div>
            <p className="fc-hint">{dockerGuide.hint}</p>

            {dockerGuide.canCopyCommand && dockerGuide.primaryCommand && (
              <div className="fc-update-cmd-box">
                <code className="fc-mono">{dockerGuide.primaryCommand}</code>
                <button
                  type="button"
                  className="fc-btn fc-btn-secondary fc-btn-sm"
                  onClick={() => void copyCommand(dockerGuide.primaryCommand, 'primary')}
                >
                  {copiedKey === 'primary' ? <CheckIcon width={14} height={14} /> : <CopyIcon width={14} height={14} />}
                  <span>{copiedKey === 'primary' ? '已复制' : '复制命令'}</span>
                </button>
              </div>
            )}

            {dockerGuide.canCopyCommand &&
              dockerGuide.pinnedCommand &&
              dockerGuide.pinnedCommand !== dockerGuide.primaryCommand && (
                <details className="fc-update-alt-details">
                  <summary>如果 Compose 锁定了具体版本号，点击展开显式标签升级命令</summary>
                  <div className="fc-update-cmd-box" style={{ marginTop: 8 }}>
                    <code className="fc-mono">{dockerGuide.pinnedCommand}</code>
                    <button
                      type="button"
                      className="fc-btn fc-btn-secondary fc-btn-sm"
                      onClick={() => void copyCommand(dockerGuide.pinnedCommand!, 'pinned')}
                    >
                      {copiedKey === 'pinned' ? <CheckIcon width={14} height={14} /> : <CopyIcon width={14} height={14} />}
                      <span>{copiedKey === 'pinned' ? '已复制' : '复制'}</span>
                    </button>
                  </div>
                </details>
              )}

            <ol className="fc-update-steps">
              {dockerGuide.steps.map((step) => (
                <li key={step}>{step}</li>
              ))}
            </ol>
          </section>
        )}

        {/* Aggregated changelog across skipped versions */}
        <section className="fc-update-section">
          <div className="fc-update-section-head">
            <h3>
              {skipped.length > 0
                ? `本次将跨越 ${skipped.length} 个版本的更新内容`
                : '近期版本变更记录'}
            </h3>
            <div className="fc-update-links">
              <a
                href={PROJECT_LINKS.websiteUrl}
                target="_blank"
                rel="noopener noreferrer"
                className="fc-link-inline"
                onClick={(e) => handleExternalClick(e, PROJECT_LINKS.websiteUrl)}
              >
                官网下载 <ExternalLinkIcon width={12} height={12} />
              </a>
              <a
                href={releaseUrl}
                target="_blank"
                rel="noopener noreferrer"
                className="fc-link-inline"
                onClick={(e) => handleExternalClick(e, releaseUrl)}
              >
                GitHub Release <ExternalLinkIcon width={12} height={12} />
              </a>
            </div>
          </div>

          {skipped.length === 0 && earlier.length === 0 ? (
            <p className="fc-hint">
              {update.configured
                ? '暂无已拉取的更新日志，点击右上角「立即检查」即可获取。'
                : '当前环境未配置自动更新源，可点击上方「官网下载」或「GitHub Release」查看完整发布记录。'}
            </p>
          ) : (
            <div className="fc-update-changelog-list">
              {skipped.map((item) => (
                <article key={item.versionName} className="fc-update-changelog-item is-new">
                  <div className="fc-update-changelog-head">
                    <strong>v{item.versionName}</strong>
                    {item.publishedAt && <span className="fc-hint">{item.publishedAt}</span>}
                  </div>
                  <pre className="fc-update-changelog-body">{item.changelog}</pre>
                </article>
              ))}

              {earlier.length > 0 && (
                <>
                  {skipped.length > 0 && (
                    <button
                      type="button"
                      className="fc-btn fc-btn-ghost fc-btn-sm"
                      style={{ alignSelf: 'flex-start' }}
                      onClick={() => setShowEarlier((prev) => !prev)}
                    >
                      {showEarlier ? '收起更早版本记录' : `展开更早 ${earlier.length} 个历史版本`}
                    </button>
                  )}
                  {(skipped.length === 0 || showEarlier) &&
                    earlier.map((item) => (
                      <article key={item.versionName} className="fc-update-changelog-item">
                        <div className="fc-update-changelog-head">
                          <strong>v{item.versionName}</strong>
                          {item.publishedAt && <span className="fc-hint">{item.publishedAt}</span>}
                        </div>
                        <pre className="fc-update-changelog-body">{item.changelog}</pre>
                      </article>
                    ))}
                </>
              )}
            </div>
          )}
        </section>

        {/* Ignore / unignore controls */}
        {update.updateAvailable && targetLabel && (update.mode === 'desktop' || canManageWebSettings) && (
          <div className="fc-update-foot-actions">
            {isIgnored ? (
              <button
                type="button"
                className="fc-btn fc-btn-ghost fc-btn-sm"
                disabled={update.busyAction}
                onClick={() => void update.clearIgnoredVersion()}
              >
                恢复 {targetLabel} 侧栏提醒
              </button>
            ) : (
              <button
                type="button"
                className="fc-btn fc-btn-ghost fc-btn-sm"
                disabled={update.busyAction}
                onClick={() => void update.ignoreTargetVersion()}
              >
                暂时忽略 {targetLabel}
              </button>
            )}
          </div>
        )}
      </div>
    </DrawerShell>
  )
}
