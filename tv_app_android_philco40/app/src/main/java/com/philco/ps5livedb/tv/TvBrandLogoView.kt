package com.philco.ps5livedb.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

class TvBrandLogoView(context: Context) : View(context) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#04050E") }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bladePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.MITER }
    private val sPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeJoin = Paint.Join.MITER }
    private val rect = RectF()
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val u = minOf(width.toFloat(), height.toFloat())
        val ox = (width - u) / 2f
        val oy = (height - u) / 2f
        val pad = u * 0.08f
        rect.set(ox + pad, oy + pad, ox + u - pad, oy + u - pad)
        canvas.drawRoundRect(rect, u * 0.16f, u * 0.16f, bgPaint)

        framePaint.strokeWidth = (u * 0.04f).coerceAtLeast(1.8f)
        framePaint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(Color.parseColor("#38BDF8"), Color.parseColor("#A855F7")), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, u * 0.16f, u * 0.16f, framePaint)

        bladePaint.strokeWidth = (u * 0.036f).coerceAtLeast(1.5f)
        bladePaint.color = Color.parseColor("#38BDF8")
        canvas.drawLine(ox + u * 0.24f, oy + u * 0.22f, ox + u * 0.28f, oy + u * 0.80f, bladePaint)
        bladePaint.color = Color.parseColor("#A855F7")
        canvas.drawLine(ox + u * 0.76f, oy + u * 0.22f, ox + u * 0.72f, oy + u * 0.80f, bladePaint)

        sPaint.strokeWidth = (u * 0.042f).coerceAtLeast(1.6f)
        path.reset()
        path.moveTo(ox + u * 0.65f, oy + u * 0.30f)
        path.lineTo(ox + u * 0.42f, oy + u * 0.30f)
        path.lineTo(ox + u * 0.35f, oy + u * 0.42f)
        path.lineTo(ox + u * 0.35f, oy + u * 0.51f)
        path.lineTo(ox + u * 0.57f, oy + u * 0.56f)
        path.lineTo(ox + u * 0.57f, oy + u * 0.65f)
        path.lineTo(ox + u * 0.35f, oy + u * 0.72f)
        path.lineTo(ox + u * 0.63f, oy + u * 0.72f)
        canvas.drawPath(path, sPaint)
    }
}
