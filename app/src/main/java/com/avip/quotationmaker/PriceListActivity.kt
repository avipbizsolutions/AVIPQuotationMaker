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
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.load(this)
        val root = vertical { setBackgroundColor(Ui.BG) }
        root.addView(topBar("Price List", "Prices include GST"))
        body = vertical { setPadding(dp(16), dp(14), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(body) }, lp(MATCH, 0, 1f))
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
        body.addView(typeSwitch(type) { type = it; kw = ""; fill() })
        val list = Catalog.of(type)
        val sizes = list.map { it.kw }.distinct().sorted().map { Fmt.num(it) + " kW" }
        body.addView(chips(sizes, kw) { kw = it; fill() }, lp().margins(this, t = 12, b = 4))
        list.filter { kw.isBlank() || Fmt.num(it.kw) + " kW" == kw }.forEach { p ->
            body.addView(packageCard(p, selected = false, recommended = false, onQuote = {
                startActivity(Intent(this, QuoteActivity::class.java).putExtra(QuoteActivity.EXTRA_PACKAGE, p.toJson().toString()))
            }) {}, lp().margins(this, t = 12))
        }
    }
}
