package com.gema.engine

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import android.util.Base64
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.UUID
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import kotlin.math.max
import kotlin.math.sqrt

private const val BG = 0xff101720.toInt()
private const val SURFACE = 0xff192431.toInt()
private const val SURFACE_2 = 0xff223244.toInt()
private const val ACCENT = 0xff55c7ed.toInt()
private const val TEXT = 0xfff1f5fa.toInt()
private const val MUTED = 0xffa6b4c5.toInt()

private var sketchCanvas: SketchCanvasView? = null
private var active2DLayerIndex = 0

private class SketchCanvasView(
    context: android.content.Context,
    val layer: Layer2D,
    private val onStrokeStart: () -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private var current: DrawStroke2D? = null
    private var penColor = 0xfff1f5fa.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun setPenColor(color: Int) { penColor = color }
    fun undo() { if (layer.strokes.isNotEmpty()) { onStrokeStart(); layer.strokes.removeAt(layer.strokes.lastIndex) }; invalidate() }
    fun clearLayer() { if (layer.strokes.isNotEmpty()) onStrokeStart(); layer.strokes.clear(); invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xff0c131b.toInt())
        if (!layer.visible) return
        layer.strokes.forEach { stroke ->
            if (stroke.points.isEmpty()) return@forEach
            paint.color = stroke.color
            paint.alpha = (Color.alpha(stroke.color) * layer.opacity.coerceIn(0f, 1f)).toInt()
            paint.strokeWidth = stroke.width * density
            val path = Path()
            val first = stroke.points.first()
            path.moveTo(first.x * width, first.y * height)
            stroke.points.drop(1).forEach { path.lineTo(it.x * width, it.y * height) }
            if (stroke.points.size == 1) {
                canvas.drawCircle(first.x * width, first.y * height, paint.strokeWidth / 2f, paint.apply { style = Paint.Style.FILL })
                paint.style = Paint.Style.STROKE
            } else canvas.drawPath(path, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                onStrokeStart()
                current = DrawStroke2D(penColor, 4f)
                current?.points?.add(Vec3((event.x / width.coerceAtLeast(1)).coerceIn(0f,1f),
                    (event.y / height.coerceAtLeast(1)).coerceIn(0f,1f), 0f))
                current?.let { layer.strokes.add(it) }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                current?.points?.add(Vec3((event.x / width.coerceAtLeast(1)).coerceIn(0f,1f),
                    (event.y / height.coerceAtLeast(1)).coerceIn(0f,1f), 0f))
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                current?.points?.add(Vec3((event.x / width.coerceAtLeast(1)).coerceIn(0f,1f),
                    (event.y / height.coerceAtLeast(1)).coerceIn(0f,1f), 0f))
                current = null
                invalidate()
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                current?.let { layer.strokes.remove(it) }
                current = null
                invalidate()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

private data class GizmoAxis(val startX: Float, val startY: Float, val endX: Float, val endY: Float)

private data class ModifierPreviewCacheEntry(
    val signature: Long,
    val evaluatedMesh: MeshData?
)

private data class RenderItem(
    val id: String, val name: String, val vertices: FloatArray,
    val sourceVertexIndices: IntArray,
    val wireVertices: FloatArray,
    val normals: FloatArray,
    val tangents: FloatArray,
    val texCoords: FloatArray,
    val textureUri: String?,
    val normalTextureUri: String?,
    val normalScale: Float,
    val metallicRoughnessTextureUri: String?,
    val occlusionTextureUri: String?,
    val emissiveTextureUri: String?,
    val position: Vec3, val rotation: Vec3, val scale: Vec3,
    val color: Vec3,
    val emissive: Vec3,
    val roughness: Float,
    val metallic: Float,
    val alpha: Float,
    val alphaMode: String,
    val alphaCutoff: Float,
    val selected: Boolean,
    val wireframe: Boolean, val outlines: Boolean,
    val displayMode: String
)

/** Touch-editable single-channel animation curve editor. */
private class AnimationCurveEditorView(
    context: android.content.Context,
    private val clip: AnimationClip,
    private val track: AnimationTrack,
    private val propertyChannel: Int,
    private val axis: Int,
    private val onEdit: (String) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val plot = Paint(Paint.ANTI_ALIAS_FLAG)
    private var activeKey: TransformKeyframe? = null
    private var dragLow = -1f
    private var dragHigh = 1f
    private val left get() = 42f * density
    private val right get() = width - 14f * density
    private val top get() = 16f * density
    private val bottom get() = height - 28f * density

    private fun channel(key: TransformKeyframe): Float {
        val vector = when (propertyChannel) {
            1 -> key.rotation
            2 -> key.scale
            else -> key.position
        }
        return when (axis) {
            0 -> vector.x
            2 -> vector.z
            else -> vector.y
        }
    }

    private fun setChannel(key: TransformKeyframe, value: Float) {
        val vector = when (propertyChannel) {
            1 -> key.rotation
            2 -> key.scale
            else -> key.position
        }
        when (axis) {
            0 -> vector.x = value
            2 -> vector.z = value
            else -> vector.y = value
        }
    }

    private fun range(): Pair<Float, Float> {
        val values = track.keys.map { channel(it) }
        if (values.isEmpty()) return -1f to 1f
        var low = values.minOrNull() ?: -1f
        var high = values.maxOrNull() ?: 1f
        if (high - low < 0.001f) { low -= 1f; high += 1f }
        val pad = (high - low) * 0.18f
        return (low - pad) to (high + pad)
    }

    private fun point(key: TransformKeyframe, low: Float, high: Float): Pair<Float, Float> {
        val duration = clip.duration.coerceAtLeast(0.01f)
        val x = left + (key.time / duration).coerceIn(0f, 1f) * (right - left)
        val y = bottom - ((channel(key) - low) / (high - low)) * (bottom - top)
        return x to y
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xff0b111a.toInt())
        plot.style = Paint.Style.STROKE
        plot.strokeWidth = 1f * density
        plot.color = 0xff293647.toInt()
        for (i in 0..5) {
            val x = left + (right - left) * i / 5f
            canvas.drawLine(x, top, x, bottom, plot)
        }
        for (i in 0..4) {
            val y = top + (bottom - top) * i / 4f
            canvas.drawLine(left, y, right, y, plot)
        }
        plot.style = Paint.Style.FILL
        plot.textSize = 10f * density
        plot.color = 0xff8795a8.toInt()
        canvas.drawText("0", left - 12f * density, bottom + 17f * density, plot)
        canvas.drawText("%.1f s".format(clip.duration), right - 34f * density, bottom + 17f * density, plot)

        val keys = track.keys.sortedBy { it.time }
        if (keys.isEmpty()) {
            plot.color = 0xff9aa8bb.toInt()
            canvas.drawText("Añade keyframes para crear una curva", left, (top + bottom) * 0.5f, plot)
            return
        }
        val (low, high) = range()
        if (keys.size > 1) {
            val curve = Path()
            val first = point(keys.first(), low, high)
            curve.moveTo(first.first, first.second)
            for (i in 0 until keys.lastIndex) {
                val current = point(keys[i], low, high)
                val next = point(keys[i + 1], low, high)
                val dx = next.first - current.first
                when (keys[i].interpolation) {
                    "CONSTANT" -> {
                        curve.lineTo(next.first, current.second)
                        curve.lineTo(next.first, next.second)
                    }
                    "BEZIER" -> curve.cubicTo(
                        current.first + dx / 3f, current.second,
                        next.first - dx / 3f, next.second,
                        next.first, next.second
                    )
                    else -> curve.lineTo(next.first, next.second)
                }
            }
            plot.color = 0xffa45bff.toInt()
            plot.strokeWidth = 2.4f * density
            plot.style = Paint.Style.STROKE
            canvas.drawPath(curve, plot)
            plot.style = Paint.Style.FILL
        }
        keys.forEach { key ->
            val p = point(key, low, high)
            val selected = key === activeKey
            plot.color = if (selected) 0xffffffff.toInt() else 0xffb36cff.toInt()
            val size = (if (selected) 6f else 4.5f) * density
            val diamond = Path().apply {
                moveTo(p.first, p.second - size)
                lineTo(p.first + size, p.second)
                lineTo(p.first, p.second + size)
                lineTo(p.first - size, p.second)
                close()
            }
            canvas.drawPath(diamond, plot)
        }
        plot.color = 0xff9aa8bb.toInt()
        plot.textSize = 10f * density
        val channelName = listOf("POS", "ROT", "SCALE")[propertyChannel.coerceIn(0, 2)]
        canvas.drawText(channelName + " " + listOf("X", "Y", "Z")[axis.coerceIn(0, 2)], 8f * density, 13f * density, plot)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val (low, high) = range()
                activeKey = track.keys.minByOrNull { key ->
                    val p = point(key, low, high)
                    val dx = p.first - event.x
                    val dy = p.second - event.y
                    dx * dx + dy * dy
                }
                val key = activeKey ?: return false
                dragLow = low
                dragHigh = high
                val p = point(key, low, high)
                val dx = p.first - event.x
                val dy = p.second - event.y
                if (dx * dx + dy * dy > (30f * density) * (30f * density)) {
                    activeKey = null
                    return false
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                onEdit("start")
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val key = activeKey ?: return false
                val low = dragLow
                val high = dragHigh
                val duration = clip.duration.coerceAtLeast(0.01f)
                val fraction = ((event.x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val proposed = fraction * duration
                val ordered = track.keys.sortedBy { it.time }
                val index = ordered.indexOfFirst { it === key }
                val minTime = if (index > 0) ordered[index - 1].time + 0.01f else 0f
                val maxTime = if (index >= 0 && index < ordered.lastIndex) ordered[index + 1].time - 0.01f else duration
                key.time = proposed.coerceIn(minTime.coerceAtMost(maxTime), maxTime.coerceAtLeast(minTime))
                val valueFraction = ((bottom - event.y) / (bottom - top).coerceAtLeast(1f)).coerceIn(0f, 1f)
                setChannel(key, low + valueFraction * (high - low))
                track.keys.sortBy { it.time }
                invalidate()
                onEdit("change")
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (activeKey != null) {
                    track.keys.sortBy { it.time }
                    onEdit("end")
                    activeKey = null
                    invalidate()
                    performClick()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                activeKey = null
                onEdit("end")
                invalidate()
                return true
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** Basic editable UV0 map: draws triangle UVs and supports direct point dragging. */
private data class MeshSelectionGlyph(
    val kind: String,
    val points: List<Pair<Float, Float>>
)

/** Non-interactive overlay that makes selected mesh components visible in the viewport. */
private class MeshSelectionOverlayView(
    context: android.content.Context,
    private val glyphProvider: () -> List<MeshSelectionGlyph>
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        glyphProvider().forEach { glyph ->
            when (glyph.kind) {
                "VERTEX" -> {
                    val point = glyph.points.firstOrNull() ?: return@forEach
                    paint.style = Paint.Style.FILL
                    paint.color = 0xee100a1d.toInt()
                    canvas.drawCircle(point.first, point.second, 8f * density, paint)
                    paint.color = 0xffd7a5ff.toInt()
                    canvas.drawCircle(point.first, point.second, 5f * density, paint)
                    paint.color = 0xffffffff.toInt()
                    canvas.drawCircle(point.first, point.second, 1.8f * density, paint)
                }
                "EDGE" -> {
                    if (glyph.points.size < 2) return@forEach
                    val a = glyph.points[0]
                    val b = glyph.points[1]
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 5f * density
                    paint.color = 0xdd160a29.toInt()
                    canvas.drawLine(a.first, a.second, b.first, b.second, paint)
                    paint.strokeWidth = 2.7f * density
                    paint.color = 0xffc88cff.toInt()
                    canvas.drawLine(a.first, a.second, b.first, b.second, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = 0xffffffff.toInt()
                    canvas.drawCircle(a.first, a.second, 3f * density, paint)
                    canvas.drawCircle(b.first, b.second, 3f * density, paint)
                }
                "FACE" -> {
                    if (glyph.points.size < 3) return@forEach
                    val path = Path().apply {
                        moveTo(glyph.points[0].first, glyph.points[0].second)
                        lineTo(glyph.points[1].first, glyph.points[1].second)
                        lineTo(glyph.points[2].first, glyph.points[2].second)
                        close()
                    }
                    paint.style = Paint.Style.FILL
                    paint.color = 0x447c35dd
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2f * density
                    paint.color = 0xffc88cff.toInt()
                    canvas.drawPath(path, paint)
                }
            }
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}


private class UvMapEditorView(
    context: android.content.Context,
    private val mesh: MeshData,
    private val selectedProvider: () -> Int,
    private val onStartEdit: () -> Unit,
    private val onSelect: (Int) -> Unit,
    private val onChange: () -> Unit,
    private val onFinishEdit: () -> Unit,
    private val selectionModeProvider: () -> String = { "POINT" },
    private val selectedIslandProvider: () -> UvIsland? = { null },
    private val onMoveIsland: (Float, Float) -> Unit = { _, _ -> }
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var activeIndex = -1
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var left = 0f
    private var top = 0f
    private var side = 0f

    private fun updateBounds() {
        val margin = 16f * density
        side = (minOf(width.toFloat(), height.toFloat()) - margin * 2f).coerceAtLeast(1f)
        left = (width - side) * 0.5f
        top = (height - side) * 0.5f
    }

    private fun toScreen(uv: Vec2): Pair<Float, Float> =
        (left + uv.x * side) to (top + (1f - uv.y) * side)

    private fun toUv(x: Float, y: Float): Pair<Float, Float> =
        ((x - left) / side).coerceIn(0f, 1f) to (1f - (y - top) / side).coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xff0b111a.toInt())
        updateBounds()
        if (mesh.texCoords0.size != mesh.positions.size || mesh.texCoords0.isEmpty()) {
            paint.color = 0xff9aa8bb.toInt()
            paint.textSize = 11f * density
            canvas.drawText("No hay UV0. Genera una proyección para empezar.", 12f * density, height * 0.5f, paint)
            return
        }

        paint.style = Paint.Style.FILL
        paint.color = 0xff151020.toInt()
        canvas.drawRect(left, top, left + side, top + side, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * density
        for (step in 0..10) {
            val offset = side * step / 10f
            paint.color = if (step == 0 || step == 10) 0xff8062a7.toInt() else 0x334e3a70
            canvas.drawLine(left + offset, top, left + offset, top + side, paint)
            canvas.drawLine(left, top + offset, left + side, top + offset, paint)
        }
        paint.color = 0xffb98aff.toInt()
        paint.strokeWidth = 1.5f * density
        canvas.drawRect(left, top, left + side, top + side, paint)

        canvas.save()
        canvas.clipRect(left, top, left + side, top + side)
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        val faceLimit = minOf(indices.size / 3, 6000)
        val selectedIslandFaces = if (selectionModeProvider() == "ISLAND")
            selectedIslandProvider()?.faceIndices.orEmpty() else emptySet()
        selectedIslandFaces.filter { it in 0 until faceLimit }.forEach { face ->
            val offset = face * 3
            val aIndex = indices[offset]
            val bIndex = indices[offset + 1]
            val cIndex = indices[offset + 2]
            if (aIndex !in mesh.texCoords0.indices || bIndex !in mesh.texCoords0.indices || cIndex !in mesh.texCoords0.indices) return@forEach
            val a = toScreen(mesh.texCoords0[aIndex])
            val b = toScreen(mesh.texCoords0[bIndex])
            val d = toScreen(mesh.texCoords0[cIndex])
            val path = Path().apply {
                moveTo(a.first, a.second)
                lineTo(b.first, b.second)
                lineTo(d.first, d.second)
                close()
            }
            paint.style = Paint.Style.FILL
            paint.color = 0x557c3bce
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            paint.color = 0xffe6d3ff.toInt()
            paint.strokeWidth = 2f * density
            canvas.drawPath(path, paint)
        }
        val selectedIslandVertices = if (selectionModeProvider() == "ISLAND")
            selectedIslandProvider()?.vertexIndices.orEmpty() else emptySet()
        paint.color = 0xffa77be3.toInt()
        paint.strokeWidth = 1.2f * density
        paint.style = Paint.Style.STROKE
        for (face in 0 until faceLimit) {
            val offset = face * 3
            val aIndex = indices[offset]
            val bIndex = indices[offset + 1]
            val cIndex = indices[offset + 2]
            if (aIndex !in mesh.texCoords0.indices || bIndex !in mesh.texCoords0.indices || cIndex !in mesh.texCoords0.indices) continue
            val a = toScreen(mesh.texCoords0[aIndex])
            val b = toScreen(mesh.texCoords0[bIndex])
            val d = toScreen(mesh.texCoords0[cIndex])
            canvas.drawLine(a.first, a.second, b.first, b.second, paint)
            canvas.drawLine(b.first, b.second, d.first, d.second, paint)
            canvas.drawLine(d.first, d.second, a.first, a.second, paint)
        }
        paint.style = Paint.Style.FILL
        val pointLimit = minOf(mesh.texCoords0.size, 9000)
        for (index in 0 until pointLimit) {
            val point = toScreen(mesh.texCoords0[index])
            val selected = index == selectedProvider()
            val islandMember = index in selectedIslandVertices
            paint.color = when {
                selected -> 0xffffffff.toInt()
                islandMember -> 0xffe6c6ff.toInt()
                else -> 0xffb18ae8.toInt()
            }
            canvas.drawCircle(point.first, point.second, (if (selected) 5f else if (islandMember) 4f else 2.8f) * density, paint)
            if (selected) {
                paint.style = Paint.Style.STROKE
                paint.color = 0xffa45bff.toInt()
                paint.strokeWidth = 2f * density
                canvas.drawCircle(point.first, point.second, 9f * density, paint)
                paint.style = Paint.Style.FILL
            }
        }
        canvas.restore()
        paint.color = 0xff9aa8bb.toInt()
        paint.textSize = 9f * density
        paint.style = Paint.Style.FILL
        canvas.drawText("UV0 · " + mesh.texCoords0.size + " puntos · " + faceLimit + " caras", left, top + side + 13f * density, paint)
    }

    private fun containsPoint(
        x: Float, y: Float,
        a: Pair<Float, Float>, b: Pair<Float, Float>, c: Pair<Float, Float>
    ): Boolean {
        fun sign(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float =
            (px - bx) * (ay - by) - (ax - bx) * (py - by)
        val d1 = sign(x, y, a.first, a.second, b.first, b.second)
        val d2 = sign(x, y, b.first, b.second, c.first, c.second)
        val d3 = sign(x, y, c.first, c.second, a.first, a.second)
        val hasNegative = d1 < 0f || d2 < 0f || d3 < 0f
        val hasPositive = d1 > 0f || d2 > 0f || d3 > 0f
        return !(hasNegative && hasPositive)
    }

    private fun hitSelectedIsland(screenX: Float, screenY: Float): Boolean {
        val island = selectedIslandProvider() ?: return false
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        return island.faceIndices.any { face ->
            val offset = face * 3
            if (offset < 0 || offset + 2 >= indices.size) return@any false
            val aIndex = indices[offset]
            val bIndex = indices[offset + 1]
            val cIndex = indices[offset + 2]
            if (aIndex !in mesh.texCoords0.indices || bIndex !in mesh.texCoords0.indices || cIndex !in mesh.texCoords0.indices) {
                return@any false
            }
            containsPoint(
                screenX, screenY,
                toScreen(mesh.texCoords0[aIndex]),
                toScreen(mesh.texCoords0[bIndex]),
                toScreen(mesh.texCoords0[cIndex])
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mesh.texCoords0.size != mesh.positions.size || mesh.texCoords0.isEmpty()) return false
        updateBounds()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (selectionModeProvider() == "ISLAND") {
                    if (!hitSelectedIsland(event.x, event.y)) return false
                    activeIndex = -2
                    lastTouchX = event.x
                    lastTouchY = event.y
                    onStartEdit()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                var best = -1
                var bestDistance = Float.POSITIVE_INFINITY
                mesh.texCoords0.forEachIndexed { index, uv ->
                    val point = toScreen(uv)
                    val dx = point.first - event.x
                    val dy = point.second - event.y
                    val distance = dx * dx + dy * dy
                    if (distance < bestDistance) { bestDistance = distance; best = index }
                }
                val hitRadius = 22f * density
                if (best < 0 || bestDistance > hitRadius * hitRadius) return false
                activeIndex = best
                onStartEdit()
                onSelect(best)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeIndex == -2) {
                    val deltaU = (event.x - lastTouchX) / side.coerceAtLeast(1f)
                    val deltaV = -(event.y - lastTouchY) / side.coerceAtLeast(1f)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    onMoveIsland(deltaU, deltaV)
                    invalidate()
                    return true
                }
                val uv = mesh.texCoords0.getOrNull(activeIndex) ?: return false
                val point = toUv(event.x, event.y)
                uv.x = point.first
                uv.y = point.second
                onChange()
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (activeIndex != -1) {
                    activeIndex = -1
                    onFinishEdit()
                    invalidate()
                    performClick()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (activeIndex != -1) onFinishEdit()
                activeIndex = -1
                invalidate()
                return true
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

private class OrbitGLView(
    activity: Activity,
    private val onOrbit: (Float, Float) -> Unit,
    private val onZoom: (Float) -> Unit,
    private val onPan: (Float, Float) -> Unit,
    private val onTap: (Float, Float, Float, Float) -> Unit
) : GLSurfaceView(activity) {
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastDistance = 0f
    private var lastCenterX = 0f
    private var lastCenterY = 0f
    private var moved = false
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; downX = event.x; downY = event.y; moved = false
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    lastDistance = spacing(event)
                    lastCenterX = (event.getX(0)+event.getX(1))*0.5f
                    lastCenterY = (event.getY(0)+event.getY(1))*0.5f
                    moved = true
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val d = spacing(event)
                    val centerX = (event.getX(0)+event.getX(1))*0.5f
                    val centerY = (event.getY(0)+event.getY(1))*0.5f
                    if (lastDistance > 0f && d > 0f) onZoom(d / lastDistance)
                    if (lastCenterX != 0f || lastCenterY != 0f) onPan(centerX-lastCenterX,centerY-lastCenterY)
                    lastDistance = d
                    lastCenterX = centerX
                    lastCenterY = centerY
                } else {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (kotlin.math.abs(event.x - downX) + kotlin.math.abs(event.y - downY) > 12f) moved = true
                    if (moved) onOrbit(dx, dy)
                    lastX = event.x; lastY = event.y
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) onTap(event.x, event.y, width.toFloat(), height.toFloat())
                lastDistance = 0f; performClick(); return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val remainingIndex=if(event.actionIndex==0) 1 else 0
                if(remainingIndex<event.pointerCount) {
                    lastX=event.getX(remainingIndex)
                    lastY=event.getY(remainingIndex)
                    downX=lastX
                    downY=lastY
                }
                lastDistance=0f
                moved=true
                return true
            }
            MotionEvent.ACTION_CANCEL -> { lastDistance=0f; moved=true; return true }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    private fun spacing(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        val dx = e.getX(0) - e.getX(1); val dy = e.getY(0) - e.getY(1)
        return sqrt(dx * dx + dy * dy)
    }
}

/** Touch-friendly transform handles drawn over the 3D viewport. */
private class TransformGizmoView(
    context: android.content.Context,
    private val modeProvider: () -> String,
    private val enabledProvider: () -> Boolean,
    private val pivotProvider: () -> Pair<Float,Float>?,
    private val axesProvider: () -> List<GizmoAxis>?,
    private val onStart: () -> Unit,
    private val onDrag: (Int, Float) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var activeAxis = -1
    private var previousX = 0f
    private var previousY = 0f
    private var previousAngle = 0f
    private val length get() = 76f * density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!enabledProvider()) return
        val pivot = pivotProvider() ?: return
        val cx = pivot.first
        val cy = pivot.second
        val mode = modeProvider()
        paint.strokeWidth = 3.5f * density
        paint.color = 0xfff15b65.toInt()
        if (mode == "ROTATE") {
            listOf(42f, 58f, 74f).forEachIndexed { index, radius ->
                paint.color = axisColor(index)
                canvas.drawCircle(cx, cy, radius * density, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = 0xffffffff.toInt()
            canvas.drawCircle(cx, cy, 5f * density, paint)
            paint.style = Paint.Style.STROKE
            return
        }
        val axes = axesProvider()
        val endpoints = axes?.takeIf { it.size == 3 } ?: listOf(
            GizmoAxis(cx,cy,cx+length,cy),
            GizmoAxis(cx,cy,cx,cy-length),
            GizmoAxis(cx,cy,cx-length*0.72f,cy+length*0.72f)
        )
        endpoints.forEachIndexed { index, axis ->
            paint.color = axisColor(index)
            canvas.drawLine(axis.startX, axis.startY, axis.endX, axis.endY, paint)
            if (mode == "SCALE") {
                paint.style = Paint.Style.FILL
                val size = 9f * density
                canvas.drawRect(axis.endX-size,axis.endY-size,axis.endX+size,axis.endY+size,paint)
                paint.style = Paint.Style.STROKE
            } else {
                val angle = kotlin.math.atan2(axis.endY-axis.startY,axis.endX-axis.startX)
                val wing = 13f*density
                val back = 15f*density
                val cosine = kotlin.math.cos(angle).toFloat()
                val sine = kotlin.math.sin(angle).toFloat()
                val leftX = axis.endX-cosine*back+kotlin.math.cos(angle+Math.PI/2).toFloat()*wing
                val leftY = axis.endY-sine*back+kotlin.math.sin(angle+Math.PI/2).toFloat()*wing
                val rightX = axis.endX-cosine*back+kotlin.math.cos(angle-Math.PI/2).toFloat()*wing
                val rightY = axis.endY-sine*back+kotlin.math.sin(angle-Math.PI/2).toFloat()*wing
                canvas.drawLine(axis.endX,axis.endY,leftX,leftY,paint)
                canvas.drawLine(axis.endX,axis.endY,rightX,rightY,paint)
            }
        }
        paint.style = Paint.Style.FILL
        paint.color = 0xffffffff.toInt()
        canvas.drawCircle(cx, cy, 5f * density, paint)
        paint.style = Paint.Style.STROKE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!enabledProvider()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeAxis = hitTest(event.x, event.y)
                if (activeAxis < 0) return false
                onStart()
                previousX = event.x
                previousY = event.y
                val initialPivot = pivotProvider() ?: Pair(width*0.5f,height*0.52f)
                previousAngle = kotlin.math.atan2(event.y-initialPivot.second,event.x-initialPivot.first)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeAxis < 0) return false
                val dx = event.x - previousX
                val dy = event.y - previousY
                val delta = if (modeProvider() == "ROTATE") {
                    val pivot = pivotProvider() ?: Pair(width*0.5f,height*0.52f)
                    val angle = kotlin.math.atan2(event.y-pivot.second,event.x-pivot.first)
                    var difference = angle-previousAngle
                    while (difference > Math.PI.toFloat()) difference -= (2*Math.PI).toFloat()
                    while (difference < -Math.PI.toFloat()) difference += (2*Math.PI).toFloat()
                    previousAngle = angle
                    difference / Math.PI.toFloat()
                } else {
                    val axes = axesProvider()?.getOrNull(activeAxis)
                    if (axes != null) {
                        val vx=axes.endX-axes.startX
                        val vy=axes.endY-axes.startY
                        val length2=(vx*vx+vy*vy).coerceAtLeast(1f)
                        (dx*vx+dy*vy)/kotlin.math.sqrt(length2)/(95f*density)
                    } else when (activeAxis) {
                        0 -> dx/(95f*density)
                        1 -> -dy/(95f*density)
                        else -> (dx-dy)/(135f*density)
                    }
                }
                onDrag(activeAxis,delta)
                previousX = event.x
                previousY = event.y
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeAxis = -1
                invalidate()
                performClick()
                return true
            }
        }
        return activeAxis >= 0
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun hitTest(x: Float, y: Float): Int {
        val pivot = pivotProvider() ?: return -1
        val cx = pivot.first
        val cy = pivot.second
        if (modeProvider() == "ROTATE") {
            val radius = kotlin.math.sqrt((x-cx)*(x-cx) + (y-cy)*(y-cy)) / density
            val rings = listOf(42f,58f,74f)
            val closest = rings.indices.minByOrNull { kotlin.math.abs(radius-rings[it]) } ?: return -1
            return if (kotlin.math.abs(radius-rings[closest]) <= 15f) closest else -1
        }
        val axes = axesProvider()?.takeIf { it.size == 3 } ?: listOf(
            GizmoAxis(cx,cy,cx+length,cy),
            GizmoAxis(cx,cy,cx,cy-length),
            GizmoAxis(cx,cy,cx-length*0.72f,cy+length*0.72f)
        )
        val distances = axes.map { axis ->
            val vx=axis.endX-axis.startX
            val vy=axis.endY-axis.startY
            val denom=(vx*vx+vy*vy).coerceAtLeast(1f)
            val t=(((x-axis.startX)*vx+(y-axis.startY)*vy)/denom).coerceIn(0f,1f)
            val px=axis.startX+t*vx
            val py=axis.startY+t*vy
            val dx=x-px; val dy=y-py
            dx*dx+dy*dy
        }
        val nearest = distances.indices.minByOrNull { distances[it] } ?: return -1
        return if (distances[nearest] <= (20f*density)*(20f*density)) nearest else -1
    }

    private fun axisColor(axis: Int): Int = when(axis) {
        0 -> 0xfffa626c.toInt()
        1 -> 0xff61d991.toInt()
        else -> 0xff5c9dff.toInt()
    }
}

class MainActivity : Activity() {
    private var project = EditorProject()
    private val autosaveFileName = "gema_autosave.gme"
    private var hasAutosave = false
    private var selectedId: String? = null
    private var activeTab = "Scene"
    private var viewportDisplayMode = "SOLID"
    private val modifierPreviewCache = mutableMapOf<String, ModifierPreviewCacheEntry>()
    private var transformMode = "MOVE"
    private var transformSpace = "LOCAL"
    private var snapEnabled = false
    private val snapRemainders = FloatArray(3)
    private val undoHistory = ArrayDeque<String>()
    private val redoHistory = ArrayDeque<String>()
    private var restoringHistory = false
    private var meshEditMode = false
    private var meshSelectionMode = "VERTEX"
    private var selectedBoneIndex = 0
    private var weightPaintMode = false
    private var selectedVertexIndex = 0
    private var selectedEdgeIndex = 0
    private var selectedFaceIndex = 0
    private var meshBevelWidth = 0.15f
    private var meshMultiSelectEnabled = false
    private val selectedVertexIndices = linkedSetOf<Int>()
    private val selectedEdgeIndices = linkedSetOf<Int>()
    private val selectedFaceIndices = linkedSetOf<Int>()
    private var playing = false
    private var simulating = false
    private var currentTime = 0f
    private var graphAxis = 1
    private var graphProperty = 0
    private var selectedUvIndex = 0
    private var uvSelectionMode = "POINT"
    private var selectedUvIslandIndex = 0
    private lateinit var root: LinearLayout
    private lateinit var renderer: GemaRenderer
    private lateinit var glView: OrbitGLView
    private lateinit var viewportInfo: TextView
    private lateinit var panel: LinearLayout
    private var precisionRowView: LinearLayout? = null
    private var viewportBadge: TextView? = null
    private val displayModeButtons = linkedMapOf<String, Button>()
    private lateinit var panelWeightPreview: TextView
    private lateinit var timelineSeek: SeekBar
    private lateinit var timelineLabel: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val physicsWorld = PhysicsWorld()
    private var lastFrame = 0L
    private var saveKind = ""
    private var textureTarget: String? = null
    private var textureSlotTarget: String = "BASE_COLOR"
    private var editorOpen = false
    private lateinit var editorTitle: TextView
    private lateinit var footerInfo: TextView
    private lateinit var tabStrip: LinearLayout
    private val tabButtons = linkedMapOf<String,Button>()
    private val modeButtons = linkedMapOf<String,Button>()
    private var assetsTreeUri: Uri? = null
    private var pendingImportUri: Uri? = null
    private var exportFolderUri: Uri? = null
    private val externalAssets = linkedMapOf<String, ByteArray>()
    private val importedNodeIds = linkedMapOf<Int, String>()
    private var gizmoView: TransformGizmoView? = null
    private var meshSelectionOverlayView: MeshSelectionOverlayView? = null

    private val frameLoop = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = if (lastFrame == 0L) 1f / 30f else ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrame = now
            if (simulating) physicsWorld.step(project.scene.nodes, dt)
            if (playing) {
                val clip = activeClip()
                currentTime += dt
                if (currentTime > clip.duration) currentTime = 0f
                TimelineEvaluator.apply(clip, currentTime, project.scene)
                updateTimelineUi()
            }
            if (simulating || playing) { pushSceneToRenderer(); handler.postDelayed(this, 33L) }
            else lastFrame = 0L
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        hasAutosave = restoreAutosave()
        if (!hasAutosave) {
            project.scene.cameras.add(CameraData())
            addObject("Cube", "CUBE", Vec3(0f, 1f, 0f), true)
        } else {
            if (project.scene.cameras.isEmpty()) project.scene.cameras.add(CameraData())
            selectedId = project.scene.nodes.firstOrNull()?.id
        }
        showHome()
    }

    private fun autosaveStore() = AtomicFile(getFileStreamPath(autosaveFileName))

    private fun saveAutosave() {
        val store = autosaveStore()
        try {
            val output = store.startWrite()
            try {
                output.write(ProjectCodec.encode(project).toByteArray(Charsets.UTF_8))
                output.fd.sync()
                store.finishWrite(output)
                hasAutosave = true
            } catch (error: Exception) {
                store.failWrite(output)
                throw error
            }
        } catch (_: Exception) {
            // AtomicFile keeps the last complete save if a new write is interrupted.
            hasAutosave = getFileStreamPath(autosaveFileName).exists()
        }
    }

    private fun restoreAutosave(): Boolean {
        return try {
            val json = autosaveStore().openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            val restoredProject = ProjectCodec.decode(json)
            project = restoredProject
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun deleteAutosave() {
        autosaveStore().delete()
        hasAutosave = false
    }

    /** Starts a fresh project and clears transient editor state from the previous session. */
    private fun startNewProject() {
        stopTasks()
        undoHistory.clear()
        redoHistory.clear()
        restoringHistory = false

        project = EditorProject(name = "Mi proyecto")
        project.scene.cameras.add(CameraData())
        selectedId = null
        activeTab = "Scene"
        transformMode = "MOVE"
        transformSpace = "LOCAL"
        snapEnabled = false
        snapRemainders.fill(0f)
        meshEditMode = false
        meshSelectionMode = "VERTEX"
        selectedBoneIndex = 0
        weightPaintMode = false
        selectedVertexIndex = 0
        selectedEdgeIndex = 0
        selectedFaceIndex = 0
        currentTime = 0f
        externalAssets.clear()
        importedNodeIds.clear()

        addObject("Cube", "CUBE", Vec3(0f, 1f, 0f), true)
        // The default cube is part of the new project, not an undoable previous state.
        undoHistory.clear()
        redoHistory.clear()
        saveAutosave()
        openEditor("Scene")
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun newRoot() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private fun text(value: String, size: Float = 13f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER_VERTICAL
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    private fun btn(value: String, action: () -> Unit, primary: Boolean = false) =
        Button(this).apply {
            text = value; textSize = 12f; isAllCaps = false; minHeight = dp(48); minimumHeight = dp(48)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setTextColor(if (primary) 0xff07131b.toInt() else TEXT)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(if (primary) ACCENT else SURFACE_2))
            setOnClickListener { action() }
        }
    private fun section(title: String, sub: String? = null) {
        panel.addView(text(title, 15f, TEXT, true))
        if (sub != null) panel.addView(text(sub, 10f, MUTED))
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun recordUndo() {
        if (restoringHistory) return
        try {
            undoHistory.addLast(ProjectCodec.encode(project))
            while (undoHistory.size > 12) undoHistory.removeFirst()
            redoHistory.clear()
        } catch (error: Exception) {
            toast("No se pudo crear el punto de restauración: " + error.message)
        }
    }

    private fun undoProject() {
        if (undoHistory.isEmpty()) { toast("No hay más acciones para deshacer."); return }
        try {
            redoHistory.addLast(ProjectCodec.encode(project))
            restoringHistory = true
            project = ProjectCodec.decode(undoHistory.removeLast())
            restoringHistory = false
            selectedId = selectedId?.takeIf { id -> project.scene.nodes.any { it.id == id } }
                ?: project.scene.nodes.firstOrNull()?.id
            pushSceneToRenderer()
            openEditor(activeTab)
            toast("Acción deshecha")
        } catch (error: Exception) {
            restoringHistory = false
            toast("No se pudo deshacer: " + error.message)
        }
    }

    private fun redoProject() {
        if (redoHistory.isEmpty()) { toast("No hay acciones para rehacer."); return }
        try {
            undoHistory.addLast(ProjectCodec.encode(project))
            restoringHistory = true
            project = ProjectCodec.decode(redoHistory.removeLast())
            restoringHistory = false
            selectedId = selectedId?.takeIf { id -> project.scene.nodes.any { it.id == id } }
                ?: project.scene.nodes.firstOrNull()?.id
            pushSceneToRenderer()
            openEditor(activeTab)
            toast("Acción rehecha")
        } catch (error: Exception) {
            restoringHistory = false
            toast("No se pudo rehacer: " + error.message)
        }
    }

    private fun showHome() {
        stopTasks()
        editorOpen = false
        if (::glView.isInitialized) glView.onPause()
        root = newRoot()
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("GEMA ENGINE", 20f, TEXT, true), LinearLayout.LayoutParams(0, dp(52), 1f))
        header.addView(text("STUDIO  •  MOBILE", 10f, ACCENT, true))
        root.addView(header)
        val scroll = ScrollView(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(20)) }
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(20), dp(18), dp(20)); setBackgroundColor(SURFACE)
        }
        hero.addView(text("Crea sin límites.", 28f, TEXT, true))
        hero.addView(text("Modela, anima y construye mundos 3D desde tu móvil.", 14f, MUTED))
        hero.addView(text("MODELADO  •  ANIMACIÓN  •  MATERIALES  •  SHADERS", 10f, ACCENT, true))
        body.addView(hero)
        val create = btn("＋   Crear nuevo proyecto", {
            startNewProject()
        }, true)
        body.addView(create, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(14) })
        body.addView(btn("Abrir proyecto  ·  GME / GLB / GLTF / OBJ", { openDocument() }),
            LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(8) })
        body.addView(btn(if (hasAutosave) "Continuar con el último proyecto guardado" else "Continuar en el editor", {
            openEditor("Scene")
        }, hasAutosave), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(8) })
        if (hasAutosave) {
            body.addView(btn("Eliminar autoguardado local", {
                AlertDialog.Builder(this).setTitle("Eliminar copia local")
                    .setMessage("Esto elimina la copia automática del dispositivo. Los archivos .gme exportados no se borran.")
                    .setNegativeButton("Cancelar",null)
                    .setPositiveButton("Eliminar") { _, _ -> deleteAutosave(); toast("Autoguardado eliminado"); showHome() }.show()
            }))
        }
        body.addView(text("Tu espacio creativo", 18f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(12) })
        homeCard(body, "Modelado y escena", "Primitivas, jerarquía, transformaciones y cámaras", "Abrir editor") { openEditor("Scene") }
        homeCard(body, "Animación y rigging", "Timeline, keyframes, armatures y huesos", "Ver herramientas") { openEditor("Animation") }
        homeCard(body, "Materiales y render", "Colores, texturas, efectos y ajustes visuales", "Ver materiales") { openEditor("Materials") }
        homeCard(body, "Código y shaders", "Editor GLSL ES y ejemplos de shaders", "Abrir shaders") { openEditor("Shaders") }
        body.addView(text("Gema Engine 0.2.0  •  Vista previa de desarrollo", 10f, MUTED).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(20), 0, dp(8))
        })
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun homeCard(body: LinearLayout, title: String, description: String, cta: String, action: () -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12)); setBackgroundColor(SURFACE)
        }
        card.addView(text(title, 16f, TEXT, true))
        card.addView(text(description, 12f, MUTED))
        card.addView(btn(cta + "  →", action), LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(8) })
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun openEditor(tab: String = activeTab) {
        activeTab = tab
        if (editorOpen && ::panel.isInitialized) {
            editorTitle.text = project.name
            updateTabButtons()
            updateModeButtons()
            buildPanel()
            pushSceneToRenderer()
            gizmoView?.invalidate()
            footerInfo.text = project.scene.nodes.size.toString() + " OBJ  ·  " +
                project.rigs.sumOf { it.bones.size } + " HUESOS  ·  " + project.scene.cameras.size + " CAM"
            return
        }
        editorOpen = true
        root = newRoot()
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(btn("‹", { showHome() }), LinearLayout.LayoutParams(dp(46), dp(44)))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        editorTitle = text(project.name + "  ✎", 15f, TEXT, true).apply {
            setOnClickListener { renameProject() }
        }
        titleBox.addView(editorTitle)
        titleBox.addView(text("ESCENA 3D  •  " + project.scene.nodes.size + " objetos", 9f, MUTED))
        top.addView(titleBox, LinearLayout.LayoutParams(0, dp(48), 1f))
        top.addView(btn("Guardar", { saveGme() }, true))
        root.addView(top)

        val canvas = FrameLayout(this)
        glView = OrbitGLView(this, { dx, dy -> renderer.orbit(dx, dy); requestViewportRender(); gizmoView?.invalidate() },
            { factor -> renderer.zoom(factor); requestViewportRender(); gizmoView?.invalidate() },
            { dx, dy -> renderer.pan(dx, dy); requestViewportRender(); gizmoView?.invalidate() },
            { x, y, w, h ->
                if(weightPaintMode) {
                    val vertex=renderer.pickVertex(x,y,w,h)
                    if(vertex!=null) runOnUiThread {
                        selectedVertexIndex=vertex
                        activeTab="Rig"
                        openEditor("Rig")
                    }
                } else if(meshEditMode) {
                    if(meshSelectionMode=="VERTEX") {
                        val vertex=renderer.pickVertex(x,y,w,h)
                        if(vertex!=null) runOnUiThread {
                            selectedVertexIndex=vertex
                            activeTab="Transform"
                            openEditor("Transform")
                        }
                    } else if(meshSelectionMode=="EDGE") {
                        val edge=pickMeshEdgeAt(x,y,w,h)
                        if(edge!=null) runOnUiThread {
                            selectedEdgeIndex=edge
                            activeTab="Transform"
                            openEditor("Transform")
                        }
                    } else {
                        val face=renderer.pickFace(x,y,w,h)
                        if(face!=null) runOnUiThread {
                            selectedFaceIndex=face
                            activeTab="Transform"
                            openEditor("Transform")
                        }
                    }
                } else {
                    renderer.pick(x,y,w,h)?.let { picked ->
                        selectedId=picked
                        pushSceneToRenderer()
                        runOnUiThread { refreshViewportSelection() }
                    }
                }
            }
        ).apply {
            setEGLContextClientVersion(2)
            renderer = GemaRenderer()
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        canvas.addView(glView, FrameLayout.LayoutParams(-1, -1))
        val badge = text("PERSPECTIVA  •  SOLID", 10f, ACCENT, true).apply {
            setPadding(dp(9), dp(5), dp(9), dp(5)); setBackgroundColor(0xcc14212d.toInt())
        }
        canvas.addView(badge, FrameLayout.LayoutParams(-2, dp(28), Gravity.TOP or Gravity.START).apply {
            setMargins(dp(8), dp(8), 0, 0)
        })
        viewportInfo = text("1 dedo: orbitar  ·  Pellizcar: zoom  ·  2 dedos: desplazar", 10f).apply {
            setPadding(dp(9), dp(5), dp(9), dp(5)); setBackgroundColor(0xcc14212d.toInt())
        }
        canvas.addView(viewportInfo, FrameLayout.LayoutParams(-2, dp(28), Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(8), 0, 0, dp(8))
        })
        gizmoView = TransformGizmoView(this,
            { transformMode },
            { selectedNode() != null && !meshEditMode },
            { selectedNode()?.let { renderer.projectPoint(worldTransform(it), glView.width.toFloat(), glView.height.toFloat()) } },
            { selectedNode()?.let { renderer.projectAxes(worldTransform(it), glView.width.toFloat(), glView.height.toFloat(), transformSpace == "LOCAL") } },
            { recordUndo() },
            { axis, delta -> applyGizmoDelta(axis, delta) }
        )
        canvas.addView(gizmoView, FrameLayout.LayoutParams(-1, -1))
        val cameraBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xcc14212d.toInt())
        }
        listOf("Front","Side","Top","Persp","Focus").forEach { preset ->
            cameraBar.addView(btn(preset, {
                when (preset) {
                    "Focus" -> selectedNode()?.let { node ->
                        val mesh=node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                        val localRadius=mesh.positions.maxOfOrNull { point ->
                            kotlin.math.sqrt(point.x*point.x+point.y*point.y+point.z*point.z)
                        } ?: 1f
                        val world=worldTransform(node)
                        val scale=max(world.scale.x,max(world.scale.y,world.scale.z))
                        renderer.focusOn(world.position,localRadius*scale)
                    }
                    else -> renderer.setViewPreset(preset)
                }
                requestViewportRender()
                gizmoView?.invalidate()
            }), LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        canvas.addView(cameraBar, FrameLayout.LayoutParams(-1, dp(50), Gravity.TOP or Gravity.END).apply {
            setMargins(dp(120), dp(4), dp(4), 0)
        })
        val displayScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xcc101720.toInt())
        }
        val displayBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        displayModeButtons.clear()
        listOf("WIREFRAME" to "Malla", "SOLID" to "Sólido", "MATERIAL" to "Material", "RENDERED" to "Render").forEach { (mode,label) ->
            val control = btn(label, {
                viewportDisplayMode = mode
                updateViewportDisplayButtons()
                viewportBadge?.text = "PERSPECTIVA  •  " + label.uppercase()
                pushSceneToRenderer()
            }, viewportDisplayMode == mode)
            displayModeButtons[mode] = control
            displayBar.addView(control, LinearLayout.LayoutParams(dp(82), dp(38)))
        }
        displayScroll.addView(displayBar)
        canvas.addView(displayScroll, FrameLayout.LayoutParams(-1, dp(44), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(dp(8), 0, dp(8), dp(38))
        })

        val tools = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(4)) }
        modeButtons.clear()
        listOf("MOVE", "ROTATE", "SCALE").forEach { mode ->
            val modeButton = btn(if (transformMode == mode) "● " + mode else mode, {
                transformMode = mode
                updateModeButtons()
                gizmoView?.invalidate()
            }, transformMode == mode)
            modeButtons[mode] = modeButton
            tools.addView(modeButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        val precisionRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        precisionRowView = precisionRow
        precisionRow.addView(btn("Espacio: " + transformSpace, {
            transformSpace = if (transformSpace == "LOCAL") "WORLD" else "LOCAL"
            gizmoView?.invalidate()
            updatePrecisionButtons()
        }))
        precisionRow.addView(btn(if (snapEnabled) "Imán: ON" else "Imán: OFF", {
            snapEnabled = !snapEnabled
            snapRemainders.fill(0f)
            updatePrecisionButtons()
        }))
        val tabsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        tabStrip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tabButtons.clear()
        listOf("Scene", "Add", "Transform", "UV", "Materials", "Modifiers", "Animation", "Physics", "Rig", "Camera", "Effects", "2D", "Assets", "Shaders", "Export").forEach { name ->
            val tabButton = btn(if (activeTab == name) "● " + name else name, { openEditor(name) }, activeTab == name)
            tabButtons[name] = tabButton
            tabStrip.addView(tabButton)
        }
        tabsScroll.addView(tabStrip)

        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(SURFACE) }
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(12)) }
        scroll.addView(panel)
        val panelHeightDp = (resources.displayMetrics.heightPixels / resources.displayMetrics.density * 0.28f).toInt().coerceIn(176, 280)
        val isWideWorkspace = resources.configuration.screenWidthDp >= 720
        if (isWideWorkspace) {
            val centerColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            centerColumn.addView(canvas, LinearLayout.LayoutParams(-1, 0, 1f))
            centerColumn.addView(tools, LinearLayout.LayoutParams(-1, dp(46)))
            centerColumn.addView(precisionRow, LinearLayout.LayoutParams(-1, dp(40)))
            val inspectorColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SURFACE) }
            inspectorColumn.addView(tabsScroll, LinearLayout.LayoutParams(-1, dp(48)))
            inspectorColumn.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            val workspaceRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            workspaceRow.addView(centerColumn, LinearLayout.LayoutParams(0, -1, 1f))
            workspaceRow.addView(inspectorColumn, LinearLayout.LayoutParams(dp(316), -1))
            root.addView(workspaceRow, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            root.addView(canvas, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(tools)
            root.addView(precisionRow)
            root.addView(tabsScroll, LinearLayout.LayoutParams(-1, dp(52)))
            root.addView(scroll, LinearLayout.LayoutParams(-1, dp(panelHeightDp)))
        }
        buildPanel()
        updateViewportDisplayButtons()
        val footer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        footer.addView(text("GME 0.3 DEV", 9f, MUTED), LinearLayout.LayoutParams(0, dp(24), 1f))
        footerInfo = text(project.scene.nodes.size.toString() + " OBJ  ·  " +
            project.rigs.sumOf { it.bones.size } + " HUESOS  ·  " + project.scene.cameras.size + " CAM", 9f, MUTED)
        footer.addView(footerInfo)
        root.addView(footer)
        pushSceneToRenderer()
        setContentView(root)
        glView.onResume()
    }

    private fun updateTabButtons() {
        tabButtons.forEach { (name,button) ->
            button.text = if (activeTab == name) "● " + name else name
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (activeTab == name) ACCENT else SURFACE_2))
            button.setTextColor(if (activeTab == name) 0xff07131b.toInt() else TEXT)
        }
    }

    private fun updatePrecisionButtons() {
        if (!editorOpen) return
        val row = precisionRowView ?: return
        if (row.childCount >= 2) {
            (row.getChildAt(0) as? Button)?.text = "Espacio: " + transformSpace
            (row.getChildAt(1) as? Button)?.text = if (snapEnabled) "Imán: ON" else "Imán: OFF"
        }
    }

    private fun updateViewportDisplayButtons() {
        displayModeButtons.forEach { (mode, button) ->
            val active = viewportDisplayMode == mode
            button.text = when (mode) {
                "WIREFRAME" -> "Malla"
                "SOLID" -> "Sólido"
                "MATERIAL" -> "Material"
                else -> "Render"
            }
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(if (active) ACCENT else SURFACE_2))
            button.setTextColor(if (active) 0xff07131b.toInt() else TEXT)
        }
    }

    private fun updateModeButtons() {
        modeButtons.forEach { (name,button) ->
            button.text = if (transformMode == name) "● " + name else name
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (transformMode == name) ACCENT else SURFACE_2))
            button.setTextColor(if (transformMode == name) 0xff07131b.toInt() else TEXT)
        }
    }

    private fun snapDelta(axis: Int, value: Float, step: Float): Float {
        if (!snapEnabled) return value
        val total = snapRemainders[axis] + value
        val steps = (total / step).toInt()
        val applied = steps * step
        snapRemainders[axis] = total - applied
        return applied
    }

    private fun applyGizmoDelta(axis: Int, delta: Float) {
        val node = selectedNode() ?: return
        when (transformMode) {
            "MOVE" -> {
                val amount = snapDelta(axis, delta * 1.6f, 0.25f)
                val direction = when (axis) {
                    0 -> Vec3(1f,0f,0f)
                    1 -> Vec3(0f,1f,0f)
                    else -> Vec3(0f,0f,1f)
                }
                val localAmount = if (transformSpace == "LOCAL") direction * amount else {
                    val parent = project.scene.nodes.firstOrNull { it.id == node.parentId }
                    if (parent == null) direction * amount else {
                        val inverse = FloatArray(16)
                        val matrix = transformMatrix(worldTransform(parent))
                        if (Matrix.invertM(inverse,0,matrix,0)) {
                            val out=FloatArray(4)
                            Matrix.multiplyMV(out,0,inverse,0,floatArrayOf(direction.x,direction.y,direction.z,0f),0)
                            Vec3(out[0]*amount,out[1]*amount,out[2]*amount)
                        } else direction * amount
                    }
                }
                node.transform.position.x += localAmount.x
                node.transform.position.y += localAmount.y
                node.transform.position.z += localAmount.z
            }
            "ROTATE" -> {
                val amount = snapDelta(axis,delta*90f,15f)
                when (axis) {
                    0 -> node.transform.rotationEuler.x += amount
                    1 -> node.transform.rotationEuler.y += amount
                    else -> node.transform.rotationEuler.z += amount
                }
            }
            "SCALE" -> {
                val amount = snapDelta(axis,delta*0.25f,0.1f)
                val factor=(1f+amount).coerceIn(0.1f,3f)
                when (axis) {
                    0 -> node.transform.scale.x = (node.transform.scale.x*factor).coerceIn(0.01f,100f)
                    1 -> node.transform.scale.y = (node.transform.scale.y*factor).coerceIn(0.01f,100f)
                    else -> node.transform.scale.z = (node.transform.scale.z*factor).coerceIn(0.01f,100f)
                }
            }
        }
        pushSceneToRenderer()
        gizmoView?.invalidate()
    }

    private fun refreshViewportSelection() {
        viewportInfo.text = selectedNode()?.name ?: "Sin selección"
        gizmoView?.invalidate()
    }

    private fun buildPanel() {
        panel.removeAllViews()
        when (activeTab) {
            "Scene" -> scenePanel()
            "Add" -> addPanel()
            "Transform" -> transformPanel()
            "UV" -> uvPanel()
            "Materials" -> materialsPanel()
            "Modifiers" -> modifiersPanel()
            "Animation" -> animationPanel()
            "Physics" -> physicsPanel()
            "Rig" -> rigPanel()
            "Camera" -> cameraPanel()
            "Effects" -> effectsPanel()
            "2D" -> layers2DPanel()
            "Assets" -> assetsPanel()
            "Shaders" -> shadersPanel()
            "Export" -> exportPanel()
        }
    }

    private fun scenePanel() {
        section("Jerarquía", "Escena · objetos y componentes")
        val history = LinearLayout(this)
        history.addView(btn("↶", { undoProject() }))
        history.addView(btn("↷", { redoProject() }))
        history.addView(btn("+ Añadir", { openEditor("Add") }, true))
        history.addView(btn("Duplicar", { duplicateSelected(); openEditor("Scene") }))
        history.addView(btn("Eliminar", { deleteSelected() }))
        panel.addView(history)
        section("Mallas y objetos", "Selecciona un elemento para editarlo")
        project.scene.nodes.forEach { node ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(2), dp(6), dp(2)) }
            val kind = if (node.mesh != null || project.primitiveKinds.containsKey(node.id)) "⬡" else "◇"
            row.addView(text(kind, 18f, if (node.id == selectedId) ACCENT else MUTED),
                LinearLayout.LayoutParams(dp(30), dp(38)))
            row.addView(text(node.name, 13f, if (node.id == selectedId) ACCENT else TEXT, node.id == selectedId),
                LinearLayout.LayoutParams(0, dp(38), 1f))
            row.addView(btn("⋯", { objectActions(node) }))
            row.setOnClickListener { selectedId = node.id; meshEditMode = false; openEditor("Scene") }
            row.setBackgroundColor(if (node.id == selectedId) 0xff263a4e.toInt() else Color.TRANSPARENT)
            panel.addView(row)
        }
        section("Cámaras", "Componentes de cámara de la escena")
        project.scene.cameras.forEachIndexed { index, camera ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, dp(6), 0) }
            row.addView(text("▣", 17f, 0xffffc56e.toInt()), LinearLayout.LayoutParams(dp(30), dp(36)))
            row.addView(text(camera.name, 12f, TEXT), LinearLayout.LayoutParams(0, dp(36), 1f))
            row.addView(btn("Editar", { openEditor("Camera") }))
            panel.addView(row)
        }
        section("Luces", "Fuentes de iluminación")
        project.lights.forEachIndexed { index, light ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, dp(6), 0) }
            row.addView(text("☼", 19f, 0xffffd36b.toInt()), LinearLayout.LayoutParams(dp(30), dp(36)))
            row.addView(text(light.name + " · " + light.kind, 12f, TEXT), LinearLayout.LayoutParams(0, dp(36), 1f))
            row.addView(btn("Editar", { openEditor("Camera") }))
            panel.addView(row)
        }
        section("Armatures", project.rigs.size.toString() + " sistemas")
        project.rigs.forEach { rig ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text("♧", 18f, ACCENT, true), LinearLayout.LayoutParams(dp(30), dp(36)))
            row.addView(text(rig.name + " · " + rig.bones.size + " huesos", 12f, TEXT),
                LinearLayout.LayoutParams(0, dp(36), 1f))
            row.addView(btn("Abrir", { openEditor("Rig") }))
            panel.addView(row)
        }
    }

    private fun objectActions(node: SceneNode) {
        AlertDialog.Builder(this).setTitle(node.name)
            .setItems(arrayOf("Seleccionar", "Renombrar", "Duplicar", "Eliminar", "Añadir física")) { _, choice ->
                when (choice) {
                    0 -> selectedId = node.id
                    1 -> renameNode(node)
                    2 -> duplicateNode(node)
                    3 -> deleteSceneNode(node)
                    4 -> node.physics = node.physics ?: PhysicsBody()
                }
                openEditor("Scene")
            }.show()
    }

    private fun renameProject() {
        val input=EditText(this).apply { setText(project.name); hint="Nombre del proyecto" }
        AlertDialog.Builder(this).setTitle("Renombrar proyecto").setView(input)
            .setNegativeButton("Cancelar",null)
            .setPositiveButton("Guardar") { _, _ ->
                recordUndo()
                project.name=input.text.toString().ifBlank { project.name }
                editorTitle.text=project.name+"  ✎"
                saveAutosave()
                toast("Proyecto renombrado")
            }.show()
    }

    private fun renameNode(node: SceneNode) {
        val input = EditText(this).apply { setText(node.name); hint = "Nombre del objeto" }
        AlertDialog.Builder(this).setTitle("Renombrar objeto").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ -> recordUndo(); node.name = input.text.toString().ifBlank { node.name }; openEditor("Scene") }.show()
    }

    private fun addPanel() {
        section("Añadir a la escena", "Primitivas listas para editar")
        val kinds = listOf(
            listOf("Cubo" to "CUBE", "Esfera" to "SPHERE", "Plano" to "PLANE"),
            listOf("Cilindro" to "CYLINDER", "Cono" to "CONE", "Toro" to "TORUS"),
            listOf("Cápsula" to "CAPSULE")
        )
        kinds.forEach { line ->
            val row = LinearLayout(this)
            line.forEach { pair ->
                row.addView(btn("+ " + pair.first, {
                    addObject(pair.first, pair.second, Vec3(0f, 1f, 0f), true); openEditor("Scene")
                }, true), LinearLayout.LayoutParams(0, dp(42), 1f))
            }
            panel.addView(row)
        }
        val extra = LinearLayout(this)
        extra.addView(btn("+ Cámara", { project.scene.cameras.add(CameraData("Camera " + (project.scene.cameras.size + 1))); openEditor("Camera") }))
        extra.addView(btn("+ Luz", { project.lights.add(EditorLight("Point Light " + (project.lights.size + 1))); openEditor("Camera") }))
        extra.addView(btn("+ Hueso", { addBone(); openEditor("Rig") }))
        panel.addView(extra)
        panel.addView(text("Siguiente: texto 3D, curvas, metaballs y primitivas paramétricas.", 10f, MUTED))
    }

    private fun transformPanel() {
        val node = selectedNode() ?: run { section("Transformación", "Selecciona un objeto"); return }
        section("Transformación", node.name)
        val p = node.transform.position; val r = node.transform.rotationEuler; val s = node.transform.scale
        panel.addView(text("Posición  X %.2f  Y %.2f  Z %.2f".format(p.x,p.y,p.z), 12f))
        axisButtons("Mover") { axis, value -> when(axis) { 0 -> p.x += value; 1 -> p.y += value; else -> p.z += value } }
        panel.addView(text("Rotación  X %.1f°  Y %.1f°  Z %.1f°".format(r.x,r.y,r.z), 12f))
        axisButtons("Rotar") { axis, value -> when(axis) { 0 -> r.x += value*15f; 1 -> r.y += value*15f; else -> r.z += value*15f } }
        panel.addView(text("Escala  X %.2f  Y %.2f  Z %.2f".format(s.x,s.y,s.z), 12f))
        axisButtons("Escalar") { axis, value ->
            val factor = if (value > 0) 1.1f else 0.9f
            when(axis) { 0 -> s.x *= factor; 1 -> s.y *= factor; else -> s.z *= factor }
        }
        panel.addView(btn("Editar valores exactos", { transformDialog(node) }))
        panel.addView(btn(if (meshEditMode) "● Modo edición de malla" else "Modo objeto · activar edición de malla", {
            meshEditMode = !meshEditMode
            if (meshEditMode && node.mesh == null) node.mesh = MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
            selectedVertexIndex = 0
            selectedEdgeIndex = 0
            selectedFaceIndex = 0
            openEditor("Transform")
        }, meshEditMode))
        if (meshEditMode) {
            val mesh = node.mesh ?: MeshFactory.create("CUBE").also { node.mesh = it }
            val selectionRow=LinearLayout(this)
            selectionRow.addView(btn("Vértices", { meshSelectionMode="VERTEX"; openEditor("Transform") },meshSelectionMode=="VERTEX"))
            selectionRow.addView(btn("Aristas", { meshSelectionMode="EDGE"; openEditor("Transform") },meshSelectionMode=="EDGE"))
            selectionRow.addView(btn("Caras", { meshSelectionMode="FACE"; openEditor("Transform") },meshSelectionMode=="FACE"))
            panel.addView(selectionRow)
            if(meshSelectionMode=="VERTEX") {
                selectedVertexIndex = selectedVertexIndex.coerceIn(0, (mesh.positions.size - 1).coerceAtLeast(0))
                val vertex = mesh.positions.getOrNull(selectedVertexIndex)
                if (vertex != null) {
                    panel.addView(text("Vértice " + (selectedVertexIndex + 1) + " / " + mesh.positions.size +
                        "  ·  X %.2f  Y %.2f  Z %.2f".format(vertex.x,vertex.y,vertex.z), 11f, ACCENT, true))
                    val row = LinearLayout(this)
                    row.addView(btn("◀", { selectedVertexIndex = (selectedVertexIndex - 1).coerceAtLeast(0); openEditor("Transform") }))
                    row.addView(btn("▶", { selectedVertexIndex = (selectedVertexIndex + 1).coerceAtMost(mesh.positions.lastIndex); openEditor("Transform") }))
                    row.addView(btn("X−", { recordUndo(); vertex.x -= 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("X+", { recordUndo(); vertex.x += 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Y−", { recordUndo(); vertex.y -= 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Y+", { recordUndo(); vertex.y += 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Z−", { recordUndo(); vertex.z -= 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Z+", { recordUndo(); vertex.z += 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    panel.addView(row)
                    panel.addView(btn("Eliminar vértice seleccionado", {
                        recordUndo()
                        if(MeshEditing.deleteVertex(mesh,selectedVertexIndex)) {
                            selectedVertexIndex=selectedVertexIndex.coerceAtMost(mesh.positions.lastIndex.coerceAtLeast(0))
                            pushSceneToRenderer()
                            toast("Vértice eliminado y caras conectadas retiradas")
                            openEditor("Transform")
                        }
                    }))
                }
            } else if(meshSelectionMode=="EDGE") {
                val edges=MeshEditing.uniqueEdges(mesh)
                if(edges.isNotEmpty()) {
                    selectedEdgeIndex=selectedEdgeIndex.coerceIn(0,edges.lastIndex)
                    val edge=edges[selectedEdgeIndex]
                    val a=mesh.positions[edge.first]
                    val b=mesh.positions[edge.second]
                    panel.addView(text("Arista " + (selectedEdgeIndex+1) + " / " + edges.size,11f,ACCENT,true))
                    panel.addView(text("Vértices " + (edge.first+1) + " y " + (edge.second+1),10f,MUTED))
                    val navigation=LinearLayout(this)
                    navigation.addView(btn("◀ Arista",{selectedEdgeIndex=(selectedEdgeIndex-1).coerceAtLeast(0);openEditor("Transform")}))
                    navigation.addView(btn("Arista ▶",{selectedEdgeIndex=(selectedEdgeIndex+1).coerceAtMost(edges.lastIndex);openEditor("Transform")}))
                    navigation.addView(btn("Fusionar",{
                        recordUndo()
                        if(MeshEditing.mergeEdgeVertices(mesh,selectedEdgeIndex)) {
                            selectedEdgeIndex=0
                            pushSceneToRenderer()
                            toast("Vértices fusionados")
                            openEditor("Transform")
                        }
                    },true))
                    navigation.addView(btn("Dividir", {
                        recordUndo()
                        if (MeshEditing.splitEdge(mesh, selectedEdgeIndex)) {
                            selectedEdgeIndex = 0
                            selectedFaceIndex = 0
                            pushSceneToRenderer()
                            toast("Arista dividida en todas sus caras conectadas")
                            openEditor("Transform")
                        } else {
                            toast("No se pudo dividir la arista seleccionada")
                        }
                    }))
                    panel.addView(navigation)
                    panel.addView(text("Bisel de arista · ancho %.2f".format(meshBevelWidth), 10f, MUTED))
                    panel.addView(SeekBar(this).apply {
                        max = 38
                        progress = ((meshBevelWidth.coerceIn(0.02f, 0.40f) - 0.02f) / 0.38f * 38f).toInt()
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(seek: SeekBar?, value: Int, fromUser: Boolean) {
                                if (fromUser) {
                                    meshBevelWidth = 0.02f + value / 100f
                                }
                            }
                            override fun onStartTrackingTouch(seek: SeekBar?) {}
                            override fun onStopTrackingTouch(seek: SeekBar?) {
                                openEditor("Transform")
                            }
                        })
                    })
                    panel.addView(btn("Aplicar bisel", {
                        recordUndo()
                        if (MeshEditing.bevelEdge(mesh, selectedEdgeIndex, meshBevelWidth)) {
                            selectedEdgeIndex = 0
                            selectedFaceIndex = 0
                            pushSceneToRenderer()
                            saveAutosave()
                            toast("Bisel aplicado a la arista")
                            openEditor("Transform")
                        } else {
                            toast("El bisel necesita una arista interior con dos caras manifold. Prueba otra arista o reduce el ancho.")
                        }
                    }, true))
                    panel.addView(text("El bisel actual trabaja sobre aristas interiores de dos caras triangulares; los bordes abiertos o zonas no manifold no se biselan.", 9f, MUTED))
                    panel.addView(text("Mover ambos extremos de la arista",10f,MUTED))
                    val moveEdge=LinearLayout(this)
                    listOf("X","Y","Z").forEachIndexed { axis,label ->
                        moveEdge.addView(btn(label+"−",{recordUndo();moveEdgeVertices(mesh,edge,-0.1f,axis);pushSceneToRenderer();openEditor("Transform")}))
                        moveEdge.addView(btn(label+"+",{recordUndo();moveEdgeVertices(mesh,edge,0.1f,axis);pushSceneToRenderer();openEditor("Transform")}))
                    }
                    panel.addView(moveEdge)
                }
            } else {
                val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
                val faceCount=indices.size/3
                if(faceCount>0) {
                    selectedFaceIndex=selectedFaceIndex.coerceIn(0,faceCount-1)
                    val start=selectedFaceIndex*3
                    panel.addView(text("Cara " + (selectedFaceIndex+1) + " / " + faceCount,11f,ACCENT,true))
                    panel.addView(text("Índices: " + indices[start] + ", " + indices[start+1] + ", " + indices[start+2],10f,MUTED))
                    val faceRow=LinearLayout(this)
                    faceRow.addView(btn("◀ Cara", { selectedFaceIndex=(selectedFaceIndex-1).coerceAtLeast(0); openEditor("Transform") }))
                    faceRow.addView(btn("Cara ▶", { selectedFaceIndex=(selectedFaceIndex+1).coerceAtMost(faceCount-1); openEditor("Transform") }))
                    faceRow.addView(btn("Extruir", {
                        recordUndo()
                        if(MeshEditing.extrudeTriangle(mesh,selectedFaceIndex,0.25f)) {
                            selectedFaceIndex=faceCount
                            pushSceneToRenderer()
                            toast("Cara extruida")
                            openEditor("Transform")
                        }
                    },true))
                    faceRow.addView(btn("Inset", {
                        recordUndo()
                        if(MeshEditing.insetTriangle(mesh,selectedFaceIndex)) {
                            selectedFaceIndex=faceCount
                            pushSceneToRenderer()
                            toast("Inset aplicado")
                            openEditor("Transform")
                        }
                    }))
                    faceRow.addView(btn("Eliminar", {
                        recordUndo()
                        if(MeshEditing.deleteTriangle(mesh,selectedFaceIndex)) {
                            selectedFaceIndex=(selectedFaceIndex-1).coerceAtLeast(0)
                            pushSceneToRenderer()
                            toast("Cara eliminada")
                            openEditor("Transform")
                        }
                    }))
                    panel.addView(faceRow)
                }
            }
            val topologyRow=LinearLayout(this)
            topologyRow.addView(btn("Subdividir · uniforme", {
                recordUndo()
                if (MeshEditing.subdivide(mesh, 1)) {
                    selectedVertexIndex = 0
                    selectedEdgeIndex = 0
                    selectedFaceIndex = 0
                    pushSceneToRenderer()
                    toast("Subdivisión uniforme aplicada")
                    openEditor("Transform")
                } else {
                    toast("No se pudo subdividir: se alcanzó el límite de geometría o la malla no es válida.")
                }
            }))
            topologyRow.addView(btn("Subdividir · Loop", {
                if (!hasSharedIndexedEdges(mesh)) {
                    toast("La subdivisión Loop requiere una malla indexada con aristas compartidas y menos de 90 000 vértices estimados.")
                } else {
                    recordUndo()
                    if (LoopSubdivision.apply(mesh, 1, 90_000)) {
                        selectedVertexIndex = 0
                        selectedFaceIndex = 0
                        pushSceneToRenderer()
                        toast("Subdivisión Loop aplicada")
                        openEditor("Transform")
                    } else {
                        toast("No se pudo subdividir la malla. Revisa su topología y tamaño.")
                    }
                }
            }))
            topologyRow.addView(btn("Recalcular normales", {
                recordUndo(); MeshEditing.recalculateNormals(mesh); pushSceneToRenderer(); toast("Normales recalculadas")
            }))
            topologyRow.addView(btn("Invertir normales", {
                recordUndo(); MeshEditing.flipNormals(mesh); pushSceneToRenderer(); toast("Normales invertidas")
            }))
            panel.addView(topologyRow)
            panel.addView(text("Modo malla: selección de vértices, aristas y triángulos; mover, fusionar, eliminar, extruir e inset. Aún faltan bevel, cortes de bucle y selección múltiple.",10f,MUTED))
        }
    }

    private fun meshComponentCount(mesh: MeshData): Int = when (meshSelectionMode) {
        "VERTEX" -> mesh.positions.size
        "EDGE" -> MeshEditing.uniqueEdges(mesh).size
        else -> {
            val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
                else mesh.triangleIndices
            indices.size / 3
        }
    }

    private fun selectAllMeshComponents(mesh: MeshData) {
        val count = meshComponentCount(mesh)
        if (count <= 0) {
            toast("No hay componentes que seleccionar.")
            return
        }
        if (count > 10_000) {
            toast("Selección masiva limitada a 10 000 componentes para proteger el rendimiento móvil.")
            return
        }
        meshMultiSelectEnabled = true
        selectedVertexIndices.clear()
        selectedEdgeIndices.clear()
        selectedFaceIndices.clear()
        when (meshSelectionMode) {
            "VERTEX" -> {
                selectedVertexIndices.addAll(mesh.positions.indices.toList())
                selectedVertexIndex = 0
            }
            "EDGE" -> {
                selectedEdgeIndices.addAll(MeshEditing.uniqueEdges(mesh).indices.toList())
                selectedEdgeIndex = 0
            }
            else -> {
                val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
                    else mesh.triangleIndices
                selectedFaceIndices.addAll(0 until indices.size / 3)
                selectedFaceIndex = 0
            }
        }
        meshSelectionOverlayView?.invalidate()
        openEditor("Transform")
    }

    private fun invertMeshComponentSelection(mesh: MeshData) {
        val count = meshComponentCount(mesh)
        if (count > 10_000) {
            toast("Invertir selección está limitado a 10 000 componentes en esta versión.")
            return
        }
        val active = when (meshSelectionMode) {
            "VERTEX" -> selectedVertexIndices
            "EDGE" -> selectedEdgeIndices
            else -> selectedFaceIndices
        }
        val current = if (meshMultiSelectEnabled) active.toSet() else {
            when (meshSelectionMode) {
                "VERTEX" -> setOf(selectedVertexIndex)
                "EDGE" -> setOf(selectedEdgeIndex)
                else -> setOf(selectedFaceIndex)
            }
        }
        val inverse = (0 until count).filterNot { it in current }
        selectedVertexIndices.clear()
        selectedEdgeIndices.clear()
        selectedFaceIndices.clear()
        when (meshSelectionMode) {
            "VERTEX" -> selectedVertexIndices.addAll(inverse)
            "EDGE" -> selectedEdgeIndices.addAll(inverse)
            else -> selectedFaceIndices.addAll(inverse)
        }
        meshMultiSelectEnabled = true
        when (meshSelectionMode) {
            "VERTEX" -> selectedVertexIndex = inverse.firstOrNull() ?: 0
            "EDGE" -> selectedEdgeIndex = inverse.firstOrNull() ?: 0
            else -> selectedFaceIndex = inverse.firstOrNull() ?: 0
        }
        meshSelectionOverlayView?.invalidate()
        openEditor("Transform")
    }

    private fun buildWorkspaceToolRail(target: LinearLayout) {
        target.removeAllViews()
        modeButtons.clear()
        fun addTool(glyph: String, label: String, primary: Boolean = false, action: () -> Unit) {
            val button = compactBtn(glyph, action, primary, 38).apply {
                textSize = 17f
                contentDescription = label
            }
            target.addView(button, LinearLayout.LayoutParams(-1, dp(39)).apply {
                bottomMargin = dp(3)
            })
        }
        addTool("↖", "Seleccionar", true) {
            if (meshEditMode) {
                meshEditMode = false
                clearMeshComponentSelection()
                openEditor("Transform")
            }
        }
        fun addMode(mode: String, glyph: String) {
            val button = compactBtn(glyph, { setTransformTool(mode) }, transformMode == mode, 38).apply {
                textSize = 17f
                contentDescription = modeLabel(mode)
            }
            modeButtons[mode] = button
            target.addView(button, LinearLayout.LayoutParams(-1, dp(39)).apply {
                bottomMargin = dp(3)
            })
        }
        addMode("MOVE", "✥")
        addMode("ROTATE", "⟳")
        addMode("SCALE", "⤢")
        target.addView(View(this), LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        })
        when (activeWorkspaceId) {
            "modeling" -> {
                addTool("1", "Selección de vértices") { setMeshSelectionMode("VERTEX") }
                addTool("2", "Selección de aristas") { setMeshSelectionMode("EDGE") }
                addTool("3", "Selección de caras") { setMeshSelectionMode("FACE") }
                addTool("↥", "Extruir cara") {
                    val node = selectedNode()
                    val mesh = node?.mesh
                    if (mesh == null || !meshEditMode || meshSelectionMode != "FACE") {
                        toast("Activa Edit Mode y selecciona una cara.")
                    } else applyMeshTopologyEdit("Cara extruida.", "No se pudo extruir la cara seleccionada.") {
                        MeshEditing.extrudeTriangle(mesh, selectedFaceIndex, 0.25f)
                    }
                }
                addTool("▱", "Inset de cara") {
                    val mesh = selectedNode()?.mesh
                    if (mesh == null || !meshEditMode || meshSelectionMode != "FACE") {
                        toast("Activa Edit Mode y selecciona una cara.")
                    } else applyMeshTopologyEdit("Inset aplicado.", "No se pudo aplicar Inset.") {
                        MeshEditing.insetTriangle(mesh, selectedFaceIndex)
                    }
                }
                addTool("⌑", "Bisel de arista") {
                    val mesh = selectedNode()?.mesh
                    if (mesh == null || !meshEditMode || meshSelectionMode != "EDGE") {
                        toast("Activa Edit Mode y selecciona una arista.")
                    } else applyMeshTopologyEdit("Bisel aplicado.", "El bisel requiere una arista manifold interior.") {
                        MeshEditing.bevelEdge(mesh, selectedEdgeIndex, meshBevelWidth)
                    }
                }
                addTool("▦", "Subdividir malla") {
                    val mesh = selectedNode()?.mesh
                    if (mesh == null || !meshEditMode) toast("Activa Edit Mode primero.")
                    else applyMeshTopologyEdit("Subdivisión aplicada.", "No se pudo subdividir la malla.") {
                        MeshEditing.subdivide(mesh, 1)
                    }
                }
                addTool("＋", "Añadir objeto") { openEditor("Add") }
                addTool("MOD", "Modificadores") { openEditor("Modifiers") }
            }
            "uv-editing" -> {
                addTool("▧", "Editor UV") { openEditor("UV") }
                addTool("□", "Proyección UV") { openEditor("UV") }
                addTool("⇲", "Empaquetar islas") {
                    val mesh = selectedNode()?.mesh
                    if (mesh == null) toast("Selecciona una malla.")
                    else applyUvOperation("Islas UV empaquetadas.", "No se pudieron empaquetar las islas UV.") {
                        UvEditing.packGrid(mesh, 0.025f)
                    }
                }
                addTool("↻", "Transformar UV") { openEditor("UV") }
            }
            "shading" -> {
                addTool("◉", "Materiales PBR") { openEditor("Materials") }
                addTool("◇", "Shader Editor") { openEditor("Shaders") }
                addTool("▧", "Texturas") { openEditor("Assets") }
                addTool("☼", "Luces y cámara") { openEditor("Camera") }
            }
            "animation" -> {
                addTool("▶", "Reproducir / pausar") { togglePlayback() }
                addTool("◆", "Insertar keyframe") { addKeyframe() }
                addTool("＋", "Crear clip") {
                    recordUndo()
                    project.scene.animations.add(AnimationClip("Animation " + (project.scene.animations.size + 1)))
                    activeAnimationIndex = project.scene.animations.lastIndex
                    openEditor("Animation")
                }
                addTool("⌁", "Timeline") {
                    wideTimelineVisible = true
                    refreshWideDockVisibility()
                    openEditor("Animation")
                }
            }
            "rigging" -> {
                addTool("♙", "Añadir hueso") { addBone(); openEditor("Rig") }
                addTool("♧", "Pintura de pesos") {
                    weightPaintMode = true
                    meshEditMode = false
                    openEditor("Rig")
                }
                addTool("⛓", "Vincular armature") { openEditor("Rig") }
                addTool("▤", "Timeline") { wideTimelineVisible = true; refreshWideDockVisibility() }
            }
            "2d-animation" -> {
                addTool("✎", "Lienzo y capas") { openEditor("2D") }
                addTool("＋", "Nueva capa") {
                    recordUndo()
                    project.layers2D.add(Layer2D("Layer " + (project.layers2D.size + 1)))
                    active2DLayerIndex = project.layers2D.lastIndex
                    saveAutosave()
                    openEditor("2D")
                }
                addTool("▶", "Animación") { openEditor("Animation") }
            }
            else -> {
                addTool("＋", "Añadir objeto") { openEditor("Add") }
                addTool("◇", "Modelado") { switchEditorWorkspace("modeling") }
                addTool("◉", "Materiales") { switchEditorWorkspace("shading") }
                addTool("♙", "Rigging") { switchEditorWorkspace("rigging") }
                addTool("▶", "Animación") { switchEditorWorkspace("animation") }
                addTool("▣", "Cámara y luz") { openEditor("Camera") }
                addTool("⇧", "Exportar") { openEditor("Export") }
            }
        }
        updateModeButtons()
    }

    private fun updateWideTimelineTracks() {
        val list = wideTimelineTrackList ?: return
        list.removeAllViews()
        val clip = activeClip()
        if (clip.tracks.isEmpty()) {
            list.addView(text(
                "Sin pistas · selecciona un objeto y pulsa + KEY para insertar un keyframe",
                9f, MUTED
            ), LinearLayout.LayoutParams(-1, dp(20)))
            return
        }
        clip.tracks.forEach { track ->
            val objectName = project.scene.nodes.firstOrNull { it.id == track.nodeId }?.name ?: "Objeto"
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text(objectName, 9f, TEXT, true),
                LinearLayout.LayoutParams(dp(88), dp(20)))
            val lane = FrameLayout(this).apply { setBackgroundColor(0xff211c30.toInt()) }
            lane.post {
                val duration = clip.duration.coerceAtLeast(0.01f)
                track.keys.forEach { key ->
                    val fraction = (key.time / duration).coerceIn(0f, 1f)
                    lane.addView(text("◆", 8f, ACCENT, true),
                        FrameLayout.LayoutParams(dp(12), dp(18)).apply {
                            leftMargin = (fraction * (lane.width - dp(12)).coerceAtLeast(0)).toInt()
                        })
                }
            }
            row.addView(lane, LinearLayout.LayoutParams(0, dp(18), 1f))
            list.addView(row, LinearLayout.LayoutParams(-1, dp(20)))
        }
    }

    private fun buildWideTimeline() {
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xff0e0c17.toInt())
        }
        wideBottomDock = bottom

        val timeline = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(3), dp(8), dp(2))
            setBackgroundColor(0xff12101d.toInt())
        }
        wideTimelineDock = timeline
        val clip = activeClip()
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("TIMELINE", 9f, TEXT, true),
            LinearLayout.LayoutParams(dp(74), dp(30)))
        wideTimelineLabel = text("%.2f s / %.1f s".format(currentTime, clip.duration), 9f, ACCENT, true)
        header.addView(wideTimelineLabel, LinearLayout.LayoutParams(0, dp(30), 1f))
        header.addView(compactBtn("⏮", {
            currentTime = 0f
            TimelineEvaluator.apply(clip, currentTime, project.scene)
            updateTimelineUi()
            pushSceneToRenderer()
        }), LinearLayout.LayoutParams(dp(32), dp(30)))
        timelinePlayButton = compactBtn(if (playing) "Ⅱ" else "▶", {
            togglePlayback()
        }, true, 32)
        header.addView(timelinePlayButton, LinearLayout.LayoutParams(dp(34), dp(30)).apply { leftMargin = dp(3) })
        header.addView(compactBtn("⏭", {
            currentTime = clip.duration
            TimelineEvaluator.apply(clip, currentTime, project.scene)
            updateTimelineUi()
            pushSceneToRenderer()
        }), LinearLayout.LayoutParams(dp(32), dp(30)).apply { leftMargin = dp(3) })
        header.addView(compactBtn("+ KEY", { addKeyframe() }, false, 44),
            LinearLayout.LayoutParams(dp(48), dp(30)).apply { leftMargin = dp(3) })
        timeline.addView(header)

        wideTimelineSeek = SeekBar(this).apply {
            max = 1000
            progress = ((currentTime / clip.duration.coerceAtLeast(0.01f)) * 1000).toInt()
            minHeight = dp(22)
            setPadding(0, 0, 0, 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) {
                        currentTime = clip.duration * value / 1000f
                        TimelineEvaluator.apply(clip, currentTime, project.scene)
                        updateTimelineUi()
                        pushSceneToRenderer()
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        timeline.addView(wideTimelineSeek, LinearLayout.LayoutParams(-1, dp(24)))
        val ruler = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("0", "25", "50", "75", "100").forEach { mark ->
            ruler.addView(text(mark, 8f, MUTED), LinearLayout.LayoutParams(0, dp(13), 1f))
        }
        timeline.addView(ruler)
        wideTimelineTrackList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        timeline.addView(wideTimelineTrackList, LinearLayout.LayoutParams(-1, 0, 1f))
        updateWideTimelineTracks()
        bottom.addView(timeline, LinearLayout.LayoutParams(0, -1, 1f))

        val consoleDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(4), dp(7), dp(4))
            setBackgroundColor(0xff171422.toInt())
        }
        wideConsoleDock = consoleDock
        val consoleHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        consoleHeader.addView(text("CONSOLA", 9f, TEXT, true),
            LinearLayout.LayoutParams(0, dp(27), 1f))
        consoleHeader.addView(compactBtn("LIMPIAR", {
            consoleLines.clear()
            wideConsoleText?.text = "Consola limpia · los mensajes del editor aparecerán aquí."
        }, false, 46), LinearLayout.LayoutParams(dp(52), dp(27)))
        consoleDock.addView(consoleHeader)
        wideConsoleText = text(
            consoleLines.takeLast(12).joinToString("\n").ifBlank {
                "Consola limpia · los mensajes del editor aparecerán aquí."
            }, 9f, MUTED
        ).apply { gravity = Gravity.TOP; setPadding(dp(2), dp(2), dp(2), dp(2)) }
        val consoleScroll = ScrollView(this).apply { isFillViewport = true }
        consoleScroll.addView(wideConsoleText)
        consoleDock.addView(consoleScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        bottom.addView(consoleDock, LinearLayout.LayoutParams(0, -1, 0.95f))
        root.addView(bottom, LinearLayout.LayoutParams(-1, dp(104)))
    }

    private fun scenePanel() {
        if (meshEditMode || weightPaintMode) {
            meshEditMode = false
            weightPaintMode = false
            clearMeshComponentSelection()
        }
        section("Jerarquía de escena", "Selecciona, renombra, duplica o elimina objetos")
        val history = LinearLayout(this)
        history.addView(btn("↶ Deshacer", { undoProject() }))
        history.addView(btn("↷ Rehacer", { redoProject() }))
        panel.addView(history)
        val actions = LinearLayout(this)
        actions.addView(btn("+ Añadir", { openEditor("Add") }, true))
        actions.addView(btn("Duplicar", { duplicateSelected(); openEditor("Scene") }))
        actions.addView(btn("Eliminar", { deleteSelected() }))
        panel.addView(actions)
        hierarchyOrderedNodes().forEach { node ->
            val depth = hierarchyDepth(node)
            val parentName = node.parentId?.let { parentId ->
                project.scene.nodes.firstOrNull { it.id == parentId }?.name
            }
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6 + depth * 14), dp(2), dp(6), dp(2))
            }
            val prefix = if (depth == 0) "◇  " else "└  "
            val suffix = parentName?.let { "  ·  " + it } ?: ""
            row.addView(text((if (node.id == selectedId) "◆  " else prefix) + node.name + suffix, 12f,
                if (node.id == selectedId) ACCENT else TEXT, node.id == selectedId),
                LinearLayout.LayoutParams(0, dp(38), 1f))
            row.addView(btn("⋯", { objectActions(node) }))
            row.setOnClickListener {
                if (selectedId != node.id) {
                    meshEditMode = false
                    clearMeshComponentSelection()
                }
                selectedId = node.id
                openEditor("Scene")
            }
            row.setBackgroundColor(if (node.id == selectedId) 0xff291c40.toInt() else Color.TRANSPARENT)
            panel.addView(row)
        }
        panel.addView(text("Cámaras: " + project.scene.cameras.size + "  ·  Luces: " + project.lights.size +
            "  ·  Armatures: " + project.rigs.size, 10f, MUTED))
    }

    private fun hierarchyOrderedNodes(): List<SceneNode> {
        val children = project.scene.nodes.groupBy { it.parentId }
        val visited = linkedSetOf<String>()
        val ordered = mutableListOf<SceneNode>()

        fun appendChildren(parentId: String?) {
            children[parentId].orEmpty().forEach { child ->
                if (!visited.add(child.id)) return@forEach
                ordered.add(child)
                appendChildren(child.id)
            }
        }

        appendChildren(null)
        project.scene.nodes.forEach { node ->
            if (visited.add(node.id)) {
                ordered.add(node)
                appendChildren(node.id)
            }
        }
        return ordered
    }

    private fun hierarchyDepth(node: SceneNode): Int {
        var parentId = node.parentId
        var depth = 0
        val visited = mutableSetOf(node.id)
        while (parentId != null && visited.add(parentId)) {
            val parent = project.scene.nodes.firstOrNull { it.id == parentId } ?: break
            depth++
            parentId = parent.parentId
        }
        return depth.coerceAtMost(7)
    }

    private fun canBecomeParent(child: SceneNode, candidate: SceneNode): Boolean {
        var current: SceneNode? = candidate
        val visited = mutableSetOf<String>()
        while (current != null) {
            if (current.id == child.id || !visited.add(current.id)) return false
            current = current.parentId?.let { id ->
                project.scene.nodes.firstOrNull { it.id == id }
            }
        }
        return true
    }

    private fun safeScaleDivisor(value: Float): Float {
        if (kotlin.math.abs(value) >= 0.0001f) return value
        return if (value < 0f) -0.0001f else 0.0001f
    }

    private fun changeNodeParent(node: SceneNode, parentId: String?) {
        if (node.parentId == parentId) return
        if (parentId == node.id) {
            toast("Un objeto no puede ser padre de sí mismo.")
            return
        }
        val parent = parentId?.let { id -> project.scene.nodes.firstOrNull { it.id == id } }
        if (parentId != null && parent == null) {
            toast("No se encontró el nuevo padre.")
            return
        }
        if (parent != null && !canBecomeParent(node, parent)) {
            toast("Esa relación crearía un ciclo en la jerarquía.")
            return
        }

        val worldBefore = worldTransform(node)
        val local = if (parent == null) {
            Transform(
                worldBefore.position.copy(),
                worldBefore.rotationEuler.copy(),
                worldBefore.scale.copy()
            )
        } else {
            val parentWorld = worldTransform(parent)
            val inverse = FloatArray(16)
            if (!Matrix.invertM(inverse, 0, transformMatrix(parentWorld), 0)) {
                toast("No se pudo calcular la transformación del nuevo padre.")
                return
            }
            val position = FloatArray(4)
            Matrix.multiplyMV(position, 0, inverse, 0,
                floatArrayOf(
                    worldBefore.position.x, worldBefore.position.y, worldBefore.position.z, 1f
                ), 0)
            Transform(
                position = Vec3(position[0], position[1], position[2]),
                rotationEuler = Vec3(
                    worldBefore.rotationEuler.x - parentWorld.rotationEuler.x,
                    worldBefore.rotationEuler.y - parentWorld.rotationEuler.y,
                    worldBefore.rotationEuler.z - parentWorld.rotationEuler.z
                ),
                scale = Vec3(
                    worldBefore.scale.x / safeScaleDivisor(parentWorld.scale.x),
                    worldBefore.scale.y / safeScaleDivisor(parentWorld.scale.y),
                    worldBefore.scale.z / safeScaleDivisor(parentWorld.scale.z)
                )
            )
        }

        recordUndo()
        node.parentId = parentId
        node.transform = local
        pushSceneToRenderer()
        saveAutosave()
        toast(if (parent == null) "Objeto devuelto a la raíz." else "Jerarquía actualizada.")
        openEditor("Scene")
    }

    private fun setNodeParent(node: SceneNode) {
        val candidates = project.scene.nodes.filter { it.id != node.id && canBecomeParent(node, it) }
        val labels = mutableListOf("Sin padre · mover a raíz")
        candidates.forEach { candidate ->
            labels.add(
                if (candidate.id == node.parentId) candidate.name + " · actual"
                else candidate.name
            )
        }
        AlertDialog.Builder(this)
            .setTitle("Elegir padre para " + node.name)
            .setItems(labels.toTypedArray()) { _, choice ->
                if (choice == 0) changeNodeParent(node, null)
                else candidates.getOrNull(choice - 1)?.let { changeNodeParent(node, it.id) }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun objectActions(node: SceneNode) {
        AlertDialog.Builder(this).setTitle(node.name)
            .setItems(arrayOf(
                "Seleccionar", "Renombrar", "Duplicar", "Eliminar",
                "Mover a colección", "Establecer padre", "Quitar padre", "Añadir física"
            )) { _, choice ->
                when (choice) {
                    0 -> {
                        if (selectedId != node.id) {
                            meshEditMode = false
                            clearMeshComponentSelection()
                        }
                        selectedId = node.id
                    }
                    1 -> renameNode(node)
                    2 -> duplicateNode(node)
                    3 -> deleteSceneNode(node)
                    4 -> {
                        selectedId = node.id
                        val choices = project.scene.collections
                        if (choices.isEmpty()) createSceneCollection()
                        else AlertDialog.Builder(this).setTitle("Mover " + node.name + " a colección")
                            .setItems(choices.map { it.name }.toTypedArray()) { _, index ->
                                choices.getOrNull(index)?.let { moveNodeToCollection(node, it) }
                            }.show()
                    }
                    5 -> setNodeParent(node)
                    6 -> changeNodeParent(node, null)
                    7 -> {
                        recordUndo()
                        node.physics = node.physics ?: PhysicsBody()
                        saveAutosave()
                    }
                }
                openEditor("Scene")
            }.show()
    }

    private fun renameProject() {
        val input=EditText(this).apply { setText(project.name); hint="Nombre del proyecto" }
        AlertDialog.Builder(this).setTitle("Renombrar proyecto").setView(input)
            .setNegativeButton("Cancelar",null)
            .setPositiveButton("Guardar") { _, _ ->
                recordUndo()
                project.name=input.text.toString().ifBlank { project.name }
                editorTitle.text=project.name+"  ✎"
                saveAutosave()
                toast("Proyecto renombrado")
            }.show()
    }

    private fun renameNode(node: SceneNode) {
        val input = EditText(this).apply { setText(node.name); hint = "Nombre del objeto" }
        AlertDialog.Builder(this).setTitle("Renombrar objeto").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ -> recordUndo(); node.name = input.text.toString().ifBlank { node.name }; openEditor("Scene") }.show()
    }

    private fun addPanel() {
        section("Añadir a la escena", "Primitivas listas para editar")
        val kinds = listOf(
            listOf("Cubo" to "CUBE", "Esfera" to "SPHERE", "Plano" to "PLANE"),
            listOf("Cilindro" to "CYLINDER", "Cono" to "CONE", "Toro" to "TORUS"),
            listOf("Cápsula" to "CAPSULE")
        )
        kinds.forEach { line ->
            val row = LinearLayout(this)
            line.forEach { pair ->
                row.addView(btn("+ " + pair.first, {
                    addObject(pair.first, pair.second, Vec3(0f, 1f, 0f), true); openEditor("Scene")
                }, true), LinearLayout.LayoutParams(0, dp(42), 1f))
            }
            panel.addView(row)
        }
        val extra = LinearLayout(this)
        extra.addView(btn("+ Cámara", { project.scene.cameras.add(CameraData("Camera " + (project.scene.cameras.size + 1))); openEditor("Camera") }))
        extra.addView(btn("+ Luz", { project.lights.add(EditorLight("Point Light " + (project.lights.size + 1))); openEditor("Camera") }))
        extra.addView(btn("+ Hueso", { addBone(); openEditor("Rig") }))
        panel.addView(extra)
        panel.addView(text("Siguiente: texto 3D, curvas, metaballs y primitivas paramétricas.", 10f, MUTED))
    }

    private fun transformPanel() {
        val node = selectedNode() ?: run { section("Transformación", "Selecciona un objeto"); return }
        section("Transformación", node.name)
        if (node.locked) {
            panel.addView(text("Este objeto está bloqueado en el Outliner. Sus transformaciones están protegidas.", 10f, MUTED))
            panel.addView(btn("Desbloquear objeto", { setNodeLocked(node, false) }, true))
            return
        }
        if (!node.visible) {
            panel.addView(text("Este objeto está oculto en la escena.", 10f, MUTED))
            panel.addView(btn("Mostrar objeto", { setNodeVisibility(node, true) }, true))
        }
        val p = node.transform.position; val r = node.transform.rotationEuler; val s = node.transform.scale
        panel.addView(text("Posición  X %.2f  Y %.2f  Z %.2f".format(p.x,p.y,p.z), 12f))
        axisButtons("Mover") { axis, value -> when(axis) { 0 -> p.x += value; 1 -> p.y += value; else -> p.z += value } }
        panel.addView(text("Rotación  X %.1f°  Y %.1f°  Z %.1f°".format(r.x,r.y,r.z), 12f))
        axisButtons("Rotar") { axis, value -> when(axis) { 0 -> r.x += value*15f; 1 -> r.y += value*15f; else -> r.z += value*15f } }
        panel.addView(text("Escala  X %.2f  Y %.2f  Z %.2f".format(s.x,s.y,s.z), 12f))
        axisButtons("Escalar") { axis, value ->
            val factor = if (value > 0) 1.1f else 0.9f
            when(axis) { 0 -> s.x *= factor; 1 -> s.y *= factor; else -> s.z *= factor }
        }
        panel.addView(btn("Editar valores exactos", { transformDialog(node) }))
        panel.addView(btn(if (meshEditMode) "● Modo edición de malla" else "Modo objeto · activar edición de malla", {
            if (!meshEditMode && node.modifiers.any { it.enabled }) {
                toast("Aplica la pila de modificadores antes de editar la malla base.")
            } else {
                meshEditMode = !meshEditMode
                if (meshEditMode && node.mesh == null) node.mesh = MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                selectedVertexIndex = 0
                selectedEdgeIndex = 0
                selectedFaceIndex = 0
                clearMeshComponentSelection()
                openEditor("Transform")
            }
        }, meshEditMode))
        if (meshEditMode) {
            val mesh = node.mesh ?: MeshFactory.create("CUBE").also { node.mesh = it }
            val selectionRow=LinearLayout(this)
            selectionRow.addView(btn("Vértices", {
                meshSelectionMode="VERTEX"; clearMeshComponentSelection(); openEditor("Transform")
            },meshSelectionMode=="VERTEX"))
            selectionRow.addView(btn("Aristas", {
                meshSelectionMode="EDGE"; clearMeshComponentSelection(); openEditor("Transform")
            },meshSelectionMode=="EDGE"))
            selectionRow.addView(btn("Caras", {
                meshSelectionMode="FACE"; clearMeshComponentSelection(); openEditor("Transform")
            },meshSelectionMode=="FACE"))
            panel.addView(selectionRow)

            val multiRow = LinearLayout(this)
            multiRow.addView(btn(
                if (meshMultiSelectEnabled) "● Selección múltiple" else "Selección única",
                {
                    meshMultiSelectEnabled = !meshMultiSelectEnabled
                    selectedVertexIndices.clear()
                    selectedEdgeIndices.clear()
                    selectedFaceIndices.clear()
                    if (meshMultiSelectEnabled) {
                        when (meshSelectionMode) {
                            "VERTEX" -> selectedVertexIndices.add(selectedVertexIndex)
                            "EDGE" -> selectedEdgeIndices.add(selectedEdgeIndex)
                            "FACE" -> selectedFaceIndices.add(selectedFaceIndex)
                        }
                    }
                    meshSelectionOverlayView?.invalidate()
                    openEditor("Transform")
                },
                meshMultiSelectEnabled
            ))
            multiRow.addView(btn("Seleccionar todo", {
                selectAllMeshComponents(mesh)
            }, true))
            multiRow.addView(btn("Invertir", {
                invertMeshComponentSelection(mesh)
            }))
            multiRow.addView(btn("Limpiar", {
                selectedVertexIndices.clear()
                selectedEdgeIndices.clear()
                selectedFaceIndices.clear()
                meshMultiSelectEnabled = false
                meshSelectionOverlayView?.invalidate()
                openEditor("Transform")
            }))
            panel.addView(multiRow)
            val currentSelectionCount = when (meshSelectionMode) {
                "VERTEX" -> selectedVertexIndices.size
                "EDGE" -> selectedEdgeIndices.size
                else -> selectedFaceIndices.size
            }
            panel.addView(text(
                if (meshMultiSelectEnabled) "Componentes seleccionados: " + currentSelectionCount
                else "Modo de selección individual · toca un componente del modelo",
                10f, ACCENT, true
            ))

            if(meshSelectionMode=="VERTEX") {
                selectedVertexIndex = selectedVertexIndex.coerceIn(0, (mesh.positions.size - 1).coerceAtLeast(0))
                val vertex = mesh.positions.getOrNull(selectedVertexIndex)
                if (vertex != null) {
                    panel.addView(text("Vértice " + (selectedVertexIndex + 1) + " / " + mesh.positions.size +
                        "  ·  X %.2f  Y %.2f  Z %.2f".format(vertex.x,vertex.y,vertex.z), 11f, ACCENT, true))
                    val row = LinearLayout(this)
                    row.addView(btn("◀", { selectedVertexIndex = (selectedVertexIndex - 1).coerceAtLeast(0); recordMeshComponentSelection("VERTEX", selectedVertexIndex); openEditor("Transform") }))
                    row.addView(btn("▶", { selectedVertexIndex = (selectedVertexIndex + 1).coerceAtMost(mesh.positions.lastIndex); recordMeshComponentSelection("VERTEX", selectedVertexIndex); openEditor("Transform") }))
                    row.addView(btn("X−", { recordUndo(); vertex.x -= 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("X+", { recordUndo(); vertex.x += 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Y−", { recordUndo(); vertex.y -= 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Y+", { recordUndo(); vertex.y += 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Z−", { recordUndo(); vertex.z -= 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    row.addView(btn("Z+", { recordUndo(); vertex.z += 0.1f; pushSceneToRenderer(); openEditor("Transform") }))
                    panel.addView(row)
                    if (meshMultiSelectEnabled && selectedVertexIndices.isNotEmpty()) {
                        val moveRow = LinearLayout(this)
                        listOf("X−", "X+", "Y−", "Y+", "Z−", "Z+").forEachIndexed { index, label ->
                            moveRow.addView(btn(label, {
                                val axis = index / 2
                                val amount = if (index % 2 == 0) -0.1f else 0.1f
                                recordUndo()
                                selectedVertexIndices.filter { it in mesh.positions.indices }.forEach { vertexIndex ->
                                    val point = mesh.positions[vertexIndex]
                                    when (axis) {
                                        0 -> point.x += amount
                                        1 -> point.y += amount
                                        else -> point.z += amount
                                    }
                                }
                                pushSceneToRenderer()
                                openEditor("Transform")
                            }))
                        }
                        panel.addView(text("Mover todos los vértices seleccionados", 10f, MUTED))
                        panel.addView(moveRow)
                    }
                    panel.addView(btn(
                        if (meshMultiSelectEnabled && selectedVertexIndices.size > 1)
                            "Eliminar " + selectedVertexIndices.size + " vértices seleccionados"
                        else "Eliminar vértice seleccionado",
                        {
                            val targets = if (meshMultiSelectEnabled && selectedVertexIndices.isNotEmpty())
                                selectedVertexIndices.toSet() else setOf(selectedVertexIndex)
                            recordUndo()
                            if (MeshEditing.deleteVertices(mesh, targets)) {
                                clearMeshComponentSelection()
                                selectedVertexIndex = selectedVertexIndex.coerceAtMost(mesh.positions.lastIndex.coerceAtLeast(0))
                                selectedEdgeIndex = 0
                                selectedFaceIndex = 0
                                pushSceneToRenderer()
                                saveAutosave()
                                toast("Vértices seleccionados eliminados")
                                openEditor("Transform")
                            } else toast("No hay vértices válidos para eliminar.")
                        }
                    ))
                }
            } else if(meshSelectionMode=="EDGE") {
                val edges=MeshEditing.uniqueEdges(mesh)
                if(edges.isNotEmpty()) {
                    selectedEdgeIndex=selectedEdgeIndex.coerceIn(0,edges.lastIndex)
                    val edge=edges[selectedEdgeIndex]
                    val a=mesh.positions[edge.first]
                    val b=mesh.positions[edge.second]
                    panel.addView(text("Arista " + (selectedEdgeIndex+1) + " / " + edges.size,11f,ACCENT,true))
                    panel.addView(text("Vértices " + (edge.first+1) + " y " + (edge.second+1),10f,MUTED))
                    val navigation=LinearLayout(this)
                    navigation.addView(btn("◀ Arista",{selectedEdgeIndex=(selectedEdgeIndex-1).coerceAtLeast(0);recordMeshComponentSelection("EDGE", selectedEdgeIndex);openEditor("Transform")}))
                    navigation.addView(btn("Arista ▶",{selectedEdgeIndex=(selectedEdgeIndex+1).coerceAtMost(edges.lastIndex);recordMeshComponentSelection("EDGE", selectedEdgeIndex);openEditor("Transform")}))
                    navigation.addView(btn("Fusionar",{
                        recordUndo()
                        if(MeshEditing.mergeEdgeVertices(mesh,selectedEdgeIndex)) {
                            clearMeshComponentSelection()
                            selectedEdgeIndex=0
                            pushSceneToRenderer()
                            toast("Vértices fusionados")
                            openEditor("Transform")
                        }
                    },true))
                    panel.addView(navigation)
                    val bevelLabel = text("Ancho del bisel  ·  %.2f".format(meshBevelWidth), 10f, MUTED)
                    panel.addView(bevelLabel)
                    panel.addView(SeekBar(this).apply {
                        max = 38
                        progress = ((meshBevelWidth - 0.02f) * 100f).toInt().coerceIn(0, 38)
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(seek: SeekBar?, value: Int, fromUser: Boolean) {
                                meshBevelWidth = 0.02f + value / 100f
                                bevelLabel.text = "Ancho del bisel  ·  %.2f".format(meshBevelWidth)
                            }
                            override fun onStartTrackingTouch(seek: SeekBar?) {}
                            override fun onStopTrackingTouch(seek: SeekBar?) {}
                        })
                    })
                    val splitLabel = text("Posición de división  ·  %.2f".format(meshSplitPosition), 10f, MUTED)
                    panel.addView(splitLabel)
                    panel.addView(SeekBar(this).apply {
                        max = 80
                        progress = ((meshSplitPosition - 0.1f) * 100f).toInt().coerceIn(0, 80)
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(seek: SeekBar?, value: Int, fromUser: Boolean) {
                                meshSplitPosition = 0.1f + value / 100f
                                splitLabel.text = "Posición de división  ·  %.2f".format(meshSplitPosition)
                            }
                            override fun onStartTrackingTouch(seek: SeekBar?) {}
                            override fun onStopTrackingTouch(seek: SeekBar?) {}
                        })
                    })
                    val edgeTools = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                    edgeTools.addView(btn("Biselar arista", {
                        applyMeshTopologyEdit(
                            "Bisel aplicado a la arista.",
                            "El bisel requiere una arista interior compartida por exactamente dos caras con orientación consistente."
                        ) { MeshEditing.bevelEdge(mesh, selectedEdgeIndex, meshBevelWidth) }
                    }, true), LinearLayout.LayoutParams(0, dp(44), 1f))
                    edgeTools.addView(btn("Dividir arista", {
                        applyMeshTopologyEdit(
                            "Arista dividida en la posición elegida.",
                            "No se pudo dividir: selecciona una arista de borde o manifold válida."
                        ) { MeshEditing.splitEdge(mesh, selectedEdgeIndex, meshSplitPosition) }
                    }), LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(7) })
                    panel.addView(edgeTools)
                    if (meshMultiSelectEnabled && selectedEdgeIndices.isNotEmpty()) {
                        panel.addView(btn("Fusionar " + selectedEdgeIndices.size + " aristas seleccionadas", {
                            recordUndo()
                            if (MeshEditing.mergeEdges(mesh, selectedEdgeIndices.toSet())) {
                                clearMeshComponentSelection()
                                selectedEdgeIndex = 0
                                selectedVertexIndex = 0
                                selectedFaceIndex = 0
                                pushSceneToRenderer()
                                saveAutosave()
                                toast("Aristas seleccionadas fusionadas")
                                openEditor("Transform")
                            } else toast("No se pudieron fusionar esas aristas.")
                        }, true))
                    }
                    panel.addView(text("Mover ambos extremos de la arista",10f,MUTED))
                    val moveEdge=LinearLayout(this)
                    listOf("X","Y","Z").forEachIndexed { axis,label ->
                        moveEdge.addView(btn(label+"−",{recordUndo();moveEdgeVertices(mesh,edge,-0.1f,axis);pushSceneToRenderer();openEditor("Transform")}))
                        moveEdge.addView(btn(label+"+",{recordUndo();moveEdgeVertices(mesh,edge,0.1f,axis);pushSceneToRenderer();openEditor("Transform")}))
                    }
                    panel.addView(moveEdge)
                }
            } else {
                val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
                val faceCount=indices.size/3
                if(faceCount>0) {
                    selectedFaceIndex=selectedFaceIndex.coerceIn(0,faceCount-1)
                    val start=selectedFaceIndex*3
                    panel.addView(text("Cara " + (selectedFaceIndex+1) + " / " + faceCount,11f,ACCENT,true))
                    panel.addView(text("Índices: " + indices[start] + ", " + indices[start+1] + ", " + indices[start+2],10f,MUTED))
                    val faceRow=LinearLayout(this)
                    faceRow.addView(btn("◀ Cara", { selectedFaceIndex=(selectedFaceIndex-1).coerceAtLeast(0); recordMeshComponentSelection("FACE", selectedFaceIndex); openEditor("Transform") }))
                    faceRow.addView(btn("Cara ▶", { selectedFaceIndex=(selectedFaceIndex+1).coerceAtMost(faceCount-1); recordMeshComponentSelection("FACE", selectedFaceIndex); openEditor("Transform") }))
                    faceRow.addView(btn("Extruir", {
                        recordUndo()
                        if(MeshEditing.extrudeTriangle(mesh,selectedFaceIndex,0.25f)) {
                            clearMeshComponentSelection()
                            selectedFaceIndex=faceCount
                            pushSceneToRenderer()
                            toast("Cara extruida")
                            openEditor("Transform")
                        }
                    },true))
                    faceRow.addView(btn("Inset", {
                        recordUndo()
                        if(MeshEditing.insetTriangle(mesh,selectedFaceIndex)) {
                            clearMeshComponentSelection()
                            selectedFaceIndex=faceCount
                            pushSceneToRenderer()
                            toast("Inset aplicado")
                            openEditor("Transform")
                        }
                    }))
                    faceRow.addView(btn("Eliminar", {
                        recordUndo()
                        if(MeshEditing.deleteTriangle(mesh,selectedFaceIndex)) {
                            clearMeshComponentSelection()
                            selectedFaceIndex=(selectedFaceIndex-1).coerceAtLeast(0)
                            pushSceneToRenderer()
                            toast("Cara eliminada")
                            openEditor("Transform")
                        }
                    }))
                    panel.addView(faceRow)
                    if (meshMultiSelectEnabled && selectedFaceIndices.isNotEmpty()) {
                        panel.addView(btn("Eliminar " + selectedFaceIndices.size + " caras seleccionadas", {
                            val removedCount = selectedFaceIndices.size
                            recordUndo()
                            if (MeshEditing.deleteTriangles(mesh, selectedFaceIndices.toSet())) {
                                clearMeshComponentSelection()
                                selectedFaceIndex = selectedFaceIndex.coerceAtMost(
                                    (faceCount - removedCount - 1).coerceAtLeast(0)
                                )
                                selectedVertexIndex = 0
                                selectedEdgeIndex = 0
                                pushSceneToRenderer()
                                saveAutosave()
                                toast("Caras seleccionadas eliminadas")
                                openEditor("Transform")
                            } else toast("No hay caras válidas para eliminar.")
                        }, true))
                    }
                }
            }
            val topologyRow=LinearLayout(this)
            topologyRow.addView(btn("Subdividir · uniforme", {
                recordUndo()
                if (MeshEditing.subdivide(mesh, 1)) {
                    clearMeshComponentSelection()
                    selectedVertexIndex = 0
                    selectedEdgeIndex = 0
                    selectedFaceIndex = 0
                    pushSceneToRenderer()
                    toast("Subdivisión uniforme aplicada")
                    openEditor("Transform")
                } else {
                    toast("No se pudo subdividir: se alcanzó el límite de geometría o la malla no es válida.")
                }
            }))
            topologyRow.addView(btn("Subdividir · Loop", {
                if (!hasSharedIndexedEdges(mesh)) {
                    toast("La subdivisión Loop requiere una malla indexada con aristas compartidas y menos de 90 000 vértices estimados.")
                } else {
                    recordUndo()
                    if (LoopSubdivision.apply(mesh, 1, 90_000)) {
                        clearMeshComponentSelection()
                        selectedVertexIndex = 0
                        selectedFaceIndex = 0
                        pushSceneToRenderer()
                        toast("Subdivisión Loop aplicada")
                        openEditor("Transform")
                    } else {
                        toast("No se pudo subdividir la malla. Revisa su topología y tamaño.")
                    }
                }
            }))
            topologyRow.addView(btn("Recalcular normales", {
                recordUndo(); MeshEditing.recalculateNormals(mesh); pushSceneToRenderer(); toast("Normales recalculadas")
            }))
            topologyRow.addView(btn("Invertir normales", {
                recordUndo(); MeshEditing.flipNormals(mesh); pushSceneToRenderer(); toast("Normales invertidas")
            }))
            panel.addView(topologyRow)
            panel.addView(text("Edit Mode · selección individual/múltiple, Vértices/Aristas/Caras, extrusión, inset, bisel, división, fusión, subdivisión y normales. Knife y Loop Cut por anillo siguen pendientes.",10f,MUTED))
        }
    }

    private fun applyMeshTopologyEdit(
        successMessage: String,
        failureMessage: String,
        operation: () -> Boolean
    ) {
        val snapshot = try {
            ProjectCodec.encode(project)
        } catch (error: Exception) {
            toast("No se pudo guardar el estado anterior: " + error.message)
            return
        }
        val changed = try {
            operation()
        } catch (error: Exception) {
            toast("La operación no pudo completarse: " + (error.message ?: "error de geometría"))
            return
        }
        if (!changed) {
            toast(failureMessage)
            return
        }
        undoHistory.addLast(snapshot)
        while (undoHistory.size > 12) undoHistory.removeFirst()
        redoHistory.clear()
        clearMeshComponentSelection()
        selectedVertexIndex = 0
        selectedEdgeIndex = 0
        selectedFaceIndex = 0
        pushSceneToRenderer()
        saveAutosave()
        toast(successMessage)
        openEditor("Transform")
    }

    private fun clearMeshComponentSelection() {
        meshMultiSelectEnabled = false
        selectedVertexIndices.clear()
        selectedEdgeIndices.clear()
        selectedFaceIndices.clear()
        meshSelectionOverlayView?.invalidate()
    }

    private fun recordMeshComponentSelection(mode: String, index: Int) {
        val selection = when (mode) {
            "VERTEX" -> selectedVertexIndices
            "EDGE" -> selectedEdgeIndices
            else -> selectedFaceIndices
        }
        if (meshMultiSelectEnabled) {
            if (!selection.add(index)) selection.remove(index)
        } else {
            selection.clear()
            selection.add(index)
        }
        meshSelectionOverlayView?.invalidate()
    }

    private fun meshSelectionGlyphs(): List<MeshSelectionGlyph> {
        if (!meshEditMode || !::renderer.isInitialized || !::glView.isInitialized) return emptyList()
        val node = selectedNode() ?: return emptyList()
        val mesh = node.mesh ?: return emptyList()
        val width = glView.width.toFloat()
        val height = glView.height.toFloat()
        if (width <= 0f || height <= 0f) return emptyList()

        val matrix = transformMatrix(worldTransform(node))
        fun projectVertex(index: Int): Pair<Float, Float>? {
            val point = mesh.positions.getOrNull(index) ?: return null
            val world = FloatArray(4)
            Matrix.multiplyMV(world, 0, matrix, 0,
                floatArrayOf(point.x, point.y, point.z, 1f), 0)
            val w = world[3]
            if (!w.isFinite() || kotlin.math.abs(w) < 0.00001f) return null
            return renderer.projectPoint(
                Transform(position = Vec3(world[0] / w, world[1] / w, world[2] / w)),
                width, height
            )
        }

        return when (meshSelectionMode) {
            "VERTEX" -> {
                val selected = if (meshMultiSelectEnabled) selectedVertexIndices
                    else setOf(selectedVertexIndex)
                selected.mapNotNull { index ->
                    projectVertex(index)?.let { MeshSelectionGlyph("VERTEX", listOf(it)) }
                }
            }
            "EDGE" -> {
                val edges = MeshEditing.uniqueEdges(mesh)
                val selected = if (meshMultiSelectEnabled) selectedEdgeIndices
                    else setOf(selectedEdgeIndex)
                selected.mapNotNull { index ->
                    val edge = edges.getOrNull(index) ?: return@mapNotNull null
                    val a = projectVertex(edge.first) ?: return@mapNotNull null
                    val b = projectVertex(edge.second) ?: return@mapNotNull null
                    MeshSelectionGlyph("EDGE", listOf(a, b))
                }
            }
            else -> {
                val indices = if (mesh.triangleIndices.isEmpty())
                    mesh.positions.indices.toList() else mesh.triangleIndices
                val faceCount = indices.size / 3
                val selected = if (meshMultiSelectEnabled) selectedFaceIndices
                    else setOf(selectedFaceIndex)
                selected.mapNotNull { face ->
                    if (face !in 0 until faceCount) return@mapNotNull null
                    val offset = face * 3
                    val points = listOf(
                        projectVertex(indices[offset]),
                        projectVertex(indices[offset + 1]),
                        projectVertex(indices[offset + 2])
                    )
                    if (points.any { it == null }) null
                    else MeshSelectionGlyph("FACE", points.filterNotNull())
                }
            }
        }
    }


    private fun hasSharedIndexedEdges(mesh: MeshData, maxVertices: Int = 90_000): Boolean {
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        if (indices.size < 6 || indices.size % 3 != 0) return false
        if (mesh.positions.size.toLong() + indices.size.toLong() > maxVertices) return false
        if (indices.any { it !in mesh.positions.indices }) return false

        val edgeUses = HashMap<Long, Int>()
        fun edgeKey(first: Int, second: Int): Long {
            val low = minOf(first, second)
            val high = maxOf(first, second)
            return (low.toLong() shl 32) or (high.toLong() and 0xffffffffL)
        }
        for (i in indices.indices step 3) {
            val a = indices[i]
            val b = indices[i + 1]
            val c = indices[i + 2]
            if (a == b || b == c || c == a) return false
            for ((first, second) in listOf(a to b, b to c, c to a)) {
                val edge = edgeKey(first, second)
                val uses = (edgeUses[edge] ?: 0) + 1
                if (uses > 2) return false
                edgeUses[edge] = uses
            }
        }
        // Loop's edge rule supports manifold boundaries (one use) and interior
        // edges (two uses), but not non-manifold edges with three or more faces.
        return edgeUses.values.any { it == 2 }
    }

    private fun pickMeshEdgeAt(screenX:Float,screenY:Float,width:Float,height:Float):Int? {
        val node=selectedNode() ?: return null
        val mesh=node.mesh ?: return null
        val edges=MeshEditing.uniqueEdges(mesh)
        if(edges.isEmpty()) return null

        val matrix=transformMatrix(worldTransform(node))
        fun projectVertex(index:Int):Pair<Float,Float>? {
            val vertex=mesh.positions.getOrNull(index) ?: return null
            val clip=FloatArray(4)
            Matrix.multiplyMV(clip,0,matrix,0,floatArrayOf(vertex.x,vertex.y,vertex.z,1f),0)
            val w=clip[3]
            if(!w.isFinite() || kotlin.math.abs(w)<0.00001f) return null
            return renderer.projectPoint(
                Transform(position=Vec3(clip[0]/w,clip[1]/w,clip[2]/w)),
                width,height
            )
        }

        val threshold=(24f*resources.displayMetrics.density).let { it*it }
        var bestIndex:Int?=null
        var bestDistance=Float.POSITIVE_INFINITY
        edges.forEachIndexed { index,edge ->
            val a=projectVertex(edge.first) ?: return@forEachIndexed
            val b=projectVertex(edge.second) ?: return@forEachIndexed
            val dx=b.first-a.first
            val dy=b.second-a.second
            val lengthSquared=dx*dx+dy*dy
            val t=if(lengthSquared>0.0001f)
                (((screenX-a.first)*dx+(screenY-a.second)*dy)/lengthSquared).coerceIn(0f,1f)
            else 0f
            val px=a.first+t*dx
            val py=a.second+t*dy
            val distanceX=screenX-px
            val distanceY=screenY-py
            val distanceSquared=distanceX*distanceX+distanceY*distanceY
            if(distanceSquared<bestDistance && distanceSquared<=threshold) {
                bestDistance=distanceSquared
                bestIndex=index
            }
        }
        return bestIndex
    }

    private fun axisButtons(title: String, update: (Int, Float) -> Unit) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(text(title, 10f, MUTED), LinearLayout.LayoutParams(dp(60), dp(36)))
        listOf("X","Y","Z").forEachIndexed { axis, name ->
            row.addView(btn(name + "−", { update(axis, -1f); pushSceneToRenderer(); openEditor("Transform") }))
            row.addView(btn(name + "+", { update(axis, 1f); pushSceneToRenderer(); openEditor("Transform") }))
        }
        panel.addView(row)
    }

    private fun transformDialog(node: SceneNode) {
        val values = listOf(node.transform.position.x,node.transform.position.y,node.transform.position.z,
            node.transform.rotationEuler.x,node.transform.rotationEuler.y,node.transform.rotationEuler.z,
            node.transform.scale.x,node.transform.scale.y,node.transform.scale.z)
        val names = listOf("Pos X","Pos Y","Pos Z","Rot X","Rot Y","Rot Z","Scale X","Scale Y","Scale Z")
        val fields = mutableListOf<EditText>()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16),0,dp(16),0) }
        values.forEachIndexed { i, value ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text(names[i], 11f, MUTED), LinearLayout.LayoutParams(dp(70), dp(40)))
            val field = EditText(this).apply { setSingleLine(true); inputType = 8194; setText(value.toString()) }
            fields.add(field); row.addView(field, LinearLayout.LayoutParams(0, dp(40), 1f)); box.addView(row)
        }
        AlertDialog.Builder(this).setTitle("Transformación avanzada").setView(box)
            .setNegativeButton("Cancelar", null).setPositiveButton("Aplicar") { _, _ ->
                recordUndo()
                val v = fields.map { it.text.toString().toFloatOrNull() ?: 0f }
                node.transform.position = Vec3(v[0],v[1],v[2])
                node.transform.rotationEuler = Vec3(v[3],v[4],v[5])
                node.transform.scale = Vec3(v[6].coerceAtLeast(0.01f),v[7].coerceAtLeast(0.01f),v[8].coerceAtLeast(0.01f))
                pushSceneToRenderer(); openEditor("Transform")
            }.show()
    }

    private fun uvPanel() {
        val node = selectedNode() ?: run {
            section("Editor UV", "Selecciona un objeto con malla")
            return
        }
        val mesh = node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
            .also { node.mesh = it }
        section("Editor UV · Canal UV0", node.name)
        panel.addView(text(
            "Edita las coordenadas UV o trabaja con islas completas. Las costuras se reconocen donde cambia la continuidad UV.",
            10f, MUTED
        ))
        val hasCompleteUv = mesh.texCoords0.size == mesh.positions.size && mesh.positions.isNotEmpty()
        if (!hasCompleteUv) {
            panel.addView(text("Este objeto aún no tiene un canal UV0 completo. Genera una proyección para comenzar.", 11f, ACCENT, true))
        } else {
            val faceCount = (if (mesh.triangleIndices.isEmpty()) mesh.positions.size else mesh.triangleIndices.size) / 3
            val islands = UvEditing.islands(mesh)
            selectedUvIslandIndex = selectedUvIslandIndex.coerceIn(0, (islands.size - 1).coerceAtLeast(0))
            val selectedIsland = islands.getOrNull(selectedUvIslandIndex)
            selectedUvIndex = selectedUvIndex.coerceIn(0, mesh.texCoords0.lastIndex)
            panel.addView(text(
                "UV0 · " + mesh.texCoords0.size + " puntos · " + faceCount + " caras · " + islands.size + " islas",
                10f, MUTED
            ))

            val modeRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            modeRow.addView(btn("Puntos", {
                uvSelectionMode = "POINT"
                openEditor("UV")
            }, uvSelectionMode == "POINT"), LinearLayout.LayoutParams(0, dp(40), 1f))
            modeRow.addView(btn("Islas", {
                uvSelectionMode = "ISLAND"
                openEditor("UV")
            }, uvSelectionMode == "ISLAND"), LinearLayout.LayoutParams(0, dp(40), 1f))
            panel.addView(modeRow)

            if (uvSelectionMode == "ISLAND") {
                section("Islas UV", "Selecciona una isla para transformarla")
                islands.take(32).forEachIndexed { index, island ->
                    panel.addView(btn(
                        (if (index == selectedUvIslandIndex) "● " else "") +
                            "Isla " + (index + 1) + " · " + island.faceIndices.size + " caras",
                        {
                            selectedUvIslandIndex = index
                            selectedUvIndex = island.vertexIndices.minOrNull() ?: selectedUvIndex
                            openEditor("UV")
                        },
                        index == selectedUvIslandIndex
                    ))
                }
                if (islands.size > 32) {
                    panel.addView(text("Se muestran las primeras 32 islas. El análisis incluye las " + islands.size + ".", 9f, MUTED))
                }
                selectedIsland?.let { island ->
                    panel.addView(text(
                        "Isla " + (selectedUvIslandIndex + 1) + " · " + island.vertexIndices.size +
                            " vértices · " + island.faceIndices.size + " caras",
                        10f, ACCENT, true
                    ))
                    if (island.sharedVertexIndices.isNotEmpty()) {
                        panel.addView(text(
                            "Esta isla comparte " + island.sharedVertexIndices.size +
                                " índices con otras islas. Sus transformaciones individuales están bloqueadas para evitar alterar ambas.",
                            9f, 0xffffc477.toInt()
                        ))
                    } else {
                        panel.addView(text("Arrastra dentro del mapa UV para mover la isla seleccionada.", 9f, MUTED))
                        val transformRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                        transformRow.addView(btn("− Escala", {
                            recordUndo()
                            if (UvEditing.scale(mesh, island, 0.9f)) {
                                pushSceneToRenderer(); saveAutosave(); openEditor("UV")
                            }
                        }), LinearLayout.LayoutParams(0, dp(40), 1f))
                        transformRow.addView(btn("+ Escala", {
                            recordUndo()
                            if (UvEditing.scale(mesh, island, 1.1f)) {
                                pushSceneToRenderer(); saveAutosave(); openEditor("UV")
                            }
                        }), LinearLayout.LayoutParams(0, dp(40), 1f))
                        panel.addView(transformRow)
                        val rotateRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                        rotateRow.addView(btn("−15°", {
                            recordUndo()
                            if (UvEditing.rotate(mesh, island, -15f)) {
                                pushSceneToRenderer(); saveAutosave(); openEditor("UV")
                            }
                        }), LinearLayout.LayoutParams(0, dp(40), 1f))
                        rotateRow.addView(btn("+15°", {
                            recordUndo()
                            if (UvEditing.rotate(mesh, island, 15f)) {
                                pushSceneToRenderer(); saveAutosave(); openEditor("UV")
                            }
                        }), LinearLayout.LayoutParams(0, dp(40), 1f))
                        panel.addView(rotateRow)
                    }
                }
            }

            val map = UvMapEditorView(
                this,
                mesh,
                { selectedUvIndex },
                { recordUndo() },
                { index -> selectedUvIndex = index },
                { pushSceneToRenderer() },
                {
                    pushSceneToRenderer()
                    saveAutosave()
                    openEditor("UV")
                },
                { uvSelectionMode },
                { islands.getOrNull(selectedUvIslandIndex) },
                { deltaU, deltaV ->
                    islands.getOrNull(selectedUvIslandIndex)?.let { island ->
                        if (island.sharedVertexIndices.isEmpty()) {
                            val points = island.vertexIndices.mapNotNull { mesh.texCoords0.getOrNull(it) }
                            if (points.isNotEmpty()) {
                                val minU = points.minOf { it.x }
                                val maxU = points.maxOf { it.x }
                                val minV = points.minOf { it.y }
                                val maxV = points.maxOf { it.y }
                                val safeU = deltaU.coerceIn(-minU, 1f - maxU)
                                val safeV = deltaV.coerceIn(-minV, 1f - maxV)
                                if (UvEditing.translate(mesh, island, safeU, safeV)) pushSceneToRenderer()
                            }
                        }
                    }
                }
            )
            panel.addView(map, LinearLayout.LayoutParams(-1, dp(260)))
            if (uvSelectionMode == "ISLAND") {
                panel.addView(btn("Empaquetar islas en cuadrícula", {
                    recordUndo()
                    if (UvEditing.packGrid(mesh, 0.025f)) {
                        selectedUvIslandIndex = 0
                        pushSceneToRenderer()
                        saveAutosave()
                        openEditor("UV")
                        toast("Islas empaquetadas en celdas UV")
                    } else {
                        toast("No se pudieron empaquetar las islas. Comprueba que no compartan índices de vértices.")
                    }
                }, true))
                panel.addView(text("El empaquetado actual usa una cuadrícula uniforme; no optimiza rotación ni densidad de texeles como Blender.", 9f, MUTED))
            }
        }

        section("Proyección", "Genera UV0 desde los ejes del modelo")
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("XY", "XZ", "YZ").forEachIndexed { index, label ->
            row.addView(btn(label, {
                val axes = when (index) {
                    1 -> 0 to 2
                    2 -> 1 to 2
                    else -> 0 to 1
                }
                recordUndo()
                generatePlanarUv(mesh, axes.first, axes.second)
                selectedUvIndex = 0
                uvSelectionMode = "POINT"
                pushSceneToRenderer()
                saveAutosave()
                openEditor("UV")
                toast("Proyección UV " + label + " generada")
            }), LinearLayout.LayoutParams(0, dp(42), 1f))
        }
        panel.addView(row)
        panel.addView(btn("Proyección cúbica", {
            recordUndo()
            if (UvEditing.generateBoxProjection(mesh) && UvEditing.packGrid(mesh, 0.025f)) {
                selectedUvIndex = 0
                selectedUvIslandIndex = 0
                uvSelectionMode = "ISLAND"
                pushSceneToRenderer()
                saveAutosave()
                openEditor("UV")
            } else {
                toast("No se pudo generar la proyección cúbica para esta malla.")
            }
        }))
        panel.addView(btn("Ajustar UV al espacio 0–1", {
            if (mesh.texCoords0.size != mesh.positions.size || mesh.texCoords0.isEmpty()) {
                toast("Genera primero una proyección UV.")
            } else {
                recordUndo()
                fitUvToTile(mesh)
                pushSceneToRenderer()
                saveAutosave()
                openEditor("UV")
            }
        }))
    }

    private fun generatePlanarUv(mesh: MeshData, uAxis: Int, vAxis: Int) {
        if (mesh.positions.isEmpty()) return
        fun component(point: Vec3, axis: Int): Float = when (axis) {
            0 -> point.x
            2 -> point.z
            else -> point.y
        }
        val minU = mesh.positions.minOf { component(it, uAxis) }
        val maxU = mesh.positions.maxOf { component(it, uAxis) }
        val minV = mesh.positions.minOf { component(it, vAxis) }
        val maxV = mesh.positions.maxOf { component(it, vAxis) }
        val rangeU = (maxU - minU).coerceAtLeast(0.00001f)
        val rangeV = (maxV - minV).coerceAtLeast(0.00001f)
        mesh.texCoords0.clear()
        mesh.positions.forEach { point ->
            mesh.texCoords0.add(Vec2(
                0.02f + ((component(point, uAxis) - minU) / rangeU) * 0.96f,
                0.02f + ((component(point, vAxis) - minV) / rangeV) * 0.96f
            ))
        }
    }

    private fun fitUvToTile(mesh: MeshData) {
        if (mesh.texCoords0.isEmpty()) return
        val minU = mesh.texCoords0.minOf { it.x }
        val maxU = mesh.texCoords0.maxOf { it.x }
        val minV = mesh.texCoords0.minOf { it.y }
        val maxV = mesh.texCoords0.maxOf { it.y }
        val rangeU = (maxU - minU).coerceAtLeast(0.00001f)
        val rangeV = (maxV - minV).coerceAtLeast(0.00001f)
        val factor = minOf(0.96f / rangeU, 0.96f / rangeV)
        val centerU = (minU + maxU) * 0.5f
        val centerV = (minV + maxV) * 0.5f
        mesh.texCoords0.forEach { uv ->
            uv.x = 0.5f + (uv.x - centerU) * factor
            uv.y = 0.5f + (uv.y - centerV) * factor
        }
    }

    private fun materialsPanel() {
        val node = selectedNode() ?: run { section("Materiales", "Selecciona un objeto"); return }
        section("Materiales y texturas", node.name)
        panel.addView(text("Color base", 11f, MUTED))
        val colors = listOf(0xffdbe5ef.toInt(),0xff55c7ed.toInt(),0xffffa45b.toInt(),0xff9b82ef.toInt(),
            0xff62d6a1.toInt(),0xffe76f8a.toInt(),0xfff0d36a.toInt(),0xff596a7c.toInt())
        val swatches = LinearLayout(this)
        colors.forEach { color ->
            val b = btn("●", {
                recordUndo()
                node.material.baseColor = Vec3(Color.red(color)/255f,Color.green(color)/255f,Color.blue(color)/255f)
                pushSceneToRenderer()
            })
            b.setTextColor(color); swatches.addView(b, LinearLayout.LayoutParams(0,dp(40),1f))
        }
        panel.addView(swatches)
        panel.addView(text("Rugosidad  %.2f".format(node.material.roughness), 11f, MUTED))
        panel.addView(SeekBar(this).apply {
            max=100; progress=(node.material.roughness*100).toInt()
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { node.material.roughness=v/100f }
                override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                override fun onStopTrackingTouch(s:SeekBar?) { pushSceneToRenderer() }
            })
        })
        panel.addView(text("Metallicidad  %.2f".format(node.material.metallic), 11f, MUTED))
        panel.addView(SeekBar(this).apply {
            max=100; progress=(node.material.metallic*100).toInt()
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { node.material.metallic=v/100f }
                override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                override fun onStopTrackingTouch(s:SeekBar?) { pushSceneToRenderer() }
            })
        })
        panel.addView(text("Opacidad  %.2f".format(node.material.baseColorAlpha),11f,MUTED))
        panel.addView(SeekBar(this).apply {
            max=100; progress=(node.material.baseColorAlpha*100).toInt()
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { node.material.baseColorAlpha=v/100f }
                override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                override fun onStopTrackingTouch(s:SeekBar?) { pushSceneToRenderer() }
            })
        })
        panel.addView(btn("Modo alpha: " + node.material.alphaMode, {
            recordUndo()
            node.material.alphaMode=when(node.material.alphaMode) { "OPAQUE" -> "BLEND"; "BLEND" -> "MASK"; else -> "OPAQUE" }
            openEditor("Materials")
        }))
        val textureButtons=LinearLayout(this)
        listOf("BASE_COLOR" to "Albedo","NORMAL" to "Normal","METALLIC_ROUGHNESS" to "Metal/Rough",
            "OCCLUSION" to "AO","EMISSIVE" to "Emisión").forEach { slot ->
            textureButtons.addView(btn("+ " + slot.second, { openTexturePicker(slot.first) }),
                LinearLayout.LayoutParams(0,dp(40),1f))
        }
        panel.addView(textureButtons)
        val status=buildList {
            if(node.material.baseColorTextureUri!=null || project.textureUris[node.id]!=null) add("Albedo")
            if(node.material.normalTextureUri!=null) add("Normal")
            if(node.material.metallicRoughnessTextureUri!=null) add("Metal/Rough")
            if(node.material.occlusionTextureUri!=null) add("AO")
            if(node.material.emissiveTextureUri!=null) add("Emisión")
        }.joinToString(" · ")
        panel.addView(text(if(status.isBlank()) "Sin mapas de textura asignados." else "Mapas: " + status,10f,MUTED))
    }

    private fun modifierLabel(type: String): String = when (type) {
        "SUBDIVISION" -> "Subdivisión uniforme"
        "LOOP_SUBDIVISION" -> "Subdivisión Loop"
        "SMOOTH" -> "Suavizado Laplaciano"
        "MIRROR" -> "Espejo"
        else -> type
    }

    private fun modifiersPanel() {
        val node = selectedNode() ?: run { section("Modificadores", "Selecciona un objeto"); return }
        val baseMesh = node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
        section("Pila de modificadores", node.name)
        panel.addView(text("La pila se evalúa sobre una copia. La malla original se conserva hasta que pulses Aplicar pila.", 10f, MUTED))

        fun addModifier(type: String, name: String, strength: Float = 0.35f) {
            if (node.modifiers.size >= 12) { toast("La pila admite hasta 12 modificadores."); return }
            recordUndo()
            val count = node.modifiers.count { it.type == type } + 1
            node.modifiers.add(MeshModifier(type, name + " " + count, true, 1, strength))
            modifierPreviewCache.remove(node.id)
            pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
        }

        val row1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row1.addView(btn("+ Subdivisión", { addModifier("SUBDIVISION", "Subdivisión") }, true),
            LinearLayout.LayoutParams(0, dp(42), 1f))
        row1.addView(btn("+ Loop", { addModifier("LOOP_SUBDIVISION", "Loop") }),
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
        panel.addView(row1)
        val row2 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row2.addView(btn("+ Suavizado", { addModifier("SMOOTH", "Suavizado", 0.25f) }),
            LinearLayout.LayoutParams(0, dp(42), 1f))
        row2.addView(btn("+ Espejo", { addModifier("MIRROR", "Espejo") }),
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(6) })
        panel.addView(row2)

        val preview = meshWithModifierPreview(node, baseMesh)
        panel.addView(text(
            when {
                node.modifiers.none { it.enabled } -> "Vista previa desactivada · malla base"
                preview.second -> "Vista previa activa · " + preview.first.positions.size + " vértices"
                else -> "No se pudo evaluar la pila · revisa la topología o el límite de geometría"
            },
            10f,
            if (node.modifiers.none { it.enabled } || preview.second) ACCENT else 0xffffbb78.toInt(),
            true
        ))
        if (node.modifiers.isEmpty()) {
            panel.addView(text("Añade subdivisión, suavizado o espejo. Puedes cambiar el orden y los parámetros sin alterar la geometría fuente.", 10f, MUTED))
            return
        }

        node.modifiers.toList().forEachIndexed { index, modifier ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(7), dp(9), dp(7))
                setBackgroundColor(if (modifier.enabled) SURFACE_2 else SURFACE)
            }
            val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            heading.addView(text((index + 1).toString() + ". " + modifier.name, 11f, if (modifier.enabled) TEXT else MUTED, true),
                LinearLayout.LayoutParams(0, dp(34), 1f))
            heading.addView(btn(if (modifier.enabled) "ON" else "OFF", {
                recordUndo(); modifier.enabled = !modifier.enabled
                modifierPreviewCache.remove(node.id)
                pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
            }, modifier.enabled))
            heading.addView(btn("↑", {
                if (index > 0) {
                    recordUndo()
                    val item = node.modifiers.removeAt(index)
                    node.modifiers.add(index - 1, item)
                    modifierPreviewCache.remove(node.id)
                    pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                }
            }, index > 0))
            heading.addView(btn("↓", {
                if (index < node.modifiers.lastIndex) {
                    recordUndo()
                    val item = node.modifiers.removeAt(index)
                    node.modifiers.add(index + 1, item)
                    modifierPreviewCache.remove(node.id)
                    pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                }
            }, index < node.modifiers.lastIndex))
            heading.addView(btn("×", {
                recordUndo(); node.modifiers.removeAt(index)
                modifierPreviewCache.remove(node.id)
                pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
            }))
            card.addView(heading)
            card.addView(text(modifierLabel(modifier.type), 9f, ACCENT, true))

            if (modifier.type == "MIRROR") {
                val mirrorRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                mirrorRow.addView(btn("Eje " + modifier.axis, {
                    recordUndo()
                    modifier.axis = when (modifier.axis) { "X" -> "Y"; "Y" -> "Z"; else -> "X" }
                    modifierPreviewCache.remove(node.id)
                    pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                }), LinearLayout.LayoutParams(0, dp(38), 1f))
                mirrorRow.addView(btn(if (modifier.mergeCenter) "Soldar centro: ON" else "Soldar centro: OFF", {
                    recordUndo(); modifier.mergeCenter = !modifier.mergeCenter
                    modifierPreviewCache.remove(node.id)
                    pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                }, modifier.mergeCenter), LinearLayout.LayoutParams(0, dp(38), 1f))
                card.addView(mirrorRow)
            } else {
                val iterations = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                iterations.addView(btn("− Nivel", {
                    recordUndo(); modifier.iterations = (modifier.iterations - 1).coerceAtLeast(1)
                    modifierPreviewCache.remove(node.id)
                    pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                }))
                iterations.addView(text("Nivel " + modifier.iterations, 10f, TEXT).apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(0, dp(38), 1f))
                iterations.addView(btn("+ Nivel", {
                    recordUndo(); modifier.iterations = (modifier.iterations + 1).coerceAtMost(2)
                    modifierPreviewCache.remove(node.id)
                    pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                }))
                card.addView(iterations)
            }
            if (modifier.type == "SMOOTH") {
                card.addView(text("Fuerza %.2f".format(modifier.strength), 9f, MUTED))
                card.addView(SeekBar(this).apply {
                    max = 100
                    progress = (modifier.strength * 100f).toInt().coerceIn(1, 100)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seek: SeekBar?, value: Int, fromUser: Boolean) {
                            if (fromUser) {
                                modifier.strength = (value / 100f).coerceIn(0.01f, 1f)
                                modifierPreviewCache.remove(node.id)
                                pushSceneToRenderer()
                            }
                        }
                        override fun onStartTrackingTouch(seek: SeekBar?) { recordUndo() }
                        override fun onStopTrackingTouch(seek: SeekBar?) { saveAutosave(); openEditor("Modifiers") }
                    })
                })
            }
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        }

        panel.addView(btn("Aplicar pila a la malla", {
            val evaluated = MeshModifierStack.evaluate(baseMesh, node.modifiers)
            if (evaluated == null) toast("No se pudo aplicar la pila. Revisa los límites de geometría y la topología.")
            else {
                recordUndo()
                node.mesh = evaluated
                node.modifiers.clear()
                modifierPreviewCache.remove(node.id)
                pushSceneToRenderer(); saveAutosave(); openEditor("Modifiers")
                toast("Modificadores aplicados a la geometría")
            }
        }, true))
    }

    private fun modifierInputSignature(node: SceneNode, mesh: MeshData): Long {
        var hash = 1469598103934665603L
        fun add(value: Long) { hash = (hash xor value) * 1099511628211L }
        add(mesh.positions.hashCode().toLong())
        add(mesh.triangleIndices.hashCode().toLong())
        add(mesh.texCoords0.hashCode().toLong())
        add(mesh.normals.hashCode().toLong())
        add(mesh.tangents0.hashCode().toLong())
        add(mesh.joints0.hashCode().toLong())
        add(mesh.weights0.hashCode().toLong())
        node.modifiers.forEach { modifier ->
            add(modifier.type.hashCode().toLong())
            add(if (modifier.enabled) 1L else 0L)
            add(modifier.iterations.toLong())
            add(modifier.strength.toBits().toLong())
            add(modifier.axis.hashCode().toLong())
            add(if (modifier.mergeCenter) 1L else 0L)
        }
        return hash
    }

    private fun meshWithModifierPreview(node: SceneNode, baseMesh: MeshData): Pair<MeshData, Boolean> {
        if (node.modifiers.none { it.enabled }) {
            modifierPreviewCache.remove(node.id)
            return baseMesh to true
        }
        val signature = modifierInputSignature(node, baseMesh)
        val cached = modifierPreviewCache[node.id]
        val result = if (cached != null && cached.signature == signature) cached.evaluatedMesh
        else MeshModifierStack.evaluate(baseMesh, node.modifiers).also { evaluated ->
            modifierPreviewCache[node.id] = ModifierPreviewCacheEntry(signature, evaluated)
        }
        return (result ?: baseMesh) to (result != null)
    }

    private fun animationPanel() {
        val node = selectedNode()
        val clip = activeClip()
        section("Animación", "Dope Sheet · pistas y fotogramas clave")
        val controls = LinearLayout(this)
        controls.addView(btn(if (playing) "Ⅱ" else "▶", { togglePlayback() }, true))
        controls.addView(btn("◆ Key", { addKeyframe() }))
        controls.addView(btn("Duración", { editClipDuration(clip) }))
        controls.addView(btn("+5 s", { extendClipDuration(clip, 5f) }))
        controls.addView(btn("+ Clip", {
            recordUndo()
            project.scene.animations.add(AnimationClip("Animation " + (project.scene.animations.size + 1)))
            currentTime = 0f
            openEditor("Animation")
        }))
        panel.addView(controls)
        timelineLabel = text("Tiempo %.2f s / %.1f s".format(currentTime,clip.duration), 11f, ACCENT, true)
        panel.addView(timelineLabel)
        timelineSeek = SeekBar(this).apply {
            max=1000; progress=((currentTime/clip.duration.coerceAtLeast(0.01f))*1000).toInt()
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar?,v:Int,user:Boolean) {
                    if (user) {
                        currentTime=clip.duration*v/1000f
                        TimelineEvaluator.apply(clip,currentTime,project.scene)
                        updateTimelineUi(); pushSceneToRenderer()
                    }
                }
                override fun onStartTrackingTouch(s:SeekBar?) {}
                override fun onStopTrackingTouch(s:SeekBar?) {}
            })
        }
        panel.addView(timelineSeek)
        panel.addView(text("Clip: " + clip.name + "  ·  " + clip.tracks.size + " pistas  ·  " +
            clip.tracks.sumOf { it.keys.size } + " keyframes",10f,MUTED))
        if (node != null) panel.addView(text("Objeto activo: " + node.name,10f,MUTED))
        val graphTrack = node?.let { activeNode -> clip.tracks.firstOrNull { it.nodeId == activeNode.id } }
            ?: clip.tracks.firstOrNull()
        section("Graph Editor", "Canales de transformación · arrastra los puntos para cambiar tiempo y valor")
        if (graphTrack != null && graphTrack.keys.isNotEmpty()) {
            val propertyControls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            listOf("Posición", "Rotación", "Escala").forEachIndexed { index, label ->
                propertyControls.addView(btn(label, {
                    graphProperty = index
                    openEditor("Animation")
                }, graphProperty == index), LinearLayout.LayoutParams(0, dp(38), 1f))
            }
            panel.addView(propertyControls)
            val axisControls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            listOf("X", "Y", "Z").forEachIndexed { index, label ->
                axisControls.addView(btn(label, {
                    graphAxis = index
                    openEditor("Animation")
                }, graphAxis == index), LinearLayout.LayoutParams(0, dp(36), 1f))
            }
            panel.addView(axisControls)
            val curveEditor = AnimationCurveEditorView(this, clip, graphTrack, graphProperty, graphAxis) { event ->
                when (event) {
                    "start" -> recordUndo()
                    "end" -> {
                        TimelineEvaluator.apply(clip, currentTime, project.scene)
                        updateTimelineUi()
                        pushSceneToRenderer()
                        saveAutosave()
                    }
                }
            }
            panel.addView(curveEditor, LinearLayout.LayoutParams(-1, dp(214)))
        } else {
            panel.addView(text("Crea un keyframe en el objeto seleccionado para empezar a editar su curva.", 10f, MUTED))
        }
        clip.tracks.forEach { track ->
            val target = project.scene.nodes.firstOrNull { it.id == track.nodeId } ?: return@forEach
            section(target.name, "Transformación · " + track.keys.size + " claves")
            track.keys.sortedBy { it.time }.forEach { key ->
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(text("◆  %.2f s".format(key.time),11f,ACCENT,true),
                    LinearLayout.LayoutParams(0, dp(36), 1f))
                row.addView(btn("Ir", {
                    currentTime=key.time
                    TimelineEvaluator.apply(clip,currentTime,project.scene)
                    updateTimelineUi(); pushSceneToRenderer()
                }))
                row.addView(btn(when(key.interpolation) { "LINEAR" -> "Lin"; "BEZIER" -> "Béz"; else -> "Const" }, {
                    recordUndo()
                    key.interpolation = when (key.interpolation) {
                        "LINEAR" -> "BEZIER"
                        "BEZIER" -> "CONSTANT"
                        else -> "LINEAR"
                    }
                    openEditor("Animation")
                }))
                row.addView(btn("−", { moveKeyframe(track,key,-0.1f,clip) }))
                row.addView(btn("+", { moveKeyframe(track,key,0.1f,clip) }))
                row.addView(btn("×", { deleteKeyframe(track,key) }))
                panel.addView(row)
            }
        }
        panel.addView(text("El Graph Editor permite editar posición, rotación y escala en X/Y/Z. Los tiradores Bézier independientes y la selección por rango aún están pendientes.",10f,MUTED))
    }

    private fun extendClipDuration(clip: AnimationClip, seconds: Float) {
        recordUndo()
        clip.duration = (clip.duration + seconds).coerceAtMost(86400f)
        updateTimelineUi()
        openEditor("Animation")
        toast("Duración ampliada a %.1f s".format(clip.duration))
    }

    private fun editClipDuration(clip: AnimationClip) {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(clip.duration.toString())
            hint = "Duración en segundos"
        }
        AlertDialog.Builder(this).setTitle("Duración del clip").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aplicar") { _, _ ->
                val duration = input.text.toString().toFloatOrNull()
                if (duration == null || duration <= 0f) toast("Introduce una duración mayor que cero")
                else {
                    recordUndo()
                    clip.duration = duration.coerceAtMost(86400f)
                    currentTime = currentTime.coerceAtMost(clip.duration)
                    updateTimelineUi()
                    openEditor("Animation")
                }
            }.show()
    }

    private fun moveKeyframe(track: AnimationTrack, key: TransformKeyframe, delta: Float, clip: AnimationClip) {
        val nextTime = (key.time + delta).coerceIn(0f, clip.duration)
        if (track.keys.any { it !== key && kotlin.math.abs(it.time - nextTime) < 0.001f }) {
            toast("Ya existe un keyframe en ese tiempo")
            return
        }
        recordUndo()
        val index = track.keys.indexOf(key)
        if (index >= 0) track.keys[index] = key.copy(time = nextTime)
        track.keys.sortBy { it.time }
        openEditor("Animation")
    }

    private fun deleteKeyframe(track: AnimationTrack, key: TransformKeyframe) {
        recordUndo()
        track.keys.remove(key)
        if (track.keys.isEmpty()) activeClip().tracks.remove(track)
        openEditor("Animation")
    }

    private fun physicsPanel() {
        val node = selectedNode() ?: run { section("Físicas", "Selecciona un objeto"); return }
        section("Físicas", "Gravedad, masa y respuesta básica al suelo")
        val body = node.physics
        panel.addView(btn(if (body == null) "Activar cuerpo físico" else "Desactivar cuerpo físico", {
            recordUndo()
            node.physics = if (node.physics == null) PhysicsBody() else null; openEditor("Physics")
        }, true))
        if (body != null) {
            panel.addView(text("Masa: %.2f kg".format(body.mass),11f,MUTED))
            panel.addView(SeekBar(this).apply {
                max=100; progress=(body.mass.coerceIn(0.1f,10f)*10).toInt()
                setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { body.mass=max(0.1f,v/10f) }
                    override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s:SeekBar?) {}
                })
            })
            panel.addView(text("Radio de colisión: %.2f".format(body.colliderRadius),11f,MUTED))
            panel.addView(SeekBar(this).apply {
                max=200; progress=(body.colliderRadius.coerceIn(0.05f,10f)*20).toInt()
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { body.colliderRadius=max(0.05f,v/20f) }
                    override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s:SeekBar?) {}
                })
            })
            panel.addView(text("Rebote: %.2f".format(body.restitution),11f,MUTED))
            panel.addView(SeekBar(this).apply {
                max=100; progress=(body.restitution*100).toInt()
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { body.restitution=v/100f }
                    override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s:SeekBar?) {}
                })
            })
            panel.addView(text("Fricción: %.2f".format(body.friction),11f,MUTED))
            panel.addView(SeekBar(this).apply {
                max=100; progress=(body.friction*100).toInt()
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { body.friction=v/100f }
                    override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s:SeekBar?) {}
                })
            })
            panel.addView(btn("Colisionador: " + body.collisionShape, {
                recordUndo()
                body.collisionShape=if(body.collisionShape=="SPHERE") "BOX" else "SPHERE"
                toast("La simulación de contacto usa esferas; BOX se conserva como configuración de proyecto.")
                openEditor("Physics")
            }))
            panel.addView(btn(if (body.useGravity) "Gravedad: Activada" else "Gravedad: Desactivada", { recordUndo(); body.useGravity=!body.useGravity; openEditor("Physics") }))
            panel.addView(btn(if (body.isStatic) "Cuerpo estático" else "Cuerpo dinámico", { recordUndo(); body.isStatic=!body.isStatic; openEditor("Physics") }))
            panel.addView(btn(if (simulating) "Ⅱ Detener simulación" else "▶ Simular escena", { togglePhysics() }, true))
            panel.addView(btn("Reiniciar posición", { recordUndo(); node.transform.position=Vec3(0f,2f,0f); body.velocity=Vec3(); pushSceneToRenderer() }))
        }
        panel.addView(text("Simulación con gravedad, contactos esfera-esfera, suelo, masa, restitución y fricción. El colisionador BOX se guarda pero aún usa contacto esférico aproximado.",10f,MUTED))
    }

    private fun rigPanel() {
        section("Rigging y esqueletos", "Jerarquía de huesos, vinculación y pesos por vértice")
        val actions=LinearLayout(this)
        actions.addView(btn("+ Crear armature", {
            recordUndo()
            project.rigs.add(EditorRig("Armature " + (project.rigs.size+1)))
            addBone(recordHistory=false)
            openEditor("Rig")
        }, true))
        actions.addView(btn("+ Añadir hueso", { addBone(); openEditor("Rig") }))
        panel.addView(actions)
        panel.addView(btn(if(weightPaintMode) "● Pintura de pesos activa · toca vértices" else "Activar pintura de pesos", {
            weightPaintMode=!weightPaintMode
            meshEditMode=false
            toast(if(weightPaintMode) "Toca un vértice del modelo para editar su influencia" else "Pintura de pesos desactivada")
            openEditor("Rig")
        },weightPaintMode))
        project.rigs.forEach { rig ->
            panel.addView(text(rig.name + "  ·  " + rig.bones.size + " huesos",13f,ACCENT,true))
            rig.bones.forEachIndexed { index,bone ->
                val boneRow=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
                boneRow.addView(text("  " + (index+1) + ". " + bone.name + "  ·  padre " + bone.parentIndex,11f,TEXT),
                    LinearLayout.LayoutParams(0,dp(38),1f))
                boneRow.addView(btn("Editar", {
                    val proxy=bone.proxyNodeId?.let { id -> project.scene.nodes.firstOrNull { it.id==id } }
                    if (proxy!=null) {
                        selectedId=proxy.id
                        openEditor("Transform")
                    } else toast("Este hueso no tiene un nodo editable asociado.")
                }))
                panel.addView(boneRow)
            }
            val boundNames=rig.boundMeshIds.mapNotNull { id -> project.scene.nodes.firstOrNull { it.id==id }?.name }
            panel.addView(text("Mallas vinculadas: " + boundNames.joinToString().ifBlank { "ninguna" },10f,MUTED))
            val row=LinearLayout(this)
            row.addView(btn("Vincular seleccionada", {
                val node=selectedNode()
                if (node?.mesh==null) toast("Selecciona una malla con geometría.")
                else {
                    recordUndo()
                    if (rig.boundMeshId==null) rig.boundMeshId=node.id
                    if (node.id !in rig.boundMeshIds) rig.boundMeshIds.add(node.id)
                    bindRigToMesh(rig,node)
                    openEditor("Rig")
                }
            }))
            row.addView(btn("Auto-pesos", {
                val node=selectedNode()
                if (node==null || node.mesh==null) toast("Selecciona una malla primero.")
                else {
                    recordUndo()
                    if (node.id !in rig.boundMeshIds) rig.boundMeshIds.add(node.id)
                    if (rig.boundMeshId==null) rig.boundMeshId=node.id
                    bindRigToMesh(rig,node)
                    autoWeightMesh(rig,node)
                    pushSceneToRenderer()
                    toast("Pesos automáticos asignados a " + node.mesh!!.positions.size + " vértices.")
                }
            }, true))
            panel.addView(row)
            panel.addView(btn("Limpiar pesos de malla seleccionada", {
                val node=selectedNode()
                if (node?.mesh==null) toast("Selecciona una malla primero.")
                else {
                    recordUndo()
                    node.mesh!!.joints0.clear()
                    node.mesh!!.weights0.clear()
                    pushSceneToRenderer()
                    toast("Pesos eliminados.")
                }
            }))
            val weightMesh=selectedNode()?.mesh
            if(weightMesh!=null && rig.bones.isNotEmpty()) {
                selectedBoneIndex=selectedBoneIndex.coerceIn(0,rig.bones.lastIndex)
                panel.addView(text("Pintura de pesos · " + rig.bones[selectedBoneIndex].name,11f,ACCENT,true))
                val boneControls=LinearLayout(this)
                boneControls.addView(btn("◀ Hueso", { selectedBoneIndex=(selectedBoneIndex-1).coerceAtLeast(0); openEditor("Rig") }))
                boneControls.addView(btn("Hueso ▶", { selectedBoneIndex=(selectedBoneIndex+1).coerceAtMost(rig.bones.lastIndex); openEditor("Rig") }))
                panel.addView(boneControls)
                if(weightMesh.positions.isNotEmpty()) {
                    val vertexIndex=selectedVertexIndex.coerceIn(0,weightMesh.positions.lastIndex)
                    val current=weightMesh.weights0.getOrNull(vertexIndex)
                    val joints=weightMesh.joints0.getOrNull(vertexIndex)
                    val currentWeight=if(current==null || joints==null) 0f else {
                        val values=floatArrayOf(current.x,current.y,current.z,current.w)
                        joints.indices.filter { joints[it]==selectedBoneIndex }.sumOf { values[it].toDouble() }.toFloat()
                    }
                    panel.addView(text("Vértice " + (vertexIndex+1) + " · peso " + "%.2f".format(currentWeight),10f,MUTED))
                    panel.addView(SeekBar(this).apply {
                        max=100; progress=(currentWeight*100).toInt()
                        setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) {
                                if(u) panelWeightPreview.text="Peso propuesto: %.2f".format(v/100f)
                            }
                            override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                            override fun onStopTrackingTouch(s:SeekBar?) {
                                setVertexBoneWeight(weightMesh,vertexIndex,selectedBoneIndex,(s?.progress ?: 0)/100f)
                                pushSceneToRenderer()
                                openEditor("Rig")
                            }
                        })
                    })
                    panelWeightPreview=text("Peso propuesto: %.2f".format(currentWeight),10f,MUTED)
                    panel.addView(panelWeightPreview)
                }
            }
        }
        panel.addView(text("Skinning CPU disponible para mallas con cuatro influencias. Los pesos automáticos son una aproximación inicial; para rigs complejos ajusta los pesos antes de producción.",10f,MUTED))
    }

    private fun cameraPanel() {
        section("Cámaras e iluminación", "Cámaras de escena y luces configurables")
        project.scene.cameras.forEachIndexed { index,camera ->
            panel.addView(text(camera.name + "  ·  FOV " + camera.fieldOfView.toInt() + "°",12f,TEXT,true))
            panel.addView(btn("Usar cámara " + (index+1), {
                renderer.setCameraTarget(camera.transform.position)
                renderer.setCameraSettings(camera.fieldOfView,camera.nearClip,camera.farClip)
                requestViewportRender()
                toast("Cámara activa: " + camera.name)
            }, true))
            panel.addView(SeekBar(this).apply {
                max=178; progress=(camera.fieldOfView.toInt()-1).coerceIn(0,178)
                setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) {
                        camera.fieldOfView=(v+1).toFloat()
                        renderer.setCameraSettings(camera.fieldOfView,camera.nearClip,camera.farClip)
                        requestViewportRender()
                    }
                    override fun onStartTrackingTouch(s:SeekBar?) {}
                    override fun onStopTrackingTouch(s:SeekBar?) {}
                })
            })
            panel.addView(btn("Enfocar cámara " + (index+1), {
                renderer.setCameraTarget(camera.transform.position); requestViewportRender(); toast("Vista enfocada en " + camera.name)
            }))
            val position = LinearLayout(this)
            listOf("X−","X+","Y−","Y+","Z−","Z+").forEachIndexed { i, label ->
                position.addView(btn(label, {
                    val amount=if(i%2==0) -0.25f else 0.25f
                    recordUndo()
                    when(i/2) { 0 -> camera.transform.position.x+=amount; 1 -> camera.transform.position.y+=amount; else -> camera.transform.position.z+=amount }
                    renderer.setCameraTarget(camera.transform.position)
                    requestViewportRender()
                }))
            }
            panel.addView(position)
        }
        panel.addView(btn("+ Añadir cámara", {
            recordUndo(); project.scene.cameras.add(CameraData("Camera " + (project.scene.cameras.size+1))); openEditor("Camera")
        }, true))
        project.lights.forEach { light ->
            panel.addView(text(light.kind + ": " + light.name + " · Intensidad " + "%.1f".format(light.intensity),11f,ACCENT))
            panel.addView(SeekBar(this).apply {
                max=100; progress=(light.intensity.coerceIn(0f,10f)*10).toInt()
                setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s:SeekBar?,v:Int,u:Boolean) { light.intensity=v/10f }
                    override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s:SeekBar?) { pushSceneToRenderer() }
                })
            })
            val colors=LinearLayout(this)
            listOf(Vec3(1f,1f,1f),Vec3(1f,0.75f,0.5f),Vec3(0.5f,0.7f,1f)).forEachIndexed { i,color ->
                colors.addView(btn(listOf("Blanca","Cálida","Fría")[i], { recordUndo(); light.color=color.copy(); pushSceneToRenderer() }))
            }
            panel.addView(colors)
            panel.addView(text(if(light.kind=="DIRECTIONAL") "Dirección de luz" else "Posición de luz",10f,MUTED))
            val lightPosition=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
            listOf("X−","X+","Y−","Y+","Z−","Z+").forEachIndexed { axis,label ->
                lightPosition.addView(btn(label, {
                    recordUndo()
                    val amount=if(axis%2==0) -0.25f else 0.25f
                    when(axis/2) {
                        0 -> light.position.x+=amount
                        1 -> light.position.y+=amount
                        else -> light.position.z+=amount
                    }
                    pushSceneToRenderer()
                }))
            }
            panel.addView(lightPosition)
        }
        panel.addView(btn("+ Luz puntual", { recordUndo(); project.lights.add(EditorLight()); openEditor("Camera") }))
        panel.addView(btn("+ Luz direccional", { recordUndo(); project.lights.add(EditorLight(kind="DIRECTIONAL",name="Sun")); openEditor("Camera") }))
        panel.addView(text("Cámaras y luces se guardan en .gme. El visor aún no calcula iluminación física de escena ni sombras por luz.",10f,MUTED))
    }


    private fun effectsPanel() {
        section("Render y efectos", "Opciones persistentes del proyecto")
        val effects = project.effects
        fun toggle(title: String, getter: () -> Boolean, setter: (Boolean) -> Unit) {
            panel.addView(btn(title + if (getter()) "  ·  ON" else "  ·  OFF", {
                recordUndo(); setter(!getter()); openEditor("Effects")
            }))
        }
        toggle("Bloom", { effects.bloom }) { effects.bloom = it }
        toggle("Viñeta", { effects.vignette }) { effects.vignette = it }
        toggle("Niebla", { effects.fog }) { effects.fog = it }
        toggle("Wireframe", { effects.wireframe }) { effects.wireframe = it }
        toggle("Contorno de selección", { effects.outlines }) { effects.outlines = it }
        toggle("Sombras", { effects.shadows }) { effects.shadows = it }
        toggle("Oclusión ambiental", { effects.ambientOcclusion }) { effects.ambientOcclusion = it }
        panel.addView(text("Calidad de render: " + effects.quality, 11f, MUTED))
        val quality = LinearLayout(this)
        listOf("LOW", "MEDIUM", "HIGH").forEach { q ->
            quality.addView(btn(q, { effects.quality = q; openEditor("Effects") }, effects.quality == q),
                LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        panel.addView(quality)
        panel.addView(text("Los ajustes se guardan en .gme. Los toggles son configuración de proyecto; varios efectos todavía no tienen postprocesado conectado al render.", 10f, MUTED))
    }

    private fun layers2DPanel() {
        if (project.layers2D.isEmpty()) project.layers2D.add(Layer2D("Layer 1"))
        active2DLayerIndex = active2DLayerIndex.coerceIn(0, project.layers2D.lastIndex)
        val layer = project.layers2D[active2DLayerIndex]
        section("Lienzo 2D", "Dibujo libre por capas · se guarda dentro del proyecto GME")
        val layerRow = LinearLayout(this)
        project.layers2D.forEachIndexed { index, item ->
            layerRow.addView(btn(if (index == active2DLayerIndex) "● " + item.name else item.name, {
                active2DLayerIndex = index; openEditor("2D")
            }, index == active2DLayerIndex))
        }
        panel.addView(layerRow)
        val sketch = SketchCanvasView(this, layer) { recordUndo() }.apply { setBackgroundColor(0xff0c131b.toInt()) }
        sketchCanvas = sketch
        panel.addView(sketch, LinearLayout.LayoutParams(-1, dp(116)))
        val opacityLabel = text("Opacidad de capa · " + (layer.opacity.coerceIn(0f,1f)*100).toInt() + "%", 10f, MUTED)
        panel.addView(opacityLabel)
        panel.addView(SeekBar(this).apply {
            max = 100
            progress = (layer.opacity.coerceIn(0f,1f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar?,value:Int,fromUser:Boolean) {
                    layer.opacity = value.coerceIn(0,100) / 100f
                    opacityLabel.text = "Opacidad de capa · " + value.coerceIn(0,100) + "%"
                    sketch.invalidate()
                }
                override fun onStartTrackingTouch(s:SeekBar?) { recordUndo() }
                override fun onStopTrackingTouch(s:SeekBar?) { saveAutosave() }
            })
        })
        val layerActions = LinearLayout(this)
        layerActions.addView(btn(if (layer.visible) "Ocultar capa" else "Mostrar capa", {
            recordUndo()
            layer.visible = !layer.visible
            saveAutosave()
            openEditor("2D")
        }))
        layerActions.addView(btn("Renombrar", {
            val nameInput = EditText(this).apply { setText(layer.name); selectAll() }
            AlertDialog.Builder(this).setTitle("Renombrar capa")
                .setView(nameInput)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Guardar") { _, _ ->
                    val newName = nameInput.text.toString().trim()
                    if (newName.isNotEmpty()) {
                        recordUndo()
                        layer.name = newName
                        saveAutosave()
                        openEditor("2D")
                    } else toast("Escribe un nombre para la capa.")
                }.show()
        }))
        layerActions.addView(btn("Eliminar capa", {
            if (project.layers2D.size <= 1) {
                toast("El proyecto debe conservar al menos una capa.")
            } else {
                AlertDialog.Builder(this).setTitle("Eliminar capa")
                    .setMessage("Se eliminarán los trazos de esta capa del proyecto.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Eliminar") { _, _ ->
                        recordUndo()
                        project.layers2D.removeAt(active2DLayerIndex)
                        active2DLayerIndex = active2DLayerIndex.coerceAtMost(project.layers2D.lastIndex)
                        saveAutosave()
                        openEditor("2D")
                    }.show()
            }
        }))
        panel.addView(layerActions)
        val colors = LinearLayout(this)
        listOf(0xfff1f5fa.toInt(), 0xff55c7ed.toInt(), 0xffffa45b.toInt(), 0xff62d6a1.toInt(), 0xffe76f8a.toInt()).forEach { color ->
            val swatch = btn("●", { sketch.setPenColor(color) })
            swatch.setTextColor(color)
            colors.addView(swatch, LinearLayout.LayoutParams(0, dp(36), 1f))
        }
        panel.addView(colors)
        val actions = LinearLayout(this)
        actions.addView(btn("+ Capa", {
            recordUndo()
            project.layers2D.add(Layer2D("Layer " + (project.layers2D.size + 1)))
            active2DLayerIndex = project.layers2D.lastIndex; openEditor("2D")
        }, true))
        actions.addView(btn("Deshacer", { sketch.undo() }))
        actions.addView(btn("Limpiar", { sketch.clearLayer() }))
        panel.addView(actions)
        panel.addView(btn("Exportar lienzo PNG", { createDocument("image/png", project.name + "_2D.png", 105) }))
        panel.addView(text("Dibujo rasterizado básico sobre capas GME. Herramientas vectoriales, texto editable, imagen importada y composición con la escena 3D están pendientes.", 10f, MUTED))
    }

    private fun assetsPanel() {
        section("Biblioteca del proyecto", "Modelos, texturas y recursos usados")
        panel.addView(btn("+ Importar recurso", { openDocument() }, true))
        panel.addView(btn("Cargar carpeta de texturas / MTL / buffers", { openAssetsFolder() }))
        project.scene.nodes.forEach { node ->
            panel.addView(text("▣  " + node.name + "  ·  " + (project.primitiveKinds[node.id] ?: "MESH"), 11f, TEXT))
        }
        project.textureUris.forEach { (nodeId, uri) ->
            val name = project.scene.nodes.firstOrNull { it.id == nodeId }?.name ?: nodeId
            panel.addView(text("▧  " + name + "  ·  textura vinculada", 11f, MUTED))
        }
        panel.addView(text("Recursos externos se referencian por URI; el empaquetado automático de texturas dentro del .gme está pendiente.", 10f, MUTED))
    }

    private fun shadersPanel() {
        section("Gema Shader Lab", "Lenguaje GSL sencillo o GLSL ES 1.00")
        val modeRow = LinearLayout(this)
        modeRow.addView(btn("GSL", {
            project.shaderMode = "GSL"
            if (!project.shaderSource.trimStart().startsWith("shader ")) project.shaderSource = ShaderLibrary.DEFAULT_GSL
            openEditor("Shaders")
        }, project.shaderMode == "GSL"))
        modeRow.addView(btn("GLSL ES", {
            project.shaderMode = "GLSL"
            if (project.shaderSource.trimStart().startsWith("shader ")) project.shaderSource = ShaderLibrary.DEFAULT_FRAGMENT
            openEditor("Shaders")
        }, project.shaderMode == "GLSL"))
        panel.addView(modeRow)
        val editor=EditText(this).apply {
            setText(project.shaderSource); textSize=11f; typeface=android.graphics.Typeface.MONOSPACE
            setTextColor(0xffd7e7f7.toInt()); setBackgroundColor(0xff0c131b.toInt())
            minLines=5; gravity=Gravity.TOP or Gravity.START; setPadding(dp(10),dp(8),dp(10),dp(8))
        }
        panel.addView(editor,LinearLayout.LayoutParams(-1,dp(112)))
        val actions=LinearLayout(this)
        actions.addView(btn("Validar y aplicar", {
            recordUndo()
            project.shaderSource=editor.text.toString()
            val glsl = try {
                if (project.shaderMode == "GSL") GslCompiler.compile(project.shaderSource) else project.shaderSource
            } catch (error: Exception) {
                toast("Error GSL: " + error.message)
                return@btn
            }
            glView.queueEvent {
                val error=renderer.applyFragmentShader(glsl)
                runOnUiThread {
                    if (error==null) toast("Shader compilado y aplicado.")
                    else toast("Error GLSL: " + error)
                }
            }
            requestViewportRender()
        },true))
        actions.addView(btn("Ejemplo Toon", {
            val example = if (project.shaderMode == "GSL") ShaderLibrary.EXAMPLE_TOON_GSL else ShaderLibrary.EXAMPLE_TOON
            recordUndo(); editor.setText(example); project.shaderSource=example
        }))
        actions.addView(btn("Restaurar", {
            val defaultSource = if (project.shaderMode == "GSL") ShaderLibrary.DEFAULT_GSL else ShaderLibrary.DEFAULT_FRAGMENT
            recordUndo(); editor.setText(defaultSource); project.shaderSource=defaultSource
            val glsl = if (project.shaderMode == "GSL") GslCompiler.compile(defaultSource) else defaultSource
            glView.queueEvent { renderer.applyFragmentShader(glsl) }
            requestViewportRender()
        }))
        panel.addView(actions)
        panel.addView(text(if (project.shaderMode == "GSL")
            "GSL: shader Nombre { output = uColor; }. Salida compatible con expresiones y funciones seguras; se traduce automáticamente a GLSL."
            else "GLSL ES 1.00: usa uniform vec4 uColor y gl_FragColor.",10f,MUTED))
    }

    private fun exportPanel() {
        section("Importar y exportar", "Formatos disponibles desde el selector del dispositivo")
        panel.addView(btn("+ Importar modelo / proyecto", { openDocument() }, true))
        panel.addView(btn("Vincular carpeta de recursos externos", { openAssetsFolder() }))
        panel.addView(btn("Guardar proyecto .gme", { saveGme() }))
        panel.addView(btn("Exportar malla OBJ", { exportDocument("obj") }))
        panel.addView(btn("Exportar malla glTF", { exportDocument("gltf") }))
        panel.addView(btn("Exportar malla GLB", { exportDocument("glb") }))
        panel.addView(btn("Exportar malla STL", { exportDocument("stl") }))
        panel.addView(btn("Exportar malla PLY", { exportDocument("ply") }))
        panel.addView(btn("Exportar ESCENA OBJ + MTL + texturas", { openSceneObjFolder() }))
        panel.addView(btn("Exportar ESCENA completa GLB", { exportCompleteScene("glb") }, true))
        panel.addView(btn("Exportar ESCENA completa glTF", { exportCompleteScene("gltf") }))
        panel.addView(btn("Capturar imagen PNG", { createImageDocument() }))
        panel.addView(btn("Exportar vídeo MP4", {
            AlertDialog.Builder(this).setTitle("Exportación de vídeo")
                .setMessage("El apartado está disponible en el menú, pero el codificador MP4 y la exportación por secuencia de frames aún no están implementados.")
                .setPositiveButton("Entendido",null).show()
        }))
        panel.addView(text("Formatos de malla: .obj, .stl, .ply ASCII, FBX ASCII y glTF 2.0/.glb básico. Proyecto nativo: .gme. FBX binario, Blender y Prisma todavía no.",10f,MUTED))
    }

    private fun addObject(name: String, kind: String, position: Vec3, select: Boolean) {
        recordUndo()
        val id=UUID.randomUUID().toString()
        project.scene.nodes.add(SceneNode(id,name,Transform(position=position),mesh=MeshFactory.create(kind)))
        project.primitiveKinds[id]=kind
        if (select) selectedId=id
        pushSceneToRenderer()
    }
    private fun boneSegmentMesh(tail: Vec3): MeshData {
        val length = kotlin.math.sqrt(tail.x*tail.x+tail.y*tail.y+tail.z*tail.z).coerceAtLeast(0.05f)
        val direction = Vec3(tail.x/length,tail.y/length,tail.z/length)
        val reference = if (kotlin.math.abs(direction.y) < 0.92f) Vec3(0f,1f,0f) else Vec3(1f,0f,0f)
        fun cross(a:Vec3,b:Vec3)=Vec3(a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x)
        val side0 = cross(direction,reference)
        val sideLength = kotlin.math.sqrt(side0.x*side0.x+side0.y*side0.y+side0.z*side0.z).coerceAtLeast(0.0001f)
        val side = Vec3(side0.x/sideLength*0.035f,side0.y/sideLength*0.035f,side0.z/sideLength*0.035f)
        val up0 = cross(direction,side)
        val up = Vec3(up0.x/0.035f*0.035f,up0.y/0.035f*0.035f,up0.z/0.035f*0.035f)
        val base = listOf(
            Vec3(side.x+up.x,side.y+up.y,side.z+up.z),
            Vec3(-side.x+up.x,-side.y+up.y,-side.z+up.z),
            Vec3(-side.x-up.x,-side.y-up.y,-side.z-up.z),
            Vec3(side.x-up.x,side.y-up.y,side.z-up.z)
        )
        val tip = listOf(
            Vec3(tail.x+side.x*0.12f,tail.y+side.y*0.12f,tail.z+side.z*0.12f),
            Vec3(tail.x-side.x*0.12f,tail.y-side.y*0.12f,tail.z-side.z*0.12f),
            Vec3(tail.x-side.x*0.12f,tail.y-side.y*0.12f,tail.z-side.z*0.12f),
            Vec3(tail.x+side.x*0.12f,tail.y+side.y*0.12f,tail.z+side.z*0.12f)
        )
        val mesh=MeshData()
        fun tri(a:Vec3,b:Vec3,c:Vec3) {
            val start=mesh.positions.size
            mesh.positions.add(a);mesh.positions.add(b);mesh.positions.add(c)
            mesh.triangleIndices.add(start);mesh.triangleIndices.add(start+1);mesh.triangleIndices.add(start+2)
        }
        for (i in 0..3) {
            val next=(i+1)%4
            tri(base[i],base[next],tip[next])
            tri(base[i],tip[next],tip[i])
        }
        tri(tip[0],tip[1],tip[2]);tri(tip[0],tip[2],tip[3])
        return mesh
    }

    private fun moveEdgeVertices(mesh:MeshData,edge:Pair<Int,Int>,amount:Float,axis:Int) {
        val first=mesh.positions.getOrNull(edge.first)?.copy() ?: return
        val second=mesh.positions.getOrNull(edge.second)?.copy() ?: return
        val minX=mesh.positions.minOfOrNull { it.x } ?: 0f
        val maxX=mesh.positions.maxOfOrNull { it.x } ?: 0f
        val minY=mesh.positions.minOfOrNull { it.y } ?: 0f
        val maxY=mesh.positions.maxOfOrNull { it.y } ?: 0f
        val minZ=mesh.positions.minOfOrNull { it.z } ?: 0f
        val maxZ=mesh.positions.maxOfOrNull { it.z } ?: 0f
        val dx=maxX-minX;val dy=maxY-minY;val dz=maxZ-minZ
        val tolerance=(kotlin.math.sqrt(dx*dx+dy*dy+dz*dz)*0.00001f).coerceAtLeast(0.000001f)
        val toleranceSquared=tolerance*tolerance*4f
        fun same(a:Vec3,b:Vec3):Boolean {
            val x=a.x-b.x;val y=a.y-b.y;val z=a.z-b.z
            return x*x+y*y+z*z<=toleranceSquared
        }
        mesh.positions.forEach { point ->
            if(same(point,first) || same(point,second)) {
                when(axis) {
                    0 -> point.x+=amount
                    1 -> point.y+=amount
                    else -> point.z+=amount
                }
            }
        }
        MeshEditing.recalculateNormals(mesh)
    }

    private fun selectedNode()=project.scene.nodes.firstOrNull { it.id==selectedId }
    private fun duplicateSelected() { selectedNode()?.let { duplicateNode(it) } }
    private fun duplicateNode(node: SceneNode) {
        recordUndo()
        val id=UUID.randomUUID().toString()
        val oldMesh=node.mesh
        val copy=node.copy(
            id=id,name=node.name+" Copy",
            transform=Transform(node.transform.position.copy(x=node.transform.position.x+0.8f),
                node.transform.rotationEuler.copy(),node.transform.scale.copy()),
            mesh=oldMesh?.copy(positions=oldMesh.positions.map { it.copy() }.toMutableList(),triangleIndices=oldMesh.triangleIndices.toMutableList()),
            material=node.material.copy(baseColor=node.material.baseColor.copy()),
            physics=node.physics?.copy(velocity=node.physics!!.velocity.copy())
        )
        project.scene.nodes.add(copy)
        project.primitiveKinds[id]=project.primitiveKinds[node.id] ?: "MESH"
        selectedId=id
    }
    private fun deleteSelected() {
        val node=selectedNode() ?: return
        deleteSceneNode(node)
        pushSceneToRenderer()
        openEditor("Scene")
    }

    private fun deleteSceneNode(node:SceneNode) {
        recordUndo()
        val children=project.scene.nodes.filter { it.parentId==node.id }
        children.forEach { child ->
            child.transform=worldTransform(child)
            child.parentId=null
        }
        project.scene.nodes.removeAll { it.id==node.id }
        project.primitiveKinds.remove(node.id)
        project.textureUris.remove(node.id)
        project.scene.animations.forEach { clip -> clip.tracks.removeAll { it.nodeId==node.id } }
        project.rigs.forEach { rig ->
            rig.boundMeshIds.remove(node.id)
            if(rig.boundMeshId==node.id) rig.boundMeshId=rig.boundMeshIds.firstOrNull()
        }
        selectedId=project.scene.nodes.firstOrNull()?.id
    }
    private fun setVertexBoneWeight(mesh:MeshData,vertexIndex:Int,boneIndex:Int,requestedWeight:Float) {
        if(vertexIndex !in mesh.positions.indices || boneIndex<0) return
        while(mesh.joints0.size<mesh.positions.size) mesh.joints0.add(IntArray(4))
        while(mesh.weights0.size<mesh.positions.size) mesh.weights0.add(Vec4())
        val joints=mesh.joints0[vertexIndex].copyOf()
        val old=mesh.weights0[vertexIndex]
        val weights=floatArrayOf(old.x,old.y,old.z,old.w)
        var slot=joints.indexOf(boneIndex)
        if(slot<0) {
            slot=weights.indices.minByOrNull { weights[it] } ?: 0
            joints[slot]=boneIndex
            weights[slot]=0f
        }
        weights[slot]=requestedWeight.coerceIn(0f,1f)
        val total=weights.sum().coerceAtLeast(0.00001f)
        for(i in weights.indices) weights[i]/=total
        mesh.joints0[vertexIndex]=joints
        mesh.weights0[vertexIndex]=Vec4(weights[0],weights[1],weights[2],weights[3])
    }

    private fun addBone(recordHistory: Boolean = true) {
        if (recordHistory) recordUndo()
        if (project.rigs.isEmpty()) project.rigs.add(EditorRig())
        val rig=project.rigs.last()
        val parent=rig.bones.lastOrNull()
        val localHead=parent?.tail?.copy() ?: Vec3()
        val localTail=Vec3(0f,0.65f,0f)
        val bone=RigBone(
            name="Bone " + (rig.bones.size+1),
            parentIndex=if (rig.bones.isEmpty()) -1 else rig.bones.lastIndex,
            head=Vec3(),
            tail=localTail,
            restTransform=Transform(position=localHead)
        )
        val id=UUID.randomUUID().toString()
        val proxy=SceneNode(
            id,
            rig.name + " / " + bone.name,
            bone.restTransform.copy(position=bone.restTransform.position.copy()),
            boneSegmentMesh(bone.tail),
            MaterialData("Bone",Vec3(0.98f,0.55f,0.22f)),
            parentId=parent?.proxyNodeId
        )
        bone.proxyNodeId=id
        rig.bones.add(bone)
        project.scene.nodes.add(proxy)
        project.primitiveKinds[id]="BONE_PROXY"
        selectedId=id
        pushSceneToRenderer()
    }

    private fun bindRigToMesh(rig: EditorRig, node: SceneNode) {
        if (rig.boundMeshId==null) rig.boundMeshId=node.id
        if (node.id !in rig.boundMeshIds) rig.boundMeshIds.add(node.id)
        val meshMatrix=transformMatrix(worldTransform(node))
        rig.bones.forEach { bone ->
            val proxy=bone.proxyNodeId?.let { id -> project.scene.nodes.firstOrNull { it.id==id } } ?: return@forEach
            val boneMatrix=transformMatrix(worldTransform(proxy))
            val inverseBone=FloatArray(16)
            if (Matrix.invertM(inverseBone,0,boneMatrix,0)) {
                val inverseBind=FloatArray(16)
                Matrix.multiplyMM(inverseBind,0,inverseBone,0,meshMatrix,0)
                bone.inverseBindMatrix=inverseBind
            }
        }
    }

    private fun autoWeightMesh(rig: EditorRig, node: SceneNode) {
        val mesh=node.mesh ?: return
        if (rig.bones.isEmpty()) { toast("El armature no tiene huesos."); return }
        val boneSegments=rig.bones.map { bone ->
            val proxy=bone.proxyNodeId?.let { id -> project.scene.nodes.firstOrNull { it.id==id } }
            val world=proxy?.let { worldTransform(it) } ?: bone.restTransform
            val matrix=transformMatrix(world)
            val tail=FloatArray(4)
            Matrix.multiplyMV(tail,0,matrix,0,floatArrayOf(bone.tail.x,bone.tail.y,bone.tail.z,1f),0)
            val inverseMesh=FloatArray(16)
            val meshWorld=transformMatrix(worldTransform(node))
            if (!Matrix.invertM(inverseMesh,0,meshWorld,0)) inverseMesh.fill(0f)
            val head=FloatArray(4)
            Matrix.multiplyMV(head,0,inverseMesh,0,floatArrayOf(world.position.x,world.position.y,world.position.z,1f),0)
            val end=FloatArray(4)
            Matrix.multiplyMV(end,0,inverseMesh,0,tail,0)
            Pair(Vec3(head[0],head[1],head[2]),Vec3(end[0],end[1],end[2]))
        }
        mesh.joints0.clear()
        mesh.weights0.clear()
        mesh.positions.forEach { vertex ->
            val distances=boneSegments.mapIndexed { index,segment ->
                val a=segment.first; val b=segment.second
                val ab=Vec3(b.x-a.x,b.y-a.y,b.z-a.z)
                val av=Vec3(vertex.x-a.x,vertex.y-a.y,vertex.z-a.z)
                val length2=ab.x*ab.x+ab.y*ab.y+ab.z*ab.z
                val t=if(length2>0.000001f) ((av.x*ab.x+av.y*ab.y+av.z*ab.z)/length2).coerceIn(0f,1f) else 0f
                val closest=Vec3(a.x+ab.x*t,a.y+ab.y*t,a.z+ab.z*t)
                val dx=vertex.x-closest.x; val dy=vertex.y-closest.y; val dz=vertex.z-closest.z
                index to (dx*dx+dy*dy+dz*dz)
            }.sortedBy { it.second }.take(4)
            val raw=distances.map { 1f/(it.second+0.0001f) }
            val sum=raw.sum().coerceAtLeast(0.000001f)
            val joints=IntArray(4)
            val weights=FloatArray(4)
            distances.forEachIndexed { index,pair ->
                joints[index]=pair.first
                weights[index]=raw[index]/sum
            }
            mesh.joints0.add(joints)
            mesh.weights0.add(Vec4(weights[0],weights[1],weights[2],weights[3]))
        }
    }
    private fun activeClip(): AnimationClip {
        if (project.scene.animations.isEmpty()) project.scene.animations.add(AnimationClip())
        return project.scene.animations.first()
    }
    private fun addKeyframe() {
        val node=selectedNode() ?: run { toast("Selecciona un objeto primero"); return }
        val clip=activeClip()
        var track=clip.tracks.firstOrNull { it.nodeId==node.id }
        recordUndo()
        if (track==null) { track=AnimationTrack(node.id); clip.tracks.add(track) }
        track.keys.removeAll { kotlin.math.abs(it.time-currentTime)<0.001f }
        track.keys.add(TransformKeyframe(currentTime,node.transform.position.copy(),node.transform.rotationEuler.copy(),node.transform.scale.copy()))
        track.keys.sortBy { it.time }; updateTimelineUi(); toast("Keyframe añadido")
    }
    private fun updateTimelineUi() {
        if (::timelineLabel.isInitialized) timelineLabel.text="Tiempo %.2f s / %.1f s".format(currentTime,activeClip().duration)
        if (::timelineSeek.isInitialized) timelineSeek.progress=((currentTime/activeClip().duration.coerceAtLeast(0.01f))*1000).toInt().coerceIn(0,1000)
    }
    private fun togglePlayback() { playing=!playing; updateLoop(); if(activeTab=="Animation") openEditor("Animation") }
    private fun togglePhysics() { simulating=!simulating; updateLoop(); if(activeTab=="Physics") openEditor("Physics") }
    private fun updateLoop() {
        if (playing || simulating) { lastFrame=0L; handler.removeCallbacks(frameLoop); handler.post(frameLoop) }
        else handler.removeCallbacks(frameLoop)
    }
    private fun stopTasks() { playing=false; simulating=false; handler.removeCallbacks(frameLoop) }

    private fun worldTransform(node: SceneNode, visited: MutableSet<String> = mutableSetOf()): Transform {
        if (!visited.add(node.id)) return node.transform
        val parent = project.scene.nodes.firstOrNull { it.id == node.parentId } ?: return node.transform
        val p = worldTransform(parent, visited)
        val local = node.transform
        val sx = local.position.x * p.scale.x
        val sy = local.position.y * p.scale.y
        val sz = local.position.z * p.scale.z
        val rx = Math.toRadians(p.rotationEuler.x.toDouble())
        val ry = Math.toRadians(p.rotationEuler.y.toDouble())
        val rz = Math.toRadians(p.rotationEuler.z.toDouble())
        val x1 = sx
        val y1 = sy * kotlin.math.cos(rx).toFloat() - sz * kotlin.math.sin(rx).toFloat()
        val z1 = sy * kotlin.math.sin(rx).toFloat() + sz * kotlin.math.cos(rx).toFloat()
        val x2 = x1 * kotlin.math.cos(ry).toFloat() + z1 * kotlin.math.sin(ry).toFloat()
        val y2 = y1
        val z2 = -x1 * kotlin.math.sin(ry).toFloat() + z1 * kotlin.math.cos(ry).toFloat()
        val x3 = x2 * kotlin.math.cos(rz).toFloat() - y2 * kotlin.math.sin(rz).toFloat()
        val y3 = x2 * kotlin.math.sin(rz).toFloat() + y2 * kotlin.math.cos(rz).toFloat()
        return Transform(
            Vec3(p.position.x+x3,p.position.y+y3,p.position.z+z2),
            Vec3(p.rotationEuler.x+local.rotationEuler.x,p.rotationEuler.y+local.rotationEuler.y,p.rotationEuler.z+local.rotationEuler.z),
            Vec3(p.scale.x*local.scale.x,p.scale.y*local.scale.y,p.scale.z*local.scale.z)
        )
    }

    private fun transformMatrix(transform: Transform): FloatArray {
        val matrix = FloatArray(16)
        Matrix.setIdentityM(matrix,0)
        Matrix.translateM(matrix,0,transform.position.x,transform.position.y,transform.position.z)
        Matrix.rotateM(matrix,0,transform.rotationEuler.x,1f,0f,0f)
        Matrix.rotateM(matrix,0,transform.rotationEuler.y,0f,1f,0f)
        Matrix.rotateM(matrix,0,transform.rotationEuler.z,0f,0f,1f)
        Matrix.scaleM(matrix,0,transform.scale.x,transform.scale.y,transform.scale.z)
        return matrix
    }

    /** CPU skinning fallback. Uses four influences and inverse-bind matrices from glTF skins. */
    private fun deformMeshForRig(mesh: MeshData, rig: EditorRig, meshTransform: Transform): MeshData {
        if (mesh.joints0.size != mesh.positions.size || mesh.weights0.size != mesh.positions.size || rig.bones.isEmpty()) return mesh
        val inverseMesh = FloatArray(16)
        if (!Matrix.invertM(inverseMesh,0,transformMatrix(meshTransform),0)) return mesh
        val boneMatrices = rig.bones.map { bone ->
            val boneNode = project.scene.nodes.firstOrNull { it.id == bone.proxyNodeId }
            val current = boneNode?.let { worldTransform(it) } ?: bone.restTransform
            val boneWorld = transformMatrix(current)
            val inverseBind = bone.inverseBindMatrix ?: FloatArray(16).also { Matrix.setIdentityM(it,0) }
            val worldBind = FloatArray(16)
            val meshSpace = FloatArray(16)
            Matrix.multiplyMM(worldBind,0,boneWorld,0,inverseBind,0)
            Matrix.multiplyMM(meshSpace,0,inverseMesh,0,worldBind,0)
            meshSpace
        }
        fun weightedDirection(vertexIndex:Int, direction:Vec3):Vec3 {
            val joints=mesh.joints0.getOrNull(vertexIndex) ?: return direction.copy()
            val weights=mesh.weights0.getOrNull(vertexIndex) ?: return direction.copy()
            val weightValues=floatArrayOf(weights.x,weights.y,weights.z,weights.w)
            val source=floatArrayOf(direction.x,direction.y,direction.z,0f)
            val result=FloatArray(4)
            var total=0f
            for(influence in 0..3) {
                val weight=weightValues[influence]
                val matrix=boneMatrices.getOrNull(joints.getOrElse(influence){-1})
                if(weight<=0f || matrix==null) continue
                val transformed=FloatArray(4)
                Matrix.multiplyMV(transformed,0,matrix,0,source,0)
                result[0]+=transformed[0]*weight
                result[1]+=transformed[1]*weight
                result[2]+=transformed[2]*weight
                total+=weight
            }
            if(total<=0f) return direction.copy()
            val length=kotlin.math.sqrt(result[0]*result[0]+result[1]*result[1]+result[2]*result[2]).coerceAtLeast(0.00001f)
            return Vec3(result[0]/length,result[1]/length,result[2]/length)
        }

        val positions=mutableListOf<Vec3>()
        val normals=mutableListOf<Vec3>()
        val tangents=mutableListOf<Vec4>()
        mesh.positions.forEachIndexed { vertexIndex,point ->
            val joints=mesh.joints0.getOrNull(vertexIndex)
            val weights=mesh.weights0.getOrNull(vertexIndex)
            if(joints==null || weights==null) {
                positions.add(point.copy())
            } else {
                val weightValues=floatArrayOf(weights.x,weights.y,weights.z,weights.w)
                val base=floatArrayOf(point.x,point.y,point.z,1f)
                val result=FloatArray(4)
                var total=0f
                for(influence in 0..3) {
                    val weight=weightValues[influence]
                    val matrix=boneMatrices.getOrNull(joints.getOrElse(influence){-1})
                    if(weight<=0f || matrix==null) continue
                    val transformed=FloatArray(4)
                    Matrix.multiplyMV(transformed,0,matrix,0,base,0)
                    result[0]+=transformed[0]*weight
                    result[1]+=transformed[1]*weight
                    result[2]+=transformed[2]*weight
                    total+=weight
                }
                positions.add(if(total>0f) Vec3(result[0]/total,result[1]/total,result[2]/total) else point.copy())
            }
            mesh.normals.getOrNull(vertexIndex)?.let { normals.add(weightedDirection(vertexIndex,it)) }
            mesh.tangents0.getOrNull(vertexIndex)?.let { tangent ->
                val direction=weightedDirection(vertexIndex,Vec3(tangent.x,tangent.y,tangent.z))
                tangents.add(Vec4(direction.x,direction.y,direction.z,tangent.w))
            }
        }
        return mesh.copy(
            positions=positions,
            normals=if(normals.size==mesh.normals.size) normals else mesh.normals,
            tangents0=if(tangents.size==mesh.tangents0.size) tangents else mesh.tangents0
        )
    }

    private fun pushSceneToRenderer() {
        if (!::renderer.isInitialized) return
        renderer.lights=project.lights.map { it.copy(position=it.position.copy(),color=it.color.copy()) }
        renderer.effects=project.effects.copy()
        val activeNodeIds = project.scene.nodes.map { it.id }.toSet()
        modifierPreviewCache.keys.retainAll(activeNodeIds)
        renderer.items=project.scene.nodes.map { node ->
            val baseMesh=node.mesh ?: if (project.primitiveKinds[node.id] == "EMPTY") MeshData()
                else MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
            val sourceMesh = meshWithModifierPreview(node, baseMesh).first
            val transform = worldTransform(node)
            val rig = project.rigs.firstOrNull { it.boundMeshId == node.id || node.id in it.boundMeshIds }
            val mesh = if (rig != null) deformMeshForRig(sourceMesh, rig, transform) else sourceMesh
            val indices: List<Int> = if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
            val vertices=FloatArray(indices.size*3)
            val sourceVertexIndices=indices.toIntArray()
            indices.forEachIndexed { i,index ->
                val p=mesh.positions.getOrNull(index) ?: Vec3()
                vertices[i*3]=p.x; vertices[i*3+1]=p.y; vertices[i*3+2]=p.z
            }
            val wire = FloatArray((indices.size / 3) * 18)
            val normals = FloatArray(indices.size * 3)
            val tangents = FloatArray(indices.size * 4)
            val texCoords = FloatArray(indices.size * 2)
            var wireOffset = 0
            fun putWire(point: Vec3) {
                wire[wireOffset++] = point.x; wire[wireOffset++] = point.y; wire[wireOffset++] = point.z
            }
            indices.forEachIndexed { i, index ->
                val uv = mesh.texCoords0.getOrNull(index) ?: Vec2()
                texCoords[i * 2] = uv.x
                texCoords[i * 2 + 1] = uv.y
            }
            for (i in indices.indices step 3) {
                if (i + 2 < indices.size) {
                    val ia=indices[i]; val ib=indices[i+1]; val ic=indices[i+2]
                    val a=mesh.positions[ia]; val b=mesh.positions[ib]; val d=mesh.positions[ic]
                    putWire(a); putWire(b); putWire(b); putWire(d); putWire(d); putWire(a)
                    val ab=Vec3(b.x-a.x,b.y-a.y,b.z-a.z)
                    val ac=Vec3(d.x-a.x,d.y-a.y,d.z-a.z)
                    val cross=Vec3(ab.y*ac.z-ab.z*ac.y,ab.z*ac.x-ab.x*ac.z,ab.x*ac.y-ab.y*ac.x)
                    val magnitude=kotlin.math.sqrt(cross.x*cross.x+cross.y*cross.y+cross.z*cross.z).coerceAtLeast(0.00001f)
                    val face=Vec3(cross.x/magnitude,cross.y/magnitude,cross.z/magnitude)
                    val triangle=listOf(ia,ib,ic)
                    val uvA=mesh.texCoords0.getOrNull(ia) ?: Vec2()
                    val uvB=mesh.texCoords0.getOrNull(ib) ?: Vec2()
                    val uvC=mesh.texCoords0.getOrNull(ic) ?: Vec2()
                    val du1=uvB.x-uvA.x; val dv1=uvB.y-uvA.y
                    val du2=uvC.x-uvA.x; val dv2=uvC.y-uvA.y
                    val determinant=du1*dv2-du2*dv1
                    val tangentRaw=if(kotlin.math.abs(determinant)>0.000001f) {
                        val inverse=1f/determinant
                        Vec3((ab.x*dv2-ac.x*dv1)*inverse,(ab.y*dv2-ac.y*dv1)*inverse,(ab.z*dv2-ac.z*dv1)*inverse)
                    } else Vec3(1f,0f,0f)
                    val bitangentRaw=if(kotlin.math.abs(determinant)>0.000001f) {
                        val inverse=1f/determinant
                        Vec3((ac.x*du1-ab.x*du2)*inverse,(ac.y*du1-ab.y*du2)*inverse,(ac.z*du1-ab.z*du2)*inverse)
                    } else Vec3(0f,1f,0f)
                    triangle.forEachIndexed { corner, sourceIndex ->
                        val normal=mesh.normals.getOrNull(sourceIndex)?.takeIf {
                            kotlin.math.abs(it.x)+kotlin.math.abs(it.y)+kotlin.math.abs(it.z)>0.0001f
                        } ?: face
                        val importedTangent=mesh.tangents0.getOrNull(sourceIndex)
                        val tangentVector=if(importedTangent!=null) Vec3(importedTangent.x,importedTangent.y,importedTangent.z) else {
                            val dot=normal.x*tangentRaw.x+normal.y*tangentRaw.y+normal.z*tangentRaw.z
                            Vec3(tangentRaw.x-normal.x*dot,tangentRaw.y-normal.y*dot,tangentRaw.z-normal.z*dot)
                        }
                        val tangentLength=kotlin.math.sqrt(tangentVector.x*tangentVector.x+tangentVector.y*tangentVector.y+tangentVector.z*tangentVector.z).coerceAtLeast(0.00001f)
                        val tx=tangentVector.x/tangentLength; val ty=tangentVector.y/tangentLength; val tz=tangentVector.z/tangentLength
                        val crossNB=Vec3(normal.y*tz-normal.z*ty,normal.z*tx-normal.x*tz,normal.x*ty-normal.y*tx)
                        val handedness=importedTangent?.w ?: if(crossNB.x*bitangentRaw.x+crossNB.y*bitangentRaw.y+crossNB.z*bitangentRaw.z<0f) -1f else 1f
                        val outIndex=i+corner
                        normals[outIndex*3]=normal.x
                        normals[outIndex*3+1]=normal.y
                        normals[outIndex*3+2]=normal.z
                        tangents[outIndex*4]=tx
                        tangents[outIndex*4+1]=ty
                        tangents[outIndex*4+2]=tz
                        tangents[outIndex*4+3]=handedness
                    }
                }
            }
            val texture = node.material.baseColorTextureUri ?: project.textureUris[node.id]
            RenderItem(node.id,node.name,vertices,sourceVertexIndices,wire,normals,tangents,texCoords,texture,
                node.material.normalTextureUri,node.material.normalScale,node.material.metallicRoughnessTextureUri,
                node.material.occlusionTextureUri,node.material.emissiveTextureUri,
                transform.position.copy(),transform.rotationEuler.copy(),
                transform.scale.copy(),node.material.baseColor.copy(),node.material.emissiveColor.copy(),
                node.material.roughness,node.material.metallic,node.material.baseColorAlpha,
                node.material.alphaMode,node.material.alphaCutoff,node.id==selectedId,
                project.effects.wireframe,project.effects.outlines,viewportDisplayMode)
        }
        if (::viewportInfo.isInitialized) viewportInfo.text = (selectedNode()?.name ?: "Sin selección") + "  ·  " + project.scene.nodes.size + " objetos"
        requestViewportRender()
    }

    private fun requestViewportRender() {
        if (::glView.isInitialized) glView.requestRender()
    }

    private fun openDocument() {
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type="*/*"
            putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("model/gltf+json","model/gltf-binary","application/json","text/plain","application/octet-stream"))
        }
        startActivityForResult(intent,100)
    }
    private fun chooseAssetFolder() {
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent,106)
    }

    private fun openTexturePicker(slot: String = "BASE_COLOR") {
        textureTarget=selectedId
        textureSlotTarget=slot
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="image/*" }
        startActivityForResult(intent,104)
    }
    private fun saveGme() { saveKind="gme"; createDocument("application/json",project.name.replace(" ","_")+".gme",101) }
    private fun exportDocument(kind:String) {
        val node=selectedNode() ?: run { toast("Selecciona una malla para exportar"); return }
        saveKind=kind
        val mime=when(kind) { "obj", "stl", "ply" -> "text/plain"; "gltf" -> "model/gltf+json"; else -> "model/gltf-binary" }
        createDocument(mime,node.name.replace(" ","_")+"."+kind,102)
    }
    private fun openSceneObjFolder() {
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent,108)
    }

    private fun exportCompleteObjFolder(treeUri: Uri) {
        try {
            exportFolderUri=treeUri
            val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            try { contentResolver.takePersistableUriPermission(treeUri,flags) } catch (_:Exception) {}
            val folder=DocumentsContract.buildDocumentUriUsingTree(treeUri,DocumentsContract.getTreeDocumentId(treeUri))
            val bundle=ObjSceneExporter.encode(project) { node -> worldTransform(node) }
            fun writeFile(name:String,mime:String,bytes:ByteArray) {
                val child=DocumentsContract.createDocument(contentResolver,folder,mime,name)
                    ?: throw IllegalStateException("No se pudo crear " + name)
                contentResolver.openOutputStream(child)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("No se pudo escribir " + name)
            }
            writeFile("GemaScene.obj","text/plain",bundle.objText.toByteArray(Charsets.UTF_8))
            writeFile("GemaScene.mtl","text/plain",bundle.mtlText.toByteArray(Charsets.UTF_8))
            bundle.textures.forEach { (name,bytes) ->
                val mime=when(name.substringAfterLast('.').lowercase()) {
                    "jpg","jpeg" -> "image/jpeg"
                    "webp" -> "image/webp"
                    else -> "image/png"
                }
                writeFile(name,mime,bytes)
            }
            toast("Escena OBJ exportada con MTL y " + bundle.textures.size + " texturas.")
        } catch (error:Exception) {
            toast("Error exportando OBJ: " + error.message)
        }
    }

    private fun exportCompleteScene(kind: String) {
        saveKind = if (kind == "glb") "scene_glb" else "scene_gltf"
        val mime = if (kind == "glb") "model/gltf-binary" else "model/gltf+json"
        createDocument(mime, project.name.replace(" ","_") + if (kind == "glb") ".glb" else ".gltf", 107)
    }
    private fun createImageDocument() { saveKind="png"; createDocument("image/png",project.name.replace(" ","_")+".png",103) }
    private fun createDocument(mime:String,name:String,request:Int) {
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type=mime; putExtra(Intent.EXTRA_TITLE,name)
        }
        startActivityForResult(intent,request)
    }

    @Deprecated("Legacy activity result API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(resultCode!=RESULT_OK || data?.data==null) return
        val uri=data.data!!
        when(requestCode) {
            100 -> importFromUri(uri)
            101 -> writeText(uri,ProjectCodec.encode(project),"Proyecto Gema guardado")
            102 -> exportSelected(uri)
            103 -> captureViewport(uri)
            104 -> {
                try {
                    val bytes = readUriBytes(uri,64*1024*1024)
                    val mime = contentResolver.getType(uri) ?: "image/png"
                    val dataUri = ObjMtlImporter.dataUri(bytes, mime)
                    recordUndo()
                    textureTarget?.let { target ->
                        val material=project.scene.nodes.firstOrNull { it.id == target }?.material
                        when(textureSlotTarget) {
                            "BASE_COLOR" -> {
                                project.textureUris[target] = dataUri
                                material?.baseColorTextureUri=dataUri
                            }
                            "NORMAL" -> material?.normalTextureUri=dataUri
                            "METALLIC_ROUGHNESS" -> material?.metallicRoughnessTextureUri=dataUri
                            "OCCLUSION" -> material?.occlusionTextureUri=dataUri
                            "EMISSIVE" -> material?.emissiveTextureUri=dataUri
                        }
                    }
                    toast("Mapa " + textureSlotTarget + " importado y aplicado.")
                    pushSceneToRenderer()
                    openEditor("Materials")
                } catch (error: Exception) { toast("Error cargando textura: " + error.message) }
            }
            105 -> save2DCanvas(uri)
            106 -> loadExternalAssetFolder(uri)
            107 -> exportCompleteSceneTo(uri)
            108 -> exportCompleteObjFolder(uri)
        }
    }
    private fun openAssetsFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, 106)
    }

    private fun resolveExternalAsset(path: String): ByteArray? {
        val normalized = Uri.decode(path).replace('\\', '/').removePrefix("./").trimStart('/')
        return externalAssets[normalized]
            ?: externalAssets[normalized.lowercase()]
            ?: externalAssets[normalized.substringAfterLast('/')]
            ?: externalAssets[normalized.substringAfterLast('/').lowercase()]
    }

    private fun loadExternalAssetFolder(treeUri: Uri) {
        try {
            assetsTreeUri = treeUri
            externalAssets.clear()
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            try { contentResolver.takePersistableUriPermission(treeUri, flags) } catch (_: Exception) {}
            data class Folder(val documentId: String, val path: String)
            val pending = ArrayDeque<Folder>()
            pending.add(Folder(DocumentsContract.getTreeDocumentId(treeUri), ""))
            var loaded = 0
            var totalBytes = 0L
            val maxSingleAsset = 64L * 1024L * 1024L
            val maxFolderBytes = 256L * 1024L * 1024L
            val allowedExtensions = setOf("bin","mtl","png","jpg","jpeg","webp")
            while (pending.isNotEmpty() && loaded < 2500 && totalBytes < maxFolderBytes) {
                val folder = pending.removeFirst()
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folder.documentId)
                contentResolver.query(childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE),
                    null, null, null)?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val typeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext() && loaded < 2500) {
                        val childId = cursor.getString(idColumn)
                        val childName = cursor.getString(nameColumn) ?: continue
                        val mime = cursor.getString(typeColumn) ?: "application/octet-stream"
                        val relative = if (folder.path.isEmpty()) childName else folder.path + "/" + childName
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            pending.add(Folder(childId, relative))
                        } else {
                            val extension = childName.substringAfterLast('.', "").lowercase()
                            val declaredSize = if (sizeColumn >= 0) cursor.getLong(sizeColumn) else -1L
                            if (extension in allowedExtensions && declaredSize <= maxSingleAsset &&
                                (declaredSize < 0L || totalBytes + declaredSize <= maxFolderBytes)) {
                                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                                val bytes = try { readUriBytes(childUri,maxSingleAsset.toInt()) } catch (_:Exception) { null }
                                if (bytes != null && bytes.size.toLong() <= maxSingleAsset &&
                                    totalBytes + bytes.size <= maxFolderBytes) {
                                    externalAssets[relative] = bytes
                                    externalAssets[relative.lowercase()] = bytes
                                    externalAssets[childName] = bytes
                                    externalAssets[childName.lowercase()] = bytes
                                    loaded++
                                    totalBytes += bytes.size
                                }
                            }
                        }
                    }
                }
            }
            toast("Carpeta vinculada: " + loaded + " recursos encontrados")
        } catch (error: Exception) {
            toast("No se pudo leer la carpeta: " + error.message)
        }
    
        val pending = pendingImportUri
        if (pending != null) importFromUri(pending)
}

    private fun importFromUri(uri:Uri) {
        pendingImportUri = uri
        try {
            val name=displayName(uri)
            val bytes=readUriBytes(uri,128*1024*1024)
            if (name.substringAfterLast('.',"asset").equals("gme", true)) {
                recordUndo()
                project=ProjectCodec.decode(String(bytes,Charsets.UTF_8))
                selectedId=project.scene.nodes.firstOrNull()?.id
                toast("Proyecto GME cargado"); openEditor("Scene")
                return
            }
            val imported = AssetImporter.import(name, bytes, ::resolveExternalAsset)
            require(imported.parts.isNotEmpty()) { "El archivo no contiene mallas importables." }
            recordUndo()
            val nodeIdsBySource = mutableMapOf<Int,String>()
            val addedNodes = mutableListOf<Pair<ImportedPart,SceneNode>>()
            imported.parts.forEach { part ->
                val id = UUID.randomUUID().toString()
                val node = SceneNode(id, part.name, part.transform, part.mesh, part.material)
                project.scene.nodes.add(node)
                project.primitiveKinds[id] = "IMPORTED"
                if (part.nodeIndex >= 0 && !nodeIdsBySource.containsKey(part.nodeIndex)) nodeIdsBySource[part.nodeIndex] = id
                addedNodes.add(part to node)
                selectedId = id
            }
            val hierarchyNodes = mutableListOf<Pair<ImportedHierarchyNode,SceneNode>>()
            imported.hierarchyNodes.forEach { hierarchy ->
                if (!nodeIdsBySource.containsKey(hierarchy.sourceNodeIndex)) {
                    val id=UUID.randomUUID().toString()
                    val empty=SceneNode(
                        id,
                        hierarchy.name,
                        hierarchy.transform.copy(
                            position=hierarchy.transform.position.copy(),
                            rotationEuler=hierarchy.transform.rotationEuler.copy(),
                            scale=hierarchy.transform.scale.copy()
                        )
                    )
                    project.scene.nodes.add(empty)
                    project.primitiveKinds[id]="EMPTY"
                    nodeIdsBySource[hierarchy.sourceNodeIndex]=id
                    hierarchyNodes.add(hierarchy to empty)
                    selectedId=id
                }
            }
            project.rigs.addAll(imported.rigs)
            addedNodes.forEach { (part,node) ->
                if (part.rigIndex in imported.rigs.indices) {
                    val rig = imported.rigs[part.rigIndex]
                    if (rig.boundMeshId == null) rig.boundMeshId = node.id
                    if (node.id !in rig.boundMeshIds) rig.boundMeshIds.add(node.id)
                }
            }
            project.scene.cameras.addAll(imported.cameras)
            project.lights.addAll(imported.lights)
            imported.rigs.forEach { rig ->
                val boneProxyIds = MutableList(rig.bones.size) { "" }
                rig.bones.forEachIndexed { boneIndex,bone ->
                    val existingId=nodeIdsBySource[bone.sourceNodeIndex]
                    val existing=existingId?.let { sourceId -> project.scene.nodes.firstOrNull { it.id==sourceId } }
                    val reusable=existing != null && existing.mesh == null
                    val id=if(reusable) existing!!.id else UUID.randomUUID().toString()
                    val transform=bone.restTransform.copy(
                        position=bone.restTransform.position.copy(),
                        rotationEuler=bone.restTransform.rotationEuler.copy(),
                        scale=bone.restTransform.scale.copy()
                    )
                    if(reusable) {
                        existing!!.name=rig.name + " / " + bone.name
                        existing.transform=transform
                        existing.mesh=boneSegmentMesh(bone.tail)
                        existing.material=MaterialData("Bone",Vec3(0.98f,0.55f,0.22f))
                        existing.parentId=null
                    } else {
                        project.scene.nodes.add(SceneNode(id,rig.name + " / " + bone.name,transform,
                            boneSegmentMesh(bone.tail),MaterialData("Bone",Vec3(0.98f,0.55f,0.22f))))
                    }
                    project.primitiveKinds[id]="BONE_PROXY"
                    boneProxyIds[boneIndex]=id
                    bone.proxyNodeId=id
                    if(bone.sourceNodeIndex>=0) nodeIdsBySource[bone.sourceNodeIndex]=id
                }
                rig.bones.forEachIndexed { boneIndex,bone ->
                    val parentId=boneProxyIds.getOrNull(bone.parentIndex)?.takeIf { it.isNotBlank() }
                    if(parentId!=null) {
                        project.scene.nodes.firstOrNull { it.id==boneProxyIds[boneIndex] }?.parentId=parentId
                    }
                }
            }
            addedNodes.forEach { (part,node) ->
                if (part.parentNodeIndex >= 0) {
                    val parentNode = nodeIdsBySource[part.parentNodeIndex]
                    if (parentNode != null && parentNode != node.id) node.parentId = parentNode
                }
            }
            hierarchyNodes.forEach { (hierarchy,node) ->
                if (hierarchy.parentNodeIndex >= 0) {
                    val parentNode=nodeIdsBySource[hierarchy.parentNodeIndex]
                    if (parentNode != null && parentNode != node.id) node.parentId=parentNode
                }
            }
            imported.animations.forEach { importedClip ->
                val mapped = AnimationClip(importedClip.name, importedClip.duration)
                importedClip.tracks.forEach { sourceTrack ->
                    val sourceIndex = sourceTrack.nodeId.substringAfter("gltfNode:", "").toIntOrNull()
                    val targetId = sourceIndex?.let { nodeIdsBySource[it] }
                    if (targetId != null) mapped.tracks.add(AnimationTrack(targetId, sourceTrack.keys.toMutableList()))
                }
                if (mapped.tracks.isNotEmpty()) project.scene.animations.add(mapped)
            }
            pushSceneToRenderer()
            toast("Importados " + imported.parts.size + " mallas, " + hierarchyNodes.size + " nodos y " + imported.rigs.size + " armatures")
            openEditor(if (imported.rigs.isNotEmpty()) "Rig" else "Scene")
        } catch(e:Exception) {
            AlertDialog.Builder(this).setTitle("No se pudo importar").setMessage(e.message ?: "Formato no compatible.")
                .setPositiveButton("Entendido",null).show()
        }
    }
    private fun exportCompleteSceneTo(uri: Uri) {
        try {
            val bytes = GltfSceneExporter.encode(project, saveKind == "scene_glb")
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("No se pudo escribir el proyecto exportado.")
            toast("Escena completa exportada correctamente")
        } catch (error: Exception) {
            toast("Error exportando escena: " + error.message)
        }
    }

    private fun exportSelected(uri:Uri) {
        try {
            val node=selectedNode() ?: error("No hay malla seleccionada.")
            val mesh=project.meshForExport(node)
            val bytes=when(saveKind) {
                "obj" -> ObjCodec.encode(mesh).toByteArray(Charsets.UTF_8)
                "gltf" -> GltfCodec.encode(mesh,false)
                "stl" -> StlCodec.encode(mesh).toByteArray(Charsets.UTF_8)
                "ply" -> PlyCodec.encode(mesh).toByteArray(Charsets.UTF_8)
                else -> GltfCodec.encode(mesh,true)
            }
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("No se pudo escribir el archivo.")
            toast("Exportación ."+saveKind+" terminada")
        } catch(e:Exception) { toast("Error exportando: "+e.message) }
    }
    private fun writeText(uri:Uri,value:String,message:String) {
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(value.toByteArray(Charsets.UTF_8)) } ?: error("No se pudo guardar.")
            toast(message)
        } catch(e:Exception) { toast("Error guardando: "+e.message) }
    }
    private fun captureViewport(uri:Uri) {
        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.O) { toast("La captura necesita Android 8 o posterior."); return }
        val bitmap=Bitmap.createBitmap(max(1,glView.width),max(1,glView.height),Bitmap.Config.ARGB_8888)
        PixelCopy.request(glView,bitmap,{ result ->
            if(result==PixelCopy.SUCCESS) {
                try { contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; toast("Captura PNG guardada") }
                catch(e:Exception) { toast("Error de captura: "+e.message) }
            } else toast("No se pudo capturar el visor (código "+result+")")
            bitmap.recycle()
        },handler)
    }
    private fun save2DCanvas(uri: Uri) {
        val view = sketchCanvas ?: run { toast("Abre primero el lienzo 2D."); return }
        val bitmap = Bitmap.createBitmap(max(1, view.width), max(1, view.height), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        try {
            contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            toast("Lienzo 2D exportado como PNG")
        } catch (error: Exception) {
            toast("Error exportando lienzo: " + error.message)
        } finally {
            bitmap.recycle()
        }
    }

    private fun readUriBytes(uri:Uri,maxBytes:Int):ByteArray {
        require(maxBytes>0) { "Límite de lectura inválido." }
        val output=java.io.ByteArrayOutputStream(minOf(maxBytes,64*1024))
        val input=contentResolver.openInputStream(uri) ?: error("No se pudo abrir el archivo.")
        input.use { stream ->
            val buffer=ByteArray(64*1024)
            var total=0
            while(true) {
                val count=stream.read(buffer)
                if(count<0) break
                total+=count
                require(total<=maxBytes) {
                    "El archivo supera el límite de " + (maxBytes/(1024*1024)) + " MB para importación móvil."
                }
                output.write(buffer,0,count)
            }
        }
        return output.toByteArray()
    }

    private fun displayName(uri:Uri):String {
        var name=uri.lastPathSegment ?: "asset"
        contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if(it.moveToFirst()) name=it.getString(0) ?: name
        }
        return name
    }
    override fun onPause() {
        stopTasks()
        saveAutosave()
        super.onPause()
        if(::glView.isInitialized) glView.onPause()
    }
    override fun onResume() { super.onResume(); if(::glView.isInitialized && editorOpen) glView.onResume() }
}

