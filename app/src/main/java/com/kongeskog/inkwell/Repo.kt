package com.kongeskog.inkwell

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Central state coordinator combining Store, ForumApi, Resolver, Installed, and Installer.
 * Offline-first: immediately serves disk-cached catalog & bindings on cold start.
 */
object Repo {
    private const val STALE_CATALOG_MS = 12L * 60L * 60L * 1000L
    private const val AUTO_UPDATE_INTERVAL_MS = 12L * 60L * 60L * 1000L
    const val SELF_APP_KEY = "self:inkwell"
    private const val SELF_GITHUB_OWNER = "kongeskog"
    private const val SELF_GITHUB_REPO = "inkwell"

    private lateinit var appContext: Context
    private lateinit var store: Store
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var forumCatalog: List<CatalogApp> = emptyList()
    private var autoUpdating = false

    var catalog by mutableStateOf<List<CatalogApp>>(emptyList())
        private set
    var catalogFetchedAt by mutableStateOf<Long?>(null)
        private set
    var catalogSourceLabel by mutableStateOf("")
        private set
    var catalogIndexGeneratedAt by mutableStateOf<String?>(null)
        private set
    var catalogUpstreamSyncedAt by mutableStateOf<String?>(null)
        private set
    var catalogLoading by mutableStateOf(false)
        private set
    var catalogProgress by mutableStateOf("")
        private set
    var catalogError by mutableStateOf<String?>(null)
        private set
    var offline by mutableStateOf(false)
        private set

    var installedApps by mutableStateOf<List<InstalledAppInfo>>(emptyList())
        private set
    var bindings by mutableStateOf<Map<String, AppBinding>>(emptyMap())
        private set
    var updates by mutableStateOf<Map<String, UpdateCandidate>>(emptyMap())
        private set
    var resolvedReleases by mutableStateOf<Map<String, ResolvedApk>>(emptyMap())
        private set
    var scannedPermissions by mutableStateOf<Map<String, List<String>>>(emptyMap())
        private set
    var topicDetails by mutableStateOf<Map<Int, TopicDetail>>(emptyMap())
        private set
    var topicTexts by mutableStateOf<Map<Int, CachedTopicText>>(emptyMap())
        private set

    var customRepos by mutableStateOf<List<CustomRepo>>(emptyList())
        private set
    var settings by mutableStateOf(AppSettings())
        private set
    var filter by mutableStateOf(BrowseFilter())
        private set

    var checkingUpdates by mutableStateOf(false)
        private set
    var updateCheckStatus by mutableStateOf("")
        private set

    /** Why some apps are missing from the last update check; null when all were checked. */
    var updateCheckWarning by mutableStateOf<String?>(null)
        private set

    var selfUpdateStatus by mutableStateOf<String?>(null)
        private set
    var selfUpdateRelease by mutableStateOf<ResolvedApk?>(null)
        private set
    var auroraInstalled by mutableStateOf(false)
        private set

    fun selfPackageName(): String =
        if (::appContext.isInitialized) appContext.packageName else ""

    fun selfCatalogAppKey(): String? {
        val selfPkg = selfPackageName()
        if (selfPkg.isBlank()) return null
        return bindings.entries.firstOrNull { it.value.packageName == selfPkg }?.key
    }

    /** Unique count of available updates without double-counting InkWell's own catalog listing. */
    fun totalUpdateCount(): Int {
        val selfPkg = selfPackageName()
        val nonSelf = updates.values.count { it.packageName != selfPkg }
        val hasSelf = selfUpdateRelease != null ||
            (selfPkg.isNotBlank() && updates.values.any { it.packageName == selfPkg })
        return nonSelf + if (hasSelf) 1 else 0
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        store = Store(appContext.filesDir)
        ImageCache.init(appContext)

        settings = store.readSettings()
        filter = store.readFilter()
        customRepos = store.readCustomRepos()
        bindings = store.readBindings()
        scannedPermissions = store.readScannedPermissions()
        topicTexts = store.readTopicTexts()
        auroraInstalled = Installed.isPackageInstalled(appContext, Installer.AURORA_STORE_PKG)

        store.readCatalog()?.let { stored ->
            forumCatalog = stored.apps
            catalogFetchedAt = stored.fetchedAt
            catalogSourceLabel = stored.sourceLabel
            catalogIndexGeneratedAt = stored.indexGeneratedAt
            catalogUpstreamSyncedAt = stored.upstreamSyncedAt
        }
        rebuildCatalog()

        // Scan installed apps right away off the main thread.
        rescanInstalled()

        // Sync periodic auto-update job schedule with persisted preference (default OFF).
        AutoUpdateJobService.syncSchedule(appContext, settings.autoUpdate)

        // Auto-refresh catalog on first run or when cache is stale.
        val age = catalogFetchedAt?.let { System.currentTimeMillis() - it } ?: Long.MAX_VALUE
        if (forumCatalog.isEmpty() || age > STALE_CATALOG_MS) {
            refreshCatalog()
        }

        // If Automatic updates is enabled, quietly check & silently update InkWell-managed apps
        // at most once every 12h on open (covers DuraSpeed deferring screen-off JobScheduler runs).
        if (settings.autoUpdate) {
            val sinceLastAuto = System.currentTimeMillis() - store.readLastAutoCheckAt()
            if (sinceLastAuto >= AUTO_UPDATE_INTERVAL_MS) {
                scope.launch { runAutoUpdateCycle(force = false) }
            }
        }
    }

