package com.example

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * Reusable 3D Claymorphism drawable taking base color, corner radius, and depth.
 * Renders soft outer bottom-right shadow, top-left white highlight, diagonal body gradient,
 * and subtle inner top-left rim light + bottom-right inner shade.
 * When [pressed] is true, shadows invert so the surface appears pressed into the clay canvas.
 */
class ClayDrawable(
  private val baseColor: Int,
  private val cornerRadiusPx: Float,
  private val depthPx: Float,
  private val pressed: Boolean = false,
  private val glowColor: Int = Color.TRANSPARENT,
) : Drawable() {

  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val rectF = RectF()
  private val clipPath = Path()
  private var alphaValue = 255

  override fun draw(canvas: Canvas) {
    val b: Rect = bounds
    if (b.isEmpty) return

    val d = max(2f, depthPx)
    val r = min(cornerRadiusPx, min(b.width(), b.height()) / 2f)
    rectF.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())

    if (!pressed) {
      // Optional active cyan glow halo underneath
      if (Color.alpha(glowColor) > 0) {
        glowPaint.color = adjustAlpha(glowColor, 0.55f)
        glowPaint.maskFilter = BlurMaskFilter(d * 2.1f, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(rectF, r, r, glowPaint)
      }

      // Outer bottom-right soft dark shadow
      shadowPaint.color = darken(baseColor, 0.22f, alpha = 115)
      shadowPaint.maskFilter = BlurMaskFilter(d * 1.45f, BlurMaskFilter.Blur.NORMAL)
      val darkRect = RectF(rectF).apply { offset(d * 0.55f, d * 0.72f) }
      canvas.drawRoundRect(darkRect, r, r, shadowPaint)

      // Outer top-left soft white glow
      highlightPaint.color = Color.argb(215, 255, 255, 255)
      highlightPaint.maskFilter = BlurMaskFilter(d * 1.25f, BlurMaskFilter.Blur.NORMAL)
      val lightRect = RectF(rectF).apply { offset(-d * 0.45f, -d * 0.52f) }
      canvas.drawRoundRect(lightRect, r, r, highlightPaint)
    }

    // Main plump clay body with diagonal soft sheen
    val bodyTop = if (pressed) darken(baseColor, 0.045f) else lighten(baseColor, 0.06f)
    val bodyBottom = if (pressed) lighten(baseColor, 0.03f) else darken(baseColor, 0.05f)
    paint.shader =
      LinearGradient(
        rectF.left,
        rectF.top,
        rectF.right,
        rectF.bottom,
        bodyTop,
        bodyBottom,
        Shader.TileMode.CLAMP,
      )
    paint.alpha = alphaValue
    canvas.drawRoundRect(rectF, r, r, paint)
    paint.shader = null

    // Inner bevel light & shadow clipped strictly inside the rounded clay shape
    canvas.save()
    clipPath.reset()
    clipPath.addRoundRect(rectF, r, r, Path.Direction.CW)
    canvas.clipPath(clipPath)

    if (pressed) {
      // Inverted inner shadows for sunken pressed feel
      drawInnerStroke(
        canvas = canvas,
        color = darken(baseColor, 0.26f, alpha = 140),
        strokeWidth = d * 1.15f,
        offsetX = d * 0.45f,
        offsetY = d * 0.5f,
        radius = r,
        blur = d * 0.9f,
      )
      drawInnerStroke(
        canvas = canvas,
        color = Color.argb(210, 255, 255, 255),
        strokeWidth = d * 0.9f,
        offsetX = -d * 0.35f,
        offsetY = -d * 0.4f,
        radius = r,
        blur = d * 0.8f,
      )
    } else {
      // Plump inner top-left highlight & bottom-right soft shade
      drawInnerStroke(
        canvas = canvas,
        color = Color.argb(205, 255, 255, 255),
        strokeWidth = d * 0.85f,
        offsetX = d * 0.28f,
        offsetY = d * 0.32f,
        radius = r,
        blur = d * 0.72f,
      )
      drawInnerStroke(
        canvas = canvas,
        color = darken(baseColor, 0.20f, alpha = 95),
        strokeWidth = d * 0.9f,
        offsetX = -d * 0.3f,
        offsetY = -d * 0.35f,
        radius = r,
        blur = d * 0.78f,
      )
    }

    canvas.restore()
  }

  private fun drawInnerStroke(
    canvas: Canvas,
    color: Int,
    strokeWidth: Float,
    offsetX: Float,
    offsetY: Float,
    radius: Float,
    blur: Float,
  ) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.style = Paint.Style.STROKE
    p.strokeWidth = strokeWidth
    p.color = color
    p.maskFilter = BlurMaskFilter(max(1f, blur), BlurMaskFilter.Blur.NORMAL)
    val shifted = RectF(rectF).apply { offset(offsetX, offsetY) }
    canvas.drawRoundRect(shifted, radius, radius, p)
  }

  override fun setAlpha(alpha: Int) {
    alphaValue = alpha
    invalidateSelf()
  }

  override fun setColorFilter(colorFilter: ColorFilter?) {
    paint.colorFilter = colorFilter
    invalidateSelf()
  }

  @Deprecated("Deprecated in Java")
  override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

  private fun darken(color: Int, factor: Float, alpha: Int = Color.alpha(color)): Int {
    val r = (Color.red(color) * (1f - factor)).toInt().coerceIn(0, 255)
    val g = (Color.green(color) * (1f - factor)).toInt().coerceIn(0, 255)
    val b = (Color.blue(color) * (1f - factor)).toInt().coerceIn(0, 255)
    return Color.argb(alpha, r, g, b)
  }

  private fun lighten(color: Int, factor: Float, alpha: Int = Color.alpha(color)): Int {
    val r = (Color.red(color) + (255 - Color.red(color)) * factor).toInt().coerceIn(0, 255)
    val g = (Color.green(color) + (255 - Color.green(color)) * factor).toInt().coerceIn(0, 255)
    val b = (Color.blue(color) + (255 - Color.blue(color)) * factor).toInt().coerceIn(0, 255)
    return Color.argb(alpha, r, g, b)
  }

  private fun adjustAlpha(color: Int, scale: Float): Int {
    val a = (Color.alpha(color) * scale).toInt().coerceIn(0, 255)
    return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
  }
}

/**
 * Compose modifier wrapping [ClayDrawable] so every card, bubble, chip, and button
 * on the main screen shares identical 3D claymorphism shading and pressed shadow inversion.
 */
fun Modifier.claySurface(
  color: ComposeColor,
  cornerRadius: Dp = 28.dp,
  depth: Dp = 9.dp,
  pressed: Boolean = false,
  isCircle: Boolean = false,
  glowColor: ComposeColor = ComposeColor.Transparent,
): Modifier =
  this.drawBehind {
    val radiusPx = if (isCircle) min(size.width, size.height) / 2f else cornerRadius.toPx()
    val drawable =
      ClayDrawable(
        baseColor = color.toArgb(),
        cornerRadiusPx = radiusPx,
        depthPx = depth.toPx(),
        pressed = pressed,
        glowColor = glowColor.toArgb(),
      )
    drawable.setBounds(0, 0, size.width.toInt(), size.height.toInt())
    drawIntoCanvas { canvas ->
      drawable.draw(canvas.nativeCanvas)
    }
  }
