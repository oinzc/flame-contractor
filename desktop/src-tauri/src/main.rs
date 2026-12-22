#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod updater;
mod window_prefs;

use rand::RngCore;
use serde::Serialize;
use std::collections::VecDeque;
use std::env;
use std::fs;
use std::io::{self, Read, Write};
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::{Arc, Mutex, RwLock, TryLockError};
use std::time::{Duration, Instant};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Manager, RunEvent, State, WindowEvent};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt};
use updater::{
    detect_runtime_distribution_kind, drain_and_shutdown_backend_detailed, is_allowed_project_url,
    resume_maintenance_backend_checked, wait_backend_health, DesktopSafeQuitResult,
    DesktopUpdateCoordinator, DesktopUpdateState, ResumeMaintenanceState,
};

#[cfg(windows)]
use std::os::windows::io::AsRawHandle;
#[cfg(windows)]
use std::os::windows::process::CommandExt;

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const TRAY_ID: &str = "flame-main-tray";
const RESTART_WINDOW: Duration = Duration::from_secs(600);
const RESTART_LIMIT: usize = 5;
const SIDECAR_LOG_BYTES: u64 = 1024 * 1024;

const LIFECYCLE_IDLE: u8 = 0;
const LIFECYCLE_BUSY: u8 = 1;
const LIFECYCLE_EXITING: u8 = 2;

#[derive(Default)]
struct SidecarLifecycle(AtomicU8);

impl SidecarLifecycle {
    fn try_begin(&self) -> Option<SidecarOperation<'_>> {
        self.0
            .compare_exchange(LIFECYCLE_IDLE, LIFECYCLE_BUSY, Ordering::AcqRel, Ordering::Acquire)
            .ok()?;
        Some(SidecarOperation(self))
    }

    fn mark_exiting(&self) {
        self.0.store(LIFECYCLE_EXITING, Ordering::Release);
    }

    fn is_exiting(&self) -> bool {
        self.0.load(Ordering::Acquire) == LIFECYCLE_EXITING
    }
}

struct SidecarOperation<'a>(&'a SidecarLifecycle);

impl Drop for SidecarOperation<'_> {
    fn drop(&mut self) {
        let _ = self.0.0.compare_exchange(
            LIFECYCLE_BUSY, LIFECYCLE_IDLE, Ordering::AcqRel, Ordering::Acquire,
        );
    }
}

#[derive(Default)]
struct SidecarRestartBudget {
    recent_attempts: VecDeque<Instant>,
}

impl SidecarRestartBudget {
    fn retry_delay(&mut self, now: Instant) -> Duration {
        while self.recent_attempts.front().is_some_and(|at| now.duration_since(*at) >= RESTART_WINDOW) {
            self.recent_attempts.pop_front();
        }
        if self.recent_attempts.len() == RESTART_LIMIT {
            return RESTART_WINDOW.saturating_sub(now.duration_since(self.recent_attempts[0]));
        }
        Duration::from_secs(1 << self.recent_attempts.len())
    }
}

struct SidecarLog {
    path: PathBuf,
    write_lock: Mutex<()>,
}

impl SidecarLog {
    fn new(data_dir: &Path) -> Self {
        Self { path: data_dir.join("logs/sidecar-stderr.log"), write_lock: Mutex::new(()) }
    }

    fn write(&self, bytes: &[u8]) -> io::Result<()> {
        let _guard = self.write_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent)?;
        }
        let limit = SIDECAR_LOG_BYTES as usize;
        let bytes = &bytes[bytes.len().saturating_sub(limit)..];
        if fs::metadata(&self.path).is_ok_and(|meta| meta.len() + bytes.len() as u64 > SIDECAR_LOG_BYTES) {
            let previous = self.path.with_extension("log.1");
            if fs::rename(&self.path, previous).is_err() {
                // 若日志查看器锁住旧副本，仍将当前日志的大小限制在上限内。
                fs::File::create(&self.path)?;
            }
        }
        fs::OpenOptions::new().create(true).append(true).open(&self.path)?.write_all(bytes)
    }

    fn diagnostic(&self, message: &str) {
        let _ = self.write(format!("[desktop] {message}\n").as_bytes());
    }
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct DesktopBootstrap {
    desktop_mode: bool,
    api_base_url: String,
    desktop_token: String,
    data_dir: String,
    version: String,
    distribution_kind: String,
    update_configured: bool,
}

#[cfg(windows)]
struct WindowsJob(windows_sys::Win32::Foundation::HANDLE);

#[cfg(windows)]
unsafe impl Send for WindowsJob {}

#[cfg(windows)]
impl Drop for WindowsJob {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                windows_sys::Win32::Foundation::CloseHandle(self.0);
            }
        }
    }
}

struct BackendProcess {
    child: Option<Child>,
    #[cfg(windows)]
    _job: Option<WindowsJob>,
}

impl BackendProcess {
    fn empty() -> Self {
        Self {
            child: None,
            #[cfg(windows)]
            _job: None,
        }
    }

    fn is_running(&mut self) -> bool {
        let Some(child) = self.child.as_mut() else {
            return false;
        };
        match child.try_wait() {
            Ok(Some(_)) => {
                self.child = None;
                #[cfg(windows)]
                {
                    self._job = None;
                }
                false
            }
            Ok(None) => true,
            Err(_) => true,
        }
    }