private class GemaRenderer : GLSurfaceView.Renderer {
    @Volatile var items:List<RenderItem> = emptyList()
    @Volatile var lights:List<EditorLight> = emptyList()
    @Volatile var effects:RenderEffects = RenderEffects()
    private var program=0
    private val projection=FloatArray(16)
    private val view=FloatArray(16)
    private val model=FloatArray(16)
    private val viewModel=FloatArray(16)
    private val mvp=FloatArray(16)
    @Volatile private var yaw=38f
    @Volatile private var pitch=22f
    @Volatile private var distance=8f
    @Volatile private var fieldOfView=45f
    @Volatile private var nearClip=0.1f
    @Volatile private var farClip=150f
    @Volatile private var target=Vec3()
    private var grid:FloatBuffer?=null
    private data class Cache(val source:FloatArray,val buffer:FloatBuffer,val count:Int)
    private val meshes=HashMap<String,Cache>()
    private val wireMeshes=HashMap<String,Cache>()
    private val normalMeshes=HashMap<String,Cache>()
    private val tangentMeshes=HashMap<String,Cache>()
    private val textures=LinkedHashMap<String,Int>()
    private var viewportWidth=1f
    private var viewportHeight=1f
    private var shaderError="Shader inválido"
    private var lineProgram=0
    private var gridVertexCount=0
    private var maxTextureSize=2048
    private var fragmentSource=ShaderLibrary.DEFAULT_FRAGMENT
    private val uvMeshes=HashMap<String,Cache>()
    private val studioLights=listOf(
        EditorLight("Studio Key","DIRECTIONAL",Vec3(-0.45f,0.82f,0.62f),Vec3(1f,0.91f,0.78f),1.55f),
        EditorLight("Studio Fill","DIRECTIONAL",Vec3(0.62f,0.32f,-0.72f),Vec3(0.48f,0.68f,1f),0.65f)
    )

