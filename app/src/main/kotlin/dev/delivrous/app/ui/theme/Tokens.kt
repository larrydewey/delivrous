package dev.delivrous.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The design tokens from design/README.md, plus the few roles the mockups
 * use that the token table leaves implicit (the dark hero card, the
 * navigation bar, the selected chooser card). Every text pairing is checked
 * for WCAG AA in ThemeContrastTest.
 */
@Immutable
data class DelivrousColors(
    val ink: Color,
    val paper: Color,
    val surface: Color,
    val bone: Color,
    val muted: Color,
    val ember: Color,
    /** Text and icons on [ember]. */
    val onEmber: Color,
    val spark: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    /** The summary card at the top of the library. */
    val hero: Color,
    val onHero: Color,
    val onHeroMuted: Color,
    val navBar: Color,
    val navPill: Color,
    /** A picked option, as in the build chooser. */
    val selected: Color,
    /** Borders that must stay visible (3:1), such as radio outlines. */
    val outlineStrong: Color,
    val isDark: Boolean,
)

val LightTokens = DelivrousColors(
    ink = Color(0xFF151412),
    paper = Color(0xFFFBF8F3),
    surface = Color(0xFFFFFFFF),
    bone = Color(0xFFE7E2DA),
    muted = Color(0xFF57534E),
    ember = Color(0xFFC2410C),
    onEmber = Color(0xFFFFFFFF),
    spark = Color(0xFFFB923C),
    good = Color(0xFF15803D),
    warn = Color(0xFFB45309),
    bad = Color(0xFFB91C1C),
    hero = Color(0xFF151412),
    onHero = Color(0xFFFBF8F3),
    onHeroMuted = Color(0xFFD6D1C9),
    navBar = Color(0xFFF5F1EA),
    navPill = Color(0xFFF3D9C4),
    selected = Color(0xFFFFF4EA),
    outlineStrong = Color(0xFF8A837A),
    isDark = false,
)

val DarkTokens = DelivrousColors(
    ink = Color(0xFFFBF8F3),
    paper = Color(0xFF151412),
    surface = Color(0xFF1F1D1A),
    bone = Color(0xFF3A3733),
    muted = Color(0xFFB8B1A7),
    ember = Color(0xFFFB923C),
    onEmber = Color(0xFF151412),
    spark = Color(0xFFFB923C),
    good = Color(0xFF4ADE80),
    warn = Color(0xFFFBBF24),
    bad = Color(0xFFF87171),
    // A light hero card would glare in the dark: it stays a raised dark surface.
    hero = Color(0xFF2A2724),
    onHero = Color(0xFFFBF8F3),
    onHeroMuted = Color(0xFFB8B1A7),
    navBar = Color(0xFF1A1816),
    navPill = Color(0xFF4A2A17),
    selected = Color(0xFF3A2414),
    outlineStrong = Color(0xFF8A837A),
    isDark = true,
)

/** Background and letter colours for app tiles when there is no icon, taken from the mockups. */
val TilePalettes: List<Pair<Color, Color>> = listOf(
    Color(0xFF1E3A5F) to Color(0xFFE0F2FE),
    Color(0xFFDCE8D5) to Color(0xFF2F4A24),
    Color(0xFF3B2A55) to Color(0xFFEDE4FA),
    Color(0xFF151412) to Color(0xFFFB923C),
    Color(0xFFF3E3D3) to Color(0xFF7C2D12),
    Color(0xFFE0ECF5) to Color(0xFF1E3A5F),
)

val LocalDelivrousColors = staticCompositionLocalOf { LightTokens }
