plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// ---------------------------------------------------------------------------
// Backend config → BuildConfig (integrator-owned; see docs/android-parity.md 3.0)
// ---------------------------------------------------------------------------
// One source of truth: the production values are parsed from the iOS
// SocialConfig.swift at configuration time, so nobody copies the Supabase key
// by hand. Gradle properties override them (local stacks). Values are never
// logged or printed.
val iosSocialConfig: String = rootProject.file("../ios/HandStrudel/HandStrudel/Social/SocialConfig.swift")
    .takeIf { it.isFile }?.readText() ?: ""

fun swiftConstant(name: String): String =
    Regex("""static\s+let\s+$name\s*=\s*"([^"]*)"""").find(iosSocialConfig)?.groupValues?.get(1) ?: ""

fun configValue(property: String, fallback: String, env: String? = null): String {
    val fromProperty = (project.findProperty(property) as String?)?.takeIf { it.isNotBlank() }
    val fromEnv = env?.let { System.getenv(it) }?.takeIf { it.isNotBlank() }
    return fromProperty ?: fromEnv ?: fallback
}

fun buildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/** The Play upload key as configured (store: signing config and release guard). Never printed. */
class UploadKey(val storeFile: String, val storePassword: String, val keyPassword: String) {
    val hasStoreFile: Boolean get() = storeFile.isNotEmpty() && File(storeFile).isFile
    val hasPasswords: Boolean get() = storePassword.isNotEmpty() && keyPassword.isNotEmpty()
    /** Signing is only set up with the whole key; half of one would fail at the end of the build. */
    val isComplete: Boolean get() = hasStoreFile && hasPasswords
}

val uploadKey = UploadKey(
    // Resolved against the app module, like `file(...)`.
    storeFile = configValue("handstrudel.uploadStoreFile", "", env = "HANDSTRUDEL_UPLOAD_STORE_FILE")
        .let { if (it.isEmpty()) it else file(it).path },
    storePassword = configValue("handstrudel.uploadStorePassword", "", env = "HANDSTRUDEL_UPLOAD_STORE_PASSWORD"),
    keyPassword = configValue("handstrudel.uploadKeyPassword", "", env = "HANDSTRUDEL_UPLOAD_KEY_PASSWORD"),
)

/**
 * One of the four Firebase values push needs (docs/android-1.0.2-parity.md 2.5): the BuildConfig
 * field the app reads, and the Gradle property or environment variable that supplies it.
 */
class FirebaseValue(val field: String, val property: String, val env: String)

/** The one list of them: the BuildConfig fields and the release guard are both made from it. */
val firebaseValues = listOf(
    FirebaseValue("FIREBASE_PROJECT_ID", "handstrudel.firebaseProjectId", "FIREBASE_ANDROID_PROJECT_ID"),
    FirebaseValue("FIREBASE_APP_ID", "handstrudel.firebaseAppId", "FIREBASE_ANDROID_APP_ID"),
    FirebaseValue("FIREBASE_API_KEY", "handstrudel.firebaseApiKey", "FIREBASE_ANDROID_API_KEY"),
    FirebaseValue("FIREBASE_SENDER_ID", "handstrudel.firebaseSenderId", "FIREBASE_ANDROID_SENDER_ID"),
)

android {
    namespace = "com.handstrudel"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.handstrudel.app"
        // 29: AudioPlaybackCaptureConfiguration (app-audio recording/loops) and
        // scoped MediaStore writes without storage permission.
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "SUPABASE_URL",
            buildConfigString(configValue("handstrudel.supabaseUrl", swiftConstant("productionURL"))))
        buildConfigField("String", "SUPABASE_ANON_KEY",
            buildConfigString(configValue("handstrudel.supabaseAnonKey", swiftConstant("productionAnonKey"))))
        buildConfigField("String", "MEDIA_BASE_URL",
            buildConfigString(configValue("handstrudel.mediaBaseUrl", swiftConstant("productionMediaBase"))))
        buildConfigField("String", "CLIP_MEDIA_BASE_URL",
            buildConfigString(configValue("handstrudel.clipMediaBaseUrl", swiftConstant("productionClipMediaBase"))))
        buildConfigField("String", "REVENUECAT_API_KEY",
            buildConfigString(configValue("handstrudel.revenuecatApiKey", "", env = "REVENUECAT_ANDROID_API_KEY")))
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID",
            buildConfigString(configValue("handstrudel.googleWebClientId", "")))

        // --- platform (firebase config) ---
        // Push (docs/android-1.0.2-parity.md 2.5, 3.4). No google-services plugin and no
        // google-services.json: the four values (`firebaseValues`, above) come from Gradle
        // properties or the environment and default to empty. With any of them empty the app
        // never initialises Firebase, and a release task stops at the release guard below.
        firebaseValues.forEach {
            buildConfigField("String", it.field, buildConfigString(configValue(it.property, "", env = it.env)))
        }
        // --- end platform (firebase config) ---

        // Build the TinySoundFont JNI wrapper (`libhandstrudel_tsf.so`) for
        // every ABI we ship. The .cpp lives in src/main/cpp and shares the
        // abiFilters declared in the `ndk { ... }` block above with the Rust
        // core's jniLibs.
        externalNativeBuild {
            cmake { cppFlags += listOf("-std=c++17") }
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Play upload key (docs/android-play-release.md). Nothing is committed: the owner sets
    // these in ~/.gradle/gradle.properties or the environment. A release task fails without
    // them (the store's release guard, below); with -Phandstrudel.allowIncompleteRelease=true
    // the release APK/AAB is built unsigned, to be signed with apksigner/jarsigner.
    val uploadSigning = uploadKey.isComplete
    if (uploadSigning) {
        signingConfigs {
            create("upload") {
                storeFile = file(uploadKey.storeFile)
                storePassword = uploadKey.storePassword
                keyAlias = configValue("handstrudel.uploadKeyAlias", "upload", env = "HANDSTRUDEL_UPLOAD_KEY_ALIAS")
                keyPassword = uploadKey.keyPassword
            }
        }
    }

    buildTypes {
        release {
            if (uploadSigning) signingConfig = signingConfigs.getByName("upload")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // JVM unit tests run against android.jar stubs; never load the :core .so.
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/io.netty.versions.properties")
        }
    }
}

