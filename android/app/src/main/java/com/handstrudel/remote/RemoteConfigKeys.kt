package com.handstrudel.remote

import com.handstrudel.models.TextRules
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate

// Owner: remote (docs/android-1.0.3-parity.md 1.3). Port of iOS `RemoteConfigRow` and
// `RemoteConfigKeys` in `Models/RemoteConfig.swift`. The key table must equal
// `shared/remote-config/keys.json` (`RemoteConfigKeysTest`); resolution is pinned by
// `shared/remote-config/fixtures/resolve.json`.

/** One row from `app_config_for()`: already filtered by platform and app version. */
@Serializable
data class RemoteRow(
    val id: Long,
    val key: String,
    val value: JsonElement,
    @SerialName("rollout_percent") val rolloutPercent: Int,
    val priority: Int,
)

/** The keys this build reads, mirroring `shared/remote-config/keys.json`. */
object RemoteConfigKeys {
    const val FEED_ENABLED = "feed.enabled"
    const val FEED_PAGE_SIZE = "feed.page_size"
    const val PRO_TITLE = "store.pro_title"
    const val PRO_FEATURES = "store.pro_features"
    const val PRO_NOTE = "store.pro_note"
    const val MINIMUM_VERSION = "update.minimum_version"
    const val RECOMMENDED_VERSION = "update.recommended_version"
    const val UPDATE_MESSAGE = "update.message"
    const val APP_STORE_URL = "update.app_store_url"
    const val REMOTE_INSTRUMENTS = "instruments.remote_enabled"
    const val INSTRUMENT_SURFACES = "instruments.surfaces_enabled"
    const val AI_INSTRUMENTS = "ai_instruments.enabled"
    const val AI_DAILY_LIMIT_FREE = "ai_instruments.daily_limit_free"
    const val AI_DAILY_LIMIT_PRO = "ai_instruments.daily_limit_pro"
    const val AI_DAILY_LIMIT_PLUS = "ai_instruments.daily_limit_plus"
    /** Listen (docs/listen.md): the listening surface; the server also refuses `listen_tracks` while off. */
    const val LISTEN = "listen.enabled"
    /** Listen creator settings and the per-post item only. Implied by [LISTEN]. */
    const val LISTEN_CREATOR_CONTROLS = "listen.creator_controls"

    /**
     * iOS `defaultAppStoreURL`. Android never opens it (the update buttons open the Play listing
     * of the installed package, docs/android-1.0.3-parity.md 0.2); the key is still resolved like
     * iOS so the shared fixtures pass.
     */
    const val DEFAULT_APP_STORE_URL = "https://apps.apple.com/app/id6764415289"
    const val APP_STORE_URL_PREFIX = "https://apps.apple.com/"

    sealed interface Kind {
        data object Bool : Kind
        data class Number(val min: Double, val max: Double) : Kind
        data class Text(val maxLength: Int?) : Kind
        data class TextArray(val maxItems: Int, val maxLength: Int) : Kind
        data object Version : Kind
    }

    data class Definition(val kind: Kind, val defaultValue: JsonElement)

    private fun strings(vararg items: String) = JsonArray(items.map(::JsonPrimitive))

    val definitions: Map<String, Definition> = linkedMapOf(
        FEED_ENABLED to Definition(Kind.Bool, JsonPrimitive(true)),
        FEED_PAGE_SIZE to Definition(Kind.Number(5.0, 30.0), JsonPrimitive(10.0)),
        PRO_TITLE to Definition(Kind.Text(40), JsonPrimitive("Pro")),
        PRO_FEATURES to Definition(
            Kind.TextArray(maxItems = 6, maxLength = 80),
            strings("128 instruments", "Every scale, from modes to exotic", "Every chord progression", "Every preset and drum pack"),
        ),
        PRO_NOTE to Definition(Kind.Text(80), JsonPrimitive("")),
        MINIMUM_VERSION to Definition(Kind.Version, JsonNull),
        RECOMMENDED_VERSION to Definition(Kind.Version, JsonNull),
        UPDATE_MESSAGE to Definition(Kind.Text(200), JsonPrimitive("")),
        APP_STORE_URL to Definition(Kind.Text(null), JsonPrimitive(DEFAULT_APP_STORE_URL)),
        REMOTE_INSTRUMENTS to Definition(Kind.Bool, JsonPrimitive(true)),
        INSTRUMENT_SURFACES to Definition(Kind.Bool, JsonPrimitive(false)),
        AI_INSTRUMENTS to Definition(Kind.Bool, JsonPrimitive(false)),
        // Read by the generate-instrument function; listed so the app knows every key.
        AI_DAILY_LIMIT_FREE to Definition(Kind.Number(0.0, 1000.0), JsonPrimitive(5.0)),
        AI_DAILY_LIMIT_PRO to Definition(Kind.Number(0.0, 1000.0), JsonPrimitive(25.0)),
        AI_DAILY_LIMIT_PLUS to Definition(Kind.Number(0.0, 1000.0), JsonPrimitive(50.0)),
        LISTEN to Definition(Kind.Bool, JsonPrimitive(false)),
        LISTEN_CREATOR_CONTROLS to Definition(Kind.Bool, JsonPrimitive(false)),
    )

    val defaults: Map<String, JsonElement> = definitions.mapValues { it.value.defaultValue }

