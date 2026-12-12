package com.wallpaperhub.playback.engine

import android.content.Context
import androidx.room.withTransaction
import com.wallpaperhub.data.db.AppDatabase
import com.wallpaperhub.data.db.OrderPatch
import com.wallpaperhub.data.db.PlanRules
import com.wallpaperhub.data.db.MixSummary
import com.wallpaperhub.data.db.WallpaperEntity
import com.wallpaperhub.data.repo.PlaybackRepository
import com.wallpaperhub.data.repo.PlaybackRuntimePolicy
import com.wallpaperhub.wallpaper.VideoWallpaperSettings.Settings
import com.wallpaperhub.wallpaper.VideoWallpaperSettings.PlaybackMode as Mode
import com.wallpaperhub.playback.model.PlaybackMode as DomainPlaybackMode
import com.wallpaperhub.playback.telemetry.WallpaperDebugLog
import com.wallpaperhub.wallpaper.VideoWallpaperSettings
import com.wallpaperhub.wallpaper.VideoWallpaperStarter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The only writer of playlist membership/order.
 *
 * Every explicit regeneration anchors the effective runtime wallpaper at slot 0. Time direction,
 * shuffle and random are plan-generation concerns; WallpaperService only consumes the concrete plan.
 */
object PlaybackOrderCoordinator {
    private val mutationMutex = Mutex()

    data class Result(
        val mode: VideoWallpaperSettings.PlaybackMode,
        val currentUri: String?,
        val queueSize: Int,
        val firstUri: String?,
        val revision: Long,
        val queue: List<String> = emptyList(),
        val currentChanged: Boolean = false,
    )

    private class Env(context: Context) {
        val app = context.applicationContext
        val db = AppDatabase.getInstance(app)
        val dao = db.wallpaperDao()
        val repo = PlaybackRepository.getInstance(app)
        val mixes = db.mixes()
        var settings = VideoWallpaperSettings.read(app)
        var mirror: PlanRules? = null

        suspend fun loadRules() {
            val rule = mixes.rules()
            if (rule == null) {
                // First open after 13/14: preserve the existing user's choices, not defaults.
                mixes.putRules(settings.planRules())
                return
            }
            val mode = requireNotNull(Mode.fromValue(rule.mode))
            require(rule.weight in 1..10)
            if (settings.planRules() != rule) {
                settings = settings.copy(playbackMode = mode, randomEnabled = mode != Mode.SEQUENTIAL,
                    sequentialReversed = rule.reversed, favoriteShuffle = rule.weighted,
                    favoriteWeight = rule.weight)
                mirror = rule
            }
        }

        suspend fun storeRules(next: Settings) {
            val rule = next.planRules()
            mixes.putRules(rule)
            mirror = rule
        }
    }

    private fun Settings.planRules() = PlanRules(mode = playbackMode.value,
        reversed = sequentialReversed, weighted = favoriteShuffle, weight = favoriteWeight)

