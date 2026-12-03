package com.gema.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** Core scene types shared by the editor, renderer and file codecs. */
data class Vec3(var x: Float = 0f, var y: Float = 0f, var z: Float = 0f) {
    operator fun plus(other: Vec3) = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(value: Float) = Vec3(x * value, y * value, z * value)
}

data class Vec2(var x: Float = 0f, var y: Float = 0f)

data class Vec4(var x: Float = 0f, var y: Float = 0f, var z: Float = 0f, var w: Float = 0f)

/** Shared quaternion math. The editor stores Euler values in the Rx * Ry * Rz convention. */
object RotationMath {
    fun eulerToQuaternion(rotation:Vec3):Vec4 {
        val x=Math.toRadians(rotation.x.toDouble())/2.0
        val y=Math.toRadians(rotation.y.toDouble())/2.0
        val z=Math.toRadians(rotation.z.toDouble())/2.0
        val cx=kotlin.math.cos(x);val sx=kotlin.math.sin(x)
        val cy=kotlin.math.cos(y);val sy=kotlin.math.sin(y)
        val cz=kotlin.math.cos(z);val sz=kotlin.math.sin(z)
        return Vec4(
            (sx*cy*cz-cx*sy*sz).toFloat(),
            (cx*sy*cz+sx*cy*sz).toFloat(),
            (cx*cy*sz-sx*sy*cz).toFloat(),
            (cx*cy*cz+sx*sy*sz).toFloat()
        )
    }

    fun quaternionToEuler(value:Vec4):Vec3 {
        val length=kotlin.math.sqrt(value.x*value.x+value.y*value.y+value.z*value.z+value.w*value.w)
            .coerceAtLeast(0.000001f)
        val x=value.x/length;val y=value.y/length;val z=value.z/length;val w=value.w/length
        val r00=1f-2f*(y*y+z*z)
        val r01=2f*(x*y-z*w)
        val r02=2f*(x*z+y*w)
        val r10=2f*(x*y+z*w)
        val r11=1f-2f*(x*x+z*z)
        val r12=2f*(y*z-x*w)
        val angleY=kotlin.math.asin(r02.coerceIn(-1f,1f))
        val cosY=kotlin.math.cos(angleY)
        val angleX:Float
        val angleZ:Float
        if(kotlin.math.abs(cosY)>0.00001f) {
            angleX=kotlin.math.atan2(-r12,1f-2f*(x*x+y*y))
            angleZ=kotlin.math.atan2(-r01,r00)
        } else {
            angleX=(if(r02>=0f) 1f else -1f)*kotlin.math.atan2(r10,r11)
            angleZ=0f
        }
        val degrees=180f/Math.PI.toFloat()
        return Vec3(angleX*degrees,angleY*degrees,angleZ*degrees)
    }

    fun slerp(first:Vec4,second:Vec4,t:Float):Vec4 {
        val a=normalize(first)
        var b=normalize(second)
        var cosine=a.x*b.x+a.y*b.y+a.z*b.z+a.w*b.w
        if(cosine<0f) {
            b=Vec4(-b.x,-b.y,-b.z,-b.w)
            cosine=-cosine
        }
        val amount=t.coerceIn(0f,1f)
        if(cosine>0.9995f) {
            return normalize(Vec4(
                a.x+(b.x-a.x)*amount,
                a.y+(b.y-a.y)*amount,
                a.z+(b.z-a.z)*amount,
                a.w+(b.w-a.w)*amount
            ))
        }
        val angle=kotlin.math.acos(cosine.coerceIn(-1f,1f))
        val sinAngle=kotlin.math.sin(angle).coerceAtLeast(0.000001f)
        val wa=kotlin.math.sin((1f-amount)*angle)/sinAngle
        val wb=kotlin.math.sin(amount*angle)/sinAngle
        return normalize(Vec4(
            a.x*wa+b.x*wb,a.y*wa+b.y*wb,a.z*wa+b.z*wb,a.w*wa+b.w*wb
        ))
    }

    private fun normalize(value:Vec4):Vec4 {
        val length=kotlin.math.sqrt(value.x*value.x+value.y*value.y+value.z*value.z+value.w*value.w)
            .coerceAtLeast(0.000001f)
        return Vec4(value.x/length,value.y/length,value.z/length,value.w/length)
    }
}

data class Transform(
    var position: Vec3 = Vec3(),
    var rotationEuler: Vec3 = Vec3(),
    var scale: Vec3 = Vec3(1f, 1f, 1f)
)

data class MeshData(
    val positions: MutableList<Vec3> = mutableListOf(),
    val triangleIndices: MutableList<Int> = mutableListOf(),
    val normals: MutableList<Vec3> = mutableListOf(),
    val texCoords0: MutableList<Vec2> = mutableListOf(),
    val tangents0: MutableList<Vec4> = mutableListOf(),
    val joints0: MutableList<IntArray> = mutableListOf(),
    val weights0: MutableList<Vec4> = mutableListOf()
)

data class MaterialData(
    var name: String = "Default",
    var baseColor: Vec3 = Vec3(0.7f, 0.7f, 0.7f),
    var roughness: Float = 0.7f,
    var metallic: Float = 0f,
    var baseColorTextureUri: String? = null,
    var normalTextureUri: String? = null,
    var metallicRoughnessTextureUri: String? = null,
    var occlusionTextureUri: String? = null,
    var occlusionStrength: Float = 1f,
    var emissiveTextureUri: String? = null,
    var normalScale: Float = 1f,
    var emissiveColor: Vec3 = Vec3(),
    var alphaMode: String = "OPAQUE",
    var alphaCutoff: Float = 0.5f,
    var baseColorAlpha: Float = 1f
)

data class CameraData(
    var name: String = "Camera",
    var transform: Transform = Transform(position = Vec3(0f, 2f, 6f)),
    var fieldOfView: Float = 50f,
    var nearClip: Float = 0.1f,
    var farClip: Float = 1000f
)

data class PhysicsCollider(
    var name: String = "Collider",
    var shape: String = "BOX",
    var center: Vec3 = Vec3(),
    var size: Vec3 = Vec3(1f, 1f, 1f),
    var rotationEuler: Vec3 = Vec3(),
    var radius: Float = 0.5f,
    var height: Float = 1.8f,
    var enabled: Boolean = true,
    var isTrigger: Boolean = false
)

data class PhysicsBody(
    var mass: Float = 1f,
    var useGravity: Boolean = true,
    var isStatic: Boolean = false,
    var velocity: Vec3 = Vec3(),
    var restitution: Float = 0.15f,
    var collisionShape: String = "BOX",
    var colliderRadius: Float = 0.5f,
    var friction: Float = 0.45f,
    var bodyType: String = "DYNAMIC",
    var colliders: MutableList<PhysicsCollider> = mutableListOf(),
    var colliderCenter: Vec3 = Vec3(),
    var colliderSize: Vec3 = Vec3(1f, 1f, 1f),
    var colliderHeight: Float = 1.8f,
    var angularVelocity: Vec3 = Vec3(),
    var linearDamping: Float = 0.02f,
    var angularDamping: Float = 0.08f,
    var collisionLayer: Int = 1,
    var collisionMask: Int = -1,
    var gravityScale: Float = 1f
)

data class SoftBodySettings(
    var enabled: Boolean = true,
    var stiffness: Float = 0.88f,
    var damping: Float = 0.035f,
    var gravityScale: Float = 1f,
    var solverIterations: Int = 8,
    var windDirection: Vec3 = Vec3(0f, 0f, 1f),
    var windStrength: Float = 0f,
    var bending: Float = 0.18f,
    val pinnedVertices: MutableList<Int> = mutableListOf(),
    val restPositions: MutableList<Vec3> = mutableListOf(),
    val previousPositions: MutableList<Vec3> = mutableListOf(),
    val edgePairs: MutableList<Pair<Int, Int>> = mutableListOf(),
    val restLengths: MutableList<Float> = mutableListOf(),
    val bendEdgePairs: MutableList<Pair<Int, Int>> = mutableListOf(),
    val bendRestLengths: MutableList<Float> = mutableListOf(),
    var topologySignature: Int = 0
)

data class SceneNode(
    var id: String,
    var name: String,
    var transform: Transform = Transform(),
    var mesh: MeshData? = null,
    var material: MaterialData = MaterialData(),
    var physics: PhysicsBody? = null,
    var parentId: String? = null,
    var softBody: SoftBodySettings? = null
)

data class TransformKeyframe(
    val time:Float,
    val position:Vec3,
    val rotation:Vec3,
    val scale:Vec3,
    val rotationQuaternion:Vec4? = null
)

data class AnimationTrack(
    val nodeId: String,
    val keys: MutableList<TransformKeyframe> = mutableListOf(),
    var positionInterpolation: String = "LINEAR",
    var rotationInterpolation: String = "LINEAR",
    var scaleInterpolation: String = "LINEAR"
)

data class AnimationClip(
    var name: String = "Animation",
    var duration: Float = 5f,
    val tracks: MutableList<AnimationTrack> = mutableListOf()
)

data class PhysicsJoint(
    var id: String = "",
    var name: String = "Joint",
    var type: String = "DISTANCE",
    var bodyAId: String = "",
    var bodyBId: String = "",
    var localAnchorA: Vec3 = Vec3(),
    var localAnchorB: Vec3 = Vec3(),
    var restLength: Float = 1f,
    var stiffness: Float = 35f,
    var damping: Float = 4f,
    var enabled: Boolean = true
)

data class SceneDocument(
    var name: String = "Untitled",
    val nodes: MutableList<SceneNode> = mutableListOf(),
    val cameras: MutableList<CameraData> = mutableListOf(),
    val animations: MutableList<AnimationClip> = mutableListOf(),
    val physicsJoints: MutableList<PhysicsJoint> = mutableListOf()
)

/** Deterministic, versioned .gme scene document codec. */
object GmeCodec {
    private const val FORMAT_VERSION = 1

