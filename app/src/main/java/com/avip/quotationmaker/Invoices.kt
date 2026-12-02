package com.avip.quotationmaker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * A tax invoice for a completed solar system, to give to the bank. Made by a founder, a manager or the backend
 * team. The office gives the number (one after the other in the financial year) and works out the GST, so an
 * invoice is made only with internet. It cannot be changed afterwards; a founder can cancel it, and the number
 * is then never used again. Founders see every invoice, the others the ones they made.
 */
class Invoice(val number: String, val date: Long) {
    var name = ""; var mobile = ""; var address = ""; var gstin = ""
    var system = ""; var kw = 0.0
    var total = 0.0; var goods = 0.0; var goodsGst = 0.0; var service = 0.0; var serviceGst = 0.0; var roundOff = 0.0
    var goodsRate = 5.0; var serviceRate = 18.0
    var visitNo = ""; var remarks = ""
    var cancelled = false; var cancelledBy = ""
    var by = ""; var byMobile = ""; var byRole = ""

    fun toJson(): JSONObject = JSONObject().put("number", number).put("date", date).put("name", name).put("mobile", mobile).put("address", address).put("gstin", gstin)
        .put("system", system).put("kw", kw).put("total", total).put("goods", goods).put("goodsGst", goodsGst).put("service", service).put("serviceGst", serviceGst)
        .put("roundOff", roundOff).put("goodsRate", goodsRate).put("serviceRate", serviceRate).put("visitNo", visitNo).put("remarks", remarks)
        .put("cancelled", cancelled).put("cancelledBy", cancelledBy).put("by", by).put("byMobile", byMobile).put("byRole", byRole)

    companion object {
        fun from(o: JSONObject) = Invoice(o.optString("number"), o.optLong("date")).apply {
            name = o.optString("name"); mobile = o.optString("mobile"); address = o.optString("address"); gstin = o.optString("gstin")
            system = o.optString("system"); kw = o.optDouble("kw", 0.0)
            total = o.optDouble("total", 0.0); goods = o.optDouble("goods", 0.0); goodsGst = o.optDouble("goodsGst", 0.0)
            service = o.optDouble("service", 0.0); serviceGst = o.optDouble("serviceGst", 0.0); roundOff = o.optDouble("roundOff", 0.0)
            goodsRate = o.optDouble("goodsRate", 5.0); serviceRate = o.optDouble("serviceRate", 18.0)
            visitNo = o.optString("visitNo"); remarks = o.optString("remarks")
            cancelled = o.optBoolean("cancelled"); cancelledBy = o.optString("cancelledBy")
            by = o.optString("by"); byMobile = o.optString("byMobile"); byRole = o.optString("byRole")
        }
        val SYSTEMS = listOf("On-grid", "Hybrid", "Off-grid")
        /** Rupees with paise, Indian commas: 1,15,702.48 */
        fun money(v: Double): String = NumberFormat.getNumberInstance(Locale("en", "IN")).apply { minimumFractionDigits = 2; maximumFractionDigits = 2 }.format(v)
    }
}

object InvoiceStore {
    private const val PREFS = "invoices"

    /** Who may make a tax invoice: founders, managers and the backend team. */
    fun canMake(c: Context) = Officer.founder(c) || Officer.role(c) in listOf("Founder", "Manager", "Backend Team")
    /** Who sees every invoice and may cancel one: the founders. */
    fun seesAll(c: Context) = Officer.founder(c) || Officer.role(c) == "Founder"

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The invoices last read from the office. Newest first. */
    fun all(c: Context): List<Invoice> = try {
        val a = JSONArray(p(c).getString("list", "[]"))
        (0 until a.length()).map { Invoice.from(a.getJSONObject(it)) }.sortedWith(compareByDescending<Invoice> { it.date }.thenByDescending { it.number })
    } catch (_: Exception) { emptyList() }

