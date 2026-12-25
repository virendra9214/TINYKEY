package com.tinykey.companion

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class TinyKeyApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var bleManager: TinyKeyBleManager
        private set
    lateinit var phoneFinder: PhoneFinderHelper
        private set

    private val _recentNotifs = MutableStateFlow<List<NotifEntry>>(emptyList())
    val recentNotifs: StateFlow<List<NotifEntry>> = _recentNotifs

    private val _installedApps = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val installedApps: StateFlow<List<Pair<String, String>>> = _installedApps

    private val _tickMs = MutableStateFlow(System.currentTimeMillis())
    val tickMs: StateFlow<Long> = _tickMs

    override fun onCreate() {
        super.onCreate()
        bleManager = TinyKeyBleManager(applicationContext)
        phoneFinder = PhoneFinderHelper(applicationContext)

        bleManager.onCommandReceived = { cmd ->
            Log.d("TinyKeyApp", "Command from TinyKey: $cmd")
            when (cmd.trim().uppercase()) {
                "RING" -> phoneFinder.startRinging()
                "STOP" -> phoneFinder.stopRinging()
            }
        }

        // Background preloading: installed app list + static watch face previews + lightweight ticker
        appScope.launch(Dispatchers.IO) {
            val pm = packageManager
            val loaded = runCatching {
                pm.getInstalledApplications(0)
                    .filter { info ->
                        info.packageName != packageName &&
                            (pm.getLaunchIntentForPackage(info.packageName) != null || (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0)
                    }
                    .map { info -> info.packageName to pm.getApplicationLabel(info).toString() }
                    .sortedBy { it.second.lowercase() }
            }.getOrElse { emptyList() }
            _installedApps.value = loaded
        }

        appScope.launch(Dispatchers.Default) {
            // Pre-warm initial preset OLED thumbnails so My Faces & Face Maker render immediately
            listOf(WatchFaceStyle.DIGITAL, WatchFaceStyle.ANALOG, WatchFaceStyle.FLIP, WatchFaceStyle.CLASSIC).forEach { fs ->
                OledBitmapEngine.renderWatchFacePreview(fs, HomeAnimStyle.NONE, false, null)
            }
            while (true) {
                delay(250)
                _tickMs.value = System.currentTimeMillis()
            }
        }
    }

    fun getSelectedNotifPackages(): Set<String> {
        val prefs = getSharedPreferences("tinykey_app", Context.MODE_PRIVATE)
        return prefs.getStringSet("notif_pkgs", emptySet()) ?: emptySet()
    }

    fun setSelectedNotifPackages(pkgs: Set<String>) {
        val prefs = getSharedPreferences("tinykey_app", Context.MODE_PRIVATE)
        prefs.edit().putStringSet("notif_pkgs", pkgs).apply()
    }

    fun pushNotificationsToTinyKey(list: List<NotifEntry>) {
        val trimmed = list.take(8)
        _recentNotifs.value = trimmed
        if (bleManager.connState.value == TinyKeyBleManager.ConnState.CONNECTED) {
            bleManager.syncNotifications(trimmed)
        }
    }
}