    override fun onSurfaceCreated(gl:GL10?, config:EGLConfig?) {
        GLES20.glClearColor(0.035f,0.047f,0.065f,1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val textureLimit=IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE,textureLimit,0)
        maxTextureSize=textureLimit[0].coerceAtLeast(512)
        textures.clear()
        meshes.clear(); wireMeshes.clear(); normalMeshes.clear(); tangentMeshes.clear(); uvMeshes.clear()
        val gridData=gridVertices()
        grid=makeBuffer(gridData)
        gridVertexCount=gridData.size/3
        program=createProgram(fragmentSource)
        lineProgram=createLineProgram()
    }

    override fun onSurfaceChanged(gl:GL10?, width:Int, height:Int) {
        viewportWidth=width.coerceAtLeast(1).toFloat()
        viewportHeight=height.coerceAtLeast(1).toFloat()
        GLES20.glViewport(0,0,width.coerceAtLeast(1),height.coerceAtLeast(1))
        Matrix.perspectiveM(projection,0,fieldOfView,viewportWidth/viewportHeight,nearClip,farClip)
    }

    override fun onDrawFrame(gl:GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if(program==0) {
            program=createProgram(fragmentSource)
            if(program==0) return
        }
        val yawRad=Math.toRadians(yaw.toDouble())
        val pitchRad=Math.toRadians(pitch.toDouble())
        val eye=Vec3(
            target.x+distance*kotlin.math.cos(pitchRad).toFloat()*kotlin.math.sin(yawRad).toFloat(),
            target.y+distance*kotlin.math.sin(pitchRad).toFloat(),
            target.z+distance*kotlin.math.cos(pitchRad).toFloat()*kotlin.math.cos(yawRad).toFloat()
        )
        Matrix.setLookAtM(view,0,eye.x,eye.y,eye.z,target.x,target.y,target.z,0f,1f,0f)
        Matrix.perspectiveM(projection,0,fieldOfView,viewportWidth/viewportHeight,nearClip,farClip)
        drawGrid()
        pruneMeshCaches()
        val opaque=items.filter { it.alphaMode!="BLEND" && it.alpha>=0.999f }
        val transparent=items.filter { it.alphaMode=="BLEND" || it.alpha<0.999f }
            .sortedByDescending { item ->
                val dx=item.position.x-eye.x; val dy=item.position.y-eye.y; val dz=item.position.z-eye.z
                dx*dx+dy*dy+dz*dz
            }
        opaque.forEach { drawItem(it,eye) }
        if(transparent.isNotEmpty()) {
            GLES20.glDepthMask(false)
            transparent.forEach { drawItem(it,eye) }
            GLES20.glDepthMask(true)
        }
    }

