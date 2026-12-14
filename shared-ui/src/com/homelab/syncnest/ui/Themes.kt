package com.homelab.syncnest.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * One colour theme. Most palettes follow well-known editor themes (Dracula, Nord, Catppuccin,
 * Tokyo Night, Gruvbox, One Dark, Rosé Pine, Solarized, GitHub); the rest are SyncNest's own.
 */
class Palette(
    val id: String,
    val name: String,
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val text: Color,
    val muted: Color,
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val error: Color
) {
    /** Text drawn on top of [c]. */
    private fun on(c: Color) = if (c.luminance() > 0.42f) Color(0xFF111318) else Color(0xFFFFFFFF)

    fun scheme(): ColorScheme {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        fun container(c: Color) = lerp(surface, c, if (dark) 0.28f else 0.18f)
        // Dark themes raise surfaces by lightening them; light themes by a slight grey tint, so
        // cards and dial tracks stay visible on a white background.
        val high = if (dark) surfaceHigh else lerp(surface, muted, 0.13f)
        val variant = if (dark) surfaceHigh else lerp(surface, muted, 0.2f)
        return base.copy(
            primary = primary, onPrimary = on(primary),
            primaryContainer = container(primary), onPrimaryContainer = text,
            secondary = secondary, onSecondary = on(secondary),
            secondaryContainer = container(secondary), onSecondaryContainer = text,
            tertiary = tertiary, onTertiary = on(tertiary),
            tertiaryContainer = container(tertiary), onTertiaryContainer = text,
            error = error, onError = on(error),
            errorContainer = container(error), onErrorContainer = text,
            background = background, onBackground = text,
            surface = background, onSurface = text,
            surfaceVariant = variant, onSurfaceVariant = muted,
            surfaceTint = primary,
            surfaceDim = lerp(background, Color.Black, 0.06f),
            surfaceBright = if (dark) lerp(surface, surfaceHigh, 0.5f) else surfaceHigh,
            surfaceContainerLowest = if (dark) lerp(background, surface, 0.25f) else surfaceHigh,
            surfaceContainerLow = lerp(background, surface, 0.6f),
            surfaceContainer = surface,
            surfaceContainerHigh = lerp(surface, high, 0.5f),
            surfaceContainerHighest = high,
            outline = muted, outlineVariant = lerp(variant, muted, 0.35f),
            inverseSurface = text, inverseOnSurface = background, inversePrimary = lerp(primary, background, 0.4f)
        )
    }
}

private fun c(hex: Long) = Color(0xFF000000 or hex)

object Themes {
    const val SYSTEM = "system"

