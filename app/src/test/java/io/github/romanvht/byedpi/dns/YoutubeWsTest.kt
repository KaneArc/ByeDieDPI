package io.github.romanvht.byedpi.dns

import io.github.romanvht.byedpi.core.YoutubeWs
import io.github.romanvht.byedpi.core.dns.DnsMessage
import io.github.romanvht.byedpi.data.YoutubeWsMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeWsTest {
    @Test
    fun defaultModeIsDisorder() {
        assertEquals(YoutubeWsMode.WsDisorder, YoutubeWsMode.DEFAULT)
        assertEquals(YoutubeWsMode.WsDisorder, YoutubeWsMode.fromValue(null))
        assertEquals(YoutubeWsMode.WsDisorder, YoutubeWsMode.fromValue("garbage"))
        for (mode in YoutubeWsMode.entries) assertEquals(mode, YoutubeWsMode.fromValue(mode.value))
    }

    @Test
    fun matchesGooglevideoAndSubdomainsOnly() {
        assertTrue(YoutubeWs.matches("googlevideo.com"))
        assertTrue(YoutubeWs.matches("rr1---sn-abc.googlevideo.com"))
        assertFalse(YoutubeWs.matches("notgooglevideo.com"))
        assertFalse(YoutubeWs.matches("googlevideo.com.evil.net"))
        assertFalse(YoutubeWs.matches("youtube.com"))
    }

    @Test
    fun disabledChangesNothing() {
        val args = listOf("ciadpi", "--ip", "127.0.0.1", "-o1")
        assertEquals(args, YoutubeWs.inject(args, YoutubeWsMode.Disabled))
        assertTrue(YoutubeWs.groupArgs(YoutubeWsMode.Disabled).isEmpty())
    }

    @Test
    fun groupComesFirstAndIsFilteredToTlsPort443Googlevideo() {
        val args = listOf("ciadpi", "--ip", "127.0.0.1", "-o1")
        val result = YoutubeWs.inject(args, YoutubeWsMode.WsDisorder)
        assertEquals("ciadpi", result.first())
        assertEquals(listOf("--ip", "127.0.0.1", "-o1"), result.takeLast(3))
        val group = result.subList(1, result.size - 3)
        assertEquals(listOf("-Kt", "-V443", "-H:googlevideo.com", "-d1", "-d-11+se", "-An"), group)
    }

    @Test
    fun everyModeEndsItsGroup() {
        for (mode in YoutubeWsMode.entries.filter { it != YoutubeWsMode.Disabled }) {
            val group = YoutubeWs.groupArgs(mode, "/tmp/fake.bin")
            assertEquals("-An", group.last())
            assertTrue(group.contains("-H:googlevideo.com"))
        }
        assertTrue(YoutubeWs.groupArgs(YoutubeWsMode.WsFake, "/tmp/fake.bin").contains("-l/tmp/fake.bin"))
        assertTrue(YoutubeWs.groupArgs(YoutubeWsMode.WsFake, "/tmp/fake.bin").contains("-f1"))
        assertFalse(YoutubeWs.groupArgs(YoutubeWsMode.WsDisorder2).contains("-d-11+se"))
    }

    @Test
    fun midSldOffsetIsElevenBytesBeforeSniEnd() {
        // "googlevideo" starts 15 bytes before the end of the SNI (".com" is 4), its middle is +5, minus 1 => -11
        val sld = "googlevideo"
        assertEquals(-11, -(sld.length + ".com".length) + sld.length / 2 - 1)
    }

    @Test
    fun extractsAddressesFromAnswer() {
        val query = DnsMessage.buildQuery("rr1.googlevideo.com")
        val q = DnsMessage.parseQuestion(query, query.size)!!
        val answer = DnsMessage.mapped(query, q, byteArrayOf(74, 125, 1, 2))
        val addresses = DnsMessage.addresses(answer, answer.size)
        assertEquals(1, addresses.size)
        assertEquals(listOf<Byte>(74, 125, 1, 2), addresses[0].toList())
    }
}
