package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject

internal val patrolIntervals = listOf(15, 30, 60, 120, 360, 720, 1440)

internal data class HealthObservation(val failed: Boolean, val stamp: Long)

internal val Host.unattended
    get() = missing == null && !encrypted

internal data class PatrolPlan(
    val id: String = newId(),
    val revision: String = newId(),
    val name: String = "手机巡检",
    val minutes: Int = 30,
    val targets: List<Binding> = emptyList(),
    val limits: List<Metric> = defaults,
    val enabled: Boolean = false,
    val pausedForChange: Boolean = false,
    val last: Long = 0,
    val observations: Map<String, HostProgress> = emptyMap(),
) {
    val open
        get() = observations.values.sumOf { host -> host.rules.values.count { it.since > 0 } }

    fun authorized(inventory: Inventory): List<Host>? {
        if (targets.size !in 1..32 || targets.distinctBy { it.id }.size != targets.size) return null
        return targets.map { binding ->
            binding.find(inventory.hosts)?.takeIf { it.unattended } ?: return null
        }
    }

    fun json() =
        obj(
            "id" to id,
            "revision" to revision,
            "name" to name,
            "minutes" to minutes,
            "targets" to JSONArray(targets.map { obj("id" to it.id, "revision" to it.revision) }),
            "limits" to Inventory(metrics = limits).json().getJSONObject("limits"),
            "enabled" to enabled,
            "pausedForChange" to pausedForChange,
            "last" to last,
            "observations" to
                JSONObject().apply {
                    observations.forEach { (id, value) -> put(id, value.json()) }
                },
        )

    companion object {
        fun read(o: JSONObject): PatrolPlan {
            val limits =
                Inventory.read(
                        obj(
                            "schema" to 2,
                            "hosts" to JSONArray(),
                            "limits" to o.getJSONObject("limits"),
                        )
                    )
                    .metrics
            val observations = o.getJSONObject("observations")
            val result =
                PatrolPlan(
                    o.getString("id"),
                    o.getString("revision"),
                    o.getString("name"),
                    o.getInt("minutes"),
                    o.getJSONArray("targets").mapObjects {
                        Binding(it.getString("id"), it.getString("revision"))
                    },
                    limits,
                    o.getBoolean("enabled"),
                    o.getBoolean("pausedForChange"),
                    o.getLong("last"),
                    observations.keys().asSequence().associateWith {
                        HostProgress.read(observations.getJSONObject(it))
                    },
                )
            require(result.minutes in patrolIntervals && result.targets.size in 1..32)
            return result
        }
    }
}

internal data class RuleProgress(
    val count: Int = 0,
    val since: Long = 0,
    val stamp: Long = 0,
    val countedAt: Long = 0,
    val source: String = "",
) {
    fun json() =
        obj(
            "count" to count,
            "since" to since,
            "stamp" to stamp,
            "countedAt" to countedAt,
            "source" to source,
        )

    companion object {
        fun read(o: JSONObject) =
            RuleProgress(
                o.getInt("count"),
                o.getLong("since"),
                o.getLong("stamp"),
                o.getLong("countedAt"),
                o.getString("source"),
            )
    }
}

internal data class HostProgress(
    val at: Long,
    val state: String,
    val rules: Map<String, RuleProgress>,
) {
    fun json() =
        obj(
            "at" to at,
            "state" to state,
            "rules" to JSONObject().apply { rules.forEach { (k, v) -> put(k, v.json()) } },
        )

    companion object {
        fun read(o: JSONObject): HostProgress {
            val checks = o.getJSONObject("rules")
            return HostProgress(
                o.getLong("at"),
                o.getString("state"),
                checks.keys().asSequence().associateWith {
                    RuleProgress.read(checks.getJSONObject(it))
                },
            )
        }
    }
}

internal fun Incident.json() =
    obj(
        "key" to key,
        "id" to hostId,
        "revision" to revision,
        "rule" to rule,
        "at" to at,
        "since" to since,
        "kind" to if (recovery) "recovery" else "alert",
        "source" to source,
        "value" to value,
        "high" to high,
        "clear" to clear,
        "read" to read,
        "plan" to plan,
        "planName" to planName,
    )

internal data class PatrolResult(val plan: PatrolPlan, val events: List<Incident>)

