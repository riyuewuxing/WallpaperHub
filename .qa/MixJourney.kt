package com.wallpaperhub

import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.content.Intent
import android.view.KeyEvent
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.platform.app.InstrumentationRegistry
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.repo.PlaybackRepository
import com.wallpaperhub.playback.engine.PlaybackOrderCoordinator
import com.wallpaperhub.wallpaper.*
import com.wallpaperhub.ui.theme.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import com.wallpaperhub.playback.engine.*
import com.wallpaperhub.data.db.*
import com.wallpaperhub.data.model.WallpaperType
import androidx.room.withTransaction
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Synthetic disposable AVD only. No wallpaper setters and no changes to global settings. */
class MixJourney {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui = inst.uiAutomation
    private val out by lazy { File(app.externalMediaDirs.first(),"qa").apply { mkdirs() } }
    private val room by lazy { AppDatabase.getInstance(app) }
    private val dao by lazy { room.wallpaperDao() }
    private val plans by lazy { PlaybackRepository.getInstance(app) }
    private val coord = PlaybackOrderCoordinator
    private val errors = arrayListOf<String>()
    private fun note(line: String) {
        File(out,"controls.txt").appendText(line+"\n")
        Log.i("WPH_UI", line.take(350))
    }
    private fun guard() = runBlocking {
        check(BuildConfig.DEBUG && Build.HARDWARE in setOf("ranchu","goldfish"))
        check(InstrumentationRegistry.getArguments().getString("synthetic")=="yes")
        check(dao.count()==40 && dao.allSnapshot().all { it.id.startsWith("fixture-") })
    }
    private fun withRoot(block:(MixJourney)->Unit) {
        // Compose scenes animate continuously. ActivityScenario.waitForIdleSync may never return.
        app.startActivity(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        note("launched")
        repeat(50) {
            val window=ui.rootInActiveWindow
            if (it%10==9) note("window="+window?.packageName+" "+read(true).map(::name).take(7))
            if (window?.packageName?.toString()==app.packageName && (read().any { name(it)=="轮播" } ||
                    read(true).any { name(it)=="轮播" })) {
                note("root ready")
                block(this)
                onActivity { it.finish() }
                return
            }
            Thread.sleep(400)
        }
        screen("root-"+SystemClock.elapsedRealtime(),0)
        error("No active library on this AVD")
    }
    private fun onActivity(fn: (MainActivity)->Unit) {
        inst.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().first()
            fn(activity)
        }
    }
    private fun read(refresh: Boolean = false): List<Node> {
        val result = mutableListOf<Node>()
        fun visit(n: Node?, depth: Int) {
            if (n==null || depth>50) return
            // The API 36 accessibility cache retained "40" after the screenshot showed "3".
            if (refresh && !n.refresh()) return
            if (n.isVisibleToUser) result.add(n)
            for (i in 0 until n.childCount) visit(n.getChild(i),depth+1)
        }
        visit(ui.rootInActiveWindow, 0)
        return result
    }
    private fun name(n: Node) = (n.text ?: n.contentDescription ?: "").toString()
    private fun screen(key: String, delay: Long=2100L) {
        Thread.sleep(delay)
        val image = checkNotNull(ui.takeScreenshot())
        // Capture the current tree; refresh individual targets or recover the tree when stale.
        val controls = read()
        if (key == "42-small" || key == "43-scroll") {
            check(image.width == 1280 && image.height == 720)
            val rail = controls.filter { name(it) in setOf("增加","收藏优先（加权洗牌）","省电模式下继续播放动态壁纸") }
            check(rail.isNotEmpty())
            rail.forEach { n ->
                val b=Rect()
                n.getBoundsInScreen(b)
                note("compact-bounds "+name(n)+" "+b.toShortString())
                // Right edge of this specific unmodified AVD has a 48 dp three-button bar at 2x.
                check(b.right <= image.width-96)
            }
        }
        if (key == "16-home") check(controls.any { name(it).startsWith("桌面参考层") })
        if (key == "17-lock") check(controls.any { name(it).startsWith("锁屏参考层") })
        note(key+" "+image.width+"x"+image.height+" "+controls.map(::name).filter { it.isNotBlank() }.joinToString("|"))
        File(out,key+".png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        image.recycle()
    }
    private fun click(label: String, optional: Boolean=false): Boolean {
        repeat(if (optional) 2 else 7) { attempt ->
            val match = ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.lastOrNull {
                it.refresh() && it.isVisibleToUser && name(it)==label
            } ?: read(attempt % 3 == 2).lastOrNull { name(it)==label && it.refresh() && name(it)==label }
            var p = match
            while (p!=null && !p.isClickable) p = p.parent
            if (p!=null && p.isEnabled && p.performAction(Node.ACTION_CLICK)) {
                Thread.sleep(1500);return true
            }
            Thread.sleep(230)
        }
        note("MISS "+label)
        if (!optional) errors.add(label)
        return false
    }
    private fun back() {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("input keyevent BACK"))
            .use { it.readBytes() }
        Thread.sleep(2150)
    }
    private fun scroll() {
        read().firstOrNull { it.isScrollable }?.performAction(Node.ACTION_SCROLL_FORWARD)
        Thread.sleep(850)
    }
    private fun leaveSheet() {
        repeat(5) { n ->
            val nodes=read()
            if (nodes.any { name(it)=="设置" } && nodes.none { name(it)=="Drag handle" }) return
            val handle=nodes.firstOrNull { name(it)=="Drag handle" }
            if (n == 0 && handle != null && handle.performAction(Node.ACTION_DISMISS)) {
                note("modal dismiss via action")
                Thread.sleep(2350)
            } else back()
            if (n==2) note("dismiss retry: "+read().map(::name).joinToString("|").take(125))
        }
    }
    private fun testPage(label: String, tag: String, steps: ()->Unit = {}) {
        if (!read().any { name(it)==label }) scroll()
        if (!read().any { name(it)==label }) scroll()
        if (click(label)) { screen(tag); steps(); back();Thread.sleep(1300) }
    }
    private fun finish() { assertTrue("unavailable controls: "+errors,errors.isEmpty()) }
    private fun state(size:Int, liked:Boolean) = runBlocking {
        val p=plans.getPlaylistState()!!
        val item=dao.findById("fixture-1")!!
        note("occurrences "+p.queue.size+" cursor="+p.currentIndex+" heart="+item.isFavorite)
        if (p.queue.size!=size || item.isFavorite!=liked || p.currentIndex!=0) errors.add("plan:$size/$liked")
    }
    private fun enter(value: String) {
        val edit = read().firstOrNull { it.isEditable && it.refresh() } ?: read(true).first { it.isEditable }
        val args = android.os.Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        check(edit.performAction(Node.ACTION_SET_TEXT, args))
        Thread.sleep(1300)
    }
    private fun awaitLabel(label: String) {
        repeat(8) { attempt ->
            if (ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.any {
                it.refresh() && it.isVisibleToUser && name(it)==label
            } == true) return
            if (read(attempt % 3 == 1).any { name(it)==label && it.refresh() && name(it)==label }) return
            Thread.sleep(480)
        }
        note("waiting for "+label+": "+read(true).map(::name).joinToString("|"))
        screen("wait-failed-"+SystemClock.elapsedRealtime())
        error("not shown: "+label)
    }
    private fun need(label: String) {
        if (!click(label)) {
            screen("missing-"+errors.size)
            error("required: "+label)
        }
    }

