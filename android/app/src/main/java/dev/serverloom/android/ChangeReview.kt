package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal data class FirstDifference(val offset: Int, val line: Int, val column: Int)

// Count Unicode code points instead of UTF-16 units. Preserve the actual
// line endings so the preview also locates CRLF, BOM and final-newline edits.
internal fun firstDifference(before: String, after: String): FirstDifference? {
    var line = 1
    var column = 1
    var at = 0
    while (at < before.length && at < after.length) {
        val point = before.codePointAt(at)
        if (point != after.codePointAt(at)) break
        if (point == 10) {
            line++
            column = 1
        } else column++
        at += Character.charCount(point)
    }
    if (at == before.length && at == after.length) return null
    return FirstDifference(at, line, column)
}

// Limit both glyph count and layout height on older Android versions. The
// pages cover the exact input without losing surrogate pairs or line breaks.
internal fun reviewOffsets(body: String): List<Int> = buildList {
    add(0)
    var lines = 0
    var i = 0
    while (i < body.length) {
        val c = body.codePointAt(i)
        if (c == 10) lines++
        i += Character.charCount(c)
        if (i < body.length && (lines >= 80 || i - last() >= 4096)) {
            add(i)
            lines = 0
        }
    }
}

private fun String.characterAt(offset: Int): String =
    when (getOrNull(offset)) {
        null -> "文件结尾"
        '\n' -> "换行"
        '\r' -> "回车"
        '\t' -> "制表符"
        ' ' -> "空格"
        '\uFEFF' -> "BOM"
        else -> "「" + substring(offset, offset + Character.charCount(codePointAt(offset))) + "」"
    }

@Composable
internal fun ChangeReview(edit: FileChange) {
    val replace = edit.kind == FileAction.Edit
    val diff = remember(edit) { if (replace) firstDifference(edit.before, edit.content) else null }
    val changes = remember(edit) {
        if (replace) lineChanges(edit.before, edit.content) else emptyList()
    }
    var selected by remember(edit) { mutableIntStateOf(0) }
    val change = changes.getOrNull(selected)
    if (diff != null) {
        Note(
            "首处差异 · 第 ${diff.line} 行，第 ${diff.column} 列 · ${edit.before.characterAt(diff.offset)} → ${edit.content.characterAt(diff.offset)}",
            Accent,
        )
        if (changes.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ selected-- }, enabled = selected > 0) { Text("上一处") }
                Note("变更 ${selected + 1} / ${changes.size}")
                TextButton({ selected++ }, enabled = selected < changes.lastIndex) { Text("下一处") }
            }
        }
        if (change?.grouped == true) Note("变更范围较大，已合并标记。请逐页核对完整内容。", Warning)
        ReviewSide(edit.before, "原文", change?.old, false, diff.offset.takeIf { selected == 0 })
    }
    ReviewSide(edit.content, "写入内容 · ${edit.bytes.sizeLabel()}", change?.new, true,
        diff?.offset?.takeIf { selected == 0 })
}

@Composable
private fun ReviewSide(body: String, label: String, span: ChangedLines?, updated: Boolean, focus: Int?) {
    val offset = focus ?: span?.start
    val starts = remember(body) { reviewOffsets(body) }
    val first = remember(starts, offset) { starts.indexOfLast { it <= (offset ?: 0) } }
    var page by remember(body, span) { mutableIntStateOf(first) }
    val color = if (updated) Accent else Warning
    val title = if (span == null) label else "$label · " + span.label()
    Text(
        if (starts.size == 1) title else "$title · ${page+1} / ${starts.size} 页",
        color = color,
        fontSize = 13.sp,
    )
    if (starts.size > 1) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton({ page-- }, enabled = page > 0) { Text("上一页") }
            if (offset != null)
                TextButton({ page = first }, enabled = page != first) { Text("回到变更") }
            TextButton({ page++ }, enabled = page + 1 < starts.size) { Text("下一页") }
        }
    }
    val start = starts[page]
    val end = starts.getOrNull(page + 1) ?: body.length
    val content =
        remember(body, start, end, span, color) {
            buildAnnotatedString {
                append(body.substring(start, end).ifEmpty { "〔空文件〕" })
                if (span != null && span.start < span.end && span.start < end && start < span.end) {
                    addStyle(
                        SpanStyle(
                            color = color,
                            background = color.copy(alpha = .15f),
                            fontWeight = FontWeight.Bold,
                        ),
                        maxOf(start, span.start) - start,
                        minOf(end, span.end) - start,
                    )
                }
            }
        }
    SelectionContainer { Text(content, fontFamily = Mono, fontSize = 14.sp) }
}
