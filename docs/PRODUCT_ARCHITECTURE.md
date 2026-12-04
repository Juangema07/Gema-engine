# Gema Engine — arquitectura de producto

## Principio

Gema Engine se desarrolla en orden 3D-first. La primera versión útil debe ser un editor móvil de modelos y escenas 3D coherente, no una colección de pantallas que simulan un motor de juegos completo.

Los modos comparten un proyecto y sus recursos, pero cada modo tiene su propia superficie de herramientas. No se habilita un modo de producto solo porque exista un botón para abrirlo: debe tener una implementación real, un flujo de proyecto y pruebas.

## Etapa 1 — Estudio 3D

Es el foco actual y el modo de entrada por defecto.

- Escena, jerarquía, primitivas y edición de malla.
- Transformaciones, pivotes, selección, herramientas de modelado y una pila no destructiva inicial por objeto (subdivisión, Loop, suavizado y espejo por eje).
- UV0, detección y transformación de islas, proyección planar/cúbica y empaquetado básico; materiales PBR, texturas, luces y previsualización.
- Rigging y animación.
- Importación y exportación con glTF/GLB, OBJ, STL y PLY.
- Guardado local y formato de proyecto GME.

La prioridad es completar los flujos de modelado y hacerlos fiables en Android antes de ampliar el producto. La pila de modificadores actual se evalúa en vista previa, se conserva en GME y usa caché por firma de geometría/parámetros; faltan más tipos y pruebas de rendimiento. El editor UV actual trabaja con TEXCOORD_0 y un empaquetado de cuadrícula; no equivale todavía a un sistema UV profesional.

## Etapa 2 — Espacios creativos separados

Los espacios disponibles hoy son herramientas del estudio 3D: modelado, animación, rigging, materiales/render, shaders y un lienzo 2D básico.

Los futuros espacios de desarrollo de juegos y composición multimedia deben abrirse como modos independientes, no como pestañas añadidas sin contexto. Cada modo tendrá:
- una barra de herramientas propia;
- paneles y flujo de trabajo apropiados;
- acciones y capacidades reales;
- acceso al mismo proyecto, biblioteca de recursos y escenas cuando corresponda.

## Etapa 3 — Motor de desarrollo

El modo de juegos se construirá después de estabilizar la creación 3D. Su alcance deberá cubrir, por fases, escena de ejecución, entrada, lógica/scripting, física más completa, recursos, depuración y empaquetado. La simulación física actual es solo una base experimental; no se debe anunciar como un motor de física terminado.

## Separación técnica prevista

- EngineCore.kt: datos de escena, nodos, mallas, transformaciones y formatos de proyecto.
- AssetImport.kt y EditorFeatures.kt: intercambio de recursos y funciones de editor.
- WorkspaceCatalog.kt: catálogo de modos y su estado real (disponible, básico o planificado).
- MainActivity.kt: navegación y presentación Android. Debe delegar la lógica del motor en módulos, no convertirse en un contenedor de toda la lógica futura.
- Futuros módulos de juego/composición: se incorporarán como subsistemas separados que consumen el proyecto y sus recursos compartidos.

## Criterio de activación

Un modo planificado permanece visible como dirección futura, pero no es accionable ni se presenta como una función lista. Se promociona a disponible solo cuando el flujo esencial está implementado y verificado.

## Estado

Esta hoja describe la dirección de producto, no certifica funciones futuras. Los cambios actuales son trabajo de código fuente; requieren compilación autorizada y validación en dispositivos Android antes de considerarse verificados.
