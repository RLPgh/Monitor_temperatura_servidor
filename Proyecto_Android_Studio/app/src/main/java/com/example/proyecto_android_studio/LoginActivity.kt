package com.example.proyecto_android_studio

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.proyecto_android_studio.data.DatabaseHelper
import com.example.proyecto_android_studio.data.SecurePrefs
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class LoginActivity : AppCompatActivity() {

    private lateinit var db: DatabaseHelper
    private lateinit var securePrefs: SecurePrefs

    private lateinit var etUsername: TextInputEditText
    private lateinit var etPassword: TextInputEditText
    private lateinit var tvMessage: TextView

    companion object {
        private const val MAX_FAILED_ATTEMPTS = 5
        private const val LOCKOUT_DURATION_MS = 30_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        db = DatabaseHelper(this)
        securePrefs = SecurePrefs(this)

        // Si ya existe sesión activa cifrada, ir directo al monitor
        if (!securePrefs.loggedInUser.isNullOrBlank()) {
            goToMain()
            return
        }

        setContentView(R.layout.activity_login)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.loginRoot)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        tvMessage = findViewById(R.id.tvLoginMessage)

        findViewById<MaterialButton>(R.id.btnLogin).setOnClickListener { attemptLogin() }
        findViewById<MaterialButton>(R.id.btnRegister).setOnClickListener { attemptRegister() }
    }

    private fun attemptLogin() {
        val now = System.currentTimeMillis()
        if (now < securePrefs.lockoutUntil) {
            val secondsLeft = ((securePrefs.lockoutUntil - now) / 1000) + 1
            showError("Acceso bloqueado por seguridad (ISO 27400). Reintente en ${secondsLeft}s.")
            return
        }

        val user = etUsername.text?.toString()?.trim().orEmpty()
        val pass = etPassword.text?.toString().orEmpty()

        if (user.isEmpty() || pass.isEmpty()) {
            showError("Ingrese usuario y contraseña.")
            return
        }

        if (db.authenticateUser(user, pass)) {
            securePrefs.failedAttempts = 0
            securePrefs.lockoutUntil = 0L
            securePrefs.loggedInUser = user.lowercase()
            goToMain()
        } else {
            val attempts = securePrefs.failedAttempts + 1
            securePrefs.failedAttempts = attempts
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                securePrefs.lockoutUntil = now + LOCKOUT_DURATION_MS
                securePrefs.failedAttempts = 0
                showError("Demasiados intentos fallidos. Bloqueo temporal de 30 segundos.")
            } else {
                val remaining = MAX_FAILED_ATTEMPTS - attempts
                showError("Credenciales inválidas. Intentos restantes: $remaining.")
            }
        }
    }

    private fun attemptRegister() {
        val user = etUsername.text?.toString()?.trim().orEmpty()
        val pass = etPassword.text?.toString().orEmpty()

        if (user.length < 3) {
            showError("El usuario debe tener al menos 3 caracteres.")
            return
        }
        if (pass.length < 6) {
            showError("La contraseña debe tener al menos 6 caracteres.")
            return
        }

        if (db.registerUser(user, pass)) {
            tvMessage.visibility = View.GONE
            Toast.makeText(
                this,
                "Operador '$user' registrado con hash PBKDF2 en SQLite.",
                Toast.LENGTH_SHORT
            ).show()
            securePrefs.loggedInUser = user.lowercase()
            goToMain()
        } else {
            showError("No se pudo registrar. El usuario ya existe.")
        }
    }

    private fun showError(msg: String) {
        tvMessage.text = msg
        tvMessage.visibility = View.VISIBLE
    }

    private fun goToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
