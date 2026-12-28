package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Centralized colors and dimensions for both:
 * - Main Screen: 3D Claymorphism pastel aesthetic (Prompt [11])
 * - Settings Screen: Dark Jarvis HUD aesthetic (Prompt [10])
 */
object JarvisTheme {
  // === 3D Claymorphism Main Screen Palette ===
  val ClayBgTop = Color(0xFFEEF1FB)
  val ClayBgBottom = Color(0xFFDCE3F6)
  val ClayBlobPink = Color(0xFFF7C9DD)
  val ClayBlobBlue = Color(0xFFBFE3FF)
  val ClayBlobLavender = Color(0xFFD3C8FF)

  val ClaySurfaceWhite = Color(0xFFF4F6FC)
  val ClaySurfaceUser = Color(0xFFD7EBFF)
  val ClaySurfaceControl = Color(0xFFEEF2FC)
  val ClayShadowDark = Color(0xFFB8C4DF)
  val ClayHighlightLight = Color(0xFFFFFFFF)

  val ClayTextPrimary = Color(0xFF2B3350)
  val ClayTextSecondary = Color(0xFF647091)
  val ClayTextMuted = Color(0xFF8390B0)

  // Orb gradient colors
  val OrbCyan = Color(0xFF5AD7F5)
  val OrbBlue = Color(0xFF5B7CFA)

  // Orb pastel states
  val OrbIdleTop = Color(0xFF66D8F6)
  val OrbIdleBottom = Color(0xFF6C8BFF)

  val OrbListenTop = Color(0xFF5AE6D8)
  val OrbListenBottom = Color(0xFF4CA8F5)

  val OrbThinkTop = Color(0xFFB6A6FF)
  val OrbThinkBottom = Color(0xFF7B8CFF)

  val OrbSpeakTop = Color(0xFFFFB5D5)
  val OrbSpeakBottom = Color(0xFF6D96FF)

  val OrbConnectTop = Color(0xFF8FD9FA)
  val OrbConnectBottom = Color(0xFF7D9DF7)

  val OrbErrorTop = Color(0xFFFFA5B5)
  val OrbErrorBottom = Color(0xFFEB6B88)

  // Sonic character pastel rose-lavender orb palette
  val SonicOrbIdleTop = Color(0xFFFFC1DC)
  val SonicOrbIdleBottom = Color(0xFFE088C6)
  val SonicOrbListenTop = Color(0xFFFFB8D2)
  val SonicOrbListenBottom = Color(0xFFC59BFF)
  val SonicOrbThinkTop = Color(0xFFE4B8FF)
  val SonicOrbThinkBottom = Color(0xFFA983F5)
  val SonicOrbSpeakTop = Color(0xFFFFD0B8)
  val SonicOrbSpeakBottom = Color(0xFFFF82B2)
  val SonicOrbConnectTop = Color(0xFFFFCCE2)
  val SonicOrbConnectBottom = Color(0xFFC8A2F8)
  val SonicAccent = Color(0xFFE06CA8)

  // Rocky character warm amber-coral dost orb palette
  val RockyOrbIdleTop = Color(0xFFFFB454)
  val RockyOrbIdleBottom = Color(0xFFE85A3C)
  val RockyOrbListenTop = Color(0xFFFFD166)
  val RockyOrbListenBottom = Color(0xFFF26430)
  val RockyOrbThinkTop = Color(0xFFFFA94D)
  val RockyOrbThinkBottom = Color(0xFFC94B4B)
  val RockyOrbSpeakTop = Color(0xFFFFE066)
  val RockyOrbSpeakBottom = Color(0xFFFF595E)
  val RockyOrbConnectTop = Color(0xFFFFC978)
  val RockyOrbConnectBottom = Color(0xFFEC7357)
  val RockyAccent = Color(0xFFE85A3C)

  // Clay Tool Chip states
  val ChipRunning = Color(0xFFFFF1C2)
  val ChipRunningAccent = Color(0xFFC58A00)
  val ChipSuccess = Color(0xFFD8F7E3)
  val ChipSuccessAccent = Color(0xFF1F8A4C)
  val ChipError = Color(0xFFFFDCE3)
  val ChipErrorAccent = Color(0xFFC93B5A)

  // Control accents
  val ActiveCyanGlow = Color(0xFF5AD7F5)
  val MuteActiveBg = Color(0xFFFFE0E6)
  val MuteActiveIcon = Color(0xFFD13F5D)

  // Shared radii
  val ClayCardRadius = 28.dp
  val ClayBubbleRadius = 26.dp
  val ClayChipRadius = 22.dp

  // === Dark HUD Settings Screen Palette ===
  val HudBg = Color(0xFF05080F)
  val HudSurface = Color(0xFF0B1220)
  val HudSurfaceElevated = Color(0xFF101A2E)
  val HudBorder = Color(0xFF1E3252)
  val HudCyan = Color(0xFF35E0FF)
  val HudBlue = Color(0xFF5B8CFF)
  val HudSuccess = Color(0xFF2EE68F)
  val HudWarning = Color(0xFFFFC857)
  val HudError = Color(0xFFFF5C77)
  val HudTextPrimary = Color(0xFFF2F6FF)
  val HudTextSecondary = Color(0xFF8FA3C2)
  val HudCardRadius = 20.dp
}
