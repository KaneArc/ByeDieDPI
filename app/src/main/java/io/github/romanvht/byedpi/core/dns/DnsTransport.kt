package io.github.romanvht.byedpi.core.dns

import io.github.romanvht.byedpi.data.DnsServer
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Sends a DNS query to one upstream server over UDP, TCP, DNS-over-TLS or DNS-over-HTTPS.
 * When [proxyHost] is set, all TCP based transports go through that SOCKS5 proxy (ByeDPI),
 * so the TLS handshake of DoT/DoH benefits from DPI bypass. Plain UDP servers are queried over TCP then.
 */
internal class DnsTransport(
    private val proxyHost: String?,
    private val proxyPort: Int,
    private val timeoutMs: Int,
) : Closeable {
    private class Connection(val socket: Socket, val input: InputStream, val output: OutputStream) {
        var lastUsed = System.nanoTime()
    }

    private val pool = HashMap<String, ArrayDeque<Connection>>()

    fun query(server: DnsServer, query: ByteArray): ByteArray = when (server.protocol) {
        DnsServer.Protocol.UDP -> if (proxyHost != null) streamQuery(server, query, false) else udpQuery(server, query)
        DnsServer.Protocol.DOT -> streamQuery(server, query, true)
        DnsServer.Protocol.DOH -> dohQuery(server, query)
    }

    override fun close() {
        synchronized(pool) {
            pool.values.forEach { queue -> queue.forEach { closeQuietly(it) } }
            pool.clear()
        }
    }

    // UDP

    private fun udpQuery(server: DnsServer, query: ByteArray): ByteArray {
        val target = InetSocketAddress(server.address, server.port)
        if (target.isUnresolved) throw UnknownHostException(server.address)
        val socket = DatagramSocket()
        try {
            socket.soTimeout = timeoutMs
            socket.send(DatagramPacket(query, query.size, target))
            val buffer = ByteArray(4096)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (true) {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                if (packet.length >= 12 && packet.address == target.address &&
                    DnsMessage.id(buffer) == DnsMessage.id(query)
                ) {
                    val response = buffer.copyOf(packet.length)
                    return if (DnsMessage.isTruncated(response)) streamQuery(server, query, false) else response
                }
                if (System.nanoTime() > deadline) throw SocketTimeoutException()
            }
        } finally {
            socket.close()
        }
    }

    // TCP and DoT: two byte length prefix

    private fun streamQuery(server: DnsServer, query: ByteArray, tls: Boolean): ByteArray {
        return withConnection(server, tls) { connection ->
            val out = ByteArrayOutputStream(query.size + 2)
            out.write(query.size shr 8)
            out.write(query.size and 0xFF)
            out.write(query)
            connection.output.write(out.toByteArray())
            connection.output.flush()
            val length = Socks5.readFully(connection.input, 2).let {
                ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF)
            }
            if (length < 12) throw IOException("Short DNS response")
            Pair(Socks5.readFully(connection.input, length), true)
        }
    }

    // DoH: HTTP/1.1 POST with application/dns-message

    private fun dohQuery(server: DnsServer, query: ByteArray): ByteArray {
        val body = query.copyOf()
        body[0] = 0
        body[1] = 0
        val hostHeader = server.tlsHost.let { if (it.contains(':')) "[$it]" else it } +
                if (server.port != 443) ":${server.port}" else ""
        val head = "POST ${server.dohPath} HTTP/1.1\r\n" +
                "Host: $hostHeader\r\n" +
                "User-Agent: ByeByeDPI\r\n" +
                "Accept: application/dns-message\r\n" +
                "Content-Type: application/dns-message\r\n" +
                "Content-Length: ${body.size}\r\n\r\n"
        val response = withConnection(server, true) { connection ->
            connection.output.write(head.toByteArray(Charsets.US_ASCII) + body)
            connection.output.flush()
            readHttpResponse(connection.input)
        }
        DnsMessage.setId(response, DnsMessage.id(query))
        return response
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("Unexpected end of stream")
            if (b == '\n'.code) break
            if (b != '\r'.code) line.write(b)
            if (line.size() > 8192) throw IOException("Header too long")
        }
        return line.toString(Charsets.ISO_8859_1.name())
    }

    private fun readHttpResponse(input: InputStream): Pair<ByteArray, Boolean> {
        val status = readLine(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad HTTP response")
        var contentLength = -1
        var chunked = false
        var keepAlive = true
        while (true) {
            val header = readLine(input)
            if (header.isEmpty()) break
            val name = header.substringBefore(':').trim().lowercase()
            val value = header.substringAfter(':', "").trim().lowercase()
            when (name) {
                "content-length" -> contentLength = value.toIntOrNull() ?: -1
                "transfer-encoding" -> chunked = value.contains("chunked")
                "connection" -> if (value.contains("close")) keepAlive = false
            }
        }
        if (status != 200) throw IOException("DoH HTTP $status")

        val body = ByteArrayOutputStream()
        when {
            chunked -> {
                while (true) {
                    val size = readLine(input).substringBefore(';').trim().toIntOrNull(16)
                        ?: throw IOException("Bad chunk")
                    if (size == 0) {
                        while (readLine(input).isNotEmpty()) {
                            // skip trailers
                        }
                        break
                    }
                    if (body.size() + size > MAX_BODY) throw IOException("Response too large")
                    body.write(Socks5.readFully(input, size))
                    readLine(input)
                }
            }
            contentLength in 0..MAX_BODY -> body.write(Socks5.readFully(input, contentLength))
            else -> throw IOException("Unsupported HTTP framing")
        }
        val data = body.toByteArray()
        if (data.size < 12) throw IOException("Short DNS response")
        return Pair(data, keepAlive)
    }

    // Connections

    /**
     * Runs [block] on a pooled or fresh connection. [block] returns the result and whether the connection
     * can be reused. A failure on a reused connection is retried once on a new one.
     */
    private fun <T> withConnection(server: DnsServer, tls: Boolean, block: (Connection) -> Pair<T, Boolean>): T {
        var connection = acquire(server)
        var reused = connection != null
        while (true) {
            val current = connection ?: open(server, tls)
            try {
                val (result, keep) = block(current)
                if (keep) release(server, current) else closeQuietly(current)
                return result
            } catch (e: IOException) {
                closeQuietly(current)
                if (!reused) throw e
                reused = false
                connection = null
            }
        }
    }

    private fun open(server: DnsServer, tls: Boolean): Connection {
        val raw = if (proxyHost != null) {
            Socks5.connect(proxyHost, proxyPort, server.address, server.port, timeoutMs)
        } else {
            Socket().also {
                try {
                    it.connect(InetSocketAddress(server.address, server.port), timeoutMs)
                    it.soTimeout = timeoutMs
                    it.tcpNoDelay = true
                } catch (e: IOException) {
                    it.close()
                    throw e
                }
            }
        }
        var socket = raw
        try {
            if (tls || server.protocol == DnsServer.Protocol.DOH) {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(raw, server.tlsHost, server.port, true) as SSLSocket
                socket = ssl
                ssl.soTimeout = timeoutMs
                ssl.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(server.tlsHost, ssl.session)) {
                    throw SSLPeerUnverifiedException("Certificate does not match ${server.tlsHost}")
                }
            }
            return Connection(socket, socket.getInputStream(), socket.getOutputStream())
        } catch (e: Throwable) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
            throw e
        }
    }

    private fun acquire(server: DnsServer): Connection? = synchronized(pool) {
        val queue = pool[server.key] ?: return null
        while (queue.isNotEmpty()) {
            val connection = queue.removeLast()
            if (System.nanoTime() - connection.lastUsed < IDLE_NANOS && !connection.socket.isClosed) return connection
            closeQuietly(connection)
        }
        null
    }

    private fun release(server: DnsServer, connection: Connection) {
        connection.lastUsed = System.nanoTime()
        val keep = synchronized(pool) {
            val queue = pool.getOrPut(server.key) { ArrayDeque() }
            if (queue.size < MAX_IDLE) {
                queue.addLast(connection)
                true
            } else false
        }
        if (!keep) closeQuietly(connection)
    }

    private fun closeQuietly(connection: Connection) {
        try {
            connection.socket.close()
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val MAX_BODY = 65_535
        const val MAX_IDLE = 4
        const val IDLE_NANOS = 20_000_000_000L
    }
}
