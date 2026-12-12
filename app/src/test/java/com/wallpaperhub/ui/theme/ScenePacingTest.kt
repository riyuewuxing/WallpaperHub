package com.wallpaperhub.ui.theme

import org.junit.Assert.*
import org.junit.Test

class ScenePacingTest {
    @Test fun opportunitySamplingAndHysteresis() {
        val pacing = ScenePacing()
        assertFalse(pacing.observe(900_000_000L))
        repeat(20) { assertFalse(pacing.observe(16_666_667L)) }
        repeat(2) { assertFalse(pacing.observe(65_000_000L)) }
        assertTrue(pacing.observe(65_000_000L))
        repeat(89) { assertTrue(pacing.observe(16_666_667L)) }
        assertTrue(pacing.observe(3_000_000_000L))
        assertFalse(pacing.observe(16_666_667L))
    }

    @Test fun noTicksDuringBusyAndPowerOrSystemOptOut() {
        for (mode in 0..2) for (busy in listOf(true, false))
            for (system in listOf(true, false)) for (pressure in listOf(true, false)) {
                val budget = SceneBudget.resolve(system, 45, mode, busy, pressure)
                if (!system || busy || mode == 0) {
                    assertEquals(0, budget.fps)
                    assertFalse(budget.allowSensors)
                } else if (mode == 1 && pressure) {
                    assertEquals(15, budget.fps)
                    assertTrue(budget.reduceLayer)
                } else {
                    assertEquals(45, budget.fps)
                    assertTrue(budget.allowSensors)
                }
            }
    }
}
