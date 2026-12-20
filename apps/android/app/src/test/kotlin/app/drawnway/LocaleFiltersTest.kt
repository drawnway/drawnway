package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

class LocaleFiltersTest {
    // Unit tests run with the module directory as the working directory.
    private val buildScript = File("build.gradle.kts").readText()

    @Test
    fun theLanguagesInTheAppMatchTheLanguagesThePackageKeeps() {
        val declared = buildScript.let { LOCALE_FILTERS.find(it) }
        assertNotNull("localeFilters not found in app/build.gradle.kts", declared)
        val kept =
            QUOTED
                .findAll(declared!!.groupValues[1])
                // The resource folder writes "pt-rBR", the language tag "pt-BR".
                .map { it.groupValues[1].replace("-r", "-") }
                .toSet()
        assertEquals(AppLanguage.entries.map { it.tag }.toSet(), kept)
    }

    private companion object {
        val LOCALE_FILTERS = Regex("""localeFilters\s*\+=\s*listOf\(([^)]*)\)""")
        val QUOTED = Regex(""""([^"]+)"""")
    }
}
