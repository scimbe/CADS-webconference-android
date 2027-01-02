package org.bunsenbrenner.webconference.family

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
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
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewRenderProcess
import androidx.webkit.WebViewRenderProcessClient
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import java.io.File
import org.json.JSONObject

/** Shows the web client in a WebView and adds what a browser tab lacks: ringing, a kept login. */
class MainActivity : AppCompatActivity(), CallPage {
    private lateinit var web: WebView
    private lateinit var offline: LinearLayout
    private lateinit var connecting: TextView
    private lateinit var store: FamilyStore
    private lateinit var saving: Saving
    private lateinit var speaker: Speaker
    private val timer = Handler(Looper.getMainLooper())
    private val giveUpConnecting = Runnable { stopConnecting() }
    private val tryAgain = Runnable { if (loadFailed && !isDestroyed) loadStart() }
    private var toPage: JavaScriptReplyProxy? = null
    private val deviceToken = DeviceToken()
    private var pageHasLayers = false
    /** What the tablet's home page asked for and the web page has not taken over yet. */
    private var wanted: JSONObject? = null
    @Volatile private var shared: Shared? = null
    private val giveUpWanted = Runnable { giveUp() }
    /** Kids' mode: something else was on the screen before and comes back when this is over. */
    private var returnHome = false
    /** It is on the screen only to show a card, see [Cards]. */
    private var forCard = false
    private var update: Pair<Update, File>? = null
    private var visible = false
    /** The page calls somebody, uses the camera or plays a film, see [WATCH_BUSY]. */
    private var pageBusy = false
    private var loadFailed = false
    /** The server's answer to the running load was an error. Android may say so before or after onPageStarted. */
    @Volatile private var serverFailed = false
    private var loadSince = 0L
    private var updateQuestion: AlertDialog? = null
    private var signInQuestion: AlertDialog? = null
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
        store = FamilyStore(this)
        saving = Saving(contentResolver)
        speaker = Speaker(this)
        if (!Ringing.rings) KidRing.restore(this)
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
                if (Ringing.inCall && store.rules.kid) return // a stray gesture must not hide a running call from a child
                val covered = offline.visibility == LinearLayout.VISIBLE || connecting.visibility == TextView.VISIBLE
                if (pageHasLayers && toPage != null && !covered) send(JSONObject().put("type", "back"))
                else moveTaskToBack(true)
            }
        })
        Ringing.page = this
        if (Ringing.answered != null) startConnecting() else askForPermissions()
        loadStart()
        if (savedInstanceState == null) arrivedBy(intent)
    }

    /** Kids' mode has the whole screen, like the tablet's home page. A swipe from the edge brings the bars back briefly. */
    private fun fullScreen() {
        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (store.rules.kid) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) fullScreen() // dialogs and the keyboard bring the bars back
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        arrivedBy(intent)
        if (Ringing.answered != null) { startConnecting(); if (pageStuck) loadAgain() }
    }

    private fun arrivedBy(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // an old wish, not a new one
        finishSignIn(intent)
        when (intent.action) {
            KidTablet.CALL, KidTablet.MIRROR -> openForKid(intent)
            Intent.ACTION_SEND -> openShared(intent)
            Intent.ACTION_MAIN -> returnHome = store.rules.kid // a child that opened the app itself also ends where it came from
            Missed.CALL_BACK -> intent.getStringExtra(Missed.CALL_BACK)?.takeIf { store.signed(intent) }?.let {
                if (Ringing.quiet) want(JSONObject().put("type", "open").put("what", "callback").put("from", it))
            }
            null -> {
                if (intent.getBooleanExtra(Ringing.FROM_ELSEWHERE, false)) returnHome = store.rules.kid
                if (intent.getBooleanExtra(Cards.SHOW, false) && store.signed(intent)) {
                    if (!store.rules.kid || !Ringing.quiet || visible) return // the page shows it itself
                    returnHome = true
                    forCard = true
                    want(JSONObject().put("type", "open").put("what", CARD))
                }
                intent.getStringExtra(Mail.FROM)?.takeIf { store.signed(intent) }?.let {
                    if (Ringing.inCall) return
                    returnHome = store.rules.kid
                    want(JSONObject().put("type", "open").put("what", "mail").put("from", it))
                }
            }
        }
    }

    private fun openForKid(intent: Intent) {
        if (!store.rules.kid || Ringing.inCall || Ringing.answered != null || Ringing.rings) return
        val message = JSONObject().put("type", "open")
        if (intent.action == KidTablet.MIRROR) message.put("what", "mirror")
        else message.put("what", "call").put("contact", intent.getStringExtra(KidTablet.CONTACT).orEmpty())
        returnHome = true
        forCard = false
        // At once: the page may take a while to load, and the home page would take that for a failure.
        KidTablet.page = if (intent.action == KidTablet.MIRROR) "mirror" else "calling"
        KidTablet.changed(this)
        want(message)
    }

    /** The child's camera, or any gallery, hands over a picture; afterwards that app is on the screen again. */
    private fun openShared(intent: Intent) {
        if (Ringing.inCall || Ringing.answered != null || Ringing.rings) return
        val item = Shared.of(contentResolver, IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java), intent.type)
        if (item == null) { Toast.makeText(this, R.string.share_failed, Toast.LENGTH_LONG).show(); return }
        shared = item
        returnHome = true
        want(item.message)
    }

    private fun want(message: JSONObject) {
        wanted = message
        connecting.visibility = TextView.VISIBLE
        timer.removeCallbacks(giveUpWanted)
        timer.postDelayed(giveUpWanted, OPEN_TIMEOUT_MS)
        if (pageStuck) loadAgain() else sendWanted()
    }

    /** Also when the page says hello, see [Ringing.sendAnswer]. */
    private fun sendWanted() { wanted?.let(::send) }

    private fun wantedDone() {
        wanted = null
        timer.removeCallbacks(giveUpWanted)
        if (Ringing.answered == null) connecting.visibility = TextView.GONE
    }

    /** A card that could not be shown is nothing the home page was waiting for. */
    private fun giveUp() {
        val what = wanted?.optString("what") ?: return
        leaveForHome(if (what == CARD) null else "unanswered")
    }

    private fun leaveForHome(result: String?) {
        wantedDone()
        if (forCard) Cards.left(this)
        forCard = false
        KidTablet.page = "idle"
        KidTablet.changed(this, result)
        if (!returnHome) return
        returnHome = false
        overLockScreen(false)
        moveTaskToBack(true)
        if (store.cardWaits) Cards.lookSoon(this) // came during a call or the mirror
    }

    override fun onStart() {
        super.onStart()
        visible = true
        Ringing.pageVisible(this, true)
        OngoingCall.sync(this, visible); CallSound.sync(this)
        Mail.seen(this)
        sendApp() // somebody may be back from the settings
        if (deviceToken.missing) sendDevice()
        androidAsks?.let { androidAsks = null; startActivity(it); return }
        Updates.look(this) { found, file -> update = found to file; offerUpdate(found) }
    }

    /** Android's question about an update that came while this was not on the screen. */
    private var androidAsks: Intent? = null

    private val idle get() = Ringing.quiet && wanted == null

    /** Grown-ups are asked. In kids' mode it waits until nobody is looking, see [onStop]. */
    private fun offerUpdate(found: Update, asked: Boolean = false) {
        if (store.rules.kid && !asked) { if (!visible) installUnseen(); return }
        if (asked && Ringing.inCall) { sendUpdate("later"); return }
        if (!visible || (!asked && !idle) || isFinishing || updateQuestion?.isShowing == true) return
        if (!asked && System.currentTimeMillis() - store.updateDeclined in 0 until ASK_AGAIN_MS) return
        updateQuestion = AlertDialog.Builder(this)
            .setMessage(getString(R.string.update_ready, found.versionName))
            .setPositiveButton(R.string.update_now) { _, _ ->
                val (version, file) = update ?: return@setPositiveButton
                Updates.askUser = { question -> if (visible) startActivity(question) else androidAsks = question }
                Updates.refused = {
                    sendUpdate("refused")
                    Toast.makeText(applicationContext, R.string.update_refused, Toast.LENGTH_LONG).show()
                }
                Updates.install(this, version, file)
            }
            .setNegativeButton(R.string.not_now) { _, _ -> store.updateDeclined = System.currentTimeMillis() }
            .show()
    }

    private fun sendUpdate(state: String) = send(JSONObject().put("type", "update").put("state", state))

    private fun lookNow() = Updates.look(this, now = true, say = ::sendUpdate) { found, file ->
        update = found to file
        offerUpdate(found, asked = true)
    }

    private fun installUnseen() {
        val (version, file) = update ?: return
        if (!store.rules.kid || !idle || Updates.installing) return
        update = null
        if (Updates.mayTrySilently(Build.VERSION.SDK_INT, version.versionCode, store.updateNeedsYes)) Updates.install(this, version, file)
    }

    override fun onStop() {
        super.onStop()
        visible = false
        speaker.close()
        Ringing.pageVisible(this, false)
        if (!Ringing.inCall) send(JSONObject().put("type", "background")) // the mirror's camera goes off
        timer.postDelayed({ if (!visible) installUnseen() }, INSTALL_DELAY_MS)
        CookieManager.getInstance().flush() // keep the login if the system kills the app
    }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        Ringing.pageLeft(this)
        if (Ringing.page === this) { Ringing.page = null; Ringing.inCall = false; store.callSince = 0; KidTablet.page = "idle"; KidTablet.changed(this); OngoingCall.sync(this, false); CallSound.sync(this) }
        saving.close()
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
                openFirst(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")), notificationSettings())
            }
            .setNegativeButton(R.string.not_now, null)
            .show()
    }

    private fun notificationSettings() =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

    private fun appSettings() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    /** Some devices lack some of the settings pages. */
    private fun openFirst(vararg pages: Intent) {
        pages.any { runCatching { startActivity(it) }.isSuccess }
    }

    /** Kids' mode only. Low-memory editions of Android do not offer this; calls then come as a notification. */
    private fun askForOverlay() {
        if (store.askedForOverlay || Settings.canDrawOverlays(this) || isFinishing) return
        if (getSystemService(ActivityManager::class.java).isLowRamDevice) return
        store.askedForOverlay = true
        AlertDialog.Builder(this)
            .setMessage(R.string.overlay_why)
            .setPositiveButton(R.string.call_screen_open) { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
            }
            .setNegativeButton(R.string.not_now, null)
            .show()
    }

    /** Kids' mode: signing in leads to the browser. Without it a tablet that was signed out would not come back. */
    private fun askGrownUp() {
        if (signInQuestion?.isShowing == true || isFinishing) return
        signInQuestion = AlertDialog.Builder(this)
            .setMessage(R.string.sign_in_grown_up)
            .setPositiveButton(R.string.sign_in_go) { _, _ -> startSignIn() }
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
            if (signedIn) loadStart()
            else Toast.makeText(this, R.string.sign_in_failed, Toast.LENGTH_LONG).show()
        }
    }

    // ---- CallPage

    override fun send(message: JSONObject) {
        toPage?.let { runCatching { it.postMessage(message.toString()) } }
    }

    override fun sendDevice(token: String) {
        deviceToken.message(token) { store.pushKey }?.let(::send)
    }

    override fun click(buttonId: String) = web.evaluateJavascript("document.getElementById('$buttonId').click()", null)

    override fun leaveCall() {
        callOver()
        loadStart()
    }

    /** Before the start page is there, which takes long on a bad network: calls must ring again at once. */
    private fun callOver() {
        store.callSince = 0
        if (!Ringing.inCall) return
        Ringing.inCall = false
        loadSince = SystemClock.elapsedRealtime()
        Reports.note("call over")
        overLockScreen(false)
        OngoingCall.sync(this, visible); CallSound.sync(this)
        KidTablet.changed(this)
    }

    /** Always the start page: a call's address is good for one time only. */
    private fun loadAgain() {
        timer.removeCallbacks(tryAgain)
        loadStart()
    }

    private fun loadStart() {
        loadSince = SystemClock.elapsedRealtime()
        web.loadUrl(Origins.START_URL)
    }

    /**
     * Not loaded, or loaded but never started, so that it would not hear what it is told. Only for when somebody wants
     * something: a page showing a pairing code does not say hello either and must stay.
     */
    private val pageStuck get() =
        loadFailed || !Ringing.inCall && toPage == null && SystemClock.elapsedRealtime() - loadSince > STUCK_MS

    override fun showOverLockScreen() = startConnecting()

    /** The screen goes dark after the usual time, except while something runs that nobody touches it for. */
    override fun keepAwake() {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (pageBusy || !Ringing.quiet) window.addFlags(flag) else window.clearFlags(flag)
    }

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
        if (wanted == null) connecting.visibility = TextView.GONE
        KidTablet.changed(this)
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
        watchPage(this)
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
                    if (data.optBoolean("ringing")) data.optString("from").let { Ringing.pageRings(this, store.rules.nameOf(it), it) }
                    else Ringing.pageStopped(this)
                "hello" -> {
                    toPage = reply
                    sendApp()
                    deviceToken.hello()
                    sendDevice()
                    if (store.missed.isNotEmpty()) send(Missed.message(store))
                    Reports.send()
                    send(JSONObject().put("type", "can-go-home"))
                    Ringing.sendAnswer()
                    sendWanted()
                }
                "busy" -> { pageBusy = data.optBoolean("busy"); keepAwake() }
                "layers" -> pageHasLayers = data.optBoolean("open")
                "contacts" -> {
                    val wasKid = store.rules.kid
                    store.rulesJson = message.data; fullScreen()
                    // A grown-up has just left kids' mode with the PIN: now somebody can say yes to a waiting update.
                    if (wasKid && !store.rules.kid && store.updateNeedsYes > Updates.installed(this)) lookNow()
                    if (data.optBoolean("kid")) askForOverlay() else { KidTablet.page = "idle"; keepAwake() }
                }
                "cards" -> Cards.waiting(applicationContext, data.optBoolean("waiting"))
                "can-speak" -> speaker.ask { send(JSONObject().put("type", "can-speak")) }
                "speak" -> speaker.say(data.optString("text"))
                "call-gone" -> { wantedDone(); stopConnecting() }
                "opened" -> wantedDone()
                "share-taken" -> shared = null
                "call-with" -> if (Ringing.inCall) Ringing.callWith = data.optString("email")
                "call-over" -> callOver()
                "missed-seen" -> Missed.seen(this, data.optString("from"))
                "check-update" -> lookNow()
                "test-buzz" -> {
                    val held = Buzz.heldBy(this) ?: if (Mail.buzzes(this)) null else "messages"
                    Buzz.message(this)
                    send(JSONObject().put("type", "buzz").put("why", held ?: "ok"))
                }
                "open-settings" -> when (data.optString("what")) {
                    "app" -> openFirst(appSettings())
                    "notifications" -> openFirst(notificationSettings(), appSettings())
                }
                "save" -> saving.begin(data.optString("name"), data.optString("mime"), data.optLong("size"), ::saved)
                "save-part" -> saving.part(data.optString("data"), ::saved)
                "kid-state" -> { KidTablet.page = data.optString("state", "idle"); KidTablet.changed(this) }
                "kid-leave" -> {
                    if (data.optBoolean("home") && store.rules.kid) returnHome = true
                    leaveForHome(data.optString("result").ifEmpty { null })
                }
                "signed-out" -> {
                    deviceToken.stop()
                    store.forgetAccount()
                    Missed.forget(this)
                    // The page cannot delete the device pass, and without a network the bridge has not revoked it.
                    CookieManager.getInstance().run { removeAllCookies(null); flush() }
                    if (hasPush()) FirebaseMessaging.getInstance().deleteToken()
                }
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, WATCH_CARD, origin)
        WebViewCompat.addDocumentStartJavaScript(view, WATCH_BUSY, origin)
    }

    private fun sendApp() = send(
        JSONObject().put("type", "app").put("version", Reports.versionName(this)).put("save", Saving.possible)
            .put("notify", Ringing.mayShow(this)).put("settings", true).put("buzz", true),
    )

    private fun saved(ok: Boolean) = send(JSONObject().put("type", "saved").put("ok", ok))

    /**
     * A page that froze is ended after a while and loaded again, instead of leaving somebody with a dead screen. Android
     * only notices while somebody is touching it.
     */
    private fun watchPage(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_CLIENT_BASIC_USAGE)) return
        WebViewCompat.setWebViewRenderProcessClient(view, object : WebViewRenderProcessClient() {
            private var since = 0L

            override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) {
                val now = SystemClock.elapsedRealtime()
                if (since == 0L) {
                    since = now
                    Reports.add("page-hung", "no answer from the page, ${whatIsOn()}")
                } else if (now - since > HUNG_MS && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_TERMINATE)) {
                    since = 0
                    renderer?.terminate() // see onRenderProcessGone
                }
            }

            override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) {
                if (since != 0L) Reports.note("page answers again after ${(SystemClock.elapsedRealtime() - since) / 1000} s")
                since = 0
            }
        })
    }

    private fun whatIsOn() = "in a call: ${Ringing.inCall}, on the screen: $visible, ${KidTablet.page}"

    /** False in a build without google-services.json; calls then only ring while the app is running. */
    private fun hasPush() = FirebaseApp.getApps(this).isNotEmpty()

    /** Can fail without a network, and the listener ends with onStop: then [onStart] tries again. */
    private fun sendDevice() {
        if (!hasPush()) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener(this) { sendDevice(it) }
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
            setOnClickListener { loadAgain() }
        }, LinearLayout.LayoutParams(-2, -2))
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun answerMedia(request: PermissionRequest) {
        val allowed = request.resources.filter { MEDIA[it]?.let(::granted) == true }
        if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
    }

    private inner class Pages : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.isForMainFrame) serverFailed = false // a new load
            return if (Shared.isAddress(request.url)) shared?.answer(contentResolver, request.url) ?: Shared.gone() else null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (Origins.staysInApp(request.url.toString())) return false
            if (Origins.isLogin(request.url.toString())) { if (store.rules.kid) askGrownUp() else startSignIn(); return true }
            if (Origins.mayOpenOutside(request.url.toString(), store.rules.kid)) {
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (_: ActivityNotFoundException) {}
            }
            return true
        }

        /** Without this Android would end the whole app. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Reports.add("page-gone", "${if (detail.didCrash()) "the page crashed" else "Android ended the page"}, ${whatIsOn()}")
            if (!isFinishing && !isDestroyed) recreate()
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            saving.abort()
            loadFailed = serverFailed
            loadSince = SystemClock.elapsedRealtime()
            toPage = null
            deviceToken.stop()
            pageHasLayers = false
            pageBusy = false
            Ringing.pageLeft(this@MainActivity)
            val wasInCall = Ringing.inCall
            Ringing.inCall = url != null && Origins.isCall(url) && !loadFailed
            if (Ringing.inCall != wasInCall) {
                store.callSince = if (Ringing.inCall) System.currentTimeMillis() else 0
                Reports.note(if (Ringing.inCall) "call page" else "call page left")
            }
            if (wanted == null) KidTablet.page = "idle"
            if (Ringing.inCall) stopConnecting()
            else if (wasInCall) overLockScreen(false)
            OngoingCall.sync(this@MainActivity, visible); CallSound.sync(this@MainActivity)
            KidTablet.changed(this@MainActivity)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) notLoaded()
        }

        /** The bridge or the way to it is restarting. */
        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame && response.statusCode >= 500) { serverFailed = true; notLoaded() }
        }

        private fun notLoaded() {
            loadFailed = true
            callOver()
            // An answered call waits for the network as long as its cover does.
            if (Ringing.answered == null) stopConnecting()
            timer.removeCallbacks(tryAgain)
            timer.postDelayed(tryAgain, TRY_AGAIN_MS)
            offline.visibility = LinearLayout.VISIBLE
            giveUp()
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (!loadFailed) offline.visibility = LinearLayout.GONE
        }
    }

    private inner class Chrome : WebChromeClient() {
        /** Without it Android draws a grey play symbol wherever a video has no picture yet. */
        override fun getDefaultVideoPoster(): android.graphics.Bitmap =
            android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)

        /** Figures about sound and filters (call-health.js there), for looking into a device over adb. Never who or what. */
        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            val text = message.message()
            if ("call-health" in text || "video filters:" in text || "video filters unavailable" in text) {
                Log.i("Familienruf", text.take(600))
                Reports.note(text)
            }
            return true
        }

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
        const val CARD = "card"
        const val CONNECT_TIMEOUT_MS = 60_000L
        const val OPEN_TIMEOUT_MS = 20_000L
        const val ASK_AGAIN_MS = 24 * 3600 * 1000L
        const val TRY_AGAIN_MS = 5_000L
        const val STUCK_MS = 20_000L // the page itself gives up signing in after 15 s
        const val HUNG_MS = 20_000L
        const val INSTALL_DELAY_MS = 5_000L // not between two screens of the same visit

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

        // Asked every 2 s, because a film that is taken off the page while it plays says nothing. The ids: ringing
        // somebody, the chat's camera, and a call or its practice (index.html there).
        const val WATCH_BUSY = """
            (() => {
              let last = false;
              const open = (id) => document.getElementById(id)?.hidden === false;
              setInterval(() => {
                const busy = open('btn-cancel-call') || open('chat-camera') || open('call-screen')
                  || [...document.querySelectorAll('video')].some((v) => !v.paused && !v.ended);
                if (busy === last) return;
                last = busy;
                familyApp.postMessage(JSON.stringify({ type: 'busy', busy }));
              }, 2000);
            })();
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
