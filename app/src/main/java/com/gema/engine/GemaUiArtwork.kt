package com.gema.engine

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/** Scalable native vector-style identity mark for the Gema Engine interface. */
class GemaLogoView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = min(width, height) * 0.44f
        val points = listOf(
            cx to cy - radius,
            cx + radius * 0.86f to cy - radius * 0.5f,
            cx + radius * 0.86f to cy + radius * 0.5f,
            cx to cy + radius,
            cx - radius * 0.86f to cy + radius * 0.5f,
            cx - radius * 0.86f to cy - radius * 0.5f
        )
        paint.shader = LinearGradient(
            cx - radius, cy - radius, cx + radius, cy + radius,
            intArrayOf(0xffbd70ff.toInt(), 0xff7625f5.toInt(), 0xff351078.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawPath(polygon(points), paint)
        paint.shader = null
        paint.color = 0xff0b0816.toInt()
        val inner = listOf(
            cx to cy - radius * 0.57f,
            cx + radius * 0.49f to cy - radius * 0.28f,
            cx + radius * 0.49f to cy + radius * 0.28f,
            cx to cy + radius * 0.57f,
            cx - radius * 0.49f to cy + radius * 0.28f,
            cx - radius * 0.49f to cy - radius * 0.28f
        )
        canvas.drawPath(polygon(inner), paint)
        paint.color = 0xff9d49ff.toInt()
        canvas.drawRoundRect(
            RectF(cx - radius * 0.06f, cy - radius * 0.08f, cx + radius * 0.67f, cy + radius * 0.10f),
            radius * 0.08f, radius * 0.08f, paint
        )
        paint.color = 0xffd8b4ff.toInt()
        canvas.drawCircle(cx + radius * 0.61f, cy + radius * 0.01f, radius * 0.09f, paint)
    }

    private fun polygon(points: List<Pair<Float, Float>>): Path = Path().apply {
        if (points.isEmpty()) return@apply
        moveTo(points[0].first, points[0].second)
        points.drop(1).forEach { lineTo(it.first, it.second) }
        close()
    }
}

