package dev.serverloom.android

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun obj(vararg fields: Pair<String, Any?>): JSONObject =
    JSONObject().apply { fields.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }

internal data class Binding(val id: String, val revision: String) {
    fun find(hosts: List<Host>) = hosts.find { it.id == id && it.revision == revision }
}

internal fun Host.binding() = Binding(id, revision)

internal fun nowSeconds() = System.currentTimeMillis() / 1000

internal fun newId() = UUID.randomUUID().toString()

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else List(length()) { getString(it) }

internal inline fun <T> JSONArray?.mapObjects(read: (JSONObject) -> T): List<T> =
    if (this == null) emptyList() else List(length()) { read(getJSONObject(it)) }

internal fun JSONObject.number(name: String) =
    if (isNull(name)) null else optDouble(name).takeIf(Double::isFinite)

internal fun Long.moment(full: Boolean = false): String =
    if (this <= 0L || this > 8640000000000L) "—"
    else
        SimpleDateFormat(if (full) "MM-dd HH:mm:ss" else "HH:mm:ss", Locale.CHINA)
            .format(Date(this * 1000))

internal fun amount(n: Double): String =
    if (n > 0.0 && n < .01) "<0.01"
    else String.format(Locale.US, "%.2f", n).trimEnd('0').trimEnd('.')

internal fun Long.sizeLabel(): String =
    when {
        this < 1024 -> "$this B"
        this < 1L.shl(20) -> amount(this / 1024.0) + " KiB"
        this < 1L.shl(30) -> amount(this / 1048576.0) + " MiB"
        else -> amount(this / 1073741824.0) + " GiB"
    }

internal data class Host(
    val id: String = newId(),
    val name: String = "",
    val host: String = "",
    val port: Int = 22,
    val user: String = "",
    val group: String = "",
    val pins: List<String> = emptyList(),
    val keyBox: String = "",
    val notes: String = "",
    val encrypted: Boolean = false,
    val revision: String = newId(),
    val hostBlobs: List<String> = emptyList(),
) {
    val address
        get() =
            (if (user.isEmpty()) "" else "$user@") +
                (if (host.contains(':')) "[$host]" else host) +
                (if (port != 22) ":$port" else "")

    val endpoint
        get() =
            listOf(host.lowercase(Locale.ROOT).removeSurrounding("[", "]"), port.toString(), user)

    fun conflictsWith(other: Host): Boolean =
        id != other.id &&
            host.equals(other.host, true) &&
            port == other.port &&
            pins.isNotEmpty() &&
            other.pins.isNotEmpty() &&
            pins.none { it in other.pins }

    fun sameAccess(other: Host) =
        endpoint == other.endpoint &&
            pins.toSet() == other.pins.toSet() &&
            keyBox == other.keyBox &&
            encrypted == other.encrypted

    val missing
        get() =
            when {
                user.isBlank() -> "待设置 SSH 用户"
                pins.isEmpty() -> "待核验主机指纹"
                keyBox.isBlank() -> "待绑定手机私钥"
                else -> null
            }

    fun target() =
        JSONObject()
            .put("name", name)
            .put("host", host)
            .put("port", port)
            .put("user", user)
            .put("group", group)
            .put("pins", JSONArray(pins))
            .put("hostBlobs", JSONArray(hostBlobs))

    fun json() =
        target()
            .put("id", id)
            .put("revision", revision)
            .put("keyBox", keyBox)
            .put("notes", notes)
            .put("encrypted", encrypted)

    companion object {
        fun read(o: JSONObject) =
            Host(
                o.optString("id", newId()),
                o.getString("name"),
                o.getString("host"),
                o.getInt("port"),
                o.optString("user"),
                o.optString("group"),
                o.optJSONArray("pins").strings(),
                o.optString("keyBox"),
                o.optString("notes"),
                o.optBoolean("encrypted"),
                o.optString("revision", newId()),
                o.optJSONArray("hostBlobs").strings(),
            )
    }
}

internal data class Metric(val id: String, val label: String, val high: Double, val clear: Double) {
    val rate
        get() = id == "rx" || id == "tx"

    val unit
        get() = if (rate) " Mbps" else "%"

    fun display(value: Double?) =
        if (value == null) "—"
        else {
            val text = amount(value)
            val rounded = text.toDoubleOrNull()
            when {
                rounded == high && value < high -> "<$text$unit"
                rounded == clear && value > clear -> ">$text$unit"
                else -> "$text$unit"
            }
        }

    fun validate() =
        high.isFinite() &&
            clear.isFinite() &&
            high > 0.0 &&
            high <= (if (rate) 10000000.0 else 100.0) &&
            clear >= 0 &&
            clear < high
}

