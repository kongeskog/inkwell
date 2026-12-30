package com.kongeskog.inkwell

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.security.MessageDigest

enum class ImageKind(val maxDim: Int, val contrast: Float) {
    ICON(128, 1.35f),
    SCREENSHOT(640, 1.15f),
}

/**
 * Lightweight bounded in-memory + disk image cache with monochrome high-contrast
 * E Ink processing. Zero third-party image loader dependencies.
 */
object ImageCache {
    private const val MAX_DISK_BYTES = 20L * 1024L * 1024L

    private val mem = object : LruCache<String, Bitmap>(6 * 1024) { // 6 MB in KB
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private lateinit var dir: File

    fun init(context: Context) {
        dir = File(context.cacheDir, "img_cache").apply { mkdirs() }
    }

    private fun cacheKey(url: String, kind: ImageKind): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${kind.name}:$url".toByteArray())
            .toHex()
        return "${kind.name.lowercase()}_${digest.take(24)}"
    }

    fun getMemory(url: String, kind: ImageKind): Bitmap? = mem.get(cacheKey(url, kind))

    suspend fun load(url: String, kind: ImageKind): Bitmap? {
        val key = cacheKey(url, kind)
        mem.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            val file = File(dir, "$key.png")
            if (file.exists() && file.length() > 0) {
                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                if (bmp != null) {
                    file.setLastModified(System.currentTimeMillis())
                    mem.put(key, bmp)
                    return@withContext bmp
                }
                file.delete()
            }

            try {
                val bytes = Net.getBytes(url, maxBytes = if (kind == ImageKind.ICON) 2 * 1024 * 1024 else 5 * 1024 * 1024)
                val decoded = decodeImage(bytes, url, kind.maxDim) ?: return@withContext null
                val processed = toEinkMonochrome(decoded, kind.contrast)
                if (processed !== decoded) decoded.recycle()

                val tmp = File(dir, "$key.tmp")
                tmp.outputStream().use { processed.compress(Bitmap.CompressFormat.PNG, 90, it) }
                if (!tmp.renameTo(file)) tmp.delete()
                pruneDiskIfNeeded()

                mem.put(key, processed)
                processed
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun installedKey(app: InstalledIcon) = "installed:${app.packageName}:${app.versionCode}"

    fun getInstalledMemory(app: InstalledIcon): Bitmap? = mem.get(installedKey(app))

    /** The installed app's own launcher icon, processed like the catalog icons. No network. */
    suspend fun loadInstalled(context: Context, app: InstalledIcon): Bitmap? {
        getInstalledMemory(app)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val size = ImageKind.ICON.maxDim
                val raw = context.packageManager.getApplicationIcon(app.packageName).toBitmap(size, size)
                val processed = toEinkMonochrome(raw, ImageKind.ICON.contrast)
                if (processed !== raw) raw.recycle()
                mem.put(installedKey(app), processed)
                processed
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun decodeImage(bytes: ByteArray, url: String, maxDim: Int): Bitmap? {
        if (isLikelySvg(bytes, url)) {
            decodeSvg(bytes, maxDim)?.let { return it }
        }
        decodeSampled(bytes, maxDim)?.let { return it }
        // Fallback: if BitmapFactory could not decode it (e.g. SVG served without .svg suffix), try SVG.
        return if (!isLikelySvg(bytes, url)) decodeSvg(bytes, maxDim) else null
    }

    internal fun isLikelySvg(bytes: ByteArray, url: String = ""): Boolean {
        val path = try {
            URI(url.trim()).path?.lowercase().orEmpty()
        } catch (_: Exception) {
            url.lowercase()
        }
        if (path.endsWith(".svg")) return true
        val limit = minOf(bytes.size, 512)
        if (limit < 4) return false
        val head = String(bytes, 0, limit, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').lowercase()
        return head.startsWith("<svg") ||
            head.startsWith("<!doctype svg") ||
            (head.startsWith("<?xml") && head.contains("<svg")) ||
            head.contains("<svg ") ||
            head.contains("<svg>")
    }

    private fun decodeSvg(bytes: ByteArray, maxDim: Int): Bitmap? = try {
        val svg = SVG.getFromInputStream(ByteArrayInputStream(bytes)) ?: return null
        val viewBox = svg.documentViewBox
        val rawW = when {
            viewBox != null && viewBox.width() > 0f -> viewBox.width()
            svg.documentWidth > 0f -> svg.documentWidth
            else -> maxDim.toFloat()
        }
        val rawH = when {
            viewBox != null && viewBox.height() > 0f -> viewBox.height()
            svg.documentHeight > 0f -> svg.documentHeight
            else -> maxDim.toFloat()
        }
        if (viewBox == null && rawW > 0f && rawH > 0f) {
            svg.setDocumentViewBox(0f, 0f, rawW, rawH)
        }
        val scale = maxDim.toFloat() / maxOf(rawW, rawH).coerceAtLeast(1f)
        val w = (rawW * scale).toInt().coerceIn(1, maxDim)
        val h = (rawH * scale).toInt().coerceIn(1, maxDim)
        svg.setDocumentWidth(w.toFloat())
        svg.setDocumentHeight(h.toFloat())

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        svg.renderToCanvas(canvas)
        bmp
    } catch (_: Throwable) {
        null
    }

    private fun decodeSampled(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val largest = maxOf(raw.width, raw.height)
        if (largest <= maxDim) return raw
        val scale = maxDim.toFloat() / largest.toFloat()
        val w = (raw.width * scale).toInt().coerceAtLeast(1)
        val h = (raw.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(raw, w, h, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    /** Composites transparency onto pure white and converts to crisp high-contrast greyscale for E Ink. */
    private fun toEinkMonochrome(src: Bitmap, contrast: Float): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)

        val sat = ColorMatrix().apply { setSaturation(0f) }
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val con = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        sat.postConcat(con)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(sat)
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun pruneDiskIfNeeded() {
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_BYTES) return
        val sorted = files.sortedBy { it.lastModified() }
        for (f in sorted) {
            if (total <= MAX_DISK_BYTES * 3 / 4) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    fun cacheSizeBytes(): Long = if (::dir.isInitialized) {
        dir.listFiles()?.sumOf { it.length() } ?: 0L
    } else {
        0L
    }

    fun clear() {
        mem.evictAll()
        if (::dir.isInitialized) {
            dir.listFiles()?.forEach { it.delete() }
        }
    }
}

/** Points at the icon of an installed app; the version makes an update load the new icon. */
data class InstalledIcon(val packageName: String, val versionCode: Long)

data class EinkIcon(val bitmap: ImageBitmap, val hasOwnFrame: Boolean)

/**
 * Returns true if an icon bitmap already draws its own dark border/frame around all four edges
 * (e.g., Mudita-styled rounded-square icons like Calendar, Notes, Calm QR, Stocks), so we avoid
 * drawing a redundant double border around it.
 */
fun bitmapHasOwnFrame(bmp: Bitmap): Boolean {
    val w = bmp.width
    val h = bmp.height
    if (w < 16 || h < 16) return false
    val bandX = (w * 0.16f).toInt().coerceAtLeast(2)
    val bandY = (h * 0.16f).toInt().coerceAtLeast(2)
    val xStart = (w * 0.28f).toInt()
    val xEnd = (w * 0.72f).toInt()
    val yStart = (h * 0.28f).toInt()
    val yEnd = (h * 0.72f).toInt()

    fun isDark(px: Int): Boolean {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return (r + g + b) < 360
    }

    fun hasHorizontalSpan(yRange: IntRange): Boolean {
        val samples = 12
        var hits = 0
        for (i in 0 until samples) {
            val x = xStart + ((xEnd - xStart) * i) / (samples - 1)
            var found = false
            for (y in yRange) {
                if (isDark(bmp.getPixel(x, y))) {
                    found = true
                    break
                }
            }
            if (found) hits++
        }
        return hits >= 9
    }

    fun hasVerticalSpan(xRange: IntRange): Boolean {
        val samples = 12
        var hits = 0
        for (i in 0 until samples) {
            val y = yStart + ((yEnd - yStart) * i) / (samples - 1)
            var found = false
            for (x in xRange) {
                if (isDark(bmp.getPixel(x, y))) {
                    found = true
                    break
                }
            }
            if (found) hits++
        }
        return hits >= 9
    }

    return hasHorizontalSpan(0 until bandY) &&
        hasHorizontalSpan((h - bandY) until h) &&
        hasVerticalSpan(0 until bandX) &&
        hasVerticalSpan((w - bandX) until w)
}

@Composable
fun rememberEinkBitmap(url: String?, kind: ImageKind): State<ImageBitmap?> {
    val state = remember(url, kind) {
        val cached = if (!url.isNullOrBlank()) ImageCache.getMemory(url, kind)?.asImageBitmap() else null
        mutableStateOf(cached)
    }
    LaunchedEffect(url, kind) {
        if (url.isNullOrBlank() || state.value != null) return@LaunchedEffect
        val bmp = ImageCache.load(url, kind)
        if (bmp != null) state.value = bmp.asImageBitmap()
    }
    return state
}

/** The icon at [url], or the [installed] app's own icon when there is none or it can't be loaded. */
@Composable
fun rememberEinkIcon(url: String?, installed: InstalledIcon? = null): State<EinkIcon?> {
    val context = LocalContext.current
    val state = remember(url, installed) {
        val cached = if (!url.isNullOrBlank()) {
            ImageCache.getMemory(url, ImageKind.ICON)
        } else {
            installed?.let { ImageCache.getInstalledMemory(it) }
        }
        mutableStateOf(cached?.let { EinkIcon(it.asImageBitmap(), bitmapHasOwnFrame(it)) })
    }
    LaunchedEffect(url, installed) {
        if (state.value != null) return@LaunchedEffect
        val bmp = url?.ifBlank { null }?.let { ImageCache.load(it, ImageKind.ICON) }
            ?: installed?.let { ImageCache.loadInstalled(context, it) }
        if (bmp != null) state.value = EinkIcon(bmp.asImageBitmap(), bitmapHasOwnFrame(bmp))
    }
    return state
}
