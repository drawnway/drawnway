import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.drawnway"
    // The Compose libraries in use need the 37.2 platform to compile.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.drawnway"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        // Phones are arm64. x86_64 is for emulators on Intel machines. Nothing else is built.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        // Where the map comes from. A style URL is configuration, never logic: change it here
        // or per build type to point at another tile host.
        buildConfigField("String", "MAP_STYLE_DAY", "\"https://tiles.openfreemap.org/styles/liberty\"")
        buildConfigField("String", "MAP_STYLE_NIGHT", "\"https://tiles.openfreemap.org/styles/dark\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The language can be changed inside the app, so every language ships in every install.
    bundle {
        language {
            enableSplit = false
        }
    }

    androidResources {
        localeFilters += listOf("en", "pt-rBR", "es", "zh-rCN")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.maplibre)
    // The generated bindings call the Rust library through JNA.
    implementation(libs.jna) { artifact { type = "aar" } }

    testImplementation(libs.junit)
}

// The Rust core. Two tasks: one builds the native library for each Android ABI, the other
// generates the Kotlin that calls it. Both need `cargo` on the PATH, and the first needs
// `cargo-ndk` and ANDROID_NDK_HOME. Nothing they produce is committed.

val coreDir = rootProject.layout.projectDirectory.dir("../../core")
val coreSources = fileTree(coreDir) {
    include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "crates/**", "tools/uniffi-bindgen/**")
    exclude("**/target/**")
}

abstract class CargoNdkTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val workspace: DirectoryProperty

    @get:Input
    abstract val abis: ListProperty<String>

    @get:Input
    abstract val minSdk: Property<Int>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val command = mutableListOf("cargo", "ndk")
        abis.get().forEach { command += listOf("-t", it) }
        command += listOf(
            "--platform", minSdk.get().toString(),
            "-o", outputDir.get().asFile.absolutePath,
            "build", "--release", "--locked", "-p", "dw-ffi",
        )
        exec.exec {
            workingDir = workspace.get().asFile
            commandLine(command)
        }
    }
}

abstract class UniffiBindgenTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val workspace: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val root = workspace.get().asFile
        // The generator reads the interface out of a library built for this machine.
        exec.exec {
            workingDir = root
            commandLine("cargo", "build", "--locked", "-p", "dw-ffi")
        }
        val extension = if (System.getProperty("os.name").lowercase().contains("mac")) "dylib" else "so"
        val out = outputDir.get().asFile
        out.deleteRecursively()
        exec.exec {
            workingDir = root
            commandLine(
                "cargo", "run", "--locked", "-p", "uniffi-bindgen", "--",
                "generate", "target/debug/libdw_ffi.$extension",
                "--language", "kotlin", "--no-format", "--out-dir", out.absolutePath,
            )
        }
    }
}

val buildRustCore = tasks.register<CargoNdkTask>("buildRustCore") {
    group = "rust"
    description = "Builds the Rust core for each Android ABI."
    sources.from(coreSources)
    workspace.set(coreDir)
    // Both by default. `-Pdw.abis=x86_64` builds one, which is what CI and an Intel emulator need.
    abis.set(providers.gradleProperty("dw.abis").map { it.split(",") }.orElse(listOf("arm64-v8a", "x86_64")))
    minSdk.set(26)
}

val generateCoreBindings = tasks.register<UniffiBindgenTask>("generateCoreBindings") {
    group = "rust"
    description = "Generates the Kotlin bindings of the Rust core."
    sources.from(coreSources)
    workspace.set(coreDir)
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRustCore, CargoNdkTask::outputDir)
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateCoreBindings, UniffiBindgenTask::outputDir)
    }
}
