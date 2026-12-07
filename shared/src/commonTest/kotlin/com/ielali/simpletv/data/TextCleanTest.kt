package com.ielali.simpletv.data

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test

class TextCleanTest {

    @Test
    fun `entities in names are decoded also when encoded twice`() {
        assertEquals("Tom & Jerry", TextClean.name("Tom &amp; Jerry"))
        assertEquals("Tom & Jerry", TextClean.name("Tom &amp;amp; Jerry"))
        assertEquals("Rock 'n' Roll \"Live\"", TextClean.name("Rock &#39;n&#039; Roll &quot;Live&quot;"))
        assertEquals("Café", TextClean.name("Caf&#xE9;"))
        assertEquals("A < B > C", TextClean.name("A &lt; B &gt; C"))
    }

    @Test
    fun `code points beyond the basic plane decode to a surrogate pair invalid ones stay`() {
        assertEquals("Fun \uD83D\uDE00", TextClean.name("Fun &#128512;"))
        assertEquals("Fun \uD83D\uDE00", TextClean.name("Fun &#x1F600;"))
        assertEquals("\uD83C\uDFA5 Films", TextClean.name("&#x1F3A5; Films"))
        assertEquals("Bad &#xD800; &#x110000;", TextClean.name("Bad &#xD800; &#x110000;"))
    }

    @Test
    fun `unicode spaces collapse like ascii ones on every platform`() {
        assertEquals("MBC HD", TextClean.name("MBC\u2003\u2003HD"))
        assertEquals("AR Al Oula", TextClean.name("AR\u00A0 Al\u3000Oula\u202F"))
        assertEquals("Live", TextClean.name("\u2028Live\u2029"))
    }

    @Test
    fun `arabic paths and links are dropped as guide titles and arabic titles stay`() {
        assertNull(TextClean.guideTitle("\u0623\u062e\u0628\u0627\u0631/\u0631\u064a\u0627\u0636\u0629"))
        assertNull(TextClean.guideTitle("/\u0623\u0641\u0644\u0627\u0645/\u0645\u064f\u062f\u0628\u0644\u062c/"))
        assertNull(TextClean.guideTitle("https://example.com/\u0628\u0631\u0627\u0645\u062c"))
        assertEquals("\u0646\u0634\u0631\u0629 \u0627\u0644\u0623\u062e\u0628\u0627\u0631", TextClean.guideTitle("\u0646\u0634\u0631\u0629 \u0627\u0644\u0623\u062e\u0628\u0627\u0631"))
        assertEquals("/news", TextClean.guideTitle("/news"))
        assertEquals("News / Sport", TextClean.guideTitle("News / Sport"))
        assertNull(TextClean.guideTitle("news/"))
        assertNull(TextClean.guideTitle("a/b/c.ts"))
    }

    @Test
    fun `unknown entities and plain ampersands stay as they are`() {
        assertEquals("AT&T", TextClean.name("AT&T"))
        assertEquals("Fish & Chips", TextClean.name("Fish & Chips"))
        assertEquals("&bogus; here", TextClean.name("&bogus; here"))
    }

    @Test
    fun `spaces are tidied and arabic is untouched`() {
        assertEquals("MBC 1 HD إم بي سي", TextClean.name("  MBC 1 HD \t إم بي سي \n"))
    }

    @Test
    fun `guide titles that are only a path or a link are dropped`() {
        assertNull(TextClean.guideTitle("/home/1/1/2024"))
        assertNull(TextClean.guideTitle("home/1/1"))
        assertNull(TextClean.guideTitle("http://example.com/epg/1"))
        assertNull(TextClean.guideTitle("   "))
        assertNull(TextClean.guideTitle(null))
        assertEquals("News at 7", TextClean.guideTitle("News at 7"))
        assertEquals("24/7 Comedy", TextClean.guideTitle("24/7 Comedy"))
        assertEquals("Tom & Jerry", TextClean.guideTitle("Tom &amp; Jerry"))
    }

    @Test
    fun `facts on a line each keep their own direction`() {
        // An English genre in an Arabic line: isolated, it cannot take the 20 away from its unit.
        assertEquals(
            "\u20681974\u2069 \u00B7 \u2068Drama\u2069 \u00B7 \u206820 \u062F\u2069",
            TextClean.facts(listOf("1974", "Drama", "20 \u062F")),
        )
        assertEquals("\u20682024\u2069", TextClean.facts(listOf("2024")))
        assertEquals("", TextClean.facts(emptyList()))
    }
}
