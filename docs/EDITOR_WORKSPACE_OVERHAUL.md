# Gema Engine — Editor Workspace Overhaul

Branch: `editor-workspace-overhaul`

This branch is an isolated editor refactor. It is intentionally not merged into `prisma-parity-dev` and no APK build has been run.

## Design references and decisions

- The main work area should be the 3D viewport. Scene hierarchy, inspector and timeline are overlays/docks that can be shown or hidden without resizing the viewport.
- The editor uses a compact neutral-gray palette with a warm orange active state. The top toolbar is for navigation and frequent actions; specialist parameters stay in the inspector.
- The viewport offers vertex points, wireframe, solid, material preview and rendered modes. Camera view presets focus the selected object and a dedicated free-view action exits scene-camera mode.
- Object, camera and light selection should be possible directly in the viewport; the hierarchy is an alternate route, not the only route.
- Keep common operations one tap away, while PBR maps and less-used options remain under an advanced disclosure.
- Animation data should be represented as a hierarchy of channels with time-aligned key markers, rather than only a numeric scrubber.

## Implemented in this branch

### Workspace and navigation
- Compact gray editor theme and smaller controls.
- Floating, translucent, independently retractable Scene, Inspector and Timeline docks.
- The viewport remains full-size underneath the docks.
- Scene hierarchy rows can collapse/expand child groups and show camera/light entries.
- Inspector tab labels have been shortened and active tabs/toggles use a visible selected state.
- The project home screen uses a creative-workspace dashboard with a prominent new/open project action, a recent-project card and compact workflow tiles for modeling, rigging, materials, lighting/cameras, 2D and assets.
- Landscape orientation and immersive system-bar handling are retained.
- Hardware keyboard shortcuts: F focuses the selection; G/R/S choose move/rotate/scale.

### Viewport, camera and lights
- Shading choices: Vertices, Wireframe, Solid, Material and Rendered.
- Background, scene-light and grid switches have active/inactive visual states.
- Front/Side/Top/Perspective presets center on the selected object; Focus frames it; Libre exits scene-camera view.
- Camera and light helpers are drawn as small viewport glyphs and can be selected. Their hierarchy rows expose Select, Rename, Duplicate and Delete actions. Camera and point-light helpers can be moved with the transform gizmo. Directional-light rotation changes its ray direction.
- The transform gizmo is thinner and its drag hit region is kept away from the central pivot to reduce accidental camera/object gesture conflicts.
- Scene lights drive direct illumination in Material and Rendered modes when at least one scene light exists. Material mode falls back to studio preview lights only when the scene has no lights; Rendered mode never invents scene lights. Directional light vectors represent the direction travelled by light rays, so the shader uses the inverse vector as the direction from the surface toward the light.
- The background switch changes the viewport clear color. It is not an HDRI sky system.

### Materials and exports
- Simple material workflow: color swatches and one primary texture picker.
- Advanced material workflow: normal, metallic/roughness, occlusion and emissive texture maps, plus PBR factors.
- Selected-model glTF/GLB export now passes through the scene exporter so material maps can be preserved.
- Selected-model OBJ export can write OBJ + MTL + embedded texture images into a chosen folder.
- Full-scene GLB/glTF and OBJ + MTL + texture-folder export remain available.
- PNG viewport capture remains available.
- MP4 is explicitly marked as not implemented; no fake export action is exposed.

### Animation and rigging
- Timeline/Dope Sheet panel shows diamond key markers, a playhead and a time ruler.
- Track groups can expand into transform subchannels. Tracks can represent scene nodes and bone proxy nodes.
- Keyframe lanes can be scrubbed to set the current time.
- Rig workflow modes: Simple human-rig preset, Intermediate connected-bone creation, and Advanced per-vertex influence editing.
- The Simple preset creates a humanoid layout with pelvis, spine, torso, neck, head, upper arms, forearms, wrists, thighs, explicit knee joints, lower legs and ankles.
- Advanced mode has a manual radial vertex-weight brush with adjustable radius and strength, plus direct selected-vertex weight adjustment. It is not Blender's bone-heat solver.
- Automatic weights use the existing nearest-bone-segment distance heuristic and keep up to four influences per vertex.

