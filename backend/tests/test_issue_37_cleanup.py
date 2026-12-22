"""Issue #37：保留幂等与未终裁审计的模板解绑、历史清理及账号删除闭环。"""

import os
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import event, text
from sqlmodel import Session, select

from app.backup import export_backup, import_backup
from app.core.artifacts import collect_review_artifact_refs, prune_old_artifacts
from app.core.database import build_engine
from app.core.migrations import run_migrations
from app.core.runtime import collect_busy_send_account_ids
from app.main import create_app
from app.models import (
    Account, AccountStatus, AttemptStatus, ContractTarget,
    DELETABLE_HISTORY_JOB_STATUSES, IdentityHydrationTask, JobStatus,
    MessageTemplate, ScanTask, ScanTaskStatus, SendAttempt, SendJob, SendSchedule,
    TemplatePoolItem, TemplateType, User,
)
from app.scheduler import Scheduler
from app.services import delete_account, delete_history_job

NOW = datetime(2026, 12, 5, 0, 15, tzinfo=timezone.utc)
OLD_DATE = date(2026, 12, 1)


@pytest.fixture
def graph(client, engine, monkeypatch):
    # 固定 UTC 00:15：上海为 12/5，洛杉矶仍是 12/4。
    monkeypatch.setattr("app.services.utc_now", lambda: NOW)
    with Session(engine) as session:
        owner = session.exec(select(User).where(User.username == "admin")).one()
        uid = owner.id
        account = Account(user_id=uid, display_name="日常号", timezone="Asia/Shanghai")
        template = MessageTemplate(user_id=uid, name="文案池", type=TemplateType.POOL)
        session.add(account)
        session.add(template)
        session.flush()
        target = ContractTarget(
            account_id=account.id, nickname_snapshot="好友", template_id=template.id,
            streak_days=8, last_sent_at=NOW - timedelta(days=2),
            last_confirmed_at=NOW - timedelta(days=2), send_time_hhmm="16:00",
        )
        session.add(target)
        session.add(TemplatePoolItem(template_id=template.id, content="续火"))
        session.commit()
        return SimpleNamespace(user=uid, account=account.id, template=template.id, target=target.id)


def add_job(engine, graph, *, status=JobStatus.SUCCEEDED, day=OLD_DATE, ref=None, **fields):
    with Session(engine) as session:
        job = SendJob(
            account_id=graph.account, target_id=graph.target, template_id=graph.template,
            business_date=day, message_slot_id=f"slot-{status.value}-{day}-{fields.pop('slot', 'a')}",
            status=status, updated_at=NOW - timedelta(days=3), attempt_count=1, **fields,
        )
        session.add(job)
        session.flush()
        session.add(SendAttempt(
            job_id=job.id, attempt_no=1, stage="confirming", status=AttemptStatus.SUCCEEDED,
            artifact_ref=ref, finished_at=NOW - timedelta(days=3),
        ))
        session.commit()
        return job.id


def shot(settings, account_id, name="orphan.png"):
    path = settings.artifacts_dir / account_id / "shots" / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"png")
    return path, path.relative_to(settings.artifacts_dir).as_posix()


def conflict(response, code):
    assert response.status_code == 409, response.text
    body = response.json()
    assert isinstance(body["detail"], str) and body["detail"]
    assert body["code"] == code
    return body


@pytest.mark.parametrize("kind", ["active", "deleted", "job", "all"])
def test_template_reference_counts(client, engine, graph, kind):
    with Session(engine) as session:
        target = session.get(ContractTarget, graph.target)
        if kind == "deleted":
            target.deleted_at = NOW
        elif kind == "job":
            target.template_id = None
        session.add(target)
        if kind == "all":
            session.add(ContractTarget(
                account_id=graph.account, nickname_snapshot="已移除好友",
                template_id=graph.template, deleted_at=NOW,
            ))
        session.commit()
    if kind in ("job", "all"):
        add_job(engine, graph)
    body = conflict(client.delete(f"/api/templates/{graph.template}"), "template_in_use")
    assert body["references"] == {
        "activeTargets": int(kind in ("active", "all")),
        "deletedTargets": int(kind in ("deleted", "all")),
        "jobs": int(kind in ("job", "all")), "inFlightJobs": 0, "busyAccounts": 0,
    }


