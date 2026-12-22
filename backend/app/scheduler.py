"""M4/M9 调度器：按账号发送窗口自动触发真实发送，并定期同步会话状态。

发送部分只负责「哪个账号今天何时发 + 账号级租约/互斥/恢复」，具体每个好友的发送仍走
BrowserManager.run_send（SendJob 幂等键兜底、终态确认已实机验证）。会话状态同步复用
后台扫描任务，只回写已在列表中的好友/群聊官方快照，不导入新对象、不发送消息。

设计约定（对齐 docs/TECHNICAL_DESIGN 5.2）：
- 账号级随机取时：一账号在其 send_window 内取一个时刻，到点批量发该账号所有启用好友；
- 账号级租约：pending→leased 用条件更新原子抢占，天然保证同账号并发=1；
- 崩溃恢复：租约过期且已进入 leased/sending 的计划转 unknown_requires_review（不自动重发）；
  pending（尚未开始）可重排；
- 失败重试：failed 在当天窗口内有限次退避重试。

所有时间以 UTC 存储；窗口换算按 account.timezone。
"""

from __future__ import annotations

import asyncio
import inspect
import logging
import random
from collections.abc import Collection
from datetime import date, datetime, time, timedelta
from typing import Awaitable, Callable
from uuid import uuid4
from zoneinfo import ZoneInfo

from sqlalchemy import or_, update
from sqlmodel import Session, select

from .core.artifacts import collect_review_artifact_refs, prune_old_artifacts
from .core.config import (
    AUTO_SCAN_INTERVAL_MAX_HOURS,
    AUTO_SCAN_INTERVAL_MIN_HOURS,
    Settings,
)
from .core.errors import describe_exception, discard_task_result
from .models import (
    Account,
    AccountStatus,
    AppSetting,
    AttemptStatus,
    ContractTarget,
    FailureClass,
    JobStatus,
    ScheduleStatus,
    ScanTask,
    SendAttempt,
    SendJob,
    SendSchedule,
    utc_now,
)
from .notifications import Notifier, NullNotifier, mask_bark_url, validate_bark_url
from .scan_reconciliation import collect_spark_deteriorations

logger = logging.getLogger(__name__)

# 账号级租约默认时长：调度点到触发发送的宽限，防另一 worker 误抢正在跑的账号
DEFAULT_LEASE_SECONDS = 5.0
# 触发后发给 run_send 的软超时（后台任务不管，仅用于租约判断），与 run_send 内部超时无关；
# 需容纳多好友 3–8 秒随机冷却、会话页重载复判及搜索定位耗时，并与 scan_timeout=600s 对齐。
DEFAULT_RUN_TIMEOUT = 600.0
# 会话状态同步默认每 24 小时一次；官方火花展示为天级状态，没必要高频访问会话列表。
DEFAULT_AUTO_SCAN_INTERVAL_HOURS = 24
# 诊断产物过期清理周期：每 24 小时巡检一次，解决容器长跑不重启导致过期截图堆积。
ARTIFACT_PRUNE_INTERVAL = timedelta(hours=24)
# 服务启动后给手动登录/发送留出缓冲，再启动首次自动扫描。
DEFAULT_AUTO_SCAN_INITIAL_DELAY = 60.0
# 自动扫描避开发送窗口开始前的缓冲区，避免两个后台浏览器流程抢同一账号。
DEFAULT_AUTO_SCAN_GUARD_MINUTES = 15
# 与手动登录/发送/扫描发生账号级互斥时，短暂延后而不是错过一整天。
DEFAULT_AUTO_SCAN_CONFLICT_RETRY_MINUTES = 5
# 自动同步单次登录判定未通过（未确认失效）后的冷却复判间隔（分钟）：
# 既不等满一个完整同步周期（如 24 小时），也不在 60 秒后的下一轮 tick 立刻撞同一次
# 骨架屏/网络抖动，避免 2 分钟瞬时抖动把容忍次数耗尽而把活会话误标 AUTH_EXPIRED。
DEFAULT_AUTO_SCAN_AUTH_RETRY_MINUTES = 10
# 失败重试退避基数（秒），指数退避：60s, 120s, ...
RETRY_BACKOFF_BASE = 60.0
RETRY_MAX_COUNT = 2
# 网络不可用时每轮延迟重试的基数（秒）
NETWORK_DEFERRAL_BACKOFF = 60.0
# 网络不可用最多连续延迟次数，超过则终态失败并通知
NETWORK_MAX_DEFERRALS = 5
# 窗口过期策略：skip=窗口已结束不再派发（防深夜打扰）；dispatch=到点即发（旧行为）
WINDOW_EXPIRY_POLICY_DEFAULT = "skip"
# 到点判定容差（秒）。事件循环的定时器可能比目标时刻早若干毫秒返回，若固定时刻正好
# 落在整分边界上，「到点那一刻」会被判成「还没到点」，整轮推迟整整一分钟才发。
# 留 1 秒容差：整分到期的计划即使提前几毫秒醒来也照发，最坏只是早发不到 1 秒。
DUE_TOLERANCE_SECONDS = 1.0
# 节拍对齐的余量（秒）：醒来时刻取「边界 + 余量」，确保真的跨过边界。
TICK_ALIGN_MARGIN_SECONDS = 0.02
# 固定发送时刻的宽限期（分钟）：固定时刻即窗口终点，没有宽限期就会在到点那一刻
# 被判「已过期」，导致固定时刻账号在 skip 策略下永远发不出去。
FIXED_TIME_GRACE_MINUTES_DEFAULT = 30
FIXED_TIME_GRACE_MINUTES_MIN = 0
FIXED_TIME_GRACE_MINUTES_MAX = 24 * 60
# 全局自动调度暂停状态的持久化键；值为 "1" 表示暂停，"0" 表示运行。
SCHEDULER_PAUSED_SETTING_KEY = "scheduler.paused"
SCHEDULER_AUTO_SCAN_INTERVAL_SETTING_KEY = "scheduler.auto_scan_interval_hours"
SCHEDULER_ALWAYS_SEND_SETTING_KEY = "scheduler.scheduled_always_send"
SCHEDULER_SKIP_OFFICIAL_LIT_SETTING_KEY = "scheduler.skip_official_lit_today"
SCHEDULER_FIXED_GRACE_SETTING_KEY = "scheduler.fixed_time_grace_minutes"
NOTIFICATIONS_BARK_URL_SETTING_KEY = "notifications.bark_url"
BARK_ALERTS_SETTING_KEY = "notifications.bark_alerts_enabled"

_RECOVERABLE = (ScheduleStatus.PENDING, ScheduleStatus.FAILED)
_ACTIVE_SCHEDULES = (ScheduleStatus.LEASED, ScheduleStatus.SENDING)
_ACTIVE_JOBS = (JobStatus.LEASED, JobStatus.OPENING_CHAT, JobStatus.SENDING, JobStatus.CONFIRMING)

# 视为「已办妥」的发送终态：succeeded 与 duplicate_succeeded（今日已发，幂等命中）。
_SEND_OK_STATUSES = frozenset({"succeeded", "duplicate_succeeded"})
# 通知文案里最多列几个好友名，避免一条推送被长名单撑爆。
_NOTIFY_NAME_LIMIT = 5


def summarize_send_results(results: list[dict] | None) -> tuple[int, list[str], list[str]]:
    """汇总发送明细为 (成功数, 跳过的好友名, 未成功的好友名)。

    skipped 归入「跳过」而非「未成功」：它表示今日已发送，属正常幂等结果，
    和真正需要人工介入的 not_found/ambiguous/unknown_requires_review 是两回事。
    """
    ok = 0
    skipped: list[str] = []
    failed: list[str] = []
    for item in results or []:
        name = item.get("target") or "?"
        status = item.get("status")
        if status in _SEND_OK_STATUSES:
            ok += 1
        elif status == "skipped":
            skipped.append(name)
        else:
            failed.append(name)
    return ok, skipped, failed


def format_name_list(names: list[str]) -> str:
    """把好友名单压成一行；超出上限时补「等 N 人」，别让推送被名单淹没。"""
    if not names:
        return ""
    head = "、".join(names[:_NOTIFY_NAME_LIMIT])
    if len(names) > _NOTIFY_NAME_LIMIT:
        return f"{head} 等 {len(names)} 人"
    return head


