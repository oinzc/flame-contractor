from __future__ import annotations

import asyncio
from datetime import datetime, timezone

import pytest
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.execution.browser_manager import (
    BrowserManager,
    IdentityHydrationProgress,
    ScanProgress,
    SendProgress,
)
from app.main import create_app
from app.models import Account, AccountStatus, ContractTarget
from app.scheduler import Scheduler
from sqlmodel import Session


DESKTOP_TOKEN = "desktop-secret-handshake-token-0123456789abcdef"


def _desktop_settings(tmp_path) -> Settings:
    return Settings(
        database_url=f"sqlite:///{(tmp_path / 'desktop.db').as_posix()}",
        profiles_dir=tmp_path / "profiles",
        artifacts_dir=tmp_path / "artifacts",
        desktop_mode=True,
        desktop_token=DESKTOP_TOKEN,
    )


def test_maintenance_endpoints_hidden_outside_desktop_mode(client: TestClient):
    res = client.post("/api/system/maintenance/enter")
    assert res.status_code == 404
    assert client.post("/api/system/maintenance/resume").status_code == 404
    assert client.post("/api/system/maintenance/shutdown").status_code == 404


def test_maintenance_endpoints_require_exact_desktop_token(tmp_path):
    app = create_app(_desktop_settings(tmp_path))
    app.state.disable_test_auto_auth = True
    with TestClient(app) as tc:
        assert tc.post("/api/system/maintenance/enter").status_code == 401
        assert (
            tc.post(
                "/api/system/maintenance/enter",
                headers={"Authorization": "Bearer wrong-token-0123456789"},
            ).status_code
            == 403
        )
        ok = tc.post(
            "/api/system/maintenance/enter",
            headers={"Authorization": f"Bearer {DESKTOP_TOKEN}"},
        )
        assert ok.status_code == 200
        assert ok.json() == {"draining": True, "activeTasksCount": 0}


def test_maintenance_enter_blocks_new_browser_operations_and_resume_restores(tmp_path):
    app = create_app(_desktop_settings(tmp_path))
    app.state.disable_test_auto_auth = True
    headers = {"Authorization": f"Bearer {DESKTOP_TOKEN}"}
    with TestClient(app) as tc:
        acct = tc.post(
            "/api/accounts",
            json={"displayName": "测试号"},
            headers=headers,
        ).json()
        account_id = acct["id"]

        enter = tc.post("/api/system/maintenance/enter", headers=headers)
        assert enter.status_code == 200
        assert enter.json()["draining"] is True

        send_res = tc.post(f"/api/accounts/{account_id}/send", headers=headers)
        assert send_res.status_code == 503
        assert send_res.json().get("code") == "MAINTENANCE_DRAINING"

        scan_res = tc.post(f"/api/accounts/{account_id}/scan-chats", headers=headers)
        assert scan_res.status_code == 503
        assert scan_res.json().get("code") == "MAINTENANCE_DRAINING"

        qr_res = tc.post(f"/api/accounts/{account_id}/login/qr", headers=headers)
        assert qr_res.status_code == 503
        assert qr_res.json().get("code") == "MAINTENANCE_DRAINING"

        resume = tc.post("/api/system/maintenance/resume", headers=headers)
        assert resume.status_code == 200
        assert resume.json()["draining"] is False

        # 解除维护态后，不再被 MAINTENANCE_DRAINING 拦截（应走正常业务校验）
        after_resume = tc.post(f"/api/accounts/{account_id}/send", headers=headers)
        assert after_resume.status_code != 503


def test_maintenance_shutdown_conflicts_while_active_and_exits_cleanly_when_idle(tmp_path):
    app = create_app(_desktop_settings(tmp_path))
    app.state.disable_test_auto_auth = True
    shutdown_called = {"count": 0}
    app.state.shutdown_hook = lambda: shutdown_called.__setitem__(
        "count", shutdown_called["count"] + 1
    )
    headers = {"Authorization": f"Bearer {DESKTOP_TOKEN}"}

    with TestClient(app) as tc:
        manager: BrowserManager = app.state.browser_manager
        with manager._operation_lock:
            manager._send_progress["acct-1"] = SendProgress(
                account_id="acct-1",
                total=1,
                status="running",
            )

        enter = tc.post("/api/system/maintenance/enter", headers=headers)
        assert enter.status_code == 200
        assert enter.json() == {"draining": True, "activeTasksCount": 1}

        conflict = tc.post("/api/system/maintenance/shutdown", headers=headers)
        assert conflict.status_code == 409
        assert shutdown_called["count"] == 0

        # 模拟在途任务自然完成后落库并归零
        with manager._operation_lock:
            manager._send_progress["acct-1"].status = "succeeded"

        ok_shutdown = tc.post("/api/system/maintenance/shutdown", headers=headers)
        assert ok_shutdown.status_code == 202
        assert ok_shutdown.json()["shuttingDown"] is True
        assert shutdown_called["count"] == 1


