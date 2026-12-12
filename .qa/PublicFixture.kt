package com.wallpaperhub

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.model.WallpaperType
import com.wallpaperhub.playback.engine.PlaybackOrderCoordinator
import com.wallpaperhub.wallpaper.VideoWallpaperSettings
import com.wallpaperhub.wallpaper.VideoWallpaperStarter
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Only for an empty disposable emulator. Never operate on an existing user's library. */
class PublicFixture {
    @Test fun seedEmptyEmulatorOnly() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val dao = AppDatabase.getInstance(context).wallpaperDao()
        runBlocking {
            check(dao.count() == 0 && BuildConfig.DEBUG)
            val dir = File(context.getExternalFilesDir(null), "wallpapers").apply { mkdirs() }
            val items = (1..40).map { n ->
                val file = File(dir, if (n == 1) "test.mp4" else "sample$n.png")
                if (n == 1) {
                    inst.context.assets.open("sample.mp4").use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                } else {
                    val bmp = Bitmap.createBitmap(320, 480, Bitmap.Config.ARGB_8888)
                    val cv = Canvas(bmp)
                    cv.drawColor(android.graphics.Color.HSVToColor(floatArrayOf(n * 33f % 360f, .65f, .62f)))
                    val paint = Paint(1).apply { color = 0xFFE7EDE7.toInt(); textSize = 74f }
                    cv.drawCircle(130f, 130f, 24f+n, paint)
                    cv.drawText("#$n", 60f, 370f, paint)
                    file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    bmp.recycle()
                }
                WallpaperEntity(id = "fixture-$n", uri = Uri.fromFile(file).toString(),
                    type = if (n == 1) WallpaperType.VIDEO else WallpaperType.STATIC,
                    name = if (n == 2) "长标题 · Synthetic 超长测试名称 0123456789 混排文本" else file.name,
                    isFavorite = n <= 2, addedAt = 1700000000000L - n,
                    groupTag = "Test Group", width = 320, height = 480,
                    cropScale = if (n == 2) 1.25f else 1f, cropRevision = if (n == 2) 2 else 0)
            }
            dao.insertAll(items)
            PlaybackOrderCoordinator.addMembers(context, items.take(8))
            VideoWallpaperSettings.updateRotateInterval(context, 30)
            VideoWallpaperStarter.saveVideoUri(context, Uri.parse(items.first().uri))
            // Instrumentation death does not deliver an Activity's onStop. Flush our synthetic seed.
            check(VideoWallpaperSettings.prefs(context).edit().putBoolean("fixture-flushed", true).commit())
            assertEquals(30, VideoWallpaperSettings.read(context).rotateIntervalSeconds)
            assertEquals(items.first().uri, VideoWallpaperStarter.loadVideoUri(context).toString())
            assertEquals(8, dao.playlistSnapshot().size)
        }
    }
}