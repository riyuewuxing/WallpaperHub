package com.wallpaperhub.data.repo

import com.wallpaperhub.data.media.FieldDigest
import java.nio.ByteBuffer
import com.wallpaperhub.data.db.PlaylistBlock

/** Keeps queue metadata bounded regardless of how many wallpapers the user owns. */
internal object PlaybackQueueStoragePolicy {
    private const val EMPTY_JSON = "[]"

    @Suppress("UNUSED_PARAMETER")
    fun legacyQueueJson(queue: List<String>): String = EMPTY_JSON

    @Suppress("UNUSED_PARAMETER")
    fun legacyShuffleRoundJson(queue: List<String>): String = EMPTY_JSON

    private const val BLOCK_SIZE = 2048

    /** Unique-media order = first occurrence, not last occurrence. 8 KiB max per SQLite row. */
    fun encode(slots: List<String>, revision: Long): List<PlaylistBlock> {
        val ordinal = HashMap<String, Int>()
        slots.forEach { ordinal.getOrPut(it) { ordinal.size } }
        if (ordinal.size == slots.size) return emptyList()
        return (slots.indices step BLOCK_SIZE).map { from ->
            val end = minOf(from + BLOCK_SIZE, slots.size)
            val data = ByteBuffer.allocate((end - from) * Int.SIZE_BYTES)
            for (i in from until end) data.putInt(ordinal.getValue(slots[i]))
            PlaylistBlock(from / BLOCK_SIZE, revision, data.array())
        }
    }

    /** Damaged, torn or obsolete projections must never point to the wrong media. */
    fun expand(
        projection: List<String>, revision: Long, fingerprint: String, blocks: List<PlaylistBlock>,
    ): List<String> {
        if (blocks.isEmpty()) return projection
        val result = ArrayList<String>()
        blocks.forEachIndexed { index, block ->
            if (block.revision != revision || block.ordinal != index ||
                block.payload.size !in 4..BLOCK_SIZE * 4 || block.payload.size % 4 != 0
            ) return projection
            val bytes = ByteBuffer.wrap(block.payload)
            while (bytes.hasRemaining()) result.add(projection.getOrNull(bytes.int) ?: return projection)
        }
        return if (fingerprint(result) == fingerprint) result else projection
    }

    // Do not change the previously shipped fingerprint of queue blocks.
    fun fingerprint(queue: List<String>): String = FieldDigest.hash(queue)
}