    fun orbit(dx:Float,dy:Float) { yaw+=dx*0.45f; pitch=(pitch+dy*0.35f).coerceIn(-80f,80f) }
    fun zoom(factor:Float) {
        val safeFactor=factor.coerceIn(0.5f,2f)
        distance=(distance/safeFactor).coerceIn(0.25f,500f)
    }
    fun setCameraTarget(v:Vec3) { target=v.copy() }
    fun focusOn(center:Vec3,boundsRadius:Float) {
        target=center.copy()
        val halfFov=Math.toRadians(fieldOfView.toDouble()/2.0)
        val fitDistance=(boundsRadius.coerceAtLeast(0.1f)*1.35f/kotlin.math.tan(halfFov).toFloat())
        distance=fitDistance.coerceIn(0.5f,500f)
    }
    fun setCameraSettings(fov:Float,near:Float,far:Float) {
        fieldOfView=fov.coerceIn(15f,110f)
        nearClip=near.coerceAtLeast(0.001f)
        farClip=far.coerceAtLeast(nearClip+1f)
    }
    fun setViewPreset(preset: String) {
        when (preset) {
            "Front" -> { yaw=0f; pitch=0f; distance=8f }
            "Side" -> { yaw=90f; pitch=0f; distance=8f }
            "Top" -> { yaw=0f; pitch=82f; distance=8f }
            else -> { yaw=38f; pitch=22f; distance=8f }
        }
    }
    fun pan(dx:Float,dy:Float) {
        val yawRad=Math.toRadians(yaw.toDouble())
        val pitchRad=Math.toRadians(pitch.toDouble())
        val right=Vec3(kotlin.math.cos(yawRad).toFloat(),0f,-kotlin.math.sin(yawRad).toFloat())
        val up=Vec3(-kotlin.math.sin(pitchRad).toFloat()*kotlin.math.sin(yawRad).toFloat(),
            kotlin.math.cos(pitchRad).toFloat(),
            -kotlin.math.sin(pitchRad).toFloat()*kotlin.math.cos(yawRad).toFloat())
        val scale=distance/viewportHeight.coerceAtLeast(1f)*1.6f
        target=target + right*(-dx*scale) + up*(dy*scale)
    }

