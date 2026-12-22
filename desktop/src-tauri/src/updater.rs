use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine as _;
use ed25519_dalek::{Signature, VerifyingKey};
use reqwest::blocking::Client;
use reqwest::header::{ACCEPT, CACHE_CONTROL, ETAG, IF_NONE_MATCH};
use reqwest::redirect::Policy;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::cmp::Ordering;
use std::fs::{self, File};
use std::io::{BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering as AtomicOrdering};
use std::sync::{Arc, Mutex, OnceLock, TryLockError};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use url::Url;

pub const DEFAULT_AUTO_CHECK_INTERVAL_MS: u64 = 6 * 60 * 60 * 1000;
pub const MAX_MANIFEST_BYTES: usize = 256 * 1024;
pub const MAX_INSTALLER_BYTES: u64 = 512 * 1024 * 1024;
pub const PORTABLE_MARKER_FILENAME: &str = ".flame-portable";

const BACKOFF_STEPS_MS: [u64; 5] = [
    15 * 60 * 1000,
    30 * 60 * 1000,
    60 * 60 * 1000,
    120 * 60 * 1000,
    360 * 60 * 1000,
];

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum DistributionKind {
    Installed,
    Portable,
    Unknown,
}

impl DistributionKind {
    pub fn as_str(&self) -> &'static str {
        match self {
            DistributionKind::Installed => "installed",
            DistributionKind::Portable => "portable",
            DistributionKind::Unknown => "unknown",
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateHistoryItem {
    pub version_name: String,
    pub published_at: Option<String>,
    pub changelog: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopUpdateAssetInfo {
    pub filename: String,
    pub file_size: u64,
    pub sha256: String,
    pub download_url: String,
    pub fallback_url: Option<String>,
    #[serde(default)]
    pub signature: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopUpdateReleaseInfo {
    pub version_name: String,
    pub published_at: Option<String>,
    pub release_page_url: Option<String>,
    pub changelog: String,
    pub recent_releases: Vec<UpdateHistoryItem>,
    pub installer: DesktopUpdateAssetInfo,
    pub portable: DesktopUpdateAssetInfo,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopUpdateState {
    pub current_version: String,
    pub distribution_kind: DistributionKind,
    pub configured: bool,
    pub auto_check_enabled: bool,
    pub ignored_version: Option<String>,
    pub status: String,
    pub last_checked_at: Option<String>,
    pub update_available: bool,
    pub latest_release: Option<DesktopUpdateReleaseInfo>,
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub downloaded_file_path: Option<String>,
    pub downloaded_asset_kind: Option<String>,
    #[serde(default)]
    pub signature_verified: bool,
    #[serde(default)]
    pub can_auto_install: bool,
    #[serde(default)]
    pub post_upgrade_notice_version: Option<String>,
    pub error_message: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DesktopSafeQuitResult {
    pub exiting: bool,
    pub active_tasks_count: u64,
    pub message: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PersistedUpdatePrefs {
    #[serde(default = "default_true")]
    pub auto_check_enabled: bool,
    #[serde(default)]
    pub last_successful_check_at_ms: u64,
    #[serde(default)]
    pub next_retry_after_ms: u64,
    #[serde(default)]
    pub consecutive_failure_count: u32,
    #[serde(default)]
    pub ignored_version: Option<String>,
    #[serde(default)]
    pub last_seen_installed_version: Option<String>,
    #[serde(default)]
    pub pending_upgrade_notice_version: Option<String>,
    #[serde(default)]
    pub etag: Option<String>,
    #[serde(default)]
    pub cached_manifest_json: Option<String>,
}

fn default_true() -> bool {
    true
}

impl Default for PersistedUpdatePrefs {
    fn default() -> Self {
        Self {
            auto_check_enabled: true,
            last_successful_check_at_ms: 0,
            next_retry_after_ms: 0,
            consecutive_failure_count: 0,
            ignored_version: None,
            last_seen_installed_version: None,
            pending_upgrade_notice_version: None,
            etag: None,
            cached_manifest_json: None,
        }
    }
}

impl PersistedUpdatePrefs {
    pub fn should_run_auto_check(&self, now_ms: u64, min_interval_ms: u64) -> bool {
        if !self.auto_check_enabled {
            return false;
        }
        if self.next_retry_after_ms > 0 {
            if now_ms < self.next_retry_after_ms {
                // 时钟回拨保护：若退避时间超前当前时钟超过最大退避间隔 + 1 分钟，放行检查
                if self.next_retry_after_ms.saturating_sub(now_ms)
                    <= DEFAULT_AUTO_CHECK_INTERVAL_MS + 60_000
                {
                    return false;
                }
            }
        }
        if self.last_successful_check_at_ms == 0 {
            return true;
        }
        if now_ms < self.last_successful_check_at_ms {
            return true;
        }
        now_ms.saturating_sub(self.last_successful_check_at_ms) >= min_interval_ms
    }

    pub fn record_success(&mut self, now_ms: u64) {
        self.last_successful_check_at_ms = now_ms;
        self.next_retry_after_ms = 0;
        self.consecutive_failure_count = 0;
    }

    pub fn record_failure(&mut self, now_ms: u64, retryable: bool) {
        if !retryable {
            self.next_retry_after_ms = now_ms.saturating_add(DEFAULT_AUTO_CHECK_INTERVAL_MS);
            return;
        }
        let idx = (self.consecutive_failure_count as usize).min(BACKOFF_STEPS_MS.len() - 1);
        let backoff_ms = BACKOFF_STEPS_MS[idx];
        self.consecutive_failure_count = self.consecutive_failure_count.saturating_add(1);
        self.next_retry_after_ms = now_ms.saturating_add(backoff_ms);
    }
}

pub fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub fn format_epoch_ms_iso(ms: u64) -> Option<String> {
    if ms == 0 {
        return None;
    }
    let secs = (ms / 1000) as i64;
    // 简洁 UTC 格式化（无需额外 chrono 依赖）
    let days = secs.div_euclid(86400);
    let rem = secs.rem_euclid(86400);
    let hour = rem / 3600;
    let minute = (rem % 3600) / 60;
    let second = rem % 60;
    let (year, month, day) = civil_from_days(days);
    Some(format!(
        "{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}Z"
    ))
}

fn civil_from_days(days_since_unix: i64) -> (i64, u32, u32) {
    let z = days_since_unix + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = (z - era * 146097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = y + if m <= 2 { 1 } else { 0 };
    (year, m as u32, d as u32)
}

fn normalize_dir_key(path: &Path) -> String {
    let canonical = fs::canonicalize(path).unwrap_or_else(|_| path.to_path_buf());
    let mut text = canonical.to_string_lossy().to_string();
    if let Some(stripped) = text.strip_prefix(r"\\?\") {
        text = stripped.to_string();
    }
    text = text.replace('/', "\\");
    while text.ends_with('\\') && text.len() > 3 {
        text.pop();
    }
    text.to_ascii_lowercase()
}

/// 纯函数发行身份识别：
/// - EXE 同级存在 `.flame-portable` -> Portable；
/// - 否则若规范化目录匹配任一 NSIS 安装位置 -> Installed（即使同目录存在 data/）；
/// - 其余情况保守归为 Unknown。
pub fn detect_distribution_kind(
    exe_dir: &Path,
    installed_locations: &[PathBuf],
) -> DistributionKind {
    if exe_dir.join(PORTABLE_MARKER_FILENAME).is_file() {
        return DistributionKind::Portable;
    }
    let current_key = normalize_dir_key(exe_dir);
    for loc in installed_locations {
        if normalize_dir_key(loc) == current_key {
            return DistributionKind::Installed;
        }
    }
    DistributionKind::Unknown
}

#[cfg(windows)]
pub fn query_nsis_install_locations() -> Vec<PathBuf> {
    use winreg::enums::HKEY_CURRENT_USER;
    use winreg::RegKey;

    let mut out = Vec::new();
    let hkcu = RegKey::predef(HKEY_CURRENT_USER);
    let Ok(uninstall_root) =
        hkcu.open_subkey(r"Software\Microsoft\Windows\CurrentVersion\Uninstall")
    else {
        return out;
    };

    for key_name in uninstall_root.enum_keys().flatten() {
        let lower_key = key_name.to_ascii_lowercase();
        let Ok(sub) = uninstall_root.open_subkey(&key_name) else {
            continue;
        };
        let display_name: String = sub.get_value("DisplayName").unwrap_or_default();
        let lower_name = display_name.to_ascii_lowercase();
        let matches_app = lower_key.contains("flame contractor")
            || lower_key.contains("flame-contractor")
            || lower_name.contains("flame contractor");
        if !matches_app {
            continue;
        }
        if let Ok(loc) = sub.get_value::<String, _>("InstallLocation") {
            let trimmed = loc.trim().trim_matches('"');
            if !trimmed.is_empty() {
                out.push(PathBuf::from(trimmed));
            }
        }
        if let Ok(uninst) = sub.get_value::<String, _>("UninstallString") {
            let trimmed = uninst.trim().trim_matches('"');
            if let Some(parent) = Path::new(trimmed).parent() {
                if !parent.as_os_str().is_empty() {
                    out.push(parent.to_path_buf());
                }
            }
        }
    }
    out
}

#[cfg(not(windows))]
pub fn query_nsis_install_locations() -> Vec<PathBuf> {
    Vec::new()
}

pub fn detect_runtime_distribution_kind() -> DistributionKind {
    let Ok(exe_path) = std::env::current_exe() else {
        return DistributionKind::Unknown;
    };
    let Some(exe_dir) = exe_path.parent() else {
        return DistributionKind::Unknown;
    };
    let installed_locs = query_nsis_install_locations();
    detect_distribution_kind(exe_dir, &installed_locs)
}

fn matches_prefix_with_boundary(url: &str, prefix: &str) -> bool {
    if !url.starts_with(prefix) {
        return false;
    }
    match url[prefix.len()..].chars().next() {
        None => true,
        Some('/' | '?' | '#') => true,
        _ => false,
    }
}

/// 受控外链白名单：仅允许官方 GitHub 仓库、官方独立官网与官方 R2 Windows 路径。
pub fn is_allowed_project_url(url: &str) -> bool {
    let trimmed = url.trim();
    if trimmed.is_empty()
        || trimmed.contains("..")
        || trimmed.chars().any(|c| {
            c.is_control() || c.is_whitespace() || matches!(c, '"' | '\'' | '`' | '|')
        })
    {
        return false;
    }
    if matches_prefix_with_boundary(trimmed, "https://github.com/oinzc/flame-contractor") {
        return true;
    }
    if matches_prefix_with_boundary(trimmed, "https://flame.20190415.cloud") {
        return true;
    }
    if let Ok(parsed) = Url::parse(trimmed) {
        if parsed.scheme() == "https"
            && parsed.host_str() == Some("dl.20190415.cloud")
            && parsed.path().starts_with("/windows/")
            && parsed.query().is_none()
            && parsed.fragment().is_none()
            && parsed.username().is_empty()
            && parsed.password().is_none()
        {
            return true;
        }
    }
    false
}

pub fn validate_https_url(raw: &str, allow_cleartext: bool) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed
            .chars()
            .any(|c| c.is_control() || c.is_whitespace())
    {
        return None;
    }
    let parsed = Url::parse(trimmed).ok()?;
    let scheme_ok = if allow_cleartext {
        parsed.scheme() == "https" || parsed.scheme() == "http"
    } else {
        parsed.scheme() == "https"
    };
    if !scheme_ok || parsed.host_str().is_none() || !parsed.username().is_empty() || parsed.password().is_some() {
        return None;
    }
    Some(parsed.to_string())
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct ParsedSemver {
    major: u64,
    minor: u64,
    patch: u64,
    pre: Vec<String>,
}

fn parse_semver(raw: &str) -> Option<ParsedSemver> {
    let mut s = raw.trim();
    if let Some(rest) = s.strip_prefix('v').or_else(|| s.strip_prefix('V')) {
        s = rest;
    }
    if let Some((before_plus, _)) = s.split_once('+') {
        s = before_plus;
    }
    let (core, pre_opt) = match s.split_once('-') {
        Some((c, p)) if !p.is_empty() => (c, Some(p)),
        Some(_) => return None,
        None => (s, None),
    };
    let parts: Vec<&str> = core.split('.').collect();
    if parts.len() != 3 {
        return None;
    }
    let major = parts[0].parse::<u64>().ok()?;
    let minor = parts[1].parse::<u64>().ok()?;
    let patch = parts[2].parse::<u64>().ok()?;
    let pre = match pre_opt {
        Some(p) => {
            let items: Vec<String> = p.split('.').map(|x| x.to_string()).collect();
            if items.iter().any(|x| x.is_empty()) {
                return None;
            }
            items
        }
        None => Vec::new(),
    };
    Some(ParsedSemver {
        major,
        minor,
        patch,
        pre,
    })
}

pub fn compare_semver(left: &str, right: &str) -> Option<Ordering> {
    let l = parse_semver(left)?;
    let r = parse_semver(right)?;
    match l
        .major
        .cmp(&r.major)
        .then(l.minor.cmp(&r.minor))
        .then(l.patch.cmp(&r.patch))
    {
        Ordering::Equal => {}
        ord => return Some(ord),
    }
    match (l.pre.is_empty(), r.pre.is_empty()) {
        (true, true) => Some(Ordering::Equal),
        (true, false) => Some(Ordering::Greater),
        (false, true) => Some(Ordering::Less),
        (false, false) => {
            for (a, b) in l.pre.iter().zip(r.pre.iter()) {
                if a == b {
                    continue;
                }
                let a_num = a.chars().all(|c| c.is_ascii_digit());
                let b_num = b.chars().all(|c| c.is_ascii_digit());
                let ord = match (a_num, b_num) {
                    (true, true) => a
                        .parse::<u64>()
                        .unwrap_or(0)
                        .cmp(&b.parse::<u64>().unwrap_or(0)),
                    (true, false) => Ordering::Less,
                    (false, true) => Ordering::Greater,
                    (false, false) => a.cmp(b),
                };
                if ord != Ordering::Equal {
                    return Some(ord);
                }
            }
            Some(l.pre.len().cmp(&r.pre.len()))
        }
    }
}

fn is_valid_sha256_hex(raw: &str) -> bool {
    raw.len() == 64 && raw.chars().all(|c| c.is_ascii_hexdigit())
}

fn sanitize_filename(raw: &str, fallback: &str) -> String {
    let cleaned: String = raw
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
        .take(120)
        .collect();
    if cleaned.is_empty() || cleaned.contains("..") {
        fallback.to_string()
    } else {
        cleaned
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawWindowsAsset {
    filename: Option<String>,
    file_size: Option<u64>,
    sha256: Option<String>,
    download_url: Option<String>,
    fallback_url: Option<String>,
    signature: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawWindowsAssets {
    installer: Option<RawWindowsAsset>,
    portable: Option<RawWindowsAsset>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawHistoryEntry {
    version_name: Option<String>,
    published_at: Option<String>,
    changelog: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawWindowsManifest {
    schema_version: Option<i64>,
    platform: Option<String>,
    version_name: Option<String>,
    published_at: Option<String>,
    release_page_url: Option<String>,
    changelog: Option<String>,
    recent_releases: Option<Vec<RawHistoryEntry>>,
    assets: Option<RawWindowsAssets>,
}

fn parse_asset(
    raw: Option<RawWindowsAsset>,
    kind_label: &str,
    default_name: &str,
    allow_cleartext: bool,
) -> Result<DesktopUpdateAssetInfo, String> {
    let asset = raw.ok_or_else(|| format!("更新清单缺少 {kind_label} 资产信息"))?;
    let filename = sanitize_filename(asset.filename.as_deref().unwrap_or(""), default_name);
    let file_size = asset.file_size.unwrap_or(0);
    if file_size == 0 || file_size > MAX_INSTALLER_BYTES {
        return Err(format!("{kind_label} 文件体积异常（超过 512 MB 上限或为 0）"));
    }
    let sha = asset.sha256.unwrap_or_default().trim().to_ascii_lowercase();
    if !is_valid_sha256_hex(&sha) {
        return Err(format!("{kind_label} 缺少有效的 SHA-256 摘要"));
    }
    let download_url = validate_https_url(
        asset.download_url.as_deref().unwrap_or(""),
        allow_cleartext,
    )
    .ok_or_else(|| format!("{kind_label} 下载地址不安全（仅支持 HTTPS）"))?;
    let fallback_url = asset
        .fallback_url
        .as_deref()
        .and_then(|u| validate_https_url(u, allow_cleartext));
    let signature = asset
        .signature
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    Ok(DesktopUpdateAssetInfo {
        filename,
        file_size,
        sha256: sha,
        download_url,
        fallback_url,
        signature,
    })
}

pub fn canonical_windows_installer_signing_message(
    version_name: &str,
    filename: &str,
    file_size: u64,
    sha256_hex: &str,
) -> Vec<u8> {
    let clean_ver = version_name.trim().trim_start_matches(['v', 'V']);
    let clean_sha = sha256_hex.trim().to_ascii_lowercase();
    format!("flame-windows-installer-v1\n{clean_ver}\n{filename}\n{file_size}\n{clean_sha}\n")
        .into_bytes()
}

pub fn verify_windows_installer_signature(
    public_key_b64: &str,
    version_name: &str,
    filename: &str,
    file_size: u64,
    sha256_hex: &str,
    signature_b64: &str,
) -> Result<(), String> {
    let pub_raw = BASE64_STANDARD
        .decode(public_key_b64.trim())
        .map_err(|_| "内置公钥 Base64 编码无效".to_string())?;
    let pub_arr: [u8; 32] = pub_raw
        .try_into()
        .map_err(|_| "内置 Ed25519 公钥长度必须为 32 字节".to_string())?;
    let verifying_key = VerifyingKey::from_bytes(&pub_arr)
        .map_err(|_| "内置 Ed25519 公钥格式无效".to_string())?;

    let sig_raw = BASE64_STANDARD
        .decode(signature_b64.trim())
        .map_err(|_| "安装包签名 Base64 编码无效".to_string())?;
    let sig_arr: [u8; 64] = sig_raw
        .try_into()
        .map_err(|_| "Ed25519 签名长度必须为 64 字节".to_string())?;
    let signature = Signature::from_bytes(&sig_arr);

    let msg = canonical_windows_installer_signing_message(
        version_name,
        filename,
        file_size,
        sha256_hex,
    );
    verifying_key
        .verify_strict(&msg, &signature)
        .map_err(|_| "Ed25519 数字签名与安装包摘要不匹配".to_string())
}

#[cfg(windows)]
fn open_read_locked_file(path: &Path) -> Result<File, String> {
    use std::os::windows::fs::OpenOptionsExt;
    // 仅允许 FILE_SHARE_READ：Windows 内核禁止任何进程在校验与 CreateProcess 之间写入、截断、重命名或删除该安装包。
    const FILE_SHARE_READ: u32 = 0x0000_0001;
    fs::OpenOptions::new()
        .read(true)
        .share_mode(FILE_SHARE_READ)
        .open(path)
        .map_err(|e| format!("无法以只读共享锁打开安装包文件：{e}"))
}

#[cfg(not(windows))]
fn open_read_locked_file(path: &Path) -> Result<File, String> {
    File::open(path).map_err(|e| format!("无法读取安装包文件：{e}"))
}

fn sha256_and_size_of_reader<R: Read>(reader: &mut R) -> Result<(String, u64), String> {
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    let mut total: u64 = 0;
    loop {
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("读取安装包文件失败：{e}"))?;
        if n == 0 {
            break;
        }
        total = total.saturating_add(n as u64);
        hasher.update(&buf[..n]);
    }
    Ok((hex::encode(hasher.finalize()), total))
}

/// 持有已通过 SHA-256 + Ed25519 校验的安装包规范路径与只读共享文件锁，直到 `Command::spawn()` 完成。
pub struct VerifiedInstallerLock {
    pub path: PathBuf,
    _guard_file: File,
}

pub fn parse_windows_manifest(
    raw_json: &str,
    allow_cleartext: bool,
) -> Result<DesktopUpdateReleaseInfo, String> {
    if raw_json.len() > MAX_MANIFEST_BYTES {
        return Err("更新清单体积超过 256 KB 上限".to_string());
    }
    let parsed: RawWindowsManifest =
        serde_json::from_str(raw_json).map_err(|_| "更新清单 JSON 格式无效".to_string())?;
    if parsed.schema_version != Some(1) {
        return Err("暂不支持该更新清单协议版本".to_string());
    }
    if parsed.platform.as_deref().map(|s| s.trim().to_ascii_lowercase()).as_deref() != Some("windows") {
        return Err("更新清单平台标识不匹配".to_string());
    }
    let version_name = parsed
        .version_name
        .unwrap_or_default()
        .trim()
        .trim_start_matches(['v', 'V'])
        .to_string();
    if parse_semver(&version_name).is_none() {
        return Err("更新清单版本号格式无效".to_string());
    }
    let assets = parsed.assets.ok_or_else(|| "更新清单缺少 assets 字段".to_string())?;
    let installer = parse_asset(
        assets.installer,
        "installer",
        &format!("Flame.Contractor_{version_name}_x64-setup.exe"),
        allow_cleartext,
    )?;
    let portable = parse_asset(
        assets.portable,
        "portable",
        &format!("FlameContractor-{version_name}-windows-x64-portable.zip"),
        allow_cleartext,
    )?;
    let release_page_url = parsed
        .release_page_url
        .as_deref()
        .and_then(|u| validate_https_url(u, allow_cleartext));
    let published_at = parsed
        .published_at
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    let changelog = parsed
        .changelog
        .unwrap_or_default()
        .trim()
        .chars()
        .take(16_000)
        .collect();

    let mut recent_releases = Vec::new();
    if let Some(entries) = parsed.recent_releases {
        for item in entries {
            let ver = item
                .version_name
                .unwrap_or_default()
                .trim()
                .trim_start_matches(['v', 'V'])
                .to_string();
            if parse_semver(&ver).is_none() {
                continue;
            }
            let body: String = item
                .changelog
                .unwrap_or_default()
                .trim()
                .chars()
                .take(4000)
                .collect();
            if body.is_empty() {
                continue;
            }
            if recent_releases.iter().any(|x: &UpdateHistoryItem| x.version_name == ver) {
                continue;
            }
            recent_releases.push(UpdateHistoryItem {
                version_name: ver,
                published_at: item
                    .published_at
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty()),
                changelog: body,
            });
            if recent_releases.len() >= 12 {
                break;
            }
        }
    }

    Ok(DesktopUpdateReleaseInfo {
        version_name,
        published_at,
        release_page_url,
        changelog,
        recent_releases,
        installer,
        portable,
    })
}

/// 纯函数流式写入到指定临时文件并计算 SHA-256；通过校验且 `can_commit()` 为真时原子落盘并删临时文件，
/// 否则仅清理自身临时文件，绝不干扰并发新下载的临时文件或目标文件。
#[allow(clippy::too_many_arguments)]
pub fn stream_reader_to_verified_file_with_part<R: Read, C: Fn() -> bool, F: FnMut(u64, u64)>(
    mut reader: R,
    target_path: &Path,
    part_path: &Path,
    expected_sha256: &str,
    expected_total_bytes: u64,
    max_bytes: u64,
    cancel_flag: &AtomicBool,
    can_commit: C,
    mut on_progress: F,
) -> Result<u64, String> {
    if let Some(parent) = target_path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建下载目录：{e}"))?;
    }
    if let Some(parent) = part_path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建临时目录：{e}"))?;
    }
    let _ = fs::remove_file(part_path);

    let file = File::create(part_path).map_err(|e| format!("无法创建临时文件：{e}"))?;
    let mut file = BufWriter::with_capacity(256 * 1024, file);
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 32 * 1024];
    let mut written: u64 = 0;
    let mut last_emit = Instant::now();

    let result: Result<u64, String> = (|| {
        loop {
            if cancel_flag.load(AtomicOrdering::SeqCst) || !can_commit() {
                return Err("下载已取消".to_string());
            }
            let n = reader
                .read(&mut buf)
                .map_err(|e| format!("读取下载流失败：{e}"))?;
            if n == 0 {
                break;
            }
            written = written.saturating_add(n as u64);
            if written > max_bytes {
                return Err("安装包体积超过 512 MB 安全上限，已拦截".to_string());
            }
            file.write_all(&buf[..n])
                .map_err(|e| format!("写入临时文件失败：{e}"))?;
            hasher.update(&buf[..n]);
            if last_emit.elapsed() >= Duration::from_millis(120) {
                last_emit = Instant::now();
                on_progress(written, expected_total_bytes.max(written));
            }
        }
        file.flush().map_err(|e| format!("落盘失败：{e}"))?;
        drop(file);

        if written == 0 {
            return Err("下载的文件为空".to_string());
        }
        let actual_hex = hex::encode(hasher.finalize());
        if !actual_hex.eq_ignore_ascii_case(expected_sha256.trim()) {
            return Err("安装包 SHA-256 校验失败，已删除损坏文件，请重试".to_string());
        }
        if cancel_flag.load(AtomicOrdering::SeqCst) || !can_commit() {
            return Err("下载已取消".to_string());
        }
        if target_path.exists() {
            let _ = fs::remove_file(target_path);
        }
        fs::rename(part_path, target_path).map_err(|e| format!("保存安装包失败：{e}"))?;
        on_progress(written, expected_total_bytes.max(written));
        Ok(written)
    })();

    if result.is_err() {
        let _ = fs::remove_file(part_path);
    }
    result
}

/// 纯函数流式写入并计算 SHA-256，校验通过原子落盘并删 `.part`，失败或取消立刻删 `.part`。
#[cfg(test)]
pub fn stream_reader_to_verified_file<R: Read, F: FnMut(u64, u64)>(
    reader: R,
    target_path: &Path,
    expected_sha256: &str,
    expected_total_bytes: u64,
    max_bytes: u64,
    cancel_flag: &AtomicBool,
    on_progress: F,
) -> Result<u64, String> {
    let part_path = PathBuf::from(format!("{}.part", target_path.to_string_lossy()));
    stream_reader_to_verified_file_with_part(
        reader,
        target_path,
        &part_path,
        expected_sha256,
        expected_total_bytes,
        max_bytes,
        cancel_flag,
        || true,
        on_progress,
    )
}

#[derive(Default)]
struct DownloadControl {
    next_run_id: u64,
    active_run_id: u64,
    cancel_flag: Option<Arc<AtomicBool>>,
}

#[derive(Clone, Debug)]
struct ReadyAssetRecord {
    version_name: String,
    asset_kind: String,
    filename: String,
    sha256: String,
    signature: Option<String>,
    path: PathBuf,
}

fn try_download_sources<T>(
    primary: &str,
    fallback: Option<&str>,
    is_active: impl Fn() -> bool,
    mut download: impl FnMut(&str) -> Result<T, String>,
) -> Result<T, String> {
    if !is_active() {
        return Err("下载已取消".to_string());
    }
    match download(primary) {
        Ok(result) => Ok(result),
        Err(primary_error) => {
            let Some(fallback) = fallback.filter(|url| *url != primary && is_active()) else {
                return Err(primary_error);
            };
            download(fallback).map_err(|error| format!("主下载通道：{primary_error}；备用下载通道：{error}"))
        }
    }
}

fn cleanup_old_update_packages(data_dir: &Path, current_version: &str) {
    let Ok(data_dir) = fs::canonicalize(data_dir) else { return };
    let updates = data_dir.join("updates");
    if fs::canonicalize(&updates).ok().as_ref() != Some(&updates) {
        return;
    }
    let Ok(entries) = fs::read_dir(updates) else { return };
    for entry in entries.flatten() {
        let filename = entry.file_name();
        let Some(filename) = filename.to_str() else { continue };
        let old_version = filename
            .strip_prefix("Flame.Contractor_")
            .and_then(|name| name.strip_suffix("_x64-setup.exe"))
            .or_else(|| filename.strip_prefix("FlameContractor-")
                .and_then(|name| name.strip_suffix("-windows-x64-portable.zip")));
        if old_version.and_then(|version| compare_semver(version, current_version)) == Some(Ordering::Less)
            && entry.file_type().is_ok_and(|kind| kind.is_file())
        {
            let _ = fs::remove_file(entry.path());
        }
    }
}

pub struct DesktopUpdateCoordinator {
    manifest_url: Option<String>,
    public_key_b64: Option<String>,
    current_version: String,
    distribution_kind: DistributionKind,
    data_dir: PathBuf,
    prefs_path: PathBuf,
    state: Mutex<DesktopUpdateState>,
    ready_asset: Mutex<Option<ReadyAssetRecord>>,
    prefs: Mutex<PersistedUpdatePrefs>,
    check_lock: Mutex<()>,
    download_control: Mutex<DownloadControl>,
}

impl DesktopUpdateCoordinator {
    pub fn new(
        manifest_url_raw: Option<String>,
        public_key_b64_raw: Option<String>,
        current_version: String,
        distribution_kind: DistributionKind,
        data_dir: PathBuf,
    ) -> Self {
        let manifest_url = manifest_url_raw
            .as_deref()
            .and_then(|raw| validate_https_url(raw, false));
        let public_key_b64 = public_key_b64_raw
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty());
        let prefs_path = data_dir.join("desktop_update_state.json");
        let mut prefs = Self::load_prefs(&prefs_path);
        if prefs.last_seen_installed_version.as_deref() != Some(current_version.as_str()) {
            if prefs.last_seen_installed_version.as_deref()
                .and_then(|prev| compare_semver(&current_version, prev)) == Some(Ordering::Greater)
            {
                prefs.pending_upgrade_notice_version = Some(current_version.clone());
            }
            prefs.last_seen_installed_version = Some(current_version.clone());
            Self::save_prefs(&prefs_path, &prefs);
        }

        let initial_release = prefs
            .cached_manifest_json
            .as_deref()
            .and_then(|j| parse_windows_manifest(j, false).ok());
        let update_available = initial_release
            .as_ref()
            .and_then(|r| compare_semver(&r.version_name, &current_version))
            .map(|ord| ord == Ordering::Greater)
            .unwrap_or(false);

        let initial_status = if initial_release.is_some() {
            if update_available {
                "update_available"
            } else {
                "up_to_date"
            }
        } else {
            "idle"
        };

        let state = DesktopUpdateState {
            current_version: current_version.clone(),
            distribution_kind,
            configured: manifest_url.is_some(),
            auto_check_enabled: prefs.auto_check_enabled,
            ignored_version: prefs.ignored_version.clone(),
            status: initial_status.to_string(),
            last_checked_at: format_epoch_ms_iso(prefs.last_successful_check_at_ms),
            update_available,
            latest_release: initial_release,
            downloaded_bytes: 0,
            total_bytes: 0,
            downloaded_file_path: None,
            downloaded_asset_kind: None,
            signature_verified: false,
            can_auto_install: false,
            post_upgrade_notice_version: None,
            error_message: None,
        };

        Self {
            manifest_url,
            public_key_b64,
            current_version,
            distribution_kind,
            data_dir,
            prefs_path,
            state: Mutex::new(state),
            ready_asset: Mutex::new(None),
            prefs: Mutex::new(prefs),
            check_lock: Mutex::new(()),
            download_control: Mutex::new(DownloadControl::default()),
        }
    }

    fn apply_discovered_release(&self, release: DesktopUpdateReleaseInfo, checked_iso: Option<String>) -> DesktopUpdateState {
        let available = compare_semver(&release.version_name, &self.current_version)
            .map(|ord| ord == Ordering::Greater)
            .unwrap_or(false);

        let mut ready_guard = self.ready_asset.lock().unwrap_or_else(|e| e.into_inner());
        let ready_still_matches = ready_guard.as_ref().map(|rec| {
            if !available {
                return false;
            }
            let new_asset = if rec.asset_kind == "installer" {
                &release.installer
            } else {
                &release.portable
            };
            rec.version_name == release.version_name
                && rec.filename == new_asset.filename
                && rec.sha256.eq_ignore_ascii_case(&new_asset.sha256)
                && rec.signature == new_asset.signature
        });
        if ready_still_matches == Some(false) {
            *ready_guard = None;
        }
        let keep_ready = ready_still_matches == Some(true);

        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if checked_iso.is_some() {
            st.last_checked_at = checked_iso;
        }
        st.update_available = available;
        st.latest_release = Some(release);
        st.error_message = None;
        if st.status == "ready" && !keep_ready {
            st.downloaded_bytes = 0;
            st.total_bytes = 0;
            st.downloaded_file_path = None;
            st.downloaded_asset_kind = None;
            st.signature_verified = false;
            st.can_auto_install = false;
            st.status = if available {
                "update_available".to_string()
            } else {
                "up_to_date".to_string()
            };
        } else if st.status != "ready" {
            st.status = if available {
                "update_available".to_string()
            } else {
                "up_to_date".to_string()
            };
        }
        st.clone()
    }

    pub fn invalidate_ready_state(&self) -> DesktopUpdateState {
        *self.ready_asset.lock().unwrap_or_else(|e| e.into_inner()) = None;
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.downloaded_bytes = 0;
        st.total_bytes = 0;
        st.downloaded_file_path = None;
        st.downloaded_asset_kind = None;
        st.signature_verified = false;
        st.can_auto_install = false;
        if st.status == "ready" {
            st.status = if st.update_available {
                "update_available".to_string()
            } else {
                "up_to_date".to_string()
            };
        }
        st.clone()
    }

    /// 重启验活：当内置后端 `/health` 返回的版本与外壳版本一致且存在待展示升级提示时，点亮一次性升级成功提示。
    pub fn confirm_backend_health_version(&self, backend_version: &str) -> Option<DesktopUpdateState> {
        let clean_backend = backend_version.trim().trim_start_matches(['v', 'V']);
        let clean_shell = self.current_version.trim().trim_start_matches(['v', 'V']);
        if clean_backend != clean_shell {
            return None;
        }
        let pending = {
            let prefs = self.prefs.lock().unwrap_or_else(|e| e.into_inner());
            prefs.pending_upgrade_notice_version.clone()
        };
        let target = pending?;
        if target.trim().trim_start_matches(['v', 'V']) != clean_shell {
            return None;
        }
        cleanup_old_update_packages(&self.data_dir, &self.current_version);
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.post_upgrade_notice_version = Some(target);
        Some(st.clone())
    }

    pub fn dismiss_post_upgrade_notice(&self) -> DesktopUpdateState {
        {
            let mut prefs = self.prefs.lock().unwrap_or_else(|e| e.into_inner());
            prefs.pending_upgrade_notice_version = None;
            Self::save_prefs(&self.prefs_path, &prefs);
        }
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.post_upgrade_notice_version = None;
        st.clone()
    }

    pub fn is_configured(&self) -> bool {
        self.manifest_url.is_some()
    }

    pub fn snapshot(&self) -> DesktopUpdateState {
        self.state.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn set_settings(
        &self,
        auto_check: Option<bool>,
        ignored_version: Option<String>,
        clear_ignored_version: bool,
    ) -> DesktopUpdateState {
        let mut prefs = self.prefs.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(enabled) = auto_check {
            prefs.auto_check_enabled = enabled;
        }
        if clear_ignored_version {
            prefs.ignored_version = None;
        } else if let Some(ver) = ignored_version {
            let cleaned = ver.trim().trim_start_matches(['v', 'V']).to_string();
            prefs.ignored_version = if cleaned.is_empty() { None } else { Some(cleaned) };
        }
        Self::save_prefs(&self.prefs_path, &prefs);
        let auto_enabled = prefs.auto_check_enabled;
        let ignored = prefs.ignored_version.clone();
        drop(prefs);

        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.auto_check_enabled = auto_enabled;
        st.ignored_version = ignored;
        st.clone()
    }

    pub fn check_for_updates(&self, manual: bool) -> DesktopUpdateState {
        self.run_update_check(manual).unwrap_or_else(|| self.snapshot())
    }

    pub fn check_for_updates_automatically(&self) -> Option<DesktopUpdateState> {
        self.run_update_check(false)
    }

    fn run_update_check(&self, manual: bool) -> Option<DesktopUpdateState> {
        let manifest_url = self.manifest_url.as_deref()?;
        let _guard = match self.check_lock.try_lock() {
            Ok(guard) => guard,
            Err(TryLockError::Poisoned(err)) => err.into_inner(),
            Err(TryLockError::WouldBlock) => return None,
        };

        let now_ms = now_epoch_ms();
        {
            let prefs = self.prefs.lock().unwrap_or_else(|e| e.into_inner());
            if !manual && !prefs.should_run_auto_check(now_ms, DEFAULT_AUTO_CHECK_INTERVAL_MS) {
                return None;
            }
        }

        let prev_status = {
            let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if st.status == "downloading" || st.status == "verifying" {
                return None;
            }
            let prev = st.status.clone();
            if manual {
                st.status = "checking".to_string();
                st.error_message = None;
            }
            prev
        };

        let etag = self.prefs.lock().unwrap_or_else(|e| e.into_inner()).etag.clone();
        let cached_json = self.prefs.lock().unwrap_or_else(|e| e.into_inner()).cached_manifest_json.clone();

        let fetch_outcome = self.fetch_manifest_http(manifest_url, etag.as_deref(), cached_json.as_deref());
        Some(match fetch_outcome {
            Ok((release, new_etag, raw_json)) => {
                let mut prefs = self.prefs.lock().unwrap_or_else(|e| e.into_inner());
                prefs.record_success(now_epoch_ms());
                if let Some(et) = new_etag {
                    prefs.etag = Some(et);
                }
                if let Some(raw) = raw_json {
                    prefs.cached_manifest_json = Some(raw);
                }
                Self::save_prefs(&self.prefs_path, &prefs);
                let checked_iso = format_epoch_ms_iso(prefs.last_successful_check_at_ms);
                drop(prefs);

                self.apply_discovered_release(release, checked_iso)
            }
            Err((msg, retryable)) => {
                let mut prefs = self.prefs.lock().unwrap_or_else(|e| e.into_inner());
                prefs.record_failure(now_epoch_ms(), retryable);
                Self::save_prefs(&self.prefs_path, &prefs);
                drop(prefs);

                let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                if manual {
                    st.status = "error".to_string();
                    st.error_message = Some(msg);
                } else {
                    st.status = if prev_status == "checking" {
                        "idle".to_string()
                    } else {
                        prev_status
                    };
                }
                st.clone()
            }
        })
    }

    pub fn start_download<F: Fn(DesktopUpdateState) + Send + 'static>(
        self: &Arc<Self>,
        requested_kind: Option<String>,
        on_emit: F,
    ) -> DesktopUpdateState {
        let (release, asset_kind, asset) = {
            let st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if st.status == "downloading" || st.status == "verifying" {
                return st.clone();
            }
            let Some(rel) = st.latest_release.clone() else {
                return st.clone();
            };
            let kind = match requested_kind.as_deref() {
                Some("installer") => "installer".to_string(),
                Some("portable") => "portable".to_string(),
                _ => {
                    if self.distribution_kind == DistributionKind::Installed {
                        "installer".to_string()
                    } else {
                        "portable".to_string()
                    }
                }
            };
            let target_asset = if kind == "installer" {
                rel.installer.clone()
            } else {
                rel.portable.clone()
            };
            (rel, kind, target_asset)
        };

        let cancel_flag = Arc::new(AtomicBool::new(false));
        let (run_id, initial_state) = {
            let mut ctrl = self.download_control.lock().unwrap_or_else(|e| e.into_inner());
            ctrl.next_run_id = ctrl.next_run_id.saturating_add(1).max(1);
            let run_id = ctrl.next_run_id;
            ctrl.active_run_id = run_id;
            if let Some(old) = ctrl.cancel_flag.replace(cancel_flag.clone()) {
                old.store(true, AtomicOrdering::SeqCst);
            }

            let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            st.status = "downloading".to_string();
            st.downloaded_bytes = 0;
            st.total_bytes = asset.file_size;
            st.downloaded_file_path = None;
            st.downloaded_asset_kind = Some(asset_kind.clone());
            st.signature_verified = false;
            st.can_auto_install = false;
            st.error_message = None;
            (run_id, st.clone())
        };
        on_emit(initial_state.clone());

        let this = Arc::clone(self);
        std::thread::spawn(move || {
            let updates_dir = this.data_dir.join("updates");
            let target_path = updates_dir.join(&asset.filename);
            let part_path = updates_dir.join(format!("{}.{}.part", asset.filename, run_id));
            let client = match Self::https_client() {
                Ok(c) => c,
                Err(e) => {
                    if let Some(next) = this.finish_download_error_for_run(run_id, format!("初始化下载客户端失败：{e}")) {
                        on_emit(next);
                    }
                    return;
                }
            };

            let is_active = || {
                !cancel_flag.load(AtomicOrdering::SeqCst) && this.is_active_download_run(run_id)
            };
            let report_progress = |done, expected_total| {
                    let snap = {
                        let ctrl = this.download_control.lock().unwrap_or_else(|e| e.into_inner());
                        if ctrl.active_run_id != run_id {
                            return;
                        }
                        let mut st = this.state.lock().unwrap_or_else(|e| e.into_inner());
                        st.status = if done >= expected_total && expected_total > 0 {
                            "verifying".to_string()
                        } else {
                            "downloading".to_string()
                        };
                        st.downloaded_bytes = done;
                        st.total_bytes = expected_total;
                        st.clone()
                    };
                    on_emit(snap);
            };
            let res = try_download_sources(
                &asset.download_url,
                asset.fallback_url.as_deref(),
                is_active,
                |url| {
                    let resp = client.get(url).send()
                        .map_err(|e| format!("连接下载通道失败：{e}"))?;
                    if !is_active() {
                        return Err("下载已取消".to_string());
                    }
                    if resp.url().scheme() != "https" {
                        return Err("安装包下载被重定向到非 HTTPS 地址，已拦截".to_string());
                    }
                    if !resp.status().is_success() {
                        return Err(format!("安装包下载失败（HTTP {}）", resp.status().as_u16()));
                    }
                    let total = resp.content_length().unwrap_or(asset.file_size);
                    if total > MAX_INSTALLER_BYTES {
                        return Err("安装包体积超过 512 MB 安全上限，已拦截".to_string());
                    }
                    report_progress(0, total);
                    stream_reader_to_verified_file_with_part(
                        resp, &target_path, &part_path, &asset.sha256, total,
                        MAX_INSTALLER_BYTES, &cancel_flag, is_active, report_progress,
                    )
                },
            );

            let maybe_final_snap = match res {
                Ok(written) => {
                    let sig_check: Result<bool, String> = if asset_kind == "installer" {
                        match (this.public_key_b64.as_deref(), asset.signature.as_deref()) {
                            (Some(pk), Some(sig)) => verify_windows_installer_signature(
                                pk,
                                &release.version_name,
                                &asset.filename,
                                written,
                                &asset.sha256,
                                sig,
                            )
                            .map(|()| true),
                            _ => Ok(false),
                        }
                    } else {
                        Ok(false)
                    };

                    match sig_check {
                        Err(sig_err) => {
                            let _ = fs::remove_file(&target_path);
                            this.finish_download_error_for_run(
                                run_id,
                                format!("安装包数字签名校验失败，已删除可疑文件：{sig_err}"),
                            )
                        }
                        Ok(sig_verified) => {
                            let mut ctrl = this.download_control.lock().unwrap_or_else(|e| e.into_inner());
                            if ctrl.active_run_id != run_id {
                                None
                            } else {
                                ctrl.active_run_id = 0;
                                ctrl.cancel_flag = None;
                                *this.ready_asset.lock().unwrap_or_else(|e| e.into_inner()) = Some(ReadyAssetRecord {
                                    version_name: release.version_name.clone(),
                                    asset_kind: asset_kind.clone(),
                                    filename: asset.filename.clone(),
                                    sha256: asset.sha256.clone(),
                                    signature: asset.signature.clone(),
                                    path: target_path.clone(),
                                });
                                let mut st = this.state.lock().unwrap_or_else(|e| e.into_inner());
                                st.status = "ready".to_string();
                                st.downloaded_bytes = written;
                                st.total_bytes = written;
                                st.downloaded_file_path =
                                    Some(target_path.to_string_lossy().to_string());
                                st.downloaded_asset_kind = Some(asset_kind.clone());
                                st.signature_verified = sig_verified;
                                st.can_auto_install = this.distribution_kind
                                    == DistributionKind::Installed
                                    && asset_kind == "installer"
                                    && sig_verified;
                                st.error_message = None;
                                st.latest_release = Some(release);
                                Some(st.clone())
                            }
                        }
                    }
                }
                Err(err_msg) => {
                    if cancel_flag.load(AtomicOrdering::SeqCst) {
                        let mut ctrl = this.download_control.lock().unwrap_or_else(|e| e.into_inner());
                        if ctrl.active_run_id != run_id {
                            None
                        } else {
                            ctrl.active_run_id = 0;
                            ctrl.cancel_flag = None;
                            let mut st = this.state.lock().unwrap_or_else(|e| e.into_inner());
                            st.status = if st.update_available {
                                "update_available".to_string()
                            } else {
                                "idle".to_string()
                            };
                            st.downloaded_bytes = 0;
                            st.total_bytes = 0;
                            st.downloaded_file_path = None;
                            st.error_message = None;
                            Some(st.clone())
                        }
                    } else {
                        this.finish_download_error_for_run(run_id, err_msg)
                    }
                }
            };
            if let Some(final_snap) = maybe_final_snap {
                on_emit(final_snap);
            }
        });

        initial_state
    }

    pub fn cancel_download(&self) -> DesktopUpdateState {
        let mut ctrl = self.download_control.lock().unwrap_or_else(|e| e.into_inner());
        ctrl.active_run_id = 0;
        if let Some(flag) = ctrl.cancel_flag.take() {
            flag.store(true, AtomicOrdering::SeqCst);
        }
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if st.status == "downloading" || st.status == "verifying" {
            st.status = if st.update_available {
                "update_available".to_string()
            } else {
                "idle".to_string()
            };
            st.downloaded_bytes = 0;
            st.total_bytes = 0;
            st.error_message = None;
        }
        st.clone()
    }

    pub fn downloaded_file_path(&self) -> Option<PathBuf> {
        self.state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .downloaded_file_path
            .as_deref()
            .map(PathBuf::from)
    }

    /// 原地静默安装前严格验签并锁定文件身份（防 TOCTOU）：
    /// - 必须为标准安装版、存在绑定的 `ReadyAssetRecord` 且已通过 Ed25519 签名；
    /// - 路径规范化校验失败立即中止（fail-closed）；
    /// - 以只读共享锁（`FILE_SHARE_READ`）打开规范路径并直接从该锁定句柄重算 SHA-256 与 Ed25519 签名，
    ///   调用方保持返回的 `VerifiedInstallerLock` 直到 `Command::spawn()` 完成，彻底封堵排空期间的文件替换窗口。
    pub fn acquire_verified_installer_lock(&self) -> Result<VerifiedInstallerLock, String> {
        if self.distribution_kind != DistributionKind::Installed {
            return Err("当前非 Windows 标准安装版，不支持原地静默覆写，请使用手动解压升级".to_string());
        }
        let pk = self
            .public_key_b64
            .as_deref()
            .ok_or_else(|| "当前构建未内置更新验签公钥，请通过文件夹手动运行安装程序".to_string())?;
        let record = {
            let ready_guard = self.ready_asset.lock().unwrap_or_else(|e| e.into_inner());
            let st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if st.status != "ready"
                || !st.can_auto_install
                || !st.signature_verified
                || st.downloaded_asset_kind.as_deref() != Some("installer")
            {
                return Err("尚未找到通过签名校验的就绪安装包".to_string());
            }
            ready_guard
                .clone()
                .ok_or_else(|| "安装包验签元数据已失效，请重新下载".to_string())?
        };
        if record.asset_kind != "installer" {
            self.invalidate_ready_state();
            return Err("已下载文件不是标准安装程序，已拦截原地安装".to_string());
        }
        let expected_dir = self.data_dir.join("updates");
        let canon_dir = fs::canonicalize(&expected_dir).map_err(|e| {
            self.invalidate_ready_state();
            format!("受控更新目录校验失败，已拦截安装：{e}")
        })?;
        let canon_file = fs::canonicalize(&record.path).map_err(|_| {
            self.invalidate_ready_state();
            "缓存的安装包已不存在，请重新下载".to_string()
        })?;
        if !canon_file.starts_with(&canon_dir) || !canon_file.is_file() {
            self.invalidate_ready_state();
            return Err("安装包路径越出受控目录，已拦截".to_string());
        }
        let sig = match record.signature.as_deref() {
            Some(s) if !s.trim().is_empty() => s,
            _ => {
                self.invalidate_ready_state();
                return Err("安装包缺少数字签名元数据，请重新下载".to_string());
            }
        };

        let mut locked_file = open_read_locked_file(&canon_file).map_err(|e| {
            self.invalidate_ready_state();
            e
        })?;
        let (actual_sha, actual_size) = sha256_and_size_of_reader(&mut locked_file).map_err(|e| {
            self.invalidate_ready_state();
            e
        })?;
        if !actual_sha.eq_ignore_ascii_case(&record.sha256) {
            drop(locked_file);
            let _ = fs::remove_file(&canon_file);
            self.invalidate_ready_state();
            return Err("安装前二次校验发现文件 SHA-256 异常，已删除损坏文件，请重新下载".to_string());
        }
        if let Err(err) = verify_windows_installer_signature(
            pk,
            &record.version_name,
            &record.filename,
            actual_size,
            &actual_sha,
            sig,
        ) {
            drop(locked_file);
            self.invalidate_ready_state();
            return Err(err);
        }
        Ok(VerifiedInstallerLock {
            path: canon_file,
            _guard_file: locked_file,
        })
    }

    #[cfg(test)]
    pub fn verified_auto_install_path(&self) -> Result<PathBuf, String> {
        self.acquire_verified_installer_lock().map(|l| l.path)
    }

    fn is_active_download_run(&self, run_id: u64) -> bool {
        let ctrl = self.download_control.lock().unwrap_or_else(|e| e.into_inner());
        ctrl.active_run_id == run_id
    }

    fn finish_download_error_for_run(&self, run_id: u64, message: String) -> Option<DesktopUpdateState> {
        let mut ctrl = self.download_control.lock().unwrap_or_else(|e| e.into_inner());
        if ctrl.active_run_id != run_id {
            return None;
        }
        ctrl.active_run_id = 0;
        ctrl.cancel_flag = None;
        *self.ready_asset.lock().unwrap_or_else(|e| e.into_inner()) = None;
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.status = "error".to_string();
        st.error_message = Some(message);
        st.downloaded_file_path = None;
        st.signature_verified = false;
        st.can_auto_install = false;
        Some(st.clone())
    }

    fn https_client() -> Result<&'static Client, &'static reqwest::Error> {
        static CLIENT: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
        CLIENT
            .get_or_init(|| {
                // 自动检查和下载在普通线程读取响应体。异步 read_timeout 会在这里创建 Tokio 定时器。
                Client::builder()
                    .connect_timeout(Duration::from_secs(10))
                    .timeout(Duration::from_secs(30))
                    .redirect(Policy::custom(|attempt| {
                        if attempt.previous().len() >= 5 {
                            attempt.error("too many redirects")
                        } else if attempt.url().scheme() != "https" {
                            attempt.error("insecure redirect blocked")
                        } else {
                            attempt.follow()
                        }
                    }))
                    .build()
            })
            .as_ref()
    }

    fn fetch_manifest_http(
        &self,
        manifest_url: &str,
        etag: Option<&str>,
        cached_json: Option<&str>,
    ) -> Result<(DesktopUpdateReleaseInfo, Option<String>, Option<String>), (String, bool)> {
        let client = Self::https_client()
            .map_err(|e| (format!("初始化更新请求失败：{e}"), true))?;
        let mut req = client
            .get(manifest_url)
            .timeout(Duration::from_secs(20))
            .header(ACCEPT, "application/json")
            .header(CACHE_CONTROL, "no-cache");
        if let (Some(et), Some(_)) = (etag, cached_json) {
            req = req.header(IF_NONE_MATCH, et);
        }

        let resp = req
            .send()
            .map_err(|_| ("网络连接失败，无法检查更新，请稍后重试".to_string(), true))?;
        if resp.url().scheme() != "https" {
            return Err(("更新源被重定向至非 HTTPS 地址，已拦截".to_string(), false));
        }

        let status = resp.status().as_u16();
        if status == 304 {
            if let Some(cached) = cached_json {
                let parsed = parse_windows_manifest(cached, false).map_err(|e| (e, false))?;
                return Ok((parsed, etag.map(|s| s.to_string()), None));
            }
        }
        if !(200..300).contains(&status) {
            return Err((format!("检查更新失败（HTTP {status}），请稍后重试"), true));
        }
        let resp_etag = resp
            .headers()
            .get(ETAG)
            .and_then(|v| v.to_str().ok())
            .map(|s| s.trim().to_string());
        if let Some(len) = resp.content_length() {
            if len as usize > MAX_MANIFEST_BYTES {
                return Err(("更新清单体积异常，已拦截解析".to_string(), false));
            }
        }
        let mut buf = Vec::new();
        resp.take((MAX_MANIFEST_BYTES + 1) as u64)
            .read_to_end(&mut buf)
            .map_err(|_| ("读取更新清单失败，请稍后重试".to_string(), true))?;
        if buf.len() > MAX_MANIFEST_BYTES {
            return Err(("更新清单体积异常，已拦截解析".to_string(), false));
        }
        let raw_text = String::from_utf8(buf).map_err(|_| ("更新清单 UTF-8 编码无效".to_string(), false))?;
        let parsed = parse_windows_manifest(&raw_text, false).map_err(|e| (e, false))?;
        Ok((parsed, resp_etag, Some(raw_text)))
    }

    fn load_prefs(path: &Path) -> PersistedUpdatePrefs {
        fs::read_to_string(path)
            .ok()
            .and_then(|s| serde_json::from_str::<PersistedUpdatePrefs>(&s).ok())
            .unwrap_or_default()
    }

    fn save_prefs(path: &Path, prefs: &PersistedUpdatePrefs) {
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        if let Ok(text) = serde_json::to_string_pretty(prefs) {
            let tmp = PathBuf::from(format!("{}.tmp", path.to_string_lossy()));
            if fs::write(&tmp, text).is_ok() {
                let _ = fs::rename(&tmp, path);
            }
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct MaintenanceResponse {
    active_tasks_count: u64,
    #[serde(default)]
    draining: bool,
    #[serde(default)]
    shutting_down: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ResumeMaintenanceState {
    Resumed,
    ShuttingDown,
    Unreachable,
}

#[derive(Clone, Debug)]
pub struct DrainShutdownDetailed {
    pub result: DesktopSafeQuitResult,
    pub shutdown_indeterminate: bool,
}

#[derive(Deserialize)]
struct HealthResponse {
    status: Option<String>,
    database: Option<String>,
    version: Option<String>,
}

/// 轮询内置 Sidecar `/health`，就绪时返回后端声明的 `version`。
pub fn wait_backend_health(
    api_base_url: &str,
    max_wait: Duration,
    mut child_is_running: impl FnMut() -> bool,
) -> Option<String> {
    if !child_is_running() {
        return None;
    }
    let client = local_backend_client()?;
    let url = format!("{}/health", api_base_url.trim_end_matches('/'));
    let deadline = Instant::now() + max_wait;
    let poll_timeout = Duration::from_millis(70);
    while Instant::now() < deadline && child_is_running() {
        let remaining = deadline.saturating_duration_since(Instant::now());
        if let Ok(resp) = client.get(&url).timeout(remaining.min(poll_timeout)).send() {
            if !child_is_running() {
                return None;
            }
            if resp.status().is_success() {
                if let Ok(body) = resp.json::<HealthResponse>() {
                    if body.status.as_deref() == Some("ok")
                        && body.database.as_deref() == Some("ready")
                        && child_is_running()
                    {
                        return body.version;
                    }
                }
            }
        }
        std::thread::sleep(Duration::from_millis(50).min(deadline.saturating_duration_since(Instant::now())));
    }
    None
}

fn local_backend_client() -> Option<&'static Client> {
    static CLIENT: OnceLock<Option<Client>> = OnceLock::new();
    CLIENT.get_or_init(|| {
        Client::builder()
            .no_proxy()
            .redirect(Policy::none())
            .connect_timeout(Duration::from_secs(2))
            .build()
            .ok()
    }).as_ref()
}

pub fn resume_maintenance_backend_checked(
    api_base_url: &str,
    desktop_token: &str,
) -> ResumeMaintenanceState {
    let Some(client) = local_backend_client()
    else {
        return ResumeMaintenanceState::Unreachable;
    };
    let base = api_base_url.trim_end_matches('/');
    let auth_header = format!("Bearer {desktop_token}");
    let Ok(resp) = client
        .post(format!("{base}/api/system/maintenance/resume"))
        .timeout(Duration::from_secs(3))
        .header("Authorization", &auth_header)
        .send()
    else {
        return ResumeMaintenanceState::Unreachable;
    };
    if !resp.status().is_success() {
        return ResumeMaintenanceState::Unreachable;
    }
    match resp.json::<MaintenanceResponse>() {
        Ok(body) if body.shutting_down || body.draining => ResumeMaintenanceState::ShuttingDown,
        Ok(_) => ResumeMaintenanceState::Resumed,
        Err(_) => ResumeMaintenanceState::Unreachable,
    }
}

pub fn resume_maintenance_backend(api_base_url: &str, desktop_token: &str) {
    let _ = resume_maintenance_backend_checked(api_base_url, desktop_token);
}

/// 通过本机受限维护接口执行原子排空与优雅关闭，并区分「明确拒绝/冲突」与「关闭请求结果不明（可能已进入关停）」。
pub fn drain_and_shutdown_backend_detailed(
    api_base_url: &str,
    desktop_token: &str,
    force: bool,
    max_wait: Duration,
    sidecar_running: bool,
) -> DrainShutdownDetailed {
    let base = api_base_url.trim_end_matches('/');
    let auth_header = format!("Bearer {desktop_token}");
    if force && sidecar_running {
        if let Some(client) = local_backend_client() {
            let deadline = Instant::now() + Duration::from_millis(1750);
            let _ = client
                .post(format!("{base}/api/system/maintenance/enter"))
                .header("Authorization", &auth_header)
                .timeout(Duration::from_millis(750))
                .send();
            let remaining = deadline.saturating_duration_since(Instant::now());
            if !remaining.is_zero() {
                let _ = client
                    .post(format!("{base}/api/system/maintenance/shutdown"))
                    .header("Authorization", &auth_header)
                    .timeout(remaining)
                    .send();
            }
        }
    }
    if force || !sidecar_running {
        return DrainShutdownDetailed {
            result: DesktopSafeQuitResult {
                exiting: true,
                active_tasks_count: 0,
                message: None,
            },
            shutdown_indeterminate: false,
        };
    }

    let Some(client) = local_backend_client() else {
        return DrainShutdownDetailed {
            result: DesktopSafeQuitResult {
                exiting: false,
                active_tasks_count: 1,
                message: Some(
                    "无法建立本机维护连接，为避免中断发送未退出；请稍后重试或点击强制退出。"
                        .to_string(),
                ),
            },
            shutdown_indeterminate: false,
        };
    };

    let enter_resp = client
        .post(format!("{base}/api/system/maintenance/enter"))
        .timeout(Duration::from_secs(5))
        .header("Authorization", &auth_header)
        .send();

    let mut active = match enter_resp {
        Ok(r) if r.status().is_success() => match r.json::<MaintenanceResponse>() {
            Ok(m) => m.active_tasks_count,
            Err(_) => {
                resume_maintenance_backend(api_base_url, desktop_token);
                return DrainShutdownDetailed {
                    result: DesktopSafeQuitResult {
                        exiting: false,
                        active_tasks_count: 1,
                        message: Some(
                            "后台排空状态响应格式异常，已保留运行以避免中断发送；请稍后重试或点击强制退出。"
                                .to_string(),
                        ),
                    },
                    shutdown_indeterminate: false,
                };
            }
        },
        _ => {
            resume_maintenance_backend(api_base_url, desktop_token);
            return DrainShutdownDetailed {
                result: DesktopSafeQuitResult {
                    exiting: false,
                    active_tasks_count: 1,
                    message: Some(
                        "无法确认后台续火/扫描任务是否空闲（请求超时或连接异常），已保留运行；请稍后重试或点击强制退出。"
                            .to_string(),
                    ),
                },
                shutdown_indeterminate: false,
            };
        }
    };

    let deadline = Instant::now() + max_wait;
    while active > 0 && Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(500));
        if let Ok(r) = client
            .post(format!("{base}/api/system/maintenance/enter"))
            .timeout(Duration::from_secs(5))
            .header("Authorization", &auth_header)
            .send()
        {
            if r.status().is_success() {
                if let Ok(m) = r.json::<MaintenanceResponse>() {
                    active = m.active_tasks_count;
                }
            }
        }
    }

    if active > 0 {
        resume_maintenance_backend(api_base_url, desktop_token);
        return DrainShutdownDetailed {
            result: DesktopSafeQuitResult {
                exiting: false,
                active_tasks_count: active,
                message: Some(format!(
                    "当前仍有 {active} 个续火/扫描任务未结束，已恢复正常运行；可稍后再试或点击强制退出。"
                )),
            },
            shutdown_indeterminate: false,
        };
    }

    // shutdown 需要等待调度与 Playwright 完整收尾。
    let shutdown_resp = client
        .post(format!("{base}/api/system/maintenance/shutdown"))
        .timeout(Duration::from_secs(25))
        .header("Authorization", &auth_header)
        .send();

    match shutdown_resp {
        Ok(r) if r.status().is_success() => DrainShutdownDetailed {
            result: DesktopSafeQuitResult {
                exiting: true,
                active_tasks_count: 0,
                message: None,
            },
            shutdown_indeterminate: false,
        },
        Ok(r) if r.status() == reqwest::StatusCode::CONFLICT => {
            let busy = r
                .json::<MaintenanceResponse>()
                .map(|m| m.active_tasks_count.max(1))
                .unwrap_or(1);
            resume_maintenance_backend(api_base_url, desktop_token);
            DrainShutdownDetailed {
                result: DesktopSafeQuitResult {
                    exiting: false,
                    active_tasks_count: busy,
                    message: Some(format!(
                        "关闭前检测到仍有 {busy} 个在途任务，已恢复正常运行；请等待任务完成后重试或点击强制退出。"
                    )),
                },
                shutdown_indeterminate: false,
            }
        }
        _ => {
            let resume_state = resume_maintenance_backend_checked(api_base_url, desktop_token);
            let indeterminate = resume_state != ResumeMaintenanceState::Resumed;
            DrainShutdownDetailed {
                result: DesktopSafeQuitResult {
                    exiting: false,
                    active_tasks_count: if indeterminate { 0 } else { 1 },
                    message: Some(if indeterminate {
                        "关闭请求超时且后台已进入关停阶段，正在核对并恢复内置服务。".to_string()
                    } else {
                        "后台未能确认安全关闭，已恢复正常运行以保护在途任务；请稍后重试或点击强制退出。"
                            .to_string()
                    }),
                },
                shutdown_indeterminate: indeterminate,
            }
        }
    }
}

/// 兼容旧调用与单测的便捷包装。
#[cfg(test)]
pub fn drain_and_shutdown_backend(
    api_base_url: &str,
    desktop_token: &str,
    force: bool,
    max_wait: Duration,
    sidecar_running: bool,
) -> DesktopSafeQuitResult {
    drain_and_shutdown_backend_detailed(
        api_base_url,
        desktop_token,
        force,
        max_wait,
        sidecar_running,
    )
    .result
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn update_response_body_is_readable_without_a_tokio_runtime() {
        use std::io::{BufRead, BufReader};

        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            for line in BufReader::new(&stream).lines() {
                if line.unwrap().is_empty() {
                    break;
                }
            }
            stream
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 6\r\nConnection: close\r\n\r\nupdate")
                .unwrap();
        });

        // 和自动检查、下载线程一样，在普通线程上读取非空响应体。
        let client = DesktopUpdateCoordinator::https_client().unwrap();
        let mut response = client.get(url).send().unwrap();
        let mut body = Vec::new();
        response.read_to_end(&mut body).unwrap();
        assert_eq!(body, b"update");
        server.join().unwrap();
    }

    #[test]
    fn health_wait_returns_promptly_when_sidecar_exits() {
        let listener = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let started = Instant::now();
        let version = wait_backend_health(&url, Duration::from_secs(30), || {
            started.elapsed() < Duration::from_millis(25)
        });
        assert!(version.is_none());
        assert!(started.elapsed() < Duration::from_millis(200));
    }

    #[test]
    fn unchanged_startup_preferences_are_not_written() {
        let root = temp_dir("stable-prefs");
        let raw = r#"{"lastSeenInstalledVersion":"0.11.1"}"#;
        let path = root.join("desktop_update_state.json");
        fs::write(&path, raw).unwrap();
        let coord = DesktopUpdateCoordinator::new(
            None, None, "0.11.1".to_string(), DistributionKind::Installed, root.clone(),
        );
        assert_eq!(fs::read_to_string(path).unwrap(), raw);
        assert!(coord.check_for_updates_automatically().is_none());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn download_tries_fallback_after_failure_unless_cancelled() {
        use std::cell::Cell;

        let primary = "https://dl.20190415.cloud/windows/releases/package.exe";
        let fallback = "https://github.com/oinzc/flame-contractor/releases/download/v0.11.1/package.exe";
        let mut attempts = Vec::new();
        let written = try_download_sources(primary, Some(fallback), || true, |url| {
            attempts.push(url.to_string());
            if url == primary { Err("primary disconnected".to_string()) } else { Ok(128) }
        });
        assert_eq!(written, Ok(128));
        assert_eq!(attempts, [primary, fallback]);

        let active = Cell::new(true);
        let result = try_download_sources(primary, Some(fallback), || active.get(), |url| {
            assert_eq!(url, primary);
            active.set(false);
            Err::<u64, _>("cancelled".to_string())
        });
        assert!(result.is_err());
    }

    fn temp_dir(name: &str) -> PathBuf {
        let p = std::env::temp_dir().join(format!(
            "flame_updater_test_{}_{}",
            name,
            now_epoch_ms()
        ));
        let _ = fs::remove_dir_all(&p);
        fs::create_dir_all(&p).unwrap();
        p
    }

    #[test]
    fn distribution_kind_distinguishes_portable_installed_and_unknown_even_with_data_dir() {
        let root = temp_dir("dist");
        let installed_dir = root.join("InstalledApp");
        let portable_dir = root.join("PortableApp");
        let unknown_dir = root.join("RandomCopy");

        fs::create_dir_all(installed_dir.join("data")).unwrap();
        fs::create_dir_all(portable_dir.join("data")).unwrap();
        fs::write(portable_dir.join(PORTABLE_MARKER_FILENAME), "portable").unwrap();
        fs::create_dir_all(unknown_dir.join("data")).unwrap();

        let registry_locs = vec![installed_dir.clone()];
        assert_eq!(
            detect_distribution_kind(&installed_dir, &registry_locs),
            DistributionKind::Installed
        );
        assert_eq!(
            detect_distribution_kind(&portable_dir, &registry_locs),
            DistributionKind::Portable
        );
        assert_eq!(
            detect_distribution_kind(&unknown_dir, &registry_locs),
            DistributionKind::Unknown
        );
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn allowed_project_urls_accept_official_and_reject_spoofs() {
        assert!(is_allowed_project_url("https://github.com/oinzc/flame-contractor"));
        assert!(is_allowed_project_url("https://github.com/oinzc/flame-contractor/releases"));
        assert!(is_allowed_project_url("https://flame.20190415.cloud"));
        assert!(is_allowed_project_url("https://flame.20190415.cloud/download/windows"));
        assert!(is_allowed_project_url(
            "https://dl.20190415.cloud/windows/releases/Flame.Contractor_0.9.11_x64-setup.exe"
        ));

        assert!(!is_allowed_project_url("https://flame.20190415.cloud.evil.com/"));
        assert!(!is_allowed_project_url("http://dl.20190415.cloud/windows/releases/a.exe"));
        assert!(!is_allowed_project_url("https://dl.20190415.cloud/android/latest.json"));
        assert!(!is_allowed_project_url("https://dl.20190415.cloud/windows/../secret"));
        assert!(!is_allowed_project_url("https://github.com/oinzc/flame-contractor-evil"));
    }

    #[test]
    fn manifest_parser_validates_https_sha256_size_and_backoff_curve() {
        let sha = "a".repeat(64);
        let valid_json = format!(
            r#"{{
              "schemaVersion": 1,
              "platform": "windows",
              "versionName": "0.9.11",
              "publishedAt": "2026-12-06T08:00:00Z",
              "releasePageUrl": "https://github.com/oinzc/flame-contractor/releases/tag/v0.9.11",
              "changelog": "测试更新",
              "recentReleases": [{{"versionName": "0.9.11", "publishedAt": "2026-12-06", "changelog": "测试"}}],
              "assets": {{
                "installer": {{
                  "filename": "Flame.Contractor_0.9.11_x64-setup.exe",
                  "fileSize": 102400,
                  "sha256": "{sha}",
                  "downloadUrl": "https://dl.20190415.cloud/windows/releases/Flame.Contractor_0.9.11_x64-setup.exe"
                }},
                "portable": {{
                  "filename": "FlameContractor-0.9.11-windows-x64-portable.zip",
                  "fileSize": 204800,
                  "sha256": "{sha}",
                  "downloadUrl": "https://dl.20190415.cloud/windows/releases/FlameContractor-0.9.11-windows-x64-portable.zip"
                }}
              }}
            }}"#
        );
        let parsed = parse_windows_manifest(&valid_json, false).unwrap();
        assert_eq!(parsed.version_name, "0.9.11");
        assert_eq!(compare_semver(&parsed.version_name, "0.9.10"), Some(Ordering::Greater));

        // Reject HTTP URL
        let http_json = valid_json.replace("https://dl.20190415.cloud", "http://dl.20190415.cloud");
        assert!(parse_windows_manifest(&http_json, false).is_err());

        // Reject oversized installer (> 512 MB)
        let huge_json = valid_json.replace("102400", "600000000");
        assert!(parse_windows_manifest(&huge_json, false).is_err());

        // Backoff progression: 15m -> 30m -> 60m -> 120m -> 360m
        let mut prefs = PersistedUpdatePrefs::default();
        let t0 = 1_700_000_000_000u64;
        prefs.record_failure(t0, true);
        assert_eq!(prefs.next_retry_after_ms, t0 + 15 * 60 * 1000);
        assert!(!prefs.should_run_auto_check(t0 + 10 * 60 * 1000, DEFAULT_AUTO_CHECK_INTERVAL_MS));
        assert!(prefs.should_run_auto_check(t0 + 15 * 60 * 1000, DEFAULT_AUTO_CHECK_INTERVAL_MS));

        prefs.record_failure(t0, true);
        assert_eq!(prefs.next_retry_after_ms, t0 + 30 * 60 * 1000);
        prefs.record_success(t0 + 1000);
        assert_eq!(prefs.consecutive_failure_count, 0);
        assert_eq!(prefs.next_retry_after_ms, 0);
    }

    #[test]
    fn stream_download_verifies_sha256_and_deletes_part_on_mismatch() {
        let root = temp_dir("dl");
        let payload = b"flame-contractor-windows-installer-bytes";
        let expected_sha = hex::encode(Sha256::digest(payload));
        let cancel = AtomicBool::new(false);

        let good_target = root.join("good.exe");
        let bytes = stream_reader_to_verified_file(
            Cursor::new(payload),
            &good_target,
            &expected_sha,
            payload.len() as u64,
            MAX_INSTALLER_BYTES,
            &cancel,
            |_, _| {},
        )
        .unwrap();
        assert_eq!(bytes, payload.len() as u64);
        assert!(good_target.is_file());
        assert!(!root.join("good.exe.part").exists());

        let bad_target = root.join("bad.exe");
        let err = stream_reader_to_verified_file(
            Cursor::new(payload),
            &bad_target,
            &"0".repeat(64),
            payload.len() as u64,
            MAX_INSTALLER_BYTES,
            &cancel,
            |_, _| {},
        );
        assert!(err.is_err());
        assert!(!bad_target.exists());
        assert!(!root.join("bad.exe.part").exists());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn drain_and_shutdown_refuses_exit_on_http_error_or_409_unless_forced() {
        use std::io::{BufRead, BufReader, Write as IoWrite};
        use std::net::TcpListener;

        // 1. Unreachable backend while sidecar is running -> must refuse non-force exit
        let unreachable = drain_and_shutdown_backend(
            "http://127.0.0.1:1",
            "tok",
            false,
            Duration::from_millis(100),
            true,
        );
        assert!(!unreachable.exiting);
        assert!(unreachable.active_tasks_count >= 1);

        // 2. Sidecar not running -> allows clean exit
        let stopped = drain_and_shutdown_backend(
            "http://127.0.0.1:1",
            "tok",
            false,
            Duration::from_millis(100),
            false,
        );
        assert!(stopped.exiting);

        // 3. /enter returns 0, /shutdown returns 409 -> must NOT exit and must call /resume
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let resume_hit = Arc::new(AtomicBool::new(false));
        let resume_hit_bg = Arc::clone(&resume_hit);
        let server = std::thread::spawn(move || {
            for _ in 0..3 {
                let Ok((mut stream, _)) = listener.accept() else {
                    break;
                };
                let mut req_line = String::new();
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let _ = reader.read_line(&mut req_line);
                let (status, body) = if req_line.contains("/enter") {
                    ("200 OK", r#"{"draining":true,"activeTasksCount":0}"#)
                } else if req_line.contains("/shutdown") {
                    ("409 Conflict", r#"{"activeTasksCount":2}"#)
                } else if req_line.contains("/resume") {
                    resume_hit_bg.store(true, AtomicOrdering::SeqCst);
                    ("200 OK", r#"{"draining":false,"activeTasksCount":2}"#)
                } else {
                    ("404 Not Found", "{}")
                };
                let resp = format!(
                    "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                let _ = stream.write_all(resp.as_bytes());
            }
        });

        let conflict = drain_and_shutdown_backend(
            &format!("http://127.0.0.1:{port}"),
            "tok",
            false,
            Duration::from_secs(1),
            true,
        );
        let _ = server.join();
        assert!(!conflict.exiting);
        assert_eq!(conflict.active_tasks_count, 2);
        assert!(resume_hit.load(AtomicOrdering::SeqCst));
    }

    #[test]
    fn superseded_download_run_cannot_overwrite_state_or_newer_part_file() {
        let root = temp_dir("run-isolation");
        let target = root.join("app.exe");
        let part_old = root.join("app.exe.1.part");
        let part_new = root.join("app.exe.2.part");
        fs::write(&part_new, b"newer-run-in-progress").unwrap();

        let payload = b"old-run-payload";
        let sha = hex::encode(Sha256::digest(payload));
        let cancel = AtomicBool::new(false);
        let err = stream_reader_to_verified_file_with_part(
            Cursor::new(payload),
            &target,
            &part_old,
            &sha,
            payload.len() as u64,
            MAX_INSTALLER_BYTES,
            &cancel,
            || false,
            |_, _| {},
        );
        assert!(err.is_err());
        assert!(!part_old.exists());
        assert!(part_new.is_file());
        assert!(!target.exists());

        let coord = DesktopUpdateCoordinator::new(
            Some("https://dl.20190415.cloud/windows/latest.json".to_string()),
            None,
            "0.9.10".to_string(),
            DistributionKind::Portable,
            root.clone(),
        );
        {
            let mut ctrl = coord.download_control.lock().unwrap_or_else(|e| e.into_inner());
            ctrl.next_run_id = 2;
            ctrl.active_run_id = 2;
        }
        assert!(coord
            .finish_download_error_for_run(1, "stale timeout".to_string())
            .is_none());
        assert_ne!(coord.snapshot().status, "error");

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn ed25519_signature_and_post_upgrade_verification_enforce_strict_guards() {
        use ed25519_dalek::{Signer, SigningKey};

        // Cross-language check with RFC 8032 TEST 1 seed matching Python release_manifest.py
        let seed: [u8; 32] = hex::decode(
            "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60",
        )
        .unwrap()
        .try_into()
        .unwrap();
        let signing_key = SigningKey::from_bytes(&seed);
        let pub_b64 = BASE64_STANDARD.encode(signing_key.verifying_key().to_bytes());
        assert_eq!(
            hex::encode(signing_key.verifying_key().to_bytes()),
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        );

        let payload = b"signed-installer-payload";
        let sha = hex::encode(Sha256::digest(payload));
        let msg = canonical_windows_installer_signing_message(
            "0.9.11",
            "Flame.Contractor_0.9.11_x64-setup.exe",
            payload.len() as u64,
            &sha,
        );
        let sig_b64 = BASE64_STANDARD.encode(signing_key.sign(&msg).to_bytes());

        assert!(verify_windows_installer_signature(
            &pub_b64,
            "0.9.11",
            "Flame.Contractor_0.9.11_x64-setup.exe",
            payload.len() as u64,
            &sha,
            &sig_b64
        )
        .is_ok());

        // Tampered version or size fails verification
        assert!(verify_windows_installer_signature(
            &pub_b64,
            "0.9.12",
            "Flame.Contractor_0.9.11_x64-setup.exe",
            payload.len() as u64,
            &sha,
            &sig_b64
        )
        .is_err());

        // Post-upgrade notice lifecycle: 0.9.10 -> 0.9.11 requires matching backend /health version
        let root = temp_dir("post-upgrade");
        let _old = DesktopUpdateCoordinator::new(
            None,
            Some(pub_b64.clone()),
            "0.9.10".to_string(),
            DistributionKind::Installed,
            root.clone(),
        );
        let upgraded = DesktopUpdateCoordinator::new(
            None,
            Some(pub_b64.clone()),
            "0.9.11".to_string(),
            DistributionKind::Installed,
            root.clone(),
        );
        assert!(upgraded.snapshot().post_upgrade_notice_version.is_none());
        assert!(upgraded.confirm_backend_health_version("0.9.10").is_none());
        let confirmed = upgraded.confirm_backend_health_version("0.9.11").unwrap();
        assert_eq!(confirmed.post_upgrade_notice_version.as_deref(), Some("0.9.11"));
        let dismissed = upgraded.dismiss_post_upgrade_notice();
        assert!(dismissed.post_upgrade_notice_version.is_none());
        assert!(upgraded.confirm_backend_health_version("0.9.11").is_none());

        // Cross-language contract: verify exact signature emitted by Python scripts/release_manifest.py
        assert!(verify_windows_installer_signature(
            "11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=",
            "0.9.11",
            "Flame.Contractor_0.9.11_x64-setup.exe",
            28,
            &"a".repeat(64),
            "yR4RrOye0xMsk99s0foy0+u9YALe8rmrihtmuFzx2YvVZN1upFbzr7zsv0JZ7uCEXt2tKO67qcGPxbDrq8SpCQ==",
        )
        .is_ok());

        // Auto-install guard binds ReadyAssetRecord, holds FILE_SHARE_READ lock, and invalidates cleanly
        let updates_dir = root.join("updates");
        fs::create_dir_all(&updates_dir).unwrap();
        let file_path = updates_dir.join("Flame.Contractor_0.9.11_x64-setup.exe");
        fs::write(&file_path, payload).unwrap();
        let rel_11 = DesktopUpdateReleaseInfo {
            version_name: "0.9.11".to_string(),
            published_at: None,
            release_page_url: None,
            changelog: String::new(),
            recent_releases: vec![],
            installer: DesktopUpdateAssetInfo {
                filename: "Flame.Contractor_0.9.11_x64-setup.exe".to_string(),
                file_size: payload.len() as u64,
                sha256: sha.clone(),
                download_url: "https://dl.20190415.cloud/windows/releases/a.exe".to_string(),
                fallback_url: None,
                signature: Some(sig_b64.clone()),
            },
            portable: DesktopUpdateAssetInfo {
                filename: "FlameContractor-0.9.11-windows-x64-portable.zip".to_string(),
                file_size: 10,
                sha256: "b".repeat(64),
                download_url: "https://dl.20190415.cloud/windows/releases/a.zip".to_string(),
                fallback_url: None,
                signature: None,
            },
        };
        {
            *upgraded.ready_asset.lock().unwrap_or_else(|e| e.into_inner()) = Some(ReadyAssetRecord {
                version_name: "0.9.11".to_string(),
                asset_kind: "installer".to_string(),
                filename: "Flame.Contractor_0.9.11_x64-setup.exe".to_string(),
                sha256: sha.clone(),
                signature: Some(sig_b64.clone()),
                path: file_path.clone(),
            });
            let mut st = upgraded.state.lock().unwrap_or_else(|e| e.into_inner());
            st.status = "ready".to_string();
            st.update_available = true;
            st.signature_verified = true;
            st.can_auto_install = true;
            st.downloaded_asset_kind = Some("installer".to_string());
            st.downloaded_file_path = Some(file_path.to_string_lossy().to_string());
            st.latest_release = Some(rel_11.clone());
        }
        {
            let lock = upgraded.acquire_verified_installer_lock().unwrap();
            // On Windows, holding FILE_SHARE_READ blocks concurrent write or delete while allowing execution.
            #[cfg(windows)]
            {
                assert!(fs::write(&lock.path, b"evil-toctou-overwrite").is_err());
                assert!(fs::remove_file(&lock.path).is_err());
            }
        }

        // Discovering a newer manifest (0.9.12) invalidates ready state cleanly without deleting 0.9.11 by mismatched hash
        let mut rel_12 = rel_11.clone();
        rel_12.version_name = "0.9.12".to_string();
        rel_12.installer.filename = "Flame.Contractor_0.9.12_x64-setup.exe".to_string();
        rel_12.installer.sha256 = "c".repeat(64);
        let after_new_manifest = upgraded.apply_discovered_release(rel_12, None);
        assert_eq!(after_new_manifest.status, "update_available");
        assert!(!after_new_manifest.can_auto_install);
        assert!(!after_new_manifest.signature_verified);
        assert!(after_new_manifest.downloaded_file_path.is_none());
        assert!(file_path.is_file()); // old file was NOT falsely flagged as corrupted

        // Restore ready_asset for tamper test -> tampering triggers rejection, deletes file, and clears ready UI state
        {
            *upgraded.ready_asset.lock().unwrap_or_else(|e| e.into_inner()) = Some(ReadyAssetRecord {
                version_name: "0.9.11".to_string(),
                asset_kind: "installer".to_string(),
                filename: "Flame.Contractor_0.9.11_x64-setup.exe".to_string(),
                sha256: sha.clone(),
                signature: Some(sig_b64.clone()),
                path: file_path.clone(),
            });
            let mut st = upgraded.state.lock().unwrap_or_else(|e| e.into_inner());
            st.status = "ready".to_string();
            st.signature_verified = true;
            st.can_auto_install = true;
            st.downloaded_asset_kind = Some("installer".to_string());
            st.downloaded_file_path = Some(file_path.to_string_lossy().to_string());
        }
        fs::write(&file_path, b"tampered-bytes").unwrap();
        assert!(upgraded.verified_auto_install_path().is_err());
        assert!(!file_path.exists());
        assert!(!upgraded.snapshot().can_auto_install);
        assert_eq!(upgraded.snapshot().status, "update_available");

        // Verify on Windows that a FILE_SHARE_READ-locked executable can still be spawned by CreateProcess
        #[cfg(windows)]
        {
            let sys_where = Path::new(r"C:\Windows\System32\where.exe");
            if sys_where.is_file() {
                let locked_exe = updates_dir.join("probe-where.exe");
                fs::copy(sys_where, &locked_exe).unwrap();
                let mut locked = open_read_locked_file(&locked_exe).unwrap();
                let (h, sz) = sha256_and_size_of_reader(&mut locked).unwrap();
                assert_eq!(h.len(), 64);
                assert!(sz > 0);
                // Cannot overwrite while locked
                assert!(fs::write(&locked_exe, b"nope").is_err());
                // CreateProcess succeeds while lock is held!
                let out = std::process::Command::new(&locked_exe)
                    .arg("cmd.exe")
                    .output()
                    .unwrap();
                assert!(out.status.success());
                drop(locked);
                let _ = fs::remove_file(&locked_exe);
            }
        }

        let _ = fs::remove_dir_all(&root);
    }
}