def test_maintenance_counts_running_manual_scan_and_identity_hydration_by_task_id(tmp_path):
    app = create_app(_desktop_settings(tmp_path))
    app.state.disable_test_auto_auth = True
    shutdown_called = {"count": 0}
    app.state.shutdown_hook = lambda: shutdown_called.__setitem__(
        "count", shutdown_called["count"] + 1
    )
    headers = {"Authorization": f"Bearer {DESKTOP_TOKEN}"}

    with TestClient(app) as tc:
        manager: BrowserManager = app.state.browser_manager
        with manager._operation_lock:
            manager._scan_progress["scan-task-uuid-1"] = ScanProgress(
                task_id="scan-task-uuid-1",
                account_id="acct-scan",
                status="running",
            )
            manager._identity_hydration_progress["hydrate-task-uuid-2"] = IdentityHydrationProgress(
                task_id="hydrate-task-uuid-2",
                account_id="acct-hydrate",
                target_ids=["t1", "t2", "t3"],
                total=3,
                status="running",
            )

        enter = tc.post("/api/system/maintenance/enter", headers=headers)
        assert enter.status_code == 200
        assert enter.json() == {"draining": True, "activeTasksCount": 2}
        assert tc.post("/api/system/maintenance/shutdown", headers=headers).status_code == 409
        assert shutdown_called["count"] == 0

        with manager._operation_lock:
            manager._scan_progress["scan-task-uuid-1"].status = "completed"
        assert tc.post("/api/system/maintenance/enter", headers=headers).json()["activeTasksCount"] == 1
        assert tc.post("/api/system/maintenance/shutdown", headers=headers).status_code == 409

        with manager._operation_lock:
            manager._identity_hydration_progress["hydrate-task-uuid-2"].status = "completed"
        assert tc.post("/api/system/maintenance/enter", headers=headers).json()["activeTasksCount"] == 0
        assert tc.post("/api/system/maintenance/shutdown", headers=headers).status_code == 202
        assert shutdown_called["count"] == 1


def test_scheduler_skips_new_ticks_and_preserves_in_flight_send_during_maintenance(tmp_path, engine):
    settings = _desktop_settings(tmp_path)
    started = asyncio.Event()
    release = asyncio.Event()
    finished = {"done": False}
    send_calls = {"count": 0}

    with Session(engine) as session:
        account = Account(
            display_name="排空测试号",
            enabled=True,
            status=AccountStatus.HEALTHY,
            send_time_hhmm="10:00",
            timezone="Asia/Shanghai",
        )
        session.add(account)
        session.commit()
        session.refresh(account)
        target = ContractTarget(
            account_id=account.id,
            nickname_snapshot="好友A",
            platform_user_id="uid-a",
            enabled=True,
        )
        session.add(target)
        session.commit()
        account_id = account.id

    async def fake_send(_account_id: str) -> dict:
        send_calls["count"] += 1
        started.set()
        await release.wait()
        finished["done"] = True
        return {"sent": 1, "skipped": 0, "failed": 0, "unknown": 0}

    async def scenario():
        from app.core.maintenance import MaintenanceController

        fixed_now = datetime(2026, 12, 6, 2, 0, 5, tzinfo=timezone.utc)  # 10:00:05 Asia/Shanghai
        sched = Scheduler(
            engine,
            settings,
            send_account=fake_send,
            clock=lambda: fixed_now,
        )
        maint = MaintenanceController(scheduler=sched, browser_manager=None)
        sched.attach_maintenance_controller(maint)

        first = await sched.tick(fixed_now)
        assert first["dispatched"] == 1
        await asyncio.wait_for(started.wait(), timeout=2.0)

        # 进入维护态：活跃数应为 1，新 tick 不再派发，但在途发送不被取消
        active = maint.enter()
        assert active == 1
        second = await sched.tick(fixed_now)
        assert second["dispatched"] == 0
        assert finished["done"] is False

        # 放行在途发送自然完成
        release.set()
        await sched.stop_after_drain()
        assert finished["done"] is True
        assert send_calls["count"] == 1
        assert maint.active_tasks_count() == 0

    asyncio.run(scenario())