    fn wait_exit_briefly(&mut self, timeout: Duration) -> bool {
        let Some(child) = self.child.as_mut() else {
            return true;
        };
        let deadline = std::time::Instant::now() + timeout;
        while std::time::Instant::now() < deadline {
            match child.try_wait() {
                Ok(Some(_)) => {
                    self.child = None;
                    #[cfg(windows)]
                    {
                        self._job = None;
                    }
                    return true;
                }
                Ok(None) => std::thread::sleep(Duration::from_millis(80)),
                Err(_) => break,
            }
        }
        false
    }

    fn stop(&mut self) {
        if let Some(mut child) = self.child.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
        #[cfg(windows)]
        {
            self._job = None;
        }
    }
}

impl Drop for BackendProcess {
    fn drop(&mut self) {
        self.stop();
    }
}

struct DesktopState {
    window_prefs: Mutex<window_prefs::WindowPrefs>,
    bootstrap: RwLock<DesktopBootstrap>,
    data_dir: PathBuf,
    backend: Mutex<BackendProcess>,
    lifecycle: SidecarLifecycle,
    sidecar_log: Arc<SidecarLog>,
    updater: Arc<DesktopUpdateCoordinator>,
    tray_update_item: Mutex<Option<MenuItem<tauri::Wry>>>,
}

fn generate_handshake_token() -> String {
    let mut bytes = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut bytes);
    let mut out = String::with_capacity(64);
    for b in bytes {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{:02x}", b);
    }
    out
}

fn pick_free_loopback_port_preferring(preferred: Option<u16>) -> u16 {
    if let Some(p) = preferred {
        if p > 0 && TcpListener::bind(("127.0.0.1", p)).is_ok() {
            return p;
        }
    }
    if let Ok(raw) = env::var("FLAME_DESKTOP_PORT") {
        if let Ok(port) = raw.trim().parse::<u16>() {
            if port > 0 && TcpListener::bind(("127.0.0.1", port)).is_ok() {
                return port;
            }
        }
    }
    TcpListener::bind(("127.0.0.1", 0))
        .and_then(|listener| listener.local_addr())
        .map(|addr| addr.port())
        .unwrap_or(18420)
}

fn pick_free_loopback_port() -> u16 {
    pick_free_loopback_port_preferring(None)
}

#[cfg(all(windows, not(debug_assertions)))]
fn is_dir_writable(dir: &Path) -> bool {
    if fs::create_dir_all(dir).is_err() {
        return false;
    }
    let probe = dir.join(format!(".flame_write_probe_{}", std::process::id()));
    match fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&probe)
    {
        Ok(_) => {
            let _ = fs::remove_file(&probe);
            true
        }
        Err(_) => false,
    }
}

fn resolve_data_dir(app: &AppHandle) -> PathBuf {
    if let Ok(raw) = env::var("FLAME_DATA_DIR") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            let path = PathBuf::from(trimmed);
            let _ = fs::create_dir_all(&path);
            return path;
        }
    }
    #[cfg(all(windows, not(debug_assertions)))]
    if let Ok(cur_exe) = env::current_exe() {
        if let Some(install_dir) = cur_exe.parent() {
            let portable = install_dir.join("data");
            if is_dir_writable(&portable) {
                return portable;
            }
        }
    }
    #[cfg(windows)]
    if let Ok(local_app_data) = env::var("LOCALAPPDATA") {
        let trimmed = local_app_data.trim();
        if !trimmed.is_empty() {
            let path = PathBuf::from(trimmed).join("FlameContractor");
            let _ = fs::create_dir_all(&path);
            return path;
        }
    }
    let fallback = app
        .path()
        .app_local_data_dir()
        .unwrap_or_else(|_| env::temp_dir().join("FlameContractor"));
    let _ = fs::create_dir_all(&fallback);
    fallback
}

fn resolve_backend_executable(app: &AppHandle) -> Option<PathBuf> {
    if let Ok(explicit) = env::var("FLAME_DESKTOP_BACKEND_EXE") {
        let path = PathBuf::from(explicit.trim());
        if path.is_file() {
            return Some(path);
        }
    }

    let exe_name = if cfg!(windows) {
        "flame-backend.exe"
    } else {
        "flame-backend"
    };

    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(res_dir) = app.path().resource_dir() {
        candidates.push(res_dir.join("backend").join(exe_name));
        candidates.push(res_dir.join("resources").join("backend").join(exe_name));
    }
    if let Ok(cur_exe) = env::current_exe() {
        if let Some(parent) = cur_exe.parent() {
            candidates.push(parent.join("backend").join(exe_name));
            candidates.push(parent.join("resources").join("backend").join(exe_name));
        }
    }
    if let Ok(cwd) = env::current_dir() {
        candidates.push(cwd.join("resources").join("backend").join(exe_name));
        candidates.push(
            cwd.join("src-tauri")
                .join("resources")
                .join("backend")
                .join(exe_name),
        );
        candidates.push(
            cwd.join("desktop")
                .join("src-tauri")
                .join("resources")
                .join("backend")
                .join(exe_name),
        );
    }

    candidates.into_iter().find(|path| path.is_file())
}

