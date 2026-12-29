package downshark.engine

import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException

class PrivateDnsTest {
    private val web = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val proxy = LocalProxy(object : Dns { override fun lookup(hostname: String): List<InetAddress> { asked += hostname; if (hostname != "hidden.test") throw UnknownHostException(hostname); return listOf(InetAddress.getByName("127.0.0.1")) } })

    @After fun stop() { proxy.close(); web.shutdown() }

    private fun talk(text: String): String = Socket().use { s ->
        s.connect(InetSocketAddress("127.0.0.1", proxy.port), 3000); s.soTimeout = 5000
        s.getOutputStream().write(text.toByteArray()); s.getInputStream().readBytes().toString(Charsets.UTF_8)
    }

    @Test fun `plain pages go through with the path only`() {
        web.enqueue(MockResponse().setBody("hello").setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
        val answer = talk("POST http://hidden.test:${web.port}/a?b=1 HTTP/1.1\r\nHost: hidden.test\r\nProxy-Connection: keep-alive\r\nContent-Length: 3\r\n\r\nabc")
        assertTrue(answer, answer.endsWith("hello") && "\r\nConnection: close\r\n" in answer)
        val request = web.takeRequest()
        assertEquals("/a?b=1", request.path); assertEquals("abc", request.body.readUtf8())
        assertNull(request.getHeader("Proxy-Connection")); assertEquals("close", request.getHeader("Connection"))
        assertEquals(listOf("hidden.test"), asked.toList())
    }

    @Test fun `tunnels carry data both ways`() {
        web.enqueue(MockResponse().setBody("in the tunnel").setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_END))
        val answer = talk("CONNECT hidden.test:${web.port} HTTP/1.1\r\n\r\nGET /t HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(answer, answer.startsWith("HTTP/1.1 200") && answer.endsWith("in the tunnel"))
        assertEquals("/t", web.takeRequest().path)
    }

    @Test fun `unknown names and nonsense are refused`() {
        assertTrue(talk("CONNECT other.test:443 HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 502"))
        assertTrue(talk("GET /own HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 400"))
    }

    private fun reply(query: ByteArray, address: ByteArray): MockResponse {
        val type = query[query.size - 3].toInt()
        val out = Buffer().write(query, 0, 2).writeShort(0x8180).writeShort(1).writeShort(if (type == 1) 1 else 0).writeInt(0).write(query, 12, query.size - 12)
        if (type == 1) out.writeShort(0xC00C).writeShort(1).writeShort(1).writeInt(60).writeShort(4).write(address)
        return MockResponse().setHeader("Content-Type", "application/dns-message").setBody(out)
    }

    @Test fun `names are asked over https and blocked answers are errors`() {
        var address = byteArrayOf(93, 1, 2, 3)
        web.dispatcher = object : okhttp3.mockwebserver.Dispatcher() { override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = reply(request.body.readByteArray(), address) }
        val dns = PrivateDns(web.url("/dns-query").toString())
        assertEquals(listOf(InetAddress.getByName("93.1.2.3")), dns.lookup("example.com"))
        val count = web.requestCount
        dns.lookup("example.com"); assertEquals(count, web.requestCount)
        address = byteArrayOf(0, 0, 0, 0)
        assertThrows(UnknownHostException::class.java) { dns.lookup("ads.com") }
        assertEquals(listOf(InetAddress.getByName("10.0.0.1")), dns.lookup("10.0.0.1"))
    }

    @Test fun `guarded requests stay away from the home network and refused hosts`() {
        val http = Http()
        fun ask(host: String, ok: Boolean) = runBlocking { http.execute(Request.Builder().url("http://$host:${web.port}/").tag(Guard::class.java, Guard { ok }).build()) { it.code } }
        assertThrows(HostRefused::class.java) { ask("127.0.0.1", false) }
        assertEquals("Local address", assertThrows(IOException::class.java) { ask("127.0.0.1", true) }.message)
        assertEquals(0, web.requestCount)
    }
}
