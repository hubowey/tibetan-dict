package com.hubowey.tibetandict.util

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Zero-permission log export for the app's own logcat output.
 *
 * Android's logd restricts a normal (non-root, non-Shizuku) process to reading
 * only log lines emitted by its own UID. A plain `logcat -d -v uid -v epoch`
 * process therefore needs no READ_LOGS permission, no root and no consent —
 * this is the same OWN_APP mode as MP-Manager's LogcatReader, reduced to an
 * on-demand dump for export instead of a continuous foreground stream.
 *
 * The parser (line regex, epoch time and uid-to-package resolution) is ported
 * from MP-Manager's LogcatReader, which itself derives from LogFox (GPL-3.0).
 */
object LogcatCapture {

    private const val LEVEL_LETTERS = "VDIWEFS"
    // -v epoch prints either a millisecond (14 chars) or a microsecond
    // (17 chars) timestamp depending on the device. A fixed-width group made
    // every microsecond line fail to parse, so the time and uid fields are
    // read as non-whitespace tokens and parsed separately.
    private val LOG_REGEX = Regex("(\\S+) (\\S+) (.{1,5}) (.{1,5}) (.) (.+?): (.+)")
    private val MULTI_USER_UID_REGEX = Regex("u(.+?).*a(.+)")
    // SimpleDateFormat is not thread-safe; exports can run from several
    // callers at once, so keep one formatter per thread.
    private val TIME_OUT = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }

    private const val USER_UID_MULTIPLIER = 100_000
    private const val APP_UID_OFFSET = 10_000

    /** Well-known Android UIDs that appear in logcat output. */
    private val WELL_KNOWN_UIDS = mapOf(
        "root" to 0, "system" to 1000, "radio" to 1001, "bluetooth" to 1002,
        "graphics" to 1003, "input" to 1004, "audio" to 1005, "camera" to 1006,
        "log" to 1007, "wifi" to 1010, "adb" to 1011, "install" to 1012,
        "media" to 1013, "sdcard_rw" to 1015, "vpn" to 1016, "keystore" to 1017,
        "usb" to 1018, "gps" to 1021, "media_rw" to 1023, "mtp" to 1024,
        "nfc" to 1027, "webview_zygote" to 1053, "shell" to 2000,
        "cache" to 2001, "everybody" to 9997, "misc" to 9998, "nobody" to 9999
    )

    /**
     * Dump and parse the current logcat buffer. Synchronous — call off the main
     * thread. Returns an empty string when the device denies the dump.
     */
    fun dump(context: Context): String {
        return try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("logcat", "-d", "-v", "uid", "-v", "epoch")
            )
            val reader = BufferedReader(
                InputStreamReader(proc.inputStream, "UTF-8"), 64 * 1024
            )
            val out = StringBuilder()
            reader.use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    val parsed = parse(line!!, context)
                    if (parsed != null) out.append(parsed).append('\n')
                }
            }
            try {
                proc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            proc.destroy()
            out.toString()
        } catch (t: Throwable) {
            // Device without /system/bin/logcat or a restricted shell.
            "logcat unavailable: ${t.message ?: t.javaClass.simpleName}\n"
        }
    }

    private fun parse(raw: String, context: Context): String? {
        val m = LOG_REGEX.matchEntire(raw.trim()) ?: return null
        val level = m.groupValues[5][0]
        if (level !in LEVEL_LETTERS) return null
        val timeMs = parseTime(m.groupValues[1])
        val uid = m.groupValues[2].trim()
        val pid = m.groupValues[3].trim()
        val tid = m.groupValues[4].trim()
        val tag = m.groupValues[6].trim()
        val msg = m.groupValues[7]
        val pkg = resolvePackageName(uid, context) ?: uid
        return "${TIME_OUT.get()!!.format(Date(timeMs))} $level/$tag($pid:$tid) [$pkg]: $msg"
    }

    /** `1698777600.123` (or 6-digit microsecond fraction) to millis. */
    private fun parseTime(value: String): Long {
        val s = value.trim()
        val dot = s.indexOf('.')
        if (dot < 0) return s.toLongOrNull()?.times(1000) ?: 0L
        val seconds = s.substring(0, dot).toLongOrNull() ?: 0L
        val frac = if (dot + 1 < s.length) s.substring(dot + 1) else ""
        // logcat -v epoch may print milliseconds or microseconds. Keeping the
        // first three digits yields millis in both cases instead of treating a
        // 6-digit fraction as 1000x too large.
        val millis = when {
            frac.isEmpty() -> 0L
            frac.length >= 3 -> frac.substring(0, 3).toLongOrNull() ?: 0L
            else -> (frac + "0".repeat(3 - frac.length)).toLongOrNull() ?: 0L
        }
        return seconds * 1000 + millis
    }

    private fun resolvePackageName(uid: String, context: Context): String? {
        val integerUid = resolveIntegerUid(uid) ?: return null
        return try {
            context.packageManager.getPackagesForUid(integerUid)?.firstOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveIntegerUid(uid: String): Int? {
        uid.toIntOrNull()?.let { return it }
        WELL_KNOWN_UIDS[uid]?.let { return it }
        val m = MULTI_USER_UID_REGEX.matchEntire(uid) ?: return null
        return try {
            USER_UID_MULTIPLIER * m.groupValues[1].toInt() +
                APP_UID_OFFSET + m.groupValues[2].toInt()
        } catch (_: NumberFormatException) {
            null
        }
    }
}