#[cfg(windows)]
fn attach_kill_on_close_job(child: &Child) -> io::Result<WindowsJob> {
    use std::mem::{size_of, zeroed};
    use windows_sys::Win32::System::JobObjects::{
        AssignProcessToJobObject, CreateJobObjectW, JobObjectExtendedLimitInformation,
        SetInformationJobObject, JOBOBJECT_EXTENDED_LIMIT_INFORMATION,
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
    };

    unsafe {
        let handle = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if handle.is_null() {
            return Err(io::Error::last_os_error());
        }
        let job = WindowsJob(handle);
        let mut info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = zeroed();
        info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        let ok_info = SetInformationJobObject(
            job.0,
            JobObjectExtendedLimitInformation,
            &info as *const _ as *const _,
            size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
        );
        if ok_info == 0 {
            return Err(io::Error::last_os_error());
        }
        let ok_assign = AssignProcessToJobObject(job.0, child.as_raw_handle() as _);
        if ok_assign == 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(job)
    }
}

fn spawn_backend(
    backend_exe: &Path,
    port: u16,
    data_dir: &Path,
    desktop_token: &str,
    stderr_log: &Arc<SidecarLog>,
) -> std::io::Result<BackendProcess> {
    let mut cmd = Command::new(backend_exe);
    cmd.env("FLAME_PORT", port.to_string())
        .env("FLAME_DATA_DIR", data_dir)
        .env("FLAME_DESKTOP_MODE", "true")
        .env("FLAME_DESKTOP_TOKEN", desktop_token)
        .env("FLAME_SERVE_FRONTEND", "false")
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped());

    #[cfg(windows)]
    {
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = cmd.spawn()?;
    #[cfg(windows)]
    let job = match attach_kill_on_close_job(&child) {
        Ok(job) => Some(job),
        Err(error) => {
            stderr_log.diagnostic(&format!("Windows Job Object 挂载失败：{error}"));
            None
        }
    };

    let stderr = child.stderr.take();
    let backend = BackendProcess {
        child: Some(child),
        #[cfg(windows)]
        _job: job,
    };
    if let Some(mut stderr) = stderr {
        let stderr_log = Arc::clone(stderr_log);
        std::thread::Builder::new().name("sidecar-stderr".to_string()).spawn(move || {
            let mut buf = [0; 8192];
            loop {
                match stderr.read(&mut buf) {
                    Ok(0) => break,
                    Ok(n) => {
                        // 写盘失败时继续排空管道，避免让 Sidecar 被 stderr 背压挂起。
                        let _ = stderr_log.write(&buf[..n]);
                    }
                    Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
                    Err(error) => {
                        stderr_log.diagnostic(&format!("读取 Sidecar stderr 失败：{error}"));
                        break;
                    }
                }
            }
        })?;
    }
    Ok(backend)
}

fn focus_main_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

fn emit_frontend_event<T: Serialize>(app: &AppHandle, event_type: &str, payload: &T) {
    let Some(window) = app.get_webview_window("main") else {
        return;
    };
    let envelope = serde_json::json!({
        "type": event_type,
        "payload": payload,
    });
    let Ok(serialized) = serde_json::to_string(&envelope) else {
        return;
    };
    let js = format!(
        "window.dispatchEvent(new CustomEvent('flame:desktop-event', {{ detail: {serialized} }}));"
    );
    let _ = window.eval(&js);
}

fn sync_tray_update_indicator(app: &AppHandle, state: &DesktopUpdateState) {
    let unignored_target = if state.update_available {
        state.latest_release.as_ref().and_then(|rel| {
            let ignored = state
                .ignored_version
                .as_deref()
                .map(|s| s.trim_start_matches(['v', 'V']))
                .unwrap_or("");
            if ignored.eq_ignore_ascii_case(rel.version_name.trim_start_matches(['v', 'V'])) {
                None
            } else {
                Some(rel.version_name.as_str())
            }
        })
    } else {
        None
    };

    if let Some(desktop_state) = app.try_state::<DesktopState>() {
        if let Ok(guard) = desktop_state.tray_update_item.lock() {
            if let Some(item) = guard.as_ref() {
                let label = match unignored_target {
                    Some(ver) => format!("发现新版本 v{ver}"),
                    None => "检查更新".to_string(),
                };
                let _ = item.set_text(label);
            }
        }
    }

    if let Some(tray) = app.tray_by_id(TRAY_ID) {
        let tip = match unignored_target {
            Some(ver) => format!("Flame Contractor · 发现新版本 v{ver}"),
            None => "Flame Contractor · 焰之契约者".to_string(),
        };
        let _ = tray.set_tooltip(Some(tip));
    }
}

fn open_directory_in_shell(path: &Path) {
    let _ = fs::create_dir_all(path);
    #[cfg(windows)]
    {
        let _ = Command::new("explorer").arg(path).spawn();
    }
    #[cfg(target_os = "macos")]
    {
        let _ = Command::new("open").arg(path).spawn();
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        let _ = Command::new("xdg-open").arg(path).spawn();
    }
}

