package com.handstrudel.instruments

import com.handstrudel.common.UuidSerializer
import com.handstrudel.models.TextRules
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

// Owner: format (docs/android-1.0.3-parity.md 1.2 "InstrumentDocument", 3.2). Complete from the
// 1.0.3 seams commit. Readers: sharing (posts, My instruments, files), ai, capture, the engine.

/**
 * iOS `InstrumentDocument.LoadError.rejected`: the loader refused a file. [issue] is the first
 * (and only) rejection; the message is the text iOS shows.
 */
class InstrumentLoadException(val issue: InstrumentIssue?) : Exception(
    when (issue) {
        InstrumentIssue.UNSUPPORTED_VERSION -> "This instrument was made with a newer HandStrudel. Update the app to play it."
        InstrumentIssue.TOO_LARGE -> "This instrument file is too large."
        else -> "This isn't a HandStrudel instrument this app can play."
    },
)

/**
 * iOS `InstrumentDocument`: an instrument file as it travels between posts, the account and
 * the file system. The exact document ([json], unknown fields and the AI marker included) plus
 * what `InstrumentSpec.load` made of it ([spec], with the loader's repairs). It only exists if
 * the loader accepted the file, so every received instrument is validated before anything
 * plays it.
 *
 * Anything that travels (a post's `instrument_spec`, My instruments, an exported file) is
 * [json], never a re-encoded [spec]: the server decides copy or remix by comparing documents.
 *
 * Like iOS's `InstrumentJSON`, numbers are held by value: a whole number reads the same whether
 * the file said `1` or `1.0`. Two documents are equal when their [json] is equal.
 */
@Serializable(with = InstrumentDocumentSerializer::class)
class InstrumentDocument private constructor(
    /** The file as received (repairs live only in [spec], so every loader repairs alike). */
    val json: JsonObject,
    /** The playable instrument after the loader's checks and repairs. */
    val spec: InstrumentSpec,
) {
    /** Compact JSON with stable key order (keys sorted at every level, `/` not escaped). */
    val data: ByteArray get() = sorted(json).toString().toByteArray(Charsets.UTF_8)

    val name: String get() = spec.name

    /** Generated instruments carry `"ai_generated": true` or `"generator": {"kind": "ai"}`. */
    val isAIGenerated: Boolean
        get() = json["ai_generated"] == JsonPrimitive(true) ||
            (json["generator"] as? JsonObject)?.get("kind") == JsonPrimitive("ai")

    // ---- Remixing ----

    /** iOS `remixCopy(suffix:)`: an editable copy with its own id and name. Unknown fields are kept. */
    fun remixCopy(suffix: String = UUID.randomUUID().toString().take(6).lowercase()): InstrumentDocument {
        val base = TextRules.prefixGraphemes(spec.id, REMIX_ID_LIMIT)
        val name = TextRules.prefixGraphemes("${spec.name} remix", InstrumentSpec.NAME_LIMIT)
        return try {
            edited { it["id"] = JsonPrimitive("$base.remix-$suffix"); it["name"] = JsonPrimitive(name) }
        } catch (e: InstrumentLoadException) {
            this
        }
    }

    /** iOS `edited(_:)`: apply changes to the top-level object and validate the result like any received file. */
    @Throws(InstrumentLoadException::class)
    fun edited(change: (MutableMap<String, JsonElement>) -> Unit): InstrumentDocument {
        val fields = LinkedHashMap(json)
        change(fields)
        return fromJson(JsonObject(fields))
    }

    /** iOS `setting(_:to:)`: change one nested field, such as `["surface", "rest_radius"]`, and validate the result. */
    @Throws(InstrumentLoadException::class)
    fun setting(path: List<String>, value: JsonElement): InstrumentDocument {
        fun set(node: JsonElement, index: Int): JsonElement {
            if (index == path.size) return value
            val fields = node as? JsonObject ?: return node
            val key = path[index]
            return JsonObject(LinkedHashMap(fields).apply { this[key] = set(fields[key] ?: JsonObject(emptyMap()), index + 1) })
        }
        return fromJson(set(json, 0))
    }

    /** [setting] with a dotted path, such as `"surface.rest_radius"`. */
    @Throws(InstrumentLoadException::class)
    fun setting(path: String, value: JsonElement): InstrumentDocument = setting(path.split('.'), value)

    // ---- Files ----

    /**
     * iOS `exportFile(in:)`: writes `instrument-export-<UUID>/<name>.handstrudel-instrument`
     * under [directory] (pretty-printed, keys sorted) and returns the file. The name loses
     * the characters `/\:?%*|"<>`; an empty one becomes "Instrument".
     */
    fun exportFile(directory: File): File {
        val folder = File(directory, "instrument-export-${UUID.randomUUID()}")
        if (!folder.mkdirs() && !folder.isDirectory) throw java.io.IOException("Couldn't create the export folder.")
        val safeName = spec.name.filterNot { it in UNSAFE_FILE_CHARACTERS }.trim()
        val file = File(folder, "${safeName.ifEmpty { "Instrument" }}.$FILE_EXTENSION")
        val temp = File(folder, "${file.name}.tmp")
        temp.writeText(PRETTY.encodeToString(JsonElement.serializer(), sorted(json)), Charsets.UTF_8)
        if (!temp.renameTo(file)) throw java.io.IOException("Couldn't write the instrument file.")
        return file
    }

    override fun equals(other: Any?): Boolean = other is InstrumentDocument && other.json == json
    override fun hashCode(): Int = json.hashCode()
    override fun toString(): String = "InstrumentDocument(${spec.id})"

    companion object {
        const val FILE_EXTENSION = "handstrudel-instrument"
        const val MIME_TYPE = "application/vnd.handstrudel.instrument+json"

        /** Ids are at most 80 characters; leave room for ".remix-xxxxxx". */
        private const val REMIX_ID_LIMIT = 80 - 13
        private const val UNSAFE_FILE_CHARACTERS = "/\\:?%*|\"<>"
        private val PRETTY = Json { prettyPrint = true }

        /** iOS `init(data:)`: validate a received file. Throws when the loader rejects it. */
        @Throws(InstrumentLoadException::class)
        fun fromBytes(bytes: ByteArray): InstrumentDocument {
            val loaded = InstrumentSpec.load(bytes)
            val spec = loaded.spec ?: throw InstrumentLoadException(loaded.issues.firstOrNull())
            val json = try {
                Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: throw InstrumentLoadException(InstrumentIssue.MALFORMED)
            return InstrumentDocument(byValue(json) as JsonObject, spec)
        }

        /** iOS `init(json:)`: the loader sees the compact encoding, so its 16 KB limit applies to that. */
        @Throws(InstrumentLoadException::class)
        fun fromJson(json: JsonElement): InstrumentDocument = fromBytes(json.toString().toByteArray(Charsets.UTF_8))

        /** iOS `init(spec:)`: an instrument known only as a decoded spec (bundled, or the catalogue's). Not validated again. */
        fun fromSpec(spec: InstrumentSpec): InstrumentDocument = InstrumentDocument(byValue(spec.toJson()) as JsonObject, spec)

        /**
         * iOS `importFile(at:)`, given the file's bytes: a file from a file manager or the share
         * sheet, validated like a post. Pretty-printed files may be up to four times the 16 KB
         * the loader allows for the compact form.
         *
         * iOS reports bytes that are not JSON with a system decoding error; here they are
         * rejected as `malformed`, with the loader's text.
         */
        @Throws(InstrumentLoadException::class)
        fun importBytes(bytes: ByteArray): InstrumentDocument {
            if (bytes.size > InstrumentSpec.BYTE_LIMIT * 4) throw InstrumentLoadException(InstrumentIssue.TOO_LARGE)
            val json = try {
                Json.parseToJsonElement(bytes.toString(Charsets.UTF_8))
            } catch (e: Exception) {
                throw InstrumentLoadException(InstrumentIssue.MALFORMED)
            }
            return fromJson(json)
        }

        /** iOS `isInstrumentFile(_:)`, by file name: ends with `.handstrudel-instrument`, in any letter case. */
        fun isInstrumentFile(name: String): Boolean = name.endsWith(".$FILE_EXTENSION", ignoreCase = true)

        /**
         * Numbers by value, like iOS's `InstrumentJSON` (which decodes a whole number as an
         * integer and anything else as a double): `1.0` becomes `1`, `0.50` becomes `0.5`.
         */
        private fun byValue(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.mapValues { byValue(it.value) })
            is JsonArray -> JsonArray(element.map(::byValue))
            is JsonNull -> element
            is JsonPrimitive -> {
                val number = InstrumentJsonReader.number(element)
                when {
                    number == null -> element
                    number == floor(number) && abs(number) < 9.2e18 -> JsonPrimitive(number.toLong())
                    else -> JsonPrimitive(number)
                }
            }
        }

        /** The same tree with every object's keys in order, so two encodings of one document are byte-identical. */
        private fun sorted(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.toSortedMap().mapValues { sorted(it.value) })
            is JsonArray -> JsonArray(element.map(::sorted))
            else -> element
        }
    }
}

