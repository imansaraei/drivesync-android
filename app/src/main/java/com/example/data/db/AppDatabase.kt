package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.Folder
import com.example.data.model.NoteVersion
import com.example.data.model.Prompt
import com.example.data.model.Recording
import com.example.data.model.RecordingFolder
import com.example.data.model.Summary

@Database(
    entities = [Recording::class, Prompt::class, NoteVersion::class, Summary::class, Folder::class, RecordingFolder::class],
    version = 10,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao
    abstract fun promptDao(): PromptDao
    abstract fun noteVersionDao(): NoteVersionDao
    abstract fun summaryDao(): SummaryDao
    abstract fun folderDao(): FolderDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /** v3: prompt library, plus which prompt each recording used. Keeps existing recordings. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `docNeedsRefresh` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `promptId` INTEGER")
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `promptName` TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `prompts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `text` TEXT NOT NULL, `builtInKey` TEXT, `createdAtMs` INTEGER NOT NULL)"
                )
            }
        }

        /** v4: free-format prompts, numbered attempts, and kept earlier versions of reprocessed notes. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `prompts` ADD COLUMN `freeform` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `attempt` INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `note_versions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`mediaId` INTEGER NOT NULL, `attempt` INTEGER NOT NULL, `promptName` TEXT, `title` TEXT, " +
                        "`summary` TEXT, `notesJson` TEXT, `localNotesUri` TEXT, `docId` TEXT, `docUrl` TEXT, " +
                        "`createdAtMs` INTEGER NOT NULL)"
                )
            }
        }

        /**
         * v5: transcripts are stored separately and every prompt run is a row in `summaries`.
         * Existing notes (current ones and kept earlier versions) are copied into `summaries` so they keep
         * showing up; their files and Docs are untouched. Old tables/columns are left in place.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `transcript` TEXT")
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `transcriptUri` TEXT")
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `transcriptDocId` TEXT")
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `transcriptDocUrl` TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `summaries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`mediaId` INTEGER NOT NULL, `promptId` INTEGER, `promptName` TEXT NOT NULL, `run` INTEGER NOT NULL, " +
                        "`status` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `error` TEXT, `title` TEXT, `preview` TEXT, " +
                        "`notesJson` TEXT, `localNotesUri` TEXT, `docId` TEXT, `docUrl` TEXT, " +
                        "`docNeedsAudioLink` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL)"
                )
                val columns = "mediaId, promptId, promptName, run, status, attempts, error, title, preview, notesJson, " +
                    "localNotesUri, docId, docUrl, docNeedsAudioLink, createdAtMs, updatedAtMs"
                // Earlier versions kept by "Reprocess".
                db.execSQL(
                    "INSERT INTO summaries ($columns) SELECT mediaId, NULL, COALESCE(promptName, 'Meeting notes'), " +
                        "attempt, 'DONE', 0, NULL, title, summary, notesJson, localNotesUri, docId, docUrl, 0, " +
                        "createdAtMs, createdAtMs FROM note_versions"
                )
                // Each recording's current notes.
                db.execSQL(
                    "INSERT INTO summaries ($columns) SELECT mediaId, promptId, COALESCE(promptName, 'Meeting notes'), " +
                        "attempt, 'DONE', 0, NULL, title, summary, notesJson, localNotesUri, docId, docUrl, " +
                        "docNeedsAudioLink, updatedAtMs, updatedAtMs FROM recordings WHERE notesJson IS NOT NULL"
                )
                // A reprocess that hadn't finished: keep the chosen prompt as a job that runs after transcription.
                db.execSQL(
                    "INSERT INTO summaries ($columns) SELECT mediaId, promptId, COALESCE(promptName, 'Meeting notes'), " +
                        "attempt, 'PENDING', 0, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 0, updatedAtMs, updatedAtMs " +
                        "FROM recordings WHERE notesJson IS NULL AND promptId IS NOT NULL"
                )
            }
        }

        /** v6: remembers which transcripts were sent to the (since retired) Second Brain server. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `brainSyncedAtMs` INTEGER")
            }
        }

        /** v7: older transcripts picked by hand for the (since retired) Second Brain. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `brainRequestedAtMs` INTEGER")
            }
        }

        /** v8: which service transcribed a recording (Gemini, or the Groq Whisper fallback). */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `transcriptEngine` TEXT")
            }
        }

        /** v9: numbered transcripts, so "Transcribe again" makes a new file instead of overwriting. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `transcriptRun` INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** v10: user folders (transcript copies in DriveSync/<folder>) and the Urgent folder link. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recording_folders` (`mediaId` INTEGER NOT NULL, `folderId` INTEGER NOT NULL, " +
                        "`copiedRun` INTEGER NOT NULL, `docId` TEXT, `docUrl` TEXT, PRIMARY KEY(`mediaId`, `folderId`))"
                )
                db.execSQL("ALTER TABLE `recordings` ADD COLUMN `urgentFolderUrl` TEXT")
            }
        }

        /** Every upgrade step, in order; used by the app and by the migration tests. */
        val ALL_MIGRATIONS: Array<Migration>
            get() = arrayOf(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "drive_sync.db"
                ).addMigrations(*ALL_MIGRATIONS)
                    // v1 held the old folder-sync tables, which are not carried over.
                    .fallbackToDestructiveMigrationFrom(true, 1)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
