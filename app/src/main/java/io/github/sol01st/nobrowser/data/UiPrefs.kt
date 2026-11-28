package io.github.sol01st.nobrowser.data

import android.content.Context

/**
 * 界面类的小偏好（只影响模块 App 自己，不参与 Xposed 侧的规则判定）。
 * 规则相关的东西都在 RuleStore 里，别混进来。
 */
object UiPrefs {

    private const val FILE = "nxb_ui"
    private const val KEY_LOG_AUTO_REFRESH = "log_auto_refresh"
    private const val KEY_LOGGING = "logging_enabled"

    /** 模块日志页是否自动刷新，默认开启。 */
    fun autoRefresh(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOG_AUTO_REFRESH, true)

    /** 同步落盘：页面可能马上被销毁，apply() 有丢写风险。 */
    fun setAutoRefresh(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOG_AUTO_REFRESH, value)
            .commit()
    }

    /** 日志总开关：关掉后宿主进程不再写判定日志，App 侧也停止自动刷新。默认开启。 */
    fun logging(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOGGING, true)

    fun setLogging(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOGGING, value)
            .putBoolean(KEY_LOG_AUTO_REFRESH, value)
            .commit()
    }

    private const val KEY_HIDE_RECENTS = "hide_recents"

    /**
     * 隐藏后台卡片：让本应用不出现在最近任务里（进程照常跑，只是不在多任务界面露脸）。
     * 只影响模块 App 自己，和规则无关。
     */
    fun hideRecents(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_RECENTS, false)

    fun setHideRecents(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDE_RECENTS, value)
            .commit()
    }

    private const val KEY_BUBBLE_ON = "bubble_overlay"
    private const val KEY_BUBBLE_Y = "bubble_overlay_y"

    /** 复制气泡（自绘悬浮窗）开关，默认关闭：要用户先去授予悬浮窗权限。 */
    fun bubbleOverlay(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_BUBBLE_ON, false)

    fun setBubbleOverlay(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BUBBLE_ON, value)
            .commit()
    }

    /** 气泡上次被拖到的 Y 像素；-1 表示没拖过，用默认位置。 */
    fun bubbleY(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_BUBBLE_Y, -1)

    fun setBubbleY(context: Context, y: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_BUBBLE_Y, y)
            .commit()
    }

    private const val KEY_SORT_PRECISION = "dispatch_sort_precision"
    private const val KEY_SORT_ENABLED = "dispatch_sort_enabled"
    private const val KEY_SORT_NAME = "dispatch_sort_name"

    /**
     * 规则页「整理」用的排序维度。
     *
     * 记下来不只是为了弹窗回显：新增规则要按同一套顺序插到它该在的位置，
     * 否则整理成拼音序之后再加一条，它又跑到第一行去了。
     *
     * 默认只开「按名称」：列表天然是整齐的拼音序，新加的规则也自动落到
     * 拼音对应的位置，不需要用户先手动整理一次。
     */
    fun dispatchSort(context: Context): DispatchSort {
        val sp = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return DispatchSort(
            precision = sp.getBoolean(KEY_SORT_PRECISION, false),
            enabled = sp.getBoolean(KEY_SORT_ENABLED, false),
            name = sp.getBoolean(KEY_SORT_NAME, true),
        )
    }

    fun setDispatchSort(context: Context, sort: DispatchSort) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SORT_PRECISION, sort.precision)
            .putBoolean(KEY_SORT_ENABLED, sort.enabled)
            .putBoolean(KEY_SORT_NAME, sort.name)
            .commit()
    }
}

/** 规则页整理用过的排序维度，见 [UiPrefs.dispatchSort]。 */
data class DispatchSort(
    val precision: Boolean,
    val enabled: Boolean,
    val name: Boolean,
) {
    /** 一个维度都没有时无法比较，新增规则只能插在最前面。 */
    val empty: Boolean get() = !precision && !enabled && !name
}
