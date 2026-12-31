package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle
import java.util.Locale

object DouyinJsScripts {

    const val DEFAULT_BRIDGE_NAME = "FlameBridge"

    /**
     * 抖音 Slate 编辑器发送后或空状态常残留空白与零宽字符（U+200B/200C/200D/FEFF），
     * 写入前空检、写入后强校验与气泡文本比对统一先经本正则清洗。
     */
    const val ZERO_WIDTH_REGEX_PATTERN = """[\s\u200B\u200C\u200D\uFEFF]+"""
    val ZERO_WIDTH_REGEX = Regex(ZERO_WIDTH_REGEX_PATTERN)

    fun stripBlankAndZeroWidth(text: String?): String =
        if (text.isNullOrEmpty()) "" else ZERO_WIDTH_REGEX.replace(text, "")

    internal fun jsStringLiteral(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '<' -> sb.append("\\u003C")
                '>' -> sb.append("\\u003E")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    internal fun jsStringArrayLiteral(values: List<String>): String =
        values.joinToString(prefix = "[", postfix = "]", separator = ",") { jsStringLiteral(it) }

    private fun editorSelectors(bundle: SelectorBundle): List<String> =
        (listOf(bundle.chatEditor) + bundle.chatEditorSelectors).distinct()

    private fun searchInputSelectors(bundle: SelectorBundle): List<String> =
        (bundle.searchInputs + listOf(bundle.searchInput)).distinct()

    private const val VISIBILITY_HELPERS_JS = """
        function __flameIsVisible(el) {
          if (!el) return false;
          var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
          if (!r || r.width <= 0 || r.height <= 0) return false;
          var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
          if (st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0')) return false;
          return true;
        }
        function __flameIsEffectivelyVisible(el) {
          if (!__flameIsVisible(el) || el.closest('[hidden],[inert],[aria-hidden="true"]')) return false;
          for (var p = el.parentElement; p; p = p.parentElement) {
            var st = window.getComputedStyle(p);
            if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
          }
          return true;
        }
        function __flameUniqueVisible(selector) {
          var els = Array.from(document.querySelectorAll(selector)).filter(__flameIsEffectivelyVisible);
          return els.length === 1 ? els[0] : null;
        }
    """

    private const val DOM_HELPERS_JS = """
        $VISIBILITY_HELPERS_JS
        function __flameResolveClickTarget(el, preferImgChild) {
          if (!el) return null;
          try { el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (_) {}
          var anchor = el;
          if (preferImgChild && el.querySelectorAll) {
            try {
              var imgs = el.querySelectorAll('img');
              for (var i = 0; i < imgs.length; i++) {
                if (__flameIsVisible(imgs[i])) {
                  anchor = imgs[i];
                  break;
                }
              }
            } catch (_) {}
          }
          try {
            var rect = anchor.getBoundingClientRect ? anchor.getBoundingClientRect() : null;
            if (rect && rect.width > 0 && rect.height > 0 && document.elementFromPoint) {
              var hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
              if (hit && el.contains(hit)) return hit;
            }
          } catch (_) {}
          return anchor;
        }
        function __flameDispatchClick(el) {
          if (!el) return false;
          try { el.scrollIntoView({ block: 'nearest' }); } catch (_) {}
          var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { left: 0, top: 0, width: 0, height: 0 };
          var cx = rect.left + rect.width / 2;
          var cy = rect.top + rect.height / 2;
          var overOpts = {
            bubbles: true, cancelable: false, composed: true, view: window,
            button: 0, buttons: 0, clientX: cx, clientY: cy,
            pointerId: 1, pointerType: 'mouse', isPrimary: true
          };
          var downOpts = {
            bubbles: true, cancelable: true, composed: true, view: window,
            button: 0, buttons: 1, detail: 1, clientX: cx, clientY: cy,
            pointerId: 1, pointerType: 'mouse', isPrimary: true
          };
          var upOpts = {
            bubbles: true, cancelable: true, composed: true, view: window,
            button: 0, buttons: 0, detail: 1, clientX: cx, clientY: cy,
            pointerId: 1, pointerType: 'mouse', isPrimary: true
          };
          try { if (typeof el.focus === 'function') el.focus(); } catch (_) {}
          try { el.dispatchEvent(new PointerEvent('pointerover', overOpts)); } catch (_) {}
          try { el.dispatchEvent(new PointerEvent('pointerenter', overOpts)); } catch (_) {}
          try { el.dispatchEvent(new PointerEvent('pointerdown', downOpts)); } catch (_) {}
          try { el.dispatchEvent(new MouseEvent('mousedown', downOpts)); } catch (_) {}
          try { el.dispatchEvent(new PointerEvent('pointerup', upOpts)); } catch (_) {}
          try { el.dispatchEvent(new MouseEvent('mouseup', upOpts)); } catch (_) {}
          var clickSent = false;
          try {
            el.dispatchEvent(new MouseEvent('click', upOpts));
            clickSent = true;
          } catch (_) {}
          if (!clickSent) {
            try { if (typeof el.click === 'function') el.click(); } catch (_) {}
          }
          return true;
        }
        function __flameFirstVisible(selectors) {
          for (var i = 0; i < selectors.length; i++) {
            try {
              var list = document.querySelectorAll(selectors[i]);
              for (var j = 0; j < list.length; j++) {
                if (__flameIsVisible(list[j])) return { selector: selectors[i], el: list[j] };
              }
            } catch (_) {}
          }
          return null;
        }
        function __flameFirstNonEmptyLine(text) {
          var lines = String(text || '').split(/\r?\n/);
          for (var i = 0; i < lines.length; i++) {
            var trimmed = lines[i].trim();
            if (trimmed) return trimmed;
          }
          return null;
        }
    """

    private const val SEND_CONFIRM_HELPERS_JS = """
        function __flameIsInQuoteSubtree(el, stopAt) {
          var quoteSel = '[class*="quote" i],[class*="reply" i],[class*="refer" i],[class*="replied" i],[class*="refmsg" i],[data-quote],[data-reply],blockquote';
          for (var cur = el; cur && cur !== stopAt; cur = cur.parentElement) {
            if (cur.nodeType === 1 && cur.matches && cur.matches(quoteSel)) return true;
          }
          return false;
        }
        function __flameOwnContent(box, contentSelector) {
          if (!box) return null;
          var boxCls = String(box.className || '');
          if (box.getAttribute && box.getAttribute('data-is-from-me') === 'false') return null;
          if (/isFromOther|isOther|incoming/i.test(boxCls) && boxCls.indexOf('isFromMe') === -1) return null;
          var allContents = box.querySelectorAll(contentSelector);
          var contents = [];
          for (var t = 0; t < allContents.length; t++) {
            var cand = allContents[t];
            if (__flameIsInQuoteSubtree(cand, box)) continue;
            var nested = false;
            for (var p = cand.parentElement; p && p !== box; p = p.parentElement) {
              if (p.matches && p.matches(contentSelector)) {
                nested = true;
                break;
              }
            }
            if (!nested) contents.push(cand);
          }
          var ownContent = null;
          for (var c = 0; c < contents.length; c++) {
            if (String(contents[c].className || '').indexOf('isFromMe') !== -1) {
              ownContent = contents[c];
              break;
            }
          }
          if (!ownContent && String(box.className || '').indexOf('isFromMe') !== -1) {
            ownContent = contents.length ? contents[0] : box;
          }
          return __flameIsEffectivelyVisible(ownContent) ? ownContent : null;
        }
        function __flameIsSending(box) {
          var busy = '[class*="sending" i],[class*="loading" i],[role="progressbar"],[aria-busy="true"],.semi-spin';
          return box.matches(busy) || Array.from(box.querySelectorAll(busy)).some(__flameIsEffectivelyVisible);
        }
        function __flameFailureMarkers(selectors) {
          if (!selectors.length) return [];
          return Array.from(document.querySelectorAll(selectors.join(','))).filter(__flameIsEffectivelyVisible);
        }
        // 只在当前页面持有引用。旧消息重绘后仍可按 data-message-id 排除，切换会话即停止确认。
        function __flameCaptureRows(boxSelector, titleSelector, failures, allowModal) {
          function header() {
            var visible = __flameUniqueVisible(titleSelector);
            if (visible || !allowModal) return visible;
            // 上传弹窗可能临时隐藏聊天区域，此时也只接受唯一的标题节点。
            var all = document.querySelectorAll(titleSelector);
            return all.length === 1 ? all[0] : null;
          }
          function titleOf(el) {
            return el && __flameFirstNonEmptyLine(el.innerText || el.textContent);
          }
          function messageId(row) {
            if (!row) return null;
            var directId = row.getAttribute && row.getAttribute('data-message-id');
            if (directId) return directId;
            var ancestor = row.closest && row.closest('[data-message-id]');
            if (ancestor) return ancestor.getAttribute('data-message-id');
            var inner = row.querySelectorAll ? row.querySelectorAll('[data-message-id]') : [];
            var found = null;
            for (var i = 0; i < inner.length; i++) {
              var node = inner[i];
              if (__flameIsInQuoteSubtree(node, row)) continue;
              var insideNestedBox = false;
              for (var p = node.parentElement; p && p !== row; p = p.parentElement) {
                if (p.matches && p.matches(boxSelector)) {
                  insideNestedBox = true;
                  break;
                }
              }
              if (insideNestedBox) continue;
              var val = node.getAttribute('data-message-id');
              if (!val) continue;
              if (found && found !== val) return null;
              found = val;
            }
            return found;
          }
          var initial = header();
          var title = titleOf(initial);
          if (!title) return null;
          var headers = new WeakSet([initial]);
          var nodes = new WeakSet();
          var ids = new Set();
          function rememberRows() {
            document.querySelectorAll(boxSelector).forEach(function (row) {
              nodes.add(row);
              var id = messageId(row);
              if (id) ids.add(id);
            });
          }
          rememberRows();
          return {
            failures: new WeakSet(failures),
            rememberRows: rememberRows,
            messageId: messageId,
            knownId: function (id) { return ids.has(id); },
            sameChat: function () {
              var current = header();
              return headers.has(current) && titleOf(current) === title;
            },
            isNew: function (row) { return !nodes.has(row) && !ids.has(messageId(row)); }
          };
        }
        function __flameNewFailure(before, failures) {
          return failures.some(function (marker) { return !before.failures.has(marker); });
        }
        function __flameSendNetwork(since, includeUploads) {
          var state = { ok: false, pending: false, failed: false };
          if (!since) return state;
          var sources = [];
          if (Array.isArray(window.__flameNetEvents)) sources.push(window.__flameNetEvents);
          if (Array.isArray(window.__flameSendEvents)) sources.push(window.__flameSendEvents);
          var seen = typeof Set !== 'undefined' ? new Set() : null;
          for (var s = 0; s < sources.length; s++) {
            var events = sources[s];
            for (var n = 0; n < events.length; n++) {
              var ev = events[n];
              if (!ev || typeof ev.t !== 'number' || ev.t < since) continue;
              if (seen) {
                if (seen.has(ev)) continue;
                seen.add(ev);
              }
              var host = String(ev.host || '').toLowerCase();
              var path = String(ev.path || '').toLowerCase();
              var send = path.indexOf('/message/send') !== -1;
              var upload = includeUploads && ev.method !== 'GET' && (path.indexOf('/upload') !== -1 ||
                host.indexOf('tos-') !== -1 || (host + path).indexOf('imagex') !== -1);
              if (!send && !upload) continue;
              if (typeof ev.status !== 'number' || ev.status === 0) state.pending = true;
              else if (ev.status < 200 || ev.status >= 300) state.failed = true;
              else if (send) state.ok = true;
            }
          }
          return state;
        }
    """

    private const val IMAGE_MODAL_DISCOVERY_HELPERS_JS = """
        function __flameIsModalTrulyVisible(el) {
          if (!__flameIsVisible(el)) return false;
          var cur = el;
          var depth = 0;
          while (cur && cur !== document.documentElement && depth < 12) {
            if (cur.getAttribute && cur.getAttribute('aria-hidden') === 'true') return false;
            var st = window.getComputedStyle ? window.getComputedStyle(cur) : null;
            if (st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0')) return false;
            cur = cur.parentElement;
            depth++;
          }
          return true;
        }
        function __flameModalZIndex(el) {
          var maxZ = 0;
          var cur = el;
          var depth = 0;
          while (cur && cur !== document.body && cur !== document.documentElement && depth < 6) {
            var st = window.getComputedStyle ? window.getComputedStyle(cur) : null;
            if (st && st.zIndex && st.zIndex !== 'auto') {
              var parsed = parseInt(st.zIndex, 10);
              if (!isNaN(parsed) && parsed > maxZ) maxZ = parsed;
            }
            cur = cur.parentElement;
            depth++;
          }
          return maxZ;
        }
        function __flameFindTopVisibleModal() {
          var all = [];
          try {
            all = Array.from(document.querySelectorAll('.semi-modal, [role="dialog"]'));
          } catch (_) {}
          var visible = [];
          for (var i = 0; i < all.length; i++) {
            if (__flameIsModalTrulyVisible(all[i])) {
              visible.push({ el: all[i], idx: i, z: __flameModalZIndex(all[i]) });
            }
          }
          if (!visible.length) {
            return { topModal: null, modalCount: all.length, visibleModalCount: 0 };
          }
          var best = visible[0];
          for (var v = 1; v < visible.length; v++) {
            var cand = visible[v];
            if (cand.z > best.z || (cand.z === best.z && cand.idx >= best.idx)) {
              best = cand;
            }
          }
          return { topModal: best.el, modalCount: all.length, visibleModalCount: visible.length };
        }
        function __flameNormButtonText(el) {
          return String((el && (el.innerText || el.textContent)) || '')
            .replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, ' ')
            .trim();
        }
    """

    private const val IMAGE_MODAL_SEND_HELPERS_JS = """
        function __flameIsDisabledButton(btn) {
          if (!btn) return true;
          if (btn.disabled) return true;
          if (btn.getAttribute && btn.getAttribute('aria-disabled') === 'true') return true;
          var cls = String(btn.className || '');
          return cls.indexOf('semi-button-disabled') !== -1;
        }
        function __flameFindImageModalSendButton(topModal, sendSelectors) {
          if (!topModal) return null;
          var sendRegex = /^发送(?:\s*[（(]\d+[)）])?$/;
          for (var i = 0; i < sendSelectors.length; i++) {
            var sel = sendSelectors[i];
            try {
              var candidates = document.querySelectorAll(sel);
              for (var j = 0; j < candidates.length; j++) {
                var c = candidates[j];
                if (!topModal.contains(c) || !__flameIsVisible(c)) continue;
                var txt = __flameNormButtonText(c);
                if (txt === '取消') continue;
                return {
                  el: c,
                  method: 'selector',
                  selector: sel,
                  text: txt,
                  enabled: !__flameIsDisabledButton(c)
                };
              }
            } catch (_) {}
          }
          var buttons = [];
          try {
            buttons = Array.from(topModal.querySelectorAll('button, [role="button"]'));
          } catch (_) {}
          for (var b = 0; b < buttons.length; b++) {
            var btn = buttons[b];
            if (!__flameIsVisible(btn)) continue;
            var btnText = __flameNormButtonText(btn);
            if (sendRegex.test(btnText)) {
              return {
                el: btn,
                method: 'text_regex',
                selector: null,
                text: btnText,
                enabled: !__flameIsDisabledButton(btn)
              };
            }
          }
          return null;
        }
    """

    fun buildIdentityCaptureDocumentStartJs(bridgeName: String = DEFAULT_BRIDGE_NAME): String =
        buildDocumentStartJs(bridgeName = bridgeName, captureLoginQr = false)

    fun buildLoginCaptureDocumentStartJs(bridgeName: String = DEFAULT_BRIDGE_NAME): String =
        buildDocumentStartJs(bridgeName = bridgeName, captureLoginQr = true)

    private fun buildDocumentStartJs(
        bridgeName: String,
        captureLoginQr: Boolean,
    ): String {
        val bridgeExpr = jsStringLiteral(bridgeName)
        val qrHookDecl = if (captureLoginQr) {
            """
                var QR_CODE_PATHS = ['/passport/web/get_qrcode'];
                var QR_STATUS_PATHS = ['/passport/web/check_qrconnect'];
                var __flameLastQrPollAt = 0;
                function emitQrCodePayload(rawText) {
                  try {
                    if (typeof rawText !== 'string' || !rawText) return;
                    var bridge = getBridge();
                    if (bridge && typeof bridge.onQrCodePayload === 'function') {
                      bridge.onQrCodePayload(rawText);
                    }
                  } catch (_) {}
                }
                function emitQrStatusPayload(rawText) {
                  try {
                    if (typeof rawText !== 'string' || !rawText) return;
                    if (rawText.indexOf('confirmed') === -1 && rawText.indexOf('expired') === -1) {
                      __flameLastQrPollAt = Date.now();
                    } else {
                      __flameLastQrPollAt = 0;
                    }
                    var bridge = getBridge();
                    if (bridge && typeof bridge.onQrStatusPayload === 'function') {
                      bridge.onQrStatusPayload(rawText);
                    }
                  } catch (_) {}
                }
            """.trimIndent()
        } else {
            """
                var QR_CODE_PATHS = [];
                var QR_STATUS_PATHS = [];
                function emitQrCodePayload() {}
                function emitQrStatusPayload() {}
            """.trimIndent()
        }
        val visibilityKeepAliveJs = if (captureLoginQr) {
            """
                try {
                  Object.defineProperty(Document.prototype, 'hidden', {
                    get: function () { return false; },
                    configurable: true
                  });
                  Object.defineProperty(Document.prototype, 'visibilityState', {
                    get: function () { return 'visible'; },
                    configurable: true
                  });
                  Document.prototype.hasFocus = function () { return true; };
                } catch (_) {}
                try {
                  if (!window.__flameKeepAliveGuardsInstalled) {
                    window.__flameKeepAliveGuardsInstalled = true;
                    window.__flameKeepAliveActive = false;
                    var suppressBgEvent = function (ev) {
                      if (window.__flameKeepAliveActive && ev && typeof ev.stopImmediatePropagation === 'function') {
                        ev.stopImmediatePropagation();
                      }
                    };
                    document.addEventListener('visibilitychange', suppressBgEvent, true);
                    window.addEventListener('blur', suppressBgEvent, true);
                    window.addEventListener('pagehide', suppressBgEvent, true);

                    var origSetTimeout = window.setTimeout;
                    if (typeof origSetTimeout === 'function') {
                      window.setTimeout = function (fn, delay) {
                        var nextDelay = delay;
                        try {
                          if (window.__flameKeepAliveActive &&
                              typeof __flameLastQrPollAt === 'number' &&
                              __flameLastQrPollAt > 0 &&
                              (Date.now() - __flameLastQrPollAt) <= 220 &&
                              typeof delay === 'number' &&
                              delay >= 1100 &&
                              delay <= 12000) {
                            nextDelay = 850;
                          }
                        } catch (_) {}
                        var args = Array.prototype.slice.call(arguments);
                        args[1] = nextDelay;
                        return origSetTimeout.apply(this, args);
                      };
                    }
                  }
                } catch (_) {}
            """.trimIndent()
        } else {
            ""
        }
        return """
            (function () {
              'use strict';
              try {
                try {
                  Object.defineProperty(Navigator.prototype, 'platform', {
                    get: function () { return 'Win32'; },
                    configurable: true
                  });
                } catch (_) {}

                $visibilityKeepAliveJs

                try {
                  var ua = String(navigator.userAgent || '');
                  var m = /Chrome\/(\d+(?:\.\d+)*)/.exec(ua);
                  var fullVer = (m && m[1]) ? m[1] : '135.0.0.0';
                  var major = fullVer.split('.')[0] || '135';
                  var fakeUAData = {
                    brands: [
                      { brand: 'Not-A.Brand', version: '99' },
                      { brand: 'Chromium', version: major },
                      { brand: 'Google Chrome', version: major }
                    ],
                    mobile: false,
                    platform: 'Windows',
                    getHighEntropyValues: function (hints) {
                      var res = {
                        brands: fakeUAData.brands,
                        mobile: false,
                        platform: 'Windows',
                        platformVersion: '15.0.0',
                        architecture: 'x86',
                        bitness: '64',
                        model: '',
                        uaFullVersion: fullVer
                      };
                      if (Array.isArray(hints) && hints.length) {
                        var picked = { brands: fakeUAData.brands, mobile: false, platform: 'Windows' };
                        for (var i = 0; i < hints.length; i++) {
                          var h = hints[i];
                          if (Object.prototype.hasOwnProperty.call(res, h)) {
                            picked[h] = res[h];
                          }
                        }
                        return Promise.resolve(picked);
                      }
                      return Promise.resolve(res);
                    },
                    toJSON: function () {
                      return { brands: fakeUAData.brands, mobile: false, platform: 'Windows' };
                    }
                  };
                  Object.defineProperty(Navigator.prototype, 'userAgentData', {
                    get: function () { return fakeUAData; },
                    configurable: true
                  });
                } catch (_) {}

                if (window.__flameBridgeCaptureInstalled) {
                  return;
                }
                window.__flameBridgeCaptureInstalled = true;

                var BRIDGE_NAME = $bridgeExpr;
                var IDENTITY_PATHS = [
                  '/aweme/v1/web/im/user/info',
                  '/aweme/v1/web/user/profile/other',
                  '/aweme/v1/web/user/profile/scene'
                ];
                var PROTO_PATHS = [
                  '/v1/message/get_message_by_init',
                  '/v2/message/get_by_user_init',
                  '/v1/message/get_message_by_user',
                  '/v1/conversation/get_info_v2',
                  '/v1/conversation/get_info_list_v2',
                  '/v2/conversation/get_info_list',
                  '/v1/conversation/get_user_conversation_list',
                  '/v1/conversation/get_info'
                ];
                $qrHookDecl

                function getBridge() {
                  try {
                    return window[BRIDGE_NAME] || null;
                  } catch (_) {
                    return null;
                  }
                }

                function extractPath(rawUrl) {
                  try {
                    var u = new URL(String(rawUrl || ''), window.location.origin);
                    return u.pathname || '';
                  } catch (_) {
                    return '';
                  }
                }

                function matchPath(path, candidates) {
                  if (!path) return null;
                  for (var i = 0; i < candidates.length; i++) {
                    if (path.indexOf(candidates[i]) !== -1) return candidates[i];
                  }
                  return null;
                }

                function parseJsonPreservingLargeIds(txt) {
                  if (typeof txt !== 'string' || !txt) return null;
                  var safe = txt.replace(/"(?:\\.|[^"\\])*"|([:\[,]\s*)(-?\d{16,})(?=\s*[,}\]])/g, function (m, pre, num) {
                    return num ? (pre + '"' + num + '"') : m;
                  });
                  return JSON.parse(safe);
                }

                function pickStr(obj, keys) {
                  for (var i = 0; i < keys.length; i++) {
                    var val = obj[keys[i]];
                    if (typeof val === 'string' && val.trim()) return val.trim();
                    if (typeof val === 'bigint') return val.toString();
                    if (typeof val === 'number' && Number.isSafeInteger(val)) return String(val);
                  }
                  return null;
                }

                function extractMinimalIdentityRecords(root) {
                  if (!root || typeof root !== 'object') return [];
                  var out = [];
                  var stack = [root];
                  var visited = 0;
                  var seen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
                  while (stack.length > 0 && visited < 4000) {
                    var cur = stack.pop();
                    if (!cur || typeof cur !== 'object') continue;
                    if (seen) {
                      if (seen.has(cur)) continue;
                      seen.add(cur);
                    }
                    visited++;
                    if (Array.isArray(cur)) {
                      for (var i = 0; i < cur.length; i++) {
                        if (cur[i] && typeof cur[i] === 'object') stack.push(cur[i]);
                      }
                      continue;
                    }
                    var secUid = pickStr(cur, ['sec_uid', 'sec_user_id', 'secUid', 'secUserId']);
                    var uid = pickStr(cur, ['uid', 'user_id', 'userId']);
                    if (secUid || uid) {
                      out.push({
                        sec_uid: secUid,
                        uid: uid,
                        unique_id: pickStr(cur, ['unique_id', 'uniqueId']),
                        short_id: pickStr(cur, ['short_id', 'shortId']),
                        nickname: pickStr(cur, ['nickname', 'nickName']),
                        remark_name: pickStr(cur, ['remark_name', 'remarkName'])
                      });
                    }
                    var keys = Object.keys(cur);
                    for (var k = 0; k < keys.length; k++) {
                      var child = cur[keys[k]];
                      if (child && typeof child === 'object') stack.push(child);
                    }
                  }
                  return out;
                }

                function emitIdentityPayload(payload) {
                  try {
                    var bridge = getBridge();
                    if (!bridge || typeof bridge.onIdentityRecords !== 'function') return;
                    var records = extractMinimalIdentityRecords(payload);
                    if (records.length > 0) {
                      bridge.onIdentityRecords(JSON.stringify(records));
                    }
                  } catch (_) {}
                }

                function arrayBufferToBase64Chunked(buffer) {
                  if (!buffer) return '';
                  var bytes = null;
                  if (buffer instanceof ArrayBuffer) {
                    bytes = new Uint8Array(buffer);
                  } else if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(buffer)) {
                    bytes = new Uint8Array(buffer.buffer, buffer.byteOffset, buffer.byteLength);
                  }
                  if (!bytes || !bytes.length) return '';
                  var chunkSize = 0x8000;
                  var chunks = [];
                  for (var i = 0; i < bytes.length; i += chunkSize) {
                    var sub = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
                    chunks.push(String.fromCharCode.apply(null, sub));
                  }
                  return btoa(chunks.join(''));
                }

                var PROTO_BRIDGE_CHUNK_SIZE = 96 * 1024;
                var protoTxSeq = 0;
                window.__flameProtoInFlight = 0;
                window.__flameLastProtoAt = 0;

                function markProtoStart() {
                  window.__flameProtoInFlight = (window.__flameProtoInFlight || 0) + 1;
                }
                function markProtoEnd() {
                  window.__flameProtoInFlight = Math.max(0, (window.__flameProtoInFlight || 1) - 1);
                  window.__flameLastProtoAt = Date.now();
                }

                function emitProtoBuffer(buffer) {
                  try {
                    var bridge = getBridge();
                    if (!bridge) return;
                    var b64 = arrayBufferToBase64Chunked(buffer);
                    if (!b64) return;
                    if (b64.length > PROTO_BRIDGE_CHUNK_SIZE && typeof bridge.onInitProtoChunk === 'function') {
                      protoTxSeq += 1;
                      var txId = String(Date.now()) + '_' + String(protoTxSeq);
                      var total = Math.ceil(b64.length / PROTO_BRIDGE_CHUNK_SIZE);
                      for (var idx = 0; idx < total; idx++) {
                        var part = b64.slice(idx * PROTO_BRIDGE_CHUNK_SIZE, (idx + 1) * PROTO_BRIDGE_CHUNK_SIZE);
                        bridge.onInitProtoChunk(txId, idx, total, part);
                      }
                    } else if (typeof bridge.onInitProtoBase64 === 'function') {
                      bridge.onInitProtoBase64(b64);
                    }
                  } catch (_) {}
                }

                var NET_EVENTS_LIMIT = 40;
                var SEND_EVENTS_LIMIT = 512;
                var netEvents = window.__flameNetEvents;
                if (!Array.isArray(netEvents)) {
                  netEvents = [];
                  window.__flameNetEvents = netEvents;
                }
                var sendEvents = window.__flameSendEvents;
                if (!Array.isArray(sendEvents)) {
                  sendEvents = [];
                  window.__flameSendEvents = sendEvents;
                }

                function isSendOrUploadEntry(entry) {
                  if (!entry) return false;
                  var host = String(entry.host || '').toLowerCase();
                  var path = String(entry.path || '').toLowerCase();
                  if (path.indexOf('/message/send') !== -1) return true;
                  return entry.method !== 'GET' && (path.indexOf('/upload') !== -1 ||
                    host.indexOf('tos-') !== -1 || (host + path).indexOf('imagex') !== -1);
                }

                function notifyStickerNet(entry) {
                  try {
                    var sticker = window.__flameMediaBefore && window.__flameMediaBefore.sticker;
                    if (sticker && typeof sticker.onNetEvent === 'function') {
                      sticker.onNetEvent(entry);
                    }
                  } catch (_) {}
                }

                function sanitizeNetTarget(rawUrl) {
                  try {
                    var u = new URL(String(rawUrl || ''), window.location.origin);
                    var host = String(u.host || '').toLowerCase();
                    var rawPath = String(u.pathname || '');
                    var lower = (host + rawPath).toLowerCase();
                    var interesting = lower.indexOf('upload') !== -1 ||
                      lower.indexOf('tos') !== -1 ||
                      lower.indexOf('imagex') !== -1 ||
                      lower.indexOf('/im/') !== -1 ||
                      lower.indexOf('imapi') !== -1 ||
                      lower.indexOf('conversation') !== -1 ||
                      lower.indexOf('message') !== -1 ||
                      lower.indexOf('send') !== -1 ||
                      lower.indexOf('media') !== -1;
                    if (!interesting) return null;
                    var segs = rawPath.split('/').filter(Boolean).slice(0, 4).map(function (seg) {
                      if (seg.length > 24 || /^\d{6,}$/.test(seg)) return '<id>';
                      return seg;
                    });
                    return { host: host, path: '/' + segs.join('/') };
                  } catch (_) {
                    return null;
                  }
                }

                function recordNetStart(kind, method, rawUrl) {
                  var target = sanitizeNetTarget(rawUrl);
                  if (!target) return null;
                  var entry = {
                    t: Date.now(),
                    kind: kind,
                    method: String(method || 'GET').toUpperCase().slice(0, 8),
                    host: target.host,
                    path: target.path,
                    status: 0
                  };
                  netEvents.push(entry);
                  if (netEvents.length > NET_EVENTS_LIMIT) {
                    netEvents.splice(0, netEvents.length - NET_EVENTS_LIMIT);
                  }
                  if (isSendOrUploadEntry(entry)) {
                    sendEvents.push(entry);
                    if (sendEvents.length > SEND_EVENTS_LIMIT) {
                      sendEvents.splice(0, sendEvents.length - SEND_EVENTS_LIMIT);
                    }
                    notifyStickerNet(entry);
                  }
                  return entry;
                }

                function recordNetStatus(entry, status) {
                  if (!entry) return;
                  entry.status = status;
                  if (isSendOrUploadEntry(entry)) {
                    notifyStickerNet(entry);
                  }
                }

                if (typeof window.fetch === 'function') {
                  var origFetch = window.fetch;
                  window.fetch = function (input, init) {
                    var rawUrl = '';
                    var method = 'GET';
                    try {
                      rawUrl = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                      method = (init && init.method) || (input && input.method) || 'GET';
                    } catch (_) {}
                    var path = extractPath(rawUrl);
                    var idMatch = matchPath(path, IDENTITY_PATHS);
                    var protoMatch = matchPath(path, PROTO_PATHS);
                    var qrCodeMatch = matchPath(path, QR_CODE_PATHS);
                    var qrStatusMatch = matchPath(path, QR_STATUS_PATHS);
                    var netEntry = recordNetStart('fetch', method, rawUrl);
                    if (protoMatch) markProtoStart();
                    var promise = origFetch.apply(this, arguments);
                    if (protoMatch) {
                      try {
                        promise.then(function () { markProtoEnd(); }, function () { markProtoEnd(); });
                      } catch (_) {
                        markProtoEnd();
                      }
                    }
                    if (netEntry) {
                      try {
                        promise.then(function (resp) {
                          try { recordNetStatus(netEntry, (resp && typeof resp.status === 'number') ? resp.status : -2); } catch (_) {}
                        }).catch(function () {
                          try { recordNetStatus(netEntry, -1); } catch (_) {}
                        });
                      } catch (_) {}
                    }
                    if (idMatch || protoMatch || qrCodeMatch || qrStatusMatch) {
                      try {
                        promise.then(function (resp) {
                          try {
                            if (!resp || typeof resp.clone !== 'function') return;
                            var cloned = resp.clone();
                            if (idMatch) {
                              cloned.text().then(function (txt) {
                                emitIdentityPayload(parseJsonPreservingLargeIds(txt));
                              }).catch(function () {});
                            } else if (protoMatch) {
                              cloned.arrayBuffer().then(function (buf) {
                                emitProtoBuffer(buf);
                              }).catch(function () {});
                            } else if (qrCodeMatch) {
                              cloned.text().then(function (txt) {
                                emitQrCodePayload(txt);
                              }).catch(function () {});
                            } else if (qrStatusMatch) {
                              cloned.text().then(function (txt) {
                                emitQrStatusPayload(txt);
                              }).catch(function () {});
                            }
                          } catch (_) {}
                        }).catch(function () {});
                      } catch (_) {}
                    }
                    return promise;
                  };
                }

                if (typeof XMLHttpRequest !== 'undefined' && XMLHttpRequest.prototype) {
                  var origOpen = XMLHttpRequest.prototype.open;
                  var origSend = XMLHttpRequest.prototype.send;
                  XMLHttpRequest.prototype.open = function (method, url) {
                    try {
                      this.__flameMethod = method ? String(method) : 'GET';
                      this.__flameUrl = url ? String(url) : '';
                    } catch (_) {}
                    return origOpen.apply(this, arguments);
                  };
                  XMLHttpRequest.prototype.send = function () {
                    try {
                      var rawUrl = this.__flameUrl || '';
                      var path = extractPath(rawUrl);
                      var idMatch = matchPath(path, IDENTITY_PATHS);
                      var protoMatch = matchPath(path, PROTO_PATHS);
                      var qrCodeMatch = matchPath(path, QR_CODE_PATHS);
                      var qrStatusMatch = matchPath(path, QR_STATUS_PATHS);
                      var netEntry = recordNetStart('xhr', this.__flameMethod || 'GET', rawUrl);
                      if (netEntry) {
                        this.addEventListener('load', function () {
                          try { recordNetStatus(netEntry, typeof this.status === 'number' ? this.status : -2); } catch (_) {}
                        });
                        this.addEventListener('error', function () {
                          try { recordNetStatus(netEntry, -1); } catch (_) {}
                        });
                        this.addEventListener('abort', function () {
                          try { recordNetStatus(netEntry, -3); } catch (_) {}
                        });
                      }
                      if ((idMatch || protoMatch || qrCodeMatch || qrStatusMatch) && !this.__flameBridgeHooked) {
                        this.__flameBridgeHooked = true;
                        if (protoMatch) {
                          markProtoStart();
                          var protoDone = false;
                          var finishProtoXhr = function () {
                            if (!protoDone) {
                              protoDone = true;
                              markProtoEnd();
                            }
                          };
                          this.addEventListener('loadend', finishProtoXhr);
                          this.addEventListener('error', finishProtoXhr);
                          this.addEventListener('abort', finishProtoXhr);
                        }
                        this.addEventListener('load', function () {
                          try {
                            if (idMatch) {
                              if ((!this.responseType || this.responseType === 'text') && typeof this.responseText === 'string' && this.responseText) {
                                emitIdentityPayload(parseJsonPreservingLargeIds(this.responseText));
                              } else if (this.responseType === 'json' && this.response) {
                                emitIdentityPayload(this.response);
                              }
                            } else if (protoMatch) {
                              if (this.response instanceof ArrayBuffer) {
                                emitProtoBuffer(this.response);
                              } else if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(this.response)) {
                                emitProtoBuffer(this.response);
                              } else if (this.responseType === 'blob' && this.response && typeof this.response.arrayBuffer === 'function') {
                                this.response.arrayBuffer().then(function (buf) {
                                  emitProtoBuffer(buf);
                                }).catch(function () {});
                              }
                            } else if (qrCodeMatch || qrStatusMatch) {
                              var rawBody = null;
                              if (this.responseType === 'json' && this.response) {
                                rawBody = JSON.stringify(this.response);
                              } else if ((!this.responseType || this.responseType === 'text') && typeof this.responseText === 'string') {
                                rawBody = this.responseText;
                              }
                              if (rawBody) {
                                if (qrCodeMatch) emitQrCodePayload(rawBody);
                                else emitQrStatusPayload(rawBody);
                              }
                            }
                          } catch (_) {}
                        });
                      }
                    } catch (_) {}
                    return origSend.apply(this, arguments);
                  };
                }
              } catch (_) {}
            })();
        """.trimIndent()
    }

    /**
     * 只读读取本次会话自 [sinceEpochMs] 起记录的脱敏上传/IM 网络事件摘要（不含 query、body 或用户标识）。
     */
    fun buildReadRecentUploadNetEventsJs(sinceEpochMs: Long): String = """
        (function () {
          var raw = Array.isArray(window.__flameNetEvents) ? window.__flameNetEvents : [];
          var since = $sinceEpochMs;
          var events = [];
          for (var i = 0; i < raw.length; i++) {
            var e = raw[i];
            if (!e || typeof e.t !== 'number' || e.t < since) continue;
            events.push(
              String(e.kind || '') + ':' +
              String(e.method || '') + ':' +
              String(e.host || '') +
              String(e.path || '') + '=' +
              String(typeof e.status === 'number' ? e.status : 0)
            );
          }
          return { count: events.length, events: events.slice(-16) };
        })();
    """.trimIndent()

    /**
     * 只读读取浏览器 IndexedDB 中缓存的用户身份与群聊会话记录（每个 store 独立闭包与 `ev.target.result`，
     * 彻底避免在循环内共享句柄导致 `InvalidStateError`）。
     * 返回 `{ users: [...], groups: [...] }`，同时通过 bridge 回调通知用户与群聊记录。
     */
    fun buildReadIndexedDbIdentitiesJs(
        bridgeName: String = DEFAULT_BRIDGE_NAME,
        callId: String? = null,
    ): String {
        val bridgeLiteral = jsStringLiteral(bridgeName)
        val callIdLiteral = if (callId != null) jsStringLiteral(callId) else "null"
        return """
            (function () {
              const BRIDGE_NAME = $bridgeLiteral;
              const CALL_ID = $callIdLiteral;

              function notifyResult(payload) {
                const safePayload = payload && typeof payload === 'object'
                  ? {
                      users: Array.isArray(payload.users) ? payload.users : [],
                      groups: Array.isArray(payload.groups) ? payload.groups : []
                    }
                  : { users: [], groups: [] };
                let json = '{"users":[],"groups":[]}';
                try { json = JSON.stringify(safePayload); } catch (_) {}
                try {
                  const bridge = window[BRIDGE_NAME];
                  // IndexedDB 为本地缓存来源，绝不调用实时通道 onIdentityRecords。
                  if (bridge && typeof bridge.onCachedIdentityRecords === 'function' && safePayload.users.length > 0) {
                    bridge.onCachedIdentityRecords(JSON.stringify(safePayload.users));
                  }
                  if (bridge && typeof bridge.onGroupRecords === 'function' && safePayload.groups.length > 0) {
                    bridge.onGroupRecords(JSON.stringify(safePayload.groups));
                  }
                  if (CALL_ID && bridge && typeof bridge.onAsyncResult === 'function') {
                    bridge.onAsyncResult(CALL_ID, json);
                  }
                } catch (_) {}
                return safePayload;
              }

              if (typeof indexedDB === 'undefined' || typeof indexedDB.databases !== 'function') {
                return Promise.resolve(notifyResult({ users: [], groups: [] }));
              }

              function pickStr(v, keys) {
                if (!v || typeof v !== 'object') return null;
                for (let i = 0; i < keys.length; i++) {
                  const val = v[keys[i]];
                  if (typeof val === 'string' && val.trim()) return val.trim();
                  if (typeof val === 'bigint') return val.toString();
                  if (typeof val === 'number' && Number.isSafeInteger(val)) return String(val);
                  if (val && typeof val === 'object' && typeof val.toString === 'function') {
                    try {
                      const s = String(val.toString()).trim();
                      if (s && s !== '[object Object]') return s;
                    } catch (_) {}
                  }
                }
                return null;
              }

              function pickRawField(v, keys) {
                if (!v || typeof v !== 'object') return undefined;
                for (let i = 0; i < keys.length; i++) {
                  if (v[keys[i]] !== undefined && v[keys[i]] !== null) return v[keys[i]];
                }
                return undefined;
              }

              function isValidTitle(raw) {
                if (typeof raw !== 'string') return false;
                const t = raw.trim();
                if (!t || t.length > 80) return false;
                return !/[\x00-\x1F\x7F]/.test(t);
              }

              function extractGroupConversationId(rawId, isExplicitGroup, isExplicitSingle) {
                if (typeof rawId !== 'string') return null;
                const s = rawId.trim();
                if (!s) return null;
                if (isExplicitSingle) return null;
                if (/^\d{15,25}$/.test(s)) {
                  return isExplicitGroup ? s : null;
                }
                const colonMatch = s.match(/^\d{1,4}:(\d+):(\d{15,25})$/);
                if (colonMatch && colonMatch[1] === '2') {
                  return colonMatch[2];
                }
                return null;
              }

              function tryParseJsonObject(raw) {
                if (typeof raw !== 'string') return null;
                const trimmed = raw.trim();
                if (trimmed.length < 2 || trimmed.length > 16384 || trimmed.charAt(0) !== '{') return null;
                try {
                  const safe = trimmed.replace(/"(?:\\.|[^"\\])*"|([:\[,]\s*)(-?\d{16,})(?=\s*[,}\]])/g, function (m, pre, num) {
                    return num ? (pre + '"' + num + '"') : m;
                  });
                  const parsed = JSON.parse(safe);
                  return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null;
                } catch (_) {
                  return null;
                }
              }

              function pickUserRecord(item) {
                if (!item || typeof item !== 'object') return null;
                const v = (item.value && typeof item.value === 'object') ? item.value : item;
                if (!v || typeof v !== 'object') return null;
                const secUid = pickStr(v, ['sec_uid', 'sec_user_id', 'secUid', 'secUserId']);
                const uid = pickStr(v, ['uid', 'user_id', 'userId']);
                if (!secUid && !uid) return null;
                return {
                  sec_uid: secUid,
                  uid: uid,
                  unique_id: pickStr(v, ['unique_id', 'uniqueId']),
                  short_id: pickStr(v, ['short_id', 'shortId']),
                  nickname: pickStr(v, ['nickname', 'nickName']),
                  remark_name: pickStr(v, ['remark_name', 'remarkName'])
                };
              }

              function inspectNodeForGroup(node) {
                if (!node || typeof node !== 'object' || Array.isArray(node)) return null;
                const coreRaw = node.coreInfo || node.core_info || node.core || null;
                const core = (typeof coreRaw === 'string') ? tryParseJsonObject(coreRaw) : ((coreRaw && typeof coreRaw === 'object') ? coreRaw : null);
                const typeVal = pickRawField(node, ['type', 'conversationType', 'conversation_type', 'convType', 'conv_type', 'chatType', 'chat_type']);
                const coreTypeVal = core ? pickRawField(core, ['type', 'conversationType', 'conversation_type', 'convType', 'conv_type']) : undefined;
                const effType = typeVal !== undefined ? typeVal : coreTypeVal;
                const typeStr = effType !== undefined && effType !== null ? String(effType).trim().toLowerCase() : '';
                const isExplicitSingle = (effType === 1 || typeStr === '1' || typeStr === 'single' || typeStr === 'one_to_one' || typeStr === 'friend' || typeStr === 'private');
                const isExplicitGroup = !isExplicitSingle && (
                  effType === 2 ||
                  typeStr === '2' ||
                  typeStr === 'group' ||
                  node.isGroup === true ||
                  node.is_group === true ||
                  (core && (core.isGroup === true || core.is_group === true))
                );

                const idKeys = [
                  'conversationShortId', 'conversation_short_id',
                  'shortId', 'short_id',
                  'convShortId', 'conv_short_id',
                  'conversationId', 'conversation_id',
                  'convId', 'conv_id',
                  'id'
                ];
                let convId = null;
                const idSources = core ? [node, core] : [node];
                for (let sIdx = 0; sIdx < idSources.length && !convId; sIdx++) {
                  const src = idSources[sIdx];
                  for (let kIdx = 0; kIdx < idKeys.length; kIdx++) {
                    const candidate = pickStr(src, [idKeys[kIdx]]);
                    if (!candidate) continue;
                    const extracted = extractGroupConversationId(candidate, isExplicitGroup, isExplicitSingle);
                    if (extracted) {
                      convId = extracted;
                      break;
                    }
                  }
                }
                if (!convId) return null;

                const titleKeys = [
                  'name', 'title',
                  'groupName', 'group_name',
                  'convName', 'conv_name',
                  'conversationName', 'conversation_name',
                  'displayName', 'display_name'
                ];
                const rawTitle = (core ? pickStr(core, titleKeys) : null) || pickStr(node, titleKeys);
                if (!isValidTitle(rawTitle)) return null;
                return {
                  platform_conversation_id: convId,
                  title: rawTitle.trim(),
                  conversation_type: 'group'
                };
              }

              function collectGroupsFromRow(row, outGroups) {
                if (!row) return;
                const root = (typeof row === 'string') ? tryParseJsonObject(row) : row;
                if (!root || typeof root !== 'object') return;
                const queue = [{ obj: root, depth: 0 }];
                let visited = 0;
                const seen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
                const nestedKeys = ['value', 'data', 'conversation', 'conv', 'info', 'coreInfo', 'core_info', 'item', 'session', 'record', 'conversations', 'list', 'items'];
                while (queue.length > 0 && visited < 40) {
                  const cur = queue.shift();
                  if (!cur || !cur.obj || typeof cur.obj !== 'object') continue;
                  if (seen) {
                    if (seen.has(cur.obj)) continue;
                    seen.add(cur.obj);
                  }
                  visited += 1;
                  if (Array.isArray(cur.obj)) {
                    if (cur.depth < 3) {
                      const lim = Math.min(cur.obj.length, 30);
                      for (let i = 0; i < lim; i++) {
                        if (cur.obj[i] && typeof cur.obj[i] === 'object') {
                          queue.push({ obj: cur.obj[i], depth: cur.depth + 1 });
                        }
                      }
                    }
                    continue;
                  }
                  const hit = inspectNodeForGroup(cur.obj);
                  if (hit) {
                    outGroups.push(hit);
                    continue;
                  }
                  if (cur.depth < 3) {
                    for (let k = 0; k < nestedKeys.length; k++) {
                      const childRaw = cur.obj[nestedKeys[k]];
                      if (!childRaw) continue;
                      const childObj = (typeof childRaw === 'string') ? tryParseJsonObject(childRaw) : childRaw;
                      if (childObj && typeof childObj === 'object') {
                        queue.push({ obj: childObj, depth: cur.depth + 1 });
                      }
                    }
                  }
                }
              }

              function shouldSkipDb(dbName) {
                if (typeof dbName !== 'string' || !dbName.trim()) return true;
                const lower = dbName.toLowerCase();
                return lower.indexOf('workbox') === 0 ||
                  lower.indexOf('firebase') === 0 ||
                  lower.indexOf('sentry') === 0 ||
                  lower.indexOf('slardar') === 0 ||
                  lower.indexOf('alog') !== -1 ||
                  lower.indexOf('bd_log') !== -1;
              }

              function classifyStoreLimit(storeName, isUserDb) {
                if (isUserDb) return 2500;
                const lower = String(storeName || '').toLowerCase();
                const priorityTokens = ['conv', 'group', 'session', 'room', 'chat', 'user', 'profile', 'member', 'contact', 'friend', 'core', 'info'];
                for (let i = 0; i < priorityTokens.length; i++) {
                  if (lower.indexOf(priorityTokens[i]) !== -1) return 2000;
                }
                const skipTokens = ['message', 'msg', 'log', 'event', 'metric', 'stat', 'report', 'media', 'blob', 'file', 'chunk', 'image', 'video', 'audio', 'sticker', 'emoji', 'draft', 'ack', 'cursor', 'sync'];
                for (let j = 0; j < skipTokens.length; j++) {
                  if (lower.indexOf(skipTokens[j]) !== -1) return 0;
                }
                return 400;
              }

              function readOneDb(dbName) {
                return new Promise(function (resolve) {
                  let settled = false;
                  const finish = function (res) {
                    if (!settled) {
                      settled = true;
                      resolve(res || { users: [], groups: [] });
                    }
                  };
                  const timer = setTimeout(function () { finish({ users: [], groups: [] }); }, 2000);
                  const isUserDb = dbName.toLowerCase().indexOf('user') !== -1;
                  try {
                    const openReq = indexedDB.open(dbName);
                    openReq.onerror = function () { clearTimeout(timer); finish({ users: [], groups: [] }); };
                    openReq.onblocked = function () { clearTimeout(timer); finish({ users: [], groups: [] }); };
                    openReq.onsuccess = function (openEv) {
                      const db = (openEv && openEv.target && openEv.target.result) ? openEv.target.result : openReq.result;
                      const stores = Array.from((db && db.objectStoreNames) ? db.objectStoreNames : []);
                      if (!stores.length) {
                        clearTimeout(timer);
                        try { db.close(); } catch (_) {}
                        finish({ users: [], groups: [] });
                        return;
                      }
                      const outUsers = [];
                      const outGroups = [];
                      let pending = stores.length;
                      const finishStore = function () {
                        pending -= 1;
                        if (pending <= 0) {
                          clearTimeout(timer);
                          try { db.close(); } catch (_) {}
                          finish({ users: outUsers, groups: outGroups });
                        }
                      };
                      stores.forEach(function (storeName) {
                        const limit = classifyStoreLimit(storeName, isUserDb);
                        if (limit <= 0) {
                          finishStore();
                          return;
                        }
                        try {
                          const tx = db.transaction(storeName, 'readonly');
                          const store = tx.objectStore(storeName);
                          const storeReq = store.getAll(null, limit);
                          storeReq.onsuccess = function (ev) {
                            try {
                              const rows = (ev && ev.target && ev.target.result) ? ev.target.result : [];
                              rows.forEach(function (row) {
                                if (isUserDb) {
                                  const pickedUser = pickUserRecord(row);
                                  if (pickedUser) outUsers.push(pickedUser);
                                } else if (row && typeof row === 'object') {
                                  const pickedUser = pickUserRecord(row);
                                  if (pickedUser) outUsers.push(pickedUser);
                                }
                                collectGroupsFromRow(row, outGroups);
                              });
                            } catch (_) {}
                            finishStore();
                          };
                          storeReq.onerror = function () { finishStore(); };
                        } catch (_) {
                          finishStore();
                        }
                      });
                    };
                  } catch (_) {
                    clearTimeout(timer);
                    finish({ users: [], groups: [] });
                  }
                });
              }

              return Promise.race([
                indexedDB.databases().then(function (dbs) {
                  const candidateDbs = (dbs || [])
                    .map(function (d) { return d && d.name; })
                    .filter(function (name) { return !shouldSkipDb(name); });
                  return Promise.all(candidateDbs.map(readOneDb)).then(function (chunks) {
                    const mergedUsers = [];
                    const mergedGroups = [];
                    const seenUsers = Object.create(null);
                    const seenGroups = Object.create(null);
                    chunks.forEach(function (chunk) {
                      (chunk.users || []).forEach(function (u) {
                        const uk = (u.sec_uid || '') + '|' + (u.uid || '') + '|' + (u.remark_name || '') + '|' + (u.nickname || '');
                        if ((u.sec_uid || u.uid) && !seenUsers[uk]) {
                          seenUsers[uk] = true;
                          mergedUsers.push(u);
                        }
                      });
                      (chunk.groups || []).forEach(function (g) {
                        const gk = (g.platform_conversation_id || '') + '|' + (g.title || '');
                        if (gk && !seenGroups[gk]) {
                          seenGroups[gk] = true;
                          mergedGroups.push(g);
                        }
                      });
                    });
                    return notifyResult({ users: mergedUsers, groups: mergedGroups });
                  });
                }).catch(function () {
                  return notifyResult({ users: [], groups: [] });
                }),
                new Promise(function (resolve) {
                  setTimeout(function () { resolve(notifyResult({ users: [], groups: [] })); }, 3500);
                })
              ]);
            })();
        """.trimIndent()
    }

    fun buildAuthAndSelfIdentityProbeJs(bundle: SelectorBundle): String {
        val convListLit = jsStringLiteral(bundle.conversationList)
        val convItemLit = jsStringLiteral(bundle.conversationItem)
        return """
            (function () {
              $DOM_HELPERS_JS
              var href = String(window.location && window.location.href ? window.location.href : '');
              var host = String(window.location && window.location.hostname ? window.location.hostname : '').toLowerCase();
              var pathname = String(window.location && window.location.pathname ? window.location.pathname : '');
              var isBlankPage = !href || href === 'about:blank';
              var isErrorPage = href.indexOf('chrome-error://') === 0;
              var isChatRoute = pathname === '/chat' || pathname.indexOf('/chat/') === 0;
              var isDouyinHost = host === 'douyin.com' || host.endsWith('.douyin.com');
              var pageTitleLen = String(document.title || '').trim().length;
              var bodyText = '';
              try { bodyText = String(document.body ? (document.body.innerText || '') : ''); } catch (_) {}

              var loggedIn = false;
              var conversationCount = 0;
              try {
                var list = __flameUniqueVisible($convListLit);
                loggedIn = isDouyinHost && isChatRoute && !!list;
                conversationCount = list ? Array.from(list.querySelectorAll($convItemLit)).filter(__flameIsEffectivelyVisible).length : 0;
              } catch (_) {}

              var captchaIframeSelectors = [
                'iframe[src*="captcha"]',
                'iframe[src*="bdturing"]',
                'iframe[src*="rmc.bytedance"]'
              ];
              var verifyIframeSelectors = [
                'iframe[src*="verify"]'
              ];
              var verifyDomSelectors = [
                '#captcha-verify-image',
                '[id*="captcha"]',
                '[class*="captcha_verify"]',
                '[class*="secsdk-captcha"]',
                '[class*="bdturing"]'
              ];
              function __flameHasVisibleRect(selectors, minW, minH) {
                for (var si = 0; si < selectors.length; si++) {
                  try {
                    var list = document.querySelectorAll(selectors[si]);
                    for (var sj = 0; sj < list.length; sj++) {
                      var node = list[sj];
                      if (!__flameIsEffectivelyVisible(node)) continue;
                      var rect = node.getBoundingClientRect ? node.getBoundingClientRect() : null;
                      if (rect && rect.width >= minW && rect.height >= minH) {
                        return true;
                      }
                    }
                  } catch (_) {}
                }
                return false;
              }
              var hasVisibleCaptchaIframe = __flameHasVisibleRect(captchaIframeSelectors, 40, 40);
              var hasVisibleVerifyIframe = hasVisibleCaptchaIframe || __flameHasVisibleRect(verifyIframeSelectors, 40, 40);
              var hasVisibleVerifyDom = !hasVisibleVerifyIframe && __flameHasVisibleRect(verifyDomSelectors, 80, 80);
              var pageTitle = String(document.title || '');
              var hasCaptchaText = pageTitle.indexOf('验证码中间页') !== -1 ||
                bodyText.indexOf('请完成下列验证') !== -1 ||
                bodyText.indexOf('向右滑动') !== -1 ||
                bodyText.indexOf('拖动滑块') !== -1 ||
                bodyText.indexOf('滑动拼图') !== -1 ||
                bodyText.indexOf('按顺序点击') !== -1 ||
                bodyText.indexOf('请点击图中') !== -1 ||
                bodyText.indexOf('旋转图片') !== -1 ||
                bodyText.indexOf('验证码中间页') !== -1 ||
                bodyText.indexOf('访问验证') !== -1;
              var captchaRequired = hasVisibleCaptchaIframe || hasVisibleVerifyDom || hasCaptchaText;

              var hasUcVerifyDom = false;
              try {
                var ucEls = document.querySelectorAll('.uc-ui-verify_sms-verify_button, .uc-ui-input_textbox, [class*="uc-ui-verify"], [class*="uc_verification"]');
                for (var ui = 0; ui < ucEls.length; ui++) {
                  if (__flameIsEffectivelyVisible(ucEls[ui])) {
                    hasUcVerifyDom = true;
                    break;
                  }
                }
              } catch (_) {}
              var hasNormalLoginTab = bodyText.indexOf('扫码登录') !== -1 && bodyText.indexOf('验证码登录') !== -1;
              var hasSecondaryVerifyText = bodyText.indexOf('身份验证') !== -1 ||
                bodyText.indexOf('安全验证') !== -1 ||
                bodyText.indexOf('为了你的账号安全') !== -1 ||
                bodyText.indexOf('请选择验证方式') !== -1 ||
                bodyText.indexOf('接收短信验证码') !== -1 ||
                bodyText.indexOf('接收短信验证') !== -1 ||
                bodyText.indexOf('手机验证码验证') !== -1 ||
                bodyText.indexOf('手机刷脸验证') !== -1 ||
                bodyText.indexOf('手机刷脸认证') !== -1 ||
                bodyText.indexOf('发送短信验证') !== -1 ||
                bodyText.indexOf('发送短信验证码') !== -1 ||
                bodyText.indexOf('请先完成验证') !== -1;
              var hasVerifyText = captchaRequired || hasUcVerifyDom || (hasSecondaryVerifyText && (!hasNormalLoginTab || bodyText.indexOf('身份验证') !== -1 || bodyText.indexOf('安全验证') !== -1 || bodyText.indexOf('为了你的账号安全') !== -1));

              var verificationSignal = hasVisibleVerifyIframe
                ? 'iframe_verify'
                : ((hasVisibleVerifyDom || hasUcVerifyDom) ? 'dom_captcha' : (hasVerifyText ? 'text_verify' : 'none'));
              var verificationRequired = verificationSignal !== 'none';

              var qrFound = false;
              var qrImageDataUrl = null;
              try {
                var imgs = document.querySelectorAll('img');
                for (var i = 0; i < imgs.length; i++) {
                  var src = imgs[i].src || '';
                  if (src.indexOf('data:image/png;base64,') !== 0) continue;
                  if (!__flameIsEffectivelyVisible(imgs[i])) continue;
                  var r = imgs[i].getBoundingClientRect();
                  if (r.width >= 120 && r.width <= 260 && r.height >= 120 && r.height <= 260) {
                    qrFound = true;
                    qrImageDataUrl = src;
                    break;
                  }
                }
              } catch (_) {}

              var qrDomExpired = bodyText.indexOf('二维码已失效') !== -1 ||
                bodyText.indexOf('二维码已过期') !== -1 ||
                bodyText.indexOf('点击刷新') !== -1;

              var hasQrOrLoginSignal = qrFound ||
                bodyText.indexOf('扫码登录') !== -1 ||
                bodyText.indexOf('验证码登录') !== -1 ||
                bodyText.indexOf('密码登录') !== -1;

              var selfUid = null;
              var douyinNickname = null;
              var hasLocalStorageUserInfo = false;
              try {
                var rawUser = localStorage.getItem('user_info');
                if (rawUser) {
                  var safeRawUser = rawUser.replace(/"(?:\\.|[^"\\])*"|([:\[,]\s*)(-?\d{16,})(?=\s*[,}\]])/g, function (m, pre, num) {
                    return num ? (pre + '"' + num + '"') : m;
                  });
                  var parsed = JSON.parse(safeRawUser);
                  if (parsed && typeof parsed === 'object') {
                    hasLocalStorageUserInfo = true;
                    var uidCandidates = [
                      parsed.sec_uid,
                      parsed.sec_user_id,
                      parsed.secUid,
                      parsed.secUserId,
                      parsed.uid,
                      parsed.user_id,
                      parsed.userId,
                      parsed.unique_id,
                      parsed.uniqueId
                    ];
                    for (var u = 0; u < uidCandidates.length; u++) {
                      var candidate = uidCandidates[u];
                      if (typeof candidate === 'string' && candidate.trim()) {
                        selfUid = candidate.trim();
                        break;
                      }
                      if (typeof candidate === 'number' && Number.isSafeInteger(candidate)) {
                        selfUid = String(candidate);
                        break;
                      }
                    }
                    var nick = parsed.nickname || parsed.nickName || null;
                    if (typeof nick === 'string' && nick.trim()) {
                      douyinNickname = nick.trim();
                    }
                  }
                }
              } catch (_) {}

              return {
                originPath: (host ? (String(window.location.protocol || '') + '//' + host + pathname) : pathname),
                isDouyinHost: isDouyinHost,
                isBlankPage: isBlankPage,
                isErrorPage: isErrorPage,
                isChatRoute: isChatRoute,
                pageTitleLen: pageTitleLen,
                readyState: String(document.readyState || ''),
                loggedIn: loggedIn && !hasNormalLoginTab,
                loginOverlay: hasNormalLoginTab,
                verificationRequired: verificationRequired,
                captchaRequired: captchaRequired,
                verificationSignal: verificationSignal,
                hasQrOrLoginSignal: hasQrOrLoginSignal,
                qrImageDataUrl: qrImageDataUrl,
                qrDomExpired: qrDomExpired,
                hasLocalStorageUserInfo: hasLocalStorageUserInfo,
                conversationCount: conversationCount,
                selfUid: selfUid,
                douyinNickname: douyinNickname
              };
            })();
        """.trimIndent()
    }

    fun buildRefreshLoginQrCodeJs(): String = """
        (function () {
          $DOM_HELPERS_JS
          var root = document.querySelector('#douyin-login-new-id, [class*="login-panel"], [class*="web-login"], [role="dialog"]') || document.body;
          if (!root) return { clicked: false };
          var candidates = root.querySelectorAll('button, [role="button"], span, div, p, a');
          var labels = ['点击刷新', '刷新二维码', '刷新', '重新获取'];
          for (var l = 0; l < labels.length; l++) {
            var targetLabel = labels[l];
            for (var i = 0; i < candidates.length; i++) {
              var el = candidates[i];
              if (!__flameIsVisible(el)) continue;
              var txt = String(el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
              if (txt === targetLabel) {
                var clickTarget = __flameResolveClickTarget(el, false);
                if (__flameDispatchClick(clickTarget)) {
                  return { clicked: true, via: targetLabel };
                }
              }
            }
          }
          var imgs = root.querySelectorAll('img');
          for (var j = 0; j < imgs.length; j++) {
            var src = imgs[j].src || '';
            if (src.indexOf('data:image') !== 0) continue;
            var r = imgs[j].getBoundingClientRect();
            if (r.width >= 120 && r.width <= 260 && r.height >= 120 && r.height <= 260) {
              var overlay = document.elementFromPoint
                ? document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2)
                : imgs[j];
              if (overlay && overlay !== imgs[j] && __flameDispatchClick(overlay)) {
                return { clicked: true, via: 'qr_overlay' };
              }
            }
          }
          return { clicked: false };
        })();
    """.trimIndent()

    fun buildSwitchToSmsLoginTabJs(): String = """
        (function () {
          $DOM_HELPERS_JS
          var root = document.querySelector('#douyin-login-new-id, [class*="login-panel"], [class*="web-login"], [role="dialog"]') || document.body;
          if (!root) return { clicked: false };
          var nodes = root.querySelectorAll('[role="tab"], li, span, div');
          for (var i = 0; i < nodes.length; i++) {
            var el = nodes[i];
            if (!__flameIsVisible(el)) continue;
            var txt = String(el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
            if (txt === '验证码登录') {
              var clickTarget = __flameResolveClickTarget(el, false);
              if (__flameDispatchClick(clickTarget)) {
                return { clicked: true };
              }
            }
          }
          return { clicked: false };
        })();
    """.trimIndent()

    private const val VERIFICATION_DOM_HELPERS_JS = """
        function __flameCollectVerifyDocs() {
          var docs = [document];
          var hasCrossOriginVerifyIframe = false;
          try {
            var iframes = document.querySelectorAll('iframe');
            for (var i = 0; i < iframes.length; i++) {
              var ifr = iframes[i];
              var src = String(ifr.getAttribute('src') || ifr.src || '').toLowerCase();
              var isVerifyIfr = src.indexOf('verify') !== -1 || src.indexOf('captcha') !== -1 ||
                src.indexOf('bdturing') !== -1 || src.indexOf('rmc.bytedance') !== -1 ||
                src.indexOf('ucenter') !== -1;
              try {
                var childDoc = ifr.contentDocument || (ifr.contentWindow ? ifr.contentWindow.document : null);
                if (childDoc && childDoc.body) {
                  docs.push(childDoc);
                } else if (isVerifyIfr && __flameIsVisible(ifr)) {
                  hasCrossOriginVerifyIframe = true;
                }
              } catch (_) {
                if (isVerifyIfr && __flameIsVisible(ifr)) {
                  hasCrossOriginVerifyIframe = true;
                }
              }
            }
          } catch (_) {}
          return { docs: docs, hasCrossOriginVerifyIframe: hasCrossOriginVerifyIframe };
        }
        function __flameIsDisabledControl(el) {
          if (!el) return true;
          if (el.disabled === true) return true;
          try {
            if (el.getAttribute && el.getAttribute('aria-disabled') === 'true') return true;
            var cls = typeof el.className === 'string' ? el.className : '';
            if (cls.indexOf('disabled') !== -1) return true;
            var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
            if (st && (st.cursor === 'not-allowed' || st.pointerEvents === 'none')) return true;
          } catch (_) {}
          return false;
        }
        function __flameIsVerifyVisible(el) {
          if (!__flameIsVisible(el)) return false;
          var cur = el.parentElement;
          var depth = 0;
          while (cur && cur.tagName !== 'HTML' && depth < 12) {
            if (cur.getAttribute && cur.getAttribute('aria-hidden') === 'true') return false;
            var st = window.getComputedStyle ? window.getComputedStyle(cur) : null;
            if (st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0')) return false;
            cur = cur.parentElement;
            depth++;
          }
          return true;
        }
        function __flameIsVerifyContainerTag(el) {
          if (!el || !el.tagName) return false;
          var tag = String(el.tagName).toUpperCase();
          return tag !== 'P' && tag !== 'SPAN' && tag !== 'A' && tag !== 'BUTTON' &&
            tag !== 'INPUT' && tag !== 'LABEL' && tag !== 'IMG' && tag !== 'SVG' && tag !== 'I';
        }
        function __flameIsVerifySubPartClass(cls) {
          var c = String(cls || '').toLowerCase();
          return c.indexOf('_footer') !== -1 || c.indexOf('-footer') !== -1 ||
            c.indexOf('_header') !== -1 || c.indexOf('-header') !== -1 ||
            c.indexOf('_btn') !== -1 || c.indexOf('_button') !== -1 ||
            c.indexOf('_typography') !== -1 || c.indexOf('_avatar') !== -1 ||
            c.indexOf('_list_item') !== -1 || c.indexOf('_button_input') !== -1;
        }
        function __flameHasVerifyContent(el) {
          if (!el) return false;
          try {
            if (el.querySelector && el.querySelector(
              '[class*="uc_verification"], [class*="uc-ui-verify"], .uc-ui-input_textbox, .uc-ui-verify_sms-verify_button'
            )) {
              return true;
            }
            var txt = String(el.innerText || el.textContent || '');
            return txt.indexOf('身份验证') !== -1 || txt.indexOf('安全验证') !== -1 ||
              txt.indexOf('为了你的账号安全') !== -1 || txt.indexOf('请选择验证方式') !== -1 ||
              txt.indexOf('接收短信验证码') !== -1 || txt.indexOf('接收短信验证') !== -1 ||
              txt.indexOf('手机验证码验证') !== -1 || txt.indexOf('选择其他验证方式') !== -1 ||
              txt.indexOf('短信已发送') !== -1 || txt.indexOf('验证码已发送') !== -1 ||
              txt.indexOf('已发送至') !== -1;
          } catch (_) {
            return false;
          }
        }
        function __flameRectArea(el) {
          try {
            var r = el && el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            if (!r || r.width <= 0 || r.height <= 0) return { w: 0, h: 0, area: 0 };
            return { w: r.width, h: r.height, area: r.width * r.height };
          } catch (_) {
            return { w: 0, h: 0, area: 0 };
          }
        }
        function __flamePickBestVerifyContainer(candidates) {
          if (!candidates || !candidates.length) return null;
          var unique = [];
          for (var i = 0; i < candidates.length; i++) {
            var c = candidates[i];
            if (!c || unique.indexOf(c) !== -1) continue;
            unique.push(c);
          }
          var outermost = [];
          for (var u = 0; u < unique.length; u++) {
            var node = unique[u];
            var containedByOther = false;
            for (var v = 0; v < unique.length; v++) {
              if (u !== v && unique[v].contains && unique[v].contains(node)) {
                containedByOther = true;
                break;
              }
            }
            if (!containedByOther) outermost.push(node);
          }
          var pool = outermost.length ? outermost : unique;
          var best = pool[0];
          var bestScore = -1;
          for (var p = 0; p < pool.length; p++) {
            var el = pool[p];
            var m = __flameRectArea(el);
            var cls = typeof el.className === 'string' ? el.className.toLowerCase() : '';
            var hasInputs = false;
            try { hasInputs = el.querySelectorAll('input').length > 0; } catch (_) {}
            var score = m.area;
            if (cls.indexOf('uc_verification_component_layout') !== -1) score += 2000000;
            else if (cls.indexOf('uc_verification_component') !== -1) score += 1500000;
            if (hasInputs) score += 500000;
            if (score >= bestScore) {
              bestScore = score;
              best = el;
            }
          }
          return best;
        }
        function __flameIsNonSubmitButtonText(txt) {
          var t = String(txt || '').replace(/\s+/g, '').trim();
          if (!t) return false;
          return t.indexOf('其他验证') !== -1 || t.indexOf('切换验证') !== -1 ||
            t.indexOf('获取验证码') !== -1 || t.indexOf('发送验证码') !== -1 ||
            t.indexOf('重新发送') !== -1 || t.indexOf('重新获取') !== -1 ||
            t.indexOf('刷新') !== -1 || t === '取消' || t === '返回' || t === '关闭';
        }
        function __flameContainsBackgroundLoginForm(el) {
          if (!el) return false;
          try {
            var inputs = el.querySelectorAll ? el.querySelectorAll('input') : [];
            for (var i = 0; i < inputs.length; i++) {
              var inp = inputs[i];
              if (!__flameIsVisible(inp)) continue;
              var meta = (
                String(inp.getAttribute('name') || '') + ' ' +
                String(inp.getAttribute('placeholder') || '') + ' ' +
                String(inp.className || '')
              ).toLowerCase();
              if (meta.indexOf('area-code') !== -1 || meta.indexOf('areacode') !== -1 ||
                  meta.indexOf('请输入手机号') !== -1 || meta.indexOf('phone') !== -1 ||
                  meta.indexOf('mobile') !== -1) {
                return true;
              }
            }
            var txt = String(el.innerText || el.textContent || '');
            if (txt.indexOf('扫码登录') !== -1 && txt.indexOf('验证码登录') !== -1) {
              return true;
            }
          } catch (_) {}
          return false;
        }
        function __flameExpandToVerifyDialog(el, doc) {
          if (!el || !doc) return el;
          var cur = el.parentElement;
          var depth = 0;
          while (cur && cur !== doc.body && cur !== doc.documentElement && depth < 4) {
            var cls = typeof cur.className === 'string' ? cur.className.toLowerCase() : '';
            var isDialog = (cur.getAttribute && cur.getAttribute('role') === 'dialog') ||
              cls.indexOf('semi-modal') !== -1 ||
              cls.indexOf('verify-modal') !== -1 ||
              cls.indexOf('verifydialog') !== -1 ||
              cls.indexOf('modal') !== -1 ||
              cls.indexOf('dialog') !== -1;
            if (isDialog && __flameIsVerifyVisible(cur) && __flameIsVerifyContainerTag(cur) &&
                !__flameIsVerifySubPartClass(cls) && !__flameContainsBackgroundLoginForm(cur)) {
              var m = __flameRectArea(cur);
              if (m.w >= 160 && m.h >= 80) {
                return cur;
              }
            }
            cur = cur.parentElement;
            depth++;
          }
          return el;
        }
        function __flameFindVerifyRoot(doc) {
          if (!doc) return null;
          var explicitSelectors = [
            '[class*="uc_verification_component_layout"]',
            '.uc_verification_component',
            '[class*="uc-ui-verify"][class*="container"]',
            '[class*="uc-ui-verify"][class*="modal"]',
            '[class*="uc-ui-verify"][class*="dialog"]',
            '[class*="uc-ui-verify"][class*="wrapper"]',
            '[class*="uc-ui-verify"][class*="layout"]',
            '[class*="verify-modal"]',
            '[class*="verifyDialog"]'
          ];
          var explicitHits = [];
          for (var s = 0; s < explicitSelectors.length; s++) {
            try {
              var nodes = doc.querySelectorAll(explicitSelectors[s]);
              for (var i = 0; i < nodes.length; i++) {
                var n = nodes[i];
                var cls = typeof n.className === 'string' ? n.className : '';
                if (!__flameIsVerifyVisible(n) || !__flameIsVerifyContainerTag(n) || __flameIsVerifySubPartClass(cls)) continue;
                var m = __flameRectArea(n);
                if (m.w >= 120 && m.h >= 60) explicitHits.push(n);
              }
            } catch (_) {}
          }
          if (explicitHits.length) {
            return __flameExpandToVerifyDialog(__flamePickBestVerifyContainer(explicitHits), doc);
          }

          var ucHits = [];
          try {
            var ucNodes = doc.querySelectorAll('[class*="uc_verification"], [class*="uc-ui-verify"]');
            for (var u = 0; u < ucNodes.length; u++) {
              var el = ucNodes[u];
              if (!__flameIsVerifyVisible(el)) continue;
              var elCls = typeof el.className === 'string' ? el.className : '';
              var elM = __flameRectArea(el);
              if (__flameIsVerifyContainerTag(el) && !__flameIsVerifySubPartClass(elCls) && elM.w >= 120 && elM.h >= 60) {
                ucHits.push(el);
                continue;
              }
              var cur = el.parentElement;
              var depth = 0;
              while (cur && cur !== doc.body && cur !== doc.documentElement && depth < 8) {
                var pCls = typeof cur.className === 'string' ? cur.className : '';
                var pm = __flameRectArea(cur);
                if (__flameIsVerifyVisible(cur) && __flameIsVerifyContainerTag(cur) &&
                    !__flameIsVerifySubPartClass(pCls) && pm.w >= 200 && pm.h >= 120 &&
                    !__flameContainsBackgroundLoginForm(cur)) {
                  var hasDialogHint = cur.tagName === 'ARTICLE' ||
                    cur.getAttribute('role') === 'dialog' ||
                    pCls.toLowerCase().indexOf('uc_verification') !== -1 ||
                    pCls.toLowerCase().indexOf('uc-ui-verify') !== -1 ||
                    pCls.toLowerCase().indexOf('verify') !== -1 ||
                    pCls.toLowerCase().indexOf('modal') !== -1 ||
                    pCls.toLowerCase().indexOf('dialog') !== -1;
                  var hasInnerInput = false;
                  try { hasInnerInput = cur.querySelectorAll('input').length > 0; } catch (_) {}
                  if (hasDialogHint || hasInnerInput) {
                    ucHits.push(cur);
                    break;
                  }
                }
                cur = cur.parentElement;
                depth++;
              }
            }
          } catch (_) {}
          if (ucHits.length) {
            return __flameExpandToVerifyDialog(__flamePickBestVerifyContainer(ucHits), doc);
          }

          var dialogHits = [];
          try {
            var dialogs = doc.querySelectorAll('[role="dialog"], .semi-modal, [class*="modal"]');
            for (var di = 0; di < dialogs.length; di++) {
              var dlg = dialogs[di];
              if (!__flameIsVerifyVisible(dlg) || !__flameIsVerifyContainerTag(dlg)) continue;
              if (__flameContainsBackgroundLoginForm(dlg)) continue;
              var dm = __flameRectArea(dlg);
              if (dm.w >= 160 && dm.h >= 80 && __flameHasVerifyContent(dlg)) {
                dialogHits.push(dlg);
              }
            }
          } catch (_) {}
          if (dialogHits.length) {
            return dialogHits[dialogHits.length - 1];
          }
          return doc.body || null;
        }
        function __flameIsCodeInputCandidate(inp) {
          if (!inp || !__flameIsVerifyVisible(inp) || inp.disabled || inp.readOnly) return false;
          var tp = String(inp.type || '').toLowerCase();
          if (tp === 'hidden' || tp === 'password' || tp === 'checkbox' || tp === 'radio' || tp === 'file' || tp === 'submit' || tp === 'button') {
            return false;
          }
          var ph = String(inp.getAttribute('placeholder') || '');
          var aria = String(inp.getAttribute('aria-label') || '');
          var name = String(inp.getAttribute('name') || '').toLowerCase();
          var cls = typeof inp.className === 'string' ? inp.className.toLowerCase() : '';
          var combined = (ph + ' ' + aria + ' ' + name + ' ' + cls).toLowerCase();
          if (combined.indexOf('搜索') !== -1 || combined.indexOf('search') !== -1 ||
              combined.indexOf('手机号') !== -1 || combined.indexOf('phone') !== -1 ||
              combined.indexOf('mobile') !== -1 || combined.indexOf('邮箱') !== -1 ||
              combined.indexOf('area-code') !== -1 || combined.indexOf('areacode') !== -1 ||
              combined.indexOf('country-code') !== -1 || combined.indexOf('区号') !== -1) {
            return false;
          }
          var ac = String(inp.getAttribute('autocomplete') || '').toLowerCase();
          var maxLen = String(inp.getAttribute('maxlength') || '');
          if (inp.closest && inp.closest(
            '.uc-ui-input_textbox, [class*="uc-ui-verify"], [class*="uc_verification_component_button_input"], [class*="uc_verification_component_layout"]'
          )) {
            return true;
          }
          if (ac === 'one-time-code' || ph.indexOf('验证码') !== -1 || aria.indexOf('验证码') !== -1 ||
              name.indexOf('code') !== -1 || name.indexOf('sms') !== -1) {
            return true;
          }
          if (tp === 'number' && (maxLen === '4' || maxLen === '6' || maxLen === '8')) {
            return true;
          }
          return false;
        }
        function __flameFindCodeInputs(docs) {
          var singleCandidates = [];
          var splitCandidates = [];
          for (var d = 0; d < docs.length; d++) {
            var root = __flameFindVerifyRoot(docs[d]);
            if (!root) continue;
            var hasVisibleUcInDoc = false;
            try {
              var ucCheck = docs[d].querySelectorAll('[class*="uc-ui-verify"], [class*="uc_verification"], .uc-ui-input_textbox');
              for (var uci = 0; uci < ucCheck.length; uci++) {
                if (__flameIsVerifyVisible(ucCheck[uci])) { hasVisibleUcInDoc = true; break; }
              }
            } catch (_) {}
            var isVerifyScoped = root !== docs[d].body ||
              hasVisibleUcInDoc ||
              String((docs[d].body && docs[d].body.innerText) || '').indexOf('身份验证') !== -1 ||
              String((docs[d].body && docs[d].body.innerText) || '').indexOf('安全验证') !== -1 ||
              String((docs[d].body && docs[d].body.innerText) || '').indexOf('接收短信') !== -1;
            if (!isVerifyScoped) continue;
            try {
              var inputs = root.querySelectorAll('input');
              for (var i = 0; i < inputs.length; i++) {
                var inp = inputs[i];
                if (!__flameIsVerifyVisible(inp) || inp.disabled || inp.readOnly) continue;
                var maxLen = String(inp.getAttribute('maxlength') || '');
                if (maxLen === '1') {
                  splitCandidates.push(inp);
                } else if (__flameIsCodeInputCandidate(inp)) {
                  singleCandidates.push(inp);
                }
              }
            } catch (_) {}
          }
          if (singleCandidates.length > 0) {
            return { mode: 'single', inputs: [singleCandidates[0]] };
          }
          if (splitCandidates.length >= 4 && splitCandidates.length <= 8) {
            return { mode: 'split', inputs: splitCandidates };
          }
          return { mode: 'none', inputs: [] };
        }
        function __flameFindSendCodeControl(docs, allowResend) {
          var strictLabels = ['获取验证码', '发送验证码', '获取短信验证码', '免费获取验证码'];
          var resendLabels = ['重新发送验证码', '重新发送', '重新获取'];
          var targetLabels = allowResend ? strictLabels.concat(resendLabels) : strictLabels;
          for (var d = 0; d < docs.length; d++) {
            var root = __flameFindVerifyRoot(docs[d]);
            if (!root) continue;
            var scopes = [];
            try {
              var rightBoxes = root.querySelectorAll(
                '.uc-ui-input_right, [class*="input_right"], [class*="uc_verification_component_button_input"]'
              );
              for (var r = 0; r < rightBoxes.length; r++) scopes.push(rightBoxes[r]);
            } catch (_) {}
            scopes.push(root);
            for (var s = 0; s < scopes.length; s++) {
              var nodes = scopes[s].querySelectorAll('p, span, div, button, a');
              for (var i = 0; i < nodes.length; i++) {
                var el = nodes[i];
                if (!__flameIsVisible(el) || __flameIsDisabledControl(el)) continue;
                var txt = String(el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
                if (!txt || txt.length > 14) continue;
                var matched = false;
                for (var l = 0; l < targetLabels.length; l++) {
                  if (txt === targetLabels[l]) {
                    matched = true;
                    break;
                  }
                }
                if (!matched) continue;
                var hasMatchingChild = false;
                var children = el.children || [];
                for (var c = 0; c < children.length; c++) {
                  var ct = String(children[c].innerText || children[c].textContent || '').replace(/\s+/g, '').trim();
                  if (ct === txt) { hasMatchingChild = true; break; }
                }
                if (hasMatchingChild) continue;
                return { el: el, text: txt };
              }
            }
          }
          return null;
        }
        function __flameExtractCountdownSeconds(text) {
          var s = String(text || '');
          var m1 = /(\d{1,3})\s*(?:s|秒)(?:后(?:可)?重新(?:发送|获取))?/i.exec(s);
          if (m1 && m1[1]) {
            var v1 = parseInt(m1[1], 10);
            if (!isNaN(v1) && v1 > 0 && v1 <= 300) return v1;
          }
          var m2 = /重新(?:发送|获取)\s*[（(]?\s*(\d{1,3})\s*(?:s|秒)?[)）]?/i.exec(s);
          if (m2 && m2[1]) {
            var v2 = parseInt(m2[1], 10);
            if (!isNaN(v2) && v2 > 0 && v2 <= 300) return v2;
          }
          return 0;
        }
        function __flameExtractMaskedPhone(text) {
          var m = /(?:\+?86[\s-]?)?(1\d{2}[*•·]{2,6}\d{2,4})/.exec(String(text || ''));
          return m && m[1] ? m[1] : null;
        }
        function __flameExtractVerifyError(docs, rootText) {
          var errRegex = /(验证码.*(?:错误|不正确|有误|无效|过期|失效)|验证失败|发送.*频繁|操作.*频繁|请稍后再试|次数.*过多|已达上限)/;
          for (var d = 0; d < docs.length; d++) {
            var root = __flameFindVerifyRoot(docs[d]);
            if (!root) continue;
            try {
              var errEls = root.querySelectorAll('[class*="error"], [class*="err-tip"], [role="alert"]');
              for (var i = 0; i < errEls.length; i++) {
                if (!__flameIsVisible(errEls[i])) continue;
                var txt = String(errEls[i].innerText || errEls[i].textContent || '').trim();
                if (txt && txt.length <= 80 && errRegex.test(txt)) {
                  return txt;
                }
              }
            } catch (_) {}
          }
          var lines = String(rootText || '').split(/\r?\n/);
          for (var l = 0; l < lines.length; l++) {
            var line = lines[l].trim();
            if (line && line.length <= 80 && errRegex.test(line)) {
              return line;
            }
          }
          return null;
        }
    """

    fun buildInspectLoginVerificationJs(): String {
        val smsOptionsLit = jsStringArrayLiteral(
            io.github.oinzc.flamecontractor.execution.login.LoginVerificationReducer.SMS_OPTION_TEXTS,
        )
        val nonSmsOptionsLit = jsStringArrayLiteral(
            io.github.oinzc.flamecontractor.execution.login.LoginVerificationReducer.NON_SMS_OPTION_TEXTS,
        )
        return """
            (function () {
              $DOM_HELPERS_JS
              $VERIFICATION_DOM_HELPERS_JS
              var smsOptions = $smsOptionsLit;
              var nonSmsOptions = $nonSmsOptionsLit;
              var collected = __flameCollectVerifyDocs();
              var docs = collected.docs;
              var hasCrossOriginVerifyIframe = collected.hasCrossOriginVerifyIframe;

              var combinedText = '';
              var rootCombinedText = '';
              var hasVisibleCaptcha = false;
              var hasVisibleVerifyIframe = false;
              var hasUcVerifyDom = false;
              var availableOptions = [];
              var seenOptions = {};
              var smsOptionText = null;

              for (var d = 0; d < docs.length; d++) {
                var doc = docs[d];
                var bodyTxt = '';
                try { bodyTxt = String(doc.body ? (doc.body.innerText || '') : ''); } catch (_) {}
                combinedText += '\n' + bodyTxt;

                try {
                  var capIfrs = doc.querySelectorAll('iframe[src*="captcha"], iframe[src*="bdturing"], iframe[src*="rmc.bytedance"]');
                  for (var ci = 0; ci < capIfrs.length; ci++) {
                    var cr = capIfrs[ci].getBoundingClientRect ? capIfrs[ci].getBoundingClientRect() : null;
                    if (__flameIsVisible(capIfrs[ci]) && cr && cr.width >= 40 && cr.height >= 40) {
                      hasVisibleCaptcha = true;
                      break;
                    }
                  }
                } catch (_) {}
                try {
                  var capDoms = doc.querySelectorAll('#captcha-verify-image, [id*="captcha"], [class*="captcha_verify"], [class*="secsdk-captcha"], [class*="bdturing"]');
                  for (var cd = 0; cd < capDoms.length; cd++) {
                    var dr = capDoms[cd].getBoundingClientRect ? capDoms[cd].getBoundingClientRect() : null;
                    if (__flameIsVisible(capDoms[cd]) && dr && dr.width >= 80 && dr.height >= 80) {
                      hasVisibleCaptcha = true;
                      break;
                    }
                  }
                } catch (_) {}
                try {
                  var verIfrs = doc.querySelectorAll('iframe[src*="verify"]');
                  for (var vi = 0; vi < verIfrs.length; vi++) {
                    var vr = verIfrs[vi].getBoundingClientRect ? verIfrs[vi].getBoundingClientRect() : null;
                    if (__flameIsVisible(verIfrs[vi]) && vr && vr.width >= 40 && vr.height >= 40) {
                      hasVisibleVerifyIframe = true;
                      break;
                    }
                  }
                } catch (_) {}
                try {
                  var ucNodes = doc.querySelectorAll('.uc-ui-verify_sms-verify_button, .uc-ui-input_textbox, [class*="uc-ui-verify"], [class*="uc_verification"]');
                  for (var ui = 0; ui < ucNodes.length; ui++) {
                    if (__flameIsVerifyVisible(ucNodes[ui])) {
                      hasUcVerifyDom = true;
                      break;
                    }
                  }
                } catch (_) {}

                var root = __flameFindVerifyRoot(doc);
                if (root) {
                  if (root !== doc.body) {
                    try { rootCombinedText += '\n' + String(root.innerText || root.textContent || ''); } catch (_) {}
                  }
                  var allKnown = smsOptions.concat(nonSmsOptions);
                  var els = root.querySelectorAll('div, p, span, button, a, li');
                  for (var k = 0; k < els.length; k++) {
                    var el = els[k];
                    if (!__flameIsVisible(el)) continue;
                    var t = String(el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
                    if (!t || t.length > 24) continue;
                    for (var o = 0; o < allKnown.length; o++) {
                      if (t === allKnown[o] && !seenOptions[t]) {
                        seenOptions[t] = true;
                        availableOptions.push(t);
                      }
                    }
                  }
                }
              }

              for (var s = 0; s < smsOptions.length; s++) {
                if (seenOptions[smsOptions[s]]) {
                  smsOptionText = smsOptions[s];
                  break;
                }
              }

              var docTitle = String(document.title || '');
              var hasCaptchaText = docTitle.indexOf('验证码中间页') !== -1 ||
                combinedText.indexOf('请完成下列验证') !== -1 ||
                combinedText.indexOf('向右滑动') !== -1 ||
                combinedText.indexOf('拖动滑块') !== -1 ||
                combinedText.indexOf('滑动拼图') !== -1 ||
                combinedText.indexOf('按顺序点击') !== -1 ||
                combinedText.indexOf('请点击图中') !== -1 ||
                combinedText.indexOf('旋转图片') !== -1 ||
                combinedText.indexOf('验证码中间页') !== -1 ||
                combinedText.indexOf('访问验证') !== -1;
              var captchaRequired = hasVisibleCaptcha || hasCaptchaText;

              var codeInfo = __flameFindCodeInputs(docs);
              var hasCodeInput = codeInfo.inputs.length > 0;
              var sendCtrl = __flameFindSendCodeControl(docs, false);
              var resendCtrl = sendCtrl || __flameFindSendCodeControl(docs, true);
              var scopedText = rootCombinedText.trim() ? rootCombinedText : combinedText;
              var resendAfterSeconds = __flameExtractCountdownSeconds(scopedText) ||
                __flameExtractCountdownSeconds(combinedText);
              var smsAlreadySent = resendAfterSeconds > 0 ||
                scopedText.indexOf('短信已发送') !== -1 ||
                scopedText.indexOf('验证码已发送') !== -1 ||
                scopedText.indexOf('已发送至') !== -1 ||
                combinedText.indexOf('短信已发送') !== -1 ||
                combinedText.indexOf('验证码已发送') !== -1 ||
                combinedText.indexOf('已发送至') !== -1;
              var maskedPhone = __flameExtractMaskedPhone(scopedText) || __flameExtractMaskedPhone(combinedText);
              var errorMessage = __flameExtractVerifyError(docs, scopedText);

              var hasSecondaryText = combinedText.indexOf('身份验证') !== -1 ||
                combinedText.indexOf('安全验证') !== -1 ||
                combinedText.indexOf('为了你的账号安全') !== -1 ||
                combinedText.indexOf('请选择验证方式') !== -1 ||
                combinedText.indexOf('接收短信验证码') !== -1 ||
                combinedText.indexOf('接收短信验证') !== -1 ||
                combinedText.indexOf('手机验证码验证') !== -1 ||
                combinedText.indexOf('手机刷脸验证') !== -1 ||
                combinedText.indexOf('手机刷脸认证') !== -1 ||
                combinedText.indexOf('发送短信验证') !== -1 ||
                combinedText.indexOf('发送短信验证码') !== -1 ||
                combinedText.indexOf('请先完成验证') !== -1;
              var verificationRequired = captchaRequired || hasVisibleVerifyIframe || hasUcVerifyDom ||
                hasSecondaryText || hasCodeInput || availableOptions.length > 0;

              var verifyIframeOnly = (hasCrossOriginVerifyIframe || hasVisibleVerifyIframe) &&
                !hasCodeInput && !smsOptionText && availableOptions.length === 0;

              var verificationSignal = (hasVisibleCaptcha || hasVisibleVerifyIframe)
                ? 'iframe_verify'
                : (captchaRequired ? 'dom_captcha' : (verificationRequired ? 'text_verify' : 'none'));

              var stage = 'none';
              if (captchaRequired) stage = 'captcha';
              else if (hasCodeInput) stage = 'code';
              else if (availableOptions.length > 0 || smsOptionText) stage = 'choose';
              else if (verificationRequired) stage = 'unknown';

              return {
                verificationRequired: verificationRequired,
                captchaRequired: captchaRequired,
                verifyIframeOnly: verifyIframeOnly,
                verificationSignal: verificationSignal,
                stage: stage,
                availableOptions: availableOptions,
                smsOptionText: smsOptionText,
                hasCodeInput: hasCodeInput,
                hasSendCodeButton: !!sendCtrl,
                sendCodeButtonText: resendCtrl ? resendCtrl.text : null,
                smsAlreadySent: smsAlreadySent,
                resendAfterSeconds: resendAfterSeconds,
                maskedPhone: maskedPhone,
                errorMessage: errorMessage
              };
            })();
        """.trimIndent()
    }

    fun buildClickVerificationOptionJs(optionTexts: List<String>): String {
        val optionsLit = jsStringArrayLiteral(optionTexts)
        return """
            (function () {
              $DOM_HELPERS_JS
              $VERIFICATION_DOM_HELPERS_JS
              var targetTexts = $optionsLit;
              var docs = __flameCollectVerifyDocs().docs;
              for (var tIdx = 0; tIdx < targetTexts.length; tIdx++) {
                var targetText = targetTexts[tIdx];
                for (var d = 0; d < docs.length; d++) {
                  var root = __flameFindVerifyRoot(docs[d]);
                  if (!root) continue;
                  var nodes = root.querySelectorAll('button, [role="button"], li, a, div, p, span');
                  for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    if (!__flameIsVisible(el) || __flameIsDisabledControl(el)) continue;
                    var txt = String(el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
                    if (txt !== targetText) continue;
                    var hasSameChild = false;
                    var children = el.children || [];
                    for (var c = 0; c < children.length; c++) {
                      var ct = String(children[c].innerText || children[c].textContent || '').replace(/\s+/g, '').trim();
                      if (ct === txt) { hasSameChild = true; break; }
                    }
                    if (hasSameChild) continue;
                    var clickTarget = __flameResolveClickTarget(el, false);
                    if (__flameDispatchClick(clickTarget)) {
                      return { clicked: true, matchedText: targetText, reason: 'ok' };
                    }
                  }
                }
              }
              return { clicked: false, matchedText: null, reason: 'option_not_found' };
            })();
        """.trimIndent()
    }

    fun buildClickVerificationSendCodeJs(allowResend: Boolean): String {
        val allowLit = if (allowResend) "true" else "false"
        return """
            (function () {
              $DOM_HELPERS_JS
              $VERIFICATION_DOM_HELPERS_JS
              var allowResend = $allowLit;
              var docs = __flameCollectVerifyDocs().docs;
              var combinedText = '';
              for (var d = 0; d < docs.length; d++) {
                try { combinedText += '\n' + String(docs[d].body ? (docs[d].body.innerText || '') : ''); } catch (_) {}
              }
              var cooldown = __flameExtractCountdownSeconds(combinedText);
              if (cooldown > 0) {
                return { clicked: false, matchedText: null, reason: 'cooldown', resendAfterSeconds: cooldown };
              }
              var ctrl = __flameFindSendCodeControl(docs, allowResend);
              if (!ctrl || !ctrl.el) {
                return { clicked: false, matchedText: null, reason: 'send_button_not_found', resendAfterSeconds: 0 };
              }
              var clickTarget = __flameResolveClickTarget(ctrl.el, false);
              if (__flameDispatchClick(clickTarget)) {
                return { clicked: true, matchedText: ctrl.text, reason: 'ok', resendAfterSeconds: 0 };
              }
              return { clicked: false, matchedText: ctrl.text, reason: 'dispatch_failed', resendAfterSeconds: 0 };
            })();
        """.trimIndent()
    }

    fun buildFillVerificationCodeJs(code: String): String {
        val codeLit = jsStringLiteral(code)
        return """
            (function () {
              $DOM_HELPERS_JS
              $VERIFICATION_DOM_HELPERS_JS
              var code = $codeLit;
              var docs = __flameCollectVerifyDocs().docs;
              var found = __flameFindCodeInputs(docs);
              if (!found.inputs.length) {
                return { filled: false, mode: 'none', valueLength: 0, reason: 'input_not_found' };
              }
              var setterDesc = null;
              try {
                setterDesc = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
              } catch (_) {}
              function __flameSetReactInputValue(el, val) {
                try { el.focus(); } catch (_) {}
                var prevVal = '';
                try { prevVal = String(el.value || ''); } catch (_) {}
                try {
                  if (setterDesc && typeof setterDesc.set === 'function') {
                    setterDesc.set.call(el, val);
                  } else {
                    el.value = val;
                  }
                } catch (_) {
                  el.value = val;
                }
                try {
                  var tracker = el._valueTracker;
                  if (tracker && typeof tracker.setValue === 'function') {
                    tracker.setValue(prevVal);
                  }
                } catch (_) {}
                try {
                  el.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, data: val, inputType: 'insertText' }));
                } catch (_) {
                  try { el.dispatchEvent(new Event('input', { bubbles: true, cancelable: true })); } catch (_) {}
                }
                try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (_) {}
              }
              if (found.mode === 'split') {
                var chars = code.split('');
                var count = Math.min(chars.length, found.inputs.length);
                var readBack = '';
                for (var i = 0; i < count; i++) {
                  __flameSetReactInputValue(found.inputs[i], chars[i]);
                  readBack += String(found.inputs[i].value || '');
                }
                return {
                  filled: readBack === code.slice(0, count),
                  mode: 'split',
                  valueLength: readBack.length,
                  reason: 'ok'
                };
              }
              var inp = found.inputs[0];
              __flameSetReactInputValue(inp, code);
              var actual = String(inp.value || '').trim();
              return {
                filled: actual === code,
                mode: 'single',
                valueLength: actual.length,
                reason: actual === code ? 'ok' : 'value_mismatch'
              };
            })();
        """.trimIndent()
    }

    fun buildClickVerificationSubmitJs(): String = """
        (function () {
          $DOM_HELPERS_JS
          $VERIFICATION_DOM_HELPERS_JS
          var docs = __flameCollectVerifyDocs().docs;
          function __flameIsCancelControl(el, txt) {
            if (!el) return true;
            var cls = typeof el.className === 'string' ? el.className : '';
            if (cls.indexOf('second') !== -1) return true;
            if (txt === '取消' || txt === '返回' || txt === '关闭') return true;
            return false;
          }
          var primaryBtnSelector = '.uc-ui-verify_sms-verify_button.primary:not(.second), ' +
            '[class*="uc_verification_component_btn"][class*="primary"]:not([class*="secondary"])';
          var submitLabels = ['验证', '验证并登录', '确定', '提交', '下一步', '确认'];
          var candidateRoots = [];
          for (var d = 0; d < docs.length; d++) {
            var doc = docs[d];
            var verifyRoot = __flameFindVerifyRoot(doc);
            if (!verifyRoot) continue;
            var docCodeInfo = __flameFindCodeInputs([doc]);
            var hasInputsInDoc = docCodeInfo.inputs.length > 0;
            if (verifyRoot === doc.body && !hasInputsInDoc) continue;
            candidateRoots.push({ root: verifyRoot, isBody: verifyRoot === doc.body, hasInputs: hasInputsInDoc });
          }
          candidateRoots.sort(function (a, b) {
            if (a.hasInputs !== b.hasInputs) return a.hasInputs ? -1 : 1;
            if (a.isBody !== b.isBody) return a.isBody ? 1 : -1;
            return 0;
          });
          for (var cr = 0; cr < candidateRoots.length; cr++) {
            var scopeRoot = candidateRoots[cr].root;
            try {
              var ucBtns = scopeRoot.querySelectorAll(primaryBtnSelector);
              for (var i = 0; i < ucBtns.length; i++) {
                var btn = ucBtns[i];
                if (!__flameIsVerifyVisible(btn)) continue;
                var txt = String(btn.innerText || btn.textContent || '').replace(/\s+/g, '').trim();
                if (__flameIsCancelControl(btn, txt) || __flameIsNonSubmitButtonText(txt)) continue;
                if (__flameIsDisabledControl(btn)) {
                  return { clicked: false, disabled: true, matchedText: txt, reason: 'button_disabled', via: 'uc_primary' };
                }
                var clickTarget = __flameResolveClickTarget(btn, false);
                if (__flameDispatchClick(clickTarget)) {
                  return { clicked: true, disabled: false, matchedText: txt, reason: 'ok', via: 'uc_primary' };
                }
              }
            } catch (_) {}

            for (var l = 0; l < submitLabels.length; l++) {
              var label = submitLabels[l];
              var nodes = scopeRoot.querySelectorAll('button, [role="button"], div, span, a');
              for (var j = 0; j < nodes.length; j++) {
                var el = nodes[j];
                if (!__flameIsVerifyVisible(el)) continue;
                var elTxt = String(el.innerText || el.textContent || '').replace(/\s+/g, '').trim();
                if (elTxt !== label || __flameIsCancelControl(el, elTxt)) continue;
                var hasSameChild = false;
                var children = el.children || [];
                for (var c = 0; c < children.length; c++) {
                  var ct = String(children[c].innerText || children[c].textContent || '').replace(/\s+/g, '').trim();
                  if (ct === elTxt) { hasSameChild = true; break; }
                }
                if (hasSameChild) continue;
                if (__flameIsDisabledControl(el)) {
                  return { clicked: false, disabled: true, matchedText: elTxt, reason: 'button_disabled', via: 'label' };
                }
                var target = __flameResolveClickTarget(el, false);
                if (__flameDispatchClick(target)) {
                  return { clicked: true, disabled: false, matchedText: elTxt, reason: 'ok', via: 'label' };
                }
              }
            }
          }
          var codeInfo = __flameFindCodeInputs(docs);
          if (codeInfo.inputs.length > 0) {
            var lastInput = codeInfo.inputs[codeInfo.inputs.length - 1];
            try { lastInput.focus(); } catch (_) {}
            var keyOpts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
            try { lastInput.dispatchEvent(new KeyboardEvent('keydown', keyOpts)); } catch (_) {}
            try { lastInput.dispatchEvent(new KeyboardEvent('keypress', keyOpts)); } catch (_) {}
            try { lastInput.dispatchEvent(new KeyboardEvent('keyup', keyOpts)); } catch (_) {}
            return { clicked: true, disabled: false, matchedText: 'Enter', reason: 'ok', via: 'enter_fallback' };
          }
          return { clicked: false, disabled: false, matchedText: null, reason: 'submit_not_found', via: 'none' };
        })();
    """.trimIndent()

    /**
     * 只读检查单个会话 DOM 行关联的 React Props/Fiber（有界遍历），提取经严格校验的群聊元数据：
     * - 仅当明确观察到群会话类型（`type === 2` / `conversationType === 2` / `:2:` 前缀 / `isGroup === true`）
     *   且会话 ID 为 15..25 位 ASCII 数字（非 `:1:` 单聊 ID）且群名非空合法时，才返回 `domGroupId` + `domGroupTitle`；
     * - 仅作身份池补充输入，后续仍统一经 `IdentityDisambiguator.matchGroup` 做同名冲突校验，绝不猜测绑定。
     */
    private const val DOM_REACT_GROUP_INSPECTOR_JS = """
        function __flamePickIdStr(obj, keys) {
          if (!obj || typeof obj !== 'object') return null;
          for (var i = 0; i < keys.length; i++) {
            var val = obj[keys[i]];
            if (typeof val === 'string' && val.trim()) return val.trim();
            if (typeof val === 'number' && isFinite(val)) return String(val);
            if (typeof val === 'bigint') return val.toString();
            if (val && typeof val === 'object' && typeof val.toString === 'function') {
              try {
                var s = String(val.toString()).trim();
                if (s && s !== '[object Object]') return s;
              } catch (_) {}
            }
          }
          return null;
        }
        function __flamePickRawField(obj, keys) {
          if (!obj || typeof obj !== 'object') return undefined;
          for (var i = 0; i < keys.length; i++) {
            if (obj[keys[i]] !== undefined && obj[keys[i]] !== null) return obj[keys[i]];
          }
          return undefined;
        }
        function __flameNormTitle(s) {
          return String(s || '').replace(/\s+/g, ' ').trim();
        }
        function __flameInspectConvObject(node) {
          if (!node || typeof node !== 'object' || Array.isArray(node)) return null;
          if (typeof Node !== 'undefined' && node instanceof Node) return null;
          var core = (node.coreInfo && typeof node.coreInfo === 'object')
            ? node.coreInfo
            : ((node.core_info && typeof node.core_info === 'object') ? node.core_info : null);
          var typeVal = __flamePickRawField(node, ['type', 'conversationType', 'conversation_type', 'convType', 'conv_type', 'chatType', 'chat_type']);
          var coreTypeVal = core ? __flamePickRawField(core, ['type', 'conversationType', 'conversation_type', 'convType', 'conv_type']) : undefined;
          var effType = typeVal !== undefined ? typeVal : coreTypeVal;
          var typeStr = effType !== undefined && effType !== null ? String(effType).trim().toLowerCase() : '';
          var isSingle = (effType === 1 || typeStr === '1' || typeStr === 'single' || typeStr === 'one_to_one' || typeStr === 'friend' || typeStr === 'private');
          var isGroup = !isSingle && (
            effType === 2 ||
            typeStr === '2' ||
            typeStr === 'group' ||
            node.isGroup === true ||
            node.is_group === true ||
            (core && (core.isGroup === true || core.is_group === true))
          );

          var idKeys = [
            'conversationShortId', 'conversation_short_id',
            'shortId', 'short_id',
            'convShortId', 'conv_short_id',
            'conversationId', 'conversation_id',
            'convId', 'conv_id',
            'id'
          ];
          var groupId = null;
          var sawSingleColonId = false;
          var sources = core ? [node, core] : [node];
          for (var sIdx = 0; sIdx < sources.length; sIdx++) {
            var src = sources[sIdx];
            for (var kIdx = 0; kIdx < idKeys.length; kIdx++) {
              var rawId = __flamePickIdStr(src, [idKeys[kIdx]]);
              if (!rawId) continue;
              if (/^\d{1,4}:1:/.test(rawId)) {
                sawSingleColonId = true;
                continue;
              }
              if (/^\d{15,25}$/.test(rawId) && isGroup && !groupId) {
                groupId = rawId;
              } else {
                var cm = rawId.match(/^\d{1,4}:2:(\d{15,25})$/);
                if (cm && !isSingle && !groupId) {
                  groupId = cm[1];
                  isGroup = true;
                }
              }
            }
          }
          if (sawSingleColonId) {
            isSingle = true;
            isGroup = false;
            groupId = null;
          }

          var titleKeys = [
            'name', 'title',
            'groupName', 'group_name',
            'convName', 'conv_name',
            'conversationName', 'conversation_name',
            'displayName', 'display_name'
          ];
          var rawTitle = (core ? __flamePickIdStr(core, titleKeys) : null) || __flamePickIdStr(node, titleKeys);
          var cleanTitle = rawTitle ? rawTitle.trim() : null;
          if (cleanTitle && (cleanTitle.length > 80 || /[\x00-\x1F\x7F]/.test(cleanTitle))) {
            cleanTitle = null;
          }

          if (groupId && cleanTitle) {
            return { convType: 'group', groupId: groupId, groupTitle: cleanTitle };
          }
          if (isGroup) {
            return { convType: 'group', groupId: null, groupTitle: cleanTitle };
          }
          if (isSingle) {
            return { convType: 'friend', groupId: null, groupTitle: cleanTitle };
          }
          return null;
        }
        function __flameInspectRowReactGroup(row, rowTitle) {
          var result = { domConversationType: null, domGroupId: null, domGroupTitle: null };
          if (!row) return result;
          var normRowTitle = __flameNormTitle(rowTitle);
          var roots = [];
          try {
            var targets = [row];
            if (row.firstElementChild) targets.push(row.firstElementChild);
            if (row.parentElement) targets.push(row.parentElement);
            for (var t = 0; t < targets.length; t++) {
              var el = targets[t];
              if (!el) continue;
              var ownKeys = Object.keys(el);
              for (var k = 0; k < ownKeys.length; k++) {
                var key = ownKeys[k];
                if (key.indexOf('__reactProps$') === 0 && el[key]) {
                  roots.push(el[key]);
                } else if (key.indexOf('__reactFiber$') === 0 && el[key]) {
                  var fib = el[key];
                  for (var hop = 0; hop < 10 && fib; hop++) {
                    if (fib.memoizedProps && typeof fib.memoizedProps === 'object') {
                      roots.push(fib.memoizedProps);
                    }
                    fib = fib.return;
                  }
                }
              }
            }
          } catch (_) {}

          var queue = [];
          for (var r = 0; r < roots.length; r++) {
            queue.push({ obj: roots[r], depth: 0 });
          }
          var visited = 0;
          var seen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
          var skipProp = {
            children: true, _owner: true, _store: true, ref: true,
            style: true, target: true, currentTarget: true, view: true,
            return: true, child: true, sibling: true, stateNode: true, alternate: true
          };
          while (queue.length > 0 && visited < 80) {
            var cur = queue.shift();
            if (!cur || !cur.obj || typeof cur.obj !== 'object') continue;
            if (typeof Node !== 'undefined' && cur.obj instanceof Node) continue;
            if (typeof Window !== 'undefined' && cur.obj instanceof Window) continue;
            if (seen) {
              if (seen.has(cur.obj)) continue;
              seen.add(cur.obj);
            }
            visited += 1;

            var hit = __flameInspectConvObject(cur.obj);
            if (hit) {
              var hitNorm = hit.groupTitle ? __flameNormTitle(hit.groupTitle) : '';
              var titleMatches = !normRowTitle || !hitNorm || hitNorm === normRowTitle;
              if (hit.convType === 'group' && hit.groupId && hit.groupTitle && (!normRowTitle || hitNorm === normRowTitle)) {
                result.domConversationType = 'group';
                result.domGroupId = hit.groupId;
                result.domGroupTitle = hit.groupTitle;
                return result;
              }
              if (hit.convType === 'group' && titleMatches && !result.domConversationType) {
                result.domConversationType = 'group';
              } else if (hit.convType === 'friend' && titleMatches && !result.domConversationType) {
                result.domConversationType = 'friend';
              }
            }

            if (cur.depth < 3 && !Array.isArray(cur.obj)) {
              var keys;
              try { keys = Object.keys(cur.obj); } catch (_) { continue; }
              var maxK = Math.min(keys.length, 24);
              for (var ki = 0; ki < maxK; ki++) {
                var propName = keys[ki];
                if (skipProp[propName] || propName.indexOf('__react') === 0 || propName.indexOf('on') === 0) continue;
                var val;
                try { val = cur.obj[propName]; } catch (_) { continue; }
                if (val && typeof val === 'object') {
                  queue.push({ obj: val, depth: cur.depth + 1 });
                }
              }
            }
          }
          return result;
        }
    """

    fun buildCollectVisibleGroupIdentitiesJs(bundle: SelectorBundle): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val itemLit = jsStringLiteral(bundle.conversationItem)
        val titleLit = jsStringLiteral(bundle.conversationTitle)
        return """
            (function () {
              $DOM_HELPERS_JS
              $DOM_REACT_GROUP_INSPECTOR_JS
              var list = __flameUniqueVisible($listLit);
              if (!list) return { groups: [] };
              var rows = list.querySelectorAll($itemLit);
              var groups = [];
              var seen = Object.create(null);
              for (var i = 0; i < rows.length; i++) {
                var row = rows[i];
                if (!__flameIsEffectivelyVisible(row)) continue;
                var titleEl = row.querySelector($titleLit);
                var title = titleEl ? __flameFirstNonEmptyLine(titleEl.innerText || titleEl.textContent || '') : '';
                var reactMeta = __flameInspectRowReactGroup(row, title);
                if (reactMeta && reactMeta.domGroupId && reactMeta.domGroupTitle) {
                  var key = reactMeta.domGroupId + '|' + reactMeta.domGroupTitle;
                  if (!seen[key]) {
                    seen[key] = true;
                    groups.push({
                      platform_conversation_id: reactMeta.domGroupId,
                      title: reactMeta.domGroupTitle,
                      conversation_type: 'group'
                    });
                  }
                }
              }
              return { groups: groups };
            })();
        """.trimIndent()
    }

