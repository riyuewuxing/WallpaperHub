package com.wallpaperhub.ui.designsystem

import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.media.FieldDigest
import com.wallpaperhub.data.media.MediaSourceStamp
import com.wallpaperhub.data.model.WallpaperType
import com.wallpaperhub.data.repo.PlaybackQueueStoragePolicy
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ThumbnailWorkTest {
    @Test fun shippedQueueDigestIsStableAcrossUtf8AndOccurrences() {
        val fields = listOf("α|β", "壁纸", "x", "x")
        // Generated independently with Python struct.pack(">I",len(utf8)) and hashlib.sha256.
        assertEquals("90870c1e1e34d196cd3d868c8e0cc9271156bea9729339d4674a21952d1b07b6",
            PlaybackQueueStoragePolicy.fingerprint(fields))
        assertNotEquals(FieldDigest.hash(listOf("a|b","c")),FieldDigest.hash(listOf("a","b|c")))
    }

    @Test fun identityAndRevisionChangeThePathButFavoritesAndRenamesDoNot() {
        val item=WallpaperEntity("a/b","file:///photos/sun",WallpaperType.STATIC,"sun",11L)
        val stamp=MediaSourceStamp(340,100)
        val key=ThumbnailWork.key(item,stamp)
        assertTrue(key.matches(Regex("v5-[a-f0-9]{64}")))
        assertNotEquals(key,ThumbnailWork.key(item.copy(id="ab"),stamp))
        assertNotEquals(key,ThumbnailWork.key(item.copy(uri="file:///photos/cloud"),stamp))
        assertNotEquals(key,ThumbnailWork.key(item,stamp.copy(revisionStamp=101)))
        assertEquals(key,ThumbnailWork.key(item.copy(isFavorite=true,name="cloud"),stamp))
    }

    @Test fun oneGenerationForOneHundredWaiters() = runBlocking {
        val gate=ThumbnailWork()
        val count=AtomicInteger()
        val ready=AtomicReference<Int?>(null)
        val result=List(100) { async(Dispatchers.Default) {
            gate.obtain("same", { ready.get() }) {
                val v=count.incrementAndGet()
                delay(5)
                ready.set(v)
                v
            }
        } }.awaitAll()
        assertEquals(1,count.get())
        assertTrue(result.all { it==1 })
    }

    @Test fun cancellationReleasesStripeAndPermit() = runBlocking {
        val gate=ThumbnailWork()
        val entered=CompletableDeferred<Unit>()
        val first=launch {
            gate.obtain<Int>("a",{null}) { entered.complete(Unit);awaitCancellation() }
        }
        entered.await()
        first.cancelAndJoin()
        assertEquals(42,withTimeout(3000) { gate.obtain("a",{null}) { 42 } })
    }
}
