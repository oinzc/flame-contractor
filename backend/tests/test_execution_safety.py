import asyncio

import pytest
from fastapi.testclient import TestClient
from sqlmodel import Session, select

from app.execution.douyin_chat import DomChangedError, DouyinChat
from app.models import AttemptStatus, FailureClass, JobStatus, SendAttempt, SendJob
from tests.fakes import FakePage, make_app
from tests.test_send import _account_with_targets


class ConversationPage(FakePage):
    """Stand-in for the DOM sampler; rows contain only outgoing bubbles."""

    def __init__(self, *, fresh_bubble=True):
        super().__init__(
            logged_in=True,
            conversation_titles=("好友A",),
            right_title="好友A",
        )
        self.outgoing = []
        self.incoming = []
        self.fresh_bubble = fresh_bubble

    async def evaluate(self, script, target=None, *args, **kwargs):
        if script.startswith("({titleSelector, contentSelector})"):
            return {"conversation": "page:好友A", "messages": list(self.outgoing)}
        return await super().evaluate(script, target, *args, **kwargs)

    async def press_key(self, key):
        if key == "Enter" and self.fresh_bubble:
            self.outgoing.append((str(len(self.outgoing)), self.editor_text))
        await super().press_key(key)


@pytest.mark.parametrize("message", ["hello again", "hello world\nnext  line"])
def test_text_matches_whitespace_and_a_new_outgoing_bubble(message):
    page = ConversationPage()
    chat = DouyinChat(page)

    asyncio.run(chat.send_text(message))

    assert page.keys.count("Enter") == 1
    assert asyncio.run(chat.text_bubble_confirmed())


@pytest.mark.parametrize("from_me", [False, True])
def test_existing_message_cannot_confirm_send(settings, from_me):
    page = ConversationPage(fresh_bubble=False)
    (page.outgoing if from_me else page.incoming).append(("yesterday", "好友A，第 5 天。"))

    with TestClient(make_app(settings, [page])) as client:
        account = _account_with_targets(client)
        result = client.post(f"/api/accounts/{account['id']}/send")
        assert result.json()["results"][0]["status"] == "unknown_requires_review"


def test_missing_editor_is_not_evidence_of_send():
    assert asyncio.run(DouyinChat(FakePage(editor_present=False)).editor_is_cleared()) is False


@pytest.mark.parametrize("error_type", [TimeoutError, DomChangedError, RuntimeError])
def test_exception_after_dispatch_blocks_resend(settings, error_type):
    class Page(ConversationPage):
        async def press_key(self, key):
            await super().press_key(key)
            if key == "Enter":
                raise error_type("transport interrupted")

    page = Page()
    with TestClient(make_app(settings, [page, ConversationPage()])) as client:
        account = _account_with_targets(client)
        url = f"/api/accounts/{account['id']}/send"
        assert client.post(url).json()["results"][0]["status"] == "unknown_requires_review"
        assert client.post(url).json()["results"][0]["status"] == "duplicate_unknown"
        with Session(client.app.state.engine) as session:
            assert session.exec(select(SendJob)).one().status == JobStatus.UNKNOWN_REQUIRES_REVIEW
            attempt = session.exec(select(SendAttempt)).one()
            assert attempt.status == AttemptStatus.FAILED
            assert attempt.failure_class == FailureClass.UNKNOWN_OUTCOME


def test_login_respects_scan_and_hydration_reservations(settings):
    from fastapi import HTTPException

    from app.execution.browser_manager import IdentityHydrationProgress, ScanProgress

    app = make_app(settings, [])
    with TestClient(app) as client:
        account_id = _account_with_targets(client)["id"]

    async def verify():
        manager = app.state.browser_manager
        manager._scan_progress["scan"] = ScanProgress(task_id="scan", account_id=account_id)
        try:
            with pytest.raises(HTTPException, match="409"):
                await manager.start_login(account_id)
        finally:
            manager._scan_progress.clear()
            await manager.cancel_login(account_id)
        manager._identity_hydration_progress["hydrate"] = IdentityHydrationProgress(
            task_id="hydrate", account_id=account_id, target_ids=["target"], total=1
        )
        try:
            with pytest.raises(HTTPException, match="409"):
                await manager.start_qr_login(account_id)
        finally:
            await manager.cancel_login(account_id)

    asyncio.run(verify())


