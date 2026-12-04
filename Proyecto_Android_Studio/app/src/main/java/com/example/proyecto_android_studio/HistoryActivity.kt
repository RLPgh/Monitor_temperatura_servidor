package com.example.proyecto_android_studio

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.proyecto_android_studio.cloud.FirebaseSyncManager
import com.example.proyecto_android_studio.data.DatabaseHelper
import com.example.proyecto_android_studio.data.SecurePrefs
import com.example.proyecto_android_studio.data.TempReading
import com.google.android.material.button.MaterialButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryActivity : AppCompatActivity() {

    private lateinit var db: DatabaseHelper
    private lateinit var tvSummary: TextView
    private lateinit var lvHistory: ListView
    private val dateFormat = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_history)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.historyRoot)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        db = DatabaseHelper(this)
        val securePrefs = SecurePrefs(this)
        val firebaseSync = FirebaseSyncManager(this)
        tvSummary = findViewById(R.id.tvHistorySummary)
        lvHistory = findViewById(R.id.lvHistory)

        findViewById<MaterialButton>(R.id.btnSyncCloud).setOnClickListener {
            val operator = securePrefs.loggedInUser ?: "operador"
            Toast.makeText(this, "Sincronizando con Firebase...", Toast.LENGTH_SHORT).show()
            firebaseSync.syncPendingReadings(db, operator) { _, _, msg ->
                loadHistory()
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }

        findViewById<MaterialButton>(R.id.btnExportSync).setOnClickListener {
            exportAndMarkSynced()
        }

        findViewById<MaterialButton>(R.id.btnClearHistory).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Limpiar historial")
                .setMessage("¿Desea eliminar todas las lecturas almacenadas en SQLite?")
                .setPositiveButton("Eliminar") { _, _ ->
                    db.clearReadings()
                    loadHistory()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        loadHistory()
    }

    private fun loadHistory() {
        val readings = db.getRecentReadings(150)
        val pending = db.getPendingCount()
        tvSummary.text = "Registros mostrados: ${readings.size} | Pendientes de sincronizar: $pending"

        val items = readings.map { formatRow(it) }
        lvHistory.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, items)
    }

    private fun formatRow(r: TempReading): String {
        val ts = dateFormat.format(Date(r.timestamp))
        val syncTag = if (r.synced) "SYNC" else "LOCAL"
        val temp = String.format(Locale.US, "%.1f °C", r.temperature)
        return "$ts | $temp | ${r.state} | ${r.mode} (${r.source}) [$syncTag]"
    }

    private fun exportAndMarkSynced() {
        val pending = db.getPendingReadings()
        if (pending.isEmpty()) {
            Toast.makeText(this, "No hay registros pendientes por sincronizar.", Toast.LENGTH_SHORT).show()
            return
        }

        val csv = StringBuilder().apply {
            appendLine("id,timestamp_iso,temperature_c,state,mode,source")
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            for (r in pending) {
                appendLine(
                    "${r.id},${iso.format(Date(r.timestamp))},${String.format(Locale.US, "%.1f", r.temperature)},${r.state},${r.mode},${r.source}"
                )
            }
        }.toString()

        try {
            val dir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            val fileName = "lecturas_servidor_${System.currentTimeMillis()}.csv"
            val outFile = File(dir, fileName)
            outFile.writeText(csv, Charsets.UTF_8)

            val updated = db.markAllAsSynced()
            loadHistory()

            Toast.makeText(
                this,
                "$updated registros exportados y sincronizados en $fileName",
                Toast.LENGTH_LONG
            ).show()

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_SUBJECT, "Respaldo lecturas IoT Servidor")
                putExtra(Intent.EXTRA_TEXT, csv)
            }
            startActivity(Intent.createChooser(shareIntent, "Compartir respaldo CSV"))
        } catch (e: Exception) {
            Toast.makeText(this, "Error al exportar CSV: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
