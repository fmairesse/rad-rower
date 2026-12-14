package io.radrower.ui.theme

import android.os.Build
import android.util.Log
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.createFontFamilyResolver
import kotlinx.coroutines.CoroutineExceptionHandler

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
        outlineVariant = OutlineDark,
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
        outlineVariant = OutlineLight,
    )

@Composable
fun RadRowerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Off by default so the brand palette is used; dynamic color needs Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val fontResolver = if (LocalInspectionMode.current) {
        LocalFontFamilyResolver.current
    } else remember(context) {
        val handler = CoroutineExceptionHandler { _, error ->
            Log.e("RadRowerFonts", "Unable to load a downloadable font", error)
        }
        createFontFamilyResolver(context, handler)
    }
    val colorScheme =
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }

            darkTheme -> {
                DarkColorScheme
            }

            else -> {
                LightColorScheme
            }
        }

    CompositionLocalProvider(LocalFontFamilyResolver provides fontResolver) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = Shapes,
            content = content,
        )
    }
}
