package com.gema.engine

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class RigBone(
    var name: String,
    var parentIndex: Int = -1,
    var head: Vec3 = Vec3(),
    var tail: Vec3 = Vec3(0f, 0.5f, 0f),
    var sourceNodeIndex: Int = -1,
    var restTransform: Transform = Transform(),
    var inverseBindMatrix: FloatArray? = null,
    var proxyNodeId: String? = null
)

data class EditorRig(
    var name: String = "Armature",
    val bones: MutableList<RigBone> = mutableListOf(),
    var boundMeshId: String? = null,
    val boundMeshIds: MutableList<String> = mutableListOf()
)

data class EditorLight(
    var name: String = "Point Light",
    var kind: String = "POINT",
    var position: Vec3 = Vec3(2f, 3f, 2f),
    var color: Vec3 = Vec3(1f, 1f, 1f),
    var intensity: Float = 1f
)

data class RenderEffects(
    var bloom: Boolean = false,
    var vignette: Boolean = false,
    var fog: Boolean = false,
    var wireframe: Boolean = false,
    var outlines: Boolean = true,
    var shadows: Boolean = true,
    var ambientOcclusion: Boolean = false,
    var quality: String = "MEDIUM"
)

data class DrawStroke2D(
    var color: Int = 0xfff1f5fa.toInt(),
    var width: Float = 4f,
    val points: MutableList<Vec3> = mutableListOf()
)

data class Layer2D(
    var name: String,
    var kind: String = "VECTOR",
    var visible: Boolean = true,
    var opacity: Float = 1f,
    val strokes: MutableList<DrawStroke2D> = mutableListOf()
)

data class EditorProject(
    var name: String = "Untitled",
    var scene: SceneDocument = SceneDocument(),
    val primitiveKinds: MutableMap<String, String> = mutableMapOf(),
    val rigs: MutableList<EditorRig> = mutableListOf(),
    val lights: MutableList<EditorLight> = mutableListOf(),
    val textureUris: MutableMap<String, String> = mutableMapOf(),
    val layers2D: MutableList<Layer2D> = mutableListOf(),
    var effects: RenderEffects = RenderEffects(),
    var shaderSource: String = ShaderLibrary.DEFAULT_GSL,
    var shaderMode: String = "GSL"
)

object ShaderLibrary {
    const val DEFAULT_GSL = """shader GemaSurface {
    output = uColor;
}"""
    const val EXAMPLE_TOON_GSL = """shader ToonSurface {
    output = vec4(floor(uColor.r * 4.0) / 4.0, uColor.g, uColor.b, uColor.a);
}"""
    const val DEFAULT_FRAGMENT = """precision mediump float;
uniform vec4 uColor;
uniform sampler2D uTexture;
uniform float uUseTexture;
uniform sampler2D uNormalTexture;
uniform float uUseNormalTexture;
uniform float uNormalScale;
uniform sampler2D uMetallicRoughnessTexture;
uniform float uUseMetallicRoughnessTexture;
uniform sampler2D uOcclusionTexture;
uniform float uUseOcclusionTexture;
uniform sampler2D uEmissiveTexture;
uniform float uUseEmissiveTexture;
uniform float uRoughness;
uniform float uMetallic;
uniform vec3 uEmissive;
uniform float uAlphaMode;
uniform float uAlphaCutoff;
uniform vec3 uCameraPosition;
uniform int uLightCount;
uniform vec3 uLightPosition[4];
uniform vec3 uLightColor[4];
uniform float uLightIntensity[4];
uniform float uLightType[4];
uniform float uFogEnabled;
uniform float uFogDensity;
uniform vec3 uFogColor;
uniform float uVignetteEnabled;
uniform float uVignetteStrength;
uniform vec2 uViewport;
varying vec2 vTexCoord;
varying vec3 vNormal;
varying vec3 vTangent;
varying float vTangentHandedness;
varying vec3 vWorldPosition;

const float PI = 3.14159265359;

float distributionGGX(vec3 n, vec3 h, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float ndoth = max(dot(n, h), 0.0);
    float ndoth2 = ndoth * ndoth;
    float denominator = ndoth2 * (a2 - 1.0) + 1.0;
    return a2 / max(PI * denominator * denominator, 0.0001);
}

float geometrySchlickGGX(float ndotv, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return ndotv / max(ndotv * (1.0 - k) + k, 0.0001);
}

float geometrySmith(vec3 n, vec3 v, vec3 l, float roughness) {
    float ndotv = max(dot(n, v), 0.0);
    float ndotl = max(dot(n, l), 0.0);
    return geometrySchlickGGX(ndotv, roughness) * geometrySchlickGGX(ndotl, roughness);
}

vec3 fresnelSchlick(float cosine, vec3 f0) {
    return f0 + (1.0 - f0) * pow(1.0 - clamp(cosine, 0.0, 1.0), 5.0);
}

void main() {
    vec4 base = uColor * mix(vec4(1.0), texture2D(uTexture, vTexCoord), uUseTexture);
    if (uAlphaMode > 0.5 && base.a < uAlphaCutoff) discard;

    vec3 n = normalize(vNormal);
    if (uUseNormalTexture > 0.5) {
        vec3 t = normalize(vTangent - n * dot(n, vTangent));
        vec3 b = normalize(cross(n, t)) * vTangentHandedness;
        vec3 mapped = texture2D(uNormalTexture, vTexCoord).xyz * 2.0 - 1.0;
        mapped.xy *= uNormalScale;
        n = normalize(mat3(t, b, n) * mapped);
    }

    vec4 mr = texture2D(uMetallicRoughnessTexture, vTexCoord);
    float roughness = clamp(uRoughness * mix(1.0, mr.g, uUseMetallicRoughnessTexture), 0.045, 1.0);
    float metallic = clamp(uMetallic * mix(1.0, mr.b, uUseMetallicRoughnessTexture), 0.0, 1.0);
    float ao = mix(1.0, texture2D(uOcclusionTexture, vTexCoord).r, uUseOcclusionTexture);
    vec3 v = normalize(uCameraPosition - vWorldPosition);
    vec3 f0 = mix(vec3(0.04), base.rgb, metallic);
    vec3 outgoing = vec3(0.0);

    for (int i = 0; i < 4; i++) {
        if (i < uLightCount) {
            vec3 delta = uLightPosition[i] - vWorldPosition;
            float distanceToLight = length(delta);
            vec3 l = normalize(mix(delta, uLightPosition[i], 1.0 - uLightType[i]));
            float attenuation = mix(1.0, 1.0 / (1.0 + 0.075 * distanceToLight * distanceToLight), uLightType[i]);
            vec3 radiance = uLightColor[i] * uLightIntensity[i] * attenuation;
            vec3 h = normalize(v + l);
            float ndotl = max(dot(n, l), 0.0);
            if (ndotl > 0.0) {
                float ndf = distributionGGX(n, h, roughness);
                float geometryTerm = geometrySmith(n, v, l, roughness);
                vec3 fresnel = fresnelSchlick(max(dot(h, v), 0.0), f0);
                vec3 specular = (ndf * geometryTerm * fresnel) /
                    max(4.0 * max(dot(n, v), 0.0) * ndotl, 0.001);
                vec3 kD = (vec3(1.0) - fresnel) * (1.0 - metallic);
                vec3 diffuse = kD * base.rgb / PI;
                outgoing += (diffuse + specular) * radiance * ndotl;
            }
        }
    }

    vec3 ambient = base.rgb * (0.035 + 0.10 * ao) * (1.0 - metallic);
    vec3 emissiveMap = mix(vec3(1.0), texture2D(uEmissiveTexture, vTexCoord).rgb, uUseEmissiveTexture);
    vec3 color = ambient + outgoing * ao + uEmissive * emissiveMap;

    float fogFactor = 1.0 - exp(-uFogDensity * length(uCameraPosition - vWorldPosition));
    color = mix(color, uFogColor, clamp(fogFactor * uFogEnabled, 0.0, 0.92));
    vec2 centered = (gl_FragCoord.xy / max(uViewport, vec2(1.0))) - 0.5;
    float vignette = 1.0 - smoothstep(0.2, 0.72, length(centered));
    color *= mix(1.0, vignette, uVignetteEnabled * uVignetteStrength);
    gl_FragColor = vec4(color, base.a);
}"""
    const val EXAMPLE_TOON = """precision mediump float;
uniform vec4 uColor;
uniform sampler2D uTexture;
uniform float uUseTexture;
uniform sampler2D uNormalTexture;
uniform float uUseNormalTexture;
uniform float uNormalScale;
uniform sampler2D uMetallicRoughnessTexture;
uniform float uUseMetallicRoughnessTexture;
uniform sampler2D uOcclusionTexture;
uniform float uUseOcclusionTexture;
uniform sampler2D uEmissiveTexture;
uniform float uUseEmissiveTexture;
uniform float uRoughness;
uniform float uMetallic;
uniform vec3 uEmissive;
uniform float uAlphaMode;
uniform float uAlphaCutoff;
uniform vec3 uCameraPosition;
uniform int uLightCount;
uniform vec3 uLightPosition[4];
uniform vec3 uLightColor[4];
uniform float uLightIntensity[4];
uniform float uLightType[4];
uniform float uFogEnabled;
uniform float uFogDensity;
uniform vec3 uFogColor;
uniform float uVignetteEnabled;
uniform float uVignetteStrength;
uniform vec2 uViewport;
varying vec2 vTexCoord;
varying vec3 vNormal;
varying vec3 vTangent;
varying float vTangentHandedness;
varying vec3 vWorldPosition;

void main() {
    vec4 base = uColor * mix(vec4(1.0), texture2D(uTexture, vTexCoord), uUseTexture);
    if (uAlphaMode > 0.5 && base.a < uAlphaCutoff) discard;
    vec3 n=normalize(vNormal);
    if (uUseNormalTexture > 0.5) {
        vec3 t=normalize(vTangent-n*dot(n,vTangent));
        vec3 b=normalize(cross(n,t))*vTangentHandedness;
        vec3 mapped=texture2D(uNormalTexture,vTexCoord).xyz*2.0-1.0;
        mapped.xy*=uNormalScale;
        n=normalize(mat3(t,b,n)*mapped);
    }
    vec4 mr=texture2D(uMetallicRoughnessTexture,vTexCoord);
    float metallic=clamp(uMetallic*mix(1.0,mr.b,uUseMetallicRoughnessTexture),0.0,1.0);
    float ao=mix(1.0,texture2D(uOcclusionTexture,vTexCoord).r,uUseOcclusionTexture);
    vec3 emissive=uEmissive*mix(vec3(1.0),texture2D(uEmissiveTexture,vTexCoord).rgb,uUseEmissiveTexture);
    vec3 diffuse=base.rgb*(1.0-metallic)*0.12*ao;
    vec3 specular=vec3(0.0);
    vec3 viewDirection=normalize(uCameraPosition-vWorldPosition);
    for(int i=0;i<4;i++) {
        if(i<uLightCount) {
            vec3 delta=uLightPosition[i]-vWorldPosition;
            float distanceToLight=length(delta);
            vec3 lightDirection=normalize(mix(delta,uLightPosition[i],1.0-uLightType[i]));
            float attenuation=mix(1.0,1.0/(1.0+0.075*distanceToLight*distanceToLight),uLightType[i]);
            float light=max(dot(n,lightDirection),0.0);
            float bands=floor((0.18+0.82*light)*4.0)/4.0;
            vec3 radiance=uLightColor[i]*uLightIntensity[i]*attenuation;
            diffuse+=base.rgb*bands*(1.0-metallic)*ao*radiance;
            vec3 halfway=normalize(lightDirection+viewDirection);
            specular+=mix(vec3(0.04),base.rgb,metallic)*pow(max(dot(n,halfway),0.0),mix(32.0,4.0,clamp(uRoughness,0.04,1.0)))*radiance;
        }
    }
    vec4 finalColor=vec4(diffuse+specular+emissive,base.a);
    float fogFactor=1.0-exp(-uFogDensity*length(uCameraPosition-vWorldPosition));
    finalColor.rgb=mix(finalColor.rgb,uFogColor,clamp(fogFactor*uFogEnabled,0.0,0.92));
    vec2 centered=(gl_FragCoord.xy/max(uViewport,vec2(1.0)))-0.5;
    float vignette=1.0-smoothstep(0.2,0.72,length(centered));
    finalColor.rgb*=mix(1.0,vignette,uVignetteEnabled*uVignetteStrength);
    gl_FragColor=finalColor;
}"""
}

/** Tiny beginner-friendly GSL expression compiler; output is validated and transpiled to GLSL ES. */
object GslCompiler {
    private val generatedLightingHeader = """uniform vec3 uCameraPosition;
uniform int uLightCount;
uniform vec3 uLightPosition[4];
uniform vec3 uLightColor[4];
uniform float uLightIntensity[4];
uniform float uLightType[4];
uniform float uFogEnabled;
uniform float uFogDensity;
uniform vec3 uFogColor;
uniform float uVignetteEnabled;
uniform float uVignetteStrength;
uniform vec2 uViewport;
varying vec2 vTexCoord;
varying vec3 vNormal;
varying vec3 vTangent;
varying float vTangentHandedness;
varying vec3 vWorldPosition;"""
    private val allowedNames = setOf(
        "uColor", "vec2", "vec3", "vec4", "float", "floor", "ceil", "abs",
        "min", "max", "clamp", "mix", "sin", "cos", "pow", "sqrt", "step", "smoothstep",
        "r", "g", "b", "a", "x", "y", "z", "w", "xy", "xyz", "rgb", "rgba"
    )

    fun compile(source: String): String {
        val open = source.indexOf('{')
        val close = source.lastIndexOf('}')
        require(source.trimStart().startsWith("shader ") && open >= 0 && close > open) {
            "GSL debe usar: shader Nombre { output = expresión; }"
        }
        val body = source.substring(open + 1, close)
        val outputStart = body.indexOf("output")
        require(outputStart >= 0) { "Falta la instrucción output." }
        val equals = body.indexOf('=', outputStart)
        val semicolon = body.indexOf(';', equals + 1)
        require(equals > outputStart && semicolon > equals) { "La salida debe terminar con punto y coma." }
        val expression = body.substring(equals + 1, semicolon).trim()
        require(expression.isNotBlank() && Regex("[A-Za-z0-9_.,+*/()\\-\\s]+").matches(expression)) {
            "La expresión contiene caracteres no permitidos."
        }
        val identifiers = Regex("[A-Za-z_][A-Za-z0-9_]*").findAll(expression).map { it.value }.toSet()
        require(identifiers.all { it in allowedNames }) {
            "Identificador GSL no reconocido: " + identifiers.first { it !in allowedNames }
        }
        return """precision mediump float;
uniform vec4 uColor;
uniform sampler2D uTexture;
uniform float uUseTexture;
uniform sampler2D uNormalTexture;
uniform float uUseNormalTexture;
uniform float uNormalScale;
uniform sampler2D uMetallicRoughnessTexture;
uniform float uUseMetallicRoughnessTexture;
uniform sampler2D uOcclusionTexture;
uniform float uUseOcclusionTexture;
uniform sampler2D uEmissiveTexture;
uniform float uUseEmissiveTexture;
uniform float uRoughness;
uniform float uMetallic;
uniform vec3 uEmissive;
uniform float uAlphaMode;
uniform float uAlphaCutoff;
$generatedLightingHeader
void main() {
    vec4 base = ($expression) * mix(vec4(1.0), texture2D(uTexture, vTexCoord), uUseTexture);
    if (uAlphaMode > 0.5 && base.a < uAlphaCutoff) discard;
    vec3 n=normalize(vNormal);
    if (uUseNormalTexture > 0.5) {
        vec3 t=normalize(vTangent-n*dot(n,vTangent));
        vec3 b=normalize(cross(n,t))*vTangentHandedness;
        vec3 mapped=texture2D(uNormalTexture,vTexCoord).xyz*2.0-1.0;
        mapped.xy*=uNormalScale;
        n=normalize(mat3(t,b,n)*mapped);
    }
    vec4 mr=texture2D(uMetallicRoughnessTexture,vTexCoord);
    float roughness=clamp(uRoughness*mix(1.0,mr.g,uUseMetallicRoughnessTexture),0.04,1.0);
    float metallic=clamp(uMetallic*mix(1.0,mr.b,uUseMetallicRoughnessTexture),0.0,1.0);
    float ao=mix(1.0,texture2D(uOcclusionTexture,vTexCoord).r,uUseOcclusionTexture);
    vec3 v=normalize(uCameraPosition-vWorldPosition);
    vec3 f0=mix(vec3(0.04),base.rgb,metallic);
    vec3 diffuse=base.rgb*(1.0-metallic)*0.12*ao;
    vec3 specular=vec3(0.0);
    for(int i=0;i<4;i++) {
        if(i<uLightCount) {
            vec3 delta=uLightPosition[i]-vWorldPosition;
            float distanceToLight=length(delta);
            vec3 l=normalize(mix(delta,uLightPosition[i],1.0-uLightType[i]));
            float attenuation=mix(1.0,1.0/(1.0+0.075*distanceToLight*distanceToLight),uLightType[i]);
            float ndotl=max(dot(n,l),0.0);
            vec3 h=normalize(l+v);
            float specPower=pow(max(dot(n,h),0.0),mix(128.0,4.0,roughness*roughness));
            vec3 radiance=uLightColor[i]*uLightIntensity[i]*attenuation;
            diffuse+=base.rgb*(1.0-metallic)*ndotl*radiance*ao;
            specular+=f0*specPower*radiance;
        }
    }
    vec3 emissive=uEmissive*mix(vec3(1.0),texture2D(uEmissiveTexture,vTexCoord).rgb,uUseEmissiveTexture);
    vec4 finalColor=vec4(diffuse+specular+emissive,base.a);
    float fogFactor=1.0-exp(-uFogDensity*length(uCameraPosition-vWorldPosition));
    finalColor.rgb=mix(finalColor.rgb,uFogColor,clamp(fogFactor*uFogEnabled,0.0,0.92));
    vec2 centered=(gl_FragCoord.xy/max(uViewport,vec2(1.0)))-0.5;
    float vignette=1.0-smoothstep(0.2,0.72,length(centered));
    finalColor.rgb*=mix(1.0,vignette,uVignetteEnabled*uVignetteStrength);
    gl_FragColor=finalColor;
}"""
    }
}

