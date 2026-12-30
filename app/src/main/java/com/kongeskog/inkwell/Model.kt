package com.kongeskog.inkwell

import java.net.URI

/** Deterministic classification of an app's download/source URL. */
sealed interface InstallSource {
    data class DirectApk(
        val url: String,
        val githubRepo: String? = null,
        val codebergRepo: String? = null,
        val fdroidPackageId: String? = null,
    ) : InstallSource

    data class GitHubRelease(
        val owner: String,
        val repo: String,
        val tagHint: String? = null,
    ) : InstallSource {
        val repoSlug: String get() = "$owner/$repo"
    }

    data class FDroidPackage(val packageId: String) : InstallSource

    data class CodebergRelease(
        val owner: String,
        val repo: String,
        val tagHint: String? = null,
    ) : InstallSource {
        val repoSlug: String get() = "$owner/$repo"
    }

    data class ExternalWeb(
        val url: String,
        val playPackageId: String? = null,
    ) : InstallSource

    val installableDirectly: Boolean
        get() = this !is ExternalWeb

    val isOpenSource: Boolean
        get() = when (this) {
            is GitHubRelease, is FDroidPackage, is CodebergRelease -> true
            is DirectApk -> githubRepo != null || codebergRepo != null || fdroidPackageId != null
            is ExternalWeb -> false
        }

    val githubRepoSlug: String?
        get() = when (this) {
            is GitHubRelease -> repoSlug
            is DirectApk -> githubRepo
            else -> null
        }

    val codebergRepoSlug: String?
        get() = when (this) {
            is CodebergRelease -> repoSlug
            is DirectApk -> codebergRepo
            else -> null
        }

    val knownPackageId: String?
        get() = when (this) {
            is FDroidPackage -> packageId
            is DirectApk -> fdroidPackageId
            is ExternalWeb -> playPackageId
            else -> null
        }

    val hostLabel: String
        get() = when (this) {
            is GitHubRelease -> "github.com/$owner/$repo"
            is CodebergRelease -> "codeberg.org/$owner/$repo"
            is FDroidPackage -> "f-droid.org ($packageId)"
            is DirectApk -> when {
                githubRepo != null -> "github.com/$githubRepo"
                codebergRepo != null -> "codeberg.org/$codebergRepo"
                fdroidPackageId != null -> "f-droid.org ($fdroidPackageId)"
                else -> extractHost(url)
            }
            is ExternalWeb -> extractHost(url)
        }
}

private fun extractHost(url: String): String = try {
    URI(url).host?.removePrefix("www.")?.ifBlank { url } ?: url
} catch (_: Exception) {
    url
}

/** Unified app listing (from Mudita Forum catalog or user-added custom GitHub repo). */
data class CatalogApp(
    val appKey: String,
    val topicId: Int?,
    val reviewId: Int?,
    val slug: String,
    val name: String,
    val category: String,
    val apkLink: String,
    val apkVersion: String,
    val apkChecksum: String?,
    val description: String,
    val knownIssues: String,
    val screenshotUrls: List<String>,
    val iconUrl: String?,
    val inkappsUrl: String?,
    val username: String,
    val authorRating: Int?,
    val communityAverage: Double?,
    val communityPlainAverage: Double?,
    val communityCount: Int,
    val authorIsDeveloper: Boolean,
    val mmdDedicated: Boolean,
    val views: Int,
    val postsCount: Int,
    val likeCount: Int,
    val createdAt: String,
    val updatedAt: String,
    val versionUpdatedAt: String?,
    val lastAccessDate: String?,
    val isCustom: Boolean = false,
    val isCurated: Boolean = false,
    val packageNameHint: String? = null,
    val homepageUrl: String? = null,
    val upstreamRelease: ResolvedApk? = null,
) {
    val source: InstallSource get() = Resolver.classify(apkLink)

    /** Pre-resolved upstream release from the catalog index usable under [checkGithubDirectly]. */
    fun usableUpstreamRelease(checkGithubDirectly: Boolean): ResolvedApk? {
        val rel = upstreamRelease ?: return null
        return when (source) {
            is InstallSource.DirectApk -> if (checkGithubDirectly) rel else null
            is InstallSource.GitHubRelease,
            is InstallSource.FDroidPackage,
            is InstallSource.CodebergRelease,
            -> rel
            is InstallSource.ExternalWeb -> null
        }
    }

    val forumUrl: String?
        get() = topicId?.let { id ->
            val s = slug.ifBlank { "topic" }
            "https://forum.mudita.com/t/$s/$id"
        }

    val effectiveRating: Double?
        get() = communityAverage ?: communityPlainAverage ?: authorRating?.toDouble()

    val displayCategory: String
        get() = CategoryMeta.displayName(category)

    val isOnInkApps: Boolean
        get() = !inkappsUrl.isNullOrBlank()
}

