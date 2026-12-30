package com.kongeskog.inkwell

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StoredCatalog(
    val fetchedAt: Long,
    val apps: List<CatalogApp>,
    val sourceLabel: String = "",
    val indexGeneratedAt: String? = null,
    val upstreamSyncedAt: String? = null,
)

data class CachedApkHash(
    val lastUpdateTime: Long,
    val sha256: String,
)

/**
 * Atomic JSON disk persistence under `context.filesDir` (never purged by Android).
 * Takes a [root] File so it is directly testable on the JVM without Android dependencies.
 */
class Store(private val root: File) : EtagStore {
    init {
        root.mkdirs()
    }

    private val catalogFile get() = File(root, "catalog.json")
    private val bindingsFile get() = File(root, "bindings.json")
    private val hashesFile get() = File(root, "apk_hashes.json")
    private val customReposFile get() = File(root, "custom_repos.json")
    private val settingsFile get() = File(root, "settings.json")
    private val filterFile get() = File(root, "filter.json")
    private val autoCheckFile get() = File(root, "auto_check.json")
    private val etagsFile get() = File(root, "etags.json")
    private val permsFile get() = File(root, "scanned_perms.json")
    private val topicTextFile get() = File(root, "topic_text.json")

    private val lock = Any()

    /** Atomic write via temp sibling + rename so a killed process never corrupts state. */
    private fun writeAtomic(file: File, text: String) {
        synchronized(lock) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                // Fallback on filesystems where renameTo fails over existing target
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    private fun readTextOrNull(file: File): String? = synchronized(lock) {
        try {
            if (file.exists()) file.readText() else null
        } catch (_: Exception) {
            null
        }
    }

    // ---- Catalog cache ----

    fun writeCatalog(
        apps: List<CatalogApp>,
        fetchedAt: Long = System.currentTimeMillis(),
        sourceLabel: String = "",
        indexGeneratedAt: String? = null,
        upstreamSyncedAt: String? = null,
    ) {
        val arr = JSONArray()
        apps.forEach { arr.put(it.toJson()) }
        val obj = JSONObject()
            .put("fetchedAt", fetchedAt)
            .put("sourceLabel", sourceLabel)
            .apply {
                indexGeneratedAt?.let { put("indexGeneratedAt", it) }
                upstreamSyncedAt?.let { put("upstreamSyncedAt", it) }
            }
            .put("apps", arr)
        writeAtomic(catalogFile, obj.toString())
    }

    fun readCatalog(): StoredCatalog? = try {
        val raw = readTextOrNull(catalogFile) ?: return null
        val o = JSONObject(raw)
        val at = o.getLong("fetchedAt")
        val src = o.optString("sourceLabel", "")
        val genAt = o.optString("indexGeneratedAt", "").ifBlank { null }
        val upAt = o.optString("upstreamSyncedAt", "").ifBlank { null }
        val arr = o.getJSONArray("apps")
        val apps = ArrayList<CatalogApp>(arr.length())
        for (i in 0 until arr.length()) {
            apps += catalogAppFromJson(arr.getJSONObject(i))
        }
        StoredCatalog(at, apps, src, genAt, upAt)
    } catch (_: Exception) {
        null
    }

    // ---- App bindings ----

    fun writeBindings(bindings: Collection<AppBinding>) {
        val arr = JSONArray()
        bindings.forEach { b ->
            arr.put(
                JSONObject()
                    .put("appKey", b.appKey)
                    .put("packageName", b.packageName)
                    .put("installedVersionName", b.installedVersionName)
                    .put("installedVersionCode", b.installedVersionCode)
                    .put("installedSha256", b.installedSha256)
                    .put("linkedBy", b.linkedBy)
                    .apply { b.ignoredVersion?.let { put("ignoredVersion", it) } },
            )
        }
        writeAtomic(bindingsFile, arr.toString())
    }

    fun readBindings(): Map<String, AppBinding> = try {
        val raw = readTextOrNull(bindingsFile) ?: return emptyMap()
        val arr = JSONArray(raw)
        val map = LinkedHashMap<String, AppBinding>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val b = AppBinding(
                appKey = o.getString("appKey"),
                packageName = o.getString("packageName"),
                installedVersionName = o.optString("installedVersionName", ""),
                installedVersionCode = o.optLong("installedVersionCode", 0L),
                installedSha256 = o.optString("installedSha256", ""),
                linkedBy = o.optString("linkedBy", "install"),
                ignoredVersion = o.optString("ignoredVersion", "").ifBlank { null },
            )
            map[b.appKey] = b
        }
        map
    } catch (_: Exception) {
        emptyMap()
    }

