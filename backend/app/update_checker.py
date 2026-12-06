"""Web / Docker 端独立只读版本更新检查器。

- 与发送 Scheduler 完全解耦，由 FastAPI lifespan 管理启停；
- 桌面模式（desktop_mode=True）或未配置合法 https:// 清单地址时绝不发起任何网络请求；
- 纯只读 GET，强制 https://（含重定向后复核）、10 秒超时、256 KB 响应体上限、ETag/304 省流，
  不附带 Cookie 或任何用户/账号/业务信息；
- 管理员开关与忽略版本持久化于 SQLite AppSetting 表。
"""

from __future__ import annotations

import asyncio
from datetime import datetime, timezone
import ipaddress
import json
import logging
import random
import re
import threading
from typing import Any, Callable
from urllib.parse import urljoin, urlsplit

import httpx
from sqlalchemy.exc import IntegrityError
from sqlmodel import Session

from .core.config import Settings
from .models import AppSetting, UpdateNotificationClaim
from .notifications import Notifier

logger = logging.getLogger("flame.update_checker")

UPDATE_AUTO_CHECK_SETTING_KEY = "update.auto_check_enabled"
UPDATE_IGNORED_VERSION_SETTING_KEY = "update.ignored_version"
UPDATE_BARK_NOTIFY_SETTING_KEY = "update.bark_notify_enabled"
OFFICIAL_WEBSITE_URL = "https://flame.20190415.cloud"

MAX_MANIFEST_BYTES = 256 * 1024
MAX_RECENT_RELEASES = 12
MAX_CHANGELOG_CHARS = 16_000
DEFAULT_INITIAL_DELAY_SECONDS = 10.0
DEFAULT_POLL_MIN_SECONDS = 3 * 3600.0
DEFAULT_POLL_MAX_SECONDS = 6 * 3600.0
DEFAULT_MANUAL_COOLDOWN_SECONDS = 30.0
HTTP_TIMEOUT_SECONDS = 10.0
MAX_REDIRECT_HOPS = 5
OFFICIAL_DOCKER_IMAGE = "ghcr.io/oinzc/flame-contractor"

_SEMVER_RE = re.compile(
    r"^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"
    r"(?:-((?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)"
    r"(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*))?$"
)
_DIGEST_RE = re.compile(r"^sha256:[0-9a-fA-F]{64}$")


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


def _format_utc_iso(dt: datetime | None) -> str | None:
    if dt is None:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _is_safe_public_host(hostname: str) -> bool:
    host = hostname.strip().rstrip(".").lower()
    if not host:
        return False
    if host == "localhost" or host.endswith((".localhost", ".local", ".internal")):
        return False
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        return True
    return not (
        ip.is_private
        or ip.is_loopback
        or ip.is_link_local
        or ip.is_multicast
        or ip.is_reserved
        or ip.is_unspecified
    )


def validate_https_url(raw: str | None) -> str | None:
    if not isinstance(raw, str):
        return None
    cleaned = raw.strip()
    if not cleaned or any(ch.isspace() or ord(ch) < 32 or ord(ch) == 127 for ch in cleaned):
        return None
    if not cleaned.startswith("https://"):
        return None
    try:
        parsed = urlsplit(cleaned)
        _ = parsed.port
    except ValueError:
        return None
    if parsed.scheme != "https" or not parsed.netloc or not parsed.hostname:
        return None
    if parsed.username is not None or parsed.password is not None:
        return None
    if not _is_safe_public_host(parsed.hostname):
        return None
    return cleaned


def _parse_semver(raw: str | None) -> tuple[int, int, int, tuple[str, ...]] | None:
    if not isinstance(raw, str):
        return None
    m = _SEMVER_RE.fullmatch(raw.strip())
    if not m:
        return None
    pre_raw = m.group(4) or ""
    pre = tuple(pre_raw.split(".")) if pre_raw else ()
    return int(m.group(1)), int(m.group(2)), int(m.group(3)), pre


