package org.bunsenbrenner.webconference.family

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** Who is calling, and two big buttons. Shown over the lock screen. Not exported, so its extras can be trusted. */
class IncomingCallActivity : AppCompatActivity() {
    private val timer = Handler(Looper.getMainLooper())
    private val close: () -> Unit = { finishAndRemoveTask() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overLockScreen(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {} // neither answering nor declining by accident
        })
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        if (Ringing.onOver === close) Ringing.onOver = null
        super.onDestroy()
    }

    private fun handle(intent: Intent) {
        val call = RingingCall.from(intent)
        if (call == null || call.remaining <= 0) { close(); return }
        if (intent.getBooleanExtra(ACCEPT, false)) { accept(call); return }
        Ringing.onOver = close
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed(close, call.remaining)
        setContentView(layout(call))
    }

    private fun accept(call: RingingCall) {
        Ringing.accept(this, call)
        close()
    }

    private fun layout(call: RingingCall) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(ContextCompat.getColor(context, R.color.background))
        addView(text(call.name, 40f))
        addView(text(getString(R.string.incoming_title), 24f))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(64), dp(16), 0)
            addView(button(R.string.decline, 0xFFC62828.toInt()) { Ringing.reject(applicationContext, call); close() }, buttonSize())
            addView(button(R.string.accept, 0xFF2E7D32.toInt()) { accept(call) }, buttonSize())
        })
    }

    private fun text(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        setPadding(dp(24), dp(8), dp(24), dp(8))
    }

    private fun button(label: Int, color: Int, action: () -> Unit) = Button(this).apply {
        setText(label); textSize = 24f; isAllCaps = false; setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        setOnClickListener { isEnabled = false; action() }
    }

    private fun buttonSize() = LinearLayout.LayoutParams(0, dp(96), 1f).apply { setMargins(dp(12), 0, dp(12), 0) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object { const val ACCEPT = "accept" }
}
