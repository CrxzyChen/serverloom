package dev.serverloom.android

import java.io.BufferedInputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/** A model substitute in the test APK. The client, JSON-RPC and Rust core are real. */
internal class CoreFixture(val respond: (Int, JSONObject) -> JSONObject) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val bodies = CopyOnWriteArrayList<String>()
    val errors = CopyOnWriteArrayList<Throwable>()
    @Volatile var workspaceOnline = true
    private val done = AtomicBoolean(false)
    val config =
        """
        model_provider = "fixture"
        chatgpt_base_url = "http://127.0.0.1:${server.localPort}/backend-api"
        [model_providers.fixture]
        name = "Local test"
        base_url = "http://127.0.0.1:${server.localPort}/v1"
        wire_api = "responses"
        request_max_retries = 0
        stream_max_retries = 0
    """
            .trimIndent()

    init {
        thread(isDaemon = true, name = "local-model") {
            while (!done.get()) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 16000
                        val stream = BufferedInputStream(socket.getInputStream())
                        val header = StringBuilder()
                        while (!header.endsWith("\r\n\r\n")) {
                            val ch = stream.read()
                            require(ch >= 0 && header.length < 65536)
                            header.append(ch.toChar())
                        }
                        val out = socket.getOutputStream()
                        if (
                            workspaceOnline &&
                                (header.startsWith("GET /backend-api/wham/accounts/check ") ||
                                    header.startsWith("GET /api/codex/accounts/check "))
                        ) {
                            val account =
                                obj(
                                    "id" to "test-workspace",
                                    "workspace_backend_origin" to "https://chatgpt.com",
                                    "account_routing_override" to "NO_CONSTRAINT",
                                )
                            val body =
                                obj("accounts" to JSONArray().put(account)).toString().toByteArray()
                            out.write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray()
                            )
                            out.write(body)
                            out.flush()
                            return@use
                        }
                        if (!header.startsWith("POST /v1/responses ")) {
                            out.write(
                                "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                    .toByteArray()
                            )
                            return@use
                        }
                        val size =
                            header
                                .lines()
                                .first { it.startsWith("content-length:", ignoreCase = true) }
                                .substringAfter(':')
                                .trim()
                                .toInt()
                        require(size in 1..4_194_304)
                        val data = ByteArray(size)
                        java.io.DataInputStream(stream).readFully(data)
                        val body = String(data)
                        bodies.add(body)
                        val n = bodies.size
                        val item = respond(n, JSONObject(body))
                        val id = "resp_$n"
                        val events =
                            mutableListOf(
                                obj(
                                    "type" to "response.created",
                                    "response" to obj("id" to id, "status" to "in_progress"),
                                )
                            )
                        if (item.getString("type") == "message") {
                            events.add(
                                obj(
                                    "type" to "response.output_item.added",
                                    "output_index" to 0,
                                    "item" to
                                        JSONObject(item.toString()).put("content", JSONArray()),
                                )
                            )
                            events.add(
                                obj(
                                    "type" to "response.output_text.delta",
                                    "output_index" to 0,
                                    "item_id" to item.getString("id"),
                                    "content_index" to 0,
                                    "delta" to
                                        item
                                            .getJSONArray("content")
                                            .getJSONObject(0)
                                            .getString("text"),
                                )
                            )
                        }
                        events.add(
                            obj(
                                "type" to "response.output_item.done",
                                "output_index" to 0,
                                "item" to item,
                            )
                        )
                        events.add(
                            obj(
                                "type" to "response.completed",
                                "response" to
                                    obj(
                                        "id" to id,
                                        "status" to "completed",
                                        "output" to JSONArray().put(item),
                                    ),
                            )
                        )
                        val payload = events.joinToString("") { "data: $it\n\n" }.toByteArray()
                        out.write(
                            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                                .toByteArray()
                        )
                        out.write(payload)
                        out.flush()
                    }
                } catch (e: Exception) {
                    if (!done.get()) errors.add(e)
                }
            }
        }
    }

    override fun close() {
        done.set(true)
        server.close()
    }

    companion object {
        fun call(n: Int, name: String, args: JSONObject = JSONObject()) =
            obj(
                "type" to "function_call",
                "name" to name,
                "id" to "fc_$n",
                "call_id" to "call_$n",
                "arguments" to args.toString(),
            )

        fun message(n: Int, text: String) =
            obj(
                "type" to "message",
                "id" to "msg_$n",
                "role" to "assistant",
                "content" to JSONArray().put(obj("type" to "output_text", "text" to text)),
            )
    }
}
