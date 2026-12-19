package dev.serverloom.android

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import mobilecore.Mobilecore
import org.json.JSONArray
import org.json.JSONObject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

internal val rules =
    mapOf(
        "cpu" to "CPU 使用率",
        "memory" to "内存使用率",
        "disk" to "磁盘使用率",
        "rx" to "入站网速",
        "tx" to "出站网速",
        "system" to "系统模块",
        "network" to "网络模块",
        "stale" to "采样过期",
        "query" to "连续查询失败",
        "storage" to "采样或存储",
    )

internal data class Incident(
    val key: String,
    val hostId: String,
    val revision: String,
    val rule: String,
    val at: Long,
    val since: Long,
    val recovery: Boolean,
    val source: String,
    val value: Double?,
    val high: Double?,
    val clear: Double?,
    val read: Boolean,
    val plan: String = "",
    val planName: String = "",
    val origin: String = "",
    val batch: String = "",
    val delivery: String = "",
    val deliveryAt: Long = 0,
    val opening: String = "",
    val samples: List<ReadingPoint> = emptyList(),
) {
    fun match(hosts: List<Host>) = hosts.find { it.id == hostId && it.revision == revision }

    fun metric(): Metric? =
        defaults
            .firstOrNull { it.id == rule }
            ?.let {
                it.copy(high = high ?: it.high, clear = clear ?: it.clear)
            }

    companion object {
        fun read(o: JSONObject) =
            Incident(
                o.getString("key"),
                o.getString("id"),
                o.getString("revision"),
                o.getString("rule"),
                o.getLong("at"),
                o.getLong("since"),
                o.getString("kind") == "recovery",
                o.optString("source"),
                o.number("value"),
                o.number("high"),
                o.number("clear"),
                o.optBoolean("read"),
                if (o.has("seq")) "" else o.optString("plan"),
                if (o.has("seq")) "" else o.optString("planName"),
                o.optString("origin"),
                o.optString("batch"),
                o.optString("delivery"),
                o.optLong("deliveryAt"),
                if (o.has("seq")) "" else o.optString("opening"),
                if (o.has("seq")) emptyList() else o.optJSONArray("samples").mapObjects(ReadingPoint::read),
            )
    }
}

// Only authenticated payloads reach this reducer. A retained alert can arrive
// after its recovery. Order by incident time, then source sequence, never arrival.
internal fun mergeInbox(state: JSONObject, messages: List<JSONObject>): List<Incident> {
    val old = state.optJSONArray("events").mapObjects { it }
    val known = old.associateBy { it.getString("key") }.toMutableMap()
    val boundary = state.optLong("floor")
    for (message in messages) {
        val epoch = message.getString("epoch")
        if (message.getLong("sent") >= state.optLong("sent")) {
            state
                .put("sent", message.getLong("sent"))
                .put("state", message.optString("state"))
                .put("open", message.optInt("open"))
                .put("gap", message.optLong("gap"))
        }
        for (e in message.optJSONArray("events").mapObjects { it }) {
            val key = epoch + "/" + e.getLong("seq")
            if (key in known || e.getLong("at") < boundary || e.optString("rule") !in rules)
                continue
            // Receipt fields are local only, never trust fields from a sender.
            listOf("origin", "batch", "delivery", "deliveryAt", "read").forEach { e.remove(it) }
            known[key] = e.put("key", key)
        }
    }
    val sorted =
        known.values.sortedWith(
            compareByDescending<JSONObject> { it.getLong("at") }
                .thenByDescending { it.getLong("seq") }
        )
    val retained = sorted.take(200)
    state.put("events", JSONArray(retained))
    if (sorted.size > 200) state.put("floor", retained.last().getLong("at"))
    val oldKeys = old.map { it.getString("key") }.toSet()
    val seen = mutableSetOf<String>()
    return retained.mapNotNull { row ->
        val item = Incident.read(row)
        val group = listOf(item.hostId, item.revision, item.rule, item.since).joinToString("|")
        if (!seen.add(group) || item.key in oldKeys) null else item
    }
}

internal object Inbox {
    private const val schedule = "serverloom-inbox-refresh"
    private const val notificationId = 1048
    val revision = MutableStateFlow(0L)

    private fun file(ctx: Context) = Vault(ctx.applicationContext, "notifications")

    @Synchronized fun read(ctx: Context) = file(ctx).load() ?: JSONObject()

    @Synchronized
    fun update(ctx: Context, edit: (JSONObject) -> Unit) {
        val state = read(ctx)
        edit(state)
        file(ctx).save(state)
        revision.value++
    }

