package io.github.sol01st.nobrowser.data.notice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.sol01st.nobrowser.data.ForwardActivity
import io.github.sol01st.nobrowser.data.NoticePrefs
import io.github.sol01st.nobrowser.data.RuleStore

/**
 * 通知侧的统一入口。
 *
 * 触发点在 [io.github.sol01st.nobrowser.data.ChooserPosProvider] 的 show 分支，
 * 和气泡是同一次调用里各走各的：气泡照常弹，通知额外补一条，两者互不影响。
 *
 * 通知本身只负责「摆一个入口」，真正的跳转还是交给 ForwardActivity，
 * 因为它是前台 Activity，能绕开 Android 10+ 的后台启动限制。
 */
object NoticePresenter {

    private const val DEDUP_MS = 3_000L

    private var lastUrl: String = ""
    private var lastAt: Long = 0L

    /** 气泡已经弹过了才调这里，样式为「无」时直接返回，完全不做多余的事。 */
    fun push(ctx: Context, pkg: String, url: String) {
        trace(ctx, "push enter url=$url")
        val style = NoticePrefs.style(ctx)
        trace(ctx, "style=$style canPost=${canPost(ctx)}")
        if (style == NoticeStyle.NONE) {
            trace(ctx, "skip: none")
            return
        }
        if (url.isBlank()) {
            trace(ctx, "skip: blank")
            return
        }
        if (!canPost(ctx)) {
            trace(ctx, "skip: no permission")
            return
        }

        val now = System.currentTimeMillis()
        if (url == lastUrl && now - lastAt < DEDUP_MS) {
            trace(ctx, "skip: dedup")
            return
        }
        lastUrl = url
        lastAt = now

        runCatching { notify(ctx, style, pkg, url) }
            .onFailure { e ->
                // release 包里 Log 会被 R8 删掉，只能落盘留证据（每次覆盖，不涨）
                trace(ctx, "FAILED\n" + e.stackTraceToString())
                runCatching {
                    java.io.File(ctx.filesDir, "notice_err.log").writeText(e.stackTraceToString())
                }
            }
    }

    private fun trace(ctx: Context, line: String) {
        runCatching {
            val f = java.io.File(ctx.filesDir, "notice_trace.log")
            if (f.length() > 8_192) f.delete()
            f.appendText(line + "\n")
        }
    }

    @SuppressLint("MissingPermission")
    private fun notify(ctx: Context, style: NoticeStyle, pkg: String, url: String) {
        // LIVE / MI_ISLAND 还没接上，先按标准通知发，等对应批次替换掉这里的分派。
        // 用 when 而不是 if，是为了后面加分支时不用改结构。
        StandardNotice.ensureChannel(ctx)

        val rule = matchRule(ctx, url)
        val targetPkg = rule?.target?.takeIf { it.isNotBlank() }
        val title = if (targetPkg != null) {
            "确定打开 ${labelOf(ctx, targetPkg)}"
        } else {
            "ExLink 捕获到链接"
        }

        val openIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            if (targetPkg != null) setPackage(targetPkg)
        }
        val contentIntent = PendingIntent.getActivity(
            ctx,
            StandardNotice.NOTICE_ID,
            ForwardActivity.wrap(ctx, openIntent),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = when (style) {
            NoticeStyle.STANDARD -> StandardNotice.build(ctx, title, url, contentIntent)

            // 实时活动还没接上，先按标准通知发，别让用户选了没反应
            NoticeStyle.LIVE -> StandardNotice.build(ctx, title, url, contentIntent)

            NoticeStyle.MI_ISLAND -> StandardNotice.build(
                ctx,
                title,
                url,
                contentIntent,
                IslandNotice.extras(ctx, title, url, NoticePrefs.islandGlow(ctx)),
            )

            NoticeStyle.NONE -> return
        }

        publish(ctx, style, notification)
    }

    /**
     * 真正发出去。超级岛 + 绕过开启时会先把 XMSF 断网，在这个窗口里发，发完立刻恢复。
     *
     * 顺序不能反：系统的白名单校验是在通知送达时去请求的，网络先断掉校验才会失败，
     * 系统才按离线放行处理。
     */
    @SuppressLint("MissingPermission")
    private fun publish(ctx: Context, style: NoticeStyle, notification: Notification) {
        val uid = ShizukuBridge.xmsfUid(ctx)
        val bypass = style == NoticeStyle.MI_ISLAND &&
            NoticePrefs.islandBypass(ctx) &&
            uid != null &&
            ShizukuBridge.ready()

        if (bypass != true) {
            NotificationManagerCompat.from(ctx).notify(StandardNotice.NOTICE_ID, notification)
            return
        }

        // 先落盘再断网：进程要是死在窗口里，下次启动靠这条标记把网络放回来
        NoticePrefs.markBlocked(ctx, uid)
        val blocked = ShizukuBridge.block(uid)
        try {
            NotificationManagerCompat.from(ctx).notify(StandardNotice.NOTICE_ID, notification)
            if (blocked) Thread.sleep(NoticePrefs.islandBlockMs(ctx).toLong())
        } finally {
            if (blocked) ShizukuBridge.restore(uid)
            NoticePrefs.clearBlocked(ctx)
        }
    }

    private fun matchRule(ctx: Context, url: String): DispatchRule? = runCatching {
        val store = RuleStore(ctx)
        if (!store.loadRulesEnabled()) return@runCatching null
        UrlUtil.matchDispatch(url, store.loadDispatch(), DispatchRule.FROM_COPY)
    }.getOrNull()

    private fun labelOf(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
    }.getOrDefault(pkg)

    private fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
}