def test_scan_timeout_closes_context_even_if_scan_ignores_cancel(settings, monkeypatch):
    from app.execution.browser_manager import BrowserManager
    from tests.fakes import FakeContext

    app = make_app(settings, [])
    with TestClient(app) as client:
        account_id = _account_with_targets(client)["id"]

    async def verify():
        await_end = asyncio.Event()
        page = ConversationPage()

        class Context(FakeContext):
            async def close(self):
                await super().close()
                await_end.set()

        async def open_browser(_profile_path, _headless):
            return Context(page), page

        async def hung_scan(_chat, **_kwargs):
            try:
                await asyncio.Future()
            except asyncio.CancelledError:
                await await_end.wait()
                raise

        monkeypatch.setattr(DouyinChat, "scan_all_chats", hung_scan)
        manager = BrowserManager(app.state.engine, settings, browser_factory=open_browser)
        manager._scan_timeout = 0.02
        task = await manager.start_scan_chats(account_id)
        try:
            await asyncio.wait_for(manager._scan_tasks[task["task_id"]], timeout=1)
            assert page.closed
            assert manager.scan_chats_progress(account_id, task["task_id"])["status"] == "failed"
        finally:
            await_end.set()
            await manager.aclose()

    asyncio.run(verify())


def test_cross_midnight_unresolved_job_blocks_send_for_different_business_date(settings):
    from datetime import date

    from app.models import ContractTarget

    page = ConversationPage()
    with TestClient(make_app(settings, [page])) as client:
        account = _account_with_targets(client)
        with Session(client.app.state.engine) as session:
            target = session.exec(select(ContractTarget)).one()
            session.add(
                SendJob(
                    account_id=account["id"],
                    target_id=target.id,
                    template_id=target.template_id,
                    business_date=date(2026, 8, 28),
                    message_slot_id=f"{target.template_id}:v1",
                    status=JobStatus.UNKNOWN_REQUIRES_REVIEW,
                )
            )
            session.commit()

        result = asyncio.run(
            client.app.state.browser_manager.run_send(
                account["id"], business_date=date(2026, 8, 27)
            )
        )
        assert result["results"][0]["status"] == "duplicate_unknown"
        assert page.keys == []


def test_pool_template_version_change_mid_send_uses_matching_slot_and_cancels_stale_job(
    settings, monkeypatch
):
    from app.models import ContractTarget, MessageTemplate, TemplatePoolItem, TemplateType

    app = make_app(settings, [])
    with TestClient(app) as client:
        account = _account_with_targets(client)
        with Session(app.state.engine) as session:
            target = session.exec(select(ContractTarget)).one()
            pool_tpl = MessageTemplate(
                user_id=None,
                name="测试文案池",
                type=TemplateType.POOL,
                version=1,
                enabled=True,
            )
            session.add(pool_tpl)
            session.flush()
            session.add(
                TemplatePoolItem(
                    template_id=pool_tpl.id,
                    content="旧版池文案 v1",
                    weekday_mask=127,
                    enabled=True,
                )
            )
            target.template_id = pool_tpl.id
            session.add(target)
            session.commit()
            pool_id = pool_tpl.id

        orig_open = DouyinChat.open_conversation
        mutated = False

        async def open_and_mutate(self, *args, **kwargs):
            nonlocal mutated
            res = await orig_open(self, *args, **kwargs)
            if not mutated:
                mutated = True
                with Session(app.state.engine) as session:
                    tpl = session.get(MessageTemplate, pool_id)
                    assert tpl is not None
                    tpl.version = 2
                    for item in session.exec(
                        select(TemplatePoolItem).where(TemplatePoolItem.template_id == pool_id)
                    ).all():
                        item.content = "新版池文案 v2"
                        session.add(item)
                    session.add(tpl)
                    session.commit()
            return res

        monkeypatch.setattr(DouyinChat, "open_conversation", open_and_mutate)
        page = ConversationPage()
        from tests.fakes import FakeContext

        async def factory(_profile, _headless):
            return FakeContext(page), page

        app.state.browser_manager._browser_factory = factory
        res = client.post(f"/api/accounts/{account['id']}/send").json()
        assert res["results"][0]["status"] == "succeeded"
        assert res["results"][0]["message"] == "新版池文案 v2"

        with Session(app.state.engine) as session:
            jobs = session.exec(select(SendJob).order_by(SendJob.message_slot_id)).all()
            by_slot = {job.message_slot_id: job.status for job in jobs}
            assert by_slot[f"{pool_id}:v1"] == JobStatus.CANCELLED
            assert by_slot[f"{pool_id}:v2"] == JobStatus.SUCCEEDED


