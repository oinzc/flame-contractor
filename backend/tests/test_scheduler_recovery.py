import asyncio
from datetime import datetime, timedelta, timezone

import pytest
from sqlmodel import Session, select

from app.models import (
    Account,
    AttemptStatus,
    ContractTarget,
    FailureClass,
    JobStatus,
    ScheduleStatus,
    SendAttempt,
    SendJob,
    SendSchedule,
)
from app.scheduler import Scheduler
from tests.fakes import create_account
from tests.test_scheduler import make_account, make_clock


NOW = datetime(2026, 8, 27, 13, 0, tzinfo=timezone.utc)


@pytest.mark.parametrize("startup", [True, False])
def test_crash_recovery_covers_sending_jobs_and_running_attempts(engine, startup):
    scheduled = make_account(engine, timezone="UTC")
    orphan = make_account(engine, timezone="UTC")
    live = make_account(engine, timezone="UTC")
    with Session(engine) as session:
        for account in (scheduled, orphan, live):
            target = ContractTarget(account_id=account.id, nickname_snapshot="好友")
            session.add(target)
            session.flush()
            job = SendJob(
                account_id=account.id,
                target_id=target.id,
                business_date=NOW.date(),
                message_slot_id="slot",
                status=JobStatus.CONFIRMING,
            )
            session.add(job)
            session.flush()
            session.add(SendAttempt(job_id=job.id, attempt_no=1))
            if account is orphan:
                continue
            session.add(SendSchedule(
                account_id=account.id,
                business_date=NOW.date(),
                status=ScheduleStatus.SENDING,
                lease_expires_at=NOW + timedelta(seconds=1 if startup else -1),
            ))
        session.commit()

    scheduler = Scheduler(engine, None, clock=make_clock(NOW))
    scheduler._running.add(live.id)

    async def recover():
        if startup:
            scheduler.start()
            await scheduler.stop()
        else:
            await scheduler.tick()

    asyncio.run(recover())
    with Session(engine) as session:
        schedules = {row.account_id: row for row in session.exec(select(SendSchedule))}
        jobs = {row.account_id: row for row in session.exec(select(SendJob))}
        attempts = {row.job_id: row for row in session.exec(select(SendAttempt))}
        assert schedules[scheduled.id].status == ScheduleStatus.UNKNOWN_REQUIRES_REVIEW
        assert schedules[live.id].status == ScheduleStatus.SENDING
        recovered = (scheduled, orphan) if startup else (scheduled,)
        for account in recovered:
            job = jobs[account.id]
            assert job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW
            attempt = attempts[job.id]
            assert attempt.status == AttemptStatus.FAILED
            assert attempt.failure_class == FailureClass.UNKNOWN_OUTCOME
            assert attempt.finished_at is not None
        assert jobs[live.id].status == JobStatus.CONFIRMING
        assert attempts[jobs[live.id].id].status == AttemptStatus.RUNNING


def test_disabled_due_account_cannot_abort_other_accounts(engine):
    disabled = make_account(engine, enabled=False, timezone="UTC")
    healthy = make_account(engine, timezone="UTC", send_time_hhmm="13:00")
    with Session(engine) as session:
        session.add(SendSchedule(account_id=disabled.id, business_date=NOW.date(), scheduled_at=NOW))
        session.commit()
    calls = []

    async def send(account_id):
        calls.append(account_id)
        return {"overall": "ok"}

    scheduler = Scheduler(engine, None, send_account=send, clock=make_clock(NOW))

    async def run():
        await scheduler.tick()
        await scheduler.wait_idle()

    asyncio.run(run())
    with Session(engine) as session:
        status = {row.account_id: row.status for row in session.exec(select(SendSchedule))}
    assert status == {disabled.id: ScheduleStatus.SKIPPED, healthy.id: ScheduleStatus.SUCCEEDED}
    assert calls == [healthy.id]