def test_force_template_preserves_history_and_image_and_backup(client, engine, graph, settings, tmp_path):
    image = tmp_path / "user-original.png"
    image.write_bytes(b"original")
    with Session(engine) as session:
        template = session.get(MessageTemplate, graph.template)
        template.image_path = str(image)
        session.add(template)
        removed = ContractTarget(
            account_id=graph.account, nickname_snapshot="软删好友",
            template_id=graph.template, deleted_at=NOW,
        )
        session.add(removed)
        session.commit()
        removed_id = removed.id
    jid = add_job(engine, graph)
    with Session(engine) as session:
        original_job = session.get(SendJob, jid).model_dump()
        original_attempt = session.exec(select(SendAttempt).where(SendAttempt.job_id == jid)).one().model_dump()
    assert client.delete(f"/api/templates/{graph.template}?force=true").status_code == 204
    assert image.read_bytes() == b"original"
    with Session(engine) as session:
        assert session.exec(text("PRAGMA foreign_keys")).one()[0] == 1
        assert session.get(MessageTemplate, graph.template) is None
        assert session.exec(select(TemplatePoolItem)).all() == []
        for tid in (graph.target, removed_id):
            target = session.get(ContractTarget, tid)
            assert target.template_id is None
            assert target.updated_at == NOW.replace(tzinfo=None)
        job = session.get(SendJob, jid)
        assert job.model_dump() == {**original_job, "template_id": None}
        assert session.exec(select(SendAttempt).where(SendAttempt.job_id == jid)).one().model_dump() == original_attempt
        backup = export_backup(session, graph.user)
    # 新数据库导入，验证真实备份序列化/反序列化路径中的 nullable template_id。
    restored = build_engine(f"sqlite:///{(tmp_path / 'restore.db').as_posix()}")
    run_migrations(str(restored.url))
    try:
        with Session(restored) as session:
            session.add(User(id=graph.user, username="restore", password_hash="unused"))
            session.commit()
            payload = type(backup).model_validate_json(backup.model_dump_json(by_alias=True))
            result = import_backup(session, payload, graph.user)
            assert result.inserted["jobs"] == 1
            assert session.get(SendJob, jid).template_id is None
            assert session.get(SendJob, jid).message_slot_id == original_job["message_slot_id"]
            assert len(session.exec(select(SendAttempt)).all()) == 1
    finally:
        restored.dispose()


@pytest.mark.parametrize("status", [JobStatus.SCHEDULED, JobStatus.LEASED, JobStatus.OPENING_CHAT, JobStatus.SENDING, JobStatus.CONFIRMING])
def test_force_template_blocks_pending_jobs(client, engine, graph, status):
    add_job(engine, graph, status=status)
    body = conflict(client.delete(f"/api/templates/{graph.template}?force=true"), "template_in_flight")
    assert body["references"]["inFlightJobs"] == 1
    with Session(engine) as session:
        assert session.get(ContractTarget, graph.target).template_id == graph.template


@pytest.mark.parametrize("source", ["database", "progress", "scheduler", "lock"])
def test_force_template_blocks_busy_account(client, engine, graph, source, monkeypatch):
    if source == "database":
        with Session(engine) as session:
            account = session.get(Account, graph.account)
            account.status = AccountStatus.RUNNING
            session.add(account)
            session.commit()
    elif source == "progress":
        monkeypatch.setattr(client.app.state.browser_manager, "_send_progress", {
            graph.account: SimpleNamespace(status="running"),
        })
    elif source == "lock":
        monkeypatch.setattr(client.app.state.browser_manager, "_send_locks", {
            graph.account: SimpleNamespace(locked=lambda: True),
        }, raising=False)
    else:
        monkeypatch.setattr(client.app.state.scheduler, "_running", {graph.account})
    body = conflict(client.delete(f"/api/templates/{graph.template}?force=true"), "template_in_flight")
    assert body["references"]["busyAccounts"] == 1


