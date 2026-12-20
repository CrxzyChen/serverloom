package dev.serverloom.android

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal fun obj(vararg fields: Pair<String, Any?>): JSONObject =
    JSONObject().apply { fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }

// Each request is scoped to one child process. Never fall back to a system binary,
// a downloaded executable, a desktop socket, or a shell.
internal class CodexRuntime
private constructor(
    val workspace: File,
    private val child: Process,
    val savedLogin: SavedLogin?,
) : Closeable {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val ids = AtomicInteger()
    private val closed = AtomicBoolean()
    val events = Channel<JSONObject>(256)
    val alive
        get() = !closed.get() && child.isAlive

    init {
        io.launch {
            try {
                readMessages(child.inputStream) { msg ->
                    if (msg.has("method")) events.send(msg)
                    else {
                        val reply = waiting.remove(msg.optInt("id", -1)) ?: return@readMessages
                        val result = msg.optJSONObject("result")
                        if (msg.has("error") || result == null) {
                            reply.completeExceptionally(
                                IllegalStateException(coreFailure(msg.optJSONObject("error")))
                            )
                        } else reply.complete(result)
                    }
                }
            } catch (_: Exception) {
                // A protocol failure closes all pending requests without logging prompts.
            } finally {
                close()
            }
        }
    }

    private suspend fun write(message: JSONObject) =
        withContext(Dispatchers.IO) {
            writeLock.withLock {
                check(alive) { "Codex 已停止，请重新连接" }
                child.outputStream.apply {
                    write((message.toString() + "\n").toByteArray())
                    flush()
                }
            }
        }

    suspend fun request(
        method: String,
        params: JSONObject = JSONObject(),
        timeout: Long = 30_000L,
    ): JSONObject {
        val id = ids.incrementAndGet()
        val result = CompletableDeferred<JSONObject>()
        waiting[id] = result
        try {
            return withTimeoutOrNull(timeout) {
                write(obj("id" to id, "method" to method, "params" to params))
                result.await()
            } ?: error("Codex 响应超时，请检查网络后重试")
        } finally {
            waiting.remove(id)
        }
    }

    suspend fun reply(id: Any, result: JSONObject?) {
        if (!alive) return
        if (result == null)
            write(
                obj(
                    "id" to id,
                    "error" to obj("code" to -32601, "message" to "Request unavailable on Android"),
                )
            )
        else write(obj("id" to id, "result" to result))
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { child.destroyForcibly() }
        savedLogin?.closed()
        waiting.values.forEach { it.completeExceptionally(IllegalStateException("Codex 连接中断")) }
        events.close()
        io.cancel()
    }

    private suspend fun handshake() {
        val result =
            request(
                "initialize",
                obj(
                    "clientInfo" to
                        obj(
                            "name" to "serverloom_android",
                            "title" to "NodeTern",
                            "version" to BuildConfig.VERSION_NAME,
                        ),
                    "capabilities" to obj("experimentalApi" to true),
                ),
                30_000L,
            )
        check(
            result.optString("platformOs") == "android" &&
                result
                    .optString("userAgent")
                    .startsWith("serverloom_android/${BuildConfig.CODEX_VERSION} ")
        ) {
            "内置 Codex 与客户端版本不一致"
        }
        write(obj("method" to "initialized", "params" to JSONObject()))
    }

    companion object {
        private val defaults =
            """
            web_search = "disabled"
            check_for_update_on_startup = false
            approval_policy = "never"
            sandbox_mode = "read-only"
            agents.enabled = false
            features.multi_agent_v2 = false
            features.multi_agent = false
            features.code_mode = false
            features.code_mode_only = false
            features.tool_search = false
            [history]
            persistence = "none"
            [analytics]
            enabled = false
            [feedback]
            enabled = false
            """
                .trimIndent()

        // The release variant supplies no custom provider. Instrumentation may
        // inject a loopback provider in its separate test application sandbox.
        suspend fun open(
            context: Context,
            debugConfig: String = "",
            savedLogin: SavedLogin? = null,
        ): CodexRuntime {
            var launched: CodexRuntime? = null
            try {
                val runtime =
                    withContext(Dispatchers.IO) {
                        check(debugConfig.isEmpty() || BuildConfig.DEBUG)
                        val libs = File(context.applicationInfo.nativeLibraryDir)
                        val binary = File(libs, "libcodex.so")
                        check(binary.canExecute()) { "未找到可执行的内置 Codex，请核对安装包与架构" }
                        val home =
                            savedLogin?.home ?: File(
                                context.noBackupFilesDir,
                                if (debugConfig.isEmpty()) "codex" else "codex-test",
                            )
                        val workspace = File(home, "workspace").apply { mkdirs() }
                        val tmp = File(context.cacheDir, "core-tmp").apply { mkdirs() }
                        val roots = File(home, "android-roots.pem")
                        writeAndroidTrust(roots)
                        val builder =
                            ProcessBuilder(
                                    binary.absolutePath,
                                    "app-server",
                                    "--listen",
                                    "stdio://",
                                )
                                .directory(workspace)
                                .redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
                        builder.environment().apply {
                            keys.retainAll(
                                setOf(
                                    "ANDROID_ROOT",
                                    "ANDROID_DATA",
                                    "ANDROID_RUNTIME_ROOT",
                                    "ANDROID_TZDATA_ROOT",
                                    "ANDROID_ART_ROOT",
                                )
                            )
                            put("PATH", "/system/bin")
                            put("HOME", home.absolutePath)
                            put("CODEX_HOME", home.absolutePath)
                            put("TMPDIR", tmp.absolutePath)
                            put("LD_LIBRARY_PATH", libs.absolutePath)
                            put("SSL_CERT_FILE", roots.absolutePath)
                            put("CODEX_CA_CERTIFICATE", roots.absolutePath)
                            put("TERM", "dumb")
                            put("LANG", "C.UTF-8")
                            put("RUST_LOG", "off")
                        }
                        val catalog = restrictedCatalog(builder, home)
                        val mode = if (savedLogin == null) "ephemeral" else "file"
                        File(home, "config.toml")
                            .writeText(
                                "model_catalog_json = '${catalog.absolutePath}'\n" +
                                    "cli_auth_credentials_store = '$mode'\n" +
                                    defaults.replace("[history]", debugConfig + "\n[history]") +
                                    "\n"
                            )
                        CodexRuntime(workspace, builder.start(), savedLogin).also { launched = it }
                    }
                runtime.handshake()
                return runtime
            } catch (e: Throwable) {
                launched?.close()
                throw e
            }
        }

        // Some model profiles enable code mode, patching and delegation even
        // with the corresponding feature flags off. Restrict all profiles at
        // the catalog level before app-server builds its list of tools.
        private fun restrictedCatalog(builder: ProcessBuilder, home: File): File {
            val file = File(home, "mobile-models.json")
            val temp = File(home, "catalog").apply { mkdirs() }
            val raw = File(temp, "bundled.json")
            // Reuse only a byte-identical bundled catalog. It contains no
            // account data. A changed runtime or incomplete first launch
            // regenerates the file. Restrictions are always reapplied.
            fun verified(): ByteArray? {
                if (!raw.isFile || raw.length() !in 1..4_194_304) return null
                val bytes = raw.readBytes()
                val hash =
                    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                        "%02x".format(it)
                    }
                return bytes.takeIf { hash == BuildConfig.CODEX_CATALOG_SHA256 }
            }
            val catalog =
                verified()
                    ?: run {
                        val dump =
                            ProcessBuilder(
                                    builder.command().first(),
                                    "debug",
                                    "models",
                                    "--bundled",
                                )
                                .directory(temp)
                                .redirectError(builder.redirectError())
                                .redirectOutput(raw)
                        dump.environment().apply {
                            clear()
                            putAll(builder.environment())
                            put("CODEX_HOME", temp.absolutePath)
                        }
                        val child = dump.start()
                        try {
                            check(child.waitFor(25, TimeUnit.SECONDS) && child.exitValue() == 0) {
                                "无法载入内置模型目录"
                            }
                        } finally {
                            if (child.isAlive) child.destroyForcibly()
                        }
                        checkNotNull(verified()) { "内置模型目录完整性校验未通过" }
                    }
            val bundled = JSONObject(catalog.decodeToString())
            bundled.getJSONArray("models").mapObjects { model ->
                model
                    .put("tool_mode", "direct")
                    .put("multi_agent_version", "disabled")
                    .put("apply_patch_tool_type", JSONObject.NULL)
                    .put("experimental_supported_tools", JSONArray())
                    .put("node_repl_disabled", true)
                    .put("supports_search_tool", false)
            }
            file.writeText(bundled.toString())
            return file
        }

        private fun writeAndroidTrust(file: File) {
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val encoder = Base64.getMimeEncoder(64, byteArrayOf(10))
            val pem = buildString {
                store
                    .aliases()
                    .asSequence()
                    .filter { it.startsWith("system:") }
                    .forEach {
                        val cert = store.getCertificate(it) ?: return@forEach
                        appendLine("-----BEGIN CERTIFICATE-----")
                        appendLine(encoder.encodeToString(cert.encoded))
                        appendLine("-----END CERTIFICATE-----")
                    }
            }
            check(pem.isNotEmpty()) { "未找到系统信任的证书，已停止连接" }
            file.writeText(pem)
        }
    }
}