fn reveal_file_in_shell(path: &Path) {
    #[cfg(windows)]
    {
        if path.is_file() {
            let arg = format!("/select,{}", path.to_string_lossy());
            let _ = Command::new("explorer").arg(arg).spawn();
            return;
        }
    }
    if let Some(parent) = path.parent() {
        open_directory_in_shell(parent);
    }
}

fn resolve_configured_update_manifest_url() -> Option<String> {
    if let Ok(runtime_url) = env::var("FLAME_WINDOWS_UPDATE_MANIFEST_URL") {
        let trimmed = runtime_url.trim();
        if !trimmed.is_empty() {
            return Some(trimmed.to_string());
        }
    }
    option_env!("FLAME_WINDOWS_UPDATE_MANIFEST_URL")
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn resolve_configured_updater_public_key() -> Option<String> {
    if let Ok(runtime_key) = env::var("FLAME_UPDATER_PUBLIC_KEY") {
        let trimmed = runtime_key.trim();
        if !trimmed.is_empty() {
            return Some(trimmed.to_string());
        }
    }
    option_env!("FLAME_UPDATER_PUBLIC_KEY")
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn parse_port_from_url(url: &str) -> Option<u16> {
    url::Url::parse(url).ok().and_then(|u| u.port())
}

fn recover_sidecar(
    app: &AppHandle,
    preferred_port: Option<u16>,
) -> Result<DesktopBootstrap, String> {
    let state = app
        .try_state::<DesktopState>()
        .ok_or_else(|| "桌面状态未初始化".to_string())?;
    let exe = resolve_backend_executable(app)
        .ok_or_else(|| "未找到内置后端可执行文件，无法恢复服务".to_string())?;
    let port = pick_free_loopback_port_preferring(preferred_port);
    let token = generate_handshake_token();
    let mut new_proc = spawn_backend(&exe, port, &state.data_dir, &token, &state.sidecar_log)
        .map_err(|e| format!("重启本地后端失败：{e}"))?;
    let new_url = format!("http://127.0.0.1:{port}");
    let Some(version) = wait_backend_health(&new_url, Duration::from_secs(20), || {
        !state.lifecycle.is_exiting() && new_proc.is_running()
    }) else {
        return Err("恢复的本地后端提前退出或在 20 秒内未就绪".to_string());
    };
    {
        let mut guard = state.backend.lock().unwrap_or_else(|e| e.into_inner());
        if state.lifecycle.is_exiting() {
            return Err("桌面应用正在退出".to_string());
        }
        *guard = new_proc;
    }
    let updated_bootstrap = {
        let mut guard = state.bootstrap.write().unwrap_or_else(|e| e.into_inner());
        guard.api_base_url = new_url;
        guard.desktop_token = token;
        guard.clone()
    };
    emit_frontend_event(app, "backend-reconnected", &updated_bootstrap);
    if let Some(snap) = state.updater.confirm_backend_health_version(&version) {
        emit_frontend_event(app, "update-state", &snap);
    }
    Ok(updated_bootstrap)
}

fn monitor_sidecar(app: &AppHandle, initial_url: &str) {
    let state = app.state::<DesktopState>();
    let version = wait_backend_health(initial_url, Duration::from_secs(30), || {
        !state.lifecycle.is_exiting() && match state.backend.try_lock() {
            Ok(mut backend) => backend.is_running(),
            Err(TryLockError::Poisoned(error)) => error.into_inner().is_running(),
            Err(TryLockError::WouldBlock) => true,
        }
    });
    if let Some(snap) = version.as_deref().and_then(|version| state.updater.confirm_backend_health_version(version)) {
        emit_frontend_event(app, "update-state", &snap);
    }

    let mut budget = SidecarRestartBudget::default();
    let mut next_attempt = None;
    while !state.lifecycle.is_exiting() {
        std::thread::sleep(Duration::from_millis(500));
        let Some(_operation) = state.lifecycle.try_begin() else { continue };
        if state.backend.lock().unwrap_or_else(|e| e.into_inner()).is_running() {
            next_attempt = None;
            continue;
        }

        let now = Instant::now();
        let due = next_attempt.get_or_insert_with(|| {
            state.sidecar_log.diagnostic("内置后端未运行，进入退避恢复");
            now + budget.retry_delay(now)
        });
        if now < *due {
            continue;
        }
        // 尝试前清理窗口边界处过期的记录。
        budget.retry_delay(now);
        budget.recent_attempts.push_back(now);
        if let Err(error) = recover_sidecar(app, None) {
            state.sidecar_log.diagnostic(&error);
        }
        next_attempt = None;
    }
}

fn maintenance_busy() -> DesktopSafeQuitResult {
    DesktopSafeQuitResult {
        exiting: false,
        active_tasks_count: 0,
        message: Some("桌面应用正在处理退出、更新或服务恢复，请稍后重试。".to_string()),
    }
}

/// 拉起独立于待覆盖 EXE 的 Windows 轻监控进程：
/// 不持有任何主程序或 Sidecar 文件句柄（不阻塞 NSIS 覆写）；若 NSIS 非零退出或异常中止未拉起 `/R`，
/// 自动重启现有主程序恢复托盘与定时续火。
#[cfg(windows)]
fn spawn_install_failure_watchdog(installer_pid: u32) {
    let Ok(app_exe) = env::current_exe() else {
        return;
    };
    let Some(app_exe_str) = app_exe.to_str() else {
        return;
    };
    let script = concat!(
        "$instPid = [int]$env:FLAME_INSTALLER_PID; ",
        "$exePath = $env:FLAME_RECOVERY_APP_EXE; ",
        "$exitCode = 0; ",
        "try { ",
        "  $p = [System.Diagnostics.Process]::GetProcessById($instPid); ",
        "  $p.WaitForExit(); ",
        "  $exitCode = $p.ExitCode; ",
        "} catch { $exitCode = 1 } ",
        "Start-Sleep -Milliseconds 1500; ",
        "if ($exitCode -ne 0 -and (Test-Path -LiteralPath $exePath)) { ",
        "  $exeNorm = [System.IO.Path]::GetFullPath($exePath).ToLowerInvariant(); ",
        "  $running = Get-Process -ErrorAction SilentlyContinue | Where-Object { ",
        "    try { $_.Path -and ([System.IO.Path]::GetFullPath($_.Path).ToLowerInvariant() -eq $exeNorm) } catch { $false } ",
        "  }; ",
        "  if (-not $running) { Start-Process -FilePath $exePath } ",
        "}"
    );
    let mut ps = Command::new("powershell.exe");
    ps.args(["-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script])
        .env("FLAME_INSTALLER_PID", installer_pid.to_string())
        .env("FLAME_RECOVERY_APP_EXE", app_exe_str)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .creation_flags(CREATE_NO_WINDOW);
    let _ = ps.spawn();
}

#[cfg(not(windows))]
fn spawn_install_failure_watchdog(_installer_pid: u32) {}

fn execute_in_place_install(app: &AppHandle, force: bool) -> DesktopSafeQuitResult {
    let Some(state) = app.try_state::<DesktopState>() else {
        return DesktopSafeQuitResult {
            exiting: false,
            active_tasks_count: 0,
            message: Some("桌面应用状态异常，无法执行安装".to_string()),
        };
    };
    let Some(_operation) = state.lifecycle.try_begin() else {
        return maintenance_busy();
    };

    // 排空前即通过受控路径校验并持锁验签（FILE_SHARE_READ），在排空与 spawn 完成前禁止任何进程篡改/替换文件。
    let verified_lock = match state.updater.acquire_verified_installer_lock() {
        Ok(lock) => lock,
        Err(msg) => {
            let snap = state.updater.snapshot();
            sync_tray_update_indicator(app, &snap);
            emit_frontend_event(app, "update-state", &snap);
            return DesktopSafeQuitResult {
                exiting: false,
                active_tasks_count: 0,
                message: Some(msg),
            };
        }
    };

    let (api_base_url, token, sidecar_running) = {
        let (url, tok) = {
            let guard = state.bootstrap.read().unwrap_or_else(|e| e.into_inner());
            (guard.api_base_url.clone(), guard.desktop_token.clone())
        };
        let running = state
            .backend
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_running();
        (url, tok, running)
    };
    let prev_port = parse_port_from_url(&api_base_url);

    // Phase 2 放宽等待上限至 90 秒，保证在途发送完整落库释放 Playwright。
    let detailed = drain_and_shutdown_backend_detailed(
        &api_base_url,
        &token,
        force,
        Duration::from_secs(90),
        sidecar_running,
    );
    if !detailed.result.exiting {
        if detailed.shutdown_indeterminate && sidecar_running {
            let exited = state
                .backend
                .lock()
                .map(|mut g| g.wait_exit_briefly(Duration::from_secs(12)))
                .unwrap_or(false);
            if exited {
                let recovery_note = match recover_sidecar(app, prev_port) {
                    Ok(_) => "内置服务在关闭超时后已退出，系统已自动重启服务并恢复页面连接，请重新点击安装。".to_string(),
                    Err(rec_err) => format!("内置服务关闭超时后自动恢复失败（{rec_err}），请重新启动应用。"),
                };
                return DesktopSafeQuitResult {
                    exiting: false,
                    active_tasks_count: 0,
                    message: Some(recovery_note),
                };
            }
        }
        return detailed.result;
    }

    if sidecar_running {
        if let Ok(mut guard) = state.backend.lock() {
            if force {
                if !guard.wait_exit_briefly(Duration::from_secs(2)) {
                    guard.stop();
                }
            } else if !guard.wait_exit_briefly(Duration::from_secs(10)) {
                drop(guard);
                let resume_state = resume_maintenance_backend_checked(&api_base_url, &token);
                if resume_state != ResumeMaintenanceState::Resumed {
                    let exited_late = state
                        .backend
                        .lock()
                        .map(|mut g| g.wait_exit_briefly(Duration::from_secs(8)))
                        .unwrap_or(false);
                    if exited_late {
                        let recovery_note = match recover_sidecar(app, prev_port) {
                            Ok(_) => "后台进程延迟退出后已自动重建内置服务并恢复连接，请稍后重试安装。".to_string(),
                            Err(rec_err) => format!("后台进程延迟退出且自动恢复失败（{rec_err}），请重启应用。"),
                        };
                        return DesktopSafeQuitResult {
                            exiting: false,
                            active_tasks_count: 0,
                            message: Some(recovery_note),
                        };
                    }
                }
                return DesktopSafeQuitResult {
                    exiting: false,
                    active_tasks_count: 1,
                    message: Some(
                        "后台进程在 10 秒内未完成退出，已取消覆盖安装以保护在途任务；可稍后再试或点击强制安装。"
                            .to_string(),
                    ),
                };
            }
        }
    }

    // 仅在 Sidecar 完全退出之后、且仍持有 FILE_SHARE_READ 锁的状态下以 Tauri NSIS passive 模式拉起已验签安装程序。
    let mut cmd = Command::new(&verified_lock.path);
    cmd.args(["/P", "/R", "/UPDATE"]);
    match cmd.spawn() {
        Ok(child) => {
            let installer_pid = child.id();
            drop(verified_lock);
            state.lifecycle.mark_exiting();
            spawn_install_failure_watchdog(installer_pid);
            let exit_handle = app.clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(120));
                exit_handle.exit(0);
            });
            DesktopSafeQuitResult {
                exiting: true,
                active_tasks_count: 0,
                message: None,
            }
        }
        Err(spawn_err) => {
            drop(verified_lock);
            let recovery_note = match recover_sidecar(app, prev_port) {
                Ok(_) => "已自动重启内置服务并恢复页面连接，可重试或打开文件夹手动安装。".to_string(),
                Err(rec_err) => format!("内置服务自动恢复失败（{rec_err}），请重新启动应用。"),
            };
            DesktopSafeQuitResult {
                exiting: false,
                active_tasks_count: 0,
                message: Some(format!("拉起安装程序失败（{spawn_err}）。{recovery_note}")),
            }
        }
    }
}

fn execute_safe_quit(app: &AppHandle, force: bool) -> DesktopSafeQuitResult {
    let Some(state) = app.try_state::<DesktopState>() else {
        app.exit(0);
        return DesktopSafeQuitResult {
            exiting: true,
            active_tasks_count: 0,
            message: None,
        };
    };
    let Some(_operation) = state.lifecycle.try_begin() else {
        return maintenance_busy();
    };
    let (api_base_url, token, sidecar_running) = {
        let (url, tok) = {
            let guard = state.bootstrap.read().unwrap_or_else(|e| e.into_inner());
            (guard.api_base_url.clone(), guard.desktop_token.clone())
        };
        let running = state
            .backend
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_running();
        (url, tok, running)
    };
    let prev_port = parse_port_from_url(&api_base_url);

    let detailed = drain_and_shutdown_backend_detailed(
        &api_base_url,
        &token,
        force,
        Duration::from_secs(30),
        sidecar_running,
    );
    if !detailed.result.exiting {
        if detailed.shutdown_indeterminate && sidecar_running {
            if let Some(state) = app.try_state::<DesktopState>() {
                let exited = state
                    .backend
                    .lock()
                    .map(|mut g| g.wait_exit_briefly(Duration::from_secs(12)))
                    .unwrap_or(false);
                if exited {
                    state.lifecycle.mark_exiting();
                    let exit_handle = app.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(80));
                        exit_handle.exit(0);
                    });
                    return DesktopSafeQuitResult {
                        exiting: true,
                        active_tasks_count: 0,
                        message: None,
                    };
                }
            }
        }
        return detailed.result;
    }

    if sidecar_running {
        if let Some(state) = app.try_state::<DesktopState>() {
            if let Ok(mut guard) = state.backend.lock() {
                if force {
                    if !guard.wait_exit_briefly(Duration::from_secs(1)) {
                        guard.stop();
                    }
                } else if !guard.wait_exit_briefly(Duration::from_secs(8)) {
                    drop(guard);
                    let resume_state = resume_maintenance_backend_checked(&api_base_url, &token);
                    if resume_state != ResumeMaintenanceState::Resumed {
                        let exited_late = state
                            .backend
                            .lock()
                            .map(|mut g| g.wait_exit_briefly(Duration::from_secs(8)))
                            .unwrap_or(false);
                        if exited_late {
                            let _ = recover_sidecar(app, prev_port);
                        }
                    }
                    return DesktopSafeQuitResult {
                        exiting: false,
                        active_tasks_count: 1,
                        message: Some(
                            "后台进程在 8 秒内未自然退出，已取消强杀以保护在途任务；可稍后再试或点击强制退出。"
                                .to_string(),
                        ),
                    };
                }
            }
        }
    }
    state.lifecycle.mark_exiting();
    let exit_handle = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(80));
        exit_handle.exit(0);
    });
    detailed.result
}