    /** One transaction owns rules, membership, projection, optional blocks and position.
     * The mirror is never visible before the transaction has actually succeeded. */
    private suspend fun <T> write(context: Context, block: suspend Env.() -> T): T =
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                val env = Env(context)
                val result = env.db.withTransaction {
                    env.loadRules()
                    env.block()
                }
                env.mirror?.let { VideoWallpaperSettings.mirrorPlan(env.app, it) }
                result
            }
        }

    private val Settings.multiplier get() =
        if (playbackMode == Mode.SHUFFLE && favoriteShuffle) favoriteWeight.coerceIn(1, 10) else 1

    private fun List<WallpaperEntity>.likes() = filter { it.isFavorite }.mapTo(HashSet()) { it.uri }
    private fun List<WallpaperEntity>.uris() = map { it.uri }

    private suspend fun Env.current(rows: List<WallpaperEntity>): String? {
        val session = repo.getSession()
        val effective = PlaybackRuntimePolicy.effectiveCursorUri(
            session.appliedUri, session.desiredUri, session.phase,
        )
        if (rows.any { it.uri == effective }) return effective
        val persisted = repo.getPlaylistState()?.currentUri
        return persisted?.takeIf { uri -> rows.any { it.uri == uri } } ?: rows.firstOrNull()?.uri
    }

    private fun fresh(rows: List<WallpaperEntity>, current: String?, settings: Settings): WeightedShuffle.Plan {
        if (rows.isEmpty()) return WeightedShuffle.Plan(emptyList(), -1)
        val members = rows.uris()
        val plan = if (settings.multiplier > 1) {
            WeightedShuffle.round(members, rows.likes(), settings.multiplier, current)
        } else {
            PlaybackPlanPolicy.materialize(
                members, current, when (settings.playbackMode) {
                    Mode.SEQUENTIAL -> DomainPlaybackMode.SEQUENTIAL
                    Mode.SHUFFLE -> DomainPlaybackMode.SHUFFLE
                    Mode.RANDOM -> DomainPlaybackMode.RANDOM
                }, reverseSequential = settings.sequentialReversed,
            )
        }
        return WeightedShuffle.Plan(plan, 0)
    }

    private suspend fun Env.updateFuture(
        rows: List<WallpaperEntity>, rules: Settings, previous: String?, fallback: String?,
    ): WeightedShuffle.Plan {
        val state = repo.getPlaylistState()
        if (rules.playbackMode == Mode.SHUFFLE && state != null &&
            (rules.multiplier > 1 || settings.multiplier > 1 || state.queue.size > state.queue.toSet().size)
        ) {
            val cursor = state.queue.slotOf(previous, state.currentIndex)
            if (cursor >= 0) {
                return WeightedShuffle.amend(state.queue, cursor, rows.uris(), rows.likes(), rules.multiplier)
            }
        }
        return fresh(rows, fallback, rules)
    }

    private suspend fun Env.publish(
        rows: List<WallpaperEntity>, plan: WeightedShuffle.Plan, rules: Settings = settings,
        changed: Boolean = false,
    ): Result {
        val byUri = rows.associateBy { it.uri }
        val projection = plan.slots.distinct()
        check(projection.size == byUri.size)
        val updates = projection.mapIndexedNotNull { i, uri ->
            val row = byUri.getValue(uri)
            if (!row.inPlaylist || row.playlistOrder != i + 1L) OrderPatch(row.id, true, i + 1L) else null
        }
        if (updates.isNotEmpty()) check(dao.setOrder(updates) == updates.size)
        val revision = repo.syncPlaylist(plan.slots, plan.current, plan.cursor)
        WallpaperDebugLog.i(
            "playback_order", "plan_committed", "mode" to rules.playbackMode,
            "weight" to rules.multiplier, "members" to rows.size, "slots" to plan.slots.size,
            "cursor" to plan.cursor, "revision" to revision,
        )
        return Result(rules.playbackMode, plan.current, plan.slots.size, plan.slots.firstOrNull(),
            revision, plan.slots, changed)
    }

    private suspend fun Env.snapshot(): Result {
        val state = repo.getPlaylistState()
        val queue = state?.queue ?: dao.playlistUriSnapshot()
        return Result(settings.playbackMode, state?.currentUri, queue.size, queue.firstOrNull(),
            state?.revision ?: 0, queue)
    }

    suspend fun switchMode(
        context: Context, mode: Mode, sequentialReversed: Boolean? = null,
    ): Result = write(context) {
        val rules = settings.copy(playbackMode = mode,
            sequentialReversed = sequentialReversed ?: settings.sequentialReversed)
        val rows = dao.canonicalPlaylistSnapshot()
        val result = publish(rows, fresh(rows, current(rows), rules), rules)
        storeRules(rules)
        result
    }

    suspend fun updateWeight(context: Context, enabled: Boolean, weight: Int) = write(context) {
        val rules = settings.copy(favoriteShuffle = enabled, favoriteWeight = weight.coerceIn(1, 10))
        if (rules.multiplier != settings.multiplier) {
            val rows = dao.canonicalPlaylistSnapshot()
            val anchor = current(rows)
            publish(rows, updateFuture(rows, rules, anchor, anchor), rules)
        }
        storeRules(rules)
    }

    suspend fun flipFavorites(context: Context, ids: List<String>) = write(context) {
        val affected = ids.toSet()
        ids.distinct().chunked(800).forEach { dao.flipFavoriteBatch(it) }
        if (settings.multiplier > 1) {
            val rows = dao.canonicalPlaylistSnapshot()
            if (rows.any { it.id in affected }) {
                val anchor = current(rows)
                publish(rows, updateFuture(rows, settings, anchor, anchor))
            }
        }
    }

    suspend fun addMembers(context: Context, entities: List<WallpaperEntity>): Result = write(context) {
        val existing = dao.canonicalPlaylistSnapshot()
        val expected = entities.associate { it.uri to it.id }
        val additions = dao.findByUris(expected.keys.toList()).filter {
            !it.inPlaylist && expected[it.uri] == it.id
        }
        if (additions.isEmpty()) return@write snapshot()
        val rows = (existing + additions).sortedWith(
            compareByDescending<WallpaperEntity> { it.addedAt }.thenByDescending { it.id },
        )
        val anchor = current(rows)
        publish(rows, updateFuture(rows, settings, anchor, anchor))
    }

    suspend fun removeMembers(context: Context, entities: List<WallpaperEntity>): Result = write(context) {
        removeSelection(entities)
    }

    internal suspend fun deleteSelection(context: Context, entities: List<WallpaperEntity>) = write(context) {
        val expected = entities.associate { it.uri to it.id }
        val session = repo.getSession()
        val live = setOfNotNull(session.appliedUri, session.desiredUri)
        val matched = dao.findByUris(expected.keys.toList()).filter {
            expected[it.uri] == it.id && it.uri !in live
        }
        if (matched.any { it.inPlaylist }) removeSelection(matched)
        check(dao.deleteByIds(matched.map { it.id }) == matched.size)
        matched
    }

    private suspend fun Env.removeSelection(entities: List<WallpaperEntity>): Result {
        val old = dao.canonicalPlaylistSnapshot()
        val expected = entities.associate { it.uri to it.id }
        val removed = old.filter { expected[it.uri] == it.id }.mapTo(HashSet()) { it.uri }
        val rows = old.filterNot { it.uri in removed }
        if (old.size == rows.size) return snapshot()
        val previous = current(old)
        val fallback = when {
            rows.isEmpty() -> null
            previous !in removed -> previous
            settings.playbackMode != Mode.SEQUENTIAL -> PlaybackPlanPolicy.randomSuccessor(rows.uris())
            settings.sequentialReversed -> rows.last().uri
            else -> rows.first().uri
        }
        val plan = updateFuture(rows, settings, previous, fallback)
        val patches = old.filter { it.uri in removed }.map { OrderPatch(it.id, false, 0) }
        check(dao.setOrder(patches) == patches.size)
        return publish(rows, plan, changed = previous in removed)
    }

    internal data class LocalMove(
        val id: String, val original: String, val copy: String,
        val width: Int? = null, val height: Int? = null, val duration: Long? = null,
    )

    /**
     * Copying is slow, so the owner stages bytes before this transaction. Re-check identity
     * and current/pending targets here. Retarget *all* positions in the already generated
     * plan without re-shuffling, changing the cursor or acknowledging a frame.
     */
    internal suspend fun relocate(context: Context, moves: List<LocalMove>): Int = write(context) {
        val session = repo.getSession()
        val pinned = setOfNotNull(session.appliedUri, session.desiredUri,
            VideoWallpaperStarter.loadVideoUri(app)?.toString(),
            VideoWallpaperSettings.loadCurrentWallpaperUri(app))
        val state = repo.getPlaylistState()
        val byId = dao.findByIds(moves.map { it.id }).associateBy { it.id }
        val updates = LinkedHashMap<String, String>()
        var count = 0
        for (move in moves) {
            val row = byId[move.id] ?: continue
            if (row.uri != move.original || move.original in pinned || move.original == move.copy) continue
            if (row.inPlaylist && (state == null ||
                    !PlaybackRuntimePolicy.canCommitRuntimePosition(session.commandId, session.phase))) continue
            if (dao.replaceSource(row.id, row.uri, move.copy, move.width, move.height, move.duration) == 1) {
                if (row.inPlaylist) updates[row.uri] = move.copy
                count++
            }
        }
        if (updates.isNotEmpty()) {
            checkNotNull(state)
            val translated = state.queue.map { updates[it] ?: it }
            check(translated.distinct() == dao.playlistUriSnapshot())
            val target = state.currentUri?.let { updates[it] ?: it }
            repo.syncPlaylist(translated, target, state.currentIndex, preserveIntent = true)
        }
        count
    }

    internal suspend fun previewMix(context: Context, mix: MixSummary): MixOffer = write(context) {
        val rows = MixLibrary(db).resolve(mix)
        MixPolicy.offer(mix, rows, settings.planRules(), repo.playlistRevision())
    }

    /** Resolve again *inside* the switch. A count or a remembered UI list is not authority. */
    internal suspend fun activateMix(context: Context, offer: MixOffer): Result = write(context) {
        val library = MixLibrary(db)
        val rows = library.resolve(offer.mix)
        if (rows.isEmpty() || MixPolicy.offer(offer.mix, rows, settings.planRules(),
                repo.playlistRevision()) != offer) throw MixChanged()
        val session = repo.getSession()
        if (!PlaybackRuntimePolicy.canCommitRuntimePosition(session.commandId, session.phase)) throw PlaybackBusy()
        val anchor = current(rows)
        val plan = fresh(rows, anchor, settings)
        check(plan.slots.size.toLong() == offer.positions)
        // Read the target first: if restoring "previous", swapping A/B is reversible too.
        val oldIds = dao.activeIds().toSet()
        if (oldIds.isNotEmpty() && oldIds != rows.mapTo(HashSet()) { it.id }) library.checkpoint()
        dao.clearMembership()
        // Only membership/order are patched. Clear stale local flags so even overlapping rows
        // with identical order are written back. Never synthesize an applied acknowledgement.
        publish(rows.map { it.copy(inPlaylist = false) }, plan, changed = anchor != session.appliedUri)
    }

    suspend fun clearMembers(context: Context): Result = write(context) {
        MixLibrary(db).checkpoint()
        dao.clearMembership()
        publish(emptyList(), WeightedShuffle.Plan(emptyList(), -1))
    }

    suspend fun reorderCanonical(
        context: Context, @Suppress("UNUSED_PARAMETER") ordered: List<WallpaperEntity>,
    ): Result = write(context) {
        val rows = dao.canonicalPlaylistSnapshot()
        publish(rows, fresh(rows, current(rows), settings))
    }

    suspend fun restartFrom(context: Context, selected: WallpaperEntity): Result = write(context) {
        val target = dao.findById(selected.id) ?: return@write snapshot()
        val rows = dao.canonicalPlaylistSnapshot().let { if (target.inPlaylist) it else it + target }
            .sortedWith(compareByDescending<WallpaperEntity> { it.addedAt }.thenByDescending { it.id })
        publish(rows, fresh(rows, target.uri, settings), changed = true)
    }

    /** SHUFFLE repeats a frozen round. RANDOM replaces its plan after a real last-frame commit.
     * A weight decrease can leave over-quota history; drop only that debt at the next cycle. */
    suspend fun onConfirmed(context: Context, revision: Long, index: Int, uri: String) = write(context) {
        val state = repo.getPlaylistState() ?: return@write
        if (state.revision != revision || state.currentIndex != index || state.currentUri != uri) return@write
        val session = repo.getSession()
        if (session.appliedUri != uri || session.desiredUri != uri ||
            session.phase != com.wallpaperhub.playback.model.PlaybackPhase.APPLIED) return@write
        val randomEnd = settings.playbackMode == Mode.RANDOM &&
            state.queue.size > 1 && index == state.queue.lastIndex
        if (!randomEnd && !(settings.playbackMode == Mode.SHUFFLE && index == 0)) return@write
        val rows = dao.canonicalPlaylistSnapshot()
        if (randomEnd || !WeightedShuffle.isExact(state.queue, rows.uris(), rows.likes(), settings.multiplier)) {
            publish(rows, fresh(rows, uri, settings))
        }
    }

    suspend fun reconcile(context: Context): Result = write(context) {
        val rows = dao.canonicalPlaylistSnapshot()
        val state = repo.getPlaylistState()
        val old = state?.queue ?: dao.playlistUriSnapshot()
        val anchor = current(rows)
        val members = rows.uris()
        val preserve = if (settings.playbackMode != Mode.SHUFFLE) {
            PlaybackStartupPlanPolicy.shouldPreserve(members, old, anchor)
        } else {
            val counts = old.groupingBy { it }.eachCount()
            val cursor = state?.currentIndex ?: -1
            val history = old.take((cursor+1).coerceAtLeast(0)).groupingBy { it }.eachCount()
            counts.size == rows.size && anchor in counts && rows.all {
                val target = if (it.isFavorite) settings.multiplier else 1
                counts[it.uri] == maxOf(target, history[it.uri] ?: 0)
            }
        }
        if (preserve && state != null && state.currentUri == anchor) return@write snapshot()
        val plan = if (preserve) WeightedShuffle.Plan(old, old.slotOf(anchor, state?.currentIndex ?: -1))
            else updateFuture(rows, settings, state?.currentUri ?: anchor, anchor)
        publish(rows, plan)
    }
}