def test_scan_progress_throttled_persist_checkpoints_entries_json(settings):
    from app.models import ScanTask

    app = make_app(settings, [])
    with TestClient(app) as client:
        account = _account_with_targets(client)
        manager = app.state.browser_manager
        from app.execution.browser_manager import ScanProgress

        task_id = "scan-checkpoint-test"
        with Session(app.state.engine) as session:
            session.add(ScanTask(id=task_id, account_id=account["id"], source="manual"))
            session.commit()
        manager._scan_progress[task_id] = ScanProgress(task_id=task_id, account_id=account["id"])
        manager._scan_last_persist_at[task_id] = 0.0
        manager._update_scan_progress(
            task_id,
            stage="滚动读取会话",
            completed=1,
            entries=[{"title": "好友A", "sparkDays": 5}],
        )
        with Session(app.state.engine) as session:
            row = session.get(ScanTask, task_id)
            assert row is not None
            assert row.completed == 1
            assert "好友A" in row.entries_json


def test_backend_query_indexes_migration_is_idempotent(tmp_path):
    from pathlib import Path
    from alembic import command
    from alembic.config import Config
    from sqlalchemy import text

    from app.core.database import build_engine
    from app.core.migrations import run_migrations

    db_path = tmp_path / "idempotent.db"
    db_url = f"sqlite:///{db_path.as_posix()}"
    run_migrations(db_url)

    backend_root = Path(__file__).resolve().parents[1]
    cfg = Config(str(backend_root / "alembic.ini"))
    cfg.set_main_option("script_location", str(backend_root / "alembic"))
    cfg.set_main_option("sqlalchemy.url", db_url)

    command.downgrade(cfg, "a1b2c3d4e5f6")
    command.upgrade(cfg, "b3c8f4a126d0")
    # Simulate crashed migration that created indexes before stamping alembic_version.
    engine2 = build_engine(db_url)
    with engine2.begin() as conn:
        conn.execute(text("UPDATE alembic_version SET version_num = 'a1b2c3d4e5f6'"))
    engine2.dispose()

    command.upgrade(cfg, "b3c8f4a126d0")


def test_create_targets_batch_acquires_begin_immediate_before_prefetch(tmp_path):
    from sqlalchemy import event

    from app.core.database import build_engine
    from app.core.migrations import run_migrations
    from app.models import Account, User
    from app.schemas import BatchTargetItem, TargetBatchCreate
    from app.services import create_targets_batch

    db_url = f"sqlite:///{(tmp_path / 'batch_lock.db').as_posix()}"
    run_migrations(db_url)
    engine = build_engine(db_url)
    sql_log: list[str] = []

    with Session(engine) as session:
        user = User(username="u1", password_hash="x")
        session.add(user)
        session.flush()
        account = Account(user_id=user.id, display_name="A1")
        session.add(account)
        session.commit()
        user_id, account_id = user.id, account.id

    def before_cursor_execute(_conn, _cursor, statement, *_args):
        sql_log.append(statement.strip().upper())

    event.listen(engine, "before_cursor_execute", before_cursor_execute)
    try:
        with Session(engine) as session:
            create_targets_batch(
                session,
                TargetBatchCreate(
                    account_id=account_id,
                    items=[BatchTargetItem(nickname="并发好友", platform_user_id="uid-1")],
                ),
                user_id,
            )
    finally:
        event.remove(engine, "before_cursor_execute", before_cursor_execute)
        engine.dispose()

    begin_idx = next(i for i, sql in enumerate(sql_log) if sql == "BEGIN IMMEDIATE")
    prefetch_idx = next(i for i, sql in enumerate(sql_log) if "FROM CONTRACT_TARGET" in sql)
    assert begin_idx < prefetch_idx