    private fun rebuildCatalog() {
        val customApps = customRepos.map { cr ->
            val resolved = resolvedReleases[cr.appKey]
            val defaultDesc = when (cr.sourceType) {
                CustomSourceType.GITHUB ->
                    "Custom GitHub repository (${cr.slug}). Tap Install or Check latest release to pull the latest arm64/universal APK from GitHub Releases."
                CustomSourceType.FDROID ->
                    "Custom F-Droid package (${cr.slug}). Tracks and installs official signed builds directly from f-droid.org."
                CustomSourceType.CODEBERG ->
                    "Custom Codeberg repository (${cr.slug}). Tap Install or Check latest release to pull the latest arm64/universal APK from Codeberg Releases."
            }
            CatalogApp(
                appKey = cr.appKey,
                topicId = null,
                reviewId = null,
                slug = cr.slug.lowercase(),
                name = cr.effectiveName,
                category = "custom",
                apkLink = cr.apkLink,
                apkVersion = resolved?.versionName.orEmpty(),
                apkChecksum = resolved?.sha256,
                description = resolved?.releaseNotes?.ifBlank { null } ?: defaultDesc,
                knownIssues = "",
                screenshotUrls = emptyList(),
                iconUrl = null,
                inkappsUrl = null,
                username = if (cr.sourceType == CustomSourceType.FDROID) "f-droid.org" else cr.owner,
                authorRating = null,
                communityAverage = null,
                communityPlainAverage = null,
                communityCount = 0,
                authorIsDeveloper = true,
                mmdDedicated = false,
                views = 0,
                postsCount = 0,
                likeCount = 0,
                createdAt = "",
                updatedAt = "",
                versionUpdatedAt = null,
                lastAccessDate = null,
                isCustom = true,
                packageNameHint = cr.fdroidPackageId,
                homepageUrl = cr.homepageUrl,
            )
        }
        catalog = forumCatalog + customApps
        recomputeMatchesAndUpdates()
    }

    /**
     * Merges catalog-pre-resolved `upstreamRelease` entries with any live-resolved releases in
     * [resolvedReleases], preferring live results unless the catalog entry is newer.
     */
    private fun effectiveResolvedReleases(): Map<String, ResolvedApk> {
        val out = LinkedHashMap<String, ResolvedApk>(resolvedReleases.size + 32)
        for (app in catalog) {
            val fromIndex = app.usableUpstreamRelease(settings.checkGithubDirectly) ?: continue
            out[app.appKey] = fromIndex
        }
        for ((k, live) in resolvedReleases) {
            val existing = out[k]
            if (existing == null || VersionCompare.compare(live.versionName, existing.versionName) >= 0) {
                out[k] = live
            }
        }
        return out
    }

    private fun recomputeMatchesAndUpdates() {
        val effectiveResolved = effectiveResolvedReleases()
        if (installedApps.isNotEmpty() || bindings.isNotEmpty()) {
            val matched = Installed.matchBindings(
                catalog = catalog,
                installed = installedApps,
                existingBindings = bindings,
                resolvedReleases = effectiveResolved,
                selfPackageName = selfPackageName().ifBlank { null },
            )
            if (matched != bindings) {
                bindings = matched
                scope.launch(Dispatchers.IO) { store.writeBindings(matched.values) }
            }
            updates = Installed.computeUpdates(catalog, matched, effectiveResolved)
            val bySha = matched.values.count { it.linkedBy == "sha256" }
            val byId = matched.values.count {
                it.linkedBy == "fdroid_id" || it.linkedBy == "play_id" || it.linkedBy == "package_id"
            }
            val byRepo = matched.values.count { it.linkedBy == "repo_slug" }
            val byLabel = matched.values.count { it.linkedBy == "label" }
            val byInstall = matched.values.count { it.linkedBy == "install" || it.linkedBy == "manual" || it.linkedBy == "self" }
            logInfo(
                "State: catalog=${catalog.size}, installed=${installedApps.size}, " +
                    "matched=${matched.size} (sha256=$bySha, id=$byId, repo=$byRepo, label=$byLabel, explicit=$byInstall), " +
                    "updates=${updates.size}",
            )
        } else {
            updates = emptyMap()
        }
    }

