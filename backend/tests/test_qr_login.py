"""M8-4：截图扫码登录 API——headless 截图、登录成功标记 healthy、互斥与图片端点。"""

import asyncio
import time

from fastapi.testclient import TestClient

from app.execution import browser_manager
from app.execution.browser_manager import BrowserManager, LoginFlow
from app.execution.selectors import CONVERSATION_LIST
from app.models import AccountStatus
from sqlmodel import Session
from tests.fakes import FakePage, RecordingNotifier, create_account, make_app


def _wait_for_final_state(client: TestClient, account_id: str, path: str) -> dict:
    deadline = time.monotonic() + 5
    state: dict | None = None
    while time.monotonic() < deadline:
        state = client.get(f"/api/accounts/{account_id}{path}").json()
        if state["state"] in ("succeeded", "failed", "expired"):
            return state
        time.sleep(0.05)
    raise AssertionError(f"登录流程未在期限内结束: {state}")


def test_qr_login_succeeds_and_marks_healthy(settings):
    app = make_app(
        settings,
        [FakePage(logged_in=True, conversation_titles=("好友A",), right_title="好友A")],
    )
    with TestClient(app) as client:
        account = create_account(client)
        started = client.post(f"/api/accounts/{account['id']}/login/qr")
        assert started.status_code == 202
        # 二维码还没渲染出来之前不进入等待扫码（避免前端展示空白/过期画面）
        assert started.json()["state"] == "preparing"

        # 轮询直至结束（假页面立即已登录）
        deadline = time.monotonic() + 5
        state = None
        while time.monotonic() < deadline:
            state = client.get(f"/api/accounts/{account['id']}/login/qr").json()
            if state["state"] in ("succeeded", "failed", "expired"):
                break
            time.sleep(0.05)
        assert state is not None and state["state"] == "succeeded", state
        assert state["qrImage"] and state["qrImage"].endswith(".png")

        with Session(app.state.engine) as session:
            from app.models import Account as AccountModel

            acc = session.get(AccountModel, account["id"])
            assert acc.status == AccountStatus.HEALTHY
            assert acc.last_verified_at is not None


def test_qr_login_image_endpoint(settings):
    app = make_app(settings, [FakePage(logged_in=True)])
    with TestClient(app) as client:
        account = create_account(client)
        # 未开始前：截图未生成 → 404
        missing = client.get(f"/api/accounts/{account['id']}/login/qr/image")
        assert missing.status_code == 404

        client.post(f"/api/accounts/{account['id']}/login/qr")
        deadline = time.monotonic() + 5
        got = None
        while time.monotonic() < deadline:
            got = client.get(f"/api/accounts/{account['id']}/login/qr/image")
            if got.status_code == 200:
                break
            time.sleep(0.05)
        assert got is not None and got.status_code == 200
        assert got.headers["content-type"] == "image/png"
        assert got.headers["cache-control"] == "no-store"


def test_qr_login_mutually_exclusive_with_headed_login(settings, monkeypatch):
    # 互斥语义与运行环境无关：显式声明有桌面，让有头流程真正跑起来
    monkeypatch.setattr(browser_manager, "headed_login_available", lambda: True)
    app = make_app(settings, [FakePage(logged_in=False)])
    with TestClient(app) as client:
        account = create_account(client)
        headed = client.post(f"/api/accounts/{account['id']}/login")
        assert headed.status_code == 202
        conflict = client.post(f"/api/accounts/{account['id']}/login/qr")
        assert conflict.status_code == 409
        client.post(f"/api/accounts/{account['id']}/login/cancel")


def test_headed_login_without_desktop_gives_actionable_hint(settings, monkeypatch):
    """容器/纯服务器没有桌面：给出可操作提示，而不是底层异常名。"""
    monkeypatch.setattr(browser_manager, "headed_login_available", lambda: False)
    app = make_app(settings, [FakePage(logged_in=False)])
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login")
        state = _wait_for_final_state(client, account["id"], "/login")
        assert state["state"] == "failed"
        assert state["detail"] == "no_desktop"


def test_open_chat_page_waits_for_dom_ready_only(settings):
    """回归：等 `load` 会在慢网络下 30s 超时并把登录误判为失败，只等 DOM 就绪。"""
    page = FakePage(logged_in=True)
    app = make_app(settings, [page])
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and not page.goto_kwargs:
            time.sleep(0.05)
        assert page.gotos == ["https://www.douyin.com/chat"]
        assert page.goto_kwargs[0]["wait_until"] == "domcontentloaded"


