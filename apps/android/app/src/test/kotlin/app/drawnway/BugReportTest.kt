package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class BugReportTest {
    private val build = AppBuild("0.1.0", 100, "abc1234")
    private val phone = Phone("17", "Google", "Pixel 9 & more")

    @Test
    fun theFormIsFilledWithTheBuildAndThePhoneAndNothingElse() {
        val fields =
            URI(bugReportUrl(build, phone))
                .rawQuery
                .split('&')
                .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        // No field of the form that could carry a place or a route is ever filled.
        assertEquals(
            mapOf("template" to "bug_report.yml", "version" to "0.1.0 (100) abc1234", "device" to "Android 17, Google Pixel 9 & more"),
            fields,
        )
    }

    @Test
    fun theCopiedTextSaysTheSame() {
        assertEquals(
            "Drawnway version: 0.1.0 (100) abc1234\nDevice and Android version: Android 17, Google Pixel 9 & more",
            bugReportText(build, phone),
        )
    }
}
