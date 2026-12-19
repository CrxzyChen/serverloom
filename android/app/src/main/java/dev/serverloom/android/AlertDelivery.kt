package dev.serverloom.android

import android.app.NotificationManager
import android.content.Context
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal fun notificationsAllowed(ctx: Context): Boolean {
    val manager = ctx.getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(ALERT_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

internal val deliveryDescriptions = mapOf(
    "posted" to "已提交系统",
    "muted" to "本机已静音",
    "blocked" to "系统通知或告警类别已关闭",
    "duplicate" to "另一来源已提醒，保留本条记录",
    "failed" to "通知提交失败",
    "pending" to "通知提交结果未知",
)

private const val MATCH_SECONDS = 120L

// Keep only short-lived, opaque match keys in the independent delivery log.
// The inbox worker does not need permission to read patrols or SSH identities.
private fun signature(vararg values: Any?): String =
    MessageDigest.getInstance("SHA-256")
        .digest(JSONArray(values.toList()).toString().toByteArray()).b64()

internal class RecentNotices(state: JSONObject?, private val now: Long) {
    private val entries = state?.optJSONArray("recent").mapObjects { it }
        .filter { it.optLong("posted") in (now - MATCH_SECONDS)..now }
        .toMutableList()

    fun json() = obj("recent" to JSONArray(entries.takeLast(200)))

    private fun identity(e: Incident) = signature(e.hostId, e.revision, e.rule, e.source)

    private fun transition(e: Incident) = signature(e.recovery, e.value, e.high, e.clear)

    // A recovery between two alerts always starts a different incident. A
    // matching pair consumes its receipt once. Same-source events remain separate.
    fun consumeOther(e: Incident): Boolean {
        val id = identity(e)
        val last = entries.lastOrNull { it.optString("id") == id } ?: return false
        if (last.optBoolean("matched") || last.optBoolean("local") == e.plan.isNotEmpty() ||
            last.optString("transition") != transition(e) ||
            e.at !in (now - MATCH_SECONDS)..(now + 5) ||
            last.optLong("at") !in (e.at - MATCH_SECONDS)..(e.at + MATCH_SECONDS)) return false
        last.put("matched", true)
        return true
    }

    fun posted(e: Incident) {
        entries += obj(
            "id" to identity(e), "transition" to transition(e), "posted" to now,
            "at" to e.at, "local" to e.plan.isNotEmpty(),
        )
    }
}

internal object AlertDelivery {
    // Both sources commit their events before this call. Neither takes the
    // other's lock. If the short-lived receipt cache is lost, prefer a repeat
    // over concealing an incident. Never retry an ambiguous notification.
    @Synchronized
    fun submit(ctx: Context, events: List<Incident>): Map<String, Incident> {
        if (events.isEmpty()) return emptyMap()
        val now = nowSeconds()
        val vault = Vault(ctx.applicationContext, "alert-receipts")
        val recent = RecentNotices(runCatching { vault.load() }.getOrNull(), now)
        val (duplicates, pending) = events.partition { recent.consumeOther(it) }
        val status = when {
            pending.isEmpty() -> "duplicate"
            else -> runCatching { Inbox.notify(ctx, pending) }.getOrDefault("failed")
        }
        if (status == "posted") pending.asReversed().forEach { recent.posted(it) }
        runCatching { vault.save(recent.json()) }
        return (duplicates.map { it.copy(delivery = "duplicate", batch = "", deliveryAt = now) } +
            pending.map { it.copy(delivery = status, deliveryAt = now) }).associateBy { it.key }
    }
}
