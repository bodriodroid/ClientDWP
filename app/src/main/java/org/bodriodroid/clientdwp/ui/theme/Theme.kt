package org.bodriodroid.clientdwp.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class StudioColors(
    val drumBadgeBg: Color,
    val drumBadgeFg: Color,
    val loopHighlight: Color,
    val amberHighlight: Color,
    val consoleBg: Color
)

val LocalStudioColors = staticCompositionLocalOf {
    StudioColors(
        drumBadgeBg = MintContainerDark,
        drumBadgeFg = MintDrum,
        loopHighlight = MintDrum,
        amberHighlight = AmberLight,
        consoleBg = Color(0xFF0A0C10)
    )
}

private val DarkColorScheme = darkColorScheme(
    primary = AmberPrimary,
    onPrimary = OnAmber,
    primaryContainer = AmberContainerDark,
    onPrimaryContainer = AmberLight,
    secondary = MintDrum,
    onSecondary = Color(0xFF06251C),
    secondaryContainer = MintContainerDark,
    onSecondaryContainer = MintDrum,
    background = StudioBgDark,
    onBackground = StudioTextDark,
    surface = StudioSurfaceDark,
    onSurface = StudioTextDark,
    surfaceVariant = StudioSurfaceVariantDark,
    onSurfaceVariant = StudioMutedDark,
    surfaceContainerHigh = StudioSurfaceHighDark,
    outline = StudioOutlineDark,
    outlineVariant = StudioOutlineDark,
    error = ErrorCoral,
    onError = Color(0xFF2B0A0A)
)

private val LightColorScheme = lightColorScheme(
    primary = AmberPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = AmberContainerLight,
    onPrimaryContainer = Color(0xFF5A2B00),
    secondary = MintDrumLight,
    onSecondary = Color.White,
    secondaryContainer = MintContainerLight,
    onSecondaryContainer = MintDrumLight,
    background = StudioBgLight,
    onBackground = StudioTextLight,
    surface = StudioSurfaceLight,
    onSurface = StudioTextLight,
    surfaceVariant = StudioSurfaceVariantLight,
    onSurfaceVariant = StudioMutedLight,
    surfaceContainerHigh = StudioSurfaceHighLight,
    outline = StudioOutlineLight,
    outlineVariant = StudioOutlineLight,
    error = Color(0xFFDC2626),
    onError = Color.White
)

private val StudioShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp)
)

@Composable
fun Sf2StudioTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extras = if (darkTheme) {
        StudioColors(
            drumBadgeBg = MintContainerDark,
            drumBadgeFg = MintDrum,
            loopHighlight = MintDrum,
            amberHighlight = AmberLight,
            consoleBg = Color(0xFF0A0C10)
        )
    } else {
        StudioColors(
            drumBadgeBg = MintContainerLight,
            drumBadgeFg = MintDrumLight,
            loopHighlight = Color(0xFF059669),
            amberHighlight = AmberPrimaryLight,
            consoleBg = Color(0xFF1A1E26)
        )
    }

    CompositionLocalProvider(LocalStudioColors provides extras) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Typography,
            shapes = StudioShapes,
            content = content
        )
    }
}
