package app.smsmanager.engine.forward

import java.net.URI
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object WebhookUrlPolicy {
    /** Why the app will not post to this URL, or null when it may. HTTPS only, except opted-in local addresses. */
    fun problem(url: String, allowLan: Boolean): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return "Not a valid URL"
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "The URL must start with https://"
        // URI.host is null for names it dislikes (underscores), so fall back to the authority.
        val host = (uri.host ?: uri.rawAuthority?.substringAfterLast('@')?.substringBefore(':'))
            ?.removePrefix("[")?.removeSuffix("]")?.lowercase()
        if (host.isNullOrEmpty()) return "The URL has no host"
        if (scheme == "https") return null
        if (!allowLan) return "Plain http is only allowed for local addresses (enable \"Allow local network\")"
        if (!isLocalHost(host)) return "Plain http is only allowed for local addresses; use https"
        return null
    }

    fun isLocalHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".local")) return true
        if (':' in host) {
            // IPv6 literal: loopback, unique local (fc00::/7) or link local (fe80::/10).
            return host == "::1" || Regex("^(f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):.*").matches(host)
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val n = parts.map { p -> p.toIntOrNull()?.takeIf { it in 0..255 } ?: return false }
        return n[0] == 10 || n[0] == 127 ||
            (n[0] == 172 && n[1] in 16..31) ||
            (n[0] == 192 && n[1] == 168) ||
            (n[0] == 169 && n[1] == 254)
    }
}

object WebhookSigner {
    const val TIMESTAMP_HEADER = "X-SmsManager-Timestamp"
    const val SIGNATURE_HEADER = "X-SmsManager-Signature"

    /** `sha256=<hex HMAC-SHA256(secret, "<unixSeconds>.<body>")>` */
    fun signature(secret: String, unixSeconds: Long, body: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal("$unixSeconds.$body".toByteArray(Charsets.UTF_8))
        return "sha256=" + digest.joinToString("") { "%02x".format(it) }
    }
}

enum class DeliveryOutcome { SUCCESS, PERMANENT_FAILURE, RETRY }

object RetryPolicy {
    const val MAX_ATTEMPTS = 5

    /** Redirects are not followed (they could downgrade to plain http), so a 3xx will not fix itself. */
    fun forHttp(code: Int): DeliveryOutcome = when {
        code in 200..299 -> DeliveryOutcome.SUCCESS
        code == 408 || code == 429 -> DeliveryOutcome.RETRY
        code in 300..499 -> DeliveryOutcome.PERMANENT_FAILURE
        else -> DeliveryOutcome.RETRY
    }
}