/** Project container: extends the .gme scene document without breaking its versioned base format. */
object ProjectCodec {
    fun encode(project: EditorProject): String {
        val root = JSONObject(GmeCodec.encode(project.scene))
        root.put("projectVersion", 2)
        root.put("projectName", project.name)
        val kinds = JSONArray()
        project.primitiveKinds.forEach { (id, kind) -> kinds.put(JSONObject().put("id", id).put("kind", kind)) }
        root.put("primitiveKinds", kinds)
        val rigs = JSONArray()
        project.rigs.forEach { rig ->
            val bones = JSONArray()
            rig.bones.forEach { bone ->
                bones.put(JSONObject().put("name", bone.name).put("parent", bone.parentIndex)
                    .put("head", vec(bone.head)).put("tail", vec(bone.tail)).put("sourceNodeIndex", bone.sourceNodeIndex)
                    .put("restTransform", JSONObject().put("position",vec(bone.restTransform.position))
                        .put("rotation",vec(bone.restTransform.rotationEuler)).put("scale",vec(bone.restTransform.scale)))
                    .put("inverseBind", bone.inverseBindMatrix?.let { values -> JSONArray().also { array -> values.forEach { array.put(it.toDouble()) } } })
                    .put("proxyNodeId", bone.proxyNodeId))
            }
            rigs.put(JSONObject().put("name", rig.name).put("boundMeshId", rig.boundMeshId)
                .put("boundMeshIds", JSONArray().also { array -> rig.boundMeshIds.forEach { array.put(it) } })
                .put("bones", bones))
        }
        root.put("rigs", rigs)
        val lights = JSONArray()
        project.lights.forEach { light ->
            lights.put(JSONObject().put("name", light.name).put("kind", light.kind)
                .put("position", vec(light.position)).put("color", vec(light.color))
                .put("intensity", light.intensity.toDouble()))
        }
        root.put("lights", lights)
        val textures = JSONObject()
        project.textureUris.forEach { (id, uri) -> textures.put(id, uri) }
        root.put("textures", textures)
        val layers = JSONArray()
        project.layers2D.forEach { layer ->
            val strokes = JSONArray()
            layer.strokes.forEach { stroke ->
                val points = JSONArray()
                stroke.points.forEach { points.put(vec(it)) }
                strokes.put(JSONObject().put("color", stroke.color).put("width", stroke.width.toDouble()).put("points", points))
            }
            layers.put(JSONObject().put("name", layer.name).put("kind", layer.kind)
                .put("visible", layer.visible).put("opacity", layer.opacity.toDouble()).put("strokes", strokes))
        }
        root.put("layers2D", layers)
        root.put("effects", JSONObject().put("bloom", project.effects.bloom)
            .put("vignette", project.effects.vignette).put("fog", project.effects.fog)
            .put("wireframe", project.effects.wireframe).put("outlines", project.effects.outlines)
            .put("shadows", project.effects.shadows).put("ao", project.effects.ambientOcclusion)
            .put("quality", project.effects.quality))
        root.put("shaderSource", project.shaderSource)
        root.put("shaderMode", project.shaderMode)
        return root.toString(2)
    }

    fun decode(source: String): EditorProject {
        val root = JSONObject(source)
        val scene = GmeCodec.decode(source)
        val project = EditorProject(name = root.optString("projectName", scene.name), scene = scene)
        val kinds = root.optJSONArray("primitiveKinds") ?: JSONArray()
        for (i in 0 until kinds.length()) {
            val item = kinds.getJSONObject(i)
            project.primitiveKinds[item.optString("id")] = item.optString("kind", "MESH")
        }
        val rigs = root.optJSONArray("rigs") ?: JSONArray()
        for (i in 0 until rigs.length()) {
            val item = rigs.getJSONObject(i)
            val rig = EditorRig(name = item.optString("name", "Armature"))
            rig.boundMeshId = item.optString("boundMeshId").takeIf { it.isNotBlank() && it != "null" }
            val boundMeshes = item.optJSONArray("boundMeshIds") ?: JSONArray()
            for (meshIndex in 0 until boundMeshes.length()) rig.boundMeshIds.add(boundMeshes.optString(meshIndex))
            if (rig.boundMeshId != null && rig.boundMeshId !in rig.boundMeshIds) rig.boundMeshIds.add(rig.boundMeshId!!)
            val bones = item.optJSONArray("bones") ?: JSONArray()
            for (j in 0 until bones.length()) {
                val bone = bones.getJSONObject(j)
                rig.bones.add(RigBone(
                    name = bone.optString("name", "Bone"),
                    parentIndex = bone.optInt("parent", -1),
                    head = readVec(bone.optJSONObject("head")),
                    tail = readVec(bone.optJSONObject("tail")),
                    sourceNodeIndex = bone.optInt("sourceNodeIndex", -1),
                    restTransform = bone.optJSONObject("restTransform")?.let { transform ->
                        Transform(readVec(transform.optJSONObject("position")),readVec(transform.optJSONObject("rotation")),
                            readVec(transform.optJSONObject("scale")).let { if (it == Vec3()) Vec3(1f,1f,1f) else it })
                    } ?: Transform(),
                    inverseBindMatrix = bone.optJSONArray("inverseBind")?.let { array ->
                        FloatArray(array.length()) { index -> array.optDouble(index).toFloat() }
                    },
                    proxyNodeId = bone.optString("proxyNodeId").takeIf { it.isNotBlank() && it != "null" }
                ))
            }
            project.rigs.add(rig)
        }
        val lights = root.optJSONArray("lights") ?: JSONArray()
        for (i in 0 until lights.length()) {
            val item = lights.getJSONObject(i)
            project.lights.add(EditorLight(
                name = item.optString("name", "Light"), kind = item.optString("kind", "POINT"),
                position = readVec(item.optJSONObject("position")), color = readVec(item.optJSONObject("color")),
                intensity = item.optDouble("intensity", 1.0).toFloat()
            ))
        }
        val textures = root.optJSONObject("textures") ?: JSONObject()
        textures.keys().forEach { project.textureUris[it] = textures.optString(it) }
        val layers = root.optJSONArray("layers2D") ?: JSONArray()
        for (i in 0 until layers.length()) {
            val layer = layers.getJSONObject(i)
            val decoded = Layer2D(layer.optString("name", "Layer"),
                layer.optString("kind", "VECTOR"), layer.optBoolean("visible", true),
                layer.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f))
            val strokes = layer.optJSONArray("strokes") ?: JSONArray()
            for (s in 0 until strokes.length()) {
                val strokeJson = strokes.getJSONObject(s)
                val stroke = DrawStroke2D(strokeJson.optInt("color", 0xfff1f5fa.toInt()),
                    strokeJson.optDouble("width", 4.0).toFloat())
                val points = strokeJson.optJSONArray("points") ?: JSONArray()
                for (p in 0 until points.length()) stroke.points.add(readVec(points.optJSONObject(p)))
                decoded.strokes.add(stroke)
            }
            project.layers2D.add(decoded)
        }
        root.optJSONObject("effects")?.let {
            project.effects = RenderEffects(
                bloom = it.optBoolean("bloom"), vignette = it.optBoolean("vignette"),
                fog = it.optBoolean("fog"), wireframe = it.optBoolean("wireframe"),
                outlines = it.optBoolean("outlines", true), shadows = it.optBoolean("shadows", true),
                ambientOcclusion = it.optBoolean("ao"), quality = it.optString("quality", "MEDIUM")
            )
        }
        project.shaderSource = root.optString("shaderSource", ShaderLibrary.DEFAULT_GSL)
        project.shaderMode = root.optString("shaderMode", "GSL")
        return project
    }

    private fun vec(v: Vec3) = JSONObject().put("x", v.x.toDouble()).put("y", v.y.toDouble()).put("z", v.z.toDouble())
    private fun readVec(o: JSONObject?) = Vec3(
        o?.optDouble("x", 0.0)?.toFloat() ?: 0f,
        o?.optDouble("y", 0.0)?.toFloat() ?: 0f,
        o?.optDouble("z", 0.0)?.toFloat() ?: 0f
    )
}

/** Basic triangle-level mesh editing utilities for the mobile edit mode. */
object MeshModifierStack {
    private const val MAX_STACK_SIZE = 12
    private const val MAX_PREVIEW_VERTICES = 90_000

    fun evaluate(source: MeshData, modifiers: List<MeshModifier>): MeshData? {
        if (modifiers.size > MAX_STACK_SIZE) return null
        if (source.positions.size > MAX_PREVIEW_VERTICES) return null
        val mesh = MeshData(
            positions = source.positions.map { it.copy() }.toMutableList(),
            triangleIndices = source.triangleIndices.toMutableList(),
            normals = source.normals.map { it.copy() }.toMutableList(),
            texCoords0 = source.texCoords0.map { it.copy() }.toMutableList(),
            tangents0 = source.tangents0.map { it.copy() }.toMutableList(),
            joints0 = source.joints0.map { it.copyOf() }.toMutableList(),
            weights0 = source.weights0.map { it.copy() }.toMutableList()
        )
        for (modifier in modifiers) {
            if (!modifier.enabled) continue
            val iterations = modifier.iterations.coerceIn(1, 2)
            val applied = when (modifier.type) {
                "SUBDIVISION" -> {
                    var success = true
                    repeat(iterations) {
                        if (success) {
                            val faceCount = (if (mesh.triangleIndices.isEmpty())
                                mesh.positions.size else mesh.triangleIndices.size) / 3
                            val estimatedVertices = mesh.positions.size.toLong() + faceCount.toLong() * 3L
                            success = estimatedVertices <= MAX_PREVIEW_VERTICES &&
                                MeshEditing.subdivide(mesh, 1)
                        }
                    }
                    success
                }
                "LOOP_SUBDIVISION" -> LoopSubdivision.apply(mesh, iterations, MAX_PREVIEW_VERTICES)
                "SMOOTH" -> smooth(mesh, iterations, modifier.strength)
                "MIRROR" -> mirror(mesh, modifier.axis, modifier.mergeCenter)
                else -> false
            }
            if (!applied) return null
            if (mesh.positions.size > MAX_PREVIEW_VERTICES) return null
        }
        return mesh
    }

    private fun mirror(mesh: MeshData, axisName: String, mergeCenter: Boolean): Boolean {
        val axis = when (axisName) {
            "X" -> 0
            "Y" -> 1
            "Z" -> 2
            else -> return false
        }
        if (mesh.positions.isEmpty()) return false
        val sourceIndices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        if (sourceIndices.isEmpty() || sourceIndices.size % 3 != 0 ||
            sourceIndices.any { it !in mesh.positions.indices }) return false

        val oldCount = mesh.positions.size
        if (oldCount.toLong() * 2L > MAX_PREVIEW_VERTICES) return false
        val oldPositions = mesh.positions.map { it.copy() }
        val hasNormals = mesh.normals.size == oldCount
        val hasUvs = mesh.texCoords0.size == oldCount
        val hasTangents = mesh.tangents0.size == oldCount
        val hasJoints = mesh.joints0.size == oldCount
        val hasWeights = mesh.weights0.size == oldCount

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        oldPositions.forEach { point ->
            minX = minOf(minX, point.x); minY = minOf(minY, point.y); minZ = minOf(minZ, point.z)
            maxX = maxOf(maxX, point.x); maxY = maxOf(maxY, point.y); maxZ = maxOf(maxZ, point.z)
        }
        val diagonal = kotlin.math.sqrt(
            (maxX - minX) * (maxX - minX) +
                (maxY - minY) * (maxY - minY) +
                (maxZ - minZ) * (maxZ - minZ)
        )
        val tolerance = (diagonal * 0.0001f).coerceAtLeast(0.00001f)

        fun component(point: Vec3): Float = when (axis) {
            0 -> point.x
            1 -> point.y
            else -> point.z
        }
        fun setComponent(point: Vec3, value: Float) {
            when (axis) {
                0 -> point.x = value
                1 -> point.y = value
                else -> point.z = value
            }
        }

        val originalPositions = oldPositions.map { point ->
            val copy = point.copy()
            if (mergeCenter && kotlin.math.abs(component(copy)) <= tolerance) {
                setComponent(copy, 0f)
            }
            copy
        }.toMutableList()
        val mirroredPositions = mutableListOf<Vec3>()
        val mirroredNormals = mutableListOf<Vec3>()
        val mirroredUvs = mutableListOf<Vec2>()
        val mirroredTangents = mutableListOf<Vec4>()
        val mirroredJoints = mutableListOf<IntArray>()
        val mirroredWeights = mutableListOf<Vec4>()
        val mirrorIndex = IntArray(oldCount)

        for (index in 0 until oldCount) {
            val original = originalPositions[index]
            if (mergeCenter && kotlin.math.abs(component(original)) <= tolerance) {
                mirrorIndex[index] = index
                continue
            }
            val mirrored = original.copy()
            setComponent(mirrored, -component(original))
            mirrorIndex[index] = originalPositions.size + mirroredPositions.size
            mirroredPositions.add(mirrored)

            if (hasNormals) {
                val normal = mesh.normals[index].copy()
                when (axis) {
                    0 -> normal.x = -normal.x
                    1 -> normal.y = -normal.y
                    else -> normal.z = -normal.z
                }
                mirroredNormals.add(normal)
            }
            if (hasUvs) mirroredUvs.add(mesh.texCoords0[index].copy())
            if (hasTangents) {
                val tangent = mesh.tangents0[index].copy()
                when (axis) {
                    0 -> tangent.x = -tangent.x
                    1 -> tangent.y = -tangent.y
                    else -> tangent.z = -tangent.z
                }
                tangent.w = -tangent.w
                mirroredTangents.add(tangent)
            }
            if (hasJoints) mirroredJoints.add(mesh.joints0[index].copyOf())
            if (hasWeights) mirroredWeights.add(mesh.weights0[index].copy())
        }

        val nextPositions = originalPositions + mirroredPositions
        if (nextPositions.size > MAX_PREVIEW_VERTICES) return false
        val nextIndices = ArrayList<Int>(sourceIndices.size * 2)
        nextIndices.addAll(sourceIndices)
        for (offset in sourceIndices.indices step 3) {
            val a = sourceIndices[offset]
            val b = sourceIndices[offset + 1]
            val c = sourceIndices[offset + 2]
            if (mergeCenter &&
                kotlin.math.abs(component(originalPositions[a])) <= tolerance &&
                kotlin.math.abs(component(originalPositions[b])) <= tolerance &&
                kotlin.math.abs(component(originalPositions[c])) <= tolerance) {
                continue
            }
            nextIndices.add(mirrorIndex[a])
            nextIndices.add(mirrorIndex[c])
            nextIndices.add(mirrorIndex[b])
        }

        mesh.positions.clear()
        mesh.positions.addAll(nextPositions)
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(nextIndices)

        if (hasNormals) {
            val next = mesh.normals.map { it.copy() }.toMutableList()
            next.addAll(mirroredNormals)
            mesh.normals.clear()
            mesh.normals.addAll(next)
        } else mesh.normals.clear()

        if (hasUvs) {
            val next = mesh.texCoords0.map { it.copy() }.toMutableList()
            next.addAll(mirroredUvs)
            mesh.texCoords0.clear()
            mesh.texCoords0.addAll(next)
        } else mesh.texCoords0.clear()

        if (hasTangents) {
            val next = mesh.tangents0.map { it.copy() }.toMutableList()
            next.addAll(mirroredTangents)
            mesh.tangents0.clear()
            mesh.tangents0.addAll(next)
        } else mesh.tangents0.clear()

        if (hasJoints) {
            val next = mesh.joints0.map { it.copyOf() }.toMutableList()
            next.addAll(mirroredJoints)
            mesh.joints0.clear()
            mesh.joints0.addAll(next)
        } else mesh.joints0.clear()

        if (hasWeights) {
            val next = mesh.weights0.map { it.copy() }.toMutableList()
            next.addAll(mirroredWeights)
            mesh.weights0.clear()
            mesh.weights0.addAll(next)
        } else mesh.weights0.clear()

        if (!hasNormals) MeshEditing.recalculateNormals(mesh)
        return true
    }