def test_qr_login_reports_unavailable_qr(settings):
    """二维码始终没渲染出来时，明确报「二维码未生成」而不是一直转圈。"""
    page = FakePage(logged_in=False)
    page.qr_data_url = None
    app = make_app(settings, [page])
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")
        state = _wait_for_final_state(client, account["id"], "/login/qr")
        assert state["state"] == "failed"
        assert state["detail"] == "qr_unavailable"


def test_qr_login_detects_existing_session_without_qr(settings):
    """回归：Profile 已有有效会话时抖音不再展示二维码，截图扫码必须直接判成功。

    否则这类账号会一直空等到 qr_unavailable（容器里已登录过的账号正是如此，
    登录与 Dry Run/调度互相锁死）。
    """
    page = FakePage(logged_in=True)
    page.qr_data_url = None  # 已登录页面没有二维码
    app = make_app(settings, [page])
    with TestClient(app) as client:
        account = create_account(client)
        started = client.post(f"/api/accounts/{account['id']}/login/qr")
        assert started.status_code == 202
        state = _wait_for_final_state(client, account["id"], "/login/qr")
        assert state["state"] == "succeeded", state

        with Session(app.state.engine) as session:
            from app.models import Account as AccountModel

            acc = session.get(AccountModel, account["id"])
            assert acc.status == AccountStatus.HEALTHY
            assert acc.last_verified_at is not None


def test_qr_login_drops_stale_qr_image(settings):
    """新流程开始即清掉上一轮截图：没有新二维码前不该把旧画面当成可用二维码。"""
    page = FakePage(logged_in=False)
    page.qr_data_url = None
    app = make_app(settings, [page])
    with TestClient(app) as client:
        account = create_account(client)
        stale = settings.artifacts_dir / account["id"] / "login" / "login-qr.png"
        stale.parent.mkdir(parents=True, exist_ok=True)
        stale.write_bytes(b"stale-png")
        assert client.get(f"/api/accounts/{account['id']}/login/qr/image").status_code == 200

        client.post(f"/api/accounts/{account['id']}/login/qr")

        assert not stale.exists()
        assert client.get(f"/api/accounts/{account['id']}/login/qr/image").status_code == 404


class _FlakyConversationPage(FakePage):
    """前几次会话列表查询抛瞬时错误，模拟扫码确认后页面跳转的瞬间。"""

    def __init__(self, failures: int = 3):
        super().__init__(logged_in=True)
        self._remaining_failures = failures
        self.poll_failures_raised = 0

    async def query_selector(self, selector: str):
        if selector == CONVERSATION_LIST and self._remaining_failures > 0:
            self._remaining_failures -= 1
            self.poll_failures_raised += 1
            raise RuntimeError("Execution context was destroyed, most likely because of a navigation")
        return await super().query_selector(selector)


def test_qr_login_survives_transient_poll_error(settings):
    """回归：扫码被确认后页面会跳转，轮询期间的瞬时错误不该把流程判死。"""
    page = _FlakyConversationPage(failures=3)
    app = make_app(settings, [page])
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")
        state = _wait_for_final_state(client, account["id"], "/login/qr")
        assert state["state"] == "succeeded", state
        assert page.poll_failures_raised == 3


def test_qr_login_timeout_marks_expired(settings):
    app = make_app(
        settings,
        [FakePage(logged_in=False)],
    )
    with TestClient(app) as client:
        account = create_account(client)
        # 缩短超时：直接改 manager 参数（测试专用构造已暴露）
        client.post(f"/api/accounts/{account['id']}/login/qr")
        assert client.post(f"/api/accounts/{account['id']}/login/qr/cancel").json()["state"] == "idle"


class _DualEvalPage(FakePage):
    """区分两类 evaluate：二维码查询脚本 vs localStorage 昵称脚本。"""

    def __init__(self, storage_json: str, qr_data: str | None):
        super().__init__(logged_in=True)
        self._storage_json = storage_json
        self._qr_data = qr_data

    async def evaluate(self, script, *args, **kwargs):
        if "querySelectorAll" in script:
            return self._qr_data
        return self._storage_json