    fun projectPoint(transform: Transform, width: Float, height: Float): Pair<Float,Float>? {
        if (width <= 0f || height <= 0f) return null
        val yawRad=Math.toRadians(yaw.toDouble())
        val pitchRad=Math.toRadians(pitch.toDouble())
        val cx=target.x+distance*kotlin.math.cos(pitchRad).toFloat()*kotlin.math.sin(yawRad).toFloat()
        val cy=target.y+distance*kotlin.math.sin(pitchRad).toFloat()
        val cz=target.z+distance*kotlin.math.cos(pitchRad).toFloat()*kotlin.math.cos(yawRad).toFloat()
        var fx=target.x-cx; var fy=target.y-cy; var fz=target.z-cz
        val fl=kotlin.math.sqrt(fx*fx+fy*fy+fz*fz).coerceAtLeast(0.0001f)
        fx/=fl; fy/=fl; fz/=fl
        var rx=-fz; var rz=fx
        val rl=kotlin.math.sqrt(rx*rx+rz*rz).coerceAtLeast(0.0001f)
        rx/=rl; rz/=rl
        val ux= -rz*fy
        val uy= rz*fx-rx*fz
        val uz= rx*fy
        val px=transform.position.x-cx; val py=transform.position.y-cy; val pz=transform.position.z-cz
        val depth=px*fx+py*fy+pz*fz
        if (depth <= 0.1f) return null
        val tangent=kotlin.math.tan(Math.toRadians(fieldOfView.toDouble()/2.0)).toFloat()
        val aspect=width/height
        val nx=(px*rx+py*0f+pz*rz)/(depth*tangent*aspect)
        val ny=(px*ux+py*uy+pz*uz)/(depth*tangent)
        return Pair((nx+1f)*0.5f*width,(1f-ny)*0.5f*height)
    }

