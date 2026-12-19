package dev.serverloom.android

import java.net.URI
import java.net.URLDecoder
import org.json.JSONObject

// Core owns the loopback listener, OAuth state, PKCE and token exchange. Keep the exact
// authorization URL in memory for one attempt. Never put it in UI text or a data-class dump.
internal class CoreLogin private constructor(
    val id: String,
    private val url: String,
    private val startedAt: Long,
) {
    private var opened = false
    var approved = false
        private set

    fun expired(now: Long) = now - startedAt >= TIMEOUT_MS

    // Recomposition, rotation and returning from the browser must not launch another tab.
    fun takeUrl(reopen: Boolean = false): String? {
        if (approved || (opened && !reopen)) return null
        opened = true
        return url
    }

    fun complete(params: JSONObject): Boolean? {
        if (approved || params.opt("loginId") != id) return null
        approved = params.opt("success") == true
        return approved
    }

    companion object {
        const val TIMEOUT_MS = 5 * 60_000L
        private val callback = Regex("""http://(?:127\.0\.0\.1|localhost):([0-9]{1,5})/auth/callback""")

        fun read(result: JSONObject, now: Long): CoreLogin {
            val id = result.opt("loginId") as? String
            val url = result.opt("authUrl") as? String
            check(
                result.opt("type") == "chatgpt" &&
                    id != null && id.matches(Regex("[a-zA-Z0-9_-]{1,128}")) &&
                    url != null && url.length <= 8192 && validUrl(url)
            ) { "网页登录信息异常，已停止" }
            return CoreLogin(id, url, now)
        }

        private fun validUrl(url: String): Boolean {
            // A malformed URI exception may contain the full link. Do not propagate it.
            try {
                val uri = URI(url)
                if (uri.scheme != "https" || uri.rawAuthority != "auth.openai.com" ||
                    uri.rawPath != "/oauth/authorize" || uri.rawFragment != null) return false
                fun decode(text: String) = URLDecoder.decode(text, "UTF-8")
                val query = (uri.rawQuery ?: return false).split('&').groupBy(
                    { decode(it.substringBefore('=')) },
                    { decode(it.substringAfter('=', "")) },
                )
                fun field(name: String) = query[name]?.singleOrNull().orEmpty()
                val port = callback.matchEntire(field("redirect_uri"))?.groupValues?.get(1)?.toIntOrNull()
                return port != null && port in 1024..65535 &&
                    field("response_type") == "code" &&
                    field("state").isNotBlank() &&
                    field("code_challenge").isNotBlank() &&
                    field("code_challenge_method") == "S256"
            } catch (_: Exception) {
                return false
            }
        }
    }
}