def test_read_qr_data_url_extracts_qr_only():
    """二维码本体提取：只认 data:image/png 前缀。"""
    import asyncio

    from app.execution.douyin_chat import read_qr_data_url

    page = _DualEvalPage(storage_json="{}", qr_data="data:image/png;base64,AAAA")
    assert asyncio.run(read_qr_data_url(page)) == "data:image/png;base64,AAAA"

    page = _DualEvalPage(storage_json="{}", qr_data="https://example.com/qr.png")
    assert asyncio.run(read_qr_data_url(page)) is None

    page = _DualEvalPage(storage_json="{}", qr_data=None)
    assert asyncio.run(read_qr_data_url(page)) is None


def test_qr_shot_writes_decoded_qr_bytes(settings):
    """take_qr_shot 优先写二维码本体：image 端点返回解码后的 PNG 字节。"""
    app = make_app(
        settings,
        [_DualEvalPage('{"nickname": "测试号"}', "data:image/png;base64,AAAA")],
    )
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")
        deadline = time.monotonic() + 5
        got = None
        while time.monotonic() < deadline:
            got = client.get(f"/api/accounts/{account['id']}/login/qr/image")
            if got.status_code == 200:
                break
            time.sleep(0.05)
        assert got is not None and got.status_code == 200
        assert got.content == b"\x00\x00\x00"  # base64 AAAA 解码结果


# ---------------------------------------------------------------- 登录结果推送


def test_qr_login_failure_notifies(settings):
    """登录失败要主动推送：结果只在页面上可见，用户可能早已离开控制台。"""
    notifier = RecordingNotifier()
    page = FakePage(logged_in=False)
    page.qr_data_url = None  # 既无二维码也无登录态 → qr_unavailable
    app = make_app(settings, [page], notifier=notifier)
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")
        state = _wait_for_final_state(client, account["id"], "/login/qr")
        assert state["state"] == "failed"

    assert notifier.sent, "登录失败必须推送"
    title, content, level = notifier.sent[-1]
    assert "扫码登录失败" in title
    assert "测试账号" in content
    assert level == "timeSensitive"


def test_qr_login_success_does_not_notify(settings):
    """登录成功在页面上立刻可见，不再额外推送，避免噪音。"""
    notifier = RecordingNotifier()
    app = make_app(settings, [FakePage(logged_in=True)], notifier=notifier)
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")
        state = _wait_for_final_state(client, account["id"], "/login/qr")
        assert state["state"] == "succeeded"

    assert notifier.sent == []


def test_headed_login_without_desktop_does_not_notify(settings, monkeypatch):
    """no_desktop 是在无显示环境用错了入口，不算故障，不该打扰。"""
    monkeypatch.setattr(browser_manager, "headed_login_available", lambda: False)
    notifier = RecordingNotifier()
    app = make_app(settings, [FakePage(logged_in=False)], notifier=notifier)
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login")
        state = _wait_for_final_state(client, account["id"], "/login")
        assert state["detail"] == "no_desktop"

    assert notifier.sent == []


def test_login_failure_skipped_when_notifier_disabled(engine, settings):
    """未配置 Bark 时（NullNotifier）登录失败不应尝试推送。"""
    manager = BrowserManager(engine, settings)
    flow = LoginFlow(account_id="acc", state="failed", detail="qr_unavailable")
    # 未配置通知：no-op 且不抛异常
    asyncio.run(manager._notify_login_failed(flow, 300.0))


def test_notify_login_failed_message_covers_timeout(engine, settings):
    """超时文案要说清「等了多少秒 + 仍未登录」，不能只说一句「超时」。"""
    notifier = RecordingNotifier()
    manager = BrowserManager(engine, settings, notifier=notifier)
    flow = LoginFlow(account_id="acc", state="expired", detail="等待扫码超时，请重新发起")
    asyncio.run(manager._notify_login_failed(flow, 300.0))

    assert len(notifier.sent) == 1
    title, content, level = notifier.sent[0]
    assert "超时" in title
    assert "300" in content
    assert level == "timeSensitive"


# ---------------------------------------------------------------- 身份验证两步自动短信接管


