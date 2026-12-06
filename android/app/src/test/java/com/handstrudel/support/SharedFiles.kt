package com.handstrudel.support

import java.io.File

// Test support for 1.0.3 (docs/android-1.0.3-parity.md 3.12). Created by the seams commit and
// frozen: every workstream reads the repo's shared fixtures through it and nobody edits it.

/**
 * Files of the repository, for tests that must pass the same fixtures as iOS and the backend
 * (`shared/instruments`, `shared/remote-config`). Fixtures are always read from the repo
 * through this; no test keeps its own copy.
 *
 * Unit tests run with `android/app` as the working directory, so the root is found by walking
 * up from there.
 */
object SharedFiles {
    /** The repo root: the first directory at or above `user.dir` that contains `shared/instruments`. */
    val repoRoot: File by lazy {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var dir: File? = start
        while (dir != null && !File(dir, "shared/instruments").isDirectory) dir = dir.parentFile
        checkNotNull(dir) { "Could not find shared/instruments above $start" }
    }

    /** A file by its path from the repo root, for example `shared/remote-config/keys.json`. Fails when it is missing. */
    fun file(relative: String): File =
        File(repoRoot, relative).also { check(it.isFile) { "Missing repo file: $relative" } }

    /** `shared/instruments/fixtures`, every `.json` file, sorted by name. */
    fun instrumentFixtures(): List<File> = jsonFiles("shared/instruments/fixtures")

    /** `shared/instruments/library`, every `.json` file, sorted by name. */
    fun instrumentLibrary(): List<File> = jsonFiles("shared/instruments/library")

    private fun jsonFiles(relative: String): List<File> {
        val directory = File(repoRoot, relative)
        check(directory.isDirectory) { "Missing repo directory: $relative" }
        return directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
    }
}
