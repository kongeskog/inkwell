package com.kongeskog.inkwell

import org.json.JSONArray
import org.json.JSONObject

/**
 * Public unauthenticated client and parser for forum.mudita.com Community Apps:
 * - Category 28 topic list: /c/sideloaded-apps-ranking/28.json?order=created&page=N
 * - Reviews catalog (0-indexed): /sideloaded-apps/reviews.json?page=N
 * - On-demand topic details & community reviews: /t/<topicId>.json and /t/<topicId>/posts.json
 */
object ForumApi {
    private const val BASE = "https://forum.mudita.com"
    private const val MAX_CAT_PAGES = 30
    private const val MAX_REVIEW_PAGES = 50

    data class CategoryTopic(
        val id: Int,
        val slug: String,
        val title: String,
        val views: Int,
        val postsCount: Int,
        val likeCount: Int,
        val createdAt: String,
        val lastPostedAt: String?,
        val bumpedAt: String?,
        val apkAppName: String?,
        val apkAppCategory: String?,
        val apkCommunityAverage: Double?,
        val apkCommunityPlainAverage: Double?,
        val apkCommunityCount: Int?,
        val apkAuthorIsDeveloper: Boolean,
        val apkMmdDedicated: Boolean,
        val apkIconUrl: String?,
        val apkInkappsUrl: String?,
        val apkLastAccessDate: String?,
        val apkVersionUpdatedAt: String?,
    )

    data class CategoryPage(
        val topics: List<CategoryTopic>,
        val moreTopicsUrl: String?,
    )

    data class RawReview(
        val id: Int,
        val topicId: Int,
        val username: String,
        val appName: String,
        val appCategory: String,
        val apkLink: String,
        val apkVersion: String,
        val authorRating: Int?,
        val appDescription: String,
        val knownIssues: String,
        val screenshotUrls: List<String>,
        val apkChecksum: String?,
        val lastAccessDate: String?,
        val communityAverage: Double?,
        val communityCount: Int,
        val authorIsDeveloper: Boolean,
        val mmdDedicated: Boolean,
        val iconUrl: String?,
        val inkappsUrl: String?,
        val createdAt: String,
        val updatedAt: String,
    )

    data class ReviewsPage(
        val reviews: List<RawReview>,
        val totalCount: Int,
    )

    /** Fetches live Category 28 topics and reviews.json, then joins & filters out dead/deleted topics. */
    fun fetchCatalog(onProgress: (String) -> Unit = {}): List<CatalogApp> {
        val topics = ArrayList<CategoryTopic>()
        var catPage = 0
        while (catPage < MAX_CAT_PAGES) {
            onProgress("Loading topics (page ${catPage + 1})…")
            val url = "$BASE/c/sideloaded-apps-ranking/28.json?order=created&page=$catPage"
            val resp = Net.get(url)
            val parsed = parseCategoryPage(resp.body)
            if (parsed.topics.isEmpty()) break
            topics.addAll(parsed.topics)
            if (parsed.moreTopicsUrl.isNullOrBlank()) break
            catPage++
        }

        val reviews = ArrayList<RawReview>()
        var revPage = 0
        while (revPage < MAX_REVIEW_PAGES) {
            onProgress("Loading catalog (${reviews.size} apps)…")
            val url = "$BASE/sideloaded-apps/reviews.json?page=$revPage"
            val resp = Net.get(url)
            val parsed = parseReviewsPage(resp.body)
            if (parsed.reviews.isEmpty()) break
            reviews.addAll(parsed.reviews)
            if (parsed.totalCount > 0 && reviews.size >= parsed.totalCount) break
            revPage++
        }

        return joinCatalog(topics, reviews)
    }

    fun fetchTopicDetail(topicId: Int): TopicDetail {
        val resp = Net.get("$BASE/t/$topicId.json")
        return parseTopicDetail(resp.body)
    }

    fun fetchPostsBatch(topicId: Int, postIds: List<Int>): List<ReviewPost> {
        if (postIds.isEmpty()) return emptyList()
        val qs = postIds.joinToString("&") { "post_ids[]=$it" }
        val resp = Net.get("$BASE/t/$topicId/posts.json?$qs")
        return parsePostsBatch(resp.body)
    }

    // ---- Pure parsers (unit-tested on JVM) ----