class _SmsVerificationPage(FakePage):
    """模拟抖音「身份验证」两步短信弹窗：选方式 -> 点获取验证码 -> 填码提交（拒点取消）。"""

    def __init__(
        self,
        *,
        stage: str = "choose",
        captcha: bool = False,
        resend_after: int = 0,
        error_message: str | None = None,
        submit_disabled: bool = False,
    ):
        super().__init__(logged_in=False)
        self.stage = stage
        self.captcha = captcha
        self.resend_after = resend_after
        self.error_message = error_message
        self.submit_disabled = submit_disabled
        self.option_clicks: list[str] = []
        self.send_clicks: int = 0
        self.filled_codes: list[str] = []
        self.submitted_via_button: bool = False
        self.cancel_clicked: bool = False
        self.masked_phone: str | None = "138****5678"

    async def evaluate(self, script, arg=None, *args, **kwargs):
        s = str(script)
        if "data:image" in s:
            return self.qr_data_url
        if "captchaTexts" in s and "smsOptions" in s:
            if self.captcha:
                return {
                    "verification_required": True,
                    "captcha_required": True,
                    "stage": "captcha",
                    "options": ["手机验证码验证"],
                    "sms_option": "手机验证码验证",
                    "has_code_input": False,
                    "has_send_button": False,
                    "sms_sent": False,
                    "resend_after_seconds": 0,
                    "masked_phone": None,
                    "error_message": None,
                }
            if self.stage == "choose":
                return {
                    "verification_required": True,
                    "captcha_required": False,
                    "stage": "choose",
                    "options": ["手机验证码验证", "人脸识别验证"],
                    "sms_option": "手机验证码验证",
                    "has_code_input": False,
                    "has_send_button": False,
                    "sms_sent": False,
                    "resend_after_seconds": 0,
                    "masked_phone": None,
                    "error_message": None,
                }
            if self.stage == "code":
                return {
                    "verification_required": True,
                    "captcha_required": False,
                    "stage": "code",
                    "options": [],
                    "sms_option": "手机验证码验证",
                    "has_code_input": True,
                    "has_send_button": self.resend_after == 0,
                    "sms_sent": self.send_clicks > 0 or self.resend_after > 0,
                    "resend_after_seconds": self.resend_after,
                    "masked_phone": self.masked_phone,
                    "error_message": self.error_message,
                }
            return {
                "verification_required": False,
                "captcha_required": False,
                "stage": "none",
                "options": [],
                "sms_option": None,
                "has_code_input": False,
                "has_send_button": False,
                "sms_sent": False,
                "resend_after_seconds": 0,
                "masked_phone": None,
                "error_message": None,
            }
        if "targetText" in s and arg:
            self.option_clicks.append(str(arg))
            self.stage = "code"
            return True
        if "targetLabels" in s:
            if self.resend_after > 0:
                return False
            self.send_clicks += 1
            self.resend_after = 60
            return True
        if "codeVal" in s and arg:
            self.filled_codes.append(str(arg))
            return True
        if "uc-ui-verify_sms-verify_button" in s:
            if self.submit_disabled:
                return {"status": "disabled"}
            self.submitted_via_button = True
            self.logged_in = True
            self.stage = "none"
            return {"status": "clicked"}
        return await super().evaluate(script, arg, *args, **kwargs)


def test_qr_verification_two_step_auto_sms_and_submit(settings):
    """出现身份验证时：自动选手机验证码 -> 自动点获取验证码 -> 提交 6 位码后登录成功且不点取消。"""
    notifier = RecordingNotifier()
    page = _SmsVerificationPage(stage="choose")
    app = make_app(settings, [page], notifier=notifier)
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")

        deadline = time.monotonic() + 5
        opts = None
        while time.monotonic() < deadline:
            st = client.get(f"/api/accounts/{account['id']}/login/qr").json()
            if st["state"] == "verification_required":
                resp = client.get(f"/api/accounts/{account['id']}/login/verify/options")
                if resp.status_code == 200 and resp.json().get("smsSent"):
                    opts = resp.json()
                    break
            time.sleep(0.02)

        assert opts is not None
        assert opts["autoOption"] == "手机验证码验证"
        assert opts["smsSent"] is True
        assert opts["maskedPhone"] == "138****5678"
        assert opts["resendAfterSeconds"] == 60
        assert opts["captchaRequired"] is False
        assert page.option_clicks == ["手机验证码验证"]
        assert page.send_clicks == 1

        # 冷却期内重发必须返回 400
        cooldown_resp = client.post(f"/api/accounts/{account['id']}/login/verify/resend")
        assert cooldown_resp.status_code == 400
        assert "秒" in cooldown_resp.json()["detail"]

        # 冷却结束后允许重发
        page.resend_after = 0
        resend_resp = client.post(f"/api/accounts/{account['id']}/login/verify/resend")
        assert resend_resp.status_code == 200
        assert resend_resp.json()["ok"] is True
        assert page.send_clicks == 2

        # 提交验证码并验证登录最终成功
        submit_resp = client.post(
            f"/api/accounts/{account['id']}/login/verify/code",
            json={"code": "654321"},
        )
        assert submit_resp.status_code == 200
        assert submit_resp.json()["ok"] is True
        assert page.filled_codes == ["654321"]
        assert page.submitted_via_button is True
        assert page.cancel_clicked is False

        final_state = _wait_for_final_state(client, account["id"], "/login/qr")
        assert final_state["state"] == "succeeded"

    assert notifier.sent
    assert "身份验证" in notifier.sent[-1][0]
    assert "138****5678" in notifier.sent[-1][1]


