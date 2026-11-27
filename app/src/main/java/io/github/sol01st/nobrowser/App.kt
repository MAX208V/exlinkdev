package io.github.sol01st.nobrowser

import android.app.Application
import io.github.sol01st.nobrowser.data.NoticePrefs
import io.github.sol01st.nobrowser.data.XposedConnection
import io.github.sol01st.nobrowser.data.notice.ShizukuBridge

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 尽早注册：框架的 binder 通过 XposedProvider 送进来，注册晚了会错过绑定，
        // 之后作用域读写与配置下发都会退回需要 root 的老通道。
        XposedConnection.init()
        recoverLeakedFirewall()
    }

    /**
     * 兜底恢复：上一次绕过超级岛限制时，如果在断网的那 100ms 里进程被杀掉了，
     * com.xiaomi.xmsf 会一直断着网（推送全废）。这里在启动时补一刀。
     *
     * 只处理超过 5 秒还没清掉的标记——正常流程里 publish() 的 finally 一定会清，
     * 留到这里的都是异常退出的残局。
     */
    private fun recoverLeakedFirewall() {
        val uid = NoticePrefs.blockedUid(this)
        if (uid <= 0) return
        val at = NoticePrefs.blockedAt(this)
        if (System.currentTimeMillis() - at < 5_000L) return
        if (ShizukuBridge.ready()) ShizukuBridge.restore(uid)
        NoticePrefs.clearBlocked(this)
    }
}
