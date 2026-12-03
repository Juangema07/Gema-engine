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
import android.view.KeyEvent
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
import java.io.ByteArrayOutputStream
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

private const val BG = 0xff343434.toInt()
private const val SURFACE = 0xff4a4a4a.toInt()
private const val SURFACE_2 = 0xff5a5a5a.toInt()
private const val ACCENT = 0xffffa34a.toInt()
private const val TEXT = 0xfff0f0f0.toInt()
private const val MUTED = 0xffc2c2c2.toInt()
private const val PANEL_OVERLAY = 0xd6383838.toInt()

private var sketchCanvas: SketchCanvasView? = null
private var active2DLayerIndex = 0

private class SketchCanvasView(
    context: android.content.Context,
    val layer: Layer2D,
    private val onStrokeStart: () -> Unit = {}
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
        canvas.drawColor(0xff707070.toInt())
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
    val edgeIndices: IntArray,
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
    val occlusionStrength: Float,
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
    private val onTap: (Float, Float, Float, Float) -> Unit,
    private val paintModeProvider: () -> Boolean = { false },
    private val onPaintStart: () -> Unit = {},
    private val onPaint: (Float, Float, Float, Float) -> Unit = { _, _, _, _ -> }
) : GLSurfaceView(activity) {
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastDistance = 0f
    private var lastCenterX = 0f
    private var lastCenterY = 0f
    private var moved = false
    private var painting = false
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; downX = event.x; downY = event.y; moved = false
                painting = paintModeProvider()
                if (painting) {
                    moved = true
                    onPaintStart()
                    onPaint(event.x, event.y, width.toFloat(), height.toFloat())
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                painting = false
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
                } else if (painting) {
                    onPaint(event.x, event.y, width.toFloat(), height.toFloat())
                    lastX = event.x; lastY = event.y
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
                if (!moved && !painting) onTap(event.x, event.y, width.toFloat(), height.toFloat())
                painting = false
                lastDistance = 0f; performClick(); return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if(event.pointerCount>1) {
                    val remaining=if(event.actionIndex==0) 1 else 0
                    lastX=event.getX(remaining)
                    lastY=event.getY(remaining)
                    downX=lastX
                    downY=lastY
                }
                lastDistance=0f
                lastCenterX=0f
                lastCenterY=0f
                moved=true
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                painting = false
                lastDistance=0f
                lastCenterX=0f
                lastCenterY=0f
                moved=true
                return true
            }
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
        paint.strokeWidth = 2.4f * density
        paint.color = 0xfff15b65.toInt()
        if (mode == "ROTATE") {
            for(index in 0..2) {
                val radii=rotationEllipseRadii(index,cx,cy)
                paint.color=axisColor(index)
                canvas.drawOval(
                    cx-radii.first,cy-radii.second,
                    cx+radii.first,cy+radii.second,paint
                )
            }
            paint.style = Paint.Style.FILL
            paint.color = 0xffffffff.toInt()
            canvas.drawCircle(cx, cy, 4f * density, paint)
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
                val size = 7f * density
                canvas.drawRect(axis.endX-size,axis.endY-size,axis.endX+size,axis.endY+size,paint)
                paint.style = Paint.Style.STROKE
            } else {
                val angle = kotlin.math.atan2(axis.endY-axis.startY,axis.endX-axis.startX)
                val wing = 10f*density
                val back = 11f*density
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
                previousAngle = if(modeProvider()=="ROTATE") rotationEllipseAngle(event.x,event.y,activeAxis,initialPivot.first,initialPivot.second)
                    else kotlin.math.atan2(event.y-initialPivot.second,event.x-initialPivot.first)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeAxis < 0) return false
                val dx = event.x - previousX
                val dy = event.y - previousY
                val delta = if (modeProvider() == "ROTATE") {
                    val pivot = pivotProvider() ?: Pair(width*0.5f,height*0.52f)
                    val angle = rotationEllipseAngle(event.x,event.y,activeAxis,pivot.first,pivot.second)
                    var difference = angle-previousAngle
                    while (difference > Math.PI.toFloat()) difference -= (2*Math.PI).toFloat()
                    while (difference < -Math.PI.toFloat()) difference += (2*Math.PI).toFloat()
                    previousAngle = angle
                    difference / (Math.PI.toFloat() * 0.5f)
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

    private fun rotationEllipseRadii(axis:Int,cx:Float,cy:Float):Pair<Float,Float> {
        val axes=axesProvider()?.takeIf { it.size==3 }
        val pair=when(axis) {
            0 -> 1 to 2
            1 -> 0 to 2
            else -> 0 to 1
        }
        val worldRadius=when(axis) { 0 -> 0.62f; 1 -> 0.74f; else -> 0.86f }
        if(axes==null) {
            val radius=worldRadius*70f*density
            return maxOf(20f*density,radius) to maxOf(20f*density,radius)
        }
        val first=axes[pair.first]
        val second=axes[pair.second]
        val ax=(first.endX-first.startX)*(worldRadius/1.25f)
        val ay=(first.endY-first.startY)*(worldRadius/1.25f)
        val bx=(second.endX-second.startX)*(worldRadius/1.25f)
        val by=(second.endY-second.startY)*(worldRadius/1.25f)
        val rx=kotlin.math.sqrt(ax*ax+bx*bx).coerceAtLeast(20f*density)
        val ry=kotlin.math.sqrt(ay*ay+by*by).coerceAtLeast(20f*density)
        return rx to ry
    }

    private fun rotationEllipseAngle(x:Float,y:Float,axis:Int,cx:Float,cy:Float):Float {
        val radii=rotationEllipseRadii(axis,cx,cy)
        return kotlin.math.atan2((y-cy)/radii.second,(x-cx)/radii.first)
    }

    private fun hitTest(x: Float, y: Float): Int {
        val pivot = pivotProvider() ?: return -1
        val cx = pivot.first
        val cy = pivot.second
        if (modeProvider() == "ROTATE") {
            val hits=(0..2).map { axis ->
                val radii=rotationEllipseRadii(axis,cx,cy)
                val nx=(x-cx)/radii.first
                val ny=(y-cy)/radii.second
                val normalizedRadius=kotlin.math.sqrt(nx*nx+ny*ny)
                kotlin.math.abs(normalizedRadius-1f)*minOf(radii.first,radii.second)
            }
            val closest=hits.indices.minByOrNull { hits[it] } ?: return -1
            return if(hits[closest]<=14f*density) closest else -1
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
            if (t < 0.28f) return@map Float.MAX_VALUE
            val px=axis.startX+t*vx
            val py=axis.startY+t*vy
            val dx=x-px; val dy=y-py
            dx*dx+dy*dy
        }
        val nearest = distances.indices.minByOrNull { distances[it] } ?: return -1
        return if (distances[nearest] <= (13f*density)*(13f*density)) nearest else -1
    }

    private fun axisColor(axis: Int): Int = when(axis) {
        0 -> 0xfffa626c.toInt()
        1 -> 0xff61d991.toInt()
        else -> 0xff5c9dff.toInt()
    }
}

private data class SceneHelperMarker(
    val id: String,
    val name: String,
    val kind: String,
    val transform: Transform
)

private class SceneHelperOverlay(
    context: android.content.Context,
    private val markerProvider: () -> List<SceneHelperMarker>,
    private val projector: (Transform, Float, Float) -> Pair<Float, Float>?,
    private val onSelect: (String) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        textSize = 9f * density
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        markerProvider().forEach { marker ->
            val point = projector(marker.transform, width.toFloat(), height.toFloat()) ?: return@forEach
            val x = point.first
            val y = point.second
            val camera = marker.kind == "CAMERA"
            paint.color = if (camera) 0xffb58ee8.toInt() else 0xffffc65b.toInt()
            if (camera) {
                canvas.drawRect(x - 7f * density, y - 5f * density,
                    x + 5f * density, y + 5f * density, paint)
                val lens = Path().apply {
                    moveTo(x + 5f * density, y - 3f * density)
                    lineTo(x + 11f * density, y - 7f * density)
                    lineTo(x + 11f * density, y + 7f * density)
                    lineTo(x + 5f * density, y + 3f * density)
                }
                canvas.drawPath(lens, paint)
            } else {
                canvas.drawCircle(x, y, 6f * density, paint)
                for (i in 0 until 8) {
                    val angle = i * Math.PI / 4.0
                    val dx = kotlin.math.cos(angle).toFloat()
                    val dy = kotlin.math.sin(angle).toFloat()
                    canvas.drawLine(
                        x + dx * 8f * density, y + dy * 8f * density,
                        x + dx * 12f * density, y + dy * 12f * density, paint
                    )
                }
            }
            paint.style = Paint.Style.FILL
            paint.color = 0xffeeeeee.toInt()
            canvas.drawText(marker.name.take(16), x + 13f * density, y - 7f * density, paint)
            paint.style = Paint.Style.STROKE
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return false
        val hit = markerProvider().mapNotNull { marker ->
            val point = projector(marker.transform, width.toFloat(), height.toFloat()) ?: return@mapNotNull null
            val dx = point.first - event.x
            val dy = point.second - event.y
            val distance = dx * dx + dy * dy
            if (distance <= 28f * density * 28f * density) marker to distance else null
        }.minByOrNull { it.second } ?: return false
        parent?.requestDisallowInterceptTouchEvent(true)
        onSelect(hit.first.id)
        performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

private data class PhysicsColliderMarker(
    val transform: Transform,
    val collider: PhysicsCollider,
    val selected: Boolean,
    val mesh: MeshData? = null
)

private class PhysicsColliderOverlay(
    context: android.content.Context,
    private val markerProvider: () -> List<PhysicsColliderMarker>,
    private val projector: (Vec3, Float, Float) -> Pair<Float, Float>?
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.35f * density
        strokeCap = Paint.Cap.ROUND
    }

    private fun rotate(value: Vec3, rotation: Vec3): Vec3 {
        val rx = Math.toRadians(rotation.x.toDouble())
        val ry = Math.toRadians(rotation.y.toDouble())
        val rz = Math.toRadians(rotation.z.toDouble())
        val y1 = value.y * kotlin.math.cos(rx).toFloat() - value.z * kotlin.math.sin(rx).toFloat()
        val z1 = value.y * kotlin.math.sin(rx).toFloat() + value.z * kotlin.math.cos(rx).toFloat()
        val x2 = value.x * kotlin.math.cos(ry).toFloat() + z1 * kotlin.math.sin(ry).toFloat()
        val z2 = -value.x * kotlin.math.sin(ry).toFloat() + z1 * kotlin.math.cos(ry).toFloat()
        return Vec3(
            x2 * kotlin.math.cos(rz).toFloat() - y1 * kotlin.math.sin(rz).toFloat(),
            x2 * kotlin.math.sin(rz).toFloat() + y1 * kotlin.math.cos(rz).toFloat(),
            z2
        )
    }

    private fun world(marker: PhysicsColliderMarker, local: Vec3): Vec3 {
        val t = marker.transform
        val center = marker.collider.center
        val colliderLocal = if (marker.collider.shape.equals("MESH", true)) {
            val relative = Vec3(local.x-center.x, local.y-center.y, local.z-center.z)
            val rotated = rotate(relative, marker.collider.rotationEuler)
            Vec3(center.x + rotated.x, center.y + rotated.y, center.z + rotated.z)
        } else {
            val offset = Vec3(local.x-center.x, local.y-center.y, local.z-center.z)
            val rotated = rotate(offset, marker.collider.rotationEuler)
            Vec3(center.x + rotated.x, center.y + rotated.y, center.z + rotated.z)
        }
        val scaled = Vec3(
            colliderLocal.x * t.scale.x,
            colliderLocal.y * t.scale.y,
            colliderLocal.z * t.scale.z
        )
        return t.position + rotate(scaled, t.rotationEuler)
    }

    private fun drawLine(canvas: Canvas, marker: PhysicsColliderMarker, a: Vec3, b: Vec3) {
        val first = projector(world(marker, a), width.toFloat(), height.toFloat()) ?: return
        val second = projector(world(marker, b), width.toFloat(), height.toFloat()) ?: return
        canvas.drawLine(first.first, first.second, second.first, second.second, paint)
    }

    private fun drawCircle(canvas: Canvas, marker: PhysicsColliderMarker, center: Vec3, radius: Float, plane: Int) {
        val steps = 20
        var previous: Vec3? = null
        for (index in 0..steps) {
            val angle = 2.0 * Math.PI * index / steps
            val cosine = kotlin.math.cos(angle).toFloat() * radius
            val sine = kotlin.math.sin(angle).toFloat() * radius
            val point = when (plane) {
                0 -> Vec3(center.x + cosine, center.y + sine, center.z)
                1 -> Vec3(center.x + cosine, center.y, center.z + sine)
                else -> Vec3(center.x, center.y + cosine, center.z + sine)
            }
            previous?.let { drawLine(canvas, marker, it, point) }
            previous = point
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        markerProvider().forEach { marker ->
            val collider = marker.collider
            if (!collider.enabled) return@forEach
            paint.color = when {
                collider.isTrigger -> 0xffffc15d.toInt()
                marker.selected -> 0xffffa34a.toInt()
                else -> 0xff7ed0a0.toInt()
            }
            val center = collider.center
            when (collider.shape.uppercase()) {
                "SPHERE" -> {
                    drawCircle(canvas, marker, center, collider.radius, 0)
                    drawCircle(canvas, marker, center, collider.radius, 1)
                    drawCircle(canvas, marker, center, collider.radius, 2)
                }
                "MESH" -> {
                    val mesh = marker.mesh
                    if (mesh != null) {
                        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
                            else mesh.triangleIndices
                        val seen = hashSetOf<Long>()
                        for (offset in indices.indices step 3) {
                            if (offset + 2 >= indices.size) break
                            val face = intArrayOf(indices[offset], indices[offset + 1], indices[offset + 2])
                            for (edge in 0..2) {
                                val a = face[edge]
                                val b = face[(edge + 1) % 3]
                                if (a !in mesh.positions.indices || b !in mesh.positions.indices) continue
                                val low = minOf(a, b)
                                val high = maxOf(a, b)
                                val key = (low.toLong() shl 32) xor (high.toLong() and 0xffffffffL)
                                if (seen.add(key)) drawLine(canvas, marker, mesh.positions[a], mesh.positions[b])
                            }
                        }
                    }
                }
                "CAPSULE" -> {
                    val radius = collider.radius
                    val halfSegment = ((collider.height * 0.5f) - radius).coerceAtLeast(0f)
                    val top = Vec3(center.x, center.y + halfSegment, center.z)
                    val bottom = Vec3(center.x, center.y - halfSegment, center.z)
                    drawCircle(canvas, marker, top, radius, 1)
                    drawCircle(canvas, marker, bottom, radius, 1)
                    for (step in 0 until 12) {
                        val angle = 2.0 * Math.PI * step / 12.0
                        val x = kotlin.math.cos(angle).toFloat() * radius
                        val z = kotlin.math.sin(angle).toFloat() * radius
                        drawLine(
                            canvas, marker,
                            Vec3(center.x + x, center.y - halfSegment, center.z + z),
                            Vec3(center.x + x, center.y + halfSegment, center.z + z)
                        )
                    }
                }
                else -> {
                    val h = collider.size * 0.5f
                    val corners = listOf(
                        Vec3(center.x-h.x,center.y-h.y,center.z-h.z),
                        Vec3(center.x+h.x,center.y-h.y,center.z-h.z),
                        Vec3(center.x+h.x,center.y-h.y,center.z+h.z),
                        Vec3(center.x-h.x,center.y-h.y,center.z+h.z),
                        Vec3(center.x-h.x,center.y+h.y,center.z-h.z),
                        Vec3(center.x+h.x,center.y+h.y,center.z-h.z),
                        Vec3(center.x+h.x,center.y+h.y,center.z+h.z),
                        Vec3(center.x-h.x,center.y+h.y,center.z+h.z)
                    )
                    val edges = arrayOf(
                        0 to 1, 1 to 2, 2 to 3, 3 to 0,
                        4 to 5, 5 to 6, 6 to 7, 7 to 4,
                        0 to 4, 1 to 5, 2 to 6, 3 to 7
                    )
                    edges.forEach { (a, b) -> drawLine(canvas, marker, corners[a], corners[b]) }
                }
            }
        }
    }
}

private class KeyframeLaneView(
    context: android.content.Context,
    private val keyTimes: List<Float>,
    private val duration: Float,
    private val currentTime: () -> Float,
    private val onSeek: (Float) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffb7b7b7.toInt()
        strokeWidth = density
    }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffe7a044.toInt()
        style = Paint.Style.FILL
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffd75b42.toInt()
        strokeWidth = 1.5f * density
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val safeDuration = duration.coerceAtLeast(0.01f)
        val usableWidth = (width - 8f * density).coerceAtLeast(1f)
        val left = 4f * density
        val centerY = height * 0.5f
        canvas.drawLine(left, centerY, left + usableWidth, centerY, gridPaint)
        for (step in 0..10) {
            val x = left + usableWidth * step / 10f
            canvas.drawLine(x, centerY - 4f * density, x, centerY + 4f * density, gridPaint)
        }
        keyTimes.forEach { time ->
            val x = left + usableWidth * (time / safeDuration).coerceIn(0f, 1f)
            val radius = 4f * density
            val diamond = Path().apply {
                moveTo(x, centerY - radius)
                lineTo(x + radius, centerY)
                lineTo(x, centerY + radius)
                lineTo(x - radius, centerY)
                close()
            }
            canvas.drawPath(diamond, keyPaint)
        }
        val playheadX = left + usableWidth * (currentTime() / safeDuration).coerceIn(0f, 1f)
        canvas.drawLine(playheadX, 1f, playheadX, height - 1f, playheadPaint)
    }
    private fun seekAt(x: Float) {
        val usableWidth = (width - 8f * density).coerceAtLeast(1f)
        val normalized = ((x - 4f * density) / usableWidth).coerceIn(0f, 1f)
        onSeek(normalized * duration.coerceAtLeast(0.01f))
        invalidate()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                seekAt(event.x)
                return true
            }
            MotionEvent.ACTION_UP -> {
                seekAt(event.x)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

class MainActivity : Activity() {
    private var project = EditorProject()
    private val autosaveFileName = "gema_autosave.gme"
    private var hasAutosave = false
    private var selectedId: String? = null
    private var activeTab = "Scene"
    private var transformMode = "MOVE"
    private var transformSpace = "LOCAL"
    private var snapEnabled = false
    private val snapRemainders = FloatArray(3)
    private val undoHistory = ArrayDeque<String>()
    private val redoHistory = ArrayDeque<String>()
    private var historyBytes = 0L
    private val historyMemoryLimit = 24L * 1024L * 1024L
    private val historyEntryLimit = 16
    private var restoringHistory = false
    private var meshEditMode = false
    private var meshSelectionMode = "VERTEX"
    private var selectedBoneIndex = 0
    private var weightPaintMode = false
    private var rigWorkflowMode = "SIMPLE"
    private var weightBrushRadiusDp = 52
    private var weightBrushStrength = 0.55f
    private var selectedVertexIndex = 0
    private var selectedEdgeIndex = 0
    private var selectedFaceIndex = 0
    private var playing = false
    private var simulating = false
    private var shaderPreviewPlaying = false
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
    private lateinit var editorTitle: TextView
    private lateinit var tabStrip: LinearLayout
    private val tabButtons = linkedMapOf<String,Button>()
    private val modeButtons = linkedMapOf<String,Button>()
    private var shaderPreviewButton: Button? = null
    private var assetsTreeUri: Uri? = null
    private var pendingImportUri: Uri? = null
    private var exportFolderUri: Uri? = null
    private val externalAssets = linkedMapOf<String, ByteArray>()
    private val ambiguousAssetNames = mutableSetOf<String>()
    private val importedNodeIds = linkedMapOf<Int, String>()
    private var gizmoView: TransformGizmoView? = null
    private var helperOverlayView: SceneHelperOverlay? = null
    private var physicsOverlayView: PhysicsColliderOverlay? = null
    private var selectedHelperId: String? = null
    private lateinit var sceneTree: LinearLayout
    private lateinit var sceneDock: LinearLayout
    private lateinit var inspectorDock: LinearLayout
    private lateinit var workspaceFrame: FrameLayout
    private lateinit var sceneToggleButton: Button
    private lateinit var inspectorToggleButton: Button
    private lateinit var timelineToggleButton: Button
    private lateinit var transportPlayButton: Button
    private lateinit var transportPhysicsButton: Button
    private lateinit var timelineDock: LinearLayout
    private lateinit var precisionSpaceButton: Button
    private lateinit var precisionSnapButton: Button
    private lateinit var viewportBadge: TextView
    private val shadingButtons = linkedMapOf<String, Button>()
    private val viewportOptionButtons = linkedMapOf<String, Button>()
    private val expandedTimelineTracks = mutableSetOf<String>()
    private val collapsedSceneNodes = mutableSetOf<String>()
    private var materialAdvanced = false
    private var exportAdvanced = false
    private var viewportShading = "MATERIAL"
    private var skyEnabled = true
    private var sceneLightsEnabled = true
    private var gridVisible = true

    private val frameLoop = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = if (lastFrame == 0L) 1f / 30f else ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrame = now
            if (simulating) physicsWorld.step(
                project.scene.nodes,
                dt,
                joints = project.scene.physicsJoints
            )
            if (playing) {
                val clip = activeClip()
                currentTime += dt
                if (currentTime > clip.duration) currentTime = 0f
                TimelineEvaluator.apply(clip, currentTime, project.scene)
                updateTimelineUi()
            }
            if (simulating || playing) {
                pushSceneToRenderer()
            } else if (shaderPreviewPlaying) {
                requestViewportRender()
            }

            if (simulating || playing || shaderPreviewPlaying) {
                handler.postDelayed(this, 33L)
            } else {
                lastFrame = 0L
            }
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

    /** Starts a clean editor session without carrying state from the previous project. */
    private fun startNewProject() {
        stopTasks()
        clearHistory(undoHistory)
        clearHistory(redoHistory)
        restoringHistory = false

        project = EditorProject(name = "Mi proyecto")
        project.scene.cameras.add(CameraData())
        selectedId = null
        selectedHelperId = null
        activeTab = "Transform"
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
        rigWorkflowMode = "SIMPLE"
        currentTime = 0f
        expandedTimelineTracks.clear()
        collapsedSceneNodes.clear()
        materialAdvanced = false
        exportAdvanced = false

        importedNodeIds.clear()
        externalAssets.clear()
        ambiguousAssetNames.clear()

        addObject("Cube", "CUBE", Vec3(0f, 1f, 0f), true)
        // addObject records an undo point; a new project should start with a clean history.
        clearHistory(undoHistory)
        clearHistory(redoHistory)
        saveAutosave()
        openEditor("Transform")
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun requestViewportRender() {
        if (::glView.isInitialized) glView.requestRender()
    }
    private fun newRoot() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private fun text(value: String, size: Float = 13f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER_VERTICAL
            if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    private fun btn(value: String, action: () -> Unit, primary: Boolean = false): Button {
        val fill = if (primary) ACCENT else SURFACE_2
        val shape = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(9).toFloat()
            setColor(fill)
            setStroke(dp(1), if (primary) 0xffffc17f.toInt() else 0xff696d75.toInt())
        }
        val buttonBackground: android.graphics.drawable.Drawable =
            if (Build.VERSION.SDK_INT >= 21) {
                android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x35ffffff),
                    shape,
                    null
                )
            } else shape

        return Button(this).apply {
            text = value
            textSize = 9.5f
            isAllCaps = false
            minHeight = dp(32)
            minWidth = dp(40)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setTextColor(if (primary) 0xff262626.toInt() else TEXT)
            background = buttonBackground
            setOnClickListener { action() }
        }
    }
    private fun section(title: String, sub: String? = null) {
        panel.addView(text(title, 15f, TEXT, true))
        if (sub != null) panel.addView(text(sub, 10f, MUTED))
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun clearHistory(queue:ArrayDeque<String>) {
        while(queue.isNotEmpty()) {
            val removed=queue.removeFirst()
            historyBytes=(historyBytes-removed.length.toLong()*2L).coerceAtLeast(0L)
        }
    }

    private fun discardOldestHistory(queue:ArrayDeque<String>) {
        if(queue.isEmpty()) return
        val removed=queue.removeFirst()
        historyBytes=(historyBytes-removed.length.toLong()*2L).coerceAtLeast(0L)
    }

    private fun rememberHistory(queue:ArrayDeque<String>,snapshot:String):Boolean {
        val bytes=snapshot.length.toLong()*2L
        if(bytes>historyMemoryLimit) return false
        queue.addLast(snapshot)
        historyBytes+=bytes
        while(historyBytes>historyMemoryLimit || undoHistory.size+redoHistory.size>historyEntryLimit) {
            val trimQueue=when {
                queue===undoHistory && undoHistory.size>1 -> undoHistory
                queue===undoHistory && redoHistory.isNotEmpty() -> redoHistory
                queue===redoHistory && undoHistory.size>1 -> undoHistory
                queue===redoHistory && redoHistory.size>1 -> redoHistory
                else -> null
            }
            if(trimQueue==null) {
                val rejected=queue.removeLast()
                historyBytes=(historyBytes-rejected.length.toLong()*2L).coerceAtLeast(0L)
                return false
            }
            discardOldestHistory(trimQueue)
        }
        return true
    }

    private fun removeLatestHistory(queue:ArrayDeque<String>):String? {
        if(queue.isEmpty()) return null
        val removed=queue.removeLast()
        historyBytes=(historyBytes-removed.length.toLong()*2L).coerceAtLeast(0L)
        return removed
    }

    private fun recordUndo() {
        if (restoringHistory) return
        try {
            val snapshot=ProjectCodec.encode(project)
            clearHistory(redoHistory)
            if(!rememberHistory(undoHistory,snapshot)) {
                toast("El proyecto es demasiado grande para guardar otro punto de deshacer en memoria.")
            }
        } catch (error: Exception) {
            toast("No se pudo crear el punto de restauración: " + error.message)
        }
    }

    private fun undoProject() {
        if (undoHistory.isEmpty()) { toast("No hay más acciones para deshacer."); return }
        try {
            val previous=undoHistory.last()
            val restored=ProjectCodec.decode(previous)
            val current=ProjectCodec.encode(project)
            if(!rememberHistory(redoHistory,current)) toast("No se pudo conservar este punto para rehacer por límite de memoria.")
            removeLatestHistory(undoHistory)
            restoringHistory = true
            project = restored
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
            val next=redoHistory.last()
            val restored=ProjectCodec.decode(next)
            val current=ProjectCodec.encode(project)
            if(!rememberHistory(undoHistory,current)) toast("No se pudo conservar este punto para deshacer por límite de memoria.")
            removeLatestHistory(redoHistory)
            restoringHistory = true
            project = restored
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
        selectedHelperId = null
        if (::glView.isInitialized) glView.onPause()
        root = newRoot().apply {
            setPadding(0, 0, 0, 0)
            setBackgroundColor(BG)
        }

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
            setBackgroundColor(0xff252a31.toInt())
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(text("GEMA ENGINE", 16f, TEXT, true))
        brand.addView(text("MOBILE CREATIVE STUDIO", 8f, ACCENT, true))
        header.addView(brand, LinearLayout.LayoutParams(0, dp(44), 1f))
        header.addView(text("MOBILE EDITOR", 8f, MUTED, true))
        root.addView(header, LinearLayout.LayoutParams(-1, dp(54)))

        val bodyScroll = ScrollView(this).apply { isFillViewport = true }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(18))
        }

        body.addView(text("Tu espacio para crear", 22f, TEXT, true))
        body.addView(text(
            "Modela, anima, ilumina y construye tus proyectos en un solo lugar.",
            10f, MUTED
        ), LinearLayout.LayoutParams(-1, dp(34)))

        val cardShape = {
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), 0xff555c65.toInt())
            }
        }
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = cardShape()
        }
        hero.addView(text("EMPIEZA UN PROYECTO", 8f, ACCENT, true))
        hero.addView(text("Dale forma a una nueva idea.", 16f, TEXT, true))
        hero.addView(text("Abre una escena existente o empieza desde cero.", 9f, MUTED))
        val startActions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        startActions.addView(btn("＋ Crear proyecto", {
            startNewProject()
        }, true), LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(5) })
        startActions.addView(btn("Abrir archivo", { openDocument() }),
            LinearLayout.LayoutParams(0, dp(36), 1f).apply { leftMargin = dp(5) })
        hero.addView(startActions, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(9) })
        body.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        body.addView(text("PROYECTO RECIENTE", 8f, MUTED, true),
            LinearLayout.LayoutParams(-1, dp(30)).apply { topMargin = dp(12) })
        val recent = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(7), dp(7), dp(7))
            background = cardShape()
        }
        val recentInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        recentInfo.addView(text(if (hasAutosave) project.name else "Aún no hay proyectos", 11f, TEXT, true))
        recentInfo.addView(text(
            if (hasAutosave) "Copia local · Guardado automático" else "Tus proyectos recientes aparecerán aquí.",
            8f, MUTED
        ))
        recent.addView(recentInfo, LinearLayout.LayoutParams(0, dp(42), 1f))
        if (hasAutosave) {
            recent.addView(btn("Abrir", { openEditor("Transform") }, true))
        }
        body.addView(recent, LinearLayout.LayoutParams(-1, dp(58)))

        if (hasAutosave) {
            body.addView(btn("Eliminar copia local…", {
                AlertDialog.Builder(this)
                    .setTitle("Eliminar copia local")
                    .setMessage("Se eliminará únicamente el autoguardado de este dispositivo. Los archivos .gme exportados no se borran.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Eliminar") { _, _ ->
                        deleteAutosave()
                        toast("Autoguardado eliminado")
                        showHome()
                    }.show()
            }), LinearLayout.LayoutParams(-1, dp(32)).apply { topMargin = dp(5) })
        }

        body.addView(text("ESPACIOS DE TRABAJO", 8f, MUTED, true),
            LinearLayout.LayoutParams(-1, dp(32)).apply { topMargin = dp(12) })
        val cards = listOf(
            Triple("Modelado 3D", "Mallas, escena y transformaciones", "Transform"),
            Triple("Animación y rigging", "Huesos, clips y movimiento", "Rig"),
            Triple("Materiales y render", "Superficies, shaders y acabado", "Materials"),
            Triple("Luces y cámaras", "Fuentes de luz y encuadres", "Camera"),
            Triple("Herramientas 2D", "Capas y dibujo dentro del proyecto", "2D"),
            Triple("Recursos", "Modelos, imágenes y archivos del proyecto", "Assets")
        )
        cards.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            pair.forEachIndexed { index, item ->
                val toolCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(9), dp(10), dp(8))
                    background = cardShape()
                }
                toolCard.addView(text(item.first, 11f, TEXT, true))
                toolCard.addView(text(item.second, 8f, MUTED), LinearLayout.LayoutParams(-1, dp(30)))
                toolCard.addView(btn("Abrir espacio  ›", { openEditor(item.third) }),
                    LinearLayout.LayoutParams(-1, dp(32)).apply { topMargin = dp(5) })
                row.addView(toolCard, LinearLayout.LayoutParams(0, dp(105), 1f).apply {
                    if (index == 0) rightMargin = dp(5) else leftMargin = dp(5)
                })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, dp(105), 1f))
            body.addView(row, LinearLayout.LayoutParams(-1, dp(111)).apply { bottomMargin = dp(8) })
        }

        bodyScroll.addView(body)
        root.addView(bodyScroll, LinearLayout.LayoutParams(-1, 0, 1f))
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
        activeTab = if (!editorOpen && tab == "Scene") "Transform" else tab
        if (editorOpen && ::panel.isInitialized) {
            inspectorDock.visibility = View.VISIBLE
            updateDockButtons()
            updateTransportButtons()
            editorTitle.text = project.name
            updateTabButtons()
            updateModeButtons()
            buildPanel()
            if (::sceneTree.isInitialized) buildSceneTree()
            if (::timelineDock.isInitialized) buildTimelineDock()
            pushSceneToRenderer()
            gizmoView?.invalidate()
            return
        }

        editorOpen = true
        root = newRoot().apply {
            setPadding(0, 0, 0, 0)
            setBackgroundColor(BG)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(2), dp(5), dp(2))
            setBackgroundColor(0xff484848.toInt())
        }
        top.addView(btn("‹", { showHome() }), LinearLayout.LayoutParams(dp(36), dp(36)))
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        editorTitle = text(project.name + "  ✎", 12f, TEXT, true).apply {
            setOnClickListener { renameProject() }
        }
        titleBox.addView(editorTitle)
        titleBox.addView(text("GEMA ENGINE  /  CREACIÓN MULTIMEDIA 2D + 3D", 7.5f, MUTED, true))
        top.addView(titleBox, LinearLayout.LayoutParams(0, dp(38), 1f))

        sceneToggleButton = btn("Objs", { toggleDock(sceneDock) })
        inspectorToggleButton = btn("Edit", { toggleDock(inspectorDock) })
        timelineToggleButton = btn("Anim", { toggleDock(timelineDock) })
        top.addView(sceneToggleButton, LinearLayout.LayoutParams(dp(46), dp(32)))
        top.addView(inspectorToggleButton, LinearLayout.LayoutParams(dp(46), dp(32)))
        top.addView(timelineToggleButton, LinearLayout.LayoutParams(dp(46), dp(32)))
        transportPlayButton = btn(if (playing) "Ⅱ" else "▶", { togglePlayback() }, playing)
        transportPhysicsButton = btn(if (simulating) "Física ON" else "Física", { togglePhysics() }, simulating)
        root.addView(top, LinearLayout.LayoutParams(-1, dp(46)))

        workspaceFrame = FrameLayout(this).apply { setBackgroundColor(0xff777777.toInt()) }

        // The viewport always occupies the whole workspace. Editor docks float above it.
        val canvas = FrameLayout(this)
        glView = OrbitGLView(
            this,
            { dx, dy -> renderer.orbit(dx, dy); requestViewportRender(); gizmoView?.invalidate(); helperOverlayView?.invalidate(); physicsOverlayView?.invalidate() },
            { factor -> renderer.zoom(factor); requestViewportRender(); gizmoView?.invalidate(); helperOverlayView?.invalidate(); physicsOverlayView?.invalidate() },
            { dx, dy -> renderer.pan(dx, dy); requestViewportRender(); gizmoView?.invalidate(); helperOverlayView?.invalidate(); physicsOverlayView?.invalidate() },
            { x, y, w, h ->
                if (weightPaintMode) {
                    val vertex = renderer.pickVertex(x, y, w, h)
                    if (vertex != null) runOnUiThread {
                        selectedVertexIndex = vertex
                        activeTab = "Rig"
                        openEditor("Rig")
                    }
                } else if (meshEditMode) {
                    when (meshSelectionMode) {
                        "VERTEX" -> {
                            val vertex = renderer.pickVertex(x, y, w, h)
                            if (vertex != null) runOnUiThread {
                                selectedVertexIndex = vertex
                                activeTab = "Transform"
                                openEditor("Transform")
                            }
                        }
                        "EDGE" -> {
                            val edge = renderer.pickEdge(x, y, w, h)
                            if (edge != null) runOnUiThread {
                                selectedEdgeIndex = edge
                                activeTab = "Transform"
                                openEditor("Transform")
                            }
                        }
                        else -> {
                            val face = renderer.pickFace(x, y, w, h)
                            if (face != null) runOnUiThread {
                                selectedFaceIndex = face
                                activeTab = "Transform"
                                openEditor("Transform")
                            }
                        }
                    }
                } else {
                    renderer.pick(x, y, w, h)?.let { picked ->
                        selectedId = picked
                        selectedHelperId = null
                        pushSceneToRenderer()
                        runOnUiThread {
                            refreshViewportSelection()
                            buildSceneTree()
                        }
                    }
                }
            },
            { weightPaintMode },
            { recordUndo() },
            { x, y, width, height -> applyWeightBrushAt(x, y, width, height) }
        ).apply {
            setEGLContextClientVersion(2)
            renderer = GemaRenderer().apply {
                applyViewportShading(viewportShading)
                skyEnabled = this@MainActivity.skyEnabled
                sceneLightsEnabled = this@MainActivity.sceneLightsEnabled
                gridEnabled = gridVisible
            }
            setRenderer(renderer)
            // Avoid spending GPU time while the scene is idle.
            // Playback and physics request a fresh frame whenever the scene changes.
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            preserveEGLContextOnPause = true
        }
        canvas.addView(glView, FrameLayout.LayoutParams(-1, -1))

        val viewportToolbarScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xe64a4a4a.toInt())
        }
        val viewportTools = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(1), dp(3), dp(1))
        }
        viewportTools.addView(transportPlayButton)
        viewportTools.addView(transportPhysicsButton)
        viewportTools.addView(btn("Foco", { focusSelectedObject() }))
        viewportTools.addView(btn("Guardar", { saveGme() }, true))
        viewportTools.addView(btn("Vista", {
            val presets = arrayOf("Frontal", "Lateral", "Superior", "Perspectiva", "Enfocar", "Vista libre")
            AlertDialog.Builder(this).setTitle("Orientación del visor").setItems(presets) { _, choice ->
                when (choice) {
                    0 -> { val target = selectedViewTarget(); renderer.setViewPreset("Front", target.first, target.second) }
                    1 -> { val target = selectedViewTarget(); renderer.setViewPreset("Side", target.first, target.second) }
                    2 -> { val target = selectedViewTarget(); renderer.setViewPreset("Top", target.first, target.second) }
                    3 -> renderer.setViewPreset("Persp", selectedViewTarget().first, selectedViewTarget().second)
                    4 -> focusSelectedObject()
                    5 -> renderer.exitCameraView()
                }
                requestViewportRender()
                gizmoView?.invalidate()
                helperOverlayView?.invalidate()
            }.show()
        }))
        modeButtons.clear()
        listOf("MOVE", "ROTATE", "SCALE").forEach { mode ->
            val label = when (mode) { "MOVE" -> "Mover"; "ROTATE" -> "Rotar"; else -> "Escalar" }
            val b = btn(label, {
                transformMode = mode
                updateModeButtons()
                gizmoView?.invalidate()
            }, mode == transformMode)
            modeButtons[mode] = b
            viewportTools.addView(b, LinearLayout.LayoutParams(dp(54), dp(32)))
        }

        precisionSpaceButton = btn(transformSpace, {
            transformSpace = if (transformSpace == "LOCAL") "WORLD" else "LOCAL"
            updatePrecisionButtons()
            gizmoView?.invalidate()
        })
        precisionSnapButton = btn(if (snapEnabled) "Imán ON" else "Imán OFF", {
            snapEnabled = !snapEnabled
            snapRemainders.fill(0f)
            updatePrecisionButtons()
        })
        viewportTools.addView(precisionSpaceButton)
        viewportTools.addView(precisionSnapButton)

        shadingButtons.clear()
        listOf("VERTICES", "WIREFRAME", "SOLID", "MATERIAL", "RENDERED").forEach { mode ->
            val label = when (mode) {
                "VERTICES" -> "Puntos"
                "WIREFRAME" -> "Aristas"
                "SOLID" -> "Sólido"
                "MATERIAL" -> "Material"
                else -> "Render"
            }
            val b = btn(label, {
                viewportShading = mode
                renderer.applyViewportShading(mode)
                requestViewportRender()
                updateShadingButtons()
                updateViewportBadge()
            }, mode == viewportShading)
            shadingButtons[mode] = b
            viewportTools.addView(b)
        }

        viewportOptionButtons.clear()
        val skyButton = btn(if (skyEnabled) "Fondo ON" else "Fondo OFF", {
            skyEnabled = !skyEnabled
            renderer.skyEnabled = skyEnabled
            requestViewportRender()
            updateViewportOptionButtons()
            updateViewportBadge()
        }, skyEnabled)
        val lightsButton = btn("Luces", {
            sceneLightsEnabled = !sceneLightsEnabled
            renderer.sceneLightsEnabled = sceneLightsEnabled
            requestViewportRender()
            updateViewportOptionButtons()
            updateViewportBadge()
        }, sceneLightsEnabled)
        val gridButton = btn("Grid", {
            gridVisible = !gridVisible
            renderer.gridEnabled = gridVisible
            requestViewportRender()
            updateViewportOptionButtons()
            updateViewportBadge()
        }, gridVisible)
        viewportOptionButtons["BACKGROUND"] = skyButton
        viewportOptionButtons["LIGHTS"] = lightsButton
        viewportOptionButtons["GRID"] = gridButton
        viewportTools.addView(skyButton)
        viewportTools.addView(lightsButton)
        viewportTools.addView(gridButton)

        viewportToolbarScroll.addView(viewportTools)
        canvas.addView(viewportToolbarScroll, FrameLayout.LayoutParams(-1, dp(34), Gravity.TOP))

        viewportBadge = text("", 8.5f, TEXT, true).apply {
            setPadding(dp(7), dp(4), dp(7), dp(4))
            setBackgroundColor(0xd94a4a4a.toInt())
        }
        canvas.addView(viewportBadge, FrameLayout.LayoutParams(-2, dp(23), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(7)
            topMargin = dp(39)
        })
        viewportInfo = text("Arrastra para orbitar  ·  pellizca para zoom", 8f, TEXT).apply {
            setPadding(dp(7), dp(3), dp(7), dp(3))
            setBackgroundColor(0xd94a4a4a.toInt())
        }
        canvas.addView(viewportInfo, FrameLayout.LayoutParams(-2, dp(23), Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(6)
            bottomMargin = dp(5)
        })

        helperOverlayView = SceneHelperOverlay(
            this,
            {
                project.scene.cameras.mapIndexed { index, camera ->
                    SceneHelperMarker("CAMERA:$index", camera.name, "CAMERA", camera.transform.copy(
                        position = camera.transform.position.copy(),
                        rotationEuler = camera.transform.rotationEuler.copy(),
                        scale = camera.transform.scale.copy()
                    ))
                } + project.lights.mapIndexed { index, light ->
                    SceneHelperMarker("LIGHT:$index", light.name, "LIGHT", Transform(position = light.position))
                }
            },
            { transform, width, height -> renderer.projectPoint(transform, width, height) },
            { id -> selectHelper(id) }
        )
        canvas.addView(helperOverlayView, FrameLayout.LayoutParams(-1, -1))
        physicsOverlayView = PhysicsColliderOverlay(
            this,
            {
                if (activeTab != "Physics") emptyList() else project.scene.nodes.flatMap { node ->
                    val body = node.physics ?: return@flatMap emptyList()
                    val colliders = if (body.colliders.isNotEmpty()) body.colliders else listOf(
                        PhysicsCollider(
                            name = "Generated Collider",
                            shape = body.collisionShape,
                            center = body.colliderCenter,
                            size = body.colliderSize,
                            radius = body.colliderRadius,
                            height = body.colliderHeight
                        )
                    )
                    colliders.map { collider ->
                        PhysicsColliderMarker(
                            transform = worldTransform(node),
                            collider = collider,
                            selected = node.id == selectedId,
                            mesh = node.mesh
                        )
                    }
                }
            },
            { point, width, height -> renderer.projectPoint(Transform(position = point), width, height) }
        )
        canvas.addView(physicsOverlayView, FrameLayout.LayoutParams(-1, -1))
        gizmoView = TransformGizmoView(
            this,
            { transformMode },
            { selectedGizmoTransform() != null && !meshEditMode },
            { selectedGizmoTransform()?.let { renderer.projectPoint(it, glView.width.toFloat(), glView.height.toFloat()) } },
            { selectedGizmoTransform()?.let { renderer.projectAxes(it, glView.width.toFloat(), glView.height.toFloat(), transformSpace == "LOCAL") } },
            { snapRemainders.fill(0f); recordUndo() },
            { axis, delta -> applyGizmoDelta(axis, delta) }
        )
        canvas.addView(gizmoView, FrameLayout.LayoutParams(-1, -1))
        workspaceFrame.addView(canvas, FrameLayout.LayoutParams(-1, -1))

        // Scene hierarchy floats over the viewport and can be collapsed independently.
        sceneDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(5))
            setBackgroundColor(PANEL_OVERLAY)
            elevation = dp(8).toFloat()
        }
        val sceneHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        sceneHeader.addView(text("ESCENA", 9f, TEXT, true), LinearLayout.LayoutParams(0, dp(28), 1f))
        sceneHeader.addView(btn("+", { openEditor("Add") }, true), LinearLayout.LayoutParams(dp(42), dp(38)))
        sceneHeader.addView(btn("×", { toggleDock(sceneDock) }), LinearLayout.LayoutParams(dp(40), dp(38)))
        sceneDock.addView(sceneHeader)
        val treeScroll = ScrollView(this).apply { isFillViewport = true }
        sceneTree = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        treeScroll.addView(sceneTree)
        sceneDock.addView(treeScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        workspaceFrame.addView(sceneDock, FrameLayout.LayoutParams(dp(158), dp(252), Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(6)
            topMargin = dp(40)
        })
        sceneDock.visibility = View.GONE

        // Inspector is a floating dock. It does not reduce the viewport's layout width.
        inspectorDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(4), dp(5), dp(5))
            setBackgroundColor(PANEL_OVERLAY)
            elevation = dp(8).toFloat()
        }
        val inspectorHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        inspectorHeader.addView(text("INSPECTOR", 9f, TEXT, true), LinearLayout.LayoutParams(0, dp(28), 1f))
        inspectorHeader.addView(btn("×", { toggleDock(inspectorDock) }), LinearLayout.LayoutParams(dp(40), dp(38)))
        inspectorDock.addView(inspectorHeader)
        val tabsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        tabStrip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tabButtons.clear()
        listOf("Transform", "Scene", "Add", "Materials", "Animation", "Physics", "Rig", "Camera", "Effects", "2D", "Assets", "Shaders", "Export").forEach { name ->
            val label = when(name) {
                "Transform" -> "Transformar"
                "Scene" -> "Escena"
                "Add" -> "Añadir"
                "Materials" -> "Materiales"
                "Animation" -> "Animación"
                "Physics" -> "Física"
                "Rig" -> "Rigging"
                "Camera" -> "Cámara"
                "Effects" -> "Efectos"
                "Assets" -> "Recursos"
                "Shaders" -> "Shaders"
                "Export" -> "Exportar"
                else -> name
            }
            val tabButton = btn(label, { openEditor(name) }, activeTab == name)
            tabButtons[name] = tabButton
            tabStrip.addView(tabButton)
        }
        tabsScroll.addView(tabStrip)
        inspectorDock.addView(tabsScroll, LinearLayout.LayoutParams(-1, dp(42)))
        val panelScroll = ScrollView(this).apply { isFillViewport = true }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5), dp(5), dp(5), dp(8))
        }
        panelScroll.addView(panel)
        inspectorDock.addView(panelScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        workspaceFrame.addView(inspectorDock, FrameLayout.LayoutParams(dp(224), dp(318), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(6)
            topMargin = dp(40)
        })
        inspectorDock.visibility = View.GONE

        // Keep the viewport clear on phones; open the timeline only when needed.
        timelineDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(4), dp(7), dp(5))
            setBackgroundColor(PANEL_OVERLAY)
            elevation = dp(10).toFloat()
        }
        workspaceFrame.addView(timelineDock, FrameLayout.LayoutParams(-1, dp(116), Gravity.BOTTOM))
        timelineDock.visibility = View.GONE

        root.addView(workspaceFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        buildSceneTree()
        buildTimelineDock()
        buildPanel()
        pushSceneToRenderer()
        updateModeButtons()
        updateShadingButtons()
        updateViewportOptionButtons()
        updateViewportBadge()
        updateDockButtons()
        setContentView(root)
        glView.onResume()
        requestViewportRender()
        applyImmersiveWorkspace()
    }

    private fun toggleDock(dock: View) {
        dock.visibility = if (dock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        updateDockButtons()
    }

    private fun updateDockButtons() {
        if (!::sceneToggleButton.isInitialized) return
        fun style(button: Button, visible: Boolean) {
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (visible) ACCENT else SURFACE_2
            ))
            button.setTextColor(if (visible) 0xff292929.toInt() else TEXT)
        }
        style(sceneToggleButton, ::sceneDock.isInitialized && sceneDock.visibility == View.VISIBLE)
        style(inspectorToggleButton, ::inspectorDock.isInitialized && inspectorDock.visibility == View.VISIBLE)
        style(timelineToggleButton, ::timelineDock.isInitialized && timelineDock.visibility == View.VISIBLE)
    }

    private fun buildSceneTree() {
        if (!::sceneTree.isInitialized) return
        sceneTree.removeAllViews()
        if (project.scene.nodes.isEmpty() && project.scene.cameras.isEmpty() && project.lights.isEmpty()) {
            sceneTree.addView(text("Escena vacía", 9f, MUTED))
            return
        }
        val children = project.scene.nodes.groupBy { it.parentId }
        val hiddenByCollapsedParent = mutableSetOf<String>()
        project.scene.nodes.forEach { candidate ->
            var parentId = candidate.parentId
            val seen = mutableSetOf(candidate.id)
            while (parentId != null && seen.add(parentId)) {
                if (parentId in collapsedSceneNodes) hiddenByCollapsedParent.add(candidate.id)
                parentId = project.scene.nodes.firstOrNull { it.id == parentId }?.parentId
            }
        }
        project.scene.nodes.filterNot { it.id in hiddenByCollapsedParent }.forEach { node ->
            var depth = 0
            var parentId = node.parentId
            val visited = mutableSetOf(node.id)
            while (parentId != null && visited.add(parentId)) {
                depth++
                parentId = project.scene.nodes.firstOrNull { it.id == parentId }?.parentId
            }
            val hasChildren = children[node.id].orEmpty().isNotEmpty()
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), 0)
                setBackgroundColor(if (node.id == selectedId) 0x665f84a0 else Color.TRANSPARENT)
            }
            val expand = btn(if (!hasChildren) "·" else if (node.id in collapsedSceneNodes) "▸" else "▾", {
                if (node.id in collapsedSceneNodes) collapsedSceneNodes.remove(node.id)
                else collapsedSceneNodes.add(node.id)
                buildSceneTree()
            })
            expand.textSize = 9f
            row.addView(expand, LinearLayout.LayoutParams(dp(24), dp(27)))
            val label = text(
                (if (node.id == selectedId) "◆  " else "◇  ") + node.name,
                9f,
                if (node.id == selectedId) TEXT else MUTED,
                node.id == selectedId
            )
            label.setPadding(dp(2 + depth * 8), 0, 0, 0)
            row.addView(label, LinearLayout.LayoutParams(0, dp(27), 1f))
            row.addView(btn("⋯", { objectActions(node) }), LinearLayout.LayoutParams(dp(28), dp(27)))
            row.setOnClickListener {
                selectedId = node.id
                selectedHelperId = null
                pushSceneToRenderer()
                refreshViewportSelection()
            }
            sceneTree.addView(row)
        }
        if (project.scene.cameras.isNotEmpty()) {
            val header = text("CÁMARAS", 7.5f, MUTED, true)
            header.setPadding(dp(5), dp(6), 0, dp(2))
            sceneTree.addView(header)
            project.scene.cameras.forEachIndexed { index, camera ->
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                val item = btn((if (selectedHelperId == "CAMERA:$index") "● " else "◉ ") + camera.name, {
                    selectHelper("CAMERA:$index")
                }, selectedHelperId == "CAMERA:$index")
                item.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                row.addView(item, LinearLayout.LayoutParams(0, dp(28), 1f))
                row.addView(btn("⋯", { helperActions("CAMERA:$index") }), LinearLayout.LayoutParams(dp(30), dp(28)))
                sceneTree.addView(row, LinearLayout.LayoutParams(-1, dp(29)))
            }
        }
        if (project.lights.isNotEmpty()) {
            val header = text("LUCES", 7.5f, MUTED, true)
            header.setPadding(dp(5), dp(6), 0, dp(2))
            sceneTree.addView(header)
            project.lights.forEachIndexed { index, light ->
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                val item = btn((if (selectedHelperId == "LIGHT:$index") "● " else "✦ ") + light.name, {
                    selectHelper("LIGHT:$index")
                }, selectedHelperId == "LIGHT:$index")
                item.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                row.addView(item, LinearLayout.LayoutParams(0, dp(28), 1f))
                row.addView(btn("⋯", { helperActions("LIGHT:$index") }), LinearLayout.LayoutParams(dp(30), dp(28)))
                sceneTree.addView(row, LinearLayout.LayoutParams(-1, dp(29)))
            }
        }
    }

    private fun buildTimelineDock() {
        if (!::timelineDock.isInitialized) return
        timelineDock.removeAllViews()
        val clip = activeClip()
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("DOPE SHEET  /  " + clip.name, 9f, TEXT, true),
            LinearLayout.LayoutParams(0, dp(25), 1f))
        header.addView(btn(if (playing) "Ⅱ" else "▶", { togglePlayback() }, true))
        header.addView(btn("+ Key", { addKeyframe() }))
        header.addView(btn("Nuevo clip", {
            recordUndo()
            project.scene.animations.add(AnimationClip("Animation " + (project.scene.animations.size + 1)))
            buildTimelineDock()
        }))
        header.addView(btn("×", { toggleDock(timelineDock) }))
        timelineDock.addView(header)

        timelineLabel = text(
            "Tiempo %.2f s / %.1f s   ·   %d pistas".format(
                currentTime, clip.duration, clip.tracks.size
            ), 8f, MUTED
        )
        timelineDock.addView(timelineLabel)
        timelineSeek = SeekBar(this).apply {
            max = 1000
            progress = ((currentTime / clip.duration.coerceAtLeast(0.01f)) * 1000).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, user: Boolean) {
                    if (user) {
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
        timelineDock.addView(timelineSeek, LinearLayout.LayoutParams(-1, dp(25)))

        val trackScroll = ScrollView(this).apply { isFillViewport = false }
        val tracksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (clip.tracks.isEmpty()) {
            tracksBox.addView(text(
                "No hay keyframes. Selecciona un objeto, coloca el cabezal y pulsa + Key.",
                8f, MUTED
            ))
        }
        clip.tracks.forEach { track ->
            val node = project.scene.nodes.firstOrNull { it.id == track.nodeId }
            val bone = project.rigs.asSequence().flatMap { it.bones.asSequence() }
                .firstOrNull { it.proxyNodeId == track.nodeId }
            val title = bone?.name ?: node?.name ?: "Canal eliminado"
            val times = track.keys.map { it.time }
            val group = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            group.addView(btn(
                if (track.nodeId in expandedTimelineTracks) "▾" else "▸",
                {
                    if (track.nodeId in expandedTimelineTracks) expandedTimelineTracks.remove(track.nodeId)
                    else expandedTimelineTracks.add(track.nodeId)
                    buildTimelineDock()
                }
            ), LinearLayout.LayoutParams(dp(24), dp(24)))
            group.addView(text(title, 8.5f, TEXT, true), LinearLayout.LayoutParams(dp(100), dp(24)))
            group.addView(KeyframeLaneView(
                this, times, clip.duration, { currentTime }
            ) { time ->
                currentTime = time
                TimelineEvaluator.apply(clip, currentTime, project.scene)
                updateTimelineUi()
                pushSceneToRenderer()
            }, LinearLayout.LayoutParams(0, dp(24), 1f))
            group.setOnClickListener {
                if (node != null) selectedId = node.id
                expandedTimelineTracks.add(track.nodeId)
                buildTimelineDock()
                refreshViewportSelection()
            }
            tracksBox.addView(group)
            if (track.nodeId in expandedTimelineTracks) {
                listOf("Posición", "Rotación", "Escala").forEach { channel ->
                    val child = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                    child.addView(text("  " + channel, 8f, MUTED),
                        LinearLayout.LayoutParams(dp(124), dp(20)))
                    child.addView(KeyframeLaneView(
                        this, times, clip.duration, { currentTime }
                    ) { time ->
                        currentTime = time
                        TimelineEvaluator.apply(clip, currentTime, project.scene)
                        updateTimelineUi()
                        pushSceneToRenderer()
                    }, LinearLayout.LayoutParams(0, dp(20), 1f))
                    tracksBox.addView(child)
                }
            }
        }
        trackScroll.addView(tracksBox)
        timelineDock.addView(trackScroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun updateShadingButtons() {
        shadingButtons.forEach { (mode, button) ->
            val active = mode == viewportShading
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (active) ACCENT else SURFACE_2
            ))
            button.setTextColor(if (active) 0xff292929.toInt() else TEXT)
        }
    }

    private fun updateViewportOptionButtons() {
        val states = mapOf(
            "BACKGROUND" to skyEnabled,
            "LIGHTS" to sceneLightsEnabled,
            "GRID" to gridVisible
        )
        states.forEach { (key, enabled) ->
            val button = viewportOptionButtons[key] ?: return@forEach
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (enabled) ACCENT else SURFACE_2
            ))
            button.setTextColor(if (enabled) 0xff292929.toInt() else TEXT)
            button.text = when (key) {
                "BACKGROUND" -> if (enabled) "Fondo ON" else "Fondo OFF"
                "LIGHTS" -> if (enabled) "Luz ON" else "Luz OFF"
                else -> if (enabled) "Grid ON" else "Grid OFF"
            }
        }
    }

    private fun updateViewportBadge() {
        if (!::viewportBadge.isInitialized) return
        val mode = when (viewportShading) {
            "VERTICES" -> "VÉRTICES"
            "WIREFRAME" -> "ARISTAS"
            "SOLID" -> "SÓLIDO"
            "MATERIAL" -> "MATERIAL"
            else -> "RENDER"
        }
        viewportBadge.text = mode + "  ·  FONDO " + (if (skyEnabled) "ON" else "OFF") +
            "  ·  LUZ " + (if (sceneLightsEnabled) "ON" else "OFF")
    }

    private fun applyImmersiveWorkspace() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && editorOpen) applyImmersiveWorkspace()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveWorkspace()
        gizmoView?.invalidate()
        helperOverlayView?.invalidate()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (editorOpen && currentFocus !is EditText) {
            when (keyCode) {
                KeyEvent.KEYCODE_F -> { focusSelectedObject(); return true }
                KeyEvent.KEYCODE_G -> { transformMode = "MOVE"; updateModeButtons(); gizmoView?.invalidate(); return true }
                KeyEvent.KEYCODE_R -> { transformMode = "ROTATE"; updateModeButtons(); gizmoView?.invalidate(); return true }
                KeyEvent.KEYCODE_S -> { transformMode = "SCALE"; updateModeButtons(); gizmoView?.invalidate(); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun updateTabButtons() {
        tabButtons.forEach { (name, button) ->
            val active = activeTab == name
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (active) ACCENT else SURFACE_2
            ))
            button.setTextColor(if (active) 0xff292929.toInt() else TEXT)
        }
    }

    private fun updatePrecisionButtons() {
        if (::precisionSpaceButton.isInitialized) {
            precisionSpaceButton.text = transformSpace
            precisionSpaceButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (transformSpace == "LOCAL") ACCENT else SURFACE_2
            ))
            precisionSpaceButton.setTextColor(if (transformSpace == "LOCAL") 0xff292929.toInt() else TEXT)
        }
        if (::precisionSnapButton.isInitialized) {
            precisionSnapButton.text = if (snapEnabled) "Imán ON" else "Imán OFF"
            precisionSnapButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (snapEnabled) ACCENT else SURFACE_2
            ))
            precisionSnapButton.setTextColor(if (snapEnabled) 0xff292929.toInt() else TEXT)
        }
    }

    private fun updateModeButtons() {
        modeButtons.forEach { (name, button) ->
            val active = transformMode == name
            button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (active) ACCENT else SURFACE_2
            ))
            button.setTextColor(if (active) 0xff292929.toInt() else TEXT)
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

    private fun parentLocalDirection(node:SceneNode,direction:Vec3,removeParentScale:Boolean=false):Vec3 {
        val parent=project.scene.nodes.firstOrNull { it.id==node.parentId } ?: return direction
        val parentWorld=worldTransform(parent)
        val matrix=if(removeParentScale) rotationMatrix(parentWorld.rotationEuler) else transformMatrix(parentWorld)
        val inverse=FloatArray(16)
        if(!Matrix.invertM(inverse,0,matrix,0)) return direction
        val output=FloatArray(4)
        Matrix.multiplyMV(output,0,inverse,0,floatArrayOf(direction.x,direction.y,direction.z,0f),0)
        return Vec3(output[0],output[1],output[2])
    }

    private fun rotationMatrix(euler:Vec3):FloatArray {
        val matrix=FloatArray(16)
        Matrix.setIdentityM(matrix,0)
        Matrix.rotateM(matrix,0,euler.x,1f,0f,0f)
        Matrix.rotateM(matrix,0,euler.y,0f,1f,0f)
        Matrix.rotateM(matrix,0,euler.z,0f,0f,1f)
        return matrix
    }

    private fun eulerFromRotationMatrix(matrix:FloatArray):Vec3 {
        val sinY=matrix[8].coerceIn(-1f,1f)
        val y=kotlin.math.asin(sinY)
        val cosY=kotlin.math.cos(y)
        val x:Float
        val z:Float
        if(kotlin.math.abs(cosY)>0.00001f) {
            x=kotlin.math.atan2(-matrix[9],matrix[10])
            z=kotlin.math.atan2(-matrix[4],matrix[0])
        } else {
            x=(if(sinY>=0f) 1f else -1f)*kotlin.math.atan2(matrix[1],matrix[5])
            z=0f
        }
        val degrees=180f/Math.PI.toFloat()
        return Vec3(x*degrees,y*degrees,z*degrees)
    }

    private fun applyRotationDelta(node:SceneNode,axis:Int,amount:Float) {
        val axisRotation=FloatArray(16)
        Matrix.setIdentityM(axisRotation,0)
        when(axis) {
            0 -> Matrix.rotateM(axisRotation,0,amount,1f,0f,0f)
            1 -> Matrix.rotateM(axisRotation,0,amount,0f,1f,0f)
            else -> Matrix.rotateM(axisRotation,0,amount,0f,0f,1f)
        }
        val localRotation=rotationMatrix(node.transform.rotationEuler)
        val result=FloatArray(16)
        if(transformSpace=="LOCAL") {
            Matrix.multiplyMM(result,0,localRotation,0,axisRotation,0)
        } else {
            val parent=project.scene.nodes.firstOrNull { it.id==node.parentId }
            val parentRotation=parent?.let { rotationMatrix(worldTransform(it).rotationEuler) }
                ?: FloatArray(16).also { Matrix.setIdentityM(it,0) }
            val worldRotation=FloatArray(16)
            Matrix.multiplyMM(worldRotation,0,parentRotation,0,localRotation,0)
            val rotatedWorld=FloatArray(16)
            Matrix.multiplyMM(rotatedWorld,0,axisRotation,0,worldRotation,0)
            val inverseParent=FloatArray(16)
            if(!Matrix.invertM(inverseParent,0,parentRotation,0)) return
            Matrix.multiplyMM(result,0,inverseParent,0,rotatedWorld,0)
        }
        node.transform.rotationEuler=eulerFromRotationMatrix(result)
    }

    private fun applyGizmoDelta(axis: Int, delta: Float) {
        val node = selectedNode()
        if (node == null) {
            val helper = selectedGizmoTransform() ?: return
            val id = selectedHelperId ?: return
            val axisDirection = when (axis) {
                0 -> Vec3(1f, 0f, 0f)
                1 -> Vec3(0f, 1f, 0f)
                else -> Vec3(0f, 0f, 1f)
            }
            when (transformMode) {
                "MOVE" -> {
                    val amount = snapDelta(axis, delta * 1.6f, 0.25f)
                    when (id.substringBefore(":")) {
                        "CAMERA" -> {
                            helper.position.x += axisDirection.x * amount
                            helper.position.y += axisDirection.y * amount
                            helper.position.z += axisDirection.z * amount
                        }
                        "LIGHT" -> {
                            val index = id.substringAfter(":").toIntOrNull() ?: -1
                            project.lights.getOrNull(index)?.let { light ->
                                light.position.x += axisDirection.x * amount
                                light.position.y += axisDirection.y * amount
                                light.position.z += axisDirection.z * amount
                                normalizeLightDirection(light)
                            }
                        }
                    }
                }
                "ROTATE" -> {
                    val amount = snapDelta(axis, delta * 90f, 15f)
                    val parts = id.split(":")
                    val index = parts.getOrNull(1)?.toIntOrNull()
                    when (parts.firstOrNull()) {
                        "CAMERA" -> project.scene.cameras.getOrNull(index ?: -1)?.let { camera ->
                            when (axis) {
                                0 -> camera.transform.rotationEuler.x += amount
                                1 -> camera.transform.rotationEuler.y += amount
                                else -> camera.transform.rotationEuler.z += amount
                            }
                        }
                        "LIGHT" -> project.lights.getOrNull(index ?: -1)?.takeIf { it.kind == "DIRECTIONAL" }?.let { light ->
                            val rotation = FloatArray(16)
                            Matrix.setIdentityM(rotation, 0)
                            when (axis) {
                                0 -> Matrix.rotateM(rotation, 0, amount, 1f, 0f, 0f)
                                1 -> Matrix.rotateM(rotation, 0, amount, 0f, 1f, 0f)
                                else -> Matrix.rotateM(rotation, 0, amount, 0f, 0f, 1f)
                            }
                            val result = FloatArray(4)
                            Matrix.multiplyMV(result, 0, rotation, 0,
                                floatArrayOf(light.position.x, light.position.y, light.position.z, 0f), 0)
                            light.position = Vec3(result[0], result[1], result[2])
                            normalizeLightDirection(light)
                        }
                    }
                }
            }
            pushSceneToRenderer()
            helperOverlayView?.invalidate()
            gizmoView?.invalidate()
            return
        }
        val axisDirection=when(axis) {
            0 -> Vec3(1f,0f,0f)
            1 -> Vec3(0f,1f,0f)
            else -> Vec3(0f,0f,1f)
        }
        when (transformMode) {
            "MOVE" -> {
                val amount=snapDelta(axis,delta*1.6f,0.25f)
                val localDirection=if(transformSpace=="LOCAL") axisDirection else parentLocalDirection(node,axisDirection)
                val localAmount=localDirection*amount
                node.transform.position.x+=localAmount.x
                node.transform.position.y+=localAmount.y
                node.transform.position.z+=localAmount.z
            }
            "ROTATE" -> {
                val amount=snapDelta(axis,delta*90f,15f)
                applyRotationDelta(node,axis,amount)
            }
            "SCALE" -> {
                val amount=snapDelta(axis,delta*0.25f,0.1f)
                val factor=(1f+amount).coerceIn(0.1f,3f)
                val mapped=if(transformSpace=="LOCAL") axisDirection else parentLocalDirection(node,axisDirection,removeParentScale=true)
                val localAxis=when {
                    kotlin.math.abs(mapped.x)>=kotlin.math.abs(mapped.y) && kotlin.math.abs(mapped.x)>=kotlin.math.abs(mapped.z) -> 0
                    kotlin.math.abs(mapped.y)>=kotlin.math.abs(mapped.z) -> 1
                    else -> 2
                }
                when(localAxis) {
                    0 -> node.transform.scale.x=(node.transform.scale.x*factor).coerceIn(0.01f,100f)
                    1 -> node.transform.scale.y=(node.transform.scale.y*factor).coerceIn(0.01f,100f)
                    else -> node.transform.scale.z=(node.transform.scale.z*factor).coerceIn(0.01f,100f)
                }
            }
        }
        pushSceneToRenderer()
        gizmoView?.invalidate()
    }

    private fun selectedHelperTransform(): Transform? {
        val id = selectedHelperId ?: return null
        val parts = id.split(":")
        val index = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return when (parts.firstOrNull()) {
            "CAMERA" -> project.scene.cameras.getOrNull(index)?.transform
            "LIGHT" -> project.lights.getOrNull(index)?.let { Transform(position = it.position) }
            else -> null
        }
    }

    private fun selectedGizmoTransform(): Transform? {
        val node = selectedNode()
        return if (node != null) worldTransform(node) else selectedHelperTransform()
    }

    private fun selectedViewTarget(): Pair<Vec3, Float> {
        val node = selectedNode()
        if (node == null) {
            val helper = selectedHelperTransform()
            return (helper?.position?.copy() ?: Vec3()) to 0.65f
        }
        val transform = worldTransform(node)
        val mesh = node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
        val localRadius = mesh.positions.maxOfOrNull {
            kotlin.math.sqrt(it.x * it.x + it.y * it.y + it.z * it.z)
        } ?: 1f
        val maxScale = maxOf(
            kotlin.math.abs(transform.scale.x),
            kotlin.math.abs(transform.scale.y),
            kotlin.math.abs(transform.scale.z)
        )
        return transform.position to (localRadius * maxScale).coerceAtLeast(0.35f)
    }

    private fun focusSelectedObject() {
        val target = selectedViewTarget()
        if (selectedNode() == null && selectedHelperId == null) {
            toast("Selecciona un objeto, cámara o luz para enfocar.")
            return
        }
        renderer.exitCameraView()
        renderer.focusAt(target.first, target.second)
        requestViewportRender()
        gizmoView?.invalidate()
        helperOverlayView?.invalidate()
    }

    private fun refreshViewportSelection() {
        val label = selectedNode()?.name ?: selectedHelperLabel() ?: "Sin selección"
        if (::viewportInfo.isInitialized) viewportInfo.text = label
        gizmoView?.invalidate()
        helperOverlayView?.invalidate()
        physicsOverlayView?.invalidate()
        if (::sceneTree.isInitialized) buildSceneTree()
        if (::panel.isInitialized) buildPanel()
    }

    private fun selectedHelperLabel(): String? {
        val id = selectedHelperId ?: return null
        val parts = id.split(":")
        val index = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return when (parts.firstOrNull()) {
            "CAMERA" -> project.scene.cameras.getOrNull(index)?.name
            "LIGHT" -> project.lights.getOrNull(index)?.name
            else -> null
        }
    }

    private fun selectHelper(id: String) {
        selectedId = null
        selectedHelperId = id
        refreshViewportSelection()
        openEditor("Camera")
    }

    private fun buildPanel() {
        shaderPreviewButton = null
        panel.removeAllViews()
        physicsOverlayView?.invalidate()
        when (activeTab) {
            "Scene" -> scenePanel()
            "Add" -> addPanel()
            "Transform" -> transformPanel()
            "Materials" -> materialsPanel()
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
        project.scene.nodes.forEach { node ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(2), dp(6), dp(2)) }
            row.addView(text((if (node.id == selectedId) "◆  " else "◇  ") + node.name, 13f,
                if (node.id == selectedId) ACCENT else TEXT, node.id == selectedId), LinearLayout.LayoutParams(0, dp(38), 1f))
            row.addView(btn("⋯", { objectActions(node) }))
            row.setOnClickListener {
                selectedId = node.id
                selectedHelperId = null
                openEditor("Scene")
            }
            row.setBackgroundColor(if (node.id == selectedId) 0xff263a4e.toInt() else Color.TRANSPARENT)
            panel.addView(row)
        }
        panel.addView(text("Cámaras: " + project.scene.cameras.size + "  ·  Luces: " + project.lights.size +
            "  ·  Armatures: " + project.rigs.size, 10f, MUTED))
    }

    private fun objectActions(node: SceneNode) {
        AlertDialog.Builder(this).setTitle(node.name)
            .setItems(arrayOf("Seleccionar", "Renombrar", "Duplicar", "Cambiar padre", "Eliminar", "Añadir física")) { _, choice ->
                when (choice) {
                    0 -> { selectedId = node.id; openEditor("Scene") }
                    1 -> renameNode(node)
                    2 -> duplicateNode(node)
                    3 -> chooseParentNode(node)
                    4 -> { deleteSceneNode(node); pushSceneToRenderer(); openEditor("Scene") }
                    5 -> { recordUndo(); node.physics = node.physics ?: PhysicsBody(); openEditor("Scene") }
                }
            }.show()
    }

    private fun helperActions(id: String) {
        val type = id.substringBefore(":")
        val index = id.substringAfter(":", "").toIntOrNull() ?: return
        val name = when (type) {
            "CAMERA" -> project.scene.cameras.getOrNull(index)?.name
            "LIGHT" -> project.lights.getOrNull(index)?.name
            else -> null
        } ?: return
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("Seleccionar", "Renombrar", "Duplicar", "Eliminar")) { _, choice ->
                when (choice) {
                    0 -> selectHelper(id)
                    1 -> renameHelper(id)
                    2 -> duplicateHelper(id)
                    3 -> deleteHelper(id)
                }
            }.show()
    }

    private fun renameHelper(id: String) {
        val type = id.substringBefore(":")
        val index = id.substringAfter(":", "").toIntOrNull() ?: return
        val currentName = when (type) {
            "CAMERA" -> project.scene.cameras.getOrNull(index)?.name
            "LIGHT" -> project.lights.getOrNull(index)?.name
            else -> null
        } ?: return
        val input = EditText(this).apply { setText(currentName); hint = "Nombre del elemento" }
        AlertDialog.Builder(this).setTitle("Renombrar elemento").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val newName = input.text.toString().trim().ifBlank { currentName }
                recordUndo()
                when (type) {
                    "CAMERA" -> project.scene.cameras.getOrNull(index)?.name = newName
                    "LIGHT" -> project.lights.getOrNull(index)?.name = newName
                }
                buildSceneTree()
                helperOverlayView?.invalidate()
                saveAutosave()
            }.show()
    }

    private fun duplicateHelper(id: String) {
        val type = id.substringBefore(":")
        val index = id.substringAfter(":", "").toIntOrNull() ?: return
        recordUndo()
        when (type) {
            "CAMERA" -> {
                val camera = project.scene.cameras.getOrNull(index) ?: return
                val copy = camera.copy(
                    name = camera.name + " Copy",
                    transform = Transform(
                        camera.transform.position.copy(x = camera.transform.position.x + 0.6f),
                        camera.transform.rotationEuler.copy(),
                        camera.transform.scale.copy()
                    )
                )
                project.scene.cameras.add(copy)
                selectedHelperId = "CAMERA:" + project.scene.cameras.lastIndex
            }
            "LIGHT" -> {
                val light = project.lights.getOrNull(index) ?: return
                val copy = light.copy(
                    name = light.name + " Copy",
                    position = light.position.copy(x = light.position.x + if (light.kind == "DIRECTIONAL") 0.15f else 0.6f),
                    color = light.color.copy()
                )
                if (copy.kind == "DIRECTIONAL") normalizeLightDirection(copy)
                project.lights.add(copy)
                selectedHelperId = "LIGHT:" + project.lights.lastIndex
            }
        }
        selectedId = null
        pushSceneToRenderer()
        buildSceneTree()
        openEditor("Camera")
    }

    private fun deleteHelper(id: String) {
        val type = id.substringBefore(":")
        val index = id.substringAfter(":", "").toIntOrNull() ?: return
        recordUndo()
        when (type) {
            "CAMERA" -> {
                val camera = project.scene.cameras.getOrNull(index) ?: return
                if (renderer.activeCamera === camera) renderer.exitCameraView()
                project.scene.cameras.removeAt(index)
            }
            "LIGHT" -> {
                if (index !in project.lights.indices) return
                project.lights.removeAt(index)
            }
            else -> return
        }
        selectedHelperId = null
        selectedId = project.scene.nodes.firstOrNull()?.id
        pushSceneToRenderer()
        buildSceneTree()
        helperOverlayView?.invalidate()
        openEditor("Camera")
    }

    private fun chooseParentNode(node:SceneNode) {
        fun isDescendant(candidate:SceneNode):Boolean {
            var current:SceneNode?=candidate
            val visited=mutableSetOf<String>()
            while(current!=null && visited.add(current.id)) {
                if(current.parentId==node.id) return true
                val parentId=current.parentId
                current=if(parentId==null) null else project.scene.nodes.firstOrNull { it.id==parentId }
            }
            return false
        }
        val candidates=project.scene.nodes.filter { it.id!=node.id && !isDescendant(it) }
        val options=listOf("Sin padre") + candidates.map { it.name }
        AlertDialog.Builder(this).setTitle("Cambiar padre · " + node.name)
            .setItems(options.toTypedArray()) { _,choice ->
                val parentId=if(choice==0) null else candidates.getOrNull(choice-1)?.id
                setNodeParent(node,parentId)
            }
            .setNegativeButton("Cancelar",null)
            .show()
    }

    private fun setNodeParent(node:SceneNode,parentId:String?) {
        if(parentId==node.id) return
        val parent=parentId?.let { id -> project.scene.nodes.firstOrNull { it.id==id } }
        if(parentId!=null && parent==null) return
        val worldBefore=transformMatrix(worldTransform(node))
        val nextTransform=if(parent==null) {
            worldTransform(node).let { Transform(it.position.copy(),it.rotationEuler.copy(),it.scale.copy()) }
        } else {
            val inverseParent=FloatArray(16)
            if(!Matrix.invertM(inverseParent,0,transformMatrix(worldTransform(parent)),0)) {
                toast("No se pudo calcular la transformación del padre.")
                return
            }
            val local=FloatArray(16)
            Matrix.multiplyMM(local,0,inverseParent,0,worldBefore,0)
            decomposeTransform(local)
        }
        recordUndo()
        node.parentId=parentId
        node.transform=nextTransform
        pushSceneToRenderer()
        toast(if(parent==null) "Objeto separado de su padre" else "Padre asignado: " + parent.name)
        openEditor("Scene")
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
            listOf("Cápsula" to "CAPSULE", "Tela" to "CLOTH")
        )
        kinds.forEach { line ->
            val row = LinearLayout(this)
            line.forEach { pair ->
                row.addView(btn("+ " + pair.first, {
                    val position = if (pair.second == "CLOTH") Vec3(0f, 2.8f, 0f) else Vec3(0f, 1f, 0f)
                    addObject(pair.first, pair.second, position, true)
                    if (pair.second == "CLOTH") {
                        selectedNode()?.let { node ->
                            val mesh = node.mesh
                            val rest = mesh?.positions?.map { it.copy() }?.toMutableList() ?: mutableListOf()
                            val soft = SoftBodySettings(restPositions = rest)
                            val highest = rest.maxOfOrNull { it.y }
                            if (highest != null) {
                                rest.indices.filter { highest - rest[it].y <= 0.0001f }.forEach {
                                    soft.pinnedVertices.add(it)
                                }
                            }
                            node.softBody = soft
                        }
                        openEditor("Physics")
                    } else {
                        openEditor("Scene")
                    }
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
                    panel.addView(navigation)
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
                    faceRow.addView(btn("Poke", {
                        recordUndo()
                        if (MeshEditing.pokeTriangle(mesh, selectedFaceIndex)) {
                            selectedFaceIndex = faceCount
                            pushSceneToRenderer()
                            toast("Cara dividida en tres regiones")
                            openEditor("Transform")
                        } else toast("No se pudo dividir esta cara.")
                    }))
                    faceRow.addView(btn("Separar", {
                        recordUndo()
                        if (MeshEditing.splitTriangle(mesh, selectedFaceIndex)) {
                            pushSceneToRenderer()
                            toast("Cara desconectada de sus vecinas")
                            openEditor("Transform")
                        } else toast("No se pudo separar esta cara.")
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
            topologyRow.addView(btn("Subdividir", {
                recordUndo()
                if (MeshEditing.subdivide(mesh, 1)) {
                    selectedFaceIndex = (selectedFaceIndex * 4).coerceAtMost(
                        ((mesh.triangleIndices.size / 3) - 1).coerceAtLeast(0)
                    )
                    pushSceneToRenderer()
                    toast("Cada triángulo se dividió en cuatro.")
                    openEditor("Transform")
                } else {
                    toast("La malla está vacía o supera el límite seguro de subdivisión.")
                }
            }, true))
            topologyRow.addView(btn("Dividir cara", {
                recordUndo()
                if (MeshEditing.subdivideFace(mesh, selectedFaceIndex)) {
                    pushSceneToRenderer()
                    toast("Cara seleccionada dividida; las aristas compartidas se actualizaron.")
                    openEditor("Transform")
                } else {
                    toast("Selecciona una cara válida antes de dividirla.")
                }
            }))
            topologyRow.addView(btn("Subdividir ×2", {
                recordUndo()
                if (MeshEditing.subdivide(mesh, 2)) {
                    selectedFaceIndex = (selectedFaceIndex * 16).coerceAtMost(
                        ((mesh.triangleIndices.size / 3) - 1).coerceAtLeast(0)
                    )
                    pushSceneToRenderer()
                    toast("Dos niveles de subdivisión aplicados.")
                    openEditor("Transform")
                } else {
                    toast("La malla superaría el límite seguro de geometría.")
                }
            }))
            topologyRow.addView(btn("Loop suave", {
                recordUndo()
                if (LoopSubdivision.apply(mesh, 1)) {
                    selectedFaceIndex = (selectedFaceIndex * 4).coerceAtMost(
                        ((mesh.triangleIndices.size / 3) - 1).coerceAtLeast(0)
                    )
                    pushSceneToRenderer()
                    toast("Subdivisión Loop aplicada: topología suavizada.")
                    openEditor("Transform")
                } else toast("No se pudo aplicar Loop: revisa la malla o el límite de geometría.")
            }))
            topologyRow.addView(btn("Loop ×2", {
                recordUndo()
                if (LoopSubdivision.apply(mesh, 2)) {
                    selectedFaceIndex = (selectedFaceIndex * 16).coerceAtMost(
                        ((mesh.triangleIndices.size / 3) - 1).coerceAtLeast(0)
                    )
                    pushSceneToRenderer()
                    toast("Dos niveles de subdivisión Loop aplicados.")
                    openEditor("Transform")
                } else toast("No se pudo aplicar Loop ×2: límite de geometría o topología inválida.")
            }))
            topologyRow.addView(btn("Suavizar", {
                recordUndo()
                if (MeshEditing.smooth(mesh, 1, 0.35f)) {
                    pushSceneToRenderer()
                    toast("Suavizado de malla aplicado.")
                    openEditor("Transform")
                } else toast("La malla no tiene suficiente geometría para suavizar.")
            }))
            topologyRow.addView(btn("Suavizar ×3", {
                recordUndo()
                if (MeshEditing.smooth(mesh, 3, 0.35f)) {
                    pushSceneToRenderer()
                    toast("Tres pasadas de suavizado aplicadas.")
                    openEditor("Transform")
                } else toast("La malla no tiene suficiente geometría para suavizar.")
            }))
            topologyRow.addView(btn("Recalcular normales", {
                recordUndo(); MeshEditing.recalculateNormals(mesh); pushSceneToRenderer(); toast("Normales recalculadas")
            }))
            topologyRow.addView(btn("Invertir normales", {
                recordUndo(); MeshEditing.flipNormals(mesh); pushSceneToRenderer(); toast("Normales invertidas")
            }))
            panel.addView(topologyRow)
            panel.addView(text("Modo malla: selección de vértices, aristas y triángulos; mover, fusionar, eliminar, extruir, inset y subdivisión triangular. La subdivisión actual es uniforme y no sustituye a Catmull-Clark/Loop ni al stack de modificadores.",8f,MUTED))
        }
    }

    private fun axisButtons(title: String, update: (Int, Float) -> Unit) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(text(title, 10f, MUTED), LinearLayout.LayoutParams(dp(60), dp(36)))
        listOf("X","Y","Z").forEachIndexed { axis, name ->
            row.addView(btn(name + "−", { recordUndo(); update(axis, -1f); pushSceneToRenderer(); openEditor("Transform") }))
            row.addView(btn(name + "+", { recordUndo(); update(axis, 1f); pushSceneToRenderer(); openEditor("Transform") }))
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
                val parsed=fields.map { it.text.toString().toFloatOrNull() }
                if(parsed.any { it==null || !it.isFinite() }) {
                    toast("Introduce nueve valores numéricos válidos.")
                } else {
                    val v=parsed.filterNotNull()
                    recordUndo()
                    node.transform.position = Vec3(v[0],v[1],v[2])
                    node.transform.rotationEuler = Vec3(v[3],v[4],v[5])
                    node.transform.scale = Vec3(v[6].coerceAtLeast(0.01f),v[7].coerceAtLeast(0.01f),v[8].coerceAtLeast(0.01f))
                    pushSceneToRenderer(); openEditor("Transform")
                }
            }.show()
    }

    private fun materialsPanel() {
        val node = selectedNode() ?: run {
            section("Material", "Selecciona una malla en el visor o en la escena")
            return
        }
        section("Material", node.name)

        panel.addView(text("COLOR Y TEXTURA PRINCIPAL", 8f, MUTED, true))
        val colors = listOf(
            0xffd8d8d8.toInt(), 0xffe7a34c.toInt(), 0xff65a7d8.toInt(),
            0xff75b88b.toInt(), 0xffc77c91.toInt(), 0xff9985c9.toInt(),
            0xfff0d36a.toInt(), 0xff454545.toInt()
        )
        val swatches = LinearLayout(this)
        colors.forEach { color ->
            val selectedColor = kotlin.math.abs(node.material.baseColor.x - Color.red(color) / 255f) < 0.01f &&
                kotlin.math.abs(node.material.baseColor.y - Color.green(color) / 255f) < 0.01f &&
                kotlin.math.abs(node.material.baseColor.z - Color.blue(color) / 255f) < 0.01f
            val b = btn("●", {
                recordUndo()
                node.material.baseColor = Vec3(
                    Color.red(color) / 255f,
                    Color.green(color) / 255f,
                    Color.blue(color) / 255f
                )
                pushSceneToRenderer()
                buildPanel()
            }, selectedColor)
            b.setTextColor(color)
            swatches.addView(b, LinearLayout.LayoutParams(0, dp(30), 1f))
        }
        panel.addView(swatches)

        panel.addView(btn("Elegir textura de color…", {
            openTexturePicker("BASE_COLOR")
        }, true))
        val baseTexture = node.material.baseColorTextureUri ?: project.textureUris[node.id]
        panel.addView(text(
            if (baseTexture.isNullOrBlank()) "Sin textura principal" else "Textura principal aplicada",
            8f, MUTED
        ))
        if (!baseTexture.isNullOrBlank()) {
            panel.addView(btn("Quitar textura principal", {
                recordUndo()
                node.material.baseColorTextureUri = null
                project.textureUris.remove(node.id)
                pushSceneToRenderer()
                openEditor("Materials")
            }))
        }

        panel.addView(btn(
            if (materialAdvanced) "▾ Ocultar opciones avanzadas" else "▸ Opciones avanzadas",
            {
                materialAdvanced = !materialAdvanced
                openEditor("Materials")
            },
            materialAdvanced
        ))

        if (!materialAdvanced) {
            panel.addView(text(
                "Flujo sencillo: elige un color o asigna una imagen como textura del material. Los mapas adicionales se encuentran en Opciones avanzadas.",
                8f, MUTED
            ))
            return
        }

        panel.addView(text("SUPERFICIE PBR", 8f, MUTED, true))
        fun addMaterialSlider(
            label: String,
            initial: Float,
            setter: (Float) -> Unit
        ) {
            val valueLabel = text("$label  %.2f".format(initial), 8.5f, MUTED)
            panel.addView(valueLabel)
            panel.addView(SeekBar(this).apply {
                max = 100
                progress = (initial.coerceIn(0f, 1f) * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val normalized = value / 100f
                        setter(normalized)
                        valueLabel.text = "$label  %.2f".format(normalized)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { pushSceneToRenderer() }
                })
            })
        }
        addMaterialSlider("Rugosidad", node.material.roughness) { node.material.roughness = it }
        addMaterialSlider("Metallicidad", node.material.metallic) { node.material.metallic = it }
        addMaterialSlider("Oclusión", node.material.occlusionStrength) { node.material.occlusionStrength = it }
        addMaterialSlider("Opacidad", node.material.baseColorAlpha) { node.material.baseColorAlpha = it }

        panel.addView(btn("Modo alfa: " + node.material.alphaMode, {
            recordUndo()
            node.material.alphaMode = when (node.material.alphaMode) {
                "OPAQUE" -> "MASK"
                "MASK" -> "BLEND"
                else -> "OPAQUE"
            }
            openEditor("Materials")
        }, node.material.alphaMode != "OPAQUE"))

        panel.addView(text("MAPAS AVANZADOS", 8f, MUTED, true))
        val slots = listOf(
            "NORMAL" to "Normal",
            "METALLIC_ROUGHNESS" to "Metal / Rough",
            "OCCLUSION" to "AO",
            "EMISSIVE" to "Emisión"
        )
        slots.forEach { (slot, label) ->
            val current = when (slot) {
                "NORMAL" -> node.material.normalTextureUri
                "METALLIC_ROUGHNESS" -> node.material.metallicRoughnessTextureUri
                "OCCLUSION" -> node.material.occlusionTextureUri
                else -> node.material.emissiveTextureUri
            }
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text(label + if (current.isNullOrBlank()) "  ·  Sin mapa" else "  ·  Asignado",
                8f, MUTED), LinearLayout.LayoutParams(0, dp(32), 1f))
            row.addView(btn("Cargar…", { openTexturePicker(slot) }))
            row.addView(btn("×", {
                recordUndo()
                when (slot) {
                    "NORMAL" -> node.material.normalTextureUri = null
                    "METALLIC_ROUGHNESS" -> node.material.metallicRoughnessTextureUri = null
                    "OCCLUSION" -> node.material.occlusionTextureUri = null
                    else -> node.material.emissiveTextureUri = null
                }
                pushSceneToRenderer()
                openEditor("Materials")
            }, !current.isNullOrBlank()))
            panel.addView(row)
        }
        panel.addView(text(
            "Las imágenes se cargan desde Archivos y se incrustan en los mapas del material. Para exportar escenas con texturas vinculadas, usa Exportar escena OBJ + MTL o GLB.",
            8f, MUTED
        ))
    }

    private fun animationPanel() {
        val node = selectedNode()
        val clip = activeClip()
        section("Timeline de animación", "Clips, reproducción y keyframes de transformación")
        val controls = LinearLayout(this)
        controls.addView(btn(if (playing) "Ⅱ Pausa" else "▶ Play", { togglePlayback() }, true))
        controls.addView(btn("+ Keyframe", { addKeyframe() }))
        controls.addView(btn("Nuevo clip", {
            recordUndo()
            project.scene.animations.add(AnimationClip("Animation " + (project.scene.animations.size + 1)))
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
        panel.addView(text("Clip: " + clip.name + "  ·  Pistas: " + clip.tracks.size +
            "  ·  Keyframes: " + clip.tracks.sumOf { it.keys.size },10f,MUTED))
        if (node != null) panel.addView(text("Seleccionado: " + node.name,10f,MUTED))
        panel.addView(text("Interpolación LINEAR y STEP por canal. Las curvas CUBICSPLINE importadas se aproximan por LINEAR; el editor de curvas todavía está pendiente.",10f,MUTED))
    }

    private fun softBodyPanel(node: SceneNode) {
        val mesh = node.mesh
        panel.addView(text("TELA Y SUPERFICIES FLEXIBLES", 8f, MUTED, true))
        if (mesh == null || mesh.positions.size < 3) {
            panel.addView(text("Este objeto no contiene una malla que pueda simularse.", 8f, MUTED))
            return
        }
        val current = node.softBody
        panel.addView(btn(
            if (simulating) "Ⅱ Pausar simulación" else "▶ Simular escena",
            { togglePhysics() },
            simulating
        ))
        panel.addView(btn(
            if (current == null) "＋ Activar simulación de tela" else if (current.enabled) "Tela · Simulación activa" else "Tela · Simulación pausada",
            {
                recordUndo()
                if (node.softBody == null) {
                    node.softBody = SoftBodySettings(
                        restPositions = mesh.positions.map { it.copy() }.toMutableList()
                    )
                } else {
                    node.softBody!!.enabled = !node.softBody!!.enabled
                }
                pushSceneToRenderer()
                openEditor("Physics")
            },
            current?.enabled == true || current == null
        ))
        val soft = node.softBody ?: return

        fun addSoftSlider(
            label: String,
            value: Float,
            maxValue: Float,
            formatter: (Float) -> String,
            setter: (Float) -> Unit
        ) {
            val valueLabel = text(formatter(value), 8f, MUTED)
            panel.addView(valueLabel)
            panel.addView(SeekBar(this).apply {
                max = 100
                progress = (value.coerceIn(0f, maxValue) / maxValue.coerceAtLeast(0.001f) * 100f).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val result = maxValue * progress / 100f
                        setter(result)
                        valueLabel.text = formatter(result)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
                })
            })
        }

        addSoftSlider(
            "Rigidez estructural  %.2f".format(soft.stiffness),
            soft.stiffness, 1f,
            { "Rigidez estructural  %.2f".format(it) }
        ) { soft.stiffness = it }
        addSoftSlider(
            "Amortiguación  %.3f".format(soft.damping),
            soft.damping, 0.5f,
            { "Amortiguación  %.3f".format(it) }
        ) { soft.damping = it }
        addSoftSlider(
            "Flexión  %.2f".format(soft.bending),
            soft.bending, 1f,
            { "Flexión  %.2f".format(it) }
        ) { soft.bending = it }
        addSoftSlider(
            "Escala de gravedad  %.2f".format(soft.gravityScale),
            soft.gravityScale.coerceIn(0f, 2f), 2f,
            { "Escala de gravedad  %.2f".format(it) }
        ) { soft.gravityScale = it }

        panel.addView(text("VIENTO UNIFORME SIMPLE", 8f, MUTED, true))
        val windDirections = LinearLayout(this)
        listOf(
            "Sin viento" to Vec3(0f, 0f, 1f),
            "X+" to Vec3(1f, 0f, 0f),
            "X−" to Vec3(-1f, 0f, 0f),
            "Z+" to Vec3(0f, 0f, 1f),
            "Z−" to Vec3(0f, 0f, -1f)
        ).forEach { (label, direction) ->
            windDirections.addView(btn(label, {
                recordUndo()
                soft.windDirection = direction.copy()
                soft.windStrength = if (label == "Sin viento") 0f else soft.windStrength.coerceAtLeast(2f)
                openEditor("Physics")
            }, if (label == "Sin viento") soft.windStrength == 0f else
                soft.windStrength > 0f && soft.windDirection == direction),
                LinearLayout.LayoutParams(0, dp(28), 1f))
        }
        panel.addView(windDirections)
        addSoftSlider(
            "Fuerza del viento  %.1f".format(soft.windStrength),
            soft.windStrength.coerceIn(0f, 50f), 50f,
            { "Fuerza del viento  %.1f".format(it) }
        ) { soft.windStrength = it }

        panel.addView(text(
            "Iteraciones del solver: " + soft.solverIterations,
            8f, MUTED
        ))
        val iterations = LinearLayout(this)
        listOf(4, 8, 12, 16, 24).forEach { value ->
            iterations.addView(btn(value.toString(), {
                recordUndo()
                soft.solverIterations = value
                openEditor("Physics")
            }, soft.solverIterations == value), LinearLayout.LayoutParams(0, dp(28), 1f))
        }
        panel.addView(iterations)

        val anchors = LinearLayout(this)
        anchors.addView(btn("Anclar borde superior", {
            recordUndo()
            if (soft.restPositions.size != mesh.positions.size) {
                soft.restPositions.clear()
                soft.restPositions.addAll(mesh.positions.map { it.copy() })
            }
            val highest = soft.restPositions.maxOfOrNull { it.y }
            if (highest != null) {
                val threshold = 0.0001f
                val pins = soft.restPositions.indices.filter {
                    highest - soft.restPositions[it].y <= threshold
                }
                soft.pinnedVertices.clear()
                soft.pinnedVertices.addAll(pins)
                soft.previousPositions.clear()
                soft.previousPositions.addAll(mesh.positions.map { it.copy() })
                toast(pins.size.toString() + " vértices anclados.")
            }
            openEditor("Physics")
        }))
        anchors.addView(btn("Anclar vértice", {
            if (selectedVertexIndex !in mesh.positions.indices) {
                toast("Selecciona un vértice en modo edición primero.")
            } else {
                recordUndo()
                if (selectedVertexIndex !in soft.pinnedVertices) soft.pinnedVertices.add(selectedVertexIndex)
                openEditor("Physics")
            }
        }))
        panel.addView(anchors)
        val anchorActions = LinearLayout(this)
        anchorActions.addView(btn("Soltar anclajes", {
            recordUndo()
            soft.pinnedVertices.clear()
            openEditor("Physics")
        }))
        anchorActions.addView(btn("Restablecer forma", {
            recordUndo()
            if (soft.restPositions.size == mesh.positions.size) {
                mesh.positions.indices.forEach { index ->
                    mesh.positions[index] = soft.restPositions[index].copy()
                }
                soft.previousPositions.clear()
                soft.previousPositions.addAll(mesh.positions.map { it.copy() })
                pushSceneToRenderer()
                toast("Forma inicial restaurada.")
            } else {
                toast("La topología cambió; vuelve a generar la forma inicial.")
            }
        }))
        panel.addView(anchorActions)
        panel.addView(text(
            "Solver ligero de masas y restricciones estructurales/de flexión derivadas de la topología. Incluye gravedad, amortiguación, viento uniforme, anclajes y suelo plano. Aún no incluye autocolisión ni colisión tela-malla; no equivale al sistema Cloth de Blender.",
            8f, MUTED
        ))
    }

    private fun physicsPanel() {
        val node = selectedNode() ?: run {
            section("Física", "Selecciona un objeto de la escena")
            return
        }
        section("Física", node.name)
        panel.addView(text(
            "Primitivas: rápidas y editables. Malla exacta: usa los triángulos reales del modelo para escenarios estáticos; es más costosa y no se admite en cuerpos dinámicos.",
            8f, MUTED
        ))
        val body = node.physics
        panel.addView(btn(
            if (body == null) "＋ Añadir cuerpo físico" else "Quitar cuerpo físico",
            {
                recordUndo()
                if (node.physics == null) {
                    val mesh = node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                    val collider = PhysicsWorld.autoFitCollider(mesh, "BOX", "Collider principal")
                    node.physics = PhysicsBody(
                        bodyType = "DYNAMIC",
                        colliders = mutableListOf(collider)
                    )
                } else {
                    node.physics = null
                }
                openEditor("Physics")
            },
            true
        ))
        softBodyPanel(node)
        val activeBody = node.physics ?: return
        if (activeBody.colliders.isEmpty()) {
            activeBody.colliders.add(
                PhysicsCollider(
                    name = "Collider principal",
                    shape = activeBody.collisionShape,
                    center = activeBody.colliderCenter.copy(),
                    size = activeBody.colliderSize.copy(),
                    radius = activeBody.colliderRadius,
                    height = activeBody.colliderHeight
                )
            )
        }

        val bodyModes = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("STATIC" to "Estático", "KINEMATIC" to "Cinemático", "DYNAMIC" to "Dinámico").forEach { (mode, label) ->
            bodyModes.addView(btn(label, {
                if (mode != "STATIC" && activeBody.colliders.any { it.shape == "MESH" }) {
                    toast("La colisión de malla exacta está reservada a cuerpos estáticos. Usa una cápsula, esfera o caja para cuerpos dinámicos.")
                    return@btn
                }
                recordUndo()
                activeBody.bodyType = mode
                activeBody.isStatic = mode == "STATIC"
                openEditor("Physics")
            }, activeBody.bodyType == mode), LinearLayout.LayoutParams(0, dp(30), 1f))
        }
        panel.addView(text("TIPO DE CUERPO", 8f, MUTED, true))
        panel.addView(bodyModes)

        fun addPhysicsSlider(
            label: String,
            value: Float,
            maxValue: Float,
            formatter: (Float) -> String,
            parent: LinearLayout = panel,
            setter: (Float) -> Unit
        ) {
            val valueLabel = text(formatter(value), 8f, MUTED)
            parent.addView(valueLabel)
            parent.addView(SeekBar(this).apply {
                max = 100
                progress = ((value / maxValue.coerceAtLeast(0.001f)) * 100).toInt().coerceIn(0, 100)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val result = maxValue * progress / 100f
                        setter(result)
                        valueLabel.text = formatter(result)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
                })
            })
        }
        panel.addView(text("MUNDO FÍSICO", 8f, MUTED, true))
        val gravityLabel = text("Gravedad vertical  %.2f m/s²".format(-project.physicsGravity.y), 8f, MUTED)
        panel.addView(gravityLabel)
        panel.addView(SeekBar(this).apply {
            max = 100
            progress = ((-project.physicsGravity.y).coerceIn(0f, 30f) / 30f * 100f).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    project.physicsGravity.y = -(value / 100f * 30f)
                    if (simulating) physicsWorld.gravity.y = project.physicsGravity.y
                    gravityLabel.text = "Gravedad vertical  %.2f m/s²".format(-project.physicsGravity.y)
                }
                override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
            })
        })
        panel.addView(text("ITERACIONES DEL SOLVER", 8f, MUTED, true))
        val solverRow = LinearLayout(this)
        listOf(4, 8, 12, 16, 20).forEach { value ->
            solverRow.addView(btn(value.toString(), {
                recordUndo()
                project.physicsSolverIterations = value
                physicsWorld.solverIterations = value
                openEditor("Physics")
            }, project.physicsSolverIterations == value), LinearLayout.LayoutParams(0, dp(28), 1f))
        }
        panel.addView(solverRow)

        addPhysicsSlider("Masa", activeBody.mass.coerceIn(0.05f, 100f), 100f,
            { "Masa  %.2f kg".format(it.coerceAtLeast(0.05f)) }) {
            activeBody.mass = it.coerceAtLeast(0.05f)
        }
        addPhysicsSlider("Rebote", activeBody.restitution, 1f,
            { "Restitución  %.2f".format(it) }) { activeBody.restitution = it }
        addPhysicsSlider("Fricción", activeBody.friction, 1f,
            { "Fricción  %.2f".format(it) }) { activeBody.friction = it }
        addPhysicsSlider("Amortiguación lineal", activeBody.linearDamping.coerceIn(0f, 5f), 5f,
            { "Amortiguación lineal  %.2f".format(it) }) { activeBody.linearDamping = it }
        addPhysicsSlider("Amortiguación angular", activeBody.angularDamping.coerceIn(0f, 5f), 5f,
            { "Amortiguación angular  %.2f".format(it) }) { activeBody.angularDamping = it }

        panel.addView(btn(
            if (activeBody.useGravity) "Gravedad  ·  Activada" else "Gravedad  ·  Desactivada",
            {
                recordUndo()
                activeBody.useGravity = !activeBody.useGravity
                openEditor("Physics")
            },
            activeBody.useGravity
        ))
        if (activeBody.useGravity) {
            addPhysicsSlider(
                "Escala de gravedad",
                activeBody.gravityScale.coerceIn(-5f, 5f),
                5f,
                { "Gravedad  %.2f×".format(it - 0f) }
            ) { activeBody.gravityScale = it }
        }

        panel.addView(text("COLISIONADORES", 8f, MUTED, true))
        activeBody.colliders.forEachIndexed { index, collider ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(5), dp(4), dp(5), dp(4))
                setBackgroundColor(0x22303030)
            }
            val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            header.addView(text((index + 1).toString() + ". " + collider.name, 8.5f, TEXT, true),
                LinearLayout.LayoutParams(0, dp(28), 1f))
            header.addView(btn("×", {
                recordUndo()
                activeBody.colliders.removeAt(index)
                openEditor("Physics")
            }))
            card.addView(header)

            val shapeRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            listOf("BOX" to "Caja", "SPHERE" to "Esfera", "CAPSULE" to "Cápsula", "MESH" to "Malla").forEach { (shape, label) ->
                shapeRow.addView(btn(label, {
                    if (shape == "MESH" && activeBody.bodyType != "STATIC") {
                        toast("Cambia primero el cuerpo a Estático para usar la geometría exacta.")
                        return@btn
                    }
                    recordUndo()
                    collider.shape = shape
                    openEditor("Physics")
                }, collider.shape == shape), LinearLayout.LayoutParams(0, dp(28), 1f))
            }
            card.addView(shapeRow)
            card.addView(btn(
                if (collider.enabled) "Collider activado" else "Collider desactivado",
                {
                    recordUndo()
                    collider.enabled = !collider.enabled
                    openEditor("Physics")
                },
                collider.enabled
            ))
            card.addView(btn(
                if (collider.isTrigger) "Trigger  ·  Solo detectar" else "Sólido  ·  Resolver contacto",
                {
                    recordUndo()
                    collider.isTrigger = !collider.isTrigger
                    openEditor("Physics")
                },
                collider.isTrigger
            ))

            if (collider.shape == "BOX") {
                fun sizeControl(axis: Int, label: String, value: Float) {
                    val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                    row.addView(text(label + "  %.2f".format(value), 8f, MUTED),
                        LinearLayout.LayoutParams(0, dp(25), 1f))
                    row.addView(btn("−", {
                        recordUndo()
                        when (axis) {
                            0 -> collider.size.x = (collider.size.x - 0.1f).coerceAtLeast(0.02f)
                            1 -> collider.size.y = (collider.size.y - 0.1f).coerceAtLeast(0.02f)
                            else -> collider.size.z = (collider.size.z - 0.1f).coerceAtLeast(0.02f)
                        }
                        openEditor("Physics")
                    }))
                    row.addView(btn("+", {
                        recordUndo()
                        when (axis) {
                            0 -> collider.size.x = (collider.size.x + 0.1f).coerceAtMost(1000f)
                            1 -> collider.size.y = (collider.size.y + 0.1f).coerceAtMost(1000f)
                            else -> collider.size.z = (collider.size.z + 0.1f).coerceAtMost(1000f)
                        }
                        openEditor("Physics")
                    }))
                    card.addView(row)
                }
                sizeControl(0, "Ancho X", collider.size.x)
                sizeControl(1, "Alto Y", collider.size.y)
                sizeControl(2, "Fondo Z", collider.size.z)
            } else {
                addPhysicsSlider("Radio · " + collider.name, collider.radius.coerceIn(0.02f, 5f), 5f,
                    { "Radio  %.2f".format(it.coerceAtLeast(0.02f)) }, parent = card) {
                    collider.radius = it.coerceAtLeast(0.02f)
                }
                if (collider.shape == "CAPSULE") {
                    addPhysicsSlider("Altura · " + collider.name, collider.height.coerceIn(0.05f, 10f), 10f,
                        { "Altura  %.2f".format(it.coerceAtLeast(0.05f)) }, parent = card) {
                        collider.height = it.coerceAtLeast(collider.radius * 2f)
                    }
                }
            }

            val offsetLabel = text(
                "Centro local  X %.2f  Y %.2f  Z %.2f".format(
                    collider.center.x, collider.center.y, collider.center.z
                ), 8f, MUTED
            )
            card.addView(offsetLabel)
            val offsetRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            listOf("X", "Y", "Z").forEachIndexed { axis, axisLabel ->
                offsetRow.addView(btn(axisLabel + "−", {
                    recordUndo()
                    when (axis) {
                        0 -> collider.center.x -= 0.05f
                        1 -> collider.center.y -= 0.05f
                        else -> collider.center.z -= 0.05f
                    }
                    openEditor("Physics")
                }))
                offsetRow.addView(btn(axisLabel + "+", {
                    recordUndo()
                    when (axis) {
                        0 -> collider.center.x += 0.05f
                        1 -> collider.center.y += 0.05f
                        else -> collider.center.z += 0.05f
                    }
                    openEditor("Physics")
                }))
            }
            card.addView(offsetRow)
            card.addView(text(
                "Rotación local  X %.0f°  Y %.0f°  Z %.0f°".format(
                    collider.rotationEuler.x, collider.rotationEuler.y, collider.rotationEuler.z
                ), 8f, MUTED
            ))
            val rotationRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            listOf("X", "Y", "Z").forEachIndexed { axis, axisLabel ->
                rotationRow.addView(btn(axisLabel + "−", {
                    recordUndo()
                    when (axis) {
                        0 -> collider.rotationEuler.x -= 15f
                        1 -> collider.rotationEuler.y -= 15f
                        else -> collider.rotationEuler.z -= 15f
                    }
                    openEditor("Physics")
                }))
                rotationRow.addView(btn(axisLabel + "+", {
                    recordUndo()
                    when (axis) {
                        0 -> collider.rotationEuler.x += 15f
                        1 -> collider.rotationEuler.y += 15f
                        else -> collider.rotationEuler.z += 15f
                    }
                    openEditor("Physics")
                }))
            }
            card.addView(rotationRow)
            panel.addView(card)
        }

        panel.addView(text("GENERAR DESDE LA MALLA", 8f, MUTED, true))
        panel.addView(text(
            "Calcula un volumen inicial a partir de los límites de la malla. Después puedes cambiar tamaño, posición y forma sin modificar el modelo.",
            8f, MUTED
        ))
        val generationRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("BOX" to "＋ Caja", "SPHERE" to "＋ Esfera", "CAPSULE" to "＋ Cápsula", "MESH" to "＋ Malla").forEach { (shape, label) ->
            generationRow.addView(btn(label, {
                if (shape == "MESH" && activeBody.bodyType != "STATIC") {
                    toast("La malla exacta solo puede añadirse a un cuerpo estático.")
                    return@btn
                }
                recordUndo()
                val mesh = node.mesh ?: MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
                activeBody.colliders.add(PhysicsWorld.autoFitCollider(
                    mesh, shape, "Collider " + (activeBody.colliders.size + 1)
                ))
                openEditor("Physics")
            }), LinearLayout.LayoutParams(0, dp(32), 1f))
        }
        panel.addView(generationRow)
        panel.addView(btn("＋ Aproximar malla con 6 cajas", {
            val mesh = node.mesh
            if (mesh == null || mesh.positions.size < 3) {
                toast("El objeto seleccionado no contiene una malla válida.")
                return@btn
            }
            val generated = PhysicsWorld.autoFitCompoundBoxes(
                mesh, 6, "Aprox. " + (activeBody.colliders.size + 1)
            )
            if (generated.isEmpty()) {
                toast("No se pudieron generar volúmenes desde esta malla.")
                return@btn
            }
            recordUndo()
            activeBody.colliders.addAll(generated)
            openEditor("Physics")
            toast(generated.size.toString() + " volúmenes aproximados añadidos. Ajusta cada uno en el inspector.")
        }, true))
        panel.addView(text(
            "La aproximación divide la geometría en tramos y crea cajas compuestas editables. Para escenarios estáticos puedes usar Malla exacta; para cuerpos dinámicos utiliza esta aproximación o primitivas. No es una descomposición convexa automática.",
            8f, MUTED
        ))

        val actionRow = LinearLayout(this)
        actionRow.addView(btn(if (simulating) "Ⅱ Pausar física" else "▶ Simular escena", {
            togglePhysics()
        }, true))
        actionRow.addView(btn("Impulso ↑", {
            recordUndo()
            activeBody.bodyType = "DYNAMIC"
            activeBody.isStatic = false
            activeBody.velocity.y += 3f
            if (!simulating) togglePhysics()
        }))
        panel.addView(actionRow)
        panel.addView(btn("Capa de colisión: " + activeBody.collisionLayer, {
            recordUndo()
            activeBody.collisionLayer = if (activeBody.collisionLayer >= (1 shl 7)) 1 else activeBody.collisionLayer shl 1
            openEditor("Physics")
        }))
        panel.addView(btn(
            if (activeBody.collisionMask == -1) "Máscara: todas las capas" else "Máscara: " + activeBody.collisionMask,
            {
                recordUndo()
                activeBody.collisionMask = if (activeBody.collisionMask == -1) 1 else -1
                openEditor("Physics")
            }
        ))
        panel.addView(btn("Detener y reiniciar velocidades", {
            recordUndo()
            activeBody.velocity = Vec3()
            activeBody.angularVelocity = Vec3()
            physicsWorld.resetClock()
            if (simulating) togglePhysics()
            openEditor("Physics")
        }))
        panel.addView(text("UNIONES ENTRE CUERPOS", 8f, MUTED, true))
        panel.addView(text(
            "Las uniones conectan dos cuerpos físicos usando puntos de anclaje locales. Punto fija los anclajes juntos; Distancia conserva una longitud; Resorte aplica fuerza elástica y amortiguación.",
            8f, MUTED
        ))
        val jointRow = LinearLayout(this)
        jointRow.addView(btn("＋ Punto", { choosePhysicsJointPartner(node, "FIXED") }, true))
        jointRow.addView(btn("＋ Distancia", { choosePhysicsJointPartner(node, "DISTANCE") }))
        jointRow.addView(btn("＋ Resorte", { choosePhysicsJointPartner(node, "SPRING") }))
        panel.addView(jointRow)

        val attachedJoints = project.scene.physicsJoints.filter {
            it.bodyAId == node.id || it.bodyBId == node.id
        }
        attachedJoints.forEach { joint ->
            val otherId = if (joint.bodyAId == node.id) joint.bodyBId else joint.bodyAId
            val otherName = project.scene.nodes.firstOrNull { it.id == otherId }?.name ?: "Objeto eliminado"
            val label = when (joint.type) {
                "FIXED" -> "Punto"
                "SPRING" -> "Resorte"
                else -> "Distancia"
            }
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(text(
                label + "  ·  " + otherName + if (joint.type == "SPRING") "  ·  k %.0f".format(joint.stiffness) else "",
                8f, TEXT
            ), LinearLayout.LayoutParams(0, dp(30), 1f))
            row.addView(btn("Quitar", {
                recordUndo()
                project.scene.physicsJoints.removeAll { it.id == joint.id }
                openEditor("Physics")
            }))
            panel.addView(row)
            if (joint.type == "DISTANCE") {
                addPhysicsSlider(
                    "Longitud  %.2f".format(joint.restLength),
                    joint.restLength.coerceIn(0f, 20f),
                    20f,
                    { "Longitud  %.2f".format(it) }
                ) { joint.restLength = it }
            }
            if (joint.type == "SPRING") {
                addPhysicsSlider(
                    "Longitud de reposo  %.2f".format(joint.restLength),
                    joint.restLength.coerceIn(0f, 20f),
                    20f,
                    { "Longitud de reposo  %.2f".format(it) }
                ) { joint.restLength = it }
                addPhysicsSlider(
                    "Rigidez  %.1f".format(joint.stiffness),
                    joint.stiffness.coerceIn(0f, 500f),
                    500f,
                    { "Rigidez  %.1f".format(it) }
                ) { joint.stiffness = it }
                addPhysicsSlider(
                    "Amortiguación  %.1f".format(joint.damping),
                    joint.damping.coerceIn(0f, 100f),
                    100f,
                    { "Amortiguación  %.1f".format(it) }
                ) { joint.damping = it }
            }
        }
        panel.addView(text(
            "El solver usa pasos fijos y constraints de posición/impulso. Los joints de punto y distancia no bloquean todavía la orientación; las bisagras, motores, límites angulares y ragdoll multijoint necesitan un solver angular adicional.",
            8f, MUTED
        ))
    }

    private fun choosePhysicsJointPartner(source: SceneNode, type: String) {
        val candidates = project.scene.nodes.filter {
            it.id != source.id && it.physics != null
        }
        if (candidates.isEmpty()) {
            toast("Añade otro cuerpo físico a la escena antes de crear una unión.")
            return
        }
        val labels = candidates.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Conectar " + source.name)
            .setItems(labels) { _, which ->
                val target = candidates.getOrNull(which) ?: return@setItems
                val dx = target.transform.position.x - source.transform.position.x
                val dy = target.transform.position.y - source.transform.position.y
                val dz = target.transform.position.z - source.transform.position.z
                val length = kotlin.math.sqrt(dx*dx + dy*dy + dz*dz)
                val title = when (type) {
                    "FIXED" -> "Unión de punto"
                    "SPRING" -> "Resorte"
                    else -> "Unión de distancia"
                }
                recordUndo()
                project.scene.physicsJoints.add(
                    PhysicsJoint(
                        id = UUID.randomUUID().toString(),
                        name = title + " · " + source.name + " / " + target.name,
                        type = type,
                        bodyAId = source.id,
                        bodyBId = target.id,
                        restLength = if (type == "FIXED") 0f else length,
                        stiffness = 35f,
                        damping = 4f
                    )
                )
                toast(title + " creada.")
                openEditor("Physics")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun rigPanel() {
        section("Esqueleto y rigging", "Tres flujos según cuánto control necesites")
        val modes = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf("SIMPLE" to "Simple", "INTERMEDIATE" to "Intermedio", "ADVANCED" to "Avanzado").forEach { (mode, label) ->
            modes.addView(btn(label, {
                rigWorkflowMode = mode
                if (mode != "ADVANCED") weightPaintMode = false
                openEditor("Rig")
            }, rigWorkflowMode == mode), LinearLayout.LayoutParams(0, dp(30), 1f))
        }
        panel.addView(modes)

        when (rigWorkflowMode) {
            "SIMPLE" -> {
                panel.addView(text(
                    "Crea una estructura humana con pelvis, columna, cabeza, brazos, antebrazos, muñecas, piernas, rodillas y tobillos.",
                    8f, MUTED
                ))
                panel.addView(btn("Crear esqueleto humano", { createHumanoidRig() }, true))
            }
            "INTERMEDIATE" -> {
                panel.addView(text(
                    "Añade huesos uno a uno. Cada hueso nuevo se conecta al anterior; después puedes calcular influencias por cercanía.",
                    8f, MUTED
                ))
                val actions = LinearLayout(this)
                actions.addView(btn("+ Crear armature", {
                    recordUndo()
                    project.rigs.add(EditorRig("Armature " + (project.rigs.size + 1)))
                    openEditor("Rig")
                }, true))
                actions.addView(btn("+ Hueso conectado", { addBone(); openEditor("Rig") }))
                panel.addView(actions)
            }
            else -> {
                panel.addView(text(
                    "Pinta pesos sobre la malla con un pincel radial. Este pincel manual no es el cálculo térmico de Blender.",
                    8f, MUTED
                ))
                panel.addView(btn(
                    if (weightPaintMode) "● Pincel de pesos activo" else "Activar pincel de pesos",
                    {
                        if (!weightPaintMode) {
                            val targetMesh = selectedNode()
                            if (targetMesh?.mesh == null) {
                                toast("Selecciona una malla en la escena antes de activar el pincel.")
                                return@btn
                            }
                            if (project.rigs.none {
                                it.boundMeshId == targetMesh.id || targetMesh.id in it.boundMeshIds
                            }) {
                                toast("Vincula primero la malla a un armature.")
                                return@btn
                            }
                        }
                        weightPaintMode = !weightPaintMode
                        meshEditMode = false
                        toast(if (weightPaintMode) "Arrastra sobre la malla para pintar pesos." else "Pincel de pesos desactivado.")
                        openEditor("Rig")
                    },
                    weightPaintMode
                ))
            }
        }

        if (project.rigs.isEmpty()) {
            panel.addView(text("Todavía no hay armatures en esta escena.", 8f, MUTED))
            if (rigWorkflowMode != "SIMPLE") {
                panel.addView(btn("Crear armature vacío", {
                    recordUndo()
                    project.rigs.add(EditorRig("Armature " + (project.rigs.size + 1)))
                    openEditor("Rig")
                }))
            }
            return
        }

        project.rigs.forEach { rig ->
            panel.addView(text(rig.name + "  ·  " + rig.bones.size + " huesos", 9f, ACCENT, true))
            rig.bones.forEachIndexed { index, bone ->
                val boneRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                boneRow.addView(text(
                    (index + 1).toString() + ". " + bone.name + "  ·  padre " + bone.parentIndex,
                    8f, TEXT
                ), LinearLayout.LayoutParams(0, dp(30), 1f))
                boneRow.addView(btn("Seleccionar", {
                    val proxy = bone.proxyNodeId?.let { id -> project.scene.nodes.firstOrNull { it.id == id } }
                    if (proxy != null) {
                        selectedId = proxy.id
                        selectedHelperId = null
                        pushSceneToRenderer()
                        openEditor("Rig")
                    }
                }))
                panel.addView(boneRow)
            }

            val boundNames = rig.boundMeshIds.mapNotNull { id ->
                project.scene.nodes.firstOrNull { it.id == id }?.name
            }
            panel.addView(text(
                "Mallas vinculadas: " + boundNames.joinToString().ifBlank { "ninguna" },
                8f, MUTED
            ))

            val bindingRow = LinearLayout(this)
            bindingRow.addView(btn("Vincular malla", {
                val node = selectedNode()
                if (node?.mesh == null) toast("Selecciona una malla primero.")
                else {
                    recordUndo()
                    if (rig.boundMeshId == null) rig.boundMeshId = node.id
                    if (node.id !in rig.boundMeshIds) rig.boundMeshIds.add(node.id)
                    bindRigToMesh(rig, node)
                    openEditor("Rig")
                }
            }))
            bindingRow.addView(btn("Auto-pesos", {
                val node = selectedNode()
                if (node?.mesh == null) toast("Selecciona una malla primero.")
                else if (rig.bones.isEmpty()) toast("Añade huesos al armature.")
                else {
                    recordUndo()
                    if (rig.boundMeshId == null) rig.boundMeshId = node.id
                    if (node.id !in rig.boundMeshIds) rig.boundMeshIds.add(node.id)
                    bindRigToMesh(rig, node)
                    autoWeightMesh(rig, node)
                    pushSceneToRenderer()
                    toast("Pesos por cercanía calculados para " + node.mesh!!.positions.size + " vértices.")
                }
            }, true))
            panel.addView(bindingRow)

            if (rigWorkflowMode == "ADVANCED") {
                val weightMesh = selectedNode()?.mesh
                if (weightMesh != null && rig.bones.isNotEmpty()) {
                    selectedBoneIndex = selectedBoneIndex.coerceIn(0, rig.bones.lastIndex)
                    panel.addView(text(
                        "Influencia · " + rig.bones[selectedBoneIndex].name,
                        8.5f, ACCENT, true
                    ))
                    val boneControls = LinearLayout(this)
                    boneControls.addView(btn("◀", {
                        selectedBoneIndex = (selectedBoneIndex - 1).coerceAtLeast(0)
                        openEditor("Rig")
                    }))
                    boneControls.addView(btn("▶", {
                        selectedBoneIndex = (selectedBoneIndex + 1).coerceAtMost(rig.bones.lastIndex)
                        openEditor("Rig")
                    }))
                    panel.addView(boneControls)
                    val radiusLabel = text("Radio del pincel  " + weightBrushRadiusDp + " px", 8f, MUTED)
                    panel.addView(radiusLabel)
                    panel.addView(SeekBar(this).apply {
                        max = 160
                        progress = (weightBrushRadiusDp - 12).coerceIn(0, 160)
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                                if (!fromUser) return
                                weightBrushRadiusDp = value + 12
                                radiusLabel.text = "Radio del pincel  " + weightBrushRadiusDp + " px"
                            }
                            override fun onStartTrackingTouch(s: SeekBar?) {}
                            override fun onStopTrackingTouch(s: SeekBar?) {}
                        })
                    })
                    val strengthLabel = text("Fuerza del pincel  %.2f".format(weightBrushStrength), 8f, MUTED)
                    panel.addView(strengthLabel)
                    panel.addView(SeekBar(this).apply {
                        max = 100
                        progress = (weightBrushStrength * 100).toInt()
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                                if (!fromUser) return
                                weightBrushStrength = value / 100f
                                strengthLabel.text = "Fuerza del pincel  %.2f".format(weightBrushStrength)
                            }
                            override fun onStartTrackingTouch(s: SeekBar?) {}
                            override fun onStopTrackingTouch(s: SeekBar?) {}
                        })
                    })
                    panel.addView(text("Mantén un dedo sobre el visor y arrastra para pintar. Dos dedos siguen reservados para los gestos de cámara.", 8f, MUTED))
                    if (weightMesh.positions.isNotEmpty()) {
                        val vertexIndex = selectedVertexIndex.coerceIn(0, weightMesh.positions.lastIndex)
                        val current = weightMesh.weights0.getOrNull(vertexIndex)
                        val joints = weightMesh.joints0.getOrNull(vertexIndex)
                        val currentWeight = if (current == null || joints == null) 0f else {
                            val values = floatArrayOf(current.x, current.y, current.z, current.w)
                            joints.indices.filter { joints[it] == selectedBoneIndex }
                                .sumOf { values[it].toDouble() }.toFloat()
                        }
                        val label = text(
                            "Vértice " + (vertexIndex + 1) + " · peso " + "%.2f".format(currentWeight),
                            8f, MUTED
                        )
                        panel.addView(label)
                        panel.addView(SeekBar(this).apply {
                            max = 100
                            progress = (currentWeight * 100).toInt()
                            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                                    if (fromUser) label.text = "Vértice " + (vertexIndex + 1) +
                                        " · peso " + "%.2f".format(value / 100f)
                                }
                                override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                                override fun onStopTrackingTouch(s: SeekBar?) {
                                    setVertexBoneWeight(weightMesh, vertexIndex, selectedBoneIndex,
                                        (s?.progress ?: 0) / 100f)
                                    pushSceneToRenderer()
                                    openEditor("Rig")
                                }
                            })
                        })
                    }
                }
            }
            panel.addView(btn("Limpiar pesos de la malla seleccionada", {
                val node = selectedNode()
                if (node?.mesh == null) toast("Selecciona una malla primero.")
                else {
                    recordUndo()
                    node.mesh!!.joints0.clear()
                    node.mesh!!.weights0.clear()
                    pushSceneToRenderer()
                    toast("Pesos eliminados.")
                }
            }))
        }
        panel.addView(text(
            "Los auto-pesos actuales distribuyen influencia por distancia a los segmentos de hueso. El pincel térmico de Blender, suavizado por calor y simetría todavía requieren una implementación dedicada.",
            8f, MUTED
        ))
    }

    private fun aimCameraAt(camera:CameraData,target:Vec3) {
        val direction=Vec3(
            target.x-camera.transform.position.x,
            target.y-camera.transform.position.y,
            target.z-camera.transform.position.z
        )
        val length=kotlin.math.sqrt(
            direction.x*direction.x+direction.y*direction.y+direction.z*direction.z
        ).coerceAtLeast(0.00001f)
        val forward=Vec3(direction.x/length,direction.y/length,direction.z/length)
        camera.transform.rotationEuler.x=Math.toDegrees(kotlin.math.asin(forward.y.coerceIn(-1f,1f)).toDouble()).toFloat()
        camera.transform.rotationEuler.y=Math.toDegrees(kotlin.math.atan2(-forward.x,-forward.z).toDouble()).toFloat()
    }

    private fun normalizeLightDirection(light:EditorLight) {
        if(light.kind!="DIRECTIONAL") return
        val direction=light.position
        val length=kotlin.math.sqrt(
            direction.x*direction.x+direction.y*direction.y+direction.z*direction.z
        )
        if(length<0.0001f) {
            light.position=Vec3(0f,-1f,0f)
        } else {
            light.position=Vec3(direction.x/length,direction.y/length,direction.z/length)
        }
    }

    private fun cameraPanel() {
        section("Cámaras y luces", "Selecciona un marcador en el visor o configura su objeto aquí")
        val activeCamera = renderer.activeCamera
        panel.addView(btn(
            if (activeCamera == null) "Vista de edición · Libre" else "Salir de vista de cámara",
            {
                renderer.exitCameraView()
                helperOverlayView?.invalidate()
                gizmoView?.invalidate()
                toast("Vista de edición")
                buildPanel()
            },
            activeCamera != null
        ))

        if (project.scene.cameras.isEmpty()) {
            panel.addView(text("No hay cámaras de escena. Añade una si necesitas renderizar desde una cámara.", 8f, MUTED))
        }
        project.scene.cameras.forEachIndexed { index, camera ->
            val selected = renderer.activeCamera === camera || selectedHelperId == ("CAMERA:" + index)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(3), dp(4), dp(4))
                setBackgroundColor(if (selected) 0x443c91b5 else Color.TRANSPARENT)
            }
            val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(text("▣  " + camera.name, 9f, TEXT, true), LinearLayout.LayoutParams(0, dp(27), 1f))
            head.addView(btn(if (renderer.activeCamera === camera) "Activa" else "Ver", {
                selectedHelperId = "CAMERA:" + index
                selectedId = null
                renderer.useCamera(camera)
                renderer.setCameraSettings(camera.fieldOfView, camera.nearClip, camera.farClip)
                updateViewportBadge()
                helperOverlayView?.invalidate()
                gizmoView?.invalidate()
                buildSceneTree()
                buildPanel()
            }, renderer.activeCamera === camera))
            head.addView(btn("Foco", {
                selectedHelperId = "CAMERA:" + index
                selectedId = null
                focusSelectedObject()
                buildPanel()
            }))
            card.addView(head)
            val fovLabel = text("Campo visual  %.0f°".format(camera.fieldOfView), 8f, MUTED)
            card.addView(fovLabel)
            card.addView(SeekBar(this).apply {
                max = 100
                progress = (((camera.fieldOfView - 20f) / 100f) * 100f).toInt().coerceIn(0, 100)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        camera.fieldOfView = 20f + value.toFloat()
                        fovLabel.text = "Campo visual  %.0f°".format(camera.fieldOfView)
                        if (renderer.activeCamera === camera) renderer.setCameraSettings(
                            camera.fieldOfView, camera.nearClip, camera.farClip
                        )
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
                })
            })
            card.addView(btn("Apuntar al objeto seleccionado", {
                val target = selectedNode()
                if (target == null) toast("Selecciona una malla antes.")
                else {
                    recordUndo()
                    aimCameraAt(camera, worldTransform(target).position)
                    selectedHelperId = "CAMERA:" + index
                    renderer.useCamera(camera)
                    pushSceneToRenderer()
                }
            }))
            panel.addView(card)
        }
        panel.addView(btn("+ Añadir cámara", {
            recordUndo()
            project.scene.cameras.add(CameraData("Camera " + (project.scene.cameras.size + 1)))
            selectedHelperId = "CAMERA:" + project.scene.cameras.lastIndex
            selectedId = null
            pushSceneToRenderer()
            buildSceneTree()
            openEditor("Camera")
        }, true))

        panel.addView(text("LUCES DE ESCENA", 8f, MUTED, true))
        if (project.lights.isEmpty()) {
            panel.addView(text(
                "Esta escena no tiene luces colocadas. El modo Render no añadirá luces de escena automáticamente. El modo Material puede usar iluminación de estudio de previsualización.",
                8f, MUTED
            ))
        }
        project.lights.forEachIndexed { index, light ->
            val selected = selectedHelperId == ("LIGHT:" + index)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(3), dp(4), dp(4))
                setBackgroundColor(if (selected) 0x443c91b5 else Color.TRANSPARENT)
            }
            val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(text("✦  " + light.name, 9f, TEXT, true), LinearLayout.LayoutParams(0, dp(27), 1f))
            head.addView(btn(if (selected) "Seleccionada" else "Seleccionar", {
                selectHelper("LIGHT:" + index)
                helperOverlayView?.invalidate()
            }, selected))
            card.addView(head)
            card.addView(btn(
                if (light.kind == "DIRECTIONAL") "Tipo: Direccional" else "Tipo: Puntual",
                {
                    recordUndo()
                    if (light.kind == "DIRECTIONAL") {
                        light.kind = "POINT"
                        light.position = Vec3(2f, 3f, 2f)
                    } else {
                        light.kind = "DIRECTIONAL"
                        light.position = Vec3(-2f, -3f, -2f)
                        normalizeLightDirection(light)
                    }
                    pushSceneToRenderer()
                    helperOverlayView?.invalidate()
                    openEditor("Camera")
                }
            ))
            val intensityLabel = text("Intensidad  %.1f".format(light.intensity), 8f, MUTED)
            card.addView(intensityLabel)
            card.addView(SeekBar(this).apply {
                max = 100
                progress = (light.intensity.coerceIn(0f, 10f) * 10).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        light.intensity = value / 10f
                        intensityLabel.text = "Intensidad  %.1f".format(light.intensity)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { pushSceneToRenderer() }
                })
            })
            val colors = LinearLayout(this)
            listOf(
                "Blanca" to Vec3(1f, 1f, 1f),
                "Cálida" to Vec3(1f, 0.75f, 0.5f),
                "Fría" to Vec3(0.5f, 0.7f, 1f)
            ).forEach { (label, color) ->
                colors.addView(btn(label, {
                    recordUndo()
                    light.color = color.copy()
                    pushSceneToRenderer()
                }))
            }
            card.addView(colors)
            card.addView(text("Mover la luz", 8f, MUTED))
            val moveRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            listOf("X−", "X+", "Y−", "Y+", "Z−", "Z+").forEachIndexed { axis, label ->
                moveRow.addView(btn(label, {
                    recordUndo()
                    val amount = if (axis % 2 == 0) -0.25f else 0.25f
                    when (axis / 2) {
                        0 -> light.position.x += amount
                        1 -> light.position.y += amount
                        else -> light.position.z += amount
                    }
                    normalizeLightDirection(light)
                    pushSceneToRenderer()
                    helperOverlayView?.invalidate()
                    gizmoView?.invalidate()
                }))
            }
            card.addView(moveRow)
            panel.addView(card)
        }
        panel.addView(btn("+ Luz puntual", {
            recordUndo()
            project.lights.add(EditorLight("Point Light " + (project.lights.size + 1)))
            selectedHelperId = "LIGHT:" + project.lights.lastIndex
            selectedId = null
            pushSceneToRenderer()
            buildSceneTree()
            openEditor("Camera")
        }, true))
        panel.addView(btn("+ Luz direccional", {
            recordUndo()
            project.lights.add(EditorLight(name = "Sun", kind = "DIRECTIONAL", position = Vec3(0f, -1f, 0f)))
            selectedHelperId = "LIGHT:" + project.lights.lastIndex
            selectedId = null
            pushSceneToRenderer()
            buildSceneTree()
            openEditor("Camera")
        }))
        panel.addView(text(
            "Las cámaras y luces son objetos de escena seleccionables y movibles con el gizmo. Las sombras proyectadas todavía necesitan mapas de sombras reales en el renderer.",
            8f, MUTED
        ))
    }

    private fun effectsPanel() {
        section("Render y efectos", "Parámetros del shader y calidad de previsualización")
        val effects = project.effects

        fun toggle(title: String, getter: () -> Boolean, setter: (Boolean) -> Unit) {
            val active = getter()
            panel.addView(btn(
                title + if (active) "  ·  Activado" else "  ·  Desactivado",
                {
                    recordUndo()
                    setter(!getter())
                    pushSceneToRenderer()
                    buildPanel()
                },
                active
            ))
        }
        toggle("Niebla", { effects.fog }) { effects.fog = it }
        if (effects.fog) {
            val densityLabel = text("Densidad de niebla  %.3f".format(effects.fogDensity), 8f, MUTED)
            panel.addView(densityLabel)
            panel.addView(SeekBar(this).apply {
                max = 100
                progress = (effects.fogDensity.coerceIn(0f, 0.25f) / 0.25f * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        effects.fogDensity = value / 400f
                        densityLabel.text = "Densidad de niebla  %.3f".format(effects.fogDensity)
                        pushSceneToRenderer()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
                })
            })
            panel.addView(text("Color de niebla", 8f, MUTED))
            val fogColors = listOf(
                0xff777777.toInt(),
                0xffb7c3d0.toInt(),
                0xffd1b69a.toInt(),
                0xff475568.toInt()
            )
            val swatches = LinearLayout(this)
            fogColors.forEach { color ->
                val selected = Color.rgb(
                    (effects.fogColor.x * 255f).toInt().coerceIn(0,255),
                    (effects.fogColor.y * 255f).toInt().coerceIn(0,255),
                    (effects.fogColor.z * 255f).toInt().coerceIn(0,255)
                ) == color
                swatches.addView(btn("●", {
                    recordUndo()
                    effects.fogColor = Vec3(
                        Color.red(color) / 255f,
                        Color.green(color) / 255f,
                        Color.blue(color) / 255f
                    )
                    pushSceneToRenderer()
                    buildPanel()
                }, selected).apply { setTextColor(color) }, LinearLayout.LayoutParams(0, dp(30), 1f))
            }
            panel.addView(swatches)
        }

        toggle("Viñeta", { effects.vignette }) { effects.vignette = it }
        if (effects.vignette) {
            val strengthLabel = text("Intensidad de viñeta  %.2f".format(effects.vignetteStrength), 8f, MUTED)
            panel.addView(strengthLabel)
            panel.addView(SeekBar(this).apply {
                max = 100
                progress = (effects.vignetteStrength.coerceIn(0f, 1f) * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        effects.vignetteStrength = value / 100f
                        strengthLabel.text = "Intensidad de viñeta  %.2f".format(effects.vignetteStrength)
                        pushSceneToRenderer()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
                })
            })
        }
        panel.addView(text("CORRECCIÓN DE COLOR", 8f, MUTED, true))
        fun colorGradeSlider(
            label: String,
            value: Float,
            minimum: Float,
            maximum: Float,
            setter: (Float) -> Unit
        ) {
            val valueLabel = text(label + "  %.2f".format(value), 8f, MUTED)
            panel.addView(valueLabel)
            panel.addView(SeekBar(this).apply {
                max = 100
                progress = (((value - minimum) / (maximum - minimum)) * 100f).toInt().coerceIn(0, 100)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val normalized = progress / 100f
                        val updated = minimum + (maximum - minimum) * normalized
                        setter(updated)
                        valueLabel.text = label + "  %.2f".format(updated)
                        pushSceneToRenderer()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { recordUndo() }
                    override fun onStopTrackingTouch(s: SeekBar?) { saveAutosave() }
                })
            })
        }
        colorGradeSlider("Exposición (EV)", effects.exposure, -4f, 4f) {
            effects.exposure = it
        }
        colorGradeSlider("Saturación", effects.saturation, 0f, 2f) {
            effects.saturation = it
        }
        colorGradeSlider("Contraste", effects.contrast, 0.5f, 1.5f) {
            effects.contrast = it
        }

        toggle("Wireframe", { effects.wireframe }) { effects.wireframe = it }
        toggle("Contorno de selección", { effects.outlines }) { effects.outlines = it }

        panel.addView(text("CALIDAD DE PREVISUALIZACIÓN", 8f, MUTED, true))
        panel.addView(text(
            "Reduce o aumenta el presupuesto de luces utilizadas por el shader. No modifica el tamaño de las sombras ni activa efectos no disponibles.",
            8f, MUTED
        ))
        listOf("LOW", "MEDIUM", "HIGH").forEach { quality ->
            panel.addView(btn(
                when (quality) {
                    "LOW" -> "Baja · 1 luz"
                    "HIGH" -> "Alta · 4 luces"
                    else -> "Media · 2 luces"
                },
                {
                    recordUndo()
                    effects.quality = quality
                    pushSceneToRenderer()
                    buildPanel()
                },
                effects.quality == quality
            ))
        }

        panel.addView(text("EFECTOS QUE NECESITAN OTRO SUBSISTEMA", 8f, MUTED, true))
        val unavailable = listOf(
            "Sombras proyectadas y cascadas",
            "Oclusión ambiental en pantalla (SSAO)",
            "Bloom HDR",
            "Sky HDRI e imagen de fondo",
            "Cielo animado y nubes volumétricas",
            "Lluvia, niebla volumétrica y partículas GPU"
        )
        unavailable.forEach { label ->
            val item = btn(label + "  ·  En desarrollo", {}, false)
            item.isEnabled = false
            panel.addView(item)
        }
        panel.addView(text(
            "Niebla y viñeta usan el shader de escena y están disponibles en modo Render. Sombras, SSAO, bloom, skyboxes HDRI, volúmenes y partículas requieren pases adicionales, buffers o sistemas de simulación que aún no forman parte del renderer móvil.",
            8f, MUTED
        ))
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
        val sketch = SketchCanvasView(this, layer) { recordUndo() }.apply { setBackgroundColor(0xff555555.toInt()) }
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
            setText(project.shaderSource); textSize=12f; typeface=android.graphics.Typeface.MONOSPACE
            setTextColor(0xffd7e7f7.toInt()); setBackgroundColor(0xff30343b.toInt())
            minLines=8; maxLines=24; isVerticalScrollBarEnabled=true
            gravity=Gravity.TOP or Gravity.START
            setPadding(dp(12),dp(10),dp(12),dp(10))
        }
        panel.addView(editor,LinearLayout.LayoutParams(-1,dp(200)))
        val previewTimeButton = btn(
            if (shaderPreviewPlaying) "Pausar tiempo de shader" else "Previsualizar tiempo de shader",
            {
                toggleShaderPreviewTime()
                shaderPreviewButton?.apply {
                    text = if (shaderPreviewPlaying)
                        "Pausar tiempo de shader" else "Previsualizar tiempo de shader"
                    isSelected = shaderPreviewPlaying
                }
            },
            shaderPreviewPlaying
        )
        shaderPreviewButton = previewTimeButton
        panel.addView(previewTimeButton)
        panel.addView(text(
            "GSL incluye uTime, uViewport, vTexCoord, vWorldPosition y vNormal. Activa la vista previa para animar materiales sin reproducir la línea de tiempo.",
            9f, MUTED
        ))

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
                requestViewportRender()
                runOnUiThread {
                    if (error==null) toast("Shader compilado y aplicado.")
                    else toast("Error GLSL: " + error)
                }
            }
        },true))
        actions.addView(btn("Ejemplo Toon", {
            val example = if (project.shaderMode == "GSL") ShaderLibrary.EXAMPLE_TOON_GSL else ShaderLibrary.EXAMPLE_TOON
            recordUndo(); editor.setText(example); project.shaderSource=example
        }))
        actions.addView(btn("Ejemplo animado", {
            val example = if (project.shaderMode == "GSL")
                ShaderLibrary.EXAMPLE_PULSE_GSL else ShaderLibrary.EXAMPLE_PULSE_GLSL
            recordUndo()
            editor.setText(example)
            project.shaderSource = example
        }))
        actions.addView(btn("Restaurar", {
            val defaultSource = if (project.shaderMode == "GSL") ShaderLibrary.DEFAULT_GSL else ShaderLibrary.DEFAULT_FRAGMENT
            recordUndo(); editor.setText(defaultSource); project.shaderSource=defaultSource
            val glsl = if (project.shaderMode == "GSL") GslCompiler.compile(defaultSource) else defaultSource
            glView.queueEvent {
                renderer.applyFragmentShader(glsl)
                requestViewportRender()
            }
        }))
        panel.addView(actions)
        panel.addView(text(if (project.shaderMode == "GSL")
            "GSL: shader Nombre { output = uColor; }. Salida compatible con expresiones y funciones seguras; se traduce automáticamente a GLSL."
            else "GLSL ES 1.00: usa uniform vec4 uColor y gl_FragColor.",10f,MUTED))
    }

    private fun exportPanel() {
        section("Exportar", "Primero elige qué necesitas sacar del proyecto")
        panel.addView(btn("Guardar proyecto nativo  ·  .gme", { saveGme() }, true))
        panel.addView(btn("Capturar viewport  ·  PNG", { createImageDocument() }))
        panel.addView(btn("Exportar escena completa  ·  GLB", {
            exportCompleteScene("glb")
        }, true))
        panel.addView(btn("Exportar modelo seleccionado  ·  GLB", {
            if (selectedNode() == null) toast("Selecciona primero una malla.")
            else exportDocument("glb")
        }))

        panel.addView(btn(
            if (exportAdvanced) "▾ Ocultar formatos avanzados" else "▸ Formatos avanzados",
            {
                exportAdvanced = !exportAdvanced
                openEditor("Export")
            },
            exportAdvanced
        ))
        if (exportAdvanced) {
            panel.addView(text("MODELOS Y TEXTURAS", 8f, MUTED, true))
            panel.addView(btn("Modelo seleccionado  ·  OBJ + MTL + imágenes", {
                openSelectedObjFolder()
            }))
            panel.addView(btn("Escena completa  ·  OBJ + MTL + imágenes", {
                openSceneObjFolder()
            }))
            panel.addView(btn("Escena completa  ·  glTF", {
                exportCompleteScene("gltf")
            }))
            panel.addView(btn("Modelo seleccionado  ·  glTF", {
                if (selectedNode() == null) toast("Selecciona primero una malla.")
                else exportDocument("gltf")
            }))
            panel.addView(text("GEOMETRÍA SIN TEXTURAS", 8f, MUTED, true))
            panel.addView(btn("Modelo seleccionado  ·  STL", {
                if (selectedNode() == null) toast("Selecciona primero una malla.")
                else exportDocument("stl")
            }))
            panel.addView(btn("Modelo seleccionado  ·  PLY", {
                if (selectedNode() == null) toast("Selecciona primero una malla.")
                else exportDocument("ply")
            }))
            panel.addView(text(
                "STL y PLY no guardan los mapas PBR. Para conservar texturas usa GLB o el paquete OBJ + MTL + imágenes.",
                8f, MUTED
            ))
        }
        val video = btn("Exportación de vídeo MP4  ·  Próximamente", {}, false)
        video.isEnabled = false
        panel.addView(video)
        panel.addView(text(
            "La captura PNG y la exportación de modelos están disponibles. La codificación MP4 y la edición de secuencias de vídeo todavía no están implementadas.",
            8f, MUTED
        ))
    }

    private fun addObject(name: String, kind: String, position: Vec3, select: Boolean) {
        recordUndo()
        val id=UUID.randomUUID().toString()
        project.scene.nodes.add(SceneNode(id,name,Transform(position=position),mesh=MeshFactory.create(kind)))
        project.primitiveKinds[id]=kind
        if (select) {
            selectedId=id
            selectedHelperId=null
        }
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
        if(project.primitiveKinds[node.id]=="BONE_PROXY") {
            toast("Duplica la malla o el armature completo; un hueso individual no se clona como geometría.")
            return
        }
        val hasRig=project.rigs.any { it.boundMeshId==node.id || node.id in it.boundMeshIds }
        if(hasRig) {
            toast("La duplicación de una malla con armature se reserva hasta poder clonar también su esqueleto.")
            return
        }
        recordUndo()
        val id=UUID.randomUUID().toString()
        val oldMesh=node.mesh
        val copiedMesh=oldMesh?.copy(
            positions=oldMesh.positions.map { it.copy() }.toMutableList(),
            triangleIndices=oldMesh.triangleIndices.toMutableList(),
            normals=oldMesh.normals.map { it.copy() }.toMutableList(),
            texCoords0=oldMesh.texCoords0.map { it.copy() }.toMutableList(),
            tangents0=oldMesh.tangents0.map { it.copy() }.toMutableList(),
            joints0=oldMesh.joints0.map { it.copyOf() }.toMutableList(),
            weights0=oldMesh.weights0.map { it.copy() }.toMutableList()
        )
        val copy=node.copy(
            id=id,name=node.name+" Copy",
            transform=Transform(node.transform.position.copy(x=node.transform.position.x+0.8f),
                node.transform.rotationEuler.copy(),node.transform.scale.copy()),
            mesh=copiedMesh,
            material=node.material.copy(
                baseColor=node.material.baseColor.copy(),
                emissiveColor=node.material.emissiveColor.copy()
            ),
            physics=node.physics?.copy(velocity=node.physics!!.velocity.copy())
        )
        project.scene.nodes.add(copy)
        project.primitiveKinds[id]=project.primitiveKinds[node.id] ?: "MESH"
        project.textureUris[node.id]?.let { project.textureUris[id]=it }
        selectedId=id
    }
    private fun deleteSelected() {
        val node = selectedNode()
        if (node != null) {
            deleteSceneNode(node)
            pushSceneToRenderer()
            openEditor("Scene")
            return
        }
        selectedHelperId?.let { deleteHelper(it) }
    }

    private fun removeBoneFromRigs(nodeId:String) {
        project.rigs.forEach rigLoop@ { rig ->
            val removedIndex=rig.bones.indexOfFirst { it.proxyNodeId==nodeId }
            if(removedIndex<0) return@rigLoop
            val removed=rig.bones[removedIndex]
            val fallbackOld=removed.parentIndex.takeIf { it in rig.bones.indices && it!=removedIndex }
                ?: rig.bones.indices.firstOrNull { it!=removedIndex && rig.bones[it].parentIndex<0 }
            val fallbackNew=fallbackOld?.let { if(it>removedIndex) it-1 else it }
            val meshIds=(rig.boundMeshIds+listOfNotNull(rig.boundMeshId)).toSet()
            project.scene.nodes.filter { it.id in meshIds && it.mesh!=null }.forEach meshLoop@ { meshNode ->
                val mesh=meshNode.mesh ?: return@meshLoop
                if(mesh.joints0.size!=mesh.positions.size || mesh.weights0.size!=mesh.positions.size) return@meshLoop
                for(vertexIndex in mesh.positions.indices) {
                    val oldJoints=mesh.joints0[vertexIndex]
                    val oldWeights=mesh.weights0[vertexIndex]
                    val sourceWeights=floatArrayOf(oldWeights.x,oldWeights.y,oldWeights.z,oldWeights.w)
                    val merged=linkedMapOf<Int,Float>()
                    for(slot in 0..3) {
                        val weight=sourceWeights[slot]
                        if(weight<=0f) continue
                        val oldJoint=oldJoints.getOrElse(slot) { -1 }
                        val target=when {
                            oldJoint==removedIndex -> fallbackNew
                            oldJoint>removedIndex -> oldJoint-1
                            else -> oldJoint
                        } ?: continue
                        if(target !in 0 until (rig.bones.size-1)) continue
                        merged[target]=(merged[target] ?: 0f)+weight
                    }
                    val strongest=merged.entries.sortedByDescending { it.value }.take(4)
                    val total=strongest.sumOf { it.value.toDouble() }.toFloat()
                    val joints=IntArray(4)
                    val weights=FloatArray(4)
                    if(total>0f) strongest.forEachIndexed { slot,entry ->
                        joints[slot]=entry.key
                        weights[slot]=entry.value/total
                    }
                    mesh.joints0[vertexIndex]=joints
                    mesh.weights0[vertexIndex]=Vec4(weights[0],weights[1],weights[2],weights[3])
                }
            }
            rig.bones.removeAt(removedIndex)
            rig.bones.forEach { bone ->
                bone.parentIndex=when {
                    bone.parentIndex==removedIndex -> -1
                    bone.parentIndex>removedIndex -> bone.parentIndex-1
                    else -> bone.parentIndex
                }
            }
        }
    }

    private fun deleteSceneNode(node:SceneNode) {
        recordUndo()
        if(project.primitiveKinds[node.id]=="BONE_PROXY") removeBoneFromRigs(node.id)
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
    private fun applyWeightBrushAt(x: Float, y: Float, width: Float, height: Float) {
        val node = selectedNode() ?: return
        val mesh = node.mesh ?: return
        val rig = project.rigs.firstOrNull {
            it.boundMeshId == node.id || node.id in it.boundMeshIds
        } ?: return
        if (selectedBoneIndex !in rig.bones.indices) return
        val hits = renderer.pickVerticesWithinRadius(
            x, y, width, height, dp(weightBrushRadiusDp).toFloat()
        )
        if (hits.isEmpty()) return
        hits.forEach { (vertexIndex, falloff) ->
            val targetWeight = (weightBrushStrength * falloff).coerceIn(0f, 1f)
            setVertexBoneWeight(mesh, vertexIndex, selectedBoneIndex, targetWeight)
            selectedVertexIndex = vertexIndex
        }
        pushSceneToRenderer()
        gizmoView?.invalidate()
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

    private fun createRigBone(
        rig: EditorRig,
        name: String,
        localHead: Vec3,
        localTail: Vec3,
        parentIndex: Int
    ): RigBone {
        val parent = rig.bones.getOrNull(parentIndex)
        val bone = RigBone(
            name = name,
            parentIndex = parent?.let { parentIndex } ?: -1,
            head = Vec3(),
            tail = localTail.copy(),
            restTransform = Transform(position = localHead.copy())
        )
        val id = UUID.randomUUID().toString()
        val proxy = SceneNode(
            id,
            rig.name + " / " + name,
            bone.restTransform.copy(
                position = bone.restTransform.position.copy(),
                rotationEuler = bone.restTransform.rotationEuler.copy(),
                scale = bone.restTransform.scale.copy()
            ),
            boneSegmentMesh(bone.tail),
            MaterialData("Bone", Vec3(0.96f, 0.58f, 0.25f)),
            parentId = parent?.proxyNodeId
        )
        bone.proxyNodeId = id
        rig.bones.add(bone)
        project.scene.nodes.add(proxy)
        project.primitiveKinds[id] = "BONE_PROXY"
        return bone
    }

    private fun createHumanoidRig() {
        recordUndo()
        val rig = EditorRig("Humanoide " + (project.rigs.size + 1))
        project.rigs.add(rig)

        val pelvis = createRigBone(rig, "Pelvis", Vec3(0f, 0.78f, 0f), Vec3(0f, 0.20f, 0f), -1)
        val spineLow = createRigBone(rig, "Columna", Vec3(0f, 0.20f, 0f), Vec3(0f, 0.28f, 0f), 0)
        val chest = createRigBone(rig, "Torso", Vec3(0f, 0.28f, 0f), Vec3(0f, 0.30f, 0f), 1)
        val neck = createRigBone(rig, "Cuello", Vec3(0f, 0.30f, 0f), Vec3(0f, 0.16f, 0f), 2)
        createRigBone(rig, "Cabeza", Vec3(0f, 0.16f, 0f), Vec3(0f, 0.28f, 0f), 3)

        val leftShoulder = createRigBone(rig, "Brazo superior izq.", Vec3(-0.04f, 0.25f, 0f), Vec3(-0.29f, -0.03f, 0f), 2)
        createRigBone(rig, "Antebrazo izq.", leftShoulder.tail.copy(), Vec3(-0.25f, -0.03f, 0f), rig.bones.lastIndex)
        createRigBone(rig, "Muñeca izq.", Vec3(-0.25f, -0.03f, 0f), Vec3(-0.10f, -0.02f, 0f), rig.bones.lastIndex)

        val rightShoulder = createRigBone(rig, "Brazo superior der.", Vec3(0.04f, 0.25f, 0f), Vec3(0.29f, -0.03f, 0f), 2)
        createRigBone(rig, "Antebrazo der.", rightShoulder.tail.copy(), Vec3(0.25f, -0.03f, 0f), rig.bones.lastIndex)
        createRigBone(rig, "Muñeca der.", Vec3(0.25f, -0.03f, 0f), Vec3(0.10f, -0.02f, 0f), rig.bones.lastIndex)

        val leftThigh = createRigBone(rig, "Muslo izq.", Vec3(-0.10f, -0.02f, 0f), Vec3(0f, -0.38f, 0f), 0)
        val leftKnee = createRigBone(rig, "Rodilla izq.", leftThigh.tail.copy(), Vec3(0f, -0.035f, 0f), rig.bones.lastIndex)
        val leftLowerLeg = createRigBone(rig, "Pierna inferior izq.", leftKnee.tail.copy(), Vec3(0f, -0.325f, 0f), rig.bones.lastIndex)
        createRigBone(rig, "Tobillo izq.", leftLowerLeg.tail.copy(), Vec3(0.08f, -0.04f, 0.10f), rig.bones.lastIndex)

        val rightThigh = createRigBone(rig, "Muslo der.", Vec3(0.10f, -0.02f, 0f), Vec3(0f, -0.38f, 0f), 0)
        val rightKnee = createRigBone(rig, "Rodilla der.", rightThigh.tail.copy(), Vec3(0f, -0.035f, 0f), rig.bones.lastIndex)
        val rightLowerLeg = createRigBone(rig, "Pierna inferior der.", rightKnee.tail.copy(), Vec3(0f, -0.325f, 0f), rig.bones.lastIndex)
        createRigBone(rig, "Tobillo der.", rightLowerLeg.tail.copy(), Vec3(-0.08f, -0.04f, 0.10f), rig.bones.lastIndex)

        selectedId = pelvis.proxyNodeId
        selectedHelperId = null
        pushSceneToRenderer()
        toast("Esqueleto humano básico creado. Vincula una malla y calcula sus pesos.")
        openEditor("Rig")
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
        track.keys.sortBy { it.time }
        updateTimelineUi()
        if (::timelineDock.isInitialized) {
            timelineDock.visibility = View.VISIBLE
            buildTimelineDock()
            updateDockButtons()
        }
        toast("Keyframe añadido")
    }
    private fun updateTimelineUi() {
        if (::timelineLabel.isInitialized) timelineLabel.text = "Tiempo %.2f s / %.1f s".format(currentTime, activeClip().duration)
        if (::timelineSeek.isInitialized) timelineSeek.progress =
            ((currentTime / activeClip().duration.coerceAtLeast(0.01f)) * 1000).toInt().coerceIn(0, 1000)
        if (::timelineDock.isInitialized) timelineDock.invalidate()
    }
    private fun updateTransportButtons() {
        if (::transportPlayButton.isInitialized) {
            transportPlayButton.text = if (playing) "Ⅱ" else "▶"
            transportPlayButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (playing) ACCENT else SURFACE_2
            ))
            transportPlayButton.setTextColor(if (playing) 0xff292929.toInt() else TEXT)
        }
        if (::transportPhysicsButton.isInitialized) {
            transportPhysicsButton.text = if (simulating) "■ Física" else "Simular"
            transportPhysicsButton.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                if (simulating) ACCENT else SURFACE_2
            ))
            transportPhysicsButton.setTextColor(if (simulating) 0xff292929.toInt() else TEXT)
        }
    }

    private fun togglePlayback() {
        playing = !playing
        updateLoop()
        updateTransportButtons()
        if (::timelineDock.isInitialized) {
            timelineDock.visibility = View.VISIBLE
            updateDockButtons()
        }
    }
    private fun toggleShaderPreviewTime() {
        shaderPreviewPlaying = !shaderPreviewPlaying
        updateLoop()
        requestViewportRender()
    }

    private fun togglePhysics() {
        if (!simulating) {
            physicsWorld.gravity = project.physicsGravity.copy()
            physicsWorld.solverIterations = project.physicsSolverIterations.coerceIn(1, 20)
            physicsWorld.resetClock()
        }
        simulating = !simulating
        updateLoop()
        updateTransportButtons()
        if (activeTab == "Physics") openEditor("Physics")
    }
    private fun updateLoop() {
        if (playing || simulating || shaderPreviewPlaying) {
            lastFrame = 0L
            handler.removeCallbacks(frameLoop)
            handler.post(frameLoop)
        } else {
            handler.removeCallbacks(frameLoop)
        }
    }
    private fun stopTasks() {
        playing = false
        simulating = false
        shaderPreviewPlaying = false
        shaderPreviewButton?.apply {
            text = "Previsualizar tiempo de shader"
            isSelected = false
        }
        handler.removeCallbacks(frameLoop)
        physicsWorld.resetClock()
        updateTransportButtons()
    }

    private fun worldTransform(node: SceneNode, visited: MutableSet<String> = mutableSetOf()): Transform {
        if (!visited.add(node.id)) return node.transform
        val parent = project.scene.nodes.firstOrNull { it.id == node.parentId } ?: return node.transform
        val parentWorld = worldTransform(parent, visited)
        val local = node.transform

        val parentMatrix=transformMatrix(parentWorld)
        val worldPosition=FloatArray(4)
        Matrix.multiplyMV(worldPosition,0,parentMatrix,0,
            floatArrayOf(local.position.x,local.position.y,local.position.z,1f),0)

        val parentRotation=rotationMatrix(parentWorld.rotationEuler)
        val localRotation=rotationMatrix(local.rotationEuler)
        val combinedRotation=FloatArray(16)
        Matrix.multiplyMM(combinedRotation,0,parentRotation,0,localRotation,0)
        return Transform(
            Vec3(worldPosition[0],worldPosition[1],worldPosition[2]),
            eulerFromRotationMatrix(combinedRotation),
            Vec3(parentWorld.scale.x*local.scale.x,parentWorld.scale.y*local.scale.y,parentWorld.scale.z*local.scale.z)
        )
    }

    private fun decomposeTransform(matrix:FloatArray):Transform {
        val determinant =
            matrix[0]*(matrix[5]*matrix[10]-matrix[9]*matrix[6])-
            matrix[4]*(matrix[1]*matrix[10]-matrix[9]*matrix[2])+
            matrix[8]*(matrix[1]*matrix[6]-matrix[5]*matrix[2])
        var sx=kotlin.math.sqrt(matrix[0]*matrix[0]+matrix[1]*matrix[1]+matrix[2]*matrix[2]).coerceAtLeast(0.000001f)
        val sy=kotlin.math.sqrt(matrix[4]*matrix[4]+matrix[5]*matrix[5]+matrix[6]*matrix[6]).coerceAtLeast(0.000001f)
        val sz=kotlin.math.sqrt(matrix[8]*matrix[8]+matrix[9]*matrix[9]+matrix[10]*matrix[10]).coerceAtLeast(0.000001f)
        if(determinant<0f) sx=-sx
        val rotation=FloatArray(16)
        Matrix.setIdentityM(rotation,0)
        rotation[0]=matrix[0]/sx; rotation[1]=matrix[1]/sx; rotation[2]=matrix[2]/sx
        rotation[4]=matrix[4]/sy; rotation[5]=matrix[5]/sy; rotation[6]=matrix[6]/sy
        rotation[8]=matrix[8]/sz; rotation[9]=matrix[9]/sz; rotation[10]=matrix[10]/sz
        return Transform(
            Vec3(matrix[12],matrix[13],matrix[14]),
            eulerFromRotationMatrix(rotation),
            Vec3(sx,sy,sz)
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
        val meshWorld=transformMatrix(meshTransform)
        val boneMatrices = rig.bones.map { bone ->
            val boneNode = project.scene.nodes.firstOrNull { it.id == bone.proxyNodeId }
            val current = boneNode?.let { worldTransform(it) } ?: bone.restTransform
            val boneWorld = transformMatrix(current)
            val inverseBind = bone.inverseBindMatrix ?: FloatArray(16).also { Matrix.setIdentityM(it,0) }
            val worldBind = FloatArray(16)
            val meshRelative = FloatArray(16)
            val meshSpace = FloatArray(16)
            // glTF skinning: inverse(meshWorld) * jointWorld * inverseBind * meshWorld.
            Matrix.multiplyMM(worldBind,0,boneWorld,0,inverseBind,0)
            Matrix.multiplyMM(meshRelative,0,worldBind,0,meshWorld,0)
            Matrix.multiplyMM(meshSpace,0,inverseMesh,0,meshRelative,0)
            meshSpace
        }
        val boneNormalMatrices=boneMatrices.map { matrix ->
            val inverse=FloatArray(16)
            val normal=FloatArray(16)
            if(Matrix.invertM(inverse,0,matrix,0)) Matrix.transposeM(normal,0,inverse,0)
            else Matrix.setIdentityM(normal,0)
            normal
        }
        fun weightedDirection(vertexIndex:Int,direction:Vec3,useNormalMatrix:Boolean):Vec3 {
            val joints=mesh.joints0.getOrNull(vertexIndex) ?: return direction.copy()
            val weights=mesh.weights0.getOrNull(vertexIndex) ?: return direction.copy()
            val weightValues=floatArrayOf(weights.x,weights.y,weights.z,weights.w)
            val source=floatArrayOf(direction.x,direction.y,direction.z,0f)
            val result=FloatArray(4)
            var total=0f
            for(influence in 0..3) {
                val weight=weightValues[influence]
                val matrix=(if(useNormalMatrix) boneNormalMatrices else boneMatrices)
                    .getOrNull(joints.getOrElse(influence){-1})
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
            mesh.normals.getOrNull(vertexIndex)?.let { normals.add(weightedDirection(vertexIndex,it,true)) }
            mesh.tangents0.getOrNull(vertexIndex)?.let { tangent ->
                val direction=weightedDirection(vertexIndex,Vec3(tangent.x,tangent.y,tangent.z),false)
                val transformedNormal=normals.getOrNull(vertexIndex)
                val orthogonal=if(transformedNormal!=null) {
                    val projection=direction.x*transformedNormal.x+direction.y*transformedNormal.y+direction.z*transformedNormal.z
                    Vec3(direction.x-transformedNormal.x*projection,
                        direction.y-transformedNormal.y*projection,
                        direction.z-transformedNormal.z*projection)
                } else direction
                val length=kotlin.math.sqrt(orthogonal.x*orthogonal.x+orthogonal.y*orthogonal.y+orthogonal.z*orthogonal.z)
                    .coerceAtLeast(0.00001f)
                tangents.add(Vec4(orthogonal.x/length,orthogonal.y/length,orthogonal.z/length,tangent.w))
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
        renderer.reconcileCameras(project.scene.cameras)
        renderer.lights=project.lights.map { it.copy(position=it.position.copy(),color=it.color.copy()) }
        renderer.effects=project.effects.copy()
        renderer.items=project.scene.nodes.map { node ->
            val sourceMesh=node.mesh ?: if (project.primitiveKinds[node.id] == "EMPTY") MeshData()
                else MeshFactory.create(project.primitiveKinds[node.id] ?: "CUBE")
            val transform = worldTransform(node)
            val rig = project.rigs.firstOrNull { it.boundMeshId == node.id || node.id in it.boundMeshIds }
            val mesh = if (rig != null) deformMeshForRig(sourceMesh, rig, transform) else sourceMesh
            val indices: List<Int> = if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
            val vertices=FloatArray(indices.size*3)
            val sourceVertexIndices=indices.toIntArray()
            val edgeIndices=MeshEditing.uniqueEdges(mesh).flatMap { listOf(it.first,it.second) }.toIntArray()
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
            RenderItem(node.id,node.name,vertices,sourceVertexIndices,edgeIndices,wire,normals,tangents,texCoords,texture,
                node.material.normalTextureUri,node.material.normalScale,node.material.metallicRoughnessTextureUri,
                node.material.occlusionTextureUri,node.material.emissiveTextureUri,
                transform.position.copy(),transform.rotationEuler.copy(),
                transform.scale.copy(),node.material.baseColor.copy(),node.material.emissiveColor.copy(),
                node.material.roughness,node.material.metallic,node.material.occlusionStrength,
                node.material.baseColorAlpha,
                node.material.alphaMode,node.material.alphaCutoff,node.id==selectedId,
                project.effects.wireframe,project.effects.outlines)
        }
        if (::viewportInfo.isInitialized) viewportInfo.text =
            (selectedNode()?.name ?: selectedHelperLabel() ?: "Sin selección") + "  ·  " +
                project.scene.nodes.size + " objetos"
        helperOverlayView?.invalidate()
        physicsOverlayView?.invalidate()
        gizmoView?.invalidate()
        requestViewportRender()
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

    private fun openSelectedObjFolder() {
        if (selectedNode()?.mesh == null && selectedNode() == null) {
            toast("Selecciona primero una malla.")
            return
        }
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 109)
    }

    private fun selectedModelExportProject(node: SceneNode): EditorProject {
        val exportProject = EditorProject(name = node.name)
        val rig = project.rigs.firstOrNull {
            it.boundMeshId == node.id || node.id in it.boundMeshIds
        }
        val boneProxyIds = rig?.bones?.mapNotNull { it.proxyNodeId }?.toSet().orEmpty()

        if (rig != null) {
            rig.bones.forEach { bone ->
                val proxy = bone.proxyNodeId?.let { id ->
                    project.scene.nodes.firstOrNull { it.id == id }
                } ?: return@forEach
                exportProject.scene.nodes.add(proxy.copy(
                    transform = proxy.transform.copy(
                        position = proxy.transform.position.copy(),
                        rotationEuler = proxy.transform.rotationEuler.copy(),
                        scale = proxy.transform.scale.copy()
                    ),
                    mesh = proxy.mesh,
                    material = proxy.material.copy(),
                    parentId = proxy.parentId
                ))
                exportProject.primitiveKinds[proxy.id] = "BONE_PROXY"
            }
            exportProject.rigs.add(rig.copy(
                bones = rig.bones.map { bone ->
                    bone.copy(
                        head = bone.head.copy(),
                        tail = bone.tail.copy(),
                        restTransform = bone.restTransform.copy(
                            position = bone.restTransform.position.copy(),
                            rotationEuler = bone.restTransform.rotationEuler.copy(),
                            scale = bone.restTransform.scale.copy()
                        ),
                        inverseBindMatrix = bone.inverseBindMatrix?.copyOf()
                    )
                }.toMutableList(),
                boundMeshId = node.id,
                boundMeshIds = mutableListOf(node.id)
            ))
        }

        val exportedNode = node.copy(
            transform = worldTransform(node).let {
                Transform(it.position.copy(), it.rotationEuler.copy(), it.scale.copy())
            },
            mesh = project.meshForExport(node),
            material = node.material.copy(),
            parentId = null
        )
        exportProject.scene.nodes.add(exportedNode)
        exportProject.primitiveKinds[node.id] = project.primitiveKinds[node.id] ?: "MESH"
        project.textureUris[node.id]?.let { exportProject.textureUris[node.id] = it }

        if (project.scene.animations.isNotEmpty()) {
            val animatedIds = boneProxyIds + node.id
            project.scene.animations.forEach { clip ->
                val tracks = clip.tracks.filter { it.nodeId in animatedIds }
                    .map { track -> track.copy(keys = track.keys.toMutableList()) }
                    .toMutableList()
                if (tracks.isNotEmpty()) exportProject.scene.animations.add(
                    clip.copy(tracks = tracks)
                )
            }
        }
        return exportProject
    }

    private fun exportSelectedObjFolder(treeUri: Uri) {
        try {
            val node = selectedNode() ?: error("No hay una malla seleccionada.")
            val exportProject = selectedModelExportProject(node)
            val bundle = ObjSceneExporter.encode(exportProject) { exported ->
                if (exported.id == node.id) worldTransform(node) else exported.transform
            }
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            try { contentResolver.takePersistableUriPermission(treeUri, flags) } catch (_: Exception) {}
            val folder = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri)
            )
            fun writeFile(name: String, mime: String, bytes: ByteArray) {
                val child = DocumentsContract.createDocument(contentResolver, folder, mime, name)
                    ?: throw IllegalStateException("No se pudo crear " + name)
                contentResolver.openOutputStream(child)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("No se pudo escribir " + name)
            }
            writeFile("GemaModel.obj", "text/plain", bundle.objText.toByteArray(Charsets.UTF_8))
            writeFile("GemaModel.mtl", "text/plain", bundle.mtlText.toByteArray(Charsets.UTF_8))
            bundle.textures.forEach { (name, bytes) ->
                val mime = when (name.substringAfterLast('.').lowercase()) {
                    "jpg", "jpeg" -> "image/jpeg"
                    "webp" -> "image/webp"
                    else -> "image/png"
                }
                writeFile(name, mime, bytes)
            }
            toast("Modelo exportado con MTL y " + bundle.textures.size + " texturas.")
        } catch (error: Exception) {
            toast("Error exportando modelo: " + error.message)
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
                    val bytes = readUriBytes(uri,64L*1024L*1024L) ?: error("No se pudo leer la imagen.")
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
            109 -> exportSelectedObjFolder(uri)
        }
    }
    private fun openAssetsFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, 106)
    }

    private fun resolveExternalAsset(path: String): ByteArray? {
        val normalized = path.replace('\\', '/').removePrefix("./").trimStart('/')
        val decoded=Uri.decode(normalized)
        val baseName=decoded.substringAfterLast('/')
        val exact=externalAssets[normalized]
            ?: externalAssets[normalized.lowercase()]
            ?: externalAssets[decoded]
            ?: externalAssets[decoded.lowercase()]
        if(exact!=null) return exact
        if(baseName.lowercase() !in ambiguousAssetNames) {
            externalAssets[baseName]?.let { return it }
            externalAssets[baseName.lowercase()]?.let { return it }
        }
        // A model can sit in a nested folder; allow a unique relative-path suffix match.
        val suffixes=listOf(normalized,decoded).distinct().filter { it.isNotBlank() }
        val matches=externalAssets.entries
            .filter { (key,_) -> key.contains('/') && suffixes.any { suffix ->
                key.equals(suffix,ignoreCase=true) || key.endsWith("/"+suffix,ignoreCase=true)
            } }
            .map { it.value }
            .distinctBy { it.contentHashCode() }
        return matches.singleOrNull()
    }

    private fun loadExternalAssetFolder(treeUri: Uri) {
        try {
            assetsTreeUri = treeUri
            externalAssets.clear()
            ambiguousAssetNames.clear()
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            try { contentResolver.takePersistableUriPermission(treeUri, flags) } catch (_: Exception) {}
            data class Folder(val documentId: String, val path: String)
            val pending = ArrayDeque<Folder>()
            pending.add(Folder(DocumentsContract.getTreeDocumentId(treeUri), ""))
            var loaded = 0
            var totalBytes = 0L
            val maxSingleAsset = 64L * 1024L * 1024L
            val maxFolderBytes = 128L * 1024L * 1024L
            val allowedExtensions = setOf("bin","mtl","png","jpg","jpeg","webp","bmp","gif","avif")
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
                                val bytes = runCatching { readUriBytes(childUri,maxSingleAsset) }.getOrNull()
                                if (bytes != null && bytes.size.toLong() <= maxSingleAsset &&
                                    totalBytes + bytes.size <= maxFolderBytes) {
                                    externalAssets[relative] = bytes
                                    externalAssets[relative.lowercase()] = bytes
                                    val basenameKey=childName.lowercase()
                                    val previousBasename=externalAssets[basenameKey]
                                    if(previousBasename==null && basenameKey !in ambiguousAssetNames) {
                                        externalAssets[childName]=bytes
                                        externalAssets[basenameKey]=bytes
                                    } else if(previousBasename!=null && !previousBasename.contentEquals(bytes)) {
                                        externalAssets.remove(childName)
                                        externalAssets.remove(basenameKey)
                                        ambiguousAssetNames.add(basenameKey)
                                    }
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
            val bytes=readUriBytes(uri,128L*1024L*1024L)
                ?: error("No se pudo leer el archivo.")
            if (name.substringAfterLast('.',"asset").equals("gme", true)) {
                recordUndo()
                project=ProjectCodec.decode(String(bytes,Charsets.UTF_8))
                selectedId=project.scene.nodes.firstOrNull()?.id
                pendingImportUri=null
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
                val primaryForSource=if(part.nodeIndex>=0) nodeIdsBySource[part.nodeIndex] else null
                val node = SceneNode(id, part.name, part.transform, part.mesh, part.material)
                if(primaryForSource!=null) {
                    // A glTF node may contain several primitives/material parts. Keep one
                    // animated transform parent and place the additional primitives below it.
                    node.transform=Transform()
                    node.parentId=primaryForSource
                } else if(part.nodeIndex>=0) {
                    nodeIdsBySource[part.nodeIndex]=id
                }
                project.scene.nodes.add(node)
                project.primitiveKinds[id] = "IMPORTED"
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
                    val proxy=if(reusable) {
                        existing!!.name=rig.name + " / " + bone.name
                        existing.transform=transform
                        existing.mesh=boneSegmentMesh(bone.tail)
                        existing.material=MaterialData("Bone",Vec3(0.98f,0.55f,0.22f))
                        existing
                    } else {
                        SceneNode(id,rig.name + " / " + bone.name,transform,
                            boneSegmentMesh(bone.tail),MaterialData("Bone",Vec3(0.98f,0.55f,0.22f)))
                            .also { project.scene.nodes.add(it) }
                    }
                    proxy.parentId=null
                    project.primitiveKinds[id]="BONE_PROXY"
                    boneProxyIds[boneIndex]=id
                    bone.proxyNodeId=id
                    if(bone.sourceNodeIndex>=0 && existing==null) nodeIdsBySource[bone.sourceNodeIndex]=id
                }
                // Resolve parents only after every joint has a proxy; glTF joint arrays are not
                // required to be sorted in parent-before-child order.
                rig.bones.forEachIndexed { boneIndex,bone ->
                    val proxyId=boneProxyIds[boneIndex]
                    val parentId=boneProxyIds.getOrNull(bone.parentIndex)
                    project.scene.nodes.firstOrNull { it.id==proxyId }?.parentId =
                        parentId?.takeIf { it.isNotBlank() && it!=proxyId }
                }
            }
            addedNodes.forEach { (part,node) ->
                val sourcePrimary=if(part.nodeIndex>=0) nodeIdsBySource[part.nodeIndex] else null
                if(sourcePrimary==null || sourcePrimary==node.id) {
                    if (part.parentNodeIndex >= 0) {
                        val parentNode = nodeIdsBySource[part.parentNodeIndex]
                        if (parentNode != null && parentNode != node.id) node.parentId = parentNode
                    }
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
                    if (targetId != null) mapped.tracks.add(AnimationTrack(
                        nodeId=targetId,
                        keys=sourceTrack.keys.toMutableList(),
                        positionInterpolation=sourceTrack.positionInterpolation,
                        rotationInterpolation=sourceTrack.rotationInterpolation,
                        scaleInterpolation=sourceTrack.scaleInterpolation
                    ))
                }
                if (mapped.tracks.isNotEmpty()) project.scene.animations.add(mapped)
            }
            pendingImportUri=null
            pushSceneToRenderer()
            toast("Importados " + imported.parts.size + " mallas, " + hierarchyNodes.size + " nodos y " + imported.rigs.size + " armatures")
            openEditor(if (imported.rigs.isNotEmpty()) "Rig" else "Scene")
        } catch(e:Exception) {
            val message=e.message ?: "Formato no compatible."
            AlertDialog.Builder(this)
                .setTitle("No se pudo importar")
                .setMessage(message + "\n\nPara modelos glTF/OBJ con recursos externos, también puedes vincular la carpeta original del modelo.")
                .setPositiveButton("Vincular carpeta") { _, _ -> openAssetsFolder() }
                .setNegativeButton("Cerrar",null)
                .show()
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
            val node = selectedNode() ?: error("No hay malla seleccionada.")
            val mesh = project.meshForExport(node)
            val bytes = when (saveKind) {
                "obj" -> ObjCodec.encode(mesh).toByteArray(Charsets.UTF_8)
                "gltf" -> GltfSceneExporter.encode(selectedModelExportProject(node), false)
                "glb" -> GltfSceneExporter.encode(selectedModelExportProject(node), true)
                "stl" -> StlCodec.encode(mesh).toByteArray(Charsets.UTF_8)
                "ply" -> PlyCodec.encode(mesh).toByteArray(Charsets.UTF_8)
                else -> GltfSceneExporter.encode(selectedModelExportProject(node), true)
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

    private fun readUriBytes(uri:Uri,maxBytes:Long):ByteArray? {
        require(maxBytes>0L) { "Invalid asset size limit." }
        val input=contentResolver.openInputStream(uri) ?: return null
        input.use { stream ->
            val output=ByteArrayOutputStream()
            val buffer=ByteArray(64*1024)
            var total=0L
            while(true) {
                val count=stream.read(buffer)
                if(count<0) break
                total+=count
                require(total<=maxBytes) {
                    "El archivo supera el límite de importación de " + (maxBytes/(1024L*1024L)) + " MB."
                }
                output.write(buffer,0,count)
            }
            return output.toByteArray()
        }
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
    override fun onResume() {
        super.onResume()
        if (::glView.isInitialized && editorOpen) {
            glView.onResume()
            requestViewportRender()
        }
    }
}

private class GemaRenderer : GLSurfaceView.Renderer {
    @Volatile var items:List<RenderItem> = emptyList()
    @Volatile var lights:List<EditorLight> = emptyList()
    @Volatile var effects:RenderEffects = RenderEffects()
    @Volatile var viewportShading: String = "MATERIAL"
    @Volatile var skyEnabled: Boolean = true
    @Volatile var sceneLightsEnabled: Boolean = true
    @Volatile var gridEnabled: Boolean = true
    private val studioPreviewLights = listOf(
        // Directional light vectors describe the direction travelled by the rays.
        EditorLight("Studio Key", "DIRECTIONAL", Vec3(4f, -6f, -5f), Vec3(1f, 0.94f, 0.84f), 1.7f),
        EditorLight("Studio Fill", "POINT", Vec3(3f, 2f, 2f), Vec3(0.55f, 0.72f, 1f), 0.85f),
        EditorLight("Studio Rim", "POINT", Vec3(-3f, 1f, -3f), Vec3(0.5f, 0.8f, 1f), 0.65f)
    )
    fun applyViewportShading(mode: String) {
        viewportShading = mode.takeIf { it in setOf("VERTICES", "WIREFRAME", "SOLID", "MATERIAL", "RENDERED") } ?: "MATERIAL"
    }
    private var program=0
    private var locationCacheProgram = -1
    private val uniformLocationCache = HashMap<String, Int>(64)
    private val attributeLocationCache = HashMap<String, Int>(8)
    private val frameLightPositions = FloatArray(12)
    private val frameLightColors = FloatArray(12)
    private val frameLightIntensities = FloatArray(4)
    private val frameLightTypes = FloatArray(4)
    private val opaqueRenderItems = ArrayList<RenderItem>()
    private val transparentRenderItems = ArrayList<RenderItem>()

    private fun resetProgramLocationCache(shader: Int) {
        locationCacheProgram = shader
        uniformLocationCache.clear()
        attributeLocationCache.clear()
    }

    private fun uniformLocation(shader: Int, name: String): Int {
        if (locationCacheProgram != shader) resetProgramLocationCache(shader)
        return uniformLocationCache.getOrPut(name) {
            GLES20.glGetUniformLocation(shader, name)
        }
    }

    private fun attributeLocation(shader: Int, name: String): Int {
        if (locationCacheProgram != shader) resetProgramLocationCache(shader)
        return attributeLocationCache.getOrPut(name) {
            GLES20.glGetAttribLocation(shader, name)
        }
    }

    @Volatile private var activeFragmentSource: String = ShaderLibrary.DEFAULT_FRAGMENT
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
    private data class Cache(val hash:Int,val buffer:FloatBuffer,val count:Int)
    private val meshes=HashMap<String,Cache>()
    private val wireMeshes=HashMap<String,Cache>()
    private val normalMeshes=HashMap<String,Cache>()
    private val tangentMeshes=HashMap<String,Cache>()
    private val textures=HashMap<String,Int>()
    private var viewportWidth=1f
    private var viewportHeight=1f
    private var shaderError="Shader inválido"
    @Volatile var activeCamera: CameraData? = null
    private var frameNumber = 0L
    private val renderStartNanos = System.nanoTime()
    private val textureLastUsed = HashMap<String, Long>()
    private val textureSizes = HashMap<String,Long>()
    private var textureMemoryBytes = 0L
    private val textureMemoryBudgetBytes = 96L*1024L*1024L
    private val fallbackTextures = HashMap<String, Int>()
    private val failedTextures = HashSet<String>()

    fun orbit(dx:Float,dy:Float) {
        val camera=activeCamera
        if(camera!=null) {
            camera.transform.rotationEuler.y += dx*0.45f
            camera.transform.rotationEuler.x = (camera.transform.rotationEuler.x-dy*0.35f).coerceIn(-89f,89f)
        } else {
            yaw+=dx*0.45f
            pitch=(pitch+dy*0.35f).coerceIn(-82f,82f)
        }
    }
    fun zoom(factor:Float) {
        val safeFactor=factor.coerceIn(0.5f,2f)
        val camera=activeCamera
        if(camera==null) {
            distance=(distance/safeFactor).coerceIn(0.35f,250f)
        } else {
            val forward=rotateEuler(Vec3(0f,0f,-1f),camera.transform.rotationEuler)
            val step=(safeFactor-1f)*maxOf(0.15f,distance*0.12f)
            camera.transform.position = camera.transform.position + forward*step
        }
    }

    fun setCameraTarget(v:Vec3) { target=v.copy() }
    fun focusAt(position:Vec3,radius:Float) {
        val safeRadius=radius.coerceAtLeast(0.1f)
        val desiredDistance=(safeRadius*3.5f).coerceIn(0.6f,250f)
        val camera=activeCamera
        if(camera==null) {
            target=position.copy()
            distance=desiredDistance
            return
        }
        val oldPosition=camera.transform.position
        val offset=Vec3(position.x-oldPosition.x,position.y-oldPosition.y,position.z-oldPosition.z)
        val length=kotlin.math.sqrt(offset.x*offset.x+offset.y*offset.y+offset.z*offset.z)
        val direction=if(length>0.0001f) Vec3(offset.x/length,offset.y/length,offset.z/length)
            else rotateEuler(Vec3(0f,0f,-1f),camera.transform.rotationEuler)
        camera.transform.rotationEuler.x=Math.toDegrees(kotlin.math.asin(direction.y.coerceIn(-1f,1f)).toDouble()).toFloat()
        camera.transform.rotationEuler.y=Math.toDegrees(kotlin.math.atan2((-direction.x).toDouble(),(-direction.z).toDouble())).toFloat()
        camera.transform.position=Vec3(
            position.x-direction.x*desiredDistance,
            position.y-direction.y*desiredDistance,
            position.z-direction.z*desiredDistance
        )
    }
    fun setCameraSettings(fov:Float,near:Float,far:Float) {
        fieldOfView=fov.coerceIn(15f,110f)
        nearClip=near.coerceAtLeast(0.001f)
        farClip=far.coerceAtLeast(nearClip+1f)
    }
    fun setViewPreset(preset: String, targetPosition: Vec3? = null, targetRadius: Float = 1f) {
        // View presets control the editor orbit camera, never a scene CameraData object.
        activeCamera = null
        targetPosition?.let { target = it.copy() }
        distance = (targetRadius.coerceAtLeast(0.25f) * 3.5f).coerceIn(1.2f, 250f)
        when (preset) {
            "Front" -> { yaw = 0f; pitch = 0f }
            "Side" -> { yaw = 90f; pitch = 0f }
            "Top" -> { yaw = 0f; pitch = 82f }
            else -> { yaw = 38f; pitch = 22f }
        }
    }
    fun exitCameraView() {
        activeCamera = null
        fieldOfView = 45f
        nearClip = 0.1f
        farClip = 150f
    }
    fun useCamera(camera:CameraData) {
        activeCamera=camera
        fieldOfView=camera.fieldOfView.coerceIn(1f,179f)
        nearClip=camera.nearClip.coerceAtLeast(0.001f)
        farClip=camera.farClip.coerceAtLeast(nearClip+1f)
    }
    fun reconcileCameras(cameras:List<CameraData>) {
        val active=activeCamera ?: return
        if(cameras.none { it === active }) activeCamera=null
    }
    fun pan(dx:Float,dy:Float) {
        val scale=if(activeCamera==null) distance/viewportHeight.coerceAtLeast(1f)*1.6f
            else maxOf(0.001f,distance/viewportHeight.coerceAtLeast(1f)*1.6f)
        val camera=activeCamera
        if(camera!=null) {
            val right=rotateEuler(Vec3(1f,0f,0f),camera.transform.rotationEuler)
            val up=rotateEuler(Vec3(0f,1f,0f),camera.transform.rotationEuler)
            camera.transform.position=camera.transform.position+right*(-dx*scale)+up*(dy*scale)
        } else {
            val frame=cameraFrame()
            target=target+frame.right*(-dx*scale)+frame.up*(dy*scale)
        }
    }

    private data class CameraFrame(
        val eye:Vec3, val forward:Vec3, val right:Vec3, val up:Vec3, val fov:Float
    )
    private fun normalized(v:Vec3):Vec3 {
        val length=kotlin.math.sqrt(v.x*v.x+v.y*v.y+v.z*v.z).coerceAtLeast(0.000001f)
        return Vec3(v.x/length,v.y/length,v.z/length)
    }
    private fun cross(a:Vec3,b:Vec3)=Vec3(
        a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x
    )
    private fun dot(a:Vec3,b:Vec3)=a.x*b.x+a.y*b.y+a.z*b.z
    private fun rotateEuler(value:Vec3,rotation:Vec3):Vec3 {
        val matrix=FloatArray(16)
        Matrix.setIdentityM(matrix,0)
        Matrix.rotateM(matrix,0,rotation.x,1f,0f,0f)
        Matrix.rotateM(matrix,0,rotation.y,0f,1f,0f)
        Matrix.rotateM(matrix,0,rotation.z,0f,0f,1f)
        val output=FloatArray(4)
        Matrix.multiplyMV(output,0,matrix,0,floatArrayOf(value.x,value.y,value.z,0f),0)
        return Vec3(output[0],output[1],output[2])
    }
    private fun cameraFrame():CameraFrame {
        val camera=activeCamera
        if(camera!=null) {
            val forward=normalized(rotateEuler(Vec3(0f,0f,-1f),camera.transform.rotationEuler))
            val upHint=normalized(rotateEuler(Vec3(0f,1f,0f),camera.transform.rotationEuler))
            val right=normalized(cross(forward,upHint))
            val up=normalized(cross(right,forward))
            return CameraFrame(camera.transform.position.copy(),forward,right,up,camera.fieldOfView.coerceIn(1f,179f))
        }
        val yr=Math.toRadians(yaw.toDouble())
        val pr=Math.toRadians(pitch.toDouble())
        val eye=Vec3(
            target.x+distance*kotlin.math.cos(pr).toFloat()*kotlin.math.sin(yr).toFloat(),
            target.y+distance*kotlin.math.sin(pr).toFloat(),
            target.z+distance*kotlin.math.cos(pr).toFloat()*kotlin.math.cos(yr).toFloat()
        )
        val forward=normalized(Vec3(target.x-eye.x,target.y-eye.y,target.z-eye.z))
        val right=normalized(cross(forward,Vec3(0f,1f,0f)))
        val up=normalized(cross(right,forward))
        return CameraFrame(eye,forward,right,up,fieldOfView)
    }
    fun projectPoint(transform: Transform, width: Float, height: Float): Pair<Float,Float>? {
        if(width<=0f || height<=0f) return null
        val frame=cameraFrame()
        val relative=Vec3(transform.position.x-frame.eye.x,transform.position.y-frame.eye.y,transform.position.z-frame.eye.z)
        val depth=dot(relative,frame.forward)
        if(depth<=nearClip) return null
        val aspect=width/height
        val tangent=kotlin.math.tan(Math.toRadians(frame.fov.toDouble()/2.0)).toFloat().coerceAtLeast(0.0001f)
        val nx=dot(relative,frame.right)/(depth*tangent*aspect)
        val ny=dot(relative,frame.up)/(depth*tangent)
        if(!nx.isFinite() || !ny.isFinite()) return null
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

    fun pickEdge(x:Float,y:Float,width:Float,height:Float):Int? {
        val selected=items.firstOrNull { it.selected } ?: return null
        if(width<=0f || height<=0f) return null
        val localPoints=linkedMapOf<Int,Vec3>()
        for(corner in selected.sourceVertexIndices.indices) {
            val sourceIndex=selected.sourceVertexIndices[corner]
            val offset=corner*3
            if(offset+2>=selected.vertices.size) continue
            localPoints.putIfAbsent(sourceIndex,Vec3(
                selected.vertices[offset],selected.vertices[offset+1],selected.vertices[offset+2]
            ))
        }
        val worldTransform=Transform(selected.position,selected.rotation,selected.scale)
        var nearest:Int?=null
        var best=18f*18f
        for(edgeIndex in 0 until selected.edgeIndices.size/2) {
            val firstIndex=selected.edgeIndices[edgeIndex*2]
            val secondIndex=selected.edgeIndices[edgeIndex*2+1]
            val first=localPoints[firstIndex] ?: continue
            val second=localPoints[secondIndex] ?: continue
            val worldA=transformPointForPick(first,worldTransform)
            val worldB=transformPointForPick(second,worldTransform)
            val screenA=projectPoint(Transform(position=worldA),width,height) ?: continue
            val screenB=projectPoint(Transform(position=worldB),width,height) ?: continue
            val vx=screenB.first-screenA.first
            val vy=screenB.second-screenA.second
            val lengthSquared=(vx*vx+vy*vy).coerceAtLeast(1f)
            val t=(((x-screenA.first)*vx+(y-screenA.second)*vy)/lengthSquared).coerceIn(0f,1f)
            val dx=x-(screenA.first+t*vx)
            val dy=y-(screenA.second+t*vy)
            val distanceSquared=dx*dx+dy*dy
            if(distanceSquared<best) {
                best=distanceSquared
                nearest=edgeIndex
            }
        }
        return nearest
    }

    fun pickVerticesWithinRadius(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        radiusPixels: Float
    ): List<Pair<Int, Float>> {
        val selected = items.firstOrNull { it.selected } ?: return emptyList()
        if (width <= 0f || height <= 0f || radiusPixels <= 0f) return emptyList()
        val radiusSquared = radiusPixels * radiusPixels
        val visited = hashSetOf<Int>()
        val hits = mutableListOf<Pair<Int, Float>>()
        for (i in selected.sourceVertexIndices.indices) {
            val sourceIndex = selected.sourceVertexIndices[i]
            if (!visited.add(sourceIndex)) continue
            val offset = i * 3
            if (offset + 2 >= selected.vertices.size) continue
            val local = Vec3(
                selected.vertices[offset],
                selected.vertices[offset + 1],
                selected.vertices[offset + 2]
            )
            val transform = Transform(
                position = selected.position,
                rotationEuler = selected.rotation,
                scale = selected.scale
            )
            val world = transformPointForPick(local, transform)
            val screen = projectPoint(Transform(position = world), width, height) ?: continue
            val dx = screen.first - x
            val dy = screen.second - y
            val distanceSquared = dx * dx + dy * dy
            if (distanceSquared <= radiusSquared) {
                val falloff = (1f - kotlin.math.sqrt(distanceSquared) / radiusPixels)
                    .coerceIn(0f, 1f)
                hits.add(sourceIndex to falloff)
            }
        }
        return hits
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
        val frame=cameraFrame()
        val aspect=width/height
        val tangent=kotlin.math.tan(Math.toRadians(frame.fov.toDouble()/2.0)).toFloat()
        val nx=(2f*x/width-1f)*aspect*tangent
        val ny=(1f-2f*y/height)*tangent
        val direction=normalized(
            frame.forward+frame.right*nx+frame.up*ny
        )
        return Pair(frame.eye,direction)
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

    override fun onSurfaceCreated(gl:GL10?,config:EGLConfig?) {
        GLES20.glClearColor(0.38f,0.38f,0.38f,1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA)
        textures.clear()
        textureLastUsed.clear()
        textureSizes.clear()
        textureMemoryBytes=0L
        fallbackTextures.clear()
        failedTextures.clear()
        // Rebuild the last successfully compiled shader when Android recreates the EGL context.
        program=createProgram(activeFragmentSource).let { compiled ->
            if (compiled != 0) compiled else createProgram(ShaderLibrary.DEFAULT_FRAGMENT).also {
                activeFragmentSource = ShaderLibrary.DEFAULT_FRAGMENT
            }
        }
        resetProgramLocationCache(program)
        grid=makeBuffer(gridVertices())
    }

    override fun onSurfaceChanged(gl:GL10?,width:Int,height:Int) {
        viewportWidth=width.coerceAtLeast(1).toFloat()
        viewportHeight=height.coerceAtLeast(1).toFloat()
        GLES20.glViewport(0,0,width.coerceAtLeast(1),height.coerceAtLeast(1))
    }

    override fun onDrawFrame(gl:GL10?) {
        frameNumber++
        if (skyEnabled) GLES20.glClearColor(0.38f, 0.38f, 0.38f, 1f)
        else GLES20.glClearColor(0.25f, 0.25f, 0.25f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if(program==0) return
        val frame=cameraFrame()
        val aspect=viewportWidth/viewportHeight.coerceAtLeast(1f)
        Matrix.perspectiveM(projection,0,frame.fov,aspect,nearClip,farClip)
        val center=frame.eye+frame.forward
        Matrix.setLookAtM(view,0,
            frame.eye.x,frame.eye.y,frame.eye.z,
            center.x,center.y,center.z,
            frame.up.x,frame.up.y,frame.up.z)
        GLES20.glUseProgram(program)
        val position=attributeLocation(program, "aPosition")
        val normal=attributeLocation(program, "aNormal")
        val tangent=attributeLocation(program, "aTangent")
        val uv=attributeLocation(program, "aTexCoord")
        val mvpLocation=uniformLocation(program, "uMvp")
        val modelLocation=uniformLocation(program, "uModel")
        val normalMatrixLocation=uniformLocation(program, "uNormalMatrix")
        setFrameUniforms(program,frame)
        if (gridEnabled) drawGrid(position,normal,tangent,uv,mvpLocation,modelLocation,normalMatrixLocation)
        opaqueRenderItems.clear()
        transparentRenderItems.clear()
        items.forEach { item ->
            if (item.alphaMode == "BLEND") transparentRenderItems.add(item)
            else opaqueRenderItems.add(item)
        }
        transparentRenderItems.sortByDescending { distanceSquared(it.position, frame.eye) }
        opaqueRenderItems.forEach { item ->
            drawItem(item,position,normal,tangent,uv,mvpLocation,modelLocation,normalMatrixLocation)
        }
        transparentRenderItems.forEach { item ->
            drawItem(item,position,normal,tangent,uv,mvpLocation,modelLocation,normalMatrixLocation)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,0)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        if(frameNumber%300L==0L) {
            pruneTextures()
            pruneMeshCaches()
        }
    }

    private fun pruneMeshCaches() {
        val liveIds=items.mapTo(HashSet()) { it.id }
        listOf(meshes,wireMeshes,normalMeshes,tangentMeshes,texCoordMeshes).forEach { cache ->
            cache.keys.toList().filterNot { it in liveIds }.forEach { cache.remove(it) }
        }
    }

    private fun distanceSquared(a:Vec3,b:Vec3):Float {
        val x=a.x-b.x; val y=a.y-b.y; val z=a.z-b.z
        return x*x+y*y+z*z
    }

    private fun setMatrix(location:Int,matrix:FloatArray) {
        if(location>=0) GLES20.glUniformMatrix4fv(location,1,false,matrix,0)
    }
    private fun setFloat(location:Int,value:Float) {
        if(location>=0) GLES20.glUniform1f(location,value)
    }
    private fun setInt(location:Int,value:Int) {
        if(location>=0) GLES20.glUniform1i(location,value)
    }
    private fun setVec3(location:Int,value:Vec3) {
        if(location>=0) GLES20.glUniform3f(location,value.x,value.y,value.z)
    }
    private fun setVec4Color(location:Int,r:Float,g:Float,b:Float,a:Float) {
        if(location>=0) GLES20.glUniform4f(location,r,g,b,a)
    }

    private fun setFrameUniforms(shader:Int,frame:CameraFrame) {
        setVec3(uniformLocation(shader, "uCameraPosition"),frame.eye)
        val elapsedSeconds = (System.nanoTime() - renderStartNanos).coerceAtLeast(0L) / 1_000_000_000.0
        setFloat(uniformLocation(shader, "uTime"), elapsedSeconds.toFloat())
        val lightLimit = when (effects.quality.uppercase()) {
            "LOW" -> 1
            "HIGH" -> 4
            else -> 2
        }
        val availableLights = when {
            !sceneLightsEnabled -> emptyList()
            lights.isNotEmpty() -> lights
            viewportShading == "RENDERED" -> emptyList()
            else -> studioPreviewLights
        }
        val activeLightCount = minOf(lightLimit, availableLights.size)
        for (index in 0 until activeLightCount) {
            val light = availableLights[index]
            val offset = index * 3
            frameLightPositions[offset] = light.position.x
            frameLightPositions[offset + 1] = light.position.y
            frameLightPositions[offset + 2] = light.position.z
            frameLightColors[offset] = light.color.x
            frameLightColors[offset + 1] = light.color.y
            frameLightColors[offset + 2] = light.color.z
            frameLightIntensities[index] = light.intensity.coerceAtLeast(0f)
            frameLightTypes[index] = if (light.kind == "DIRECTIONAL") 0f else 1f
        }
        val countLocation = uniformLocation(shader, "uLightCount")
        if (countLocation >= 0) GLES20.glUniform1i(countLocation, activeLightCount)
        val posLocation = uniformLocation(shader, "uLightPosition[0]")
        if (posLocation >= 0 && activeLightCount > 0) GLES20.glUniform3fv(posLocation, activeLightCount, frameLightPositions, 0)
        val colorLocation = uniformLocation(shader, "uLightColor[0]")
        if (colorLocation >= 0 && activeLightCount > 0) GLES20.glUniform3fv(colorLocation, activeLightCount, frameLightColors, 0)
        val intensityLocation = uniformLocation(shader, "uLightIntensity[0]")
        if (intensityLocation >= 0 && activeLightCount > 0) GLES20.glUniform1fv(intensityLocation, activeLightCount, frameLightIntensities, 0)
        val typeLocation = uniformLocation(shader, "uLightType[0]")
        if (typeLocation >= 0 && activeLightCount > 0) GLES20.glUniform1fv(typeLocation, activeLightCount, frameLightTypes, 0)
        val usePostEffects = viewportShading == "RENDERED"
        setFloat(uniformLocation(shader, "uFogEnabled"),if(usePostEffects && effects.fog) 1f else 0f)
        setFloat(uniformLocation(shader, "uFogDensity"),effects.fogDensity.coerceIn(0f,0.25f))
        setVec3(uniformLocation(shader, "uFogColor"),effects.fogColor)
        setFloat(uniformLocation(shader, "uVignetteEnabled"),if(usePostEffects && effects.vignette) 1f else 0f)
        setFloat(uniformLocation(shader, "uVignetteStrength"),effects.vignetteStrength.coerceIn(0f,1f))
        setFloat(uniformLocation(shader, "uExposure"),if(usePostEffects) effects.exposure.coerceIn(-4f,4f) else 0f)
        setFloat(uniformLocation(shader, "uSaturation"),if(usePostEffects) effects.saturation.coerceIn(0f,2f) else 1f)
        setFloat(uniformLocation(shader, "uContrast"),if(usePostEffects) effects.contrast.coerceIn(0.5f,1.5f) else 1f)
        val viewport=uniformLocation(shader, "uViewport")
        if(viewport>=0) GLES20.glUniform2f(viewport,viewportWidth,viewportHeight)
    }

    private fun drawGrid(
        position:Int,normal:Int,tangent:Int,uv:Int,
        mvpLocation:Int,modelLocation:Int,normalMatrixLocation:Int
    ) {
        val buffer=grid ?: return
        Matrix.setIdentityM(model,0)
        Matrix.multiplyMM(viewModel,0,view,0,model,0)
        Matrix.multiplyMM(mvp,0,projection,0,viewModel,0)
        setMatrix(modelLocation,model)
        setMatrix(mvpLocation,mvp)
        setMatrix(normalMatrixLocation,model)
        if(position>=0) {
            buffer.position(0)
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position,3,GLES20.GL_FLOAT,false,0,buffer)
        }
        if(normal>=0) { GLES20.glDisableVertexAttribArray(normal); GLES20.glVertexAttrib3f(normal,0f,1f,0f) }
        if(tangent>=0) { GLES20.glDisableVertexAttribArray(tangent); GLES20.glVertexAttrib4f(tangent,1f,0f,0f,1f) }
        if(uv>=0) { GLES20.glDisableVertexAttribArray(uv); GLES20.glVertexAttrib2f(uv,0f,0f) }
        setMaterialDefaults(program)
        bindTextureDefaults()
        setVec4Color(uniformLocation(program, "uColor"),0.30f,0.30f,0.30f,1f)
        setVec3(uniformLocation(program, "uEmissive"),Vec3(0.10f,0.10f,0.10f))
        if(position>=0) GLES20.glDrawArrays(GLES20.GL_LINES,0,buffer.capacity()/3)
        if(position>=0) GLES20.glDisableVertexAttribArray(position)
    }

    private fun setMaterialDefaults(shader:Int) {
        setFloat(uniformLocation(shader, "uUseTexture"),0f)
        setFloat(uniformLocation(shader, "uUseNormalTexture"),0f)
        setFloat(uniformLocation(shader, "uUseMetallicRoughnessTexture"),0f)
        setFloat(uniformLocation(shader, "uUseOcclusionTexture"),0f)
        setFloat(uniformLocation(shader, "uOcclusionStrength"),1f)
        setFloat(uniformLocation(shader, "uUseEmissiveTexture"),0f)
        setFloat(uniformLocation(shader, "uNormalScale"),1f)
        setFloat(uniformLocation(shader, "uRoughness"),0.7f)
        setFloat(uniformLocation(shader, "uMetallic"),0f)
        setFloat(uniformLocation(shader, "uAlphaMode"),0f)
        setFloat(uniformLocation(shader, "uAlphaCutoff"),0.5f)
    }

    private fun drawItem(
        item:RenderItem,position:Int,normal:Int,tangent:Int,uv:Int,
        mvpLocation:Int,modelLocation:Int,normalMatrixLocation:Int
    ) {
        if(item.vertices.isEmpty()) return
        val vertexCache=cacheFor(meshes,item.id,item.vertices)
        val normalCache=cacheFor(normalMeshes,item.id,item.normals)
        val tangentCache=cacheFor(tangentMeshes,item.id,item.tangents)
        val wireCache=cacheFor(wireMeshes,item.id,item.wireVertices)
        Matrix.setIdentityM(model,0)
        Matrix.translateM(model,0,item.position.x,item.position.y,item.position.z)
        Matrix.rotateM(model,0,item.rotation.x,1f,0f,0f)
        Matrix.rotateM(model,0,item.rotation.y,0f,1f,0f)
        Matrix.rotateM(model,0,item.rotation.z,0f,0f,1f)
        Matrix.scaleM(model,0,item.scale.x,item.scale.y,item.scale.z)
        Matrix.multiplyMM(viewModel,0,view,0,model,0)
        Matrix.multiplyMM(mvp,0,projection,0,viewModel,0)
        setMatrix(mvpLocation,mvp)
        setMatrix(modelLocation,model)
        val inverseModel=FloatArray(16)
        val normalMatrix=FloatArray(16)
        if(!Matrix.invertM(inverseModel,0,model,0)) Matrix.setIdentityM(normalMatrix,0)
        else Matrix.transposeM(normalMatrix,0,inverseModel,0)
        setMatrix(normalMatrixLocation,normalMatrix)
        bindAttribute(position,3,vertexCache.buffer)
        if(normal>=0) bindAttribute(normal,3,normalCache.buffer)
        if(tangent>=0) bindAttribute(tangent,4,tangentCache.buffer)
        if(uv>=0) bindAttribute(uv,2,cacheFor(texCoordMeshes,item.id,item.texCoords).buffer)

        val blending=item.alphaMode=="BLEND"
        if(blending) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
        } else {
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDepthMask(true)
        }
        val vertexOnly = viewportShading == "VERTICES"
        val wireOnly = viewportShading == "WIREFRAME" || item.wireframe
        if (vertexOnly) {
            bindTextureDefaults()
            setMaterialDefaults(program)
            setVec4Color(uniformLocation(program, "uColor"), 0.42f, 0.82f, 1f, 1f)
            setVec3(uniformLocation(program, "uEmissive"), Vec3(0.16f, 0.35f, 0.5f))
            setFloat(uniformLocation(program, "uPointSize"), 5f)
            if (position >= 0) GLES20.glDrawArrays(GLES20.GL_POINTS, 0, vertexCache.count)
        } else if (!wireOnly) {
            if (viewportShading == "SOLID") {
                bindTextureDefaults()
                setMaterialDefaults(program)
                setVec4Color(
                    uniformLocation(program, "uColor"),
                    item.color.x, item.color.y, item.color.z, item.alpha
                )
                setVec3(
                    uniformLocation(program, "uEmissive"),
                    Vec3(item.color.x * 0.16f, item.color.y * 0.16f, item.color.z * 0.16f)
                )
            } else {
                setItemMaterial(item)
            }
            if (position >= 0) GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCache.count)
        }
        if (wireOnly || (!vertexOnly && item.selected && item.outlines)) {
            bindTextureDefaults()
            setMaterialDefaults(program)
            val lineColor = if (item.selected) Vec3(0.12f, 0.64f, 1f) else Vec3(0.48f, 0.56f, 0.66f)
            setVec4Color(
                uniformLocation(program, "uColor"),
                lineColor.x, lineColor.y, lineColor.z, 1f
            )
            setVec3(
                uniformLocation(program, "uEmissive"),
                Vec3(lineColor.x * 0.32f, lineColor.y * 0.32f, lineColor.z * 0.32f)
            )
            if (position >= 0 && wireCache.count > 0) {
                GLES20.glLineWidth(if (item.selected) 2f else 1.25f)
                GLES20.glDrawArrays(GLES20.GL_LINES, 0, wireCache.count)
            }
        }
        if(position>=0) GLES20.glDisableVertexAttribArray(position)
        if(normal>=0) GLES20.glDisableVertexAttribArray(normal)
        if(tangent>=0) GLES20.glDisableVertexAttribArray(tangent)
        if(uv>=0) GLES20.glDisableVertexAttribArray(uv)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private val texCoordMeshes=HashMap<String,Cache>()
    private fun cacheFor(store:HashMap<String,Cache>,key:String,data:FloatArray):Cache {
        val hash=data.contentHashCode()
        val components=when(store) {
            normalMeshes -> 3
            tangentMeshes -> 4
            texCoordMeshes -> 2
            else -> 3
        }
        val current=store[key]
        if(current!=null && current.hash==hash && current.count==data.size/components) return current
        val next=Cache(hash,makeBuffer(data),data.size/components)
        store[key]=next
        return next
    }
    private fun bindAttribute(location:Int,components:Int,buffer:FloatBuffer) {
        if(location<0) return
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(location)
        GLES20.glVertexAttribPointer(location,components,GLES20.GL_FLOAT,false,0,buffer)
    }

    private data class TextureBinding(val id:Int,val enabled:Boolean)
    private fun bindMap(uri:String?,slot:String,unit:Int,fallbackColor:Int):TextureBinding {
        val binding=textureBinding(uri,slot,fallbackColor)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,binding.id)
        val samplerName=if(slot.isEmpty()) "uTexture" else "u"+slot+"Texture"
        setInt(GLES20.glGetUniformLocation(program,samplerName),unit)
        return binding
    }
    private fun setTextureUse(slot:String,enabled:Boolean) {
        setFloat(GLES20.glGetUniformLocation(program,"uUse"+slot+"Texture"),if(enabled) 1f else 0f)
    }
    private fun setItemMaterial(item:RenderItem) {
        val tint=if(item.selected) 1.05f else 1f
        val effectiveAlpha=if(item.alphaMode=="OPAQUE") 1f else item.alpha.coerceIn(0f,1f)
        setVec4Color(uniformLocation(program, "uColor"),
            (item.color.x*tint).coerceIn(0f,1f),
            (item.color.y*tint).coerceIn(0f,1f),
            (item.color.z*tint).coerceIn(0f,1f),
            effectiveAlpha)
        setFloat(uniformLocation(program, "uRoughness"),item.roughness.coerceIn(0.04f,1f))
        setFloat(uniformLocation(program, "uMetallic"),item.metallic.coerceIn(0f,1f))
        setFloat(uniformLocation(program, "uOcclusionStrength"),item.occlusionStrength.coerceIn(0f,1f))
        setFloat(uniformLocation(program, "uNormalScale"),item.normalScale.coerceIn(0f,4f))
        setFloat(uniformLocation(program, "uAlphaMode"),if(item.alphaMode=="MASK") 1f else 0f)
        setFloat(uniformLocation(program, "uAlphaCutoff"),item.alphaCutoff.coerceIn(0f,1f))
        setVec3(uniformLocation(program, "uEmissive"),item.emissive)
        val baseMap=bindMap(item.textureUri,"",0,0xffffffff.toInt())
        setFloat(uniformLocation(program, "uUseTexture"),if(baseMap.enabled) 1f else 0f)
        val normalMap=bindMap(item.normalTextureUri,"Normal",1,0xff8080ff.toInt())
        setTextureUse("Normal",normalMap.enabled)
        val metallicMap=bindMap(item.metallicRoughnessTextureUri,"MetallicRoughness",2,0xffffffff.toInt())
        setTextureUse("MetallicRoughness",metallicMap.enabled)
        val occlusionMap=bindMap(item.occlusionTextureUri,"Occlusion",3,0xffffffff.toInt())
        setTextureUse("Occlusion",occlusionMap.enabled)
        val emissiveMap=bindMap(item.emissiveTextureUri,"Emissive",4,0xffffffff.toInt())
        setTextureUse("Emissive",emissiveMap.enabled)
    }
    private fun bindTextureDefaults() {
        val values=listOf(
            Triple("Texture",0,"" to 0xffffffff.toInt()),
            Triple("NormalTexture",1,"Normal" to 0xff8080ff.toInt()),
            Triple("MetallicRoughnessTexture",2,"MetallicRoughness" to 0xffffffff.toInt()),
            Triple("OcclusionTexture",3,"Occlusion" to 0xffffffff.toInt()),
            Triple("EmissiveTexture",4,"Emissive" to 0xffffffff.toInt())
        )
        values.forEach { (uniform,unit,fallback) ->
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,fallbackTexture(fallback.first,fallback.second))
            setInt(GLES20.glGetUniformLocation(program,"u"+uniform),unit)
        }
    }
    private fun textureBinding(uri:String?,slot:String,fallbackColor:Int):TextureBinding {
        if(uri.isNullOrBlank()) return TextureBinding(fallbackTexture(slot,fallbackColor),false)
        val cached=textures[uri]
        if(cached!=null) {
            textureLastUsed[uri]=frameNumber
            return TextureBinding(cached,true)
        }
        if(uri in failedTextures) return TextureBinding(fallbackTexture(slot,fallbackColor),false)
        try {
            val marker=uri.indexOf(";base64,")
            require(uri.startsWith("data:") && marker>=0) { "Texture URI is not an embedded data URI" }
            val bytes=Base64.decode(uri.substring(marker+8),Base64.DEFAULT)
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            require(bounds.outWidth>0 && bounds.outHeight>0) { "Invalid texture image" }
            var sample=1
            while(bounds.outWidth/sample>2048 || bounds.outHeight/sample>2048) sample*=2
            val options=BitmapFactory.Options().apply {
                inSampleSize=sample
                inPreferredConfig=Bitmap.Config.ARGB_8888
            }
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                ?: throw IllegalArgumentException("Texture image cannot be decoded")
            val estimatedBytes=bitmap.width.toLong()*bitmap.height.toLong()*4L
            evictTexturesFor(estimatedBytes,uri)
            val id=IntArray(1)
            GLES20.glGenTextures(1,id,0)
            require(id[0]!=0) { "OpenGL could not allocate a texture" }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[0])
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT,1)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0)
            val powerOfTwo=(bitmap.width and (bitmap.width-1))==0 && (bitmap.height and (bitmap.height-1))==0
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,
                if(powerOfTwo) GLES20.GL_LINEAR_MIPMAP_LINEAR else GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
            val wrapMode=if(powerOfTwo) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,wrapMode)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,wrapMode)
            if(powerOfTwo) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            bitmap.recycle()
            textures[uri]=id[0]
            textureLastUsed[uri]=frameNumber
            textureSizes[uri]=estimatedBytes
            textureMemoryBytes+=estimatedBytes
            return TextureBinding(id[0],true)
        } catch(error:Exception) {
            failedTextures.add(uri)
            return TextureBinding(fallbackTexture(slot,fallbackColor),false)
        }
    }
    private fun fallbackTexture(slot:String,color:Int):Int {
        val existing=fallbackTextures[slot]
        if(existing!=null) return existing
        val id=IntArray(1)
        GLES20.glGenTextures(1,id,0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,id[0])
        val bitmap=Bitmap.createBitmap(intArrayOf(color),1,1,Bitmap.Config.ARGB_8888)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0)
        bitmap.recycle()
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
        fallbackTextures[slot]=id[0]
        return id[0]
    }
    private fun evictTexturesFor(requiredBytes:Long,protectedUri:String) {
        while(textureMemoryBytes+requiredBytes>textureMemoryBudgetBytes) {
            val victim=textureLastUsed.entries
                .filter { it.key!=protectedUri && it.key in textures }
                .minByOrNull { it.value }?.key ?: return
            val textureId=textures.remove(victim)
            textureLastUsed.remove(victim)
            val bytes=textureSizes.remove(victim) ?: 0L
            textureMemoryBytes=(textureMemoryBytes-bytes).coerceAtLeast(0L)
            if(textureId!=null) GLES20.glDeleteTextures(1,intArrayOf(textureId),0)
        }
    }

    private fun pruneTextures() {
        val stale=textureLastUsed.filterValues { frameNumber-it>1800L }.keys
        if(stale.isEmpty()) return
        val ids=stale.mapNotNull { uri ->
            val textureId=textures.remove(uri)
            val bytes=textureSizes.remove(uri) ?: 0L
            textureMemoryBytes=(textureMemoryBytes-bytes).coerceAtLeast(0L)
            textureId
        }.toIntArray()
        stale.forEach { textureLastUsed.remove(it); failedTextures.remove(it) }
        if(ids.isNotEmpty()) GLES20.glDeleteTextures(ids.size,ids,0)
    }

    fun applyFragmentShader(source:String):String? {
        // Compile first; preserve the currently active program/source on errors.
        val next=createProgram(source)
        if(next==0) return shaderError
        val old=program
        program=next
        resetProgramLocationCache(program)
        activeFragmentSource=source
        if(old!=0) GLES20.glDeleteProgram(old)
        return null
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
            uniform float uPointSize;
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
                gl_PointSize = uPointSize;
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