### Mesh topology
- Capsule primitive now uses an indexed ring mesh with a duplicated UV seam rather than duplicating each triangle corner. Current generated topology uses 223 control vertices and 416 triangles.
- Mesh Edit Mode offers one- and two-level uniform triangle subdivision of the whole mesh, plus a selected-face operation that also splits adjacent triangles along shared geometric edges. Each fully subdivided triangle becomes four triangles; UV seams remain split and skin weights are interpolated. Multi-level subdivision is preflighted against geometry limits to avoid partially applying a refused operation.
- Mesh Edit Mode also offers one- and three-pass Laplacian smoothing. Coincident triangle-soup vertices are grouped geometrically so UV/material seam duplicates move together.
- Mesh Edit Mode includes a separate Loop subdivision pass (one or two levels) with a triangle one-ring vertex rule, boundary handling, edge repositioning, UV/tangent interpolation and up to four interpolated skin influences. This is distinct from uniform midpoint subdivision.
- Additional face operations include Poke Face, Split Face, inset, extrude, delete and normal recalculation.
- Loop subdivision is a triangle-mesh implementation, not Catmull-Clark and not a non-destructive modifier stack. Non-manifold/irregular input repair is still future work.

### Physics and simulation
- Physics bodies now have independent compound BOX, SPHERE and CAPSULE colliders, with optional static triangle-MESH colliders. Each collider stores its own center, local rotation, dimensions/radius/height, enabled state and trigger flag; collider settings are saved in the native project.
- Primitive colliders can be auto-fitted from mesh bounds and then edited independently. Static MESH colliders use the model's source triangles (capped at 20,000 triangles for mobile cost); a viewport debug overlay shows the active collider volumes and mesh wireframe.
- Rigid bodies expose Static, Kinematic and Dynamic modes, world gravity plus per-body gravity scale, mass, restitution, friction, linear/angular damping, collision layers and masks.
- The solver uses a 120 Hz fixed-step accumulator with bounded substeps. It supports sphere/sphere, sphere/oriented-box, oriented-box/oriented-box (15-axis SAT), capsule/sphere, capsule/capsule and capsule/box contacts, and static triangle-mesh contacts against spheres, capsules and boxes, plus a ground plane.
- Compound body contacts support trigger overlap collection. Trigger overlaps are currently available inside the physics world; they are not yet delivered to a visual event graph or scripting callbacks.
- Saved body-to-body constraints include Point (coincident anchors), Distance and Spring joints. Springs expose rest length, stiffness and damping.
- A first Soft Body / Cloth mode is available for indexed meshes. The Cloth primitive creates a shared-vertex grid; users can pin its top edge or individual vertices and adjust structural stiffness, damping, approximate bending stiffness, gravity scale, wind direction/strength and solver iterations. The solver uses Verlet-style integration, edge-length constraints and opposite-vertex distance constraints across adjacent triangles, with a ground-plane collision.
- Soft-body rest positions and pins are stored in the native project; transient previous positions are rebuilt when a project is loaded.

### Render effects
- Fog density and color, plus vignette strength, are editable and passed into the scene shader.
- Exposure (EV), saturation and contrast are persisted and applied after the basic tone-mapping stage.
- Preview quality currently limits the shader light budget (LOW: one light, MEDIUM: two, HIGH: four).
- Shadow maps, cascaded shadows, SSAO, bloom, HDRI skies and volumetric effects remain marked as unavailable rather than inert controls.

## Known limits — not presented as completed