def compare_semver(left: str, right: str) -> int | None:
    lp = _parse_semver(left)
    rp = _parse_semver(right)
    if lp is None or rp is None:
        return None
    for idx in range(3):
        if lp[idx] != rp[idx]:
            return 1 if lp[idx] > rp[idx] else -1
    lpre, rpre = lp[3], rp[3]
    if not lpre and not rpre:
        return 0
    if not lpre:
        return 1
    if not rpre:
        return -1
    for a, b in zip(lpre, rpre):
        if a == b:
            continue
        a_num, b_num = a.isdigit(), b.isdigit()
        if a_num and b_num:
            return 1 if int(a) > int(b) else -1
        if a_num != b_num:
            return -1 if a_num else 1
        return 1 if a > b else -1
    if len(lpre) != len(rpre):
        return 1 if len(lpre) > len(rpre) else -1
    return 0


def parse_docker_manifest(raw_text: str) -> dict[str, Any]:
    if not raw_text.strip():
        raise ValueError("更新清单内容为空")
    data = json.loads(raw_text)
    if not isinstance(data, dict):
        raise ValueError("更新清单根对象无效")
    if data.get("schemaVersion") != 1:
        raise ValueError("不支持的更新清单协议版本")
    if str(data.get("platform") or "").strip().lower() != "docker":
        raise ValueError("更新清单平台标识不匹配")
    version_name = str(data.get("versionName") or "").strip().lstrip("vV")
    if _parse_semver(version_name) is None:
        raise ValueError("更新清单版本号格式无效")

    image = str(data.get("image") or "").strip().lower()
    if image != OFFICIAL_DOCKER_IMAGE:
        raise ValueError("更新清单镜像仓库与官方地址不匹配")

    expected_tag = f"v{version_name}"
    raw_stable_tag = data.get("stableTag")
    if raw_stable_tag is not None:
        cleaned_tag = str(raw_stable_tag).strip()
        if cleaned_tag and cleaned_tag != expected_tag:
            raise ValueError("更新清单稳定标签与版本号不一致")
    stable_tag = expected_tag

    digest = str(data.get("digest") or "").strip().lower()
    if digest and not _DIGEST_RE.fullmatch(digest):
        raise ValueError("更新清单 digest 格式无效")

    raw_arches = data.get("architectures")
    architectures: list[str] = []
    if isinstance(raw_arches, list):
        for item in raw_arches:
            if isinstance(item, str) and item.strip():
                architectures.append(item.strip())

    release_page_url = validate_https_url(data.get("releasePageUrl"))
    published_at_raw = data.get("publishedAt")
    published_at = published_at_raw.strip() if isinstance(published_at_raw, str) and published_at_raw.strip() else None
    changelog = str(data.get("changelog") or "").strip()[:MAX_CHANGELOG_CHARS]

    recent_releases: list[dict[str, Any]] = []
    raw_recent = data.get("recentReleases")
    if isinstance(raw_recent, list):
        seen: set[str] = set()
        for entry in raw_recent:
            if not isinstance(entry, dict):
                continue
            ver = str(entry.get("versionName") or "").strip().lstrip("vV")
            if _parse_semver(ver) is None or ver in seen:
                continue
            note = str(entry.get("changelog") or "").strip()[:4000]
            if not note:
                continue
            seen.add(ver)
            pub = entry.get("publishedAt")
            recent_releases.append(
                {
                    "versionName": ver,
                    "publishedAt": pub.strip() if isinstance(pub, str) and pub.strip() else None,
                    "changelog": note,
                }
            )
            if len(recent_releases) >= MAX_RECENT_RELEASES:
                break

    return {
        "versionName": version_name,
        "publishedAt": published_at,
        "releasePageUrl": release_page_url,
        "image": image,
        "stableTag": stable_tag,
        "digest": digest or None,
        "architectures": architectures,
        "changelog": changelog,
        "recentReleases": recent_releases,
    }


def _normalize_deploy_flavor(settings: Settings) -> str:
    if settings.desktop_mode:
        return "desktop"
    raw = (settings.deploy_flavor or "").strip().lower()
    if raw in ("docker-official", "docker-custom", "self-hosted"):
        return raw
    return "self-hosted"


