package dev.serverloom.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Bound one Android paragraph layout even for a very long unbroken proposal.
// The UI never substitutes a preview for the exact message sent to Core.
internal fun readableSections(text: String): List<String> = buildList {
    var at = 0
    while (at < text.length) {
        var end = (at + 2048).coerceAtMost(text.length)
        if (end < text.length) {
            val line = text.lastIndexOf('\n', end - 1)
            if (line >= at + 1024) end = line + 1
            if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        }
        add(text.substring(at, end))
        at = end
    }
}

@Composable
internal fun CompleteText(text: String) {
    SelectionContainer {
        Column {
            remember(text) { readableSections(text) }.forEach { section ->
                Text(section, fontSize = 15.sp, lineHeight = 24.sp)
            }
        }
    }
}

internal data class ReplyBlock(val text: String, val language: String? = null)

// Plain Compose renderers only. Do not open HTML, remote images or links
// returned by a model. Bound layout complexity for hostile model output.
internal fun replyBlocks(raw: String): List<ReplyBlock> {
    val out = mutableListOf<ReplyBlock>()
    val content = mutableListOf<String>()
    var language: String? = null
    fun flush() {
        if (content.isNotEmpty()) out.add(ReplyBlock(content.joinToString("\n"), language))
        content.clear()
    }
    for (line in raw.lineSequence()) {
        if (out.size >= 60) return listOf(ReplyBlock(raw))
        val marker = line.trim()
        when {
            language == null &&
                marker.startsWith("```") &&
                marker.length <= 45 &&
                !marker.drop(3).contains('`') -> {
                flush()
                language = marker.drop(3).trim()
            }
            language != null && marker == "```" -> {
                flush()
                language = null
            }
            else -> content.add(line)
        }
    }
    flush()
    return out.ifEmpty { listOf(ReplyBlock(raw)) }
}

private val inlineMark = Regex("""\*\*([^*\n]{1,256})\*\*|`([^`\n]{1,256})`""")

private fun richText(text: String, accent: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    if (text.length > 18000) {
        append(text)
        return@buildAnnotatedString
    }
    for ((i, raw) in text.lineSequence().withIndex()) {
        if (i > 0) append('\n')
        val level = raw.takeWhile { it == '#' }.length
        val header = level in 1..4 && raw.getOrNull(level) == ' '
        val line =
            when {
                header -> raw.drop(level + 1)
                raw.startsWith("- ") || raw.startsWith("* ") -> "• " + raw.drop(2)
                else -> raw
            }
        if (header) pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp))
        var pos = 0
        for (match in inlineMark.findAll(line)) {
            append(line.substring(pos, match.range.first))
            if (match.groups[1] != null)
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(match.groupValues[1]) }
            else
                withStyle(SpanStyle(fontFamily = Mono, color = accent)) {
                    append(match.groupValues[2])
                }
            pos = match.range.last + 1
        }
        append(line.substring(pos))
        if (header) pop()
    }
}

@Composable
internal fun AssistantMarkup(text: String) {
    val context = LocalContext.current
    val blocks = remember(text) { replyBlocks(text) }
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        for (block in blocks) {
            if (block.language == null) {
                val accent = Accent
                val styled = remember(block.text, accent) { richText(block.text.trim('\n'), accent) }
                if (styled.isNotEmpty())
                    SelectionContainer { Text(styled, fontSize = 15.sp, lineHeight = 24.sp) }
            } else {
                val canCopy =
                    remember(block.text) { visibleText(block.text.replace("\t", " "), true) }
                Column(
                    Modifier.fillMaxWidth()
                        .background(CanvasColor, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Note(block.language.ifBlank { "代码" }, Modifier.weight(1f))
                        IconButton(
                            { copyText(context, block.text) },
                            enabled = canCopy,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, "复制代码", Modifier.size(17.dp))
                        }
                    }
                    if (!canCopy) Note("含隐藏控制字符，已暂停快捷复制。", Warning)
                    SelectionContainer {
                        Text(
                            if (canCopy) block.text else visibleControl(block.text),
                            fontFamily = Mono,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.phoneHorizontal(rememberScrollState()),
                        )
                    }
                }
            }
        }
    }
}
