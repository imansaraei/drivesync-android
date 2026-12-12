package com.example

import android.app.Application
import com.example.data.AppSettings
import com.example.work.Notifier
import com.example.work.RecordingWatcher

class DriveSyncApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        // Idempotent (KEEP policies): makes sure the trigger + hourly scan exist after updates or data clears.
        if (AppSettings.get(this).current.enabled) RecordingWatcher.start(this, scanImmediately = false)
    }
}
