package io.github.sol01st.nobrowser.hook

import android.content.Context
import android.net.Uri
import android.os.Bundle
import io.github.sol01st.nobrowser.core.Constants

/**
 * 宿主进程 → 模块 App 的日志回传通道。
 *
 * 以前日志页是让 App 用 root 读 logcat，不授权 root 就什么都看不到。
 * 现在 hook 侧把判定日志通过 provider 推给 App 写进私有文件，日志页直接读它，
 * 不再需要任何特权。logcat 仍然保留作为兜底（有 root 的用户能看更早的记录）。
 *
 * 限流：宿主一次拦截可能连打几行，1 秒内超过 [MAX_PER_SEC] 行就丢弃，避免把 provider 打爆。
 */
internal object HookLog {

    private const val MAX_PER_SEC = 15

    private var cachedContext: Context? = null
    private var windowStart = 0L
    private var windowCount = 0

    private val stamp = object : ThreadLocal<java.text.SimpleDateFormat>() {
        override fun initialValue(): java.text.SimpleDateFormat =
            java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
    }

    /** 写一行日志；拿不到 Context、超频或调用失败都不影响宿主。 */
    fun write(msg: String) {
        val ctx = context()
        if (ctx == null) {
            android.util.Log.w(TAG, "hooklog: context 拿不到，日志丢弃")
            return
        }
        val now = System.currentTimeMillis()
        if (now - windowStart > 1000L) {
            windowStart = now
            windowCount = 0
        }
        if (++windowCount > MAX_PER_SEC) return
        val line = stamp.get()!!.format(java.util.Date(now)) +
            "  " + android.os.Process.myPid() + "  " + android.os.Process.myPid() +
            " I " + TAG + ": " + msg
        runCatching {
            ctx.contentResolver.call(
                Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/log"),
                "log_append",
                null,
                Bundle().apply { putString("line", line) },
            )
        }.onFailure {
            android.util.Log.w(TAG, "hooklog 写入失败: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    private fun context(): Context? {
        cachedContext?.let { return it }
        val app = runCatching {
            Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull() ?: runCatching {
            // 关键是这个：provider 校验「调用包名要和 uid 一致」，用系统 context 调会被
            // SecurityException 拒掉（包名 android ≠ 宿主 uid）。必须拿宿主自己的
            // Application，所以直接读 ActivityThread.mInitialApplication。
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null)
            val f = at.getDeclaredField("mInitialApplication").apply { isAccessible = true }
            f.get(thread) as? Context
        }.getOrNull() ?: runCatching {
            Class.forName("android.app.AndroidAppHelper")
                .getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()
        // 只在拿到时缓存：早期拿不到是正常的，后面还要重试
        if (app != null) cachedContext = app
        return app
    }

    private const val TAG = "ExLinkNoBrowser"
}