def test_scheduler_target_409_backoff_and_post_wait_for_recheck(tmp_path):
    from datetime import datetime, timedelta, timezone
    from fastapi import HTTPException

    from app.core.database import build_engine
    from app.core.migrations import run_migrations
    from app.models import Account, AccountStatus, ContractTarget, ScheduleStatus, SendSchedule
    from app.scheduler import Scheduler

    db_url = f"sqlite:///{(tmp_path / 'sched_fixes.db').as_posix()}"
    run_migrations(db_url)
    engine = build_engine(db_url)
    with Session(engine) as session:
        acc = Account(
            display_name="账号1",
            status=AccountStatus.HEALTHY,
            send_time_hhmm="09:00",
            timezone="Asia/Shanghai",
        )
        session.add(acc)
        session.flush()
        session.add(
            ContractTarget(
                account_id=acc.id,
                nickname_snapshot="准点好友",
                send_time_hhmm="09:00",
                enabled=True,
            )
        )
        session.commit()
        account_id = acc.id

    now_box = [datetime(2026, 8, 27, 1, 0, tzinfo=timezone.utc)]
    target_calls = 0
    account_calls = 0

    async def send_targets(_account_id, _target_ids, **_kwargs):
        nonlocal target_calls
        target_calls += 1
        raise HTTPException(status_code=409, detail="busy")

    async def send_account(_account_id, **_kwargs):
        nonlocal account_calls
        account_calls += 1
        return {"overall": "ok", "results": []}

    sched = Scheduler(
        engine,
        settings=None,
        send_account=send_account,
        send_targets=send_targets,
        clock=lambda: now_box[0],
        sleep=asyncio.sleep,
        loop_interval=60.0,
        window_expiry_policy="skip",
        fixed_time_grace_minutes=30,
    )

    async def verify():
        await sched.tick()
        await sched.wait_idle()
        assert target_calls == 1
        # Within 60s backoff, immediate re-tick must NOT hammer 409 again.
        await sched.tick()
        await sched.wait_idle()
        assert target_calls == 1
        # After 60s backoff elapses, target is retried once.
        now_box[0] = now_box[0] + timedelta(seconds=61)
        await sched.tick()
        await sched.wait_idle()
        assert target_calls == 2

        # Verify chained _run_send re-checks paused state after await wait_for.
        gate = asyncio.Event()
        wait_task = asyncio.create_task(gate.wait())
        with Session(engine) as session:
            row = session.exec(select(SendSchedule).where(SendSchedule.account_id == account_id)).one()
            row.status = ScheduleStatus.LEASED
            session.add(row)
            session.commit()
            schedule_id = row.id
        sched._paused = True
        send_task = asyncio.create_task(sched._run_send(schedule_id, account_id, wait_for=wait_task))
        gate.set()
        await send_task
        assert account_calls == 1  # only from initial tick, NOT after pause!
        with Session(engine) as session:
            assert session.get(SendSchedule, schedule_id).status == ScheduleStatus.PENDING

    try:
        asyncio.run(verify())
    finally:
        engine.dispose()


