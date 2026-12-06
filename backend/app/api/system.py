"""系统级控制与更新端点：桌面模式维护排空与 Web/Docker 版本更新查询。"""

from __future__ import annotations

import hmac
from fastapi import APIRouter, HTTPException, Request, status

router = APIRouter(prefix="/system", tags=["system"])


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
