# Gema Engine · 0.5.2-dev Blender Workflow

Gema Engine is an Android-first 3D editor prototype and the first stage of a broader multimedia engine. The current development target is a comfortable mobile modeling and animation workflow, with glTF/GLB as the primary interchange format.

> **Development status:** Blender-inspired desktop organization adapted to Android landscape. The current branch builds a debug APK through GitHub Actions. It is an evolving 3D editor, not a complete Blender replacement; planned areas are identified separately below. Device-level interaction testing is still required.

## Current editor foundations

### Mobile workspace and viewport
- Android-native editor with scene hierarchy, tool tabs, timeline and export panels.
- OpenGL ES 2.0 viewport source with grid, camera orbit, pinch zoom, two-finger pan, view presets and adaptive focus framing.
- Move, rotate and scale gizmos with screen-space axis handles, rotation rings and scale handles.
- Local/world transform-space control, snapping, numeric transform editing and undo/redo.
- Touch targets and viewport panel sizing adjusted for smaller screens.
- Primitive creation and mesh editing for vertices, visible edges and triangular faces.
- Viewport component selection overlays and multi-selection for vertices, edges and faces.
- Batch vertex movement/deletion, batch face deletion, selected-edge merging, single-edge movement/welding, face extrusion/inset, normal recalculation and normal flipping.
- Single interior manifold-edge beveling with adjacent-face orientation checks, interpolated UV/tangent/skin attributes and a transactional UI undo path.
- Boundary/manifold triangular edge splitting with per-face midpoint attributes; this is an edge split, not a quad-based loop cut.
- Basic UV0 editor with planar projection, UV-island detection from geometric edge continuity and matching UV endpoints, island selection and dragging, uniform scaling/rotation and simple grid packing; it currently exposes only TEXCOORD_0.
- Per-object non-destructive modifier stacks persisted in .gme, previewed in the viewport and included in selected-mesh and full-scene exports; currently supports uniform subdivision, Loop subdivision, Laplacian smoothing and axis mirror with optional center welding.
- Modifier stacks support enable/disable, reordering, bounded iteration/strength controls, cached preview evaluation by geometry/stack signature, undoable destructive application and vertex-budget checks.
- Nested scene hierarchy display, cycle-safe parent assignment and local transform recalculation when reparenting.
- Uniform UV-aware triangle subdivision and guarded Loop subdivision, with geometry-size limits to reduce accidental memory spikes.
- Sketch canvas with multiple editable layers, per-layer visibility and opacity, rename/delete actions and undoable strokes.
- Atomic local autosave that preserves the previous valid project file if a save is interrupted; animation rotation interpolation follows the shortest angular path.
- Idle viewport rendering on demand in this branch, with explicit redraw requests for camera, shader, lighting, gesture and scene changes.

### Rendering and materials
- OpenGL ES rendering pipeline source with depth testing, material uniforms, scene lights and studio fallback lighting.
- GGX microfacet PBR shader source with roughness, metallic, Fresnel, normal, occlusion and emissive map inputs.
- Base-color, normal, metallic/roughness, occlusion and emissive texture upload paths.
- Texture decoding bounded by device GPU texture limits, a limited GPU texture cache and mipmaps for power-of-two images.
- Wireframe and selected-object edge overlays; fog and vignette shader controls.
- These renderer changes are source-level work and still require an authorized build plus device verification.

### Scene, rigs and animation
- Scene hierarchy with parent relationships and multiple mesh parts.
- glTF skin metadata, inverse bind matrices, four joint influences per vertex and a CPU skinning path.
- Bone proxy hierarchy creation that does not depend on the order of joints in the source file.
- Transform animation clips and timeline playback/scrubbing.
- Basic physics simulation foundations; this is not a full rigid-body engine.

### Import and export
- glTF 2.0 / GLB: scene-node traversal, multiple primitives, mesh attributes, PBR material factors, embedded and external images, external buffers, skins, four-weight skinning data and transform animation channels.
- Sparse glTF accessors and the EXT_texture_webp texture source are handled by the importer.
- External .gltf resources can be resolved by selecting the model's containing asset folder.
- OBJ / MTL: multiple object/material groups, triangulated faces, UVs, normals, diffuse/normal/emissive/roughness/metallic/occlusion map references and texture files. Quoted paths and common MTL map options are handled.
- STL: ASCII and binary triangle mesh import; ASCII export.
- PLY: ASCII vertex/face import and export.
- FBX: partial ASCII FBX geometry and hierarchy import. Binary FBX is not supported.
- Scene export to glTF/GLB and OBJ scene bundles, plus .gme project save/load.
- PNG viewport capture and 2D sketch export.

## Known gaps before Prisma3D-level parity

These are still required or need substantial validation:
- Build verification and testing on real Android devices, including low-memory and mid-range GPUs.
- Further transform-space verification for rotation and scale, pivot/origin tools, orthographic camera and multi-object selection.
- UV seam creation/editing, optimized density-aware packing, multiple UV channels, texture painting, texture sampler/wrap metadata and broader material extensions.
- More complete glTF behavior: additional vertex attribute sets, morph targets, advanced animation interpolation, more texture extensions and edge-case validation.
- More complete rig editing, weight painting, IK, retargeting and GPU skinning.
- Binary FBX support and additional interchange formats. Blender .blend files require a conversion/interchange pipeline; they are not read directly.
- Shadows, environment maps, screen-space ambient occlusion, bloom and a fuller post-processing/render pipeline.
- 2D/3D compositing, vector and text layers, video timeline and MP4 export.
- Quad-based loop cuts, bevel/solidify and other advanced modifier types, UV seam authoring and broader multi-object modeling workflows.

