package dev.serverloom.android

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.edit
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import veil.ui.*

// Presentation only. Never store these switches in the credential vault.
internal enum class PhoneMode(val label: String) { System("跟随系统"), Light("浅色"), Dark("深色") }

@Stable
internal class PhoneLook(context: Context) {
    private val prefs = context.getSharedPreferences("nodetern.appearance", Context.MODE_PRIVATE)
    var mode by mutableStateOf(PhoneMode.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: PhoneMode.System)
        private set
    var solid by mutableStateOf(prefs.getBoolean("solid", false))
        private set

    fun choose(mode: PhoneMode) {
        this.mode = mode
        prefs.edit { putString("theme", mode.name) }
    }

    fun useSolid(solid: Boolean) {
        this.solid = solid
        prefs.edit { putBoolean("solid", solid) }
    }
}

private val LocalLook = staticCompositionLocalOf<PhoneLook> { error("Missing phone appearance") }
internal val CanvasColor: Color @Composable get() = LocalVeil.current.colors.base
internal val Panel: Color @Composable get() = LocalVeil.current.colors.panel
internal val Raised: Color @Composable get() = LocalVeil.current.colors.raised
internal val Ink: Color @Composable get() = LocalVeil.current.colors.ink
internal val Muted: Color @Composable get() = LocalVeil.current.colors.dim
internal val Accent: Color @Composable get() = LocalVeil.current.colors.link
internal val Good: Color @Composable get() = LocalVeil.current.colors.success
internal val Warning: Color @Composable get() = LocalVeil.current.colors.warning
internal val Bad: Color @Composable get() = LocalVeil.current.colors.error
internal val Hair: Color @Composable get() = LocalVeil.current.colors.line

@Composable
internal fun MainActivity.PhoneTheme(content: @Composable () -> Unit) {
    val look = remember { PhoneLook(applicationContext) }
    val dark = when (look.mode) {
        PhoneMode.System -> isSystemInDarkTheme()
        PhoneMode.Light -> false
        PhoneMode.Dark -> true
    }
    val windowWidth = LocalWindowInfo.current.containerSize.width
    val width = with(LocalDensity.current) { windowWidth.toDp().value.toInt() }
    DisposableEffect(dark) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        onDispose {}
    }
    CompositionLocalProvider(LocalLook provides look) {
        VeilTheme("node", dark, width, look.solid) {
            val colors = LocalVeil.current.colors
            val shapes = remember {
                Shapes(
                    extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(13.dp),
                    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp),
                    extraLarge = RoundedCornerShape(24.dp),
                )
            }
            MaterialTheme(
                colorScheme = MaterialTheme.colorScheme.copy(
                    primary = if (dark) colors.link else colors.action,
                    onPrimary = if (dark) Color(0xFF052F36) else colors.onAction,
                    secondaryContainer = colors.solidSelect, onSecondaryContainer = colors.link,
                    surfaceContainerHigh = colors.raised, onSurfaceVariant = colors.sub,
                    outline = colors.edgeStrong.copy(alpha = .63f),
                    onError = if (dark) colors.base else Color.White,
                ),
                shapes = shapes,
            ) {
                Box(Modifier.fillMaxSize().phoneWall(dark, look.solid, colors.base)) {
                    CompositionLocalProvider(LocalContentColor provides colors.ink, content = content)
                }
            }
        }
    }
}

private fun Modifier.phoneWall(dark: Boolean, solid: Boolean, base: Color): Modifier {
    if (solid) return background(base)
    return drawWithCache {
        val sky = if (dark) listOf(Color(0xFF204978), Color(0xFF0C1B33), Color(0xFF22345E))
            else listOf(Color(0xFFBDDFFF), Color(0xFFEAF3FF), Color(0xFFC1CFFE))
        val background = Brush.verticalGradient(sky)
        val blue = Brush.radialGradient(
            listOf(if (dark) Color(0x792268AA) else Color(0x9763BDFB), Color.Transparent),
            Offset(-size.width * .16f, 0f), size.width * 1.1f,
        )
        val lagoon = Brush.radialGradient(
            listOf(if (dark) Color(0x9A006674) else Color(0x8664ECE8), Color.Transparent),
            Offset(0f, size.height * .92f), size.width * .96f,
        )
        val facet = Path().apply {
            moveTo(0f, size.height * .88f)
            lineTo(size.width, size.height * .18f)
            lineTo(size.width * .49f, size.height)
            lineTo(0f, size.height)
            close()
        }
        onDrawBehind {
            drawRect(background)
            drawRect(blue)
            drawRect(lagoon)
            drawPath(facet, Color.White.copy(alpha = if (dark) .038f else .16f))
        }
    }
}

