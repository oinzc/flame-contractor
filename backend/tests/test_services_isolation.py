from datetime import date

import pytest
from sqlalchemy import event
from sqlmodel import Session, select

from app.models import Account, ContractTarget, JobStatus, SendJob, User
from app.schemas import TargetBatchCreate
from app.services import create_targets_batch, get_dashboard


def test_dashboard_jobs_are_tenant_scoped(engine):
    with Session(engine) as session:
        owners = [User(username=name, password_hash="test") for name in ("owner", "foreign", "empty")]
        session.add_all(owners)
        session.flush()
        for owner, statuses in zip(owners, ((JobStatus.SUCCEEDED,), (JobStatus.SUCCEEDED, JobStatus.SCHEDULED, JobStatus.UNKNOWN_REQUIRES_REVIEW))):
            account = Account(user_id=owner.id, display_name="account")
            session.add(account)
            session.flush()
            target = ContractTarget(account_id=account.id, nickname_snapshot="friend")
            session.add(target)
            session.flush()
            for status in statuses:
                session.add(SendJob(
                    account_id=account.id,
                    target_id=target.id,
                    status=status,
                    message_slot_id=status.value,
                    business_date=date.today(),
                ))
        session.commit()
        local = get_dashboard(session, owners[0].id)
        assert (local.today_succeeded, local.today_pending, local.needs_attention) == (1, 0, 0)
        empty = get_dashboard(session, owners[2].id)
        assert (empty.today_succeeded, empty.today_pending, empty.needs_attention) == (0, 0, 0)


def test_target_batch_prefetches_and_commits_once(engine):
    with Session(engine) as session:
        owner = User(username="owner", password_hash="test")
        session.add(owner)
        session.flush()
        account = Account(user_id=owner.id, display_name="account")
        session.add(account)
        session.commit()
        payload = TargetBatchCreate(account_id=account.id, items=[
            {"nickname": "Alice", "streakDays": 8},
            {"nickname": "Bob"},
            {"nickname": "Alice", "sparkDays": 20},
        ])
        owner_id = owner.id
        commits = []
        selects = []

        def record(connection, cursor, statement, parameters, context, executemany):
            if statement.startswith("SELECT") and "FROM contract_target" in statement:
                selects.append(statement)

        def record_commit(connection):
            commits.append(connection)

        event.listen(engine, "before_cursor_execute", record)
        event.listen(engine, "commit", record_commit)
        try:
            result = create_targets_batch(session, payload, owner_id)
        finally:
            event.remove(engine, "before_cursor_execute", record)
            event.remove(engine, "commit", record_commit)
        assert result.created == ["Alice", "Bob"]
        assert result.refreshed == ["Alice"]
        assert len(selects) == len(commits) == 1
        alice = session.exec(select(ContractTarget).where(ContractTarget.nickname_snapshot == "Alice")).one()
        assert (alice.streak_days, alice.spark_days) == (8, 20)


def test_batch_savepoints_are_inside_outer_sqlite_transaction(engine, monkeypatch):
    with Session(engine) as session:
        owner = User(username="owner", password_hash="test")
        session.add(owner)
        session.flush()
        account = Account(user_id=owner.id, display_name="account")
        session.add(account)
        session.commit()
        payload = TargetBatchCreate(account_id=account.id, items=[{"nickname": "Alice"}])
        owner_id = owner.id

        def fail_commit():
            raise RuntimeError("refuse outer commit")

        monkeypatch.setattr(session, "commit", fail_commit)
        with pytest.raises(RuntimeError, match="refuse outer commit"):
            create_targets_batch(session, payload, owner_id)
    with Session(engine) as session:
        assert session.exec(select(ContractTarget)).all() == []