    private const val CONVERSATION_SCROLLER_HELPER_JS = """
        function __flameIsScrollableY(el) {
          if (!el) return false;
          var ch = el.clientHeight || 0;
          var sh = el.scrollHeight || 0;
          if (ch <= 0 || sh <= ch + 5) return false;
          try {
            var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
            var oy = st ? String(st.overflowY || '') : '';
            if (oy === 'hidden' || oy === 'clip') return false;
          } catch (_) {}
          return true;
        }
        function __flameResolveConversationScroller(listEl) {
          if (!listEl) return { el: null, source: 'none' };
          if (__flameIsScrollableY(listEl)) {
            return { el: listEl, source: 'list' };
          }
          try {
            var best = null;
            var bestOverflow = 0;
            var nodes = listEl.querySelectorAll('div, ul, section');
            var limit = Math.min(nodes.length, 60);
            for (var i = 0; i < limit; i++) {
              var cand = nodes[i];
              if (!__flameIsScrollableY(cand)) continue;
              var overflow = (cand.scrollHeight || 0) - (cand.clientHeight || 0);
              if (overflow > bestOverflow) {
                bestOverflow = overflow;
                best = cand;
              }
            }
            if (best) return { el: best, source: 'descendant' };
          } catch (_) {}
          try {
            var parent = listEl.parentElement;
            for (var p = 0; p < 4 && parent && parent !== document.body; p++) {
              if (__flameIsScrollableY(parent)) {
                return { el: parent, source: 'ancestor' };
              }
              parent = parent.parentElement;
            }
          } catch (_) {}
          return { el: listEl, source: 'fallback' };
        }
        function __flameDispatchScrollSignals(scroller, listEl, wheelDeltaY) {
          try { scroller.dispatchEvent(new Event('scroll', { bubbles: false })); } catch (_) {}
          if (listEl && listEl !== scroller) {
            try { listEl.dispatchEvent(new Event('scroll', { bubbles: false })); } catch (_) {}
          }
          if (wheelDeltaY && wheelDeltaY !== 0) {
            try {
              var rect = scroller.getBoundingClientRect ? scroller.getBoundingClientRect() : null;
              var cx = rect ? (rect.left + rect.width / 2) : 160;
              var cy = rect ? (rect.top + rect.height / 2) : 300;
              var target = (document.elementFromPoint && rect && rect.width > 0 && rect.height > 0)
                ? (document.elementFromPoint(cx, cy) || scroller)
                : scroller;
              var wheelOpts = {
                bubbles: true,
                cancelable: true,
                view: window,
                deltaX: 0,
                deltaY: wheelDeltaY,
                deltaMode: 0,
                clientX: cx,
                clientY: cy
              };
              target.dispatchEvent(new WheelEvent('wheel', wheelOpts));
              if (target !== scroller) {
                scroller.dispatchEvent(new WheelEvent('wheel', wheelOpts));
              }
            } catch (_) {}
          }
        }
    """