    private fun write(c: Context, list: List<Invoice>) = p(c).edit().putString("list", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    private fun keep(c: Context, i: Invoice) = write(c, listOf(i) + all(c).filter { it.number != i.number })

    /** Asks the office to make the invoice. [ref] is the same when the same form is sent again, so there is never a second invoice. Blocking. */
    fun make(c: Context, ref: String, body: JSONObject): Invoice {
        val o = Remote.call(c, "invoice", body.put("ref", ref).put("appVersion", Updater.currentVersionName(c))).optJSONObject("invoice")
            ?: throw IllegalStateException("The office did not send the invoice back. Open Tax Invoices and check before trying again.")
        return Invoice.from(o).also { keep(c, it) }
    }

    /** Blocking. */
    fun refresh(c: Context): List<Invoice> {
        val arr = Remote.call(c, "invoices").optJSONArray("invoices") ?: JSONArray()
        val list = (0 until arr.length()).map { Invoice.from(arr.getJSONObject(it)) }
        write(c, list)
        return all(c)
    }

    /** Founders only. The invoice stays in the list, marked cancelled. Blocking. */
    fun cancel(c: Context, number: String) {
        Remote.call(c, "invoiceCancel", JSONObject().put("number", number)).optJSONObject("invoice")?.let { keep(c, Invoice.from(it)) }
    }

    fun pdf(c: Context, i: Invoice): File = File(File(c.cacheDir, "shared/invoices").apply { mkdirs() }, "Tax-Invoice-${i.number.replace('/', '-')}.pdf")
}

class InvoiceFormActivity : AppCompatActivity() {
    private val ref = UUID.randomUUID().toString() // one per opened form: sending it again cannot make a second invoice
    private var type = Invoice.SYSTEMS[0]
    private var busy = false
    private var date = System.currentTimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        if (!InvoiceStore.canMake(this)) { finish(); return }
        val root = vertical { setBackgroundColor(Ui.BG) }
        root.addView(topBar("Tax Invoice", "For the bank, after the project is complete"))
        val body = vertical { setPadding(dp(16), dp(14), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)

        var name = ""; var mobile = ""; var address = ""; var gstin = ""; var kw = ""; var details = ""; var cost = ""; var visitNo = ""
        // invoice date: today, or an earlier day of this financial year (1 April onwards)
        val dayFmt = SimpleDateFormat("EEE, dd MMM yyyy", Locale.ENGLISH)
        val fyStart = java.util.Calendar.getInstance().apply {
            if (get(java.util.Calendar.MONTH) < java.util.Calendar.APRIL) add(java.util.Calendar.YEAR, -1)
            set(java.util.Calendar.MONTH, java.util.Calendar.APRIL); set(java.util.Calendar.DAY_OF_MONTH, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        body.addView(card(14) {
            addView(text("Invoice date *", 15f, Ui.TEXT, bold = true))
            val shown = text(dayFmt.format(Date(date)), 16f, Ui.BRAND_DARK, bold = true)
            addView(horizontal {
                gravity = Gravity.CENTER_VERTICAL
                addView(shown, lp(0, WRAP, 1f))
                addView(pillButton("Change", Ui.BRAND_LIGHT, Ui.BRAND, heightDp = 40, iconRes = R.drawable.ic_calendar) {
                    val cal = java.util.Calendar.getInstance().apply { timeInMillis = date }
                    android.app.DatePickerDialog(this@InvoiceFormActivity, { _, y, m, d ->
                        cal.set(y, m, d, 12, 0, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
                        date = cal.timeInMillis; shown.text = dayFmt.format(Date(date))
                    }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH))
                        .apply { datePicker.minDate = fyStart; datePicker.maxDate = System.currentTimeMillis() }.show()
                }, lp(WRAP, WRAP))
            }, lp().margins(context, t = 8))
            addView(text("Today, or an earlier day of this financial year.", 12f, Ui.MUTED), lp().margins(context, t = 4))
        }, lp().margins(this, b = 12))
        body.addView(card(14) {
            addView(text("Customer", 15f, Ui.TEXT, bold = true))
            field(this, "Customer name *", "", "As in the bank's loan papers", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 80) { name = it }
            field(this, "Address *", "", "House, village / colony, town, district, PIN", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 250) { address = it }
            field(this, "Mobile", "", "10-digit mobile", InputType.TYPE_CLASS_PHONE, maxLen = 10) { mobile = it }
            field(this, "Customer GSTIN (only if they have one)", "", "leave blank for a home customer", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, maxLen = 15) { gstin = it }
        })
        val split = text("", 12.5f, Ui.BRAND_DARK, bold = true)
        body.addView(card(14) {
            addView(text("Solar system", 15f, Ui.TEXT, bold = true))
            addView(text("System type *", 13f, Ui.MUTED, bold = true), lp().margins(context, t = 10, b = 6))
            addView(chips(Invoice.SYSTEMS, type) { type = it })
            field(this, "Capacity (kW) *", "", "e.g. 3", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL, maxLen = 6) { kw = it }
            field(this, "Make / details", "", "e.g. Microtek panels and inverter", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, maxLen = 120) { details = it }
            field(this, "Project cost (₹), GST included *", "", "the full amount the customer pays", InputType.TYPE_CLASS_NUMBER, maxLen = 9) {
                cost = it
                val a = Fmt.parse(it) ?: 0.0
                split.text = if (a >= 1000) "${Fmt.inr(a)} · ${Fmt.words(a)}\nTaxable value about ${Fmt.inr(a / 1.089)}, GST about ${Fmt.inr(a - a / 1.089)}" else ""
            }
            addView(split, lp().margins(context, t = 6))
            field(this, "Quotation / visit no. (if any)", "", "e.g. AVQ-VK-261130-01", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, maxLen = 40) { visitNo = it }
        }, lp().margins(this, t = 12))
        body.addView(text("Check every detail against the bank's papers. A tax invoice gets the next invoice number and cannot be changed afterwards; only a founder can cancel it.", 12.5f, Ui.DANGER), lp().margins(this, t = 12))
        body.addView(pillButton("Make tax invoice", Ui.BRAND, heightDp = 54) {
            val amt = Math.round(Fmt.parse(cost) ?: 0.0).toDouble()
            val k = Fmt.parse(kw) ?: 0.0
            val g = gstin.trim().uppercase()
            when {
                busy -> return@pillButton
                name.trim().length < 2 -> { toast("Enter the customer's name"); return@pillButton }
                address.trim().length < 5 -> { toast("Enter the customer's address"); return@pillButton }
                mobile.isNotBlank() && mobile.filter { it.isDigit() }.takeLast(10).length != 10 -> { toast("Enter the 10-digit mobile number, or leave it blank"); return@pillButton }
                g.isNotBlank() && !Regex("^[0-9]{2}[A-Z0-9]{13}$").matches(g) -> { toast("The GSTIN has 15 characters. Leave it blank if the customer has none."); return@pillButton }
                k <= 0 || k > 1000 -> { toast("Enter the capacity in kW"); return@pillButton }
                amt < 1000 -> { toast("Enter the project cost"); return@pillButton }
            }
            val system = "${Fmt.one(k)} kW $type solar power system" + if (details.isNotBlank()) " (${details.trim()})" else ""
            AlertDialog.Builder(this)
                .setTitle(L("Make this tax invoice?"))
                .setMessage(L("Dated ${dayFmt.format(Date(date))}\n${name.trim()}\n$system\n${Fmt.inr(amt)} including GST\n\nIt gets the next invoice number and cannot be changed afterwards."))
                .setPositiveButton(L("Make tax invoice")) { _, _ ->
                    busy = true
                    val body2 = JSONObject().put("name", name.trim()).put("mobile", mobile.filter { it.isDigit() }.takeLast(10)).put("address", address.trim()).put("gstin", g)
                        .put("system", system).put("kw", k).put("total", amt).put("visitNo", visitNo.trim()).put("date", date)
                    Toast.makeText(this, L("Making the invoice…"), Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        var made: Invoice? = null
                        val err = withContext(Dispatchers.IO) {
                            try { made = InvoiceStore.make(this@InvoiceFormActivity, ref, body2); "" }
                            catch (e: Exception) { if (e is RemoteException && e.network) "No internet. A tax invoice needs the office to give its number: try again when you have signal." else (e.message ?: "Could not make the invoice") }
                        }
                        busy = false
                        if (isFinishing) return@launch
                        val inv = made
                        if (inv == null) { toast(err); return@launch }
                        startActivity(Intent(this@InvoiceFormActivity, InvoicesActivity::class.java).putExtra(InvoicesActivity.EXTRA_OPEN, inv.number))
                        finish()
                    }
                }
                .setNegativeButton(L("Check again"), null).show()
        }, lp().margins(this, t = 16))
    }

    private fun toast(s: String) = Toast.makeText(this, L(s), Toast.LENGTH_LONG).show()
}

/** Tax invoices: every one for a founder (who can cancel), otherwise the ones the person made. Tap one for its PDF. */
class InvoicesActivity : AppCompatActivity() {
    companion object { const val EXTRA_OPEN = "open" } // an invoice just made: show its PDF actions at once

    private lateinit var list: LinearLayout
    private var note = ""
    private var loading = false
    private val day = SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        if (!InvoiceStore.canMake(this)) { finish(); return }
        val all = InvoiceStore.seesAll(this)
        val root = vertical { setBackgroundColor(Ui.BG) }
        root.addView(topBar("Tax Invoices", if (all) "Every invoice · founders can cancel" else "Invoices you made", right = listOf(barButton(R.drawable.ic_refresh) { load() })))
        list = vertical { setPadding(dp(16), dp(12), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, lp(MATCH, 0, 1f))
        root.addView(vertical {
            setPadding(dp(16), dp(8), dp(16), dp(12))
            addView(pillButton("New tax invoice", Ui.SUN, Ui.TEXT, heightDp = 52, iconRes = R.drawable.ic_plus) {
                startActivity(Intent(this@InvoicesActivity, InvoiceFormActivity::class.java))
            })
        })
        setContentView(root)
        intent.getStringExtra(EXTRA_OPEN)?.let { no -> InvoiceStore.all(this).firstOrNull { it.number == no }?.let { actions(it) } }
    }

    override fun onResume() { super.onResume(); fill(); load() }

    private fun load() {
        if (loading) return
        loading = true; note = ""
        lifecycleScope.launch {
            try { withContext(Dispatchers.IO) { InvoiceStore.refresh(this@InvoicesActivity) } }
            catch (e: Exception) { note = if (e is RemoteException && e.network) "No internet. Showing the saved list." else (e.message ?: "Could not load") }
            loading = false
            if (!isFinishing) fill()
        }
    }

    private fun fill() {
        list.removeAllViews()
        val items = InvoiceStore.all(this)
        val live = items.filter { !it.cancelled }
        if (note.isNotBlank()) list.addView(text(note, 13f, Ui.DANGER, bold = true), lp().margins(this, b = 8))
        list.addView(text("${live.size} invoice${if (live.size == 1) "" else "s"} · ${Fmt.inr(live.sumOf { it.total })}" + if (items.size > live.size) " · ${items.size - live.size} cancelled" else "", 13f, Ui.MUTED, bold = true), lp().margins(this, b = 8))
        if (items.isEmpty()) { list.addView(text("No tax invoices yet", 14f, Ui.MUTED) { gravity = Gravity.CENTER }, lp().margins(this, t = 30)); return }
        items.take(300).forEach { r ->
            list.addView(card(14) {
                foreground = context.ripple()
                addView(horizontal {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(text(r.name, 15.5f, if (r.cancelled) Ui.MUTED else Ui.TEXT, bold = true) { maxLines = 1 }, lp(0, WRAP, 1f))
                    addView(text(Fmt.inr(r.total), 16f, if (r.cancelled) Ui.MUTED else Ui.BRAND_DARK, bold = true))
                })
                addView(text(listOf(r.number, day.format(Date(r.date))).joinToString("  ·  "), 12f, Ui.MUTED), lp().margins(context, t = 2))
                addView(text(listOf(r.system, "by ${r.by}" + if (r.byRole.isNotBlank()) " (${r.byRole})" else "").filter { it.isNotBlank() }.joinToString("  ·  "), 12.5f, Ui.TEXT) { maxLines = 2 }, lp().margins(context, t = 4))
                if (r.cancelled) addView(text("CANCELLED" + if (r.cancelledBy.isNotBlank()) " by ${r.cancelledBy}" else "", 12f, Ui.DANGER, bold = true), lp().margins(context, t = 4))
                setOnClickListener { actions(r) }
            }, lp().margins(this, b = 10))
        }
    }

    private fun actions(r: Invoice) {
        val items = mutableListOf("Open PDF", "Send on WhatsApp", "Share")
        if (r.cancelled) items.remove("Send on WhatsApp")
        if (InvoiceStore.seesAll(this) && !r.cancelled) items += "Cancel invoice"
        AlertDialog.Builder(this).setTitle("${r.number} · ${Fmt.inr(r.total)}")
            .setItems(items.map { L(it).toString() }.toTypedArray()) { _, i ->
                when (items[i]) {
                    "Cancel invoice" -> confirmCancel(r)
                    else -> withPdf(r) { f ->
                        val msg = "Namaste ${r.name}, here is tax invoice ${r.number} for ${Fmt.inr(r.total)} from ${Catalog.settings["brand_name"].ifBlank { "AVIP Solar" }} for your solar system. Thank you."
                        when (items[i]) {
                            "Open PDF" -> VisitStore.open(this, f)
                            "Send on WhatsApp" -> VisitStore.whatsapp(this, f, r.mobile, msg)
                            else -> VisitStore.share(this, listOf(f), if (r.cancelled) "" else msg)
                        }
                    }
                }
            }.show()
    }

    private fun withPdf(r: Invoice, then: (File) -> Unit) {
        val f = InvoiceStore.pdf(this, r)
        val app = applicationContext
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { try { Pdfs(app).invoice(r, f); true } catch (_: Exception) { false } }
            if (isFinishing) return@launch
            if (ok) then(f) else Toast.makeText(this@InvoicesActivity, L("Could not create the PDF"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmCancel(r: Invoice) {
        AlertDialog.Builder(this).setTitle(L("Cancel invoice ${r.number}?"))
            .setMessage(L("${Fmt.inr(r.total)} for ${r.name}, made by ${r.by}.\n\nIt stays in the list marked CANCELLED with your name, and its number is not used again. This cannot be undone. Tell your accountant."))
            .setPositiveButton(L("Cancel invoice")) { _, _ ->
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) { try { InvoiceStore.cancel(this@InvoicesActivity, r.number); "" } catch (e: Exception) { e.message ?: "Could not cancel" } }
                    if (isFinishing) return@launch
                    Toast.makeText(this@InvoicesActivity, L(if (err.isBlank()) "Invoice cancelled" else err), Toast.LENGTH_LONG).show()
                    fill()
                }
            }.setNegativeButton(L("Keep it"), null).show()
    }
}
