from pathlib import Path
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response, status
from fastapi.responses import FileResponse
from sqlmodel import Session, select

from ..core.database import SessionDep
from ..models import Account, ScanTask
from ..schemas import (
    DryRunRead,
    IdentityHydrationProgressRead,
    IdentityHydrationStart,
    LoginStatusRead,
    LoginVerificationActionRead,
    LoginVerificationCodeIn,
    LoginVerificationOptionsRead,
    LoginVerificationSelectIn,
    ScanChatsRead,
    ScanHistoryRead,
    ScanProgressRead,
    SelectorProbeRead,
    SendPreviewRead,
    SendProgressRead,
    SendRead,
    SendTargetPayload,
)
from ..services import send_preview
from ..scan_reconciliation import parse_reconciliation
from .deps import CurrentUser, get_current_user

router = APIRouter(prefix="/accounts/{account_id}", tags=["execution"])


def _require_account(session: Session, account_id: str, user_id: str) -> None:
    account = session.get(Account, account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="账号不存在")


def _authorize_execution_account(account_id: str, request: Request) -> str:
    with Session(request.app.state.engine) as session:
        user = get_current_user(request, session)
        _require_account(session, account_id, user.id)
    return account_id


ExecutionAccount = Annotated[str, Depends(_authorize_execution_account)]


@router.post("/login", response_model=LoginStatusRead, status_code=status.HTTP_202_ACCEPTED)
async def start_login(
    account_id: ExecutionAccount, request: Request
) -> dict:
    manager = request.app.state.browser_manager
    return await manager.start_login(account_id)


@router.get("/login", response_model=LoginStatusRead)
async def read_login(
    account_id: ExecutionAccount, request: Request
) -> dict:
    manager = request.app.state.browser_manager
    return await manager.login_status(account_id)


@router.post("/login/cancel", response_model=LoginStatusRead)
async def cancel_login(
    account_id: ExecutionAccount, request: Request
) -> dict:
    manager = request.app.state.browser_manager
    return await manager.cancel_login(account_id)


@router.post("/dry-run", response_model=DryRunRead)
async def dry_run(
    account_id: ExecutionAccount, request: Request
) -> dict:
    manager = request.app.state.browser_manager
    return await manager.run_dry_run(account_id)


@router.post("/probe-selectors", response_model=SelectorProbeRead)
async def probe_account_selectors(
    account_id: ExecutionAccount, request: Request
) -> dict:
    """只读执行当前账号抖音聊天页的关键选择器与表情面板体检，绝不发送任何消息。"""
    manager = request.app.state.browser_manager
    return await manager.probe_selectors(account_id)


@router.post("/scan-chats", response_model=ScanChatsRead)
async def scan_chats(
    account_id: ExecutionAccount, request: Request
) -> dict:
    """兼容旧客户端的同步扫描接口。控制台使用下面的后台任务接口。"""
    manager = request.app.state.browser_manager
    return await manager.scan_chats(account_id)


@router.post(
    "/scan-chats/start",
    response_model=ScanProgressRead,
    status_code=status.HTTP_202_ACCEPTED,
)
async def start_scan_chats(
    account_id: ExecutionAccount, request: Request
) -> dict:
    """发起后台会话扫描；前端可切换页面后继续轮询进度。"""
    manager = request.app.state.browser_manager
    return await manager.start_scan_chats(account_id)


@router.get("/scan-chats/progress", response_model=ScanProgressRead)
def read_scan_chats_progress(
    account_id: str,
    request: Request,
    session: SessionDep,
    user: CurrentUser,
    task_id: str = Query(..., alias="taskId"),
) -> dict:
    """读取后台会话扫描进度与完成后的扫描结果。"""
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    return manager.scan_chats_progress(account_id, task_id)


@router.post("/scan-chats/cancel", response_model=ScanProgressRead)
async def cancel_scan_chats(
    account_id: ExecutionAccount,
    request: Request,
    task_id: str = Query(..., alias="taskId"),
) -> dict:
    """取消后台会话扫描；保留已发现结果，供查看或手动导入。"""
    manager = request.app.state.browser_manager
    return await manager.cancel_scan_chats(account_id, task_id)


