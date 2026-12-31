package com.safin.sidekick

import android.app.Application
import com.safin.sidekick.data.SideKickDatabase
import com.safin.sidekick.data.SideKickPreferences
import com.safin.sidekick.sync.LanSyncClient

class SideKickApp : Application() {
    lateinit var prefs: SideKickPreferences
        private set
    lateinit var db: SideKickDatabase
        private set
    lateinit var syncClient: LanSyncClient
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = SideKickPreferences(this)
        db = SideKickDatabase.get(this)
        syncClient = LanSyncClient(this, prefs, db.dao())
        syncClient.start()
    }
}
