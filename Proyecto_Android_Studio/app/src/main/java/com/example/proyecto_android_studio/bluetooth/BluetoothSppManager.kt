package com.example.proyecto_android_studio.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.Looper
import com.example.proyecto_android_studio.security.CryptoManager
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

data class SensorPacket(
    val temperature: Float,
    val state: String,
    val mode: String,
    val sensorOk: Boolean,
    val isBuffered: Boolean,
    val ageSeconds: Long = 0L
)

class BluetoothSppManager(
    private val adapter: BluetoothAdapter?,
    private val pinProvider: () -> String,
    private val listener: Listener
) {

    enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        CONNECTED,
        RECONNECTING
    }

    interface Listener {
        fun onConnectionStateChanged(state: ConnectionState, message: String)
        fun onSensorPacket(packet: SensorPacket)
        fun onSerialLog(direction: String, message: String)
        fun onIntegrityStats(validFrames: Int, invalidFrames: Int)
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val writeExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    private var manualDisconnect = false

    @Volatile
    private var targetDevice: BluetoothDevice? = null

    @Volatile
    private var reconnectAttempt = 0

    @Volatile
    var currentState: ConnectionState = ConnectionState.DISCONNECTED
        private set

    private var validFrames = 0
    private var invalidFrames = 0

    private val reconnectRunnable = Runnable {
        val device = targetDevice
        if (!manualDisconnect && device != null && currentState != ConnectionState.CONNECTED) {
            connectInternal(device, isReconnect = true)
        }
    }

    fun connect(device: BluetoothDevice) {
        manualDisconnect = false
        reconnectAttempt = 0
        targetDevice = device
        mainHandler.removeCallbacks(reconnectRunnable)
        connectInternal(device, isReconnect = false)
    }

    fun disconnect() {
        manualDisconnect = true
        mainHandler.removeCallbacks(reconnectRunnable)
        closeSocket()
        updateState(ConnectionState.DISCONNECTED, "Desconectado")
    }

    fun release() {
        disconnect()
        writeExecutor.shutdownNow()
    }

    @SuppressLint("MissingPermission")
    private fun connectInternal(device: BluetoothDevice, isReconnect: Boolean) {
        closeSocket()
        val label = device.name ?: device.address
        updateState(
            if (isReconnect) ConnectionState.RECONNECTING else ConnectionState.CONNECTING,
            if (isReconnect) "Reconectando a $label (intento ${reconnectAttempt + 1})..."
            else "Conectando a $label..."
        )

        readerThread = Thread {
            try {
                adapter?.cancelDiscovery()
                val btSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                btSocket.connect()

                socket = btSocket
                outputStream = btSocket.outputStream
                reconnectAttempt = 0
                updateState(ConnectionState.CONNECTED, "Conectado a $label")

                // Autenticación de sesión serial (ISO 27400) y sincronización de buffer offline
                sendSignedPayload("AUTH:${pinProvider()}")
                Thread.sleep(250)
                sendSignedPayload("SYNC")

                val reader = BufferedReader(InputStreamReader(btSocket.inputStream, Charsets.UTF_8))
                while (!manualDisconnect && btSocket.isConnected) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    handleIncomingLine(line)
                }

                if (!manualDisconnect) {
                    scheduleReconnect("Conexión perdida con $label")
                }
            } catch (e: IOException) {
                if (!manualDisconnect) {
                    scheduleReconnect("Error BT: ${e.message ?: "sin respuesta"}")
                }
            } catch (_: InterruptedException) {
                // Hilo detenido intencionalmente
            } finally {
                closeSocket()
            }
        }.apply {
            name = "BtSppReader"
            start()
        }
    }

    private fun handleIncomingLine(rawLine: String) {
        postLog("RX", rawLine.trim())
        val payload = CryptoManager.verifyAndExtractFrame(rawLine)
        if (payload == null) {
            invalidFrames++
            mainHandler.post { listener.onIntegrityStats(validFrames, invalidFrames) }
            postLog("SEC", "Trama descartada: fallo de integridad CRC-16")
            return
        }

        validFrames++
        mainHandler.post { listener.onIntegrityStats(validFrames, invalidFrames) }

        val parts = payload.split(":")
        when (parts.firstOrNull()) {
            "DATA" -> {
                // DATA:<TEMP>:<ESTADO>:<MODO>:<OK|ERR>
                if (parts.size >= 5) {
                    val temp = parts[1].toFloatOrNull() ?: Float.NaN
                    val state = parts[2].uppercase(Locale.US)
                    val mode = parts[3].uppercase(Locale.US)
                    val ok = parts[4].equals("OK", ignoreCase = true)
                    val packet = SensorPacket(temp, state, mode, ok, isBuffered = false)
                    mainHandler.post { listener.onSensorPacket(packet) }
                }
            }

            "HIST" -> {
                // HIST:<TEMP>:<ESTADO>:<MODO>:<AGE_S>
                if (parts.size >= 5) {
                    val temp = parts[1].toFloatOrNull() ?: return
                    val state = parts[2].uppercase(Locale.US)
                    val mode = parts[3].uppercase(Locale.US)
                    val ageSec = parts[4].toLongOrNull() ?: 0L
                    val packet = SensorPacket(temp, state, mode, sensorOk = true, isBuffered = true, ageSeconds = ageSec)
                    mainHandler.post { listener.onSensorPacket(packet) }
                }
            }

            "ACK", "ERR" -> {
                // Ya quedó registrado en el log serial
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (manualDisconnect || targetDevice == null) return
        reconnectAttempt++
        val delayMs = when {
            reconnectAttempt == 1 -> 3000L
            reconnectAttempt == 2 -> 5000L
            reconnectAttempt <= 4 -> 8000L
            else -> 15000L
        }
        updateState(
            ConnectionState.RECONNECTING,
            "$reason. Reintento en ${delayMs / 1000}s..."
        )
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }

    fun sendAutoMode() {
        sendSignedPayload("MODE:AUTO")
    }

    fun sendManualTemperature(temperature: Float) {
        val formatted = String.format(Locale.US, "%.1f", temperature)
        sendSignedPayload("MODE:MANUAL:$formatted")
    }

    fun sendIntervalMs(intervalMs: Int) {
        sendSignedPayload("INTERVAL:$intervalMs")
    }

    fun sendSyncRequest() {
        sendSignedPayload("SYNC")
    }

    private fun sendSignedPayload(payload: String) {
        val frame = CryptoManager.buildSignedFrame(payload)
        writeExecutor.execute {
            val out = outputStream
            if (out == null) {
                postLog("TX-ERR", "Sin conexión para enviar: $payload")
                return@execute
            }
            try {
                out.write(frame.toByteArray(Charsets.UTF_8))
                out.flush()
                postLog("TX", frame.trim())
            } catch (e: IOException) {
                postLog("TX-ERR", "Error al enviar: ${e.message}")
                if (!manualDisconnect) {
                    scheduleReconnect("Fallo de escritura serial")
                }
            }
        }
    }

    private fun closeSocket() {
        try {
            outputStream?.close()
        } catch (_: Exception) {
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        outputStream = null
        socket = null
    }

    private fun updateState(state: ConnectionState, message: String) {
        currentState = state
        mainHandler.post { listener.onConnectionStateChanged(state, message) }
    }

    private fun postLog(direction: String, message: String) {
        mainHandler.post { listener.onSerialLog(direction, message) }
    }
}
