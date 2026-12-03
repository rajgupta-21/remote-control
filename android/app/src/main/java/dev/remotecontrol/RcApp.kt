package dev.remotecontrol

import android.app.Application
import dev.remotecontrol.state.Store

class RcApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        dev.remotecontrol.service.Watcher.start(this)
    }
}
