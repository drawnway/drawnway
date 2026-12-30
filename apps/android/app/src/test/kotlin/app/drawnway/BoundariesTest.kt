package app.drawnway

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.Assert.assertEquals
import org.junit.Test

private const val APP = "app.drawnway"

/**
 * Which part of the app may use which. It reads the compiled classes, so what counts is what the code
 * uses and not what it imports. A file is named in a rule only when it is there to join two parts.
 */
class BoundariesTest {
    @Test
    fun onlyTheScreensDrawTheMap() = onlyIn("org.maplibre", listOf("ui"), "OfflineMaps.kt", "KeptList.kt")

    @Test
    fun onlyThePhoneRouterKnowsTheRoutingEngine() = onlyIn("com.valhalla", emptyList(), "PhoneRouter.kt")

    @Test
    fun onlyTheBindingsOfTheCoreCallNativeCode() = onlyIn("com.sun.jna", listOf("core"))

    @Test
    fun onlyTheCarScreensUseTheCarLibrary() = onlyIn("androidx.car.app", listOf("car"), "NavigationNotification.kt")

    @Test
    fun onlyTheNavigationPartSpeaks() = onlyIn("android.speech.tts", listOf("nav"), "MainActivity.kt")

    @Test
    fun onlyTheScreensUseCompose() = onlyIn("androidx.compose", listOf("ui", "car"), *COMPOSE_FILES)

    @Test
    fun positionsVoiceAndRegionsDoNotKnowTheScreens() =
        noClasses()
            .that()
            .resideInAnyPackage("$APP.nav..", "$APP.voice..", "$APP.region..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$APP.ui..", "$APP.car..")
            .check(classes)

    @Test
    fun theScreensAreGivenWhatToDoAndDoNotKnowTheTrip() {
        // By file, so that a function written beside the class counts as well.
        val owners = predicate("the trip or the car") { it.packageName.isIn("$APP.car") || it.isWrittenIn(TRIP_FILES) }
        noClasses()
            .that()
            .resideInAPackage("$APP.ui..")
            .should()
            .dependOnClassesThat(owners)
            .check(classes)
    }

    @Test
    fun onlyNamedFilesOutsideTheScreensUseThem() = onlyIn("$APP.ui", listOf("ui", "car"), *SCREEN_FILES)

    /** A name that is no file any more would hide the next class that takes it. */
    @Test
    fun everyFileNamedHereIsThere() {
        val named = COMPOSE_FILES.toSet() + SCREEN_FILES + TRIP_FILES + listOf("OfflineMaps.kt", "KeptList.kt", "PhoneRouter.kt")
        assertEquals(emptySet<String>(), named - classes.map { it.file() }.toSet())
    }

    private fun onlyIn(
        used: String,
        parts: List<String>,
        vararg files: String,
    ) {
        val others =
            predicate("outside $parts and ${files.toList()}") { type ->
                type.file() !in files && parts.none { type.packageName.isIn("$APP.$it") }
            }
        val library = predicate("in $used") { it.packageName.isIn(used) && !it.packageName.isIn(WRITTEN_BY_THE_COMPILER) }
        noClasses()
            .that(others)
            .should()
            .dependOnClassesThat(library)
            .check(classes)
    }

    private companion object {
        /** Compose marks every class of the app with an annotation of this package. */
        const val WRITTEN_BY_THE_COMPILER = "androidx.compose.runtime.internal"

        /** Files outside `ui` that hold a part of a screen: a dialog of the system, a picker, a widget. */
        val COMPOSE_FILES =
            arrayOf(
                "DrawnwayWidget.kt",
                "LocationSettings.kt",
                "MainActions.kt",
                "MainActivity.kt",
                "NavigationNotification.kt",
                "NavigationPermissions.kt",
                "PlaceLinks.kt",
                "PlaceLookup.kt",
                "RefusedListStreetPick.kt",
                "RoutePicker.kt",
            )

        /** Files that hold the trip. A screen is given a state and what to call. */
        val TRIP_FILES = arrayOf("DriveSession.kt", "DriveViewModel.kt", "NavigationService.kt")

        /** Files that join the trip to the screens, or write a distance and a time as the screens do. */
        val SCREEN_FILES =
            arrayOf(
                "DrawnwayWidget.kt",
                "GuidanceNotice.kt",
                "MainActions.kt",
                "MainActivity.kt",
                "NavigationNotification.kt",
                "PlaceLinks.kt",
                "PlaceShortcuts.kt",
                "PlannedWiring.kt",
                "PreferenceValues.kt",
                "RoadAlertNotification.kt",
            )

        val classes: JavaClasses by lazy {
            ClassFileImporter()
                // The folder the Android build puts the classes of these tests in.
                .withImportOption { !it.contains("UnitTest") }
                .importPackages(APP)
        }

        fun predicate(
            description: String,
            test: (JavaClass) -> Boolean,
        ): DescribedPredicate<JavaClass> = DescribedPredicate.describe(description, test)

        /** The class of the file it is written in. One made of an inlined function names the file of that function. */
        fun JavaClass.outermost(): String = name.substringBefore('$')

        fun JavaClass.file(): String {
            val outer = outermost().takeIf(classes::contain)?.let(classes::get) ?: this
            return outer.sourceCodeLocation.sourceFileName
        }

        fun JavaClass.isWrittenIn(files: Array<String>): Boolean = packageName.isIn(APP) && file() in files

        fun String.isIn(root: String): Boolean = this == root || startsWith("$root.")
    }
}
