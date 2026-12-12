# DriveSync (Android)

An Android app that watches for new phone voice recordings and turns each one into structured notes and action items in Google Drive using Gemini AI.

## Problem & approach

Coaching sessions, 1:1s, and meetings generate valuable insights and action items, yet taking live notes pulls attention away from listening. DriveSync removes capture friction:

1. **Detect:** `RecordingWatcher` and `ScanWorker` detect new recordings in the voice recorder folder or shared imports (`Recordings/DriveSync imports/`).
2. **Transcribe & summarise:** `ProcessQueueWorker` checkpoints every step in `Room`, generates a verbatim transcript with `GeminiNotesEngine` (with rate-limit failover in `FailoverNotesEngine`), and runs prompts from `PromptLibrary` to create structured meeting or coaching notes.
3. **Save to Drive:** `DriveSyncWorker` backs up audio and saves formatted Docs into Drive folders using `https://www.googleapis.com/auth/drive.file` per-file scope (`DriveAuth`). Never overwrites existing files.

## Tech stack

- **UI & Architecture:** Kotlin, Jetpack Compose (Material 3), Room, WorkManager, Robolectric / JUnit tests
- **AI & Storage:** Gemini API, Google Drive REST API (`drive.file` scope)

## Local setup

1. No API keys go in the build. Enter your Gemini API key (and an optional backup key) on the app's settings screen. The app keeps them in its private storage. (`.env.example` only exists because the build's Secrets Gradle Plugin requires it; leave it in place.)
2. Add an Android OAuth client in Google Cloud matching `applicationId` and your debug/release signing SHA-1 for Drive access.
3. Note: `AudioSplitterTest` (`androidTest`) expects a sample `speech.m4a` test clip placed in `app/src/androidTest/assets/` locally (omitted from the public repo).
4. Run unit tests: `./gradlew :app:testDebugUnitTest`
