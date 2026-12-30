package com.kongeskog.inkwell

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mudita.mmd.ThemeMMD
import com.mudita.mmd.components.nav_bar.NavigationBarItemMMD
import com.mudita.mmd.components.nav_bar.NavigationBarMMD
import com.mudita.mmd.components.text.TextMMD

private sealed interface Route {
    data class CategoryList(val categoryKey: String) : Route
    data class AppDetail(val appKey: String) : Route
    data class Reviews(val app: CatalogApp) : Route
    data class ScreenshotViewer(val app: CatalogApp, val initialIndex: Int) : Route
    data object Settings : Route
    data object CustomRepos : Route
    data object Legal : Route
    data class LinkInstalledApp(val app: CatalogApp) : Route
    data class LinkCatalogApp(val installed: InstalledAppInfo) : Route
    data class LinkCustomSource(val installed: InstalledAppInfo) : Route
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repo.init(this)
        Installer.attachActivity(this)
        setContent {
            ThemeMMD {
                InkWellApp()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Installer.attachActivity(this)
        Installer.onHostResume(this)
        // Re-scan installed apps on return from system installer, uninstall prompt, or settings.
        Repo.rescanInstalled()
    }
}

@Composable
private fun InkWellApp() {
    val backStack = remember { mutableStateListOf<Route>() }
    var selectedTab by remember { mutableIntStateOf(0) }

    // Preserve scroll positions and search state across navigation pushes & tab switches.
    val homeListState = remember { LazyListState() }
    val searchListState = remember { LazyListState() }
    val categoriesListState = remember { LazyListState() }
    val installedListState = remember { LazyListState() }
    var searchOpen by remember { mutableStateOf(false) }
    var searchAutoFocus by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var homeFilterSheetOpen by remember { mutableStateOf(false) }

    fun pop() {
        if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex)
    }

    fun closeSearch() {
        searchOpen = false
        searchAutoFocus = false
        searchQuery = ""
    }

    BackHandler(enabled = backStack.isNotEmpty() || searchOpen) {
        when {
            backStack.isNotEmpty() -> pop()
            searchOpen -> closeSearch()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when (val top = backStack.lastOrNull()) {
            is Route.CategoryList -> key(top.categoryKey) {
                CategoryDetailScreen(
                    categoryKey = top.categoryKey,
                    onBack = ::pop,
                    onOpenApp = { backStack.add(Route.AppDetail(it.appKey)) },
                )
            }
            is Route.AppDetail -> key(top.appKey) {
                DetailScreen(
                    appKey = top.appKey,
                    onBack = ::pop,
                    onOpenReviews = { backStack.add(Route.Reviews(it)) },
                    onOpenScreenshot = { app, idx -> backStack.add(Route.ScreenshotViewer(app, idx)) },
                    onLinkInstalledApp = { backStack.add(Route.LinkInstalledApp(it)) },
                )
            }
            is Route.Reviews -> key(top.app.appKey) {
                ReviewsScreen(app = top.app, onBack = ::pop)
            }
            is Route.ScreenshotViewer -> key("${top.app.appKey}_${top.initialIndex}") {
                ScreenshotViewerScreen(
                    app = top.app,
                    initialIndex = top.initialIndex,
                    onBack = ::pop,
                )
            }
            Route.Settings -> SettingsScreen(
                onBack = ::pop,
                onOpenCustomRepos = { backStack.add(Route.CustomRepos) },
                onOpenLegal = { backStack.add(Route.Legal) },
            )
            Route.CustomRepos -> CustomReposScreen(
                onBack = ::pop,
                onOpenApp = { backStack.add(Route.AppDetail(it.appKey)) },
            )
            Route.Legal -> LegalScreen(onBack = ::pop)
            is Route.LinkInstalledApp -> LinkInstalledAppScreen(
                app = top.app,
                onBack = ::pop,
            )
            is Route.LinkCatalogApp -> LinkCatalogAppScreen(
                installed = top.installed,
                onBack = ::pop,
            )
            is Route.LinkCustomSource -> LinkCustomSourceScreen(
                installed = top.installed,
                onBack = ::pop,
            )
            null -> {
                if (searchOpen) {
                    CondensedSearchScreen(
                        listState = searchListState,
                        query = searchQuery,
                        autoFocus = searchAutoFocus,
                        onQueryChange = { searchQuery = it },
                        filter = Repo.filter,
                        onFilterChange = { Repo.updateFilter(it) },
                        onClose = ::closeSearch,
                        onOpenApp = { app ->
                            searchAutoFocus = false
                            backStack.add(Route.AppDetail(app.appKey))
                        },
                    )
                } else {
                    val totalUpdates = Repo.totalUpdateCount()
                    Column(Modifier.fillMaxSize()) {
                        InkAppBar(
                            title = when (selectedTab) {
                                0 -> "InkWell"
                                1 -> "Categories"
                                else -> "Installed"
                            },
                            actions = {
                                if (selectedTab == 0) {
                                    FilterIconButton(
                                        active = Repo.filter.isNonDefault,
                                        onClick = { homeFilterSheetOpen = true },
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        searchAutoFocus = true
                                        searchOpen = true
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Search,
                                        contentDescription = "Search",
                                        tint = Color.Black,
                                    )
                                }
                                IconButton(onClick = { backStack.add(Route.Settings) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Settings,
                                        contentDescription = "Settings",
                                        tint = Color.Black,
                                    )
                                }
                            },
                        )
                        SolidDivider(thickness = 2.dp)

                        Box(Modifier.weight(1f).fillMaxSize()) {
                            when (selectedTab) {
                                0 -> HomeTab(
                                    listState = homeListState,
                                    onOpenApp = { backStack.add(Route.AppDetail(it.appKey)) },
                                )
                                1 -> CategoriesTab(
                                    listState = categoriesListState,
                                    onOpenCategory = { backStack.add(Route.CategoryList(it)) },
                                )
                                else -> InstalledTab(
                                    listState = installedListState,
                                    onOpenApp = { backStack.add(Route.AppDetail(it.appKey)) },
                                    onLinkPackageToCatalog = { backStack.add(Route.LinkCatalogApp(it)) },
                                    onLinkPackageToCustomSource = { backStack.add(Route.LinkCustomSource(it)) },
                                )
                            }
                        }

                        NavigationBarMMD {
                            NavigationBarItemMMD(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == 0) Icons.Filled.Home else Icons.Outlined.Home,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                    )
                                },
                                label = {
                                    TextMMD(
                                        text = "Home",
                                        fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                },
                            )
                            NavigationBarItemMMD(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == 1) Icons.Filled.GridView else Icons.Outlined.GridView,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                    )
                                },
                                label = {
                                    TextMMD(
                                        text = "Categories",
                                        fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                },
                            )
                            NavigationBarItemMMD(
                                selected = selectedTab == 2,
                                onClick = { selectedTab = 2 },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == 2) Icons.Filled.DownloadForOffline else Icons.Outlined.DownloadForOffline,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                    )
                                },
                                label = {
                                    TextMMD(
                                        text = if (totalUpdates > 0) "Installed ($totalUpdates)" else "Installed",
                                        fontWeight = if (selectedTab == 2) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        if (homeFilterSheetOpen) {
            FilterAndSortBottomSheet(
                filter = Repo.filter,
                onFilterChange = { Repo.updateFilter(it) },
                onDismiss = { homeFilterSheetOpen = false },
            )
        }

        // Global Installer modal dialogs (Unknown Sources, SHA-256 mismatch, Signature conflict)
        InstallerDialogs()
    }
}
