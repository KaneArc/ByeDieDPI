package io.github.romanvht.byedpi.core.dns

import java.io.ByteArrayOutputStream

internal class DnsQuestion(
    val id: Int,
    val flags: Int,
    val name: String,
    val type: Int,
    val dnsClass: Int,
    val questionEnd: Int,
)

/** Minimal DNS wire format helpers (RFC 1035). Only what the engine needs. */
internal object DnsMessage {
    const val TYPE_A = 1
    const val TYPE_CNAME = 5
    const val TYPE_AAAA = 28
    const val TYPE_OPT = 41

    const val RCODE_NOERROR = 0
    const val RCODE_SERVFAIL = 2
    const val RCODE_NXDOMAIN = 3

    private const val BLOCK_TTL = 60

    private fun u16(msg: ByteArray, pos: Int): Int =
        ((msg[pos].toInt() and 0xFF) shl 8) or (msg[pos + 1].toInt() and 0xFF)

    private fun u32(msg: ByteArray, pos: Int): Long =
        (u16(msg, pos).toLong() shl 16) or u16(msg, pos + 2).toLong()

    private fun put16(out: ByteArrayOutputStream, value: Int) {
        out.write((value shr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun put32(out: ByteArrayOutputStream, value: Long) {
        put16(out, ((value shr 16) and 0xFFFF).toInt())
        put16(out, (value and 0xFFFF).toInt())
    }

    /** Reads a (possibly compressed) name. Returns the lowercase name and the offset right after it. */
    fun readName(msg: ByteArray, length: Int, start: Int): Pair<String, Int>? {
        val name = StringBuilder()
        var pos = start
        var end = -1
        var jumps = 0
        while (true) {
            if (pos >= length) return null
            val len = msg[pos].toInt() and 0xFF
            if (len == 0) {
                if (end < 0) end = pos + 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                if (pos + 1 >= length) return null
                if (end < 0) end = pos + 2
                pos = ((len and 0x3F) shl 8) or (msg[pos + 1].toInt() and 0xFF)
                jumps++
                if (jumps > 16) return null
                continue
            }
            if ((len and 0xC0) != 0) return null
            if (pos + 1 + len > length) return null
            if (name.isNotEmpty()) name.append('.')
            for (i in 1..len) {
                val c = (msg[pos + i].toInt() and 0xFF).toChar()
                name.append(if (c in 'A'..'Z') c + 32 else c)
            }
            if (name.length > 255) return null
            pos += 1 + len
        }
        return name.toString() to end
    }

    /** Parses a standard query with exactly one question. */
    fun parseQuestion(msg: ByteArray, length: Int): DnsQuestion? {
        if (length < 12) return null
        val flags = u16(msg, 2)
        if ((flags and 0x8000) != 0) return null
        if (((flags shr 11) and 0xF) != 0) return null
        if (u16(msg, 4) != 1) return null
        val parsed = readName(msg, length, 12) ?: return null
        val end = parsed.second
        if (end + 4 > length) return null
        return DnsQuestion(u16(msg, 0), flags, parsed.first, u16(msg, end), u16(msg, end + 2), end + 4)
    }

    fun id(msg: ByteArray): Int = u16(msg, 0)

    /** Plain A query for [name] with a random id. */
    fun buildQuery(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        put16(out, (Math.random() * 0xFFFF).toInt())
        put16(out, 0x0100)
        put16(out, 1)
        put16(out, 0)
        put16(out, 0)
        put16(out, 0)
        for (label in name.split('.')) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        put16(out, TYPE_A)
        put16(out, 1)
        return out.toByteArray()
    }

    fun setId(msg: ByteArray, id: Int) {
        msg[0] = (id shr 8).toByte()
        msg[1] = id.toByte()
    }

    fun isResponse(msg: ByteArray, length: Int): Boolean = length >= 12 && (msg[2].toInt() and 0x80) != 0

    fun rcode(msg: ByteArray): Int = msg[3].toInt() and 0x0F

    fun isTruncated(msg: ByteArray): Boolean = (msg[2].toInt() and 0x02) != 0

    private fun synthesize(
        query: ByteArray,
        q: DnsQuestion,
        rcode: Int,
        truncated: Boolean = false,
        answerType: Int = 0,
        rdata: ByteArray? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream(q.questionEnd + 32)
        var flags = 0x8000 or (q.flags and 0x7900) or 0x0080 or rcode
        if (truncated) flags = flags or 0x0200
        put16(out, q.id)
        put16(out, flags)
        put16(out, 1)
        put16(out, if (rdata != null) 1 else 0)
        put16(out, 0)
        put16(out, 0)
        out.write(query, 12, q.questionEnd - 12)
        if (rdata != null) {
            put16(out, 0xC00C)
            put16(out, answerType)
            put16(out, 1)
            put32(out, BLOCK_TTL.toLong())
            put16(out, rdata.size)
            out.write(rdata)
        }
        return out.toByteArray()
    }

    fun blocked(query: ByteArray, q: DnsQuestion, nxdomain: Boolean): ByteArray = when {
        nxdomain -> synthesize(query, q, RCODE_NXDOMAIN)
        q.type == TYPE_A -> synthesize(query, q, RCODE_NOERROR, answerType = TYPE_A, rdata = ByteArray(4))
        q.type == TYPE_AAAA -> synthesize(query, q, RCODE_NOERROR, answerType = TYPE_AAAA, rdata = ByteArray(16))
        else -> synthesize(query, q, RCODE_NOERROR)
    }

    /** Answer with a custom address (4 or 16 bytes). A mismatching record type gets an empty answer. */
    fun mapped(query: ByteArray, q: DnsQuestion, address: ByteArray): ByteArray = when {
        q.type == TYPE_A && address.size == 4 -> synthesize(query, q, RCODE_NOERROR, answerType = TYPE_A, rdata = address)
        q.type == TYPE_AAAA && address.size == 16 -> synthesize(query, q, RCODE_NOERROR, answerType = TYPE_AAAA, rdata = address)
        else -> synthesize(query, q, RCODE_NOERROR)
    }

    fun failure(query: ByteArray, q: DnsQuestion): ByteArray = synthesize(query, q, RCODE_SERVFAIL)

    fun truncated(query: ByteArray, q: DnsQuestion): ByteArray = synthesize(query, q, RCODE_NOERROR, truncated = true)

    private class Record(val type: Int, val ttlPos: Int, val rdataPos: Int, val rdataLen: Int, val section: Int)

    /** Walks answer, authority and additional records. Returns null when the message is malformed. */
    private fun records(msg: ByteArray, length: Int): List<Record>? {
        if (length < 12) return null
        val counts = intArrayOf(u16(msg, 6), u16(msg, 8), u16(msg, 10))
        var pos = 12
        repeat(u16(msg, 4)) {
            val name = readName(msg, length, pos) ?: return null
            pos = name.second + 4
            if (pos > length) return null
        }
        val result = ArrayList<Record>()
        for (section in 0..2) {
            for (i in 0 until counts[section]) {
                val name = readName(msg, length, pos) ?: return null
                val fixed = name.second
                if (fixed + 10 > length) return null
                val rdataLen = u16(msg, fixed + 8)
                val rdataPos = fixed + 10
                if (rdataPos + rdataLen > length) return null
                result.add(Record(u16(msg, fixed), fixed + 4, rdataPos, rdataLen, section))
                pos = rdataPos + rdataLen
            }
        }
        return result
    }

    fun cnames(msg: ByteArray, length: Int): List<String> {
        val result = ArrayList<String>()
        for (record in records(msg, length) ?: return result) {
            if (record.section == 0 && record.type == TYPE_CNAME) {
                readName(msg, length, record.rdataPos)?.let { result.add(it.first) }
            }
        }
        return result
    }

    /** Raw A and AAAA addresses of the answer section. */
    fun addresses(msg: ByteArray, length: Int): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        for (record in records(msg, length) ?: return result) {
            if (record.section != 0) continue
            val isA = record.type == TYPE_A && record.rdataLen == 4
            val isAaaa = record.type == TYPE_AAAA && record.rdataLen == 16
            if (isA || isAaaa) result.add(msg.copyOfRange(record.rdataPos, record.rdataPos + record.rdataLen))
        }
        return result
    }

    /** Smallest TTL of answer and authority records, or -1 when there are none. */
    fun minTtl(msg: ByteArray, length: Int): Long {
        var min = -1L
        for (record in records(msg, length) ?: return -1L) {
            if (record.section > 1 || record.type == TYPE_OPT) continue
            val ttl = u32(msg, record.ttlPos)
            if (min < 0 || ttl < min) min = ttl
        }
        return min
    }

    /** Copy of the message with all TTLs reduced by [seconds] (never below 1). */
    fun withTtlReduced(msg: ByteArray, seconds: Long): ByteArray {
        val copy = msg.copyOf()
        for (record in records(copy, copy.size) ?: return copy) {
            if (record.type == TYPE_OPT) continue
            val ttl = (u32(copy, record.ttlPos) - seconds).coerceAtLeast(1L)
            copy[record.ttlPos] = (ttl shr 24).toByte()
            copy[record.ttlPos + 1] = (ttl shr 16).toByte()
            copy[record.ttlPos + 2] = (ttl shr 8).toByte()
            copy[record.ttlPos + 3] = ttl.toByte()
        }
        return copy
    }
}