    fun projectAxes(transform: Transform, width: Float, height: Float, local: Boolean): List<GizmoAxis>? {
        val start=projectPoint(transform,width,height) ?: return null
        val basis = listOf(Vec3(1f,0f,0f),Vec3(0f,1f,0f),Vec3(0f,0f,1f))
        val rotation=FloatArray(16)
        Matrix.setIdentityM(rotation,0)
        if (local) {
            Matrix.rotateM(rotation,0,transform.rotationEuler.x,1f,0f,0f)
            Matrix.rotateM(rotation,0,transform.rotationEuler.y,0f,1f,0f)
            Matrix.rotateM(rotation,0,transform.rotationEuler.z,0f,0f,1f)
        }
        return basis.map { axis ->
            val endpoint = if (local) {
                val out=FloatArray(4)
                Matrix.multiplyMV(out,0,rotation,0,floatArrayOf(axis.x,axis.y,axis.z,0f),0)
                Vec3(out[0],out[1],out[2])
            } else axis
            val end=projectPoint(Transform(transform.position+endpoint*1.25f,
                transform.rotationEuler,transform.scale),width,height) ?: return null
            GizmoAxis(start.first,start.second,end.first,end.second)
        }
    }

    fun pickFace(x:Float,y:Float,width:Float,height:Float):Int? {
        val selected=items.firstOrNull { it.selected } ?: return null
        if(width<=0f || height<=0f) return null
        var nearest:Int?=null
        var best=48f*48f
        for(face in 0 until selected.vertices.size/9) {
            val points=mutableListOf<Pair<Float,Float>>()
            for(corner in 0..2) {
                val offset=(face*3+corner)*3
                val local=Vec3(selected.vertices[offset],selected.vertices[offset+1],selected.vertices[offset+2])
                val world=transformPointForPick(local,Transform(selected.position,selected.rotation,selected.scale))
                val screen=projectPoint(Transform(position=world),width,height) ?: continue
                points.add(screen)
            }
            if(points.size!=3) continue
            val centerX=(points[0].first+points[1].first+points[2].first)/3f
            val centerY=(points[0].second+points[1].second+points[2].second)/3f
            val dx=centerX-x; val dy=centerY-y
            val distanceSquared=dx*dx+dy*dy
            if(distanceSquared<best) {
                best=distanceSquared
                nearest=face
            }
        }
        return nearest
    }