@pytest.mark.parametrize("foreign_ref", ["target", "job"])
def test_template_foreign_dirty_references_rejected(client, engine, graph, foreign_ref):
    with Session(engine) as session:
        other = User(username="other", password_hash="unused")
        session.add(other)
        session.flush()
        account = Account(user_id=other.id, display_name="他人账号")
        session.add(account)
        session.flush()
        target = ContractTarget(account_id=account.id, nickname_snapshot="他人好友",
                                template_id=graph.template if foreign_ref == "target" else None)
        session.add(target)
        session.flush()
        if foreign_ref == "job":
            session.add(SendJob(account_id=account.id, target_id=target.id, template_id=graph.template,
                                business_date=OLD_DATE, message_slot_id="foreign", status=JobStatus.SUCCEEDED))
        session.commit()
        tid = target.id
    for force in ("false", "true"):
        conflict(client.delete(f"/api/templates/{graph.template}?force={force}"), "template_in_use")
    with Session(engine) as session:
        assert session.get(MessageTemplate, graph.template) is not None
        assert session.get(ContractTarget, tid).template_id == (graph.template if foreign_ref == "target" else None)


def test_patch_target_rejects_foreign_template(client, engine, graph):
    with Session(engine) as session:
        other = User(username="other", password_hash="unused")
        session.add(other)
        session.flush()
        template = MessageTemplate(user_id=other.id, name="他人模板", content="hi")
        session.add(template)
        session.commit()
        tid = template.id
    assert client.patch(f"/api/targets/{graph.target}", json={"templateId": tid}).status_code == 404
    assert client.delete(f"/api/templates/{tid}?force=true").status_code == 404


@pytest.mark.parametrize("status", DELETABLE_HISTORY_JOB_STATUSES)
def test_delete_terminal_history_preserves_streak(client, engine, graph, settings, status):
    path, ref = shot(settings, graph.account)
    jid = add_job(engine, graph, status=status, ref=ref)
    with Session(engine) as session:
        target_before = session.get(ContractTarget, graph.target).model_dump()
    response = client.delete(f"/api/jobs/{jid}")
    assert response.status_code == 204 and response.content == b""
    assert not path.exists()
    with Session(engine) as session:
        assert session.get(SendJob, jid) is None
        assert session.exec(select(SendAttempt)).all() == []
        assert session.get(ContractTarget, graph.target).model_dump() == target_before


def test_shared_screenshot_kept_until_last_reference(client, engine, graph, settings):
    path, ref = shot(settings, graph.account)
    first = add_job(engine, graph, ref=ref)
    second = add_job(engine, graph, ref=ref, slot="b")
    assert client.delete(f"/api/jobs/{first}").status_code == 204
    assert path.exists()
    assert client.delete(f"/api/jobs/{second}").status_code == 204
    assert not path.exists()


@pytest.mark.parametrize("day", [OLD_DATE, date(2026, 12, 5), date(2026, 12, 6)])
def test_unknown_never_deletable(client, engine, graph, day):
    jid = add_job(engine, graph, status=JobStatus.UNKNOWN_REQUIRES_REVIEW, day=day)
    conflict(client.delete(f"/api/jobs/{jid}"), "job_requires_review")


@pytest.mark.parametrize("status", [JobStatus.SCHEDULED, JobStatus.LEASED, JobStatus.OPENING_CHAT,
                                   JobStatus.SENDING, JobStatus.CONFIRMING, JobStatus.FAILED_RETRYABLE])
def test_active_history_never_deletable(client, engine, graph, status):
    jid = add_job(engine, graph, status=status)
    conflict(client.delete(f"/api/jobs/{jid}"), "job_not_terminal")