#[tauri::command]
fn get_desktop_bootstrap(state: State<'_, DesktopState>) -> DesktopBootstrap {
    state.bootstrap.read().unwrap().clone()
}

#[tauri::command]
fn get_close_to_tray(state: State<'_, DesktopState>) -> bool {
    state
        .window_prefs
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .close_to_tray
}

#[tauri::command]
fn set_close_to_tray(state: State<'_, DesktopState>, enabled: bool) -> Result<bool, String> {
    state
        .window_prefs
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .set_close_to_tray(&state.data_dir, enabled)
        .map_err(|e| format!("保存关闭窗口设置失败：{e}"))
}

fn request_safe_quit(app: &AppHandle, from_tray: bool) {
    let handle = app.clone();
    std::thread::spawn(move || {
        let result = execute_safe_quit(&handle, false);
        if !result.exiting {
            focus_main_window(&handle);
            if from_tray {
                emit_frontend_event(&handle, "open-update-drawer", &serde_json::json!({}));
            } else {
                emit_frontend_event(&handle, "quit-blocked", &result);
            }
        }
    });
}

#[tauri::command]
fn get_autostart(app: AppHandle) -> Result<bool, String> {
    app.autolaunch().is_enabled().map_err(|e| e.to_string())
}

#[tauri::command]
fn set_autostart(app: AppHandle, enabled: bool) -> Result<bool, String> {
    let manager = app.autolaunch();
    if enabled {
        manager.enable().map_err(|e| e.to_string())?;
    } else {
        manager.disable().map_err(|e| e.to_string())?;
    }
    manager.is_enabled().map_err(|e| e.to_string())
}

