package com.gema.engine

import kotlin.math.sqrt

/**
 * Triangle-mesh Loop subdivision. Unlike midpoint tessellation, this also
 * repositions old vertices using the one-ring topology, producing a smooth
 * limit-surface approximation while keeping the mesh editable.
 *
 * The operation is index-topology aware: UV seam duplicates remain separate,
 * so texture seams are not welded accidentally.
 */
object LoopSubdivision {
    private data class Edge(val a: Int, val b: Int) {
        companion object {
            fun of(a: Int, b: Int) = if (a < b) Edge(a, b) else Edge(b, a)
        }
    }

    fun apply(mesh: MeshData, levels: Int = 1, maxVertices: Int = 180_000): Boolean {
        if (mesh.positions.isEmpty() || levels !in 1..2) return false
        val projected = mesh.positions.size.toLong() + mesh.triangleIndices.size.toLong() * 2L
        if (projected > maxVertices) return false

        repeat(levels) {
            if (!subdivideOnce(mesh, maxVertices)) return false
        }
        recalculateNormals(mesh)
        return true
    }

    private fun subdivideOnce(mesh: MeshData, maxVertices: Int): Boolean {
        val sourceIndices = if (mesh.triangleIndices.isEmpty())
            mesh.positions.indices.toList() else mesh.triangleIndices.toList()
        if (sourceIndices.isEmpty() || sourceIndices.size % 3 != 0 ||
            sourceIndices.any { it !in mesh.positions.indices }) return false

        val oldCount = mesh.positions.size
        val edgeOpposites = linkedMapOf<Edge, MutableList<Int>>()
        val neighbors = Array(oldCount) { linkedSetOf<Int>() }
        for (i in sourceIndices.indices step 3) {
            val a = sourceIndices[i]; val b = sourceIndices[i + 1]; val c = sourceIndices[i + 2]
            neighbors[a].add(b); neighbors[a].add(c)
            neighbors[b].add(a); neighbors[b].add(c)
            neighbors[c].add(a); neighbors[c].add(b)
            edgeOpposites.getOrPut(Edge.of(a, b)) { mutableListOf() }.add(c)
            edgeOpposites.getOrPut(Edge.of(b, c)) { mutableListOf() }.add(a)
            edgeOpposites.getOrPut(Edge.of(c, a)) { mutableListOf() }.add(b)
        }

        val edgeCount = edgeOpposites.size
        if (oldCount.toLong() + edgeCount.toLong() > maxVertices) return false
        val hasUvs = mesh.texCoords0.size == oldCount
        val hasTangents = mesh.tangents0.size == oldCount
        val hasJoints = mesh.joints0.size == oldCount
        val hasWeights = mesh.weights0.size == oldCount

        fun weightedVec3(indices: List<Int>, weights: List<Float>): Vec3 {
            var x = 0f; var y = 0f; var z = 0f
            indices.forEachIndexed { i, index ->
                val p = mesh.positions[index]; val w = weights[i]
                x += p.x * w; y += p.y * w; z += p.z * w
            }
            return Vec3(x, y, z)
        }
        fun normalizeTangent(t: Vec4): Vec4 {
            val length = sqrt(t.x*t.x + t.y*t.y + t.z*t.z).coerceAtLeast(0.000001f)
            return Vec4(t.x/length, t.y/length, t.z/length, if (t.w < 0f) -1f else 1f)
        }
        fun blendWeights(indices: List<Int>, weights: List<Float>): Pair<IntArray, Vec4> {
            val combined = linkedMapOf<Int, Float>()
            indices.forEachIndexed { i, index ->
                val joints = mesh.joints0[index]
                val w = mesh.weights0[index]
                val values = floatArrayOf(w.x, w.y, w.z, w.w)
                for (slot in 0 until minOf(4, joints.size)) {
                    if (values[slot] > 0f) combined[joints[slot]] =
                        (combined[joints[slot]] ?: 0f) + values[slot] * weights[i]
                }
            }
            val strongest = combined.entries.sortedByDescending { it.value }.take(4)
            val total = strongest.sumOf { it.value.toDouble() }.toFloat().coerceAtLeast(0.000001f)
            val joints = IntArray(4); val values = FloatArray(4)
            strongest.forEachIndexed { i, entry -> joints[i] = entry.key; values[i] = entry.value / total }
            return joints to Vec4(values[0], values[1], values[2], values[3])
        }

        val newPositions = mesh.positions.map { it.copy() }.toMutableList()
        val newUvs = if (hasUvs) mesh.texCoords0.map { it.copy() }.toMutableList() else mutableListOf()
        val newTangents = if (hasTangents) mesh.tangents0.map { it.copy() }.toMutableList() else mutableListOf()
        val newJoints = if (hasJoints) mesh.joints0.map { it.copyOf() }.toMutableList() else mutableListOf()
        val newWeights = if (hasWeights) mesh.weights0.map { it.copy() }.toMutableList() else mutableListOf()

        // Loop's even-vertex rule: boundary 3/4 + 1/8 + 1/8;
        // interior beta = 3/16 for valence 3, otherwise 3/(8n).
        for (vertex in 0 until oldCount) {
            val adjacent = neighbors[vertex].toList()
            if (adjacent.isEmpty()) continue
            val boundaryNeighbors = adjacent.filter { neighbor ->
                edgeOpposites[Edge.of(vertex, neighbor)]?.size == 1
            }
            val p = mesh.positions[vertex]
            val updated = if (boundaryNeighbors.size >= 2) {
                weightedVec3(listOf(vertex, boundaryNeighbors[0], boundaryNeighbors[1]),
                    listOf(0.75f, 0.125f, 0.125f))
            } else {
                val n = adjacent.size.toFloat()
                val beta = if (adjacent.size == 3) 3f/16f else 3f/(8f*n)
                val indices = listOf(vertex) + adjacent
                val weights = listOf(1f - n*beta) + List(adjacent.size) { beta }
                weightedVec3(indices, weights)
            }
            newPositions[vertex] = updated
        }

        val edgeIndices = linkedMapOf<Edge, Int>()
        for ((edge, opposite) in edgeOpposites) {
            val (a, b) = edge
            val midpointIndex = newPositions.size
            edgeIndices[edge] = midpointIndex
            val edgePoint = if (opposite.size >= 2) {
                weightedVec3(listOf(a, b, opposite[0], opposite[1]),
                    listOf(0.375f, 0.375f, 0.125f, 0.125f))
            } else weightedVec3(listOf(a, b), listOf(0.5f, 0.5f))
            newPositions.add(edgePoint)

            if (hasUvs) {
                val ua = mesh.texCoords0[a]; val ub = mesh.texCoords0[b]
                newUvs.add(Vec2((ua.x+ub.x)*0.5f, (ua.y+ub.y)*0.5f))
            }
            if (hasTangents) {
                val ta = mesh.tangents0[a]; val tb = mesh.tangents0[b]
                newTangents.add(normalizeTangent(Vec4((ta.x+tb.x)*0.5f,
                    (ta.y+tb.y)*0.5f, (ta.z+tb.z)*0.5f,
                    if (ta.w+tb.w < 0f) -1f else 1f)))
            }
            if (hasJoints && hasWeights) {
                val result = blendWeights(listOf(a,b), listOf(0.5f,0.5f))
                newJoints.add(result.first); newWeights.add(result.second)
            }
        }

        val result = ArrayList<Int>(sourceIndices.size * 4)
        for (i in sourceIndices.indices step 3) {
            val a=sourceIndices[i]; val b=sourceIndices[i+1]; val c=sourceIndices[i+2]
            val ab=edgeIndices[Edge.of(a,b)] ?: return false
            val bc=edgeIndices[Edge.of(b,c)] ?: return false
            val ca=edgeIndices[Edge.of(c,a)] ?: return false
            result.addAll(listOf(a,ab,ca, b,bc,ab, c,ca,bc, ab,bc,ca))
        }
        mesh.positions.clear(); mesh.positions.addAll(newPositions)
        mesh.texCoords0.clear(); if (hasUvs) mesh.texCoords0.addAll(newUvs)
        mesh.tangents0.clear(); if (hasTangents) mesh.tangents0.addAll(newTangents)
        mesh.joints0.clear(); if (hasJoints) mesh.joints0.addAll(newJoints)
        mesh.weights0.clear(); if (hasWeights) mesh.weights0.addAll(newWeights)
        mesh.triangleIndices.clear(); mesh.triangleIndices.addAll(result)
        return true
    }

