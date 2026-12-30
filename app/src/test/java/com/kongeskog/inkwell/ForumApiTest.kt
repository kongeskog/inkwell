package com.kongeskog.inkwell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForumApiTest {

    private val sampleCat28Json = """
        {
          "topic_list": {
            "more_topics_url": "/c/sideloaded-apps-ranking/28?order=created&page=1",
            "topics": [
              {
                "id": 16422,
                "slug": "updates-to-community-apps",
                "title": "Updates to Community Apps",
                "views": 228,
                "posts_count": 4,
                "like_count": 7,
                "created_at": "2026-11-20T09:04:48.370Z",
                "apk_app_name": null,
                "apk_author_is_developer": false,
                "apk_mmd_dedicated": false
              },
              {
                "id": 16449,
                "slug": "operator-beeper-alternative",
                "title": "Operator",
                "views": 412,
                "posts_count": 9,
                "like_count": 18,
                "created_at": "2026-11-21T11:21:18.787Z",
                "last_posted_at": "2026-12-01T10:00:00.000Z",
                "apk_app_name": "Operator",
                "apk_app_category": "communication",
                "apk_community_average": 4.4,
                "apk_community_plain_average": 4.5,
                "apk_community_count": 2,
                "apk_author_is_developer": false,
                "apk_mmd_dedicated": false,
                "apk_icon_url": "https://example.com/operator.png",
                "apk_inkapps_url": null,
                "apk_version_updated_at": "2026-11-21T11:21:18.000Z"
              },
              {
                "id": 15001,
                "slug": "calm-qr-live",
                "title": "Calm QR",
                "views": 950,
                "posts_count": 34,
                "like_count": 42,
                "created_at": "2026-09-01T08:00:00.000Z",
                "apk_app_name": "Calm QR",
                "apk_app_category": "utilities",
                "apk_community_average": 4.9,
                "apk_community_plain_average": 4.95,
                "apk_community_count": 19,
                "apk_author_is_developer": true,
                "apk_mmd_dedicated": true,
                "apk_inkapps_url": "https://inkapps.mudita.com/calm-qr"
              }
            ]
          }
        }
    """.trimIndent()

    private val sampleReviewsJson = """
        {
          "total_count": 3,
          "reviews": [
            {
              "id": 178,
              "topic_id": 16449,
              "username": "Denis",
              "app_name": "Operator (Beeper alternative)",
              "app_category": "communication",
              "apk_link": "https://github.com/OperatorChat/Operator/tree/main",
              "apk_version": "0.3.4-beta",
              "author_rating": 5,
              "app_description": "Found a great Beeper alternative.",
              "known_issues": "None so far.",
              "screenshot_urls": [
                "https://forum.mudita.com/uploads/default/original/2X/2/shot1.jpeg"
              ],
              "apk_checksum": "",
              "last_access_date": "2026-12-11T05:59:47.364Z",
              "community_average": 4.4,
              "community_count": 2,
              "author_is_developer": false,
              "mmd_dedicated": false,
              "icon_url": "https://i.ibb.co/operator.png",
              "inkapps_url": null,
              "created_at": "2026-11-21T11:21:18.861Z",
              "updated_at": "2026-11-21T11:21:18.861Z"
            },
            {
              "id": 120,
              "topic_id": 15001,
              "username": "kongeskog",
              "app_name": "Calm QR",
              "app_category": "utilities",
              "apk_link": "https://github.com/kongeskog/calm-qr/releases/download/v1.2.0/calm-qr.apk",
              "apk_version": "1.2.0",
              "author_rating": 5,
              "app_description": "Offline QR scanner in MMD.",
              "known_issues": "",
              "screenshot_urls": [],
              "apk_checksum": "AABBCCDDEEFF00112233445566778899AABBCCDDEEFF00112233445566778899",
              "community_average": 4.9,
              "community_count": 19,
              "author_is_developer": true,
              "mmd_dedicated": true,
              "icon_url": null,
              "inkapps_url": "https://inkapps.mudita.com/calm-qr",
              "created_at": "2026-09-01T08:00:00.000Z",
              "updated_at": "2026-10-01T08:00:00.000Z"
            },
            {
              "id": 99,
              "topic_id": 99999,
              "username": "deleteduser",
              "app_name": "Calm QR",
              "app_category": "utilities",
              "apk_link": "https://example.com/old.apk",
              "apk_version": "0.1.0",
              "author_rating": 3,
              "app_description": "Dead duplicate topic",
              "known_issues": "",
              "screenshot_urls": [],
              "apk_checksum": null,
              "community_average": null,
              "community_count": 0,
              "author_is_developer": false,
              "mmd_dedicated": false,
              "created_at": "2026-01-01T00:00:00.000Z",
              "updated_at": "2026-01-01T00:00:00.000Z"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesAndJoinsCatalogFilteringDeadTopics() {
        val catPage = ForumApi.parseCategoryPage(sampleCat28Json)
        assertEquals("/c/sideloaded-apps-ranking/28?order=created&page=1", catPage.moreTopicsUrl)
        assertEquals(3, catPage.topics.size)

        val revPage = ForumApi.parseReviewsPage(sampleReviewsJson)
        assertEquals(3, revPage.totalCount)
        assertEquals(3, revPage.reviews.size)

        val joined = ForumApi.joinCatalog(catPage.topics, revPage.reviews)
        // Dead topic 99999 (duplicate Calm QR) must be filtered out; announcement 16422 has no review.
        assertEquals(2, joined.size)

        val operator = joined.first { it.topicId == 16449 }
        assertEquals("forum:16449", operator.appKey)
        assertEquals("operator-beeper-alternative", operator.slug)
        assertEquals(412, operator.views)
        assertEquals(9, operator.postsCount)
        assertEquals(4.5, operator.communityPlainAverage!!, 0.001)
        assertEquals("2026-12-01T10:00:00.000Z", operator.updatedAt)
        assertNull(operator.apkChecksum) // empty string normalized to null
        assertEquals(1, operator.screenshotUrls.size)

        val calmQr = joined.first { it.topicId == 15001 }
        assertTrue(calmQr.mmdDedicated)
        assertTrue(calmQr.authorIsDeveloper)
        assertTrue(calmQr.isOnInkApps)
        assertEquals("aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899", calmQr.apkChecksum)
    }

    @Test
    fun parsesTopicDetailVerificationAndCookedRatings() {
        val topicJson = """
            {
              "id": 16449,
              "apk_review": {
                "app_description": "A clean Beeper alternative for E Ink.",
                "known_issues": "Notifications require keep-alive."
              },
              "apk_verification": {
                "availability_status": "available",
                "consistency_status": "consistent",
                "link_type": "direct_apk",
                "last_checked_at": "2026-12-11T05:59:47.365Z",
                "availability_description": "Link is accessible (HTTP 200)",
                "consistency_description": "SHA-256 matches"
              },
              "post_stream": {
                "stream": [69576, 69680, 69683, 69700],
                "posts": [
                  {
                    "id": 69576,
                    "post_number": 1,
                    "username": "Denis",
                    "created_at": "2026-11-21T11:21:18.787Z",
                    "cooked": "<p><strong>Operator</strong> &mdash; Community App Review</p>"
                  },
                  {
                    "id": 69680,
                    "post_number": 2,
                    "username": "hanswilli",
                    "created_at": "2026-11-21T23:03:40.356Z",
                    "cooked": "<blockquote>\n<p>Review for version 0.3.4-beta<br>\nUser rating: ★★★☆☆</p>\n</blockquote>\n<p>Interesting app &amp; works well.</p><ul><li>Fast</li><li>Clean</li></ul>"
                  },
                  {
                    "id": 69683,
                    "post_number": 3,
                    "username": "Denis",
                    "created_at": "2026-11-21T23:31:38.450Z",
                    "cooked": "<blockquote>\n<p>Review for version 0.3.4-beta<br>\nAuthor’s rating: ★★★★★ · Author of this review</p>\n</blockquote>\n<p>Thanks for testing!</p>"
                  },
                  {
                    "id": 69700,
                    "post_number": 4,
                    "username": "kongeskog",
                    "created_at": "2026-11-22T01:00:00.000Z",
                    "cooked": "<blockquote>\n<p><strong>Review updated by <a class=\"mention\" href=\"/u/kongeskog\">@kongeskog</a></strong></p>\n<ul><li><strong>Version</strong>: <code>1.5.1</code> → <code>1.6.0</code></li></ul>\n<p><a href=\"#post_1\">View current review</a></p>\n</blockquote>"
                  }
                ]
              }
            }
        """.trimIndent()

        val detail = ForumApi.parseTopicDetail(topicJson)
        assertEquals(16449, detail.topicId)
        assertEquals(4, detail.streamIds.size)
        assertNotNull(detail.verification)
        assertEquals("available", detail.verification!!.availabilityStatus)
        assertEquals("consistent", detail.verification!!.consistencyStatus)
        assertEquals("A clean Beeper alternative for E Ink.", detail.description)
        assertEquals("Notifications require keep-alive.", detail.knownIssues)

        val userReview = detail.posts[1]
        assertEquals("0.3.4-beta", userReview.reviewedVersion)
        assertEquals(3, userReview.rating)
        assertFalse(userReview.isAuthorReview)
        assertFalse(userReview.isUpdateLog)
        assertTrue(userReview.body.contains("Interesting app & works well."))
        assertTrue(userReview.body.contains("• Fast"))
        assertFalse(userReview.body.contains("User rating:"))

        val authorReply = detail.posts[2]
        assertEquals(5, authorReply.rating)
        assertTrue(authorReply.isAuthorReview)
        assertEquals("Thanks for testing!", authorReply.body)

        val updateLog = detail.posts[3]
        assertTrue(updateLog.isUpdateLog)
        assertTrue(updateLog.body.contains("1.5.1"))
        assertFalse(updateLog.body.contains("View current review"))
    }
}
