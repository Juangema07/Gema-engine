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
- The project home screen is reduced to new/open/recent project actions and the three main 3D workflows.
- Landscape orientation and immersive system-bar handling are retained.
- Hardware keyboard shortcuts: F focuses the selection; G/R/S choose move/rotate/scale.

### Viewport, camera and lights
- Shading choices: Vertices, Wireframe, Solid, Material and Rendered.
- Background, scene-light and grid switches have active/inactive visual states.
- Front/Side/Top/Perspective presets center on the selected object; Focus frames it; Libre exits scene-camera view.
- Camera and light helpers are drawn as small viewport glyphs and can be selected. Camera and point-light helpers can be moved with the transform gizmo. Directional-light rotation changes its direction vector.
- The transform gizmo is thinner and its drag hit region is kept away from the central pivot to reduce accidental camera/object gesture conflicts.
- Rendered mode consumes only lights explicitly present in the scene. Material mode may use studio preview illumination; this is a viewport preview and does not create scene light objects.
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

## Known limits — not presented as completed

- Advanced rigging does not yet have Blender's bone-heat solver, surface brush painting, smoothing, mirroring or weight normalization tools. The current automatic weighting is a distance heuristic.
- The timeline shows keys and channels and supports scrubbing, but keyframe selection/move/scale editing and a Graph Editor/F-curves are still pending. The current transform key data stores position, rotation and scale together.
- Camera/light glyphs are viewport overlays, not full 3D camera frustums or light-volume meshes. Point lights can be positioned; the current directional-light model stores its direction in the position vector.
- The renderer still has no real shadow-map pipeline, cascaded shadows, SSAO, bloom/exposure, HDRI cubemap loading, animated sky shaders, volumetric clouds/fog volumes, rain or GPU particle system.
- The existing fog is a simple shader fog, not volumetric fog. The background toggle is a clear-color toggle.
- MP4 encoding, video editing/timeline tracks for media and render queues are not implemented.
- Dock resizing/drag-repositioning, full touch gesture shortcuts, advanced object-mode/edit-mode parity and a production physics solver remain future work.
- The mobile GLES renderer has a more limited feature/performance budget than desktop Blender's Eevee/Cycles or Godot's Forward+ renderer. Renderer features must be tiered by device capability rather than copied as desktop toggles.

## External references reviewed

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
- glTF 2.0 allows image resources to be external, data-URI embedded or stored in a GLB bufferView:
  https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html

## Verification status

No Gradle task, Android build, test suite, workflow dispatch, release or APK publication was started for this branch. Static source inspection only; a compile and device test are required before merging.
