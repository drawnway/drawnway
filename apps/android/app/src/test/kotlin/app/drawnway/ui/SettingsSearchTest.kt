package app.drawnway.ui

import app.drawnway.R
import app.drawnway.RoadAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsSearchTest {
    private val names =
        mapOf(
            R.string.camera_alerts to "Avisar sobre radares",
            R.string.nearby_camera_alerts to "Avisar sobre radares perto da rota",
            R.string.language to "Idioma",
            R.string.settings_alerts to "Alertas e velocidade",
            R.string.speedometer to "Mostrar minha velocidade",
            R.string.tracker_address to "Endereço do servidor Traccar",
            R.string.cloud_help to "Para o Nextcloud e outros servidores com WebDAV.",
        )

    private fun found(query: String) = settingsNamed(query) { names[it] ?: "?" }.map { it.name }

    @Test
    fun aSettingIsFoundByAnyWordWithNoAccentOrCase() {
        assertEquals(listOf(R.string.camera_alerts, R.string.nearby_camera_alerts), found("RADARES avisar"))
        assertEquals(listOf(R.string.language), found("ídioma"))
        assertTrue(found("  ").isEmpty())
        assertTrue(found("helicóptero").isEmpty())
    }

    @Test
    fun whatIsKnownByTheNameOfItsServerIsFoundByIt() {
        assertEquals(listOf(R.string.tracker_title), found("traccar"))
        assertEquals(listOf(R.string.cloud_title), found("nextcloud"))
        assertEquals(listOf(R.string.cloud_title), found("webdav"))
    }

    @Test
    fun theOnesNamedSoComeBeforeTheOthersOfThePage() {
        val found = found("velocidade")
        assertEquals(R.string.speedometer, found.first())
        assertTrue(R.string.camera_alerts in found)
    }

    /** A new switch of the menu that nobody added to the list could not be found by its name. */
    @Test
    fun everySwitchOfTheMenuCanBeSearched() {
        val menu =
            listOf(
                "Menu",
                "MenuSections",
                "AlertsPage",
                "UsualTrip",
                "CalendarSection",
                "PlateSection",
                "LargeVehicleSection",
                "ElectricCarSection",
            )
        val label = Regex("""SwitchRow\(stringResource\(R\.string\.(\w+)\)""")
        val known = SETTINGS.mapTo(HashSet()) { it.name }
        for (file in menu) {
            for (match in label.findAll(File("src/main/kotlin/app/drawnway/ui/$file.kt").readText())) {
                val name = match.groupValues[1]
                assertTrue("$file: $name", R.string::class.java.getField(name).getInt(null) in known)
            }
        }
        for (alert in RoadAlert.entries) assertTrue(alert.name, alert.label in known)
        assertEquals("each one once", SETTINGS.size, known.size)
    }
}