    @Test fun libraryToMix() {
        guard()
        runBlocking {
            coord.switchMode(app, VideoWallpaperSettings.PlaybackMode.SHUFFLE)
            coord.updateWeight(app,true,3)
            val p = plans.getPlaylistState()!!
            check(p.queue.size == 12)
            plans.markRuntimeApplied(p.queue.first(),0,expectedRevision=p.revision)
            dao.assignGroup(listOf("fixture-1","fixture-9","fixture-10"),"Evening")
        }
        val mixes = MixLibrary(app)
        withRoot {
            screen("01-library",3000)
            need("导入壁纸");screen("02-import")
            need("新素材加入轮播")
            check(!VideoWallpaperSettings.prefs(app).getBoolean("add_imports_to_carousel",true))
            screen("03-private-import");leaveSheet()
            need("筛选");screen("04-groups");need("Evening")
            screen("05-preview")
            if (!read(true).any { name(it)=="查看 3 项" }) scroll()
            awaitLabel("查看 3 项")
            need("查看 3 项")
            screen("06-three")
            if (!read().any { name(it)=="存为片单" }) scroll()
            need("存为片单");enter("Night")
            screen("07-name");need("保存片单")
            runBlocking {
                val m = mixes.items.first().single()
                check(m.name=="Night" && m.total==3)
                check(plans.getPlaylistState()!!.queue.size==12)
                check(room.mixes().ids(m.id).toSet()==setOf("fixture-1","fixture-9","fixture-10"))
            }
            need("轮播");screen("08-flow");need("片单")
            screen("09-shelf");need("查看");screen("10-check")
            need("取消")
            runBlocking { check(plans.getPlaylistState()!!.queue.size==12) }
            awaitLabel("查看");need("查看");need("替换轮播")
            screen("11-playing")
            state(5,true)
            need("片单");screen("12-undo")
            need("找回");screen("13-restore");need("替换轮播")
            screen("14-back")
            state(12,true)
            need("片单");need("保存当前轮播");enter("Full");need("保存片单")
            screen("15-both")
            runBlocking {
                val list=mixes.items.first()
                check(list.size==3 && list.single { it.name=="Full" }.total==8)
                check(list.single { it.id=="previous" }.total==3)
            }
            need("移除片单：Full");screen("16-forget");need("移除片单");screen("17-one")
            runBlocking { check(mixes.items.first().size==2 && dao.count()==40) }
            leaveSheet()
        }
        finish()
    }

