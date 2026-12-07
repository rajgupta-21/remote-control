package dev.remotecontrol

import android.app.Application
import dev.remotecontrol.state.Store

class RcApp : Application() {
    override fun onCreate() {
        super.onCreate()
        dev.remotecontrol.data.CrashLog.install(this)
        Store.init(this)
        dev.remotecontrol.service.Watcher.start(this)
    }
}
