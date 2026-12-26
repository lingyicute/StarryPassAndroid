package io.github.lingyicute.starrypass

import io.github.lingyicute.starrypass.autofill.AssistStructureParser
import io.github.lingyicute.starrypass.data.PreferencesRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class DomainSuggestionTest {

    @Test
    fun `nested URL wrappers and cookie prefixes preserve host validation`() {
        val prefix = "view-source:\uFEFFblob:\u3000".repeat(512)
        val cookies = ".*..".repeat(512)
        assertEquals("example.com", PreferencesRepository.normalizeDomain("${prefix}https://${cookies}example.com/path"))
        assertEquals("", PreferencesRepository.normalizeDomain("${prefix}about:blank"))
        assertEquals("", PreferencesRepository.normalizeDomain("${cookies}[::1]"))
        assertEquals("", PreferencesRepository.normalizeDomain("bad\uFEFFhost.com"))
    }

    @Test
    fun `extracts clean site codes from domains and Android package names`() {
        assertEquals("github", PreferencesRepository.suggestCodeFromContext("https://github.com/login", null))
        assertEquals("github", PreferencesRepository.suggestCodeFromContext("accounts.github.com", null))
        assertEquals("bbc", PreferencesRepository.suggestCodeFromContext("id.bbc.co.uk", null))
        assertEquals("bilibili", PreferencesRepository.suggestCodeFromContext("passport.bilibili.com.cn", null))
        assertEquals("amazon", PreferencesRepository.suggestCodeFromContext("www.amazon.com.au", null))
        assertEquals("naver", PreferencesRepository.suggestCodeFromContext("nid.naver.co.kr", null))
        assertEquals("mercadolivre", PreferencesRepository.suggestCodeFromContext("login.mercadolivre.com.br", null))
        assertEquals("protonmail", PreferencesRepository.suggestCodeFromContext(null, "ch.protonmail.android"))
        assertEquals("github", PreferencesRepository.suggestCodeFromContext(null, "com.github.android"))
        // Not every applicationId starts with a TLD; do not discard the app identity itself.
        assertEquals("example", PreferencesRepository.suggestCodeFromContext(null, "example.app"))
        assertEquals("protonmail", PreferencesRepository.suggestCodeFromContext(null, "protonmail.android"))
        assertEquals("google", PreferencesRepository.suggestCodeFromContext(null, "google.android.gms"))
    }

    @Test
    fun `recognizes country second-level suffixes missing from the explicit list`() {
        assertEquals("example", PreferencesRepository.extractDomainStem("login.example.org.nz"))
        assertEquals("example", PreferencesRepository.extractDomainStem("shop.example.gov.in"))
        assertEquals("example", PreferencesRepository.extractDomainStem("www.example.go.jp"))
        assertEquals("id", PreferencesRepository.extractDomainStem("login.id.me"))
        assertEquals("example", PreferencesRepository.extractDomainStem("a.example.com"))
        assertEquals("co", PreferencesRepository.extractDomainStem("co.uk"))
    }

    @Test
    fun `user-content hosting suffixes never become the suggested site code`() {
        assertEquals("someone", PreferencesRepository.suggestCodeFromContext("https://someone.github.io/login", null))
        assertEquals("www.github.io", PreferencesRepository.normalizeDomain("https://www.github.io/login"))
        assertEquals("www", PreferencesRepository.suggestCodeFromContext("https://www.github.io/login", null))
        assertEquals("www", PreferencesRepository.extractDomainStem("www.vercel.app"))
        assertEquals("someone", PreferencesRepository.extractDomainStem("www.someone.github.io"))
        assertEquals("project", PreferencesRepository.extractDomainStem("docs.project.gitlab.io"))
        assertEquals("shop", PreferencesRepository.extractDomainStem("shop.vercel.app"))
        assertEquals("github", PreferencesRepository.extractDomainStem("github.io"))
        assertEquals("github", PreferencesRepository.extractDomainStem("gist.github.com"))
    }

    @Test
    fun `keeps IPv4 addresses whole instead of using the last octet as the site code`() {
        assertEquals("192.168.1.1", PreferencesRepository.suggestCodeFromContext("http://192.168.1.1:8080/login", null))
        assertEquals("192.168.1.1", PreferencesRepository.extractDomainStem("192.168.1.1"))
        assertEquals("example", PreferencesRepository.extractDomainStem("1.example.com"))
    }

    @Test
    fun `normalizes domains that carry credentials, query, fragment, port or a trailing dot`() {
        assertEquals("example.com", PreferencesRepository.normalizeDomain("https://User:pw@WWW.Example.com.:8443/a?b#c"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("example.com?next=/home"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("example.com#login"))
        assertEquals("sub.example.com", PreferencesRepository.normalizeDomain("sub.example.com./"))
    }

    @Test
    fun `normalizes domains with any URL scheme, protocol-relative prefix or IPv6 literal`() {
        assertEquals("example.com", PreferencesRepository.normalizeDomain("ftp://example.com/files"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("HTTPS://Example.com"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("//www.example.com/login"))
        assertEquals("localhost", PreferencesRepository.normalizeDomain("localhost:8080"))
        assertEquals("[::1]", PreferencesRepository.normalizeDomain("http://[::1]:8080/path"))
        assertEquals("[2001:db8::1]", PreferencesRepository.normalizeDomain("[2001:db8::1]"))
        assertEquals("[::1]", PreferencesRepository.normalizeDomain("::1"))
        assertEquals("[2001:db8::1]", PreferencesRepository.normalizeDomain("2001:db8::1"))
        assertEquals("", PreferencesRepository.normalizeDomain("[]:8080"))
        assertEquals("", PreferencesRepository.normalizeDomain("[::1"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("https:// example.com :8443/login"))
        assertEquals("gist.github.com", PreferencesRepository.normalizeDomain("blob:https://gist.github.com/1234-5678"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("view-source:https://www.example.com/login"))
        assertEquals("", PreferencesRepository.normalizeDomain("about:blank"))
        assertEquals("", PreferencesRepository.normalizeDomain("javascript:void(0)"))
        assertEquals("", PreferencesRepository.normalizeDomain("[::1]:notaport"))
        assertEquals("", PreferencesRepository.normalizeDomain("tel:12345"))
        assertEquals("", PreferencesRepository.normalizeDomain("mailto:a@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("cid:part1@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("content://com.android.providers.downloads/document/1"))
        assertEquals("", PreferencesRepository.normalizeDomain("file://localhost/sdcard/login.html"))
        assertEquals("", PreferencesRepository.normalizeDomain("intent://scan/#Intent;scheme=zxing;end"))
        assertEquals("", PreferencesRepository.normalizeDomain("data:text/html,x"))
        assertEquals("", PreferencesRepository.normalizeDomain("https://www./login"))
        assertEquals("", PreferencesRepository.normalizeDomain("example..com"))
        assertEquals("", PreferencesRepository.normalizeDomain("bad host.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("[not-an-ipv6]"))
        assertEquals("", PreferencesRepository.normalizeDomain("127.0.0.1:80:80"))
        assertEquals("", PreferencesRepository.normalizeDomain("cafe.de:80:80"))
        assertEquals("", PreferencesRepository.normalizeDomain(":::"))
        assertEquals("", PreferencesRepository.normalizeDomain("1:2"))
        assertEquals("", PreferencesRepository.normalizeDomain("10.0.0"))
        assertEquals("1.example.com", PreferencesRepository.normalizeDomain("1.example.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("example.com:"))
        assertEquals("", PreferencesRepository.normalizeDomain("[::1]:"))
        assertEquals("", PreferencesRepository.normalizeDomain("http:"))
        assertEquals("", PreferencesRepository.normalizeDomain("http:8080"))
        assertEquals("", PreferencesRepository.normalizeDomain("https:443/login"))
        assertEquals("", PreferencesRepository.normalizeDomain("blob:http:8080"))
        assertEquals("", PreferencesRepository.normalizeDomain("magnet:?xt=urn:btih:123"))
        assertEquals("", PreferencesRepository.normalizeDomain("example[1].com"))
        assertEquals("", PreferencesRepository.normalizeDomain("-example.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("example-.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("999.999.999.999"))
        assertEquals("", PreferencesRepository.normalizeDomain("010.0.0.1"))
        assertEquals("", PreferencesRepository.normalizeDomain("www.010.0.0.1"))
        assertEquals("", PreferencesRepository.normalizeDomain("www.1.2.3"))
        assertEquals("", PreferencesRepository.normalizeDomain("www.192.168.1.1"))
        assertEquals("", PreferencesRepository.normalizeDomain("example.123"))
        assertEquals("", PreferencesRepository.normalizeDomain("1.2.3.4::"))
        assertEquals("", PreferencesRepository.normalizeDomain("http://[ffff:1.2.3.4::]/"))
        assertEquals("", PreferencesRepository.normalizeDomain("${"a".repeat(64)}.example.com"))
        assertEquals("chrome", PreferencesRepository.suggestCodeFromContext("about:blank", "com.android.chrome"))
        assertEquals("[::ffff:192.168.1.1]", PreferencesRepository.extractDomainStem("::ffff:192.168.1.1"))
        assertEquals("github", PreferencesRepository.suggestCodeFromContext(null, " com.github.android "))

        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("github.com", PreferencesRepository.normalizeDomain("HTTPS://GITHUB.COM/LOGIN"))
            assertEquals("github", PreferencesRepository.suggestCodeFromContext("HTTPS://GITHUB.COM", "COM.GITHUB.ANDROID"))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun `strips leading dot and wildcard so cookie-style domains still match`() {
        assertEquals("example.com", PreferencesRepository.normalizeDomain(".example.com"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("*.example.com"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain(".*.example.com"))
        assertEquals("example.com", PreferencesRepository.normalizeDomain("*.www.Example.com:443"))
        assertEquals("", PreferencesRepository.normalizeDomain("*"))
        assertEquals("", PreferencesRepository.normalizeDomain("*."))
        assertEquals("github", PreferencesRepository.suggestCodeFromContext("*.github.com", null))
    }

    @Test
    fun `preserves www when it is the registrable domain label and keeps IPv4-mapped IPv6 whole`() {
        assertEquals("www.com", PreferencesRepository.normalizeDomain("https://www.com/login"))
        assertEquals("www.co.uk", PreferencesRepository.normalizeDomain("https://www.co.uk"))
        assertEquals("www.gov.in", PreferencesRepository.normalizeDomain("www.gov.in"))
        assertEquals("www", PreferencesRepository.extractDomainStem("https://www.com"))
        assertEquals("www", PreferencesRepository.extractDomainStem("https://www.co.uk"))
        assertEquals("[::ffff:192.168.1.1]", PreferencesRepository.extractDomainStem("http://[::ffff:192.168.1.1]:8080/login"))
    }

    @Test
    fun `autofill node domain resolver rejects non-network webScheme and normalizes valid domains`() {
        assertEquals("github.com", AssistStructureParser.resolveNodeDomain("www.github.com", "https"))
        assertEquals("github.com", AssistStructureParser.resolveNodeDomain("https://WWW.GitHub.com:443/login", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("localhost", "file"))
        assertNull(AssistStructureParser.resolveNodeDomain("com.android.providers.downloads", "content"))
        assertNull(AssistStructureParser.resolveNodeDomain("blank", "about"))
        assertNull(AssistStructureParser.resolveNodeDomain("void(0)", "javascript"))
        // Do not let a URL embedded in webDomain override the authoritative webScheme.
        assertNull(AssistStructureParser.resolveNodeDomain("https://example.com", "file"))
        assertNull(AssistStructureParser.resolveNodeDomain("http://example.com", "content"))
        assertNull(AssistStructureParser.resolveNodeDomain("ftp://example.com", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("ftp://example.com", null))
        assertNull(AssistStructureParser.resolveNodeDomain("chrome://settings", null))
        assertNull(AssistStructureParser.resolveNodeDomain("blob:https://example.com/uuid", null))
        assertNull(AssistStructureParser.resolveNodeDomain("view-source:https://example.com", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("mailto:a@evil.com", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("sip:alice@evil.com", null))
        assertNull(AssistStructureParser.resolveNodeDomain("acct:alice@evil.com", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("alice@evil.com", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("javascript:123", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("tel:12345", "https"))
        assertNull(AssistStructureParser.resolveNodeDomain("https:8080", "https"))
        assertEquals("example.com", AssistStructureParser.resolveNodeDomain("HTTPS://example.com", "HTTPS"))
        assertEquals("example.com", AssistStructureParser.resolveNodeDomain("https://example.com/login", null))

        assertEquals("example.com", PreferencesRepository.normalizeDomain("//user:pw@www.example.com/login"))
        assertEquals("", PreferencesRepository.normalizeDomain("https:////evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("sip:alice@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("acct:alice@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("xmpp:alice@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("http:alice@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("alice@evil.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("bad!host.com"))
        assertEquals("", PreferencesRepository.normalizeDomain("example.com;work"))
        assertEquals("", PreferencesRepository.normalizeDomain("my_site.com"))
        assertEquals("my_team.example.com", PreferencesRepository.normalizeDomain("https://my_team.example.com/login"))
        assertEquals("example", PreferencesRepository.suggestCodeFromContext("my_team.example.com", "com.android.chrome"))
        assertEquals("", PreferencesRepository.normalizeDomain("github.com(2)"))
        // Browsers report IDN hosts in punycode, so a Unicode entry is stored in the same form.
        assertEquals("xn--mnchen-3ya.de", PreferencesRepository.normalizeDomain("https://mu\u0308nchen.de/login"))
        assertEquals("xn--mnchen-3ya.de", PreferencesRepository.normalizeDomain("www.xn--mnchen-3ya.de"))
        // IDNA2003 would silently map this name onto the unrelated host strasse.de.
        assertEquals("", PreferencesRepository.normalizeDomain("stra\u00dfe.de"))
    }

    @Test
    fun `manual autofill only targets the focused field or identified password fields`() {
        // A missing focus is not permission to fill username, email and search fields with a password.
        assertEquals(emptyList<String>(), AssistStructureParser.selectTargetIds(emptyList(), null, true))
        assertEquals(listOf("password"), AssistStructureParser.selectTargetIds(listOf("password", "password"), null, true))
        assertEquals(listOf("focused"), AssistStructureParser.selectTargetIds(listOf("password"), "focused", true))
        assertEquals(listOf("focused"), AssistStructureParser.selectTargetIds(emptyList(), "focused", true))
        assertEquals(emptyList<String>(), AssistStructureParser.selectTargetIds(emptyList(), "focused", false))
        assertEquals(listOf("password"), AssistStructureParser.selectTargetIds(listOf("password"), "focused", false))
    }

    @Test
    fun `autofill targets exclude fields that belong to another web domain`() {
        val fields = listOf(
            "password" to "login.example.com",
            "framed" to "ads.tracker.test",
            "native" to null,
            "password" to "login.example.com"
        )
        assertEquals(
            listOf("password", "native"),
            AssistStructureParser.idsWithinDomain(fields, "login.example.com")
        )
        assertEquals(listOf("framed", "native"), AssistStructureParser.idsWithinDomain(fields, "ads.tracker.test"))
    }

    @Test
    fun `untrusted web subframes neither inherit parent domain nor masquerade as native fields`() {
        val verifiedParent = AssistStructureParser.NodeOrigin.Verified("github.com")
        assertEquals(
            verifiedParent,
            AssistStructureParser.resolveEffectiveOrigin(null, null, verifiedParent)
        )
        assertEquals(
            AssistStructureParser.NodeOrigin.Native,
            AssistStructureParser.resolveEffectiveOrigin("  ", null, AssistStructureParser.NodeOrigin.Native)
        )
        assertEquals(
            AssistStructureParser.NodeOrigin.UntrustedWeb,
            AssistStructureParser.resolveEffectiveOrigin(null, "data", verifiedParent)
        )
        assertEquals(
            AssistStructureParser.NodeOrigin.UntrustedWeb,
            AssistStructureParser.resolveEffectiveOrigin("evil.com", "ftp", verifiedParent)
        )
        assertEquals(
            AssistStructureParser.NodeOrigin.UntrustedWeb,
            AssistStructureParser.resolveEffectiveOrigin(
                "file:///sdcard/phish.html",
                "file",
                AssistStructureParser.NodeOrigin.Native
            )
        )
        assertEquals(
            AssistStructureParser.NodeOrigin.UntrustedWeb,
            AssistStructureParser.resolveEffectiveOrigin(
                null,
                null,
                AssistStructureParser.NodeOrigin.UntrustedWeb
            )
        )
    }

    @Test
    fun `autofill authentication rejects origin or package drift and empty live targets`() {
        val selfPkg = "io.github.lingyicute.starrypass"
        assertEquals(
            listOf("live-pw"),
            AssistStructureParser.resolveAuthenticatedTargets<String>(
                hasLiveStructure = true,
                liveParseFailed = false,
                liveTargets = listOf("live-pw"),
                liveWebDomain = "github.com",
                livePackageName = "com.android.chrome",
                expectedWebDomain = "github.com",
                expectedPackageName = "com.android.chrome",
                selfPackageName = selfPkg
            )
        )
        // Cross-origin redirect between onFillRequest and authentication must abort.
        assertEquals(
            emptyList<String>(),
            AssistStructureParser.resolveAuthenticatedTargets<String>(
                hasLiveStructure = true,
                liveParseFailed = false,
                liveTargets = listOf("evil-pw"),
                liveWebDomain = "evil.example",
                livePackageName = "com.android.chrome",
                expectedWebDomain = "github.com",
                expectedPackageName = "com.android.chrome",
                selfPackageName = selfPkg
            )
        )
        // A valid live structure with zero eligible targets must not fall back to stale IDs.
        assertEquals(
            emptyList<String>(),
            AssistStructureParser.resolveAuthenticatedTargets<String>(
                hasLiveStructure = true,
                liveParseFailed = false,
                liveTargets = emptyList(),
                liveWebDomain = "github.com",
                livePackageName = "com.android.chrome",
                expectedWebDomain = "github.com",
                expectedPackageName = "com.android.chrome",
                selfPackageName = selfPkg
            )
        )
        // Missing live structure cannot establish that the target is still safe.
        assertEquals(
            emptyList<String>(),
            AssistStructureParser.resolveAuthenticatedTargets<String>(
                hasLiveStructure = false,
                liveParseFailed = false,
                liveTargets = emptyList(),
                liveWebDomain = null,
                livePackageName = null,
                expectedWebDomain = "github.com",
                expectedPackageName = "com.android.chrome",
                selfPackageName = selfPkg
            )
        )
    }

    @Test
    fun `bilingual string resources have symmetric keys, clean CJK-Latin spacing, and no legacy wording`() {
        val enFile = File("src/main/res/values/strings.xml")
        val zhFile = File("src/main/res/values-zh/strings.xml")
        assertTrue(enFile.exists())
        assertTrue(zhFile.exists())

        fun parseStrings(file: File): Map<String, String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            val map = linkedMapOf<String, String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i)
                val name = el.attributes.getNamedItem("name").nodeValue
                map[name] = el.textContent
            }
            return map
        }

        val enMap = parseStrings(enFile)
        val zhMap = parseStrings(zhFile)

        assertEquals("EN and ZH string keys must match 1:1", enMap.keys, zhMap.keys)

        for ((key, value) in enMap) {
            assertFalse("EN string '$key' contains '%%': $value", value.contains("%%"))
        }

        // Between Chinese characters and ASCII letters/digits/symbols there must be whitespace or Chinese punctuation
        val adjacentCjkAsciiRegex = Regex("""[\u4e00-\u9fff][\x21-\x7e]|[\x21-\x7e][\u4e00-\u9fff]""")
        for ((key, value) in zhMap) {
            assertFalse("ZH string '$key' contains '%%': $value", value.contains("%%"))
            assertFalse("ZH string '$key' still contains legacy wording: $value", value.contains("\u539f\u7248"))
            val badMatch = adjacentCjkAsciiRegex.find(value)
            assertTrue(
                "ZH string '$key' has CJK directly touching ASCII ('${badMatch?.value}') without space or Chinese punctuation: $value",
                badMatch == null
            )
        }
    }

    @Test
    fun `cookie-style prefix cannot expose an unvalidated bracket host`() {
        for (raw in listOf(".[", "*.[example]", ".[abc]:80", "..[0")) {
            assertEquals(raw, "", PreferencesRepository.normalizeDomain(raw))
        }
        assertEquals("[::1]", PreferencesRepository.normalizeDomain("[::1]:8080"))
        assertEquals("[2001:db8::1]", PreferencesRepository.normalizeDomain("http://[2001:db8::1]/x"))
    }

    @Test
    fun `hosting platform in a package name is not suggested as the site code`() {
        assertEquals("someone", PreferencesRepository.suggestCodeFromContext(null, "io.github.someone.reader"))
        assertEquals("someone", PreferencesRepository.suggestCodeFromContext(null, "IO.GitLab.Someone"))
        assertEquals("github", PreferencesRepository.suggestCodeFromContext(null, "io.github"))
        assertEquals("github", PreferencesRepository.suggestCodeFromContext(null, "com.github.android"))
    }

    @Test
    fun `rejects multiple trailing dots while allowing a single FQDN root dot`() {
        assertEquals("example.com", PreferencesRepository.normalizeDomain("example.com."))
        assertEquals("", PreferencesRepository.normalizeDomain("example.com.."))
        assertEquals("", PreferencesRepository.normalizeDomain("https://example.com.../login"))
    }
}
