package dev.serverloom.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

internal const val ALERT_CHANNEL = "watch-events"

// Android can offer arm64 on an x86_64 device through its native bridge.
// That bridge can advertise CPUID, then fail on the Go runtime's MIDR_EL1
// read before a Kotlin exception can be caught. The universal APK includes
// a native x86_64 library. Check before initializing Go, including workers.
internal fun Context.needsUniversalPackage(): Boolean =
    Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "x86_64" &&
        applicationInfo.nativeLibraryDir?.substringAfterLast('/') == "arm64"

class LoomApp : Application() {
    internal val assistantRuntime by lazy { AssistantRuntime(this) }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL,
                    "巡检告警与恢复",
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
    }
}

class MainActivity : FragmentActivity() {
    private val vm: LoomModel by viewModels()
    private var needsUpdate = false
    private var notifyOpen = mutableStateOf<Intent?>(null)
    private lateinit var prompt: BiometricPrompt
    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) vm.lock()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        if (!BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        needsUpdate = needsUniversalPackage()
        if (needsUpdate) {
            setContent {
                MaterialTheme(colorScheme = palette) {
                    Surface(modifier = Modifier.fillMaxSize(), color = CanvasColor) {
                        Gate(
                            "请安装通用版",
                            "此设备使用 x86_64，无法可靠运行 ARM64 专用包。请用同签名的通用 APK 覆盖安装，保留现有连接和密钥。",
                            "关闭",
                            ::finish,
                        )
                    }
                }
            }
            return
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        prompt =
            BiometricPrompt(
                this,
                ContextCompat.getMainExecutor(this),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult
                    ) {
                        vm.authenticated()
                    }
                },
            )
        notifyOpen.value = intent.takeIf { it.action in setOf("dev.serverloom.OPEN_EVENTS", OPEN_SERVICES) }
        setContent {
            MaterialTheme(colorScheme = palette) {
                Surface(modifier = Modifier.fillMaxSize(), color = CanvasColor) {
                    val pending by notifyOpen
                    LaunchedEffect(pending, vm.ready, vm.locked) {
                        val request = pending
                        if (request != null && vm.ready && !vm.locked) {
                            if (vm.files.change != null || vm.files.busy || vm.files.transferPlan != null || vm.writing ||
                                vm.page == Page.Edit || vm.page == Page.Import || vm.page == Page.Assistant) {
                                vm.notice = "有新的监控通知。请先完成当前操作，再打开告警。"
                            } else if (request.action == OPEN_SERVICES) {
                                val batch = request.getStringExtra("batch").orEmpty()
                                if (batch.matches(Regex("[a-f0-9-]{36}"))) {
                                    vm.navigate(Page.Fleet)
                                    vm.services.follows.noticeBatch = batch
                                }
                            } else {
                                vm.alerts.focusNotice(
                                    request.getStringExtra("batch").orEmpty(),
                                    request.getIntExtra("count", 0),
                                )
                                vm.navigate(Page.Events)
                            }
                            notifyOpen.value = null
                            if (request === intent) intent.action = Intent.ACTION_MAIN
                        }
                    }
                    when {
                        vm.locked -> {
                            LaunchedEffect(Unit) { askUnlock() }
                            Gate("NodeTern 已锁定", "使用系统锁屏凭据或生物识别继续。", "解锁", ::askUnlock)
                        }
                        vm.storageError.isNotBlank() ->
                            Gate("暂时无法读取", vm.storageError, "重试", vm::retryLoad)
                        !vm.ready ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        else -> LoomContent(vm)
                    }
                }
            }
        }
    }

    private fun askUnlock() {
        if (!vm.secured()) return
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("解锁 NodeTern")
                .setAllowedAuthenticators(
                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
                .build()
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Keep the original task identity. A notification is a one-shot
        // navigation request, not a new launcher intent to replay on rotation.
        if (intent.action in setOf("dev.serverloom.OPEN_EVENTS", OPEN_SERVICES)) notifyOpen.value = intent
    }

    override fun onStart() {
        super.onStart()
        if (!needsUpdate) vm.resume()
    }

    override fun onStop() {
        if (!needsUpdate && !isChangingConfigurations) vm.pause()
        super.onStop()
    }

    override fun onDestroy() {
        if (!needsUpdate) unregisterReceiver(screenReceiver)
        super.onDestroy()
    }
}

