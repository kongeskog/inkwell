package com.kongeskog.inkwell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mudita.mmd.components.buttons.ButtonMMD
import com.mudita.mmd.components.buttons.OutlinedButtonMMD
import com.mudita.mmd.components.progress_indicator.CircularProgressIndicatorMMD
import com.mudita.mmd.components.text.TextMMD
import com.mudita.mmd.components.top_app_bar.TopAppBarMMD
import java.util.Locale

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun InkAppBar(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    TopAppBarMMD(
        title = {
            TextMMD(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Color.Black)
                }
            }
        },
        actions = { actions() },
    )
}

/** Crisp 1px dotted black divider (E Ink soft row separator matching InkApps & DESIGN.md). */
@Composable
fun DottedDivider(modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxWidth()
            .height(1.dp),
    ) {
        drawLine(
            color = Color.Black,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 5f), 0f),
        )
    }
}

/** Solid crisp black structural divider (1dp or 2dp). */
@Composable
fun SolidDivider(modifier: Modifier = Modifier, thickness: Dp = 1.dp) {
    Box(
        modifier
            .fillMaxWidth()
            .height(thickness)
            .background(Color.Black),
    )
}

/**
 * Rounded-square 2dp black bordered monochrome app icon. Falls back to the [installed] app's own
 * icon, then to a clean 2-letter monogram.
 */
