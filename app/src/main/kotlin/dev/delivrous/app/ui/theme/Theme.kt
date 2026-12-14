package dev.delivrous.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import dev.delivrous.core.data.ThemeChoice

internal fun DelivrousColors.toColorScheme(): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = ember,
        onPrimary = onEmber,
        primaryContainer = selected,
        onPrimaryContainer = ink,
        secondary = muted,
        onSecondary = paper,
        tertiary = spark,
        onTertiary = if (isDark) paper else ink,
        background = paper,
        onBackground = ink,
        surface = paper,
        onSurface = ink,
        surfaceVariant = surface,
        onSurfaceVariant = muted,
        surfaceContainerLowest = surface,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surface,
        surfaceContainerHighest = bone,
        inverseSurface = hero,
        inverseOnSurface = onHero,
        outline = outlineStrong,
        outlineVariant = bone,
        error = bad,
        onError = if (isDark) paper else surface,
        secondaryContainer = navPill,
        onSecondaryContainer = ink,
    )
}

/** Cards 18 to 22 dp; buttons fully rounded (Material 3's default for buttons). */
val DelivrousShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

@Composable
fun DelivrousTheme(choice: ThemeChoice = ThemeChoice.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (choice) {
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
    }
    val tokens = if (dark) DarkTokens else LightTokens
    CompositionLocalProvider(LocalDelivrousColors provides tokens) {
        MaterialTheme(
            colorScheme = tokens.toColorScheme(),
            typography = DelivrousTypography,
            shapes = DelivrousShapes,
            content = content,
        )
    }
}

/** Shorthand for the token set in use. */
object Tokens {
    val colors: DelivrousColors
        @Composable get() = LocalDelivrousColors.current
}
