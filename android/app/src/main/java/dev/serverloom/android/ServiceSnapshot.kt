package dev.serverloom.android

import org.json.JSONObject
import kotlin.math.abs

internal enum class ServiceKind(val key: String, val title: String) {
    Docker("docker", "Docker"), Systemd("systemd", "systemd")
}

internal enum class ServiceTone { Bad, Caution, Good, Idle }

internal data class ServiceItem(
    val id: String, val name: String, val state: String,
    val health: String = "", val exit: Int? = null, val age: String = "",
    val sub: String = "", val load: String = "", val result: String = "",
    val restarts: Int? = null, val changedAt: Long = 0,
) {
    companion object {
        fun read(o: JSONObject) = ServiceItem(
            o.getString("id"), o.getString("name"), o.getString("state"),
            o.optString("health"), if (o.isNull("exit")) null else o.getInt("exit"), o.optString("age"),
            o.optString("sub"), o.optString("load"), o.optString("result"),
            if (o.isNull("restarts")) null else o.getInt("restarts"), o.optLong("changedAt"),
        )
    }

    fun status(kind: ServiceKind): Pair<ServiceTone, String> {
        if (kind == ServiceKind.Docker) return when (state) {
            "dead" -> ServiceTone.Bad to "已失效"
            "restarting" -> ServiceTone.Bad to "重启中"
            "exited" -> when (exit) {
                0 -> ServiceTone.Idle to "已正常退出"
                null -> ServiceTone.Caution to "已退出"
                else -> ServiceTone.Bad to "异常退出"
            }
            "paused" -> ServiceTone.Caution to "已暂停"
            "removing" -> ServiceTone.Caution to "移除中"
            "created" -> ServiceTone.Idle to "尚未启动"
            "running" -> when (health) {
                "unhealthy" -> ServiceTone.Bad to "健康检查失败"
                "starting" -> ServiceTone.Caution to "健康检查中"
                "healthy" -> ServiceTone.Good to "运行正常"
                else -> ServiceTone.Good to "运行中"
            }
            else -> ServiceTone.Caution to "状态未知"
        }
        return when {
            sub == "auto-restart" || sub == "auto-restart-queued" -> ServiceTone.Bad to "自动重启中"
            state == "failed" -> ServiceTone.Bad to "运行失败"
            load == "error" || load == "bad-setting" -> ServiceTone.Bad to "加载失败"
            load == "masked" -> ServiceTone.Idle to "已屏蔽"
            load != "loaded" -> ServiceTone.Caution to if (load == "not-found") "未找到单元" else "加载待核对"
            state == "inactive" && result.isNotEmpty() && result != "success" -> ServiceTone.Bad to "上次运行失败"
            state == "inactive" -> ServiceTone.Idle to "未运行"
            state == "active" -> ServiceTone.Good to if (sub == "exited") "已执行" else "运行中"
            else -> ServiceTone.Caution to when (state) {
                "activating" -> "启动中"
                "deactivating" -> "停止中"
                "reloading" -> "重载中"
                "refreshing" -> "刷新中"
                "maintenance" -> "维护中"
                else -> "状态待核对"
            }
        }
    }

    fun detail(kind: ServiceKind) = buildList {
        if (kind == ServiceKind.Docker) {
            if (exit != null) add("退出码 $exit")
            if (age.isNotEmpty()) add(if (state == "running") "已运行约 $age" else "约 ${age}前")
            if (state == "running" && health.isEmpty()) add("无健康检查结果")
        } else {
            add(if (state == sub) state else "$state / $sub")
            if (result.isNotEmpty() && result != "success") add(result)
            if (restarts != null && restarts > 0) add("自动重启 $restarts 次")
        }
    }.joinToString(" · ")

    fun difference(kind: ServiceKind, old: ServiceItem?): String {
        if (old == null) return "新出现"
        if (state != old.state || sub != old.sub || health != old.health || exit != old.exit ||
            load != old.load || result != old.result) {
            val before = old.status(kind).second
            val after = status(kind).second
            return if (before != after) "$before → $after" else "状态详情有变化"
        }
        if (name != old.name) return "原名 " + old.name
        if (restarts != null && old.restarts != null && restarts != old.restarts)
            return "重启计数 ${old.restarts} → $restarts"
        if (changedAt > 0 && old.changedAt > 0 && changedAt != old.changedAt) return "状态变更时间已更新"
        return ""
    }
}

