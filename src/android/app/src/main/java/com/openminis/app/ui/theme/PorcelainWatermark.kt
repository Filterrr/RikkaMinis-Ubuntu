package com.openminis.app.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 瓷羽的聊天区海鸥水印。
 *
 * 图形就是 P2「逸白」那只鸟的三条路径，坐标已经预先做过 group 变换并平移到
 * 0 原点（包围盒 564×480），所以这里没有任何矩阵运算 —— Canvas 只按宽度等比
 * 缩放。要改形状就改 [GULL_PATHS]，别在绘制侧加变换。
 *
 * 材质判定看 [LocalChatPalette] 的底色：不是瓷羽就一个像素都不画，默认主题的
 * 聊天区完全不受影响。这也是把水印做成独立 Composable 而不是塞进 ChatScreen
 * 的原因 —— 将来其他界面（会话画册、设置）也能复用同一份图形。
 *
 * 透明度按设计稿：日间 0.04，夜间 0.048（深底上同样的 alpha 会更难看见，
 * 所以要抬一点）。这个值是观感值，不是对比度约束，别拿无障碍标准套它。
 */
@Composable
fun PorcelainWatermark(modifier: Modifier = Modifier, width: Dp = 128.dp) {
    // 先取路径再判材质：早退写在 remember 之前虽然合法，但换肤时同一个
    // Composable 会在「有 remember」和「没 remember」两种形态之间切换，
    // 没必要给重组器留这种边界。这三条路径解析一次就一直在。
    val paths = remember {
        GULL_PATHS.map { d -> PathParser().parsePathString(d).toPath() }
    }

    val palette = LocalChatPalette.current
    val isPorcelain = palette.background == PorcelainColors.bone ||
        palette.background == PorcelainColors.night
    if (!isPorcelain) return

    val night = palette.background == PorcelainColors.night
    val ink = if (night) PorcelainColors.moon.copy(alpha = 0.048f)
    else PorcelainColors.ink.copy(alpha = 0.04f)

    Canvas(
        modifier = modifier
            .width(width)
            .aspectRatio(GULL_ASPECT),
    ) {
        val s = size.width / GULL_VIEWPORT_WIDTH
        scale(s, s, pivot = Offset.Zero) {
            paths.forEach { path -> drawPath(path, color = ink, style = Fill) }
        }
    }
}

/** 包围盒宽高比 564:480。 */
private const val GULL_VIEWPORT_WIDTH = 564f
private const val GULL_ASPECT = 564f / 480f

/**
 * P2 海鸥三片羽面（右翼 / 左翼 / 身体）。原始 SVG 是 1024 视图 + group
 * transform="translate(512 512) scale(1.17) translate(-540 -475)"，这里给的
 * 是已经算好的结果，包围盒起点在 (0,0)。
 */
private val GULL_PATHS = listOf(
    "M274.9,303.1 C370.9,206.0 458.6,108.9 537.0,12.9 C492.6,180.2 402.5,286.7 296.0,351.0 Z",
    "M214.1,356.9 C194.2,259.8 139.2,139.3 7.0,0.0 C155.6,34.0 272.6,139.3 306.5,250.4 L321.7,324.1 L273.8,382.6 Z",
    "M5.8,445.8 L155.6,354.5 C222.3,335.8 283.1,342.9 334.6,312.4 C380.2,283.2 397.8,237.5 439.9,230.5 " +
        "C466.8,224.7 489.0,234.0 505.4,253.9 L563.9,271.5 L504.2,282.0 C473.8,320.6 437.6,358.1 386.1,382.6 " +
        "C315.9,411.9 225.8,413.0 147.4,410.7 L30.4,479.7 L45.6,445.8 L-0.0,462.2 Z",
)