    @Test fun browseOnly() {
        guard()
        val before = runBlocking { plans.getPlaylistState()!! }
        check(before.queue.size==12)
        withRoot {
            need("轮播")
            repeat(4) { if (read().none { name(it)=="查找位置" }) scroll() }
            screen("18-slots")
            need("查找位置");screen("19-search")
            need("仅收藏")
            awaitLabel("共 6 个位置")
            need("仅视频")
            awaitLabel("共 3 个位置")
            screen("20-filter")
            need("仅收藏");need("仅视频")
            enter("Evening")
            awaitLabel("共 3 个位置")
            need("清除")
            enter("#11")
            screen("21-single")
            awaitLabel("共 1 个位置")
            need(name(read(true).first { name(it).startsWith("第 11 个位置") }))
            repeat(3) { if (read().none { name(it)=="11 / 12" }) scroll() }
            screen("22-position")
            awaitLabel("11 / 12")
        }
        check(runBlocking { plans.getPlaylistState() } == before)
        note("browse: filters, group, exact slot, position 11, playback unchanged")
        finish()
    }

    @Test fun copyAvailability() {
        guard()
        val dir = File(app.getExternalFilesDir(null),"wallpapers")
        val f = File(dir,"restored-only-for-avd.png")
        check(!f.exists())
        val source = runBlocking { dao.findById("fixture-3")!! }
        val entry = source.copy(id="fixture-check-only",uri=android.net.Uri.fromFile(f).toString(),
            name="Missing AVD sample",isFavorite=true,inPlaylist=false,playlistOrder=0L)
        val p = runBlocking { plans.getPlaylistState()!! }
        check(runBlocking { dao.insert(entry) } != -1L)
        try {
            withRoot {
                need("设置")
                repeat(4) { if (read(true).none { name(it)=="存储与缓存" }) scroll() }
                need("存储与缓存");screen("23-storage")
                need("检查副本可读性")
                awaitLabel("可读 40 · 待核对 1")
                awaitLabel("未找到文件 · 收藏")
                val warning = read(true).first { name(it)=="未找到文件 · 收藏" }
                val bounds = Rect().also { warning.getBoundsInScreen(it) }
                val viewport = checkNotNull(ui.takeScreenshot())
                note("issue visibility "+bounds.toShortString()+" in "+viewport.height)
                check(!bounds.isEmpty && bounds.top>0 && bounds.bottom<viewport.height-100)
                viewport.recycle()
                screen("24-unavailable")
                check(runBlocking { dao.findById(entry.id) } == entry)
                File(android.net.Uri.parse(source.uri).path!!).copyTo(f)
                need("重新检查")
                awaitLabel("可读 41 · 待核对 0")
                screen("25-returned")
                need("完成")
            }
            check(runBlocking { dao.findById(entry.id) } == entry)
            check(runBlocking { plans.getPlaylistState() } == p)
            note("copy check: retained missing heart; read-only recheck after synthetic return; playlist unchanged")
        } finally {
            runBlocking { dao.deleteById(entry.id) }
            if (f.isFile) check(f.delete())
        }
        guard()
        finish()
    }

