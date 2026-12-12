package com.wallpaperhub.playback.engine

import android.content.Context
import androidx.room.withTransaction
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.db.MixEntity
import com.wallpaperhub.data.db.MixMember
import com.wallpaperhub.data.db.MixSummary
import com.wallpaperhub.data.db.PlanRules
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.model.WallpaperType
import com.wallpaperhub.data.repo.PlaybackQueueStoragePolicy
import com.wallpaperhub.wallpaper.VideoWallpaperSettings.PlaybackMode
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Immutable selection from the user's library. Only a new, explicitly confirmed round consumes it. */
internal data class MixOffer(
    val mix: MixSummary,
    val media: Int,
    val videos: Int,
    val favorites: Int,
    val positions: Long,
    val favoritePositions: Long,
    val rules: PlanRules,
    val sourceRevision: Long,
    val membersDigest: String,
    val covers: List<WallpaperEntity>,
) {
    val missing get() = mix.total - media
}

internal class MixChanged : IllegalStateException()
internal class NameTaken : IllegalArgumentException()
internal class PlaybackBusy : IllegalStateException()

internal object MixPolicy {
    const val PREVIOUS_ID = "previous"
    const val PREVIOUS_NAME = "切换前的片单"

    fun label(value: String): String {
        val name = value.trim()
        require(name.isNotEmpty() && name.codePointCount(0, name.length) <= 48 &&
            name.none { it.isISOControl() } && name != PREVIOUS_NAME)
        return name
    }

    fun offer(
        mix: MixSummary, rows: List<WallpaperEntity>, rules: PlanRules, sourceRevision: Long,
    ): MixOffer {
        val favorites = rows.count { it.isFavorite }
        val weight = if (rules.mode == PlaybackMode.SHUFFLE.value && rules.weighted)
            rules.weight.coerceIn(1, 10) else 1
        // Includes identity, backing source and heart state. Swapping two hearts with the same
        // count or replacing one source between preview and confirmation invalidates the offer.
        val digest = PlaybackQueueStoragePolicy.fingerprint(rows.flatMap {
            listOf(it.id, it.uri, if (it.isFavorite) "1" else "0")
        })
        return MixOffer(mix, rows.size, rows.count { it.type == WallpaperType.VIDEO }, favorites,
            rows.size + favorites.toLong() * (weight - 1), favorites.toLong() * weight,
            rules, sourceRevision, digest, rows.take(4))
    }
}

internal class MixLibrary(private val db: AppDatabase) {
    constructor(context: Context) : this(AppDatabase.getInstance(context.applicationContext))

    private val dao = db.mixes()
    private val media = db.wallpaperDao()
    val items = dao.observe()

    suspend fun save(title: String, selection: List<WallpaperEntity>, fromQueue: Boolean) =
        withContext(Dispatchers.IO) {
            val name = MixPolicy.label(title)
            val selected = selection.associateBy { it.id }
            if (selected.isEmpty()) throw MixChanged()
            db.withTransaction {
                if (dao.hasName(name)) throw NameTaken()
                val current = media.findByIds(selected.keys.toList())
                if (current.size != selected.size || current.any { it.uri != selected.getValue(it.id).uri } ||
                    (fromQueue && media.activeIds().toSet() != selected.keys)) throw MixChanged()
                insert(UUID.randomUUID().toString(), name, selected.keys)
            }
        }

    suspend fun forget(mix: MixSummary) = db.withTransaction {
        if (dao.forget(mix.id, mix.token) != 1) throw MixChanged()
    }

    /** Called in the coordinator's transaction. Never discard a named selection, even on full disk. */
    suspend fun checkpoint() {
        val ids = media.activeIds()
        if (ids.isEmpty()) return
        val id = MixPolicy.PREVIOUS_ID
        dao.find(id)?.let { check(dao.forget(id, it.token) == 1) }
        insert(id, MixPolicy.PREVIOUS_NAME, ids)
    }

    private suspend fun insert(id: String, name: String, ids: Collection<String>) {
        val token = UUID.randomUUID().toString()
        dao.insert(MixEntity(id, name, System.currentTimeMillis(), token))
        ids.chunked(512).forEach { page -> dao.insertMembers(page.map { MixMember(id, it) }) }
    }

    /** Stable IDs follow a legitimate source migration but not a delete/re-import. */
    suspend fun resolve(mix: MixSummary): List<WallpaperEntity> {
        if (dao.find(mix.id)?.token != mix.token) throw MixChanged()
        val ids = dao.ids(mix.id)
        if (ids.size != mix.total) throw MixChanged()
        return media.findByIds(ids).sortedWith(
            compareByDescending<WallpaperEntity> { it.addedAt }.thenByDescending { it.id })
    }
}
