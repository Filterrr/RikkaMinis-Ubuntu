package com.openminis.app.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.openminis.app.R

/**
 * Original P2 foreground pixels, alpha-cropped without redrawing the bird.
 * Decorative only: no semantics, hit target, or page-layout ownership.
 */
@Composable
fun PorcelainWatermark(
    modifier: Modifier = Modifier,
    width: Dp = 128.dp,
    alphaOverride: Float? = null,
) {
    if (!LocalPorcelainStyle.current) return
    val palette = LocalChatPalette.current
    Image(
        painter = painterResource(R.drawable.porcelain_gull_watermark),
        contentDescription = null,
        colorFilter = ColorFilter.tint(palette.primaryText),
        alpha = (alphaOverride ?: if (palette.isDark) 0.048f else 0.04f).coerceIn(0f, 1f),
        modifier = modifier
            .width(width)
            .aspectRatio(865f / 741f)
            .rotate(-7f),
    )
}
