package com.wallpaperhub.ui.designsystem

import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.media.FieldDigest
import com.wallpaperhub.data.media.MediaSourceStamp
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Identical gallery / queue / mix requests share the result, not multiple encoders.
 * Stripes bound memory even across years of imports; unrelated keys can share a stripe.
 * A cancelled waiter never owns the ongoing decode's lifetime.
 */
internal class ThumbnailWork {
    private val stripes = Array(64) { Mutex() }
    private val slots = Semaphore(2)

    suspend fun <T : Any> obtain(key: String, hit: () -> T?, generate: suspend () -> T?): T? {
        val lock = stripes[key.hashCode() and (stripes.size - 1)]
        return lock.withLock {
            hit() ?: slots.withPermit { hit() ?: generate() }
        }
    }

    companion object {
        fun key(item: WallpaperEntity, stamp: MediaSourceStamp): String = "v5-" + FieldDigest.hash(
            listOf(item.id, item.uri, item.type.name, stamp.sizeBytes.toString(), stamp.revisionStamp.toString(),
                item.width.toString(), item.height.toString(), item.duration.toString()))
    }
}
