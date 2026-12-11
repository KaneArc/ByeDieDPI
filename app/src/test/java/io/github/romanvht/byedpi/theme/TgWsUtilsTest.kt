package io.github.romanvht.byedpi.theme

import io.github.romanvht.byedpi.utility.TgWsUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TgWsUtilsTest {
    @Test
    fun parsesDcAddresses() {
        val parsed = TgWsUtils.parseDcIps("2:149.154.167.220, 4:149.154.167.220;1: 149.154.175.205\n5:10.0.0.1")
        assertEquals(
            mapOf("2" to "149.154.167.220", "4" to "149.154.167.220", "1" to "149.154.175.205", "5" to "10.0.0.1"),
            parsed
        )
    }

    @Test
    fun ignoresBrokenEntries() {
        assertTrue(TgWsUtils.parseDcIps("").isEmpty())
        assertTrue(TgWsUtils.parseDcIps("x:1.2.3.4, 2:999.1.1.1, 3:not-an-ip, 4").isEmpty())
        assertEquals(mapOf("2" to "1.2.3.4"), TgWsUtils.parseDcIps("x:1.2.3.4, 2:1.2.3.4"))
    }

    @Test
    fun validationRejectsAnyBadEntry() {
        assertTrue(TgWsUtils.isValidDcIps(""))
        assertTrue(TgWsUtils.isValidDcIps("2:149.154.167.220, 4:149.154.167.220"))
        assertFalse(TgWsUtils.isValidDcIps("2:149.154.167.220, oops"))
        assertFalse(TgWsUtils.isValidDcIps("2:300.1.1.1"))
    }
}