@pytest.mark.parametrize("window,expected_calls", [(('20:00', '22:00'), 0), (('22:00', '02:00'), 1)])
def test_yesterday_failed_only_dispatches_inside_its_own_cross_midnight_window(engine, window, expected_calls):
    now = datetime(2026, 8, 28, 1, 0, tzinfo=timezone.utc)
    previous_day = now.date() - timedelta(days=1)
    account = make_account(engine, timezone="UTC", send_window_start=window[0], send_window_end=window[1])
    with Session(engine) as session:
        schedule = SendSchedule(
            account_id=account.id,
            business_date=previous_day,
            scheduled_at=now - timedelta(hours=3),
            status=ScheduleStatus.FAILED,
        )
        session.add(schedule)
        session.commit()
        schedule_id = schedule.id
    calls = []

    async def send(account_id, *, exclude_scheduled=False, business_date=None):
        calls.append((account_id, business_date))
        return {"overall": "ok"}

    scheduler = Scheduler(engine, None, send_account=send, clock=make_clock(now))

    async def run():
        await scheduler.tick()
        await scheduler.wait_idle()

    asyncio.run(run())
    assert calls == [(account.id, previous_day)] * expected_calls
    with Session(engine) as session:
        assert session.get(SendSchedule, schedule_id).status == (
            ScheduleStatus.SUCCEEDED if expected_calls else ScheduleStatus.SKIPPED
        )


def test_exhausted_failed_schedule_survives_scheduler_restart(engine):
    account = make_account(engine, timezone="UTC", send_time_hhmm="13:00")
    with Session(engine) as session:
        session.add(SendSchedule(
            account_id=account.id, business_date=NOW.date(), scheduled_at=NOW,
            status=ScheduleStatus.FAILED, attempt_count=2,
        ))
        session.commit()
    calls = []

    async def send(account_id):
        calls.append(account_id)
        return {"overall": "ok"}

    restarted = Scheduler(engine, None, send_account=send, clock=make_clock(NOW))

    async def run():
        await restarted.tick()
        await restarted.wait_idle()

    asyncio.run(run())
    assert calls == []
    with Session(engine) as session:
        assert session.exec(select(SendSchedule)).one().status == ScheduleStatus.FAILED


def test_exact_target_does_not_block_another_accounts_batch(engine):
    exact = make_account(engine, timezone="UTC", send_time_hhmm="13:00")
    other = make_account(engine, timezone="UTC", send_time_hhmm="13:00")
    with Session(engine) as session:
        session.add(ContractTarget(account_id=exact.id, nickname_snapshot="好友", send_time_hhmm="13:00"))
        session.commit()
    target_started = asyncio.Event()
    release_target = asyncio.Event()
    other_sent = asyncio.Event()

    async def send_targets(account_id, target_ids):
        target_started.set()
        await release_target.wait()
        return {"overall": "ok"}

    async def send_account(account_id):
        assert account_id != exact.id or release_target.is_set()
        if account_id == other.id:
            other_sent.set()
        return {"overall": "ok"}

    scheduler = Scheduler(
        engine, None, send_account=send_account, send_targets=send_targets,
        clock=make_clock(NOW), max_concurrent_sends=2,
    )

    async def run():
        tick = asyncio.create_task(scheduler.tick())
        try:
            await asyncio.wait_for(target_started.wait(), timeout=5)
            await asyncio.wait_for(other_sent.wait(), timeout=0.25)
            assert not release_target.is_set()
            await tick
        finally:
            release_target.set()
            await tick
            await scheduler.wait_idle()

    asyncio.run(run())


def test_scheduler_api_filters_scans_and_running_accounts_by_owner(client):
    own = create_account(client)
    assert client.post("/api/auth/users", json={"username": "other", "password": "test-pass-123"}).status_code == 201
    auth = client.post("/api/auth/login", json={"username": "other", "password": "test-pass-123"}).json()
    headers = {"Authorization": f"Bearer {auth['token']}"}
    other = client.post("/api/accounts", json={"displayName": "Other"}, headers=headers).json()
    scheduler = client.app.state.scheduler
    scheduler._running.add(own["id"])
    scheduler._running.add(other["id"])
    try:
        response = client.get("/api/scheduler")
        assert response.status_code == 200
        payload = response.json()
        assert payload["runningAccounts"] == [own["id"]]
        assert {item["accountId"] for item in payload["autoScans"]} == {own["id"]}
    finally:
        scheduler._running.discard(own["id"])
        scheduler._running.discard(other["id"])
