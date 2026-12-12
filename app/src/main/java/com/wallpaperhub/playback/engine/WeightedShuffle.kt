package com.wallpaperhub.playback.engine

import java.util.PriorityQueue
import kotlin.random.Random

/** Media membership is unique. Plan positions, including repeated favorites, are not. */
internal object WeightedShuffle {
    data class Plan(val slots: List<String>, val cursor: Int) {
        val current: String? get() = slots.getOrNull(cursor)
    }

    /**
     * Randomly permute both decks. Deal the favorite deck w times, spaced through the ordinary
     * deck by an error accumulator. Within a deck identical items are F favorite draws apart.
     * With F=1 there are at least max(0, w - ordinaryCount) equal edges on any circle; this
     * construction attains that bound. Rotation to the selected wallpaper preserves every edge.
     * Linear work, O(N) media and O(L) references; no weighted copies of media.
     */
    fun round(
        members: List<String>, favorites: Set<String>, weight: Int, anchor: String?,
        random: Random = Random.Default,
    ): List<String> {
        val (liked, other) = members.distinct().partition { it in favorites }
        val hot = liked.shuffled(random)
        val cold = other.shuffled(random)
        val k = weight.coerceIn(1, 10) * hot.size
        val size = k + cold.size
        if (size == 0) return emptyList()
        var carry = random.nextInt(size).toLong()
        var h = 0
        var c = 0
        val circle = ArrayList<String>(size)
        repeat(size) {
            carry += k
            if (carry >= size) {
                carry -= size
                circle.add(hot[h++ % hot.size])
            } else circle.add(cold[c++])
        }
        val pivot = circle.indexOf(anchor)
        if (pivot > 0) java.util.Collections.rotate(circle, -pivot)
        return circle
    }

    fun isExact(slots: List<String>, members: List<String>, favorites: Set<String>, weight: Int): Boolean {
        val actual = slots.groupingBy { it }.eachCount()
        return actual.size == members.size && members.all { actual[it] == if (it in favorites) weight else 1 }
    }

    private class Ticket(val uri: String, val total: Int, val phase: Double) {
        var left = total
        val due: Double get() = (total - left + phase) / total
    }

    /**
     * Never rewrite history to retroactively unplay something. Keep surviving played positions,
     * subtract their counts and schedule only positive balances. After a decrease a transitional
     * round may have excess positions; it is normalized the next time playback reaches slot zero.
     * Deleting the current item selects the old future successor if it still has a quota.
     */
    fun amend(
        old: List<String>, cursor: Int, members: List<String>, favorites: Set<String>, weight: Int,
        random: Random = Random.Default,
    ): Plan {
        val quota = LinkedHashMap<String, Int>()
        members.forEach { quota[it] = if (it in favorites) weight.coerceIn(1, 10) else 1 }
        if (quota.isEmpty()) return Plan(emptyList(), -1)
        if (cursor !in old.indices) return Plan(round(members, favorites, weight, null, random), 0)
        if (cursor == 0 && old.first() in quota) {
            return Plan(round(members, favorites, weight, old.first(), random), 0)
        }
        val out = ArrayList<String>()
        for (i in 0..cursor) {
            val uri = old[i]
            val count = quota[uri] ?: continue
            out.add(uri)
            quota[uri] = count - 1
        }
        if (old[cursor] !in quota) {
            val next = (cursor + 1 until old.size).firstNotNullOfOrNull { i ->
                old[i].takeIf { (quota[it] ?: 0) > 0 }
            } ?: quota.keys.firstOrNull { quota.getValue(it) > 0 }
            if (next == null) {
                val nextRound = round(members, favorites, weight, null, random)
                return Plan(nextRound, 0)
            }
            out.add(next)
            quota[next] = quota.getValue(next) - 1
        }
        val index = out.lastIndex
        val boundary = out.first()
        val due = PriorityQueue(compareBy<Ticket> { it.due }.thenBy { it.uri })
        // Remaining quantities are bounded by 10; a forced candidate is possible only with
        // <= 20 positions left. Scan those few slots instead of maintaining a second heap.
        var remaining = 0
        for ((uri, n) in quota) if (n > 0) {
            due.add(Ticket(uri, n, random.nextDouble()))
            remaining += n
        }
        while (remaining > 0) {
            val prev = out.last()
            val forced = if (remaining > 20) null else due
                .filter { it.uri != prev && 2 * it.left + (if (it.uri == boundary) 1 else 0) > remaining }
                .maxByOrNull { it.left }
            val item = if (forced != null) {
                due.remove(forced)
                forced
            } else {
                val a = due.remove()
                if (a.uri == prev && due.isNotEmpty()) due.remove().also { due.add(a) } else a
            }
            out.add(item.uri)
            item.left -= 1
            if (item.left > 0) due.add(item)
            remaining--
        }
        return Plan(out, index)
    }
}

internal fun List<String>.slotOf(uri: String?, preferred: Int = -1): Int {
    if (uri == null) return -1
    return if (getOrNull(preferred) == uri) preferred else indexOf(uri)
}
