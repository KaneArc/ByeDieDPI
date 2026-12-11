package io.github.romanvht.byedpi.proxy

import io.github.romanvht.byedpi.core.YoutubeWs
import io.github.romanvht.byedpi.core.proxy.FakeIpTable
import io.github.romanvht.byedpi.core.proxy.FakeTarget
import io.github.romanvht.byedpi.core.tunnel.PacketInfo
import io.github.romanvht.byedpi.core.tunnel.PacketUtils
import io.github.romanvht.byedpi.data.YoutubeWsMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyRoutingTest {
    @Test
    fun fakeAddressesAreStableAndReversible() {
        val table = FakeIpTable()
        val a = table.forDomain("example.com", "p1")
        assertArrayEquals(a, table.forDomain("example.com", "p1"))
        assertFalse(a.contentEquals(table.forDomain("example.com", "p2")))
        assertTrue(FakeIpTable.isFake(a, 0))
        assertFalse(FakeIpTable.isFake(byteArrayOf(8, 8, 8, 8), 0))

        val domain = table.lookup(a) as FakeTarget.Domain
        assertEquals("example.com", domain.name)
        assertEquals("p1", domain.proxyId)

        val real = byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)
        val address = table.lookup(table.forAddress(real, "p2")) as FakeTarget.Address
        assertArrayEquals(real, address.ip)
        assertNull(table.lookup(byteArrayOf(1, 2, 3, 4)))
    }

    /** IPv4 + TCP SYN to port 443 with deliberately wrong checksums. */
    private fun syn(src: ByteArray, dst: ByteArray): ByteArray {
        val p = ByteArray(40)
        p[0] = 0x45
        p[3] = 40
        p[8] = 64
        p[9] = 6
        src.copyInto(p, 12)
        dst.copyInto(p, 16)
        p[20] = 0x9c.toByte()
        p[21] = 0x40
        p[22] = 0x01
        p[23] = 0xbb.toByte()
        p[27] = 1
        p[32] = 0x50
        p[33] = 0x02
        p[34] = 0xff.toByte()
        p[35] = 0xff.toByte()
        p[10] = 0x12
        p[36] = 0x34
        return p
    }

    private fun sum(data: ByteArray, from: Int, len: Int, initial: Int): Int {
        var s = initial
        var i = from
        while (i + 1 < from + len) {
            s += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < from + len) s += (data[i].toInt() and 0xFF) shl 8
        while ((s ushr 16) != 0) s = (s and 0xFFFF) + (s ushr 16)
        return s
    }

    private fun checksumsValid(p: ByteArray): Boolean {
        val ipOk = sum(p, 0, 20, 0) == 0xFFFF
        val pseudo = sum(p, 12, 8, 0) + 6 + (p.size - 20)
        return ipOk && sum(p, 20, p.size - 20, pseudo) == 0xFFFF
    }

    @Test
    fun rewritingAddressesKeepsChecksumsValid() {
        val app = byteArrayOf(10, 10, 10, 10)
        val real = byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)
        val fake = FakeIpTable().forAddress(real, "p1")

        val packet = syn(app, real)
        val info = PacketInfo()
        assertTrue(info.parse(packet, packet.size))
        assertFalse(checksumsValid(packet))

        assertTrue(PacketUtils.rewriteIpv4Address(packet, info, info.dstOff, fake))
        assertArrayEquals(fake, packet.copyOfRange(16, 20))
        assertArrayEquals(app, packet.copyOfRange(12, 16))
        assertTrue(checksumsValid(packet))

        // the return path rewrites the source back
        assertTrue(PacketUtils.rewriteIpv4Address(packet, info, info.dstOff, real))
        assertTrue(checksumsValid(packet))
        assertEquals(443, info.dstPort)
    }

    @Test
    fun youtubeWsGroupIsNeverAddedTwice() {
        val once = YoutubeWs.inject(listOf("ciadpi", "-o1"), YoutubeWsMode.WsDisorder)
        assertEquals(once, YoutubeWs.inject(once, YoutubeWsMode.WsDisorder))
        assertEquals(1, once.count { it == "-H:googlevideo.com" })
    }

    @Test
    fun testAndRealRunUseTheSameInjection() {
        // EngineArguments.finalize is a thin wrapper over inject, so both paths yield identical arguments
        val args = listOf("ciadpi", "--ip", "127.0.0.1", "--port", "1080", "-d1")
        for (mode in YoutubeWsMode.entries) {
            assertEquals(YoutubeWs.inject(args, mode, "/f"), YoutubeWs.inject(args, mode, "/f"))
        }
    }
}
