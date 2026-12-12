package com.wallpaperhub.playback.engine

import com.wallpaperhub.playback.model.PlaybackMode
import kotlin.random.Random

/**
 * Runtime cursor over one already-materialized full plan.
 *
 * Strategy generation belongs to PlaybackOrderCoordinator. The wallpaper engine never performs a
 * second hidden shuffle/random operation; every mode advances through the physical plan in order.
 */
class QueueController(
    initialQueue: List<String>,
    private var mode: PlaybackMode,
    currentUri: String? = null,
    @Suppress("UNUSED_PARAMETER") random: Random = Random.Default,
    position: Int = -1,
) {
    private var queue = initialQueue
    private var currentIndex = resolveIndex(currentUri, position)

    fun current(): String? = queue.getOrNull(currentIndex)
    private fun offset(step: Int) = if (queue.isEmpty()) -1 else
        (currentIndex + step + queue.size) % queue.size

    fun next(): String? { currentIndex = offset(1); return current() }
    fun previous(): String? { currentIndex = offset(-1); return current() }
    fun peekNext(): String? = queue.getOrNull(offset(1))
    fun willCompleteShuffleRoundOnNext() =
        mode == PlaybackMode.SHUFFLE && queue.size > 1 && currentIndex == queue.lastIndex
    fun willCompleteRandomRoundOnNext() =
        mode == PlaybackMode.RANDOM && queue.size > 1 && currentIndex == queue.lastIndex
    fun index(): Int = currentIndex

    // No unbounded URI history: the previous position of a frozen plan is its predecessor.
    fun setQueue(
        newQueue: List<String>, currentUri: String? = current(), resetHistory: Boolean = false,
        position: Int = if (resetHistory) -1 else currentIndex,
    ) {
        queue = newQueue
        currentIndex = resolveIndex(currentUri, position)
    }

    fun restartRound(newQueue: List<String>, currentUri: String?) =
        setQueue(newQueue, currentUri, resetHistory = true)

    fun setMode(newMode: PlaybackMode) { mode = newMode }
    fun orderedQueue(): List<String> = queue
    private fun resolveIndex(uri: String?, preferred: Int): Int =
        if (queue.isEmpty()) -1 else queue.slotOf(uri, preferred).coerceAtLeast(0)
}
