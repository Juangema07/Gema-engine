package com.gema.engine.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.gema.engine.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.math.*

private val AppBg = Color(0xff171a20)
private val Panel = Color(0xff222730)
private val PanelRaised = Color(0xff2b323d)
private val Border = Color(0xff3a424e)
private val Accent = Color(0xff65b7a4)
private val TextMain = Color(0xffe7ebf0)
private val TextMuted = Color(0xff9aa5b2)

data class DesktopLight(
    val id: String = UUID.randomUUID().toString(),
    var name: String = "Point Light",
    var kind: String = "POINT",
    var position: Vec3 = Vec3(2f, 3f, 2f),
    var color: Vec3 = Vec3(1f, 0.94f, 0.82f),
    var intensity: Float = 2f
)

data class DesktopProject(
    val scene: SceneDocument = SceneDocument(name = "Untitled"),
    val lights: MutableList<DesktopLight> = mutableListOf(),
    // Keep mobile-only project systems intact when a desktop user opens and saves a .gme.
    val preservedProjectData: JSONObject = JSONObject()
)

object DesktopProjectCodec {
    // Desktop projects deliberately keep the same GEMA_SCENE root and extension as Android.
    // This lets the mobile ProjectCodec read the scene and the light records without conversion.
    fun encode(project: DesktopProject): String {
        val root = JSONObject(GmeCodec.encode(project.scene))
        val root = JSONObject(GmeCodec.encode(project.scene))
        val preserved = project.preservedProjectData
        val preservedKeys = preserved.keys()
        while (preservedKeys.hasNext()) {
            val key = preservedKeys.next()
            root.put(key, preserved.get(key))
        }
        root.put("projectVersion", 4)
        root.put("projectName", project.scene.name)
        val lights = JSONArray()
        project.lights.forEach { light ->
            lights.put(JSONObject()
                .put("name", light.name)
                .put("kind", light.kind)
                .put("position", vector(light.position))
                .put("color", vector(light.color))
                .put("intensity", light.intensity.toDouble()))
        }
        root.put("lights", lights)
        return root.toString(2)
    }

    fun decode(source: String): DesktopProject {
        val root = JSONObject(source)
        val scene = GmeCodec.decode(source)
        val savedVersion = root.optInt("projectVersion", 1)
        val metadata = JSONObject()
        val coreKeys = setOf("format", "version", "name", "nodes", "cameras", "animations",
            "physicsJoints", "projectVersion", "projectName", "lights")
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in coreKeys) metadata.put(key, root.get(key))
        }
        val lights = mutableListOf<DesktopLight>()
        val array = root.optJSONArray("lights") ?: JSONArray()
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            val kind = item.optString("kind", "POINT")
            val stored = readVector(item.optJSONObject("position"))
            val direction = if (kind == "DIRECTIONAL" && savedVersion < 4) {
                Vec3(-stored.x, -stored.y, -stored.z)
            } else stored
            lights += DesktopLight(
                name = item.optString("name", "Point Light"),
                kind = kind,
                position = direction,
                color = readVector(item.optJSONObject("color"), Vec3(1f, 1f, 1f)),
                intensity = item.optDouble("intensity", 1.0).toFloat()
            )
        }
        return DesktopProject(scene, lights, metadata)
    }

    private fun vector(v: Vec3) = JSONObject()
        .put("x", v.x.toDouble()).put("y", v.y.toDouble()).put("z", v.z.toDouble())

    private fun readVector(o: JSONObject?, fallback: Vec3 = Vec3()) = Vec3(
        o?.optDouble("x", fallback.x.toDouble())?.toFloat() ?: fallback.x,
        o?.optDouble("y", fallback.y.toDouble())?.toFloat() ?: fallback.y,
        o?.optDouble("z", fallback.z.toDouble())?.toFloat() ?: fallback.z
    )
}

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Gema Engine · Desktop",
        state = rememberWindowState(width = 1440.dp, height = 900.dp)
    ) {
        MaterialTheme(colors = darkColors(
            primary = Accent,
            secondary = Color(0xff8a9db4),
            background = AppBg,
            surface = Panel,
            onPrimary = Color(0xff10201d),
            onBackground = TextMain,
            onSurface = TextMain
        )) {
            DesktopEditor()
        }
    }
}