    fun encode(scene: SceneDocument): String {
        val root = JSONObject()
            .put("format", "GEMA_SCENE")
            .put("version", FORMAT_VERSION)
            .put("name", scene.name)
        val nodes = JSONArray()
        scene.nodes.forEach { node ->
            val item = JSONObject()
                .put("id", node.id)
                .put("name", node.name)
                .put("parentId", node.parentId)
                .put("transform", transformToJson(node.transform))
                .put("material", JSONObject()
                    .put("name", node.material.name)
                    .put("color", vecToJson(node.material.baseColor))
                    .put("roughness", node.material.roughness.toDouble())
                    .put("metallic", node.material.metallic.toDouble())
                    .put("baseColorTexture", node.material.baseColorTextureUri)
                    .put("normalTexture", node.material.normalTextureUri)
                    .put("metallicRoughnessTexture", node.material.metallicRoughnessTextureUri)
                    .put("occlusionTexture", node.material.occlusionTextureUri)
                    .put("occlusionStrength",node.material.occlusionStrength.toDouble())
                    .put("emissiveTexture", node.material.emissiveTextureUri)
                    .put("normalScale", node.material.normalScale.toDouble())
                    .put("emissive", vecToJson(node.material.emissiveColor))
                    .put("alphaMode", node.material.alphaMode)
                    .put("alphaCutoff", node.material.alphaCutoff.toDouble())
                    .put("baseColorAlpha", node.material.baseColorAlpha.toDouble()))
                .put("parentId", node.parentId)
            node.physics?.let { body ->
                val colliders = JSONArray()
                body.colliders.forEach { collider ->
                    colliders.put(JSONObject()
                        .put("name", collider.name)
                        .put("shape", collider.shape)
                        .put("center", vecToJson(collider.center))
                        .put("size", vecToJson(collider.size))
                        .put("rotation", vecToJson(collider.rotationEuler))
                        .put("radius", collider.radius.toDouble())
                        .put("height", collider.height.toDouble())
                        .put("enabled", collider.enabled)
                        .put("trigger", collider.isTrigger))
                }
                item.put("physics", JSONObject()
                    .put("mass", body.mass.toDouble())
                    .put("gravity", body.useGravity)
                    .put("static", body.isStatic)
                    .put("velocity", vecToJson(body.velocity))
                    .put("restitution", body.restitution.toDouble())
                    .put("collisionShape", body.collisionShape)
                    .put("colliderRadius", body.colliderRadius.toDouble())
                    .put("friction", body.friction.toDouble())
                    .put("bodyType", body.bodyType)
                    .put("colliders", colliders)
                    .put("colliderCenter", vecToJson(body.colliderCenter))
                    .put("colliderSize", vecToJson(body.colliderSize))
                    .put("colliderHeight", body.colliderHeight.toDouble())
                    .put("angularVelocity", vecToJson(body.angularVelocity))
                    .put("linearDamping", body.linearDamping.toDouble())
                    .put("angularDamping", body.angularDamping.toDouble())
                    .put("collisionLayer", body.collisionLayer)
                    .put("collisionMask", body.collisionMask)
                    .put("gravityScale", body.gravityScale.toDouble()))
            }
            node.softBody?.let { soft ->
                val pins = JSONArray()
                soft.pinnedVertices.forEach { pins.put(it) }
                val restPositions = JSONArray()
                soft.restPositions.forEach { restPositions.put(vecToJson(it)) }
                item.put("softBody", JSONObject()
                    .put("enabled", soft.enabled)
                    .put("stiffness", soft.stiffness.toDouble())
                    .put("damping", soft.damping.toDouble())
                    .put("gravityScale", soft.gravityScale.toDouble())
                    .put("solverIterations", soft.solverIterations)
                    .put("windDirection", vecToJson(soft.windDirection))
                    .put("windStrength", soft.windStrength.toDouble())
                    .put("bending", soft.bending.toDouble())
                    .put("pinnedVertices", pins)
                    .put("restPositions", restPositions))
            }
            node.mesh?.let { mesh ->
                val vertices = JSONArray()
                mesh.positions.forEach { vertices.put(vecToJson(it)) }
                val indices = JSONArray()
                mesh.triangleIndices.forEach { indices.put(it) }
                val normals = JSONArray()
                mesh.normals.forEach { normals.put(vecToJson(it)) }
                val uvs = JSONArray()
                mesh.texCoords0.forEach { uvs.put(JSONObject().put("x", it.x.toDouble()).put("y", it.y.toDouble())) }
                val tangents = JSONArray()
                mesh.tangents0.forEach { values -> tangents.put(JSONObject()
                    .put("x",values.x.toDouble()).put("y",values.y.toDouble())
                    .put("z",values.z.toDouble()).put("w",values.w.toDouble())) }
                val joints = JSONArray()
                mesh.joints0.forEach { values -> joints.put(JSONArray().also { arr -> values.forEach { arr.put(it) } }) }
                val weights = JSONArray()
                mesh.weights0.forEach { values -> weights.put(JSONObject()
                    .put("x", values.x.toDouble()).put("y", values.y.toDouble())
                    .put("z", values.z.toDouble()).put("w", values.w.toDouble())) }
                item.put("mesh", JSONObject().put("positions", vertices).put("indices", indices)
                    .put("normals", normals).put("texCoords0", uvs).put("tangents0",tangents).put("joints0", joints).put("weights0", weights))
            }
            nodes.put(item)
        }
        root.put("nodes", nodes)
        val physicsJoints = JSONArray()
        scene.physicsJoints.forEach { joint ->
            physicsJoints.put(JSONObject()
                .put("id", joint.id)
                .put("name", joint.name)
                .put("type", joint.type)
                .put("bodyAId", joint.bodyAId)
                .put("bodyBId", joint.bodyBId)
                .put("localAnchorA", vecToJson(joint.localAnchorA))
                .put("localAnchorB", vecToJson(joint.localAnchorB))
                .put("restLength", joint.restLength.toDouble())
                .put("stiffness", joint.stiffness.toDouble())
                .put("damping", joint.damping.toDouble())
                .put("enabled", joint.enabled))
        }
        root.put("physicsJoints", physicsJoints)
        val cameras = JSONArray()
        scene.cameras.forEach { camera ->
            cameras.put(JSONObject().put("name", camera.name)
                .put("transform", transformToJson(camera.transform))
                .put("fov", camera.fieldOfView.toDouble())
                .put("near", camera.nearClip.toDouble())
                .put("far", camera.farClip.toDouble()))
        }
        root.put("cameras", cameras)
        val clips = JSONArray()
        scene.animations.forEach { clip ->
            val clipJson = JSONObject().put("name", clip.name).put("duration", clip.duration.toDouble())
            val tracks = JSONArray()
            clip.tracks.forEach { track ->
                val keys = JSONArray()
                track.keys.forEach { key ->
                    val keyJson=JSONObject().put("time",key.time.toDouble())
                        .put("position",vecToJson(key.position))
                        .put("rotation",vecToJson(key.rotation))
                        .put("scale",vecToJson(key.scale))
                    key.rotationQuaternion?.let { keyJson.put("rotationQuaternion",vec4ToJson(it)) }
                    keys.put(keyJson)
                }
                tracks.put(JSONObject()
                    .put("nodeId", track.nodeId)
                    .put("positionInterpolation",track.positionInterpolation)
                    .put("rotationInterpolation",track.rotationInterpolation)
                    .put("scaleInterpolation",track.scaleInterpolation)
                    .put("keys", keys))
            }
            clipJson.put("tracks", tracks)
            clips.put(clipJson)
        }
        root.put("animations", clips)
        return root.toString(2)
    }

    fun decode(source: String): SceneDocument {
        val root = JSONObject(source)
        require(root.optString("format") == "GEMA_SCENE") { "Not a Gema scene file" }
        require(root.optInt("version", -1) in 1..FORMAT_VERSION) { "Unsupported GME version" }
        val scene = SceneDocument(name = root.optString("name", "Untitled"))
        val nodes = root.optJSONArray("nodes") ?: JSONArray()
        for (i in 0 until nodes.length()) {
            val item = nodes.getJSONObject(i)
            val node = SceneNode(
                id = item.optString("id", "node-$i"),
                name = item.optString("name", "Object $i"),
                transform = transformFromJson(item.optJSONObject("transform") ?: JSONObject()),
                parentId = item.optString("parentId").takeIf { it.isNotBlank() && it != "null" }
            )
            item.optJSONObject("material")?.let { m ->
                node.material = MaterialData(
                    name = m.optString("name", "Default"),
                    baseColor = vecFromJson(m.optJSONObject("color")),
                    roughness = m.optDouble("roughness", 0.7).toFloat(),
                    metallic = m.optDouble("metallic", 0.0).toFloat(),
                    baseColorTextureUri = m.optString("baseColorTexture").takeIf { it.isNotBlank() && it != "null" },
                    normalTextureUri = m.optString("normalTexture").takeIf { it.isNotBlank() && it != "null" },
                    metallicRoughnessTextureUri = m.optString("metallicRoughnessTexture").takeIf { it.isNotBlank() && it != "null" },
                    occlusionTextureUri = m.optString("occlusionTexture").takeIf { it.isNotBlank() && it != "null" },
                    occlusionStrength = m.optDouble("occlusionStrength",1.0).toFloat().coerceIn(0f,1f),
                    emissiveTextureUri = m.optString("emissiveTexture").takeIf { it.isNotBlank() && it != "null" },
                    normalScale = m.optDouble("normalScale",1.0).toFloat(),
                    emissiveColor = vecFromJson(m.optJSONObject("emissive")),
                    alphaMode = m.optString("alphaMode", "OPAQUE"),
                    alphaCutoff = m.optDouble("alphaCutoff", 0.5).toFloat(),
                    baseColorAlpha = m.optDouble("baseColorAlpha", 1.0).toFloat().coerceIn(0f,1f)
                )
            }
            item.optJSONObject("physics")?.let { p ->
                val collidersJson = p.optJSONArray("colliders") ?: JSONArray()
                val colliders = mutableListOf<PhysicsCollider>()
                for (colliderIndex in 0 until collidersJson.length()) {
                    val value = collidersJson.optJSONObject(colliderIndex) ?: continue
                    colliders.add(PhysicsCollider(
                        name = value.optString("name", "Collider " + (colliderIndex + 1)),
                        shape = value.optString("shape", "BOX").uppercase(),
                        center = vecFromJson(value.optJSONObject("center")),
                        size = value.optJSONObject("size")?.let { vecFromJson(it) } ?: Vec3(1f, 1f, 1f),
                        rotationEuler = value.optJSONObject("rotation")?.let { vecFromJson(it) } ?: Vec3(),
                        radius = value.optDouble("radius", 0.5).toFloat().coerceIn(0.01f, 1000f),
                        height = value.optDouble("height", 1.8).toFloat().coerceAtLeast(0.02f),
                        enabled = value.optBoolean("enabled", true),
                        isTrigger = value.optBoolean("trigger", false)
                    ))
                }
                node.physics = PhysicsBody(
                    mass = max(0.001f, p.optDouble("mass", 1.0).toFloat()),
                    useGravity = p.optBoolean("gravity", true),
                    isStatic = p.optBoolean("static", false),
                    velocity = vecFromJson(p.optJSONObject("velocity")),
                    restitution = p.optDouble("restitution", 0.15).toFloat().coerceIn(0f, 1f),
                    collisionShape = p.optString("collisionShape", "BOX").uppercase(),
                    colliderRadius = p.optDouble("colliderRadius", 0.5).toFloat().coerceIn(0.01f, 1000f),
                    friction = p.optDouble("friction", 0.45).toFloat().coerceIn(0f, 1f),
                    bodyType = p.optString("bodyType", if (p.optBoolean("static", false)) "STATIC" else "DYNAMIC").uppercase(),
                    colliders = colliders,
                    colliderCenter = p.optJSONObject("colliderCenter")?.let { vecFromJson(it) } ?: Vec3(),
                    colliderSize = p.optJSONObject("colliderSize")?.let { vecFromJson(it) } ?: Vec3(1f, 1f, 1f),
                    colliderHeight = p.optDouble("colliderHeight", 1.8).toFloat().coerceAtLeast(0.02f),
                    angularVelocity = vecFromJson(p.optJSONObject("angularVelocity")),
                    linearDamping = p.optDouble("linearDamping", 0.02).toFloat().coerceAtLeast(0f),
                    angularDamping = p.optDouble("angularDamping", 0.08).toFloat().coerceAtLeast(0f),
                    collisionLayer = p.optInt("collisionLayer", 1),
                    collisionMask = p.optInt("collisionMask", -1),
                    gravityScale = p.optDouble("gravityScale", 1.0).toFloat().coerceIn(0f, 5f)
                )
            }
            item.optJSONObject("mesh")?.let { m ->
                val mesh = MeshData()
                val vertices = m.optJSONArray("positions") ?: JSONArray()
                for (v in 0 until vertices.length()) mesh.positions.add(vecFromJson(vertices.optJSONObject(v)))
                val indices = m.optJSONArray("indices") ?: JSONArray()
                for (v in 0 until indices.length()) mesh.triangleIndices.add(indices.getInt(v))
                val normals = m.optJSONArray("normals") ?: JSONArray()
                for (v in 0 until normals.length()) mesh.normals.add(vecFromJson(normals.optJSONObject(v)))
                val uvs = m.optJSONArray("texCoords0") ?: JSONArray()
                for (v in 0 until uvs.length()) {
                    val uv = uvs.optJSONObject(v) ?: JSONObject()
                    mesh.texCoords0.add(Vec2(uv.optDouble("x").toFloat(), uv.optDouble("y").toFloat()))
                }
                val tangents = m.optJSONArray("tangents0") ?: JSONArray()
                for (v in 0 until tangents.length()) {
                    val tangent=tangents.optJSONObject(v) ?: JSONObject()
                    mesh.tangents0.add(Vec4(tangent.optDouble("x").toFloat(),tangent.optDouble("y").toFloat(),
                        tangent.optDouble("z").toFloat(),tangent.optDouble("w",1.0).toFloat()))
                }
                val joints = m.optJSONArray("joints0") ?: JSONArray()
                for (v in 0 until joints.length()) {
                    val arr = joints.optJSONArray(v) ?: JSONArray()
                    mesh.joints0.add(IntArray(arr.length()) { index -> arr.optInt(index) })
                }
                val weights = m.optJSONArray("weights0") ?: JSONArray()
                for (v in 0 until weights.length()) {
                    val weight = weights.optJSONObject(v) ?: JSONObject()
                    mesh.weights0.add(Vec4(weight.optDouble("x").toFloat(), weight.optDouble("y").toFloat(),
                        weight.optDouble("z").toFloat(), weight.optDouble("w").toFloat()))
                }
                node.mesh = mesh
            }
            item.optJSONObject("softBody")?.let { soft ->
                val pinsJson = soft.optJSONArray("pinnedVertices") ?: JSONArray()
                val pins = mutableListOf<Int>()
                for (pinIndex in 0 until pinsJson.length()) {
                    val pin = pinsJson.optInt(pinIndex, -1)
                    if (pin >= 0) pins.add(pin)
                }
                val restJson = soft.optJSONArray("restPositions") ?: JSONArray()
                val rest = mutableListOf<Vec3>()
                for (positionIndex in 0 until restJson.length()) {
                    rest.add(vecFromJson(restJson.optJSONObject(positionIndex)))
                }
                node.softBody = SoftBodySettings(
                    enabled = soft.optBoolean("enabled", true),
                    stiffness = soft.optDouble("stiffness", 0.88).toFloat().coerceIn(0f, 1f),
                    damping = soft.optDouble("damping", 0.035).toFloat().coerceIn(0f, 1f),
                    gravityScale = soft.optDouble("gravityScale", 1.0).toFloat().coerceIn(-5f, 5f),
                    solverIterations = soft.optInt("solverIterations", 8).coerceIn(1, 24),
                    windDirection = soft.optJSONObject("windDirection")?.let { vecFromJson(it) } ?: Vec3(0f,0f,1f),
                    windStrength = soft.optDouble("windStrength", 0.0).toFloat().coerceIn(0f, 50f),
                    bending = soft.optDouble("bending", 0.18).toFloat().coerceIn(0f, 1f),
                    pinnedVertices = pins,
                    restPositions = rest,
                    previousPositions = node.mesh?.positions?.map { it.copy() }?.toMutableList() ?: mutableListOf()
                )
            }
            scene.nodes.add(node)
        }
        val physicsJoints = root.optJSONArray("physicsJoints") ?: JSONArray()
        for (index in 0 until physicsJoints.length()) {
            val joint = physicsJoints.optJSONObject(index) ?: continue
            scene.physicsJoints.add(PhysicsJoint(
                id = joint.optString("id", "joint-" + index),
                name = joint.optString("name", "Joint " + (index + 1)),
                type = joint.optString("type", "DISTANCE").uppercase(),
                bodyAId = joint.optString("bodyAId"),
                bodyBId = joint.optString("bodyBId"),
                localAnchorA = joint.optJSONObject("localAnchorA")?.let { vecFromJson(it) } ?: Vec3(),
                localAnchorB = joint.optJSONObject("localAnchorB")?.let { vecFromJson(it) } ?: Vec3(),
                restLength = joint.optDouble("restLength", 1.0).toFloat().coerceAtLeast(0f),
                stiffness = joint.optDouble("stiffness", 35.0).toFloat().coerceAtLeast(0f),
                damping = joint.optDouble("damping", 4.0).toFloat().coerceAtLeast(0f),
                enabled = joint.optBoolean("enabled", true)
            ))
        }
        val cameras = root.optJSONArray("cameras") ?: JSONArray()
        for (i in 0 until cameras.length()) {
            val c = cameras.getJSONObject(i)
            scene.cameras.add(CameraData(
                name = c.optString("name", "Camera"),
                transform = transformFromJson(c.optJSONObject("transform") ?: JSONObject()),
                fieldOfView = c.optDouble("fov", 50.0).toFloat().coerceIn(1f, 179f),
                nearClip = c.optDouble("near", 0.1).toFloat(),
                farClip = c.optDouble("far", 1000.0).toFloat()
            ))
        }
        val clips = root.optJSONArray("animations") ?: JSONArray()
        for (i in 0 until clips.length()) {
            val clipJson = clips.getJSONObject(i)
            val clip = AnimationClip(
                name = clipJson.optString("name", "Animation"),
                duration = clipJson.optDouble("duration", 5.0).toFloat().coerceAtLeast(0f)
            )
            val tracks = clipJson.optJSONArray("tracks") ?: JSONArray()
            for (t in 0 until tracks.length()) {
                val trackJson = tracks.getJSONObject(t)
                val track = AnimationTrack(
                    nodeId = trackJson.optString("nodeId"),
                    positionInterpolation=trackJson.optString("positionInterpolation","LINEAR"),
                    rotationInterpolation=trackJson.optString("rotationInterpolation","LINEAR"),
                    scaleInterpolation=trackJson.optString("scaleInterpolation","LINEAR")
                )
                val keys = trackJson.optJSONArray("keys") ?: JSONArray()
                for (k in 0 until keys.length()) {
                    val key = keys.getJSONObject(k)
                    track.keys.add(TransformKeyframe(
                        time=key.optDouble("time",0.0).toFloat(),
                        position=vecFromJson(key.optJSONObject("position")),
                        rotation=vecFromJson(key.optJSONObject("rotation")),
                        scale=key.optJSONObject("scale")?.let { vecFromJson(it) } ?: Vec3(1f,1f,1f),
                        rotationQuaternion=key.optJSONObject("rotationQuaternion")?.let { vec4FromJson(it) }
                    ))
                }
                clip.tracks.add(track)
            }
            scene.animations.add(clip)
        }
        return scene
    }

