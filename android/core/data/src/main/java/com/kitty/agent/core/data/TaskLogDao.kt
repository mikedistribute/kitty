package com.kitty.agent.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskLogDao {
    @Insert
    suspend fun insert(log: TaskLogEntity): Long

    @Query("SELECT * FROM task_logs ORDER BY createdAtMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<TaskLogEntity>>
}