@Composable
private fun DesktopEditor() {
    var project by remember { mutableStateOf(createStarterProject()) }
    var selected by remember { mutableStateOf("NODE:${project.scene.nodes.first().id}") }
    var currentFile by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("Listo · Proyecto local") }
    var orbitYaw by remember { mutableFloatStateOf(-0.65f) }
    var orbitPitch by remember { mutableFloatStateOf(0.42f) }
    var viewportZoom by remember { mutableFloatStateOf(1f) }

    fun refresh(message: String = "Cambios sin guardar") {
        project = project.copy()
        status = message
    }

    fun saveAs() {
        val chooser = JFileChooser().apply {
            dialogTitle = "Guardar proyecto de Gema Engine"
            fileFilter = FileNameExtensionFilter("Proyecto Gema (*.gme)", "gme")
            selectedFile = File(project.scene.name.replace(Regex("[^a-zA-Z0-9_-]"), "_") + ".gme")
        }
        if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
            var file = chooser.selectedFile
            if (!file.name.endsWith(".gme", true)) file = File(file.parentFile, file.name + ".gme")
            runCatching { file.writeText(DesktopProjectCodec.encode(project)); currentFile = file; status = "Guardado · ${file.name}" }
                .onFailure { status = "Error al guardar: ${it.message}" }
        }
    }

    fun save() {
        val file = currentFile
        if (file == null) saveAs()
        else runCatching { file.writeText(DesktopProjectCodec.encode(project)); status = "Guardado · ${file.name}" }
            .onFailure { status = "Error al guardar: ${it.message}" }
    }

    fun open() {
        val chooser = JFileChooser().apply {
            dialogTitle = "Abrir proyecto"
            fileFilter = FileNameExtensionFilter("Proyectos Gema (*.gme)", "gme")
        }
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            val file = chooser.selectedFile
            runCatching {
                project = DesktopProjectCodec.decode(file.readText())
                currentFile = file
                selected = project.scene.nodes.firstOrNull()?.let { "NODE:${it.id}" }
                    ?: project.scene.cameras.indices.firstOrNull()?.let { "CAMERA:$it" }
                    ?: project.lights.firstOrNull()?.let { "LIGHT:${it.id}" }.orEmpty()
                status = "Abierto · ${file.name}"
            }.onFailure { status = "No se pudo abrir: ${it.message}" }
        }
    }

    fun addCube() {
        val n = SceneNode(UUID.randomUUID().toString(), "Cube", mesh = cubeMesh(),
            material = MaterialData(name = "Default", baseColor = Vec3(0.25f, 0.63f, 0.58f)))
        project.scene.nodes += n
        selected = "NODE:${n.id}"
        refresh("Cubo añadido")
    }

    fun addSphere() {
        val n = SceneNode(UUID.randomUUID().toString(), "Sphere", mesh = sphereMesh(),
            material = MaterialData(name = "Default", baseColor = Vec3(0.35f, 0.55f, 0.82f)))
        project.scene.nodes += n
        selected = "NODE:${n.id}"
        refresh("Esfera añadida")
    }

    fun addCamera() {
        val camera = CameraData(name = "Camera ${project.scene.cameras.size + 1}")
        project.scene.cameras += camera
        selected = "CAMERA:${project.scene.cameras.lastIndex}"
        refresh("Cámara añadida")
    }

    fun addLight() {
        val light = DesktopLight(name = "Point Light ${project.lights.size + 1}")
        project.lights += light
        selected = "LIGHT:${light.id}"
        refresh("Luz añadida")
    }

    fun deleteSelected() {
        when {
            selected.startsWith("NODE:") -> project.scene.nodes.removeAll { it.id == selected.removePrefix("NODE:") }
            selected.startsWith("CAMERA:") -> selected.substringAfter(":").toIntOrNull()?.let { i ->
                if (i in project.scene.cameras.indices) project.scene.cameras.removeAt(i)
            }
            selected.startsWith("LIGHT:") -> project.lights.removeAll { it.id == selected.removePrefix("LIGHT:") }
        }
        selected = project.scene.nodes.firstOrNull()?.let { "NODE:${it.id}" }
            ?: project.scene.cameras.indices.firstOrNull()?.let { "CAMERA:$it" }
            ?: project.lights.firstOrNull()?.let { "LIGHT:${it.id}" }.orEmpty()
        refresh("Elemento eliminado")
    }

    Column(Modifier.fillMaxSize().background(AppBg)) {
        Row(
            Modifier.fillMaxWidth().height(52.dp).background(Panel).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("GEMA", color = Accent, fontWeight = FontWeight.Black, fontSize = 16.sp)
            Text(" ENGINE", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.width(18.dp))
            ToolbarButton("Nuevo", {
                project = createStarterProject()
                selected = "NODE:${project.scene.nodes.first().id}"
                currentFile = null
                status = "Nuevo proyecto"
            })
            ToolbarButton("Abrir", ::open)
            ToolbarButton("Guardar", ::save, primary = true)
            Box(Modifier.width(1.dp).height(24.dp).background(Border))
            Spacer(Modifier.width(8.dp))
            ToolbarButton("+ Cubo", ::addCube)
            ToolbarButton("+ Esfera", ::addSphere)
            ToolbarButton("+ Cámara", ::addCamera)
            ToolbarButton("+ Luz", ::addLight)
            Spacer(Modifier.weight(1f))
            Text("DESKTOP PREVIEW  ·  0.1.0", color = TextMuted, fontSize = 10.sp)
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            Outliner(
                project = project,
                selected = selected,
                onSelect = { selected = it },
                modifier = Modifier.width(238.dp).fillMaxHeight()
            )
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(
                    Modifier.fillMaxWidth().height(36.dp).background(Color(0xff1d222a)).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("VIEWPORT", color = TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    Text("Perspectiva", color = TextMuted, fontSize = 10.sp)
                    Spacer(Modifier.width(12.dp))
                    Text("Arrastra para orbitar · rueda para zoom", color = TextMuted, fontSize = 10.sp)
                }
                SceneViewport(
                    project = project,
                    selected = selected,
                    yaw = orbitYaw,
                    pitch = orbitPitch,
                    zoom = viewportZoom,
                    onOrbit = { dx, dy ->
                        orbitYaw += dx * 0.008f
                        orbitPitch = (orbitPitch + dy * 0.008f).coerceIn(-1.2f, 1.2f)
                    },
                    onZoom = { factor -> viewportZoom = (viewportZoom * factor).coerceIn(0.3f, 4f) },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                TimelinePanel(project.scene, Modifier.fillMaxWidth().height(126.dp))
            }
            Inspector(
                project = project,
                selected = selected,
                onRefresh = { refresh() },
                onDelete = ::deleteSelected,
                modifier = Modifier.width(292.dp).fillMaxHeight()
            )
        }
        Row(
            Modifier.fillMaxWidth().height(25.dp).background(Color(0xff20252d)).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(Accent))
            Spacer(Modifier.width(7.dp))
            Text(status, color = TextMuted, fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            Text("${project.scene.nodes.size} objetos  ·  ${project.scene.cameras.size} cámaras  ·  ${project.lights.size} luces",
                color = TextMuted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun ToolbarButton(label: String, onClick: () -> Unit, primary: Boolean = false) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 2.dp).height(34.dp),
        colors = ButtonDefaults.textButtonColors(
            backgroundColor = if (primary) Color(0xff315d55) else Color.Transparent,
            contentColor = if (primary) Color.White else TextMain
        ),
        shape = RoundedCornerShape(7.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
    ) { Text(label, fontSize = 11.sp) }
}

@Composable
private fun PanelTitle(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().height(38.dp).background(Panel).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
private fun Outliner(project: DesktopProject, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.background(Panel).border(1.dp, Border)) {
        PanelTitle("ESCENA")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) {
            Text("MALLAS Y OBJETOS", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 5.dp))
            project.scene.nodes.forEach { node ->
                OutlinerRow(node.name, "▧", selected == "NODE:${node.id}") { onSelect("NODE:${node.id}") }
            }
            Text("CÁMARAS", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 5.dp))
            project.scene.cameras.forEachIndexed { index, camera ->
                OutlinerRow(camera.name, "◉", selected == "CAMERA:$index") { onSelect("CAMERA:$index") }
            }
            Text("ILUMINACIÓN", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 6.dp, top = 14.dp, bottom = 5.dp))
            project.lights.forEach { light ->
                OutlinerRow(light.name, "✦", selected == "LIGHT:${light.id}") { onSelect("LIGHT:${light.id}") }
            }
            if (project.scene.nodes.isEmpty() && project.scene.cameras.isEmpty() && project.lights.isEmpty()) {
                Text("La escena está vacía", color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(8.dp))
            }
        }
    }
}

