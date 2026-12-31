package app.drawnway

import app.drawnway.core.MapArea
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesTest {
    private val lookout = PlacePin(Point(-17.7134, 178.065), "Lookout", "a1")
    private val unnamed = PlacePin(Point(48.85837, 2.29448), null, "b2")

    @Test
    fun savedPlacesAreReadBackAsTheyWereWritten() {
        assertEquals(listOf(lookout, unnamed), decodePlaces(encodePlaces(listOf(lookout, unnamed))))
        assertEquals(emptyList<PlacePin>(), decodePlaces(""))
    }

    @Test
    fun whatWasSaidOfAPlaceGoesWithItAndTheRestStays() {
        val shown = UiState(place = lookout, problem = Problem.TooFar, note = Note.MapSaved)
        assertEquals(UiState(), shown.withoutPlace())
        assertEquals(Problem.LocationOff, shown.copy(problem = Problem.LocationOff).withoutPlace().problem)
    }

    @Test
    fun aPlaceThatIsOnlyLookedAtIsNotWrittenAmongTheSavedOnes() {
        assertEquals(listOf(lookout), decodePlaces(encodePlaces(listOf(PlacePin(Point(1.0, 2.0)), lookout))))
    }

    @Test
    fun aNameCannotBreakTheLineItIsStoredOn() {
        val odd = lookout.copy(name = listOf("two", "lines").joinToString(System.lineSeparator()) + Char(9) + "tab")
        val read = decodePlaces(encodePlaces(listOf(odd, unnamed)))
        assertEquals(2, read.size)
        assertEquals(unnamed, read.last())
        assertTrue(
            read
                .first()
                .name
                .orEmpty()
                .startsWith("two"),
        )
    }

    @Test
    fun aNewHomeTakesThePlaceOfTheOldOneAndASavedPlaceIsNotSavedTwice() {
        val now = UiState(places = listOf(lookout, unnamed), marks = mapOf(PlaceMark.Home to "a1"))
        val moved = PlacePin(Point(10.0, 20.0), "New address")
        assertEquals("a1", now.entryFor(PlaceMark.Home, moved) { "new" }.id)
        assertEquals("new", now.entryFor(PlaceMark.Work, moved) { "new" }.id)
        assertEquals(unnamed, now.entryFor(PlaceMark.Home, PlacePin(unnamed.point, "Tower")) { "new" })
        assertEquals(listOf(unnamed), favorites(now.places, now.marks))
    }

    @Test
    fun aLineThatIsNotAPlaceIsLeftOut() {
        val text = listOf("a1", "north", "2.0", "name").joinToString(Char(9).toString())
        assertEquals(emptyList<PlacePin>(), decodePlaces(text))
        assertEquals(emptyList<PlacePin>(), decodePlaces("only one field"))
    }

    @Test
    fun aPlaceFromAFileThatIsNotOnEarthOrHasNoEndIsLeftOut() {
        val tab = Char(9).toString()
        assertEquals(emptyList<PlacePin>(), decodePlaces(listOf("a1", "91.0", "2.0", "name").joinToString(tab)))
        assertEquals(emptyList<PlacePin>(), decodePlaces(listOf("a1", "1.0", "-180.5", "name").joinToString(tab)))
        assertEquals(emptyList<PlacePin>(), decodePlaces(listOf("x".repeat(65), "1.0", "2.0", "name").joinToString(tab)))
        val long = decodePlaces(listOf("a1", "1.0", "2.0", "n".repeat(500)).joinToString(tab)).single()
        assertEquals(80, long.name?.length)
    }

    @Test
    fun aRestoredPlaceIsAddedOnceAndTheSavedOnesStayAsTheyAre() {
        val renamed = lookout.copy(name = "Renamed since")
        val twin = unnamed.copy(id = "other-device")
        val fresh = PlacePin(Point(1.0, 2.0), "Well", "c3")
        val merged = mergePlaces(listOf(renamed, unnamed), listOf(lookout, twin, fresh, fresh, PlacePin(Point(3.0, 4.0))))
        assertEquals(listOf(renamed, unnamed, fresh), merged)
    }

    @Test
    fun aPlaceIsWrittenTheSameInEveryLanguageOfTheDevice() {
        val point = Point(-17.7134, 178.065)
        assertEquals("-17.71340, 178.06500", placeText(point))
        assertEquals("geo:-17.713400,178.065000", geoAddress(point))
        assertEquals("https://www.openstreetmap.org/?mlat=-17.71340&mlon=178.06500#map=16/-17.71340/178.06500", placeLink(point))
    }

    @Test
    fun aSharedPlaceCarriesItsNameWhereItIsAndALink() {
        val lines = placeShareText(lookout).lines()
        assertEquals(listOf("Lookout", "-17.71340, 178.06500"), lines.take(2))
        assertTrue(lines.last().startsWith("https://"))
        assertEquals(2, placeShareText(unnamed).lines().size)
    }

    @Test
    fun aTextIsNeverHandedOnWithHalfACharacter() {
        val face = String(Character.toChars(FACE))
        assertEquals("ab", wholeText("ab" + face, 3))
        assertEquals("ab" + face, wholeText("ab" + face, 4))
        // Half of one on its own, as a careless sender can write it.
        assertEquals("ab", wholeText("a" + face.first() + "b" + face.last(), 10))
        assertEquals("", wholeText(face.take(1), 10))
    }

    @Test
    fun whatAnIntentBringsIsReadWholeOrNotAtAll() {
        assertEquals("geo:1,2", handedText("geo:1,2", "other"))
        assertEquals("1, 2", handedText(null, StringBuilder("1, 2")))
        assertEquals(null, handedText(null, "   "))
        assertEquals(null, handedText(null, null))
        // A text too long is kept as one that reads as no place, never as its beginning.
        assertEquals(UNREADABLE, handedText(null, "1".repeat(MAX_PLACE_TEXT * 2)))
        assertEquals(MAX_PLACE_TEXT, handedText(null, "1".repeat(MAX_PLACE_TEXT))?.length)
    }

    @Test
    fun aNewPlaceIsRefusedWhenThereIsNoRoomAndARenameIsNot() {
        val full = List(MAX_PLACES) { PlacePin(Point(1.0, it / 1000.0), null, "id$it") }
        assertEquals(null, withSaved(full, PlacePin(Point(2.0, 2.0), "New", "new")))
        val renamed = full.last().copy(name = "Renamed")
        val all = withSaved(full, renamed)
        assertEquals(MAX_PLACES, all?.size)
        assertEquals(renamed, all?.first())
        assertEquals(listOf(lookout, unnamed), withSaved(listOf(unnamed), lookout))
    }

    @Test
    fun aRestoreThatDoesNotFitKeepsWhatWasSavedBefore() {
        val saved = List(MAX_PLACES - 1) { PlacePin(Point(1.0, it / 1000.0), null, "id$it") }
        val merged = mergePlaces(saved, listOf(lookout, unnamed))
        // One more than fits: the caller sees it, and cuts from the end, where the new ones are.
        assertEquals(MAX_PLACES + 1, merged.size)
        assertEquals(saved + lookout, merged.take(MAX_PLACES))
    }

    @Test
    fun onlyARequestForGuidanceMakesThePlaceTheDestinationAtOnce() {
        assertTrue(asksForGuidance("google.navigation:q=48.85837,2.29448"))
        assertTrue(asksForGuidance("Google.Navigation:q=48.85837,2.29448&mode=d"))
        assertFalse(asksForGuidance("geo:48.85837,2.29448"))
        assertFalse(asksForGuidance("48.85837, 2.29448 google.navigation:"))
    }

    @Test
    fun aTripToAPlaceIsKeptWithItsPlaceAndTakenUpAsThatPlace() {
        val marker = tripMarkerOf(routeTo(lookout), nowMillis = 5_000)!!
        assertEquals(lookout.point, marker.place?.point)
        assertEquals("Lookout", marker.place?.name)
        // The route the place opens as is the one the marker asks for, and no other place is.
        assertEquals(marker.resumeKey(), routeTo(marker.place!!).resumeKey())
        assertNotEquals(marker.resumeKey(), routeTo(unnamed).resumeKey())

        val kept = decodeTripPlace(encodeTripPlace(lookout.point), "Lookout")
        assertEquals(PlacePin(lookout.point, "Lookout"), kept)
        for (text in listOf(null, "", "48.1", "48.1,x", "98.0,2.0", "48.1,2.1,7.0", "48.1,x,2.1", ",48.1,2.1")) {
            assertNull(text, decodeTripPlace(text, "Lookout"))
        }
        // A route of the library keeps no place, and one that is in neither keeps nothing.
        assertNull(tripMarkerOf(LoadedRoute("a", 10.0, 0, emptyList(), id = "r1"), 0)?.place)
        assertNull(tripMarkerOf(LoadedRoute("a", 10.0, 0, emptyList()), 0))
    }

    @Test
    fun aPlaceAsADestinationHasItsNameItsDotAndNoLine() {
        val named = routeTo(lookout)
        assertEquals("Lookout", named.name)
        assertEquals(lookout.point, named.toPlace)
        assertEquals(listOf(lookout.point), named.places)
        assertTrue(named.line.isEmpty())
        assertEquals("48.85837, 2.29448", routeTo(unnamed).name)
    }

    @Test
    fun aRestoreSaysWhetherAllSomeOrNoneOfThePlacesFit() {
        assertEquals(Kept.All, keptOf(before = 10, merged = 12))
        assertEquals(Kept.All, keptOf(before = MAX_PLACES, merged = MAX_PLACES))
        // Two new ones and room for one: a part was put back, and it is said as a part.
        assertEquals(Kept.Some, keptOf(before = MAX_PLACES - 1, merged = MAX_PLACES + 1))
        assertEquals(Kept.None, keptOf(before = MAX_PLACES, merged = MAX_PLACES + 2))

        assertEquals(Note.BackupRestored, restoreNote(listOf(Kept.All, Kept.All)))
        assertEquals(Note.BackupRestoredPartly, restoreNote(listOf(Kept.Some)))
        assertEquals(Note.BackupRestoredPartly, restoreNote(listOf(Kept.All, Kept.None)))
        assertEquals(null, restoreNote(listOf(Kept.None, Kept.None)))
        assertEquals(null, restoreNote(emptyList()))
    }

    @Test
    fun aTextTooLongIsRefusedWholeAndNeverReadUpToACut() {
        // The end of this text is past the limit. Cut, it would read as the place at its start.
        val long = "1,2" + " ".repeat(MAX_PLACE_TEXT) + "3,4"
        assertTrue(tooLongForAPlace(long))
        assertEquals(UNREADABLE, handedText(viewed = null, shared = long))
        // Spaces around a text are not part of it.
        val padded = " ".repeat(MAX_PLACE_TEXT) + "1,2" + " ".repeat(MAX_PLACE_TEXT)
        assertTrue(!tooLongForAPlace(padded))
        assertEquals("1,2", handedText(viewed = null, shared = padded))
    }

    @Test
    fun aNameWithALineEndOfAnyKindComesBackWhole() {
        val odd = PlacePin(Point(1.0, 2.0), "A\rB\nC\tD", "id1")
        assertEquals(listOf(odd.copy(name = "A B C D")), decodePlaces(encodePlaces(listOf(odd))))
    }

    @Test
    fun homeAndWorkAreTwoDifferentSavedPlaces() {
        val home = marksWith(emptyMap(), PlaceMark.Home, "a1")
        assertEquals(mapOf(PlaceMark.Home to "a1"), home)
        // The same place as work stops being home: one mark for a place.
        assertEquals(mapOf(PlaceMark.Work to "a1"), marksWith(home, PlaceMark.Work, "a1"))
        val both = marksWith(home, PlaceMark.Work, "b2")
        assertEquals(listOf(PlaceMark.Home to lookout, PlaceMark.Work to unnamed), markedPlaces(listOf(unnamed, lookout), both))
        assertEquals(mapOf(PlaceMark.Work to "b2"), marksWith(both, PlaceMark.Home, null))
        // A mark whose place was removed names nothing, and a place not saved has no id to match.
        assertEquals(listOf(PlaceMark.Work to unnamed), markedPlaces(listOf(unnamed), both))
        assertEquals(emptyList<Pair<PlaceMark, PlacePin>>(), markedPlaces(listOf(PlacePin(lookout.point)), both))
    }

    @Test
    fun theLastPlacesTripsWentToAreKeptNewestFirstAndOnce() {
        val spots = List(MAX_RECENT + 2) { PlacePin(Point(1.0 + it, 2.0)) }
        val all = spots.fold(emptyList<PlacePin>()) { recent, place -> recentWith(recent, place) }
        assertEquals(spots.reversed().take(MAX_RECENT), all)
        // Gone to again, a place moves to the front and is not there twice.
        val again = recentWith(all, all.last())
        assertEquals(MAX_RECENT, again.size)
        assertEquals(all.last(), again.first())
        // With and without an id or a name, the list comes back as it was written.
        val mixed = listOf(lookout, PlacePin(Point(3.0, 4.0)), PlacePin(Point(5.0, 6.0), "Gate"))
        assertEquals(mixed, decodeRecent(encodeRecent(mixed)))
        assertEquals(emptyList<PlacePin>(), decodeRecent(""))
        // A saved place is on the list of saved ones, not offered a second time.
        assertEquals(listOf(mixed[1], mixed[2]), recentToOffer(mixed, listOf(lookout)))
    }

    @Test
    fun aTripByRoadIsRememberedByThePlaceItGoesTo() {
        val route = LoadedRoute(name = "Gate", lengthMeters = 900.0, turns = 2, line = emptyList(), load = 1uL, calculated = true)
        val gate = PlacePin(Point(3.0, 4.0), "Gate")
        val going = UiState(route = route, plan = RoadPlan(destination = gate))
        assertEquals(gate, going.placeGoneTo(route))
        // A line the driver brought has no place at its end, and a demonstration goes nowhere.
        assertNull(going.placeGoneTo(route.copy(calculated = false)))
        assertNull(going.copy(demo = true).placeGoneTo(route))
        // The way back to the vehicle has its own row.
        assertNull(going.copy(parked = gate.point).placeGoneTo(route))
        assertEquals(PlacePin(lookout.point, lookout.name), UiState().placeGoneTo(routeTo(lookout)))
    }

    @Test
    fun oneRecentPlaceIsForgottenAndTheOthersStay() {
        val spots = List(3) { PlacePin(Point(1.0 + it, 2.0)) }
        assertEquals(listOf(spots[0], spots[2]), recentWithout(spots, spots[1].copy(name = "Gate")))
        assertEquals(spots, recentWithout(spots, lookout))
    }

    @Test
    fun aPointOfASavedPlaceIsThatPlaceAndTheShortcutToItReadsBack() {
        assertEquals(lookout, savedAt(listOf(unnamed, lookout), Point(-17.7134001, 178.0650002)))
        assertNull(savedAt(listOf(unnamed, lookout), Point(-17.7135, 178.065)))
        val address = guidanceAddress(lookout.point)
        assertEquals("google.navigation:q=-17.713400,178.065000", address)
        assertTrue(asksForGuidance(address))
    }

    @Test
    fun onlyAPlaceNotStartedForOrArrivedAtGivesWayToAnother() {
        val toPlace = UiState(phase = Phase.Ready, route = routeTo(lookout))
        assertTrue(toPlace.holdsOnlyAPlace())
        assertTrue(toPlace.copy(phase = Phase.Arrived).holdsOnlyAPlace())
        // A trip under way is not interrupted, and a route from a file is not put away.
        assertFalse(toPlace.copy(phase = Phase.Driving).holdsOnlyAPlace())
        assertFalse(UiState(phase = Phase.Ready, route = LoadedRoute("a", 10.0, 0, emptyList())).holdsOnlyAPlace())
        assertFalse(UiState().holdsOnlyAPlace())
    }

    @Test
    fun whereTheVehicleWasLeftIsOnTheMapUntilARouteIsOpen() {
        val parked = Point(48.8616, 2.2893)
        assertEquals(listOf(parked), UiState(parked = parked).pointsOnMap())
        assertEquals(emptyList<Point>(), UiState().pointsOnMap())
        // With a place on screen both are marked, and the same point is marked once.
        assertEquals(listOf(lookout.point, parked), UiState(parked = parked, place = lookout).pointsOnMap())
        assertEquals(listOf(parked), UiState(parked = parked, place = PlacePin(parked)).pointsOnMap())
        // A route that is open shows its own points only.
        assertEquals(listOf(lookout.point), UiState(parked = parked, phase = Phase.Ready, route = routeTo(lookout)).pointsOnMap())
        // What is stored reads back, and a damaged value is no place.
        assertEquals(parked, decodeTripPlace(encodeTripPlace(parked), name = null)?.point)
    }

    @Test
    fun theTimeBeforeABreakIsOneOfTheChoicesNeverOrTheDefault() {
        assertEquals(60, breakAfter("60", default = 120))
        assertNull(breakAfter("off", default = 120))
        // Nothing stored, or a time that is not one of the choices, is the default.
        assertEquals(120, breakAfter(null, default = 120))
        assertEquals(120, breakAfter("7", default = 120))
        assertEquals(120, breakAfter("soon", default = 120))
    }

    @Test
    fun onlyAMapOfOneTownSaysWhereAShortCodeIs() {
        val town = MapArea(south = 47.0, west = 8.0, north = 47.5, east = 8.75)
        assertEquals(Point(47.25, 8.375), town.middleWhenClose())
        assertEquals(null, MapArea(south = 40.0, west = 0.0, north = 50.0, east = 10.0).middleWhenClose())
        // An area written across the 180th meridian has no middle to trust.
        assertEquals(null, MapArea(south = 0.0, west = 179.9, north = 0.5, east = -179.9).middleWhenClose())
        assertTrue(town.holds(Point(47.2, 8.5)))
        assertTrue(!town.holds(Point(47.2, 9.0)))
    }

    private companion object {
        const val FACE = 0x1F600
    }

    @Test
    fun theVehicleIsLeftWhereATripArrivedAndNowhereOnceItWasDrivenAway() {
        val kept = Point(48.8584, 2.2945)
        val arrival = Point(48.8606, 2.3376)
        val before = Point(48.8605, 2.3375)
        assertEquals(arrival, parkedAfterArrival(kept, demo = false, at = arrival, before = before))
        // The core ends the trip before it says where: the position before the arrival stands in.
        assertEquals(before, parkedAfterArrival(kept, demo = false, at = null, before = before))
        assertEquals(null, parkedAfterArrival(kept, demo = false, at = null, before = null))
        assertEquals(kept, parkedAfterArrival(kept, demo = true, at = arrival, before = before))

        // Stopped on the way after really moving, the vehicle is no longer where it was kept.
        assertEquals(null, parkedAfterStop(kept, demo = false, goingTo = arrival, drivenM = 2_000.0))
        assertEquals(null, parkedAfterStop(kept, demo = false, goingTo = null, drivenM = 2_000.0))
        // A trip that barely moved, a demo, and the walk back to the vehicle leave it there.
        assertEquals(kept, parkedAfterStop(kept, demo = false, goingTo = arrival, drivenM = 40.0))
        assertEquals(kept, parkedAfterStop(kept, demo = true, goingTo = arrival, drivenM = 2_000.0))
        assertEquals(kept, parkedAfterStop(kept, demo = false, goingTo = kept, drivenM = 2_000.0))
    }
}