- Advanced rigging does not yet have Blender's bone-heat solver, weight smoothing/mirroring, normalization or complete per-bone brush workflows. A manual radial vertex influence brush with adjustable radius/strength is available; automatic weighting remains a nearest-bone-segment distance heuristic.
- The timeline shows keys and channels and supports scrubbing, but keyframe selection/move/scale editing and a Graph Editor/F-curves are still pending. The current transform key data stores position, rotation and scale together.
- Camera/light glyphs are viewport overlays, not full 3D camera frustums or light-volume meshes. Point lights can be positioned; directional lights store the direction travelled by their rays in the position vector. Projects saved before project format 4 are migrated by reversing the legacy directional vector once during load.
- The renderer still has no real shadow-map pipeline, cascaded shadows, SSAO, bloom/exposure, HDRI cubemap loading, animated sky shaders, volumetric clouds/fog volumes, rain or GPU particle system.
- The existing fog is a simple shader fog, not volumetric fog. The background toggle is a clear-color toggle.
- MP4 encoding, video editing/timeline tracks for media and render queues are not implemented.
- Rigid-body contacts are still a lightweight custom solver: it now has a sweep-and-prune body broad phase, but still lacks angular impulses/inertia tensors, friction cones, sleeping, CCD and contact-manifold stabilization. Static triangle meshes are triangle-tested against sphere, capsule and box bodies; the triangle path still lacks a BVH acceleration structure. Dynamic triangle meshes, convex-hull generation and mesh-to-mesh contact are not implemented. The static mesh path is capped at 20,000 triangles. Capsule/box and some degenerate contacts remain approximate. It is not a replacement for Godot Jolt, Unity PhysX or Unreal Chaos.
- Point and distance joints constrain anchor separation only; they do not lock relative rotation. Spring joints are axial springs. Hinge/slider joints, angular limits, motors, break forces and ragdoll joint chains are not implemented.
- Cloth/soft-body is a simple edge-spring surface solver with pins, a floor plane, uniform directional acceleration wind and approximate opposite-vertex bending-distance constraints. It has no self-collision, collisions with other rigid bodies, aerodynamic drag/pressure, dihedral-angle bending, turbulence, volume preservation, tear model, cache baking or simulation interpolation. It is not Blender's full Cloth/Soft Body or XPBD system.
- Trigger overlaps are collected during the current physics step but are not yet exposed through a node/event/script API.
- Soft-body transient velocity history is not persisted; reloading a native project starts from the saved current mesh with its stored rest shape and pins.
- Laplacian smoothing can shrink geometry and is intended as a basic utility, not a feature-preserving sculpt or remeshing tool.
- Mesh subdivision includes uniform triangle subdivision and triangle Loop subdivision; bevel, edge-loop cuts, Catmull-Clark, quad-aware edge selection and a non-destructive modifier stack are future work.
- Dock resizing/drag-repositioning, full touch gesture shortcuts and advanced object-mode/edit-mode parity remain future work.
- The mobile GLES renderer has a more limited feature/performance budget than desktop Blender's Eevee/Cycles or Godot's Forward+ renderer. Renderer features must be tiered by device capability rather than copied as desktop toggles.

## External references reviewed

- Godot stable physics introduction: separate collision objects, multiple collision shapes, static/rigid/character body roles, fixed physics ticks, material response and collision layers/masks:
  https://docs.godotengine.org/en/stable/tutorials/physics/physics_introduction.html
- Godot stable physics index: rigid bodies, collision shapes, joints, ragdolls, physics interpolation and SoftBody3D are distinct systems:
  https://docs.godotengine.org/en/stable/tutorials/physics/index.html
- Godot 4.6 editor layout: viewport in the middle, Scene and Inspector docks at the sides, bottom panels fold away when not in use:
  https://docs.godotengine.org/en/4.6/getting_started/introduction/first_look_at_the_editor.html
- Godot Inspector dock and foldable property groups:
  https://docs.godotengine.org/en/4.6/tutorials/editor/inspector_dock.html
- Blender 4.5 viewport modes, gizmos, overlays and transform orientation:
  https://docs.blender.org/manual/en/4.5/editors/3dview/introduction.html
  https://docs.blender.org/manual/en/4.5/editors/3dview/display/shading.html
