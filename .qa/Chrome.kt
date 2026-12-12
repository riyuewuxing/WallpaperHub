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
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Synthetic disposable AVD only. No wallpaper setters and no changes to global settings. */
class UiJourney {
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
    private fun withRoot(block:(UiJourney)->Unit) {
        // Compose scenes animate continuously. ActivityScenario.waitForIdleSync may never return.
        app.startActivity(Intent(app,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        note("launched")
        repeat(50) {
            if (ui.rootInActiveWindow?.packageName?.toString()==app.packageName && read().any { name(it)=="轮播" }) {
                note("root ready")
                block(this)
                onActivity { it.finish() }
                return
            }
            Thread.sleep(400)
        }
        error("No active library on this AVD")
    }
    private fun onActivity(fn: (MainActivity)->Unit) {
        inst.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().first()
            fn(activity)
        }
    }
    private fun read(): List<Node> {
        val result = mutableListOf<Node>()
        fun visit(n: Node?, depth: Int) {
            if (n==null || depth>50) return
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
        val controls = read()
        note(key+" "+image.width+"x"+image.height+" "+controls.map(::name).filter { it.isNotBlank() }.joinToString("|"))
        File(out,key+".png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        image.recycle()
    }
    private fun click(label: String, optional: Boolean=false): Boolean {
        repeat(if (optional) 2 else 7) {
            val match = ui.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)?.lastOrNull { name(it)==label } ?: read().lastOrNull { name(it)==label }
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

    @Test fun ownWindowChrome() {
        guard()
        val theme = ThemeRepository(app)
        try {
            withRoot {
                screen("01-base")
                if (click("导入壁纸")) { screen("02-import");leaveSheet() }
                if (click("筛选")) { screen("03-filter");leaveSheet() }
                if (click("轮播") && click("轮播设置")) {
                    screen("04-dark")
                    if (click("洗牌") && click("收藏优先（加权洗牌）")) screen("05-weight")
                    leaveSheet()
                }
                runBlocking {
                    for (role in listOf(ThemeColorRole.SURFACE, ThemeColorRole.SURFACE_HIGH, ThemeColorRole.NAVIGATION,
                            ThemeColorRole.BACKGROUND,ThemeColorRole.BACKGROUND_MID,ThemeColorRole.BACKGROUND_BOTTOM)) {
                        theme.updateColor(role,0xFFF1F3F5.toInt())
                    }
                }
                screen("06-light-rail",3500)
                if (click("轮播设置")) {
                    screen("07-light",3500)
                    if (click("省电模式下继续播放动态壁纸")) screen("08-optin")
                }
            }
        } finally { runBlocking { theme.reset() } }
        finish()
    }
}