    fun refreshCatalog() {
        if (catalogLoading) return
        catalogLoading = true
        catalogError = null
        val useIndex = settings.useGitHubIndex && settings.catalogIndexUrl.isNotBlank()
        val indexUrl = settings.catalogIndexUrl.trim().ifBlank { IndexApi.DEFAULT_INDEX_URL }
        catalogProgress = if (useIndex) "Syncing catalog index…" else "Connecting to forum.mudita.com…"
        scope.launch {
            try {
                if (useIndex) {
                    val indexResult = withContext(Dispatchers.IO) {
                        runCatching { IndexApi.fetchIndex(indexUrl, store) }
                    }
                    val parsed = indexResult.getOrNull()
                    if (parsed != null && parsed.apps.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        val label = "GitHub index"
                        withContext(Dispatchers.IO) {
                            store.writeCatalog(
                                parsed.apps,
                                now,
                                sourceLabel = label,
                                indexGeneratedAt = parsed.generatedAt,
                                upstreamSyncedAt = parsed.upstreamSyncedAt,
                            )
                        }
                        forumCatalog = parsed.apps
                        catalogFetchedAt = now
                        catalogSourceLabel = label
                        catalogIndexGeneratedAt = parsed.generatedAt
                        catalogUpstreamSyncedAt = parsed.upstreamSyncedAt
                        offline = false
                        catalogError = null
                        rebuildCatalog()
                        return@launch
                    }

                    // If the default GitHub index fails (e.g. CDN outage or not published yet),
                    // gracefully fall back to direct Mudita Forum fetch so users are never stuck.
                    val indexErr = indexResult.exceptionOrNull()
                    if (indexUrl != IndexApi.DEFAULT_INDEX_URL) {
                        throw indexErr ?: IllegalStateException("Catalog index returned 0 apps")
                    }
                    catalogProgress = "Index unavailable; loading forum.mudita.com…"
                }

                val fresh = withContext(Dispatchers.IO) {
                    ForumApi.fetchCatalog { msg ->
                        scope.launch { catalogProgress = msg }
                    }
                }
                val now = System.currentTimeMillis()
                val label = "Mudita Forum"
                withContext(Dispatchers.IO) {
                    store.writeCatalog(fresh, now, sourceLabel = label, indexGeneratedAt = null)
                }
                forumCatalog = fresh
                catalogFetchedAt = now
                catalogSourceLabel = label
                catalogIndexGeneratedAt = null
                catalogUpstreamSyncedAt = null
                offline = false
                catalogError = null
                rebuildCatalog()
            } catch (e: Exception) {
                offline = e !is HttpError
                catalogError = e.message?.ifBlank { null }
                    ?: if (useIndex) "Could not reach catalog index" else "Could not reach forum.mudita.com"
            } finally {
                catalogLoading = false
                catalogProgress = ""
            }
        }
    }

    fun setCatalogSource(useGitHubIndex: Boolean, indexUrl: String) {
        val normalized = indexUrl.trim().ifBlank { IndexApi.DEFAULT_INDEX_URL }
        updateSettings { it.copy(useGitHubIndex = useGitHubIndex, catalogIndexUrl = normalized) }
        refreshCatalog()
    }

    fun rescanInstalled() {
        scope.launch {
            val (apps, hasAurora) = withContext(Dispatchers.IO) {
                val scanned = Installed.scanInstalledUserApps(appContext, store)
                val aurora = Installed.isPackageInstalled(appContext, Installer.AURORA_STORE_PKG)
                scanned to aurora
            }
            installedApps = apps
            auroraInstalled = hasAurora
            recomputeMatchesAndUpdates()
        }
    }

    fun resolveAppBlocking(app: CatalogApp, preferUpstreamLatest: Boolean = false): ResolvedApk? {
        val resolved = Resolver.resolve(
            app = app,
            etagStore = store,
            githubToken = settings.githubToken,
            preferUpstreamLatest = preferUpstreamLatest,
        )
        if (resolved != null) {
            scope.launch {
                resolvedReleases = resolvedReleases + (app.appKey to resolved)
                if (app.isCustom) rebuildCatalog() else recomputeMatchesAndUpdates()
            }
        }
        return resolved
    }

