# Gema Engine 0.3.0-dev

Gema Engine is an Android-first 3D editor prototype and the first stage of a broader multimedia engine. The current development target is a comfortable mobile modeling and animation workflow, with glTF/GLB as the primary interchange format.

> **Development status:** source work is in progress. The current 0.3.0-dev changes have intentionally not been compiled or device-tested yet. Do not treat this branch as a verified Prisma3D replacement. The next APK will only be produced when the project owner explicitly authorizes a build.

## Current editor foundations

### Mobile workspace and viewport
- Android-native editor with scene hierarchy, tool tabs, timeline and export panels.
- OpenGL ES 2.0 viewport source with grid, camera orbit, pinch zoom, two-finger pan, view presets and adaptive focus framing.
- Move, rotate and scale gizmos with screen-space axis handles, rotation rings and scale handles.
- Local/world transform-space control, snapping, numeric transform editing and undo/redo.
- Touch targets and viewport panel sizing adjusted for smaller screens.
- Primitive creation and mesh editing for vertices, visible edges and triangular faces.
- Selected-edge split inserts midpoint geometry across every incident triangle while retaining UV and per-vertex attribute seams.
- Vertex and face deletion, edge welding/movement, face extrusion and inset, normal recalculation and normal flipping.
- Uniform UV-aware triangle subdivision and guarded Loop subdivision, with geometry-size limits to reduce accidental memory spikes.
- Sketch canvas with multiple editable layers, per-layer visibility and opacity, rename/delete actions and undoable strokes.
- Atomic local autosave that preserves the previous valid project file if a save is interrupted; animation rotation interpolation follows the shortest angular path.
- Idle viewport rendering on demand in this branch, with explicit redraw requests for camera, shader, lighting, gesture and scene changes.

### Workspace and viewport improvements (feature/pro-workspace-foundation)
- Non-destructive per-object modifier stack: Uniform Subdivision, Loop Subdivision, Laplacian Smooth and Mirror. Modifier order, enable/disable, iterations and type-specific parameters are persisted in `.gme`; viewport preview is evaluated on a cached copy, with an explicit Apply Stack action for destructive bake. Preview complexity is bounded.
- Mesh editing now includes adjustable manifold-edge bevel, multi-selection of vertices/edges/faces, select-all/invert/clear, multi-vertex translation, multi-vertex/face deletion and multi-edge merge. Vertex moves can use proportional influence with adjustable radius and Smooth/Linear/Sharp falloff. Selection is shown as a viewport overlay and bulk operations are limited for mobile safety.
- Selected-mesh and scene-wide OBJ/glTF export evaluate enabled modifiers on temporary copies; the original project mesh remains unchanged unless the user applies the stack.
- UV0 workspace: planar XY/XZ/YZ and box projection, per-vertex UV dragging, UV-island detection/selection, island move/scale/rotate, fit-to-tile without changing aspect ratio, and simple grid packing. Island drags are hit-tested and clamped to the 0–1 tile; UV topology analysis is bounded for mobile memory. This is not a texel-density optimizer; multiple UV channels, seam authoring and texture painting remain future work.
- The animation editor includes draggable position, rotation and scale channels on X/Y/Z; independent tangent handles, range selection and keyframe scaling remain future work.
- Wide-window workspace switches to a side-by-side layout: viewport and transform controls remain in the main column while the scene/inspector tabs occupy a compact right column. Narrow screens retain a stacked touch-first layout.
- Viewport display modes: Wireframe hides filled triangles and draws mesh edges only; Solid suppresses texture maps; Material displays assigned material maps; Rendered adds the currently supported fog/vignette preview effects.
- The Rendered view is still a viewport preview, not a separate offline/final render pipeline. Bloom, physically accurate shadows, and complete post-processing remain incomplete.
- Animation clips can be extended in five-second increments or assigned a custom duration. Keyframes can be selected, nudged, and deleted from the Dope Sheet-style list. Each key can use Constant, Linear, or eased Bezier-style interpolation, with the mode serialized in .gme projects.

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
- The initial Graph Editor draws and allows dragging position, rotation and scale keyframes on the X/Y/Z channels in time and value, and visualizes Constant, Linear and eased Bezier-style segments. Independent Bézier tangent handles, range selection, keyframe scaling and full Blender-style Dope Sheet interaction are still outstanding.
- UV island editor supports selection, move/scale/rotate and basic grid packing; automatic seam authoring, multiple UV sets and texel-density-aware packing remain outstanding.
- Camera and light data are still stored in separate scene collections rather than unified transformable scene nodes.
- Vertex/edge/face selection still focuses on one element at a time; multi-selection, bevel, loop cuts and a non-destructive modifier stack are outstanding.


These are still required or need substantial validation:
- Build verification and testing on real Android devices, including low-memory and mid-range GPUs.
- Complete transform-space correctness for rotation and scale, pivot/origin tools, orthographic camera and more robust selection.
- Full UV editor, UV channel selection, texture painting, texture sampler/wrap metadata and broader material extensions.
- More complete glTF behavior: additional vertex attribute sets, morph targets, advanced animation interpolation, more texture extensions and edge-case validation.
- More complete rig editing, weight painting, IK, retargeting and GPU skinning.
- Binary FBX support and additional interchange formats. Blender .blend files require a conversion/interchange pipeline; they are not read directly.
- Shadows, environment maps, screen-space ambient occlusion, bloom and a fuller post-processing/render pipeline.
- 2D/3D compositing, vector and text layers, video timeline and MP4 export.
- Bevel, loop cuts, multi-selection, non-destructive modifier stacks and broader multi-object modeling workflows.

Gema Engine is not currently a replacement for Prisma3D, Blender or a general-purpose game engine. Feature presence in the source does not imply full production readiness.

## Build and release policy

GitHub Actions is **manual-only** (workflow_dispatch). Pushing source changes does not start a build or publish a release. The workflow builds a debug APK, verifies it exists and uploads the `gema-engine-debug-apk` artifact. It publishes a prerelease only when manually run against `main`.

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
