package com.example.proyecto_android_studio.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import com.example.proyecto_android_studio.security.CryptoManager

data class TempReading(
    val id: Long,
    val temperature: Float,
    val state: String,
    val mode: String,
    val source: String,
    val timestamp: Long,
    val synced: Boolean
)

class DatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "iot_server_monitor.db"
        private const val DB_VERSION = 1

        private const val TABLE_USERS = "users"
        private const val TABLE_READINGS = "readings"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_USERS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT UNIQUE NOT NULL,
                password_hash TEXT NOT NULL,
                salt TEXT NOT NULL,
                role TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_READINGS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                temperature REAL NOT NULL,
                state TEXT NOT NULL,
                mode TEXT NOT NULL,
                source TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        // Usuario inicial por defecto (contraseña hasheada con PBKDF2 + salt)
        insertUserInternal(db, "admin", "Admin2026!", "ADMIN")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_READINGS")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_USERS")
        onCreate(db)
    }

    private fun insertUserInternal(
        db: SQLiteDatabase,
        username: String,
        password: String,
        role: String
    ): Long {
        val salt = CryptoManager.generateSalt()
        val saltBase64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hash = CryptoManager.hashPassword(password, salt)

        val values = ContentValues().apply {
            put("username", username.trim().lowercase())
            put("password_hash", hash)
            put("salt", saltBase64)
            put("role", role)
            put("created_at", System.currentTimeMillis())
        }
        return db.insert(TABLE_USERS, null, values)
    }

    fun registerUser(username: String, password: String): Boolean {
        val cleanUser = username.trim().lowercase()
        if (cleanUser.length < 3 || password.length < 6) return false
        return try {
            val id = insertUserInternal(writableDatabase, cleanUser, password, "OPERATOR")
            id != -1L
        } catch (_: Exception) {
            false
        }
    }

    fun authenticateUser(username: String, password: String): Boolean {
        val cleanUser = username.trim().lowercase()
        val cursor = readableDatabase.query(
            TABLE_USERS,
            arrayOf("password_hash", "salt"),
            "username = ?",
            arrayOf(cleanUser),
            null,
            null,
            null
        )
        cursor.use {
            if (it.moveToFirst()) {
                val hash = it.getString(0)
                val salt = it.getString(1)
                return CryptoManager.verifyPassword(password, salt, hash)
            }
        }
        return false
    }

    fun insertReading(
        temperature: Float,
        state: String,
        mode: String,
        source: String,
        timestamp: Long = System.currentTimeMillis(),
        synced: Boolean = false
    ): Long {
        val values = ContentValues().apply {
            put("temperature", temperature)
            put("state", state)
            put("mode", mode)
            put("source", source)
            put("timestamp", timestamp)
            put("synced", if (synced) 1 else 0)
        }
        return writableDatabase.insert(TABLE_READINGS, null, values)
    }

    fun getRecentReadings(limit: Int = 100): List<TempReading> {
        val list = mutableListOf<TempReading>()
        val cursor = readableDatabase.query(
            TABLE_READINGS,
            arrayOf("id", "temperature", "state", "mode", "source", "timestamp", "synced"),
            null,
            null,
            null,
            null,
            "timestamp DESC",
            limit.toString()
        )
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    TempReading(
                        id = it.getLong(0),
                        temperature = it.getFloat(1),
                        state = it.getString(2),
                        mode = it.getString(3),
                        source = it.getString(4),
                        timestamp = it.getLong(5),
                        synced = it.getInt(6) == 1
                    )
                )
            }
        }
        return list
    }

    fun getPendingReadings(): List<TempReading> {
        val list = mutableListOf<TempReading>()
        val cursor = readableDatabase.query(
            TABLE_READINGS,
            arrayOf("id", "temperature", "state", "mode", "source", "timestamp", "synced"),
            "synced = 0",
            null,
            null,
            null,
            "timestamp ASC"
        )
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    TempReading(
                        id = it.getLong(0),
                        temperature = it.getFloat(1),
                        state = it.getString(2),
                        mode = it.getString(3),
                        source = it.getString(4),
                        timestamp = it.getLong(5),
                        synced = false
                    )
                )
            }
        }
        return list
    }

    fun getPendingCount(): Int {
        val cursor = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_READINGS WHERE synced = 0",
            null
        )
        cursor.use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    fun markReadingAsSynced(id: Long): Int {
        val values = ContentValues().apply { put("synced", 1) }
        return writableDatabase.update(TABLE_READINGS, values, "id = ?", arrayOf(id.toString()))
    }

    fun markAllAsSynced(): Int {
        val values = ContentValues().apply { put("synced", 1) }
        return writableDatabase.update(TABLE_READINGS, values, "synced = 0", null)
    }

    fun clearReadings() {
        writableDatabase.delete(TABLE_READINGS, null, null)
    }
}
