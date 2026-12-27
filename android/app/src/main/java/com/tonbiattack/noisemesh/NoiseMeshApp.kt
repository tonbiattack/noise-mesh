package com.tonbiattack.noisemesh

import android.app.Application
import com.tonbiattack.noisemesh.sync.SyncManager

class NoiseMeshApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SyncManager.initialize(this)
    }
}
