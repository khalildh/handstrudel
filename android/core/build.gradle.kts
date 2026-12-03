import org.gradle.process.ExecOperations
import java.util.Properties
import javax.inject.Inject

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.handstrudel.core"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // UniFFI-generated Kotlin uses JNA. JNA needs the @aar variant on Android
    // (the plain jar has no JNI libs for Android targets).
    // 5.17.0: the first release whose libjnidispatch.so loads on 16 KB-page devices. 5.14/5.15
    // x86_64 have 4 KB LOAD alignment; 5.16 has 16 KB LOAD alignment but its RELRO ends 8 KB
    // into a segment, and Android 16's linker refuses it ("program alignment (8192)").
    implementation("net.java.dev.jna:jna:5.17.0@aar")
}

// ---------------------------------------------------------------------------
// Rust cross-compile glue
// ---------------------------------------------------------------------------
// Runs `cargo ndk` to build the Rust core for every Android ABI, then runs
// UniFFI's Kotlin bindgen. Outputs land under `build/generated/...` so the
// Android Gradle plugin can wire them as generated sources — that's what makes
// the downstream merge / packaging tasks invalidate properly when the Rust
// crate changes.

abstract class CargoNdkBuild @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {

    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val rustSources: org.gradle.api.file.ConfigurableFileTree

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val jniLibsOutDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val kotlinBindingsOutDir: org.gradle.api.file.DirectoryProperty

    @get:org.gradle.api.tasks.Internal
    abstract val rustCrateDir: org.gradle.api.file.DirectoryProperty

    /** The NDK cargo-ndk links with (see `findNdkDir` below). */
    @get:org.gradle.api.tasks.Internal
    abstract val ndkDir: org.gradle.api.provider.Property<String>

    /** PATH for the cargo invocations (see `rustToolPath` below). */
    @get:org.gradle.api.tasks.Internal
    abstract val toolPath: org.gradle.api.provider.Property<String>

