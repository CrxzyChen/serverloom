package dev.serverloom.android

internal enum class Access(val title: String) {
    Isolated("仅对话"),
    Monitor("只读巡检"),
    Confirm("逐次审批"),
}

internal data class AssistantOptions(
    val model: String = "",
    val plan: Boolean = false,
    val effort: String = "",
    val fast: Boolean = false,
    val ordinary: String = "",
) {
    fun thinking(next: String): AssistantOptions = copy(
        effort = next,
        ordinary = if (next == "persistent") {
            if (effort == "persistent") ordinary else effort
        } else next,
    )
}

internal data class ThinkingMenu(
    val efforts: List<String> = emptyList(),
    val defaultEffort: String = "",
    val fast: Boolean = false,
) {
    fun permits(options: AssistantOptions) =
        (options.effort.isEmpty() || options.effort in efforts) && (!options.fast || fast)
}

internal fun effortName(level: String) = when (level) {
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "xhigh" -> "超高"
    "max" -> "最高"
    "ultra" -> "Ultra"
    "persistent" -> "Persistent"
    else -> "模型默认"
}

// A one-turn request only. Never serialize this or treat it as authority.
internal data class InspectionRequest(
    val alias: String,
    val current: Boolean = true,
    val history: Boolean = true,
    val metric: String = "disk",
    val hours: Int = 6,
    val share: Boolean = false,
    val objective: Boolean = false,
) {
    fun valid(targets: DiagnosticTargets) = alias in targets.aliases && (current || history) &&
        (!objective || (targets.access == Access.Monitor && targets.targets.size == 1)) &&
        defaults.any { it.id == metric } && hours in listOf(1, 6, 24)
}

internal class InspectionPreview(
    val goal: String,
    val model: String,
    val prompt: String,
    val host: Host,
    val alias: String,
    val rules: List<String>,
    val seconds: Long,
    val objective: Boolean = false,
)

internal fun quoteText(turns: List<Exchange>) =
    turns.joinToString("\n") { "用户：${it.prompt}\n助手：${it.answer}" }

internal data class QuestionField(
    val id: String, val header: String, val text: String, val options: List<String>,
    val descriptions: List<String>, val other: Boolean,
)
internal class DiagnosticQuestion(val goal: String, val ticket: String, val fields: List<QuestionField>)


internal class DiagnosticPlan(val parent: String, val text: String, val discussion: Discussion)

internal data class DiagnosticTargets(
    val targets: List<Binding> = emptyList(),
    val access: Access = Access.Isolated,
) {
    init {
        require((access == Access.Isolated) == targets.isEmpty())
        require(targets.size <= 8 && targets.distinctBy { it.id }.size == targets.size)
    }

    val aliases
        get() = targets.indices.map { "S${it+1}" }

    fun effective(plan: Boolean) =
        if (plan && access == Access.Confirm) copy(access = Access.Monitor) else this

    fun host(alias: String, hosts: List<Host>): Host {
        val index = aliases.indexOf(alias)
        return targets.getOrNull(index)?.find(hosts) ?: error("目标未获授权或连接信息已变更")
    }
}

// Only match literal IPv4 addresses. Never resolve DNS or consult a model to choose a host.
private fun ipv4(value: String): Boolean {
    val prefix = value.endsWith('.')
    val parts = value.removeSuffix(".").split('.')
    return (if (prefix) parts.size in 1..3 else parts.size == 4) &&
        parts.all { part ->
            val number = part.toIntOrNull()
            number in 0..255 && number.toString() == part
        }
}

internal fun List<Host>.assistantMatches(input: String): List<Host> {
    val query = input.trim()
    if (query.isEmpty()) return this
    if (ipv4(query))
        return filter { h ->
            if (query.endsWith('.'))
                h.host.startsWith(query) && !h.host.endsWith('.') && ipv4(h.host)
            else h.host == query
        }
    return filter {
        it.name.contains(query, true) ||
            it.group.contains(query, true) ||
            it.host.contains(query, true)
    }
}

private val addressMention =
    Regex(
        """(?i)(?<![0-9A-Za-z_.:])((?:IP\s*(?:地址)?|地址)\s*(?:以|为|是|[:：])?\s*|以\s*)?""" +
            """[\x60“"]?([0-9]{1,3}(?:\.[0-9]{1,3}){0,3}\.?)(?![0-9A-Za-z_.%])[\x60”"]?""" +
            """(\s*(?:开头|打头|为前缀)(?:的)?(?:那台|这台)?(?:服务器|主机)?)?"""
    )

private fun MatchResult.address(text: String): String? {
    val raw = groupValues[2]
    val prefix = groups[3] != null
    val value = if (prefix && !raw.endsWith('.') && raw.count { it == '.' } < 3) "$raw." else raw
    if (!ipv4(value)) return null
    // A numbered list, an SSH port or a percentage isn't an address hint.
    if (
        value.endsWith('.') &&
            !prefix &&
            groups[1] == null &&
            text.trim() != this.value &&
            !text.substring(range.last + 1).trimStart().startsWithHostWord()
    )
        return null
    return value
}

private fun String.startsWithHostWord() =
    listOf("那台", "这台", "主机", "服务器", "的主机", "的服务器").any(::startsWith)

// Hints come exclusively from the user's own text. A hint is a local search filter,
// never a binding. A second distinct address makes the single-host shortcut ambiguous.
internal fun inspectionAddress(text: String): String? {
    val mentions = addressMention.findAll(text).mapNotNull { it.address(text) }
    return mentions.distinct().take(2).toList().singleOrNull()
}

private val diskQuestion = Regex("磁盘|硬盘|空间不足|分区|disk", RegexOption.IGNORE_CASE)

internal fun inspectionQuestion(draft: String, chat: Discussion): String {
    val text = draft.trim()
    val address = inspectionAddress(text)
    val question =
        if (address == null) text
        else
            addressMention
                .replace(text) {
                    if (it.address(text) == address) " S1 " else it.value
                }
                .trim()
    // A follow-up can be just the address. Reuse the topic, never previous
    // messages or tool results from the unbound conversation.
    if (question.isEmpty() || question.trimEnd('。', '！', '，') == "S1") {
        return if (chat.turns.takeLast(2).any { diskQuestion.containsMatchIn(it.prompt) })
            "请核对 S1 的磁盘使用率和近 6 小时趋势，说明哪些信息还需核实。"
        else "请根据 S1 的巡检结果分析异常，区分当前读数、旧数据和缺测。"
    }
    return question
}
