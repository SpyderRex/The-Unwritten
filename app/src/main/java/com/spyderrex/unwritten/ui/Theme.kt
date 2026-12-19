package com.spyderrex.unwritten.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

val Paper = Color(0xFF120F11)
val Surface1 = Color(0xFF1D1918)
val Surface2 = Color(0xFF2A2421)
val InkText = Color(0xFFE8DCC0)
val Gold = Color(0xFFF2C760)
val RedInk = Color(0xFFEE5555)
val EditorBg = Color(0xFF3A1010)
val PlayerBlue = Color(0xFF8CC0FF)
val Dim = Color(0xFF9A9285)
val ChoiceBg = Color(0xFF1C1A24)

@Composable
fun UnwrittenTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Gold,
            onPrimary = Color.Black,
            secondary = PlayerBlue,
            background = Paper,
            onBackground = InkText,
            surface = Surface1,
            onSurface = InkText,
            surfaceVariant = Surface2,
            onSurfaceVariant = Dim,
            error = RedInk,
            outline = Color(0xFF4A423C),
        ),
        content = content,
    )
}

/** Scaled sp so the Settings text-size slider affects everything. */
fun ts(base: Int, scale: Float): TextUnit = (base * scale).sp
