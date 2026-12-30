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
    else -> level.ifBlank { "模型默认" }
}

/** A conversation contract, with no credentials or implicit approval. */
internal data class DiagnosticLimits(
    val calls: Int = 24,
    val toolSeconds: Int = 30,
    val approvalSeconds: Int = 120,
    val allowWait: Boolean = false,
) {
    init {
        require(calls in 1..MAX_DIAGNOSTIC_CALLS)
        require(toolSeconds in 1..600 && approvalSeconds in 1..600)
    }
    fun fits(targets: DiagnosticTargets, planRoot: Boolean): Boolean =
        !allowWait || !planRoot && targets.access == Access.Monitor && targets.targets.size == 1
}

internal enum class Continuation { Follow, Branch, Objective, Compact }

internal data class RunPage(
    val discussion: Discussion, val index: Int, val model: String, val usage: String,
    val lines: List<String>, val earlier: Int,
)

internal data class ReadingEvidence(
    val title: String, val text: String, val hosts: List<Binding> = emptyList(),
) {
    init { require(title.isNotBlank() && text.isNotBlank() && text.length <= 30_000) }
    fun matches(target: DiagnosticTargets) = target.targets == hosts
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
    val automatic: Boolean = true,
    val currentReads: Int = 1,
    val historyReads: Int = 1,
    val currentShares: Int = 1,
    val historyShares: Int = 1,
    val seconds: Int = 120,
) {
    val reads get() = if (!automatic) 0 else (if (current) currentReads else 0) + (if (history) historyReads else 0)
    val shares get() = if (!automatic || !share) 0 else (if (current) currentShares else 0) + (if (history) historyShares else 0)
    fun valid(targets: DiagnosticTargets, budget: Int = 24) = alias in targets.aliases && (current || history) &&
        (!objective || (targets.access == Access.Monitor && targets.targets.size == 1)) &&
        (automatic || objective && !share) && seconds in 1..600 &&
        budget in 1..MAX_DIAGNOSTIC_CALLS && currentReads in 1..budget && historyReads in 1..budget &&
        currentShares in 0..currentReads && historyShares in 0..historyReads && reads <= budget &&
        (!share || shares in 1..reads) && defaults.any { it.id == metric } && hours in listOf(1, 6, 24)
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
    val fork: Boolean = false,
    val calls: Int = 24,
    val allowWait: Boolean = false,
)

internal fun quoteText(turns: List<Exchange>) =
    turns.joinToString("\n") { "用户：${it.prompt}\n助手：${it.answer}" }

internal data class QuestionField(
    val id: String, val header: String, val text: String, val options: List<String>,
    val descriptions: List<String>, val other: Boolean,
)
internal class DiagnosticQuestion(val goal: String, val ticket: String, val fields: List<QuestionField>, val blocking: Boolean = true)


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

// Only used after an explicit local inspection. Do not infer a task from an
// address or from another conversation. Never relabel an unrelated target as S1.
internal fun inspectionQuestion(draft: String, selected: Host): String {
    val text = draft.trim()
    val address = inspectionAddress(text) ?: return text
    if (listOf(selected).assistantMatches(address).isEmpty()) return text
    return addressMention
        .replace(text) { if (it.address(text) == address) " S1 " else it.value }
        .trim()
}

internal fun inspectionEvidence(target: Binding, readings: String) =
    ReadingEvidence("S1 · 手动采样和缺测项", "S1\n$readings", listOf(target))
