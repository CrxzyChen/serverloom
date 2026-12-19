package dev.serverloom.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IncidentHandlingTest {
    private val host = Host(id = "test", name = "主机", revision = "v")
    private val binding = host.binding()
    private val plan = PatrolPlan(enabled = true, targets = listOf(binding))
    private fun sample(at: Long, value: Double, other: Double = 61.0): Status {
        val peak = maxOf(value, other)
        return Status(
            "ok", "private-detail", at = at, sample = at, interval = 10,
            readings = defaults.associate { it.id to if (it.id == "disk") peak else 25.0 },
            devices = mapOf("disk" to if (value >= other) "/" else "/opt"),
            values = mapOf("disk" to mapOf("/" to value, "/opt" to other)),
            checks = mapOf("query" to HealthObservation(false, at)),
        )
    }

    private fun PatrolPlan.step(at: Long, value: Double) = observe(mapOf(host.id to sample(at, value)), at, true)
    private val raised = plan.step(2000, 94.0).plan.step(2020, 95.0)
    private val book = PatrolBook(listOf(raised.plan), raised.events)
    private val issue = book.activeCases().single()
    private val ref = issue.ref

    @Test fun probesCannotResolveAnIncidentOrSubstituteAnotherDevice() {
        val normal = sample(2030, 65.0)
        assertEquals("repeated", issue.assess(normal, 2030, 2030).verdict)
        assertEquals("repeated", issue.assess(sample(2020, 65.0), 2030, 0).verdict)
        assertEquals("missing", issue.assess(normal.copy(values = emptyMap()), 2030, 0).verdict)
        assertEquals("missing", issue.assess(normal.copy(partial = listOf("disk")), 2030, 0).verdict)
        assertEquals("unknown", issue.assess(normal.copy(cached = true), 2030, 0).verdict)
        assertEquals("unknown", issue.assess(normal.copy(state = "timeout"), 2030, 0).verdict)
        assertEquals("unknown", issue.assess(normal, 2999, 0).verdict)
        val still = issue.assess(sample(2030, 65.0, 95.0), 2030, 0)
        assertEquals("high", still.verdict)
        assertEquals(65.0, still.value)
        assertEquals(95.0, still.peak)
        assertEquals("between", issue.assess(sample(2030, 87.0), 2030, 0).verdict)
        val result = issue.assess(sample(2030, 85.0), 2030, 0)
        assertEquals("clear", result.verdict)
        val after = book.appendHandling(result)
        assertEquals(book.plans, after.plans)
        assertEquals(book.events, after.events)
        assertEquals(0, after.activeCases().single().progress.count)
        assertEquals(1, after.plans.single().open)
    }

    @Test fun recoveryLinksActionsAndSamplesWithoutSendingNotesToDiagnostics() {
        val working = book.appendHandling(Handling(ref, at = 2021, stage = "working", note = "only-on-device"))
        val checked = working.appendHandling(issue.assess(sample(2030, 65.0), 2030, 0))
        val progress = raised.plan.step(2040, 67.0)
        assertTrue(progress.events.isEmpty())
        val restored = progress.plan.step(2050, 66.0)
        val end = restored.events.single()
        assertTrue(end.recovery)
        assertEquals(ref, end.caseRef())
        val saved = checked.copy(plans = listOf(restored.plan), events = restored.events + raised.events,
            favorites = setOf(binding), activity = listOf(
                HostActivity(binding, 2022, "terminal"),
                HostActivity(binding.copy(revision = "other"), 2023, "file"),
                HostActivity(binding, 2099, "file"),
            ))
        val json = saved.json().toString()
        assertFalse(json.contains("private-detail"))
        val decoded = PatrolBook.read(JSONObject(json))
        assertEquals(saved, decoded)
        val timeline = incidentTimeline(decoded, end, null)
        assertEquals(1, timeline.count { it.title == "同期操作" })
        assertTrue(timeline.any { it.title == "处理中" && it.detail == "only-on-device" })
        assertTrue(timeline.any { it.title == "指标采样" })
        assertTrue(timeline.any { it.title == "巡检已确认恢复" })
        assertFalse(incidentDraft(end, saved.events).contains("only-on-device"))
        assertTrue(decoded.activeCases().isEmpty())
        assertEquals(2, decoded.copy(events = listOf(end)).pruneHandling().actions.size)
        assertTrue(decoded.copy(events = emptyList()).pruneHandling().actions.isEmpty())
    }

    @Test fun retainedCasesStayBoundAcrossRotationAndPlanEdits() {
        var state = book.appendHandling(Handling(ref, stage = "review", note = "保留"))
        repeat(18) { state = state.appendHandling(issue.assess(sample(2100L + it, 87.0), 2100L + it, 0)) }
        state = state.copy(events = emptyList()).pruneHandling()
        assertEquals(12, state.actions.size)
        assertEquals("review", state.actions.lastStage())
        assertEquals(ref, state.activeCases().single().ref)
        assertEquals(95.0, state.activeCases().single().event.value)
        val paused = state.copy(plans = listOf(raised.plan.copy(enabled = false, pausedForChange = true)))
        assertTrue(paused.activeCases().isEmpty())
        val sameTime = plan.step(2000, 94.0).plan.step(2020, 95.0).events.single()
        assertNotEquals(ref, sameTime.caseRef())
        assertTrue(state.copy(plans = emptyList(), events = listOf(sameTime)).pruneHandling().actions.isEmpty())
    }

    @Test fun currentFleetCountsHostsOnceAndFiltersStaleConnections() {
        val others = (1..4).map { Host(id = "other$it", name = "other$it") }
        val inventory = Inventory(others + host)
        val second = raised.plan.copy(id = "second")
        val live = book.copy(plans = listOf(raised.plan, second), favorites = setOf(others[1].binding()))
        val results = mapOf(
            others[0].id to sample(2020, 55.0),
            others[1].id to sample(2020, 63.0),
            others[2].id to sample(1880, 99.0),
        )
        val rows = fleetRows(inventory, inventory.hosts, live, results, 2021) { true }
        assertEquals(1, rows.count { it.bucket == FleetFilter.Alert })
        assertEquals(2, rows.first().cases.size)
        assertEquals(2, rows.count { it.bucket == FleetFilter.Review })
        assertEquals(2, rows.count { it.bucket == FleetFilter.Ok })
        assertEquals(others[1], rows.first { it.bucket == FleetFilter.Ok }.host)
        assertEquals(1, recentActivity(rows, live).size)
        val changed = fleetRows(inventory, listOf(host.copy(revision = "changed")), live, emptyMap(), 2021) { true }
        assertTrue(changed.single().cases.isEmpty())
        assertTrue(recentActivity(changed, live).isEmpty())
        assertEquals(FleetFilter.Review, changed.single().bucket)
    }

    @Test fun comparisonUsesTheVisibleSourceAndOmitsPrivateFields() {
        val limits = defaults.map { if (it.id == "disk") it.copy(high = 99.0) else it }
        val patrol = plan.copy(limits = limits).step(2020, 94.0).plan
        val state = PatrolBook(plans = listOf(patrol))
        val inventory = Inventory(listOf(host))
        fun draft(at: Long): String {
            val checks = mapOf(host.id to sample(at, 93.0))
            val row = fleetRows(inventory, inventory.hosts, state, checks, 2025) { true }.single()
            return fleetDraft(listOf(checkNotNull(row.evidence(inventory))), 2025)
        }
        val automatic = draft(2010)
        assertTrue("计划阈值 99%" in automatic && "94%" in automatic && "达到阈值" !in automatic)
        assertFalse("private-detail" in automatic || host.name in automatic)
        val recent = draft(2021)
        assertTrue("本机阈值 90%" in recent && "93%" in recent && "达到阈值" in recent)
        val rows = fleetRows(inventory, inventory.hosts, state, emptyMap(), 2025) { true }
        val forward = issue.event.copy(plan = "", key = "sender/123")
        assertEquals("桌面告警", recentActivity(rows, state, listOf(forward)).single().title)
        assertTrue(recentActivity(rows, state, listOf(forward.copy(revision = "stale"))).isEmpty())
        assertTrue(rows.single().cases.isEmpty())
    }

    @Test fun legacyVaultHasOptionalHandlingFieldsAndNoInventedReadings() {
        val old = book.json()
        listOf("activity", "favorites", "actions").forEach { old.remove(it) }
        val entry = old.getJSONArray("events").getJSONObject(0)
        entry.remove("opening")
        entry.remove("samples")
        val origin = old.getJSONArray("plans").getJSONObject(0)
            .getJSONObject("observations").getJSONObject(host.id)
        origin.remove("summary")
        val rule = origin.getJSONObject("rules").getJSONObject("disk")
        listOf("opening","trigger","trail","trailSource").forEach { rule.remove(it) }
        val decoded = PatrolBook.read(old)
        assertEquals(raised.events.single().key, decoded.activeCases().single().event.key)
        assertTrue(decoded.actions.isEmpty() && decoded.favorites.isEmpty())
        assertNull(decoded.plans.single().observations[host.id]!!.summary)
    }
}
