package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class RouteTollsTest {
    @Test
    fun anAmountIsWrittenInItsOwnCurrency() {
        assertEquals("€12.50", moneyText(12.5, "EUR", Locale.UK))
        assertTrue("12,50" in moneyText(12.5, "BRL", Locale.forLanguageTag("pt-BR")))
    }

    @Test
    fun aCurrencyNobodyKnowsIsNamedByItsLetters() {
        assertEquals("12.5 QQQ", moneyText(12.5, "QQQ", Locale.UK))
    }

    @Test
    fun thePeopleInTheCarAreKeptAndToldToTheCore() {
        val two = Preferences(aboard = Aboard.Two)
        assertEquals(Aboard.Two, preferencesOf(two.toValues()).aboard)
        assertEquals(2.toUByte(), two.routeOptions.aboard)
        assertEquals(1.toUByte(), Preferences().routeOptions.aboard)
    }
}
