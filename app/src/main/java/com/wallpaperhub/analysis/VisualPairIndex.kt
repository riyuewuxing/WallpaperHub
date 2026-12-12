package com.wallpaperhub.analysis

/**
 * The old scanner retained boxed pairs for all collisions, every HIGH edge and every pair within
 * every HIGH component. 10k flat thumbnails can cause 49,995,000 entries in each collection.
 * Keep only a per-left dedup stamp and component minimum. POSSIBLE results still require one pair
 * per actual manual review, never per unrelated hash collision. No thresholds or bands changed.
 */
internal object VisualPairIndex {
    data class Cluster(val indices: List<Int>, val minimum: Double)
    data class Result(val high: List<Cluster>, val possible: List<Cluster>)

    fun group(members: List<DuplicateMember>, checkActive: () -> Unit = {}): Result {
        val n = members.size
        val empty = Result(emptyList(), emptyList())
        if (n < 2) return empty
        val first = members.first()
        if (!first.sha256.isNullOrBlank() && members.all { it.sha256 == first.sha256 }) return empty
        // Fully compatible identical fingerprints with at least two distinct byte streams form
        // a connected complete multipartite graph. Every edge has similarity 1.
        if (first.visualHashes.isNotEmpty() && members.all {
                it.visualHashes == first.visualHashes && it.durationMs == first.durationMs &&
                    it.width == first.width && it.height == first.height
            }) return Result(listOf(Cluster(members.indices.toList(), 1.0)), emptyList())

        val parent = IntArray(n) { it }
        val rank = IntArray(n)
        val minimum = DoubleArray(n) { 1.0 }
        fun root(k: Int): Int {
            var i = k
            while (i != parent[i]) {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }
        fun union(left: Int, right: Int, similarity: Double) {
            var a = root(left)
            var b = root(right)
            if (rank[a] < rank[b]) { val tmp = a; a = b; b = tmp }
            parent[b] = a
            minimum[a] = minOf(minimum[a], minimum[b], similarity)
            if (a != b && rank[a] == rank[b]) rank[a]++
        }
        val buckets = Array(2048) { ArrayList<Int>() }
        val seen = IntArray(n)
        val possible = ArrayList<Cluster>()
        var hasPossible = false
        fun pass(high: Boolean) {
            seen.fill(0)
            buckets.forEach { it.clear() }
            for (i in members.indices) {
                if (i % 64 == 0) checkActive()
                val a = members[i]
                val hash = a.visualHashes.getOrNull(a.visualHashes.size / 2) ?: continue
                for (band in 0..7) {
                    val bucket = buckets[(band shl 8) or ((hash ushr (8*band)) and 255L).toInt()]
                    for (j in bucket) {
                        if (seen[j] == i + 1) continue
                        seen[j] = i + 1
                        if (!high && root(i) == root(j)) continue
                        val b = members[j]
                        val kind = DuplicatePolicy.classify(a, b)
                        if (kind == DuplicateKind.VISUAL_HIGH && high) {
                            union(i, j, checkNotNull(MediaDigest.sequenceSimilarity(a.visualHashes, b.visualHashes)))
                        } else if (kind == DuplicateKind.VISUAL_POSSIBLE) {
                            if (high) hasPossible = true else possible.add(Cluster(
                                listOf(j, i), checkNotNull(MediaDigest.sequenceSimilarity(a.visualHashes, b.visualHashes)),
                            ))
                        }
                    }
                    bucket.add(i)
                }
            }
        }
        pass(true)
        val components = members.indices.groupBy { root(it) }.mapNotNull { (id, indices) ->
            if (indices.size < 2) null else Cluster(indices, minimum[id])
        }
        if (hasPossible && components.singleOrNull()?.indices?.size != n) pass(false)
        return Result(components, possible)
    }
}