    fun resolveAppAsync(
        app: CatalogApp,
        preferUpstreamLatest: Boolean = false,
        onDone: (ResolvedApk?, String?) -> Unit = { _, _ -> },
    ) {
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    Resolver.resolve(
                        app = app,
                        etagStore = store,
                        githubToken = settings.githubToken,
                        preferUpstreamLatest = preferUpstreamLatest,
                    )
                }
                if (res != null) {
                    resolvedReleases = resolvedReleases + (app.appKey to res)
                    if (app.isCustom) rebuildCatalog() else recomputeMatchesAndUpdates()
                    onDone(res, null)
                } else {
                    onDone(null, "No compatible APK asset found in latest release.")
                }
            } catch (e: Exception) {
                onDone(null, e.message ?: "Resolution failed")
            }
        }
    }

    /**
     * Refreshes `index.json` (ETag-cached, zero GitHub API quota) before an update check and
     * returns true when its pre-resolved `upstreamRelease` metadata is fresh enough to use
     * without hitting `api.github.com` per app.
     */
    private suspend fun refreshIndexForUpdateCheck(): Boolean {
        if (!settings.useGitHubIndex || settings.catalogIndexUrl.isBlank()) return false
        val indexUrl = settings.catalogIndexUrl.trim().ifBlank { IndexApi.DEFAULT_INDEX_URL }
        val parsed = withContext(Dispatchers.IO) {
            runCatching { IndexApi.fetchIndex(indexUrl, store) }.getOrNull()
        }
        if (parsed != null && parsed.apps.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val label = "GitHub index"
            withContext(Dispatchers.IO) {
                store.writeCatalog(
                    parsed.apps,
                    now,
                    sourceLabel = label,
                    indexGeneratedAt = parsed.generatedAt,
                    upstreamSyncedAt = parsed.upstreamSyncedAt,
                )
            }
            forumCatalog = parsed.apps
            catalogFetchedAt = now
            catalogSourceLabel = label
            catalogIndexGeneratedAt = parsed.generatedAt
            catalogUpstreamSyncedAt = parsed.upstreamSyncedAt
            offline = false
            catalogError = null
            rebuildCatalog()
        }
        return IndexApi.isUpstreamFresh(catalogUpstreamSyncedAt)
    }

    /**
     * Checks updates for installed/bound apps without wasting GitHub rate limit:
     * refreshes the CDN-hosted catalog index first (pre-resolved every 15 min via Actions GraphQL),
     * uses its `upstreamRelease` directly when fresh (0 `api.github.com` calls), and only calls
     * upstream APIs live for custom repos or when the catalog lacks a fresh upstream entry.
     * Short-circuits remaining GitHub calls if a 403 rate-limit or 401 auth error is hit.
     */
    fun checkAllUpdates() {
        if (checkingUpdates) return
        checkingUpdates = true
        updateCheckStatus = if (settings.useGitHubIndex) "Syncing catalog index…" else "Scanning installed apps…"
        scope.launch {
            try {
                val indexUpstreamFresh = refreshIndexForUpdateCheck()

                updateCheckStatus = "Scanning installed apps…"
                val scanned = withContext(Dispatchers.IO) {
                    Installed.scanInstalledUserApps(appContext, store)
                }
                installedApps = scanned
                recomputeMatchesAndUpdates()

                val selfPkg = appContext.packageName
                val boundApps = catalog.filter { app ->
                    val b = bindings[app.appKey]
                    b != null && b.packageName != selfPkg
                }
                val resolvable = boundApps.filter { app ->
                    when (val src = app.source) {
                        is InstallSource.GitHubRelease,
                        is InstallSource.FDroidPackage,
                        is InstallSource.CodebergRelease,
                        -> true
                        is InstallSource.DirectApk ->
                            settings.checkGithubDirectly &&
                                (src.githubRepo != null || src.codebergRepo != null || src.fdroidPackageId != null)
                        is InstallSource.ExternalWeb -> false
                    }
                }

                val updatedResolved = resolvedReleases.toMutableMap()
                val totalToCheck = resolvable.size + 1
                val failures = ArrayList<Exception>()
                var gitHubShortCircuit: HttpError? = null

                resolvable.forEachIndexed { idx, app ->
                    updateCheckStatus = "Checking ${idx + 1} / $totalToCheck…"
                    val fromIndex = if (indexUpstreamFresh) {
                        app.usableUpstreamRelease(settings.checkGithubDirectly)
                    } else {
                        null
                    }
                    if (fromIndex != null) {
                        updatedResolved[app.appKey] = fromIndex
                        return@forEachIndexed
                    }

                    val usesGitHub = Resolver.usesGitHubApi(app, settings.checkGithubDirectly)
                    val blockedByGitHub = gitHubShortCircuit
                    if (usesGitHub && blockedByGitHub != null) {
                        failures += blockedByGitHub
                        return@forEachIndexed
                    }

                    var failure: Exception? = null
                    val res = withContext(Dispatchers.IO) {
                        Resolver.resolve(
                            app = app,
                            etagStore = store,
                            githubToken = settings.githubToken,
                            preferUpstreamLatest = true,
                            onFailure = { failure = it },
                        )
                    }
                    failure?.let { err ->
                        failures += err
                        if (usesGitHub && Resolver.isGitHubFatalAuthOrLimit(err)) {
                            gitHubShortCircuit = err as HttpError
                        }
                    }
                    if (res != null) {
                        updatedResolved[app.appKey] = res
                    }
                }

                // Also check InkWell itself (prefer fresh index upstreamRelease, else live GitHub).
                updateCheckStatus = "Checking $totalToCheck / $totalToCheck…"
                val selfKey = selfCatalogAppKey()
                val selfFromIndex = if (indexUpstreamFresh) {
                    catalog.firstOrNull { app ->
                        app.appKey == selfKey ||
                            when (val s = app.source) {
                                is InstallSource.GitHubRelease ->
                                    s.owner.equals(SELF_GITHUB_OWNER, ignoreCase = true) &&
                                        s.repo.equals(SELF_GITHUB_REPO, ignoreCase = true)
                                is InstallSource.DirectApk ->
                                    s.githubRepo.equals("$SELF_GITHUB_OWNER/$SELF_GITHUB_REPO", ignoreCase = true)
                                else -> false
                            }
                    }?.upstreamRelease
                } else {
                    null
                }

                var selfFailure: Exception? = null
                val selfRes = when {
                    selfFromIndex != null -> selfFromIndex
                    gitHubShortCircuit != null -> {
                        selfFailure = gitHubShortCircuit
                        null
                    }
                    else -> withContext(Dispatchers.IO) {
                        Resolver.resolveGitHub(
                            SELF_GITHUB_OWNER, SELF_GITHUB_REPO, null, store, settings.githubToken,
                            onFailure = { selfFailure = it },
                        )
                    }
                }
                if (selfRes != null) {
                    selfKey?.let { updatedResolved[it] = selfRes }
                }
                selfFailure?.let { failures += it }
                if (selfRes != null && VersionCompare.isNewer(selfRes.versionName, BuildConfig.VERSION_NAME)) {
                    selfUpdateRelease = selfRes
                    selfUpdateStatus = "Update available: ${formatVersionTag(selfRes.versionName)}"
                } else {
                    selfUpdateRelease = null
                    selfUpdateStatus = if (selfFailure == null) {
                        "Up to date (${formatVersionTag(BuildConfig.VERSION_NAME)})"
                    } else {
                        "Not checked (${formatVersionTag(BuildConfig.VERSION_NAME)})"
                    }
                }

                resolvedReleases = updatedResolved
                recomputeMatchesAndUpdates()

                val count = totalUpdateCount()
                updateCheckWarning = Resolver.uncheckedMessage(failures, settings.githubToken.isNotBlank()) {
                    DateFormat.getTimeFormat(appContext).format(it)
                }
                updateCheckStatus = when (count) {
                    0 -> if (failures.isEmpty()) "Up to date" else "Incomplete"
                    1 -> "1 update"
                    else -> "$count updates"
                }
            } catch (e: Exception) {
                updateCheckWarning = null
                updateCheckStatus = e.message ?: "Update check failed"
            } finally {
                checkingUpdates = false
            }
        }
    }

    fun loadTopicDetail(topicId: Int, force: Boolean = false, onDone: (Result<TopicDetail>) -> Unit = {}) {
        if (!force) {
            topicDetails[topicId]?.let {
                onDone(Result.success(it))
                return
            }
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { ForumApi.fetchTopicDetail(topicId) }
            }
            res.onSuccess { detail ->
                topicDetails = topicDetails + (topicId to detail)
                if (detail.description.isNotBlank() || detail.knownIssues.isNotBlank()) {
                    val cached = CachedTopicText(detail.description, detail.knownIssues)
                    topicTexts = topicTexts + (topicId to cached)
                    withContext(Dispatchers.IO) { store.putTopicText(topicId, cached) }
                }
            }
            onDone(res)
        }
    }

    fun loadMoreTopicPosts(topicId: Int, postIds: List<Int>, onDone: (Result<List<ReviewPost>>) -> Unit) {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { ForumApi.fetchPostsBatch(topicId, postIds) }
            }
            res.onSuccess { more ->
                val cur = topicDetails[topicId]
                if (cur != null) {
                    val merged = (cur.posts + more).distinctBy { it.id }.sortedBy { it.postNumber }
                    topicDetails = topicDetails + (topicId to cur.copy(posts = merged))
                }
            }
            onDone(res)
        }
    }

    fun recordInstallSuccess(
        appKey: String,
        packageName: String,
        versionName: String,
        versionCode: Long,
        sha256: String,
    ) {
        scope.launch {
            val newBinding = AppBinding(
                appKey = appKey,
                packageName = packageName,
                installedVersionName = versionName,
                installedVersionCode = versionCode,
                installedSha256 = sha256,
                linkedBy = "install",
                ignoredVersion = null,
            )
            bindings = bindings + (appKey to newBinding)
            withContext(Dispatchers.IO) { store.writeBindings(bindings.values) }
            rescanInstalled()
        }
    }

    fun recordScannedPermissions(appKey: String, permissions: List<String>) {
        scope.launch {
            scannedPermissions = scannedPermissions + (appKey to permissions)
            withContext(Dispatchers.IO) { store.putScannedPermissions(appKey, permissions) }
        }
    }

    fun permissionsFor(appKey: String): List<String>? {
        val pkg = bindings[appKey]?.packageName
        if (pkg != null) {
            installedApps.firstOrNull { it.packageName == pkg }?.permissions?.let { return it }
        }
        return scannedPermissions[appKey]
    }

    fun bindManually(appKey: String, installed: InstalledAppInfo) {
        val binding = AppBinding(
            appKey = appKey,
            packageName = installed.packageName,
            installedVersionName = installed.versionName,
            installedVersionCode = installed.versionCode,
            installedSha256 = installed.sha256,
            linkedBy = "manual",
        )
        bindings = bindings.filterValues { it.packageName != installed.packageName } + (appKey to binding)
        scope.launch(Dispatchers.IO) { store.writeBindings(bindings.values) }
        recomputeMatchesAndUpdates()
    }

    fun unbind(appKey: String) {
        bindings = bindings - appKey
        scope.launch(Dispatchers.IO) { store.writeBindings(bindings.values) }
        recomputeMatchesAndUpdates()
    }

    fun ignoreUpdate(appKey: String, version: String) {
        val cur = bindings[appKey] ?: return
        bindings = bindings + (appKey to cur.copy(ignoredVersion = version))
        scope.launch(Dispatchers.IO) { store.writeBindings(bindings.values) }
        recomputeMatchesAndUpdates()
    }

    private fun resolveCustomRepoBlocking(repo: CustomRepo): ResolvedApk? = when (repo.sourceType) {
        CustomSourceType.GITHUB ->
            Resolver.resolveGitHub(repo.owner, repo.repo, null, store, settings.githubToken)
        CustomSourceType.FDROID ->
            Resolver.resolveFDroid(repo.slug, store)
        CustomSourceType.CODEBERG ->
            Resolver.resolveCodeberg(repo.owner, repo.repo, store)
    }

    private fun findExistingCatalogMatch(parsed: Resolver.ParsedCustomSource): CatalogApp? =
        forumCatalog.firstOrNull { app ->
            val src = app.source
            when (parsed.sourceType) {
                CustomSourceType.GITHUB ->
                    src.githubRepoSlug.equals("${parsed.owner}/${parsed.repo}", ignoreCase = true)
                CustomSourceType.CODEBERG ->
                    src.codebergRepoSlug.equals("${parsed.owner}/${parsed.repo}", ignoreCase = true)
                CustomSourceType.FDROID -> {
                    val pkg = parsed.fdroidPackageId.orEmpty()
                    src.knownPackageId.equals(pkg, ignoreCase = true) ||
                        app.packageNameHint.equals(pkg, ignoreCase = true)
                }
            }
        }

    fun addCustomRepo(input: String, onDone: (Result<CustomRepo>) -> Unit) {
        val parsed = Resolver.parseCustomSourceInput(input)
        if (parsed == null) {
            onDone(Result.failure(IllegalArgumentException("Enter owner/repo, a GitHub/Codeberg/F-Droid URL, or an F-Droid package ID.")))
            return
        }
        val newRepo = parsed.toCustomRepo(addedAt = System.currentTimeMillis())
        if (customRepos.any { it.appKey == newRepo.appKey }) {
            onDone(Result.failure(IllegalArgumentException("${newRepo.hostSubtitle} is already added.")))
            return
        }
        scope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveCustomRepoBlocking(newRepo) }
            if (resolved == null) {
                onDone(
                    Result.failure(
                        IllegalStateException("No compatible arm64/universal APK release found on ${newRepo.hostSubtitle}."),
                    ),
                )
                return@launch
            }
            customRepos = customRepos + newRepo
            resolvedReleases = resolvedReleases + (newRepo.appKey to resolved)
            withContext(Dispatchers.IO) { store.writeCustomRepos(customRepos) }
            rebuildCatalog()
            onDone(Result.success(newRepo))
        }
    }

    /**
     * Links an already-installed sideloaded app to a GitHub, F-Droid, or Codeberg source.
     * Reuses an existing catalog listing if one already tracks the exact same repo/package;
     * otherwise verifies a downloadable APK release exists, adds a custom source named after
     * the installed app, and binds them immediately.
     */
    fun linkInstalledToCustomSource(
        installed: InstalledAppInfo,
        input: String,
        onDone: (Result<String>) -> Unit,
    ) {
        val parsed = Resolver.parseCustomSourceInput(input)
        if (parsed == null) {
            onDone(Result.failure(IllegalArgumentException("Enter owner/repo, a GitHub/Codeberg/F-Droid URL, or an F-Droid package ID.")))
            return
        }
        linkInstalledToParsedSource(installed, parsed, preResolved = null, onDone = onDone)
    }

    fun linkInstalledToParsedSource(
        installed: InstalledAppInfo,
        parsed: Resolver.ParsedCustomSource,
        preResolved: ResolvedApk? = null,
        onDone: (Result<String>) -> Unit,
    ) {
        scope.launch {
            val existingCatalogApp = findExistingCatalogMatch(parsed)
            if (existingCatalogApp != null) {
                val resolved = preResolved ?: withContext(Dispatchers.IO) {
                    Resolver.resolve(
                        app = existingCatalogApp,
                        etagStore = store,
                        githubToken = settings.githubToken,
                        preferUpstreamLatest = true,
                    )
                }
                if (resolved != null) {
                    resolvedReleases = resolvedReleases + (existingCatalogApp.appKey to resolved)
                }
                bindManually(existingCatalogApp.appKey, installed)
                onDone(Result.success("Linked to ${existingCatalogApp.name} (in catalog)"))
                return@launch
            }

            val candidate = parsed.toCustomRepo(
                addedAt = System.currentTimeMillis(),
                displayName = installed.label,
            )
            val resolved = preResolved ?: withContext(Dispatchers.IO) {
                resolveCustomRepoBlocking(candidate)
            }
            if (resolved == null) {
                onDone(
                    Result.failure(
                        IllegalStateException(
                            "No compatible arm64/universal APK release found on ${candidate.hostSubtitle}.",
                        ),
                    ),
                )
                return@launch
            }

            val existingCustom = customRepos.firstOrNull { it.appKey == candidate.appKey }
            val finalRepo = existingCustom?.copy(displayName = existingCustom.displayName ?: installed.label) ?: candidate
            customRepos = if (existingCustom != null) {
                customRepos.map { if (it.appKey == finalRepo.appKey) finalRepo else it }
            } else {
                customRepos + finalRepo
            }
            withContext(Dispatchers.IO) { store.writeCustomRepos(customRepos) }
            resolvedReleases = resolvedReleases + (finalRepo.appKey to resolved)
            rebuildCatalog()
            bindManually(finalRepo.appKey, installed)

            val suffix = resolved.versionName.takeIf { it.isNotBlank() }?.let { " · ${formatVersionTag(it)}" }.orEmpty()
            onDone(Result.success("Linked to ${finalRepo.sourceType.label}$suffix"))
        }
    }

    /** 1-tap check: looks up [installed.packageName] on F-Droid and links it if published there. */
    fun checkAndLinkInstalledViaFDroid(
        installed: InstalledAppInfo,
        onDone: (Result<String>) -> Unit,
    ) {
        scope.launch {
            val resolved = withContext(Dispatchers.IO) {
                Resolver.resolveFDroid(installed.packageName, store)
            }
            if (resolved == null) {
                onDone(Result.failure(IllegalStateException("Not found on F-Droid (${installed.packageName}).")))
                return@launch
            }
            val parsed = Resolver.ParsedCustomSource(
                sourceType = CustomSourceType.FDROID,
                fdroidPackageId = installed.packageName,
            )
            linkInstalledToParsedSource(installed, parsed, preResolved = resolved, onDone = onDone)
        }
    }

    fun searchGitHubRepos(
        query: String,
        onDone: (Result<List<Resolver.GitHubRepoSearchResult>>) -> Unit,
    ) {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { Resolver.searchGitHubRepos(query, settings.githubToken) }
            }
            onDone(res)
        }
    }

    fun removeCustomRepoByAppKey(appKey: String) {
        val target = customRepos.firstOrNull { it.appKey == appKey } ?: return
        removeCustomRepo(target)
    }

    fun removeCustomRepo(repo: CustomRepo) {
        customRepos = customRepos.filterNot { it.appKey == repo.appKey }
        bindings = bindings - repo.appKey
        resolvedReleases = resolvedReleases - repo.appKey
        scope.launch(Dispatchers.IO) {
            store.writeCustomRepos(customRepos)
            store.writeBindings(bindings.values)
        }
        rebuildCatalog()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val prevAuto = settings.autoUpdate
        settings = transform(settings)
        scope.launch(Dispatchers.IO) { store.writeSettings(settings) }
        if (settings.autoUpdate != prevAuto && ::appContext.isInitialized) {
            AutoUpdateJobService.syncSchedule(appContext, settings.autoUpdate)
        }
    }

    /**
     * Runs a quiet automatic update check and silently installs updates for InkWell-managed apps
     * (Android 12+ USER_ACTION_NOT_REQUIRED). Never self-updates InkWell while running and never
     * pops up surprise confirmation dialogs.
     */
    suspend fun runAutoUpdateCycle(force: Boolean = false) {
        if (!::appContext.isInitialized || !settings.autoUpdate || autoUpdating) return
        val now = System.currentTimeMillis()
        if (!force && (now - store.readLastAutoCheckAt()) < AUTO_UPDATE_INTERVAL_MS) return

        autoUpdating = true
        try {
            val indexUpstreamFresh = refreshIndexForUpdateCheck()
            val scanned = withContext(Dispatchers.IO) {
                Installed.scanInstalledUserApps(appContext, store)
            }
            installedApps = scanned
            recomputeMatchesAndUpdates()

            val boundApps = catalog.filter { it.appKey in bindings }
            val resolvable = boundApps.filter { app ->
                when (val src = app.source) {
                    is InstallSource.GitHubRelease,
                    is InstallSource.FDroidPackage,
                    is InstallSource.CodebergRelease,
                    -> true
                    is InstallSource.DirectApk ->
                        settings.checkGithubDirectly &&
                            (src.githubRepo != null || src.codebergRepo != null || src.fdroidPackageId != null)
                    is InstallSource.ExternalWeb -> false
                }
            }

            val updatedResolved = resolvedReleases.toMutableMap()
            var gitHubShortCircuit: HttpError? = null
            for (app in resolvable) {
                val fromIndex = if (indexUpstreamFresh) {
                    app.usableUpstreamRelease(settings.checkGithubDirectly)
                } else {
                    null
                }
                if (fromIndex != null) {
                    updatedResolved[app.appKey] = fromIndex
                    continue
                }
                val usesGitHub = Resolver.usesGitHubApi(app, settings.checkGithubDirectly)
                if (usesGitHub && gitHubShortCircuit != null) continue
                var failure: Exception? = null
                val res = withContext(Dispatchers.IO) {
                    Resolver.resolve(
                        app = app,
                        etagStore = store,
                        githubToken = settings.githubToken,
                        preferUpstreamLatest = true,
                        onFailure = { failure = it },
                    )
                }
                if (usesGitHub && Resolver.isGitHubFatalAuthOrLimit(failure)) {
                    gitHubShortCircuit = failure as HttpError
                }
                if (res != null) {
                    updatedResolved[app.appKey] = res
                }
            }
            resolvedReleases = updatedResolved
            recomputeMatchesAndUpdates()

            withContext(Dispatchers.IO) { store.writeLastAutoCheckAt(System.currentTimeMillis()) }

            val catalogByKey = catalog.associateBy { it.appKey }
            var installedCount = 0
            for (cand in updates.values.toList()) {
                if (!settings.autoUpdate) break
                if (cand.packageName == appContext.packageName) continue
                val app = catalogByKey[cand.appKey] ?: continue
                if (!Installer.isManagedByInkWell(appContext, cand.packageName)) continue
                val resolved = cand.resolved ?: withContext(Dispatchers.IO) {
                    Resolver.resolve(
                        app = app,
                        etagStore = store,
                        githubToken = settings.githubToken,
                        preferUpstreamLatest = false,
                    )
                } ?: continue
                val ok = Installer.trySilentUpdate(appContext, app, resolved, cand.packageName)
                if (ok) installedCount++
            }
            logInfo("Auto-update cycle finished: candidates=${updates.size}, silentlyUpdated=$installedCount")
            if (installedCount > 0) {
                rescanInstalled()
            }
        } catch (e: Exception) {
            logInfo("Auto-update cycle failed: ${e.message}")
        } finally {
            autoUpdating = false
        }
    }

    fun updateFilter(next: BrowseFilter) {
        filter = next
        scope.launch(Dispatchers.IO) { store.writeFilter(next) }
    }

    fun checkSelfUpdate() {
        selfUpdateStatus = "Checking GitHub…"
        selfUpdateRelease = null
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                Resolver.resolveGitHub(SELF_GITHUB_OWNER, SELF_GITHUB_REPO, null, store, settings.githubToken)
            }
            if (res != null) {
                selfCatalogAppKey()?.let { key ->
                    resolvedReleases = resolvedReleases + (key to res)
                    recomputeMatchesAndUpdates()
                }
            }
            if (res == null) {
                selfUpdateStatus = "InkWell v${BuildConfig.VERSION_NAME} (no newer GitHub release found)"
            } else if (VersionCompare.isNewer(res.versionName, BuildConfig.VERSION_NAME)) {
                selfUpdateRelease = res
                selfUpdateStatus = "Update available: v${res.versionName}"
            } else {
                selfUpdateStatus = "InkWell v${BuildConfig.VERSION_NAME} is up to date"
            }
        }
    }

    fun totalCacheBytes(): Long =
        ImageCache.cacheSizeBytes() + Installer.apkCacheSizeBytes(appContext)

    fun clearAllCaches() {
        ImageCache.clear()
        Installer.clearApkCache(appContext)
        topicDetails = emptyMap()
        topicTexts = emptyMap()
        scope.launch(Dispatchers.IO) {
            store.clearEtags()
            store.clearTopicTexts()
        }
    }

    private fun logInfo(msg: String) {
        try {
            android.util.Log.i("InkWell", msg)
        } catch (_: Throwable) {
        }
    }
}