class UpdateChecker:
    """Web / Docker 独立低频只读更新检查器。"""

    def __init__(
        self,
        engine: Any,
        settings: Settings,
        *,
        notifier: Notifier | None = None,
        http_client_factory: Callable[[], httpx.AsyncClient] | None = None,
        clock: Callable[[], datetime] = _utc_now,
        rng: random.Random | None = None,
        initial_delay_seconds: float = DEFAULT_INITIAL_DELAY_SECONDS,
        poll_min_seconds: float = DEFAULT_POLL_MIN_SECONDS,
        poll_max_seconds: float = DEFAULT_POLL_MAX_SECONDS,
        manual_cooldown_seconds: float = DEFAULT_MANUAL_COOLDOWN_SECONDS,
    ) -> None:
        self._engine = engine
        self._settings = settings
        self._notifier = notifier
        self._http_client_factory = http_client_factory or self._default_client
        self._clock = clock
        self._rng = rng or random.Random()
        self._initial_delay_seconds = max(0.0, initial_delay_seconds)
        self._poll_min_seconds = max(60.0, poll_min_seconds)
        self._poll_max_seconds = max(self._poll_min_seconds, poll_max_seconds)
        self._manual_cooldown_seconds = max(0.0, manual_cooldown_seconds)

        self._manifest_url: str | None = (
            None if settings.desktop_mode else validate_https_url(settings.update_manifest_url)
        )
        self._auto_check_enabled: bool = bool(settings.update_check_enabled)
        self._ignored_version: str | None = None
        self._bark_notify_enabled: bool = False
        self._in_memory_claims: set[tuple[str, str]] = set()

        self._status: str = "idle"
        self._last_checked_at: datetime | None = None
        self._last_manual_at: datetime | None = None
        self._etag: str | None = None
        self._latest_release: dict[str, Any] | None = None
        self._error_message: str | None = None

        self._lock = asyncio.Lock()
        self._settings_lock = threading.RLock()
        self._task: asyncio.Task | None = None
        self._stopping = False

    @staticmethod
    def _default_client() -> httpx.AsyncClient:
        return httpx.AsyncClient(
            follow_redirects=False,
            timeout=httpx.Timeout(HTTP_TIMEOUT_SECONDS),
        )

    @property
    def configured(self) -> bool:
        return self._manifest_url is not None and not self._settings.desktop_mode

    def load_persisted_settings(self) -> None:
        if self._engine is None:
            return
        try:
            with self._settings_lock, Session(self._engine) as session:
                auto_row = session.get(AppSetting, UPDATE_AUTO_CHECK_SETTING_KEY)
                if auto_row is not None:
                    self._auto_check_enabled = auto_row.value.strip().lower() in ("1", "true", "yes", "on")
                ignored_row = session.get(AppSetting, UPDATE_IGNORED_VERSION_SETTING_KEY)
                if ignored_row is not None:
                    cleaned = ignored_row.value.strip().lstrip("vV")
                    self._ignored_version = cleaned or None
                bark_row = session.get(AppSetting, UPDATE_BARK_NOTIFY_SETTING_KEY)
                if bark_row is not None:
                    self._bark_notify_enabled = bark_row.value.strip().lower() in (
                        "1",
                        "true",
                        "yes",
                        "on",
                    )
        except Exception as exc:  # noqa: BLE001
            logger.warning("读取更新检查配置失败：%s", exc)

    def update_settings(
        self,
        *,
        auto_check_enabled: bool | None = None,
        ignored_version: str | None = None,
        clear_ignored_version: bool = False,
        bark_notify_on_update_enabled: bool | None = None,
    ) -> dict[str, Any]:
        with self._settings_lock:
            if auto_check_enabled is not None:
                self._auto_check_enabled = bool(auto_check_enabled)
            if clear_ignored_version:
                self._ignored_version = None
            elif ignored_version is not None:
                cleaned = ignored_version.strip().lstrip("vV")
                self._ignored_version = cleaned or None
            if bark_notify_on_update_enabled is not None:
                self._bark_notify_enabled = bool(bark_notify_on_update_enabled)

            if self._engine is not None:
                now = self._clock().replace(tzinfo=None)
                with Session(self._engine) as session:
                    if auto_check_enabled is not None:
                        row = session.get(AppSetting, UPDATE_AUTO_CHECK_SETTING_KEY)
                        val = "true" if self._auto_check_enabled else "false"
                        if row is None:
                            session.add(AppSetting(key=UPDATE_AUTO_CHECK_SETTING_KEY, value=val, updated_at=now))
                        else:
                            row.value = val
                            row.updated_at = now
                    if clear_ignored_version or ignored_version is not None:
                        row = session.get(AppSetting, UPDATE_IGNORED_VERSION_SETTING_KEY)
                        val = self._ignored_version or ""
                        if row is None:
                            session.add(AppSetting(key=UPDATE_IGNORED_VERSION_SETTING_KEY, value=val, updated_at=now))
                        else:
                            row.value = val
                            row.updated_at = now
                    if bark_notify_on_update_enabled is not None:
                        row = session.get(AppSetting, UPDATE_BARK_NOTIFY_SETTING_KEY)
                        val = "true" if self._bark_notify_enabled else "false"
                        if row is None:
                            session.add(
                                AppSetting(key=UPDATE_BARK_NOTIFY_SETTING_KEY, value=val, updated_at=now)
                            )
                        else:
                            row.value = val
                            row.updated_at = now
                    session.commit()

        return self.snapshot()

    def _is_update_available(self) -> bool:
        if not self._latest_release:
            return False
        cmp_result = compare_semver(self._latest_release["versionName"], self._settings.version)
        return cmp_result is not None and cmp_result > 0

    def snapshot(self, *, active_tasks_count: int = 0) -> dict[str, Any]:
        if self._engine is not None:
            self.load_persisted_settings()
        update_available = self._is_update_available()
        bark_configured = bool(self._notifier is not None and self._notifier.enabled)
        return {
            "currentVersion": self._settings.version,
            "deployFlavor": _normalize_deploy_flavor(self._settings),
            "configuredImage": (self._settings.configured_image or "").strip() or None,
            "configured": self.configured,
            "autoCheckEnabled": self._auto_check_enabled,
            "ignoredVersion": self._ignored_version,
            "barkConfigured": bark_configured,
            "barkNotifyOnUpdateEnabled": self._bark_notify_enabled,
            "status": self._status,
            "lastCheckedAt": _format_utc_iso(self._last_checked_at),
            "updateAvailable": update_available,
            "latestRelease": self._latest_release,
            "activeTasksCount": int(active_tasks_count),
            "errorMessage": self._error_message,
        }

    def _is_bark_eligible_live_locked(self, version: str, session: Session | None = None) -> bool:
        if session is not None:
            bark_row = session.get(AppSetting, UPDATE_BARK_NOTIFY_SETTING_KEY)
            if bark_row is not None:
                self._bark_notify_enabled = bark_row.value.strip().lower() in (
                    "1",
                    "true",
                    "yes",
                    "on",
                )
            ignored_row = session.get(AppSetting, UPDATE_IGNORED_VERSION_SETTING_KEY)
            if ignored_row is not None:
                cleaned = ignored_row.value.strip().lstrip("vV")
                self._ignored_version = cleaned or None
        if not self._bark_notify_enabled:
            return False
        if self._ignored_version and version == self._ignored_version:
            return False
        return bool(self._notifier is not None and self._notifier.enabled)

    def _release_claim_if_aborted_before_send(self, channel: str, version: str) -> None:
        with self._settings_lock:
            if self._engine is None:
                self._in_memory_claims.discard((channel, version))
                return
            try:
                with Session(self._engine) as session:
                    row = session.get(UpdateNotificationClaim, (channel, version))
                    if row is not None:
                        session.delete(row)
                        session.commit()
            except Exception as exc:  # noqa: BLE001
                logger.warning("回滚未发出的发版认领记录失败：%s", exc)

    def _try_claim_notification(self, channel: str, version: str) -> bool:
        key = (channel, version)
        with self._settings_lock:
            if self._engine is None:
                if not self._is_bark_eligible_live_locked(version):
                    return False
                if key in self._in_memory_claims:
                    return False
                self._in_memory_claims.add(key)
                return True

            now = self._clock().replace(tzinfo=None)
            try:
                with Session(self._engine) as session:
                    # 在同一数据库事务内复核持久化开关与忽略版本后再认领，消除多进程/热切换竞态。
                    if not self._is_bark_eligible_live_locked(version, session=session):
                        return False
                    session.add(
                        UpdateNotificationClaim(
                            channel=channel,
                            version=version,
                            claimed_at=now,
                        )
                    )
                    session.commit()
                return True
            except IntegrityError:
                return False
            except Exception as exc:  # noqa: BLE001
                logger.warning("写入发版通知认领记录失败，已保守跳过推送：%s", exc)
                return False

    @staticmethod
    def _format_bark_release_body(flavor: str, release: dict[str, Any]) -> str:
        flavor_label = {
            "docker-official": "Docker 官方预构建实例",
            "docker-custom": "Docker 自建实例",
            "self-hosted": "Web 自托管实例",
        }.get(flavor, "服务端实例")
        raw_notes = str(release.get("changelog") or "").strip()
        lines = [line.strip().lstrip("-•* ").strip() for line in raw_notes.splitlines() if line.strip()]
        summary = "；".join(lines[:2])[:180]
        parts = [f"运行端：{flavor_label}"]
        if summary:
            parts.append(f"更新要点：{summary}")
        parts.append(f"查看与升级：{OFFICIAL_WEBSITE_URL}")
        return "\n".join(parts)

    async def _maybe_notify_bark_release(self, *, manual: bool) -> None:
        if manual or self._settings.desktop_mode:
            return
        if self._notifier is None or not self._notifier.enabled:
            return
        if not self._is_update_available() or not self._latest_release:
            return

        version = str(self._latest_release.get("versionName") or "").strip().lstrip("vV")
        if not version:
            return

        # 原子复核持久化开关 + 认领；若推送已发出但网络结果未知仍保留认领，宁可少推 1 条绝不重复轰炸。
        if not self._try_claim_notification("bark", version):
            return

        # 派发前最后一次同步复核：若管理员在认领后、发出前关闭了提醒或忽略了该版本，则取消发出并释放认领。
        with self._settings_lock:
            still_allowed = False
            if self._engine is not None:
                try:
                    with Session(self._engine) as session:
                        still_allowed = self._is_bark_eligible_live_locked(version, session=session)
                except Exception:  # noqa: BLE001
                    still_allowed = False
            else:
                still_allowed = self._is_bark_eligible_live_locked(version)

        if not still_allowed:
            self._release_claim_if_aborted_before_send("bark", version)
            return

        title = f"焰之契约者发现新版本 v{version}"
        body = self._format_bark_release_body(
            _normalize_deploy_flavor(self._settings),
            self._latest_release,
        )
        try:
            await self._notifier.send(title, body, level="passive")
        except Exception as exc:  # noqa: BLE001
            logger.warning("发送新版本 Bark 提醒失败（已保留去重认领）：%s", type(exc).__name__)

    async def check_now(
        self,
        *,
        manual: bool = False,
        active_tasks_count: int = 0,
    ) -> dict[str, Any]:
        if not self.configured or self._manifest_url is None:
            return self.snapshot(active_tasks_count=active_tasks_count)

        now = self._clock()
        if manual and self._last_manual_at is not None and self._manual_cooldown_seconds > 0:
            elapsed = (now - self._last_manual_at).total_seconds()
            if 0 <= elapsed < self._manual_cooldown_seconds:
                return self.snapshot(active_tasks_count=active_tasks_count)

        async with self._lock:
            if self._engine is not None:
                self.load_persisted_settings()
            now = self._clock()
            if manual:
                self._last_manual_at = now
            elif not self._auto_check_enabled:
                return self.snapshot(active_tasks_count=active_tasks_count)

            headers: dict[str, str] = {
                "Accept": "application/json",
                "Cache-Control": "no-cache",
            }
            if self._etag and self._latest_release is not None:
                headers["If-None-Match"] = self._etag

            try:
                async with self._http_client_factory() as client:
                    current_url = self._manifest_url
                    origin_host = urlsplit(current_url).hostname
                    for hop in range(MAX_REDIRECT_HOPS + 1):
                        hop_headers = dict(headers)
                        if urlsplit(current_url).hostname != origin_host:
                            hop_headers.pop("If-None-Match", None)
                        async with client.stream(
                            "GET",
                            current_url,
                            headers=hop_headers,
                            follow_redirects=False,
                        ) as response:
                            if response.status_code in (301, 302, 303, 307, 308):
                                if hop >= MAX_REDIRECT_HOPS:
                                    raise ValueError("更新源重定向次数超过安全上限，已拦截")
                                location = response.headers.get("location")
                                if not location:
                                    raise ValueError("更新源重定向缺少目标地址")
                                next_url = urljoin(current_url, location.strip())
                                validated_next = validate_https_url(next_url)
                                if validated_next is None:
                                    raise ValueError("更新源链接被重定向至非 HTTPS 或受限地址，已拦截")
                                current_url = validated_next
                                continue

                            if response.url.scheme != "https":
                                raise ValueError("更新源链接被重定向至非 HTTPS 地址，已拦截")

                            if response.status_code == 304 and self._latest_release is not None:
                                self._last_checked_at = self._clock()
                                self._error_message = None
                                self._status = (
                                    "update_available" if self._is_update_available() else "up_to_date"
                                )
                                await self._maybe_notify_bark_release(manual=manual)
                                return self.snapshot(active_tasks_count=active_tasks_count)

                            if response.status_code != 200:
                                raise ValueError(f"更新服务响应异常（HTTP {response.status_code}）")

                            content_len_raw = response.headers.get("content-length")
                            if (
                                content_len_raw
                                and content_len_raw.isdigit()
                                and int(content_len_raw) > MAX_MANIFEST_BYTES
                            ):
                                raise ValueError("更新清单体积超过安全上限（256 KB）")

                            chunks: list[bytes] = []
                            total_bytes = 0
                            async for chunk in response.aiter_bytes():
                                total_bytes += len(chunk)
                                if total_bytes > MAX_MANIFEST_BYTES:
                                    raise ValueError("更新清单体积超过安全上限（256 KB）")
                                chunks.append(chunk)

                            raw_text = b"".join(chunks).decode("utf-8")
                            parsed = parse_docker_manifest(raw_text)
                            etag = response.headers.get("etag")
                            if etag:
                                self._etag = etag.strip()
                            self._latest_release = parsed
                            self._last_checked_at = self._clock()
                            self._error_message = None
                            self._status = (
                                "update_available" if self._is_update_available() else "up_to_date"
                            )
                            await self._maybe_notify_bark_release(manual=manual)
                            break
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # noqa: BLE001
                logger.warning("检查版本更新失败：%s", exc)
                if manual or self._latest_release is None:
                    self._status = "error"
                    self._error_message = str(exc) or "检查更新失败，请稍后重试"

        return self.snapshot(active_tasks_count=active_tasks_count)

    async def _loop(self) -> None:
        try:
            if self._initial_delay_seconds > 0:
                await asyncio.sleep(self._initial_delay_seconds)
            while not self._stopping:
                if self.configured and self._auto_check_enabled:
                    await self.check_now(manual=False)
                delay = self._rng.uniform(self._poll_min_seconds, self._poll_max_seconds)
                await asyncio.sleep(delay)
        except asyncio.CancelledError:
            return

    def start(self) -> None:
        self.load_persisted_settings()
        if not self.configured:
            return
        if self._task is not None and not self._task.done():
            return
        self._stopping = False
        self._task = asyncio.create_task(self._loop())

    async def stop(self) -> None:
        self._stopping = True
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except (asyncio.CancelledError, Exception):
                pass
            self._task = None