@pytest.mark.parametrize("zone,day,expected", [
    ("America/Los_Angeles", date(2026, 12, 4), 409),  # UTC 昨天仍是账号今天，16:15 仍在好友定时宽限内
    ("America/Los_Angeles", date(2026, 12, 5), 409),
    ("America/Los_Angeles", date(2026, 12, 3), 204),
    ("Asia/Shanghai", date(2026, 12, 5), 409),
    ("Asia/Shanghai", date(2026, 12, 6), 409),
    ("bad/timezone", date(2026, 12, 5), 409),
    ("bad/timezone", date(2026, 12, 4), 204),
])
def test_history_uses_account_business_day(client, engine, graph, zone, day, expected):
    with Session(engine) as session:
        account = session.get(Account, graph.account)
        account.timezone = zone
        session.add(account)
        session.commit()
    jid = add_job(engine, graph, day=day)
    response = client.delete(f"/api/jobs/{jid}")
    assert response.status_code == expected
    if expected == 409:
        conflict(response, "job_today_protected")
        with Session(engine) as session:
            assert session.get(SendJob, jid) is not None  # 幂等槽位保留


@pytest.mark.parametrize("busy", ["attempt", "lease", "database", "runtime", "scheduler"])
def test_terminal_history_busy_guard(client, engine, graph, busy, monkeypatch):
    jid = add_job(engine, graph)
    with Session(engine) as session:
        if busy == "attempt":
            attempt = session.exec(select(SendAttempt).where(SendAttempt.job_id == jid)).one()
            attempt.status = AttemptStatus.RUNNING
            session.add(attempt)
        elif busy == "lease":
            job = session.get(SendJob, jid)
            job.lease_expires_at = NOW + timedelta(seconds=1)
            session.add(job)
        elif busy == "database":
            account = session.get(Account, graph.account)
            account.status = AccountStatus.RUNNING
            session.add(account)
        session.commit()
    if busy == "runtime":
        monkeypatch.setattr(client.app.state.browser_manager, "_send_progress", {graph.account: {"status": "running"}})
    if busy == "scheduler":
        monkeypatch.setattr(client.app.state.scheduler, "_running", {graph.account})
    conflict(client.delete(f"/api/jobs/{jid}"), "account_busy")
    preview = client.post("/api/jobs/cleanup", json={"dryRun": True}).json()
    assert preview["matchedCount"] == 0 and preview["protectedActiveCount"] == 1
    applied = client.post("/api/jobs/cleanup", json={}).json()
    assert applied["deletedCount"] == 0 and applied["protectedActiveCount"] == 1


def test_expired_lease_does_not_block_deletion(client, engine, graph):
    jid = add_job(engine, graph, lease_expires_at=NOW - timedelta(seconds=1))
    assert client.delete(f"/api/jobs/{jid}").status_code == 204


def test_history_ownership(client, engine, graph):
    jid = add_job(engine, graph)
    with Session(engine) as session:
        other = User(username="other", password_hash="unused")
        session.add(other)
        session.flush()
        account = session.get(Account, graph.account)
        account.user_id = other.id
        session.add(account)
        session.commit()
    assert client.delete(f"/api/jobs/{jid}").status_code == 404
    assert client.delete("/api/jobs/missing").status_code == 404
    assert client.post("/api/jobs/cleanup", json={"accountId": graph.account}).status_code == 404
    for path in ("summary", "export.csv"):
        assert client.get(f"/api/stats/{path}", params={"accountId": graph.account}).status_code == 404
    assert client.get("/api/stats/summary").json()["cumulativeSuccesses"] == 0
    result = client.post("/api/jobs/cleanup", json={}).json()
    assert result["matchedCount"] == result["protectedActiveCount"] == 0