    private fun smooth(mesh: MeshData, iterations: Int, strength: Float): Boolean {
        val indices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        if (indices.isEmpty() || indices.size % 3 != 0 ||
            indices.any { it !in mesh.positions.indices }) return false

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
        val dx = maxX - minX
        val dy = maxY - minY
        val dz = maxZ - minZ
        val tolerance = (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * 0.00001f)
            .coerceAtLeast(0.000001f)
        data class PointKey(val x: Long, val y: Long, val z: Long)
        fun key(point: Vec3) = PointKey(
            kotlin.math.round(point.x / tolerance).toLong(),
            kotlin.math.round(point.y / tolerance).toLong(),
            kotlin.math.round(point.z / tolerance).toLong()
        )

        val members = linkedMapOf<PointKey, MutableList<Int>>()
        val representatives = linkedMapOf<PointKey, Vec3>()
        mesh.positions.forEachIndexed { index, point ->
            val pointKey = key(point)
            members.getOrPut(pointKey) { mutableListOf() }.add(index)
            representatives.putIfAbsent(pointKey, point.copy())
        }
        val neighbors = members.keys.associateWith { linkedSetOf<PointKey>() }.toMutableMap()
        for (offset in indices.indices step 3) {
            val a = key(mesh.positions[indices[offset]])
            val b = key(mesh.positions[indices[offset + 1]])
            val c = key(mesh.positions[indices[offset + 2]])
            if (a == b || b == c || c == a) continue
            neighbors[a]?.add(b); neighbors[a]?.add(c)
            neighbors[b]?.add(a); neighbors[b]?.add(c)
            neighbors[c]?.add(a); neighbors[c]?.add(b)
        }

        val factor = strength.coerceIn(0.01f, 1f)
        repeat(iterations.coerceIn(1, 2)) {
            val previous = representatives.mapValues { it.value.copy() }
            val next = linkedMapOf<PointKey, Vec3>()
            previous.forEach { (pointKey, point) ->
                val adjacent = neighbors[pointKey].orEmpty()
                if (adjacent.isEmpty()) {
                    next[pointKey] = point
                } else {
                    var x = 0f
                    var y = 0f
                    var z = 0f
                    var count = 0
                    adjacent.forEach { neighbor ->
                        val value = previous[neighbor] ?: return@forEach
                        x += value.x; y += value.y; z += value.z
                        count++
                    }
                    if (count == 0) {
                        next[pointKey] = point
                    } else {
                        val averageX = x / count
                        val averageY = y / count
                        val averageZ = z / count
                        next[pointKey] = Vec3(
                            point.x + (averageX - point.x) * factor,
                            point.y + (averageY - point.y) * factor,
                            point.z + (averageZ - point.z) * factor
                        )
                    }
                }
            }
            representatives.clear()
            representatives.putAll(next)
        }
        members.forEach { (pointKey, vertexIndices) ->
            val position = representatives[pointKey] ?: return@forEach
            vertexIndices.forEach { mesh.positions[it] = position.copy() }
        }
        // The original tangent frame no longer matches the smoothed surface.
        // Clear it so the renderer can derive a new frame from UVs and normals.
        mesh.tangents0.clear()
        MeshEditing.recalculateNormals(mesh)
        return true
    }

    fun applyToSource(node: SceneNode, primitiveKind: String? = null): Boolean {
        val source = node.mesh ?: MeshFactory.create(primitiveKind ?: "CUBE")
        val evaluated = evaluate(source, node.modifiers) ?: return false
        node.mesh = evaluated
        node.modifiers.clear()
        return true
    }
}

/** Basic triangle-level mesh editing utilities for the mobile edit mode. */

object MeshEditing {
    private fun topologyTolerance(mesh:MeshData):Float {
        if(mesh.positions.isEmpty()) return 0.000001f
        var minX=Float.POSITIVE_INFINITY;var minY=Float.POSITIVE_INFINITY;var minZ=Float.POSITIVE_INFINITY
        var maxX=Float.NEGATIVE_INFINITY;var maxY=Float.NEGATIVE_INFINITY;var maxZ=Float.NEGATIVE_INFINITY
        mesh.positions.forEach { p ->
            minX=minOf(minX,p.x);minY=minOf(minY,p.y);minZ=minOf(minZ,p.z)
            maxX=maxOf(maxX,p.x);maxY=maxOf(maxY,p.y);maxZ=maxOf(maxZ,p.z)
        }
        val dx=maxX-minX;val dy=maxY-minY;val dz=maxZ-minZ
        return (kotlin.math.sqrt(dx*dx+dy*dy+dz*dz)*0.00001f).coerceAtLeast(0.000001f)
    }

    fun uniqueEdges(mesh:MeshData):List<Pair<Int,Int>> {
        data class PointKey(val x:Long,val y:Long,val z:Long)
        data class EdgeKey(val first:PointKey,val second:PointKey)
        data class EdgeUse(val firstIndex:Int,val secondIndex:Int,val normal:Vec3)
        val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        val tolerance=topologyTolerance(mesh)
        fun pointKey(point:Vec3)=PointKey(
            kotlin.math.round(point.x/tolerance).toLong(),
            kotlin.math.round(point.y/tolerance).toLong(),
            kotlin.math.round(point.z/tolerance).toLong()
        )
        fun compareKeys(a:PointKey,b:PointKey):Int {
            val x=a.x.compareTo(b.x)
            if(x!=0) return x
            val y=a.y.compareTo(b.y)
            if(y!=0) return y
            return a.z.compareTo(b.z)
        }
        val uses=linkedMapOf<EdgeKey,MutableList<EdgeUse>>()
        for(face in 0 until indices.size/3) {
            val base=face*3
            val triangle=intArrayOf(indices[base],indices[base+1],indices[base+2])
            if(triangle.any { it !in mesh.positions.indices }) continue
            val a=mesh.positions[triangle[0]]
            val b=mesh.positions[triangle[1]]
            val c=mesh.positions[triangle[2]]
            val ab=Vec3(b.x-a.x,b.y-a.y,b.z-a.z)
            val ac=Vec3(c.x-a.x,c.y-a.y,c.z-a.z)
            val raw=Vec3(
                ab.y*ac.z-ab.z*ac.y,
                ab.z*ac.x-ab.x*ac.z,
                ab.x*ac.y-ab.y*ac.x
            )
            val magnitude=kotlin.math.sqrt(raw.x*raw.x+raw.y*raw.y+raw.z*raw.z)
            if(magnitude<=tolerance*tolerance) continue
            val normal=Vec3(raw.x/magnitude,raw.y/magnitude,raw.z/magnitude)
            for(edgeIndex in 0..2) {
                val first=triangle[edgeIndex]
                val second=triangle[(edgeIndex+1)%3]
                val firstKey=pointKey(mesh.positions[first])
                val secondKey=pointKey(mesh.positions[second])
                if(firstKey==secondKey) continue
                val ordered=if(compareKeys(firstKey,secondKey)<=0)
                    EdgeKey(firstKey,secondKey) else EdgeKey(secondKey,firstKey)
                uses.getOrPut(ordered) { mutableListOf() }.add(EdgeUse(first,second,normal))
            }
        }
        val result=mutableListOf<Pair<Int,Int>>()
        uses.values.forEach { edgeUses ->
            // A diagonal shared by two coplanar triangles is not a visible modeling edge.
            // A border or a crease between differently oriented faces remains selectable.
            val visible=edgeUses.size==1 || edgeUses.indices.any { i ->
                (i+1 until edgeUses.size).any { j ->
                    val a=edgeUses[i].normal;val b=edgeUses[j].normal
                    a.x*b.x+a.y*b.y+a.z*b.z<0.995f
                }
            }
            if(visible) {
                val representative=edgeUses.first()
                result.add(representative.firstIndex to representative.secondIndex)
            }
        }
        return result
    }


    fun deleteVertex(mesh:MeshData,vertexIndex:Int):Boolean {
        if(vertexIndex !in mesh.positions.indices) return false
        val oldCount=mesh.positions.size
        val sourceIndices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        val remapped=mutableListOf<Int>()
        for(i in sourceIndices.indices step 3) {
            if(i+2>=sourceIndices.size) break
            val triangle=(0..2).map { sourceIndices[i+it] }
            if(vertexIndex in triangle) continue
            triangle.forEach { index -> remapped.add(if(index>vertexIndex) index-1 else index) }
        }
        mesh.positions.removeAt(vertexIndex)
        if(mesh.normals.size==oldCount) mesh.normals.removeAt(vertexIndex) else mesh.normals.clear()
        if(mesh.texCoords0.size==oldCount) mesh.texCoords0.removeAt(vertexIndex) else mesh.texCoords0.clear()
        if(mesh.tangents0.size==oldCount) mesh.tangents0.removeAt(vertexIndex) else mesh.tangents0.clear()
        if(mesh.joints0.size==oldCount) mesh.joints0.removeAt(vertexIndex) else mesh.joints0.clear()
        if(mesh.weights0.size==oldCount) mesh.weights0.removeAt(vertexIndex) else mesh.weights0.clear()
        if(remapped.isEmpty()) mesh.positions.clear()
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(remapped)
        recalculateNormals(mesh)
        return true
    }

    fun insetTriangle(mesh:MeshData,faceIndex:Int,factor:Float=0.65f):Boolean {
        val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toMutableList() else mesh.triangleIndices.toMutableList()
        val offset=faceIndex*3
        if(offset<0 || offset+2>=indices.size) return false
        val old=intArrayOf(indices[offset],indices[offset+1],indices[offset+2])
        if(old.any { it !in mesh.positions.indices }) return false
        val safeFactor=factor.coerceIn(0.05f,0.95f)
        val sourcePoints=old.map { mesh.positions[it].copy() }
        val center=Vec3(
            (sourcePoints[0].x+sourcePoints[1].x+sourcePoints[2].x)/3f,
            (sourcePoints[0].y+sourcePoints[1].y+sourcePoints[2].y)/3f,
            (sourcePoints[0].z+sourcePoints[1].z+sourcePoints[2].z)/3f
        )
        val hasUvs=mesh.texCoords0.size==mesh.positions.size
        val hasTangents=mesh.tangents0.size==mesh.positions.size
        val hasJoints=mesh.joints0.size==mesh.positions.size
        val hasWeights=mesh.weights0.size==mesh.positions.size
        val inner=IntArray(3)
        for(corner in 0..2) {
            val source=old[corner]
            val point=sourcePoints[corner]
            inner[corner]=mesh.positions.size
            mesh.positions.add(Vec3(
                center.x+(point.x-center.x)*safeFactor,
                center.y+(point.y-center.y)*safeFactor,
                center.z+(point.z-center.z)*safeFactor
            ))
            if(hasUvs) {
                val uv=mesh.texCoords0[source]
                val centroid=Vec2(
                    (mesh.texCoords0[old[0]].x+mesh.texCoords0[old[1]].x+mesh.texCoords0[old[2]].x)/3f,
                    (mesh.texCoords0[old[0]].y+mesh.texCoords0[old[1]].y+mesh.texCoords0[old[2]].y)/3f
                )
                mesh.texCoords0.add(Vec2(
                    centroid.x+(uv.x-centroid.x)*safeFactor,
                    centroid.y+(uv.y-centroid.y)*safeFactor
                ))
            }
            if(hasTangents) mesh.tangents0.add(mesh.tangents0[source].copy())
            if(hasJoints) mesh.joints0.add(mesh.joints0[source].copyOf())
            if(hasWeights) mesh.weights0.add(mesh.weights0[source].copy())
        }
        for(edge in 0..2) {
            val next=(edge+1)%3
            indices.add(old[edge]);indices.add(old[next]);indices.add(inner[next])
            indices.add(old[edge]);indices.add(inner[next]);indices.add(inner[edge])
        }
        indices[offset]=inner[0]
        indices[offset+1]=inner[1]
        indices[offset+2]=inner[2]
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(indices)
        recalculateNormals(mesh)
        return true
    }

    fun deleteTriangle(mesh:MeshData,faceIndex:Int):Boolean {
        val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toMutableList() else mesh.triangleIndices.toMutableList()
        val offset=faceIndex*3
        if(offset<0 || offset+2>=indices.size) return false
        indices.subList(offset,offset+3).clear()
        if(indices.isEmpty()) {
            mesh.positions.clear()
            mesh.normals.clear()
            mesh.texCoords0.clear()
            mesh.tangents0.clear()
            mesh.joints0.clear()
            mesh.weights0.clear()
        }
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(indices)
        recalculateNormals(mesh)
        return true
    }

    fun mergeEdgeVertices(mesh:MeshData,edgeIndex:Int):Boolean {
        val edge=uniqueEdges(mesh).getOrNull(edgeIndex) ?: return false
        val first=mesh.positions.getOrNull(edge.first) ?: return false
        val second=mesh.positions.getOrNull(edge.second) ?: return false
        val tolerance=topologyTolerance(mesh)
        val toleranceSquared=tolerance*tolerance*4f
        fun samePosition(a:Vec3,b:Vec3):Boolean {
            val x=a.x-b.x;val y=a.y-b.y;val z=a.z-b.z
            return x*x+y*y+z*z<=toleranceSquared
        }
        val merged=Vec3(
            (first.x+second.x)*0.5f,
            (first.y+second.y)*0.5f,
            (first.z+second.z)*0.5f
        )
        val groupA=mesh.positions.indices.filter { samePosition(mesh.positions[it],first) }
        val groupB=mesh.positions.indices.filter { samePosition(mesh.positions[it],second) }.toSet()
        if(groupA.isEmpty() || groupB.isEmpty()) return false
        // Triangle-soup importers duplicate vertices at material and UV seams. Collapse
        // every geometric copy of the selected endpoints while keeping per-corner attributes.
        (groupA+groupB).distinct().forEach { index ->
            mesh.positions[index]=merged.copy()
        }
        val sourceIndices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        val remapped=mutableListOf<Int>()
        for(i in sourceIndices.indices step 3) {
            if(i+2>=sourceIndices.size) break
            val triangle=sourceIndices.subList(i,i+3)
            val points=triangle.mapNotNull { mesh.positions.getOrNull(it) }
            if(points.size!=3) continue
            val ab=Vec3(points[1].x-points[0].x,points[1].y-points[0].y,points[1].z-points[0].z)
            val ac=Vec3(points[2].x-points[0].x,points[2].y-points[0].y,points[2].z-points[0].z)
            val cross=Vec3(
                ab.y*ac.z-ab.z*ac.y,
                ab.z*ac.x-ab.x*ac.z,
                ab.x*ac.y-ab.y*ac.x
            )
            val areaSquared=cross.x*cross.x+cross.y*cross.y+cross.z*cross.z
            if(areaSquared>toleranceSquared*toleranceSquared) remapped.addAll(triangle)
        }
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(remapped)
        if(mesh.normals.size==mesh.positions.size) recalculateNormals(mesh)
        else mesh.normals.clear()
        return true
    }