// ---------------------------------------------------------------------------
// Workstream-owned Gradle tasks go in their own marked blocks.
// ---------------------------------------------------------------------------

// --- store (release config) ---
// Owner: store (docs/android-1.0.2-parity.md 2.1, docs/android-play-release.md 1).
//
// The release guard. A release built without its upload key, its RevenueCat key, its Google
// client id or its Firebase values looks like any other build and cannot be shipped: it is
// unsigned, its store sells nothing, it has no Google sign-in, or it never gets a push. So a
// task that produces a release APK or AAB fails before anything is built and names what is
// missing and the property that supplies it.
// `-Phandstrudel.allowIncompleteRelease=true` builds anyway, with one warning per missing item.
//
// Debug builds, unit tests (testReleaseUnitTest too), lint and :core never trip it: only the
// tasks named below do. Names are printed, values never.
val allowIncompleteRelease: Boolean =
    (findProperty("handstrudel.allowIncompleteRelease") as String?)?.trim().equals("true", ignoreCase = true)

/**
 * assembleRelease, bundleRelease, installRelease, packageRelease, packageReleaseBundle (and the
 * same with a flavor in the name). Not assembleReleaseUnitTest, bundleReleaseClassesToCompileJar,
 * packageReleaseResources and the like, which unit tests and lint of the release variant run.
 */
val releaseArtifactTask = Regex("""(assemble|bundle|install)\w*Release|package\w*Release(Bundle)?""")

