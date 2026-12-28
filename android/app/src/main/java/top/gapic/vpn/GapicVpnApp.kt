package top.gapic.vpn

import android.app.Application
import top.gapic.vpn.data.ServerRepository
import top.gapic.vpn.data.ServerSyncWorker

class GapicVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ServerRepository.init(this)
        ServerSyncWorker.schedule(this, ServerRepository.getRefreshIntervalMinutes())
    }
}
