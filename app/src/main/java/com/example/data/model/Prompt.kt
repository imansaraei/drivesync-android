package com.example.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** A reusable set of AI instructions. Built-in templates have a [builtInKey] and are read-only. */
@Entity(tableName = "prompts")
data class Prompt(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val text: String,
    val builtInKey: String? = null,
    /** Unused: kept only because the database column exists (every prompt now decides its own sections). */
    @ColumnInfo(defaultValue = "0") val freeform: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    val isBuiltIn: Boolean get() = builtInKey != null
}
