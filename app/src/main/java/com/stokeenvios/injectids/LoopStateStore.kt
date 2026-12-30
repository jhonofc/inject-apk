package com.stokeenvios.injectids

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LoopStateStore(context: Context) {
    private val prefs = context.getSharedPreferences("stokeenvios_inject_ids_store", Context.MODE_PRIVATE)

    var loggedInUserId: String
        get() = prefs.getString("logged_in_user_id", "") ?: ""
        set(value) = prefs.edit().putString("logged_in_user_id", value.trim()).apply()

    var userPhone: String
        get() = prefs.getString("user_phone", "") ?: ""
        set(value) = prefs.edit().putString("user_phone", value.trim()).apply()

    var loginUrl: String
        get() {
            val saved = prefs.getString("login_url", AuthApiClient.DEFAULT_LOGIN_URL)?.trim()
            return if (saved.isNullOrEmpty()) AuthApiClient.DEFAULT_LOGIN_URL else saved
        }
        set(value) = prefs.edit().putString("login_url", value.trim()).apply()

    var isRunning: Boolean
        get() = prefs.getBoolean("is_running", false)
        set(value) = prefs.edit().putBoolean("is_running", value).apply()

    var currentIndex: Int
        get() = prefs.getInt("current_index", 0)
        set(value) = prefs.edit().putInt("current_index", value).apply()

    var lastInsertedId: String
        get() = prefs.getString("last_inserted_id", "") ?: ""
        set(value) = prefs.edit().putString("last_inserted_id", value).apply()

    var selectedDriver: String
        get() = prefs.getString("selected_driver", "") ?: ""
        set(value) = prefs.edit().putString("selected_driver", value).apply()

    var apiUrl: String
        get() {
            val saved = prefs.getString("api_url", DriverApiClient.DEFAULT_DISTRIBUTION_BASE_URL)?.trim()
            if (saved.isNullOrEmpty()) return DriverApiClient.DEFAULT_DISTRIBUTION_BASE_URL
            return if (saved.startsWith("http://", ignoreCase = true)) {
                "https://" + saved.removePrefix("http://")
            } else {
                saved
            }
        }
        set(value) = prefs.edit().putString("api_url", value.trim()).apply()

    fun logout() {
        prefs.edit()
            .putBoolean("is_running", false)
            .putString("logged_in_user_id", "")
            .putInt("current_index", 0)
            .putString("queue_json", "[]")
            .apply()
    }

    fun setQueue(ids: List<String>) {
        val array = JSONArray(ids)
        prefs.edit()
            .putString("queue_json", array.toString())
            .putInt("current_index", 0)
            .putString("last_inserted_id", "")
            .putString("failed_json", JSONArray().toString())
            .apply()
    }

    fun getQueue(): List<String> {
        val raw = prefs.getString("queue_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        return List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }
    }

    fun addFailed(code: String, reason: String) {
        val raw = prefs.getString("failed_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        arr.put("$code ($reason)")
        prefs.edit().putString("failed_json", arr.toString()).apply()
    }

    private fun todayKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    fun ensureDailyLogReset() {
        val today = todayKey()
        val lastDay = prefs.getString("log_day_key", "") ?: ""
        if (lastDay != today) {
            prefs.edit()
                .putString("log_day_key", today)
                .remove("exec_log")
                .apply()
        }
    }

    fun appendLog(message: String) {
        ensureDailyLogReset()
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val current = prefs.getString("exec_log", "") ?: ""
        val updated = "[$stamp] $message\n$current".take(12_000)
        prefs.edit()
            .putString("log_day_key", todayKey())
            .putString("exec_log", updated)
            .apply()
    }

    fun getLog(): String {
        ensureDailyLogReset()
        return prefs.getString("exec_log", "") ?: ""
    }

    fun clearLog() {
        prefs.edit()
            .putString("log_day_key", todayKey())
            .remove("exec_log")
            .apply()
    }
}
