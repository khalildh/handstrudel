package com.handstrudel.push

import android.content.ContextWrapper
import com.handstrudel.BuildConfig
import com.handstrudel.app.launch.PlatformLaunch
import com.handstrudel.ui.slots.PlatformSlots
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** A build without the four Firebase values does nothing about push. */
class PushConfigTest {
    @Test fun allFourValuesAreNeeded() {
        assertTrue(PushConfig.isConfigured("handstrudel-1", "1:123:android:abc", "AIzaKey", "123"))
        assertFalse(PushConfig.isConfigured("", "1:123:android:abc", "AIzaKey", "123"))
        assertFalse(PushConfig.isConfigured("handstrudel-1", "", "AIzaKey", "123"))
        assertFalse(PushConfig.isConfigured("handstrudel-1", "1:123:android:abc", "", "123"))
        assertFalse(PushConfig.isConfigured("handstrudel-1", "1:123:android:abc", "AIzaKey", ""))
        assertFalse(PushConfig.isConfigured("handstrudel-1", "1:123:android:abc", "AIzaKey", "   "))
        assertFalse(PushConfig.isConfigured(null, null, null, null))
        assertFalse(PushConfig.isConfigured("", "", "", ""))
    }

    @Test fun theAccountMenuRowFollowsTheBuildConfiguration() {
        // CI and a plain checkout set none of the four Gradle properties, so this is false there;
        // a build that has them shows the row.
        val expected = PushConfig.isConfigured(
            BuildConfig.FIREBASE_PROJECT_ID, BuildConfig.FIREBASE_APP_ID, BuildConfig.FIREBASE_API_KEY, BuildConfig.FIREBASE_SENDER_ID,
        )
        assertEquals(expected, PushConfig.isConfigured)
        assertEquals(expected, PlatformSlots.notificationsAvailable)
        assertNull("nothing is started outside the launch hook", PlatformServices.current)
    }

    @Test fun withoutTheFourValuesFirebaseIsNeverTouched() {
        // CI and a plain checkout: `initIfConfigured` answers false before it uses the context
        // (this one has no base and would throw on any real use) or any Firebase class.
        if (PushConfig.isConfigured) return
        assertFalse(FirebaseBootstrap.initIfConfigured(ContextWrapper(null)))
        assertFalse("twice is the same", FirebaseBootstrap.initIfConfigured(ContextWrapper(null)))
    }

    @Test fun theDefaultRegistrarDoesNothingAndNeverThrows() = runTest {
        for (registrar in listOf(PushRegistrar.None, object : PushRegistrar {})) {
            registrar.accountChanged(UUID.randomUUID())
            registrar.askAfterMilestone()
            registrar.signingOut()
            registrar.accountChanged(null)
            registrar.signingOut()
        }
    }

    @Test fun anIntentWithoutAPushKindIsIgnored() {
        // A null intent, and (on the JVM stubs) one without extras: no event, no exception.
        PlatformLaunch.onIntent(null)
        assertEquals(null, PlatformLaunch.notificationKind(null, 0))
    }
}