#[tauri::command]
fn open_data_dir(state: State<'_, DesktopState>) {
    open_directory_in_shell(&state.data_dir);
}

#[tauri::command]
fn open_external_url(url: String) -> Result<(), String> {
    let trimmed = url.trim();
    if !is_allowed_project_url(trimmed) {
        return Err("仅允许打开官方项目、官网与 Windows 下载链接".to_string());
    }
    #[cfg(target_os = "windows")]
    {
        Command::new("rundll32")
            .args(["url.dll,FileProtocolHandler", trimmed])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(trimmed)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        Command::new("xdg-open")
            .arg(trimmed)
            .spawn()
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
fn get_desktop_update_state(state: State<'_, DesktopState>) -> DesktopUpdateState {
    state.updater.snapshot()
}

#[tauri::command]
async fn check_desktop_updates(
    app: AppHandle,
    state: State<'_, DesktopState>,
    manual: bool,
) -> Result<DesktopUpdateState, String> {
    let updater = Arc::clone(&state.updater);
    let app_clone = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let next = updater.check_for_updates(manual);
        sync_tray_update_indicator(&app_clone, &next);
        emit_frontend_event(&app_clone, "update-state", &next);
        next
    })
    .await
    .map_err(|e| format!("后台检查更新任务失败：{e}"))
}

