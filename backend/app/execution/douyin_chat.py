import asyncio
import json
import logging
import re
import unicodedata
from collections import Counter
from dataclasses import dataclass
from typing import Awaitable, Callable

# 关键：必须用「模块引用 + 运行期取值」，不能在导入时 `from .selectors import X`
# 捕获常量——那样 selector 热更新对这个文件就失效了。
from . import selectors as _s

logger = logging.getLogger(__name__)

# 抖音输入框发送后会残留零宽字符，普通 strip() 判不清空
_BLANK_RE = re.compile(r"[\s\u200b\u200c\u200d\ufeff]+")
_UNREAD_COUNT_SUFFIX_RE = re.compile(r"\(\d+\)$")

MAX_LIST_SCROLLS = 40
WARMUP_SCROLLS = 5
OPEN_LIST_TOP_RECHECK_STEPS = 2
# 会话页只等 DOM 就绪（不等全部静态资源），慢网络下也留有足够余量
CHAT_PAGE_TIMEOUT_MS = 60_000
SEARCH_RESULTS_TIMEOUT = 12.0
OPEN_CONFIRM_TIMEOUT = 8.0
EDITOR_READY_TIMEOUT = 8.0
# 全量扫描会话列表：滚动轮数上限 + 触底多轮静置防漏扫
SCAN_MAX_ROUNDS = 160
SCAN_BOTTOM_SETTLE_ROUNDS = 3
SCAN_MID_IDLE_ROUNDS = 4
SCAN_NO_NEW_ITEMS_ROUNDS = 12
SCAN_DEFAULT_STEP_PX = 450
SCAN_MIN_STEP_PX = 240
SCAN_MAX_STEP_PX = 520
SCAN_BOTTOM_PULLBACK_PX = 160


def compute_scan_scroll_step(client_height: int | float | None) -> int:
    """按可见列表高度 60% 计算重叠滚动步长，防止虚拟列表跨屏跳漏行。"""
    if not isinstance(client_height, (int, float)) or client_height <= 0:
        return SCAN_DEFAULT_STEP_PX
    return max(SCAN_MIN_STEP_PX, min(SCAN_MAX_STEP_PX, int(client_height * 0.60)))


# 抖音官方火花图标路径目录覆盖的全部 6 种关系类型
KNOWN_SPARK_KINDS = ("couple", "family", "soulmate", "mate", "bosom", "normal")


def parse_flame_icon_kind(src: str | None) -> str | None:
    """从抖音官方火花图标 URL 解析种类；命中 flame_icon 但未匹配已知目录时兜底 normal。"""
    if not isinstance(src, str):
        return None
    cleaned = src.strip()
    if not cleaned:
        return None
    path = cleaned.split("?", 1)[0].split("#", 1)[0].lower()
    if "flame_icon" not in path:
        return None
    for kind in KNOWN_SPARK_KINDS:
        if f"/{kind}/" in path:
            return kind
    tail = path.split("flame_icon/", 1)[1] if "flame_icon/" in path else ""
    for segment in tail.split("/"):
        if segment in KNOWN_SPARK_KINDS:
            return segment
    return "normal"


def parse_flame_lit_today(
    src: str | None,
    streak_days: int | None,
    streak_label: str | None,
) -> bool | None:
    """与 Android 端保持一致的保守判定：
    - 图标文件名含 `gray_` -> `False`（灰火，今日未点亮）；
    - 仅当命中非灰官方 `flame_icon`、正整数天数 `streak_days > 0` 且无「重燃 / 消失 / 点亮中」特殊标签 -> `True`（今日已点亮）；
    - 其余一律返回 `None`（未知/无火花/特殊态），绝不误判为今日已亮。
    """
    if not isinstance(src, str):
        return None
    cleaned = src.strip()
    if not cleaned:
        return None
    path = cleaned.split("?", 1)[0].split("#", 1)[0].lower()
    if "flame_icon" not in path:
        return None
    file_name = path.rsplit("/", 1)[-1]
    if "gray_" in file_name:
        return False
    if not file_name:
        return None
    if not isinstance(streak_days, int) or isinstance(streak_days, bool) or streak_days <= 0:
        return None
    label = (streak_label or "").strip()
    if label and any(token in label for token in ("重燃", "消失", "点亮中")):
        return None
    return True
# 「身份验证」风控弹窗里已知的验证方式文案（2026-10-14 真实弹窗截图核准 + 2026-11 uc-ui-verify 常见文案）。
# 点击按可见文案匹配，抖音改版后新增方式不会被点（UI 只展示检测到的）。
LOGIN_VERIFICATION_SMS_OPTION_TEXTS = (
    "接收短信验证码",
    "接收短信验证",
    "手机验证码验证",
    "手机短信验证",
    "短信验证码验证",
    "短信验证",
)
LOGIN_VERIFICATION_NON_SMS_OPTION_TEXTS = (
    "手机刷脸验证",
    "手机刷脸认证",
    "人脸识别验证",
    "刷脸验证",
    "扫脸验证",
    "发送短信验证",
    "发送短信验证码",
    "授权历史记录验证",
    "扫码验证",
    "邮箱智能验证",
    "客服协助验证",
)
LOGIN_VERIFICATION_OPTION_TEXTS = (
    *LOGIN_VERIFICATION_SMS_OPTION_TEXTS,
    *LOGIN_VERIFICATION_NON_SMS_OPTION_TEXTS,
)
LOGIN_VERIFICATION_SEND_BUTTON_TEXTS = (
    "获取验证码",
    "发送验证码",
    "获取短信验证码",
    "免费获取验证码",
)
LOGIN_VERIFICATION_RESEND_BUTTON_TEXTS = (
    *LOGIN_VERIFICATION_SEND_BUTTON_TEXTS,
    "重新发送验证码",
    "重新发送",
    "重新获取",
)
LOGIN_VERIFICATION_CAPTCHA_TEXTS = (
    "向右滑动",
    "拖动滑块",
    "滑动拼图",
    "按顺序点击",
    "请完成下列验证",
    "请点击图中",
    "旋转图片",
    "验证码中间页",
    "访问验证",
)
LOGIN_VERIFICATION_CAPTCHA_SELECTORS = (
    'iframe[src*="captcha"]',
    'iframe[src*="bdturing"]',
    'iframe[src*="rmc.bytedance"]',
    '#captcha-verify-image',
    '[id*="captcha"]',
    '[class*="captcha_verify"]',
    '[class*="secsdk-captcha"]',
    '[class*="bdturing"]',
)
_VERIFY_ROOT_HELPER_JS = """
          const isEffectivelyVisible = (el) => {
            if (!isVisible(el)) return false;
            let cur = el.parentElement;
            let depth = 0;
            while (cur && cur.tagName !== 'HTML' && depth < 12) {
              if (cur.getAttribute && cur.getAttribute('aria-hidden') === 'true') return false;
              const st = getComputedStyle(cur);
              if (st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0')) return false;
              cur = cur.parentElement;
              depth += 1;
            }
            return true;
          };
          const isVerifyContainerTag = (el) => {
            if (!el || !el.tagName) return false;
            const tag = String(el.tagName).toUpperCase();
            return !['P', 'SPAN', 'A', 'BUTTON', 'INPUT', 'LABEL', 'IMG', 'SVG', 'I'].includes(tag);
          };
          const isVerifySubPartClass = (cls) => {
            const c = String(cls || '').toLowerCase();
            return c.includes('_footer') || c.includes('-footer') ||
              c.includes('_header') || c.includes('-header') ||
              c.includes('_btn') || c.includes('_button') ||
              c.includes('_typography') || c.includes('_avatar') ||
              c.includes('_list_item') || c.includes('_button_input');
          };
          const hasVerifyContent = (el) => {
            if (!el) return false;
            try {
              if (el.querySelector && el.querySelector(
                '[class*="uc_verification"], [class*="uc-ui-verify"], .uc-ui-input_textbox, .uc-ui-verify_sms-verify_button'
              )) return true;
              const txt = String(el.innerText || el.textContent || '');
              return ['身份验证', '安全验证', '为了你的账号安全', '请选择验证方式', '接收短信验证码', '接收短信验证', '手机验证码验证', '选择其他验证方式', '短信已发送', '验证码已发送', '已发送至']
                .some((k) => txt.includes(k));
            } catch (_) {
              return false;
            }
          };
          const rectMetrics = (el) => {
            try {
              const r = el && el.getBoundingClientRect ? el.getBoundingClientRect() : null;
              if (!r || r.width <= 0 || r.height <= 0) return { w: 0, h: 0, area: 0 };
              return { w: r.width, h: r.height, area: r.width * r.height };
            } catch (_) {
              return { w: 0, h: 0, area: 0 };
            }
          };
          const pickBestVerifyContainer = (candidates) => {
            const unique = [...new Set(candidates.filter(Boolean))];
            if (!unique.length) return null;
            const outermost = unique.filter((node) => !unique.some((other) => other !== node && other.contains && other.contains(node)));
            const pool = outermost.length ? outermost : unique;
            let best = pool[0];
            let bestScore = -1;
            for (const el of pool) {
              const m = rectMetrics(el);
              const cls = typeof el.className === 'string' ? el.className.toLowerCase() : '';
              let hasInputs = false;
              try { hasInputs = el.querySelectorAll('input').length > 0; } catch (_) {}
              let score = m.area;
              if (cls.includes('uc_verification_component_layout')) score += 2000000;
              else if (cls.includes('uc_verification_component')) score += 1500000;
              if (hasInputs) score += 500000;
              if (score >= bestScore) { bestScore = score; best = el; }
            }
            return best;
          };
          const isNonSubmitButtonText = (txt) => {
            const t = String(txt || '').replace(/\\s+/g, '').trim();
            if (!t) return false;
            return t.includes('其他验证') || t.includes('切换验证') ||
              t.includes('获取验证码') || t.includes('发送验证码') ||
              t.includes('重新发送') || t.includes('重新获取') ||
              t.includes('刷新') || t === '取消' || t === '返回' || t === '关闭';
          };
          const containsBackgroundLoginForm = (el) => {
            if (!el) return false;
            try {
              for (const inp of (el.querySelectorAll ? el.querySelectorAll('input') : [])) {
                if (!isEffectivelyVisible(inp)) continue;
                const meta = `${inp.getAttribute('name') || ''} ${inp.getAttribute('placeholder') || ''} ${inp.className || ''}`.toLowerCase();
                if (meta.includes('area-code') || meta.includes('areacode') ||
                    meta.includes('请输入手机号') || meta.includes('phone') || meta.includes('mobile')) {
                  return true;
                }
              }
              const txt = String(el.innerText || el.textContent || '');
              if (txt.includes('扫码登录') && txt.includes('验证码登录')) return true;
            } catch (_) {}
            return false;
          };
          const expandToVerifyDialog = (el) => {
            if (!el) return el;
            let cur = el.parentElement;
            let depth = 0;
            while (cur && cur !== document.body && cur !== document.documentElement && depth < 4) {
              const cls = typeof cur.className === 'string' ? cur.className.toLowerCase() : '';
              const isDialog = (cur.getAttribute && cur.getAttribute('role') === 'dialog') ||
                cls.includes('semi-modal') || cls.includes('verify-modal') ||
                cls.includes('verifydialog') || cls.includes('modal') || cls.includes('dialog');
              if (isDialog && isEffectivelyVisible(cur) && isVerifyContainerTag(cur) &&
                  !isVerifySubPartClass(cls) && !containsBackgroundLoginForm(cur)) {
                const m = rectMetrics(cur);
                if (m.w >= 160 && m.h >= 80) return cur;
              }
              cur = cur.parentElement;
              depth += 1;
            }
            return el;
          };
          const isCodeInputCandidate = (inp) => {
            if (!inp || !isEffectivelyVisible(inp) || inp.disabled || inp.readOnly) return false;
            const tp = String(inp.type || '').toLowerCase();
            if (['hidden', 'password', 'checkbox', 'radio', 'file', 'submit', 'button'].includes(tp)) return false;
            const ph = String(inp.getAttribute ? (inp.getAttribute('placeholder') || '') : (inp.placeholder || ''));
            const nm = String(inp.getAttribute ? (inp.getAttribute('name') || '') : (inp.name || '')).toLowerCase();
            const aria = String(inp.getAttribute ? (inp.getAttribute('aria-label') || '') : '').toLowerCase();
            const cls = typeof inp.className === 'string' ? inp.className.toLowerCase() : '';
            const combined = `${ph} ${nm} ${aria} ${cls}`.toLowerCase();
            if (combined.includes('搜索') || combined.includes('search') || combined.includes('手机号') ||
                combined.includes('phone') || combined.includes('mobile') || combined.includes('邮箱') ||
                combined.includes('area-code') || combined.includes('areacode') ||
                combined.includes('country-code') || combined.includes('区号')) return false;
            const ac = String(inp.getAttribute ? (inp.getAttribute('autocomplete') || '') : '').toLowerCase();
            const ml = String(inp.getAttribute ? (inp.getAttribute('maxlength') || '') : '');
            return !!(inp.closest && inp.closest('.uc-ui-input_textbox, [class*="uc-ui-verify"], [class*="uc_verification_component_button_input"], [class*="uc_verification_component_layout"]')) ||
              ac === 'one-time-code' || ph.includes('验证码') || aria.includes('验证码') ||
              nm.includes('code') || nm.includes('sms') ||
              (tp === 'number' && ['4', '6', '8'].includes(ml)) || ml === '1';
          };
          const findVerifyRoot = () => {
            const explicitSelectors = [
              '[class*="uc_verification_component_layout"]',
              '.uc_verification_component',
              '[class*="uc-ui-verify"][class*="container"]',
              '[class*="uc-ui-verify"][class*="modal"]',
              '[class*="uc-ui-verify"][class*="dialog"]',
              '[class*="uc-ui-verify"][class*="wrapper"]',
              '[class*="uc-ui-verify"][class*="layout"]',
              '[class*="verify-modal"]',
              '[class*="verifyDialog"]',
            ];
            const explicitHits = [];
            for (const sel of explicitSelectors) {
              try {
                for (const n of document.querySelectorAll(sel)) {
                  const cls = typeof n.className === 'string' ? n.className : '';
                  const m = rectMetrics(n);
                  if (isEffectivelyVisible(n) && isVerifyContainerTag(n) && !isVerifySubPartClass(cls) && m.w >= 120 && m.h >= 60) {
                    explicitHits.push(n);
                  }
                }
              } catch (_) {}
            }
            if (explicitHits.length) return expandToVerifyDialog(pickBestVerifyContainer(explicitHits));
            const ucHits = [];
            try {
              for (const el of document.querySelectorAll('[class*="uc_verification"], [class*="uc-ui-verify"]')) {
                if (!isEffectivelyVisible(el)) continue;
                const elCls = typeof el.className === 'string' ? el.className : '';
                const elM = rectMetrics(el);
                if (isVerifyContainerTag(el) && !isVerifySubPartClass(elCls) && elM.w >= 120 && elM.h >= 60) {
                  ucHits.push(el);
                  continue;
                }
                let cur = el.parentElement;
                let depth = 0;
                while (cur && cur !== document.body && cur !== document.documentElement && depth < 8) {
                  const pCls = typeof cur.className === 'string' ? cur.className : '';
                  const pm = rectMetrics(cur);
                  if (isEffectivelyVisible(cur) && isVerifyContainerTag(cur) && !isVerifySubPartClass(pCls) &&
                      pm.w >= 200 && pm.h >= 120 && !containsBackgroundLoginForm(cur)) {
                    const low = pCls.toLowerCase();
                    const hasDialogHint = cur.tagName === 'ARTICLE' || cur.getAttribute('role') === 'dialog' ||
                      low.includes('uc_verification') || low.includes('uc-ui-verify') ||
                      low.includes('verify') || low.includes('modal') || low.includes('dialog');
                    let hasInnerInput = false;
                    try { hasInnerInput = cur.querySelectorAll('input').length > 0; } catch (_) {}
                    if (hasDialogHint || hasInnerInput) {
                      ucHits.push(cur);
                      break;
                    }
                  }
                  cur = cur.parentElement;
                  depth += 1;
                }
              }
            } catch (_) {}
            if (ucHits.length) return expandToVerifyDialog(pickBestVerifyContainer(ucHits));
            const dialogHits = [];
            try {
              for (const dlg of document.querySelectorAll('[role="dialog"], .semi-modal, [class*="modal"]')) {
                const dm = rectMetrics(dlg);
                if (isEffectivelyVisible(dlg) && isVerifyContainerTag(dlg) && !containsBackgroundLoginForm(dlg) &&
                    dm.w >= 160 && dm.h >= 80 && hasVerifyContent(dlg)) {
                  dialogHits.push(dlg);
                }
              }
            } catch (_) {}
            if (dialogHits.length) return dialogHits[dialogHits.length - 1];
            return document.body || null;
          };
"""
SCAN_IDLE_ROUNDS = 3
IDENTITY_RESPONSE_PATHS = (
    "/aweme/v1/web/im/user/info",
    "/aweme/v1/web/user/profile/other",
    "/aweme/v1/web/user/profile/scene",
)
# 会话列表的丰富数据由 imapi 以 protobuf 返回；其中每个群会话对象同时带有
# conversation_id、会话类型和展示名称。只监听初始化响应，不保存完整响应体。
CONVERSATION_RESPONSE_PATHS = (
    "/v1/message/get_message_by_init",
)
IDENTITY_LABEL_FIELDS = ("remark_name", "nickname", "unique_id", "short_id")
IDENTITY_ID_FIELDS = ("sec_uid", "sec_user_id", "uid", "user_id")