    // ---- Installed APK SHA-256 cache ----

    fun writeApkHashes(hashes: Map<String, CachedApkHash>) {
        val obj = JSONObject()
        hashes.forEach { (pkg, h) ->
            obj.put(pkg, JSONObject().put("t", h.lastUpdateTime).put("h", h.sha256))
        }
        writeAtomic(hashesFile, obj.toString())
    }

    fun readApkHashes(): Map<String, CachedApkHash> = try {
        val raw = readTextOrNull(hashesFile) ?: return emptyMap()
        val obj = JSONObject(raw)
        val out = LinkedHashMap<String, CachedApkHash>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val pkg = keys.next()
            val v = obj.optJSONObject(pkg) ?: continue
            out[pkg] = CachedApkHash(v.optLong("t", 0L), v.optString("h", ""))
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }

    // ---- Custom sources (GitHub / F-Droid / Codeberg) ----

    fun writeCustomRepos(repos: List<CustomRepo>) {
        val arr = JSONArray()
        repos.forEach { r ->
            arr.put(
                JSONObject()
                    .put("owner", r.owner)
                    .put("repo", r.repo)
                    .put("addedAt", r.addedAt)
                    .put("sourceType", r.sourceType.id)
                    .apply {
                        r.fdroidPackageId?.takeIf { it.isNotBlank() }?.let { put("fdroidPackageId", it) }
                        r.displayName?.takeIf { it.isNotBlank() }?.let { put("displayName", it) }
                    },
            )
        }
        writeAtomic(customReposFile, arr.toString())
    }

