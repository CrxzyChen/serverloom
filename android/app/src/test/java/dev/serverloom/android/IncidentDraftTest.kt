package dev.serverloom.android

import org.junit.Assert.*
import org.junit.Test

class IncidentDraftTest {
    private val base = Incident("e/1", "private-host", "private-version", "cpu", 10000, 10000,
        false, "private-device", 99.0, 95.0, 70.0, false, planName = "private-plan")

    @Test fun scopedContextDoesNotExposeLogTextOrServerLabels() {
        val disk = base.copy(key = "e/2", rule = "disk", at = 8200)
        val history = listOf(base, disk, disk.copy(at = 8199), disk.copy(plan = "other"),
            disk.copy(hostId = "another"), disk.copy(revision = "old"), disk.copy(key = "other/1"))
        assertEquals(listOf(disk), relatedIncidents(base, history))
        assertFalse("磁盘" in incidentDraft(base))
        val text = incidentDraft(base, history, "private-token Timeout timeout\nNo space left on /private")
        assertTrue("磁盘" in text && "超时 1 行" in text && "空间不足 1 行" in text)
        assertFalse("private" in text)
        assertFalse("timeout" in text)
    }

    @Test fun chooseSixNearestEventsWithinOnePlan() {
        val local = base.copy(plan = "phone")
        val rows = (1..10).map { local.copy(key = "local-$it", at = local.at + it) }
        assertEquals(rows.take(6), relatedIncidents(local, rows.reversed() + base))
        assertEquals("", localLogCounts("  "))
    }
}
