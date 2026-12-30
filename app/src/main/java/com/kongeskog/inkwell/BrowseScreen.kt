package com.kongeskog.inkwell

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.bottom_sheet.ModalBottomSheetMMD
import com.mudita.mmd.components.bottom_sheet.rememberModalBottomSheetMMDState
import com.mudita.mmd.components.buttons.ButtonMMD
import com.mudita.mmd.components.radio_button.RadioButtonMMD
import com.mudita.mmd.components.text.TextMMD

@Composable
fun HomeTab(
    listState: LazyListState,
    onOpenApp: (CatalogApp) -> Unit,
) {
    val allApps = Repo.catalog
    val bindings = Repo.bindings
    val updates = Repo.updates
    val showIcons = Repo.settings.showIconsInBrowse
    val filter = Repo.filter

    val apps = remember(allApps, filter) {
        filterAndSort(allApps, "", filter, categoryFilter = null)
    }

    LaunchedEffect(filter) {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        when {
            allApps.isEmpty() && Repo.catalogLoading -> {
                CenteredState(
                    text = Repo.catalogProgress.ifBlank { "Loading community catalog…" },
                    modifier = Modifier.weight(1f),
                    loading = true,
                )
            }
            allApps.isEmpty() && Repo.catalogError != null -> {
                CenteredState(
                    text = "Could not load catalog.\n${Repo.catalogError}",
                    modifier = Modifier.weight(1f),
                    actionLabel = "Retry",
                    onAction = { Repo.refreshCatalog() },
                )
            }
            apps.isEmpty() && filter.hasActiveToggle -> {
                CenteredState(
                    text = "No apps match your active filters.",
                    modifier = Modifier.weight(1f),
                    actionLabel = "Clear filters",
                    onAction = { Repo.updateFilter(BrowseFilter(sort = filter.sort)) },
                )
            }
            apps.isEmpty() -> {
                CenteredState(
                    text = "No apps loaded yet.",
                    modifier = Modifier.weight(1f),
                    actionLabel = "Refresh catalog",
                    onAction = { Repo.refreshCatalog() },
                )
            }
            else -> {
                ScrollList(Modifier.weight(1f), state = listState) {
                    items(apps, key = { it.appKey }) { app ->
                        AppListRow(
                            app = app,
                            isInstalled = app.appKey in bindings,
                            hasUpdate = app.appKey in updates,
                            showIcon = showIcons,
                            onClick = { onOpenApp(app) },
                        )
                        DottedDivider(Modifier.padding(start = 16.dp))
                    }
                }
            }
        }
    }
}

/**
 * Single-bar condensed E Ink search screen: one 56dp header combining Back, the search input,
 * and the Filter & Sort button directly beside the input, followed straight by 60dp equal-height
 * 2-line result rows so 5+ results remain visible even with the soft keyboard open on 480×800.
 */
