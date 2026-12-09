package com.avip.quotationmaker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CallLog as PhoneCalls
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Call tracking for the leads. The app reads the phone's call history and sends the office only the calls
 * with the numbers of the leads this phone knows (time, direction, duration). Personal calls never leave the phone.
 * Staff and franchisees are told in writing and the app tells them once; the report is for the founders only.
 * Founders are not tracked. The office setting "call_tracking=off" stops it for everyone.
 */
object CallTracker {
    private const val PREFS = "calls"
    private const val FIRST_LOOK_MS = 2 * 86_400_000L   // on the first run: the last two days
    private const val OVERLAP_MS = 2 * 3_600_000L       // read a little back each time (the office keeps each call once)
    private const val EVERY_MS = 120_000L               // not more often than this, unless asked

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** This person's calls with leads are tracked: the company's staff and the franchisees, not the founders. */
    fun required(c: Context): Boolean {
        if (Catalog.settings["call_tracking"].equals("off", true)) return false
        if (Officer.founderOnly(c) || Officer.founder(c)) return false
        return Officer.isComplete(c)
    }

    fun granted(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** True while this person must not use the app: tracked, without the call history permission. */
    fun blocked(c: Context) = required(c) && !granted(c)

    fun noticeSeen(c: Context) = p(c).getBoolean("notice", false)
    fun setNoticeSeen(c: Context) = p(c).edit().putBoolean("notice", true).apply()

    private fun ten(s: String) = s.filter { it.isDigit() }.takeLast(10)

    private fun dir(type: Int): String? = when (type) {
        PhoneCalls.Calls.OUTGOING_TYPE -> "out"
        PhoneCalls.Calls.INCOMING_TYPE -> "in"
        PhoneCalls.Calls.MISSED_TYPE -> "missed"
        PhoneCalls.Calls.REJECTED_TYPE -> "rejected"
        else -> null
    }

    data class Call(val mobile: String, val dir: String, val at: Long, val dur: Long)

    /** Calls in the phone's history since that time, with a number that ends in one of these 10-digit numbers. */
    private fun read(c: Context, since: Long, wanted: Set<String>): Pair<List<Call>, Long> {
        val out = mutableListOf<Call>()
        var newest = since
        if (wanted.isEmpty()) return out to newest
        try {
            c.contentResolver.query(
                PhoneCalls.Calls.CONTENT_URI,
                arrayOf(PhoneCalls.Calls.NUMBER, PhoneCalls.Calls.TYPE, PhoneCalls.Calls.DATE, PhoneCalls.Calls.DURATION),
                "${PhoneCalls.Calls.DATE} > ?", arrayOf(since.toString()), "${PhoneCalls.Calls.DATE} ASC",
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val at = cur.getLong(2)
                    if (at > newest) newest = at
                    val num = ten(cur.getString(0) ?: "")
                    if (num.length != 10 || num !in wanted) continue
                    val d = dir(cur.getInt(1)) ?: continue
                    out.add(Call(num, d, at, cur.getLong(3)))
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        return out to newest
    }

    /**
     * Finds the new calls with lead numbers and queues them for the office (sent when there is internet).
     * Cheap; called when a screen opens, after a call from a lead, and by the 20-minute tick.
     */
    fun scan(c: Context, force: Boolean = false) {
        if (!required(c) || !granted(c)) return
        val pr = p(c)
        val now = System.currentTimeMillis()
        if (!force && now - pr.getLong("scannedAt", 0) < EVERY_MS) return
        pr.edit().putLong("scannedAt", now).apply()
        val leads = LeadStore.all(c).filter { ten(it.mobile).length == 10 }
        val byMobile = HashMap<String, Lead>()
        for (l in leads) { val m = ten(l.mobile); if (byMobile[m] == null || ten(l.execMobile) == ten(Officer.mobile(c))) byMobile[m] = l }
        val last = pr.getLong("upTo", 0)
        val since = if (last > 0) last - OVERLAP_MS else now - FIRST_LOOK_MS
        val (calls, newest) = read(c, since, byMobile.keys)
        val sent = try { JSONArray(pr.getString("sent", "[]")) } catch (_: Exception) { JSONArray() }
        val seen = HashSet<String>().apply { for (i in 0 until sent.length()) add(sent.optString(i)) }
        val fresh = calls.filter { "${it.mobile}|${it.at}" !in seen }
        fresh.chunked(200).forEach { part ->
            val arr = JSONArray()
            part.forEach { k -> arr.put(JSONObject().put("leadId", byMobile[k.mobile]?.id ?: "").put("mobile", k.mobile).put("dir", k.dir).put("at", k.at).put("dur", k.dur)) }
            Remote.queue(c, JSONObject().put("kind", "callLog").put("calls", arr))
        }
        // remember what was sent in the overlap window, so the same call is not queued again
        val keep = JSONArray()
        (fresh.map { "${it.mobile}|${it.at}" } + (0 until sent.length()).map { sent.optString(it) })
            .filter { (it.substringAfter('|').toLongOrNull() ?: 0) > newest - OVERLAP_MS - 60_000 }
            .distinct().take(400).forEach { keep.put(it) }
        pr.edit().putLong("upTo", maxOf(last, newest)).putString("sent", keep.toString()).apply()
    }

    /** The latest call with this number since that time (for the "result of the call" box), or null. */
    fun latest(c: Context, mobile: String, since: Long): Call? {
        if (!granted(c)) return null
        val m = ten(mobile)
        if (m.length != 10) return null
        return read(c, since - 60_000, setOf(m)).first.lastOrNull()
    }

    fun duration(sec: Long): String = when {
        sec <= 0 -> "0 s"
        sec < 60 -> "$sec s"
        sec < 3600 -> "${sec / 60} min ${sec % 60} s"
        else -> "${sec / 3600} h ${(sec % 3600) / 60} min"
    }
}

/** What staff and franchisees are told about call tracking (also in the office's written notice). */
const val CALL_NOTICE = "This app reads your phone's call history to record your calls with the customers of your leads: the time, outgoing or incoming, and how long you spoke. Only calls with your leads' numbers are sent to the office; your personal calls are never sent. Only the founders can see the call report, as informed by the office in writing."
