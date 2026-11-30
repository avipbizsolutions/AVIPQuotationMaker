package com.avip.quotationmaker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A receipt for cash taken from a customer. Made by a Franchisee, a Manager or the Backend Team;
 * once made it cannot be changed or deleted by them. It goes to the office at once (queued without
 * signal); founders see every receipt in the app and on the dashboard and only they can delete one.
 */
class Receipt(val number: String, val at: Long) {
    var name = ""; var mobile = ""; var address = ""
    var amount = 0.0
    var towards = ""; var visitNo = ""; var remarks = ""
    var by = ""; var byMobile = ""; var byRole = ""

    fun toJson(): JSONObject = JSONObject().put("number", number).put("at", at).put("name", name).put("mobile", mobile).put("address", address)
        .put("amount", amount).put("towards", towards).put("visitNo", visitNo).put("remarks", remarks)
        .put("by", by).put("byMobile", byMobile).put("byRole", byRole)

    companion object {
        fun from(o: JSONObject) = Receipt(o.optString("number"), o.optLong("at")).apply {
            name = o.optString("name"); mobile = o.optString("mobile"); address = o.optString("address")
            amount = o.optDouble("amount", 0.0); towards = o.optString("towards"); visitNo = o.optString("visitNo"); remarks = o.optString("remarks")
            by = o.optString("by"); byMobile = o.optString("byMobile"); byRole = o.optString("byRole")
        }
        val TOWARDS = listOf("Booking advance", "Part payment", "Full payment", "Other")
    }
}

object ReceiptStore {
    private const val PREFS = "receipts"

    /** Who may make a cash receipt. */
    fun canMake(c: Context) = Officer.role(c) in listOf("Franchisee", "Manager", "Backend Team", "Founder")
    /** Who sees every receipt and may delete one: the founders. */
    fun seesAll(c: Context) = Officer.founder(c)

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Receipts known to this phone: made here, or last read from the office. Newest first. */
    fun all(c: Context): List<Receipt> = try {
        val a = JSONArray(p(c).getString("list", "[]"))
        (0 until a.length()).map { Receipt.from(a.getJSONObject(it)) }.sortedByDescending { it.at }
    } catch (_: Exception) { emptyList() }

