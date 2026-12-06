package com.handstrudel.remote

import com.handstrudel.ui.store.ProFeatureIcon
import com.handstrudel.ui.store.proCardCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Pro card's remote copy (iOS `StoreView.proCard`, `proFeatureIcons(count:)`). */
class StoreProCopyTest {
    @Test fun theDefaultsAreThe102Card() {
        val copy = proCardCopy(RemoteValues())
        assertEquals("Pro", copy.title)
        assertEquals(
            listOf(
                ProFeatureIcon.PIANO_KEYS to "128 instruments",
                ProFeatureIcon.QUARTER_NOTE_TRIPLET to "Every scale, from modes to exotic",
                ProFeatureIcon.CIRCULAR_ARROWS to "Every chord progression",
                ProFeatureIcon.SQUARE_STACK to "Every preset and drum pack",
            ),
            copy.features,
        )
        assertNull(copy.note)
    }

    @Test fun remoteTitleBulletsAndNote() {
        val copy = proCardCopy(
            RemoteValues(proTitle = "Pro, on sale", proFeatures = listOf("a", "b", "c", "d", "e", "f"), proNote = "Holiday sale"),
        )
        assertEquals("Pro, on sale", copy.title)
        assertEquals(
            listOf(
                ProFeatureIcon.PIANO_KEYS, ProFeatureIcon.QUARTER_NOTE_TRIPLET, ProFeatureIcon.CIRCULAR_ARROWS,
                ProFeatureIcon.SQUARE_STACK, ProFeatureIcon.CHECKMARK, ProFeatureIcon.CHECKMARK,
            ),
            copy.features.map { it.first },
        )
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), copy.features.map { it.second })
        assertEquals("Holiday sale", copy.note)
    }

    @Test fun fewerBulletsKeepTheirIconsByPosition() {
        val copy = proCardCopy(RemoteValues(proFeatures = listOf("only one")))
        assertEquals(listOf(ProFeatureIcon.PIANO_KEYS to "only one"), copy.features)
        assertEquals(emptyList<Pair<ProFeatureIcon, String>>(), proCardCopy(RemoteValues(proFeatures = emptyList())).features)
    }
}
