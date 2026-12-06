"""桌面模式原子维护排空控制器（一期与二期共享）。

在应用升级、安全退出托盘前，先封锁新任务的进入（定时调度 tick 与手动发送/扫描/
登录/补采入口），等待已在途的任务自然完成落库并释放 Playwright，再允许优雅退出，
彻底避免直接 kill 子进程把 SENDING/CONFIRMING 截断成 UNKNOWN_REQUIRES_REVIEW。
"""

from __future__ import annotations

import threading
from typing import Any, Callable

from fastapi.responses import JSONResponse


class MaintenanceDrainingError(Exception):
    """系统处于维护排空状态，拒绝受理新的浏览器/发送任务。"""

    def __init__(self, detail: str = "应用正在准备退出或升级，暂不受理新任务") -> None:
        super().__init__(detail)
        self.detail = detail

    def response(self) -> JSONResponse:
        return JSONResponse(
            status_code=503,
            content={
                "code": "MAINTENANCE_DRAINING",
                "detail": self.detail,
            },
        )


class MaintenanceController:
    """线程安全的维护排空状态机，协调 Scheduler 与 BrowserManager。"""

    def __init__(
        self,
        *,
        browser_manager: Any = None,
        scheduler: Any = None,
        lock: threading.RLock | None = None,
    ) -> None:
        self._lock = lock or getattr(browser_manager, "_operation_lock", None) or threading.RLock()
        self._browser_manager = browser_manager
        self._scheduler = scheduler
        self._draining = False
        self._shutting_down = False

    def attach(
        self,
        *,
        browser_manager: Any = None,
        scheduler: Any = None,
    ) -> None:
        with self._lock:
            if browser_manager is not None:
                self._browser_manager = browser_manager
                op_lock = getattr(browser_manager, "_operation_lock", None)
                if op_lock is not None:
                    self._lock = op_lock
            if scheduler is not None:
                self._scheduler = scheduler

    @property
    def is_draining(self) -> bool:
        with self._lock:
            return self._draining

    @property
    def is_shutting_down(self) -> bool:
        with self._lock:
            return self._shutting_down

    def assert_accepting_work(self) -> None:
        with self._lock:
            if self._draining:
                raise MaintenanceDrainingError()

    def active_tasks_count(self) -> int:
        with self._lock:
            browser_count = 0
            if self._browser_manager is not None:
                fn = getattr(self._browser_manager, "active_tasks_count", None)
                if callable(fn):
                    browser_count = int(fn())
            sched_count = 0
            if self._scheduler is not None:
                fn = getattr(self._scheduler, "active_tasks_count", None)
                if callable(fn):
                    sched_count = int(fn())
            # 同一笔调度发送在 Scheduler 与 BrowserManager 中均会计入，取 max 避免双计，
            # 同时任一侧存在活跃任务都会返回 > 0。
            return max(browser_count, sched_count)

    def enter(self) -> int:
        with self._lock:
            self._draining = True
            return self.active_tasks_count()

    def resume(self) -> int:
        with self._lock:
            if not self._shutting_down:
                self._draining = False
            return self.active_tasks_count()

    async def shutdown_if_idle(
        self,
        shutdown_hook: Callable[[], None] | None = None,
    ) -> tuple[bool, int]:
        """仅在进入维护态且活跃任务归零时优雅关闭调度与浏览器并触发退出钩子。"""
        with self._lock:
            self._draining = True
            active = self.active_tasks_count()
            if active > 0:
                return False, active
            self._shutting_down = True

        if self._scheduler is not None:
            stop_after_drain = getattr(self._scheduler, "stop_after_drain", None)
            if callable(stop_after_drain):
                await stop_after_drain()
        if self._browser_manager is not None:
            aclose = getattr(self._browser_manager, "aclose", None)
            if callable(aclose):
                await aclose()
        if callable(shutdown_hook):
            shutdown_hook()
        return True, 0
