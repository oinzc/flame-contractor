from datetime import datetime
from zoneinfo import ZoneInfo

from fastapi import APIRouter, HTTPException, Request, status
from sqlmodel import select

from ..core.database import SessionDep
from ..execution.browser_runtime import detect_browser_runtime
from ..models import Account, SendSchedule
from ..schemas import (
    BrowserRuntimeRead,
    NotificationTestRead,
    SchedulerSettingsPatch,
    SchedulerStatusRead,
    SendScheduleRead,
)
from .deps import CurrentUser

router = APIRouter(prefix="/scheduler", tags=["scheduler"])


def _today_schedules(
    session: SessionDep, scheduler, accounts: list[Account]
) -> list[SendScheduleRead]:
    """聚合当前用户各账号今日的调度计划（按账号本地时区的 business_date）。"""
    if not accounts:
        return []
    target_date_by_account = {
        account.id: datetime.now(ZoneInfo(account.timezone)).date()
        for account in accounts
    }
    dates = set(target_date_by_account.values())
    rows = session.exec(
        select(SendSchedule).where(
            SendSchedule.account_id.in_(list(target_date_by_account.keys())),
            SendSchedule.business_date.in_(dates),
        )
    ).all()
    records = [
        SendScheduleRead.model_validate(row)
        for row in rows
        if target_date_by_account.get(row.account_id) == row.business_date
    ]
    records.sort(key=lambda r: (r.account_id, r.business_date))
    return records


def _scheduler_read(
    request: Request, session: SessionDep, user_id: str
) -> SchedulerStatusRead:
    scheduler = request.app.state.scheduler
    settings = request.app.state.settings
    auto_scan_status = getattr(scheduler, "auto_scan_status", None)
    accounts = list(session.exec(select(Account).where(Account.user_id == user_id)).all())
    owned_ids = {account.id for account in accounts}
    runtime = detect_browser_runtime(explicit_executable=settings.browser_executable)
    raw_scans = auto_scan_status(account_ids=owned_ids) if callable(auto_scan_status) else []
    scoped_scans = [
        item for item in raw_scans if item.get("account_id") in owned_ids
    ]
    return SchedulerStatusRead(
        enabled=scheduler.enabled,
        paused=scheduler.paused,
        running_accounts=sorted(
            account_id for account_id in scheduler.running_accounts if account_id in owned_ids
        ),
        today_schedules=_today_schedules(session, scheduler, accounts),
        auto_scan_interval_hours=getattr(scheduler, "auto_scan_interval_hours", 24),
        scheduled_always_send=getattr(scheduler, "scheduled_always_send", False),
        scheduled_skip_official_lit_today=getattr(
            scheduler, "scheduled_skip_official_lit_today", False
        ),
        fixed_time_grace_minutes=getattr(scheduler, "fixed_time_grace_minutes", 30),
        bark_configured=bool(getattr(scheduler, "notifier_enabled", False)),
        bark_alerts_enabled=getattr(scheduler, "bark_alerts_enabled", True),
        bark_masked_url=getattr(scheduler, "bark_masked_url", None),
        bark_source=getattr(scheduler, "bark_source", "none"),
        browser_runtime=BrowserRuntimeRead(
            ready=runtime.ready,
            kind=runtime.kind,
            label=runtime.label,
        ),
        auto_scans=scoped_scans,
    )


@router.get("", response_model=SchedulerStatusRead)
def read_scheduler_status(
    request: Request, session: SessionDep, user: CurrentUser
) -> SchedulerStatusRead:
    return _scheduler_read(request, session, user.id)


@router.patch("/settings", response_model=SchedulerStatusRead)
def update_scheduler_settings(
    request: Request,
    session: SessionDep,
    payload: SchedulerSettingsPatch,
    user: CurrentUser,
) -> SchedulerStatusRead:
    """按需更新调度与通知设置：只应用请求里显式给出的字段。"""
    scheduler = request.app.state.scheduler
    provided = payload.model_fields_set
    if {"bark_url", "bark_alerts_enabled"} & provided and not user.is_superuser:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="仅平台管理员可修改全局 Bark 推送设置",
        )
    if "bark_url" in provided:
        try:
            scheduler.update_bark_url(payload.bark_url)
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from exc
    if payload.bark_alerts_enabled is not None:
        scheduler.update_bark_alerts(payload.bark_alerts_enabled)
    if "auto_scan_interval_hours" in provided:
        scheduler.update_auto_scan_interval(payload.auto_scan_interval_hours)
    if "scheduled_always_send" in provided:
        scheduler.update_scheduled_always_send(payload.scheduled_always_send)
    if "scheduled_skip_official_lit_today" in provided:
        scheduler.update_scheduled_skip_official_lit_today(
            payload.scheduled_skip_official_lit_today
        )
    if "fixed_time_grace_minutes" in provided:
        scheduler.update_fixed_time_grace_minutes(payload.fixed_time_grace_minutes)
    return _scheduler_read(request, session, user.id)


@router.post("/pause", response_model=SchedulerStatusRead)
def pause_scheduler(
    request: Request, session: SessionDep, user: CurrentUser
) -> SchedulerStatusRead:
    scheduler = request.app.state.scheduler
    scheduler.pause()
    return _scheduler_read(request, session, user.id)


@router.post("/resume", response_model=SchedulerStatusRead)
def resume_scheduler(
    request: Request, session: SessionDep, user: CurrentUser
) -> SchedulerStatusRead:
    scheduler = request.app.state.scheduler
    scheduler.resume()
    return _scheduler_read(request, session, user.id)


@router.post("/test-notification", response_model=NotificationTestRead)
async def test_scheduler_notification(
    request: Request, user: CurrentUser  # noqa: ARG001
) -> NotificationTestRead:
    """发送一条 Bark 连通性测试推送，返回脱敏诊断结果（不暴露 device_key）。"""
    scheduler = request.app.state.scheduler
    ok, detail = await scheduler.send_test_notification()
    return NotificationTestRead(ok=ok, detail=detail)