    @TaskAction
    fun build() {
        val rustDir = rustCrateDir.get().asFile
        val jniOut = jniLibsOutDir.get().asFile
        val ktOut = kotlinBindingsOutDir.get().asFile

        jniOut.mkdirs()
        ktOut.mkdirs()

        val ndkHome = ndkDir.get()
        val extendedPath = toolPath.get()

        execOps.exec {
            workingDir = rustDir
            environment("ANDROID_NDK_HOME", ndkHome)
            environment("PATH", extendedPath)
            commandLine(
                "cargo", "ndk",
                "-t", "arm64-v8a",
                "-t", "armeabi-v7a",
                "-t", "x86_64",
                "-t", "x86",
                "-o", jniOut.absolutePath,
                "build", "--release"
            )
        }

        val soPath = jniOut.resolve("arm64-v8a/libhandstrudel_core.so")
        execOps.exec {
            workingDir = rustDir
            environment("PATH", extendedPath)
            commandLine(
                "cargo", "run", "--quiet", "-p", "handstrudel-core",
                "--bin", "uniffi-bindgen", "--",
                "generate",
                "--library", soPath.absolutePath,
                "--language", "kotlin",
                "--out-dir", ktOut.absolutePath
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Toolchain lookup
// ---------------------------------------------------------------------------
// Nothing here is tied to one machine: an explicit setting (environment
// variable or android/local.properties) comes first, then the places the tools
// are normally installed, including Homebrew's on a Mac.
//
//   NDK    ANDROID_NDK_HOME / ANDROID_NDK_ROOT, `ndk.dir` in local.properties,
//          /opt/homebrew/share/android-ndk, then the newest NDK under <sdk>/ndk
//          (sdk = `sdk.dir`, ANDROID_HOME or ANDROID_SDK_ROOT: the NDKs AGP uses)
//   cargo  `rust.bin.dir` in local.properties, $CARGO_HOME/bin, PATH,
//          ~/.cargo/bin, /opt/homebrew/opt/rustup/bin

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun findNdkDir(): String {
    val sdkDirs = listOfNotNull(
        localProperties.getProperty("sdk.dir"),
        System.getenv("ANDROID_HOME"),
        System.getenv("ANDROID_SDK_ROOT"),
    ).filter { it.isNotBlank() }
    // Side-by-side NDKs are named by version ("27.0.12077973"): newest first.
    val sdkNdks = sdkDirs.flatMap { sdk ->
        File(sdk, "ndk").listFiles { dir -> dir.isDirectory }.orEmpty()
            .sortedByDescending { dir -> dir.name.split('.').joinToString(".") { it.padStart(10, '0') } }
    }
    val candidates = listOfNotNull(
        System.getenv("ANDROID_NDK_HOME"),
        System.getenv("ANDROID_NDK_ROOT"),
        localProperties.getProperty("ndk.dir"),
    ).filter { it.isNotBlank() }.map(::File) +
        // `brew install --cask android-ndk`. Ahead of the SDK's own NDKs so a Mac that has
        // both keeps building the core with the NDK it always used.
        File("/opt/homebrew/share/android-ndk") +
        sdkNdks
    return candidates.firstOrNull { File(it, "toolchains").isDirectory }?.absolutePath
        ?: throw GradleException(
            "No Android NDK found for the Rust core. Install one with the SDK manager " +
                "(sdkmanager \"ndk;<version>\"), or set ANDROID_NDK_HOME or ndk.dir in " +
                "android/local.properties. Looked in: " + candidates.joinToString { it.path }
        )
}

fun rustToolPath(): String {
    val searchDirs = listOfNotNull(
        localProperties.getProperty("rust.bin.dir"),
        System.getenv("CARGO_HOME")?.let { "$it/bin" },
    ).filter { it.isNotBlank() } +
        (System.getenv("PATH") ?: "").split(File.pathSeparator).filter { it.isNotBlank() } +
        listOf(
            "${System.getProperty("user.home")}/.cargo/bin",   // rustup-init, and `cargo install cargo-ndk`
            "/opt/homebrew/opt/rustup/bin",                    // `brew install rustup` (keg-only, not on PATH)
        )
    // Cross-compiling needs the Android targets that rustup installs, so the cargo next to
    // `rustup` wins over a plain cargo that comes earlier on PATH (Homebrew's `rust` formula).
    val rustupDir = searchDirs.firstOrNull { File(it, "rustup").canExecute() }
    return (listOfNotNull(rustupDir) + searchDirs).distinct().joinToString(File.pathSeparator)
}

val rustCrateRoot = file("../../core")

val buildRustCore = tasks.register<CargoNdkBuild>("buildRustCore") {
    rustCrateDir.set(rustCrateRoot)
    // Track every file under `core/handstrudel-core/src/` and the Cargo manifests.
    // Excluding target/ avoids triggering rebuilds on cargo's own output.
    rustSources.setDir(rustCrateRoot)
    rustSources.include("Cargo.toml", "handstrudel-core/Cargo.toml", "handstrudel-core/src/**")
    jniLibsOutDir.set(layout.buildDirectory.dir("generated/jniLibs"))
    kotlinBindingsOutDir.set(layout.buildDirectory.dir("generated/uniffi-kotlin"))
    // Resolved only when the task runs, so a missing NDK does not break unrelated tasks.
    ndkDir.set(provider { findNdkDir() })
    toolPath.set(provider { rustToolPath() })
}

androidComponents {
    onVariants { variant ->
        // Wire the generated outputs directly to the variant's sources so the
        // merge/packaging tasks correctly depend on buildRustCore and invalidate
        // when its outputs change.
        variant.sources.jniLibs?.addGeneratedSourceDirectory(
            buildRustCore,
            CargoNdkBuild::jniLibsOutDir,
        )
        variant.sources.java?.addGeneratedSourceDirectory(
            buildRustCore,
            CargoNdkBuild::kotlinBindingsOutDir,
        )
    }
}