    fun pickVertex(x:Float,y:Float,width:Float,height:Float):Int? {
        val selected=items.firstOrNull { it.selected } ?: return null
        if(width<=0f || height<=0f) return null
        var nearest:Int?=null
        var best=26f*26f
        val visited=hashSetOf<Int>()
        for(i in selected.sourceVertexIndices.indices) {
            val sourceIndex=selected.sourceVertexIndices[i]
            if(!visited.add(sourceIndex)) continue
            val offset=i*3
            if(offset+2>=selected.vertices.size) continue
            val local=Vec3(selected.vertices[offset],selected.vertices[offset+1],selected.vertices[offset+2])
            val transform=Transform(
                position=selected.position,
                rotationEuler=selected.rotation,
                scale=selected.scale
            )
            val world=transformPointForPick(local,transform)
            val screen=projectPoint(Transform(position=world),width,height) ?: continue
            val dx=screen.first-x; val dy=screen.second-y
            val distanceSquared=dx*dx+dy*dy
            if(distanceSquared<best) {
                best=distanceSquared
                nearest=sourceIndex
            }
        }
        return nearest
    }

    private fun transformPointForPick(point:Vec3,transform:Transform):Vec3 {
        val model=FloatArray(16)
        Matrix.setIdentityM(model,0)
        Matrix.translateM(model,0,transform.position.x,transform.position.y,transform.position.z)
        Matrix.rotateM(model,0,transform.rotationEuler.x,1f,0f,0f)
        Matrix.rotateM(model,0,transform.rotationEuler.y,0f,1f,0f)
        Matrix.rotateM(model,0,transform.rotationEuler.z,0f,0f,1f)
        Matrix.scaleM(model,0,transform.scale.x,transform.scale.y,transform.scale.z)
        val output=FloatArray(4)
        Matrix.multiplyMV(output,0,model,0,floatArrayOf(point.x,point.y,point.z,1f),0)
        return Vec3(output[0],output[1],output[2])
    }