    /**
     * Splits the selected geometric edge in every incident triangle.
     * Triangle-soup meshes are supported: generated midpoint vertices remain duplicated
     * per face so UV and material seams are not accidentally welded.
     */
    /**
     * Moves selected vertices and applies a distance-weighted falloff to nearby
     * vertices. Distances are measured to the closest selected vertex in mesh-local
     * space so UV-seam duplicates at the same position follow the same deformation.
     */
    fun proportionalTranslate(
        mesh: MeshData,
        selectedVertexIndices: Set<Int>,
        delta: Vec3,
        radius: Float,
        falloff: String = "SMOOTH"
    ): Boolean {
        val selected = selectedVertexIndices.filter { it in mesh.positions.indices }
        if (selected.isEmpty() || radius <= 0f) return false
        val centers = selected.map { mesh.positions[it].copy() }
        val safeRadius = radius.coerceAtLeast(0.0001f)
        var changed = false

        mesh.positions.forEach { point ->
            var nearestSquared = Float.POSITIVE_INFINITY
            centers.forEach { center ->
                val dx = point.x - center.x
                val dy = point.y - center.y
                val dz = point.z - center.z
                nearestSquared = minOf(nearestSquared, dx * dx + dy * dy + dz * dz)
            }
            val distance = kotlin.math.sqrt(nearestSquared)
            if (distance <= safeRadius) {
                val t = (1f - distance / safeRadius).coerceIn(0f, 1f)
                val weight = when (falloff) {
                    "LINEAR" -> t
                    "SHARP" -> t * t
                    else -> t * t * (3f - 2f * t)
                }
                if (weight > 0f) {
                    point.x += delta.x * weight
                    point.y += delta.y * weight
                    point.z += delta.z * weight
                    changed = true
                }
            }
        }
        if (changed) recalculateNormals(mesh)
        return changed
    }

    private data class DirectedTriangleEdge(
        val faceIndex: Int,
        val startIndex: Int,
        val endIndex: Int,
        val thirdIndex: Int
    )

    private data class MeshPointKey(val x: Long, val y: Long, val z: Long)
    private data class MeshEdgeKey(val first: MeshPointKey, val second: MeshPointKey)
    private data class SideEdgeCut(
        val first: MeshPointKey,
        val second: MeshPointKey,
        val from: MeshPointKey,
        val amount: Float
    )

    private fun orderedEdgeKey(
        first: MeshPointKey,
        second: MeshPointKey
    ): Pair<MeshPointKey, MeshPointKey> {
        val ordered = if (compareValuesBy(
                first, second, { it.x }, { it.y }, { it.z }
            ) <= 0) first to second else second to first
        return ordered
    }

    private fun meshPointKey(point: Vec3, tolerance: Float) = MeshPointKey(
        kotlin.math.round(point.x / tolerance).toLong(),
        kotlin.math.round(point.y / tolerance).toLong(),
        kotlin.math.round(point.z / tolerance).toLong()
    )

    private fun directedFacesForEdge(
        mesh: MeshData,
        edge: Pair<Int, Int>,
        indices: List<Int>
    ): List<DirectedTriangleEdge> {
        val tolerance = topologyTolerance(mesh).coerceAtLeast(0.000001f)
        val firstKey = meshPointKey(mesh.positions[edge.first], tolerance)
        val secondKey = meshPointKey(mesh.positions[edge.second], tolerance)
        val result = mutableListOf<DirectedTriangleEdge>()

        for (faceIndex in 0 until indices.size / 3) {
            val offset = faceIndex * 3
            val triangle = intArrayOf(indices[offset], indices[offset + 1], indices[offset + 2])
            if (triangle.any { it !in mesh.positions.indices }) continue
            for (corner in 0..2) {
                val start = triangle[corner]
                val end = triangle[(corner + 1) % 3]
                val startKey = meshPointKey(mesh.positions[start], tolerance)
                val endKey = meshPointKey(mesh.positions[end], tolerance)
                val matches = (startKey == firstKey && endKey == secondKey) ||
                    (startKey == secondKey && endKey == firstKey)
                if (matches) {
                    val third = triangle[(corner + 2) % 3]
                    result.add(DirectedTriangleEdge(faceIndex, start, end, third))
                    break
                }
            }
        }
        return result
    }

    private fun appendInterpolatedVertex(
        mesh: MeshData,
        first: Int,
        second: Int,
        amount: Float,
        hasUvs: Boolean,
        hasTangents: Boolean,
        hasJoints: Boolean,
        hasWeights: Boolean
    ): Int {
        val t = amount.coerceIn(0f, 1f)
        val a = mesh.positions[first]
        val b = mesh.positions[second]
        val index = mesh.positions.size
        mesh.positions.add(Vec3(
            a.x + (b.x - a.x) * t,
            a.y + (b.y - a.y) * t,
            a.z + (b.z - a.z) * t
        ))

        if (hasUvs) {
            val ua = mesh.texCoords0[first]
            val ub = mesh.texCoords0[second]
            mesh.texCoords0.add(Vec2(
                ua.x + (ub.x - ua.x) * t,
                ua.y + (ub.y - ua.y) * t
            ))
        }
        if (hasTangents) {
            val ta = mesh.tangents0[first]
            val tb = mesh.tangents0[second]
            val x = ta.x + (tb.x - ta.x) * t
            val y = ta.y + (tb.y - ta.y) * t
            val z = ta.z + (tb.z - ta.z) * t
            val length = kotlin.math.sqrt(x * x + y * y + z * z).coerceAtLeast(0.000001f)
            mesh.tangents0.add(Vec4(
                x / length, y / length, z / length,
                if (t < 0.5f) ta.w else tb.w
            ))
        }
        if (hasJoints && hasWeights) {
            val influences = linkedMapOf<Int, Float>()
            fun add(vertex: Int, factor: Float) {
                val joints = mesh.joints0[vertex]
                val weights = mesh.weights0[vertex]
                val values = floatArrayOf(weights.x, weights.y, weights.z, weights.w)
                for (slot in 0 until minOf(4, joints.size)) {
                    if (values[slot] > 0f) {
                        influences[joints[slot]] =
                            (influences[joints[slot]] ?: 0f) + values[slot] * factor
                    }
                }
            }
            add(first, 1f - t)
            add(second, t)
            val strongest = influences.entries.sortedByDescending { it.value }.take(4)
            val total = strongest.sumOf { it.value.toDouble() }.toFloat().coerceAtLeast(0.000001f)
            val joints = IntArray(4)
            val weights = FloatArray(4)
            strongest.forEachIndexed { slot, influence ->
                joints[slot] = influence.key
                weights[slot] = influence.value / total
            }
            mesh.joints0.add(joints)
            mesh.weights0.add(Vec4(weights[0], weights[1], weights[2], weights[3]))
        }

        if (mesh.texCoords0.isNotEmpty() && mesh.texCoords0.size != mesh.positions.size) mesh.texCoords0.clear()
        if (mesh.tangents0.isNotEmpty() && mesh.tangents0.size != mesh.positions.size) mesh.tangents0.clear()
        if (mesh.joints0.size != mesh.positions.size || mesh.weights0.size != mesh.positions.size) {
            if (mesh.joints0.isNotEmpty() || mesh.weights0.isNotEmpty()) {
                mesh.joints0.clear()
                mesh.weights0.clear()
            }
        }
        return index
    }

    /**
     * Chamfers one interior manifold edge by replacing its two triangles with
     * two inset outer triangles and a narrow two-triangle bevel strip.
     * Width is a fraction of each adjacent triangle side toward its third vertex.
     */
    fun bevelEdge(mesh: MeshData, edgeIndex: Int, width: Float = 0.15f): Boolean {
        if (mesh.positions.size < 4) return false
        val tolerance = topologyTolerance(mesh).coerceAtLeast(0.000001f)
        val edge = uniqueEdges(mesh).getOrNull(edgeIndex) ?: return false
        val source = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        if (source.size < 6 || source.size % 3 != 0 ||
            source.any { it !in mesh.positions.indices }) return false

        val adjacent = directedFacesForEdge(mesh, edge, source)
        if (adjacent.size != 2 || adjacent[0].faceIndex == adjacent[1].faceIndex) return false
        val firstKey = meshPointKey(mesh.positions[edge.first], tolerance)
        val directions = adjacent.map { face ->
            meshPointKey(mesh.positions[face.startIndex], tolerance) == firstKey
        }
        if (directions[0] == directions[1]) return false

        val safeWidth = width.coerceIn(0.02f, 0.40f)
        val targetFaces = adjacent.map { it.faceIndex }.toSet()
        fun sideCut(startIndex: Int, endIndex: Int): SideEdgeCut {
            val from = meshPointKey(mesh.positions[startIndex], tolerance)
            val to = meshPointKey(mesh.positions[endIndex], tolerance)
            val ordered = orderedEdgeKey(from, to)
            return SideEdgeCut(ordered.first, ordered.second, from, safeWidth)
        }
        val cuts = adjacent.flatMap { face ->
            listOf(
                sideCut(face.startIndex, face.thirdIndex),
                sideCut(face.endIndex, face.thirdIndex)
            )
        }
        if (cuts.map { MeshEdgeKey(it.first, it.second) }.toSet().size != 4) return false

        // Every side edge must be manifold or a boundary. If it has a neighbor,
        // split that neighboring triangle too, preventing a T-junction.
        val neighborCuts = linkedMapOf<Int, Pair<SideEdgeCut, DirectedTriangleEdge>>()
        for (cut in cuts) {
            val matchingFaces = mutableListOf<DirectedTriangleEdge>()
            for (faceIndex in 0 until source.size / 3) {
                val offset = faceIndex * 3
                val triangle = intArrayOf(source[offset], source[offset + 1], source[offset + 2])
                if (triangle.any { it !in mesh.positions.indices }) continue
                for (corner in 0..2) {
                    val startIndex = triangle[corner]
                    val endIndex = triangle[(corner + 1) % 3]
                    val startKey = meshPointKey(mesh.positions[startIndex], tolerance)
                    val endKey = meshPointKey(mesh.positions[endIndex], tolerance)
                    val matches = (startKey == cut.first && endKey == cut.second) ||
                        (startKey == cut.second && endKey == cut.first)
                    if (matches) {
                        matchingFaces.add(
                            DirectedTriangleEdge(
                                faceIndex, startIndex, endIndex, triangle[(corner + 2) % 3]
                            )
                        )
                        break
                    }
                }
            }
            if (matchingFaces.isEmpty() || matchingFaces.size > 2) return false
            matchingFaces.filter { it.faceIndex !in targetFaces }.forEach { neighbor ->
                if (neighborCuts.put(neighbor.faceIndex, cut to neighbor) != null) return false
            }
        }

        val sourceCount = mesh.positions.size
        val hasUvs = mesh.texCoords0.size == sourceCount
        val hasTangents = mesh.tangents0.size == sourceCount
        val hasJoints = mesh.joints0.size == sourceCount
        val hasWeights = mesh.weights0.size == sourceCount
        val innerFirst = mutableListOf<Int>()
        val innerSecond = mutableListOf<Int>()
        val outerTriangles = mutableListOf<Int>()

        adjacent.forEach { face ->
            val nearStart = appendInterpolatedVertex(
                mesh, face.startIndex, face.thirdIndex, safeWidth,
                hasUvs, hasTangents, hasJoints, hasWeights
            )
            val nearEnd = appendInterpolatedVertex(
                mesh, face.endIndex, face.thirdIndex, safeWidth,
                hasUvs, hasTangents, hasJoints, hasWeights
            )
            val startKey = meshPointKey(mesh.positions[face.startIndex], tolerance)
            if (startKey == firstKey) {
                innerFirst.add(nearStart)
                innerSecond.add(nearEnd)
            } else {
                innerFirst.add(nearEnd)
                innerSecond.add(nearStart)
            }
            outerTriangles.add(face.thirdIndex)
            outerTriangles.add(nearStart)
            outerTriangles.add(nearEnd)
        }
        if (innerFirst.size != 2 || innerSecond.size != 2) return false

        val remaining = mutableListOf<Int>()
        for (faceIndex in 0 until source.size / 3) {
            if (faceIndex in targetFaces) continue
            val offset = faceIndex * 3
            val neighbor = neighborCuts[faceIndex]
            if (neighbor == null) {
                remaining.add(source[offset])
                remaining.add(source[offset + 1])
                remaining.add(source[offset + 2])
                continue
            }
            val (cut, directed) = neighbor
            val localStart = meshPointKey(mesh.positions[directed.startIndex], tolerance)
            val localAmount = if (localStart == cut.from) cut.amount else 1f - cut.amount
            val split = appendInterpolatedVertex(
                mesh, directed.startIndex, directed.endIndex, localAmount,
                hasUvs, hasTangents, hasJoints, hasWeights
            )
            remaining.add(directed.startIndex)
            remaining.add(split)
            remaining.add(directed.thirdIndex)
            remaining.add(split)
            remaining.add(directed.endIndex)
            remaining.add(directed.thirdIndex)
        }
        remaining.addAll(outerTriangles)

        val firstFaceStartsAtFirst = meshPointKey(
            mesh.positions[adjacent[0].startIndex], tolerance
        ) == firstKey
        if (firstFaceStartsAtFirst) {
            remaining.add(innerFirst[0]); remaining.add(innerFirst[1]); remaining.add(innerSecond[1])
            remaining.add(innerFirst[0]); remaining.add(innerSecond[1]); remaining.add(innerSecond[0])
        } else {
            remaining.add(innerFirst[0]); remaining.add(innerSecond[0]); remaining.add(innerSecond[1])
            remaining.add(innerFirst[0]); remaining.add(innerSecond[1]); remaining.add(innerFirst[1])
        }

        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(remaining)
        recalculateNormals(mesh)
        return true
    }

    /**
     * Splits one visible boundary or manifold edge at a proportional point.
     * This is an edge split for triangular meshes, not a quad-based loop cut.
     */

    private fun clearMeshGeometry(mesh: MeshData) {
        mesh.positions.clear()
        mesh.triangleIndices.clear()
        mesh.normals.clear()
        mesh.texCoords0.clear()
        mesh.tangents0.clear()
        mesh.joints0.clear()
        mesh.weights0.clear()
    }

