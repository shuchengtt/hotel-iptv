package com.example.iptv.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction

@Entity(tableName = "published_config")
data class ConfigEntity(
    @PrimaryKey val singletonId: Int = SINGLETON_ID,
    val schemaVersion: Int = SCHEMA_VERSION,
    val publicationVersion: Long,
    val etag: String,
    val payloadJson: String,
) {
    companion object {
        const val SINGLETON_ID = 1
        const val SCHEMA_VERSION = 1
    }
}

@Dao
interface ConfigDao {
    @Query("SELECT * FROM published_config WHERE singletonId = 1")
    suspend fun get(): ConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replace(value: ConfigEntity)
}

@Database(entities = [ConfigEntity::class], version = 1, exportSchema = false)
abstract class ConfigDatabase : RoomDatabase() {
    abstract fun configDao(): ConfigDao

    companion object {
        @Volatile private var instance: ConfigDatabase? = null

        fun get(context: Context): ConfigDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                ConfigDatabase::class.java,
                "iptv-config.db",
            ).build().also { instance = it }
        }
    }
}

interface ConfigCache {
    suspend fun read(): ConfigEntity?
    suspend fun replace(value: ConfigEntity)
}

class RoomConfigCache(private val database: ConfigDatabase) : ConfigCache {
    override suspend fun read(): ConfigEntity? = database.configDao().get()

    override suspend fun replace(value: ConfigEntity) {
        database.withTransaction { database.configDao().replace(value) }
    }
}

