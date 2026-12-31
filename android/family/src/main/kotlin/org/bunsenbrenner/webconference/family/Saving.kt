package org.bunsenbrenner.webconference.family

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import java.io.OutputStream
import java.util.concurrent.Executors

/**
 * Puts a file the web page received into the device's gallery (pictures, videos) or downloads (everything else). It
 * arrives in pieces over the message channel. From Android 10 on this needs no permission; older ones do not offer it.
 */
class Saving(private val resolver: ContentResolver) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var item: Uri? = null
    private var to: OutputStream? = null
    private var missing = 0L

    fun begin(name: String, mime: String, size: Long, done: (Boolean) -> Unit) = run(done) {
        drop()
        check(size in 1..MAX_BYTES) { "wrong size" }
        if (Build.VERSION.SDK_INT < 29) error("not possible")
        val kind = mime.lowercase().takeIf { MIME.matches(it) } ?: "application/octet-stream"
        val (folder, table) = when {
            kind.startsWith("image/") -> Environment.DIRECTORY_PICTURES to MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            kind.startsWith("video/") -> Environment.DIRECTORY_MOVIES to MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> Environment.DIRECTORY_DOWNLOADS to MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val uri = checkNotNull(resolver.insert(table, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName(name))
            put(MediaStore.MediaColumns.MIME_TYPE, kind)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Familienruf")
            put(MediaStore.MediaColumns.IS_PENDING, 1) // nobody sees half a file
        }))
        item = uri
        to = checkNotNull(resolver.openOutputStream(uri))
        missing = size
    }

    fun part(data: String, done: (Boolean) -> Unit) = run(done) {
        val bytes = Base64.decode(data, Base64.DEFAULT)
        check(bytes.isNotEmpty() && bytes.size <= missing) { "wrong size" }
        checkNotNull(to).write(bytes)
        missing -= bytes.size
        if (missing > 0) return@run
        to?.close()
        to = null
        resolver.update(checkNotNull(item), ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        item = null
    }

    /** The page went away in the middle of a file. */
    fun abort() { worker.execute(::drop) }

    fun close() { abort(); worker.shutdown() }

    private fun drop() {
        runCatching { to?.close() }
        item?.let { runCatching { resolver.delete(it, null, null) } }
        to = null
        item = null
        missing = 0
    }

    private fun run(done: (Boolean) -> Unit, work: () -> Unit) = worker.execute {
        val ok = runCatching(work).onFailure { Log.w("Familienruf", "not saved: ${it.message}"); drop() }.isSuccess
        main.post { done(ok) }
    }

    companion object {
        private const val MAX_BYTES = 100L * 1024 * 1024
        private val MIME = Regex("[a-z0-9.+-]{1,60}/[a-z0-9.+-]{1,60}")
        val possible = Build.VERSION.SDK_INT >= 29

        fun safeName(name: String) = name.map { if (it.isLetterOrDigit() || it in " ._-()") it else '_' }.joinToString("")
            .trimStart('.', ' ').takeLast(80).ifBlank { "Datei" }
    }
}