/** Verification status attached to a forum topic's APK link. */
data class TopicVerification(
    val availabilityStatus: String,
    val consistencyStatus: String,
    val linkType: String,
    val lastCheckedAt: String?,
    val availabilityDescription: String,
    val consistencyDescription: String,
)

/** A single post from a community app forum topic. */
data class ReviewPost(
    val id: Int,
    val postNumber: Int,
    val username: String,
    val createdAt: String,
    val body: String,
    val reviewedVersion: String?,
    val rating: Int?,
    val isAuthorReview: Boolean,
    val isUpdateLog: Boolean,
)

/** On-demand topic detail fetched from /t/<topicId>.json. */
data class TopicDetail(
    val topicId: Int,
    val verification: TopicVerification?,
    val posts: List<ReviewPost>,
    val streamIds: List<Int>,
    val description: String = "",
    val knownIssues: String = "",
)

/** On-device cache of listing prose fetched directly from forum.mudita.com/t/<topicId>.json. */
data class CachedTopicText(
    val description: String,
    val knownIssues: String,
)

/** A concrete downloadable APK resolved from a direct URL, GitHub, F-Droid, or Codeberg. */
data class ResolvedApk(
    val downloadUrl: String,
    val versionName: String,
    val versionCode: Long? = null,
    val sha256: String? = null,
    val sizeBytes: Long? = null,
    val releaseNotes: String = "",
    val sourceLabel: String,
    val packageNameHint: String? = null,
    val assetName: String? = null,
)

/** Binding between a catalog app (forum or custom) and an installed Android package. */
data class AppBinding(
    val appKey: String,
    val packageName: String,
    val installedVersionName: String,
    val installedVersionCode: Long,
    val installedSha256: String,
    val linkedBy: String, // "install" | "sha256" | "fdroid_id" | "play_id" | "label" | "manual"
    val ignoredVersion: String? = null,
) {
    val installedIcon: InstalledIcon get() = InstalledIcon(packageName, installedVersionCode)
}

/** Pure model representing a locally installed user app. */
data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val sourceDir: String,
    val lastUpdateTime: Long,
    val sha256: String,
    val permissions: List<String>,
)

/** Detected update for a bound installed app. */
data class UpdateCandidate(
    val appKey: String,
    val packageName: String,
    val installedVersion: String,
    val availableVersion: String,
    val sourceLabel: String,
    val resolved: ResolvedApk? = null,
)

/** Upstream provider for user-added custom update sources. */
enum class CustomSourceType(val id: String, val label: String) {
    GITHUB("github", "GitHub"),
    FDROID("fdroid", "F-Droid"),
    CODEBERG("codeberg", "Codeberg");

    companion object {
        fun fromId(raw: String?): CustomSourceType =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: GITHUB
    }
}

