from functools import lru_cache
import os
from pathlib import Path
import secrets
import sys

from pydantic import AliasChoices, Field, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


def is_frozen() -> bool:
    return bool(getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"))


def bundle_root() -> Path:
    if is_frozen():
        return Path(getattr(sys, "_MEIPASS")).resolve()
    return Path(__file__).resolve().parents[3]


PROJECT_ROOT = bundle_root()
DEFAULT_DATABASE_PATH = PROJECT_ROOT / "data" / "flame-contractor.db"
DEFAULT_SECRET_KEY = "flame-contractor-dev-secret-change-me"
DESKTOP_CORS_ORIGINS = (
    "http://tauri.localhost",
    "https://tauri.localhost",
    "tauri://localhost",
)
AUTO_SCAN_INTERVAL_MIN_HOURS = 1
AUTO_SCAN_INTERVAL_MAX_HOURS = 168


def _load_or_create_secret_key(data_dir: Path) -> str:
    """桌面/数据目录模式下自动持久化本机签名密钥，避免用户手工编写 .env。"""
    data_dir.mkdir(parents=True, exist_ok=True)
    secret_file = data_dir / ".secret_key"
    if secret_file.is_file():
        existing = secret_file.read_text(encoding="utf-8").strip()
        if len(existing) >= 32:
            return existing
    generated = secrets.token_urlsafe(48)
    tmp_path = data_dir / ".secret_key.tmp"
    tmp_path.write_text(generated + "\n", encoding="utf-8")
    try:
        os.chmod(tmp_path, 0o600)
    except OSError:
        pass
    os.replace(tmp_path, secret_file)
    return generated


class Settings(BaseSettings):
    app_name: str = "Flame Contractor"
    version: str = "0.9.10"
    api_prefix: str = "/api"
    # 桌面应用可指定统一可写数据目录（如 %LOCALAPPDATA%\FlameContractor），自动派生 DB/Profile/Artifacts/密钥路径。
    data_dir: Path | None = None
    database_url: str = f"sqlite:///{DEFAULT_DATABASE_PATH.as_posix()}"
    profiles_dir: Path = PROJECT_ROOT / "data" / "profiles"
    artifacts_dir: Path = PROJECT_ROOT / "artifacts"
    # 常驻模式可由同一个 FastAPI 进程托管前端构建产物；开发模式继续使用 Vite。
    serve_frontend: bool = False
    frontend_dist_dir: Path = PROJECT_ROOT / "frontend" / "dist"
    # 可选显式指定浏览器路径；留空时自动按平台探测（Windows 优先复用本机 Edge/Chrome）。
    browser_executable: str | None = None
    # 桌面单机免登模式：仅当 Tauri 壳同时启用 desktop_mode 与当次随机 desktop_token 时生效。
    desktop_mode: bool = False
    desktop_token: str | None = None
    # 部署形态与独立只读版本更新源（Docker/自托管用；桌面端由 Rust 原生壳负责检查）。
    deploy_flavor: str = "self-hosted"
    configured_image: str | None = Field(
        default=None,
        validation_alias=AliasChoices("FLAME_IMAGE", "FLAME_CONFIGURED_IMAGE", "configured_image"),
    )
    update_manifest_url: str = ""
    update_check_enabled: bool = True
    # Bark 通知推送地址（可选）：形如 https://api.day.app/<device_key>，空则不推送
    bark_url: str | None = None
    # artifacts 诊断产物保留天数（失败截图/工件 JSON），0 表示永不过期
    artifact_retention_days: int = 30
    # 窗口过期策略：skip=窗口已结束不再派发（防深夜打扰，默认）；dispatch=到点即发
    window_expiry_policy: str = "skip"
    # 固定发送时刻的宽限期（分钟）。固定时刻本身被当作「窗口终点」，若不设宽限，
    # 计划在到点那一刻就被判「窗口已结束」而永远发不出去；宽限期内仍按到点处理，
    # 超过宽限才转 SKIPPED（保持「错过不深夜补发」的原意）。
    fixed_time_grace_minutes: int = 30
    # 自动调度到点是否始终发一遍：默认 False 保持「每天每个好友只发一次」；
    # 开启后定时任务忽略当天已发送记录（含手动强制发送）再发一遍。
    # 注意：「结果未确认」仍然绝不自动重发，这条边界不受该开关影响。
    scheduled_always_send: bool = False
    # 定时跳过今日抖音已亮火花：默认 False 保持按本机今日发送记录照常发；
    # 开启后定时发送前先同会话只读扫描一次官方火花，今日已亮则自动跳过、仅发灰火或未续好友。
    scheduled_skip_official_lit_today: bool = False
    # 成功汇总推送：自动发送完成后推送「今日续焰完成 N/M」（Bark）
    notify_on_success: bool = True
    # 连续失败熔断阈值：连续 N 次自动发送终态失败后账号转 cooldown，0=不熔断
    failure_streak_limit: int = 3
    # 好友间发送冷却下限（秒）：批量发送时两个好友之间至少等待的时长
    send_cooldown_seconds: float = 3.0
    # 好友间发送冷却随机抖动上限（秒）：实际等待 = 下限 + uniform(0, 抖动)，默认
    # 3~8 秒随机，消除「固定 3 秒」的机器节律特征；0 表示回到固定间隔。
    send_cooldown_jitter_seconds: float = 5.0
    # 自动调度同时发送的账号数上限：多账号同时到点时未派发的计划保持 pending，
    # 由下一轮 tick（60 秒后）重试，形成天然错峰；同时避免同一出口 IP / 设备
    # 在同一时刻并行多个浏览器会话。1 = 全局串行（好友级准点派发不受此限，
    # 准点语义优先）。
    max_concurrent_sends: int = 1
    # 登录判定容忍次数：连续 N 次判定失败才把账号标记为登录失效。单次判定抖动
    # （页面加载慢、临时验证页、网络波动）不该锁死账号——调度器会跳过非 HEALTHY
    # 账号的扫描与发送，一次误判就会让账号停摆且只能人工重新扫码恢复。
    auth_check_tolerance: int = 2
    # 登录判定预算（秒）：页面打开后等会话列表出现的时长。判定成功立即返回，放宽只
    # 影响「确实没登录」时的确认耗时。默认 20 秒（原 8 秒偏紧，冷启动已接近上限）。
    login_check_timeout: float = 20.0
    # 单次会话扫描的总预算（秒）。抖音页面在滚动读会话时可能让某个 Playwright 调用
    # 永远不返回；扫描任务一旦挂住，该账号的「扫描中」占用就永不释放，随后所有发送
    # 都会被 409 拒绝（2026-11-01 实测：卡住 2 小时，准点发送每分钟失败并推送一次）。
    # 超时后中止本次扫描并释放占用，宁可缺一次官方快照，也不能锁死续火。
    scan_timeout_seconds: float = 600.0
    # 会话官方火花状态自动同步间隔（小时）；官方页面只提供天级状态，默认每日同步一次
    auto_scan_interval_hours: int = Field(
        default=24,
        ge=AUTO_SCAN_INTERVAL_MIN_HOURS,
        le=AUTO_SCAN_INTERVAL_MAX_HOURS,
    )
    cors_origins: tuple[str, ...] = (
        "http://127.0.0.1:5173",
        "http://localhost:5173",
    )
    # 认证：签名 token 的密钥（上线务必用 FLAME_SECRET_KEY 覆盖默认值）
    secret_key: str = DEFAULT_SECRET_KEY
    # 仅供旧库升级时认领无属主数据；全新安装由页面初始化首位管理员
    bootstrap_username: str = "admin"
    bootstrap_password: str = "admin"

    model_config = SettingsConfigDict(
        env_prefix="FLAME_",
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    @model_validator(mode="after")
    def _apply_runtime_defaults(self) -> "Settings":
        provided = self.model_fields_set
        if self.data_dir is not None:
            resolved_data = Path(self.data_dir).expanduser().resolve()
            self.data_dir = resolved_data
            if "database_url" not in provided:
                self.database_url = f"sqlite:///{(resolved_data / 'flame-contractor.db').as_posix()}"
            if "profiles_dir" not in provided:
                self.profiles_dir = resolved_data / "profiles"
            if "artifacts_dir" not in provided:
                self.artifacts_dir = resolved_data / "artifacts"
            if "secret_key" not in provided and self.secret_key == DEFAULT_SECRET_KEY:
                self.secret_key = _load_or_create_secret_key(resolved_data)

        if self.desktop_mode:
            merged_origins = list(self.cors_origins)
            for origin in DESKTOP_CORS_ORIGINS:
                if origin not in merged_origins:
                    merged_origins.append(origin)
            self.cors_origins = tuple(merged_origins)
        return self


@lru_cache
def get_settings() -> Settings:
    return Settings()