# 抖音网页版 IM 会把最近拉取过的用户信息缓存在浏览器的 IndexedDB（如 <uid>_user）中；
# 缓存未过期时打开会话不再重发 /aweme/v1/web/im/user/info 请求。网络响应未观察到
# 身份时只读读取本地 IndexedDB 缓存，仍走同一套严格去重/同名冲突校验。
_READ_INDEXEDDB_IDENTITIES_JS = """async () => {
  if (typeof indexedDB === 'undefined' || typeof indexedDB.databases !== 'function') {
    return [];
  }
  const pick = (item) => {
    if (!item || typeof item !== 'object') return null;
    const v = item.value && typeof item.value === 'object' ? item.value : item;
    if (!v || typeof v !== 'object') return null;
    const secUid = v.sec_uid || v.sec_user_id || v.secUid || v.secUserId || null;
    const uid = v.uid || v.user_id || v.userId || null;
    if (!secUid && !uid) return null;
    return {
      sec_uid: secUid,
      uid: uid,
      unique_id: v.unique_id || v.uniqueId || null,
      short_id: v.short_id || v.shortId || null,
      nickname: v.nickname || v.nickName || null,
      remark_name: v.remark_name || v.remarkName || null,
    };
  };
  const readDb = (name) => new Promise((resolve) => {
    let settled = false;
    const done = (rows) => {
      if (!settled) {
        settled = true;
        resolve(rows);
      }
    };
    const timer = setTimeout(() => done([]), 1500);
    try {
      const req = indexedDB.open(name);
      req.onerror = () => { clearTimeout(timer); done([]); };
      req.onblocked = () => { clearTimeout(timer); done([]); };
      req.onsuccess = () => {
        const db = req.result;
        const stores = Array.from(db.objectStoreNames || []);
        if (!stores.length) {
          clearTimeout(timer);
          try { db.close(); } catch {}
          done([]);
          return;
        }
        const out = [];
        let pending = stores.length;
        const finishOne = () => {
          pending -= 1;
          if (pending <= 0) {
            clearTimeout(timer);
            try { db.close(); } catch {}
            done(out);
          }
        };
        for (const storeName of stores) {
          try {
            const tx = db.transaction(storeName, 'readonly');
            const store = tx.objectStore(storeName);
            const allReq = store.getAll();
            allReq.onsuccess = () => {
              for (const raw of allReq.result || []) {
                const picked = pick(raw);
                if (picked) out.push(picked);
              }
              finishOne();
            };
            allReq.onerror = () => finishOne();
          } catch {
            finishOne();
          }
        }
      };
    } catch {
      clearTimeout(timer);
      done([]);
    }
  });
  try {
    const dbs = await indexedDB.databases();
    const userDbs = (dbs || [])
      .map((d) => d && d.name)
      .filter((name) => typeof name === 'string' && name.toLowerCase().includes('user'));
    const results = [];
    for (const name of userDbs) {
      const rows = await readDb(name);
      results.push(...rows);
    }
    return results;
  } catch {
    return [];
  }
}"""


def _item_selectors() -> tuple:
    """运行期返回「会话列表项 + 搜索结果行」两组选择器（随 bundle 热更）。"""
    return (_s.CONVERSATION_ITEM, _s.SEARCH_RESULT_ITEM)


def _chat_editor_selectors() -> tuple[str, ...]:
    """返回运行期编辑器选择器，首选 bundle 配置并保留兼容回退。"""
    configured = getattr(_s, "CHAT_EDITOR_SELECTORS", (_s.CHAT_EDITOR,))
    if isinstance(configured, str):
        configured = (configured,)
    return tuple(dict.fromkeys((_s.CHAT_EDITOR, *configured)))


class DomChangedError(RuntimeError):
    """关键页面结构不存在，说明抖音页面已改版。"""


class SendOutcomeUnknownError(RuntimeError):
    """已触发不可逆发送动作，但页面未给出足够证据确认结果。"""


def _has_new_media_bubble(
    before: tuple[str, ...] | list[str] | None,
    current: tuple[str, ...] | list[str] | None,
) -> bool:
    """判断消息列表是否出现了发送前不存在的媒体气泡。

    不能只比较总图片数：抖音的虚拟列表可能在插入新消息时回收旧节点，
    导致数量不变。用签名的多重集合比较，既能识别新增消息，也不会把
    「旧节点被回收」误报成成功。
    """
    if before is None or current is None:
        return False
    return bool(Counter(current) - Counter(before))


@dataclass
class ConversationOpen:
    opened: bool
    title: str | None
    exact: bool
    platform_user_id: str | None = None
    identity_verified: bool = False
    platform_conversation_id: str | None = None
    conversation_type: str | None = None


@dataclass(frozen=True)
class IdentityRecord:
    """抖音用户信息响应中可用于展示/核对的一条身份快照。"""

    platform_user_id: str
    platform_handle: str | None = None
    platform_handle_source: str | None = None
    nickname: str | None = None
    remark_name: str | None = None


@dataclass(frozen=True)
class IdentityMatch:
    """会话标题与平台身份的安全匹配结果。"""

    status: str
    platform_user_id: str | None = None
    platform_handle: str | None = None
    platform_nickname: str | None = None
    source: str | None = None
    candidate_count: int = 0
    detail: str | None = None

    def as_entry_fields(self) -> dict[str, object]:
        return {
            "platform_user_id": self.platform_user_id,
            "platform_handle": self.platform_handle,
            "identity_status": self.status,
            "identity_source": self.source,
            "identity_candidate_count": self.candidate_count,
            "identity_detail": self.detail,
        }


@dataclass(frozen=True)
class ConversationRecord:
    """抖音会话初始化响应中的群会话身份。"""

    platform_conversation_id: str
    title: str
    conversation_type: str = "group"


@dataclass(frozen=True)
class ConversationMatch:
    """会话标题与群会话唯一 ID 的安全匹配结果。"""

    status: str
    platform_conversation_id: str | None = None
    conversation_type: str | None = None
    candidate_count: int = 0
    detail: str | None = None

    def as_entry_fields(self) -> dict[str, object]:
        return {
            "platform_conversation_id": self.platform_conversation_id,
            "conversation_type": self.conversation_type,
            "conversation_status": self.status,
            "conversation_candidate_count": self.candidate_count,
            "conversation_detail": self.detail,
        }


def _read_proto_varint(data: bytes, offset: int) -> tuple[int, int] | None:
    """读取一个 protobuf varint；畸形数据返回 None，扫描按未知处理。"""
    value = 0
    shift = 0
    while offset < len(data) and shift < 70:
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift
        if byte & 0x80 == 0:
            return value, offset
        shift += 7
    return None


def _decode_proto_fields(data: bytes) -> list[tuple[int, int, int | bytes]] | None:
    """解码当前 protobuf 消息的一层字段，不依赖抖音私有生成代码。"""
    fields: list[tuple[int, int, int | bytes]] = []
    offset = 0
    while offset < len(data):
        key_result = _read_proto_varint(data, offset)
        if key_result is None:
            return None
        key, offset = key_result
        field_number, wire_type = key >> 3, key & 0x07
        if field_number <= 0:
            return None
        if wire_type == 0:
            value_result = _read_proto_varint(data, offset)
            if value_result is None:
                return None
            value, offset = value_result
        elif wire_type == 1:
            if offset + 8 > len(data):
                return None
            value = data[offset : offset + 8]
            offset += 8
        elif wire_type == 2:
            length_result = _read_proto_varint(data, offset)
            if length_result is None:
                return None
            length, offset = length_result
            if length > len(data) - offset:
                return None
            value = data[offset : offset + length]
            offset += length
        elif wire_type == 5:
            if offset + 4 > len(data):
                return None
            value = data[offset : offset + 4]
            offset += 4
        else:
            # 当前响应没有使用 group wire type；遇到未知结构宁可不绑定。
            return None
        fields.append((field_number, wire_type, value))
    return fields


def _iter_proto_messages(data: bytes, depth: int = 0):
    """遍历可完整解码的嵌套消息；只用于提取已知形状，失败即跳过。"""
    fields = _decode_proto_fields(data)
    if fields is None:
        return
    yield fields
    if depth >= 10:
        return
    for _field_number, wire_type, value in fields:
        if wire_type == 2 and isinstance(value, bytes) and 1 < len(value) <= 4_000_000:
            yield from _iter_proto_messages(value, depth + 1)


def _proto_text(value: int | bytes) -> str | None:
    if not isinstance(value, bytes):
        return None
    try:
        text = value.decode("utf-8").strip()
    except UnicodeDecodeError:
        return None
    if not text or len(text) > 80 or any(ord(char) < 32 for char in text):
        return None
    return text


def parse_group_conversations(data: bytes) -> list[ConversationRecord]:
    """从 get_message_by_init protobuf 中提取群会话 ID/名称。

    当前响应的群会话对象具有稳定形状：field 1 是数字字符串 ID，field 2
    是同一 ID 的 varint，field 3 为 2（群会话），field 5 为展示名称。
    同时校验 field 1/2，避免把消息中的普通数字或用户 ID 猜成会话 ID。
    """
    records: list[ConversationRecord] = []
    seen: set[tuple[str, str]] = set()
    for fields in _iter_proto_messages(data):
        field_1 = [value for number, wire, value in fields if number == 1 and wire == 2]
        field_2 = [value for number, wire, value in fields if number == 2 and wire == 0]
        field_3 = [value for number, wire, value in fields if number == 3 and wire == 0]
        field_5 = [value for number, wire, value in fields if number == 5 and wire == 2]
        conversation_id = next(
            (
                value.decode("ascii")
                for value in field_1
                if isinstance(value, bytes)
                and 15 <= len(value) <= 25
                and value.isdigit()
            ),
            None,
        )
        if conversation_id is None or int(conversation_id) not in field_2 or 2 not in field_3:
            continue
        title = next((text for value in field_5 if (text := _proto_text(value))), None)
        if title is None:
            continue
        key = conversation_id, title
        if key in seen:
            continue
        seen.add(key)
        records.append(
            ConversationRecord(
                platform_conversation_id=conversation_id,
                title=title,
            )
        )
    return records


@dataclass
class Sticker:
    """抖音原生表情（sticker）配置（参考 unmev/douyin-auto-fire）。

    name 为表情名（value）；label 为面板显示名（默认=name，用于精确匹配）；
    category 为表情分类（可选，打开面板先点该分类）；fallback_index 为兜底索引。
    """

    name: str
    label: str | None = None
    category: str | None = None
    fallback_index: int | None = None


