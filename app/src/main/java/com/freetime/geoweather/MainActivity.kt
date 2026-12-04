package com.freetime.geoweather

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.freetime.geoweather.data.DependencyManager
import com.freetime.geoweather.data.onCreateDocumentResult
import com.freetime.geoweather.data.onOpenDocumentResult
import com.freetime.geoweather.data.registerFilePickers
import com.freetime.notifications.FreetimeNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var wearSyncServer: Job? = null
    private val isWatch by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)
    }
    private val requestPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (granted) {
                FreetimeNotifications.requestCheck(this)
                PersistentWeatherNotification.restoreIfEnabled(this)
            }
        }
    private val requestLocationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { _ ->
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isWatch) {
            setContent { WatchWeatherScreen() }
            return
        }
        enableEdgeToEdge()
        checkNotificationPermission()
        checkLocationPermission()
        installShortcuts()

        val createDocument =
            registerForActivityResult(
                ActivityResultContracts.CreateDocument("application/json"),
                ::onCreateDocumentResult,
            )
        val openDocument =
            registerForActivityResult(
                ActivityResultContracts.OpenDocument(),
                ::onOpenDocumentResult,
            )
        registerFilePickers(createDocument, openDocument)

        onBackPressedDispatcher.addCallback(this) {
            if (systemBackHandler?.invoke() != true) finish()
        }

        setContent {
            WeatherApp(
                database = DependencyManager.getDatabase(),
                appSettings = DependencyManager.getAppSettings(),
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // Application.onCreate also runs for background workers, where starting
        // an FGS may be forbidden.
        if (!isWatch) {
            PersistentWeatherNotification.restoreIfEnabled(this)
            if (!WearSyncService.running) {
                wearSyncServer =
                    lifecycleScope.launch(Dispatchers.IO) {
                        WeatherTileSync.serveWhileOpen(applicationContext)
                    }
            }
        }
    }

    override fun onPause() {
        wearSyncServer?.cancel()
        wearSyncServer = null
        super.onPause()
    }

    private fun installShortcuts() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        val manager = getSystemService(ShortcutManager::class.java)
        fun shortcut(id: String, label: String, action: String, icon: Int) =
            ShortcutInfo.Builder(this, id)
                .setShortLabel(label)
                .setIcon(Icon.createWithResource(this, icon))
                .setIntent(
                    Intent(this, MainActivity::class.java).setAction(action),
                )
                .build()
        manager.dynamicShortcuts =
            listOf(
                shortcut(
                    "current",
                    getString(R.string.current_location),
                    "com.freetime.geoweather.CURRENT",
                    R.drawable.ic_notification,
                ),
                shortcut(
                    "search",
                    getString(R.string.search_title),
                    "com.freetime.geoweather.SEARCH",
                    R.drawable.ic_notification,
                ),
                shortcut(
                    "settings",
                    getString(R.string.settings_title),
                    "com.freetime.geoweather.SETTINGS",
                    R.drawable.ic_notification,
                ),
            )
    }

    private fun checkNotificationPermission() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }
    }

    private fun checkLocationPermission() {
        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestLocationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }
}
