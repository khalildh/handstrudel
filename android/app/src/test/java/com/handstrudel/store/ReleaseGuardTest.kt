package com.handstrudel.store

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The release guard in `android/app/build.gradle.kts` (the `store (release config)` block): which
 * tasks it stops when the upload key, the RevenueCat key or the Google client id is missing.
 *
 * The task-name pattern is read from the build script itself, so this tests the pattern Gradle
 * uses. The task names below are AGP's for this module (`./gradlew :app:tasks --all`).
 * What the guard does once a task matched (the message, the allow flag) is not covered here: that
 * was checked by running the release tasks by hand.
 */
class ReleaseGuardTest {

    /** Gradle runs unit tests with the module directory (`android/app`) as the working directory. */
    private val buildScript: String = listOf("build.gradle.kts", "app/build.gradle.kts", "android/app/build.gradle.kts")
        .map(::File)
        .firstOrNull { it.isFile && "releaseArtifactTask" in it.readText() }
        ?.readText()
        ?: error("android/app/build.gradle.kts with the release guard was not found from ${File("").absolutePath}")

    private val releaseArtifactTask: Regex =
        Regex("val releaseArtifactTask = Regex\\(\"\"\"(.+?)\"\"\"\\)").find(buildScript)?.groupValues?.get(1)?.let(::Regex)
            ?: error("`val releaseArtifactTask = Regex(\"\"\"...\"\"\")` is no longer in android/app/build.gradle.kts")

    private fun isGuarded(task: String) = releaseArtifactTask.matches(task)

    @Test fun theGuardMatchesWholeTaskNamesOfThisModule() {
        // This test assumes both: a whole-name match, and only tasks of :app.
        assertTrue("it.project == project && releaseArtifactTask.matches(it.name)" in buildScript)
    }

    @Test fun tasksThatProduceAReleaseApkOrBundleAreGuarded() {
        val guarded = listOf(
            "assembleRelease", "bundleRelease", "installRelease",
            // What the three above run to build the file.
            "packageRelease", "packageReleaseBundle",
        )
        guarded.forEach { assertTrue(it, isGuarded(it)) }
    }

    @Test fun aFlavorInTheNameIsStillGuarded() {
        listOf("assemblePlayRelease", "bundlePlayRelease", "installPlayRelease", "packagePlayRelease", "packagePlayReleaseBundle")
            .forEach { assertTrue(it, isGuarded(it)) }
    }

    @Test fun unitTestsAndLintOfTheReleaseVariantAreNotGuarded() {
        val free = listOf(
            "testReleaseUnitTest", "compileReleaseUnitTestKotlin", "assembleReleaseUnitTest",
            "lintRelease", "lintVitalRelease", "lintAnalyzeRelease", "lintReportRelease", "lintVitalAnalyzeRelease",
            // Release-variant tasks those depend on, whose names start like the guarded ones.
            "bundleReleaseClassesToCompileJar", "bundleReleaseClassesToRuntimeJar",
            "packageReleaseResources", "packageReleaseUnitTestForUnitTest",
            "compileReleaseKotlin", "mergeReleaseResources", "processReleaseManifest", "minifyReleaseWithR8",
            "uninstallRelease",
        )
        free.forEach { assertFalse(it, isGuarded(it)) }
    }

    @Test fun debugAndVariantlessTasksAreNotGuarded() {
        val free = listOf(
            "assembleDebug", "bundleDebug", "installDebug", "packageDebug", "packageDebugBundle",
            "testDebugUnitTest", "assembleDebugUnitTest", "assembleDebugAndroidTest", "lintDebug",
            "test", "lint", "check", "clean", "preBuild", "generateStrudelAssets",
            // The rule is about the name ending in the variant, not about containing a word.
            "Release", "release", "assemblerelease", "preReleaseBuild",
        )
        free.forEach { assertFalse(it, isGuarded(it)) }
    }
}
