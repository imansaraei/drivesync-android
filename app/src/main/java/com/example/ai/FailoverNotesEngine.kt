package com.example.ai

import com.example.net.HttpException

/**
 * Uses [backup] (a Gemini key from another Google account, so a separate free-tier quota) once [primary] is
 * rate limited, and stays on it for the rest of the run. Without a backup, the 429 goes to the caller as before.
 */
class FailoverNotesEngine(private val primary: NotesEngine, private val backup: NotesEngine?) : NotesEngine {

    var usingBackup = false
        private set

    override suspend fun transcribe(
        input: AudioInput,
        resumeState: String?,
        saveResumeState: suspend (String?) -> Unit,
    ): String = run { it.transcribe(input, resumeState, saveResumeState) }

    override suspend fun summarize(transcript: String, prompt: String, info: RecordingInfo): MeetingNotes =
        run { it.summarize(transcript, prompt, info) }

    private suspend fun <T> run(block: suspend (NotesEngine) -> T): T {
        if (!usingBackup) {
            try {
                return block(primary)
            } catch (e: HttpException) {
                if (!e.isRateLimited || backup == null) throw e
                usingBackup = true
            }
        }
        // An upload made with the main key isn't visible to the backup key; GeminiNotesEngine re-uploads.
        return block(backup!!)
    }
}
