package dev.serverloom.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServiceWatchTest {
    private val target = Binding("server", "revision")
    private fun entry(kind: ServiceKind) = ServiceFollow(
        target, kind, if (kind == ServiceKind.Docker) "b".repeat(64) else "web.service", "web", at = 10000,
    )

    private fun source(row: ServiceFollow, sample: String): ServiceSource? {
        if (sample == "offline") return null
        if (sample == "denied") return ServiceSource("denied")
        val id = if (sample == "replaced") "c".repeat(64) else row.id
        val item = if (row.kind == ServiceKind.Docker) when (sample) {
            "healthy", "gapHealthy" -> ServiceItem(id, row.name, "running", "healthy")
            "exit" -> ServiceItem(id, row.name, "exited", exit = 137)
            "stopped" -> ServiceItem(id, row.name, "exited", exit = 0)
            "restart" -> ServiceItem(id, row.name, "restarting")
            "running" -> ServiceItem(id, row.name, "running")
            else -> ServiceItem(id, row.name, "running", "unhealthy")
        } else ServiceItem(
            id, row.name, when (sample) {
                "active","done","ambiguous","wrong","masked" -> "active"
                "inactive" -> "inactive"
                else -> "failed"
            },
            sub = when (sample) {
                "loop" -> "auto-restart"
                "done" -> "exited"
                "ambiguous" -> "other"
                else -> "running"
            },
            load = if (sample == "masked") "masked" else "loaded",
            result = if (sample == "wrong") "exit-code" else "success",
        )
        return ServiceSource("ok", if (sample == "missing") emptyList() else listOf(item),
            sample == "partial", sample == "skew")
    }

    @Test fun sameCasesAsDesktopAfterEverySerializedRead() {
        val file = checkNotNull(javaClass.getResourceAsStream("/service-watch.json"))
        val cases = JSONArray(file.bufferedReader().use { it.readText() })
        assertTrue(cases.length() >= 31)
        for (case in cases.mapObjects { it }) {
            val kind = ServiceKind.entries.single { it.key == case.getString("kind") }
            val row = entry(kind)
            var time = 10000L
            var state = ServiceWatch().configure(MonitorMode.Notify, time)
            for (sample in case.getString("samples").split(" ")) {
                time += when (sample) {
                    "sameBad" -> 0L
                    "quickBad" -> 59L
                    "backBad" -> -5L
                    "gapBad", "gapHealthy" -> 1811L
                    else -> 900L
                }
                state = state.advance(row, source(row, sample), time, newId())
                val json = ServiceBook(listOf(row.copy(watch = state))).json().toString()
                state = ServiceBook.read(JSONObject(json)).rows.single().watch!!
            }
            val events = state.events.reversed().joinToString("") { if (it.recovery) "R" else "A" }
            assertEquals(case.getString("label"),case.getString("expected"),events)
            assertEquals(events.endsWith("A"),state.since > 0)
        }
    }

    @Test fun sharedHealthBoundariesAndTimelineAfterEveryRestart() {
        val file = checkNotNull(javaClass.getResourceAsStream("/service-health.json"))
        val cases = JSONArray(file.bufferedReader().use { it.readText() })
        assertTrue(cases.length() >= 25)
        for (case in cases.mapObjects { it }) {
            val label = case.getString("label")
            val start = 100000L
            val row = entry(ServiceKind.Docker)
            var w = ServiceWatch().configure(MonitorMode.Notify, start)
            var now = start
            var emitted = 0
            for (step in case.getString("steps").split(" ")) {
                val (sample, offset) = step.split("@")
                now = start + offset.toLong()
                val batch = newId()
                val current = row.copy(watch = w)
                w = when (sample) {
                    "quiet" -> ServiceBook(listOf(current)).manage(listOf(current),
                        WatchAction.Quiet, now, 60).rows.single().watch!!
                    "mute" -> w.configure(MonitorMode.Silent, now)
                    "pause" -> w.configure(MonitorMode.Pause, now)
                    "resume" -> w.configure(MonitorMode.Notify, now)
                    "wait" -> w
                    else -> w.advance(row, source(row, sample), now, batch)
                }
                if (w.health?.gap?.batch == batch) emitted++
                w = ServiceWatch.read(JSONObject(w.json().toString()))
            }
            val end = case.getLong("end")
            val valid = case.getLong("valid")
            val gap = case.getString("gap")
            assertEquals(label, case.getString("category"), w.category(now))
            assertEquals(label, if (valid < 0) 0 else start + valid, w.validAt)
            assertEquals(label, case.getBoolean("interrupted"), w.interrupted(now))
            assertEquals(label, gap, w.health?.gap?.delivery.orEmpty())
            assertEquals(label, if (end > 0) start + end else 0, w.health?.gap?.end ?: 0L)
            assertEquals(label, if (gap == "pending") 1 else 0, emitted)
            assertEquals(label, case.getBoolean("open"), w.activeIncident != null)
            val bins = w.timeline(now, 1)
            assertEquals(24, bins.size)
            assertEquals(28, w.timeline(now, 7).size)
            assertEquals(label, gap.isNotEmpty() || w.interrupted(now), bins.any { it.gaps.isNotEmpty() })
        }
    }

    @Test fun stageIsOnlyForCurrentIncidentAndExpiresWithRecovery() {
        val row = entry(ServiceKind.Docker)
        var w = ServiceWatch().configure(MonitorMode.Notify, 10000L)
        fun next(sample: String) {
            w = w.advance(row, source(row, sample), w.checkedAt.coerceAtLeast(10000) + 900, newId())
        }
        fun mark(r: ServiceFollow, stage: String) {
            w = ServiceBook(listOf(row.copy(watch = w))).manage(
                listOf(r), WatchAction.Stage, w.checkedAt, stage = stage).rows.single().watch!!
        }
        next("bad")
        next("bad")
        val since = w.since
        val original = row.copy(watch = w)
        assertThrows(IllegalArgumentException::class.java) { mark(original, "closed") }
        for (stage in listOf("acknowledged", "working", "review")) {
            mark(row.copy(watch = w), stage)
            assertEquals(stage, w.activeIncident?.stage)
            assertEquals(since, w.since)
        }
        val before = row.copy(watch = w)
        next("healthy")
        next("healthy")
        assertEquals(0L, w.since)
        assertEquals("review", w.events[1].stage)
        assertThrows(IllegalArgumentException::class.java) { mark(before, "working") }
        next("bad")
        next("bad")
        assertThrows(IllegalArgumentException::class.java) { mark(before, "working") }
        assertEquals("new", w.activeIncident?.stage)
    }

    @Test fun batchRejectsStaleAndDuplicateSelectionsBeforeSaving() {
        val a = entry(ServiceKind.Docker)
        val b = entry(ServiceKind.Systemd).copy(target = Binding("second","original"))
        val off = ServiceBook(listOf(a,b))
        val active = off.manage(off.rows, WatchAction.Record, 10000)
        assertEquals(2, active.activeWatches.size)
        val first = active.rows.first()
        for (rows in listOf(emptyList(), listOf(first,first), listOf(first,b),
            listOf(first,active.rows.last().copy(target = Binding("second","changed"))),
            listOf(first,active.rows.last().copy(uid = newId())))) {
            assertThrows(IllegalArgumentException::class.java) { active.manage(rows, WatchAction.Pause, 10200) }
        }
        val notify = active.manage(active.rows, WatchAction.Notify, 10500)
        assertTrue(notify.rows.all { it.watch!!.notify })
        assertThrows(IllegalArgumentException::class.java) { notify.manage(notify.rows, WatchAction.Quiet, 10600, 15) }
        val quiet = notify.manage(notify.rows, WatchAction.Quiet, 10600, 30)
        assertEquals(2, quiet.healthCounts(12399)["quiet"])
        assertEquals(0, quiet.healthCounts(12400)["quiet"])
        val cancel = quiet.manage(quiet.rows, WatchAction.CancelQuiet, 11000)
        assertEquals(0, cancel.healthCounts(11000)["quiet"])
        val stopped = cancel.manage(cancel.rows, WatchAction.Pause, 11100)
        assertEquals(2, stopped.healthCounts(11100)["paused"])
        assertTrue(stopped.activeWatches.isEmpty())
        assertTrue(off.rows.all { it.watch == null })
    }

    @Test fun legacyWatchAndBoundedSeriesNeverInventValidReadings() {
        val row = entry(ServiceKind.Docker)
        val raw = ServiceWatch(enabled = true, startedAt = 10000, checkedAt = 10001, status = "权限不足").json()
        for (key in listOf("health","quietFrom","quietUntil")) raw.remove(key)
        assertEquals(0L, ServiceWatch.read(raw).validAt)
        raw.put("status", "异常退出")
        var w = ServiceWatch.read(raw)
        assertEquals(10001L, w.validAt)
        repeat(930) { i -> w = w.advance(row, source(row,"healthy"), 10002L + i, newId()) }
        assertEquals(896, w.health!!.trace.split(',').size)
        w = w.advance(row, source(row,"healthy"), 999999L, newId())
        assertEquals("999999g", w.health!!.trace)
        assertEquals(28, w.timeline(999999L, 7).count { it.gaps.isNotEmpty() })
    }

    @Test fun legacyOffAndForegroundCannotRollBackNewerDelivery() {
        val row = entry(ServiceKind.Docker)
        val old = row.json().also { it.remove("watch") }
        assertNull(ServiceFollow.read(old).watch)
        val watch = ServiceWatch().configure(MonitorMode.Silent,1000L)
            .advance(row,source(row,"bad"),1900L,"1")
            .advance(row,source(row,"bad"),2800L,"2")
        val current = ServiceBook(listOf(row.copy(watch = watch)))
        val merged = ServiceBook(listOf(row)).mergeWatches(current)
        assertEquals(1, merged.openWatches)
        assertEquals("muted", merged.rows.single().watch!!.events.single().delivery)
        assertEquals(1, merged.activeWatches.size)
        assertTrue(ServiceBook(listOf(row.copy(uid = newId()))).mergeWatches(current).activeWatches.isEmpty())
        assertTrue(ServiceBook(listOf(row.copy(target = Binding("server","new"))))
            .mergeWatches(current).activeWatches.isEmpty())
    }

    @Test fun pauseBreaksConfirmationAndKeepsOpenIncidents() {
        val row = entry(ServiceKind.Systemd)
        var w = ServiceWatch().configure(MonitorMode.Notify, 1000)
        w = w.advance(row, source(row,"failed"), 1200, "a")
        w = w.configure(MonitorMode.Pause, 1400)
        assertEquals(0L,w.pendingAt)
        assertEquals(w,w.advance(row, source(row,"failed"), 2100, "b"))
        w = w.configure(MonitorMode.Notify, 2200)
        repeat(42) { i ->
            val sample = if (i % 4 < 2) "failed" else "active"
            w = w.advance(row, source(row,sample), 2400 + i * 900L, newId())
        }
        assertEquals(12, w.events.size)
        assertTrue(w.since > 0L)
        assertEquals(w.since, w.configure(MonitorMode.Pause, 50000).since)
        assertEquals(w.events[1].since,w.events[2].at)
    }
}
