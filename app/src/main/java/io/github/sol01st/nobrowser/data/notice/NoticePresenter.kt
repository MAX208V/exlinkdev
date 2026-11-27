package io.github.sol01st.nobrowser.data.notice

import android.Manifest
import android.annotation.SuppressLint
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
        val style = NoticePrefs.style(ctx)
        if (style == NoticeStyle.NONE) return
        if (url.isBlank()) return
        if (!canPost(ctx)) return

        val now = System.currentTimeMillis()
        if (url == lastUrl && now - lastAt < DEDUP_MS) return
        lastUrl = url
        lastAt = now

        runCatching { notify(ctx, style, pkg, url) }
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
            NoticeStyle.STANDARD, NoticeStyle.LIVE, NoticeStyle.MI_ISLAND ->
                StandardNotice.build(ctx, title, url, contentIntent)

            NoticeStyle.NONE -> return
        }

        NotificationManagerCompat.from(ctx).notify(StandardNotice.NOTICE_ID, notification)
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