    /**
     * iOS `resolve(rows:installID:)`. Per key: rows by priority, then newest (id); skip wrong
     * types and rollouts that exclude this install; first one left wins, else the default.
     * Keys this build does not know are ignored.
     */
    fun resolve(rows: List<RemoteRow>, installId: String): Map<String, JsonElement> {
        val values = LinkedHashMap(defaults)
        for ((key, candidates) in rows.groupBy { it.key }) {
            val definition = definitions[key] ?: continue
            val ordered = candidates.sortedWith(compareByDescending<RemoteRow> { it.priority }.thenByDescending { it.id })
            for (row in ordered) {
                if (!RemoteRollout.includes(key, installId, row.rolloutPercent)) continue
                val value = normalize(row.value, key, definition.kind) ?: continue
                values[key] = value
                break
            }
        }
        return values
    }

    /** iOS `normalize(_:key:kind:)`: the value made valid for its key, or null when it has the wrong type. */
    fun normalize(value: JsonElement, key: String, kind: Kind): JsonElement? = when (kind) {
        Kind.Bool -> value.takeIf { it.boolOrNull() != null }
        is Kind.Number -> value.numberOrNull()?.takeIf { it.isFinite() }?.let {
            JsonPrimitive(roundHalfAwayFromZero(it).coerceIn(kind.min, kind.max))
        }
        is Kind.Text -> value.stringOrNull()?.let { text ->
            if (key == APP_STORE_URL && !text.startsWith(APP_STORE_URL_PREFIX)) null
            else JsonPrimitive(kind.maxLength?.let { TextRules.prefixGraphemes(text, it) } ?: text)
        }
        is Kind.TextArray -> value.stringArrayOrNull()?.let { items ->
            JsonArray(items.take(kind.maxItems).map { JsonPrimitive(TextRules.prefixGraphemes(it, kind.maxLength)) })
        }
        Kind.Version -> when {
            value is JsonNull -> value
            value.stringOrNull()?.let(AppVersion::parse) != null -> value
            else -> null
        }
    }

    /** Swift `Double.rounded()` (`.toNearestOrAwayFromZero`): 12.6 → 13, 12.5 → 13, -0.5 → -1. */
    fun roundHalfAwayFromZero(value: Double): Double {
        val whole = truncate(value)
        return if (abs(value - whole) >= 0.5) whole + sign(value) else whole
    }

    /**
     * The typed values the app reads (iOS `RemoteConfig`'s accessors) from resolved [values], for
     * this build's [appVersion]. A key missing from [values] or of the wrong type reads as its
     * default, like iOS `bool(_:)`, `number(_:)`, `string(_:)` and `strings(_:)`.
     */
    fun toValues(values: Map<String, JsonElement>, appVersion: String): RemoteValues {
        fun bool(key: String) = values[key]?.boolOrNull() ?: defaults[key]?.boolOrNull() ?: false
        fun number(key: String) = values[key]?.numberOrNull() ?: defaults[key]?.numberOrNull() ?: 0.0
        fun string(key: String) = values[key]?.stringOrNull() ?: defaults[key]?.stringOrNull() ?: ""
        fun strings(key: String) = values[key]?.stringArrayOrNull() ?: defaults[key]?.stringArrayOrNull() ?: emptyList()
        return RemoteValues(
            feedEnabled = bool(FEED_ENABLED),
            feedPageSize = number(FEED_PAGE_SIZE).toInt(),
            proTitle = string(PRO_TITLE),
            proFeatures = strings(PRO_FEATURES),
            proNote = string(PRO_NOTE).nilIfEmpty(),
            updateRequirement = updateRequirement(appVersion, minimumVersion(values), recommendedVersion(values)),
            updateMessage = string(UPDATE_MESSAGE).nilIfEmpty(),
            remoteInstrumentsEnabled = bool(REMOTE_INSTRUMENTS),
            instrumentSurfacesEnabled = bool(INSTRUMENT_SURFACES),
            aiInstrumentsEnabled = bool(AI_INSTRUMENTS),
            listenEnabled = bool(LISTEN),
            listenCreatorControls = bool(LISTEN_CREATOR_CONTROLS) || bool(LISTEN),
        )
    }

    /** iOS `minimumVersion`. */
    fun minimumVersion(values: Map<String, JsonElement>): String? = values[MINIMUM_VERSION]?.stringOrNull()

    /** iOS `recommendedVersion`. */
    fun recommendedVersion(values: Map<String, JsonElement>): String? = values[RECOMMENDED_VERSION]?.stringOrNull()

    /** iOS `appStoreURL`. Resolved for parity; never opened on Android. */
    fun appStoreUrl(values: Map<String, JsonElement>): String =
        values[APP_STORE_URL]?.stringOrNull() ?: DEFAULT_APP_STORE_URL

    /** iOS `String.nilIfEmpty`: trimmed, or null when nothing is left. */
    internal fun String.nilIfEmpty(): String? = trim().takeIf { it.isNotEmpty() }
}

// JSON value readers with the rules of iOS `JSONValue` (a bool is never a number, a string is
// never a number, an array is a string array only when every item is a string).

internal fun JsonElement.boolOrNull(): Boolean? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive is JsonNull || primitive.isString) return null
    return when (primitive.content) {
        "true" -> true
        "false" -> false
        else -> null
    }
}

internal fun JsonElement.numberOrNull(): Double? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive is JsonNull || primitive.isString || primitive.boolOrNull() != null) return null
    return primitive.content.toDoubleOrNull()
}

internal fun JsonElement.stringOrNull(): String? {
    val primitive = this as? JsonPrimitive ?: return null
    return if (primitive is JsonNull || !primitive.isString) null else primitive.content
}

internal fun JsonElement.stringArrayOrNull(): List<String>? {
    val array = this as? JsonArray ?: return null
    val strings = array.mapNotNull { it.stringOrNull() }
    return if (strings.size == array.size) strings else null
}
