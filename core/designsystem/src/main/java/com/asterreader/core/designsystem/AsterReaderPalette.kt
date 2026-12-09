package com.asterreader.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 阅读纸与浮层使用独立的高对比度颜色令牌。 */
object AsterReaderPalette {
    const val StatusOpacity = 0.42f
    val StatusFontSize = 8.sp
    val StatusHorizontalPadding = 4.dp
    val StatusVerticalPadding = 1.dp
    val ChromeSurfaceColor = Color(0xF2141B18)
    val ChromePillColor = Color(0xFF23302A)
    val ChromeTextPrimary = Color(0xFFF4F8F6)
    val ChromeTextSecondary = Color(0xFFB7CBC1)
    val ChromeAccentMint = Color(0xFF9CD4B8)
    val ChromeBorderColor = Color(0x408AA899)
    val ComicPaper = Color(0xFF0E1311)
    val ComicPaperOled = Color(0xFF000000)
    val ComicPaperWarm = Color(0xFF1F2220)
    val ComicInk = Color(0xFFF2F6F4)

    fun paperColor(mode: Int): Color = when (mode) {
        1 -> ComicPaperOled
        2 -> ComicPaperWarm
        else -> ComicPaper
    }
    val StatusSurface = Color(0xD9121815)
    val StatusText = Color(0xFFEAF2EE)
    val StatusIcon = Color(0xFFA7B8B0)
    val AnnotationMark = Color(0xFF1F2021)
}
