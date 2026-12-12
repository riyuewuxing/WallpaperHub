package com.wallpaperhub.ui.theme

/** Input is the time between delivered Compose frame callbacks, *not* the selected scene FPS.
 * Works without reading the render device or assuming that it is a 60 Hz panel. */
internal class ScenePacing {
    private var pressure = 0
    private var stable = 0
    var constrained = false
        private set

    fun observe(nanos: Long): Boolean {
        if (nanos <= 0 || nanos > 1_000_000_000L) return constrained
        if (nanos >= 50_000_000L) {
            pressure = (pressure + 2).coerceAtMost(8)
            stable = 0
        } else if (nanos < 28_000_000L) {
            pressure = (pressure - 1).coerceAtLeast(0)
            stable++
        } else {
            stable = 0
        }
        if (pressure >= 6) constrained = true
        if (stable >= 90) constrained = false
        return constrained
    }
}

internal data class SceneBudget(val fps: Int, val reduceLayer: Boolean, val allowSensors: Boolean) {
    companion object {
        fun resolve(
            enabled: Boolean, requested: Int, performance: Int, interacting: Boolean, constrained: Boolean,
        ): SceneBudget {
            if (!enabled || performance <= 0) return SceneBudget(0, false, false)
            if (interacting) return SceneBudget(0, true, false)
            if (performance == 1 && constrained) return SceneBudget(minOf(15, requested), true, false)
            return SceneBudget(requested, false, true)
        }
    }
}