- Blender Dope Sheet channel stacks and time-aligned keyframes:
  https://docs.blender.org/manual/en/4.5/editors/dope_sheet/introduction.html
  https://docs.blender.org/manual/en/4.5/editors/dope_sheet/navigating.html
- Blender automatic weights use a bone-heat influence method; the manual also warns that automatic weights can need cleanup:
  https://docs.blender.org/manual/en/4.5/animation/armatures/skinning/parenting.html
- Godot 4.6 Environment includes panorama/procedural/physical skies, depth/height fog and volumetric fog; volumetric features are renderer-dependent:
  https://docs.godotengine.org/en/4.6/tutorials/3d/environment_and_post_processing.html
  https://docs.godotengine.org/en/4.6/classes/class_environment.html
- Godot 4.6 GPU particles are a separate 3D particle subsystem with process materials and draw passes:
  https://docs.godotengine.org/en/4.6/classes/class_gpuparticles3d.html
  https://docs.godotengine.org/en/4.6/tutorials/3d/particles/creating_a_3d_particle_system.html
- Blender Eevee uses a dedicated shadow-map/virtual-shadow-map pipeline with explicit memory and quality tradeoffs:
  https://docs.blender.org/manual/en/4.5/render/eevee/light_settings.html
- Blender 5.3 Cloth: mesh-based fabric simulation, pinning, wind/environment interaction, caches and separate stretch, compression, shear and bending springs:
  https://docs.blender.org/manual/en/5.3/physics/cloth/introduction.html
- Blender 5.3 Subdivide: selected-edge behavior differs for one, two or three selected edges and for triangle, quad and n-gon faces:
  https://docs.blender.org/manual/en/5.3/modeling/meshes/editing/edge/subdivide.html
- Blender rigid-body collisions: primitive collision volumes are efficient, bounds-fitted options; mesh-based shapes represent geometry more closely at higher cost:
  https://docs.blender.org/manual/en/latest/physics/rigid_body/properties/collisions.html
- glTF 2.0 allows image resources to be external, data-URI embedded or stored in a GLB bufferView:
  https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html

- Godot stable physics introduction: separate collision objects, collision shapes, fixed-rate processing, friction/bounce and collision layers/masks:
  https://docs.godotengine.org/en/stable/tutorials/physics/physics_introduction.html
- Godot latest feature list includes static/animatable/rigid/character bodies, joints, soft bodies, ragdolls, areas, and primitive or mesh collision generation:
  https://docs.godotengine.org/en/latest/about/list_of_features.html
- Unreal Engine 5.9 Chaos overview: rigid-body dynamics, constraints, damping/friction, cloth, ragdolls, vehicles, physics fields and fluids:
  https://dev.epicgames.com/documentation/unreal-engine/physics-in-unreal-engine
- Unreal Physics Bodies reference: compound primitive collision, box/sphere/capsule and convex elements, collision responses and optional CCD:
  https://dev.epicgames.com/documentation/unreal-engine/physics-bodies-reference-for-unreal-engine
- Unity current Collider overview: a collision shape need not match the rendered mesh, and multiple primitive colliders can form a compound body:
  https://docs.unity3d.com/es/current/Manual/CollidersOverview.html
- Unity current Rigidbody reference: mass, gravity, damping, kinematic bodies, interpolation, constraints and continuous collision modes:
  https://docs.unity3d.com/es/current/Manual/class-Rigidbody.html
- Blender collision shape reference: primitive shapes are efficient and fitted from bounds; mesh-based shapes are closer to source geometry:
  https://docs.blender.org/manual/en/latest/physics/rigid_body/properties/collisions.html
- Blender Cloth introduction: mesh-based cloth, pinning, caches and spring families for stretch, shear and bending:
  https://docs.blender.org/manual/en/latest/physics/cloth/introduction.html
- Blender mesh Subdivide operator: edge/face cuts, triangle/quad behavior, smoothness and cut-count options:
  https://docs.blender.org/manual/en/5.0/modeling/meshes/editing/edge/subdivide.html

## Verification status

