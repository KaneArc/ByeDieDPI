package io.github.romanvht.byedpi.core.dns

import java.util.Arrays

/**
 * Compact immutable set of domain names. Only 64-bit hashes are stored (8 bytes per domain),
 * so even lists with millions of entries stay small. Lookups match a domain and all its parents.
 */
internal class DomainSet private constructor(private val hashes: LongArray) {
    val size: Int get() = hashes.size

    /** True when the domain starting at [from] is in the set. */
    fun contains(domain: String, from: Int = 0): Boolean =
        hashes.isNotEmpty() && Arrays.binarySearch(hashes, hash(domain, from)) >= 0

    class Builder {
        private var data = LongArray(1024)
        private var count = 0

        fun add(domain: String) {
            if (domain.isEmpty()) return
            if (count == data.size) data = data.copyOf(data.size * 2)
            data[count++] = hash(domain, 0)
        }

        fun build(): DomainSet {
            Arrays.sort(data, 0, count)
            var unique = 0
            for (i in 0 until count) {
                if (i == 0 || data[i] != data[i - 1]) data[unique++] = data[i]
            }
            return DomainSet(data.copyOf(unique))
        }
    }

    companion object {
        val EMPTY = DomainSet(LongArray(0))

        fun hash(text: String, from: Int): Long {
            var h = -3750763034362895579L
            for (i in from until text.length) {
                h = h xor text[i].code.toLong()
                h *= 1099511628211L
            }
            h = h xor (h ushr 33)
            h *= -49064778989728563L
            h = h xor (h ushr 33)
            h *= -4265267296055464877L
            h = h xor (h ushr 33)
            return h
        }
    }
}