    private fun vecToJson(v: Vec3) = JSONObject().put("x", v.x.toDouble()).put("y", v.y.toDouble()).put("z", v.z.toDouble())
    private fun vecFromJson(o: JSONObject?) = Vec3(
        o?.optDouble("x", 0.0)?.toFloat() ?: 0f,
        o?.optDouble("y", 0.0)?.toFloat() ?: 0f,
        o?.optDouble("z", 0.0)?.toFloat() ?: 0f
    )
    private fun vec4ToJson(v:Vec4)=JSONObject()
        .put("x",v.x.toDouble()).put("y",v.y.toDouble())
        .put("z",v.z.toDouble()).put("w",v.w.toDouble())
    private fun vec4FromJson(o:JSONObject?)=Vec4(
        o?.optDouble("x",0.0)?.toFloat() ?: 0f,
        o?.optDouble("y",0.0)?.toFloat() ?: 0f,
        o?.optDouble("z",0.0)?.toFloat() ?: 0f,
        o?.optDouble("w",1.0)?.toFloat() ?: 1f
    )
    private fun transformToJson(t: Transform) = JSONObject()
        .put("position", vecToJson(t.position))
        .put("rotation", vecToJson(t.rotationEuler))
        .put("scale", vecToJson(t.scale))
    private fun transformFromJson(o: JSONObject) = Transform(
        vecFromJson(o.optJSONObject("position")),
        vecFromJson(o.optJSONObject("rotation")),
        o.optJSONObject("scale")?.let { vecFromJson(it) } ?: Vec3(1f, 1f, 1f)
    )
}

/**
 * Fixed-step rigid-body world with independent compound colliders.
 *
 * This is a lightweight editor/gameplay solver, not a replacement for Chaos,
 * PhysX or Jolt. It supports analytic box/sphere/capsule contacts, static,
 * dynamic and kinematic bodies, collision masks, triggers, friction and bounce.
 */
