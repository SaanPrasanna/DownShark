package downshark.engine

import org.junit.Assert.*
import org.junit.Test

class UserscriptTest {
    private fun script(vararg lines: String) = Userscript.parse("// ==UserScript==\n" + lines.joinToString("\n") { "// @$it" } + "\n// ==/UserScript==\nalert(1)")!!

    @Test fun `the header is read`() {
        val s = script("name  My script", "version 1.2", "grant GM.xmlHttpRequest", "grant GM_setValue", "resource css https://a.com/x.css", "require https://a.com/lib.js", "noframes", "connect api.com", "match https://a.com/*", "updateURL https://a.com/s.meta.js")
        assertEquals("My script", s.name)
        assertEquals(setOf("GM_xmlhttpRequest", "GM_setValue"), s.grants)
        assertEquals(listOf("css" to "https://a.com/x.css"), s.resources)
        assertTrue(s.noFrames)
        assertEquals("https://a.com/s.meta.js", s.download)
        assertTrue(s.mayConnect("v2.api.com")); assertFalse(s.mayConnect("notapi.com"))
        assertNull(Userscript.parse("<html>nothing</html>"))
    }

    @Test fun `match patterns follow the host strictly`() {
        val s = script("match *://*.site.com/watch*", "exclude *://site.com/watch/private*")
        assertTrue(s.runsOn("https://site.com/watch?v=1"))
        assertTrue(s.runsOn("http://www.site.com/watch#top"))
        assertFalse(s.runsOn("https://site.com/"))
        assertFalse(s.runsOn("https://evilsite.com/watch"))
        assertFalse(s.runsOn("https://evil.com/?x=https://site.com/watch"))
        assertFalse(s.runsOn("https://site.com/watch/private/1"))
        assertFalse(s.runsOn("https://siteXcom/watch"))
        assertEquals(setOf("http://site.com", "http://*.site.com", "https://site.com", "https://*.site.com"), s.origins())
    }

    @Test fun `includes may be globs or expressions`() {
        assertTrue(script("include https://www.google.*/search*").runsOn("https://www.google.lk/search?q=a"))
        assertTrue(script("include /^https:\\/\\/a\\d\\.com/").runsOn("https://a7.com/x"))
        assertEquals(Userscript.ANYWHERE, script("include https://a.com/*").origins())
        assertEquals(Userscript.ANYWHERE, script("match *://*/*").origins())
        assertTrue(script("match <all_urls>").runsOn("https://any.org/"))
        assertTrue(script("name nothing").on.isEmpty())
    }

    @Test fun `versions and links`() {
        assertTrue(Userscript.newer("1.10", "1.9")); assertTrue(Userscript.newer("2", "1.9.9"))
        assertFalse(Userscript.newer("1.0", "1")); assertFalse(Userscript.newer("", "1"))
        assertTrue(Userscript.isLink("https://a.com/x.user.js?version=2")); assertFalse(Userscript.isLink("https://a.com/x.js"))
    }
}