def test_qr_image_endpoint_supports_conditional_etag_304(settings):
    import os

    app = make_app(settings, [])
    with TestClient(app) as client:
        account = _account_with_targets(client)
        qr_file = app.state.browser_manager._qr_image_file(account["id"])
        qr_file.parent.mkdir(parents=True, exist_ok=True)
        qr_file.write_bytes(b"\x89PNG\r\n\x1a\nv1")

        first = client.get(f"/api/accounts/{account['id']}/login/qr/image")
        assert first.status_code == 200
        etag = first.headers.get("etag")
        assert etag

        second = client.get(
            f"/api/accounts/{account['id']}/login/qr/image",
            headers={"If-None-Match": etag},
        )
        assert second.status_code == 304

        qr_file.write_bytes(b"\x89PNG\r\n\x1a\nv2-refreshed")
        stat = qr_file.stat()
        os.utime(qr_file, (stat.st_atime, stat.st_mtime + 2))
        third = client.get(
            f"/api/accounts/{account['id']}/login/qr/image",
            headers={"If-None-Match": etag},
        )
        assert third.status_code == 200
        assert third.content.endswith(b"v2-refreshed")
        assert third.headers.get("etag") != etag


def test_scheduler_exact_time_target_skipped_without_job_backs_off(tmp_path):
    from datetime import datetime, timedelta, timezone

    from app.core.database import build_engine
    from app.core.migrations import run_migrations
    from app.models import Account, AccountStatus, ContractTarget
    from app.scheduler import Scheduler

    db_url = f"sqlite:///{(tmp_path / 'sched_skip_backoff.db').as_posix()}"
    run_migrations(db_url)
    engine = build_engine(db_url)
    with Session(engine) as session:
        acc = Account(
            display_name="账号1",
            status=AccountStatus.HEALTHY,
            send_time_hhmm="09:00",
            timezone="Asia/Shanghai",
        )
        session.add(acc)
        session.flush()
        session.add(
            ContractTarget(
                account_id=acc.id,
                nickname_snapshot="无模板好友",
                send_time_hhmm="09:00",
                enabled=True,
            )
        )
        session.commit()

    now_box = [datetime(2026, 8, 27, 1, 0, tzinfo=timezone.utc)]
    calls = 0

    async def send_targets(_account_id, _target_ids, **_kwargs):
        nonlocal calls
        calls += 1
        return {
            "overall": "ok",
            "results": [{"target": "无模板好友", "status": "skipped", "detail": "未绑定可用模板"}],
        }

    sched = Scheduler(
        engine,
        settings=None,
        send_targets=send_targets,
        clock=lambda: now_box[0],
        sleep=asyncio.sleep,
        loop_interval=60.0,
    )

    async def verify():
        await sched.tick()
        await sched.wait_idle()
        assert calls == 1
        # Must NOT immediately re-dispatch within backoff window.
        await sched.tick()
        await sched.wait_idle()
        assert calls == 1
        now_box[0] = now_box[0] + timedelta(seconds=61)
        await sched.tick()
        await sched.wait_idle()
        assert calls == 2

    try:
        asyncio.run(verify())
    finally:
        engine.dispose()


def test_scan_progress_schedules_delayed_flush_when_throttled(settings, monkeypatch):
    import time
    from app.execution.browser_manager import ScanProgress
    from app.models import ScanTask

    app = make_app(settings, [])
    with TestClient(app) as client:
        account = _account_with_targets(client)
        manager = app.state.browser_manager
        task_id = "scan-delayed-flush"
        with Session(app.state.engine) as session:
            session.add(ScanTask(id=task_id, account_id=account["id"], source="manual"))
            session.commit()
        manager._scan_progress[task_id] = ScanProgress(
            task_id=task_id, account_id=account["id"], stage="滚动读取会话"
        )

        async def verify():
            now_m = time.monotonic()
            # Simulate a recent persist 1.9s ago so the update is throttled and schedules a ~0.1s flush.
            manager._scan_last_persist_at[task_id] = now_m - 1.9
            manager._update_scan_progress(
                task_id,
                completed=1,
                entries=[{"title": "延迟落盘好友", "sparkDays": 9}],
            )
            assert task_id in manager._scan_flush_handles
            await asyncio.sleep(0.2)
            assert task_id not in manager._scan_flush_handles
            with Session(app.state.engine) as session:
                row = session.get(ScanTask, task_id)
                assert row is not None
                assert "延迟落盘好友" in row.entries_json

        asyncio.run(verify())
