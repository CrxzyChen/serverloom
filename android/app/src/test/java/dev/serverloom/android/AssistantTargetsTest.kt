package dev.serverloom.android

import org.junit.Assert.*
import org.junit.Test

class AssistantTargetsTest {
    @Test
    fun distinguishLowSpaceFromGenericFailureWithoutSharingFreeText() {
        val fault = Status("fault", "磁盘余量不足，采集已暂停", at = 1000)
        val report = diagnostic(fault, defaults, 1001)
        assertTrue("采集器报告磁盘余量不足" in report)
        assertTrue("缺测" in report)
        val untrusted = diagnostic(fault.copy(detail = fault.detail + " /private"), defaults, 1001)
        assertFalse("磁盘余量不足" in untrusted || "private" in untrusted)
    }

    @Test
    fun onlyRecognizeUnambiguousAddressHints() {
        for (prompt in
            listOf(
                "80.",
                "80开头的",
                "帮我查80.开头那台服务器的磁盘",
                "IP 地址以 `80.` 开头的那台服务器",
                "看下 IP：80. 的主机",
                "看看 80. 那台",
                "80.开头，IP 为 80.",
            )) assertEquals(prompt, "80.", inspectionAddress(prompt))
        assertEquals("80.10.", inspectionAddress("IP 以 80.10 开头那台"))
        assertEquals("80.10.20.", inspectionAddress("以 80.10.20. 打头的主机"))
        assertEquals("80.10.20.30", inspectionAddress("查下 80.10.20.30:2200 的磁盘"))
        for (prompt in
            listOf(
                "用量达到80%，磁盘还有20.5 GiB",
                "端口 80. 查看日志",
                "1. 检查磁盘\n2. 记录时间",
                "升级至 v0.11.0-beta.9",
                "80.10.20.30.example.test",
                "300.开头",
                "01.开头",
                "80.10.20.300",
                "80.1.2.3.4",
                "查80.开头和180.开头的两台服务器",
                "查 80.1.2.3 与 80.1.2.30",
            )) assertNull(prompt, inspectionAddress(prompt))
    }

    @Test
    fun filterUsesOnlyTheLiteralAddressForIpv4AndPrefix() {
        val a = Host(name = "Edge-A", host = "80.1.2.3", user = "demo")
        val b = Host(name = "B", host = "80.1.2.30")
        val c = Host(name = "C", host = "80.10.2.3", group = "Group")
        val hosts =
            listOf(
                a,
                b,
                c,
                Host(name = "80.1.2.3", host = "180.1.2.3", port = 80),
                Host(name = "D", host = "10.80.1.2", user = "80.1.2.3", group = "80."),
                Host(name = "E", host = "80.foo.invalid"),
                Host(name = "F", host = "80.0.0.256"),
                Host(name = "G", host = "2001:db8::1"),
            )
        assertEquals(listOf(a, b, c), hosts.assistantMatches(" 80. "))
        assertEquals(listOf(a, b), hosts.assistantMatches("80.1."))
        assertEquals(listOf(a), hosts.assistantMatches("80.1.2.3"))
        assertEquals(listOf(c), hosts.assistantMatches("group"))
        assertEquals(listOf(a), hosts.assistantMatches("edge"))
        assertEquals(listOf(hosts.last()), hosts.assistantMatches("DB8::"))
        assertTrue(hosts.assistantMatches("81.").isEmpty())
        assertSame(hosts, hosts.assistantMatches(" "))
    }

    @Test
    fun carryOnlyTheEditedQuestionOrTheDiskTopicAcrossScopes() {
        val chat = Discussion().append("private-note 磁盘空间不足", "请确认主机")
        assertEquals("检查 S1 的磁盘", inspectionQuestion("检查80.开头那台主机的磁盘", chat))
        assertEquals("检查 S1 的CPU", inspectionQuestion("检查80.1.2.3的CPU", chat))
        assertEquals("用量 80%", inspectionQuestion("用量 80%", chat))
        val comparison = "对比 80.1.2.3 与 80.1.2.4"
        assertEquals(comparison, inspectionQuestion(comparison, chat))
        for (reply in listOf("", "IP 地址以 `80.` 开头的那台服务器", "80开头的", "80.")) {
            val text = inspectionQuestion(reply, chat)
            assertTrue("S1" in text && "磁盘" in text && "6 小时" in text)
            assertFalse("80." in text || "private-note" in text || "请确认主机" in text)
        }
        assertFalse("磁盘" in inspectionQuestion("", Discussion().append("查主机", "磁盘空间不足")))
    }
}
