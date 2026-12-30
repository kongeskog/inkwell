package com.kongeskog.inkwell

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

data class ParsedCatalogIndex(
    val schemaVersion: Int,
    val generatedAt: String?,
    val forumSyncedAt: String?,
    val forumSyncStatus: String?,
    val source: String?,
    val apps: List<CatalogApp>,
    val upstreamSyncedAt: String? = null,
)

/**
 * Fetches and parses the GitHub-maintained InkWell catalog index (`index.json`),
 * which mirrors Mudita Forum Community Apps daily and merges curated extra apps.
 * Uses ETag caching (`If-None-Match`) so unchanged refreshes cost almost zero bandwidth.
 */
object IndexApi {
    const val DEFAULT_INDEX_URL = "https://raw.githubusercontent.com/kongeskog/inkwell/catalog/index.json"
    const val UPSTREAM_FRESHNESS_MAX_AGE_MS = 36L * 60L * 60L * 1000L

    /**
     * Returns true when [timestampIso] parses cleanly and is within [maxAgeMs] of [nowMillis].
     * Used to decide whether catalog-pre-resolved `upstreamRelease` entries are fresh enough to
     * satisfy update checks without burning on-device `api.github.com` quota.
     */
    fun isUpstreamFresh(
        timestampIso: String?,
        nowMillis: Long = System.currentTimeMillis(),
        maxAgeMs: Long = UPSTREAM_FRESHNESS_MAX_AGE_MS,
    ): Boolean {
        val raw = timestampIso?.trim().orEmpty()
        if (raw.isEmpty()) return false
        return try {
            val epochMs = Instant.parse(raw).toEpochMilli()
            val age = nowMillis - epochMs
            age <= maxAgeMs && age >= -5L * 60L * 1000L
        } catch (_: Exception) {
            false
        }
    }

    fun fetchIndex(url: String, etagStore: EtagStore): ParsedCatalogIndex {
        val cleanUrl = url.trim().ifBlank { DEFAULT_INDEX_URL }
        val cached = etagStore.get(cleanUrl)
        val resp = Net.get(
            url = cleanUrl,
            headers = mapOf("Accept" to "application/json"),
            etag = cached?.etag,
        )
        val body = if (resp.code == 304 && cached != null && cached.body.isNotBlank()) {
            cached.body
        } else {
            etagStore.put(cleanUrl, resp.etag, resp.body)
            resp.body
        }
        return parseIndex(body)
    }

    /** Pure JSON parser for `index.json` (unit-tested on JVM). */
    fun parseIndex(json: String): ParsedCatalogIndex {
        val root = JSONObject(json)
        val schemaVersion = root.optInt("schema_version", 1)
        val generatedAt = root.optNonBlankAny("generated_at", "generatedAt")
        val forumSyncedAt = root.optNonBlankAny("forum_synced_at", "forumSyncedAt")
        val upstreamSyncedAt = root.optNonBlankAny("upstream_synced_at", "upstreamSyncedAt")
        val forumSyncStatus = root.optNonBlankAny("forum_sync_status", "forumSyncStatus")
        val source = root.optNonBlankAny("source")

        val arr = root.optJSONArray("apps") ?: JSONArray()
        val apps = ArrayList<CatalogApp>(arr.length())
        val seenKeys = HashSet<String>(arr.length())

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val topicId = o.optIntOrNullAny("topicId", "topic_id")
            val rawKey = o.optNonBlankAny("appKey", "app_key")
                ?: topicId?.let { "forum:$it" }
                ?: o.optNonBlankAny("id")?.let { "curated:$it" }
                ?: continue
            if (!seenKeys.add(rawKey)) continue

            val name = o.optNonBlankAny("name", "app_name") ?: continue
            val shots = ArrayList<String>()
            val sArr = o.optJSONArray("screenshotUrls") ?: o.optJSONArray("screenshot_urls")
            if (sArr != null) {
                for (j in 0 until sArr.length()) {
                    val u = sArr.optString(j, "").trim()
                    if (u.isNotEmpty()) shots += u
                }
            }

            val sourceOrigin = o.optNonBlankAny("sourceOrigin", "source_origin")
            val isCurated = o.optBooleanAny("isCurated", "is_curated", default = false) ||
                sourceOrigin.equals("curated", ignoreCase = true) ||
                rawKey.startsWith("curated:")
            val liveForumText = o.optBooleanAny("liveForumText", "live_forum_text", default = false)

            apps += CatalogApp(
                appKey = rawKey,
                topicId = topicId,
                reviewId = o.optIntOrNullAny("reviewId", "review_id"),
                slug = o.optNonBlankAny("slug") ?: "",
                name = name,
                category = (o.optNonBlankAny("category", "app_category") ?: "other").lowercase(),
                apkLink = o.optNonBlankAny("apkLink", "apk_link") ?: "",
                apkVersion = o.optNonBlankAny("apkVersion", "apk_version") ?: "",
                apkChecksum = normalizeIndexChecksum(o.optNonBlankAny("apkChecksum", "apk_checksum")),
                description = if (liveForumText) "" else (o.optNonBlankAny("description", "app_description") ?: ""),
                knownIssues = if (liveForumText) "" else (o.optNonBlankAny("knownIssues", "known_issues") ?: ""),
                screenshotUrls = shots,
                iconUrl = o.optNonBlankAny("iconUrl", "icon_url"),
                inkappsUrl = o.optNonBlankAny("inkappsUrl", "inkapps_url"),
                username = o.optNonBlankAny("username") ?: "",
                authorRating = o.optIntOrNullAny("authorRating", "author_rating"),
                communityAverage = o.optDoubleOrNullAny("communityAverage", "community_average"),
                communityPlainAverage = o.optDoubleOrNullAny("communityPlainAverage", "community_plain_average"),
                communityCount = o.optIntOrNullAny("communityCount", "community_count") ?: 0,
                authorIsDeveloper = o.optBooleanAny("authorIsDeveloper", "author_is_developer", default = false),
                mmdDedicated = o.optBooleanAny("mmdDedicated", "mmd_dedicated", default = false),
                views = o.optIntOrNullAny("views") ?: 0,
                postsCount = o.optIntOrNullAny("postsCount", "posts_count") ?: 0,
                likeCount = o.optIntOrNullAny("likeCount", "like_count") ?: 0,
                createdAt = o.optNonBlankAny("createdAt", "created_at") ?: "",
                updatedAt = o.optNonBlankAny("updatedAt", "updated_at") ?: "",
                versionUpdatedAt = o.optNonBlankAny("versionUpdatedAt", "version_updated_at"),
                lastAccessDate = o.optNonBlankAny("lastAccessDate", "last_access_date"),
                isCustom = false,
                isCurated = isCurated,
                packageNameHint = o.optNonBlankAny("packageNameHint", "package_name_hint", "package_name"),
                homepageUrl = o.optNonBlankAny("homepageUrl", "homepage_url"),
                upstreamRelease = parseUpstreamRelease(
                    o.optJSONObject("upstreamRelease") ?: o.optJSONObject("upstream_release"),
                ),
            )
        }

