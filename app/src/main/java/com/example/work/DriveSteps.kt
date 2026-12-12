package com.example.work

import android.content.Context
import android.net.Uri
import com.example.ai.Attempts
import com.example.ai.MeetingNotes
import com.example.ai.NoteMeta
import com.example.ai.NoteNames
import com.example.ai.RecordingInfo
import com.example.data.AppSettings
import com.example.data.db.AppDatabase
import com.example.data.db.FolderDao
import com.example.data.db.RecordingDao
import com.example.data.db.SummaryDao
import com.example.data.drive.DriveAuth
import com.example.data.drive.DriveClient
import com.example.data.drive.DriveFolders
import com.example.data.media.RecordingStore
import com.example.data.model.RecordingStatus
import com.example.data.model.Recording
import com.example.data.model.Summary

/**
 * Writing transcripts and summaries to the phone and to Drive, shared by the processing and Drive-sync
 * workers. Each step saves its result immediately. Files are only ever created or updated in place
 * (e.g. to add the audio link), never deleted.
 */
object DriveSteps {

    fun info(r: Recording) = RecordingInfo(r.displayName, r.dateAddedSec * 1000, r.durationMs)

    fun transcriptMarkdown(r: Recording): String = buildString {
        appendLine("# ${NoteNames.transcript(r.displayName, r.transcriptRun)}")
        appendLine()
        appendLine(
            "**Recorded:** ${MeetingNotes.formatDate(r.dateAddedSec * 1000)} · " +
                "**Length:** ${MeetingNotes.formatDuration(r.durationMs)} · **File:** ${r.displayName}"
        )
        if (r.transcriptEngine == Recording.ENGINE_GEMINI_APP) {
            appendLine()
            appendLine("**Transcribed with:** the Gemini app (pasted)")
        }
        if (r.transcriptEngine == Recording.ENGINE_GROQ) {
            appendLine()
            appendLine("**Transcribed with:** Groq Whisper (fallback, no speaker labels)")
        }
        r.audioUrl?.let {
            appendLine()
            appendLine("**In Drive:** [Recording]($it)")
        }
        appendLine()
        appendLine(r.transcript.orEmpty().trim())
    }

    fun summaryMeta(r: Recording, s: Summary) = NoteMeta(
        fileName = r.displayName,
        recordedAtMs = r.dateAddedSec * 1000,
        durationMs = r.durationMs,
        audioUrl = r.audioUrl,
        titlePrefix = Attempts.prefix(s.run),
        promptName = s.promptName,
        transcriptUrl = r.transcriptDocUrl,
    )

    /** "2nd try - Voice 001 - Meeting notes — Budget review": the file name plus the AI's title. */
    fun summaryDocTitle(r: Recording, s: Summary, notes: MeetingNotes) =
        "${NoteNames.summary(r.displayName, s.promptName, s.run)} — ${notes.title}"

    /** Signs in silently. Throws DriveConsentRequiredException if UI is needed. Folders are created on first use. */
    suspend fun connect(context: Context): Pair<DriveClient, DriveFolders> {
        val client = DriveClient(DriveAuth.accessToken(context))
        return client to DriveFolders(client)
    }

    /** "Voice 001 - Transcript.md" in Documents/VoiceNotes. */
    fun writeLocalTranscript(context: Context, r: Recording): Recording {
        if (r.transcript == null) return r
        val uri = RecordingStore.writeNotes(
            context, NoteNames.transcript(r.displayName, r.transcriptRun) + ".md", transcriptMarkdown(r), r.transcriptUri?.let(Uri::parse)
        )
        return r.copy(transcriptUri = uri.toString())
    }

    /** "Voice 001 - Meeting notes.md", or "2nd try - …" for a re-run of the same prompt. */
    fun writeLocalSummary(context: Context, r: Recording, s: Summary): Summary {
        val notes = MeetingNotes.fromJson(s.notesJson ?: return s)
        val uri = RecordingStore.writeNotes(
            context,
            NoteNames.summary(r.displayName, s.promptName, s.run) + ".md",
            notes.toMarkdown(summaryMeta(r, s)),
            s.localNotesUri?.let(Uri::parse),
        )
        return s.copy(localNotesUri = uri.toString())
    }

