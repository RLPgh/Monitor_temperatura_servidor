package com.example.proyecto_android_studio.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.proyecto_android_studio.data.DatabaseHelper
import com.example.proyecto_android_studio.data.TempReading
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.firestore.FirebaseFirestore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Sincronizador con Firebase Cloud Firestore (proyecto servidortemp-5a76b).
 * - Transmite lecturas en tiempo real a la colección `lecturas_temperatura`
 *   y actualiza el documento `estado_actual/servidor_principal`.
 * - Si no hay internet, las lecturas quedan en SQLite (`synced = 0`) y se
 *   sincronizan automáticamente al restablecer la conexión (Rúbrica 3.1.2.22).
 */
class FirebaseSyncManager(private val context: Context) {

    companion object {
        private const val APP_NAME = "servidortemp_app"
        private const val PROJECT_ID = "servidortemp-5a76b"
        private const val APPLICATION_ID = "1:1084275116461:android:ba3c3dcbe03bc67dddf924"
        private const val API_KEY = "AIzaSyCiEMZgasA24v-6-Lc0OdVlql1YyegtSnA"
        private const val STORAGE_BUCKET = "servidortemp-5a76b.firebasestorage.app"
        private const val GCM_SENDER_ID = "1084275116461"

        private const val COLLECTION_READINGS = "lecturas_temperatura"
        private const val COLLECTION_STATUS = "estado_actual"
        private const val DOC_CURRENT = "servidor_principal"
    }

    private val firestore: FirebaseFirestore by lazy {
        val app = getOrInitFirebaseApp()
        FirebaseFirestore.getInstance(app)
    }

    private val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    private fun getOrInitFirebaseApp(): FirebaseApp {
        val existing = FirebaseApp.getApps(context).firstOrNull { it.name == APP_NAME }
        if (existing != null) return existing

        val options = FirebaseOptions.Builder()
            .setProjectId(PROJECT_ID)
            .setApplicationId(APPLICATION_ID)
            .setApiKey(API_KEY)
            .setStorageBucket(STORAGE_BUCKET)
            .setGcmSenderId(GCM_SENDER_ID)
            .build()

        return FirebaseApp.initializeApp(context.applicationContext, options, APP_NAME)
    }

    fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun uploadReading(
        readingId: Long,
        temperature: Float,
        state: String,
        mode: String,
        source: String,
        operator: String,
        timestamp: Long,
        updateCurrentStatus: Boolean,
        db: DatabaseHelper,
        onResult: (Boolean, String) -> Unit
    ) {
        if (!isOnline()) {
            onResult(false, "Sin internet (guardado en SQLite local)")
            return
        }

        val roundedTemp = (temperature * 10.0).roundToInt() / 10.0
        val data = hashMapOf(
            "local_id" to readingId,
            "temperatura" to roundedTemp,
            "estado" to state,
            "modo" to mode,
            "origen" to source,
            "operador" to operator,
            "dispositivo" to "ESP32_TempServer",
            "timestamp" to timestamp,
            "fecha_iso" to isoFormat.format(Date(timestamp))
        )

        val docId = "lectura_${timestamp}_${readingId}"
        firestore.collection(COLLECTION_READINGS)
            .document(docId)
            .set(data)
            .addOnSuccessListener {
                db.markReadingAsSynced(readingId)
                if (updateCurrentStatus) {
                    firestore.collection(COLLECTION_STATUS)
                        .document(DOC_CURRENT)
                        .set(data)
                }
                onResult(true, "Transmitido a Firebase ($roundedTemp °C)")
            }
            .addOnFailureListener { e ->
                onResult(false, "Error Firebase: ${e.localizedMessage ?: "sin conexión"}")
            }
    }

    fun syncPendingReadings(
        db: DatabaseHelper,
        operator: String,
        onComplete: (syncedCount: Int, totalPending: Int, message: String) -> Unit
    ) {
        if (!isOnline()) {
            val pending = db.getPendingCount()
            onComplete(0, pending, "Sin internet. Quedan $pending lecturas en SQLite.")
            return
        }

        val pending: List<TempReading> = db.getPendingReadings()
        if (pending.isEmpty()) {
            onComplete(0, 0, "Todo sincronizado con Firebase.")
            return
        }

        // Firestore WriteBatch soporta hasta 500 operaciones por lote
        val batchItems = pending.take(250)
        val batch = firestore.batch()
        for (r in batchItems) {
            val roundedTemp = (r.temperature * 10.0).roundToInt() / 10.0
            val data = hashMapOf(
                "local_id" to r.id,
                "temperatura" to roundedTemp,
                "estado" to r.state,
                "modo" to r.mode,
                "origen" to r.source,
                "operador" to operator,
                "dispositivo" to "ESP32_TempServer",
                "timestamp" to r.timestamp,
                "fecha_iso" to isoFormat.format(Date(r.timestamp))
            )
            val docRef = firestore.collection(COLLECTION_READINGS)
                .document("lectura_${r.timestamp}_${r.id}")
            batch.set(docRef, data)
        }

        // Actualizar también estado_actual con la última lectura del lote
        val latest = batchItems.last()
        val latestTemp = (latest.temperature * 10.0).roundToInt() / 10.0
        val latestData = hashMapOf(
            "local_id" to latest.id,
            "temperatura" to latestTemp,
            "estado" to latest.state,
            "modo" to latest.mode,
            "origen" to latest.source,
            "operador" to operator,
            "dispositivo" to "ESP32_TempServer",
            "timestamp" to latest.timestamp,
            "fecha_iso" to isoFormat.format(Date(latest.timestamp))
        )
        batch.set(firestore.collection(COLLECTION_STATUS).document(DOC_CURRENT), latestData)

        batch.commit()
            .addOnSuccessListener {
                for (r in batchItems) {
                    db.markReadingAsSynced(r.id)
                }
                val remaining = db.getPendingCount()
                val msg = if (remaining == 0) {
                    "${batchItems.size} lecturas sincronizadas con Firebase."
                } else {
                    "${batchItems.size} sincronizadas ($remaining pendientes)."
                }
                onComplete(batchItems.size, pending.size, msg)
            }
            .addOnFailureListener { e ->
                onComplete(
                    0,
                    pending.size,
                    "Error al sincronizar Firebase: ${e.localizedMessage ?: "revisa reglas de Firestore"}"
                )
            }
    }
}
