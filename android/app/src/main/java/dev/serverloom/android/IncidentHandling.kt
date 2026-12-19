package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject

internal val handlingStages = linkedMapOf("open" to "待处理", "working" to "处理中", "review" to "待复查")
internal val reviewLabels = mapOf(
    "clear" to "本次达到恢复条件", "high" to "仍有异常", "between" to "尚未达到恢复条件",
    "missing" to "缺少原指标或来源", "unknown" to "无法核实", "repeated" to "没有更新的采样",
)
internal val activityLabels = mapOf("terminal" to "已连接 SSH 终端", "file" to "已完成文件操作")

internal data class ReadingPoint(val stamp: Long, val value: Double) {
    fun json() = obj("stamp" to stamp, "value" to value)
    companion object {
        fun read(o: JSONObject) = ReadingPoint(o.getLong("stamp"), o.getDouble("value"))
    }
}

// The incident is stable across plan revision edits and independent of the
// notification batch. Legacy entries have no opening UUID, so also match their
// exact rule, binding, original source and trigger time.
internal data class CaseRef(
    val plan: String, val target: Binding, val rule: String, val source: String,
    val since: Long, val opening: String,
) {
    fun json() = obj(
        "plan" to plan, "id" to target.id, "revision" to target.revision, "rule" to rule,
        "source" to source, "since" to since, "opening" to opening,
    )
    companion object {
        fun read(o: JSONObject) = CaseRef(
            o.getString("plan"), Binding(o.getString("id"), o.getString("revision")),
            o.getString("rule"), o.getString("source"), o.getLong("since"), o.getString("opening"),
        )
    }
}

internal fun Incident.caseRef() = CaseRef(plan, Binding(hostId, revision), rule, source, since, opening)

internal data class Handling(
    val ref: CaseRef,
    val id: String = newId(),
    val at: Long = nowSeconds(),
    val stage: String = "",
    val note: String = "",
    val verdict: String = "",
    val seen: Long = 0,
    val value: Double? = null,
    val peak: Double? = null,
    val state: String = "",
) {
    fun description(metric: Metric?): String = buildString {
        append(reviewLabels[verdict] ?: "无法核实")
        if (metric != null && value != null) {
            append(" · " + metric.display(value))
            if (peak != null && peak > value) append(" · 最高 " + metric.display(peak))
        }
        if (verdict == "unknown" && state.isNotBlank() && state != "ok")
            append(" · " + Status(state, "", at = at).label(emptyList(), at))
    }
    fun json() = obj(
        "ref" to ref.json(), "id" to id, "at" to at, "stage" to stage, "note" to note,
        "verdict" to verdict, "seen" to seen, "value" to value, "peak" to peak, "state" to state,
    )
    companion object {
        fun read(o: JSONObject) = Handling(
            CaseRef.read(o.getJSONObject("ref")), o.getString("id"), o.getLong("at"),
            o.optString("stage"), o.optString("note"), o.optString("verdict"), o.optLong("seen"),
            o.number("value"), o.number("peak"), o.optString("state"),
        ).also {
            require((it.stage in handlingStages && it.verdict.isEmpty() && it.note.length <= 360) ||
                (it.verdict in reviewLabels && it.stage.isEmpty() && it.note.isEmpty()))
        }
    }
}

internal data class HostActivity(val target: Binding, val at: Long, val kind: String) {
    fun json() = obj("host" to target.id, "revision" to target.revision, "at" to at, "kind" to kind)
    companion object {
        fun read(o: JSONObject) = HostActivity(
            Binding(o.getString("host"), o.getString("revision")), o.getLong("at"), o.getString("kind"),
        ).also { require(it.kind in activityLabels) }
    }
}

internal data class CaseRequest(val ref: CaseRef, val revision: String, val head: String?)

internal data class OpenCase(val event: Incident, val plan: PatrolPlan, val progress: RuleProgress) {
    val ref = event.caseRef()
}