/** An [InstrumentDocument] as its JSON object. Decoding validates it; a rejected file fails the decode. */
object InstrumentDocumentSerializer : KSerializer<InstrumentDocument> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("handstrudel.InstrumentDocument")

    override fun serialize(encoder: Encoder, value: InstrumentDocument) =
        (encoder as JsonEncoder).encodeJsonElement(value.json)

    override fun deserialize(decoder: Decoder): InstrumentDocument = try {
        InstrumentDocument.fromJson((decoder as JsonDecoder).decodeJsonElement())
    } catch (e: InstrumentLoadException) {
        throw SerializationException(e.message, e)
    }
}

/**
 * iOS `PostedInstrument`: the instrument a take was played on, saved with the draft and posted
 * with it. Serialised as `{ "document": <the instrument's JSON object>, "sourceVideoId": "<uuid>" }`.
 */
@Serializable
data class PostedInstrument(
    val document: InstrumentDocument,
    /** The post it came from, for credit. The server decides copy or remix by comparing files. */
    @Serializable(with = UuidSerializer::class) val sourceVideoId: UUID? = null,
)

/**
 * A stored [PostedInstrument] that may no longer load (a newer format, a tightened rule): it
 * decodes to null instead of failing whatever holds it. Used by the draft metadata, so a draft
 * whose instrument is refused still opens (docs/android-1.0.3-parity.md 0.2; iOS fails the draft).
 */
object LenientPostedInstrumentSerializer : KSerializer<PostedInstrument?> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("handstrudel.LenientPostedInstrument")

    override fun serialize(encoder: Encoder, value: PostedInstrument?) {
        val json = encoder as JsonEncoder
        json.encodeJsonElement(value?.let { json.json.encodeToJsonElement(PostedInstrument.serializer(), it) } ?: JsonNull)
    }

    override fun deserialize(decoder: Decoder): PostedInstrument? {
        val json = decoder as JsonDecoder
        val element = json.decodeJsonElement()
        return if (element is JsonNull) null else runCatching {
            json.json.decodeFromJsonElement(PostedInstrument.serializer(), element)
        }.getOrNull()
    }
}
