package dev.serverloom.android

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/** Black-box test of the separate, signed, non-debuggable APK. Emulator only. */
@RunWith(AndroidJUnit4::class)
class InstalledReleaseTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val release = "dev.serverloom.android"
    private val name = "QA-loopback"

    private fun nodes(n: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = buildList {
        add(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let { addAll(nodes(it)) }
    }

    private fun find(label: String, picker: Boolean = false, prefix: Boolean = false): AccessibilityNodeInfo {
        val end = SystemClock.elapsedRealtime() + if (label.startsWith("CMR ")) 60_000 else 14_000
        val allowed =
            if (picker) setOf("com.android.documentsui", "com.google.android.documentsui")
            else setOf(release)
        var nodes = listOf<AccessibilityNodeInfo>()
        val changingRow = label in setOf("磁盘超限", "94%", "检查收藏", "取消收藏 edge-01")
        while (SystemClock.elapsedRealtime() < end) {
            if (changingRow && Build.VERSION.SDK_INT >= 37) instrumentation.uiAutomation.clearCache()
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && root.packageName.toString() in allowed) {
                // A group probe reorders the lazy list as results arrive. Re-read
                // the actual row labels instead of a cached progress indicator.
                if (changingRow && Build.VERSION.SDK_INT < 37) root.refresh()
                nodes = nodes(root)
                if (changingRow && Build.VERSION.SDK_INT < 37) {
                    nodes.filter {
                        it.text?.toString() in setOf("查询中", "待检查", "上次读数", "结果已过时", "检查全部") ||
                            it.contentDescription?.toString() == "收藏 edge-01"
                    }.forEach { it.refresh() }
                }
                // Compose can reuse the same virtual button ID after a WebView
                // selection. Refresh its cached label on older Android too.
                if (label == "复制") {
                    nodes.filter { it.text?.toString() == "选行" }.forEach { it.refresh() }
                }
                nodes
                    .firstOrNull {
                        it.text?.toString()?.lines()?.any { text -> if (prefix) text.startsWith(label) else text == label } == true ||
                            it.contentDescription?.toString() == label ||
                            it.hintText?.toString() == label
                    }
                    ?.let {
                        return it
                    }
                if (
                    label in
                        setOf(
                            "生成密钥",
                            "复制公钥",
                            "已保存设备加密的私钥",
                            "查看公钥",
                            "edge-01",
                            "服务状态",
                            "jobs-worker",
                            "sync-worker.service",
                            "SSH 终端",
                            "文件",
                            "本机加密草稿",
                            "恢复草稿",
                            "本机已加密 · 9 B",
                            "已载入本机草稿 · 尚未写入远端",
                            "版本与更新",
                            "选择 APK",
                            "重新选择 APK",
                            "监控历史",
                            "7 天",
                            "从左到右，逐行至现在 · 每格 6 小时",
                            "上次检查中断 · ",
                            "异常待确认 1/2",
                            "上次有效读数 · ",
                            "维护静默",
                            "管理静默",
                            "上次尝试 · ",
                            "服务异常 · 异常退出",
                        )
                )
                    nodes
                        .firstOrNull { it.isScrollable }
                        ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            SystemClock.sleep(180)
        }
        error(
            "No accessibility label $label. Controls " +
                nodes.mapNotNull { it.className }.distinct()
        )
    }

    private fun tap(label: String, picker: Boolean = false) {
        repeat(5) {
            var n: AccessibilityNodeInfo? = find(label, picker)
            while (n != null) {
                if (
                    n.isClickable &&
                        n.isEnabled &&
                        n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ) {
                    SystemClock.sleep(480)
                    return
                }
                n = n.parent
            }
            SystemClock.sleep(200)
        }
        // Android 10 DocumentsUI uses a touch handler on the list rather than
        // a clickable accessibility node. Limit the tap to the QA file row.
        if (picker && label.matches(Regex("loom[0-9]+\\.(servers|apk)"))) {
            val row = find(label, true)
            check(row.isVisibleToUser && row.isEnabled)
            val bounds = Rect().also { row.getBoundsInScreen(it) }
            check(!bounds.isEmpty)
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val touch =
                    MotionEvent.obtain(
                        time,
                        SystemClock.uptimeMillis(),
                        action,
                        bounds.exactCenterX(),
                        bounds.exactCenterY(),
                        0,
                    )
                try {
                    touch.source = InputDevice.SOURCE_TOUCHSCREEN
                    check(instrumentation.uiAutomation.injectInputEvent(touch, true))
                } finally {
                    touch.recycle()
                }
            }
            SystemClock.sleep(480)
            return
        }
        error("Cannot activate $label")
    }

    private fun checkLocalApk(mode: String) {
        val context = instrumentation.targetContext
        val file = "loom" + System.nanoTime() % 10000000 + ".apk"
        val fixture = if (mode == "debugApk") java.io.File(context.applicationInfo.sourceDir)
            else java.io.File(checkNotNull(context.getExternalFilesDir(null)), "$mode.apk")
        check(fixture.isFile)
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        fixture.inputStream().use { input ->
            checkNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it, 128 * 1024) }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        tap("设置")
        tap("版本与更新")
        find("检查更新")
        tap("选择 APK")
        tap(file, picker = true)
        find(when (mode) {
            "sameApk" -> "与当前版本相同"
            "oldApk" -> "所选版本过旧"
            "armApk" -> "此安装包不适合本机"
            else -> "应用包名不符"
        })
        find("复制本地文件 SHA-256")
        find("重新选择 APK")
    }

    private fun importFixture(afterUpgrade: Boolean) {
        if (afterUpgrade) {
            find(name)
            tap("设置")
        } else find("连接第一台服务器")
        val file = "loom" + System.nanoTime() % 10000000 + ".servers"
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            }
        val resolver = instrumentation.targetContext.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        instrumentation.context.assets.open("isolated.servers").use { input ->
            checkNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it) }
        }
        tap("导入桌面连接包")
        tap("选择 .servers 文件")
        tap(file, picker = true)
        find("已选择文件 · 更换")
        fill("连接包口令", " 手机互通 Synthetic 2026 ")
        tap("解密并预览")
        tap("已核对并信任所选主机指纹")
        tap("导入所选 8 台")
    }

    private fun checkFavorite(read: Boolean) {
        find("运维总览")
        if (!read) tap("收藏 edge-01")
        find("取消收藏 edge-01")
        tap("收藏")
        find("检查收藏")
        find("demo@127.0.0.1:34227")
        tap("检查收藏")
        find("磁盘超限")
        find("94%")
        find("取消收藏 edge-01")
    }

    private fun checkDirect(afterUpgrade: Boolean) {
        if (afterUpgrade) tap("实验组")
        find("demo@127.0.0.1:34227")
        tap(if (afterUpgrade) "检查本组" else "检查全部")
        find("磁盘超限")
        tap("edge-01")
        find("demo@127.0.0.1:34227")
        tap("文件")
        find("service.log")
        tap("关闭文件管理器")
        tap("SSH 终端")
        find("SSH 已连接 · 长按选中，拖动调整范围")
        tap("输入命令")
        fill("命令或中文文本", "隔离测试甲\n隔离测试乙")
        tap("填入终端")
        tap("确认粘贴")
        tap("选行")
        tap("复制")
        tap("关闭 SSH")
        tap("断开")
        find("还没有终端会话")
        // Clipboard reads require focus. Bring the instrumentation's own
        // debug activity back, then compare only the synthetic PTY text.
        tap("服务器")
        find(if (afterUpgrade) "检查本组" else "检查全部")
        check(
            instrumentation.uiAutomation.performGlobalAction(
                AccessibilityService.GLOBAL_ACTION_BACK
            )
        )
        val app = instrumentation.targetContext
        val until = SystemClock.elapsedRealtime() + 5000
        while (SystemClock.elapsedRealtime() < until) {
            if (instrumentation.uiAutomation.rootInActiveWindow?.packageName == app.packageName) {
                val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
                if (
                    clip?.description?.label == "SSH" &&
                        clip.getItemAt(0).text?.contains("隔离测试乙") == true
                )
                    return
            }
            SystemClock.sleep(180)
        }
        error("Signed terminal clipboard round trip failed")
    }

    private fun fill(label: String, value: String) {
        var n: AccessibilityNodeInfo? = find(label)
        while (n != null) {
            val field = nodes(n).firstOrNull { it.isEditable }
            if (field != null) {
                check(
                    field.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                value,
                            )
                        },
                    )
                )
                SystemClock.sleep(200)
                return
            }
            n = n.parent
        }
        error("Cannot fill $label")
    }

    private fun answerPermission(allow: Boolean) {
        val end = SystemClock.elapsedRealtime() + 6500
        val controllers =
            setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")
        val button = if (allow) "permission_allow_button" else "permission_deny_button"
        while (SystemClock.elapsedRealtime() < end) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null && root.packageName.toString() in controllers) {
                val controls = nodes(root)
                if (
                    controls.any {
                        it.text?.contains("NodeTern") == true || it.text?.contains("巡燕") == true
                    }
                ) {
                    val control = controls.firstOrNull {
                        it.viewIdResourceName?.endsWith(":id/$button") == true
                    }
                    if (
                        control != null &&
                            control.isEnabled &&
                            control.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ) {
                        SystemClock.sleep(550)
                        return
                    }
                }
            }
            SystemClock.sleep(180)
        }
        error("No NodeTern permission request for $button")
    }

    // Dedicated API 37 simulators only, before any system permission decision.
    private fun checkPermissions(allowNetwork: Boolean) {
        check(Build.VERSION.SDK_INT >= 37)
        find("demo@127.0.0.1:34227")
        tap("设置")
        tap("允许访问局域网")
        answerPermission(allowNetwork)
        find(if (allowNetwork) "局域网连接权限已授予" else "前往应用权限设置")
        tap("告警")
        tap("配对桌面通知")
        tap("允许通知")
        answerPermission(false)
        find("通知未授权时仍可在应用内查看记录。")
        tap("返回")
        tap("直接检查服务器")
        find("检查全部")
    }

    // Run draftSave, reinstall the same signed APK to end its process, then
    // run draftRead. No remote write is approved in either phase.
    private fun checkDraft(read: Boolean) {
        find("demo@127.0.0.1:34227")
        tap("edge-01")
        find("demo@127.0.0.1:34227")
        tap("文件")
        find("service.log")
        tap("新建文本")
        val filename = "loom-beta2-draft-check.ini"
        val contents = "sample=42"
        if (!read) {
            fill("名称", filename)
            fill("UTF-8 文本", contents)
            tap("本机加密草稿")
            find("本机已加密 · 9 B")
        } else {
            tap("恢复草稿")
            tap(filename)
            find(contents)
            tap("载入本机草稿")
            find("已载入本机草稿 · 尚未写入远端")
            tap("核对变更")
            find("确认新建文本")
            find(contents)
            tap("返回修改")
        }
    }

    @Test
    fun firstInstallAndUpdate() {
        val mode = InstrumentationRegistry.getArguments().getString("loomRelease")
        Assume.assumeTrue(
            mode in
                setOf(
                    "seed",
                    "upgrade",
                    "fresh",
                    "brand",
                    "direct",
                    "services",
                    "followSave",
                    "followRead",
                    "monitorSave",
                    "monitorPause",
                    "monitorRead",
                    "watchQuiet",
                    "watchResume",
                    "watchHistory",
                    "watchDoctor",
                    "watchContinue",
                    "watchGap",
                    "watchReport",
                    "resume",
                    "resumeGroup",
                    "favoriteSave",
                    "favoriteRead",
                    "afterUpgrade",
                    "deny",
                    "lan",
                    "assistant",
                    "audit",
                    "loginSave",
                    "loginRead",
                    "translated",
                    "draftSave",
                    "draftRead",
                    "sameApk",
                    "oldApk",
                    "armApk",
                    "debugApk",
                )
        )
        check(BuildConfig.DEBUG && Build.MODEL.contains("sdk", ignoreCase = true))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity {
                it.startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(ComponentName(release, "$release.MainActivity"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            }
            if (mode != null && mode.endsWith("Apk")) {
                checkLocalApk(mode)
                return
            }
            if (mode == "deny" || mode == "lan") {
                checkPermissions(mode == "lan")
                return
            }
            if (mode == "draftSave" || mode == "draftRead") {
                checkDraft(mode == "draftRead")
                return
            }
            if (mode == "translated") {
                find("请安装通用版")
                find("关闭")
                return
            }
            if (mode == "followSave") {
                tap("edge-01")
                tap("服务状态")
                tap("关注 jobs-worker")
                find("取消关注 jobs-worker")
                tap("关闭服务状态")
                return
            }
            if (mode in setOf("watchQuiet", "watchResume", "watchHistory", "watchDoctor")) {
                tap("关注服务")
                find("待核对 1")
                if (mode == "watchDoctor") {
                    tap("后台诊断")
                    find("WorkManager · ", prefix = true)
                    find("默认网络 · ", prefix = true)
                    tap("关闭诊断")
                } else {
                    tap("变化记录 jobs-worker edge-01")
                    val last = find("上次有效读数 · ", prefix = true)
                    check(!last.text.toString().contains("尚无记录"))
                    when (mode) {
                        "watchQuiet" -> {
                            tap("维护静默")
                            tap("30 分钟")
                            tap("确认维护静默")
                            find("管理静默")
                        }
                        "watchResume" -> {
                            tap("管理静默")
                            tap("确认结束静默")
                            find("维护静默")
                        }
                        "watchHistory" -> {
                            tap("监控历史")
                            tap("7 天")
                            find("从左到右，逐行至现在 · 每格 6 小时")
                        }
                    }
                }
                tap("关闭关注服务")
                return
            }
            if (mode in setOf("watchContinue", "watchGap", "watchReport")) {
                tap("关注服务")
                tap("变化记录 jobs-worker edge-01")
                if (mode == "watchContinue") {
                    tap("继续监控")
                    tap("仅记录")
                    find("监控中 1")
                    find("异常待确认 1/2")
                } else if (mode == "watchGap") {
                    // First successful sample after an interruption must start
                    // a new confirmation window, even after an OS restart.
                    find("监控中 1")
                    find("异常待确认 1/2")
                } else {
                    find("未恢复 1")
                    find("服务异常 · 异常退出")
                }
                for (text in listOf("上次尝试 · ", "上次有效读数 · ")) {
                    val value = find(text, prefix = true).text.toString().lines().first { it.startsWith(text) }
                    check(!value.contains("尚无记录"))
                    println("Signed service sample " + value.take(38))
                }
                if (mode == "watchGap") {
                    val gap = find("上次检查中断 · ", prefix = true).text.toString()
                    println("Signed service sample " + gap.take(85))
                }
                if (mode == "watchReport") {
                    tap("暂停监控")
                    find("继续监控")
                    // Reading the last event can scroll the counters off
                    // screen. Reopen the board and check the persisted state.
                    tap("关闭关注服务")
                    tap("关注服务")
                    find("监控中 0")
                    find("已暂停 1")
                    find("未恢复 1")
                }
                tap("关闭关注服务")
                return
            }
            if (mode in setOf("monitorSave", "monitorPause", "monitorRead")) {
                tap("关注服务")
                find("待核对 1")
                tap("变化记录 jobs-worker edge-01")
                if (mode == "monitorSave") {
                    // An existing follow must not grant permission to check in the background.
                    tap("开启监控")
                    find("开启后台监控")
                    tap("仅记录")
                    find("监控中 1")
                    find("异常待确认 1/2")
                } else if (mode == "monitorPause") {
                    find("监控中 1")
                    find("异常待确认 1/2")
                    tap("暂停监控")
                    find("继续监控")
                } else {
                    find("监控中 0")
                    find("继续监控")
                    find("已暂停，保留原监控记录。")
                }
                tap("关闭关注服务")
                return
            }
            if (mode == "followRead") {
                tap("关注服务")
                find("待核对 1")
                tap("刷新 · 1 台")
                find("异常 1")
                tap("变化记录 jobs-worker edge-01")
                find("开始关注 · 异常退出")
                tap("关闭关注服务")
                return
            }
            if (mode == "services") {
                find("demo@127.0.0.1:34227")
                tap("edge-01")
                tap("服务状态")
                find("jobs-worker")
                find("异常退出")
                find("sync-worker.service")
                tap("关闭服务状态")
                find("SSH 终端")
                return
            }
            if (mode == "loginSave" || mode == "loginRead") {
                // Only the isolated offline emulator with this test's seeded SSH identity.
                val network = instrumentation.targetContext
                    .getSystemService(android.net.ConnectivityManager::class.java)
                check(network.activeNetwork == null)
                find("edge-01")
                tap("助手")
                if (mode == "loginSave") {
                    find("CMR ${BuildConfig.CMR_VERSION} · 已就绪")
                    tap("在此设备记住登录")
                    find("CMR ${BuildConfig.CMR_VERSION} · 已就绪")
                    tap("使用 API Key")
                    fill("OpenAI API Key", "offline-fixture-" + newId())
                    tap("载入密钥")
                }
                find("CMR ${BuildConfig.CMR_VERSION} · 已登录")
                tap("账号和用量")
                find("已登录 · 本机已保存")
                find("OpenAI API Key")
                if (mode == "loginRead") {
                    tap("退出账号")
                    find("重新连接")
                }
                return
            }
            if (mode == "audit") {
                find("edge-01")
                tap("助手")
                find("CMR ${BuildConfig.CMR_VERSION} · 已就绪")
                tap("对话与审批记录")
                tap("操作记录")
                find("edge-01 · 手动巡检")
                return
            }
            if (mode == "assistant") {
                tap("助手")
                find("CMR ${BuildConfig.CMR_VERSION} · 已就绪")
                find("在此设备记住登录")
                find("使用 ChatGPT 登录")
                tap("使用 API Key")
                find("OpenAI API Key")
                return
            }
            if (mode == "fresh" || mode == "brand") {
                find("NodeTern")
                find("巡燕")
                if (mode == "fresh") find("连接第一台服务器")
                tap("设置")
                find("NodeTern · ${BuildConfig.VERSION_NAME}")
                return
            }
            if (mode == "favoriteSave" || mode == "favoriteRead") {
                checkFavorite(mode == "favoriteRead")
                return
            }
            if (mode in setOf("direct", "resume", "resumeGroup", "afterUpgrade")) {
                if (mode == "direct" || mode == "afterUpgrade") importFixture(mode == "afterUpgrade")
                checkDirect(mode == "afterUpgrade" || mode == "resumeGroup")
                return
            }
            if (mode == "seed") {
                find("连接第一台服务器")
                tap("手动添加服务器")
                fill("名称", name)
                fill("主机地址", "127.0.0.1")
                fill("SSH 用户名", "demo")
                tap("生成密钥")
                find("复制公钥")
                tap("保存")
                find(name)
            } else {
                tap(name)
                tap("编辑连接")
                find("已保存设备加密的私钥")
                tap("查看公钥")
                find("复制公钥")
            }
        } finally {
            scenario.close()
        }
    }
}
