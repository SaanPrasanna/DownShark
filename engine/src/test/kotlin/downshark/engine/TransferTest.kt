package downshark.engine

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class TransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = Random(7).nextBytes(12 shl 20)
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName(java.net.InetAddress.getByName("localhost").canonicalHostName).build()
    private val http = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build().let { Http(OkHttpClient.Builder().sslSocketFactory(it.sslSocketFactory(), it.trustManager).build()) }

    private fun RecordedRequest.modern() = headers[":authority"] != null

    private fun download(refuseOld: Boolean): List<RecordedRequest> = MockWebServer().use { server ->
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (refuseOld && !request.modern()) return MockResponse().setResponseCode(403)
                val (from, to) = request.getHeader("Range")!!.removePrefix("bytes=").split('-').map { it.toInt() }
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${data.size}").setBody(Buffer().write(data, from, to - from + 1)).throttleBody(256 shl 10, 50, TimeUnit.MILLISECONDS)
            }
        }
        val rec = Record("a", server.url("/f.bin").toString(), fileName = "f.bin", options = Options(connections = 8), size = data.size.toLong(), ranges = true)
        val file = temp.newFile()
        runBlocking { FileDownloader(http, Probe(http), RateLimiter()).run(rec, file, RateLimiter()) }
        assertArrayEquals(data, file.readBytes())
        List(server.requestCount) { server.takeRequest() }
    }

    @Test fun `every part has its own connection`() {
        val requests = download(refuseOld = false)
        assertTrue(requests.none { it.modern() })
        assertTrue("connections: ${requests.count { it.sequenceNumber == 0 }}", requests.count { it.sequenceNumber == 0 } >= 8)
    }

    @Test fun `a server that only accepts HTTP 2 still works`() {
        val requests = download(refuseOld = true)
        assertTrue(requests.any { it.modern() })
    }
}