    fun deleteVertices(mesh: MeshData, vertexIndices: Set<Int>): Boolean {
        val oldCount = mesh.positions.size
        val removed = vertexIndices.filterTo(hashSetOf()) { it in 0 until oldCount }
        if (removed.isEmpty()) return false

        val remap = IntArray(oldCount) { -1 }
        val nextPositions = mutableListOf<Vec3>()
        for (index in 0 until oldCount) {
            if (index in removed) continue
            remap[index] = nextPositions.size
            nextPositions.add(mesh.positions[index].copy())
        }

        val sourceIndices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        val nextIndices = mutableListOf<Int>()
        for (offset in sourceIndices.indices step 3) {
            if (offset + 2 >= sourceIndices.size) break
            val triangle = intArrayOf(
                sourceIndices[offset], sourceIndices[offset + 1], sourceIndices[offset + 2]
            )
            if (triangle.any { it !in 0 until oldCount || it in removed }) continue
            val a = remap[triangle[0]]
            val b = remap[triangle[1]]
            val c = remap[triangle[2]]
            if (a < 0 || b < 0 || c < 0 || a == b || b == c || c == a) continue
            nextIndices.add(a)
            nextIndices.add(b)
            nextIndices.add(c)
        }

        if (mesh.normals.size == oldCount) {
            val next = mesh.normals.filterIndexed { index, _ -> index !in removed }.map { it.copy() }
            mesh.normals.clear()
            mesh.normals.addAll(next)
        } else mesh.normals.clear()

        if (mesh.texCoords0.size == oldCount) {
            val next = mesh.texCoords0.filterIndexed { index, _ -> index !in removed }.map { it.copy() }
            mesh.texCoords0.clear()
            mesh.texCoords0.addAll(next)
        } else mesh.texCoords0.clear()

        if (mesh.tangents0.size == oldCount) {
            val next = mesh.tangents0.filterIndexed { index, _ -> index !in removed }.map { it.copy() }
            mesh.tangents0.clear()
            mesh.tangents0.addAll(next)
        } else mesh.tangents0.clear()

        if (mesh.joints0.size == oldCount) {
            val next = mesh.joints0.filterIndexed { index, _ -> index !in removed }.map { it.copyOf() }
            mesh.joints0.clear()
            mesh.joints0.addAll(next)
        } else mesh.joints0.clear()

        if (mesh.weights0.size == oldCount) {
            val next = mesh.weights0.filterIndexed { index, _ -> index !in removed }.map { it.copy() }
            mesh.weights0.clear()
            mesh.weights0.addAll(next)
        } else mesh.weights0.clear()

        if (nextIndices.isEmpty()) {
            clearMeshGeometry(mesh)
        } else {
            mesh.positions.clear()
            mesh.positions.addAll(nextPositions)
            mesh.triangleIndices.clear()
            mesh.triangleIndices.addAll(nextIndices)
            recalculateNormals(mesh)
        }
        return true
    }

    /** Removes several triangle faces without rebuilding or reordering vertices. */
    fun deleteTriangles(mesh: MeshData, faceIndices: Set<Int>): Boolean {
        val source = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        val faceCount = source.size / 3
        val removed = faceIndices.filterTo(hashSetOf()) { it in 0 until faceCount }
        if (removed.isEmpty()) return false

        val next = ArrayList<Int>((faceCount - removed.size).coerceAtLeast(0) * 3)
        for (face in 0 until faceCount) {
            if (face in removed) continue
            val offset = face * 3
            val a = source[offset]
            val b = source[offset + 1]
            val c = source[offset + 2]
            if (a !in mesh.positions.indices || b !in mesh.positions.indices ||
                c !in mesh.positions.indices || a == b || b == c || c == a) continue
            next.add(a)
            next.add(b)
            next.add(c)
        }
        if (next.isEmpty()) {
            clearMeshGeometry(mesh)
        } else {
            mesh.triangleIndices.clear()
            mesh.triangleIndices.addAll(next)
            recalculateNormals(mesh)
        }
        return true
    }

    /**
     * Merges the endpoints of a set of visible edges. Geometric copies at UV or
     * material seams follow the same merge. Separate edge groups stay separate.
     */
    fun mergeEdges(mesh: MeshData, edgeIndices: Set<Int>): Boolean {
        if (mesh.positions.size < 2) return false
        val edges = uniqueEdges(mesh)
        val selected = edgeIndices.mapNotNull { edges.getOrNull(it) }
        if (selected.isEmpty()) return false

        val parent = IntArray(mesh.positions.size) { it }
        val rank = IntArray(mesh.positions.size)

        fun find(value: Int): Int {
            var root = value
            while (parent[root] != root) root = parent[root]
            var current = value
            while (parent[current] != current) {
                val next = parent[current]
                parent[current] = root
                current = next
            }
            return root
        }

        fun union(first: Int, second: Int) {
            var a = find(first)
            var b = find(second)
            if (a == b) return
            if (rank[a] < rank[b]) {
                val swap = a
                a = b
                b = swap
            }
            parent[b] = a
            if (rank[a] == rank[b]) rank[a]++
        }

        data class PointKey(val x: Long, val y: Long, val z: Long)
        val tolerance = topologyTolerance(mesh).coerceAtLeast(0.000001f)
        val duplicates = HashMap<PointKey, Int>()
        mesh.positions.forEachIndexed { index, point ->
            val key = PointKey(
                kotlin.math.round(point.x / tolerance).toLong(),
                kotlin.math.round(point.y / tolerance).toLong(),
                kotlin.math.round(point.z / tolerance).toLong()
            )
            val previous = duplicates.putIfAbsent(key, index)
            if (previous != null) union(previous, index)
        }

        selected.forEach { (first, second) ->
            if (first in mesh.positions.indices && second in mesh.positions.indices) union(first, second)
        }

        val selectedRoots = selected.flatMap { listOf(it.first, it.second) }
            .filter { it in mesh.positions.indices }
            .map { find(it) }
            .toSet()
        if (selectedRoots.isEmpty()) return false

        val groups = mesh.positions.indices.groupBy { find(it) }
        selectedRoots.forEach { root ->
            val members = groups[root] ?: return@forEach
            if (members.size < 2) return@forEach
            val center = Vec3()
            members.forEach { index ->
                val point = mesh.positions[index]
                center.x += point.x
                center.y += point.y
                center.z += point.z
            }
            val count = members.size.toFloat()
            center.x /= count
            center.y /= count
            center.z /= count
            members.forEach { index -> mesh.positions[index] = center.copy() }
        }

        val source = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        val next = mutableListOf<Int>()
        val areaThreshold = tolerance * tolerance
        for (offset in source.indices step 3) {
            if (offset + 2 >= source.size) break
            val aIndex = source[offset]
            val bIndex = source[offset + 1]
            val cIndex = source[offset + 2]
            if (aIndex !in mesh.positions.indices || bIndex !in mesh.positions.indices ||
                cIndex !in mesh.positions.indices) continue
            val a = mesh.positions[aIndex]
            val b = mesh.positions[bIndex]
            val c = mesh.positions[cIndex]
            val ab = Vec3(b.x - a.x, b.y - a.y, b.z - a.z)
            val ac = Vec3(c.x - a.x, c.y - a.y, c.z - a.z)
            val cross = Vec3(
                ab.y * ac.z - ab.z * ac.y,
                ab.z * ac.x - ab.x * ac.z,
                ab.x * ac.y - ab.y * ac.x
            )
            val areaSquared = cross.x * cross.x + cross.y * cross.y + cross.z * cross.z
            if (aIndex != bIndex && bIndex != cIndex && cIndex != aIndex &&
                areaSquared > areaThreshold * areaThreshold) {
                next.add(aIndex)
                next.add(bIndex)
                next.add(cIndex)
            }
        }
        if (next.isEmpty()) {
            clearMeshGeometry(mesh)
        } else {
            mesh.triangleIndices.clear()
            mesh.triangleIndices.addAll(next)
            recalculateNormals(mesh)
        }
        return true
    }

    fun splitEdge(mesh: MeshData, edgeIndex: Int, factor: Float = 0.5f): Boolean {
        val selected = uniqueEdges(mesh).getOrNull(edgeIndex) ?: return false
        val targetA = mesh.positions.getOrNull(selected.first) ?: return false
        val targetB = mesh.positions.getOrNull(selected.second) ?: return false
        val tolerance = topologyTolerance(mesh).coerceAtLeast(0.000001f) * 2f
        val toleranceSquared = tolerance * tolerance
        fun samePoint(a: Vec3, b: Vec3): Boolean {
            val x = a.x - b.x
            val y = a.y - b.y
            val z = a.z - b.z
            return x * x + y * y + z * z <= toleranceSquared
        }
        val source = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        if (source.size < 3 || source.size % 3 != 0) return false
        val originalCount = mesh.positions.size
        val hasUvs = mesh.texCoords0.size == originalCount
        val hasTangents = mesh.tangents0.size == originalCount
        val hasJoints = mesh.joints0.size == originalCount
        val hasWeights = mesh.weights0.size == originalCount
        val safeFactor = factor.coerceIn(0.05f, 0.95f)
        val output = mutableListOf<Int>()
        var splitCount = 0

        fun midpoint(first: Int, second: Int): Int {
            val a = mesh.positions[first]
            val b = mesh.positions[second]
            val index = mesh.positions.size
            mesh.positions.add(Vec3(
                a.x + (b.x - a.x) * safeFactor,
                a.y + (b.y - a.y) * safeFactor,
                a.z + (b.z - a.z) * safeFactor
            ))
            if (hasUvs) {
                val ua = mesh.texCoords0[first]
                val ub = mesh.texCoords0[second]
                mesh.texCoords0.add(Vec2(
                    ua.x + (ub.x - ua.x) * safeFactor,
                    ua.y + (ub.y - ua.y) * safeFactor
                ))
            }
            if (hasTangents) {
                val ta = mesh.tangents0[first]
                val tb = mesh.tangents0[second]
                mesh.tangents0.add(Vec4(
                    ta.x + (tb.x - ta.x) * safeFactor,
                    ta.y + (tb.y - ta.y) * safeFactor,
                    ta.z + (tb.z - ta.z) * safeFactor,
                    if (ta.w == tb.w) ta.w else 1f
                ))
            }
            if (hasJoints) mesh.joints0.add(mesh.joints0[first].copyOf())
            if (hasWeights) {
                val wa = mesh.weights0[first]
                val wb = mesh.weights0[second]
                mesh.weights0.add(Vec4(
                    (wa.x + wb.x) * 0.5f,
                    (wa.y + wb.y) * 0.5f,
                    (wa.z + wb.z) * 0.5f,
                    (wa.w + wb.w) * 0.5f
                ))
            }
            return index
        }

        for (i in source.indices step 3) {
            val a = source[i]
            val b = source[i + 1]
            val c = source[i + 2]
            if (a !in 0 until originalCount || b !in 0 until originalCount || c !in 0 until originalCount) return false
            val points = listOf(mesh.positions[a], mesh.positions[b], mesh.positions[c])
            var edgeSlot = -1
            var edgeStart = -1
            var edgeEnd = -1
            for (slot in 0..2) {
                val start = slot
                val end = (slot + 1) % 3
                val p0 = points[start]
                val p1 = points[end]
                if ((samePoint(p0, targetA) && samePoint(p1, targetB)) ||
                    (samePoint(p0, targetB) && samePoint(p1, targetA))) {
                    edgeSlot = slot
                    edgeStart = when (slot) { 0 -> a; 1 -> b; else -> c }
                    edgeEnd = when (slot) { 0 -> b; 1 -> c; else -> a }
                    break
                }
            }
            if (edgeSlot < 0) {
                output.add(a); output.add(b); output.add(c)
                continue
            }
            val opposite = when (edgeSlot) { 0 -> c; 1 -> a; else -> b }
            val middle = midpoint(edgeStart, edgeEnd)
            output.add(edgeStart); output.add(middle); output.add(opposite)
            output.add(middle); output.add(edgeEnd); output.add(opposite)
            splitCount++
        }
        if (splitCount == 0) return false
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(output)
        recalculateNormals(mesh)
        return true
    }

    fun subdivide(mesh: MeshData, levels: Int = 1): Boolean {
        val requestedLevels = levels.coerceIn(1, 2)
        val initialIndices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.count() else mesh.triangleIndices.count()
        val initialFaces = initialIndices / 3
        val faceMultiplier = if (requestedLevels == 2) 16L else 4L
        val conservativeVertexGrowth = initialFaces.toLong() * if (requestedLevels == 2) 15L else 3L
        // Preflight both levels so a refused second level never leaves a half-applied edit.
        if (initialFaces.toLong() * faceMultiplier > 180_000L ||
            mesh.positions.size.toLong() + conservativeVertexGrowth > 250_000L) return false
        repeat(requestedLevels) {
            val sourceIndices = if (mesh.triangleIndices.isEmpty())
                mesh.positions.indices.toList() else mesh.triangleIndices.toList()
            val faceCount = sourceIndices.size / 3
            if (faceCount == 0 || faceCount * 4 > 180_000) return false
            if (mesh.positions.size + faceCount * 3 > 250_000) return false

            val oldCount = mesh.positions.size
            val hasUvs = mesh.texCoords0.size == oldCount
            val hasTangents = mesh.tangents0.size == oldCount
            val hasJoints = mesh.joints0.size == oldCount
            val hasWeights = mesh.weights0.size == oldCount

            data class VertexKey(
                val x: Long, val y: Long, val z: Long,
                val u: Long, val v: Long
            )
            data class EdgeKey(val first: VertexKey, val second: VertexKey)

            val tolerance = topologyTolerance(mesh).coerceAtLeast(0.000001f)
            fun vertexKey(index: Int): VertexKey {
                val p = mesh.positions[index]
                val uv = if (hasUvs) mesh.texCoords0[index] else Vec2()
                return VertexKey(
                    kotlin.math.round(p.x / tolerance).toLong(),
                    kotlin.math.round(p.y / tolerance).toLong(),
                    kotlin.math.round(p.z / tolerance).toLong(),
                    kotlin.math.round(uv.x * 100000f).toLong(),
                    kotlin.math.round(uv.y * 100000f).toLong()
                )
            }
            fun edgeKey(a: Int, b: Int): EdgeKey {
                val ka = vertexKey(a)
                val kb = vertexKey(b)
                val compare = compareValuesBy(
                    ka, kb,
                    { it.x }, { it.y }, { it.z }, { it.u }, { it.v }
                )
                return if (compare <= 0) EdgeKey(ka, kb) else EdgeKey(kb, ka)
            }

            val midpointIndices = linkedMapOf<EdgeKey, Int>()
            val outputIndices = ArrayList<Int>(faceCount * 12)

            fun midpoint(a: Int, b: Int): Int {
                val key = edgeKey(a, b)
                midpointIndices[key]?.let { return it }

                val pa = mesh.positions[a]
                val pb = mesh.positions[b]
                val result = mesh.positions.size
                mesh.positions.add(Vec3(
                    (pa.x + pb.x) * 0.5f,
                    (pa.y + pb.y) * 0.5f,
                    (pa.z + pb.z) * 0.5f
                ))
                if (hasUvs) {
                    val ua = mesh.texCoords0[a]
                    val ub = mesh.texCoords0[b]
                    mesh.texCoords0.add(Vec2((ua.x + ub.x) * 0.5f, (ua.y + ub.y) * 0.5f))
                }
                if (hasTangents) {
                    val ta = mesh.tangents0[a]
                    val tb = mesh.tangents0[b]
                    val tangent = Vec3(ta.x + tb.x, ta.y + tb.y, ta.z + tb.z)
                    val length = kotlin.math.sqrt(tangent.x*tangent.x + tangent.y*tangent.y + tangent.z*tangent.z)
                        .coerceAtLeast(0.000001f)
                    mesh.tangents0.add(Vec4(
                        tangent.x / length, tangent.y / length, tangent.z / length,
                        if (ta.w + tb.w >= 0f) 1f else -1f
                    ))
                }
                if (hasJoints && hasWeights) {
                    val combined = linkedMapOf<Int, Float>()
                    fun addInfluences(vertex: Int) {
                        val joints = mesh.joints0[vertex]
                        val weights = mesh.weights0[vertex]
                        val values = floatArrayOf(weights.x, weights.y, weights.z, weights.w)
                        for (slot in 0 until minOf(4, joints.size)) {
                            if (values[slot] > 0f) {
                                combined[joints[slot]] = (combined[joints[slot]] ?: 0f) + values[slot] * 0.5f
                            }
                        }
                    }
                    addInfluences(a)
                    addInfluences(b)
                    val strongest = combined.entries.sortedByDescending { it.value }.take(4)
                    val total = strongest.sumOf { it.value.toDouble() }.toFloat().coerceAtLeast(0.000001f)
                    val jointSlots = IntArray(4)
                    val weightSlots = FloatArray(4)
                    strongest.forEachIndexed { slot, influence ->
                        jointSlots[slot] = influence.key
                        weightSlots[slot] = influence.value / total
                    }
                    mesh.joints0.add(jointSlots)
                    mesh.weights0.add(Vec4(weightSlots[0], weightSlots[1], weightSlots[2], weightSlots[3]))
                }
                midpointIndices[key] = result
                return result
            }

            for (face in 0 until faceCount) {
                val offset = face * 3
                val a = sourceIndices[offset]
                val b = sourceIndices[offset + 1]
                val d = sourceIndices[offset + 2]
                if (a !in 0 until oldCount || b !in 0 until oldCount || d !in 0 until oldCount) continue
                val ab = midpoint(a, b)
                val bd = midpoint(b, d)
                val da = midpoint(d, a)
                outputIndices.add(a); outputIndices.add(ab); outputIndices.add(da)
                outputIndices.add(ab); outputIndices.add(b); outputIndices.add(bd)
                outputIndices.add(da); outputIndices.add(bd); outputIndices.add(d)
                outputIndices.add(ab); outputIndices.add(bd); outputIndices.add(da)
            }

            mesh.triangleIndices.clear()
            mesh.triangleIndices.addAll(outputIndices)
            mesh.normals.clear()
            recalculateNormals(mesh)
        }
        return true
    }