class PhysicsWorld(
    var gravity: Vec3 = Vec3(0f, -9.81f, 0f),
    var solverIterations: Int = 8
) {
    private val fixedStep = 1f / 120f
    private val maxSubSteps = 12
    private var accumulatedTime = 0f

    data class TriggerOverlap(val firstNodeId: String, val secondNodeId: String, val firstCollider: String, val secondCollider: String)
    private val triggerPairs = linkedSetOf<TriggerOverlap>()
    private val staticMeshColliderCache = mutableMapOf<String, List<WorldCollider>>()
    val lastTriggerOverlaps: List<TriggerOverlap> get() = triggerPairs.toList()

    private data class WorldCollider(
        val name: String,
        val shape: String,
        val center: Vec3,
        val halfExtents: Vec3,
        val radius: Float,
        val segmentStart: Vec3,
        val segmentEnd: Vec3,
        val trigger: Boolean,
        val axisX: Vec3 = Vec3(1f, 0f, 0f),
        val axisY: Vec3 = Vec3(0f, 1f, 0f),
        val axisZ: Vec3 = Vec3(0f, 0f, 1f),
        val triangles: List<Triple<Vec3, Vec3, Vec3>> = emptyList()
    )
    private data class Contact(val normal: Vec3, val penetration: Float)
    private data class BroadphaseBody(
        val node: SceneNode,
        val body: PhysicsBody,
        val colliders: List<WorldCollider>,
        val minX: Float,
        val maxX: Float,
        val minY: Float,
        val maxY: Float,
        val minZ: Float,
        val maxZ: Float
    )

    fun step(
        nodes: List<SceneNode>,
        deltaSeconds: Float,
        floorY: Float = 0f,
        joints: List<PhysicsJoint> = emptyList()
    ) {
        if (deltaSeconds <= 0f) return
        accumulatedTime = (accumulatedTime + deltaSeconds.coerceIn(0f, 0.1f))
            .coerceAtMost(fixedStep * maxSubSteps)
        var subSteps = 0
        while (accumulatedTime >= fixedStep && subSteps < maxSubSteps) {
            simulateSubStep(nodes, fixedStep, floorY, joints)
            accumulatedTime -= fixedStep
            subSteps++
        }
    }

    fun resetClock() {
        accumulatedTime = 0f
        triggerPairs.clear()
    }

    private fun isStatic(body: PhysicsBody) = body.isStatic || body.bodyType == "STATIC"
    private fun isKinematic(body: PhysicsBody) = body.bodyType == "KINEMATIC" && !isStatic(body)
    private fun inverseMass(body: PhysicsBody): Float =
        if (isStatic(body) || isKinematic(body)) 0f else 1f / body.mass.coerceAtLeast(0.001f)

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

    private fun normalized(value: Vec3): Vec3 {
        val length = kotlin.math.sqrt(value.x * value.x + value.y * value.y + value.z * value.z)
            .coerceAtLeast(0.000001f)
        return Vec3(value.x / length, value.y / length, value.z / length)
    }

    private fun contactNormal(value: Vec3): Vec3 {
        val lengthSquared = value.x*value.x + value.y*value.y + value.z*value.z
        if (lengthSquared <= 0.0000001f) return Vec3(0f, 1f, 0f)
        val inverseLength = 1f / kotlin.math.sqrt(lengthSquared)
        return Vec3(value.x*inverseLength, value.y*inverseLength, value.z*inverseLength)
    }

    private fun effectiveColliders(body: PhysicsBody): List<PhysicsCollider> {
        if (body.colliders.isNotEmpty()) return body.colliders
        // Backward compatibility for older .gme files with a single collider radius.
        return listOf(
            PhysicsCollider(
                name = "Generated Collider",
                shape = body.collisionShape,
                center = body.colliderCenter.copy(),
                size = body.colliderSize.copy(),
                radius = body.colliderRadius,
                height = body.colliderHeight
            )
        )
    }

    private fun worldCollider(node: SceneNode, collider: PhysicsCollider): WorldCollider {
        val transform = node.transform
        val scale = transform.scale
        val scaledCenter = Vec3(
            collider.center.x * scale.x,
            collider.center.y * scale.y,
            collider.center.z * scale.z
        )
        val rotatedCenter = rotate(scaledCenter, transform.rotationEuler)
        val center = transform.position + rotatedCenter
        val safeShape = collider.shape.uppercase()
        val absScale = Vec3(kotlin.math.abs(scale.x), kotlin.math.abs(scale.y), kotlin.math.abs(scale.z))
        return when (safeShape) {
            "SPHERE" -> {
                val radius = (collider.radius * maxOf(absScale.x, absScale.y, absScale.z)).coerceAtLeast(0.005f)
                WorldCollider(collider.name, "SPHERE", center, Vec3(radius, radius, radius), radius,
                    center, center, collider.isTrigger)
            }
            "CAPSULE" -> {
                val radius = (collider.radius * maxOf(absScale.x, absScale.z)).coerceAtLeast(0.005f)
                val halfSegment = ((collider.height * absScale.y) * 0.5f - radius).coerceAtLeast(0f)
                val localAxis = rotate(Vec3(0f, 1f, 0f), collider.rotationEuler)
                val axis = normalized(rotate(localAxis, transform.rotationEuler))
                val offset = axis * halfSegment
                val a = center + offset * -1f
                val b = center + offset
                WorldCollider(
                    collider.name, "CAPSULE", center,
                    Vec3(radius, radius + halfSegment, radius), radius, a, b, collider.isTrigger
                )
            }
            "MESH" -> {
                val mesh = node.mesh
                val sourceIndices = mesh?.let {
                    if (it.triangleIndices.isEmpty()) it.positions.indices.toList() else it.triangleIndices
                } ?: emptyList()
                val triangles = mutableListOf<Triple<Vec3, Vec3, Vec3>>()
                if (mesh != null) {
                    fun toWorld(local: Vec3): Vec3 {
                        // Mesh vertices keep their authored local coordinates; rotate around
                        // the fitted collider center without adding that center a second time.
                        val relative = Vec3(
                            local.x - collider.center.x,
                            local.y - collider.center.y,
                            local.z - collider.center.z
                        )
                        val rotated = rotate(relative, collider.rotationEuler)
                        val offset = Vec3(
                            collider.center.x + rotated.x,
                            collider.center.y + rotated.y,
                            collider.center.z + rotated.z
                        )
                        val scaled = Vec3(offset.x * scale.x, offset.y * scale.y, offset.z * scale.z)
                        return transform.position + rotate(scaled, transform.rotationEuler)
                    }
                    var offset = 0
                    while (offset + 2 < sourceIndices.size && triangles.size < 20000) {
                        val ia = sourceIndices[offset]
                        val ib = sourceIndices[offset + 1]
                        val ic = sourceIndices[offset + 2]
                        if (ia in mesh.positions.indices && ib in mesh.positions.indices && ic in mesh.positions.indices) {
                            val a = toWorld(mesh.positions[ia])
                            val b = toWorld(mesh.positions[ib])
                            val d = toWorld(mesh.positions[ic])
                            val ab = b - a
                            val ad = d - a
                            val crossX = ab.y * ad.z - ab.z * ad.y
                            val crossY = ab.z * ad.x - ab.x * ad.z
                            val crossZ = ab.x * ad.y - ab.y * ad.x
                            val areaSquared = crossX*crossX + crossY*crossY + crossZ*crossZ
                            if (areaSquared > 0.0000000001f) triangles.add(Triple(a, b, d))
                        }
                        offset += 3
                    }
                }
                val allPoints = triangles.flatMap { listOf(it.first, it.second, it.third) }
                val center = if (allPoints.isEmpty()) transform.position.copy() else Vec3(
                    (allPoints.maxOf { it.x } + allPoints.minOf { it.x }) * 0.5f,
                    (allPoints.maxOf { it.y } + allPoints.minOf { it.y }) * 0.5f,
                    (allPoints.maxOf { it.z } + allPoints.minOf { it.z }) * 0.5f
                )
                val halfExtents = if (allPoints.isEmpty()) Vec3() else Vec3(
                    (allPoints.maxOf { it.x } - allPoints.minOf { it.x }) * 0.5f,
                    (allPoints.maxOf { it.y } - allPoints.minOf { it.y }) * 0.5f,
                    (allPoints.maxOf { it.z } - allPoints.minOf { it.z }) * 0.5f
                )
                WorldCollider(collider.name, "MESH", center, halfExtents, 0f, center, center,
                    collider.isTrigger, triangles = triangles)
            }
            else -> {
                val hx = (kotlin.math.abs(collider.size.x * scale.x) * 0.5f).coerceAtLeast(0.005f)
                val hy = (kotlin.math.abs(collider.size.y * scale.y) * 0.5f).coerceAtLeast(0.005f)
                val hz = (kotlin.math.abs(collider.size.z * scale.z) * 0.5f).coerceAtLeast(0.005f)
                val axisX = normalized(rotate(rotate(Vec3(1f, 0f, 0f), collider.rotationEuler), transform.rotationEuler))
                val axisY = normalized(rotate(rotate(Vec3(0f, 1f, 0f), collider.rotationEuler), transform.rotationEuler))
                val axisZ = normalized(rotate(rotate(Vec3(0f, 0f, 1f), collider.rotationEuler), transform.rotationEuler))
                WorldCollider(
                    collider.name, "BOX", center, Vec3(hx, hy, hz), 0f,
                    center, center, collider.isTrigger, axisX, axisY, axisZ
                )
            }
        }
    }

    private fun collidersFor(node: SceneNode, body: PhysicsBody): List<WorldCollider> {
        val enabled = effectiveColliders(body)
            .filter { it.enabled && (it.shape.uppercase() != "MESH" || isStatic(body)) }
        if (isStatic(body) && enabled.any { it.shape.equals("MESH", true) }) {
            return staticMeshColliderCache.getOrPut(node.id) {
                enabled.map { worldCollider(node, it) }
            }
        }
        return enabled.map { worldCollider(node, it) }
    }

    private fun softBodyTopologySignature(mesh: MeshData): Int {
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
            else mesh.triangleIndices
        return 31 * mesh.positions.size + indices.hashCode()
    }

    private fun ensureSoftBodyTopology(mesh: MeshData, soft: SoftBodySettings) {
        val signature = softBodyTopologySignature(mesh)
        if (soft.restPositions.size != mesh.positions.size) {
            soft.restPositions.clear()
            soft.restPositions.addAll(mesh.positions.map { it.copy() })
            soft.previousPositions.clear()
            soft.previousPositions.addAll(mesh.positions.map { it.copy() })
            soft.pinnedVertices.removeAll { it !in mesh.positions.indices }
            soft.topologySignature = 0
        }
        if (soft.previousPositions.size != mesh.positions.size) {
            soft.previousPositions.clear()
            soft.previousPositions.addAll(mesh.positions.map { it.copy() })
        }
        if (soft.topologySignature == signature && soft.edgePairs.isNotEmpty()) return

        soft.edgePairs.clear()
        soft.restLengths.clear()
        soft.bendEdgePairs.clear()
        soft.bendRestLengths.clear()
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
            else mesh.triangleIndices
        val seen = linkedSetOf<Long>()
        val edgeOpposites = linkedMapOf<Long, MutableList<Int>>()
        fun recordOpposite(first: Int, second: Int, opposite: Int) {
            if (first !in mesh.positions.indices || second !in mesh.positions.indices ||
                opposite !in mesh.positions.indices) return
            val a = min(first, second)
            val b = max(first, second)
            val key = (a.toLong() shl 32) xor (b.toLong() and 0xffffffffL)
            edgeOpposites.getOrPut(key) { mutableListOf() }.add(opposite)
        }
        fun addEdge(first: Int, second: Int) {
            if (first !in mesh.positions.indices || second !in mesh.positions.indices || first == second) return
            val a = min(first, second)
            val b = max(first, second)
            val key = (a.toLong() shl 32) xor (b.toLong() and 0xffffffffL)
            if (!seen.add(key)) return
            val p = soft.restPositions[a]
            val q = soft.restPositions[b]
            val dx = q.x-p.x
            val dy = q.y-p.y
            val dz = q.z-p.z
            val length = kotlin.math.sqrt(dx*dx+dy*dy+dz*dz)
            if (length <= 0.000001f) return
            soft.edgePairs.add(a to b)
            soft.restLengths.add(length)
        }
        for (offset in indices.indices step 3) {
            if (offset + 2 >= indices.size) break
            val a = indices[offset]
            val b = indices[offset+1]
            val c = indices[offset+2]
            addEdge(a,b)
            addEdge(b,c)
            addEdge(c,a)
            recordOpposite(a, b, c)
            recordOpposite(b, c, a)
            recordOpposite(c, a, b)
        }
        val seenBends = linkedSetOf<Long>()
        edgeOpposites.values.filter { it.size >= 2 }.forEach { opposites ->
            val first = opposites[0]
            val second = opposites[1]
            if (first == second) return@forEach
            val a = min(first, second)
            val b = max(first, second)
            val key = (a.toLong() shl 32) xor (b.toLong() and 0xffffffffL)
            if (!seenBends.add(key)) return@forEach
            val p = soft.restPositions[a]
            val q = soft.restPositions[b]
            val dx = q.x - p.x
            val dy = q.y - p.y
            val dz = q.z - p.z
            val length = kotlin.math.sqrt(dx*dx + dy*dy + dz*dz)
            if (length > 0.000001f) {
                soft.bendEdgePairs.add(a to b)
                soft.bendRestLengths.add(length)
            }
        }
        soft.topologySignature = signature
    }

    private fun simulateSoftBodies(nodes: List<SceneNode>, dt: Float, floorY: Float) {
        nodes.forEach { node ->
            val soft = node.softBody?.takeIf { it.enabled } ?: return@forEach
            val mesh = node.mesh ?: return@forEach
            if (mesh.positions.size < 3) return@forEach
            ensureSoftBodyTopology(mesh, soft)
            val count = mesh.positions.size
            if (soft.edgePairs.isEmpty()) return@forEach

            val pinned = soft.pinnedVertices.filter { it in 0 until count }.toHashSet()
            val damping = soft.damping.coerceIn(0f, 1f)
            val gravityScale = soft.gravityScale.coerceIn(-5f, 5f)
            val windStrength = soft.windStrength.coerceIn(0f, 50f)
            val windLength = kotlin.math.sqrt(
                soft.windDirection.x*soft.windDirection.x +
                soft.windDirection.y*soft.windDirection.y +
                soft.windDirection.z*soft.windDirection.z
            ).coerceAtLeast(0.000001f)
            val wind = Vec3(
                soft.windDirection.x / windLength * windStrength,
                soft.windDirection.y / windLength * windStrength,
                soft.windDirection.z / windLength * windStrength
            )
            val gravityStep = dt * dt
            val localScaleY = node.transform.scale.y
            val safeScaleY = if (kotlin.math.abs(localScaleY) < 0.0001f) 1f else localScaleY
            val floorLocalY = (floorY - node.transform.position.y) / safeScaleY

            for (index in 0 until count) {
                val current = mesh.positions[index]
                if (index in pinned) {
                    soft.previousPositions[index] = current.copy()
                    continue
                }
                val previous = soft.previousPositions[index]
                val vx = (current.x-previous.x) * (1f-damping)
                val vy = (current.y-previous.y) * (1f-damping)
                val vz = (current.z-previous.z) * (1f-damping)
                val next = Vec3(
                    current.x+vx+(gravity.x*gravityScale+wind.x)*gravityStep,
                    current.y+vy+(gravity.y*gravityScale+wind.y)*gravityStep,
                    current.z+vz+(gravity.z*gravityScale+wind.z)*gravityStep
                )
                soft.previousPositions[index] = current.copy()
                if (node.transform.position.y + next.y*localScaleY < floorY) {
                    next.y = floorLocalY
                    soft.previousPositions[index].y = next.y
                }
                mesh.positions[index] = next
            }

            val iterations = soft.solverIterations.coerceIn(1, 24)
            val stiffness = soft.stiffness.coerceIn(0f, 1f)
            repeat(iterations) {
                soft.edgePairs.forEachIndexed { edgeIndex, edge ->
                    val aIndex = edge.first
                    val bIndex = edge.second
                    val a = mesh.positions[aIndex]
                    val b = mesh.positions[bIndex]
                    val dx = b.x-a.x
                    val dy = b.y-a.y
                    val dz = b.z-a.z
                    val length = kotlin.math.sqrt(dx*dx+dy*dy+dz*dz)
                    if (length <= 0.000001f) return@forEachIndexed
                    val rest = soft.restLengths.getOrNull(edgeIndex) ?: return@forEachIndexed
                    val correction = (length-rest) / length * stiffness
                    val cx = dx*correction
                    val cy = dy*correction
                    val cz = dz*correction
                    val aPinned = aIndex in pinned
                    val bPinned = bIndex in pinned
                    when {
                        aPinned && bPinned -> Unit
                        aPinned -> {
                            b.x -= cx; b.y -= cy; b.z -= cz
                        }
                        bPinned -> {
                            a.x += cx; a.y += cy; a.z += cz
                        }
                        else -> {
                            a.x += cx*0.5f; a.y += cy*0.5f; a.z += cz*0.5f
                            b.x -= cx*0.5f; b.y -= cy*0.5f; b.z -= cz*0.5f
                        }
                    }
                }
                val bendStrength = soft.bending.coerceIn(0f, 1f) * 0.35f
                soft.bendEdgePairs.forEachIndexed { bendIndex, edge ->
                    val aIndex = edge.first
                    val bIndex = edge.second
                    val a = mesh.positions[aIndex]
                    val b = mesh.positions[bIndex]
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    val dz = b.z - a.z
                    val length = kotlin.math.sqrt(dx*dx + dy*dy + dz*dz)
                    if (length <= 0.000001f) return@forEachIndexed
                    val rest = soft.bendRestLengths.getOrNull(bendIndex) ?: return@forEachIndexed
                    val correction = (length - rest) / length * bendStrength
                    val cx = dx * correction
                    val cy = dy * correction
                    val cz = dz * correction
                    val aPinned = aIndex in pinned
                    val bPinned = bIndex in pinned
                    when {
                        aPinned && bPinned -> Unit
                        aPinned -> { b.x -= cx; b.y -= cy; b.z -= cz }
                        bPinned -> { a.x += cx; a.y += cy; a.z += cz }
                        else -> {
                            a.x += cx * 0.5f; a.y += cy * 0.5f; a.z += cz * 0.5f
                            b.x -= cx * 0.5f; b.y -= cy * 0.5f; b.z -= cz * 0.5f
                        }
                    }
                }
                for (index in 0 until count) {
                    if (index in pinned) continue
                    val point = mesh.positions[index]
                    if (node.transform.position.y + point.y*localScaleY < floorY) {
                        point.y = floorLocalY
                        soft.previousPositions[index].y = point.y
                    }
                }
            }
            // Clear imported normals so the render-item builder uses updated face normals.
            mesh.normals.clear()
        }
    }

    private fun simulateSubStep(
        nodes: List<SceneNode>,
        dt: Float,
        floorY: Float,
        joints: List<PhysicsJoint>
    ) {
        triggerPairs.clear()
        staticMeshColliderCache.clear()
        simulateSoftBodies(nodes, dt, floorY)
        nodes.forEach { node ->
            val body = node.physics ?: return@forEach
            if (isStatic(body)) return@forEach
            if (!isKinematic(body) && body.useGravity) {
                val bodyGravity = gravity * body.gravityScale.coerceIn(0f, 5f)
                body.velocity.x += bodyGravity.x * dt
                body.velocity.y += bodyGravity.y * dt
                body.velocity.z += bodyGravity.z * dt
            }
            node.transform.position = node.transform.position + body.velocity * dt
            node.transform.rotationEuler = Vec3(
                node.transform.rotationEuler.x + body.angularVelocity.x * dt,
                node.transform.rotationEuler.y + body.angularVelocity.y * dt,
                node.transform.rotationEuler.z + body.angularVelocity.z * dt
            )
            val linearDamping = kotlin.math.exp(-body.linearDamping.coerceAtLeast(0f) * dt)
            val angularDamping = kotlin.math.exp(-body.angularDamping.coerceAtLeast(0f) * dt)
            body.velocity = body.velocity * linearDamping
            body.angularVelocity = body.angularVelocity * angularDamping
            resolveGround(node, body, floorY)
        }

        solveSpringJoints(nodes, joints, dt)
        repeat(solverIterations.coerceIn(1, 20)) {
            // Rebuild the broad phase each solver pass because positional corrections
            // can move bodies. The sweep-and-prune pass avoids testing every body pair.
            val broadphase = ArrayList<BroadphaseBody>()
            nodes.forEach { node ->
                val body = node.physics ?: return@forEach
                if (body.collisionMask == 0) return@forEach
                buildBroadphaseBody(node, body)?.let(broadphase::add)
            }
            broadphase.sortBy { it.minX }

            for (i in broadphase.indices) {
                val a = broadphase[i]
                for (j in i + 1 until broadphase.size) {
                    val b = broadphase[j]
                    if (b.minX > a.maxX) break
                    if (a.minY > b.maxY || a.maxY < b.minY ||
                        a.minZ > b.maxZ || a.maxZ < b.minZ) continue

                    val bodyA = a.body
                    val bodyB = b.body
                    if ((bodyA.collisionMask and bodyB.collisionLayer) == 0 ||
                        (bodyB.collisionMask and bodyA.collisionLayer) == 0) continue
                    if (isStatic(bodyA) && isStatic(bodyB)) continue

                    // The sweep list is a conservative snapshot for this pass.
                    // Refresh each surviving candidate's colliders after earlier contacts
                    // may have corrected its transform during this solver iteration.
                    resolveCompoundPair(
                        a.node, bodyA, collidersFor(a.node, bodyA),
                        b.node, bodyB, collidersFor(b.node, bodyB)
                    )
                }
            }
            solvePositionalJoints(nodes, joints)
        }
    }

    private fun worldAnchor(node: SceneNode, local: Vec3): Vec3 {
        val scaled = Vec3(
            local.x * node.transform.scale.x,
            local.y * node.transform.scale.y,
            local.z * node.transform.scale.z
        )
        return node.transform.position + rotate(scaled, node.transform.rotationEuler)
    }

    private fun solveSpringJoints(nodes: List<SceneNode>, joints: List<PhysicsJoint>, dt: Float) {
        val nodesById = nodes.associateBy { it.id }
        joints.filter { it.enabled && it.type == "SPRING" }.forEach { joint ->
            val a = nodesById[joint.bodyAId] ?: return@forEach
            val b = nodesById[joint.bodyBId] ?: return@forEach
            val bodyA = a.physics ?: return@forEach
            val bodyB = b.physics ?: return@forEach
            val invA = inverseMass(bodyA)
            val invB = inverseMass(bodyB)
            val invTotal = invA + invB
            if (invTotal <= 0f) return@forEach

            val anchorA = worldAnchor(a, joint.localAnchorA)
            val anchorB = worldAnchor(b, joint.localAnchorB)
            val delta = Vec3(anchorB.x-anchorA.x, anchorB.y-anchorA.y, anchorB.z-anchorA.z)
            val length = kotlin.math.sqrt(delta.x*delta.x + delta.y*delta.y + delta.z*delta.z)
            if (length <= 0.0001f) return@forEach
            val direction = Vec3(delta.x/length, delta.y/length, delta.z/length)
            val relativeVelocity = Vec3(
                bodyB.velocity.x-bodyA.velocity.x,
                bodyB.velocity.y-bodyA.velocity.y,
                bodyB.velocity.z-bodyA.velocity.z
            )
            val speed = relativeVelocity.x*direction.x + relativeVelocity.y*direction.y + relativeVelocity.z*direction.z
            val force = -joint.stiffness.coerceIn(0f, 5000f) * (length-joint.restLength.coerceAtLeast(0f)) -
                joint.damping.coerceIn(0f, 500f) * speed
            val impulse = force * dt
            if (invA > 0f) {
                bodyA.velocity.x -= direction.x * impulse * invA
                bodyA.velocity.y -= direction.y * impulse * invA
                bodyA.velocity.z -= direction.z * impulse * invA
            }
            if (invB > 0f) {
                bodyB.velocity.x += direction.x * impulse * invB
                bodyB.velocity.y += direction.y * impulse * invB
                bodyB.velocity.z += direction.z * impulse * invB
            }
        }
    }

    private fun solvePositionalJoints(nodes: List<SceneNode>, joints: List<PhysicsJoint>) {
        val nodesById = nodes.associateBy { it.id }
        joints.filter { it.enabled && it.type != "SPRING" }.forEach { joint ->
            val a = nodesById[joint.bodyAId] ?: return@forEach
            val b = nodesById[joint.bodyBId] ?: return@forEach
            val bodyA = a.physics ?: return@forEach
            val bodyB = b.physics ?: return@forEach
            val invA = inverseMass(bodyA)
            val invB = inverseMass(bodyB)
            val invTotal = invA + invB
            if (invTotal <= 0f) return@forEach

            val anchorA = worldAnchor(a, joint.localAnchorA)
            val anchorB = worldAnchor(b, joint.localAnchorB)
            val delta = Vec3(anchorB.x-anchorA.x, anchorB.y-anchorA.y, anchorB.z-anchorA.z)
            val distance = kotlin.math.sqrt(delta.x*delta.x + delta.y*delta.y + delta.z*delta.z)
            if (distance <= 0.0001f) return@forEach
            val targetLength = if (joint.type == "FIXED") 0f else joint.restLength.coerceAtLeast(0f)
            val error = distance - targetLength
            val correction = error * 0.72f / invTotal
            val direction = Vec3(delta.x/distance, delta.y/distance, delta.z/distance)
            if (invA > 0f) {
                a.transform.position.x += direction.x * correction * invA
                a.transform.position.y += direction.y * correction * invA
                a.transform.position.z += direction.z * correction * invA
            }
            if (invB > 0f) {
                b.transform.position.x -= direction.x * correction * invB
                b.transform.position.y -= direction.y * correction * invB
                b.transform.position.z -= direction.z * correction * invB
            }
        }
    }

    private fun minWorldY(collider: WorldCollider): Float = when (collider.shape) {
        "SPHERE" -> collider.center.y - collider.radius
        "CAPSULE" -> minOf(collider.segmentStart.y, collider.segmentEnd.y) - collider.radius
        "MESH" -> collider.triangles.minOfOrNull { minOf(it.first.y, it.second.y, it.third.y) } ?: collider.center.y
        else -> {
            val verticalExtent =
                kotlin.math.abs(collider.axisX.y) * collider.halfExtents.x +
                kotlin.math.abs(collider.axisY.y) * collider.halfExtents.y +
                kotlin.math.abs(collider.axisZ.y) * collider.halfExtents.z
            collider.center.y - verticalExtent
        }
    }

    private fun resolveGround(node: SceneNode, body: PhysicsBody, floorY: Float) {
        val colliders = collidersFor(node, body).filterNot { it.trigger }
        if (colliders.isEmpty()) return
        val lowest = colliders.minOfOrNull { minWorldY(it) } ?: return
        val penetration = floorY - lowest
        // A small tolerance keeps resting objects in contact with the floor between steps.
        if (penetration < -0.001f) return
        if (penetration > 0f) node.transform.position.y += penetration

        if (body.velocity.y < 0f) {
            val impact = -body.velocity.y
            body.velocity.y = if (impact < 0.25f) 0f else impact * body.restitution.coerceIn(0f, 1f)
        }

        // Ground friction acts continuously while touching the floor, including while resting.
        val friction = body.friction.coerceIn(0f, 1f)
        val damping = kotlin.math.exp(-friction * 2.5f * fixedStep)
        body.velocity.x *= damping
        body.velocity.z *= damping
        if (kotlin.math.abs(body.velocity.x) < 0.012f) body.velocity.x = 0f
        if (kotlin.math.abs(body.velocity.z) < 0.012f) body.velocity.z = 0f
    }

    private fun dot(a: Vec3, b: Vec3): Float = a.x*b.x + a.y*b.y + a.z*b.z

    private fun clampToBox(point: Vec3, box: WorldCollider): Vec3 {
        val relative = Vec3(
            point.x - box.center.x,
            point.y - box.center.y,
            point.z - box.center.z
        )
        val local = Vec3(
            dot(relative, box.axisX).coerceIn(-box.halfExtents.x, box.halfExtents.x),
            dot(relative, box.axisY).coerceIn(-box.halfExtents.y, box.halfExtents.y),
            dot(relative, box.axisZ).coerceIn(-box.halfExtents.z, box.halfExtents.z)
        )
        return Vec3(
            box.center.x + box.axisX.x*local.x + box.axisY.x*local.y + box.axisZ.x*local.z,
            box.center.y + box.axisX.y*local.x + box.axisY.y*local.y + box.axisZ.y*local.z,
            box.center.z + box.axisX.z*local.x + box.axisY.z*local.y + box.axisZ.z*local.z
        )
    }

    private fun sphereBoxContact(sphere: WorldCollider, box: WorldCollider): Contact? {
        val relative = Vec3(
            sphere.center.x-box.center.x,
            sphere.center.y-box.center.y,
            sphere.center.z-box.center.z
        )
        val local = Vec3(
            dot(relative,box.axisX),
            dot(relative,box.axisY),
            dot(relative,box.axisZ)
        )
        val inside =
            kotlin.math.abs(local.x) <= box.halfExtents.x &&
            kotlin.math.abs(local.y) <= box.halfExtents.y &&
            kotlin.math.abs(local.z) <= box.halfExtents.z
        if (inside) {
            // When the sphere center is inside a box, choose the nearest face
            // and push the sphere out through that face instead of toward the box center.
            val px = box.halfExtents.x - kotlin.math.abs(local.x)
            val py = box.halfExtents.y - kotlin.math.abs(local.y)
            val pz = box.halfExtents.z - kotlin.math.abs(local.z)
            return when (minOf(px, py, pz)) {
                px -> Contact(box.axisX * (if (local.x >= 0f) -1f else 1f), sphere.radius + px)
                py -> Contact(box.axisY * (if (local.y >= 0f) -1f else 1f), sphere.radius + py)
                else -> Contact(box.axisZ * (if (local.z >= 0f) -1f else 1f), sphere.radius + pz)
            }
        }
        val closest = clampToBox(sphere.center, box)
        val delta = Vec3(closest.x-sphere.center.x, closest.y-sphere.center.y, closest.z-sphere.center.z)
        val distanceSquared = delta.x*delta.x + delta.y*delta.y + delta.z*delta.z
        if (distanceSquared >= sphere.radius*sphere.radius) return null
        val distance = kotlin.math.sqrt(distanceSquared).coerceAtLeast(0.000001f)
        return Contact(Vec3(delta.x/distance, delta.y/distance, delta.z/distance), sphere.radius-distance)
    }

    private fun closestPointOnSegment(point: Vec3, a: Vec3, b: Vec3): Vec3 {
        val ab = Vec3(b.x - a.x, b.y - a.y, b.z - a.z)
        val ap = Vec3(point.x - a.x, point.y - a.y, point.z - a.z)
        val lengthSquared = ab.x * ab.x + ab.y * ab.y + ab.z * ab.z
        val t = if (lengthSquared <= 0.000001f) 0f else
            ((ap.x * ab.x + ap.y * ab.y + ap.z * ab.z) / lengthSquared).coerceIn(0f, 1f)
        return Vec3(a.x + ab.x * t, a.y + ab.y * t, a.z + ab.z * t)
    }

    private fun closestSegments(a0: Vec3, a1: Vec3, b0: Vec3, b1: Vec3): Pair<Vec3, Vec3> {
        val d1 = Vec3(a1.x - a0.x, a1.y - a0.y, a1.z - a0.z)
        val d2 = Vec3(b1.x - b0.x, b1.y - b0.y, b1.z - b0.z)
        val r = Vec3(a0.x - b0.x, a0.y - b0.y, a0.z - b0.z)
        val a = d1.x*d1.x + d1.y*d1.y + d1.z*d1.z
        val e = d2.x*d2.x + d2.y*d2.y + d2.z*d2.z
        val f = d2.x*r.x + d2.y*r.y + d2.z*r.z
        var s: Float
        var t: Float
        if (a <= 0.000001f && e <= 0.000001f) return a0 to b0
        if (a <= 0.000001f) {
            s = 0f
            t = (f / e).coerceIn(0f, 1f)
        } else {
            val c = d1.x*r.x + d1.y*r.y + d1.z*r.z
            if (e <= 0.000001f) {
                t = 0f
                s = (-c / a).coerceIn(0f, 1f)
            } else {
                val b = d1.x*d2.x + d1.y*d2.y + d1.z*d2.z
                val denominator = a*e - b*b
                s = if (kotlin.math.abs(denominator) > 0.000001f)
                    ((b*f - c*e) / denominator).coerceIn(0f, 1f) else 0f
                t = (b*s + f) / e
                if (t < 0f) {
                    t = 0f
                    s = (-c / a).coerceIn(0f, 1f)
                } else if (t > 1f) {
                    t = 1f
                    s = ((b - c) / a).coerceIn(0f, 1f)
                }
            }
        }
        return Vec3(a0.x + d1.x*s, a0.y + d1.y*s, a0.z + d1.z*s) to
            Vec3(b0.x + d2.x*t, b0.y + d2.y*t, b0.z + d2.z*t)
    }

    private fun closestSegmentBox(segmentA: Vec3, segmentB: Vec3, box: WorldCollider): Pair<Vec3, Vec3> {
        fun squaredDistance(t: Float): Float {
            val point = Vec3(
                segmentA.x + (segmentB.x - segmentA.x) * t,
                segmentA.y + (segmentB.y - segmentA.y) * t,
                segmentA.z + (segmentB.z - segmentA.z) * t
            )
            val closest = clampToBox(point, box)
            val dx = closest.x - point.x
            val dy = closest.y - point.y
            val dz = closest.z - point.z
            return dx*dx + dy*dy + dz*dz
        }
        var low = 0f
        var high = 1f
        repeat(28) {
            val left = low + (high - low) / 3f
            val right = high - (high - low) / 3f
            if (squaredDistance(left) < squaredDistance(right)) high = right else low = left
        }
        val t = (low + high) * 0.5f
        val point = Vec3(
            segmentA.x + (segmentB.x - segmentA.x) * t,
            segmentA.y + (segmentB.y - segmentA.y) * t,
            segmentA.z + (segmentB.z - segmentA.z) * t
        )
        return point to clampToBox(point, box)
    }

    private fun closestPointOnTriangle(point: Vec3, a: Vec3, b: Vec3, c: Vec3): Vec3 {
        val ab = b - a
        val ac = c - a
        val ap = point - a
        val d1 = dot(ab, ap)
        val d2 = dot(ac, ap)
        if (d1 <= 0f && d2 <= 0f) return a
        val bp = point - b
        val d3 = dot(ab, bp)
        val d4 = dot(ac, bp)
        if (d3 >= 0f && d4 <= d3) return b
        val vc = d1 * d4 - d3 * d2
        if (vc <= 0f && d1 >= 0f && d3 <= 0f) {
            val v = d1 / (d1 - d3)
            return a + ab * v
        }
        val cp = point - c
        val d5 = dot(ab, cp)
        val d6 = dot(ac, cp)
        if (d6 >= 0f && d5 <= d6) return c
        val vb = d5 * d2 - d1 * d6
        if (vb <= 0f && d2 >= 0f && d6 <= 0f) {
            val w = d2 / (d2 - d6)
            return a + ac * w
        }
        val va = d3 * d6 - d5 * d4
        if (va <= 0f && (d4 - d3) >= 0f && (d5 - d6) >= 0f) {
            val w = (d4 - d3) / ((d4 - d3) + (d5 - d6))
            return b + (c - b) * w
        }
        val denominator = 1f / (va + vb + vc).coerceAtLeast(0.000001f)
        val v = vb * denominator
        val w = vc * denominator
        return a + ab * v + ac * w
    }

    private fun meshSphereContact(mesh: WorldCollider, sphere: WorldCollider): Contact? {
        val deltaToBounds = sphere.center - mesh.center
        if (kotlin.math.abs(deltaToBounds.x) > mesh.halfExtents.x + sphere.radius ||
            kotlin.math.abs(deltaToBounds.y) > mesh.halfExtents.y + sphere.radius ||
            kotlin.math.abs(deltaToBounds.z) > mesh.halfExtents.z + sphere.radius) return null
        var best: Contact? = null
        mesh.triangles.forEach { triangle ->
            val minX = minOf(triangle.first.x, triangle.second.x, triangle.third.x) - sphere.radius
            val maxX = maxOf(triangle.first.x, triangle.second.x, triangle.third.x) + sphere.radius
            val minY = minOf(triangle.first.y, triangle.second.y, triangle.third.y) - sphere.radius
            val maxY = maxOf(triangle.first.y, triangle.second.y, triangle.third.y) + sphere.radius
            val minZ = minOf(triangle.first.z, triangle.second.z, triangle.third.z) - sphere.radius
            val maxZ = maxOf(triangle.first.z, triangle.second.z, triangle.third.z) + sphere.radius
            if (sphere.center.x !in minX..maxX || sphere.center.y !in minY..maxY ||
                sphere.center.z !in minZ..maxZ) return@forEach
            val closest = closestPointOnTriangle(sphere.center, triangle.first, triangle.second, triangle.third)
            val delta = sphere.center - closest
            val distanceSquared = dot(delta, delta)
            if (distanceSquared >= sphere.radius * sphere.radius) return@forEach
            val distance = kotlin.math.sqrt(distanceSquared).coerceAtLeast(0.000001f)
            val candidate = Contact(contactNormal(delta), sphere.radius - distance)
            if (best == null || candidate.penetration > best!!.penetration) best = candidate
        }
        return best
    }

    /** Triangle-vs-oriented-box SAT contact for static mesh surfaces. */
    private fun meshBoxContact(mesh: WorldCollider, box: WorldCollider): Contact? {
        val boxWorldExtents = Vec3(
            kotlin.math.abs(box.axisX.x) * box.halfExtents.x + kotlin.math.abs(box.axisY.x) * box.halfExtents.y + kotlin.math.abs(box.axisZ.x) * box.halfExtents.z,
            kotlin.math.abs(box.axisX.y) * box.halfExtents.x + kotlin.math.abs(box.axisY.y) * box.halfExtents.y + kotlin.math.abs(box.axisZ.y) * box.halfExtents.z,
            kotlin.math.abs(box.axisX.z) * box.halfExtents.x + kotlin.math.abs(box.axisY.z) * box.halfExtents.y + kotlin.math.abs(box.axisZ.z) * box.halfExtents.z
        )
        val broadDelta = box.center - mesh.center
        if (kotlin.math.abs(broadDelta.x) > mesh.halfExtents.x + boxWorldExtents.x ||
            kotlin.math.abs(broadDelta.y) > mesh.halfExtents.y + boxWorldExtents.y ||
            kotlin.math.abs(broadDelta.z) > mesh.halfExtents.z + boxWorldExtents.z) return null

        val boxAxes = listOf(box.axisX, box.axisY, box.axisZ)
        val boxExtents = listOf(box.halfExtents.x, box.halfExtents.y, box.halfExtents.z)
        var best: Contact? = null
        mesh.triangles.forEach { triangle ->
            val a = triangle.first
            val b = triangle.second
            val d = triangle.third
            val triangleMinX = minOf(a.x, b.x, d.x)
            val triangleMaxX = maxOf(a.x, b.x, d.x)
            val triangleMinY = minOf(a.y, b.y, d.y)
            val triangleMaxY = maxOf(a.y, b.y, d.y)
            val triangleMinZ = minOf(a.z, b.z, d.z)
            val triangleMaxZ = maxOf(a.z, b.z, d.z)
            if (box.center.x + boxWorldExtents.x < triangleMinX ||
                box.center.x - boxWorldExtents.x > triangleMaxX ||
                box.center.y + boxWorldExtents.y < triangleMinY ||
                box.center.y - boxWorldExtents.y > triangleMaxY ||
                box.center.z + boxWorldExtents.z < triangleMinZ ||
                box.center.z - boxWorldExtents.z > triangleMaxZ) return@forEach

            val edge0 = b - a
            val edge1 = d - b
            val edge2 = a - d
            val triangleNormal = Vec3(
                edge0.y * (d.z-a.z) - edge0.z * (d.y-a.y),
                edge0.z * (d.x-a.x) - edge0.x * (d.z-a.z),
                edge0.x * (d.y-a.y) - edge0.y * (d.x-a.x)
            )
            val candidates = mutableListOf<Vec3>(box.axisX, box.axisY, box.axisZ, triangleNormal)
            val triangleEdges = listOf(edge0, edge1, edge2)
            boxAxes.forEach { boxAxis ->
                triangleEdges.forEach { edge ->
                    candidates.add(Vec3(
                        boxAxis.y * edge.z - boxAxis.z * edge.y,
                        boxAxis.z * edge.x - boxAxis.x * edge.z,
                        boxAxis.x * edge.y - boxAxis.y * edge.x
                    ))
                }
            }
            val triangleCenter = (a + b + d) * (1f / 3f)
            val centerDelta = box.center - triangleCenter
            var minimumOverlap = Float.POSITIVE_INFINITY
            var bestAxis: Vec3? = null
            for (candidate in candidates) {
                val lengthSquared = dot(candidate, candidate)
                if (lengthSquared <= 0.0000001f) continue
                val axis = candidate * (1f / kotlin.math.sqrt(lengthSquared))
                val boxCenterProjection = dot(box.center, axis)
                val boxRadius = boxExtents.indices.sumOf { index ->
                    (boxExtents[index] * kotlin.math.abs(dot(axis, boxAxes[index]))).toDouble()
                }.toFloat()
                val pa = dot(a, axis)
                val pb = dot(b, axis)
                val pd = dot(d, axis)
                val triangleMinimum = minOf(pa, pb, pd)
                val triangleMaximum = maxOf(pa, pb, pd)
                val boxMinimum = boxCenterProjection - boxRadius
                val boxMaximum = boxCenterProjection + boxRadius
                val overlap = minOf(boxMaximum, triangleMaximum) - maxOf(boxMinimum, triangleMinimum)
                if (overlap <= 0f) {
                    minimumOverlap = -1f
                    break
                }
                if (overlap < minimumOverlap) {
                    minimumOverlap = overlap
                    bestAxis = if (dot(centerDelta, axis) >= 0f) axis else axis * -1f
                }
            }
            if (minimumOverlap > 0f) {
                val axis = bestAxis ?: return@forEach
                val candidate = Contact(axis, minimumOverlap)
                if (best == null || candidate.penetration > best!!.penetration) best = candidate
            }
        }
        return best
    }

    private fun meshCapsuleContact(mesh: WorldCollider, capsule: WorldCollider): Contact? {
        val samples = listOf(capsule.segmentStart, (capsule.segmentStart + capsule.segmentEnd) * 0.5f, capsule.segmentEnd)
        var best: Contact? = null
        samples.forEach { sample ->
            val probe = WorldCollider(
                "Capsule mesh probe", "SPHERE", sample,
                Vec3(capsule.radius, capsule.radius, capsule.radius), capsule.radius,
                sample, sample, capsule.trigger
            )
            val candidate = meshSphereContact(mesh, probe)
            if (candidate != null && (best == null || candidate.penetration > best!!.penetration)) best = candidate
        }
        return best
    }

    private fun capsuleSphereContact(capsule: WorldCollider, sphere: WorldCollider): Contact? {
        val closest = closestPointOnSegment(sphere.center, capsule.segmentStart, capsule.segmentEnd)
        val delta = Vec3(sphere.center.x - closest.x, sphere.center.y - closest.y, sphere.center.z - closest.z)
        val distanceSquared = delta.x*delta.x + delta.y*delta.y + delta.z*delta.z
        val minimum = capsule.radius + sphere.radius
        if (distanceSquared >= minimum * minimum) return null
        val distance = kotlin.math.sqrt(distanceSquared)
        return Contact(contactNormal(delta), minimum - distance)
    }

    private fun capsuleCapsuleContact(a: WorldCollider, b: WorldCollider): Contact? {
        val points = closestSegments(a.segmentStart, a.segmentEnd, b.segmentStart, b.segmentEnd)
        val delta = Vec3(points.second.x-points.first.x, points.second.y-points.first.y, points.second.z-points.first.z)
        val distanceSquared = delta.x*delta.x + delta.y*delta.y + delta.z*delta.z
        val minimum = a.radius + b.radius
        if (distanceSquared >= minimum * minimum) return null
        val distance = kotlin.math.sqrt(distanceSquared)
        return Contact(contactNormal(delta), minimum - distance)
    }

    private fun capsuleBoxContact(capsule: WorldCollider, box: WorldCollider): Contact? {
        val points = closestSegmentBox(capsule.segmentStart, capsule.segmentEnd, box)
        val delta = Vec3(points.second.x-points.first.x, points.second.y-points.first.y, points.second.z-points.first.z)
        val distanceSquared = delta.x*delta.x + delta.y*delta.y + delta.z*delta.z
        if (distanceSquared >= capsule.radius * capsule.radius) return null
        if (distanceSquared < 0.0000001f) {
            return sphereBoxContact(
                WorldCollider("Capsule center", "SPHERE", capsule.center, Vec3(capsule.radius,capsule.radius,capsule.radius),
                    capsule.radius, capsule.center, capsule.center, capsule.trigger),
                box
            )
        }
        val distance = kotlin.math.sqrt(distanceSquared).coerceAtLeast(0.000001f)
        return Contact(Vec3(delta.x/distance, delta.y/distance, delta.z/distance), capsule.radius - distance)
    }

    /** Full 15-axis separating-axis test for oriented box pairs. */
    private fun boxBoxContact(a: WorldCollider, b: WorldCollider): Contact? {
        val axesA = listOf(a.axisX, a.axisY, a.axisZ)
        val axesB = listOf(b.axisX, b.axisY, b.axisZ)
        val extentsA = listOf(a.halfExtents.x, a.halfExtents.y, a.halfExtents.z)
        val extentsB = listOf(b.halfExtents.x, b.halfExtents.y, b.halfExtents.z)
        val centerDelta = Vec3(
            b.center.x-a.center.x,
            b.center.y-a.center.y,
            b.center.z-a.center.z
        )
        val candidates = mutableListOf<Vec3>()
        candidates.addAll(axesA)
        candidates.addAll(axesB)
        for (axisA in axesA) {
            for (axisB in axesB) {
                val crossAxis = Vec3(
                    axisA.y*axisB.z-axisA.z*axisB.y,
                    axisA.z*axisB.x-axisA.x*axisB.z,
                    axisA.x*axisB.y-axisA.y*axisB.x
                )
                val magnitude = kotlin.math.sqrt(
                    crossAxis.x*crossAxis.x+crossAxis.y*crossAxis.y+crossAxis.z*crossAxis.z
                )
                if (magnitude > 0.00001f) candidates.add(
                    Vec3(crossAxis.x/magnitude,crossAxis.y/magnitude,crossAxis.z/magnitude)
                )
            }
        }

        var minimumOverlap = Float.POSITIVE_INFINITY
        var bestAxis: Vec3? = null
        for (candidate in candidates) {
            val radiusA = extentsA.indices.sumOf { index ->
                (extentsA[index] * kotlin.math.abs(dot(candidate, axesA[index]))).toDouble()
            }.toFloat()
            val radiusB = extentsB.indices.sumOf { index ->
                (extentsB[index] * kotlin.math.abs(dot(candidate, axesB[index]))).toDouble()
            }.toFloat()
            val distance = kotlin.math.abs(dot(centerDelta, candidate))
            val overlap = radiusA + radiusB - distance
            if (overlap <= 0f) return null
            if (overlap < minimumOverlap) {
                minimumOverlap = overlap
                bestAxis = if (dot(centerDelta, candidate) >= 0f) candidate else candidate * -1f
            }
        }
        val axis = bestAxis ?: return null
        return Contact(axis, minimumOverlap)
    }

    private fun findContact(a: WorldCollider, b: WorldCollider): Contact? = when {
        a.shape == "MESH" && b.shape == "SPHERE" -> meshSphereContact(a, b)
        a.shape == "SPHERE" && b.shape == "MESH" -> meshSphereContact(b, a)?.let { Contact(it.normal * -1f, it.penetration) }
        a.shape == "MESH" && b.shape == "CAPSULE" -> meshCapsuleContact(a, b)
        a.shape == "CAPSULE" && b.shape == "MESH" -> meshCapsuleContact(b, a)?.let { Contact(it.normal * -1f, it.penetration) }
        a.shape == "MESH" && b.shape == "BOX" -> meshBoxContact(a, b)
        a.shape == "BOX" && b.shape == "MESH" -> meshBoxContact(b, a)?.let { Contact(it.normal * -1f, it.penetration) }
        a.shape == "SPHERE" && b.shape == "SPHERE" -> {
            val delta = Vec3(b.center.x-a.center.x,b.center.y-a.center.y,b.center.z-a.center.z)
            val distanceSquared = delta.x*delta.x+delta.y*delta.y+delta.z*delta.z
            val minimum = a.radius+b.radius
            if (distanceSquared >= minimum*minimum) null else {
                val distance = kotlin.math.sqrt(distanceSquared)
                Contact(contactNormal(delta),minimum-distance)
            }
        }
        a.shape == "SPHERE" && b.shape == "BOX" -> sphereBoxContact(a,b)
        a.shape == "BOX" && b.shape == "SPHERE" -> sphereBoxContact(b,a)?.let {
            Contact(it.normal * -1f, it.penetration)
        }
        a.shape == "BOX" && b.shape == "BOX" -> boxBoxContact(a,b)
        a.shape == "CAPSULE" && b.shape == "SPHERE" -> capsuleSphereContact(a,b)
        a.shape == "SPHERE" && b.shape == "CAPSULE" -> capsuleSphereContact(b,a)?.let {
            Contact(it.normal * -1f, it.penetration)
        }
        a.shape == "CAPSULE" && b.shape == "CAPSULE" -> capsuleCapsuleContact(a,b)
        a.shape == "CAPSULE" && b.shape == "BOX" -> capsuleBoxContact(a,b)
        a.shape == "BOX" && b.shape == "CAPSULE" -> capsuleBoxContact(b,a)?.let {
            Contact(it.normal * -1f, it.penetration)
        }
        else -> null
    }

    private fun colliderWorldAabb(collider: WorldCollider): Pair<Vec3, Vec3> {
        if (collider.shape == "MESH") {
            return (collider.center - collider.halfExtents) to (collider.center + collider.halfExtents)
        }
        if (collider.shape == "SPHERE") {
            val radius = Vec3(collider.radius, collider.radius, collider.radius)
            return (collider.center - radius) to (collider.center + radius)
        }
        if (collider.shape == "CAPSULE") {
            val radius = Vec3(collider.radius, collider.radius, collider.radius)
            val minimum = Vec3(
                minOf(collider.segmentStart.x, collider.segmentEnd.x),
                minOf(collider.segmentStart.y, collider.segmentEnd.y),
                minOf(collider.segmentStart.z, collider.segmentEnd.z)
            ) - radius
            val maximum = Vec3(
                maxOf(collider.segmentStart.x, collider.segmentEnd.x),
                maxOf(collider.segmentStart.y, collider.segmentEnd.y),
                maxOf(collider.segmentStart.z, collider.segmentEnd.z)
            ) + radius
            return minimum to maximum
        }
        val extents = Vec3(
            kotlin.math.abs(collider.axisX.x) * collider.halfExtents.x +
                kotlin.math.abs(collider.axisY.x) * collider.halfExtents.y +
                kotlin.math.abs(collider.axisZ.x) * collider.halfExtents.z,
            kotlin.math.abs(collider.axisX.y) * collider.halfExtents.x +
                kotlin.math.abs(collider.axisY.y) * collider.halfExtents.y +
                kotlin.math.abs(collider.axisZ.y) * collider.halfExtents.z,
            kotlin.math.abs(collider.axisX.z) * collider.halfExtents.x +
                kotlin.math.abs(collider.axisY.z) * collider.halfExtents.y +
                kotlin.math.abs(collider.axisZ.z) * collider.halfExtents.z
        )
        return (collider.center - extents) to (collider.center + extents)
    }

    /** Cheap broad-phase rejection before sphere/box/mesh narrow-phase tests. */
    private fun worldBoundsOverlap(a: WorldCollider, b: WorldCollider): Boolean {
        val (minA, maxA) = colliderWorldAabb(a)
        val (minB, maxB) = colliderWorldAabb(b)
        return minA.x <= maxB.x && maxA.x >= minB.x &&
            minA.y <= maxB.y && maxA.y >= minB.y &&
            minA.z <= maxB.z && maxA.z >= minB.z
    }

    private fun buildBroadphaseBody(node: SceneNode, body: PhysicsBody): BroadphaseBody? {
        val colliders = collidersFor(node, body)
        if (colliders.isEmpty()) return null

        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY

        colliders.forEach { collider ->
            val (minimum, maximum) = colliderWorldAabb(collider)
            minX = minOf(minX, minimum.x)
            maxX = maxOf(maxX, maximum.x)
            minY = minOf(minY, minimum.y)
            maxY = maxOf(maxY, maximum.y)
            minZ = minOf(minZ, minimum.z)
            maxZ = maxOf(maxZ, maximum.z)
        }
        return BroadphaseBody(node, body, colliders, minX, maxX, minY, maxY, minZ, maxZ)
    }

    private fun resolveCompoundPair(
        a: SceneNode,
        bodyA: PhysicsBody,
        collidersA: List<WorldCollider>,
        b: SceneNode,
        bodyB: PhysicsBody,
        collidersB: List<WorldCollider>
    ) {
        for (colliderA in collidersA) {
            for (colliderB in collidersB) {
                if (!worldBoundsOverlap(colliderA, colliderB)) continue
                val contact = findContact(colliderA, colliderB) ?: continue
                if (colliderA.trigger || colliderB.trigger) {
                    triggerPairs.add(TriggerOverlap(a.id, b.id, colliderA.name, colliderB.name))
                } else {
                    resolveContact(a, bodyA, b, bodyB, contact)
                }
            }
        }
    }

    private fun resolveContact(a: SceneNode, bodyA: PhysicsBody, b: SceneNode, bodyB: PhysicsBody, contact: Contact) {
        val invA = inverseMass(bodyA)
        val invB = inverseMass(bodyB)
        val invTotal = invA + invB
        if (invTotal <= 0f) return

        val penetration = (contact.penetration - 0.002f).coerceAtLeast(0f)
        val correction = penetration * 0.78f / invTotal
        if (invA > 0f) {
            a.transform.position.x -= contact.normal.x * correction * invA
            a.transform.position.y -= contact.normal.y * correction * invA
            a.transform.position.z -= contact.normal.z * correction * invA
        }
        if (invB > 0f) {
            b.transform.position.x += contact.normal.x * correction * invB
            b.transform.position.y += contact.normal.y * correction * invB
            b.transform.position.z += contact.normal.z * correction * invB
        }

        val n = contact.normal
        val relative = Vec3(
            bodyB.velocity.x - bodyA.velocity.x,
            bodyB.velocity.y - bodyA.velocity.y,
            bodyB.velocity.z - bodyA.velocity.z
        )
        val normalSpeed = relative.x*n.x + relative.y*n.y + relative.z*n.z
        if (normalSpeed >= 0f) return
        val restitution = min(bodyA.restitution, bodyB.restitution).coerceIn(0f, 1f)
        val impulse = -(1f + restitution) * normalSpeed / invTotal
        val ix = n.x * impulse
        val iy = n.y * impulse
        val iz = n.z * impulse
        if (invA > 0f) {
            bodyA.velocity.x -= ix * invA
            bodyA.velocity.y -= iy * invA
            bodyA.velocity.z -= iz * invA
        }
        if (invB > 0f) {
            bodyB.velocity.x += ix * invB
            bodyB.velocity.y += iy * invB
            bodyB.velocity.z += iz * invB
        }

        val tangent = Vec3(
            relative.x - normalSpeed*n.x,
            relative.y - normalSpeed*n.y,
            relative.z - normalSpeed*n.z
        )
        val tangentLength = kotlin.math.sqrt(tangent.x*tangent.x+tangent.y*tangent.y+tangent.z*tangent.z)
        if (tangentLength > 0.0001f) {
            val tx=tangent.x/tangentLength; val ty=tangent.y/tangentLength; val tz=tangent.z/tangentLength
            val mu = kotlin.math.sqrt(bodyA.friction.coerceIn(0f,1f) * bodyB.friction.coerceIn(0f,1f))
            val frictionImpulse = (tangentLength / invTotal).coerceAtMost(impulse * mu)
            if (invA > 0f) {
                bodyA.velocity.x += tx*frictionImpulse*invA
                bodyA.velocity.y += ty*frictionImpulse*invA
                bodyA.velocity.z += tz*frictionImpulse*invA
            }
            if (invB > 0f) {
                bodyB.velocity.x -= tx*frictionImpulse*invB
                bodyB.velocity.y -= ty*frictionImpulse*invB
                bodyB.velocity.z -= tz*frictionImpulse*invB
            }
        }
    }

    companion object {
        /** Build a separate primitive collider from a mesh's bounds; it remains editable independently afterward. */
        /**
         * Builds a lightweight compound approximation from the source mesh.
         * Triangles are binned along the longest bounds axis and each occupied
         * bin becomes an independently editable box. This is not convex decomposition.
         */
        fun autoFitCompoundBoxes(
            mesh: MeshData,
            maxParts: Int = 6,
            namePrefix: String = "Auto Hull"
        ): List<PhysicsCollider> {
            if (mesh.positions.size < 3) return emptyList()
            val partCount = maxParts.coerceIn(1, 12)
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            var maxZ = Float.NEGATIVE_INFINITY
            mesh.positions.forEach { point ->
                minX = minOf(minX, point.x); minY = minOf(minY, point.y); minZ = minOf(minZ, point.z)
                maxX = maxOf(maxX, point.x); maxY = maxOf(maxY, point.y); maxZ = maxOf(maxZ, point.z)
            }
            val extents = floatArrayOf(maxX - minX, maxY - minY, maxZ - minZ)
            val axis = extents.indices.maxByOrNull { extents[it] } ?: 0
            val minimum = floatArrayOf(minX, minY, minZ)[axis]
            val span = extents[axis].coerceAtLeast(0.0001f)
            val buckets = Array(partCount) { mutableListOf<Int>() }
            val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
                else mesh.triangleIndices
            if (indices.size >= 3) {
                for (offset in indices.indices step 3) {
                    if (offset + 2 >= indices.size) break
                    val tri = intArrayOf(indices[offset], indices[offset + 1], indices[offset + 2])
                    if (tri.any { it !in mesh.positions.indices }) continue
                    val centroid = tri.map { mesh.positions[it] }.map { point ->
                        when (axis) { 0 -> point.x; 1 -> point.y; else -> point.z }
                    }.average().toFloat()
                    val bucketIndex = (((centroid - minimum) / span) * partCount)
                        .toInt().coerceIn(0, partCount - 1)
                    buckets[bucketIndex].addAll(tri.toList())
                }
            } else {
                mesh.positions.indices.forEach { vertexIndex ->
                    val point = mesh.positions[vertexIndex]
                    val coordinate = when (axis) { 0 -> point.x; 1 -> point.y; else -> point.z }
                    val bucketIndex = (((coordinate - minimum) / span) * partCount)
                        .toInt().coerceIn(0, partCount - 1)
                    buckets[bucketIndex].add(vertexIndex)
                }
            }
            return buckets.mapIndexedNotNull { partIndex, bucket ->
                val unique = bucket.distinct()
                if (unique.isEmpty()) return@mapIndexedNotNull null
                var loX = Float.POSITIVE_INFINITY; var loY = Float.POSITIVE_INFINITY; var loZ = Float.POSITIVE_INFINITY
                var hiX = Float.NEGATIVE_INFINITY; var hiY = Float.NEGATIVE_INFINITY; var hiZ = Float.NEGATIVE_INFINITY
                unique.forEach { vertexIndex ->
                    val point = mesh.positions[vertexIndex]
                    loX = minOf(loX, point.x); loY = minOf(loY, point.y); loZ = minOf(loZ, point.z)
                    hiX = maxOf(hiX, point.x); hiY = maxOf(hiY, point.y); hiZ = maxOf(hiZ, point.z)
                }
                val size = Vec3(
                    (hiX - loX).coerceAtLeast(0.02f),
                    (hiY - loY).coerceAtLeast(0.02f),
                    (hiZ - loZ).coerceAtLeast(0.02f)
                )
                PhysicsCollider(
                    name = namePrefix + " " + (partIndex + 1),
                    shape = "BOX",
                    center = Vec3((loX + hiX) * 0.5f, (loY + hiY) * 0.5f, (loZ + hiZ) * 0.5f),
                    size = size
                )
            }
        }

        fun autoFitCollider(mesh: MeshData, shape: String = "BOX", name: String = "Auto Collider"): PhysicsCollider {
            if (mesh.positions.isEmpty()) return PhysicsCollider(name = name, shape = shape)
            var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY; var minZ = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            mesh.positions.forEach { p ->
                minX = minOf(minX, p.x); minY = minOf(minY, p.y); minZ = minOf(minZ, p.z)
                maxX = maxOf(maxX, p.x); maxY = maxOf(maxY, p.y); maxZ = maxOf(maxZ, p.z)
            }
            val size = Vec3(
                (maxX-minX).coerceAtLeast(0.02f),
                (maxY-minY).coerceAtLeast(0.02f),
                (maxZ-minZ).coerceAtLeast(0.02f)
            )
            val radius = maxOf(size.x, size.z) * 0.5f
            val capsuleRadius = minOf(radius, size.y * 0.5f).coerceAtLeast(0.01f)
            return PhysicsCollider(
                name = name,
                shape = shape.uppercase(),
                center = Vec3((minX+maxX)*0.5f, (minY+maxY)*0.5f, (minZ+maxZ)*0.5f),
                size = size,
                radius = if (shape.equals("SPHERE", true)) maxOf(size.x,size.y,size.z)*0.5f else capsuleRadius,
                height = maxOf(size.y, capsuleRadius*2f)
            )
        }
    }
}

