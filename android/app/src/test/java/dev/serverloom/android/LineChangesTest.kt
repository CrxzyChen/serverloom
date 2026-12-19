package dev.serverloom.android

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class LineChangesTest {
    @Test fun tracksSeparatedChangesAndNewlineOnlyEdits() {
        assertTrue(lineChanges("", "").isEmpty())
        val ranges = lineChanges("a\r\nb\nc\n", "a\nb\nc")
        assertEquals(listOf(1, 3), ranges.map { it.old.line })
        assertEquals(3, ranges.first().old.end)
        assertEquals(2, ranges.first().new.end)
        assertEquals(0, lineChanges("", "中文\n").single().old.count)
        assertEquals(0, lineChanges("text", "").single().new.count)
        assertTrue(lineChanges("x\n".repeat(20000), "y\n".repeat(20000)).single().grouped)
    }

    @Test fun applyingTheMarkedRangesReproducesTheReviewedText() {
        val r = Random(21)
        fun sample() = List(r.nextInt(0, 28)) {
            listOf("\n", "a\r\n", "b\n", "中文🙂", "z", "\uFEFF").random(r)
        }.joinToString("")
        repeat(300) {
            val before = sample()
            val after = sample()
            var restored = before
            for ((old, new) in lineChanges(before, after).asReversed()) {
                restored = restored.replaceRange(old.start, old.end, after.substring(new.start, new.end))
            }
            assertEquals(after, restored)
        }
    }
}