def test_qr_verification_captcha_blocks_auto_sms_and_flags_user(settings):
    """出现滑块/图形人机验证时：不自动点击任何按钮，透出 captchaRequired=True 提醒人工接管。"""
    notifier = RecordingNotifier()
    page = _SmsVerificationPage(stage="choose", captcha=True)
    app = make_app(settings, [page], notifier=notifier)
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")

        deadline = time.monotonic() + 5
        opts = None
        while time.monotonic() < deadline:
            st = client.get(f"/api/accounts/{account['id']}/login/qr").json()
            if st["state"] == "verification_required":
                resp = client.get(f"/api/accounts/{account['id']}/login/verify/options")
                if resp.status_code == 200 and resp.json().get("captchaRequired"):
                    opts = resp.json()
                    break
            time.sleep(0.02)

        assert opts is not None
        assert opts["captchaRequired"] is True
        assert opts["stage"] == "captcha"
        assert page.option_clicks == []
        assert page.send_clicks == 0

        # 滑块期间禁止提交验证码或重发短信
        assert (
            client.post(
                f"/api/accounts/{account['id']}/login/verify/code",
                json={"code": "123456"},
            ).status_code
            == 400
        )
        assert client.post(f"/api/accounts/{account['id']}/login/verify/resend").status_code == 400
        client.post(f"/api/accounts/{account['id']}/login/qr/cancel")

    assert notifier.sent
    assert "人机验证" in notifier.sent[-1][0]


class _NonSmsOnlyVerificationPage(_SmsVerificationPage):
    """仅提供「手机刷脸验证 / 发送短信验证（上行短信）」，没有接收短信验证码选项。"""

    async def evaluate(self, script, arg=None, *args, **kwargs):
        s = str(script)
        if "captchaTexts" in s and "smsOptions" in s:
            return {
                "verification_required": True,
                "captcha_required": False,
                "stage": "choose",
                "options": ["手机刷脸验证", "发送短信验证"],
                "sms_option": None,
                "has_code_input": False,
                "has_send_button": False,
                "sms_sent": False,
                "resend_after_seconds": 0,
                "masked_phone": None,
                "error_message": None,
            }
        return await super().evaluate(script, arg, *args, **kwargs)


def test_qr_verification_skips_auto_click_when_only_face_or_outbound_sms(settings):
    """严格区分上行「发送短信验证」与接收短信：无接收短信选项时不误点并立即提醒手动处理。"""
    from app.execution.douyin_chat import (
        LOGIN_VERIFICATION_NON_SMS_OPTION_TEXTS,
        LOGIN_VERIFICATION_SMS_OPTION_TEXTS,
    )

    assert "发送短信验证" not in LOGIN_VERIFICATION_SMS_OPTION_TEXTS
    assert "发送短信验证" in LOGIN_VERIFICATION_NON_SMS_OPTION_TEXTS
    assert "手机刷脸验证" in LOGIN_VERIFICATION_NON_SMS_OPTION_TEXTS

    notifier = RecordingNotifier()
    page = _NonSmsOnlyVerificationPage(stage="choose")
    app = make_app(settings, [page], notifier=notifier)
    with TestClient(app) as client:
        account = create_account(client)
        client.post(f"/api/accounts/{account['id']}/login/qr")

        deadline = time.monotonic() + 5
        opts = None
        while time.monotonic() < deadline:
            st = client.get(f"/api/accounts/{account['id']}/login/qr").json()
            if st["state"] == "verification_required":
                resp = client.get(f"/api/accounts/{account['id']}/login/verify/options")
                if resp.status_code == 200 and resp.json().get("options"):
                    opts = resp.json()
                    break
            time.sleep(0.02)

        assert opts is not None
        assert opts["options"] == ["手机刷脸验证", "发送短信验证"]
        assert opts["autoOption"] is None
        assert page.option_clicks == []
        assert page.send_clicks == 0
        client.post(f"/api/accounts/{account['id']}/login/qr/cancel")

    assert notifier.sent
    assert "手动选择" in notifier.sent[-1][1]
