package org.bunsenbrenner.webconference.family

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.annotation.RequiresApi
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

/**
 * Error reports to the family's own bridge (bridge/reports.js there), sent by themselves: crashes, a frozen app or page,
 * and calls during which the app went away. Technical details only; addresses and keys are masked before they are
 * stored. The web page reports what it notices itself (reports.js there).
 */
object Reports {
    private const val TAG = "Familienruf"
    private const val MAX_FILES = 10
    private const val MAX_DETAIL = 7_000
    private const val MAX_LINES = 40
    private const val SEND_AFTER_MS = 5_000L
    private const val OLDEST_MS = 24 * 3600 * 1000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val lines = ArrayDeque<String>()
    private var app: Context? = null
    @Volatile private var sending = false

    fun start(application: Application) {
        app = application
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { store("app-crash", "in ${thread.name}\n${Log.getStackTraceString(error)}", System.currentTimeMillis()) }
            before?.uncaughtException(thread, error)
        }
        thread {
            runCatching { if (Build.VERSION.SDK_INT >= 30) lookBack(application) }
                .onFailure { Log.w(TAG, "no look at the last run: ${it.message}") }
            main.post { send() }
        }
    }

    /** One line for the next report: what the app was doing. */
    @Synchronized fun note(line: String) {
        lines.addLast("${System.currentTimeMillis() % 86_400_000 / 1000}s ${mask(line).take(300)}")
        if (lines.size > MAX_LINES) lines.removeAt(0)
    }

    fun add(kind: String, detail: String) {
        Log.w(TAG, "$kind: ${mask(detail).lineSequence().first().take(200)}")
        val at = System.currentTimeMillis()
        thread { runCatching { store(kind, detail, at) }; main.post { send() } }
    }

    /** Why Android ended this app before. A call that was running then did not end properly. */
    @RequiresApi(30)
    private fun lookBack(context: Context) {
        val settings = FamilyStore(context)
        val inCall = settings.callSince
        settings.callSince = 0
        val now = System.currentTimeMillis()
        val since = maxOf(settings.sawExitsUntil, now - OLDEST_MS)
        settings.sawExitsUntil = now
        val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 10)
            .filter { it.timestamp > since && it.processName == context.packageName }
        for (exit in exits.reversed()) {
            val duringCall = inCall in 1..exit.timestamp && exit === exits.first()
            val kind = kindOf(exit.reason, duringCall) ?: continue
            val trace = if (exit.reason == ApplicationExitInfo.REASON_ANR) mainThread(exit) else ""
            store(
                kind, "${reasonName(exit.reason)} (status ${exit.status}, importance ${exit.importance}, " +
                    "${exit.rss / 1024} MB)${if (duringCall) ", ${(exit.timestamp - inCall) / 1000} s into a call" else ""}: ${exit.description}\n$trace",
                exit.timestamp,
            )
        }
    }

    /** Null: nothing worth a report. A Java crash has already reported itself, with more. */
    fun kindOf(reason: Int, duringCall: Boolean): String? = when (reason) {
        6 -> "app-hung" // ApplicationExitInfo.REASON_ANR
        5 -> "app-crash" // REASON_CRASH_NATIVE
        7, 9 -> "app-ended" // REASON_INITIALIZATION_FAILURE, REASON_EXCESSIVE_RESOURCE_USAGE
        4 -> null // REASON_CRASH
        else -> if (duringCall) "call-cut-off" else null
    }

    private fun reasonName(reason: Int) = mapOf(
        1 to "exited itself", 2 to "signal", 3 to "low memory", 5 to "native crash", 6 to "not responding", 7 to "could not start",
        8 to "permission changed", 9 to "too many resources", 10 to "closed by the user", 11 to "user stopped", 12 to "dependency died",
        13 to "other", 14 to "frozen", 15 to "package changed", 16 to "updated",
    )[reason] ?: "reason $reason"

    /** The part of Android's trace that says where the app hung. */
    @RequiresApi(30)
    private fun mainThread(exit: ApplicationExitInfo): String = runCatching {
        exit.traceInputStream?.bufferedReader()?.useLines { all ->
            all.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(60).joinToString("\n")
        }
    }.getOrNull().orEmpty()

    private fun folder(context: Context) = File(context.filesDir, "reports").apply { mkdirs() }

    @Synchronized private fun store(kind: String, detail: String, at: Long) {
        val context = app ?: return
        val folder = folder(context)
        val waiting = folder.listFiles().orEmpty().sortedBy { it.name }
        waiting.take((waiting.size - MAX_FILES + 1).coerceAtLeast(0)).forEach { it.delete() }
        val report = JSONObject()
            .put("kind", kind).put("at", at).put("app", "Familienruf ${versionName(context)}")
            .put("system", "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}, ${webView()}")
            .put("detail", mask(detail).take(MAX_DETAIL)).put("lines", JSONArray(lines.toList()))
        val file = File(folder, "$at-${Process.myPid()}-${waiting.size}.json")
        File("${file.path}.tmp").run { writeText(report.toString()); renameTo(file) }
    }

    private fun webView() = runCatching { WebView.getCurrentWebViewPackage()?.run { "WebView $versionName" } }.getOrNull().orEmpty()

    fun versionName(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** Needs the login of the web page. What cannot be sent now waits for the next start. */
    fun send() {
        val context = app ?: return
        if (sending) return
        val waiting = folder(context).listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        if (waiting.isEmpty()) return
        sending = true
        main.postDelayed({
            val cookie = runCatching { CookieManager.getInstance().getCookie(Origins.START_URL) }.getOrNull()
            thread {
                try {
                    if (cookie != null) for (file in waiting) if (!post(file, cookie)) break
                } finally { sending = false }
            }
        }, SEND_AFTER_MS)
    }

    private fun post(file: File, cookie: String): Boolean = runCatching {
        val http = URL("${Origins.APP_ORIGIN}/api/report").openConnection() as HttpURLConnection
        try {
            http.instanceFollowRedirects = false
            http.connectTimeout = 10_000
            http.readTimeout = 10_000
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json")
            http.setRequestProperty("Cookie", cookie)
            http.outputStream.use { it.write(file.readBytes()) }
            (http.responseCode in setOf(200, 400, 503)).also { if (it) file.delete() }
        } finally { http.disconnect() }
    }.getOrDefault(false)

    private val MASKS = listOf(
        Regex("[^\\s@\"'<>(),;:]+@[^\\s@\"'<>(),;:]+\\.[a-zA-Z]{2,}") to "<mail>",
        Regex("\\b(grant|holderPriv|noisePriv|token|key|code)=[^&\\s\"]+", RegexOption.IGNORE_CASE) to "$1=<key>",
        Regex("\\b[0-9a-fA-F]{24,}\\b") to "<key>",
        Regex("\\b(\\d{1,3}\\.){3}\\d{1,3}\\b") to "<ip>",
        // IPv6, whole or shortened. A time such as 12:34:56.789 has too few parts.
        Regex("\\b(?:[0-9a-f]{1,4}:){3,7}[0-9a-f]{1,4}\\b|\\b(?:[0-9a-f]{1,4}:)+:(?:[0-9a-f]{1,4}:?)*", RegexOption.IGNORE_CASE) to "<ip>",
    )

    fun mask(text: String) = MASKS.fold(text) { t, (what, by) -> what.replace(t, by) }
}