/** Linear transform interpolation between neighboring keys. */
object TimelineEvaluator {
    fun apply(clip: AnimationClip, timeSeconds: Float, scene: SceneDocument) {
        val time = timeSeconds.coerceIn(0f, max(0f, clip.duration))
        clip.tracks.forEach { track ->
            val node = scene.nodes.firstOrNull { it.id == track.nodeId } ?: return@forEach
            val keys = track.keys.sortedBy { it.time }
            if (keys.isEmpty()) return@forEach
            val before = keys.lastOrNull { it.time <= time } ?: keys.first()
            val after = keys.firstOrNull { it.time >= time } ?: keys.last()
            val span = after.time - before.time
            val t = if (span <= 0f) 0f else ((time - before.time) / span).coerceIn(0f, 1f)
            node.transform.position = interpolate(before.position,after.position,t,track.positionInterpolation)
            node.transform.rotationEuler = when {
                track.rotationInterpolation=="STEP" -> before.rotation.copy()
                before.rotationQuaternion!=null && after.rotationQuaternion!=null ->
                    RotationMath.quaternionToEuler(RotationMath.slerp(before.rotationQuaternion,after.rotationQuaternion,t))
                else -> lerpRotationShortest(before.rotation,after.rotation,t)
            }
            node.transform.scale = interpolate(before.scale,after.scale,t,track.scaleInterpolation)
        }
    }

