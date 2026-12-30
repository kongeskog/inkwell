package com.kongeskog.inkwell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolverTest {

    @Test
    fun saysHowManyUpdateChecksDidNotHappen() {
        val limit = HttpError(403, "limit", gitHubLimitResetAt = 5L)
        val offline = java.io.IOException("offline")
        fun message(hasToken: Boolean, vararg failures: Exception) =
            Resolver.uncheckedMessage(failures.toList(), hasToken) { "time$it" }

        assertNull(message(false))
        assertEquals(
            "2 apps weren't checked. GitHub's hourly limit is used up. Try again after time5, or add a GitHub token in Settings.",
            message(false, limit, offline),
        )
        assertEquals(
            "1 app wasn't checked. GitHub's hourly limit is used up. Try again after time5.",
            message(true, limit),
        )
        assertEquals(
            "1 app wasn't checked. GitHub did not accept the token in Settings.",
            message(true, HttpError(401, "token")),
        )
        assertEquals("1 app wasn't checked. Try again later.", message(false, offline))
        assertEquals("1 app wasn't checked. Try again later.", message(false, HttpError(403, "refused")))
    }

    @Test
    fun classifiesAllRealForumLinkPatterns() {
        // Direct GitHub APK (extracts upstream repo too)
        val ghDirect = Resolver.classify("https://github.com/kongeskog/calm-car/releases/download/v1.6.0/Calm-Car-1.6.0.apk")
        assertTrue(ghDirect is InstallSource.DirectApk)
        assertEquals("kongeskog/calm-car", (ghDirect as InstallSource.DirectApk).githubRepo)
        assertTrue(ghDirect.isOpenSource)
        assertTrue(ghDirect.installableDirectly)

        // GitHub releases page, repo root, tree/main, tag with query string
        val katapult = Resolver.classify("https://github.com/gezimos/Katapult/releases")
        assertEquals(InstallSource.GitHubRelease("gezimos", "Katapult", null), katapult)

        val operator = Resolver.classify("https://github.com/OperatorChat/Operator/tree/main")
        assertEquals(InstallSource.GitHubRelease("OperatorChat", "Operator", null), operator)

        val tagWithUtm = Resolver.classify("https://github.com/MOIIZEZ/Manager/releases/tag/v1.3.0?utm_source=chatgpt.com")
        assertEquals(InstallSource.GitHubRelease("MOIIZEZ", "Manager", "v1.3.0"), tagWithUtm)

        // F-Droid package pages (with and without locale prefix) & direct F-Droid repo APK
        val schildi = Resolver.classify("https://f-droid.org/packages/de.spiritcroc.riotx/")
        assertEquals(InstallSource.FDroidPackage("de.spiritcroc.riotx"), schildi)

        val ddgPl = Resolver.classify("https://f-droid.org/pl/packages/com.duckduckgo.mobile.android/")
        assertEquals(InstallSource.FDroidPackage("com.duckduckgo.mobile.android"), ddgPl)

        val btDirect = Resolver.classify("https://f-droid.org/repo/com.atharok.btremote_27.apk")
        assertTrue(btDirect is InstallSource.DirectApk)
        assertEquals("com.atharok.btremote", btDirect.knownPackageId)
        assertTrue(btDirect.isOpenSource)

        // Codeberg direct APK & repo page
        val cbDirect = Resolver.classify("https://codeberg.org/jtaekman/sidespot/releases/download/v0.2.1/sidespot-v0.2.1.apk")
        assertTrue(cbDirect is InstallSource.DirectApk)
        assertEquals("jtaekman/sidespot", (cbDirect as InstallSource.DirectApk).codebergRepo)

        val cbPage = Resolver.classify("https://codeberg.org/davidanderlohr/KompaktCalendar/releases")
        assertEquals(InstallSource.CodebergRelease("davidanderlohr", "KompaktCalendar", null), cbPage)

        // Play Store with and without package id
        val play = Resolver.classify("https://play.google.com/store/apps/details?id=gov.la.omv.lawallet&hl=en_US")
        assertTrue(play is InstallSource.ExternalWeb)
        assertFalse(play.installableDirectly)
        assertFalse(play.isOpenSource)
        assertEquals("gov.la.omv.lawallet", play.knownPackageId)

        val barePlay = Resolver.classify("https://play.google.com")
        assertTrue(barePlay is InstallSource.ExternalWeb)
        assertNull(barePlay.knownPackageId)
    }

    @Test
    fun picksArm64OverUniversalAndExcludesX86AndDebug() {
        val assets = listOf(
            Resolver.ReleaseAsset("app-x86_64-release.apk", "https://example.com/x86_64.apk"),
            Resolver.ReleaseAsset("app-armeabi-v7a-release.apk", "https://example.com/v7a.apk"),
            Resolver.ReleaseAsset("app-arm64-v8a-debug.apk", "https://example.com/arm64-debug.apk"),
            Resolver.ReleaseAsset("app-universal-release.apk", "https://example.com/universal.apk"),
            Resolver.ReleaseAsset("app-arm64-v8a-release.apk", "https://example.com/arm64.apk"),
            Resolver.ReleaseAsset("checksums.txt", "https://example.com/checksums.txt"),
        )
        val picked = Resolver.pickBestApkAsset(assets)
        assertNotNull(picked)
        assertEquals("app-arm64-v8a-release.apk", picked!!.name)
    }

    @Test
    fun fallsBackToUniversalWhenNoArm64SpecificAsset() {
        val assets = listOf(
            Resolver.ReleaseAsset("Katapult-x86_64.apk", "https://example.com/x86.apk"),
            Resolver.ReleaseAsset("Katapult-wear.apk", "https://example.com/wear.apk"),
            Resolver.ReleaseAsset("Katapult-v1.4.apk", "https://example.com/katapult.apk"),
        )
        val picked = Resolver.pickBestApkAsset(assets)
        assertEquals("Katapult-v1.4.apk", picked?.name)
    }

    @Test
    fun rejectsOnlyIncompatibleX86AndTestApks() {
        val assets = listOf(
            Resolver.ReleaseAsset("app-x86.apk", "https://example.com/x86.apk"),
            Resolver.ReleaseAsset("app-androidTest.apk", "https://example.com/test.apk"),
        )
        assertNull(Resolver.pickBestApkAsset(assets))
    }

    @Test
    fun parsesGitHubReleaseIncludingSha256Digest() {
        val sha = "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef"
        val json = """
            {
              "tag_name": "v1.4.2",
              "draft": false,
              "prerelease": false,
              "body": "Bug fixes for Kompakt.",
              "assets": [
                {
                  "name": "Katapult-arm64-v8a.apk",
                  "size": 4194304,
                  "digest": "sha256:$sha",
                  "browser_download_url": "https://github.com/gezimos/Katapult/releases/download/v1.4.2/Katapult-arm64-v8a.apk"
                }
              ]
            }
        """.trimIndent()

        val resolved = Resolver.parseGitHubRelease(json)
        assertNotNull(resolved)
        assertEquals("1.4.2", resolved!!.versionName)
        assertEquals(sha, resolved.sha256)
        assertEquals(4194304L, resolved.sizeBytes)
        assertEquals("GitHub", resolved.sourceLabel)
    }

    @Test
    fun parsesFDroidApiV1Package() {
        val json = """
            {
              "packageName": "org.fossify.notes",
              "suggestedVersionCode": 13,
              "packages": [
                {"versionName": "1.7.0", "versionCode": 13},
                {"versionName": "1.6.0", "versionCode": 12}
              ]
            }
        """.trimIndent()
        val resolved = Resolver.parseFDroidPackage("org.fossify.notes", json)
        assertNotNull(resolved)
        assertEquals("https://f-droid.org/repo/org.fossify.notes_13.apk", resolved!!.downloadUrl)
        assertEquals("1.7.0", resolved.versionName)
        assertEquals(13L, resolved.versionCode)
        assertEquals("org.fossify.notes", resolved.packageNameHint)
    }

    @Test
    fun parsesCodebergReleaseAndGitHubPrereleaseFallback() {
        val cbJson = """
            {
              "tag_name": "v1.1.1",
              "draft": false,
              "prerelease": false,
              "body": "Codeberg build",
              "assets": [
                {"name": "KompaktCalendar.apk", "size": 2100000, "browser_download_url": "https://codeberg.org/davidanderlohr/KompaktCalendar/releases/download/v1.1.1/KompaktCalendar.apk"}
              ]
            }
        """.trimIndent()
        val cb = Resolver.parseCodebergRelease(cbJson)
        assertNotNull(cb)
        assertEquals("Codeberg", cb!!.sourceLabel)
        assertEquals("1.1.1", cb.versionName)

        val preListJson = """
            [
              {"tag_name": "v0.4.0-draft", "draft": true, "prerelease": false, "assets": [{"name": "a.apk", "browser_download_url": "https://x/a.apk"}]},
              {"tag_name": "v0.3.4-beta", "draft": false, "prerelease": true, "assets": [{"name": "op-arm64.apk", "browser_download_url": "https://x/op-arm64.apk"}]}
            ]
        """.trimIndent()
        val pre = Resolver.parseGitHubReleasesList(preListJson)
        assertNotNull(pre)
        assertEquals("0.3.4-beta", pre!!.versionName)
    }

    @Test
    fun parsesCustomGitHubInputs() {
        assertEquals("kongeskog" to "inkwell", Resolver.parseCustomGitHubInput("kongeskog/inkwell"))
        assertEquals("gezimos" to "Katapult", Resolver.parseCustomGitHubInput("https://github.com/gezimos/Katapult/releases"))
        assertEquals("owner" to "repo", Resolver.parseCustomGitHubInput("github.com/owner/repo.git"))
        assertNull(Resolver.parseCustomGitHubInput("not-a-repo"))
    }

    @Test
    fun parsesCustomSourcesForGitHubFDroidAndCodeberg() {
        val gh = Resolver.parseCustomSourceInput("kongeskog/ferry")
        assertEquals(Resolver.ParsedCustomSource(CustomSourceType.GITHUB, "kongeskog", "ferry"), gh)

        val fdUrl = Resolver.parseCustomSourceInput("https://f-droid.org/de/packages/org.fossify.notes/")
        assertEquals(Resolver.ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = "org.fossify.notes"), fdUrl)

        val fdPrefix = Resolver.parseCustomSourceInput("fdroid:com.atharok.btremote")
        assertEquals(Resolver.ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = "com.atharok.btremote"), fdPrefix)

        val fdBare = Resolver.parseCustomSourceInput("org.fossify.notes")
        assertEquals(Resolver.ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = "org.fossify.notes"), fdBare)

        val cbUrl = Resolver.parseCustomSourceInput("https://codeberg.org/davidanderlohr/KompaktCalendar/releases")
        assertEquals(Resolver.ParsedCustomSource(CustomSourceType.CODEBERG, "davidanderlohr", "KompaktCalendar"), cbUrl)

        val cbPrefix = Resolver.parseCustomSourceInput("codeberg:jtaekman/sidespot")
        assertEquals(Resolver.ParsedCustomSource(CustomSourceType.CODEBERG, "jtaekman", "sidespot"), cbPrefix)

        assertNull(Resolver.parseCustomSourceInput("just-a-word"))
    }

    @Test
    fun parsesGitHubRepoSearchResults() {
        val json = """
            {
              "items": [
                {
                  "name": "ACBridge",
                  "owner": {"login": "cybercat"},
                  "description": "Bridge utility",
                  "stargazers_count": 42
                },
                {
                  "name": "NoDesc",
                  "owner": {"login": "someone"},
                  "description": null,
                  "stargazers_count": 3
                }
              ]
            }
        """.trimIndent()
        val results = Resolver.parseGitHubRepoSearch(json)
        assertEquals(2, results.size)
        assertEquals("cybercat/ACBridge", results[0].slug)
        assertEquals("Bridge utility", results[0].description)
        assertEquals(42, results[0].stars)
        assertEquals("", results[1].description)
    }

    @Test
    fun resolveGitHubStopsImmediatelyOnRateLimitInsteadOfFallingThrough() {
        val store = InMemoryEtagStore()
        val requestedUrls = ArrayList<String>()
        val failures = ArrayList<Exception>()

        val result = Resolver.resolveGitHub(
            owner = "kongeskog",
            repo = "inkwell",
            tagHint = "v1.2.0",
            etagStore = store,
            onFailure = { failures += it },
            httpGet = { url, _, _ ->
                requestedUrls += url
                throw HttpError(403, "Rate limit exceeded", gitHubLimitResetAt = 9999L)
            },
        )

        assertNull(result)
        // Must NOT cascade into /releases/tags/v1.2.0 or /releases?per_page=5 after 403!
        assertEquals(listOf("https://api.github.com/repos/kongeskog/inkwell/releases/latest"), requestedUrls)
        assertEquals(1, failures.size)
        assertTrue(Resolver.isGitHubFatalAuthOrLimit(failures[0]))
    }

    @Test
    fun resolveGitHubCaches404OnLatestReleaseForPrereleaseOnlyRepos() {
        val store = InMemoryEtagStore()
        var now = 1_000_000L
        val requested = ArrayList<Pair<String, String?>>()
        val preListJson = """
            [
              {
                "tag_name": "v0.3.0-beta1",
                "draft": false,
                "prerelease": true,
                "assets": [
                  {"name": "app-arm64.apk", "browser_download_url": "https://github.com/org/pre/releases/download/v0.3.0-beta1/app-arm64.apk"}
                ]
              }
            ]
        """.trimIndent()

        val fakeGet: (String, Map<String, String>, String?) -> HttpResponse = { url, _, etag ->
            requested += url to etag
            when {
                url.endsWith("/releases/latest") -> throw HttpError(404, "Not Found")
                url.endsWith("/releases?per_page=5") && etag == "\"etag-pre\"" ->
                    HttpResponse(304, "", "\"etag-pre\"", url)
                url.endsWith("/releases?per_page=5") ->
                    HttpResponse(200, preListJson, "\"etag-pre\"", url)
                else -> error("Unexpected URL: $url")
            }
        }

        // First call: hits /releases/latest (404 -> cached) then /releases?per_page=5 (200).
        val r1 = Resolver.resolveGitHub("org", "pre", null, store, httpGet = fakeGet, nowMillis = { now })
        assertEquals("0.3.0-beta1", r1?.versionName)
        assertEquals(2, requested.size)

        // Second call 1 hour later: skips /releases/latest completely and gets free 304 on /releases?per_page=5!
        requested.clear()
        now += 60L * 60L * 1000L
        val r2 = Resolver.resolveGitHub("org", "pre", null, store, httpGet = fakeGet, nowMillis = { now })
        assertEquals("0.3.0-beta1", r2?.versionName)
        assertEquals(
            listOf("https://api.github.com/repos/org/pre/releases?per_page=5" to "\"etag-pre\""),
            requested,
        )

        // Third call 25 hours later (after 24h negative-cache TTL): re-checks /releases/latest without sending internal marker.
        requested.clear()
        now += 25L * 60L * 60L * 1000L
        val r3 = Resolver.resolveGitHub("org", "pre", null, store, httpGet = fakeGet, nowMillis = { now })
        assertEquals("0.3.0-beta1", r3?.versionName)
        assertEquals(
            listOf(
                "https://api.github.com/repos/org/pre/releases/latest" to null,
                "https://api.github.com/repos/org/pre/releases?per_page=5" to "\"etag-pre\"",
            ),
            requested,
        )
    }

    private class InMemoryEtagStore : EtagStore {
        private val map = LinkedHashMap<String, EtagStore.Entry>()
        override fun get(url: String): EtagStore.Entry? = map[url]
        override fun put(url: String, etag: String?, body: String, fetchedAt: Long) {
            map[url] = EtagStore.Entry(etag, body, fetchedAt)
        }
    }
}
