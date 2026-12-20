package dev.serverloom.android

import org.junit.Assert.*
import org.junit.Test

class BetaTwoPolicyTest {
    @Test
    fun boundedLiteralEditing() {
        assertEquals("甲.{2}甲", replaceLiteral("甲.*甲", ".*", ".{2}"))
        assertEquals("", replaceLiteral("AAAA", "AA", ""))
        assertEquals("ABC", replaceLiteral("ABC", "Ab", "x"))
        assertNull(replaceLiteral("abc", "", "x"))
        assertNull(replaceLiteral("A".repeat(MAX_EDIT_BYTES), "A", "AB"))
        assertNull(replaceLiteral("X".repeat(90000), "X", "界"))
        assertEquals(
            "A".repeat(MAX_EDIT_BYTES),
            replaceLiteral("X".repeat(MAX_EDIT_BYTES), "X", "A"),
        )
    }

    @Test
    fun untrustedDocumentsStayPlainText() {
        val text = "第一段\n```sh\necho demo\nprintf 'ok'\n```\n**最后**"
        val blocks = replyBlocks(text)
        assertEquals(3, blocks.size)
        assertEquals(ReplyBlock("echo demo\nprintf 'ok'", "sh"), blocks[1])
        assertNull(blocks.last().language)
        assertEquals("pending", replyBlocks("```\npending").single().text)
        assertEquals(1, replyBlocks("```\nx\n```\n".repeat(1000)).size)
        assertEquals("正常文本", attachmentText("正常文本".toByteArray()))
        for (invalid in
            listOf(
                byteArrayOf(0),
                byteArrayOf(-1),
                "x".repeat(32769).toByteArray(),
                "-----BEGIN OPENSSH PRIVATE KEY-----".toByteArray(),
            )) {
            assertTrue(runCatching { attachmentText(invalid) }.isFailure)
        }
        assertFalse(
            safeShare("-----BEGIN RSA PRIVATE KEY-----\nnever-share\n").contains("never-share")
        )
        assertEquals(
            "ok\n〔敏感行已隐藏〕\n〔敏感行已隐藏〕",
            safeShare("ok\nAuthorization: bearer test\napi_key=TEST"),
        )
        assertFalse(visibleText("x\u202Ered", true))
    }

    @Test
    fun scopesAndHistoryAreBounded() {
        val host = Host(name = "local", host = "example.invalid")
        val scope = DiagnosticTargets(listOf(host.binding()), Access.Confirm)
        assertSame(host, scope.host("S1", listOf(host)))
        assertTrue(runCatching { scope.host("S2", listOf(host)) }.isFailure)
        assertTrue(
            runCatching { scope.host("S1", listOf(host.copy(revision = newId()))) }.isFailure
        )
        assertEquals(Access.Monitor, scope.effective(true).access)
        assertTrue(runCatching { DiagnosticTargets(scope.targets, Access.Isolated) }.isFailure)
        assertTrue(
            runCatching { DiagnosticTargets(scope.targets + scope.targets, Access.Monitor) }.isFailure
        )
        var conversation = Discussion(targets = scope)
        repeat(35) { conversation = conversation.append("prompt $it", "answer $it") }
        assertEquals(20, conversation.turns.size)
        assertEquals("prompt 15", conversation.title)
        var data = AssistantBook()
        repeat(32) { data = data.save(conversation.copy(id = "id-$it")) }
        assertEquals(30, data.history.size)
        repeat(205) { data = data.log(Decision.of(host, "shell", "denied", "not stored $it")) }
        assertEquals(200, data.audit.size)
        assertFalse(data.audit.toString().contains("not stored"))
        assertEquals(64, data.audit.first().digest.length)
    }
}