    /** New transcript Docs go to DriveSync/Transcriptions. */
    suspend fun pushTranscriptDoc(dao: RecordingDao, client: DriveClient, folders: DriveFolders, r: Recording): Recording {
        if (r.transcript == null) return r
        val doc = client.upsertTranscriptDoc(
            { folders.transcriptions() }, r.mediaId, NoteNames.transcript(r.displayName, r.transcriptRun), transcriptMarkdown(r),
            r.transcriptDocId, r.transcriptRun,
        )
        return r.copy(transcriptDocId = doc.id, transcriptDocUrl = doc.webViewLink ?: r.transcriptDocUrl)
            .let { dao.save(it) }
    }

    /**
     * Copies the current transcript into each of the recording's folders (DriveSync/<folder>). A folder that already
     * has a copy of this run is skipped. With [refresh] (e.g. to add the audio link) only existing copies of this run
     * are updated and nothing is created: creating is the docs run's job alone, so two runs never both create one.
     * Earlier runs' copies stay.
     */
    suspend fun pushFolderCopies(fdao: FolderDao, client: DriveClient, folders: DriveFolders, r: Recording, refresh: Boolean = false) {
        if (r.transcript == null || r.status != RecordingStatus.DONE) return
        for (link in fdao.assignedTo(r.mediaId)) {
            val isCurrent = link.copiedRun == r.transcriptRun
            if (refresh) { if (!isCurrent || link.docId == null) continue } else if (isCurrent) continue
            val folder = fdao.get(link.folderId) ?: continue
            val doc = client.upsertFolderCopyDoc(
                { folders.user(folder.name) }, r.mediaId, folder.id, r.transcriptRun,
                NoteNames.transcript(r.displayName, r.transcriptRun), transcriptMarkdown(r), link.docId.takeIf { isCurrent },
            )
            fdao.setCopied(r.mediaId, folder.id, r.transcriptRun, doc.id, doc.webViewLink ?: link.docUrl.takeIf { isCurrent })
        }
    }

    /** New summary Docs go to DriveSync/Prompted/<prompt name>. */
    suspend fun pushSummaryDoc(
        context: Context, sdao: SummaryDao, client: DriveClient, folders: DriveFolders, r: Recording, s: Summary,
    ): Summary {
        val notes = MeetingNotes.fromJson(s.notesJson ?: return s)
        val doc = client.upsertSummaryDoc(
            { folders.prompted(s.promptName) }, r.mediaId, s.id, summaryDocTitle(r, s, notes), notes.toMarkdown(summaryMeta(r, s)), s.docId
        )
        val backupPending = AppSettings.get(context).current.backupAudio && r.audioUrl == null
        return s.copy(docId = doc.id, docUrl = doc.webViewLink ?: s.docUrl, docNeedsAudioLink = backupPending, error = null)
            .also { sdao.update(it) }
    }

    /**
     * Uploads the original audio to DriveSync/Master Files, then adds its link to the transcript and its folder copies
     * (here) and to every summary Doc
     * (flagged for the Drive-sync worker).
     */
    suspend fun pushAudio(
        context: Context, dao: RecordingDao, sdao: SummaryDao, client: DriveClient, folders: DriveFolders, r: Recording,
    ): Recording {
        val audio = RecordingStore.find(context, r.mediaId) ?: return r
        // A recording still being written would be backed up half-finished; the next run gets it.
        if (!RecordingStore.isStable(context, r.mediaId)) return r
        val file = client.uploadAudio(
            context.contentResolver, audio.uri, { folders.masterFiles() }, r.mediaId, r.displayName, audio.mimeType, audio.sizeBytes
        )
        // Only the audio columns: transcription may be updating this row at the same time.
        dao.setAudio(r.mediaId, file.id, file.webViewLink)
        sdao.markNeedsAudioLink(r.mediaId)
        var updated = dao.get(r.mediaId) ?: return r
        if (updated.transcript != null && updated.status == RecordingStatus.DONE) {
            updated = dao.save(writeLocalTranscript(context, updated))
            if (updated.transcriptDocId != null) updated = pushTranscriptDoc(dao, client, folders, updated)
            pushFolderCopies(AppDatabase.getDatabase(context).folderDao(), client, folders, updated, refresh = true)
        }
        return updated
    }
}