    fun readCustomRepos(): List<CustomRepo> = try {
        val raw = readTextOrNull(customReposFile) ?: return emptyList()
        val arr = JSONArray(raw)
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val sourceType = CustomSourceType.fromId(o.optString("sourceType", ""))
            val owner = o.optString("owner", "")
            val repo = o.optString("repo", "")
            val fdroidPkg = o.optString("fdroidPackageId", "").ifBlank {
                if (sourceType == CustomSourceType.FDROID) repo.ifBlank { null } else null
            }
            val displayName = o.optString("displayName", "").ifBlank { null }
            CustomRepo(
                owner = owner,
                repo = repo,
                addedAt = o.optLong("addedAt", 0L),
                sourceType = sourceType,
                fdroidPackageId = fdroidPkg,
                displayName = displayName,
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    // ---- Settings ----

    fun writeSettings(s: AppSettings) {
        val obj = JSONObject()
            .put("githubToken", s.githubToken)
            .put("checkGithubDirectly", s.checkGithubDirectly)
            .put("autoUpdate", s.autoUpdate)
            .put("deleteApkAfterInstall", s.deleteApkAfterInstall)
            .put("showIconsInBrowse", s.showIconsInBrowse)
            .put("useGitHubIndex", s.useGitHubIndex)
            .put("catalogIndexUrl", s.catalogIndexUrl)
        writeAtomic(settingsFile, obj.toString())
    }

    fun readSettings(): AppSettings = try {
        val raw = readTextOrNull(settingsFile) ?: return AppSettings()
        val o = JSONObject(raw)
        AppSettings(
            githubToken = o.optString("githubToken", ""),
            checkGithubDirectly = o.optBoolean("checkGithubDirectly", true),
            autoUpdate = o.optBoolean("autoUpdate", false),
            deleteApkAfterInstall = o.optBoolean("deleteApkAfterInstall", true),
            showIconsInBrowse = o.optBoolean("showIconsInBrowse", true),
            useGitHubIndex = o.optBoolean("useGitHubIndex", true),
            catalogIndexUrl = o.optString("catalogIndexUrl", IndexApi.DEFAULT_INDEX_URL)
                .ifBlank { IndexApi.DEFAULT_INDEX_URL },
        )
    } catch (_: Exception) {
        AppSettings()
    }

    fun writeLastAutoCheckAt(epochMs: Long) {
        writeAtomic(autoCheckFile, JSONObject().put("at", epochMs).toString())
    }

    fun readLastAutoCheckAt(): Long = try {
        val raw = readTextOrNull(autoCheckFile) ?: return 0L
        JSONObject(raw).optLong("at", 0L)
    } catch (_: Exception) {
        0L
    }

    // ---- Persisted filter & sort ----

    fun writeFilter(f: BrowseFilter) {
        val obj = JSONObject()
            .put("mmdOnly", f.mmdOnly)
            .put("directOnly", f.directOnly)
            .put("ossOnly", f.ossOnly)
            .put("inkAppsFilter", f.inkAppsFilter.name)
            .put("sort", f.sort.name)
        writeAtomic(filterFile, obj.toString())
    }

    fun readFilter(): BrowseFilter = try {
        val raw = readTextOrNull(filterFile) ?: return BrowseFilter()
        val o = JSONObject(raw)
        val sortName = o.optString("sort", SortOption.RECENTLY_UPDATED.name)
        val sort = when (sortName) {
            "NEWEST" -> SortOption.RECENTLY_UPDATED
            else -> SortOption.entries.firstOrNull { it.name == sortName } ?: SortOption.RECENTLY_UPDATED
        }
        val inkAppsName = o.optString("inkAppsFilter", InkAppsFilter.ALL.name)
        val inkAppsFilter = InkAppsFilter.entries.firstOrNull { it.name == inkAppsName } ?: InkAppsFilter.ALL
        BrowseFilter(
            mmdOnly = o.optBoolean("mmdOnly", false),
            directOnly = o.optBoolean("directOnly", false),
            ossOnly = o.optBoolean("ossOnly", false),
            inkAppsFilter = inkAppsFilter,
            sort = sort,
        )
    } catch (_: Exception) {
        BrowseFilter()
    }

    // ---- Scanned APK permissions cache (keyed by appKey) ----

    fun readScannedPermissions(): Map<String, List<String>> = try {
        val raw = readTextOrNull(permsFile) ?: return emptyMap()
        val obj = JSONObject(raw)
        val out = LinkedHashMap<String, List<String>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val arr = obj.optJSONArray(k) ?: continue
            out[k] = List(arr.length()) { arr.optString(it, "") }.filter { it.isNotEmpty() }
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }

    fun putScannedPermissions(appKey: String, permissions: List<String>) {
        val all = readScannedPermissions().toMutableMap()
        all[appKey] = permissions
        val obj = JSONObject()
        all.forEach { (k, v) ->
            obj.put(k, JSONArray().apply { v.forEach { put(it) } })
        }
        writeAtomic(permsFile, obj.toString())
    }

    // ---- ETag cache for GitHub / F-Droid / Codeberg ----

    private fun readAllEtags(): MutableMap<String, EtagStore.Entry> = try {
        val raw = readTextOrNull(etagsFile) ?: return LinkedHashMap()
        val obj = JSONObject(raw)
        val out = LinkedHashMap<String, EtagStore.Entry>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val url = keys.next()
            val v = obj.optJSONObject(url) ?: continue
            out[url] = EtagStore.Entry(
                etag = v.optString("etag", "").ifBlank { null },
                body = v.optString("body", ""),
                fetchedAt = v.optLong("at", 0L),
            )
        }
        out
    } catch (_: Exception) {
        LinkedHashMap()
    }

    override fun get(url: String): EtagStore.Entry? = synchronized(lock) {
        readAllEtags()[url]
    }

    override fun put(url: String, etag: String?, body: String, fetchedAt: Long) {
        synchronized(lock) {
            val all = readAllEtags()
            all[url] = EtagStore.Entry(etag, body, fetchedAt)
            // Keep ETag cache bounded to 150 most recent URLs.
            val trimmed = if (all.size > 150) {
                all.entries.sortedByDescending { it.value.fetchedAt }.take(150)
            } else {
                all.entries.toList()
            }
            val obj = JSONObject()
            trimmed.forEach { (k, v) ->
                obj.put(
                    k,
                    JSONObject()
                        .put("etag", v.etag.orEmpty())
                        .put("body", v.body)
                        .put("at", v.fetchedAt),
                )
            }
            writeAtomic(etagsFile, obj.toString())
        }
    }

    fun clearEtags() {
        synchronized(lock) { etagsFile.delete() }
    }

    // ---- On-device cache of forum topic descriptions & known issues ----

    fun readTopicTexts(): Map<Int, CachedTopicText> = try {
        val raw = readTextOrNull(topicTextFile) ?: return emptyMap()
        val obj = JSONObject(raw)
        val out = LinkedHashMap<Int, CachedTopicText>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val tid = k.toIntOrNull() ?: continue
            val v = obj.optJSONObject(k) ?: continue
            out[tid] = CachedTopicText(
                description = v.optString("d", ""),
                knownIssues = v.optString("k", ""),
            )
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }

    fun putTopicText(topicId: Int, text: CachedTopicText) {
        synchronized(lock) {
            val all = readTopicTexts().toMutableMap()
            all.remove(topicId)
            all[topicId] = text
            // Keep bounded to 300 most recently viewed topics.
            val entries = all.entries.toList().let { if (it.size > 300) it.takeLast(300) else it }
            val obj = JSONObject()
            entries.forEach { (id, t) ->
                obj.put(id.toString(), JSONObject().put("d", t.description).put("k", t.knownIssues))
            }
            writeAtomic(topicTextFile, obj.toString())
        }
    }

    fun clearTopicTexts() {
        synchronized(lock) { topicTextFile.delete() }
    }

    private fun CatalogApp.toJson(): JSONObject = JSONObject().apply {
        put("appKey", appKey)
        topicId?.let { put("topicId", it) }
        reviewId?.let { put("reviewId", it) }
        put("slug", slug)
        put("name", name)
        put("category", category)
        put("apkLink", apkLink)
        put("apkVersion", apkVersion)
        apkChecksum?.let { put("apkChecksum", it) }
        put("description", description)
        put("knownIssues", knownIssues)
        put("screenshotUrls", JSONArray().apply { screenshotUrls.forEach { put(it) } })
        iconUrl?.let { put("iconUrl", it) }
        inkappsUrl?.let { put("inkappsUrl", it) }
        put("username", username)
        authorRating?.let { put("authorRating", it) }
        communityAverage?.let { put("communityAverage", it) }
        communityPlainAverage?.let { put("communityPlainAverage", it) }
        put("communityCount", communityCount)
        put("authorIsDeveloper", authorIsDeveloper)
        put("mmdDedicated", mmdDedicated)
        put("views", views)
        put("postsCount", postsCount)
        put("likeCount", likeCount)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        versionUpdatedAt?.let { put("versionUpdatedAt", it) }
        lastAccessDate?.let { put("lastAccessDate", it) }
        put("isCustom", isCustom)
        put("isCurated", isCurated)
        packageNameHint?.let { put("packageNameHint", it) }
        homepageUrl?.let { put("homepageUrl", it) }
        upstreamRelease?.let { rel ->
            put(
                "upstreamRelease",
                JSONObject().apply {
                    put("downloadUrl", rel.downloadUrl)
                    put("versionName", rel.versionName)
                    rel.versionCode?.let { put("versionCode", it) }
                    rel.sha256?.let { put("sha256", it) }
                    rel.sizeBytes?.let { put("sizeBytes", it) }
                    put("sourceLabel", rel.sourceLabel)
                    rel.packageNameHint?.let { put("packageNameHint", it) }
                    rel.assetName?.let { put("assetName", it) }
                },
            )
        }
    }

    private fun catalogAppFromJson(o: JSONObject): CatalogApp {
        val shots = ArrayList<String>()
        val sArr = o.optJSONArray("screenshotUrls")
        if (sArr != null) {
            for (i in 0 until sArr.length()) {
                val u = sArr.optString(i, "")
                if (u.isNotEmpty()) shots += u
            }
        }
        return CatalogApp(
            appKey = o.getString("appKey"),
            topicId = if (o.has("topicId") && !o.isNull("topicId")) o.getInt("topicId") else null,
            reviewId = if (o.has("reviewId") && !o.isNull("reviewId")) o.getInt("reviewId") else null,
            slug = o.optString("slug", ""),
            name = o.optString("name", ""),
            category = o.optString("category", "other"),
            apkLink = o.optString("apkLink", ""),
            apkVersion = o.optString("apkVersion", ""),
            apkChecksum = o.optString("apkChecksum", "").ifBlank { null },
            description = o.optString("description", ""),
            knownIssues = o.optString("knownIssues", ""),
            screenshotUrls = shots,
            iconUrl = o.optString("iconUrl", "").ifBlank { null },
            inkappsUrl = o.optString("inkappsUrl", "").ifBlank { null },
            username = o.optString("username", ""),
            authorRating = if (o.has("authorRating") && !o.isNull("authorRating")) o.getInt("authorRating") else null,
            communityAverage = if (o.has("communityAverage") && !o.isNull("communityAverage")) o.getDouble("communityAverage") else null,
            communityPlainAverage = if (o.has("communityPlainAverage") && !o.isNull("communityPlainAverage")) o.getDouble("communityPlainAverage") else null,
            communityCount = o.optInt("communityCount", 0),
            authorIsDeveloper = o.optBoolean("authorIsDeveloper", false),
            mmdDedicated = o.optBoolean("mmdDedicated", false),
            views = o.optInt("views", 0),
            postsCount = o.optInt("postsCount", 0),
            likeCount = o.optInt("likeCount", 0),
            createdAt = o.optString("createdAt", ""),
            updatedAt = o.optString("updatedAt", ""),
            versionUpdatedAt = o.optString("versionUpdatedAt", "").ifBlank { null },
            lastAccessDate = o.optString("lastAccessDate", "").ifBlank { null },
            isCustom = o.optBoolean("isCustom", false),
            isCurated = o.optBoolean("isCurated", false),
            packageNameHint = o.optString("packageNameHint", "").ifBlank { null },
            homepageUrl = o.optString("homepageUrl", "").ifBlank { null },
            upstreamRelease = o.optJSONObject("upstreamRelease")?.let { r ->
                val dl = r.optString("downloadUrl", "").trim()
                val vn = r.optString("versionName", "").trim()
                if (dl.isNotEmpty() && vn.isNotEmpty()) {
                    ResolvedApk(
                        downloadUrl = dl,
                        versionName = vn,
                        versionCode = if (r.has("versionCode") && !r.isNull("versionCode")) r.optLong("versionCode", -1L).takeIf { it > 0L } else null,
                        sha256 = r.optString("sha256", "").ifBlank { null },
                        sizeBytes = if (r.has("sizeBytes") && !r.isNull("sizeBytes")) r.optLong("sizeBytes", -1L).takeIf { it > 0L } else null,
                        releaseNotes = "",
                        sourceLabel = r.optString("sourceLabel", "Index").ifBlank { "Index" },
                        packageNameHint = r.optString("packageNameHint", "").ifBlank { null },
                        assetName = r.optString("assetName", "").ifBlank { null },
                    )
                } else {
                    null
                }
            },
        )
    }
}
