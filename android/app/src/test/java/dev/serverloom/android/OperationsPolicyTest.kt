package dev.serverloom.android

import dev.cmr.sdk.Workspace
import org.junit.Assert.*
import org.junit.Test

class OperationsPolicyTest {
    private val host = Host(name = "local-name", host = "192.0.2.13", user = "sample")
    private val first = DiagnosticTargets(listOf(host.binding()), Access.Confirm)

    @Test fun capabilitiesAreIndependentOfHostAccessAndPersistOnlyAsPreferences() {
        val plain = AssistantOptions("a", true, fast = true).thinking("high")
        val continuous = plain.thinking("persistent")
        assertEquals("high", continuous.ordinary)
        assertEquals(plain, continuous.thinking(continuous.ordinary))
        assertTrue(ThinkingMenu(listOf("high", "persistent"), "high", true).permits(continuous))
        assertFalse(ThinkingMenu(listOf("high"), "high", true).permits(continuous))
        assertFalse(ThinkingMenu().permits(plain))
        assertTrue(ThinkingMenu().permits(AssistantOptions("a", true)))
        val book = AssistantBook().save(Discussion(options = continuous))
        assertEquals(book, AssistantBook.read(book.json()))
        val before = book.json().apply { remove("thinking"); remove("priority"); remove("ordinary") }
        assertEquals(AssistantOptions("a", true), AssistantBook.read(before).options)
        assertFalse("grant" in before.toString())
        assertFalse("proposedPlan" in before.toString())
    }

    @Test fun exactMonitoringIsTheOnlyAutomationSurface() {
        val limited = first.tools(files = false)
        assertEquals(setOf(STATUS_TOOL, HISTORY_TOOL, COMMAND_TOOL), limited.map { it.name }.toSet())
        for (tool in first.tools()) {
            val read = tool.name == STATUS_TOOL || tool.name == HISTORY_TOOL
            assertEquals(read, !tool.needsUi)
            assertEquals(read, tool.resultSchema() != null)
        }
        val scope = InspectionRequest("S1")
        assertTrue(scope.valid(first))
        assertFalse(scope.copy(alias = "S2").valid(first))
        assertFalse(scope.copy(metric = "secret").valid(first))
        assertFalse(scope.copy(hours = 5).valid(first))
        assertFalse(scope.copy(current = false, history = false).valid(first))
    }

