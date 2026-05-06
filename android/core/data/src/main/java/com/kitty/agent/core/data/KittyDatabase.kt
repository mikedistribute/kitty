package com.kitty.agent.core.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [TaskLogEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class KittyDatabase : RoomDatabase() {
    abstract fun taskLogDao(): TaskLogDao
}
