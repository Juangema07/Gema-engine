package com.gema.engine

/**
 * Product-level workspace registry.
 *
 * Workspaces share the same project/scene data, but expose different tool
 * surfaces. A planned workspace is intentionally non-interactive until its
 * underlying editor module exists.
 */
enum class WorkspaceStage {
    AVAILABLE,
    BASIC,
    PLANNED
}

data class WorkspaceDefinition(
    val id: String,
    val title: String,
    val description: String,
    val stage: WorkspaceStage,
    val editorTab: String? = null,
    val group: String = "3D"
)

object WorkspaceCatalog {
    val all: List<WorkspaceDefinition> = listOf(
        WorkspaceDefinition(
            id = "modeling",
            title = "Modelado 3D",
            description = "Mallas, primitivas, jerarquía y transformaciones",
            stage = WorkspaceStage.AVAILABLE,
            editorTab = "Scene"
        ),
        WorkspaceDefinition(
            id = "animation",
            title = "Animación",
            description = "Timeline, clips y keyframes",
            stage = WorkspaceStage.AVAILABLE,
            editorTab = "Animation"
        ),
        WorkspaceDefinition(
            id = "rigging",
            title = "Rigging",
            description = "Armatures, huesos y pesos de vértices",
            stage = WorkspaceStage.AVAILABLE,
            editorTab = "Rig"
        ),
        WorkspaceDefinition(
            id = "materials",
            title = "Materiales y render",
            description = "PBR, texturas, luces y efectos",
            stage = WorkspaceStage.AVAILABLE,
            editorTab = "Materials"
        ),
        WorkspaceDefinition(
            id = "uv-editor",
            title = "Editor UV",
            description = "Canal UV0, islas, transformaciones y empaquetado básico",
            stage = WorkspaceStage.BASIC,
            editorTab = "UV"
        ),
        WorkspaceDefinition(
            id = "shaders",
            title = "Shaders",
            description = "Edición de shaders GLSL ES",
            stage = WorkspaceStage.AVAILABLE,
            editorTab = "Shaders"
        ),
        WorkspaceDefinition(
            id = "drawing-2d",
            title = "Dibujo 2D",
            description = "Lienzo y capas 2D en desarrollo",
            stage = WorkspaceStage.BASIC,
            editorTab = "2D",
            group = "2D"
        ),
        WorkspaceDefinition(
            id = "game-development",
            title = "Desarrollo de juegos",
            description = "Escenas jugables, lógica, entrada y ejecución",
            stage = WorkspaceStage.PLANNED,
            group = "Desarrollo"
        ),
        WorkspaceDefinition(
            id = "composition",
            title = "Composición multimedia",
            description = "Integración de imagen, vídeo, audio y 3D",
            stage = WorkspaceStage.PLANNED,
            group = "Multimedia"
        )
    )

    val available: List<WorkspaceDefinition>
        get() = all.filter { it.stage != WorkspaceStage.PLANNED }

    val planned: List<WorkspaceDefinition>
        get() = all.filter { it.stage == WorkspaceStage.PLANNED }

    fun find(id: String): WorkspaceDefinition? = all.firstOrNull { it.id == id }
}