    private fun write(c: Context, list: List<Receipt>) = p(c).edit().putString("list", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()

    fun nextNumber(c: Context): String {
        val day = SimpleDateFormat("yyMMdd", Locale.ENGLISH).format(Date())
        val initials = Officer.name(c).split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifBlank { "AV" }
        val key = "RC-$initials${Officer.mobile(c).filter { it.isDigit() }.takeLast(2)}-$day"
        val n = p(c).getInt(key, 0) + 1
        p(c).edit().putInt(key, n).apply()
        return "$key-${n.toString().padStart(2, '0')}"
    }

    /** Saves a new receipt on the phone and queues it for the office. */
    fun add(c: Context, r: Receipt) {
        write(c, listOf(r) + all(c).filter { it.number != r.number })
        Remote.queue(c, JSONObject(r.toJson().toString()).put("kind", "receipt").put("appVersion", Updater.currentVersionName(c)))
    }

    /** The office list (own receipts; every receipt for a founder). Receipts not yet sent stay. Blocking. */
    fun refresh(c: Context): List<Receipt> {
        val arr = Remote.call(c, "receipts").optJSONArray("receipts") ?: JSONArray()
        val server = (0 until arr.length()).map { Receipt.from(arr.getJSONObject(it)) }
        val waiting = Remote.waitingReceipts(c)
        val local = all(c).filter { it.number in waiting && server.none { s -> s.number == it.number } }
        val merged = (server + local).sortedByDescending { it.at }
        write(c, merged)
        return merged
    }

    /** Founders only. Blocking. */
    fun delete(c: Context, number: String) {
        Remote.call(c, "receiptDelete", JSONObject().put("number", number))
        write(c, all(c).filter { it.number != number })
    }

    /** Made again from the receipt's details whenever it is opened (kept in the shareable cache folder). */
    fun pdf(c: Context, r: Receipt): File = File(File(c.cacheDir, "shared/receipts").apply { mkdirs() }, "Receipt-${r.number}.pdf")
}

class ReceiptFormActivity : AppCompatActivity() {
    private var towards = Receipt.TOWARDS[0]
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        if (!ReceiptStore.canMake(this)) { finish(); return }
        val root = vertical { setBackgroundColor(Ui.BG) }
        root.addView(topBar("Cash Receipt", "For cash received from a customer"))
        val body = vertical { setPadding(dp(16), dp(14), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        setContentView(root)

        var name = ""; var mobile = ""; var address = ""; var amount = ""; var visitNo = ""; var remarks = ""
        body.addView(card(14) {
            addView(text("Customer", 15f, Ui.TEXT, bold = true))
            field(this, "Customer name *", "", "Full name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 80) { name = it }
            field(this, "Mobile *", "", "10-digit mobile", InputType.TYPE_CLASS_PHONE, maxLen = 10) { mobile = it }
            field(this, "Address", "", "Village / colony, town", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, maxLen = 200) { address = it }
        })
        val words = text("", 12.5f, Ui.BRAND_DARK, bold = true)
        body.addView(card(14) {
            addView(text("Cash received", 15f, Ui.TEXT, bold = true))
            field(this, "Amount (₹) *", "", "e.g. 5000", InputType.TYPE_CLASS_NUMBER, maxLen = 8) {
                amount = it
                val a = Fmt.parse(it) ?: 0.0
                words.text = if (a > 0) Fmt.inr(a) + " · " + Fmt.words(a) else ""
            }
            addView(words, lp().margins(context, t = 6))
            addView(text("Received towards", 13f, Ui.MUTED, bold = true), lp().margins(context, t = 12, b = 6))
            addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips(Receipt.TOWARDS, towards) { towards = it }) })
            field(this, "Quotation / visit no. (if any)", "", "e.g. AVQ-VK-261130-01", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, maxLen = 40) { visitNo = it }
            field(this, "Remarks", "", "optional", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, maxLen = 200) { remarks = it }
        }, lp().margins(this, t = 12))
        body.addView(text("Check the amount with the customer before you continue. A receipt cannot be changed or deleted after it is made; only a founder can delete it.", 12.5f, Ui.DANGER), lp().margins(this, t = 12))
        body.addView(pillButton("Make receipt", Ui.BRAND, heightDp = 54) {
            val amt = Fmt.parse(amount) ?: 0.0
            val m = mobile.filter { it.isDigit() }.takeLast(10)
            when {
                busy -> return@pillButton
                name.trim().length < 2 -> { toast("Enter the customer's name"); return@pillButton }
                m.length != 10 -> { toast("Enter the 10-digit mobile number"); return@pillButton }
                amt < 1 -> { toast("Enter the amount received"); return@pillButton }
                amt > 199_999 -> { toast("Cash of ₹2,00,000 or more cannot be taken from one customer. Ask the office."); return@pillButton }
            }
            AlertDialog.Builder(this)
                .setTitle(L("Make this receipt?"))
                .setMessage(L("${Fmt.inr(amt)} in cash from ${name.trim()}.\n${Fmt.words(amt)}\n\nIt cannot be changed or deleted afterwards."))
                .setPositiveButton(L("Make receipt")) { _, _ ->
                    val r = Receipt(ReceiptStore.nextNumber(this), System.currentTimeMillis())
                    r.name = name.trim(); r.mobile = m; r.address = address.trim(); r.amount = Math.round(amt).toDouble()
                    r.towards = towards; r.visitNo = visitNo.trim(); r.remarks = remarks.trim()
                    r.by = Officer.name(this); r.byMobile = Officer.mobile(this); r.byRole = Officer.role(this)
                    busy = true
                    ReceiptStore.add(this, r)
                    startActivity(Intent(this, ReceiptsActivity::class.java).putExtra(ReceiptsActivity.EXTRA_OPEN, r.number))
                    finish()
                }
                .setNegativeButton(L("Check again"), null).show()
        }, lp().margins(this, t = 16))
    }

    private fun toast(s: String) = Toast.makeText(this, L(s), Toast.LENGTH_LONG).show()
}

/** The receipts: one's own, or every receipt for a founder (who can delete). Tap a receipt for its PDF. */
class ReceiptsActivity : AppCompatActivity() {
    companion object { const val EXTRA_OPEN = "open" } // a receipt just made: show its PDF actions at once

