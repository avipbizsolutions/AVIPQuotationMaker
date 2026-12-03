package com.avip.quotationmaker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Push notifications. The office sends a silent "look now" when a lead was added or given to someone; the phone
 * then fetches its own leads and tells its person of a lead newly given to them (and a manager or founder of a
 * new lead that nobody has yet). The message itself carries no customer, name or number.
 */
object Push {
    private const val PREFS = "push"

    /** Where Firebase reaches this phone ("" until Firebase has given one, or in a build without Firebase). */
    fun token(c: Context): String = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("token", "") ?: ""

    fun save(c: Context, token: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("token", token).apply()
    }

    /** Asks Firebase for this phone's address; when it is new, the office is told with the phone report. */
    fun refresh(context: Context) {
        val c = context.applicationContext
        try {
            if (FirebaseApp.getApps(c).isEmpty()) return // a build without the Firebase project file
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
                if (!t.isNullOrBlank() && t != token(c)) {
                    save(c, t)
                    DeviceReport.send(c)
                    // (a report may be on its way without the address: once more a little later, so one opening of the app is enough)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ DeviceReport.send(c) }, 6000)
                }
            }
        } catch (_: Throwable) {
        }
    }
}

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Push.save(applicationContext, token)
        DeviceReport.send(applicationContext)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val c = applicationContext
        if (Officer.token(c).isBlank()) return
        try { LeadNews.check(c) } catch (_: Throwable) { } // no signal just now: the leads come at the next opening
    }
}

/** What is new in the leads since the phone last had them. */
object LeadNews {
    private const val CHANNEL = "lead_news"
    private fun ten(m: String) = m.filter { it.isDigit() }.takeLast(10)

    /** Blocking (fetches the leads): off the main thread. */
    @Synchronized
    fun check(c: Context) {
        val first = LeadStore.refreshedAt(c) == 0L
        val before = LeadStore.all(c).associateBy { it.id }
        LeadStore.refresh(c)
        if (first) return // nothing to compare with: no flood of old leads
        val after = LeadStore.all(c)
        val me = ten(Officer.mobile(c)); val myName = Officer.name(c).trim()
        // given to this person now (not before), and not one they took for themselves on this phone
        val mine = if (me.length != 10) emptyList() else after.filter { l ->
            l.isOpen && ten(l.execMobile) == me && (before[l.id]?.let { ten(it.execMobile) != me } ?: !l.createdBy.trim().equals(myName, ignoreCase = true))
        }
        // new and with nobody: for those who assign leads
        val free = if (!Officer.teamView(c)) emptyList() else after.filter { l ->
            l.isOpen && l.execMobile.isBlank() && before[l.id] == null && !l.createdBy.trim().equals(myName, ignoreCase = true)
        }
        runCatching { LeadAlarms.rescheduleAll(c) }
        if (mine.isEmpty() && free.isEmpty()) return
        Lang.load(c)
        if (mine.isNotEmpty()) show(c, 7301,
            if (mine.size == 1) tr("नई lead मिली: ${mine[0].name}", "New lead for you: ${mine[0].name}") else tr("${mine.size} नई leads मिलीं", "${mine.size} new leads for you"),
            mine.map { listOf(it.name, it.area, it.source).filter { x -> x.isNotBlank() }.joinToString(" · ") }, mine.singleOrNull())
        if (free.isNotEmpty()) show(c, 7302,
            if (free.size == 1) tr("नई lead, किसी को दें: ${free[0].name}", "New lead to assign: ${free[0].name}") else tr("${free.size} नई leads, किसी को दें", "${free.size} new leads to assign"),
            free.map { listOf(it.name, it.area, it.createdBy).filter { x -> x.isNotBlank() }.joinToString(" · ") }, free.singleOrNull())
    }

    private fun show(c: Context, id: Int, title: String, lines: List<String>, one: Lead?) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        c.getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(CHANNEL, "New leads", NotificationManager.IMPORTANCE_HIGH))
        val intent = (if (one != null) Intent(c, LeadActivity::class.java).putExtra(LeadActivity.EXTRA_ID, one.id) else Intent(c, LeadsActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(c, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        lines.take(6).forEach { style.addLine(it) }
        if (lines.size > 6) style.addLine("+${lines.size - 6} …")
        val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_stat_update).setColor(Ui.BRAND)
            .setContentTitle(title).setContentText(lines.firstOrNull() ?: "").setStyle(style)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setContentIntent(open).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(c).notify(id, n) } catch (_: SecurityException) {}
    }
}
