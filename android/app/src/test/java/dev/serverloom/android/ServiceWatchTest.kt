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