class DouyinChat:
    """对单个 Playwright page 的窄封装；所有页面交互集中在这里。

    page 只需实现 goto/query_selector/query_selector_all/fill/click/inner_text/
    type_text/press_key，便于在测试中注入假实现，也便于未来替换执行后端。
    """

    def __init__(
        self,
        page,
        timeout_ms: int = 15_000,
        confirm_timeout: float = OPEN_CONFIRM_TIMEOUT,
        search_timeout: float = SEARCH_RESULTS_TIMEOUT,
        sleep=asyncio.sleep,
    ):
        self.page = page
        self.timeout_ms = timeout_ms
        self.confirm_timeout = confirm_timeout
        self.search_timeout = search_timeout
        self._sleep = sleep
        self._warmed = False
        self.send_dispatched = False
        self.last_bubble_seen = False
        self._text_before: tuple[str, list[tuple[str, str]]] | None = None
        self._text_expected = ""
        # 抖音会话列表 DOM 当前不暴露用户 ID；页面加载/打开会话时的用户信息
        # 响应会带 sec_uid。一个显示名可能对应多人，因此保留集合，冲突时返回未知。
        self._identity_ids_by_label: dict[str, set[str]] = {}
        self._identity_records_by_id: dict[str, IdentityRecord] = {}
        self._identity_tasks: set[asyncio.Task] = set()
        self._cached_identities_loaded = False
        # 群聊的唯一会话 ID 在 imapi protobuf 中；同名群聊也必须保留集合，
        # 不能为了方便把一个 ID 猜给另一个同名会话。
        self._conversation_ids_by_label: dict[str, set[str]] = {}
        self._conversation_records_by_id: dict[str, ConversationRecord] = {}
        self._conversation_tasks: set[asyncio.Task] = set()
        on_response = getattr(page, "on", None)
        if callable(on_response):
            try:
                on_response("response", self._on_response)
            except Exception:
                # 测试桩或替代页面协议可以没有事件总线；此时仍保留昵称严格匹配。
                pass

    def _on_response(self, response) -> None:
        """异步接收身份响应；只提取必要字段，不把完整响应保存到本地。"""
        url = getattr(response, "url", None)
        if not isinstance(url, str):
            return
        is_identity_response = any(path in url for path in IDENTITY_RESPONSE_PATHS)
        is_conversation_response = any(path in url for path in CONVERSATION_RESPONSE_PATHS)
        if not is_identity_response and not is_conversation_response:
            return
        try:
            capture = (
                self._capture_identity_response
                if is_identity_response
                else self._capture_conversation_response
            )
            task = asyncio.create_task(capture(response))
        except RuntimeError:
            return
        tasks = self._identity_tasks if is_identity_response else self._conversation_tasks
        tasks.add(task)
        task.add_done_callback(tasks.discard)

    def _ingest_identity_payload(self, payload: object) -> None:
        """解析并收录用户身份记录（供网络响应与 IndexedDB 缓存共用）。"""
        for record in self._iter_identity_records(payload):
            platform_user_id = self._first_non_empty(
                self._field_value(record, "sec_uid", "sec_user_id", "secUid", "secUserId"),
                self._field_value(record, "uid", "user_id", "userId"),
            )
            if platform_user_id is None:
                continue
            identity = IdentityRecord(
                platform_user_id=platform_user_id,
                platform_handle=(
                    self._first_non_empty(self._field_value(record, "unique_id", "uniqueId"))
                    or self._first_non_empty(self._field_value(record, "short_id", "shortId"))
                ),
                platform_handle_source=(
                    "unique_id"
                    if self._first_non_empty(self._field_value(record, "unique_id", "uniqueId"))
                    else "short_id"
                    if self._first_non_empty(self._field_value(record, "short_id", "shortId"))
                    else None
                ),
                nickname=self._first_non_empty(
                    self._field_value(record, "nickname", "nickName"),
                ),
                remark_name=self._first_non_empty(
                    self._field_value(record, "remark_name", "remarkName"),
                ),
            )
            previous = self._identity_records_by_id.get(platform_user_id)
            if previous is not None:
                identity = IdentityRecord(
                    platform_user_id=platform_user_id,
                    platform_handle=identity.platform_handle or previous.platform_handle,
                    platform_handle_source=identity.platform_handle_source or previous.platform_handle_source,
                    nickname=identity.nickname or previous.nickname,
                    remark_name=identity.remark_name or previous.remark_name,
                )
            self._identity_records_by_id[platform_user_id] = identity
            for field in IDENTITY_LABEL_FIELDS:
                label = self._first_non_empty(
                    self._field_value(record, field, self._camelize_identity_field(field)),
                )
                if label is not None:
                    key = self._normalize_identity_label(label)
                    self._identity_ids_by_label.setdefault(key, set()).add(platform_user_id)

    async def _load_cached_identities(self) -> None:
        """从浏览器 IndexedDB 读取抖音本地缓存的用户身份信息（仅读一次，异常保底忽略）。"""
        if self._cached_identities_loaded:
            return
        self._cached_identities_loaded = True
        evaluate = getattr(self.page, "evaluate", None)
        if not callable(evaluate):
            return
        try:
            records = await evaluate(_READ_INDEXEDDB_IDENTITIES_JS)
        except Exception:
            return
        if isinstance(records, (list, dict)) and records:
            self._ingest_identity_payload(records)

    async def _capture_identity_response(self, response) -> None:
        try:
            payload = await response.json()
        except Exception:
            return
        self._ingest_identity_payload(payload)

    async def _capture_conversation_response(self, response) -> None:
        try:
            body = await response.body()
        except Exception:
            return
        if not isinstance(body, bytes):
            return
        for record in parse_group_conversations(body):
            previous = self._conversation_records_by_id.get(record.platform_conversation_id)
            if previous is not None and previous.title == record.title:
                continue
            self._conversation_records_by_id[record.platform_conversation_id] = record
            key = self._normalize_identity_label(record.title)
            self._conversation_ids_by_label.setdefault(key, set()).add(
                record.platform_conversation_id
            )

    @classmethod
    def _iter_identity_records(cls, value):
        if isinstance(value, dict):
            if any(
                cls._field_value(value, field, cls._camelize_identity_field(field))
                for field in (*IDENTITY_LABEL_FIELDS, *IDENTITY_ID_FIELDS)
            ):
                yield value
            for child in value.values():
                yield from cls._iter_identity_records(child)
        elif isinstance(value, list):
            for child in value:
                yield from cls._iter_identity_records(child)

    @staticmethod
    def _first_non_empty(*values) -> str | None:
        for value in values:
            if isinstance(value, (str, int)):
                text = str(value).strip()
                if text:
                    return text
        return None

    @staticmethod
    def _camelize_identity_field(field: str) -> str:
        head, *tail = field.split("_")
        return head + "".join(part.capitalize() for part in tail)

    @classmethod
    def _field_value(cls, value: dict, *fields: str):
        for field in fields:
            if field in value:
                return value.get(field)
        return None

    @staticmethod
    def _normalize_identity_label(label: str) -> str:
        return re.sub(r"\s+", " ", unicodedata.normalize("NFKC", label)).strip()

    def _identity_ids_for_label(self, label: str | None) -> set[str]:
        if not label:
            return set()
        return self._identity_ids_by_label.get(self._normalize_identity_label(label), set())

    def _identity_match_for_ids(self, normalized: str, ids: set[str]) -> IdentityMatch:
        """按一组本次观察到的候选 ID 生成安全匹配结果。"""
        if not ids:
            return IdentityMatch(
                status="not_observed",
                detail="本次扫描未观察到带此名称的用户身份数据，未写入稳定身份",
            )
        if len(ids) > 1:
            return IdentityMatch(
                status="ambiguous",
                candidate_count=len(ids),
                detail="同名对应多个平台用户，已阻止自动绑定",
            )

        platform_user_id = next(iter(ids))
        record = self._identity_records_by_id.get(platform_user_id)
        source = None
        if record is not None:
            for field, value in (
                ("remark_name", record.remark_name),
                ("nickname", record.nickname),
                (record.platform_handle_source, record.platform_handle),
            ):
                if value and self._normalize_identity_label(value) == normalized:
                    source = field
                    break
        return IdentityMatch(
            status="bound",
            platform_user_id=platform_user_id,
            platform_handle=record.platform_handle if record else None,
            platform_nickname=record.nickname if record else None,
            source=source,
            candidate_count=1,
            detail=(f"通过{self._identity_source_label(source)}唯一匹配" if source else "已唯一匹配平台身份"),
        )

    def identity_match_for_label(self, label: str | None) -> IdentityMatch:
        """按显示名返回身份匹配诊断；无法唯一确认时明确保持未绑定。"""
        normalized = self._normalize_identity_label(label) if label else ""
        return self._identity_match_for_ids(normalized, self._identity_ids_for_label(normalized))

    async def hydrate_identity_for_label(self, label: str) -> tuple[ConversationOpen, IdentityMatch]:
        """打开一个精确会话并只使用本次打开后新到达的身份响应。"""
        normalized = self._normalize_identity_label(label)
        before = set(self._identity_ids_for_label(normalized))
        opened = await self.open_conversation(label)
        # Playwright 通常会在点击后同步派发 response 事件；给替代页面协议一个
        # 调度机会，确保事件处理任务已登记后再等待它完成。
        await self._sleep(0)
        await self._wait_for_identity_updates()
        if not opened.opened or not opened.exact:
            return opened, IdentityMatch(
                status="not_observed",
                detail="未能精确打开该好友会话，未写入稳定身份",
            )
        fresh = self._identity_ids_for_label(normalized) - before
        if not fresh:
            return opened, IdentityMatch(
                status="not_observed",
                detail="已精确打开会话，但未观察到本次用户身份响应，未写入稳定身份",
            )
        return opened, self._identity_match_for_ids(normalized, fresh)

    @staticmethod
    def _identity_source_label(source: str | None) -> str:
        return {
            "remark_name": "备注名",
            "nickname": "平台昵称",
            "unique_id": "抖音号",
            "short_id": "抖音号",
        }.get(source or "", "平台身份")

    def platform_user_id_for_label(self, label: str | None) -> str | None:
        """返回唯一可确认的用户 ID；同名冲突或未采集到时返回 None。"""
        match = self.identity_match_for_label(label)
        return match.platform_user_id if match.status == "bound" else None

    def _conversation_ids_for_label(self, label: str | None) -> set[str]:
        if not label:
            return set()
        return self._conversation_ids_by_label.get(self._normalize_identity_label(label), set())

    def conversation_match_for_label(self, label: str | None) -> ConversationMatch:
        """按会话展示名返回群聊唯一 ID；同名群聊保持未绑定。"""
        normalized = self._normalize_identity_label(label) if label else ""
        ids = self._conversation_ids_for_label(normalized)
        if not ids:
            return ConversationMatch(
                status="not_observed",
                detail="本次扫描未观察到带唯一 ID 的群会话数据，未猜测绑定",
            )
        if len(ids) > 1:
            return ConversationMatch(
                status="ambiguous",
                candidate_count=len(ids),
                detail="同名对应多个群会话，已阻止自动绑定",
            )
        platform_conversation_id = next(iter(ids))
        record = self._conversation_records_by_id.get(platform_conversation_id)
        return ConversationMatch(
            status="bound",
            platform_conversation_id=platform_conversation_id,
            conversation_type=record.conversation_type if record else "group",
            candidate_count=1,
            detail="通过抖音会话 protobuf 唯一匹配群聊",
        )

    def platform_conversation_id_for_label(self, label: str | None) -> str | None:
        """返回唯一可确认的群会话 ID；同名冲突或未采集到时返回 None。"""
        match = self.conversation_match_for_label(label)
        return (
            match.platform_conversation_id
            if match.status == "bound"
            else None
        )

    async def _wait_for_identity_updates(self) -> None:
        while self._identity_tasks or self._conversation_tasks:
            tasks = tuple(self._identity_tasks | self._conversation_tasks)
            await asyncio.gather(*tasks, return_exceptions=True)

    def _opened_identity_matches(
        self,
        requested_name: str,
        right_title: str | None,
        expected_platform_user_id: str,
    ) -> tuple[bool, str | None]:
        primary = self._primary_panel_title(right_title)
        # 标题仍相同，优先按请求名核对；标题已改名时，按当前右侧主昵称核对。
        label = requested_name if primary == requested_name else primary
        ids = self._identity_ids_for_label(label)
        if ids == {expected_platform_user_id}:
            return True, expected_platform_user_id
        if len(ids) == 1:
            return False, next(iter(ids))
        return False, None

    def _opened_conversation_matches(
        self,
        requested_name: str,
        right_title: str | None,
        expected_platform_conversation_id: str,
    ) -> tuple[bool, str | None]:
        primary = self._primary_panel_title(right_title)
        label = requested_name if primary == requested_name else primary
        ids = self._conversation_ids_for_label(label)
        if ids == {expected_platform_conversation_id}:
            return True, expected_platform_conversation_id
        if len(ids) == 1:
            return False, next(iter(ids))
        return False, None

    async def open_chat_page(self) -> None:
        """打开会话页。

        douyin 页面会持续加载大量静态资源；默认的 `wait_until="load"` 在网络到
        国内 CDN 较慢的机器上（例如云服务器）会超过 30s 超时，把整个流程误判为
        失败。这里只等 DOM 就绪，页面是否可用一律交给后续元素轮询判断。
        """
        await self.page.goto(
            _s.CHAT_URL, wait_until="domcontentloaded", timeout=CHAT_PAGE_TIMEOUT_MS
        )
        await self._sleep(3)

    async def reload_chat_page(self) -> None:
        """整页重载会话页（登录判定复判用）。

        会话页偶发卡在骨架屏：页面壳已加载、URL 正常，但会话列表的数据接口
        迟迟不返回，等满判定超时也看不到列表。此时整页重载一次通常即可恢复；
        重载本身失败（网络瞬断、执行上下文销毁等）直接抛给调用方处理。
        """
        await self.page.reload(
            wait_until="domcontentloaded", timeout=CHAT_PAGE_TIMEOUT_MS
        )
        await self._sleep(3)

    async def is_logged_in(self) -> bool:
        element = await self.page.query_selector(_s.CONVERSATION_LIST)
        return element is not None

    def _iter_frames(self):
        frames = getattr(self.page, "frames", None)
        if isinstance(frames, (list, tuple)) and frames:
            return list(frames)
        return [self.page]

    async def is_captcha_required(self) -> bool:
        """检测页面（含 iframe）是否出现滑块/图形/点选等人机验证码。"""
        for frame in self._iter_frames():
            for sel in LOGIN_VERIFICATION_CAPTCHA_SELECTORS:
                try:
                    if await frame.locator(sel).count() > 0:
                        return True
                except Exception:  # noqa: BLE001
                    continue
            for txt in LOGIN_VERIFICATION_CAPTCHA_TEXTS:
                try:
                    if await frame.locator(f"text={txt}").count() > 0:
                        return True
                except Exception:  # noqa: BLE001
                    continue
        return False

    async def is_verification_required(self) -> bool:
        """检测扫码后是否出现「身份验证」风控弹窗（新设备/异地登录常见）。

        保守策略：页面里找不到相关信号或查询异常，一律按「未出现」处理。
        """
        for frame in self._iter_frames():
            for marker in (
                "text=身份验证",
                "text=安全验证",
                "text=为了你的账号安全",
                "text=接收短信验证码",
                "text=接收短信验证",
                "text=手机验证码验证",
                ".uc-ui-verify_sms-verify_button",
                ".uc-ui-input_textbox",
                '[class*="uc_verification_component_layout"]',
            ):
                try:
                    locator = frame.locator(marker)
                    count = await locator.count()
                    if count <= 0:
                        continue
                    for idx in range(count):
                        item = locator.nth(idx)
                        if hasattr(item, "is_visible"):
                            if await item.is_visible():
                                return True
                        else:
                            return True
                except Exception:  # noqa: BLE001
                    continue
        return await self.is_captcha_required()

    async def verification_options(self) -> list[str]:
        """读取「身份验证」弹窗里当前可见的验证方式文案（尽力而为）。"""
        options: list[str] = []
        for frame in self._iter_frames():
            for text in LOGIN_VERIFICATION_OPTION_TEXTS:
                if text in options:
                    continue
                try:
                    if await frame.locator(f"text={text}").count() > 0:
                        options.append(text)
                except Exception:  # noqa: BLE001 - 单项查询失败不影响其余项
                    continue
        return options

    async def inspect_verification_state(self) -> dict:
        """探测当前「身份验证」弹窗阶段、短信按钮、脱敏手机号、冷却秒数与滑块信号。"""
        inspect_js = """(args) => {
          const smsOptions = args.smsOptions || [];
          const allOptions = args.allOptions || [];
          const sendLabels = args.sendLabels || [];
          const resendLabels = args.resendLabels || [];
          const captchaTexts = args.captchaTexts || [];
          const isVisible = (el) => {
            if (!el) return false;
            const r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            if (!r || r.width <= 0 || r.height <= 0) return false;
            const st = getComputedStyle(el);
            return st.display !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0';
          };
          const isDisabled = (el) => {
            if (!el || el.disabled) return true;
            if (el.getAttribute && el.getAttribute('aria-disabled') === 'true') return true;
            const cls = typeof el.className === 'string' ? el.className : '';
            if (cls.includes('disabled')) return true;
            const st = getComputedStyle(el);
            return st.cursor === 'not-allowed' || st.pointerEvents === 'none';
          };""" + _VERIFY_ROOT_HELPER_JS + """
          const root = findVerifyRoot();
          const bodyText = String(document.body ? (document.body.innerText || '') : '');
          const rootText = String(root ? (root.innerText || '') : bodyText);

          const hasCaptchaDom = ['iframe[src*="captcha"]', 'iframe[src*="bdturing"]', 'iframe[src*="rmc.bytedance"]', '#captcha-verify-image', '[id*="captcha"]', '[class*="captcha_verify"]', '[class*="secsdk-captcha"]', '[class*="bdturing"]']
            .some((sel) => [...document.querySelectorAll(sel)].some((n) => isVisible(n)));
          const hasCaptchaText = String(document.title || '').includes('验证码中间页') || captchaTexts.some((t) => bodyText.includes(t));
          const captchaRequired = hasCaptchaDom || hasCaptchaText;

          const options = [];
          const seen = new Set();
          if (root) {
            for (const el of root.querySelectorAll('div, p, span, button, a, li')) {
              if (!isVisible(el)) continue;
              const txt = (el.innerText || el.textContent || '').replace(/\\s+/g, '').trim();
              if (!txt || txt.length > 24) continue;
              if (allOptions.includes(txt) && !seen.has(txt)) {
                seen.add(txt);
                options.push(txt);
              }
            }
          }
          const smsOption = smsOptions.find((o) => seen.has(o)) || null;

          const hasUcDom = [...document.querySelectorAll('.uc-ui-verify_sms-verify_button, .uc-ui-input_textbox, [class*="uc_verification_component_layout"]')].some((n) => isEffectivelyVisible(n));
          const hasSecondaryText = ['身份验证', '安全验证', '为了你的账号安全', '请选择验证方式', '接收短信验证码', '接收短信验证', '手机验证码验证', '手机刷脸验证', '手机刷脸认证', '发送短信验证', '发送短信验证码']
            .some((t) => bodyText.includes(t));
          const isVerifyScoped = !!(root && (root !== document.body || hasUcDom || hasSecondaryText));
          const inputs = isVerifyScoped
            ? [...root.querySelectorAll('input')].filter((inp) => isCodeInputCandidate(inp))
            : [];
          const hasCodeInput = inputs.length > 0;

          let hasSendButton = false;
          if (isVerifyScoped) {
            for (const el of root.querySelectorAll('p, span, div, button, a')) {
              if (!isVisible(el) || isDisabled(el)) continue;
              const txt = (el.innerText || el.textContent || '').replace(/\\s+/g, '').trim();
              if (sendLabels.includes(txt) || resendLabels.includes(txt)) {
                hasSendButton = true;
                break;
              }
            }
          }

          let resendAfterSeconds = 0;
          const m1 = /(\\d{1,3})\\s*(?:s|秒)(?:后(?:可)?重新(?:发送|获取))?/i.exec(rootText);
          const m2 = /重新(?:发送|获取)\\s*[（(]?\\s*(\\d{1,3})\\s*(?:s|秒)?[)）]?/i.exec(rootText);
          const rawSec = (m1 && m1[1]) || (m2 && m2[1]);
          if (rawSec) {
            const parsed = parseInt(rawSec, 10);
            if (!Number.isNaN(parsed) && parsed > 0 && parsed <= 300) resendAfterSeconds = parsed;
          }

          const smsSent = resendAfterSeconds > 0 ||
            rootText.includes('短信已发送') ||
            rootText.includes('验证码已发送') ||
            rootText.includes('已发送至');
          const phoneMatch = /(?:\\+?86[\\s-]?)?(1\\d{2}[*•·]{2,6}\\d{2,4})/.exec(rootText);
          const maskedPhone = phoneMatch ? phoneMatch[1] : null;
          const errMatch = rootText.split(/\\r?\\n/).map((s) => s.trim()).find((line) =>
            line && line.length <= 80 && /(验证码.*(?:错误|不正确|有误|无效|过期|失效)|验证失败|发送.*频繁|操作.*频繁|请稍后再试|次数.*过多|已达上限)/.test(line)
          ) || null;

          const verificationRequired = captchaRequired || hasSecondaryText || hasUcDom || hasCodeInput || options.length > 0;
          const stage = captchaRequired ? 'captcha' : (hasCodeInput ? 'code' : (options.length > 0 ? 'choose' : (verificationRequired ? 'unknown' : 'none')));
          return {
            verification_required: verificationRequired,
            captcha_required: captchaRequired,
            stage,
            options,
            sms_option: smsOption,
            has_code_input: hasCodeInput,
            has_send_button: hasSendButton,
            sms_sent: smsSent,
            resend_after_seconds: resendAfterSeconds,
            masked_phone: maskedPhone,
            error_message: errMatch,
          };
        }"""
        js_args = {
            "smsOptions": list(LOGIN_VERIFICATION_SMS_OPTION_TEXTS),
            "allOptions": list(LOGIN_VERIFICATION_OPTION_TEXTS),
            "sendLabels": list(LOGIN_VERIFICATION_SEND_BUTTON_TEXTS),
            "resendLabels": list(LOGIN_VERIFICATION_RESEND_BUTTON_TEXTS),
            "captchaTexts": list(LOGIN_VERIFICATION_CAPTCHA_TEXTS),
        }
        best: dict | None = None
        for frame in self._iter_frames():
            try:
                res = await frame.evaluate(inspect_js, js_args)
            except Exception:  # noqa: BLE001
                res = None
            if isinstance(res, dict) and res.get("verification_required"):
                if res.get("captcha_required"):
                    return res
                if best is None or (res.get("stage") == "code" and best.get("stage") != "code"):
                    best = res
        if best is not None:
            return best

        # FakePage / 无浏览器 evaluate 兜底：完全走 locator 探测
        verification_required = await self.is_verification_required()
        captcha_required = await self.is_captcha_required()
        options = await self.verification_options()
        sms_option = next((o for o in LOGIN_VERIFICATION_SMS_OPTION_TEXTS if o in options), None)
        has_code_input = False
        try:
            has_code_input = await self.page.locator("input:visible").count() > 0
        except Exception:  # noqa: BLE001
            has_code_input = False
        has_send_button = False
        for lbl in LOGIN_VERIFICATION_SEND_BUTTON_TEXTS:
            try:
                if await self.page.locator(f"text={lbl}").count() > 0:
                    has_send_button = True
                    break
            except Exception:  # noqa: BLE001
                continue
        sms_sent = False
        for marker in ("短信已发送", "验证码已发送", "已发送至"):
            try:
                if await self.page.locator(f"text={marker}").count() > 0:
                    sms_sent = True
                    break
            except Exception:  # noqa: BLE001
                continue
        stage = (
            "captcha"
            if captcha_required
            else ("code" if has_code_input else ("choose" if options else ("unknown" if verification_required else "none")))
        )
        return {
            "verification_required": verification_required,
            "captcha_required": captcha_required,
            "stage": stage,
            "options": options,
            "sms_option": sms_option,
            "has_code_input": has_code_input,
            "has_send_button": has_send_button,
            "sms_sent": sms_sent,
            "resend_after_seconds": 0,
            "masked_phone": None,
            "error_message": None,
        }

    async def click_verification_option(self, option: str) -> bool:
        """点击「身份验证」弹窗里的某个验证方式（兼容 uc_verification_component 事件序列与 FakePage）。"""
        click_js = """(targetText) => {
          const isVisible = (el) => {
            if (!el) return false;
            const r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            return !!(r && r.width > 0 && r.height > 0);
          };""" + _VERIFY_ROOT_HELPER_JS + """
          const root = findVerifyRoot();
          if (!root) return false;
          for (const el of root.querySelectorAll('button, [role="button"], li, a, div, p, span')) {
            if (!isVisible(el)) continue;
            const txt = (el.innerText || el.textContent || '').replace(/\\s+/g, '').trim();
            if (txt !== targetText) continue;
            if ([...el.children].some((c) => (c.innerText || c.textContent || '').replace(/\\s+/g, '').trim() === txt)) continue;
            const r = el.getBoundingClientRect();
            const opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, pointerId: 1, pointerType: 'mouse', isPrimary: true, button: 0, buttons: 1 };
            for (const ev of ['pointerover', 'pointerenter', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']) {
              try {
                const C = ev.startsWith('pointer') ? PointerEvent : MouseEvent;
                el.dispatchEvent(new C(ev, opts));
              } catch (_) {}
            }
            return true;
          }
          return false;
        }"""
        for frame in self._iter_frames():
            try:
                if await frame.evaluate(click_js, option) is True:
                    return True
            except Exception:  # noqa: BLE001
                pass
            try:
                locator = frame.locator(f"text={option}").first
                if await locator.count() > 0:
                    await locator.click()
                    return True
            except Exception:  # noqa: BLE001
                continue
        return False

    async def click_verification_send_code(self, *, allow_resend: bool = False) -> tuple[bool, str | None]:
        """点击「获取验证码」或「重新发送」按钮（先校验无倒计时冷却）。"""
        state = await self.inspect_verification_state()
        cooldown = int(state.get("resend_after_seconds") or 0)
        if cooldown > 0:
            return False, f"请等待 {cooldown} 秒后重新发送"

        labels = (
            LOGIN_VERIFICATION_RESEND_BUTTON_TEXTS
            if allow_resend
            else LOGIN_VERIFICATION_SEND_BUTTON_TEXTS
        )
        click_send_js = """(targetLabels) => {
          const isVisible = (el) => {
            if (!el) return false;
            const r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            if (!r || r.width <= 0 || r.height <= 0) return false;
            const st = getComputedStyle(el);
            return st.display !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0';
          };
          const isDisabled = (el) => {
            if (!el || el.disabled) return true;
            const cls = typeof el.className === 'string' ? el.className : '';
            if (cls.includes('disabled')) return true;
            const st = getComputedStyle(el);
            return st.cursor === 'not-allowed' || st.pointerEvents === 'none';
          };""" + _VERIFY_ROOT_HELPER_JS + """
          const root = findVerifyRoot();
          if (!root) return false;
          const scopes = [...root.querySelectorAll('.uc-ui-input_right, [class*="input_right"], [class*="uc_verification_component_button_input"]'), root];
          for (const scope of scopes) {
            for (const el of scope.querySelectorAll('p, span, div, button, a')) {
              if (!isVisible(el) || isDisabled(el)) continue;
              const txt = (el.innerText || el.textContent || '').replace(/\\s+/g, '').trim();
              if (!targetLabels.includes(txt)) continue;
              if ([...el.children].some((c) => (c.innerText || c.textContent || '').replace(/\\s+/g, '').trim() === txt)) continue;
              const r = el.getBoundingClientRect();
              const opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, pointerId: 1, pointerType: 'mouse', isPrimary: true, button: 0, buttons: 1 };
              for (const ev of ['pointerover', 'pointerenter', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']) {
                try {
                  const C = ev.startsWith('pointer') ? PointerEvent : MouseEvent;
                  el.dispatchEvent(new C(ev, opts));
                } catch (_) {}
              }
              return true;
            }
          }
          return false;
        }"""
        for frame in self._iter_frames():
            try:
                if await frame.evaluate(click_send_js, list(labels)) is True:
                    return True, None
            except Exception:  # noqa: BLE001
                pass
            for lbl in labels:
                try:
                    locator = frame.locator(f"text={lbl}").first
                    if await locator.count() > 0 and await locator.is_visible():
                        await locator.click()
                        return True, None
                except Exception:  # noqa: BLE001
                    continue
        return False, "页面上未找到「获取验证码」按钮"

    async def submit_verification_code(self, code: str) -> bool:
        """把验证码填进弹窗输入框并提交（兼容单格/多格输入，严禁误点「取消」）。"""
        cleaned = code.strip()
        if not cleaned:
            return False

        fill_js = """(codeVal) => {
          const isVisible = (el) => {
            if (!el) return false;
            const r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            return !!(r && r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden');
          };""" + _VERIFY_ROOT_HELPER_JS + """
          const root = findVerifyRoot();
          if (!root) return false;
          const isVerifyScoped = root !== document.body || hasVerifyContent(document.body);
          if (!isVerifyScoped) return false;
          const allInputs = [...root.querySelectorAll('input')].filter((inp) => isCodeInputCandidate(inp));
          if (!allInputs.length) return false;
          const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set;
          const setVal = (el, v) => {
            el.focus();
            const prevVal = String(el.value || '');
            if (setter) setter.call(el, v); else el.value = v;
            try {
              const tracker = el._valueTracker;
              if (tracker && typeof tracker.setValue === 'function') tracker.setValue(prevVal);
            } catch (_) {}
            el.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, data: v, inputType: 'insertText' }));
            el.dispatchEvent(new Event('change', { bubbles: true }));
          };
          const split = allInputs.filter((i) => String(i.getAttribute('maxlength') || '') === '1');
          const single = allInputs.filter((i) => String(i.getAttribute('maxlength') || '') !== '1');
          if (single.length) {
            setVal(single[0], codeVal);
            return String(single[0].value || '').trim() === codeVal;
          }
          if (split.length >= 4 && split.length <= 8) {
            const n = Math.min(split.length, codeVal.length);
            for (let i = 0; i < n; i++) setVal(split[i], codeVal[i]);
            return true;
          }
          return false;
        }"""
        submit_js = """() => {
          const isVisible = (el) => {
            if (!el) return false;
            const r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            return !!(r && r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden');
          };
          const isDisabled = (el) => {
            if (!el || el.disabled) return true;
            const cls = typeof el.className === 'string' ? el.className : '';
            if (cls.includes('disabled')) return true;
            const st = getComputedStyle(el);
            return st.cursor === 'not-allowed' || st.pointerEvents === 'none';
          };
          const isCancel = (el, txt) => {
            const cls = typeof el.className === 'string' ? el.className : '';
            return cls.includes('second') || ['取消', '返回', '关闭'].includes(txt);
          };
          const dispatch = (el) => {
            const r = el.getBoundingClientRect();
            const opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, pointerId: 1, pointerType: 'mouse', isPrimary: true, button: 0, buttons: 1 };
            for (const ev of ['pointerover', 'pointerenter', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']) {
              try {
                const C = ev.startsWith('pointer') ? PointerEvent : MouseEvent;
                el.dispatchEvent(new C(ev, opts));
              } catch (_) {}
            }
          };""" + _VERIFY_ROOT_HELPER_JS + """
          const root = findVerifyRoot();
          if (!root) return { status: 'not_found' };
          const hasInputsInRoot = [...root.querySelectorAll('input')].some((inp) => isCodeInputCandidate(inp));
          if (root === document.body && !hasInputsInRoot) return { status: 'not_found' };
          const primarySel = '.uc-ui-verify_sms-verify_button.primary:not(.second), [class*="uc_verification_component_btn"][class*="primary"]:not([class*="secondary"])';
          for (const btn of root.querySelectorAll(primarySel)) {
            if (!isEffectivelyVisible(btn)) continue;
            const txt = (btn.innerText || btn.textContent || '').replace(/\\s+/g, '').trim();
            if (isCancel(btn, txt) || isNonSubmitButtonText(txt)) continue;
            if (isDisabled(btn)) return { status: 'disabled' };
            dispatch(btn);
            return { status: 'clicked' };
          }
          for (const label of ['验证', '验证并登录', '确定', '提交', '下一步', '确认']) {
            for (const el of root.querySelectorAll('button, [role="button"], div, span, a')) {
              if (!isEffectivelyVisible(el)) continue;
              const txt = (el.innerText || el.textContent || '').replace(/\\s+/g, '').trim();
              if (txt !== label || isCancel(el, txt)) continue;
              if ([...el.children].some((c) => (c.innerText || c.textContent || '').replace(/\\s+/g, '').trim() === txt)) continue;
              if (isDisabled(el)) return { status: 'disabled' };
              dispatch(el);
              return { status: 'clicked' };
            }
          }
          return { status: 'not_found' };
        }"""
        try:
            frames = list(self._iter_frames())
            filled = False
            filled_frame = None
            filled_via_locator = False
            # 第一轮：优先在所有 frame 内通过严格容器作用域的 JS 填码，
            # 防止主文档不存在验证弹窗时过早走 Locator 兜底误填普通登录框而跳过后续 iframe。
            for frame in frames:
                try:
                    if await frame.evaluate(fill_js, cleaned) is True:
                        filled = True
                        filled_frame = frame
                        break
                except Exception:  # noqa: BLE001
                    pass
            # 第二轮：仅当所有 frame 的 JS 均未命中（如 FakePage 或极简无容器页面）时才走 Locator 兜底。
            if not filled:
                for frame in frames:
                    try:
                        inputs = frame.locator("input:visible")
                        for index in range(await inputs.count()):
                            element = inputs.nth(index)
                            try:
                                if hasattr(element, "get_attribute"):
                                    name_attr = ((await element.get_attribute("name")) or "").lower()
                                    ph_attr = (await element.get_attribute("placeholder")) or ""
                                    aria_attr = (await element.get_attribute("aria-label")) or ""
                                    cls_attr = ((await element.get_attribute("class")) or "").lower()
                                    tp_attr = ((await element.get_attribute("type")) or "").lower()
                                    ac_attr = ((await element.get_attribute("autocomplete")) or "").lower()
                                    ml_attr = (await element.get_attribute("maxlength")) or ""
                                    if tp_attr in ("hidden", "password", "checkbox", "radio", "file", "submit", "button"):
                                        continue
                                    meta = f"{ph_attr} {name_attr} {aria_attr} {cls_attr}".lower()
                                    if any(
                                        bad in meta
                                        for bad in (
                                            "搜索",
                                            "search",
                                            "手机号",
                                            "phone",
                                            "mobile",
                                            "邮箱",
                                            "area-code",
                                            "areacode",
                                            "country-code",
                                            "区号",
                                        )
                                    ):
                                        continue
                                    is_code_like = (
                                        ac_attr == "one-time-code"
                                        or "验证码" in ph_attr
                                        or "验证码" in aria_attr
                                        or "code" in name_attr
                                        or "sms" in name_attr
                                        or "uc-ui-input" in cls_attr
                                        or "uc_verification" in cls_attr
                                        or ml_attr == "1"
                                        or (tp_attr == "number" and ml_attr in ("4", "6", "8"))
                                    )
                                    if not is_code_like:
                                        continue
                                await element.fill(cleaned)
                                filled = True
                                filled_frame = frame
                                filled_via_locator = True
                                break
                            except Exception:  # noqa: BLE001
                                continue
                    except Exception:  # noqa: BLE001
                        pass
                    if filled:
                        break
            if not filled:
                return False

            target_frames = [filled_frame] if filled_frame is not None else frames
            saw_disabled = False
            for attempt in range(6):
                saw_disabled = False
                for frame in target_frames:
                    try:
                        res = await frame.evaluate(submit_js)
                        if isinstance(res, dict):
                            if res.get("status") == "clicked":
                                return True
                            if res.get("status") == "disabled":
                                saw_disabled = True
                    except Exception:  # noqa: BLE001
                        pass
                if saw_disabled:
                    if attempt < 5:
                        await self._sleep(0.25)
                    continue
                break

            if saw_disabled:
                return False

            if filled_via_locator:
                for frame in target_frames:
                    for text in ("验证", "验证并登录", "确定", "提交", "下一步", "确认"):
                        button = frame.locator(f"text={text}").first
                        try:
                            if await button.count() > 0:
                                await button.click()
                                return True
                        except Exception:  # noqa: BLE001 - 尝试下一个文案
                            continue
            await self.page.keyboard.press("Enter")
            return True
        except Exception:  # noqa: BLE001 - 提交失败如实上报，不猜测成功
            return False

    async def wait_logged_in(
        self,
        timeout: float,
        poll_interval: float = 0.5,
    ) -> bool:
        """轮询等待会话列表出现（headless/登录后列表可能延迟渲染）。

        背景：`is_logged_in()` 是单次查询——页面刚 goto 完、会话列表异步渲染，
        立刻查询可能返回 False，被当作「未登录」误标 auth_expired 并跳过发送。
        本方法在 timeout 内反复轮询会话列表：一旦出现即判已登录；超时仍未出现
        才判未登录（未登录时最多等 timeout，避免无谓阻塞）。
        """
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout
        transient_logged = False
        while True:
            try:
                if await self.is_logged_in():
                    return True
            except Exception:  # noqa: BLE001 - 轮询判据，瞬时错误按「还没登录」重试
                # 扫码被确认后页面会跳转/重载，轮询期间可能撞上「执行上下文已销毁」
                # 这类瞬时错误；它是轮询判据，不该因一次瞬时错误把整个流程判死。
                if not transient_logged:
                    transient_logged = True
                    logger.warning("会话列表轮询遇到瞬时错误，继续重试", exc_info=True)
            if loop.time() >= deadline:
                return False
            await self._sleep(poll_interval)

    async def right_panel_title(self) -> str | None:
        element = await self.page.query_selector(_s.RIGHT_TITLE)
        if element is None:
            return None
        text = await element.inner_text()
        return text.strip() if text else None

    async def search(self, name: str) -> None:
        await self._fill_first(_s.SEARCH_INPUTS, name)
        await self._sleep(2.2)

    async def _fill_first(self, selectors: tuple[str, ...], value: str) -> None:
        for selector in selectors:
            if await self.page.query_selector(selector) is not None:
                await self.page.fill(selector, value)
                return

    async def warm_up_list(self) -> None:
        """滚动列表触发懒加载：会话列表与搜索索引都是分页拉取的。

        注意必须传入 ElementHandle——传选择器字符串时 JS 对字符串设置
        scrollTop 会静默无效，预热就成了空转。
        """
        if self._warmed:
            return
        for _ in range(WARMUP_SCROLLS):
            element = await self.page.query_selector(_s.CONVERSATION_LIST)
            if element is None:
                break
            try:
                await self.page.evaluate("(el) => { el.scrollTop += 900 }", element)
            except Exception:
                break
            await self._sleep(0.9)
        self._warmed = True

    async def open_conversation(
        self,
        name: str,
        platform_user_id: str | None = None,
        platform_conversation_id: str | None = None,
    ) -> ConversationOpen:
        # 0) 预热：先滚动列表，让懒加载数据与搜索索引就绪，并归零滚动位置
        try:
            await self.warm_up_list()
        except Exception:
            pass
        # 1) 搜索优先：直接搜索昵称，从结果中精确匹配（若上一轮搜索框有残留，fill 会直接覆写）
        try:
            await self.search(name)
            result = await self._search_and_open(
                name,
                platform_user_id,
                platform_conversation_id,
            )
            if result is not None:
                return result
        except Exception:
            pass
        # 2) 清空搜索，回到顶部并用动态 60% 重叠步长兜底扫描列表（严格先检测触底屏再退出）
        try:
            await self._fill_first(_s.SEARCH_INPUTS, "")
            await self._sleep(0.5)
        except Exception:
            pass
        scroll_element = await self.page.query_selector(_s.CONVERSATION_LIST)
        if scroll_element is not None:
            try:
                await self.page.evaluate("(el) => { el.scrollTop = 0; }", scroll_element)
                await self._sleep(0.25)
            except Exception:
                pass
        last_scroll_top = -1
        stuck_rounds = 0
        for _ in range(MAX_LIST_SCROLLS):
            result = await self._scan_items(
                name,
                platform_user_id,
                platform_conversation_id,
            )
            if result.opened:
                return result
            scroll_element = await self.page.query_selector(_s.CONVERSATION_LIST)
            if scroll_element is None:
                break
            metrics = await self.page.evaluate(
                """(el) => ({
                    scrollTop: Math.round(el.scrollTop || 0),
                    clientHeight: Math.round(el.clientHeight || 0),
                    scrollHeight: Math.round(el.scrollHeight || 0),
                    atBottom: (el.scrollTop + el.clientHeight >= el.scrollHeight - 5)
                })""",
                scroll_element,
            )
            if isinstance(metrics, dict):
                cur_top = int(metrics.get("scrollTop") or 0)
                cur_ch = int(metrics.get("clientHeight") or 0)
                probed_at_bottom = bool(metrics.get("atBottom"))
                if probed_at_bottom:
                    break
                if last_scroll_top >= 0 and cur_top <= last_scroll_top + 2:
                    stuck_rounds += 1
                    if stuck_rounds >= 2:
                        break
                else:
                    stuck_rounds = 0
                last_scroll_top = cur_top
                step_px = compute_scan_scroll_step(cur_ch)
                await self.page.evaluate(
                    f"(el) => {{ el.scrollTop = (el.scrollTop || 0) + {step_px}; el.dispatchEvent(new Event('scroll')); }}",
                    scroll_element,
                )
                await self._sleep(0.35)
            else:
                await self.page.evaluate(
                    f"(el) => {{ el.scrollTop += {SCAN_DEFAULT_STEP_PX} }}",
                    scroll_element,
                )
                await self._sleep(0.8)
        # 3) 防实时新消息/回复把目标会话顶置到顶部导致兜底漏找：回顶补查前两屏
        scroll_element = await self.page.query_selector(_s.CONVERSATION_LIST)
        if scroll_element is not None:
            try:
                await self.page.evaluate("(el) => { el.scrollTop = 0; }", scroll_element)
                await self._sleep(0.3)
            except Exception:
                pass
            for recheck_idx in range(OPEN_LIST_TOP_RECHECK_STEPS):
                result = await self._scan_items(
                    name,
                    platform_user_id,
                    platform_conversation_id,
                )
                if result.opened:
                    return result
                if recheck_idx + 1 >= OPEN_LIST_TOP_RECHECK_STEPS:
                    break
                try:
                    await self.page.evaluate(
                        f"(el) => {{ el.scrollTop += {SCAN_DEFAULT_STEP_PX} }}",
                        scroll_element,
                    )
                    await self._sleep(0.3)
                except Exception:
                    break
        return ConversationOpen(opened=False, title=None, exact=False)

    async def _try_click_exact_by_text(self, name: str) -> bool:
        """不依赖类名的兜底：找文本精确等于昵称的行，点击其「发消息」按钮。

        只在真实 Playwright page 上生效；身份安全仍由点击后的右侧标题确认兜底。
        """
        page = self.page
        if not hasattr(page, "evaluate_handle"):
            return False
        handle = await page.evaluate_handle(
            """(name) => {
              const all = Array.from(document.querySelectorAll('div'));
              for (const el of all) {
                const txt = (el.textContent || '').trim();
                if (txt !== name && !txt.startsWith(name + '\\n')) continue;
                const row = el.closest('[class*="Search"], [class*="search"]') || el;
                const btn = Array.from(row.querySelectorAll('*')).find(
                  (n) => (n.textContent || '').trim() === '发消息'
                );
                return btn || row;
              }
              return null;
            }""",
            name,
        )
        if handle is None:
            return False
        element = handle.as_element()
        if element is None:
            return False
        try:
            await element.click(timeout=5000)
            await self._sleep(1.2)
            return True
        except Exception:
            return False

    async def collect_search_diagnostics(self, name: str) -> dict:
        """在搜索状态下采集真实 DOM 诊断（类名、输入框属性、文本命中元素）。"""
        page = self.page
        try:
            await self.search(name)
        except Exception:
            pass
        script = """(name) => {
          const classes = new Set();
          document.querySelectorAll('[class*="Search"], [class*="search"]').forEach((el) => {
            if (typeof el.className === 'string' && el.className) classes.add(el.className);
          });
          const textHits = [];
          document.querySelectorAll('div, span, button').forEach((el) => {
            if (textHits.length >= 20) return;
            if ((el.textContent || '').trim() === name) {
              textHits.push({ tag: el.tagName, cls: typeof el.className === 'string' ? el.className : '' });
            }
          });
          const inputs = Array.from(document.querySelectorAll('input[placeholder]')).map((i) => ({
            placeholder: i.placeholder, cls: typeof i.className === 'string' ? i.className : '',
          }));
          return { inputs, searchClasses: Array.from(classes).slice(0, 60), textHits };
        }"""
        try:
            if hasattr(page, "evaluate"):
                result = await page.evaluate(script, name)
            elif hasattr(page, "evaluate_js"):
                result = await page.evaluate_js(f"({script})({json.dumps(name)})")
            else:
                result = {}
        except Exception:
            result = {}
        try:
            await self._fill_first(_s.SEARCH_INPUTS, "")
        except Exception:
            pass
        return result

    async def _search_and_open(
        self,
        name: str,
        platform_user_id: str | None = None,
        platform_conversation_id: str | None = None,
    ) -> ConversationOpen | None:
        """搜索后轮询等待结果渲染（首次加载时结果可能晚于固定等待时间）。"""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + self.search_timeout
        while True:
            result = await self._scan_items(
                name,
                platform_user_id,
                platform_conversation_id,
            )
            if result.opened:
                return result
            if loop.time() >= deadline:
                break
            await self._sleep(1.0)
        if await self._try_click_exact_by_text(name):
            return await self._confirm_opened(
                name,
                platform_user_id,
                platform_conversation_id,
            )
        return None

    async def _scan_items(
        self,
        name: str,
        platform_user_id: str | None = None,
        platform_conversation_id: str | None = None,
    ) -> ConversationOpen:
        identity_mismatch: ConversationOpen | None = None
        for selector in _item_selectors():
            items = await self.page.query_selector_all(selector)
            for item in items:
                title = await self._title_of(item)
                if title != name:
                    continue
                target = await item.query_selector(_s.SEARCH_CHAT_BTN)
                if target is None:
                    target = item
                try:
                    await target.click(timeout=2500)
                except Exception:
                    continue  # 隐藏缓存行等不可点目标，跳过继续扫描
                opened = await self._confirm_opened(
                    name,
                    platform_user_id,
                    platform_conversation_id,
                )
                if (
                    platform_user_id is None
                    and platform_conversation_id is None
                ) or opened.identity_verified:
                    return opened
                # 同名结果可能不止一个：继续核验其它候选，最终仍以稳定 ID 为准。
                identity_mismatch = opened
        return identity_mismatch or ConversationOpen(opened=False, title=None, exact=False)

    async def _confirm_opened(
        self,
        name: str,
        platform_user_id: str | None = None,
        platform_conversation_id: str | None = None,
    ) -> ConversationOpen:
        """点击后轮询右侧标题确认（SPA 切换有延迟，同 unmev 的 _confirm_opened）。"""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + self.confirm_timeout
        right_title: str | None = None
        while True:
            right_title = await self.right_panel_title()
            primary = self._primary_panel_title(right_title)
            if platform_user_id is not None:
                await self._wait_for_identity_updates()
                matched, observed = self._opened_identity_matches(
                    name,
                    right_title,
                    platform_user_id,
                )
                if not matched and observed is None and not self._cached_identities_loaded:
                    await self._load_cached_identities()
                    matched, observed = self._opened_identity_matches(
                        name,
                        right_title,
                        platform_user_id,
                    )
                if matched:
                    return ConversationOpen(
                        opened=True,
                        title=right_title,
                        exact=True,
                        platform_user_id=observed,
                        identity_verified=True,
                    )
                if observed is not None and primary == name:
                    return ConversationOpen(
                        opened=True,
                        title=right_title,
                        exact=False,
                        platform_user_id=observed,
                    )
            elif platform_conversation_id is not None:
                await self._wait_for_identity_updates()
                matched, observed = self._opened_conversation_matches(
                    name,
                    right_title,
                    platform_conversation_id,
                )
                if matched:
                    return ConversationOpen(
                        opened=True,
                        title=right_title,
                        exact=True,
                        platform_conversation_id=observed,
                        conversation_type="group",
                        identity_verified=True,
                    )
                if observed is not None:
                    return ConversationOpen(
                        opened=True,
                        title=right_title,
                        exact=False,
                        platform_conversation_id=observed,
                        conversation_type="group",
                    )
            elif primary == name:
                return ConversationOpen(opened=True, title=right_title, exact=True)
            if loop.time() >= deadline:
                return ConversationOpen(
                    opened=True,
                    title=right_title,
                    exact=False,
                    platform_user_id=self.platform_user_id_for_label(primary),
                    platform_conversation_id=self.platform_conversation_id_for_label(primary),
                    conversation_type=(
                        "group"
                        if self.platform_conversation_id_for_label(primary)
                        else None
                    ),
                )
            await self._sleep(0.5)

    @staticmethod
    def _primary_panel_title(value: str | None) -> str | None:
        """取右侧标题中的主昵称，忽略官方火花徽标占用的后续行。

        抖音会把未读数渲染成「名称(9)」，再把「正常天数」「重燃中 X/3」
        等火花状态追加到右侧标题文本中。这里只移除明确的数字未读后缀，
        主昵称仍必须是首个非空行的严格匹配，不能退化为模糊包含。
        """
        if not value:
            return None
        for line in value.splitlines():
            primary = line.strip()
            if primary:
                return _UNREAD_COUNT_SUFFIX_RE.sub("", primary).strip()
        return None

    async def _title_of(self, item) -> str | None:
        """按 unmev 的顺序取标题：搜索行名称节点 → 会话标题子元素 → 整行首行兜底。"""
        # 搜索结果的完整 title 节点还包含「(未读数)」后缀；优先取抖音实际
        # 高亮名称节点，避免「老龙帮\n(9)」无法与请求名严格相等。
        for selector in (*_s.SEARCH_NAME_EXACT_SELECTORS, *_s.SEARCH_NAME_SELECTORS):
            element = await item.query_selector(selector)
            if element is not None:
                text = await element.inner_text()
                if text and text.strip():
                    return self._first_non_empty_line(text)
        title_element = await item.query_selector(_s.CONVERSATION_TITLE)
        if title_element is not None:
            text = await title_element.inner_text()
            if text and text.strip():
                return self._first_non_empty_line(text)
        text = await item.inner_text()
        if not text:
            return None
        return self._first_non_empty_line(text)

    @staticmethod
    def _first_non_empty_line(text: str) -> str | None:
        for line in text.splitlines():
            value = line.strip()
            if value:
                return value
        return None

    async def visible_titles(self, limit: int = 40) -> list[str]:
        titles: list[str] = []
        seen: set[str] = set()
        for selector in _item_selectors():
            items = await self.page.query_selector_all(selector)
            for item in items:
                title_element = await item.query_selector(_s.CONVERSATION_TITLE)
                if title_element is None:
                    continue
                title = self._first_non_empty_line((await title_element.inner_text()) or "")
                if title and title not in seen:
                    seen.add(title)
                    titles.append(title)
                    if len(titles) >= limit:
                        return titles
        return titles

    async def scan_all_chats(
        self,
        progress_callback: Callable[[int, int, str | None, list[dict]], Awaitable[None]] | None = None,
    ) -> list[dict]:
        """全量扫描会话列表：边滚动边收集去重，连续多轮无新增即判定到底。

        只读操作——不点击任何会话、不发送任何消息；供好友批量导入挑选候选。
        返回结构化条目：title=会话名，preview=最后一条消息，
        streak_days=抖音官方火花正整数天数（仅来自官方火花 DOM 容器 CONVERSATION_STREAK），
        streak_kind=火花类型（normal / couple / family / soulmate / mate / bosom，取自容器内 flame_icon 图标），
        streak_label=容器内特殊态官方文字（如「重燃中 1/3」「点亮中 1/3」「N 天后消失」）。
        绝不根据 preview 消息预览文本推断官方火花。

        progress_callback 只报告已发现数量、当前滚动轮次、最近发现的标题和结果快照。
        全量列表在滚动到底前无法知道最终总数，因此调用方不应把轮次上限当作百分比。
        """
        entries: list[dict] = []
        seen: set[str] = set()
        scroll_element = await self.page.query_selector(_s.CONVERSATION_LIST)
        if scroll_element is None:
            return entries
        idle = 0
        bottom_stagnant = 0
        mid_idle = 0
        no_new_rounds = 0
        max_scroll_height = 0
        last_scroll_top = -1
        saw_mid_scan_growth = False
        did_top_rescan = False
        last_round = 0
        for round_no in range(1, SCAN_MAX_ROUNDS + 1):
            last_round = round_no
            count_before = len(entries)
            for item in await self.page.query_selector_all(_s.CONVERSATION_ITEM):
                title_element = await item.query_selector(_s.CONVERSATION_TITLE)
                if title_element is None:
                    continue
                title = self._first_non_empty_line(
                    (await title_element.inner_text()) or ""
                )
                if not title or title in seen:
                    continue
                seen.add(title)

                streak_days: int | None = None
                streak_kind: str | None = None
                streak_label: str | None = None
                spark_lit_today: bool | None = None
                streak_el = await item.query_selector(_s.CONVERSATION_STREAK)
                if streak_el is not None:
                    days_el = await streak_el.query_selector(_s.CONVERSATION_STREAK_DAYS)
                    days_text = ((await days_el.inner_text()) or "").strip() if days_el else ""
                    if not days_text and hasattr(streak_el, "inner_text"):
                        raw_streak_text = (await streak_el.inner_text()) or ""
                        days_text = " ".join(raw_streak_text.split())
                    if days_text.isdigit():
                        # 正常态：正整数 = 火花天数（0 视为无有效数字火花）
                        parsed_days = int(days_text)
                        if parsed_days > 0:
                            streak_days = parsed_days
                    elif days_text:
                        # 特殊态：「重燃中 1/3」「点亮中 1/3」「N 天后消失」等官方容器内文字标签
                        streak_label = days_text
                    icon = await streak_el.query_selector("img[src*='flame_icon']")
                    src = (await icon.get_attribute("src")) if icon else None
                    streak_kind = parse_flame_icon_kind(src)
                    if streak_kind is None and icon is not None:
                        # 容器内确已命中官方 flame_icon 节点，但 src 形态特殊/未提供时兜底为 normal
                        streak_kind = "normal"
                    spark_lit_today = parse_flame_lit_today(src, streak_days, streak_label)

                lines = [line.strip() for line in ((await item.inner_text()) or "").splitlines() if line.strip()]
                # 行结构：[名字, (火花标记), 时间, 最后消息…]；滤掉名字与火花标记行后取消息
                marks = {str(streak_days or ""), streak_label or ""}
                rest = [line for line in lines[1:] if line not in marks]
                preview = " ".join(rest[1:]) if len(rest) > 1 else ""
                entries.append(
                    {
                        "title": title,
                        "preview": preview,
                        "streak_days": streak_days,
                        "streak_kind": streak_kind,
                        "streak_label": streak_label,
                        "spark_lit_today": spark_lit_today,
                    }
                )
                if progress_callback is not None:
                    await progress_callback(len(entries), round_no, title, list(entries))

            new_added = len(entries) - count_before
            idle = idle + 1 if new_added == 0 else 0
            scroll_metrics = await self.page.evaluate(
                """(el) => ({
                    scrollTop: Math.round(el.scrollTop || 0),
                    clientHeight: Math.round(el.clientHeight || 0),
                    scrollHeight: Math.round(el.scrollHeight || 0),
                    atBottom: (el.scrollTop + el.clientHeight >= el.scrollHeight - 5)
                })""",
                scroll_element,
            )

            if isinstance(scroll_metrics, dict):
                scroll_top = int(scroll_metrics.get("scrollTop") or 0)
                client_height = int(scroll_metrics.get("clientHeight") or 0)
                scroll_height = int(scroll_metrics.get("scrollHeight") or 0)
                at_bottom = bool(scroll_metrics.get("atBottom"))

                height_grew = max_scroll_height > 0 and scroll_height > max_scroll_height + 5
                if height_grew and scroll_top > 0:
                    saw_mid_scan_growth = True
                max_scroll_height = max(max_scroll_height, scroll_height)
                scroll_advanced = last_scroll_top >= 0 and scroll_top > last_scroll_top + 2
                last_scroll_top = scroll_top
                made_progress = new_added > 0 or height_grew

                no_new_rounds = 0 if made_progress else no_new_rounds + 1
                bottom_stagnant = 0 if (not at_bottom or made_progress) else bottom_stagnant + 1
                mid_idle = 0 if (at_bottom or made_progress or scroll_advanced) else mid_idle + 1

                if at_bottom and bottom_stagnant >= SCAN_BOTTOM_SETTLE_ROUNDS:
                    if saw_mid_scan_growth and not did_top_rescan and round_no < SCAN_MAX_ROUNDS - 4:
                        did_top_rescan = True
                        bottom_stagnant = 0
                        mid_idle = 0
                        no_new_rounds = 0
                        last_scroll_top = -1
                        await self.page.evaluate("(el) => { el.scrollTop = 0; el.dispatchEvent(new Event('scroll')); }", scroll_element)
                        await self._sleep(0.35)
                        continue
                    break
                if (not at_bottom and mid_idle >= SCAN_MID_IDLE_ROUNDS) or no_new_rounds >= SCAN_NO_NEW_ITEMS_ROUNDS:
                    break

                step_px = compute_scan_scroll_step(client_height)
                if at_bottom:
                    push_step = max(step_px, SCAN_BOTTOM_PULLBACK_PX * 2)
                    await self.page.evaluate(
                        f"(el) => {{ el.scrollTop = Math.max(0, (el.scrollTop || 0) - {SCAN_BOTTOM_PULLBACK_PX}); el.dispatchEvent(new Event('scroll')); }}",
                        scroll_element,
                    )
                    await self._sleep(0.22)
                    await self.page.evaluate(
                        f"(el) => {{ el.scrollTop = Math.max(el.scrollHeight || 0, (el.scrollTop || 0) + {push_step}); el.dispatchEvent(new Event('scroll')); }}",
                        scroll_element,
                    )
                    await self._sleep(1.0)
                else:
                    await self.page.evaluate(
                        f"(el) => {{ el.scrollTop = (el.scrollTop || 0) + {step_px}; el.dispatchEvent(new Event('scroll')); }}",
                        scroll_element,
                    )
                    await self._sleep(0.35 if new_added > 0 else 0.9)
            else:
                at_bottom = bool(scroll_metrics)
                if at_bottom or idle >= SCAN_IDLE_ROUNDS:
                    break
                await self.page.evaluate(
                    f"(el) => {{ el.scrollTop += {SCAN_DEFAULT_STEP_PX} }}",
                    scroll_element,
                )
                await self._sleep(0.8)
        await self._wait_for_identity_updates()
        await self._load_cached_identities()
        for entry in entries:
            entry.update(self.identity_match_for_label(entry["title"]).as_entry_fields())
            entry.update(self.conversation_match_for_label(entry["title"]).as_entry_fields())
        if progress_callback is not None:
            await progress_callback(len(entries), last_round, None, list(entries))
        return entries

    async def _is_visible(self, element) -> bool:
        checker = getattr(element, "is_visible", None)
        if not callable(checker):
            return True
        try:
            return await checker()
        except Exception:
            return True

    async def _wait_for_chat_editor(
        self,
        timeout: float = EDITOR_READY_TIMEOUT,
    ) -> tuple[str | None, object | None]:
        """等待当前会话的可见编辑器完成异步渲染并返回命中的选择器。"""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + max(timeout, 0.0)
        while True:
            for selector in _chat_editor_selectors():
                elements = []
                try:
                    elements = await self.page.query_selector_all(selector)
                except Exception:
                    pass
                if not elements:
                    try:
                        element = await self.page.query_selector(selector)
                    except Exception:
                        element = None
                    if element is not None:
                        elements = [element]
                for element in elements:
                    if await self._is_visible(element):
                        return selector, element
            if loop.time() >= deadline:
                return None, None
            await self._sleep(0.2)

    async def _type_text(self, text: str, selector: str | None = None) -> None:
        """输入文本：真实页面走 IME 安全的 insert_text；测试协议方法兜底。"""
        page = self.page
        if hasattr(page, "type_text"):
            await page.type_text(selector or _s.CHAT_EDITOR, text)
        elif hasattr(page, "keyboard"):
            await page.keyboard.insert_text(text)
        else:
            raise DomChangedError("页面对象不支持文本输入")

    async def _press_key(self, key: str) -> None:
        page = self.page
        if hasattr(page, "press_key"):
            await page.press_key(key)
        elif hasattr(page, "keyboard"):
            await page.keyboard.press(key)
        else:
            raise DomChangedError("页面对象不支持按键")

    async def _text_in_editor(self, content: str) -> bool:
        """等待编辑器渲染完整文案，统一换行与空白的比较方式。"""
        expected = _BLANK_RE.sub(" ", content).strip()
        if not expected:
            return False
        if hasattr(self.page, "wait_for_function"):
            try:
                await self.page.wait_for_function(
                    """({expected, selectors}) => {
                        const norm = (value) => (value || '')
                            .replace(/[\\s\\u001c-\\u001f\\u0085\\u200b\\u200c\\u200d\\ufeff]+/g, ' ')
                            .trim();
                        return selectors.some((selector) =>
                            [...document.querySelectorAll(selector)].some((editor) =>
                                editor.getClientRects().length > 0 &&
                                norm(editor.innerText) === expected
                            )
                        );
                    }""",
                    arg={"expected": expected, "selectors": list(_chat_editor_selectors())},
                    timeout=5000,
                )
                return True
            except Exception:
                return False
        _selector, editor = await self._wait_for_chat_editor(timeout=0)
        if editor is None:
            return False
        return _BLANK_RE.sub(" ", (await editor.inner_text()) or "").strip() == expected

    async def _dispatch_send(self, action, *args, **kwargs) -> None:
        """点击或按键可能已送达浏览器，即使 Playwright 随后报错。"""
        self.send_dispatched = True
        try:
            await action(*args, **kwargs)
        except Exception as exc:
            raise SendOutcomeUnknownError(
                f"发送操作结果未确认（{type(exc).__name__}），已阻止自动重试"
            ) from exc

    async def _trigger_send(self) -> None:
        button = await self._first_visible_locator(_s.SEND_BUTTONS)
        if button is not None:
            await self._dispatch_send(button.click)
        else:
            await self._dispatch_send(self._press_key, "Enter")

    async def send_text(self, text: str) -> None:
        self.send_dispatched = False
        self.last_bubble_seen = False
        editor_selector, editor = await self._wait_for_chat_editor()
        if editor is None:
            raise DomChangedError("未找到消息输入框")
        if _BLANK_RE.sub("", (await editor.inner_text()) or ""):
            raise DomChangedError("聊天输入框已有内容，已阻止覆盖草稿")
        await editor.click()
        lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        for index, line in enumerate(lines):
            if line:
                await self._type_text(line, editor_selector)
            if index < len(lines) - 1:
                await self._press_key("Shift+Enter")

        if not await self._text_in_editor(text):
            raise DomChangedError("文字未能完整写入聊天输入框")
        self._text_expected = _BLANK_RE.sub(" ", text).strip()
        self._text_before = await self._text_bubble_snapshot()
        await self._trigger_send()

    async def _text_bubble_snapshot(self) -> tuple[str, list[tuple[str, str]]] | None:
        if not hasattr(self.page, "evaluate"):
            return None
        result = await self.page.evaluate(
            """({titleSelector, contentSelector}) => {
                const header = document.querySelector(titleSelector);
                if (!header) return null;
                const state = window.__flameTextBubbleIds ??= {
                    ids: new WeakMap(), next: 0, generation: crypto.randomUUID()
                };
                const nodeId = (node) => {
                    if (!state.ids.has(node)) state.ids.set(node, ++state.next);
                    return state.ids.get(node);
                };
                const messages = [...document.querySelectorAll(contentSelector)]
                    .filter((node) => node.closest('[class*="isFromMe"], [class*="outgoing"]'))
                    .map((node) => {
                        const msg = node.closest('[data-message-id]');
                        return [
                            msg?.getAttribute('data-message-id') || 'node:' + nodeId(node),
                            node.innerText || '',
                        ];
                    });
                return {
                    conversation: state.generation + ':' + nodeId(header) + ':' + header.innerText,
                    messages,
                };
            }""",
            {"titleSelector": _s.RIGHT_TITLE, "contentSelector": _s.MEDIA_MESSAGE_CONTENT},
        )
        if not isinstance(result, dict):
            return None
        conversation, messages = result.get("conversation"), result.get("messages")
        if not isinstance(conversation, str) or not isinstance(messages, list):
            return None
        if any(not isinstance(row, (tuple, list)) or len(row) != 2 for row in messages):
            return None
        return conversation, [(str(key), _BLANK_RE.sub(" ", body).strip()) for key, body in messages]

    async def text_bubble_confirmed(self) -> bool:
        """只接受同一会话中追加到发送前尾部后的完整文本。"""
        before = self._text_before
        if not self.send_dispatched or before is None:
            return False
        current = await self._text_bubble_snapshot()
        if current is None or current[0] != before[0]:
            return False
        old, new = before[1], current[1]
        if old:
            try:
                tail = new.index(old[-1])
            except ValueError:
                return False
            new = new[tail + 1:]
        old_ids = {key for key, _body in old}
        return any(key not in old_ids and body == self._text_expected for key, body in new)

    async def editor_is_cleared(self) -> bool:
        _selector, element = await self._wait_for_chat_editor(timeout=0)
        if element is None:
            return False
        text = await element.inner_text()
        return not (_BLANK_RE.sub("", text or ""))

    async def failure_marker_visible(self) -> bool:
        marker = await self.page.query_selector(", ".join(_s.SEND_FAILURE_MARKERS))
        return marker is not None and await self._is_visible(marker)

    # ------------------------------------------------------------ 图片发送

    async def send_image(self, image_path: str) -> None:
        """发送一张本地图片（当前抖音聊天版流程：点附件图标 → 选图 → 确认弹窗发）。

        步骤：
        1. 点 `.semi-upload-add`（附件图标）唤起文件选择器；
        2. 通过 filechooser 注入本地图片；
        3. 等待上传并弹出「发送给 xxx」确认弹窗，点弹窗内的「发送」；
        4. 等待图片气泡真实出现（排除头像，防误判）。

        找不到附件图标时抛 DomChangedError（进入可重试而非半成功）。
        last_bubble_seen 记录"本次发出的图片气泡已出现"，供 _confirm_send 判定。
        """
        self.send_dispatched = False
        self.last_bubble_seen = False
        self._image_before_count = await self._count_non_avatar_images()
        self._media_before_snapshot = await self._media_bubble_snapshot()
        if not hasattr(self.page, "expect_file_chooser"):
            raise DomChangedError("页面对象不支持文件选择器")
        try:
            async with self.page.expect_file_chooser(timeout=8000) as fc_info:
                await self._click_upload_trigger()
            file_chooser = await fc_info.value
        except DomChangedError:
            raise
        except Exception as exc:
            raise DomChangedError(f"未找到图片上传入口：{type(exc).__name__}") from None

        await file_chooser.set_files(image_path)
        await self._sleep(2.0)
        # 上传后确认弹窗出现，点弹窗内「发送」
        await self._click_dialog_send()
        try:
            await self._wait_image_bubble(timeout=15.0)
        except Exception as exc:
            raise SendOutcomeUnknownError("图片已触发发送，结果未确认") from exc

    async def _click_upload_trigger(self) -> None:
        if hasattr(self.page, "locator"):
            locator = self.page.locator(_s.IMAGE_UPLOAD_TRIGGER).first
            if await locator.count():
                await locator.click(force=True)
                return
            # 兜底：找 IMAGE_INPUTS 任一 input 的父上传区
        raise DomChangedError("未找到图片上传按钮")

    async def _click_dialog_send(self) -> None:
        """仅触发一个已定位的图片确认按钮。"""
        button = await self._first_visible_locator(_s.IMAGE_DIALOG_SEND)
        if button is None and hasattr(self.page, "get_by_text"):
            candidate = self.page.get_by_text("发送", exact=True).first
            if await candidate.count() and await candidate.is_visible():
                button = candidate
        if button is None:
            raise DomChangedError("未找到图片确认弹窗的发送按钮")
        await self._dispatch_send(button.click)

    async def _count_non_avatar_images(self) -> int:
        """统计「从我的」消息里的非头像图片总数（锚定发送前后，防历史图片误判）。"""
        if hasattr(self.page, "evaluate"):
            try:
                return int(
                    await self.page.evaluate(
                        """() => [...document.querySelectorAll('[class*="contentBox"][class*="isFromMe"] img')]
                            .filter(img => !(img.src || '').includes('avatar')).length"""
                    )
                )
            except Exception:
                return 0
        # FakePage
        return 1 if bool(getattr(self.page, "image_bubble_render", False)) else 0

    async def _media_bubble_snapshot(self) -> tuple[str, ...] | None:
        """读取当前已渲染的「从我的」媒体消息签名。

        抖音消息列表是虚拟列表，新消息插入时旧节点可能被回收，单纯比较
        图片数量会把真实发送误判为未发送。签名只保留消息时间、非头像图片
        的稳定 URL 路径和气泡文本，不保存完整 DOM 或图片内容。
        """
        if not hasattr(self.page, "evaluate"):
            return None
        try:
            result = await self.page.evaluate(
                """({boxSelector, contentSelector, timeSelector}) => {
                    const normalize = (value) => (value || '')
                        .replace(/[\\s\\u200B\\u200C\\u200D\\uFEFF]+/g, ' ')
                        .trim();
                    return [...document.querySelectorAll(boxSelector)]
                        .map((box) => {
                            const content = [...box.querySelectorAll(contentSelector)]
                                .find((node) => String(node.className || '').includes('isFromMe'));
                            if (!content) return null;
                            const images = [...content.querySelectorAll('img')]
                                .filter((img) => !(img.src || '').toLowerCase().includes('avatar'));
                            if (!images.length) return null;
                            const imageKey = images.map((img) => {
                                const src = (img.currentSrc || img.src || '').split(/[?#]/, 1)[0];
                                return `${String(img.className || '')}:${src}`;
                            }).join('|');
                            const time = box.querySelector(timeSelector)?.textContent || '';
                            return `${normalize(time)}\\u001f${imageKey}\\u001f${normalize(content.innerText)}`;
                        })
                        .filter((value) => value !== null);
                }""",
                {
                    "boxSelector": _s.MEDIA_MESSAGE_BOXES,
                    "contentSelector": _s.MEDIA_MESSAGE_CONTENT,
                    "timeSelector": _s.MESSAGE_TIME,
                },
            )
            if isinstance(result, list):
                return tuple(str(value) for value in result)
        except Exception:
            return None
        return None

    async def _wait_image_bubble(self, timeout: float) -> None:
        """等待「本次发出的图片气泡」真实出现。

        正确性要求（unmev 思路 + 本机 DOM 核实）：
        - 只统计「从我的」消息盒（isFromMe），排除对方消息；
        - 只把「非头像 img」（src 不含 avatar）当作图片气泡，头像会被误判；
        - 优先比较发送前后的媒体消息签名，兼容虚拟列表回收旧节点；
        - 没有签名能力时才回退到发送前后的图片数量。
        满足才置 last_bubble_seen=True；否则视为图片未真正发出，交给 manager 判 unknown。
        """
        self.last_bubble_seen = await self._wait_media_bubble(timeout)

    async def _wait_media_bubble(self, timeout: float) -> bool:
        """轮询直到发现新增媒体气泡；测试假页面直接使用注入标记。"""
        if hasattr(self.page, "image_bubble_render"):
            return bool(self.page.image_bubble_render)
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout
        while loop.time() < deadline:
            if await self.image_bubble_confirmed():
                return True
            await self._sleep(0.5)
        return False

    async def image_bubble_confirmed(self, before_count: int | None = None) -> bool:
        """检测「从我的」消息里是否出现了本次新增的非头像媒体气泡。

        优先用消息签名识别新增媒体消息，避免虚拟列表维持固定图片数量时
        把真实发送误报为未发送；无法读取签名时回退到原有数量锚定逻辑。
        """
        # FakePage：以 image_bubble_render 标记为准（真实 Playwright page 无此属性）
        if hasattr(self.page, "image_bubble_render"):
            return bool(self.page.image_bubble_render)
        if hasattr(self.page, "evaluate"):
            try:
                before_snapshot = getattr(self, "_media_before_snapshot", None)
                if before_snapshot is not None:
                    current_snapshot = await self._media_bubble_snapshot()
                    if _has_new_media_bubble(before_snapshot, current_snapshot):
                        return True
                    if current_snapshot is not None:
                        return False
                before = int(before_count if before_count is not None else getattr(self, "_image_before_count", 0))
                cur = int(
                    await self.page.evaluate(
                        """() => [...document.querySelectorAll('[class*="contentBox"][class*="isFromMe"] img')]
                            .filter(img => !(img.src || '').includes('avatar')).length"""
                    )
                )
                # 本次发送后非头像图片数 > 发送前 → 本次的图片气泡已渲染（防历史图片误判）
                return cur > before
            except Exception:
                return False
        return False

    # ------------------------------------------------------------ 表情(sticker)

    async def _first_visible_locator(self, selectors: tuple[str, ...]):
        """返回第一个可见的 locator；找不到返回 None。"""
        if not hasattr(self.page, "locator"):
            return None
        for selector in selectors:
            locator = self.page.locator(selector).first
            try:
                if await locator.count() and await locator.is_visible():
                    return locator
            except Exception:
                continue
        return None

    async def send_sticker(self, sticker: Sticker) -> None:
        """发送抖音原生表情：点表情按钮 → 打开面板 → 按名称选中表情 → 一点即发。

        参考 unmev/douyin-auto-fire 的 send_douyin_sticker()：
        - 抖音原生表情通常一点即发出（无需再点发送按钮）；
        - 点击后只观察终态；无法确认时停止。
        - 终态确认 = 「从我的 + 非头像」新增图片气泡（复用图片数量锚定）：
          表情是图片贴纸，与图片一样锚定非头像增图，绝不把头像/旧图当成功；
        - 无论成败，finally 里关闭表情面板并把焦点点回输入框（unmev issue #4：
          面板不关会挡住后续消息的输入框与发送按钮）。
        """
        self.send_dispatched = False
        self.last_bubble_seen = False
        self._image_before_count = await self._count_non_avatar_images()
        self._media_before_snapshot = await self._media_bubble_snapshot()
        if not hasattr(self.page, "locator"):
            raise DomChangedError("页面对象不支持表情选择器")
        try:
            button = await self._first_visible_locator(_s.STICKER_BUTTONS)
            if button is None:
                raise DomChangedError("未找到表情按钮")
            await button.click(force=True)
            panel = await self._first_visible_locator(_s.STICKER_PANELS)
            if panel is None:
                raise DomChangedError("未找到表情面板")
            await self._select_sticker_in_panel(panel, sticker)
        finally:
            await self._restore_composer()

    async def _select_sticker_in_panel(self, panel, sticker: Sticker) -> None:
        # 面板打开后表情项是异步渲染的，先等它们出现再遍历（否则 count=0 找不到）
        await self._wait_sticker_items(panel)
        name = sticker.label or sticker.name
        # 分类：先点面板里的分类标签（可选）
        if getattr(panel, "get_by_text", None) and sticker.category:
            try:
                category = panel.get_by_text(sticker.category, exact=True)
                if await category.count() and await category.first.is_visible():
                    await category.first.click()
            except Exception:
                pass
        # 首选：在表情项容器里按名称节点精确匹配
        try:
            items = panel.locator(_s.STICKER_ITEM)
            for index in range(await items.count()):
                candidate = items.nth(index)
                desc = candidate.locator(_s.STICKER_ITEM_NAME)
                if await desc.count() and (await desc.first.inner_text()).strip() == name:
                    await self._click_sticker(candidate)
                    return
        except SendOutcomeUnknownError:
            raise
        except Exception:
            pass
        # 兜底：role/aria-label/title/alt
        for expr in (
            f'[role="img"][aria-label="{name}"]',
            f'img[aria-label="{name}"]',
            f'button[aria-label="{name}"]',
            f'[aria-label="{name}"]',
            f'[title="{name}"]',
            f'[alt="{name}"]',
        ):
            try:
                candidate = panel.locator(expr).first
                if await candidate.count() and await candidate.is_visible():
                    await self._click_sticker(candidate)
                    return
            except SendOutcomeUnknownError:
                raise
            except Exception:
                continue
        # 兜底索引：面板内第 fallback_index 个可点元素
        if sticker.fallback_index is not None:
            try:
                slots = panel.locator('[role="button"], img, [aria-label], [title]')
                if await slots.count() > sticker.fallback_index:
                    await self._click_sticker(slots.nth(sticker.fallback_index))
                    return
            except SendOutcomeUnknownError:
                raise
            except Exception:
                pass
        raise DomChangedError(f"表情面板中找不到表情: {sticker.name}")

    async def _click_sticker(self, candidate) -> None:
        await self._dispatch_send(candidate.click, force=True)
        try:
            self.last_bubble_seen = await self._wait_sticker_bubble(timeout=15.0)
        except Exception as exc:
            raise SendOutcomeUnknownError("表情已触发发送，结果未确认") from exc
        if not self.last_bubble_seen:
            raise SendOutcomeUnknownError("表情已点击，但未能确认进入会话；已阻止自动重试")

    async def _restore_composer(self) -> None:
        """关闭表情面板并把焦点点回聊天输入框（unmev issue #4 的经验）。"""
        page = self.page
        if hasattr(page, "keyboard"):
            try:
                await page.keyboard.press("Escape")
            except Exception:
                pass
        try:
            _selector, editor = await self._wait_for_chat_editor(timeout=1.0)
            if editor is not None and hasattr(editor, "click"):
                await editor.click()
        except Exception:
            pass

    async def _wait_sticker_items(self, panel, timeout: float = 5.0) -> None:
        """等待表情面板里的表情项渲染出来（异步），避免 count=0 导致找不到。"""
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout
        while loop.time() < deadline:
            try:
                if await panel.locator(_s.STICKER_ITEM).count() > 0:
                    return
            except Exception:
                pass
            await self._sleep(0.3)

    async def _wait_sticker_bubble(self, timeout: float) -> bool:
        """轮询「从我的 + 非头像」新增图片气泡（与图片/表情确认一致的锚定）。

        不用图片专用的 _wait_image_bubble：其 wait_for_function 依赖
        messageMessageBoxcontentBox，表情气泡未必匹配；改用 image_bubble_confirmed
        主动查询（contentBox + isFromMe + 非头像 img，cur>before），真机已验证能命中。
        """
        return await self._wait_media_bubble(timeout)

    async def _probe_candidates(
        self, candidates: list[str] | tuple[str, ...]
    ) -> tuple[str | None, int]:
        """在页面只读探测一组候选选择器，返回首个命中的 (selector, count)。"""
        for sel in candidates:
            if hasattr(self.page, "query_selector_all"):
                try:
                    rows = await self.page.query_selector_all(sel)
                    if rows:
                        return sel, len(rows)
                except Exception:
                    pass
            if hasattr(self.page, "query_selector"):
                try:
                    node = await self.page.query_selector(sel)
                    if node is not None:
                        return sel, 1
                except Exception:
                    pass
            if hasattr(self.page, "locator"):
                try:
                    loc = self.page.locator(sel)
                    cnt = await loc.count()
                    if cnt > 0:
                        return sel, int(cnt)
                except Exception:
                    pass
        return None, 0

    async def _visible_locator_with_selector(
        self, candidates: list[str] | tuple[str, ...]
    ) -> tuple[str | None, object | None]:
        """返回首个可见的 (selector, locator)。"""
        if not hasattr(self.page, "locator"):
            return None, None
        for selector in candidates:
            try:
                locator = self.page.locator(selector).first
                if await locator.count() and await locator.is_visible():
                    return selector, locator
            except Exception:
                continue
        return None, None

    async def _panel_contains_sticker_name(self, panel, target_name: str) -> bool:
        """只读检查已打开的表情面板中是否存在指定名称的表情（严禁点击任何表情项）。"""
        try:
            items = panel.locator(_s.STICKER_ITEM)
            total = min(await items.count(), 100)
            for idx in range(total):
                desc = items.nth(idx).locator(_s.STICKER_ITEM_NAME)
                if await desc.count():
                    txt = (await desc.first.inner_text()).strip()
                    if txt == target_name:
                        return True
        except Exception:
            pass
        for expr in (
            f'[role="img"][aria-label="{target_name}"]',
            f'img[aria-label="{target_name}"]',
            f'[aria-label="{target_name}"]',
            f'[title="{target_name}"]',
            f'[alt="{target_name}"]',
        ):
            try:
                cand = panel.locator(expr).first
                if await cand.count() and await cand.is_visible():
                    return True
            except Exception:
                continue
        return False

    async def probe_page_structure(
        self,
        sample_target: tuple[str, str | None, str | None] | None = None,
    ) -> dict:
        """对当前已登录的抖音聊天页执行零副作用页面结构体检（绝不输入文字、绝不点击表情项或发送）。"""
        items: list[dict] = []

        # 1) 左侧会话列表区
        list_sel, list_cnt = await self._probe_candidates((_s.CONVERSATION_LIST,))
        items.append(
            {
                "key": "CONVERSATION_LIST",
                "label": "会话列表容器",
                "stage": "list",
                "status": "ok" if list_sel else "missing",
                "matched_selector": list_sel,
                "count": list_cnt,
                "detail": None if list_sel else "未找到左侧会话列表容器",
            }
        )

        item_sel, item_cnt = await self._probe_candidates((_s.CONVERSATION_ITEM,))
        items.append(
            {
                "key": "CONVERSATION_ITEM",
                "label": "会话列表项",
                "stage": "list",
                "status": "ok" if item_cnt > 0 else "skipped",
                "matched_selector": item_sel,
                "count": item_cnt,
                "detail": (
                    f"当前首屏可见 {item_cnt} 条会话"
                    if item_cnt > 0
                    else "当前账号会话列表为空"
                ),
            }
        )

        search_candidates = getattr(_s, "SEARCH_INPUTS", (_s.SEARCH_INPUT,))
        if isinstance(search_candidates, str):
            search_candidates = (search_candidates,)
        search_sel, search_cnt = await self._probe_candidates(tuple(search_candidates))
        items.append(
            {
                "key": "SEARCH_INPUTS",
                "label": "顶部会话搜索框",
                "stage": "list",
                "status": "ok" if search_sel else "missing",
                "matched_selector": search_sel,
                "count": search_cnt,
                "detail": None if search_sel else "未找到顶部搜索输入框",
            }
        )

        # 2) 打开单个样本会话以渲染右侧聊天输入区（优先直点首屏第一条可见会话，避免无谓滚动搜索耗时）
        sample_conversation: str | None = None
        if hasattr(self.page, "query_selector_all"):
            try:
                rows = await self.page.query_selector_all(_s.CONVERSATION_ITEM)
                if rows:
                    first_row = rows[0]
                    title_el = await first_row.query_selector(_s.CONVERSATION_TITLE)
                    first_title = (
                        (await title_el.inner_text()).strip()
                        if title_el is not None
                        else ""
                    )
                    await first_row.click()
                    await self._sleep(0.3)
                    sample_conversation = first_title or "首个可见会话"
            except Exception:
                sample_conversation = None

        if sample_conversation is None and sample_target is not None:
            nickname, p_uid, p_cid = sample_target
            opened = await self.open_conversation(nickname, p_uid, p_cid)
            if opened.opened:
                sample_conversation = opened.title or nickname

        if sample_conversation is None:
            skip_note = "当前账号暂无可打开的会话，仅完成左侧列表体检"
            for key, label, stage in (
                ("RIGHT_TITLE", "右侧会话标题栏", "composer"),
                ("CHAT_EDITOR_SELECTORS", "消息输入框", "composer"),
                ("SEND_BUTTONS", "发送按钮", "composer"),
                ("STICKER_BUTTONS", "表情面板触发按钮", "sticker"),
                ("STICKER_PANELS", "表情面板容器", "sticker"),
                ("STICKER_ITEM", "表情项与「比心」核验", "sticker"),
            ):
                items.append(
                    {
                        "key": key,
                        "label": label,
                        "stage": stage,
                        "status": "skipped",
                        "matched_selector": None,
                        "count": 0,
                        "detail": skip_note,
                    }
                )
            return {
                "sample_conversation": None,
                "heart_sticker_found": None,
                "items": items,
            }

        # 3) 右侧聊天输入区核验
        title_sel, title_cnt = await self._probe_candidates((_s.RIGHT_TITLE,))
        items.append(
            {
                "key": "RIGHT_TITLE",
                "label": "右侧会话标题栏",
                "stage": "composer",
                "status": "ok" if title_sel else "missing",
                "matched_selector": title_sel,
                "count": title_cnt,
                "detail": (
                    f"当前打开：{sample_conversation}"
                    if title_sel
                    else "已点击会话但未检测到右侧标题栏"
                ),
            }
        )

        editor_sel, editor_cnt = await self._probe_candidates(
            _chat_editor_selectors()
        )
        items.append(
            {
                "key": "CHAT_EDITOR_SELECTORS",
                "label": "消息输入框",
                "stage": "composer",
                "status": "ok" if editor_sel else "missing",
                "matched_selector": editor_sel,
                "count": editor_cnt,
                "detail": None if editor_sel else "未找到可编辑消息输入框",
            }
        )

        send_candidates = getattr(_s, "SEND_BUTTONS", ())
        if isinstance(send_candidates, str):
            send_candidates = (send_candidates,)
        send_sel, send_cnt = await self._probe_candidates(tuple(send_candidates))
        items.append(
            {
                "key": "SEND_BUTTONS",
                "label": "发送按钮",
                "stage": "composer",
                "status": "ok" if send_sel else "optional_when_empty",
                "matched_selector": send_sel,
                "count": send_cnt,
                "detail": (
                    None
                    if send_sel
                    else "空输入状态下未渲染发布按钮（输入文字后按需出现，属正常现象）"
                ),
            }
        )

        # 4) 表情面板与「比心」表情只读核验（展开后立即 Escape 关闭，绝不点表情项）
        heart_sticker_found: bool | None = None
        sticker_btns = getattr(_s, "STICKER_BUTTONS", ())
        if isinstance(sticker_btns, str):
            sticker_btns = (sticker_btns,)
        btn_sel, btn_loc = await self._visible_locator_with_selector(
            tuple(sticker_btns)
        )
        if btn_loc is None:
            items.append(
                {
                    "key": "STICKER_BUTTONS",
                    "label": "表情面板触发按钮",
                    "stage": "sticker",
                    "status": "missing",
                    "matched_selector": None,
                    "count": 0,
                    "detail": "未找到表情图标按钮，可能是抖音更新了工具栏类名",
                }
            )
            items.append(
                {
                    "key": "STICKER_PANELS",
                    "label": "表情面板容器",
                    "stage": "sticker",
                    "status": "skipped",
                    "matched_selector": None,
                    "count": 0,
                    "detail": "因未找到表情按钮而跳过",
                }
            )
            items.append(
                {
                    "key": "STICKER_ITEM",
                    "label": "表情项与「比心」核验",
                    "stage": "sticker",
                    "status": "skipped",
                    "matched_selector": None,
                    "count": 0,
                    "detail": "因未找到表情按钮而跳过",
                }
            )
        else:
            items.append(
                {
                    "key": "STICKER_BUTTONS",
                    "label": "表情面板触发按钮",
                    "stage": "sticker",
                    "status": "ok",
                    "matched_selector": btn_sel,
                    "count": 1,
                    "detail": None,
                }
            )
            try:
                await btn_loc.click(force=True)
                sticker_panels = getattr(_s, "STICKER_PANELS", ())
                if isinstance(sticker_panels, str):
                    sticker_panels = (sticker_panels,)
                panel_sel, panel_loc = await self._visible_locator_with_selector(
                    tuple(sticker_panels)
                )
                if panel_loc is None:
                    items.append(
                        {
                            "key": "STICKER_PANELS",
                            "label": "表情面板容器",
                            "stage": "sticker",
                            "status": "missing",
                            "matched_selector": None,
                            "count": 0,
                            "detail": "已点击表情按钮，但未检测到弹出的表情面板容器",
                        }
                    )
                    items.append(
                        {
                            "key": "STICKER_ITEM",
                            "label": "表情项与「比心」核验",
                            "stage": "sticker",
                            "status": "skipped",
                            "matched_selector": None,
                            "count": 0,
                            "detail": "因表情面板未打开而跳过",
                        }
                    )
                else:
                    items.append(
                        {
                            "key": "STICKER_PANELS",
                            "label": "表情面板容器",
                            "stage": "sticker",
                            "status": "ok",
                            "matched_selector": panel_sel,
                            "count": 1,
                            "detail": None,
                        }
                    )
                    sticker_query_err = False
                    try:
                        await self._wait_sticker_items(panel_loc, timeout=3.0)
                        sticker_cnt = int(
                            await panel_loc.locator(_s.STICKER_ITEM).count()
                        )
                    except Exception:
                        sticker_cnt = 0
                        sticker_query_err = True
                    if sticker_cnt > 0:
                        heart_sticker_found = await self._panel_contains_sticker_name(
                            panel_loc, "比心"
                        )
                        items.append(
                            {
                                "key": "STICKER_ITEM",
                                "label": "表情项与「比心」核验",
                                "stage": "sticker",
                                "status": "ok",
                                "matched_selector": _s.STICKER_ITEM,
                                "count": sticker_cnt,
                                "detail": (
                                    f"检测到 {sticker_cnt} 个表情项，且已匹配「比心」"
                                    if heart_sticker_found
                                    else f"检测到 {sticker_cnt} 个表情项（首屏未见名为「比心」的描述文本）"
                                ),
                            }
                        )
                    else:
                        heart_sticker_found = False
                        items.append(
                            {
                                "key": "STICKER_ITEM",
                                "label": "表情项与「比心」核验",
                                "stage": "sticker",
                                "status": "missing",
                                "matched_selector": None,
                                "count": 0,
                                "detail": (
                                    "STICKER_ITEM 选择器语法异常或无法查询，请核对定位词写法"
                                    if sticker_query_err
                                    else "表情面板已打开，但未匹配到 STICKER_ITEM 表情项节点"
                                ),
                            }
                        )
            finally:
                await self._restore_composer()

        return {
            "sample_conversation": sample_conversation,
            "heart_sticker_found": heart_sticker_found,
            "items": items,
        }


