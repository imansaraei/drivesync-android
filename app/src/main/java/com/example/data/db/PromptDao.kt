package com.example.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.Prompt
import kotlinx.coroutines.flow.Flow

@Dao
interface PromptDao {
    /** Built-in templates first, then the user's prompts alphabetically. */
    @Query("SELECT * FROM prompts ORDER BY (builtInKey IS NULL), name COLLATE NOCASE")
    fun observeAll(): Flow<List<Prompt>>

    @Query("SELECT * FROM prompts ORDER BY (builtInKey IS NULL), name COLLATE NOCASE")
    suspend fun all(): List<Prompt>

    @Query("SELECT * FROM prompts WHERE id = :id")
    suspend fun get(id: Long): Prompt?

    @Query("SELECT * FROM prompts WHERE builtInKey = :key")
    suspend fun getBuiltIn(key: String): Prompt?

    @Insert
    suspend fun insert(prompt: Prompt): Long

    @Update
    suspend fun update(prompt: Prompt)

    @Delete
    suspend fun delete(prompt: Prompt)
}
