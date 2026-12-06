"""系统级控制与更新端点：桌面模式维护排空与 Web/Docker 版本更新查询。"""

from __future__ import annotations

import hmac
from fastapi import APIRouter, HTTPException, Request, status
from pydantic import BaseModel, ConfigDict, Field

from .deps import CurrentSuperUser, CurrentUser

router = APIRouter(prefix="/system", tags=["system"])


class UpdateSettingsPatch(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    auto_check_enabled: bool | None = Field(default=None, alias="autoCheckEnabled")
    ignored_version: str | None = Field(default=None, alias="ignoredVersion")
    bark_notify_on_update_enabled: bool | None = Field(
        default=None, alias="barkNotifyOnUpdateEnabled"
    )


def _require_desktop_handshake(request: Request) -> None:
    """严格校验桌面模式与本机随机握手令牌（非桌面模式一律 404 隐藏端点）。"""
    settings = request.app.state.settings
    expected = settings.desktop_token
    if not settings.desktop_mode or not expected or len(expected) < 16:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not Found")

    auth = request.headers.get("Authorization", "")
    if not auth.startswith("Bearer "):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="缺少桌面握手令牌",
            headers={"WWW-Authenticate": "Bearer"},
        )
    provided = auth.removeprefix("Bearer ").strip()
    if not hmac.compare_digest(provided, expected):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="桌面握手令牌无效",
        )


@router.post("/maintenance/enter")
def enter_maintenance(request: Request) -> dict[str, object]:
    _require_desktop_handshake(request)
    controller = request.app.state.maintenance_controller
    active = controller.enter()
    return {
        "draining": True,
        "activeTasksCount": active,
    }


@router.post("/maintenance/resume")
def resume_maintenance(request: Request) -> dict[str, object]:
    _require_desktop_handshake(request)
    controller = request.app.state.maintenance_controller
    active = controller.resume()
    return {
        "draining": controller.is_draining,
        "shuttingDown": controller.is_shutting_down,
        "activeTasksCount": active,
    }


@router.post("/maintenance/shutdown", status_code=status.HTTP_202_ACCEPTED)
async def shutdown_maintenance(request: Request) -> dict[str, object]:
    _require_desktop_handshake(request)
    controller = request.app.state.maintenance_controller
    shutdown_hook = getattr(request.app.state, "shutdown_hook", None)
    ok, active = await controller.shutdown_if_idle(shutdown_hook=shutdown_hook)
    if not ok:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=f"仍有 {active} 个进行中的任务尚未完成，暂不可安全退出",
        )
    return {
        "shuttingDown": True,
        "activeTasksCount": 0,
    }


@router.get("/update")
def read_system_update(request: Request, _user: CurrentUser) -> dict[str, object]:
    checker = request.app.state.update_checker
    active = request.app.state.maintenance_controller.active_tasks_count()
    return checker.snapshot(active_tasks_count=active)


@router.post("/update/check")
async def trigger_system_update_check(
    request: Request,
    _user: CurrentSuperUser,
) -> dict[str, object]:
    checker = request.app.state.update_checker
    active = request.app.state.maintenance_controller.active_tasks_count()
    return await checker.check_now(manual=True, active_tasks_count=active)


@router.patch("/update/settings")
def patch_system_update_settings(
    payload: UpdateSettingsPatch,
    request: Request,
    _user: CurrentSuperUser,
) -> dict[str, object]:
    checker = request.app.state.update_checker
    fields = payload.model_fields_set
    clear_ignored = "ignored_version" in fields and payload.ignored_version is None
    checker.update_settings(
        auto_check_enabled=payload.auto_check_enabled if "auto_check_enabled" in fields else None,
        ignored_version=payload.ignored_version if "ignored_version" in fields else None,
        clear_ignored_version=clear_ignored,
        bark_notify_on_update_enabled=(
            payload.bark_notify_on_update_enabled
            if "bark_notify_on_update_enabled" in fields
            else None
        ),
    )
    active = request.app.state.maintenance_controller.active_tasks_count()
    return checker.snapshot(active_tasks_count=active)
