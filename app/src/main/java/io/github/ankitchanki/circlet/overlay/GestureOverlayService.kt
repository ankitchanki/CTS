package io.github.ankitchanki.circlet.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import io.github.ankitchanki.circlet.R
import io.github.ankitchanki.circlet.config.AppConfig
import io.github.ankitchanki.circlet.gesture.CornerGestureController
import io.github.ankitchanki.circlet.shizuku.AssistGestureBlocker
import io.github.ankitchanki.circlet.ui.activity.MainActivity
import io.github.ankitchanki.circlet.ui.activity.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the bottom-corner gesture zones on screen. A completed swipe plays
 * the invocation animation, then opens native Circle to Search exactly like tapping the app icon.
 */
class GestureOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences by lazy { getSharedPreferences(AppConfig.CONFIG_NAME, MODE_PRIVATE) }
    private var exclusionsJob: Job? = null
    private var testUntil = 0L
    private var testTimeout: Job? = null
    private var testGesture = false
    private lateinit var controller: CornerGestureController

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
        controller = CornerGestureController(
            context = this,
            scope = scope,
            lowMemoryMode = {
                testGesture = isTesting()
                testGesture || preferences.getBoolean(AppConfig.KEY_LOW_MEMORY_GESTURE, AppConfig.DEFAULT_LOW_MEMORY_GESTURE)
            },
            onInvoked = ::onInvoked,
        )
        // Keep the system assistant corner swipe (Gemini) from taking our gesture.
        scope.launch { AssistGestureBlocker.sync(this@GestureOverlayService) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!cornersEnabled(this) || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TEST_SWIPE) {
            testUntil = SystemClock.elapsedRealtime() + TEST_WINDOW_MS
            Toast.makeText(this, R.string.swipe_test_start, Toast.LENGTH_LONG).show()
            testTimeout?.cancel()
            testTimeout = scope.launch {
                delay(TEST_WINDOW_MS)
                Toast.makeText(this@GestureOverlayService, R.string.swipe_test_timeout, Toast.LENGTH_LONG).show()
            }
        }
        refreshCorners(intent?.action == ACTION_SHOW_HINT || intent?.action == ACTION_TEST_SWIPE)
        return START_STICKY
    }

    private fun isTesting() = testUntil > SystemClock.elapsedRealtime()

    private fun refreshCorners(showHint: Boolean) {
        exclusionsJob?.cancel()
        val corners = AppConfig.activeCorners(preferences.getInt(AppConfig.KEY_ACTIVE_CORNERS, 0))
        val excludedApps = preferences.getStringSet(AppConfig.KEY_EXCLUDED_APPS, emptySet()).orEmpty()
        if (excludedApps.isEmpty() || !ForegroundApp.hasAccess(this)) {
            controller.attach(corners)
            if (showHint) controller.showHint()
            return
        }

        exclusionsJob = scope.launch {
            val foreground = ForegroundApp(this@GestureOverlayService)
            var firstCheck = true
            var wasExcluded = false
            while (true) {
                val activePackage = withContext(Dispatchers.IO) {
                    if (!ForegroundApp.hasAccess(this@GestureOverlayService)) null
                    else runCatching { foreground.poll() }.getOrNull()
                }
                val excluded = activePackage in excludedApps
                if (firstCheck || excluded != wasExcluded) {
                    if (excluded) controller.detach() else controller.attach(corners)
                }
                if (firstCheck && showHint && !excluded) controller.showHint()
                firstCheck = false
                wasExcluded = excluded
                delay(FOREGROUND_CHECK_MS)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller.relayout()
    }

    override fun onDestroy() {
        scope.cancel()
        controller.detach()
        super.onDestroy()
    }

    private fun onInvoked(frame: Bitmap?, release: () -> Unit) {
        // The frozen frame only served the animation.
        release()
        frame?.recycle()
        if (testGesture || isTesting()) {
            testGesture = false
            testUntil = 0L
            testTimeout?.cancel()
            Toast.makeText(this, R.string.swipe_test_success, Toast.LENGTH_LONG).show()
            return
        }
        scope.launch {
            // Let the compositor drop our layer so Google's own screenshot doesn't include it.
            delay(SYSTEM_TRIGGER_DELAY_MS)
            if (!cornersEnabled(this@GestureOverlayService)) return@launch
            // Trigger from an activity, exactly like the app icon: Google treats an invocation
            // coming from a background service differently (it opened Lens instead).
            runCatching { startActivity(MainActivity.gestureIntent(this@GestureOverlayService)) }
                .onFailure { e ->
                    Log.e(TAG, "starting trigger activity failed", e)
                    Toast.makeText(this@GestureOverlayService, R.string.trigger_failed, Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.gesture_notification_channel), NotificationManager.IMPORTANCE_MIN)
        )
        val openSettings = PendingIntent.getActivity(
            this, 0, Intent(this, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.gesture_notification_title))
            .setContentIntent(openSettings)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "Circlet-Service"
        private const val CHANNEL_ID = "corner_gesture"
        private const val NOTIFICATION_ID = 1
        private const val SYSTEM_TRIGGER_DELAY_MS = 120L
        private const val FOREGROUND_CHECK_MS = 1_000L
        private const val TEST_WINDOW_MS = 15_000L
        private const val ACTION_TEST_SWIPE = "io.github.ankitchanki.circlet.action.TEST_SWIPE"
        private const val ACTION_SHOW_HINT = "io.github.ankitchanki.circlet.action.SHOW_HINT"

        /** Flashes the corner zones on screen so the user can see where to swipe. */
        fun showHint(context: Context) = startGuide(context, ACTION_SHOW_HINT)

        fun testSwipe(context: Context) = startGuide(context, ACTION_TEST_SWIPE)

        private fun startGuide(context: Context, action: String) {
            if (!cornersEnabled(context) || !Settings.canDrawOverlays(context)) return
            runCatching {
                context.startForegroundService(Intent(context, GestureOverlayService::class.java).setAction(action))
            }.onFailure {
                Log.e(TAG, "starting corner guide failed", it)
                Toast.makeText(context, R.string.gesture_setup_service_failed, Toast.LENGTH_LONG).show()
            }
        }

        private fun cornersEnabled(context: Context): Boolean {
            val prefs = context.getSharedPreferences(AppConfig.CONFIG_NAME, MODE_PRIVATE)
            return prefs.getBoolean(AppConfig.KEY_CORNER_GESTURE, false) &&
                !prefs.getBoolean(AppConfig.KEY_GESTURES_PAUSED, false)
        }

        /** Starts or stops the service to match the saved setting and the overlay permission. */
        fun sync(context: Context): Boolean {
            val enabled = cornersEnabled(context)
            val intent = Intent(context, GestureOverlayService::class.java)
            if (enabled && Settings.canDrawOverlays(context)) {
                return runCatching { context.startForegroundService(intent) }
                    .onFailure { e -> Log.e(TAG, "starting gesture service failed", e) }
                    .isSuccess
            }
            context.stopService(intent)
            return !enabled
        }
    }
}
