package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject

internal const val SERVICE_PERIOD = 15L
internal const val SERVICE_GAP = SERVICE_PERIOD * 120 + 10

internal enum class MonitorMode { Notify, Silent, Pause }

internal data class ServiceAlarm(
    val recovery: Boolean, val at: Long, val since: Long, val firstAt: Long,
    val status: String, val delivery: String, val batch: String,
) {
    fun json() = obj(
        "recovery" to recovery, "at" to at, "since" to since, "firstAt" to firstAt,
        "status" to status, "delivery" to delivery, "batch" to batch,
    )

    companion object {
        fun read(o: JSONObject) = ServiceAlarm(
            o.getBoolean("recovery"), o.getLong("at"), o.getLong("since"), o.getLong("firstAt"),
            o.getString("status"), o.getString("delivery"), o.getString("batch"),
        )
    }
}

// Scheduled evidence belongs to this specific follow and connection. It is
// never assembled from foreground reads, cached measurements or tap counts.
internal data class ServiceWatch(
    val revision: String = newId(),
    val enabled: Boolean = false,
    val notify: Boolean = true,
    val startedAt: Long = 0,
    val checkedAt: Long = 0,
    val status: String = "",
    val pendingAt: Long = 0,
    val since: Long = 0,
    val requiresHealth: Boolean = false,
    val events: List<ServiceAlarm> = emptyList(),
) {
    fun configure(mode: MonitorMode, now: Long): ServiceWatch {
        require(mode != MonitorMode.Pause || enabled)
        val active = mode != MonitorMode.Pause
        val send = if (active) mode == MonitorMode.Notify else notify
        if (active == enabled && send == notify) return this
        return copy(
            revision = newId(), enabled = active, notify = send,
            startedAt = if (active && !enabled) now else startedAt,
            pendingAt = if (active && enabled) pendingAt else 0,
            requiresHealth = requiresHealth && (since > 0 || active && enabled),
        )
    }

    fun advance(row: ServiceFollow, source: ServiceSource?, at: Long, batch: String): ServiceWatch {
        if (!enabled || at <= 0 || at == checkedAt) return this
        val checked = copy(checkedAt = at, pendingAt = 0)
        fun unknown(message: String) = checked.copy(status = message, requiresHealth = since > 0 && requiresHealth)
        if (at < checkedAt || at < since) return unknown("本机时间待核对")
        if (source == null) return unknown("连接中断")
        if (source.partial) return unknown("列表不完整")
        if (!source.complete) return unknown(source.status)
        if (source.skew) return unknown("主机时间偏差")
        val item = source.items.find { it.id == row.id } ?: return unknown(
            if (row.kind == ServiceKind.Docker && source.items.any { it.name == row.name })
                "同名容器已更换" else "未再列出"
        )
        val (tone, label) = item.status(row.kind)
        val bad = tone == ServiceTone.Bad
        if (!bad) {
            if (tone != ServiceTone.Good) return unknown(label)
            when (row.kind) {
                ServiceKind.Docker -> if (item.health != "healthy" && requiresHealth)
                    return unknown("缺少健康检查结果")
                ServiceKind.Systemd -> if (item.sub !in setOf("running", "exited") ||
                        item.result.isNotEmpty() && item.result != "success")
                    return unknown("运行结果待核对")
            }
        }
        val open = since > 0
        val first = pendingAt.takeIf { it > 0 && at - it in 0..SERVICE_GAP } ?: 0L
        val next = checked.copy(
            status = label,
            requiresHealth = item.health == "unhealthy" || requiresHealth && (open || first > 0 && bad),
        )
        if (open == bad) return next
        if (first == 0L || at - first < 60) return next.copy(pendingAt = if (first > 0) first else at)
        val event = ServiceAlarm(
            open, at, if (open) since else at, first, label,
            if (notify) "pending" else "muted", if (notify) batch else "",
        )
        return next.copy(
            since = if (open) 0 else at,
            requiresHealth = !open && next.requiresHealth,
            events = (listOf(event) + events).take(12),
        )
    }

    fun json() = obj(
        "revision" to revision, "enabled" to enabled, "notify" to notify, "startedAt" to startedAt,
        "checkedAt" to checkedAt, "status" to status, "pendingAt" to pendingAt,
        "since" to since, "requiresHealth" to requiresHealth, "events" to JSONArray(events.map { it.json() }),
    )

    companion object {
        fun read(o: JSONObject) = ServiceWatch(
            o.getString("revision"), o.getBoolean("enabled"), o.getBoolean("notify"), o.getLong("startedAt"),
            o.getLong("checkedAt"), o.getString("status"), o.getLong("pendingAt"), o.getLong("since"),
            o.getBoolean("requiresHealth"), o.getJSONArray("events").mapObjects(ServiceAlarm::read),
        ).also {
            require(it.revision.isNotBlank() && it.events.size <= 12 && it.startedAt > 0 &&
                it.since >= 0 && it.pendingAt in 0..it.checkedAt)
        }
    }
}

internal val ServiceBook.activeWatches get() = rows.filter { it.watch?.enabled == true }
internal val ServiceBook.openWatches get() = rows.count { (it.watch?.since ?: 0) > 0 }

internal fun ServiceBook.mergeWatches(latest: ServiceBook): ServiceBook {
    val current = latest.rows.associateBy { it.uid }
    return ServiceBook(rows.map { row ->
        val actual = current[row.uid]?.takeIf {
            it.target == row.target && it.kind == row.kind && it.id == row.id
        }
        row.copy(watch = actual?.watch)
    })
}
