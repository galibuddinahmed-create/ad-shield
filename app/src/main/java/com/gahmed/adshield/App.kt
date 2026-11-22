package com.gahmed.adshield

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.gahmed.adshield.core.Resolver
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

const val TAG = "AdShield"

enum class State { OFF, STARTING, BLOCKING, PRIVATE_DNS, OTHER_VPN, WAITING, PAUSED, NEEDS_PERMISSION }

class App : Application() {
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

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        stats = Stats(this)
        upstream = Upstream(store)
        filters = Filters(this, store) { if (::resolver.isInitialized) resolver.clear() }
        resolver = Resolver(
            policy = { filters.policy() },
            forward = upstream::forward,
            record = { name, blocked ->
                stats.record(name, blocked)
                filters.updateIfDue()
            },
            clock = { SystemClock.elapsedRealtime() },
        )
        if (store.enabled) state = State.STARTING
        filters.start()
    }

    fun publish(next: State, resumesAt: Long = 0L) {
        this.resumesAt = resumesAt
        if (next != state) Log.i(TAG, "state $next")
        state = next
    }
}

val Context.app: App get() = applicationContext as App