/** What a shippable release still lacks, each with how to supply it. */
fun missingReleaseConfig(): List<String> = buildList {
    when {
        !uploadKey.hasStoreFile -> add(
            "the upload keystore: set handstrudel.uploadStoreFile (or env HANDSTRUDEL_UPLOAD_STORE_FILE) " +
                "to the keystore file. Without it the release is unsigned.",
        )
        !uploadKey.hasPasswords -> add(
            "the upload keystore's passwords: set handstrudel.uploadStorePassword and handstrudel.uploadKeyPassword " +
                "(or env HANDSTRUDEL_UPLOAD_STORE_PASSWORD, HANDSTRUDEL_UPLOAD_KEY_PASSWORD). Without them the release is unsigned.",
        )
    }
    if (configValue("handstrudel.revenuecatApiKey", "", env = "REVENUECAT_ANDROID_API_KEY").isEmpty()) {
        add(
            "the RevenueCat key: set handstrudel.revenuecatApiKey (or env REVENUECAT_ANDROID_API_KEY). " +
                "Without it the store says \"Purchases unavailable\" and nothing can be bought.",
        )
    }
    if (configValue("handstrudel.googleWebClientId", "").isEmpty()) {
        add(
            "the Google client id: set handstrudel.googleWebClientId. " +
                "Without it the Google sign-in button is hidden.",
        )
    }
    // Push needs all four (PushConfig.isConfigured): one missing value switches it off entirely.
    val missingFirebase = firebaseValues.filter { configValue(it.property, "", env = it.env).isEmpty() }
    if (missingFirebase.isNotEmpty()) {
        add(
            "the Firebase values for push: set " +
                missingFirebase.joinToString(", ") { "${it.property} (or env ${it.env})" } +
                ". Without all four the app never registers for push notifications and the Account menu has no Notifications row.",
        )
    }
}

gradle.taskGraph.whenReady {
    val releaseTasks = allTasks.filter { it.project == project && releaseArtifactTask.matches(it.name) }
    if (releaseTasks.isEmpty()) return@whenReady
    val missing = missingReleaseConfig()
    if (missing.isEmpty()) return@whenReady
    if (allowIncompleteRelease) {
        missing.forEach { logger.warn("WARNING: incomplete HandStrudel release, missing $it") }
        return@whenReady
    }
    throw GradleException(
        buildString {
            // The task that was asked for comes after the packaging task it depends on.
            appendLine("This HandStrudel release build (${releaseTasks.last().path}) is missing:")
            missing.forEach { appendLine("  - $it") }
            appendLine("Set them in ~/.gradle/gradle.properties, with -P, or in the environment (docs/android-play-release.md).")
            append("To build an incomplete release anyway, add -Phandstrudel.allowIncompleteRelease=true")
        },
    )
}
// --- end store (release config) ---

// --- engine (assets) ---
// The Strudel engine (HTML, bundle, sampled instruments) is the iOS one, copied
// at build time into generated assets under `strudel/` (served to the WebView
// by StrudelAssets). Nothing is duplicated in git. The bundle is rebuilt with
// `node ios/bundle-strudel.mjs` only if it is missing.
val iosResources = rootProject.file("../ios/HandStrudel/HandStrudel/Resources")
val strudelAssetsOut = layout.buildDirectory.dir("generated/assets/strudel")
val generateStrudelAssets by tasks.registering(Copy::class) {
    description = "Copies the iOS Strudel engine and instrument samples into Android assets."
    doFirst {
        if (!File(iosResources, "strudel-bundle.js").isFile) {
            val iosDir = rootProject.file("../ios")
            val proc = ProcessBuilder("node", "bundle-strudel.mjs").directory(iosDir).inheritIO().start()
            check(proc.waitFor() == 0) { "node ios/bundle-strudel.mjs failed" }
        }
    }
    from(iosResources) {
        include("strudel-engine.html", "strudel-bundle.js", "instrument-samples/**")
    }
    into(strudelAssetsOut.map { it.dir("strudel") })
}
android.sourceSets.getByName("main").assets.srcDir(strudelAssetsOut)
tasks.named("preBuild") { dependsOn(generateStrudelAssets) }
// --- end engine (assets) ---

