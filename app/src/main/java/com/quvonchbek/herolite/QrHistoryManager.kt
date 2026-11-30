package com.quvonchbek.herolite

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class QrScanItem(
    val url: String,
    val timestamp: Long,
    val dateFormatted: String
)

class QrHistoryManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("teleqr_history", Context.MODE_PRIVATE)

    fun addScan(url: String) {
        val current = getHistory().toMutableList()
        // Deduplicate recent identical URLs if scanned within 1 minute
        if (current.isNotEmpty() && current.first().url == url && System.currentTimeMillis() - current.first().timestamp < 60_000) {
            return
        }
        val dateStr = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date())
        current.add(0, QrScanItem(url, System.currentTimeMillis(), dateStr))
        saveHistory(current.take(30))
    }

    fun getHistory(): List<QrScanItem> {
        val raw = prefs.getString("scans_json", "[]") ?: "[]"
        val list = mutableListOf<QrScanItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    QrScanItem(
                        url = obj.getString("url"),
                        timestamp = obj.getLong("timestamp"),
                        dateFormatted = obj.optString("date", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun saveHistory(list: List<QrScanItem>) {
        val arr = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            obj.put("url", item.url)
            obj.put("timestamp", item.timestamp)
            obj.put("date", item.dateFormatted)
            arr.put(obj)
        }
        prefs.edit().putString("scans_json", arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove("scans_json").apply()
    }
}