    @Test fun crashRecoveryAndCoverage() = runBlocking {
        guard()
        val lib=MixLibrary(app)
        val saved=lib.items.first().single { it.name=="Night" }
        val cfg=VideoWallpaperSettings.prefs(app)
        check(!cfg.getBoolean("add_imports_to_carousel",true))
        val before=plans.getPlaylistState()!!
        check(before.queue.size==12)
        // Mimic a process killed after committing the DB, but before mirroring rules.
        check(cfg.edit().putString("playback_mode","random").putInt("favorite_weight",10).commit())
        coord.reconcile(app)
        check(VideoWallpaperSettings.read(app).playbackMode==VideoWallpaperSettings.PlaybackMode.SHUFFLE)
        check(VideoWallpaperSettings.read(app).favoriteWeight==3)
        check(plans.getPlaylistState()!! == before)
        val stale=coord.previewMix(app,saved)
        // Change the favorite split after preview. Restoring stale data must not change the queue.
        coord.flipFavorites(app,listOf("fixture-9"))
        check(runCatching { coord.activateMix(app,stale) }.exceptionOrNull() is MixChanged)
        check(plans.getPlaylistState()!! == before)
        coord.flipFavorites(app,listOf("fixture-9"))
        val removed=dao.findById("fixture-10")!!
        dao.deleteById(removed.id)
        check(dao.insert(removed.copy(id="fixture-100"))!=-1L)
        val next=coord.previewMix(app,saved)
        check(next.media==2 && next.missing==1 && next.positions==4L)
        val oldRevision=before.revision
        coord.activateMix(app,next)
        check(dao.activeIds().toSet()==setOf("fixture-1","fixture-9"))
        val active=plans.getPlaylistState()!!
        check(active.queue.size==4 && removed.uri !in active.queue)
        plans.markRuntimeApplied(removed.uri,0,expectedRevision=oldRevision)
        check(plans.getPlaylistState()!! == active)
        val last=lib.items.first().single { it.id=="previous" }
        coord.clearMembers(app)
        check(plans.getPlaylistState()!!.queue.isEmpty())
        check(runCatching { lib.forget(last) }.exceptionOrNull() is MixChanged)
        val undo=lib.items.first().single { it.id=="previous" }
        check(undo.total==2)
        coord.activateMix(app,coord.previewMix(app,undo))
        check(plans.getPlaylistState()!!.queue.size==4)
        check(dao.findById("fixture-2")!!.cropScale==1.25f)
        check(dao.count()==40)
        note("restore: migrated rules; stale offer; URI reuse; late callback; stale delete; clear/recover; crop and media OK")
    }

