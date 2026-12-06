package com.handstrudel.store

import com.handstrudel.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * The release guard in `android/app/build.gradle.kts` (the `store (release config)` block): which
 * tasks it stops when the upload key, the RevenueCat key, the Google client id or a Firebase
 * value is missing, and that the Firebase values it checks are the ones the app is built with.
 *
 * The task-name pattern and the Firebase list are read from the build script itself, so this
 * tests what Gradle uses. The task names below are AGP's for this module
 * (`./gradlew :app:tasks --all`).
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

    // ---- the Firebase values (push) -----------------------------------------------------

    /** The `FirebaseValue("FIELD", "property", "ENV")` entries of the script's `firebaseValues`. */
    private val firebaseValues: List<Triple<String, String, String>> =
        Regex("""FirebaseValue\("(\w+)", "([\w.]+)", "(\w+)"\)""").findAll(buildScript)
            .map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
            .toList()

    @Test fun theFourFirebaseValuesAndWhatSuppliesThem() {
        assertEquals(
            listOf(
                Triple("FIREBASE_PROJECT_ID", "handstrudel.firebaseProjectId", "FIREBASE_ANDROID_PROJECT_ID"),
                Triple("FIREBASE_APP_ID", "handstrudel.firebaseAppId", "FIREBASE_ANDROID_APP_ID"),
                Triple("FIREBASE_API_KEY", "handstrudel.firebaseApiKey", "FIREBASE_ANDROID_API_KEY"),
                Triple("FIREBASE_SENDER_ID", "handstrudel.firebaseSenderId", "FIREBASE_ANDROID_SENDER_ID"),
            ),
            firebaseValues,
        )
    }

    @Test fun everyFirebaseValueTheAppIsBuiltWithIsOnTheGuardsList() {
        // `PushConfig` needs all of them: one the guard did not know would ship a release without push.
        val built = BuildConfig::class.java.fields
            .filter { Modifier.isStatic(it.modifiers) && it.name.startsWith("FIREBASE_") }
            .map { it.name }
        assertEquals(firebaseValues.map { it.first }.sorted(), built.sorted())
    }

    @Test fun theGuardReadsTheFirebaseValuesTheWayTheBuildConfigFieldsAreFilled() {
        // One list and one lookup on both sides, so the guard cannot pass a value the app sees as empty.
        val lookup = """configValue(it.property, "", env = it.env)"""
        assertTrue("firebaseValues.forEach {" in buildScript)
        assertTrue("""buildConfigField("String", it.field, buildConfigString($lookup))""" in buildScript)
        assertTrue("firebaseValues.filter { $lookup.isEmpty() }" in buildScript)
        // Nothing fills a Firebase field outside the list.
        assertFalse(Regex("""buildConfigField\("String", "FIREBASE_""").containsMatchIn(buildScript))
    }
}
