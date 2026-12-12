package com.wallpaperhub.playback.engine

import com.wallpaperhub.playback.model.PlaybackMode
import kotlin.random.Random
import org.junit.Test
import org.junit.Assert.*

class WeightedShuffleTest {
    private val eight = List(8) { "item-$it" }
    private val likes = eight.take(2).toSet()

    @Test fun twelvePositionsAndSecondFavoriteSurviveTraversal() {
        val slots = WeightedShuffle.round(eight, likes, 3, eight[0], Random(41))
        assertEquals(12, slots.size)
        assertEquals(6, slots.count { it in likes })
        assertEquals(3, slots.count { it == eight[1] })
        assertEquals(eight.first(), slots.first())
        val idx = slots.lastIndexOf(eight.first())
        val restored = QueueController(slots, PlaybackMode.SHUFFLE, eight.first(), position = idx)
        assertEquals(idx, restored.index())
        val next = restored.peekNext()
        assertEquals(next, restored.next())
        assertEquals(eight.first(), restored.previous())
        restored.setQueue(slots.toList())
        assertEquals(idx, restored.index())
        repeat(12_000) { restored.next() }
        assertEquals(idx, restored.index())
        assertNotEquals(slots.last(), slots.first())
    }

    @Test fun quotaSpacingAndScale() {
        val random = Random(52)
        for (n in listOf(0, 1, 2, 3, 8, 15, 1000, 10000)) {
            val members = List(n) { "uri_$it" }
            for (f in listOf(0, 1, n / 5, n / 2, n - 1, n).distinct().filter { it in 0..n }) {
                val marked = members.take(f).toSet()
                for (w in listOf(1, 3, 10)) {
                    val samples = mutableListOf<Long>()
                    repeat(if (n >= 1000) 6 else 60) {
                        val seed = random.nextInt()
                        val start = System.nanoTime()
                        val slots = WeightedShuffle.round(members, marked, w, members.firstOrNull(), Random(seed))
                        samples += (System.nanoTime() - start) / 1000
                        assertEquals(slots, WeightedShuffle.round(members, marked, w, members.firstOrNull(), Random(seed)))
                        assertEquals(n + (w - 1) * f, slots.size)
                        assertTrue(WeightedShuffle.isExact(slots, members, marked, w))
                        val same = slots.indices.count { slots[it] == slots[(it+1)%slots.size] }
                        assertEquals(when {
                            f == 1 -> (w - (n-1)).coerceAtLeast(0)
                            n == 1 -> 1
                            else -> 0
                        }, same)
                    }
                    if (n >= 1000) println("plan n=$n f=$f w=$w generation-us=$samples")
                }
            }
        }
    }

    @Test fun amendPreservesHistoryAndQuotas() {
        val old = WeightedShuffle.round(eight, likes, 3, eight.first(), Random(5))
        for (i in old.indices) for (w in listOf(1, 2, 10)) {
            for (removed in listOf(null, old[i], old.getOrNull(i+1))) {
                val changed = eight.filterNot { it == removed } + "import"
                val marked = setOf(eight.last(), eight.first(), "import")
                val plan = WeightedShuffle.amend(old, i, changed, marked, w, Random(i))
                val prefix = old.take(i+1).filter { it != removed }
                assertTrue(plan.current in changed)
                if (removed != old[i]) assertEquals(old[i], plan.current)
                assertEquals(prefix, plan.slots.take(prefix.size))
                assertFalse(removed in plan.slots)
                changed.forEach { u ->
                    val quota = if (u in marked) w else 1
                    assertEquals(maxOf(quota, prefix.count { it == u }), plan.slots.count { it == u })
                }
            }
        }
        assertEquals(-1, WeightedShuffle.amend(old, 2, emptyList(), likes, 10).cursor)
    }
}