@Composable
fun AppIconBox(
    name: String,
    iconUrl: String?,
    size: Dp = 48.dp,
    showIcon: Boolean = true,
    installed: InstalledIcon? = null,
) {
    val corner = when {
        size >= 64.dp -> 14.dp
        size <= 38.dp -> 8.dp
        else -> 10.dp
    }
    val innerPad = if (size <= 38.dp) 3.dp else 4.dp
    val shape = RoundedCornerShape(corner)
    val icon by rememberEinkIcon(iconUrl.takeIf { showIcon }, installed.takeIf { showIcon })
    val loaded = icon
    val drawOuterFrame = loaded == null || !loaded.hasOwnFrame

    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(Color.White)
            .then(if (drawOuterFrame) Modifier.border(2.dp, Color.Black, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (loaded != null) {
            Image(
                bitmap = loaded.bitmap,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (drawOuterFrame) Modifier.padding(innerPad) else Modifier)
                    .clip(RoundedCornerShape(if (drawOuterFrame) (corner - 3.dp).coerceAtLeast(3.dp) else corner)),
                contentScale = ContentScale.Fit,
            )
        } else {
            TextMMD(
                text = monogramFor(name),
                fontSize = when {
                    size >= 64.dp -> 24.sp
                    size <= 38.dp -> 13.sp
                    else -> 16.sp
                },
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

fun monogramFor(name: String): String {
    val words = name.trim().split(Regex("[\\s\\-_:|(]+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase(Locale.US)
        else -> "${words[0].first()}${words[1].first()}".uppercase(Locale.US)
    }
}

/** Crisp monochrome pill badge (outlined white or filled black for high-emphasis state like UPDATE). */
@Composable
fun PillBadge(text: String, filled: Boolean = false) {
    val shape = RoundedCornerShape(4.dp)
    val bg = if (filled) Color.Black else Color.White
    val fg = if (filled) Color.White else Color.Black
    Box(
        modifier = Modifier
            .background(bg, shape)
            .border(1.dp, Color.Black, shape)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        TextMMD(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Pure black-and-white E Ink dialog following DESIGN.md (instant, 3dp border, 0dp elevation). */
@Composable
fun EinkDialog(
    title: String,
    onDismiss: () -> Unit,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(10.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .background(Color.White, shape)
                .border(3.dp, Color.Black, shape)
                .padding(20.dp),
        ) {
            TextMMD(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(12.dp))
            body()
            Spacer(Modifier.height(20.dp))
            ButtonMMD(
                onClick = onPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                TextMMD(primaryLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            if (secondaryLabel != null && onSecondary != null) {
                Spacer(Modifier.height(10.dp))
                OutlinedButtonMMD(
                    onClick = onSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    border = BorderStroke(2.dp, Color.Black),
                ) {
                    TextMMD(secondaryLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

/** Global modal dialogs triggered by Installer state (unknown sources, SHA mismatch, signature conflict). */
@Composable
fun InstallerDialogs() {
    val context = LocalContext.current
    when (val s = Installer.state) {
        is InstallState.NeedsInstallPermission -> {
            EinkDialog(
                title = "Allow app installs",
                onDismiss = { Installer.dismissDialog() },
                primaryLabel = "Open settings",
                onPrimary = {
                    Installer.dismissDialog()
                    Installer.openUnknownSourcesSettings(context)
                },
                secondaryLabel = "Cancel",
                onSecondary = { Installer.dismissDialog() },
            ) {
                TextMMD(
                    text = "Android needs permission for InkWell to install downloaded APKs. Enable \"Allow from this source\", then return and tap Install.",
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 24.sp,
                )
            }
        }
        is InstallState.ChecksumMismatch -> {
            EinkDialog(
                title = "SHA-256 mismatch",
                onDismiss = { Installer.dismissDialog() },
                primaryLabel = "Cancel install",
                onPrimary = { Installer.dismissDialog() },
                secondaryLabel = "Install anyway",
                onSecondary = { Installer.proceedAfterChecksumMismatch(context) },
            ) {
                TextMMD(
                    text = "The downloaded APK does not match the checksum listed on the forum. This can happen if a developer updated a /latest/download/ link before the forum re-checked it — or if the file was modified.",
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 24.sp,
                )
                Spacer(Modifier.height(10.dp))
                TextMMD(
                    text = "Expected: ${s.expectedSha256.take(16)}…",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
                TextMMD(
                    text = "Actual:   ${s.actualSha256.take(16)}…",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        is InstallState.SignatureConflict -> {
            EinkDialog(
                title = "Signature mismatch",
                onDismiss = { Installer.dismissDialog() },
                primaryLabel = if (s.existingPackageName.isNotBlank()) "Uninstall existing" else "Close",
                onPrimary = {
                    val pkg = s.existingPackageName
                    Installer.dismissDialog()
                    if (pkg.isNotBlank()) Installer.launchUninstall(context, pkg)
                },
                secondaryLabel = if (s.existingPackageName.isNotBlank()) "Cancel" else null,
                onSecondary = { Installer.dismissDialog() },
            ) {
                TextMMD(
                    text = s.message,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 24.sp,
                )
                if (s.existingPackageName.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    TextMMD(
                        text = "Package: ${s.existingPackageName}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        else -> Unit
    }
}

/** Static centered empty/loading/error message with optional retry button. */
@Composable
fun CenteredState(
    text: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicatorMMD(modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(16.dp))
        }
        TextMMD(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            lineHeight = 24.sp,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            OutlinedButtonMMD(
                onClick = onAction,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                border = BorderStroke(2.dp, Color.Black),
            ) {
                TextMMD(actionLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

fun categoryIcon(categoryKey: String): ImageVector = when (categoryKey.lowercase()) {
    "utilities" -> Icons.Outlined.Build
    "communication" -> Icons.Outlined.ChatBubbleOutline
    "productivity" -> Icons.Outlined.CheckCircleOutline
    "music" -> Icons.Outlined.MusicNote
    "navigation" -> Icons.Outlined.Explore
    "health" -> Icons.Outlined.FavoriteBorder
    "news" -> Icons.AutoMirrored.Outlined.Article
    "weather" -> Icons.Outlined.Cloud
    "education" -> Icons.Outlined.School
    "entertainment" -> Icons.Outlined.SportsEsports
    "finance" -> Icons.Outlined.AccountBalance
    "tools" -> Icons.Outlined.Handyman
    "custom" -> Icons.Outlined.Code
    else -> Icons.Outlined.Apps
}

fun formatBytes(bytes: Long): String {
    if (bytes < 0L) return ""
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

fun formatAge(epochMs: Long): String {
    val mins = ((System.currentTimeMillis() - epochMs) / 60_000L).coerceAtLeast(0L)
    return when {
        mins < 1L -> "just now"
        mins < 60L -> "${mins}m ago"
        mins < 1440L -> "${mins / 60L}h ago"
        else -> "${mins / 1440L}d ago"
    }
}

fun formatShortDate(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return iso.take(10) // YYYY-MM-DD
}

fun formatStars(rating: Int): String {
    val clamped = rating.coerceIn(0, 5)
    return "★".repeat(clamped) + "☆".repeat(5 - clamped)
}

fun formatRatingSummary(avg: Double?, count: Int): String {
    if (avg == null || (avg <= 0.0 && count == 0)) return if (count > 0) "$count ratings" else "Unrated"
    val formatted = String.format(Locale.US, "%.1f", avg)
    return if (count > 0) "$formatted★ ($count)" else "$formatted★"
}

fun formatVersionTag(version: String): String {
    val v = version.trim()
    if (v.isEmpty()) return ""
    return if (v.startsWith("v", ignoreCase = true)) v else "v$v"
}

fun linkedByLabel(linkedBy: String): String = when (linkedBy) {
    "self" -> "This app"
    "sha256" -> "Matched by SHA-256"
    "install" -> "Installed via InkWell"
    "fdroid_id" -> "Matched by F-Droid ID"
    "play_id", "package_id" -> "Matched by package ID"
    "repo_slug" -> "Matched by repo"
    "label" -> "Matched by name"
    "manual" -> "Linked manually"
    else -> "Installed"
}
