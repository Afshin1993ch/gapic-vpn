package top.gapic.vpn.vpn

import android.content.Context
import go.Seq
import libv2ray.Libv2ray
import java.util.concurrent.atomic.AtomicBoolean

object XrayCoreEnv {
    private val initialized = AtomicBoolean(false)

    fun ensureInit(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            try {
                val appCtx = context.applicationContext
                Seq.setContext(appCtx)
                Libv2ray.initCoreEnv(appCtx.filesDir.absolutePath, "")
            } catch (e: Exception) {
                initialized.set(false)
                throw e
            }
        }
    }

    fun getCoreVersion(context: Context): String {
        return try {
            ensureInit(context)
            Libv2ray.checkVersionX()
        } catch (_: Exception) {
            "Xray-core"
        }
    }
}
