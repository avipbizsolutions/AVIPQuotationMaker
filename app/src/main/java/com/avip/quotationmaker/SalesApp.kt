package com.avip.quotationmaker

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Updates are compulsory, also while the app is open: every few minutes, and whenever a screen comes
 * to the front, the app asks whether a newer version exists. If so, a box that cannot be dismissed
 * appears on whatever screen is open; "Update now" goes to the start screen, which downloads and installs it.
 */
class SalesApp : Application() {

    private val main = Handler(Looper.getMainLooper())
    private var current: Activity? = null
    private var lastCheck = 0L
    private var checking = false
    private var needed = false          // a newer version exists: every screen shows the box
    private var dialog: AlertDialog? = null
    private val tick = object : Runnable {
        override fun run() { check(); main.postDelayed(this, EVERY) }
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                current = a
                main.removeCallbacks(tick)
                if (exempt(a)) return
                // without location "Allow all the time" a recorded person gets no further than the home screen, which asks for it
                if (a !is MainActivity && (LocationGate.blocked(a) || CallTracker.blocked(a))) {
                    a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    return
                }
                CallTracker.scan(a)
                if (needed) show(a) else { check(); main.postDelayed(tick, EVERY) }
            }
            override fun onActivityPaused(a: Activity) {
                if (current === a) { current = null; main.removeCallbacks(tick) }
                if (dialog?.ownerActivity === a) { runCatching { dialog?.dismiss() }; dialog = null }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** The start screen does the update itself; the login screen comes before it. */
    private fun exempt(a: Activity) = a is SplashActivity || a is ProfileActivity

    private fun check() {
        val now = System.currentTimeMillis()
        if (checking || needed || now - lastCheck < EVERY - 5_000L) return
        checking = true
        AppScope.launch {
            val latest = withContext(Dispatchers.IO) { Updater.latestCode() }
            checking = false
            if (latest == null) return@launch // offline: ask again at the next screen or tick
            lastCheck = System.currentTimeMillis()
            if (latest > Updater.currentVersionCode(this@SalesApp)) {
                needed = true
                main.post { current?.let { if (!exempt(it)) show(it) } }
            }
        }
    }

    private fun show(a: Activity) {
        if (a.isFinishing || a.isDestroyed || dialog?.isShowing == true) return
        dialog = runCatching {
            AlertDialog.Builder(a)
                .setTitle(L("Update required"))
                .setMessage(L("A new version of AVIP Solar Sales must be installed to continue. A site visit in progress is saved. It takes a few seconds."))
                .setCancelable(false)
                .setPositiveButton(L("Update now")) { _, _ ->
                    needed = false; lastCheck = 0L
                    a.startActivity(Intent(a, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                .create().apply { setOwnerActivity(a); show() }
        }.getOrNull()
    }

    private companion object { const val EVERY = 10 * 60_000L }
}
