package com.example.proyecto_android_studio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.proyecto_android_studio.bluetooth.BluetoothSppManager
import com.example.proyecto_android_studio.bluetooth.SensorPacket
import com.example.proyecto_android_studio.cloud.FirebaseSyncManager
import com.example.proyecto_android_studio.data.DatabaseHelper
import com.example.proyecto_android_studio.data.SecurePrefs
import com.example.proyecto_android_studio.notifications.AlertNotificationHelper
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), BluetoothSppManager.Listener {

    private lateinit var db: DatabaseHelper
    private lateinit var securePrefs: SecurePrefs
    private lateinit var notificationHelper: AlertNotificationHelper
    private lateinit var firebaseSync: FirebaseSyncManager
    private var btAdapter: BluetoothAdapter? = null
    private lateinit var btManager: BluetoothSppManager

    private lateinit var tvWelcomeUser: TextView
    private lateinit var tvConnectionStatus: TextView
    private lateinit var cardTemperature: MaterialCardView
    private lateinit var tvModeBadge: TextView
    private lateinit var tvTemperature: TextView
    private lateinit var tvRangeState: TextView
    private lateinit var ledGreen: View
    private lateinit var ledYellow: View
    private lateinit var ledRed: View

    private lateinit var rgMode: RadioGroup
    private lateinit var rbAuto: RadioButton
    private lateinit var rbManual: RadioButton
    private lateinit var layoutManualControls: LinearLayout
    private lateinit var tvSliderValue: TextView
    private lateinit var seekManualTemp: SeekBar
    private lateinit var etManualTemp: EditText

    private lateinit var switchPowerSave: SwitchMaterial
    private lateinit var tvIntegrityStats: TextView
    private lateinit var tvFirebaseStatus: TextView
    private lateinit var tvSerialLog: TextView

    private var lastAlertState: String? = null
    private var validFramesCount = 0
    private var invalidFramesCount = 0
    private var updatingSliderFromCode = false
    private val serialLogLines = ArrayDeque<String>(25)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val btGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            results[Manifest.permission.BLUETOOTH_CONNECT] == true
        } else {
            true
        }
        if (btGranted) {
            showPairedDevicesDialog()
        } else {
            Toast.makeText(
                this,
                "Se requiere permiso de Bluetooth para conectar al ESP32.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        db = DatabaseHelper(this)
        securePrefs = SecurePrefs(this)
        notificationHelper = AlertNotificationHelper(this)
        firebaseSync = FirebaseSyncManager(this)

        val bluetoothService = getSystemService(BluetoothManager::class.java)
        btAdapter = bluetoothService?.adapter
        btManager = BluetoothSppManager(
            adapter = btAdapter,
            pinProvider = { securePrefs.esp32Pin },
            listener = this
        )

        bindViews()
        setupListeners()
        requestNotificationPermissionIfNeeded()
        updateIntegrityBanner()
    }

    override fun onResume() {
        super.onResume()
        updateIntegrityBanner()
    }

    override fun onDestroy() {
        super.onDestroy()
        btManager.release()
    }

    private fun bindViews() {
        tvWelcomeUser = findViewById(R.id.tvWelcomeUser)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        cardTemperature = findViewById(R.id.cardTemperature)
        tvModeBadge = findViewById(R.id.tvModeBadge)
        tvTemperature = findViewById(R.id.tvTemperature)
        tvRangeState = findViewById(R.id.tvRangeState)
        ledGreen = findViewById(R.id.ledGreen)
        ledYellow = findViewById(R.id.ledYellow)
        ledRed = findViewById(R.id.ledRed)

        rgMode = findViewById(R.id.rgMode)
        rbAuto = findViewById(R.id.rbAuto)
        rbManual = findViewById(R.id.rbManual)
        layoutManualControls = findViewById(R.id.layoutManualControls)
        tvSliderValue = findViewById(R.id.tvSliderValue)
        seekManualTemp = findViewById(R.id.seekManualTemp)
        etManualTemp = findViewById(R.id.etManualTemp)

        switchPowerSave = findViewById(R.id.switchPowerSave)
        tvIntegrityStats = findViewById(R.id.tvIntegrityStats)
        tvFirebaseStatus = findViewById(R.id.tvFirebaseStatus)
        tvSerialLog = findViewById(R.id.tvSerialLog)

        val user = securePrefs.loggedInUser ?: "operador"
        tvWelcomeUser.text = "Operador: $user"
    }

    private fun setupListeners() {
        findViewById<MaterialButton>(R.id.btnHistory).setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.btnLogout).setOnClickListener {
            btManager.disconnect()
            securePrefs.clearSession()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }

        findViewById<MaterialButton>(R.id.btnConnectBt).setOnClickListener {
            checkBluetoothPermissionsAndConnect()
        }

        findViewById<MaterialButton>(R.id.btnDisconnectBt).setOnClickListener {
            btManager.disconnect()
        }

        findViewById<MaterialButton>(R.id.btnConfigPin).setOnClickListener {
            showPinConfigDialog()
        }

        rgMode.setOnCheckedChangeListener { _, checkedId ->
            if (checkedId == R.id.rbManual) {
                layoutManualControls.visibility = View.VISIBLE
            } else {
                layoutManualControls.visibility = View.GONE
                if (btManager.currentState == BluetoothSppManager.ConnectionState.CONNECTED) {
                    btManager.sendAutoMode()
                }
            }
        }

        // SeekBar: rango 10.0 °C a 40.0 °C (progress 0..300 => 10.0 + progress / 10.0)
        seekManualTemp.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (updatingSliderFromCode) return
                val temp = 10.0f + (progress / 10.0f)
                val formatted = String.format(Locale.US, "%.1f", temp)
                tvSliderValue.text = "Temperatura manual: $formatted °C"
                etManualTemp.setText(formatted)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        findViewById<MaterialButton>(R.id.btnSendManual).setOnClickListener {
            val value = etManualTemp.text.toString().replace(',', '.').toFloatOrNull()
            if (value == null || value < -40f || value > 80f) {
                Toast.makeText(this, "Ingrese un valor entre -40 °C y 80 °C.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            applyManualTemperature(value)
        }

        findViewById<MaterialButton>(R.id.btnPreset14).setOnClickListener { applyManualTemperature(14.0f) }
        findViewById<MaterialButton>(R.id.btnPreset22).setOnClickListener { applyManualTemperature(22.0f) }
        findViewById<MaterialButton>(R.id.btnPreset29).setOnClickListener { applyManualTemperature(29.0f) }
        findViewById<MaterialButton>(R.id.btnPreset33).setOnClickListener { applyManualTemperature(33.0f) }

        switchPowerSave.setOnCheckedChangeListener { _, isChecked ->
            val intervalMs = if (isChecked) 5000 else 2000
            if (btManager.currentState == BluetoothSppManager.ConnectionState.CONNECTED) {
                btManager.sendIntervalMs(intervalMs)
            } else {
                Toast.makeText(
                    this,
                    "Conéctese al ESP32 para aplicar el intervalo de ${intervalMs / 1000}s.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        findViewById<MaterialButton>(R.id.btnSyncFirebase).setOnClickListener {
            syncPendingToFirebase(showToast = true)
        }

        findViewById<MaterialButton>(R.id.btnSyncBuffer).setOnClickListener {
            if (btManager.currentState == BluetoothSppManager.ConnectionState.CONNECTED) {
                btManager.sendSyncRequest()
            } else {
                Toast.makeText(this, "Sin conexión activa con el ESP32.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyManualTemperature(temp: Float) {
        val formatted = String.format(Locale.US, "%.1f", temp)
        etManualTemp.setText(formatted)
        tvSliderValue.text = "Temperatura manual: $formatted °C"
        updatingSliderFromCode = true
        seekManualTemp.progress = ((temp - 10.0f) * 10f).toInt().coerceIn(0, 300)
        updatingSliderFromCode = false

        if (btManager.currentState != BluetoothSppManager.ConnectionState.CONNECTED) {
            Toast.makeText(this, "Conéctese al ESP32 para enviar la temperatura.", Toast.LENGTH_SHORT).show()
            return
        }
        btManager.sendManualTemperature(temp)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        }
    }

    private fun checkBluetoothPermissionsAndConnect() {
        val adapter = btAdapter
        if (adapter == null) {
            Toast.makeText(this, "Este teléfono no soporta Bluetooth.", Toast.LENGTH_LONG).show()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val missing = mutableListOf<String>()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
            ) {
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED
            ) {
                missing.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (missing.isNotEmpty()) {
                permissionLauncher.launch(missing.toTypedArray())
                return
            }
        }

        if (!adapter.isEnabled) {
            Toast.makeText(this, "Active el Bluetooth del teléfono e intente nuevamente.", Toast.LENGTH_LONG).show()
            return
        }

        showPairedDevicesDialog()
    }

    @SuppressLint("MissingPermission")
    private fun showPairedDevicesDialog() {
        val bonded = btAdapter?.bondedDevices?.toList().orEmpty()
            .sortedByDescending { (it.name ?: "").contains("ESP32", ignoreCase = true) }

        if (bonded.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Sin dispositivos emparejados")
                .setMessage("Empareje primero el módulo 'ESP32_TempServer' desde Ajustes > Bluetooth de su teléfono Android 12.")
                .setPositiveButton("Entendido", null)
                .show()
            return
        }

        val labels = bonded.map { device ->
            val name = device.name ?: "Dispositivo sin nombre"
            "$name\n${device.address}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Seleccionar ESP32 emparejado")
            .setItems(labels) { _, index ->
                val selected: BluetoothDevice = bonded[index]
                securePrefs.lastDeviceAddress = selected.address
                securePrefs.lastDeviceName = selected.name ?: selected.address
                btManager.connect(selected)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showPinConfigDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setText(securePrefs.esp32Pin)
            hint = "PIN serial ESP32 (ej: 2026)"
        }
        AlertDialog.Builder(this)
            .setTitle("PIN de Autenticación Serial (ISO 27400)")
            .setMessage("Debe coincidir con el PIN configurado en el firmware del ESP32.")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                val newPin = input.text.toString().trim()
                if (newPin.length >= 4) {
                    securePrefs.esp32Pin = newPin
                    Toast.makeText(this, "PIN cifrado guardado.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Use al menos 4 dígitos.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // --- Callbacks de BluetoothSppManager ---

    override fun onConnectionStateChanged(
        state: BluetoothSppManager.ConnectionState,
        message: String
    ) {
        tvConnectionStatus.text = "Estado: $message"
        val colorRes = when (state) {
            BluetoothSppManager.ConnectionState.CONNECTED -> R.color.status_green
            BluetoothSppManager.ConnectionState.CONNECTING,
            BluetoothSppManager.ConnectionState.RECONNECTING -> R.color.status_yellow
            BluetoothSppManager.ConnectionState.DISCONNECTED -> R.color.text_secondary
        }
        tvConnectionStatus.setTextColor(ContextCompat.getColor(this, colorRes))

        if (state == BluetoothSppManager.ConnectionState.RECONNECTING) {
            notificationHelper.notifyConnectionEvent(
                "Reconectando con ESP32",
                message
            )
        }
    }

    override fun onSensorPacket(packet: SensorPacket) {
        val operator = securePrefs.loggedInUser ?: "operador"

        if (packet.isBuffered) {
            // Registro recuperado del buffer offline del ESP32
            val ts = System.currentTimeMillis() - (packet.ageSeconds * 1000L)
            val id = db.insertReading(
                temperature = packet.temperature,
                state = packet.state,
                mode = packet.mode,
                source = "ESP32_BUFFER",
                timestamp = ts,
                synced = false
            )
            updateIntegrityBanner()
            firebaseSync.uploadReading(
                readingId = id,
                temperature = packet.temperature,
                state = packet.state,
                mode = packet.mode,
                source = "ESP32_BUFFER",
                operator = operator,
                timestamp = ts,
                updateCurrentStatus = false,
                db = db
            ) { ok, msg ->
                updateFirebaseBanner(ok, msg)
                updateIntegrityBanner()
            }
            return
        }

        // Guardar lectura en vivo en SQLite local y transmitir a Firebase
        if (!packet.temperature.isNaN()) {
            val now = System.currentTimeMillis()
            val id = db.insertReading(
                temperature = packet.temperature,
                state = packet.state,
                mode = packet.mode,
                source = "LIVE",
                timestamp = now,
                synced = false
            )
            firebaseSync.uploadReading(
                readingId = id,
                temperature = packet.temperature,
                state = packet.state,
                mode = packet.mode,
                source = "LIVE",
                operator = operator,
                timestamp = now,
                updateCurrentStatus = true,
                db = db
            ) { ok, msg ->
                updateFirebaseBanner(ok, msg)
                updateIntegrityBanner()
            }
        }

        updateTrafficLightUi(packet)
        updateIntegrityBanner()

        // Notificar cada vez que la temperatura cambia de un rango a otro
        if (lastAlertState != null && lastAlertState != packet.state) {
            notificationHelper.notifyRangeTransition(
                previousState = lastAlertState,
                newState = packet.state,
                temperature = packet.temperature,
                mode = packet.mode
            )
        } else if (lastAlertState == null && packet.state != "VERDE") {
            notificationHelper.notifyRangeTransition(
                previousState = null,
                newState = packet.state,
                temperature = packet.temperature,
                mode = packet.mode
            )
        }
        lastAlertState = packet.state
    }

    private fun syncPendingToFirebase(showToast: Boolean) {
        val operator = securePrefs.loggedInUser ?: "operador"
        tvFirebaseStatus.text = "Firebase: Sincronizando pendientes..."
        firebaseSync.syncPendingReadings(db, operator) { _, _, msg ->
            updateFirebaseBanner(!msg.startsWith("Error") && !msg.startsWith("Sin internet"), msg)
            updateIntegrityBanner()
            if (showToast) {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateFirebaseBanner(ok: Boolean, message: String) {
        tvFirebaseStatus.text = "Firebase: $message"
        val colorRes = if (ok) R.color.status_green else R.color.status_yellow
        tvFirebaseStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    override fun onSerialLog(direction: String, message: String) {
        val line = "[${timeFormat.format(Date())}] $direction: $message"
        if (serialLogLines.size >= 25) {
            serialLogLines.removeFirst()
        }
        serialLogLines.addLast(line)
        tvSerialLog.text = serialLogLines.joinToString("\n")
    }

    override fun onIntegrityStats(validFrames: Int, invalidFrames: Int) {
        validFramesCount = validFrames
        invalidFramesCount = invalidFrames
        updateIntegrityBanner()
    }

    private fun updateIntegrityBanner() {
        val pending = db.getPendingCount()
        tvIntegrityStats.text =
            "CRC-16 OK: $validFramesCount | Descartadas: $invalidFramesCount | SQLite pendientes: $pending"
    }

    private fun updateTrafficLightUi(packet: SensorPacket) {
        tvModeBadge.text = if (packet.mode == "MANUAL") {
            "MODO: MANUAL (EDITADO DESDE CELULAR)"
        } else {
            "MODO: AUTOMÁTICO (SENSOR DHT22)"
        }

        tvTemperature.text = if (!packet.sensorOk || packet.temperature.isNaN()) {
            "ERR °C"
        } else {
            String.format(Locale.US, "%.1f °C", packet.temperature)
        }

        val offColor = ColorStateList.valueOf(0xFFCBD5E1.toInt())
        ledGreen.backgroundTintList = offColor
        ledYellow.backgroundTintList = offColor
        ledRed.backgroundTintList = offColor

        when (packet.state) {
            "VERDE" -> {
                cardTemperature.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_green_bg))
                tvRangeState.text = "ÓPTIMO (Verde)"
                tvRangeState.setTextColor(ContextCompat.getColor(this, R.color.status_green))
                ledGreen.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_green))
            }

            "AMARILLO" -> {
                cardTemperature.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_yellow_bg))
                tvRangeState.text = "PRECAUCIÓN (Amarillo)"
                tvRangeState.setTextColor(ContextCompat.getColor(this, R.color.status_yellow))
                ledYellow.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_yellow))
            }

            else -> {
                cardTemperature.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_red_bg))
                tvRangeState.text = if (!packet.sensorOk) "FALLA SENSOR -> CRÍTICO (Rojo)" else "CRÍTICO (Rojo)"
                tvRangeState.setTextColor(ContextCompat.getColor(this, R.color.status_red))
                ledRed.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_red))
            }
        }
    }
}
