package io.github.romanvht.byedpi.dns

import io.github.romanvht.byedpi.core.dns.DnsMessage
import io.github.romanvht.byedpi.core.dns.DomainSet
import io.github.romanvht.byedpi.core.dns.ListParser
import io.github.romanvht.byedpi.core.tunnel.PacketUtils
import io.github.romanvht.byedpi.data.DnsServer
import io.github.romanvht.byedpi.data.HostEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsEngineTest {
    @Test
    fun parsesServerFormats() {
        val doh = DnsServer.parse("[1.1.1.1]::443::DOH::https://cloudflare-dns.com/dns-query")!!
        assertEquals(DnsServer.Protocol.DOH, doh.protocol)
        assertEquals("cloudflare-dns.com", doh.tlsHost)
        assertEquals("/dns-query", doh.dohPath)

        val dot = DnsServer.parse("tls://dns.google")!!
        assertEquals(853, dot.port)
        assertEquals("dns.google", dot.tlsHost)

        val udp = DnsServer.parse("8.8.8.8:5353")!!
        assertEquals(5353, udp.port)
        assertEquals(DnsServer.Protocol.UDP, udp.protocol)

        assertFalse(DnsServer.parse("~9.9.9.9")!!.enabled)
        assertEquals("2001:4860:4860::8888", DnsServer.parse("2001:4860:4860::8888")!!.address)
        assertNull(DnsServer.parse("# comment"))
        assertNull(DnsServer.parse("1.1.1.1::99999::UDP"))
    }

    @Test
    fun serverSpecRoundTrips() {
        for (server in DnsServer.DEFAULTS + DnsServer.PRESETS.map { it.second }) {
            assertEquals(server, DnsServer.parse(server.toSpec()))
        }
    }

    @Test
    fun parsesListFormats() {
        assertEquals(listOf("ads.example.com"), ListParser.blockedDomains("0.0.0.0 ads.example.com # x"))
        assertEquals(listOf("a.example.com", "b.example.com"), ListParser.blockedDomains("127.0.0.1 a.example.com b.example.com"))
        assertEquals(listOf("example.com"), ListParser.blockedDomains("*.Example.com"))
        assertEquals(listOf("tracker.net"), ListParser.blockedDomains("||tracker.net^"))
        assertTrue(ListParser.blockedDomains("||tracker.net^\$third-party").isEmpty())
        assertTrue(ListParser.blockedDomains("0.0.0.0 localhost").isEmpty())
        assertTrue(ListParser.blockedDomains("192.168.1.2 nas.home").isEmpty())
        assertTrue(ListParser.blockedDomains("example.com##.banner").isEmpty())
        assertTrue(ListParser.blockedDomains("# comment").isEmpty())
    }

    @Test
    fun domainSetMatchesSuffixes() {
        val builder = DomainSet.Builder()
        builder.add("ads.example.com")
        builder.add("tracker.net")
        val set = builder.build()
        assertTrue(set.contains("ads.example.com"))
        assertTrue(set.contains("x.tracker.net", 2))
        assertFalse(set.contains("example.com"))
    }

    @Test
    fun hostEntriesRoundTrip() {
        for (line in listOf(">router.lan 192.168.1.1", "ads.example.com", "!safe.example.com")) {
            assertEquals(line, HostEntry.parseLine(line)!!.toLine())
        }
    }

    @Test
    fun buildsBlockedAnswers() {
        val query = DnsMessage.buildQuery("ads.example.com")
        val q = DnsMessage.parseQuestion(query, query.size)!!
        assertEquals("ads.example.com", q.name)
        assertEquals(DnsMessage.TYPE_A, q.type)

        val zero = DnsMessage.blocked(query, q, nxdomain = false)
        assertEquals(DnsMessage.RCODE_NOERROR, DnsMessage.rcode(zero))
        assertTrue(zero.takeLast(4).all { it.toInt() == 0 })
        assertEquals(DnsMessage.id(query), DnsMessage.id(zero))

        val nx = DnsMessage.blocked(query, q, nxdomain = true)
        assertEquals(DnsMessage.RCODE_NXDOMAIN, DnsMessage.rcode(nx))

        val mapped = DnsMessage.mapped(query, q, byteArrayOf(10, 0, 0, 7))
        assertEquals(7, mapped.last().toInt())
        assertNotNull(DnsMessage.parseQuestion(query, query.size))
        assertEquals(60L, DnsMessage.minTtl(zero, zero.size))
    }

    @Test
    fun ipv4HeaderChecksum() {
        val header = byteArrayOf(
            0x45, 0x00, 0x00, 0x73, 0x00, 0x00, 0x40, 0x00, 0x40, 0x11, 0x00, 0x00,
            0xc0.toByte(), 0xa8.toByte(), 0x00, 0x01, 0xc0.toByte(), 0xa8.toByte(), 0x00, 0xc7.toByte(),
        )
        assertEquals(0xb861, PacketUtils.checksum(header, 0, 20))
    }
}
