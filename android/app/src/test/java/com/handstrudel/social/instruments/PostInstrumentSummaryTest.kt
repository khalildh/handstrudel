package com.handstrudel.social.instruments

import com.handstrudel.social.data.RestJson
import com.handstrudel.social.model.PostInstrumentSummary
import com.handstrudel.social.model.PostInstrumentSummary.Kind
import com.handstrudel.social.model.Video
import com.handstrudel.social.video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The instrument columns of a feed row (1.0.3 #121; iOS `PostInstrumentSummary.init(from:)`
 * and `Video.postInstrument`; migration `20261123020000_post_instruments.sql`).
 *
 * Created by the 1.0.3 seams commit; owner: sharing.
 */
class PostInstrumentSummaryTest {
    private val source = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")

    @Test fun feedRowsCarryTheInstrumentChip() {
        val v = video(
            extra = ""","has_instrument":true,"instrument_spec_name":"Orbit","instrument_kind":"remix",
                "instrument_remixes_allowed":true,"instrument_ai_generated":true,"instrument_source_id":"$source",
                "instrument_source_username":"maker","instrument_remix_count":7""",
        )
        assertEquals(
            PostInstrumentSummary(
                name = "Orbit", kind = Kind.REMIX, remixesAllowed = true, aiGenerated = true,
                sourceVideoId = source, sourceUsername = "maker", remixCount = 7,
            ),
            v.postInstrument,
        )
    }