def test_cleanup_disjoint_counts_and_actual_cleanup(client, engine, graph, settings):
    path, ref = shot(settings, graph.account)
    old = [add_job(engine, graph, status=s, ref=ref) for s in DELETABLE_HISTORY_JOB_STATUSES]
    # review 无论今天还是历史优先计入 review；非终态今天也仅计 active。
    for day in (OLD_DATE, date(2026, 12, 5)):
        add_job(engine, graph, status=JobStatus.UNKNOWN_REQUIRES_REVIEW, day=day)
    for status in (JobStatus.SCHEDULED, JobStatus.FAILED_RETRYABLE):
        add_job(engine, graph, status=status, day=date(2026, 12, 5))
    for day in (date(2026, 12, 5), date(2026, 12, 6)):
        add_job(engine, graph, day=day)
    expected = dict(deletedCount=0, matchedCount=3, protectedTodayCount=2,
                    protectedReviewCount=2, protectedActiveCount=2, cleanedScreenshots=0, estimatedScreenshots=1)
    response = client.post("/api/jobs/cleanup", json={"dryRun": True, "beforeDate": "2099-01-01"})
    assert response.status_code == 200, response.text
    assert response.json() == expected
    assert path.exists()
    with Session(engine) as session:
        assert len(session.exec(select(SendJob)).all()) == 9
        assert len(session.exec(select(SendAttempt)).all()) == 9
    result = client.post("/api/jobs/cleanup", json={}).json()
    assert result == {**expected, "deletedCount": 3, "cleanedScreenshots": 1}
    assert not path.exists()
    with Session(engine) as session:
        assert all(session.get(SendJob, jid) is None for jid in old)
        assert len(session.exec(select(SendAttempt)).all()) == 6
        assert session.get(ContractTarget, graph.target).streak_days == 8


def test_cleanup_filters_and_inclusive_cutoff(client, engine, graph, settings):
    old = add_job(engine, graph)
    cutoff_job = add_job(engine, graph, day=date(2026, 12, 2))
    late = add_job(engine, graph, day=date(2026, 12, 3))
    failed = add_job(engine, graph, status=JobStatus.FAILED_TERMINAL)
    with Session(engine) as session:
        account = Account(user_id=graph.user, display_name="另一个账号")
        session.add(account)
        session.flush()
        target = ContractTarget(account_id=account.id, nickname_snapshot="好友二")
        session.add(target)
        session.flush()
        outside = SendJob(account_id=account.id, target_id=target.id, business_date=OLD_DATE,
                          message_slot_id="outside", status=JobStatus.SUCCEEDED)
        session.add(outside)
        session.commit()
        outside_id = outside.id
    result = client.post("/api/jobs/cleanup", json={
        "accountId": graph.account, "beforeDate": "2026-12-02", "statuses": ["succeeded"],
    }).json()
    assert result["deletedCount"] == result["matchedCount"] == 2
    with Session(engine) as session:
        assert session.get(SendJob, old) is None and session.get(SendJob, cutoff_job) is None
        assert all(session.get(SendJob, jid) is not None for jid in (late, failed, outside_id))
    assert client.post("/api/jobs/cleanup", json={"statuses": [], "dryRun": True}).json()["matchedCount"] == 3


def test_cleanup_local_dates_busy_skip_and_shared_review_shot(client, engine, graph, settings, monkeypatch):
    path, ref = shot(settings, graph.account, "shared-review.png")
    deletable = add_job(engine, graph, ref=ref, day=date(2026, 12, 4))
    add_job(engine, graph, ref=ref, status=JobStatus.UNKNOWN_REQUIRES_REVIEW)
    with Session(engine) as session:
        for zone, name, day in [("America/Los_Angeles", "洛杉矶", date(2026, 12, 4)),
                                ("Asia/Shanghai", "忙碌账号", OLD_DATE)]:
            account = Account(user_id=graph.user, display_name=name, timezone=zone)
            session.add(account)
            session.flush()
            target = ContractTarget(account_id=account.id, nickname_snapshot=name)
            session.add(target)
            session.flush()
            session.add(SendJob(account_id=account.id, target_id=target.id, business_date=day,
                                message_slot_id=name, status=JobStatus.SUCCEEDED))
            if name == "忙碌账号":
                busy_id = account.id
        session.commit()
    monkeypatch.setattr(client.app.state.scheduler, "_running", {busy_id})
    expected = dict(matchedCount=1, protectedTodayCount=1, protectedReviewCount=1,
                    protectedActiveCount=1, cleanedScreenshots=0, estimatedScreenshots=0)
    assert client.post("/api/jobs/cleanup", json={"dryRun": True}).json() == {**expected, "deletedCount": 0}
    assert client.post("/api/jobs/cleanup", json={}).json() == {**expected, "deletedCount": 1}
    assert path.exists()  # 未终裁尝试仍引用它，不能当作孤儿截图回收
    with Session(engine) as session:
        assert session.get(SendJob, deletable) is None
        assert len(session.exec(select(SendJob)).all()) == 3


