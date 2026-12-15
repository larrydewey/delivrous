package dev.delivrous.app.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * The mockups' line icons: 24 dp grid, 1.8 dp round strokes, no fill.
 * Tinted by the Icon composable, so the stroke colour here does not matter.
 */
object LineIcons {
    private fun icon(name: String, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) {
            b.addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    private fun circle(cx: Float, cy: Float, r: Float) =
        "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0"

    private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) =
        "M${x + r},${y}h${w - 2 * r}a$r,$r 0 0,1 $r,${r}v${h - 2 * r}a$r,$r 0 0,1 ${-r},${r}h${-(w - 2 * r)}a$r,$r 0 0,1 ${-r},${-r}v${-(h - 2 * r)}a$r,$r 0 0,1 $r,${-r}z"

    val Search = icon("search", circle(11f, 11f, 7f), "M20 20l-4-4")
    val Settings = icon(
        "settings",
        circle(12f, 12f, 3f),
        "M12 2v3M12 19v3M4.2 4.2l2.1 2.1M17.7 17.7l2.1 2.1M2 12h3M19 12h3M4.2 19.8l2.1-2.1M17.7 6.3l2.1-2.1",
    )
    val Apps = icon(
        "apps",
        rect(4f, 4f, 7f, 7f, 2f), rect(13f, 4f, 7f, 7f, 2f), rect(4f, 13f, 7f, 7f, 2f), rect(13f, 13f, 7f, 7f, 2f),
    )
    val Updates = icon("updates", "M12 4v11M7 10l5 5 5-5M5 20h14")
    val Sources = icon("sources", "M4 7h16M4 12h16M4 17h10")
    val You = icon("you", circle(12f, 8f, 4f), "M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6")
    val Add = icon("add", "M12 5v14M5 12h14")
    val Back = icon("back", "M15 6l-6 6 6 6")
    val Close = icon("close", "M6 6l12 12M18 6L6 18")
    val Qr = icon(
        "qr",
        rect(4f, 4f, 6f, 6f, 1f), rect(14f, 4f, 6f, 6f, 1f), rect(4f, 14f, 6f, 6f, 1f),
        "M14 14h2v2M20 14v2M14 20h2M18 18h2v2",
    )
    val Lock = icon("lock", rect(5f, 11f, 14f, 9f, 2f), "M8 11V8a4 4 0 0 1 8 0v3")
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7")
    val Shield = icon("shield", "M12 3l7 3v5c0 4.5-3 8.5-7 10-4-1.5-7-5.5-7-10V6z", "M9 12l2 2 4-4")
    val More = icon("more", circle(12f, 5f, 0.9f), circle(12f, 12f, 0.9f), circle(12f, 19f, 0.9f))
    val Pause = icon("pause", "M9 6v12M15 6v12")
    val Play = icon("play", "M8 5.5v13l10-6.5z")
    val Up = icon("up", "M6 15l6-6 6 6")
    val Down = icon("down", "M6 9l6 6 6-6")
    val Digest = icon("digest", rect(4f, 4f, 16f, 16f, 3f), "M8 12l3 3 5-6")
    val Source = icon("source", "M4 7h16M4 12h16M4 17h10")
    val Info = icon("info", circle(12f, 12f, 9f), "M12 11v5M12 8v.5")
    val Warning = icon("warning", "M12 4l9 16H3z", "M12 10v4M12 17v.5")
}
