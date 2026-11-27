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
    private const val KEY_ISLAND_GLOW = "notice_island_glow"
    private const val KEY_NOTICE_SEQ = "notice_seq"
    private const val KEY_AUTO_CLEAR = "notice_auto_clear"

    /** 默认 5 秒：看一眼的时间，又不至于一直挂在状态栏。 */
    private const val DEFAULT_AUTO_CLEAR = 5

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 通知样式，默认「无」——不加通知，保持原来的气泡行为。 */
    fun style(ctx: Context): NoticeStyle = NoticeStyle.of(sp(ctx).getString(KEY_STYLE, null))

    fun setStyle(ctx: Context, value: NoticeStyle) {
        sp(ctx).edit().putString(KEY_STYLE, value.key).commit()
    }

    /** 超级岛外发光。默认关。 */
    fun islandGlow(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_ISLAND_GLOW, false)

    fun setIslandGlow(ctx: Context, value: Boolean) {
        sp(ctx).edit().putBoolean(KEY_ISLAND_GLOW, value).commit()
    }

    /** 自动清除通知的秒数，0 表示不自动清除。三个样式共用一个值。 */
    fun autoClearSeconds(ctx: Context): Int = sp(ctx).getInt(KEY_AUTO_CLEAR, DEFAULT_AUTO_CLEAR)

    fun setAutoClearSeconds(ctx: Context, value: Int) {
        sp(ctx).edit().putInt(KEY_AUTO_CLEAR, value).commit()
    }

    /**
     * 通知 id / 岛任务 id 的自增序号，落到磁盘。
     *
     * 为什么必须持久化：小米对同一个 notification id 的通知，一旦被用户滑掉，
     * 后续 notify 只当内容更新，不再浮出岛。序号只放内存的话，进程一重启就归零，
     * 新装的用户第一条通知很可能正好撞上被滑掉的那个 id，表现就是「怎么都不弹」。
     */
    fun nextSeq(ctx: Context): Int {
        val prefs = sp(ctx)
        val next = (prefs.getInt(KEY_NOTICE_SEQ, 0) + 1) % 500
        prefs.edit().putInt(KEY_NOTICE_SEQ, next).commit()
        return if (next == 0) 1 else next
    }
}