@pytest.mark.parametrize("status", [s for s in JobStatus if s not in DELETABLE_HISTORY_JOB_STATUSES])
def test_cleanup_rejects_unsafe_statuses(client, status):
    assert client.post("/api/jobs/cleanup", json={"statuses": ["succeeded", status.value]}).status_code == 422


def test_delete_screenshot_boundary_and_oserror(client, engine, graph, settings, monkeypatch, tmp_path):
    outside = tmp_path / "secret.png"
    outside.write_bytes(b"keep")
    cross_account, cross_ref = shot(settings, "other-account")
    wrong_dir = settings.artifacts_dir / graph.account / "keep.png"
    wrong_dir.parent.mkdir(parents=True, exist_ok=True)
    wrong_dir.write_bytes(b"keep")
    for index, ref in enumerate([str(outside), "../../secret.png", cross_ref, f"{graph.account}/keep.png"]):
        jid = add_job(engine, graph, ref=ref, slot=str(index))
        assert client.delete(f"/api/jobs/{jid}").status_code == 204
    assert outside.exists() and cross_account.exists() and wrong_dir.exists()
    path, ref = shot(settings, graph.account)
    jid = add_job(engine, graph, ref=ref, slot="locked")
    original_unlink = Path.unlink

    def locked_unlink(self, *args, **kwargs):
        if self == path.resolve():
            raise OSError("locked")
        return original_unlink(self, *args, **kwargs)

    monkeypatch.setattr(Path, "unlink", locked_unlink)
    assert client.delete(f"/api/jobs/{jid}").status_code == 204
    assert path.exists()


def test_commit_failure_keeps_history_and_screenshot(client, engine, graph, settings):
    path, ref = shot(settings, graph.account)
    jid = add_job(engine, graph, ref=ref)
    with Session(engine) as session:
        def reject_commit(_session):
            raise RuntimeError("commit failed")
        event.listen(session, "before_commit", reject_commit)
        with pytest.raises(RuntimeError, match="commit failed"):
            delete_history_job(session, jid, graph.user, settings.artifacts_dir)
        session.rollback()
    assert path.exists()
    with Session(engine) as session:
        assert session.get(SendJob, jid) is not None
        assert len(session.exec(select(SendAttempt)).all()) == 1


def test_review_screenshots_survive_prune_startup_and_scheduler(client, engine, graph, settings):
    path, ref = shot(settings, graph.account, "review.png")
    ordinary, ordinary_ref = shot(settings, graph.account, "ordinary.png")
    jid = add_job(engine, graph, status=JobStatus.UNKNOWN_REQUIRES_REVIEW, ref=ref)
    add_job(engine, graph, ref=ordinary_ref)
    old_mtime = (NOW - timedelta(days=90)).timestamp()
    for file in (path, ordinary):
        os.utime(file, (old_mtime, old_mtime))
    with Session(engine) as session:
        refs = collect_review_artifact_refs(session)
        assert refs == {ref}
    assert prune_old_artifacts(settings.artifacts_dir, 14, now=NOW, protected_refs=refs) == 1
    assert path.exists() and not ordinary.exists()
    # main 的真实 lifespan 必须传保护引用；任务重启恢复不应把 unknown 终裁。
    with TestClient(create_app(settings)):
        assert path.exists()
    scheduler = Scheduler(engine, settings)
    scheduler._maybe_prune_artifacts(NOW)
    assert path.exists()
    with Session(engine) as session:
        job = session.get(SendJob, jid)
        job.status = JobStatus.FAILED_TERMINAL
        session.add(job)
        session.commit()
    scheduler._maybe_prune_artifacts(NOW + timedelta(days=2))
    assert not path.exists()


