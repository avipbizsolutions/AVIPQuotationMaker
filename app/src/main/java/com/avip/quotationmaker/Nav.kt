package com.avip.quotationmaker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The bottom bar: Home and four more places, chosen by Sales App Role. A place opened from the
 * bar shows the same bar (no back arrow); Back or Home returns to the home screen.
 */
object Nav {
    const val EXTRA = "navTab"

    class Tab(val key: String, val label: String, val icon: Int, val intent: (Context) -> Intent?)

    private val home = Tab("home", "Home", R.drawable.ic_home) { null }
    private val more = Tab("more", "More", R.drawable.ic_more) { Intent(it, MoreActivity::class.java) }
    private val prices = Tab("prices", "Prices", R.drawable.ic_tag) { Intent(it, PriceListActivity::class.java) }

    fun tabs(c: Context): List<Tab> = when {
        Officer.founderOnly(c) -> listOf(home,
            Tab("team", "Team", R.drawable.ic_chart) { Intent(it, TeamVisitsActivity::class.java) },
            Tab("leads", "Leads", R.drawable.ic_person) { Intent(it, TeamLeadsActivity::class.java) },
            Tab("receipts", "Receipts", R.drawable.ic_rupee) { Intent(it, ReceiptsActivity::class.java) }, more)
        Officer.backend(c) -> listOf(home,
            Tab("leads", "Leads", R.drawable.ic_person) { Intent(it, LeadsActivity::class.java).putExtra(LeadsActivity.EXTRA_ALL, true) },
            Tab("customers", "Customers", R.drawable.ic_pdf) { Intent(it, TeamVisitsActivity::class.java) }, prices, more)
        else -> listOf(home,
            Tab("leads", "Leads", R.drawable.ic_person) { Intent(it, LeadsActivity::class.java) },
            Tab("visits", "Visits", R.drawable.ic_location) { Intent(it, HistoryActivity::class.java) },
            if (Officer.teamView(c)) Tab("team", "Team", R.drawable.ic_chart) { Intent(it, TeamVisitsActivity::class.java) } else prices,
            more)
    }

    fun has(c: Context, key: String) = tabs(c).any { it.key == key }

    /** Opens a place of the bar from anywhere; a place that is not in this role's bar opens as a normal screen. */
    fun open(a: Activity, key: String, extra: (Intent) -> Unit = {}) {
        val tab = tabs(a).firstOrNull { it.key == key } ?: return
        if (key == "home") { if (a !is MainActivity) a.finish(); return }
        val i = tab.intent(a) ?: return
        extra(i)
        a.startActivity(i.putExtra(EXTRA, key))
        a.overridePendingTransition(0, 0)
        if (a !is MainActivity) { a.finish(); a.overridePendingTransition(0, 0) }
    }

    private fun seenKey(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** An office announcement the user has not opened More to read yet. */
    fun unreadNote(c: Context): Boolean {
        val note = Catalog.settings["announcement"]
        return note.isNotBlank() && seenKey(c).getString("noteSeen", "") != note
    }
    fun markNoteRead(c: Context) = seenKey(c).edit().putString("noteSeen", Catalog.settings["announcement"]).apply()
}

/** The bar itself, with [active] highlighted. */
fun Activity.bottomNav(active: String): View = vertical {
    setBackgroundColor(Color.WHITE)
    elevation = dpf(10f)
    addView(View(context).apply { setBackgroundColor(Ui.LINE) }, lp(MATCH, dp(1)))
    addView(horizontal {
        Nav.tabs(context).forEach { t ->
            val on = t.key == active
            val color = if (on) Ui.BRAND else Ui.MUTED
            addView(FrameLayout(context).apply {
                isClickable = true; isFocusable = true
                foreground = context.ripple()
                contentDescription = t.label
                addView(vertical {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, dp(9), 0, dp(9))
                    addView(icon(t.icon, color, 24))
                    addView(text(t.label, 11.5f, color, bold = on) { maxLines = 1; gravity = Gravity.CENTER }, lp(WRAP, WRAP).margins(context, t = 3))
                }, FrameLayout.LayoutParams(MATCH, WRAP))
                if (t.key == "more" && !on && Nav.unreadNote(context)) addView(View(context).apply { background = circle(Ui.SUN) },
                    FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8); leftMargin = dp(14) })
                setOnClickListener { if (!on) Nav.open(this@bottomNav, t.key) }
            }, lp(0, WRAP, 1f))
        }
    })
}