    private fun recalculateNormals(mesh: MeshData) {
        val sums = MutableList(mesh.positions.size) { Vec3() }
        val indices = if (mesh.triangleIndices.isEmpty()) mesh.positions.indices.toList()
            else mesh.triangleIndices
        for (i in indices.indices step 3) {
            if (i + 2 >= indices.size) break
            val ia=indices[i]; val ib=indices[i+1]; val ic=indices[i+2]
            if (ia !in mesh.positions.indices || ib !in mesh.positions.indices || ic !in mesh.positions.indices) continue
            val a=mesh.positions[ia]; val b=mesh.positions[ib]; val c=mesh.positions[ic]
            val ab=Vec3(b.x-a.x,b.y-a.y,b.z-a.z); val ac=Vec3(c.x-a.x,c.y-a.y,c.z-a.z)
            val n=Vec3(ab.y*ac.z-ab.z*ac.y,ab.z*ac.x-ab.x*ac.z,ab.x*ac.y-ab.y*ac.x)
            listOf(ia,ib,ic).forEach { index ->
                sums[index].x+=n.x; sums[index].y+=n.y; sums[index].z+=n.z
            }
        }
        mesh.normals.clear()
        sums.forEach { n ->
            val length=sqrt(n.x*n.x+n.y*n.y+n.z*n.z).coerceAtLeast(0.000001f)
            mesh.normals.add(Vec3(n.x/length,n.y/length,n.z/length))
        }
    }
}
