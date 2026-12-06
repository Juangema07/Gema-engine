# Gema Engine Desktop — first workspace

Gema Engine Desktop is the first native desktop editor shell, built with Kotlin/JVM and Compose Desktop. It is developed in its own `desktop` Gradle module and does not replace or modify the Android application module.

## Platforms

- Windows: MSI installer
- Linux: DEB package
- macOS: DMG package

Use JDK 17 and Gradle 8.9.

## Run locally

```bash
gradle --no-daemon :desktop:run
```

## Package an installer

Run the task for the operating system on which the installer is being created:

```bash
gradle --no-daemon :desktop:packageMsi
gradle --no-daemon :desktop:packageDeb
gradle --no-daemon :desktop:packageDmg
```

A manual GitHub Actions workflow is available at **Actions → Gema Engine Desktop → Run workflow**. It builds Windows, Linux and macOS packages on their matching runners and uploads each installer as a separate artifact. The first PC preview is published as the GitHub release **Gema Engine PC v0.1.0 Preview**.

## Current desktop features

- Native resizable desktop window with a wide editing layout.
- Scene outliner for meshes, cameras and lights.
- Inspector for object names, transforms, basic material values, light intensity and camera field of view.
- Primitive creation for cubes and UV spheres.
- Add/select/delete for cameras and point lights.
- Mouse-drag viewport orbit, projected scene grid, axes, mesh preview and helper markers.
- Timeline panel showing imported animation clips.
- Open and save using the shared `.gme` scene/project format. The desktop writer keeps the same `GEMA_SCENE` root and light records that the Android `ProjectCodec` understands.
- Reuses the existing engine scene data structures, transforms, mesh data and `GmeCodec` from the Android source tree rather than maintaining a second copy.

## Important limitations

This is a first desktop workspace, not feature parity with the Android editor yet.

- The current desktop viewport is a lightweight Compose Canvas scene preview, not the Android OpenGL ES renderer or a desktop OpenGL renderer. It is suitable for basic scene layout and inspection, not final shading or production rendering.
- Transform editing is numeric in the inspector. Move/rotate/scale gizmos, object picking in the viewport, snapping, keyboard navigation and a full camera controller are future work.
- The desktop scene format preserves scene nodes, mesh data, materials, cameras, animation clips and light records. Android-only systems such as rig editing panels, 2D sketch layers, shader editor UI, physics controls and render-effects UI are not yet exposed in the desktop workspace.
- The desktop project codec reads the shared scene data and migrates pre-v4 directional-light vectors using the same convention as Android.
- The timeline is currently an imported-clip overview; it is not yet a full keyframe/dope-sheet editor.
- OBJ/GLB/STL/PLY import/export dialogs, asset browser, scripting, plugin support and AI tools are not yet wired into the desktop UI.

## Architecture direction

The desktop module depends on the existing engine core source files (`EngineCore.kt` and `LoopSubdivision.kt`) through a narrow Kotlin source include. The next architectural milestone is to extract renderer-independent scene, animation, geometry and project codecs into a dedicated shared module used by both Android and desktop. Platform-specific renderers and UI should remain separate while sharing the same project and scene model.
