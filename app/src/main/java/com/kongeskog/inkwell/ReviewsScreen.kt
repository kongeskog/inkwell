package com.kongeskog.inkwell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.buttons.OutlinedButtonMMD
import com.mudita.mmd.components.chips.FilterChipMMD
import com.mudita.mmd.components.text.TextMMD
import java.util.Locale

@Composable
fun ReviewsScreen(
    app: CatalogApp,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val topicId = app.topicId
    if (topicId == null) {
        Column(Modifier.fillMaxSize()) {
            InkAppBar("Reviews", onBack = onBack)
            CenteredState("Custom repositories do not have forum reviews.", actionLabel = "Go back", onAction = onBack)
        }
        return
    }

    var loading by remember(topicId) { mutableStateOf(Repo.topicDetails[topicId] == null) }
    var loadingMore by remember(topicId) { mutableStateOf(false) }
    var error by remember(topicId) { mutableStateOf<String?>(null) }
    var showUpdateLogs by remember(topicId) { mutableStateOf(false) }

    fun fetch(force: Boolean) {
        loading = true
        error = null
        Repo.loadTopicDetail(topicId, force = force) { res ->
            loading = false
            res.onFailure { error = it.message ?: "Could not load reviews." }
        }
    }

    LaunchedEffect(topicId) {
        if (Repo.topicDetails[topicId] == null) fetch(force = false)
    }

    val detail = Repo.topicDetails[topicId]
    // Skip post #1 (the main app listing already displayed on DetailScreen).
    val visiblePosts = remember(detail, showUpdateLogs) {
        detail?.posts
            ?.filter { it.postNumber > 1 }
            ?.filter { showUpdateLogs || !it.isUpdateLog }
            .orEmpty()
    }
    val hasUnloadedLatest = remember(detail) {
        if (detail == null) false
        else {
            val loadedIds = detail.posts.map { it.id }.toSet()
            detail.streamIds.any { it !in loadedIds }
        }
    }

    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Reviews", onBack = onBack)
        SolidDivider(thickness = 2.dp)

        // Summary header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                TextMMD(
                    text = app.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                val avgText = app.effectiveRating?.let { String.format(Locale.US, "%.1f/5", it) } ?: "Unrated"
                TextMMD(
                    text = "$avgText · ${app.communityCount} ratings",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            FilterChipMMD(
                selected = showUpdateLogs,
                onClick = { showUpdateLogs = !showUpdateLogs },
                label = { TextMMD("Changelog", fontSize = 13.sp, maxLines = 1) },
            )
        }
        SolidDivider(thickness = 1.dp)

        when {
            loading && detail == null -> {
                CenteredState(
                    text = "Loading forum reviews…",
                    modifier = Modifier.weight(1f),
                    loading = true,
                )
            }
            error != null && detail == null -> {
                CenteredState(
                    text = "Could not load reviews.\n$error",
                    modifier = Modifier.weight(1f),
                    actionLabel = "Retry",
                    onAction = { fetch(force = true) },
                )
            }
            visiblePosts.isEmpty() -> {
                CenteredState(
                    text = "No community reviews posted yet.",
                    modifier = Modifier.weight(1f),
                )
            }
            else -> {
                ScrollList(Modifier.weight(1f)) {
                    items(visiblePosts, key = { it.id }) { post ->
                        ReviewPostItem(post)
                        DottedDivider(Modifier.padding(start = 16.dp))
                    }
                    if (hasUnloadedLatest && detail != null) {
                        item(key = "load_latest") {
                            Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 20.dp)) {
                                OutlinedButtonMMD(
                                    onClick = {
                                        if (loadingMore) return@OutlinedButtonMMD
                                        loadingMore = true
                                        val loaded = detail.posts.map { it.id }.toSet()
                                        val latestMissing = detail.streamIds.filter { it !in loaded }.takeLast(20)
                                        Repo.loadMoreTopicPosts(topicId, latestMissing) {
                                            loadingMore = false
                                        }
                                    },
                                    enabled = !loadingMore,
                                    modifier = Modifier.fillMaxWidth().height(48.dp),
                                    border = BorderStroke(2.dp, Color.Black),
                                ) {
                                    TextMMD(
                                        text = if (loadingMore) "Loading latest posts…" else "Load latest posts",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                    item(key = "cc_attribution") {
                        TextMMD(
                            text = "Reviews loaded directly from forum.mudita.com · User posts licensed under CC BY-NC-SA 3.0",
                            style = MaterialTheme.typography.labelSmall,
                            lineHeight = 18.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { app.forumUrl?.let { Installer.openExternalUrl(context, it) } }
                                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewPostItem(post: ReviewPost) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextMMD(
                    text = "@${post.username}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
                if (post.isAuthorReview) PillBadge("Author")
                if (post.isUpdateLog) PillBadge("Update")
            }
            TextMMD(
                text = formatShortDate(post.createdAt),
                style = MaterialTheme.typography.labelSmall,
            )
        }

        if (post.rating != null || !post.reviewedVersion.isNullOrBlank()) {
            val line = buildString {
                if (post.rating != null) append(formatStars(post.rating))
                if (!post.reviewedVersion.isNullOrBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(formatVersionTag(post.reviewedVersion))
                }
            }
            TextMMD(
                text = line,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
            )
        }

        if (post.body.isNotBlank()) {
            TextMMD(
                text = post.body,
                style = MaterialTheme.typography.bodyMedium,
                lineHeight = 24.sp,
            )
        }
    }
}

@Composable
fun ScreenshotViewerScreen(
    app: CatalogApp,
    initialIndex: Int,
    onBack: () -> Unit,
) {
    val urls = app.screenshotUrls
    if (urls.isEmpty()) {
        onBack()
        return
    }
    var idx by remember(app.appKey) { mutableIntStateOf(initialIndex.coerceIn(0, urls.lastIndex)) }
    val bmp by rememberEinkBitmap(urls[idx], ImageKind.SCREENSHOT)
    val swipeThresholdPx = with(LocalDensity.current) { 40.dp.toPx() }

    LaunchedEffect(urls, idx) {
        urls.getOrNull(idx + 1)?.let { ImageCache.load(it, ImageKind.SCREENSHOT) }
        urls.getOrNull(idx - 1)?.let { ImageCache.load(it, ImageKind.SCREENSHOT) }
    }

    Column(Modifier.fillMaxSize().background(Color.White)) {
        InkAppBar(
            title = "Screenshot ${idx + 1} / ${urls.size}",
            onBack = onBack,
        )
        SolidDivider(thickness = 2.dp)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(16.dp)
                .border(2.dp, Color.Black, RoundedCornerShape(8.dp))
                .then(
                    if (urls.size > 1) {
                        Modifier.pointerInput(urls, idx) {
                            var dragDelta = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { dragDelta = 0f },
                                onDragCancel = { dragDelta = 0f },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    dragDelta += dragAmount
                                },
                                onDragEnd = {
                                    when {
                                        dragDelta < -swipeThresholdPx && idx < urls.lastIndex -> idx++
                                        dragDelta > swipeThresholdPx && idx > 0 -> idx--
                                    }
                                    dragDelta = 0f
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val loaded = bmp
            if (loaded != null) {
                Image(
                    bitmap = loaded,
                    contentDescription = "Screenshot ${idx + 1}",
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                    contentScale = ContentScale.Fit,
                )
            } else {
                TextMMD("Loading image…", style = MaterialTheme.typography.bodyMedium)
            }
        }

        if (urls.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButtonMMD(
                    onClick = { if (idx > 0) idx-- },
                    enabled = idx > 0,
                    modifier = Modifier.weight(1f).height(50.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("← Previous", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButtonMMD(
                    onClick = { if (idx < urls.lastIndex) idx++ },
                    enabled = idx < urls.lastIndex,
                    modifier = Modifier.weight(1f).height(50.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("Next →", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