async def read_self_nickname(page) -> str | None:
    """登录后读取当前抖音身份昵称（M8 后续增强）。

    数据源为 localStorage 的 user_info（登录态写入，比 DOM class 稳定、
    不受页面改版影响）；只提取 nickname 字段，其余信息一律不读取。
    未登录 / 键不存在 / 结构变化 / 解析失败一律返回 None（纯展示用途，
    绝不影响登录判定与发送链路）。
    """
    try:
        raw = await page.evaluate(
            "() => { try { return localStorage.getItem('user_info'); }"
            " catch { return null; } }"
        )
        if not raw:
            return None
        data = json.loads(raw)
        if isinstance(data, dict):
            nickname = data.get("nickname")
            if isinstance(nickname, str) and nickname.strip():
                return nickname.strip()
    except Exception:  # noqa: BLE001 - 展示性信息，任何失败都静默降级
        return None
    return None


async def read_qr_data_url(page) -> str | None:
    """登录弹窗中的二维码图片 data URL（M8-4 截图扫码的数据源）。

    二维码在页面里是 img[src^="data:image/png;base64,..."]（约 178px 见方）。
    用「data:image 前缀 + 边长 120-260」的结构启发式定位，不依赖被混淆的
    class 名；找不到或结构变化返回 None（调用方退回整页截图兜底）。
    """
    try:
        result = await page.evaluate(
            """() => {
              for (const img of document.querySelectorAll('img')) {
                const src = img.src || '';
                if (!src.startsWith('data:image')) continue;
                const r = img.getBoundingClientRect();
                if (r.width >= 120 && r.width <= 260 && r.height >= 120 && r.height <= 260) {
                  return src;
                }
              }
              return null;
            }"""
        )
        if isinstance(result, str) and result.startswith("data:image/png;base64,"):
            return result
    except Exception:  # noqa: BLE001 - 展示性数据，任何失败都静默降级
        return None
    return None