- Thirteen GitHub Actions runs were automatically started by earlier pushes while the workflow still had a push trigger for this development branch. All thirteen ended in failure at `:app:compileDebugKotlin`; the APK verification, artifact upload and prerelease steps were skipped.
- The failure logs identified a missing comma in `PhysicsBody`, duplicate `selectedViewTarget()` declarations and editor/subdivision symbol issues. The missing comma and duplicate declaration have since been corrected in source; the subdivision preflight now uses collection `count()`.
- These source corrections have **not** been recompiled or tested on a device. This is not a verified build and no APK was produced by those failed runs.
- To prevent repeat builds on every source commit, `.github/workflows/android.yml` was changed to `workflow_dispatch` only. No new build is started by pushes to this branch; a manual dispatch is required and has not been used.

Static source review only; compile and device testing are still required before merging.

## Phase 2 — mesh-based collision and modeling operations

### Implemented after the initial workspace pass
- A `MESH` collision shape now reads the selected node's actual indexed triangle geometry, applies its object transform and collider-local offset, and builds a static triangle surface.
- Static mesh colliders are visible in the Physics overlay as the source mesh wireframe.
- The Physics inspector exposes `Malla` alongside Box, Sphere and Capsule. It only allows this shape on static bodies; dynamic/kinematic bodies are directed to primitive colliders.
- The custom solver now resolves static triangle-mesh contacts against sphere, capsule and oriented-box colliders, including trigger overlap handling through the existing contact pipeline.
- Mesh queries have an object bounds rejection and per-triangle bounds rejection before closest-point testing. The current implementation caps generated collision triangles at 20,000.
- Body pairs now pass through a sweep-and-prune broad phase sorted on world X, followed by Y/Z AABB rejection, collision-layer/mask filtering and shape-specific narrow-phase tests. Compound collider pairs also pass through world-AABB rejection, reducing unnecessary tests for separated bodies.
- Mesh collision uses the actual model geometry rather than a generated bounding box. It is intentionally a static-world option; dynamic concave mesh simulation is not supported.
- Added a Poke Face modeling operation: a selected triangle is split into three triangles around a new center vertex, with UVs, tangents and skin influences interpolated.
- Added Split Face: duplicates the selected triangle's corner vertices and all available per-vertex attributes, disconnecting that face from adjacent triangles without changing its visible shape.
- The Physics inspector exposes per-body gravity scale (0× to 5×), persisted in the native scene format; older files default to 1×.
- Existing face tools include triangle extrude, inset, delete, selected-face subdivision, global triangle subdivision, smoothing and normal recalculation.
- The cloth panel exposes a bending-strength control. Bending links are derived from opposite vertices across shared triangle edges and are rebuilt when mesh topology changes.
- Physics world gravity and solver iteration quality are now project settings saved in the native project file; older projects default to Earth gravity and eight solver iterations.
- Added an automatic compound-box approximation for dynamic or static bodies. It partitions source triangles into up to six slices along the mesh's longest bounds axis and generates independently editable boxes from occupied slices.
- The approximation is exposed in the Physics inspector as "Aproximar malla con 6 cajas". It adds the generated shapes without deleting existing colliders.
- The compound-box generator is explicitly an inexpensive bounds-based approximation, not a true convex hull or V-HACD decomposition. Concave openings and thin details may be filled by the generated boxes and should be corrected in the collider inspector.

### Physics design rules drawn from engine documentation
- Primitive shapes are preferred for moving bodies because they are cheaper and more stable.
- Exact triangle meshes are intended for static scene geometry; dynamic concave collision should use compound primitives or a convex approximation.
- Multiple colliders may be attached to one body to build a compound approximation.
- Collision mesh preprocessing should remove invalid triangles and duplicate points before any future accelerated broad-phase/mesh cooking stage.
- A proper convex decomposition (e.g. V-HACD-style) is a separate feature; this branch does not claim to implement it. The new multi-box slice approximation is not convex decomposition and may overfill concavities.

