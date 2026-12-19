package dev.serverloom.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PatrolRulesTest {
    private val binding = Binding("sample", "rev")
    private val plan = PatrolPlan(minutes = 15, targets = listOf(binding), enabled = true)

    private fun ok(
        t: Long,
        disk: Double = 91.0,
        other: Double = 50.0,
        partial: Boolean = false,
        present: Boolean = true,
    ) =
        Status(
            "ok",
            "",
            at = t,
            sample = t,
            interval = 5,
            readings = mapOf("disk" to maxOf(disk, other)),
            devices = mapOf("disk" to if (disk >= other) "/" else "/data"),
            partial = if (partial) listOf("disk") else emptyList(),
            values =
                mapOf(
                    "disk" to
                        buildMap {
                            if (present) put("/", disk)
                            put("/data", other)
                        }
                ),
            checks =
                mapOf(
                    "query" to HealthObservation(false, t),
                    "stale" to HealthObservation(false, t),
                ),
        )

    private fun PatrolPlan.step(s: Status) = observe(mapOf(binding.id to s), s.at)

    @Test
    fun manualChecksDoNotHideMissedBackgroundWork() {
        fun PatrolPlan.tick(s: Status, automatic: Boolean) =
            observe(mapOf(binding.id to s), s.at, automatic).plan
        val legacy = plan.copy(last = 1000).json().apply { remove("timing") }
        assertEquals(0L, PatrolPlan.read(legacy).timing.automatic)
        val first = plan.tick(ok(2000), true)
        val second = first.tick(ok(4000), false)
        assertTrue(second.warning(4000)!!.contains("延迟"))
        assertEquals(4000L, second.timing.manual)
        assertEquals(2000L, second.timing.automatic)
        assertEquals(2000L, second.timing.successful)
        val timeout = second.tick(Status("timeout", "", at = 4100), true)
        assertEquals(4000L, timeout.observations[binding.id]!!.goodSample)
        assertEquals(1, timeout.timing.failures)
        assertEquals(2000L, timeout.timing.successful)
        val manual = timeout.tick(ok(4200), false)
        assertTrue(manual.warning(4200)!!.contains("未取得"))
        assertEquals("timeout", manual.observations[binding.id]!!.automaticState)
        val recovered = manual.tick(ok(5100), true)
        assertNull(recovered.warning(5100))
        assertEquals(recovered, PatrolPlan.read(JSONObject(recovered.json().toString())))
    }

    @Test
    fun onlyOneMatchingCrossSourceNoticeIsSuppressedWithinTwoMinutes() {
        val event = plan.step(ok(1000)).plan.step(ok(1900)).events.single()
        val relay = event.copy(key = "remote", plan = "", planName = "")
        val notices = RecentNotices(null, 1901)
        notices.posted(event)
        val state = notices.json()
        assertFalse(state.toString().contains("sample"))
        assertFalse(RecentNotices(state, 2022).consumeOther(relay))
        val next = RecentNotices(state, 1950)
        assertFalse(next.consumeOther(event))
        assertFalse(next.consumeOther(relay.copy(revision = "edited")))
        assertFalse(next.consumeOther(relay.copy(source = "/another")))
        assertFalse(next.consumeOther(relay.copy(value = 99.0)))
        assertFalse(next.consumeOther(relay.copy(high = 88.0)))
        assertFalse(next.consumeOther(relay.copy(recovery = true)))
        assertTrue(next.consumeOther(relay.copy(at = 1940)))
        assertFalse(next.consumeOther(relay))
        next.posted(event)
        next.posted(event.copy(recovery = true))
        assertFalse(next.consumeOther(relay))
    }

    @Test
    fun alertHysteresisMissingSourceAndRecovery() {
        var result = plan.step(ok(2000))
        assertTrue(result.events.isEmpty())
        result = result.plan.step(ok(2000))
        assertTrue(result.events.isEmpty())
        result = result.plan.step(ok(2900))
        val alert = result.events.single()
        assertEquals("/", alert.source)
        assertFalse(alert.recovery)
        assertEquals(1, result.plan.open)
        for (s in
            listOf(
                ok(3800, 86.0),
                ok(4700, 80.0, partial = true),
                ok(5600, 70.0, present = false),
                ok(6500, 71.0, 75.0),
            )) {
            result = result.plan.step(s)
            assertTrue(result.events.isEmpty())
            assertEquals(1, result.plan.open)
        }
        result = result.plan.step(ok(7400, 73.0, 76.0))
        val recovery = result.events.single()
        assertEquals(73.0, recovery.value)
        assertEquals("/", recovery.source)
        assertEquals(alert.since, recovery.since)
        assertTrue(recovery.recovery)
        assertEquals(0, result.plan.open)
        val book =
            PatrolBook(
                listOf(result.plan),
                listOf(alert, recovery),
                listOf(Mute(binding, "disk", 8000)),
            )
        assertEquals(book, PatrolBook.read(JSONObject(book.json().toString())))
        assertTrue(book.mutes.single().matches(alert, 7999))
        assertFalse(book.mutes.single().matches(alert, 8000))
        assertFalse(book.mutes.single().matches(alert.copy(revision = "new"), 7999))
    }

    @Test
    fun queryFailuresNeedTimeAndConsecutiveFreshRecoveries() {
        var p = plan
        for (time in listOf(1100L, 1110L, 1120L, 1190L)) {
            val r = p.step(Status("failed", "", at = time))
            assertTrue(r.events.isEmpty())
            p = r.plan
        }
        val opened = p.step(Status("timeout", "", at = 1260))
        assertEquals("query", opened.events.single().rule)
        val probing = opened.plan.step(ok(1400, 60.0))
        assertTrue(probing.events.isEmpty())
        val duplicate = probing.plan.step(ok(1400, 60.0))
        assertTrue(duplicate.events.isEmpty())
        val restored = duplicate.plan.step(ok(1510, 65.0))
        assertTrue(restored.events.single().recovery)
    }

    @Test
    fun staleCacheClockAndMissedChecksBreakStreaks() {
        val p = plan.step(ok(1100)).plan
        for (s in
            listOf(
                ok(1110).copy(cached = true),
                ok(1110).copy(sample = 3000),
                ok(1110).copy(state = "unknown"),
                ok(1110).copy(sample = 1010),
                ok(1110).copy(sample = 1098),
            )) {
            assertTrue(p.step(s).plan.step(ok(1250)).events.isEmpty())
        }
        assertTrue(p.step(ok(4000)).events.isEmpty())
        val older = p.step(ok(1000))
        assertTrue(older.events.isEmpty())
        assertTrue(older.plan.step(ok(1100)).events.isEmpty())
    }

    @Test
    fun allMetricsAndModuleRulesUseTypedValues() {
        fun all(t: Long, high: Boolean) =
            ok(t)
                .copy(
                    readings = defaults.associate { it.id to if (high) it.high else it.clear },
                    devices = mapOf("disk" to "/", "tx" to "eth0", "rx" to "eth0"),
                    values =
                        mapOf(
                            "disk" to mapOf("/" to 85.0),
                            "rx" to mapOf("eth0" to 80.0),
                            "tx" to mapOf("eth0" to 80.0),
                        ),
                )
        val alert = plan.step(all(1000, true)).plan.step(all(1400, true))
        assertEquals(defaults.map { it.id }.toSet(), alert.events.map { it.rule }.toSet())
        val resolved = alert.plan.step(all(1800, false)).plan.step(all(2200, false))
        assertTrue(resolved.events.size == 5 && resolved.events.all { it.recovery })
        fun fault(t: Long, failed: Boolean) =
            Status(
                if (failed) "fault" else "ok",
                "",
                at = t,
                checks =
                    mapOf(
                        "storage" to HealthObservation(failed, t),
                        "network" to HealthObservation(failed, t),
                    ),
            )
        val errors = plan.step(fault(1100, true)).plan.step(fault(1200, true))
        assertEquals(setOf("network", "storage"), errors.events.map { it.rule }.toSet())
        val healthy = errors.plan.step(fault(1300, false)).plan.step(fault(1400, false))
        assertTrue(healthy.events.size == 2 && healthy.events.all { it.recovery })
    }

    @Test
    fun bindingsRequireUnattendedIdentity() {
        val host =
            Host(
                id = "sample",
                revision = "rev",
                host = "example.invalid",
                pins = listOf("fp"),
                keyBox = "wrapped",
                user = "demo",
            )
        assertNotNull(plan.authorized(Inventory(listOf(host))))
        for (bad in
            listOf(
                host.copy(encrypted = true),
                host.copy(revision = "new"),
                host.copy(keyBox = ""),
                host.copy(pins = emptyList()),
            )) assertNull(plan.authorized(Inventory(listOf(bad))))
        assertNull(
            plan.copy(targets = listOf(binding, binding)).authorized(Inventory(listOf(host)))
        )
    }
}
