package com.example

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import com.example.ui.theme.JarvisTheme
import kotlin.math.min

/**
 * 3D Claymorphism voice orb for Jarvis (Prompt [11]).
 * - Smooth radial gradient clay sphere (cyan #5AD7F5 -> blue #5B7CFA at rest).
 * - Distinct soft pastel colors for listening, thinking, and speaking.
 * - Top-left glossy specular highlight & bottom-right subtle bounce light.
 * - Soft ground shadow beneath that breathes & scales with the orb.
 * - Voice-driven squash-and-stretch animation with zero spinning rings.
 */
@Composable
fun OrbView(
  state: SessionState,
  level: Float,
  modifier: Modifier = Modifier,
  isSonic: Boolean = false,
  isRocky: Boolean = false,
) {
  val cd = stringResource(R.string.cd_orb_visual)

  val targetTop =
    when {
      isSonic ->
        when (state) {
          SessionState.OFFLINE -> JarvisTheme.SonicOrbIdleTop
          SessionState.CONNECTING -> JarvisTheme.SonicOrbConnectTop
          SessionState.LISTENING -> JarvisTheme.SonicOrbListenTop
          SessionState.THINKING -> JarvisTheme.SonicOrbThinkTop
          SessionState.SPEAKING -> JarvisTheme.SonicOrbSpeakTop
          SessionState.ERROR -> JarvisTheme.OrbErrorTop
        }
      isRocky ->
        when (state) {
          SessionState.OFFLINE -> JarvisTheme.RockyOrbIdleTop
          SessionState.CONNECTING -> JarvisTheme.RockyOrbConnectTop
          SessionState.LISTENING -> JarvisTheme.RockyOrbListenTop
          SessionState.THINKING -> JarvisTheme.RockyOrbThinkTop
          SessionState.SPEAKING -> JarvisTheme.RockyOrbSpeakTop
          SessionState.ERROR -> JarvisTheme.OrbErrorTop
        }
      else ->
        when (state) {
          SessionState.OFFLINE -> JarvisTheme.OrbCyan
          SessionState.CONNECTING -> JarvisTheme.OrbConnectTop
          SessionState.LISTENING -> JarvisTheme.OrbListenTop
          SessionState.THINKING -> JarvisTheme.OrbThinkTop
          SessionState.SPEAKING -> JarvisTheme.OrbSpeakTop
          SessionState.ERROR -> JarvisTheme.OrbErrorTop
        }
    }
  val targetBottom =
    when {
      isSonic ->
        when (state) {
          SessionState.OFFLINE -> JarvisTheme.SonicOrbIdleBottom
          SessionState.CONNECTING -> JarvisTheme.SonicOrbConnectBottom
          SessionState.LISTENING -> JarvisTheme.SonicOrbListenBottom
          SessionState.THINKING -> JarvisTheme.SonicOrbThinkBottom
          SessionState.SPEAKING -> JarvisTheme.SonicOrbSpeakBottom
          SessionState.ERROR -> JarvisTheme.OrbErrorBottom
        }
      isRocky ->
        when (state) {
          SessionState.OFFLINE -> JarvisTheme.RockyOrbIdleBottom
          SessionState.CONNECTING -> JarvisTheme.RockyOrbConnectBottom
          SessionState.LISTENING -> JarvisTheme.RockyOrbListenBottom
          SessionState.THINKING -> JarvisTheme.RockyOrbThinkBottom
          SessionState.SPEAKING -> JarvisTheme.RockyOrbSpeakBottom
          SessionState.ERROR -> JarvisTheme.OrbErrorBottom
        }
      else ->
        when (state) {
          SessionState.OFFLINE -> JarvisTheme.OrbBlue
          SessionState.CONNECTING -> JarvisTheme.OrbConnectBottom
          SessionState.LISTENING -> JarvisTheme.OrbListenBottom
          SessionState.THINKING -> JarvisTheme.OrbThinkBottom
          SessionState.SPEAKING -> JarvisTheme.OrbSpeakBottom
          SessionState.ERROR -> JarvisTheme.OrbErrorBottom
        }
    }

  val topColor by
    animateColorAsState(
      targetValue = targetTop,
      animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
      label = "orb_top_color",
    )
  val bottomColor by
    animateColorAsState(
      targetValue = targetBottom,
      animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
      label = "orb_bottom_color",
    )

  val infinite = rememberInfiniteTransition(label = "orb_breathe")
  val breathe by
    infinite.animateFloat(
      initialValue = 0f,
      targetValue = 1f,
      animationSpec =
        infiniteRepeatable(
          animation =
            tween(
              durationMillis = if (state == SessionState.THINKING) 1400 else 2800,
              easing = FastOutSlowInEasing,
            ),
          repeatMode = RepeatMode.Reverse,
        ),
      label = "orb_breathe_value",
    )

  val clampedLevel = level.coerceIn(0f, 1f)
  val smoothLevel by
    animateFloatAsState(
      targetValue = clampedLevel,
      animationSpec = spring(dampingRatio = 0.58f, stiffness = Spring.StiffnessMediumLow),
      label = "orb_audio_level",
    )

  Canvas(modifier = modifier.fillMaxSize().semantics { contentDescription = cd }) {
    val baseDiameter = min(size.width, size.height) * 0.80f
    val baseRadius = baseDiameter / 2f
    val centerX = size.width / 2f
    val centerY = size.height * 0.46f

    // Gentle idle breathing + lively voice squash-and-stretch
    val breatheScale = 1f + (breathe - 0.5f) * (if (state == SessionState.THINKING) 0.08f else 0.045f)
    val voiceExpand = smoothLevel * 0.16f
    val scaleX = breatheScale + voiceExpand * 1.15f
    val scaleY = breatheScale + voiceExpand * 0.72f - (if (state == SessionState.SPEAKING) (breathe - 0.5f) * 0.03f else 0f)
    val floatOffsetY = (breathe - 0.5f) * (baseRadius * 0.09f) - (smoothLevel * baseRadius * 0.06f)

    // 1. Soft grounded shadow on floor beneath the clay ball
    val shadowY = centerY + baseRadius * 1.18f
    val shadowWidth = baseDiameter * (0.64f + (scaleX - 1f) * 0.9f)
    val shadowHeight = baseDiameter * 0.145f
    val shadowAlpha = (0.34f - (breathe - 0.5f) * 0.06f + smoothLevel * 0.10f).coerceIn(0.18f, 0.48f)
    drawOval(
      brush =
        Brush.radialGradient(
          colors =
            listOf(
              bottomColor.copy(alpha = shadowAlpha),
              Color(0xFF9AA8C7).copy(alpha = shadowAlpha * 0.45f),
              Color.Transparent,
            ),
          center = Offset(centerX, shadowY),
          radius = shadowWidth * 0.55f,
        ),
      topLeft = Offset(centerX - shadowWidth / 2f, shadowY - shadowHeight / 2f),
      size = Size(shadowWidth, shadowHeight),
    )

    // 2. Main 3D plump clay sphere with squash-and-stretch
    scale(scaleX = scaleX, scaleY = scaleY, pivot = Offset(centerX, centerY + floatOffsetY)) {
      val orbCenter = Offset(centerX, centerY + floatOffsetY)

      // Outer subtle pastel halo glow
      if (state != SessionState.OFFLINE) {
        drawCircle(
          brush =
            Brush.radialGradient(
              colors =
                listOf(
                  topColor.copy(alpha = 0.28f + smoothLevel * 0.22f),
                  bottomColor.copy(alpha = 0.09f),
                  Color.Transparent,
                ),
              center = orbCenter,
              radius = baseRadius * 1.32f,
            ),
          radius = baseRadius * 1.32f,
          center = orbCenter,
        )
      }

      // Main clay body radial gradient (light source at upper-left)
      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                Color.White.copy(alpha = 0.92f),
                topColor,
                bottomColor,
                lerpColor(bottomColor, Color(0xFF28376B), 0.28f),
              ),
            center = Offset(orbCenter.x - baseRadius * 0.34f, orbCenter.y - baseRadius * 0.36f),
            radius = baseRadius * 1.48f,
          ),
        radius = baseRadius,
        center = orbCenter,
      )

      // Soft lower-right ambient bounce light for plump toy-like roundness
      drawCircle(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                Color.White.copy(alpha = 0.26f),
                Color.Transparent,
              ),
            center = Offset(orbCenter.x + baseRadius * 0.42f, orbCenter.y + baseRadius * 0.46f),
            radius = baseRadius * 0.58f,
          ),
        radius = baseRadius * 0.96f,
        center = orbCenter,
      )

      // Glossy top-left specular highlight blob
      val highlightCenter = Offset(orbCenter.x - baseRadius * 0.33f, orbCenter.y - baseRadius * 0.36f)
      drawOval(
        brush =
          Brush.radialGradient(
            colors =
              listOf(
                Color.White.copy(alpha = 0.85f),
                Color.White.copy(alpha = 0.18f),
                Color.Transparent,
              ),
            center = highlightCenter,
            radius = baseRadius * 0.38f,
          ),
        topLeft = Offset(highlightCenter.x - baseRadius * 0.32f, highlightCenter.y - baseRadius * 0.20f),
        size = Size(baseRadius * 0.64f, baseRadius * 0.40f),
      )

      // Crisp secondary pinpoint shine dot
      drawCircle(
        color = Color.White.copy(alpha = 0.72f),
        radius = baseRadius * 0.065f,
        center = Offset(orbCenter.x - baseRadius * 0.14f, orbCenter.y - baseRadius * 0.52f),
      )
    }
  }
}

private fun lerpColor(a: Color, b: Color, t: Float): Color {
  val f = t.coerceIn(0f, 1f)
  return Color(
    red = a.red + (b.red - a.red) * f,
    green = a.green + (b.green - a.green) * f,
    blue = a.blue + (b.blue - a.blue) * f,
    alpha = a.alpha + (b.alpha - a.alpha) * f,
  )
}
