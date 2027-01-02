package app.drawnway

import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Plug
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val TAB = '\t'
private const val LINES = "\n"

class BackupTest {
    private fun backup(write: BackupWriter.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        BackupWriter(out).use(write)
        return out.toByteArray()
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun items(bytes: ByteArray): List<BackupItem> =
        BackupReader(ByteArrayInputStream(bytes)).use { reader -> generateSequence { reader.next() }.toList() }

    @Test
    fun aBackupGivesBackTheChoicesAndEachRouteUnderItsName() {
        val profile =
            Preferences(
                profileName = "Ana",
                theme = ThemeChoice.Dark,
                speedAlertKph = 90,
                muted = true,
                speedMarginKph = 10,
                speedMarginPercent = 20,
                limitOnlyAbove = true,
                avoidFerries = true,
                avoidUnpaved = true,
                avoidLowEmission = true,
                breakAfterMin = null,
                buildings = true,
                vibrate = false,
                volume = VoiceVolume.Quiet,
                northUp = true,
                zoom = MapZoom.Far,
            )
        val bytes =
            backup {
                settings(profile.toValues())
                names(mapOf(0 to "Coast road"))
                route(0, "first".toByteArray())
                route(1, "second".toByteArray())
            }
        val items = items(bytes)
        assertEquals(profile, preferencesOf((items[0] as BackupItem.Settings).values))
        val routes = items.drop(1).map { it as BackupItem.Route }
        assertEquals(listOf("Coast road", null), routes.map { it.name })
        assertArrayEquals("second".toByteArray(), routes[1].bytes)
    }

    @Test
    fun aBackupGivesBackTheFolderAndTheStageOfARoute() {
        val bytes =
            backup {
                folders(mapOf(0 to InFolder("Coast", 2), 1 to InFolder("Hills")))
                route(0, "first".toByteArray())
                route(1, "second".toByteArray())
                route(2, "third".toByteArray())
            }
        assertEquals(
            listOf(InFolder("Coast", 2), InFolder("Hills"), null),
            items(bytes).map { (it as BackupItem.Route).folder },
        )
    }

    @Test
    fun aBackupGivesBackTheSavedPlaces() {
        val well = PlacePin(Point(-17.7134, 178.065), "Well", "a1")
        val read = items(backup { places(listOf(well, PlacePin(Point(1.0, 2.0)))) }).filterIsInstance<BackupItem.Places>()
        assertEquals(listOf(well), read.single().places)
        // Places that are not places are no item at all, so they do not count as restored.
        assertEquals(0, items(zip("places.tsv" to "not a place".toByteArray())).size)
    }

    @Test
    fun aBackupGivesBackWhichPlacesWereHomeAndWork() {
        val well = PlacePin(Point(-17.7134, 178.065), "Well", "a1")
        val farm = PlacePin(Point(-17.8, 178.1), "Farm", "b2")
        val read = items(backup { places(listOf(well, farm), mapOf(PlaceMark.Home to "a1", PlaceMark.Work to "b2")) })
        val item = read.filterIsInstance<BackupItem.Places>().single()
        assertEquals(mapOf(PlaceMark.Home to "a1", PlaceMark.Work to "b2"), item.marks)
        // A mark this app does not know, or on no id, is left out.
        val marks = listOf("home" to " ", "school" to "a1", "work" to "b2")
        val odd =
            items(
                zip(
                    "marks.tsv" to marks.joinToString(LINES) { (mark, id) -> mark + TAB + id }.toByteArray(),
                    "places.tsv" to encodePlaces(listOf(well, farm)).toByteArray(),
                ),
            )
        assertEquals(mapOf(PlaceMark.Work to "b2"), (odd.single() as BackupItem.Places).marks)

        // Restored into a device with nothing marked, both come back.
        assertEquals(item.marks, restoredMarks(emptyMap(), listOf(well, farm), item))
        // A mark chosen since stays, and a place keeps the mark it carries.
        val other = PlacePin(Point(1.0, 2.0), "Flat", "c3")
        assertEquals(
            mapOf(PlaceMark.Home to "c3", PlaceMark.Work to "b2"),
            restoredMarks(mapOf(PlaceMark.Home to "c3"), listOf(other, well, farm), item),
        )
        assertEquals(mapOf(PlaceMark.Work to "a1"), restoredMarks(mapOf(PlaceMark.Work to "a1"), listOf(well, farm), item))
        // The same place saved before under another id is found by where it is and its name.
        val same = well.copy(id = "z9")
        assertEquals(mapOf(PlaceMark.Home to "z9", PlaceMark.Work to "b2"), restoredMarks(emptyMap(), listOf(same, farm), item))
        // Another place saved here under the id of a marked one is not that place: no mark for it.
        val clash = PlacePin(Point(9.0, 9.0), "Garage", well.id)
        assertEquals(mapOf(PlaceMark.Work to "b2"), restoredMarks(emptyMap(), listOf(clash, farm), item))
        // A marked place that did not fit is no mark.
        assertEquals(mapOf(PlaceMark.Work to "b2"), restoredMarks(emptyMap(), listOf(farm), item))
    }

    @Test
    fun aBackupOfTheIphoneIsReadWhole() {
        val items = items(checkNotNull(javaClass.getResourceAsStream("/iphone-backup.zip")).use { it.readBytes() })
        val settings = preferencesOf((items[0] as BackupItem.Settings).values)
        assertEquals(UnitSystem.Imperial, settings.units)
        assertEquals(ThemeChoice.Dark, settings.theme)
        assertEquals(TalkLevel.AlertsOnly, settings.talk)
        assertEquals(WayBackChoice.Ask, settings.wayBack)
        assertEquals(LightDetour.Long, settings.lightDetour)
        assertEquals(20, settings.speedMarginPercent)
        assertEquals(90, settings.speedAlertKph)
        assertEquals(false, settings.cameraAlerts)
        assertEquals(850_000L, settings.tripCostPerKmMicros)
        assertEquals(1, settings.ownTolls.size)
        assertEquals(setOf(Plug.CCS2, Plug.GB_AC), settings.electricCar.plugs)
        assertEquals(
            mapOf(BatteryMeasure.Capacity to 60.0, BatteryMeasure.Consumption to 16.5, BatteryMeasure.Power to 120.0),
            settings.electricCar.measures,
        )
        val places = items.filterIsInstance<BackupItem.Places>().single()
        assertEquals(listOf("Tower", "Gate"), places.places.map(PlacePin::name))
        assertEquals(places.places.first().id, places.marks[PlaceMark.Home])
        val trips = items.filterIsInstance<BackupItem.Trips>().single().trips
        assertEquals(listOf(12_500.0, 800.0), trips.map(TripEntry::distanceM))
        assertEquals(listOf(850_000L, null), trips.map(TripEntry::costPerKmMicros))
        val routes = items.filterIsInstance<BackupItem.Route>()
        assertEquals(listOf("North" to null, "South" to InFolder("Coast", 2)), routes.map { it.name to it.folder })
        val plans = items.filterIsInstance<BackupItem.Plans>().single().plans
        assertEquals(setOf("To the gate" to null, "South" to "1"), plans.map { it.title to it.routeId }.toSet())
        assertEquals(1, items.filterIsInstance<BackupItem.Refused>().size)
    }

    @Test
    fun entriesTheAppDoesNotKnowAreSkippedAndPathsAreNeverFollowed() {
        val bytes = zip("../../escape" to "x".toByteArray(), "routes/../index.tsv" to "x".toByteArray(), "routes/7" to "kept".toByteArray())
        val items = items(bytes)
        assertEquals(1, items.size)
        assertArrayEquals("kept".toByteArray(), (items[0] as BackupItem.Route).bytes)
    }

    @Test
    fun aBackupFromANewerVersionIsRefused() {
        val bytes = zip("settings.tsv" to "$KEY_VERSION\t${SETTINGS_VERSION + 1}".toByteArray())
        assertThrows(IOException::class.java) { items(bytes) }
    }

    @Test
    fun aRouteLargerThanAnyRouteFileIsRefused() {
        val bytes = zip("routes/0" to ByteArray(MAX_ROUTE_BYTES + 1))
        assertThrows(IOException::class.java) { items(bytes) }
    }

    @Test
    fun anEntryTheAppDoesNotKnowCannotUnpackWithoutALimit() {
        val bytes = zip("padding.bin" to ByteArray(MAX_ROUTE_BYTES + 1), "routes/0" to "kept".toByteArray())
        assertThrows(IOException::class.java) { items(bytes) }
    }

    @Test
    fun aBackupWithMoreEntriesThanRoutesFitIsRefused() {
        val entries = Array(BACKUP_MAX_ROUTES + 100) { "extra/$it" to ByteArray(0) }
        assertThrows(IOException::class.java) { items(zip(*entries)) }
    }

    @Test
    fun choicesWithoutAVersionAreDamagedAndNotRestoredAsDefaults() {
        for (damaged in listOf("", "theme\tDark", "$KEY_VERSION\tnot a number")) {
            assertThrows(IOException::class.java) { items(zip("settings.tsv" to damaged.toByteArray())) }
        }
    }

    @Test
    fun aFileThatIsNotABackupHasNothingInIt() {
        assertEquals(emptyList<BackupItem>(), items("not a zip".toByteArray()))
    }

    @Test
    fun valuesFromAFileThatAreNotChoicesFallBackToTheDefaults() {
        val read =
            preferencesOf(mapOf("theme" to "Purple", "speed_alert_kph" to "900", "profile_name" to "  A\u0000na  ", "muted" to "yes"))
        assertEquals(Preferences(profileName = "Ana"), read)
        assertNull(read.speedAlertKph)
    }

    @Test
    fun tripsAndRefusedPlacesComeBack() {
        val trips = listOf(TripEntry(9L, 1200.0, 300.0, true, "Coast road"), TripEntry(3L, 800.0, 100.0, false, null))
        val found =
            items(
                backup {
                    trips(trips)
                    refused("a list")
                },
            )
        assertEquals(trips, (found[0] as BackupItem.Trips).trips)
        assertEquals("a list", (found[1] as BackupItem.Refused).text)
    }

    @Test
    fun aVoiceIsAnArchiveOfItsOwnAndOneNotReadDoesNotHideTheNextItem() {
        val inner = zip("manifest.json" to "{}".toByteArray(), "clip.ogg" to ByteArray(100_000) { it.toByte() })
        val bytes =
            backup {
                voice("one") { out -> out.use { it.write(inner) } }
                voice("two") { it.write(inner) }
                route(0, "way".toByteArray())
            }
        BackupReader(ByteArrayInputStream(bytes)).use { reader ->
            val first = reader.next() as BackupItem.Voice
            assertEquals("one", first.id)
            // Closed by whoever reads it, which must not close the backup.
            assertArrayEquals(inner, first.archive.use { it.readBytes() })
            assertEquals("two", (reader.next() as BackupItem.Voice).id)
            assertEquals("way", String((reader.next() as BackupItem.Route).bytes))
            assertNull(reader.next())
        }
    }

    @Test
    fun aBackupGivesBackTheMarksThePlansAndTheAnswers() {
        val mark = OwnAlert(1uL, OwnAlertKind.HOLE, 48.8584, 2.2945, 90.0)
        val plan = PlannedDrive("p", "Coast", timeMillis = 5_000, arrive = false, driveSeconds = 60, routeId = "3")
        val answer = KeptAsDrawn(7, listOf(KeptAsDrawn.Kept(ProblemKind.NO_ROAD, null, 10.0, 20.0)), rules = "way 1")
        val items =
            items(
                backup {
                    ownAlerts(listOf(mark))
                    route(3, "route".toByteArray())
                    plans(listOf(plan))
                    answers(listOf(RouteAnswers(3, reversed = true, answer)))
                },
            )

        assertEquals(listOf(mark.copy(id = 0uL)), (items[0] as BackupItem.OwnAlerts).alerts.map { it.copy(id = 0uL) })
        assertEquals(3, (items[1] as BackupItem.Route).number)
        assertEquals(listOf(plan), (items[2] as BackupItem.Plans).plans)
        val back = (items[3] as BackupItem.Answers).answers.single()
        assertEquals(3 to true, back.number to back.reversed)
        assertEquals(answer.copy(rules = null), back.kept)
    }

    @Test
    fun aPlanFollowsItsRouteToItsNewIdAndIsLeftOutWithoutIt() {
        val plan = PlannedDrive("p", "Coast", timeMillis = 5_000, arrive = false, driveSeconds = 60, routeId = "3")
        assertEquals("new", plan.withRoute { "new" }?.routeId)
        assertNull(plan.withRoute { null })
        assertEquals("p", plan.copy(routeId = null).withRoute { null }?.id)
    }
}
