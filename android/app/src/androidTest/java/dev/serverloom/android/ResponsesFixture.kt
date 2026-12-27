package dev.serverloom.android

import dev.cmr.sdk.Connection
import java.io.BufferedInputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/** Loopback-only synthetic Responses server. The installed AAR handles the real model protocol. */
internal class ResponsesFixture(val respond: (Int, JSONObject) -> JSONObject) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val directories = java.util.concurrent.atomic.AtomicInteger()
    val bodies = CopyOnWriteArrayList<String>()
    val errors = CopyOnWriteArrayList<Throwable>()
    private val done = AtomicBoolean(false)
    private val endpoint = "/${newId()}/v1"
    val connection: Connection = Connection.responses("http://127.0.0.1:${server.localPort}$endpoint", null)
    @Volatile var models = listOf("gpt-6.1-terra")
    @Volatile var interruptResponse = 0
    @Volatile var directoryUnavailable = false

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
                        val headers = header.toString()
                        require(!headers.contains("Authorization:", true) && !headers.contains("Cookie:", true))
                        if (headers.startsWith("GET $endpoint/models ")) {
                            directories.incrementAndGet()
                            if (directoryUnavailable) {
                                out.write(("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray())
                                out.flush()
                                return@use
                            }
                            val data = JSONArray(models.map { obj("id" to it, "object" to "model") })
                            val body = obj("data" to data).toString().toByteArray()
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            out.write(body)
                            out.flush()
                            return@use
                        }
                        require(headers.startsWith("POST $endpoint/responses "))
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
                        val request = JSONObject(body)
                        val model = request.getString("model")
                        require(model in models) { "Request must use an advertised model" }
                        val item = respond(n, request)
                        val id = "resp_$n"
                        val events =
                            mutableListOf(
                                obj(
                                    "type" to "response.created",
                                    "response" to obj("id" to id, "model" to model, "status" to "in_progress"),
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
                        else events.add(obj("type" to "response.output_item.added", "output_index" to 0,
                            "item" to JSONObject(item.toString()).put("arguments", "")))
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
                                        "model" to model,
                                        "usage" to obj("input_tokens" to 30, "output_tokens" to 4, "total_tokens" to 34),
                                    ),
                            )
                        )
                        val returned = if (interruptResponse == n) events.take(1) else events
                        val payload = returned.joinToString("") { "event: ${it.getString("type")}\ndata: $it\n\n" }.toByteArray()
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
                "status" to "completed",
                "content" to JSONArray().put(obj("type" to "output_text", "text" to text)),
            )
    }
}