internal val CanvasColor = Color(0xFF0B1017)
internal val Panel = Color(0xFF141D29)
internal val Raised = Color(0xFF1C2837)
internal val Ink = Color(0xFFE8EFF7)
internal val Muted = Color(0xFFA2B4C6)
internal val Accent = Color(0xFF32E2C6)
internal val Good = Color(0xFF71DB9A)
internal val Warning = Color(0xFFF2C06F)
internal val Bad = Color(0xFFFF8992)
internal val Hair = Color(0xFF293748)
internal val Mono = androidx.compose.ui.text.font.FontFamily.Monospace
private val palette =
    darkColorScheme(
        primary = Accent,
        onPrimary = Color(0xFF032B32),
        secondary = Accent,
        onSecondary = CanvasColor,
        secondaryContainer = Color(0xFF153943),
        onSecondaryContainer = Accent,
        primaryContainer = Color(0xFF153943),
        onPrimaryContainer = Accent,
        surface = Panel,
        onSurface = Ink,
        background = CanvasColor,
        onBackground = Ink,
        surfaceVariant = Raised,
        onSurfaceVariant = Muted,
        outline = Color(0xFF62778B),
        outlineVariant = Hair,
        surfaceContainer = Panel,
        surfaceContainerHigh = Raised,
        surfaceContainerHighest = Raised,
        surfaceContainerLow = Panel,
        surfaceContainerLowest = CanvasColor,
        error = Bad,
        inverseSurface = Color(0xFF243747),
        inverseOnSurface = Ink,
        inversePrimary = Accent,
    )

@Composable
private fun Gate(title: String, message: String, label: String, act: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.drawable.ic_loom), null, Modifier.size(58.dp))
        Spacer(Modifier.height(20.dp))
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(message, Modifier.padding(vertical = 16.dp), color = Muted)
        Button(onClick = act) { Text(label) }
    }
}

private val destinations =
    listOf(
        Triple(Page.Fleet, "服务器", Icons.Outlined.Dns),
        Triple(Page.Events, "告警", Icons.Outlined.Notifications),
        Triple(Page.Assistant, "助手", Icons.Outlined.AutoAwesome),
        Triple(Page.Sessions, "会话", Icons.Outlined.Terminal),
        Triple(Page.Settings, "设置", Icons.Outlined.Settings),
    )

