package com.wallpaperhub.playback.engine

import android.content.Context
import com.wallpaperhub.data.repo.PlaybackRepository
import com.wallpaperhub.playback.model.PlaybackPhase
import com.wallpaperhub.playback.telemetry.WallpaperDebugLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** A timer is not proof of a displayed frame. Only renderer confirmations can advance the
 * applied cursor. Recovery/retry is owned by the bound engine, never by a delayed DAO write. */
object PlaybackPlanRuntimeCoordinator {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            // Initialize import reconciliation on IO only after the UI or a live engine starts.
            com.wallpaperhub.data.repo.WallpaperRepository.getInstance(app)
            PlaybackRepository.getInstance(app).observeSession()
                .map { s ->
                    s.appliedUri?.takeIf { s.phase == PlaybackPhase.APPLIED && it == s.desiredUri }
                        ?.let { Triple(s.queueRevision, s.currentIndex, it) }
                }
                .distinctUntilChanged().filterNotNull()
                .collect { (rev, index, uri) ->
                    try {
                        PlaybackOrderCoordinator.onConfirmed(app, rev, index, uri)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        WallpaperDebugLog.e("playback_plan", "confirmation_reconcile_failed", failure)
                    }
                }
        }
    }
}
