package io.github.romanvht.byedpi.core.tunnel

/** Parsed view of an IP packet. One instance is reused by the single reader thread. */
internal class PacketInfo {
    var ipv6 = false
    var ipHeaderLen = 0
    var protocol = 0
    var addrLen = 4
    var srcOff = 0
    var dstOff = 0
    var l4 = 0
    var length = 0
    var srcPort = 0
    var dstPort = 0
    var tcpFlags = 0
    var fragment = false

    val isTcp: Boolean get() = protocol == PacketUtils.PROTO_TCP
    val isUdp: Boolean get() = protocol == PacketUtils.PROTO_UDP

    fun parse(buf: ByteArray, len: Int): Boolean {
        if (len < 20) return false
        srcPort = 0
        dstPort = 0
        tcpFlags = 0
        fragment = false
        when (buf[0].toInt() shr 4) {
            4 -> {
                val ihl = (buf[0].toInt() and 0x0F) * 4
                val total = PacketUtils.u16(buf, 2)
                if (ihl < 20 || total < ihl || total > len) return false
                ipv6 = false
                ipHeaderLen = ihl
                length = total
                protocol = buf[9].toInt() and 0xFF
                addrLen = 4
                srcOff = 12
                dstOff = 16
                l4 = ihl
                fragment = (PacketUtils.u16(buf, 6) and 0x3FFF) != 0
            }
            6 -> {
                if (len < 40) return false
                val total = 40 + PacketUtils.u16(buf, 4)
                if (total > len) return false
                ipv6 = true
                ipHeaderLen = 40
                length = total
                protocol = buf[6].toInt() and 0xFF
                addrLen = 16
                srcOff = 8
                dstOff = 24
                l4 = 40
            }
            else -> return false
        }
        if (!fragment) {
            if (isTcp && length >= l4 + 20) {
                srcPort = PacketUtils.u16(buf, l4)
                dstPort = PacketUtils.u16(buf, l4 + 2)
                tcpFlags = buf[l4 + 13].toInt() and 0xFF
            } else if (isUdp && length >= l4 + 8) {
                srcPort = PacketUtils.u16(buf, l4)
                dstPort = PacketUtils.u16(buf, l4 + 2)
            }
        }
        return true
    }

    fun hasTransportHeader(): Boolean = !fragment && (isTcp && length >= l4 + 20 || isUdp && length >= l4 + 8)

    fun flowKey(buf: ByteArray): Long {
        var h = -3750763034362895579L
        fun mix(v: Int) {
            h = (h xor (v and 0xFF).toLong()) * 1099511628211L
        }
        mix(protocol)
        mix(srcPort shr 8); mix(srcPort)
        mix(dstPort shr 8); mix(dstPort)
        for (i in 0 until addrLen) mix(buf[srcOff + i].toInt())
        for (i in 0 until addrLen) mix(buf[dstOff + i].toInt())
        return h
    }
}

internal object PacketUtils {
    const val PROTO_TCP = 6
    const val PROTO_UDP = 17

    private const val TCP_FIN = 0x01
    private const val TCP_SYN = 0x02
    const val TCP_RST = 0x04
    private const val TCP_ACK = 0x10

