import org.gradle.process.ExecOperations
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

val appMinSdk = 26

// Raised by release-please with each release, by way of the comment beside it.
val appVersionName = "0.1.0" // x-release-please-version

/** Grows with every release: 1.2.3 is 10203. Minor and patch stay under 100. */
val appVersionCode = appVersionName.substringBefore('-').split('.').fold(0) { code, part -> code * 100 + part.toInt() }

// The commit built, for bug reports. A source archive, or a machine without git, has none.
val gitCommit: String =
    runCatching {
        providers
            .exec {
                commandLine("git", "rev-parse", "--short", "HEAD")
                isIgnoreExitValue = true
            }.standardOutput.asText
            .get()
            .trim()
    }.getOrDefault("").ifEmpty { "unknown" }

android {
    namespace = "app.drawnway"
    // The Compose libraries in use need the 37.2 platform to compile.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // The NDK that builds the core also strips the libraries. Without it the routing engine would
    // ship with its debug symbols, 130 MB for each processor. The plugin wants the version too.
    System.getenv("ANDROID_NDK_HOME")?.let { home ->
        val about = Properties().apply { file("$home/source.properties").inputStream().use(::load) }
        ndkPath = home
        ndkVersion = about.getProperty("Pkg.Revision")
    }

    defaultConfig {
        applicationId = "app.drawnway"
        minSdk = appMinSdk
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")

        // Phones are arm64. x86_64 is for emulators on Intel machines. Nothing else is built.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        // Build types can also point either style at an HTTPS endpoint.
        buildConfigField("String", "MAP_STYLE_DAY", "\"asset://styles/driving-day.json\"")
        buildConfigField("String", "MAP_STYLE_NIGHT", "\"asset://styles/driving-night.json\"")
        // Free public services, each used within its terms: one request at a time, at most one
        // a second, only when the driver asks. A fork with many users should run its own.
        buildConfigField("String", "PLACE_SEARCH_URL", "\"https://photon.komoot.io/api/\"")
        buildConfigField("String", "ROAD_ROUTE_URL", "\"https://valhalla1.openstreetmap.de/route\"")
        buildConfigField("String", "FORECAST_URL", "\"https://api.open-meteo.com/v1/forecast\"")
        // Official weather warnings, free and with no key: the United States and Brazil.
        buildConfigField("String", "WARNINGS_NWS_URL", "\"https://api.weather.gov/alerts/active?point=\"")
        buildConfigField("String", "WARNINGS_INMET_URL", "\"https://apiprevmet3.inmet.gov.br/avisos/ativos\"")
        // Cameras and traffic lights of the world, written every week by drawnway/roadside-data.
        buildConfigField("String", "ROADSIDE_DATA_URL", "\"https://drawnway.github.io/roadside-data/v1/7/\"")
        // Roads of the world that close at some hours, written every week by drawnway/roadside-data.
        buildConfigField("String", "CLOSED_ROADS_URL", "\"https://drawnway.github.io/roadside-data/v1/closed/\"")
        buildConfigField("String", "FLOOD_URL", "\"https://drawnway.github.io/roadside-data/v1/flood/\"")
        // Plate driving restrictions of the world, published by drawnway/roadside-data. Asked
        // for only when the driver typed a plate.
        buildConfigField("String", "RESTRICTIONS_URL", "\"https://drawnway.github.io/roadside-data/v1/restrictions.json\"")
        // The regions that can be kept on the device whole, written by drawnway/roadside-data: the
        // list, and the address the files it names are under.
        buildConfigField("String", "REGION_LIST_URL", "\"https://drawnway.github.io/roadside-data/v1/regions.json\"")
        buildConfigField("String", "REGION_FILES_URL", "\"https://github.com/drawnway/roadside-data/releases/download/\"")
        // As both map styles name them. Kept with a region, so its map is drawn with no network.
        buildConfigField("String", "MAP_TILES_URL", "\"https://tiles.openfreemap.org/planet\"")
        buildConfigField("String", "MAP_LETTERS_URL", "\"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf\"")
        // Free public map services, the preferred one first. One that is down is rested and the next is asked.
        buildConfigField(
            "String",
            "ROAD_POINTS_URLS",
            "\"https://overpass.private.coffee/api/interpreter,https://overpass.openstreetmap.fr/api/interpreter\"",
        )
    }

    buildTypes {
        debug {
            // Stretched and right-to-left stand-in languages, to find text that is cut or not translated.
            isPseudoLocalesEnabled = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The released code, installable beside the app and open to the profilers: performance is measured on it.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            applicationIdSuffix = ".benchmark"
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

    lint {
        // MapLibre brings Timber's lint check with it, but the app has no Timber: it logs with
        // android.util.Log, which is what the check would flag in every line.
        disable += "LogNotTimber"
        // It asks the network for the newest version of each library, which took over half a minute
        // on a machine that had not asked yet. Dependabot tells the same, once a week.
        disable += "GradleDependency"
    }

    androidResources {
        localeFilters += listOf("en", "pt-rBR", "es", "zh-rCN")
        // The stand-in languages of the debug build. A release build has nothing under them.
        localeFilters += setOf("en-rXA", "ar-rXB")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.maplibre)
    // The map SDK makes its requests with OkHttp. The app hands it a client that counts them,
    // in the same version the SDK ships with.
    implementation(libs.okhttp)
    // Brings regions in the background: waits for Wi-Fi, goes on after a cut, outlives the app.
    implementation(libs.androidx.work)
    // The router the public servers run, for routes with no network.
    implementation(libs.valhalla)
    // The generated bindings call the Rust library through JNA.
    implementation(libs.jna) { artifact { type = "aar" } }

    testImplementation(libs.junit)
    // The unit tests call the core too. The same library as above, with the native part for a computer.
    testImplementation(libs.jna)
    testImplementation(libs.archunit)
    // Use the Gson version already selected by the map SDK.
    testImplementation(libs.gson)
    testImplementation(libs.kotlinx.coroutines.test)
}

// The Rust core. Two tasks: one builds the native library for each Android ABI, the other
// generates the Kotlin that calls it. Both need `cargo` on the PATH, and the first needs
// `cargo-ndk` and ANDROID_NDK_HOME. Nothing they produce is committed.

val coreDir = rootProject.layout.projectDirectory.dir("../../core")
val coreSources =
    fileTree(coreDir) {
        include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "crates/**", "tools/uniffi-bindgen/**")
        exclude("**/target/**")
    }

abstract class CargoNdkTask
    @Inject
    constructor(
        private val exec: ExecOperations,
    ) : DefaultTask() {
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
            command +=
                listOf(
                    "--platform",
                    minSdk.get().toString(),
                    "-o",
                    outputDir.get().asFile.absolutePath,
                    "build",
                    "--release",
                    "--locked",
                    "-p",
                    "dw-ffi",
                )
            exec.exec {
                workingDir = workspace.get().asFile
                commandLine(command)
            }
        }
    }