    @Test fun rollbackOnWriteFailure() = runBlocking {
        guard()
        val lib=MixLibrary(app)
        val original=lib.items.first()
        val state=plans.getPlaylistState()!!
        val pref=VideoWallpaperSettings.read(app)
        val meta=room.mixes().rules()!!
        val sql=room.openHelper.writableDatabase
        // Test-only triggers simulate a late SQL abort without modifying external storage.
        sql.execSQL("CREATE TRIGGER stop_rule BEFORE INSERT ON plan_rules BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            check(runCatching { coord.switchMode(app,VideoWallpaperSettings.PlaybackMode.SEQUENTIAL) }.isFailure)
            check(room.mixes().rules()==meta && VideoWallpaperSettings.read(app)==pref)
            check(plans.getPlaylistState()==state)
        } finally { sql.execSQL("DROP TRIGGER stop_rule") }
        sql.execSQL("CREATE TRIGGER stop_mix BEFORE INSERT ON mix_members BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            check(runCatching { coord.clearMembers(app) }.isFailure)
            check(lib.items.first()==original && plans.getPlaylistState()==state)
            check(dao.activeIds().size==2)
        } finally { sql.execSQL("DROP TRIGGER stop_mix") }
        note("rollback: rule write and backup write failures retained all previous state")
    }

    @Test fun seekAndLargeMix() = runBlocking {
        guard()
        val samples=List(10000) { n ->
            WallpaperEntity("seek-$n","content://example.invalid/seek/"+"s".repeat(90)+n,
                WallpaperType.STATIC,"sample-$n",if (n<4097) 2L else (n/37).toLong(),
                isFavorite=(n%2==1))
        }
        dao.insertAll(samples)
        val lib=MixLibrary(app)
        lib.save("Large",samples,false)
        val mix=lib.items.first().single { it.name=="Large" }
        coord.updateWeight(app,true,10)
        val offer=coord.previewMix(app,mix)
        check(offer.media==10000 && offer.positions==55000L)
        val started=SystemClock.elapsedRealtime()
        coord.activateMix(app,offer)
        note("activated 10k/55k in "+(SystemClock.elapsedRealtime()-started)+"ms")
        check(plans.getPlaylistState()!!.queue.size==55000)
        check(dao.activeIds().size==10000)
        val db=room.openHelper.readableDatabase
        val sqls=listOf(
            "SELECT * FROM wallpapers WHERE addedAt=2 AND id<'seek-2' ORDER BY addedAt DESC,id DESC LIMIT 256",
            "SELECT * FROM wallpapers WHERE inPlaylist=1 AND addedAt<260 ORDER BY addedAt DESC,id DESC LIMIT 256",
            "SELECT * FROM wallpapers WHERE inPlaylist=1 AND playlistOrder>4000 ORDER BY playlistOrder,id LIMIT 256")
        sqls.forEach { q->
            val detail=db.query("EXPLAIN QUERY PLAN "+q).use { cursor->
                buildList { while(cursor.moveToNext()) add(cursor.getString(3)) }.joinToString()
            }
            note("explain: "+detail)
            check("SEARCH" in detail && "TEMP B-TREE" !in detail)
        }
        suspend fun reference() = room.withTransaction {
            WallpaperPageReader.readAll<WallpaperEntity> { n,k->dao.canonicalPage(n,k) }
        }
        val expected=reference()
        check(expected==dao.canonicalPlaylistSnapshot())
        check(dao.allSnapshot()==room.withTransaction {
            WallpaperPageReader.readAll<WallpaperEntity> { n,k->dao.allPage(n,k) }
        })
        val playlist=dao.playlistSnapshot()
        check(playlist==room.withTransaction {
            WallpaperPageReader.readAll<WallpaperEntity> { n,k->dao.playlistPage(n,k) }
        })
        check(playlist.map { it.uri }==dao.playlistUriSnapshot())
        repeat(4) { trial ->
            for (seek in if (trial%2==0) listOf(true,false) else listOf(false,true)) {
                val begin=SystemClock.elapsedRealtimeNanos()
                val result=if (seek) dao.canonicalPlaylistSnapshot() else reference()
                val time=SystemClock.elapsedRealtimeNanos()-begin
                check(result==expected)
                note("snapshot: trial=$trial seek=$seek us="+time/1000)
            }
        }
        check(db.query("PRAGMA foreign_key_check").use { !it.moveToFirst() })
        note("end: 10k membership, 55k positions, 4097 equal timestamps, 3 orderings, stable URI projection")
    }
}
