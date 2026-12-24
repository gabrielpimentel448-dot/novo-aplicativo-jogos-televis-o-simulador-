package com.philco.ps5livedb.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * Logo neon |S| completa para Android TV com brilho azul/magenta e simbolos Δ ○ × □.
 */
class TvBrandLogoView(context: Context) : View(context) {

    private var pulse = 185
    private val animator = ValueAnimator.ofInt(135, 255).apply {
        duration = 1800L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener { pulse = it.animatedValue as Int; invalidate() }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#04050E") }
    private val nebulaPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bladePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.MITER }
    private val sPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeJoin = Paint.Join.MITER }
    private val symPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    private val path = Path()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val u = minOf(width.toFloat(), height.toFloat())
        val ox = (width - u) / 2f
        val oy = (height - u) / 2f
        val pad = u * 0.06f
        val r = u * 0.16f

        rect.set(ox + pad, oy + pad, ox + u - pad, oy + u - pad)
        canvas.drawRoundRect(rect, r, r, bgPaint)

        // Nebulosa azul/violeta de fundo
        nebulaPaint.shader = RadialGradient(
            ox + u * 0.44f, oy + u * 0.50f, u * 0.45f,
            Color.argb((pulse * 0.35f).toInt(), 37, 99, 235), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, nebulaPaint)
        nebulaPaint.shader = RadialGradient(
            ox + u * 0.72f, oy + u * 0.45f, u * 0.40f,
            Color.argb((pulse * 0.35f).toInt(), 168, 85, 247), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, nebulaPaint)

        // Moldura neon
        framePaint.strokeWidth = (u * 0.028f).coerceAtLeast(2f)
        framePaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(Color.parseColor("#38BDF8"), Color.parseColor("#6366F1"), Color.parseColor("#C084FC")),
            null, Shader.TileMode.CLAMP
        )
        framePaint.alpha = pulse
        canvas.drawRoundRect(rect, r, r, framePaint)

        // Laminas neon
        bladePaint.strokeWidth = (u * 0.026f).coerceAtLeast(2f)
        bladePaint.shader = LinearGradient(
            ox, oy + u * 0.16f, ox + u * 0.8f, oy + u * 0.86f,
            intArrayOf(Color.parseColor("#38BDF8"), Color.parseColor("#A855F7")),
            null, Shader.TileMode.CLAMP
        )
        path.reset()
        path.moveTo(ox + u * 0.20f, oy + u * 0.19f)
        path.lineTo(ox + u * 0.24f, oy + u * 0.25f)
        path.lineTo(ox + u * 0.28f, oy + u * 0.83f)
        path.lineTo(ox + u * 0.25f, oy + u * 0.78f)
        path.close()
        canvas.drawPath(path, bladePaint)

        path.reset()
        path.moveTo(ox + u * 0.69f, oy + u * 0.19f)
        path.lineTo(ox + u * 0.65f, oy + u * 0.25f)
        path.lineTo(ox + u * 0.61f, oy + u * 0.83f)
        path.lineTo(ox + u * 0.64f, oy + u * 0.78f)
        path.close()
        canvas.drawPath(path, bladePaint)

        // S geometrico central
        sPaint.strokeWidth = (u * 0.030f).coerceAtLeast(2.2f)
        path.reset()
        path.moveTo(ox + u * 0.61f, oy + u * 0.29f)
        path.lineTo(ox + u * 0.39f, oy + u * 0.29f)
        path.lineTo(ox + u * 0.30f, oy + u * 0.39f)
        path.lineTo(ox + u * 0.30f, oy + u * 0.51f)
        path.lineTo(ox + u * 0.52f, oy + u * 0.57f)
        path.lineTo(ox + u * 0.52f, oy + u * 0.64f)
        path.lineTo(ox + u * 0.37f, oy + u * 0.64f)
        path.lineTo(ox + u * 0.29f, oy + u * 0.73f)
        path.lineTo(ox + u * 0.54f, oy + u * 0.73f)
        path.lineTo(ox + u * 0.61f, oy + u * 0.65f)
        path.lineTo(ox + u * 0.61f, oy + u * 0.53f)
        path.lineTo(ox + u * 0.38f, oy + u * 0.47f)
        path.lineTo(ox + u * 0.38f, oy + u * 0.40f)
        path.lineTo(ox + u * 0.55f, oy + u * 0.40f)
        path.close()
        canvas.drawPath(path, sPaint)

        // Simbolos PlayStation neon na direita: Δ ○ × □
        symPaint.strokeWidth = (u * 0.019f).coerceAtLeast(1.5f)
        val sx = ox + u * 0.80f
        val sr = u * 0.046f

        // Triangulo
        symPaint.color = Color.parseColor("#38BDF8")
        path.reset()
        path.moveTo(sx, oy + u * 0.22f)
        path.lineTo(sx + sr, oy + u * 0.22f + sr * 1.7f)
        path.lineTo(sx - sr, oy + u * 0.22f + sr * 1.7f)
        path.close()
        canvas.drawPath(path, symPaint)

        // Circulo
        symPaint.color = Color.parseColor("#F43F5E")
        canvas.drawCircle(sx, oy + u * 0.44f, sr, symPaint)

        // X
        symPaint.color = Color.parseColor("#60A5FA")
        val xy = oy + u * 0.61f
        canvas.drawLine(sx - sr, xy - sr, sx + sr, xy + sr, symPaint)
        canvas.drawLine(sx + sr, xy - sr, sx - sr, xy + sr, symPaint)

        // Quadrado inclinado
        symPaint.color = Color.parseColor("#EC4899")
        val qy = oy + u * 0.78f
        path.reset()
        path.moveTo(sx, qy - sr)
        path.lineTo(sx + sr, qy)
        path.lineTo(sx, qy + sr)
        path.lineTo(sx - sr, qy)
        path.close()
        canvas.drawPath(path, symPaint)
    }
}