    fun buildScrollAndCollectChatsJs(bundle: SelectorBundle): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val itemLit = jsStringLiteral(bundle.conversationItem)
        val titleLit = jsStringLiteral(bundle.conversationTitle)
        val streakLit = jsStringLiteral(bundle.conversationStreak)
        val streakDaysLit = jsStringLiteral(bundle.conversationStreakDays)
        return """
            (function () {
              $DOM_HELPERS_JS
              $DOM_REACT_GROUP_INSPECTOR_JS
              $CONVERSATION_SCROLLER_HELPER_JS
              var listEl = __flameUniqueVisible($listLit);
              if (!listEl) {
                return { listFound: false, atBottom: true, items: [] };
              }
              var resolvedScroller = __flameResolveConversationScroller(listEl);
              var scroller = resolvedScroller.el || listEl;
              var rows = listEl.querySelectorAll($itemLit);
              var items = [];
              for (var i = 0; i < rows.length; i++) {
                var row = rows[i];
                if (!__flameIsEffectivelyVisible(row)) continue;
                var titleEl = row.querySelector($titleLit);
                if (!titleEl) continue;
                var title = __flameFirstNonEmptyLine(titleEl.innerText || titleEl.textContent || '');
                if (!title) continue;

                var streakDays = null;
                var streakKind = null;
                var streakLabel = null;
                var streakIconVariant = null;
                var streakLitToday = null;
                var hasStreakIcon = false;
                var streakEl = row.querySelector($streakLit);
                if (streakEl) {
                  var daysEl = streakEl.querySelector($streakDaysLit);
                  var rawStreakText = daysEl
                    ? String(daysEl.innerText || daysEl.textContent || '')
                    : String(streakEl.innerText || streakEl.textContent || '');
                  rawStreakText = rawStreakText.replace(/\s+/g, ' ').trim();
                  if (!rawStreakText && daysEl) {
                    rawStreakText = String(streakEl.innerText || streakEl.textContent || '').replace(/\s+/g, ' ').trim();
                  }
                  if (/^\d+$/.test(rawStreakText)) {
                    var parsedDays = parseInt(rawStreakText, 10);
                    if (parsedDays > 0) {
                      streakDays = parsedDays;
                    }
                  } else if (rawStreakText) {
                    streakLabel = rawStreakText;
                  }
                  var icon = streakEl.querySelector("img[src*='flame_icon']");
                  var src = icon ? String(icon.getAttribute('src') || '').trim() : '';
                  if (src) {
                    hasStreakIcon = true;
                    var lowerSrc = src.toLowerCase();
                    if (lowerSrc.indexOf('/couple/') !== -1) streakKind = 'couple';
                    else if (lowerSrc.indexOf('/family/') !== -1) streakKind = 'family';
                    else if (lowerSrc.indexOf('/soulmate/') !== -1) streakKind = 'soulmate';
                    else if (lowerSrc.indexOf('/mate/') !== -1) streakKind = 'mate';
                    else if (lowerSrc.indexOf('/bosom/') !== -1) streakKind = 'bosom';
                    else if (lowerSrc.indexOf('/normal/') !== -1) streakKind = 'normal';
                    try {
                      var cleanSrc = src.split(/[?#]/, 1)[0];
                      var marker = 'flame_icon/';
                      var mIdx = cleanSrc.toLowerCase().indexOf(marker);
                      if (mIdx !== -1) {
                        var tail = cleanSrc.slice(mIdx + marker.length).replace(/^\/+/, '');
                        if (tail && tail.length <= 80 && tail.indexOf('..') === -1 && /^[a-zA-Z0-9._\/-]+$/.test(tail)) {
                          streakIconVariant = tail;
                        }
                      }
                    } catch (_) {}
                  }
                  if (streakIconVariant) {
                    var slashIdx = streakIconVariant.lastIndexOf('/');
                    var iconFileName = slashIdx !== -1 ? streakIconVariant.slice(slashIdx + 1) : streakIconVariant;
                    var lowerFileName = String(iconFileName || '').toLowerCase();
                    if (lowerFileName.indexOf('gray_') !== -1) {
                      streakLitToday = false;
                    } else if (iconFileName &&
                        typeof streakDays === 'number' && streakDays > 0 &&
                        (!streakLabel || (streakLabel.indexOf('重燃') === -1 && streakLabel.indexOf('消失') === -1 && streakLabel.indexOf('点亮中') === -1))) {
                      streakLitToday = true;
                    }
                  }
                }

                var reactMeta = __flameInspectRowReactGroup(row, title);

                items.push({
                  title: title,
                  streakDays: streakDays,
                  streakKind: streakKind,
                  streakLabel: streakLabel,
                  streakIconVariant: streakIconVariant,
                  streakLitToday: streakLitToday,
                  hasStreakIcon: hasStreakIcon,
                  domConversationType: reactMeta ? reactMeta.domConversationType : null,
                  domGroupId: reactMeta ? reactMeta.domGroupId : null,
                  domGroupTitle: reactMeta ? reactMeta.domGroupTitle : null
                });
              }

              var sTop = Math.round(scroller.scrollTop || 0);
              var sHeight = Math.round(scroller.scrollHeight || 0);
              var cHeight = Math.round(scroller.clientHeight || 0);
              var atBottom = (sTop + cHeight >= sHeight - 5);
              var protoInFlight = typeof window.__flameProtoInFlight === 'number' ? Math.max(0, window.__flameProtoInFlight) : 0;
              var lastProtoAt = typeof window.__flameLastProtoAt === 'number' ? window.__flameLastProtoAt : 0;
              var protoQuietMs = lastProtoAt > 0 ? Math.max(0, Date.now() - lastProtoAt) : -1;
              return {
                listFound: true,
                atBottom: atBottom,
                scrollerSource: resolvedScroller.source,
                visibleRowCount: rows.length,
                scrollTop: sTop,
                scrollHeight: sHeight,
                clientHeight: cHeight,
                protoInFlight: protoInFlight,
                protoQuietMs: protoQuietMs,
                items: items
              };
            })();
        """.trimIndent()
    }

    fun buildReadConversationSyncStateJs(bundle: SelectorBundle): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val itemLit = jsStringLiteral(bundle.conversationItem)
        return """
            (function () {
              $VISIBILITY_HELPERS_JS
              $CONVERSATION_SCROLLER_HELPER_JS
              var listEl = __flameUniqueVisible($listLit);
              if (!listEl) {
                return { listFound: false, scrollHeight: 0, clientHeight: 0, visibleRowCount: 0, protoInFlight: 0, protoQuietMs: -1 };
              }
              var resolvedScroller = __flameResolveConversationScroller(listEl);
              var scroller = resolvedScroller.el || listEl;
              var protoInFlight = typeof window.__flameProtoInFlight === 'number' ? Math.max(0, window.__flameProtoInFlight) : 0;
              var lastProtoAt = typeof window.__flameLastProtoAt === 'number' ? window.__flameLastProtoAt : 0;
              var protoQuietMs = lastProtoAt > 0 ? Math.max(0, Date.now() - lastProtoAt) : -1;
              return {
                listFound: true,
                scrollHeight: Math.round(scroller.scrollHeight || 0),
                clientHeight: Math.round(scroller.clientHeight || 0),
                visibleRowCount: Array.from(listEl.querySelectorAll($itemLit)).filter(__flameIsEffectivelyVisible).length,
                protoInFlight: protoInFlight,
                protoQuietMs: protoQuietMs
              };
            })();
        """.trimIndent()
    }

    fun buildScrollConversationListStepJs(
        bundle: SelectorBundle,
        deltaPx: Int = 900,
        nudgeBottom: Boolean = false,
    ): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val nudgeExpr = if (nudgeBottom) "true" else "false"
        return """
            (function () {
              $VISIBILITY_HELPERS_JS
              $CONVERSATION_SCROLLER_HELPER_JS
              var listEl = __flameUniqueVisible($listLit);
              if (!listEl) return { listFound: false, atBottom: true };
              var resolvedScroller = __flameResolveConversationScroller(listEl);
              var scroller = resolvedScroller.el || listEl;
              var delta = $deltaPx;
              var nudge = $nudgeExpr;
              var beforeTop = scroller.scrollTop || 0;
              var maxTop = Math.max(0, (scroller.scrollHeight || 0) - (scroller.clientHeight || 0));
              if (delta === 0) {
                scroller.scrollTop = 0;
                __flameDispatchScrollSignals(scroller, listEl, 0);
              } else if (nudge) {
                var pullBack = Math.max(0, maxTop - Math.min(96, Math.max(32, Math.floor((scroller.clientHeight || 400) * 0.12))));
                if (maxTop > 0 && pullBack < maxTop) {
                  scroller.scrollTop = pullBack;
                  __flameDispatchScrollSignals(scroller, listEl, 0);
                }
                scroller.scrollTop = scroller.scrollHeight || (beforeTop + delta);
                __flameDispatchScrollSignals(scroller, listEl, Math.max(240, delta));
              } else {
                var nextTop = Math.max(0, beforeTop + delta);
                scroller.scrollTop = nextTop;
                __flameDispatchScrollSignals(scroller, listEl, delta);
              }
              var afterTop = Math.round(scroller.scrollTop || 0);
              var sHeight = Math.round(scroller.scrollHeight || 0);
              var cHeight = Math.round(scroller.clientHeight || 0);
              return {
                listFound: true,
                scrollerSource: resolvedScroller.source,
                atBottom: (afterTop + cHeight >= sHeight - 5),
                scrollTop: afterTop,
                beforeScrollTop: Math.round(beforeTop),
                scrollHeight: sHeight,
                clientHeight: cHeight
              };
            })();
        """.trimIndent()
    }

    private const val TITLE_MATCH_HELPER_JS = """
        function __flameNormalizeMatchTitle(raw) {
          var s = String(raw || '').normalize('NFKC')
            .replace(/[\u200B\u200C\u200D\uFEFF]/g, '')
            .replace(/\s+/g, ' ')
            .trim();
          s = s.replace(/\s*[(（]\d+\+?[)）]$/, '').trim();
          return s;
        }
    """

    private const val SEARCH_INPUT_HELPER_JS = """
        function __flameSearchInput(selectors) {
          for (var i = 0; i < selectors.length; i++) {
            var inputs;
            try { inputs = document.querySelectorAll(selectors[i]); } catch (_) { continue; }
            var hit = null;
            for (var j = 0; j < inputs.length; j++) {
              var el = inputs[j];
              if (!__flameIsEffectivelyVisible(el) || el.disabled || el.readOnly || el.type === 'hidden') continue;
              if (hit) return null;
              hit = el;
            }
            if (hit) return hit;
          }
          return null;
        }
    """

    fun buildClearSearchInputIfNonEmptyJs(bundle: SelectorBundle): String =
        buildFillSearchInputJs(bundle, "")

    fun buildFillSearchInputJs(bundle: SelectorBundle, query: String): String {
        val selectorsLit = jsStringArrayLiteral(searchInputSelectors(bundle))
        val queryLit = jsStringLiteral(query)
        val rowsLit = jsStringLiteral(bundle.searchResultItem)
        return """
            (function () {
              $DOM_HELPERS_JS
              $SEARCH_INPUT_HELPER_JS
              var input = __flameSearchInput($selectorsLit);
              if (!input) return { found: false };
              var nextVal = $queryLit;
              var prev = String(input.value || '');
              if (!nextVal) {
                var panelVisible = Array.from(document.querySelectorAll($rowsLit)).some(__flameIsEffectivelyVisible);
                if (!prev && !panelVisible) return { found: true, cleared: false };
                var wrap = input.closest('.semi-input-wrapper');
                var clearBtn = wrap && wrap.querySelector('.semi-input-clearbtn');
                if (__flameIsEffectivelyVisible(clearBtn)) __flameDispatchClick(clearBtn);
              } else {
                __flameDispatchClick(input);
              }
              // 点击后 React 可能已替换输入框，重新选取并使用原生 setter 触发受控输入。
              input = __flameSearchInput($selectorsLit);
              if (!input) return { found: false };
              try { input.focus(); } catch (_) {}
              try {
                var desc = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                if (desc && desc.set) desc.set.call(input, nextVal);
                else input.value = nextVal;
                var tracker = input._valueTracker;
                if (tracker && typeof tracker.setValue === 'function') {
                  tracker.setValue(prev === nextVal ? (nextVal ? '' : ' ') : prev);
                }
              } catch (_) { input.value = nextVal; }
              try {
                input.dispatchEvent(new InputEvent('input', {
                  bubbles: true, inputType: nextVal ? 'insertText' : 'deleteContentBackward', data: nextVal || null
                }));
              } catch (_) { input.dispatchEvent(new Event('input', { bubbles: true })); }
              input.dispatchEvent(new Event('change', { bubbles: true }));
              if (!nextVal) input.blur();
              var live = __flameSearchInput($selectorsLit);
              var retained = !!live && live.value === nextVal;
              return { found: true, retained: retained, cleared: !nextVal && retained };
            })();
        """.trimIndent()
    }

    fun buildSearchAndOpenJs(
        bundle: SelectorBundle,
        targetName: String,
        candidateIndex: Int = 0,
    ): String {
        val selectorsLit = jsStringArrayLiteral(searchInputSelectors(bundle))
        val searchResultItemLit = jsStringLiteral(bundle.searchResultItem)
        val conversationItemLit = jsStringLiteral(bundle.conversationItem)
        val nameSelectorsLit = jsStringArrayLiteral(bundle.searchNameSelectors + bundle.conversationTitle)
        val highlightSelectorsLit = jsStringArrayLiteral(bundle.searchNameExactSelectors)
        val searchChatBtnLit = jsStringLiteral(bundle.searchChatBtn)
        val targetLit = jsStringLiteral(targetName)
        return """
            (function () {
              $DOM_HELPERS_JS
              $SEARCH_INPUT_HELPER_JS
              $TITLE_MATCH_HELPER_JS
              $DOM_REACT_GROUP_INSPECTOR_JS
              var targetName = $targetLit;
              var input = __flameSearchInput($selectorsLit);
              if (!input || input.value !== targetName || !targetName.trim()) {
                return { queryMatches: false, clicked: false, totalMatches: 0 };
              }
              var normTarget = __flameNormalizeMatchTitle(targetName);
              var nameSels = $nameSelectorsLit;
              function titleOf(item) {
                // 搜索高亮可能只是昵称的一部分。只比较整行标题，不能拿高亮片段或聊天正文作候选。
                for (var i = 0; i < nameSels.length; i++) {
                  var el = Array.from(item.querySelectorAll(nameSels[i])).find(__flameIsEffectivelyVisible);
                  if (el) {
                    var t = __flameFirstNonEmptyLine(el.innerText || el.textContent || '');
                    if (t) return { row: item, el: el, title: t };
                  }
                }
                var first = __flameFirstNonEmptyLine(item.innerText || '');
                // 旧版搜索面板可能只有高亮和「发消息」按钮。高亮须占满完整标题行。
                var highlightSelectors = $highlightSelectorsLit;
                for (var k = 0; k < highlightSelectors.length; k++) {
                  var mark = item.querySelector(highlightSelectors[k]);
                  if (!__flameIsEffectivelyVisible(mark)) continue;
                  var whole = __flameFirstNonEmptyLine(mark.parentElement.innerText || '');
                  return whole && first === whole ? { row: item, el: mark, title: whole } : null;
                }
                return first ? { row: item, el: item, title: first } : null;
              }
              var rows = Array.from(document.querySelectorAll($searchResultItemLit)).filter(__flameIsEffectivelyVisible);
              var panelSelector = '[class*="SearchPanel"], [class*="searchPanel"], [class*="search-panel"]';
              if (!rows.length) {
                rows = Array.from(document.querySelectorAll($conversationItemLit)).filter(function(row) {
                  return !!row.closest(panelSelector) && __flameIsEffectivelyVisible(row);
                });
              }
              var matches = rows.map(titleOf).filter(function (match) {
                return match && (match.title === targetName ||
                  (!!normTarget && __flameNormalizeMatchTitle(match.title) === normTarget));
              });
              var searchNoResult = false;
              if (!rows.length) {
                var panels = document.querySelectorAll(panelSelector);
                searchNoResult = Array.from(panels).some(function (panel) {
                  return __flameIsEffectivelyVisible(panel) && /无搜索结果|暂无相关结果|没有找到|暂无搜索结果/.test(panel.innerText || '');
                });
              }
              var result = { clicked: false, queryMatches: true, totalMatches: matches.length,
                             searchPanelRows: rows.length, searchNoResult: searchNoResult };
              if (matches.length === 1 && $candidateIndex === 0) {
                var match = matches[0];
                var btn = match.row.querySelector($searchChatBtnLit);
                if (match.row.matches($conversationItemLit)) {
                  var meta = __flameInspectRowReactGroup(match.row, match.title);
                  result.rowType = meta.domConversationType;
                  result.rowGroupId = meta.domGroupId;
                }
                result.clicked = __flameDispatchClick(__flameIsEffectivelyVisible(btn) ? btn : match.el);
              }
              return result;
            })();
        """.trimIndent()
    }

    fun buildClickListItemByTitleJs(
        bundle: SelectorBundle,
        targetName: String,
        candidateIndex: Int = 0,
        additionalTitles: List<String> = emptyList(),
    ): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val convItemLit = jsStringLiteral(bundle.conversationItem)
        val convTitleLit = jsStringLiteral(bundle.conversationTitle)
        val titlesLit = jsStringArrayLiteral(listOf(targetName) + additionalTitles)
        return """
            (function () {
              $DOM_HELPERS_JS
              $CONVERSATION_SCROLLER_HELPER_JS
              $TITLE_MATCH_HELPER_JS
              $DOM_REACT_GROUP_INSPECTOR_JS
              var titles = $titlesLit;
              var normalized = titles.map(__flameNormalizeMatchTitle);
              var listEl = __flameUniqueVisible($listLit);
              if (!listEl) return { listFound: false, totalMatches: 0 };
              var scroller = __flameResolveConversationScroller(listEl).el || listEl;
              var sTop = Math.round(scroller.scrollTop || 0);
              var cHeight = Math.round(scroller.clientHeight || 0);
              var sHeight = Math.round(scroller.scrollHeight || 0);
              var rows = Array.from(listEl.querySelectorAll($convItemLit)).filter(__flameIsEffectivelyVisible);
              var matches = [];
              rows.forEach(function (row) {
                var el = Array.from(row.querySelectorAll($convTitleLit)).find(__flameIsEffectivelyVisible);
                if (!el) return;
                var title = __flameFirstNonEmptyLine(el.innerText || el.textContent || '');
                var norm = __flameNormalizeMatchTitle(title);
                if (!norm) return;
                var index = normalized.indexOf(norm);
                if (index >= 0) matches.push({ row: row, el: el, title: title, index: index });
              });
              var result = {
                clicked: false, totalMatches: matches.length, visibleRows: rows.length, listFound: true,
                atBottom: sTop + cHeight >= sHeight - 5, scrollTop: sTop, clientHeight: cHeight,
                scrollHeight: sHeight, protoInFlight: Math.max(0, Number(window.__flameProtoInFlight) || 0)
              };
              if (matches.length === 1 && $candidateIndex === 0) {
                var match = matches[0];
                var meta = __flameInspectRowReactGroup(match.row, match.title);
                result.rowType = meta.domConversationType;
                result.rowGroupId = meta.domGroupId;
                result.titleIndex = match.index;
                result.clicked = __flameDispatchClick(match.el);
              }
              return result;
            })();
        """.trimIndent()
    }


    fun buildReadRightTitleJs(bundle: SelectorBundle): String {
        val rightTitleLit = jsStringLiteral(bundle.rightTitle)
        return """
            (function () {
              $VISIBILITY_HELPERS_JS
              var el = __flameUniqueVisible($rightTitleLit);
              if (!el) return { found: false, rawTitle: null };
              var text = String(el.innerText || el.textContent || '').trim();
              return { found: true, rawTitle: text || null };
            })();
        """.trimIndent()
    }

    fun buildCheckEditorEmptyJs(bundle: SelectorBundle): String {
        val selectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        return """
            (function () {
              $DOM_HELPERS_JS
              var hit = __flameFirstVisible($selectorsLit);
              if (!hit || !hit.el) {
                return { editorFound: false, editorVisible: false, empty: false, strippedLength: 0 };
              }
              var raw = String(hit.el.innerText || hit.el.textContent || '');
              var stripped = raw.replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '');
              var hasEmbedded = !!hit.el.querySelector('img, [data-slate-void="true"], canvas, video, iframe, audio');
              return {
                editorFound: true,
                editorVisible: true,
                empty: stripped.length === 0 && !hasEmbedded,
                hasEmbedded: hasEmbedded,
                strippedLength: stripped.length
              };
            })();
        """.trimIndent()
    }

    /** 仅当可见编辑器存在且确实包含待发送文本或嵌入式表情节点（img / slate-void）时返回 hasDraft=true。 */
    fun buildInspectPendingStickerDraftJs(
        bundle: SelectorBundle,
        requireStickerMatch: Boolean = false,
    ): String {
        val selectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        return """
            (function () {
              $DOM_HELPERS_JS
              var hit = __flameFirstVisible($selectorsLit);
              if (!hit || !hit.el) {
                return { editorFound: false, hasDraft: false, hasEmbedded: false, canPublish: false };
              }
              var raw = String(hit.el.innerText || hit.el.textContent || '');
              var stripped = raw.replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '');
              var hasEmbedded = !!hit.el.querySelector('img, [data-slate-void="true"], canvas, video, iframe, audio');
              var canPublish = $requireStickerMatch
                ? !!(window.__flameMediaBefore && window.__flameMediaBefore.sticker && window.__flameMediaBefore.sticker.canPublish())
                : false;
              return {
                editorFound: true,
                hasDraft: stripped.length > 0 || hasEmbedded,
                hasEmbedded: hasEmbedded && stripped.length === 0,
                canPublish: canPublish
              };
            })();
        """.trimIndent()
    }

    fun buildInsertTextExecCommandJs(bundle: SelectorBundle, text: String): String {
        val selectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        val textLit = jsStringLiteral(text)
        return """
            (function () {
              $DOM_HELPERS_JS
              var hit = __flameFirstVisible($selectorsLit);
              if (!hit || !hit.el) {
                return { ok: false, reason: 'editor_not_found' };
              }
              var editor = hit.el;
              var existing = String(editor.innerText || editor.textContent || '').replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '');
              var hasEmbedded = !!editor.querySelector('img, [data-slate-void="true"], canvas, video, iframe, audio');
              if (existing.length > 0 || hasEmbedded) {
                return { ok: false, reason: 'editor_not_empty' };
              }

              editor.focus();
              try {
                var sel = window.getSelection();
                var range = document.createRange();
                range.selectNodeContents(editor);
                range.collapse(false);
                sel.removeAllRanges();
                sel.addRange(range);
              } catch (_) {}

              var lines = String($textLit).split('\n');
              var allExecOk = true;
              for (var i = 0; i < lines.length; i++) {
                if (lines[i].length > 0) {
                  var ok = false;
                  try {
                    ok = document.execCommand('insertText', false, lines[i]);
                  } catch (_) {
                    ok = false;
                  }
                  if (!ok) allExecOk = false;
                }
                if (i < lines.length - 1) {
                  var brOk = false;
                  try {
                    brOk = document.execCommand('insertLineBreak', false, null);
                  } catch (_) {
                    brOk = false;
                  }
                  if (!brOk) {
                    try {
                      brOk = document.execCommand('insertText', false, '\n');
                    } catch (_) {}
                  }
                }
              }

              return { ok: true, execReturn: allExecOk };
            })();
        """.trimIndent()
    }

    fun buildVerifyEditorTextAndSendReadyJs(
        bundle: SelectorBundle,
        expectedText: String,
    ): String {
        val editorSelectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        val sendButtonsLit = jsStringArrayLiteral(bundle.sendButtons)
        val normalizedExpectedLit = jsStringLiteral(stripBlankAndZeroWidth(expectedText))
        return """
            (function () {
              $DOM_HELPERS_JS
              var hit = __flameFirstVisible($editorSelectorsLit);
              if (!hit || !hit.el) {
                return { editorFound: false, textMatched: false, sendButtonReady: false };
              }
              var actualStripped = String(hit.el.innerText || hit.el.textContent || '')
                .replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '');
              var expectedStripped = $normalizedExpectedLit;
              var textMatched = expectedStripped.length > 0 && actualStripped === expectedStripped;

              var sendHit = __flameFirstVisible($sendButtonsLit);
              var sendReady = !!(
                sendHit &&
                sendHit.el &&
                !sendHit.el.disabled &&
                sendHit.el.getAttribute('aria-disabled') !== 'true'
              );
              return {
                editorFound: true,
                textMatched: textMatched,
                sendButtonReady: sendReady
              };
            })();
        """.trimIndent()
    }

    private const val MEDIA_CLICK_GUARD_JS = """
        var mediaBefore = window.__flameMediaBefore;
        if (!mediaBefore || !mediaBefore.sameChat()) return { clicked: false, reason: 'conversation_changed' };
        mediaBefore.rememberRows();
    """

    fun buildClickSendButtonJs(
        bundle: SelectorBundle,
        expectedText: String? = null,
        stickerClickWallMs: Long = 0L,
        publishWallMs: Long = 0L,
    ): String {
        val sendButtonsLit = jsStringArrayLiteral(bundle.sendButtons)
        val effectivePublishWallMs = if (publishWallMs > 0L) publishWallMs else stickerClickWallMs
        val clickGuard = if (expectedText == null) {
            """
                var mediaBefore = window.__flameMediaBefore;
                if (!mediaBefore || !mediaBefore.sameChat()) {
                  return { clicked: false, dispatchedAnyClick: false, reason: 'conversation_changed' };
                }
                if (!mediaBefore.sticker || !mediaBefore.sticker.matchesFirstClick($stickerClickWallMs) ||
                    !mediaBefore.sticker.canPublish()) {
                  return { clicked: false, dispatchedAnyClick: false, reason: 'sticker_activity' };
                }
                mediaBefore.sticker.beginPublish($effectivePublishWallMs);
            """.trimIndent()
        } else {
            val editorSelectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
            val expectedLit = jsStringLiteral(stripBlankAndZeroWidth(expectedText))
            """
                var before = window.__flameTextBefore;
                var editor = __flameFirstVisible($editorSelectorsLit);
                if (!before || !before.sameChat() || !editor || !before.editor.has(editor.el) ||
                    !__flameIsEffectivelyVisible(editor.el) ||
                    !!editor.el.querySelector('img, [data-slate-void="true"], canvas, video, iframe, audio') ||
                    String(editor.el.innerText || '').replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '') !== $expectedLit) {
                  return { clicked: false, dispatchedAnyClick: false, reason: 'text_changed' };
                }
                // 落库期间可能补入历史消息，点击前一并标记为已有行。
                before.rememberRows();
                before.clickedAt = Date.now();
            """.trimIndent()
        }
        val postDispatch = if (expectedText == null) {
            "mediaBefore.sticker.captureLocal();"
        } else {
            ""
        }
        return """
            (function () {
              $DOM_HELPERS_JS
              var sendHit = __flameFirstVisible($sendButtonsLit);
              if (!sendHit || !__flameIsEffectivelyVisible(sendHit.el)) {
                return { clicked: false, dispatchedAnyClick: false, reason: 'send_button_not_visible' };
              }
              var btn = sendHit.el;
              if (btn.disabled || btn.getAttribute('aria-disabled') === 'true') {
                return { clicked: false, dispatchedAnyClick: false, reason: 'send_button_disabled' };
              }
              $clickGuard
              __flameDispatchClick(btn);
              $postDispatch
              return { clicked: true, dispatchedAnyClick: true, selector: sendHit.selector };
            })();
        """.trimIndent()
    }

    fun buildSampleTextConfirmJs(
        bundle: SelectorBundle,
        normalizedTargetText: String,
        captureBaseline: Boolean = false,
    ): String {
        val failureMarkersLit = jsStringArrayLiteral(bundle.sendFailureMarkers)
        val editorSelectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        val boxesLit = jsStringLiteral(bundle.mediaMessageBoxes)
        val contentLit = jsStringLiteral(bundle.mediaMessageContent)
        val targetLit = jsStringLiteral(stripBlankAndZeroWidth(normalizedTargetText))
        return """
            (function () {
              $DOM_HELPERS_JS
              $SEND_CONFIRM_HELPERS_JS
              var failures = __flameFailureMarkers($failureMarkersLit);
              var expected = $targetLit;
              var editor = __flameFirstVisible($editorSelectorsLit);
              if (!expected || !editor || !__flameIsEffectivelyVisible(editor.el)) return null;
              function normalized(el) {
                return String(el.innerText || '').replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '');
              }
              var editorText = normalized(editor.el);
              var boxes = document.querySelectorAll($boxesLit);
              var matchCount = 0;
              var tail = null;
              var tailMatches = false;
              for (var i = 0; i < boxes.length; i++) {
                var box = boxes[i];
                if (!__flameIsEffectivelyVisible(box)) continue;
                tail = box;
                tailMatches = false;
                var ownContent = __flameOwnContent(box, $contentLit);
                if (!ownContent) continue;
                if (normalized(ownContent) !== expected) continue;
                matchCount++;
                tailMatches = true;
              }

              // 只保存弱引用和计数。历史行补时间、显隐变化、重绘或向上加载历史都不能单独证明新增。
              if ($captureBaseline) {
                if (editorText !== expected) return { baselineReady: false };
                var baseline = __flameCaptureRows($boxesLit, ${jsStringLiteral(bundle.rightTitle)}, failures, false);
                if (!baseline) return { baselineReady: false };
                baseline.editor = new WeakSet([editor.el]);
                baseline.count = matchCount;
                window.__flameTextBefore = baseline;
                return { baselineReady: true };
              }
              var before = window.__flameTextBefore;
              if (!before || !before.clickedAt || !before.sameChat() || !before.editor.has(editor.el)) return null;
              var newTail = tailMatches && before.isNew(tail) && matchCount > before.count;
              // 请求成功本身不代表发送成功，仍需出现新气泡且输入框清空。
              var network = __flameSendNetwork(before.clickedAt, false);
              return {
                failureMarkerHit: network.failed || __flameNewFailure(before, failures),
                editorEmpty: editorText.length === 0,
                outgoingTextMatched: newTail && !network.pending && !__flameIsSending(tail)
              };
            })();
        """.trimIndent()
    }

    fun buildSampleOutgoingMediaMultisetJs(
        bundle: SelectorBundle,
        netSinceEpochMs: Long = 0L,
        captureBaseline: Boolean = false,
    ): String = buildMediaSampleJs(bundle, netSinceEpochMs, captureBaseline)

    internal fun buildStickerBaselineJs(
        bundle: SelectorBundle,
        selfUid: String?,
        peerUid: String?,
        groupId: String?,
        historySettled: Boolean = true,
        targetType: String? = when {
            groupId != null -> "group"
            peerUid != null -> "friend"
            else -> null
        },
        peerConflict: Boolean = false,
        cachedPeerUid: String? = null,
        foreignPeerUids: Collection<String> = emptyList(),
    ): String = buildMediaSampleJs(
        bundle, 0L, captureBaseline = true,
        stickerSetup = stickerEvidenceJs(
            bundle = bundle,
            selfUid = selfUid,
            peerUid = peerUid,
            groupId = groupId,
            historySettled = historySettled,
            targetType = targetType,
            peerConflict = peerConflict,
            cachedPeerUid = cachedPeerUid,
            foreignPeerUids = foreignPeerUids,
        ),
    )

    internal fun buildStickerPollJs(bundle: SelectorBundle, clickWallMs: Long): String =
        buildMediaSampleJs(bundle, clickWallMs, captureBaseline = false, stickerSetup = "")

    private fun buildMediaSampleJs(
        bundle: SelectorBundle,
        netSinceEpochMs: Long,
        captureBaseline: Boolean,
        stickerSetup: String? = null,
    ): String {
        val failureMarkersLit = jsStringArrayLiteral(bundle.sendFailureMarkers)
        val boxesLit = jsStringLiteral(bundle.mediaMessageBoxes)
        val contentLit = jsStringLiteral(bundle.mediaMessageContent)
        return """
            (function () {
              $DOM_HELPERS_JS
              $IMAGE_MODAL_DISCOVERY_HELPERS_JS
              $SEND_CONFIRM_HELPERS_JS
              var failures = __flameFailureMarkers($failureMarkersLit);
              var modalState = __flameFindTopVisibleModal();
              var modalVisible = !!(modalState && modalState.topModal);
              var isLocalPreviewSrc = function (src) {
                var lower = String(src || '').trim().toLowerCase();
                return lower.indexOf('blob:') === 0 || lower.indexOf('data:') === 0;
              };
              var isTempUploadImg = function (cls) {
                return String(cls || '').toLowerCase().indexOf('temp') !== -1;
              };
              var sanitizeImgTag = function (cls, rawSrc) {
                var shortCls = String(cls || '').trim().split(/\s+/).slice(0, 2).join('.').slice(0, 40);
                var lower = String(rawSrc || '').trim().toLowerCase();
                var originTag = 'other';
                if (lower.indexOf('blob:') === 0) {
                  originTag = 'blob:';
                } else if (lower.indexOf('data:') === 0) {
                  originTag = 'data:';
                } else {
                  try {
                    var u = new URL(rawSrc, window.location.origin);
                    originTag = String(u.protocol || '') + '//' + String(u.host || '').toLowerCase();
                  } catch (_) {
                    originTag = 'rel';
                  }
                }
                return originTag + (shortCls ? '[' + shortCls + ']' : '');
              };
              var signatures = [];
              var remoteSignatures = [];
              var localPreviewSignatures = [];
              var settledLocalSignatures = [];
              var tempPreviewSignatures = [];
              var sanitizedImgSummary = [];
              var pendingImgCount = 0;
              var hasSendingIndicator = false;
              var netSince = $netSinceEpochMs;
              var boxes = document.querySelectorAll($boxesLit);
              if ($captureBaseline) {
                if (window.__flameMediaBefore && window.__flameMediaBefore.sticker) window.__flameMediaBefore.sticker.dispose();
                window.__flameMediaBefore = __flameCaptureRows($boxesLit, ${jsStringLiteral(bundle.rightTitle)}, failures, modalVisible);
                if (!window.__flameMediaBefore) return null;
              }
              var before = window.__flameMediaBefore;
              if (${stickerSetup != null} && netSince > 0 &&
                  (!before || !before.sticker || !before.sticker.matchesClick(netSince))) return null;
              if (netSince > 0 && (!before || !before.sameChat())) return null;
              var visible = Array.from(boxes).filter(__flameIsEffectivelyVisible);
              var tail = visible[visible.length - 1];
              var candidates = new Map();
              function record(list, parts, row) {
                if (!parts.length) return;
                var signature = parts.join('|');
                list.push(signature);
                if (netSince > 0 && row === tail && before.isNew(row)) candidates.set(list, signature);
              }
              // 轮询只比较新末行的同类媒体数量，排除历史插入、旧行重载和时间标签变化。
              function evidence(list) {
                if (netSince <= 0) return list;
                var candidate = candidates.get(list);
                return list.filter(function (signature) { return signature === candidate; });
              }
              for (var i = 0; i < visible.length; i++) {
                var box = visible[i];
                var ownContent = __flameOwnContent(box, $contentLit);
                if (!ownContent) continue;
                if (box === tail && __flameIsSending(box)) hasSendingIndicator = true;
                var imgs = ownContent.querySelectorAll('img');
                var nonAvatar = [];
                var remoteNonAvatar = [];
                var previewNonAvatar = [];
                var settledLocalNonAvatar = [];
                var tempPreviewNonAvatar = [];
                for (var k = 0; k < imgs.length; k++) {
                  if (__flameIsInQuoteSubtree(imgs[k], ownContent)) continue;
                  var rawSrc = String(imgs[k].getAttribute('src') || imgs[k].currentSrc || imgs[k].src || '').trim();
                  if (!rawSrc) {
                    pendingImgCount++;
                    continue;
                  }
                  if (rawSrc.toLowerCase().indexOf('avatar') === -1 && __flameIsEffectivelyVisible(imgs[k])) {
                    var clsName = String(imgs[k].className || '');
                    var entry = rawSrc.split(/[?#]/, 1)[0];
                    nonAvatar.push(entry);
                    if (isLocalPreviewSrc(rawSrc)) {
                      previewNonAvatar.push(entry);
                      if (isTempUploadImg(clsName)) {
                        tempPreviewNonAvatar.push(entry);
                      } else {
                        settledLocalNonAvatar.push(entry);
                      }
                    } else {
                      remoteNonAvatar.push(entry);
                    }
                    if (sanitizedImgSummary.length < 12) {
                      sanitizedImgSummary.push(sanitizeImgTag(clsName, rawSrc));
                    }
                  }
                }
                record(signatures, nonAvatar, box);
                record(remoteSignatures, remoteNonAvatar, box);
                record(localPreviewSignatures, previewNonAvatar, box);
                record(settledLocalSignatures, settledLocalNonAvatar, box);
                record(tempPreviewSignatures, tempPreviewNonAvatar, box);
              }
              var network = __flameSendNetwork(netSince, true);
              var result = {
                failureMarkerHit: netSince > 0 ? __flameNewFailure(before, failures) : failures.length > 0,
                modalVisible: modalVisible,
                hasSendingIndicator: hasSendingIndicator,
                totalBoxes: boxes.length,
                pendingImgCount: pendingImgCount,
                signatures: evidence(signatures),
                remoteSignatures: evidence(remoteSignatures),
                localPreviewSignatures: evidence(localPreviewSignatures),
                settledLocalSignatures: evidence(settledLocalSignatures),
                tempPreviewSignatures: evidence(tempPreviewSignatures),
                imSendSucceeded: network.ok,
                uploadOrSendInFlight: network.pending,
                uploadOrSendFailed: network.failed,
                sanitizedImgSummary: sanitizedImgSummary
              };
              ${stickerSetup.orEmpty()}
              return ${stickerSetup != null} ? before.sticker.sample(result, tail, netSince) : result;
            })();
        """.trimIndent()
    }

    fun buildOpenStickerPanelJs(bundle: SelectorBundle): String {
        val buttonsLit = jsStringArrayLiteral(bundle.stickerButtons)
        return """
            (function () {
              $DOM_HELPERS_JS
              var hit = __flameFirstVisible($buttonsLit);
              if (!hit || !hit.el) return { clicked: false };
              __flameDispatchClick(hit.el);
              return { clicked: true, selector: hit.selector };
            })();
        """.trimIndent()
    }

    fun buildCheckStickerPanelReadyJs(bundle: SelectorBundle): String {
        val panelsLit = jsStringArrayLiteral(bundle.stickerPanels)
        val itemLit = jsStringLiteral(bundle.stickerItem)
        return """
            (function () {
              $DOM_HELPERS_JS
              var hit = __flameFirstVisible($panelsLit);
              if (!hit || !hit.el) {
                return { panelFound: false, itemCount: 0 };
              }
              var count = hit.el.querySelectorAll($itemLit).length;
              return { panelFound: true, selector: hit.selector, itemCount: count };
            })();
        """.trimIndent()
    }

    private const val STICKER_CATEGORY_HELPER_JS = """
        function __flameFindStickerCategoryControl(panel, category, itemSelector, itemNameSelector) {
          if (!panel || !category) return null;
          var catSelector = '[role="tab"], [role="tablist"] button, [role="tablist"] [role="button"], [data-tab], [data-category], [class*="tab" i], [class*="category" i]';
          var candidates = panel.querySelectorAll(catSelector);
          var matches = [];
          for (var i = 0; i < candidates.length; i++) {
            var node = candidates[i];
            if (!__flameIsEffectivelyVisible(node)) continue;
            if (node.getAttribute && node.getAttribute('role') === 'tablist') continue;
            if (node.matches && (node.matches(itemSelector) || node.matches(itemNameSelector))) continue;
            if (node.closest && (node.closest(itemSelector) || node.closest(itemNameSelector))) continue;
            if (node.querySelector && (node.querySelector(itemSelector) || node.querySelector(itemNameSelector))) continue;
            var text = String(node.innerText || node.textContent || '').trim();
            var aria = String((node.getAttribute && node.getAttribute('aria-label')) || '').trim();
            var title = String((node.getAttribute && node.getAttribute('title')) || '').trim();
            if (text === category || aria === category || title === category) {
              matches.push(node);
            }
          }
          var leafMatches = matches.filter(function (el) {
            return !matches.some(function (other) { return other !== el && el.contains(other); });
          });
          return leafMatches.length === 1 ? leafMatches[0] : null;
        }
    """

    internal fun buildSwitchStickerCategoryJs(
        bundle: SelectorBundle,
        stickerCategory: String,
    ): String {
        val panelsLit = jsStringArrayLiteral(bundle.stickerPanels)
        val itemLit = jsStringLiteral(bundle.stickerItem)
        val itemNameLit = jsStringLiteral(bundle.stickerItemName)
        val categoryLit = jsStringLiteral(stickerCategory.trim())
        return """
            (function () {
              $DOM_HELPERS_JS
              $STICKER_CATEGORY_HELPER_JS
              var mediaBefore = window.__flameMediaBefore;
              if (!mediaBefore || !mediaBefore.sameChat() || !mediaBefore.sticker || !mediaBefore.sticker.canBegin()) {
                var guardReason = (mediaBefore && mediaBefore.sticker && typeof mediaBefore.sticker.canBeginReason === 'function')
                  ? mediaBefore.sticker.canBeginReason()
                  : 'conversation_changed';
                return { clicked: false, dispatchedAnyClick: false, reason: guardReason || 'conversation_changed' };
              }
              var panelHit = __flameFirstVisible($panelsLit);
              if (!panelHit || !panelHit.el) {
                return { clicked: false, dispatchedAnyClick: false, reason: 'panel_not_found' };
              }
              var tab = __flameFindStickerCategoryControl(panelHit.el, $categoryLit, $itemLit, $itemNameLit);
              if (!tab) {
                return { clicked: false, dispatchedAnyClick: false, reason: 'category_not_found' };
              }
              __flameDispatchClick(tab);
              return { clicked: true, dispatchedAnyClick: true };
            })();
        """.trimIndent()
    }

    fun buildClickStickerJs(
        bundle: SelectorBundle,
        stickerName: String,
        stickerLabel: String? = null,
        stickerCategory: String? = null,
        fallbackIndex: Int? = null,
        clickWallMs: Long,
    ): String {
        val targetDisplay = stickerLabel?.takeIf { it.isNotBlank() } ?: stickerName
        val panelsLit = jsStringArrayLiteral(bundle.stickerPanels)
        val itemLit = jsStringLiteral(bundle.stickerItem)
        val itemNameLit = jsStringLiteral(bundle.stickerItemName)
        val targetLit = jsStringLiteral(targetDisplay)
        val categoryLit = if (!stickerCategory.isNullOrBlank()) jsStringLiteral(stickerCategory.trim()) else "null"
        val fallbackLit = fallbackIndex?.takeIf { it >= 0 }?.toString() ?: "null"
        return """
            (function () {
              $DOM_HELPERS_JS
              $STICKER_CATEGORY_HELPER_JS
              var dispatchedAnyClick = false;
              var mediaBefore = window.__flameMediaBefore;
              if (!mediaBefore || !mediaBefore.sameChat()) {
                return { clicked: false, dispatchedAnyClick: false, reason: 'conversation_changed' };
              }
              if (!mediaBefore.sticker || $clickWallMs <= 0 || !mediaBefore.sticker.canBegin()) {
                var guardReason = (mediaBefore.sticker && typeof mediaBefore.sticker.canBeginReason === 'function')
                  ? mediaBefore.sticker.canBeginReason()
                  : 'conversation_changed';
                return { clicked: false, dispatchedAnyClick: false, reason: guardReason || 'conversation_changed' };
              }
              var panelHit = __flameFirstVisible($panelsLit);
              if (!panelHit || !panelHit.el) {
                return { clicked: false, dispatchedAnyClick: false, reason: 'panel_not_found' };
              }
              var panel = panelHit.el;
              var category = $categoryLit;
              if (category) {
                var catControl = __flameFindStickerCategoryControl(panel, category, $itemLit, $itemNameLit);
                if (catControl) {
                  __flameDispatchClick(catControl);
                  dispatchedAnyClick = true;
                  var refreshedPanel = __flameFirstVisible($panelsLit);
                  if (!refreshedPanel || !refreshedPanel.el) {
                    return { clicked: false, dispatchedAnyClick: true, reason: 'panel_not_found' };
                  }
                  panel = refreshedPanel.el;
                  if (!mediaBefore.sameChat() || !mediaBefore.sticker.canBegin()) {
                    return { clicked: false, dispatchedAnyClick: true, reason: 'conversation_changed' };
                  }
                }
              }

              mediaBefore.rememberRows();
              function dispatchSticker(target, item) {
                mediaBefore.sticker.begin(item, $clickWallMs);
                dispatchedAnyClick = true;
                __flameDispatchClick(target);
                mediaBefore.sticker.captureLocal();
              }
              var targetName = $targetLit;
              var items = panel.querySelectorAll($itemLit);
              for (var i = 0; i < items.length; i++) {
                var item = items[i];
                if (!__flameIsVisible(item)) continue;
                var desc = item.querySelector($itemNameLit);
                var descText = desc ? String(desc.innerText || desc.textContent || '').trim() : '';
                if (descText === targetName || descText === '[' + targetName + ']') {
                  var clickTarget = __flameResolveClickTarget(item, true);
                  dispatchSticker(clickTarget, item);
                  return {
                    clicked: true,
                    dispatchedAnyClick: true,
                    method: 'item_name',
                    targetTag: String((clickTarget && clickTarget.tagName) || '')
                  };
                }
              }

              var attrNodes = panel.querySelectorAll('[aria-label], [title], [alt]');
              for (var a = 0; a < attrNodes.length; a++) {
                var an = attrNodes[a];
                if (!__flameIsVisible(an)) continue;
                if (an.closest && an.closest('[role="tab"], [role="tablist"]')) continue;
                var aria = String(an.getAttribute('aria-label') || '').trim();
                var title = String(an.getAttribute('title') || '').trim();
                var alt = String(an.getAttribute('alt') || '').trim();
                if (aria === targetName || title === targetName || alt === targetName) {
                  var attrTarget = __flameResolveClickTarget(an, true);
                  dispatchSticker(attrTarget, an.closest($itemLit) || an);
                  return {
                    clicked: true,
                    dispatchedAnyClick: true,
                    method: 'attr_match',
                    targetTag: String((attrTarget && attrTarget.tagName) || '')
                  };
                }
              }

              var fallbackIdx = $fallbackLit;
              if (fallbackIdx !== null) {
                var slots = Array.from(panel.querySelectorAll('[role="button"], img, [aria-label], [title]')).filter(function (s) {
                  return __flameIsVisible(s) && !(s.closest && s.closest('[role="tab"], [role="tablist"]'));
                });
                if (fallbackIdx >= 0 && fallbackIdx < slots.length) {
                  var slotNode = slots[fallbackIdx];
                  var slotTarget = __flameResolveClickTarget(slotNode, true);
                  dispatchSticker(slotTarget, (slotNode.closest && slotNode.closest($itemLit)) || slotNode);
                  return {
                    clicked: true,
                    dispatchedAnyClick: true,
                    method: 'fallback_index',
                    targetTag: String((slotTarget && slotTarget.tagName) || '')
                  };
                }
              }

              return { clicked: false, dispatchedAnyClick: dispatchedAnyClick, reason: 'sticker_not_found' };
            })();
        """.trimIndent()
    }

    fun buildResetInputFocusJs(bundle: SelectorBundle): String {
        val editorSelectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        return """
            (function () {
              $DOM_HELPERS_JS
              if (window.__flameMediaBefore && window.__flameMediaBefore.sticker) {
                window.__flameMediaBefore.sticker.dispose();
                delete window.__flameMediaBefore;
              }
              var escOpts = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
              try {
                (document.activeElement || document.body || document).dispatchEvent(new KeyboardEvent('keydown', escOpts));
                document.dispatchEvent(new KeyboardEvent('keydown', escOpts));
                document.dispatchEvent(new KeyboardEvent('keyup', escOpts));
              } catch (_) {}
              var editorHit = __flameFirstVisible($editorSelectorsLit);
              if (editorHit && editorHit.el) {
                try { editorHit.el.focus(); } catch (_) {}
                __flameDispatchClick(editorHit.el);
              }
              return { reset: true };
            })();
        """.trimIndent()
    }

    fun buildOpenSampleConversationForProbeJs(bundle: SelectorBundle): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val convItemLit = jsStringLiteral(bundle.conversationItem)
        val convTitleLit = jsStringLiteral(bundle.conversationTitle)
        val streakLit = jsStringLiteral(bundle.conversationStreak)
        return """
            (function () {
              $DOM_HELPERS_JS
              var list = __flameUniqueVisible($listLit);
              if (!list) return { clicked: false, totalRows: 0 };
              var rows = Array.from(list.querySelectorAll($convItemLit)).filter(__flameIsEffectivelyVisible);
              if (!rows.length) return { clicked: false, totalRows: 0 };
              var sparkIdx = rows.findIndex(function (r) {
                return !!r.querySelector($streakLit);
              });
              var idx = sparkIdx >= 0 ? sparkIdx : 0;
              var row = rows[idx];
              var target = row.querySelector($convTitleLit) || row;
              __flameDispatchClick(target);
              return { clicked: true, hadSparkRow: sparkIdx >= 0, totalRows: rows.length };
            })();
        """.trimIndent()
    }

    /**
     * 只读网页结构体检（绝不写入字符、绝不点击发送按钮或表情项）。
     */
    fun buildStructureProbeJs(bundle: SelectorBundle): String {
        val listLit = jsStringLiteral(bundle.conversationList)
        val itemLit = jsStringLiteral(bundle.conversationItem)
        val searchInputsLit = jsStringArrayLiteral(searchInputSelectors(bundle))
        val rightTitleLit = jsStringLiteral(bundle.rightTitle)
        val editorSelectorsLit = jsStringArrayLiteral(editorSelectors(bundle))
        val sendButtonsLit = jsStringArrayLiteral(bundle.sendButtons)
        val stickerButtonsLit = jsStringArrayLiteral(bundle.stickerButtons)
        val stickerPanelsLit = jsStringArrayLiteral(bundle.stickerPanels)
        val stickerItemLit = jsStringLiteral(bundle.stickerItem)
        val stickerItemNameLit = jsStringLiteral(bundle.stickerItemName)
        return """
            (function () {
              $DOM_HELPERS_JS
              function probeFirst(selectors) {
                for (var i = 0; i < selectors.length; i++) {
                  try {
                    var els = document.querySelectorAll(selectors[i]);
                    if (els && els.length > 0) {
                      return { hit: true, count: els.length };
                    }
                  } catch (_) {}
                }
                return { hit: false, count: 0 };
              }
              var listRes = probeFirst([$listLit]);
              var itemRes = probeFirst([$itemLit]);
              var searchRes = probeFirst($searchInputsLit);
              var rightTitleRes = probeFirst([$rightTitleLit]);
              var editorRes = probeFirst($editorSelectorsLit);
              var sendRes = probeFirst($sendButtonsLit);
              var stickerBtnRes = probeFirst($stickerButtonsLit);
              var panelHit = __flameFirstVisible($stickerPanelsLit);
              var panelCount = panelHit ? 1 : 0;
              var stickerItemCount = panelHit ? panelHit.el.querySelectorAll($stickerItemLit).length : 0;
              var heartFound = false;
              if (panelHit && stickerItemCount > 0) {
                var items = panelHit.el.querySelectorAll($stickerItemLit);
                for (var i = 0; i < Math.min(items.length, 100); i++) {
                  var desc = items[i].querySelector($stickerItemNameLit);
                  if (desc && String(desc.innerText || desc.textContent || '').trim() === '比心') {
                    heartFound = true;
                    break;
                  }
                }
              }
              return {
                conversationList: listRes,
                conversationItem: itemRes,
                searchInputs: searchRes,
                rightTitle: rightTitleRes,
                chatEditorSelectors: editorRes,
                sendButtons: sendRes,
                stickerButtons: stickerBtnRes,
                stickerPanels: { hit: !!panelHit, count: panelCount },
                stickerItem: { hit: stickerItemCount > 0, count: stickerItemCount, heartFound: heartFound }
              };
            })();
        """.trimIndent()
    }

    fun buildProbeImageUploadDomJs(bundle: SelectorBundle): String {
        val triggerLit = jsStringLiteral(bundle.imageUploadTrigger)
        val imageInputsLit = jsStringArrayLiteral(bundle.imageInputs)
        return """
            (function () {
              $DOM_HELPERS_JS
              var triggerSel = $triggerLit;
              var allTriggers = [];
              try { allTriggers = Array.from(document.querySelectorAll(triggerSel)); } catch (_) {}
              var triggerHit = __flameFirstVisible([triggerSel]);
              var cx = null;
              var cy = null;
              var rw = null;
              var rh = null;
              if (triggerHit && triggerHit.el) {
                try { triggerHit.el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (_) {}
                try {
                  var r = triggerHit.el.getBoundingClientRect();
                  if (r && r.width > 0 && r.height > 0) {
                    cx = r.left + r.width / 2;
                    cy = r.top + r.height / 2;
                    rw = r.width;
                    rh = r.height;
                  }
                } catch (_) {}
              }
              var inputSels = $imageInputsLit;
              var seen = [];
              for (var s = 0; s < inputSels.length; s++) {
                try {
                  var nodes = document.querySelectorAll(inputSels[s]);
                  for (var j = 0; j < nodes.length; j++) {
                    if (seen.indexOf(nodes[j]) === -1) seen.push(nodes[j]);
                  }
                } catch (_) {}
              }
              return {
                triggerSelector: triggerSel,
                triggerFound: !!(triggerHit && triggerHit.el && cx !== null && cy !== null),
                triggerCount: allTriggers.length,
                centerX: cx,
                centerY: cy,
                rectWidth: rw,
                rectHeight: rh,
                viewportWidth: window.innerWidth || 0,
                viewportHeight: window.innerHeight || 0,
                devicePixelRatio: window.devicePixelRatio || 1,
                fileInputCount: seen.length,
                hasUploadEntry: (!!(triggerHit && triggerHit.el) || allTriggers.length > 0 || seen.length > 0)
              };
            })();
        """.trimIndent()
    }

    fun buildClickImageUploadTriggerJs(bundle: SelectorBundle): String {
        val triggerLit = jsStringLiteral(bundle.imageUploadTrigger)
        return """
            (function () {
              $DOM_HELPERS_JS
              var triggerSel = $triggerLit;
              var hit = __flameFirstVisible([triggerSel]);
              var el = (hit && hit.el) ? hit.el : null;
              if (!el) {
                try { el = document.querySelector(triggerSel); } catch (_) {}
              }
              if (!el) return { clicked: false, reason: 'upload_trigger_not_found' };
              try { el.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (_) {}
              var invoked = false;
              try {
                if (typeof el.click === 'function') {
                  el.click();
                  invoked = true;
                }
              } catch (_) {}
              if (!invoked) {
                __flameDispatchClick(el);
              }
              return { clicked: true, selector: triggerSel };
            })();
        """.trimIndent()
    }

    fun buildClickImageFileInputJs(bundle: SelectorBundle): String {
        val imageInputsLit = jsStringArrayLiteral(bundle.imageInputs)
        return """
            (function () {
              var selectors = $imageInputsLit;
              var target = null;
              var matchedSelector = null;
              for (var i = 0; i < selectors.length; i++) {
                try {
                  var list = document.querySelectorAll(selectors[i]);
                  if (list && list.length > 0) {
                    for (var j = 0; j < list.length; j++) {
                      if (!list[j].disabled) {
                        target = list[j];
                        matchedSelector = selectors[i];
                        break;
                      }
                    }
                    if (!target) {
                      target = list[0];
                      matchedSelector = selectors[i];
                    }
                    break;
                  }
                } catch (_) {}
              }
              if (!target) return { clicked: false, reason: 'file_input_not_found' };
              try {
                if (typeof target.click === 'function') {
                  target.click();
                  return { clicked: true, selector: matchedSelector };
                }
              } catch (_) {}
              return { clicked: false, reason: 'file_input_click_failed' };
            })();
        """.trimIndent()
    }

    fun buildInjectImageDataTransferJs(
        bundle: SelectorBundle,
        imageBase64: String,
        fileName: String,
        mimeType: String,
    ): String {
        val imageInputsLit = jsStringArrayLiteral(bundle.imageInputs)
        val b64Lit = jsStringLiteral(imageBase64)
        val fileNameLit = jsStringLiteral(fileName)
        val mimeLit = jsStringLiteral(mimeType)
        return """
            (function () {
              var selectors = $imageInputsLit;
              var input = null;
              var matchedSelector = null;
              for (var s = 0; s < selectors.length; s++) {
                try {
                  var els = document.querySelectorAll(selectors[s]);
                  if (els && els.length > 0) {
                    for (var j = 0; j < els.length; j++) {
                      if (!els[j].disabled) {
                        input = els[j];
                        matchedSelector = selectors[s];
                        break;
                      }
                    }
                    if (!input) {
                      input = els[0];
                      matchedSelector = selectors[s];
                    }
                    break;
                  }
                } catch (_) {}
              }
              if (!input) {
                return { ok: false, injected: false, reason: 'file_input_not_found' };
              }
              var cleanB64 = String($b64Lit || '').replace(/\s+/g, '');
              if (!cleanB64) {
                return { ok: false, injected: false, reason: 'empty_base64' };
              }
              try {
                var binary = atob(cleanB64);
                var len = binary.length;
                var bytes = new Uint8Array(len);
                for (var i = 0; i < len; i++) {
                  bytes[i] = binary.charCodeAt(i);
                }
                var file = new File([bytes], $fileNameLit, { type: $mimeLit || 'image/jpeg' });
                var dt = new DataTransfer();
                dt.items.add(file);
                try {
                  input.files = dt.files;
                } catch (_) {
                  Object.defineProperty(input, 'files', { value: dt.files, configurable: true });
                }
                try {
                  var tracker = input._valueTracker;
                  if (tracker && typeof tracker.setValue === 'function') {
                    var curVal = '';
                    try { curVal = String(input.value || ''); } catch (_) {}
                    tracker.setValue(curVal ? '' : '__flame_reset__');
                  }
                } catch (_) {}
                input.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
                input.dispatchEvent(new Event('change', { bubbles: true, cancelable: true }));
                return {
                  ok: true,
                  injected: true,
                  selector: matchedSelector,
                  filesLength: input.files ? input.files.length : 0
                };
              } catch (err) {
                return {
                  ok: false,
                  injected: false,
                  reason: String((err && err.message) || err || 'datatransfer_error')
                };
              }
            })();
        """.trimIndent()
    }

    fun buildInspectImageConfirmModalJs(bundle: SelectorBundle): String {
        val sendSelectorsLit = jsStringArrayLiteral(bundle.imageDialogSend)
        return """
            (function () {
              $DOM_HELPERS_JS
              $IMAGE_MODAL_DISCOVERY_HELPERS_JS
              $IMAGE_MODAL_SEND_HELPERS_JS
              var modalState = __flameFindTopVisibleModal();
              var topModal = modalState.topModal;
              if (!topModal) {
                return {
                  modalVisible: false,
                  modalCount: modalState.modalCount,
                  visibleModalCount: 0,
                  hasImgPreview: false,
                  imgCount: 0,
                  sendButtonFound: false,
                  sendButtonEnabled: false,
                  sendButtonText: null,
                  sendMatchMethod: null
                };
              }
              var imgs = topModal.querySelectorAll('img');
              var imgCount = 0;
              for (var i = 0; i < imgs.length; i++) {
                var img = imgs[i];
                var st = window.getComputedStyle ? window.getComputedStyle(img) : null;
                if (st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0')) continue;
                var src = String(img.getAttribute('src') || img.currentSrc || img.src || '').trim();
                var rect = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
                if (src.length > 0 || (rect && rect.width > 0 && rect.height > 0)) {
                  imgCount++;
                }
              }
              var sendHit = __flameFindImageModalSendButton(topModal, $sendSelectorsLit);
              return {
                modalVisible: true,
                modalCount: modalState.modalCount,
                visibleModalCount: modalState.visibleModalCount,
                hasImgPreview: imgCount > 0,
                imgCount: imgCount,
                sendButtonFound: !!sendHit,
                sendButtonEnabled: !!(sendHit && sendHit.enabled),
                sendButtonText: sendHit ? sendHit.text : null,
                sendMatchMethod: sendHit ? sendHit.method : null
              };
            })();
        """.trimIndent()
    }

    fun buildClickImageModalSendJs(bundle: SelectorBundle): String {
        val sendSelectorsLit = jsStringArrayLiteral(bundle.imageDialogSend)
        return """
            (function () {
              $DOM_HELPERS_JS
              $IMAGE_MODAL_DISCOVERY_HELPERS_JS
              $IMAGE_MODAL_SEND_HELPERS_JS
              var modalState = __flameFindTopVisibleModal();
              var topModal = modalState.topModal;
              if (!topModal) {
                return { clicked: false, reason: 'modal_not_visible' };
              }
              var sendHit = __flameFindImageModalSendButton(topModal, $sendSelectorsLit);
              if (!sendHit || !sendHit.el) {
                return { clicked: false, reason: 'send_button_not_found' };
              }
              if (!sendHit.enabled) {
                return { clicked: false, reason: 'send_button_disabled', buttonText: sendHit.text };
              }
              $MEDIA_CLICK_GUARD_JS
              __flameDispatchClick(sendHit.el);
              return {
                clicked: true,
                method: sendHit.method,
                selector: sendHit.selector,
                buttonText: sendHit.text
              };
            })();
        """.trimIndent()
    }

    fun buildDismissImageModalJs(): String = """
        (function () {
          $DOM_HELPERS_JS
          $IMAGE_MODAL_DISCOVERY_HELPERS_JS
          var modalState = __flameFindTopVisibleModal();
          var topModal = modalState.topModal;
          if (!topModal) {
            return { dismissed: false, modalWasVisible: false };
          }
          var buttons = [];
          try { buttons = Array.from(topModal.querySelectorAll('button, [role="button"]')); } catch (_) {}
          for (var i = 0; i < buttons.length; i++) {
            var btn = buttons[i];
            if (!__flameIsVisible(btn)) continue;
            if (__flameNormButtonText(btn) === '取消') {
              __flameDispatchClick(btn);
              return { dismissed: true, modalWasVisible: true, method: 'cancel_button' };
            }
          }
          var closeHit = topModal.querySelector('.semi-modal-close, [aria-label="close"], [aria-label="关闭"], button[aria-label*="关闭"]');
          if (closeHit && __flameIsVisible(closeHit)) {
            __flameDispatchClick(closeHit);
            return { dismissed: true, modalWasVisible: true, method: 'close_icon' };
          }
          var escOpts = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
          try {
            topModal.dispatchEvent(new KeyboardEvent('keydown', escOpts));
            document.dispatchEvent(new KeyboardEvent('keydown', escOpts));
            document.dispatchEvent(new KeyboardEvent('keyup', escOpts));
          } catch (_) {}
          return { dismissed: true, modalWasVisible: true, method: 'escape_key' };
        })();
    """.trimIndent()
}