/** User-added custom repository or F-Droid package (Obtainium-lite). */
data class CustomRepo(
    val owner: String,
    val repo: String,
    val addedAt: Long,
    val sourceType: CustomSourceType = CustomSourceType.GITHUB,
    val fdroidPackageId: String? = null,
    val displayName: String? = null,
) {
    val slug: String
        get() = when (sourceType) {
            CustomSourceType.FDROID -> fdroidPackageId?.trim().orEmpty().ifBlank { repo }
            CustomSourceType.GITHUB, CustomSourceType.CODEBERG -> "$owner/$repo"
        }

    val appKey: String
        get() = when (sourceType) {
            CustomSourceType.GITHUB -> "custom:${owner.lowercase()}/${repo.lowercase()}"
            CustomSourceType.FDROID -> "custom:fdroid:${slug.lowercase()}"
            CustomSourceType.CODEBERG -> "custom:codeberg:${owner.lowercase()}/${repo.lowercase()}"
        }

    val effectiveName: String
        get() = displayName?.trim()?.ifBlank { null } ?: when (sourceType) {
            CustomSourceType.FDROID -> slug
            CustomSourceType.GITHUB, CustomSourceType.CODEBERG -> repo
        }

    val apkLink: String
        get() = when (sourceType) {
            CustomSourceType.GITHUB -> "https://github.com/$owner/$repo/releases"
            CustomSourceType.FDROID -> "https://f-droid.org/packages/$slug/"
            CustomSourceType.CODEBERG -> "https://codeberg.org/$owner/$repo/releases"
        }

    val homepageUrl: String
        get() = when (sourceType) {
            CustomSourceType.GITHUB -> "https://github.com/$owner/$repo"
            CustomSourceType.FDROID -> "https://f-droid.org/packages/$slug/"
            CustomSourceType.CODEBERG -> "https://codeberg.org/$owner/$repo"
        }

    val hostSubtitle: String
        get() = when (sourceType) {
            CustomSourceType.GITHUB -> "github.com/$owner/$repo"
            CustomSourceType.FDROID -> "f-droid.org ($slug)"
            CustomSourceType.CODEBERG -> "codeberg.org/$owner/$repo"
        }
}

/** Local app preferences. */
data class AppSettings(
    val githubToken: String = "",
    val checkGithubDirectly: Boolean = true,
    val autoUpdate: Boolean = false,
    val deleteApkAfterInstall: Boolean = true,
    val showIconsInBrowse: Boolean = true,
    val useGitHubIndex: Boolean = true,
    val catalogIndexUrl: String = IndexApi.DEFAULT_INDEX_URL,
)

enum class SortOption(val label: String) {
    RECENTLY_UPDATED("Recently updated"),
    TOP_RATED("Top rated"),
    MOST_RATED("Most rated"),
    MOST_VIEWED("Most viewed"),
    NAME_AZ("A–Z"),
}

enum class InkAppsFilter(val label: String) {
    ALL("All"),
    ONLY_INKAPPS("On InkApps"),
    NOT_INKAPPS("Not on InkApps"),
}

data class BrowseFilter(
    val mmdOnly: Boolean = false,
    val directOnly: Boolean = false,
    val ossOnly: Boolean = false,
    val inkAppsFilter: InkAppsFilter = InkAppsFilter.ALL,
    val sort: SortOption = SortOption.RECENTLY_UPDATED,
) {
    val hasActiveToggle: Boolean
        get() = mmdOnly || directOnly || ossOnly || inkAppsFilter != InkAppsFilter.ALL
    val isNonDefault: Boolean get() = hasActiveToggle || sort != SortOption.RECENTLY_UPDATED
}

/** Canonical category labels & ordering matching forum.mudita.com categories + Custom. */
object CategoryMeta {
    val orderedKeys = listOf(
        "utilities",
        "communication",
        "productivity",
        "music",
        "navigation",
        "health",
        "news",
        "weather",
        "education",
        "entertainment",
        "finance",
        "tools",
        "other",
        "custom",
    )

    fun displayName(raw: String): String = when (raw.trim().lowercase()) {
        "utilities" -> "Utilities"
        "communication" -> "Communication"
        "productivity" -> "Productivity"
        "music" -> "Music"
        "navigation" -> "Navigation"
        "health" -> "Health"
        "news" -> "News"
        "weather" -> "Weather"
        "education" -> "Education"
        "entertainment" -> "Entertainment"
        "finance" -> "Finance"
        "tools" -> "Tools"
        "other", "" -> "Other"
        "custom" -> "Custom"
        else -> raw.trim().replaceFirstChar { it.uppercase() }
    }
}
