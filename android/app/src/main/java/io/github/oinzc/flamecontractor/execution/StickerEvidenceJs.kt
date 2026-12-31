package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle

/**
 * 只在表情基线脚本中安装，确认结束时随 __flameMediaBefore 释放。
 * 可选证据采用 Web IM SDK 的 Conversation / Message 语义。页面暴露会话模型时，
 * 替换与净增共用身份、本次点击归因、目标资源、锁定服务端 ID 与肯定完成状态校验；
 * 页面未暴露私有模型时，仍强制核对 DOM 会话标识、登录态、目标图片与失败信号。
 */
internal fun stickerEvidenceJs(
    bundle: SelectorBundle,
    selfUid: String?,
    peerUid: String?,
    groupId: String?,
    historySettled: Boolean,
    targetType: String? = when {
        groupId != null -> "group"
        peerUid != null -> "friend"
        else -> null
    },
    peerConflict: Boolean = false,
    cachedPeerUid: String? = null,
    foreignPeerUids: Collection<String> = emptyList(),
): String {
    fun literal(value: String?) = value?.let(DouyinJsScripts::jsStringLiteral) ?: "null"
    val editorSelectorsLit = DouyinJsScripts.jsStringArrayLiteral(
        (listOf(bundle.chatEditor) + bundle.chatEditorSelectors).distinct(),
    )
    val failureSelectorsLit = DouyinJsScripts.jsStringArrayLiteral(bundle.sendFailureMarkers)
    val foreignPeersLit = DouyinJsScripts.jsStringArrayLiteral(foreignPeerUids.toList())
    return """
        before.sticker = (function (self, peer, group, expectedType, peerConflict, cachedPeer, foreignPeers) {
          var header = __flameUniqueVisible(${DouyinJsScripts.jsStringLiteral(bundle.rightTitle)});
          var boxSelector = ${DouyinJsScripts.jsStringLiteral(bundle.mediaMessageBoxes)};
          var contentSelector = ${DouyinJsScripts.jsStringLiteral(bundle.mediaMessageContent)};
          var editorSelectors = $editorSelectorsLit;
          var failureSelectors = $failureSelectorsLit;
          var failureQuery = failureSelectors.join(',');
          var foreignPeerSet = new Set(Array.isArray(foreignPeers) ? foreignPeers : []);

          function parseJsonPreservingLargeIds(txt) {
            if (typeof txt !== 'string' || !txt) return null;
            try {
              var safe = txt.replace(/"(?:\\.|[^"\\])*"|([:\[,]\s*)(-?\d{16,})(?=\s*[,}\]])/g, function (m, pre, num) {
                return num ? (pre + '"' + num + '"') : m;
              });
              return JSON.parse(safe);
            } catch (_) {
              return null;
            }
          }

          function idStr(val) {
            if (typeof val === 'string') {
              var s = val.trim();
              return s || null;
            }
            if (typeof val === 'bigint') return val.toString();
            if (typeof val === 'number' && Number.isSafeInteger(val)) return String(val);
            return null;
          }

          function parseCid(raw) {
            var s = idStr(raw);
            if (!s) return null;
            var dm = /^(\d{1,4}):1:(\d+):(\d+)$/.exec(s);
            if (dm) return { raw: s, type: 1, a: dm[2], b: dm[3], groupShortId: null };
            var gm = /^(\d{1,4}):2:(\d+)$/.exec(s);
            if (gm) return { raw: s, type: 2, a: null, b: null, groupShortId: gm[2] };
            if (/^\d{15,25}$/.test(s)) return { raw: s, type: 2, a: null, b: null, groupShortId: s };
            return { raw: s, type: 0, a: null, b: null, groupShortId: null };
          }

          function readPageSelf() {
            try {
              var raw = window.localStorage && window.localStorage.getItem('user_info');
              if (!raw) return null;
              var parsed = parseJsonPreservingLargeIds(raw);
              if (!parsed || typeof parsed !== 'object') return null;
              var uid = idStr(parsed.uid || parsed.user_id || parsed.userId);
              var secUid = idStr(parsed.sec_uid || parsed.sec_user_id || parsed.secUid || parsed.secUserId);
              var uniqueId = idStr(parsed.unique_id || parsed.uniqueId);
              var ids = [uid, secUid, uniqueId].filter(Boolean);
              if (!ids.length) return null;
              return { uid: uid, secUid: secUid, uniqueId: uniqueId, ids: ids, key: (uid || '') + '|' + (secUid || '') + '|' + (uniqueId || '') };
            } catch (_) {
              return null;
            }
          }

          function convIdentityKey(c) {
            if (!c || typeof c !== 'object') return null;
            var u = c.userInfo;
            return [
              idStr(c.id) || '',
              c.type != null ? String(c.type) : '',
              idStr(c.toParticipantUserId) || '',
              idStr(c.shortId) || '',
              u ? (idStr(u.userId) || '') : '',
              u ? (idStr(u.secUid) || '') : ''
            ].join('|');
          }

          function isCurrentFiber(f) {
            var cur = f;
            for (var steps = 0; cur && steps < 500; steps++) {
              if (!cur.return) {
                return !!(cur.stateNode && cur.stateNode.current === cur);
              }
              cur = cur.return;
            }
            return false;
          }

          function findConvOnFiber(start) {
            var f = start;
            for (var hop = 0; f && hop < 12; hop++, f = f.return) {
              var props = f.memoizedProps;
              if (props && props.conversation && typeof props.conversation === 'object') return props.conversation;
            }
            return null;
          }

          // 读取右侧标题组件的当前已提交会话，兼容 React Fiber 双缓冲并交叉校验不同来源。
          function conversation() {
            if (!header) return null;
            var propsConv = null;
            var fiberConv = null;
            var fiberConflict = false;
            var keys = Object.keys(header);
            for (var i = 0; i < keys.length; i++) {
              var key = keys[i];
              if (key.indexOf('__reactProps$') === 0 && header[key] && header[key].conversation && typeof header[key].conversation === 'object') {
                propsConv = header[key].conversation;
              } else if (key.indexOf('__reactFiber$') === 0 && header[key]) {
                var rawFiber = header[key];
                var activeFiber = null;
                if (isCurrentFiber(rawFiber)) {
                  activeFiber = rawFiber;
                } else if (rawFiber.alternate && isCurrentFiber(rawFiber.alternate)) {
                  activeFiber = rawFiber.alternate;
                } else if (!rawFiber.alternate) {
                  activeFiber = rawFiber;
                } else {
                  var c1 = findConvOnFiber(rawFiber);
                  var c2 = findConvOnFiber(rawFiber.alternate);
                  if (c1 && c2 && convIdentityKey(c1) !== convIdentityKey(c2)) {
                    fiberConflict = true;
                  } else {
                    fiberConv = c1 || c2;
                  }
                }
                if (activeFiber) {
                  fiberConv = findConvOnFiber(activeFiber);
                }
              }
            }
            if (fiberConflict) return { __conflict: true };
            if (propsConv && fiberConv && convIdentityKey(propsConv) !== convIdentityKey(fiberConv)) {
              return { __conflict: true };
            }
            return propsConv || fiberConv || null;
          }

          function panelId() {
            var panel = header && header.closest('[data-conversation-id]');
            return panel ? idStr(panel.getAttribute('data-conversation-id')) : null;
          }

          function normalizeImageUrl(raw) {
            if (typeof raw !== 'string') return null;
            var trimmed = raw.trim();
            if (!trimmed || /^blob:|^data:/i.test(trimmed)) return null;
            try {
              var u = new URL(trimmed, window.location.origin);
              if (u.protocol !== 'https:') return null;
              var base = (u.protocol + '//' + u.host.toLowerCase() + u.pathname).trim();
              return base.length > 8 && u.pathname && u.pathname !== '/' ? base : null;
            } catch (_) {
              return null;
            }
          }

          function stickerImage(container, excludeQuotes) {
            if (!container) return null;
            var images = container.matches && container.matches('img') ? [container] : Array.from(container.querySelectorAll('img'));
            var media = images.filter(function (img) {
              if (!__flameIsEffectivelyVisible(img)) return false;
              var raw = String(img.getAttribute('src') || img.currentSrc || img.src || '');
              if (/avatar/i.test(raw)) return false;
              if (excludeQuotes && typeof __flameIsInQuoteSubtree === 'function' && __flameIsInQuoteSubtree(img, container)) {
                return false;
              }
              return true;
            });
            return media.length === 1 ? media[0] : null;
          }

          function imageUrl(img) {
            if (!img) return null;
            var raw = img.currentSrc || img.getAttribute('src') || img.src || '';
            return normalizeImageUrl(raw);
          }

          function currentEditor() {
            var hit = __flameFirstVisible(editorSelectors);
            return hit && hit.el && __flameIsEffectivelyVisible(hit.el) ? hit.el : null;
          }

          function editorTextStripped(ed) {
            return String((ed && (ed.innerText || ed.textContent)) || '').replace(/[\s\u200B\u200C\u200D\uFEFF]+/g, '');
          }

          function editorHasEmbedded(ed) {
            return !!(ed && ed.querySelector('img, [data-slate-void="true"], canvas, video, iframe, audio'));
          }

          function isEditorCleanEmpty(ed) {
            return !!(ed && __flameIsEffectivelyVisible(ed) && editorTextStripped(ed).length === 0 && !editorHasEmbedded(ed));
          }

          var initialLogin = readPageSelf();

          function loginMismatch(conv, curLogin) {
            if (self) {
              if (curLogin && curLogin.ids.indexOf(self) === -1) return true;
              if (initialLogin && (!curLogin || curLogin.key !== initialLogin.key)) return true;
            } else if (initialLogin && (!curLogin || curLogin.key !== initialLogin.key)) {
              return true;
            }
            if (curLogin && conv && !conv.__conflict && conv.userInfo) {
              var cUid = idStr(conv.userInfo.userId);
              var cSec = idStr(conv.userInfo.secUid);
              if (cUid && curLogin.uid && cUid !== curLogin.uid) return true;
              if (cSec && curLogin.secUid && cSec !== curLogin.secUid) return true;
            }
            return false;
          }

          function evaluateContext(conv, curPanel) {
            var curLogin = readPageSelf();
            var mismatch = !!peerConflict;
            if (conv && conv.__conflict) {
              return { conv: null, cid: null, type: null, uid: null, sec: null, panel: curPanel, exact: false, mismatch: true, unverified: true, peerMatches: false, groupMatches: false };
            }
            if (loginMismatch(conv, curLogin)) mismatch = true;

            var cid = conv ? idStr(conv.id) : null;
            var type = conv ? conv.type : null;
            var member = conv && conv.userInfo;
            var uid = member ? idStr(member.userId) : null;
            var sec = member ? idStr(member.secUid) : null;
            var toPeer = conv ? idStr(conv.toParticipantUserId) : null;
            var shortId = conv ? idStr(conv.shortId) : null;
            var parsedCid = parseCid(cid);
            var parsedPanel = parseCid(curPanel);
            var selfNum = (uid && /^[1-9]\d*$/.test(uid))
              ? uid
              : ((curLogin && curLogin.uid && /^[1-9]\d*$/.test(curLogin.uid))
                  ? curLogin.uid
                  : ((self && /^[1-9]\d*$/.test(self)) ? self : null));

            function exposedDirectPeer(parsed) {
              if (!parsed || parsed.type !== 1 || parsed.a === parsed.b) return null;
              if (selfNum) {
                if (parsed.a === selfNum) return parsed.b;
                if (parsed.b === selfNum) return parsed.a;
              }
              return null;
            }

            if (curPanel && cid && curPanel !== cid) mismatch = true;

            if (parsedPanel) {
              if (expectedType === 'friend' || peer) {
                if (parsedPanel.type === 2) mismatch = true;
                if (parsedPanel.type === 1) {
                  if (parsedPanel.a === parsedPanel.b) mismatch = true;
                  if (peer && parsedPanel.a !== peer && parsedPanel.b !== peer) mismatch = true;
                  if (selfNum && parsedPanel.a !== selfNum && parsedPanel.b !== selfNum) mismatch = true;
                }
              }
              if (expectedType === 'group' || group) {
                if (parsedPanel.type === 1) mismatch = true;
                if (group && parsedPanel.raw !== group && parsedPanel.groupShortId !== group) mismatch = true;
              }
            }

            // 缓存 UID 仅用于检测不一致冲突，绝不用于建立实时 peerMatches / exact。
            if (cachedPeer && (expectedType === 'friend' || !group)) {
              if (toPeer && toPeer !== cachedPeer) mismatch = true;
              if (parsedCid && parsedCid.type === 1 && parsedCid.a !== cachedPeer && parsedCid.b !== cachedPeer) mismatch = true;
              if (parsedPanel && parsedPanel.type === 1 && parsedPanel.a !== cachedPeer && parsedPanel.b !== cachedPeer) mismatch = true;
            }

            // 面板暴露的对方 UID 若在 IdentityStore（实时或缓存）中已归属其他好友，立即判定冲突。
            if (foreignPeerSet.size > 0 && (expectedType === 'friend' || !group)) {
              var exposedPeers = [];
              if (toPeer && (type === 1 || expectedType === 'friend')) exposedPeers.push(toPeer);
              var cidPeer = exposedDirectPeer(parsedCid);
              if (cidPeer) exposedPeers.push(cidPeer);
              var panelPeer = exposedDirectPeer(parsedPanel);
              if (panelPeer) exposedPeers.push(panelPeer);
              for (var ep = 0; ep < exposedPeers.length; ep++) {
                if (foreignPeerSet.has(exposedPeers[ep])) {
                  mismatch = true;
                  break;
                }
              }
            }

            var selfMatches = !!self && !!uid && /^[1-9]\d*$/.test(uid) && (self === uid || self === sec) && !loginMismatch(conv, curLogin);
            var directOk = !!(parsedCid && parsedCid.type === 1 && uid && peer && uid !== peer &&
              ((parsedCid.a === uid && parsedCid.b === peer) || (parsedCid.a === peer && parsedCid.b === uid)));
            // 缺少 toParticipantUserId 时，只要 chat.id 已与实时 selfUid/peerUid 完整匹配且无冲突，即允许建立 exact。
            var peerMatches = !!peer && !group && expectedType !== 'group' && type === 1 && directOk && (!toPeer || toPeer === peer);
            var groupMatches = !!group && !peer && expectedType !== 'friend' && type === 2 &&
              (cid === group || (parsedCid && parsedCid.type === 2 && parsedCid.groupShortId === group)) &&
              (!shortId || shortId === group);

            if (conv) {
              if (self && uid && (sec || /^\d+$/.test(self)) && !selfMatches) mismatch = true;
              if ((expectedType === 'friend' || peer) && (type === 2 || (parsedCid && parsedCid.type === 2))) mismatch = true;
              if ((expectedType === 'group' || group) && (type === 1 || (parsedCid && parsedCid.type === 1))) mismatch = true;
              if (peer) {
                if (toPeer && toPeer !== peer) mismatch = true;
                if (uid && uid === peer) mismatch = true;
                if (parsedCid && parsedCid.type === 1 && parsedCid.a !== peer && parsedCid.b !== peer) mismatch = true;
                if (parsedCid && parsedCid.type === 1 && uid && !peerMatches) mismatch = true;
              }
              if (selfNum && parsedCid && parsedCid.type === 1 && parsedCid.a !== selfNum && parsedCid.b !== selfNum) {
                mismatch = true;
              }
              if (group && ((cid && !groupMatches) || (shortId && shortId !== group))) mismatch = true;
            }

            var exact = !mismatch && !!conv && selfMatches && (peerMatches || groupMatches) && (!curPanel || curPanel === cid);
            var panelPeerVerified = !!peer && !group && expectedType !== 'group' && !!self && !!selfNum &&
              !!parsedPanel && parsedPanel.type === 1 && parsedPanel.a !== parsedPanel.b &&
              ((parsedPanel.a === selfNum && parsedPanel.b === peer) || (parsedPanel.a === peer && parsedPanel.b === selfNum));
            var panelGroupVerified = !!group && !peer && expectedType !== 'friend' &&
              !!parsedPanel && parsedPanel.type === 2 &&
              (parsedPanel.raw === group || parsedPanel.groupShortId === group);
            var panelVerified = !mismatch && !!curPanel && (panelPeerVerified || panelGroupVerified);
            // 页面暴露了会话模型或 DOM 会话标识但无法核实归属时，直接拦截点击，避免“先错点再必待核对”。
            var unverified = !mismatch && ((!!conv && !exact) || (!conv && !!curPanel && !panelVerified));
            return {
              conv: conv,
              cid: cid,
              type: type,
              uid: uid,
              sec: sec,
              panel: curPanel,
              exact: exact,
              mismatch: mismatch,
              unverified: unverified,
              peerMatches: peerMatches,
              groupMatches: groupMatches
            };
          }

          var initialCtx = evaluateContext(conversation(), panelId());
          var initial = initialCtx.conv;
          var hadConversationModel = !!initial;
          var cid = initialCtx.cid;
          var type = initialCtx.type;
          var uid = initialCtx.uid;
          var sec = initialCtx.sec;
          var panel = initialCtx.panel;
          var exact = initialCtx.exact;
          var mismatch = initialCtx.mismatch;
          var unverified = initialCtx.unverified;
          var peerMatches = initialCtx.peerMatches;
          var groupMatches = initialCtx.groupMatches;
          var baselineEditor = currentEditor();
          var editorNotEmptyAtBaseline = !!(baselineEditor && !isEditorCleanEmpty(baselineEditor));

          var sameHeader = before.sameChat;
          var changed = false;
          before.sameChat = function () {
            if (changed) return false;
            var current = conversation();
            var curPanel = panelId();
            var curCtx = evaluateContext(current, curPanel);
            var user = current && !current.__conflict && current.userInfo;
            var same = sameHeader();
            var curToPeer = current && !current.__conflict ? idStr(current.toParticipantUserId) : null;
            if (curCtx.mismatch || curCtx.unverified || curPanel !== panel ||
                (cid && (!current || current.__conflict || idStr(current.id) !== cid || current.type !== type)) ||
                (uid && (!user || idStr(user.userId) !== uid || idStr(user.secUid) !== sec)) ||
                (peerMatches && (!current || (curToPeer && curToPeer !== peer))) ||
                (groupMatches && current && idStr(current.shortId) && idStr(current.shortId) !== group) ||
                (hadConversationModel && !current) ||
                (exact && !same)) {
              changed = true;
            }
            return !changed && same;
          };

          function lastMessage() {
            var chat = conversation();
            return chat && !chat.__conflict ? chat.lastMessage : null;
          }

          function matchesRow(message, rowId) {
            if (!message || !rowId) return false;
            var cId = idStr(message.clientId);
            var sId = idStr(message.serverId);
            return rowId === cId || rowId === sId;
          }

          function outgoing(message, ctx) {
            if (!message || !ctx || !ctx.cid || !ctx.uid) return false;
            var expectedConvType = (expectedType === 'group' || group) ? 2 : 1;
            var toUserId = idStr(message.toUserId);
            var secSender = idStr(message.secSender);
            return idStr(message.conversationId) === ctx.cid &&
              message.conversationType === expectedConvType &&
              message.isFromMe === true &&
              idStr(message.sender) === ctx.uid &&
              (!peer || !toUserId || toUserId === peer) &&
              (!ctx.sec || !secSender || secSender === ctx.sec);
          }

          function serverId(id) {
            var s = idStr(id);
            return typeof s === 'string' && /^[1-9]\d{0,18}$/.test(s) &&
              (s.length < 19 || s <= '9223372036854775807');
          }

          function isMessageFailed(msg) {
            if (!msg || typeof msg !== 'object') return false;
            return msg.flightStatus < 0 ||
              msg.serverStatus === 1 ||
              (typeof msg.serverStatus === 'number' && msg.serverStatus !== 0) ||
              msg.isRecalled === true ||
              (msg.statusCode != null && msg.statusCode !== 0);
          }

          var prior = lastMessage();
          var priorClient = prior ? idStr(prior.clientId) : null;
          var priorServer = prior ? idStr(prior.serverId) : null;
          var original = Array.from(boxes);
          var ids = original.map(before.messageId);
          var completeReplacement = $historySettled && exact && !!tail && !pendingImgCount && !hasSendingIndicator && !modalVisible &&
            ids.length > 0 && ids.every(function (id) { return typeof id === 'string' && id && id.trim() === id; }) &&
            new Set(ids).size === ids.length && !!priorClient &&
            serverId(priorServer) && idStr(prior.conversationId) === cid &&
            matchesRow(prior, before.messageId(tail));

          function unchanged() {
            var rows = document.querySelectorAll(boxSelector);
            var msg = lastMessage();
            var curClient = msg ? idStr(msg.clientId) : null;
            var curServer = msg ? idStr(msg.serverId) : null;
            return rows.length === original.length && original.every(function (row, i) {
              return row === rows[i] && before.messageId(row) === ids[i];
            }) && (prior ? (!!msg && curClient === priorClient && curServer === priorServer) : !msg);
          }

          function fresh(id) {
            var s = idStr(id);
            return typeof s === 'string' && s && s.trim() === s && s !== priorClient &&
              s !== priorServer && !before.knownId(s);
          }

          var firstClick = 0;
          var activeClick = 0;
          var publishAttempted = false;
          var started = 0;
          var target = null;
          var targetImageLoaded = false;
          var bound = null;
          var asyncBound = null;
          var lockedServerId = null;
          var activity = false;
          var sendNetObserved = false;
          var sendNetOk = false;
          var sendNetFailed = false;
          var transientFailureLatched = false;
          var failedLatched = false;
          var attemptPoisoned = false;
          var multiCandidateConflict = false;
          var observedAddedOutgoingBoxes = new Set();
          var syncWrapRestore = null;
          var syncAssignedMessages = [];

          function isPotentiallyVisibleFailureNode(el) {
            if (!el || el.nodeType !== 1) return false;
            if (el.isConnected) return __flameIsEffectivelyVisible(el);
            if (el.hasAttribute && (el.hasAttribute('hidden') || el.getAttribute('aria-hidden') === 'true')) return false;
            if (el.style && (el.style.display === 'none' || el.style.visibility === 'hidden' || el.style.opacity === '0')) return false;
            return true;
          }

          function containsFailureMarker(el) {
            if (!failureQuery || !el || el.nodeType !== 1) return false;
            try {
              if (el.matches && el.matches(failureQuery) && !before.failures.has(el) && isPotentiallyVisibleFailureNode(el)) {
                return true;
              }
              var list = el.querySelectorAll ? el.querySelectorAll(failureQuery) : [];
              for (var i = 0; i < list.length; i++) {
                if (!before.failures.has(list[i]) && isPotentiallyVisibleFailureNode(list[i])) return true;
              }
            } catch (_) {}
            return false;
          }

          function inspectMutationRecords(changes) {
            function collectBoxes(el) {
              if (!el || el.nodeType !== 1) return [];
              var found = [];
              if (el.matches && el.matches(boxSelector)) found.push(el);
              if (el.querySelectorAll) {
                var inner = el.querySelectorAll(boxSelector);
                for (var idx = 0; idx < inner.length; idx++) found.push(inner[idx]);
              }
              return found;
            }
            for (var i = 0; i < changes.length; i++) {
              var change = changes[i];
              if (change.type === 'attributes') {
                if (change.attributeName === 'data-message-id') {
                  activity = true;
                } else if (containsFailureMarker(change.target)) {
                  transientFailureLatched = true;
                  failedLatched = true;
                  activity = true;
                }
              } else if (change.type === 'childList') {
                if (change.target && change.target.nodeType === 1 && change.target.closest && change.target.closest(boxSelector)) {
                  activity = true;
                }
                for (var a = 0; a < change.addedNodes.length; a++) {
                  var added = change.addedNodes[a];
                  if (containsFailureMarker(added)) {
                    transientFailureLatched = true;
                    failedLatched = true;
                    activity = true;
                  }
                  var addedBoxes = collectBoxes(added);
                  if (addedBoxes.length > 0) {
                    activity = true;
                    for (var b = 0; b < addedBoxes.length; b++) {
                      if (before.isNew(addedBoxes[b]) && __flameOwnContent(addedBoxes[b], contentSelector)) {
                        observedAddedOutgoingBoxes.add(addedBoxes[b]);
                      }
                    }
                  }
                }
                for (var r = 0; r < change.removedNodes.length; r++) {
                  if (collectBoxes(change.removedNodes[r]).length > 0) {
                    activity = true;
                  }
                }
              }
            }
          }

          // 持续观察消息行增删、旧气泡内部改动与短暂闪现的失败标记，直至 dispose() 释放。
          var observer = new MutationObserver(inspectMutationRecords);
          var observerActive = false;
          function ensureObserving() {
            if (observerActive) return;
            observerActive = true;
            observer.observe(document.body, {
              subtree: true,
              childList: true,
              attributes: true,
              attributeFilter: ['data-message-id', 'class', 'aria-label', 'title', 'hidden', 'style']
            });
          }

          function onNetEvent(entry) {
            if (!entry || !firstClick) return;
            if (typeof entry.t !== 'number' || entry.t < firstClick) return;
            var host = String(entry.host || '').toLowerCase();
            var path = String(entry.path || '').toLowerCase();
            var send = path.indexOf('/message/send') !== -1;
            var upload = entry.method !== 'GET' && (path.indexOf('/upload') !== -1 ||
              host.indexOf('tos-') !== -1 || (host + path).indexOf('imagex') !== -1);
            if (!send && !upload) return;
            sendNetObserved = true;
            if (typeof entry.status === 'number' && entry.status !== 0) {
              if (entry.status < 200 || entry.status >= 300) {
                sendNetFailed = true;
                failedLatched = true;
              } else if (send) {
                sendNetOk = true;
              }
            }
          }

          function wrapLastMessageForSyncClick() {
            syncAssignedMessages = [];
            var chat = conversation();
            if (!chat || chat.__conflict) return;
            try {
              var desc = Object.getOwnPropertyDescriptor(chat, 'lastMessage');
              if (!desc || !desc.configurable || !desc.writable || desc.get || desc.set) return;
              var curVal = desc.value;
              Object.defineProperty(chat, 'lastMessage', {
                configurable: true,
                enumerable: desc.enumerable,
                get: function () { return curVal; },
                set: function (v) {
                  curVal = v;
                  syncAssignedMessages.push(v);
                }
              });
              syncWrapRestore = function () {
                try {
                  Object.defineProperty(chat, 'lastMessage', {
                    configurable: true,
                    enumerable: desc.enumerable,
                    writable: true,
                    value: curVal
                  });
                } catch (_) {}
              };
            } catch (_) {
              syncWrapRestore = null;
            }
          }

          function unwrapLastMessageForSyncClick() {
            if (syncWrapRestore) {
              var fn = syncWrapRestore;
              syncWrapRestore = null;
              fn();
            }
          }

          function canBegin() {
            if (firstClick) return { ok: false, reason: 'already_clicked' };
            if (!before.sameChat()) return { ok: false, reason: 'conversation_changed' };
            var ctx = evaluateContext(conversation(), panelId());
            if (ctx.mismatch || ctx.unverified) return { ok: false, reason: 'conversation_changed' };
            var ed = currentEditor();
            if (baselineEditor) {
              if (!ed || ed !== baselineEditor || !isEditorCleanEmpty(ed)) {
                return { ok: false, reason: 'editor_not_empty' };
              }
            } else if (ed && !isEditorCleanEmpty(ed)) {
              return { ok: false, reason: 'editor_not_empty' };
            }
            return { ok: true, reason: 'ok' };
          }

          function begin(item, wallMs) {
            firstClick = wallMs;
            activeClick = wallMs;
            bound = null;
            asyncBound = null;
            lockedServerId = null;
            var image = stickerImage(item, false);
            target = imageUrl(image);
            targetImageLoaded = !!(target && image && image.complete && image.naturalWidth > 0);
            completeReplacement = completeReplacement && targetImageLoaded && unchanged();
            observedAddedOutgoingBoxes = new Set();
            ensureObserving();
            wrapLastMessageForSyncClick();
            started = Date.now();
          }

          function hasValidLocalCreatedAt(msg) {
            if (!msg || !(msg.createdAt instanceof Date)) return false;
            var ts = msg.createdAt.getTime();
            return !Number.isNaN(ts) && ts >= started && ts <= Date.now();
          }

          function locallyCreated(msg) {
            return !!msg && msg.source === 5 && hasValidLocalCreatedAt(msg);
          }

          function checkMessageCollectionAnomalies(chat) {
            if (!chat || chat.__conflict) return;
            var list = Array.isArray(chat.messages) ? chat.messages : (Array.isArray(chat.messageList) ? chat.messageList : null);
            if (!list) return;
            var freshLocalIds = new Set();
            for (var i = 0; i < list.length; i++) {
              var m = list[i];
              if (!m || typeof m !== 'object') continue;
              var cId = idStr(m.clientId);
              if (!cId || !fresh(cId)) continue;
              var isRecent = m.createdAt instanceof Date && !Number.isNaN(m.createdAt.getTime()) && m.createdAt.getTime() >= started;
              if (isRecent || (bound && cId === bound) || (asyncBound && cId === asyncBound)) {
                if (isMessageFailed(m)) {
                  failedLatched = true;
                  attemptPoisoned = true;
                }
                if (m.source === 5 || (bound && cId === bound) || (asyncBound && cId === asyncBound)) {
                  freshLocalIds.add(cId);
                }
              }
            }
            if (freshLocalIds.size > 1) {
              multiCandidateConflict = true;
              attemptPoisoned = true;
            }
          }

          // 限于本次点击的同步调用栈。异步到达的历史、跨端同步和其他发送不能事后补绑。
          function captureLocal() {
            unwrapLastMessageForSyncClick();
            if (observerActive) {
              inspectMutationRecords(observer.takeRecords());
            }
            if (!unchanged()) activity = true;

            var distinctFreshClients = new Set();
            for (var i = 0; i < syncAssignedMessages.length; i++) {
              var assigned = syncAssignedMessages[i];
              if (!assigned || typeof assigned !== 'object') continue;
              if (isMessageFailed(assigned)) {
                failedLatched = true;
                attemptPoisoned = true;
              }
              var assignedCid = idStr(assigned.clientId);
              if (assignedCid && fresh(assignedCid)) {
                distinctFreshClients.add(assignedCid);
              }
            }
            syncAssignedMessages = [];
            if (distinctFreshClients.size > 1 || observedAddedOutgoingBoxes.size > 1) {
              multiCandidateConflict = true;
              attemptPoisoned = true;
            }

            var chat = conversation();
            checkMessageCollectionAnomalies(chat);

            if (!before.sameChat()) return;
            var ctx = evaluateContext(chat, panelId());
            if (!ctx.exact || attemptPoisoned || failedLatched) return;

            var msg = lastMessage();
            if (msg && isMessageFailed(msg)) {
              failedLatched = true;
              attemptPoisoned = true;
              return;
            }
            // source=5 为本地创建，flightStatus 0/1/2 尚未完成，3/4 为发送完成或已回流。
            var msgClient = msg ? idStr(msg.clientId) : null;
            var msgServer = msg ? idStr(msg.serverId) : null;
            if (outgoing(msg, ctx) && msgClient && fresh(msgClient) &&
                (!msgServer || msgServer === '0') &&
                locallyCreated(msg) && [0, 1, 2].includes(msg.flightStatus)) {
              bound = msgClient;
              activity = true;
            }
          }

          function hasOnlyTargetStickerDraft(ed) {
            if (!ed || !baselineEditor || ed !== baselineEditor || !__flameIsEffectivelyVisible(ed)) return false;
            if (!target || !targetImageLoaded) return false;
            if (editorTextStripped(ed).length > 0) return false;
            if (ed.querySelector('canvas, video, iframe, audio')) return false;
            var imgs = Array.from(ed.querySelectorAll('img'));
            if (imgs.length !== 1) return false;
            var img = imgs[0];
            if (!__flameIsEffectivelyVisible(img) || !img.complete || img.naturalWidth <= 0) return false;
            if (imageUrl(img) !== target) return false;
            var voids = Array.from(ed.querySelectorAll('[data-slate-void="true"]'));
            if (voids.length > 1) return false;
            if (voids.length === 1 && !voids[0].contains(img)) return false;
            return true;
          }

          function canPublish() {
            if (!firstClick || publishAttempted) return false;
            if (!before.sameChat()) return false;
            var ctx = evaluateContext(conversation(), panelId());
            if (ctx.mismatch || ctx.unverified) return false;
            if (observerActive) {
              inspectMutationRecords(observer.takeRecords());
            }
            var net = __flameSendNetwork(firstClick, true);
            if (net.ok || net.pending || net.failed) {
              sendNetObserved = true;
              if (net.failed) {
                sendNetFailed = true;
                failedLatched = true;
              }
            }
            if (activity || !unchanged() || sendNetObserved || sendNetFailed || failedLatched ||
                transientFailureLatched || attemptPoisoned || multiCandidateConflict) {
              return false;
            }
            if (__flameNewFailure(before, __flameFailureMarkers(failureSelectors))) {
              failedLatched = true;
              return false;
            }
            return hasOnlyTargetStickerDraft(currentEditor());
          }

          function beginPublish(wallMs) {
            publishAttempted = true;
            activeClick = wallMs;
            completeReplacement = completeReplacement && targetImageLoaded && unchanged();
            before.rememberRows();
            original = Array.from(document.querySelectorAll(boxSelector));
            ids = original.map(before.messageId);
            prior = lastMessage();
            priorClient = prior ? idStr(prior.clientId) : null;
            priorServer = prior ? idStr(prior.serverId) : null;
            bound = null;
            asyncBound = null;
            lockedServerId = null;
            observedAddedOutgoingBoxes = new Set();
            ensureObserving();
            wrapLastMessageForSyncClick();
            started = Date.now();
          }

          // 仅向 Kotlin 返回本轮的签名序号、候选代次和布尔量，不传出消息 ID、URL 或用户身份。
          var signaturesByValue = new Map();
          function token(value) {
            if (!signaturesByValue.has(value)) signaturesByValue.set(value, 'm' + (signaturesByValue.size + 1));
            return signaturesByValue.get(value);
          }

          var generation = 0, previousRow = null, previousClient = null, previousServer = null;
          function sample(frame, row, since) {
            if (!since) {
              if (mismatch || unverified) return { identityMismatch: true };
              if (editorNotEmptyAtBaseline) return { editorNotEmpty: true };
              return {
                signatures: frame.signatures.map(token),
                failureMarkerHit: frame.failureMarkerHit,
                hasSendingIndicator: frame.hasSendingIndicator,
                tempPreviewSignatures: frame.tempPreviewSignatures.map(token),
                imSendSucceeded: frame.imSendSucceeded,
                uploadOrSendInFlight: frame.uploadOrSendInFlight,
                uploadOrSendFailed: frame.uploadOrSendFailed,
                stickerGeneration: 0,
                verifiedReplacement: false,
                verifiedModelGrowth: false,
                modelPresent: !!initial,
                messageActivity: false,
                identityConflict: false
              };
            }

            if (observerActive) {
              inspectMutationRecords(observer.takeRecords());
            }

            var chat = conversation();
            var ctx = evaluateContext(chat, panelId());
            if (ctx.mismatch) return null;

            if (frame.imSendSucceeded || frame.uploadOrSendInFlight || frame.uploadOrSendFailed) {
              sendNetObserved = true;
            }
            if (frame.imSendSucceeded) {
              sendNetOk = true;
            }
            if (frame.failureMarkerHit || frame.uploadOrSendFailed || sendNetFailed || transientFailureLatched) {
              failedLatched = true;
            }
            if (!activity && !unchanged()) activity = true;

            var msg = lastMessage();
            checkMessageCollectionAnomalies(chat);
            var id = row ? before.messageId(row) : null;
            var msgClient = msg ? idStr(msg.clientId) : null;
            var msgServer = msg ? idStr(msg.serverId) : null;
            var linked = !!(bound && msg && msgClient === bound);
            var rowMatchesMsg = matchesRow(msg, id);
            var msgChanged = !!(msg && (!prior || msgClient !== priorClient || msgServer !== priorServer));

            // 无论 exact 是否为真，只要存在关联或变更的消息模型失败，一律一票否决并锁存。
            if (msg && (linked || rowMatchesMsg || msgChanged) && isMessageFailed(msg)) {
              failedLatched = true;
              attemptPoisoned = true;
            }

            if (ctx.unverified) {
              if (failedLatched) {
                return {
                  signatures: [],
                  failureMarkerHit: true,
                  hasSendingIndicator: false,
                  tempPreviewSignatures: frame.tempPreviewSignatures.map(token),
                  imSendSucceeded: frame.imSendSucceeded || sendNetOk,
                  uploadOrSendInFlight: frame.uploadOrSendInFlight,
                  uploadOrSendFailed: frame.uploadOrSendFailed || sendNetFailed,
                  stickerGeneration: generation,
                  verifiedReplacement: false,
                  verifiedModelGrowth: false,
                  modelPresent: !!chat,
                  messageActivity: activity || sendNetObserved,
                  identityConflict: true
                };
              }
              return null;
            }

            function lockOrVerifyServerId(cId, sId) {
              if (sId && sId !== '0') {
                if (!serverId(sId) || sId === cId || !fresh(sId)) {
                  attemptPoisoned = true;
                } else if (lockedServerId && sId !== lockedServerId) {
                  attemptPoisoned = true;
                } else if (!lockedServerId) {
                  lockedServerId = sId;
                }
              } else if (lockedServerId) {
                attemptPoisoned = true;
              }
            }

            // 锁定首个有效正服务端 ID；出现 A->B 冲突、回指基线历史 ID、来源或时间矛盾时整次锁死。
            if (linked) {
              if (!outgoing(msg, ctx) || (msg.source !== 1 && msg.source !== 5) || !hasValidLocalCreatedAt(msg)) {
                attemptPoisoned = true;
              }
              lockOrVerifyServerId(msgClient, msgServer);
            } else if (bound && msg && msgChanged && msgClient && msgClient !== bound &&
                fresh(msgClient) && msg.source === 5) {
              attemptPoisoned = true;
            } else if (!bound && chat && ctx.exact && msg && msgChanged && msgClient) {
              if (asyncBound) {
                if (msgClient === asyncBound) {
                  if (!outgoing(msg, ctx) || msg.source !== 5 || !hasValidLocalCreatedAt(msg)) {
                    attemptPoisoned = true;
                  }
                  lockOrVerifyServerId(msgClient, msgServer);
                } else if (fresh(msgClient) && msg.source === 5) {
                  attemptPoisoned = true;
                }
              } else if (outgoing(msg, ctx) && fresh(msgClient) && msg.source === 5 && hasValidLocalCreatedAt(msg)) {
                asyncBound = msgClient;
                lockOrVerifyServerId(msgClient, msgServer);
              }
            }

            var asyncLinked = !!(!bound && asyncBound && msg && msgClient === asyncBound);
            var hasRowSignature = frame.signatures.length > 0;
            var candidate = hasRowSignature && !failedLatched && !attemptPoisoned && !multiCandidateConflict;
            var own = row ? __flameOwnContent(row, contentSelector) : null;
            var image = candidate ? stickerImage(own, true) : null;
            var imgNorm = imageUrl(image);

            if (hasRowSignature) {
              var identity = id || row;
              var clientTok = rowMatchesMsg ? msgClient : null;
              var serverTok = rowMatchesMsg ? msgServer : null;
              if (identity !== previousRow || clientTok !== previousClient || serverTok !== previousServer) generation++;
              previousRow = identity;
              previousClient = clientTok;
              previousServer = serverTok;
            }

            var modelConfirmed = false;
            if (candidate) {
              // 必须存在非空目标图片资源且与加载完成的气泡图规范化路径一致。
              if (!target || !targetImageLoaded || !image || !imgNorm || imgNorm !== target ||
                  !image.complete || image.naturalWidth <= 0) {
                candidate = false;
              } else if (chat) {
                // 同步绑定允许 source 1/5（支持旧行回收与净增）；异步微任务创建严格限 source=5（仅支持净增）。
                var sourceOk = linked ? (msg.source === 1 || msg.source === 5) : (asyncLinked && msg.source === 5);
                modelConfirmed = ctx.exact && (linked || asyncLinked) && sourceOk && rowMatchesMsg &&
                  outgoing(msg, ctx) && fresh(msgClient) && hasValidLocalCreatedAt(msg) &&
                  !!lockedServerId && msgServer === lockedServerId &&
                  serverId(lockedServerId) && fresh(lockedServerId) &&
                  [3, 4].includes(msg.flightStatus) && msg.serverStatus === 0 &&
                  msg.visible === true && msg.isRecalled === false &&
                  (msg.statusCode == null || msg.statusCode === 0);
                if (!modelConfirmed) {
                  candidate = false;
                }
              }
            }

            var trackedMsg = linked || asyncLinked;
            var pendingModel = !!(msg && (trackedMsg || (rowMatchesMsg && msgChanged)) &&
              ([0, 1, 2].includes(msg.flightStatus) || (trackedMsg && (!msgServer || msgServer === '0'))));
            var pending = frame.hasSendingIndicator || pendingModel;
            var settledNoModal = !failedLatched && !attemptPoisoned && !pending && !frame.pendingImgCount && !frame.modalVisible;
            var verifiedReplacement = candidate && !!chat && modelConfirmed && linked && completeReplacement && settledNoModal;
            var verifiedModelGrowth = candidate && !!chat && modelConfirmed && settledNoModal;

            return {
              signatures: candidate ? frame.signatures.map(token) : [],
              failureMarkerHit: frame.failureMarkerHit || failedLatched,
              hasSendingIndicator: pending,
              tempPreviewSignatures: frame.tempPreviewSignatures.map(token),
              imSendSucceeded: frame.imSendSucceeded || sendNetOk,
              uploadOrSendInFlight: frame.uploadOrSendInFlight,
              uploadOrSendFailed: frame.uploadOrSendFailed || sendNetFailed,
              stickerGeneration: generation,
              verifiedReplacement: !!verifiedReplacement,
              verifiedModelGrowth: !!verifiedModelGrowth,
              modelPresent: !!chat,
              messageActivity: activity || sendNetObserved,
              identityConflict: !!attemptPoisoned
            };
          }

          return {
            canBegin: function () { return canBegin().ok; },
            canBeginReason: function () { return canBegin().reason; },
            begin: begin,
            beginPublish: beginPublish,
            captureLocal: captureLocal,
            canPublish: canPublish,
            onNetEvent: onNetEvent,
            sample: sample,
            dispose: function () {
              unwrapLastMessageForSyncClick();
              observerActive = false;
              observer.disconnect();
            },
            matchesClick: function (since) { return activeClick > 0 && activeClick === since; },
            matchesFirstClick: function (since) { return firstClick > 0 && firstClick === since; }
          };
        })(${literal(selfUid)}, ${literal(peerUid)}, ${literal(groupId)}, ${literal(targetType)}, $peerConflict, ${literal(cachedPeerUid)}, $foreignPeersLit);
    """.trimIndent()
}