abstract class UniffiBindgenTask
    @Inject
    constructor(
        private val exec: ExecOperations,
    ) : DefaultTask() {
        @get:InputFiles
        @get:PathSensitive(PathSensitivity.RELATIVE)
        abstract val sources: ConfigurableFileCollection

        @get:Internal
        abstract val workspace: DirectoryProperty

        @get:OutputDirectory
        abstract val outputDir: DirectoryProperty

        /** The library the bindings were read from, for the unit tests to call the core with. */
        @get:OutputDirectory
        abstract val libraryDir: DirectoryProperty

        @TaskAction
        fun generate() {
            val root = workspace.get().asFile
            // The generator reads the interface out of a library built for this machine.
            exec.exec {
                workingDir = root
                commandLine("cargo", "build", "--locked", "-p", "dw-ffi")
            }
            val extension = if (System.getProperty("os.name").lowercase().contains("mac")) "dylib" else "so"
            val library = root.resolve("target/debug/libdw_ffi.$extension")
            library.copyTo(libraryDir.get().asFile.resolve(library.name), overwrite = true)
            val out = outputDir.get().asFile
            out.deleteRecursively()
            exec.exec {
                workingDir = root
                commandLine(
                    "cargo",
                    "run",
                    "--locked",
                    "-p",
                    "uniffi-bindgen",
                    "--",
                    "generate",
                    "target/debug/libdw_ffi.$extension",
                    "--language",
                    "kotlin",
                    "--no-format",
                    "--out-dir",
                    out.absolutePath,
                )
            }
        }
    }

val buildRustCore =
    tasks.register<CargoNdkTask>("buildRustCore") {
        group = "rust"
        description = "Builds the Rust core for each Android ABI."
        sources.from(coreSources)
        workspace.set(coreDir)
        // Both by default. `-Pdw.abis=x86_64` builds one, which is what CI and an Intel emulator need.
        abis
            .set(
                providers
                    .gradleProperty("dw.abis")
                    .map { value -> value.split(",").map(String::trim).filter(String::isNotEmpty) }
                    .orElse(listOf("arm64-v8a", "x86_64")),
            )
        minSdk.set(appMinSdk)
    }

