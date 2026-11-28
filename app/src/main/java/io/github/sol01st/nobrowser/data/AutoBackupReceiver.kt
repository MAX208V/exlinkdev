package io.github.sol01st.nobrowser.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 自动备份的闹钟落点。
 *
 * 备份要读偏好、写文件、可能还要发 HTTP，属于「不能占着主线程」的活计，
 * 所以走 [goAsync] 把广播的生命周期手动延长，干完再 [PendingResult.finish]。
 */
class AutoBackupReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AutoBackup.ACTION) return
        val app = context.applicationContext
        val pending = goAsync()
        Thread({
            try {
                AutoBackup.runIfDue(app)
            } catch (_: Throwable) {
                // 闹钟里不能崩：崩了系统会认为是应用故障，而且这一轮备份本来就没成
            } finally {
                runCatching { pending.finish() }
            }
        }, "exlink-auto-backup").start()
    }
}
