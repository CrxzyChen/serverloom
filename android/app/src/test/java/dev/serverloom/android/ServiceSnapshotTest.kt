package dev.serverloom.android

import org.junit.Assert.*
import org.junit.Test

class ServiceSnapshotTest {
    private val docker = ServiceKind.Docker
    private val system = ServiceKind.Systemd
    private val api = ServiceItem("abc", "edge-api", "running", health = "healthy")
    private val job = ServiceItem("xyz", "daily", "exited", exit = 0)
    private val worker = ServiceItem("sync.service", "sync.service", "failed",
        load = "loaded", sub = "failed", restarts = 2, result = "exit-code", changedAt = 1000)
    private fun source(vararg items: ServiceItem) = ServiceSource("ok", items.toList())
    private fun sample(at: Long, d: ServiceSource, s: ServiceSource = source(worker)) =
        ServiceReading(at, mapOf(docker to d, system to s))

    @Test fun distinguishFailuresFromStoppedAndUnmeasured() {
        assertEquals(ServiceTone.Idle, job.status(docker).first)
        assertEquals(ServiceTone.Bad, job.copy(exit = 137).status(docker).first)
        assertEquals(ServiceTone.Caution, job.copy(exit = null).status(docker).first)
        assertEquals(ServiceTone.Bad, api.copy(health = "unhealthy").status(docker).first)
        assertTrue(api.copy(health = "").detail(docker).contains("无健康检查"))
        assertEquals(ServiceTone.Bad, worker.copy(state = "activating", sub = "auto-restart").status(system).first)
        assertEquals(ServiceTone.Idle, worker.copy(state = "inactive", sub = "dead", result = "success").status(system).first)
        assertEquals("已执行", worker.copy(state = "active", sub = "exited", result = "success").status(system).second)
        assertEquals(ServiceTone.Bad, worker.copy(state = "inactive", sub = "dead").status(system).first)
    }

    @Test fun compareStableIdsAndDoNotDoubleCountRecreatedContainers() {
        val before = sample(1000, source(api, job))
        val after = sample(1001, source(api.copy(id = "bcd")), source(worker.copy(restarts = 3)))
        val delta = compareServices(after, before, 1000)
        assertEquals(3, delta.rows.size)
        assertEquals(2, delta.compared.size)
        assertEquals("同名容器已更换", delta.rows.single { it.item.name == api.name }.change)
        assertEquals(job, delta.rows.single { it.gone }.item)
        assertTrue(runCatching { delta.rows.single { it.gone }.note(after.at) }.isFailure)
        assertTrue(delta.rows.first().change.contains("2 → 3"))
        assertEquals("", api.copy(age = "3 分钟").difference(docker, api))
        assertEquals("原名 edge-api", api.copy(name = "new").difference(docker, api))
    }

    @Test fun noMissingInferenceFromErrorsTruncationOrGaps() {
        val previous = sample(1000, source(api))
        for (missing in listOf(ServiceSource("denied"), source().copy(partial = true), ServiceSource("timeout"))) {
            val reading = sample(1020, missing)
            for (result in listOf(compareServices(reading, previous, 0), compareServices(previous.copy(at = 1030), reading, 0))) {
                assertFalse(docker in result.compared)
                assertTrue(system in result.compared)
                assertTrue(result.rows.none { it.gone || it.change.isNotEmpty() })
            }
        }
        assertTrue(compareServices(sample(1301, source()), previous, 0).compared.isEmpty())
        assertTrue(compareServices(sample(999, source()), previous, 0).compared.isEmpty())
        assertFalse(previous.stale(1090))
        assertTrue(previous.stale(1091))
        assertTrue(previous.stale(994))
    }

    @Test fun incidentHintsAndNotesAreBoundedToAvailableCurrentFacts() {
        val at = sample(1000, source())
        val row = compareServices(at, null, 400).rows.single()
        assertTrue(row.near)
        assertTrue(row.note(at.at).contains("查询 systemd · sync.service · 运行失败 · exit-code"))
        assertFalse(compareServices(at, null, 1601).rows.single().near)
        val skew = sample(1000, source(), source(worker).copy(skew = true))
        assertFalse(compareServices(skew, null, 1000).rows.single().near)
        assertFalse(compareServices(at, null, 0).rows.single().near)
    }

    @Test fun readBridgeShapeAndRejectDuplicateOrOversizedRows() {
        fun read(n: Int) = ServiceReading.read("""{"at":1000,"docker":{"state":"ok","items":[${
            List(n) { """{"id":"abc","name":"cron","state":"exited","exit":0}""" }.joinToString(",")
        }]},"systemd":{"state":"denied","items":[{"id":"private"}]}}""")
        assertEquals(0, read(1).sources.getValue(docker).items.single().exit)
        assertTrue(read(1).sources.getValue(system).items.isEmpty())
        assertTrue(runCatching { read(2) }.isFailure)
        assertTrue(runCatching { read(513) }.isFailure)
    }
}
