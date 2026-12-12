package com.wallpaperhub

import android.graphics.PixelFormat
import android.media.ImageReader
import android.net.Uri
import android.os.*
import android.util.Log
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.wallpaperhub.data.db.*
import com.wallpaperhub.data.model.WallpaperType
import com.wallpaperhub.data.repo.PlaybackQueueStoragePolicy
import com.wallpaperhub.playback.engine.WeightedShuffle
import com.wallpaperhub.playback.engine.WallpaperVisibilityPolicy
import com.wallpaperhub.wallpaper.GLVideoRenderer
import com.wallpaperhub.wallpaper.RenderTransitionPolicy
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import java.util.zip.CRC32
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** Disposable synthetic AVD only. No commands affecting system settings or real user data. */
class CloudProbe {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private fun guard() {
        check(BuildConfig.DEBUG && Build.HARDWARE in setOf("goldfish", "ranchu"))
        check(InstrumentationRegistry.getArguments().getString("synthetic") == "yes")
    }

    @Test fun roomScale() = runBlocking {
        guard()
        for (count in listOf(1_000, 10_000)) {
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                val dao = db.wallpaperDao()
                val batch = List(count) { i ->
                    WallpaperEntity("probe-$i", "content://example.invalid/"+"a".repeat(260)+"/$i.jpg",
                        WallpaperType.STATIC, "sample-$i.jpg", i.toLong(), isFavorite = i % 2 == 0,
                        inPlaylist = true, playlistOrder = i.toLong())
                }
                val t = SystemClock.elapsedRealtime()
                dao.insertAll(batch)
                assertEquals(count, dao.count())
                assertTrue(dao.insertAll(batch.take(10)).all { it == -1L })
                val inserted = SystemClock.elapsedRealtime()
                assertEquals(count, dao.allSnapshot().size)
                assertEquals(count, dao.findByUris(batch.map { it.uri }).size)
                val members = dao.canonicalPlaylistSnapshot()
                assertEquals(count, members.size)
                val rows = SystemClock.elapsedRealtime()
                val uris = members.map { it.uri }
                val likes = members.filter { it.isFavorite }.mapTo(HashSet()) { it.uri }
                val slots = WeightedShuffle.round(uris, likes, 10, null, Random(27))
                assertTrue(WeightedShuffle.isExact(slots, uris, likes, 10))
                val fingerprint = PlaybackQueueStoragePolicy.fingerprint(slots)
                db.playbackDao().putBlocks(PlaybackQueueStoragePolicy.encode(slots, 7))
                val blocks = db.playbackDao().getBlocks()
                assertEquals(slots, PlaybackQueueStoragePolicy.expand(slots.distinct(), 7, fingerprint, blocks))
                val planned = SystemClock.elapsedRealtime()
                dao.assignGroup(members.take(100).map { it.id }, "Probe")
                dao.flipFavoriteBatch(members.take(100).map { it.id })
                assertEquals(100, dao.allSnapshot().count { it.groupTag == "Probe" })
                assertEquals(count, dao.deleteByIds(members.map { it.id }))
                assertEquals(0, dao.count())
                val mem = Runtime.getRuntime()
                Log.i("WPH_QA","n=$count slots="+slots.size+" blocks="+blocks.size+
                    " insertMs="+(inserted-t)+" readMs="+(rows-inserted)+" planStoreMs="+(planned-rows)+
                    " batchMs="+(SystemClock.elapsedRealtime()-planned)+
                    " heapAfter="+(mem.totalMemory()-mem.freeMemory())+" heapMax="+mem.maxMemory())
            } finally { db.close() }
        }
    }

    @Test fun realMedia3TwoSurfaces() {
        guard()
        val media = File(context.cacheDir, "synthetic-probe.mp4")
        inst.context.assets.open("sample.mp4").use { input -> media.outputStream().use { input.copyTo(it) } }
        repeat(2) { surfaceNumber -> probe(Uri.fromFile(media), surfaceNumber) }
    }

    private fun probe(uri: Uri, surfaceNumber: Int) {
        val drawing = HandlerThread("QA-render").apply { start() }
        val sink = HandlerThread("QA-rgba").apply { start() }
        val handler = Handler(drawing.looper)
        val reader = ImageReader.newInstance(240, 360, PixelFormat.RGBA_8888, 4)
        val counts = AtomicInteger()
        val loops = AtomicInteger()
        val codes = ConcurrentHashMap.newKeySet<Long>()
        val drawn = AtomicInteger()
        val changes = AtomicInteger()
        var lastCrc = -1L
        val confirmed = CountDownLatch(1)
        val failed = AtomicReference<String?>(null)
        val allowed = AtomicBoolean()
        val begin = SystemClock.elapsedRealtime()
        reader.setOnImageAvailableListener({ r ->
            r.acquireLatestImage()?.use { img ->
                val p = img.planes[0]
                val pixels = p.buffer
                val crc = CRC32()
                for (y in 12 until img.height-12 step 7) for (x in 12 until img.width-12 step 7) {
                    val start = y*p.rowStride+x*p.pixelStride
                    repeat(3) { crc.update(pixels.get(start+it).toInt()) }
                }
                codes.add(crc.value)
                if (lastCrc != crc.value) changes.incrementAndGet()
                lastCrc = crc.value
                drawn.incrementAndGet()
            }
        }, Handler(sink.looper))
        fun onGL(f: () -> Unit) {
            val result = FutureTask<Unit>(Callable { f() })
            check(handler.post(result))
            result.get(15, TimeUnit.SECONDS)
        }
        var renderer: GLVideoRenderer? = null
        lateinit var source: GLVideoRenderer.VideoDecoderRenderSource
        fun apply(raw: Boolean, opt: Boolean, visible: Boolean = true, screen: Boolean = true, hot: Boolean = false) {
            val play = WallpaperVisibilityPolicy.canPlayVideo(visible, screen, true, false, raw, opt, hot)
            onGL {
                allowed.set(play)
                if (play) source.resume() else source.pause()
            }
            Log.i("WPH_QA", "out=$surfaceNumber raw=$raw opt=$opt visible=$visible screen=$screen hot=$hot mayPlay=$play")
        }
        fun resumeAndVerify() {
            val previous = counts.get()
            val startDrawn = drawn.get()
            val startDistinct = changes.get()
            apply(true, true)
            Thread.sleep(1500)
            Log.i("WPH_QA", "resume: callbacks="+(counts.get()-previous)+" drawn="+
                (drawn.get()-startDrawn)+" changedRGB="+(changes.get()-startDistinct))
            assertTrue(counts.get() - previous >= 3)
            assertTrue(drawn.get() - startDrawn >= 3)
            assertTrue(changes.get() - startDistinct >= 3)
        }
        fun verifyPause() {
            Thread.sleep(850)
            val old = counts.get()
            val p = drawn.get()
            Thread.sleep(1000)
            Log.i("WPH_QA", "pause: deltaCallbacks="+(counts.get()-old)+" deltaDraw="+(drawn.get()-p))
            assertTrue(counts.get()-old <= 1)
            assertEquals(p, drawn.get())
        }
        try {
            onGL {
                val gl = GLVideoRenderer(reader.surface, 240, 360, 320, 480)
                renderer = gl
                val play = WallpaperVisibilityPolicy.canPlayVideo(true,true,true,false,true,true,false)
                allowed.set(play)
                source = GLVideoRenderer.VideoDecoderRenderSource(context, uri,
                    onVideoLoop = { loops.incrementAndGet() }, onDecodeFailure = { failed.set("decoder") }) {
                    counts.incrementAndGet()
                    if (allowed.get()) gl.draw()
                }
                if (!play) source.pause()
                RenderTransitionPolicy.withoutOffscreenTransition { gl.transitionTo(source) }
                gl.awaitFirstFrame(source,"qa",10_000L, { confirmed.countDown() }, { failed.set(it) })
                gl.draw()
            }
            assertTrue("first frame:" + failed.get(), confirmed.await(13,TimeUnit.SECONDS))
            Thread.sleep(if (surfaceNumber == 0) 7500 else 2200)
            Log.i("WPH_QA", "raw=true opt=true startup motion out=$surfaceNumber callbacks="+
                counts.get()+" drawn="+drawn.get()+" distinctRGB="+codes.size+" loops="+loops.get())
            assertTrue("distinct RGB="+codes.size, codes.size>=8)
            if (surfaceNumber == 0) {
                assertTrue(loops.get()>=1)
                apply(true, false)
                verifyPause()
                resumeAndVerify()
                apply(true,true,visible=false)
                verifyPause()
                resumeAndVerify()
                apply(true,true,screen=false)
                verifyPause()
                resumeAndVerify()
                apply(false, true, hot=true)
                verifyPause()
                resumeAndVerify()
            }
            if (surfaceNumber==0 && Build.VERSION.SDK_INT >= 35) {
                repeat(2) {
                    apply(true,false)
                    verifyPause()
                    resumeAndVerify()
                }
                repeat(4) {
                    apply(true,true,screen=false)
                    verifyPause()
                    resumeAndVerify()
                }
                val start=SystemClock.elapsedRealtime()
                val initial=changes.get()
                val oldLoops=loops.get()
                repeat(40) { window ->
                    val previous=changes.get()
                    Thread.sleep(5100)
                    val delta=changes.get()-previous
                    Log.i("WPH_QA","motion-window=$window changes=$delta")
                    assertTrue("media stalled in window $window: $delta",delta>4)
                }
                Log.i("WPH_QA","soakMs="+(SystemClock.elapsedRealtime()-start)+
                    " loops="+(loops.get()-oldLoops)+" changedRGB="+(changes.get()-initial))
                assertTrue(loops.get()-oldLoops>=20)
            }
            if (surfaceNumber==1) {
                val gl=renderer!!
                for (effect in listOf("crossfade","zoom")) {
                    val swaps=CountDownLatch(1)
                    val before=changes.get()
                    onGL {
                        val b=android.graphics.Bitmap.createBitmap(120,200,android.graphics.Bitmap.Config.ARGB_8888)
                        b.eraseColor(if (effect=="zoom") 0xff809a80.toInt() else 0xff0033ff.toInt())
                        val still=GLVideoRenderer.StaticRenderSource(b)
                        gl.setTransitionType(effect)
                        gl.transitionTo(still)
                        gl.awaitFirstFrame(still,effect,5000L,{ swaps.countDown() },{failed.set(it)})
                    }
                    repeat(40) { onGL { gl.draw() };Thread.sleep(35) }
                    assertEquals(effect,0L,swaps.count)
                    assertTrue(changes.get()>before)
                    val check=CountDownLatch(1)
                    val floor=changes.get()
                    onGL {
                        val newVideo=GLVideoRenderer.VideoDecoderRenderSource(context,uri,
                            onDecodeFailure={ failed.set("decoder-switch") }) {
                            counts.incrementAndGet()
                            if (allowed.get()) gl.draw()
                        }
                        gl.transitionTo(newVideo)
                        gl.awaitFirstFrame(newVideo,"motion",10000L,{ check.countDown() },{failed.set(it)})
                    }
                    assertTrue("return from $effect",check.await(13,TimeUnit.SECONDS))
                    Thread.sleep(1800)
                    Log.i("WPH_QA","effect=$effect motionAgain="+(changes.get()-floor))
                    assertTrue(changes.get()-floor>=3)
                }
            }
            assertNull(failed.get())
        } finally {
            onGL { allowed.set(false); renderer?.release() }
            drawing.quitSafely()
            sink.quitSafely()
            sink.join(3000)
            reader.close()
            Log.i("WPH_QA", "closed out=$surfaceNumber durationMs="+(SystemClock.elapsedRealtime()-begin))
        }
    }
}
