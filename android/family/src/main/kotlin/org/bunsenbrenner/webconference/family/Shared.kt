package org.bunsenbrenner.webconference.family

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.UUID
import org.json.JSONObject

/**
 * A picture or video another app hands over with "share". The web page fetches it from an address that exists only
 * inside this WebView, so a video never has to pass through a message as text.
 */
class Shared private constructor(private val uri: Uri, private val mime: String, private val name: String, private val size: Long) {
    private val path = "$PATH${UUID.randomUUID()}"

    val message: JSONObject
        get() = JSONObject().put("type", "open").put("what", "share").put("url", path).put("name", name).put("size", size)

    /** Called on a background thread of the WebView. */
    fun answer(resolver: ContentResolver, requested: Uri): WebResourceResponse {
        val stream = if (requested.path == path) runCatching { resolver.openInputStream(uri) }.getOrNull() else null
        return if (stream != null) WebResourceResponse(mime, null, 200, "OK", mapOf("Cache-Control" to "no-store"), stream) else gone()
    }

    companion object {
        private const val PATH = "/shared-by-app/"

        fun isAddress(url: Uri) = Origins.staysInApp(url.toString()) && url.path.orEmpty().startsWith(PATH)

        fun gone() = WebResourceResponse("text/plain", null, 404, "Gone", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        fun mayBeShared(scheme: String?, mime: String?) =
            scheme == ContentResolver.SCHEME_CONTENT && mime != null && Regex("(image|video)/[\\w.+-]+").matches(mime)

        fun of(resolver: ContentResolver, uri: Uri?, type: String?): Shared? {
            val mime = uri?.let { runCatching { resolver.getType(it) }.getOrNull() } ?: type
            if (uri == null || mime == null || !mayBeShared(uri.scheme, mime)) return null
            var name = ""
            var size = 0L
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    if (it.moveToFirst()) { name = it.getString(0).orEmpty(); size = it.getLong(1) }
                }
            }
            return Shared(uri, mime, name, size)
        }
    }
}
