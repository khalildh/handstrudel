package com.handstrudel.ai

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.remote.RemoteValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `RemoteConfig.aiInstrumentsEnabled` and `AIInstrumentConsent`. */
class AIInstrumentSettingsTest {
    @Test
    fun testRemoteOffInReleaseIsOff() {
        val settings = AIInstrumentSettings(InMemoryPrefsStore())
        assertFalse(RemoteValues().aiInstrumentsEnabled)
        assertFalse(settings.enabled(RemoteValues(), debug = false))
        assertFalse(settings.enabled(RemoteValues(), debug = true))
    }

    @Test
    fun testRemoteOnIsOn() {
        val settings = AIInstrumentSettings(InMemoryPrefsStore())
        assertTrue(settings.enabled(RemoteValues(aiInstrumentsEnabled = true), debug = false))
        assertTrue(settings.enabled(RemoteValues(aiInstrumentsEnabled = true), debug = true))
    }

    @Test
    fun testDebugOverrideOnlyInDebugBuilds() {
        val prefs = InMemoryPrefsStore()
        val settings = AIInstrumentSettings(prefs)
        settings.setForceAIInstruments(true)
        assertTrue(settings.forceAIInstruments.value)
        assertTrue(settings.enabled(RemoteValues(), debug = true))
        assertFalse("release builds ignore the stored override", settings.enabled(RemoteValues(), debug = false))
        assertEquals("true", prefs.getString("forceAIInstruments"))
        assertTrue("stored", AIInstrumentSettings(prefs).forceAIInstruments.value)
        settings.setForceAIInstruments(false)
        assertFalse(settings.enabled(RemoteValues(), debug = true))
        assertFalse(AIInstrumentSettings(prefs).forceAIInstruments.value)
    }

    @Test
    fun testConsentPersists() {
        val prefs = InMemoryPrefsStore()
        val settings = AIInstrumentSettings(prefs)
        assertFalse(settings.hasConsented.value)
        settings.setConsented(true)
        assertTrue(settings.hasConsented.value)
        assertEquals("true", prefs.getString("aiInstrumentConsent.v1"))
        assertTrue("survives a relaunch", AIInstrumentSettings(prefs).hasConsented.value)
        assertFalse("a garbled value is not consent", AIInstrumentSettings(InMemoryPrefsStore(mutableMapOf("aiInstrumentConsent.v1" to "yes"))).hasConsented.value)
    }
}