### Current limitations
- Mesh-to-mesh, mesh-to-oriented-box and dynamic concave mesh contacts are not implemented.
- Mesh collision is triangle iteration with AABB rejection, not a BVH acceleration structure. Large levels should be simplified and profiled.
- Triangle contacts are two-sided and use sphere, capsule and oriented-box narrow-phase tests; they are not a complete replacement for a production collision library.
- The solver remains a custom lightweight Kotlin solver. It is not Chaos, PhysX, Jolt or Blender's simulation backend.
- Soft body is still a lightweight position-based edge-constraint approximation with gravity, uniform wind, pins, a floor and bending constraints derived from shared triangle edges. Self-collision, cloth-to-mesh collision, fluid simulation and cached simulation playback are not yet implemented.
- Fracture/destruction, particles with collision, volumetric fog/clouds, HDR environment lighting and a production shadow-map pipeline remain future systems.

## Cross-engine reference map

- Godot 4.6: primitive/convex/concave collision tradeoffs, mesh-to-trimesh generation, soft bodies, GPU particle collisions and environment/volumetric fog:
  https://docs.godotengine.org/en/4.6/tutorials/physics/collision_shapes_3d.html
  https://docs.godotengine.org/en/4.6/tutorials/physics/soft_body.html
  https://docs.godotengine.org/en/4.6/tutorials/3d/particles/collision.html
  https://docs.godotengine.org/en/4.6/about/list_of_features.html
- Unity 6: collider component design, convex requirements for moving rigidbodies, compound colliders and mesh cooking/performance:
  https://docs.unity3d.com/6000.0/Documentation/Manual/CollidersOverview.html
  https://docs.unity3d.com/6000.0/Documentation/Manual/physics-optimization-cpu-mesh-cooking-options.html
- Unreal Engine 5.9: Chaos rigid bodies, cloth, fields and Geometry Collection fracture:
  https://dev.epicgames.com/documentation/unreal-engine/physics-in-unreal-engine
  https://dev.epicgames.com/documentation/unreal-engine/overview-of-physics-fields-in-unreal-engine
  https://dev.epicgames.com/documentation/en-us/unreal-engine/destruction-overview
- Blender 4.5: mesh collision shape selection, rigid-body surface response, subdivision, poke/extrude/inset topology and non-destructive modifier stacks:
  https://docs.blender.org/manual/en/4.5/physics/rigid_body/properties/collisions.html
  https://docs.blender.org/manual/en/4.5/modeling/meshes/editing/edge/subdivide.html
  https://docs.blender.org/manual/en/4.5/modeling/meshes/editing/face/extrude_faces.html
  https://docs.blender.org/manual/en/4.5/modeling/modifiers/introduction.html

## Development continuation — topology and reference architecture

### Loop smooth subdivision (new)

Mesh Edit Mode now also exposes **Loop suave** and **Loop ×2**. This is a triangle-topology Loop subdivision pass rather than the existing flat midpoint tessellation: interior vertices use a valence-weighted one-ring rule, boundary vertices use the boundary rule, and edge points use adjacent opposite vertices where available. UV coordinates, tangents and up to four skin influences are interpolated for generated edge vertices. UV seam duplicates remain separate because topology is evaluated from mesh indices.

The operation is destructive when applied, like the existing mesh-edit commands. It is guarded by a vertex budget and supports one or two levels. It is not Catmull-Clark, does not create a non-destructive modifier stack, and does not repair non-manifold or inconsistently wound input meshes automatically.

### Reference principles used

