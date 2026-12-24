package app.drawnway.region

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MapBasicsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun theLettersKeptAreFoundByTheAddressTheMapAsksWith() {
        val basics =
            MapBasics(
                folder.root,
                "https://tiles.invalid/planet",
                "https://tiles.invalid/fonts/{fontstack}/{range}.pbf",
                "Noto Sans Regular",
            )
        for (url in basics.urls) basics.keep(url, url.toByteArray())
        for (url in basics.urls) {
            val asked = url.toHttpUrl().toString()
            assertArrayEquals(url.toByteArray(), basics.kept(asked))
        }
        assertTrue(basics.isLetters(basics.urls.first()))
    }
}
