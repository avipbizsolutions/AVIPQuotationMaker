package com.avip.quotationmaker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CIBIL check before a loan application, at no cost: the customer opens their own free CIBIL report
 * on their own phone and shows the score; the app notes the score and whether the report has a default
 * or write-off, and says how the loan is likely to go. The report itself and the customer's CIBIL login
 * are never kept. The result goes to the office with the visit number and shows in the team view.
 */
object Cibil {
    const val FREE_PAGE = "https://www.cibil.com/freecibilscore"
    private const val PREFS = "cibil"

    /** The banks' usual floor for a rooftop solar loan. "cibil_min" in the price sheet's App Settings changes it. */
    fun cutoff(): Int = Catalog.settings["cibil_min"].toIntOrNull()?.takeIf { it in 300..900 } ?: 680

    class Result(val score: Int, val noHistory: Boolean, val bad: Boolean, val at: Long) {
        fun json(): JSONObject = JSONObject().put("score", score).put("noHistory", noHistory).put("bad", bad).put("at", at)
        val scoreText get() = if (noHistory) "No history" else "$score"
    }

    class Verdict(val label: String, val color: Int, val bg: Int, val advice: String)

    fun verdict(r: Result): Verdict {
        val min = cutoff()
        return when {
            r.bad -> Verdict("Not eligible", 0xFFB83232.toInt(), 0xFFFDECEC.toInt(), "The report shows a default or write-off. Banks do not give the solar loan in that case. Talk to the customer about paying in cash.")
            r.noHistory -> Verdict("Likely to pass", Ui.BRAND, Ui.BRAND_LIGHT, "No credit history. Banks accept customers who have never taken a loan. Go ahead with the application.")
            r.score >= min -> Verdict("Likely to pass", Ui.BRAND, Ui.BRAND_LIGHT, "The score is $min or more. Go ahead with the loan application.")
            r.score >= min - 30 -> Verdict("Borderline", 0xFF7A4E00.toInt(), Ui.SUN_LIGHT, "A little below $min. Ask the bank branch before applying; some banks accept a lower score.")
            else -> Verdict("Unlikely to pass", 0xFFB83232.toInt(), 0xFFFDECEC.toInt(), "The score is well below $min. Ask the bank before applying, or talk to the customer about paying in cash.")
        }
    }

    /** The result last entered on this phone for a visit. */
    fun local(c: Context, number: String): Result? = try {
        val o = JSONObject(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(number, "") ?: "")
        Result(o.optInt("score"), o.optBoolean("noHistory"), o.optBoolean("bad"), o.optLong("at"))
    } catch (_: Exception) { null }

    /** The result the office sent with a team-view row. */
    fun fromTeam(o: JSONObject): Result? {
        val s = o.optString("CIBIL Score").trim()
        if (s.isBlank()) return null
        val at = try { SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH).parse(o.optString("CIBIL Checked"))?.time ?: 0L } catch (_: Exception) { 0L }
        return Result(s.toIntOrNull() ?: 0, s.toIntOrNull() == null, o.optString("CIBIL Default") == "Yes", at)
    }

    /** Kept on the phone at once and queued for the office (sent when there is internet). */
    fun save(c: Context, number: String, customer: String, r: Result) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(number, r.json().toString()).apply()
        Remote.queue(c, JSONObject().put("kind", "cibil").put("number", number).put("customer", customer)
            .put("score", r.score).put("noHistory", r.noHistory).put("hasDefault", r.bad).put("at", r.at)
            .put("appVersion", Updater.currentVersionName(c)))
    }

    /** One line for lists: "CIBIL 712 · Likely to pass · 30 Nov". */
    fun line(r: Result): String = "CIBIL ${r.scoreText} · ${verdict(r).label}" +
        if (r.at > 0) " · " + SimpleDateFormat("dd MMM", Locale.ENGLISH).format(Date(r.at)) else ""

    fun open(a: Activity, number: String, customer: String, mobile: String, known: Result? = null) {
        val i = Intent(a, CibilActivity::class.java).putExtra(CibilActivity.EXTRA_NUMBER, number)
            .putExtra(CibilActivity.EXTRA_NAME, customer).putExtra(CibilActivity.EXTRA_MOBILE, mobile)
        if (known != null) i.putExtra(CibilActivity.EXTRA_KNOWN, known.json().toString())
        a.startActivity(i)
    }
}

/** A small chip for a loan customer's row: the result, or "CIBIL check" when it has not been done. */
fun Activity.cibilChip(number: String, customer: String, mobile: String, known: Cibil.Result?): View {
    val r = listOfNotNull(known, Cibil.local(this, number)).maxByOrNull { it.at }
    val v = r?.let { Cibil.verdict(it) }
    return text(if (r == null) "CIBIL check ›" else Cibil.line(r) + " ›", 12.5f, v?.color ?: Ui.BLUE, bold = true) {
        background = rounded(v?.bg ?: 0xFFE8F0FB.toInt(), dpf(14f))
        setPadding(dp(12), dp(8), dp(12), dp(8))
        maxLines = 1
        setOnClickListener { Cibil.open(this@cibilChip, number, customer, mobile, r) }
    }
}

class CibilActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_NUMBER = "number"; const val EXTRA_NAME = "name"; const val EXTRA_MOBILE = "mobile"; const val EXTRA_KNOWN = "known"
    }

    private lateinit var resultBox: LinearLayout
    private lateinit var score: EditText
    private lateinit var none: CheckBox
    private lateinit var bad: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val number = intent.getStringExtra(EXTRA_NUMBER) ?: run { finish(); return }
        val name = intent.getStringExtra(EXTRA_NAME) ?: ""
        val mobile = intent.getStringExtra(EXTRA_MOBILE) ?: ""
        val known = listOfNotNull(
            intent.getStringExtra(EXTRA_KNOWN)?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { Cibil.Result(it.optInt("score"), it.optBoolean("noHistory"), it.optBoolean("bad"), it.optLong("at")) },
            Cibil.local(this, number)).maxByOrNull { it.at }

        val body = leadScreen("CIBIL check", name.ifBlank { number })
        resultBox = vertical { }
        body.addView(resultBox)
        known?.let { show(it) }

        body.addView(text(tr("Customer अपने phone पर अपनी free CIBIL report खोलें", "The customer opens their own free CIBIL report"), 16f, Ui.TEXT, bold = true), lp().margins(this, t = 4))
        body.addView(text("It is free once a year on the official CIBIL site. The customer needs their PAN, mobile (for the OTP) and an email. Checking their own score does not lower it.", 13f, Ui.MUTED), lp().margins(this, t = 4, b = 12))
        if (mobile.filter { it.isDigit() }.length >= 10) body.addView(pillButton(tr("Customer को WhatsApp पर link भेजें", "Send the link to the customer on WhatsApp"), Ui.BRAND, heightDp = 52) {
            Talk.whatsapp(this, mobile, "Namaste ${name.ifBlank { "ji" }}, solar loan से पहले अपना CIBIL score free में यहाँ देखें: ${Cibil.FREE_PAGE}\nPAN और mobile OTP से login होगा. Score देखकर हमें बता दें. - AVIP Solar")
        }, lp().margins(this, b = 8))
        body.addView(pillButton(tr("Free CIBIL page खोलें", "Open the free CIBIL page"), Ui.BRAND_LIGHT, Ui.BRAND, heightDp = 52) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Cibil.FREE_PAGE))) } catch (_: Exception) { Toast.makeText(this, L("No browser found"), Toast.LENGTH_SHORT).show() }
        })

        body.addView(text(tr("Customer ने जो score दिखाया", "The score the customer shows you"), 16f, Ui.TEXT, bold = true), lp().margins(this, t = 22))
        score = input("300 to 900", InputType.TYPE_CLASS_NUMBER, known?.takeIf { !it.noHistory }?.score?.toString() ?: "", maxLen = 3)
        body.addView(score, lp().margins(this, t = 8))
        none = CheckBox(this).apply { text = L("No credit history (report shows NA or NH, no score)"); textSize = 14f; setTextColor(Ui.TEXT); isChecked = known?.noHistory == true; minHeight = dp(48) }
        none.setOnCheckedChangeListener { _, on -> score.isEnabled = !on; if (on) score.setText("") }
        score.isEnabled = !none.isChecked
        body.addView(none, lp().margins(this, t = 6))
        bad = CheckBox(this).apply { text = L("The report shows a default, write-off or settled account"); textSize = 14f; setTextColor(Ui.TEXT); isChecked = known?.bad == true; minHeight = dp(48) }
        body.addView(bad)
        body.addView(text("Enter only what the customer shows you. Do not ask for or keep their CIBIL password or the report.", 12.5f, Ui.MUTED), lp().margins(this, t = 6, b = 14))
        body.addView(pillButton(tr("Result save करें", "Save the result"), Ui.SUN, Ui.TEXT, heightDp = 54) {
            val n = score.text.toString().trim().toIntOrNull() ?: 0
            if (!none.isChecked && n !in 300..900) { Toast.makeText(this, L("Enter a score between 300 and 900"), Toast.LENGTH_LONG).show(); return@pillButton }
            val r = Cibil.Result(if (none.isChecked) 0 else n, none.isChecked, bad.isChecked, System.currentTimeMillis())
            Cibil.save(this, number, name, r)
            show(r)
            Toast.makeText(this, L("Saved"), Toast.LENGTH_SHORT).show()
            (resultBox.parent.parent as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
        })
    }

    private fun show(r: Cibil.Result) {
        val v = Cibil.verdict(r)
        resultBox.removeAllViews()
        resultBox.addView(vertical(14) {
            background = rounded(v.bg, dpf(16f), v.color, dp(1))
            addView(text(v.label, 20f, v.color, bold = true))
            addView(text("CIBIL ${r.scoreText}" + (if (r.bad) " · default / write-off" else "") + " · " + SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH).format(Date(r.at)), 13.5f, Ui.TEXT, bold = true), lp().margins(context, t = 2))
            addView(text(v.advice, 13.5f, Ui.TEXT), lp().margins(context, t = 6))
        }, lp().margins(this, b = 16))
    }
}