@Composable
internal fun LoomContent(vm: LoomModel) {
    val page = vm.page
    val root = destinations.any { it.first == page }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm.notice) {
        val text = vm.notice
        if (text.isNotBlank()) {
            snackbar.showSnackbar(text, duration = SnackbarDuration.Short)
            if (vm.notice == text) vm.notice = ""
        }
    }
    BackHandler(enabled = page != Page.Fleet && !vm.writing) { vm.back() }
    Scaffold(
        containerColor = CanvasColor,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            SnackbarHost(
                snackbar,
                Modifier.padding(bottom = if (page == Page.Terminal) 56.dp else 0.dp),
            )
        },
        bottomBar = {
            if (root) {
                NavigationBar(containerColor = Panel, tonalElevation = 0.dp) {
                    destinations.forEach { (p, label, icon) ->
                        NavigationBarItem(
                            page == p,
                            { vm.navigate(p) },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        val n =
                                            when (p) {
                                                Page.Events -> vm.alerts.unread
                                                Page.Sessions -> vm.shell.sessions.size
                                                else -> 0
                                            }
                                        if (n > 0)
                                            Badge(
                                                containerColor =
                                                    if (p == Page.Events) Bad else Accent,
                                                contentColor = CanvasColor,
                                            ) {
                                                Text(n.toString())
                                            }
                                    }
                                ) {
                                    Icon(icon, null)
                                }
                            },
                            label = { Text(label) },
                            colors =
                                NavigationBarItemDefaults.colors(
                                    selectedTextColor = Accent,
                                    selectedIconColor = Accent,
                                    unselectedTextColor = Muted,
                                    unselectedIconColor = Muted,
                                ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().consumeWindowInsets(padding).imePadding()) {
            if (vm.writing) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (page) {
                Page.Fleet -> FleetScreen(vm)
                Page.Assistant -> AssistantScreen(vm)
                Page.Patrol -> PatrolScreen(vm)
                Page.Overview -> vm.target?.let { OverviewScreen(vm, it) }
                Page.Import -> ImportScreen(vm)
                Page.Export -> ExportScreen(vm)
                Page.Edit -> EditScreen(vm)
                Page.Settings -> SettingsScreen(vm)
                Page.Updates -> UpdatesScreen(vm.updates, vm::back)
                Page.Files -> FilesScreen(vm)
                Page.Terminal ->
                    vm.shell.selected?.let { session ->
                        key(session.id) { TerminalScreen(vm, session) }
                    }
                Page.Sessions -> SessionScreen(vm)
                Page.Events -> EventsScreen(vm)
                Page.Pair -> PairScreen(vm)
            }
        }
    }
    if (vm.error.isNotBlank())
        AlertDialog(
            onDismissRequest = { vm.error = "" },
            title = { Text("操作提示") },
            text = { Text(vm.error) },
            confirmButton = { TextButton({ vm.error = "" }) { Text("知道了") } },
        )
    vm.unlockId?.let { id ->
        val h = vm.inventory.hosts.firstOrNull { it.id == id } ?: return@let
        var phrase by remember(id) { mutableStateOf("") }
        val cancel = {
            vm.intended = null
            vm.unlockId = null
        }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("解锁 ${h.name} 的私钥") },
            text = { SecretInput(phrase, { phrase = it }, "私钥口令，仅本次解锁有效") },
            confirmButton = {
                TextButton({ vm.unlock(h, phrase) }, enabled = phrase.isNotEmpty()) { Text("解锁") }
            },
            dismissButton = { TextButton(cancel) { Text("取消") } },
        )
    }
}

@Composable
internal fun SecretInput(value: String, change: (String) -> Unit, label: String) {
    OutlinedTextField(
        value,
        change,
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
}

@Composable
internal fun Top(
    title: String,
    caption: String = "",
    back: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 62.dp)
            .padding(start = if (back == null) 18.dp else 4.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontWeight = FontWeight.SemiBold,
                fontSize = if (back == null) 22.sp else 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (caption.isNotBlank())
                Text(
                    caption,
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        actions()
    }
}

@Composable
internal fun PanelBox(modifier: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().background(Panel, RoundedCornerShape(17.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = body,
    )
}

@Composable
internal fun Section(title: String) {
    Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) = Note(text, Muted, modifier)

@Composable
internal fun Note(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text, modifier, color = color, fontSize = 13.sp, lineHeight = 20.sp)
}

@Composable
internal fun Label(text: String, color: Color = Accent) {
    Text(
        text,
        Modifier.background(color.copy(alpha = .12f), RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        color = color,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
internal fun Symbol(icon: ImageVector, tint: Color = Accent) {
    Box(
        Modifier.size(42.dp).background(tint.copy(alpha = .11f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(21.dp))
    }
}

@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    detail: String,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Symbol(icon)
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
        Note(detail)
        actions()
    }
}

@Composable
internal fun Confirm(
    title: String,
    body: String,
    label: String,
    dismiss: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(confirm) { Text(label) } },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
    )
}
