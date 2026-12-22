import re
from collections import defaultdict
from datetime import date, datetime, timezone
from itertools import batched
from pathlib import Path
from zoneinfo import ZoneInfo

from fastapi import HTTPException
from sqlalchemy.exc import IntegrityError
from sqlmodel import Session, delete, func, select, update

from .core.artifacts import ScreenshotState, resolve_shot_artifact
from .core.config import Settings
from .core.conflicts import DeletionConflict
from .core.database import SQLITE_ID_BATCH_SIZE
from .core.runtime import (
    collect_busy_account_ids,
    collect_busy_send_account_ids,
    collect_template_override_busy_accounts,
    runtime_operation_lock,
)
from .execution.message_renderer import render_message
from .execution.pool import choose_pool_item
from .execution.profile_store import remove_profile_dir
from .models import (
    Account,
    AccountStatus,
    AttemptStatus,
    ContractTarget,
    DELETABLE_HISTORY_JOB_STATUSES,
    IdentityHydrationTask,
    JobStatus,
    MessageTemplate,
    ScanTask,
    ScanTaskStatus,
    SendAttempt,
    SendJob,
    SendSchedule,
    TemplatePoolItem,
    TemplateType,
    utc_now,
)
from .schemas import (
    AccountCreate,
    AccountPatch,
    AccountRead,
    AttemptRead,
    BatchTargetItem,
    DashboardSummary,
    JobDetailRead,
    JobRead,
    JobsPageRead,
    JobsCleanupRead,
    JobsCleanupRequest,
    PoolItemIn,
    PoolItemRead,
    TargetCreate,
    TargetBatchCreate,
    TargetBatchRead,
    TargetPatch,
    TargetRead,
    TemplateCreate,
    TemplatePatch,
    TemplateRead,
)
from .streak import should_increment_streak_for_confirmation

TEMPLATE_TOKEN_RE = re.compile(r"\{\{\s*([a-z_]+)\s*\}\}")
ALLOWED_TEMPLATE_VARIABLES = {"target_name", "streak_days", "weekday", "date"}

PENDING_JOB_STATUSES = (
    JobStatus.SCHEDULED,
    JobStatus.LEASED,
    JobStatus.OPENING_CHAT,
    JobStatus.SENDING,
    JobStatus.CONFIRMING,
)

ATTENTION_ACCOUNT_STATUSES = (
    AccountStatus.AUTH_EXPIRED,
    AccountStatus.VERIFICATION_REQUIRED,
    AccountStatus.DOM_BROKEN,
)


def _validate_template_content(content: str) -> None:
    tokens = TEMPLATE_TOKEN_RE.findall(content)
    unknown = sorted({token for token in tokens if token not in ALLOWED_TEMPLATE_VARIABLES})
    if unknown:
        raise HTTPException(status_code=422, detail=f"不支持的模板变量: {', '.join(unknown)}")
    stripped = TEMPLATE_TOKEN_RE.sub("", content)
    if "{" in stripped or "}" in stripped:
        raise HTTPException(status_code=422, detail="模板包含不支持的语法")


# ---------------------------------------------------------------- accounts


def list_accounts(session: Session, user_id: str) -> list[AccountRead]:
    accounts = session.exec(
        select(Account).where(Account.user_id == user_id).order_by(Account.created_at)
    ).all()
    return [AccountRead.model_validate(account) for account in accounts]


def create_account(session: Session, payload: AccountCreate, user_id: str) -> AccountRead:
    existing = session.exec(
        select(Account).where(
            Account.user_id == user_id,
            Account.display_name == payload.display_name,
        )
    ).first()
    if existing:
        raise HTTPException(status_code=409, detail="账号显示名称已存在")

    account = Account(
        user_id=user_id,
        display_name=payload.display_name,
        timezone=payload.timezone,
        send_window_start=payload.send_window_start,
        send_window_end=payload.send_window_end,
        send_time_hhmm=payload.send_time_hhmm,
    )
    session.add(account)
    try:
        session.commit()
    except IntegrityError:
        session.rollback()
        raise HTTPException(status_code=409, detail="账号显示名称已存在") from None
    session.refresh(account)
    return AccountRead.model_validate(account)


def patch_account(
    session: Session, account_id: str, payload: AccountPatch, user_id: str
) -> AccountRead:
    account = session.get(Account, account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="账号不存在")

    data = payload.model_dump(exclude_unset=True)
    if "display_name" in data:
        existing = session.exec(
            select(Account).where(
                Account.user_id == user_id,
                Account.display_name == data["display_name"],
            )
        ).first()
        if existing and existing.id != account_id:
            raise HTTPException(status_code=409, detail="账号显示名称已存在")

    for field, value in data.items():
        setattr(account, field, value)
    account.updated_at = utc_now()

    session.add(account)
    session.commit()
    session.refresh(account)
    return AccountRead.model_validate(account)


def delete_account(
    session: Session, account_id: str, settings: Settings, user_id: str, *, runtime_state=None
) -> None:
    """删除账号。被好友/任务引用时拒绝；无引用物理删除并清理浏览器档案。

    SendSchedule 是调度器每日自动生成的派生数据（非用户数据），随账号一并清除，
    否则账号一经调度便永远无法删除。SendJob 是发送历史（审计数据），保留拦截。
    软删除的好友（deleted_at 非空）不视为「活跃引用」：两者都无引用时才放行，
    放行前会一并清除这些 job-less 的软删行，避免物理删账号触发外键约束。
    """
    with runtime_operation_lock(runtime_state):
        session.expire_all()
        account = session.get(Account, account_id)
        if account is None or account.user_id != user_id:
            raise HTTPException(status_code=404, detail="账号不存在")
        running_tasks = any(
            session.exec(select(model.id).where(
                model.account_id == account_id, model.status == ScanTaskStatus.RUNNING,
            )).first() is not None
            for model in (ScanTask, IdentityHydrationTask)
        )
        if (account.status == AccountStatus.RUNNING or running_tasks
                or account_id in collect_busy_account_ids(runtime_state)):
            raise DeletionConflict("账号正在发送、扫描或补采，请等待完成后再删除", "account_busy")

        target_refs = session.exec(
            select(func.count(ContractTarget.id)).where(
                ContractTarget.account_id == account_id,
                ContractTarget.deleted_at.is_(None),
            )
        ).one()
        job_refs = session.exec(
            select(func.count(SendJob.id)).where(SendJob.account_id == account_id)
        ).one()
        if target_refs or job_refs:
            raise HTTPException(
                status_code=409,
                detail=(
                    f"账号仍有 {target_refs} 个好友、{job_refs} 条发送任务，不能删除；可先停用账号"
                ),
            )

        # 清除 soft-deleted 好友行（此路径下它们必然无 SendJob 引用，否则已被流水线拦截）
        session.execute(
            delete(ContractTarget).where(
                ContractTarget.account_id == account_id,
                ContractTarget.deleted_at.is_not(None),
            )
        )
        session.execute(delete(SendSchedule).where(SendSchedule.account_id == account_id))
        session.execute(delete(ScanTask).where(ScanTask.account_id == account_id))
        session.execute(delete(IdentityHydrationTask).where(IdentityHydrationTask.account_id == account_id))
        session.flush()
        session.delete(account)
        session.commit()
    remove_profile_dir(settings, account_id)


