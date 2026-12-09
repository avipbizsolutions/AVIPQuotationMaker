package com.avip.quotationmaker

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Call report, for the founders only: for a period, each person's calls with the customers of their leads
 * (dialled, connected, talk time) and the open leads nobody has spoken with yet since they were given.
 * The office refuses the data to anyone else.
 */
class CallReportActivity : AppCompatActivity() {
    private lateinit var body: android.widget.LinearLayout
    private var period = 0          // 0 today, 1 yesterday, 2 last 7 days, 3 last 30 days
    private var execMobile = ""
    private var data: JSONObject? = null
    private var loading = false
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFmt = SimpleDateFormat("hh:mm a", Locale.ENGLISH)
    private val dateTimeFmt = SimpleDateFormat("d MMM, hh:mm a", Locale.ENGLISH)
    private val red = 0xFFB3261E.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        if (!Officer.founder(this) && !Officer.founderOnly(this)) { finish(); return }
        body = leadScreen("Calls", tr("सिर्फ Founders", "Founders only"), right = listOf(barButton(R.drawable.ic_refresh) { load() }))
        load()
    }

    private fun range(): Pair<String, String> {
        val today = Lead.startOfToday()
        return when (period) {
            1 -> dayFmt.format(Date(today - 86_400_000L)).let { it to it }
            2 -> dayFmt.format(Date(today - 6 * 86_400_000L)) to dayFmt.format(Date(today))
            3 -> dayFmt.format(Date(today - 29 * 86_400_000L)) to dayFmt.format(Date(today))
            else -> dayFmt.format(Date(today)).let { it to it }
        }
    }

    private fun load() {
        if (loading) return
        loading = true
        render()
        val (from, to) = range()
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { Remote.call(this@CallReportActivity, "callReport", JSONObject().put("from", from).put("to", to).put("execMobile", execMobile)) }
            }
            loading = false
            if (isFinishing) return@launch
            r.onSuccess { data = it }
            render()
            r.exceptionOrNull()?.let {
                android.widget.Toast.makeText(this@CallReportActivity, (it as? RemoteException)?.message ?: tr("नहीं खुला", "Could not load"), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun render() {
        body.removeAllViews()
        val periods = listOf(tr("आज", "Today"), tr("कल", "Yesterday"), tr("7 दिन", "7 days"), tr("30 दिन", "30 days"))
        body.addView(chips(periods, periods[period]) { p -> period = periods.indexOf(p); load() }, lp().margins(this, b = 10))
        val d = data
        val people = d?.optJSONArray("people")
        if (people != null && (people.length() > 0 || execMobile.isNotBlank())) {
            val names = mutableListOf(tr("सब", "Everyone")); val mobiles = mutableListOf("")
            for (i in 0 until people.length()) { val p = people.getJSONObject(i); names.add(p.optString("name").substringBefore(' ')); mobiles.add(p.optString("mobile")) }
            if (execMobile.isNotBlank() && execMobile !in mobiles) { names.add("…"); mobiles.add(execMobile) }
            val sel = mobiles.indexOf(execMobile).coerceAtLeast(0)
            body.addView(android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(chips(names, names[sel]) { p -> execMobile = mobiles[names.indexOf(p)]; load() })
            }, lp().margins(this, b = 10))
        }
        if (loading) { body.addView(text(tr("आ रहा है…", "Loading…"), 14f, Ui.MUTED)); return }
        if (d == null) return
        // totals
        var dialled = 0; var connected = 0; var talk = 0L
        for (i in 0 until (people?.length() ?: 0)) { val p = people!!.getJSONObject(i); dialled += p.optInt("dialled"); connected += p.optInt("connected"); talk += p.optLong("talkSec") }
        body.addView(card(12) {
            addView(horizontal {
                addView(stat("$dialled", tr("Calls किए", "Dialled")), lp(0, WRAP, 1f).margins(context, r = 6))
                addView(stat("$connected", tr("बात हुई", "Connected")), lp(0, WRAP, 1f).margins(context, r = 6))
                addView(stat(hm(talk), tr("बात का समय", "Talk time")), lp(0, WRAP, 1f).margins(context, r = 6))
                addView(stat("${d.optInt("pendingCount")}", tr("Call बाकी", "Not called"), if (d.optInt("pendingCount") > 0) red else Ui.BRAND), lp(0, WRAP, 1f))
            })
        }, lp().margins(this, b = 12))
        // per person
        if (people == null || people.length() == 0) {
            body.addView(card(20) {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(text(tr("इस समय में कोई call नहीं मिली।", "No calls with leads in this period."), 14f, Ui.MUTED) { gravity = Gravity.CENTER })
                addView(text(tr("नया app (call record वाला) phone में होना चाहिए।", "Calls are recorded once the person has the new app and allowed call history."), 12f, Ui.MUTED) { gravity = Gravity.CENTER })
            }, lp().margins(this, b = 12))
        }
        for (i in 0 until (people?.length() ?: 0)) body.addView(personCard(people!!.getJSONObject(i)), lp().margins(this, b = 10))
        // leads nobody has spoken with yet
        val pending = d.optJSONArray("pending")
        if (pending != null && pending.length() > 0) {
            body.addView(text(tr("अभी तक बात नहीं हुई (${d.optInt("pendingCount")})", "Not spoken with yet (${d.optInt("pendingCount")})"), 15f, Ui.TEXT, bold = true), lp().margins(this, t = 8, b = 2))
            body.addView(text(tr("Open leads जिनके customer से lead मिलने के बाद बात नहीं हुई, सबसे पुरानी पहले।", "Open leads whose customer has not been spoken with since the lead was given, oldest first."), 12f, Ui.MUTED), lp().margins(this, b = 8))
            for (i in 0 until minOf(pending.length(), 60)) body.addView(pendingRow(pending.getJSONObject(i)), lp().margins(this, b = 8))
        }
        // the calls themselves (one person, or everyone)
        val calls = d.optJSONArray("calls")
        if (calls != null && calls.length() > 0) {
            body.addView(text(tr("Calls (${d.optInt("callCount")})", "Calls (${d.optInt("callCount")})"), 15f, Ui.TEXT, bold = true), lp().margins(this, t = 8, b = 8))
            body.addView(card(4) {
                for (i in 0 until minOf(calls.length(), 150)) addView(callRow(calls.getJSONObject(i), showExec = execMobile.isBlank()))
            }, lp().margins(this, b = 12))
        }
    }

    private fun hm(sec: Long): String = if (sec < 3600) "${sec / 60}m" else "${sec / 3600}h ${(sec % 3600) / 60}m"

    private fun personCard(p: JSONObject): View = card(14) {
        isClickable = true; foreground = context.ripple()
        setOnClickListener { execMobile = if (execMobile == p.optString("mobile")) "" else p.optString("mobile"); load() }
        addView(horizontal {
            addView(text(p.optString("name"), 16f, Ui.TEXT, bold = true), lp(0, WRAP, 1f))
            if (p.optLong("firstAt") > 0) addView(text(timeFmt.format(Date(p.optLong("firstAt"))) + " → " + timeFmt.format(Date(p.optLong("lastAt"))), 12f, Ui.MUTED))
        })
        addView(horizontal {
            addView(stat("${p.optInt("dialled")}", tr("Calls किए", "Dialled")), lp(0, WRAP, 1f).margins(context, r = 6))
            addView(stat("${p.optInt("connected")}", tr("बात हुई", "Connected")), lp(0, WRAP, 1f).margins(context, r = 6))
            addView(stat(hm(p.optLong("talkSec")), tr("बात का समय", "Talk time")), lp(0, WRAP, 1f))
        }, lp().margins(context, t = 10))
        val avg = if (p.optInt("connected") + p.optInt("incoming") > 0) p.optLong("talkSec") / (p.optInt("connected") + p.optInt("incoming")) else 0L
        addView(text(listOf(
            tr("नहीं उठा", "Not answered") + " ${p.optInt("notAnswered")}",
            tr("आई", "Incoming") + " ${p.optInt("incoming")}",
            tr("छूटी", "Missed") + " ${p.optInt("missed")}",
            tr("customers", "Customers") + " ${p.optInt("customers")}",
            tr("औसत", "Average") + " " + CallTracker.duration(avg),
        ).joinToString("  ·  "), 12.5f, Ui.MUTED), lp().margins(context, t = 8))
        if (p.optInt("pending") > 0) addView(text(tr("${p.optInt("pending")} lead से अभी तक बात नहीं", "${p.optInt("pending")} lead${if (p.optInt("pending") == 1) "" else "s"} not spoken with yet"), 13f, red, bold = true), lp().margins(context, t = 6))
    }

    private fun pendingRow(o: JSONObject): View = card(12) {
        isClickable = true; foreground = context.ripple()
        setOnClickListener { open(o.optString("id")) }
        addView(horizontal {
            addView(text(o.optString("name"), 15f, Ui.TEXT, bold = true), lp(0, WRAP, 1f))
            val h = o.optInt("hours")
            addView(text(if (h < 24) tr("$h घंटे", "${h}h ago") else tr("${h / 24} दिन", "${h / 24}d ago"), 12.5f, if (h >= 24) red else Ui.MUTED, bold = true))
        })
        val tries = o.optInt("tries")
        addView(text(o.optString("exec") + "  ·  " + o.optString("stage") + "  ·  " +
            (if (tries > 0) tr("$tries बार call, नहीं उठा", "$tries tr${if (tries == 1) "y" else "ies"}, not answered") else tr("call नहीं किया", "not dialled")) +
            (if (o.optLong("lastTry") > 0) " (" + dateTimeFmt.format(Date(o.optLong("lastTry"))) + ")" else ""), 12.5f, Ui.MUTED), lp().margins(context, t = 4))
    }

    private fun callRow(o: JSONObject, showExec: Boolean): View = horizontal {
        setPadding(dp(10), dp(9), dp(10), dp(9))
        isClickable = true; foreground = context.ripple()
        setOnClickListener { open(o.optString("leadId")) }
        val dir = o.optString("dir"); val dur = o.optLong("dur")
        val ok = dur > 0 && (dir == "Outgoing" || dir == "Incoming")
        addView(text(when (dir) { "Outgoing" -> "↗"; "Incoming" -> "↙"; else -> "✕" }, 16f, if (ok) Ui.BRAND else red, bold = true), lp(dp(26), WRAP))
        addView(vertical {
            addView(text(o.optString("customer").ifBlank { o.optString("mobile") }, 14f, Ui.TEXT, bold = true))
            addView(text(dateTimeFmt.format(Date(o.optLong("at"))) + (if (showExec) "  ·  " + o.optString("exec") else ""), 12f, Ui.MUTED))
        }, lp(0, WRAP, 1f))
        addView(text(if (ok) CallTracker.duration(dur) else if (dir == "Outgoing") tr("नहीं उठा", "No answer") else if (dir == "Rejected") tr("काटी", "Rejected") else tr("छूटी", "Missed"), 12.5f, if (ok) Ui.TEXT else red, bold = ok))
    }

    private fun open(id: String) {
        if (id.isBlank() || LeadStore.get(this, id) == null) {
            android.widget.Toast.makeText(this, tr("यह lead इस phone पर नहीं — Leads refresh करें", "This lead is not on this phone: refresh the leads"), android.widget.Toast.LENGTH_SHORT).show(); return
        }
        startActivity(Intent(this, LeadActivity::class.java).putExtra(LeadActivity.EXTRA_ID, id))
    }

    private fun stat(value: String, label: String, color: Int = Ui.BRAND): View = vertical {
        background = rounded(Ui.BG, dpf(12f))
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(10), dp(6), dp(10))
        addView(text(value, 17f, color, bold = true) { gravity = Gravity.CENTER; maxLines = 1 })
        addView(text(label, 11f, Ui.MUTED) { gravity = Gravity.CENTER; maxLines = 1 })
    }
}
