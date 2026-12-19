package dev.serverloom.android

import java.net.URLEncoder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserLoginTest {
    private val endpoint = "https://auth.openai.com/oauth/authorize"
    private val callback = "http://127.0.0.1:1455/auth/callback"

    private fun link(redirect: String = callback): String {
        val encoded = URLEncoder.encode(redirect, "UTF-8")
        return "$endpoint?response_type=code&redirect_uri=$encoded&state=fixture-state" +
            "&code_challenge=fixture-challenge&code_challenge_method=S256&scope=openid+profile"
    }

    private fun reply(url: String = link()) =
        JSONObject().put("type", "chatgpt").put("loginId", "local-attempt").put("authUrl", url)

    private fun rejected(value: JSONObject) {
        val error = assertThrows(IllegalStateException::class.java) { CoreLogin.read(value, 0) }
        assertEquals("网页登录信息异常，已停止", error.message)
    }

    @Test fun handsTheOriginalLinkToTheBrowserOnlyOnceUnlessExplicitlyReopened() {
        for (redirect in listOf(callback, "http://localhost:1457/auth/callback")) {
            val url = link(redirect)
            val login = CoreLogin.read(reply(url), 1000)
            assertFalse(login.toString().contains("fixture-state"))
            assertEquals(url, login.takeUrl())
            assertNull(login.takeUrl())
            assertEquals(url, login.takeUrl(reopen = true))
            assertNull(login.takeUrl())
            assertFalse(login.expired(1000 + CoreLogin.TIMEOUT_MS - 1))
            assertTrue(login.expired(1000 + CoreLogin.TIMEOUT_MS))
        }
    }

    @Test fun acceptsOnlyCompletionForTheCurrentLoginAndOnlyOnce() {
        val login = CoreLogin.read(reply(), 0)
        val event = JSONObject().put("loginId", "other").put("success", true)
        assertNull(login.complete(event))
        assertFalse(login.approved)
        assertEquals(true, login.complete(event.put("loginId", login.id)))
        assertTrue(login.approved)
        assertNull(login.takeUrl(reopen = true))
        assertNull(login.complete(event.put("success", false)))
        assertTrue(login.approved)
        assertEquals(false, CoreLogin.read(reply(), 0).complete(event))
        assertEquals(false, CoreLogin.read(reply(), 0).complete(event.put("success", "true")))
    }

    @Test fun rejectsOtherLoginTypesAndInvalidPagesWithoutExposingTheLink() {
        rejected(reply().put("type", "chatgptDeviceCode"))
        rejected(reply().put("loginId", ""))
        rejected(reply().put("loginId", JSONObject.NULL))
        rejected(reply().put("authUrl", JSONObject.NULL))
        for (url in listOf(
            link().replace("https:", "http:"),
            link().replace("auth.openai.com", "auth.openai.com.example.invalid"),
            link().replace("auth.openai.com", "user@auth.openai.com"),
            link().replace("auth.openai.com", "auth.openai.com:8080"),
            link().replace("/oauth/authorize", "/other"),
            link() + "#fragment",
            link() + "&broken=%ZZ",
            link().replace("fixture-state", ""),
            link().replace("response_type=code", "response_type=token"),
            link().replace("S256", "plain"),
            link().replace("fixture-challenge", ""),
            link() + "&redirect%5Furi=other",
            link() + "&state=second",
            link() + "a".repeat(8192),
        )) rejected(reply(url))
    }

    @Test fun acceptsOnlyLoopbackCallbackOnAnExplicitPort() {
        for (redirect in listOf(
            "https://example.invalid/auth/callback",
            "http://127.0.0.1.example.invalid:1455/auth/callback",
            "http://localhost:1455@other.invalid/auth/callback",
            "http://localhost/auth/callback",
            "http://127.0.0.1:0/auth/callback",
            "http://127.0.0.1:65536/auth/callback",
            "http://127.0.0.1:1455/other",
            "$callback?extra=value",
            "$callback#fragment",
        )) rejected(reply(link(redirect)))
    }
}
