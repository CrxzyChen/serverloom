package dev.serverloom.android

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CodexCoreTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun isolatedCredentialsAndProtocol() {
        Assume.assumeTrue(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val code =
            obj(
                "type" to "chatgptDeviceCode",
                "verificationUrl" to "https://auth.openai.com/codex/device",
                "loginId" to "mock-id",
                "userCode" to "QATEST-1234",
            )
        assertEquals("mock-id", CoreLogin.read(code).id)
        for (bad in
            listOf(
                "https://auth.openai.com.example.invalid/codex/device",
                "https://auth.openai.com/codex/device?next=x",
            )) {
            code.put("verificationUrl", bad)
            assertTrue(runCatching { CoreLogin.read(code) }.isFailure)
        }
        val scope = CoreScope(listOf(Binding("local", "rev")), Access.Confirm)
        val target = obj("id" to "S1", "command" to "uptime")
        assertEquals("uptime", ApprovedAction.read(scope, "servers_exec", target).body)
        for (other in listOf(scope.effective(true), CoreScope())) {
            assertTrue(runCatching { ApprovedAction.read(other, "servers_exec", target) }.isFailure)
        }
        for (path in
            listOf(
                "/.ssh/config",
                "/var/../etc/config",
                "/tmp/secret.pem",
                "/etc/shadow",
                "/file\u202Elog",
                "/srv/.env.local",
            )) {
            assertTrue(
                runCatching {
                    ApprovedAction.read(
                        scope,
                        "servers_file_read",
                        obj("id" to "S1", "path" to path),
                    )
                }
                    .isFailure
            )
        }
        for (arg in
            listOf(
                obj("id" to "S2", "command" to "uptime"),
                obj("id" to "S1", "command" to "echo\u0000"),
                obj("id" to "S1", "command" to "uptime", "host" to "other"),
            )) {
            assertTrue(runCatching { ApprovedAction.read(scope, "servers_exec", arg) }.isFailure)
        }
        runBlocking {
            CoreFixture { n, _ -> CoreFixture.message(n, "本地响应") }
                .use { fixture ->
                    val local = fixture.config + "\nrequires_openai_auth = true"
                    val mock = "test-only-" + newId()
                    CodexRuntime.open(context, local).use { core ->
                        assertTrue(core.request("account/read").isNull("account"))
                        val result =
                            core.request(
                                "account/login/start",
                                obj("type" to "apiKey", "apiKey" to mock),
                            )
                        assertEquals("apiKey", result.getString("type"))
                        val me = core.request("account/read").optJSONObject("account")
                        assertEquals("OpenAI API Key", accountLabel(me))
                        assertFalse(core.workspace.parentFile!!.resolve("auth.json").exists())
                        core.request("account/logout")
                        assertTrue(core.request("account/read").isNull("account"))
                    }
                    CodexRuntime.open(context, local).use { core ->
                        assertTrue(core.request("account/read").isNull("account"))
                        val dir = core.workspace.parentFile!!
                        check(dir.name == "codex-test")
                        for (file in
                            dir.walkTopDown().filter { it.isFile && it.length() <= 8_388_608L }) {
                            val raw = file.readBytes().decodeToString()
                            assertFalse(file.name, raw.contains(mock))
                            assertFalse(file.name, raw.contains("private-alias-check"))
                        }
                    }
                    assertTrue(fixture.bodies.isEmpty())
                }
        }
    }

    @Test
    fun embeddedServerUsesOnlyApprovedTools() {
        Assume.assumeTrue(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        runBlocking {
            CoreFixture { n, _ ->
                if (n == 1) CoreFixture.call(n, "servers_list")
                else CoreFixture.message(n, "模型测试回复 $n")
            }
                .use { fixture ->
                    CodexRuntime.open(context, fixture.config).use { core ->
                        assertTrue(
                            core
                                .request("account/read", obj("refreshToken" to false))
                                .isNull("account")
                        )
                        val catalog = core.catalog()
                        assertTrue(catalog.canPlan)
                        for ((index, access) in
                            listOf(
                                    Access.Confirm,
                                    Access.Isolated,
                                    Access.Monitor,
                                    Access.Confirm,
                                    Access.Isolated,
                                )
                                .withIndex()) {
                            val bound = access != Access.Isolated
                            val scope =
                                if (bound) CoreScope(listOf(Binding("local", "v1")), access)
                                else CoreScope()
                            val options =
                                catalog.checked(CoreOptions(plan = index == 1 || index == 3))
                            val init =
                                core.request(
                                    "thread/start",
                                    scope.threadParams(core.workspace.absolutePath, options),
                                )
                            val id = checkedThread(init)
                            assertEquals("fixture", init.getString("modelProvider"))
                            val turn =
                                core.request(
                                    "turn/start",
                                    options.turnParams(id, if (bound) "检查代号" else "只分析发给你的读数"),
                                )
                            val turnId = turn.getJSONObject("turn").getString("id")
                            var text = ""
                            var streamed = false
                            withTimeout(25_000L) {
                                while (true) {
                                    val message = core.events.receive()
                                    val p = message.optJSONObject("params") ?: continue
                                    if (p.optString("threadId") != id) continue
                                    when (message.optString("method")) {
                                        "item/tool/call" -> {
                                            assertTrue(bound)
                                            assertEquals(turnId, p.getString("turnId"))
                                            assertEquals("servers_list", p.getString("tool"))
                                            core.reply(
                                                message.get("id"),
                                                toolAnswer(true, "private-alias-check"),
                                            )
                                        }
                                        "item/agentMessage/delta" -> streamed = true
                                        "item/completed" -> {
                                            val item = p.getJSONObject("item")
                                            if (item.optString("type") == "agentMessage")
                                                text = item.getString("text")
                                        }
                                        "turn/completed" -> {
                                            assertEquals(
                                                "completed",
                                                p.getJSONObject("turn").getString("status"),
                                            )
                                            break
                                        }
                                        else ->
                                            if (message.has("id")) fail("Unsupported interaction")
                                    }
                                }
                            }
                            assertTrue(streamed)
                            assertEquals("模型测试回复 ${index+2}", text)
                            core.request("thread/unsubscribe", obj("threadId" to id))
                        }
                        assertTrue(fixture.errors.isEmpty())
                        assertEquals(6, fixture.bodies.size)
                        assertTrue(fixture.bodies[1].contains("private-alias-check"))
                        val isolated = fixture.bodies[2]
                        fun exposed(body: String): Set<String> {
                            val request = JSONObject(body)
                            val names = mutableSetOf<String>()
                            fun read(tools: org.json.JSONArray?) {
                                tools.mapObjects {
                                    if (it.optString("type") == "namespace")
                                        read(it.getJSONArray("tools"))
                                    else names.add(it.optString("name", it.optString("type")))
                                }
                            }
                            read(request.optJSONArray("tools"))
                            request.optJSONArray("input").mapObjects {
                                if (it.optString("type") == "additional_tools")
                                    read(it.getJSONArray("tools"))
                            }
                            return names
                        }
                        assertEquals(
                            setOf(
                                "request_user_input",
                                "servers_list",
                                "servers_monitor_query",
                                "servers_exec",
                                "servers_files_list",
                                "servers_file_read",
                            ),
                            exposed(fixture.bodies[0]),
                        )
                        assertTrue(exposed(isolated).isEmpty())
                        for (index in 3..4) assertEquals(
                            setOf("request_user_input", "servers_list", "servers_monitor_query"),
                            exposed(fixture.bodies[index]),
                        )
                        assertTrue(exposed(fixture.bodies[5]).isEmpty())
                        for (key in
                            listOf(
                                "servers_list",
                                "private-alias-check",
                                "servers_exec",
                                "servers_monitor_query",
                                "<cwd>",
                                "<workspace_roots>",
                                "shell_command",
                                "exec_command",
                                "view_image",
                                "web_search",
                                "apply_patch",
                                "servers_file_read",
                                "/data/user/",
                            )) {
                            assertFalse("unexpected $key", isolated.contains(key))
                        }
                        assertFalse(core.workspace.parentFile!!.resolve("auth.json").exists())
                    }
                }
        }
    }
}