    fun recalculateNormals(mesh: MeshData) {
        val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        val normals=MutableList(mesh.positions.size) { Vec3() }
        for(i in indices.indices step 3) {
            if(i+2>=indices.size) break
            val ia=indices[i]; val ib=indices[i+1]; val ic=indices[i+2]
            if(ia !in mesh.positions.indices || ib !in mesh.positions.indices || ic !in mesh.positions.indices) continue
            val a=mesh.positions[ia]; val b=mesh.positions[ib]; val c=mesh.positions[ic]
            val ab=Vec3(b.x-a.x,b.y-a.y,b.z-a.z)
            val ac=Vec3(c.x-a.x,c.y-a.y,c.z-a.z)
            val n=Vec3(ab.y*ac.z-ab.z*ac.y,ab.z*ac.x-ab.x*ac.z,ab.x*ac.y-ab.y*ac.x)
            listOf(ia,ib,ic).forEach { index ->
                normals[index].x+=n.x; normals[index].y+=n.y; normals[index].z+=n.z
            }
        }
        normals.forEach { n ->
            val length=kotlin.math.sqrt(n.x*n.x+n.y*n.y+n.z*n.z).coerceAtLeast(0.00001f)
            n.x/=length; n.y/=length; n.z/=length
        }
        mesh.normals.clear()
        mesh.normals.addAll(normals)
    }

    fun extrudeTriangle(mesh: MeshData, faceIndex: Int, distance: Float): Boolean {
        val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toMutableList() else mesh.triangleIndices.toMutableList()
        val offset=faceIndex*3
        if(offset<0 || offset+2>=indices.size) return false
        val old=intArrayOf(indices[offset],indices[offset+1],indices[offset+2])
        if(old.any { it !in mesh.positions.indices }) return false
        val a=mesh.positions[old[0]]; val b=mesh.positions[old[1]]; val c=mesh.positions[old[2]]
        val ab=Vec3(b.x-a.x,b.y-a.y,b.z-a.z)
        val ac=Vec3(c.x-a.x,c.y-a.y,c.z-a.z)
        val normal=Vec3(ab.y*ac.z-ab.z*ac.y,ab.z*ac.x-ab.x*ac.z,ab.x*ac.y-ab.y*ac.x)
        val magnitude=kotlin.math.sqrt(normal.x*normal.x+normal.y*normal.y+normal.z*normal.z).coerceAtLeast(0.00001f)
        normal.x=normal.x/magnitude*distance
        normal.y=normal.y/magnitude*distance
        normal.z=normal.z/magnitude*distance
        val hasUvs=mesh.texCoords0.size==mesh.positions.size
        val hasTangents=mesh.tangents0.size==mesh.positions.size
        val hasJoints=mesh.joints0.size==mesh.positions.size
        val hasWeights=mesh.weights0.size==mesh.positions.size
        val added=IntArray(3)
        for(corner in 0..2) {
            val source=old[corner]
            val p=mesh.positions[source]
            added[corner]=mesh.positions.size
            mesh.positions.add(Vec3(p.x+normal.x,p.y+normal.y,p.z+normal.z))
            if(hasUvs) mesh.texCoords0.add(mesh.texCoords0[source].copy())
            if(hasTangents) mesh.tangents0.add(mesh.tangents0[source].copy())
            if(hasJoints) mesh.joints0.add(mesh.joints0[source].copyOf())
            if(hasWeights) mesh.weights0.add(mesh.weights0[source].copy())
        }
        for(edge in 0..2) {
            val next=(edge+1)%3
            indices.add(old[edge]); indices.add(old[next]); indices.add(added[next])
            indices.add(old[edge]); indices.add(added[next]); indices.add(added[edge])
        }
        indices.add(added[0]); indices.add(added[1]); indices.add(added[2])
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(indices)
        recalculateNormals(mesh)
        return true
    }

    fun flipNormals(mesh: MeshData) {
        val indices=if(mesh.triangleIndices.isEmpty()) mesh.positions.indices.toMutableList() else mesh.triangleIndices.toMutableList()
        for(i in indices.indices step 3) {
            if(i+2>=indices.size) break
            val temp=indices[i+1]; indices[i+1]=indices[i+2]; indices[i+2]=temp
        }
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(indices)
        mesh.normals.forEach { it.x=-it.x; it.y=-it.y; it.z=-it.z }
    }
}

data class UvIsland(
    val faceIndices: Set<Int>,
    val vertexIndices: Set<Int>,
    val sharedVertexIndices: Set<Int> = emptySet()
)

/** UV0 island analysis and lightweight layout operations for triangle meshes. */
object UvEditing {
    private data class PositionKey(val x: Long, val y: Long, val z: Long)
    private data class UvKey(val u: Long, val v: Long)
    private data class GeometricEdgeKey(val first: PositionKey, val second: PositionKey)
    private data class EdgeUse(
        val face: Int,
        val firstVertex: Int,
        val secondVertex: Int,
        val firstUv: UvKey,
        val secondUv: UvKey
    )

    private fun positionKey(point: Vec3, tolerance: Float) = PositionKey(
        kotlin.math.round(point.x / tolerance).toLong(),
        kotlin.math.round(point.y / tolerance).toLong(),
        kotlin.math.round(point.z / tolerance).toLong()
    )

    private fun uvKey(point: Vec2) = UvKey(
        kotlin.math.round(point.x * 100_000f).toLong(),
        kotlin.math.round(point.y * 100_000f).toLong()
    )

    fun islands(mesh: MeshData): List<UvIsland> {
        // Bound topology analysis on mobile to avoid large edge maps on heavy imported assets.
        if (mesh.positions.isEmpty() || mesh.positions.size > 120_000 ||
            mesh.texCoords0.size != mesh.positions.size) return emptyList()
        val indices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices
        val faceCount = indices.size / 3
        if (faceCount == 0 || faceCount > 120_000) return emptyList()

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        mesh.positions.forEach { p ->
            minX = minOf(minX, p.x); minY = minOf(minY, p.y); minZ = minOf(minZ, p.z)
            maxX = maxOf(maxX, p.x); maxY = maxOf(maxY, p.y); maxZ = maxOf(maxZ, p.z)
        }
        val dx = maxX - minX
        val dy = maxY - minY
        val dz = maxZ - minZ
        val tolerance = (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * 0.00001f)
            .coerceAtLeast(0.000001f)

        val parent = IntArray(faceCount) { it }
        val rank = IntArray(faceCount)
        fun find(value: Int): Int {
            var root = value
            while (parent[root] != root) root = parent[root]
            var current = value
            while (parent[current] != current) {
                val next = parent[current]
                parent[current] = root
                current = next
            }
            return root
        }
        fun union(first: Int, second: Int) {
            var a = find(first)
            var b = find(second)
            if (a == b) return
            if (rank[a] < rank[b]) {
                val swap = a
                a = b
                b = swap
            }
            parent[b] = a
            if (rank[a] == rank[b]) rank[a]++
        }

        val edgeUses = linkedMapOf<GeometricEdgeKey, MutableList<EdgeUse>>()
        for (face in 0 until faceCount) {
            val offset = face * 3
            val triangle = intArrayOf(indices[offset], indices[offset + 1], indices[offset + 2])
            if (triangle.any { it !in mesh.positions.indices }) continue
            for (corner in 0..2) {
                val first = triangle[corner]
                val second = triangle[(corner + 1) % 3]
                val firstPosition = positionKey(mesh.positions[first], tolerance)
                val secondPosition = positionKey(mesh.positions[second], tolerance)
                if (firstPosition == secondPosition) continue
                val ordered = if (compareValuesBy(
                        firstPosition, secondPosition,
                        { it.x }, { it.y }, { it.z }
                    ) <= 0) firstPosition to secondPosition else secondPosition to firstPosition
                val use = if (firstPosition == ordered.first) {
                    EdgeUse(face, first, second, uvKey(mesh.texCoords0[first]), uvKey(mesh.texCoords0[second]))
                } else {
                    EdgeUse(face, second, first, uvKey(mesh.texCoords0[second]), uvKey(mesh.texCoords0[first]))
                }
                edgeUses.getOrPut(GeometricEdgeKey(ordered.first, ordered.second)) { mutableListOf() }
                    .add(use)
            }
        }

        edgeUses.values.forEach { uses ->
            if (uses.size < 2) return@forEach
            for (a in uses.indices) {
                for (b in a + 1 until uses.size) {
                    val first = uses[a]
                    val second = uses[b]
                    if (first.face != second.face &&
                        first.firstUv == second.firstUv &&
                        first.secondUv == second.secondUv) {
                        union(first.face, second.face)
                    }
                }
            }
        }

        val groups = linkedMapOf<Int, MutableSet<Int>>()
        for (face in 0 until faceCount) {
            if ((face * 3 + 2) >= indices.size) continue
            val root = find(face)
            val vertices = groups.getOrPut(root) { linkedSetOf() }
            for (corner in 0..2) {
                val index = indices[face * 3 + corner]
                if (index in mesh.positions.indices) vertices.add(index)
            }
        }
        val rawIslands = groups.map { (root, vertices) ->
            UvIsland(
                faceIndices = (0 until faceCount).filter { find(it) == root }.toSet(),
                vertexIndices = vertices
            )
        }.sortedBy { island -> island.vertexIndices.minOrNull() ?: Int.MAX_VALUE }
        val vertexOwners = linkedMapOf<Int, Int>()
        rawIslands.forEach { island ->
            island.vertexIndices.forEach { vertex ->
                vertexOwners[vertex] = (vertexOwners[vertex] ?: 0) + 1
            }
        }
        return rawIslands.map { island ->
            island.copy(
                sharedVertexIndices = island.vertexIndices.filterTo(linkedSetOf()) {
                    (vertexOwners[it] ?: 0) > 1
                }
            )
        }
    }

    fun translate(mesh: MeshData, island: UvIsland, deltaU: Float, deltaV: Float): Boolean {
        if (mesh.texCoords0.size != mesh.positions.size || island.vertexIndices.isEmpty() ||
            island.sharedVertexIndices.isNotEmpty()) return false
        island.vertexIndices.forEach { index ->
            val uv = mesh.texCoords0.getOrNull(index) ?: return@forEach
            uv.x += deltaU
            uv.y += deltaV
        }
        return true
    }

    fun scale(mesh: MeshData, island: UvIsland, factor: Float): Boolean {
        if (mesh.texCoords0.size != mesh.positions.size || island.vertexIndices.isEmpty() ||
            island.sharedVertexIndices.isNotEmpty()) return false
        val points = island.vertexIndices.mapNotNull { mesh.texCoords0.getOrNull(it) }
        if (points.isEmpty()) return false
        val centerU = (points.minOf { it.x } + points.maxOf { it.x }) * 0.5f
        val centerV = (points.minOf { it.y } + points.maxOf { it.y }) * 0.5f
        val safeFactor = factor.coerceIn(0.1f, 4f)
        island.vertexIndices.forEach { index ->
            val uv = mesh.texCoords0.getOrNull(index) ?: return@forEach
            uv.x = centerU + (uv.x - centerU) * safeFactor
            uv.y = centerV + (uv.y - centerV) * safeFactor
        }
        return true
    }

    fun rotate(mesh: MeshData, island: UvIsland, degrees: Float): Boolean {
        if (mesh.texCoords0.size != mesh.positions.size || island.vertexIndices.isEmpty() ||
            island.sharedVertexIndices.isNotEmpty()) return false
        val points = island.vertexIndices.mapNotNull { mesh.texCoords0.getOrNull(it) }
        if (points.isEmpty()) return false
        val centerU = (points.minOf { it.x } + points.maxOf { it.x }) * 0.5f
        val centerV = (points.minOf { it.y } + points.maxOf { it.y }) * 0.5f
        val radians = Math.toRadians(degrees.toDouble())
        val cosine = kotlin.math.cos(radians).toFloat()
        val sine = kotlin.math.sin(radians).toFloat()
        island.vertexIndices.forEach { index ->
            val uv = mesh.texCoords0.getOrNull(index) ?: return@forEach
            val x = uv.x - centerU
            val y = uv.y - centerV
            uv.x = centerU + x * cosine - y * sine
            uv.y = centerV + x * sine + y * cosine
        }
        return true
    }

