package downshark.engine

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class FilterEngineTest {
    private val page = "https://news.example/story"
    private fun of(text: String, trusted: Boolean = true) = FilterEngine.load(listOf(FilterSource(trusted) { text.trimIndent().reader() }))
    private fun FilterEngine.blocks(url: String, load: Int = Load.SCRIPT, from: String = page) = check(url, load, from) != null

    @Test fun `hosts and address patterns`() {
        val f = of("""
            ! comment
            [Adblock Plus 2.0]
            127.0.0.1 localhost hostsfile.test
            plain.test
            ||ads.net^
            ||cdn.site^${'$'}third-party
            /banner/*/ad_
            |https://start.test/x
            .swf|
            -ad-unit^
            /track[0-9]+\.js/
            ||path.test/ads/*.js${'$'}script
        """)
        listOf("https://a.hostsfile.test/x", "https://plain.test/", "https://ads.net/a", "https://x.ADS.net:8080/a?b", "https://cdn.site/lib", "https://q.org/banner/77/ad_1.png", "https://start.test/xy", "https://q.org/a.swf",
            "https://q.org/x-ad-unit?z", "https://q.org/x-ad-unit", "https://q.org/track12.js", "https://s.path.test/ads/q/z.js").forEach { assertTrue(it, f.blocks(it)) }
        listOf("https://notads.net/a", "https://ads.net.evil.org/", "https://q.org/?u=https://start.test/x", "https://q.org/a.swf?x", "https://q.org/x-ad-units", "https://q.org/track.js", "https://localhost/").forEach { assertFalse(it, f.blocks(it)) }
        assertFalse(f.blocks("https://cdn.site/lib", from = "https://www.cdn.site/"))
        assertFalse(f.blocks("https://path.test/ads/a.js", Load.IMAGE))
    }

    @Test fun `limits and exceptions`() {
        val f = of("""
            ||a.test^${'$'}script,domain=one.org|~sub.one.org|shop.*
            ||b.test^
            @@||b.test/ok/${'$'}script
            ||b.test/ok/evil${'$'}important
            *${'$'}script,3p,denyallow=good.test,domain=strict.org
            ||gone.test^
            ||gone.test^${'$'}badfilter
            /gone.js${'$'}script
            /gone.js${'$'}script,badfilter
            ||c.test^${'$'}~image
            ||t.test^${'$'}to=x.t.test
            /case/A${'$'}match-case
            ||hdr.test^${'$'}csp=script-src 'none'
        """)
        assertTrue(f.blocks("https://a.test/", from = "https://www.one.org/")); assertFalse(f.blocks("https://a.test/", from = "https://sub.one.org/")); assertTrue(f.blocks("https://a.test/", from = "https://my.shop.co.uk/")); assertFalse(f.blocks("https://a.test/"))
        assertTrue(f.blocks("https://b.test/x")); assertFalse(f.blocks("https://b.test/ok/x")); assertTrue(f.blocks("https://b.test/ok/evil"))
        assertTrue(f.blocks("https://any.test/", from = "https://strict.org/")); assertFalse(f.blocks("https://good.test/", from = "https://strict.org/")); assertFalse(f.blocks("https://cdn.strict.org/", from = "https://strict.org/"))
        assertFalse(f.blocks("https://gone.test/")); assertFalse(f.blocks("https://q.org/gone.js"))
        assertTrue(f.blocks("https://c.test/")); assertFalse(f.blocks("https://c.test/", Load.IMAGE))
        assertTrue(f.blocks("https://x.t.test/")); assertFalse(f.blocks("https://y.t.test/"))
        assertTrue(f.blocks("https://q.org/case/A")); assertFalse(f.blocks("https://q.org/case/a")); assertFalse(f.blocks("https://hdr.test/"))
    }

    @Test fun `opened pages`() {
        val f = of("""
            ||pop.test^${'$'}popup
            ||bad.test^${'$'}all
            ||whole.test^
            ||part.test/x
            ||shop.test^
            @@||shop.test^${'$'}doc
        """)
        listOf("https://pop.test/", "https://bad.test/", "https://whole.test/").forEach { assertTrue(it, f.blocks(it, Load.POPUP or Load.DOCUMENT)) }
        assertFalse(f.blocks("https://pop.test/")); assertFalse(f.blocks("https://part.test/x", Load.DOCUMENT)); assertFalse(f.blocks("https://shop.test/", Load.DOCUMENT))
        assertFalse("a site may open its own pages", f.blocks("https://whole.test/2", Load.DOCUMENT, "https://whole.test/1"))
    }

    @Test fun replacements() {
        val f = of("""
            ||ads.test/lib.js${'$'}script,redirect=noopjs
            ||soft.test^
            ||soft.test/a.js${'$'}script,redirect-rule=noop.js:100
            ||off.test/a.js${'$'}script,redirect=noopjs
            @@||off.test/a.js${'$'}script,redirect-rule
            ||only.test/a.js${'$'}script,redirect-rule=noopjs
        """)
        assertEquals("noopjs", f.check("https://ads.test/lib.js", Load.SCRIPT, page)!!.redirect); assertEquals("noop.js", f.check("https://soft.test/a.js", Load.SCRIPT, page)!!.redirect)
        assertNull(f.check("https://soft.test/b.js", Load.SCRIPT, page)!!.redirect); assertNull(f.check("https://off.test/a.js", Load.SCRIPT, page)!!.redirect); assertNull(f.check("https://only.test/a.js", Load.SCRIPT, page))
    }

    @Test fun `page elements and scripts`() {
        val text = """
            ##.ad-box
            ##.ad-box > .inner
            ###top-ad
            ##a[href^="https://ads."]
            ~quiet.org##.promo
            example.com,shop.*##.site-ad
            example.com#@#.ad-box
            example.com##.card:has-text(/Sponsored|Ad/)
            example.com##+js(set, a.b, 'x, y')
            example.com##+js(aopr, foo\,bar)
            example.com##+js(trusted-set, a, 1)
            off.com##+js(aopr, x)
            off.com#@#+js()
            @@||plain.org^${'$'}ghide
            !#if env_mobile
            mobile.org##.m
            !#else
            mobile.org##.d
            !#endif
            !#if env_firefox && !ext_ubol
            mobile.org##.f
            !#endif
        """
        val f = of(text); val p = f.page("https://www.example.com/a")
        assertEquals(listOf(".site-ad", "a[href^=\"https://ads.\"]"), p.hide); assertEquals(listOf(".card:has-text(/Sponsored|Ad/)"), p.procedural)
        assertEquals(listOf(listOf("set", "a.b", "x, y"), listOf("aopr", "foo,bar"), listOf("trusted-set", "a", "1")), p.scripts)
        assertEquals(2, of(text, trusted = false).page("https://example.com/").scripts.size)
        assertEquals(listOf(".ad-box > .inner"), f.generic("https://example.com/", listOf(".ad-box", ".other"))); assertEquals(3, f.generic(page, listOf(".ad-box", "#top-ad")).size)
        assertEquals(listOf(".promo"), f.generic(page, listOf(".promo"))); assertEquals(emptyList<String>(), f.generic("https://quiet.org/", listOf(".promo")))
        assertEquals(".site-ad", f.page("https://shop.co.uk/").hide[0]); assertTrue(f.page("https://off.com/").scripts.isEmpty())
        assertFalse(f.page("https://plain.org/").generic); assertEquals(".m", f.page("https://mobile.org/").hide[0]); assertEquals(2, f.page("https://mobile.org/").hide.size)
    }

    @Test fun `links with a known destination`() {
        val f = of("""
            ||go.test/*^url=http${'$'}doc,urlskip=?url
            ||b64.test/${'$'}urlskip=?u -base64
            ||re.test/${'$'}urlskip=/\/to\/([^\/]+)/ -uricomponent +https
        """)
        assertEquals("https://real.org/a?b=c", f.skip("https://go.test/r?x=1&url=https%3A%2F%2Freal.org%2Fa%3Fb%3Dc")); assertEquals("https://real.org/", f.skip("https://b64.test/?u=aHR0cHM6Ly9yZWFsLm9yZy8"))
        assertEquals("https://real.org/q", f.skip("https://re.test/to/real.org%2Fq/z")); assertNull(f.skip("https://go.test/r?url=javascript:alert(1)")); assertNull(f.skip(page))
    }

    @Test fun `the real lists`() {
        val folder = File("../app/src/main/assets/adblock/lists"); assumeTrue(folder.isDirectory)
        val t = System.nanoTime()
        val f = FilterEngine.load(folder.listFiles()!!.sorted().map { l -> FilterSource(true) { l.reader() } })
        val ready = System.nanoTime()
        println("rules ${f.size}, without a word ${f.untokened}, loaded in ${(ready - t) / 1_000_000} ms")
        val ads = listOf("https://securepubads.g.doubleclick.net/tag/js/gpt.js", "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", "https://www.google-analytics.com/analytics.js", "https://cdn.taboola.com/libtrc/x/loader.js",
            "https://c.amazon-adsystem.com/aax2/apstag.js", "https://static.criteo.net/js/ld/publishertag.js", "https://connect.facebook.net/en_US/fbevents.js", "https://www.googletagmanager.com/gtm.js?id=GTM-1", "https://a.magsrv.com/ad-provider.js")
        ads.forEach { assertTrue(it, f.blocks(it)) }
        listOf("https://code.jquery.com/jquery-3.7.1.min.js", "https://cdn.jsdelivr.net/npm/hls.js@1", "https://www.google.com/recaptcha/api.js", "https://challenges.cloudflare.com/turnstile/v0/api.js", "https://cdnjs.cloudflare.com/ajax/libs/video.js/8.0.0/video.min.js",
            "https://js.stripe.com/v3/", "https://cdn.plyr.io/3.7.8/plyr.js").forEach { assertFalse(it, f.blocks(it)) }
        listOf("https://accounts.google.com/o/oauth2/auth", "https://github.com/", "https://www.paypal.com/checkoutnow", "https://en.wikipedia.org/wiki/Main_Page", "https://ouo.io/abc", "https://gplinks.co/abc").forEach { assertFalse(it, f.blocks(it, Load.DOCUMENT or Load.POPUP)) }
        val n = 20_000; val s = System.nanoTime(); repeat(n) { f.check(ads[it % ads.size] + "?" + it, Load.SCRIPT, page) }
        println("one check ${(System.nanoTime() - s) / n / 1000} µs"); println("page rules " + f.page(page).let { "${it.hide.size} ${it.procedural.size} ${it.scripts.size}" } + ", gplinks scripts " + f.page("https://gplinks.co/x").scripts.size)
    }

    @Test fun categories() {
        assertEquals(Category.VIDEO, Category.of("a.b.MKV")); assertEquals(Category.APPS, Category.of("x.apk")); assertEquals(Category.OTHER, Category.of("noext"))
    }
}
