package com.wallpaperhub.playback.engine

/**
 * Centralizes the difference between the framework's wallpaper visibility flag and what the user can
 * actually see. Some OEMs keep Engine.onVisibilityChanged(true) across SCREEN_OFF; screen state must
 * therefore participate in every lifecycle decision that is meant to describe real user visibility.
 */
internal object WallpaperVisibilityPolicy {
    fun isActuallyVisible(visible: Boolean, screenOn: Boolean): Boolean =
        visible && screenOn

    /** A user exception relaxes only our own power-save pause, never OS lifecycle or thermal limits.
     * Preview and production use the same strict visible-frame rule, not the same command stream. */
    fun canPlayVideo(
        visible: Boolean, screenOn: Boolean, surfaceReady: Boolean, destroyed: Boolean,
        powerSave: Boolean, optIn: Boolean, thermalSevere: Boolean,
    ): Boolean = !destroyed && surfaceReady && isActuallyVisible(visible, screenOn) &&
        !thermalSevere && (!powerSave || optIn)

    /** Continuous frames and one bounded poster preparation are deliberately different paths. */
    fun canPresentMotion(mayPlay: Boolean, video: Boolean, hasFrame: Boolean): Boolean =
        mayPlay && video && hasFrame

    fun shouldAdvanceAtVideoBoundary(
        mayPlay: Boolean, preview: Boolean, pending: Boolean, interval: Int, queueSize: Int,
    ): Boolean = mayPlay && !preview && !pending && interval == 0 && queueSize > 1

    fun shouldPauseVideoDecoder(screenOn: Boolean, powerSave: Boolean): Boolean =
        !screenOn || powerSave

    /**
     * Keep the runtime decoder warm across short screen-on app/system overlays. This avoids
     * a pause/resume codec bubble when returning home, while previews, screen-off and power
     * save still pause immediately. The service bounds the grace period with a timer.
     */
    fun shouldDeferVideoDecoderPause(
        visible: Boolean,
        screenOn: Boolean,
        powerSave: Boolean,
        isPreview: Boolean,
    ): Boolean =
        !isPreview && screenOn && !powerSave && !visible

    fun shouldRunContinuousRendering(
        visible: Boolean,
        screenOn: Boolean,
        powerSave: Boolean,
    ): Boolean =
        isActuallyVisible(visible, screenOn) && !powerSave

    fun canRunHiddenCatchUp(
        visible: Boolean,
        screenOn: Boolean,
        powerSave: Boolean,
        isPreview: Boolean,
        engineDestroyed: Boolean,
    ): Boolean =
        !engineDestroyed &&
            !isPreview &&
            !powerSave &&
            !isActuallyVisible(visible, screenOn)
}
