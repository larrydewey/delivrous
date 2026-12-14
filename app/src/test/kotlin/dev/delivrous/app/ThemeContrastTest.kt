package dev.delivrous.app

import androidx.compose.ui.graphics.Color
import dev.delivrous.app.ui.theme.DarkTokens
import dev.delivrous.app.ui.theme.DelivrousColors
import dev.delivrous.app.ui.theme.LightTokens
import dev.delivrous.app.ui.theme.TilePalettes
import dev.delivrous.app.ui.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every text and icon pairing the screens use passes WCAG AA, in light and dark. */
class ThemeContrastTest {
    private fun textPairs(c: DelivrousColors): Map<String, Pair<Color, Color>> = buildMap {
        for ((bgName, bg) in listOf("paper" to c.paper, "surface" to c.surface)) {
            put("ink on $bgName", c.ink to bg)
            put("muted on $bgName", c.muted to bg)
            put("ember on $bgName", c.ember to bg)
            put("good on $bgName", c.good to bg)
            put("warn on $bgName", c.warn to bg)
            put("bad on $bgName", c.bad to bg)
        }
        put("onEmber on ember", c.onEmber to c.ember)
        put("onHero on hero", c.onHero to c.hero)
        put("onHeroMuted on hero", c.onHeroMuted to c.hero)
        put("spark on hero", c.spark to c.hero)
        put("button text on spark", (if (c.isDark) c.paper else c.ink) to c.spark)
        put("ink on navBar", c.ink to c.navBar)
        put("muted on navBar", c.muted to c.navBar)
        put("ink on navPill", c.ink to c.navPill)
        put("ink on selected", c.ink to c.selected)
    }

    @Test fun lightTextPassesAA() = assertAll(LightTokens, 4.5)

    @Test fun darkTextPassesAA() = assertAll(DarkTokens, 4.5)

    @Test fun visibleOutlinesPass3To1() {
        for (c in listOf(LightTokens, DarkTokens)) {
            for (bg in listOf(c.paper, c.surface)) {
                assertTrue(contrastRatio(c.outlineStrong, bg) >= 3.0)
                assertTrue(contrastRatio(c.ember, bg) >= 3.0)
            }
        }
    }

    @Test fun tileLettersPassLargeTextAA() {
        for ((bg, fg) in TilePalettes) assertTrue(contrastRatio(fg, bg) >= 3.0)
    }

    @Test fun ratioMatchesKnownValues() {
        assertEquals(21.0, contrastRatio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, contrastRatio(Color.White, Color.White), 0.001)
    }

    private fun assertAll(c: DelivrousColors, min: Double) {
        val failures = textPairs(c).mapNotNull { (name, pair) ->
            val r = contrastRatio(pair.first, pair.second)
            if (r < min) "$name: %.2f".format(r) else null
        }
        assertTrue("Below $min:1: $failures", failures.isEmpty())
    }
}
