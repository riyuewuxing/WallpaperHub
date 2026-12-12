package com.wallpaperhub

import android.os.Build
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.model.WallpaperType
import com.wallpaperhub.data.repo.PlaybackRepository
import com.wallpaperhub.playback.engine.PlaybackOrderCoordinator
import com.wallpaperhub.wallpaper.VideoWallpaperSettings
import com.wallpaperhub.wallpaper.VideoWallpaperStarter
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Non-production fixture, explicitly opt in only on an isolated ephemeral emulator. */
class V2DeviceContract {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val room = AppDatabase.getInstance(context)
    private val dao = room.wallpaperDao()
    private val plans = PlaybackRepository.getInstance(context)
    private val coordinator = PlaybackOrderCoordinator

    private suspend fun guard() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish") && BuildConfig.DEBUG)
        check(InstrumentationRegistry.getArguments().getString("synthetic") == "yes")
        check(dao.count() == 40 && dao.allSnapshot().all { it.id.startsWith("fixture-") })
    }

    @Test fun inspectUpgrade() = runBlocking {
        guard()
        assertEquals(15, room.openHelper.readableDatabase.version)
        val members = dao.canonicalPlaylistSnapshot()
        assertEquals(8, members.size)
        assertEquals(2, members.count { it.isFavorite })
        assertEquals(1, members.count { it.type == WallpaperType.VIDEO })
        assertEquals("Test Group", members.first().groupTag)
        assertEquals(1.25f, members[1].cropScale, 0f)
        assertEquals(2L, members[1].cropRevision)
        assertTrue(dao.allSnapshot().all { File(Uri.parse(it.uri).path!!).length() > 0 })
        val cfg = VideoWallpaperSettings.read(context)
        assertEquals(30, cfg.rotateIntervalSeconds)
        assertFalse(cfg.allowPowerVideo)
        assertFalse(cfg.favoriteShuffle)
        assertEquals(3, cfg.favoriteWeight)
        assertEquals(VideoWallpaperSettings.PlaybackMode.SEQUENTIAL, cfg.playbackMode)
        assertEquals(members.first().uri, VideoWallpaperStarter.loadVideoUri(context).toString())
        assertEquals(members.map { it.uri }, plans.getPlaylistState()!!.queue)
        assertEquals(0, room.playbackDao().getBlocks().size)
    }

    @Test fun weightedMixedPlan() = runBlocking {
        guard()
        coordinator.switchMode(context, VideoWallpaperSettings.PlaybackMode.SHUFFLE)
        coordinator.updateWeight(context, true, 3)
        val state = plans.getPlaylistState()!!
        assertEquals(12, state.queue.size)
        val favorites = dao.playlistSnapshot().filter { it.isFavorite }.map { it.uri }.toSet()
        assertEquals(6, state.queue.count { it in favorites })
        assertEquals(8, state.queue.distinct().size)
        assertEquals(1, room.playbackDao().getBlocks().size)
        val target = state.queue.first()
        val index = state.queue.lastIndexOf(target)
        assertTrue(index > 0)
        // Simulate renderer callbacks only in this persistence test. This is not frame evidence.
        plans.markRuntimeApplied(target, index, expectedRevision = state.revision)
        assertEquals(index, plans.getPlaylistState()!!.currentIndex)
        assertEquals(state.queue[(index + 1) % state.queue.size], plans.getSession().nextPreviewUri)
        val original = dao.findById("fixture-2")!!
        coroutineScope {
            repeat(10) { launch(Dispatchers.IO) { coordinator.flipFavorites(context, listOf(original.id)) } }
        }
        assertTrue(dao.findById(original.id)!!.isFavorite)
        val current = plans.getPlaylistState()!!
        assertEquals(index, current.currentIndex)
        assertEquals(state.queue.take(index + 1), current.queue.take(index + 1))
        plans.markRuntimeApplied(state.queue.last(), 0, expectedRevision = state.revision - 1)
        assertEquals(index, plans.getPlaylistState()!!.currentIndex)
        val prefs = context.getSharedPreferences("fixture", 0)
        check(prefs.edit().putInt("idx", index).putLong("rev", current.revision)
            .putString("plan", current.queue.joinToString("\n")).commit())
        VideoWallpaperSettings.updatePowerVideo(context, true)
        delay(200)
    }

    @Test fun verifyInheritedWeightedPlan() = runBlocking {
        guard()
        assertEquals(15, room.openHelper.readableDatabase.version)
        coordinator.reconcile(context)
        val prefs = context.getSharedPreferences("fixture",0)
        val p = plans.getPlaylistState()!!
        assertEquals(prefs.getString("plan",""),p.queue.joinToString("\n"))
        assertEquals(prefs.getInt("idx",-1),p.currentIndex)
        assertEquals(prefs.getLong("rev",-1),p.revision)
        assertEquals(12,p.queue.size)
        assertEquals(8,p.queue.distinct().size)
        val flags = VideoWallpaperSettings.read(context)
        assertTrue(flags.favoriteShuffle && flags.allowPowerVideo)
        assertEquals(3,flags.favoriteWeight)
        val rules = room.mixes().rules()!!
        assertTrue(rules.weighted)
        assertEquals(3,rules.weight)
        assertEquals(VideoWallpaperSettings.PlaybackMode.SHUFFLE.value,rules.mode)
        assertEquals(1.25f,dao.findById("fixture-2")!!.cropScale,0f)
        assertEquals(40,dao.allSnapshot().count { it.groupTag=="Test Group" && File(Uri.parse(it.uri).path!!).length()>0 })
        android.util.Log.i("WPH_TRACE","inherited revision="+p.revision+" cursor="+p.currentIndex+" slots="+p.queue.size)
        Unit
    }

    @Test fun afterProcessRestart() = runBlocking {
        guard()
        val prefs = context.getSharedPreferences("fixture", 0)
        coordinator.reconcile(context)
        val state = plans.getPlaylistState()!!
        assertEquals(prefs.getInt("idx",-1), state.currentIndex)
        assertEquals(prefs.getLong("rev",-1), state.revision)
        assertEquals(prefs.getString("plan",""), state.queue.joinToString("\n"))
        val cfg = VideoWallpaperSettings.read(context)
        assertTrue(cfg.favoriteShuffle && cfg.allowPowerVideo)
        assertEquals(3, cfg.favoriteWeight)
        assertEquals(8, dao.playlistSnapshot().size)
        val extra = dao.findById("fixture-9")!!
        val member = dao.findById("fixture-1")!!
        coordinator.addMembers(context, listOf(extra))
        assertEquals(13, plans.getPlaylistState()!!.queue.size)
        coordinator.removeMembers(context, listOf(extra))
        assertEquals(12, plans.getPlaylistState()!!.queue.size)
        coordinator.removeMembers(context, listOf(member))
        assertFalse(member.uri in plans.getPlaylistState()!!.queue)
        coordinator.restartFrom(context, member)
        assertEquals(member.uri, plans.getPlaylistState()!!.queue.first())
        coordinator.updateWeight(context, true, 10)
        assertEquals(26, plans.getPlaylistState()!!.queue.size)
        coordinator.updateWeight(context, false, 10)
        assertEquals(8, plans.getPlaylistState()!!.queue.size)
        coordinator.switchMode(context, VideoWallpaperSettings.PlaybackMode.SEQUENTIAL, true)
        val reverse = plans.getPlaylistState()!!
        assertEquals(8, reverse.queue.size)
        assertEquals(dao.findById("fixture-8")!!.uri, reverse.queue[1])
        coordinator.switchMode(context, VideoWallpaperSettings.PlaybackMode.RANDOM)
        assertEquals(8, plans.getPlaylistState()!!.queue.toSet().size)
        coordinator.updateWeight(context, true, 3)
        coordinator.switchMode(context, VideoWallpaperSettings.PlaybackMode.SHUFFLE)
        assertEquals(12, plans.getPlaylistState()!!.queue.size)
    }
}