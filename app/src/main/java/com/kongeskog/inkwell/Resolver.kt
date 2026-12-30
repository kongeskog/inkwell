package com.kongeskog.inkwell

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Persistent ETag cache abstraction so Resolver can run on JVM tests and Android Store alike. */
interface EtagStore {
    data class Entry(val etag: String?, val body: String, val fetchedAt: Long)

    fun get(url: String): Entry?
    fun put(url: String, etag: String?, body: String, fetchedAt: Long = System.currentTimeMillis())
}

/**
 * Classifies forum / user app links and resolves GitHub Releases, F-Droid, and Codeberg
 * URLs to concrete `arm64-v8a` / universal APK downloads.
 */
object Resolver {

    data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long? = null,
        val sha256: String? = null,
    )

    data class ParsedCustomSource(
        val sourceType: CustomSourceType,
        val owner: String = "",
        val repo: String = "",
        val fdroidPackageId: String? = null,
    ) {
        fun toCustomRepo(addedAt: Long = System.currentTimeMillis(), displayName: String? = null): CustomRepo =
            when (sourceType) {
                CustomSourceType.FDROID -> {
                    val pkg = fdroidPackageId.orEmpty()
                    CustomRepo(
                        owner = "f-droid",
                        repo = pkg,
                        addedAt = addedAt,
                        sourceType = CustomSourceType.FDROID,
                        fdroidPackageId = pkg,
                        displayName = displayName,
                    )
                }
                CustomSourceType.GITHUB, CustomSourceType.CODEBERG -> CustomRepo(
                    owner = owner,
                    repo = repo,
                    addedAt = addedAt,
                    sourceType = sourceType,
                    fdroidPackageId = null,
                    displayName = displayName,
                )
            }
    }

    data class GitHubRepoSearchResult(
        val owner: String,
        val repo: String,
        val description: String,
        val stars: Int,
    ) {
        val slug: String get() = "$owner/$repo"
    }

    private val ANDROID_PACKAGE_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+){2,}$")
    private val VALID_SLUG_SEGMENT_RE = Regex("^[A-Za-z0-9._-]+$")

    private val GITHUB_RESERVED = setOf(
        "topics", "explore", "orgs", "users", "search", "settings",
        "marketplace", "sponsors", "features", "pricing", "enterprise", "about",
    )

    private val FDROID_PACKAGE_RE = Regex("^/(?:[a-zA-Z_-]+/)?packages/([A-Za-z0-9._]+)/?$")
    private val FDROID_REPO_APK_RE = Regex("^/repo/([A-Za-z0-9._]+)_(\\d+)\\.apk$", RegexOption.IGNORE_CASE)

    /** Pure, deterministic URL classification. */
    fun classify(rawUrl: String): InstallSource {
        val url = rawUrl.trim()
        if (url.isEmpty()) return InstallSource.ExternalWeb("")

        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return InstallSource.ExternalWeb(url)
        }

        val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
        val path = uri.path.orEmpty()
        val segments = path.split('/').filter { it.isNotEmpty() }

        // 1. Direct .apk URL (still extract upstream GitHub/Codeberg/F-Droid metadata when present!)
        if (path.endsWith(".apk", ignoreCase = true)) {
            val ghRepo = if (host == "github.com" && segments.size >= 4 && segments[2].equals("releases", ignoreCase = true)) {
                "${segments[0]}/${segments[1].removeSuffix(".git")}"
            } else {
                null
            }
            val cbRepo = if (host == "codeberg.org" && segments.size >= 4 && segments[2].equals("releases", ignoreCase = true)) {
                "${segments[0]}/${segments[1].removeSuffix(".git")}"
            } else {
                null
            }
            val fdroidPkg = if (host == "f-droid.org") {
                FDROID_REPO_APK_RE.find(path)?.groupValues?.get(1)
            } else {
                null
            }
            return InstallSource.DirectApk(
                url = url,
                githubRepo = ghRepo,
                codebergRepo = cbRepo,
                fdroidPackageId = fdroidPkg,
            )
        }

        // 2. GitHub repo or release page
        if (host == "github.com" && segments.size >= 2) {
            val owner = segments[0]
            val repo = segments[1].removeSuffix(".git")
            if (owner.lowercase() !in GITHUB_RESERVED && repo.isNotBlank()) {
                val tagHint = if (segments.size >= 5 && segments[2] == "releases" && segments[3] == "tag") {
                    segments[4]
                } else {
                    null
                }
                return InstallSource.GitHubRelease(owner, repo, tagHint)
            }
        }

        // 3. F-Droid package page (with optional locale prefix such as /pl/packages/...)
        if (host == "f-droid.org") {
            val m = FDROID_PACKAGE_RE.find(path)
            if (m != null) {
                return InstallSource.FDroidPackage(m.groupValues[1])
            }
        }

        // 4. Codeberg repo or release page
        if (host == "codeberg.org" && segments.size >= 2) {
            val owner = segments[0]
            val repo = segments[1].removeSuffix(".git")
            if (repo.isNotBlank()) {
                val tagHint = if (segments.size >= 5 && segments[2] == "releases" && segments[3] == "tag") {
                    segments[4]
                } else {
                    null
                }
                return InstallSource.CodebergRelease(owner, repo, tagHint)
            }
        }

        // 5. Google Play Store link (extract package ID for Aurora Store handoff & matching)
        if (host == "play.google.com") {
            val pkgId = queryParam(uri.rawQuery, "id")
            return InstallSource.ExternalWeb(url, playPackageId = pkgId)
        }

        return InstallSource.ExternalWeb(url)
    }

    /**
     * Parses a user-entered custom source string:
     * - GitHub: `owner/repo`, `github.com/owner/repo`, or `https://github.com/owner/repo/...`
     * - F-Droid: `https://f-droid.org/packages/<pkg>/`, `f-droid.org/packages/<pkg>`, `fdroid:<pkg>`,
     *   or a bare Android package ID with 3+ segments (e.g. `org.fossify.notes`)
     * - Codeberg: `https://codeberg.org/owner/repo/...`, `codeberg.org/owner/repo`, or `codeberg:owner/repo`
     */
    fun parseCustomSourceInput(input: String): ParsedCustomSource? {
        val trimmed = input.trim().removeSuffix("/")
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("fdroid:", ignoreCase = true)) {
            val pkg = trimmed.substringAfter(':').trim().trim('/')
            if (ANDROID_PACKAGE_RE.matches(pkg) || Regex("^[A-Za-z][A-Za-z0-9_]*\\.[A-Za-z0-9_]+$").matches(pkg)) {
                return ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = pkg)
            }
            return null
        }

        if (trimmed.startsWith("codeberg:", ignoreCase = true)) {
            val rest = trimmed.substringAfter(':').trim().trim('/')
            val parts = rest.split('/').filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val owner = parts[0]
                val repo = parts[1].removeSuffix(".git")
                if (VALID_SLUG_SEGMENT_RE.matches(owner) && VALID_SLUG_SEGMENT_RE.matches(repo)) {
                    return ParsedCustomSource(CustomSourceType.CODEBERG, owner = owner, repo = repo)
                }
            }
            return null
        }

        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return when (val src = classify(trimmed)) {
                is InstallSource.GitHubRelease ->
                    ParsedCustomSource(CustomSourceType.GITHUB, owner = src.owner, repo = src.repo)
                is InstallSource.CodebergRelease ->
                    ParsedCustomSource(CustomSourceType.CODEBERG, owner = src.owner, repo = src.repo)
                is InstallSource.FDroidPackage ->
                    ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = src.packageId)
                is InstallSource.DirectApk -> when {
                    src.githubRepo != null -> {
                        val p = src.githubRepo.split("/")
                        if (p.size == 2) ParsedCustomSource(CustomSourceType.GITHUB, p[0], p[1]) else null
                    }
                    src.codebergRepo != null -> {
                        val p = src.codebergRepo.split("/")
                        if (p.size == 2) ParsedCustomSource(CustomSourceType.CODEBERG, p[0], p[1]) else null
                    }
                    src.fdroidPackageId != null ->
                        ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = src.fdroidPackageId)
                    else -> null
                }
                is InstallSource.ExternalWeb -> null
            }
        }

        val lower = trimmed.lowercase()
        if (lower.startsWith("f-droid.org/") || lower.startsWith("www.f-droid.org/")) {
            return parseCustomSourceInput("https://$trimmed")
        }
        if (lower.startsWith("codeberg.org/") || lower.startsWith("www.codeberg.org/")) {
            return parseCustomSourceInput("https://$trimmed")
        }
        if (lower.startsWith("github.com/") || lower.startsWith("www.github.com/")) {
            return parseCustomSourceInput("https://$trimmed")
        }

        if (!trimmed.contains('/') && ANDROID_PACKAGE_RE.matches(trimmed)) {
            return ParsedCustomSource(CustomSourceType.FDROID, fdroidPackageId = trimmed)
        }

        val parts = trimmed.split('/').filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val owner = parts[0]
            val repo = parts[1].removeSuffix(".git")
            if (owner.lowercase() !in GITHUB_RESERVED &&
                VALID_SLUG_SEGMENT_RE.matches(owner) &&
                VALID_SLUG_SEGMENT_RE.matches(repo)
            ) {
                return ParsedCustomSource(CustomSourceType.GITHUB, owner = owner, repo = repo)
            }
        }
        return null
    }

    /**
     * Parses a user-entered custom GitHub repository string:
     * accepts `owner/repo` or `https://github.com/owner/repo/...`.
     */
    fun parseCustomGitHubInput(input: String): Pair<String, String>? {
        val parsed = parseCustomSourceInput(input) ?: return null
        return if (parsed.sourceType == CustomSourceType.GITHUB) parsed.owner to parsed.repo else null
    }

    /**
     * Deterministic APK asset selector optimized for Mudita Kompakt (`arm64-v8a`, Android 12).
     * Excludes non-ARM64 incompatible binaries (`x86`, `x86_64`, `androidTest`, `wear`, `tv`).
     * Preference order:
     *  1. Explicit `arm64-v8a` / `arm64` / `aarch64` release APK
     *  2. Universal / ABI-neutral release APK
     *  3. `armeabi-v7a` / `armv7` release APK (last-resort ARM fallback)
     *  4. Debug ARM64/universal APK (only if no release APK exists)
     */
    fun pickBestApkAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
        val apks = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank()
        }
        if (apks.isEmpty()) return null

        val compatible = apks.filterNot { asset ->
            val n = asset.name.lowercase()
            isIncompatibleAbi(n) || isExcludedVariant(n)
        }
        if (compatible.isEmpty()) return null

        return compatible.minWithOrNull(
            compareBy<ReleaseAsset>(
                { scoreAssetTier(it.name.lowercase()) },
                { scoreAssetFlavor(it.name.lowercase()) },
                { it.name.length },
                { it.name.lowercase() },
            ),
        )
    }

    private fun isIncompatibleAbi(n: String): Boolean {
        val hasArm64 = n.contains("arm64") || n.contains("aarch64")
        if (hasArm64) return false
        return n.contains("x86_64") || n.contains("x86-64") || n.contains("amd64") ||
            Regex("(^|[-_.])x86([-_.]|$)").containsMatchIn(n) ||
            n.contains("mips")
    }

    private fun isExcludedVariant(n: String): Boolean =
        n.contains("androidtest") ||
            Regex("(^|[-_.])(wear|wearos|watch|androidtv|tv|automotive)([-_.]|$)").containsMatchIn(n)

    private fun isDebugBuild(n: String): Boolean =
        Regex("(^|[-_.])debug([-_.]|$)").containsMatchIn(n)

    private fun isArm32Only(n: String): Boolean {
        if (n.contains("arm64") || n.contains("aarch64") || n.contains("universal")) return false
        return n.contains("armeabi") || n.contains("armv7") || n.contains("arm32") ||
            Regex("(^|[-_.])v7a([-_.]|$)").containsMatchIn(n)
    }

    private fun scoreAssetTier(n: String): Int {
        val debug = isDebugBuild(n)
        val arm64 = n.contains("arm64") || n.contains("aarch64")
        val arm32 = isArm32Only(n)
        return when {
            !debug && arm64 -> 0
            !debug && !arm32 -> 1 // universal / no ABI suffix
            !debug && arm32 -> 2
            debug && arm64 -> 3
            debug && !arm32 -> 4
            else -> 5
        }
    }

    private fun scoreAssetFlavor(n: String): Int = when {
        n.contains("foss") || n.contains("fdroid") || n.contains("github") || n.contains("nokey") -> 0
        n.contains("release") || n.contains("signed") || n.contains("universal") -> 1
        n.contains("gms") || n.contains("play") -> 3
        else -> 2
    }

    // ---- Pure JSON parsers (unit-tested on JVM) ----

    fun parseGitHubRelease(json: String, sourceLabel: String = "GitHub"): ResolvedApk? {
        val o = JSONObject(json)
        if (o.optBoolean("draft", false)) return null
        val tag = o.optString("tag_name", "").trim()
        val notes = o.optString("body", "").trim()
        val assets = parseAssetsArray(o.optJSONArray("assets"))
        val best = pickBestApkAsset(assets) ?: return null
        val version = VersionCompare.normalize(tag).ifBlank { tag }
        return ResolvedApk(
            downloadUrl = best.downloadUrl,
            versionName = version,
            sha256 = best.sha256,
            sizeBytes = best.sizeBytes,
            releaseNotes = notes,
            sourceLabel = sourceLabel,
            assetName = best.name,
        )
    }

    fun parseGitHubReleasesList(json: String, sourceLabel: String = "GitHub"): ResolvedApk? {
        val arr = JSONArray(json)
        var prereleaseFallback: ResolvedApk? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("draft", false)) continue
            val parsed = parseGitHubRelease(o.toString(), sourceLabel) ?: continue
            if (!o.optBoolean("prerelease", false)) return parsed
            if (prereleaseFallback == null) prereleaseFallback = parsed
        }
        return prereleaseFallback
    }

    fun parseFDroidPackage(packageId: String, json: String): ResolvedApk? {
        val o = JSONObject(json)
        val suggested = o.optLong("suggestedVersionCode", -1L)
        if (suggested <= 0L) return null
        var versionName = suggested.toString()
        val pkgs = o.optJSONArray("packages")
        if (pkgs != null) {
            for (i in 0 until pkgs.length()) {
                val p = pkgs.optJSONObject(i) ?: continue
                if (p.optLong("versionCode", -1L) == suggested) {
                    val vn = p.optString("versionName", "").trim()
                    if (vn.isNotEmpty()) versionName = vn
                    break
                }
            }
        }
        return ResolvedApk(
            downloadUrl = "https://f-droid.org/repo/${packageId}_${suggested}.apk",
            versionName = versionName,
            versionCode = suggested,
            sourceLabel = "F-Droid",
            packageNameHint = packageId,
            assetName = "${packageId}_${suggested}.apk",
        )
    }

    fun parseCodebergRelease(json: String): ResolvedApk? =
        parseGitHubRelease(json, sourceLabel = "Codeberg")

    fun parseCodebergReleasesList(json: String): ResolvedApk? =
        parseGitHubReleasesList(json, sourceLabel = "Codeberg")

    fun parseGitHubRepoSearch(json: String): List<GitHubRepoSearchResult> {
        val root = JSONObject(json)
        val items = root.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<GitHubRepoSearchResult>(items.length())
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val owner = o.optJSONObject("owner")?.optString("login", "")?.trim().orEmpty()
            val repo = o.optString("name", "").trim()
            if (owner.isEmpty() || repo.isEmpty()) continue
            val desc = if (o.isNull("description")) "" else o.optString("description", "").trim()
            val stars = o.optInt("stargazers_count", 0)
            out += GitHubRepoSearchResult(owner, repo, desc, stars)
        }
        return out
    }

    fun searchGitHubRepos(query: String, githubToken: String = ""): List<GitHubRepoSearchResult> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val url = "https://api.github.com/search/repositories?q=$encoded&per_page=8"
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/vnd.github+json"
        if (githubToken.isNotBlank()) {
            headers["Authorization"] = "Bearer ${githubToken.trim()}"
        }
        val resp = Net.get(url, headers = headers)
        return parseGitHubRepoSearch(resp.body)
    }

    private fun parseAssetsArray(arr: JSONArray?): List<ReleaseAsset> {
        if (arr == null) return emptyList()
        val out = ArrayList<ReleaseAsset>(arr.length())
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val name = a.optString("name", "").trim()
            val url = a.optString("browser_download_url", "").trim()
            val size = if (a.has("size") && !a.isNull("size")) a.optLong("size", -1L).takeIf { it > 0 } else null
            val digest = parseSha256Digest(a.optString("digest", ""))
            if (name.isNotEmpty() && url.isNotEmpty()) {
                out += ReleaseAsset(name, url, size, digest)
            }
        }
        return out
    }

    private fun parseSha256Digest(raw: String): String? {
        val s = raw.trim().lowercase()
        if (!s.startsWith("sha256:")) return null
        val hex = s.removePrefix("sha256:")
        return if (hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }) hex else null
    }

    // ---- Network resolution with ETag caching ----

    /**
     * [onFailure] is called when a source could not be asked. The answer is then the last known
     * release, or null if there is none.
     */
    fun resolve(
        app: CatalogApp,
        etagStore: EtagStore,
        githubToken: String = "",
        preferUpstreamLatest: Boolean = false,
        onFailure: (Exception) -> Unit = {},
    ): ResolvedApk? {
        val src = app.source
        return when (src) {
            is InstallSource.DirectApk -> {
                if (preferUpstreamLatest) {
                    if (src.githubRepo != null) {
                        val (owner, repo) = src.githubRepo.split("/")
                        val latest = resolveGitHub(owner, repo, null, etagStore, githubToken, onFailure)
                        if (latest != null) return latest
                    } else if (src.codebergRepo != null) {
                        val (owner, repo) = src.codebergRepo.split("/")
                        val latest = resolveCodeberg(owner, repo, etagStore, onFailure)
                        if (latest != null) return latest
                    } else if (src.fdroidPackageId != null) {
                        val latest = resolveFDroid(src.fdroidPackageId, etagStore, onFailure)
                        if (latest != null) return latest
                    }
                }
                ResolvedApk(
                    downloadUrl = src.url,
                    versionName = app.apkVersion,
                    sha256 = app.apkChecksum,
                    sourceLabel = when {
                        app.isCustom -> "GitHub"
                        app.isCurated -> "Index"
                        else -> "Forum"
                    },
                    packageNameHint = app.packageNameHint ?: src.fdroidPackageId,
                    assetName = src.url.substringAfterLast('/').substringBefore('?'),
                )
            }
            is InstallSource.GitHubRelease ->
                resolveGitHub(src.owner, src.repo, src.tagHint, etagStore, githubToken, onFailure)
            is InstallSource.FDroidPackage ->
                resolveFDroid(src.packageId, etagStore, onFailure)
            is InstallSource.CodebergRelease ->
                resolveCodeberg(src.owner, src.repo, etagStore, onFailure)
            is InstallSource.ExternalWeb -> null
        }
    }

    private const val NO_LATEST_RELEASE_TAG = "__inkwell_no_latest_404__"
    private const val NO_LATEST_RELEASE_TTL_MS = 24L * 60L * 60L * 1000L

    private data class FetchResult(
        val body: String?,
        val failed: Boolean = false,
        val error: Exception? = null,
    )

    /** True when resolving [app] live requires calling `api.github.com`. */
    fun usesGitHubApi(app: CatalogApp, checkGithubDirectly: Boolean): Boolean =
        when (val src = app.source) {
            is InstallSource.GitHubRelease -> true
            is InstallSource.DirectApk -> checkGithubDirectly && src.githubRepo != null
            else -> false
        }

    /** True when [e] is a GitHub rate-limit (403 with reset header) or rejected token (401). */
    fun isGitHubFatalAuthOrLimit(e: Exception?): Boolean =
        e is HttpError && (e.gitHubLimitResetAt != null || e.code == 401)

    fun resolveGitHub(
        owner: String,
        repo: String,
        tagHint: String?,
        etagStore: EtagStore,
        githubToken: String = "",
        onFailure: (Exception) -> Unit = {},
        httpGet: (url: String, headers: Map<String, String>, etag: String?) -> HttpResponse = { u, h, e ->
            Net.get(u, headers = h, etag = e)
        },
        nowMillis: () -> Long = { System.currentTimeMillis() },
    ): ResolvedApk? {
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/vnd.github+json"
        if (githubToken.isNotBlank()) {
            headers["Authorization"] = "Bearer ${githubToken.trim()}"
        }

        // 1. Try /releases/latest first (always gets latest stable release), unless recently
        // known to 404 (prerelease-only repos would otherwise burn 1 uncached API call per check).
        val latestUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"
        val cachedLatest = etagStore.get(latestUrl)
        val skipLatest404 = cachedLatest?.etag == NO_LATEST_RELEASE_TAG &&
            (nowMillis() - cachedLatest.fetchedAt) in 0L..NO_LATEST_RELEASE_TTL_MS
        if (!skipLatest404) {
            val latestRes = fetchCached(
                url = latestUrl,
                headers = headers,
                etagStore = etagStore,
                onFailure = onFailure,
                cache404Marker = true,
                httpGet = httpGet,
                nowMillis = nowMillis,
            )
            latestRes.body?.let { body -> parseGitHubRelease(body)?.let { return it } }
            // Stop immediately on rate-limit, auth, or transport errors instead of hammering
            // /tags/ and /releases?per_page=5 with doomed fallback calls.
            if (latestRes.failed) return null
        }

        // 2. If a specific tag was linked and /latest had no APK or 404'd, try that tag.
        if (!tagHint.isNullOrBlank()) {
            val tagUrl = "https://api.github.com/repos/$owner/$repo/releases/tags/$tagHint"
            val tagRes = fetchCached(
                url = tagUrl,
                headers = headers,
                etagStore = etagStore,
                onFailure = onFailure,
                httpGet = httpGet,
                nowMillis = nowMillis,
            )
            tagRes.body?.let { body -> parseGitHubRelease(body)?.let { return it } }
            if (tagRes.failed) return null
        }

        // 3. Fallback to /releases?per_page=5 (catches repos that only publish prereleases!).
        val listUrl = "https://api.github.com/repos/$owner/$repo/releases?per_page=5"
        val listRes = fetchCached(
            url = listUrl,
            headers = headers,
            etagStore = etagStore,
            onFailure = onFailure,
            httpGet = httpGet,
            nowMillis = nowMillis,
        )
        listRes.body?.let { body -> parseGitHubReleasesList(body)?.let { return it } }
        return null
    }

    fun resolveFDroid(
        packageId: String,
        etagStore: EtagStore,
        onFailure: (Exception) -> Unit = {},
    ): ResolvedApk? {
        val url = "https://f-droid.org/api/v1/packages/$packageId"
        val body = fetchCached(url, emptyMap(), etagStore, onFailure).body ?: return null
        return parseFDroidPackage(packageId, body)
    }

    fun resolveCodeberg(
        owner: String,
        repo: String,
        etagStore: EtagStore,
        onFailure: (Exception) -> Unit = {},
    ): ResolvedApk? {
        val latestUrl = "https://codeberg.org/api/v1/repos/$owner/$repo/releases/latest"
        val latestRes = fetchCached(latestUrl, emptyMap(), etagStore, onFailure)
        latestRes.body?.let { body -> parseCodebergRelease(body)?.let { return it } }
        if (latestRes.failed) return null

        val listUrl = "https://codeberg.org/api/v1/repos/$owner/$repo/releases?limit=5"
        val listRes = fetchCached(listUrl, emptyMap(), etagStore, onFailure)
        listRes.body?.let { body -> parseCodebergReleasesList(body)?.let { return it } }
        return null
    }

    private fun fetchCached(
        url: String,
        headers: Map<String, String>,
        etagStore: EtagStore,
        onFailure: (Exception) -> Unit,
        cache404Marker: Boolean = false,
        httpGet: (url: String, headers: Map<String, String>, etag: String?) -> HttpResponse = { u, h, e ->
            Net.get(u, headers = h, etag = e)
        },
        nowMillis: () -> Long = { System.currentTimeMillis() },
    ): FetchResult {
        val rawCached = etagStore.get(url)
        val cached = rawCached?.takeUnless { it.etag == NO_LATEST_RELEASE_TAG }
        return try {
            val resp = httpGet(url, headers, cached?.etag)
            if (resp.code == 304) {
                FetchResult(cached?.body)
            } else {
                etagStore.put(url, resp.etag, resp.body, nowMillis())
                FetchResult(resp.body)
            }
        } catch (e: HttpError) {
            if (e.code == 404) {
                if (cache404Marker) {
                    etagStore.put(url, NO_LATEST_RELEASE_TAG, "", nowMillis())
                }
                FetchResult(null)
            } else {
                onFailure(e)
                FetchResult(cached?.body, failed = true, error = e)
            }
        } catch (e: Exception) {
            onFailure(e)
            FetchResult(cached?.body, failed = true, error = e)
        }
    }

    /** Says how many apps an update check missed and what to do, or null if [failures] is empty. */
    fun uncheckedMessage(
        failures: List<Exception>,
        hasToken: Boolean,
        formatTime: (epochMillis: Long) -> String,
    ): String? {
        if (failures.isEmpty()) return null
        val http = failures.filterIsInstance<HttpError>()
        val missed = if (failures.size == 1) "1 app wasn't checked." else "${failures.size} apps weren't checked."
        val limitReset = http.mapNotNull { it.gitHubLimitResetAt }.maxOrNull()
        return when {
            hasToken && http.any { it.code == 401 } ->
                "$missed GitHub did not accept the token in Settings."
            limitReset != null ->
                "$missed GitHub's hourly limit is used up. Try again after ${formatTime(limitReset)}" +
                    if (hasToken) "." else ", or add a GitHub token in Settings."
            else -> "$missed Try again later."
        }
    }

    private fun queryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = pair.substring(0, idx)
            if (k == key) {
                return URLDecoder.decode(pair.substring(idx + 1), "UTF-8").trim().ifBlank { null }
            }
        }
        return null
    }
}
