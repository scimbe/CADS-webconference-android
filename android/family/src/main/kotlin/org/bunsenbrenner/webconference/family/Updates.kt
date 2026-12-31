package org.bunsenbrenner.webconference.family

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread
import org.json.JSONObject

/** A newer version announced by the web client's server. */
data class Update(val versionCode: Int, val versionName: String, val file: String, val sha256: String) {
    companion object {
        private val FILE = Regex("[A-Za-z0-9._-]{1,80}\\.apk")
        private val HASH = Regex("[0-9a-f]{64}")

        /** Null if it is not newer than [installed], or not well-formed. */
        fun parse(json: String, installed: Int): Update? = runCatching {
            val o = JSONObject(json)
            Update(o.getInt("versionCode"), o.getString("versionName"), o.getString("file"), o.getString("sha256"))
        }.getOrNull()?.takeIf { it.versionCode > installed && FILE.matches(it.file) && HASH.matches(it.sha256) }
    }
}

/**
 * Keeps the app up to date without a store. The server only offers a file; Android itself refuses anything that is not
 * signed with the key of the installed app. Main thread only, except for the download.
 */
object Updates {
    private const val TAG = "Updates"
    private const val EVERY_MS = 12 * 3600 * 1000L
    private const val MAX_BYTES = 60L * 1024 * 1024

    /** Set while somebody has just agreed to an update, so that Android's own question may come up. */
    var askUser: ((Intent) -> Unit)? = null

    private var busy = false
    private val main = Handler(Looper.getMainLooper())

    /** Calls [ready] with a verified file if there is something newer. */
    fun look(context: Context, ready: (Update, File) -> Unit) {
        val app = context.applicationContext
        val store = FamilyStore(app)
        val now = System.currentTimeMillis()
        if (busy || now - store.lookedForUpdate in 0 until EVERY_MS) return
        busy = true
        thread {
            val found = runCatching {
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                val installed = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
                val update = Update.parse(open("latest.json") { it.readBytes().decodeToString() }, installed)
                update?.let { it to fetch(app, it) }
            }
            main.post {
                busy = false
                found.onFailure { Log.w(TAG, "no update check: ${it.message}") } // offline: next start tries again
                found.onSuccess { store.lookedForUpdate = now; it?.let { (update, file) -> ready(update, file) } }
            }
        }
    }

    private fun fetch(app: Context, update: Update): File {
        val folder = File(app.cacheDir, "update").apply { mkdirs() }
        val file = File(folder, "${update.sha256}.apk")
        if (file.exists() && hash(file) == update.sha256) return file
        folder.listFiles()?.forEach { it.delete() }
        open(update.file) { from ->
            file.outputStream().use { to ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    total += n
                    check(total <= MAX_BYTES) { "update too large" }
                    to.write(buffer, 0, n)
                }
            }
        }
        if (hash(file) != update.sha256) { file.delete(); error("update damaged") }
        return file
    }

    private fun <T> open(name: String, use: (java.io.InputStream) -> T): T {
        val http = URL("${Origins.APP_ORIGIN}/app/$name").openConnection() as HttpURLConnection
        try {
            http.instanceFollowRedirects = false
            http.connectTimeout = 10_000
            http.readTimeout = 20_000
            check(http.responseCode == 200) { "server says ${http.responseCode}" }
            return http.inputStream.use(use)
        } finally {
            http.disconnect()
        }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { from ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = from.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Silent if this app was also what installed the current version, otherwise Android asks (see [askUser]). */
    fun install(context: Context, file: File) {
        val app = context.applicationContext
        runCatching {
            val installer = app.packageManager.packageInstaller
            installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(app.packageName)
            params.setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, file.length()).use { to ->
                    file.inputStream().use { it.copyTo(to) }
                    session.fsync(to)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val answer = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags)
                session.commit(answer.intentSender)
            }
        }.onFailure { Log.w(TAG, "update not installed", it) }
    }
}

/** Android's answer to [Updates.install]. After a success this process is gone, so only questions and failures arrive. */
class UpdateReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { Updates.askUser?.invoke(it) }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            Log.w("Updates", "update refused ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
        Updates.askUser = null
    }
}