#[tauri::command]
fn set_desktop_update_settings(
    app: AppHandle,
    state: State<'_, DesktopState>,
    auto_check: Option<bool>,
    ignored_version: Option<String>,
    clear_ignored_version: bool,
) -> DesktopUpdateState {
    let next = state
        .updater
        .set_settings(auto_check, ignored_version, clear_ignored_version);
    sync_tray_update_indicator(&app, &next);
    emit_frontend_event(&app, "update-state", &next);
    next
}

#[tauri::command]
fn download_desktop_update(
    app: AppHandle,
    state: State<'_, DesktopState>,
    asset_kind: Option<String>,
) -> DesktopUpdateState {
    let emit_handle = app.clone();
    state.updater.start_download(asset_kind, move |snap| {
        sync_tray_update_indicator(&emit_handle, &snap);
        emit_frontend_event(&emit_handle, "update-state", &snap);
    })
}

#[tauri::command]
fn cancel_desktop_update_download(
    app: AppHandle,
    state: State<'_, DesktopState>,
) -> DesktopUpdateState {
    let next = state.updater.cancel_download();
    emit_frontend_event(&app, "update-state", &next);
    next
}

#[tauri::command]
fn reveal_downloaded_update(state: State<'_, DesktopState>) -> Result<(), String> {
    let Some(path) = state.updater.downloaded_file_path() else {
        return Err("尚未找到已校验完成的更新包".to_string());
    };
    reveal_file_in_shell(&path);
    Ok(())
}

#[tauri::command]
async fn safe_quit_desktop(app: AppHandle, force: bool) -> Result<DesktopSafeQuitResult, String> {
    let app_clone = app.clone();
    tauri::async_runtime::spawn_blocking(move || execute_safe_quit(&app_clone, force))
        .await
        .map_err(|e| format!("安全退出任务异常：{e}"))
}

#[tauri::command]
async fn install_desktop_update_now(
    app: AppHandle,
    force: bool,
) -> Result<DesktopSafeQuitResult, String> {
    let app_clone = app.clone();
    tauri::async_runtime::spawn_blocking(move || execute_in_place_install(&app_clone, force))
        .await
        .map_err(|e| format!("原地安装任务异常：{e}"))
}

#[tauri::command]
fn dismiss_desktop_post_upgrade_notice(
    app: AppHandle,
    state: State<'_, DesktopState>,
) -> DesktopUpdateState {
    let next = state.updater.dismiss_post_upgrade_notice();
    emit_frontend_event(&app, "update-state", &next);
    next
}