    val all: List<Palette> = listOf(
        // ---- Dark ----
        Palette("midnight", "SyncNest Midnight", true, c(0x11131A), c(0x1D1F27), c(0x2A2D38), c(0xE3E5EE), c(0x9CA2B5),
            c(0xB6C4FF), c(0x80D4DA), c(0xF2B8E0), c(0xFFB4AB)),
        Palette("dracula", "Dracula", true, c(0x282A36), c(0x313343), c(0x44475A), c(0xF8F8F2), c(0x8C93BD),
            c(0xBD93F9), c(0xFF79C6), c(0x50FA7B), c(0xFF5555)),
        Palette("nord", "Nord", true, c(0x2E3440), c(0x3B4252), c(0x434C5E), c(0xECEFF4), c(0xA5AEC0),
            c(0x88C0D0), c(0x81A1C1), c(0xA3BE8C), c(0xBF616A)),
        Palette("mocha", "Catppuccin Mocha", true, c(0x1E1E2E), c(0x292A3C), c(0x45475A), c(0xCDD6F4), c(0xA6ADC8),
            c(0xCBA6F7), c(0x89B4FA), c(0x94E2D5), c(0xF38BA8)),
        Palette("tokyo", "Tokyo Night", true, c(0x1A1B26), c(0x24283B), c(0x2F3549), c(0xC0CAF5), c(0x8089B3),
            c(0x7AA2F7), c(0xBB9AF7), c(0x7DCFFF), c(0xF7768E)),
        Palette("gruvbox-dark", "Gruvbox Dark", true, c(0x282828), c(0x32302F), c(0x504945), c(0xEBDBB2), c(0xA89984),
            c(0xFE8019), c(0xFABD2F), c(0x8EC07C), c(0xFB4934)),
        Palette("onedark", "One Dark", true, c(0x21252B), c(0x282C34), c(0x353B45), c(0xD7DAE0), c(0x9DA5B4),
            c(0x61AFEF), c(0xC678DD), c(0x98C379), c(0xE06C75)),
        Palette("rosepine", "Rosé Pine", true, c(0x191724), c(0x1F1D2E), c(0x2A273F), c(0xE0DEF4), c(0x908CAA),
            c(0xC4A7E7), c(0xEBBCBA), c(0x9CCFD8), c(0xEB6F92)),
        Palette("solarized-dark", "Solarized Dark", true, c(0x002B36), c(0x073642), c(0x0E4552), c(0xEEE8D5), c(0x93A1A1),
            c(0x268BD2), c(0x2AA198), c(0xB58900), c(0xDC322F)),
        Palette("amoled", "AMOLED Black", true, c(0x000000), c(0x101012), c(0x1E1E22), c(0xF2F2F2), c(0x9E9EA6),
            c(0x00E5FF), c(0x76FF03), c(0xFFD54F), c(0xFF5370)),
        // ---- Light ----
        Palette("daylight", "SyncNest Daylight", false, c(0xF7F8FC), c(0xEDEFF7), c(0xFFFFFF), c(0x1A1C22), c(0x5A5F70),
            c(0x1F4FD8), c(0x00696E), c(0x8E3F78), c(0xBA1A1A)),
        Palette("latte", "Catppuccin Latte", false, c(0xEFF1F5), c(0xE6E9EF), c(0xFFFFFF), c(0x4C4F69), c(0x6C6F85),
            c(0x8839EF), c(0x1E66F5), c(0x179299), c(0xD20F39)),
        Palette("github", "GitHub Light", false, c(0xFFFFFF), c(0xF6F8FA), c(0xFFFFFF), c(0x1F2328), c(0x656D76),
            c(0x0969DA), c(0x8250DF), c(0x1A7F37), c(0xCF222E)),
        Palette("solarized-light", "Solarized Light", false, c(0xFDF6E3), c(0xEEE8D5), c(0xFFFBEF), c(0x073642), c(0x586E75),
            c(0x268BD2), c(0x2AA198), c(0xB58900), c(0xDC322F)),
        Palette("nord-light", "Nord Snow", false, c(0xECEFF4), c(0xE5E9F0), c(0xF8F9FB), c(0x2E3440), c(0x4C566A),
            c(0x5E81AC), c(0x88C0D0), c(0xA3BE8C), c(0xBF616A)),
        Palette("gruvbox-light", "Gruvbox Light", false, c(0xFBF1C7), c(0xF2E5BC), c(0xFFF9E0), c(0x3C3836), c(0x7C6F64),
            c(0xAF3A03), c(0x076678), c(0x427B58), c(0x9D0006)),
        Palette("dawn", "Rosé Pine Dawn", false, c(0xFAF4ED), c(0xF2E9E1), c(0xFFFAF3), c(0x575279), c(0x797593),
            c(0x907AA9), c(0xD7827E), c(0x286983), c(0xB4637A)),
        Palette("sakura", "Sakura", false, c(0xFFF7FA), c(0xFBEAF0), c(0xFFFFFF), c(0x3A2430), c(0x7D6270),
            c(0xC2185B), c(0x7B5EA7), c(0x2E7D6B), c(0xB3261E)),
        Palette("mint", "Mint", false, c(0xF4FBF7), c(0xE6F4EC), c(0xFFFFFF), c(0x17261F), c(0x55685E),
            c(0x00796B), c(0x3F6FB5), c(0x9A6A00), c(0xBA1A1A))
    )

    val dark get() = all.filter { it.dark }
    val light get() = all.filter { !it.dark }

    /** The palette for a saved choice; "system" follows the device's dark mode. */
    fun resolve(id: String?, systemDark: Boolean): Palette =
        all.firstOrNull { it.id == id } ?: if (systemDark) all.first { it.id == "midnight" } else all.first { it.id == "daylight" }
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
private fun animated(target: Color): Color {
    val value by animateColorAsState(target, tween(450), label = "theme")
    return value
}

/** Changing theme fades every colour across instead of flashing. */
@Composable
private fun ColorScheme.animate(): ColorScheme = copy(
    primary = animated(primary), onPrimary = animated(onPrimary),
    primaryContainer = animated(primaryContainer), onPrimaryContainer = animated(onPrimaryContainer),
    secondary = animated(secondary), onSecondary = animated(onSecondary),
    secondaryContainer = animated(secondaryContainer), onSecondaryContainer = animated(onSecondaryContainer),
    tertiary = animated(tertiary), tertiaryContainer = animated(tertiaryContainer),
    error = animated(error), errorContainer = animated(errorContainer),
    background = animated(background), onBackground = animated(onBackground),
    surface = animated(surface), onSurface = animated(onSurface),
    surfaceVariant = animated(surfaceVariant), onSurfaceVariant = animated(onSurfaceVariant),
    surfaceContainerLowest = animated(surfaceContainerLowest), surfaceContainerLow = animated(surfaceContainerLow),
    surfaceContainer = animated(surfaceContainer), surfaceContainerHigh = animated(surfaceContainerHigh),
    surfaceContainerHighest = animated(surfaceContainerHighest),
    outline = animated(outline), outlineVariant = animated(outlineVariant)
)

@Composable
fun SyncNestTheme(palette: Palette, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = palette.scheme().animate(), shapes = shapes, content = content)
}
