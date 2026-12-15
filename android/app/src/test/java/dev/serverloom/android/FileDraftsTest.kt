package dev.serverloom.android

import org.junit.Assert.*
import org.junit.Test

class FileDraftsTest {
    @Test
    fun pagedDiffPreservesEveryCodePoint() {
        assertNull(firstDifference("等同", "等同"))
        assertEquals(FirstDifference(3, 2, 2), firstDifference("A\nB\r\n", "A\nB\n"))
        assertEquals(FirstDifference(0, 1, 1), firstDifference("🟣", "🟢"))
        assertEquals(FirstDifference(2, 1, 2), firstDifference("🟣", "🟣\n"))
        assertEquals(FirstDifference(3, 1, 4), firstDifference("abc", "abcd"))
        for (body in
            listOf("", "\n".repeat(MAX_EDIT_BYTES), "X".repeat(4095) + "🟢" + "界".repeat(20000))) {
            val offsets = reviewOffsets(body)
            assertEquals(0, offsets.first())
            val pages = offsets.mapIndexed { i, start ->
                body.substring(start, offsets.getOrNull(i + 1) ?: body.length)
            }
            assertEquals(body, pages.joinToString(""))
            assertTrue(
                pages.all {
                    it.length <= 4097 &&
                        it.count { ch -> ch == '\n' } <= 80 &&
                        it == it.toByteArray().decodeToString()
                }
            )
        }
    }

    private val entry = Entry("demo.txt", "file", 3, 1000, "600", "r1")
    private val host = Binding("server1", "v1")
    private val edit = FileChange(FileAction.Edit, host, "/demo", entry, "abc")

    private fun draft() = LocalDraft.capture(newId(), "test", edit.copy(content = "def"))

    @Test
    fun exactTargetAndBaselineRequired() {
        val row = draft()
        assertEquals(DraftMatch.Restore, row.compare(edit))
        assertEquals(edit.copy(content = "def"), row.populate(edit))
        assertNull(row.populate(edit.copy(content = "unsaved")))
        assertEquals(DraftMatch.Applied, row.compare(edit.copy(before = "def", content = "def")))
        for (alien in
            listOf(
                edit.copy(dir = "/other"),
                edit.copy(host = host.copy(revision = "v2")),
                edit.copy(host = host.copy(id = "other")),
                edit.copy(name = "else"),
                edit.copy(kind = FileAction.Rename),
            )) {
            assertEquals(DraftMatch.Unrelated, row.compare(alien))
            assertNull(row.populate(alien))
        }
    }

    @Test
    fun modifiedBaseCanOnlyBeSavedAsNewFile() {
        val row = draft()
        for (changed in
            listOf(
                edit.copy(before = "abd", content = "abd"),
                edit.copy(original = entry.copy(revision = "another")),
            )) {
            assertEquals(DraftMatch.Changed, row.compare(changed))
            val copy = requireNotNull(row.populate(changed))
            assertEquals(FileAction.Create, copy.kind)
            assertEquals("demo.txt.recovered", copy.name)
            assertNull(copy.original)
            assertEquals("def", copy.content)
            assertEquals("", copy.before)
        }
    }

    @Test
    fun newDocsAndEmptyEditsHaveDistinctSemantics() {
        val blank = FileChange(FileAction.Create, host, "/demo")
        val new = blank.copy(name = "new.txt", content = "内容")
        val row = LocalDraft.capture(newId(), "test", new)
        assertEquals(new, row.populate(blank))
        assertNull(row.populate(blank.copy(name = "different.txt")))
        assertNull(row.populate(edit))
        assertEquals(
            "",
            LocalDraft.capture(newId(), "test", edit.copy(content = "")).populate(edit)?.content,
        )
        for (invalid in
            listOf(
                edit,
                blank,
                new.copy(name = "../a"),
                new.copy(content = "0".repeat(MAX_EDIT_BYTES + 1)),
                new.copy(content = "nul\u0000"),
            )) {
            assertTrue(runCatching { LocalDraft.capture(newId(), "test", invalid) }.isFailure)
        }
    }
}
