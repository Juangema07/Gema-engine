package com.gema.engine

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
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

private const val BG = 0xff090713.toInt()
private const val SURFACE = 0xff131020.toInt()
private const val SURFACE_2 = 0xff1d1830.toInt()
private const val ACCENT = 0xff9b4dff.toInt()
private const val TEXT = 0xfff5f0ff.toInt()
private const val MUTED = 0xffaaa0c2.toInt()

private var sketchCanvas: SketchCanvasView? = null
private var active2DLayerIndex = 0

private class SketchCanvasView(context: android.content.Context, val layer: Layer2D, private val onStrokeStart: () -> Unit = {}) : View(context) {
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
    val wireframe: Boolean, val outlines: Boolean
)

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
    private val meshProvider: () -> MeshData?,
    private val selectedProvider: () -> Int,
    private val selectionModeProvider: () -> String,
    private val islandsProvider: () -> List<UvIsland>,
    private val selectedIslandProvider: () -> Int,
    private val onStartEdit: () -> Unit,
    private val onSelectVertex: (Int) -> Unit,
    private val onSelectIsland: (Int) -> Unit,
    private val onMoveUv: (Int, Float, Float) -> Unit,
    private val onMoveIsland: (Float, Float) -> Unit,
    private val onFinishEdit: () -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var activeIndex = -1
    private var activeIslandIndex = -1
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var left = 0f
    private var top = 0f
    private var side = 0f

    private fun updateBounds() {
        val margin = 18f * density
        side = (minOf(width.toFloat(), height.toFloat()) - margin * 2f).coerceAtLeast(1f)
        left = (width - side) * 0.5f
        top = (height - side) * 0.5f
    }

    private fun uvToScreen(uv: Vec2): Pair<Float, Float> =
        Pair(left + uv.x * side, top + (1f - uv.y) * side)

    private fun screenToUv(x: Float, y: Float): Pair<Float, Float> =
        Pair(
            ((x - left) / side).coerceIn(0f, 1f),
            (1f - (y - top) / side).coerceIn(0f, 1f)
        )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        updateBounds()
        val mesh = meshProvider() ?: return
        if (mesh.texCoords0.size != mesh.positions.size || mesh.texCoords0.isEmpty()) return

        paint.style = Paint.Style.FILL
        paint.color = 0xff100c1c.toInt()
        canvas.drawRoundRect(left, top, left + side, top + side, 10f * density, 10f * density, paint)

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
        val indices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices
        val triangleLimit = minOf(indices.size / 3, 6_000)
        val islands = islandsProvider()
        val selectedIsland = islands.getOrNull(selectedIslandProvider())
        val selectedFaces = if (selectionModeProvider() == "ISLAND")
            selectedIsland?.faceIndices.orEmpty() else emptySet()
        val selectedIslandVertices = if (selectionModeProvider() == "ISLAND")
            selectedIsland?.vertexIndices.orEmpty() else emptySet()

        selectedFaces.filter { it < triangleLimit }.forEach { face ->
            val offset = face * 3
            val points = listOf(
                mesh.texCoords0.getOrNull(indices[offset]),
                mesh.texCoords0.getOrNull(indices[offset + 1]),
                mesh.texCoords0.getOrNull(indices[offset + 2])
            )
            if (points.any { it == null }) return@forEach
            val pa = uvToScreen(points[0]!!)
            val pb = uvToScreen(points[1]!!)
            val pc = uvToScreen(points[2]!!)
            val path = Path().apply {
                moveTo(pa.first, pa.second)
                lineTo(pb.first, pb.second)
                lineTo(pc.first, pc.second)
                close()
            }
            paint.style = Paint.Style.FILL
            paint.color = 0x557f35db
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = 0xffe4c8ff.toInt()
            canvas.drawPath(path, paint)
        }

        paint.color = 0xff9b75d4.toInt()
        paint.strokeWidth = 1.1f * density
        for (face in 0 until triangleLimit) {
            val offset = face * 3
            val a = mesh.texCoords0.getOrNull(indices[offset]) ?: continue
            val b = mesh.texCoords0.getOrNull(indices[offset + 1]) ?: continue
            val c = mesh.texCoords0.getOrNull(indices[offset + 2]) ?: continue
            val pa = uvToScreen(a)
            val pb = uvToScreen(b)
            val pc = uvToScreen(c)
            canvas.drawLine(pa.first, pa.second, pb.first, pb.second, paint)
            canvas.drawLine(pb.first, pb.second, pc.first, pc.second, paint)
            canvas.drawLine(pc.first, pc.second, pa.first, pa.second, paint)
        }

        val selected = selectedProvider()
        val pointLimit = minOf(mesh.texCoords0.size, 8_000)
        for (index in 0 until pointLimit) {
            val point = uvToScreen(mesh.texCoords0[index])
            val isSelected = index == selected
            val isIslandMember = index in selectedIslandVertices
            paint.style = Paint.Style.FILL
            paint.color = when {
                isSelected -> 0xffffffff.toInt()
                isIslandMember -> 0xffe1baff.toInt()
                else -> 0xffa978ef.toInt()
            }
            canvas.drawCircle(
                point.first, point.second,
                (if (isSelected) 5.5f else if (isIslandMember) 4f else 2.8f) * density, paint
            )
            if (isSelected) {
                paint.style = Paint.Style.STROKE
                paint.color = 0xff9b4dff.toInt()
                paint.strokeWidth = 2f * density
                canvas.drawCircle(point.first, point.second, 9f * density, paint)
            }
        }
        canvas.restore()

        if (mesh.texCoords0.size > pointLimit || indices.size / 3 > triangleLimit) {
            paint.style = Paint.Style.FILL
            paint.color = MUTED
            paint.textSize = 9f * density
            canvas.drawText("Vista simplificada para mallas grandes", left, top + side + 14f * density, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val mesh = meshProvider() ?: return false
        if (mesh.texCoords0.size != mesh.positions.size || mesh.texCoords0.isEmpty()) return false
        updateBounds()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (selectionModeProvider() == "ISLAND") {
                    val indices = if (mesh.triangleIndices.isEmpty())
                        mesh.positions.indices.toList() else mesh.triangleIndices
                    val islands = islandsProvider()
                    fun sign(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float =
                        (px - bx) * (ay - by) - (ax - bx) * (py - by)
                    fun contains(px: Float, py: Float, a: Pair<Float, Float>,
                        b: Pair<Float, Float>, c: Pair<Float, Float>): Boolean {
                        val d1 = sign(px, py, a.first, a.second, b.first, b.second)
                        val d2 = sign(px, py, b.first, b.second, c.first, c.second)
                        val d3 = sign(px, py, c.first, c.second, a.first, a.second)
                        val hasNegative = d1 < 0f || d2 < 0f || d3 < 0f
                        val hasPositive = d1 > 0f || d2 > 0f || d3 > 0f
                        return !(hasNegative && hasPositive)
                    }
                    val triangleLimit = minOf(indices.size / 3, 6_000)
                    var hitIsland = -1
                    for (face in 0 until triangleLimit) {
                        val offset = face * 3
                        val aUv = mesh.texCoords0.getOrNull(indices[offset]) ?: continue
                        val bUv = mesh.texCoords0.getOrNull(indices[offset + 1]) ?: continue
                        val cUv = mesh.texCoords0.getOrNull(indices[offset + 2]) ?: continue
                        if (contains(event.x, event.y, uvToScreen(aUv), uvToScreen(bUv), uvToScreen(cUv))) {
                            hitIsland = islands.indexOfFirst { face in it.faceIndices }
                            if (hitIsland >= 0) break
                        }
                    }
                    if (hitIsland < 0) return false
                    activeIslandIndex = hitIsland
                    lastTouchX = event.x
                    lastTouchY = event.y
                    onStartEdit()
                    onSelectIsland(hitIsland)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }

                var best = -1
                var bestDistance = (28f * density) * (28f * density)
                val pointLimit = minOf(mesh.texCoords0.size, 16_000)
                for (index in 0 until pointLimit) {
                    val point = uvToScreen(mesh.texCoords0[index])
                    val dx = point.first - event.x
                    val dy = point.second - event.y
                    val distance = dx * dx + dy * dy
                    if (distance <= bestDistance) {
                        best = index
                        bestDistance = distance
                    }
                }
                if (best < 0) return false
                activeIndex = best
                onStartEdit()
                onSelectVertex(best)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeIslandIndex >= 0) {
                    val deltaU = (event.x - lastTouchX) / side
                    val deltaV = -(event.y - lastTouchY) / side
                    lastTouchX = event.x
                    lastTouchY = event.y
                    onMoveIsland(deltaU, deltaV)
                    invalidate()
                    return true
                }
                if (activeIndex !in mesh.texCoords0.indices) return false
                val uv = screenToUv(event.x, event.y)
                onMoveUv(activeIndex, uv.first, uv.second)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeIndex >= 0 || activeIslandIndex >= 0) onFinishEdit()
                activeIslandIndex = -1
                activeIndex = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                performClick()
                return true
            }
        }
        return activeIndex >= 0
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

class MainActivity : Activity() {
    private data class ModifierPreviewCacheEntry(
        val signature: Long,
        val evaluatedMesh: MeshData?
    )
    private val modifierPreviewCache = mutableMapOf<String, ModifierPreviewCacheEntry>()

    private var project = EditorProject()
    private val autosaveFileName = "gema_autosave.gme"
    private var hasAutosave = false
    private var selectedId: String? = null
    private var activeTab = "Scene"
    private var activeWorkspaceId = "layout"
    private var activeAnimationIndex = 0
    private var activeCollectionId = "collection-main"
    private var wideToolRailContent: LinearLayout? = null
    private val workspaceButtons = linkedMapOf<String, Button>()
    private var modeMenuButton: Button? = null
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
    private var selectedUvIndex = 0
    private var uvSelectionMode = "POINT"
    private var selectedUvIslandIndex = 0
    private var selectedUvIsland: UvIsland? = null
    private var meshMultiSelectEnabled = false
    private var meshBevelWidth = 0.15f
    private var meshSplitPosition = 0.5f
    private val selectedVertexIndices = linkedSetOf<Int>()
    private val selectedEdgeIndices = linkedSetOf<Int>()
    private val selectedFaceIndices = linkedSetOf<Int>()
    private var playing = false
    private var simulating = false
    private var currentTime = 0f
    private lateinit var root: LinearLayout
    private lateinit var renderer: GemaRenderer
    private lateinit var glView: OrbitGLView
    private lateinit var viewportInfo: TextView
    private lateinit var panel: LinearLayout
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
    private var wideEditorLayout = true
    private var wideHierarchyVisible = true
    private var wideInspectorVisible = true
    private var wideTimelineVisible = true
    private var wideConsoleVisible = false
    private var wideViewportMaximized = false
    private var wideToolRail: View? = null
    private var wideHierarchyDock: View? = null
    private var wideInspectorDock: View? = null
    private var wideTimelineDock: View? = null
    private var wideConsoleDock: View? = null
    private var wideBottomDock: LinearLayout? = null
    private var wideDockButtons = linkedMapOf<String, Button>()
    private var wideConsoleText: TextView? = null
    private var wideTimelineTrackList: LinearLayout? = null
    private var wideTimelineLabel: TextView? = null
    private var wideTimelineSeek: SeekBar? = null
    private val consoleLines = mutableListOf<String>()
    private var wideHierarchyPanel: LinearLayout? = null
    private var precisionSpaceButton: Button? = null
    private var precisionSnapButton: Button? = null
    private var timelinePlayButton: Button? = null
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
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        applyImmersiveStudioMode()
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

