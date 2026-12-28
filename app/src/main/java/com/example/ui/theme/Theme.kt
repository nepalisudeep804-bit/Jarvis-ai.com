package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val HudDarkColorScheme =
  darkColorScheme(
    primary = JarvisTheme.HudCyan,
    onPrimary = JarvisTheme.HudBg,
    secondary = JarvisTheme.HudBlue,
    background = JarvisTheme.HudBg,
    onBackground = JarvisTheme.HudTextPrimary,
    surface = JarvisTheme.HudSurface,
    onSurface = JarvisTheme.HudTextPrimary,
    surfaceVariant = JarvisTheme.HudSurfaceElevated,
    onSurfaceVariant = JarvisTheme.HudTextSecondary,
    outline = JarvisTheme.HudBorder,
    error = JarvisTheme.HudError,
  )

private val ClayLightColorScheme =
  lightColorScheme(
    primary = JarvisTheme.OrbBlue,
    onPrimary = JarvisTheme.ClayHighlightLight,
    secondary = JarvisTheme.OrbCyan,
    background = JarvisTheme.ClayBgTop,
    onBackground = JarvisTheme.ClayTextPrimary,
    surface = JarvisTheme.ClaySurfaceWhite,
    onSurface = JarvisTheme.ClayTextPrimary,
    surfaceVariant = JarvisTheme.ClaySurfaceUser,
    onSurfaceVariant = JarvisTheme.ClayTextSecondary,
    error = JarvisTheme.ChipErrorAccent,
  )

@Composable
fun MyApplicationTheme(
  darkTheme: Boolean = false,
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) HudDarkColorScheme else ClayLightColorScheme
  MaterialTheme(colorScheme = colorScheme, typography = Typography, content = content)
}