@Composable
private fun OutlinerRow(label: String, icon: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(RoundedCornerShape(5.dp))
            .background(if (selected) Color(0xff35554f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, color = if (selected) Accent else TextMuted, fontSize = 12.sp)
        Spacer(Modifier.width(8.dp))
        Text(label, color = if (selected) Color.White else TextMain, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun Inspector(
    project: DesktopProject,
    selected: String,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val node = project.scene.nodes.firstOrNull { selected == "NODE:${it.id}" }
    val cameraIndex = selected.substringAfter(":", "").toIntOrNull()
    val camera = if (selected.startsWith("CAMERA:")) project.scene.cameras.getOrNull(cameraIndex ?: -1) else null
    val light = if (selected.startsWith("LIGHT:")) project.lights.firstOrNull { it.id == selected.removePrefix("LIGHT:") } else null
    val name = node?.name ?: camera?.name ?: light?.name
    val transform = node?.transform ?: camera?.transform ?: light?.let { Transform(position = it.position) }

    Column(modifier.background(Panel).border(1.dp, Border)) {
        PanelTitle("INSPECTOR", trailing = {
            if (name != null) TextButton(onClick = onDelete, contentPadding = PaddingValues(0.dp)) {
                Text("Eliminar", color = Color(0xffff8b83), fontSize = 10.sp)
            }
        })
        if (name == null || transform == null) {
            Text("Selecciona un elemento de la escena.", color = TextMuted, fontSize = 11.sp,
                modifier = Modifier.padding(14.dp))
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                Text("NOMBRE", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                var editName by remember(selected, name) { mutableStateOf(name) }
                OutlinedTextField(
                    value = editName,
                    onValueChange = {
                        editName = it
                        node?.name = it
                        camera?.name = it
                        light?.name = it
                        onRefresh()
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 14.dp)
                )
                Text("TRANSFORMACIÓN", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                TransformGroup(
                    if (light?.kind == "DIRECTIONAL") "Dirección de los rayos" else "Posición",
                    transform.position
                ) { axis, value ->
                    setAxis(transform.position, axis, value)
                    if (light != null) light.position = transform.position.copy()
                    onRefresh()
                }
                if (light == null) {
                    Spacer(Modifier.height(9.dp))
                    TransformGroup("Rotación", transform.rotationEuler) { axis, value ->
                        setAxis(transform.rotationEuler, axis, value)
                        onRefresh()
                    }
                    Spacer(Modifier.height(9.dp))
                    TransformGroup("Escala", transform.scale) { axis, value ->
                        setAxis(transform.scale, axis, value)
                        onRefresh()
                    }
                }
                if (node != null) {
                    Spacer(Modifier.height(16.dp))
                    Text("MATERIAL", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    Text("Rugosidad  ${"%.2f".format(node.material.roughness)}", color = TextMain, fontSize = 10.sp)
                    Slider(node.material.roughness, { node.material.roughness = it; onRefresh() }, valueRange = 0f..1f)
                    Text("Metallic  ${"%.2f".format(node.material.metallic)}", color = TextMain, fontSize = 10.sp)
                    Slider(node.material.metallic, { node.material.metallic = it; onRefresh() }, valueRange = 0f..1f)
                }
                if (light != null) {
                    Spacer(Modifier.height(14.dp))
                    Text("LUZ", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    Text("Tipo: ${light.kind}", color = TextMain, fontSize = 10.sp)
                    TextButton(onClick = {
                        light.kind = if (light.kind == "POINT") "DIRECTIONAL" else "POINT"
                        if (light.kind == "DIRECTIONAL" && kotlin.math.sqrt(light.position.x * light.position.x + light.position.y * light.position.y + light.position.z * light.position.z) < 0.0001f) light.position = Vec3(0f, -1f, 0f)
                        onRefresh()
                    }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text(if (light.kind == "POINT") "Convertir a direccional" else "Convertir a puntual", fontSize = 10.sp)
                    }
                    Text("Intensidad  ${"%.1f".format(light.intensity)}", color = TextMain, fontSize = 10.sp)
                    Slider(light.intensity, { light.intensity = it; onRefresh() }, valueRange = 0f..10f)
                }
                if (camera != null) {
                    Spacer(Modifier.height(14.dp))
                    Text("CÁMARA", color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    Text("Campo de visión  ${camera.fieldOfView.toInt()}°", color = TextMain, fontSize = 10.sp)
                    Slider(camera.fieldOfView, { camera.fieldOfView = it; onRefresh() }, valueRange = 20f..100f)
                }
            }
        }
    }
}

@Composable
private fun TransformGroup(title: String, vector: Vec3, onChange: (Int, Float) -> Unit) {
    Text(title, color = TextMuted, fontSize = 10.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf("X", "Y", "Z").forEachIndexed { axis, label ->
            var value by remember(vector, axis, vector.x, vector.y, vector.z) {
                mutableStateOf("%.2f".format(axisValue(vector, axis)))
            }
            Column(Modifier.weight(1f)) {
                Text(label, color = TextMuted, fontSize = 9.sp)
                OutlinedTextField(
                    value = value,
                    onValueChange = { text ->
                        value = text
                        text.replace(',', '.').toFloatOrNull()?.let { onChange(axis, it) }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 10.sp)
                )
            }
        }
    }
}

private fun axisValue(v: Vec3, axis: Int) = when (axis) { 0 -> v.x; 1 -> v.y; else -> v.z }
private fun setAxis(v: Vec3, axis: Int, value: Float) {
    when (axis) { 0 -> v.x = value; 1 -> v.y = value; else -> v.z = value }
}

@Composable
private fun SceneViewport(
    project: DesktopProject,
    selected: String,
    yaw: Float,
    pitch: Float,
    zoom: Float,
    onOrbit: (Float, Float) -> Unit,
    onZoom: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Canvas(modifier.background(Color(0xff191e26))
        .pointerInput(Unit) {
            detectDragGestures { change, drag ->
                change.consume()
                onOrbit(drag.x, drag.y)
            }
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Scroll) {
                        val delta = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                        if (delta != 0f) onZoom(if (delta > 0f) 0.9f else 1.1f)
                    }
                }
            }
        }) {
        val center = Offset(size.width / 2f, size.height / 2f + 26f)
        val unit = min(size.width, size.height) * 0.105f * zoom
        fun projectPoint(p: Vec3): Pair<Offset, Float> {
            val cy = cos(yaw); val sy = sin(yaw)
            val x1 = p.x * cy - p.z * sy
            val z1 = p.x * sy + p.z * cy
            val cp = cos(pitch); val sp = sin(pitch)
            val y2 = p.y * cp - z1 * sp
            val z2 = p.y * sp + z1 * cp
            val sx = (x1 - z2 * 0.72f) * unit
            val sy2 = (x1 * 0.38f + y2 - z2 * 0.38f) * unit
            return Offset(center.x + sx, center.y - sy2) to z2
        }

        for (i in -12..12) {
            val a = projectPoint(Vec3(i.toFloat(), 0f, -12f)).first
            val b = projectPoint(Vec3(i.toFloat(), 0f, 12f)).first
            val c = projectPoint(Vec3(-12f, 0f, i.toFloat())).first
            val d = projectPoint(Vec3(12f, 0f, i.toFloat())).first
            drawLine(Color(0xff2d3540), a, b, strokeWidth = 1f)
            drawLine(Color(0xff2d3540), c, d, strokeWidth = 1f)
        }
        val origin = projectPoint(Vec3()).first
        drawLine(Color(0xffd66c6c), origin, projectPoint(Vec3(2f, 0f, 0f)).first, 2f)
        drawLine(Color(0xff79b98c), origin, projectPoint(Vec3(0f, 2f, 0f)).first, 2f)
        drawLine(Color(0xff6c9ed6), origin, projectPoint(Vec3(0f, 0f, 2f)).first, 2f)

        data class Face(val points: List<Offset>, val depth: Float, val color: Color, val selected: Boolean)
        val faces = mutableListOf<Face>()
        project.scene.nodes.forEach { node ->
            val mesh = node.mesh ?: return@forEach
            val projected = mesh.positions.map { local ->
                val rotated = rotateEuler(local, node.transform.rotationEuler)
                projectPoint(Vec3(
                    rotated.x * node.transform.scale.x + node.transform.position.x,
                    rotated.y * node.transform.scale.y + node.transform.position.y,
                    rotated.z * node.transform.scale.z + node.transform.position.z
                ))
            }
            val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
            for (i in indices.indices step 3) {
                if (i + 2 >= indices.size) break
                val ia = indices[i]; val ib = indices[i + 1]; val ic = indices[i + 2]
                if (ia !in projected.indices || ib !in projected.indices || ic !in projected.indices) continue
                val pa = projected[ia]; val pb = projected[ib]; val pc = projected[ic]
                val depth = (pa.second + pb.second + pc.second) / 3f
                val base = node.material.baseColor
                val brightness = (0.48f + (0.52f * abs(depth + 1.5f).coerceIn(0f, 3f) / 3f)).coerceIn(0.42f, 1f)
                val color = Color(
                    (base.x * brightness).coerceIn(0f, 1f),
                    (base.y * brightness).coerceIn(0f, 1f),
                    (base.z * brightness).coerceIn(0f, 1f),
                    node.material.baseColorAlpha
                )
                faces += Face(listOf(pa.first, pb.first, pc.first), depth, color, selected == "NODE:${node.id}")
            }
        }
        faces.sortedByDescending { it.depth }.forEach { face ->
            val path = Path().apply {
                moveTo(face.points[0].x, face.points[0].y)
                lineTo(face.points[1].x, face.points[1].y)
                lineTo(face.points[2].x, face.points[2].y)
                close()
            }
            drawPath(path, face.color)
            drawPath(path, if (face.selected) Accent else Color(0xff10151b), style = Stroke(if (face.selected) 2f else 0.8f))
        }
        project.lights.forEach { light ->
            val p = projectPoint(light.position).first
            drawCircle(Color(0xffffd27a), 7f, p)
            drawCircle(Color(0xff302b20), 7f, p, style = Stroke(1.5f))
        }
        project.scene.cameras.forEach { camera ->
            val p = projectPoint(camera.transform.position).first
            drawCircle(Color(0xff83b8ff), 6f, p)
            drawCircle(Color(0xff1b2634), 6f, p, style = Stroke(1.5f))
        }
        drawCircle(Color(0xffaeb9c6), 2.5f, origin)
    }
}

@Composable
private fun TimelinePanel(scene: SceneDocument, modifier: Modifier = Modifier) {
    Column(modifier.background(Panel).border(1.dp, Border)) {
        PanelTitle("TIMELINE")
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("00:00", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(12.dp))
            Text("24 FPS", color = TextMuted, fontSize = 9.sp)
            Spacer(Modifier.weight(1f))
            Text("${scene.animations.size} clips", color = TextMuted, fontSize = 9.sp)
        }
        Row(Modifier.fillMaxWidth().weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            (0..120 step 5).forEach { frame ->
                Column(Modifier.width(48.dp)) {
                    Text(frame.toString(), color = TextMuted, fontSize = 9.sp)
                    Spacer(Modifier.height(7.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Border))
                }
            }
        }
        if (scene.animations.isNotEmpty()) {
            Text(scene.animations.joinToString("   ·   ") { it.name }, color = TextMain, fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
        }
    }
}

private fun createStarterProject(): DesktopProject {
    val scene = SceneDocument(name = "Mi primer proyecto")
    scene.nodes += SceneNode(
        id = UUID.randomUUID().toString(),
        name = "Cube",
        mesh = cubeMesh(),
        material = MaterialData(name = "Default", baseColor = Vec3(0.24f, 0.62f, 0.56f), roughness = 0.42f)
    )
    scene.cameras += CameraData()
    return DesktopProject(scene, mutableListOf(DesktopLight(name = "Key Light")))
}

private fun cubeMesh(): MeshData {
    val p = mutableListOf(
        Vec3(-1f,-1f,-1f), Vec3(1f,-1f,-1f), Vec3(1f,1f,-1f), Vec3(-1f,1f,-1f),
        Vec3(-1f,-1f,1f), Vec3(1f,-1f,1f), Vec3(1f,1f,1f), Vec3(-1f,1f,1f)
    )
    val i = mutableListOf(
        0,2,1, 0,3,2, 4,5,6, 4,6,7,
        0,1,5, 0,5,4, 3,7,6, 3,6,2,
        0,4,7, 0,7,3, 1,2,6, 1,6,5
    )
    return MeshData(positions = p, triangleIndices = i)
}

private fun sphereMesh(rings: Int = 14, sectors: Int = 20): MeshData {
    val positions = mutableListOf<Vec3>()
    val indices = mutableListOf<Int>()
    for (r in 0..rings) {
        val v = r.toFloat() / rings
        val phi = PI * v
        for (s in 0..sectors) {
            val theta = 2.0 * PI * s / sectors
            positions += Vec3(
                (sin(phi) * cos(theta)).toFloat(),
                cos(phi).toFloat(),
                (sin(phi) * sin(theta)).toFloat()
            )
        }
    }
    for (r in 0 until rings) for (s in 0 until sectors) {
        val a = r * (sectors + 1) + s
        val b = a + sectors + 1
        indices += listOf(a, b, a + 1, b, b + 1, a + 1)
    }
    return MeshData(positions = positions, triangleIndices = indices)
}

private fun rotateEuler(v: Vec3, r: Vec3): Vec3 {
    val x = Math.toRadians(r.x.toDouble())
    val y = Math.toRadians(r.y.toDouble())
    val z = Math.toRadians(r.z.toDouble())
    val y1 = v.y * cos(x).toFloat() - v.z * sin(x).toFloat()
    val z1 = v.y * sin(x).toFloat() + v.z * cos(x).toFloat()
    val x2 = v.x * cos(y).toFloat() + z1 * sin(y).toFloat()
    val z2 = -v.x * sin(y).toFloat() + z1 * cos(y).toFloat()
    return Vec3(
        x2 * cos(z).toFloat() - y1 * sin(z).toFloat(),
        x2 * sin(z).toFloat() + y1 * cos(z).toFloat(),
        z2
    )
}