        return ParsedCatalogIndex(
            schemaVersion = schemaVersion,
            generatedAt = generatedAt,
            forumSyncedAt = forumSyncedAt,
            forumSyncStatus = forumSyncStatus,
            source = source,
            apps = apps,
            upstreamSyncedAt = upstreamSyncedAt,
        )
    }

    private fun parseUpstreamRelease(o: JSONObject?): ResolvedApk? {
        if (o == null) return null
        val downloadUrl = o.optNonBlankAny("downloadUrl", "download_url") ?: return null
        val versionName = o.optNonBlankAny("versionName", "version_name") ?: return null
        val sourceLabel = o.optNonBlankAny("sourceLabel", "source_label") ?: "Index"
        return ResolvedApk(
            downloadUrl = downloadUrl,
            versionName = versionName,
            versionCode = o.optLongOrNullAny("versionCode", "version_code"),
            sha256 = normalizeIndexChecksum(o.optNonBlankAny("sha256", "apk_checksum")),
            sizeBytes = o.optLongOrNullAny("sizeBytes", "size_bytes"),
            releaseNotes = "",
            sourceLabel = sourceLabel,
            packageNameHint = o.optNonBlankAny("packageNameHint", "package_name_hint"),
            assetName = o.optNonBlankAny("assetName", "asset_name"),
        )
    }

    private fun normalizeIndexChecksum(raw: String?): String? {
        val s = raw?.trim()?.lowercase()?.removePrefix("sha256:") ?: return null
        return if (s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }) s else null
    }
}

private fun JSONObject.optNonBlankAny(vararg keys: String): String? {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val v = optString(k, "").trim()
            if (v.isNotEmpty()) return v
        }
    }
    return null
}

private fun JSONObject.optIntOrNullAny(vararg keys: String): Int? {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val raw = opt(k) ?: continue
            val parsed = when (raw) {
                is Number -> raw.toInt()
                is String -> raw.toIntOrNull()
                else -> null
            }
            if (parsed != null) return parsed
        }
    }
    return null
}

private fun JSONObject.optLongOrNullAny(vararg keys: String): Long? {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val raw = opt(k) ?: continue
            val parsed = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull()
                else -> null
            }
            if (parsed != null && parsed > 0L) return parsed
        }
    }
    return null
}

private fun JSONObject.optDoubleOrNullAny(vararg keys: String): Double? {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val v = optDouble(k, Double.NaN)
            if (!v.isNaN()) return v
        }
    }
    return null
}

private fun JSONObject.optBooleanAny(vararg keys: String, default: Boolean): Boolean {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            return optBoolean(k, default)
        }
    }
    return default
}
