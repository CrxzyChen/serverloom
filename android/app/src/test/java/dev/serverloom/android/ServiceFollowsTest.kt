package dev.serverloom.android

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServiceFollowsTest {
    private val a = Host(id = "a", revision = "1", name = "edge", host = "edge.invalid", group = "east")
    private val b = Host(id = "b", revision = "2", name = "core", host = "db.invalid")
    private val docker = ServiceKind.Docker
    private val system = ServiceKind.Systemd
    private val api = ServiceItem("a".repeat(64), "api", "running", "unhealthy", age = "10小时")
    private val healthy = api.copy(health = "healthy")
    private fun result(at: Long, value: ServiceItem = api) =
        ServiceReading(at, mapOf(docker to ServiceSource("ok", listOf(value))))
    private val first = ServiceBook().add(a.binding(), docker, api.id, result(1000), 1000)

    @Test fun isolateHostsAndForgetSupersededConnections() {
        val both = first.add(b.binding(), docker, api.id, result(1000, healthy), 1000)
        val raw = both.json().toString()
        assertFalse("10小时" in raw)
        val saved = ServiceBook.read(JSONObject(raw))
        assertEquals(both, saved)
        assertEquals(first, saved.current(listOf(a.copy(name = "alias"), b.copy(revision = "new"))))
        assertTrue(saved.current(listOf(a.copy(revision = "changed"))).rows.isEmpty())
        assertEquals(first, both.remove(both.rows.last()))
        assertThrows(IllegalArgumentException::class.java) { both.remove(both.rows.last().copy(uid = "old")) }
        assertThrows(IllegalArgumentException::class.java) { ServiceBook.read(JSONObject(raw).put("schema", 2)) }
        assertThrows(IllegalArgumentException::class.java) {
            ServiceBook.read(ServiceBook(first.rows + first.rows).json())
        }
    }

    @Test fun onlyCompleteAndCurrentSelections() {
        for (now in listOf(994L, 1091L)) assertThrows(IllegalArgumentException::class.java) {
            ServiceBook().add(b.binding(), docker, api.id, result(1000), now)
        }
        for (source in listOf(ServiceSource("denied"), ServiceSource("ok", listOf(api), true)))
            assertThrows(IllegalArgumentException::class.java) {
                first.add(b.binding(), docker, api.id, ServiceReading(1000, mapOf(docker to source)), 1000)
            }
        var book = ServiceBook()
        for (n in 0..7) {
            val key = Binding(n.toString(), "revision")
            fun add(i: Int) = book.add(key, docker, i.toString(), result(1000, api.copy(id = i.toString())), 1000)
            repeat(32) { book = add(it) }
            assertThrows(IllegalArgumentException::class.java) { add(32) }
        }
        assertEquals(256, book.rows.size)
        assertThrows(IllegalArgumentException::class.java) {
            book.add(b.binding(), docker, api.id, result(1000), 1000)
        }
    }

    @Test fun uncertainResultsNeverClaimRecoveryOrAdoptNewContainers() {
        for (source in listOf(ServiceSource("absent"), ServiceSource("denied"), ServiceSource("timeout"),
            ServiceSource("ok", listOf(healthy), true), ServiceSource("ok"),
            ServiceSource("ok", listOf(healthy.copy(id = "b".repeat(64)))))) {
            val next = first.update(a.binding(), ServiceReading(1100, mapOf(docker to source)), 1000)
            val row = next.rows.single()
            assertNull(row.last)
            assertEquals(api.id, row.id)
            if (!source.complete) assertEquals(1, row.history.size)
            if (source.complete && source.items.isNotEmpty()) assertEquals("同名容器已更换", row.status)
            val back = next.update(a.binding(), result(1120, healthy), 1100)
            assertTrue(back.rows.single().history.first().text.contains("重新观察"))
        }
        for (item in listOf(first.update(a.binding(), result(1301, healthy), 1000),
            first.update(a.binding(), result(1010, healthy), null), first.update(a.binding(), result(999, healthy), 1000),
            first.update(a.binding(), result(1010, healthy.copy(health = "")), 1000))) {
            assertFalse(item.rows.single().history.first().text.contains("恢复"))
        }
        val returned = first.update(a.binding(), result(1300, healthy), 1000)
        assertTrue(returned.rows.single().history.first().text.contains("观察到恢复"))
    }

    @Test fun restartCountsAndObservationTimesAreBounded() {
        val id = "worker.service"
        fun read(n: Int, t: Long): ServiceReading {
            val unit = ServiceItem(id, id, "failed", load = "loaded", sub = "failed", restarts = n)
            return ServiceReading(t, mapOf(system to ServiceSource("ok", listOf(unit))))
        }
        var book = ServiceBook().add(b.binding(), system, id, read(1, 1001), 1001)
        for (i in 2..25) book = book.update(b.binding(), read(i, 1000L + i), 999L + i)
        val last = book.update(b.binding(), read(25, 1026), 1025).rows.single()
        assertEquals(12, last.history.size)
        assertEquals(ServiceChange(1025, "重启计数 24 → 25"), last.history.first())
        assertEquals(book, ServiceBook.read(JSONObject(book.json().toString())))
    }

    @Test fun staleAndFailedReadingsAreSeparatedAndAlertsMatchOneExactHost() {
        val both = first.add(b.binding(), docker, api.id, result(1000, healthy), 1000)
        val live = mapOf(a.binding() to 1000L, b.binding() to 1000L)
        val hosts = listOf(b, a)
        val rows = both.overview(hosts, live, 1090, null, "")
        assertEquals(listOf(FollowGroup.Bad, FollowGroup.Other), rows.map { it.group })
        assertTrue(both.overview(hosts, live, 1091, null, "").all { it.group == FollowGroup.Review })
        assertTrue(both.overview(hosts, emptyMap(), 1001, null, "").all { it.label == "待刷新" })
        assertEquals("查询中断", both.overview(hosts, mapOf(a.binding() to -1L), 1000, "east", "API").single().label)
        assertEquals(b, both.overview(hosts, live, 1000, "", "db.inv").single().host)
        val incident = Incident("i", a.id, a.revision, "cpu", 1600, 1600, false, "", null, null, null, false)
        val cases = listOf(incident, incident.copy(at = 1601), incident.copy(recovery = true),
            incident.copy(revision = "changed"), incident.copy(hostId = "b"))
        assertEquals(listOf(incident), first.rows.single().history.first().nearby(a.binding(), cases))
    }
}
