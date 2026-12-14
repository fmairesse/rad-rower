package io.radrower.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme =
    darkColorScheme(
        primary = CyanDark,
        onPrimary = OnCyanDark,
        secondary = OrangeDark,
        onSecondary = OnOrangeDark,
        tertiary = SkyDark,
        onTertiary = OnSkyDark,
        background = BackgroundDark,
        onBackground = OnSurfaceDark,
        surface = BackgroundDark,
        onSurface = OnSurfaceDark,
        onSurfaceVariant = OnSurfaceVariantDark,
        surfaceContainerLowest = BackgroundDark,
        surfaceContainerLow = CardDark,
        surfaceContainer = CardDark,
        surfaceContainerHigh = CardDark,
        surfaceContainerHighest = CardDark,
        outline = OutlineDark,
        outlineVariant = OutlineVariantDark,
    )

private val LightColorScheme =
    lightColorScheme(
        primary = BlueLight,
        onPrimary = Color.White,
        secondary = OrangeLight,
        onSecondary = Color.White,
        tertiary = SkyLight,
        onTertiary = Color.White,
        background = BackgroundLight,
        onBackground = OnSurfaceLight,
        surface = BackgroundLight,
        onSurface = OnSurfaceLight,
        onSurfaceVariant = OnSurfaceVariantLight,
        surfaceContainerLowest = CardLight,
        surfaceContainerLow = CardLight,
        surfaceContainer = CardLight,
        surfaceContainerHigh = CardLight,
        surfaceContainerHighest = CardLight,
        outline = OutlineLight,
        outlineVariant = OutlineVariantLight,
    )

@Composable
fun RadRowerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Off by default so the brand palette is used; dynamic color needs Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme =
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }

            darkTheme -> {
                DarkColorScheme
            }

            else -> {
                LightColorScheme
            }
        }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = Shapes,
        content = content,
    )
}
