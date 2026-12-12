package com.wallpaperhub.playback.engine

import org.junit.Assert.*
import org.junit.Test

class WallpaperPowerMatrixTest {
    @Test fun userOptInCannotOverrideAnySafetyBoundary() {
        for (mask in 0 until 1024) {
            fun b(i: Int) = mask and (1 shl i) != 0
            val visible = b(0); val screen = b(1); val surface = b(2); val saver = b(3)
            val exception = b(4); val preview = b(5); val destroyed = b(6); val hot = b(7)
            val isVideo = b(8); val prepared = b(9)
            val play = WallpaperVisibilityPolicy.canPlayVideo(
                visible, screen, surface, destroyed, saver, exception, hot,
            )
            val allowed = if (!visible || !screen || !surface || destroyed || hot) false
                else if (saver) exception else true
            assertEquals("mask=$mask", allowed, play)
            assertEquals("motion mask=$mask", allowed && isVideo && prepared,
                WallpaperVisibilityPolicy.canPresentMotion(play, isVideo, prepared))
            for (interval in listOf(0, 30)) for (size in 1..2) {
                assertEquals(allowed && !preview && prepared && interval == 0 && size > 1,
                    WallpaperVisibilityPolicy.shouldAdvanceAtVideoBoundary(
                        play, preview, !prepared, interval, size,
                    ))
            }
            if (saver || preview || !screen || visible) {
                assertFalse(WallpaperVisibilityPolicy.shouldDeferVideoDecoderPause(
                    visible, screen, saver, preview,
                ))
            }
            if (saver || preview || destroyed) assertFalse(WallpaperVisibilityPolicy.canRunHiddenCatchUp(
                visible, screen, saver, preview, destroyed,
            ))
        }
    }
}
