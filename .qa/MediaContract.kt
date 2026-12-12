package com.wallpaperhub

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.wallpaperhub.analysis.*
import com.wallpaperhub.data.db.*
import com.wallpaperhub.data.model.WallpaperType
import com.wallpaperhub.data.repo.*
import com.wallpaperhub.playback.engine.PlaybackOrderCoordinator
import com.wallpaperhub.wallpaper.*
import com.wallpaperhub.ui.library.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import com.wallpaperhub.ui.designsystem.ThumbnailAssetStore
import org.junit.Assert.*
import org.junit.Test

/** Only run inside the disposable emulator created by the matching public workflow. */
class MediaContract {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val db by lazy { AppDatabase.getInstance(app) }
    private val dao by lazy { db.wallpaperDao() }
    private val repo by lazy { WallpaperRepository.getInstance(app) }
    private val playback by lazy { PlaybackRepository.getInstance(app) }
    private val coord=PlaybackOrderCoordinator

    private suspend fun checkSynthetic() {
        check(BuildConfig.DEBUG && Build.HARDWARE in setOf("goldfish","ranchu"))
        check(InstrumentationRegistry.getArguments().getString("synthetic")=="yes")
        check(dao.count()==40 && dao.allSnapshot().all { it.id.startsWith("fixture-") })
    }
    @Test fun mediaAndProtectedDeletion() = runBlocking {
        checkSynthetic()
        val photos=dao.allSnapshot()
        val before=photos.mapTo(hashSetOf()) { it.id }
        val video=dao.findById("fixture-1")!!
        val image=dao.findById("fixture-2")!!
        val uri=PrivateFileUriHelper.safeUri(app,image.uri)
        assertEquals("content",uri.scheme)
        val videoUri=PrivateFileUriHelper.safeUri(app,video.uri)
        val group=LibraryFilterState(groupTag="Test Group", favoriteOnly=true)
        assertEquals(2,photos.count { it.matches(group) })
        assertEquals(1,photos.count { it.matches(LibraryFilterState(query="SYNTHETIC")) })
        assertEquals(1,photos.count { it.matches(LibraryFilterState(media=LibraryMediaFilter.VIDEO)) })
        val baseline=playback.getPlaylistState()!!.queue
        val start=SystemClock.elapsedRealtime()
        val prepared=Round4ImportDeduplicator(app).preflight(repo,listOf(uri,videoUri))
        assertEquals(2,prepared.duplicateCount)
        assertTrue(prepared.acceptedUris.isEmpty())
        val empty=File(app.cacheDir,"blank.jpg").apply { createNewFile() }
        val rejected=repo.importFromUrisCopied(listOf(Uri.fromFile(empty),
            Uri.parse("content://not.installed.example.invalid/deleted.png")))
        assertEquals(0,rejected.total)
        assertEquals(2,rejected.skipped)
        val result=repo.copyBatch(listOf(uri,uri,videoUri),"New")
        assertEquals(1,result.addedImage)
        assertEquals(1,result.addedVideo)
        assertEquals(1,result.skipped)
        assertEquals(2,result.inserted.size)
        assertEquals(result.inserted.map { it.id }.toSet(),dao.allSnapshot().map { it.id }.toSet() - before)
        assertTrue(dao.allSnapshot().filter { it.id in before }.all { it.groupTag!="New" })
        val copies=dao.allSnapshot().filterNot { it.id in before }
        assertEquals(2,copies.size)
        assertTrue(copies.all { it.groupTag=="New" && !it.inPlaylist })
        assertEquals(baseline,playback.getPlaylistState()!!.queue)
        val duplicates=ExactDuplicateScanner(app,db.mediaAnalysisDao()).scan(dao.allSnapshot())
        assertEquals(2,duplicates.groups.size)
        val broken=File(app.cacheDir,"corrupt.png").apply { writeText("not pixels") }
        val invalid=image.copy(id="probe-corrupt", uri=Uri.fromFile(broken).toString())
        val stale=image.copy(id="probe-gone",uri="content://not.installed.example.invalid/deleted.png")
        dao.insertAll(listOf(invalid,stale))
        val signals=MediaSignalExtractor(app,db.mediaAnalysisDao())
        val review=signals.scan(listOf(image,video,invalid,stale),true)
        assertEquals(2,review.failed)
        assertTrue(review.rows.take(2).all { it.status=="READY" && it.visualHashSequence.isNotEmpty() })
        assertTrue(review.rows.takeLast(2).all { it.status=="FAILED" && it.visualHashSequence.isEmpty() && it.qualityScore==null })
        val visual=VisualDuplicateScanner(signals).scan(listOf(image,video)+copies+invalid+stale)
        assertEquals(2,visual.failed)
        assertTrue(visual.groups.none { it.wallpaperIds.contains(invalid.id) || it.wallpaperIds.contains(stale.id) })
        assertTrue(visual.reused>=2)
        assertEquals(2,dao.deleteByIds(listOf(invalid.id,stale.id)))
        assertEquals(0,repo.deleteMany(copies.map { it.copy(id="unmatched") }))
        assertEquals(2,repo.deleteMany(copies))
        assertEquals(40,dao.count())
        val settings = VideoWallpaperSettings.prefs(app)
        val batch = ImportBatch(app, repo)
        val seed = File(app.cacheDir,"unique.png")
        val pixels = android.graphics.Bitmap.createBitmap(120,240,android.graphics.Bitmap.Config.ARGB_8888)
        pixels.eraseColor(0xff017194.toInt())
        seed.outputStream().use { check(pixels.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
        pixels.recycle()
        check(settings.edit().putBoolean(ImportBatch.KEY_ADD_IMPORTS,false).commit())
        val one = batch.collect(listOf(Uri.fromFile(seed),Uri.fromFile(seed)),"  New  ")
        assertEquals(1,one.duplicates)
        assertEquals(1,one.result.inserted.size)
        assertEquals("New",one.group)
        assertEquals("New",dao.findById(one.result.inserted.single().id)!!.groupTag)
        assertEquals(0,one.queued)
        assertEquals(baseline,playback.getPlaylistState()!!.queue)
        val staleId=one.result.inserted.single().copy(id="wrong-epoch")
        coord.addMembers(app,listOf(staleId))
        coord.removeMembers(app,listOf(image.copy(id="wrong-epoch")))
        assertEquals(baseline,playback.getPlaylistState()!!.queue)
        check(settings.edit().putBoolean(ImportBatch.KEY_ADD_IMPORTS,true).commit())
        assertEquals(1,batch.enqueue(one.result.inserted))
        assertTrue(dao.findById(one.result.inserted.single().id)!!.inPlaylist)
        assertEquals(1,repo.deleteMany(one.result.inserted))
        assertEquals(40,dao.count())
        assertEquals(baseline.toSet(),playback.getPlaylistState()!!.queue.toSet())
        assertTrue(photos.all { dao.findById(it.id)?.groupTag == it.groupTag })
        Log.i("WPH_EXTRA","direct receipt: two identical sources, single grouped member; off/on, stale ID, original groups OK")
        val p=playback.getPlaylistState()!!
        playback.markRuntimeApplied(video.uri,0,expectedRevision=p.revision)
        assertEquals(0,repo.deleteMany(listOf(video)))
        assertTrue(File(Uri.parse(video.uri).path!!).length()>0L)
        assertTrue(File(Uri.parse(image.uri).path!!).length()>0L)
        assertEquals(0,File(app.getExternalFilesDir(null),"wallpapers").listFiles()!!.count { it.extension=="partial" })
        Log.i("WPH_EXTRA","provider: "+(SystemClock.elapsedRealtime()-start)+" ms; exact="+duplicates.groups.size+
            " visual="+visual.groups.size+" unreadable="+visual.failed+" reused="+visual.reused+" unchanged=40")
        Unit
    }
    @Test fun repeatedTilesAndSourceChange() = runBlocking {
        checkSynthetic()
        val store=ThumbnailAssetStore.get(app)
        val video=dao.findById("fixture-1")!!
        val start=SystemClock.elapsedRealtime()
        val all=List(12) { async(Dispatchers.Default) { checkNotNull(store.resolve(video)) } }.awaitAll()
        assertEquals(1,all.distinct().size)
        val tile=all.first()
        assertTrue(tile.name.matches(Regex("v5-[a-f0-9]{64}\\.webp")))
        assertTrue(android.graphics.BitmapFactory.decodeFile(tile.path).width>0)
        val elapsed=SystemClock.elapsedRealtime()-start
        val test=File(app.cacheDir,"changed-preview.png")
        val record=dao.findById("fixture-3")!!.copy(id="repeat/01",uri=Uri.fromFile(test).toString())
        fun writeSample(color:Int,width:Int) {
            val image=android.graphics.Bitmap.createBitmap(width,64,android.graphics.Bitmap.Config.ARGB_8888)
            image.eraseColor(color)
            test.outputStream().use { check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
            image.recycle()
        }
        writeSample(0xffff0000.toInt(),120)
        val first=checkNotNull(store.resolve(record))
        val time=test.lastModified()
        writeSample(0xff0000ff.toInt(),168)
        check(test.setLastModified(time+5000L))
        val second=checkNotNull(store.resolve(record))
        assertNotEquals(first,second)
        assertEquals(second,store.resolve(record.copy(isFavorite=true,name="renamed")))
        assertNotEquals(second,store.resolve(record.copy(id="repeat01")))
        val red=android.graphics.BitmapFactory.decodeFile(first.path).getPixel(1,1)
        val blue=android.graphics.BitmapFactory.decodeFile(second.path).getPixel(1,1)
        check(android.graphics.Color.red(red)>230 && android.graphics.Color.blue(blue)>230)
        assertTrue(tile.parentFile!!.listFiles()!!.none { it.extension=="tmp" })
        Log.i("WPH_EXTRA","thumbnail: 12 requests -> one file in "+elapsed+"ms; URI unchanged, red -> blue without cache collision")
        Unit
    }

    @Test fun relocateWithoutLosingPositions() = runBlocking {
        checkSynthetic()
        repo.migrateInternalToExternal()
        val dir = File(app.filesDir,"wallpapers").apply { mkdirs() }
        val original = File(dir,"selected.png")
        val source = dao.findById("fixture-2")!!
        val pinned = dao.findById("fixture-1")!!
        val raw = File(Uri.parse(source.uri).path!!)
        raw.copyTo(original)
        val trial = source.copy(id="fixture-internal",uri=Uri.fromFile(original).toString(),
            inPlaylist=false,playlistOrder=0L,groupTag="Travel",playlistBaseOrder=909L)
        check(dao.insert(trial) != -1L)
        coord.switchMode(app,VideoWallpaperSettings.PlaybackMode.SHUFFLE)
        coord.updateWeight(app,true,3)
        coord.addMembers(app,listOf(trial))
        val plan = playback.getPlaylistState()!!
        val cursor = plan.queue.lastIndexOf(pinned.uri)
        check(cursor>0)
        playback.markRuntimeApplied(pinned.uri,cursor,expectedRevision=plan.revision)
        val before = playback.getPlaylistState()!!
        val session = playback.getSession()
        assertEquals(3,before.queue.count { it == trial.uri })
        val oldRow = dao.findById(trial.id)!!
        assertEquals(0,coord.relocate(app,listOf(
            PlaybackOrderCoordinator.LocalMove(pinned.id,pinned.uri,"file:///not-used"),
            PlaybackOrderCoordinator.LocalMove(trial.id,"file:///stale","file:///not-used"))))
        assertEquals(before,playback.getPlaylistState())
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER late_abort BEFORE INSERT ON playlist_state BEGIN SELECT RAISE(ABORT,'fixture'); END")
        try {
            check(runCatching { repo.migrateInternalToExternal() }.isFailure)
            assertEquals(oldRow,dao.findById(trial.id))
            assertEquals(before,playback.getPlaylistState())
            assertEquals(0,repo.syncLocalImportDir().addedTotal)
        } finally { sql.execSQL("DROP TRIGGER late_abort") }
        repo.migrateInternalToExternal()
        val now = dao.findById(trial.id)!!
        assertNotEquals(oldRow.uri,now.uri)
        assertEquals(oldRow.copy(uri=now.uri),now)
        val after = playback.getPlaylistState()!!
        assertEquals(before.queue.map { if (it==trial.uri) now.uri else it },after.queue)
        assertEquals(cursor,after.currentIndex)
        assertTrue(after.revision>before.revision)
        assertEquals(session.appliedUri,playback.getSession().appliedUri)
        assertEquals(session.desiredUri,playback.getSession().desiredUri)
        assertArrayEquals(original.readBytes(),File(Uri.parse(now.uri).path!!).readBytes())
        assertEquals(0,repo.syncLocalImportDir().addedTotal)
        assertEquals(1,repo.deleteMany(listOf(now)))
        assertTrue(original.exists())
        assertTrue(original.delete()) // only this test's generated source
        assertEquals(40,dao.count())
        Log.i("WPH_EXTRA","retarget: rollback + preserved three occurrences, original bytes, crop/group/base, cursor="+cursor)
        Unit
    }

    @Test fun realPersistentCoordinator() = runBlocking {
        checkSynthetic()
        val count=10_000
        val samples=List(count) { i -> WallpaperEntity("many-$i","content://example.invalid/item/"+i+".jpg",
            WallpaperType.STATIC,"sample-$i.jpg",i.toLong(),isFavorite=i%2==0) }
        val marks=MediaReviewDecisionStore(app)
        val visual=MediaReviewDecisionStore.PairKind.VISUAL
        marks.dismissGroup(visual,samples)
        val fresh=MediaReviewDecisionStore(app)
        check(fresh.isGroupDismissed(visual,samples))
        check(fresh.isGroupDismissed(visual,samples.takeLast(2)))
        check(!fresh.isGroupDismissed(MediaReviewDecisionStore.PairKind.EXACT,samples))
        check(!fresh.isGroupDismissed(visual,samples+dao.findById("fixture-1")!!))
        Log.i("WPH_EXTRA","review clique: 10000 same, subset, kind and new entrant checked")
        val a=SystemClock.elapsedRealtime()
        dao.insertAll(samples)
        val all=dao.allSnapshot()
        assertEquals(all.map { it.uri }.toSet(),dao.allUris().toSet())
        val prefix=Uri.fromFile(File(app.getExternalFilesDir(null),"wallpapers")).toString()+"/"
        assertEquals(all.filter { it.uri.startsWith(prefix) }.map { it.id }.toSet(),dao.inDirectory(prefix).map { it.id }.toSet())
        assertEquals(40,dao.inDirectory(prefix).size)
        coord.clearMembers(app)
        coord.switchMode(app,VideoWallpaperSettings.PlaybackMode.SHUFFLE)
        coord.updateWeight(app,true,10)
        val b=SystemClock.elapsedRealtime()
        coord.addMembers(app,samples)
        val initial=playback.getPlaylistState()!!
        val c=SystemClock.elapsedRealtime()
        assertEquals(55_000,initial.queue.size)
        assertEquals(10_000,initial.queue.toSet().size)
        assertEquals(27,db.playbackDao().getBlocks().size)
        val point=initial.queue.lastIndexOf(samples[0].uri)
        playback.markRuntimeApplied(samples[0].uri, point,expectedRevision=initial.revision)
        assertEquals(point,playback.getPlaylistState()!!.currentIndex)
        val d=SystemClock.elapsedRealtime()
        coord.flipFavorites(app,listOf(samples[1].id))
        val changed=playback.getPlaylistState()!!
        assertEquals(55_009,changed.queue.size)
        assertEquals(initial.queue.take(point+1),changed.queue.take(point+1))
        val e=SystemClock.elapsedRealtime()
        val rt=Runtime.getRuntime()
        Log.i("WPH_EXTRA","persistent: count=$count blocks=27 initial=55000 amended=55009 "+
            " seedMs="+(b-a)+" addAndLoadMs="+(c-b)+" indexAndReceiptMs="+(d-c)+" amendMs="+(e-d)+
            " heapAfter="+(rt.totalMemory()-rt.freeMemory())+" heapMax="+rt.maxMemory())
        check(app.getSharedPreferences("test",0).edit().putInt("point",point).commit())
    }
    @Test fun afterRealPersistentProcessDeath() = runBlocking {
        check(BuildConfig.DEBUG && Build.HARDWARE in setOf("ranchu","goldfish"))
        check(InstrumentationRegistry.getArguments().getString("synthetic")=="yes")
        val a=SystemClock.elapsedRealtime()
        assertEquals(10_040,dao.count())
        val before=playback.getPlaylistState()!!
        assertEquals(55_009,before.queue.size)
        coord.reconcile(app)
        val result=playback.getPlaylistState()!!
        assertEquals(before,result)
        assertEquals(app.getSharedPreferences("test",0).getInt("point",-1),result.currentIndex)
        assertEquals(result.queue[(result.currentIndex+1)%result.queue.size],playback.getSession().nextPreviewUri)
        Log.i("WPH_EXTRA","persistent: restartMs="+(SystemClock.elapsedRealtime()-a)+" cursor="+result.currentIndex)
        Unit
    }
}