# ---------------------------------------------------------------- templates


def list_templates(session: Session, user_id: str) -> list[TemplateRead]:
    templates = session.exec(
        select(MessageTemplate)
        .where(MessageTemplate.user_id == user_id)
        .order_by(MessageTemplate.created_at)
    ).all()
    pool_items_by_template: dict[str, list[TemplatePoolItem]] = {}
    template_ids = [template.id for template in templates]
    if template_ids:
        items = session.exec(
            select(TemplatePoolItem)
            .where(TemplatePoolItem.template_id.in_(template_ids))
            .order_by(TemplatePoolItem.created_at)
        ).all()
        for item in items:
            pool_items_by_template.setdefault(item.template_id, []).append(item)
    reads: list[TemplateRead] = []
    for template in templates:
        read = TemplateRead.model_validate(template)
        if template.type == TemplateType.POOL:
            read.pool_items = [
                PoolItemRead.model_validate(item)
                for item in pool_items_by_template.get(template.id, [])
            ]
        reads.append(read)
    return reads


def _validate_pool_items(items: list[PoolItemIn]) -> None:
    for item in items:
        if not item.content.strip():
            raise HTTPException(status_code=422, detail="文案池候选不能为空")
        if not 0 <= item.weekday_mask <= 127:
            raise HTTPException(status_code=422, detail="weekday_mask 取值 0-127")


def _validate_template_fields(
    template_type: TemplateType,
    *,
    content: str,
    image_path: str | None,
    sticker_name: str | None,
    pool_items: list[PoolItemIn] | None,
) -> None:
    """按模板类型校验内容字段。create 与 patch 共用，规则只此一份。"""
    if template_type == TemplateType.TEXT:
        if not content or not content.strip():
            raise HTTPException(status_code=422, detail="文本模板内容不能为空")
        _validate_template_content(content)
    elif template_type == TemplateType.IMAGE:
        if not image_path or not image_path.strip():
            raise HTTPException(status_code=422, detail="图片模板必须指定图片路径")
    elif template_type == TemplateType.STICKER:
        if not sticker_name or not sticker_name.strip():
            raise HTTPException(status_code=422, detail="表情模板必须指定表情名称(stickerName)")
    elif template_type == TemplateType.POOL:
        if not pool_items:
            raise HTTPException(status_code=422, detail="文案池模板需要至少一条候选文案")
        _validate_pool_items(pool_items)


def create_template(
    session: Session, payload: TemplateCreate, user_id: str
) -> TemplateRead:
    existing = session.exec(
        select(MessageTemplate).where(
            MessageTemplate.user_id == user_id,
            MessageTemplate.name == payload.name,
        )
    ).first()
    if existing:
        raise HTTPException(status_code=409, detail="模板名称已存在")

    _validate_template_fields(
        payload.type,
        content=payload.content,
        image_path=payload.image_path,
        sticker_name=payload.sticker_name,
        pool_items=payload.pool_items,
    )

    template = MessageTemplate(
        user_id=user_id,
        name=payload.name,
        type=payload.type,
        content=payload.content,
        image_path=payload.image_path,
        sticker_name=payload.sticker_name,
        sticker_label=payload.sticker_label,
        sticker_category=payload.sticker_category,
        sticker_fallback_index=payload.sticker_fallback_index,
    )
    session.add(template)
    session.flush()  # 先取 template.id 再挂文案池候选
    for item in payload.pool_items or []:
        session.add(
            TemplatePoolItem(
                template_id=template.id,
                content=item.content.strip(),
                weekday_mask=item.weekday_mask,
                enabled=item.enabled,
            )
        )
    try:
        session.commit()
    except IntegrityError:
        session.rollback()
        raise HTTPException(status_code=409, detail="模板名称已存在") from None
    session.refresh(template)
    read = TemplateRead.model_validate(template)
    if payload.type == TemplateType.POOL:
        items = session.exec(
            select(TemplatePoolItem)
            .where(TemplatePoolItem.template_id == template.id)
            .order_by(TemplatePoolItem.created_at)
        ).all()
        read.pool_items = [PoolItemRead.model_validate(item) for item in items]
    return read


def _replace_pool_items(
    session: Session, template: MessageTemplate, items: list[PoolItemIn]
) -> None:
    """整体替换文案池候选。content 相同的候选继承 last_used_at，避免轮换节奏被打乱。"""
    old_items = session.exec(
        select(TemplatePoolItem).where(TemplatePoolItem.template_id == template.id)
    ).all()
    last_used_by_content = {item.content: item.last_used_at for item in old_items}
    for item in old_items:
        session.delete(item)
    session.flush()
    for item in items:
        session.add(
            TemplatePoolItem(
                template_id=template.id,
                content=item.content.strip(),
                weekday_mask=item.weekday_mask,
                enabled=item.enabled,
                last_used_at=last_used_by_content.get(item.content.strip()),
            )
        )


# 发送内容相关字段：任一变化都提升版本号，使当日幂等键变化、新文案可重新发送
_TEMPLATE_CONTENT_FIELDS = (
    "content",
    "image_path",
    "sticker_name",
    "sticker_label",
    "sticker_category",
    "sticker_fallback_index",
)


