package com.wallpaperhub.ui.flow

import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.model.WallpaperType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One immutable view per published queue. Slot lookups are O(1) on the UI thread.
 * Repeated media keep their own positions, not copies or one collapsed match. */
internal class QueueIndex(val slots: List<WallpaperEntity>) {
    private val first = HashMap<String, Int>()
    val size get() = slots.size
    val distinct get() = first.size
    val favoriteSlots: Int

    init {
        var count = 0
        slots.forEachIndexed { index, row ->
            first.getOrPut(row.uri) { index }
            if (row.isFavorite) count++
        }
        favoriteSlots = count
    }

    fun locate(uri: String?, preferred: Int = -1): Int = when {
        uri == null -> -1
        slots.getOrNull(preferred)?.uri == uri -> preferred
        else -> first[uri] ?: -1
    }

    fun item(uri: String?, preferred: Int = -1) = slots.getOrNull(locate(uri, preferred))

    /** A 1-based position is an explicit query; no text search or linear scan needed. */
    suspend fun find(input: String, likedOnly: Boolean, videoOnly: Boolean): IntArray {
        val text = input.trim()
        val position = text.takeIf { it.startsWith('#') }?.drop(1)?.toIntOrNull()
        fun accepts(row: WallpaperEntity) =
            (!likedOnly || row.isFavorite) && (!videoOnly || row.type == WallpaperType.VIDEO)
        if (position != null) {
            return if (position in 1..size && accepts(slots[position - 1])) intArrayOf(position - 1)
                else intArrayOf()
        }
        val matches = IntArray(size)
        var count = 0
        val context = currentCoroutineContext()
        for (i in slots.indices) {
            if (i % 256 == 0) context.ensureActive()
            val row = slots[i]
            if (accepts(row) && (text.isEmpty() || row.name.contains(text, ignoreCase = true) ||
                row.groupTag?.contains(text, ignoreCase = true) == true)) matches[count++] = i
        }
        return if (size == count) matches else matches.copyOf(count)
    }
}
