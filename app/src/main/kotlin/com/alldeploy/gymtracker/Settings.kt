package com.alldeploy.gymtracker

import android.content.Context
import com.alldeploy.gymtracker.core.Period
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A restore that has begun.
 *
 * @property url the address it restores from.
 * @property headBefore the last commit before it, null when there was none.
 * @property mark the id the new repository carries, see [com.alldeploy.gymtracker.git.GitStore.wasReplaced].
 *   Null in a note of release 1.4.0 or older.
 */
data class RestoreNote(val url: String, val headBefore: String?, val mark: String?)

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

    /** The version code of the app that last started, 0 before this was written down. */
    var startedVersion: Int
        get() = prefs.getInt("startedVersion", 0)
        set(value) = prefs.edit().putInt("startedVersion", value).apply()

    private val _historySeen = MutableStateFlow(prefs.getBoolean("historySeen", false))

    /** Whether the history of an exercise was ever opened from the list. */
    val historySeen: StateFlow<Boolean> = _historySeen

    fun setHistorySeen() {
        if (_historySeen.value) return
        prefs.edit().putBoolean("historySeen", true).apply()
        _historySeen.value = true
    }

    /** True while there are local commits that have not reached the remote. */
    var pending: Boolean
        get() = prefs.getBoolean("pending", false)
        set(value) = prefs.edit().putBoolean("pending", value).apply()

    /**
     * The newest commit known to be on the remote. Null when that is not known: nothing was sent
     * yet, or an earlier release sent it without writing this down.
     */
    var lastPushedId: String?
        get() = prefs.getString("lastPushedId", null)
        set(value) = prefs.edit().putString("lastPushedId", value).apply()

    /**
     * Set while a restore replaces the repository. It is on the disk before the setter returns, so it
     * is still there when the app is killed before the new address is stored. Throws when that fails.
     */
    var restoreNote: RestoreNote?
        get() = prefs.getString("restoreNote", null)?.split('\n')?.let { parts ->
            RestoreNote(parts[0], parts.getOrNull(1)?.ifEmpty { null }, parts.getOrNull(2))
        }
        set(value) {
            val text = value?.let { listOfNotNull(it.url, it.headBefore.orEmpty(), it.mark).joinToString("\n") }
            val saved = prefs.edit().putString("restoreNote", text).commit()
            if (value != null && !saved) throw java.io.IOException("The settings could not be saved. Nothing was replaced.")
        }

    /** The pinned host key fingerprint for `host:port`, or null if that host was never trusted. */
    fun pinnedFingerprint(host: String, port: Int): String? = prefs.getString("pin:$host:$port", null)

    fun pin(host: String, port: Int, fingerprint: String) =
        prefs.edit().putString("pin:$host:$port", fingerprint).apply()

    companion object {
        const val DEFAULT_VISIT_GAP_HOURS = 5
    }
}
