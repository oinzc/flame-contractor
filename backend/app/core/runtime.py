"""只读采集当前进程的账号占用与跨线程原子互斥；不调用会修改进度的 active/stale 检查。"""

from collections.abc import Mapping
import threading

_FALLBACK_OPERATION_LOCK = threading.RLock()
_ACTIVE_LOGIN_FLOW_STATES = frozenset({"preparing", "waiting_scan", "verification_required"})


def _value(obj, name, default=None):
    return obj.get(name, default) if isinstance(obj, Mapping) else getattr(obj, name, default)


def runtime_operation_lock(state=None) -> threading.RLock:
    """返回与 BrowserManager 共享的线程级原子操作锁，串行化删除与任务启动窗口。"""
    manager = _value(state, "browser_manager")
    lock = _value(manager, "_operation_lock")
    if lock is not None:
        return lock
    state_lock = _value(state, "operation_lock")
    if state_lock is not None:
        return state_lock
    return _FALLBACK_OPERATION_LOCK


def _progress_accounts(manager, name: str, *, keyed_by_account: bool = False) -> set[str]:
    progress = _value(manager, name, {})
    if not isinstance(progress, Mapping):
        return set()
    result = set()
    for key, entry in list(progress.items()):
        if _value(entry, "status") == "running":
            account_id = _value(entry, "account_id", key if keyed_by_account else None)
            if isinstance(account_id, str):
                result.add(account_id)
    return result


def _active_login_flow_accounts(manager) -> set[str]:
    flows = _value(manager, "_flows", {})
    if not isinstance(flows, Mapping):
        return set()
    result = set()
    for key, flow in list(flows.items()):
        state = _value(flow, "state")
        task = _value(flow, "task")
        task_running = task is not None and callable(getattr(task, "done", None)) and not task.done()
        if state in _ACTIVE_LOGIN_FLOW_STATES or task_running:
            account_id = _value(flow, "account_id", key)
            if isinstance(account_id, str):
                result.add(account_id)
    return result


def _account_set(obj, name: str) -> set[str]:
    value = _value(obj, name, ())
    if not isinstance(value, (set, frozenset, list, tuple, dict)):
        return set()
    return {item for item in value if isinstance(item, str)}


def collect_busy_send_account_ids(state=None) -> set[str]:
    """BrowserManager 通过发送进度登记占用，调度器通过运行账号登记占用。"""
    manager = _value(state, "browser_manager")
    busy = _progress_accounts(manager, "_send_progress", keyed_by_account=True)
    # Custom managers may additionally expose per-account locks.
    locks = _value(manager, "_send_locks")
    if isinstance(locks, Mapping):
        for account_id, lock in list(locks.items()):
            locked = getattr(lock, "locked", None)
            if isinstance(account_id, str) and callable(locked) and locked():
                busy.add(account_id)
    return busy | _account_set(_value(state, "scheduler"), "running_accounts")


def collect_template_override_busy_accounts(state, template_id: str) -> set[str]:
    """收集当前运行中单好友发送通过 template_id_override 直接引用该模板的账号 ID。"""
    manager = _value(state, "browser_manager")
    progress = _value(manager, "_send_progress", {})
    if not isinstance(progress, Mapping):
        return set()
    result = set()
    for key, entry in list(progress.items()):
        if _value(entry, "status") == "running" and _value(entry, "template_id_override") == template_id:
            account_id = _value(entry, "account_id", key)
            if isinstance(account_id, str):
                result.add(account_id)
    return result


def collect_busy_account_ids(state=None) -> set[str]:
    """删除账号还需保护登录、扫描、补采和正在使用账号页面的只读检查。"""
    manager = _value(state, "browser_manager")
    return (
        collect_busy_send_account_ids(state)
        | _active_login_flow_accounts(manager)
        | _progress_accounts(manager, "_scan_progress")
        | _progress_accounts(manager, "_identity_hydration_progress")
        | _account_set(manager, "_active_checks")
        | _account_set(_value(state, "scheduler"), "auto_scan_running_accounts")
    )