    /**
     * Creates a box-projected UV0 layout. Vertices are split by projection axis,
     * so adjacent faces with different orientations become separate UV islands.
     */
    fun generateBoxProjection(mesh: MeshData): Boolean {
        if (mesh.positions.size < 3 || mesh.positions.size > 120_000) return false
        val source = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        if (source.isEmpty() || source.size % 3 != 0 ||
            source.any { it !in mesh.positions.indices }) return false

        val oldPositions = mesh.positions.map { it.copy() }
        val oldNormals = if (mesh.normals.size == oldPositions.size) mesh.normals.map { it.copy() } else emptyList()
        val oldTangents = if (mesh.tangents0.size == oldPositions.size) mesh.tangents0.map { it.copy() } else emptyList()
        val oldJoints = if (mesh.joints0.size == oldPositions.size) mesh.joints0.map { it.copyOf() } else emptyList()
        val oldWeights = if (mesh.weights0.size == oldPositions.size) mesh.weights0.map { it.copy() } else emptyList()

        val minX = oldPositions.minOf { it.x }
        val minY = oldPositions.minOf { it.y }
        val minZ = oldPositions.minOf { it.z }
        val rangeX = (oldPositions.maxOf { it.x } - minX).coerceAtLeast(0.0001f)
        val rangeY = (oldPositions.maxOf { it.y } - minY).coerceAtLeast(0.0001f)
        val rangeZ = (oldPositions.maxOf { it.z } - minZ).coerceAtLeast(0.0001f)
        val tolerance = (kotlin.math.sqrt(
            rangeX * rangeX + rangeY * rangeY + rangeZ * rangeZ
        ) * 0.00001f).coerceAtLeast(0.000001f)

        fun dominantAxis(triangle: IntArray): Int {
            val a = oldPositions[triangle[0]]
            val b = oldPositions[triangle[1]]
            val c = oldPositions[triangle[2]]
            val ab = Vec3(b.x - a.x, b.y - a.y, b.z - a.z)
            val ac = Vec3(c.x - a.x, c.y - a.y, c.z - a.z)
            val nx = ab.y * ac.z - ab.z * ac.y
            val ny = ab.z * ac.x - ab.x * ac.z
            val nz = ab.x * ac.y - ab.y * ac.x
            return when {
                kotlin.math.abs(nx) >= kotlin.math.abs(ny) &&
                    kotlin.math.abs(nx) >= kotlin.math.abs(nz) -> 0
                kotlin.math.abs(ny) >= kotlin.math.abs(nz) -> 1
                else -> 2
            }
        }

        val faceCount = source.size / 3
        val faceAxes = IntArray(faceCount)
        for (face in 0 until faceCount) {
            val offset = face * 3
            val triangle = intArrayOf(source[offset], source[offset + 1], source[offset + 2])
            faceAxes[face] = dominantAxis(triangle)
        }

        val parent = IntArray(faceCount) { it }
        val rank = IntArray(faceCount)
        fun find(value: Int): Int {
            var root = value
            while (parent[root] != root) root = parent[root]
            var current = value
            while (parent[current] != current) {
                val next = parent[current]
                parent[current] = root
                current = next
            }
            return root
        }
        fun union(first: Int, second: Int) {
            var a = find(first)
            var b = find(second)
            if (a == b) return
            if (rank[a] < rank[b]) {
                val swap = a
                a = b
                b = swap
            }
            parent[b] = a
            if (rank[a] == rank[b]) rank[a]++
        }

        val edgeFaces = linkedMapOf<GeometricEdgeKey, MutableList<Int>>()
        for (face in 0 until faceCount) {
            val offset = face * 3
            val triangle = intArrayOf(source[offset], source[offset + 1], source[offset + 2])
            for (corner in 0..2) {
                val first = positionKey(oldPositions[triangle[corner]], tolerance)
                val second = positionKey(oldPositions[triangle[(corner + 1) % 3]], tolerance)
                if (first == second) continue
                val ordered = if (compareValuesBy(first, second, { it.x }, { it.y }, { it.z }) <= 0)
                    first to second else second to first
                edgeFaces.getOrPut(GeometricEdgeKey(ordered.first, ordered.second)) { mutableListOf() }
                    .add(face)
            }
        }
        edgeFaces.values.forEach { uses ->
            if (uses.size < 2) return@forEach
            for (a in uses.indices) {
                for (b in a + 1 until uses.size) {
                    val firstFace = uses[a]
                    val secondFace = uses[b]
                    if (faceAxes[firstFace] == faceAxes[secondFace]) union(firstFace, secondFace)
                }
            }
        }

        val vertexMap = linkedMapOf<Triple<Int, Int, Int>, Int>()
        val newPositions = mutableListOf<Vec3>()
        val newUvs = mutableListOf<Vec2>()
        val newNormals = mutableListOf<Vec3>()
        val newTangents = mutableListOf<Vec4>()
        val newJoints = mutableListOf<IntArray>()
        val newWeights = mutableListOf<Vec4>()
        val newIndices = mutableListOf<Int>()

        fun projected(point: Vec3, axis: Int): Vec2 = when (axis) {
            0 -> Vec2((point.z - minZ) / rangeZ, (point.y - minY) / rangeY)
            1 -> Vec2((point.x - minX) / rangeX, (point.z - minZ) / rangeZ)
            else -> Vec2((point.x - minX) / rangeX, (point.y - minY) / rangeY)
        }

        for (face in 0 until faceCount) {
            val offset = face * 3
            val axis = faceAxes[face]
            val component = find(face)
            for (corner in 0..2) {
                val originalIndex = source[offset + corner]
                val key = Triple(originalIndex, axis, component)
                val mapped = vertexMap[key] ?: run {
                    val index = newPositions.size
                    vertexMap[key] = index
                    val point = oldPositions[originalIndex]
                    newPositions.add(point.copy())
                    newUvs.add(projected(point, axis))
                    if (oldNormals.isNotEmpty()) newNormals.add(oldNormals[originalIndex].copy())
                    if (oldTangents.isNotEmpty()) newTangents.add(oldTangents[originalIndex].copy())
                    if (oldJoints.isNotEmpty()) newJoints.add(oldJoints[originalIndex].copyOf())
                    if (oldWeights.isNotEmpty()) newWeights.add(oldWeights[originalIndex].copy())
                    index
                }
                newIndices.add(mapped)
            }
        }

        if (newIndices.isEmpty() || newIndices.size % 3 != 0) return false
        mesh.positions.clear()
        mesh.positions.addAll(newPositions)
        mesh.texCoords0.clear()
        mesh.texCoords0.addAll(newUvs)
        mesh.triangleIndices.clear()
        mesh.triangleIndices.addAll(newIndices)
        mesh.normals.clear()
        mesh.normals.addAll(newNormals)
        mesh.tangents0.clear()
        mesh.tangents0.addAll(newTangents)
        mesh.joints0.clear()
        mesh.joints0.addAll(newJoints)
        mesh.weights0.clear()
        mesh.weights0.addAll(newWeights)
        return true
    }

    /**
     * Basic grid packing: each island is scaled uniformly into its own cell.
     * This is predictable and overlap-free, but does not optimize texel density.
     */
    fun packGrid(mesh: MeshData, padding: Float = 0.025f): Boolean {
        if (mesh.texCoords0.size != mesh.positions.size) return false
        val islands = islands(mesh)
        if (islands.isEmpty()) return false
        if (islands.any { it.sharedVertexIndices.isNotEmpty() }) return false
        val assignedVertices = linkedSetOf<Int>()
        islands.forEach { island ->
            if (island.vertexIndices.any { !assignedVertices.add(it) }) return false
        }
        val columns = kotlin.math.ceil(kotlin.math.sqrt(islands.size.toDouble())).toInt().coerceAtLeast(1)
        val rows = kotlin.math.ceil(islands.size.toDouble() / columns).toInt().coerceAtLeast(1)
        val cellWidth = 1f / columns
        val cellHeight = 1f / rows
        val padU = (padding.coerceIn(0.005f, 0.08f) * cellWidth).coerceAtMost(cellWidth * 0.2f)
        val padV = (padding.coerceIn(0.005f, 0.08f) * cellHeight).coerceAtMost(cellHeight * 0.2f)

        islands.forEachIndexed { islandIndex, island ->
            val points = island.vertexIndices.mapNotNull { mesh.texCoords0.getOrNull(it) }
            if (points.isEmpty()) return@forEachIndexed
            val minU = points.minOf { it.x }
            val maxU = points.maxOf { it.x }
            val minV = points.minOf { it.y }
            val maxV = points.maxOf { it.y }
            val width = (maxU - minU).coerceAtLeast(0.0001f)
            val height = (maxV - minV).coerceAtLeast(0.0001f)
            val cellUsable = (cellWidth - 2f * padU).coerceAtLeast(0.0001f)
            val cellUsableV = (cellHeight - 2f * padV).coerceAtLeast(0.0001f)
            val factor = minOf(cellUsable / width, cellUsableV / height)
            val column = islandIndex % columns
            val row = islandIndex / columns
            val centerU = column * cellWidth + cellWidth * 0.5f
            val centerV = 1f - (row * cellHeight + cellHeight * 0.5f)
            val sourceCenterU = (minU + maxU) * 0.5f
            val sourceCenterV = (minV + maxV) * 0.5f
            island.vertexIndices.forEach { index ->
                val uv = mesh.texCoords0.getOrNull(index) ?: return@forEach
                uv.x = centerU + (uv.x - sourceCenterU) * factor
                uv.y = centerV + (uv.y - sourceCenterV) * factor
            }
        }
        return true
    }
}

/**
 * Evaluates a non-destructive modifier stack against a copy of the source mesh.
 * The source mesh remains untouched; callers decide whether to preview or apply.
 */

object MeshFactory {
    fun create(kind: String): MeshData {
        return when (kind.uppercase()) {
            "SPHERE" -> sphere()
            "CAPSULE" -> capsule()
            "PLANE" -> plane()
            "CYLINDER" -> cylinder(false)
            "CONE" -> cylinder(true)
            "TORUS" -> torus()
            else -> cube()
        }
    }

    private fun meshFromTriangles(points: List<Vec3>): MeshData {
        val mesh = MeshData()
        mesh.positions.addAll(points)
        mesh.triangleIndices.addAll(points.indices)
        return mesh
    }

    fun cube(): MeshData {
        val p = arrayOf(
            Vec3(-1f,-1f,-1f), Vec3(1f,-1f,-1f), Vec3(1f,1f,-1f), Vec3(-1f,1f,-1f),
            Vec3(-1f,-1f,1f), Vec3(1f,-1f,1f), Vec3(1f,1f,1f), Vec3(-1f,1f,1f)
        )
        val ix = intArrayOf(0,1,2,0,2,3,4,6,5,4,7,6,0,4,5,0,5,1,3,2,6,3,6,7,1,5,6,1,6,2,0,3,7,0,7,4)
        return meshFromTriangles(ix.map { p[it] })
    }

    fun plane(): MeshData = meshFromTriangles(listOf(
        Vec3(-1f,0f,-1f), Vec3(1f,0f,1f), Vec3(1f,0f,-1f),
        Vec3(-1f,0f,-1f), Vec3(-1f,0f,1f), Vec3(1f,0f,1f)
    ))

    fun sphere(): MeshData {
        val out = mutableListOf<Vec3>()
        val lat = 18
        val lon = 28
        for (i in 0 until lat) for (j in 0 until lon) {
            val a = -PI / 2 + i * PI / lat
            val b = -PI / 2 + (i + 1) * PI / lat
            val c = j * 2 * PI / lon
            val d = (j + 1) * 2 * PI / lon
            fun v(t: Double, p: Double) = Vec3((cos(t) * cos(p)).toFloat(), sin(t).toFloat(), (cos(t) * sin(p)).toFloat())
            out.add(v(a,c)); out.add(v(b,c)); out.add(v(b,d))
            out.add(v(a,c)); out.add(v(b,d)); out.add(v(a,d))
        }
        return meshFromTriangles(out)
    }

    fun capsule(): MeshData {
        val out=mutableListOf<Vec3>()
        val hemisphere=10
        val longitude=28
        val rings=hemisphere*2
        for(i in 0 until rings) for(j in 0 until longitude) {
            val theta0=-PI/2+i*PI/rings
            val theta1=-PI/2+(i+1)*PI/rings
            val phi0=2*PI*j/longitude
            val phi1=2*PI*(j+1)/longitude
            fun point(theta:Double,phi:Double):Vec3 {
                val y=if(theta<0) 0.5*sin(theta)-0.5 else 0.5*sin(theta)+0.5
                val r=0.5*cos(theta)
                return Vec3((r*cos(phi)).toFloat(),y.toFloat(),(r*sin(phi)).toFloat())
            }
            val a=point(theta0,phi0);val b=point(theta1,phi0)
            val c=point(theta1,phi1);val d=point(theta0,phi1)
            out.add(a);out.add(b);out.add(c)
            out.add(a);out.add(c);out.add(d)
        }
        return meshFromTriangles(out)
    }

    private fun cylinder(cone: Boolean): MeshData {
        val out = mutableListOf<Vec3>()
        val segments = 32
        for (i in 0 until segments) {
            val a = 2 * PI * i / segments
            val b = 2 * PI * (i + 1) / segments
            val p0 = Vec3(cos(a).toFloat(), -1f, sin(a).toFloat())
            val p1 = Vec3(cos(b).toFloat(), -1f, sin(b).toFloat())
            val top0 = if (cone) Vec3(0f,1f,0f) else Vec3(cos(a).toFloat(),1f,sin(a).toFloat())
            val top1 = if (cone) Vec3(0f,1f,0f) else Vec3(cos(b).toFloat(),1f,sin(b).toFloat())
            out.add(p0); out.add(p1); out.add(top1)
            out.add(p0); out.add(top1); out.add(top0)
            out.add(Vec3(0f,-1f,0f)); out.add(p1); out.add(p0)
            if (!cone) { out.add(Vec3(0f,1f,0f)); out.add(top0); out.add(top1) }
        }
        return meshFromTriangles(out)
    }

    private fun torus(): MeshData {
        val out = mutableListOf<Vec3>()
        val major = 24; val minor = 10
        for (i in 0 until major) for (j in 0 until minor) {
            val a = 2 * PI * i / major; val b = 2 * PI * (i + 1) / major
            val c = 2 * PI * j / minor; val d = 2 * PI * (j + 1) / minor
            fun v(u: Double, w: Double): Vec3 {
                val r = 0.68 + 0.24 * cos(w)
                return Vec3((r * cos(u)).toFloat(), (0.24 * sin(w)).toFloat(), (r * sin(u)).toFloat())
            }
            out.add(v(a,c)); out.add(v(b,c)); out.add(v(b,d))
            out.add(v(a,c)); out.add(v(b,d)); out.add(v(a,d))
        }
        return meshFromTriangles(out)
    }
}

/** Import for real, implemented paths: .obj, .gltf and .glb. Other listed formats are recognized but report a clear limitation. */
object AssetPipeline {
    fun importMesh(fileName: String, bytes: ByteArray): MeshData {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "obj" -> ObjCodec.decode(String(bytes, Charsets.UTF_8))
            "gltf" -> GltfCodec.decode(String(bytes, Charsets.UTF_8), null)
            "glb" -> GltfCodec.decodeGlb(bytes)
            "stl" -> StlCodec.decode(bytes)
            "ply" -> PlyCodec.decode(String(bytes, Charsets.UTF_8))
            "gme" -> throw IllegalArgumentException("Use the GME project loader for .gme files.")
            "fbx" -> FbxAsciiCodec.decode(String(bytes, Charsets.UTF_8))
            "blend" -> throw IllegalArgumentException("Blender .blend files need a conversion bridge; direct parsing is not included yet.")
            "prisma" -> throw IllegalArgumentException("Prisma project files are not a documented public interchange format here yet.")
            else -> throw IllegalArgumentException("Unsupported file type. Try .gme, .obj, .gltf or .glb.")
        }
    }
}

/** ASCII and binary STL triangle mesh reader/writer. Normals and color extensions are not retained. */
object StlCodec {
    fun decode(bytes: ByteArray): MeshData {
        if (bytes.size >= 84) {
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = header.getInt(80).toLong() and 0xffffffffL
            if (count > 0 && count <= 2_000_000 && 84L + count * 50L <= bytes.size.toLong()) {
                val mesh = MeshData()
                val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                for (face in 0 until count.toInt()) {
                    val start = 84 + face * 50 + 12
                    repeat(3) { vertex ->
                        val offset = start + vertex * 12
                        mesh.positions.add(Vec3(data.getFloat(offset), data.getFloat(offset + 4), data.getFloat(offset + 8)))
                        mesh.triangleIndices.add(mesh.positions.lastIndex)
                    }
                }
                return mesh
            }
        }
        val source = String(bytes, Charsets.UTF_8)
        val points = mutableListOf<Vec3>()
        source.lineSequence().forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 4 && parts[0].equals("vertex", true)) {
                points.add(Vec3(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat()))
            }
        }
        require(points.isNotEmpty() && points.size % 3 == 0) { "STL ASCII has no valid triangle vertices." }
        val mesh = MeshData()
        mesh.positions.addAll(points)
        mesh.triangleIndices.addAll(points.indices)
        return mesh
    }

    fun encode(mesh: MeshData): String = buildString {
        appendLine("solid GemaEngine")
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        for (i in indices.indices step 3) {
            if (i + 2 >= indices.size) break
            val a = mesh.positions[indices[i]]
            val b = mesh.positions[indices[i + 1]]
            val c = mesh.positions[indices[i + 2]]
            appendLine(" facet normal 0 0 0")
            appendLine("  outer loop")
            appendLine("   vertex ${a.x} ${a.y} ${a.z}")
            appendLine("   vertex ${b.x} ${b.y} ${b.z}")
            appendLine("   vertex ${c.x} ${c.y} ${c.z}")
            appendLine("  endloop")
            appendLine(" endfacet")
        }
        appendLine("endsolid GemaEngine")
    }
}

/** ASCII PLY importer supporting x/y/z vertex properties and polygon faces. */
object PlyCodec {
    private data class Property(
        val name:String,
        val scalarType:String?=null,
        val listCountType:String?=null,
        val listValueType:String?=null
    )
    private data class Element(val name:String,val count:Int,val properties:MutableList<Property> = mutableListOf())

