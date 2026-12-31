#!/usr/bin/env python3
"""Unit tests for tools/sync_catalog.py."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import sync_catalog as sc  # noqa: E402


class SyncCatalogTest(unittest.TestCase):
    def _sample_forum_topics_and_reviews(self):
        cat_root = {
            "topic_list": {
                "more_topics_url": "/c/sideloaded-apps-ranking/28?order=created&page=1",
                "topics": [
                    {
                        "id": 1001,
                        "slug": "calm-qr",
                        "title": "Calm QR",
                        "views": 900,
                        "posts_count": 20,
                        "like_count": 30,
                        "created_at": "2026-09-01T00:00:00Z",
                        "last_posted_at": "2026-12-26T19:37:30Z",
                        "bumped_at": "2026-12-26T19:37:30Z",
                        "apk_app_name": "Calm QR",
                        "apk_app_category": "utilities",
                        "apk_community_average": 4.9,
                        "apk_community_plain_average": 4.95,
                        "apk_community_count": 15,
                        "apk_author_is_developer": True,
                        "apk_mmd_dedicated": True,
                    },
                    {
                        "id": 1002,
                        "slug": "broken-app",
                        "title": "Broken App",
                        "views": 50,
                        "posts_count": 2,
                        "like_count": 1,
                        "created_at": "2026-09-02T00:00:00Z",
                    },
                ],
            }
        }
        rev_root = {
            "total_count": 3,
            "reviews": [
                {
                    "id": 10,
                    "topic_id": 1001,
                    "username": "kongeskog",
                    "app_name": "Calm QR",
                    "app_category": "utilities",
                    "apk_link": "https://github.com/kongeskog/calm-qr/releases/download/v1.0.0/calm-qr.apk",
                    "apk_version": "1.0.0",
                    "author_rating": 5,
                    "app_description": "Offline QR scanner.",
                    "known_issues": "",
                    "screenshot_urls": [],
                    "apk_checksum": "A" * 64,
                    "community_average": 4.9,
                    "community_count": 15,
                    "author_is_developer": True,
                    "mmd_dedicated": True,
                    "created_at": "2026-09-01T00:00:00Z",
                    "updated_at": "2026-10-01T00:00:00Z",
                },
                {
                    "id": 11,
                    "topic_id": 1002,
                    "username": "someone",
                    "app_name": "Broken App",
                    "app_category": "other",
                    "apk_link": "https://example.com/dead.apk",
                    "apk_version": "0.1",
                    "app_description": "Old dead listing",
                    "known_issues": "",
                    "screenshot_urls": [],
                    "apk_checksum": "",
                    "created_at": "2026-09-02T00:00:00Z",
                    "updated_at": "2026-09-02T00:00:00Z",
                },
                {
                    "id": 12,
                    "topic_id": 9999,
                    "username": "ghost",
                    "app_name": "Deleted Topic",
                    "app_category": "utilities",
                    "apk_link": "https://example.com/deleted.apk",
                    "apk_version": "1.0",
                    "app_description": "Should be filtered out",
                    "created_at": "2026-08-01T00:00:00Z",
                    "updated_at": "2026-08-01T00:00:00Z",
                },
            ],
        }
        topics, more = sc.parse_category_page(cat_root)
        reviews, total = sc.parse_reviews_page(rev_root)
        self.assertEqual(more, "/c/sideloaded-apps-ranking/28?order=created&page=1")
        self.assertEqual(total, 3)
        return sc.join_forum_catalog(topics, reviews)

    def test_join_filters_dead_topics_and_normalizes_checksum(self):
        forum_apps = self._sample_forum_topics_and_reviews()
        self.assertEqual(len(forum_apps), 2)
        calm = next(a for a in forum_apps if a["topicId"] == 1001)
        self.assertEqual(calm["appKey"], "forum:1001")
        self.assertEqual(calm["apkChecksum"], "a" * 64)
        self.assertEqual(calm["updatedAt"], "2026-12-26T19:37:30Z")
        self.assertEqual(calm["description"], sc.LEGACY_DESCRIPTION_NOTICE)
        self.assertEqual(calm["knownIssues"], "")
        self.assertTrue(calm["liveForumText"])
        broken = next(a for a in forum_apps if a["topicId"] == 1002)
        self.assertIsNone(broken["apkChecksum"])
        self.assertEqual(broken["description"], sc.LEGACY_DESCRIPTION_NOTICE)

    def test_merge_adds_curated_applies_overrides_and_excludes(self):
        forum_apps = self._sample_forum_topics_and_reviews()
        extra_config = {
            "schema_version": 1,
            "apps": [
                {
                    "id": "my-fork",
                    "name": "My Independent App",
                    "category": "Music",
                    "apk_link": "https://github.com/kongeskog/ferry/releases",
                    "description": "Independent E Ink music player.",
                    "mmd_dedicated": True,
                    "package_name": "com.kongeskog.ferry",
                }
            ],
            "overrides": {
                "1001": {
                    "apk_version": "1.2.0",
                    "known_issues": "None",
                }
            },
            "exclude_topic_ids": [1002],
        }
        merged, forum_count, curated_count = sc.merge_catalog(
            forum_apps=forum_apps,
            extra_config=extra_config,
            now_iso="2026-12-27T00:00:00Z",
            resolve_online=False,
        )
        self.assertEqual(forum_count, 1)
        self.assertEqual(curated_count, 1)
        self.assertEqual(len(merged), 2)

        calm = next(a for a in merged if a["appKey"] == "forum:1001")
        self.assertEqual(calm["apkVersion"], "1.2.0")
        self.assertEqual(calm["knownIssues"], "None")
        self.assertFalse(calm["isCurated"])

        curated = next(a for a in merged if a["appKey"] == "curated:my-fork")
        self.assertTrue(curated["isCurated"])
        self.assertEqual(curated["sourceOrigin"], "curated")
        self.assertEqual(curated["category"], "music")
        self.assertEqual(curated["username"], "kongeskog")
        self.assertEqual(curated["packageNameHint"], "com.kongeskog.ferry")
        self.assertEqual(curated["homepageUrl"], "https://github.com/kongeskog/ferry")

    def test_replaces_topic_id_swaps_forum_entry(self):
        forum_apps = self._sample_forum_topics_and_reviews()
        extra_config = {
            "apps": [
                {
                    "id": "better-app",
                    "name": "Better Replacement",
                    "category": "utilities",
                    "apk_link": "https://example.com/better.apk",
                    "replaces_topic_id": 1002,
                }
            ]
        }
        merged, forum_count, curated_count = sc.merge_catalog(
            forum_apps=forum_apps,
            extra_config=extra_config,
            now_iso="2026-12-27T00:00:00Z",
            resolve_online=False,
        )
        self.assertEqual(forum_count, 1)
        self.assertEqual(curated_count, 1)
        self.assertFalse(any(a["topicId"] == 1002 for a in merged))

    def test_pick_best_apk_asset_prefers_arm64_release(self):
        assets = [
            {"name": "app-x86_64-release.apk", "browser_download_url": "https://x/1.apk"},
            {"name": "app-armeabi-v7a-release.apk", "browser_download_url": "https://x/2.apk"},
            {"name": "app-arm64-v8a-debug.apk", "browser_download_url": "https://x/3.apk"},
            {"name": "app-universal-release.apk", "browser_download_url": "https://x/4.apk"},
            {"name": "app-arm64-v8a-release.apk", "browser_download_url": "https://x/5.apk"},
            {"name": "notes.txt", "browser_download_url": "https://x/notes.txt"},
        ]
        best = sc.pick_best_apk_asset(assets)
        self.assertIsNotNone(best)
        self.assertEqual(best["name"], "app-arm64-v8a-release.apk")

    def test_cli_skip_forum_reuses_previous_and_detects_no_change(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            prev = root / "prev.json"
            extra = root / "extra.json"
            out = root / "out"

            forum_apps = self._sample_forum_topics_and_reviews()
            prev.write_text(json.dumps({
                "schema_version": 1,
                "generated_at": "2026-12-26T00:00:00Z",
                "apps": forum_apps,
            }), encoding="utf-8")
            extra.write_text(json.dumps({
                "schema_version": 1,
                "apps": [],
                "overrides": {},
                "exclude_topic_ids": [],
            }), encoding="utf-8")

            rc = sc.main([
                "--extra", str(extra),
                "--previous", str(prev),
                "--out", str(out),
                "--skip-forum",
                "--offline-curated",
            ])
            self.assertEqual(rc, 0)
            summary = json.loads((out / "summary.json").read_text(encoding="utf-8"))
            self.assertFalse(summary["apps_changed"])
            self.assertEqual(summary["stats"]["total_apps"], 2)
            idx_doc = json.loads((out / "index.json").read_text(encoding="utf-8"))
            self.assertIn("CC BY-NC-SA 3.0", idx_doc["license_note"])
            for a in idx_doc["apps"]:
                self.assertEqual(a["description"], sc.LEGACY_DESCRIPTION_NOTICE)
                self.assertEqual(a["knownIssues"], "")
                self.assertTrue(a["liveForumText"])

    def _build_synthetic_axml(self, package_name: str, utf8: bool = True) -> bytes:
        import struct

        strings = ["manifest", "package", package_name]
        encoded = bytearray()
        offsets = []
        for s in strings:
            offsets.append(len(encoded))
            if utf8:
                raw = s.encode("utf-8")
                encoded.append(len(s))
                encoded.append(len(raw))
                encoded.extend(raw)
                encoded.append(0)
            else:
                raw = s.encode("utf-16le")
                encoded.extend(struct.pack("<H", len(s)))
                encoded.extend(raw)
                encoded.extend(b"\x00\x00")
        while len(encoded) % 4 != 0:
            encoded.append(0)

        sp_header_size = 28
        strings_start = sp_header_size + len(offsets) * 4
        sp_size = strings_start + len(encoded)
        sp_chunk = (
            struct.pack("<HHI", 0x0001, sp_header_size, sp_size)
            + struct.pack("<5I", len(strings), 0, 0x100 if utf8 else 0, strings_start, 0)
            + b"".join(struct.pack("<I", o) for o in offsets)
            + bytes(encoded)
        )

        # Start element chunk for <manifest package="...">
        se_header = struct.pack("<HHIII", 0x0102, 16, 16 + 20 + 20, 1, 0xFFFFFFFF)
        se_body = struct.pack("<iiHHHHHH", -1, 0, 20, 20, 1, 0, 0, 0)
        attr = struct.pack("<iiiHBBi", -1, 1, 2, 8, 0, 0x03, 2)
        se_chunk = se_header + se_body + attr

        total = 8 + len(sp_chunk) + len(se_chunk)
        return struct.pack("<HHI", 0x0003, 8, total) + sp_chunk + se_chunk

    def test_parses_axml_package_name_utf8_and_utf16(self):
        import io
        import zipfile

        for utf8 in (True, False):
            axml = self._build_synthetic_axml("com.wanderwildwood.mimidoku", utf8=utf8)
            self.assertEqual(sc.parse_axml_package_name(axml), "com.wanderwildwood.mimidoku")

            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("AndroidManifest.xml", axml)
            self.assertEqual(sc.extract_package_name_from_apk_bytes(buf.getvalue()), "com.wanderwildwood.mimidoku")

    def test_enrich_package_name_hints_uses_urls_and_previous_cache(self):
        apps = [
            {
                "appKey": "forum:1",
                "apkLink": "https://f-droid.org/packages/org.fossify.notes/",
                "packageNameHint": None,
            },
            {
                "appKey": "forum:2",
                "apkLink": "https://play.google.com/store/apps/details?id=com.spotify.music&hl=en",
                "packageNameHint": None,
            },
            {
                "appKey": "forum:3",
                "apkLink": "https://github.com/wanderwildwood/mimidoku/releases/latest/download/mimidoku.apk",
                "packageNameHint": None,
            },
        ]
        prev = [
            {
                "appKey": "forum:3",
                "apkLink": "https://github.com/wanderwildwood/mimidoku/releases/latest/download/mimidoku.apk",
                "packageNameHint": "com.wanderwildwood.mimidoku",
            }
        ]
        count = sc.enrich_package_name_hints(apps, prev_apps=prev, inspect_online=False)
        self.assertEqual(count, 3)
        self.assertEqual(apps[0]["packageNameHint"], "org.fossify.notes")
        self.assertEqual(apps[1]["packageNameHint"], "com.spotify.music")
        self.assertEqual(apps[2]["packageNameHint"], "com.wanderwildwood.mimidoku")

    def test_extract_upstream_source_handles_direct_apks_and_pages(self):
        self.assertEqual(
            sc.extract_upstream_source("https://github.com/kongeskog/inkwell/releases/download/v1.2.0/InkWell-1.2.0.apk"),
            ("github", "kongeskog", "inkwell"),
        )
        self.assertEqual(
            sc.extract_upstream_source("https://github.com/kongeskog/inkwell/releases"),
            ("github", "kongeskog", "inkwell"),
        )
        self.assertEqual(
            sc.extract_upstream_source("https://codeberg.org/user/app/releases/download/v1.0/app.apk"),
            ("codeberg", "user", "app"),
        )
        self.assertEqual(
            sc.extract_upstream_source("https://f-droid.org/repo/org.fossify.notes_12.apk"),
            ("fdroid", "org.fossify.notes", None),
        )
        self.assertIsNone(sc.extract_upstream_source("https://example.com/app.apk"))

    def test_pick_upstream_release_from_graphql_prefers_latest_and_falls_back_to_prerelease(self):
        sha = "b" * 64
        repo_latest = {
            "latestRelease": {
                "tagName": "v2.1.0",
                "isDraft": False,
                "isPrerelease": False,
                "publishedAt": "2026-12-30T20:00:00Z",
                "releaseAssets": {
                    "nodes": [
                        {"name": "app-x86_64.apk", "downloadUrl": "https://gh/x86.apk", "size": 100, "digest": None},
                        {"name": "app-arm64-v8a.apk", "downloadUrl": "https://gh/arm64.apk", "size": 2048, "digest": f"sha256:{sha}"},
                    ]
                },
            },
            "releases": {"nodes": []},
        }
        picked = sc.pick_upstream_release_from_graphql(repo_latest)
        self.assertIsNotNone(picked)
        self.assertEqual(picked["versionName"], "2.1.0")
        self.assertEqual(picked["downloadUrl"], "https://gh/arm64.apk")
        self.assertEqual(picked["sha256"], sha)
        self.assertEqual(picked["sizeBytes"], 2048)
        self.assertEqual(picked["sourceLabel"], "GitHub")
        self.assertEqual(picked["assetName"], "app-arm64-v8a.apk")

        repo_prerelease_only = {
            "latestRelease": None,
            "releases": {
                "nodes": [
                    {
                        "tagName": "v0.9.0-draft",
                        "isDraft": True,
                        "isPrerelease": False,
                        "publishedAt": "2026-12-30T21:00:00Z",
                        "releaseAssets": {"nodes": [{"name": "draft.apk", "downloadUrl": "https://gh/d.apk", "size": 1, "digest": None}]},
                    },
                    {
                        "tagName": "v0.8.0-beta1",
                        "isDraft": False,
                        "isPrerelease": True,
                        "publishedAt": "2026-12-29T10:00:00Z",
                        "releaseAssets": {"nodes": [{"name": "beta.apk", "downloadUrl": "https://gh/beta.apk", "size": 999, "digest": None}]},
                    },
                ]
            },
        }
        pre = sc.pick_upstream_release_from_graphql(repo_prerelease_only)
        self.assertIsNotNone(pre)
        self.assertEqual(pre["versionName"], "0.8.0-beta1")
        self.assertEqual(pre["downloadUrl"], "https://gh/beta.apk")

    def test_enrich_upstream_releases_preserves_cache_on_transient_failure(self):
        apps = [
            {"appKey": "forum:1", "apkLink": "https://github.com/org/ok/releases/download/v1.0/a.apk"},
            {"appKey": "forum:2", "apkLink": "https://github.com/org/flaky/releases/download/v1.0/b.apk"},
            {"appKey": "forum:3", "apkLink": "https://f-droid.org/packages/org.example.app/"},
        ]
        prev = [
            {
                "appKey": "forum:2",
                "apkLink": "https://github.com/org/flaky/releases/download/v1.0/b.apk",
                "upstreamRelease": {
                    "downloadUrl": "https://github.com/org/flaky/releases/download/v1.1/b.apk",
                    "versionName": "1.1",
                    "sourceLabel": "GitHub",
                },
            }
        ]

        def fake_graphql(repos):
            return {
                "org/ok": (True, {"downloadUrl": "https://github.com/org/ok/releases/download/v2.0/a.apk", "versionName": "2.0", "sourceLabel": "GitHub"}),
                "org/flaky": (False, None),
            }

        def fake_fdroid(pkg):
            return True, {"downloadUrl": f"https://f-droid.org/repo/{pkg}_5.apk", "versionName": "1.5", "versionCode": 5, "sourceLabel": "F-Droid"}

        count, synced_live = sc.enrich_upstream_releases(
            apps,
            prev_apps=prev,
            resolve_online=True,
            graphql_fetcher=fake_graphql,
            codeberg_fetcher=lambda o, r: (True, None),
            fdroid_fetcher=fake_fdroid,
        )
        self.assertTrue(synced_live)
        self.assertEqual(count, 3)
        self.assertEqual(apps[0]["upstreamRelease"]["versionName"], "2.0")
        # Transient error preserved previous cached upstreamRelease
        self.assertEqual(apps[1]["upstreamRelease"]["versionName"], "1.1")
        self.assertEqual(apps[2]["upstreamRelease"]["versionCode"], 5)

    def test_fetch_new_forum_apps_checks_page0_and_only_fetches_unknown_topics(self):
        page0 = {
            "topic_list": {
                "topics": [
                    # Pinned non-app topic (no apk_app_name) -> ignored
                    {"id": 14039, "slug": "rules", "title": "Rules", "created_at": "2026-04-01T00:00:00Z"},
                    # Already known app -> must NOT fetch /t/1001.json
                    {"id": 1001, "slug": "calm-qr", "title": "Calm QR", "apk_app_name": "Calm QR", "created_at": "2026-09-01T00:00:00Z"},
                    # Brand-new app -> must fetch /t/2001.json
                    {
                        "id": 2001,
                        "slug": "knock-app",
                        "title": "Knock",
                        "apk_app_name": "Knock",
                        "apk_app_category": "utilities",
                        "apk_mmd_dedicated": True,
                        "apk_author_is_developer": True,
                        "created_at": "2026-12-30T23:23:57Z",
                    },
                ]
            }
        }
        fetched_tids = []

        def fake_topic(tid):
            fetched_tids.append(tid)
            return {
                "id": tid,
                "apk_review": {
                    "id": 555,
                    "topic_id": tid,
                    "username": "kongeskog",
                    "app_name": "Knock",
                    "app_category": "utilities",
                    "apk_link": "https://github.com/kongeskog/knock/releases/download/v1.0.0/Knock-1.0.0.apk",
                    "apk_version": "1.0.0",
                    "app_description": "Should not be mirrored.",
                    "known_issues": "Should not be mirrored.",
                    "apk_checksum": "d" * 64,
                    "created_at": "2026-12-30T23:23:57Z",
                    "updated_at": "2026-12-30T23:23:57Z",
                },
            }

        new_apps = sc.fetch_new_forum_apps(
            known_topic_ids={1001},
            page_fetcher=lambda: page0,
            topic_fetcher=fake_topic,
        )
        self.assertEqual(fetched_tids, [2001])
        self.assertEqual(len(new_apps), 1)
        self.assertEqual(new_apps[0]["appKey"], "forum:2001")
        self.assertEqual(new_apps[0]["name"], "Knock")
        self.assertEqual(new_apps[0]["description"], sc.LEGACY_DESCRIPTION_NOTICE)
        self.assertEqual(new_apps[0]["knownIssues"], "")
        self.assertTrue(new_apps[0]["liveForumText"])

        # When 2001 is already known, zero /t/<id>.json calls are made.
        fetched_tids.clear()
        self.assertEqual(
            sc.fetch_new_forum_apps(known_topic_ids={1001, 2001}, page_fetcher=lambda: page0, topic_fetcher=fake_topic),
            [],
        )
        self.assertEqual(fetched_tids, [])


if __name__ == "__main__":
    unittest.main()