    private fun interpolate(a:Vec3,b:Vec3,t:Float,mode:String):Vec3 =
        if(mode=="STEP") a.copy() else lerp(a,b,t)

    private fun lerpRotationShortest(a: Vec3, b: Vec3, t: Float): Vec3 = Vec3(
        lerpAngle(a.x, b.x, t),
        lerpAngle(a.y, b.y, t),
        lerpAngle(a.z, b.z, t)
    )

    private fun lerpAngle(from: Float, to: Float, t: Float): Float {
        var delta = (to - from) % 360f
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        val value = from + delta * t.coerceIn(0f, 1f)
        return ((value + 180f) % 360f + 360f) % 360f - 180f
    }

    private fun lerp(a: Vec3, b: Vec3, t: Float) = Vec3(
        a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t
    )
}

/** Minimal Wavefront OBJ reader/writer. Supports vertices and polygon faces; material/UV/skeleton data are not imported. */
object ObjCodec {
    fun decode(source: String): MeshData {
        val mesh = MeshData()
        source.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("v ") -> {
                    val p = line.split(Regex("\\s+"))
                    if (p.size >= 4) mesh.positions.add(Vec3(p[1].toFloat(), p[2].toFloat(), p[3].toFloat()))
                }
                line.startsWith("f ") -> {
                    val refs = line.substring(2).trim().split(Regex("\\s+"))
                        .map { it.substringBefore('/').toInt() }
                        .map { if (it < 0) mesh.positions.size + it else it - 1 }
                    if (refs.size >= 3) for (i in 1 until refs.size - 1) {
                        mesh.triangleIndices.add(refs[0]); mesh.triangleIndices.add(refs[i]); mesh.triangleIndices.add(refs[i + 1])
                    }
                }
            }
        }
        require(mesh.positions.isNotEmpty()) { "OBJ contains no vertices" }
        require(mesh.triangleIndices.all { it in mesh.positions.indices }) { "OBJ face index is out of range" }
        return mesh
    }

    fun encode(mesh: MeshData): String = buildString {
        appendLine("# Gema Engine OBJ export")
        mesh.positions.forEach { appendLine("v ${it.x} ${it.y} ${it.z}") }
        for (i in mesh.triangleIndices.indices step 3) {
            if (i + 2 < mesh.triangleIndices.size) {
                appendLine("f ${mesh.triangleIndices[i] + 1} ${mesh.triangleIndices[i + 1] + 1} ${mesh.triangleIndices[i + 2] + 1}")
            }
        }
    }
}
