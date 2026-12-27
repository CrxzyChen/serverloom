package dev.serverloom.android

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class AssistantUsageTest {
    private val time = Instant.parse("2026-12-27T18:15:00Z").toEpochMilli()
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test fun unavailableAbsentAndZeroAreDifferent() {
        val missing = PlanQuota().display(time, zone)
        val failed = PlanQuota(unavailable = true).display(time, zone)
        assertNotEquals(missing, failed)
        assertFalse("%" in missing.text || "%" in failed.text)
        assertNull(missing.nextReset)
        val denied = PlanQuota(allowed = false).display(time, zone)
        assertTrue("不允许" in denied.text && "%" !in denied.text)
        val onlySecondary = PlanQuota(secondary = QuotaWindow(0, null, null)).display(time, zone)
        assertEquals("附加额度 · 剩余 0%", onlySecondary.text)
        assertNull(onlySecondary.nextReset)
        assertFalse("不允许" in onlySecondary.text)
    }

    @Test fun windowsExpireIndependentlyWithoutImplyingAnAllowance() {
        val first = time + 60_000
        val second = time + 120_000
        val quota = PlanQuota(QuotaWindow(0, 300, first), QuotaWindow(100, 10080, second), false)
        val fresh = quota.display(time, zone)
        assertEquals(first, fresh.nextReset)
        assertTrue("主额度 · 5 小时 · 剩余 0%" in fresh.text)
        assertTrue("附加额度 · 7 天 · 剩余 100%" in fresh.text)
        assertTrue("2026-12-28 02:16" in fresh.text)
        assertTrue("不允许" in fresh.text)
        val half = quota.display(first, zone)
        assertEquals(second, half.nextReset)
        assertTrue("已到重置时间" in half.text)
        assertTrue("剩余 100%" in half.text)
        assertFalse("剩余 0%" in half.text || "不允许" in half.text)
        val expired = quota.display(second, zone)
        assertFalse("%" in expired.text || "不允许" in expired.text)
        assertNull(expired.nextReset)
    }

    @Test fun shortestKnownResetWinsWithoutHidingUndatedReadings() {
        val first = QuotaWindow(4, 45, time + 10)
        val other = QuotaWindow(36, null, time + 1)
        assertEquals(time + 1, PlanQuota(first, other).display(time, zone).nextReset)
        val undated = PlanQuota(first.copy(reset = null), other).display(time + 1, zone)
        assertTrue("45 分钟 · 剩余 4%" in undated.text)
        assertFalse("36%" in undated.text)
        assertNull(undated.nextReset)
    }
}
