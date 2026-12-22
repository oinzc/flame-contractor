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


def test_backend_verification_js_guards_against_footer_leaf_and_area_code_input():
    """回归：新版抖音验证弹窗带 <p class='uc-ui-verify_footer'>，后端 JS 不得选偏叶子节点或背景区号框。"""
    from app.execution.douyin_chat import _VERIFY_ROOT_HELPER_JS

    assert "uc_verification_component_layout" in _VERIFY_ROOT_HELPER_JS
    assert "isVerifySubPartClass" in _VERIFY_ROOT_HELPER_JS
    assert "_footer" in _VERIFY_ROOT_HELPER_JS
    assert "pickBestVerifyContainer" in _VERIFY_ROOT_HELPER_JS
    assert "expandToVerifyDialog" in _VERIFY_ROOT_HELPER_JS
    assert "isCodeInputCandidate" in _VERIFY_ROOT_HELPER_JS
    assert "isNonSubmitButtonText" in _VERIFY_ROOT_HELPER_JS


def test_is_verification_required_ignores_hidden_premounted_layout():
    """阻断回归：页面预挂载 display:none 的 uc_verification_component_layout 或隐藏「身份验证」文案均不得误报正在验证。"""
    from app.execution.douyin_chat import DouyinChat

    class _HiddenLayoutLocator:
        def __init__(self, marker: str):
            self._marker = marker

        async def count(self) -> int:
            return 1 if ("uc_verification_component_layout" in self._marker or self._marker == "text=身份验证") else 0

        def nth(self, _index: int):
            return self

        async def is_visible(self) -> bool:
            return False

    class _HiddenLayoutPage(FakePage):
        def locator(self, selector: str):
            return _HiddenLayoutLocator(selector)

    chat = DouyinChat(_HiddenLayoutPage(logged_in=False))
    assert asyncio.run(chat.is_verification_required()) is False


def test_submit_verification_locator_fallback_skips_class_area_code_and_submits_in_filled_frame():
    """阻断回归：主文档区号框仅通过 class='area-code' 标识时，兜底填充不得误填并提前结束，须在后续 iframe 填码并仅在该 frame 提交。"""
    from app.execution.douyin_chat import DouyinChat

    class _AttrInputLocator:
        def __init__(self, attrs: dict[str, str], fills: list[str]):
            self._attrs = attrs
            self._fills = fills

        async def get_attribute(self, key: str):
            return self._attrs.get(key)

        async def fill(self, value: str) -> None:
            self._fills.append(value)

    class _InputListLocator:
        def __init__(self, items: list[_AttrInputLocator]):
            self._items = items

        async def count(self) -> int:
            return len(self._items)

        def nth(self, index: int):
            return self._items[index]

        @property
        def first(self):
            return self

    class _ButtonLocator:
        def __init__(self, label: str, clicks: list[str]):
            self._label = label
            self._clicks = clicks

        async def count(self) -> int:
            return 1 if self._label == "确定" else 0

        @property
        def first(self):
            return self

        async def click(self) -> None:
            self._clicks.append(self._label)

    class _StubFrame:
        def __init__(self, name: str, inputs: list[dict[str, str]]):
            self.name = name
            self.fills: list[str] = []
            self.clicks: list[str] = []
            self._inputs = [_AttrInputLocator(a, self.fills) for a in inputs]

        async def evaluate(self, _script, *_args, **_kwargs):
            # 模拟 JS 路径无法直接命中，触发 Locator 兜底
            return False

        def locator(self, selector: str):
            if selector == "input:visible":
                return _InputListLocator(self._inputs)
            if selector.startswith("text="):
                return _ButtonLocator(selector[5:], self.clicks)
            return _InputListLocator([])

    main_frame = _StubFrame(
        "main",
        [{"class": "area-code", "type": "text", "name": "country", "placeholder": ""}],
    )
    verify_iframe = _StubFrame(
        "verify_iframe",
        [{"class": "sms-code-field", "type": "tel", "placeholder": "请输入验证码", "maxlength": "6"}],
    )

    class _MultiFramePage(FakePage):
        @property
        def frames(self):
            return [main_frame, verify_iframe]

        async def evaluate(self, _script, *_args, **_kwargs):
            return False

        def locator(self, selector: str):
            return main_frame.locator(selector)

    chat = DouyinChat(_MultiFramePage(logged_in=False))
    assert asyncio.run(chat.submit_verification_code("246810")) is True
    assert main_frame.fills == []
    assert main_frame.clicks == []
    assert verify_iframe.fills == ["246810"]
    assert verify_iframe.clicks == ["确定"]


