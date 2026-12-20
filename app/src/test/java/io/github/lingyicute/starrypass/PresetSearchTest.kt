package io.github.lingyicute.starrypass

import io.github.lingyicute.starrypass.data.SitePreset
import io.github.lingyicute.starrypass.ui.filterPresets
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

    @Test
    fun `canonical equivalents match without merging or reordering presets`() {
        assertEquals(presets, filterPresets(presets, "\uFEFFcafé\u3000"))
        assertSame(site, filterPresets(presets, "BU\u0308RO").single())
        assertEquals("Cafe\u0301", site.code)
    }

    @Test
    fun `matches partial Unicode and ASCII forms of an IDN subdomain`() {
        for (query in listOf("MÜNCH", "mu\u0308nchen.de", "xn--mnchen", "LOGIN.MÜNCHEN.DE")) {
            assertEquals(query, listOf(site), filterPresets(presets, query))
        }
    }

    @Test
    fun `blank queries keep the list and matches stay within a field`() {
        assertSame(presets, filterPresets(presets, " \u00a0"))
        assertEquals(listOf(site), filterPresets(presets, "example.mobile"))
        assertEquals(emptyList<SitePreset>(), filterPresets(presets, "cafébüro"))
    }
}
