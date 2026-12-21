package io.github.ankitchanki.circlet.ui.viewmodel

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.foundation.ScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ankitchanki.circlet.R
import io.github.ankitchanki.circlet.config.AppConfig
import io.github.ankitchanki.circlet.config.Language
import io.github.ankitchanki.circlet.overlay.GestureOverlayService
import io.github.ankitchanki.circlet.overlay.ForegroundApp
import io.github.ankitchanki.circlet.shizuku.AssistGestureBlocker
import io.github.ankitchanki.circlet.shizuku.ShizukuManager
import io.github.ankitchanki.circlet.shizuku.ShizukuStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private var appConfigPref : SharedPreferences
    private val _appConfig = MutableStateFlow<Map<String,Any>>(emptyMap())
    val appConfig: StateFlow<Map<String,Any>> = _appConfig
    private val _locale = MutableStateFlow<Locale>(Locale.ROOT)
    val locale: StateFlow<Locale> = _locale

    val shizukuStatus: StateFlow<ShizukuStatus> = ShizukuManager.status
    val shizukuIsRoot: StateFlow<Boolean> = ShizukuManager.isRoot

    private val launcherIcon = ComponentName(application.packageName, "${application.packageName}.LauncherIcon")
    private val _showLauncherIcon = MutableStateFlow(isLauncherIconEnabled())
    val showLauncherIcon: StateFlow<Boolean> = _showLauncherIcon

    private fun isLauncherIconEnabled(): Boolean =
        getApplication<Application>().packageManager.getComponentEnabledSetting(launcherIcon) !=
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    fun setLauncherIconVisible(visible: Boolean) {
        getApplication<Application>().packageManager.setComponentEnabledSetting(
            launcherIcon,
            if (visible) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        _showLauncherIcon.value = isLauncherIconEnabled()
    }

    private val _assistantSetupStatus = MutableStateFlow(assistantSetupMessage(application))
    val assistantSetupStatus: StateFlow<Int> = _assistantSetupStatus

    private val _usageAccess = MutableStateFlow(ForegroundApp.hasAccess(application))
    val usageAccess: StateFlow<Boolean> = _usageAccess

    private val pauseListener = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
        if (key == AppConfig.KEY_GESTURES_PAUSED) {
            _appConfig.value = _appConfig.value + (key to preferences.getBoolean(key, false))
        }
    }

    private val _canDrawOverlays = MutableStateFlow(Settings.canDrawOverlays(application))
    val canDrawOverlays: StateFlow<Boolean> = _canDrawOverlays

    /** Result of the last "Set Google as default assistant" action, null if not run yet. */
    private val _assistantResult = MutableStateFlow<Boolean?>(null)
    val assistantResult: StateFlow<Boolean?> = _assistantResult

    var showAboutDialog = mutableStateOf(false)
    @OptIn(ExperimentalMaterial3Api::class)
    var topAppBarState = TopAppBarState(
        -Float.MAX_VALUE,
        0f,
        0f
    )
    var menuExpanded = mutableStateOf(false)
    var languageExpanded = mutableStateOf(false)
    var scrollState = ScrollState(0)
    var triggerServiceExpanded = mutableStateOf(false)

    init {
        appConfigPref = application.getSharedPreferences(AppConfig.CONFIG_NAME, MODE_PRIVATE)
        appConfigPref.registerOnSharedPreferenceChangeListener(pauseListener)
        _appConfig.value = AppConfig.DEFAULT_CONFIG + appConfigPref.all.filterValues { it != null }.mapValues { it.value as Any }
        _locale.value = languageFor(_appConfig.value[AppConfig.KEY_LANGUAGE]).toLocale()
    }

    private fun languageFor(value: Any?): Language =
        (value as? Int)?.let(Language.entries::getOrNull) ?: Language.FollowSystem

    fun updateAppConfig(key: String, value: Any) {
        val storedValue = if (key == AppConfig.KEY_LANGUAGE) {
            val language = languageFor(value)
            _locale.value = language.toLocale()
            language.ordinal
        } else {
            value
        }
        _appConfig.value = _appConfig.value + (key to storedValue)
        val editor = appConfigPref.edit()
        when (storedValue) {
            is Long -> editor.putLong(key, storedValue)
            is Int -> editor.putInt(key, storedValue)
            is Boolean -> editor.putBoolean(key, storedValue)
            is Set<*> -> editor.putStringSet(key, storedValue.filterIsInstance<String>().toSet())
        }
        editor.apply()
        when (key) {
            AppConfig.KEY_CORNER_GESTURE, AppConfig.KEY_BLOCK_ASSIST_GESTURE,
            AppConfig.KEY_GESTURES_PAUSED -> {
                GestureOverlayService.sync(getApplication())
                viewModelScope.launch { AssistGestureBlocker.sync(getApplication()) }
            }
            AppConfig.KEY_ACTIVE_CORNERS, AppConfig.KEY_EXCLUDED_APPS ->
                GestureOverlayService.sync(getApplication())
        }
    }

    override fun onCleared() {
        appConfigPref.unregisterOnSharedPreferenceChangeListener(pauseListener)
        super.onCleared()
    }

    /** Re-reads permission state, e.g. when returning from Shizuku or system settings. */
    fun refreshPermissions() {
        _showLauncherIcon.value = isLauncherIconEnabled()
        _assistantSetupStatus.value = assistantSetupMessage(getApplication())
        _usageAccess.value = ForegroundApp.hasAccess(getApplication())
        ShizukuManager.refresh()
        _canDrawOverlays.value = Settings.canDrawOverlays(getApplication())
        GestureOverlayService.sync(getApplication())
        // Shizuku may have just been granted: apply the assistant-gesture choice now.
        viewModelScope.launch { AssistGestureBlocker.sync(getApplication()) }
    }

    /**
     * Enables the corner gesture. The overlay permission is granted through Shizuku when possible,
     * otherwise [openOverlaySettings] sends the user to the system page.
     */
    fun setCornerGesture(enabled: Boolean, openOverlaySettings: () -> Unit) {
        updateAppConfig(AppConfig.KEY_CORNER_GESTURE, enabled)
        if (!enabled) return
        viewModelScope.launch {
            if (!_canDrawOverlays.value) {
                if (ShizukuManager.isGranted && ShizukuManager.grantOverlayPermission()) {
                    refreshPermissions()
                } else {
                    openOverlaySettings()
                    return@launch
                }
            }
            // Show where the zones are right away, once the service has put them on screen.
            delay(HINT_AFTER_ENABLE_MS)
            showCornerHint()
        }
    }

    /** Flashes the corner zones on screen. */
    fun testSwipe() = GestureOverlayService.testSwipe(getApplication())

    fun showCornerHint() {
        GestureOverlayService.showHint(getApplication())
    }

    /** Lines found by the assistant-gesture settings search; null while no report is shown. */
    private val _assistSettingsReport = MutableStateFlow<List<String>?>(null)
    val assistSettingsReport: StateFlow<List<String>?> = _assistSettingsReport

    fun findAssistGestureSettings() {
        viewModelScope.launch {
            _assistSettingsReport.value = AssistGestureBlocker.findCandidateSettings() ?: emptyList()
        }
    }

    fun dismissAssistSettingsReport() {
        _assistSettingsReport.value = null
    }

    fun setGoogleAsAssistant() {
        viewModelScope.launch {
            _assistantResult.value = ShizukuManager.setGoogleAsAssistant()
            refreshPermissions()
        }
    }

    companion object {
        private const val HINT_AFTER_ENABLE_MS = 900L
    }
}

private fun assistantSetupMessage(context: Context): Int {
    val google = "com.google.android.googlequicksearchbox"
    val enabled = runCatching { context.packageManager.getApplicationInfo(google, 0).enabled }
        .getOrDefault(false)
    if (!enabled) return R.string.gesture_setup_google_missing
    val assistant = Settings.Secure.getString(context.contentResolver, "voice_interaction_service")
    return if (assistant?.substringBefore('/') == google) R.string.gesture_setup_ready
    else R.string.gesture_setup_assistant
}
