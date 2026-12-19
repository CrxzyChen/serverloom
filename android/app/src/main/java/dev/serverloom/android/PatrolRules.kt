package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject

internal val patrolIntervals = listOf(15, 30, 60, 120, 360, 720, 1440)

internal data class HealthObservation(val failed: Boolean, val stamp: Long)

// Legacy "last" includes manual checks. Keep it for old installations but
// never infer a successful background run from it.
internal data class PatrolTiming(
    val since: Long = 0,
    val automatic: Long = 0,
    val manual: Long = 0,
    val failures: Int = 0,
    val retryAt: Long = 0,
    val successful: Long = 0,
) {
    fun json() = obj(
        "since" to since, "automatic" to automatic, "manual" to manual,
        "failures" to failures, "retryAt" to retryAt, "successful" to successful,
    )

    companion object {
        fun read(o: JSONObject?) = if (o == null) PatrolTiming() else PatrolTiming(
            o.optLong("since"), o.optLong("automatic"), o.optLong("manual"),
            o.optInt("failures"), o.optLong("retryAt"), o.optLong("successful"),
        )
    }
}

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
    val timing: PatrolTiming = PatrolTiming(),
) {
    fun warning(now: Long): String? {
        val ref = timing.automatic.takeIf { it > 0 } ?: timing.since
        return when {
            !enabled -> null
            ref > now + 5 -> "请核对本机时间"
            timing.retryAt > 0 -> "后台执行中断，等待系统重试"
            ref > 0 && now - ref > minutes * 120L + 10 -> "后台检查已延迟超过两个周期，请检查网络和省电设置"
            timing.failures > 0 -> "上轮后台检查有 ${timing.failures} 台未取得有效状态"
            else -> null
        }
    }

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
            "timing" to timing.json(),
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
                    PatrolTiming.read(o.optJSONObject("timing")),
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
    val opening: String = "",
    val trigger: Double? = null,
    val trail: List<ReadingPoint> = emptyList(),
    val trailSource: String = "",
) {
    fun json() =
        obj(
            "count" to count,
            "since" to since,
            "stamp" to stamp,
            "countedAt" to countedAt,
            "source" to source,
            "opening" to opening,
            "trigger" to trigger,
            "trail" to JSONArray(trail.map { it.json() }),
            "trailSource" to trailSource,
        )

    companion object {
        fun read(o: JSONObject) =
            RuleProgress(
                o.getInt("count"),
                o.getLong("since"),
                o.getLong("stamp"),
                o.getLong("countedAt"),
                o.getString("source"),
                o.optString("opening"),
                o.number("trigger"),
                o.optJSONArray("trail").mapObjects(ReadingPoint::read),
                o.optString("trailSource"),
            )
    }
}

internal data class HostProgress(
    val at: Long,
    val state: String,
    val rules: Map<String, RuleProgress>,
    val goodSample: Long = 0,
    val automaticState: String = "",
    val summary: Status? = null,
) {
    fun json() =
        obj(
            "at" to at,
            "state" to state,
            "goodSample" to goodSample,
            "automaticState" to automaticState,
            "summary" to summary?.summaryJson(),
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
                o.optLong("goodSample"),
                o.optString("automaticState"),
                o.optJSONObject("summary")?.let(Status::read),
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
        "origin" to origin,
        "batch" to batch,
        "delivery" to delivery,
        "deliveryAt" to deliveryAt,
        "opening" to opening,
        "samples" to JSONArray(samples.map { it.json() }),
    )

internal data class PatrolResult(val plan: PatrolPlan, val events: List<Incident>)

// Mirror the desktop sample watermark, hysteresis and incident identity.
// Missing evidence breaks a streak, but cannot close an open incident.
internal fun PatrolPlan.observe(
    rows: Map<String, Status>,
    now: Long,
    automatic: Boolean = false,
): PatrolResult {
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
            if (value != null && value.isFinite() && stamp > rule.stamp) {
                val prior = if (rule.trailSource == source) rule.trail else emptyList()
                rule = rule.copy(
                    trailSource = source,
                    trail = (prior + ReadingPoint(stamp, value)).takeLast(if (abnormal) 5 else 3),
                )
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
                    val keyId = "mobile-" + newId()
                    val opening = if (abnormal) rule.opening else keyId
                    emitted +=
                        Incident(
                            keyId,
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
                            opening = opening,
                            samples = rule.trail,
                        )
                    rule =
                        rule.copy(
                            count = 0,
                            since = if (abnormal) 0 else now,
                            source = if (abnormal) "" else source,
                            opening = if (abnormal) "" else opening,
                            trigger = if (abnormal) null else value,
                        )
                }
            } else if (failed == null || failed == abnormal) rule = rule.copy(count = 0)
            if (rule != RuleProgress()) next[key] = rule
        }
        val valid = state == "ok" && h.sample > 0 && h.sample <= now + 5 &&
            now - h.sample <= maxOf(30L, h.interval * 3)
        target.id to HostProgress(
            now, state, next,
            if (valid) h.sample else previous?.goodSample ?: 0,
            if (automatic) state else previous?.automaticState.orEmpty(),
            if (state == h.state && !h.cached) h.patrolSummary() else Status("unknown", "", now),
        )
    }
    val failures = updates.values.count { it.state !in setOf("ok", "fault", "stale") }
    val nextTiming = if (automatic) timing.copy(
        automatic = now,
        failures = failures,
        retryAt = 0,
        successful = if (failures == 0) now else timing.successful,
    ) else timing.copy(manual = now)
    return PatrolResult(copy(last = now, observations = updates, timing = nextTiming), emitted)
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
    val actions: List<Handling> = emptyList(),
    val favorites: Set<Binding> = emptySet(),
    val activity: List<HostActivity> = emptyList(),
) {
    fun json() =
        obj(
            "schema" to 1,
            "plans" to JSONArray(plans.map { it.json() }),
            "events" to JSONArray(events.map { it.json() }),
            "actions" to JSONArray(actions.map { it.json() }),
            "favorites" to JSONArray(favorites.map { obj("id" to it.id, "revision" to it.revision) }),
            "activity" to JSONArray(activity.map { it.json() }),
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
                o.optJSONArray("actions").mapObjects(Handling::read),
                o.optJSONArray("favorites").mapObjects {
                    Binding(it.getString("id"), it.getString("revision"))
                }.toSet(),
                o.optJSONArray("activity").mapObjects(HostActivity::read),
            )
        }
    }
}
