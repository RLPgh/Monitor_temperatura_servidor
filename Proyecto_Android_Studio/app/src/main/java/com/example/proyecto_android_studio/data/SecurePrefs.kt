package com.example.proyecto_android_studio.data

import android.content.Context
import com.example.proyecto_android_studio.security.CryptoManager

/**
 * Almacenamiento cifrado con AES-256-GCM (Android Keystore) para sesión,
 * dispositivo Bluetooth recordado y control de intentos fallidos de acceso.
 */
class SecurePrefs(context: Context) {

    private val prefs = context.getSharedPreferences("iot_secure_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_USER = "enc_user"
        private const val KEY_BT_MAC = "enc_bt_mac"
        private const val KEY_BT_NAME = "enc_bt_name"
        private const val KEY_ESP_PIN = "enc_esp_pin"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"
        const val DEFAULT_ESP_PIN = "2026"
    }

    private fun putEncrypted(key: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, CryptoManager.encrypt(value)).apply()
        }
    }

    private fun getEncrypted(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        return CryptoManager.decrypt(raw)
    }

    var loggedInUser: String?
        get() = getEncrypted(KEY_USER)
        set(value) = putEncrypted(KEY_USER, value)

    var lastDeviceAddress: String?
        get() = getEncrypted(KEY_BT_MAC)
        set(value) = putEncrypted(KEY_BT_MAC, value)

    var lastDeviceName: String?
        get() = getEncrypted(KEY_BT_NAME)
        set(value) = putEncrypted(KEY_BT_NAME, value)

    var esp32Pin: String
        get() = getEncrypted(KEY_ESP_PIN) ?: DEFAULT_ESP_PIN
        set(value) = putEncrypted(KEY_ESP_PIN, value)

    var failedAttempts: Int
        get() = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)
        set(value) = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, value).apply()

    var lockoutUntil: Long
        get() = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_LOCKOUT_UNTIL, value).apply()

    fun clearSession() {
        loggedInUser = null
    }
}
