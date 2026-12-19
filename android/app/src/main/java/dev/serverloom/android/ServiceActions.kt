package dev.serverloom.android

internal enum class WatchAction(val label: String) {
    Enable("启用并通知"), Record("启用仅记录"), Pause("暂停监控"),
    Notify("开启通知"), Mute("仅记录"), Quiet("维护静默"), CancelQuiet("结束静默"), Stage("处理状态");

    fun applies(watch: ServiceWatch?, now: Long): Boolean = when (this) {
        Enable, Record -> watch?.enabled != true
        Notify -> watch?.enabled == true && !watch.notify
        Mute -> watch?.enabled == true && watch.notify
        Pause, Quiet -> watch?.enabled == true
        CancelQuiet -> watch?.enabled == true && watch.maintenance(now)
        Stage -> watch?.activeIncident != null
    }
}

// Resolve a frozen preview against the latest book, then save all rows once.
// A new observation may arrive during preview. Keep it, but refuse to apply
// a handling decision to a later incident or a different connection.
internal fun ServiceBook.manage(
    selected: List<ServiceFollow>, action: WatchAction, now: Long, minutes: Int = 0, stage: String = "",
): ServiceBook {
    require(selected.size in 1..256 && (action != WatchAction.Stage || selected.size == 1))
    val byId = selected.associateBy { it.uid }
    require(byId.size == selected.size)
    val matched = mutableSetOf<String>()
    val updated = rows.map { row ->
        val expected = byId[row.uid] ?: return@map row
        val watch = row.watch
        require(matched.add(row.uid) && expected.target == row.target && expected.kind == row.kind &&
            expected.id == row.id && expected.watch?.revision == watch?.revision && action.applies(watch, now))
        val w = watch ?: ServiceWatch()
        val next = when (action) {
            WatchAction.Enable, WatchAction.Notify -> w.configure(MonitorMode.Notify, now)
            WatchAction.Record, WatchAction.Mute -> w.configure(MonitorMode.Silent, now)
            WatchAction.Pause -> w.configure(MonitorMode.Pause, now)
            WatchAction.Quiet -> {
                require(minutes in quietMinutes)
                w.copy(revision = newId(), quietFrom = now, quietUntil = now + minutes * 60L)
            }
            WatchAction.CancelQuiet -> w.copy(revision = newId(), quietFrom = 0, quietUntil = 0)
            WatchAction.Stage -> {
                val incident = requireNotNull(w.activeIncident)
                require(incident.at == expected.watch?.since && now >= incident.at && stage in serviceStages)
                w.copy(revision = newId(), events = w.events.map {
                    if (it === incident) it.copy(stage = stage, stageAt = now) else it
                })
            }
        }
        row.copy(watch = next)
    }
    require(matched.size == selected.size)
    return ServiceBook(updated)
}
