package com.nik.voiceassistant.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShizukuSystemCommandsTest {

    @Test
    fun brightnessMapsPercentagesSafelyWithinBounds() {
        assertEquals(10, ShizukuSystemCommands.brightnessLevelFromPercent(0))
        assertEquals(10, ShizukuSystemCommands.brightnessLevelFromPercent(-40))
        assertEquals(133, ShizukuSystemCommands.brightnessLevelFromPercent(50))
        assertEquals(255, ShizukuSystemCommands.brightnessLevelFromPercent(100))
        assertEquals(255, ShizukuSystemCommands.brightnessLevelFromPercent(250))
    }

    @Test
    fun buildsExpectedToggleCommandsAndRejectsUnknownFeatures() {
        assertEquals(listOf("svc", "data", "enable"), ShizukuSystemCommands.buildToggleCommands("mobile_data", true)?.first)
        assertEquals(listOf("cmd", "notification", "set_dnd", "priority"), ShizukuSystemCommands.buildToggleCommands("dnd", true)?.first)
        assertEquals(listOf("settings", "put", "global", "zen_mode", "0"), ShizukuSystemCommands.buildToggleCommands("dnd", false)?.second)
        assertEquals(listOf("cmd", "power", "set-mode", "1"), ShizukuSystemCommands.buildToggleCommands("battery_saver", true)?.first)
        assertEquals(listOf("cmd", "location", "set-location-enabled", "true"), ShizukuSystemCommands.buildToggleCommands("location", true)?.first)
        assertNull(ShizukuSystemCommands.buildToggleCommands("rm_rf_root", true))
    }

    @Test
    fun validatesInputCoordinatesAndTextStrictly() {
        assertEquals(listOf("input", "tap", "540", "1200"), ShizukuSystemCommands.buildInputCommand("tap", 540, 1200, 0, 0, null))
        assertEquals(listOf("input", "swipe", "500", "500", "500", "500", "650"), ShizukuSystemCommands.buildInputCommand("long_press", 500, 500, 0, 0, null))
        assertEquals(listOf("input", "swipe", "100", "900", "100", "200", "280"), ShizukuSystemCommands.buildInputCommand("swipe", 100, 900, 100, 200, null))
        assertEquals(listOf("input", "text", "hello%s100\\%"), ShizukuSystemCommands.buildInputCommand("text", 0, 0, 0, 0, "hello 100%"))

        // Reject out-of-range coordinates, unknown actions, and control characters
        assertNull(ShizukuSystemCommands.buildInputCommand("tap", -1, 500, 0, 0, null))
        assertNull(ShizukuSystemCommands.buildInputCommand("tap", 10001, 500, 0, 0, null))
        assertNull(ShizukuSystemCommands.buildInputCommand("text", 0, 0, 0, 0, "line1\nrm -rf"))
        assertNull(ShizukuSystemCommands.buildInputCommand("shell", 0, 0, 0, 0, "id"))
    }
}
