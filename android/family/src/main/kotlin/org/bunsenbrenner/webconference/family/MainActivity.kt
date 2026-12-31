package org.bunsenbrenner.webconference.family

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject

/** Shows the web client in a WebView and adds what a browser tab lacks: ringing, a kept login. */
class MainActivity : AppCompatActivity(), CallPage {
    private lateinit var web: WebView
    private lateinit var offline: LinearLayout
    private lateinit var connecting: TextView
    private lateinit var store: FamilyStore
    private val timer = Handler(Looper.getMainLooper())
    private val giveUpConnecting = Runnable { stopConnecting() }
    private var toPage: JavaScriptReplyProxy? = null
    private var pageHasLayers = false
    private var loadFailed = false
    private var pendingMedia: PermissionRequest? = null
    private var pendingFiles: ValueCallback<Array<Uri>>? = null

    private val askMedia = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pendingMedia?.let(::answerMedia)
        pendingMedia = null
    }
    private val askAtStart = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { askForCallScreen() }
    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingFiles?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(it.resultCode, it.data))
        pendingFiles = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = FamilyStore(this)
        web = createWebView()
        offline = createOfflineView()
        connecting = createConnectingView()
        val root = FrameLayout(this).apply {
            addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(offline, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(connecting, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // The page closes its topmost chat, menu or dialog itself (navigation.js there). Never walk back through
            // history: that could reopen a finished call or a used login page.
            override fun handleOnBackPressed() {
                val covered = offline.visibility == LinearLayout.VISIBLE || connecting.visibility == TextView.VISIBLE
                if (pageHasLayers && toPage != null && !covered) send(JSONObject().put("type", "back"))
                else moveTaskToBack(true)
            }
        })
        Ringing.page = this
        if (Ringing.answered != null) startConnecting() else askForPermissions()
        web.loadUrl(Origins.START_URL)
        finishSignIn(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        finishSignIn(intent)
        if (Ringing.answered != null) startConnecting()
    }

    override fun onStart() { super.onStart(); Ringing.pageVisible(this, true) }

    override fun onStop() {
        super.onStop()
        Ringing.pageVisible(this, false)
        CookieManager.getInstance().flush() // keep the login if the system kills the app
    }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        Ringing.pageLeft(this)
        if (Ringing.page === this) { Ringing.page = null; Ringing.inCall = false }
        web.destroy()
        super.onDestroy()
    }

    /** Everything a call needs, asked while somebody is setting the device up and not when the first call comes in. */
    private fun askForPermissions() {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
        }.filterNot(::granted)
        if (wanted.isEmpty()) askForCallScreen() else askAtStart.launch(wanted.toTypedArray())
    }

    /** Android 14 lets the user switch off full-screen calls per app; without them a locked device only rings. */
    private fun askForCallScreen() {
        if (Build.VERSION.SDK_INT < 34 || store.askedForCallScreen) return
        if (getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) return
        store.askedForCallScreen = true
        AlertDialog.Builder(this)
            .setMessage(R.string.call_screen_why)
            .setPositiveButton(R.string.call_screen_open) { _, _ ->
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            }
            .setNegativeButton(R.string.not_now, null)
            .show()
    }

    private fun startSignIn() {
        val secret = Login.newSecret()
        store.loginSecret = secret
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Login.page(secret))))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show()
        }
    }

    private fun finishSignIn(intent: Intent) {
        val code = Login.codeIn(intent.data) ?: return
        val secret = store.loginSecret ?: return // not started here, or already used
        store.loginSecret = null
        Login.redeem(code, secret, web.settings.userAgentString) { signedIn ->
            if (isDestroyed) return@redeem
            if (signedIn) web.loadUrl(Origins.START_URL)
            else Toast.makeText(this, R.string.sign_in_failed, Toast.LENGTH_LONG).show()
        }
    }

    // ---- CallPage

    override fun send(message: JSONObject) {
        toPage?.let { runCatching { it.postMessage(message.toString()) } }
    }

    override fun click(buttonId: String) = web.evaluateJavascript("document.getElementById('$buttonId').click()", null)

    override fun showOverLockScreen() = startConnecting()

    /**
     * From answering until the page has joined the call. The cover hides the chats, which would otherwise be readable
     * on a locked device while the page loads.
     */
    private fun startConnecting() {
        overLockScreen(true)
        connecting.visibility = TextView.VISIBLE
        timer.removeCallbacks(giveUpConnecting)
        timer.postDelayed(giveUpConnecting, CONNECT_TIMEOUT_MS)
    }

    private fun stopConnecting() {
        timer.removeCallbacks(giveUpConnecting)
        Ringing.answerDone()
        if (!Ringing.inCall) overLockScreen(false)
        connecting.visibility = TextView.GONE
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() = WebView(this).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.background))
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = true // picked attachments arrive as content:// URIs
        WebView.setWebContentsDebuggingEnabled(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        webViewClient = Pages()
        webChromeClient = Chrome()
        connectPage(this)
    }

    /** Message channel to the web client (native-app.js there). Only the app's own origin gets it. */
    private fun connectPage(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) return
        val origin = setOf(Origins.APP_ORIGIN)
        WebViewCompat.addWebMessageListener(view, "familyApp", origin) { _, message, _, isMainFrame, reply ->
            if (!isMainFrame) return@addWebMessageListener
            val data = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull() ?: return@addWebMessageListener
            when (data.optString("type")) {
                "ringing" ->
                    if (data.optBoolean("ringing")) Ringing.pageRings(this, store.rules.nameOf(data.optString("from")))
                    else Ringing.pageStopped(this)
                "hello" -> { toPage = reply; sendDevice(); Ringing.sendAnswer() }
                "layers" -> pageHasLayers = data.optBoolean("open")
                "contacts" -> store.rulesJson = message.data
                "call-gone" -> stopConnecting()
                "signed-out" -> {
                    store.forgetAccount()
                    if (hasPush()) FirebaseMessaging.getInstance().deleteToken()
                }
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, WATCH_CARD, origin)
    }

    /** False in a build without google-services.json; calls then only ring while the app is running. */
    private fun hasPush() = FirebaseApp.getApps(this).isNotEmpty()

    private fun sendDevice() {
        if (!hasPush()) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener(this) { token ->
            send(JSONObject().put("type", "device").put("token", token).put("key", store.pushKey))
        }
    }

    private fun createConnectingView() = TextView(this).apply {
        setText(R.string.connecting); textSize = 32f; gravity = Gravity.CENTER; setTextColor(0xFFEEF1F7.toInt())
        setBackgroundColor(ContextCompat.getColor(context, R.color.background))
        visibility = TextView.GONE
        isClickable = true // nothing underneath can be touched
    }

    private fun createOfflineView() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        visibility = LinearLayout.GONE
        setBackgroundColor(ContextCompat.getColor(context, R.color.background))
        addView(TextView(context).apply {
            setText(R.string.offline); textSize = 24f; gravity = Gravity.CENTER; setTextColor(0xFFEEF1F7.toInt())
            setPadding(48, 48, 48, 48)
        })
        addView(Button(context).apply {
            setText(R.string.retry); textSize = 22f
            setOnClickListener { web.reload() }
        }, LinearLayout.LayoutParams(-2, -2))
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun answerMedia(request: PermissionRequest) {
        val allowed = request.resources.filter { MEDIA[it]?.let(::granted) == true }
        if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
    }

    private inner class Pages : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (Origins.staysInApp(request.url.toString())) return false
            if (Origins.isLogin(request.url.toString())) { startSignIn(); return true }
            if (request.url.scheme in setOf("https", "http", "mailto")) {
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: ActivityNotFoundException) {}
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            loadFailed = false
            toPage = null
            pageHasLayers = false
            Ringing.pageLeft(this@MainActivity)
            val wasInCall = Ringing.inCall
            Ringing.inCall = url != null && Origins.isCall(url)
            if (Ringing.inCall) stopConnecting()
            else if (wasInCall) overLockScreen(false)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) { loadFailed = true; stopConnecting(); offline.visibility = LinearLayout.VISIBLE }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (!loadFailed) offline.visibility = LinearLayout.GONE
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            if (!Origins.mayUseCamera(request.origin.toString())) { request.deny(); return }
            val missing = request.resources.mapNotNull { MEDIA[it] }.filterNot(::granted)
            if (missing.isEmpty()) { answerMedia(request); return }
            pendingMedia?.deny()
            pendingMedia = request
            askMedia.launch(missing.toTypedArray())
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (pendingMedia == request) pendingMedia = null
        }

        override fun onShowFileChooser(
            view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams,
        ): Boolean {
            pendingFiles?.onReceiveValue(null)
            pendingFiles = callback
            return try {
                pickFile.launch(params.createIntent()); true
            } catch (_: ActivityNotFoundException) {
                pendingFiles = null; false
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 60_000L

        val MEDIA = mapOf(
            PermissionRequest.RESOURCE_VIDEO_CAPTURE to Manifest.permission.CAMERA,
            PermissionRequest.RESOURCE_AUDIO_CAPTURE to Manifest.permission.RECORD_AUDIO,
        )

        // #incoming-card / #incoming-from are the web client's own ringing card (index.html, dialer.js).
        const val WATCH_CARD = """
            document.addEventListener('DOMContentLoaded', () => {
              const card = document.getElementById('incoming-card');
              const from = document.getElementById('incoming-from');
              if (!card || !from) return;
              let last = false;
              const report = () => {
                const ringing = !card.hidden;
                if (ringing === last) return;
                last = ringing;
                familyApp.postMessage(JSON.stringify({ type: 'ringing', ringing, from: from.textContent }));
              };
              new MutationObserver(report).observe(card, { attributes: true, attributeFilter: ['hidden'] });
              report();
            });
        """
    }
}

@Suppress("DEPRECATION")
fun Activity.overLockScreen(on: Boolean) {
    if (Build.VERSION.SDK_INT >= 27) {
        setShowWhenLocked(on)
        setTurnScreenOn(on)
        return
    }
    val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
    if (on) window.addFlags(flags) else window.clearFlags(flags)
}