@pytest.mark.parametrize("model", [ScanTask, IdentityHydrationTask])
def test_delete_account_running_persisted_task_blocked(client, engine, graph, model):
    with Session(engine) as session:
        session.add(model(account_id=graph.account, status=ScanTaskStatus.RUNNING))
        session.commit()
    conflict(client.delete(f"/api/accounts/{graph.account}"), "account_busy")


@pytest.mark.parametrize("source", ["scan", "hydration", "auto_scan", "send"])
def test_delete_account_runtime_blocked(client, engine, graph, monkeypatch, source):
    manager = client.app.state.browser_manager
    # 在 lifespan 关闭前恢复轻量替身，避免真实 aclose 尝试持久化替身进度。
    with monkeypatch.context() as patch:
        if source == "auto_scan":
            patch.setattr(client.app.state.scheduler, "_auto_scan_running", {graph.account})
        else:
            name = {"scan": "_scan_progress", "hydration": "_identity_hydration_progress", "send": "_send_progress"}[source]
            patch.setattr(manager, name, {graph.account: SimpleNamespace(status="running", account_id=graph.account)})
        conflict(client.delete(f"/api/accounts/{graph.account}"), "account_busy")


def test_cleanup_then_delete_account_clears_task_foreign_keys(client, engine, graph, settings):
    add_job(engine, graph)
    assert client.delete(f"/api/targets/{graph.target}").status_code == 204
    with Session(engine) as session:
        for model in (ScanTask, IdentityHydrationTask):
            for status in (ScanTaskStatus.COMPLETED, ScanTaskStatus.FAILED, ScanTaskStatus.INTERRUPTED, ScanTaskStatus.CANCELLED):
                session.add(model(account_id=graph.account, status=status))
        session.add(SendSchedule(account_id=graph.account, business_date=OLD_DATE))
        session.commit()
    result = client.post("/api/jobs/cleanup", json={"accountId": graph.account}).json()
    assert result["deletedCount"] == 1
    assert client.delete(f"/api/accounts/{graph.account}").status_code == 204
    with Session(engine) as session:
        assert session.get(Account, graph.account) is None
        for model in (ScanTask, IdentityHydrationTask, SendSchedule, ContractTarget, SendJob, SendAttempt):
            assert session.exec(select(model)).all() == []


def test_direct_delete_account_without_runtime(client, engine, graph, settings):
    assert client.delete(f"/api/targets/{graph.target}").status_code == 204
    with Session(engine) as session:
        delete_account(session, graph.account, settings, graph.user)
        assert session.get(Account, graph.account) is None


def test_busy_helper_accepts_missing_components_and_completed_progress():
    assert collect_busy_send_account_ids() == set()
    assert collect_busy_send_account_ids(SimpleNamespace()) == set()
    state = SimpleNamespace(browser_manager=SimpleNamespace(_send_progress={
        "old": {"status": "completed"}, "busy": {"status": "running"},
    }), scheduler=SimpleNamespace(running_accounts={"scheduled"}))
    assert collect_busy_send_account_ids(state) == {"busy", "scheduled"}


