package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

internal const val SERVICE_VAULT = "service-follows"

internal data class ServiceChange(val at: Long, val text: String) {
    fun nearby(target: Binding, events: List<Incident>) = events.filter {
        !it.recovery && it.hostId == target.id && it.revision == target.revision && abs(it.at - at) <= 600
    }.sortedBy { abs(it.at - at) }
}

// Keep only inspected status fields. A label is never a Docker identity.
internal data class ServiceFollow(
    val target: Binding, val kind: ServiceKind, val id: String, val name: String,
    val uid: String = newId(), val at: Long = 0, val status: String = "",
    val tone: ServiceTone = ServiceTone.Caution, val last: ServiceItem? = null,
    val history: List<ServiceChange> = emptyList(),
    val watch: ServiceWatch? = null,
) {
    fun observe(reading: ServiceReading, continuous: Boolean): ServiceFollow {
        val source = reading.sources[kind]
        val now = reading.at
        fun changes(text: String) = (listOf(ServiceChange(now, text)) + history).take(12)
        if (source == null || !source.complete) {
            val label = if (source?.partial == true) "列表不完整" else source?.status ?: "查询失败"
            return copy(at = now, status = label, tone = ServiceTone.Caution, last = null)
        }
        val item = source.items.find { it.id == id }?.copy(age = "")
        if (item == null) {
            val replaced = kind == ServiceKind.Docker && source.items.count { it.name == name } == 1
            val label = if (replaced) "同名容器已更换" else "未再列出"
            return copy(at = now, status = label, tone = ServiceTone.Caution, last = null,
                history = if (status == label) history else changes(label))
        }
        val (nextTone, label) = item.status(kind)
        val details = buildList {
            if (at == 0L) add("开始关注 · $label")
            else if (last == null || !continuous || now - at !in 0L..300L) {
                if (last == null || status != label || last.restarts != item.restarts || name != item.name)
                    add("重新观察 · $label")
            } else {
                if (status != label) {
                    val recovered = tone == ServiceTone.Bad && nextTone == ServiceTone.Good &&
                        (kind != ServiceKind.Docker || item.health == "healthy")
                    add((if (recovered) "观察到恢复 · " else "") + "$status → $label")
                }
                if (last.restarts != null && item.restarts != null && last.restarts != item.restarts)
                    add("重启计数 ${last.restarts} → ${item.restarts}")
                if (item.name != name) add("原名 $name")
                if (isEmpty() && (last.exit != item.exit || last.result != item.result || last.sub != item.sub ||
                        (last.changedAt > 0 && item.changedAt > 0 && last.changedAt != item.changedAt)))
                    add("状态详情有变化 · $label")
            }
        }
        return copy(name = item.name, at = now, tone = nextTone, status = label, last = item,
            history = if (details.isEmpty()) history else changes(details.joinToString(" · ")))
    }

    fun json() = obj(
        "host" to target.id, "revision" to target.revision, "kind" to kind.key, "uid" to uid,
        "name" to name, "id" to id, "at" to at, "status" to status, "tone" to tone.name,
        "last" to last?.let {
            obj("id" to id, "name" to name, "state" to it.state, "health" to it.health,
                "exit" to it.exit, "sub" to it.sub, "load" to it.load, "result" to it.result,
                "restarts" to it.restarts, "changedAt" to it.changedAt)
        },
        "history" to JSONArray(history.map { obj("at" to it.at, "text" to it.text) }),
        "watch" to watch?.json(),
    )

    companion object {
        fun read(o: JSONObject): ServiceFollow {
            val value = ServiceFollow(
                Binding(o.getString("host"), o.getString("revision")),
                ServiceKind.entries.single { it.key == o.getString("kind") },
                o.getString("id"), o.getString("name"), o.getString("uid"),
                o.getLong("at"), o.getString("status"), ServiceTone.valueOf(o.getString("tone")),
                if (o.isNull("last")) null else ServiceItem.read(o.getJSONObject("last")),
                o.getJSONArray("history").mapObjects { ServiceChange(it.getLong("at"), it.getString("text")) },
                o.optJSONObject("watch")?.let(ServiceWatch::read),
            )
            require(value.uid.isNotBlank() && value.name.isNotBlank() && value.id.isNotBlank() &&
                value.at > 0 && value.history.size <= 12 && (value.last == null || value.last.id == value.id))
            return value
        }
    }
}

internal data class ServiceBook(val rows: List<ServiceFollow> = emptyList()) {
    fun current(hosts: List<Host>) = ServiceBook(rows.filter { it.target.find(hosts) != null })

    fun add(target: Binding, kind: ServiceKind, id: String, reading: ServiceReading, now: Long): ServiceBook {
        val source = reading.sources[kind]
        require(!reading.stale(now) && source != null && source.complete)
        val entry = source.items.single { it.id == id }
        require(rows.none { it.target == target && it.kind == kind && it.id == id })
        require(rows.size < 256 && rows.count { it.target == target } < 32)
        return ServiceBook(rows + ServiceFollow(target, kind, id, entry.name).observe(reading, false))
    }

    fun remove(entry: ServiceFollow): ServiceBook {
        require(rows.any { it.uid == entry.uid && it.target == entry.target })
        return ServiceBook(rows.filterNot { it.uid == entry.uid })
    }

    fun update(target: Binding, reading: ServiceReading, previous: Long?) = ServiceBook(rows.map {
        if (it.target == target) it.observe(reading, previous == it.at) else it
    })

    fun json() = obj("schema" to 1, "rows" to JSONArray(rows.map { it.json() }))

    companion object {
        fun read(o: JSONObject?): ServiceBook {
            if (o == null) return ServiceBook()
            require(o.getInt("schema") == 1)
            val data = o.getJSONArray("rows")
            require(data.length() <= 256)
            val rows = data.mapObjects(ServiceFollow::read)
            require(rows.groupingBy { it.target }.eachCount().values.all { it <= 32 } &&
                rows.distinctBy { it.uid }.size == rows.size &&
                rows.distinctBy { Triple(it.target, it.kind, it.id) }.size == rows.size)
            return ServiceBook(rows)
        }
    }
}

internal enum class FollowGroup(val label: String) { Bad("异常"), Review("待核对"), Other("") }

internal data class FollowState(val entry: ServiceFollow, val host: Host, val live: Boolean, val failed: Boolean) {
    val label get() = when {
        failed -> "查询中断"
        !live -> "待刷新"
        else -> entry.status
    }
    val group get() = when {
        !live || entry.tone == ServiceTone.Caution || entry.last == null -> FollowGroup.Review
        entry.tone == ServiceTone.Bad -> FollowGroup.Bad
        else -> FollowGroup.Other
    }
}

internal fun ServiceBook.overview(
    hosts: List<Host>, live: Map<Binding, Long>, now: Long, group: String?, search: String,
): List<FollowState> {
    val index = hosts.associateBy { it.binding() }
    val word = search.trim()
    return rows.mapNotNull { entry ->
        val host = index[entry.target] ?: return@mapNotNull null
        if (group != null && host.group != group) return@mapNotNull null
        if (word.isNotEmpty() && listOf(host.name, host.host, entry.kind.title, entry.id, entry.name)
                .none { it.contains(word, ignoreCase = true) }) return@mapNotNull null
        val read = live[entry.target]
        FollowState(entry, host, read == entry.at && now - entry.at in -5L..90L, read == -1L)
    }.sortedWith(compareBy({ (it.entry.watch?.since ?: 0L) == 0L }, { it.group }, { it.host.name }, { it.entry.name }))
}
