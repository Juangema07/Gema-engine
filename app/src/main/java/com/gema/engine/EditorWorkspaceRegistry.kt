package com.gema.engine

/**
 * Blender-inspired editor workspaces.
 *
 * A workspace is a task-oriented layout of editor areas. READY means the
 * underlying tools are usable, BASIC means the workflow exists but is limited,
 * and PLANNED means the actual editor area/tooling is not implemented yet.
 */
enum class EditorWorkspaceStage {
    READY,
    BASIC,
    PLANNED
}

enum class EditorAreaType {
    VIEW_3D,
    OUTLINER,
    PROPERTIES,
    TIMELINE,
    CONSOLE,
    UV_EDITOR,
    IMAGE_EDITOR,
    SHADER_EDITOR,
    DOPE_SHEET,
    GRAPH_EDITOR,
    NODE_EDITOR,
    RENDER_RESULT,
    TEXT_EDITOR,
    VIDEO_SEQUENCE_EDITOR,
    GREASE_PENCIL
}

data class EditorWorkspacePreset(
    val id: String,
    val label: String,
    val description: String,
    val stage: EditorWorkspaceStage,
    val inspectorTab: String,
    val areas: List<EditorAreaType>
)

object EditorWorkspaceRegistry {
    private val commonLayout = listOf(
        EditorAreaType.VIEW_3D,
        EditorAreaType.OUTLINER,
        EditorAreaType.PROPERTIES,
        EditorAreaType.TIMELINE
    )

    val all: List<EditorWorkspacePreset> = listOf(
        EditorWorkspacePreset(
            "layout", "Layout", "Escena general con viewport, jerarquía, propiedades y timeline.",
            EditorWorkspaceStage.READY, "Transform", commonLayout
        ),
        EditorWorkspacePreset(
            "modeling", "Modeling", "Herramientas de malla, selección de vértices, aristas y caras.",
            EditorWorkspaceStage.READY, "Transform",
            commonLayout + EditorAreaType.CONSOLE
        ),
        EditorWorkspacePreset(
            "sculpting", "Sculpting", "Esculpido de mallas con pinceles y simetría.",
            EditorWorkspaceStage.PLANNED, "Transform",
            listOf(EditorAreaType.VIEW_3D, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "uv-editing", "UV Editing", "Edición de UV0, puntos, islas, proyección y empaquetado básico.",
            EditorWorkspaceStage.BASIC, "UV",
            listOf(EditorAreaType.UV_EDITOR, EditorAreaType.VIEW_3D, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "texture-paint", "Texture Paint", "Pintura directa de texturas sobre la superficie del modelo.",
            EditorWorkspaceStage.PLANNED, "Materials",
            listOf(EditorAreaType.VIEW_3D, EditorAreaType.IMAGE_EDITOR, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "shading", "Shading", "Materiales PBR, texturas y shaders.",
            EditorWorkspaceStage.BASIC, "Materials",
            listOf(EditorAreaType.VIEW_3D, EditorAreaType.SHADER_EDITOR, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "animation", "Animation", "Clips, reproducción, tiempo y keyframes básicos.",
            EditorWorkspaceStage.BASIC, "Animation",
            listOf(EditorAreaType.VIEW_3D, EditorAreaType.DOPE_SHEET, EditorAreaType.GRAPH_EDITOR, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "rendering", "Rendering", "Render final, visor de resultados y configuración de salida.",
            EditorWorkspaceStage.PLANNED, "Effects",
            listOf(EditorAreaType.RENDER_RESULT, EditorAreaType.VIEW_3D, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "compositing", "Compositing", "Composición visual basada en nodos.",
            EditorWorkspaceStage.PLANNED, "Effects",
            listOf(EditorAreaType.NODE_EDITOR, EditorAreaType.RENDER_RESULT, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "geometry-nodes", "Geometry Nodes", "Modelado procedural mediante grafos de nodos.",
            EditorWorkspaceStage.PLANNED, "Modifiers",
            listOf(EditorAreaType.NODE_EDITOR, EditorAreaType.VIEW_3D, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        ),
        EditorWorkspacePreset(
            "scripting", "Scripting", "Editor de scripts, consola y API del proyecto.",
            EditorWorkspaceStage.PLANNED, "Shaders",
            listOf(EditorAreaType.TEXT_EDITOR, EditorAreaType.CONSOLE, EditorAreaType.VIEW_3D)
        ),
        EditorWorkspacePreset(
            "rigging", "Rigging", "Armatures, huesos, jerarquías y pesos.",
            EditorWorkspaceStage.BASIC, "Rig",
            listOf(EditorAreaType.VIEW_3D, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES, EditorAreaType.TIMELINE)
        ),
        EditorWorkspacePreset(
            "2d-animation", "2D Animation", "Lienzo y capas 2D; todavía sin Grease Pencil.",
            EditorWorkspaceStage.BASIC, "2D",
            listOf(EditorAreaType.GREASE_PENCIL, EditorAreaType.TIMELINE, EditorAreaType.OUTLINER, EditorAreaType.PROPERTIES)
        )
    )

    val topBar: List<EditorWorkspacePreset>
        get() = all

    fun find(id: String): EditorWorkspacePreset? = all.firstOrNull { it.id == id }
}