def patch_template(
    session: Session, template_id: str, payload: TemplatePatch, user_id: str
) -> TemplateRead:
    template = session.get(MessageTemplate, template_id)
    if template is None or template.user_id != user_id:
        raise HTTPException(status_code=404, detail="模板不存在")

    fields_set = payload.model_fields_set

    if "name" in fields_set:
        dup = session.exec(
            select(MessageTemplate).where(
                MessageTemplate.user_id == user_id,
                MessageTemplate.name == payload.name,
            )
        ).first()
        if dup and dup.id != template_id:
            raise HTTPException(status_code=409, detail="模板名称已存在")

    # 合并 patch 与库中现值，按模板类型整体校验（防止 patch 后模板进入无效状态）
    merged_content = payload.content if "content" in fields_set else template.content
    merged_image_path = payload.image_path if "image_path" in fields_set else template.image_path
    merged_sticker_name = (
        payload.sticker_name if "sticker_name" in fields_set else template.sticker_name
    )
    new_pool = payload.pool_items if "pool_items" in fields_set else None
    merged_pool = new_pool
    if merged_pool is None and template.type == TemplateType.POOL:
        merged_pool = [
            PoolItemIn(content=item.content, weekday_mask=item.weekday_mask, enabled=item.enabled)
            for item in session.exec(
                select(TemplatePoolItem)
                .where(TemplatePoolItem.template_id == template.id)
                .order_by(TemplatePoolItem.created_at)
            ).all()
        ]

    _validate_template_fields(
        template.type,
        content=merged_content,
        image_path=merged_image_path,
        sticker_name=merged_sticker_name,
        pool_items=merged_pool,
    )

    # 发送内容是否实际变化：变了才 bump version，使当日幂等键变化、新文案可重新发送
    content_changed = any(
        field in fields_set and getattr(payload, field) != getattr(template, field)
        for field in _TEMPLATE_CONTENT_FIELDS
    )
    if template.type == TemplateType.POOL and new_pool is not None:
        old_items = session.exec(
            select(TemplatePoolItem).where(TemplatePoolItem.template_id == template.id)
        ).all()
        old_signature = sorted((i.content, i.weekday_mask, i.enabled) for i in old_items)
        new_signature = sorted(
            (i.content, i.weekday_mask, i.enabled) for i in new_pool
        )
        if old_signature != new_signature:
            content_changed = True

    if new_pool is not None:
        _replace_pool_items(session, template, new_pool)
    for field in fields_set:
        if field == "pool_items":
            continue
        setattr(template, field, getattr(payload, field))
    if content_changed:
        template.version += 1
    template.updated_at = utc_now()

    session.add(template)
    session.commit()
    session.refresh(template)

    read = TemplateRead.model_validate(template)
    if template.type == TemplateType.POOL:
        items = session.exec(
            select(TemplatePoolItem)
            .where(TemplatePoolItem.template_id == template.id)
            .order_by(TemplatePoolItem.created_at)
        ).all()
        read.pool_items = [PoolItemRead.model_validate(item) for item in items]
    return read


def delete_template(
    session: Session, template_id: str, user_id: str, *, force: bool = False, runtime_state=None
) -> None:
    with runtime_operation_lock(runtime_state):
        session.expire_all()
        template = session.get(MessageTemplate, template_id)
        if template is None or template.user_id != user_id:
            raise HTTPException(status_code=404, detail="模板不存在")

        user_account_ids = set(session.exec(select(Account.id).where(Account.user_id == user_id)).all())
        targets = session.exec(select(ContractTarget).where(ContractTarget.template_id == template_id)).all()
        jobs = session.exec(select(SendJob).where(SendJob.template_id == template_id)).all()
        owned_targets = [t for t in targets if t.account_id in user_account_ids]
        owned_jobs = [j for j in jobs if j.account_id in user_account_ids]
        active_targets = [t for t in owned_targets if t.deleted_at is None]
        in_flight_jobs = [j for j in owned_jobs if j.status in PENDING_JOB_STATUSES]
        override_busy_accounts = collect_template_override_busy_accounts(runtime_state, template_id) & user_account_ids
        relevant_accounts = (
            {t.account_id for t in active_targets}
            | {j.account_id for j in in_flight_jobs}
            | override_busy_accounts
        )
        busy_ids = collect_busy_send_account_ids(runtime_state) | override_busy_accounts
        if relevant_accounts:
            busy_ids |= set(session.exec(select(Account.id).where(
                Account.id.in_(relevant_accounts), Account.status == AccountStatus.RUNNING,
            )).all())
        references = {
            "activeTargets": len(active_targets),
            "deletedTargets": len(owned_targets) - len(active_targets),
            "jobs": len(owned_jobs),
            "inFlightJobs": len(in_flight_jobs),
            "busyAccounts": len(relevant_accounts & busy_ids),
        }
        if len(owned_targets) != len(targets) or len(owned_jobs) != len(jobs):
            raise DeletionConflict(
                "模板存在其他用户账号的异常引用，请先修复数据归属，不能删除",
                "template_in_use", references,
            )
        if not force and (owned_targets or owned_jobs or override_busy_accounts):
            raise DeletionConflict(
                f"模板仍被 {references['activeTargets']} 个好友绑定、"
                f"{references['deletedTargets']} 个已移除好友绑定、{references['jobs']} 条历史任务引用；"
                "可停用模板或使用强制删除", "template_in_use", references,
            )
        if force and (in_flight_jobs or references["busyAccounts"]):
            raise DeletionConflict(
                "模板涉及正在执行的任务或发送中的账号，请等待当前发送完成后再强制删除",
                "template_in_flight", references,
            )
        if force:
            session.exec(update(ContractTarget).where(
                ContractTarget.template_id == template_id,
                ContractTarget.account_id.in_(user_account_ids),
            ).values(template_id=None, updated_at=utc_now()))
            session.exec(update(SendJob).where(
                SendJob.template_id == template_id,
                SendJob.account_id.in_(user_account_ids),
            ).values(template_id=None))

        # 池项用批量 DELETE，不走 ORM 逐行删除：SQLAlchemy 会先删父表 message_template，
        # DB 级 ondelete="CASCADE" 已把池项带走，随后 ORM 排队的子表 DELETE 匹配 0 行，
        # 触发 SAWarning（expected to delete 1 row(s); 0 were matched）。批量 DELETE 立即
        # 在连接上执行，不进入身份映射，因此不存在这种「预期删除行数」的比对。
        session.exec(
            delete(TemplatePoolItem).where(TemplatePoolItem.template_id == template_id)
        )
        session.delete(template)
        session.commit()


# ---------------------------------------------------------------- targets


def list_targets(
    session: Session, user_id: str, account_id: str | None = None
) -> list[TargetRead]:
    """列出当前用户可见的契约好友；默认排除软删除行（deleted_at 非空视为已删除）。"""
    statement = (
        select(ContractTarget)
        .join(Account, ContractTarget.account_id == Account.id)
        .where(Account.user_id == user_id, ContractTarget.deleted_at.is_(None))
        .order_by(ContractTarget.created_at)
    )
    if account_id:
        statement = statement.where(ContractTarget.account_id == account_id)
    return [TargetRead.model_validate(target) for target in session.exec(statement)]


def _account_belongs_to_user(session: Session, account_id: str, user_id: str) -> bool:
    account = session.get(Account, account_id)
    return account is not None and account.user_id == user_id


