package com.avip.quotationmaker

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Calendar

/** Home: what needs doing today, one main button, a few shortcuts and the bottom bar. Lists live behind the bar. */
class MainActivity : AppCompatActivity() {

    private lateinit var content: LinearLayout
    private lateinit var top: LinearLayout
    private lateinit var bar: LinearLayout
    private var founderMonth = true // founder home: this month (or today)

    // (after either answer the screen comes to the front again, and setupRouteLogging decides what is still missing)
    private val locPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (RouteLog.locationGranted(this)) RouteLog.ensure(this)
    }
    private val bgPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        RouteLog.ensure(this)
        // the phone did not even ask (refused before): the app's settings page is the only way left
        if (!ok && bgAsked > 0 && System.currentTimeMillis() - bgAsked < 800) openAppSettings()
    }
    private var bgAsked = 0L
    private var gate: AlertDialog? = null
    private var callGate: AlertDialog? = null
    private var callAsked = 0L
    private val callPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) CallTracker.scan(this, force = true)
        // the phone did not even ask (refused before): the app's settings page is the only way left
        else if (callAsked > 0 && System.currentTimeMillis() - callAsked < 800) openAppSettings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val root = vertical { setBackgroundColor(Ui.BG) }
        top = vertical { }
        root.addView(top)
        content = vertical(16)
        root.addView(ScrollView(this).apply { addView(content) }, lp(MATCH, 0, 1f))
        bar = vertical { }
        root.addView(bar)
        setContentView(root)
        checkUpdateInBackground()
        checkAccess()
    }

    /**
     * Checks the login with the office each time the app opens online: someone disabled or
     * removed in the Team Directory is logged out; a role change (team view) applies at once.
     */
    private fun checkAccess() {
        lifecycleScope.launch {
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { Remote.call(this@MainActivity, "me") }
            }
            if (isFinishing) return@launch
            r.onSuccess { o ->
                val user = o.optJSONObject("user") ?: return@onSuccess
                val before = Officer.teamView(this@MainActivity) to Officer.role(this@MainActivity)
                Officer.refresh(this@MainActivity, user)
                var redraw = before != (Officer.teamView(this@MainActivity) to Officer.role(this@MainActivity))
                // visits removed by a founder disappear from this phone too
                val removed = o.optJSONArray("deletedVisits")
                if (removed != null && removed.length() > 0) {
                    val numbers = (0 until removed.length()).map { removed.optString(it).trim() }.filter { it.isNotBlank() }.toSet()
                    if (VisitStore.applyDeleted(this@MainActivity, numbers)) {
                        redraw = true
                        Toast.makeText(this@MainActivity, L("Some visits were removed by the office"), Toast.LENGTH_LONG).show()
                    }
                }
                if (redraw) build()
                Remote.flushAsync(this@MainActivity)
            }
            val e = r.exceptionOrNull() as? RemoteException ?: return@launch // offline: keep working
            if (!e.sessionExpired) return@launch
            Officer.signOut(this@MainActivity)
            startActivity(Intent(this@MainActivity, ProfileActivity::class.java)
                .putExtra(ProfileActivity.EXTRA_REVOKED, e.message)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
    }

    private fun checkUpdateInBackground() {
        lifecycleScope.launch {
            val latest = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Updater.fetchLatest() } ?: return@launch
            if (latest.versionCode <= Updater.currentVersionCode(this@MainActivity) || isFinishing) return@launch
            androidx.appcompat.app.AlertDialog.Builder(this@MainActivity)
                .setTitle(L("Update required"))
                .setMessage(L("Version ${latest.versionName} of AVIP Solar Sales is available and must be installed to continue. It takes a few seconds."))
                .setCancelable(false)
                .setPositiveButton(L("Update now")) { _, _ ->
                    startActivity(Intent(this@MainActivity, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        if (VisitStore.applyReset(this)) Toast.makeText(this, L("Visit records were reset by the office"), Toast.LENGTH_LONG).show()
        LeadStore.syncFromVisits(this)
        build()
        Remote.flushAsync(this)
        DeviceReport.send(this)
        refreshLeads()
        setupRouteLogging()
        setupCallTracking()
    }

    /**
     * Calls with the customers of the leads are recorded from the phone's call history (staff and franchisees, as
     * informed by the office in writing). Without the permission the app does not run for them: a box that cannot be
     * closed, which goes away by itself once the permission is given.
     */
    private fun setupCallTracking() {
        if (!CallTracker.required(this)) { runCatching { callGate?.dismiss() }; callGate = null; return }
        if (CallTracker.granted(this)) {
            runCatching { callGate?.dismiss() }; callGate = null
            CallTracker.scan(this)
            if (!CallTracker.noticeSeen(this)) AlertDialog.Builder(this).setTitle(L("Call tracking")).setMessage(L(CALL_NOTICE))
                .setCancelable(false).setPositiveButton(L("I understand")) { _, _ -> CallTracker.setNoticeSeen(this) }.show()
            return
        }
        // one box at a time: the location questions come first
        if (gate?.isShowing == true || (RouteLog.enabled(this) && (!RouteLog.hasConsented(this) || LocationGate.blocked(this)))) return
        if (callGate?.isShowing == true || isFinishing) return
        callGate = AlertDialog.Builder(this)
            .setTitle(L("Call tracking"))
            .setMessage("${L(CALL_NOTICE)}\n\n" + L("This app works only with this permission. Press Allow now and choose Allow. If the phone does not ask, press Open settings, then Permissions, then Call logs, and choose Allow.").toString())
            .setCancelable(false)
            .setPositiveButton(L("Allow now")) { _, _ ->
                callGate = null
                CallTracker.setNoticeSeen(this)
                callAsked = System.currentTimeMillis()
                callPerm.launch(android.Manifest.permission.READ_CALL_LOG)
            }
            .setNeutralButton(L("Open settings")) { _, _ -> callGate = null; CallTracker.setNoticeSeen(this); openAppSettings() }
            .create().also { it.show() }
    }

    /**
     * Field route logging. Staff are informed in writing; the app also asks for a one-time
     * acknowledgement and shows a standing "on duty" notice while recording. Only founders
     * can open the report.
     */
    private fun setupRouteLogging() {
        if (!RouteLog.enabled(this)) { RouteLog.ensure(this); return }
        if (!RouteLog.hasConsented(this)) {
            AlertDialog.Builder(this)
                .setTitle(L("Location recording"))
                .setMessage(L("On working days (9 AM to 8 PM) this app records your location for route and attendance, as informed by the office in writing. A notice stays on while it records. Only the founders can see it: your day's route, and your current location on the team map (updated about every 5 minutes)."))
                .setCancelable(false)
                .setPositiveButton(L("I understand")) { _, _ ->
                    RouteLog.setConsented(this)
                    RouteLog.setLiveNoticeSeen(this)
                    setupRouteLogging()
                }
                .show()
            return
        }
        if (!RouteLog.liveNoticeSeen(this)) { // told once to those who agreed before the team map existed
            AlertDialog.Builder(this)
                .setTitle(L("Location recording"))
                .setMessage(L("New: besides your day's route, the founders can now also see your current location on the team map during working hours (9 AM to 8 PM), updated about every 5 minutes. Nothing is recorded outside working hours."))
                .setCancelable(false)
                .setPositiveButton(L("I understand")) { _, _ -> RouteLog.setLiveNoticeSeen(this) }
                .show()
        }
        if (RouteLog.locationGranted(this)) RouteLog.ensure(this)
        if (LocationGate.blocked(this)) showLocationGate() else { runCatching { gate?.dismiss() }; gate = null }
    }

    /**
     * The app does not run for recorded staff without location "Allow all the time": a box that cannot be closed,
     * with the two ways to give the permission. It goes away by itself once the permission is there.
     */
    private fun showLocationGate() {
        if (gate?.isShowing == true || isFinishing) return
        val precise = ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        gate = AlertDialog.Builder(this)
            .setTitle(L("Location: Allow all the time"))
            .setMessage(L("This app works only when location is set to Allow all the time, with precise location on. The office records your route on working days (9 AM to 8 PM), as informed in writing.\n\nPress Allow now. If the phone opens its settings, choose Permissions, then Location, then Allow all the time."))
            .setCancelable(false)
            .setPositiveButton(L("Allow now")) { _, _ ->
                gate = null
                if (!precise) locPerms.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                else if (Build.VERSION.SDK_INT >= 29) { bgAsked = System.currentTimeMillis(); bgPerm.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
            }
            .setNeutralButton(L("Open settings")) { _, _ -> gate = null; openAppSettings() }
            .create().also { it.show() }
    }

    private fun openAppSettings() {
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) }
    }

    override fun onPause() {
        super.onPause()
        runCatching { gate?.dismiss() }; gate = null
        runCatching { callGate?.dismiss() }; callGate = null
    }

    private fun build() {
        top.removeAllViews(); top.addView(hero())
        bar.removeAllViews(); bar.addView(bottomNav("home"))
        content.removeAllViews()
        content.setPadding(dp(16), dp(16), dp(16), dp(20))
        when {
            Officer.founderOnly(this) -> founderHome()
            Officer.backend(this) -> backendHome()
            else -> salesHome()
        }
    }

    // ------------------------------------------------------------------ pieces

    private fun add(v: View, bottom: Int = 14) = content.addView(v, lp().margins(this, b = bottom))
    private fun go(cls: Class<*>, extra: (Intent) -> Unit = {}) = startActivity(Intent(this, cls).also(extra))
    private val lateRed = 0xFFB83232.toInt()

    private class Cell(val n: Int, val label: String, val alert: Boolean = false, val open: () -> Unit)

    /** The "Today" box: three figures, each opens its list. A figure that needs action is highlighted. */
    private fun todayCard(title: String, cells: List<Cell>): View = vertical(14) {
        background = rounded(Color.WHITE, dpf(16f))
        addView(horizontal {
            addView(text(title, 16f, Ui.TEXT, bold = true), lp(0, WRAP, 1f))
            addView(text(java.text.SimpleDateFormat("EEE, d MMM", java.util.Locale.ENGLISH).format(java.util.Date()), 13f, Ui.MUTED))
        })
        addView(horizontal {
            cells.forEachIndexed { i, c ->
                val hot = c.alert && c.n > 0
                addView(vertical {
                    gravity = Gravity.CENTER
                    background = rounded(if (hot) 0xFFFFF3DC.toInt() else Ui.BG, dpf(12f))
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                    minimumHeight = dp(70)
                    isClickable = true; isFocusable = true
                    foreground = context.ripple()
                    addView(text("${c.n}", 26f, Ui.TEXT, bold = true) { gravity = Gravity.CENTER })
                    addView(text(c.label, 12f, if (hot) 0xFF5C4300.toInt() else Ui.MUTED) { gravity = Gravity.CENTER; maxLines = 2 })
                    setOnClickListener { c.open() }
                }, lp(0, MATCH, 1f).margins(context, r = if (i < cells.size - 1) 8 else 0))
            }
        }, lp().margins(context, t = 10))
    }

    /** The one main button of the screen. */
    private fun mainButton(label: String, iconRes: Int, onClick: () -> Unit): View = horizontal {
        gravity = Gravity.CENTER
        background = rounded(Ui.BRAND, dpf(14f))
        minimumHeight = dp(58)
        isClickable = true; isFocusable = true
        foreground = context.ripple()
        addView(icon(iconRes, Color.WHITE, 24))
        addView(text(label, 17f, Color.WHITE, bold = true), lp(WRAP, WRAP).margins(context, l = 10))
        setOnClickListener { onClick() }
    }

    /** A row of equal shortcut buttons: icon on top, one or two words under it. */
    private fun shortcuts(items: List<Triple<Int, String, () -> Unit>>): View = horizontal {
        items.forEachIndexed { i, (res, label, open) ->
            addView(vertical {
                gravity = Gravity.CENTER
                background = rounded(Color.WHITE, dpf(14f), Ui.LINE, dp(1))
                setPadding(dp(4), dp(12), dp(4), dp(12))
                minimumHeight = dp(84)
                isClickable = true; isFocusable = true
                foreground = context.ripple()
                addView(icon(res, Ui.BRAND, 26))
                addView(text(label, 13f, Ui.TEXT, bold = true) { gravity = Gravity.CENTER; maxLines = 1 }, lp(WRAP, WRAP).margins(context, t = 8))
                setOnClickListener { open() }
            }, lp(0, WRAP, 1f).margins(context, r = if (i < items.size - 1) 10 else 0))
        }
    }

    private fun heading(title: String, link: String = "", open: () -> Unit = {}): View = horizontal {
        addView(text(title, 16f, Ui.TEXT, bold = true), lp(0, WRAP, 1f))
        if (link.isNotBlank()) addView(text(link, 14f, Ui.BRAND, bold = true) {
            setPadding(dp(10), dp(8), 0, dp(8))
            setOnClickListener { open() }
        })
    }

    private class Line(val tag: String, val color: Int, val name: String, val sub: String, val iconRes: Int, val desc: String, val action: () -> Unit, val open: () -> Unit)

    /** White box of rows: a small coloured label, a name, one line under it and one round button. */
    private fun lines(items: List<Line>): View = vertical {
        background = rounded(Color.WHITE, dpf(16f))
        items.forEachIndexed { i, l ->
            if (i > 0) addView(View(context).apply { setBackgroundColor(Ui.LINE) }, lp(MATCH, dp(1)))
            addView(horizontal {
                setPadding(dp(14), dp(10), dp(10), dp(10))
                foreground = context.ripple()
                addView(vertical {
                    addView(text(l.tag, 12f, l.color, bold = true) { maxLines = 1 })
                    addView(text(l.name, 15f, Ui.TEXT, bold = true) { maxLines = 1 })
                    if (l.sub.isNotBlank()) addView(text(l.sub, 13f, Ui.MUTED) { maxLines = 1 })
                }, lp(0, WRAP, 1f))
                addView(android.widget.FrameLayout(context).apply {
                    background = circle(Ui.BG)
                    contentDescription = l.desc
                    isClickable = true; isFocusable = true
                    addView(ImageView(context).apply {
                        setImageResource(l.iconRes)
                        imageTintList = android.content.res.ColorStateList.valueOf(Ui.BRAND)
                    }, android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                    setOnClickListener { l.action() }
                }, lp(dp(44), dp(44)).margins(context, l = 8))
                setOnClickListener { l.open() }
            })
        }
    }

    private fun quiet(message: String): View = vertical(16) {
        background = rounded(Color.WHITE, dpf(16f))
        addView(text(message, 14f, Ui.MUTED) { gravity = Gravity.CENTER })
    }

    private fun daysLate(at: Long): Int = ((Lead.startOfToday() - at) / 86_400_000L).toInt() + 1
    private fun lateWord(n: Int) = if (n == 1) tr("1 दिन LATE", "1 DAY LATE") else tr("$n दिन LATE", "$n DAYS LATE")

    private fun receiptShortcut(): Triple<Int, String, () -> Unit>? {
        if (!ReceiptStore.canMake(this)) return null
        return Triple(R.drawable.ic_rupee, "Receipt") {
            // a founder's list is everyone's receipts (it is in the bottom bar), so the button goes straight to a new one
            go(if (!Officer.founderOnly(this) && ReceiptStore.all(this).isNotEmpty()) ReceiptsActivity::class.java else ReceiptFormActivity::class.java)
        }
    }

    // ------------------------------------------------------------------ Sales Executive, Franchisee, Manager

    private fun salesHome() {
        val mine = LeadStore.mine(this).filter { it.isOpen }
        val start = Lead.startOfToday(); val end = Lead.endOfToday()
        val visitDue = VisitStore.mine(this).filter { it.followUpDue }.sortedBy { it.followUpAt }
        val leadCalls = mine.filter { it.callDue && it.stage != Lead.NEW }.sortedBy { it.nextAt }
        val fresh = mine.filter { it.stage == Lead.NEW }.sortedByDescending { it.createdAt }
        val booked = mine.filter { it.stage == Lead.VISIT && it.visitAt in start..end }.sortedBy { it.visitAt }
        val calls = leadCalls.size + visitDue.size
        val manager = Officer.teamView(this)

        val callCell = Cell(calls, tr("Call करने हैं", "Calls to make"), alert = !manager) {
            if (leadCalls.isEmpty() && visitDue.isNotEmpty()) Nav.open(this, "visits") else Nav.open(this, "leads")
        }
        val bookedCell = Cell(booked.size, tr("आज की visit", "Visits booked")) { go(ScheduleActivity::class.java) }
        val cells = if (manager) {
            val un = LeadStore.all(this).count { it.execMobile.isBlank() && it.isOpen }
            listOf(Cell(un, tr("Lead assign करनी हैं", "Leads to assign"), alert = true) { go(TeamLeadsActivity::class.java) }, callCell, bookedCell)
        } else listOf(callCell, bookedCell, Cell(fresh.size, tr("नई lead", "New leads")) { Nav.open(this, "leads") })
        add(todayCard(tr("आज", "Today"), cells))

        add(mainButton(tr("Site visit शुरू करें", "Start site visit"), R.drawable.ic_location) { go(VisitActivity::class.java) })

        add(shortcuts(listOfNotNull(
            Triple(R.drawable.ic_plus, tr("नई lead", "New lead")) { go(LeadFormActivity::class.java) },
            Triple(R.drawable.ic_calendar, tr("Visit book", "Book visit")) { go(LeadsActivity::class.java) { it.putExtra(LeadsActivity.EXTRA_PICK, true) } },
            Triple(R.drawable.ic_pdf, "Quote") { if (Nav.has(this, "prices")) Nav.open(this, "prices") else go(PriceListActivity::class.java) },
            receiptShortcut(),
        )))

        if (manager) teamToday()

        // Next up: late calls first, then today's visits and calls by time, then new leads
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.ENGLISH)
        fun openLead(l: Lead) = go(LeadActivity::class.java) { it.putExtra(LeadActivity.EXTRA_ID, l.id) }
        val late = mutableListOf<Pair<Long, Line>>(); val today = mutableListOf<Pair<Long, Line>>(); val later = mutableListOf<Pair<Long, Line>>()
        leadCalls.forEach { l ->
            val over = l.callOverdue
            val line = Line(if (over) "CALL · " + lateWord(daysLate(l.nextAt)) else "CALL · " + time.format(java.util.Date(l.nextAt)), if (over) lateRed else Ui.BLUE,
                l.name, listOf(l.area, l.nextNote).filter { it.isNotBlank() }.joinToString(" · "), R.drawable.ic_call, "Call ${l.name}", { Talk.call(this, l.mobile) }, { openLead(l) })
            (if (over) late else today).add(l.nextAt to line)
        }
        visitDue.forEach { v ->
            val over = v.followUpAt < start
            val line = Line(if (over) "FOLLOW-UP · " + lateWord(daysLate(v.followUpAt)) else tr("FOLLOW-UP · आज", "FOLLOW-UP · TODAY"), if (over) lateRed else Ui.BLUE,
                v.name.ifBlank { v.number }, listOf(v.pkg?.name ?: "", v.district).filter { it.isNotBlank() }.joinToString(" · "), R.drawable.ic_call, "Call ${v.name}",
                { VisitStore.call(this, v.mobile) }, { go(VisitActivity::class.java) { it.putExtra(VisitActivity.EXTRA_NUMBER, v.number) } })
            (if (over) late else today).add(v.followUpAt to line)
        }
        booked.forEach { l ->
            today.add(l.visitAt to Line("VISIT · " + time.format(java.util.Date(l.visitAt)), 0xFF7A4E00.toInt(), l.name, l.visitAddress.ifBlank { l.area },
                R.drawable.ic_location, "Directions to ${l.name}", { Talk.directions(this, l) }, { openLead(l) }))
        }
        fresh.forEach { l ->
            later.add(-l.createdAt to Line(tr("नई LEAD", "NEW LEAD"), Ui.BRAND, l.name, listOf(l.area, l.source).filter { it.isNotBlank() }.joinToString(" · "),
                R.drawable.ic_call, "Call ${l.name}", { Talk.call(this, l.mobile) }, { openLead(l) }))
        }
        val all = late.sortedBy { it.first } + today.sortedBy { it.first } + later.sortedBy { it.first }
        add(heading(tr("अब क्या करना है", "Next up"), if (all.size > 3) tr("सब देखें (${all.size})", "See all (${all.size})") else "") { go(ScheduleActivity::class.java) }, 8)
        if (all.isEmpty()) add(quiet(tr("आज के लिए कुछ बाकी नहीं। नई lead जोड़ें या site visit शुरू करें।", "Nothing pending for today. Add a new lead or start a site visit.")))
        else add(lines(all.take(3).map { it.second }))
    }

    /** Manager: the two people who most need a look today, from the team's leads. */
    private fun teamToday() {
        val me = Officer.mobile(this).filter { it.isDigit() }.takeLast(10)
        val start = Lead.startOfToday(); val end = Lead.endOfToday()
        val people = LeadStore.all(this).filter { it.isOpen && it.execMobile.isNotBlank() && it.execMobile.filter { c -> c.isDigit() }.takeLast(10) != me }
            .groupBy { it.execMobile.filter { c -> c.isDigit() }.takeLast(10) }
            .map { (mob, list) -> Triple(mob to (list.firstOrNull { it.exec.isNotBlank() }?.exec ?: mob), list.count { it.stage == Lead.VISIT && it.visitAt in start..end }, list.count { it.callOverdue }) }
            .sortedWith(compareByDescending<Triple<Pair<String, String>, Int, Int>> { it.third }.thenByDescending { it.second })
        if (people.isEmpty()) return
        add(heading(tr("आज मेरी team", "My team today"), tr("Team देखें", "See team")) { Nav.open(this, "team") }, 8)
        add(vertical {
            background = rounded(Color.WHITE, dpf(16f))
            people.take(2).forEachIndexed { i, (who, visits, lateCalls) ->
                if (i > 0) addView(View(context).apply { setBackgroundColor(Ui.LINE) }, lp(MATCH, dp(1)))
                addView(horizontal {
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    minimumHeight = dp(48)
                    foreground = context.ripple()
                    addView(text(who.second, 15f, Ui.TEXT, bold = true) { maxLines = 1 }, lp(0, WRAP, 1f))
                    addView(text(tr("$visits visit · $lateCalls call late", "$visits visit${if (visits == 1) "" else "s"} · $lateCalls call${if (lateCalls == 1) "" else "s"} late"), 13f, if (lateCalls > 0) lateRed else Ui.MUTED))
                    setOnClickListener { go(LeadsActivity::class.java) { it.putExtra(LeadsActivity.EXTRA_EXEC, who.first) } }
                })
            }
        })
    }

    // ------------------------------------------------------------------ Founder

    /** Founder: the company's own team and the franchisees side by side, and what is waiting for a founder. Nothing of their own. */
    private fun founderHome() {
        add(horizontal {
            background = rounded(Color.WHITE, dpf(12f))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            listOf(false to tr("आज", "Today"), true to tr("इस महीने", "This month")).forEach { (month, label) ->
                val on = founderMonth == month
                addView(text(label, 14f, if (on) Color.WHITE else Ui.MUTED, bold = on) {
                    gravity = Gravity.CENTER
                    background = rounded(if (on) Ui.BRAND else Color.TRANSPARENT, dpf(9f))
                    minHeight = dp(44)
                    setOnClickListener { founderMonth = month; build() }
                }, lp(0, WRAP, 1f))
            }
        })
        val from = if (founderMonth) Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            else Lead.startOfToday()
        val rows = TeamCache.rows(this).filter { TeamCache.date(it, "Visit Date") >= from }
        val leads = LeadStore.all(this).filter { it.createdAt >= from }
        val fr = LeadStore.franchisees(this)
        val team = LeadStore.team(this)
        fun box(title: String, sub: String, franchise: Boolean): View {
            val r = rows.filter { (it.optString("Team") == "Franchisee") == franchise }
            val l = leads.filter { (it.execMobile.filter { c -> c.isDigit() }.takeLast(10) in fr) == franchise }
            return vertical(14) {
                background = rounded(Color.WHITE, dpf(16f))
                foreground = context.ripple()
                addView(horizontal {
                    addView(vertical {
                        addView(text(title, 16f, Ui.TEXT, bold = true))
                        if (sub.isNotBlank()) addView(text(sub, 13f, Ui.MUTED))
                    }, lp(0, WRAP, 1f))
                    addView(icon(R.drawable.ic_next, Ui.BRAND, 20))
                })
                addView(horizontal {
                    listOf(l.size to "Leads", r.size to "Visits", r.count { it.optString("Lead Status") == "Converted" } to "Converted").forEach { (n, label) ->
                        addView(vertical {
                            addView(text("$n", 24f, Ui.TEXT, bold = true))
                            addView(text(label, 12f, Ui.MUTED))
                        }, lp(0, WRAP, 1f))
                    }
                }, lp().margins(context, t = 10))
                setOnClickListener { Nav.open(this@MainActivity, "team") { it.putExtra(TeamVisitsActivity.EXTRA_GROUP, if (franchise) "Franchisees" else "Own team") } }
            }
        }
        val own = team.size - fr.size
        add(box(tr("अपनी sales team", "Own sales team"), if (own > 0) "$own people" else "", false))
        add(box("Franchisees", if (fr.isNotEmpty()) "${fr.size} partner${if (fr.size == 1) "" else "s"}" else "", true))

        val waiting = mutableListOf<Line>()
        val un = LeadStore.all(this).count { it.execMobile.isBlank() && it.isOpen }
        if (un > 0) waiting += Line("LEADS", lateRed, tr("$un lead assign करनी हैं", "$un lead${if (un == 1) "" else "s"} not assigned"), tr("Backend Team और franchisee से", "From the Backend Team and franchisees"),
            R.drawable.ic_next, "Assign leads", { Nav.open(this, "leads") }, { Nav.open(this, "leads") })
        val week = ReceiptStore.all(this).filter { it.at >= System.currentTimeMillis() - 7 * 86_400_000L }
        if (week.isNotEmpty()) waiting += Line("CASH RECEIPTS", Ui.BLUE, tr("7 दिन में ${week.size} receipt", "${week.size} receipt${if (week.size == 1) "" else "s"} in 7 days"), "Total " + Fmt.inr(week.sumOf { it.amount }),
            R.drawable.ic_next, "Open cash receipts", { Nav.open(this, "receipts") }, { Nav.open(this, "receipts") })
        add(heading(tr("आपके लिए", "Needs you")), 8)
        add(if (waiting.isEmpty()) quiet(tr("अभी कुछ बाकी नहीं।", "Nothing is waiting for you.")) else lines(waiting))

        add(shortcuts(listOfNotNull(
            Triple(R.drawable.ic_pdf, "Quote") { go(PriceListActivity::class.java) },
            receiptShortcut(),
            Triple(R.drawable.ic_call, "Calls") { go(CallReportActivity::class.java) },
            Triple(R.drawable.ic_location, tr("Day route", "Routes")) { go(RouteReportActivity::class.java) },
        )))
    }

    // ------------------------------------------------------------------ Backend Team

    /** Backend Team: enter leads, make quotations and receipts, and reach every customer's quotation for PM Surya Ghar and loans. */
    private fun backendHome() {
        // the leads the office shows this person are the ones assigned to them (what they enter goes to a manager or founder)
        val mine = LeadStore.all(this).filter { it.isOpen && it.execMobile.isNotBlank() }
        val quotes = VisitStore.mine(this).count { it.quick && it.quotedAt >= System.currentTimeMillis() - 7 * 86_400_000L }
        add(todayCard(tr("आज", "Today"), listOf(
            Cell(mine.count { it.callDue || it.stage == Lead.NEW }, tr("Call करने हैं", "Calls to make"), alert = true) { Nav.open(this, "leads") },
            Cell(mine.size, tr("मेरी leads", "My leads")) { Nav.open(this, "leads") },
            Cell(quotes, tr("Quote, 7 दिन", "Quotes in 7 days")) { go(HistoryActivity::class.java) { it.putExtra(HistoryActivity.EXTRA_QUOTES, true) } },
        )))
        add(mainButton(tr("नई lead डालें", "Add new lead"), R.drawable.ic_plus) { go(LeadFormActivity::class.java) })
        add(shortcuts(listOfNotNull(
            // the backend team also goes on sales visits at times
            Triple(R.drawable.ic_location, tr("Site visit", "Site visit")) { go(VisitActivity::class.java) },
            Triple(R.drawable.ic_pdf, "Quote") { Nav.open(this, "prices") },
            receiptShortcut(),
            Triple(R.drawable.ic_folder, "Documents") { go(DocumentsActivity::class.java) },
        )))
        // follow-up calls on the visits this person made
        val start = Lead.startOfToday()
        val due = VisitStore.mine(this).filter { it.followUpDue }.sortedBy { it.followUpAt }
        if (due.isNotEmpty()) {
            add(heading(tr("मेरे follow-up", "My follow-ups due"), if (due.size > 3) tr("सब देखें (${due.size})", "See all (${due.size})") else "") { go(HistoryActivity::class.java) }, 8)
            add(lines(due.take(3).map { v ->
                val over = v.followUpAt < start
                Line(if (over) "FOLLOW-UP · " + lateWord(daysLate(v.followUpAt)) else tr("FOLLOW-UP · आज", "FOLLOW-UP · TODAY"), if (over) lateRed else Ui.BLUE,
                    v.name.ifBlank { v.number }, listOf(v.pkg?.name ?: "", v.district).filter { it.isNotBlank() }.joinToString(" · "), R.drawable.ic_call, "Call ${v.name}",
                    { VisitStore.call(this, v.mobile) }, { go(VisitActivity::class.java) { it.putExtra(VisitActivity.EXTRA_NUMBER, v.number) } })
            }))
        }
        val latest = TeamCache.rows(this).sortedByDescending { TeamCache.date(it, "Visit Date") }.take(3)
        add(heading(tr("नई quotations", "Latest quotations"), tr("सब देखें", "See all")) { Nav.open(this, "customers") }, 8)
        if (latest.isEmpty()) add(quiet(tr("Customer की quotations यहाँ दिखेंगी।", "Customers' quotations will show here.")))
        else add(lines(latest.map { o ->
            val funding = o.optString("Funding").trim()
            Line(funding.ifBlank { "Quotation" }.uppercase(), if (funding.contains("loan", true)) Ui.BLUE else Ui.BRAND, o.optString("Customer").ifBlank { o.optString("Visit No") },
                listOf(o.optString("System").ifBlank { o.optString("System Type") }, o.optString("Sales Executive")).filter { it.isNotBlank() }.joinToString(" · "),
                R.drawable.ic_next, "Open customer quotations", { Nav.open(this, "customers") }, { Nav.open(this, "customers") })
        }))
    }

    /** Leads (and, for those who see the team, team visits and receipts) from the office in the background; the home screen redraws when they arrive. */
    private fun refreshLeads() {
        lifecycleScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val leads = runCatching { LeadStore.refresh(this@MainActivity); LeadStore.syncFromVisits(this@MainActivity) }.isSuccess
                val needTeam = Officer.founderOnly(this@MainActivity) || Officer.backend(this@MainActivity)
                val team = needTeam && runCatching { TeamCache.refresh(this@MainActivity) }.isSuccess
                val receipts = Officer.founderOnly(this@MainActivity) && runCatching { ReceiptStore.refresh(this@MainActivity) }.isSuccess
                leads || team || receipts
            }
            if (ok && !isFinishing) build()
        }
    }

    /** Who is logged in, and the way to the profile. Language and price refresh are under More. */
    private fun hero(): View = horizontal {
        setBackgroundColor(Ui.BRAND)
        setPadding(dp(18), dp(16), dp(16), dp(16))
        val name = Officer.name(context)
        addView(vertical {
            addView(text("Namaste", 13f, 0xFFD6EBDD.toInt()))
            addView(text(name, 21f, Color.WHITE, bold = true) { maxLines = 1 })
            addView(text(Officer.role(context).ifBlank { "Sales Executive" }, 13f, 0xFFD6EBDD.toInt()) { maxLines = 1 })
        }, lp(0, WRAP, 1f))
        addView(text(name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifBlank { "•" }, 15f, Ui.BRAND, bold = true) {
            gravity = Gravity.CENTER
            background = circle(Color.WHITE)
            contentDescription = "My profile"
            setOnClickListener { startActivity(Intent(context, ProfileActivity::class.java)) }
        }, lp(dp(44), dp(44)))
    }
}