    fun parseCategoryPage(json: String): CategoryPage {
        val root = JSONObject(json)
        val tl = root.optJSONObject("topic_list") ?: return CategoryPage(emptyList(), null)
        val more = tl.optNonBlank("more_topics_url")
        val arr = tl.optJSONArray("topics") ?: return CategoryPage(emptyList(), more)
        val topics = ArrayList<CategoryTopic>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("id", -1)
            if (id <= 0) continue
            topics += CategoryTopic(
                id = id,
                slug = o.optString("slug", ""),
                title = o.optString("title", ""),
                views = o.optInt("views", 0),
                postsCount = o.optInt("posts_count", 0),
                likeCount = o.optInt("like_count", 0),
                createdAt = o.optString("created_at", ""),
                lastPostedAt = o.optNonBlank("last_posted_at"),
                bumpedAt = o.optNonBlank("bumped_at"),
                apkAppName = o.optNonBlank("apk_app_name"),
                apkAppCategory = o.optNonBlank("apk_app_category"),
                apkCommunityAverage = o.optDoubleOrNull("apk_community_average"),
                apkCommunityPlainAverage = o.optDoubleOrNull("apk_community_plain_average"),
                apkCommunityCount = o.optIntOrNull("apk_community_count"),
                apkAuthorIsDeveloper = o.optBoolean("apk_author_is_developer", false),
                apkMmdDedicated = o.optBoolean("apk_mmd_dedicated", false),
                apkIconUrl = o.optNonBlank("apk_icon_url"),
                apkInkappsUrl = o.optNonBlank("apk_inkapps_url"),
                apkLastAccessDate = o.optNonBlank("apk_last_access_date"),
                apkVersionUpdatedAt = o.optNonBlank("apk_version_updated_at"),
            )
        }
        return CategoryPage(topics, more)
    }

    fun parseReviewsPage(json: String): ReviewsPage {
        val root = JSONObject(json)
        val total = root.optInt("total_count", 0)
        val arr = root.optJSONArray("reviews") ?: return ReviewsPage(emptyList(), total)
        val out = ArrayList<RawReview>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val topicId = o.optInt("topic_id", -1)
            if (topicId <= 0) continue
            val screenshots = ArrayList<String>()
            val sArr = o.optJSONArray("screenshot_urls")
            if (sArr != null) {
                for (j in 0 until sArr.length()) {
                    val u = sArr.optString(j, "").trim()
                    if (u.isNotEmpty()) screenshots += u
                }
            }
            out += RawReview(
                id = o.optInt("id", 0),
                topicId = topicId,
                username = o.optString("username", ""),
                appName = o.optString("app_name", "").trim(),
                appCategory = o.optString("app_category", "").trim().lowercase().ifBlank { "other" },
                apkLink = o.optString("apk_link", "").trim(),
                apkVersion = o.optString("apk_version", "").trim(),
                authorRating = o.optIntOrNull("author_rating"),
                appDescription = o.optString("app_description", "").trim(),
                knownIssues = o.optString("known_issues", "").trim(),
                screenshotUrls = screenshots,
                apkChecksum = normalizeChecksum(o.optNonBlank("apk_checksum")),
                lastAccessDate = o.optNonBlank("last_access_date"),
                communityAverage = o.optDoubleOrNull("community_average"),
                communityCount = o.optInt("community_count", 0),
                authorIsDeveloper = o.optBoolean("author_is_developer", false),
                mmdDedicated = o.optBoolean("mmd_dedicated", false),
                iconUrl = o.optNonBlank("icon_url"),
                inkappsUrl = o.optNonBlank("inkapps_url"),
                createdAt = o.optString("created_at", ""),
                updatedAt = o.optString("updated_at", ""),
            )
        }
        return ReviewsPage(out, total)
    }

    /**
     * Inner-joins reviews with live Category 28 topics on `topicId`.
     * Reviews belonging to deleted forum topics (missing from Category 28) are excluded.
     */
    fun joinCatalog(topics: List<CategoryTopic>, reviews: List<RawReview>): List<CatalogApp> {
        val topicById = topics.associateBy { it.id }
        val deduped = LinkedHashMap<Int, RawReview>()
        for (rev in reviews) {
            if (rev.topicId !in topicById) continue
            val existing = deduped[rev.topicId]
            if (existing == null || rev.updatedAt >= existing.updatedAt) {
                deduped[rev.topicId] = rev
            }
        }
        return deduped.values.map { r ->
            val t = topicById.getValue(r.topicId)
            CatalogApp(
                appKey = "forum:${r.topicId}",
                topicId = r.topicId,
                reviewId = r.id,
                slug = t.slug,
                name = r.appName.ifBlank { t.apkAppName ?: t.title },
                category = r.appCategory.ifBlank { t.apkAppCategory?.lowercase() ?: "other" },
                apkLink = r.apkLink,
                apkVersion = r.apkVersion,
                apkChecksum = r.apkChecksum,
                description = r.appDescription,
                knownIssues = r.knownIssues,
                screenshotUrls = r.screenshotUrls,
                iconUrl = r.iconUrl ?: t.apkIconUrl,
                inkappsUrl = r.inkappsUrl ?: t.apkInkappsUrl,
                username = r.username,
                authorRating = r.authorRating,
                communityAverage = r.communityAverage ?: t.apkCommunityAverage,
                communityPlainAverage = t.apkCommunityPlainAverage,
                communityCount = maxOf(r.communityCount, t.apkCommunityCount ?: 0),
                authorIsDeveloper = r.authorIsDeveloper || t.apkAuthorIsDeveloper,
                mmdDedicated = r.mmdDedicated || t.apkMmdDedicated,
                views = t.views,
                postsCount = t.postsCount,
                likeCount = t.likeCount,
                createdAt = r.createdAt.ifBlank { t.createdAt },
                updatedAt = listOfNotNull(
                    r.updatedAt.ifBlank { null },
                    t.bumpedAt,
                    t.lastPostedAt,
                    t.apkVersionUpdatedAt,
                    t.createdAt.ifBlank { null },
                ).maxOrNull().orEmpty(),
                versionUpdatedAt = t.apkVersionUpdatedAt,
                lastAccessDate = r.lastAccessDate ?: t.apkLastAccessDate,
                isCustom = false,
            )
        }
    }

    fun parseTopicDetail(json: String): TopicDetail {
        val root = JSONObject(json)
        val topicId = root.optInt("id", 0)
        val verObj = root.optJSONObject("apk_verification")
        val verification = if (verObj != null) {
            TopicVerification(
                availabilityStatus = verObj.optString("availability_status", "unknown"),
                consistencyStatus = verObj.optString("consistency_status", "unknown"),
                linkType = verObj.optString("link_type", ""),
                lastCheckedAt = verObj.optNonBlank("last_checked_at"),
                availabilityDescription = verObj.optString("availability_description", ""),
                consistencyDescription = verObj.optString("consistency_description", ""),
            )
        } else {
            null
        }

        val revObj = root.optJSONObject("apk_review")
        val description = revObj?.optNonBlank("app_description").orEmpty()
        val knownIssues = revObj?.optNonBlank("known_issues").orEmpty()

        val ps = root.optJSONObject("post_stream")
        val streamIds = ArrayList<Int>()
        val sArr = ps?.optJSONArray("stream")
        if (sArr != null) {
            for (i in 0 until sArr.length()) {
                val id = sArr.optInt(i, -1)
                if (id > 0) streamIds += id
            }
        }
        val posts = parsePostsArray(ps?.optJSONArray("posts"))
        return TopicDetail(
            topicId = topicId,
            verification = verification,
            posts = posts,
            streamIds = streamIds,
            description = description,
            knownIssues = knownIssues,
        )
    }

    fun parsePostsBatch(json: String): List<ReviewPost> {
        val root = JSONObject(json)
        val arr = root.optJSONObject("post_stream")?.optJSONArray("posts")
        return parsePostsArray(arr)
    }

    private fun parsePostsArray(arr: JSONArray?): List<ReviewPost> {
        if (arr == null) return emptyList()
        val out = ArrayList<ReviewPost>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val cooked = o.optString("cooked", "")
            val parsed = parseCookedPost(cooked)
            out += ReviewPost(
                id = o.optInt("id", 0),
                postNumber = o.optInt("post_number", 0),
                username = o.optString("username", ""),
                createdAt = o.optString("created_at", ""),
                body = parsed.body,
                reviewedVersion = parsed.reviewedVersion,
                rating = parsed.rating,
                isAuthorReview = parsed.isAuthorReview,
                isUpdateLog = parsed.isUpdateLog,
            )
        }
        return out
    }

    data class ParsedCooked(
        val body: String,
        val reviewedVersion: String?,
        val rating: Int?,
        val isAuthorReview: Boolean,
        val isUpdateLog: Boolean,
    )

    private val LEADING_BLOCKQUOTE_RE = Regex("^\\s*<blockquote>([\\s\\S]*?)</blockquote>\\s*", RegexOption.IGNORE_CASE)
    private val VERSION_RE = Regex("Review for version\\s+([^<\\n]+)", RegexOption.IGNORE_CASE)
    private val RATING_LINE_RE = Regex("(User|Author[’']s)\\s+rating:\\s*([★☆]+)", RegexOption.IGNORE_CASE)

    fun parseCookedPost(cooked: String): ParsedCooked {
        var remaining = cooked
        var reviewedVersion: String? = null
        var rating: Int? = null
        var isAuthorReview = false
        var isUpdateLog = false

        val bq = LEADING_BLOCKQUOTE_RE.find(cooked)
        if (bq != null) {
            val inner = bq.groupValues[1]
            val plainInner = htmlToPlainText(inner)
            if (plainInner.contains("Review updated by", ignoreCase = true)) {
                isUpdateLog = true
                // Keep the readable summary of what changed as the body for update logs.
                val cleanUpdate = plainInner.replace(Regex("\\s*View current review\\s*$", RegexOption.IGNORE_CASE), "").trim()
                return ParsedCooked(cleanUpdate, null, null, isAuthorReview = false, isUpdateLog = true)
            }
            val verMatch = VERSION_RE.find(plainInner)
            val rateMatch = RATING_LINE_RE.find(plainInner)
            if (verMatch != null || rateMatch != null) {
                reviewedVersion = verMatch?.groupValues?.get(1)?.trim()
                if (rateMatch != null) {
                    isAuthorReview = rateMatch.groupValues[1].startsWith("Author", ignoreCase = true)
                    val stars = rateMatch.groupValues[2].count { it == '★' }
                    if (stars in 1..5) rating = stars
                }
                remaining = cooked.substring(bq.range.last + 1)
            }
        }

        return ParsedCooked(
            body = htmlToPlainText(remaining),
            reviewedVersion = reviewedVersion,
            rating = rating,
            isAuthorReview = isAuthorReview,
            isUpdateLog = isUpdateLog,
        )
    }

    fun htmlToPlainText(html: String): String {
        if (html.isBlank()) return ""
        var s = html
        // Remove lightbox metadata blocks & invisible anchor tags cleanly.
        s = s.replace(Regex("<div class=\"meta\"[\\s\\S]*?</div>", RegexOption.IGNORE_CASE), "")
        // Drop emoji / inline images cleanly.
        s = s.replace(Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE), "")
        // Preserve line breaks & list bullets.
        s = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\n\n")
        s = s.replace(Regex("</h[1-6]\\s*>", RegexOption.IGNORE_CASE), "\n\n")
        s = s.replace(Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE), "• ")
        s = s.replace(Regex("</li\\s*>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("</blockquote\\s*>", RegexOption.IGNORE_CASE), "\n\n")
        s = s.replace(Regex("<[^>]+>"), "")
        s = decodeHtmlEntities(s)
        // Collapse excessive blank lines while preserving paragraphs.
        s = s.replace(Regex("[ \\t]+\\n"), "\n")
        s = s.replace(Regex("\\n{3,}"), "\n\n")
        return s.trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        var s = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("&rsquo;", "’")
            .replace("&lsquo;", "‘")
            .replace("&rdquo;", "”")
            .replace("&ldquo;", "“")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&rarr;", "→")
            .replace("&middot;", "·")
        s = Regex("&#(\\d+);").replace(s) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        s = Regex("&#x([0-9a-fA-F]+);").replace(s) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        return s
    }

    private fun normalizeChecksum(raw: String?): String? {
        val s = raw?.trim()?.lowercase() ?: return null
        return if (s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' }) s else null
    }
}

private fun JSONObject.optNonBlank(key: String): String? {
    if (isNull(key)) return null
    val v = optString(key, "").trim()
    return v.ifEmpty { null }
}

private fun JSONObject.optDoubleOrNull(key: String): Double? {
    if (isNull(key) || !has(key)) return null
    val v = optDouble(key, Double.NaN)
    return if (v.isNaN()) null else v
}

private fun JSONObject.optIntOrNull(key: String): Int? {
    if (isNull(key) || !has(key)) return null
    val raw = opt(key) ?: return null
    return when (raw) {
        is Number -> raw.toInt()
        is String -> raw.toIntOrNull()
        else -> null
    }
}
