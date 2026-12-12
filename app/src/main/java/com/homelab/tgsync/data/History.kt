package com.homelab.tgsync.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.homelab.tgsync.core.HistoryRecord
import com.homelab.tgsync.core.HistoryStore
import com.homelab.tgsync.core.Prior
import kotlinx.coroutines.flow.Flow

/** One row per file and destination; the latest outcome replaces the earlier one. */
@Entity(
    tableName = "history",
    primaryKeys = ["destination", "name", "size"],
    indices = [Index(value = ["destination", "sha256"])]
)
data class HistoryEntity(
    val destination: String,
    /** Path inside the source folder. */
    val name: String,
    val size: Long,
    val status: String,
    val message: String,
    val time: Long,
    @ColumnInfo(defaultValue = "movies") val moduleId: String,
    @ColumnInfo(defaultValue = "0") val mtime: Long,
    @ColumnInfo(defaultValue = "") val sha256: String
)

data class Totals(val moduleId: String, val files: Long, val bytes: Long)

private const val DONE = "('UPLOADED','ON_SERVER','DUPLICATE')"

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history WHERE destination = :destination AND name = :name AND size = :size AND status IN $DONE")
    fun find(destination: String, name: String, size: Long): HistoryEntity?

    @Query("SELECT COUNT(*) FROM history WHERE destination = :destination AND sha256 = :sha256 AND status IN $DONE")
    fun countContent(destination: String, sha256: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(entry: HistoryEntity)

    @Query("SELECT * FROM history ORDER BY time DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<HistoryEntity>>

    @Query("SELECT moduleId, COUNT(*) AS files, SUM(size) AS bytes FROM history WHERE status IN ('UPLOADED','ON_SERVER') GROUP BY moduleId")
    fun totals(): Flow<List<Totals>>

    @Query("DELETE FROM history WHERE moduleId = :moduleId")
    fun clear(moduleId: String)
}

@Database(entities = [HistoryEntity::class], version = 2, exportSchema = false)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun dao(): HistoryDao

    companion object {
        /** Version 1 was written with SQLiteOpenHelper. Its rows are all movies. */
        val FROM_V1 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE history ADD COLUMN moduleId TEXT NOT NULL DEFAULT 'movies'")
                db.execSQL("ALTER TABLE history ADD COLUMN mtime INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE history ADD COLUMN sha256 TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_history_destination_sha256 ON history (destination, sha256)"
                )
            }
        }

        fun open(context: Context, name: String = "history.db"): HistoryDatabase =
            Room.databaseBuilder(context.applicationContext, HistoryDatabase::class.java, name)
                .addMigrations(FROM_V1)
                .build()

        @Volatile private var instance: HistoryDatabase? = null
        fun get(context: Context): HistoryDatabase = instance ?: synchronized(this) {
            instance ?: open(context).also { instance = it }
        }
    }
}

/** The engine's view of history for one module. Call only off the main thread. */
class ModuleHistory(private val dao: HistoryDao, private val moduleId: String) : HistoryStore {
    override fun find(destination: String, path: String, size: Long): Prior? =
        dao.find(destination, path, size)?.let { Prior(it.mtime, it.sha256) }

    override fun hasContent(destination: String, sha256: String) = dao.countContent(destination, sha256) > 0

    override fun add(record: HistoryRecord) = dao.put(
        HistoryEntity(
            record.destination, record.path, record.size, record.status.name, record.message,
            System.currentTimeMillis(), moduleId, record.modified, record.sha256
        )
    )
}
