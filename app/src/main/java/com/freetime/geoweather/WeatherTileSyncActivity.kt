package com.freetime.geoweather

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.wear.tiles.TileService
import com.freetime.geoweather.data.DependencyManager
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class WeatherTileSyncActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var transfer: Job? = null
    private val watch by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) chooseDevice() else finishWithMessage(R.string.weather_tile_sync_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            chooseDevice()
        }
    }

    @SuppressLint("MissingPermission") // The permission result gates this entry point.
    private fun chooseDevice() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices = try {
            adapter?.takeIf { it.isEnabled }?.bondedDevices.orEmpty().sortedBy { it.name ?: it.address }
        } catch (_: SecurityException) {
            finishWithMessage(R.string.weather_tile_sync_permission)
            return
        }
        if (adapter == null || devices.isEmpty()) {
            finishWithMessage(R.string.weather_tile_sync_no_devices)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (watch) R.string.weather_tile_sync_receive else R.string.weather_tile_sync_send)
            .setItems(devices.map { "${it.name.orEmpty()} (${it.address.takeLast(5)})" }.toTypedArray()) { _, index ->
                startTransfer(adapter, devices[index])
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    @SuppressLint("MissingPermission") // The chosen device comes from the permission-gated bonded list.
    private fun startTransfer(adapter: BluetoothAdapter, peer: BluetoothDevice) {
        val progress = AlertDialog.Builder(this)
            .setMessage(if (watch) R.string.weather_tile_sync_connecting else R.string.weather_tile_sync_waiting)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
        transfer = scope.launch {
            try {
                withTimeout(TRANSFER_TIMEOUT_MS) {
                    if (watch) {
                        val socket = peer.createRfcommSocketToServiceRecord(SERVICE_ID)
                        val snapshot = socket.runTransfer {
                            socket.connect()
                            val input = DataInputStream(socket.inputStream)
                            val size = input.readInt()
                            if (size !in 1..MAX_PAYLOAD) throw IOException("Unexpected weather payload size")
                            val payload = ByteArray(size).also { input.readFully(it) }
                            Json.decodeFromString<WeatherTileSnapshot>(payload.decodeToString())
                        }
                        snapshot.save(this@WeatherTileSyncActivity)
                        TileService.getUpdater(this@WeatherTileSyncActivity).requestUpdate(WeatherTileService::class.java)
                    } else {
                        val payload = withContext(Dispatchers.IO) {
                            Json.encodeToString(phoneSnapshot()).encodeToByteArray()
                        }
                        if (payload.size !in 1..MAX_PAYLOAD) throw IOException("Unexpected weather payload size")
                        val server = adapter.listenUsingRfcommWithServiceRecord("GeoWeather", SERVICE_ID)
                        server.runTransfer {
                            server.accept(TRANSFER_TIMEOUT_MS.toInt()).use { socket ->
                                if (socket.remoteDevice != peer) throw IOException("Unexpected Bluetooth peer")
                                DataOutputStream(socket.outputStream).apply {
                                    writeInt(payload.size)
                                    write(payload)
                                    flush()
                                }
                            }
                        }
                    }
                }
                finishWithMessage(R.string.weather_tile_sync_success)
            } catch (_: TimeoutCancellationException) {
                finishWithMessage(R.string.weather_tile_sync_failed)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                finishWithMessage(R.string.weather_tile_sync_failed)
            } finally {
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

    // Closing the Bluetooth socket unblocks native connect/read/accept on timeout or cancellation.
    private suspend fun <T> Closeable.runTransfer(block: () -> T): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { close() } }
        thread(name = "GeoWeatherBluetooth") {
            try {
                continuation.resume(use { block() })
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }
    }

    private companion object {
        val SERVICE_ID: UUID = UUID.fromString("c9bf0b0c-5861-49fd-b89a-8a840f312ea2")
        const val TRANSFER_TIMEOUT_MS = 60_000L
        const val MAX_PAYLOAD = 4096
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
) {
    fun save(context: Context) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
            .putString(KEY, Json.encodeToString(this)).apply()
    }

    companion object {
        private const val PREFERENCES = "weather_tile_sync"
        private const val KEY = "snapshot"

        fun read(context: Context): WeatherTileSnapshot? = context
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY, null)
            ?.let { runCatching { Json.decodeFromString<WeatherTileSnapshot>(it) }.getOrNull() }
    }
}

private suspend fun phoneSnapshot(): WeatherTileSnapshot {
    val repository = DependencyManager.getRepository()
    val location = repository.getSelectedLocation() ?: return WeatherTileSnapshot()
    val settings = DependencyManager.getAppSettings()
    val zone = repository.getWeatherTimeZoneId(location)
        ?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
    val nextHour = ZonedDateTime.now(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
    val forecast = repository.getHourlyForecasts(location).firstOrNull {
        runCatching { java.time.LocalDateTime.parse(it.time) }.getOrNull() == nextHour.toLocalDateTime()
    }
    return WeatherTileSnapshot(
        name = location.name.take(120),
        temperature = location.currentTemp?.let { repository.getDisplayTemp(location, settings.tempUnit.value) },
        code = location.currentWeatherCode ?: -1,
        updatedAt = location.lastUpdated,
        nextHourPrecipitation = forecast?.precipProbability,
        nextHourStartsAt = nextHour.toInstant().toEpochMilli(),
    )
}