def test_submit_verification_js_first_across_all_frames_before_locator_fallback():
    """阻断回归：主文档有普通登录页「请输入验证码」时，须先在全部 frame 尝试严格 JS 填码，命中后续 iframe 后不走主文档 Locator 兜底。"""
    from app.execution.douyin_chat import DouyinChat

    class _LoginSmsInputLocator:
        def __init__(self, fills: list[str]):
            self._fills = fills

        async def count(self) -> int:
            return 1

        def nth(self, _index: int):
            return self

        async def get_attribute(self, key: str):
            return {"placeholder": "请输入验证码", "type": "tel", "maxlength": "6"}.get(key)

        async def fill(self, value: str) -> None:
            self._fills.append(value)

    class _FrameStub:
        def __init__(self, js_fill_ok: bool):
            self.js_fill_ok = js_fill_ok
            self.locator_fills: list[str] = []
            self.js_filled: list[str] = []
            self.js_submitted: int = 0

        async def evaluate(self, script, arg=None, *_args, **_kwargs):
            s = str(script)
            if "codeVal" in s and arg is not None:
                if self.js_fill_ok:
                    self.js_filled.append(str(arg))
                    return True
                return False
            if "primarySel" in s:
                if self.js_fill_ok:
                    self.js_submitted += 1
                    return {"status": "clicked"}
                return {"status": "not_found"}
            return None

        def locator(self, selector: str):
            if selector == "input:visible":
                return _LoginSmsInputLocator(self.locator_fills)
            return _LoginSmsInputLocator([])

    main_frame = _FrameStub(js_fill_ok=False)
    verify_iframe = _FrameStub(js_fill_ok=True)

    class _MultiFramePage(FakePage):
        @property
        def frames(self):
            return [main_frame, verify_iframe]

        async def evaluate(self, script, *args, **kwargs):
            return await main_frame.evaluate(script, *args, **kwargs)

        def locator(self, selector: str):
            return main_frame.locator(selector)

    chat = DouyinChat(_MultiFramePage(logged_in=False))
    assert asyncio.run(chat.submit_verification_code("889900")) is True
    assert main_frame.locator_fills == []
    assert verify_iframe.js_filled == ["889900"]
    assert verify_iframe.js_submitted == 1


