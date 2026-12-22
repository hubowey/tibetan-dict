package com.hubowey.tibetandict.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Downloads one dictionary from the repository into app-private storage.
 * Resumable via Range, verified with SHA-256, and installed atomically so a
 * half-written file can never become the active dictionary.
 */
object DictionaryDownloader {

    data class State(val downloaded: Long, val total: Long, val phase: Phase)
    enum class Phase { CONNECTING, DOWNLOADING, VERIFYING, DONE }

    fun targetFile(context: Context, item: CatalogItem): File =
        File(File(context.filesDir, "dictionaries"), item.id + "." + item.format)

    fun partFile(context: Context, item: CatalogItem): File =
        File(File(context.filesDir, "dictionaries"), item.id + "." + item.format + ".part")

    fun isInstalled(context: Context, item: CatalogItem): Boolean =
        targetFile(context, item).let { it.isFile && it.length() == item.size }

    suspend fun download(
        context: Context,
        item: CatalogItem,
        baseUrl: String,
        onProgress: (State) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "dictionaries")
        if (!dir.isDirectory && !dir.mkdirs()) error("Cannot create dictionary directory")
        val target = targetFile(context, item)
        val part = partFile(context, item)

        if (isInstalled(context, item) && verify(target, item.sha256)) {
            onProgress(State(item.size, item.size, Phase.DONE))
            return@withContext target
        }

        onProgress(State(0L, item.size, Phase.CONNECTING))
        val existing = if (part.isFile) part.length() else 0L
        val conn = (URL(item.url(baseUrl)).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            // A server that ignores Range must not append to an existing file.
            val append = code == 206 && existing > 0L
            if (code != 200 && code != 206) error("HTTP $code")
            if (!append && part.isFile) part.delete()

            val total = if (append) existing + conn.contentLengthLong else conn.contentLengthLong
            val expected = if (total > 0L) total else item.size
            var written = if (append) existing else 0L

            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        written += n
                        onProgress(State(written, expected, Phase.DOWNLOADING))
                    }
                }
            }
            onProgress(State(written, expected, Phase.VERIFYING))
            if (item.size > 0L && written != item.size) {
                error("Incomplete download: $written / ${item.size}")
            }
            if (!verify(part, item.sha256)) {
                part.delete()
                error("Checksum mismatch")
            }
            if (target.exists() && !target.delete()) error("Cannot replace installed dictionary")
            if (!part.renameTo(target)) error("Cannot install dictionary")
            onProgress(State(written, expected, Phase.DONE))
            target
        } finally {
            conn.disconnect()
        }
    }

    /** Full-file SHA-256, which also covers bytes resumed from a previous run. */
    private fun verify(file: File, expected: String): Boolean {
        if (expected.isBlank()) return file.isFile && file.length() > 0L
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        val hex = md.digest().joinToString("") { "%02x".format(it) }
        return hex.equals(expected, ignoreCase = true)
    }
}
