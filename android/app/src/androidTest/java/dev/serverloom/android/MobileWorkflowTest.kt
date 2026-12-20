package dev.serverloom.android

import android.content.ClipboardManager
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import mobilecore.Mobilecore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Runs on the dedicated emulator against cmd/fixture. No production targets. */
@RunWith(AndroidJUnit4::class)
class MobileWorkflowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument
        get() = InstrumentationRegistry.getInstrumentation()

    private val extended
        get() = InstrumentationRegistry.getArguments().getString("loomExtended") == "yes"

    private lateinit var vm: LoomModel

    private fun <T> ui(block: () -> T) = compose.runOnIdle(block)

    private fun waitFor(check: () -> Boolean) {
        compose.waitUntil(30_000) {
            var ready = false
            instrument.runOnMainSync { ready = check() }
            ready
        }
    }

    private fun snap(name: String) {
        compose.waitForIdle()
        instrument.waitForIdleSync()
        // UI Automator needs the compositor frame, including the WebView layer.
        android.os.SystemClock.sleep(380)
        val image = instrument.uiAutomation.takeScreenshot()
        if (image != null) {
            val f = File(instrument.targetContext.filesDir, "qa-$name.png")
            f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val preview =
                Bitmap.createScaledBitmap(image, 432, 432 * image.height / image.width, true)
            File(f.parentFile, "qa-${name}Small.png").outputStream().use {
                preview.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            preview.recycle()
            image.recycle()
        }
    }

    private fun terminalView(): android.webkit.WebView {
        fun find(view: android.view.View): android.webkit.WebView? {
            if (view is android.webkit.WebView) return view
            if (view is android.view.ViewGroup)
                for (i in 0 until view.childCount) find(view.getChildAt(i))?.let {
                    return it
                }
            return null
        }
        return checkNotNull(find(compose.activity.window.decorView))
    }

    private fun chord(key: Int, meta: Int) {
        ui {
            val view = terminalView()
            view.requestFocus()
            val t = android.os.SystemClock.uptimeMillis()
            assertTrue(view.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, key, 0, meta)))
            assertTrue(view.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, key, 0, meta)))
        }
    }

    private fun terminalFrame(): String {
        val result = java.util.concurrent.CompletableFuture<String>()
        ui {
            val web = terminalView()
            web.evaluateJavascript(
                """(() => {
               const data = Array.from(document.querySelectorAll('.xterm,.xterm-screen,.xterm-rows,.xterm-rows>div:first-child,.xterm-rows span:first-child')).slice(0,7)
               return [document.visibilityState, innerWidth,innerHeight, ...data.map(v => [v.className,v.getBoundingClientRect().toJSON(),v.textContent.slice(0,70),getComputedStyle(v).color])];
            })()"""
            ) {
                result.complete(it)
            }
        }
        return result.get(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun file(name: String): Uri {
        val values =
            ContentValues().apply {
                put(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    "NodeTern-qa-" + System.nanoTime() + "-" + name,
                )
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            }
        return instrument.targetContext.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values,
        )!!
    }

    private fun mailbox(host: Host) {
        val context = instrument.targetContext
        val base = "https://127.0.0.1:34228"
        val cert =
            instrument.context.assets.open("isolated-test.cer").use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
        val trust =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("loopback", cert)
            }
        val managers =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(trust)
            }
        val tls = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        val previous = HttpsURLConnection.getDefaultSSLSocketFactory()
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
            val row =
                JSONObject()
                    .put("target", host.target())
                    .put("id", host.id)
                    .put("revision", host.revision)
            val t =
                JSONObject(
                    Mobilecore.createPair(
                        JSONArray().put(row).toString(),
                        base,
                        "local-test",
                        "",
                        "QA-only mobile notification",
                    )
                )
            val conn = URL("$base/pair").openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 4000
                conn.readTimeout = 8000
                conn.instanceFollowRedirects = false
                conn.doOutput = true
                conn.outputStream.use { it.write(t.getString("ticket").un64()) }
                assertEquals(200, conn.responseCode)
                assertEquals(
                    t.getString("fingerprint"),
                    conn.inputStream.bufferedReader().use { it.readText() },
                )
            } finally {
                conn.disconnect()
            }
            val pair = t.getJSONObject("local")
            if (extended && Build.VERSION.SDK_INT >= 33) {
                instrument.uiAutomation.grantRuntimePermission(
                    context.packageName,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                )
            }
            Inbox.replace(context, pair, t.getString("fingerprint"))
            Inbox.poll(context)
            Inbox.poll(context)
            waitFor {
                vm.alerts.items.count { it.plan.isEmpty() } == 2 && vm.alerts.sender == "online"
            }
            val items = ui { vm.alerts.items.filter { it.plan.isEmpty() } }
            assertTrue(items.first().recovery)
            assertFalse(items.last().recovery)
            assertEquals(items.first().since, items.last().since)
            assertEquals("/var", items.first().source)
            assertEquals(host.id, items.first().match(vm.inventory.hosts)?.id)
            assertNull(items.first().match(listOf(host.copy(revision = newId()))))
            if (extended) {
                val manager = context.getSystemService(android.app.NotificationManager::class.java)
                compose.waitUntil(5000) { manager.activeNotifications.any { it.id == 1048 } }
                val posted = manager.activeNotifications.single { it.id == 1048 }.notification
                assertEquals(android.app.Notification.VISIBILITY_PRIVATE, posted.visibility)
                val text =
                    posted.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
                assertTrue(
                    text.contains("恢复") &&
                        !text.contains(host.host) &&
                        !text.contains(host.name) &&
                        !text.contains("/var")
                )
            }
            snap("inbox")
            compose.onNodeWithText("全部标为已读").performClick()
            waitFor { vm.alerts.unread == 0 && !vm.alerts.syncing }
            Inbox.poll(context)
            assertTrue(
                Inbox.read(context)
                    .getJSONArray("events")
                    .mapObjects { it.getBoolean("read") }
                    .all { it }
            )
            ui { vm.alerts.revoke() }
            waitFor { !vm.alerts.hasPair && !vm.alerts.syncing }
            assertFalse(Inbox.read(context).has("pair"))
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous)
        }
    }

    @Test
    fun keyboardSearch() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomKeyboard") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        val h = ui { vm.inventory.hosts.first { it.user == "demo" } }
        check(h.host == "127.0.0.1" && h.port == 34227)
        ui { vm.shell.open(h) }
        waitFor { vm.shell.selected?.connected == true }
        val s = ui { vm.shell.selected!! }
        val clip = ui { compose.activity.getSystemService(ClipboardManager::class.java) }
        try {
            compose.waitUntil(8000) { terminalFrame().contains("NodeTern test PTY") }
            for (i in 1..3) {
                chord(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
                compose.onNode(hasSetTextAction()).performTextInput("test pty")
                compose.onNodeWithContentDescription("上一处").performClick()
                try {
                    compose.waitUntil(5000) { s.searchMatch == true && s.selection == "test PTY" }
                } catch (e: Throwable) {
                    snap("kbd-error")
                    throw AssertionError(
                        "keyboard round $i search=${s.searchMatch}, selection=${s.selection.length}",
                        e,
                    )
                }
                chord(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
                val copied = ui { clip.primaryClip?.getItemAt(0)?.text?.toString() == "test PTY" }
                if (!copied) {
                    snap("kbd-error")
                    fail(
                        "Keyboard copy failed, match=${s.searchMatch}, selected=${s.selection.length}, focus=${ui {terminalView().hasFocus()}}, window=${ui{terminalView().hasWindowFocus()}}, bytes=${s.outputCount}"
                    )
                }
                compose.onNodeWithContentDescription("关闭搜索").performClick()
                waitFor { s.selection.isEmpty() }
                ui { copyText(compose.activity, "cleared") }
            }
        } finally {
            ui { vm.shell.close(s) }
        }
    }

    @Test
    fun restoreOnlyTheMatchingDesktopIdentity() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomFixture") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val bundle = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        val vault = Vault(instrument.targetContext, "inventory")
        val phrase = " 手机互通 Synthetic 2026 "
        val rows = vault.preview(bundle, phrase, Inventory())
        check(rows.size == 8 && rows.all { it.host.host == "127.0.0.1" && it.host.port == 34227 })
        val source = rows.first { it.host.user == "demo" }.host
        val noKey =
            kotlinx.coroutines.runBlocking { exportConnections(listOf(source), phrase, false) }
        val local =
            vault
                .preview(noKey, phrase, Inventory())
                .single()
                .host
                .copy(
                    name = "手机名称",
                    group = "手机分组",
                    notes = "本机备注",
                )
        assertEquals("待绑定手机私钥", local.missing)
        val inventory = Inventory(listOf(local))
        val regular = vault.preview(bundle, phrase, inventory)
        assertEquals(1, regular.count { it.suppliesMissingKey })
        val only = vault.preview(bundle, phrase, inventory, local).single().host
        assertEquals(local.copy(keyBox = only.keyBox, revision = only.revision), only)
        assertNull(only.missing)
        val raw = vault.openIdentity(only)
        try {
            assertTrue(Mobilecore.publicIdentity(raw, "").startsWith("ssh-ed25519"))
        } finally {
            raw.fill(0)
        }
        for (other in
            listOf(local.copy(user = "other"), local.copy(pins = listOf("changed")), only)) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.preview(bundle, phrase, Inventory(listOf(other)), other)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            vault.preview(noKey, phrase, inventory, local)
        }
        val kept = vault.preview(noKey, phrase, Inventory(listOf(only))).single().host
        assertEquals(only.keyBox, kept.keyBox)
        assertEquals(only.revision, kept.revision)
    }

    @Test
    fun swipeHostActions() {
        Assume.assumeTrue(
            InstrumentationRegistry.getArguments().getString("loomHostSwipe") == "yes"
        )
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        check(ui { vm.inventory.hosts.isEmpty() })
        val names = listOf("上海 · 网关", "杭州 · 应用", "成都 · 数据库", "北京 · 备份")
        val hosts =
            List(9) { i ->
                Host(
                    name = names.getOrElse(i) { "测试节点 ${i + 1}" },
                    host = "node-${i + 1}.example.invalid",
                    user = "ops",
                    group = if (i < 3) "生产组" else "测试组",
                )
            }
        hosts.forEach { host ->
            ui { vm.saveHost(host, "") }
            waitFor { !vm.writing && vm.current(host) }
        }
        ui { vm.navigate(Page.Fleet) }
        val first = hosts[0]
        val second = hosts[1]
        fun card(h: Host) = compose.onNodeWithText(h.name)
        fun reveal(h: Host) {
            card(h).performTouchInput { swipeLeft() }
            compose.onAllNodesWithText("删除").assertCountEquals(1)
            compose.onNodeWithText("编辑").assertIsDisplayed().assertIsEnabled()
        }
        fun closed() {
            compose.onNodeWithText("删除").assertDoesNotExist()
            compose.onNodeWithText("编辑").assertDoesNotExist()
        }

        closed()
        card(first).performTouchInput {
            swipe(center, center.copy(x = center.x - width * .1f), durationMillis = 450)
        }
        closed()
        reveal(first)
        assertEquals(hosts, ui { vm.inventory.hosts })
        card(first).performTouchInput { swipeRight() }
        closed()
        reveal(first)
        card(first).performClick()
        closed()
        assertEquals(Page.Fleet, ui { vm.page })
        reveal(first)
        ui { compose.activity.onBackPressedDispatcher.onBackPressed() }
        closed()
        reveal(first)
        compose.onNodeWithText("测试组", substring = false).performClick()
        closed()
        compose.onNodeWithText("全部 ${hosts.size}").performClick()

        reveal(first)
        reveal(second)
        snap("hostSwipe")
        compose.onNodeWithText("编辑").performClick()
        assertEquals(Page.Edit, ui { vm.page })
        assertEquals(second, ui { vm.target })
        ui {
            vm.back()
            vm.back()
        }
        closed()
        compose.onNodeWithContentDescription("收藏 ${first.name}").performClick()
        waitFor { first.binding() in vm.alerts.local.favorites }
        compose.onNodeWithContentDescription("取消收藏 ${first.name}").assertExists()
        card(first).performClick()
        assertEquals(first, ui { vm.target })
        ui { vm.back() }

        card(second).performTouchInput { longClick() }
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("删除「${second.name}」？").assertExists()
        compose.onNode(hasText(second.address) and hasAnyAncestor(isDialog())).assertExists()
        snap("hostDelete")
        compose.onNodeWithText("取消").performClick()
        assertEquals(hosts, ui { vm.inventory.hosts })
        closed()
        reveal(second)
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("删除本机连接").performClick()
        waitFor { !vm.writing && !vm.current(second) }
        val remaining = hosts.filterNot { it == second }
        assertEquals(remaining, ui { vm.inventory.hosts })
        assertEquals(remaining, Inventory.read(vm.vault.load()!!).hosts)
        closed()
        reveal(first)
        card(hosts[2]).performTouchInput { swipeUp() }
        closed()
        assertEquals(Page.Fleet, ui { vm.page })
    }

    @Test
    fun supplementKeyFromOverview() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("loomKeyRecovery") == "yes")
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        check(ui { vm.inventory.hosts.isEmpty() })
        val bundle = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        val phrase = " 手机互通 Synthetic 2026 "
        val rows = vm.vault.preview(bundle, phrase, Inventory())
        check(rows.size == 8 && rows.all { it.host.host == "127.0.0.1" && it.host.port == 34227 })
        val source = rows.first { it.host.user == "demo" }.host
        fun preview(bytes: ByteArray) {
            val uri = file("identity.servers")
            instrument.targetContext.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            ui {
                vm.incoming = uri
                vm.reviewImport(phrase)
            }
            waitFor { !vm.previewBusy }
            assertEquals(ui { vm.error }, 1, ui { vm.preview.size })
        }
        compose.onNodeWithText("导入桌面连接包").performClick()
        preview(kotlinx.coroutines.runBlocking { exportConnections(listOf(source), phrase, false) })
        compose.onNodeWithText("连接包未包含私钥").assertExists()
        compose.onNodeWithText("已核对并信任所选主机指纹").performClick()
        compose.onNodeWithText("导入所选 1 台").performClick()
        waitFor { vm.inventory.hosts.size == 1 && !vm.writing }
        val before = ui { vm.inventory.hosts.single() }
        compose.onNodeWithText(before.name).performClick()
        compose.onNodeWithText("待绑定手机私钥").assertExists()
        snap("missingKey")
        compose.onNodeWithText("从连接包补充私钥").performClick()
        preview(bundle)
        compose.onNodeWithText("确认补充私钥").assertIsNotEnabled()
        compose.onNodeWithText("已核对并信任所选主机指纹").performClick()
        snap("confirmKey")
        compose.onNodeWithText("确认补充私钥").performClick()
        waitFor { vm.page == Page.Overview && !vm.writing }
        val saved = Inventory.read(vm.vault.load()!!).hosts.single()
        assertEquals(before.id, saved.id)
        assertEquals(before.pins, saved.pins)
        assertNull(saved.missing)
        compose.onNodeWithText("SSH 终端").assertExists()
    }

    @Test
    fun importInspectReadAndUsePty() {
        Assume.assumeTrue(
            "Requires explicitly enabled local fixture",
            InstrumentationRegistry.getArguments().getString("loomFixture") == "yes",
        )
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val data = instrument.context.assets.open("isolated.servers").use { it.readBytes() }
        ui { vm = ViewModelProvider(compose.activity)[LoomModel::class.java] }
        waitFor { vm.ready }
        val empty = ui { vm.inventory.hosts.isEmpty() }
        check(empty || ui { vm.inventory.hosts.all { it.host == "127.0.0.1" && it.port == 34227 } })
        if (empty) {
            snap("empty")
            compose.onNodeWithText("导入桌面连接包").performClick()
            val uri = file("demo.servers")
            instrument.targetContext.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
            ui {
                vm.incoming = uri
                vm.reviewImport(" 手机互通 Synthetic 2026 ")
            }
            waitFor { !vm.previewBusy }
            assertEquals(ui { vm.error }, 8, ui { vm.preview.size })
            snap("import")
            compose.onNodeWithText("已核对并信任所选主机指纹").performClick()
            compose.onNodeWithText("导入所选 8 台").performClick()
            waitFor { vm.inventory.hosts.size == 8 && !vm.writing }
        }
        val persisted = Inventory.read(vm.vault.load()!!)
        assertEquals(2, vm.vault.load()!!.getInt("schema"))
        assertEquals(8, persisted.hosts.size)
        val h = persisted.hosts.first { it.user == "demo" }
        if (extended) {
            val projected = vm.vault.preview(data, " 手机互通 Synthetic 2026 ", persisted)
            val pass = " 测试连接包 Round Trip "
            val exported =
                kotlinx.coroutines.runBlocking { exportConnections(persisted.hosts, pass, false) }
            val copy = vm.vault.preview(exported, pass, Inventory())
            assertEquals(8, copy.size)
            assertTrue(copy.all { it.host.keyBox.isEmpty() && it.host.notes.isEmpty() })
            assertEquals(persisted.hosts.map { it.endpoint }, copy.map { it.host.endpoint })
            if (empty) {
                assertTrue(copy.all { it.host.hostBlobs.size == 1 })
                assertEquals(persisted.hosts.map { it.pins }, copy.map { it.host.pins })
            }
            val packageUri = file("loopback-out.servers")
            kotlinx.coroutines.runBlocking {
                writeBundle(instrument.targetContext, packageUri, exported)
                assertTrue(
                    runCatching { writeBundle(instrument.targetContext, packageUri, exported) }
                        .isFailure
                )
            }
            assertArrayEquals(
                exported,
                instrument.targetContext.contentResolver.openInputStream(packageUri)!!.use {
                    it.readBytes()
                },
            )
            ui { vm.navigate(Page.Export) }
            compose.onNodeWithText("全选").performClick()
            compose.onNodeWithText("加密导出 8 台").assertIsNotEnabled()
            snap("export")
            ui { vm.navigate(Page.Fleet) }
            assertTrue(projected.all { it.duplicate != null && !it.conflict })
            assertTrue(
                runCatching { vm.vault.preview(data, "intentionally wrong", persisted) }.isFailure
            )
            assertEquals(persisted, Inventory.read(vm.vault.load()!!))
        }
        assertFalse(
            File(instrument.targetContext.noBackupFilesDir, "inventory.vault")
                .readBytes()
                .decodeToString()
                .contains("127.0.0.1")
        )
        val raw = vm.vault.openIdentity(h)
        assertTrue(Mobilecore.publicIdentity(raw, "").startsWith("ssh-ed25519"))
        raw.fill(0)
        val link = Mobilecore.newLink(h.target().toString())
        val pin =
            try {
                JSONObject(link.probe()).getString("fingerprint")
            } finally {
                link.close()
            }
        assertEquals(h.pins.single(), pin)
        compose.onNodeWithText("检查全部").performClick()
        waitFor { vm.statuses.size == 8 && !vm.groupRunning }
        val results = ui {
            vm.inventory.hosts.associate { it.user to vm.statuses.getValue(it.id).state }
        }
        assertEquals(
            mapOf(
                "demo" to "ok",
                "db" to "ok",
                "clock" to "clock",
                "stale" to "stale",
                "missing" to "absent",
                "empty" to "empty",
                "legacy" to "ok",
                "limited" to "fault",
            ),
            results,
        )
        snap("fleet")
        val cache = Vault(instrument.targetContext, "snapshots")
        compose.waitUntil(4000) {
            runCatching { readSnapshots(persisted.hosts, cache.load())[h.id]?.cached == true }
                .getOrDefault(false)
        }
        ui { vm.openOverview(h) }
        waitFor { vm.page == Page.Overview }
        snap("overview")
        compose.onNodeWithContentDescription("连接分项诊断").performClick()
        compose.onNode(isToggleable() and isEnabled()).performClick()
        compose.onNodeWithText("开始分项诊断").performClick()
        compose.waitUntil(18000) {
            compose.onAllNodesWithText("重新诊断").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("固定指纹与私钥认证通过").assertExists()
        compose.onNodeWithText("子系统和默认目录可用").assertExists()
        compose.onNodeWithText("采集器响应正常").assertExists()
        compose.onNodeWithText("已分配 PTY 并启动 Shell").assertExists()
        snap("connection-check")
        compose.onNodeWithContentDescription("关闭").performClick()
        for (m in defaults) {
            ui {
                vm.history(h, m.id, if (m.rate) "eth0" else if (m.id == "disk") "/" else "", 3600L)
            }
            waitFor { !vm.chartBusy }
            assertEquals(vm.chartMessage, 120, vm.chart?.points?.size)
        }
        compose.onNodeWithText("断档不连线", substring = true).performScrollTo()
        snap("history")
        compose.onNodeWithText("文件").performScrollTo().performClick()
        waitFor { !vm.files.busy }
        assertEquals(vm.files.message, 4, vm.files.folder?.total)
        snap("files")
        if (extended) {
            android.os.SystemClock.sleep(17000)
            compose.onNodeWithText("service.log").performClick()
            waitFor { !vm.files.busy }
            assertNotNull(vm.files.message, vm.files.text)
            ui { vm.files.back() }
        }
        compose.onNodeWithText("logs").performClick()
        waitFor { !vm.files.busy }
        assertEquals(205, vm.files.folder?.total)
        compose.onNodeWithText("下一页").performClick()
        waitFor { vm.files.folder?.offset == 100 }
        ui { vm.files.back() }
        waitFor { vm.files.folder?.path == "/" }
        compose.onNodeWithText("service.log").performClick()
        waitFor { !vm.files.busy }
        assertTrue(vm.files.message, vm.files.text?.text?.contains("系统") == true)
        val dest = file("service.log")
        ui {
            vm.files.choose(vm.files.text!!.file)
            vm.files.destination(dest)
        }
        waitFor { !vm.files.busy }
        val expected = "系统 service started\n".repeat(4500).toByteArray()
        assertArrayEquals(
            vm.files.message,
            expected,
            instrument.targetContext.contentResolver.openInputStream(dest)!!.use { it.readBytes() },
        )
        // A second download to the same URI must not alter existing contents.
        ui {
            vm.files.choose(vm.files.text!!.file)
            vm.files.destination(dest)
        }
        waitFor { !vm.files.busy }
        assertTrue(vm.files.message, vm.files.message.contains("目标非空"))
        assertArrayEquals(
            expected,
            instrument.targetContext.contentResolver.openInputStream(dest)!!.use { it.readBytes() },
        )
        ui {
            vm.navigate(Page.Overview, h)
            vm.shell.open(h)
        }
        waitFor { vm.shell.selected?.connected == true || vm.shell.selected?.stopped == true }
        val session = ui { vm.shell.selected!! }
        assertTrue(session.state, session.connected)
        waitFor { session.attached && session.outputCount > 0 }
        if (extended) {
            val bytes = session.outputCount
            compose.activityRule.scenario.recreate()
            waitFor { session.attached && session.connected }
            compose.waitUntil(4500) { terminalFrame().contains("NodeTern test PTY") }
            assertEquals(bytes, session.outputCount)
            assertSame(session, ui { vm.shell.selected })
        }
        ui { session.paste("测试一\n测试二\n") }
        assertNotNull(session.pendingPaste)
        compose.onNodeWithText("取消").performClick()
        assertNull(session.pendingPaste)
        val before = ui { session.outputCount }
        ui { session.paste("测试一\n测试二\n") }
        snap("paste")
        compose.onNodeWithText("确认粘贴").performClick()
        waitFor { session.outputCount > before }
        ui { session.selectLine() }
        waitFor { session.selection.isNotBlank() }
        assertTrue(session.selection.contains("测试"))
        snap("selection")
        val frame = terminalFrame()
        assertTrue(frame, frame.contains("NodeTern test PTY") && frame.contains("测试"))
        compose.onNodeWithText("复制").performClick()
        val clipboard = ui { compose.activity.getSystemService(ClipboardManager::class.java) }
        compose.waitUntil(3000) {
            clipboard.primaryClip?.getItemAt(0)?.text?.contains("测试") == true
        }
        snap("terminal")
        val length = session.outputCount
        chord(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        compose.onNode(hasSetTextAction()).performTextInput("test pty")
        compose.onNodeWithContentDescription("上一处").performClick()
        waitFor { session.searchMatch == true && session.selection == "test PTY" }
        chord(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
        compose.waitUntil(3000) {
            clipboard.primaryClip?.getItemAt(0)?.text?.toString() == "test PTY"
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("测试")
        compose.onNodeWithContentDescription("下一处").performClick()
        waitFor { session.searchMatch == true && session.selection == "测试" }
        snap("terminal-search")
        compose.onNodeWithText("诊断选区").performClick()
        compose.onNodeWithText("生成仅对话草稿").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement(".*(no-match)")
        compose.onNodeWithContentDescription("下一处").performClick()
        waitFor { session.searchMatch == false && session.selection.isEmpty() }
        compose.onNodeWithContentDescription("关闭搜索").performClick()
        ui { copyText(compose.activity, "test\n") }
        chord(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON)
        waitFor { session.pendingPaste == "test\n" }
        compose.onNodeWithText("取消").performClick()
        assertEquals(length, session.outputCount)
        ui { copyText(compose.activity, "test") }
        chord(KeyEvent.KEYCODE_INSERT, KeyEvent.META_SHIFT_ON)
        waitFor { session.outputCount > length }
        ui {
            vm.shell.close(session)
            vm.navigate(Page.Events)
        }
        waitFor { vm.shell.sessions.isEmpty() }
        snap("events")
        if (InstrumentationRegistry.getArguments().getString("loomInbox") == "yes") mailbox(h)
        ui { vm.navigate(Page.Fleet) }
        if (extended) {
            ui { vm.shell.open(h) }
            waitFor { vm.shell.selected?.connected == true }
            ui { vm.lock() }
            assertTrue(
                ui { vm.shell.sessions.isEmpty() && vm.files.host == null && vm.statuses.isEmpty() }
            )
        }
    }
}
