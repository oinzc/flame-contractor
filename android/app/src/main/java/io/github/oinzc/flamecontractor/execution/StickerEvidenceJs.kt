package io.github.oinzc.flamecontractor.execution

import io.github.oinzc.flamecontractor.core.selectors.SelectorBundle

/**
 * 只在表情基线脚本中安装，确认结束时随 __flameMediaBefore 释放。
 * 可选证据采用 Web IM SDK 的 Conversation / Message 语义。页面未暴露这些字段时，
 * 保留原来的净增确认，禁止把陌生的 data-message-id 当作本次发送。
 */
internal fun stickerEvidenceJs(
    bundle: SelectorBundle,
    selfUid: String?,
    peerUid: String?,
    groupId: String?,
    historySettled: Boolean,
): String {
    fun literal(value: String?) = value?.let(DouyinJsScripts::jsStringLiteral) ?: "null"
    return """
        before.sticker = (function (self, peer, group) {
          var header = __flameUniqueVisible(${DouyinJsScripts.jsStringLiteral(bundle.rightTitle)});
          var boxSelector = ${DouyinJsScripts.jsStringLiteral(bundle.mediaMessageBoxes)};
          var contentSelector = ${DouyinJsScripts.jsStringLiteral(bundle.mediaMessageContent)};
          // 只读右侧标题组件的当前会话，不遍历消息列表、引用消息或其他会话的 props。
          function conversation() {
            if (!header) return null;
            for (var key of Object.keys(header)) {
              if (key.indexOf('__reactProps$') === 0 && header[key] && header[key].conversation) return header[key].conversation;
              if (key.indexOf('__reactFiber$') !== 0) continue;
              var fiber = header[key];
              for (var hop = 0; fiber && hop < 8; hop++, fiber = fiber.return) {
                var props = fiber.memoizedProps;
                if (props && props.conversation) return props.conversation;
              }
            }
            return null;
          }
          function panelId() {
            var panel = header && header.closest('[data-conversation-id]');
            return panel && panel.getAttribute('data-conversation-id');
          }
          function stickerImage(container) {
            if (!container) return null;
            var images = container.matches('img') ? [container] : Array.from(container.querySelectorAll('img'));
            var media = images.filter(function (img) {
              return __flameIsEffectivelyVisible(img) && !/avatar/i.test(img.src);
            });
            return media.length === 1 ? media[0] : null;
          }
          function imageUrl(img) {
            var url = img && (img.currentSrc || img.src);
            return /^https:\/\//i.test(url) ? url : null;
          }
          var initial = conversation();
          var cid = initial && initial.id;
          var type = initial && initial.type;
          var member = initial && initial.userInfo;
          var uid = member && member.userId;
          var sec = member && member.secUid;
          var panel = panelId();
          var direct = /^(\d{1,4}):1:(\d+):(\d+)$/.exec(cid);
          var selfMatches = !!self && typeof uid === 'string' && /^[1-9]\d*$/.test(uid) && (self === uid || self === sec);
          var peerMatches = !!peer && !group && direct && type === 1 && uid !== peer &&
            initial.toParticipantUserId === peer &&
            ((direct[2] === uid && direct[3] === peer) || (direct[2] === peer && direct[3] === uid));
          var groupMatches = !!group && !peer && type === 2 &&
            (cid === group || (typeof cid === 'string' && cid.replace(/^\d{1,4}:2:/, '') === group)) &&
            (!initial.shortId || initial.shortId === group);
          var exact = selfMatches && (peerMatches || groupMatches) && (!panel || panel === cid);
          var mismatch = !!(initial && (
            (self && uid && (sec || /^\d+$/.test(self)) && !selfMatches) ||
            (peer && (type === 2 || (initial.toParticipantUserId && initial.toParticipantUserId !== peer) ||
              (direct && uid && initial.toParticipantUserId && !peerMatches))) ||
            (group && (type === 1 || (cid && !groupMatches))) ||
            (panel && cid && panel !== cid)
          ));
          var sameHeader = before.sameChat;
          var changed = false;
          before.sameChat = function () {
            if (changed) return false;
            var current = conversation();
            var user = current && current.userInfo;
            var same = sameHeader();
            if (panelId() !== panel || (cid && (!current || current.id !== cid || current.type !== type)) ||
                (uid && (!user || user.userId !== uid || user.secUid !== sec)) ||
                (peerMatches && current.toParticipantUserId !== peer) ||
                (groupMatches && current.shortId && current.shortId !== group) ||
                (exact && !same)) changed = true;
            return !changed && same;
          };
          function lastMessage() {
            var chat = conversation();
            return chat && chat.lastMessage;
          }
          function matchesRow(message, rowId) {
            return !!message && !!rowId && (rowId === message.clientId || rowId === message.serverId);
          }
          function outgoing(message) {
            return message && message.conversationId === cid && message.conversationType === (group ? 2 : 1) &&
              message.isFromMe === true && message.sender === uid &&
              (!peer || !message.toUserId || message.toUserId === peer) &&
              (!sec || !message.secSender || message.secSender === sec);
          }
          var prior = lastMessage();
          var priorClient = prior && prior.clientId;
          var priorServer = prior && prior.serverId;
          var original = Array.from(boxes);
          var ids = original.map(before.messageId);
          function serverId(id) {
            return typeof id === 'string' && /^[1-9]\d{0,18}$/.test(id) &&
              (id.length < 19 || id <= '9223372036854775807');
          }
          var complete = $historySettled && exact && tail && !pendingImgCount && !hasSendingIndicator && !modalVisible &&
            ids.length > 0 && ids.every(function (id) { return id && id.trim() === id; }) &&
            new Set(ids).size === ids.length && typeof priorClient === 'string' && priorClient.trim() &&
            serverId(priorServer) && prior.conversationId === cid &&
            matchesRow(prior, before.messageId(tail));
          function unchanged() {
            var rows = document.querySelectorAll(boxSelector);
            var msg = lastMessage();
            return rows.length === original.length && original.every(function (row, i) {
              return row === rows[i] && before.messageId(row) === ids[i];
            }) && (prior ? msg && msg.clientId === priorClient && msg.serverId === priorServer : !msg);
          }
          function fresh(id) {
            return typeof id === 'string' && id && id.trim() === id && id !== priorClient &&
              id !== priorServer && !before.knownId(id);
          }
          var click = 0, started = 0, target = null, bound = null, activity = false;
          // 两帧之间出现又撤下的气泡也会否决草稿补点。观察器不提供任何成功证据。
          var observer = new MutationObserver(function (changes) {
            function containsRow(el) {
              return el.nodeType === 1 && (el.matches(boxSelector) || el.querySelector(boxSelector));
            }
            if (changes.some(function (change) {
              return change.type === 'attributes' || Array.from(change.addedNodes).some(containsRow) ||
                Array.from(change.removedNodes).some(containsRow);
            })) markActivity();
          });
          function markActivity() {
            activity = true;
            observer.disconnect();
          }
          function begin(item, wallMs) {
            click = wallMs;
            var image = stickerImage(item);
            target = imageUrl(image);
            complete = complete && target && image.complete && image.naturalWidth > 0 && unchanged();
            observer.observe(document.body, {subtree: true, childList: true, attributeFilter: ['data-message-id']});
            started = Date.now();
          }
          function locallyCreated(msg) {
            return msg.source === 5 && msg.createdAt instanceof Date &&
              msg.createdAt.getTime() >= started && msg.createdAt.getTime() <= Date.now();
          }
          // 限于本次点击的同步调用栈。异步到达的历史、跨端同步和其他发送不能事后补绑。
          function captureLocal() {
            if (!unchanged()) markActivity();
            if (!complete || !before.sameChat()) return;
            var msg = lastMessage();
            // source=5 为本地创建，flightStatus 0/1/2 尚未完成，3/4 为发送完成或已回流。
            if (outgoing(msg) && fresh(msg.clientId) && (!msg.serverId || msg.serverId === '0') &&
                locallyCreated(msg) && [0, 1, 2].includes(msg.flightStatus)) {
              bound = msg.clientId;
              markActivity();
            }
          }
          function canPublish() {
            var net = __flameSendNetwork(click, true);
            return !activity && unchanged() && !net.ok && !net.pending && !net.failed &&
              !__flameNewFailure(before, __flameFailureMarkers(${DouyinJsScripts.jsStringArrayLiteral(bundle.sendFailureMarkers)}));
          }
          // 仅向 Kotlin 返回本轮的签名序号、候选代次和布尔量，不传出消息 ID、URL 或用户身份。
          var signaturesByValue = new Map();
          function token(value) {
            if (!signaturesByValue.has(value)) signaturesByValue.set(value, 'm' + (signaturesByValue.size + 1));
            return signaturesByValue.get(value);
          }
          // 有当前会话模型时，净增也不能采信旧消息、另一端同步或已被替换的候选。
          function matchesOutgoing(msg, id, linked) {
            if (!outgoing(msg) || !matchesRow(msg, id) || !fresh(msg.clientId) || (bound && !linked)) return false;
            if (linked ? msg.source !== 1 && msg.source !== 5 : !locallyCreated(msg)) return false;
            var server = msg.serverId;
            return !server || server === '0' || (server !== msg.clientId && serverId(server) && fresh(server));
          }
          var generation = 0, previousRow = null, previousClient = null, previousServer = null;
          function sample(frame, row, since) {
            if (!since && mismatch) return { identityMismatch: true };
            var candidate = since && frame.signatures.length > 0;
            var id = candidate && before.messageId(row);
            var msg = since && lastMessage();
            var linked = bound && msg && msg.clientId === bound;
            var client = matchesRow(msg, id) && msg.clientId;
            var server = matchesRow(msg, id) && msg.serverId;
            var image = candidate && stickerImage(__flameOwnContent(row, contentSelector));
            if (since && !activity && !unchanged()) markActivity();
            if (candidate) {
              var identity = id || row;
              if (identity !== previousRow || client !== previousClient || server !== previousServer) generation++;
              previousRow = identity;
              previousClient = client;
              previousServer = server;
              if ((target && (imageUrl(image) !== target || !image.complete || image.naturalWidth <= 0)) ||
                  (exact && !matchesOutgoing(msg, id, linked))) candidate = false;
            }
            var observed = linked || (candidate && exact);
            var failed = observed && (msg.flightStatus < 0 || msg.serverStatus === 1 || msg.isRecalled === true ||
              (msg.statusCode != null && msg.statusCode !== 0));
            var pending = observed && [0, 1, 2].includes(msg.flightStatus);
            var verified = candidate && linked && !failed && !pending &&
              !frame.pendingImgCount && !frame.modalVisible && fresh(server) && serverId(server) &&
              [3, 4].includes(msg.flightStatus) && msg.serverStatus === 0 && msg.visible === true && msg.isRecalled === false;
            return {
              signatures: !since || candidate ? frame.signatures.map(token) : [],
              failureMarkerHit: frame.failureMarkerHit || !!failed,
              hasSendingIndicator: frame.hasSendingIndicator || !!pending,
              tempPreviewSignatures: frame.tempPreviewSignatures.map(token),
              imSendSucceeded: frame.imSendSucceeded,
              uploadOrSendInFlight: frame.uploadOrSendInFlight,
              uploadOrSendFailed: frame.uploadOrSendFailed,
              stickerGeneration: generation,
              verifiedReplacement: !!verified,
              messageActivity: activity
            };
          }
          return { canBegin: function () { return !click && !mismatch; },
                   begin: begin, captureLocal: captureLocal, canPublish: canPublish, sample: sample,
                   dispose: function () { observer.disconnect(); },
                   matchesClick: function (since) { return click > 0 && click === since; } };
        })(${literal(selfUid)}, ${literal(peerUid)}, ${literal(groupId)});
    """.trimIndent()
}