    private fun rayFromScreen(x:Float,y:Float,width:Float,height:Float):Pair<Vec3,Vec3>? {
        if(width<=0f || height<=0f) return null
        val yawRad=Math.toRadians(yaw.toDouble())
        val pitchRad=Math.toRadians(pitch.toDouble())
        val origin=Vec3(
            target.x+distance*kotlin.math.cos(pitchRad).toFloat()*kotlin.math.sin(yawRad).toFloat(),
            target.y+distance*kotlin.math.sin(pitchRad).toFloat(),
            target.z+distance*kotlin.math.cos(pitchRad).toFloat()*kotlin.math.cos(yawRad).toFloat()
        )
        val forward=Vec3(target.x-origin.x,target.y-origin.y,target.z-origin.z)
        val fl=kotlin.math.sqrt(forward.x*forward.x+forward.y*forward.y+forward.z*forward.z).coerceAtLeast(0.0001f)
        forward.x/=fl;forward.y/=fl;forward.z/=fl
        var right=Vec3(-forward.z,0f,forward.x)
        val rl=kotlin.math.sqrt(right.x*right.x+right.z*right.z).coerceAtLeast(0.0001f)
        right.x/=rl;right.z/=rl
        val up=Vec3(
            right.y*forward.z-right.z*forward.y,
            right.z*forward.x-right.x*forward.z,
            right.x*forward.y-right.y*forward.x
        )
        val aspect=width/height
        val tangent=kotlin.math.tan(Math.toRadians(fieldOfView.toDouble()/2.0)).toFloat()
        val nx=(2f*x/width-1f)*aspect*tangent
        val ny=(1f-2f*y/height)*tangent
        val direction=Vec3(
            forward.x+right.x*nx+up.x*ny,
            forward.y+right.y*nx+up.y*ny,
            forward.z+right.z*nx+up.z*ny
        )
        val length=kotlin.math.sqrt(direction.x*direction.x+direction.y*direction.y+direction.z*direction.z).coerceAtLeast(0.0001f)
        direction.x/=length;direction.y/=length;direction.z/=length
        return Pair(origin,direction)
    }

    private fun pickWorldVertex(item:RenderItem,offset:Int):Vec3 {
        val local=Vec3(item.vertices[offset],item.vertices[offset+1],item.vertices[offset+2])
        val transform=Transform(item.position,item.rotation,item.scale)
        return transformPointForPick(local,transform)
    }

    private fun rayTriangle(origin:Vec3,direction:Vec3,a:Vec3,b:Vec3,c:Vec3):Float? {
        val edge1=Vec3(b.x-a.x,b.y-a.y,b.z-a.z)
        val edge2=Vec3(c.x-a.x,c.y-a.y,c.z-a.z)
        val h=Vec3(direction.y*edge2.z-direction.z*edge2.y,
            direction.z*edge2.x-direction.x*edge2.z,
            direction.x*edge2.y-direction.y*edge2.x)
        val determinant=edge1.x*h.x+edge1.y*h.y+edge1.z*h.z
        if(kotlin.math.abs(determinant)<0.000001f) return null
        val inverse=1f/determinant
        val s=Vec3(origin.x-a.x,origin.y-a.y,origin.z-a.z)
        val u=(s.x*h.x+s.y*h.y+s.z*h.z)*inverse
        if(u<0f || u>1f) return null
        val q=Vec3(s.y*edge1.z-s.z*edge1.y,s.z*edge1.x-s.x*edge1.z,s.x*edge1.y-s.y*edge1.x)
        val v=(direction.x*q.x+direction.y*q.y+direction.z*q.z)*inverse
        if(v<0f || u+v>1f) return null
        val distance=(edge2.x*q.x+edge2.y*q.y+edge2.z*q.z)*inverse
        return distance.takeIf { it>0.001f }
    }

    fun pick(x: Float, y: Float, width: Float, height: Float): String? {
        val ray=rayFromScreen(x,y,width,height) ?: return null
        var nearest=Float.MAX_VALUE
        var selected:String?=null
        items.forEach { item ->
            if(item.vertices.size<9) return@forEach
            for(offset in 0 until item.vertices.size-8 step 9) {
                val a=pickWorldVertex(item,offset)
                val b=pickWorldVertex(item,offset+3)
                val c=pickWorldVertex(item,offset+6)
                val hit=rayTriangle(ray.first,ray.second,a,b,c) ?: continue
                if(hit<nearest) { nearest=hit;selected=item.id }
            }
        }
        return selected
    }

    fun applyFragmentShader(source:String):String? {
        val next=createProgram(source)
        if(next==0) return shaderError
        val old=program; program=next; fragmentSource=source
        if(old!=0) GLES20.glDeleteProgram(old)
        return null
    }

    private fun createLineProgram():Int {
        val vertex="attribute vec3 aPosition; uniform mat4 uMvp; void main(){ gl_Position=uMvp*vec4(aPosition,1.0); }"
        val fragment="precision mediump float; uniform vec4 uColor; void main(){ gl_FragColor=uColor; }"
        val vs=compile(GLES20.GL_VERTEX_SHADER,vertex)
        val fs=compile(GLES20.GL_FRAGMENT_SHADER,fragment)
        if(vs==0 || fs==0) return 0
        val candidate=GLES20.glCreateProgram()
        GLES20.glAttachShader(candidate,vs); GLES20.glAttachShader(candidate,fs); GLES20.glLinkProgram(candidate)
        val status=IntArray(1); GLES20.glGetProgramiv(candidate,GLES20.GL_LINK_STATUS,status,0)
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs)
        if(status[0]==0) { shaderError=GLES20.glGetProgramInfoLog(candidate); GLES20.glDeleteProgram(candidate); return 0 }
        return candidate
    }

    private fun pruneMeshCaches() {
        if(meshes.size<=items.size+8 && wireMeshes.size<=items.size+8 &&
            normalMeshes.size<=items.size+8 && tangentMeshes.size<=items.size+8 && uvMeshes.size<=items.size+8) return
        val activeIds=items.mapTo(hashSetOf()) { it.id }
        meshes.keys.retainAll(activeIds)
        wireMeshes.keys.retainAll(activeIds)
        normalMeshes.keys.retainAll(activeIds)
        tangentMeshes.keys.retainAll(activeIds)
        uvMeshes.keys.retainAll(activeIds)
    }

    private fun cachedBuffer(cache:HashMap<String,Cache>,key:String,values:FloatArray,stride:Int):FloatBuffer {
        val old=cache[key]
        if(old!=null && old.source===values) return old.buffer.apply { position(0) }
        val buffer=makeBuffer(values)
        cache[key]=Cache(values,buffer,if(stride>0) values.size/stride else values.size)
        return buffer
    }

    private fun matrixFor(item:RenderItem):FloatArray {
        Matrix.setIdentityM(model,0)
        Matrix.translateM(model,0,item.position.x,item.position.y,item.position.z)
        Matrix.rotateM(model,0,item.rotation.x,1f,0f,0f)
        Matrix.rotateM(model,0,item.rotation.y,0f,1f,0f)
        Matrix.rotateM(model,0,item.rotation.z,0f,0f,1f)
        Matrix.scaleM(model,0,item.scale.x,item.scale.y,item.scale.z)
        Matrix.multiplyMM(viewModel,0,view,0,model,0)
        Matrix.multiplyMM(mvp,0,projection,0,viewModel,0)
        return mvp
    }

    private fun drawGrid() {
        val buffer=grid ?: return
        if(lineProgram==0) lineProgram=createLineProgram()
        if(lineProgram==0) return
        val vp=FloatArray(16)
        Matrix.multiplyMM(vp,0,projection,0,view,0)
        GLES20.glUseProgram(lineProgram)
        val position=GLES20.glGetAttribLocation(lineProgram,"aPosition")
        val matrix=GLES20.glGetUniformLocation(lineProgram,"uMvp")
        val color=GLES20.glGetUniformLocation(lineProgram,"uColor")
        GLES20.glUniformMatrix4fv(matrix,1,false,vp,0)
        GLES20.glUniform4f(color,0.20f,0.24f,0.29f,0.75f)
        GLES20.glEnableVertexAttribArray(position)
        buffer.position(0)
        GLES20.glVertexAttribPointer(position,3,GLES20.GL_FLOAT,false,0,buffer)
        GLES20.glLineWidth(1f)
        GLES20.glDrawArrays(GLES20.GL_LINES,0,gridVertexCount)
        GLES20.glDisableVertexAttribArray(position)
    }

    private fun textureId(uri:String?):Int {
        if(uri.isNullOrBlank()) return 0
        textures[uri]?.let { return it }
        val encoded=uri.substringAfter("base64,", "")
        if(encoded.isBlank()) return 0
        val bytes=try { Base64.decode(encoded,Base64.DEFAULT) } catch (_:Exception) { return 0 }
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
        if(options.outWidth<=0 || options.outHeight<=0) return 0
        var sample=1
        while(options.outWidth/sample>maxTextureSize || options.outHeight/sample>maxTextureSize) sample*=2
        options.inJustDecodeBounds=false
        options.inSampleSize=sample
        val bitmap=try { BitmapFactory.decodeByteArray(bytes,0,bytes.size,options) } catch (_:Exception) { null } ?: return 0
        val ids=IntArray(1)
        GLES20.glGenTextures(1,ids,0)
        val id=ids[0]
        if(id==0) { bitmap.recycle(); return 0 }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id)
        val powerOfTwo=(bitmap.width and (bitmap.width-1))==0 && (bitmap.height and (bitmap.height-1))==0
        val wrapMode=if(powerOfTwo) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        val minFilter=if(powerOfTwo) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,minFilter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,wrapMode)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,wrapMode)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0)
        if(powerOfTwo) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,0)
        bitmap.recycle()
        textures[uri]=id
        if(textures.size>32) {
            val oldest=textures.keys.firstOrNull { it!=uri }
            if(oldest!=null) {
                val oldId=textures.remove(oldest)
                if(oldId!=null) GLES20.glDeleteTextures(1,intArrayOf(oldId),0)
            }
        }
        return id
    }

    private fun bindMap(programId:Int,uniform:String,useUniform:String,uri:String?,unit:Int) {
        val id=textureId(uri)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id)
        val sampler=GLES20.glGetUniformLocation(programId,uniform)
        if(sampler>=0) GLES20.glUniform1i(sampler,unit)
        val enabled=GLES20.glGetUniformLocation(programId,useUniform)
        if(enabled>=0) GLES20.glUniform1f(enabled,if(id!=0) 1f else 0f)
    }

    private fun drawItem(item:RenderItem,eye:Vec3) {
        if(item.vertices.size<9 || program==0) return
        val matrix=matrixFor(item)
        GLES20.glUseProgram(program)
        val aPosition=GLES20.glGetAttribLocation(program,"aPosition")
        val aNormal=GLES20.glGetAttribLocation(program,"aNormal")
        val aTangent=GLES20.glGetAttribLocation(program,"aTangent")
        val aUv=GLES20.glGetAttribLocation(program,"aTexCoord")
        val positionBuffer=cachedBuffer(meshes,item.id,item.vertices,3)
        val normalBuffer=cachedBuffer(normalMeshes,item.id,item.normals,3)
        val tangentBuffer=cachedBuffer(tangentMeshes,item.id,item.tangents,4)
        val uvBuffer=cachedBuffer(uvMeshes,item.id,item.texCoords,2)
        fun attribute(location:Int,size:Int,buffer:FloatBuffer) {
            if(location>=0) {
                buffer.position(0)
                GLES20.glEnableVertexAttribArray(location)
                GLES20.glVertexAttribPointer(location,size,GLES20.GL_FLOAT,false,0,buffer)
            }
        }
        attribute(aPosition,3,positionBuffer)
        attribute(aNormal,3,normalBuffer)
        attribute(aTangent,4,tangentBuffer)
        attribute(aUv,2,uvBuffer)
        val modelLocation=GLES20.glGetUniformLocation(program,"uModel")
        val mvpLocation=GLES20.glGetUniformLocation(program,"uMvp")
        val normalLocation=GLES20.glGetUniformLocation(program,"uNormalMatrix")
        if(modelLocation>=0) GLES20.glUniformMatrix4fv(modelLocation,1,false,model,0)
        if(mvpLocation>=0) GLES20.glUniformMatrix4fv(mvpLocation,1,false,matrix,0)
        val inverseNormalMatrix=FloatArray(16)
        val normalMatrix=FloatArray(16)
        if(Matrix.invertM(inverseNormalMatrix,0,model,0)) Matrix.transposeM(normalMatrix,0,inverseNormalMatrix,0)
        else Matrix.setIdentityM(normalMatrix,0)
        if(normalLocation>=0) GLES20.glUniformMatrix4fv(normalLocation,1,false,normalMatrix,0)
        val color=GLES20.glGetUniformLocation(program,"uColor")
        if(color>=0) GLES20.glUniform4f(color,item.color.x,item.color.y,item.color.z,item.alpha)
        fun uniform1(name:String,value:Float) {
            val location=GLES20.glGetUniformLocation(program,name)
            if(location>=0) GLES20.glUniform1f(location,value)
        }
        fun uniform3(name:String,value:Vec3) {
            val location=GLES20.glGetUniformLocation(program,name)
            if(location>=0) GLES20.glUniform3f(location,value.x,value.y,value.z)
        }
        uniform1("uRoughness",item.roughness)
        uniform1("uMetallic",item.metallic)
        uniform1("uNormalScale",item.normalScale)
        uniform3("uEmissive",item.emissive)
        uniform1("uAlphaMode",if(item.alphaMode=="MASK") 1f else 0f)
        uniform1("uAlphaCutoff",item.alphaCutoff)
        uniform3("uCameraPosition",eye)
        val viewport=GLES20.glGetUniformLocation(program,"uViewport")
        if(viewport>=0) GLES20.glUniform2f(viewport,viewportWidth,viewportHeight)
        val activeLights=if(lights.isEmpty()) studioLights else lights.take(4)
        val lightCount=activeLights.size
        val countLocation=GLES20.glGetUniformLocation(program,"uLightCount")
        if(countLocation>=0) GLES20.glUniform1i(countLocation,lightCount)
        if(lightCount>0) {
            val positions=FloatArray(lightCount*3); val colors=FloatArray(lightCount*3)
            val intensities=FloatArray(lightCount); val types=FloatArray(lightCount)
            for(i in 0 until lightCount) {
                val light=activeLights[i]
                positions[i*3]=light.position.x; positions[i*3+1]=light.position.y; positions[i*3+2]=light.position.z
                colors[i*3]=light.color.x; colors[i*3+1]=light.color.y; colors[i*3+2]=light.color.z
                intensities[i]=light.intensity
                types[i]=if(light.kind=="DIRECTIONAL") 0f else 1f
            }
            val p=GLES20.glGetUniformLocation(program,"uLightPosition[0]")
            val col=GLES20.glGetUniformLocation(program,"uLightColor[0]")
            val intensity=GLES20.glGetUniformLocation(program,"uLightIntensity[0]")
            val type=GLES20.glGetUniformLocation(program,"uLightType[0]")
            if(p>=0) GLES20.glUniform3fv(p,lightCount,positions,0)
            if(col>=0) GLES20.glUniform3fv(col,lightCount,colors,0)
            if(intensity>=0) GLES20.glUniform1fv(intensity,lightCount,intensities,0)
            if(type>=0) GLES20.glUniform1fv(type,lightCount,types,0)
        }
        val finalPreview = item.displayMode == "RENDERED"
        uniform1("uFogEnabled",if(finalPreview && effects.fog) 1f else 0f)
        uniform1("uFogDensity",0.035f)
        uniform3("uFogColor",Vec3(0.10f,0.12f,0.15f))
        uniform1("uVignetteEnabled",if(finalPreview && effects.vignette) 1f else 0f)
        uniform1("uVignetteStrength",0.55f)
        val useMaterialMaps = item.displayMode == "MATERIAL" || item.displayMode == "RENDERED"
        bindMap(program,"uTexture","uUseTexture",if(useMaterialMaps) item.textureUri else null,0)
        bindMap(program,"uNormalTexture","uUseNormalTexture",if(useMaterialMaps) item.normalTextureUri else null,1)
        bindMap(program,"uMetallicRoughnessTexture","uUseMetallicRoughnessTexture",if(useMaterialMaps) item.metallicRoughnessTextureUri else null,2)
        bindMap(program,"uOcclusionTexture","uUseOcclusionTexture",if(useMaterialMaps) item.occlusionTextureUri else null,3)
        bindMap(program,"uEmissiveTexture","uUseEmissiveTexture",if(useMaterialMaps) item.emissiveTextureUri else null,4)
        if(item.displayMode != "WIREFRAME") {
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,item.vertices.size/3)
        }
        for(location in intArrayOf(aPosition,aNormal,aTangent,aUv)) if(location>=0) GLES20.glDisableVertexAttribArray(location)
        for(unit in 0..4) { GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,0) }
        if(item.wireframe || item.displayMode == "WIREFRAME" || (item.selected && item.outlines)) {
            val colorLine=if(item.selected) floatArrayOf(1f,0.58f,0.16f,1f) else floatArrayOf(0.55f,0.62f,0.72f,0.95f)
            drawLines(item.id,item.wireVertices,model,colorLine)
        }
    }

    private fun drawLines(key:String,values:FloatArray,modelMatrix:FloatArray,color:FloatArray) {
        if(values.isEmpty() || lineProgram==0) return
        val vp=FloatArray(16); val local=FloatArray(16)
        Matrix.multiplyMM(local,0,view,0,modelMatrix,0)
        Matrix.multiplyMM(vp,0,projection,0,local,0)
        val buffer=cachedBuffer(wireMeshes,key,values,3)
        GLES20.glUseProgram(lineProgram)
        val position=GLES20.glGetAttribLocation(lineProgram,"aPosition")
        val mvpLocation=GLES20.glGetUniformLocation(lineProgram,"uMvp")
        val colorLocation=GLES20.glGetUniformLocation(lineProgram,"uColor")
        if(mvpLocation>=0) GLES20.glUniformMatrix4fv(mvpLocation,1,false,vp,0)
        if(colorLocation>=0) GLES20.glUniform4fv(colorLocation,1,color,0)
        GLES20.glEnableVertexAttribArray(position)
        buffer.position(0)
        GLES20.glVertexAttribPointer(position,3,GLES20.GL_FLOAT,false,0,buffer)
        GLES20.glLineWidth(if(color[0]>0.9f) 2.2f else 1f)
        GLES20.glDrawArrays(GLES20.GL_LINES,0,values.size/3)
        GLES20.glDisableVertexAttribArray(position)
    }

    private fun createProgram(fragment:String):Int {
        val vertex="""
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            attribute vec4 aTangent;
            attribute vec2 aTexCoord;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            uniform mat4 uNormalMatrix;
            varying vec2 vTexCoord;
            varying vec3 vNormal;
            varying vec3 vTangent;
            varying float vTangentHandedness;
            varying vec3 vWorldPosition;
            void main() {
                vec4 worldPosition = uModel * vec4(aPosition, 1.0);
                vTexCoord = aTexCoord;
                vNormal = normalize(mat3(uNormalMatrix) * aNormal);
                vTangent = normalize(mat3(uModel) * aTangent.xyz);
                vTangentHandedness = aTangent.w;
                vWorldPosition = worldPosition.xyz;
                gl_Position = uMvp * vec4(aPosition, 1.0);
            }
        """.trimIndent()
        val vs=compile(GLES20.GL_VERTEX_SHADER,vertex)
        val fs=compile(GLES20.GL_FRAGMENT_SHADER,fragment)
        if(vs==0 || fs==0) return 0
        val candidate=GLES20.glCreateProgram()
        GLES20.glAttachShader(candidate,vs); GLES20.glAttachShader(candidate,fs); GLES20.glLinkProgram(candidate)
        val status=IntArray(1); GLES20.glGetProgramiv(candidate,GLES20.GL_LINK_STATUS,status,0)
        val log=GLES20.glGetProgramInfoLog(candidate)
        GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs)
        if(status[0]==0) { shaderError=log.ifBlank { "No se pudo enlazar el programa." }; GLES20.glDeleteProgram(candidate); return 0 }
        return candidate
    }
    private fun compile(type:Int,source:String):Int {
        val shader=GLES20.glCreateShader(type); GLES20.glShaderSource(shader,source); GLES20.glCompileShader(shader)
        val status=IntArray(1); GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,status,0)
        if(status[0]==0) { shaderError=GLES20.glGetShaderInfoLog(shader).ifBlank { "Error GLSL" }; GLES20.glDeleteShader(shader); return 0 }
        return shader
    }
    private fun makeBuffer(values:FloatArray):FloatBuffer =
        ByteBuffer.allocateDirect(values.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(values); position(0) }
    private fun gridVertices():FloatArray {
        val out=ArrayList<Float>()
        for(i in -10..10) {
            out.add(i.toFloat());out.add(0f);out.add(-10f);out.add(i.toFloat());out.add(0f);out.add(10f)
            out.add(-10f);out.add(0f);out.add(i.toFloat());out.add(10f);out.add(0f);out.add(i.toFloat())
        }
        return out.toFloatArray()
    }
}