@pytest.mark.parametrize("status", [JobStatus.SENDING, JobStatus.CONFIRMING, JobStatus.OPENING_CHAT, JobStatus.LEASED])
def test_crash_intermediate_screenshots_survive_long_downtime_startup_and_tick(
    client, engine, graph, settings, status
):
    """长时间停机重启与首轮 tick 恢复前，中间态任务（sending/confirming 等）现场截图不得被误删。"""
    import asyncio
    from app.models import ScheduleStatus

    path, ref = shot(settings, graph.account, f"crash-{status.value}.png")
    jid = add_job(engine, graph, status=status, ref=ref)
    with Session(engine) as session:
        session.add(SendSchedule(
            account_id=graph.account,
            business_date=OLD_DATE,
            status=ScheduleStatus.LEASED,
            lease_owner="crashed-worker",
            lease_expires_at=(NOW - timedelta(days=30)).replace(tzinfo=None),
        ))
        session.commit()
    old_mtime = (NOW - timedelta(days=90)).timestamp()
    os.utime(path, (old_mtime, old_mtime))

    with TestClient(create_app(settings)):
        assert path.exists()

    scheduler = Scheduler(engine, settings)
    asyncio.run(scheduler.tick(NOW.replace(tzinfo=None)))
    assert path.exists()
    with Session(engine) as session:
        assert session.get(SendJob, jid).status == JobStatus.UNKNOWN_REQUIRES_REVIEW


def test_delete_account_blocks_active_login_flow_and_shares_operation_lock(client, engine, graph):
    from app.execution.browser_manager import LoginFlow

    assert client.delete(f"/api/targets/{graph.target}").status_code == 204
    manager = client.app.state.browser_manager
    assert client.app.state.operation_lock is manager._operation_lock

    manager._flows[graph.account] = LoginFlow(account_id=graph.account, state="waiting_scan")
    try:
        conflict(client.delete(f"/api/accounts/{graph.account}"), "account_busy")
    finally:
        manager._flows.pop(graph.account, None)


def test_force_template_blocks_running_send_target_override(client, engine, graph, monkeypatch):
    with Session(engine) as session:
        unbound_tpl = MessageTemplate(user_id=graph.user, name="临时指定模板", content="hi")
        session.add(unbound_tpl)
        session.commit()
        tid = unbound_tpl.id
    monkeypatch.setattr(
        client.app.state.browser_manager,
        "_send_progress",
        {graph.account: SimpleNamespace(status="running", account_id=graph.account, template_id_override=tid)},
    )
    conflict(client.delete(f"/api/templates/{tid}"), "template_in_use")
    body = conflict(client.delete(f"/api/templates/{tid}?force=true"), "template_in_flight")
    assert body["references"]["busyAccounts"] == 1


def test_failed_retryable_screenshot_survives_startup_and_scheduler_prune(
    client, engine, graph, settings
):
    """FAILED_RETRYABLE 属于未结束任务，其过期诊断截图在启动与定期清理中均受保护。"""
    import asyncio

    path, ref = shot(settings, graph.account, "retryable-evidence.png")
    add_job(engine, graph, status=JobStatus.FAILED_RETRYABLE, ref=ref)
    old_mtime = (NOW - timedelta(days=90)).timestamp()
    os.utime(path, (old_mtime, old_mtime))

    with Session(engine) as session:
        assert ref in collect_review_artifact_refs(session)
    with TestClient(create_app(settings)):
        assert path.exists()

    scheduler = Scheduler(engine, settings)
    asyncio.run(scheduler.tick(NOW.replace(tzinfo=None)))
    assert path.exists()




def test_screenshot_estimate_skips_expired_invalid_and_retained_aliases(client, engine, graph, settings):
    path, ref = shot(settings, graph.account, "retained.png")
    for i, artifact in enumerate([ref, "../../outside.png", f"{graph.account}/shots/gone.png"]):
        add_job(engine, graph, slot=f"preview-{i}", ref=artifact)
    add_job(engine, graph, slot="keep", ref=ref.replace("/", "\\"), status=JobStatus.UNKNOWN_REQUIRES_REVIEW)
    preview = client.post("/api/jobs/cleanup", json={"dryRun": True}).json()
    assert preview["matchedCount"] == 3 and preview["estimatedScreenshots"] == 0
    assert path.is_file()
    assert client.post("/api/jobs/cleanup", json={}).json()["cleanedScreenshots"] == 0
    assert path.is_file()