def _template_belongs_to_user(
    session: Session, template_id: str, user_id: str
) -> bool:
    template = session.get(MessageTemplate, template_id)
    return template is not None and template.user_id == user_id


def create_target(
    session: Session, payload: TargetCreate, user_id: str
) -> TargetRead:
    account = session.get(Account, payload.account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="账号不存在")
    if payload.template_id and not _template_belongs_to_user(
        session, payload.template_id, user_id
    ):
        raise HTTPException(status_code=404, detail="模板不存在")
    if payload.platform_user_id:
        same_platform_user = session.exec(
            select(ContractTarget).where(
                ContractTarget.account_id == payload.account_id,
                ContractTarget.platform_user_id == payload.platform_user_id,
            )
        ).first()
        if same_platform_user is not None:
            if same_platform_user.deleted_at is not None:
                # 删除后重新添加同一好友：复活原行而非新建，保留审计与身份唯一性。
                return _revive_target(session, same_platform_user)
            raise HTTPException(status_code=409, detail="该账号下已存在同一抖音用户")
    if payload.platform_conversation_id:
        same_platform_conversation = session.exec(
            select(ContractTarget).where(
                ContractTarget.account_id == payload.account_id,
                ContractTarget.platform_conversation_id == payload.platform_conversation_id,
            )
        ).first()
        if same_platform_conversation is not None:
            if same_platform_conversation.deleted_at is not None:
                return _revive_target(session, same_platform_conversation)
            raise HTTPException(status_code=409, detail="该账号下已存在同一群会话")

    nickname_existing = session.exec(
        select(ContractTarget).where(
            ContractTarget.account_id == payload.account_id,
            ContractTarget.nickname_snapshot == payload.nickname_snapshot,
        )
    ).first()
    if nickname_existing is not None:
        if nickname_existing.deleted_at is not None:
            return _revive_target(session, nickname_existing)
        raise HTTPException(status_code=409, detail="该账号下已存在同名契约对象")

    target = ContractTarget.model_validate(payload)
    session.add(target)
    try:
        session.commit()
    except IntegrityError:
        session.rollback()
        raise HTTPException(status_code=409, detail="该账号下已存在同名契约对象") from None
    session.refresh(target)
    return TargetRead.model_validate(target)


def _revive_target(session: Session, target: ContractTarget) -> TargetRead:
    """复活一枚软删除好友：清除标记并保持启用，返回读模型。"""
    target.deleted_at = None
    target.enabled = True
    target.updated_at = utc_now()
    session.add(target)
    session.commit()
    session.refresh(target)
    return TargetRead.model_validate(target)


