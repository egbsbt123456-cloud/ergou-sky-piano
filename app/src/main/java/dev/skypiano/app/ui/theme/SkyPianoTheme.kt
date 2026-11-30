package dev.skypiano.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import dev.skypiano.app.R

@Composable
internal fun skyPianoLightColors(): ColorScheme {
    val primary = colorResource(R.color.skypiano_neutral_accent)
    return remember(primary) {
        val ink = Color(0xFF1B1B1B)
        val secondary = Color(0xFF515151)
        val background = Color(0xFFFAFAFA)
        val selected = Color(0xFFE4E4E4)

        lightColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = selected,
            onPrimaryContainer = ink,
            inversePrimary = Color(0xFFD0D0D0),
            secondary = secondary,
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFE8E8E8),
            onSecondaryContainer = ink,
            tertiary = secondary,
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFE8E8E8),
            onTertiaryContainer = ink,
            background = background,
            onBackground = ink,
            surface = background,
            onSurface = ink,
            surfaceVariant = selected,
            onSurfaceVariant = Color(0xFF474747),
            surfaceTint = primary,
            inverseSurface = Color(0xFF303030),
            inverseOnSurface = Color(0xFFF1F1F1),
            outline = Color(0xFF747474),
            outlineVariant = Color(0xFFCBCBCB),
            surfaceBright = background,
            surfaceDim = Color(0xFFDBDBDB),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF5F5F5),
            surfaceContainer = Color(0xFFF0F0F0),
            surfaceContainerHigh = Color(0xFFEAEAEA),
            surfaceContainerHighest = selected
        )
    }
}
