package veil.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Apply at the existing MaterialTheme boundary. Keep the host's type scale and user setting. */
fun veilScheme(product: String, dark: Boolean): ColorScheme {
    val p = veilColors(product, dark)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.action, onPrimary = p.onAction, primaryContainer = p.solidSelect,
        onPrimaryContainer = p.link, inversePrimary = p.ink,
        secondary = p.link, onSecondary = p.base, secondaryContainer = p.solidHover,
        onSecondaryContainer = p.ink, tertiary = p.success, onTertiary = p.base,
        background = p.base, onBackground = p.ink, surface = p.base, onSurface = p.ink,
        surfaceTint = p.link, surfaceVariant = p.panel, onSurfaceVariant = p.sub,
        surfaceContainer = p.panel, surfaceContainerLow = p.base,
        surfaceContainerLowest = p.base, surfaceContainerHigh = p.raised,
        surfaceContainerHighest = p.raised, outline = p.edgeStrong, outlineVariant = p.line,
        error = p.error, onError = p.base, inverseSurface = p.ink, inverseOnSurface = p.base,
        scrim = Color.Black
    )
}

/** Give interactive icon containers enough room even at narrow tablet widths. */
fun Modifier.veilIconTarget(widthDp: Int): Modifier {
    val edge = maxOf(48, veilSize(widthDp).target).dp
    return sizeIn(minWidth = edge, minHeight = edge)
}

/**
 * Draw the translucent surface over a quiet, separately rendered backdrop.
 * No child blur. On a photograph, high-frequency scene or reduced-transparency setting
 * use solid=true unless your renderer already isolates and blurs the backdrop.
 */
fun Modifier.veilSurface(product: String, dark: Boolean, layer: String, solid: Boolean): Modifier {
    val radius = when (layer) {
        "body", "sheet" -> 22
        "dock" -> 18
        "tool" -> 14
        else -> error("Unknown Veil surface $layer")
    }
    val shape = RoundedCornerShape(radius.dp)
    val clipped = clip(shape)
    val panel = if (solid) clipped.background(veilColors(product, dark).base)
        else clipped.background(Brush.linearGradient(*veilStops(product, dark, layer).toTypedArray()))
    return panel.border(1.dp, Brush.linearGradient(*veilStops(product, dark, "rim").toTypedArray()), shape)
}