def create_targets_batch(
    session: Session, payload: TargetBatchCreate, user_id: str
) -> TargetBatchRead:
    """批量添加好友。逐条独立提交：重复项跳过记录，其余失败也不中断整批。"""
    account = session.get(Account, payload.account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="账号不存在")
    if payload.template_id and not _template_belongs_to_user(
        session, payload.template_id, user_id
    ):
        raise HTTPException(status_code=404, detail="模板不存在")

    created: list[str] = []
    refreshed: list[str] = []
    duplicates: list[str] = []
    failed: list[str] = []
    identity_bound: list[str] = []
    identity_unresolved: list[str] = []
    identity_ambiguous: list[str] = []
    conversation_bound: list[str] = []
    conversation_unresolved: list[str] = []
    conversation_ambiguous: list[str] = []

    def track_identity(
        item: BatchTargetItem,
        nickname: str,
        platform_user_id: str | None,
        platform_conversation_id: str | None,
    ) -> None:
        if platform_user_id:
            identity_bound.append(nickname)
        elif platform_conversation_id:
            conversation_bound.append(nickname)
        elif item.conversation_type == "group":
            if item.conversation_status == "ambiguous":
                conversation_ambiguous.append(nickname)
            elif item.conversation_status == "not_observed":
                conversation_unresolved.append(nickname)
        elif item.identity_status == "ambiguous":
            identity_ambiguous.append(nickname)
        elif item.identity_status == "not_observed":
            identity_unresolved.append(nickname)

    if payload.items:
        conn = session.connection()
        if conn.dialect.name == "sqlite":
            raw_conn = conn.connection.dbapi_connection
            if raw_conn is not None and not getattr(raw_conn, "in_transaction", False):
                conn.exec_driver_sql("BEGIN IMMEDIATE")
    existing_rows = session.exec(
        select(ContractTarget).where(ContractTarget.account_id == payload.account_id)
    ).all()
    by_user_id: dict[str, ContractTarget] = {
        row.platform_user_id: row for row in existing_rows if row.platform_user_id
    }
    by_conv_id: dict[str, ContractTarget] = {
        row.platform_conversation_id: row
        for row in existing_rows
        if row.platform_conversation_id
    }
    by_nickname: dict[str, ContractTarget] = {
        row.nickname_snapshot: row for row in existing_rows
    }

    for item in payload.items:
        nickname = item.nickname
        platform_user_id = item.platform_user_id.strip() if item.platform_user_id else None
        platform_handle = item.platform_handle.strip() if item.platform_handle else None
        platform_conversation_id = (
            item.platform_conversation_id.strip()
            if item.platform_conversation_id
            else None
        )
        conversation_type = item.conversation_type or (
            "group" if platform_conversation_id else None
        )
        has_spark_snapshot = any(
            field in item.model_fields_set
            for field in ("spark_days", "spark_kind", "spark_label")
        )
        existing = by_user_id.get(platform_user_id) if platform_user_id else None
        if platform_conversation_id:
            existing = by_conv_id.get(platform_conversation_id)
        if existing is None:
            existing = by_nickname.get(nickname)

        if existing is not None:
            if (
                platform_user_id
                and existing.platform_user_id
                and existing.platform_user_id != platform_user_id
            ):
                failed.append(f"{nickname}：稳定身份与已有好友不一致")
                continue
            if (
                platform_conversation_id
                and existing.platform_conversation_id
                and existing.platform_conversation_id != platform_conversation_id
            ):
                failed.append(f"{nickname}：稳定会话身份与已有好友不一致")
                continue
            if platform_conversation_id and existing.platform_user_id:
                failed.append(f"{nickname}：群会话身份与已有好友不一致")
                continue
            if platform_user_id and existing.platform_conversation_id:
                failed.append(f"{nickname}：用户身份与已有群会话不一致")
                continue

            revived = existing.deleted_at is not None
            same_stable_identity = (
                platform_user_id is not None
                and (existing.platform_user_id == platform_user_id or existing.platform_user_id is None)
            ) or (
                platform_conversation_id is not None
                and (
                    existing.platform_conversation_id == platform_conversation_id
                    or existing.platform_conversation_id is None
                )
            )
            if same_stable_identity and existing.nickname_snapshot != nickname:
                nickname_owner = by_nickname.get(nickname)
                if nickname_owner is not None and nickname_owner.id != existing.id:
                    failed.append(f"{nickname}：昵称已绑定其他好友")
                    continue

            mutated = revived or bool(
                platform_user_id
                or platform_handle
                or platform_conversation_id
                or has_spark_snapshot
            )
            if not mutated:
                duplicates.append(nickname)
                track_identity(item, nickname, platform_user_id, platform_conversation_id)
                continue

            old_nickname = existing.nickname_snapshot
            now = utc_now()
            try:
                with session.begin_nested():
                    if revived:
                        existing.deleted_at = None
                        existing.enabled = True
                    if platform_user_id and existing.platform_user_id is None:
                        existing.platform_user_id = platform_user_id
                    if platform_handle:
                        existing.platform_handle = platform_handle
                    if platform_conversation_id and existing.platform_conversation_id is None:
                        existing.platform_conversation_id = platform_conversation_id
                    if conversation_type:
                        existing.conversation_type = conversation_type
                    if same_stable_identity and existing.nickname_snapshot != nickname:
                        existing.nickname_snapshot = nickname
                    if has_spark_snapshot:
                        existing.spark_days = item.spark_days
                        existing.spark_kind = item.spark_kind
                        existing.spark_label = item.spark_label
                        existing.spark_scanned_at = now
                    existing.updated_at = now
                    session.add(existing)
                    session.flush()
            except IntegrityError:
                duplicates.append(nickname)
                track_identity(item, nickname, platform_user_id, platform_conversation_id)
                continue
            except Exception as exc:
                failed.append(f"{nickname}：{exc.__class__.__name__}")
                continue

            if existing.platform_user_id:
                by_user_id[existing.platform_user_id] = existing
            if existing.platform_conversation_id:
                by_conv_id[existing.platform_conversation_id] = existing
            if old_nickname != existing.nickname_snapshot and by_nickname.get(old_nickname) is existing:
                by_nickname.pop(old_nickname, None)
            by_nickname[existing.nickname_snapshot] = existing
            refreshed.append(f"{nickname}（已恢复）" if revived else nickname)
            track_identity(item, nickname, platform_user_id, platform_conversation_id)
            continue

        try:
            scanned_at = utc_now() if has_spark_snapshot else None
            new_row = ContractTarget(
                account_id=payload.account_id,
                platform_user_id=platform_user_id,
                platform_handle=platform_handle,
                platform_conversation_id=platform_conversation_id,
                conversation_type=conversation_type,
                nickname_snapshot=nickname,
                template_id=payload.template_id,
                # 扫描读到的官方火花天数作为初始值；之后仍走本地累计
                streak_days=item.streak_days or 0,
                spark_days=item.spark_days,
                spark_kind=item.spark_kind,
                spark_label=item.spark_label,
                spark_scanned_at=scanned_at,
            )
            with session.begin_nested():
                session.add(new_row)
                session.flush()
            if new_row.platform_user_id:
                by_user_id[new_row.platform_user_id] = new_row
            if new_row.platform_conversation_id:
                by_conv_id[new_row.platform_conversation_id] = new_row
            by_nickname[new_row.nickname_snapshot] = new_row
            created.append(nickname)
            track_identity(item, nickname, platform_user_id, platform_conversation_id)
        except IntegrityError:
            duplicates.append(nickname)
            track_identity(item, nickname, platform_user_id, platform_conversation_id)
        except Exception as exc:  # 单条失败不拖垮整批
            failed.append(f"{nickname}：{exc.__class__.__name__}")
    session.commit()
    return TargetBatchRead(
        created=created,
        refreshed=refreshed,
        duplicates=duplicates,
        failed=failed,
        identity_bound=identity_bound,
        identity_unresolved=identity_unresolved,
        identity_ambiguous=identity_ambiguous,
        conversation_bound=conversation_bound,
        conversation_unresolved=conversation_unresolved,
        conversation_ambiguous=conversation_ambiguous,
    )


def _target_belongs_to_user(
    session: Session, target: ContractTarget, user_id: str
) -> bool:
    account = session.get(Account, target.account_id)
    return account is not None and account.user_id == user_id


def delete_target(session: Session, target_id: str, user_id: str) -> None:
    """软删除好友：打 deleted_at 标记而非物理删行。

    SendJob 是发送历史（审计数据），物理删行会触发外键冲突或历史丢失。
    软删除既保住审计与身份唯一性，也让好友真正从列表/发送/扫描中消失；
    之后同名/同号再次导入会自动复活该行。deleted 行保留 enabled 原值不参与发送。
    """
    target = session.get(ContractTarget, target_id)
    if target is None or target.deleted_at is not None:
        raise HTTPException(status_code=404, detail="好友不存在")
    if not _target_belongs_to_user(session, target, user_id):
        raise HTTPException(status_code=404, detail="好友不存在")

    target.deleted_at = utc_now()
    target.updated_at = utc_now()
    session.add(target)
    session.commit()


def patch_target(
    session: Session, target_id: str, payload: TargetPatch, user_id: str
) -> TargetRead:
    """局部更新契约对象：启停、换绑模板与精确发送时刻。"""
    target = session.get(ContractTarget, target_id)
    if target is None or not _target_belongs_to_user(session, target, user_id):
        raise HTTPException(status_code=404, detail="好友不存在")

    data = payload.model_dump(exclude_unset=True)
    if data.get("template_id") is not None and not _template_belongs_to_user(session, data["template_id"], user_id):
        raise HTTPException(status_code=404, detail="模板不存在")

    for field, value in data.items():
        setattr(target, field, value)
    target.updated_at = utc_now()

    session.add(target)
    session.commit()
    session.refresh(target)
    return TargetRead.model_validate(target)


# ---------------------------------------------------------------- history cleanup


def _utc_aware(value: datetime) -> datetime:
    return value.replace(tzinfo=timezone.utc) if value.tzinfo is None else value.astimezone(timezone.utc)


def _account_local_today(account: Account, now: datetime) -> date:
    try:
        zone = ZoneInfo(account.timezone)
    except (KeyError, ValueError, TypeError):
        zone = timezone.utc
    return _utc_aware(now).astimezone(zone).date()


