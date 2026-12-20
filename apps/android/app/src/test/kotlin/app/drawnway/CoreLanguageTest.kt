package app.drawnway

import app.drawnway.core.Language
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class CoreLanguageTest(
    private val tag: String,
    private val expected: Language,
) {
    @Test
    fun mapsTheTagToTheClosestLanguageTheCoreSpeaks() {
        assertEquals(expected, coreLanguage(tag))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0} is {1}")
        fun cases(): List<Array<Any>> =
            listOf(
                arrayOf("en", Language.ENGLISH),
                arrayOf("pt-BR", Language.PORTUGUESE_BRAZIL),
                arrayOf("pt-PT", Language.PORTUGUESE_BRAZIL),
                arrayOf("es", Language.SPANISH),
                arrayOf("es-MX", Language.SPANISH),
                arrayOf("zh-CN", Language.CHINESE_SIMPLIFIED),
                // No voice of ours: English is the fallback, not an error.
                arrayOf("fr-FR", Language.ENGLISH),
                arrayOf("", Language.ENGLISH),
                arrayOf("und", Language.ENGLISH),
            )
    }
}
