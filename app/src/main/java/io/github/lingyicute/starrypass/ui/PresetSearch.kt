package io.github.lingyicute.starrypass.ui

import io.github.lingyicute.starrypass.crypto.Spv2Spec
import io.github.lingyicute.starrypass.data.SitePreset
import java.net.IDN
import java.text.Normalizer
import java.util.Locale

// A query can end at a sigma that is not word-final in the indexed field.
private fun String.searchKey(): String =
    Normalizer.normalize(this, Normalizer.Form.NFC).lowercase(Locale.ROOT).replace('ς', 'σ')

internal class PresetSearch(private val presets: List<SitePreset>) {
    // Opening the tab without searching should not build an index.
    private val entries by lazy(LazyThreadSafetyMode.NONE) { presets.map(::Entry) }

    fun filter(query: String): List<SitePreset> {
        val key = Spv2Spec.ecmaTrim(query).searchKey()
        if (key.isEmpty()) return presets
        return entries.mapNotNull { if (it.matches(key)) it.preset else null }
    }

    private class Entry(val preset: SitePreset) {
        private val code = preset.code.searchKey()
        private val alias = preset.alias.searchKey()
        private val pkg = preset.autofillPackage.searchKey()
        private val domain = preset.autofillDomain.searchKey()
        // The stored ASCII host stays authoritative; decode only for local search.
        private val unicodeDomain = if (domain.contains("xn--")) {
            IDN.toUnicode(domain, IDN.ALLOW_UNASSIGNED).searchKey()
        } else ""

        fun matches(key: String): Boolean = key in code || key in alias || key in pkg ||
            key in domain || key in unicodeDomain
    }
}
