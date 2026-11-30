package com.avip.quotationmaker

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity

/** Every system and price, for answering quick phone questions; "Quote" on a system makes a quotation PDF without a site visit. */
class PriceListActivity : AppCompatActivity() {

    private var type = SystemType.ONGRID
    private var kw = ""
    private var custom = false // the Custom tab: design a system and quote it
    private var customType = SystemType.ONGRID
    private val customFields = mutableMapOf<String, String>()
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val root = vertical { setBackgroundColor(Ui.BG) }
        val tab = navTab()
        root.addView(topBar("Price List", "Prices include GST", showBack = tab == null))
        body = vertical { setPadding(dp(16), dp(14), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
        if (tab != null) root.addView(bottomNav(tab))
        setContentView(root)
    }

    override fun onResume() { super.onResume(); fill() }

    private fun fill() {
        body.removeAllViews()
        // quotations already made from this list
        val quotes = VisitStore.mine(this).count { it.quick }
        if (quotes > 0) body.addView(horizontal {
            background = rounded(android.graphics.Color.WHITE, dpf(14f), Ui.LINE, dp(1))
            setPadding(dp(14), dp(11), dp(14), dp(11))
            foreground = context.ripple()
            addView(text("My quotations · $quotes", 14.5f, Ui.TEXT, bold = true), lp(0, WRAP, 1f))
            addView(text("See all ›", 13.5f, Ui.BRAND, bold = true))
            setOnClickListener { startActivity(Intent(context, HistoryActivity::class.java).putExtra(HistoryActivity.EXTRA_QUOTES, true)) }
        }, lp().margins(this, b = 12))
        val canQuote = true // every Sales App Role can quote from the price list, the backend team included
        body.addView(typeSwitch(type, customOn = custom, onCustom = if (canQuote) ({ custom = true; fill() }) else null) { type = it; custom = false; kw = ""; fill() })
        if (custom) { customSection(); return }
        val list = Catalog.of(type)
        val sizes = list.map { it.kw }.distinct().sorted().map { Fmt.num(it) + " kW" }
        body.addView(chips(sizes, kw) { kw = it; fill() }, lp().margins(this, t = 12, b = 4))
        list.filter { kw.isBlank() || Fmt.num(it.kw) + " kW" == kw }.forEach { p ->
            val quote: (() -> Unit)? = if (canQuote) ({
                startActivity(Intent(this, QuoteActivity::class.java).putExtra(QuoteActivity.EXTRA_PACKAGE, p.toJson().toString()))
            }) else null
            body.addView(packageCard(p, selected = false, recommended = false, onQuote = quote) {}, lp().margins(this, t = 12))
        }
    }

    /** Custom tab: a system that is not in the price sheet, typed in here and quoted like the others. */
    private fun customSection() {
        body.addView(text("System type", 13f, Ui.MUTED, bold = true), lp().margins(this, t = 16))
        body.addView(chips(SystemType.entries.map { it.label }, customType.label) { l ->
            customType = SystemType.entries.first { it.label == l }
            fill()
        }, lp().margins(this, t = 6))
        val f = customFields
        if (f.isEmpty()) {
            f["Panel Warranty"] = "30 Years"; f["Inverter Warranty"] = "10 Years"
            f["Structure"] = "APL Apollo / Magnelis"; f["DC Wire"] = "4 mm"; f["AC Wire"] = "4 mm"
            f["Earthing Rod"] = "1 meter * 3 pc"
        }
        if (customType == SystemType.HYBRID && f["Battery Warranty"].isNullOrBlank()) f["Battery Warranty"] = "10 Years"
        val summary = text("", 14f, android.graphics.Color.WHITE, bold = true)
        fun rebuild() {
            val pkg = SystemPackage.custom(customType, f)
            summary.text = if (pkg.totalWp > 0) "${Fmt.one(pkg.kwp)} kWp ${customType.label} · ${pkg.totalPanels} panels" +
                (if (pkg.price > 0) " · ${Fmt.inr(pkg.price)}" else "") else L("Fill in the panels to see the size")
        }
        body.addView(vertical {
            background = rounded(android.graphics.Color.WHITE, dpf(18f), Ui.BRAND, dp(3))
            elevation = dpf(6f)
            addView(horizontal {
                background = gradient(dpf(16f), Ui.tierColor("custom"), Ui.TEXT)
                setPadding(dp(16), dp(12), dp(12), dp(12))
                addView(vertical {
                    addView(text("CUSTOM ${customType.label.uppercase()} SYSTEM", 11f, 0xDDFFFFFF.toInt(), bold = true) { letterSpacing = 0.1f })
                    addView(summary)
                }, lp(0, WRAP, 1f))
                addView(text("Clear", 13f, android.graphics.Color.WHITE, bold = true) {
                    setPadding(dp(10), dp(6), dp(4), dp(6))
                    setOnClickListener { customFields.clear(); fill() }
                })
            }, lp().margins(context, l = 2, t = 2, r = 2))
            val form = vertical { setPadding(dp(14), dp(4), dp(14), dp(16)) }
            fun one(parent: LinearLayout, label: String, key: String, hint: String, number: Boolean = false) =
                field(parent, label, f[key] ?: "", hint,
                    if (number) android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                    else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS) {
                    f[key] = it; rebuild()
                }
            fun pair(l1: String, k1: String, h1: String, l2: String, k2: String, h2: String, number: Boolean) {
                form.addView(horizontal {
                    val a = vertical { }; val b = vertical { }
                    one(a, l1, k1, h1, number); one(b, l2, k2, h2, number)
                    addView(a, lp(0, WRAP, 1f).margins(context, r = 10)); addView(b, lp(0, WRAP, 1f))
                })
            }
            pair("Panel brand", "Panel Brand", "e.g. Waaree", "Panel warranty", "Panel Warranty", "30 Years", false)
            pair("DCR panel watt (Wp)", "DCR Panel Wattage", "e.g. 545", "No. of DCR panels", "No. of Panels (DCR)", "e.g. 6", true)
            pair("Non-DCR panel watt", "Non-DCR Panel Wattage", "optional", "No. of Non-DCR", "No. of Panels (Non-DCR)", "0", true)
            pair("Inverter", "Inverter Brand and Specification", "e.g. Deye 5kw", "Inverter warranty", "Inverter Warranty", "10 Years", false)
            if (customType == SystemType.HYBRID) pair("Battery", "Lithium Battery", "e.g. Deye 100 AH, 51.2 V", "Battery warranty", "Battery Warranty", "10 Years", false)
            one(form, "Structure", "Structure", "e.g. APL Apollo / Magnelis")
            pair("DC wire", "DC Wire", "4 mm", "AC wire", "AC Wire", "4 mm", false)
            one(form, "Earthing", "Earthing Rod", "1 meter * 3 pc")
            one(form, "Price incl. GST (₹) *", "Price (GST Included)", "Final selling price", number = true)
            form.addView(pillButton("Quote", Ui.SUN, Ui.TEXT, heightDp = 50, iconRes = R.drawable.ic_plus) { quoteCustom() }, lp().margins(context, t = 16))
            addView(form)
        }, lp().margins(this, t = 16))
        rebuild()
    }

    private fun quoteCustom() {
        val pkg = SystemPackage.custom(customType, customFields)
        val say = { m: String -> android.widget.Toast.makeText(this, L(m), android.widget.Toast.LENGTH_SHORT).show() }
        when {
            pkg.totalWp <= 0 -> return say("Enter the panel watt and the number of panels")
            (customFields["Panel Brand"] ?: "").isBlank() -> return say("Enter the panel brand")
            (customFields["Inverter Brand and Specification"] ?: "").isBlank() -> return say("Enter the inverter")
            customType == SystemType.HYBRID && (customFields["Lithium Battery"] ?: "").isBlank() -> return say("Enter the battery")
            pkg.price <= 0 -> return say("Enter the price")
        }
        startActivity(Intent(this, QuoteActivity::class.java).putExtra(QuoteActivity.EXTRA_PACKAGE, pkg.toJson().toString()))
    }
}
