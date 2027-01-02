package org.bunsenbrenner.webconference.family

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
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
    private const val EVERY_MS = 15 * 60 * 1000L
    private const val MAX_BYTES = 60L * 1024 * 1024

    /** Set while somebody has just agreed to an update, so that Android's own question may come up. */
    var askUser: ((Intent) -> Unit)? = null

    /** Set together with [askUser]: Android has refused the version somebody is waiting for. */
    var refused: (() -> Unit)? = null

    /** The latest try. Giving up an older one brings an answer too, which must not end the question for this one. */
    private var session = -1
    fun isLatest(id: Int) = session == -1 || id == session // -1: this process was started only for the answer

    fun done() { installing = false; askUser = null; refused = null }

    private var busy = false
    private val waiting = mutableListOf<Pair<(String) -> Unit, (Update, File) -> Unit>>()
    /** Android has a version to install and has not answered yet. A second silent try would throw the first away. */
    var installing = false
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Calls [ready] with a verified file if there is something newer. [now]: somebody is waiting for the answer, or the
     * background job. [say] hears "loading" and then "current", "ready" or "failed".
     */
    fun look(context: Context, now: Boolean = false, say: (String) -> Unit = {}, ready: (Update, File) -> Unit) {
        val app = context.applicationContext
        val store = FamilyStore(app)
        val time = System.currentTimeMillis()
        if (!now && time - store.lookedForUpdate in 0 until EVERY_MS) return
        if (busy) { if (now) waiting += say to ready; return }
        busy = true
        waiting += say to ready
        thread {
            val found = runCatching {
                val update = Update.parse(open("latest.json") { it.readBytes().decodeToString() }, installed(app))
                update?.let { main.post { waiting.forEach { (say) -> say("loading") } }; it to fetch(app, it) }
            }
            main.post {
                busy = false
                found.onFailure { Log.w(TAG, "no update check: ${it.message}") } // offline: next start tries again
                val answer = found.fold({ if (it == null) "current" else "ready" }, { "failed" })
                found.onSuccess { store.lookedForUpdate = time }
                waiting.toList().also { waiting.clear() }.forEach { (say, ready) ->
                    say(answer)
                    found.getOrNull()?.let { (update, file) -> ready(update, file) }
                }
            }
        }
    }

    fun installed(context: Context): Int {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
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

    /**
     * From Android 12 on an app may update itself without a question, but Android decides that anew each time. So it is
     * tried once per version; if Android wants a yes, [UpdateReceiver] remembers that.
     */
    fun mayTrySilently(sdk: Int, version: Int, needsYes: Int) = sdk >= 31 && version != needsYes

    /** Silent if Android allows it, otherwise it asks (see [askUser]). */
    fun install(context: Context, update: Update, file: File) {
        val app = context.applicationContext
        installing = true
        runCatching {
            val installer = app.packageManager.packageInstaller
            installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(app.packageName)
            params.setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            session = id
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, file.length()).use { to ->
                    file.inputStream().use { it.copyTo(to) }
                    session.fsync(to)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val answer = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java).putExtra(UpdateReceiver.VERSION, update.versionCode), flags)
                session.commit(answer.intentSender)
            }
        }.onFailure {
            Log.w(TAG, "update not installed", it)
            report(app, update.versionCode, it.toString())
            refused?.invoke()
            done()
        }
    }
}

private fun report(context: Context, version: Int, what: String) {
    val store = FamilyStore(context)
    if (store.updateReported == version) return
    store.updateReported = version
    Reports.add("update-stuck", "version $version: $what")
}

/** Android's answer to [Updates.install]. After a success this process is gone, so only questions and failures arrive. */
class UpdateReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (!Updates.isLatest(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))) return
        val version = intent.getIntExtra(VERSION, 0)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val ask = Updates.askUser
            if (ask != null) intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let(ask)
            else {
                FamilyStore(context).updateNeedsYes = version
                report(context, version, "Android wants somebody's yes")
            }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            val why = "refused ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"
            Log.w("Updates", why)
            if (status != PackageInstaller.STATUS_FAILURE_ABORTED) { // that one is somebody's no
                report(context, version, why)
                Updates.refused?.invoke()
            }
            Updates.done()
            return
        }
        Updates.installing = false
        Updates.askUser = null // [Updates.refused] stays: Android can still refuse after a yes
    }

    companion object { const val VERSION = "version" }
}

/** Looks a few times a day over Wi-Fi, for people who hardly open the app. Never asks. */
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Updates.look(this, now = true, say = { if (it != "loading" && it != "ready") jobFinished(params, false) }) { found, file ->
            val may = Updates.mayTrySilently(Build.VERSION.SDK_INT, found.versionCode, FamilyStore(this).updateNeedsYes)
            if (may && !Updates.installing && Ringing.quiet && !Ringing.pageVisible) Updates.install(this, found, file) // ends this process
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val ID = 1
        private const val EVERY_MS = 6 * 3600 * 1000L

        fun plan(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(ID) != null) return
            runCatching {
                jobs.schedule(
                    JobInfo.Builder(ID, ComponentName(context, UpdateJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPeriodic(EVERY_MS).build(),
                )
            }.onFailure { Log.w("Updates", "no background check: ${it.message}") }
        }
    }
}
