package com.kongeskog.inkwell

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.io.File
import java.security.MessageDigest

data class ApkArchiveInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val permissions: List<String>,
)

data class PermissionSummary(
    val isOffline: Boolean,
    val groups: List<String>,
    val rawCount: Int,
)

/**
 * Pure matching, update detection, and permission grouping logic (JVM-testable)
 * plus Android PackageManager scanning and cached sourceDir SHA-256 hashing.
 */
object Installed {

    /**
     * 5-layer automatic matching between catalog apps and locally installed user apps:
     *  1. Existing persisted binding (if package is still installed)
     *  2. Exact SHA-256 match (`installed.sha256 == catalogApp.apkChecksum`)
     *  3. Known package ID (catalog manifest hint, resolved release hint, F-Droid ID, or Play Store ID)
     *  4. Unambiguous GitHub/Codeberg `(owner, repo)` ↔ Android `packageName` segment match
     *  5. High-confidence normalized label match (exact, folded punctuation/spacing, or title + subtitle)
     */
    fun matchBindings(
        catalog: List<CatalogApp>,
        installed: List<InstalledAppInfo>,
        existingBindings: Map<String, AppBinding>,
        resolvedReleases: Map<String, ResolvedApk> = emptyMap(),
        selfPackageName: String? = null,
    ): Map<String, AppBinding> {
        val installedByPkg = installed.associateBy { it.packageName }
        val result = LinkedHashMap<String, AppBinding>()
        val claimedPackages = HashSet<String>()

        fun linkReason(pkg: String, defaultReason: String): String =
            if (!selfPackageName.isNullOrBlank() && pkg == selfPackageName) "self" else defaultReason

        // Layer 1: Retain valid existing bindings and refresh installed version/hash metadata.
        for ((appKey, old) in existingBindings) {
            val info = installedByPkg[old.packageName] ?: continue
            val stillIgnored = old.ignoredVersion?.takeIf { ignored ->
                // Clear ignoredVersion if user actually updated past or to it.
                VersionCompare.compare(ignored, info.versionName) > 0 ||
                    (ignored == info.versionName && old.installedSha256 == info.sha256)
            }
            result[appKey] = old.copy(
                installedVersionName = info.versionName,
                installedVersionCode = info.versionCode,
                installedSha256 = info.sha256,
                linkedBy = linkReason(info.packageName, old.linkedBy),
                ignoredVersion = stillIgnored,
            )
            claimedPackages += info.packageName
        }

        // Order catalog so active, installable, higher-version/newer listings claim matches before
        // older duplicate forum topics pointing to the same repo or app.
        val prioritizedCatalog = catalog.sortedWith(
            compareByDescending<CatalogApp> { it.source.installableDirectly }
                .thenByDescending { !it.isCustom }
                .thenByDescending { it.versionUpdatedAt ?: it.updatedAt }
                .thenByDescending { it.communityCount }
                .thenByDescending { it.views },
        )

        // Layer 2: Cryptographic SHA-256 match for pre-existing sideloaded APKs.
        val installedBySha = installed
            .filter { it.sha256.length == 64 && it.packageName !in claimedPackages }
            .associateBy { it.sha256.lowercase() }
        for (app in prioritizedCatalog) {
            if (app.appKey in result) continue
            val sha = app.apkChecksum?.lowercase() ?: continue
            val match = installedBySha[sha] ?: continue
            if (match.packageName in claimedPackages) continue
            result[app.appKey] = AppBinding(
                appKey = app.appKey,
                packageName = match.packageName,
                installedVersionName = match.versionName,
                installedVersionCode = match.versionCode,
                installedSha256 = match.sha256,
                linkedBy = linkReason(match.packageName, "sha256"),
            )
            claimedPackages += match.packageName
        }

        // Layer 3: Known package ID (index/curated hint, resolved release hint, F-Droid, or Play Store).
        for (app in prioritizedCatalog) {
            if (app.appKey in result) continue
            val src = app.source
            val resolvedPkg = resolvedReleases[app.appKey]?.packageNameHint?.ifBlank { null }
            val pkgId = app.packageNameHint?.ifBlank { null }
                ?: resolvedPkg
                ?: src.knownPackageId
                ?: continue
            val match = installedByPkg[pkgId] ?: continue
            if (match.packageName in claimedPackages) continue
            val reason = when {
                !app.packageNameHint.isNullOrBlank() || resolvedPkg != null -> "package_id"
                src is InstallSource.ExternalWeb -> "play_id"
                else -> "fdroid_id"
            }
            result[app.appKey] = AppBinding(
                appKey = app.appKey,
                packageName = match.packageName,
                installedVersionName = match.versionName,
                installedVersionCode = match.versionCode,
                installedSha256 = match.sha256,
                linkedBy = linkReason(match.packageName, reason),
            )
            claimedPackages += match.packageName
        }

        // Layer 4: Unambiguous GitHub / Codeberg (owner, repo) ↔ Android packageName segment match
        // (e.g., github.com/wanderwildwood/mimidoku -> com.wanderwildwood.mimidoku even when
        // the app was renamed from "eInk Audiobook Player" to "Audio Reader" and updated past forum SHA).
        for (app in prioritizedCatalog) {
            if (app.appKey in result) continue
            val src = app.source
            val slug = src.githubRepoSlug ?: src.codebergRepoSlug ?: continue
            val slash = slug.indexOf('/')
            if (slash <= 0 || slash >= slug.lastIndex) continue
            val owner = slug.substring(0, slash)
            val repo = slug.substring(slash + 1)
            val apkStem = (src as? InstallSource.DirectApk)?.url
                ?.substringAfterLast('/')
                ?.substringBefore('?')
                ?.removeSuffix(".apk")
                ?.removeSuffix(".APK")

            val candidates = installed.filter { info ->
                info.packageName !in claimedPackages &&
                    repoMatchesPackage(owner, repo, info.packageName, apkStem)
            }
            val resolvedMatch = pickUniqueCandidate(candidates, preferredLastSegment = alphaNumLower(repo))
            if (resolvedMatch != null) {
                result[app.appKey] = AppBinding(
                    appKey = app.appKey,
                    packageName = resolvedMatch.packageName,
                    installedVersionName = resolvedMatch.versionName,
                    installedVersionCode = resolvedMatch.versionCode,
                    installedSha256 = resolvedMatch.sha256,
                    linkedBy = linkReason(resolvedMatch.packageName, "repo_slug"),
                )
                claimedPackages += resolvedMatch.packageName
            }
        }

        // Layer 5: High-confidence normalized label match (only when unambiguous).
        for (app in prioritizedCatalog) {
            if (app.appKey in result) continue
            val candidates = installed.filter { info ->
                info.packageName !in claimedPackages && labelsMatch(app.name, info.label)
            }
            val resolvedMatch = pickUniqueCandidate(candidates)
            if (resolvedMatch != null) {
                result[app.appKey] = AppBinding(
                    appKey = app.appKey,
                    packageName = resolvedMatch.packageName,
                    installedVersionName = resolvedMatch.versionName,
                    installedVersionCode = resolvedMatch.versionCode,
                    installedSha256 = resolvedMatch.sha256,
                    linkedBy = linkReason(resolvedMatch.packageName, "label"),
                )
                claimedPackages += resolvedMatch.packageName
            }
        }

        return result
    }

