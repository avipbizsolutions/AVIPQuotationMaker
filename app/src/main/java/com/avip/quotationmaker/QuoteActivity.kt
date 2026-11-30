package com.avip.quotationmaker

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToLong

/**
 * A quotation straight from the Price List, without a site visit: pick a system, fill in the
 * customer's name and number, get the same Quotation PDF. It is saved on the phone like a visit
 * (marked "quick") and sent to the office with its PDF, so it shows in All Visits, in Team Visits
 * and on the office dashboard. Opened again later, the details can be changed and the PDF re-made.
 */
class QuoteActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PACKAGE = "package" // SystemPackage as JSON: a new quotation for this system
        const val EXTRA_NUMBER = "number"   // an earlier quick quotation to open again
        const val NOTE = "Quotation from price list (no site visit)"
    }

    private var v: Visit? = null
    private lateinit var pkg: SystemPackage
    private lateinit var body: LinearLayout
    private var name = ""
    private var mobile = ""
    private var address = ""
    private var district = ""
    private var funding = "Own fund"
    private var discount = ""
    private var followUpAt = 0L // optional: reminder at 10 AM on the chosen day, and the visit shows under follow-ups due
    private var followUpNote = ""
    private var busy = false
    private val notifPerm = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val number = intent.getStringExtra(EXTRA_NUMBER) ?: savedInstanceState?.getString(EXTRA_NUMBER)
        val old = number?.let { VisitStore.load(this, it) }
        val p = old?.pkg ?: intent.getStringExtra(EXTRA_PACKAGE)?.let { runCatching { SystemPackage.fromJson(JSONObject(it)) }.getOrNull() }
        if (p == null) { finish(); return }
        pkg = p
        if (old != null) {
            v = old
            name = old.name; mobile = old.mobile; address = old.address; district = old.district
            funding = old.funding.ifBlank { "Own fund" }
            discount = if (old.discount > 0) old.discount.roundToLong().toString() else ""
            followUpAt = if (old.leadStatus == "Open") old.followUpAt else 0L
            followUpNote = old.followUpNote
        }
        val root = vertical { setBackgroundColor(Ui.BG) }
        root.addView(topBar("Quotation", "${Fmt.one(pkg.kwp)} kWp ${pkg.type.label} · ${pkg.name}"))
        body = vertical { setPadding(dp(16), dp(14), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)
        if (old != null && old.isQuoted && VisitStore.quotationPdf(this, old).exists()) ready() else form()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        v?.let { outState.putString(EXTRA_NUMBER, it.number) }
    }

    private fun toast(s: String) = Toast.makeText(this, L(s), Toast.LENGTH_SHORT).show()

    private fun systemCard() = card(14) {
        addView(text("${Fmt.one(pkg.kwp)} kWp ${pkg.type.label}", 17f, Ui.TEXT, bold = true))
        addView(text(pkg.name, 12.5f, Ui.MUTED))
        addView(horizontal {
            addView(text("Price incl. GST", 12.5f, Ui.MUTED), lp(0, WRAP, 1f))
            addView(text(Fmt.inr(pkg.price), 17f, Ui.BRAND_DARK, bold = true))
        }, lp().margins(context, t = 8))
        val sub = Money.subsidy(pkg, true)
        if (sub > 0) addView(horizontal {
            addView(text("Subsidy up to", 12.5f, Ui.MUTED), lp(0, WRAP, 1f))
            addView(text(Fmt.inr(sub), 14f, 0xFF2E7D32.toInt(), bold = true))
        }, lp().margins(context, t = 2))
    }

    /** Customer details, funding and discount. */
    private fun form() {
        body.removeAllViews()
        body.addView(systemCard())
        val max = pkg.maxDiscount
        body.addView(card(14) {
            addView(text("Customer", 15f, Ui.TEXT, bold = true))
            field(this, "Customer name *", name, "Full name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 80) { name = it }
            field(this, "WhatsApp number *", mobile, "10-digit mobile", InputType.TYPE_CLASS_PHONE, maxLen = 10) { mobile = it }
            field(this, "Address", address, "Village / colony, town", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 200) { address = it }
            field(this, "District", district, "e.g. Patna", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 40) { district = it }
        }, lp().margins(this, t = 12))
        body.addView(card(14) {
            addView(text("Payment", 15f, Ui.TEXT, bold = true), lp().margins(context, b = 8))
            addView(chips(listOf("Own fund", "Loan"), funding) { funding = it })
            addView(text("With Loan, the quotation also shows the bank loan and EMI on the full price.", 12f, Ui.MUTED), lp().margins(context, t = 6))
            if (max > 0) {
                field(this, "Discount (₹), up to ${Fmt.inr(max)}", discount, "0", InputType.TYPE_CLASS_NUMBER, maxLen = 7) { discount = it }
            } else {
                addView(text("No discount allowed on this system.", 12.5f, Ui.MUTED), lp().margins(context, t = 10))
            }
        }, lp().margins(this, t = 12))
        // follow-up: optional
        body.addView(card(14) {
            addView(text("Follow-up (optional)", 15f, Ui.TEXT, bold = true))
            val fmt = java.text.SimpleDateFormat("EEE, dd MMM yyyy", java.util.Locale.ENGLISH)
            val label = text("", 14f, Ui.BRAND, bold = true) { setPadding(0, dp(10), 0, dp(4)) }
            val clear = text("Remove date", 13f, Ui.DANGER, bold = true) { setPadding(0, dp(6), 0, dp(2)) }
            fun paint() {
                label.text = L(if (followUpAt > 0) "Call back on ${fmt.format(java.util.Date(followUpAt))}  (tap to change)" else "No follow-up date  (tap to pick)")
                clear.visibility = if (followUpAt > 0) android.view.View.VISIBLE else android.view.View.GONE
            }
            label.setOnClickListener {
                val c = java.util.Calendar.getInstance()
                if (followUpAt > 0) c.timeInMillis = followUpAt else c.add(java.util.Calendar.DAY_OF_MONTH, 2)
                android.app.DatePickerDialog(this@QuoteActivity, { _, y, m, d ->
                    followUpAt = Reminders.tenAm(java.util.Calendar.getInstance().apply { set(y, m, d) }.timeInMillis)
                    paint()
                }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).apply {
                    datePicker.minDate = System.currentTimeMillis() - 1000
                }.show()
            }
            clear.setOnClickListener { followUpAt = 0L; paint() }
            addView(label); addView(clear, lp(WRAP, WRAP))
            paint()
            field(this, "Note for the call", followUpNote, "e.g. discuss with family, call after 5 PM", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, maxLen = 200) { followUpNote = it }
            addView(text("With a date, the phone reminds you at 10 AM that day and the quotation shows under Follow-ups due.", 12f, Ui.MUTED), lp().margins(context, t = 6))
        }, lp().margins(this, t = 12))
        body.addView(pillButton("Create quotation PDF", Ui.BRAND, heightDp = 54) { create() }, lp().margins(this, t = 16))
    }

    private fun create() {
        if (busy) return
        val n = name.trim()
        val m = mobile.filter { it.isDigit() }.takeLast(10)
        val d = (Fmt.parse(discount) ?: 0.0)
        when {
            n.length < 2 -> return toast("Enter the customer's name")
            m.length != 10 -> return toast("Enter the 10-digit WhatsApp number")
            d < 0 || d > pkg.maxDiscount -> return toast("Discount can be up to ${Fmt.inr(pkg.maxDiscount)}")
        }
        val visit = v ?: VisitStore.create(this).also { v = it }
        visit.apply {
            quick = true
            name = n; mobile = m; address = this@QuoteActivity.address.trim(); district = this@QuoteActivity.district.trim()
            funding = this@QuoteActivity.funding
            loanAmount = ""; downPayment = ""
            pkg = this@QuoteActivity.pkg
            this.discount = d
            if (officerName.isBlank()) officerName = Officer.name(this@QuoteActivity)
            if (officerMobile.isBlank()) officerMobile = Officer.mobile(this@QuoteActivity)
            if (siteNotes.isBlank()) siteNotes = NOTE
            if (leadStatus == "Open") { followUpAt = this@QuoteActivity.followUpAt; followUpNote = this@QuoteActivity.followUpNote.trim() }
            if (quotedAt == 0L) quotedAt = System.currentTimeMillis()
            updatedAt = System.currentTimeMillis()
        }
        // the reminder is a notification: ask once on newer Android
        if (visit.followUpAt > 0 && android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        busy = true
        val dialog = AlertDialog.Builder(this).setMessage(L("Creating PDFs…")).setCancelable(false).show()
        val app = applicationContext
        AppScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try { Pdfs(app).quotation(visit, VisitStore.quotationPdf(app, visit)); true } catch (e: Exception) { false }
            }
            busy = false
            runCatching { dialog.dismiss() }
            if (!ok) { if (!isDestroyed) toast("Could not create the PDF"); return@launch }
            // saved on the phone, and sent to the office with its PDF (queued if there is no signal)
            VisitStore.save(app, visit)
            Remote.queue(app, Remote.visitSummary(app, visit))
            Remote.queueFiles(app, visit)
            Reminders.schedule(app, visit) // sets, moves or cancels the 10 AM reminder
            if (!isDestroyed && !isFinishing) { ready(); toast("Quotation ready") }
        }
    }

    /** The PDF is made: open it, send it, or change the details. */
    private fun ready() {
        val visit = v ?: return
        val file = VisitStore.quotationPdf(this, visit)
        body.removeAllViews()
        body.addView(card(16) {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(badge(R.drawable.ic_check, Ui.BRAND, 52))
            addView(text("Quotation ready", 18f, Ui.TEXT, bold = true), lp(WRAP, WRAP).margins(context, t = 10))
            addView(text("${visit.name} · ${visit.number}", 13f, Ui.MUTED) { gravity = Gravity.CENTER }, lp(WRAP, WRAP).margins(context, t = 2))
            addView(text(Fmt.inr(visit.finalPrice) + if (visit.discount > 0) "  (discount ${Fmt.inr(visit.discount)})" else "", 16f, Ui.BRAND_DARK, bold = true), lp(WRAP, WRAP).margins(context, t = 8))
            if (visit.followUpAt > 0 && visit.leadStatus == "Open") addView(text("Follow-up: " + java.text.SimpleDateFormat("EEE, dd MMM", java.util.Locale.ENGLISH).format(java.util.Date(visit.followUpAt)), 13f, Ui.BLUE, bold = true), lp(WRAP, WRAP).margins(context, t = 6))
            addView(text("Saved on this phone in All Visits and sent to the office.", 12f, Ui.MUTED) { gravity = Gravity.CENTER }, lp(WRAP, WRAP).margins(context, t = 8))
        })
        body.addView(pillButton("Send on WhatsApp", Ui.BRAND, heightDp = 54, iconRes = R.drawable.ic_chat) {
            VisitStore.whatsapp(this, file, visit.mobile, message(visit))
        }, lp().margins(this, t = 14))
        body.addView(horizontal {
            addView(pillButton("Open PDF", Ui.BRAND_LIGHT, Ui.BRAND, heightDp = 50) { VisitStore.open(this@QuoteActivity, file) }, lp(0, WRAP, 1f).margins(context, r = 8))
            addView(pillButton("Share", Ui.BRAND_LIGHT, Ui.BRAND, heightDp = 50) { VisitStore.share(this@QuoteActivity, listOf(file), message(visit)) }, lp(0, WRAP, 1f))
        }, lp().margins(this, t = 10))
        body.addView(horizontal {
            addView(pillButton("Change details", 0xFFFFFFFF.toInt(), Ui.TEXT, heightDp = 50) { form() }, lp(0, WRAP, 1f).margins(context, r = 8))
            addView(pillButton("Done", Ui.SUN, Ui.TEXT, heightDp = 50) { finish() }, lp(0, WRAP, 1f))
        }, lp().margins(this, t = 10))
        if (visit.leadStatus == "Open") body.addView(text("Customer wants a site visit? Open this quotation from All Visits later, or start New Site Visit.", 12f, Ui.MUTED) { gravity = Gravity.CENTER }, lp().margins(this, t = 14))
    }

    private fun message(visit: Visit): String {
        val company = Catalog.settings["brand_name"]
        return "Namaste ${visit.name}, please find your $company quotation for a " +
            "${Fmt.one(pkg.kwp)} kWp ${pkg.type.label} solar system (${visit.number}). " +
            "For any question call ${visit.officerName.ifBlank { Officer.name(this) }} on ${visit.officerMobile.ifBlank { Officer.mobile(this) }}."
    }
}
