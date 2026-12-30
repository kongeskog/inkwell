package com.kongeskog.inkwell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class IndexApiTest {

    @Test
    fun parsesForumMirroredAndCuratedAppsFromGitHubIndex() {
        val json = """
            {
              "schema_version": 1,
              "generated_at": "2026-12-27T06:17:00Z",
              "forum_synced_at": "2026-12-27T06:17:00Z",
              "forum_sync_status": "ok",
              "source": "kongeskog/inkwell",
              "stats": {
                "total_apps": 2,
                "forum_apps": 1,
                "curated_apps": 1
              },
              "apps": [
                {
                  "appKey": "forum:14056",
                  "sourceOrigin": "forum",
                  "topicId": 14056,
                  "reviewId": 1,
                  "slug": "katapult-by-gezimos",
                  "name": "Katapult",
                  "category": "utilities",
                  "apkLink": "https://github.com/gezimos/Katapult/releases",
                  "apkVersion": "1.7",
                  "apkChecksum": null,
                  "description": "Simple Kompakt launcher.",
                  "knownIssues": "",
                  "screenshotUrls": ["https://example.com/1.png"],
                  "iconUrl": "https://example.com/icon.png",
                  "inkappsUrl": null,
                  "homepageUrl": null,
                  "packageNameHint": null,
                  "username": "gezimos",
                  "authorRating": null,
                  "communityAverage": 5.0,
                  "communityPlainAverage": 5.0,
                  "communityCount": 52,
                  "authorIsDeveloper": true,
                  "mmdDedicated": false,
                  "views": 12000,
                  "postsCount": 80,
                  "likeCount": 120,
                  "createdAt": "2026-06-01T00:00:00Z",
                  "updatedAt": "2026-12-01T00:00:00Z",
                  "versionUpdatedAt": "2026-12-01T00:00:00Z",
                  "lastAccessDate": "2026-12-26T00:00:00Z",
                  "isCurated": false
                },
                {
                  "appKey": "curated:ferry",
                  "sourceOrigin": "curated",
                  "topicId": null,
                  "slug": "ferry",
                  "name": "Ferry",
                  "category": "music",
                  "apkLink": "https://github.com/kongeskog/ferry/releases/download/v0.2.0/Ferry-0.2.0.apk",
                  "apkVersion": "0.2.0",
                  "apkChecksum": "sha256:AABBCCDDEEFF00112233445566778899AABBCCDDEEFF00112233445566778899",
                  "description": "Offline E Ink music & podcast player.",
                  "knownIssues": "",
                  "screenshotUrls": [],
                  "iconUrl": "https://example.com/ferry.png",
                  "homepageUrl": "https://github.com/kongeskog/ferry",
                  "packageNameHint": "com.kongeskog.ferry",
                  "username": "kongeskog",
                  "authorIsDeveloper": true,
                  "mmdDedicated": true,
                  "isCurated": true
                }
              ]
            }
        """.trimIndent()

        val parsed = IndexApi.parseIndex(json)
        assertEquals(1, parsed.schemaVersion)
        assertEquals("2026-12-27T06:17:00Z", parsed.generatedAt)
        assertEquals("ok", parsed.forumSyncStatus)
        assertEquals("kongeskog/inkwell", parsed.source)
        assertEquals(2, parsed.apps.size)

        val forumApp = parsed.apps[0]
        assertEquals("forum:14056", forumApp.appKey)
        assertEquals(14056, forumApp.topicId)
        assertFalse(forumApp.isCurated)
        assertEquals("https://forum.mudita.com/t/katapult-by-gezimos/14056", forumApp.forumUrl)

        val curated = parsed.apps[1]
        assertEquals("curated:ferry", curated.appKey)
        assertNull(curated.topicId)
        assertTrue(curated.isCurated)
        assertTrue(curated.mmdDedicated)
        assertEquals("com.kongeskog.ferry", curated.packageNameHint)
        assertEquals("https://github.com/kongeskog/ferry", curated.homepageUrl)
        assertEquals(
            "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899",
            curated.apkChecksum,
        )
    }

    @Test
    fun matchesCuratedAppByPackageNameHintAndPersistsSettings() {
        val dir = Files.createTempDirectory("inkwell-index-test").toFile()
        try {
            val store = Store(dir)
            assertFalse(AppSettings().autoUpdate)
            val customUrl = "https://raw.githubusercontent.com/example/index/catalog/index.json"
            store.writeSettings(AppSettings(autoUpdate = true, useGitHubIndex = false, catalogIndexUrl = customUrl))
            val loadedSettings = store.readSettings()
            assertTrue(loadedSettings.autoUpdate)
            assertFalse(loadedSettings.useGitHubIndex)
            assertEquals(customUrl, loadedSettings.catalogIndexUrl)
            store.writeLastAutoCheckAt(987654L)
            assertEquals(987654L, store.readLastAutoCheckAt())

            val curated = IndexApi.parseIndex(
                """
                {
                  "apps": [
                    {
                      "id": "ferry",
                      "name": "Ferry Audio",
                      "category": "music",
                      "apk_link": "https://github.com/kongeskog/ferry/releases/download/v0.2.0/ferry.apk",
                      "apk_version": "0.2.0",
                      "package_name": "com.kongeskog.ferry",
                      "is_curated": true
                    }
                  ]
                }
                """.trimIndent(),
            ).apps

            store.writeCatalog(curated, fetchedAt = 42L, sourceLabel = "GitHub index", indexGeneratedAt = "2026-12-27T00:00:00Z")
            val stored = store.readCatalog()
            assertNotNull(stored)
            assertEquals("GitHub index", stored!!.sourceLabel)
            assertEquals("com.kongeskog.ferry", stored.apps[0].packageNameHint)
            assertTrue(stored.apps[0].isCurated)

            val installed = listOf(
                InstalledAppInfo("com.kongeskog.ferry", "Ferry", "0.1.0", 1L, "/f.apk", 1L, "a".repeat(64), emptyList()),
            )
            val bindings = Installed.matchBindings(stored.apps, installed, emptyMap())
            assertEquals("package_id", bindings["curated:ferry"]?.linkedBy)
            val updates = Installed.computeUpdates(stored.apps, bindings, emptyMap())
            assertEquals("0.2.0", updates["curated:ferry"]?.availableVersion)
            assertEquals("Index", updates["curated:ferry"]?.sourceLabel)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun searchRanksExactAndPrefixMatchesAboveDescriptionMatches() {
        val apps = IndexApi.parseIndex(
            """
            {
              "apps": [
                {
                  "appKey": "forum:1",
                  "name": "Weather Plus",
                  "category": "weather",
                  "apkLink": "https://example.com/w.apk",
                  "description": "Works well with Katapult launcher",
                  "communityAverage": 5.0,
                  "communityCount": 100
                },
                {
                  "appKey": "forum:2",
                  "name": "Katapult Helper",
                  "category": "utilities",
                  "apkLink": "https://example.com/h.apk",
                  "description": "Helper tool",
                  "communityAverage": 4.0,
                  "communityCount": 5
                },
                {
                  "appKey": "forum:3",
                  "name": "Katapult",
                  "category": "utilities",
                  "apkLink": "https://example.com/k.apk",
                  "description": "Launcher",
                  "communityAverage": 4.8,
                  "communityCount": 50
                }
              ]
            }
            """.trimIndent(),
        ).apps

        val ranked = filterAndSort(apps, "katapult", BrowseFilter(), categoryFilter = null)
        assertEquals(listOf("Katapult", "Katapult Helper", "Weather Plus"), ranked.map { it.name })
    }

    @Test
    fun defaultSortOrdersByMostRecentlyUpdatedAndStorePersistsFilter() {
        val apps = IndexApi.parseIndex(
            """
            {
              "apps": [
                {
                  "appKey": "forum:1",
                  "name": "Older Top Rated",
                  "category": "utilities",
                  "apkLink": "https://example.com/1.apk",
                  "communityAverage": 5.0,
                  "communityCount": 50,
                  "createdAt": "2026-06-01T00:00:00Z",
                  "updatedAt": "2026-08-01T00:00:00Z"
                },
                {
                  "appKey": "forum:2",
                  "name": "Fresh Release",
                  "category": "utilities",
                  "apkLink": "https://example.com/2.apk",
                  "communityAverage": 4.2,
                  "communityCount": 3,
                  "createdAt": "2026-09-01T00:00:00Z",
                  "updatedAt": "2026-12-22T09:55:28Z"
                },
                {
                  "appKey": "forum:3",
                  "name": "Version Bumped",
                  "category": "utilities",
                  "apkLink": "https://example.com/3.apk",
                  "communityAverage": 4.5,
                  "communityCount": 10,
                  "createdAt": "2026-07-01T00:00:00Z",
                  "updatedAt": "2026-11-01T00:00:00Z",
                  "versionUpdatedAt": "2026-12-20T12:00:00Z"
                }
              ]
            }
            """.trimIndent(),
        ).apps

        assertEquals(SortOption.RECENTLY_UPDATED, BrowseFilter().sort)
        val sorted = filterAndSort(apps, "", BrowseFilter(), categoryFilter = null)
        assertEquals(listOf("Fresh Release", "Version Bumped", "Older Top Rated"), sorted.map { it.name })

        val dir = Files.createTempDirectory("inkwell-filter-test").toFile()
        try {
            val store = Store(dir)
            val saved = BrowseFilter(
                mmdOnly = true,
                directOnly = false,
                ossOnly = true,
                inkAppsFilter = InkAppsFilter.ONLY_INKAPPS,
                sort = SortOption.TOP_RATED,
            )
            store.writeFilter(saved)
            assertEquals(saved, store.readFilter())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun filtersCatalogByOnInkAppsAndNotOnInkApps() {
        val apps = IndexApi.parseIndex(
            """
            {
              "apps": [
                {
                  "appKey": "forum:1",
                  "name": "Level",
                  "category": "utilities",
                  "apkLink": "https://example.com/level.apk",
                  "inkappsUrl": "https://inkapps.mudita.com/apps/27058cf7-f6bc-418c-b8fc-efe297182c6f"
                },
                {
                  "appKey": "forum:2",
                  "name": "Car",
                  "category": "tools",
                  "apkLink": "https://example.com/car.apk",
                  "inkappsUrl": null
                }
              ]
            }
            """.trimIndent(),
        ).apps

        val onlyInkApps = filterAndSort(apps, "", BrowseFilter(inkAppsFilter = InkAppsFilter.ONLY_INKAPPS), null)
        assertEquals(listOf("Level"), onlyInkApps.map { it.name })

        val notInkApps = filterAndSort(apps, "", BrowseFilter(inkAppsFilter = InkAppsFilter.NOT_INKAPPS), null)
        assertEquals(listOf("Car"), notInkApps.map { it.name })

        val all = filterAndSort(apps, "", BrowseFilter(inkAppsFilter = InkAppsFilter.ALL), null)
        assertEquals(2, all.size)
    }

    @Test
    fun ignoresLegacyUpdateNoticeWhenLiveForumTextIsTrue() {
        val parsed = IndexApi.parseIndex(
            """
            {
              "apps": [
                {
                  "appKey": "forum:100",
                  "topicId": 100,
                  "name": "Level",
                  "category": "utilities",
                  "apkLink": "https://example.com/level.apk",
                  "description": "Update InkWell to v1.2.0+ to load app descriptions.",
                  "knownIssues": "Legacy placeholder",
                  "liveForumText": true
                },
                {
                  "appKey": "curated:ferry",
                  "name": "Ferry",
                  "category": "music",
                  "apkLink": "https://example.com/ferry.apk",
                  "description": "Curated description stays intact.",
                  "liveForumText": false,
                  "isCurated": true
                }
              ]
            }
            """.trimIndent(),
        ).apps

        assertEquals("", parsed[0].description)
        assertEquals("", parsed[0].knownIssues)
        assertEquals("Curated description stays intact.", parsed[1].description)
    }

    @Test
    fun parsesAndPersistsUpstreamReleaseAndChecksFreshness() {
        val sha = "c".repeat(64)
        val parsed = IndexApi.parseIndex(
            """
            {
              "schema_version": 1,
              "generated_at": "2026-12-30T23:45:00Z",
              "upstream_synced_at": "2026-12-30T23:45:00Z",
              "apps": [
                {
                  "appKey": "forum:16943",
                  "topicId": 16943,
                  "name": "InkWell",
                  "category": "utilities",
                  "apkLink": "https://github.com/kongeskog/inkwell/releases/download/v1.1.0/InkWell-1.1.0.apk",
                  "apkVersion": "1.1.0",
                  "liveForumText": true,
                  "upstreamRelease": {
                    "downloadUrl": "https://github.com/kongeskog/inkwell/releases/download/v1.2.0/InkWell-1.2.0.apk",
                    "versionName": "1.2.0",
                    "sha256": "$sha",
                    "sizeBytes": 2946010,
                    "sourceLabel": "GitHub",
                    "assetName": "InkWell-1.2.0.apk"
                  }
                },
                {
                  "appKey": "forum:200",
                  "topicId": 200,
                  "name": "Katapult",
                  "category": "utilities",
                  "apkLink": "https://github.com/gezimos/Katapult/releases",
                  "liveForumText": true,
                  "upstreamRelease": {
                    "downloadUrl": "https://github.com/gezimos/Katapult/releases/download/v1.8/katapult.apk",
                    "versionName": "1.8",
                    "sourceLabel": "GitHub",
                    "assetName": "katapult.apk"
                  }
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("2026-12-30T23:45:00Z", parsed.upstreamSyncedAt)

        val directApp = parsed.apps[0]
        assertNotNull(directApp.upstreamRelease)
        assertEquals("1.2.0", directApp.upstreamRelease!!.versionName)
        assertEquals(sha, directApp.upstreamRelease!!.sha256)
        assertEquals(2946010L, directApp.upstreamRelease!!.sizeBytes)
        // DirectApk respects checkGithubDirectly; GitHubRelease always uses upstreamRelease.
        assertNotNull(directApp.usableUpstreamRelease(checkGithubDirectly = true))
        assertNull(directApp.usableUpstreamRelease(checkGithubDirectly = false))
        assertNotNull(parsed.apps[1].usableUpstreamRelease(checkGithubDirectly = false))

        // Persist and reload through Store
        val dir = Files.createTempDirectory("inkwell-upstream-test").toFile()
        try {
            val store = Store(dir)
            store.writeCatalog(
                parsed.apps,
                fetchedAt = 100L,
                sourceLabel = "GitHub index",
                indexGeneratedAt = parsed.generatedAt,
                upstreamSyncedAt = parsed.upstreamSyncedAt,
            )
            val reloaded = store.readCatalog()
            assertNotNull(reloaded)
            assertEquals("2026-12-30T23:45:00Z", reloaded!!.upstreamSyncedAt)
            assertEquals("1.2.0", reloaded.apps[0].upstreamRelease?.versionName)
            assertEquals(sha, reloaded.apps[0].upstreamRelease?.sha256)
        } finally {
            dir.deleteRecursively()
        }

        // Freshness checks
        val nowMs = java.time.Instant.parse("2026-12-31T00:15:00Z").toEpochMilli()
        assertTrue(IndexApi.isUpstreamFresh("2026-12-30T23:45:00Z", nowMillis = nowMs))
        assertTrue(IndexApi.isUpstreamFresh("2026-12-30T04:00:00Z", nowMillis = nowMs))
        assertFalse(IndexApi.isUpstreamFresh("2026-12-28T00:00:00Z", nowMillis = nowMs))
        assertFalse(IndexApi.isUpstreamFresh(null, nowMillis = nowMs))
        assertFalse(IndexApi.isUpstreamFresh("not-a-timestamp", nowMillis = nowMs))
    }
}
