package io.github.lingyicute.starrypass

import io.github.lingyicute.starrypass.data.SitePreset
import io.github.lingyicute.starrypass.ui.PresetSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PresetSearchTest {
    private val site = SitePreset(
        code = "Cafe\u0301",
        alias = "Büro",
        autofillDomain = "login.xn--mnchen-3ya.de",
        autofillPackage = "org.example.Mobile"
    )
    private val presets = listOf(site, SitePreset(code = "CAFÉ"))
    private val search = PresetSearch(presets)

    @Test
    fun `Unicode search decodes labels accepted beyond the IDNA 2003 character table`() {
        // U+9FCC was assigned after Unicode 3.2. Domain storage allows it to round-trip.
        val site = SitePreset(code = "work", autofillDomain = "login.xn--fk7a.example")
        val search = PresetSearch(listOf(site))
        assertSame(site, search.filter("\u9FCC.example").single())
        assertSame(site, search.filter("xn--fk7a").single())
    }

    @Test
    fun `Greek sigma matches across word and query boundaries`() {
        val first = SitePreset(code = "ΟΣΑ")
        val second = SitePreset(code = "ος")
        val sites = listOf(first, second)
        val index = PresetSearch(sites)

        for (query in listOf("ΟΣ", "οσ", "ος")) {
            assertEquals(query, sites, index.filter(query))
        }
    }

    @Test
    fun `queries are independent and new lists use updated metadata`() {
        assertEquals(emptyList<SitePreset>(), search.filter("missing"))
        assertEquals(listOf(site), search.filter("bü"))
        val edited = site.copy(alias = "Home")
        val updated = PresetSearch(listOf(edited))
        assertEquals(emptyList<SitePreset>(), updated.filter("bü"))
        assertSame(edited, updated.filter("home").single())
    }

    @Test
    fun `canonical equivalents match without merging or reordering presets`() {
        assertEquals(presets, search.filter("\uFEFFcafé\u3000"))
        assertSame(site, search.filter("BU\u0308RO").single())
        assertEquals("Cafe\u0301", site.code)
    }

    @Test
    fun `matches partial Unicode and ASCII forms of an IDN subdomain`() {
        for (query in listOf("MÜNCH", "mu\u0308nchen.de", "xn--mnchen", "LOGIN.MÜNCHEN.DE")) {
            assertEquals(query, listOf(site), search.filter(query))
        }
    }

    @Test
    fun `blank queries keep the list and matches stay within a field`() {
        assertSame(presets, search.filter(" \u00a0"))
        assertEquals(listOf(site), search.filter("example.mobile"))
        assertEquals(emptyList<SitePreset>(), search.filter("cafébüro"))
    }
}
