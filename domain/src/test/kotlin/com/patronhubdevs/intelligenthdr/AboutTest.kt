package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.about.*
import java.io.File

private var failures = 0; private var checks = 0
private fun check(c: Boolean, m: String) { checks++; if (!c) { failures++; println("  FAIL: $m") } }

fun runAboutTests(): Int {
    println("[about screen data]")
    check(PublisherIdentity.NAME == "PatronHubDevs IT Services", "publisher name is the official one")
    check(PublisherIdentity.WEBSITE_URL == "https://patronhubdevs.com" && PublisherIdentity.isSafeHttps(PublisherIdentity.WEBSITE_URL), "publisher website is the official HTTPS URL")
    check(java.net.URI(PublisherIdentity.WEBSITE_URL).host == "patronhubdevs.com", "publisher host is patronhubdevs.com")
    check(PublisherIdentity.PRODUCT_WEBSITE_URL == null, "no product website is invented while none is assigned")
    check(PublisherIdentity.copyright(2026) == "© 2026 PatronHubDevs IT Services. All rights reserved.", "copyright line format")
    check(PublisherIdentity.copyright(2031).startsWith("© 2031 "), "copyright uses the year it is given")
    for (bad in listOf(null, "", "  ", "http://patronhubdevs.com", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "https://user:pw@patronhubdevs.com", "https://", "not a url", "https:patronhubdevs.com"))
        check(!PublisherIdentity.isSafeHttps(bad), "rejects unsafe link: $bad")
    check(PublisherIdentity.isSafeHttps("https://videosphere.patronhubdevs.com"), "accepts a product sub-domain over https")

    val versions = Changelog.entries.map { it.version }
    check(versions.isNotEmpty() && versions.toSet().size == versions.size, "changelog versions are unique")
    check(Changelog.entries.none { it.isEmpty }, "every changelog entry lists at least one change")
    check(versions.all { Regex("""\d{4}\.\d{2}\.\d{2}(\.\d+)?""").matches(it) }, "changelog versions are date-based yyyy.MM.dd[.n]")
    check(Changelog.forVersion("1999.01.01") == null && Changelog.forVersion(null) == null && Changelog.forVersion("") == null, "an unknown version shows no changelog (never another release's)")
    check(Changelog.forVersion(versions.first())?.version == versions.first(), "lookup returns the matching entry only")
    // The installed version must have its own changelog entry: read versionName from the real build file when it can be found.
    val gradle = listOf("app/build.gradle.kts", "../app/build.gradle.kts").map(::File).firstOrNull { it.isFile }
    if (gradle == null) println("  note: app/build.gradle.kts not found from the working directory; version/changelog mapping not checked")
    else {
        val v = Regex("""versionName\s*=\s*"([^"]+)"""").find(gradle.readText())?.groupValues?.get(1)
        check(v != null && Changelog.forVersion(v) != null, "versionName in app/build.gradle.kts ($v) has a changelog entry")
        check(v == versions.first(), "the newest changelog entry is the current versionName")
        // versionCode convention (VERSIONING.md): yyMMdd * 100 + build of the day, taken from versionName yyyy.MM.dd[.n]; n defaults to 1.
        val code = Regex("""versionCode\s*=\s*(\d+)""").find(gradle.readText())?.groupValues?.get(1)?.toLongOrNull()
        val p = v?.split('.')?.map { it.toInt() }
        val expected = p?.let { ((it[0] % 100) * 10000L + it[1] * 100L + it[2]) * 100L + (it.getOrNull(3) ?: 1) }
        check(code != null && code == expected, "versionCode $code follows the yyMMdd*100+n convention for versionName $v (expected $expected)")
        check(code != null && code in 1..1_000_000_000L, "versionCode stays far below Android's 2,100,000,000 lint limit")
    }
    println("[about screen data] $checks checks, $failures failed")
    return failures
}