    @Suppress("DEPRECATION")
    private fun applyImmersiveStudioMode() {
        window.statusBarColor = BG
        window.navigationBarColor = BG
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val attributes = window.attributes
            attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attributes
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveStudioMode()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (editorOpen) {
            if (event.isCtrlPressed) {
                when (keyCode) {
                    KeyEvent.KEYCODE_S -> { saveGme(); return true }
                    KeyEvent.KEYCODE_Z -> { undoProject(); return true }
                    KeyEvent.KEYCODE_Y -> { redoProject(); return true }
                }
            } else {
                when (keyCode) {
                    KeyEvent.KEYCODE_G -> { setTransformTool("MOVE"); return true }
                    KeyEvent.KEYCODE_R -> { setTransformTool("ROTATE"); return true }
                    KeyEvent.KEYCODE_S -> { setTransformTool("SCALE"); return true }
                    KeyEvent.KEYCODE_F3 -> { showOperatorSearch(); return true }
                    KeyEvent.KEYCODE_D -> {
                        if (event.isShiftPressed) {
                            selectedNode()?.let { duplicateNode(it); openEditor("Transform") }
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_SPACE -> { togglePlayback(); return true }
                    KeyEvent.KEYCODE_TAB -> {
                        val node = selectedNode()
                        if (meshEditMode) {
                            meshEditMode = false
                            clearMeshComponentSelection()
                            openEditor("Transform")
                        } else if (node != null) {
                            if (node.locked) toast("Desbloquea el objeto para entrar en Edit Mode.")
                            else if (node.modifiers.any { it.enabled }) {
                                toast("Aplica o desactiva los modificadores antes de entrar en Edit Mode.")
                            } else {
                                if (node.mesh == null) {
                                    node.mesh = MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                                }
                                meshEditMode = true
                                activeWorkspaceId = "modeling"
                                clearMeshComponentSelection()
                                openEditor("Transform")
                            }
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_A -> {
                        if (event.isShiftPressed && !meshEditMode) {
                            openEditor("Add")
                            return true
                        }
                        val mesh = selectedNode()?.mesh
                        if (meshEditMode && mesh != null) {
                            selectAllMeshComponents(mesh)
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_H -> {
                        val node = selectedNode()
                        if (event.isAltPressed) revealAllSceneNodes()
                        else if (node != null) setNodeVisibility(node, !node.visible)
                        return true
                    }
                    KeyEvent.KEYCODE_1 -> {
                        if (meshEditMode) { setMeshSelectionMode("VERTEX"); return true }
                    }
                    KeyEvent.KEYCODE_2 -> {
                        if (meshEditMode) { setMeshSelectionMode("EDGE"); return true }
                    }
                    KeyEvent.KEYCODE_3 -> {
                        if (meshEditMode) { setMeshSelectionMode("FACE"); return true }
                    }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun newRoot() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(BG)
        setPadding(dp(14), dp(8), dp(14), dp(8))
    }

    private fun panelBackground(highlighted: Boolean = false) =
        GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (highlighted) intArrayOf(0xff27164a.toInt(), 0xff151020.toInt())
            else intArrayOf(0xff19152a.toInt(), 0xff100d1d.toInt())
        ).apply {
            cornerRadius = dp(16).toFloat()
            setStroke(dp(if (highlighted) 2 else 1), if (highlighted) ACCENT else 0xff33284b.toInt())
        }

    private fun applyButtonStyle(button: Button, primary: Boolean) {
        val background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (primary) intArrayOf(0xffa94dff.toInt(), 0xff6518e8.toInt())
            else intArrayOf(0xff211a34.toInt(), 0xff151122.toInt())
        ).apply {
            cornerRadius = dp(13).toFloat()
            setStroke(dp(1), if (primary) 0xffc58aff.toInt() else 0xff3b2c58.toInt())
        }
        button.background = RippleDrawable(
            android.content.res.ColorStateList.valueOf(
                if (primary) 0x55ffffff.toInt() else 0x558c55ff.toInt()
            ),
            background,
            null
        )
        button.backgroundTintList = null
        button.setTextColor(TEXT)
    }

    private fun text(value: String, size: Float = 13f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

    private fun compactBtn(
        value: String,
        action: () -> Unit,
        primary: Boolean = false,
        minWidthDp: Int = 0
    ): Button = Button(this).apply {
        text = value
        textSize = 10f
        isAllCaps = false
        minHeight = dp(34)
        minimumHeight = dp(34)
        minWidth = dp(minWidthDp)
        minimumWidth = dp(minWidthDp)
        setPadding(dp(6), dp(2), dp(6), dp(2))
        applyButtonStyle(this, primary)
        setOnClickListener { action() }
    }

    private fun setTransformTool(mode: String) {
        transformMode = mode
        updateModeButtons()
        gizmoView?.invalidate()
    }

    private fun showOperatorSearch() {
        val commands = mutableListOf<Pair<String, () -> Unit>>()
        fun addCommand(label: String, action: () -> Unit) {
            commands.add(label to action)
        }
        addCommand("Añadir cubo") {
            addObject("Cubo", "CUBE", Vec3(0f, 1f, 0f), true)
            openEditor("Transform")
        }
        addCommand("Añadir esfera") {
            addObject("Esfera", "SPHERE", Vec3(0f, 1f, 0f), true)
            openEditor("Transform")
        }
        addCommand("Añadir plano") {
            addObject("Plano", "PLANE", Vec3(0f, 0f, 0f), true)
            openEditor("Transform")
        }
        addCommand("Añadir cilindro") {
            addObject("Cilindro", "CYLINDER", Vec3(0f, 1f, 0f), true)
            openEditor("Transform")
        }
        addCommand("Añadir cono") {
            addObject("Cono", "CONE", Vec3(0f, 1f, 0f), true)
            openEditor("Transform")
        }
        addCommand("Modo objeto") {
            meshEditMode = false
            weightPaintMode = false
            clearMeshComponentSelection()
            openEditor("Transform")
        }
        addCommand("Modo edición") { setMeshSelectionMode("VERTEX") }
        addCommand("Selección de vértices") { setMeshSelectionMode("VERTEX") }
        addCommand("Selección de aristas") { setMeshSelectionMode("EDGE") }
        addCommand("Selección de caras") { setMeshSelectionMode("FACE") }
        addCommand("Seleccionar todos los componentes") {
            val mesh = selectedNode()?.mesh
            if (meshEditMode && mesh != null) selectAllMeshComponents(mesh)
            else toast("Esta operación requiere Edit Mode.")
        }
        addCommand("Invertir selección") {
            val mesh = selectedNode()?.mesh
            if (meshEditMode && mesh != null) invertMeshComponentSelection(mesh)
            else toast("Esta operación requiere Edit Mode.")
        }
        addCommand("Mover") { setTransformTool("MOVE") }
        addCommand("Rotar") { setTransformTool("ROTATE") }
        addCommand("Escalar") { setTransformTool("SCALE") }
        addCommand("Duplicar objeto") {
            selectedNode()?.let { duplicateNode(it); openEditor("Transform") }
                ?: toast("Selecciona un objeto primero.")
        }
        addCommand("Ocultar objeto seleccionado") {
            selectedNode()?.let { setNodeVisibility(it, false) }
                ?: toast("Selecciona un objeto primero.")
        }
        addCommand("Mostrar objeto seleccionado") {
            selectedNode()?.let { setNodeVisibility(it, true) }
                ?: toast("Selecciona un objeto primero.")
        }
        addCommand("Revelar todos los objetos") { revealAllSceneNodes() }
        addCommand("Bloquear transformaciones") {
            selectedNode()?.let { setNodeLocked(it, true) }
                ?: toast("Selecciona un objeto primero.")
        }
        addCommand("Desbloquear transformaciones") {
            selectedNode()?.let { setNodeLocked(it, false) }
                ?: toast("Selecciona un objeto primero.")
        }
        addCommand("Crear colección") { createSceneCollection() }
        addCommand("Crear clip de animación") {
            recordUndo()
            project.scene.animations.add(AnimationClip("Animation " + (project.scene.animations.size + 1)))
            activeAnimationIndex = project.scene.animations.lastIndex
            currentTime = 0f
            saveAutosave()
            switchEditorWorkspace("animation")
        }
        addCommand("Insertar keyframe") { addKeyframe() }
        addCommand("Reproducir / pausar") { togglePlayback() }
        addCommand("Espacio Layout") { switchEditorWorkspace("layout") }
        addCommand("Espacio Modeling") { switchEditorWorkspace("modeling") }
        addCommand("Espacio UV Editing") { switchEditorWorkspace("uv-editing") }
        addCommand("Espacio Shading") { switchEditorWorkspace("shading") }
        addCommand("Espacio Animation") { switchEditorWorkspace("animation") }
        addCommand("Espacio Rigging") { switchEditorWorkspace("rigging") }
        addCommand("Espacio 2D Animation") { switchEditorWorkspace("2d-animation") }
        addCommand("Mostrar / ocultar Outliner") {
            wideHierarchyVisible = !wideHierarchyVisible
            refreshWideDockVisibility()
        }
        addCommand("Mostrar / ocultar Inspector") {
            wideInspectorVisible = !wideInspectorVisible
            refreshWideDockVisibility()
        }
        addCommand("Mostrar / ocultar Timeline") {
            wideTimelineVisible = !wideTimelineVisible
            refreshWideDockVisibility()
        }
        addCommand("Mostrar / ocultar Consola") {
            wideConsoleVisible = !wideConsoleVisible
            refreshWideDockVisibility()
        }
        addCommand("Maximizar / restaurar Viewport") {
            wideViewportMaximized = !wideViewportMaximized
            refreshWideDockVisibility()
        }
        addCommand("Abrir materiales") { openEditor("Materials") }
        addCommand("Abrir modificadores") { openEditor("Modifiers") }
        addCommand("Abrir propiedades UV") { openEditor("UV") }
        addCommand("Abrir shaders") { openEditor("Shaders") }
        addCommand("Abrir exportación") { openEditor("Export") }
        addCommand("Guardar proyecto GME") { saveGme() }
        addCommand("Deshacer") { undoProject() }
        addCommand("Rehacer") { redoProject() }

        var filteredCommands: List<Pair<String, () -> Unit>> = commands
        val search = EditText(this).apply {
            hint = "Buscar operación..."
            setSingleLine(true)
            textSize = 14f
            setTextColor(TEXT)
            setHintTextColor(MUTED)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = panelBackground(true)
        }
        val adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            filteredCommands.map { it.first }.toMutableList()
        )
        val results = android.widget.ListView(this).apply {
            this.adapter = adapter
            dividerHeight = dp(1)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(6))
        }
        content.addView(search, LinearLayout.LayoutParams(-1, dp(44)))
        content.addView(results, LinearLayout.LayoutParams(-1, dp(330)))
        val dialog = AlertDialog.Builder(this)
            .setTitle("Buscar operación · F3")
            .setView(content)
            .setNegativeButton("Cerrar", null)
            .create()
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                filteredCommands = if (query.isBlank()) commands
                    else commands.filter { it.first.contains(query, ignoreCase = true) }
                adapter.clear()
                adapter.addAll(filteredCommands.map { it.first })
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        results.setOnItemClickListener { _, _, position, _ ->
            val selected = filteredCommands.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            selected.second.invoke()
        }
        dialog.show()
        search.requestFocus()
    }

    private fun btn(value: String, action: () -> Unit, primary: Boolean = false) =
        Button(this).apply {
            text = value
            textSize = 12f
            isAllCaps = false
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            applyButtonStyle(this, primary)
            setOnClickListener { action() }
        }

    private fun section(title: String, sub: String? = null) {
        panel.addView(text(title, 15f, TEXT, true))
        if (sub != null) panel.addView(text(sub, 10f, MUTED))
    }

    private fun homeSection(body: LinearLayout, title: String, subtitle: String? = null) {
        body.addView(text(title, 17f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(18) })
        if (subtitle != null) body.addView(text(subtitle, 11f, MUTED),
            LinearLayout.LayoutParams(-1, dp(24)))
    }

    private fun workspaceCard(definition: WorkspaceDefinition): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(10))
            background = panelBackground()
        }
        val stageLabel = when (definition.stage) {
            WorkspaceStage.AVAILABLE -> "MÓDULO 3D"
            WorkspaceStage.BASIC -> "VERSIÓN BÁSICA"
            WorkspaceStage.PLANNED -> "EN DESARROLLO"
        }
        card.addView(text(stageLabel, 9f, ACCENT, true))
        card.addView(text(definition.title, 14f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(3) })
        card.addView(text(definition.description, 10f, MUTED).apply { minHeight = dp(38) })
        card.addView(btn(
            if (definition.stage == WorkspaceStage.BASIC) "Abrir básico  →" else "Abrir espacio  →",
            {
                val tab = definition.editorTab
                if (tab == null || definition.stage == WorkspaceStage.PLANNED) {
                    toast("Este espacio llegará después de consolidar el editor 3D.")
                } else {
                    openEditor(tab)
                }
            },
            definition.stage == WorkspaceStage.AVAILABLE
        ), LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
        return card
    }

    private fun editorTabLabel(name: String): String = when (name) {
        "Scene" -> "Escena"
        "Add" -> "Añadir"
        "Transform" -> "Transformar"
        "Materials" -> "Materiales"
        "UV" -> "Editor UV"
        "Modifiers" -> "Modificadores"
        "Animation" -> "Animación"
        "Physics" -> "Física"
        "Rig" -> "Rigging"
        "Camera" -> "Cámara"
        "Effects" -> "Efectos"
        "2D" -> "Lienzo 2D"
        "Assets" -> "Recursos"
        "Shaders" -> "Shaders"
        "Export" -> "Exportar"
        else -> name
    }

    private fun modeLabel(name: String): String = when (name) {
        "MOVE" -> "Mover"
        "ROTATE" -> "Rotar"
        "SCALE" -> "Escalar"
        else -> name
    }

    private fun toast(message: String) {
        consoleLines.add(message)
        while (consoleLines.size > 60) consoleLines.removeAt(0)
        wideConsoleText?.text = consoleLines.takeLast(14).joinToString("\n")
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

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
            clearMeshComponentSelection()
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
            clearMeshComponentSelection()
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

    /** Starts a fresh 3D project after the user has chosen a real starter scene. */
    private fun startNewProject(projectName: String = "Mi proyecto", template: String = "MODEL") {
        stopTasks()
        undoHistory.clear()
        redoHistory.clear()
        restoringHistory = false

        project = EditorProject(name = projectName.trim().ifBlank { "Mi proyecto" })
        project.scene.cameras.add(CameraData())
        selectedId = null
        activeAnimationIndex = 0
        activeCollectionId = "collection-main"
        activeTab = "Scene"
        meshSelectionMode = "VERTEX"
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
        selectedUvIndex = 0
        uvSelectionMode = "POINT"
        selectedUvIslandIndex = 0
        selectedUvIsland = null
        clearMeshComponentSelection()
        currentTime = 0f
        externalAssets.clear()
        importedNodeIds.clear()

        if (template != "EMPTY") addObject("Cubo", "CUBE", Vec3(0f, 1f, 0f), true)
        undoHistory.clear()
        redoHistory.clear()
        saveAutosave()
        openEditor("Scene")
    }

    private fun v4PageRoot(): LinearLayout = newRoot().apply {
        setPadding(0, 0, 0, 0)
    }

    private fun v4Header(title: String, subtitle: String, actionLabel: String? = null, action: (() -> Unit)? = null): LinearLayout {
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(3), dp(10), dp(3))
            setBackgroundColor(0xff0b0a13.toInt())
        }
        header.addView(GemaLogoView(this), LinearLayout.LayoutParams(dp(34), dp(34)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text(title, 13f, TEXT, true))
        titles.addView(text(subtitle, 8f, MUTED))
        header.addView(titles, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(7) })
        header.addView(text("STUDIO 3D  ·  V4", 8f, ACCENT, true).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = panelBackground(true)
        }, LinearLayout.LayoutParams(-2, dp(28)).apply { rightMargin = dp(6) })
        if (actionLabel != null && action != null) {
            header.addView(compactBtn(actionLabel, action, true, 72),
                LinearLayout.LayoutParams(dp(96), dp(36)))
        }
        return header
    }

    private fun v4NavigationRail(selected: String): LinearLayout {
        val rail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(6))
            setBackgroundColor(0xff100e19.toInt())
        }
        val entries = listOf(
            Triple("⌂  INICIO", "HOME", { showHome() }),
            Triple("▤  PROYECTOS", "PROJECTS", { showProjects() }),
            Triple("◇  RECURSOS", "ASSETS", { toast("La biblioteca de recursos se está preparando.") }),
            Triple("⚙  AJUSTES", "SETTINGS", { toast("Los ajustes globales llegarán en una actualización posterior.") }),
            Triple("ⓘ  ACERCA", "ABOUT", { toast("Gema Engine · estudio 3D móvil en desarrollo.") })
        )
        entries.forEach { (label, key, action) ->
            val button = compactBtn(label, action, selected == key)
            button.textSize = 9f
            button.gravity = Gravity.CENTER_VERTICAL
            rail.addView(button, LinearLayout.LayoutParams(-1, dp(38)).apply {
                bottomMargin = dp(4)
            })
        }
        rail.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        rail.addView(compactBtn("＋  NUEVO", { showNewProject() }, true),
            LinearLayout.LayoutParams(-1, dp(40)))
        return rail
    }

