package dev.serverloom.android

import org.json.JSONObject

internal const val SERVICE_LATE = 1_200L
internal val quietMinutes = listOf(30, 60, 120, 480, 1440)
internal val serviceStages = linkedMapOf(
    "new" to "待处理", "acknowledged" to "已知晓", "working" to "处理中", "review" to "等待复查",
)
internal val healthNames = linkedMapOf(
    "healthy" to "正常", "alert" to "已告警", "pending" to "待确认", "late" to "检查延迟",
    "lost" to "失联", "uncertain" to "读数待核对", "paused" to "已暂停",
)
internal val pointNames = mapOf(
    "g" to "正常", "b" to "异常读数", "w" to "状态待核对", "e" to "失联",
    "u" to "无有效读数", "p" to "暂停监控", "s" to "开始监控", "gap" to "检查中断", "empty" to "无记录",
)

internal data class ServiceGap(
    val from: Long, val at: Long, val end: Long, val delivery: String, val batch: String,
) {
    fun json() = obj("from" to from, "at" to at, "end" to end, "delivery" to delivery, "batch" to batch)
    companion object {
        fun read(o: JSONObject) = ServiceGap(
            o.getLong("from"), o.getLong("at"), o.getLong("end"), o.getString("delivery"), o.getString("batch"),
        ).also { require(it.from > 0 && it.at > it.from && it.end >= 0 &&
            it.delivery in listOf("history", "pending", "muted", "maintenance", "posted", "blocked", "failed")) }
    }
}

// The encrypted series holds only seconds and a one-letter state. Bound both
// time and length even when the user toggles a watch many times in one day.
internal data class WatchHealth(
    val state: String, val validAt: Long, val trace: String, val gap: ServiceGap?, val before: Long,
) {
    fun json() = obj("state" to state, "validAt" to validAt, "trace" to trace, "gap" to gap?.json(), "before" to before)
    companion object {
        private val point = Regex("[0-9]{1,16}[spgbwue]")
        fun read(o: JSONObject) = WatchHealth(
            o.getString("state"), o.getLong("validAt"), o.getString("trace"), o.optJSONObject("gap")?.let(ServiceGap::read),
            o.optLong("before"),
        ).also { h ->
            require(h.validAt >= 0 && h.before >= 0 && h.state.length == 1 && h.state in "spgbwue" && h.trace.length <= 16128)
            val points = h.trace.split(',')
            require(points.size <= 896 && points.all(point::matches))
        }
    }
}

private val previousGood = setOf("运行正常", "运行中", "已执行")
private val previousBad = setOf("健康检查失败", "已失效", "重启中", "异常退出", "运行失败", "自动重启中", "加载失败", "上次运行失败")
private val ServiceWatch.stateCode get() = health?.state ?: when (status) {
    in previousGood -> "g"
    in previousBad -> "b"
    else -> "u"
}
internal val ServiceWatch.validAt get() = health?.validAt ?: if (stateCode in listOf("g","b")) checkedAt else 0L
internal val ServiceWatch.anchor get() = maxOf(startedAt, validAt)
internal val ServiceWatch.activeIncident get() = events.find { !it.recovery && it.at == since && since > 0 }
internal fun ServiceWatch.interrupted(now: Long) = enabled && now - anchor > SERVICE_GAP
internal fun ServiceWatch.maintenance(now: Long) = now >= quietFrom && now < quietUntil
internal fun ServiceWatch.disposition(now: Long) = when {
    !notify -> "muted"
    maintenance(now) -> "maintenance"
    else -> "pending"
}
internal fun ServiceWatch.matchesBatch(batch: String) = batch.isNotEmpty() &&
    (health?.gap?.batch == batch || events.any { it.batch == batch })

internal fun ServiceWatch.category(now: Long): String {
    if (!enabled) return "paused"
    if (now - maxOf(checkedAt, startedAt) !in -5L..SERVICE_LATE) return "late"
    if (checkedAt == 0L || checkedAt < startedAt) return "pending"
    return when (stateCode) {
        "e" -> "lost"
        "u", "w" -> "uncertain"
        else -> if (since > 0) "alert" else if (stateCode == "g" && pendingAt == 0L) "healthy" else "pending"
    }
}

