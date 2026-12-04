package com.freetime.geoweather

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.EditText
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.wear.tiles.TileService
import com.freetime.geoweather.data.DependencyManager
import com.freetime.geoweather.data.LocationEntity
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class WeatherTileSyncActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var transfer: Job? = null
    private val watch by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)
    }
    private val permission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (granted) chooseDevice()
            else finishWithMessage(R.string.weather_tile_sync_permission)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val options = buildList {
            add(getString(R.string.weather_tile_wifi))
            add("Bluetooth")
            if (!watch)
                add(
                    getString(
                        if (WearSyncService.running) {
                            R.string.weather_tile_background_stop
                        } else {
                            R.string.weather_tile_background
                        },
                    ),
                )
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.weather_tile_sync)
            .setItems(options.toTypedArray()) { _, index ->
                when (index) {
                    0 -> startWifi()
                    1 -> startBluetooth()
                    2 -> toggleBackgroundSync()
                }
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun toggleBackgroundSync() {
        val service = Intent(this, WearSyncService::class.java)
        if (WearSyncService.running) {
            stopService(service)
            finish()
        } else if (!WeatherTileSync.canServe(this)) {
            finishWithMessage(R.string.weather_tile_background_setup)
        } else {
            try {
                ContextCompat.startForegroundService(this, service)
                finish()
            } catch (_: RuntimeException) {
                finishWithMessage(R.string.weather_tile_sync_failed)
            }
        }
    }

    private fun startBluetooth() {
        if (
            Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
                    PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            chooseDevice()
        }
    }

    private fun startWifi() {
        if (watch) {
            val input =
                EditText(this).apply {
                    isSingleLine = true
                    inputType =
                        android.text.InputType.TYPE_CLASS_TEXT or
                            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setSaveEnabled(false)
                }
            AlertDialog.Builder(this)
                .setTitle(R.string.weather_tile_wifi_code)
                .setView(input)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val code = input.text.toString()
                    transfer = scope.launch {
                        try {
                            val snapshot =
                                WeatherTileLan.receive(
                                    this@WeatherTileSyncActivity,
                                    code,
                                )
                            WeatherTileSync.storeSnapshot(
                                this@WeatherTileSyncActivity,
                                snapshot,
                            )
                            finishWithMessage(
                                R.string.weather_tile_sync_success,
                            )
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            finishWithMessage(R.string.weather_tile_wifi_failed)
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
        } else {
            val dialog =
                AlertDialog.Builder(this)
                    .setTitle(R.string.weather_tile_wifi_code)
                    .setMessage(getString(R.string.weather_tile_wifi))
                    .setNegativeButton(android.R.string.cancel) { _, _ ->
                        finish()
                    }
                    .setOnCancelListener { finish() }
                    .show()
            transfer = scope.launch {
                try {
                    WeatherTileLan.serve(this@WeatherTileSyncActivity) { code ->
                        dialog.setMessage(
                            getString(R.string.weather_tile_wifi_share, code),
                        )
                    }
                    finish()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: NoWeatherLocationException) {
                    finishWithMessage(R.string.weather_tile_pick_location)
                } catch (_: Exception) {
                    finishWithMessage(R.string.weather_tile_wifi_failed)
                } finally {
                    dialog.dismiss()
                }
            }
        }
    }

    @SuppressLint(
        "MissingPermission",
    ) // The permission result gates this entry point.
    private fun chooseDevice() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices =
            try {
                adapter
                    ?.takeIf { it.isEnabled }
                    ?.bondedDevices
                    .orEmpty()
                    .sortedBy { it.name ?: it.address }
            } catch (_: SecurityException) {
                finishWithMessage(R.string.weather_tile_sync_permission)
                return
            }
        if (adapter == null || devices.isEmpty()) {
            finishWithMessage(R.string.weather_tile_sync_no_devices)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(
                if (watch) R.string.weather_tile_sync_receive
                else R.string.weather_tile_sync_send,
            )
            .setItems(
                devices
                    .map { "${it.name.orEmpty()} (${it.address.takeLast(5)})" }
                    .toTypedArray(),
            ) { _, index ->
                startTransfer(adapter, devices[index])
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    @SuppressLint(
        "MissingPermission",
    ) // The chosen device comes from the permission-gated bonded list.
    private fun startTransfer(
        adapter: BluetoothAdapter,
        peer: BluetoothDevice,
    ) {
        // The manual sender temporarily needs exclusive use of the RFCOMM
        // listener.
        val restartBackground = !watch && WearSyncService.running
        val service = Intent(this, WearSyncService::class.java)
        if (restartBackground) stopService(service)
        val progress =
            AlertDialog.Builder(this)
                .setMessage(
                    if (watch) R.string.weather_tile_sync_connecting
                    else R.string.weather_tile_sync_waiting,
                )
                .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
        transfer = scope.launch {
            try {
                withTimeout(WeatherTileSync.MANUAL_TIMEOUT_MS) {
                    if (restartBackground)
                        while (WearSyncService.running) delay(50L)
                    if (watch) {
                        WeatherTileSync.receive(
                            this@WeatherTileSyncActivity,
                            peer,
                        )
                    } else {
                        WeatherTileSync.send(adapter, peer)
                    }
                    WeatherTileSync.rememberPeer(
                        this@WeatherTileSyncActivity,
                        peer,
                    )
                }
                finishWithMessage(R.string.weather_tile_sync_success)
            } catch (_: NoWeatherLocationException) {
                finishWithMessage(R.string.weather_tile_pick_location)
            } catch (_: TimeoutCancellationException) {
                finishWithMessage(R.string.weather_tile_sync_failed)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                finishWithMessage(R.string.weather_tile_sync_failed)
            } finally {
                if (restartBackground && transfer?.isCancelled != true) {
                    runCatching {
                        ContextCompat.startForegroundService(
                            this@WeatherTileSyncActivity,
                            service,
                        )
                    }
                }
                progress.dismiss()
            }
        }
    }

    override fun onStop() {
        transfer?.cancel()
        if (transfer != null) finish()
        super.onStop()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun finishWithMessage(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}

internal object WeatherTileSync {
    private const val PREFS = "weather_tile_pairing"
    private const val PEER = "peer"
    private const val MAX_PAYLOAD = 4096
    const val MANUAL_TIMEOUT_MS = 60_000L
    private val serviceId =
        UUID.fromString("c9bf0b0c-5861-49fd-b89a-8a840f312ea2")
    private val receiveMutex = Mutex()
    private var lastAutomaticAttempt: Long? = null
    private val forecastMutex = Mutex()

    suspend fun refreshForecast(context: Context) {
        if (!forecastMutex.tryLock()) return
        try {
            val saved = WeatherTileSnapshot.read(context) ?: return
            val name = saved.name ?: return
            val latitude =
                saved.latitude?.takeIf { it in -90.0..90.0 } ?: return
            val longitude =
                saved.longitude?.takeIf { it in -180.0..180.0 } ?: return
            if (
                saved.temperature != null &&
                    System.currentTimeMillis() - saved.updatedAt < 30 * 60_000L
            )
                return
            val settings = DependencyManager.getAppSettings()
            if (settings.dataSaver.value) return
            val data =
                withTimeoutOrNull(2_000L) {
                    DependencyManager.getRepository()
                        .fetchWeatherData(latitude, longitude)
                } ?: return
            val fresh =
                snapshotFor(
                    LocationEntity(
                        name = name,
                        latitude = latitude,
                        longitude = longitude,
                        weatherData = data,
                        lastUpdated = System.currentTimeMillis(),
                    ),
                    saved.tempUnit ?: settings.tempUnit.value,
                )
            receiveMutex.withLock {
                if (
                    fresh.temperature != null &&
                        WeatherTileSnapshot.read(context) == saved
                )
                    fresh.save(context)
            }
        } finally {
            forecastMutex.unlock()
        }
    }

    @SuppressLint(
        "MissingPermission",
    ) // Only the permission-gated manual flow records a peer.
    fun rememberPeer(context: Context, peer: BluetoothDevice) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(PEER, peer.address)
            .apply()
    }

    @SuppressLint(
        "MissingPermission",
    ) // The runtime permission is checked before reading bonded devices.
    private fun pairedDevice(
        context: Context,
    ): Pair<BluetoothAdapter, BluetoothDevice>? {
        if (
            Build.VERSION.SDK_INT >= 31 &&
                context.checkSelfPermission(
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) != PackageManager.PERMISSION_GRANTED
        )
            return null
        val address =
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(PEER, null) ?: return null
        return try {
            val adapter =
                context.getSystemService(BluetoothManager::class.java)?.adapter
                    ?: return null
            if (!adapter.isEnabled) return null
            val peer =
                adapter.bondedDevices.firstOrNull { it.address == address }
                    ?: return null
            adapter to peer
        } catch (_: SecurityException) {
            null
        }
    }

    fun canServe(context: Context): Boolean = pairedDevice(context) != null

    suspend fun serveWhileOpen(context: Context) {
        while (currentCoroutineContext().isActive) {
            val (adapter, peer) = pairedDevice(context) ?: return
            try {
                withTimeoutOrNull(MANUAL_TIMEOUT_MS) { send(adapter, peer) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                delay(1_000L)
            }
        }
    }

    suspend fun refresh(context: Context) {
        val peer = pairedDevice(context)?.second ?: return
        if (!receiveMutex.tryLock()) return
        try {
            val now = SystemClock.elapsedRealtime()
            if (lastAutomaticAttempt?.let { now - it < 30_000L } == true) return
            lastAutomaticAttempt = now
            withTimeoutOrNull(5_000L) { receiveSnapshot(context, peer) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The watch keeps its last snapshot when the phone is unavailable.
        } finally {
            receiveMutex.unlock()
        }
    }

    suspend fun receive(context: Context, peer: BluetoothDevice) =
        receiveMutex.withLock {
            receiveSnapshot(context, peer)
        }

    @SuppressLint(
        "MissingPermission",
    ) // Both the manual device picker and automatic lookup gate on permission.
    private suspend fun receiveSnapshot(
        context: Context,
        peer: BluetoothDevice,
    ) {
        val socket = peer.createRfcommSocketToServiceRecord(serviceId)
        val snapshot = socket.runTransfer {
            socket.connect()
            val input = DataInputStream(socket.inputStream)
            val size = input.readInt()
            if (size !in 1..MAX_PAYLOAD)
                throw IOException("Unexpected weather payload size")
            val payload = ByteArray(size).also { input.readFully(it) }
            Json.decodeFromString<WeatherTileSnapshot>(payload.decodeToString())
        }
        storeSnapshot(context, snapshot)
    }

    fun storeSnapshot(context: Context, snapshot: WeatherTileSnapshot) {
        if (snapshot.name.isNullOrBlank()) throw NoWeatherLocationException()
        if (snapshot != WeatherTileSnapshot.read(context)) {
            snapshot.save(context)
            TileService.getUpdater(context)
                .requestUpdate(WeatherTileService::class.java)
        }
    }

    @SuppressLint(
        "MissingPermission",
    ) // Both the manual device picker and automatic lookup gate on permission.
    suspend fun send(adapter: BluetoothAdapter, peer: BluetoothDevice) {
        val server =
            adapter.listenUsingRfcommWithServiceRecord("GeoWeather", serviceId)
        val socket =
            server.runTransfer(onUndelivered = { it.close() }) {
                server.accept(MANUAL_TIMEOUT_MS.toInt())
            }
        try {
            if (socket.remoteDevice != peer)
                throw IOException("Unexpected Bluetooth peer")
            val payload =
                withContext(Dispatchers.IO) {
                    Json.encodeToString(phoneSnapshot()).encodeToByteArray()
                }
            if (payload.size !in 1..MAX_PAYLOAD)
                throw IOException("Unexpected weather payload size")
            socket.runTransfer {
                DataOutputStream(socket.outputStream).apply {
                    writeInt(payload.size)
                    write(payload)
                    flush()
                }
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    // Closing the Bluetooth socket unblocks native connect/read/accept on
    // timeout or cancellation.
    private suspend fun <T> Closeable.runTransfer(
        onUndelivered: (T) -> Unit = {},
        block: () -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { close() } }
        thread(name = "GeoWeatherBluetooth") {
            try {
                continuation.resume(use { block() }) { _, result, _ ->
                    runCatching { onUndelivered(result) }
                }
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }
    }
}

@Serializable
internal data class WeatherTileSnapshot(
    val name: String? = null,
    val temperature: String? = null,
    val code: Int = -1,
    val updatedAt: Long = 0L,
    val nextHourPrecipitation: Int? = null,
    val nextHourStartsAt: Long = 0L,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val tempUnit: String? = null,
) {
    fun save(context: Context) {
        context
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, Json.encodeToString(this))
            .apply()
    }

    companion object {
        private const val PREFERENCES = "weather_tile_sync"
        private const val KEY = "snapshot"

        fun read(context: Context): WeatherTileSnapshot? =
            context
                .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(KEY, null)
                ?.let {
                    runCatching {
                        Json.decodeFromString<WeatherTileSnapshot>(it)
                    }
                        .getOrNull()
                }
    }
}

private class NoWeatherLocationException :
    IOException("No saved weather location on the phone")

internal suspend fun phoneSnapshot(): WeatherTileSnapshot {
    val repository = DependencyManager.getRepository()
    val locations =
        repository.getAllLocations().first().filter { it.name.isNotBlank() }
    val location =
        locations.firstOrNull { it.selected }
            ?: locations.firstOrNull()
            ?: throw NoWeatherLocationException()
    return snapshotFor(
        location,
        DependencyManager.getAppSettings().tempUnit.value,
    )
}

private fun snapshotFor(
    location: LocationEntity,
    tempUnit: String,
): WeatherTileSnapshot {
    val repository = DependencyManager.getRepository()
    val zone =
        repository.getWeatherTimeZoneId(location)?.let {
            runCatching { ZoneId.of(it) }.getOrNull()
        } ?: ZoneId.systemDefault()
    val nextHour =
        ZonedDateTime.now(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
    val forecast =
        repository.getHourlyForecasts(location).firstOrNull {
            runCatching { java.time.LocalDateTime.parse(it.time) }
                .getOrNull() == nextHour.toLocalDateTime()
        }
    return WeatherTileSnapshot(
        name = location.name.take(120),
        temperature =
            location.currentTemp?.let {
                repository.getDisplayTemp(location, tempUnit)
            },
        code = location.currentWeatherCode ?: -1,
        updatedAt = location.lastUpdated,
        nextHourPrecipitation = forecast?.precipProbability,
        nextHourStartsAt = nextHour.toInstant().toEpochMilli(),
        latitude = location.latitude,
        longitude = location.longitude,
        tempUnit = tempUnit,
    )
}