    private fun v4Footer(status: String = "LISTO"): TextView =
        text("GEMA ENGINE V4  ·  ESTUDIO 3D     |     $status", 8f, MUTED).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setBackgroundColor(0xff0b0a13.toInt())
        }

    private fun showHome() {
        stopTasks()
        meshEditMode = false
        weightPaintMode = false
        clearMeshComponentSelection()
        editorOpen = false
        if (::glView.isInitialized) glView.onPause()

        root = v4PageRoot()
        root.addView(v4Header("GEMA ENGINE", "Modela · Anima · Crea en un estudio 3D móvil",
            "＋ NUEVO PROYECTO") { showNewProject() }, LinearLayout.LayoutParams(-1, dp(46)))

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(v4NavigationRail("HOME"), LinearLayout.LayoutParams(dp(150), -1))
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        body.addView(center, LinearLayout.LayoutParams(0, -1, 1f))

        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        center.addView(main, LinearLayout.LayoutParams(0, -1, 1f))

        val hero = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = panelBackground(true)
        }
        val heroText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heroText.addView(text("BIENVENIDO AL ESTUDIO", 8f, ACCENT, true))
        heroText.addView(text("Construye tu próximo mundo.", 20f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(34)))
        heroText.addView(text(
            "Modelado, materiales, rigging y animación desde un espacio de trabajo unificado.",
            10f, MUTED
        ))
        hero.addView(heroText, LinearLayout.LayoutParams(0, -1, 1f))
        hero.addView(ProjectArtworkView(this, "STUDIO"), LinearLayout.LayoutParams(dp(142), dp(96)))
        main.addView(hero, LinearLayout.LayoutParams(-1, dp(112)))

        val workspaceTitle = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        workspaceTitle.addView(text("ESPACIOS DE TRABAJO", 10f, TEXT, true),
            LinearLayout.LayoutParams(0, dp(34), 1f))
        workspaceTitle.addView(compactBtn("VER TODOS", { showNewProject() }),
            LinearLayout.LayoutParams(dp(78), dp(30)))
        main.addView(workspaceTitle, LinearLayout.LayoutParams(-1, dp(36)))

        val cards = WorkspaceCatalog.available.take(4)
        for (index in cards.indices step 2) {
            val row = LinearLayout(this).apply { gravity = Gravity.TOP }
            row.addView(workspaceCard(cards[index]), LinearLayout.LayoutParams(0, -2, 1f))
            if (index + 1 < cards.size) {
                row.addView(workspaceCard(cards[index + 1]),
                    LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(7) })
            }
            main.addView(row, LinearLayout.LayoutParams(-1, 0, 1f).apply {
                topMargin = dp(6)
            })
        }
        main.addView(text("ATAJOS   ·   Ctrl+S Guardar    Ctrl+Z Deshacer    G Mover    R Rotar    S Escalar",
            8f, MUTED), LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(4) })

        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = panelBackground()
        }
        center.addView(side, LinearLayout.LayoutParams(dp(230), -1).apply { leftMargin = dp(10) })
        side.addView(text("PROYECTO RECIENTE", 9f, ACCENT, true),
            LinearLayout.LayoutParams(-1, dp(28)))
        side.addView(ProjectArtworkView(this,
            if (hasAutosave && project.scene.nodes.isNotEmpty()) "MODEL" else "EMPTY"
        ), LinearLayout.LayoutParams(-1, dp(112)))
        side.addView(text(if (hasAutosave) project.name else "Todavía no hay proyectos",
            13f, TEXT, true), LinearLayout.LayoutParams(-1, dp(30)))
        side.addView(text(
            if (hasAutosave) project.scene.nodes.size.toString() + " objetos · " +
                project.rigs.sumOf { it.bones.size } + " huesos"
            else "Crea un proyecto o abre un modelo compatible.",
            9f, MUTED
        ), LinearLayout.LayoutParams(-1, dp(36)))
        side.addView(compactBtn(
            if (hasAutosave) "CONTINUAR" else "CREAR PROYECTO",
            { if (hasAutosave) openEditor("Transform") else showNewProject() },
            true
        ), LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(5) })
        side.addView(compactBtn("ABRIR ARCHIVO", { openDocument() }),
            LinearLayout.LayoutParams(-1, dp(34)).apply { topMargin = dp(4) })
        side.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        side.addView(text("ESTADO DEL MOTOR", 9f, ACCENT, true),
            LinearLayout.LayoutParams(-1, dp(26)))
        side.addView(text(
            "Render 3D · OpenGL ES\nProyecto local · GME\nIntercambio · GLB / GLTF / OBJ",
            9f, MUTED
        ), LinearLayout.LayoutParams(-1, dp(66)))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(v4Footer("MÓDULO 3D ACTIVO"), LinearLayout.LayoutParams(-1, dp(20)))
        setContentView(root)
        applyImmersiveStudioMode()
    }

    private fun showProjects() {
        stopTasks()
        editorOpen = false
        if (::glView.isInitialized) glView.onPause()
        root = v4PageRoot()
        root.addView(v4Header("MIS PROYECTOS", "Proyectos locales y archivos de intercambio",
            "＋ NUEVO") { showNewProject() }, LinearLayout.LayoutParams(-1, dp(46)))

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(v4NavigationRail("PROJECTS"), LinearLayout.LayoutParams(dp(150), -1))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        body.addView(content, LinearLayout.LayoutParams(0, -1, 1f))

        val library = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(library, LinearLayout.LayoutParams(0, -1, 1f))
        library.addView(text("BIBLIOTECA LOCAL", 10f, ACCENT, true),
            LinearLayout.LayoutParams(-1, dp(28)))
        if (hasAutosave) {
            val projectCard = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = panelBackground(true)
            }
            projectCard.addView(ProjectArtworkView(this,
                if (project.scene.nodes.isEmpty()) "EMPTY" else "MODEL"
            ), LinearLayout.LayoutParams(dp(132), dp(118)))
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            details.addView(text(project.name, 15f, TEXT, true))
            details.addView(text(
                project.scene.nodes.size.toString() + " objetos · " +
                    project.rigs.sumOf { it.bones.size } + " huesos · " +
                    project.scene.cameras.size + " cámaras",
                9f, MUTED
            ), LinearLayout.LayoutParams(-1, dp(28)))
            details.addView(compactBtn("ABRIR PROYECTO", { openEditor("Transform") }, true),
                LinearLayout.LayoutParams(dp(150), dp(36)).apply { topMargin = dp(5) })
            projectCard.addView(details, LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(12)
            })
            library.addView(projectCard, LinearLayout.LayoutParams(-1, dp(140)))
            library.addView(text(
                "Esta versión conserva el autoguardado local más reciente. Exporta archivos .gme para guardar copias independientes.",
                9f, MUTED
            ), LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
        } else {
            library.addView(ProjectArtworkView(this, "EMPTY"),
                LinearLayout.LayoutParams(-1, dp(150)))
            library.addView(text("Tu biblioteca está vacía", 15f, TEXT, true))
            library.addView(text("Crea un proyecto nuevo o abre un archivo GME, GLB, GLTF u OBJ.",
                10f, MUTED))
        }
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        actions.addView(compactBtn("ABRIR ARCHIVO  ·  GME / GLB / GLTF / OBJ",
            { openDocument() }, true), LinearLayout.LayoutParams(0, dp(38), 1f))
        actions.addView(compactBtn("NUEVO PROYECTO", { showNewProject() }),
            LinearLayout.LayoutParams(dp(138), dp(38)).apply { leftMargin = dp(6) })
        library.addView(actions, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(10) })

        val detailsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = panelBackground()
        }
        content.addView(detailsPanel, LinearLayout.LayoutParams(dp(240), -1).apply { leftMargin = dp(12) })
        detailsPanel.addView(text("FORMATOS COMPATIBLES", 9f, ACCENT, true))
        detailsPanel.addView(text(
            "Proyecto nativo\n.GME\n\nModelos 3D\n.GLB · .GLTF · .OBJ\n.STL · .PLY\n\nImportación FBX\nASCII parcial",
            10f, TEXT
        ), LinearLayout.LayoutParams(-1, dp(170)).apply { topMargin = dp(8) })
        detailsPanel.addView(text("Los modelos importados se pueden incorporar a la escena y exportar desde el editor.",
            9f, MUTED))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(v4Footer("BIBLIOTECA LOCAL"), LinearLayout.LayoutParams(-1, dp(20)))
        setContentView(root)
        applyImmersiveStudioMode()
    }

    private fun showNewProject() {
        stopTasks()
        editorOpen = false
        if (::glView.isInitialized) glView.onPause()
        root = v4PageRoot()
        root.addView(v4Header("CREAR PROYECTO", "Elige una base y configura tu nuevo espacio 3D",
            "← VOLVER") { showHome() }, LinearLayout.LayoutParams(-1, dp(46)))

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(v4NavigationRail("HOME"), LinearLayout.LayoutParams(dp(150), -1))
        val templatesArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        body.addView(templatesArea, LinearLayout.LayoutParams(0, -1, 1f))
        templatesArea.addView(text("PLANTILLAS", 10f, ACCENT, true),
            LinearLayout.LayoutParams(-1, dp(26)))
        templatesArea.addView(text("Selecciona una plantilla inicial. Los espacios aún no implementados se muestran como próximos.",
            9f, MUTED), LinearLayout.LayoutParams(-1, dp(24)))

        var selectedTemplate = "MODEL"
        val templateCards = mutableListOf<Pair<String, LinearLayout>>()
        fun addTemplateCard(id: String, title: String, description: String, art: String) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = panelBackground(id == selectedTemplate)
                setOnClickListener {
                    selectedTemplate = id
                    templateCards.forEach { (key, value) ->
                        value.background = panelBackground(key == selectedTemplate)
                        (value.getChildAt(3) as? TextView)?.text =
                            if (key == selectedTemplate) "SELECCIONADO" else "LISTO"
                    }
                }
            }
            card.addView(ProjectArtworkView(this, art), LinearLayout.LayoutParams(-1, dp(90)))
            card.addView(text(title, 12f, TEXT, true),
                LinearLayout.LayoutParams(-1, dp(28)).apply { topMargin = dp(4) })
            card.addView(text(description, 9f, MUTED).apply { minHeight = dp(36) })
            card.addView(text(if (id == selectedTemplate) "SELECCIONADO" else "LISTO",
                8f, ACCENT, true), LinearLayout.LayoutParams(-1, dp(20)).apply { topMargin = dp(3) })
            templateCards.add(id to card)
        }
        addTemplateCard("MODEL", "Modelado 3D", "Cubo editable, cámara y escena preparada.", "MODEL")
        addTemplateCard("EMPTY", "Escena en blanco", "Escena limpia con cámara y cuadrícula.", "EMPTY")
        val availableRow = LinearLayout(this).apply { gravity = Gravity.TOP }
        templateCards.forEachIndexed { index, pair ->
            availableRow.addView(pair.second, LinearLayout.LayoutParams(0, 0, 1f).apply {
                height = dp(166)
                if (index > 0) leftMargin = dp(8)
            })
        }
        templatesArea.addView(availableRow, LinearLayout.LayoutParams(-1, dp(168)))

        templatesArea.addView(text("MÁS PLANTILLAS", 9f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(28)).apply { topMargin = dp(8) })
        val upcoming = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("Juego 3D", "Personaje", "Carrera", "Mundo Sci-Fi").forEach { label ->
            upcoming.addView(compactBtn(label, { toast("$label todavía no tiene una plantilla funcional.") }),
                LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(4) })
        }
        templatesArea.addView(upcoming)
        templatesArea.addView(text("V4 · Primero consolidamos el modelado y la animación 3D. Los flujos de juego se habilitarán después.",
            9f, MUTED), LinearLayout.LayoutParams(-1, dp(32)).apply { topMargin = dp(8) })

        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = panelBackground(true)
        }
        body.addView(settings, LinearLayout.LayoutParams(dp(260), -1).apply {
            leftMargin = dp(4); rightMargin = dp(8); topMargin = dp(8); bottomMargin = dp(8)
        })
        settings.addView(text("CONFIGURACIÓN", 10f, ACCENT, true),
            LinearLayout.LayoutParams(-1, dp(28)))
        settings.addView(text("Nombre del proyecto", 9f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(24)))
        val nameInput = EditText(this).apply {
            setSingleLine(true)
            setText("Mi proyecto")
            hint = "Nombre del proyecto"
            textSize = 12f
            setTextColor(TEXT)
            setHintTextColor(MUTED)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = panelBackground()
        }
        settings.addView(nameInput, LinearLayout.LayoutParams(-1, dp(40)))
        settings.addView(text("Renderizador\nOpenGL ES 2.0\n\nFormato de proyecto\nGME · autoguardado local",
            9f, MUTED), LinearLayout.LayoutParams(-1, dp(106)).apply { topMargin = dp(10) })
        settings.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        settings.addView(compactBtn("CREAR PROYECTO  →", {
            startNewProject(nameInput.text.toString(), selectedTemplate)
        }, true), LinearLayout.LayoutParams(-1, dp(42)))
        settings.addView(compactBtn("ABRIR PROYECTO EXISTENTE", { openDocument() }),
            LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(5) })

        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(v4Footer("NUEVO PROYECTO"), LinearLayout.LayoutParams(-1, dp(20)))
        setContentView(root)
        applyImmersiveStudioMode()
    }

    private fun openEditor(tab: String = activeTab) {
        wideEditorLayout = true
        activeTab = if (wideEditorLayout && tab == "Scene") "Transform" else tab
        if (editorOpen && ::panel.isInitialized) {
            editorTitle.text = project.name
            updateTabButtons()
            updateWorkspaceButtons()
            updateModeButtons()
            updateModeMenuButton()
            buildPanel()
            buildWideHierarchyPanel()
            updateModeButtons()
            updatePrecisionButtons()
            updateTimelineUi()
            updateWideTimelineTracks()
            pushSceneToRenderer()
            gizmoView?.invalidate()
            meshSelectionOverlayView?.invalidate()
            footerInfo.text = project.scene.nodes.size.toString() + " OBJ  ·  " +
                project.rigs.sumOf { it.bones.size } + " HUESOS  ·  " + project.scene.cameras.size + " CAM"
            return
        }
        editorOpen = true
        root = newRoot()
        if (wideEditorLayout) root.setPadding(0, 0, 0, 0)
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(btn("‹", { showHome() }), LinearLayout.LayoutParams(dp(46), dp(44)))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        editorTitle = text(project.name + "  ✎", 15f, TEXT, true).apply {
            setOnClickListener { renameProject() }
        }
        titleBox.addView(editorTitle)
        titleBox.addView(text("ESTUDIO 3D  •  " + project.scene.nodes.size + " objetos", 9f, MUTED))
        top.addView(titleBox, LinearLayout.LayoutParams(0, dp(48), 1f))
        top.addView(btn("Guardar", { saveGme() }, true))
        if (!wideEditorLayout) root.addView(top)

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
                            recordMeshComponentSelection("VERTEX", vertex)
                            activeTab="Transform"
                            openEditor("Transform")
                        }
                    } else if(meshSelectionMode=="EDGE") {
                        val edge=pickMeshEdgeAt(x,y,w,h)
                        if(edge!=null) runOnUiThread {
                               selectedEdgeIndex=edge
                            recordMeshComponentSelection("EDGE", edge)
                            activeTab="Transform"
                            openEditor("Transform")
                        }
                    } else {
                        val face=renderer.pickFace(x,y,w,h)
                        if(face!=null) runOnUiThread {
                               selectedFaceIndex=face
                            recordMeshComponentSelection("FACE", face)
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
            setPadding(dp(9), dp(5), dp(9), dp(5)); setBackgroundColor(0xcc130f22.toInt())
        }
        canvas.addView(badge, FrameLayout.LayoutParams(-2, dp(28), Gravity.TOP or Gravity.START).apply {
            setMargins(dp(8), dp(8), 0, 0)
        })
        viewportInfo = text("1 dedo: orbitar  ·  Pellizcar: zoom  ·  2 dedos: desplazar", 10f).apply {
            setPadding(dp(9), dp(5), dp(9), dp(5)); setBackgroundColor(0xcc130f22.toInt())
        }
        canvas.addView(viewportInfo, FrameLayout.LayoutParams(-2, dp(28), Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(8), 0, 0, dp(8))
        })
        gizmoView = TransformGizmoView(this,
            { transformMode },
            { selectedNode()?.let {
                it.visible && sceneCollectionVisible(it.collectionId) && !it.locked && !meshEditMode
            } == true },
            { selectedNode()?.let { renderer.projectPoint(worldTransform(it), glView.width.toFloat(), glView.height.toFloat()) } },
            { selectedNode()?.let { renderer.projectAxes(worldTransform(it), glView.width.toFloat(), glView.height.toFloat(), transformSpace == "LOCAL") } },
            { recordUndo() },
            { axis, delta -> applyGizmoDelta(axis, delta) }
        )
        canvas.addView(gizmoView, FrameLayout.LayoutParams(-1, -1))
        meshSelectionOverlayView = MeshSelectionOverlayView(this) { meshSelectionGlyphs() }
        canvas.addView(meshSelectionOverlayView, FrameLayout.LayoutParams(-1, -1))
        val cameraBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xcc130f22.toInt())
        }
        listOf("Frente","Lado","Arriba","Persp.","Foco").forEach { preset ->
            cameraBar.addView(btn(preset, {
                when (preset) {
                    "Foco" -> selectedNode()?.let { node ->
                        val mesh=node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                        val localRadius=mesh.positions.maxOfOrNull { point ->
                            kotlin.math.sqrt(point.x*point.x+point.y*point.y+point.z*point.z)
                        } ?: 1f
                        val world=worldTransform(node)
                        val scale=max(world.scale.x,max(world.scale.y,world.scale.z))
                        renderer.focusOn(world.position,localRadius*scale)
                    }
                    else -> renderer.setViewPreset(when (preset) {
                        "Frente" -> "Front"
                        "Lado" -> "Side"
                        "Arriba" -> "Top"
                        else -> "Persp"
                    })
                }
                requestViewportRender()
                gizmoView?.invalidate()
            }), LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        canvas.addView(cameraBar, FrameLayout.LayoutParams(-1, dp(50), Gravity.TOP or Gravity.END).apply {
            setMargins(dp(120), dp(4), dp(4), 0)
        })
        modeButtons.clear()
        tabButtons.clear()
        workspaceButtons.clear()
        modeMenuButton = null
        wideDockButtons.clear()
        wideToolRail = null
        wideHierarchyDock = null
        wideInspectorDock = null
        wideTimelineDock = null
        wideConsoleDock = null
        wideBottomDock = null
        wideHierarchyPanel = null
        wideConsoleText = null
        wideTimelineTrackList = null
        wideTimelineLabel = null
        wideTimelineSeek = null
        precisionSpaceButton = null
        precisionSnapButton = null
        timelinePlayButton = null

        val topBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setBackgroundColor(0xff0b0a13.toInt())
        }
        topBar.addView(GemaLogoView(this), LinearLayout.LayoutParams(dp(32), dp(32)))
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(text("GEMA ENGINE", 11f, TEXT, true))
        brand.addView(text(project.name, 8f, MUTED))
        topBar.addView(brand, LinearLayout.LayoutParams(dp(104), -1).apply { leftMargin = dp(5) })

        val workspaceNavScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val workspaceNav = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        EditorWorkspaceRegistry.topBar.forEach { preset ->
            val isActive = activeWorkspaceId == preset.id
            val button = compactBtn(
                preset.label.uppercase(),
                { switchEditorWorkspace(preset.id) },
                isActive,
                48
            ).apply {
                textSize = 8f
                alpha = if (preset.stage == EditorWorkspaceStage.PLANNED) 0.48f else 1f
                contentDescription = preset.description +
                    if (preset.stage == EditorWorkspaceStage.PLANNED) " · Próximamente" else ""
            }
            workspaceButtons[preset.id] = button
            workspaceNav.addView(button, LinearLayout.LayoutParams(-2, dp(34)).apply {
                rightMargin = dp(3)
            })
        }
        workspaceNavScroll.addView(workspaceNav)
        topBar.addView(workspaceNavScroll, LinearLayout.LayoutParams(0, -1, 1f))

        modeMenuButton = compactBtn(editorModeLabel(), { showEditorModeMenu() }, false, 55).apply {
            textSize = 8f
            contentDescription = "Cambiar modo de interacción"
        }
        topBar.addView(modeMenuButton, LinearLayout.LayoutParams(dp(70), dp(34)).apply {
            leftMargin = dp(4); rightMargin = dp(4)
        })
        topBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        actions.addView(compactBtn("⌕", { showOperatorSearch() }, false, 32).apply {
            contentDescription = "Buscar operación · F3"
        }, LinearLayout.LayoutParams(dp(34), dp(34)))
        actions.addView(compactBtn("↶", { undoProject() }, false, 32),
            LinearLayout.LayoutParams(dp(34), dp(34)))
        actions.addView(compactBtn("↷", { redoProject() }, false, 32),
            LinearLayout.LayoutParams(dp(34), dp(34)))
        fun panelToggle(key: String, glyph: String, description: String, selected: Boolean, action: () -> Unit) {
            val button = compactBtn(glyph, action, selected, 32).apply {
                contentDescription = description
            }
            actions.addView(button, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                leftMargin = dp(2)
            })
            wideDockButtons[key] = button
        }
        panelToggle("hierarchy", "☷", "Jerarquía", wideHierarchyVisible) {
            wideHierarchyVisible = !wideHierarchyVisible
            refreshWideDockVisibility()
        }
        panelToggle("inspector", "▥", "Inspector", wideInspectorVisible) {
            wideInspectorVisible = !wideInspectorVisible
            refreshWideDockVisibility()
        }
        panelToggle("timeline", "▤", "Timeline", wideTimelineVisible) {
            wideTimelineVisible = !wideTimelineVisible
            refreshWideDockVisibility()
        }
        panelToggle("console", "▣", "Consola", wideConsoleVisible) {
            wideConsoleVisible = !wideConsoleVisible
            refreshWideDockVisibility()
        }
        panelToggle("maximize", "⛶", "Maximizar viewport", wideViewportMaximized) {
            wideViewportMaximized = !wideViewportMaximized
            refreshWideDockVisibility()
        }
        actions.addView(compactBtn("GUARDAR", { saveGme() }, true, 54),
            LinearLayout.LayoutParams(dp(60), dp(34)).apply { leftMargin = dp(3) })
        topBar.addView(actions)
        root.addView(topBar, LinearLayout.LayoutParams(-1, dp(42)))
        updateWorkspaceButtons()
        updateModeMenuButton()

        val workspace = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(workspace, LinearLayout.LayoutParams(-1, 0, 1f))

        val toolScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setBackgroundColor(0xff100d1a.toInt())
        }
        val toolRail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(5), dp(3), dp(5))
        }
        toolScroll.addView(toolRail)
        wideToolRail = toolScroll
        wideToolRailContent = toolRail
        workspace.addView(toolScroll, LinearLayout.LayoutParams(dp(48), -1))

        fun addTool(glyph: String, label: String, primary: Boolean = false, action: () -> Unit): Button {
            val button = compactBtn(glyph, action, primary, 38).apply {
                textSize = 17f
                contentDescription = label
            }
            toolRail.addView(button, LinearLayout.LayoutParams(-1, dp(39)).apply {
                bottomMargin = dp(3)
            })
            return button
        }
        buildWorkspaceToolRail(toolRail)

        val hierarchyWidth = (resources.configuration.screenWidthDp * 0.175f).toInt().coerceIn(146, 188)
        val hierarchyDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(4))
            setBackgroundColor(0xff12101d.toInt())
        }
        wideHierarchyDock = hierarchyDock
        workspace.addView(hierarchyDock, LinearLayout.LayoutParams(dp(hierarchyWidth), -1))
        val hierarchyHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        hierarchyHeader.addView(text("JERARQUÍA", 9f, TEXT, true),
            LinearLayout.LayoutParams(0, dp(30), 1f))
        hierarchyHeader.addView(compactBtn("＋", { openEditor("Add") }, true, 28),
            LinearLayout.LayoutParams(dp(30), dp(30)))
        hierarchyHeader.addView(compactBtn("▣", { createSceneCollection() }, false, 28),
            LinearLayout.LayoutParams(dp(30), dp(30)))
        hierarchyDock.addView(hierarchyHeader)
        val hierarchyScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            setBackgroundColor(0xff171422.toInt())
        }
        val hierarchyContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        hierarchyScroll.addView(hierarchyContent)
        wideHierarchyPanel = hierarchyContent
        hierarchyDock.addView(hierarchyScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        workspace.addView(canvas, LinearLayout.LayoutParams(0, -1, 1f))

        val inspectorWidth = (resources.configuration.screenWidthDp * 0.235f).toInt().coerceIn(204, 252)
        val inspectorDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(4))
            setBackgroundColor(0xff100e19.toInt())
        }
        wideInspectorDock = inspectorDock
        workspace.addView(inspectorDock, LinearLayout.LayoutParams(dp(inspectorWidth), -1))
        inspectorDock.addView(text("INSPECTOR", 9f, TEXT, true),
            LinearLayout.LayoutParams(-1, dp(28)))
        val tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xff171422.toInt())
        }
        tabStrip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val inspectorTabs = listOf(
            "Transform", "Materials", "UV", "Modifiers", "Animation", "Physics",
            "Rig", "Camera", "Effects", "2D", "Assets", "Shaders", "Export"
        )
        val shortTabs = mapOf(
            "Transform" to "TRANS", "Materials" to "MAT", "UV" to "UV",
            "Modifiers" to "MODS", "Animation" to "ANIM", "Physics" to "FÍS",
            "Rig" to "RIG", "Camera" to "CAM", "Effects" to "FX",
            "2D" to "2D", "Assets" to "ASSET", "Shaders" to "GLSL", "Export" to "EXP"
        )
        inspectorTabs.forEach { name ->
            val tabButton = compactBtn(shortTabs[name] ?: name, { openEditor(name) }, activeTab == name, 36)
            tabButton.contentDescription = editorTabLabel(name)
            tabButtons[name] = tabButton
            tabStrip.addView(tabButton, LinearLayout.LayoutParams(-2, dp(31)).apply {
                rightMargin = dp(3); topMargin = dp(2); bottomMargin = dp(2)
            })
        }
        tabsScroll.addView(tabStrip)
        inspectorDock.addView(tabsScroll, LinearLayout.LayoutParams(-1, dp(36)))

        val inspectorScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(SURFACE)
        }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(7), dp(7), dp(9))
        }
        inspectorScroll.addView(panel)
        inspectorDock.addView(inspectorScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        buildWideHierarchyPanel()
        buildPanel()
        buildWideTimeline()
        refreshWideDockVisibility()
        val footer = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            setBackgroundColor(0xff0d0b17.toInt())
        }
        footer.addView(text("GEMA ENGINE · STUDIO 3D", 9f, MUTED, true),
            LinearLayout.LayoutParams(0, dp(24), 1f))
        footerInfo = text(project.scene.nodes.size.toString() + " OBJ  ·  " +
            project.rigs.sumOf { it.bones.size } + " HUESOS  ·  " + project.scene.cameras.size + " CAM", 9f, MUTED)
        footer.addView(footerInfo)
        root.addView(footer)
        pushSceneToRenderer()
        setContentView(root)
        glView.onResume()
    }

    private fun switchEditorWorkspace(workspaceId: String) {
        val preset = EditorWorkspaceRegistry.find(workspaceId) ?: return
        if (preset.stage == EditorWorkspaceStage.PLANNED) {
            toast(preset.label + ": " + preset.description + " Esta área todavía no está implementada.")
            return
        }
        activeWorkspaceId = preset.id
        wideViewportMaximized = false
        when (preset.id) {
            "layout" -> {
                activeTab = "Transform"
                meshEditMode = false
                weightPaintMode = false
                clearMeshComponentSelection()
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = true
                wideConsoleVisible = false
            }
            "modeling" -> {
                activeTab = "Transform"
                weightPaintMode = false
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = false
                wideConsoleVisible = false
            }
            "uv-editing" -> {
                activeTab = "UV"
                meshEditMode = false
                weightPaintMode = false
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = false
                wideConsoleVisible = false
            }
            "shading" -> {
                activeTab = "Materials"
                meshEditMode = false
                weightPaintMode = false
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = false
                wideConsoleVisible = false
            }
            "animation" -> {
                activeTab = "Animation"
                meshEditMode = false
                weightPaintMode = false
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = true
                wideConsoleVisible = false
            }
            "rigging" -> {
                activeTab = "Rig"
                meshEditMode = false
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = true
                wideConsoleVisible = false
            }
            "2d-animation" -> {
                activeTab = "2D"
                meshEditMode = false
                weightPaintMode = false
                wideHierarchyVisible = true
                wideInspectorVisible = true
                wideTimelineVisible = true
                wideConsoleVisible = false
            }
        }
        buildWorkspaceToolRail(wideToolRailContent ?: return)
        updateWorkspaceButtons()
        openEditor(activeTab)
        refreshWideDockVisibility()
    }

    private fun updateWorkspaceButtons() {
        workspaceButtons.forEach { (id, button) ->
            val preset = EditorWorkspaceRegistry.find(id) ?: return@forEach
            val active = activeWorkspaceId == id
            button.text = preset.label.uppercase()
            applyButtonStyle(button, active)
            button.alpha = if (preset.stage == EditorWorkspaceStage.PLANNED) 0.48f else 1f
        }
    }

    private fun editorModeLabel(): String = when {
        weightPaintMode -> "PESOS"
        meshEditMode -> "EDIT"
        else -> "OBJETO"
    }

    private fun updateModeMenuButton() {
        modeMenuButton?.let { button ->
            button.text = editorModeLabel()
            applyButtonStyle(button, meshEditMode || weightPaintMode)
        }
    }

    private fun showEditorModeMenu() {
        val options = arrayOf(
            "Modo Objeto",
            "Modo Edición",
            "Pintura de pesos",
            "Esculpir · próximamente",
            "Pintura de vértices · próximamente",
            "Pintura de texturas · próximamente"
        )
        AlertDialog.Builder(this)
            .setTitle("Modo de interacción")
            .setItems(options) { _, index ->
                when (index) {
                    0 -> {
                        meshEditMode = false
                        weightPaintMode = false
                        clearMeshComponentSelection()
                        openEditor(activeTab)
                    }
                    1 -> {
                        val node = selectedNode()
                        if (node == null) {
                            toast("Selecciona una malla en la jerarquía.")
                        } else if (node.modifiers.any { it.enabled }) {
                            toast("Aplica o desactiva la pila de modificadores antes de editar la malla.")
                        } else {
                            if (node.mesh == null) {
                                node.mesh = MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                            }
                            meshEditMode = true
                            weightPaintMode = false
                            clearMeshComponentSelection()
                            activeTab = "Transform"
                            activeWorkspaceId = "modeling"
                            openEditor(activeTab)
                        }
                    }
                    2 -> {
                        val node = selectedNode()
                        if (node == null || node.mesh == null || project.rigs.isEmpty()) {
                            toast("La pintura de pesos necesita una malla y un armature.")
                        } else {
                            meshEditMode = false
                            weightPaintMode = true
                            activeTab = "Rig"
                            activeWorkspaceId = "rigging"
                            openEditor(activeTab)
                        }
                    }
                    else -> toast("Este modo forma parte de la hoja de ruta Blender-like, pero todavía no está construido.")
                }
            }
            .show()
    }

    private fun updateTabButtons() {
        tabButtons.forEach { (name, button) ->
            val label = when (name) {
                "Transform" -> "TRANS"
                "Materials" -> "MAT"
                "Modifiers" -> "MODS"
                "Animation" -> "ANIM"
                "Physics" -> "FÍS"
                "Camera" -> "CAM"
                "Effects" -> "FX"
                "Assets" -> "ASSET"
                "Shaders" -> "GLSL"
                "Export" -> "EXP"
                else -> editorTabLabel(name).uppercase()
            }
            button.text = if (activeTab == name) "● $label" else label
            applyButtonStyle(button, activeTab == name)
        }
    }

    private fun updatePrecisionButtons() {
        if (!editorOpen) return
        precisionSpaceButton?.let { button ->
            button.text = transformSpace
            applyButtonStyle(button, transformSpace == "WORLD")
        }
        precisionSnapButton?.let { button ->
            button.text = if (snapEnabled) "IMÁN ON" else "IMÁN OFF"
            applyButtonStyle(button, snapEnabled)
        }
    }

    private fun updateModeButtons() {
        val glyphs = mapOf("MOVE" to "✥", "ROTATE" to "⟳", "SCALE" to "⤢")
        modeButtons.forEach { (name, button) ->
            button.text = glyphs[name] ?: modeLabel(name)
            button.contentDescription = modeLabel(name)
            applyButtonStyle(button, transformMode == name)
        }
        updateModeMenuButton()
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
        if (node.locked || !node.visible || !sceneCollectionVisible(node.collectionId)) return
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
            "Materials" -> materialsPanel()
            "UV" -> uvPanel()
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

    private fun refreshWideDockVisibility() {
        val maximized = wideViewportMaximized
        wideToolRail?.visibility = if (maximized) View.GONE else View.VISIBLE
        wideHierarchyDock?.visibility =
            if (!maximized && wideHierarchyVisible) View.VISIBLE else View.GONE
        wideInspectorDock?.visibility =
            if (!maximized && wideInspectorVisible) View.VISIBLE else View.GONE
        wideTimelineDock?.visibility =
            if (!maximized && wideTimelineVisible) View.VISIBLE else View.GONE
        wideConsoleDock?.visibility =
            if (!maximized && wideConsoleVisible) View.VISIBLE else View.GONE
        val hasBottomContent = !maximized && (wideTimelineVisible || wideConsoleVisible)
        wideBottomDock?.visibility = if (hasBottomContent) View.VISIBLE else View.GONE
        val timelineParams = wideTimelineDock?.layoutParams as? LinearLayout.LayoutParams
        if (timelineParams != null) {
            timelineParams.width = 0
            timelineParams.weight = if (wideConsoleVisible && !maximized) 2.25f else 1f
            wideTimelineDock?.layoutParams = timelineParams
        }
        val consoleParams = wideConsoleDock?.layoutParams as? LinearLayout.LayoutParams
        if (consoleParams != null) {
            consoleParams.width = 0
            consoleParams.weight = if (wideConsoleVisible && !maximized) 0.95f else 0f
            wideConsoleDock?.layoutParams = consoleParams
        }
        wideDockButtons["hierarchy"]?.let { applyButtonStyle(it, wideHierarchyVisible && !maximized) }
        wideDockButtons["inspector"]?.let { applyButtonStyle(it, wideInspectorVisible && !maximized) }
        wideDockButtons["timeline"]?.let { applyButtonStyle(it, wideTimelineVisible && !maximized) }
        wideDockButtons["console"]?.let { applyButtonStyle(it, wideConsoleVisible && !maximized) }
        wideDockButtons["maximize"]?.let { applyButtonStyle(it, maximized) }
    }

    private fun buildWideHierarchyPanel() {
        val target = wideHierarchyPanel ?: return
        target.removeAllViews()
        val collectionHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        collectionHeader.addView(text("COLECCIONES", 8f, MUTED, true),
            LinearLayout.LayoutParams(0, dp(25), 1f))
        collectionHeader.addView(compactBtn("＋", { createSceneCollection() }, true, 28),
            LinearLayout.LayoutParams(dp(30), dp(27)))
        target.addView(collectionHeader)

        fun addObjectRow(node: SceneNode) {
            val depth = hierarchyDepth(node)
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(5 + depth * 8), 0, dp(1), 0)
            }
            val glyph = if (node.id == selectedId) "◆ " else if (depth == 0) "◇ " else "└ "
            row.addView(text(glyph + node.name, 9f,
                if (node.id == selectedId) ACCENT else if (node.visible) TEXT else MUTED,
                node.id == selectedId), LinearLayout.LayoutParams(0, dp(31), 1f))
            row.addView(compactBtn(if (node.visible) "◉" else "○", {
                setNodeVisibility(node, !node.visible)
            }, node.visible, 24).apply {
                contentDescription = if (node.visible) "Ocultar objeto" else "Mostrar objeto"
            }, LinearLayout.LayoutParams(dp(26), dp(29)))
            row.addView(compactBtn(if (node.locked) "L" else "U", {
                setNodeLocked(node, !node.locked)
            }, node.locked, 24).apply {
                contentDescription = if (node.locked) "Desbloquear transformaciones" else "Bloquear transformaciones"
            }, LinearLayout.LayoutParams(dp(26), dp(29)))
            row.addView(compactBtn("⋯", { objectActions(node) }, false, 24),
                LinearLayout.LayoutParams(dp(26), dp(29)))
            row.setOnClickListener {
                if (selectedId != node.id) {
                    meshEditMode = false
                    weightPaintMode = false
                    clearMeshComponentSelection()
                }
                selectedId = node.id
                activeCollectionId = node.collectionId ?: "collection-main"
                pushSceneToRenderer()
                openEditor("Transform")
            }
            row.setBackgroundColor(if (node.id == selectedId) 0xff2b1e42.toInt() else Color.TRANSPARENT)
            target.addView(row, LinearLayout.LayoutParams(-1, dp(32)))
        }

        val orderedNodes = hierarchyOrderedNodes()
        val collectionIds = project.scene.collections.map { it.id }.toSet()
        project.scene.collections.forEach { collection ->
            val collectionRow = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(1), 0)
                setBackgroundColor(if (activeCollectionId == collection.id) 0xff211a31.toInt() else 0xff171422.toInt())
            }
            collectionRow.addView(compactBtn(
                if (collection.collapsed) "›" else "⌄",
                {
                    collection.collapsed = !collection.collapsed
                    saveAutosave()
                    buildWideHierarchyPanel()
                }, collection.collapsed, 24
            ), LinearLayout.LayoutParams(dp(25), dp(29)))
            collectionRow.addView(text("▣  " + collection.name, 9f,
                if (activeCollectionId == collection.id) ACCENT else TEXT,
                activeCollectionId == collection.id),
                LinearLayout.LayoutParams(0, dp(29), 1f))
            collectionRow.addView(compactBtn(if (collection.visible) "◉" else "○", {
                setCollectionVisibility(collection, !collection.visible)
            }, collection.visible, 24), LinearLayout.LayoutParams(dp(26), dp(29)))
            collectionRow.addView(compactBtn("⋯", {
                collectionActions(collection)
            }, false, 24), LinearLayout.LayoutParams(dp(26), dp(29)))
            collectionRow.setOnClickListener {
                activeCollectionId = collection.id
                buildWideHierarchyPanel()
            }
            target.addView(collectionRow, LinearLayout.LayoutParams(-1, dp(30)))
            if (!collection.collapsed) {
                orderedNodes.filter { it.collectionId == collection.id }.forEach { addObjectRow(it) }
            }
        }
        val unassigned = orderedNodes.filter { it.collectionId == null || it.collectionId !in collectionIds }
        if (unassigned.isNotEmpty()) {
            unassigned.forEach { addObjectRow(it) }
        }
        if (orderedNodes.isEmpty()) {
            target.addView(text("Escena vacía · pulsa + para añadir un objeto.", 9f, MUTED))
        }
        target.addView(text(
            project.scene.collections.size.toString() + " colecciones · " +
                project.scene.nodes.size.toString() + " objetos",
            8f, MUTED
        ), LinearLayout.LayoutParams(-1, dp(23)))
    }

    private fun sceneCollectionVisible(collectionId: String?): Boolean {
        var currentId = collectionId ?: "collection-main"
        val visited = mutableSetOf<String>()
        while (visited.add(currentId)) {
            val collection = project.scene.collections.firstOrNull { it.id == currentId } ?: return true
            if (!collection.visible) return false
            currentId = collection.parentId ?: break
        }
        return true
    }

    private fun createSceneCollection() {
        recordUndo()
        val collection = SceneCollection(
            id = UUID.randomUUID().toString(),
            name = "Collection " + (project.scene.collections.size + 1)
        )
        project.scene.collections.add(collection)
        activeCollectionId = collection.id
        saveAutosave()
        buildWideHierarchyPanel()
        toast("Colección creada.")
    }

    private fun setCollectionVisibility(collection: SceneCollection, visible: Boolean) {
        if (collection.visible == visible) return
        recordUndo()
        collection.visible = visible
        if (!visible && selectedNode()?.collectionId == collection.id) {
            meshEditMode = false
            weightPaintMode = false
            clearMeshComponentSelection()
        }
        pushSceneToRenderer()
        saveAutosave()
        buildWideHierarchyPanel()
        if (selectedNode()?.collectionId == collection.id) buildPanel()
        toast(if (visible) "Colección visible." else "Colección oculta.")
    }

    private fun renameSceneCollection(collection: SceneCollection) {
        val input = EditText(this).apply { setText(collection.name); selectAll() }
        AlertDialog.Builder(this).setTitle("Renombrar colección").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    recordUndo()
                    collection.name = name
                    saveAutosave()
                    buildWideHierarchyPanel()
                }
            }.show()
    }

    private fun moveNodeToCollection(node: SceneNode, collection: SceneCollection) {
        if (node.collectionId == collection.id) {
            toast("El objeto ya pertenece a esta colección.")
            return
        }
        recordUndo()
        node.collectionId = collection.id
        activeCollectionId = collection.id
        saveAutosave()
        buildWideHierarchyPanel()
        toast("Objeto movido a " + collection.name + ".")
    }

    private fun moveSelectedNodeToCollection(collection: SceneCollection) {
        val node = selectedNode() ?: run {
            toast("Selecciona un objeto en el Outliner.")
            return
        }
        moveNodeToCollection(node, collection)
    }

    private fun collectionActions(collection: SceneCollection) {
        val actions = mutableListOf(
            "Seleccionar colección",
            if (collection.visible) "Ocultar colección" else "Mostrar colección",
            if (collection.collapsed) "Expandir colección" else "Contraer colección",
            "Renombrar colección",
            "Mover objeto seleccionado aquí"
        )
        if (collection.id != "collection-main") actions.add("Eliminar colección")
        AlertDialog.Builder(this).setTitle(collection.name)
            .setItems(actions.toTypedArray()) { _, choice ->
                when (actions[choice]) {
                    "Seleccionar colección" -> {
                        activeCollectionId = collection.id
                        buildWideHierarchyPanel()
                    }
                    "Ocultar colección" -> setCollectionVisibility(collection, false)
                    "Mostrar colección" -> setCollectionVisibility(collection, true)
                    "Expandir colección" -> {
                        collection.collapsed = false
                        buildWideHierarchyPanel()
                    }
                    "Contraer colección" -> {
                        collection.collapsed = true
                        buildWideHierarchyPanel()
                    }
                    "Renombrar colección" -> renameSceneCollection(collection)
                    "Mover objeto seleccionado aquí" -> moveSelectedNodeToCollection(collection)
                    "Eliminar colección" -> {
                        AlertDialog.Builder(this).setTitle("Eliminar colección")
                            .setMessage("Los objetos se moverán a la colección principal.")
                            .setNegativeButton("Cancelar", null)
                            .setPositiveButton("Eliminar") { _, _ ->
                                recordUndo()
                                project.scene.nodes.filter { it.collectionId == collection.id }
                                    .forEach { it.collectionId = "collection-main" }
                                project.scene.collections.remove(collection)
                                if (activeCollectionId == collection.id) activeCollectionId = "collection-main"
                                saveAutosave()
                                pushSceneToRenderer()
                                buildWideHierarchyPanel()
                            }.show()
                    }
                }
            }.show()
    }

    private fun setNodeVisibility(node: SceneNode, visible: Boolean) {
        if (node.visible == visible) return
        recordUndo()
        node.visible = visible
        if (!visible && selectedId == node.id) {
            meshEditMode = false
            weightPaintMode = false
            clearMeshComponentSelection()
        }
        pushSceneToRenderer()
        saveAutosave()
        if (editorOpen) {
            buildWideHierarchyPanel()
            buildPanel()
        }
        gizmoView?.invalidate()
        toast(if (visible) "Objeto visible." else "Objeto oculto en el viewport.")
    }

    private fun setNodeLocked(node: SceneNode, locked: Boolean) {
        if (node.locked == locked) return
        recordUndo()
        node.locked = locked
        if (locked && selectedId == node.id) {
            meshEditMode = false
            weightPaintMode = false
            clearMeshComponentSelection()
        }
        buildWideHierarchyPanel()
        if (selectedId == node.id) buildPanel()
        gizmoView?.invalidate()
        saveAutosave()
        toast(if (locked) "Transformaciones bloqueadas." else "Transformaciones desbloqueadas.")
    }

    private fun revealAllSceneNodes() {
        val hidden = project.scene.nodes.filterNot { it.visible }
        if (hidden.isEmpty()) {
            toast("No hay objetos ocultos.")
            return
        }
        recordUndo()
        hidden.forEach { it.visible = true }
        pushSceneToRenderer()
        saveAutosave()
        buildWideHierarchyPanel()
        toast(hidden.size.toString() + " objetos revelados.")
    }

    private fun setMeshSelectionMode(mode: String) {
        val node = selectedNode() ?: run {
            toast("Selecciona primero una malla.")
            return
        }
        if (node.locked) {
            toast("Desbloquea el objeto antes de editar su malla.")
            return
        }
        if (!meshEditMode) {
            if (node.modifiers.any { it.enabled }) {
                toast("Aplica o desactiva los modificadores antes de entrar en Edit Mode.")
                return
            }
            if (node.mesh == null) node.mesh = MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
            meshEditMode = true
        }
        weightPaintMode = false
        meshSelectionMode = mode
        clearMeshComponentSelection()
        when (mode) {
            "VERTEX" -> selectedVertexIndex = 0
            "EDGE" -> selectedEdgeIndex = 0
            "FACE" -> selectedFaceIndex = 0
        }
        openEditor("Transform")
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
            row.addView(btn(name + "−", {
                recordUndo()
                update(axis, -1f)
                pushSceneToRenderer()
                openEditor("Transform")
            }))
            row.addView(btn(name + "+", {
                recordUndo()
                update(axis, 1f)
                pushSceneToRenderer()
                openEditor("Transform")
            }))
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
                val v = fields.mapIndexed { index, field ->
                    field.text.toString().toFloatOrNull()
                        ?.takeIf { it.isFinite() } ?: values[index]
                }
                node.transform.position = Vec3(v[0],v[1],v[2])
                node.transform.rotationEuler = Vec3(v[3],v[4],v[5])
                node.transform.scale = Vec3(v[6].coerceAtLeast(0.01f),v[7].coerceAtLeast(0.01f),v[8].coerceAtLeast(0.01f))
                pushSceneToRenderer(); openEditor("Transform")
            }.show()
    }

    private fun modifierLabel(type: String): String = when (type) {
        "SUBDIVISION" -> "Subdivisión uniforme"
        "LOOP_SUBDIVISION" -> "Subdivisión Loop"
        "SMOOTH" -> "Suavizado Laplaciano"
        "MIRROR" -> "Espejo"
        else -> type
    }

    private fun modifiersPanel() {
        val node = selectedNode() ?: run {
            section("Modificadores", "Selecciona un objeto")
            return
        }
        section("Pila de modificadores", node.name)
        panel.addView(text(
            "Los modificadores se evalúan sobre una copia de la malla. La geometría original se conserva hasta que elijas Aplicar pila.",
            10f, MUTED
        ))

        fun addModifier(type: String, title: String, strength: Float = 0.35f) {
            if (node.modifiers.size >= 12) {
                toast("La pila está limitada a 12 modificadores.")
                return
            }
            recordUndo()
            val count = node.modifiers.count { it.type == type } + 1
            val label = title + " " + count
            node.modifiers.add(
                MeshModifier(
                    type = type,
                    name = label,
                    iterations = 1,
                    strength = strength
                )
            )
            pushSceneToRenderer()
            saveAutosave()
            openEditor("Modifiers")
        }

        val firstRow = LinearLayout(this)
        firstRow.addView(btn("+ Subdivisión", {
            addModifier("SUBDIVISION", "Subdivisión")
        }, true), LinearLayout.LayoutParams(0, dp(46), 1f))
        firstRow.addView(btn("+ Loop", {
            addModifier("LOOP_SUBDIVISION", "Loop")
        }), LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(8) })
        panel.addView(firstRow)

        val secondRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        secondRow.addView(btn("+ Suavizado", {
            addModifier("SMOOTH", "Suavizado", 0.25f)
        }), LinearLayout.LayoutParams(0, dp(46), 1f))
        secondRow.addView(btn("+ Espejo", {
            if (node.modifiers.size >= 12) {
                toast("La pila está limitada a 12 modificadores.")
            } else {
                recordUndo()
                node.modifiers.add(
                    MeshModifier(
                        type = "MIRROR",
                        name = "Espejo",
                        axis = "X",
                        mergeCenter = true
                    )
                )
                pushSceneToRenderer()
                saveAutosave()
                openEditor("Modifiers")
            }
        }), LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(8) })
        panel.addView(secondRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })

        val baseForPreview = node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
        val hasEnabledModifiers = node.modifiers.any { it.enabled }
        val previewResult = meshWithModifierPreview(node, baseForPreview)
        val evaluatedPreview = if (hasEnabledModifiers && previewResult.second)
            previewResult.first else if (hasEnabledModifiers) null else baseForPreview
        panel.addView(text(
            when {
                !hasEnabledModifiers -> "Vista previa desactivada · se muestra la malla base."
                evaluatedPreview != null -> "Vista previa activa · " + evaluatedPreview.positions.size + " vértices."
                else -> "No se pudo evaluar la pila. Revisa la topología o el límite de geometría."
            },
            10f,
            if (!hasEnabledModifiers || evaluatedPreview != null) ACCENT else 0xffffbb78.toInt(),
            true
        ), LinearLayout.LayoutParams(-1, dp(30)).apply { topMargin = dp(6) })

        if (node.modifiers.isEmpty()) {
            panel.addView(text("Todavía no hay modificadores. Añade subdivisión, suavizado o espejo para generar una vista previa no destructiva.",
                11f, MUTED), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            return
        }

        node.modifiers.forEachIndexed { index, modifier ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = panelBackground(modifier.enabled)
            }
            val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            heading.addView(text(
                (index + 1).toString() + ".  " + modifier.name,
                12f, if (modifier.enabled) TEXT else MUTED, true
            ), LinearLayout.LayoutParams(0, dp(34), 1f))
            heading.addView(btn(if (modifier.enabled) "Vista ON" else "Vista OFF", {
                recordUndo()
                modifier.enabled = !modifier.enabled
                pushSceneToRenderer()
                saveAutosave()
                openEditor("Modifiers")
            }, modifier.enabled))
            heading.addView(btn("×", {
                recordUndo()
                node.modifiers.removeAt(index)
                pushSceneToRenderer()
                saveAutosave()
                openEditor("Modifiers")
            }))
            card.addView(heading)

            card.addView(text(modifierLabel(modifier.type), 10f, ACCENT, true))
            if (modifier.type == "MIRROR") {
                val mirrorSettings = LinearLayout(this)
                mirrorSettings.addView(btn("Eje  " + modifier.axis, {
                    recordUndo()
                    modifier.axis = when (modifier.axis) {
                        "X" -> "Y"
                        "Y" -> "Z"
                        else -> "X"
                    }
                    pushSceneToRenderer()
                    saveAutosave()
                    openEditor("Modifiers")
                }, true), LinearLayout.LayoutParams(0, dp(42), 1f))
                mirrorSettings.addView(btn(
                    if (modifier.mergeCenter) "Soldar centro: ON" else "Soldar centro: OFF",
                    {
                        recordUndo()
                        modifier.mergeCenter = !modifier.mergeCenter
                        pushSceneToRenderer()
                        saveAutosave()
                        openEditor("Modifiers")
                    },
                    modifier.mergeCenter
                ), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(7) })
                card.addView(mirrorSettings)
                card.addView(text(
                    "Pensado para modelar desde media geometría. La soldadura une los vértices que estén cerca del plano elegido.",
                    9f, MUTED
                ))
            } else {
                val settings = LinearLayout(this)
                settings.addView(btn("Iteraciones −", {
                recordUndo()
                modifier.iterations = (modifier.iterations - 1).coerceAtLeast(1)
                pushSceneToRenderer()
                saveAutosave()
                openEditor("Modifiers")
            }))
            settings.addView(text("Nivel " + modifier.iterations, 10f, TEXT).apply {
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
            settings.addView(btn("Iteraciones +", {
                recordUndo()
                modifier.iterations = (modifier.iterations + 1).coerceAtMost(2)
                pushSceneToRenderer()
                saveAutosave()
                openEditor("Modifiers")
            }))
                card.addView(settings)
            }

            if (modifier.type == "SMOOTH") {
                val strengthLabel = text("Fuerza  %.2f".format(modifier.strength), 10f, MUTED)
                card.addView(strengthLabel)
                card.addView(SeekBar(this).apply {
                    max = 100
                    progress = (modifier.strength * 100f).toInt().coerceIn(1, 100)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seek: SeekBar?, value: Int, fromUser: Boolean) {
                            if (fromUser) {
                                modifier.strength = (value / 100f).coerceIn(0.01f, 1f)
                                strengthLabel.text = "Fuerza  %.2f".format(modifier.strength)
                            }
                        }
                        override fun onStartTrackingTouch(seek: SeekBar?) { recordUndo() }
                        override fun onStopTrackingTouch(seek: SeekBar?) {
                            pushSceneToRenderer()
                            saveAutosave()
                        }
                    })
                })
            }

            val order = LinearLayout(this)
            order.addView(btn("Subir", {
                if (index > 0) {
                    recordUndo()
                    val item = node.modifiers.removeAt(index)
                    node.modifiers.add(index - 1, item)
                    pushSceneToRenderer()
                    saveAutosave()
                    openEditor("Modifiers")
                }
            }, index > 0))
            order.addView(btn("Bajar", {
                if (index < node.modifiers.lastIndex) {
                    recordUndo()
                    val item = node.modifiers.removeAt(index)
                    node.modifiers.add(index + 1, item)
                    pushSceneToRenderer()
                    saveAutosave()
                    openEditor("Modifiers")
                }
            }, index < node.modifiers.lastIndex))
            card.addView(order)
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        panel.addView(text(
            "La vista previa evalúa la pila en orden: Subdivisión, Loop, Suavizado y Espejo. Cada operación tiene límites para proteger la memoria del móvil.",
            9f, MUTED
        ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        panel.addView(btn("Aplicar pila a la malla · destructivo", {
            AlertDialog.Builder(this)
                .setTitle("Aplicar modificadores")
                .setMessage("Se reemplazará la malla base por el resultado evaluado y se vaciará la pila. Esta operación se puede deshacer.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Aplicar") { _, _ ->
                    val snapshot = try { ProjectCodec.encode(project) } catch (_: Exception) { "" }
                    if (snapshot.isBlank()) {
                        toast("No se pudo crear un punto de restauración.")
                    } else if (MeshModifierStack.applyToSource(node, project.primitiveKinds[node.id])) {
                        undoHistory.addLast(snapshot)
                        while (undoHistory.size > 12) undoHistory.removeFirst()
                        redoHistory.clear()
                        clearMeshComponentSelection()
                        selectedVertexIndex = 0
                        selectedEdgeIndex = 0
                        selectedFaceIndex = 0
                        meshEditMode = false
                        pushSceneToRenderer()
                        saveAutosave()
                        toast("Pila aplicada a la malla.")
                        openEditor("Modifiers")
                    } else {
                        toast("No se pudo evaluar la pila. Revisa los límites o la topología.")
                    }
                }
                .show()
        }, true), LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(14) })
    }

    private fun materialsPanel() {
        val node = selectedNode() ?: run { section("Materiales", "Selecciona un objeto"); return }
        section("Materiales y texturas", node.name)
        panel.addView(text("Color base", 11f, MUTED))
        val colors = listOf(0xffdbe5ef.toInt(),ACCENT,0xffffa45b.toInt(),0xff9b82ef.toInt(),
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

    private fun generatePlanarUv(mesh: MeshData): String {
        if (mesh.positions.isEmpty()) return "Malla vacía"
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        mesh.positions.forEach { point ->
            minX = minOf(minX, point.x); maxX = maxOf(maxX, point.x)
            minY = minOf(minY, point.y); maxY = maxOf(maxY, point.y)
            minZ = minOf(minZ, point.z); maxZ = maxOf(maxZ, point.z)
        }
        val ranges = listOf(maxX - minX, maxY - minY, maxZ - minZ)
        val axes = ranges.indices.sortedByDescending { ranges[it] }.take(2)
        fun component(point: Vec3, axis: Int): Float = when (axis) {
            0 -> point.x
            1 -> point.y
            else -> point.z
        }
        fun minimum(axis: Int): Float = when (axis) {
            0 -> minX
            1 -> minY
            else -> minZ
        }
        fun range(axis: Int): Float = ranges[axis].coerceAtLeast(0.0001f)
        mesh.texCoords0.clear()
        mesh.positions.forEach { point ->
            val first = ((component(point, axes[0]) - minimum(axes[0])) / range(axes[0])).coerceIn(0f, 1f)
            val second = ((component(point, axes[1]) - minimum(axes[1])) / range(axes[1])).coerceIn(0f, 1f)
            mesh.texCoords0.add(Vec2(first, second))
        }
        val axisNames = listOf("X", "Y", "Z")
        return axisNames[axes[0]] + " / " + axisNames[axes[1]]
    }

    private fun applyUvOperation(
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
            try {
                project = ProjectCodec.decode(snapshot)
                pushSceneToRenderer()
            } catch (_: Exception) { }
            toast("La edición UV falló: " + (error.message ?: "error desconocido"))
            return
        }
        if (!changed) {
            try {
                project = ProjectCodec.decode(snapshot)
                pushSceneToRenderer()
            } catch (error: Exception) {
                toast("No se pudo restaurar el modelo: " + error.message)
                return
            }
            toast(failureMessage)
            return
        }
        undoHistory.addLast(snapshot)
        while (undoHistory.size > 12) undoHistory.removeFirst()
        redoHistory.clear()
        pushSceneToRenderer()
        saveAutosave()
        toast(successMessage)
        openEditor("UV")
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
            "Visualiza TEXCOORD_0. Cambia entre puntos individuales e islas para editar el mapa UV.",
            10f, MUTED
        ))
        val hasCompleteUv = mesh.texCoords0.size == mesh.positions.size && mesh.positions.isNotEmpty()
        if (!hasCompleteUv) {
            panel.addView(text(
                if (mesh.texCoords0.isEmpty()) "Este modelo todavía no tiene coordenadas UV."
                else "El canal UV0 no coincide con los vértices. Puedes regenerarlo con una proyección planar.",
                11f, ACCENT, true
            ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            panel.addView(btn(
                if (mesh.texCoords0.isEmpty()) "Generar UV planar"
                else "Regenerar UV0 · reemplazar coordenadas",
                {
                    val generate = {
                        recordUndo()
                        val axes = generatePlanarUv(mesh)
                        selectedUvIndex = 0
                        pushSceneToRenderer()
                        saveAutosave()
                        toast("UV0 generado mediante proyección " + axes)
                        openEditor("UV")
                    }
                    if (mesh.texCoords0.isNotEmpty()) {
                        AlertDialog.Builder(this)
                            .setTitle("Reemplazar UV0")
                            .setMessage("Las coordenadas existentes están incompletas. Se reemplazarán por una proyección planar.")
                            .setNegativeButton("Cancelar", null)
                            .setPositiveButton("Regenerar") { _, _ -> generate() }
                            .show()
                    } else generate()
                },
                true
            ), LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
            panel.addView(btn("Generar UV por proyección cúbica", {
                applyUvOperation(
                    "Proyección cúbica generada y empaquetada.",
                    "No se pudo generar o empaquetar la proyección cúbica."
                ) {
                    UvEditing.generateBoxProjection(mesh) && UvEditing.packGrid(mesh, 0.025f)
                }
            }), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(7) })
            return
        }

        val uvIslands = UvEditing.islands(mesh)
        selectedUvIslandIndex = selectedUvIslandIndex.coerceIn(0, (uvIslands.size - 1).coerceAtLeast(0))
        selectedUvIsland = uvIslands.getOrNull(selectedUvIslandIndex)
        selectedUvIndex = selectedUvIndex.coerceIn(0, mesh.texCoords0.lastIndex)

        val modeRow = LinearLayout(this)
        modeRow.addView(btn(
            "Puntos UV",
            { uvSelectionMode = "POINT"; openEditor("UV") },
            uvSelectionMode == "POINT"
        ), LinearLayout.LayoutParams(0, dp(44), 1f))
        modeRow.addView(btn(
            "Islas · " + uvIslands.size,
            { uvSelectionMode = "ISLAND"; openEditor("UV") },
            uvSelectionMode == "ISLAND"
        ), LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(7) })
        panel.addView(modeRow)

        val selectionLabel = text("", 11f, ACCENT, true)
        fun refreshSelectionLabel(index: Int) {
            val uv = mesh.texCoords0.getOrNull(index) ?: return
            selectionLabel.text = "Vértice " + (index + 1) + " / " + mesh.texCoords0.size +
                "  ·  U %.3f  V %.3f".format(uv.x, uv.y)
        }
        fun refreshIslandLabel(index: Int) {
            val island = uvIslands.getOrNull(index) ?: return
            selectionLabel.text = "Isla " + (index + 1) + " / " + uvIslands.size +
                "  ·  " + island.faceIndices.size + " caras  ·  " +
                island.vertexIndices.size + " vértices"
        }
        if (uvSelectionMode == "ISLAND" && selectedUvIsland != null) {
            refreshIslandLabel(selectedUvIslandIndex)
        } else refreshSelectionLabel(selectedUvIndex)
        panel.addView(selectionLabel, LinearLayout.LayoutParams(-1, dp(30)).apply { topMargin = dp(6) })
        if (uvSelectionMode == "ISLAND" && selectedUvIsland?.sharedVertexIndices?.isNotEmpty() == true) {
            panel.addView(text(
                "Esta isla comparte índices de vértices con otra. Se bloquean sus transformaciones para evitar modificar ambas islas a la vez.",
                9f, 0xffffc477.toInt()
            ), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }

        panel.addView(UvMapEditorView(
            this,
            { mesh },
            { selectedUvIndex },
            { uvSelectionMode },
            { uvIslands },
            { selectedUvIslandIndex },
            { recordUndo() },
            { index ->
                selectedUvIndex = index
                refreshSelectionLabel(index)
            },
            { islandIndex ->
                selectedUvIslandIndex = islandIndex
                selectedUvIsland = uvIslands.getOrNull(islandIndex)
                selectedUvIsland?.vertexIndices?.minOrNull()?.let { selectedUvIndex = it }
                refreshIslandLabel(islandIndex)
            },
            { index, u, v ->
                mesh.texCoords0.getOrNull(index)?.let { uv ->
                    uv.x = u
                    uv.y = v
                    refreshSelectionLabel(index)
                    pushSceneToRenderer()
                }
            },
            { deltaU, deltaV ->
                selectedUvIsland?.let { island ->
                    UvEditing.translate(mesh, island, deltaU, deltaV)
                    pushSceneToRenderer()
                    refreshIslandLabel(selectedUvIslandIndex)
                }
            },
            { saveAutosave() }
        ), LinearLayout.LayoutParams(-1, dp(300)))

        if (uvSelectionMode == "ISLAND") {
            panel.addView(text(
                "Toca dentro de una isla y arrástrala para moverla. Las costuras se detectan donde las UV no coinciden.",
                9f, MUTED
            ))
            val transforms = LinearLayout(this)
            fun addIslandAction(label: String, message: String, operation: (UvIsland) -> Boolean) {
                transforms.addView(btn(label, {
                    val island = selectedUvIsland
                    if (island == null) {
                        toast("Selecciona primero una isla UV.")
                    } else {
                        applyUvOperation(message, "No se pudo transformar la isla.") {
                            operation(island)
                        }
                    }
                }), LinearLayout.LayoutParams(0, dp(42), 1f))
            }
            addIslandAction("Escala −", "Isla reducida.") { UvEditing.scale(mesh, it, 0.9f) }
            addIslandAction("Escala +", "Isla ampliada.") { UvEditing.scale(mesh, it, 1.1f) }
            panel.addView(transforms)
            val rotateRow = LinearLayout(this)
            rotateRow.addView(btn("Rotar −15°", {
                selectedUvIsland?.let { island ->
                    applyUvOperation("Isla girada −15°.", "No se pudo girar la isla.") {
                        UvEditing.rotate(mesh, island, -15f)
                    }
                } ?: toast("Selecciona primero una isla UV.")
            }), LinearLayout.LayoutParams(0, dp(42), 1f))
            rotateRow.addView(btn("Rotar +15°", {
                selectedUvIsland?.let { island ->
                    applyUvOperation("Isla girada +15°.", "No se pudo girar la isla.") {
                        UvEditing.rotate(mesh, island, 15f)
                    }
                } ?: toast("Selecciona primero una isla UV.")
            }), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(7) })
            panel.addView(rotateRow)
            panel.addView(btn("Empaquetar todas las islas · cuadrícula", {
                AlertDialog.Builder(this)
                    .setTitle("Empaquetar islas UV")
                    .setMessage("Coloca las islas en celdas dentro del espacio 0–1. El empaquetado es uniforme y sencillo; no optimiza la densidad de texeles.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Empaquetar") { _, _ ->
                        applyUvOperation("Islas empaquetadas en la cuadrícula 0–1.", "No se pudieron empaquetar: hay islas que comparten índices de vértices.") {
                            UvEditing.packGrid(mesh, 0.025f)
                        }
                    }
                    .show()
            }, true), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(7) })
        } else {
            panel.addView(text(
                "Arrastra los puntos UV individuales. Cambia a Islas UV para mover, escalar, girar o empaquetar grupos completos.",
                9f, MUTED
            ))
        }
        panel.addView(btn("Generar UV por proyección cúbica", {
            AlertDialog.Builder(this)
                .setTitle("Proyección cúbica")
                .setMessage("Crea islas por orientación de las caras, separa vértices cuando hace falta y las organiza en una cuadrícula 0–1. Reemplazará el UV0 actual.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Generar") { _, _ ->
                    applyUvOperation(
                        "Proyección cúbica generada y empaquetada.",
                        "No se pudo generar o empaquetar la proyección cúbica."
                    ) {
                        UvEditing.generateBoxProjection(mesh) && UvEditing.packGrid(mesh, 0.025f)
                    }
                }
                .show()
        }), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(7) })
        panel.addView(btn("Generar nueva proyección planar", {
            AlertDialog.Builder(this)
                .setTitle("Regenerar UV0")
                .setMessage("Esta acción reemplazará el mapa UV actual del objeto.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Regenerar") { _, _ ->
                    recordUndo()
                    val axes = generatePlanarUv(mesh)
                    selectedUvIndex = 0
                    pushSceneToRenderer()
                    saveAutosave()
                    toast("Nueva proyección planar: " + axes)
                    openEditor("UV")
                }
                .show()
        }))
    }

    private fun animationPanel() {
        if (project.scene.animations.isEmpty()) project.scene.animations.add(AnimationClip())
        val clip = activeClip()
        val node = selectedNode()
        section("Editor de animación", "Dope Sheet básico · clips y claves de transformación")

        val clipHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        clipHeader.addView(text("CLIPS", 9f, ACCENT, true),
            LinearLayout.LayoutParams(0, dp(30), 1f))
        clipHeader.addView(btn("＋ Nuevo", {
            recordUndo()
            project.scene.animations.add(AnimationClip("Animation " + (project.scene.animations.size + 1)))
            activeAnimationIndex = project.scene.animations.lastIndex
            currentTime = 0f
            saveAutosave()
            openEditor("Animation")
        }, true), LinearLayout.LayoutParams(dp(92), dp(34)))
        panel.addView(clipHeader)

        val clipList = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        project.scene.animations.forEachIndexed { index, item ->
            clipList.addView(btn(
                (if (index == activeAnimationIndex) "● " else "") + item.name,
                {
                    activeAnimationIndex = index
                    currentTime = 0f
                    TimelineEvaluator.apply(activeClip(), currentTime, project.scene)
                    openEditor("Animation")
                },
                index == activeAnimationIndex
            ), LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(4) })
        }
        panel.addView(clipList)

        val clipActions = LinearLayout(this)
        clipActions.addView(btn("Renombrar clip", {
            val input = EditText(this).apply { setText(clip.name); selectAll() }
            AlertDialog.Builder(this).setTitle("Nombre del clip").setView(input)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Guardar") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isNotEmpty()) {
                        recordUndo()
                        clip.name = name
                        saveAutosave()
                        openEditor("Animation")
                    }
                }.show()
        }))
        clipActions.addView(btn("Duración", {
            val input = EditText(this).apply {
                setText(clip.duration.toString())
                setSingleLine(true)
                setInputType(android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)
            }
            AlertDialog.Builder(this).setTitle("Duración en segundos").setView(input)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Aplicar") { _, _ ->
                    val value = input.text.toString().toFloatOrNull()
                    if (value == null || value <= 0f) {
                        toast("Introduce una duración mayor que cero.")
                    } else {
                        recordUndo()
                        clip.duration = value.coerceIn(0.1f, 3600f)
                        currentTime = currentTime.coerceIn(0f, clip.duration)
                        saveAutosave()
                        updateTimelineUi()
                        openEditor("Animation")
                    }
                }.show()
        }))
        clipActions.addView(btn("Eliminar clip", {
            if (project.scene.animations.size <= 1) {
                toast("El proyecto debe conservar al menos un clip.")
            } else {
                AlertDialog.Builder(this).setTitle("Eliminar clip")
                    .setMessage("Se eliminarán las pistas y keyframes de este clip.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Eliminar") { _, _ ->
                        recordUndo()
                        project.scene.animations.removeAt(activeAnimationIndex)
                        activeAnimationIndex = activeAnimationIndex.coerceAtMost(project.scene.animations.lastIndex)
                        currentTime = 0f
                        saveAutosave()
                        openEditor("Animation")
                    }.show()
            }
        }))
        panel.addView(clipActions)

        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        controls.addView(btn(if (playing) "Ⅱ Pausa" else "▶ Reproducir", {
            togglePlayback()
        }, true), LinearLayout.LayoutParams(0, dp(42), 1f))
        controls.addView(btn("+ Keyframe", { addKeyframe() }),
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(5) })
        controls.addView(btn("⏮ Inicio", {
            currentTime = 0f
            TimelineEvaluator.apply(clip, currentTime, project.scene)
            updateTimelineUi()
            pushSceneToRenderer()
        }), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(5) })
        panel.addView(controls)
        timelineLabel = text("Tiempo %.2f s / %.1f s".format(currentTime, clip.duration), 11f, ACCENT, true)
        panel.addView(timelineLabel)
        timelineSeek = SeekBar(this).apply {
            max = 1000
            progress = ((currentTime / clip.duration.coerceAtLeast(0.01f)) * 1000).toInt()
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
        panel.addView(timelineSeek)
        panel.addView(text(
            "Clip " + clip.name + " · " + clip.tracks.size + " pistas · " +
                clip.tracks.sumOf { it.keys.size } + " keyframes",
            10f, MUTED
        ))

        if (node != null) panel.addView(btn("Insertar clave para " + node.name, { addKeyframe() }, true))
        if (clip.tracks.isEmpty()) {
            panel.addView(text("Todavía no hay pistas. Selecciona un objeto y añade un keyframe.", 10f, MUTED))
        } else {
            clip.tracks.toList().forEach { track ->
                val trackedNode = project.scene.nodes.firstOrNull { it.id == track.nodeId }
                val trackCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    background = panelBackground()
                }
                val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                heading.addView(text(trackedNode?.name ?: "Objeto eliminado", 10f, TEXT, true),
                    LinearLayout.LayoutParams(0, dp(30), 1f))
                heading.addView(btn("Eliminar pista", {
                    recordUndo()
                    clip.tracks.remove(track)
                    saveAutosave()
                    openEditor("Animation")
                }), LinearLayout.LayoutParams(dp(94), dp(32)))
                trackCard.addView(heading)
                track.keys.toList().forEach { key ->
                    val keyRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                    keyRow.addView(text("◆  " + "%.2f s".format(key.time), 9f, ACCENT),
                        LinearLayout.LayoutParams(0, dp(27), 1f))
                    keyRow.addView(btn("Ir", {
                        currentTime = key.time.coerceIn(0f, clip.duration)
                        TimelineEvaluator.apply(clip, currentTime, project.scene)
                        updateTimelineUi()
                        pushSceneToRenderer()
                    }), LinearLayout.LayoutParams(dp(46), dp(28)))
                    keyRow.addView(btn("×", {
                        recordUndo()
                        track.keys.remove(key)
                        if (track.keys.isEmpty()) clip.tracks.remove(track)
                        saveAutosave()
                        openEditor("Animation")
                    }), LinearLayout.LayoutParams(dp(38), dp(28)))
                    trackCard.addView(keyRow)
                }
                panel.addView(trackCard, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(6)
                })
            }
        }
        panel.addView(text(
            "Interpolación lineal activa. El editor de curvas Bézier, Graph Editor, NLA y drivers se desarrollarán en fases posteriores.",
            9f, MUTED
        ), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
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
        listOf(0xfff1f5fa.toInt(), ACCENT, 0xffffa45b.toInt(), 0xff62d6a1.toInt(), 0xffe76f8a.toInt()).forEach { color ->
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
        val collectionId = project.scene.collections.firstOrNull { it.id == activeCollectionId }?.id
            ?: project.scene.collections.first().id
        project.scene.nodes.add(SceneNode(
            id, name, Transform(position = position), mesh = MeshFactory.create(kind),
            collectionId = collectionId
        ))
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
            physics=node.physics?.copy(velocity=node.physics!!.velocity.copy()),
            modifiers=node.modifiers.map { it.copy() }.toMutableList()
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
        activeAnimationIndex = activeAnimationIndex.coerceIn(0, project.scene.animations.lastIndex)
        return project.scene.animations[activeAnimationIndex]
    }
    private fun addKeyframe() {
        val node=selectedNode() ?: run { toast("Selecciona un objeto primero"); return }
        val clip=activeClip()
        var track=clip.tracks.firstOrNull { it.nodeId==node.id }
        recordUndo()
        if (track==null) { track=AnimationTrack(node.id); clip.tracks.add(track) }
        track.keys.removeAll { kotlin.math.abs(it.time-currentTime)<0.001f }
        track.keys.add(TransformKeyframe(currentTime,node.transform.position.copy(),node.transform.rotationEuler.copy(),node.transform.scale.copy()))
        track.keys.sortBy { it.time }; updateTimelineUi(); updateWideTimelineTracks(); toast("Keyframe añadido")
    }
    private fun updateTimelineUi() {
        val duration = activeClip().duration.coerceAtLeast(0.01f)
        if (::timelineLabel.isInitialized) timelineLabel.text = "Tiempo %.2f s / %.1f s".format(currentTime, duration)
        if (::timelineSeek.isInitialized) timelineSeek.progress =
            ((currentTime / duration) * 1000).toInt().coerceIn(0, 1000)
        wideTimelineLabel?.text = "%.2f s / %.1f s".format(currentTime, duration)
        wideTimelineSeek?.progress = ((currentTime / duration) * 1000).toInt().coerceIn(0, 1000)
        timelinePlayButton?.text = if (playing) "Ⅱ" else "▶"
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

    private fun modifierInputSignature(node: SceneNode, mesh: MeshData): Long {
        var hash = 1469598103934665603L
        fun add(value: Long) {
            hash = (hash xor value) * 1099511628211L
        }
        fun addFloat(value: Float) = add(value.toBits().toLong())
        add(mesh.positions.size.toLong())
        mesh.positions.forEach { point ->
            addFloat(point.x); addFloat(point.y); addFloat(point.z)
        }
        add(mesh.triangleIndices.size.toLong())
        mesh.triangleIndices.forEach { add(it.toLong()) }
        add(mesh.texCoords0.size.toLong())
        mesh.texCoords0.forEach { addFloat(it.x); addFloat(it.y) }
        add(mesh.normals.size.toLong())
        mesh.normals.forEach { addFloat(it.x); addFloat(it.y); addFloat(it.z) }
        add(mesh.tangents0.size.toLong())
        mesh.tangents0.forEach {
            addFloat(it.x); addFloat(it.y); addFloat(it.z); addFloat(it.w)
        }
        add(mesh.joints0.size.toLong())
        mesh.joints0.forEach { values -> values.forEach { add(it.toLong()) } }
        add(mesh.weights0.size.toLong())
        mesh.weights0.forEach {
            addFloat(it.x); addFloat(it.y); addFloat(it.z); addFloat(it.w)
        }
        node.modifiers.forEach { modifier ->
            add(modifier.type.hashCode().toLong())
            add(if (modifier.enabled) 1L else 0L)
            add(modifier.iterations.toLong())
            addFloat(modifier.strength)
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
        val result = if (cached != null && cached.signature == signature) {
            cached.evaluatedMesh
        } else {
            MeshModifierStack.evaluate(baseMesh, node.modifiers).also { evaluated ->
                modifierPreviewCache[node.id] = ModifierPreviewCacheEntry(signature, evaluated)
            }
        }
        return (result ?: baseMesh) to (result != null)
    }

    private fun pushSceneToRenderer() {
        if (!::renderer.isInitialized) return
        renderer.lights=project.lights.map { it.copy(position=it.position.copy(),color=it.color.copy()) }
        renderer.effects=project.effects.copy()
        val activeNodeIds = project.scene.nodes.map { it.id }.toSet()
        modifierPreviewCache.keys.retainAll(activeNodeIds)
        renderer.items=project.scene.nodes.filter { it.visible && sceneCollectionVisible(it.collectionId) }.map { node ->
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
                project.effects.wireframe,project.effects.outlines)
        }
        if (::viewportInfo.isInitialized) viewportInfo.text = (selectedNode()?.name ?: "Sin selección") + "  ·  " + project.scene.nodes.size + " objetos"
        requestViewportRender()
        meshSelectionOverlayView?.invalidate()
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
                stopTasks()
                meshEditMode = false
                weightPaintMode = false
                clearMeshComponentSelection()
                recordUndo()
                project=ProjectCodec.decode(String(bytes,Charsets.UTF_8))
                selectedId=project.scene.nodes.firstOrNull()?.id
                saveAutosave()
                toast("Proyecto GME cargado"); openEditor("Scene")
                return
            }
            val imported = AssetImporter.import(name, bytes, ::resolveExternalAsset)
            require(imported.parts.isNotEmpty()) { "El archivo no contiene mallas importables." }
            meshEditMode = false
            weightPaintMode = false
            clearMeshComponentSelection()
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
            saveAutosave()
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
        uniform1("uFogEnabled",if(effects.fog) 1f else 0f)
        uniform1("uFogDensity",0.035f)
        uniform3("uFogColor",Vec3(0.10f,0.12f,0.15f))
        uniform1("uVignetteEnabled",if(effects.vignette) 1f else 0f)
        uniform1("uVignetteStrength",0.55f)
        bindMap(program,"uTexture","uUseTexture",item.textureUri,0)
        bindMap(program,"uNormalTexture","uUseNormalTexture",item.normalTextureUri,1)
        bindMap(program,"uMetallicRoughnessTexture","uUseMetallicRoughnessTexture",item.metallicRoughnessTextureUri,2)
        bindMap(program,"uOcclusionTexture","uUseOcclusionTexture",item.occlusionTextureUri,3)
        bindMap(program,"uEmissiveTexture","uUseEmissiveTexture",item.emissiveTextureUri,4)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,item.vertices.size/3)
        for(location in intArrayOf(aPosition,aNormal,aTangent,aUv)) if(location>=0) GLES20.glDisableVertexAttribArray(location)
        for(unit in 0..4) { GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,0) }
        if(item.wireframe || (item.selected && item.outlines)) {
            val colorLine=if(item.selected) floatArrayOf(1f,0.58f,0.16f,1f) else floatArrayOf(0.05f,0.06f,0.08f,0.8f)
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
