package com.openminis.app.ui.theme

import androidx.compose.runtime.compositionLocalOf

/** Explicit material identity: animated background colours are not an identity token. */
val LocalPorcelainStyle = compositionLocalOf { false }

/**
 * [porcelain-ui] 材质轴上的两个取值。
 *
 * 为什么是「材质」不是「第四种明暗」：theme_mode 只有 0/1/2，任何把它扩成
 * 0..4 的做法都会让「瓷羽 + 夜间」变成不可能的组合，或者让老代码里
 * `themeMode == 2` 的暗色判断全部失效。材质跟明暗正交，各存各的。
 */
object PorcelainStyle {
    /** 系统默认：青绿主色 + iOS 灰底。 */
    const val DEFAULT = "default"

    /** 瓷羽：骨瓷白 / 青黛夜釉。 */
    const val PORCELAIN = "porcelain"

    fun isValid(v: String?): Boolean = v == DEFAULT || v == PORCELAIN
}