internal data class ServiceSource(
    val state: String,
    val items: List<ServiceItem> = emptyList(),
    val partial: Boolean = false,
    val skew: Boolean = false,
) {
    val complete get() = state == "ok" && !partial
    val status get() = when (state) {
        "ok" -> "${items.size} 项" + if (partial) " · 不完整" else ""
        "absent" -> "未找到命令"
        "denied" -> "权限不足"
        "unavailable" -> "服务不可用"
        "unsupported" -> "版本不支持"
        "timeout" -> "查询超时"
        "oversize" -> "结果过大"
        "invalid" -> "结果无法识别"
        else -> "查询失败"
    }
    fun hint(kind: ServiceKind): String {
        val docker = kind == ServiceKind.Docker
        return when (state) {
            "ok" -> listOfNotNull(
                if (partial) "${kind.title} 列表不完整，最多显示 512 项，本次不比较变化。" else null,
                if (skew) "${kind.title} 的主机时间偏差超过 2 分钟，已停用告警时间对照。" else null,
            ).joinToString(" ")
            "absent" -> if (docker) "未找到 Docker CLI，请核对是否已安装。" else "未找到 systemctl，请核对主机是否使用 systemd。"
            "denied" -> "当前 SSH 账户无权读取 ${kind.title}，请向管理员核对权限。"
            "unavailable" -> if (docker) "无法连接本机 Docker 套接字，请核对守护进程状态。" else "无法连接本机 systemd，请核对系统管理器状态。"
            else -> "${kind.title} $status，请稍后重试。"
        }
    }

    companion object {
        fun read(o: JSONObject): ServiceSource {
            val state = o.getString("state")
            if (state != "ok") return ServiceSource(state)
            val data = o.getJSONArray("items")
            require(data.length() <= 512)
            val items = data.mapObjects { ServiceItem.read(it) }
            require(items.distinctBy { it.id }.size == items.size)
            return ServiceSource(state, items, o.optBoolean("partial"), o.optBoolean("skew"))
        }
    }
}

internal data class ServiceReading(val at: Long, val sources: Map<ServiceKind, ServiceSource>) {
    fun stale(now: Long) = now - at !in -5L..90L
    companion object {
        fun read(raw: String): ServiceReading {
            val data = JSONObject(raw)
            return ServiceReading(data.getLong("at"), ServiceKind.entries.associateWith {
                ServiceSource.read(data.getJSONObject(it.key))
            })
        }
    }
}

internal data class ServiceRow(
    val kind: ServiceKind, val item: ServiceItem, val tone: ServiceTone, val status: String,
    val change: String = "", val gone: Boolean = false, val near: Boolean = false, val skew: Boolean = false,
) {
    fun note(at: Long): String {
        require(!gone)
        val extra = when {
            item.exit != null -> " · 退出码 ${item.exit}"
            item.result.isNotEmpty() && item.result != "success" -> " · ${item.result}"
            else -> ""
        }
        return "${at.moment(true)} 查询 ${kind.title} · ${item.name} · $status$extra"
    }
}

internal data class ServiceComparison(val rows: List<ServiceRow>, val compared: List<ServiceKind>)

// Compare only consecutive complete lists from this open view. A command that
// failed, timed out or returned a partial result cannot establish disappearance.
internal fun compareServices(reading: ServiceReading?, prior: ServiceReading?, incidentAt: Long): ServiceComparison {
    val rows = mutableListOf<ServiceRow>()
    val compared = mutableListOf<ServiceKind>()
    if (reading != null) for ((kind, source) in reading.sources) {
        if (source.state != "ok") continue
        val previous = prior?.sources?.get(kind)
        val comparable = source.complete && previous?.complete == true && reading.at - prior.at in 0L..300L
        if (comparable) compared.add(kind)
        val old = if (comparable) previous!!.items.associateBy { it.id }.toMutableMap() else mutableMapOf()
        val ids = source.items.mapTo(mutableSetOf()) { it.id }
        val replaced = if (kind == ServiceKind.Docker)
            old.values.filter { it.id !in ids }.groupBy { it.name }.mapValues { it.value.singleOrNull() }.toMutableMap()
            else mutableMapOf()
        for (item in source.items) {
            val last = old.remove(item.id)
            val same = if (last == null) replaced.remove(item.name) else null
            if (same != null) old.remove(same.id)
            val (tone, label) = item.status(kind)
            val change = when {
                !comparable -> ""
                same != null -> "同名容器已更换"
                else -> item.difference(kind, last)
            }
            val near = !source.skew && incidentAt > 0 && item.changedAt > 0 && abs(item.changedAt - incidentAt) <= 600
            rows.add(ServiceRow(kind, item, tone, label, change, near = near, skew = source.skew))
        }
        for (item in old.values) rows.add(ServiceRow(kind, item, ServiceTone.Idle, "未再列出",
            "上次为" + item.status(kind).second, gone = true))
    }
    rows.sortWith(compareByDescending<ServiceRow> { it.tone == ServiceTone.Bad }.thenByDescending { it.near }
        .thenByDescending { it.change.isNotEmpty() }.thenBy { it.tone }.thenBy { it.item.name })
    return ServiceComparison(rows, compared)
}
