package com.homelab.tgsync.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * One health reading. A null column means the value was not available, not zero. Kept in its own
 * database so that monitoring can never affect the synchronization history.
 */
@Entity(tableName = "samples", primaryKeys = ["server", "time"])
data class SampleEntity(
    val server: String,
    val time: Long,
    val cpu: Double?,
    val cpuTemp: Double?,
    val nvmeTemp: Double?,
    val ram: Double?,
    val netDown: Double?,
    val netUp: Double?,
    val diskRead: Double?,
    val diskWrite: Double?,
    val diskUsed: Double?,
    val battery: Double?
)

@Dao
interface SampleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(sample: SampleEntity)

    @Query("SELECT * FROM samples WHERE server = :server AND time >= :from ORDER BY time")
    suspend fun since(server: String, from: Long): List<SampleEntity>

    @Query("DELETE FROM samples WHERE time < :before")
    suspend fun prune(before: Long)
}

@Database(entities = [SampleEntity::class], version = 1, exportSchema = false)
abstract class HealthDatabase : RoomDatabase() {
    abstract fun dao(): SampleDao

    companion object {
        @Volatile private var instance: HealthDatabase? = null
        fun get(context: Context): HealthDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, HealthDatabase::class.java, "health.db")
                .build().also { instance = it }
        }
    }
}