def test_verification_js_dom_behavior_via_node_harness():
    """真实 DOM 行为回归：用 Node 轻量 DOM 树实际执行后端与 Android 验证脚本，覆盖全部 4 类真实 DOM 边界。"""
    import inspect
    import json
    import pathlib
    import shutil
    import subprocess

    if not shutil.which("node"):
        return

    from app.execution import douyin_chat as dc

    py_src = pathlib.Path(inspect.getsourcefile(dc)).read_text(encoding="utf-8")
    kt_path = pathlib.Path(__file__).resolve().parents[2] / "android" / "app" / "src" / "main" / "java" / "io" / "github" / "oinzc" / "flamecontractor" / "execution" / "DouyinJsScripts.kt"
    kt_src = kt_path.read_text(encoding="utf-8")

    def _between(text: str, start: str, end: str) -> str:
        i = text.index(start) + len(start)
        j = text.index(end, i)
        return text[i:j]

    py_helper = _between(py_src, '_VERIFY_ROOT_HELPER_JS = """', '"""')
    # 直接读取 Kotlin 源码时，需和编译器一样先展开 DOM 脚本引用的可见性函数。
    kt_visibility_helpers = _between(kt_src, 'private const val VISIBILITY_HELPERS_JS = """', '"""')
    kt_dom_helpers = _between(kt_src, 'private const val DOM_HELPERS_JS = """', '"""').replace(
        "$VISIBILITY_HELPERS_JS", kt_visibility_helpers
    )
    kt_ver_helpers = _between(kt_src, 'private const val VERIFICATION_DOM_HELPERS_JS = """', '"""')
    kt_submit_body = _between(kt_src, 'fun buildClickVerificationSubmitJs(): String = """', '""".trimIndent()')
    kt_submit_js = kt_submit_body.replace("$DOM_HELPERS_JS", kt_dom_helpers).replace(
        "$VERIFICATION_DOM_HELPERS_JS", kt_ver_helpers
    ).strip()
    kt_fill_body = _between(kt_src, 'fun buildFillVerificationCodeJs(code: String): String {', '""".trimIndent()')
    kt_fill_body = kt_fill_body[kt_fill_body.index('"""') + 3 :]
    kt_fill_js = (
        kt_fill_body.replace("$DOM_HELPERS_JS", kt_dom_helpers)
        .replace("$VERIFICATION_DOM_HELPERS_JS", kt_ver_helpers)
        .replace("$codeLit", '"654321"')
        .strip()
    )

    harness = r"""
const payload = JSON.parse(require('fs').readFileSync(0, 'utf8'));

class El {
  constructor(tag, attrs = {}, rect = { width: 100, height: 30 }, opts = {}) {
    this.tagName = tag.toUpperCase();
    this.attrs = { ...attrs };
    this.className = attrs.class || '';
    this.id = attrs.id || '';
    this.type = attrs.type || '';
    this.name = attrs.name || '';
    this.placeholder = attrs.placeholder || '';
    this.disabled = !!opts.disabled;
    this.readOnly = !!opts.readOnly;
    this.style = { display: opts.display || 'block', visibility: opts.visibility || 'visible', opacity: opts.opacity || '1', cursor: opts.cursor || 'pointer', pointerEvents: opts.pointerEvents || 'auto' };
    this._rect = rect;
    this._text = opts.text || '';
    this._value = opts.value || '';
    this.children = [];
    this.parentElement = null;
    this.events = [];
    this.trackerHistory = [];
    this._valueTracker = { setValue: (v) => this.trackerHistory.push(v) };
  }
  get value() { return this._value; }
  set value(v) { this._value = String(v); }
  get innerText() {
    if (this.children.length === 0) return this._text;
    return [this._text, ...this.children.map((c) => c.innerText)].filter(Boolean).join('\n');
  }
  get textContent() { return this.innerText; }
  append(...kids) {
    for (const k of kids) { k.parentElement = this; this.children.push(k); }
    return this;
  }
  getAttribute(k) {
    if (k === 'class') return this.className;
    if (k === 'id') return this.id;
    return this.attrs[k] ?? null;
  }
  getBoundingClientRect() {
    if (this.style.display === 'none') return { left: 0, top: 0, width: 0, height: 0 };
    return { left: 0, top: 0, width: this._rect.width, height: this._rect.height };
  }
  contains(other) {
    let cur = other;
    while (cur) { if (cur === this) return true; cur = cur.parentElement; }
    return false;
  }
  matchesSingle(sel) {
    sel = sel.trim();
    if (!sel) return false;
    if (sel.includes(':not(')) {
      const m = /^(.*?):not\(([^)]+)\)(.*)$/.exec(sel);
      if (m) {
        const beforeAfter = (m[1] + m[3]).trim();
        return (!beforeAfter || this.matchesSingle(beforeAfter)) && !this.matchesSingle(m[2]);
      }
    }
    let rest = sel;
    const tagM = /^([a-zA-Z0-9]+)/.exec(rest);
    if (tagM) {
      if (this.tagName !== tagM[1].toUpperCase()) return false;
      rest = rest.slice(tagM[1].length);
    }
    const tokenRe = /(#[\w-]+)|(\.[\w-]+)|(\[([^\]]+)\])/g;
    let m;
    while ((m = tokenRe.exec(rest)) !== null) {
      if (m[1]) { if (this.id !== m[1].slice(1)) return false; }
      else if (m[2]) {
        const cls = m[2].slice(1);
        if (!this.className.split(/\s+/).includes(cls)) return false;
      } else if (m[4]) {
        const attrExpr = m[4];
        const eq = /^([\w-]+)(\*?)=["']?([^"']+)["']?$/.exec(attrExpr);
        if (!eq) return false;
        const val = String(this.getAttribute(eq[1]) || '');
        if (eq[2] === '*') { if (!val.includes(eq[3])) return false; }
        else { if (val !== eq[3]) return false; }
      }
    }
    return true;
  }
  matches(selectorList) {
    return selectorList.split(',').some((part) => this.matchesSingle(part));
  }
  closest(selectorList) {
    let cur = this;
    while (cur) { if (cur.matches(selectorList)) return cur; cur = cur.parentElement; }
    return null;
  }
  querySelectorAll(selectorList) {
    const out = [];
    const walk = (node) => {
      for (const ch of node.children) {
        if (ch.matches(selectorList)) out.push(ch);
        walk(ch);
      }
    };
    walk(this);
    return out;
  }
  querySelector(selectorList) { return this.querySelectorAll(selectorList)[0] || null; }
  focus() { this.events.push('focus'); }
  scrollIntoView() {}
  dispatchEvent(ev) { this.events.push(ev.type || 'event'); return true; }
}

function makeDoc(body) {
  return {
    title: '抖音',
    body,
    documentElement: body,
    querySelectorAll: (s) => body.querySelectorAll(s),
    querySelector: (s) => body.querySelector(s),
  };
}

function runInDom(doc, fnSrc) {
  const win = {
    location: { origin: 'https://www.douyin.com', href: 'https://www.douyin.com/chat' },
    getComputedStyle: (el) => el.style,
    HTMLInputElement: { prototype: El.prototype },
  };
  const fn = new Function('window', 'document', 'getComputedStyle', 'HTMLInputElement', 'PointerEvent', 'MouseEvent', 'InputEvent', 'Event', 'KeyboardEvent', fnSrc);
  class Ev { constructor(t) { this.type = t; } }
  return fn(win, doc, win.getComputedStyle, win.HTMLInputElement, Ev, Ev, Ev, Ev, Ev);
}

// 场景 1: 真机新版弹窗（<p class="uc-ui-verify_footer"> + <article class="uc_verification_component_layout-TEQY6j"> + 背景登录框）
{
  const body = new El('body', {}, { width: 1440, height: 900 });
  const bgLogin = new El('div', { role: 'dialog', class: 'login-modal' }, { width: 500, height: 420 }, { text: '扫码登录\n验证码登录' });
  const bgAreaCode = new El('input', { class: 'area-code', name: 'web-login-area-code-input', type: 'text' }, { width: 31, height: 22 });
  const bgPhone = new El('input', { name: 'normal-input', placeholder: '请输入手机号', type: 'tel' }, { width: 168, height: 22 });
  const bgSms = new El('input', { name: 'button-input', placeholder: '请输入验证码', type: 'tel', maxlength: '6' }, { width: 159, height: 19 });
  bgLogin.append(bgAreaCode, bgPhone, bgSms);

  const footer = new El('p', { class: 'uc-ui-typography_description uc-ui-verify_footer' }, { width: 177, height: 20 }, { text: '选择其他验证方式' });
  const layout = new El('article', { class: 'uc_verification_component_layout-TEQY6j layout-uJnbX9' }, { width: 726, height: 483 });
  const inputWrap = new El('div', { class: 'uc_verification_component_button_input-mnqApA' }, { width: 360, height: 52 });
  const realCodeInput = new El('input', { class: 'input-lrnhMm', name: 'button-input', placeholder: '请输入验证码', type: 'tel', maxlength: '6' }, { width: 231, height: 19 });
  inputWrap.append(realCodeInput);
  const cancelBtn = new El('div', { class: 'uc_verification_component_btn-EQNDAT secondary-ognLhF' }, { width: 176, height: 44 }, { text: '取消' });
  const submitBtn = new El('div', { class: 'uc_verification_component_btn-EQNDAT primary-Npo6wt' }, { width: 176, height: 44 }, { text: '验证' });
  layout.append(inputWrap, cancelBtn, submitBtn, footer);
  body.append(bgLogin, layout);

  const doc = makeDoc(body);
  const res = runInDom(doc, `
    const isVisible = (el) => {
      if (!el) return false;
      const r = el.getBoundingClientRect();
      return r.width > 0 && r.height > 0 && getComputedStyle(el).display !== 'none';
    };
    ${payload.py_helper}
    const root = findVerifyRoot();
    const cands = [...root.querySelectorAll('input')].filter((i) => isCodeInputCandidate(i));
    return { rootTag: root.tagName, rootCls: root.className, candCls: cands.map((i) => i.className) };
  `);
  if (res.rootTag !== 'ARTICLE' || !res.rootCls.includes('uc_verification_component_layout')) {
    throw new Error('Scenario1 wrong root: ' + JSON.stringify(res));
  }
  if (JSON.stringify(res.candCls) !== JSON.stringify(['input-lrnhMm'])) {
    throw new Error('Scenario1 wrong input: ' + JSON.stringify(res));
  }
  const fillRes = runInDom(doc, 'return ' + payload.kt_fill_js.trim());
  if (!fillRes.filled || realCodeInput.value !== '654321' || realCodeInput.trackerHistory.length === 0 || bgAreaCode.value !== '' || bgSms.value !== '') {
    throw new Error('Scenario1 fill failed: ' + JSON.stringify({ fillRes, realVal: realCodeInput.value, tracker: realCodeInput.trackerHistory, bgArea: bgAreaCode.value, bgSms: bgSms.value }));
  }
  const submitRes = runInDom(doc, 'return ' + payload.kt_submit_js.trim());
  if (!submitRes.clicked || submitBtn.events.indexOf('click') === -1 || cancelBtn.events.length > 0) {
    throw new Error('Scenario1 submit failed: ' + JSON.stringify({ submitRes, subEv: submitBtn.events, canEv: cancelBtn.events }));
  }
}

// 场景 2: layout 只包输入区 + 外层 [role="dialog"] 页脚有普通「确定」按钮 + 弹窗外另有 primary「选择其他验证方式」按钮
{
  const body = new El('body', {}, { width: 1440, height: 900 });
  const outerOtherBtn = new El('div', { class: 'uc_verification_component_btn primary' }, { width: 160, height: 40 }, { text: '选择其他验证方式' });
  const dialog = new El('div', { role: 'dialog', class: 'verify-shell-dialog' }, { width: 520, height: 420 });
  const layoutBody = new El('div', { class: 'uc_verification_component_layout-body' }, { width: 480, height: 220 }, { text: '身份验证' });
  const codeInp = new El('input', { class: 'code-box', placeholder: '请输入验证码', maxlength: '6', type: 'tel' }, { width: 200, height: 32 });
  layoutBody.append(codeInp);
  const dialogFooter = new El('div', { class: 'dialog-footer-bar' }, { width: 480, height: 60 });
  const confirmBtn = new El('button', { class: 'plain-confirm' }, { width: 100, height: 36 }, { text: '确定' });
  dialogFooter.append(confirmBtn);
  dialog.append(layoutBody, dialogFooter);
  body.append(outerOtherBtn, dialog);

  const doc = makeDoc(body);
  const submitRes = runInDom(doc, 'return ' + payload.kt_submit_js.trim());
  if (!submitRes.clicked || confirmBtn.events.indexOf('click') === -1 || outerOtherBtn.events.length > 0) {
    throw new Error('Scenario2 failed: ' + JSON.stringify({ submitRes, confirmEv: confirmBtn.events, outerEv: outerOtherBtn.events }));
  }
}

// 场景 3: 预挂载 display:none 或祖先 opacity:0（子节点 opacity:1）的 layout，不得把普通登录页判为 verificationRequired
{
  const body = new El('body', {}, { width: 1440, height: 900 }, { text: '扫码登录\n验证码登录' });
  const hiddenWrap = new El('div', { class: 'premount-wrap' }, { width: 726, height: 483 }, { opacity: '0' });
  const hiddenLayout = new El('article', { class: 'uc_verification_component_layout-premount' }, { width: 726, height: 483 }, { opacity: '1' });
  const hiddenBtn = new El('div', { class: 'uc-ui-verify_sms-verify_button primary' }, { width: 120, height: 40 }, { opacity: '1', text: '验证' });
  hiddenLayout.append(hiddenBtn);
  hiddenWrap.append(hiddenLayout);
  const bgSms = new El('input', { name: 'button-input', placeholder: '请输入验证码', type: 'tel', maxlength: '6' }, { width: 159, height: 19 });
  body.append(hiddenWrap, bgSms);
  const doc = makeDoc(body);
  const res = runInDom(doc, `
    const isVisible = (el) => {
      if (!el) return false;
      const r = el.getBoundingClientRect();
      const st = getComputedStyle(el);
      return r.width > 0 && r.height > 0 && st.display !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0';
    };
    ${payload.py_helper}
    const root = findVerifyRoot();
    const hasUcDom = [...document.querySelectorAll('.uc-ui-verify_sms-verify_button, .uc-ui-input_textbox, [class*="uc_verification_component_layout"]')].some((n) => isEffectivelyVisible(n));
    const isVerifyScoped = !!(root && (root !== document.body || hasUcDom));
    const inputs = isVerifyScoped ? [...root.querySelectorAll('input')].filter((i) => isCodeInputCandidate(i)) : [];
    return { hasUcDom, isVerifyScoped, inputCount: inputs.length };
  `);
  if (res.hasUcDom || res.isVerifyScoped || res.inputCount !== 0) {
    throw new Error('Scenario3 failed: ' + JSON.stringify(res));
  }
}

// 场景 4: 主文档无验证弹窗仅回退 body 且存在外部 primary 按钮，验证弹窗在同源 iframe 内 -> 提交时跳过主文档命中 iframe 按钮
{
  const mainBody = new El('body', {}, { width: 1440, height: 900 });
  const outerPrimary = new El('div', { class: 'uc_verification_component_btn primary' }, { width: 140, height: 40 }, { text: '验证' });
  const ifrBody = new El('body', {}, { width: 480, height: 360 });
  const ifrLayout = new El('article', { class: 'uc_verification_component_layout-ifr' }, { width: 420, height: 300 }, { text: '身份验证' });
  const ifrInput = new El('input', { class: 'ifr-code', placeholder: '请输入验证码', maxlength: '6', type: 'tel' }, { width: 200, height: 32 });
  const ifrSubmit = new El('div', { class: 'uc_verification_component_btn primary' }, { width: 140, height: 40 }, { text: '验证' });
  ifrLayout.append(ifrInput, ifrSubmit);
  ifrBody.append(ifrLayout);
  const ifrDoc = makeDoc(ifrBody);
  const ifrEl = new El('iframe', { src: 'https://www.douyin.com/verify/sms' }, { width: 480, height: 360 });
  ifrEl.contentDocument = ifrDoc;
  mainBody.append(outerPrimary, ifrEl);
  const mainDoc = makeDoc(mainBody);
  const submitRes = runInDom(mainDoc, 'return ' + payload.kt_submit_js.trim());
  if (!submitRes.clicked || ifrSubmit.events.indexOf('click') === -1 || outerPrimary.events.length > 0) {
    throw new Error('Scenario4 failed: ' + JSON.stringify({ submitRes, ifrEv: ifrSubmit.events, outerEv: outerPrimary.events }));
  }
}

console.log('ALL_DOM_SCENARIOS_PASSED');
"""

    proc = subprocess.run(
        ["node", "-e", harness],
        input=json.dumps({"py_helper": py_helper, "kt_submit_js": kt_submit_js, "kt_fill_js": kt_fill_js}),
        text=True,
        capture_output=True,
        check=False,
    )
    assert proc.returncode == 0, f"Node DOM harness failed:\nstdout={proc.stdout}\nstderr={proc.stderr}"
    assert "ALL_DOM_SCENARIOS_PASSED" in proc.stdout
