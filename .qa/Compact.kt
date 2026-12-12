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
    @Test fun liveControls() {
        guard()
        runBlocking {
            val member=dao.findById("fixture-1")!!
            coord.switchMode(app, VideoWallpaperSettings.PlaybackMode.SEQUENTIAL)
            coord.updateWeight(app,false,3)
            VideoWallpaperSettings.updatePowerVideo(app,false)
            coord.restartFrom(app, member)
            // Static, clearly marked injected renderer receipt for this UI trace only.
            plans.markRuntimeApplied(member.uri,0,expectedRevision=plans.getPlaylistState()!!.revision)
        }
        withRoot {
            screen("01-injected-receipt",3600)
            if (click("轮播")) {
                screen("02-flow")
                if (click("轮播设置")) {
                    screen("03-controls")
                    if (click("洗牌")) {
                        screen("04-shuffle")
                        if (click("收藏优先（加权洗牌）")) {
                            screen("05-three")
                            state(12,true)
                            if (click("增加")) {
                                screen("06-four")
                                state(14,true)
                            }
                            if (click("减少")) state(12,true)
                        }
                        if (click("省电模式下继续播放动态壁纸")) screen("07-opt")
                        scroll();screen("08-bottom")
                        if (click("清空轮播队列",true)) { screen("09-clear");click("取消"); Thread.sleep(1400); back() }
                    }
                    leaveSheet()
                }
                screen("10-back",2900)
                if (click("取消收藏当前壁纸")) {
                    screen("11-unlike",3800)
                    state(10,false)
                }
                if (click("收藏当前壁纸")) {
                    screen("12-like",3800)
                    state(12,true)
                }
                if (click("查看与编辑当前壁纸")) {
                    screen("13-video",4600)
                    if (click("编辑并应用")) {
                        screen("14-crop")
                        if (click("适应")) screen("15-fit")
                        click("填充");click("重置构图"); if (click("桌面参考")) screen("16-home"); if (click("锁屏参考")) screen("17-lock"); back()
                    }
                    back()
                }
            }
        }
        val cfg=VideoWallpaperSettings.read(app)
        assertTrue(cfg.favoriteShuffle && cfg.allowPowerVideo && cfg.favoriteWeight==3)
        finish()
    }
    @Test fun pages() {
        guard()
        withRoot {
            screen("20-library",3000)
            for ((label,key) in listOf("筛选" to "filter","浏览选项" to "browse","导入壁纸" to "import")) {
                if (click(label)) { screen("21-$key");leaveSheet() }
            }
            if (click("搜索")) { screen("22-search"); click("退出搜索");Thread.sleep(800) }
            if (click("设置")) {
                screen("23-preferences")
                testPage("主题与场景","24-theme") { scroll();screen("24-scene") }
                testPage("转场效果","25-effects") { click("Zoom");screen("25-zoom");click("Crossfade") }
                testPage("分组管理","26-groups")
                testPage("智能清理","27-clean") {
                    if (click("扫描完全重复内容")) screen("27-exact",3200)
                    if (click("相似内容")) {
                        if (click("扫描相似内容",true)) Thread.sleep(3700)
                        screen("28-similar")
                    }
                    if (click("画质检查")) {
                        if (click("开始画质检查",true)) Thread.sleep(2600)
                        screen("29-quality")
                    }
                }
                testPage("存储与缓存","30-cache") { click("刷新统计") }
                testPage("高级诊断","31-diag")
                testPage("UI Showroom","32-showroom") { scroll();screen("32-showroom-more") }
            }
        }
        finish()
    }
    @Test fun configurations() {
        guard()
        val theme = ThemeRepository(app)
        try {
            withRoot { scenario ->
                screen("40-portrait",2700)
                scenario.onActivity { it.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                screen("41-landscape",3800)
                if (click("轮播") && click("轮播设置")) { screen("42-small");scroll();screen("43-scroll");leaveSheet() }
                scenario.onActivity { it.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                screen("44-return-portrait",3300)
                runBlocking {
                    for (role in listOf(ThemeColorRole.SURFACE, ThemeColorRole.SURFACE_HIGH, ThemeColorRole.NAVIGATION,
                            ThemeColorRole.BACKGROUND,ThemeColorRole.BACKGROUND_MID,ThemeColorRole.BACKGROUND_BOTTOM)) {
                        theme.updateColor(role,0xFFF1F3F5.toInt())
                    }
                }
                screen("45-light-custom",2300)
                if (click("设置")) screen("46-light-settings")
                if (click("轮播") && click("轮播设置")) { screen("47-light-controls");leaveSheet() }
            }
        } finally { runBlocking { theme.reset() } }
        finish()
    }
}