package io.github.ankitchanki.circlet.overlay

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process

/** Tracks the latest foreground activity while the user has exclusions configured. */
internal class ForegroundApp(context: Context) {
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private var lastQuery = System.currentTimeMillis() - INITIAL_LOOKBACK_MS
    private var currentPackage: String? = null

    @Suppress("DEPRECATION")
    fun poll(): String? {
        val now = System.currentTimeMillis()
        if (now < lastQuery) {
            lastQuery = now - INITIAL_LOOKBACK_MS
            currentPackage = null
        }
        val events = usage.queryEvents(lastQuery, now) ?: return currentPackage
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                currentPackage = event.packageName
            }
        }
        lastQuery = now
        return currentPackage
    }

    companion object {
        private const val INITIAL_LOOKBACK_MS = 60 * 60 * 1000L

        @Suppress("DEPRECATION")
        fun hasAccess(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }
}
