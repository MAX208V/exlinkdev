package io.github.sol01st.nobrowser.data

import android.content.Context
import io.github.sol01st.nobrowser.data.notice.NoticeStyle

/**
 * 通知相关的偏好。跟 [UiPrefs] 共用同一个文件，免得再多一个 SharedPreferences。
 *
 * 所有写入都用 commit()：气泡/通知这一类操作可能紧接着进程就被回收，apply() 有丢写风险。
 */
object NoticePrefs {

    private const val FILE = "nxb_ui"

    private const val KEY_STYLE = "notice_style"
    private const val KEY_ISLAND_BYPASS = "notice_island_bypass"
    private const val KEY_ISLAND_GLOW = "notice_island_glow"
    private const val KEY_ISLAND_BLOCK_MS = "notice_island_block_ms"

    /** 断网进行中的标记。进程在窗口内被杀时，下次启动靠它把 XMSF 的网络放回来。 */
    private const val KEY_BLOCK_UID = "notice_block_uid"
    private const val KEY_BLOCK_AT = "notice_block_at"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 通知样式，默认「无」——不加通知，保持原来的气泡行为。 */
    fun style(ctx: Context): NoticeStyle = NoticeStyle.of(sp(ctx).getString(KEY_STYLE, null))

    fun setStyle(ctx: Context, value: NoticeStyle) {
        sp(ctx).edit().putString(KEY_STYLE, value.key).commit()
    }

    /** 绕过超级岛系统签名验证限制（需要 Shizuku）。默认关。 */
    fun islandBypass(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_ISLAND_BYPASS, false)

    fun setIslandBypass(ctx: Context, value: Boolean) {
        sp(ctx).edit().putBoolean(KEY_ISLAND_BYPASS, value).commit()
    }

    /** 超级岛外发光。默认关。 */
    fun islandGlow(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_ISLAND_GLOW, false)

    fun setIslandGlow(ctx: Context, value: Boolean) {
        sp(ctx).edit().putBoolean(KEY_ISLAND_GLOW, value).commit()
    }

    /** 断网窗口时长（毫秒），默认 100。 */
    fun islandBlockMs(ctx: Context): Int = sp(ctx).getInt(KEY_ISLAND_BLOCK_MS, 100)

    fun setIslandBlockMs(ctx: Context, value: Int) {
        sp(ctx).edit().putInt(KEY_ISLAND_BLOCK_MS, value.coerceIn(50, 500)).commit()
    }

    fun blockedUid(ctx: Context): Int = sp(ctx).getInt(KEY_BLOCK_UID, 0)

    fun blockedAt(ctx: Context): Long = sp(ctx).getLong(KEY_BLOCK_AT, 0L)

    fun markBlocked(ctx: Context, uid: Int) {
        sp(ctx).edit()
            .putInt(KEY_BLOCK_UID, uid)
            .putLong(KEY_BLOCK_AT, System.currentTimeMillis())
            .commit()
    }

    fun clearBlocked(ctx: Context) {
        sp(ctx).edit()
            .putInt(KEY_BLOCK_UID, 0)
            .putLong(KEY_BLOCK_AT, 0L)
            .commit()
    }
}
