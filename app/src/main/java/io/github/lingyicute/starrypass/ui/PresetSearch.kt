package io.github.lingyicute.starrypass.ui

import io.github.lingyicute.starrypass.crypto.Spv2Spec
import io.github.lingyicute.starrypass.data.SitePreset
import java.net.IDN
import java.text.Normalizer
import java.util.Locale

private fun String.searchKey(): String = Normalizer.normalize(this, Normalizer.Form.NFC).lowercase(Locale.ROOT)

internal fun filterPresets(presets: List<SitePreset>, query: String): List<SitePreset> {
    val key = Spv2Spec.ecmaTrim(query).searchKey()
    if (key.isEmpty()) return presets
    return presets.filter { preset ->
        val domain = preset.autofillDomain.searchKey()
        preset.code.searchKey().contains(key) || preset.alias.searchKey().contains(key) ||
            preset.autofillPackage.searchKey().contains(key) || domain.contains(key) ||
            // The stored ASCII host stays authoritative; decode only for local search.
            (domain.contains("xn--") && IDN.toUnicode(domain).searchKey().contains(key))
    }
}