Gema Engine is not currently a replacement for Prisma3D, Blender or a general-purpose game engine. Feature presence in the source does not imply full production readiness.

## Build and release policy

GitHub Actions builds the `studio-3d-foundation` branch on push and through `workflow_dispatch`. It builds and verifies a debug APK, then uploads the `gema-engine-v4-debug-apk` artifact for 90 days. Commits marked `[release]` also request a prerelease; if repository Actions permissions block release creation, the APK artifact remains available and the build is not discarded. Builds do not merge changes into `main`.

### Local build (recommended)

Requirements: JDK 17, Gradle 8.9, Android SDK Platform 35, and `ANDROID_SDK_ROOT` (or `ANDROID_HOME`) set to your SDK directory. This repository currently has no Gradle Wrapper, so Gradle 8.9 must be installed and available on `PATH`.

See [BUILDING.md](BUILDING.md) for complete setup instructions.

**Windows:**
```bat
scripts\build-debug.bat
```

**Linux/macOS:**
```bash
chmod +x scripts/build-debug.sh
./scripts/build-debug.sh
```

Or run Gradle directly:

    gradle --no-daemon clean assembleDebug

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

The result is a debug APK, not a signed production release. Compilation still needs real-device verification.

## Long-term direction

1. Reach a reliable Prisma3D-like mobile modeling and animation workflow.
2. Complete materials, texture workflows, rigging, animation and rendering.
3. Combine 2D and 3D creation and compositing.
4. Expand into a local multimedia development environment with scripting and shader tools.
5. Add an AI assistant that can operate and extend the engine through explicit, safe tools.


## V4 interface rebuild

- Landscape-first Android workspace with immersive status/navigation bars hidden during editor use.
- Compact top command bar for editor modes, undo/redo, save and dock visibility.
- Dedicated left tool rail, independent scene hierarchy, central 3D viewport and right inspector.
- Collapsible hierarchy, inspector, timeline and console; viewport-maximize mode.
- Bottom animation timeline with transport, time scrubbing and visible keyframe lanes, plus a console dock.
- Redesigned home, project library and new-project flow to use a desktop-style horizontal shell.
- Keyboard shortcuts when a hardware keyboard is connected: G move, R rotate, S scale, Space playback, Ctrl+S save, Ctrl+Z undo and Ctrl+Y redo.

V4 remains an early development build. The game runtime, debugger, build pipeline and several advanced editor panels are not yet implemented; their navigation entries are informational and do not represent completed functionality.


## Blender-inspired workflow · 0.5.0-dev

### Functional foundations in this branch
- Landscape-first immersive workspace with independently hideable tool rail, Outliner, inspector, timeline and console, plus viewport maximize mode.
- Workspace profiles for Layout, Modeling, UV Editing, Shading, Animation, Rigging and 2D Animation. Each changes the selected editor area, dock visibility and contextual left-hand tool rail.
- Outliner eye and lock controls plus Blender-style scene collections. Objects can be grouped, moved between collections, hidden individually or by collection, and collections can be renamed or collapsed. Collection membership and visibility are serialized in GME. Locked nodes cannot be transformed through the gizmo.
- Searchable operator palette from F3 or the top-bar search button, with quick commands for mesh creation, workspace changes, selection, visibility, locking, collections, timeline and file operations. Shift+A opens Add and Shift+D duplicates the selected object. Object/Edit mode keyboard toggle with Tab; G, R and S transform tools; A select all in Edit Mode; H hide selected and Alt+H reveal all; 1, 2 and 3 choose vertex, edge and face selection; Ctrl+S, Ctrl+Z, Ctrl+Y and Space.
- Edit Mode commands: vertex/edge/face component selection, multi-selection, select all/invert/clear, extrusion and inset for triangular faces, interior manifold-edge bevel, edge split, edge merge, subdivision, normal recalculation and normal flipping.
- Animation clip selection, create/rename/delete clip, set clip duration, select active keyframe time, create/delete keyframes and tracks, playback and a basic bottom timeline.
- UV0 tools, PBR material properties, texture slots, shader editor, armature/weight tools, camera/light settings and model/scene interchange formats described below.

### Blender areas still planned or limited
- Sculpting, Texture Paint, Rendering results, Compositing, Geometry Nodes, Scripting/Text Editor and full Graph Editor/NLA/Drivers remain planned or incomplete.
- The UV editor is a basic UV0 editor; seam marking, multiple UV layers and production unwrap tools are not complete.
- Mesh topology is triangle-oriented; Knife and quad-based Loop Cut are not implemented. Bevel is limited to validated interior manifold edges.
- Animation interpolation is linear; Bezier graph editing and action/NLA management are not implemented.
- The viewport is an OpenGL ES 2.0 editor renderer, not Blender Cycles or Eevee. Lighting, shadows and several post-processing settings remain approximate or incomplete.
- The Game workspace/runtime, debugger and game build pipeline are not implemented.

### Project and interchange formats
- Native project/autosave: GME.
- Model interchange: GLB, glTF 2.0, OBJ, STL, ASCII PLY and partial ASCII FBX support. Binary FBX is not supported.
- Scene export supports GLB/glTF and OBJ+MTL workflows; external asset packaging remains limited.