// Mirror the desktop sample watermark, hysteresis and incident identity.
// Missing evidence breaks a streak, but cannot close an open incident.
internal fun PatrolPlan.observe(rows: Map<String, Status>, now: Long): PatrolResult {
    require(enabled)
    val emitted = mutableListOf<Incident>()
    val updates = targets.associate { target ->
        val h = rows[target.id] ?: Status("unknown", "", at = now)
        val state = if (h.cached || h.at > now + 5 || now - h.at > 300) "unknown" else h.state
        val previous = observations[target.id]
        val gap = previous == null || now < previous.at || now - previous.at > minutes * 120L + 10
        val next = mutableMapOf<String, RuleProgress>()
        for (key in rules.keys) {
            var rule = previous?.rules?.get(key) ?: RuleProgress()
            if (gap) rule = rule.copy(count = 0)
            val abnormal = rule.since > 0
            val m = limits.firstOrNull { it.id == key }
            val reading = h.readings[key]
            var stamp = 0L
            var failed: Boolean? = null
            var source = ""
            var value: Double? = null
            if (m != null) {
                if (
                    state in setOf("ok", "fault") &&
                        h.sample > 0 &&
                        h.sample <= now + 5 &&
                        now - h.sample <= maxOf(30L, h.interval * 3) &&
                        reading != null &&
                        reading.isFinite() &&
                        reading >= 0 &&
                        (m.rate || reading <= 100)
                ) {
                    stamp = h.sample
                    source = if (abnormal) rule.source else h.devices[key].orEmpty()
                    value =
                        if (abnormal && source.isNotEmpty()) h.values[key]?.get(source) else reading
                    failed =
                        when {
                            value == null -> null
                            reading >= m.high -> true
                            key in h.partial -> null
                            reading <= m.clear -> false
                            else -> null
                        }
                }
            } else if (key == "query" && state in setOf("timeout", "failed")) {
                failed = true
            } else if (state in setOf("ok", "fault", "stale")) {
                h.checks[key]?.let { check ->
                    stamp = check.stamp
                    failed = check.failed
                }
            }
            if (stamp > 0 && stamp < rule.stamp) failed = null
            val repeated = stamp > 0 && stamp == rule.stamp
            val tooSoon = stamp == 0L && rule.count > 0 && now - rule.countedAt < 60
            if (!repeated && !tooSoon) {
                val count = if (failed == null || failed == abnormal) 0 else rule.count + 1
                rule =
                    rule.copy(
                        count = count,
                        stamp = maxOf(rule.stamp, stamp),
                        countedAt = if (stamp == 0L && failed != null) now else rule.countedAt,
                    )
                if (count >= (if (key == "query" && !abnormal) 3 else 2)) {
                    val since = if (abnormal) rule.since else now
                    emitted +=
                        Incident(
                            "mobile-" + newId(),
                            target.id,
                            target.revision,
                            key,
                            now,
                            since,
                            abnormal,
                            source,
                            value,
                            m?.high,
                            m?.clear,
                            false,
                            id,
                            name,
                        )
                    rule =
                        rule.copy(
                            count = 0,
                            since = if (abnormal) 0 else now,
                            source = if (abnormal) "" else source,
                        )
                }
            } else if (failed == null || failed == abnormal) rule = rule.copy(count = 0)
            if (rule != RuleProgress()) next[key] = rule
        }
        target.id to HostProgress(now, state, next)
    }
    return PatrolResult(copy(last = now, observations = updates), emitted)
}

internal data class Mute(val target: Binding, val rule: String, val until: Long) {
    fun matches(event: Incident, time: Long) =
        until > time &&
            target == Binding(event.hostId, event.revision) &&
            (rule.isEmpty() || rule == event.rule)
}

internal data class PatrolBook(
    val plans: List<PatrolPlan> = emptyList(),
    val events: List<Incident> = emptyList(),
    val mutes: List<Mute> = emptyList(),
) {
    fun json() =
        obj(
            "schema" to 1,
            "plans" to JSONArray(plans.map { it.json() }),
            "events" to JSONArray(events.map { it.json() }),
            "mutes" to
                JSONArray(
                    mutes.map {
                        obj(
                            "id" to it.target.id,
                            "revision" to it.target.revision,
                            "rule" to it.rule,
                            "until" to it.until,
                        )
                    }
                ),
        )

    companion object {
        fun read(o: JSONObject?): PatrolBook {
            if (o == null) return PatrolBook()
            require(o.getInt("schema") == 1)
            return PatrolBook(
                o.getJSONArray("plans").mapObjects(PatrolPlan::read),
                o.getJSONArray("events").mapObjects(Incident::read),
                o.optJSONArray("mutes").mapObjects {
                    Mute(
                        Binding(it.getString("id"), it.getString("revision")),
                        it.getString("rule"),
                        it.getLong("until"),
                    )
                },
            )
        }
    }
}