@router.get("/scan-chats/latest", response_model=ScanProgressRead | None)
def read_latest_scan_chats(
    account_id: str,
    request: Request,
    session: SessionDep,
    user: CurrentUser,
) -> dict | None:
    """读取最近一次扫描快照；后端重启后仍可恢复任务坞。"""
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    return manager.latest_scan_chats(account_id)


@router.get("/scan-chats/history", response_model=list[ScanHistoryRead])
def read_scan_chats_history(
    account_id: str,
    session: SessionDep,
    user: CurrentUser,
    limit: int = Query(10, ge=1, le=20),
) -> list[dict]:
    """读取最近扫描的轻量对账历史，不返回完整会话条目。"""
    _require_account(session, account_id, user.id)
    tasks = session.exec(
        select(ScanTask)
        .where(ScanTask.account_id == account_id)
        .order_by(ScanTask.started_at.desc(), ScanTask.updated_at.desc())
        .limit(limit)
    ).all()
    return [
        {
            "task_id": task.id,
            "account_id": task.account_id,
            "source": task.source,
            "status": task.status.value if hasattr(task.status, "value") else task.status,
            "total": task.total,
            "completed": task.completed,
            "overall": task.overall,
            "detail": task.detail,
            "started_at": task.started_at,
            "finished_at": task.finished_at,
            "reconciliation": parse_reconciliation(task.reconciliation_json),
        }
        for task in tasks
    ]


@router.post(
    "/identity-hydration/start",
    response_model=IdentityHydrationProgressRead,
    status_code=status.HTTP_202_ACCEPTED,
)
async def start_identity_hydration(
    account_id: ExecutionAccount,
    payload: IdentityHydrationStart,
    request: Request,
) -> dict:
    """为已存在的普通好友补采稳定身份；只打开会话，不发送消息。"""
    manager = request.app.state.browser_manager
    return await manager.start_identity_hydration(account_id, payload.target_ids)


@router.get(
    "/identity-hydration/progress",
    response_model=IdentityHydrationProgressRead,
)
def read_identity_hydration_progress(
    account_id: str,
    request: Request,
    session: SessionDep,
    user: CurrentUser,
    task_id: str = Query(..., alias="taskId"),
) -> dict:
    """读取身份补采进度；切换页面或刷新后仍可继续查看。"""
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    return manager.identity_hydration_progress(account_id, task_id)


@router.post(
    "/identity-hydration/cancel",
    response_model=IdentityHydrationProgressRead,
)
async def cancel_identity_hydration(
    account_id: ExecutionAccount,
    request: Request,
    task_id: str = Query(..., alias="taskId"),
) -> dict:
    """取消身份补采；已完成的安全回填保留。"""
    manager = request.app.state.browser_manager
    return await manager.cancel_identity_hydration(account_id, task_id)


@router.get(
    "/identity-hydration/latest",
    response_model=IdentityHydrationProgressRead | None,
)
def read_latest_identity_hydration(
    account_id: str,
    request: Request,
    session: SessionDep,
    user: CurrentUser,
) -> dict | None:
    """读取最近一次身份补采快照；用于前端刷新后恢复任务坞。"""
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    return manager.latest_identity_hydration(account_id)


@router.get("/send/preview", response_model=SendPreviewRead)
def read_send_preview(
    account_id: str, session: SessionDep, user: CurrentUser
) -> dict:
    _require_account(session, account_id, user.id)
    return send_preview(session, account_id, user.id)


@router.get("/send/progress", response_model=SendProgressRead)
def read_send_progress(
    account_id: str, request: Request, session: SessionDep, user: CurrentUser
) -> dict:
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    return manager.send_progress(account_id)


@router.post("/send", response_model=SendRead)
async def send_now(
    account_id: ExecutionAccount,
    request: Request,
    force: bool = Query(
        False,
        description="手动强制发送时绕过今日已成功记录；不绕过身份核验和未知结果保护",
    ),
) -> dict:
    manager = request.app.state.browser_manager
    return await manager.run_send(account_id, force=force)


