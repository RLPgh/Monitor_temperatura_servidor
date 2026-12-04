package com.example.proyecto_android_studio.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.proyecto_android_studio.MainActivity
import java.util.Locale

class AlertNotificationHelper(private val context: Context) {

    companion object {
        private const val CHANNEL_ID = "temp_alerts_channel"
        private const val CHANNEL_NAME = "Alertas de Temperatura Servidor"
        private const val NOTIF_ID_RANGE = 1001
        private const val NOTIF_ID_CONN = 1002
    }

    init {
        createChannelIfNeeded()
    }

    private fun createChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notificaciones de cambio de rango térmico (ASHRAE) y fallas del ESP32"
                enableVibration(true)
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun notifyRangeTransition(
        previousState: String?,
        newState: String,
        temperature: Float,
        mode: String
    ) {
        if (!canPostNotifications()) return

        val tempText = if (temperature.isNaN()) "ERROR SENSOR" else String.format(Locale.US, "%.1f °C", temperature)
        val originLabel = formatStateName(previousState)
        val targetLabel = formatStateName(newState)

        val (title, body, priority) = when (newState) {
            "ROJO" -> Triple(
                "ALERTA CRÍTICA: Sala de Servidores",
                "Cambio $originLabel -> $targetLabel ($tempText | Modo $mode). Revise climatización.",
                NotificationCompat.PRIORITY_HIGH
            )
            "AMARILLO" -> Triple(
                "PRECAUCIÓN: Temperatura fuera de óptimo",
                "Cambio $originLabel -> $targetLabel ($tempText | Modo $mode).",
                NotificationCompat.PRIORITY_HIGH
            )
            else -> Triple(
                "ÓPTIMO: Temperatura normalizada",
                "Cambio $originLabel -> $targetLabel ($tempText | Modo $mode).",
                NotificationCompat.PRIORITY_DEFAULT
            )
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(priority)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_RANGE, notification)
        } catch (_: SecurityException) {
        }
    }

    fun notifyConnectionEvent(title: String, message: String) {
        if (!canPostNotifications()) return
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_CONN, notification)
        } catch (_: SecurityException) {
        }
    }

    private fun formatStateName(state: String?): String = when (state) {
        "VERDE" -> "Óptimo (Verde)"
        "AMARILLO" -> "Precaución (Amarillo)"
        "ROJO" -> "Crítico (Rojo)"
        else -> "Inicio"
    }
}