@Composable
internal fun Modifier.phoneGlass(layer: String = "body"): Modifier {
    val style = LocalVeil.current
    val shape = RoundedCornerShape(if (layer == "dock") 22.dp else 17.dp)
    if (style.solid) return clip(shape).background(style.colors.raised).border(1.dp, Hair, shape)
    val fill = remember(style, layer) { Brush.linearGradient(*veilStops("node", style.dark, layer).toTypedArray()) }
    val edge = remember(style) { Brush.linearGradient(*veilStops("node", style.dark, "rim").toTypedArray()) }
    return clip(shape).background(fill).border(1.dp, edge, shape)
}

@Composable
internal fun PhoneAppearance() {
    val look = LocalLook.current
    PanelBox {
        Section("界面外观")
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(Hair).padding(3.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            PhoneMode.entries.forEach { choice ->
                val active = choice == look.mode
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (active) Raised else Color.Transparent)
                        .selectable(active, role = Role.RadioButton, onClick = { look.choose(choice) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(choice.label, fontSize = 14.sp, color = if (active) Accent else Ink,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        VeilSwitch("实色面板", look.solid, look::useSolid, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun GlassAction(onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    val style = LocalVeil.current
    IconButton(onClick = onClick, enabled = enabled) {
        Box(
            Modifier.size(39.dp).clip(CircleShape)
                .background(if (style.solid) Raised else style.colors.fieldFill)
                .border(1.dp, style.colors.edge, CircleShape),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

private val destinations = listOf(
    Triple(Page.Fleet, "服务器", "B163"),
    Triple(Page.Events, "告警", "B081"),
    Triple(Page.Assistant, "助手", "B126"),
    Triple(Page.Sessions, "会话", "B157"),
    Triple(Page.Settings, "设置", "B120"),
)

@Composable
internal fun PhoneDock(vm: LoomModel) {
    if (destinations.none { it.first == vm.page }) return
    Row(
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fillMaxWidth().phoneGlass("dock").selectableGroup().padding(4.dp),
    ) {
        destinations.forEach { (page, label, icon) ->
            val selected = vm.page == page
            val tint = if (selected) Accent else LocalVeil.current.colors.sub
            val count = when (page) {
                Page.Events -> vm.alerts.unread
                Page.Sessions -> vm.shell.sessions.size
                else -> 0
            }
            Column(
                Modifier.weight(1f).heightIn(min = 58.dp).clip(RoundedCornerShape(17.dp))
                    .selectable(selected, role = Role.Tab, onClick = { vm.navigate(page) }),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.size(50.dp, 31.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.matchParentSize().clip(CircleShape)
                        .background(if (selected) Accent.copy(alpha = .14f) else Color.Transparent))
                    BadgedBox(badge = {
                        if (count > 0) Badge(
                            containerColor = if (page == Page.Events) Bad else Accent,
                            contentColor = CanvasColor,
                        ) { Text(count.toString()) }
                    }) { VeilIcon(icon, size = 22.dp, tint = tint) }
                }
                Text(label, color = tint, fontSize = 12.sp, lineHeight = 18.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
internal fun AssistantMark() {
    val tint = Accent
    Box(Modifier.fillMaxWidth().height(104.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val center = size.width / 2
            val middle = size.height / 2
            val gap = 7.dp.toPx()
            val start = 45.dp.toPx()
            val count = ((center - start) / gap).toInt()
            drawCircle(tint.copy(alpha = .08f), 46.dp.toPx())
            drawCircle(tint.copy(alpha = .11f), 39.dp.toPx())
            for (i in 0 until count) {
                val height = (3 + (i * 17 % 13)).dp.toPx()
                for (direction in -1..1 step 2) {
                    val x = center + direction * (start + gap * i)
                    drawLine(
                        tint.copy(alpha = .57f * (1f - i.toFloat() / count)),
                        Offset(x, middle - height), Offset(x, middle + height),
                        1.8.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
        }
        Box(
            Modifier.size(64.dp).phoneGlass("dock"),
            contentAlignment = Alignment.Center,
        ) { VeilIcon("B126", size = 32.dp, tint = tint) }
    }
}