internal val defaults =
    listOf(
        Metric("cpu", "CPU", 90.0, 80.0),
        Metric("memory", "内存", 90.0, 80.0),
        Metric("disk", "磁盘", 90.0, 85.0),
        Metric("rx", "入站", 100.0, 80.0),
        Metric("tx", "出站", 100.0, 80.0),
    )

internal data class Inventory(
    val hosts: List<Host> = emptyList(),
    val metrics: List<Metric> = defaults,
) {
    fun json() =
        JSONObject()
            .put("schema", 2)
            .put("hosts", JSONArray(hosts.map(Host::json)))
            .put(
                "limits",
                JSONObject().also { limits ->
                    metrics.forEach {
                        limits.put(it.id, JSONArray(listOf(it.high, it.clear)))
                    }
                },
            )

    companion object {
        fun read(o: JSONObject): Inventory {
            require(o.optInt("schema") in 1..2) { "台账版本不兼容，请先升级软件" }
            val hosts = o.getJSONArray("hosts").mapObjects(Host::read)
            require(
                hosts.size <= 500 &&
                    hosts.map { it.id }.distinct().size == hosts.size &&
                    hosts.distinctBy { it.endpoint }.size == hosts.size
            )
            return Inventory(
                hosts,
                defaults.map { m ->
                    val a = o.optJSONObject("limits")?.optJSONArray(m.id)
                    if (a == null) m
                    else
                        m.copy(high = a.getDouble(0), clear = a.getDouble(1)).also {
                            require(it.validate())
                        }
                },
            )
        }
    }
}

internal data class Status(
    val state: String,
    val detail: String,
    val at: Long = nowSeconds(),
    val sample: Long = 0,
    val interval: Long = 0,
    val readings: Map<String, Double> = emptyMap(),
    val devices: Map<String, String> = emptyMap(),
    val mounts: List<String> = emptyList(),
    val interfaces: List<String> = emptyList(),
    val version: String = "",
    val history: Boolean = false,
    val partial: List<String> = emptyList(),
    val cached: Boolean = false,
    val values: Map<String, Map<String, Double>> = emptyMap(),
    val checks: Map<String, HealthObservation> = emptyMap(),
    val checkedAt: Long = at,
) {
    fun expired(now: Long) =
        cached ||
            now < at - 5 ||
            now - at > 300 ||
            (state == "ok" && sample > 0 && now - sample > maxOf(30, 3 * interval))

    fun over(metrics: List<Metric>) = metrics.filter { (readings[it.id] ?: -1.0) >= it.high }

    fun label(metrics: List<Metric>, now: Long): String =
        when {
            cached && state == "ok" -> "上次读数"
            !cached && expired(now) -> "结果已过时"
            state != "ok" ->
                when (state) {
                    "empty" -> "暂无采样"
                    "stale" -> "采样过期"
                    "clock" -> "时钟待核对"
                    "failed" -> "查询失败"
                    "timeout" -> "查询超时"
                    "cancelled" -> "已取消"
                    "absent" -> "未安装"
                    "fault" -> "采集异常"
                    "unconfigured" -> "待配置"
                    "incompatible" -> "不兼容"
                    else -> "状态不完整"
                }
            over(metrics).isNotEmpty() -> over(metrics).first().label + "超限"
            readings.size < 5 || partial.isNotEmpty() -> "数据不全"
            else -> "正常"
        }

    companion object {
        fun read(o: JSONObject): Status {
            val metrics = o.optJSONObject("readings")
            val devices = o.optJSONObject("devices")
            return Status(
                o.getString("state"),
                o.getString("detail"),
                o.getLong("at"),
                o.optLong("sample"),
                o.optLong("interval"),
                defaults.mapNotNull { m -> metrics?.number(m.id)?.let { m.id to it } }.toMap(),
                defaults
                    .mapNotNull { m ->
                        devices?.optString(m.id)?.takeIf { it.isNotBlank() }?.let { m.id to it }
                    }
                    .toMap(),
                o.optJSONArray("mounts").strings(),
                o.optJSONArray("interfaces").strings(),
                o.optString("version"),
                o.optBoolean("history"),
                o.optJSONArray("partial").strings(),
                values =
                    defaults
                        .mapNotNull { m ->
                            val units =
                                o.optJSONObject("values")?.optJSONObject(m.id)
                                    ?: return@mapNotNull null
                            m.id to
                                units
                                    .keys()
                                    .asSequence()
                                    .mapNotNull { key -> units.number(key)?.let { key to it } }
                                    .toMap()
                        }
                        .toMap(),
                checks =
                    listOf("query", "system", "network", "storage", "stale")
                        .mapNotNull { key ->
                            val check =
                                o.optJSONObject("checks")?.optJSONObject(key)
                                    ?: return@mapNotNull null
                            key to
                                HealthObservation(
                                    check.getBoolean("failed"),
                                    check.getLong("stamp"),
                                )
                        }
                        .toMap(),
            )
        }
    }
}

