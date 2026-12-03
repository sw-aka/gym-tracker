package com.alldeploy.gymtracker

import android.content.Context
import com.alldeploy.gymtracker.core.Period
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Small persistent settings. Nothing secret is stored here. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _themeMode = MutableStateFlow(prefs.getString("themeMode", "dark") ?: "dark")

    /** "dark" (the default), "light" or "system". */
    val themeMode: StateFlow<String> = _themeMode

    fun setThemeMode(mode: String) {
        prefs.edit().putString("themeMode", mode).apply()
        _themeMode.value = mode
    }

    // Stored under the name this setting had in earlier releases, so its value carries over.
    private val _visitGapHours = MutableStateFlow(prefs.getInt("autoPauseHours", DEFAULT_VISIT_GAP_HOURS).coerceIn(1, 24))

    /** Hours without a log after which a visit has ended, 1 to 24. */
    val visitGapHours: StateFlow<Int> = _visitGapHours

    fun setVisitGapHours(hours: Int) {
        val clamped = hours.coerceIn(1, 24)
        prefs.edit().putInt("autoPauseHours", clamped).apply()
        _visitGapHours.value = clamped
    }

    private val _changePeriod = MutableStateFlow(Period.named(prefs.getString("changePeriod", null), Period.W4))

    /** How far back the Stats page's "Change in ..." looks. */
    val changePeriod: StateFlow<Period> = _changePeriod

    fun setChangePeriod(period: Period) {
        prefs.edit().putString("changePeriod", period.name).apply()
        _changePeriod.value = period
    }

    private val _chartPeriod = MutableStateFlow(Period.named(prefs.getString("chartPeriod", null), Period.M3))

    /** How far back an exercise's chart looks. */
    val chartPeriod: StateFlow<Period> = _chartPeriod

    fun setChartPeriod(period: Period) {
        prefs.edit().putString("chartPeriod", period.name).apply()
        _chartPeriod.value = period
    }

    /** The remote URL as typed, or null when backup is not set up. */
    var remoteUrl: String?
        get() = prefs.getString("remoteUrl", null)
        set(value) = prefs.edit().putString("remoteUrl", value).apply()

    /** True once a first connect has succeeded; the background push only runs then. */
    var connected: Boolean
        get() = prefs.getBoolean("connected", false)
        set(value) = prefs.edit().putBoolean("connected", value).apply()

    /** Epoch millis of the last successful push or connect, 0 if never. */
    var lastSyncAt: Long
        get() = prefs.getLong("lastSyncAt", 0L)
        set(value) = prefs.edit().putLong("lastSyncAt", value).apply()

    var lastError: String?
        get() = prefs.getString("lastError", null)
        set(value) = prefs.edit().putString("lastError", value).apply()

    /** True while there are local commits that have not reached the remote. */
    var pending: Boolean
        get() = prefs.getBoolean("pending", false)
        set(value) = prefs.edit().putBoolean("pending", value).apply()

    /** The pinned host key fingerprint for `host:port`, or null if that host was never trusted. */
    fun pinnedFingerprint(host: String, port: Int): String? = prefs.getString("pin:$host:$port", null)

    fun pin(host: String, port: Int, fingerprint: String) =
        prefs.edit().putString("pin:$host:$port", fingerprint).apply()

    companion object {
        const val DEFAULT_VISIT_GAP_HOURS = 5
    }
}
