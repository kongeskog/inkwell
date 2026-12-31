#!/usr/bin/env python3
"""
Syncs the InkWell catalog index from forum.mudita.com Community Apps and merges
curated apps, overrides, and exclusions from catalog/extra-apps.json.

Stdlib-only Python 3. Designed to run in GitHub Actions (daily + on push to catalog/)
and locally without third-party dependencies.
"""

from __future__ import annotations

import argparse
import datetime as dt
import io
import json
import os
import re
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
import zlib
from pathlib import Path
from typing import Any

FORUM_BASE = "https://forum.mudita.com"
USER_AGENT = "InkWell-CatalogSync/1.0 (+https://github.com/kongeskog/inkwell)"
MAX_CAT_PAGES = 30
MAX_REVIEW_PAGES = 50
HTTP_TIMEOUT = 25

GITHUB_RESERVED = {
    "topics", "explore", "orgs", "users", "search", "settings",
    "marketplace", "sponsors", "features", "pricing", "enterprise", "about",
}

FDROID_PACKAGE_RE = re.compile(r"^/(?:[a-zA-Z_-]+/)?packages/([A-Za-z0-9._]+)/?$")
FDROID_REPO_APK_RE = re.compile(r"^/repo/([A-Za-z0-9._]+)_(\d+)\.apk$", re.IGNORECASE)
ANDROID_PACKAGE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$")
HEX64_RE = re.compile(r"^[0-9a-f]{64}$")
MAX_FALLBACK_APK_BYTES = 35 * 1024 * 1024
LEGACY_DESCRIPTION_NOTICE = (
    "Update InkWell to v1.2.0+ (Installed → Check for updates) to load app descriptions "
    "and known issues directly from forum.mudita.com "
    "(https://github.com/kongeskog/inkwell/releases)."
)

ALLOWED_OVERRIDE_FIELDS = {
    "name", "category", "apkLink", "apkVersion", "apkChecksum", "description",
    "knownIssues", "screenshotUrls", "iconUrl", "inkappsUrl", "homepageUrl",
    "packageNameHint", "username", "authorIsDeveloper", "mmdDedicated",
}

SNAKE_TO_CAMEL = {
    "apk_link": "apkLink",
    "apk_version": "apkVersion",
    "apk_checksum": "apkChecksum",
    "known_issues": "knownIssues",
    "screenshot_urls": "screenshotUrls",
    "icon_url": "iconUrl",
    "inkapps_url": "inkappsUrl",
    "homepage_url": "homepageUrl",
    "package_name": "packageNameHint",
    "package_name_hint": "packageNameHint",
    "author_is_developer": "authorIsDeveloper",
    "mmd_dedicated": "mmdDedicated",
}


def utc_now_iso() -> str:
    return dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def non_blank(value: Any) -> str | None:
    if value is None:
        return None
    s = str(value).strip()
    return s if s else None


def normalize_checksum(value: Any) -> str | None:
    s = non_blank(value)
    if not s:
        return None
    s = s.lower()
    if s.startswith("sha256:"):
        s = s[len("sha256:"):]
    return s if HEX64_RE.match(s) else None


def opt_float(value: Any) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        v = float(value)
        if v != v:  # NaN
            return None
        return v
    except (TypeError, ValueError):
        return None


def opt_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def http_get_json(url: str, headers: dict[str, str] | None = None, retries: int = 3) -> Any:
    req_headers = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    if headers:
        req_headers.update(headers)
    last_err: Exception | None = None
    for attempt in range(retries):
        req = urllib.request.Request(url, headers=req_headers, method="GET")
        try:
            with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw)
        except urllib.error.HTTPError as e:
            last_err = e
            if e.code in (429, 500, 502, 503, 504) and attempt + 1 < retries:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as e:
            last_err = e
            if attempt + 1 < retries:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise
    assert last_err is not None
    raise last_err


def http_post_json(
    url: str,
    payload: dict[str, Any],
    headers: dict[str, str] | None = None,
    retries: int = 3,
) -> Any:
    req_headers = {
        "User-Agent": USER_AGENT,
        "Accept": "application/json",
        "Content-Type": "application/json",
    }
    if headers:
        req_headers.update(headers)
    body_bytes = json.dumps(payload).encode("utf-8")
    last_err: Exception | None = None
    for attempt in range(retries):
        req = urllib.request.Request(url, data=body_bytes, headers=req_headers, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw)
        except urllib.error.HTTPError as e:
            last_err = e
            if e.code in (429, 500, 502, 503, 504) and attempt + 1 < retries:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as e:
            last_err = e
            if attempt + 1 < retries:
                time.sleep(1.5 * (attempt + 1))
                continue
            raise
    assert last_err is not None
    raise last_err


# ---- Mudita Forum mirror ----


def parse_category_page(root: dict[str, Any]) -> tuple[list[dict[str, Any]], str | None]:
    tl = root.get("topic_list") or {}
    more = non_blank(tl.get("more_topics_url"))
    topics_out: list[dict[str, Any]] = []
    for o in tl.get("topics") or []:
        if not isinstance(o, dict):
            continue
        tid = opt_int(o.get("id"))
        if not tid or tid <= 0:
            continue
        topics_out.append({
            "id": tid,
            "slug": str(o.get("slug") or ""),
            "title": str(o.get("title") or ""),
            "views": opt_int(o.get("views")) or 0,
            "postsCount": opt_int(o.get("posts_count")) or 0,
            "likeCount": opt_int(o.get("like_count")) or 0,
            "createdAt": str(o.get("created_at") or ""),
            "lastPostedAt": non_blank(o.get("last_posted_at")),
            "bumpedAt": non_blank(o.get("bumped_at")),
            "apkAppName": non_blank(o.get("apk_app_name")),
            "apkAppCategory": non_blank(o.get("apk_app_category")),
            "apkCommunityAverage": opt_float(o.get("apk_community_average")),
            "apkCommunityPlainAverage": opt_float(o.get("apk_community_plain_average")),
            "apkCommunityCount": opt_int(o.get("apk_community_count")),
            "apkAuthorIsDeveloper": bool(o.get("apk_author_is_developer", False)),
            "apkMmdDedicated": bool(o.get("apk_mmd_dedicated", False)),
            "apkIconUrl": non_blank(o.get("apk_icon_url")),
            "apkInkappsUrl": non_blank(o.get("apk_inkapps_url")),
            "apkLastAccessDate": non_blank(o.get("apk_last_access_date")),
            "apkVersionUpdatedAt": non_blank(o.get("apk_version_updated_at")),
        })
    return topics_out, more


def parse_review_record(o: dict[str, Any], fallback_topic_id: int | None = None) -> dict[str, Any] | None:
    if not isinstance(o, dict):
        return None
    tid = opt_int(o.get("topic_id")) or fallback_topic_id
    if not tid or tid <= 0:
        return None
    shots = [
        str(u).strip()
        for u in (o.get("screenshot_urls") or [])
        if str(u).strip()
    ]
    return {
        "id": opt_int(o.get("id")) or 0,
        "topicId": tid,
        "username": str(o.get("username") or "").strip(),
        "appName": str(o.get("app_name") or "").strip(),
        "appCategory": (str(o.get("app_category") or "").strip().lower() or "other"),
        "apkLink": str(o.get("apk_link") or "").strip(),
        "apkVersion": str(o.get("apk_version") or "").strip(),
        "authorRating": opt_int(o.get("author_rating")),
        "appDescription": str(o.get("app_description") or "").strip(),
        "knownIssues": str(o.get("known_issues") or "").strip(),
        "screenshotUrls": shots,
        "apkChecksum": normalize_checksum(o.get("apk_checksum")),
        "lastAccessDate": non_blank(o.get("last_access_date")),
        "communityAverage": opt_float(o.get("community_average")),
        "communityCount": opt_int(o.get("community_count")) or 0,
        "authorIsDeveloper": bool(o.get("author_is_developer", False)),
        "mmdDedicated": bool(o.get("mmd_dedicated", False)),
        "iconUrl": non_blank(o.get("icon_url")),
        "inkappsUrl": non_blank(o.get("inkapps_url")),
        "createdAt": str(o.get("created_at") or ""),
        "updatedAt": str(o.get("updated_at") or ""),
    }


def parse_reviews_page(root: dict[str, Any]) -> tuple[list[dict[str, Any]], int]:
    total = opt_int(root.get("total_count")) or 0
    out: list[dict[str, Any]] = []
    for o in root.get("reviews") or []:
        rec = parse_review_record(o)
        if rec is not None:
            out.append(rec)
    return out, total


