package com.hubowey.tibetandict.util

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes a logcat dump to an app-private cache file and exposes it through a
 * FileProvider content URI. Sharing via ACTION_SEND needs no storage
 * permission — the receiver gets a temporary read grant on the content URI.
 */
object LogExport {

    // Local formatter per export: SimpleDateFormat is not thread-safe, and
    // millisecond precision avoids overwriting a file from a second later-less
    // export in the same second.
    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())

    /**
     * Dump the current logcat buffer and save it. Synchronous — call off the
     * main thread. Returns a content URI ready for ACTION_SEND.
     */
    fun export(context: Context): Uri? {
        val body = LogcatCapture.dump(context)
        val header = buildString {
            append("TibetanDict log export\n")
            append("Time: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
            append("Package: ").append(context.packageName).append('\n')
            append("Lines below are this app's own logcat output (OWN_APP mode).\n\n")
        }
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        val file = File(dir, "log-${timestamp()}.txt")
        file.writeText(header + body, Charsets.UTF_8)
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (t: Throwable) {
            null
        }
    }
}