class Scheduler:
    """进程内异步调度器。

    server 启动时创建并 `start()`；`stop()` 时取消所有进行中的后台发送任务并关闭浏览器。
    """

    def __init__(
        self,
        engine,
        settings: Settings,
        send_account: Callable[[str], Awaitable[dict]] | None = None,
        *,
        send_targets: Callable[[str, list[str]], Awaitable[dict]] | None = None,
        scan_account: Callable[[str], Awaitable[dict]] | None = None,
        active_send_accounts: Callable[[], Collection[str]] | None = None,
        auto_scan_interval_hours: int = DEFAULT_AUTO_SCAN_INTERVAL_HOURS,
        auto_scan_initial_delay: float = DEFAULT_AUTO_SCAN_INITIAL_DELAY,
        auto_scan_guard_minutes: int = DEFAULT_AUTO_SCAN_GUARD_MINUTES,
        auto_scan_auth_retry_minutes: int = DEFAULT_AUTO_SCAN_AUTH_RETRY_MINUTES,
        auto_scan_timeout: float = 900.0,
        max_concurrent_auto_scans: int = 1,
        notifier: "Notifier | None" = None,
        loop_interval: float = 60.0,
        lease_seconds: float = DEFAULT_LEASE_SECONDS,
        run_timeout: float = DEFAULT_RUN_TIMEOUT,
        retry_max_count: int = RETRY_MAX_COUNT,
        retry_backoff_base: float = RETRY_BACKOFF_BASE,
        network_max_deferrals: int = NETWORK_MAX_DEFERRALS,
        network_deferral_backoff: float = NETWORK_DEFERRAL_BACKOFF,
        window_expiry_policy: str = WINDOW_EXPIRY_POLICY_DEFAULT,
        notify_on_success: bool = True,
        failure_streak_limit: int = 3,
        scheduled_always_send: bool = False,
        scheduled_skip_official_lit_today: bool = False,
        fixed_time_grace_minutes: int = FIXED_TIME_GRACE_MINUTES_DEFAULT,
        max_concurrent_sends: int = 1,
        rng: random.Random | None = None,
        sleep=asyncio.sleep,
        clock: Callable[[], datetime] | None = None,
    ):
        self._engine = engine
        self._settings = settings
        self._send_account = send_account
        self._send_targets = send_targets
        self._scan_account = scan_account
        self._active_send_accounts = active_send_accounts
        self._auto_scan_interval_hours = min(
            AUTO_SCAN_INTERVAL_MAX_HOURS,
            max(AUTO_SCAN_INTERVAL_MIN_HOURS, int(auto_scan_interval_hours)),
        )
        self._auto_scan_initial_delay = max(0.0, float(auto_scan_initial_delay))
        self._auto_scan_guard_minutes = max(0, int(auto_scan_guard_minutes))
        self._auto_scan_auth_retry_minutes = max(1, int(auto_scan_auth_retry_minutes))
        self._max_concurrent_auto_scans = max(1, int(max_concurrent_auto_scans))
        self._notifier = notifier or NullNotifier()
        self._bark_alerts_enabled = True
        raw_env_bark = (
            getattr(settings, "bark_url", None)
            or getattr(self._notifier, "base_url", None)
        )
        self._env_bark_url: str | None = (
            raw_env_bark.strip() if isinstance(raw_env_bark, str) and raw_env_bark.strip() else None
        )
        self._bark_source: str = "env" if self._env_bark_url else "none"
        self._effective_bark_url: str | None = self._env_bark_url
        self._loop_interval = loop_interval
        self._lease_seconds = lease_seconds
        self._run_timeout = run_timeout
        self._lease_owner = f"scheduler:{uuid4().hex}"
        self._heartbeat_interval = min(30.0, max(0.01, self._run_timeout / 3))
        self._active_lease_seconds = max(self._lease_seconds, self._heartbeat_interval * 3)
        self._retry_max_count = retry_max_count
        self._retry_backoff_base = retry_backoff_base
        self._network_max_deferrals = network_max_deferrals
        self._network_deferral_backoff = network_deferral_backoff
        self._window_expiry_policy = window_expiry_policy
        self._notify_on_success = notify_on_success
        self._failure_streak_limit = failure_streak_limit
        self._scheduled_always_send = scheduled_always_send
        self._scheduled_skip_official_lit_today = scheduled_skip_official_lit_today
        self._fixed_time_grace_minutes = max(0, int(fixed_time_grace_minutes))
        # 准点与批量共享全局发送并发名额；同账号一次只运行一批。
        self._max_concurrent_sends = max(1, int(max_concurrent_sends))
        self._rng = rng or random.Random()
        self._sleep = sleep
        self._clock = clock or utc_now
        self._due_tolerance = timedelta(seconds=DUE_TOLERANCE_SECONDS)
        self._running: set[str] = set()  # 当前正在发送的 account_id（进程内防并发的第二道闸）
        self._paused = False
        self._task: asyncio.Task | None = None
        self._wake = asyncio.Event()
        self._send_tasks: set[asyncio.Task] = set()
        self._auto_scan_tasks: set[asyncio.Task] = set()
        self._auto_scan_running: set[str] = set()
        # 自动同步的兜底预算：回调一旦挂住，_auto_scan_running 会永久占住该账号，
        # 之后每轮都被自己的上一轮挡住；宁可放弃这次同步，也要把名额放回去。
        self._auto_scan_timeout = max(60.0, float(auto_scan_timeout))
        self._auto_scan_next_attempt_at: dict[str, datetime] = {}
        self._auto_scan_not_before: datetime | None = None
        self._last_artifact_prune_at: datetime | None = None
        self._stopping = False
        self._maintenance_controller = None
        # 重试次数持久化在 SendSchedule；短暂退避时间只在本进程使用。
        self._next_attempt_at: dict[str, datetime] = {}
        self._network_deferrals: dict[str, int] = {}
        self._next_target_attempt_at: dict[tuple[str, str], datetime] = {}
        # 好友级准点失败推送去重：(account_id, target_ids, 业务日)。派发每 tick 重试，
        # 条件一直不解除时会重复撞同一堵墙，非要把手机刷成通知墙没有意义。
        self._target_failure_notices: set[tuple[str, str, date]] = set()
        # 好友级准点因「今日抖音已亮火花」跳过后的当日记忆：(account_id, target_id, business_date)，
        # 防止开启跳过开关后同一好友在宽限期内每 60 秒被重复派发并反复启动浏览器预检。
        self._official_lit_skipped_today: set[tuple[str, str, date]] = set()

    def attach_maintenance_controller(self, controller) -> None:
        self._maintenance_controller = controller

    def _is_maintenance_draining(self) -> bool:
        controller = self._maintenance_controller
        return bool(controller is not None and controller.is_draining)

    def active_tasks_count(self) -> int:
        active_send = sum(1 for t in self._send_tasks if not t.done())
        active_scan = sum(1 for t in self._auto_scan_tasks if not t.done())
        return max(active_send, len(self._running)) + max(active_scan, len(self._auto_scan_running))

    @property
    def enabled(self) -> bool:
        return self._task is not None and not self._task.done()

    @property
    def paused(self) -> bool:
        return self._paused

    @property
    def running_accounts(self) -> set[str]:
        return set(self._running)

    @property
    def auto_scan_interval_hours(self) -> int:
        return self._auto_scan_interval_hours

    @property
    def auto_scan_running_accounts(self) -> set[str]:
        return set(self._auto_scan_running)

    @property
    def scheduled_always_send(self) -> bool:
        return self._scheduled_always_send

    @property
    def scheduled_skip_official_lit_today(self) -> bool:
        return self._scheduled_skip_official_lit_today

    @property
    def fixed_time_grace_minutes(self) -> int:
        return self._fixed_time_grace_minutes

    @property
    def notifier_enabled(self) -> bool:
        return bool(getattr(self._notifier, "enabled", False))

    @property
    def bark_masked_url(self) -> str | None:
        return mask_bark_url(self._effective_bark_url)

    @property
    def bark_source(self) -> str:
        return self._bark_source

    @property
    def bark_alerts_enabled(self) -> bool:
        return self._bark_alerts_enabled

    def _apply_bark_alerts(self, enabled: bool) -> None:
        self._bark_alerts_enabled = enabled
        if hasattr(self._notifier, "alerts_enabled"):
            self._notifier.alerts_enabled = enabled

    def update_bark_alerts(self, enabled: bool) -> None:
        with Session(self._engine) as session:
            session.merge(AppSetting(key=BARK_ALERTS_SETTING_KEY, value="1" if enabled else "0"))
            session.commit()
        self._apply_bark_alerts(enabled)

    def _apply_bark_url(self, effective_url: str | None, source: str) -> None:
        self._effective_bark_url = effective_url
        self._bark_source = source
        setter = getattr(self._notifier, "set_base_url", None)
        if callable(setter):
            setter(effective_url)
        elif hasattr(self._notifier, "base_url"):
            setattr(self._notifier, "base_url", effective_url)

    def update_bark_url(self, raw_url: str | None) -> None:
        """持久化或清除页面配置的 Bark 推送地址，并立即热更新进程内共享通知器。"""
        cleaned_raw = (raw_url or "").strip()
        if not cleaned_raw:
            with Session(self._engine) as session:
                setting = session.get(AppSetting, NOTIFICATIONS_BARK_URL_SETTING_KEY)
                if setting is not None:
                    session.delete(setting)
                    session.commit()
            if self._env_bark_url:
                self._apply_bark_url(self._env_bark_url, "env")
            else:
                self._apply_bark_url(None, "none")
            return

        validated = validate_bark_url(cleaned_raw)
        with Session(self._engine) as session:
            setting = session.get(AppSetting, NOTIFICATIONS_BARK_URL_SETTING_KEY)
            if setting is None:
                setting = AppSetting(
                    key=NOTIFICATIONS_BARK_URL_SETTING_KEY,
                    value=validated,
                )
            else:
                setting.value = validated
                setting.updated_at = utc_now()
            session.add(setting)
            session.commit()
        self._apply_bark_url(validated, "settings")

    async def send_test_notification(self) -> tuple[bool, str]:
        """触发一条连通性测试推送，返回 (ok, 脱敏说明)。"""
        title = "Flame Contractor 连通性测试"
        content = "Bark 推送通道正常。" + (
            "登录异常、待复核与好友火花告急将推送至此设备。"
            if self.bark_alerts_enabled else "异常与待复核提醒当前已关闭。"
        )
        probe = getattr(self._notifier, "probe", None)
        if callable(probe):
            return await probe(title, content, "active")
        if not self.notifier_enabled:
            return False, "尚未配置 FLAME_BARK_URL（请在 .env 中设置后重启服务）"
        ok = await self._notifier.send(title, content, "active")
        return (
            (True, "测试推送已送达 Bark 服务，请检查手机通知")
            if ok
            else (False, "测试推送未成功，请检查服务端日志与网络连通性")
        )

    def load_persisted_state(self) -> None:
        """从数据库恢复全局调度开关、会话同步周期与「到点重发」开关。"""
        with Session(self._engine) as session:
            paused_setting = session.get(AppSetting, SCHEDULER_PAUSED_SETTING_KEY)
            self._paused = paused_setting is not None and paused_setting.value == "1"
            interval_setting = session.get(
                AppSetting,
                SCHEDULER_AUTO_SCAN_INTERVAL_SETTING_KEY,
            )
            if interval_setting is not None:
                try:
                    persisted_interval = int(interval_setting.value)
                except (TypeError, ValueError):
                    persisted_interval = None
                if (
                    persisted_interval is not None
                    and AUTO_SCAN_INTERVAL_MIN_HOURS
                    <= persisted_interval
                    <= AUTO_SCAN_INTERVAL_MAX_HOURS
                ):
                    self._auto_scan_interval_hours = persisted_interval
            always_send_setting = session.get(
                AppSetting,
                SCHEDULER_ALWAYS_SEND_SETTING_KEY,
            )
            if always_send_setting is not None:
                self._scheduled_always_send = always_send_setting.value == "1"
            skip_official_lit_setting = session.get(
                AppSetting,
                SCHEDULER_SKIP_OFFICIAL_LIT_SETTING_KEY,
            )
            if skip_official_lit_setting is not None:
                self._scheduled_skip_official_lit_today = (
                    skip_official_lit_setting.value == "1"
                )
            grace_setting = session.get(
                AppSetting,
                SCHEDULER_FIXED_GRACE_SETTING_KEY,
            )
            if grace_setting is not None:
                try:
                    persisted_grace = int(grace_setting.value)
                except (TypeError, ValueError):
                    persisted_grace = None
                if persisted_grace is not None and (
                    FIXED_TIME_GRACE_MINUTES_MIN
                    <= persisted_grace
                    <= FIXED_TIME_GRACE_MINUTES_MAX
                ):
                    self._fixed_time_grace_minutes = persisted_grace
            alerts = session.get(AppSetting, BARK_ALERTS_SETTING_KEY)
            self._apply_bark_alerts(alerts is None or alerts.value != "0")
            bark_setting = session.get(
                AppSetting,
                NOTIFICATIONS_BARK_URL_SETTING_KEY,
            )
            if bark_setting is not None and bark_setting.value.strip():
                try:
                    persisted_bark = validate_bark_url(bark_setting.value)
                except ValueError:
                    persisted_bark = None
                if persisted_bark is not None:
                    self._apply_bark_url(persisted_bark, "settings")
                elif self._env_bark_url:
                    self._apply_bark_url(self._env_bark_url, "env")
                else:
                    self._apply_bark_url(None, "none")
            elif self._env_bark_url:
                self._apply_bark_url(self._env_bark_url, "env")
            else:
                self._apply_bark_url(None, "none")

    def _persist_paused(self, paused: bool) -> None:
        with Session(self._engine) as session:
            setting = session.get(AppSetting, SCHEDULER_PAUSED_SETTING_KEY)
            if setting is None:
                setting = AppSetting(
                    key=SCHEDULER_PAUSED_SETTING_KEY,
                    value="1" if paused else "0",
                )
            else:
                setting.value = "1" if paused else "0"
                setting.updated_at = utc_now()
            session.add(setting)
            session.commit()

    def _persist_auto_scan_interval(self, hours: int) -> None:
        with Session(self._engine) as session:
            setting = session.get(AppSetting, SCHEDULER_AUTO_SCAN_INTERVAL_SETTING_KEY)
            if setting is None:
                setting = AppSetting(
                    key=SCHEDULER_AUTO_SCAN_INTERVAL_SETTING_KEY,
                    value=str(hours),
                )
            else:
                setting.value = str(hours)
                setting.updated_at = utc_now()
            session.add(setting)
            session.commit()

    def update_auto_scan_interval(self, hours: int) -> None:
        """持久化自动同步周期；下一次调度按新周期重新计算。"""
        if isinstance(hours, bool) or not (
            AUTO_SCAN_INTERVAL_MIN_HOURS <= hours <= AUTO_SCAN_INTERVAL_MAX_HOURS
        ):
            raise ValueError(
                f"自动同步周期必须在 {AUTO_SCAN_INTERVAL_MIN_HOURS} 到 "
                f"{AUTO_SCAN_INTERVAL_MAX_HOURS} 小时之间"
            )
        # 先写库再切换内存值，避免持久化失败时运行态与重启后的配置不一致。
        self._persist_auto_scan_interval(hours)
        self._auto_scan_interval_hours = hours
        # 互斥冲突的短暂退避属于旧周期，设置变更后让数据库扫描时间重新决定下一次触发。
        self._auto_scan_next_attempt_at.clear()

    def _persist_scheduled_always_send(self, enabled: bool) -> None:
        with Session(self._engine) as session:
            setting = session.get(AppSetting, SCHEDULER_ALWAYS_SEND_SETTING_KEY)
            if setting is None:
                setting = AppSetting(
                    key=SCHEDULER_ALWAYS_SEND_SETTING_KEY,
                    value="1" if enabled else "0",
                )
            else:
                setting.value = "1" if enabled else "0"
                setting.updated_at = utc_now()
            session.add(setting)
            session.commit()

    def update_scheduled_always_send(self, enabled: bool) -> None:
        """持久化「到点重发」开关；下一次 tick 即按新值派发。"""
        # 先写库再切换内存值，避免持久化失败时运行态与重启后的配置不一致。
        self._persist_scheduled_always_send(enabled)
        self._scheduled_always_send = bool(enabled)

    def _persist_scheduled_skip_official_lit_today(self, enabled: bool) -> None:
        with Session(self._engine) as session:
            setting = session.get(AppSetting, SCHEDULER_SKIP_OFFICIAL_LIT_SETTING_KEY)
            if setting is None:
                setting = AppSetting(
                    key=SCHEDULER_SKIP_OFFICIAL_LIT_SETTING_KEY,
                    value="1" if enabled else "0",
                )
            else:
                setting.value = "1" if enabled else "0"
                setting.updated_at = utc_now()
            session.add(setting)
            session.commit()

    def update_scheduled_skip_official_lit_today(self, enabled: bool) -> None:
        """持久化「定时跳过今日抖音已亮火花」可选开关（默认关闭）。"""
        self._persist_scheduled_skip_official_lit_today(enabled)
        self._scheduled_skip_official_lit_today = bool(enabled)
        if not self._scheduled_skip_official_lit_today:
            self._official_lit_skipped_today.clear()

    def update_fixed_time_grace_minutes(self, minutes: int) -> None:
        """持久化固定时刻宽限期（分钟）；下一次 tick 即按新值判断「是否已错过」。"""
        if isinstance(minutes, bool) or not (
            FIXED_TIME_GRACE_MINUTES_MIN <= minutes <= FIXED_TIME_GRACE_MINUTES_MAX
        ):
            raise ValueError(
                f"固定时刻宽限期必须在 {FIXED_TIME_GRACE_MINUTES_MIN} 到 "
                f"{FIXED_TIME_GRACE_MINUTES_MAX} 分钟之间"
            )
        with Session(self._engine) as session:
            setting = session.get(AppSetting, SCHEDULER_FIXED_GRACE_SETTING_KEY)
            if setting is None:
                setting = AppSetting(
                    key=SCHEDULER_FIXED_GRACE_SETTING_KEY,
                    value=str(minutes),
                )
            else:
                setting.value = str(minutes)
                setting.updated_at = utc_now()
            session.add(setting)
            session.commit()
        self._fixed_time_grace_minutes = int(minutes)

    def pause(self) -> None:
        self._paused = True
        # 暂停失败时保持内存中的“暂停”状态，避免故障时继续自动发送。
        self._persist_paused(True)

    def resume(self) -> None:
        # 先写库，只有持久化成功后才恢复发送；失败时保持暂停以确保安全。
        self._persist_paused(False)
        self._paused = False

    # ---------------------------------------------------------------- 窗口换算

    @staticmethod
    def _parse_hhmm(value: str) -> time:
        hour, minute = value.split(":")
        return time(int(hour), int(minute))

    def _window_for(self, account: Account, business_date: date) -> tuple[datetime, datetime]:
        """返回该业务日的账号本地窗口；跨午夜时终点落在次日。"""
        tz = ZoneInfo(account.timezone)
        start = self._parse_hhmm(account.send_window_start)
        end = self._parse_hhmm(account.send_window_end)
        start_dt = datetime.combine(business_date, start, tzinfo=tz)
        end_dt = datetime.combine(business_date, end, tzinfo=tz)
        if end < start:  # 跨午夜窗口（如 22:00-02:00）：end 移到次日
            end_dt = end_dt + timedelta(days=1)
        return start_dt, end_dt

    def _pick_scheduled_at(self, account: Account, business_date: date) -> datetime:
        # 账号设置了精确发送时刻：不再窗口随机，固定在该时刻（按账号时区换算到 UTC）
        tz = ZoneInfo(account.timezone)
        if account.send_time_hhmm:
            chosen = datetime.combine(
                business_date,
                self._parse_hhmm(account.send_time_hhmm),
                tzinfo=tz,
            )
            return chosen.astimezone(ZoneInfo("UTC"))
        start_dt, end_dt = self._window_for(account, business_date)
        if end_dt <= start_dt:
            return start_dt
        chosen = start_dt + timedelta(
            seconds=self._rng.uniform(0, (end_dt - start_dt).total_seconds())
        )
        return chosen.astimezone(ZoneInfo("UTC"))

    def _local_date(self, account: Account, now: datetime) -> date:
        return self._as_utc(now).astimezone(ZoneInfo(account.timezone)).date()

    @staticmethod
    def _as_utc(dt: datetime) -> datetime:
        return dt.replace(tzinfo=ZoneInfo("UTC")) if dt.tzinfo is None else dt.astimezone(ZoneInfo("UTC"))

    @staticmethod
    def _utc_naive(dt: datetime | None) -> datetime | None:
        """SQLite 读出的 datetime 为 naive；统一为 UTC-naive 以便与 aware 时钟比较。"""
        if dt is None:
            return None
        if dt.tzinfo is not None:
            return dt.astimezone(ZoneInfo("UTC")).replace(tzinfo=None)
        return dt

    # ---------------------------------------------------------------- 每日生成

    def generate_due_schedules(self, now: datetime | None = None) -> list[SendSchedule]:
        """为每个 enabled 账号幂等建当日计划（窗口内随机取时）。返回新建的计划。"""
        now = now or self._clock()
        created: list[SendSchedule] = []
        with Session(self._engine) as session:
            accounts = session.exec(
                select(Account).where(Account.enabled)
            ).all()
            for account in accounts:
                local_date = self._local_date(account, now)
                existing = session.exec(
                    select(SendSchedule).where(
                        SendSchedule.account_id == account.id,
                        SendSchedule.business_date == local_date,
                    )
                ).first()
                if existing is not None:
                    continue
                schedule = SendSchedule(
                    account_id=account.id,
                    business_date=local_date,
                    scheduled_at=self._pick_scheduled_at(account, local_date),
                    status=ScheduleStatus.PENDING,
                )
                session.add(schedule)
                created.append(schedule)
            try:
                session.commit()
            except Exception:  # 撞唯一约束：另一 worker 已建，忽略
                session.rollback()
                created = []
        return created

    # ---------------------------------------------------------------- 派发

    def _maybe_prune_artifacts(self, now: datetime) -> None:
        retention_days = getattr(self._settings, "artifact_retention_days", 0)
        if retention_days <= 0:
            return
        if (
            self._last_artifact_prune_at is not None
            and now < self._last_artifact_prune_at + ARTIFACT_PRUNE_INTERVAL
        ):
            return
        self._last_artifact_prune_at = now
        try:
            aware_now = now.replace(tzinfo=ZoneInfo("UTC")) if now.tzinfo is None else now
            with Session(self._engine) as session:
                protected_refs = collect_review_artifact_refs(session)
            prune_old_artifacts(
                self._settings.artifacts_dir,
                retention_days,
                now=aware_now,
                protected_refs=protected_refs,
            )
        except Exception as exc:  # noqa: BLE001 - 清理异常绝不能阻断调度循环
            logger.warning("定期清理过期诊断产物失败：%s", describe_exception(exc))

    async def tick(self, now: datetime | None = None) -> dict:
        """一轮调度：恢复游离计划 → 定期清理过期产物 → 生成当日 → 好友级准点先发 → 账号批量 → 自动扫描。"""
        now = self._utc_naive(now or self._clock())
        if self._paused or self._is_maintenance_draining():
            self._maybe_prune_artifacts(now)
            return {"dispatched": 0}
        recovered = self._recover_expired(now)
        self._maybe_prune_artifacts(now)
        for account_id in recovered:
            await self._notify(
                "自动发送中断",
                f"账号「{self._account_name(account_id)}」上一轮自动发送在执行中中断"
                "（多为进程重启或崩溃），结果未确认，已转待人工复核，不会自动重发。",
                "timeSensitive",
            )
        self.generate_due_schedules(now)

        # 好友级精确时刻先派发但不阻塞其他账号；同账号若有准点任务则在其结束后紧接着发账号批量。
        exact_target_tasks = await self._dispatch_due_targets(now)

        # 到点且可派发的计划（pending + failed 重试）
        with Session(self._engine) as session:
            due = session.exec(
                select(SendSchedule).where(
                    SendSchedule.status.in_(_RECOVERABLE)
                )
            ).all()

        dispatched = 0
        for schedule in due:
            if self._stopping or self._is_maintenance_draining():
                break
            if (
                schedule.status == ScheduleStatus.FAILED
                and schedule.attempt_count >= self._retry_max_count
            ):
                continue  # 重试已耗尽，保持持久终态
            next_at = self._next_attempt_at.get(schedule.id)
            if next_at is not None and now < next_at:
                continue  # 退避窗口内，未到下次尝试时间
            scheduled_at = self._utc_naive(schedule.scheduled_at)
            if scheduled_at is None or scheduled_at - now > self._due_tolerance:
                continue
            account = self._load_account(schedule.account_id)
            if account is None or not account.enabled:
                if self._try_lease(schedule.id, now):
                    self._finalize(schedule.id, ScheduleStatus.SKIPPED, "账号已停用或不存在")
                continue
            if not self._account_ready(account):
                # 账号状态不允许（未登录/失效/风控）：不派发，留待人工/后续轮次
                continue
            if self._window_expiry_policy == "skip" and self._window_expired(
                account, schedule.business_date, now
            ):
                if self._try_lease(schedule.id, now):
                    self._finalize(schedule.id, ScheduleStatus.SKIPPED, "窗口已结束，未派发")
                    self._clear_retry_state(schedule.id)
                    await self._notify(
                        "今日发送窗口已结束",
                        f"账号「{self._account_name(account.id)}」原定 {self._local_hhmm(account, scheduled_at)} "
                        "的自动发送未能在窗口内执行，已跳过（错过不深夜补发）；"
                        "如需补发请在控制台手动发送。",
                        "timeSensitive",
                    )
                continue
            wait_for_target = exact_target_tasks.get(schedule.account_id)
            if wait_for_target is None and (
                schedule.account_id in self._running
                or len(self._running) >= self._max_concurrent_sends
            ):
                continue
            if not self._try_lease(schedule.id, now):
                continue  # 已被另一 worker 抢走或正在跑
            dispatched += 1
            self._spawn_send(schedule.id, schedule.account_id, wait_for=wait_for_target)
        # 自动扫描最后检查账号租约，避免与发送同时抢同一浏览器。
        if not self._is_maintenance_draining():
            self._dispatch_auto_scans(now)
        return {"dispatched": dispatched}

    def _account_ready(self, account: Account) -> bool:
        # 只允许明确可发的健康账号；其余（含 auth_expired/verification/dom_broken）由人工接管
        return account.status == AccountStatus.HEALTHY

    def _window_expired(
        self,
        account: Account,
        business_date: date | None = None,
        now: datetime | None = None,
    ) -> bool:
        """当前账号本地时间是否已过该计划对应业务日的发送窗口终点。"""
        tz = ZoneInfo(account.timezone)
        local_now = self._as_utc(now or self._clock()).astimezone(tz)
        plan_date = business_date or local_now.date()
        if account.send_time_hhmm:
            fixed = datetime.combine(
                plan_date, self._parse_hhmm(account.send_time_hhmm), tzinfo=tz
            )
            return local_now >= fixed + timedelta(minutes=self._fixed_time_grace_minutes)
        _, end_dt = self._window_for(account, plan_date)
        return local_now >= end_dt

    def _load_account(self, account_id: str) -> Account | None:
        with Session(self._engine) as session:
            return session.get(Account, account_id)

    # ---------------------------------------------------------------- 租约

    def _try_lease(self, schedule_id: str, now: datetime) -> bool:
        """原子条件更新抢占租约：仅当仍是 pending/failed（重试）且租约未过期时置为 leased。"""
        lease_expires_at = now + timedelta(seconds=self._active_lease_seconds)
        with Session(self._engine) as session:
            result = session.exec(
                update(SendSchedule)
                .where(
                    SendSchedule.id == schedule_id,
                    SendSchedule.status.in_(_RECOVERABLE),
                    or_(
                        SendSchedule.lease_expires_at.is_(None),
                        SendSchedule.lease_expires_at <= now,
                    ),
                )
                .values(
                    status=ScheduleStatus.LEASED,
                    lease_owner=self._lease_owner,
                    lease_expires_at=lease_expires_at,
                    updated_at=now,
                )
            )
            session.commit()
            return bool(result.rowcount)

    def _release(self, schedule_id: str, *, increment_attempt: bool = False) -> None:
        with Session(self._engine) as session:
            row = session.get(SendSchedule, schedule_id)
            if row is not None and row.status in _ACTIVE_SCHEDULES:
                row.status = ScheduleStatus.PENDING
                if increment_attempt:
                    row.attempt_count += 1
                row.lease_owner = None
                row.lease_expires_at = None
                row.updated_at = utc_now()
                session.add(row)
                session.commit()

    def _active_accounts_in_process(self) -> set[str]:
        active = set(self._running)
        if self._active_send_accounts is not None:
            try:
                active.update(self._active_send_accounts())
            except Exception:
                pass
        return active

    def _recover_expired(self, now: datetime, *, startup: bool = False) -> set[str]:
        """崩溃恢复：租约过期（或启动时旧进程遗留）的 leased/sending 计划、中间态 job 与 running attempt → unknown_requires_review。"""
        recovered_accounts: set[str] = set()
        active_accounts = self._active_accounts_in_process()
        with Session(self._engine) as session:
            stale = session.exec(
                select(SendSchedule).where(
                    SendSchedule.status.in_(_ACTIVE_SCHEDULES),
                )
            ).all()
            for row in stale:
                if row.account_id in active_accounts:
                    continue
                lease_expires = self._utc_naive(row.lease_expires_at)
                if not startup and lease_expires is not None and lease_expires > now:
                    continue
                row.status = ScheduleStatus.UNKNOWN_REQUIRES_REVIEW
                row.last_error = "调度租约丢失，结果未确认"
                row.lease_owner = None
                row.lease_expires_at = None
                row.updated_at = now
                session.add(row)
                recovered_accounts.add(row.account_id)

            job_query = select(SendJob).where(SendJob.status.in_(_ACTIVE_JOBS))
            if startup:
                if active_accounts:
                    job_query = job_query.where(SendJob.account_id.not_in(active_accounts))
            elif recovered_accounts:
                job_query = job_query.where(SendJob.account_id.in_(recovered_accounts))
            else:
                job_query = None

            stale_job_ids: list[str] = []
            if job_query is not None:
                stale_jobs = session.exec(job_query).all()
                for job in stale_jobs:
                    if job.account_id in active_accounts:
                        continue
                    job.status = JobStatus.UNKNOWN_REQUIRES_REVIEW
                    job.updated_at = now
                    session.add(job)
                    stale_job_ids.append(job.id)
                    recovered_accounts.add(job.account_id)

            if stale_job_ids:
                running_attempts = session.exec(
                    select(SendAttempt).where(
                        SendAttempt.job_id.in_(stale_job_ids),
                        SendAttempt.status == AttemptStatus.RUNNING,
                    )
                ).all()
                for attempt in running_attempts:
                    attempt.status = AttemptStatus.FAILED
                    attempt.failure_class = FailureClass.UNKNOWN_OUTCOME
                    attempt.finished_at = now
                    session.add(attempt)

            session.commit()
        return recovered_accounts

    def _recover_stale_jobs(self, now: datetime, account_ids: set[str]) -> None:
        if not account_ids:
            return
        with Session(self._engine) as session:
            stale_jobs = session.exec(
                select(SendJob).where(
                    SendJob.account_id.in_(account_ids),
                    SendJob.status.in_(_ACTIVE_JOBS),
                )
            ).all()
            stale_job_ids: list[str] = []
            for job in stale_jobs:
                job.status = JobStatus.UNKNOWN_REQUIRES_REVIEW
                job.updated_at = now
                session.add(job)
                stale_job_ids.append(job.id)
            if stale_job_ids:
                running_attempts = session.exec(
                    select(SendAttempt).where(
                        SendAttempt.job_id.in_(stale_job_ids),
                        SendAttempt.status == AttemptStatus.RUNNING,
                    )
                ).all()
                for attempt in running_attempts:
                    attempt.status = AttemptStatus.FAILED
                    attempt.failure_class = FailureClass.UNKNOWN_OUTCOME
                    attempt.finished_at = now
                    session.add(attempt)
            session.commit()

    # ---------------------------------------------------------------- 发送

    def _target_time_aware(self, account: Account, hhmm: str, now: datetime) -> datetime:
        """把好友本地时间 HH:MM（账号时区）换算到 UTC-naive 时刻，跨午夜取最近的一天。"""
        tz = ZoneInfo(account.timezone)
        aware_now = (
            now.replace(tzinfo=ZoneInfo("UTC")) if now.tzinfo is None else now
        ).astimezone(tz)
        target = datetime.combine(aware_now.date(), self._parse_hhmm(hhmm), tzinfo=tz)
        return target.astimezone(ZoneInfo("UTC")).replace(tzinfo=None)

    async def _dispatch_due_targets(self, now: datetime) -> dict[str, asyncio.Task]:
        """好友级精确发送时刻到点派发：各自到点单独发，遵守同账号并发=1、全局并发与每日幂等。"""
        spawned: dict[str, asyncio.Task] = {}
        if self._send_targets is None:
            return spawned
        with Session(self._engine) as session:
            rows = session.exec(
                select(ContractTarget, Account)
                .join(Account, ContractTarget.account_id == Account.id)
                .where(
                    ContractTarget.enabled,
                    ContractTarget.deleted_at.is_(None),
                    ContractTarget.send_time_hhmm.is_not(None),
                )
            ).all()

        for target, account in rows:
            if self._stopping:
                break
            if account.id in self._running or len(self._running) >= self._max_concurrent_sends:
                continue
            if not account.enabled or account.status != AccountStatus.HEALTHY:
                continue
            due_at = self._target_time_aware(account, target.send_time_hhmm, now)
            if due_at is None or due_at - now > self._due_tolerance:
                continue
            if (
                self._window_expiry_policy == "skip"
                and now >= due_at + timedelta(minutes=self._fixed_time_grace_minutes)
            ):
                continue
            retry_at = self._next_target_attempt_at.get((account.id, target.id))
            if retry_at is not None and now < retry_at:
                continue
            resend_slot = (
                f"sched{self._clock().astimezone(ZoneInfo(account.timezone)).date():%Y%m%d}"
                if self._scheduled_always_send
                else None
            )
            if self._target_done_today(account=account, target=target, resend_slot=resend_slot):
                continue
            self._running.add(account.id)
            task = asyncio.create_task(
                self._run_target_send(account.id, [target.id], force_run_id=resend_slot)
            )
            self._send_tasks.add(task)
            task.add_done_callback(self._on_send_task_done)
            spawned[account.id] = task
        return spawned

    def _target_done_today(self, *, account, target, resend_slot: str | None = None) -> bool:
        """该好友今天是否已按本轮槽位发送过——发过则不重复派发。

        默认任何当日发送记录都算已发（每天一次）。开启 scheduled_always_send 时只认
        「按业务日固定」的槽位：当天手动或账号批量发过也照样派发，即用户要的
        「到点就发一遍，不管有没有发过」；重试复用同一槽位，因此不会重复发送。
        """
        with Session(self._engine) as session:
            business_date = self._clock().astimezone(ZoneInfo(account.timezone)).date()
            if (
                self._scheduled_skip_official_lit_today
                and not self._scheduled_always_send
                and (account.id, target.id, business_date)
                in self._official_lit_skipped_today
            ):
                return True
            statement = select(SendJob).where(
                SendJob.account_id == account.id,
                SendJob.target_id == target.id,
                SendJob.business_date == business_date,
            )
            if resend_slot is not None:
                statement = statement.where(
                    SendJob.message_slot_id.like(f"%:force:{resend_slot}")
                )
            job = session.exec(statement).first()
            return job is not None

    async def _run_target_send(
        self, account_id: str, target_ids: list[str], *, force_run_id: str | None = None
    ) -> None:
        """好友级准点发送；成败都回执，失败说清是谁、卡在哪。"""
        label = self._target_label(target_ids)
        try:
            if self._send_targets is None:
                raise RuntimeError("未配置单好友发送执行器")
            result = await asyncio.wait_for(
                self._call_send_targets(
                    account_id, target_ids, force_run_id=force_run_id
                ),
                timeout=self._run_timeout,
            )
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            # 单好友精确派发失败：不自动重发，交由人工/下一轮（幂等键兜底）
            reason = describe_exception(exc)
            transient = getattr(exc, "status_code", None) == 409
            if self._loop_interval > 0:
                retry_now = self._utc_naive(self._clock()) or utc_now()
                retry_until = retry_now + timedelta(seconds=self._loop_interval)
                for tid in target_ids:
                    self._next_target_attempt_at[(account_id, tid)] = retry_until
            logger.warning(
                "账号 %s 准点发送「%s」未完成：%s（%s）",
                account_id,
                label,
                reason,
                "临时占用，下一轮继续尝试" if transient else "终态失败，不自动重发",
            )
            # 派发是按 tick 重试的：条件没解除时会每 60 秒撞一次同样的墙。
            # 同一好友同一业务日只推一次，避免把手机刷成同一个原因的通知墙。
            if self._claim_target_failure_notice(account_id, target_ids):
                if transient:
                    message = (
                        f"账号「{self._account_name(account_id)}」准点给「{label}」暂未发出"
                        f"（{reason}）。系统会在宽限期内继续尝试，无需手动补发。"
                    )
                else:
                    message = (
                        f"账号「{self._account_name(account_id)}」准点给「{label}」发送时中断"
                        f"（{reason}），不会自动重发，请人工复核。"
                    )
                await self._notify("准点发送未完成", message, "timeSensitive")
        else:
            payload = result or {}
            items = payload.get("results") or []
            overall_ok = payload.get("overall") == "ok"
            retry_until = (
                (self._utc_naive(self._clock()) or utc_now())
                + timedelta(seconds=self._loop_interval)
                if self._loop_interval > 0
                else None
            )
            for idx, tid in enumerate(target_ids):
                item = items[idx] if idx < len(items) and isinstance(items[idx], dict) else None
                skipped_without_job = (
                    item is not None
                    and item.get("status") == "skipped"
                    and item.get("skip_code") != "official_lit_today"
                )
                if overall_ok and item is not None and not skipped_without_job:
                    self._next_target_attempt_at.pop((account_id, tid), None)
                elif retry_until is not None:
                    self._next_target_attempt_at[(account_id, tid)] = retry_until
            self._record_official_lit_skips(account_id, target_ids, payload)
            await self._notify_target_result(account_id, label, payload)
        finally:
            self._running.discard(account_id)

    def _record_official_lit_skips(
        self, account_id: str, target_ids: list[str], result: dict
    ) -> None:
        items = result.get("results") or []
        if not items:
            return
        with Session(self._engine) as session:
            account = session.get(Account, account_id)
        tz = ZoneInfo(account.timezone) if account is not None else ZoneInfo("UTC")
        today = self._clock().astimezone(tz).date()
        for key in [k for k in self._official_lit_skipped_today if k[2] != today]:
            self._official_lit_skipped_today.discard(key)
        for idx, item in enumerate(items):
            if not isinstance(item, dict):
                continue
            if item.get("status") == "skipped" and item.get("skip_code") == "official_lit_today":
                tid = item.get("target_id") or (target_ids[idx] if idx < len(target_ids) else None)
                if tid:
                    self._official_lit_skipped_today.add((account_id, str(tid), today))

    def _claim_target_failure_notice(
        self, account_id: str, target_ids: list[str]
    ) -> bool:
        """同一好友同一业务日的失败推送只放行一次；返回 True 表示本次应推送。"""
        now = self._clock()
        with Session(self._engine) as session:
            account = session.get(Account, account_id)
        tz = ZoneInfo(account.timezone) if account is not None else ZoneInfo("UTC")
        today = now.astimezone(tz).date().isoformat()
        for key in [k for k in self._target_failure_notices if k[1] != today]:
            self._target_failure_notices.discard(key)
        key = (",".join(sorted(target_ids)), today)
        if key in self._target_failure_notices:
            return False
        self._target_failure_notices.add(key)
        return True

    async def _notify_target_result(self, account_id: str, label: str, result: dict) -> None:
        """好友级准点发送的单条回执。

        成功默认也推送：准点会话（如固定 02:22）是用户最关心的一条，无人值守时
        「发没发出去」必须有回音；`notify_on_success=0` 可整体关掉成功推送。
        """
        overall = result.get("overall")
        account = self._account_name(account_id)
        if overall == "ok":
            if not self._notify_on_success:
                return
            await self._notify(
                "准点续焰完成",
                f"账号「{account}」已准点给「{label}」续焰。",
                "active",
            )
            return
        if overall == "network_unavailable":
            # 账号级链路对此另有延迟重试与终态通知，此处不重复打扰。
            return
        if overall == "auth_expired":
            if self._auth_failure_confirmed(account_id):
                await self._notify(
                    "准点发送遇登录失效",
                    f"账号「{account}」准点给「{label}」发送时发现登录已失效，请重新扫码登录。",
                    "critical",
                )
                return
            # 单次判定未通过：账号未标记失效，别催用户重新扫码，按普通未完成回执。
            logger.warning(
                "账号 %s 准点发送登录判定未通过但未确认失效，按未完成回执", account_id
            )
        ok, skipped, failed = summarize_send_results(result.get("results"))
        detail = result.get("detail")
        reason = f"：{detail}" if detail else ""
        parts = [f"成功 {ok}"]
        if skipped:
            parts.append(f"跳过 {len(skipped)}（今日已发）")
        if failed:
            parts.append(f"未成功 {format_name_list(failed)}")
        await self._notify(
            "准点发送未完成",
            f"账号「{account}」准点给「{label}」发送未成功{reason}；"
            f"{' · '.join(parts)}。请到任务记录人工核对。",
            "timeSensitive",
        )

    def _target_label(self, target_ids: list[str]) -> str:
        """把好友 ID 列表换成可读名字；查不到时退回数量，避免推送出现裸 UUID。"""
        if not target_ids:
            return "指定好友"
        with Session(self._engine) as session:
            rows = session.exec(
                select(ContractTarget).where(ContractTarget.id.in_(target_ids))
            ).all()
        names = [row.nickname_snapshot for row in rows if row.nickname_snapshot]
        return format_name_list(names) if names else f"{len(target_ids)} 个好友"

    def _call_send_targets(
        self, account_id: str, target_ids: list[str], *, force_run_id: str | None = None
    ) -> Awaitable[dict]:
        """调用单好友发送执行器，兼容旧签名（send_targets(account_id, ids)）。"""
        if self._send_targets is None:
            raise RuntimeError("未配置单好友发送执行器")
        skip_lit = self._scheduled_skip_official_lit_today and not self._scheduled_always_send
        kwargs: dict = {}
        if force_run_id is not None:
            kwargs["force_run_id"] = force_run_id
        if skip_lit:
            kwargs["skip_official_lit_today"] = True
        try:
            result = self._send_targets(account_id, target_ids, **kwargs)
        except TypeError:
            if "skip_official_lit_today" in kwargs:
                fallback_kwargs = {k: v for k, v in kwargs.items() if k != "skip_official_lit_today"}
                try:
                    result = self._send_targets(account_id, target_ids, **fallback_kwargs)
                except TypeError:
                    result = self._send_targets(account_id, target_ids)
            else:
                result = self._send_targets(account_id, target_ids)
        if asyncio.iscoroutine(result):
            return result
        return asyncio.ensure_future(result)  # type: ignore[return-value]

    def _on_send_task_done(self, task: asyncio.Task) -> None:
        self._send_tasks.discard(task)
        self._wake.set()

    def _call_send_account(
        self,
        account_id: str,
        *,
        exclude_scheduled: bool,
        force_run_id: str | None = None,
        business_date: date | None = None,
    ) -> Awaitable[dict]:
        """调用发送执行器，按参数签名按需透传可选参数以兼容测试替身。"""
        if self._send_account is None:
            raise RuntimeError("未配置发送执行器")
        skip_lit = self._scheduled_skip_official_lit_today and not self._scheduled_always_send
        all_kwargs: dict[str, object] = {"exclude_scheduled": exclude_scheduled}
        if force_run_id is not None:
            all_kwargs["force_run_id"] = force_run_id
        if skip_lit:
            all_kwargs["skip_official_lit_today"] = True
        if business_date is not None:
            all_kwargs["business_date"] = business_date
        try:
            sig = inspect.signature(self._send_account)
            accepts_varkw = any(
                p.kind == inspect.Parameter.VAR_KEYWORD for p in sig.parameters.values()
            )
            kwargs = (
                all_kwargs
                if accepts_varkw
                else {k: v for k, v in all_kwargs.items() if k in sig.parameters}
            )
            result = self._send_account(account_id, **kwargs)
        except (TypeError, ValueError):
            result = self._send_account(account_id)
        if asyncio.iscoroutine(result):
            return result
        return asyncio.ensure_future(result)  # type: ignore[return-value]

    def _spawn_send(
        self,
        schedule_id: str,
        account_id: str,
        *,
        wait_for: asyncio.Task | None = None,
    ) -> None:
        if wait_for is None:
            self._running.add(account_id)
        task = asyncio.create_task(
            self._run_send(schedule_id, account_id, wait_for=wait_for)
        )
        self._send_tasks.add(task)
        task.add_done_callback(self._on_send_task_done)

    async def _renew_schedule_lease(self, schedule_id: str) -> None:
        while True:
            await self._sleep(self._heartbeat_interval)
            now = self._utc_naive(self._clock()) or utc_now()
            with Session(self._engine) as session:
                session.exec(
                    update(SendSchedule)
                    .where(
                        SendSchedule.id == schedule_id,
                        SendSchedule.status.in_(_ACTIVE_SCHEDULES),
                        SendSchedule.lease_owner == self._lease_owner,
                    )
                    .values(
                        lease_expires_at=now + timedelta(seconds=self._active_lease_seconds),
                        updated_at=now,
                    )
                )
                session.commit()

    async def _run_send(
        self,
        schedule_id: str,
        account_id: str,
        *,
        wait_for: asyncio.Task | None = None,
    ) -> None:
        heartbeat: asyncio.Task | None = None
        owns_running = wait_for is None
        try:
            if wait_for is not None:
                try:
                    await wait_for
                except Exception:
                    pass
                if self._stopping or self._is_maintenance_draining() or self._paused:
                    self._release(schedule_id)
                    return
                account = self._load_account(account_id)
                if account is None or not account.enabled:
                    self._finalize(schedule_id, ScheduleStatus.SKIPPED, "账号已停用或不存在")
                    self._clear_retry_state(schedule_id)
                    return
                if not self._account_ready(account):
                    self._release(schedule_id)
                    return
                now = self._utc_naive(self._clock()) or utc_now()
                with Session(self._engine) as session:
                    row = session.get(SendSchedule, schedule_id)
                    row_business_date = row.business_date if row is not None else None
                    row_scheduled_at = self._utc_naive(row.scheduled_at) if row is not None else None
                if row_business_date is None:
                    return
                if self._window_expiry_policy == "skip" and self._window_expired(
                    account, row_business_date, now
                ):
                    self._finalize(schedule_id, ScheduleStatus.SKIPPED, "窗口已结束，未派发")
                    self._clear_retry_state(schedule_id)
                    await self._notify(
                        "今日发送窗口已结束",
                        f"账号「{self._account_name(account.id)}」原定 {self._local_hhmm(account, row_scheduled_at)} "
                        "的自动发送未能在窗口内执行，已跳过（错过不深夜补发）；"
                        "如需补发请在控制台手动发送。",
                        "timeSensitive",
                    )
                    return
                if account_id in self._running or len(self._running) >= self._max_concurrent_sends:
                    self._release(schedule_id)
                    return
                self._running.add(account_id)
                owns_running = True

            business_date: date | None = None
            now = self._utc_naive(self._clock()) or utc_now()
            with Session(self._engine) as session:
                row = session.get(SendSchedule, schedule_id)
                if row is not None:
                    row.status = ScheduleStatus.SENDING
                    row.lease_owner = self._lease_owner
                    row.lease_expires_at = now + timedelta(seconds=self._active_lease_seconds)
                    row.started_at = utc_now()
                    row.updated_at = utc_now()
                    business_date = row.business_date
                    session.add(row)
                    session.commit()

            if self._send_account is None:
                raise RuntimeError("未配置发送执行器")

            heartbeat = asyncio.create_task(self._renew_schedule_lease(schedule_id))
            resend_slot = (
                f"sched{business_date:%Y%m%d}"
                if self._scheduled_always_send and business_date is not None
                else None
            )
            result = await asyncio.wait_for(
                self._call_send_account(
                    account_id,
                    exclude_scheduled=True,
                    force_run_id=resend_slot,
                    business_date=business_date,
                ),
                timeout=self._run_timeout,
            )
            await self._handle_result(schedule_id, account_id, result)
        except asyncio.CancelledError:
            self._finalize(schedule_id, ScheduleStatus.UNKNOWN_REQUIRES_REVIEW, "调度被取消")
            raise
        except Exception as exc:
            await self._handle_failure(
                schedule_id,
                account_id,
                overall="error",
                detail=describe_exception(exc),
            )
        finally:
            if heartbeat is not None:
                heartbeat.cancel()
                try:
                    await heartbeat
                except (asyncio.CancelledError, Exception):
                    pass
            if owns_running:
                self._running.discard(account_id)

    async def _handle_result(self, schedule_id: str, account_id: str, result: dict) -> None:
        overall = result.get("overall")
        if overall == "ok":
            self._finalize(schedule_id, ScheduleStatus.SUCCEEDED, None)
            self._clear_retry_state(schedule_id)
            self._reset_failure_streak(account_id)
            await self._notify_success(account_id, result)
            return
        if overall == "network_unavailable":
            await self._defer_network(schedule_id, account_id)
            return
        await self._handle_failure(
            schedule_id,
            account_id,
            overall=overall or "error",
            detail=result.get("detail") or overall,
            result=result,
        )

    # ------------------------------------------------------------ M6-3 熔断/成功推送

    async def _notify_success(self, account_id: str, result: dict) -> None:
        """成功汇总推送：默认开启，让无人值守时「今天发完了」也有回音。"""
        if not self._notify_on_success:
            return
        results = result.get("results") or []
        ok, skipped, failed = summarize_send_results(results)
        total = len(results)
        parts = [f"成功 {ok}/{total}"]
        if skipped:
            parts.append(f"跳过 {len(skipped)}（今日已发）")
        if failed:
            parts.append(f"未成功 {format_name_list(failed)}")
        await self._notify(
            "今日续焰完成",
            f"账号「{self._account_name(account_id)}」自动续火：{' · '.join(parts)}。",
            "active",
        )

    def _reset_failure_streak(self, account_id: str) -> None:
        with Session(self._engine) as session:
            account = session.get(Account, account_id)
            if account is not None and account.failure_streak:
                account.failure_streak = 0
                session.add(account)
                session.commit()

    async def _register_failure(self, account_id: str) -> None:
        """终态失败记账：累计连续失败；达到阈值转 cooldown 熔断并通知一次。"""
        with Session(self._engine) as session:
            account = session.get(Account, account_id)
            if account is None:
                return
            account.failure_streak = (account.failure_streak or 0) + 1
            streak = account.failure_streak
            crossed = (
                self._failure_streak_limit > 0 and streak == self._failure_streak_limit
            )
            if crossed:
                account.status = AccountStatus.COOLDOWN
            account.updated_at = utc_now()
            session.add(account)
            session.commit()
        if crossed:
            await self._notify(
                "连续失败已熔断",
                f"账号「{self._account_name(account_id)}」已连续 "
                f"{streak} 天自动发送失败，已暂停其自动调度（cooldown）；"
                "请检查登录/页面结构后人工恢复。",
                "critical",
            )

    async def _handle_failure(
        self,
        schedule_id: str,
        account_id: str,
        *,
        overall: str,
        detail: str | None,
        result: dict | None = None,
    ) -> None:
        """partial/error/执行异常：窗口内有限次指数退避重试，耗尽才转终态并通知。

        重试复用 run_send 的幂等：已成功/unknown 的好友任务自动跳过，仅重试可重试项。
        auth_expired 一旦由账号状态确认（连续判定失败）就需人工重新登录，重试无意义，
        直接终态；只判到「单次未通过」则按可重试处理。
        """
        if overall == "auth_expired":
            if self._auth_failure_confirmed(account_id):
                self._finalize(schedule_id, ScheduleStatus.FAILED, overall)
                self._clear_retry_state(schedule_id)
                await self._register_failure(account_id)
                await self._notify(
                    "账号登录失效",
                    f"账号「{self._account_name(account_id)}」登录已失效（已连续多次判定确认），"
                    "自动续火已停；请重新扫码登录，登录后会自动恢复调度。",
                    "critical",
                )
                return
            # 未确认失效：账号仍是 HEALTHY，单次判定抖动不该当终局，也不该催用户
            # 重新扫码。落到下方通用重试，窗口内再试一次，抖动恢复即可成功。
            logger.warning(
                "账号 %s 发送前登录判定未通过但未确认失效，按可重试处理", account_id
            )
            overall = "error"
            detail = detail or "登录判定未通过（未确认失效，可能为瞬时抖动）"
        with Session(self._engine) as session:
            row = session.get(SendSchedule, schedule_id)
            retries = row.attempt_count if row is not None else 0
        if retries < self._retry_max_count:
            backoff = self._retry_backoff_base * (2**retries)
            self._next_attempt_at[schedule_id] = self._utc_naive(
                self._clock()
            ) + timedelta(seconds=backoff)
            self._release(schedule_id, increment_attempt=True)
            return
        self._clear_retry_state(schedule_id)
        name = self._account_name(account_id)
        if overall == "partial":
            self._finalize(
                schedule_id,
                ScheduleStatus.UNKNOWN_REQUIRES_REVIEW,
                "部分好友结果未确认（已重试仍未全部确认）",
            )
            await self._register_failure(account_id)
            _, _, failed = summarize_send_results((result or {}).get("results"))
            who = f"：{format_name_list(failed)}" if failed else ""
            await self._notify(
                "部分好友结果未确认",
                f"账号「{name}」有 {len(failed) or '若干'} 个好友结果未确认（已重试）{who}。"
                "为防重复发送，系统不会自动重发，请到任务记录人工核对。",
                "timeSensitive",
            )
        else:
            self._finalize(schedule_id, ScheduleStatus.FAILED, detail or overall, exhausted=True)
            await self._register_failure(account_id)
            reason = detail or overall
            await self._notify(
                "账号发送出错",
                f"账号「{name}」发送出错（已重试仍未成功）：{reason}。"
                "需人工处理，系统不会自动重发。",
                "critical",
            )

    async def _defer_network(self, schedule_id: str, account_id: str) -> None:
        """网络不可用：不消耗重试次数，延迟到下一轮再试；连续多次仍不可用则终态。"""
        count = self._network_deferrals.get(schedule_id, 0) + 1
        self._network_deferrals[schedule_id] = count
        if count > self._network_max_deferrals:
            self._clear_retry_state(schedule_id)
            self._finalize(schedule_id, ScheduleStatus.FAILED, "网络持续不可用", exhausted=True)
            await self._register_failure(account_id)
            rounds = self._network_max_deferrals + 1
            waited = int(self._network_deferral_backoff * rounds / 60)
            await self._notify(
                "网络持续不可用",
                f"账号「{self._account_name(account_id)}」因网络不可用连续 {rounds} 轮"
                f"（约 {waited} 分钟）无法开始发送，今日计划已停止；"
                "网络恢复后请在控制台手动补发。",
                "critical",
            )
            return
        self._release(schedule_id)
        self._next_attempt_at[schedule_id] = self._utc_naive(
            self._clock()
        ) + timedelta(seconds=self._network_deferral_backoff)

    def _clear_retry_state(self, schedule_id: str) -> None:
        self._next_attempt_at.pop(schedule_id, None)
        self._network_deferrals.pop(schedule_id, None)

    def _account_name(self, account_id: str) -> str:
        with Session(self._engine) as session:
            account = session.get(Account, account_id)
            return account.display_name if account is not None else account_id

    def _auth_failure_confirmed(self, account_id: str) -> bool:
        """该账号是否已被确认登录失效（区别于单次判定抖动）。

        发送与扫描返回的 overall 都会写 `auth_expired`，但只有账号状态确实被翻成
        AUTH_EXPIRED 才算确认——否则只是单次判定未通过，账号仍为 HEALTHY、稍后会自动
        重试，既不该催用户重新扫码，也不该把这次发送当作终局失败。
        """
        account = self._load_account(account_id)
        return account is not None and account.status == AccountStatus.AUTH_EXPIRED

    def _local_hhmm(self, account: Account, moment: datetime | None) -> str:
        """把 UTC-naive 的计划时刻换算成账号本地 HH:MM，供通知里说「原定几点」。"""
        if moment is None:
            return "本次"
        aware = (
            moment.replace(tzinfo=ZoneInfo("UTC"))
            if moment.tzinfo is None
            else moment
        )
        return aware.astimezone(ZoneInfo(account.timezone)).strftime("%H:%M")

    async def _notify(self, title: str, content: str, level: str) -> None:
        try:
            await self._notifier.send(title, content, level)
        except Exception:  # noqa: BLE001 - 通知失败不影响调度主流程
            pass

    def _finalize(
        self,
        schedule_id: str,
        status: ScheduleStatus,
        error: str | None = None,
        *,
        exhausted: bool = False,
    ) -> None:
        with Session(self._engine) as session:
            row = session.get(SendSchedule, schedule_id)
            if row is None:
                return
            row.status = status
            row.finished_at = utc_now()
            row.updated_at = utc_now()
            row.last_error = error
            if status == ScheduleStatus.FAILED:
                row.attempt_count = max(
                    row.attempt_count + 1,
                    self._retry_max_count if exhausted else 0,
                )
            row.lease_owner = None
            row.lease_expires_at = None
            session.add(row)
            session.commit()

    # ------------------------------------------------------------ 会话状态自动同步

    def _latest_scan(self, account_id: str) -> ScanTask | None:
        with Session(self._engine) as session:
            return session.exec(
                select(ScanTask)
                .where(ScanTask.account_id == account_id)
                .order_by(ScanTask.updated_at.desc())
                .limit(1)
            ).first()

    def _has_targets(self, account_id: str) -> bool:
        with Session(self._engine) as session:
            return (
                session.exec(
                    select(ContractTarget.id)
                    .where(
                        ContractTarget.account_id == account_id,
                        ContractTarget.deleted_at.is_(None),
                    )
                    .limit(1)
                ).first()
                is not None
            )

    def _enabled_target_ids(self, account_id: str) -> set[str]:
        with Session(self._engine) as session:
            rows = session.exec(
                select(ContractTarget.id).where(
                    ContractTarget.account_id == account_id,
                    ContractTarget.enabled,
                    ContractTarget.deleted_at.is_(None),
                )
            ).all()
            return set(rows)

    async def _notify_spark_deteriorations(
        self, account_id: str, reconciliation: dict | None
    ) -> None:
        enabled_ids = self._enabled_target_ids(account_id)
        if not enabled_ids:
            return
        alerts = collect_spark_deteriorations(
            reconciliation, enabled_target_ids=enabled_ids
        )
        if not alerts:
            return
        shown = [f"{item['title']}（{item['summary']}）" for item in alerts[:_NOTIFY_NAME_LIMIT]]
        suffix = f" 等 {len(alerts)} 位好友" if len(alerts) > _NOTIFY_NAME_LIMIT else ""
        body = (
            f"账号「{self._account_name(account_id)}」自动同步发现火花状态告急："
            f"{'、'.join(shown)}{suffix}。"
            "可能对方尚未回复消息，请留意提醒（系统仅只读预警，不会自动重发）。"
        )
        await self._notify("好友火花告急", body, "timeSensitive")

    def _auto_scan_blocked_by_send_window(self, account: Account, now: datetime) -> bool:
        """自动扫描避开发送窗口及其前置缓冲，避免占用同账号浏览器。"""
        tz = ZoneInfo(account.timezone)
        aware_now = (
            now.replace(tzinfo=ZoneInfo("UTC")) if now.tzinfo is None else now
        ).astimezone(tz)
        start = self._parse_hhmm(account.send_window_start)
        end = self._parse_hhmm(account.send_window_end)
        start_dt = datetime.combine(aware_now.date(), start, tzinfo=tz)
        end_dt = datetime.combine(aware_now.date(), end, tzinfo=tz)
        if end < start:
            if aware_now < end_dt:
                start_dt -= timedelta(days=1)
            else:
                end_dt += timedelta(days=1)
        guard_start = start_dt - timedelta(minutes=self._auto_scan_guard_minutes)
        return guard_start <= aware_now < end_dt

    @classmethod
    def _relogged_in_since_scan(cls, account: Account, latest: ScanTask) -> bool:
        """判断账号是否在最近一次登录失败扫描之后重新恢复了可用登录态。

        区分两类「latest.overall == auth_expired 且账号为 HEALTHY」的场景：
        1. 经历过确认失效（AUTH_EXPIRED）后恢复，或扫码/核验成功刷新了 last_verified_at：
           应立即补做此前被跳过的状态同步；
        2. 仅单次登录判定未通过（未确认失效，账号从未离场 HEALTHY）：
           属于瞬时抖动，不能在 60 秒后立刻复判消耗容忍次数，应走冷却退避。
        """
        if account.status != AccountStatus.HEALTHY or latest.overall != "auth_expired":
            return False
        verified_at = cls._utc_naive(account.last_verified_at)
        scan_ref = cls._utc_naive(
            latest.finished_at or latest.updated_at or latest.started_at
        )
        if verified_at is not None and (scan_ref is None or verified_at > scan_ref):
            return True
        return latest.detail == "登录已失效，请重新扫码"

    def _auto_scan_due(self, account: Account, now: datetime) -> bool:
        if self._scan_account is None:
            return False
        if self._auto_scan_not_before is not None:
            not_before = self._utc_naive(self._auto_scan_not_before)
            if not_before is not None and now < not_before:
                return False
        if account.id in self._auto_scan_running or account.id in self._running:
            return False
        latest = self._latest_scan(account.id)
        if latest is not None and latest.status == "running":
            return False
        # 登录真正恢复后，立即补做一次此前因失效而跳过的状态同步。
        if latest is not None and self._relogged_in_since_scan(account, latest):
            return True
        retry_at = self._auto_scan_next_attempt_at.get(account.id)
        if retry_at is not None and now < retry_at:
            return False
        if latest is None:
            return True
        reference = latest.updated_at or latest.finished_at or latest.started_at
        reference = self._utc_naive(reference)
        if latest.overall == "auth_expired" and account.status == AccountStatus.HEALTHY:
            if retry_at is not None:
                return True
            if reference is None:
                return True
            return now >= reference + timedelta(
                minutes=self._auto_scan_auth_retry_minutes
            )
        if reference is None:
            return True
        return now >= reference + timedelta(hours=self._auto_scan_interval_hours)

    def _dispatch_auto_scans(self, now: datetime) -> int:
        if self._scan_account is None or self._stopping:
            return 0
        # 全局浏览器并发=1 时，有发送任务在途优先保障发送，后台自动同步延后到下一轮。
        if self._running and self._max_concurrent_sends <= 1:
            return 0
        with Session(self._engine) as session:
            accounts = session.exec(
                select(Account).where(Account.enabled).order_by(Account.created_at)
            ).all()

        dispatched = 0
        for account in accounts:
            if len(self._auto_scan_running) >= self._max_concurrent_auto_scans:
                break
            if account.status != AccountStatus.HEALTHY:
                continue
            if not self._has_targets(account.id):
                continue
            if self._auto_scan_blocked_by_send_window(account, now):
                continue
            if not self._auto_scan_due(account, now):
                continue
            # 即使回调因外部互斥提前失败，也不要每 60 秒反复打开浏览器；
            # 正常回调会创建 ScanTask，之后由数据库时间窗控制下一次扫描。
            self._auto_scan_next_attempt_at[account.id] = now + timedelta(
                hours=self._auto_scan_interval_hours
            )
            self._spawn_auto_scan(account.id)
            dispatched += 1
        return dispatched

    def _spawn_auto_scan(self, account_id: str) -> None:
        self._auto_scan_running.add(account_id)
        task = asyncio.create_task(self._run_auto_scan(account_id))
        self._auto_scan_tasks.add(task)
        task.add_done_callback(
            lambda completed: self._finish_auto_scan_task(account_id, completed)
        )

    def _finish_auto_scan_task(self, account_id: str, task: asyncio.Task) -> None:
        self._auto_scan_tasks.discard(task)
        self._auto_scan_running.discard(account_id)

    async def _run_auto_scan(self, account_id: str) -> None:
        if self._scan_account is None:
            return
        # 子任务 + asyncio.wait：回调卡在浏览器 await 上时，wait 也能按时返回，
        # 不会像 wait_for 那样等内部任务真正响应取消——那样等于没设超时。
        inner = asyncio.create_task(self._scan_account(account_id))
        try:
            done, _pending = await asyncio.wait(
                {inner}, timeout=self._auto_scan_timeout
            )
        except asyncio.CancelledError:
            inner.cancel()
            raise
        finally:
            if not inner.done():
                inner.cancel()
                inner.add_done_callback(discard_task_result)
        if not done:
            logger.warning(
                "账号 %s 自动同步超过 %.0f 秒未结束，已放弃本次等待并释放同步名额",
                account_id,
                self._auto_scan_timeout,
            )
            return
        try:
            result = inner.result()
            overall = result.get("overall")
            if overall == "auth_expired":
                if self._auth_failure_confirmed(account_id):
                    await self._notify(
                        "会话状态同步失败",
                        f"账号「{self._account_name(account_id)}」登录已失效（已连续多次判定确认），"
                        "官方火花状态暂未更新；重新扫码后会自动补做同步。",
                        "critical",
                    )
                else:
                    # 单次判定未通过：账号仍 HEALTHY，先冷却一段时间再复判（避开同一次
                    # 骨架屏/网络瞬时抖动），也不必等满完整同步周期，且不催用户重新扫码。
                    retry_at = self._utc_naive(self._clock()) or datetime.now()
                    self._auto_scan_next_attempt_at[account_id] = retry_at + timedelta(
                        minutes=self._auto_scan_auth_retry_minutes
                    )
                    logger.warning(
                        "账号 %s 自动同步登录判定未通过但未确认失效，不推送；将于 %d 分钟后复判",
                        account_id,
                        self._auto_scan_auth_retry_minutes,
                    )
            elif overall == "ok":
                await self._notify_spark_deteriorations(
                    account_id, result.get("reconciliation")
                )
        except asyncio.CancelledError:
            # 扫描子任务由 BrowserManager.aclose 收束为 interrupted，避免误记成用户取消。
            raise
        except Exception as exc:
            if getattr(exc, "status_code", None) == 409:
                # 账号正被手动流程占用；这不是扫描失败，下一轮短暂退避后再尝试。
                retry_at = self._utc_naive(self._clock()) or datetime.now()
                self._auto_scan_next_attempt_at[account_id] = retry_at + timedelta(
                    minutes=DEFAULT_AUTO_SCAN_CONFLICT_RETRY_MINUTES
                )
                return
            # 失败详情已经落在 ScanTask；调度循环不能因单账号同步异常退出。
            return

    def auto_scan_status(
        self, *, account_ids: Collection[str] | None = None
    ) -> list[dict]:
        """返回每个账号的自动同步状态，供总览说明「何时会更新」。"""
        now = self._utc_naive(self._clock()) or datetime.now()
        with Session(self._engine) as session:
            stmt = select(Account).order_by(Account.created_at)
            if account_ids is not None:
                if not account_ids:
                    return []
                stmt = stmt.where(Account.id.in_(list(account_ids)))
            accounts = session.exec(stmt).all()

        statuses: list[dict] = []
        interval = timedelta(hours=self._auto_scan_interval_hours)
        for account in accounts:
            latest = self._latest_scan(account.id)
            has_targets = self._has_targets(account.id)
            last_at = None
            if latest is not None:
                last_at = latest.finished_at or latest.started_at
            status = "scheduled"
            detail = None
            next_at = None
            if not account.enabled:
                status = "disabled"
                detail = "账号已停用"
            elif not has_targets:
                status = "no_targets"
                detail = "暂无契约对象"
            elif account.status != AccountStatus.HEALTHY:
                status = "waiting_login"
                detail = "账号未处于可用登录状态"
            elif account.id in self._auto_scan_running:
                status = "running"
                detail = "正在读取会话列表"
            elif self._paused:
                status = "paused"
                detail = "全局自动调度已暂停"
            else:
                retry_at = self._auto_scan_next_attempt_at.get(account.id)
                if latest is not None and self._relogged_in_since_scan(account, latest):
                    next_at = now
                elif retry_at is not None and retry_at > now:
                    next_at = retry_at
                elif latest is not None and latest.overall == "auth_expired":
                    if retry_at is not None:
                        next_at = retry_at
                    elif last_at is not None:
                        next_at = self._utc_naive(last_at) + timedelta(
                            minutes=self._auto_scan_auth_retry_minutes
                        )
                    else:
                        next_at = now
                elif last_at is not None:
                    next_at = self._utc_naive(last_at) + interval
                else:
                    next_at = self._auto_scan_not_before or now
                if next_at <= now:
                    status = "due"
                    detail = "等待调度器启动同步"
                else:
                    status = "scheduled"
            statuses.append(
                {
                    "account_id": account.id,
                    "task_id": latest.id if status == "running" and latest is not None else None,
                    "status": status,
                    "last_scan_at": last_at,
                    "next_scan_at": next_at,
                    "detail": detail,
                }
            )
        return statuses

    # ---------------------------------------------------------------- 生命周期

    async def wait_idle(self) -> None:
        """等待所有在途后台发送与自动扫描任务结束（测试/收尾用）。"""
        tasks = tuple(self._send_tasks) + tuple(self._auto_scan_tasks)
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)
        self._send_tasks.clear()
        self._auto_scan_tasks.clear()

    async def _loop(self) -> None:
        while not self._stopping:
            self._wake.clear()
            try:
                await self.tick()
            except Exception:
                # 调度循环自身绝不允许因单轮异常退出，但必须记录日志便于排查
                logger.exception("调度循环单轮执行失败")
            delay = self._seconds_until_next_tick()
            if self._sleep is asyncio.sleep:
                try:
                    await asyncio.wait_for(self._wake.wait(), timeout=delay)
                except asyncio.TimeoutError:
                    pass
            else:
                await self._sleep(delay)

    def _seconds_until_next_tick(self) -> float:
        """距下一个节拍边界的秒数（醒来落在「边界 + 余量」）。

        默认 60 秒节拍对齐到整分边界。否则「固定 02:22」会被进程启动相位带着漂移
        （例如容器 13:17:25 启动 → 每轮 tick 都在 :25 触发），可能整分错过了用户
        要求的准点窗口；对齐后固定时刻在 :00 触发。

        余量是必需的：事件循环的定时器可能比目标时刻早几毫秒返回，正好落在整分边界
        之前时，「到点那一刻」会被判成「还没到点」，把整轮推迟到下一分钟。
        """
        interval = self._loop_interval
        if interval <= 0:
            interval = 60.0
        remainder = self._clock().timestamp() % interval
        return max(interval - remainder, 0.0) + TICK_ALIGN_MARGIN_SECONDS

    def start(self) -> None:
        if self._task is not None and not self._task.done():
            return
        self.load_persisted_state()
        self._stopping = False
        self._recover_expired(self._utc_naive(self._clock()) or utc_now(), startup=True)
        self._auto_scan_not_before = self._utc_naive(self._clock()) + timedelta(
            seconds=self._auto_scan_initial_delay
        )
        self._task = asyncio.create_task(self._loop())

    async def stop_after_drain(self) -> None:
        """停止后续调度循环，但绝不取消已在途的发送/扫描任务，等待其自然完成落库。"""
        self._stopping = True
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except (asyncio.CancelledError, Exception):
                pass
            self._task = None
        await self.wait_idle()

    async def stop(self) -> None:
        self._stopping = True
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except (asyncio.CancelledError, Exception):
                pass
            self._task = None
        if self._send_tasks:
            for task in self._send_tasks:
                task.cancel()
            await asyncio.gather(*tuple(self._send_tasks), return_exceptions=True)
            self._send_tasks.clear()
        if self._auto_scan_tasks:
            for task in self._auto_scan_tasks:
                task.cancel()
            await asyncio.gather(*tuple(self._auto_scan_tasks), return_exceptions=True)
            self._auto_scan_tasks.clear()
        self._auto_scan_running.clear()
