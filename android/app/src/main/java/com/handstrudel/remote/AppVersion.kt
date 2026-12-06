package com.handstrudel.remote

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Resolution"). Port of iOS `AppVersion` and
// `UpdateRequirement.init(current:minimum:recommended:)` in `Models/RemoteConfig.swift`.
// Pinned by `shared/remote-config/fixtures/versions.json`.

/**
 * `major.minor.patch`, up to three numeric parts, missing parts 0. Each part is 1 to 6 ASCII
 * digits; anything else (empty parts, letters, a fourth part) is not a version.
 */
data class AppVersion(val parts: List<Int>) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        for (index in 0 until minOf(parts.size, other.parts.size)) {
            val order = parts[index].compareTo(other.parts[index])
            if (order != 0) return order
        }
        return parts.size.compareTo(other.parts.size)
    }

    companion object {
        /** iOS `AppVersion.init?(_:)`. Null when [text] is not a version. */
        fun parse(text: String): AppVersion? {
            // Swift `split(separator: ".", omittingEmptySubsequences: false)`: empty pieces stay.
            val pieces = text.split(".")
            if (pieces.size !in 1..3) return null
            val parts = ArrayList<Int>(3)
            for (piece in pieces) {
                if (piece.length !in 1..6 || !piece.all { it in '0'..'9' }) return null
                parts += piece.toInt()
            }
            while (parts.size < 3) parts += 0
            return AppVersion(parts)
        }
    }
}

/**
 * iOS `UpdateRequirement(current:minimum:recommended:)`. A [current] version that does not parse
 * (a "dev" build) is never prompted. An unparseable [minimum] or [recommended] is ignored.
 */
fun updateRequirement(current: String, minimum: String?, recommended: String?): UpdateRequirement {
    val currentVersion = AppVersion.parse(current) ?: return UpdateRequirement.None
    val minimumVersion = minimum?.let(AppVersion::parse)
    if (minimum != null && minimumVersion != null && currentVersion < minimumVersion) {
        return UpdateRequirement.Required(minimum)
    }
    val recommendedVersion = recommended?.let(AppVersion::parse)
    if (recommended != null && recommendedVersion != null && currentVersion < recommendedVersion) {
        return UpdateRequirement.Recommended(recommended)
    }
    return UpdateRequirement.None
}
