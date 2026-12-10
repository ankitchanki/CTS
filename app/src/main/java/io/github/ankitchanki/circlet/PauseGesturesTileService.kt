package io.github.ankitchanki.circlet

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.ankitchanki.circlet.config.AppConfig
import io.github.ankitchanki.circlet.overlay.GestureOverlayService
import io.github.ankitchanki.circlet.shizuku.AssistGestureBlocker
import io.github.ankitchanki.circlet.ui.activity.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class PauseGesturesTileService : TileService() {
    private val preferences by lazy { getSharedPreferences(AppConfig.CONFIG_NAME, MODE_PRIVATE) }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!preferences.getBoolean(AppConfig.KEY_CORNER_GESTURE, false)) return
        val paused = !preferences.getBoolean(AppConfig.KEY_GESTURES_PAUSED, false)
        preferences.edit().putBoolean(AppConfig.KEY_GESTURES_PAUSED, paused).apply()
        if (!GestureOverlayService.sync(this)) openSettings()
        val context = applicationContext
        CoroutineScope(Dispatchers.Main).launch { AssistGestureBlocker.sync(context) }
        refreshTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openSettings() {
        val intent = Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private fun refreshTile() {
        qsTile?.apply {
            state = when {
                !preferences.getBoolean(AppConfig.KEY_CORNER_GESTURE, false) -> Tile.STATE_UNAVAILABLE
                preferences.getBoolean(AppConfig.KEY_GESTURES_PAUSED, false) -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            updateTile()
        }
    }
}
