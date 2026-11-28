package io.github.sol01st.nobrowser.data

import android.content.Context

/**
 * 最近一次备份的结果（本地 / 云端各一条）。
 *
 * 只为了在页面上显示「上次什么时候备份的、成不成」，所以单独一个偏好文件，
 * 不参与 [FullBackup] 快照 —— 换机之后这些时间戳本来就不该跟着走。
 */
object BackupStatus {

    private const val FILE = "nxb_backup_status"
    private const val KEY_LOCAL_TIME = "local_time"
    private const val KEY_LOCAL_MSG = "local_msg"
    private const val KEY_CLOUD_TIME = "cloud_time"
    private const val KEY_CLOUD_MSG = "cloud_msg"

    /** [message] 为空表示成功，否则是失败原因。 */
    data class Entry(val time: Long, val message: String) {
        val ok: Boolean get() = message.isEmpty()
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun read(ctx: Context, timeKey: String, msgKey: String): Entry? {
        val p = sp(ctx)
        val time = p.getLong(timeKey, 0L)
        if (time <= 0L) return null
        return Entry(time, p.getString(msgKey, "") ?: "")
    }

    fun local(ctx: Context): Entry? = read(ctx, KEY_LOCAL_TIME, KEY_LOCAL_MSG)

    fun cloud(ctx: Context): Entry? = read(ctx, KEY_CLOUD_TIME, KEY_CLOUD_MSG)

    fun recordLocal(ctx: Context, time: Long, message: String = "") {
        sp(ctx).edit().putLong(KEY_LOCAL_TIME, time).putString(KEY_LOCAL_MSG, message).commit()
    }

    fun recordCloud(ctx: Context, time: Long, message: String = "") {
        sp(ctx).edit().putLong(KEY_CLOUD_TIME, time).putString(KEY_CLOUD_MSG, message).commit()
    }
}
