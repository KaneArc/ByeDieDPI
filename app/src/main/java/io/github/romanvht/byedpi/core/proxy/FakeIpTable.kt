package io.github.romanvht.byedpi.core.proxy

/** What a fake address stands for. */
internal sealed class FakeTarget(val proxyId: String) {
    /** A domain that matched a rule. The upstream proxy resolves it. */
    class Domain(val name: String, proxyId: String) : FakeTarget(proxyId)

    /** The real address of a connection of a proxied app. */
    class Address(val ip: ByteArray, proxyId: String) : FakeTarget(proxyId)
}

/**
 * Pool of fake IPv4 addresses (198.18.0.0/16). Routing decisions are carried through the tunnel inside the
 * destination address: the DNS engine answers rule domains with a fake address, the packet filter rewrites the
 * destination of proxied apps to one, and the proxy gateway turns it back into the real target.
 */
internal class FakeIpTable {
    private val size = 65_536
    private val keys = arrayOfNulls<String>(size)
    private val targets = arrayOfNulls<FakeTarget>(size)
    private val index = HashMap<String, Int>()
    private var next = 1

    /** Told about every entry that is created, so the gateway knows what each address stands for. */
    @Volatile
    var listener: ((slot: Int, target: FakeTarget) -> Unit)? = null

    @Synchronized
    fun forDomain(name: String, proxyId: String): ByteArray = allocate("d|$proxyId|$name") { FakeTarget.Domain(name, proxyId) }

    @Synchronized
    fun forAddress(ip: ByteArray, proxyId: String): ByteArray =
        allocate("a|$proxyId|${ip.joinToString(".") { (it.toInt() and 0xFF).toString() }}") { FakeTarget.Address(ip.copyOf(), proxyId) }

    @Synchronized
    fun lookup(ip: ByteArray, offset: Int = 0): FakeTarget? {
        if (!isFake(ip, offset)) return null
        return targets[((ip[offset + 2].toInt() and 0xFF) shl 8) or (ip[offset + 3].toInt() and 0xFF)]
    }

    private fun allocate(key: String, create: () -> FakeTarget): ByteArray {
        val slot = index[key] ?: run {
            val slot = next
            next = if (next >= size - 2) 1 else next + 1
            keys[slot]?.let { index.remove(it) }
            keys[slot] = key
            val target = create()
            targets[slot] = target
            listener?.invoke(slot, target)
            index[key] = slot
            slot
        }
        return byteArrayOf(198.toByte(), 18, (slot shr 8).toByte(), slot.toByte())
    }

    companion object {
        fun isFake(buf: ByteArray, offset: Int): Boolean =
            (buf[offset].toInt() and 0xFF) == 198 && buf[offset + 1].toInt() == 18
    }
}