    /**
     * Resolves a unique installed match from [candidates]. If both a release package and a
     * `.debug`/`.test` sibling are installed (common for developers), prefers the non-debug build;
     * if still tied and [preferredLastSegment] is supplied, prefers an exact final segment match.
     */
    private fun pickUniqueCandidate(
        candidates: List<InstalledAppInfo>,
        preferredLastSegment: String? = null,
    ): InstalledAppInfo? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]
        val nonDebug = candidates.filterNot { info ->
            val p = info.packageName.lowercase()
            p.endsWith(".debug") || p.endsWith(".test")
        }
        if (nonDebug.size == 1) return nonDebug[0]
        if (!preferredLastSegment.isNullOrBlank()) {
            val pool = if (nonDebug.isNotEmpty()) nonDebug else candidates
            val exactTail = pool.filter { info ->
                alphaNumLower(info.packageName.substringAfterLast('.')) == preferredLastSegment
            }
            if (exactTail.size == 1) return exactTail[0]
        }
        return null
    }

    private val GENERIC_APK_STEMS = setOf(
        "app", "release", "debug", "base", "universal", "arm64", "arm64v8a",
        "armeabi", "armeabiv7a", "signed", "unsigned", "android", "main", "latest",
    )

    internal fun repoMatchesPackage(
        owner: String,
        repo: String,
        packageName: String,
        apkFileStem: String? = null,
    ): Boolean {
        val ownerNorm = alphaNumLower(owner)
        val repoNorm = alphaNumLower(repo)
        if (ownerNorm.length < 3 || repoNorm.length < 3) return false

        val segments = packageName.lowercase()
            .split('.')
            .map { alphaNumLower(it) }
            .filter { it.isNotEmpty() }
        if (segments.size < 2) return false

        val ownerMatched = segments.any { seg ->
            seg == ownerNorm ||
                (ownerNorm.length >= 5 && seg.length >= 5 && (seg.contains(ownerNorm) || ownerNorm.contains(seg)))
        }
        if (!ownerMatched) return false

        val lastSeg = segments.last()
        val stemNorm = apkFileStem
            ?.substringBefore("-v")
            ?.substringBefore("_v")
            ?.let { alphaNumLower(it) }
            ?.takeIf { it.length >= 4 && it !in GENERIC_APK_STEMS }

        return segments.any { it == repoNorm } || (stemNorm != null && lastSeg == stemNorm)
    }

    internal fun labelsMatch(catalogName: String, installedLabel: String): Boolean {
        val c = normalizeLabel(catalogName)
        val l = normalizeLabel(installedLabel)
        if (c.isEmpty() || l.isEmpty()) return false
        if (c == l) return true

        // Fold punctuation & spacing differences (e.g. "AudioReader" vs "Audio Reader", "K-9 Mail" vs "K9 Mail").
        val cf = alphaNumLower(c)
        val lf = alphaNumLower(l)
        if (lf.length >= 4 && cf == lf) return true

        // Match forum titles that append a subtitle or E-Ink/Kompakt qualifier:
        // e.g., "Operator (Beeper alternative...)", "K-9 Mail - Full-featured email client",
        // or "FUTO Keyboard E-ink Optimized" against installed label "Operator" / "K-9 Mail" / "FUTO Keyboard".
        if (l.length >= 4 && c.startsWith(l)) {
            val rest = c.substring(l.length)
            if (rest.startsWith(" -") || rest.startsWith("-") || rest.startsWith(" —") ||
                rest.startsWith(" –") || rest.startsWith(" |") || rest.startsWith(" (") ||
                rest.startsWith(":") ||
                rest.startsWith(" e-ink") || rest.startsWith(" eink") || rest.startsWith(" e ink") ||
                rest.startsWith(" kompakt") || rest.startsWith(" mudita") ||
                rest.startsWith(" for kompakt") || rest.startsWith(" for mudita")
            ) {
                return true
            }
        }
        return false
    }

    private fun normalizeLabel(s: String): String =
        s.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun alphaNumLower(s: String): String = buildString(s.length) {
        for (ch in s) {
            if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
        }
    }

    /**
     * Computes available updates across all bound apps with downgrade protection.
     */
    fun computeUpdates(
        catalog: List<CatalogApp>,
        bindings: Map<String, AppBinding>,
        resolvedReleases: Map<String, ResolvedApk>,
    ): Map<String, UpdateCandidate> {
        val out = LinkedHashMap<String, UpdateCandidate>()
        for (app in catalog) {
            val binding = bindings[app.appKey] ?: continue
            val candidate = checkAppUpdate(app, binding, resolvedReleases[app.appKey])
            if (candidate != null) {
                out[app.appKey] = candidate
            }
        }
        return out
    }

    fun checkAppUpdate(
        app: CatalogApp,
        binding: AppBinding,
        resolved: ResolvedApk?,
    ): UpdateCandidate? {
        // 1. Prefer resolved upstream release (GitHub / F-Droid / Codeberg) when present.
        if (resolved != null) {
            if (binding.ignoredVersion != null && binding.ignoredVersion == resolved.versionName) {
                return null
            }
            // The release's APK is the very file that is installed, whatever its tag is called
            // (e.g. tag "market_20261224" for version 2026.12.24, or a tag ahead of versionName).
            if (binding.installedSha256.isNotBlank() &&
                binding.installedSha256.equals(resolved.sha256, ignoreCase = true)
            ) {
                return null
            }
            if (resolved.versionCode != null && binding.installedVersionCode > 0L) {
                if (resolved.versionCode > binding.installedVersionCode) {
                    return UpdateCandidate(
                        appKey = app.appKey,
                        packageName = binding.packageName,
                        installedVersion = binding.installedVersionName,
                        availableVersion = resolved.versionName,
                        sourceLabel = resolved.sourceLabel,
                        resolved = resolved,
                    )
                }
                return null
            }
            if (VersionCompare.isNewer(resolved.versionName, binding.installedVersionName)) {
                return UpdateCandidate(
                    appKey = app.appKey,
                    packageName = binding.packageName,
                    installedVersion = binding.installedVersionName,
                    availableVersion = resolved.versionName,
                    sourceLabel = resolved.sourceLabel,
                    resolved = resolved,
                )
            }
            // Same-version differing SHA-256 hotfix only when previously installed or SHA-matched
            // from this store (avoids false v1.6.0 -> v1.6.0 prompts on locally built/signed APKs).
            val shaTrusted = binding.linkedBy == "install" || binding.linkedBy == "sha256"
            if (shaTrusted &&
                !resolved.sha256.isNullOrBlank() &&
                binding.installedSha256.isNotBlank() &&
                !resolved.sha256.equals(binding.installedSha256, ignoreCase = true) &&
                VersionCompare.compare(resolved.versionName, binding.installedVersionName) >= 0
            ) {
                return UpdateCandidate(
                    appKey = app.appKey,
                    packageName = binding.packageName,
                    installedVersion = binding.installedVersionName,
                    availableVersion = resolved.versionName,
                    sourceLabel = resolved.sourceLabel,
                    resolved = resolved,
                )
            }
            return null
        }

        // 2. Otherwise inspect catalog listing metadata for direct APKs.
        if (app.source !is InstallSource.DirectApk) return null
        if (binding.ignoredVersion != null && binding.ignoredVersion == app.apkVersion) return null

        val catVer = app.apkVersion
        val instVer = binding.installedVersionName
        val catSha = app.apkChecksum

        val shaTrustedBinding = binding.linkedBy == "install" || binding.linkedBy == "sha256"
        if (!catSha.isNullOrBlank() && binding.installedSha256.isNotBlank()) {
            if (!catSha.equals(binding.installedSha256, ignoreCase = true)) {
                val cmp = if (catVer.isBlank() || instVer.isBlank()) 1 else VersionCompare.compare(catVer, instVer)
                // Only flag a same-version SHA-256 hotfix when the installed app was previously
                // installed or SHA-matched from this catalog (avoids false positives on locally
                // built/custom-signed apps matched by name at the exact same version).
                val shouldUpdate = cmp > 0 || (cmp == 0 && shaTrustedBinding)
                if (shouldUpdate) {
                    return UpdateCandidate(
                        appKey = app.appKey,
                        packageName = binding.packageName,
                        installedVersion = instVer,
                        availableVersion = catVer.ifBlank { "Updated APK" },
                        sourceLabel = if (app.isCurated) "Index" else "Forum",
                        resolved = null,
                    )
                }
            }
            return null
        }

        if (VersionCompare.isNewer(catVer, instVer)) {
            return UpdateCandidate(
                appKey = app.appKey,
                packageName = binding.packageName,
                installedVersion = instVer,
                availableVersion = catVer,
                sourceLabel = if (app.isCurated) "Index" else "Forum",
                resolved = null,
            )
        }
        return null
    }

    /** Maps Android `requestedPermissions` into concise human-readable transparency groups. */
    fun summarizePermissions(permissions: List<String>): PermissionSummary {
        val unique = permissions.distinct()
        val hasInternet = unique.any { it == "android.permission.INTERNET" }
        val groups = LinkedHashSet<String>()
        for (p in unique) {
            when {
                p == "android.permission.INTERNET" -> groups += "Internet"
                p == "android.permission.CAMERA" -> groups += "Camera"
                p.contains("LOCATION") -> groups += "Location"
                p == "android.permission.RECORD_AUDIO" -> groups += "Microphone"
                p.contains("CONTACTS") -> groups += "Contacts"
                p.contains("CALENDAR") -> groups += "Calendar"
                p.contains("BLUETOOTH") -> groups += "Bluetooth"
                p.contains("STORAGE") || p.contains("READ_MEDIA_") || p.contains("MANAGE_EXTERNAL_STORAGE") ->
                    groups += "Storage"
                p.contains("SMS") || p.contains("MMS") || p.contains("CALL_PHONE") || p.contains("READ_PHONE") ->
                    groups += "Phone / SMS"
                p == "android.permission.REQUEST_INSTALL_PACKAGES" -> groups += "Install apps"
                p == "android.permission.QUERY_ALL_PACKAGES" -> groups += "List apps"
                p == "android.permission.SYSTEM_ALERT_WINDOW" -> groups += "Overlay"
                p == "android.permission.NFC" -> groups += "NFC"
                p == "android.permission.BODY_SENSORS" || p == "android.permission.ACTIVITY_RECOGNITION" ->
                    groups += "Sensors"
            }
        }
        return PermissionSummary(
            isOffline = !hasInternet,
            groups = groups.toList(),
            rawCount = unique.size,
        )
    }

    // ---- Android runtime scanning & APK archive inspection ----

    @Suppress("DEPRECATION")
    fun scanInstalledUserApps(context: Context, store: Store): List<InstalledAppInfo> {
        val pm = context.packageManager
        val cachedHashes = store.readApkHashes().toMutableMap()
        var hashesDirty = false

        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        val out = ArrayList<InstalledAppInfo>()
        val seenPackages = HashSet<String>()

        for (pkg in packages) {
            val ai = pkg.applicationInfo ?: continue
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem) continue

            seenPackages += pkg.packageName
            val sourceDir = ai.sourceDir.orEmpty()
            val cached = cachedHashes[pkg.packageName]
            val sha256 = if (cached != null && cached.lastUpdateTime == pkg.lastUpdateTime && cached.sha256.length == 64) {
                cached.sha256
            } else {
                val computed = hashFileSha256(File(sourceDir))
                if (computed.length == 64) {
                    cachedHashes[pkg.packageName] = CachedApkHash(pkg.lastUpdateTime, computed)
                    hashesDirty = true
                }
                computed
            }

            val label = try {
                pm.getApplicationLabel(ai).toString().trim()
            } catch (_: Exception) {
                pkg.packageName
            }
            out += InstalledAppInfo(
                packageName = pkg.packageName,
                label = label,
                versionName = pkg.versionName.orEmpty(),
                versionCode = pkg.longVersionCode,
                sourceDir = sourceDir,
                lastUpdateTime = pkg.lastUpdateTime,
                sha256 = sha256,
                permissions = pkg.requestedPermissions?.toList().orEmpty(),
            )
        }

        // Prune hashes for uninstalled apps.
        val removed = cachedHashes.keys.retainAll(seenPackages)
        if (hashesDirty || removed) {
            store.writeApkHashes(cachedHashes)
        }

        return out.sortedBy { it.label.lowercase() }
    }

    @Suppress("DEPRECATION")
    fun inspectApkFile(context: Context, apkFile: File): ApkArchiveInfo? {
        if (!apkFile.exists() || apkFile.length() <= 0L) return null
        val info = context.packageManager.getPackageArchiveInfo(
            apkFile.absolutePath,
            PackageManager.GET_PERMISSIONS,
        ) ?: return null
        return ApkArchiveInfo(
            packageName = info.packageName.orEmpty(),
            versionName = info.versionName.orEmpty(),
            versionCode = info.longVersionCode,
            permissions = info.requestedPermissions?.toList().orEmpty(),
        )
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (_: Exception) {
        false
    }

    fun hashFileSha256(file: File): String = try {
        if (!file.exists() || !file.canRead()) {
            ""
        } else {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest().toHex()
        }
    } catch (_: Exception) {
        ""
    }
}
