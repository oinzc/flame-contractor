package io.github.oinzc.flamecontractor.execution.webview

import java.net.URI
import java.util.Locale

internal object DouyinNavigationPolicy {
    const val CHAT_HOST = "www.douyin.com"

    private val verificationDomainSuffixes = setOf("amemv.com", "snssdk.com", "zijieapi.com", "bytedance.com")
    private val verificationLabels = setOf("passport", "sso", "verify", "captcha", "security", "ucenter", "vcs")
    private val verificationPath = Regex("(?:^|/)(?:passport|sso|verify|verification|captcha|security|ucenter|qrcode|qrconnect)(?:/|$)")

    fun isAllowed(rawUrl: String?): Boolean {
        val uri = httpsUri(rawUrl) ?: return false
        val host = uri.host.lowercase(Locale.ROOT).trimEnd('.')
        if (isDomain(host, "douyin.com")) return true
        return verificationDomainSuffixes.any { isDomain(host, it) } &&
            (host.split('.').any { it in verificationLabels } || verificationPath.containsMatchIn(uri.path.lowercase(Locale.ROOT)))
    }

    fun isTrustedChatPage(rawUrl: String?): Boolean {
        val uri = httpsUri(rawUrl) ?: return false
        return uri.host.equals(CHAT_HOST, ignoreCase = true) &&
            (uri.path == "/chat" || uri.path.startsWith("/chat/"))
    }

    private fun httpsUri(rawUrl: String?): URI? {
        if (rawUrl.isNullOrBlank()) return null
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        return uri.takeIf {
            it.scheme.equals("https", ignoreCase = true) &&
                !it.host.isNullOrEmpty() && it.rawUserInfo == null && (it.port == -1 || it.port == 443)
        }
    }

    private fun isDomain(host: String, domain: String): Boolean = host == domain || host.endsWith(".$domain")
}
