package com.homelab.tgsync.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.homelab.tgsync.core.HistoryStore
import com.homelab.tgsync.core.Status
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HistoryEntry(val time: Long, val name: String, val size: Long, val status: Status, val message: String)

/** One row per file and destination; the latest outcome replaces the earlier one. */
class History private constructor(context: Context) :
    SQLiteOpenHelper(context, "history.db", null, 1), HistoryStore {

    private val changes = MutableStateFlow(0)
    val revision = changes.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE history (destination TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, " +
                "status TEXT NOT NULL, message TEXT NOT NULL, time INTEGER NOT NULL, " +
                "PRIMARY KEY (destination, name, size))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    override fun isDone(destination: String, name: String, size: Long): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM history WHERE destination=? AND name=? AND size=? AND status IN ('UPLOADED','ON_SERVER')",
            arrayOf(destination, name, size.toString())
        ).use { it.moveToFirst() }

    override fun add(destination: String, name: String, size: Long, status: Status, message: String) {
        val row = ContentValues().apply {
            put("destination", destination)
            put("name", name)
            put("size", size)
            put("status", status.name)
            put("message", message)
            put("time", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("history", null, row, SQLiteDatabase.CONFLICT_REPLACE)
        changes.value++
    }

    fun recent(limit: Int = 500): List<HistoryEntry> =
        readableDatabase.rawQuery(
            "SELECT time, name, size, status, message FROM history ORDER BY time DESC LIMIT $limit", null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(HistoryEntry(c.getLong(0), c.getString(1), c.getLong(2), Status.valueOf(c.getString(3)), c.getString(4)))
                }
            }
        }

    /** Forgetting the history lets files that are no longer on the server be uploaded again. */
    fun clear() {
        writableDatabase.delete("history", null, null)
        changes.value++
    }

    companion object {
        @Volatile private var instance: History? = null
        fun get(context: Context): History = instance ?: synchronized(this) {
            instance ?: History(context.applicationContext).also { instance = it }
        }
    }
}