_HISTORY_PROTECTION_DETAILS = {
    "job_requires_review": "任务尚待人工复核，完成终裁前不能删除",
    "job_not_terminal": "任务尚未结束或仍待重试，不能删除",
    "job_today_protected": "账号本地今日及未来的任务不能删除，以保护同日幂等与定时发送防重发",
    "account_busy": "任务仍有运行中尝试、有效租约或账号正在发送，请等待完成后再删除",
}


def _history_job_protections(
    job: SendJob, account: Account, now: datetime,
    running_attempt_job_ids: set[str], busy_account_ids: set[str],
) -> list[str]:
    """单删和批量共用的安全判定；顺序即单删错误优先级。

    返回全部原因，让批量可以将 active 优先于 today 归桶而不重复计数。
    """
    reasons = []
    if job.status == JobStatus.UNKNOWN_REQUIRES_REVIEW:
        reasons.append("job_requires_review")
    elif job.status not in DELETABLE_HISTORY_JOB_STATUSES:
        reasons.append("job_not_terminal")
    if job.business_date >= _account_local_today(account, now):
        reasons.append("job_today_protected")
    if (job.id in running_attempt_job_ids
            or (job.lease_expires_at is not None and _utc_aware(job.lease_expires_at) > _utc_aware(now))
            or account.status == AccountStatus.RUNNING or account.id in busy_account_ids):
        reasons.append("account_busy")
    return reasons


def _running_attempt_job_ids(session: Session, account_ids: set[str]) -> set[str]:
    return set(session.exec(
        select(SendAttempt.job_id).join(SendJob, SendAttempt.job_id == SendJob.id).where(
            SendJob.account_id.in_(account_ids), SendAttempt.status == AttemptStatus.RUNNING,
        )
    ).all())


def _releasable_screenshots(
    session: Session, artifacts_dir: Path, jobs: list[SendJob],
) -> set[Path]:
    """预览与执行共用。按实际文件去重，保留未选中任务的全部截图。"""
    selected = {job.id for job in jobs}
    matched: set[Path] = set()
    retained: set[Path] = set()
    for accounts in batched({job.account_id for job in jobs}, SQLITE_ID_BATCH_SIZE):
        rows = session.exec(
            select(SendJob.account_id, SendAttempt.job_id, SendAttempt.artifact_ref)
            .join(SendJob, SendAttempt.job_id == SendJob.id)
            .where(SendJob.account_id.in_(accounts), SendAttempt.artifact_ref.is_not(None))
        )
        for account_id, job_id, ref in rows:
            state, path = resolve_shot_artifact(artifacts_dir, account_id, ref)
            if state == "available" and path is not None:
                (matched if job_id in selected else retained).add(path)
    return matched - retained


def _delete_history_rows(session: Session, jobs: list[SendJob]) -> None:
    """同一事务删除子表和任务，提交失败时不碰磁盘文件。"""
    for ids in batched([job.id for job in jobs], SQLITE_ID_BATCH_SIZE):
        session.exec(delete(SendAttempt).where(SendAttempt.job_id.in_(ids)))
        session.exec(delete(SendJob).where(SendJob.id.in_(ids)))
    session.commit()


def _cleanup_history_screenshots(
    session: Session, artifacts_dir: Path, paths: set[Path],
) -> int:
    """提交后再次核对引用及文件位置，文件回收失败不计入已释放数量。"""
    if not paths:
        return 0
    root = artifacts_dir.resolve()
    for account_id, ref in session.exec(
        select(SendJob.account_id, SendAttempt.artifact_ref)
        .join(SendJob, SendAttempt.job_id == SendJob.id)
        .where(SendJob.account_id.in_({p.parent.parent.name for p in paths}),
               SendAttempt.artifact_ref.is_not(None))
    ):
        _, retained = resolve_shot_artifact(artifacts_dir, account_id, ref)
        if retained is not None:
            paths.discard(retained)
    cleaned = 0
    for path in paths:
        try:
            rel = path.relative_to(root)
            _, current = resolve_shot_artifact(artifacts_dir, rel.parts[0], rel.as_posix())
            if current == path:
                path.unlink()
                cleaned += 1
        except (OSError, ValueError):
            pass
    return cleaned


def delete_history_job(
    session: Session, job_id: str, user_id: str, artifacts_dir: Path, *, runtime_state=None,
) -> None:
    with runtime_operation_lock(runtime_state):
        session.expire_all()
        job = session.get(SendJob, job_id)
        account = session.get(Account, job.account_id) if job is not None else None
        if job is None or account is None or account.user_id != user_id:
            raise HTTPException(status_code=404, detail="任务不存在")
        reasons = _history_job_protections(
            job, account, utc_now(), _running_attempt_job_ids(session, {account.id}),
            collect_busy_send_account_ids(runtime_state),
        )
        if reasons:
            raise DeletionConflict(_HISTORY_PROTECTION_DETAILS[reasons[0]], reasons[0])
        paths = _releasable_screenshots(session, artifacts_dir, [job])
        _delete_history_rows(session, [job])
        _cleanup_history_screenshots(session, artifacts_dir, paths)


def cleanup_history_jobs(
    session: Session, payload: JobsCleanupRequest, user_id: str, artifacts_dir: Path,
    *, runtime_state=None,
) -> JobsCleanupRead:
    """保护桶在所选账号范围计数；截止日和状态只约束可清理历史的匹配。

    互斥优先级：全部 review → 非 review 的非终态/尝试/租约/发送占用 →
    剩余今日或未来终态 → 通过筛选的历史。dry_run 使用相同判定且不写库或磁盘。
    """
    with runtime_operation_lock(runtime_state):
        session.expire_all()
        statement = select(Account).where(Account.user_id == user_id)
        if payload.account_id is not None:
            statement = statement.where(Account.id == payload.account_id)
        accounts = {a.id: a for a in session.exec(statement).all()}
        if payload.account_id is not None and not accounts:
            raise HTTPException(status_code=404, detail="账号不存在")
        account_ids = set(accounts)
        jobs = session.exec(select(SendJob).where(SendJob.account_id.in_(account_ids))).all()
        running_attempts = _running_attempt_job_ids(session, account_ids)
        busy_accounts = collect_busy_send_account_ids(runtime_state)
        now = utc_now()
        statuses = payload.statuses or DELETABLE_HISTORY_JOB_STATUSES
        result = JobsCleanupRead(
            deleted_count=0, matched_count=0, protected_today_count=0,
            protected_review_count=0, protected_active_count=0, cleaned_screenshots=0,
        )
        matched = []
        for job in jobs:
            reasons = _history_job_protections(job, accounts[job.account_id], now, running_attempts, busy_accounts)
            if "job_requires_review" in reasons:
                result.protected_review_count += 1
            elif "job_not_terminal" in reasons or "account_busy" in reasons:
                result.protected_active_count += 1
            elif "job_today_protected" in reasons:
                result.protected_today_count += 1
            elif job.status in statuses and (payload.before_date is None or job.business_date <= payload.before_date):
                matched.append(job)
        result.matched_count = len(matched)
        paths = _releasable_screenshots(session, artifacts_dir, matched) if matched else set()
        result.estimated_screenshots = len(paths)
        if matched and not payload.dry_run:
            _delete_history_rows(session, matched)
            result.deleted_count = len(matched)
            result.cleaned_screenshots = _cleanup_history_screenshots(session, artifacts_dir, paths)
    return result


