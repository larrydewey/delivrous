package dev.delivrous.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.delivrous.app.ui.theme.SpaceGrotesk
import dev.delivrous.app.ui.theme.TilePalettes

/** The app's initial on a coloured tile, until real icons arrive. Decorative: TalkBack skips it. */
@Composable
fun AppTile(name: String, key: String, modifier: Modifier = Modifier) {
    val (bg, fg) = TilePalettes[Math.floorMod(key.hashCode(), TilePalettes.size)]
    Box(
        modifier
            .size(44.dp)
            .background(bg, RoundedCornerShape(12.dp))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.take(1).uppercase(),
            color = fg,
            // Fixed size: the tile does not grow with font scaling, the names beside it do.
            style = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, fontSize = 18.sp),
        )
    }
}
