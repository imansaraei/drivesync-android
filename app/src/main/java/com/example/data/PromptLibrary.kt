package com.example.data

import android.content.Context
import com.example.ai.GeminiNotesEngine
import com.example.data.db.AppDatabase
import com.example.data.db.PromptDao
import com.example.data.model.Prompt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The prompt library: built-in templates plus the user's own prompts, and the default choice. */
class PromptLibrary(
    private val dao: PromptDao,
    private val settings: AppSettings,
) {
    val prompts: Flow<List<Prompt>> = dao.observeAll()

    /** Inserts/refreshes built-in templates and moves a legacy single custom prompt into the library. */
    suspend fun ensureSeeded() = seedLock.withLock {
        BUILT_INS.forEach { b ->
            val existing = dao.getBuiltIn(b.key)
            if (existing == null) {
                dao.insert(Prompt(name = b.name, text = b.text, builtInKey = b.key))
            } else if (existing.name != b.name || existing.text != b.text) {
                dao.update(existing.copy(name = b.name, text = b.text))
            }
        }
        settings.takeLegacyCustomPrompt()?.let { legacy ->
            val id = dao.insert(Prompt(name = "My prompt", text = legacy))
            settings.setDefaultPromptId(id)
        }
    }

    /** The prompt to use: [preferredId] if it still exists, else the default, else the built-in meeting template. */
    suspend fun resolve(preferredId: Long? = null): Prompt {
        ensureSeeded()
        preferredId?.let { id -> dao.get(id)?.let { return it } }
        settings.current.defaultPromptId?.let { id -> dao.get(id)?.let { return it } }
        return dao.getBuiltIn(KEY_MEETING)!!
    }

    suspend fun defaultPrompt(): Prompt = resolve(null)

    suspend fun save(prompt: Prompt): Long {
        require(!prompt.isBuiltIn) { "Built-in templates are read-only" }
        val clean = prompt.copy(name = prompt.name.trim().ifBlank { "Untitled prompt" }, text = prompt.text.trim())
        return if (clean.id == 0L) dao.insert(clean) else clean.id.also { dao.update(clean) }
    }

    suspend fun delete(prompt: Prompt) {
        require(!prompt.isBuiltIn) { "Built-in templates can't be deleted" }
        dao.delete(prompt)
        if (settings.current.defaultPromptId == prompt.id) settings.setDefaultPromptId(null)
    }

    fun setDefault(id: Long) = settings.setDefaultPromptId(id)

    private data class BuiltIn(val key: String, val name: String, val text: String)

    companion object {
        private val seedLock = Mutex()

        const val KEY_MEETING = "meeting"

        private const val LANGUAGE_RULE =
            "Write in the main language of the conversation. Keep names and technical terms as they were said."

        private val BUILT_INS = listOf(
            BuiltIn(KEY_MEETING, "Meeting notes", GeminiNotesEngine.DEFAULT_PROMPT),
            BuiltIn(
                "memo", "Quick voice memo",
                """
                The transcript below is a personal voice memo: usually one person thinking out loud. Write notes with these sections:

                ## Main idea
                1-3 sentences capturing the core thought.

                ## Ideas
                A bullet list of each distinct idea, cleaned up into a clear sentence.

                ## To do
                A checklist (- [ ] ...) of things the speaker says they need to do, with deadlines if stated. Leave this section out if there are none.

                $LANGUAGE_RULE
                """.trimIndent()
            ),
            BuiltIn(
                "lecture", "Lecture / talk",
                """
                The transcript below is of a lecture, talk or presentation. Write study notes with these sections:

                ## Summary
                3-6 sentences on the main thesis and how the argument develops.

                ## Key concepts
                The key concepts, definitions and examples, one bullet each, in the order presented.

                ## Takeaways
                The most important conclusions stated by the speaker.

                ## Assignments and follow-ups
                Readings, assignments, deadlines or follow-ups mentioned. Leave this section out if there are none. Do not invent tasks.

                $LANGUAGE_RULE
                """.trimIndent()
            ),
        )

        @Volatile
        private var INSTANCE: PromptLibrary? = null

        fun get(context: Context): PromptLibrary = INSTANCE ?: synchronized(this) {
            INSTANCE ?: PromptLibrary(
                AppDatabase.getDatabase(context).promptDao(),
                AppSettings.get(context),
            ).also { INSTANCE = it }
        }
    }
}
