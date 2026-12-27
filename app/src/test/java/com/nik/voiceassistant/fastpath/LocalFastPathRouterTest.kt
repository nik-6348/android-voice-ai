package com.nik.voiceassistant.fastpath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalFastPathRouterTest {

    @Test
    fun matchesSystemTogglesInEnglishAndHinglish() {
        assertEquals(LocalFastPathRouter.FastAction.Flashlight(true), LocalFastPathRouter.match("flashlight on"))
        assertEquals(LocalFastPathRouter.FastAction.Flashlight(false), LocalFastPathRouter.match("Hi Shiv, torch band karo"))
        assertEquals(LocalFastPathRouter.FastAction.Wifi(true), LocalFastPathRouter.match("turn on wifi"))
        assertEquals(LocalFastPathRouter.FastAction.Wifi(false), LocalFastPathRouter.match("wifi band karo"))
        assertEquals(LocalFastPathRouter.FastAction.Bluetooth(true), LocalFastPathRouter.match("bluetooth chalu karo"))
        assertEquals(LocalFastPathRouter.FastAction.Bluetooth(false), LocalFastPathRouter.match("bt off"))
        assertEquals(LocalFastPathRouter.FastAction.DarkMode(true), LocalFastPathRouter.match("enable dark mode"))
        assertEquals(LocalFastPathRouter.FastAction.DarkMode(false), LocalFastPathRouter.match("switch to light mode"))
    }

    @Test
    fun matchesVolumeMediaNavigationAppAndTime() {
        assertEquals(LocalFastPathRouter.FastAction.Volume(level = 70), LocalFastPathRouter.match("set volume to 70%"))
        assertEquals(LocalFastPathRouter.FastAction.Volume(change = "up"), LocalFastPathRouter.match("awaaz badhao"))
        assertEquals(LocalFastPathRouter.FastAction.Volume(change = "mute"), LocalFastPathRouter.match("mute"))
        assertEquals(LocalFastPathRouter.FastAction.Media("pause"), LocalFastPathRouter.match("pause music"))
        assertEquals(LocalFastPathRouter.FastAction.Media("next"), LocalFastPathRouter.match("agla gaana"))
        assertEquals(LocalFastPathRouter.FastAction.Navigate("home"), LocalFastPathRouter.match("go home"))
        assertEquals(LocalFastPathRouter.FastAction.Navigate("lock_screen"), LocalFastPathRouter.match("phone lock karo"))
        assertEquals(LocalFastPathRouter.FastAction.OpenApp("youtube"), LocalFastPathRouter.match("open YouTube"))
        assertEquals(LocalFastPathRouter.FastAction.OpenApp("whatsapp"), LocalFastPathRouter.match("WhatsApp kholo"))
        assertEquals(LocalFastPathRouter.FastAction.GetTime, LocalFastPathRouter.match("time kya hua hai?"))
        assertEquals(LocalFastPathRouter.FastAction.GetTime, LocalFastPathRouter.match("what time is it"))
    }

    @Test
    fun skipsComplexNegatedOrMultiStepQueries() {
        assertNull(LocalFastPathRouter.match("wifi band mat karo"))
        assertNull(LocalFastPathRouter.match("open YouTube and play Arijit Singh"))
        assertNull(LocalFastPathRouter.match("open WhatsApp aur Rahul ko message bhejo"))
        assertNull(LocalFastPathRouter.match("if battery below 20 turn on dark mode"))
        assertNull(LocalFastPathRouter.match("5 minutes baad bluetooth off karo"))
        assertNull(LocalFastPathRouter.match("why is bluetooth not connecting?"))
        assertNull(LocalFastPathRouter.match("turn off bedroom light"))
    }
}