# ---------------------------------------------------------------- manual job review


def _record_manual_action(session: Session, job_id: str, stage: str) -> None:
    """人工接管动作留痕：作为一条特殊 stage 的尝试记录追加，任务详情里审计可见。"""
    last_no = session.exec(
        select(func.max(SendAttempt.attempt_no)).where(SendAttempt.job_id == job_id)
    ).one()
    now = utc_now()
    session.add(
        SendAttempt(
            job_id=job_id,
            attempt_no=(last_no or 0) + 1,
            stage=stage,
            status=AttemptStatus.SUCCEEDED,
            started_at=now,
            finished_at=now,
        )
    )


def _get_unknown_job(session: Session, job_id: str, user_id: str) -> SendJob:
    job = session.get(SendJob, job_id)
    if job is None:
        raise HTTPException(status_code=404, detail="任务不存在")
    account = session.get(Account, job.account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="任务不存在")
    if job.status != JobStatus.UNKNOWN_REQUIRES_REVIEW:
        raise HTTPException(
            status_code=409, detail="只有「待人工复核」的任务可以人工处理"
        )
    return job


def confirm_job_sent(session: Session, job_id: str, user_id: str) -> JobRead:
    """人工确认 unknown 任务的消息已实际发出：对齐自动成功路径，补齐统计与火花。"""
    job = _get_unknown_job(session, job_id, user_id)

    now = utc_now()
    job.status = JobStatus.SUCCEEDED
    job.failure_class = None
    job.confirmed_at = now
    job.updated_at = now
    session.add(job)

    account = session.get(Account, job.account_id)
    target = session.get(ContractTarget, job.target_id)
    if target is not None:
        if should_increment_streak_for_confirmation(
            target.last_confirmed_at,
            now,
            account.timezone if account is not None else None,
        ):
            target.streak_days += 1
        target.last_sent_at = now
        target.last_confirmed_at = now
        target.updated_at = now
        session.add(target)
    if account is not None:
        account.last_success_at = now
        session.add(account)

    _record_manual_action(session, job_id, "manual_confirm_sent")
    session.commit()
    session.refresh(job)
    return JobRead.model_validate(job)


def release_job(session: Session, job_id: str, user_id: str) -> JobRead:
    """人工确认消息未发出，放行重试：任务回到 SCHEDULED，由「立即发送」重新执行。"""
    job = _get_unknown_job(session, job_id, user_id)

    now = utc_now()
    job.status = JobStatus.SCHEDULED
    job.failure_class = None
    job.confirmed_at = None
    job.updated_at = now
    session.add(job)

    _record_manual_action(session, job_id, "manual_release")
    session.commit()
    session.refresh(job)
    return JobRead.model_validate(job)


# ---------------------------------------------------------------- send preview


def send_preview(session: Session, account_id: str, user_id: str) -> dict:
    account = session.get(Account, account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="账号不存在")

    active_targets = (
        ContractTarget.account_id == account_id,
        ContractTarget.enabled,
        ContractTarget.deleted_at.is_(None),
    )
    targets = session.exec(
        select(ContractTarget).where(*active_targets)
        .order_by(ContractTarget.created_at)
    ).all()
    business_date = datetime.now(ZoneInfo(account.timezone)).date()
    template_ids = select(ContractTarget.template_id).where(*active_targets)
    enabled_templates = (
        MessageTemplate.id.in_(template_ids),
        MessageTemplate.user_id == user_id,
        MessageTemplate.enabled,
    )
    templates = {
        template.id: template for template in session.exec(
            select(MessageTemplate).where(*enabled_templates)
        )
    }
    pool_items: dict[str, list[TemplatePoolItem]] = defaultdict(list)
    if any(template.type == TemplateType.POOL for template in templates.values()):
        pool_template_ids = select(MessageTemplate.id).where(
            *enabled_templates, MessageTemplate.type == TemplateType.POOL
        )
        for item in session.exec(
            select(TemplatePoolItem).where(
                TemplatePoolItem.template_id.in_(pool_template_ids), TemplatePoolItem.enabled
            )
        ):
            pool_items[item.template_id].append(item)
    pool_choices = {
        template_id: choose_pool_item(items, business_date.weekday())
        for template_id, items in pool_items.items()
    }

    items: list[dict] = []
    for target in targets:
        template = templates.get(target.template_id) if target.template_id else None
        if template is not None:
            if template.type == TemplateType.IMAGE:
                message = f"[图片] {template.image_path or ''}"
            elif template.type == TemplateType.STICKER:
                message = f"[表情] {template.sticker_name or ''}"
            elif template.type == TemplateType.POOL:
                # 预览只展示今天会发的候选，不消耗轮换顺序（consume=False）
                pool_item = pool_choices.get(template.id)
                if pool_item is None:
                    message = "[文案池] 今日无可用候选"
                else:
                    message = render_message(
                        pool_item.content,
                        target_name=target.nickname_snapshot,
                        streak_days=target.streak_days,
                        timezone=account.timezone,
                    )
            else:
                message = render_message(
                    template.content,
                    target_name=target.nickname_snapshot,
                    streak_days=target.streak_days,
                    timezone=account.timezone,
                )
            items.append(
                {
                    "target_id": target.id,
                    "target_name": target.nickname_snapshot,
                    "template_id": template.id,
                    "message": message,
                    "reason": None,
                }
            )
        else:
            items.append(
                {
                    "target_id": target.id,
                    "target_name": target.nickname_snapshot,
                    "template_id": None,
                    "message": None,
                    "reason": "未绑定可用模板",
                }
            )

    return {
        "account_id": account_id,
        "business_date": business_date.isoformat(),
        "items": items,
    }


# ---------------------------------------------------------------- dashboard


