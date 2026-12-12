package com.wallpaperhub.data.repo

import android.content.Context
import android.net.Uri
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.playback.engine.PlaybackOrderCoordinator
import com.wallpaperhub.wallpaper.VideoWallpaperSettings

/**
 * One import path for picker, albums, folder and grouping. Call within repository.importMutex.
 * Never derive membership, group or deletion rights from the difference of two whole catalogs.
 * File copies are conserved if the subsequent plan update fails or the process stops.
 */
internal class ImportBatch(context: Context, private val repo: WallpaperRepository) {
    private val app = context.applicationContext
    private val dedup = Round4ImportDeduplicator(app)

    data class Receipt(
        val result: WallpaperRepository.ImportResult,
        val duplicates: Int,
        val group: String?,
        val queued: Int,
    )

    suspend fun collect(uris: List<Uri>, target: String?): Receipt {
        val group = (target ?: Round4ImportGroupPreference.read(app))
            ?.trim()?.takeIf { it.isNotBlank() }?.take(48)
        val preflight = dedup.preflight(repo, uris)
        val raw = repo.copyBatch(preflight.acceptedUris, group)
        check(raw.total == raw.inserted.size)
        if (preflight.duplicateCount > 0) dedup.resolveBatchTargets(preflight, raw.inserted)
        return Receipt(raw.copy(skipped = raw.skipped + preflight.duplicateCount),
            preflight.duplicateCount, group?.takeIf { raw.total > 0 }, enqueue(raw.inserted))
    }

    suspend fun enqueue(fresh: List<WallpaperEntity>): Int {
        if (fresh.isEmpty() || !VideoWallpaperSettings.prefs(app).getBoolean(KEY_ADD_IMPORTS, true)) return 0
        val plan = PlaybackOrderCoordinator.addMembers(app, fresh)
        val members = plan.queue.toHashSet()
        return fresh.count { it.uri in members }
    }

    companion object { const val KEY_ADD_IMPORTS = "add_imports_to_carousel" }
}
