package com.example.camerax86.logging

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

enum class LogLevel(val priority: Int) {
    DEBUG(Log.DEBUG), INFO(Log.INFO), WARN(Log.WARN), ERROR(Log.ERROR)
}

data class LogEntry(
    val id: Long,
    val time: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val cameraId: String?,
    val settings: String?
)

/** How the parts of a camera write to the log. The camera adds which lens and settings it was. */
typealias CameraLog = (level: LogLevel, tag: String, text: String) -> Unit

/** App log in SQLite, mirrored to logcat. All database work runs on one background thread. */
object AppLog {
    private const val MAX_ROWS = 2000
    /** Deleting old rows for each new one would cost more than writing it. */
    private const val ROWS_BETWEEN_TRIMS = 100

    private val io = Executors.newSingleThreadExecutor()
    private val dispatcher = io.asCoroutineDispatcher()
    private var helper: LogDb? = null
    private val waiting = ConcurrentLinkedQueue<ContentValues>()
    private var rowsUntilTrim = 0

    private val _changes = MutableStateFlow(0)
    /** Goes up whenever the table changes, so the log screen knows to reload. */
    val changes: StateFlow<Int> = _changes

    fun init(context: Context) {
        if (helper != null) return
        helper = LogDb(context.applicationContext)

        // Save the crash before the process dies, so it can be read on the next launch.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            write(LogLevel.ERROR, "Crash", Log.getStackTraceString(error))
            runCatching { io.submit {}.get(1, TimeUnit.SECONDS) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun write(
        level: LogLevel,
        tag: String,
        message: String,
        cameraId: String? = null,
        settings: String? = null
    ) {
        Log.println(level.priority, "Camerax86/$tag", message)
        val row = ContentValues().apply {
            put("time", System.currentTimeMillis())
            put("level", level.ordinal)
            put("tag", tag)
            put("message", message)
            put("camera_id", cameraId)
            put("settings", settings)
        }
        waiting += row
        io.execute(::storeWaiting)
    }

    /** All at once, since every transaction waits for the storage. */
    private fun storeWaiting() {
        val rows = generateSequence(waiting::poll).toList()
        if (rows.isEmpty()) return // went with the ones before
        withDb { db ->
            db.beginTransaction()
            try {
                val last = rows.map { db.insertOrThrow("logs", null, it) }.last()
                rowsUntilTrim -= rows.size
                if (rowsUntilTrim <= 0) {
                    db.delete("logs", "id <= ?", arrayOf((last - MAX_ROWS).toString()))
                    rowsUntilTrim = ROWS_BETWEEN_TRIMS
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        _changes.update { it + 1 }
    }

    /** Newest first. */
    suspend fun read(minLevel: LogLevel, text: String): List<LogEntry> = withContext(dispatcher) {
        withDb { db ->
            db.rawQuery(
                """SELECT id, time, level, tag, message, camera_id, settings FROM logs
                   WHERE level >= CAST(? AS INTEGER)
                   AND instr(lower(tag || ' ' || message || ' ' || ifnull(settings, '')), lower(?)) > 0
                   ORDER BY id DESC""",
                arrayOf(minLevel.ordinal.toString(), text)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(
                            LogEntry(
                                id = c.getLong(0),
                                time = c.getLong(1),
                                level = LogLevel.entries[c.getInt(2)],
                                tag = c.getString(3),
                                message = c.getString(4),
                                cameraId = c.getString(5),
                                settings = c.getString(6)
                            )
                        )
                    }
                }
            }
        }.orEmpty()
    }

    suspend fun clear() {
        withContext(dispatcher) { withDb { it.delete("logs", null, null) } }
        _changes.update { it + 1 }
    }

    /** Logging must never take the app down, so a broken or full database only reaches logcat. */
    private fun <T> withDb(block: (SQLiteDatabase) -> T): T? =
        runCatching { helper?.writableDatabase?.let(block) }
            .onFailure { Log.e("Camerax86/AppLog", "Log database failed", it) }
            .getOrNull()
}

private class LogDb(context: Context) : SQLiteOpenHelper(context, "logs.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        """CREATE TABLE logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            time INTEGER NOT NULL,
            level INTEGER NOT NULL,
            tag TEXT NOT NULL,
            message TEXT NOT NULL,
            camera_id TEXT,
            settings TEXT
        )"""
    )

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