def get_dashboard(session: Session, user_id: str) -> DashboardSummary:
    account_ids = session.exec(select(Account.id).where(Account.user_id == user_id)).all()
    account_count = len(account_ids)
    healthy_count = (
        session.scalar(
            select(func.count())
            .select_from(Account)
            .where(Account.user_id == user_id, Account.status == AccountStatus.HEALTHY)
        )
        or 0
    )
    if account_ids:
        active_contracts = (
            session.scalar(
                select(func.count())
                .select_from(ContractTarget)
                .where(
                    ContractTarget.account_id.in_(account_ids),
                    ContractTarget.enabled,
                    ContractTarget.deleted_at.is_(None),
                )
            )
            or 0
        )
    else:
        active_contracts = 0

    today = date.today()
    today_succeeded = (
        session.scalar(
            select(func.count(func.distinct(SendJob.target_id)))
            .select_from(SendJob)
            .where(
                SendJob.business_date == today,
                SendJob.account_id.in_(account_ids),
                SendJob.status == JobStatus.SUCCEEDED,
            )
        )
        or 0
    )
    today_pending = (
        session.scalar(
            select(func.count())
            .select_from(SendJob)
            .where(
                SendJob.business_date == today,
                SendJob.account_id.in_(account_ids),
                SendJob.status.in_(PENDING_JOB_STATUSES),
            )
        )
        or 0
    )
    attention_accounts = (
        session.scalar(
            select(func.count())
            .select_from(Account)
            .where(
                Account.user_id == user_id,
                Account.status.in_(ATTENTION_ACCOUNT_STATUSES),
            )
        )
        or 0
    )
    attention_jobs = (
        session.scalar(
            select(func.count())
            .select_from(SendJob)
            .where(
                SendJob.account_id.in_(account_ids),
                SendJob.status == JobStatus.UNKNOWN_REQUIRES_REVIEW,
            )
        )
        or 0
    )

    if account_ids:
        accounts = session.exec(
            select(Account)
            .where(Account.user_id == user_id)
            .order_by(Account.created_at)
        ).all()
        recent_jobs = session.exec(
            select(SendJob)
            .where(SendJob.account_id.in_(account_ids))
            .order_by(SendJob.updated_at.desc())
            .limit(8)
        ).all()
    else:
        accounts = []
        recent_jobs = []

    return DashboardSummary(
        account_count=account_count,
        healthy_account_count=healthy_count,
        active_contract_count=active_contracts,
        today_succeeded=today_succeeded,
        today_pending=today_pending,
        needs_attention=attention_accounts + attention_jobs,
        accounts=[AccountRead.model_validate(account) for account in accounts],
        recent_jobs=[JobRead.model_validate(job) for job in recent_jobs],
    )


def list_jobs_page(
    session: Session,
    user_id: str,
    *,
    limit: int,
    offset: int,
    account_id: str | None = None,
    statuses: list[JobStatus] | None = None,
) -> JobsPageRead:
    """任务记录页的分页查询：按当前用户的账号隔离，支持账号与状态筛选。

    status_counts 统计的是「除状态筛选外」同一条件下的全集分布——前端把
    各状态计数当作筛选入口展示，因此它不应随状态筛选自身变化。
    """
    account_ids = session.exec(
        select(Account.id).where(Account.user_id == user_id)
    ).all()
    empty = JobsPageRead(total=0, status_counts={}, items=[])
    if not account_ids:
        return empty

    conditions = [SendJob.account_id.in_(account_ids)]
    if account_id is not None:
        if account_id not in account_ids:
            return empty
        conditions.append(SendJob.account_id == account_id)

    status_counts: dict[str, int] = {}
    for row in session.exec(
        select(SendJob.status, func.count()).where(*conditions).group_by(SendJob.status)
    ).all():
        key = row[0].value if hasattr(row[0], "value") else str(row[0])
        status_counts[key] = int(row[1])

    if statuses:
        conditions.append(SendJob.status.in_(statuses))

    total = session.scalar(
        select(func.count()).select_from(SendJob).where(*conditions)
    )
    items = session.exec(
        select(SendJob)
        .where(*conditions)
        .order_by(SendJob.updated_at.desc(), SendJob.created_at.desc())
        .offset(offset)
        .limit(limit)
    ).all()
    return JobsPageRead(
        total=int(total or 0),
        status_counts=status_counts,
        items=[JobRead.model_validate(job) for job in items],
    )


def _require_user_job(session: Session, job_id: str, user_id: str) -> SendJob:
    job = session.get(SendJob, job_id)
    if job is None:
        raise HTTPException(status_code=404, detail="任务不存在")
    account = session.get(Account, job.account_id)
    if account is None or account.user_id != user_id:
        raise HTTPException(status_code=404, detail="任务不存在")
    return job


def get_job_detail(
    session: Session,
    job_id: str,
    user_id: str,
    artifacts_dir: Path,
) -> JobDetailRead:
    job = _require_user_job(session, job_id, user_id)
    rows = session.exec(
        select(SendAttempt)
        .where(SendAttempt.job_id == job.id)
        .order_by(SendAttempt.attempt_no.asc())
    ).all()

    attempt_reads: list[AttemptRead] = []
    latest_shot_no: int | None = None
    latest_shot_state: ScreenshotState = "none"
    for row in rows:
        state, _ = resolve_shot_artifact(artifacts_dir, job.account_id, row.artifact_ref)
        attempt_reads.append(
            AttemptRead(
                id=row.id,
                attempt_no=row.attempt_no,
                stage=row.stage,
                status=row.status,
                failure_class=row.failure_class,
                screenshot_state=state,
                started_at=row.started_at,
                finished_at=row.finished_at,
            )
        )
        if state != "none":
            latest_shot_no = row.attempt_no
            latest_shot_state = state

    base = JobRead.model_validate(job).model_dump()
    return JobDetailRead(
        **base,
        attempts=attempt_reads,
        latest_screenshot_attempt_no=latest_shot_no,
        latest_screenshot_state=latest_shot_state,
    )


def get_job_attempt_screenshot_path(
    session: Session,
    job_id: str,
    attempt_no: int,
    user_id: str,
    artifacts_dir: Path,
) -> Path:
    job = _require_user_job(session, job_id, user_id)
    attempt = session.exec(
        select(SendAttempt).where(
            SendAttempt.job_id == job.id,
            SendAttempt.attempt_no == attempt_no,
        )
    ).first()
    if attempt is None:
        raise HTTPException(status_code=404, detail="尝试记录不存在")

    state, path = resolve_shot_artifact(artifacts_dir, job.account_id, attempt.artifact_ref)
    if state == "available" and path is not None:
        return path
    if state == "expired":
        raise HTTPException(status_code=410, detail="诊断截图已超过保留期并被清理")
    raise HTTPException(status_code=404, detail="该次尝试无诊断截图")
