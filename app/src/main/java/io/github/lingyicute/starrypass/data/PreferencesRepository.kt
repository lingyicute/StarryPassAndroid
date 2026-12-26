/*
 * StarryPass Android — Preferences & Non-sensitive Preset Repository
 * Copyright (C) 2024-2026 lingyicute
 * Licensed under GNU AGPL-3.0-or-later.
 */
package io.github.lingyicute.starrypass.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import io.github.lingyicute.starrypass.crypto.Spv2Spec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.IDN
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

private const val DATASTORE_NAME = "starrypass_preferences"

@Volatile private var sharedDataStore: DataStore<Preferences>? = null

private fun Context.starryPassDataStore(): DataStore<Preferences> {
    sharedDataStore?.let { return it }
    return synchronized(DATASTORE_NAME) {
        sharedDataStore ?: run {
            val appContext = applicationContext
            PreferenceDataStoreFactory.create(
                // A damaged file must not crash every collector, including the background wipe
                // observer. Presets and rotation counters live in it, so keep the damaged bytes.
                corruptionHandler = ReplaceFileCorruptionHandler {
                    backupCorruptedFile(appContext.preferencesDataStoreFile(DATASTORE_NAME))
                    emptyPreferences()
                },
                produceFile = { appContext.preferencesDataStoreFile(DATASTORE_NAME) }
            ).also { sharedDataStore = it }
        }
    }
}

internal fun backupCorruptedFile(file: File): File? {
    if (!file.exists()) return null
    // Never overwrite an earlier recovery copy. If backup fails, propagate IOException so
    // DataStore cannot replace the only remaining copy with empty preferences.
    val backup = File.createTempFile(file.name + ".corrupt-", ".bak", file.parentFile)
    try {
        file.inputStream().use { source ->
            FileOutputStream(backup).use { destination ->
                source.copyTo(destination)
                destination.fd.sync()
            }
        }
    } catch (failure: IOException) {
        backup.delete()
        throw failure
    }
    return backup
}

private inline fun <reified T> Preferences.readOrNull(key: Preferences.Key<T>): T? =
    asMap()[key] as? T