@Composable
fun CondensedSearchScreen(
    listState: LazyListState,
    query: String,
    autoFocus: Boolean,
    onQueryChange: (String) -> Unit,
    filter: BrowseFilter,
    onFilterChange: (BrowseFilter) -> Unit,
    onClose: () -> Unit,
    onOpenApp: (CatalogApp) -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    var filterSheetOpen by remember { mutableStateOf(false) }

    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            try {
                focusRequester.requestFocus()
                keyboard?.show()
            } catch (_: Exception) {
            }
        }
    }

    val allApps = Repo.catalog
    val bindings = Repo.bindings
    val updates = Repo.updates
    val showIcons = Repo.settings.showIconsInBrowse

    val filtered = remember(allApps, query, filter) {
        filterAndSort(allApps, query, filter, categoryFilter = null)
    }

    LaunchedEffect(query, filter) {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .imePadding(),
    ) {
        // Single 56dp search + filter bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .background(Color.White)
                .padding(start = 2.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    onClose()
                },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Close search",
                    tint = Color.Black,
                )
            }

            val pillShape = RoundedCornerShape(20.dp)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .background(Color.White, pillShape)
                    .border(2.dp, Color.Black, pillShape)
                    .padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = Color.Black,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        TextMMD(
                            text = "Search apps…",
                            fontSize = 15.sp,
                            color = Color.Black,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.sp,
                            color = Color.Black,
                            fontWeight = FontWeight.Medium,
                        ),
                        singleLine = true,
                        cursorBrush = SolidColor(Color.Black),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                focus.clearFocus()
                                keyboard?.hide()
                            },
                        ),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clickable { onQueryChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Clear,
                            contentDescription = "Clear search",
                            tint = Color.Black,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            val filterShape = RoundedCornerShape(10.dp)
            val filterActive = filter.isNonDefault
            Box(
                modifier = Modifier
                    .size(width = 44.dp, height = 40.dp)
                    .clip(filterShape)
                    .background(if (filterActive) Color.Black else Color.White)
                    .border(2.dp, Color.Black, filterShape)
                    .clickable {
                        focus.clearFocus()
                        keyboard?.hide()
                        filterSheetOpen = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = "Filter and sort",
                    tint = if (filterActive) Color.White else Color.Black,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        SolidDivider(thickness = 1.dp)

        when {
            allApps.isEmpty() && Repo.catalogLoading -> {
                CenteredState(
                    text = Repo.catalogProgress.ifBlank { "Loading catalog…" },
                    modifier = Modifier.weight(1f),
                    loading = true,
                )
            }
            filtered.isEmpty() -> {
                CenteredState(
                    text = if (query.isNotBlank()) "No apps match \"$query\"" else "No apps match your filters",
                    modifier = Modifier.weight(1f),
                    actionLabel = if (filter.isNonDefault || query.isNotBlank()) "Clear search" else null,
                    onAction = {
                        onQueryChange("")
                        onFilterChange(BrowseFilter())
                    },
                )
            }
            else -> {
                ScrollList(Modifier.weight(1f), state = listState) {
                    items(filtered, key = { it.appKey }) { app ->
                        CompactAppRow(
                            app = app,
                            isInstalled = app.appKey in bindings,
                            hasUpdate = app.appKey in updates,
                            showIcon = showIcons,
                            onClick = {
                                focus.clearFocus()
                                keyboard?.hide()
                                onOpenApp(app)
                            },
                        )
                        DottedDivider(Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }

    if (filterSheetOpen) {
        FilterAndSortBottomSheet(
            filter = filter,
            onFilterChange = onFilterChange,
            onDismiss = { filterSheetOpen = false },
        )
    }
}

@Composable
private fun FilterTogglePill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(if (selected) Color.Black else Color.White)
            .border(2.dp, Color.Black, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        TextMMD(
            text = label,
            color = if (selected) Color.White else Color.Black,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
fun FilterIconButton(
    active: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(shape)
                .background(if (active) Color.Black else Color.White)
                .then(if (active) Modifier.border(2.dp, Color.Black, shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Tune,
                contentDescription = "Filter and sort",
                tint = if (active) Color.White else Color.Black,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun FilterAndSortBottomSheet(
    filter: BrowseFilter,
    onFilterChange: (BrowseFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetMMDState(skipPartiallyExpanded = true)
    ModalBottomSheetMMD(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextMMD(
                    text = "Filter & sort",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (filter.isNonDefault) {
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clickable { onFilterChange(BrowseFilter()) }
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        TextMMD(
                            text = "Reset",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterTogglePill(
                    label = "MMD",
                    selected = filter.mmdOnly,
                    modifier = Modifier.weight(1f),
                    onClick = { onFilterChange(filter.copy(mmdOnly = !filter.mmdOnly)) },
                )
                FilterTogglePill(
                    label = "Direct",
                    selected = filter.directOnly,
                    modifier = Modifier.weight(1f),
                    onClick = { onFilterChange(filter.copy(directOnly = !filter.directOnly)) },
                )
                FilterTogglePill(
                    label = "OSS",
                    selected = filter.ossOnly,
                    modifier = Modifier.weight(1f),
                    onClick = { onFilterChange(filter.copy(ossOnly = !filter.ossOnly)) },
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterTogglePill(
                    label = "On InkApps",
                    selected = filter.inkAppsFilter == InkAppsFilter.ONLY_INKAPPS,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val next = if (filter.inkAppsFilter == InkAppsFilter.ONLY_INKAPPS) {
                            InkAppsFilter.ALL
                        } else {
                            InkAppsFilter.ONLY_INKAPPS
                        }
                        onFilterChange(filter.copy(inkAppsFilter = next))
                    },
                )
                FilterTogglePill(
                    label = "Not on InkApps",
                    selected = filter.inkAppsFilter == InkAppsFilter.NOT_INKAPPS,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val next = if (filter.inkAppsFilter == InkAppsFilter.NOT_INKAPPS) {
                            InkAppsFilter.ALL
                        } else {
                            InkAppsFilter.NOT_INKAPPS
                        }
                        onFilterChange(filter.copy(inkAppsFilter = next))
                    },
                )
            }

            Spacer(Modifier.height(12.dp))
            SolidDivider(thickness = 1.dp)
            Spacer(Modifier.height(10.dp))

            TextMMD(
                text = "Sort by",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))

            SortOption.entries.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clickable { onFilterChange(filter.copy(sort = option)) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButtonMMD(
                        selected = option == filter.sort,
                        onClick = { onFilterChange(filter.copy(sort = option)) },
                    )
                    Spacer(Modifier.width(12.dp))
                    TextMMD(
                        text = option.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (option == filter.sort) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            ButtonMMD(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                TextMMD("Done", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * Equal-height (60dp, Follow the lines) condensed 2-line row used in search results.
 */
@Composable
private fun CompactAppRow(
    app: CatalogApp,
    isInstalled: Boolean,
    hasUpdate: Boolean,
    showIcon: Boolean,
    onClick: () -> Unit,
) {
    val src = app.source
    val showRating = !app.isCustom && (!app.isCurated || app.effectiveRating != null || app.communityCount > 0)
    val metaLine = buildString {
        append(app.displayCategory)
        if (showRating) {
            append(" · ")
            append(formatRatingSummary(app.effectiveRating, app.communityCount))
        }
        val ver = formatVersionTag(app.apkVersion)
        if (ver.isNotEmpty()) {
            append(" · ")
            append(ver)
        }
        if (src.isOpenSource) append(" · OSS")
        else if (!src.installableDirectly) append(" · External")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showIcon) {
            AppIconBox(
                name = app.name,
                iconUrl = app.iconUrl,
                size = 36.dp,
                installed = Repo.bindings[app.appKey]?.installedIcon,
            )
            Spacer(Modifier.width(10.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TextMMD(
                    text = app.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (hasUpdate) {
                    PillBadge("UPD", filled = true)
                } else if (isInstalled) {
                    PillBadge("INST")
                }
                if (app.mmdDedicated) PillBadge("MMD")
                if (app.isOnInkApps) PillBadge("InkApps")
                if (app.isCurated) PillBadge("CUR")
                else if (app.isCustom) PillBadge("REPO")
            }
            TextMMD(
                text = metaLine,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.Black,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun CategoriesTab(
    listState: LazyListState,
    onOpenCategory: (String) -> Unit,
) {
    val allApps = Repo.catalog
    val counts = remember(allApps) {
        val grouped = allApps.groupingBy { it.category.lowercase() }.eachCount()
        val ordered = LinkedHashMap<String, Int>()
        CategoryMeta.orderedKeys.forEach { key ->
            val n = grouped[key] ?: 0
            if (n > 0) ordered[key] = n
        }
        grouped.forEach { (k, v) ->
            if (k !in ordered && v > 0) ordered[k] = v
        }
        ordered.entries.toList()
    }

    if (allApps.isEmpty() && Repo.catalogLoading) {
        CenteredState(
            text = Repo.catalogProgress.ifBlank { "Loading categories…" },
            loading = true,
        )
        return
    }
    if (counts.isEmpty()) {
        CenteredState(
            text = "No categories loaded yet.",
            actionLabel = "Refresh catalog",
            onAction = { Repo.refreshCatalog() },
        )
        return
    }

    ScrollList(Modifier.fillMaxSize(), state = listState) {
        items(counts, key = { it.key }) { (key, count) ->
            CategoryRow(
                categoryKey = key,
                label = CategoryMeta.displayName(key),
                count = count,
                onClick = { onOpenCategory(key) },
            )
            DottedDivider(Modifier.padding(start = 16.dp))
        }
    }
}

@Composable
fun CategoryDetailScreen(
    categoryKey: String,
    onBack: () -> Unit,
    onOpenApp: (CatalogApp) -> Unit,
) {
    val listState = remember(categoryKey) { LazyListState() }
    var filterSheetOpen by remember { mutableStateOf(false) }

    val allApps = Repo.catalog
    val bindings = Repo.bindings
    val updates = Repo.updates
    val showIcons = Repo.settings.showIconsInBrowse
    val filter = Repo.filter

    val apps = remember(allApps, categoryKey, filter) {
        filterAndSort(allApps, "", filter, categoryFilter = categoryKey)
    }

    LaunchedEffect(filter) {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        InkAppBar(
            title = "${CategoryMeta.displayName(categoryKey)} (${apps.size})",
            onBack = onBack,
            actions = {
                FilterIconButton(
                    active = filter.isNonDefault,
                    onClick = { filterSheetOpen = true },
                )
            },
        )
        SolidDivider(thickness = 2.dp)

        if (apps.isEmpty()) {
            CenteredState(
                text = if (filter.hasActiveToggle) "No apps match your active filters in this category." else "No apps in this category.",
                modifier = Modifier.weight(1f),
                actionLabel = if (filter.hasActiveToggle) "Clear filters" else null,
                onAction = if (filter.hasActiveToggle) {
                    { Repo.updateFilter(BrowseFilter(sort = filter.sort)) }
                } else {
                    null
                },
            )
        } else {
            ScrollList(Modifier.weight(1f), state = listState) {
                items(apps, key = { it.appKey }) { app ->
                    AppListRow(
                        app = app,
                        isInstalled = app.appKey in bindings,
                        hasUpdate = app.appKey in updates,
                        showIcon = showIcons,
                        onClick = { onOpenApp(app) },
                    )
                    DottedDivider(Modifier.padding(start = 16.dp))
                }
            }
        }
    }

    if (filterSheetOpen) {
        FilterAndSortBottomSheet(
            filter = filter,
            onFilterChange = { Repo.updateFilter(it) },
            onDismiss = { filterSheetOpen = false },
        )
    }
}

/**
 * Equal-height (88dp, Follow the lines) serene InkApps-style catalog row.
 */
@Composable
fun AppListRow(
    app: CatalogApp,
    isInstalled: Boolean,
    hasUpdate: Boolean,
    showIcon: Boolean,
    onClick: () -> Unit,
) {
    val src = app.source
    val showRating = !app.isCustom && (!app.isCurated || app.effectiveRating != null || app.communityCount > 0)
    val metaLine = buildString {
        append(app.displayCategory)
        if (showRating) {
            append(" · ")
            append(formatRatingSummary(app.effectiveRating, app.communityCount))
        }
        val ver = formatVersionTag(app.apkVersion)
        if (ver.isNotEmpty()) {
            append(" · ")
            append(ver)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(88.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBox(
            name = app.name,
            iconUrl = app.iconUrl,
            size = 48.dp,
            showIcon = showIcon,
            installed = Repo.bindings[app.appKey]?.installedIcon,
        )
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            TextMMD(
                text = app.name,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextMMD(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasUpdate) {
                    PillBadge("UPDATE", filled = true)
                } else if (isInstalled) {
                    PillBadge("INSTALLED")
                }
                if (app.mmdDedicated) PillBadge("MMD")
                if (app.isOnInkApps) PillBadge("INKAPPS")
                if (src.isOpenSource) PillBadge("OSS")
                if (!src.installableDirectly) PillBadge("EXTERNAL")
                if (app.isCurated) PillBadge("CURATED")
                if (app.isCustom) PillBadge("CUSTOM")
            }
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.Black,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun CategoryRow(
    categoryKey: String,
    label: String,
    count: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(10.dp)
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(Color.White, shape)
                .border(2.dp, Color.Black, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = categoryIcon(categoryKey),
                contentDescription = null,
                tint = Color.Black,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        TextMMD(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextMMD(
            text = count.toString(),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = Color.Black,
            modifier = Modifier.size(22.dp),
        )
    }
}

internal fun searchMatchRank(app: CatalogApp, queryLower: String): Int {
    val name = app.name.lowercase()
    return when {
        name == queryLower -> 0
        name.startsWith(queryLower) -> 1
        name.contains(queryLower) -> 2
        app.category.lowercase().contains(queryLower) ||
            app.username.lowercase().contains(queryLower) ||
            (app.packageNameHint?.lowercase()?.contains(queryLower) == true) -> 3
        app.description.lowercase().contains(queryLower) -> 4
        else -> -1
    }
}

internal fun filterAndSort(
    apps: List<CatalogApp>,
    query: String,
    filter: BrowseFilter,
    categoryFilter: String?,
): List<CatalogApp> {
    val q = query.trim().lowercase()
    val filtered = apps.filter { app ->
        if (categoryFilter != null && !app.category.equals(categoryFilter, ignoreCase = true)) {
            return@filter false
        }
        if (filter.mmdOnly && !app.mmdDedicated) return@filter false
        if (filter.directOnly && !app.source.installableDirectly) return@filter false
        if (filter.ossOnly && !app.source.isOpenSource) return@filter false
        when (filter.inkAppsFilter) {
            InkAppsFilter.ALL -> Unit
            InkAppsFilter.ONLY_INKAPPS -> if (!app.isOnInkApps) return@filter false
            InkAppsFilter.NOT_INKAPPS -> if (app.isOnInkApps) return@filter false
        }
        if (q.isNotEmpty() && searchMatchRank(app, q) < 0) return@filter false
        true
    }

    val baseComparator: Comparator<CatalogApp> = when (filter.sort) {
        SortOption.RECENTLY_UPDATED -> compareByDescending<CatalogApp> {
            maxOf(it.versionUpdatedAt.orEmpty(), it.updatedAt, it.createdAt)
        }.thenByDescending { it.communityAverage ?: -1.0 }
            .thenBy { it.name.lowercase() }
        SortOption.TOP_RATED -> compareByDescending<CatalogApp> { it.communityAverage ?: -1.0 }
            .thenByDescending { it.communityCount }
            .thenByDescending { it.views }
            .thenBy { it.name.lowercase() }
        SortOption.MOST_RATED -> compareByDescending<CatalogApp> { it.communityCount }
            .thenByDescending { it.communityAverage ?: -1.0 }
            .thenBy { it.name.lowercase() }
        SortOption.MOST_VIEWED -> compareByDescending<CatalogApp> { it.views }
            .thenBy { it.name.lowercase() }
        SortOption.NAME_AZ -> compareBy { it.name.lowercase() }
    }

    return if (q.isNotEmpty()) {
        filtered.sortedWith(compareBy<CatalogApp> { searchMatchRank(it, q) }.then(baseComparator))
    } else {
        filtered.sortedWith(baseComparator)
    }
}
