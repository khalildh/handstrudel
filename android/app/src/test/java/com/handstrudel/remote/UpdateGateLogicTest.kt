package com.handstrudel.remote

import com.handstrudel.ui.remote.UpdateGateCopy
import com.handstrudel.ui.remote.bannerVersion
import com.handstrudel.ui.remote.playListingUrl
import com.handstrudel.ui.remote.playMarketUrl
import com.handstrudel.ui.remote.showsBlocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `RemoteUpdatesModifier`, `UpdateBanner` and `UpdateRequiredView` decisions and texts. */
class UpdateGateLogicTest {
    private val recommended = RemoteValues(updateRequirement = UpdateRequirement.Recommended("1.0.4"))
    private val required = RemoteValues(updateRequirement = UpdateRequirement.Required("1.0.4"))

    @Test fun theBannerShowsOnlyForARecommendedUpdate() {
        assertEquals("1.0.4", bannerVersion(recommended, dismissed = null, showsBanner = true))
        assertEquals("1.0.4", bannerVersion(recommended, dismissed = "", showsBanner = true))
        assertNull(bannerVersion(RemoteValues(), dismissed = null, showsBanner = true))
        assertNull("the blocker covers it", bannerVersion(required, dismissed = null, showsBanner = true))
    }

    @Test fun aDismissedVersionStaysHiddenUntilANewerOne() {
        assertNull(bannerVersion(recommended, dismissed = "1.0.4", showsBanner = true))
        val newer = RemoteValues(updateRequirement = UpdateRequirement.Recommended("1.0.5"))
        assertEquals("1.0.5", bannerVersion(newer, dismissed = "1.0.4", showsBanner = true))
    }

    @Test fun theBannerHidesWhileASessionRuns() {
        assertNull(bannerVersion(recommended, dismissed = null, showsBanner = false))
    }

    @Test fun theBlockerShowsForARequiredUpdateEvenDuringASession() {
        assertTrue(showsBlocker(required))
        assertFalse(showsBlocker(recommended))
        assertFalse(showsBlocker(RemoteValues()))
    }

    @Test fun textsAndFallbacks() {
        assertEquals("Update available", UpdateGateCopy.BANNER_TITLE)
        assertEquals("A new version of HandStrudel is ready.", UpdateGateCopy.bannerMessage(null))
        assertEquals("New sounds inside.", UpdateGateCopy.bannerMessage("New sounds inside."))
        assertEquals("Update", UpdateGateCopy.BANNER_BUTTON)
        assertEquals("Dismiss", UpdateGateCopy.BANNER_DISMISS)
        assertEquals("Update required", UpdateGateCopy.BLOCKER_TITLE)
        assertEquals(
            "This version of HandStrudel is no longer supported. Update to keep playing.",
            UpdateGateCopy.blockerMessage(null),
        )
        assertEquals("Please update.", UpdateGateCopy.blockerMessage("Please update."))
        assertEquals("Update on Google Play", UpdateGateCopy.BLOCKER_BUTTON)
        assertEquals("remoteUpdateDismissedVersion", UpdateGateCopy.DISMISSED_VERSION_KEY)
    }

    @Test fun theButtonsOpenThePlayListingOfTheInstalledPackage() {
        assertEquals("market://details?id=com.handstrudel.app", playMarketUrl("com.handstrudel.app"))
        assertEquals("https://play.google.com/store/apps/details?id=com.handstrudel.app", playListingUrl("com.handstrudel.app"))
        assertEquals("market://details?id=com.handstrudel.app.debug", playMarketUrl("com.handstrudel.app.debug"))
    }

    @Test fun theConfigsMessageReachesTheGate() {
        val values = RemoteConfigKeys.toValues(
            RemoteConfigKeys.resolve(
                listOf(
                    RemoteRow(1, "update.recommended_version", kotlinx.serialization.json.JsonPrimitive("1.0.4"), 100, 0),
                    RemoteRow(2, "update.message", kotlinx.serialization.json.JsonPrimitive("Faster starts."), 100, 0),
                ),
                "install",
            ),
            "1.0.3",
        )
        assertEquals("1.0.4", bannerVersion(values, null, true))
        assertEquals("Faster starts.", UpdateGateCopy.bannerMessage(values.updateMessage))
    }
}
