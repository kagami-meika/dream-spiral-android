package com.dreamspiral.android.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object DsColors {
    val Bg = Color(0xFF0D0F12)
    val Surface = Color(0xFF14181F)
    val SurfaceAlt = Color(0xFF1B212B)
    val Border = Color(0xFF283140)
    val TextPrimary = Color(0xFFE8ECF2)
    val TextSecondary = Color(0xFF9AA4B2)
    val Accent = Color(0xFF5B8DEF)
    val Ok = Color(0xFF5EC28A)
    val Warn = Color(0xFFE5C07B)
    val Err = Color(0xFFE06C75)
    val SsrOwn = Color(0xFFD8A657)
    val Sr = Color(0xFFB48EAD)
    val R = Color(0xFF88C0D0)
}

private val SharpShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp)
)

private val DarkScheme = darkColorScheme(
    primary = DsColors.Accent,
    background = DsColors.Bg,
    surface = DsColors.Surface,
    surfaceVariant = DsColors.SurfaceAlt,
    onPrimary = Color.White,
    onBackground = DsColors.TextPrimary,
    onSurface = DsColors.TextPrimary,
    onSurfaceVariant = DsColors.TextSecondary,
    outline = DsColors.Border
)

@Composable
fun DreamSpiralTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        shapes = SharpShapes,
        content = content
    )
}