    @Test fun aRowWithoutAnInstrumentHasNoChip() {
        // Rows from before the migration, and rows read from a table without the columns.
        assertNull(video().postInstrument)
        // The flag decides, whatever else the row carries.
        assertNull(video(extra = ""","has_instrument":false,"instrument_spec_name":"Orbit","instrument_kind":"own"""").postInstrument)
        assertNull(video(extra = ""","has_instrument":null,"instrument_spec_name":"Orbit"""").postInstrument)
        assertNull(video(extra = ""","instrument_spec_name":"Orbit","instrument_kind":"own"""").postInstrument)
    }

    @Test fun aBareFlagGetsTheCautiousDefaults() {
        val summary = video(extra = ""","has_instrument":true""").postInstrument!!
        assertEquals("Instrument", summary.name)
        // A row that does not say is a copy, not remixable and not AI.
        assertEquals(Kind.COPY, summary.kind)
        assertFalse(summary.remixesAllowed)
        assertFalse(summary.aiGenerated)
        assertNull(summary.sourceVideoId)
        assertNull(summary.sourceUsername)
        assertNull(summary.remixCount)

        val nulls = video(
            extra = ""","has_instrument":true,"instrument_spec_name":null,"instrument_kind":null,
                "instrument_remixes_allowed":null,"instrument_ai_generated":null,"instrument_source_id":null,
                "instrument_source_username":null,"instrument_remix_count":null""",
        ).postInstrument
        assertEquals(summary, nulls)
    }

    @Test fun anUnknownKindIsACopy() {
        assertEquals(Kind.OWN, video(extra = ""","has_instrument":true,"instrument_kind":"own"""").postInstrument!!.kind)
        assertEquals(Kind.COPY, video(extra = ""","has_instrument":true,"instrument_kind":"copy"""").postInstrument!!.kind)
        assertEquals(Kind.REMIX, video(extra = ""","has_instrument":true,"instrument_kind":"remix"""").postInstrument!!.kind)
        assertEquals(Kind.COPY, video(extra = ""","has_instrument":true,"instrument_kind":"fork"""").postInstrument!!.kind)
        assertEquals(Kind.COPY, Kind.from(null))
        assertEquals(Kind.COPY, Kind.from("OWN"))
    }

    @Test fun aWrongTypedColumnDropsOnlyTheInstrumentLikeIos() {
        // iOS: `postInstrument = try? PostInstrumentSummary(from: decoder)`; the post still shows.
        val wrong = listOf(
            """"has_instrument":"true"""",
            """"has_instrument":1""",
            """"has_instrument":true,"instrument_spec_name":42""",
            """"has_instrument":true,"instrument_remixes_allowed":"yes"""",
            """"has_instrument":true,"instrument_ai_generated":0""",
            """"has_instrument":true,"instrument_source_id":"not-a-uuid"""",
            """"has_instrument":true,"instrument_source_id":"1-2-3-4-5"""",
            """"has_instrument":true,"instrument_source_id":7""",
            """"has_instrument":true,"instrument_source_username":["maker"]""",
            """"has_instrument":true,"instrument_remix_count":"7"""",
            """"has_instrument":true,"instrument_remix_count":2.5""",
            """"has_instrument":true,"instrument_spec_name":{"name":"Orbit"}""",
        )
        for (columns in wrong) {
            val v = video(extra = ",$columns")
            assertNull(columns, v.postInstrument)
            assertNull(columns, v.hasInstrument)
            assertNull(columns, v.instrumentSpecName)
            assertNull(columns, v.instrumentRemixCount)
        }
        // Read from a JSON tree, as `DailySound` does.
        val row = RestJson.encodeToString(Video.serializer(), video())
            .dropLast(1) + ""","has_instrument":true,"instrument_remix_count":"lots"}"""
        val tree = RestJson.decodeFromJsonElement(Video.serializer(), RestJson.parseToJsonElement(row))
        assertNull(tree.postInstrument)
        assertEquals("Take", tree.caption)
    }

    @Test fun aWrongTypedKindReadsAsACopy() {
        // iOS: `kind = (try? row.decode(Kind.self, forKey: .kind)) ?? .copy`.
        for (kind in listOf("1", "true", """["own"]""")) {
            val summary = video(extra = ""","has_instrument":true,"instrument_spec_name":"Orbit","instrument_kind":$kind""").postInstrument
            assertEquals(kind, PostInstrumentSummary("Orbit", Kind.COPY, remixesAllowed = false), summary)
        }
    }

    @Test fun anUppercaseSourceIdIsReadable() {
        val v = video(extra = ""","has_instrument":true,"instrument_source_id":"${source.toString().uppercase()}"""")
        assertEquals(source, v.postInstrument!!.sourceVideoId)
    }

    @Test fun theColumnsSurviveAnEncodeDecodeRoundTrip() {
        val v = video(extra = ""","has_instrument":true,"instrument_spec_name":"Orbit","instrument_kind":"own","instrument_source_id":"$source"""")
        val again = RestJson.decodeFromString(Video.serializer(), RestJson.encodeToString(Video.serializer(), v))
        assertEquals(v, again)
        assertEquals(v.postInstrument, again.postInstrument)
        assertEquals(source, again.instrumentSourceId)
    }

    @Test fun creditNamesWhoMadeTheInstrument() {
        val own = PostInstrumentSummary("Orbit", Kind.OWN)
        assertEquals("Instrument by @poster", own.credit("poster"))
        assertNull(own.credit(null))

        // A copy credits the post it came from, never the poster.
        val copy = PostInstrumentSummary("Orbit", Kind.COPY, sourceVideoId = source, sourceUsername = "maker")
        assertEquals("Instrument by @maker", copy.credit("poster"))
        assertEquals("Instrument by @maker", copy.credit(null))
        // The source is gone, hidden or blocked: credit is left out, not moved to the poster.
        assertNull(PostInstrumentSummary("Orbit", Kind.COPY).credit("poster"))

        val remix = PostInstrumentSummary("Orbit", Kind.REMIX, sourceVideoId = source, sourceUsername = "maker")
        assertEquals("Remix by @poster", remix.credit("poster"))
        assertNull(remix.credit(null))
    }

    @Test fun onlyARemixWithAVisibleSourceHasARemixLine() {
        assertEquals(
            "Remix of @maker's instrument",
            PostInstrumentSummary("Orbit", Kind.REMIX, sourceUsername = "maker").remixLine,
        )
        assertNull(PostInstrumentSummary("Orbit", Kind.REMIX).remixLine)
        assertNull(PostInstrumentSummary("Orbit", Kind.COPY, sourceUsername = "maker").remixLine)
        assertNull(PostInstrumentSummary("Orbit", Kind.OWN, sourceUsername = "maker").remixLine)
    }

    @Test fun theRemixCountLineIsOnlyShownAboveZero() {
        fun line(count: Int?) = PostInstrumentSummary("Orbit", Kind.OWN, remixCount = count).remixCountLine
        assertNull(line(null))
        assertNull(line(0))
        assertNull(line(-1))
        assertEquals("1 remix", line(1))
        assertEquals("7 remixes", line(7))
    }

    @Test fun aSummaryMadeInCodeIsRemixableAndNotAi() {
        val summary = PostInstrumentSummary("Orbit", Kind.OWN)
        assertTrue(summary.remixesAllowed)
        assertFalse(summary.aiGenerated)
    }
}