fn main() {
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            focus_main_window(app);
        }))
        .plugin(tauri_plugin_autostart::init(
            MacosLauncher::LaunchAgent,
            None,
        ))
        .invoke_handler(tauri::generate_handler![
            get_desktop_bootstrap,
            get_close_to_tray,
            set_close_to_tray,
            get_autostart,
            set_autostart,
            open_data_dir,
            open_external_url,
            get_desktop_update_state,
            check_desktop_updates,
            set_desktop_update_settings,
            download_desktop_update,
            cancel_desktop_update_download,
            reveal_downloaded_update,
            safe_quit_desktop,
            install_desktop_update_now,
            dismiss_desktop_post_upgrade_notice,
        ])
        .setup(|app| {
            let handle = app.handle().clone();
            let data_dir = resolve_data_dir(&handle);
            let port = pick_free_loopback_port();
            let token = generate_handshake_token();
            let version = app.package_info().version.to_string();
            let dist_kind = detect_runtime_distribution_kind();
            let updater = Arc::new(DesktopUpdateCoordinator::new(
                resolve_configured_update_manifest_url(),
                resolve_configured_updater_public_key(),
                version.clone(),
                dist_kind,
                data_dir.clone(),
            ));

            let sidecar_log = Arc::new(SidecarLog::new(&data_dir));
            let backend_proc = match resolve_backend_executable(&handle) {
                Some(exe) => match spawn_backend(&exe, port, &data_dir, &token, &sidecar_log) {
                    Ok(proc) => proc,
                    Err(err) => {
                        let msg = format!("启动内置后端失败 ({}): {}", exe.display(), err);
                        eprintln!("{msg}");
                        sidecar_log.diagnostic(&msg);
                        BackendProcess::empty()
                    }
                },
                None => {
                    let msg = "未找到打包后的 flame-backend 可执行文件";
                    eprintln!("{msg}");
                    sidecar_log.diagnostic(msg);
                    BackendProcess::empty()
                }
            };

            let bootstrap = DesktopBootstrap {
                desktop_mode: true,
                api_base_url: format!("http://127.0.0.1:{port}"),
                desktop_token: token,
                data_dir: data_dir.to_string_lossy().to_string(),
                version,
                distribution_kind: dist_kind.as_str().to_string(),
                update_configured: updater.is_configured(),
            };

            let update_item = MenuItem::with_id(app, "check_update", "检查更新", true, None::<&str>)?;
            let open_item = MenuItem::with_id(app, "open", "打开主界面", true, None::<&str>)?;
            let dir_item = MenuItem::with_id(app, "data_dir", "打开数据目录", true, None::<&str>)?;
            let sep = PredefinedMenuItem::separator(app)?;
            let quit_item = MenuItem::with_id(app, "quit", "彻底退出", true, None::<&str>)?;
            let menu = Menu::with_items(
                app,
                &[&update_item, &open_item, &dir_item, &sep, &quit_item],
            )?;

            app.manage(DesktopState {
                window_prefs: Mutex::new(window_prefs::WindowPrefs::load(&data_dir)),
                bootstrap: RwLock::new(bootstrap),
                data_dir: data_dir.clone(),
                backend: Mutex::new(backend_proc),
                lifecycle: SidecarLifecycle::default(),
                sidecar_log,
                updater: Arc::clone(&updater),
                tray_update_item: Mutex::new(Some(update_item)),
            });

            let mut tray_builder = TrayIconBuilder::with_id(TRAY_ID)
                .menu(&menu)
                .tooltip("Flame Contractor · 焰之契约者")
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "check_update" => {
                        focus_main_window(app);
                        emit_frontend_event(app, "open-update-drawer", &serde_json::json!({}));
                    }
                    "open" => focus_main_window(app),
                    "data_dir" => {
                        if let Some(state) = app.try_state::<DesktopState>() {
                            open_directory_in_shell(&state.data_dir);
                        }
                    }
                    "quit" => request_safe_quit(app, true),
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        focus_main_window(tray.app_handle());
                    }
                });

            if let Some(icon) = app.default_window_icon().cloned() {
                tray_builder = tray_builder.icon(icon);
            }
            tray_builder.build(app)?;

            // 侧车健康验活与运行时崩溃看门狗线程
            let verify_handle = handle.clone();
            let verify_url = format!("http://127.0.0.1:{port}");
            std::thread::spawn(move || {
                monitor_sidecar(&verify_handle, &verify_url);
            });

            // 启动后台常驻静默检查线程：5 秒后首查，此后每 1 小时评估 6 小时成功节流与失败退避
            let bg_handle = handle.clone();
            let bg_updater = Arc::clone(&updater);
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_secs(5));
                loop {
                    let snap = bg_updater.check_for_updates(false);
                    sync_tray_update_indicator(&bg_handle, &snap);
                    emit_frontend_event(&bg_handle, "update-state", &snap);
                    std::thread::sleep(Duration::from_secs(3600));
                }
            });

            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                let close_to_tray = window
                    .try_state::<DesktopState>()
                    .map(get_close_to_tray)
                    .unwrap_or(true);
                if close_to_tray {
                    let _ = window.hide();
                } else {
                    request_safe_quit(window.app_handle(), false);
                }
            }
        })
        .build(tauri::generate_context!())
        .expect("构建 Flame Contractor 桌面应用失败");

    app.run(|app_handle, event| {
        if let RunEvent::Exit = event {
            if let Some(state) = app_handle.try_state::<DesktopState>() {
                state.lifecycle.mark_exiting();
                state
                    .backend
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .stop();
            }
        }
    });
}
