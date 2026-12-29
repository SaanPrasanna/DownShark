package downshark.engine

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PrivateDns(address: String, known: List<String> = emptyList()) : Dns {
    private class Answer(val addresses: List<InetAddress>, val until: Long)

    private val answers = ConcurrentHashMap<String, Answer>()
    private val service = DnsOverHttps.Builder()
        .client(OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build())
        .url(address.toHttpUrl()).post(true)
        .apply { if (known.isNotEmpty()) bootstrapDnsHosts(known.map(InetAddress::getByName)) }
        .build()

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.trimEnd('.').lowercase()
        if (':' in host || ADDRESS.matches(host)) return listOf(InetAddress.getByName(host))
        if ('.' !in host || HOME.any { host.endsWith(it) }) return Dns.SYSTEM.lookup(host)
        val now = System.nanoTime()
        answers[host]?.takeIf { it.until - now > 0 }?.let { return it.addresses }
        val found = service.lookup(host).filter { !it.isAnyLocalAddress && !it.isLoopbackAddress }.sortedBy { it.address.size }
        if (found.isEmpty()) throw UnknownHostException("$host is blocked by the DNS service")
        if (answers.size > 500) answers.clear()
        answers[host] = Answer(found, now + TimeUnit.MINUTES.toNanos(3))
        return found
    }

    private companion object {
        val ADDRESS = Regex("\\d{1,3}(\\.\\d{1,3}){3}")
        val HOME = listOf(".local", ".lan", ".home", ".internal", ".localhost", ".home.arpa")
    }
}

class LocalProxy(private val dns: Dns) : Closeable {
    private val listener = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val pool = Executors.newCachedThreadPool { work -> Thread(work, "dns-proxy").apply { isDaemon = true } }
    val port get() = listener.localPort

    init {
        thread(name = "dns-proxy-listener", isDaemon = true) {
            while (!listener.isClosed) {
                val client = try { listener.accept() } catch (e: IOException) { if (listener.isClosed) break else continue }
                runCatching { pool.execute { serve(client) } }.onFailure { client.close() }
            }
        }
    }

    override fun close() { listener.close(); open.forEach { runCatching { it.close() } }; pool.shutdown() }

    private fun serve(client: Socket) {
        open += client
        var server: Socket? = null
        try {
            client.soTimeout = 30_000
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
            val lines = head(input) ?: return
            val first = lines[0].split(' ')
            if (first.size != 3) return refuse(client, "400 Bad Request")
            val tunnel = first[0] == "CONNECT"
            if (!tunnel && !first[1].startsWith("http://", true)) return refuse(client, "400 Bad Request")
            val rest = if (tunnel) first[1] else first[1].substring(7)
            val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, end).substringAfterLast('@')
            val number = Regex(":(\\d+)$").find(authority)
            val host = authority.removeSuffix(number?.value.orEmpty()).removeSurrounding("[", "]")
            val port = number?.groupValues?.get(1)?.toIntOrNull() ?: 80
            if (host.isEmpty() || port !in 1..65535) return refuse(client, "400 Bad Request")
            server = connect(host, port) ?: return refuse(client, "502 Bad Gateway")
            open += server
            if (tunnel) client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            else {
                val path = rest.substring(end).substringBefore('#').let { if (it.startsWith("/")) it else "/$it" }
                val kept = lines.drop(1).filter { it.substringBefore(':').trim().lowercase() !in HOP }
                server.getOutputStream().write((listOf("${first[0]} $path ${first[2]}") + kept + "Connection: close" + "" + "").joinToString("\r\n").toByteArray(Charsets.ISO_8859_1))
            }
            client.soTimeout = 0
            val target = server
            val up = pool.submit { pipe(input, target, client) }
            val answer = BufferedInputStream(target.getInputStream(), 16 * 1024)
            if (tunnel) pipe(answer, client, target) else {
                while (true) {
                    val reply = head(answer) ?: return
                    val interim = reply[0].split(' ').getOrNull(1).let { it != null && it.startsWith("1") && it != "101" }
                    val upgrade = " 101" in reply[0]
                    val sent = if (interim || upgrade) reply else reply.filter { it.substringBefore(':').trim().lowercase() !in HOP } + "Connection: close"
                    client.getOutputStream().write((sent + "" + "").joinToString("\r\n").toByteArray(Charsets.ISO_8859_1))
                    if (!interim) break
                }
                pipe(answer, client, target)
                client.close()
            }
            up.get()
        } catch (_: Exception) {
        } finally {
            open -= client; runCatching { client.close() }
            server?.let { s -> open -= s; runCatching { s.close() } }
        }
    }

    private fun connect(host: String, port: Int): Socket? {
        val addresses = try { dns.lookup(host) } catch (e: IOException) { return null }
        for (address in addresses.take(6)) {
            val socket = Socket()
            try { socket.tcpNoDelay = true; socket.connect(InetSocketAddress(address, port), 8_000); return socket } catch (e: IOException) { socket.close() }
        }
        return null
    }

    private fun pipe(from: InputStream, to: Socket, source: Socket) {
        try {
            val buffer = ByteArray(32 * 1024)
            val out = to.getOutputStream()
            while (true) { val n = from.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
            to.shutdownOutput()
        } catch (e: IOException) { runCatching { to.close() }; runCatching { source.close() } }
    }

    private fun head(input: InputStream): List<String>? {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val c = input.read()
            if (c < 0 || text.length > 64 * 1024) return null
            text.append(c.toChar())
        }
        return text.trimEnd().split("\r\n")
    }

    private fun refuse(client: Socket, reason: String) = client.getOutputStream().write("HTTP/1.1 $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())

    private companion object { val HOP = setOf("connection", "proxy-connection", "proxy-authorization", "keep-alive") }
}
