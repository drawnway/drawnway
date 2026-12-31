package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RouteLibraryTest {
    @get:Rule
    val disk = TemporaryFolder()

    private val folder get() = File(disk.root, "routes")
    private val library get() = RouteLibrary(folder)

    private fun route(name: String?) = LoadedRoute(name = name, lengthMeters = 1_200.5, turns = 3, line = emptyList())

    @Test
    fun anEmptyOrMissingFolderIsAnEmptyLibrary() {
        assertEquals(emptyList<SavedRoute>(), library.list())
    }

    @Test
    fun aRouteSurvivesANewLibraryOverTheSameFolderAndIsListedNewestFirst() {
        library.add("first".toByteArray(), route("Loop"), nowMillis = 10)
        library.add("second".toByteArray(), route(null), nowMillis = 20)
        val saved = library.list()
        assertEquals(listOf(null, "Loop"), saved.map { it.name })
        assertEquals(1_200.5, saved[1].lengthMeters, 0.0)
        assertEquals(3, saved[1].turns)
        assertArrayEquals("first".toByteArray(), library.bytes(saved[1].id))
    }

    @Test
    fun theSameFileImportedAgainIsOneEntryThatKeepsItsNewNameAndMovesToTheTop() {
        val id = library.add("same".toByteArray(), route("Original"), nowMillis = 10).first().id
        library.rename(id, "  Sunday\tdrive\n ")
        library.add("other".toByteArray(), route("Other"), nowMillis = 20)
        val saved = library.add("same".toByteArray(), route("Original"), nowMillis = 30)
        assertEquals(listOf("Sundaydrive", "Other"), saved.map { it.name })
    }

    @Test
    fun twoRoutesToOneStreetAreToldApartAndKeepTheirNames() {
        val near = placeText(Point(1.0, 2.0))
        val far = placeText(Point(1.0, 2.01))
        library.add("near".toByteArray(), route(near).copy(endStreet = "Long Street"), nowMillis = 10)
        library.add("far".toByteArray(), route(far).copy(endStreet = "Long Street"), nowMillis = 20)
        library.add("named".toByteArray(), route("Museum").copy(endStreet = "Long Street"), nowMillis = 30)
        assertEquals(listOf("Museum", "Long Street (2)", "Long Street"), library.list().map { it.title })
        assertEquals(listOf("Museum", far, near), library.list().map { it.name })
        // The same file again is the same route, not a third.
        val again = library.add("far".toByteArray(), route(far).copy(endStreet = "Long Street"), nowMillis = 40)
        assertEquals("Long Street (2)", again.first().title)
        assertEquals("Long Street (2)", route(far).copy(endStreet = "Long Street").named(again.first()).title)
        // Found by what is shown and by the coordinates it is known by.
        assertEquals(2, again.named("long street").size)
        assertEquals(listOf(far), again.named("2.01").map { it.name })
    }

    @Test
    fun theTimeAndTheStopsOfAPlannedRouteAreListedWithoutOpeningIt() {
        val stop = PlacePin(Point(48.8606, 2.3376))
        library.add("planned".toByteArray(), route("Planned").copy(seconds = 1_500.0, stops = listOf(stop, stop)), nowMillis = 20)
        library.add("drawn".toByteArray(), route(null), nowMillis = 10)

        assertEquals(listOf(1_500.0 to 2, null to 0), library.list().map { it.seconds to it.stops })
    }

    @Test
    fun anIndexWrittenBeforeTimesWereKeptStillOpens() {
        val id = library.add("old".toByteArray(), route("Old"), nowMillis = 10).first().id
        File(folder, "index.tsv").writeText(listOf(id, "1200.5", "3", "10", "Old").joinToString("\t"))

        val old = library.list().single()
        assertEquals("Old", old.name)
        assertNull(old.seconds)
        assertEquals(0, old.stops)
    }

    @Test
    fun theTurnsCountedOnTheRoadsReachTheListAndNothingElseChanges() {
        val id = library.add("counted".toByteArray(), route("Counted"), nowMillis = 10).first().id
        library.add("other".toByteArray(), route("Other"), nowMillis = 20)
        val saved = library.count(id, turns = 7)
        assertEquals(listOf("Other" to 3, "Counted" to 7), saved.map { it.name to it.turns })
        assertEquals(saved, library.list())
        assertEquals(saved, library.count("0".repeat(32), turns = 9))
    }

    @Test
    fun aCorrectedVersionKeepsTheListItWasMadeForAndBothGoWithTheRoute() {
        val id = library.add("fixed".toByteArray(), route("Fixed"), nowMillis = 10).first().id
        assertNull(library.fixedMark(id, reversed = false))

        library.keepFixed(id, reversed = false, "way".toByteArray(), listMark = "-42 7")
        library.list()

        assertEquals("-42 7", library.fixedMark(id, reversed = false))
        assertNull(library.fixedMark(id, reversed = true))
        library.delete(id)
        assertEquals(listOf("index.tsv"), folder.list()?.toList())
    }

    @Test
    fun aCorrectedRouteOpensCorrectedUntilTheDriverGoesBackToTheirLine() {
        val id = library.add("way".toByteArray(), route("Loop"), nowMillis = 10).first().id
        assertNull(library.chosen(id, reversed = false))
        library.keepFixed(id, reversed = false, "around".toByteArray(), listMark = "7")
        assertArrayEquals("around".toByteArray(), library.chosen(id, reversed = false))
        assertNull(library.chosen(id, reversed = true))

        library.choose(id, reversed = false, corrected = false)
        assertNull(library.chosen(id, reversed = false))
        library.choose(id, reversed = false, corrected = true)
        assertArrayEquals("around".toByteArray(), library.chosen(id, reversed = false))

        // Corrected again after going back: the new yes is the last word.
        library.choose(id, reversed = false, corrected = false)
        library.keepFixed(id, reversed = false, "another".toByteArray(), listMark = "7")
        assertArrayEquals("another".toByteArray(), library.chosen(id, reversed = false))
        library.choose(id, reversed = false, corrected = false)
        library.delete(id)
        assertEquals(listOf("index.tsv"), folder.list()?.toList())
    }

    @Test
    fun aRouteCalculatedAgainOnATripTakesNoNumberAndGoesWithTheTrip() {
        val searched = library.add("searched".toByteArray(), route("Museum"), nowMillis = 10).first().id
        val again = library.add("again".toByteArray(), route("Museum"), nowMillis = 20, spare = true).first()
        assertEquals("Museum", again.name)
        assertEquals(listOf(searched), UiState(saved = library.list()).ownRoutes.map { it.id })

        // The trip can still be taken up again.
        assertEquals(listOf(again.id, searched), library.sweep(needed = again.id, before = 21).map { it.id })
        // Nor does one just made go: a map of it may be kept that the list does not tell of yet.
        assertEquals(listOf(again.id, searched), library.sweep(needed = null, before = 20).map { it.id })
        assertEquals(listOf(searched), library.sweep(needed = null, before = 21).map { it.id })
        assertNull(library.bytes(again.id))
    }

    @Test
    fun aRouteCalculatedAgainStaysOnceTheDriverNamesItAndCostsNoOtherItsName() {
        val again = library.add("again".toByteArray(), route("Museum"), nowMillis = 10, spare = true).first().id
        assertEquals("Museum", library.add("new".toByteArray(), route("Museum"), nowMillis = 20).first().name)

        library.rename(again, "My way")
        assertEquals(listOf("Museum", "My way"), library.sweep(needed = null, before = 99).map { it.name })
    }

    @Test
    fun aRouteCalculatedAgainStaysUnderItsOwnNameAndInAFolder() {
        library.add("searched".toByteArray(), route("Museum"), nowMillis = 10)
        val named = library.add("again".toByteArray(), route("Museum"), nowMillis = 20, spare = true).first().id
        val filed = library.add("later".toByteArray(), route("Museum"), nowMillis = 30, spare = true).first().id

        library.rename(named, "Museum")
        library.arrange { put(filed, "Weekend") }

        assertEquals(
            setOf(named, filed),
            library.sweep(needed = null, before = 99).mapTo(HashSet()) { it.id }.apply { retainAll(setOf(named, filed)) },
        )
    }

    @Test
    fun aPlanOrAMapMakesARouteOfATripTheDrivers() {
        val spare = library.add("again".toByteArray(), route("Museum"), nowMillis = 20, spare = true)
        val id = spare.first().id
        assertEquals(emptySet<String>(), UiState(saved = spare).usedSpares(emptyList()))
        assertEquals(setOf(id), UiState(saved = spare, mapRoute = id).usedSpares(emptyList()))
        assertEquals(
            setOf(id),
            UiState(saved = spare).usedSpares(listOf(PlannedDrive("p", "Museum", 0, arrive = false, driveSeconds = 60, routeId = id))),
        )
    }

    @Test
    fun aRouteOfATripIsNotOfferedAsADriveToPlan() {
        val searched = library.add("searched".toByteArray(), route("Museum"), nowMillis = 10).first().id
        val both = library.add("again".toByteArray(), route("Museum"), nowMillis = 20, spare = true)
        assertEquals(listOf(searched), planTargets(UiState(saved = both)).map { it.routeId })
    }

    @Test
    fun deletingRemovesTheEntryAndTheFile() {
        val id = library.add("gone".toByteArray(), route("Gone"), nowMillis = 10).first().id
        assertEquals(emptyList<SavedRoute>(), library.delete(id))
        assertNull(library.bytes(id))
        assertEquals(listOf("index.tsv"), folder.list()?.toList())
    }

    @Test
    fun anIdThatIsNotADigestNeverReachesAFile() {
        library.add("kept".toByteArray(), route("Kept"), nowMillis = 10)
        File(disk.root, "secret").writeText("outside")
        assertNull(library.bytes("../secret"))
        assertNull(library.bytes("index.tsv"))
    }

    @Test
    fun brokenIndexLinesAndEntriesWithoutAFileAreSkipped() {
        val id = library.add("kept".toByteArray(), route("Kept"), nowMillis = 10).first().id
        val tab = '\t'
        val broken =
            listOf(
                "not a line",
                listOf("0".repeat(32), "1.0", "1", "5", "No file").joinToString("$tab"),
                listOf(id, "x", "1", "5", "Bad number").joinToString("$tab"),
            )
        File(folder, "index.tsv").appendText(broken.joinToString(separator = System.lineSeparator(), prefix = System.lineSeparator()))
        assertEquals(listOf("Kept"), library.list().map { it.name })
    }

    @Test
    fun aNumberedNameStaysInsideTheLimitAndFollowsTheRuleOfRename() {
        val long = "a".repeat(120)
        val numbered = uniqueName(long, listOf(long))
        assertEquals(120, numbered?.length)
        assertEquals(numbered, cleanName(numbered.orEmpty()))
        assertEquals("${"a".repeat(116)} (2)", numbered)
        // Rename calls these two equal, so import must too.
        assertEquals("\u0130stanbul (2)", uniqueName("\u0130stanbul", listOf("i\u0307stanbul", "\u0130STANBUL")))
        assertEquals("Home (3)", uniqueName("Home", listOf("HOME", "home (2)")))
    }

    @Test
    fun aNameOfOnlySpacesClearsTheName() {
        assertNull(cleanName(" \t "))
        assertEquals(120, cleanName("a".repeat(500))?.length)
    }

    @Test
    fun aNameFromOutsideIsNeverCutInACharacterNorTurnedAround() {
        val car = "\uD83D\uDE97"
        assertEquals("a".repeat(119), cleanName("a".repeat(119) + car))
        assertEquals("a".repeat(79), placeName("a".repeat(79) + car))
        assertEquals("Museum", cleanName("\u202EMus\u2066eum\u2069\u2028"))
        assertNull(placeName("\u202E "))
    }

    @Test
    fun aSecondRouteWithANameAlreadyThereGetsANumber() {
        library.add("one".toByteArray(), route("Loop"), nowMillis = 10)
        library.add("two".toByteArray(), route("loop"), nowMillis = 20)
        val saved = library.add("three".toByteArray(), route("Loop"), nowMillis = 30)
        assertEquals(listOf("Loop (3)", "loop (2)", "Loop"), saved.map { it.name })
    }

    @Test
    fun aSearchForAPlaceSearchedForBeforeTakesItsPlaceAndItsName() {
        val first = library.add("one".toByteArray(), route("Clinic"), nowMillis = 10, via = "First Street").first().id
        val second = library.add("two".toByteArray(), route("Clinic"), nowMillis = 20).first().id
        library.add("drawn".toByteArray(), route("Loop"), nowMillis = 25)

        library
            .add(
                "three".toByteArray(),
                route("Clinic"),
                nowMillis = 30,
                via = "Third\tStreet",
                instead = { library.list().filter { it.id in setOf(first, second) } },
            )
        assertEquals(listOf("Clinic" to "ThirdStreet", "Loop" to null), library.list().map { it.name to it.via })
        assertNull(library.bytes(first))

        // The very route of an earlier search is found again, with another searched for in between.
        library.add("other way".toByteArray(), route("Clinic"), nowMillis = 40)
        val again = library.list().filter { it.name.orEmpty().startsWith("Clinic") }
        library.add("other way".toByteArray(), route("Clinic"), nowMillis = 50, instead = { again })
        assertEquals(listOf("Clinic", "Loop"), library.list().map { it.name })
    }

    @Test
    fun anEarlierSearchChangedWhileTheNewOneWasReadStays() {
        library.add("one".toByteArray(), route("Clinic"), nowMillis = 10)
        val asRead = library.list()
        library.rename(asRead.single().id, "Clinic (7)")

        library.add("two".toByteArray(), route("Clinic"), nowMillis = 20, instead = { asRead })

        assertEquals(listOf("Clinic" to false, "Clinic (7)" to true), library.list().map { it.name to it.renamed })

        // One whose line the driver changed is theirs too.
        val second = library.list().first().id
        library.replace(second, "two, changed".toByteArray(), route("Clinic"))
        library.add("three".toByteArray(), route("Clinic"), nowMillis = 30, instead = { library.list() })
        assertEquals("two, changed", library.bytes(second)?.decodeToString())
    }

    @Test
    fun aNameThatOnlyDiffersByTheDotOfItsCapitalIsTaken() {
        library.add("one".toByteArray(), route("\u0130stanbul"), nowMillis = 10)
        val id = library.add("two".toByteArray(), route("Other"), nowMillis = 20).first().id
        assertThrows(NameTakenException::class.java) { library.rename(id, "istanbul") }
    }

    @Test
    fun renamingToANameAnotherRouteHasIsRefusedAndChangesNothing() {
        library.add("one".toByteArray(), route("Loop"), nowMillis = 10)
        val id = library.add("two".toByteArray(), route("Other"), nowMillis = 20).first().id
        assertThrows(NameTakenException::class.java) { library.rename(id, " LOOP ") }
        assertEquals(listOf("Other", "Loop"), library.list().map { it.name })
    }

    @Test
    fun aRouteCanKeepItsOwnNameOnRename() {
        val id = library.add("one".toByteArray(), route("Loop"), nowMillis = 10).first().id
        assertEquals(listOf("loop"), library.rename(id, "loop").map { it.name })
    }

    @Test
    fun aSharedFileIsNamedAfterTheRouteWithNothingAPathCouldUse() {
        assertEquals("Sunday drive", shareName("  Sunday   drive "))
        assertEquals("etc passwd", shareName("../etc/passwd"))
        assertEquals("route", shareName("///"))
        assertEquals("route", shareName(null))
        // Vowel signs and accents written as their own character stay with their letter.
        assertEquals("\u0e01\u0e34\u0e19", shareName("\u0e01\u0e34\u0e19"))
        assertEquals("Sa\u0303o", shareName("Sa\u0303o"))
        assertEquals(60, shareName("a".repeat(200)).length)
    }

    @Test
    fun aClearedNameStaysClearedWhenTheSameFileIsImportedAgain() {
        val id = library.add("same".toByteArray(), route("Original"), nowMillis = 10).first().id
        library.rename(id, " ")
        assertNull(library.add("same".toByteArray(), route("Original"), nowMillis = 20).single().name)
    }

    @Test
    fun aFileTheIndexDoesNotNameIsRemovedFromTheDevice() {
        val id = library.add("kept".toByteArray(), route("Kept"), nowMillis = 10).first().id
        val orphan = File(folder, "0".repeat(id.length)).apply { writeText("left behind") }
        val unfinished = File(folder, "$id.tmp").apply { writeText("half written") }
        assertEquals(listOf("Kept"), library.list().map { it.name })
        assertEquals(false, orphan.exists())
        assertEquals(false, unfinished.exists())
        assertArrayEquals("kept".toByteArray(), library.bytes(id))
    }

    @Test
    fun aWriteLeavesTheUnfinishedOneOfAnotherAlone() {
        folder.mkdirs()
        val target = File(folder, "limits")
        val other = File(folder, "limits.tmp").apply { writeText("half") }
        target.writeAtomically("whole".toByteArray())
        assertEquals("whole", target.readText())
        assertEquals("half", other.readText())
        assertEquals(setOf(target, other), folder.listFiles().orEmpty().toSet())
    }

    @Test
    fun aRouteWhoseFileCannotBeDeletedStaysInTheList() {
        val id = library.add("stuck".toByteArray(), route("Stuck"), nowMillis = 10).first().id
        folder.setWritable(false)
        try {
            assertThrows(IOException::class.java) { library.delete(id) }
        } finally {
            folder.setWritable(true)
        }
        assertEquals(listOf("Stuck"), library.list().map { it.name })
    }

    @Test
    fun aSearchFindsANameWhateverItsCaseAndAccents() {
        fun saved(name: String?) = SavedRoute(id = name ?: "none", name = name, lengthMeters = 1.0, turns = 0, addedAtMillis = 0)
        val routes = listOf(saved("São Paulo ao litoral"), saved("Loop"), saved(null), saved("Serra do MAR"))
        assertEquals(listOf("São Paulo ao litoral"), routes.named("sao").map { it.name })
        assertEquals(listOf("São Paulo ao litoral", "Serra do MAR"), routes.named(" a").map { it.name })
        assertEquals(listOf("Serra do MAR"), routes.named("Mar").map { it.name })
        assertEquals(emptyList<SavedRoute>(), routes.named("xyz"))
        // Nothing typed keeps every route, the one with no name too.
        assertEquals(routes, routes.named("  "))
    }

    @Test
    fun aRouteWrittenAgainKeepsItsEntryAlsoWhenItsFirstFileIsOpenedAgain() {
        val id = library.add("way".toByteArray(), route("Loop"), nowMillis = 10).first().id
        library.rewrite(id, "way and a note".toByteArray())
        assertArrayEquals("way and a note".toByteArray(), library.bytes(id))
        assertEquals(listOf("Loop"), library.list().map { it.name })
        library.add("way".toByteArray(), route("Loop"), nowMillis = 20)
        assertArrayEquals("way and a note".toByteArray(), library.bytes(id))
    }

    @Test
    fun aCorrectedVersionWrittenAgainIsStillForTheSameList() {
        val id = library.add("way".toByteArray(), route("Loop"), nowMillis = 10).first().id
        library.keepFixed(id, reversed = true, "around".toByteArray(), listMark = "7")
        assertTrue(library.swapFixed(id, reversed = true, "around".toByteArray(), "around and a note".toByteArray()))
        // Another one was kept since: it is not written over.
        assertFalse(library.swapFixed(id, reversed = true, "around".toByteArray(), "old".toByteArray()))
        assertArrayEquals("around and a note".toByteArray(), library.fixed(id, reversed = true))
        assertEquals("7", library.fixedMark(id, reversed = true))
    }

    @Test
    fun aRouteThatIsGoneIsNotWrittenAgain() {
        assertThrows(IOException::class.java) { library.rewrite("a".repeat(16), "way".toByteArray()) }
    }

    @Test
    fun aRouteThatCannotBeReadDoesNotKeepAnotherOut() {
        val id = library.add("one".toByteArray(), route("One"), nowMillis = 10).first().id
        assertTrue(folder.resolve(id).setReadable(false))

        assertEquals(listOf("Two", "One"), library.add("two".toByteArray(), route("Two"), nowMillis = 20).map { it.name })
    }

    @Test
    fun aChangedRouteBroughtBackByABackupIsNotKeptTwice() {
        val id = library.add("way".toByteArray(), route("Loop"), nowMillis = 10).first().id
        library.replace(id, "other way".toByteArray(), route("Loop"))
        library.add("third".toByteArray(), route("Museum"), nowMillis = 15)

        val restored = library.add("other way".toByteArray(), route("Loop"), nowMillis = 20)

        assertEquals(listOf(id), restored.filter { it.name.orEmpty().startsWith("Loop") }.map { it.id })
        assertEquals("Loop", restored.first().name)
        assertEquals(2, restored.size)
    }

    @Test
    fun aRouteTheDriverChangedStaysWhenItsFirstFileIsImportedAgain() {
        val id = library.add("way".toByteArray(), route("Loop"), nowMillis = 10).first().id
        library.keepFixed(id, reversed = false, "around".toByteArray(), listMark = "7")
        library.replace(id, "other way".toByteArray(), route("Loop"))
        // What was made for the old line goes with it.
        assertNull(library.fixed(id, reversed = false))

        val again = library.add("way".toByteArray(), route("Loop"), nowMillis = 20)
        assertEquals(2, again.size)
        assertArrayEquals("way".toByteArray(), library.bytes(again.first().id))
        assertArrayEquals("other way".toByteArray(), library.bytes(id))
        // Brought in once more, it is the one just kept.
        assertEquals(2, library.add("way".toByteArray(), route("Loop"), nowMillis = 30).size)
    }

    @Test
    fun aChangeThatCannotBeFinishedLeavesTheRouteAsItWas() {
        val id = library.add("way".toByteArray(), route("Loop"), nowMillis = 10).first().id
        // What holds the small drawing of the route cannot be written: something else stands there.
        File(folder, "$id.sketch").apply { delete() }.resolve("held").mkdirs()
        val longer = LoadedRoute(name = "Other", lengthMeters = 5.0, turns = 0, line = listOf(Point(0.0, 0.0), Point(0.0, 0.01)))
        assertThrows(IOException::class.java) { library.replace(id, "other".toByteArray(), longer) }
        assertArrayEquals("way".toByteArray(), library.bytes(id))
        assertEquals(listOf("Loop"), library.list().map { it.name })
    }
}
