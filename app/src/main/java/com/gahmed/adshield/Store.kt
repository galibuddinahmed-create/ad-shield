package com.gahmed.adshield

import android.content.Context
import com.gahmed.adshield.core.RuleList
import java.time.LocalDate

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("shield", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    /** Wall-clock times, so they survive the app being restarted. See Handover. */
    var pausedUntil: Long
        get() = prefs.getLong("paused_until", 0)
        set(value) = prefs.edit().putLong("paused_until", value).apply()

    var holdUntil: Long
        get() = prefs.getLong("hold_until", 0)
        set(value) = prefs.edit().putLong("hold_until", value).apply()

    var sawOtherVpn: Boolean
        get() = prefs.getBoolean("saw_other_vpn", false)
        set(value) = prefs.edit().putBoolean("saw_other_vpn", value).apply()

    var strength: Strength
        get() = Strength.entries.find { it.name == prefs.getString("strength", null) } ?: Strength.STANDARD
        set(value) = prefs.edit().putString("strength", value.name).apply()

    var lookupMode: LookupMode
        get() = LookupMode.entries.find { it.name == prefs.getString("lookup_mode", null) } ?: LookupMode.ENCRYPTED
        set(value) = prefs.edit().putString("lookup_mode", value.name).apply()

    var autostartDone: Boolean
        get() = prefs.getBoolean("autostart_done", false)
        set(value) = prefs.edit().putBoolean("autostart_done", value).apply()

    var blockXiaomi: Boolean
        get() = prefs.getBoolean("block_xiaomi", false)
        set(value) = prefs.edit().putBoolean("block_xiaomi", value).apply()

    var blockThreats: Boolean
        get() = prefs.getBoolean("block_threats", false)
        set(value) = prefs.edit().putBoolean("block_threats", value).apply()

    var useDot: Boolean
        get() = prefs.getBoolean("use_dot", true)
        set(value) = prefs.edit().putBoolean("use_dot", value).apply()

    var mode: Mode
        get() = Mode.entries.find { it.name == prefs.getString("mode", null) } ?: Mode.ADBLOCK
        set(value) = prefs.edit().putString("mode", value.name).apply()

    var vpnLocation: String
        get() = prefs.getString("vpn_location", null) ?: "Amsterdam"
        set(value) = prefs.edit().putString("vpn_location", value).apply()

    var themeMode: ThemeMode
        get() = ThemeMode.entries.find { it.name == prefs.getString("theme_mode", null) } ?: ThemeMode.SYSTEM
        set(value) = prefs.edit().putString("theme_mode", value.name).apply()

    val excludedApps: Set<String> get() = prefs.getStringSet("excluded_apps", null)?.toSet() ?: emptySet()

    fun setExcludedApp(pkg: String, excluded: Boolean) {
        prefs.edit()
            .putStringSet("excluded_apps", if (excluded) excludedApps + pkg else excludedApps - pkg)
            .apply()
    }

    fun activeSources(): List<ListSource> = buildList {
        addAll(strength.sources)
        if (blockXiaomi) add(ListSource.XIAOMI)
        if (blockThreats) add(ListSource.THREAT)
    }

    val allowed: Set<String> get() = prefs.getStringSet("allowed", null)?.toSet() ?: emptySet()
    val blocked: Set<String> get() = prefs.getStringSet("blocked", null)?.toSet() ?: emptySet()

    /** [allow] = null removes the rule. */
    fun setRule(name: String, allow: Boolean?) {
        prefs.edit()
            .putStringSet("allowed", if (allow == true) allowed + name else allowed - name)
            .putStringSet("blocked", if (allow == false) blocked + name else blocked - name)
            .apply()
    }

    fun exportRules(): String = (allowed.sorted().map { "+$it" } + blocked.sorted().map { "-$it" }).joinToString("\n")

    fun importRules(text: String): Int {
        val nextAllowed = allowed.toMutableSet()
        val nextBlocked = blocked.toMutableSet()
        var imported = 0
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.length < 2) continue
            val allow = when (line[0]) {
                '+' -> true
                '-' -> false
                else -> continue
            }
            val domain = line.substring(1).trim().lowercase()
                .substringAfter("://").substringBefore('/').substringBefore(':').trimEnd('.')
            if (!RuleList.isDomain(domain)) continue
            if (allow) {
                nextAllowed.add(domain)
                nextBlocked.remove(domain)
            } else {
                nextBlocked.add(domain)
                nextAllowed.remove(domain)
            }
            imported++
        }
        if (imported > 0) {
            prefs.edit()
                .putStringSet("allowed", nextAllowed)
                .putStringSet("blocked", nextBlocked)
                .apply()
        }
        return imported
    }
}

data class Lookup(val name: String, val blocked: Boolean, val at: Long, val times: Int, val reason: String? = null)

/** Counts are saved. Names stay in memory only and are never written to the phone's storage. */
class Stats(context: Context) {
    private val prefs = context.getSharedPreferences("stats", Context.MODE_PRIVATE)

    private var day = prefs.getLong("day", 0)
    private var lookups = prefs.getLong("lookups", 0)
    private var blocked = prefs.getLong("blocked", 0)
    private var total = prefs.getLong("total", 0)
    private var savedAt = 0L

    private val names = object : LinkedHashMap<String, Lookup>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lookup>?) = size > 500
    }

    class Counts(val lookups: Long, val blocked: Long, val total: Long)

    @Synchronized
    fun record(name: String, wasBlocked: Boolean, reason: String? = null) {
        rollOver()
        lookups++
        if (wasBlocked) {
            blocked++
            total++
        }
        val now = System.currentTimeMillis()
        names[name] = Lookup(name, wasBlocked, now, (names[name]?.times ?: 0) + 1, reason)
        if (now - savedAt > 30_000) save()
    }

    @Synchronized
    fun counts(): Counts {
        rollOver()
        return Counts(lookups, blocked, total)
    }

    @Synchronized
    fun recent(): List<Lookup> = names.values.toList().asReversed()

    @Synchronized
    fun save() {
        savedAt = System.currentTimeMillis()
        prefs.edit()
            .putLong("day", day)
            .putLong("lookups", lookups)
            .putLong("blocked", blocked)
            .putLong("total", total)
            .apply()
    }

    private fun rollOver() {
        val today = LocalDate.now().toEpochDay()
        if (today == day) return
        day = today
        lookups = 0
        blocked = 0
    }
}
