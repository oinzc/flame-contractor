"""M8-2 运行统计：按日聚合、连续成功天数、总体成功率；CSV 导出。"""

import csv
import io
from collections.abc import Iterator
from datetime import date, timedelta

from fastapi import APIRouter, HTTPException, Query, Request
from fastapi.responses import StreamingResponse
from sqlalchemy import tuple_
from sqlalchemy.engine import Engine
from sqlmodel import Session, func, select
from sqlmodel.sql.expression import SelectOfScalar

from ..core.database import SessionDep
from ..models import Account, JobStatus, SendJob
from .deps import CurrentUser

router = APIRouter(prefix="/stats", tags=["stats"])

_SUCCESS_STATUSES = (JobStatus.SUCCEEDED,)
_FAILED_STATUSES = (JobStatus.FAILED_RETRYABLE, JobStatus.FAILED_TERMINAL)
_UNKNOWN_STATUSES = (JobStatus.UNKNOWN_REQUIRES_REVIEW,)
_DEFAULT_WINDOW_DAYS = 30
_CSV_BATCH_SIZE = 500


def _user_account_ids(
    session: Session, user_id: str, account_id: str | None
) -> SelectOfScalar[str]:
    ids = select(Account.id).where(Account.user_id == user_id)
    if account_id is not None:
        ids = ids.where(Account.id == account_id)
        if session.exec(ids).first() is None:
            raise HTTPException(status_code=404, detail="账号不存在")
    return ids


def _daily_rows(
    session: Session, since: date, account_ids: SelectOfScalar[str] | list[str]
) -> list[dict]:
    rows = session.exec(
        select(SendJob.business_date, SendJob.status, func.count())
        .where(SendJob.business_date.between(since, date.today()), SendJob.account_id.in_(account_ids))
        .group_by(SendJob.business_date, SendJob.status)
        .order_by(SendJob.business_date)
    ).all()
    buckets: dict[date, dict] = {}
    for business_date, status, count in rows:
        bucket = buckets.setdefault(
            business_date,
            {"date": business_date, "total": 0, "succeeded": 0, "failed": 0, "unknown": 0},
        )
        bucket["total"] += count
        if status in _SUCCESS_STATUSES:
            bucket["succeeded"] += count
        elif status in _FAILED_STATUSES:
            bucket["failed"] += count
        elif status in _UNKNOWN_STATUSES:
            bucket["unknown"] += count
    return list(buckets.values())


def _success_streaks(daily: list[dict]) -> tuple[int, int]:
    """（当前连续成功天数，最长连续成功天数）。

    一天视为「成功日」当且仅当当日 succeeded ≥ 1 且 failed == 0 且 unknown == 0。
    中间断档（无任务的天）会打断连续。
    """
    current = best = 0
    prev_date: date | None = None
    for row in daily:
        is_success = row["succeeded"] >= 1 and row["failed"] == 0 and row["unknown"] == 0
        consecutive = prev_date is not None and row["date"] == prev_date + timedelta(days=1)
        if is_success:
            current = current + 1 if consecutive else 1
            best = max(best, current)
        else:
            current = 0
        prev_date = row["date"]
    return current, best


@router.get("/summary")
def stats_summary(
    session: SessionDep,
    user: CurrentUser,
    days: int = _DEFAULT_WINDOW_DAYS,
    account_id: str | None = Query(None, alias="accountId"),
) -> dict:
    account_ids = _user_account_ids(session, user.id, account_id)
    window_days = max(1, min(days, 365))
    since = date.today() - timedelta(days=window_days - 1)
    daily = _daily_rows(session, since, account_ids)
    cumulative = session.exec(
        select(func.count(SendJob.id)).where(
            SendJob.account_id.in_(account_ids), SendJob.status == JobStatus.SUCCEEDED
        )
    ).one()
    current_streak, best_streak = _success_streaks(daily)
    total = sum(row["total"] for row in daily)
    succeeded = sum(row["succeeded"] for row in daily)
    return {
        "window_days": window_days,
        "cumulativeSuccesses": cumulative,
        "daily": daily,
        "currentSuccessStreak": current_streak,
        "bestSuccessStreak": best_streak,
        "totalJobs": total,
        "succeededJobs": succeeded,
        "successRate": round(succeeded / total, 4) if total else None,
    }


def _csv_chunks(engine: Engine, account_ids: SelectOfScalar[str]) -> Iterator[str]:
    buffer = io.StringIO()
    writer = csv.writer(buffer)
    writer.writerow(
        ["business_date", "account_id", "target_id", "status", "failure_class",
         "attempt_count", "scheduled_at", "confirmed_at", "message_slot_id"]
    )
    yield buffer.getvalue()

    order_columns = (SendJob.business_date, SendJob.created_at, SendJob.id)
    statement = (
        select(SendJob)
        .where(SendJob.account_id.in_(account_ids))
        .order_by(*order_columns)
        .limit(_CSV_BATCH_SIZE)
    )
    batch_statement = statement
    while True:
        with Session(engine) as session:
            rows = session.exec(batch_statement).all()
        if not rows:
            return
        buffer.seek(0)
        buffer.truncate()
        writer.writerows(
            (
                job.business_date.isoformat(),
                job.account_id,
                job.target_id,
                job.status.value,
                job.failure_class.value if job.failure_class else "",
                job.attempt_count,
                job.scheduled_at.isoformat() if job.scheduled_at else "",
                job.confirmed_at.isoformat() if job.confirmed_at else "",
                job.message_slot_id,
            )
            for job in rows
        )
        yield buffer.getvalue()
        if len(rows) < _CSV_BATCH_SIZE:
            return
        last = rows[-1]
        batch_statement = statement.where(
            tuple_(*order_columns) > tuple_(last.business_date, last.created_at, last.id)
        )


@router.get("/export.csv")
def export_jobs_csv(
    request: Request,
    session: SessionDep,
    user: CurrentUser,
    account_id: str | None = Query(None, alias="accountId"),
) -> StreamingResponse:
    """任务记录 CSV 导出（按业务日期排序，含失败分类与确认时间）。"""
    today = date.today().isoformat()
    return StreamingResponse(
        _csv_chunks(request.app.state.engine, _user_account_ids(session, user.id, account_id)),
        media_type="text/csv; charset=utf-8",
        headers={"Content-Disposition": f'attachment; filename="flame-jobs-{today}.csv"'},
    )