    fun u16(b: ByteArray, p: Int): Int = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, p: Int): Long = (u16(b, p).toLong() shl 16) or u16(b, p + 2).toLong()

    private fun put16(b: ByteArray, p: Int, v: Int) {
        b[p] = (v shr 8).toByte()
        b[p + 1] = v.toByte()
    }

    private fun put32(b: ByteArray, p: Int, v: Long) {
        put16(b, p, ((v shr 16) and 0xFFFF).toInt())
        put16(b, p + 2, (v and 0xFFFF).toInt())
    }

    /** Sum of 16-bit words, not yet folded or inverted. */
    private fun sum(data: ByteArray, off: Int, len: Int, initial: Long): Long {
        var s = initial
        var i = off
        val end = off + len
        while (i + 1 < end) {
            s += u16(data, i)
            i += 2
        }
        if (i < end) s += (data[i].toInt() and 0xFF) shl 8
        return s
    }

    private fun fold(sum: Long): Int {
        var s = sum
        while ((s shr 16) != 0L) s = (s and 0xFFFF) + (s shr 16)
        return s.inv().toInt() and 0xFFFF
    }

    fun checksum(data: ByteArray, off: Int, len: Int): Int = fold(sum(data, off, len, 0))

    /** Layout of a generated packet: IP header followed by [l4Len] bytes of transport header and payload. */
    private fun newPacket(ipv6: Boolean, protocol: Int, src: ByteArray, dst: ByteArray, l4Len: Int): ByteArray {
        val ipLen = if (ipv6) 40 else 20
        val p = ByteArray(ipLen + l4Len)
        if (ipv6) {
            p[0] = 0x60
            put16(p, 4, l4Len)
            p[6] = protocol.toByte()
            p[7] = 64
            System.arraycopy(src, 0, p, 8, 16)
            System.arraycopy(dst, 0, p, 24, 16)
        } else {
            p[0] = 0x45
            put16(p, 2, ipLen + l4Len)
            p[6] = 0x40
            p[8] = 64
            p[9] = protocol.toByte()
            System.arraycopy(src, 0, p, 12, 4)
            System.arraycopy(dst, 0, p, 16, 4)
            put16(p, 10, checksum(p, 0, 20))
        }
        return p
    }

    private fun transportChecksum(p: ByteArray, ipv6: Boolean, protocol: Int, l4Len: Int): Int {
        val ipLen = if (ipv6) 40 else 20
        val addrLen = if (ipv6) 16 else 4
        val srcOff = if (ipv6) 8 else 12
        var s = sum(p, srcOff, addrLen * 2, 0)
        s += protocol.toLong()
        s += l4Len.toLong()
        s = sum(p, ipLen, l4Len, s)
        return fold(s)
    }

    /**
     * Replaces the address at [offset] (source or destination) of an IPv4 packet and fixes the IP header
     * and TCP checksums. Returns false when the packet cannot be rewritten (IPv6, IP options, not TCP).
     */
    fun rewriteIpv4Address(buf: ByteArray, info: PacketInfo, offset: Int, address: ByteArray): Boolean {
        if (info.ipv6 || info.ipHeaderLen != 20 || !info.isTcp || !info.hasTransportHeader()) return false
        System.arraycopy(address, 0, buf, offset, 4)
        put16(buf, 10, 0)
        put16(buf, 10, checksum(buf, 0, 20))
        val l4Len = info.length - info.l4
        put16(buf, info.l4 + 16, 0)
        // transportChecksum reads the addresses and the segment straight from the packet
        put16(buf, info.l4 + 16, transportChecksum(buf, false, PROTO_TCP, l4Len))
        return true
    }

    /** UDP datagram from [src]:[srcPort] to [dst]:[dstPort]. */
    fun buildUdp(
        ipv6: Boolean,
        src: ByteArray,
        dst: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray,
    ): ByteArray {
        val l4Len = 8 + payload.size
        val p = newPacket(ipv6, PROTO_UDP, src, dst, l4Len)
        val o = if (ipv6) 40 else 20
        put16(p, o, srcPort)
        put16(p, o + 2, dstPort)
        put16(p, o + 4, l4Len)
        System.arraycopy(payload, 0, p, o + 8, payload.size)
        if (ipv6) {
            val c = transportChecksum(p, true, PROTO_UDP, l4Len)
            put16(p, o + 6, if (c == 0) 0xFFFF else c)
        }
        return p
    }

    /** TCP reset answering the packet described by [info]. Returns null for packets that must not be answered. */
    fun buildTcpReset(info: PacketInfo, buf: ByteArray): ByteArray? {
        if (!info.isTcp || !info.hasTransportHeader() || (info.tcpFlags and TCP_RST) != 0) return null
        val l4 = info.l4
        val seq = u32(buf, l4 + 4)
        val ack = u32(buf, l4 + 8)
        val dataOffset = (buf[l4 + 12].toInt() shr 4 and 0x0F) * 4
        val payload = (info.length - l4 - dataOffset).coerceAtLeast(0)
        val flags = info.tcpFlags

        val src = buf.copyOfRange(info.dstOff, info.dstOff + info.addrLen)
        val dst = buf.copyOfRange(info.srcOff, info.srcOff + info.addrLen)
        val p = newPacket(info.ipv6, PROTO_TCP, src, dst, 20)
        val o = if (info.ipv6) 40 else 20
        put16(p, o, info.dstPort)
        put16(p, o + 2, info.srcPort)
        if ((flags and TCP_ACK) != 0) {
            put32(p, o + 4, ack)
            p[o + 13] = TCP_RST.toByte()
        } else {
            var next = seq + payload
            if ((flags and TCP_SYN) != 0) next++
            if ((flags and TCP_FIN) != 0) next++
            put32(p, o + 8, next and 0xFFFFFFFFL)
            p[o + 13] = (TCP_RST or TCP_ACK).toByte()
        }
        p[o + 12] = 0x50
        put16(p, o + 16, transportChecksum(p, info.ipv6, PROTO_TCP, 20))
        return p
    }
}