/** Lightweight, resolution-independent preview artwork for the project templates. */
class ProjectArtworkView(
    context: Context,
    private val kind: String
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        paint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(0xff21143d.toInt(), 0xff100d20.toInt(), 0xff080713.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(RectF(0f, 0f, w, h), 16f * density, 16f * density, paint)
        paint.shader = null
        drawGrid(canvas, w, h)

        when (kind.uppercase()) {
            "EMPTY" -> drawEmpty(canvas, w, h)
            "STUDIO" -> drawStudio(canvas, w, h)
            "CHARACTER" -> drawCharacter(canvas, w, h)
            "FOREST" -> drawForest(canvas, w, h)
            "CAR" -> drawCar(canvas, w, h)
            "SPACE" -> drawSpace(canvas, w, h)
            "MATERIALS" -> drawMaterials(canvas, w, h)
            else -> drawCube(canvas, w * 0.5f, h * 0.51f, min(w, h) * 0.29f)
        }
    }

    private fun drawGrid(canvas: Canvas, w: Float, h: Float) {
        paint.color = 0x337c4bd5
        paint.strokeWidth = 1f * density
        val horizon = h * 0.64f
        for (i in -5..5) {
            val x = w * 0.5f + i * w * 0.12f
            canvas.drawLine(w * 0.5f, horizon, x, h, paint)
        }
        for (i in 1..5) {
            val y = horizon + (h - horizon) * i / 6f
            canvas.drawLine(w * 0.06f, y, w * 0.94f, y, paint)
        }
    }

    private fun drawCube(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val top = cy - size
        val mid = cy - size * 0.48f
        val bottom = cy + size
        val left = cx - size * 0.82f
        val right = cx + size * 0.82f
        paint.color = 0xffa66bff.toInt()
        canvas.drawPath(pathOf(cx to top, right to mid, cx to cy, left to mid), paint)
        paint.color = 0xff7540d7.toInt()
        canvas.drawPath(pathOf(left to mid, cx to cy, cx to bottom, left to cy + size * 0.48f), paint)
        paint.color = 0xff4b23a4.toInt()
        canvas.drawPath(pathOf(cx to cy, right to mid, right to cy + size * 0.48f, cx to bottom), paint)
        paint.color = 0xffdfc7ff.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        canvas.drawPath(pathOf(cx to top, right to mid, right to cy + size * 0.48f, cx to bottom,
            left to cy + size * 0.48f, left to mid, cx to top), paint)
        canvas.drawLine(cx, top, cx, bottom, paint)
        canvas.drawLine(left, mid, cx, cy, paint)
        canvas.drawLine(right, mid, cx, cy, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawEmpty(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.5f
        paint.color = 0xffb88cff.toInt()
        paint.strokeWidth = 2f * density
        paint.style = Paint.Style.STROKE
        canvas.drawCircle(cx, cy, min(w, h) * 0.19f, paint)
        canvas.drawLine(cx - min(w, h) * 0.30f, cy, cx + min(w, h) * 0.30f, cy, paint)
        canvas.drawLine(cx, cy - min(w, h) * 0.30f, cx, cy + min(w, h) * 0.30f, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xffd8b9ff.toInt()
        canvas.drawCircle(cx, cy, 3f * density, paint)
    }

    private fun drawStudio(canvas: Canvas, w: Float, h: Float) {
        drawCube(canvas, w * 0.39f, h * 0.55f, min(w, h) * 0.22f)
        paint.shader = LinearGradient(w * 0.56f, h * 0.35f, w * 0.79f, h * 0.66f,
            0xffe8d9ff.toInt(), 0xff8547df.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(w * 0.72f, h * 0.48f, min(w, h) * 0.17f, paint)
        paint.shader = null
    }

    private fun drawCharacter(canvas: Canvas, w: Float, h: Float) {
        val cx = w * 0.5f
        val head = h * 0.25f
        paint.color = 0xffd8cbf7.toInt()
        canvas.drawCircle(cx, head, h * 0.075f, paint)
        paint.strokeWidth = 7f * density
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(cx, h * 0.34f, cx, h * 0.66f, paint)
        canvas.drawLine(cx - w * 0.24f, h * 0.43f, cx + w * 0.24f, h * 0.43f, paint)
        canvas.drawLine(cx, h * 0.65f, cx - w * 0.15f, h * 0.88f, paint)
        canvas.drawLine(cx, h * 0.65f, cx + w * 0.15f, h * 0.88f, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawForest(canvas: Canvas, w: Float, h: Float) {
        paint.color = 0xff2b7655.toInt()
        canvas.drawRect(0f, h * 0.69f, w, h, paint)
        for (i in 0..4) {
            val x = w * (0.12f + i * 0.19f)
            val y = h * (0.47f + (i % 2) * 0.07f)
            paint.color = 0xff75472f.toInt()
            canvas.drawRect(x - 3f * density, y, x + 3f * density, y + h * 0.22f, paint)
            paint.color = if (i % 2 == 0) 0xff48a56a.toInt() else 0xff288b67.toInt()
            canvas.drawPath(pathOf(x to y - h * 0.22f, x - w * 0.09f to y + h * 0.03f,
                x + w * 0.09f to y + h * 0.03f), paint)
        }
    }

    private fun drawCar(canvas: Canvas, w: Float, h: Float) {
        val body = pathOf(
            w * 0.16f to h * 0.63f, w * 0.27f to h * 0.49f,
            w * 0.39f to h * 0.43f, w * 0.66f to h * 0.43f,
            w * 0.81f to h * 0.59f, w * 0.87f to h * 0.66f,
            w * 0.83f to h * 0.75f, w * 0.18f to h * 0.75f
        )
        paint.color = 0xff7834e5.toInt()
        canvas.drawPath(body, paint)
        paint.color = 0xffc69bff.toInt()
        canvas.drawPath(pathOf(w * 0.34f to h * 0.48f, w * 0.43f to h * 0.34f,
            w * 0.64f to h * 0.34f, w * 0.75f to h * 0.55f), paint)
        paint.color = 0xff0a0813.toInt()
        canvas.drawCircle(w * 0.31f, h * 0.75f, h * 0.085f, paint)
        canvas.drawCircle(w * 0.72f, h * 0.75f, h * 0.085f, paint)
        paint.color = 0xffd7c6ff.toInt()
        canvas.drawCircle(w * 0.31f, h * 0.75f, h * 0.035f, paint)
        canvas.drawCircle(w * 0.72f, h * 0.75f, h * 0.035f, paint)
    }

    private fun drawSpace(canvas: Canvas, w: Float, h: Float) {
        paint.shader = LinearGradient(w * 0.2f, h * 0.15f, w * 0.8f, h * 0.8f,
            0xffb8a1ff.toInt(), 0xff4d2c9b.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(w * 0.72f, h * 0.42f, min(w, h) * 0.22f, paint)
        paint.shader = null
        paint.color = 0xffb98aff.toInt()
        paint.strokeWidth = 3f * density
        paint.style = Paint.Style.STROKE
        canvas.drawOval(RectF(w * 0.18f, h * 0.28f, w * 0.88f, h * 0.70f), paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(w * 0.23f, h * 0.39f, 4f * density, paint)
        canvas.drawCircle(w * 0.54f, h * 0.17f, 2.5f * density, paint)
    }

    private fun drawMaterials(canvas: Canvas, w: Float, h: Float) {
        paint.shader = LinearGradient(w * 0.28f, h * 0.20f, w * 0.72f, h * 0.76f,
            0xffeadcff.toInt(), 0xff6326ca.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(w * 0.43f, h * 0.49f, min(w, h) * 0.25f, paint)
        paint.shader = null
        val colors = intArrayOf(0xff6e4a9d.toInt(), 0xff8c6042.toInt(), 0xffb9becb.toInt())
        colors.forEachIndexed { index, color ->
            paint.color = color
            val x = w * (0.70f + index * 0.09f)
            canvas.drawRoundRect(RectF(x, h * 0.32f, x + w * 0.07f, h * 0.66f),
                4f * density, 4f * density, paint)
        }
    }

    private fun pathOf(vararg points: Pair<Float, Float>): Path = Path().apply {
        if (points.isEmpty()) return@apply
        moveTo(points[0].first, points[0].second)
        points.drop(1).forEach { lineTo(it.first, it.second) }
        close()
    }
}
