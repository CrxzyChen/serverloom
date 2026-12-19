package dev.serverloom.android

internal enum class FleetFilter(val label: String) {
    All("主机"), Alert("需关注"), Review("待核对"), Ok("采集正常")
}

internal data class FleetRow(
    val host: Host,
    val favorite: Boolean,
    val cases: List<OpenCase>,
    val status: Status?,
    val patrol: PatrolPlan?,
    val problem: String?,
    val bucket: FleetFilter,
) {
    fun limits(inventory: Inventory) = patrol?.limits ?: inventory.metrics
    fun evidence(inventory: Inventory) = status?.let { FleetEvidence(host, it, limits(inventory), patrol != null) }
}

internal data class FleetEvidence(val host: Host, val status: Status, val limits: List<Metric>, val patrol: Boolean)

// A device may monitor the same host in several plans. Count the host once,
// keep each open rule, and compare each probe only with its own plan limits.
internal fun fleetRows(
    inventory: Inventory, hosts: List<Host>, book: PatrolBook, manual: Map<String, Status>,
    now: Long, available: (Host) -> Boolean,
): List<FleetRow> {
    val cases = book.activeCases().groupBy { it.ref.target }
    val bindings = book.plans.flatMap { plan -> plan.targets.map { it to plan } }.groupBy({it.first}, {it.second})
    return hosts.map { h ->
        val binding = h.binding()
        val open = cases[binding].orEmpty()
        val plans = bindings[binding].orEmpty()
        val valid = plans.filterNot { it.pausedForChange }
        val latest = valid.maxByOrNull { it.observations[h.id]?.at ?: 0 }
        val observed = latest?.observations?.get(h.id)
        val row = manual[h.id]
        val patrol = latest?.takeIf { observed?.summary != null &&
            (row == null || observed.at > row.checkedAt || (row.cached && row.state == "ok" && observed.at == row.checkedAt)) }
        val status = if (patrol != null) observed?.summary else row
        val problem = when {
            plans.any { it.pausedForChange } -> "巡检目标已变更"
            valid.isNotEmpty() && valid.none { it.enabled } -> "计划已暂停"
            valid.any { it.enabled && it.warning(now) != null &&
                (it.timing.failures == 0 || it.observations[h.id]?.automaticState !in listOf("ok","fault","stale")) } ->
                "后台巡检待核对"
            valid.any { it.enabled && it.timing.automatic == 0L } -> "待首次后台检查"
            else -> null
        }
        val fresh = status?.expired(now) == false
        val over = fresh && !status?.over(patrol?.limits ?: inventory.metrics).isNullOrEmpty()
        val bucket = when {
            open.isNotEmpty() || over || fresh && status?.state == "fault" -> FleetFilter.Alert
            !available(h) || !fresh || status?.state != "ok" || status.readings.size < defaults.size ||
                status.partial.isNotEmpty() || status.sample <= 0 || status.sample > now + 5 ||
                problem != null && (patrol != null || row == null) -> FleetFilter.Review
            else -> FleetFilter.Ok
        }
        FleetRow(h, binding in book.favorites, open, status, patrol, problem, bucket)
    }.sortedWith(
        compareBy<FleetRow> { it.bucket.ordinal }.thenByDescending { it.cases.size }.thenByDescending { it.favorite }
    )
}

internal data class FleetActivity(val event: Incident, val at: Long, val title: String)

internal fun recentActivity(rows: List<FleetRow>, book: PatrolBook, forwarded: List<Incident> = emptyList()): List<FleetActivity> {
    val hosts = rows.mapTo(mutableSetOf()) { it.host.binding() }
    val events = book.events.filter { Binding(it.hostId, it.revision) in hosts }
    val targets = (events + rows.flatMap { row -> row.cases.map { it.event } }).associateBy { it.caseRef() }
    val actions = book.actions.asReversed().mapNotNull { a ->
        targets[a.ref]?.let { FleetActivity(it, a.at, handlingStages[a.stage] ?: "手动复查") }
    }
    val desktop = forwarded.filter { it.plan.isEmpty() && Binding(it.hostId, it.revision) in hosts }
        .map { FleetActivity(it, it.at, if (it.recovery) "桌面恢复" else "桌面告警") }
    return (actions + desktop + events.map { FleetActivity(it, it.at, if (it.recovery) "已恢复" else "触发告警") })
        .sortedByDescending { it.at }.take(5)
}
