# InkWell Catalog Index

InkWell maintains its own open catalog mirror on the **`catalog`** branch of this repository:

```
https://raw.githubusercontent.com/kongeskog/inkwell/catalog/index.json
```

A daily GitHub Action (`.github/workflows/sync-catalog.yml`) builds a **factual directory index** from the Mudita Forum Community Apps section (`forum.mudita.com/c/sideloaded-apps-ranking`) and merges it with [`extra-apps.json`](./extra-apps.json) so apps can be added, fixed, or preserved independently of Mudita Forum moderation or acceptance. A companion workflow (`.github/workflows/sync-releases.yml`) runs every 15 minutes (`7,22,37,52 * * * *`) using batched GitHub GraphQL (plus Codeberg and F-Droid lookups) to pre-resolve factual `upstreamRelease` metadata (version, APK URL, SHA-256 digest, size), and performs a lightweight 1-request page-0 check on `forum.mudita.com` to pick up brand-new forum apps within ~15 minutes without re-crawling the full forum, so on-device update checks for catalog apps consume zero `api.github.com` quota.

To avoid re-hosting third-party creative content on GitHub, forum-sourced entries in `index.json` omit forum `description` and `knownIssues` text (as well as reviews, icons, screenshots, and APK binaries) and set `"liveForumText": true` with a short InkWell-authored update prompt in `description` for older `<= v1.1.2` clients. InkWell `v1.2.0+` ignores that placeholder and loads forum descriptions, known issues, and reviews directly on-device from `forum.mudita.com/t/<topicId>.json` with author and source-topic attribution (**CC BY-NC-SA 3.0** per the Mudita Forum Terms of Service). InkWell's own source code is licensed under MIT.

Editing [`extra-apps.json`](./extra-apps.json) on `main` (including directly in the GitHub web editor) automatically triggers the workflow and republishes `index.json` on the `catalog` branch within ~30 seconds — without adding automated daily commits to `main`.

## Adding an App

Add an object to `"apps"` in [`catalog/extra-apps.json`](./extra-apps.json).

Only `id`, `name`, `category`, and `apk_link` are required. For GitHub release URLs (`https://github.com/owner/repo` or `/releases`), the sync script automatically queries GitHub Releases to resolve the latest `arm64-v8a` / universal APK URL, version tag, SHA-256 digest (when published by GitHub), and release timestamp.

```json
{
  "schema_version": 1,
  "apps": [
    {
      "id": "my-eink-app",
      "name": "My E Ink App",
      "category": "utilities",
      "apk_link": "https://github.com/owner/my-eink-app/releases",
      "username": "owner",
      "description": "Short description shown on the App Detail screen.",
      "known_issues": "",
      "mmd_dedicated": true,
      "author_is_developer": true,
      "package_name": "com.example.myeinkapp",
      "icon_url": "https://raw.githubusercontent.com/owner/my-eink-app/main/docs/icon.png",
      "screenshot_urls": []
    }
  ],
  "overrides": {},
  "exclude_topic_ids": []
}
```

### Supported Fields for `apps[]`

| Field | Required | Notes |
|---|---|---|
| `id` | Yes | Unique lowercase slug (e.g., `"my-app"`). Becomes `appKey = "curated:<id>"`. |
| `name` | Yes | Display name in InkWell. |
| `category` | Yes | One of `utilities`, `communication`, `productivity`, `music`, `navigation`, `health`, `news`, `weather`, `education`, `entertainment`, `finance`, `tools`, `other`. |
| `apk_link` | Yes | Direct `.apk` URL, GitHub repo/releases URL, Codeberg releases URL, F-Droid package URL, or external URL. |
| `username` | No | Author handle (defaults to GitHub/Codeberg owner when omitted). |
| `description` | No | App description (falls back to GitHub repo description if omitted). |
| `known_issues` | No | Optional known issues text shown in a bordered card. |
| `apk_version` | No | Explicit version string (auto-filled from GitHub/F-Droid/Codeberg release if omitted). |
| `apk_checksum` | No | 64-char lowercase SHA-256 hex digest (auto-filled from GitHub asset digest when available). |
| `package_name` | No | Android package ID (e.g. `com.kongeskog.ferry`) for instant installed-app matching. |
| `icon_url` | No | Public HTTPS icon image URL. |
| `screenshot_urls` | No | Array of public HTTPS screenshot URLs. |
| `homepage_url` | No | Optional project homepage / repository URL. |
| `mmd_dedicated` | No | Boolean (`false` by default). Enables the `MMD` badge and filter. |
| `author_is_developer` | No | Boolean (`true` by default for curated entries). |
| `resolve_release` | No | Boolean (`true` by default). Set `false` to keep a GitHub/Codeberg/F-Droid link unresolved so the device resolves it at install time. |
| `replaces_topic_id` | No | Optional integer Mudita Forum `topic_id` to replace with this curated entry. |

### Overriding or Excluding Forum Listings

- **`overrides`**: map a forum `topic_id` (as a string, e.g. `"16449"`) to any fields you want to patch (such as fixing a dead `apk_link`, updating `apk_version`, or toggling `mmd_dedicated`).
- **`exclude_topic_ids`**: array of integer `topic_id` values to omit from the mirrored index.

## Running the Sync Locally

```bash
python3 tools/sync_catalog.py --extra catalog/extra-apps.json --out /tmp/inkwell-catalog
```

Set `GITHUB_TOKEN` in your environment to avoid unauthenticated GitHub API limits when enriching curated GitHub repos.
