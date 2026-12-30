package com.kongeskog.inkwell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class MatchingTest {

    private fun fakeApp(
        topicId: Int,
        name: String,
        apkLink: String,
        version: String = "1.0.0",
        checksum: String? = null,
    ) = CatalogApp(
        appKey = "forum:$topicId",
        topicId = topicId,
        reviewId = topicId,
        slug = name.lowercase(),
        name = name,
        category = "utilities",
        apkLink = apkLink,
        apkVersion = version,
        apkChecksum = checksum,
        description = "Test app",
        knownIssues = "",
        screenshotUrls = emptyList(),
        iconUrl = null,
        inkappsUrl = null,
        username = "tester",
        authorRating = 5,
        communityAverage = 4.8,
        communityPlainAverage = 4.8,
        communityCount = 10,
        authorIsDeveloper = true,
        mmdDedicated = true,
        views = 100,
        postsCount = 5,
        likeCount = 10,
        createdAt = "2026-10-01T00:00:00Z",
        updatedAt = "2026-10-01T00:00:00Z",
        versionUpdatedAt = null,
        lastAccessDate = null,
    )

    @Test
    fun matchesPreExistingAppsBySha256FdroidIdRepoSlugAndLabel() {
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)
        val shaC = "c".repeat(64)
        val shaD = "d".repeat(64)

        val catalog = listOf(
            fakeApp(1, "Calm Car", "https://github.com/kongeskog/calm-car/releases/download/v1.5.1/car.apk", "1.5.1", shaA),
            fakeApp(2, "SchildiChat Legacy - WhatsApp & More", "https://f-droid.org/packages/de.spiritcroc.riotx/", "1.6.0", null),
            fakeApp(3, "Katapult", "https://github.com/gezimos/Katapult/releases", "1.4.0", null),
            fakeApp(4, "CompactBible", "https://www.slowpixels.com/dl/CompactBible-1.1.5.apk", "1.1.5", null),
        )
        val installed = listOf(
            InstalledAppInfo("com.kongeskog.car", "Car Remote", "1.5.1", 15, "/a.apk", 100L, shaA, emptyList()),
            InstalledAppInfo("de.spiritcroc.riotx", "SchildiChat", "1.5.0", 150, "/b.apk", 100L, shaB, emptyList()),
            InstalledAppInfo("com.gezimos.katapult", "Katapult", "1.3.0", 13, "/c.apk", 100L, shaC, emptyList()),
            InstalledAppInfo("com.slowpixels.bible", "CompactBible", "1.1.0", 11, "/d.apk", 100L, shaD, emptyList()),
        )

        val bindings = Installed.matchBindings(catalog, installed, emptyMap())
        assertEquals(4, bindings.size)
        assertEquals("sha256", bindings["forum:1"]?.linkedBy)
        assertEquals("com.kongeskog.car", bindings["forum:1"]?.packageName)
        assertEquals("fdroid_id", bindings["forum:2"]?.linkedBy)
        assertEquals("repo_slug", bindings["forum:3"]?.linkedBy)
        assertEquals("label", bindings["forum:4"]?.linkedBy)
    }

    @Test
    fun skipsAmbiguousLabelMatches() {
        val catalog = listOf(fakeApp(50, "Notes", "https://example.com/notes.apk"))
        val installed = listOf(
            InstalledAppInfo("com.a.notes", "Notes", "1.0", 1, "/a.apk", 1L, "d".repeat(64), emptyList()),
            InstalledAppInfo("com.b.notes", "Notes", "2.0", 2, "/b.apk", 1L, "e".repeat(64), emptyList()),
        )
        val bindings = Installed.matchBindings(catalog, installed, emptyMap())
        assertTrue(bindings.isEmpty())
    }

    @Test
    fun detectsChecksumUpdateAndPreventsFalseDowngrade() {
        val oldSha = "1".repeat(64)
        val newSha = "2".repeat(64)

        // Newer forum version + different SHA -> UpdateAvailable
        val appNewer = fakeApp(10, "Ferry", "https://github.com/kongeskog/ferry/releases/download/v1.2.0/ferry.apk", "1.2.0", newSha)
        val bindingOld = AppBinding("forum:10", "com.kongeskog.ferry", "1.1.0", 11, oldSha, "sha256")
        val upd = Installed.checkAppUpdate(appNewer, bindingOld, null)
        assertNotNull(upd)
        assertEquals("1.2.0", upd!!.availableVersion)

        // User already installed 1.3.0 directly from GitHub while forum still has 1.2.0 -> NO false downgrade!
        val bindingAhead = AppBinding("forum:10", "com.kongeskog.ferry", "1.3.0", 13, oldSha, "install")
        assertNull(Installed.checkAppUpdate(appNewer, bindingAhead, null))

        // Ignored version suppresses prompt
        val bindingIgnored = bindingOld.copy(ignoredVersion = "1.2.0")
        assertNull(Installed.checkAppUpdate(appNewer, bindingIgnored, null))

        // Label-matched local build at same version (different signing/API keys) must NOT false-prompt
        val bindingLocalSameVer = AppBinding("forum:10", "com.kongeskog.ferry", "1.2.0", 12, oldSha, "label")
        assertNull(Installed.checkAppUpdate(appNewer, bindingLocalSameVer, null))

        // Install/sha256-matched app at same version with new SHA-256 DOES detect hotfix rebuild
        val bindingInstalledHotfix = AppBinding("forum:10", "com.kongeskog.ferry", "1.2.0", 12, oldSha, "install")
        assertNotNull(Installed.checkAppUpdate(appNewer, bindingInstalledHotfix, null))
    }

    @Test
    fun detectsGitHubAndFDroidResolvedUpdates() {
        val ghApp = fakeApp(20, "Katapult", "https://github.com/gezimos/Katapult/releases", "1.3.0")
        val ghBinding = AppBinding("forum:20", "com.gezimos.katapult", "1.3.0", 13, "a".repeat(64), "label")
        val ghResolved = ResolvedApk("https://example.com/k.apk", "1.4.0", sourceLabel = "GitHub")
        val ghUpdate = Installed.checkAppUpdate(ghApp, ghBinding, ghResolved)
        assertNotNull(ghUpdate)
        assertEquals("GitHub", ghUpdate!!.sourceLabel)
        assertEquals("1.4.0", ghUpdate.availableVersion)

        // Label-matched local build at same version with differing GitHub SHA must NOT false-prompt
        val ghSameVerDiffSha = ResolvedApk("https://example.com/k.apk", "1.3.0", sha256 = "f".repeat(64), sourceLabel = "GitHub")
        assertNull(Installed.checkAppUpdate(ghApp, ghBinding, ghSameVerDiffSha))

        // Install-matched app at same version with new GitHub SHA DOES detect hotfix rebuild
        assertNotNull(Installed.checkAppUpdate(ghApp, ghBinding.copy(linkedBy = "install"), ghSameVerDiffSha))

        val fdApp = fakeApp(21, "Notes", "https://f-droid.org/packages/org.fossify.notes/", "1.6.0")
        val fdBinding = AppBinding("forum:21", "org.fossify.notes", "1.6.0", 12L, "b".repeat(64), "fdroid_id")
        val fdResolved = ResolvedApk("https://f-droid.org/repo/org.fossify.notes_13.apk", "1.7.0", versionCode = 13L, sourceLabel = "F-Droid")
        val fdUpdate = Installed.checkAppUpdate(fdApp, fdBinding, fdResolved)
        assertNotNull(fdUpdate)
        assertEquals("F-Droid", fdUpdate!!.sourceLabel)
    }

    @Test
    fun sameApkIsNoUpdateEvenWhenTheTagDoesNotMatchItsVersionName() {
        val installedSha = "c".repeat(64)
        val app = fakeApp(22, "c:geo", "https://github.com/cgeo/cgeo/releases", "2026.12.24")
        val binding = AppBinding("forum:22", "cgeo.geocaching", "2026.12.24", 20261224L, installedSha, "manual")
        val sameFile = ResolvedApk(
            "https://example.com/c.apk",
            "market_20261224",
            sha256 = installedSha.uppercase(),
            sourceLabel = "GitHub",
        )
        assertNull(Installed.checkAppUpdate(app, binding, sameFile))

        // A different APK under a newer tag is still offered, and so is one with no checksum.
        val nextFile = sameFile.copy(versionName = "market_20270110", sha256 = "d".repeat(64))
        assertNotNull(Installed.checkAppUpdate(app, binding, nextFile))
        assertNotNull(Installed.checkAppUpdate(app, binding, nextFile.copy(sha256 = null)))
    }

    @Test
    fun summarizesOfflineAndNetworkedPermissions() {
        val offline = Installed.summarizePermissions(listOf("android.permission.CAMERA"))
        assertTrue(offline.isOffline)
        assertEquals(listOf("Camera"), offline.groups)

        val online = Installed.summarizePermissions(
            listOf("android.permission.INTERNET", "android.permission.ACCESS_FINE_LOCATION"),
        )
        assertFalse(online.isOffline)
        assertEquals(listOf("Internet", "Location"), online.groups)
    }

    @Test
    fun storePersistsCatalogBindingsAndEtagsAtomically() {
        val dir = Files.createTempDirectory("inkwell-store-test").toFile()
        try {
            val store = Store(dir)
            val app = fakeApp(42, "Calm QR", "https://github.com/kongeskog/calm-qr/releases/download/v1.0/a.apk", "1.0.0", "f".repeat(64))
            store.writeCatalog(listOf(app), fetchedAt = 123456L)
            val loaded = store.readCatalog()
            assertNotNull(loaded)
            assertEquals(123456L, loaded!!.fetchedAt)
            assertEquals(1, loaded.apps.size)
            assertEquals("Calm QR", loaded.apps[0].name)

            store.writeBindings(listOf(AppBinding("forum:42", "com.kongeskog.qr", "1.0.0", 1L, "f".repeat(64), "sha256")))
            assertEquals("com.kongeskog.qr", store.readBindings()["forum:42"]?.packageName)

            store.put("https://api.github.com/repos/a/b/releases/latest", "\"etag-1\"", "{\"tag_name\":\"v1.0\"}", 999L)
            assertEquals("\"etag-1\"", store.get("https://api.github.com/repos/a/b/releases/latest")?.etag)

            store.putTopicText(42, CachedTopicText("Offline QR scanner", "None"))
            assertEquals("Offline QR scanner", store.readTopicTexts()[42]?.description)
            assertEquals("None", store.readTopicTexts()[42]?.knownIssues)
            store.clearTopicTexts()
            assertTrue(store.readTopicTexts().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun matchesRenamedAndUpdatedAppsByGitHubRepoSlugWithoutCrossMatchingSiblings() {
        val catalog = listOf(
            fakeApp(
                14935,
                "eInk Audiobook Player",
                "https://github.com/wanderwildwood/mimidoku/releases/latest/download/mimidoku.apk",
                version = "1.3.76",
                checksum = "1".repeat(64),
            ),
            fakeApp(
                15869,
                "Calculator",
                "https://github.com/wanderwildwood/soroban/releases/latest/download/soroban.apk",
                version = "0.2.36",
                checksum = "2".repeat(64),
            ),
            fakeApp(
                15926,
                "Clock",
                "https://github.com/wanderwildwood/tokei/releases/latest/download/tokei.apk",
                version = "0.2.33",
                checksum = "3".repeat(64),
            ),
        )
        val installed = listOf(
            InstalledAppInfo(
                "com.wanderwildwood.mimidoku",
                "Audio Reader",
                "1.3.85",
                1385L,
                "/mimidoku.apk",
                100L,
                "9".repeat(64), // newer version, different SHA
                emptyList(),
            ),
            InstalledAppInfo(
                "com.wanderwildwood.soroban",
                "Abacus",
                "0.2.40",
                240L,
                "/soroban.apk",
                100L,
                "8".repeat(64), // newer version, different SHA
                emptyList(),
            ),
            InstalledAppInfo(
                "com.wanderwildwood.chikei",
                "Topo",
                "0.2.27",
                227L,
                "/chikei.apk",
                100L,
                "7".repeat(64), // NOT in catalog - must NOT match Clock!
                emptyList(),
            ),
        )

        val bindings = Installed.matchBindings(catalog, installed, emptyMap())
        assertEquals(2, bindings.size)
        assertEquals("com.wanderwildwood.mimidoku", bindings["forum:14935"]?.packageName)
        assertEquals("repo_slug", bindings["forum:14935"]?.linkedBy)
        assertEquals("com.wanderwildwood.soroban", bindings["forum:15869"]?.packageName)
        assertEquals("repo_slug", bindings["forum:15869"]?.linkedBy)
        assertNull(bindings["forum:15926"])
    }

    @Test
    fun matchesFoldedLabelsAndEinkSuffixesAndPrefersNewerDuplicateListing() {
        val olderDup = fakeApp(
            15269,
            "Messaging",
            "https://github.com/wanderwildwood/kotozute/releases/latest/download/kotozute.apk",
            version = "1",
        ).copy(updatedAt = "2026-09-24T00:00:00Z")
        val newerDup = fakeApp(
            15210,
            "Messaging",
            "https://github.com/wanderwildwood/kotozute/releases/latest/download/kotozute.apk",
            version = "1.35.62",
        ).copy(updatedAt = "2026-12-02T00:00:00Z")
        val futo = fakeApp(
            15001,
            "FUTO Keyboard E-ink Optimized",
            "https://example.com/futo.apk",
            version = "0.1.30",
        )
        val k9 = fakeApp(
            15002,
            "K-9 Mail",
            "https://example.com/k9.apk",
            version = "6.8",
        )

        val installed = listOf(
            InstalledAppInfo("com.wanderwildwood.kotozute", "Messaging", "1.35.74", 1L, "/k.apk", 1L, "a".repeat(64), emptyList()),
            InstalledAppInfo("org.futo.inputmethod.latin", "FUTO Keyboard", "0.1.30", 1L, "/f.apk", 1L, "b".repeat(64), emptyList()),
            InstalledAppInfo("com.fsck.k9", "K9 Mail", "6.8", 1L, "/m.apk", 1L, "c".repeat(64), emptyList()),
        )

        val bindings = Installed.matchBindings(listOf(olderDup, newerDup, futo, k9), installed, emptyMap())
        assertEquals("com.wanderwildwood.kotozute", bindings["forum:15210"]?.packageName)
        assertNull(bindings["forum:15269"])
        assertEquals("org.futo.inputmethod.latin", bindings["forum:15001"]?.packageName)
        assertEquals("label", bindings["forum:15001"]?.linkedBy)
        assertEquals("com.fsck.k9", bindings["forum:15002"]?.packageName)
        assertEquals("label", bindings["forum:15002"]?.linkedBy)
    }

    @Test
    fun storePersistsGitHubFDroidAndCodebergCustomSourcesBackwardsCompatibly() {
        val dir = Files.createTempDirectory("inkwell-custom-sources-test").toFile()
        try {
            val store = Store(dir)
            // Legacy JSON without sourceType / fdroidPackageId / displayName
            java.io.File(dir, "custom_repos.json").writeText(
                """[{"owner":"kongeskog","repo":"ferry","addedAt":100}]""",
            )
            val legacy = store.readCustomRepos()
            assertEquals(1, legacy.size)
            assertEquals(CustomSourceType.GITHUB, legacy[0].sourceType)
            assertEquals("custom:kongeskog/ferry", legacy[0].appKey)

            val multi = listOf(
                CustomRepo("kongeskog", "ferry", 100L, CustomSourceType.GITHUB, null, "Ferry"),
                CustomRepo("f-droid", "org.fossify.notes", 200L, CustomSourceType.FDROID, "org.fossify.notes", "Notes"),
                CustomRepo("davidanderlohr", "KompaktCalendar", 300L, CustomSourceType.CODEBERG, null, "Calendar"),
            )
            store.writeCustomRepos(multi)
            val loaded = store.readCustomRepos()
            assertEquals(multi, loaded)
            assertEquals("custom:fdroid:org.fossify.notes", loaded[1].appKey)
            assertEquals("https://f-droid.org/packages/org.fossify.notes/", loaded[1].apkLink)
            assertEquals("custom:codeberg:davidanderlohr/kompaktcalendar", loaded[2].appKey)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prefersReleasePackageWhenDebugSiblingIsAlsoInstalled() {
        val catalog = listOf(
            fakeApp(
                15210,
                "Messaging",
                "https://github.com/wanderwildwood/kotozute/releases/latest/download/kotozute.apk",
                version = "1.35.62",
            ),
            fakeApp(
                16001,
                "Still",
                "https://example.com/still.apk",
                version = "0.2.7",
            ),
        )
        val installed = listOf(
            InstalledAppInfo("com.wanderwildwood.kotozute", "Messaging", "1.35.74", 1L, "/k.apk", 1L, "1".repeat(64), emptyList()),
            InstalledAppInfo("com.wanderwildwood.kotozute.debug", "Messaging", "1.35.75", 2L, "/kd.apk", 2L, "2".repeat(64), emptyList()),
            InstalledAppInfo("com.kongeskog.still", "Still", "0.2.7", 1L, "/s.apk", 1L, "3".repeat(64), emptyList()),
            InstalledAppInfo("com.kongeskog.still.debug", "Still", "0.2.8", 2L, "/sd.apk", 2L, "4".repeat(64), emptyList()),
        )

        val bindings = Installed.matchBindings(catalog, installed, emptyMap())
        assertEquals("com.wanderwildwood.kotozute", bindings["forum:15210"]?.packageName)
        assertEquals("repo_slug", bindings["forum:15210"]?.linkedBy)
        assertEquals("com.kongeskog.still", bindings["forum:16001"]?.packageName)
        assertEquals("label", bindings["forum:16001"]?.linkedBy)
    }

    @Test
    fun matchesInkWellSelfPackageWithoutFalseSameVersionPrompt() {
        val inkwellListing = fakeApp(
            16943,
            "InkWell",
            "https://github.com/kongeskog/inkwell/releases/download/v1.1.0/InkWell-1.1.0.apk",
            version = "1.1.0",
            checksum = "a".repeat(64),
        ).copy(packageNameHint = "com.kongeskog.inkwell")

        val installedSelf = InstalledAppInfo(
            packageName = "com.kongeskog.inkwell",
            label = "InkWell",
            versionName = "1.1.0",
            versionCode = 3L,
            sourceDir = "/inkwell.apk",
            lastUpdateTime = 100L,
            sha256 = "b".repeat(64), // e.g. locally built/signed APK at same version
            permissions = emptyList(),
        )

        val bindings = Installed.matchBindings(
            catalog = listOf(inkwellListing),
            installed = listOf(installedSelf),
            existingBindings = emptyMap(),
            selfPackageName = "com.kongeskog.inkwell",
        )
        val selfBinding = bindings["forum:16943"]
        assertNotNull(selfBinding)
        assertEquals("com.kongeskog.inkwell", selfBinding!!.packageName)
        assertEquals("self", selfBinding.linkedBy)

        // Same version must be treated as up to date (no false update prompt)
        assertNull(Installed.checkAppUpdate(inkwellListing, selfBinding, null))

        // Genuinely newer release is detected as an update
        val newerResolved = ResolvedApk(
            downloadUrl = "https://github.com/kongeskog/inkwell/releases/download/v1.2.0/InkWell-1.2.0.apk",
            versionName = "1.2.0",
            sourceLabel = "GitHub",
        )
        val upd = Installed.checkAppUpdate(inkwellListing, selfBinding, newerResolved)
        assertNotNull(upd)
        assertEquals("1.2.0", upd!!.availableVersion)
    }

    @Test
    fun detectsSvgIconsByUrlAndContentHeaders() {
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertFalse(ImageCache.isLikelySvg(pngHeader, "https://example.com/icon.png"))
        assertTrue(
            ImageCache.isLikelySvg(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 108 108\"></svg>".toByteArray(),
                "https://example.com/no-ext",
            ),
        )
        assertTrue(
            ImageCache.isLikelySvg(
                "<?xml version=\"1.0\"?>\n<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\">\n<svg></svg>".toByteArray(),
                "https://example.com/raw",
            ),
        )
        assertTrue(
            ImageCache.isLikelySvg(
                ByteArray(0),
                "https://upload.wikimedia.org/wikipedia/commons/6/6b/WhatsApp.svg?utm_source=test",
            ),
        )
    }
}