class PreferencesRepository(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.starryPassDataStore())

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val THEME = stringPreferencesKey("theme")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val FLAG_SECURE = booleanPreferencesKey("flag_secure")
        val WIPE_ON_BACKGROUND = booleanPreferencesKey("wipe_on_background")
        val CLIPBOARD_AUTO_CLEAR_SEC = intPreferencesKey("clipboard_auto_clear_sec")
        val COLORIZE_PASSWORD = booleanPreferencesKey("colorize_password")
        val SITE_PRESETS_JSON = stringPreferencesKey("site_presets_json")
    }

    // An unreadable file (IOException) must not propagate to collectors, including the app-scoped
    // wipe observer that would crash the process. Fall back to defaults; they fail closed.
    private val safeData: Flow<Preferences> = dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val settingsFlow: Flow<AppSettings> = safeData.map { prefs ->
        AppSettings(
            theme = ThemePreference.fromKey(prefs.readOrNull(Keys.THEME)),
            dynamicColor = prefs.readOrNull(Keys.DYNAMIC_COLOR) ?: true,
            flagSecure = prefs.readOrNull(Keys.FLAG_SECURE) ?: true,
            wipeOnBackground = prefs.readOrNull(Keys.WIPE_ON_BACKGROUND) ?: true,
            clipboardAutoClearSeconds = prefs.readOrNull(Keys.CLIPBOARD_AUTO_CLEAR_SEC)?.takeIf { it >= 0 } ?: 45,
            colorizePassword = prefs.readOrNull(Keys.COLORIZE_PASSWORD) ?: true
        )
    }.distinctUntilChanged()

    private fun readPresetJson(prefs: Preferences, requireComplete: Boolean = false): String? {
        val value = prefs.asMap()[Keys.SITE_PRESETS_JSON]
        if (value != null && value !is String && requireComplete) {
            throw IOException("Stored presets have an unexpected type; refusing replacement")
        }
        return value as? String
    }

    // Unrelated setting changes re-emit the whole snapshot; only re-decode when the JSON changed.
    val presetsFlow: Flow<List<SitePreset>> = safeData
        .map { prefs -> readPresetJson(prefs) }
        .distinctUntilChanged()
        .map { raw ->
            withContext(Dispatchers.Default) {
                decodePresets(raw).sortedByDescending { it.updatedAtEpochMs }
            }
        }

    // DataStore runs the transform in the caller's context, often the UI thread.
    // Keep the full read-modify-write in one transaction; null means no change.
    private suspend fun editPresets(transform: (MutableList<SitePreset>) -> List<SitePreset>?) {
        dataStore.edit { prefs ->
            withContext(Dispatchers.Default) {
                val raw = readPresetJson(prefs, requireComplete = true)
                val current = decodePresets(raw, requireComplete = true).toMutableList()
                transform(current)?.let { prefs[Keys.SITE_PRESETS_JSON] = json.encodeToString(it) }
            }
        }
    }

    suspend fun setTheme(theme: ThemePreference) {
        dataStore.edit { it[Keys.THEME] = theme.storageKey }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setFlagSecure(enabled: Boolean) {
        dataStore.edit { it[Keys.FLAG_SECURE] = enabled }
    }

    suspend fun setWipeOnBackground(enabled: Boolean) {
        dataStore.edit { it[Keys.WIPE_ON_BACKGROUND] = enabled }
    }

    suspend fun setClipboardAutoClearSeconds(seconds: Int) {
        dataStore.edit { it[Keys.CLIPBOARD_AUTO_CLEAR_SEC] = seconds.coerceAtLeast(0) }
    }

    suspend fun setColorizePassword(enabled: Boolean) {
        dataStore.edit { it[Keys.COLORIZE_PASSWORD] = enabled }
    }

    /** Check the editor snapshot inside the same transaction that writes the changes. */
    suspend fun savePresetEdit(preset: SitePreset, original: SitePreset?) =
        savePreset(preset, policyOnly = false) { byId, byCode ->
            if (byId != original || (byCode != null && byCode.id != original?.id)) {
                throw IOException("Preset changed while editing")
            }
        }

    /** Full replacement: explicitly blank metadata must remain clearable. */
    suspend fun upsertPreset(preset: SitePreset) = savePreset(preset, policyOnly = false)

    /** Quick save: retain metadata from the current stored entry, not a stale UI snapshot. */
    suspend fun savePresetPolicy(preset: SitePreset) = savePreset(preset, policyOnly = true)

    private suspend fun savePreset(
        preset: SitePreset,
        policyOnly: Boolean,
        validate: (byId: SitePreset?, byCode: SitePreset?) -> Unit = { _, _ -> }
    ) {
        val cleanCode = Spv2Spec.ecmaTrim(preset.code)
        if (cleanCode.isEmpty()) return
        val cleanId = Spv2Spec.ecmaTrim(preset.id).ifEmpty { UUID.randomUUID().toString() }
        val normalized = preset.copy(
            id = cleanId,
            code = cleanCode,
            alias = Spv2Spec.ecmaTrim(preset.alias),
            modeKey = preset.mode.key,
            length = Spv2Spec.clampLength(preset.length),
            counter = Spv2Spec.clampCounter(preset.counter),
            tierKey = preset.tier.key,
            autofillDomain = normalizeDomainBinding(preset.autofillDomain),
            autofillPackage = Spv2Spec.ecmaTrim(preset.autofillPackage),
            updatedAtEpochMs = System.currentTimeMillis()
        )
        editPresets { current ->
            val idIdx = current.indexOfFirst { it.id == normalized.id }
            val codeIdx = current.indexOfFirst { it.code == normalized.code }
            validate(current.getOrNull(idIdx), current.getOrNull(codeIdx))
            // Quick policy save always targets the site code; full editor keeps its own entry and replaces on rename.
            val idx = if (policyOnly) codeIdx else if (idIdx >= 0) idIdx else codeIdx
            if (idx >= 0) {
                current[idx] = if (policyOnly) {
                    current[idx].copy(
                        modeKey = normalized.modeKey,
                        length = normalized.length,
                        counter = normalized.counter,
                        tierKey = normalized.tierKey,
                        updatedAtEpochMs = normalized.updatedAtEpochMs
                    )
                } else {
                    normalized.copy(id = current[idx].id)
                }
                if (!policyOnly && codeIdx >= 0 && codeIdx != idx) current.removeAt(codeIdx)
            } else {
                val entry = if (idIdx >= 0) normalized.copy(id = UUID.randomUUID().toString()) else normalized
                current.add(0, entry)
            }
            current
        }
    }

    suspend fun incrementPresetCounter(presetId: String): PresetRotationResult {
        val cleanId = Spv2Spec.ecmaTrim(presetId)
        if (cleanId.isEmpty()) return PresetRotationResult.NotFound
        var result: PresetRotationResult = PresetRotationResult.NotFound
        editPresets { current ->
            val idx = current.indexOfFirst { it.id == cleanId }
            if (idx < 0) return@editPresets null
            val item = current[idx]
            if (item.counter >= Spv2Spec.MAX_COUNTER) {
                result = PresetRotationResult.LimitReached
                return@editPresets null
            }
            val next = item.copy(
                counter = Spv2Spec.clampCounter(item.counter + 1),
                updatedAtEpochMs = System.currentTimeMillis()
            )
            current[idx] = next
            result = PresetRotationResult.Updated(next)
            current
        }
        return result
    }

    suspend fun deletePreset(original: SitePreset) {
        editPresets { current ->
            // A rotation or rename can finish while the confirmation dialog is open.
            val idx = current.indexOfFirst { it.id == original.id }
            if (idx < 0) return@editPresets null
            if (current[idx] != original) throw IOException("Preset changed before deletion")
            current.removeAt(idx)
            current
        }
    }

    /**
     * Matches an incoming Autofill web domain or Android package name against saved presets.
     */
    suspend fun findMatchingPreset(webDomain: String?, packageName: String?): SitePreset? {
        val presets = presetsFlow.first()
        if (presets.isEmpty()) return null

        val normDomain = webDomain?.let(::normalizeDomain)?.takeIf { it.isNotEmpty() }
        val normPkg = packageName?.let(Spv2Spec::ecmaTrim)?.takeIf { it.isNotEmpty() }

        if (normDomain != null) {
            // The most specific domain wins; recency (list order) only breaks ties.
            // Entries saved by older versions were normalised by older rules; normalise again.
            presets.mapNotNull { preset ->
                val pd = normalizeDomain(preset.autofillDomain)
                if (pd.isNotEmpty() && (normDomain == pd || (canMatchSubdomains(pd) && normDomain.endsWith(".$pd")))) {
                    preset to pd
                } else {
                    null
                }
            }.maxByOrNull { (_, pd) -> pd.length }?.let { return it.first }
        }

        // A WebView or browser reports the *host app's* package, not the page's identity.
        // A package-only preset must not override the site's own preset (or be offered on
        // every unrelated web page hosted by that app). For web content, match by domain.
        if (normDomain == null && normPkg != null) {
            presets.firstOrNull { preset ->
                val pkg = Spv2Spec.ecmaTrim(preset.autofillPackage)
                // Android package names are case-sensitive application identifiers, unlike DNS names.
                pkg.isNotEmpty() && pkg == normPkg
            }?.let { return it }
        }

        if (normDomain != null) {
            // A binding to either an app or a website must not fall back to guessing from
            // an unrelated website's name. Explicit domain matches were handled above.
            val domainUnboundPresets = presets.filter {
                Spv2Spec.ecmaTrim(it.autofillDomain).isEmpty() &&
                    Spv2Spec.ecmaTrim(it.autofillPackage).isEmpty()
            }

            domainUnboundPresets.firstOrNull { preset ->
                preset.code.equals(normDomain, ignoreCase = true)
            }?.let { return it }

            domainUnboundPresets.mapNotNull { preset ->
                val codeDomain = normalizeCodeAsDomain(preset.code)
                if (codeDomain.isNotEmpty() &&
                    (normDomain == codeDomain || (canMatchSubdomains(codeDomain) && normDomain.endsWith(".$codeDomain")))
                ) {
                    preset to codeDomain
                } else {
                    null
                }
            }.maxByOrNull { (_, codeDomain) -> codeDomain.length }?.let { return it.first }

            val domainStem = extractDomainStem(normDomain)
            if (domainStem.isNotEmpty()) {
                domainUnboundPresets.firstOrNull { preset ->
                    preset.code.equals(domainStem, ignoreCase = true)
                }?.let { return it }
            }
        }

        // On a web page the package names the browser, not the site: guessing from it would
        // offer a preset coded e.g. "chrome" or "microsoft" on every unmatched page.
        if (normPkg != null && normDomain == null) {
            val pkgStem = suggestCodeFromContext(null, normPkg)
            if (pkgStem.isNotEmpty()) {
                presets.firstOrNull { preset ->
                    Spv2Spec.ecmaTrim(preset.autofillDomain).isEmpty() &&
                        Spv2Spec.ecmaTrim(preset.autofillPackage).isEmpty() &&
                        preset.code.equals(pkgStem, ignoreCase = true)
                }?.let { return it }
            }
        }

        return null
    }

    private fun canMatchSubdomains(domain: String): Boolean {
        if (domain.startsWith("[") || isValidIpv4Literal(domain)) return false
        val parts = domain.split('.')
        if (parts.size < 2) return false
        if (parts.size == 2 && (domain in USER_CONTENT_SUFFIXES || isTwoPartPublicSuffix(parts[0], parts[1]))) {
            return false
        }
        return true
    }

    // Invalid legacy bindings must stay nonempty: erasing one would enable code heuristics
    // on unrelated sites. Keep it visible so the user can explicitly correct or clear it.
    private fun normalizeDomainBinding(raw: String): String =
        normalizeDomain(raw).ifEmpty { Spv2Spec.ecmaTrim(raw) }

    /**
     * Reads salvageable entries independently, but mutations require a complete decode.
     * Damaged or ambiguous records may contain irreplaceable rotation counters: never erase
     * them by re-serializing only the successfully decoded subset.
     */
    private fun decodePresets(raw: String?, requireComplete: Boolean = false): List<SitePreset> {
        if (raw == null) return emptyList()
        fun rejectLossyWrite() {
            if (requireComplete) {
                throw IOException("Stored presets are damaged; refusing a lossy update")
            }
        }
        val array = try {
            json.parseToJsonElement(raw) as? JsonArray
        } catch (_: SerializationException) {
            null
        } ?: run {
            rejectLossyWrite()
            return emptyList()
        }
        val seenIds = HashSet<String>()
        val seenCodes = HashSet<String>()
        return array.mapNotNull { element ->
            val decoded = try {
                json.decodeFromJsonElement(SitePreset.serializer(), element)
            } catch (_: SerializationException) {
                null
            } ?: run {
                rejectLossyWrite()
                return@mapNotNull null
            }
            val cleanCode = Spv2Spec.ecmaTrim(decoded.code)
            if (cleanCode.isEmpty()) {
                rejectLossyWrite()
                return@mapNotNull null
            }
            // Deserialization runs SitePreset's random default when an old entry has no id.
            // Treat an absent id like a blank one so subsequent edits can find the same entry.
            val storedId = if (element is JsonObject && "id" in element) decoded.id else ""
            val cleanId = Spv2Spec.ecmaTrim(storedId).ifEmpty {
                UUID.nameUUIDFromBytes(cleanCode.toByteArray(Charsets.UTF_8)).toString()
            }
            // Check both before recording either, so a rejected entry cannot reserve its id.
            if (cleanId in seenIds || cleanCode in seenCodes) {
                rejectLossyWrite()
                return@mapNotNull null
            }
            seenIds.add(cleanId)
            seenCodes.add(cleanCode)
            decoded.copy(
                id = cleanId,
                code = cleanCode,
                alias = Spv2Spec.ecmaTrim(decoded.alias),
                modeKey = decoded.mode.key,
                length = Spv2Spec.clampLength(decoded.length),
                counter = Spv2Spec.clampCounter(decoded.counter),
                tierKey = decoded.tier.key,
                autofillDomain = normalizeDomainBinding(decoded.autofillDomain),
                autofillPackage = Spv2Spec.ecmaTrim(decoded.autofillPackage),
                // Missing metadata is unknown, not a fresh edit on every collection.
                updatedAtEpochMs = if (element is JsonObject && "updatedAtEpochMs" in element) {
                    decoded.updatedAtEpochMs
                } else {
                    0L
                }
            )
        }
    }

    companion object {
        private val MULTI_PART_TLDS = setOf(
            "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk",
            "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
            "com.hk", "org.hk", "com.tw", "org.tw", "com.sg", "com.my",
            "co.jp", "ne.jp", "or.jp", "ac.jp", "co.kr", "or.kr",
            "com.au", "net.au", "org.au", "edu.au", "co.nz",
            "co.in", "co.id", "co.th", "com.vn", "com.ph", "com.pk",
            "com.br", "com.mx", "com.ar", "com.co", "com.tr", "com.ua",
            "co.za", "com.eg", "com.sa"
        )

        // Second-level labels that country registries commonly delegate (`example.org.nz`,
        // `example.gov.in`); this covers suffixes missing from the explicit list above.
        private val GENERIC_SECOND_LEVEL = setOf(
            "ac", "co", "com", "edu", "go", "gob", "gov", "mil", "ne", "net", "or", "org",
            "ltd", "plc", "sch"
        )

        // Hosting suffixes under which anyone can publish (`someone.github.io`). The label in
        // front names the site; the platform's own name must not become its site code.
        private val USER_CONTENT_SUFFIXES = setOf(
            "github.io", "gitlab.io", "gitee.io", "bitbucket.io", "codeberg.page", "readthedocs.io",
            "pages.dev", "workers.dev", "vercel.app", "netlify.app", "web.app", "firebaseapp.com",
            "appspot.com", "herokuapp.com", "azurewebsites.net", "onrender.com", "glitch.me",
            "blogspot.com", "neocities.org", "itch.io", "duckdns.org"
        )

        // Package segments that never identify the site (allocated once, not per segment).
        private val PACKAGE_NOISE_SEGMENTS = setOf(
            "com", "org", "net", "io", "app", "me", "co", "cn", "hk", "tw",
            "android", "mobile", "client", "release", "debug"
        )

        private val IPV4_ADDRESS = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private fun wrapperLengthAt(text: String, start: Int): Int = when {
            text.startsWith("blob:", start) -> "blob:".length
            text.startsWith("view-source:", start) -> "view-source:".length
            else -> 0
        }

        private val SCHEME_PREFIX = Regex("^[a-z][a-z0-9+.-]*://")
        // Opaque and local/non-network URIs carry no network host; without this, `tel:12345` reads as
        // host:port, `mailto:a@evil.com` / `cid:x@evil.com` as `evil.com`, and `content://` as a host.
        private val NON_NETWORK_URI = Regex(
            "^(?:mailto|tel|sms|smsto|mms|mmsto|voicemail|cid|mid|geo|urn|javascript|about|data|file|content|intent|market|android-app):"
        )
        private val HEX_GROUP = Regex("^[0-9a-f]{1,4}$")
        private val PORT_DIGITS = Regex("^\\d{1,5}$")

        private fun isTwoPartPublicSuffix(secondLevel: String, tld: String): Boolean =
            "$secondLevel.$tld" in MULTI_PART_TLDS ||
                (tld.length == 2 && secondLevel in GENERIC_SECOND_LEVEL)

        private fun isValidPort(rawPort: String): Boolean {
            if (!PORT_DIGITS.matches(rawPort)) return false
            val port = rawPort.toIntOrNull() ?: return false
            return port in 1..65535
        }

        private fun isValidIpv4Literal(host: String): Boolean {
            if (!IPV4_ADDRESS.matches(host)) return false
            return host.split('.').all { part ->
                val octet = part.toIntOrNull() ?: return@all false
                // Leading zeroes are read as octal by some URL parsers, so a spelling such
                // as 010.0.0.1 does not denote the same host everywhere; reject it.
                (part.length == 1 || !part.startsWith('0')) && octet in 0..255
            }
        }

        private fun isValidIpv6Literal(host: String): Boolean {
            if (!host.contains(':') || host.contains(":::")) return false
            if ((host.startsWith(":") && !host.startsWith("::")) ||
                (host.endsWith(":") && !host.endsWith("::"))
            ) {
                return false
            }
            val doubleColonParts = host.split("::")
            if (doubleColonParts.size > 2) return false
            val hasCompression = doubleColonParts.size == 2
            val left = if (doubleColonParts[0].isEmpty()) emptyList() else doubleColonParts[0].split(':')
            val right = if (hasCompression && doubleColonParts[1].isEmpty()) {
                emptyList()
            } else if (hasCompression) {
                doubleColonParts[1].split(':')
            } else {
                emptyList()
            }
            val segments = left + right
            var groupCount = 0
            for (i in segments.indices) {
                val seg = segments[i]
                if (seg.contains('.')) {
                    // An embedded IPv4 part is the final 32 bits: compression may precede
                    // it (`::ffff:1.2.3.4`) but must never follow it (`1.2.3.4::`).
                    if (i != segments.lastIndex || host.endsWith("::") || !isValidIpv4Literal(seg)) return false
                    groupCount += 2
                } else {
                    if (!HEX_GROUP.matches(seg)) return false
                    groupCount += 1
                }
            }
            return if (hasCompression) groupCount in 1..7 || host == "::" else groupCount == 8
        }

        private fun normalizeCodeAsDomain(rawCode: String): String {
            val trimmed = Spv2Spec.ecmaTrim(rawCode).lowercase(Locale.ROOT)
            if (trimmed.isEmpty()) return ""
            // A scheme-less site code containing '/', '\', '?', '#', or '@' (e.g. `github.com/token`
            // or `alice@example.com`) is a purpose-qualified code, not a bare domain.
            if (wrapperLengthAt(trimmed, 0) == 0 &&
                !SCHEME_PREFIX.containsMatchIn(trimmed) &&
                !trimmed.startsWith("//") &&
                trimmed.indexOfAny(charArrayOf('/', '\\', '?', '#', '@')) >= 0
            ) {
                return ""
            }
            return normalizeDomain(trimmed)
        }

        fun normalizeDomain(raw: String): String {
            val trimmed = Spv2Spec.ecmaTrim(raw)
            if (trimmed.isEmpty()) return ""
            val input = Normalizer.normalize(trimmed, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            // Advance over nested wrappers without copying the remaining URL at each step.
            var start = 0
            while (true) {
                val length = wrapperLengthAt(input, start)
                if (length == 0) break
                start += length
                while (start < input.length && Spv2Spec.isEcmaWhitespace(input[start])) start++
            }
            var s = input.substring(start)
            if (NON_NETWORK_URI.containsMatchIn(s)) return ""
            val hasAuthorityPrefix = SCHEME_PREFIX.containsMatchIn(s) || s.startsWith("//")
            if (!hasAuthorityPrefix && (s.startsWith("http:") || s.startsWith("https:"))) return ""
            s = when {
                SCHEME_PREFIX.containsMatchIn(s) -> s.replaceFirst(SCHEME_PREFIX, "")
                s.startsWith("//") -> s.removePrefix("//")
                else -> s
            }
            val end = s.indexOfAny(charArrayOf('/', '\\', '?', '#'))
            if (end >= 0) s = s.substring(0, end)
            if (s.contains('@')) {
                if (!hasAuthorityPrefix) return ""
                s = Spv2Spec.ecmaTrim(s.substringAfterLast('@'))
            } else {
                s = Spv2Spec.ecmaTrim(s)
            }
            if (s.startsWith("[")) {
                // IPv6 literal: its colons are part of the host, only a port may follow the bracket.
                val close = s.indexOf(']')
                if (close <= 1) return ""
                val host = Spv2Spec.ecmaTrim(s.substring(1, close))
                val remainder = Spv2Spec.ecmaTrim(s.substring(close + 1))
                if (!isValidIpv6Literal(host)) return ""
                if (remainder.isNotEmpty()) {
                    if (!remainder.startsWith(":") || !isValidPort(Spv2Spec.ecmaTrim(remainder.substring(1)))) {
                        return ""
                    }
                }
                s = "[$host]"
            } else {
                val firstColon = s.indexOf(':')
                if (firstColon >= 0) {
                    if (firstColon != s.lastIndexOf(':')) {
                        // Unbracketed IPv6 literal (e.g. `2001:db8::1` or `::1`): canonicalise with brackets.
                        val host = Spv2Spec.ecmaTrim(s)
                        if (!isValidIpv6Literal(host)) return ""
                        s = "[$host]"
                    } else {
                        val portPart = Spv2Spec.ecmaTrim(s.substring(firstColon + 1))
                        if (!isValidPort(portPart)) return ""
                        s = Spv2Spec.ecmaTrim(s.substring(0, firstColon))
                    }
                }
            }
            // Cookie-style entries (`.example.com`, `*.example.com`) already match by suffix.
            val bracketValidated = s.startsWith("[")
            var hostStart = 0
            while (hostStart < s.length) {
                when {
                    s[hostStart] == '.' -> hostStart++
                    s.startsWith("*.", hostStart) -> hostStart += 2
                    else -> break
                }
            }
            s = s.substring(hostStart)
            // A bracket exposed only by stripping the prefix never went through the IPv6 check above.
            if (s.startsWith("[") && !bracketValidated) return ""
            if (s == "www." || s.startsWith("www..")) return ""
            if (s.endsWith('.')) s = s.dropLast(1)
            if (s.isEmpty() || s == "*" || (!s.startsWith("[") && s.contains(".."))) return ""
            if (s.any { it <= ' ' || Spv2Spec.isEcmaWhitespace(it) }) return ""
            if (s.any { it.code >= 0x80 }) {
                // Decoding the whole host also expands labels already supplied as Punycode.
                // Check only Unicode labels for lossy IDNA mappings (e.g. ß -> ss).
                s = s.split('.').map { label ->
                    if (label.all { it.code < 0x80 }) return@map label
                    val ascii = try {
                        IDN.toASCII(label, IDN.ALLOW_UNASSIGNED)
                    } catch (_: IllegalArgumentException) {
                        return ""
                    }
                    if (IDN.toUnicode(ascii, IDN.ALLOW_UNASSIGNED) != label) return ""
                    ascii
                }.joinToString(".")
            }
            if (!s.startsWith("[")) {
                if (s.indexOfAny(charArrayOf('[', ']', '*')) >= 0) return ""
                if (s.length > 253) return ""
                val labels = s.split('.')
                // Browsers accept `_` in subdomains; the registrable part (last two labels) cannot have it.
                val invalidLabel = labels.withIndex().any { (index, label) ->
                    val underscoreAllowed = index < labels.size - 2
                    label.isEmpty() ||
                        label.length > 63 ||
                        label.startsWith('-') ||
                        label.endsWith('-') ||
                        label.any { ch ->
                            ch.code < 0x80 && ch !in 'a'..'z' && ch !in '0'..'9' && ch != '-' &&
                                !(ch == '_' && underscoreAllowed)
                        }
                }
                if (invalidLabel) return ""
                // A host whose final label is all ASCII digits must be a valid IPv4 literal (RFC 3696);
                // this also prevents `www.010.0.0.1` or `www.1.2.3` from bypassing IPv4 checks after stripping `www.`.
                if (labels.last().all { it in '0'..'9' } && !isValidIpv4Literal(s)) return ""
            }
            if (s.startsWith("www.")) {
                val withoutWww = s.removePrefix("www.").trimStart('.')
                val parts = withoutWww.split('.').filter { it.isNotEmpty() }
                if (parts.size >= 3 ||
                    (parts.size == 2 &&
                        !isTwoPartPublicSuffix(parts[0], parts[1]) &&
                        withoutWww !in USER_CONTENT_SUFFIXES)
                ) {
                    s = withoutWww
                }
            }
            return s
        }

        /**
         * Suggests a clean StarryPass site code from a web domain or Android package name.
         * e.g. `accounts.github.com` -> `github`, `com.protonmail.android` -> `protonmail`.
         */
        fun suggestCodeFromContext(webDomain: String?, packageName: String?): String {
            if (!webDomain.isNullOrBlank()) {
                val stem = extractDomainStem(normalizeDomain(webDomain))
                if (stem.isNotEmpty()) return stem
            }
            if (!packageName.isNullOrBlank()) {
                val rawParts = Spv2Spec.ecmaTrim(packageName).lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
                // Only discard a leading segment when it can actually be a TLD. Application IDs
                // such as `example.app` and `google.android.gms` start with the app identity.
                val hasLeadingTld = rawParts.size >= 2 &&
                    (rawParts[0].length == 2 || rawParts[0] in PACKAGE_NOISE_SEGMENTS)
                // Reverse-DNS form of a user-content host: `io.github.someone.app` names
                // `someone`, not the hosting platform.
                val userContent = rawParts.size >= 3 && "${rawParts[1]}.${rawParts[0]}" in USER_CONTENT_SUFFIXES
                val meaningful = rawParts
                    .drop(if (userContent) 2 else if (hasLeadingTld) 1 else 0)
                    .filterNot { it in PACKAGE_NOISE_SEGMENTS }
                if (meaningful.isNotEmpty()) return meaningful.first()
            }
            return ""
        }

        fun extractDomainStem(domain: String): String {
            val clean = normalizeDomain(domain)
            if (clean.isEmpty()) return ""
            // An IP address has no registrable name; its last octet would be a meaningless code.
            if (isValidIpv4Literal(clean) || clean.startsWith("[")) return clean
            val parts = clean.split('.').filter { it.isNotEmpty() }
            if (parts.size <= 1) return clean
            if (parts.size >= 3 && "${parts[parts.size - 2]}.${parts.last()}" in USER_CONTENT_SUFFIXES) {
                return parts[parts.size - 3]
            }
            val multiPartSuffix = parts.size >= 3 &&
                isTwoPartPublicSuffix(parts[parts.size - 2], parts.last())
            return if (multiPartSuffix) {
                parts[parts.size - 3]
            } else {
                parts[parts.size - 2]
            }
        }
    }
}
