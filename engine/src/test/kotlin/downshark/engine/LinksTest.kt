package downshark.engine

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Test

class LinksTest : ServerTest() {
    @Test fun `batch patterns`() {
        assertEquals(listOf("http://t/a08.jpg", "http://t/a09.jpg", "http://t/a10.jpg"), Links.expand("http://t/a[08-10].jpg"))
        assertEquals(listOf("http://t/9", "http://t/10"), Links.expand("http://t/[9-10]"))
        assertEquals(listOf("http://t/3", "http://t/1"), Links.expand("http://t/[3-1:2]"))
        assertEquals(listOf("http://t/a1", "http://t/a2", "http://t/b1", "http://t/b2"), Links.expand("http://t/[a-b][1-2]"))
        for (bad in listOf("http://t/[1-99999]", "http://t/[1-100][1-100]", "http://t/[1-3:0]", "ftp://t/[1-2]", "http://t/[0-99999999999]")) assertThrows(bad, IllegalArgumentException::class.java) { Links.expand(bad) }
    }

    @Test fun `links in text`() = assertEquals(
        listOf("https://a.test/x_(1).mp4", "http://b.test/y?z=1&w=2", "magnet:?xt=urn:btih:abc&dn=n", "https://c.test/d"),
        Links.extract("See (https://a.test/x_(1).mp4), http://b.test/y?z=1&w=2. <a href=\"magnet:?xt=urn:btih:abc&dn=n\"> [https://c.test/d] https://c.test/d"))

    @Test fun `cookies file`() {
        val c = Links.cookies("# Netscape HTTP Cookie File\n.a.test\tTRUE\t/\tTRUE\t4102444800\tsid\tv=1\n#HttpOnly_b.test\tFALSE\t/p\tFALSE\t0\tx\ty\nbroken line\n")
        assertEquals(2, c.size)
        assertEquals("https://a.test/", c[0].first); assertTrue(c[0].second.startsWith("sid=v=1; Path=/; Domain=a.test; Secure; Max-Age="))
        assertEquals("http://b.test/p" to "x=y; Path=/p; HttpOnly", c[1])
    }

    @Test fun `html links`() {
        val l = Grabber.parse("""<base href="/dir/"><!-- <a href="no.html"> --><a class=x href='a.pdf?x=1&amp;y=2'>The <b>file</b></a><img data-src=pic.jpg srcset="s1.jpg 1x, s2.jpg 2x" alt="Pic"><a href="javascript:void(0)">j</a><a href="#top">t</a><script>var s='<a href="no2.html">'</script>""", "http://t/page/")
        assertEquals(listOf("a.pdf?x=1&y=2", "pic.jpg", "s1.jpg", "s2.jpg").map { "http://t/dir/$it" }, l.map { it.url })
        assertEquals("The file", l[0].text)
    }

    @Test fun `grabber follows the site to the chosen depth`() {
        hook = { r ->
            fun html(b: String) = MockResponse().setHeader("Content-Type", "text/html").setBody(b)
            when (r.path) {
                "/" -> html("<a href='/one.html'>1</a><a href='/broken.html'>b</a><a href='http://elsewhere.invalid/'>e</a><a href='/f0.zip'>f</a>")
                "/one.html" -> html("<a href='/'>home</a><a href='/two.html'>2</a><a href='/f1.zip'>f</a>")
                "/two.html" -> html("<a href='/f2.zip'>f</a>")
                else -> MockResponse().setResponseCode(404)
            }
        }
        fun zips(depth: Int) = runBlocking { Grabber(Http()).run(url("/"), emptyMap(), depth) }.map { it.url.substringAfterLast('/') }.filter { it.endsWith("zip") }
        assertEquals(listOf("f0.zip"), zips(0)); assertEquals(listOf("f0.zip", "f1.zip"), zips(1))
        requests.clear(); assertEquals(listOf("f0.zip", "f1.zip", "f2.zip"), zips(2))
        assertEquals(requests.map { it.path }.toSet().size, requests.size); assertTrue(requests.none { it.path!!.endsWith("zip") })
    }
}
