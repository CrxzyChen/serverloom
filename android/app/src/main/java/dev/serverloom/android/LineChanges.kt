package dev.serverloom.android

internal data class ChangedLines(val line: Int, val count: Int, val start: Int, val end: Int) {
    fun label() = when (count) {
        0 -> "第 ${line} 行位置 · 无内容"
        1 -> "第 ${line} 行"
        else -> "第 $line–${line + count - 1} 行"
    }
}

internal data class LineChange(val old: ChangedLines, val new: ChangedLines, val grouped: Boolean = false)

// Retain actual terminators, including CRLF and the missing newline at EOF.
// Offsets point into the reviewed strings, never into a normalized copy.
private class Lines(val body: String) {
    val offsets = IntArray(body.count { it == '\n' } + if (body.isEmpty() || body.endsWith('\n')) 1 else 2)
    val size get() = offsets.lastIndex

    init {
        var n = 0
        body.forEachIndexed { i, c -> if (c == '\n') offsets[++n] = i + 1 }
        offsets[size] = body.length
    }

    fun same(at: Int, other: Lines, there: Int): Boolean {
        val length = offsets[at + 1] - offsets[at]
        return length == other.offsets[there + 1] - other.offsets[there] &&
            body.regionMatches(offsets[at], other.body, other.offsets[there], length)
    }

    fun range(from: Int, until: Int) = ChangedLines(from + 1, until - from, offsets[from], offsets[until])
}

/** Bounded LCS for local edits. A large middle is grouped, never omitted. */
internal fun lineChanges(before: String, after: String): List<LineChange> {
    if (before == after) return emptyList()
    val a = Lines(before)
    val b = Lines(after)
    var head = 0
    while (head < minOf(a.size, b.size) && a.same(head, b, head)) head++
    var endA = a.size
    var endB = b.size
    while (endA > head && endB > head && a.same(endA - 1, b, endB - 1)) {
        endA--
        endB--
    }
    val width = endB - head + 1
    val cells = (endA - head + 1L) * width
    if (head == endA || head == endB || cells > 250000) {
        return listOf(LineChange(a.range(head, endA), b.range(head, endB),
            head != endA && head != endB && cells > 250000))
    }
    val table = IntArray(cells.toInt())
    fun index(i: Int, j: Int) = (i - head) * width + (j - head)
    for (i in endA - 1 downTo head) for (j in endB - 1 downTo head) {
        val k = index(i, j)
        table[k] = if (a.same(i, b, j)) 1 + table[k + width + 1]
        else maxOf(table[k + width], table[k + 1])
    }
    return buildList {
        var i = head
        var j = head
        while (i < endA || j < endB) {
            if (i < endA && j < endB && a.same(i, b, j)) {
                i++
                j++
                continue
            }
            val from = i
            val to = j
            while (i < endA || j < endB) {
                if (i < endA && j < endB && a.same(i, b, j)) break
                if (j == endB || i < endA && table[index(i + 1, j)] >= table[index(i, j + 1)]) i++
                else j++
            }
            add(LineChange(a.range(from, i), b.range(to, j)))
        }
    }
}
