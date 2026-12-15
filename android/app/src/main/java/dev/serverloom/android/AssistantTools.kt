package dev.serverloom.android

import kotlinx.coroutines.*
import mobilecore.Link
import org.json.JSONArray
import org.json.JSONObject

internal enum class ConsentKind {
    Execute,
    Read,
    Share,
    Question,
}

internal class Consent(
    val kind: ConsentKind,
    val title: String,
    val content: String,
    val target: Host? = null,
    val options: List<String> = emptyList(),
) {
    val response = CompletableDeferred<String?>()
}

internal fun visibleText(value: String, allowLines: Boolean): Boolean =
    value.codePoints().allMatch { c ->
        (allowLines && c == 10) ||
            Character.getType(c) !in
                listOf(
                    Character.CONTROL.toInt(),
                    Character.FORMAT.toInt(),
                    Character.LINE_SEPARATOR.toInt(),
                    Character.PARAGRAPH_SEPARATOR.toInt(),
                    Character.SURROGATE.toInt(),
                )
    }

private val sensitiveFiles =
    Regex(
        """(?i)(?:^|/)(?:\.ssh|\.aws|\.gnupg|\.kube|\.codex|\.env(?:\.[^/]*)?|\.netrc|\.docker|auth\.json|credentials|shadow|gshadow|id_(?:rsa|dsa|ecdsa|ed25519)|[^/]*\.(?:pem|key|p12|pfx|jks))(?:/|$)"""
    )

internal data class ApprovedAction(
    val tool: String,
    val alias: String,
    val body: String,
    val metric: String = "",
    val hours: Int = 0,
) {
    val title
        get() =
            when (tool) {
                "servers_exec" -> "SSH 命令"
                "servers_files_list" -> "列出目录"
                "servers_file_read" -> "预览文本"
                else -> if (body == "history") "查询历史" else "查询状态"
            }

    companion object {
        fun read(scope: CoreScope, tool: String, args: JSONObject): ApprovedAction {
            require(scope.access != Access.Isolated)
            val alias = args.opt("id") as? String ?: error("无目标")
            require(alias in scope.aliases)
            val keys = args.keys().asSequence().toSet()
            if (tool == "servers_monitor_query") {
                return when (args.opt("op")) {
                    "status" -> {
                        require(keys == setOf("id", "op"))
                        ApprovedAction(tool, alias, "status")
                    }
                    "history" -> {
                        require(keys.all { it in listOf("id", "op", "metric", "hours") })
                        val metric = args.getString("metric")
                        val hours = if (args.has("hours")) args.get("hours") as Int else 1
                        require(defaults.any { it.id == metric } && hours in listOf(1, 6, 24))
                        ApprovedAction(tool, alias, "history", metric, hours)
                    }
                    else -> error("未知指标请求")
                }
            }
            require(
                scope.access == Access.Confirm &&
                    tool in listOf("servers_exec", "servers_files_list", "servers_file_read")
            )
            val exec = tool == "servers_exec"
            val key = if (exec) "command" else "path"
            require(keys == setOf("id", key))
            val body = args.get(key) as String
            require(body.isNotBlank() && body.toByteArray().size <= 4096 && visibleText(body, exec))
            if (!exec) {
                require(body.startsWith("/") && !sensitiveFiles.containsMatchIn(body))
                require(
                    (body == "/" && tool == "servers_files_list") ||
                        body.drop(1).split("/").none { it.isEmpty() || it == "." || it == ".." }
                )
            }
            return ApprovedAction(tool, alias, body)
        }
    }
}

internal fun attachmentText(bytes: ByteArray): String {
    require(bytes.size in 1..32768 && 0.toByte() !in bytes) { "请选择非空且不超过 32 KiB 的 UTF-8 文本" }
    val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
    require(!text.isNullOrBlank() && !text.contains("PRIVATE KEY-----", ignoreCase = true)) {
        "无法附加空白、私钥或非 UTF-8 文本"
    }
    return text
}

// A first pass to reduce accidental disclosure. The user must still review
// the entire outbound result, including paths and operational information.
internal fun safeShare(value: String): String {
    if (
        Regex("""-----BEGIN [^-]*PRIVATE KEY-----""", RegexOption.IGNORE_CASE)
            .containsMatchIn(value)
    )
        return "检测到私钥内容，已阻止回传原文"
    val redacted =
        value.replace(
            Regex(
                """(?im)^.*(?:authorization\b|cookie\b|password\b|api[_-]?key\b|secret\b|access[_-]?token\b|refresh[_-]?token\b|bearer\s+|sk-[A-Za-z0-9_-]{12,}).*$"""
            ),
            "〔敏感行已隐藏〕",
        )
    return buildString {
        redacted.codePoints().forEach { c ->
            when {
                c == 10 -> append('\n')
                c == 9 -> append("    ")
                Character.getType(c) in
                    listOf(
                        Character.CONTROL.toInt(),
                        Character.FORMAT.toInt(),
                        Character.LINE_SEPARATOR.toInt(),
                        Character.PARAGRAPH_SEPARATOR.toInt(),
                    ) -> append("〔U+${c.toString(16)}〕")
                else -> appendCodePoint(c)
            }
        }
    }
        .let { if (it.length > 24576) it.take(24576) + "\n〔仅展示并分享以上部分〕" else it }
}

