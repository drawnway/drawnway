package app.drawnway

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeavingNowTest {
    @Test
    fun `a way around a street closed today is not used on another day`() {
        for (list in listOf("", "-42 7")) {
            val mark = list.onlyOn("2027-01-10")
            assertTrue(mark.isGoodOn("2027-01-10"))
            assertFalse(mark.isGoodOn("2027-01-11"))
        }
        assertTrue("-42 7".isGoodOn("2027-01-11"))
    }
}