    private lateinit var list: LinearLayout
    private var note = ""
    private var loading = false
    private val day = SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.ENGLISH)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val all = ReceiptStore.seesAll(this)
        if (!all && !ReceiptStore.canMake(this)) { finish(); return }
        val root = vertical { setBackgroundColor(Ui.BG) }
        val tab = navTab()
        root.addView(topBar("Cash Receipts", if (all) "Every receipt · founders can delete" else "Receipts you made", showBack = tab == null, right = listOf(barButton(R.drawable.ic_refresh) { load() })))
        list = vertical { setPadding(dp(16), dp(12), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, lp(MATCH, 0, 1f))
        if (ReceiptStore.canMake(this)) root.addView(vertical {
            setPadding(dp(16), dp(8), dp(16), dp(12))
            addView(pillButton("New cash receipt", Ui.SUN, Ui.TEXT, heightDp = 52, iconRes = R.drawable.ic_plus) {
                startActivity(Intent(this@ReceiptsActivity, ReceiptFormActivity::class.java))
            })
        })
        if (tab != null) root.addView(bottomNav(tab))
        setContentView(root)
        intent.getStringExtra(EXTRA_OPEN)?.let { no -> ReceiptStore.all(this).firstOrNull { it.number == no }?.let { actions(it) } }
    }

    override fun onResume() { super.onResume(); fill(); load() }

    private fun load() {
        if (loading) return
        loading = true; note = ""
        lifecycleScope.launch {
            try { withContext(Dispatchers.IO) { ReceiptStore.refresh(this@ReceiptsActivity) } }
            catch (e: Exception) { note = if (e is RemoteException && e.network) "No internet. Showing the saved list." else (e.message ?: "Could not load") }
            loading = false
            if (!isFinishing) fill()
        }
    }

    private fun fill() {
        list.removeAllViews()
        val items = ReceiptStore.all(this)
        val waiting = Remote.waitingReceipts(this)
        if (note.isNotBlank()) list.addView(text(note, 13f, Ui.DANGER, bold = true), lp().margins(this, b = 8))
        list.addView(text("${items.size} receipt${if (items.size == 1) "" else "s"} · ${Fmt.inr(items.sumOf { it.amount })}", 13f, Ui.MUTED, bold = true), lp().margins(this, b = 8))
        if (items.isEmpty()) { list.addView(text("No receipts yet", 14f, Ui.MUTED) { gravity = Gravity.CENTER }, lp().margins(this, t = 30)); return }
        items.take(300).forEach { r ->
            list.addView(card(14) {
                foreground = context.ripple()
                addView(horizontal {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(text(r.name, 15.5f, Ui.TEXT, bold = true) { maxLines = 1 }, lp(0, WRAP, 1f))
                    addView(text(Fmt.inr(r.amount), 16f, Ui.BRAND_DARK, bold = true))
                })
                addView(text(listOf(r.number, day.format(Date(r.at))).joinToString("  ·  "), 12f, Ui.MUTED), lp().margins(context, t = 2))
                addView(text(listOf(r.towards, r.visitNo, "by ${r.by}" + if (r.byRole.isNotBlank()) " (${r.byRole})" else "").filter { it.isNotBlank() }.joinToString("  ·  "), 12.5f, Ui.TEXT), lp().margins(context, t = 4))
                if (r.number in waiting) addView(text("Waiting to be sent to the office", 12f, Ui.SUN, bold = true), lp().margins(context, t = 4))
                setOnClickListener { actions(r) }
            }, lp().margins(this, b = 10))
        }
    }

    private fun actions(r: Receipt) {
        val items = mutableListOf("Open PDF", "Send on WhatsApp", "Share")
        if (ReceiptStore.seesAll(this)) items += "Delete receipt"
        AlertDialog.Builder(this).setTitle("${r.number} · ${Fmt.inr(r.amount)}")
            .setItems(items.map { L(it).toString() }.toTypedArray()) { _, i ->
                when (items[i]) {
                    "Delete receipt" -> confirmDelete(r)
                    else -> withPdf(r) { f ->
                        val msg = "Namaste ${r.name}, here is the receipt ${r.number} for ${Fmt.inr(r.amount)} received in cash by ${Catalog.settings["brand_name"].ifBlank { "AVIP Solar" }}. Thank you."
                        when (items[i]) {
                            "Open PDF" -> VisitStore.open(this, f)
                            "Send on WhatsApp" -> VisitStore.whatsapp(this, f, r.mobile, msg)
                            else -> VisitStore.share(this, listOf(f), msg)
                        }
                    }
                }
            }.show()
    }

    private fun withPdf(r: Receipt, then: (File) -> Unit) {
        val f = ReceiptStore.pdf(this, r)
        val app = applicationContext
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { try { Pdfs(app).receipt(r, f); true } catch (_: Exception) { false } }
            if (isFinishing) return@launch
            if (ok) then(f) else Toast.makeText(this@ReceiptsActivity, L("Could not create the PDF"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(r: Receipt) {
        AlertDialog.Builder(this).setTitle(L("Delete receipt ${r.number}?"))
            .setMessage(L("${Fmt.inr(r.amount)} from ${r.name}, made by ${r.by}.\n\nIt is removed for everyone. A line stays in the office record of deleted receipts with your name."))
            .setPositiveButton(L("Delete")) { _, _ ->
                lifecycleScope.launch {
                    val err = withContext(Dispatchers.IO) { try { ReceiptStore.delete(this@ReceiptsActivity, r.number); "" } catch (e: Exception) { e.message ?: "Could not delete" } }
                    if (isFinishing) return@launch
                    Toast.makeText(this@ReceiptsActivity, L(if (err.isBlank()) "Receipt deleted" else err), Toast.LENGTH_LONG).show()
                    fill()
                }
            }.setNegativeButton(L("Cancel"), null).show()
    }
}
