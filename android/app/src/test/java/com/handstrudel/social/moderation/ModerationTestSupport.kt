package com.handstrudel.social.moderation

import com.handstrudel.social.data.RestJson
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

// Fixtures for the moderation tests: rows as the admin RPCs return them. Owner: growth.

val MOD_TARGET: UUID = UUID.fromString("AAAAAAAA-0000-4000-8000-000000000001")
val MOD_VIDEO: UUID = UUID.fromString("BBBBBBBB-0000-4000-8000-000000000002")
val MOD_AUTHOR: UUID = UUID.fromString("CCCCCCCC-0000-4000-8000-000000000003")

/** One `moderation_queue` row as JSON. [username] null is a deleted account. */
fun queueRow(
    kind: String = "post",
    target: UUID = MOD_TARGET,
    video: UUID = MOD_VIDEO,
    author: UUID = MOD_AUTHOR,
    username: String? = "maker",
    banned: Boolean = false,
    body: String = "A take",
    open: Int = 1,
    total: Int = 1,
    reasons: List<String> = listOf("spam"),
    state: String = "visible",
): String = """
    {"target_kind":"$kind","target_id":"$target","video_id":"$video","author_id":"$author",
     "author_username":${username?.let { "\"$it\"" } ?: "null"},"author_banned":$banned,"body":"$body",
     "thumb_key":"thumbs/t.jpg","video_key":"videos/v.mp4","created_at":"2026-11-28T14:22:00+00:00",
     "open_reports":$open,"total_reports":$total,"reasons":[${reasons.joinToString(",") { "\"$it\"" }}],
     "last_reported_at":"2026-11-29T09:00:00+00:00","state":"$state"}
""".trimIndent()

fun queueItem(
    kind: String = "post",
    target: UUID = MOD_TARGET,
    video: UUID = MOD_VIDEO,
    username: String? = "maker",
    banned: Boolean = false,
    body: String = "A take",
    open: Int = 1,
    total: Int = 1,
    reasons: List<String> = listOf("spam"),
    state: String = "visible",
): ModerationItem = RestJson.decodeFromString(
    ModerationItem.serializer(),
    queueRow(kind, target, video, MOD_AUTHOR, username, banned, body, open, total, reasons, state),
)

/** A page of [count] distinct post rows whose target ids start at [first]. */
fun queuePage(count: Int, first: Int = 0): String =
    (first until first + count).joinToString(",", "[", "]") { queueRow(target = numbered(it), video = numbered(it + 100_000)) }

fun numbered(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

fun logRow(id: Long, action: String = "hide", targetKind: String = "post", target: String? = "maker", admin: String? = "admin", note: String? = null): String =
    """
    {"id":$id,"admin_username":${admin?.let { "\"$it\"" } ?: "null"},"action":"$action","target_kind":"$targetKind",
     "target_id":"$MOD_TARGET","target_username":${target?.let { "\"$it\"" } ?: "null"},
     "note":${note?.let { "\"$it\"" } ?: "null"},"created_at":"2026-11-28T14:22:00+00:00"}
    """.trimIndent()

fun logEntry(id: Long = 1, action: String = "hide", targetKind: String = "post", target: String? = "maker", admin: String? = "admin", note: String? = null): ModerationLogEntry =
    RestJson.decodeFromString(ModerationLogEntry.serializer(), logRow(id, action, targetKind, target, admin, note))

fun logPage(count: Int, first: Long = 1): String = (first until first + count).joinToString(",", "[", "]") { logRow(it) }

fun reportRows(vararg rows: String): List<ModerationReport> =
    RestJson.decodeFromString(ListSerializer(ModerationReport.serializer()), rows.joinToString(",", "[", "]"))

const val REPORT_OPEN = """{"reporter_username":"viewer","reason":"spam","created_at":"2026-11-29T09:00:00+00:00","reviewed_at":null}"""
const val REPORT_REVIEWED = """{"reporter_username":null,"reason":"hate speech","created_at":"2026-11-27T09:00:00+00:00","reviewed_at":"2026-11-28T10:00:00+00:00"}"""
