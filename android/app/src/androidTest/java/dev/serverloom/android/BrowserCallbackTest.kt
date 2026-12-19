package dev.serverloom.android

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.Socket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserCallbackTest {
    @Test
    fun bundledCoreAcceptsACancellationThenADeclinedBrowserCallback() {
        Assume.assumeTrue(BuildConfig.DEBUG && Build.MODEL.contains("sdk", true))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            CoreFixture { _, _ -> error("No inference during login") }.use { fixture ->
                CodexRuntime.open(context, fixture.config + "\nrequires_openai_auth = true").use { core ->
                    suspend fun start() = CoreLogin.read(
                        core.request("account/login/start", obj("type" to "chatgpt")),
                        SystemClock.elapsedRealtime(),
                    )
                    val canceled = start()
                    val result = core.request("account/login/cancel", obj("loginId" to canceled.id))
                    assertEquals("canceled", result.optString("status"))
                    val pending = start()
                    assertNotEquals(canceled.id, pending.id)
                    val url = Uri.parse(checkNotNull(pending.takeUrl()))
                    val callback = Uri.parse(checkNotNull(url.getQueryParameter("redirect_uri")))
                    // Act as a declining browser on this emulator. No external page or account.
                    val path = callback.buildUpon()
                        .appendQueryParameter("error", "access_denied")
                        .appendQueryParameter("state", checkNotNull(url.getQueryParameter("state")))
                        .build()
                    Socket(InetAddress.getByName("127.0.0.1"), callback.port).use { socket ->
                        socket.soTimeout = 10_000
                        val line = "GET ${path.encodedPath}?${path.encodedQuery} HTTP/1.1\r\n" +
                            "Host: ${callback.authority}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(line.toByteArray())
                        assertTrue(socket.getInputStream().bufferedReader().readLine().startsWith("HTTP/"))
                    }
                    withTimeout(10_000) {
                        for (event in core.events) {
                            if (event.optString("method") != "account/login/completed") continue
                            val status = pending.complete(event.getJSONObject("params")) ?: continue
                            assertFalse(status)
                            return@withTimeout
                        }
                        fail("No login completion")
                    }
                    assertTrue(core.request("account/read").isNull("account"))
                    assertFalse(core.workspace.parentFile!!.resolve("auth.json").exists())
                    assertTrue(fixture.bodies.isEmpty())
                }
            }
        }
    }
}