val generateCoreBindings =
    tasks.register<UniffiBindgenTask>("generateCoreBindings") {
        group = "rust"
        description = "Generates the Kotlin bindings of the Rust core."
        sources.from(coreSources)
        workspace.set(coreDir)
        libraryDir.set(layout.buildDirectory.dir("core-host"))
    }

// The classes of the generated bindings are plain data holders that nothing mutates, but
// their properties are `var`, so the compiler would call them unstable and recompose every
// composable that takes one on each GPS fix. A config file states the promise once, which
// also covers `DriveState`, `NextTurn` and every list of them, where an @Immutable wrapper
// would only cover the route line.
composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

ktlint {
    version.set(libs.versions.ktlint)
    android.set(true)
    filter {
        exclude { it.file.path.contains("/build/") }
    }
}

// The plugin only warns when it cannot strip, and the app would grow by hundreds of megabytes.
tasks.matching { it.name.startsWith("strip") && it.name.endsWith("DebugSymbols") }.configureEach {
    val stripped = outputs.files
    val limit = 40L * 1024 * 1024
    doLast {
        val heavy = stripped.asFileTree.filter { it.extension == "so" && it.length() > limit }
        if (!heavy.isEmpty) throw GradleException("Libraries with their debug symbols left in: ${heavy.map { it.name }}")
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(layout.projectDirectory.file("../config/detekt/detekt.yml"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildRustCore, CargoNdkTask::outputDir)
        variant.sources.kotlin?.addGeneratedSourceDirectory(generateCoreBindings, UniffiBindgenTask::outputDir)
    }
}

/**
 * Libraries that report to their maker what the app or its user does: analytics, advertising,
 * attribution and hosted crash reporting. Drawnway ships none, also not through another library.
 */
val phoneHomeGroups =
    listOf(
        "com.google.firebase",
        "com.google.android.gms",
        "com.google.android.datatransport",
        "com.google.ads",
        "com.facebook.android",
        "com.crashlytics",
        "io.sentry",
        "com.bugsnag",
        "com.datadoghq",
        "com.newrelic",
        "com.instabug",
        "com.microsoft.appcenter",
        "com.mixpanel",
        "com.amplitude",
        "com.segment",
        "com.appsflyer",
        "com.adjust",
        "io.branch",
        "com.onesignal",
        "com.flurry",
        "com.applovin",
        "com.unity3d.ads",
        "com.mapbox.mapboxsdk",
        "com.mapbox.common",
    )

// CopiedLimitsTest reads the limits where they are written, in the sources of the core and of the app.
tasks.withType<Test>().configureEach {
    inputs.files(coreSources).withPropertyName("coreSources").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("drawnway.core", coreDir.dir("crates").asFile.path)
    val host = generateCoreBindings.flatMap { it.libraryDir }
    inputs.dir(host).withPropertyName("coreLibrary").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty(
        "jna.library.path",
        layout.buildDirectory
            .dir("core-host")
            .get()
            .asFile.path,
    )
    systemProperty(
        "drawnway.sources",
        layout.projectDirectory
            .dir("src/main/kotlin/app/drawnway")
            .asFile.path,
    )
}

// Fails the build when one of them is in what the released app carries, however it got there.
tasks.register("checkNoPhoneHome") {
    group = "verification"
    description = "Fails when the released app would carry a library that reports to its maker."
    val root = configurations.named("releaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent }
    // Read here, not in the action: the action is kept by the configuration cache, the script is not.
    val unwanted = phoneHomeGroups.toList()
    doLast {
        val found = sortedSetOf<String>()
        val seen = hashSetOf<Any>()
        val queue = ArrayDeque<org.gradle.api.artifacts.result.ResolvedComponentResult>()
        queue.add(root.get())
        while (queue.isNotEmpty()) {
            val component = queue.removeFirst()
            if (!seen.add(component.id)) continue
            val module = component.moduleVersion
            if (module != null &&
                unwanted.any { module.group == it || module.group.startsWith("$it.") }
            ) {
                found.add("${module.group}:${module.name}:${module.version}")
            }
            component.dependencies
                .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                .forEach { queue.add(it.selected) }
        }
        if (found.isNotEmpty()) {
            throw GradleException("Libraries that report to their maker are not shipped:\n" + found.joinToString("\n"))
        }
    }
}