// Read chunks instead of readLine(), which would allocate an unbounded string
// if the other end failed halfway through a frame.
internal suspend fun readMessages(stream: InputStream, receive: suspend (JSONObject) -> Unit) {
    val frame = StringBuilder()
    val chars = CharArray(8192)
    stream.reader(Charsets.UTF_8).use { reader ->
        while (true) {
            val count = reader.read(chars)
            if (count < 0) break
            var start = 0
            for (i in 0 until count) {
                if (chars[i] == '\n') {
                    frame.append(chars, start, i - start)
                    require(frame.length <= 4_194_304)
                    if (frame.isNotBlank()) receive(JSONObject(frame.toString()))
                    frame.clear()
                    start = i + 1
                }
            }
            frame.append(chars, start, count - start)
            require(frame.length <= 4_194_304)
        }
        require(frame.isBlank())
    }
}

// Do not forward raw service errors, headers, paths or authorization codes to the UI.
internal fun coreFailure(error: JSONObject?): String {
    val reason = error?.toString()?.lowercase().orEmpty()
    return when {
        "unauthorized" in reason || "401" in reason || "invalid_api_key" in reason ->
            "登录已失效或密钥不可用，请重新登录"
        "429" in reason || "usagelimit" in reason || "quota" in reason -> "请求过多或额度已用完，请稍后重试"
        "403" in reason || "forbidden" in reason -> "服务拒绝访问，请检查账号权限与网络"
        "workspace routing" in reason || "workspace_routing" in reason ->
            "暂时无法核对 ChatGPT 工作区，请检查网络后重试"
        "login server" in reason || "callback" in reason -> "无法启动网页登录，请稍后重试"
        "contextwindow" in reason -> "对话已达上下文上限，请新建对话"
        "network" in reason ||
            "connect" in reason ||
            "timeout" in reason ||
            "stream" in reason ||
            "sending request" in reason -> "无法连接 Codex 服务，请检查网络与系统时间"
        else -> "Codex 未能完成请求，请核对登录、模型和网络"
    }
}
