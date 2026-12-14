package com.don.omniremotetv

import android.content.Context
import android.util.Log

class TelemetryLogger(context: Context) {
    private val prefs = context.getSharedPreferences("omni_telemetry_prefs", Context.MODE_PRIVATE)

    fun logEvent(eventName: String, params: Map<String, String> = emptyMap()) {
        Log.i("OmniTelemetry", "event=$eventName params=$params")
        val countKey = "count_$eventName"
        val prev = prefs.getInt(countKey, 0)
        prefs.edit().putInt(countKey, prev + 1).apply()

        params["platform"]?.let { platform ->
            val platKey = "count_${eventName}_$platform"
            prefs.edit().putInt(platKey, prefs.getInt(platKey, 0) + 1).apply()
        }
    }

    fun getDiagnosticsSummary(): String {
        val success = prefs.getInt("count_tv_connect_success", 0)
        val fail = prefs.getInt("count_tv_connect_fail", 0)
        val paywall = prefs.getInt("count_paywall_open", 0)
        return "Connects: $success | Fails: $fail | Paywall Views: $paywall"
    }
}