// --- instruments (assets) ---
// Owner: format (docs/android-1.0.3-parity.md 3.11). The starter instruments are the files of
// shared/instruments/library, the same ones iOS bundles, copied at build time into generated
// assets under `instruments/library/` (read by InstrumentLibrary.install). Nothing is
// duplicated in git.
val instrumentLibrary = rootProject.file("../shared/instruments/library")
val instrumentAssetsOut = layout.buildDirectory.dir("generated/assets/instruments")
val generateInstrumentAssets by tasks.registering(Copy::class) {
    description = "Copies the shared instrument library into Android assets."
    from(instrumentLibrary) { include("*.json") }
    into(instrumentAssetsOut.map { it.dir("instruments/library") })
}
android.sourceSets.getByName("main").assets.srcDir(instrumentAssetsOut)
tasks.named("preBuild") { dependsOn(generateInstrumentAssets) }
// --- end instruments (assets) ---

dependencies {
    // --- integrator ---
    // Shared music logic compiled from Rust via UniFFI.
    implementation(project(":core"))

    // Compose
    val composeBom = platform("androidx.compose:compose-bom:2024.10.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    // CameraX
    val cameraVersion = "1.4.0"
    implementation("androidx.camera:camera-core:$cameraVersion")
    implementation("androidx.camera:camera-camera2:$cameraVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraVersion")
    implementation("androidx.camera:camera-view:$cameraVersion")

    // MediaPipe hand landmarks
    // 0.10.26.1: the oldest release whose native library is linked for 16 KB pages
    // (LOAD alignment 0x4000; 0.10.18-0.10.21 are 0x1000). 0.10.26 has the same
    // alignment but ships arm64-v8a only; .1 restores armeabi-v7a.
    implementation("com.google.mediapipe:tasks-vision:0.10.26.1")

    // Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // JVM unit tests (AT/). Pure Kotlin only: never load the :core .so here.
    testImplementation("junit:junit:4.13.2")
    // Instrumented tests (src/androidTest): the real hand pipeline on a device/emulator.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")
    // --- end integrator ---

    // The versions below were resolved and compiled together against
    // Kotlin 2.0.21 / AGP 8.7.0 in Phase 0. Each WS edits only its own block.

    // --- shell ---
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("com.google.android.play:review-ktx:2.0.2")
    implementation("androidx.browser:browser:1.8.0")
    // --- end shell ---

    // --- engine ---
    implementation("androidx.webkit:webkit:1.12.1")
    // --- end engine ---

    // --- studio-ui ---
    implementation("androidx.compose.material:material-icons-extended")
    // --- end studio-ui ---

    // --- capture ---
    // Media3 1.5.1: Transformer.Builder.setPortraitEncodingEnabled (posts and trimmed or
    // half-speed exports are encoded upright, like iOS). Pure Java, so the Kotlin 2.0.21 pin is
    // unaffected. Gradle resolves social's 1.4.1 media3 lines up to this version; the constraint
    // keeps datasource-okhttp (declared only there) on the same release, as Media3 requires.
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    constraints {
        implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    }
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    // --- end capture ---

    // --- social ---
    // supabase-kt 3.0.2 is the newest release built with Kotlin 2.0.21 (3.0.3+ needs 2.1).
    implementation(platform("io.github.jan-tennert.supabase:bom:3.0.2"))
    implementation("io.github.jan-tennert.supabase:auth-kt")
    implementation("io.github.jan-tennert.supabase:postgrest-kt")
    implementation("io.github.jan-tennert.supabase:functions-kt")
    implementation("io.ktor:ktor-client-okhttp:3.0.1")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // PostgREST/Functions transport (SupabaseRest) and ExoPlayer's data source share one client.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // --- end social ---

    // --- store ---
    // The store screen is our own (ui/store/StoreScreen.kt), so RevenueCat's paywall UI
    // (purchases-ui) is not needed.
    implementation("com.revenuecat.purchases:purchases:8.10.8")
    // --- end store ---

    // 1.0.2 workstreams (docs/android-1.0.2-parity.md 3.4). stage, discovery and growth need
    // no new library: Media3, Coil, OkHttp and kotlinx-serialization are declared above.

    // --- platform ---
    // FCM push (#111). Declared without the google-services plugin: FirebaseBootstrap
    // builds FirebaseOptions from the BuildConfig fields above, and the manifest removes
    // FirebaseInitProvider, so nothing initialises unless all four values are set.
    implementation("com.google.firebase:firebase-messaging:24.1.0")
    // --- end platform ---
}