internal fun ServiceWatch.inHealthFilter(filter: String, now: Long) = when (filter) {
    "interrupted" -> interrupted(now)
    "quiet" -> enabled && maintenance(now)
    else -> category(now) == filter
}

internal fun ServiceBook.healthCounts(now: Long): Map<String, Int> {
    val counts = (healthNames.keys + listOf("interrupted", "quiet")).associateWith { 0 }.toMutableMap()
    for (row in rows) {
        val watch = row.watch ?: continue
        val key = watch.category(now)
        counts[key] = counts.getValue(key) + 1
        if (watch.interrupted(now)) counts["interrupted"] = counts.getValue("interrupted") + 1
        if (watch.enabled && watch.maintenance(now)) counts["quiet"] = counts.getValue("quiet") + 1
    }
    return counts
}

internal fun ServiceWatch.record(state: String, at: Long, batch: String = ""): WatchHealth {
    val valid = state == "g" || state == "b" || state == "w"
    val lifecycle = state == "p" || state == "s"
    val trace = health?.trace?.split(',').orEmpty().filter { it.dropLast(1).toLong() <= at }
    // Keep just the last observation boundary before the rolling series.
    var before = health?.before ?: if (enabled) anchor else 0L
    var first = 0
    while (first < trace.size && (trace.size - first >= 896 || trace[first].dropLast(1).toLong() < at - 604800L)) {
        val point = trace[first++]
        if (point.last() !in "ue") before = if (point.last() == 'p') 0L else point.dropLast(1).toLong()
    }
    val series = (trace.drop(first) + "$at$state").joinToString(",")
    val old = health?.gap
    val gap = when {
        old?.end == 0L -> if (valid || lifecycle) old.copy(end = at) else old
        !lifecycle && at - anchor > SERVICE_GAP -> {
            val how = if (valid) "history" else disposition(at)
            ServiceGap(anchor, at, if (valid) at else 0L, how, if (how == "pending") batch else "")
        }
        else -> old
    }
    return WatchHealth(state, if (valid) at else validAt, series, gap, if (before <= at) before else 0L)
}

internal data class WatchPoint(val at: Long, val code: String)
internal data class WatchBin(val from: Long, val to: Long) {
    val points = mutableListOf<WatchPoint>()
    val gaps = mutableListOf<Pair<Long,Long>>()
    var code = "empty"
        private set
    fun mark(value: String) {
        if (priority.indexOf(value) > priority.indexOf(code)) code = value
    }
    companion object {
        private val priority = listOf("empty","s","p","g","w","u","e","gap","b")
    }
}

internal fun ServiceWatch.timeline(now: Long, days: Int): List<WatchBin> {
    val count = if (days == 7) 28 else 24
    val width = if (days == 7) 21600L else 3600L
    val start = now - count * width
    val bins = List(count) { WatchBin(start + it * width, start + (it + 1) * width) }
    val points = health?.trace?.split(',').orEmpty().map { WatchPoint(it.dropLast(1).toLong(), it.takeLast(1)) }
    val first = health?.before ?: if (enabled) anchor else 0L
    var since = if (points.isEmpty() || first < points.first().at) first else 0L
    fun gap(to: Long) {
        if (since == 0L || to - since <= SERVICE_GAP) return
        val from = since + SERVICE_GAP
        for (bin in bins) if (bin.from < to && bin.to > from) {
            bin.gaps.add(maxOf(from, bin.from) to minOf(to, bin.to))
            bin.mark("gap")
        }
    }
    for (p in points) {
        if (p.at > now) continue
        if (p.code != "u" && p.code != "e") {
            if (p.code != "s") gap(p.at)
            since = if (p.code == "p") 0L else p.at
        }
        if (p.at < start) continue
        val bin = bins[minOf(count - 1, ((p.at - start) / width).toInt())]
        bin.points.add(p)
        bin.mark(p.code)
    }
    if (enabled) {
        if (since == 0L && anchor <= now) since = anchor
        gap(now)
    }
    return bins
}
