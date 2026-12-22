import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { api, ApiError } from '../api.ts'
import { startForegroundPolling } from '../lib/foregroundPolling.ts'
import type { LoginStatus, LoginVerificationAction } from '../types.ts'

export function useQrLogin(
  accountId: string | null,
  active: boolean,
  onLoginSucceeded: () => Promise<void> | void,
) {
  const [qrStatus, setQrStatus] = useState<LoginStatus | null>(null)
  const [qrBlobUrl, setQrBlobUrl] = useState<string | null>(null)
  const [verifyOptions, setVerifyOptions] = useState<string[]>([])
  const [verifyAutoOption, setVerifyAutoOption] = useState<string | null>(null)
  const [verifyStage, setVerifyStage] = useState<string>('unknown')
  const [verifySmsSent, setVerifySmsSent] = useState(false)
  const [verifyMaskedPhone, setVerifyMaskedPhone] = useState<string | null>(null)
  const [verifyResendAfter, setVerifyResendAfter] = useState(0)
  const [verifyCaptchaRequired, setVerifyCaptchaRequired] = useState(false)
  const [verifyPageError, setVerifyPageError] = useState<string | null>(null)
  const [verifyBusy, setVerifyBusy] = useState(false)
  const [verifyFeedback, setVerifyFeedback] = useState<string | null>(null)

  const [windowStatus, setWindowStatus] = useState<LoginStatus | null>(null)
  const [error, setError] = useState<string | null>(null)

  const stopPollingRef = useRef<(() => void) | null>(null)
  const blobUrlRef = useRef<string | null>(null)
  const qrImageRef = useRef<string | null>(null)
  const qrEtagRef = useRef<string | null>(null)
  const sessionGenRef = useRef(0)
  const verifyBusyRef = useRef(false)
  const verificationRevRef = useRef(0)
  const onLoginSucceededRef = useRef(onLoginSucceeded)

  useLayoutEffect(() => {
    onLoginSucceededRef.current = onLoginSucceeded
  }, [onLoginSucceeded])

  const stopSession = useCallback(() => {
    sessionGenRef.current += 1
    stopPollingRef.current?.()
    stopPollingRef.current = null
    verifyBusyRef.current = false
  }, [])

  const replaceBlobUrl = useCallback((nextUrl: string | null) => {
    const prev = blobUrlRef.current
    blobUrlRef.current = nextUrl
    setQrBlobUrl(nextUrl)
    if (prev && prev !== nextUrl) {
      URL.revokeObjectURL(prev)
    }
  }, [])

  const resetVerification = useCallback(() => {
    setVerifyBusy(false)
    setVerifyOptions([])
    setVerifyAutoOption(null)
    setVerifyStage('unknown')
    setVerifySmsSent(false)
    setVerifyMaskedPhone(null)
    setVerifyResendAfter(0)
    setVerifyCaptchaRequired(false)
    setVerifyPageError(null)
    setVerifyFeedback(null)
  }, [])

  // Invalidate pending actions before another account or drawer can receive their results.
  useLayoutEffect(() => {
    setQrStatus(null)
    setWindowStatus(null)
    resetVerification()
    setError(null)
    replaceBlobUrl(null)
    qrImageRef.current = null
    qrEtagRef.current = null
    return () => {
      stopSession()
      if (blobUrlRef.current) {
        URL.revokeObjectURL(blobUrlRef.current)
        blobUrlRef.current = null
      }
    }
  }, [accountId, active, replaceBlobUrl, resetVerification, stopSession])

  // 1 秒本地倒计时同步重发冷却秒数，组件卸载或关闭抽屉自动清理
  useEffect(() => {
    if (!active || verifyResendAfter <= 0) return
    const timer = window.setTimeout(() => {
      setVerifyResendAfter((prev) => (prev > 0 ? prev - 1 : 0))
    }, 1000)
    return () => {
      window.clearTimeout(timer)
    }
  }, [active, verifyResendAfter])

  const pollLogin = useCallback((id: string, gen: number, mode: 'qr' | 'window') => {
    const isQr = mode === 'qr'
    const setStatus = isQr ? setQrStatus : setWindowStatus
    stopPollingRef.current = startForegroundPolling(async (signal) => {
      const isCurrent = () => !signal.aborted && gen === sessionGenRef.current
      const status = await (isQr
        ? api.qrLoginStatus(id, { signal })
        : api.loginStatus(id, { signal }))
      if (!isCurrent()) return false
      setStatus(status)

      if (status.state === 'succeeded' || status.state === 'failed' || status.state === 'expired') {
        setError(null)
        if (isQr) replaceBlobUrl(null)
        if (status.state === 'succeeded') {
          try {
            await onLoginSucceededRef.current()
          } catch {
            if (isCurrent()) setError('登录成功，但刷新账号状态失败')
          }
        }
        return false
      }

      if (isQr) {
        if (!status.qrImage) {
          if (qrImageRef.current) replaceBlobUrl(null)
          qrImageRef.current = null
          qrEtagRef.current = null
        } else {
          if (status.qrImage !== qrImageRef.current) {
            qrImageRef.current = status.qrImage
            qrEtagRef.current = null
          }
          const snapshot = await api.qrImageSnapshot(id, {
            signal,
            ifNoneMatch: qrEtagRef.current,
          })
          if (!isCurrent()) return false
          if (snapshot !== null) {
            replaceBlobUrl(URL.createObjectURL(snapshot.blob))
            qrEtagRef.current = snapshot.etag
          }
        }

        if (status.state === 'verification_required' && !verifyBusyRef.current) {
          const revision = verificationRevRef.current
          const opts = await api.loginVerificationOptions(id, { signal })
          if (!isCurrent()) return false
          if (revision === verificationRevRef.current && opts.state === 'verification_required') {
            setVerifyOptions(opts.options)
            setVerifyAutoOption(opts.autoOption ?? null)
            setVerifyStage(opts.stage ?? 'unknown')
            setVerifySmsSent(Boolean(opts.smsSent))
            setVerifyMaskedPhone(opts.maskedPhone ?? null)
            setVerifyResendAfter(Math.max(0, opts.resendAfterSeconds ?? 0))
            setVerifyCaptchaRequired(Boolean(opts.captchaRequired))
            setVerifyPageError(opts.errorMessage ?? null)
          }
        }
      }
      setError(null)
      return true
    }, {
      intervalMs: isQr ? 2500 : 2000,
      onError: (err) => {
        if (gen !== sessionGenRef.current) return false
        setError(err instanceof ApiError
          ? err.message
          : isQr ? '读取扫码状态失败' : '读取浏览器登录状态失败')
        return !(err instanceof ApiError && err.status === 401)
      },
    })
  }, [replaceBlobUrl])

  const startLogin = useCallback(async (mode: 'qr' | 'window') => {
    if (!active || !accountId) return
    stopSession()
    const gen = sessionGenRef.current
    setError(null)
    resetVerification()
    setQrStatus(null)
    setWindowStatus(null)
    qrImageRef.current = null
    qrEtagRef.current = null
    replaceBlobUrl(null)
    try {
      const status = await (mode === 'qr' ? api.startQrLogin(accountId) : api.startLogin(accountId))
      if (gen !== sessionGenRef.current) return
      const setStatus = mode === 'qr' ? setQrStatus : setWindowStatus
      setStatus(status)
      pollLogin(accountId, gen, mode)
    } catch (err) {
      if (gen !== sessionGenRef.current) return
      setError(err instanceof ApiError
        ? err.message
        : mode === 'qr' ? '启动截图扫码失败' : '拉起本机浏览器登录失败')
    }
  }, [accountId, active, pollLogin, replaceBlobUrl, resetVerification, stopSession])

  const startQr = useCallback(() => startLogin('qr'), [startLogin])
  const startWindow = useCallback(() => startLogin('window'), [startLogin])

  const verify = useCallback(async (
    request: (id: string) => Promise<LoginVerificationAction>,
    successMessage: string,
    errorMessage: string,
    onSuccess?: () => void,
  ) => {
    if (!active || !accountId || verifyBusyRef.current) return false
    const gen = sessionGenRef.current
    verificationRevRef.current += 1
    verifyBusyRef.current = true
    setVerifyBusy(true)
    setVerifyFeedback(null)
    try {
      const res = await request(accountId)
      if (gen !== sessionGenRef.current) return false
      if (res.ok) onSuccess?.()
      setVerifyFeedback(res.detail ?? (res.ok ? successMessage : errorMessage))
      return res.ok
    } catch (err) {
      if (gen === sessionGenRef.current) {
        setVerifyFeedback(err instanceof ApiError ? err.message : errorMessage)
      }
      return false
    } finally {
      if (gen === sessionGenRef.current) {
        verifyBusyRef.current = false
        setVerifyBusy(false)
      }
    }
  }, [accountId, active])

  const selectVerifyOption = useCallback(async (option: string) => {
    await verify(
      (id) => api.selectVerificationOption(id, option),
      '已选择验证方式',
      '切换验证方式失败',
    )
  }, [verify])

  const submitVerifyCode = useCallback(async (code: string) => {
    const trimmed = code.trim()
    if (!trimmed) return false
    return verify(
      (id) => api.submitVerificationCode(id, trimmed),
      '验证码已提交，正在等待平台确认…',
      '提交验证码失败',
    )
  }, [verify])

  const resendVerifyCode = useCallback(async () => {
    if (verifyResendAfter > 0) return false
    return verify(
      (id) => api.resendVerificationCode(id),
      '已重新发送验证码，请留意手机短信',
      '重新发送验证码失败',
      () => {
        setVerifySmsSent(true)
        setVerifyResendAfter(60)
      },
    )
  }, [verify, verifyResendAfter])

  const cancelAllLogin = useCallback(async () => {
    if (!active || !accountId) return
    stopSession()
    const gen = sessionGenRef.current
    resetVerification()
    setError(null)
    try {
      const status = await api.cancelLogin(accountId)
      if (gen !== sessionGenRef.current) return
      setQrStatus(status)
      setWindowStatus(status)
      replaceBlobUrl(null)
      qrImageRef.current = null
      qrEtagRef.current = null
    } catch (err) {
      if (gen !== sessionGenRef.current) return
      setError(err instanceof ApiError ? err.message : '取消登录流程失败')
      // A failed cancel leaves the backend flow active; keep the existing session observable.
      pollLogin(accountId, gen, qrStatus ? 'qr' : 'window')
    }
  }, [accountId, active, pollLogin, qrStatus, replaceBlobUrl, resetVerification, stopSession])

  return {
    qrStatus,
    qrBlobUrl,
    verifyOptions,
    verifyAutoOption,
    verifyStage,
    verifySmsSent,
    verifyMaskedPhone,
    verifyResendAfter,
    verifyCaptchaRequired,
    verifyPageError,
    verifyBusy,
    verifyFeedback,
    windowStatus,
    error,
    startQr,
    selectVerifyOption,
    submitVerifyCode,
    resendVerifyCode,
    startWindow,
    cancelAllLogin,
  }
}
