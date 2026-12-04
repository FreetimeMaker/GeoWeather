package com.freetime.geoweather

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

internal object WeatherTileLan {
    private val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    private const val KEY_BYTES = 16
    private const val NONCE_BYTES = 12
    private val random = SecureRandom()

    private fun wifi(context: Context) =
        checkNotNull(context.getSystemService(ConnectivityManager::class.java))
            .let { manager ->
                val network =
                    manager.allNetworks.firstOrNull {
                        manager
                            .getNetworkCapabilities(it)
                            ?.hasTransport(
                                NetworkCapabilities.TRANSPORT_WIFI,
                            ) == true
                    } ?: error("Wi-Fi unavailable")
                network to
                    manager
                        .getLinkProperties(network)
                        ?.linkAddresses
                        ?.firstNotNullOfOrNull {
                            (it.address as? Inet4Address)?.takeUnless { address
                                ->
                                address.isLoopbackAddress
                            }
                        }
            }

    suspend fun serve(context: Context, showCode: suspend (String) -> Unit) =
        withContext(Dispatchers.IO) {
            val address =
                wifi(context).second ?: error("Wi-Fi has no IPv4 address")
            val payload =
                Json.encodeToString(phoneSnapshot()).encodeToByteArray()
            require(payload.size <= 4096)
            val key = ByteArray(KEY_BYTES).also(random::nextBytes)
            val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
            val encrypted = crypt(Cipher.ENCRYPT_MODE, key, nonce, payload)
            ServerSocket().use { server ->
                server.bind(InetSocketAddress(address, 0))
                server.soTimeout = 500
                val code =
                    ByteBuffer.allocate(4 + 2 + KEY_BYTES)
                        .put(address.address)
                        .putShort(server.localPort.toShort())
                        .put(key)
                        .array()
                withContext(Dispatchers.Main) {
                    showCode(Base64.encodeToString(code, FLAGS))
                }
                withTimeoutOrNull(90_000L) {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val socket =
                            try {
                                server.accept()
                            } catch (_: SocketTimeoutException) {
                                continue
                            }
                        socket.use {
                            try {
                                DataOutputStream(it.getOutputStream()).apply {
                                    write(nonce)
                                    writeInt(encrypted.size)
                                    write(encrypted)
                                    flush()
                                }
                            } catch (_: java.io.IOException) {
                                // A disconnected client must not end the
                                // sharing window.
                            }
                        }
                    }
                }
                Unit
            }
        }

    suspend fun receive(context: Context, code: String): WeatherTileSnapshot =
        withContext(Dispatchers.IO) {
            val normalized = code.trim()
            require(normalized.length == 30)
            val bytes = Base64.decode(normalized, FLAGS)
            require(bytes.size == 4 + 2 + KEY_BYTES)
            val input = ByteBuffer.wrap(bytes)
            val address =
                InetAddress.getByAddress(ByteArray(4).also { input.get(it) })
            val port = input.short.toInt() and 0xffff
            val key = ByteArray(KEY_BYTES).also { input.get(it) }
            wifi(context).first.socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress(address, port), 3_000)
                socket.soTimeout = 3_000
                val stream = DataInputStream(socket.getInputStream())
                val nonce = ByteArray(NONCE_BYTES).also { stream.readFully(it) }
                val length = stream.readInt()
                require(length in 17..4112)
                val encrypted = ByteArray(length).also { stream.readFully(it) }
                Json.decodeFromString<WeatherTileSnapshot>(
                        crypt(Cipher.DECRYPT_MODE, key, nonce, encrypted)
                            .decodeToString(),
                    )
                    .also { require(!it.name.isNullOrBlank()) }
            }
        }

    private fun crypt(
        mode: Int,
        key: ByteArray,
        nonce: ByteArray,
        input: ByteArray,
    ): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            doFinal(input)
        }
}