/** The bar's place this screen was opened as, or null when it was opened as a normal screen with a back arrow. */
fun Activity.navTab(): String? = intent.getStringExtra(Nav.EXTRA)?.takeIf { Nav.has(this, it) }

/** The last team list read from the office (also what Team Visits shows first), for the figures on the home screen. */
object TeamCache {
    private val formats = listOf("dd-MMM-yyyy", "M/d/yyyy", "yyyy-MM-dd").map { SimpleDateFormat(it, Locale.ENGLISH).apply { isLenient = false } }
    private fun file(c: Context) = File(c.filesDir, "team_visits.json")

    fun rows(c: Context): List<JSONObject> = try {
        val a = JSONArray(file(c).readText())
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    } catch (_: Exception) { emptyList() }

    /** Blocking: off the main thread. */
    fun refresh(c: Context) { file(c).writeText(Remote.teamVisits(c).toString()) }

    fun date(o: JSONObject, k: String): Long {
        val t = o.optString(k, "").trim().substringBefore(' ')
        if (t.isBlank()) return 0L
        for (f in formats) try { synchronized(f) { return f.parse(t)!!.time } } catch (_: Exception) {}
        return 0L
    }
}

/** Everything that is not needed every minute: announcement, schedule, documents, prices refresh, language, profile. */
class MoreActivity : AppCompatActivity() {
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val tab = navTab()
        val root = vertical { setBackgroundColor(Ui.BG) }
        root.addView(topBar("More", Officer.name(this), showBack = tab == null))
        body = vertical { setPadding(dp(16), dp(14), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        if (tab != null) root.addView(bottomNav(tab))
        setContentView(root)
        Nav.markNoteRead(this)
    }

    override fun onResume() { super.onResume(); fill() }

    private fun row(title: String, sub: String, iconRes: Int, open: () -> Unit): View = horizontal {
        background = rounded(Color.WHITE, dpf(14f), Ui.LINE, dp(1))
        setPadding(dp(14), dp(12), dp(10), dp(12))
        minimumHeight = dp(60)
        foreground = context.ripple()
        addView(icon(iconRes, Ui.BRAND, 24))
        addView(vertical {
            addView(text(title, 15.5f, Ui.TEXT, bold = true))
            if (sub.isNotBlank()) addView(text(sub, 12.5f, Ui.MUTED))
        }, lp(0, WRAP, 1f).margins(context, l = 14))
        addView(icon(R.drawable.ic_next, Ui.MUTED, 20))
        setOnClickListener { open() }
    }

    private fun go(cls: Class<*>, extra: (Intent) -> Unit = {}) = startActivity(Intent(this, cls).also(extra))

    private fun fill() {
        body.removeAllViews()
        fun add(v: View) = body.addView(v, lp().margins(this, b = 10))
        val note = Catalog.settings["announcement"]
        if (note.isNotBlank()) body.addView(vertical {
            background = rounded(Ui.SUN_LIGHT, dpf(14f), Ui.SUN, dp(1))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(text(tr("Office की सूचना", "From the office"), 12f, 0xFF5C4300.toInt(), bold = true))
            addView(text(note, 14f, Ui.TEXT), lp().margins(context, t = 4))
        }, lp().margins(this, b = 14))

        val founderOnly = Officer.founderOnly(this); val backend = Officer.backend(this)
        if (!Nav.has(this, "prices")) add(row("Price List", "All systems and prices · make a quotation", R.drawable.ic_tag) { go(PriceListActivity::class.java) })
        if (!founderOnly && !backend) add(row(tr("मेरी Schedule", "My schedule"), tr("Visits और call-backs, 14 दिन", "Visits and call-backs, next 14 days"), R.drawable.ic_calendar) { go(ScheduleActivity::class.java) })
        if (Officer.teamView(this) && !founderOnly)
            add(row("Team Leads", tr("Assign और pipeline", "Assign leads and see the pipeline"), R.drawable.ic_person) { go(TeamLeadsActivity::class.java) })
        if (Officer.founder(this)) add(row("Calls", tr("Leads से हुई calls और बात का समय", "Calls with leads, talk time, leads not called"), R.drawable.ic_call) { go(CallReportActivity::class.java) })
        if (Officer.founder(this)) add(row("Day Route Report", tr("हर executive का दिन का route", "Each executive's day route"), R.drawable.ic_location) { go(RouteReportActivity::class.java) })
        if (!Nav.has(this, "receipts") && (ReceiptStore.canMake(this) || ReceiptStore.seesAll(this)))
            add(row("Cash Receipts", if (ReceiptStore.seesAll(this)) "Every receipt made by the team" else "Receipts you made · make a new one", R.drawable.ic_rupee) { go(ReceiptsActivity::class.java) })
        if (InvoiceStore.canMake(this)) add(row("Tax Invoices", if (InvoiceStore.seesAll(this)) "Every tax invoice · make a new one" else "For the bank after project completion", R.drawable.ic_pdf) { go(InvoicesActivity::class.java) })
        val quotes = VisitStore.mine(this).count { it.quick }
        if (backend) add(row(tr("मेरी site visits", "My site visits"), tr("आपकी की हुई visits", "The visits you made: open, follow up, share"), R.drawable.ic_location) { go(HistoryActivity::class.java) })
        add(row("My quotations", if (quotes > 0) "$quotes made from the Price List" else "Quotations you make from the Price List come here", R.drawable.ic_pdf) {
            go(HistoryActivity::class.java) { it.putExtra(HistoryActivity.EXTRA_QUOTES, true) }
        })
        add(row("Documents", tr("Brochure, rate card, forms", "Brochures, rate card, forms"), R.drawable.ic_folder) { go(DocumentsActivity::class.java) })

        body.addView(text(tr("App", "App"), 13f, Ui.MUTED, bold = true), lp().margins(this, t = 8, b = 8))
        val ago = if (Catalog.updatedAt > 0) DateUtils.getRelativeTimeSpanString(Catalog.updatedAt).toString() else "—"
        add(row("Refresh prices", (if (Catalog.isLive) "Live prices" else "Saved prices") + " · updated $ago · ${Catalog.packages.size} systems", R.drawable.ic_refresh) {
            Toast.makeText(this, L("Refreshing prices…"), Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val ok = Catalog.refresh(this@MoreActivity)
                Toast.makeText(this@MoreActivity, L(if (ok) "Prices updated" else "Couldn't refresh. Using saved prices."), Toast.LENGTH_SHORT).show()
                if (!isFinishing) fill()
            }
        })
        add(row(if (Lang.english) "हिंदी में देखें" else "Switch to English", if (Lang.english) "Screen language: English" else "Screen language: Hindi-English", R.drawable.ic_chat) {
            Lang.set(this, !Lang.english); recreate()
        })
        add(row("My profile", listOf(Officer.role(this), Officer.mobile(this)).filter { it.isNotBlank() }.joinToString(" · "), R.drawable.ic_person) { go(ProfileActivity::class.java) })
        body.addView(text("AVIP Solar Sales · v" + Updater.currentVersionName(this), 12f, Ui.MUTED) { gravity = Gravity.CENTER }, lp().margins(this, t = 8))
    }
}
