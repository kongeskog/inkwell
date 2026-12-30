package com.kongeskog.inkwell

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

class HttpError(
    val code: Int,
    message: String,
    /** When GitHub's request limit starts afresh (epoch millis); null if the limit isn't the cause. */
    val gitHubLimitResetAt: Long? = null,
) : IOException(message)

data class HttpResponse(
    val code: Int,
    val body: String,
    val etag: String?,
    val finalUrl: String,
)

data class DownloadResult(
    val file: File,
    val sha256: String,
    val bytes: Long,
)

/**
 * Lightweight stdlib HttpURLConnection client with manual cross-host redirect handling,
 * ETag support, cooperative cancellation, and streaming SHA-256 verification.
 */
object Net {
    const val USER_AGENT = "InkWell/1.0 (Mudita Kompakt; +https://github.com/kongeskog/inkwell)"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 35_000
    private const val MAX_REDIRECTS = 5

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        etag: String? = null,
    ): HttpResponse {
        val reqHeaders = LinkedHashMap<String, String>()
        reqHeaders["User-Agent"] = USER_AGENT
        reqHeaders.putAll(headers)
        if (!etag.isNullOrBlank()) {
            reqHeaders["If-None-Match"] = etag
        }

        val conn = openFollowingRedirects(url, reqHeaders, READ_TIMEOUT_MS)
        try {
            val code = conn.responseCode
            val respEtag = conn.getHeaderField("ETag")
            val finalUrl = conn.url.toString()
            log("GET ${conn.url.host}${conn.url.path} -> $code")
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return HttpResponse(code, "", respEtag ?: etag, finalUrl)
            }
            if (code !in 200..299) {
                throw HttpError(code, friendlyMessage(code, conn.url.host), gitHubLimitResetAt(conn, code))
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return HttpResponse(code, body, respEtag, finalUrl)
        } finally {
            conn.disconnect()
        }
    }

    fun getBytes(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = 5 * 1024 * 1024,
    ): ByteArray {
        val reqHeaders = LinkedHashMap<String, String>()
        reqHeaders["User-Agent"] = USER_AGENT
        reqHeaders.putAll(headers)

        val conn = openFollowingRedirects(url, reqHeaders, READ_TIMEOUT_MS)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpError(code, friendlyMessage(code, conn.url.host))
            val length = conn.contentLengthLong
            if (length > maxBytes) throw IOException("Image too large (${length / 1024} KB)")
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Response exceeded size limit")
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Streams [url] directly to [dest] while computing SHA-256 on the fly.
     * Caller should write to a `.part` file and rename on success.
     */
    fun downloadToFile(
        url: String,
        dest: File,
        headers: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false },
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DownloadResult {
        dest.parentFile?.mkdirs()
        val reqHeaders = LinkedHashMap<String, String>()
        reqHeaders["User-Agent"] = USER_AGENT
        reqHeaders.putAll(headers)

        val conn = openFollowingRedirects(url, reqHeaders, DOWNLOAD_READ_TIMEOUT_MS)
        try {
            val code = conn.responseCode
            log("DL ${conn.url.host}${conn.url.path} -> $code")
            if (code !in 200..299) throw HttpError(code, friendlyMessage(code, conn.url.host))
            val total = conn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            onProgress(0L, total)

            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled() || Thread.currentThread().isInterrupted) {
                            throw InterruptedException("Download cancelled")
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        read += n
                        onProgress(read, total)
                    }
                }
            }
            if (total > 0 && read != total) {
                dest.delete()
                throw IOException("Incomplete download ($read of $total bytes)")
            }
            return DownloadResult(dest, digest.digest().toHex(), read)
        } catch (t: Throwable) {
            dest.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(
        startUrl: String,
        headers: Map<String, String>,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        var currentUrl = startUrl
        var currentHeaders = headers
        val initialHost = hostOf(startUrl)

        for (hop in 0..MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                currentHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw HttpError(code, "Redirect without Location header")
                }
                val resolved = URI(currentUrl).resolve(location).toString()
                val nextHost = hostOf(resolved)
                // Never forward Authorization tokens across different hosts (e.g. GitHub -> S3).
                if (nextHost != initialHost && currentHeaders.containsKey("Authorization")) {
                    currentHeaders = currentHeaders.filterKeys { !it.equals("Authorization", ignoreCase = true) }
                }
                currentUrl = resolved
                continue
            }
            return conn
        }
        throw IOException("Too many redirects for $startUrl")
    }

    private fun hostOf(url: String): String = try {
        URI(url).host?.lowercase().orEmpty()
    } catch (_: Exception) {
        ""
    }

    private fun gitHubLimitResetAt(conn: HttpURLConnection, code: Int): Long? {
        if (code != 403 && code != 429) return null
        if (conn.url.host != "api.github.com" || conn.getHeaderField("X-RateLimit-Remaining") != "0") return null
        return conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()?.let { it * 1000L }
    }

    private fun friendlyMessage(code: Int, host: String): String = when (code) {
        401, 403 -> if (host.contains("github")) "GitHub rate limit or token error ($code)" else "Access refused ($code)"
        404 -> "Not found ($code)"
        429 -> "Too many requests. Wait a moment."
        in 500..599 -> "Server unavailable ($code)"
        else -> "Request failed ($code)"
    }

    private fun log(msg: String) {
        try {
            android.util.Log.i("InkWell", msg)
        } catch (_: Throwable) {
            // Safe no-op during JVM unit tests.
        }
    }
}

fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    val hex = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(chars)
}
