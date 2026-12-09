package com.gahmed.adshield

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import com.gahmed.adshield.core.Resolver
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

const val TAG = "AdShield"

enum class State { OFF, STARTING, BLOCKING, PRIVATE_DNS, OTHER_VPN, WAITING, PAUSED, NEEDS_PERMISSION }

class App : Application() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    lateinit var store: Store
        private set
    lateinit var stats: Stats
        private set
    lateinit var filters: Filters
        private set
    lateinit var upstream: Upstream
        private set
    lateinit var resolver: Resolver
        private set

    /** Lookups wait on the network, so there are many threads. They go away when idle. */
    val lookups = ThreadPoolExecutor(
        32, 32, 30, TimeUnit.SECONDS, LinkedBlockingQueue(512), ThreadPoolExecutor.DiscardOldestPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    @Volatile
    var state = State.OFF
        private set

    @Volatile
    var resumesAt = 0L
        private set

    @Volatile
    var vpnError: String? = null

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        stats = Stats(this)
        upstream = Upstream(store)
        filters = Filters(this, store) {
            if (::resolver.isInitialized) resolver.clear()
            notifyListeners()
        }
        resolver = Resolver(
            policy = { filters.policy() },
            forward = upstream::forward,
            record = { name, blocked, reason ->
                stats.record(name, blocked, reason)
                filters.updateIfDue()
            },
            clock = { SystemClock.elapsedRealtime() },
        )
        if (store.enabled) state = State.STARTING
        filters.start()
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyListeners() {
        mainHandler.post {
            for (listener in listeners) listener()
        }
    }

    fun publish(next: State, resumesAt: Long = 0L) {
        this.resumesAt = resumesAt
        val changed = next != state
        if (changed) Log.i(TAG, "state $next")
        state = next
        notifyListeners()
        if (changed) {
            runCatching {
                TileService.requestListeningState(this, ComponentName(this, ShieldTileService::class.java))
            }
        }
    }
}

val Context.app: App get() = applicationContext as App
