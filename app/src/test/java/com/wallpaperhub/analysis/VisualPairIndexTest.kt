package com.wallpaperhub.analysis

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class VisualPairIndexTest {
    @Test fun denseTenThousandDoNotMaterializeFiftyMillionPairs() {
        val same = List(10_000) { DuplicateMember("id-$it", "one", listOf(1L)) }
        assertTrue(VisualPairIndex.group(same).high.isEmpty())
        val oneOther = same.toMutableList().apply { this[99] = this[99].copy(sha256 = "two") }
        val result = VisualPairIndex.group(oneOther)
        assertEquals(10_000, result.high.single().indices.size)
        assertEquals(1.0, result.high.single().minimum, 0.0)
        assertTrue(result.possible.isEmpty())
    }

    @Test fun indirectChainDoesNotAuthorizeBulkRemoval() {
        val a=DuplicateMember("a",visualHashes=listOf(0L))
        val b=DuplicateMember("b",visualHashes=listOf(7L))
        val c=DuplicateMember("c",visualHashes=listOf(63L))
        val chain=listOf(a,b,c)
        assertEquals(3,VisualPairIndex.group(chain).high.single().indices.size)
        assertEquals(setOf("b"),DuplicatePolicy.directMatches(chain,a))
        assertEquals(setOf("a","c"),DuplicatePolicy.directMatches(chain,b))
        assertEquals(emptySet<String>(),DuplicatePolicy.directMatches(listOf(a,b.copy(isCurrent=true),c),a))
    }

    @Test fun agreesWithExhaustiveBandAndPairOracle() {
        for (seed in 0..29) {
            val r = Random(seed)
            val list = List(60) { i ->
                val base = if (i % 3 == 0) r.nextLong() else r.nextInt(8192).toLong()
                DuplicateMember(i.toString(), (i % 13).toString(), listOf(base), width = if (i % 7 == 0) 50 else 100, height = 100)
            }
            val component = MutableList(list.size) { it }
            val high = mutableListOf<Triple<Int,Int,Double>>()
            val weak = mutableListOf<Pair<Int,Int>>()
            for (i in list.indices) for (j in 0 until i) {
                val a=list[i]; val b=list[j]
                if ((0..7).none { ((a.visualHashes[0] xor b.visualHashes[0]) ushr (it*8)) and 255L == 0L }) continue
                when (DuplicatePolicy.classify(a,b)) {
                    DuplicateKind.VISUAL_HIGH -> {
                        val x=component[i]; val y=component[j]
                        for (t in component.indices) if (component[t]==y) component[t]=x
                        high += Triple(i,j,MediaDigest.sequenceSimilarity(a.visualHashes,b.visualHashes)!!)
                    }
                    DuplicateKind.VISUAL_POSSIBLE -> weak += j to i
                    else -> Unit
                }
            }
            val result = VisualPairIndex.group(list)
            val expected = list.indices.groupBy { component[it] }.values.filter { it.size>1 }.associateWith { ids ->
                high.filter { it.first in ids }.minOf { it.third }
            }
            assertEquals(expected,result.high.associate { it.indices to it.minimum })
            assertEquals(weak.filter { component[it.first]!=component[it.second] }.toSet(),
                result.possible.map { it.indices[0] to it.indices[1] }.toSet())
            assertEquals(result.possible.size,result.possible.distinct().size)
        }
    }
}