internal fun historySummary(metric: Metric, curve: Curve): String {
    val points = curve.points.filter { it.value != null }
    val last = points.lastOrNull()
    val peak = points.maxByOrNull { it.peak ?: it.value!! }
    val missing = curve.points.count { it.value == null || it.interrupted }
    return buildString {
        appendLine(
            "${metric.label}  ${curve.from.moment(true)} 至 ${curve.to.moment(true)}，每段 ${curve.step} 秒"
        )
        appendLine("有效 ${points.size} 段，含缺测或中断 ${missing} 段。")
        if (last != null && peak != null) {
            appendLine(
                "末次 ${metric.display(last.value)}，分段均值 ${metric.display(points.map{it.value!!}.average())}"
            )
            appendLine(
                "峰值 ${metric.display(peak.peak ?: peak.value)}，所在时段 ${peak.time.moment(true)}。"
            )
            append(
                "本机阈值 ${metric.display(metric.high)}，分段均值达到阈值 ${points.count{it.value!!>=metric.high}} 段。"
            )
        }
    }
}

internal class AssistantTools(
    private val vm: LoomModel,
    private val scope: CoreScope,
    private val active: () -> Boolean,
    private val consent: suspend (Consent) -> String?,
    private val audit: suspend (Decision) -> Unit,
    private val status: (String) -> Unit,
) {
    private fun verify() {
        check(
            active() &&
                vm.interactive &&
                vm.page == Page.Assistant &&
                !vm.writing &&
                scope.targets.all { it.find(vm.inventory.hosts) != null }
        ) {
            "操作已失效，请重新确认目标"
        }
    }

    suspend fun handle(params: JSONObject): JSONObject {
        verify()
        val name = params.getString("tool")
        val args = params.getJSONObject("arguments")
        if (name == "servers_list" && scope.access != Access.Isolated && args.length() == 0)
            return toolAnswer(
                true,
                obj("servers" to JSONArray(scope.aliases.map { obj("id" to it) })).toString(),
            )
        val action =
            try {
                ApprovedAction.read(scope, name, args)
            } catch (_: Exception) {
                return toolAnswer(false, "参数、权限或路径不符合本次授权")
            }
        val host = scope.host(action.alias, vm.inventory.hosts)
        if (!vm.available(host)) return toolAnswer(false, "此目标需要先在手机上解锁或配置身份")
        val monitor = name == "servers_monitor_query"
        val label = "${action.alias} · ${action.title}"
        val auditBody =
            if (monitor) "${action.body} ${action.metric} ${action.hours}" else action.body
        suspend fun log(outcome: String) =
            audit(Decision.of(host, action.title, outcome, auditBody))
        if (!monitor) {
            status("等待审批 · $label")
            val kind = if (name == "servers_exec") ConsentKind.Execute else ConsentKind.Read
            if (consent(Consent(kind, label, action.body, host)) == null) {
                log("拒绝或超时")
                return toolAnswer(false, "用户未批准，未执行。不要自行重试。")
            }
        }
        verify()
        log(if (monitor) "只读查询" else "已批准一次")
        verify()
        status("正在执行 · $label")
        val output =
            try {
                withTimeoutOrNull(45_000) {
                    val link = vm.connect(host)
                    try {
                        verify()
                        when (name) {
                            "servers_monitor_query" -> monitor(link, action)
                            "servers_exec" -> {
                                val raw = JSONObject(link.io { runApproved(action.body) })
                                buildString {
                                    appendLine("退出码 ${raw.getInt("exitCode")}")
                                    appendLine("标准输出")
                                    appendLine(raw.getString("stdout"))
                                    if (raw.getString("stderr").isNotBlank()) {
                                        appendLine("标准错误")
                                        appendLine(raw.getString("stderr"))
                                    }
                                }
                            }
                            "servers_files_list" -> {
                                val dir = Folder.read(link.io { list(action.body) })
                                require(dir.path == action.body)
                                buildString {
                                    appendLine("共 ${dir.total} 项，显示前 ${dir.rows.size} 项")
                                    dir.rows.forEach {
                                        appendLine("${it.kind}  ${it.size}  ${it.name}")
                                    }
                                }
                            }
                            "servers_file_read" -> {
                                link.io { readApprovedFile(action.body) }.ifEmpty { "〔空文件〕" }
                            }
                            else -> error("未授权的工具")
                        }
                    } finally {
                        link.close()
                    }
                } ?: error("超时")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                log("未确认结果")
                return toolAnswer(
                    false,
                    if (name == "servers_exec") "未取得完整结果，远端可能仍在运行。请先人工核实，不要重试。"
                    else "未能读取完整结果，检查身份、范围及连接。",
                )
            }
        verify()
        if (monitor) {
            log("已回传摘要")
            verify()
            return toolAnswer(true, output)
        }
        status("等待审阅 · $label")
        val shared = consent(Consent(ConsentKind.Share, label, safeShare(output), host))
        verify()
        log(if (shared == null) "结果未分享" else "已审阅并分享")
        verify()
        return if (shared == null) toolAnswer(false, "已执行，用户未分享结果。不能推断成功或失败，不要重试。")
        else toolAnswer(true, safeShare(shared))
    }

    private suspend fun monitor(link: Link, action: ApprovedAction): String {
        val live = Status.read(JSONObject(link.io { status() }))
        verify()
        val metrics = vm.inventory.metrics
        if (action.body == "status") return diagnostic(live, metrics, nowSeconds())
        val metric = metrics.first { it.id == action.metric }
        val device =
            live.devices[metric.id]
                ?: if (metric.rate) live.interfaces.firstOrNull() ?: error("没有可用网卡") else ""
        val end = nowSeconds()
        val curve =
            Curve.read(
                JSONObject(link.io { history(metric.id, device, end - action.hours * 3600L, end) })
            )
        return historySummary(metric, curve)
    }
}