internal fun PatrolBook.activeCases(): List<OpenCase> {
    val recent = events.filterNot { it.recovery }.associateBy { it.caseRef() }
    return buildList {
        for (plan in plans) {
            if (plan.pausedForChange) continue
            for (target in plan.targets) {
                val host = plan.observations[target.id] ?: continue
                for ((key, rule) in host.rules) {
                    if (rule.since <= 0 || key !in rules) continue
                    val ref = CaseRef(plan.id, target, key, rule.source, rule.since, rule.opening)
                    val m = plan.limits.firstOrNull { it.id == key }
                    // An unresolved incident can outlast the 200-event feed.
                    val event = recent[ref] ?: Incident(
                        rule.opening.ifEmpty { "retained-" + ref.json().toString() },
                        target.id, target.revision, key, rule.since, rule.since, false,
                        rule.source, rule.trigger, m?.high, m?.clear, true, plan.id, plan.name,
                        opening = rule.opening, samples = rule.trail,
                    )
                    add(OpenCase(event, plan, rule))
                }
            }
        }
    }.sortedBy { it.event.since }
}

internal fun PatrolBook.pruneHandling(): PatrolBook {
    if (actions.isEmpty() && activity.isEmpty()) return this
    val keep = events.mapTo(mutableSetOf()) { it.caseRef() }
    activeCases().mapTo(keep) { it.ref }
    val targets = keep.mapTo(mutableSetOf()) { it.target }
    return copy(actions = actions.filter { it.ref in keep }, activity = activity.filter { it.target in targets })
}

internal fun PatrolBook.appendHandling(record: Handling): PatrolBook {
    val previous = actions.filter { it.ref == record.ref }
    val savedStage = if (record.stage.isEmpty()) previous.lastOrNull { it.stage.isNotEmpty() } else null
    val discard = if (previous.size >= 12) previous.first { it !== savedStage } else null
    return copy(actions = actions.filterNot { it === discard } + record)
}

internal fun List<Handling>.lastStage() = lastOrNull { it.stage.isNotEmpty() }?.stage ?: "open"

internal fun OpenCase.assess(row: Status, now: Long, lastSeen: Long): Handling {
    val previous = maxOf(progress.stamp, lastSeen)
    val unknown = Handling(ref, at = now, seen = previous, verdict = "unknown", state = row.state)
    if (row.cached || row.expired(now) || row.at < ref.since - 5) return unknown
    val metric = plan.limits.firstOrNull { it.id == ref.rule }
    val missing = unknown.copy(verdict = "missing")
    val repeat = unknown.copy(verdict = "repeated")
    if (metric == null) {
        val check = row.checks[ref.rule] ?: return if (row.state == "ok") missing else unknown
        if (check.stamp <= 0 || check.stamp > now + 5 ||
            now - check.stamp > maxOf(30L, row.interval * 3)) return unknown
        if (check.stamp <= previous) return repeat
        return unknown.copy(
            seen = check.stamp,
            verdict = if (check.failed) "high" else if (row.state == "ok") "clear" else "unknown",
        )
    }
    if (row.state != "ok" || row.sample <= 0 || row.sample > now + 5 || row.interval !in 5L..300L) return unknown
    if (row.sample <= previous) return repeat
    val peak = row.readings[metric.id] ?: return missing
    val value = if (ref.source.isEmpty()) peak else row.values[metric.id]?.get(ref.source) ?: return missing
    if (metric.id in row.partial || !value.isFinite() || value < 0 || !peak.isFinite() ||
        peak < value || !metric.rate && peak > 100) return missing
    val verdict = when {
        peak >= metric.high -> "high"
        peak <= metric.clear -> "clear"
        else -> "between"
    }
    return unknown.copy(seen = row.sample, value = value, peak = peak, verdict = verdict)
}

// Persist only typed readings for the fleet view. No collector error, host
// description, key, path, command output or free-form status is cached here.
internal fun Status.patrolSummary() = Status(
    state, "", at, sample, interval, readings.filterKeys { k -> defaults.any { it.id == k } },
    partial = partial.filter { k -> defaults.any { it.id == k } },
)
internal fun Status.summaryJson() = obj(
    "state" to state, "detail" to "", "at" to at, "sample" to sample, "interval" to interval,
    "readings" to JSONObject(readings), "partial" to JSONArray(partial),
)