- **Godot:** keep collision shapes independent from render meshes; support rigid, static, character-like and deformable bodies; use fixed physics updates and explicit collision layers/masks. See the [physics overview](https://docs.godotengine.org/en/stable/tutorials/physics/physics_introduction.html), [3D collision shapes](https://docs.godotengine.org/en/stable/tutorials/physics/collision_shapes_3d.html) and [SoftBody3D guide](https://docs.godotengine.org/en/latest/tutorials/physics/soft_body.html).
- **Unity:** compound primitive colliders are efficient approximations and can be configured independently from the visible mesh; reserve mesh colliders for cases that need them. See [Unity collider guidance](https://docs.unity3d.com/Manual/CollidersOverview.html).
- **Unreal Engine:** treat rigid-body simulation, cloth, fields and destruction as distinct systems that can share a physics foundation. Gema Engine should add these incrementally rather than presenting a single lightweight solver as a complete Chaos equivalent. See [Unreal physics](https://dev.epicgames.com/documentation/es-es/unreal-engine/physics-in-unreal-engine) and [Geometry Collections](https://dev.epicgames.com/documentation/en-us/unreal-engine/geometry-collections-user-guide).
- **Blender:** separate geometry generation, deformation and simulation; make room for an ordered modifier stack and procedural geometry graph rather than accumulating one-off destructive buttons. See [Blender modifier architecture](https://docs.blender.org/manual/en/latest/modeling/modifiers/introduction.html) and [physics systems](https://docs.blender.org/manual/en/latest/physics/introduction.html).

These references inform design decisions; Gema Engine's code and data formats remain independently implemented.

### Build automation

The Android workflow on this feature branch is now **manual-dispatch only**. This avoids compiling or publishing while source work is still in progress. The existing workflow retains its debug APK and prerelease steps for a future explicitly authorized dispatch.


## Phase 3 — Android performance and editor usability (December 2, 2026)

### Implemented in source; not compiled or device-tested
- The rigid-body world now builds a per-solver-pass sweep-and-prune list sorted by each body's aggregate world-space minimum X. Candidate pairs are rejected on X, Y and Z bounds before collision masks and shape-specific contact tests.
- The broad-phase candidate list is conservative for each solver pass. Candidate colliders are refreshed before narrow-phase contact resolution so positional corrections from earlier contacts in that pass are reflected. The sweep-and-prune stage is a body-level broad phase; static triangle meshes still need a separate triangle BVH.
- The GLES renderer now caches attribute and uniform locations per GL program. The cache is cleared after shader replacement and EGL surface/context creation, so stale program locations are not reused.
- Per-frame lighting arrays are reused rather than allocated every frame. Opaque and transparent draw lists are also reused; transparent objects remain depth-sorted before drawing.
- GSL exposes `uTime`, `uViewport`, `uCameraPosition`, `vTexCoord`, `vWorldPosition`, `vNormal` and `vTangent`, plus common GLSL ES math functions. A pauseable 30 Hz shader-time preview allows procedural animated materials without running the main animation timeline. A pulse example is available in both GSL and raw GLSL ES 1.00.
- The viewport now uses `GLSurfaceView.RENDERMODE_WHEN_DIRTY`. Camera gestures, scene updates, shading changes, viewport toggles, shader changes and activity resume request a new frame. The existing playback/physics loop continues to push scene changes at its capped 30 Hz update cadence.
- The Android UI uses rounded ripple buttons with larger minimum touch targets, clearer Spanish inspector labels, taller tab controls, and a larger scrollable shader editor. The timeline drawer starts collapsed to preserve viewport space on phone-sized screens and can still be opened from its existing control.
- The Android workflow remains `workflow_dispatch` only on this branch. No build, compile, workflow dispatch, release or APK publication was started for this phase, in accordance with the development instruction.

### Android-oriented architecture rules
- Keep the render path capability-aware. Do not expose expensive desktop effects as if they were active when the GLES backend has no corresponding render pass.
- Separate CPU-side simulation/cooking from GL-thread resource creation. Cache derived data by mesh/topology revision, not by recomputing it on every frame.
- Use a reduced preview quality budget on phones and reserve expensive full-quality work for an explicit render/export action.
- Keep the viewport interactive at rest without continuously burning GPU time; active animation and simulation are allowed to request regular frames.

### Remaining gaps and prioritized next systems
1. **Collision acceleration and reliability:** add cached BVH acceleration for static triangle meshes, robust mesh preprocessing, proper convex-hull generation/decomposition, then improve solver contact manifolds, angular inertia, sleeping and continuous collision detection. Preserve the current independent collider authoring workflow.
2. **A real modifier stack:** move destructive mesh operations behind an ordered, editable stack with enable/disable, reorder, parameter editing and non-destructive preview. Add bevel and quad-aware/Catmull-Clark workflows without breaking UV seams or skin influences.
3. **Materials and rendering:** grow the shader/material system around mobile-compatible shader variants, reusable material nodes/presets and clear compile diagnostics. Add shadow maps, bloom, SSAO and HDR environment lighting only with the required framebuffer/render passes and quality tiers; do not label placeholder toggles as implemented effects.
4. **Simulation:** improve cloth constraints and collider interaction, then add particles with collision and cached playback. Fluid simulation and destruction need separate subsystems rather than being approximated by the current rigid-body solver.
5. **Animation and multimedia workflow:** strengthen keyframe editing (select, move, scale, interpolation curves), IK/rig controls, audio/video timeline tracks and render/export queues. Keep the main viewport and inspector usable on touch screens.

### Reference comparison note
- Android's official GLSurfaceView API documents `RENDERMODE_WHEN_DIRTY` and `requestRender()` for event-driven rendering; it notes that allowing the CPU/GPU to idle when the viewport is unchanged can improve battery life and overall system performance: https://developer.android.com/reference/android/opengl/GLSurfaceView
- Prisma3D's public Google Play listing describes its user-facing feature families as mesh creation, sculpting, materials/textures, timeline/keyframe animation, rigging/skinning, VFX and 3D import/export. This is a product feature inventory, not an engine API or technical implementation manual: https://play.google.com/store/apps/details?id=com.prisma3D.prisma3D
- Gema Engine uses these references as feature/workflow targets, not as a claim of implementation parity. Rendering backends, solver maturity, available hardware APIs and device memory/bandwidth are materially different across desktop engines and Android phones.


## Phase 4 — compact mobile workspace and scene-object workflow (December 2, 2026)

### Implemented in source; not compiled or device-tested
- Reworked the home screen from stacked form-like rows into a creative workspace dashboard: project creation/opening is prominent, recent work has its own compact card, and workflow shortcuts are organized into a two-column tile layout.
- Reduced the default button height and the footprint of the main editor controls. The top bar now keeps only the three dock toggles beside the project title; playback, physics, focus, save and view presets live in the single horizontally scrollable viewport toolbar.
- Removed the second camera-preset bar and the persistent bottom `GEMA 3D` footer. The viewport mode badge has moved away from the lower edge, and the hierarchy, inspector and timeline use smaller floating panels. The hierarchy starts hidden so the model gets the largest unobstructed viewport area.
- Camera and light entries now expose the same practical outliner actions as mesh objects: select, rename, duplicate and delete. Deleting the active camera exits its camera view first. Empty scenes can still show camera/light entries in the hierarchy.
- Fixed directional-light semantics: directional vectors now represent the direction travelled by rays, and the shader calculates the surface-to-light direction using the inverse vector. The point-light calculation remains based on the light's world position relative to each shaded point.
- Scene lights are now used by Material preview whenever the scene contains lights. Studio preview lights remain a fallback for Material mode when no scene lights exist; Rendered mode only uses authored scene lights.
- Increased the native `.gme` project version to 4 and migrate legacy directional-light vectors from earlier versions during load, preserving their previous lighting direction after the convention change.
- These changes have not been compiled or verified on a physical Android device. No APK or release is produced as part of this interface task.

### Remaining usability work
- Replace the current index-based camera/light helper IDs with stable scene-object IDs before introducing hierarchy reordering or asynchronous scene operations.
- Add selectable 3D camera frustums and light-direction/attenuation gizmos, while retaining low-cost overlay helpers for mobile preview.
- Support touch-resizable and dockable inspector/outliner panels, plus a true hide/show overlay command for the viewport.
- Add focused automated tests for legacy project migration, directional-light response, and add/duplicate/rename/delete operations for non-mesh scene objects.