// Offline rows never contribute to the live anomaly count. A revised host
// cannot inherit the previous connection's last measurements.
internal fun encodeSnapshots(hosts: List<Host>, rows: Map<String, Status>): JSONObject {
    val stored = JSONObject()
    for (h in hosts) {
        val s = rows[h.id]?.takeIf { it.readings.isNotEmpty() } ?: continue
        stored.put(
            h.id,
            JSONObject()
                .put("revision", h.revision)
                .put("state", "ok")
                .put("detail", "上次读数")
                .put("at", s.at)
                .put("sample", s.sample)
                .put("interval", s.interval)
                .put("version", s.version)
                .put("readings", JSONObject(s.readings))
                .put("devices", JSONObject(s.devices))
                .put("mounts", JSONArray(s.mounts))
                .put("interfaces", JSONArray(s.interfaces))
                .put("history", s.history)
                .put("partial", JSONArray(s.partial)),
        )
    }
    return stored
}

internal fun readSnapshots(hosts: List<Host>, stored: JSONObject?): Map<String, Status> =
    hosts
        .mapNotNull { h ->
            val row = stored?.optJSONObject(h.id)?.takeIf { it.optString("revision") == h.revision }
            if (row == null) null else h.id to Status.read(row).copy(cached = true)
        }
        .toMap()

internal fun Status.fallback(previous: Status?): Status {
    if (
        previous == null ||
            previous.readings.isEmpty() ||
            state !in setOf("failed", "timeout", "cancelled")
    )
        return this
    return previous.copy(state = state, detail = detail, cached = true, checkedAt = at)
}

internal data class Point(
    val time: Long,
    val value: Double?,
    val peak: Double?,
    val interrupted: Boolean,
)

internal data class Curve(val from: Long, val to: Long, val step: Long, val points: List<Point>) {
    companion object {
        fun read(o: JSONObject) =
            Curve(
                o.getLong("from"),
                o.getLong("to"),
                o.getLong("step"),
                o.optJSONArray("points").mapObjects {
                    Point(
                        it.getLong("time"),
                        it.number("value"),
                        it.number("peak"),
                        it.optInt("invalid") > 0,
                    )
                },
            )
    }
}

internal data class Entry(
    val name: String,
    val kind: String,
    val size: Long,
    val stamp: Long,
    val mode: String,
    val revision: String,
) {
    fun path(parent: String) = parent.trimEnd('/') + "/" + name
}

internal data class Folder(
    val path: String,
    val rows: List<Entry>,
    val total: Int,
    val offset: Int,
) {
    companion object {
        fun read(raw: String): Folder {
            val o = JSONObject(raw)
            return Folder(
                o.getString("path"),
                o.getJSONArray("rows").mapObjects {
                    Entry(
                        it.getString("name"),
                        it.getString("kind"),
                        it.getLong("size"),
                        it.getLong("time"),
                        it.getString("mode"),
                        it.getString("revision"),
                    )
                },
                o.getInt("total"),
                o.getInt("offset"),
            )
        }
    }
}

internal data class TextPage(val file: Entry, val start: Long, val end: Long, val text: String)

internal data class ImportRow(
    val host: Host,
    val duplicate: Host?,
    val conflict: Boolean,
    val warning: String,
) {
    val suppliesMissingKey
        get() =
            !conflict && duplicate != null && duplicate.keyBox.isEmpty() && host.keyBox.isNotEmpty()

    fun forMissingKey(target: Host): ImportRow {
        require(
            duplicate == target &&
                host.id == target.id &&
                host.endpoint == target.endpoint &&
                target.user.isNotBlank() &&
                target.keyBox.isEmpty()
        ) {
            "请重新选择待补充私钥的连接"
        }
        require(!conflict && (target.pins.isEmpty() || host.pins.toSet() == target.pins.toSet())) {
            "主机指纹与手机记录不符，已停止。请独立核验后再试"
        }
        require(suppliesMissingKey) { warning.ifEmpty { "连接包中没有可用的私钥" } }
        // Only fill an empty identity. Keep local metadata and established trust.
        val next =
            target.copy(
                keyBox = host.keyBox,
                encrypted = host.encrypted,
                revision = newId(),
                pins = target.pins.ifEmpty { host.pins },
                hostBlobs = target.hostBlobs.ifEmpty { host.hostBlobs },
            )
        return copy(host = next)
    }
}

internal data class ChartTarget(
    val host: Host,
    val metric: String,
    val device: String,
    val duration: Long,
    val end: Long,
)

internal enum class Page {
    Fleet,
    Events,
    Assistant,
    Patrol,
    Sessions,
    Settings,
    Updates,
    Overview,
    Files,
    Terminal,
    Edit,
    Import,
    Export,
    Pair,
}
