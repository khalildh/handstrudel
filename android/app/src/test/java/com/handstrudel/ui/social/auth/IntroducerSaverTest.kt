package com.handstrudel.ui.social.auth

import com.handstrudel.social.invite.IntroducerCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

/**
 * The picked "Who introduced you?" @username survives a rotation of the profile setup form
 * (1.0.2 #113): what the form's saver stores and reads back. Owner: growth.
 */
class IntroducerSaverTest {
    private val id = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002")

    @Test fun aPickedIntroducerComesBackAsItWas() {
        val full = IntroducerCandidate(id, "maya", "Maya B", "avatars/maya.jpg")
        assertEquals(full, introducerFromSaved(introducerToSaved(full)))

        val bare = IntroducerCandidate(id, "maya")
        assertEquals(bare, introducerFromSaved(introducerToSaved(bare)))
    }

    @Test fun onlyPlainStringsAreSaved() {
        // A saved-state bundle takes an ArrayList of strings; the id must not be a UUID object.
        val saved = introducerToSaved(IntroducerCandidate(id, "maya", "Maya B"))
        assertEquals(arrayListOf(id.toString(), "maya", "Maya B", null), saved)
    }

    @Test fun nothingIsSavedWhileNobodyIsPicked() {
        assertNull(introducerToSaved(null))
        assertNull(introducerFromSaved(null))
    }

    @Test fun aSavedValueThatIsNotAnIntroducerRestoresNothing() {
        assertNull(introducerFromSaved("maya"))
        assertNull(introducerFromSaved(emptyList<String>()))
        assertNull("no username", introducerFromSaved(listOf(id.toString())))
        assertNull("no username", introducerFromSaved(listOf(id.toString(), null)))
        assertNull("not an id", introducerFromSaved(listOf("maya", "maya")))
        assertNull(introducerFromSaved(listOf(42, "maya")))
        assertNull(introducerFromSaved(listOf(null, "maya")))
    }
}
