package com.wallpaperhub.data.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaybackQueueStoragePolicyTest {
    @Test
    fun largeQueuesAreNeverSerializedIntoLegacySingleRowColumns() {
        val queue = List(7_280) { index ->
            "file:///storage/emulated/0/Android/data/com.wallpaperhub/files/wallpapers/$index.jpg"
        }

        assertEquals("[]", PlaybackQueueStoragePolicy.legacyQueueJson(queue))
        assertEquals("[]", PlaybackQueueStoragePolicy.legacyShuffleRoundJson(queue.drop(1)))
    }

    @Test
    fun fingerprintIsStableButChangesWhenQueueOrderChanges() {
        val queue = listOf("file:///a.jpg", "file:///b.jpg", "file:///c.jpg")

        assertEquals(
            PlaybackQueueStoragePolicy.fingerprint(queue),
            PlaybackQueueStoragePolicy.fingerprint(queue.toList()),
        )
        assertNotEquals(
            PlaybackQueueStoragePolicy.fingerprint(queue),
            PlaybackQueueStoragePolicy.fingerprint(queue.reversed()),
        )
    }

    @Test fun normalizedReferencesAreBoundedAndRevisionChecked() {
        val media = List(10000) { "file:/sample/$it" }
        val slots = List(100000) { media[it % media.size] }
        val digest = PlaybackQueueStoragePolicy.fingerprint(slots)
        val blocks = PlaybackQueueStoragePolicy.encode(slots, 433)
        assertEquals(49, blocks.size)
        assertEquals(400000, blocks.sumOf { it.payload.size })
        assertEquals(true, blocks.all { it.payload.size <= 8192 })
        assertEquals(slots, PlaybackQueueStoragePolicy.expand(media, 433, digest, blocks))
        assertEquals(media, PlaybackQueueStoragePolicy.expand(media, 434, digest, blocks))
        assertEquals(media, PlaybackQueueStoragePolicy.expand(media, 433, digest, blocks.drop(1)))
        assertEquals(media, PlaybackQueueStoragePolicy.expand(media, 433, "bad hash", blocks))
        assertEquals(media, PlaybackQueueStoragePolicy.expand(media, 432, "", emptyList()))
        assertEquals(emptyList<Any>(), PlaybackQueueStoragePolicy.encode(media, 437))
    }
}
