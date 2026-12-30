package com.kongeskog.inkwell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.buttons.ButtonMMD
import com.mudita.mmd.components.buttons.OutlinedButtonMMD
import com.mudita.mmd.components.cards.CardMMD
import com.mudita.mmd.components.switcher.SwitchMMD
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenCustomRepos: () -> Unit,
    onOpenLegal: () -> Unit,
) {
    val context = LocalContext.current
    val settings = Repo.settings
    var tokenDialogOpen by remember { mutableStateOf(false) }
    var indexDialogOpen by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableLongStateOf(Repo.totalCacheBytes()) }

    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Settings", onBack = onBack)
        SolidDivider(thickness = 2.dp)

        ScrollList(Modifier.weight(1f)) {
            item(key = "catalog") {
                val updatedLabel = Repo.catalogFetchedAt?.let { formatAge(it) } ?: "never"
                val indexApps = Repo.catalog.filter { !it.isCustom }
                val curatedCount = indexApps.count { it.isCurated }
                val countSummary = if (curatedCount > 0) {
                    "${indexApps.size} apps ($curatedCount curated)"
                } else {
                    "${indexApps.size} apps"
                }
                val srcPrefix = Repo.catalogSourceLabel.ifBlank {
                    if (settings.useGitHubIndex) "GitHub index" else "Mudita Forum"
                }
                SettingsActionRow(
                    title = if (Repo.catalogLoading) Repo.catalogProgress.ifBlank { "Refreshing catalog…" } else "Refresh catalog now",
                    subtitle = "$srcPrefix · $countSummary · $updatedLabel",
                    onClick = { Repo.refreshCatalog() },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "catalog_source") {
                val srcSubtitle = if (settings.useGitHubIndex) {
                    if (settings.catalogIndexUrl.trim() == IndexApi.DEFAULT_INDEX_URL) {
                        "GitHub mirror (kongeskog/inkwell)"
                    } else {
                        "Custom index (${shortIndexHost(settings.catalogIndexUrl)})"
                    }
                } else {
                    "Direct Mudita Forum (forum.mudita.com)"
                }
                SettingsActionRow(
                    title = "Catalog index source",
                    subtitle = srcSubtitle,
                    showChevron = true,
                    onClick = { indexDialogOpen = true },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "custom_repos") {
                SettingsActionRow(
                    title = "Custom sources",
                    subtitle = "${Repo.customRepos.size} added (GitHub, F-Droid, Codeberg)",
                    showChevron = true,
                    onClick = onOpenCustomRepos,
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "github_token") {
                SettingsActionRow(
                    title = "GitHub API token (optional)",
                    subtitle = if (settings.githubToken.isBlank()) "Not set (60 req/hr)" else "Configured (5,000 req/hr)",
                    showChevron = true,
                    onClick = { tokenDialogOpen = true },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "check_github") {
                SettingsSwitchRow(
                    title = "Check GitHub directly",
                    subtitle = "Look for newer releases on GitHub-hosted apps",
                    checked = settings.checkGithubDirectly,
                    onCheckedChange = { v -> Repo.updateSettings { it.copy(checkGithubDirectly = v) } },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "auto_update") {
                SettingsSwitchRow(
                    title = "Automatic updates",
                    subtitle = "Silently update InkWell-installed apps daily (off by default)",
                    checked = settings.autoUpdate,
                    onCheckedChange = { v -> Repo.updateSettings { it.copy(autoUpdate = v) } },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "delete_apk") {
                SettingsSwitchRow(
                    title = "Delete APK after install",
                    subtitle = "Free cache storage automatically",
                    checked = settings.deleteApkAfterInstall,
                    onCheckedChange = { v -> Repo.updateSettings { it.copy(deleteApkAfterInstall = v) } },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "show_icons") {
                SettingsSwitchRow(
                    title = "Show icons in Home",
                    subtitle = "Turn off for minimal text-only rows",
                    checked = settings.showIconsInBrowse,
                    onCheckedChange = { v -> Repo.updateSettings { it.copy(showIconsInBrowse = v) } },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "clear_cache") {
                SettingsActionRow(
                    title = "Clear cache",
                    subtitle = "Images, APKs, and ETags (${formatBytes(cacheBytes)})",
                    onClick = {
                        Repo.clearAllCaches()
                        cacheBytes = Repo.totalCacheBytes()
                    },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "self_update") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { Repo.checkSelfUpdate() }
                        .padding(start = 16.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TextMMD(
                        text = "Check for InkWell update",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    TextMMD(
                        text = Repo.selfUpdateStatus ?: "Current version: v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val selfRel = Repo.selfUpdateRelease
                    if (selfRel != null) {
                        Spacer(Modifier.height(4.dp))
                        ButtonMMD(
                            onClick = {
                                Installer.startDirectResolvedInstall(context, "self:inkwell", selfRel)
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                        ) {
                            TextMMD("Install InkWell ${formatVersionTag(selfRel.versionName)}", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "legal") {
                SettingsActionRow(
                    title = "Privacy & terms",
                    subtitle = "No telemetry · Third-party disclaimer · MIT License",
                    showChevron = true,
                    onClick = onOpenLegal,
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "about") {
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 16.dp, bottom = 24.dp)) {
                    CardMMD(
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextMMD(
                                text = "About InkWell",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            TextMMD(
                                text = "InkWell v${BuildConfig.VERSION_NAME} · MIT License. Unofficial, account-free community app catalog and updater for Mudita Kompakt. Not affiliated with or endorsed by Mudita Sp. z o.o.",
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 20.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    if (tokenDialogOpen) {
        var draft by remember { mutableStateOf(settings.githubToken) }
        EinkDialog(
            title = "GitHub API token",
            onDismiss = { tokenDialogOpen = false },
            primaryLabel = "Save",
            onPrimary = {
                Repo.updateSettings { it.copy(githubToken = draft.trim()) }
                tokenDialogOpen = false
            },
            secondaryLabel = if (settings.githubToken.isNotBlank()) "Clear token" else "Cancel",
            onSecondary = {
                if (settings.githubToken.isNotBlank()) {
                    Repo.updateSettings { it.copy(githubToken = "") }
                }
                tokenDialogOpen = false
            },
        ) {
            TextMMD(
                text = "Optional personal access token (no scopes needed for public repos). Raises GitHub API limit from 60 to 5,000 req/hr and stays on-device.",
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(10.dp))
            TextFieldMMD(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { TextMMD("github_pat_…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (indexDialogOpen) {
        var useIndexDraft by remember { mutableStateOf(settings.useGitHubIndex) }
        var urlDraft by remember { mutableStateOf(settings.catalogIndexUrl) }
        EinkDialog(
            title = "Catalog index source",
            onDismiss = { indexDialogOpen = false },
            primaryLabel = "Save & refresh",
            onPrimary = {
                indexDialogOpen = false
                Repo.setCatalogSource(useIndexDraft, urlDraft)
            },
            secondaryLabel = "Cancel",
            onSecondary = { indexDialogOpen = false },
        ) {
            TextMMD(
                text = "Sync from a GitHub-maintained index JSON (daily Mudita Forum mirror plus curated apps), or pull directly from forum.mudita.com.",
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 20.sp,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { useIndexDraft = !useIndexDraft }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextMMD(
                    text = "Use GitHub index mirror",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                SwitchMMD(checked = useIndexDraft, onCheckedChange = { useIndexDraft = it })
            }
            if (useIndexDraft) {
                Spacer(Modifier.height(8.dp))
                TextFieldMMD(
                    value = urlDraft,
                    onValueChange = { urlDraft = it },
                    placeholder = { TextMMD("https://raw.githubusercontent.com/…/index.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (urlDraft.trim() != IndexApi.DEFAULT_INDEX_URL) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButtonMMD(
                        onClick = { urlDraft = IndexApi.DEFAULT_INDEX_URL },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        TextMMD("Reset to default index", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun shortIndexHost(url: String): String = try {
    val uri = java.net.URI(url.trim())
    val host = uri.host?.removePrefix("www.").orEmpty()
    val path = uri.path.orEmpty().trim('/').split('/').take(2).joinToString("/")
    if (host == "raw.githubusercontent.com" && path.isNotBlank()) path else host.ifBlank { url }
} catch (_: Exception) {
    url
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    showChevron: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TextMMD(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextMMD(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron) {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = Color.Black,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TextMMD(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
            TextMMD(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.width(8.dp))
        SwitchMMD(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun CustomReposScreen(
    onBack: () -> Unit,
    onOpenApp: (CatalogApp) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }

    val repos = Repo.customRepos
    val bindings = Repo.bindings

    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Custom sources", onBack = onBack)
        SolidDivider(thickness = 2.dp)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextMMD(
                text = "Add any GitHub repo (owner/repo or URL), F-Droid package (URL or ID), or Codeberg repo to install and track updates alongside community apps.",
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 20.sp,
            )
            TextFieldMMD(
                value = input,
                onValueChange = {
                    input = it
                    message = null
                },
                placeholder = { TextMMD("owner/repo, F-Droid ID, or URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            ButtonMMD(
                onClick = {
                    if (adding) return@ButtonMMD
                    adding = true
                    message = "Adding & checking latest release…"
                    Repo.addCustomRepo(input) { res ->
                        adding = false
                        res.onSuccess { added ->
                            input = ""
                            message = "Added ${added.hostSubtitle}"
                        }.onFailure { err ->
                            message = err.message ?: "Invalid source"
                        }
                    }
                },
                enabled = !adding && input.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                TextMMD(if (adding) "Adding…" else "Add source", style = MaterialTheme.typography.labelLarge)
            }
            if (!message.isNullOrBlank()) {
                TextMMD(message!!, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
        }

        SolidDivider(thickness = 1.dp)

        if (repos.isEmpty()) {
            CenteredState(
                text = "No custom sources added yet.\nYou can also tap any app under Installed → Other sideloaded apps to link it to GitHub or F-Droid.",
                modifier = Modifier.weight(1f),
            )
        } else {
            ScrollList(Modifier.weight(1f)) {
                items(repos, key = { it.appKey }) { repo ->
                    val linked = repo.appKey in bindings
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(74.dp)
                            .clickable {
                                Repo.catalog.firstOrNull { it.appKey == repo.appKey }?.let(onOpenApp)
                            }
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                TextMMD(
                                    text = repo.effectiveName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                PillBadge(repo.sourceType.label)
                            }
                            TextMMD(
                                text = repo.hostSubtitle + if (linked) " · Linked" else "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { Repo.removeCustomRepo(repo) }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove", tint = Color.Black)
                        }
                    }
                    DottedDivider(Modifier.padding(start = 16.dp))
                }
            }
        }
    }
}

@Composable
fun LinkInstalledAppScreen(
    app: CatalogApp,
    onBack: () -> Unit,
) {
    val selfPkg = LocalContext.current.packageName
    val installed = remember(Repo.installedApps, selfPkg) {
        Repo.installedApps.filter { it.packageName != selfPkg }
    }

    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Link installed app", onBack = onBack)
        SolidDivider(thickness = 2.dp)

        TextMMD(
            text = "Pick the installed app that corresponds to \"${app.name}\":",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
        SolidDivider(thickness = 1.dp)

        if (installed.isEmpty()) {
            CenteredState(
                text = "No sideloaded user apps found on device.",
                modifier = Modifier.weight(1f),
                actionLabel = "Go back",
                onAction = onBack,
            )
        } else {
            ScrollList(Modifier.weight(1f)) {
                items(installed, key = { it.packageName }) { info ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                            .clickable {
                                Repo.bindManually(app.appKey, info)
                                onBack()
                            }
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextMMD(
                                text = info.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextMMD(
                                text = "${formatVersionTag(info.versionName)} · ${info.packageName}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButtonMMD(
                            onClick = {
                                Repo.bindManually(app.appKey, info)
                                onBack()
                            },
                            modifier = Modifier.height(44.dp),
                            border = BorderStroke(2.dp, Color.Black),
                        ) {
                            TextMMD("Link", fontSize = 14.sp)
                        }
                    }
                    DottedDivider(Modifier.padding(start = 16.dp))
                }
            }
        }
    }
}

private const val PRIVACY_URL = "https://github.com/kongeskog/inkwell/blob/main/PRIVACY.md"
private const val TERMS_URL = "https://github.com/kongeskog/inkwell/blob/main/TERMS.md"

@Composable
fun LegalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Privacy & terms", onBack = onBack)
        SolidDivider(thickness = 2.dp)

        ScrollList(Modifier.weight(1f)) {
            item(key = "unofficial") {
                LegalSection(
                    title = "Unofficial & independent",
                    body = "InkWell is an independent open-source project by Konge Skog (MIT License). It is not affiliated with, endorsed by, or sponsored by Mudita Sp. z o.o., GitHub, F-Droid, Codeberg, or any listed app developer.",
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "privacy") {
                LegalSection(
                    title = "Privacy policy",
                    body = "InkWell collects no personal data, has no accounts, no analytics, no ads, and no developer server. Preferences, caches, installed-app SHA-256 hashes, and any optional GitHub token stay strictly on-device (cloud backup is disabled). Clear app storage or uninstall to delete all local data.\n\nWhen browsing or downloading, your device connects directly to public third-party hosts (GitHub, Mudita Forum, F-Droid, Codeberg, or upstream APK URLs) under their own privacy policies. Your optional GitHub token is sent only to api.github.com and stripped on cross-host redirects.",
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "terms") {
                LegalSection(
                    title = "Third-party apps & disclaimer",
                    body = "InkWell is a catalog and installer client only—it does not host, audit, sign, or endorse third-party APKs. SHA-256 checks and permission previews are informational aids, not security guarantees. Installing apps or enabling Automatic updates (off by default) is at your own risk.\n\nInkWell and its catalog are provided \"AS IS\", without warranty of any kind, and the author is not liable for damages, data loss, or device issues from using InkWell or third-party software.",
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            item(key = "removal") {
                LegalSection(
                    title = "Attribution, removal & full docs",
                    body = "The GitHub catalog index stores only factual directory metadata and public links—forum descriptions, known issues, reviews, icons, screenshots, and binaries are loaded directly on-device from their original hosts. Community forum posts belong to their respective authors (CC BY-NC-SA 3.0 on forum.mudita.com). Authors or rights holders can request listing updates or removal anytime via GitHub Issues (kongeskog/inkwell).",
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButtonMMD(
                        onClick = { Installer.openExternalUrl(context, PRIVACY_URL) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        TextMMD("Open full Privacy Policy", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButtonMMD(
                        onClick = { Installer.openExternalUrl(context, TERMS_URL) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        TextMMD("Open full Terms of Use", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun LegalSection(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TextMMD(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        TextMMD(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            lineHeight = 20.sp,
        )
    }
}
