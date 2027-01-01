package com.kongeskog.inkwell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudita.mmd.components.bottom_sheet.ModalBottomSheetMMD
import com.mudita.mmd.components.bottom_sheet.rememberModalBottomSheetMMDState
import com.mudita.mmd.components.buttons.ButtonMMD
import com.mudita.mmd.components.buttons.OutlinedButtonMMD
import com.mudita.mmd.components.cards.CardMMD
import com.mudita.mmd.components.progress_indicator.LinearProgressIndicatorMMD
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.text_field.TextFieldMMD

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun InstalledTab(
    listState: LazyListState,
    onOpenApp: (CatalogApp) -> Unit,
    onLinkPackageToCatalog: (InstalledAppInfo) -> Unit,
    onLinkPackageToCustomSource: (InstalledAppInfo) -> Unit,
) {
    val context = LocalContext.current
    val selfPkg = context.packageName
    val catalogByKey = remember(Repo.catalog) { Repo.catalog.associateBy { it.appKey } }
    val bindings = Repo.bindings
    val updates = Repo.updates
    val installedApps = Repo.installedApps
    val installedByPkg = remember(installedApps) { installedApps.associateBy { it.packageName } }
    val showIcons = Repo.settings.showIconsInBrowse
    val selfCatalogUpdate = remember(updates, selfPkg) {
        updates.values.firstOrNull { it.packageName == selfPkg }
    }
    val selfCatalogApp = remember(catalogByKey, bindings, selfPkg) {
        bindings.values.firstOrNull { it.packageName == selfPkg }?.let { catalogByKey[it.appKey] }
    }
    val selfRelease = Repo.selfUpdateRelease ?: selfCatalogUpdate?.resolved
    val selfHasUpdate = selfRelease != null || selfCatalogUpdate != null
    val selfInstallState = Installer.state.takeIf {
        val k = Installer.appKeyOf(it)
        k == Repo.SELF_APP_KEY || (selfCatalogApp != null && k == selfCatalogApp.appKey)
    }

    val appsWithUpdates = remember(catalogByKey, updates, selfPkg) {
        updates.values
            .filter { it.packageName != selfPkg }
            .mapNotNull { cand -> catalogByKey[cand.appKey]?.let { it to cand } }
            .sortedBy { it.first.name.lowercase() }
    }
    val upToDateApps = remember(catalogByKey, bindings, updates, selfPkg) {
        bindings.values
            .filter { it.packageName != selfPkg && it.appKey !in updates }
            .mapNotNull { b -> catalogByKey[b.appKey]?.let { it to b } }
            .sortedBy { it.first.name.lowercase() }
    }
    val boundPackages = remember(bindings) { bindings.values.map { it.packageName }.toSet() }
    val otherSideloaded = remember(installedApps, boundPackages, selfPkg) {
        installedApps.filter { it.packageName != selfPkg && it.packageName !in boundPackages }
    }

    val totalUpdates = appsWithUpdates.size + if (selfHasUpdate) 1 else 0
    val installedSectionCount = upToDateApps.size + if (!selfHasUpdate) 1 else 0

    // Scroll to the top whenever newly discovered updates appear so they aren't pushed above the fold.
    LaunchedEffect(totalUpdates) {
        if (totalUpdates > 0) {
            listState.scrollToItem(0)
        }
    }

    // The note goes in above the first row; bring it into view unless the list is scrolled down.
    val checkWarning = Repo.updateCheckWarning
    LaunchedEffect(checkWarning) {
        if (checkWarning != null && listState.firstVisibleItemIndex <= 1) {
            listState.scrollToItem(0)
        }
    }

    // An update started here is followed here: its row moves down to Installed by itself, so the
    // finished state has nothing left to say (and a silent update waits until it is cleared).
    val installState = Installer.state
    val installing = Installer.updatingAll || Installer.isBusy(installState)
    LaunchedEffect(installState) {
        if (installState is InstallState.Succeeded || installState is InstallState.Cancelled) {
            Installer.resetIfFinished()
        }
    }

    // Keep other sideloaded apps collapsed by default so Updates & matched apps stay focused.
    var showOther by remember { mutableStateOf(false) }
    var selectedOther by remember { mutableStateOf<InstalledAppInfo?>(null) }
    var inkwellSheetOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // Stable single-button update header (no shifting status lines popping in/out)
        val checkButtonLabel = when {
            Repo.checkingUpdates -> Repo.updateCheckStatus.ifBlank { "Checking for updates…" }
            Repo.updateCheckStatus.isNotBlank() -> "Check for updates · ${Repo.updateCheckStatus}"
            else -> "Check for updates"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButtonMMD(
                onClick = { Repo.checkAllUpdates() },
                enabled = !Repo.checkingUpdates,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                border = BorderStroke(2.dp, Color.Black),
            ) {
                TextMMD(
                    text = checkButtonLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SolidDivider(thickness = 1.dp)

        ScrollList(Modifier.weight(1f), state = listState) {
            if (checkWarning != null) {
                item(key = "check_warning") {
                    TextMMD(
                        text = checkWarning,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    )
                    DottedDivider(Modifier.padding(start = 16.dp))
                }
            }
            if (totalUpdates > 0) {
                item(key = "hdr_updates") {
                    SectionHeader("Updates available ($totalUpdates)") {
                        if (Installer.updatingAll) {
                            HeaderButton("Stop after this one", enabled = Installer.waitingKeys.isNotEmpty()) { Installer.stopUpdateAll() }
                        } else if (totalUpdates > 1) {
                            HeaderButton("Update all", enabled = !installing) {
                                val updates = appsWithUpdates.map { (app, cand) ->
                                    app.appKey to { Installer.startInstall(context, app, preResolved = cand.resolved) }
                                }
                                // InkWell itself comes last: being replaced ends it, and the queue with it.
                                val self = when {
                                    !selfHasUpdate -> null
                                    selfRelease != null ->
                                        Repo.SELF_APP_KEY to { Installer.startDirectResolvedInstall(context, Repo.SELF_APP_KEY, selfRelease) }
                                    selfCatalogApp != null ->
                                        selfCatalogApp.appKey to { Installer.startInstall(context, selfCatalogApp) }
                                    else -> null
                                }
                                Installer.startUpdateAll(updates + listOfNotNull(self))
                            }
                        }
                    }
                }
                if (selfHasUpdate) {
                    item(key = "upd_self_inkwell") {
                        InkWellSelfRow(
                            updateVersion = selfRelease?.versionName ?: selfCatalogUpdate?.availableVersion,
                            installState = selfInstallState,
                            canUpdate = !installing,
                            onClick = { inkwellSheetOpen = true },
                            onUpdate = {
                                when {
                                    selfRelease != null ->
                                        Installer.startDirectResolvedInstall(context, Repo.SELF_APP_KEY, selfRelease)
                                    selfCatalogApp != null ->
                                        Installer.startInstall(context, selfCatalogApp)
                                    else -> Repo.checkSelfUpdate()
                                }
                            },
                            onDelete = { Installer.launchUninstall(context, context.packageName) },
                        )
                        DottedDivider(Modifier.padding(start = 16.dp))
                    }
                }
                items(appsWithUpdates, key = { "upd_${it.first.appKey}" }) { (app, cand) ->
                    UpdateAppRow(
                        app = app,
                        candidate = cand,
                        installedIcon = bindings[app.appKey]?.installedIcon,
                        showIcon = showIcons,
                        installState = installState.takeIf { Installer.appKeyOf(it) == app.appKey },
                        // One install at a time: starting another would cancel the one running.
                        canUpdate = !installing,
                        note = if (app.appKey in Installer.waitingKeys) "Waiting…" else Installer.updateAllFailures[app.appKey],
                        onOpen = { onOpenApp(app) },
                        onUpdate = { Installer.startInstall(context, app, preResolved = cand.resolved) },
                        onDelete = { Installer.launchUninstall(context, cand.packageName) },
                    )
                    DottedDivider(Modifier.padding(start = 16.dp))
                }
            }

            item(key = "hdr_installed") {
                SectionHeader("Installed ($installedSectionCount)")
            }

            if (!selfHasUpdate) {
                item(key = "ok_self_inkwell") {
                    InkWellSelfRow(
                        updateVersion = null,
                        installState = selfInstallState,
                        canUpdate = !installing,
                        onClick = { inkwellSheetOpen = true },
                        onUpdate = { Repo.checkSelfUpdate() },
                        onDelete = { Installer.launchUninstall(context, context.packageName) },
                    )
                    DottedDivider(Modifier.padding(start = 16.dp))
                }
            }

            items(upToDateApps, key = { "ok_${it.first.appKey}" }) { (app, binding) ->
                UpToDateRow(
                    app = app,
                    binding = binding,
                    installedLabel = installedByPkg[binding.packageName]?.label,
                    showIcon = showIcons,
                    onClick = { onOpenApp(app) },
                    onDelete = { Installer.launchUninstall(context, binding.packageName) },
                )
                DottedDivider(Modifier.padding(start = 16.dp))
            }

            if (otherSideloaded.isNotEmpty()) {
                item(key = "hdr_other") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clickable { showOther = !showOther }
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextMMD(
                            text = "Other sideloaded apps (${otherSideloaded.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        TextMMD(
                            text = if (showOther) "Hide ▲" else "Show ▼",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    SolidDivider(Modifier.padding(start = 16.dp), thickness = 1.dp)
                }
                if (showOther) {
                    items(otherSideloaded, key = { "oth_${it.packageName}" }) { info ->
                        OtherInstalledRow(
                            info = info,
                            showIcon = showIcons,
                            onClick = { selectedOther = info },
                            onDelete = { Installer.launchUninstall(context, info.packageName) },
                        )
                        DottedDivider(Modifier.padding(start = 16.dp))
                    }
                }
            }
        }
    }

    if (inkwellSheetOpen) {
        val sheetState = rememberModalBottomSheetMMDState(skipPartiallyExpanded = true)
        ModalBottomSheetMMD(onDismissRequest = { inkwellSheetOpen = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextMMD(
                    text = "InkWell",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                TextMMD(
                    text = "${formatVersionTag(BuildConfig.VERSION_NAME)} · ${context.packageName}",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextMMD(
                    text = Repo.selfUpdateStatus ?: "Updates via github.com/kongeskog/inkwell",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                if (selfRelease != null) {
                    ButtonMMD(
                        onClick = {
                            inkwellSheetOpen = false
                            Installer.startDirectResolvedInstall(context, Repo.SELF_APP_KEY, selfRelease)
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        TextMMD(
                            text = "Update to ${formatVersionTag(selfRelease.versionName)}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                } else {
                    OutlinedButtonMMD(
                        onClick = { Repo.checkSelfUpdate() },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        TextMMD("Check for update", style = MaterialTheme.typography.labelLarge)
                    }
                }
                OutlinedButtonMMD(
                    onClick = {
                        inkwellSheetOpen = false
                        Installer.launchUninstall(context, context.packageName)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("Uninstall InkWell", style = MaterialTheme.typography.labelLarge)
                }
                ButtonMMD(
                    onClick = { inkwellSheetOpen = false },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    TextMMD("Close", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    val chosen = selectedOther
    if (chosen != null) {
        val perms = Installed.summarizePermissions(chosen.permissions)
        val sheetState = rememberModalBottomSheetMMDState(skipPartiallyExpanded = true)
        ModalBottomSheetMMD(onDismissRequest = { selectedOther = null }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextMMD(
                    text = chosen.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                TextMMD(
                    text = "${formatVersionTag(chosen.versionName)} · ${chosen.packageName}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (chosen.sha256.length >= 12) {
                    TextMMD(
                        text = "SHA-256: ${chosen.sha256.take(12)}…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextMMD(
                    text = if (perms.isOffline) "Offline (no Internet permission)"
                    else "Permissions: ${perms.groups.joinToString(", ").ifBlank { "Standard" }}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                ButtonMMD(
                    onClick = {
                        selectedOther = null
                        onLinkPackageToCustomSource(chosen)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    TextMMD("Link to GitHub / F-Droid", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButtonMMD(
                    onClick = {
                        selectedOther = null
                        onLinkPackageToCatalog(chosen)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("Link to catalog app", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButtonMMD(
                    onClick = {
                        selectedOther = null
                        Installer.launchApp(context, chosen.packageName)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("Open app", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButtonMMD(
                    onClick = {
                        selectedOther = null
                        Installer.launchUninstall(context, chosen.packageName)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("Uninstall", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButtonMMD(
                    onClick = { selectedOther = null },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD("Cancel", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextMMD(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            action()
        }
        Spacer(Modifier.height(4.dp))
        SolidDivider(thickness = 1.dp)
    }
}

@Composable
private fun HeaderButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButtonMMD(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.padding(end = 12.dp).height(42.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        border = BorderStroke(2.dp, Color.Black),
    ) {
        TextMMD(label, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun InkWellSelfRow(
    updateVersion: String?,
    installState: InstallState?,
    canUpdate: Boolean,
    onClick: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_inkwell),
                contentDescription = null,
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TextMMD(
                        text = "InkWell",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    PillBadge("THIS APP")
                }
                val sub = when {
                    !updateVersion.isNullOrBlank() ->
                        "${formatVersionTag(BuildConfig.VERSION_NAME)} → ${formatVersionTag(updateVersion)} · GitHub"
                    !Repo.selfUpdateStatus.isNullOrBlank() -> Repo.selfUpdateStatus!!
                    else -> "${formatVersionTag(BuildConfig.VERSION_NAME)} · github.com/kongeskog/inkwell"
                }
                TextMMD(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!updateVersion.isNullOrBlank() && installState !is InstallState.Downloading && installState !is InstallState.Verifying) {
                Spacer(Modifier.width(6.dp))
                ButtonMMD(
                    onClick = onUpdate,
                    enabled = canUpdate,
                    modifier = Modifier.height(42.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    TextMMD("Update", fontSize = 13.sp, maxLines = 1)
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Uninstall InkWell",
                    tint = Color.Black,
                )
            }
        }

        InstallProgress(installState)
    }
}

/** How far an install has come, under the row it was started from. */
@Composable
private fun InstallProgress(installState: InstallState?) {
    if (installState is InstallState.Resolving) {
        Spacer(Modifier.height(6.dp))
        TextMMD(
            text = installState.label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
        )
    } else if (installState is InstallState.Downloading) {
        val pct = installState.percent
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicatorMMD(
            progress = { (pct ?: 0) / 100f },
            modifier = Modifier.fillMaxWidth().height(8.dp),
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextMMD(
                text = "Downloading ${formatBytes(installState.bytesRead)}" +
                    if (pct != null) " ($pct%)" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            TextMMD(
                text = "Cancel",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { Installer.cancelActive() }.padding(4.dp),
            )
        }
    } else if (installState is InstallState.Verifying || installState is InstallState.Installing) {
        Spacer(Modifier.height(6.dp))
        TextMMD(
            text = if (installState is InstallState.Verifying) "Verifying APK…" else "Confirm install on system prompt…",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
        )
    } else if (installState is InstallState.Failed) {
        Spacer(Modifier.height(6.dp))
        TextMMD(
            text = installState.message,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun UpdateAppRow(
    app: CatalogApp,
    candidate: UpdateCandidate,
    installedIcon: InstalledIcon?,
    showIcon: Boolean,
    installState: InstallState?,
    canUpdate: Boolean,
    note: String?,
    onOpen: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 16.dp, end = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconBox(
                name = app.name,
                iconUrl = app.iconUrl,
                size = 44.dp,
                showIcon = showIcon,
                installed = installedIcon,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextMMD(
                    text = app.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextMMD(
                    text = "${formatVersionTag(candidate.installedVersion)} → ${formatVersionTag(candidate.availableVersion)}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                PillBadge(candidate.sourceLabel)
            }
            Spacer(Modifier.width(4.dp))
            ButtonMMD(
                onClick = onUpdate,
                enabled = canUpdate,
                modifier = Modifier.height(42.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            ) {
                TextMMD("Update", fontSize = 13.sp, maxLines = 1)
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Uninstall ${app.name}",
                    tint = Color.Black,
                )
            }
        }
        if (installState != null && installState !is InstallState.Succeeded && installState !is InstallState.Cancelled) {
            InstallProgress(installState)
            Spacer(Modifier.height(12.dp))
        } else if (note != null) {
            TextMMD(text = note, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun UpToDateRow(
    app: CatalogApp,
    binding: AppBinding,
    installedLabel: String?,
    showIcon: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val showAlias = !installedLabel.isNullOrBlank() && !Installed.labelsMatch(app.name, installedLabel)
    val subLine = if (showAlias) {
        "${formatVersionTag(binding.installedVersionName)} · Installed as $installedLabel"
    } else {
        "${formatVersionTag(binding.installedVersionName)} · ${linkedByLabel(binding.linkedBy)}"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(76.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBox(
            name = app.name,
            iconUrl = app.iconUrl,
            size = 44.dp,
            showIcon = showIcon,
            installed = binding.installedIcon,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TextMMD(
                text = app.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextMMD(
                text = subLine,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = "Uninstall ${app.name}",
                tint = Color.Black,
            )
        }
    }
}

@Composable
private fun OtherInstalledRow(
    info: InstalledAppInfo,
    showIcon: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBox(
            name = info.label,
            iconUrl = null,
            size = 40.dp,
            showIcon = showIcon,
            installed = InstalledIcon(info.packageName, info.versionCode),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TextMMD(
                text = info.label,
                fontSize = 16.sp,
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
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = "Uninstall ${info.label}",
                tint = Color.Black,
            )
        }
    }
}

@Composable
fun LinkCatalogAppScreen(
    installed: InstalledAppInfo,
    onBack: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val catalog = Repo.catalog
    val filtered = remember(catalog, query) {
        val q = query.trim().lowercase()
        catalog
            .filter { q.isEmpty() || it.name.lowercase().contains(q) || it.username.lowercase().contains(q) }
            .sortedBy { it.name.lowercase() }
    }

    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Link ${installed.label}", onBack = onBack)
        SolidDivider(thickness = 2.dp)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            TextFieldMMD(
                value = query,
                onValueChange = { query = it },
                placeholder = { TextMMD("Filter catalog apps") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SolidDivider(thickness = 1.dp)
        ScrollList(Modifier.weight(1f)) {
            items(filtered, key = { it.appKey }) { app ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(68.dp)
                        .clickable {
                            Repo.bindManually(app.appKey, installed)
                            onBack()
                        }
                        .padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        TextMMD(
                            text = app.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextMMD(
                            text = "${app.displayCategory} · ${formatVersionTag(app.apkVersion)}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButtonMMD(
                        onClick = {
                            Repo.bindManually(app.appKey, installed)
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

@Composable
fun LinkCustomSourceScreen(
    installed: InstalledAppInfo,
    onBack: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var searchResults by remember { mutableStateOf<List<Resolver.GitHubRepoSearchResult>>(emptyList()) }

    val searchTerm = input.trim().ifBlank { installed.label }

    Column(Modifier.fillMaxSize()) {
        InkAppBar(title = "Track ${installed.label}", onBack = onBack)
        SolidDivider(thickness = 2.dp)

        ScrollList(Modifier.weight(1f)) {
            item(key = "app_info") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextMMD(
                        text = "${formatVersionTag(installed.versionName)} · ${installed.packageName}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextMMD(
                        text = "Link this installed app to F-Droid, GitHub, or Codeberg so InkWell can track and install updates for it.",
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 20.sp,
                    )
                }
                SolidDivider(thickness = 1.dp)
            }

            item(key = "fdroid_quick") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp, top = 14.dp),
                ) {
                    CardMMD(
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextMMD(
                                text = "F-Droid (1-tap lookup)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            TextMMD(
                                text = "Checks f-droid.org for ${installed.packageName} automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 20.sp,
                            )
                            OutlinedButtonMMD(
                                onClick = {
                                    if (busy) return@OutlinedButtonMMD
                                    busy = true
                                    statusMessage = "Checking F-Droid for ${installed.packageName}…"
                                    Repo.checkAndLinkInstalledViaFDroid(installed) { res ->
                                        busy = false
                                        res.onSuccess {
                                            onBack()
                                        }.onFailure { err ->
                                            statusMessage = err.message ?: "Not found on F-Droid."
                                        }
                                    }
                                },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                border = BorderStroke(2.dp, Color.Black),
                            ) {
                                TextMMD(
                                    text = if (busy) "Working…" else "Check & link via F-Droid",
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "custom_input") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp, top = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextMMD(
                        text = "GitHub, Codeberg, or F-Droid URL",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    TextFieldMMD(
                        value = input,
                        onValueChange = {
                            input = it
                            statusMessage = null
                        },
                        placeholder = { TextMMD("owner/repo or URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ButtonMMD(
                        onClick = {
                            if (busy) return@ButtonMMD
                            busy = true
                            statusMessage = "Checking release…"
                            Repo.linkInstalledToCustomSource(installed, input) { res ->
                                busy = false
                                res.onSuccess {
                                    onBack()
                                }.onFailure { err ->
                                    statusMessage = err.message ?: "Invalid source"
                                }
                            }
                        },
                        enabled = !busy && input.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                    ) {
                        TextMMD(
                            text = if (busy) "Linking…" else "Link source",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    OutlinedButtonMMD(
                        onClick = {
                            if (busy) return@OutlinedButtonMMD
                            busy = true
                            statusMessage = "Searching GitHub for \"$searchTerm\"…"
                            Repo.searchGitHubRepos(searchTerm) { res ->
                                busy = false
                                res.onSuccess { list ->
                                    searchResults = list
                                    statusMessage = if (list.isEmpty()) {
                                        "No GitHub repositories found for \"$searchTerm\"."
                                    } else {
                                        null
                                    }
                                }.onFailure { err ->
                                    statusMessage = err.message ?: "GitHub search failed"
                                }
                            }
                        },
                        enabled = !busy && searchTerm.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        border = BorderStroke(2.dp, Color.Black),
                    ) {
                        TextMMD(
                            text = "Search GitHub for \"$searchTerm\"",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!statusMessage.isNullOrBlank()) {
                        TextMMD(
                            text = statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 20.sp,
                        )
                    }
                }
            }

            if (searchResults.isNotEmpty()) {
                item(key = "hdr_gh_results") {
                    SectionHeader("GitHub repositories (${searchResults.size})")
                }
                items(searchResults, key = { "gh_${it.slug.lowercase()}" }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(78.dp)
                            .clickable(enabled = !busy) {
                                busy = true
                                statusMessage = "Linking ${item.slug}…"
                                Repo.linkInstalledToParsedSource(
                                    installed = installed,
                                    parsed = Resolver.ParsedCustomSource(
                                        sourceType = CustomSourceType.GITHUB,
                                        owner = item.owner,
                                        repo = item.repo,
                                    ),
                                ) { res ->
                                    busy = false
                                    res.onSuccess { onBack() }
                                        .onFailure { err -> statusMessage = err.message ?: "Link failed" }
                                }
                            }
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextMMD(
                                text = item.slug,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextMMD(
                                text = buildString {
                                    append("★ ${item.stars}")
                                    if (item.description.isNotBlank()) {
                                        append(" · ")
                                        append(item.description)
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButtonMMD(
                            onClick = {
                                if (busy) return@OutlinedButtonMMD
                                busy = true
                                statusMessage = "Linking ${item.slug}…"
                                Repo.linkInstalledToParsedSource(
                                    installed = installed,
                                    parsed = Resolver.ParsedCustomSource(
                                        sourceType = CustomSourceType.GITHUB,
                                        owner = item.owner,
                                        repo = item.repo,
                                    ),
                                ) { res ->
                                    busy = false
                                    res.onSuccess { onBack() }
                                        .onFailure { err -> statusMessage = err.message ?: "Link failed" }
                                }
                            },
                            enabled = !busy,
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