    fun decode(bytes:ByteArray):MeshData {
        val endToken="end_header".toByteArray(Charsets.US_ASCII)
        var end=-1
        outer@ for(i in 0..bytes.size-endToken.size) {
            for(j in endToken.indices) if(bytes[i+j]!=endToken[j]) continue@outer
            end=i+endToken.size
            break
        }
        require(end>0) { "PLY header has no end_header marker." }
        var dataOffset=end
        while(dataOffset<bytes.size && (bytes[dataOffset]==10.toByte() || bytes[dataOffset]==13.toByte())) dataOffset++
        val header=String(bytes,0,end,Charsets.US_ASCII)
        val format=Regex("""format\s+(ascii|binary_little_endian|binary_big_endian)\s+1\.0""")
            .find(header)?.groupValues?.get(1) ?: throw IllegalArgumentException("Unsupported PLY format/version.")
        if(format=="ascii") return decode(String(bytes,Charsets.UTF_8))
        val order=if(format=="binary_little_endian") ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val elements=mutableListOf<Element>()
        var current:Element?=null
        header.lineSequence().forEach { raw ->
            val line=raw.trim()
            when {
                line.startsWith("element ") -> {
                    val parts=line.split(Regex("\\s+"))
                    if(parts.size>=3) Element(parts[1],parts[2].toIntOrNull() ?: 0).also {
                        elements.add(it);current=it
                    }
                }
                line.startsWith("property list ") -> {
                    val parts=line.split(Regex("\\s+"))
                    if(parts.size>=5) current?.properties?.add(Property(parts[4],null,parts[2],parts[3]))
                }
                line.startsWith("property ") -> {
                    val parts=line.split(Regex("\\s+"))
                    if(parts.size>=3) current?.properties?.add(Property(parts[2],parts[1]))
                }
            }
        }
        val buffer=ByteBuffer.wrap(bytes).order(order)
        buffer.position(dataOffset)
        val mesh=MeshData()
        elements.forEach { element ->
            repeat(element.count.coerceAtLeast(0)) {
                var x=0f;var y=0f;var z=0f
                var vertexX=false;var vertexY=false;var vertexZ=false
                var faceIndices:List<Int>?=null
                element.properties.forEach { property ->
                    if(property.scalarType!=null) {
                        val value=readPlyScalar(buffer,property.scalarType)
                        if(element.name=="vertex") when(property.name) {
                            "x" -> { x=value.toFloat();vertexX=true }
                            "y" -> { y=value.toFloat();vertexY=true }
                            "z" -> { z=value.toFloat();vertexZ=true }
                        }
                    } else {
                        val count=readPlyScalar(buffer,property.listCountType ?: "uchar").toInt().coerceIn(0,1_000_000)
                        val values=ArrayList<Int>(count)
                        repeat(count) {
                            val value=readPlyScalar(buffer,property.listValueType ?: "int").toInt()
                            if(property.name=="vertex_indices" || property.name=="vertex_index") values.add(value)
                        }
                        if(element.name=="face" && (property.name=="vertex_indices" || property.name=="vertex_index"))
                            faceIndices=values
                    }
                }
                if(element.name=="vertex") {
                    require(vertexX && vertexY && vertexZ) { "PLY vertices must define x/y/z properties." }
                    mesh.positions.add(Vec3(x,y,z))
                } else if(element.name=="face" && faceIndices!=null) {
                    val polygon=faceIndices!!
                    require(polygon.all { it in 0 until mesh.positions.size }) { "PLY face index outside vertex array." }
                    if(polygon.size>=3) for(i in 1 until polygon.size-1) {
                        mesh.triangleIndices.add(polygon[0]);mesh.triangleIndices.add(polygon[i]);mesh.triangleIndices.add(polygon[i+1])
                    }
                }
            }
        }
        require(mesh.positions.isNotEmpty()) { "PLY file contains no vertices." }
        if(mesh.triangleIndices.isEmpty()) mesh.triangleIndices.addAll(mesh.positions.indices)
        return mesh
    }

    private fun readPlyScalar(buffer:ByteBuffer,type:String):Double = when(type.lowercase()) {
        "char","int8" -> buffer.get().toDouble()
        "uchar","uint8" -> (buffer.get().toInt() and 0xff).toDouble()
        "short","int16" -> buffer.short.toDouble()
        "ushort","uint16" -> (buffer.short.toInt() and 0xffff).toDouble()
        "int","int32" -> buffer.int.toDouble()
        "uint","uint32" -> (buffer.int.toLong() and 0xffffffffL).toDouble()
        "float","float32" -> buffer.float.toDouble()
        "double","float64" -> buffer.double
        else -> throw IllegalArgumentException("Unsupported PLY scalar type: " + type)
    }

    fun encode(mesh: MeshData): String = buildString {
        appendLine("ply")
        appendLine("format ascii 1.0")
        appendLine("element vertex " + mesh.positions.size)
        appendLine("property float x")
        appendLine("property float y")
        appendLine("property float z")
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        appendLine("element face " + (indices.size / 3))
        appendLine("property list uchar int vertex_indices")
        appendLine("end_header")
        mesh.positions.forEach { appendLine("${it.x} ${it.y} ${it.z}") }
        for (i in indices.indices step 3) {
            if (i + 2 < indices.size) appendLine("3 ${indices[i]} ${indices[i + 1]} ${indices[i + 2]}")
        }
    }

    fun decode(source: String): MeshData {
        require(source.startsWith("ply")) { "Not a PLY file." }
        val lines = source.lineSequence().toList()
        require(lines.any { it.trim() == "format ascii 1.0" }) { "Only ASCII PLY is supported in this build." }
        val vertexCount = lines.firstOrNull { it.startsWith("element vertex ") }?.substringAfterLast(' ')?.toIntOrNull()
            ?: throw IllegalArgumentException("PLY vertex count is missing.")
        val faceCount = lines.firstOrNull { it.startsWith("element face ") }?.substringAfterLast(' ')?.toIntOrNull() ?: 0
        val end = lines.indexOfFirst { it.trim() == "end_header" }
        require(end >= 0 && vertexCount > 0) { "PLY header is invalid." }
        val mesh = MeshData()
        for (i in 0 until vertexCount) {
            val values = lines.getOrNull(end + 1 + i)?.trim()?.split(Regex("\\s+")) ?: emptyList()
            require(values.size >= 3) { "PLY vertex row is invalid." }
            mesh.positions.add(Vec3(values[0].toFloat(), values[1].toFloat(), values[2].toFloat()))
        }
        for (i in 0 until faceCount) {
            val values = lines.getOrNull(end + 1 + vertexCount + i)?.trim()?.split(Regex("\\s+")) ?: emptyList()
            if (values.isEmpty()) continue
            val count = values[0].toIntOrNull() ?: continue
            if (count < 3 || values.size < count + 1) continue
            val polygon = values.subList(1, count + 1).map { it.toInt() }
            require(polygon.all { it in mesh.positions.indices }) { "PLY face index is outside vertex array." }
            for (j in 1 until polygon.size - 1) {
                mesh.triangleIndices.add(polygon[0]); mesh.triangleIndices.add(polygon[j]); mesh.triangleIndices.add(polygon[j + 1])
            }
        }
        if (mesh.triangleIndices.isEmpty()) mesh.triangleIndices.addAll(mesh.positions.indices)
        return mesh
    }
}

/** Partial ASCII FBX mesh reader. Binary FBX, materials, rigs and animation stacks are not supported. */
object FbxAsciiCodec {
    fun decode(source: String): MeshData {
        require(!source.startsWith("Kaydara FBX Binary")) {
            "Este archivo FBX es binario. La importación disponible en esta versión solo procesa FBX ASCII."
        }
        fun values(name: String): List<String> {
            val pattern = Regex(name + """:\s*\*\d+\s*\{\s*a\s*:\s*([^}]*)\}""", RegexOption.DOT_MATCHES_ALL)
            val match = pattern.find(source) ?: return emptyList()
            return match.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val rawVertices = values("Vertices")
        require(rawVertices.size >= 9 && rawVertices.size % 3 == 0) { "FBX ASCII has no supported vertex array." }
        val positions = rawVertices.map { it.toFloat() }.chunked(3).map { Vec3(it[0], it[1], it[2]) }
        val faceValues = values("PolygonVertexIndex")
        require(faceValues.isNotEmpty()) { "FBX ASCII has no polygon index array." }
        val mesh = MeshData()
        mesh.positions.addAll(positions)
        val polygon = mutableListOf<Int>()
        faceValues.forEach { token ->
            val encoded = token.toInt()
            val index = if (encoded < 0) -encoded - 1 else encoded
            require(index in positions.indices) { "FBX polygon index is outside vertex array." }
            polygon.add(index)
            if (encoded < 0) {
                if (polygon.size >= 3) {
                    for (i in 1 until polygon.size - 1) {
                        mesh.triangleIndices.add(polygon[0])
                        mesh.triangleIndices.add(polygon[i])
                        mesh.triangleIndices.add(polygon[i + 1])
                    }
                }
                polygon.clear()
            }
        }
        require(mesh.triangleIndices.isNotEmpty()) { "FBX contains no triangulatable polygons." }
        return mesh
    }
}

object GltfCodec {
    fun decodeGlb(bytes: ByteArray): MeshData {
        require(bytes.size >= 20) { "GLB file is too small" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(buffer.int == 0x46546C67) { "Invalid GLB header" }
        require(buffer.int == 2) { "Only glTF 2.0 GLB is supported" }
        val totalLength = buffer.int
        require(totalLength <= bytes.size && totalLength >= 20) { "Invalid GLB length" }
        var json: String? = null
        var binary: ByteArray? = null
        while (buffer.position() + 8 <= totalLength) {
            val length = buffer.int
            val type = buffer.int
            require(length >= 0 && buffer.position() + length <= totalLength) { "Invalid GLB chunk" }
            val chunk = ByteArray(length)
            buffer.get(chunk)
            when (type) {
                0x4E4F534A -> json = String(chunk, Charsets.UTF_8).trimEnd('\u0000', ' ')
                0x004E4942 -> binary = chunk
            }
        }
        return decode(requireNotNull(json) { "GLB JSON chunk is missing" }, binary)
    }

    fun decode(jsonText: String, binaryChunk: ByteArray?): MeshData {
        val root = JSONObject(jsonText)
        require(root.optJSONObject("asset")?.optString("version")?.startsWith("2") == true) { "Only glTF 2.x is supported" }
        val buffersJson = root.optJSONArray("buffers") ?: JSONArray()
        val binaryBuffers = ArrayList<ByteArray>()
        for (i in 0 until buffersJson.length()) {
            val item = buffersJson.getJSONObject(i)
            val uri = item.optString("uri", "")
            val bytes = when {
                uri.startsWith("data:") && uri.contains("base64,") -> Base64.decode(uri.substringAfter("base64,"), Base64.DEFAULT)
                i == 0 && binaryChunk != null -> binaryChunk
                else -> throw IllegalArgumentException("This glTF references an external buffer. Embed it as a GLB or data URI first.")
            }
            binaryBuffers.add(bytes)
        }
        val views = root.optJSONArray("bufferViews") ?: JSONArray()
        val accessors = root.optJSONArray("accessors") ?: JSONArray()
        val meshes = root.optJSONArray("meshes") ?: JSONArray()
        require(meshes.length() > 0) { "glTF contains no meshes" }
        val primitive = meshes.getJSONObject(0).optJSONArray("primitives")?.optJSONObject(0)
            ?: throw IllegalArgumentException("glTF mesh has no primitive")
        val attributes = primitive.getJSONObject("attributes")
        val positionAccessor = accessors.getJSONObject(attributes.getInt("POSITION"))
        val positionView = views.getJSONObject(positionAccessor.getInt("bufferView"))
        val vertexBytes = binaryBuffers[positionView.optInt("buffer", 0)]
        val vertexOffset = positionView.optInt("byteOffset", 0) + positionAccessor.optInt("byteOffset", 0)
        val stride = positionView.optInt("byteStride", 12)
        val vertexCount = positionAccessor.getInt("count")
        require(positionAccessor.optString("type") == "VEC3" && positionAccessor.optInt("componentType") == 5126) {
            "Only FLOAT VEC3 POSITION accessors are supported in this importer."
        }
        val mesh = MeshData()
        val vertexBuffer = ByteBuffer.wrap(vertexBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until vertexCount) {
            val offset = vertexOffset + i * stride
            mesh.positions.add(Vec3(vertexBuffer.getFloat(offset), vertexBuffer.getFloat(offset + 4), vertexBuffer.getFloat(offset + 8)))
        }
        val indexAccessorId = primitive.optInt("indices", -1)
        if (indexAccessorId >= 0) {
            val accessor = accessors.getJSONObject(indexAccessorId)
            val view = views.getJSONObject(accessor.getInt("bufferView"))
            val data = ByteBuffer.wrap(binaryBuffers[view.optInt("buffer", 0)]).order(ByteOrder.LITTLE_ENDIAN)
            val offset = view.optInt("byteOffset", 0) + accessor.optInt("byteOffset", 0)
            val count = accessor.getInt("count")
            val component = accessor.getInt("componentType")
            for (i in 0 until count) {
                val at = offset + i * when (component) { 5121 -> 1; 5123 -> 2; 5125 -> 4; else -> throw IllegalArgumentException("Unsupported glTF index type") }
                val value = when (component) {
                    5121 -> data.get(at).toInt() and 0xff
                    5123 -> data.getShort(at).toInt() and 0xffff
                    else -> data.getInt(at)
                }
                mesh.triangleIndices.add(value)
            }
        } else {
            mesh.triangleIndices.addAll(mesh.positions.indices)
        }
        require(mesh.triangleIndices.all { it in mesh.positions.indices }) { "glTF index is outside the vertex buffer" }
        return mesh
    }

    fun encode(mesh: MeshData, asGlb: Boolean): ByteArray {
        require(mesh.positions.isNotEmpty()) { "Cannot export an empty mesh" }
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList() else mesh.triangleIndices
        val vertexBytes = ByteBuffer.allocate(mesh.positions.size * 12).order(ByteOrder.LITTLE_ENDIAN)
        mesh.positions.forEach { vertexBytes.putFloat(it.x); vertexBytes.putFloat(it.y); vertexBytes.putFloat(it.z) }
        while (vertexBytes.position() % 4 != 0) vertexBytes.put(0)
        val indexOffset = vertexBytes.position()
        indices.forEach { vertexBytes.putInt(it) }
        val binary = vertexBytes.array()
        val json = JSONObject()
            .put("asset", JSONObject().put("version", "2.0").put("generator", "Gema Engine"))
            .put("scene", 0)
            .put("scenes", JSONArray().put(JSONObject().put("nodes", JSONArray().put(0))))
            .put("nodes", JSONArray().put(JSONObject().put("mesh", 0)))
            .put("meshes", JSONArray().put(JSONObject().put("primitives",
                JSONArray().put(JSONObject().put("attributes", JSONObject().put("POSITION", 0)).put("indices", 1)))))
            .put("buffers", JSONArray().put(JSONObject().put("byteLength", binary.size)))
            .put("bufferViews", JSONArray()
                .put(JSONObject().put("buffer",0).put("byteOffset",0).put("byteLength",indexOffset).put("target",34962))
                .put(JSONObject().put("buffer",0).put("byteOffset",indexOffset).put("byteLength",binary.size-indexOffset).put("target",34963)))
            .put("accessors", JSONArray()
                .put(JSONObject().put("bufferView",0).put("componentType",5126).put("count",mesh.positions.size).put("type","VEC3"))
                .put(JSONObject().put("bufferView",1).put("componentType",5125).put("count",indices.size).put("type","SCALAR")))
        if (!asGlb) {
            json.getJSONArray("buffers").getJSONObject(0).put("uri", "data:application/octet-stream;base64," + Base64.encodeToString(binary, Base64.NO_WRAP))
            return json.toString(2).toByteArray(Charsets.UTF_8)
        }
        val jsonBytes = json.toString().toByteArray(Charsets.UTF_8)
        val jsonLength = (jsonBytes.size + 3) and -4
        val binLength = (binary.size + 3) and -4
        val output = ByteBuffer.allocate(12 + 8 + jsonLength + 8 + binLength).order(ByteOrder.LITTLE_ENDIAN)
        output.putInt(0x46546C67); output.putInt(2); output.putInt(output.capacity())
        output.putInt(jsonLength); output.putInt(0x4E4F534A); output.put(jsonBytes)
        repeat(jsonLength - jsonBytes.size) { output.put(0x20) }
        output.putInt(binLength); output.putInt(0x004E4942); output.put(binary)
        repeat(binLength - binary.size) { output.put(0) }
        return output.array()
    }
}

fun EditorProject.meshForExport(node: SceneNode): MeshData {
    val base = node.mesh ?: when (primitiveKinds[node.id]) {
        null, "CUBE" -> MeshFactory.create("CUBE")
        "EMPTY", "BONE_PROXY" -> MeshData()
        else -> MeshFactory.create(primitiveKinds[node.id] ?: "CUBE")
    }
    return if (node.modifiers.any { it.enabled }) {
        MeshModifierStack.evaluate(base, node.modifiers) ?: base
    } else base
}
