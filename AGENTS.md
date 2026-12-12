# DriveSync (Voice Notes) — guide for agents

An Android app for one user (Iman). It finds new phone recordings, transcribes them with Gemini (free tier),
runs the user's prompts on the transcript, and saves everything on the phone and in Google Drive.
Kotlin, Jetpack Compose (Material3), Room, WorkManager. Code lives in `app/src/main/java/com/example/`.

## Pipeline

1. `work/RecordingWatcher` + `ScanWorker`: a MediaStore content trigger and a periodic scan find audio in the
   chosen folder (`AppSettings.recordingsPath`, default `Recordings/Voice Recorder/`) and in
   `Recordings/DriveSync imports/` (files shared to the app). New rows go into the `recordings` table.
2. `work/ProcessQueueWorker`: the database is the queue. It drains two queues one item at a time:
   - transcription: audio → verbatim transcript (`Recording.transcript`), done once per recording;
   - summaries: transcript + a library prompt → notes (`summaries` table), re-runnable at any time.
   Every stage checkpoints (`engineState`, saved files, Doc ids), so a stopped job resumes.
3. After a transcript: if "Summarize automatically" is on, the default prompt runs. Otherwise the user gets
   "Your transcription is ready", which opens the "Prompts and folders" dialog. Both choices are optional:
   - prompts: notes go to `DriveSync/Prompted/<prompt name>/`;
   - folders (user-made, `folders` table, managed in the app): each gets a copy of the transcript Doc in
     `DriveSync/<folder>/` (`recording_folders`, `DriveSteps.pushFolderCopies`). The original stays in
     `Transcriptions`. Removing a folder or an assignment never deletes anything in Drive.
4. `work/DriveSyncWorker` + `DriveSteps`: uploads Docs and audio. New files go to
   `DriveSync/Transcriptions`, `DriveSync/Prompted/<prompt name>/` and `DriveSync/Master Files` (audio).
   Files made before this layout stay where they are; only new files use it.
   Audio uploads as soon as the recording is found and finished being written (any network), in parallel
   with transcription. So recording rows have several writers: use `RecordingDao.save` (keeps the audio and
   Urgent links), `setAudio` and `setUrgentFolder`, never a plain `update` with an older copy of the row.
5. "Urgent" (recording screen, or the button on stuck/failed notifications): `UrgentWorker` fills
   `DriveSync/Urgent/<yyyy-MM-dd HH-mm name>/` with the audio (split by `AudioSplitter` into parts under 100 MB,
   the Gemini app's limit) and an "Open me first" Doc with the Gemini link, steps and transcription prompt, for
   transcribing by hand. The app's own transcription carries on.
6. `StuckCheckWorker` (every 15 min) notifies about recordings with no progress for 30 min. A final failure
   notifies too. Both notifications have a Retry button (`NotificationActionReceiver` → `RecordingActions`).

## Product rules (from the user)

- **Never overwrite or delete the user's files.** A re-run makes a new file with an attempt prefix:
  "Voice 001 - Meeting notes", then "2nd try - Voice 001 - Meeting notes" (`ai/NotesEngine.kt`: `NoteNames`,
  `Attempts`). Transcripts follow the same rule (`transcriptRun`, "Transcribe again").
- **The prompt decides the output format.** The app imposes no fixed sections; it only asks for a `# Title` line.
- **Transcription rules** (Persian and English, verbatim, speaker labels) live in
  `GeminiNotesEngine.TRANSCRIPTION_PROMPT` and are shown read-only in the prompt library.
- **It must stay free.** No billing on the Gemini key. On a 429 the engine first tries `FALLBACK_MODEL`
  (flash-lite), then `FailoverNotesEngine` switches to the optional backup key (from another Google account)
  for the rest of the run. If everything is limited, items stay queued without using up their attempts.
- Groq Whisper was tried and removed (poor Farsi). `Recording.ENGINE_GROQ` only labels old transcripts.
- The `brainSyncedAtMs`/`brainRequestedAtMs` columns belong to a retired integration and stay unused.

## Changing the database

Room, `data/db/AppDatabase.kt`. To add a column: bump `version`, write `MIGRATION_n_n+1`, and append it to
`ALL_MIGRATIONS`. The migration tests build from that list. Never use destructive migration: the user's
phone holds the only copy of the queue and Doc ids.

## Build, test, deliver

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

- The user installs the **debug** APK by hand. Copy `app/build/outputs/apk/debug/app-debug.apk` to
  `VoiceNotes-debug.apk` at the repo root and send that file.
- Prefer the APK from GitHub Actions (`.github/workflows/build-apk.yml`, every push to `main`). Each build is
  published as a Release (`build-<run number>`) with the plain APK; the user installs from
  `https://github.com/imansaraei/drivesync-android/releases/latest` on the phone. `gh release download` also works. CI restores the signing key from the
  `DEBUG_KEYSTORE_BASE64` secret and fails unless the APK carries the phone's certificate.
- A local build needs `debug.keystore` at the repo root (gitignored, only on Iman's Mac). For `AudioSplitterTest`
  (androidTest), put a short `speech.m4a` in `app/src/androidTest/assets/` (not in the repo). An APK signed with
  another key won't install over the phone's copy; uninstalling to get around it wipes the app's data.
- Package id: `com.aistudio.drivesync.kxvqpw`. minSdk 29, targetSdk 36.
- Unit tests are Robolectric (`app/src/test`). Add a small test for non-trivial logic.
- Build from the current tree, after reading `git log`. Other sessions also change this app.

### Trying it on the emulator

- AVD `Medium_Phone`. adb: `~/Library/Android/sdk/platform-tools/adb`.
- Add `</dev/null` to adb commands run from scripts, or adb swallows stdin.
- To set test keys, force-stop the app and edit `shared_prefs/voice_notes_settings.xml` through `run-as`.
  Typing into the key fields with adb is unreliable. A force-stop also clears the app's notifications.
- To open a recording: `am start -n <package>/com.example.MainActivity --el open_recording <mediaId>`.

## Secrets: keep out of git

These are all gitignored. Keep it that way:
- `firebase-applet-config.json`, `.env`;
- `*.jks`, `*.keystore`, `keystore-credentials.txt`, `local.properties`, `backup/`.

This repo is public: never commit keys, recordings or transcripts.

Users enter their Gemini keys in the app; the keys are stored only in the app's private SharedPreferences.

## Phone notes

- The main phone is a Samsung. On Xiaomi phones the built-in Recorder saves to `Android/data/...`, which no
  other app can read on Android 11+. The user switched to a recorder that saves to a public folder
  (Fossify Voice Recorder). Share → DriveSync is the manual path.
- Background work needs battery set to "Unrestricted" (Samsung), or Autostart plus "No restrictions" (Xiaomi).