    @Synchronized
    fun replace(ctx: Context, pair: JSONObject?, fingerprint: String) {
        val state = JSONObject()
        if (pair != null) {
            val current = read(ctx)
            state.put("pair", pair).put("fingerprint", fingerprint)
            if (pair.optJSONObject("push")?.optString("url").orEmpty().isNotBlank()) {
                check(
                    current.optJSONObject("endpoint")?.optString("url") ==
                        pair.getJSONObject("push").getString("url")
                ) {
                    "推送端点已变化，请重新预览"
                }
                listOf("instance", "endpoint", "registration").forEach { name ->
                    state.put(name, current.opt(name))
                }
            }
        }
        file(ctx).save(state)
        revision.value++
        ctx.getSystemService(NotificationManager::class.java).cancel(notificationId)
        val scheduler = WorkManager.getInstance(ctx)
        if (pair == null || pair.optString("base").isEmpty()) scheduler.cancelUniqueWork(schedule)
        else
            scheduler.enqueueUniquePeriodicWork(
                schedule,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<InboxWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    )
                    .build(),
            )
    }

    fun accept(ctx: Context, bodies: List<String>, id: String? = null) {
        if (bodies.isEmpty() || ctx.needsUniversalPackage()) return
        val pair = read(ctx).optJSONObject("pair") ?: return
        if (id != null && pair.getString("id") != id) return
        val serialized = pair.toString()
        val selected =
            bodies.distinct().mapNotNull { body ->
                if (!body.startsWith("SL1.") || body.length > 3800) null
                else
                    runCatching { JSONObject(Mobilecore.readMessage(serialized, body)) }.getOrNull()
            }
        if (selected.isEmpty()) return
        synchronized(this) {
            val state = read(ctx)
            if (state.optJSONObject("pair")?.optString("id") != pair.getString("id")) return
            val batch = newId()
            val added = mergeInbox(state, selected).map {
                it.copy(origin = "relay", batch = batch, delivery = "pending")
            }
            fun receipts(changes: Map<String, Incident>) {
                state.optJSONArray("events").mapObjects { row ->
                    changes[row.optString("key")]?.let {
                        row.put("origin", "relay").put("batch", it.batch)
                            .put("delivery", it.delivery).put("deliveryAt", it.deliveryAt)
                    }
                    row
                }
            }
            receipts(added.associateBy { it.key })
            file(ctx).save(state)
            revision.value++
            if (added.isNotEmpty()) {
                val result = AlertDelivery.submit(ctx, added)
                receipts(result)
                runCatching { file(ctx).save(state); revision.value++ }
            }
        }
    }

    fun notify(ctx: Context, added: List<Incident>): String {
        val local = added.first().plan.isNotEmpty()
        if (!notificationsAllowed(ctx)) return "blocked"
        if (
            Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            return "blocked"
        val launch =
            Intent(ctx, MainActivity::class.java)
                .setAction("dev.serverloom.OPEN_EVENTS")
                .setIdentifier(added.first().batch)
                .putExtra("batch", added.first().batch)
                .putExtra("count", added.size)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val action =
            PendingIntent.getActivity(
                ctx,
                3,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val restored = added.count { it.recovery }
        val n =
            NotificationCompat.Builder(ctx, ALERT_CHANNEL)
                .setSmallIcon(R.drawable.ic_event)
                .setContentTitle(if (local) "NodeTern · 手机巡检" else "NodeTern · 巡检动态")
                .setContentText("${added.size-restored} 条告警 · $restored 条恢复，解锁后查看详情")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(action)
                .setAutoCancel(true)
                .build()
        ctx.getSystemService(NotificationManager::class.java)
            .notify(if (local) 1049 else notificationId, n)
        return "posted"
    }

    // No host data or SSH key is needed for background catch-up.
    fun poll(ctx: Context) {
        val pair = read(ctx).optJSONObject("pair") ?: return
        val base = pair.optString("base")
        if (base.isEmpty()) return
        val token = pair.optString("token")
        val url = URL(base + "/" + pair.getString("topic") + "/json?poll=1&since=all")
        val conn = url.openConnection() as HttpsURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            if (token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
            check(conn.responseCode == HttpURLConnection.HTTP_OK) { "补读失败，请核对服务与权限" }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    check(n > 0 && out.size() + n <= 2097152) { "补读数据超过 2 MiB" }
                    out.write(chunk, 0, n)
                }
            }
            val items =
                out.toString("UTF-8")
                    .lineSequence()
                    .filter { it.length in 1..8192 }
                    .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                    .filter {
                        it.optString("event") == "message" &&
                            it.optString("topic") == pair.getString("topic")
                    }
                    .map { it.optString("message") }
                    .toList()
                    .takeLast(500)
            accept(ctx, items, pair.getString("id"))
        } finally {
            conn.disconnect()
        }
    }
}

class InboxWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            if (applicationContext.needsUniversalPackage()) return@withContext Result.success()
            try {
                Inbox.poll(applicationContext)
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
        }
}

class MobilePushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        if (endpoint.temporary) return
        val keys = endpoint.pubKeySet ?: return
        val data =
            JSONObject().put("url", endpoint.url).put("public", keys.pubKey).put("auth", keys.auth)
        runCatching {
            Inbox.update(this) { s ->
                if (s.optString("instance") == instance)
                    s.put("endpoint", data).put("registration", "已取得推送端点")
            }
        }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (!message.decrypted || message.content.size > 3800) return
        runCatching {
            if (Inbox.read(this).optString("instance") == instance)
                Inbox.accept(this, listOf(String(message.content, Charsets.UTF_8)))
        }
    }

    private fun status(instance: String, value: String, clear: Boolean = false) {
        runCatching {
            Inbox.update(this) { s ->
                if (s.optString("instance") == instance) {
                    s.put("registration", value)
                    if (clear) s.remove("endpoint")
                }
            }
        }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) =
        status(instance, "注册未完成 · ${reason.name}", true)

    override fun onUnregistered(instance: String) = status(instance, "分发器已取消注册", true)

    override fun onTempUnavailable(instance: String) = status(instance, "分发器暂时不可用")
}