    @Test fun callBudgetsAndDisclosureAreIndependentOfTheConversationAndWaitOption() {
        val monitor = first.copy(access = Access.Monitor)
        val request = InspectionRequest("S1", share = true, objective = true, currentReads = 2,
            currentShares = 1, historyReads = 3, historyShares = 0, seconds = 60)
        assertTrue(request.valid(monitor, 5))
        assertFalse(request.valid(monitor, 4))
        assertEquals(5, request.reads)
        assertEquals(1, request.shares)
        assertFalse(request.copy(currentShares = 3).valid(monitor))
        assertFalse(request.copy(seconds = 601).valid(monitor))
        assertFalse(request.copy(seconds = 0).valid(monitor))
        assertFalse(request.valid(first))
        assertFalse(request.copy(automatic = false).valid(monitor))
        val manual = request.copy(automatic = false, share = false)
        assertTrue(manual.valid(monitor))
        assertEquals(0, manual.reads)
        assertEquals(0, manual.shares)
        for (calls in listOf(256, 257, 1024)) {
            val saved = DiagnosticLimits(calls, toolSeconds = 600, approvalSeconds = 1, allowWait = true)
            assertTrue(saved.fits(monitor, false))
            assertFalse(saved.fits(first, false))
            assertFalse(saved.fits(monitor, true))
            val chat = Discussion(targets = monitor, limits = saved)
            val book = AssistantBook().save(chat)
            assertEquals(book, AssistantBook.read(book.json()))
        }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticLimits(1025) }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticLimits(0) }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticLimits(toolSeconds = 601) }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticLimits(approvalSeconds = 0) }
    }

    @Test fun structuredMonitoringCannotSendFreeTextOrInvalidReadings() {
        val secret = "sensitive-marker"
        val data = Status("other", secret, sample = 100, at = 100,
            readings = mapOf("cpu" to Double.NaN, "disk" to 94.0, "rx" to -1.0, secret to 1.0),
            partial = listOf(secret), devices = mapOf("cpu" to secret), mounts = listOf(secret))
        val limits = defaults.map { it.copy(label = secret) }
        val status = statusFields(data, limits, 500)
        assertFalse(secret in status.toString())
        assertTrue(status.getBoolean("stale"))
        val metrics = status.getJSONArray("metrics")
        assertEquals(5, metrics.length())
        assertFalse(metrics.getJSONObject(0).has("value"))
        assertEquals("94%", metrics.getJSONObject(2).getString("display"))
        val detail = historyFields(limits[2], Curve(100, 600, 10, listOf(
            Point(110, Double.POSITIVE_INFINITY, 9.0, false), Point(210, 19.0, 105.0, false))))
        assertFalse(secret in detail.toString())
        assertEquals(1, detail.getInt("valid"))
        assertEquals(19.0, detail.getDouble("peak"), 0.0)
    }

    @Test fun modelNeverReceivesInventoryAndPlanningHasNoCommands() {
        assertTrue(DiagnosticTargets().tools().isEmpty())
        val tools = first.tools()
        assertEquals(setOf(COMMAND_TOOL, STATUS_TOOL, HISTORY_TOOL, DIRECTORY_TOOL, FILE_TOOL),
            tools.map { it.name }.toSet())
        val read = first.effective(true).tools()
        assertEquals(setOf(STATUS_TOOL, HISTORY_TOOL), read.map { it.name }.toSet())
        assertTrue(read.all { !it.mutating && it.capability == Workspace.Capability.READ })
        assertEquals(listOf(COMMAND_TOOL), tools.filter { it.mutating }.map { it.name })
        for (tool in tools) {
            val text = tool.schema().toString()
            assertTrue(text.contains("S1"))
            listOf(host.name, host.host, host.user, host.id, host.revision).forEach {
                assertFalse(text.contains(it))
            }
        }
    }

    @Test fun actionMustMatchExactlyTheApprovedTargetToolAndFields() {
        val cmd = obj("target" to "S1", "command" to "uptime")
        val checked = HostAction.read(first, COMMAND_TOOL, cmd)
        assertEquals("uptime", checked.preview)
        fun denied(name: String, body: org.json.JSONObject, scope: DiagnosticTargets = first) {
            assertTrue(runCatching { HostAction.read(scope, name, body) }.isFailure)
        }
        denied(COMMAND_TOOL, cmd, first.effective(true))
        denied(COMMAND_TOOL, cmd, DiagnosticTargets())
        denied("run_other", cmd)
        denied(COMMAND_TOOL, obj("target" to "S2", "command" to "uptime"))
        denied(COMMAND_TOOL, obj("target" to "S1", "command" to "up\u202Etime"))
        denied(COMMAND_TOOL, obj("target" to "S1", "command" to "秒".repeat(1500)))
        denied(COMMAND_TOOL, cmd.put("approved", true))
        denied(STATUS_TOOL, obj("target" to "S1", "path" to "/"))
        for (path in listOf("/.ssh/config", "/root/.env.test", "/var/../log", "/etc/shadow",
            "/data/secret.pem", "./local", "relative", "/a//name", "/", "/dir/\nfile")) {
            denied(FILE_TOOL, obj("target" to "S1", "path" to path))
        }
        assertEquals("/", HostAction.read(first, DIRECTORY_TOOL,
            obj("target" to "S1", "path" to "/")).body)
        val metric = obj("target" to "S1", "metric" to "disk", "hours" to "6")
        assertEquals(6, HostAction.read(first, HISTORY_TOOL, metric).hours)
        denied(HISTORY_TOOL, metric.put("hours", 6))
        denied(HISTORY_TOOL, metric.put("hours", "168"))
        denied(HISTORY_TOOL, metric.put("hours", "6").put("metric", "not-mapped"))
    }

    @Test fun grantsAreBoundToHostOrderAndRevisionAndDoNotRevive() {
        var valid = true
        val other = host.copy(id = newId(), revision = newId())
        fun make(hosts: List<Host>) = DiagnosticGrant("actor",
            DiagnosticTargets(hosts.map { it.binding() }, Access.Monitor), hosts) { valid }
        val a = make(listOf(host, other))
        val b = make(listOf(other, host))
        assertEquals(a.scope.resource, b.scope.resource)
        assertNotEquals(a.scope.revision, b.scope.revision)
        assertNotEquals(a.scope.grant, make(listOf(host, other)).scope.grant)
        assertNotEquals(a.scope.revision, make(listOf(host.copy(revision = newId()), other)).scope.revision)
        valid = false
        assertNull(a.current())
        a.revoke()
        valid = true
        assertNull(a.current())
        assertNotNull(b.current())
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticGrant("actor", first, listOf(other)) { true }
        }
    }


    @Test fun freshPermissionAndStableConversationAreSeparate() {
        val read = first.copy(access = Access.Monitor)
        val firstAccess = DiagnosticGrant("actor", read, listOf(host)) { true }
        val key = firstAccess.binding
        firstAccess.revoke()
        val next = DiagnosticGrant("actor", read, listOf(host), key) { true }
        assertNull(firstAccess.current())
        assertNotNull(next.current())
        assertEquals(firstAccess.scope.grant, next.scope.grant)
        assertNotEquals(next.scope.grant, DiagnosticGrant("other",read,listOf(host),key) { true }.scope.grant)
        assertNotEquals(next.scope.grant, DiagnosticGrant("actor",first,listOf(host),key) { true }.scope.grant)
        assertNotEquals(next.scope.grant, DiagnosticGrant("actor",read,listOf(host),key,true) { true }.scope.grant)
        assertFalse(InspectionRequest("S1",objective=true).valid(first))
        assertTrue(InspectionRequest("S1",objective=true).valid(read))
        val long = "头" + "字".repeat(25_000) + "尾"
        val text = quoteText(listOf(Exchange("旧问题",long)))
        assertTrue(text.startsWith("用户：旧问题"))
        assertTrue(text.endsWith(long))
    }

    @Test fun perHostEvidenceSeparatesNonzeroMissingAndUnsent() {
        val second = host.copy(id = newId())
        val targets = DiagnosticTargets(listOf(host.binding(), second.binding()),Access.Monitor)
        val read = note(Dispatch.Read).copy(tool = STATUS_TOOL, title = "状态", quality = SampleQuality.Valid,
            sentBy = DecisionBy.Task, disclosure = Disclosure.Allowed, digest = stableDigest(STATUS_TOOL,"status","0"))
        val request = InspectionRequest("S1",history = false,share=true)
        fun compare(vararg others: OperationNote) = diagnosticDelivery(targets,null,listOf(read) + others)
        assertEquals("NOT_REQUIRED",diagnosticDelivery(targets,null,emptyList()).status.name)
        assertEquals("PARTIAL",compare().status.name)
        assertTrue("S2" in compare().remaining)
        val other = read.copy(target = second.binding())
        for (quality in listOf(SampleQuality.Missing,SampleQuality.Stale,SampleQuality.Incomplete)){
            val result = compare(other.copy(quality = quality))
            assertEquals("PARTIAL",result.status.name)
            assertTrue(quality.label in result.remaining)
        }
        val withheld = other.copy(sentBy = DecisionBy.Unknown,disclosure = Disclosure.Declined)
        assertTrue("拒绝回传" in compare(withheld).remaining)
        assertTrue("已拒绝操作" in compare(other.copy(status = Dispatch.Refused,quality=SampleQuality.None)).remaining)
        assertEquals("NEEDS_CONFIRMATION",compare(other).status.name)
        assertEquals("PARTIAL",diagnosticDelivery(targets,request,listOf(read)).status.name)
        assertEquals("NEEDS_CONFIRMATION",diagnosticDelivery(targets,request,listOf(read,other)).status.name)
        assertEquals("VERIFIED",diagnosticDelivery(first.copy(access=Access.Monitor),request,listOf(read)).status.name)
        assertEquals("PARTIAL",diagnosticDelivery(targets,request.copy(history=true),listOf(read)).status.name)
        assertEquals("UNVERIFIABLE",diagnosticDelivery(first,null,listOf(note(Dispatch.Pending))).status.name)
        val code = note(Dispatch.Nonzero).copy(exitCode = 7, disclosure = Disclosure.Declined)
        val result = diagnosticDelivery(first,null,listOf(code))
        assertEquals("PARTIAL",result.status.name)
        assertTrue("退出码 7" in result.remaining && "拒绝回传" in result.remaining)
        assertEquals(code,OperationNote.read(code.json()))
    }

    private fun note(status: Dispatch = Dispatch.Approved) = OperationNote(
        1, newId(), newId(), stableDigest("person"), "hosts", host.binding(),
        stableDigest(*host.endpoint.toTypedArray()), COMMAND_TOOL, "SSH 命令", stableDigest("uptime"), status,
    )

    @Test fun pendingBlocksRebindingAnotherAccountAndOrdinaryHistoryEviction() {
        val original = note()
        val pending = original.copy(status = Dispatch.Pending)
        var ledger = emptyList<OperationNote>().record(original).record(pending)
        assertTrue(pending.blocks(host.copy(revision = newId())))
        assertTrue(pending.blocks(host.copy(id = newId())))
        assertTrue(pending.blocks(host.copy(host = "192.0.2.88")))
        assertFalse(pending.blocks(host.copy(id = newId(), host = "192.0.2.88")))
        repeat(205) { ledger = ledger.record(note(Dispatch.Refused)) }
        assertEquals(201, ledger.size)
        assertTrue(pending in ledger)
        val second = note().copy(actor = stableDigest("other"), resource = "other hosts")
        assertThrows(IllegalStateException::class.java) { ledger.record(second) }
        val stored = OperationNote.read(pending.json())
        assertEquals(pending, stored)
        assertFalse(stored.json().toString().contains("uptime"))
        assertFalse(stored.json().toString().contains(host.host))
        val checked = pending.copy(status = Dispatch.Checked, checkedAt = 100)
        ledger = ledger.record(checked)
        assertFalse(ledger.any { it.uncertain })
        repeat(205) { ledger = ledger.record(note(Dispatch.Refused)) }
        assertTrue(checked.needsInspection && checked in ledger)
        assertEquals(201, ledger.size)
        assertThrows(IllegalStateException::class.java) { ledger.record(pending) }
        ledger.record(second)
    }

    @Test fun decisionCannotBeRewrittenOrAppliedToAnotherHost() {
        val original = note()
        val allowed = original.copy(status = Dispatch.Completed, disclosure = Disclosure.Allowed)
        val rows = emptyList<OperationNote>().record(original)
        assertThrows(IllegalStateException::class.java) { rows.record(allowed) }
        val done = rows.record(original.copy(status = Dispatch.Pending)).record(original.copy(status = Dispatch.Completed))
        val denied = done.record(allowed.copy(disclosure = Disclosure.Declined))
        assertThrows(IllegalStateException::class.java) { denied.record(allowed) }
        assertThrows(IllegalStateException::class.java) { done.record(allowed.copy(target = Binding(newId(), newId()))) }
        assertNotEquals(stableDigest("12", "3"), stableDigest("1", "23"))
    }

    @Test fun onlyContentAndPreferencesLiveInTheConversationBook() {
        val discussion = Discussion(targets = first, options = AssistantOptions("chosen", true))
            .append("question", "response")
        val persisted = AssistantBook().save(discussion).json()
        val restored = AssistantBook.read(persisted).history.single()
        assertEquals(discussion, restored)
        listOf("credential", "ticket", "operationId", "grant", "actor", "approval").forEach {
            assertFalse(persisted.toString().contains(it))
        }
    }

    @Test fun receiptLookupOnlyUsesAnEstablishedLocalFact() {
        val approved = note()
        assertThrows(IllegalStateException::class.java) { approved.executed }
        val unknown = approved.copy(status = Dispatch.Pending)
        assertFalse(unknown.needsInspection)
        assertThrows(IllegalStateException::class.java) { unknown.executed }
        for (state in setOf(Dispatch.Completed, Dispatch.Nonzero, Dispatch.Checked)) {
            val known = approved.copy(status = state)
            assertTrue(known.executed && known.needsInspection)
            assertFalse(known.copy(synchronizedReceipt = true).needsInspection)
        }
        for (state in setOf(Dispatch.Failed, Dispatch.NotRun)) {
            val known = approved.copy(status = state)
            assertTrue(!known.executed && known.needsInspection)
        }
        assertFalse(approved.copy(tool = FILE_TOOL).needsInspection)
        val unused = approved.copy(status = Dispatch.Failed)
        assertThrows(IllegalStateException::class.java) { listOf(unused).record(unknown) }
    }

    @Test fun reviewedEditsStayWithinTheComposerLimitAfterMasking() {
        assertNull(reviewedDraft(" "))
        assertNull(reviewedDraft("a".repeat(11_901)))
        assertNull(reviewedDraft("\u202E".repeat(3_000)))
        assertTrue(checkNotNull(reviewedDraft("a".repeat(11_900))).length <= 12_000)
        val draft = checkNotNull(reviewedDraft("synthetic\nAuthorization: unwanted\nlast line"))
        assertTrue("synthetic" in draft && "last line" in draft)
        assertFalse("unwanted" in draft)
    }
}