def join_forum_catalog(topics: list[dict[str, Any]], reviews: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Inner-joins reviews with live Category 28 topics on topicId (matching ForumApi.joinCatalog)."""
    topic_by_id = {t["id"]: t for t in topics}
    deduped: dict[int, dict[str, Any]] = {}
    for rev in reviews:
        tid = rev["topicId"]
        if tid not in topic_by_id:
            continue
        existing = deduped.get(tid)
        if existing is None or rev["updatedAt"] >= existing["updatedAt"]:
            deduped[tid] = rev

    apps: list[dict[str, Any]] = []
    for tid in sorted(deduped.keys()):
        r = deduped[tid]
        t = topic_by_id[tid]
        apps.append({
            "appKey": f"forum:{tid}",
            "sourceOrigin": "forum",
            "topicId": tid,
            "reviewId": r["id"],
            "slug": t["slug"],
            "name": r["appName"] or t["apkAppName"] or t["title"],
            "category": r["appCategory"] or (t["apkAppCategory"].lower() if t["apkAppCategory"] else "other"),
            "apkLink": r["apkLink"],
            "apkVersion": r["apkVersion"],
            "apkChecksum": r["apkChecksum"],
            # Do not re-host third-party forum prose in the GitHub catalog mirror;
            # InkWell v1.2.0+ sees liveForumText=True and loads descriptions/known issues
            # directly on-device from forum.mudita.com/t/<topicId>.json, while older builds
            # display the friendly update notice instead of "No description provided."
            "description": LEGACY_DESCRIPTION_NOTICE,
            "knownIssues": "",
            "liveForumText": True,
            "screenshotUrls": r["screenshotUrls"],
            "iconUrl": r["iconUrl"] or t["apkIconUrl"],
            "inkappsUrl": r["inkappsUrl"] or t["apkInkappsUrl"],
            "homepageUrl": None,
            "packageNameHint": extract_known_package_from_url(r["apkLink"]),
            "username": r["username"],
            "authorRating": r["authorRating"],
            "communityAverage": r["communityAverage"] if r["communityAverage"] is not None else t["apkCommunityAverage"],
            "communityPlainAverage": t["apkCommunityPlainAverage"],
            "communityCount": max(r["communityCount"], t["apkCommunityCount"] or 0),
            "authorIsDeveloper": bool(r["authorIsDeveloper"] or t["apkAuthorIsDeveloper"]),
            "mmdDedicated": bool(r["mmdDedicated"] or t["apkMmdDedicated"]),
            "views": t["views"],
            "postsCount": t["postsCount"],
            "likeCount": t["likeCount"],
            "createdAt": r["createdAt"] or t["createdAt"],
            "updatedAt": max(
                r["updatedAt"] or "",
                t.get("bumpedAt") or "",
                t.get("lastPostedAt") or "",
                t.get("apkVersionUpdatedAt") or "",
                t["createdAt"] or "",
            ),
            "versionUpdatedAt": t["apkVersionUpdatedAt"],
            "lastAccessDate": r["lastAccessDate"] or t["apkLastAccessDate"],
            "isCurated": False,
        })
    return apps


def fetch_forum_catalog() -> list[dict[str, Any]]:
    topics: list[dict[str, Any]] = []
    for cat_page in range(MAX_CAT_PAGES):
        url = f"{FORUM_BASE}/c/sideloaded-apps-ranking/28.json?order=created&page={cat_page}"
        root = http_get_json(url)
        page_topics, more = parse_category_page(root)
        if not page_topics:
            break
        topics.extend(page_topics)
        if not more:
            break
        time.sleep(0.15)

    reviews: list[dict[str, Any]] = []
    for rev_page in range(MAX_REVIEW_PAGES):
        url = f"{FORUM_BASE}/sideloaded-apps/reviews.json?page={rev_page}"
        root = http_get_json(url)
        page_reviews, total = parse_reviews_page(root)
        if not page_reviews:
            break
        reviews.extend(page_reviews)
        if total > 0 and len(reviews) >= total:
            break
        time.sleep(0.15)

    return join_forum_catalog(topics, reviews)


def fetch_new_forum_apps(
    known_topic_ids: set[int],
    page_fetcher: Any = None,
    topic_fetcher: Any = None,
) -> list[dict[str, Any]]:
    """
    Lightweight 1-request incremental check for newly created apps on forum.mudita.com.
    Fetches only page 0 sorted by creation date; if any app topic ID is not in
    `known_topic_ids`, fetches `/t/<id>.json` (which includes `apk_review`) for only
    those new topics.
    """
    fetch_page = page_fetcher or (
        lambda: http_get_json(f"{FORUM_BASE}/c/sideloaded-apps-ranking/28.json?order=created&page=0")
    )
    fetch_topic = topic_fetcher or (
        lambda tid: http_get_json(f"{FORUM_BASE}/t/{tid}.json")
    )

    root = fetch_page()
    page_topics, _ = parse_category_page(root)
    new_topics = [
        t for t in page_topics
        if t.get("apkAppName") and t["id"] not in known_topic_ids
    ]
    if not new_topics:
        return []

    reviews: list[dict[str, Any]] = []
    for t in new_topics:
        tid = t["id"]
        try:
            topic_root = fetch_topic(tid)
            if isinstance(topic_root, dict):
                rec = parse_review_record(topic_root.get("apk_review"), fallback_topic_id=tid)
                if rec is not None:
                    reviews.append(rec)
        except Exception as e:
            print(f"WARNING: Failed fetching new forum topic {tid}: {e}", file=sys.stderr)
        time.sleep(0.15)

    return join_forum_catalog(new_topics, reviews)


# ---- Upstream release enrichment for curated extra-apps ----


def _is_incompatible_abi(name: str) -> bool:
    if "arm64" in name or "aarch64" in name:
        return False
    return (
        "x86_64" in name
        or "x86-64" in name
        or "amd64" in name
        or bool(re.search(r"(^|[-_.])x86([-_.]|$)", name))
        or "mips" in name
    )


def _is_excluded_variant(name: str) -> bool:
    return "androidtest" in name or bool(
        re.search(r"(^|[-_.])(wear|wearos|watch|androidtv|tv|automotive)([-_.]|$)", name)
    )


def _is_debug_build(name: str) -> bool:
    return bool(re.search(r"(^|[-_.])debug([-_.]|$)", name))


def _is_arm32_only(name: str) -> bool:
    if "arm64" in name or "aarch64" in name or "universal" in name:
        return False
    return (
        "armeabi" in name
        or "armv7" in name
        or "arm32" in name
        or bool(re.search(r"(^|[-_.])v7a([-_.]|$)", name))
    )


def _score_asset_tier(name: str) -> int:
    debug = _is_debug_build(name)
    arm64 = "arm64" in name or "aarch64" in name
    arm32 = _is_arm32_only(name)
    if not debug and arm64:
        return 0
    if not debug and not arm32:
        return 1
    if not debug and arm32:
        return 2
    if debug and arm64:
        return 3
    if debug and not arm32:
        return 4
    return 5


def _score_asset_flavor(name: str) -> int:
    if any(k in name for k in ("foss", "fdroid", "github", "nokey")):
        return 0
    if any(k in name for k in ("release", "signed", "universal")):
        return 1
    if any(k in name for k in ("gms", "play")):
        return 3
    return 2


def pick_best_apk_asset(assets: list[dict[str, Any]]) -> dict[str, Any] | None:
    """Matches Resolver.pickBestApkAsset for Mudita Kompakt (arm64-v8a, Android 12)."""
    compatible = []
    for a in assets:
        name = str(a.get("name") or "").strip()
        url = str(a.get("browser_download_url") or "").strip()
        if not name.lower().endswith(".apk") or not url:
            continue
        lower = name.lower()
        if _is_incompatible_abi(lower) or _is_excluded_variant(lower):
            continue
        compatible.append(a)
    if not compatible:
        return None
    compatible.sort(
        key=lambda a: (
            _score_asset_tier(str(a["name"]).lower()),
            _score_asset_flavor(str(a["name"]).lower()),
            len(str(a["name"])),
            str(a["name"]).lower(),
        )
    )
    return compatible[0]


def normalize_tag_version(tag: str) -> str:
    s = tag.strip()
    m = re.match(r"^[vV](?=\d)(.+)$", s)
    return m.group(1) if m else s


def parse_github_repo(url: str) -> tuple[str, str, str | None] | None:
    parsed = urllib.parse.urlparse(url.strip())
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host != "github.com":
        return None
    path = parsed.path or ""
    if path.lower().endswith(".apk"):
        return None
    segs = [s for s in path.split("/") if s]
    if len(segs) < 2:
        return None
    owner = segs[0]
    repo = segs[1].removesuffix(".git")
    if owner.lower() in GITHUB_RESERVED or not repo:
        return None
    tag_hint = segs[4] if len(segs) >= 5 and segs[2] == "releases" and segs[3] == "tag" else None
    return owner, repo, tag_hint


def parse_codeberg_repo(url: str) -> tuple[str, str] | None:
    parsed = urllib.parse.urlparse(url.strip())
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host != "codeberg.org":
        return None
    path = parsed.path or ""
    if path.lower().endswith(".apk"):
        return None
    segs = [s for s in path.split("/") if s]
    if len(segs) < 2:
        return None
    owner = segs[0]
    repo = segs[1].removesuffix(".git")
    return (owner, repo) if repo else None


def parse_fdroid_package(url: str) -> str | None:
    parsed = urllib.parse.urlparse(url.strip())
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host != "f-droid.org":
        return None
    path = parsed.path or ""
    m = FDROID_PACKAGE_RE.match(path)
    if m:
        return m.group(1)
    m2 = FDROID_REPO_APK_RE.match(path)
    return m2.group(1) if m2 else None


def parse_play_package(url: str) -> str | None:
    parsed = urllib.parse.urlparse(url.strip())
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host != "play.google.com":
        return None
    qs = urllib.parse.parse_qs(parsed.query)
    raw = (qs.get("id") or [None])[0]
    pkg = non_blank(raw)
    return pkg if pkg and ANDROID_PACKAGE_RE.match(pkg) else None


def parse_github_repo_any(url: str) -> tuple[str, str] | None:
    """Extracts (owner, repo) from any GitHub repo, release page, or release download APK URL."""
    parsed = urllib.parse.urlparse(url.strip())
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host != "github.com":
        return None
    path = parsed.path or ""
    segs = [s for s in path.split("/") if s]
    if path.lower().endswith(".apk"):
        if len(segs) < 4 or segs[2].lower() != "releases":
            return None
    elif len(segs) < 2:
        return None
    owner = segs[0]
    repo = segs[1].removesuffix(".git")
    if owner.lower() in GITHUB_RESERVED or not repo:
        return None
    return owner, repo


def parse_codeberg_repo_any(url: str) -> tuple[str, str] | None:
    """Extracts (owner, repo) from any Codeberg repo, release page, or release download APK URL."""
    parsed = urllib.parse.urlparse(url.strip())
    host = (parsed.hostname or "").lower().removeprefix("www.")
    if host != "codeberg.org":
        return None
    path = parsed.path or ""
    segs = [s for s in path.split("/") if s]
    if path.lower().endswith(".apk"):
        if len(segs) < 4 or segs[2].lower() != "releases":
            return None
    elif len(segs) < 2:
        return None
    owner = segs[0]
    repo = segs[1].removesuffix(".git")
    return (owner, repo) if repo else None


def extract_upstream_source(apk_link: str) -> tuple[str, str, str | None] | None:
    """Returns ('github', owner, repo), ('codeberg', owner, repo), or ('fdroid', pkg, None)."""
    gh = parse_github_repo_any(apk_link)
    if gh:
        return "github", gh[0], gh[1]
    cb = parse_codeberg_repo_any(apk_link)
    if cb:
        return "codeberg", cb[0], cb[1]
    fd = parse_fdroid_package(apk_link)
    if fd:
        return "fdroid", fd, None
    return None


def extract_known_package_from_url(url: str) -> str | None:
    return parse_fdroid_package(url) or parse_play_package(url)


# ---- Pure-stdlib Android Binary XML (AXML) & APK packageName inspection ----


def _read_axml_utf8_len(data: bytes, pos: int) -> tuple[int, int]:
    b0 = data[pos]
    if b0 & 0x80:
        return ((b0 & 0x7F) << 8) | data[pos + 1], pos + 2
    return b0, pos + 1


def _read_axml_utf16_len(data: bytes, pos: int) -> tuple[int, int]:
    u0 = struct.unpack_from("<H", data, pos)[0]
    if u0 & 0x8000:
        u1 = struct.unpack_from("<H", data, pos + 2)[0]
        return ((u0 & 0x7FFF) << 16) | u1, pos + 4
    return u0, pos + 2


def parse_axml_package_name(axml: bytes) -> str | None:
    """Extracts the Android manifest `package` attribute from binary AndroidManifest.xml."""
    if len(axml) < 8:
        return None
    res_type, header_size, _file_size = struct.unpack_from("<HHI", axml, 0)
    if res_type != 0x0003 or header_size < 8 or header_size > len(axml):
        return None

    strings: list[str] = []
    offset = header_size
    n = len(axml)

    while offset + 8 <= n:
        chunk_type, chunk_header_size, chunk_size = struct.unpack_from("<HHI", axml, offset)
        if chunk_size < 8 or offset + chunk_size > n:
            break

        if chunk_type == 0x0001 and chunk_header_size >= 28:  # RES_STRING_POOL_TYPE
            string_count, _style_count, flags, strings_start, _styles_start = struct.unpack_from(
                "<5I", axml, offset + 8
            )
            is_utf8 = bool(flags & 0x100)
            offsets_base = offset + chunk_header_size
            pool_base = offset + strings_start
            if offsets_base + string_count * 4 <= offset + chunk_size and pool_base <= offset + chunk_size:
                strings = []
                for i in range(string_count):
                    str_off = struct.unpack_from("<I", axml, offsets_base + i * 4)[0]
                    pos = pool_base + str_off
                    if pos >= offset + chunk_size:
                        strings.append("")
                        continue
                    try:
                        if is_utf8:
                            _char_len, pos = _read_axml_utf8_len(axml, pos)
                            byte_len, pos = _read_axml_utf8_len(axml, pos)
                            strings.append(axml[pos:pos + byte_len].decode("utf-8", errors="replace"))
                        else:
                            char_len, pos = _read_axml_utf16_len(axml, pos)
                            strings.append(axml[pos:pos + char_len * 2].decode("utf-16le", errors="replace"))
                    except (IndexError, struct.error):
                        strings.append("")

        elif chunk_type == 0x0102 and strings:  # RES_XML_START_ELEMENT_TYPE
            body = offset + chunk_header_size
            if body + 20 <= offset + chunk_size:
                _ns_idx, name_idx = struct.unpack_from("<ii", axml, body)
                attr_start, attr_size, attr_count = struct.unpack_from("<HHH", axml, body + 8)
                elem_name = strings[name_idx] if 0 <= name_idx < len(strings) else ""
                if elem_name == "manifest" and attr_size >= 20:
                    for j in range(attr_count):
                        aoff = body + attr_start + j * attr_size
                        if aoff + 20 > offset + chunk_size:
                            break
                        _a_ns, a_name, a_raw_val = struct.unpack_from("<iii", axml, aoff)
                        _v_size, _v_res0, v_type, v_data = struct.unpack_from("<HBBi", axml, aoff + 12)
                        if 0 <= a_name < len(strings) and strings[a_name] == "package":
                            val_idx = a_raw_val if a_raw_val >= 0 else (v_data if v_type == 0x03 else -1)
                            if 0 <= val_idx < len(strings):
                                cand = strings[val_idx].strip()
                                if ANDROID_PACKAGE_RE.match(cand):
                                    return cand
                    return None

        offset += chunk_size

    return None


def extract_package_name_from_apk_bytes(apk_bytes: bytes) -> str | None:
    try:
        with zipfile.ZipFile(io.BytesIO(apk_bytes)) as zf:
            axml = zf.read("AndroidManifest.xml")
        return parse_axml_package_name(axml)
    except Exception:
        return None


def _http_range_get(url: str, byte_range: str, max_bytes: int = MAX_FALLBACK_APK_BYTES) -> tuple[int, bytes, str]:
    req = urllib.request.Request(
        url,
        headers={"User-Agent": USER_AGENT, "Range": byte_range},
        method="GET",
    )
    with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
        code = resp.getcode() or 200
        content_range = resp.headers.get("Content-Range") or ""
        cl = opt_int(resp.headers.get("Content-Length"))
        if cl is not None and cl > max_bytes:
            raise ValueError(f"APK response too large ({cl} bytes)")
        chunks: list[bytes] = []
        total = 0
        while True:
            buf = resp.read(65536)
            if not buf:
                break
            total += len(buf)
            if total > max_bytes:
                raise ValueError("APK response exceeded size cap")
            chunks.append(buf)
        return code, b"".join(chunks), content_range


def _parse_content_range_start(header: str) -> int | None:
    m = re.match(r"bytes\s+(\d+)-(\d+)/(\d+|\*)", header.strip(), re.IGNORECASE)
    return int(m.group(1)) if m else None


def _http_head_length(url: str) -> tuple[str, int | None]:
    req = urllib.request.Request(
        url,
        headers={"User-Agent": USER_AGENT},
        method="HEAD",
    )
    with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
        return resp.geturl(), opt_int(resp.headers.get("Content-Length"))


def inspect_remote_apk_package_name(apk_url: str) -> str | None:
    """Reads only AndroidManifest.xml from a remote APK via explicit HTTP Range requests."""
    try:
        # Use HEAD first to resolve redirects and obtain Content-Length so we send explicit
        # `bytes=START-END` ranges (GitHub release CDN / Azure Blob rejects suffix `bytes=-N` with 501).
        target_url = apk_url
        total_len: int | None = None
        try:
            target_url, total_len = _http_head_length(apk_url)
        except Exception:
            total_len = None

        if total_len is not None and total_len > 22:
            tail_start = max(0, total_len - 65536)
            code, tail, content_range = _http_range_get(target_url, f"bytes={tail_start}-{total_len - 1}")
        else:
            code, tail, content_range = _http_range_get(target_url, "bytes=-65536")
            tail_start = _parse_content_range_start(content_range)

        if code == 200:
            return extract_package_name_from_apk_bytes(tail)
        if code != 206:
            return None

        parsed_start = _parse_content_range_start(content_range)
        if parsed_start is not None:
            tail_start = parsed_start
        if tail_start is None:
            return None

        eocd_pos = tail.rfind(b"PK\x05\x06")
        if eocd_pos < 0 or eocd_pos + 22 > len(tail):
            return None
        cd_size, cd_offset = struct.unpack_from("<II", tail, eocd_pos + 12)
        if cd_size == 0xFFFFFFFF or cd_offset == 0xFFFFFFFF or cd_size > 8 * 1024 * 1024:
            return None

        if cd_offset >= tail_start and (cd_offset - tail_start + cd_size) <= len(tail):
            cd_bytes = tail[cd_offset - tail_start:cd_offset - tail_start + cd_size]
        else:
            c2, cd_bytes, _ = _http_range_get(target_url, f"bytes={cd_offset}-{cd_offset + cd_size - 1}")
            if c2 not in (200, 206):
                return None

        manifest_entry: tuple[int, int, int] | None = None
        pos = 0
        cd_len = len(cd_bytes)
        while pos + 46 <= cd_len:
            if cd_bytes[pos:pos + 4] != b"PK\x01\x02":
                break
            method = struct.unpack_from("<H", cd_bytes, pos + 10)[0]
            comp_size = struct.unpack_from("<I", cd_bytes, pos + 20)[0]
            fname_len, extra_len, comment_len = struct.unpack_from("<HHH", cd_bytes, pos + 28)
            local_off = struct.unpack_from("<I", cd_bytes, pos + 42)[0]
            fname = cd_bytes[pos + 46:pos + 46 + fname_len]
            if fname == b"AndroidManifest.xml":
                manifest_entry = (method, comp_size, local_off)
                break
            pos += 46 + fname_len + extra_len + comment_len

        if manifest_entry is None:
            return None
        method, comp_size, local_off = manifest_entry
        if comp_size <= 0 or comp_size > 2 * 1024 * 1024:
            return None

        end_off = local_off + 30 + 256 + comp_size - 1
        if total_len is not None:
            end_off = min(end_off, total_len - 1)
        c3, local_bytes, _ = _http_range_get(target_url, f"bytes={local_off}-{end_off}")
        if c3 not in (200, 206) or len(local_bytes) < 30 or local_bytes[:4] != b"PK\x03\x04":
            return None
        l_fname_len, l_extra_len = struct.unpack_from("<HH", local_bytes, 26)
        data_start = 30 + l_fname_len + l_extra_len
        if data_start + comp_size > len(local_bytes):
            c4, local_bytes, _ = _http_range_get(
                target_url,
                f"bytes={local_off + data_start}-{local_off + data_start + comp_size - 1}",
            )
            if c4 not in (200, 206):
                return None
            comp_data = local_bytes[:comp_size]
        else:
            comp_data = local_bytes[data_start:data_start + comp_size]

        if method == 0:
            axml = comp_data
        elif method == 8:
            axml = zlib.decompress(comp_data, -15)
        else:
            return None
        return parse_axml_package_name(axml)
    except Exception:
        return None


def resolve_apk_url_for_inspection(apk_link: str, github_token: str | None = None) -> str | None:
    parsed = urllib.parse.urlparse(apk_link.strip())
    if (parsed.path or "").lower().endswith(".apk"):
        return apk_link.strip()
    gh = parse_github_repo(apk_link)
    if gh:
        enriched = enrich_curated_from_github(gh[0], gh[1], gh[2], github_token)
        return non_blank(enriched.get("apkLink"))
    cb = parse_codeberg_repo(apk_link)
    if cb:
        enriched = enrich_curated_from_codeberg(cb[0], cb[1])
        return non_blank(enriched.get("apkLink"))
    return None


def enrich_package_name_hints(
    apps: list[dict[str, Any]],
    prev_apps: list[dict[str, Any]] | None = None,
    inspect_online: bool = True,
    github_token: str | None = None,
) -> int:
    """Populates `packageNameHint` from URLs, cached previous index, or remote APK manifests."""
    prev_by_key_and_link: dict[tuple[str, str], str] = {}
    for p in prev_apps or []:
        if not isinstance(p, dict):
            continue
        pkg = non_blank(p.get("packageNameHint"))
        key = non_blank(p.get("appKey"))
        link = non_blank(p.get("apkLink"))
        if pkg and key and link and ANDROID_PACKAGE_RE.match(pkg):
            prev_by_key_and_link[(key, link)] = pkg

    resolved_count = 0
    for app in apps:
        if non_blank(app.get("packageNameHint")):
            resolved_count += 1
            continue
        link = non_blank(app.get("apkLink")) or ""
        if not link:
            continue

        # 1. Deterministic URL extraction (F-Droid / Play Store)
        from_url = extract_known_package_from_url(link)
        if from_url:
            app["packageNameHint"] = from_url
            resolved_count += 1
            continue

        # 2. Reuse verified hint from previous index when apkLink is unchanged
        key = non_blank(app.get("appKey")) or ""
        cached = prev_by_key_and_link.get((key, link))
        if cached:
            app["packageNameHint"] = cached
            resolved_count += 1
            continue

        # 3. Inspect remote APK manifest via HTTP Range request
        if not inspect_online:
            continue
        upstream_dl = non_blank((app.get("upstreamRelease") or {}).get("downloadUrl")) if isinstance(app.get("upstreamRelease"), dict) else None
        target_apk = upstream_dl or resolve_apk_url_for_inspection(link, github_token=github_token)
        if not target_apk:
            continue
        pkg = inspect_remote_apk_package_name(target_apk)
        if pkg:
            app["packageNameHint"] = pkg
            resolved_count += 1

    return resolved_count


# ---- Pre-resolved upstream release metadata (GitHub GraphQL + Codeberg + F-Droid) ----

GRAPHQL_BATCH_SIZE = 35
HEARTBEAT_INTERVAL_SECS = 12 * 3600


def _graphql_assets_to_rest_shape(release_node: dict[str, Any]) -> list[dict[str, Any]]:
    raw_nodes = ((release_node.get("releaseAssets") or {}).get("nodes") or [])
    out: list[dict[str, Any]] = []
    for node in raw_nodes:
        if not isinstance(node, dict):
            continue
        out.append({
            "name": node.get("name") or "",
            "browser_download_url": node.get("downloadUrl") or "",
            "size": node.get("size"),
            "digest": node.get("digest"),
        })
    return out


def pick_upstream_release_from_graphql(repo_node: dict[str, Any] | None) -> dict[str, Any] | None:
    """Selects the latest compatible APK release from a GitHub GraphQL repository node."""
    if not isinstance(repo_node, dict):
        return None

    chosen_rel: dict[str, Any] | None = None
    chosen_asset: dict[str, Any] | None = None

    latest = repo_node.get("latestRelease")
    if isinstance(latest, dict) and not latest.get("isDraft"):
        asset = pick_best_apk_asset(_graphql_assets_to_rest_shape(latest))
        if asset is not None:
            chosen_rel = latest
            chosen_asset = asset

    if chosen_rel is None:
        rel_nodes = ((repo_node.get("releases") or {}).get("nodes") or [])
        prerelease_fallback: tuple[dict[str, Any], dict[str, Any]] | None = None
        for cand in rel_nodes:
            if not isinstance(cand, dict) or cand.get("isDraft"):
                continue
            asset = pick_best_apk_asset(_graphql_assets_to_rest_shape(cand))
            if asset is None:
                continue
            if not cand.get("isPrerelease"):
                chosen_rel = cand
                chosen_asset = asset
                break
            if prerelease_fallback is None:
                prerelease_fallback = (cand, asset)
        if chosen_rel is None and prerelease_fallback is not None:
            chosen_rel, chosen_asset = prerelease_fallback

    if chosen_rel is None or chosen_asset is None:
        return None

    tag = str(chosen_rel.get("tagName") or "").strip()
    version = normalize_tag_version(tag) or tag
    entry: dict[str, Any] = {
        "downloadUrl": str(chosen_asset["browser_download_url"]).strip(),
        "versionName": version,
        "sourceLabel": "GitHub",
        "assetName": str(chosen_asset["name"]).strip(),
    }
    sha = normalize_checksum(chosen_asset.get("digest"))
    if sha:
        entry["sha256"] = sha
    size = opt_int(chosen_asset.get("size"))
    if size and size > 0:
        entry["sizeBytes"] = size
    pub = non_blank(chosen_rel.get("publishedAt")) or non_blank(chosen_rel.get("createdAt"))
    if pub:
        entry["publishedAt"] = pub
    return entry


def build_github_graphql_query(batch: list[tuple[str, str, str]]) -> str:
    """Builds a batched GraphQL query for [(alias, owner, repo), ...]."""
    parts: list[str] = []
    for alias, owner, repo in batch:
        parts.append(
            f"{alias}: repository(owner: {json.dumps(owner)}, name: {json.dumps(repo)}) {{"
            " latestRelease { tagName isDraft isPrerelease publishedAt createdAt"
            " releaseAssets(first: 20) { nodes { name downloadUrl size digest } } }"
            " releases(first: 5, orderBy: { field: CREATED_AT, direction: DESC }) {"
            " nodes { tagName isDraft isPrerelease publishedAt createdAt"
            " releaseAssets(first: 20) { nodes { name downloadUrl size digest } } } }"
            " }"
        )
    return "query {\n  " + "\n  ".join(parts) + "\n}"


def fetch_github_releases_graphql(
    repos: list[tuple[str, str]],
    github_token: str,
    batch_size: int = GRAPHQL_BATCH_SIZE,
) -> dict[str, tuple[bool, dict[str, Any] | None]]:
    """
    Batch-queries GitHub GraphQL for latest releases across `repos`.
    Returns `{ 'owner/repo': (ok, release_or_none) }` where `ok=False` indicates
    a transient batch error (caller should preserve cached release).
    """
    unique: dict[str, tuple[str, str]] = {}
    for owner, repo in repos:
        slug = f"{owner.lower()}/{repo.lower()}"
        if slug not in unique:
            unique[slug] = (owner, repo)

    results: dict[str, tuple[bool, dict[str, Any] | None]] = {}
    items = list(unique.items())
    headers = {"Authorization": f"Bearer {github_token.strip()}"}

    for start in range(0, len(items), max(1, batch_size)):
        chunk = items[start:start + max(1, batch_size)]
        batch_spec = [(f"r{i}", owner, repo) for i, (_, (owner, repo)) in enumerate(chunk)]
        query = build_github_graphql_query(batch_spec)
        try:
            resp = http_post_json("https://api.github.com/graphql", {"query": query}, headers=headers, retries=2)
        except Exception as e:
            print(f"WARNING: GitHub GraphQL batch {start}..{start + len(chunk)} failed: {e}", file=sys.stderr)
            for slug, _ in chunk:
                results[slug] = (False, None)
            continue

        data = resp.get("data") if isinstance(resp, dict) else None
        if not isinstance(data, dict):
            print(f"WARNING: GitHub GraphQL batch {start} returned no data object.", file=sys.stderr)
            for slug, _ in chunk:
                results[slug] = (False, None)
            continue

        # Distinguish per-repo NOT_FOUND from transient errors if present.
        transient_aliases: set[str] = set()
        for err in (resp.get("errors") or []):
            if not isinstance(err, dict):
                continue
            err_type = str(err.get("type") or "").upper()
            path = err.get("path") or []
            if path and isinstance(path[0], str) and err_type not in ("NOT_FOUND", "FORBIDDEN"):
                transient_aliases.add(path[0])

        for i, (slug, _) in enumerate(chunk):
            alias = f"r{i}"
            if alias in transient_aliases:
                results[slug] = (False, None)
                continue
            repo_node = data.get(alias)
            results[slug] = (True, pick_upstream_release_from_graphql(repo_node))

    return results


def fetch_codeberg_upstream_release(owner: str, repo: str) -> tuple[bool, dict[str, Any] | None]:
    saw_success = False
    for u in (
        f"https://codeberg.org/api/v1/repos/{owner}/{repo}/releases/latest",
        f"https://codeberg.org/api/v1/repos/{owner}/{repo}/releases?limit=5",
    ):
        try:
            data = http_get_json(u, retries=2)
            saw_success = True
            candidates = [data] if isinstance(data, dict) else (data if isinstance(data, list) else [])
            prerelease_fallback: tuple[dict[str, Any], dict[str, Any]] | None = None
            for cand in candidates:
                if not isinstance(cand, dict) or cand.get("draft"):
                    continue
                asset = pick_best_apk_asset(cand.get("assets") or [])
                if not asset:
                    continue
                if not cand.get("prerelease"):
                    return True, _build_rest_upstream_release(cand, asset, "Codeberg")
                if prerelease_fallback is None:
                    prerelease_fallback = (cand, asset)
            if prerelease_fallback is not None:
                return True, _build_rest_upstream_release(prerelease_fallback[0], prerelease_fallback[1], "Codeberg")
        except urllib.error.HTTPError as e:
            if e.code == 404:
                saw_success = True
                continue
            continue
        except Exception:
            continue
    return saw_success, None


def _build_rest_upstream_release(
    release: dict[str, Any],
    asset: dict[str, Any],
    source_label: str,
) -> dict[str, Any]:
    tag = str(release.get("tag_name") or "").strip()
    version = normalize_tag_version(tag) or tag
    entry: dict[str, Any] = {
        "downloadUrl": str(asset["browser_download_url"]).strip(),
        "versionName": version,
        "sourceLabel": source_label,
        "assetName": str(asset["name"]).strip(),
    }
    sha = normalize_checksum(asset.get("digest"))
    if sha:
        entry["sha256"] = sha
    size = opt_int(asset.get("size"))
    if size and size > 0:
        entry["sizeBytes"] = size
    pub = non_blank(release.get("published_at")) or non_blank(release.get("created_at"))
    if pub:
        entry["publishedAt"] = pub
    return entry


def fetch_fdroid_upstream_release(package_id: str) -> tuple[bool, dict[str, Any] | None]:
    try:
        data = http_get_json(f"https://f-droid.org/api/v1/packages/{package_id}", retries=2)
    except urllib.error.HTTPError as e:
        return (e.code == 404), None
    except Exception:
        return False, None

    if not isinstance(data, dict):
        return True, None
    suggested = opt_int(data.get("suggestedVersionCode"))
    if not suggested or suggested <= 0:
        return True, None
    version_name = str(suggested)
    for p in data.get("packages") or []:
        if isinstance(p, dict) and opt_int(p.get("versionCode")) == suggested:
            vn = non_blank(p.get("versionName"))
            if vn:
                version_name = vn
            break
    asset_name = f"{package_id}_{suggested}.apk"
    return True, {
        "downloadUrl": f"https://f-droid.org/repo/{asset_name}",
        "versionName": version_name,
        "versionCode": suggested,
        "sourceLabel": "F-Droid",
        "packageNameHint": package_id,
        "assetName": asset_name,
    }


def enrich_upstream_releases(
    apps: list[dict[str, Any]],
    prev_apps: list[dict[str, Any]] | None = None,
    resolve_online: bool = True,
    github_token: str | None = None,
    graphql_fetcher: Any = None,
    codeberg_fetcher: Any = None,
    fdroid_fetcher: Any = None,
) -> tuple[int, bool]:
    """
    Populates factual `upstreamRelease` metadata for GitHub, Codeberg, and F-Droid apps.
    Uses batched GitHub GraphQL (requires `github_token` or `graphql_fetcher`).
    Returns `(resolved_count, synced_live)`.
    """
    prev_by_key: dict[str, tuple[tuple[str, str, str | None] | None, dict[str, Any]]] = {}
    for p in prev_apps or []:
        if not isinstance(p, dict):
            continue
        key = non_blank(p.get("appKey"))
        rel = p.get("upstreamRelease")
        if key and isinstance(rel, dict) and non_blank(rel.get("downloadUrl")):
            prev_src = extract_upstream_source(non_blank(p.get("apkLink")) or "")
            prev_by_key[key] = (prev_src, dict(rel))

    def _cached_for(app: dict[str, Any], src: tuple[str, str, str | None] | None) -> dict[str, Any] | None:
        key = non_blank(app.get("appKey")) or ""
        prev = prev_by_key.get(key)
        if prev is None:
            return None
        prev_src, prev_rel = prev
        if prev_src == src:
            return prev_rel
        return None

    app_sources: list[tuple[dict[str, Any], tuple[str, str, str | None] | None]] = []
    gh_repos: list[tuple[str, str]] = []
    cb_repos: list[tuple[str, str]] = []
    fd_pkgs: list[str] = []

    for app in apps:
        src = extract_upstream_source(non_blank(app.get("apkLink")) or "")
        app_sources.append((app, src))
        if src is None:
            continue
        kind, a, b = src
        if kind == "github" and b:
            gh_repos.append((a, b))
        elif kind == "codeberg" and b:
            cb_repos.append((a, b))
        elif kind == "fdroid":
            fd_pkgs.append(a)

    gh_results: dict[str, tuple[bool, dict[str, Any] | None]] = {}
    cb_results: dict[str, tuple[bool, dict[str, Any] | None]] = {}
    fd_results: dict[str, tuple[bool, dict[str, Any] | None]] = {}
    synced_live = False

    if resolve_online:
        if gh_repos:
            if graphql_fetcher is not None:
                gh_results = graphql_fetcher(gh_repos)
                synced_live = True
            elif github_token:
                gh_results = fetch_github_releases_graphql(gh_repos, github_token)
                synced_live = True
            else:
                print(
                    "INFO: GITHUB_TOKEN not set; skipping batched GitHub GraphQL upstream enrichment.",
                    file=sys.stderr,
                )

        cb_fn = codeberg_fetcher or fetch_codeberg_upstream_release
        for owner, repo in dict.fromkeys((o.lower(), r.lower()) for o, r in cb_repos):
            cb_results[f"{owner}/{repo}"] = cb_fn(owner, repo)
            synced_live = True

        fd_fn = fdroid_fetcher or fetch_fdroid_upstream_release
        for pkg in dict.fromkeys(fd_pkgs):
            fd_results[pkg] = fd_fn(pkg)
            synced_live = True

    resolved_count = 0
    for app, src in app_sources:
        app.pop("upstreamRelease", None)
        if src is None:
            continue
        kind, a, b = src
        cached = _cached_for(app, src)
        final_rel: dict[str, Any] | None = None

        if kind == "github" and b:
            slug = f"{a.lower()}/{b.lower()}"
            if slug in gh_results:
                ok, rel = gh_results[slug]
                final_rel = rel if ok else cached
            else:
                final_rel = cached
        elif kind == "codeberg" and b:
            slug = f"{a.lower()}/{b.lower()}"
            if slug in cb_results:
                ok, rel = cb_results[slug]
                final_rel = rel if ok else cached
            else:
                final_rel = cached
        elif kind == "fdroid":
            if a in fd_results:
                ok, rel = fd_results[a]
                final_rel = rel if ok else cached
            else:
                final_rel = cached

        if final_rel:
            app["upstreamRelease"] = final_rel
            resolved_count += 1

    return resolved_count, synced_live


def parse_iso_timestamp(value: str | None) -> dt.datetime | None:
    if not value:
        return None
    try:
        s = value.strip()
        if s.endswith("Z"):
            s = s[:-1] + "+00:00"
        return dt.datetime.fromisoformat(s)
    except Exception:
        return None


def enrich_curated_from_github(
    owner: str,
    repo: str,
    tag_hint: str | None,
    github_token: str | None,
) -> dict[str, Any]:
    headers = {"Accept": "application/vnd.github+json"}
    if github_token:
        headers["Authorization"] = f"Bearer {github_token.strip()}"

    release: dict[str, Any] | None = None
    urls = [f"https://api.github.com/repos/{owner}/{repo}/releases/latest"]
    if tag_hint:
        urls.append(f"https://api.github.com/repos/{owner}/{repo}/releases/tags/{tag_hint}")

    for u in urls:
        try:
            cand = http_get_json(u, headers=headers, retries=2)
            if isinstance(cand, dict) and not cand.get("draft") and pick_best_apk_asset(cand.get("assets") or []):
                release = cand
                break
        except Exception:
            continue

    if release is None:
        try:
            rels = http_get_json(f"https://api.github.com/repos/{owner}/{repo}/releases?per_page=5", headers=headers, retries=2)
            if isinstance(rels, list):
                prerelease_fallback = None
                for cand in rels:
                    if not isinstance(cand, dict) or cand.get("draft"):
                        continue
                    if not pick_best_apk_asset(cand.get("assets") or []):
                        continue
                    if not cand.get("prerelease"):
                        release = cand
                        break
                    if prerelease_fallback is None:
                        prerelease_fallback = cand
                if release is None:
                    release = prerelease_fallback
        except Exception:
            pass

    enriched: dict[str, Any] = {"homepageUrl": f"https://github.com/{owner}/{repo}"}
    if release is not None:
        asset = pick_best_apk_asset(release.get("assets") or [])
        if asset is not None:
            enriched["apkLink"] = str(asset["browser_download_url"]).strip()
            enriched["apkVersion"] = normalize_tag_version(str(release.get("tag_name") or ""))
            enriched["apkChecksum"] = normalize_checksum(asset.get("digest"))
            published = non_blank(release.get("published_at")) or non_blank(release.get("created_at"))
            if published:
                enriched["versionUpdatedAt"] = published
                enriched["updatedAt"] = published
    try:
        repo_meta = http_get_json(f"https://api.github.com/repos/{owner}/{repo}", headers=headers, retries=1)
        if isinstance(repo_meta, dict):
            desc = non_blank(repo_meta.get("description"))
            if desc:
                enriched["repoDescription"] = desc
            created = non_blank(repo_meta.get("created_at"))
            if created:
                enriched["createdAt"] = created
    except Exception:
        pass
    return enriched


def enrich_curated_from_codeberg(owner: str, repo: str) -> dict[str, Any]:
    enriched: dict[str, Any] = {"homepageUrl": f"https://codeberg.org/{owner}/{repo}"}
    for u in (
        f"https://codeberg.org/api/v1/repos/{owner}/{repo}/releases/latest",
        f"https://codeberg.org/api/v1/repos/{owner}/{repo}/releases?limit=5",
    ):
        try:
            data = http_get_json(u, retries=2)
            candidates = [data] if isinstance(data, dict) else (data if isinstance(data, list) else [])
            for cand in candidates:
                if not isinstance(cand, dict) or cand.get("draft"):
                    continue
                asset = pick_best_apk_asset(cand.get("assets") or [])
                if asset:
                    enriched["apkLink"] = str(asset["browser_download_url"]).strip()
                    enriched["apkVersion"] = normalize_tag_version(str(cand.get("tag_name") or ""))
                    enriched["apkChecksum"] = normalize_checksum(asset.get("digest"))
                    pub = non_blank(cand.get("published_at")) or non_blank(cand.get("created_at"))
                    if pub:
                        enriched["versionUpdatedAt"] = pub
                        enriched["updatedAt"] = pub
                    return enriched
        except Exception:
            continue
    return enriched


def enrich_curated_from_fdroid(package_id: str) -> dict[str, Any]:
    enriched: dict[str, Any] = {
        "packageNameHint": package_id,
        "homepageUrl": f"https://f-droid.org/packages/{package_id}/",
    }
    try:
        data = http_get_json(f"https://f-droid.org/api/v1/packages/{package_id}", retries=2)
        suggested = opt_int(data.get("suggestedVersionCode"))
        if suggested and suggested > 0:
            version_name = str(suggested)
            for p in data.get("packages") or []:
                if isinstance(p, dict) and opt_int(p.get("versionCode")) == suggested:
                    vn = non_blank(p.get("versionName"))
                    if vn:
                        version_name = vn
                    break
            enriched["apkVersion"] = version_name
            enriched["apkLink"] = f"https://f-droid.org/repo/{package_id}_{suggested}.apk"
    except Exception:
        pass
    return enriched


# ---- Merging logic ----


def build_curated_entry(
    raw: dict[str, Any],
    now_iso: str,
    resolve_online: bool = True,
    github_token: str | None = None,
) -> tuple[dict[str, Any], int | None]:
    raw_id = non_blank(raw.get("id"))
    name = non_blank(raw.get("name"))
    apk_link = non_blank(raw.get("apk_link") or raw.get("apkLink"))
    if not raw_id or not name or not apk_link:
        raise ValueError(f"Curated app entry missing required fields (id, name, apk_link): {raw!r}")

    slug = re.sub(r"[^a-z0-9._-]+", "-", raw_id.lower()).strip("-")
    if not slug:
        raise ValueError(f"Invalid curated app id: {raw_id!r}")

    category = (non_blank(raw.get("category")) or "other").lower()
    resolve_release = bool(raw.get("resolve_release", True))
    enriched: dict[str, Any] = {}

    default_username = ""
    gh = parse_github_repo(apk_link)
    cb = parse_codeberg_repo(apk_link)
    fd = parse_fdroid_package(apk_link)

    if gh:
        default_username = gh[0]
        if resolve_online and resolve_release:
            enriched = enrich_curated_from_github(gh[0], gh[1], gh[2], github_token)
        else:
            enriched = {"homepageUrl": f"https://github.com/{gh[0]}/{gh[1]}"}
    elif cb:
        default_username = cb[0]
        if resolve_online and resolve_release:
            enriched = enrich_curated_from_codeberg(cb[0], cb[1])
        else:
            enriched = {"homepageUrl": f"https://codeberg.org/{cb[0]}/{cb[1]}"}
    elif fd:
        if resolve_online and resolve_release:
            enriched = enrich_curated_from_fdroid(fd)
        else:
            enriched = {
                "packageNameHint": fd,
                "homepageUrl": f"https://f-droid.org/packages/{fd}/",
            }

    final_apk_link = enriched.get("apkLink") or apk_link
    explicit_version = non_blank(raw.get("apk_version") or raw.get("apkVersion"))
    explicit_checksum = normalize_checksum(raw.get("apk_checksum") or raw.get("apkChecksum"))
    explicit_desc = non_blank(raw.get("description") or raw.get("app_description"))
    explicit_username = non_blank(raw.get("username"))
    explicit_homepage = non_blank(raw.get("homepage_url") or raw.get("homepageUrl"))
    explicit_pkg = non_blank(raw.get("package_name") or raw.get("packageNameHint"))
    shots = [
        str(u).strip()
        for u in (raw.get("screenshot_urls") or raw.get("screenshotUrls") or [])
        if str(u).strip()
    ]
    replaces_topic_id = opt_int(raw.get("replaces_topic_id") or raw.get("replacesTopicId"))

    created_at = non_blank(raw.get("created_at") or raw.get("createdAt")) or enriched.get("createdAt") or now_iso
    updated_at = non_blank(raw.get("updated_at") or raw.get("updatedAt")) or enriched.get("updatedAt") or created_at
    version_updated_at = non_blank(raw.get("version_updated_at") or raw.get("versionUpdatedAt")) or enriched.get("versionUpdatedAt")

    entry = {
        "appKey": f"curated:{slug}",
        "sourceOrigin": "curated",
        "topicId": None,
        "reviewId": None,
        "slug": slug,
        "name": name,
        "category": category,
        "apkLink": final_apk_link,
        "apkVersion": explicit_version or enriched.get("apkVersion") or "",
        "apkChecksum": explicit_checksum or enriched.get("apkChecksum"),
        "description": explicit_desc or enriched.get("repoDescription") or "",
        "knownIssues": non_blank(raw.get("known_issues") or raw.get("knownIssues")) or "",
        "screenshotUrls": shots,
        "iconUrl": non_blank(raw.get("icon_url") or raw.get("iconUrl")),
        "inkappsUrl": non_blank(raw.get("inkapps_url") or raw.get("inkappsUrl")),
        "homepageUrl": explicit_homepage or enriched.get("homepageUrl"),
        "packageNameHint": explicit_pkg or enriched.get("packageNameHint"),
        "username": explicit_username or default_username,
        "authorRating": opt_int(raw.get("author_rating") or raw.get("authorRating")),
        "communityAverage": opt_float(raw.get("community_average") or raw.get("communityAverage")),
        "communityPlainAverage": opt_float(raw.get("community_plain_average") or raw.get("communityPlainAverage")),
        "communityCount": opt_int(raw.get("community_count") or raw.get("communityCount")) or 0,
        "authorIsDeveloper": bool(raw.get("author_is_developer", raw.get("authorIsDeveloper", True))),
        "mmdDedicated": bool(raw.get("mmd_dedicated", raw.get("mmdDedicated", False))),
        "views": opt_int(raw.get("views")) or 0,
        "postsCount": opt_int(raw.get("posts_count") or raw.get("postsCount")) or 0,
        "likeCount": opt_int(raw.get("like_count") or raw.get("likeCount")) or 0,
        "createdAt": created_at,
        "updatedAt": updated_at,
        "versionUpdatedAt": version_updated_at,
        "lastAccessDate": now_iso if enriched.get("apkLink") else non_blank(raw.get("last_access_date")),
        "isCurated": True,
        "liveForumText": False,
    }
    return entry, replaces_topic_id


def apply_override(app: dict[str, Any], patch: dict[str, Any]) -> dict[str, Any]:
    out = dict(app)
    for k, v in patch.items():
        camel = SNAKE_TO_CAMEL.get(k, k)
        if camel not in ALLOWED_OVERRIDE_FIELDS:
            continue
        if camel == "apkChecksum":
            out[camel] = normalize_checksum(v)
        elif camel == "category" and v:
            out[camel] = str(v).strip().lower()
        elif camel == "screenshotUrls" and isinstance(v, list):
            out[camel] = [str(u).strip() for u in v if str(u).strip()]
        else:
            out[camel] = v
    return out


def merge_catalog(
    forum_apps: list[dict[str, Any]],
    extra_config: dict[str, Any],
    now_iso: str,
    resolve_online: bool = True,
    github_token: str | None = None,
) -> tuple[list[dict[str, Any]], int, int]:
    excluded: set[int] = {
        tid for tid in (opt_int(x) for x in (extra_config.get("exclude_topic_ids") or []))
        if tid is not None
    }
    raw_overrides = extra_config.get("overrides") or {}
    overrides_by_tid: dict[int, dict[str, Any]] = {}
    if isinstance(raw_overrides, dict):
        for k, v in raw_overrides.items():
            tid = opt_int(k)
            if tid is not None and isinstance(v, dict):
                overrides_by_tid[tid] = v

    curated_entries: list[dict[str, Any]] = []
    seen_curated_keys: set[str] = set()
    replaced_tids: set[int] = set()

    for raw in extra_config.get("apps") or []:
        entry, replaces_tid = build_curated_entry(
            raw,
            now_iso=now_iso,
            resolve_online=resolve_online,
            github_token=github_token,
        )
        if entry["appKey"] in seen_curated_keys:
            raise ValueError(f"Duplicate curated app id: {entry['appKey']}")
        seen_curated_keys.add(entry["appKey"])
        curated_entries.append(entry)
        if replaces_tid is not None:
            replaced_tids.add(replaces_tid)

    merged_forum: list[dict[str, Any]] = []
    for app in forum_apps:
        tid = opt_int(app.get("topicId"))
        if tid is not None and (tid in excluded or tid in replaced_tids):
            continue
        item = dict(app)
        item["sourceOrigin"] = "forum"
        item["isCurated"] = False
        item["description"] = LEGACY_DESCRIPTION_NOTICE
        item["knownIssues"] = ""
        item["liveForumText"] = True
        if tid is not None and tid in overrides_by_tid:
            patch = overrides_by_tid[tid]
            item = apply_override(item, patch)
            if "description" in patch or "app_description" in patch:
                item["liveForumText"] = False
        merged_forum.append(item)

    merged_forum.sort(key=lambda a: (a.get("topicId") or 0, a.get("appKey") or ""))
    curated_entries.sort(key=lambda a: a["appKey"])
    combined = merged_forum + curated_entries
    return combined, len(merged_forum), len(curated_entries)


def load_previous_forum_apps(prev_path: Path | None) -> tuple[list[dict[str, Any]], str | None]:
    if not prev_path or not prev_path.exists():
        return [], None
    try:
        data = json.loads(prev_path.read_text(encoding="utf-8"))
        apps = [
            a for a in (data.get("apps") or [])
            if isinstance(a, dict) and not a.get("isCurated", False) and a.get("sourceOrigin", "forum") == "forum"
        ]
        prev_synced_at = non_blank(data.get("forum_synced_at")) or non_blank(data.get("generated_at"))
        return apps, prev_synced_at
    except Exception:
        return [], None


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build InkWell catalog index from Mudita Forum + extra-apps.json")
    parser.add_argument("--extra", type=Path, default=Path("catalog/extra-apps.json"), help="Path to extra-apps.json")
    parser.add_argument("--previous", type=Path, default=None, help="Previous index.json for fallback resilience")
    parser.add_argument("--out", type=Path, required=True, help="Output directory for index.json and summary.json")
    parser.add_argument("--skip-forum", action="store_true", help="Skip live forum fetch and reuse --previous forum apps")
    parser.add_argument("--check-new-forum", action="store_true", help="With --skip-forum, do a 1-request page-0 check for brand-new forum apps")
    parser.add_argument("--offline-curated", action="store_true", help="Do not resolve curated GitHub/F-Droid URLs online")
    parser.add_argument("--no-inspect-apks", action="store_true", help="Skip inspecting remote APK manifests for packageNameHint")
    parser.add_argument("--no-upstream-releases", action="store_true", help="Skip pre-resolving upstream GitHub/Codeberg/F-Droid releases")
    args = parser.parse_args(argv)

    now_iso = utc_now_iso()
    github_token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or None

    if args.extra.exists():
        extra_config = json.loads(args.extra.read_text(encoding="utf-8"))
    else:
        extra_config = {"schema_version": 1, "apps": [], "overrides": {}, "exclude_topic_ids": []}

    prev_forum_apps, prev_synced_at = load_previous_forum_apps(args.previous)

    forum_apps: list[dict[str, Any]] = []
    forum_sync_status = "ok"
    forum_sync_error: str | None = None
    forum_synced_at = now_iso

    if args.skip_forum:
        forum_apps = list(prev_forum_apps)
        forum_sync_status = "skipped_reused_previous"
        forum_synced_at = prev_synced_at or now_iso
        if args.check_new_forum and not args.offline_curated:
            known_tids: set[int] = {
                tid for tid in (opt_int(a.get("topicId")) for a in prev_forum_apps)
                if tid is not None
            }
            for raw_ex in extra_config.get("exclude_topic_ids") or []:
                tid = opt_int(raw_ex)
                if tid is not None:
                    known_tids.add(tid)
            for raw_cur in extra_config.get("apps") or []:
                if isinstance(raw_cur, dict):
                    tid = opt_int(raw_cur.get("replaces_topic_id") or raw_cur.get("replacesTopicId"))
                    if tid is not None:
                        known_tids.add(tid)
            try:
                new_forum = fetch_new_forum_apps(known_tids)
                if new_forum:
                    forum_apps.extend(new_forum)
                    forum_sync_status = "incremental_new_apps"
                    forum_synced_at = now_iso
                    print(
                        f"Discovered {len(new_forum)} new forum app(s): "
                        + ", ".join(f"{a['name']} ({a['topicId']})" for a in new_forum)
                    )
            except Exception as e:
                print(f"WARNING: Incremental new-app forum check failed ({e}); keeping cached forum apps.", file=sys.stderr)
    else:
        try:
            forum_apps = fetch_forum_catalog()
            if not forum_apps:
                raise RuntimeError("Mudita Forum returned 0 live apps")
        except Exception as e:
            forum_sync_error = str(e)
            if prev_forum_apps:
                print(f"WARNING: Forum sync failed ({e}); keeping {len(prev_forum_apps)} cached forum apps.", file=sys.stderr)
                forum_apps = prev_forum_apps
                forum_sync_status = "fallback_cached"
                forum_synced_at = prev_synced_at or now_iso
            elif extra_config.get("apps"):
                print(f"WARNING: Forum sync failed ({e}); building curated-only index.", file=sys.stderr)
                forum_apps = []
                forum_sync_status = "curated_only_fallback"
            else:
                print(f"ERROR: Forum sync failed ({e}) and no fallback/curated apps exist.", file=sys.stderr)
                return 1

    prev_root: dict[str, Any] = {}
    prev_all_apps: list[dict[str, Any]] = []
    prev_upstream_synced_at: str | None = None
    if args.previous and args.previous.exists():
        try:
            prev_root = json.loads(args.previous.read_text(encoding="utf-8"))
            prev_all_apps = prev_root.get("apps") or []
            prev_upstream_synced_at = non_blank(prev_root.get("upstream_synced_at"))
        except Exception:
            prev_root = {}
            prev_all_apps = []

    combined, forum_count, curated_count = merge_catalog(
        forum_apps=forum_apps,
        extra_config=extra_config,
        now_iso=now_iso,
        resolve_online=not args.offline_curated,
        github_token=github_token,
    )

    upstream_count, upstream_synced_live = enrich_upstream_releases(
        combined,
        prev_apps=prev_all_apps,
        resolve_online=not args.offline_curated and not args.no_upstream_releases,
        github_token=github_token,
    )
    upstream_synced_at = now_iso if upstream_synced_live else prev_upstream_synced_at

    pkg_hint_count = enrich_package_name_hints(
        combined,
        prev_apps=prev_all_apps,
        inspect_online=not args.offline_curated and not args.no_inspect_apks,
        github_token=github_token,
    )

    # Check if apps content actually changed compared to --previous so Actions can skip no-op commits.
    # Also emit a heartbeat commit every 12h when live upstream sync succeeded so clients know the
    # pre-resolved catalog is still actively maintained even during quiet stretches with no releases.
    apps_changed = True
    heartbeat_due = False
    if prev_root:
        if prev_root.get("apps") == combined:
            apps_changed = False
            if upstream_synced_live:
                prev_dt = parse_iso_timestamp(prev_upstream_synced_at or non_blank(prev_root.get("generated_at")))
                now_dt = parse_iso_timestamp(now_iso)
                if prev_dt is None or (now_dt is not None and (now_dt - prev_dt).total_seconds() >= HEARTBEAT_INTERVAL_SECS):
                    heartbeat_due = True

    index_doc: dict[str, Any] = {
        "schema_version": 1,
        "generated_at": now_iso,
        "forum_synced_at": forum_synced_at,
        "forum_sync_status": forum_sync_status,
        "source": "kongeskog/inkwell",
        "license_note": (
            "Factual directory index of public Mudita Forum Community Apps links and metadata. "
            "Forum descriptions, known issues, reviews, icons, screenshots, and APKs are not "
            "re-hosted here; community listings on forum.mudita.com belong to their respective "
            "authors (CC BY-NC-SA 3.0)."
        ),
        "stats": {
            "total_apps": len(combined),
            "forum_apps": forum_count,
            "curated_apps": curated_count,
            "upstream_releases": upstream_count,
        },
        "apps": combined,
    }
    if upstream_synced_at:
        index_doc["upstream_synced_at"] = upstream_synced_at
    if forum_sync_error:
        index_doc["forum_sync_error"] = forum_sync_error

    should_publish = apps_changed or heartbeat_due
    summary_doc: dict[str, Any] = {
        "schema_version": 1,
        "generated_at": now_iso,
        "forum_synced_at": forum_synced_at,
        "forum_sync_status": forum_sync_status,
        "apps_changed": apps_changed,
        "heartbeat_due": heartbeat_due,
        "should_publish": should_publish,
        "stats": index_doc["stats"],
    }
    if upstream_synced_at:
        summary_doc["upstream_synced_at"] = upstream_synced_at
    if forum_sync_error:
        summary_doc["forum_sync_error"] = forum_sync_error

    args.out.mkdir(parents=True, exist_ok=True)
    (args.out / "index.json").write_text(
        json.dumps(index_doc, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    (args.out / "summary.json").write_text(
        json.dumps(summary_doc, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )

    print(
        f"Synced catalog: {len(combined)} total ({forum_count} forum, {curated_count} curated, "
        f"{upstream_count} upstreamReleases, {pkg_hint_count} with packageNameHint), "
        f"status={forum_sync_status}, changed={apps_changed}, heartbeat={heartbeat_due}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
