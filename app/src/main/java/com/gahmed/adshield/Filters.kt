package com.gahmed.adshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import com.gahmed.adshield.core.Policy
import com.gahmed.adshield.core.RuleList
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * The blocklists on the phone: built into the APK, then refreshed daily on Wi-Fi (every 3 days on
 * mobile data). A failed or suspicious update keeps the list that is already there.
 */
class Filters(private val context: Context, private val store: Store, private val changed: () -> Unit) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "adshield-lists") }
    private val prefs = context.getSharedPreferences("lists", Context.MODE_PRIVATE)
    private val directory = File(context.filesDir, "lists").apply { mkdirs() }
    private val ready = CountDownLatch(1)

    private val bundledAt: Long by lazy {
        runCatching {
            context.assets.open("lists/built.txt").bufferedReader().readText().trim().toLong() * 1000
        }.getOrDefault(0L)
    }

    @Volatile
    private var lists: Map<ListSource, RuleList> = emptyMap()

    @Volatile
    private var current = Policy(emptyList(), emptySet(), emptySet())

    @Volatile
    var ruleCount = 0
        private set

    @Volatile
    var updating = false
        private set

    @Volatile
    var problem: String? = null
        private set

    @Volatile
    private var checkedAt = 0L

    fun start() = worker.execute {
        try {
            load()
        } finally {
            ready.countDown()
        }
    }

    /** Waits for the lists, so nothing slips through in the second after the app starts. */
    fun policy(): Policy {
        if (ready.count > 0) ready.await(8, TimeUnit.SECONDS)
        return current
    }

    fun strengthChanged() = listsChanged()

    fun listsChanged() = worker.execute { load() }

    fun rulesChanged() = worker.execute { rebuild() }

    fun updatedAt(): Long = store.activeSources().minOf { prefs.getLong("time_${it.id}", 0) }

    /** Cheap enough to call on every lookup. */
    fun updateIfDue() {
        val now = SystemClock.elapsedRealtime()
        if (checkedAt != 0L && now - checkedAt < 3_600_000) return
        checkedAt = now
        worker.execute { update(force = false) }
    }

    fun updateNow() {
        updating = true
        changed()
        worker.execute { update(force = true) }
    }

    private fun load() {
        val next = HashMap<ListSource, RuleList>()
        for (source in store.activeSources()) {
            try {
                next[source] = saved(source) ?: bundled(source)
            } catch (e: Exception) {
                Log.e(TAG, "can't load ${source.id}", e)
                problem = "Couldn't read ${source.title}."
            }
        }
        lists = next
        rebuild()
    }

    private fun saved(source: ListSource): RuleList? {
        val file = file(source)
        // An app update can bring a newer list than the one saved on the phone.
        if (!file.exists() || prefs.getLong("time_${source.id}", 0) < bundledAt) return null
        return runCatching { file.inputStream().buffered().use { RuleList.load(it) } }
            .getOrNull()
            ?.takeIf { it.size >= source.minimum }
            ?.named(source.title)
    }

    private fun bundled(source: ListSource): RuleList {
        val list = context.assets.open(source.asset).use { input ->
            GZIPInputStream(input).bufferedReader().useLines { RuleList.parse(it) }
        }.named(source.title)
        save(source, list, bundledAt)
        return list
    }

    private fun save(source: ListSource, list: RuleList, time: Long) {
        val temporary = File(directory, "${source.id}.tmp")
        temporary.outputStream().buffered().use { list.save(it) }
        if (!temporary.renameTo(file(source))) throw IllegalStateException("can't save ${source.id}")
        prefs.edit().putLong("time_${source.id}", time).apply()
    }

    private fun file(source: ListSource) = File(directory, "${source.id}.rules")

    private fun rebuild() {
        val active = store.activeSources().mapNotNull { lists[it] }
        current = Policy(active, store.allowed, store.blocked)
        ruleCount = active.sumOf { it.size }
        changed()
    }

    private fun update(force: Boolean) {
        val connectivity = context.systemService<ConnectivityManager>()
        val net = NetworkWatch.realNetwork(connectivity)
        if (net == null) {
            checkedAt = 0L
            if (force) problem = "No internet connection."
            updating = false
            changed()
            return
        }
        val metered = connectivity.getNetworkCapabilities(net)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        val wait = if (metered) 3 * DAY else DAY
        val now = System.currentTimeMillis()
        val due = store.activeSources().filter { force || now - prefs.getLong("time_${it.id}", 0) !in 0 until wait }
        if (due.isEmpty()) {
            updating = false
            changed()
            return
        }
        updating = true
        changed()
        try {
            val failed = due.filterNot { refresh(it, net) }
            problem = if (failed.isEmpty()) null else "Couldn't update ${failed.joinToString { it.title }}. The saved copy is still in use."
            rebuild()
        } finally {
            updating = false
            changed()
        }
    }

    private fun refresh(source: ListSource, net: Network): Boolean {
        for ((index, url) in source.urls.withIndex()) {
            var connection: HttpURLConnection? = null
            try {
                val tagKey = "etag_${source.id}_$index"
                connection = net.openConnection(URL(url)) as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                val tag = prefs.getString(tagKey, null)
                val last = prefs.getInt("from_${source.id}", -1)
                if (tag != null && last == index && lists[source] != null) {
                    connection.setRequestProperty("If-None-Match", tag)
                }
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> {
                        prefs.edit().putLong("time_${source.id}", System.currentTimeMillis()).apply()
                        return true
                    }
                    HttpURLConnection.HTTP_OK -> {
                        val list = connection.inputStream.bufferedReader().useLines { RuleList.parse(it) }
                            .named(source.title)
                        if (list.size < source.minimum || SANITY.any { list.blocks(it) }) {
                            Log.w(TAG, "refused a bad ${source.id} from $url")
                            continue
                        }
                        save(source, list, System.currentTimeMillis())
                        prefs.edit()
                            .putInt("from_${source.id}", index)
                            .putString(tagKey, connection.getHeaderField("ETag"))
                            .apply()
                        lists = lists + (source to list)
                        return true
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "update of ${source.id} from mirror $index failed: $e")
            } finally {
                connection?.disconnect()
            }
        }
        return false
    }

    private companion object {
        const val DAY = 86_400_000L

        /** A list that blocks one of these is broken. */
        val SANITY = listOf("www.google.com", "www.youtube.com", "web.whatsapp.com", "i.instagram.com", "github.com")
    }
}