@router.post("/targets/{target_id}/send", response_model=SendRead)
async def send_target_now(
    account_id: ExecutionAccount,
    target_id: str,
    payload: SendTargetPayload,
    request: Request,
) -> dict:
    """对单个好友强制发送：选模板或直接输入文本（二选一）。始终绕过当天成功记录。"""
    manager = request.app.state.browser_manager
    return await manager.send_target(
        account_id,
        target_id,
        template_id=payload.template_id,
        content=payload.content,
    )


# ---------------------------------------------------------------- M8-4 截图扫码登录


@router.post("/login/qr", response_model=LoginStatusRead, status_code=status.HTTP_202_ACCEPTED)
async def start_qr_login(
    account_id: ExecutionAccount, request: Request
) -> dict:
    """headless 截图扫码登录：不弹有头窗口，前端轮询 /login/qr/image 展示二维码。"""
    manager = request.app.state.browser_manager
    return await manager.start_qr_login(account_id)


@router.get("/login/qr", response_model=LoginStatusRead)
def read_qr_login(
    account_id: str, request: Request, session: SessionDep, user: CurrentUser
) -> dict:
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    return manager.qr_login_status(account_id)


@router.post("/login/qr/cancel", response_model=LoginStatusRead)
async def cancel_qr_login(
    account_id: ExecutionAccount, request: Request
) -> dict:
    manager = request.app.state.browser_manager
    return await manager.cancel_login(account_id)


@router.get(
    "/login/verify/options",
    response_model=LoginVerificationOptionsRead,
)
async def read_login_verification_options(
    account_id: ExecutionAccount, request: Request
) -> dict:
    """读取「身份验证」弹窗当前可见的验证方式（仅验证等待中的流程可用）。"""
    manager = request.app.state.browser_manager
    try:
        return await manager.verification_options(account_id)
    except LookupError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc


@router.post(
    "/login/verify/select",
    response_model=LoginVerificationActionRead,
)
async def select_login_verification_option(
    account_id: ExecutionAccount,
    payload: LoginVerificationSelectIn,
    request: Request,
) -> dict:
    """在「身份验证」弹窗里点选某个验证方式（按可见文案匹配）。"""
    manager = request.app.state.browser_manager
    try:
        return await manager.click_verification_option(account_id, payload.option)
    except LookupError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@router.post("/login/verify/code", response_model=LoginVerificationActionRead)
async def submit_login_verification_code(
    account_id: ExecutionAccount,
    payload: LoginVerificationCodeIn,
    request: Request,
) -> dict:
    """把验证码填进弹窗输入框并提交（通用驱动，失败如实上报）。"""
    manager = request.app.state.browser_manager
    try:
        return await manager.submit_verification_code(account_id, payload.code)
    except LookupError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@router.post("/login/verify/resend", response_model=LoginVerificationActionRead)
async def resend_login_verification_code(
    account_id: ExecutionAccount,
    request: Request,
) -> dict:
    """在「身份验证」短信输入框状态下触发获取/重新发送验证码。"""
    manager = request.app.state.browser_manager
    try:
        return await manager.resend_verification_code(account_id)
    except LookupError as exc:
        raise HTTPException(status_code=404, detail=str(exc)) from exc
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@router.get("/login/qr/image")
def read_qr_image(
    account_id: str, request: Request, session: SessionDep, user: CurrentUser
):
    _require_account(session, account_id, user.id)
    manager = request.app.state.browser_manager
    path = manager.qr_image_path(account_id)
    file_path = Path(path) if path else None
    if file_path is None or not file_path.exists():
        raise HTTPException(status_code=404, detail="二维码截图尚未生成")
    try:
        stat = file_path.stat()
    except FileNotFoundError:
        raise HTTPException(status_code=404, detail="二维码截图尚未生成") from None
    etag = f'"{stat.st_mtime_ns}-{stat.st_size}"'
    raw_inm = request.headers.get("if-none-match", "")
    if raw_inm and any(
        token.strip().removeprefix("W/") == etag for token in raw_inm.split(",")
    ):
        return Response(
            status_code=status.HTTP_304_NOT_MODIFIED,
            headers={"ETag": etag, "Cache-Control": "no-store"},
        )
    return FileResponse(
        file_path,
        media_type="image/png",
        headers={"ETag": etag, "Cache-Control": "no-store"},
    )
