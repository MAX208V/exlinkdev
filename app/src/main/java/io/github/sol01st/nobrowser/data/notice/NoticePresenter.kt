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

    /** 通知 id 的基准值，实际 id = 基准 + 持久化自增序号。 */
    private const val BASE_NOTICE_ID = 20110

    private var lastUrl: String = ""
    private var lastAt: Long = 0L
    private var lastNoticeId: Int = 0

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

        runCatching { notify(ctx, style, url) }
            .onFailure { trace(ctx, "FAILED " + it.stackTraceToString()) }
    }

    @SuppressLint("MissingPermission")
    private fun notify(ctx: Context, style: NoticeStyle, url: String) {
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
            0,
            ForwardActivity.wrap(ctx, openIntent),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // 每条通知都换 id：同一个 id 被用户滑掉之后，再次 notify 只会被系统当成
        // 内容更新，超级岛不会重新浮出。序号落盘，跨进程重启也不会撞号。
        val noticeId = BASE_NOTICE_ID + NoticePrefs.nextSeq(ctx)

        val notification: Notification = when (style) {
            NoticeStyle.STANDARD -> StandardNotice.build(ctx, title, url, contentIntent)

            // 实时活动还没接上，先按标准通知发，别让用户选了没反应
            NoticeStyle.LIVE -> StandardNotice.build(ctx, title, url, contentIntent)

            NoticeStyle.MI_ISLAND -> StandardNotice.build(
                ctx,
                title,
                url,
                contentIntent,
                IslandNotice.extras(
                    ctx,
                    title,
                    url,
                    NoticePrefs.islandGlow(ctx),
                    noticeId.toString(),
                ),
            )

            NoticeStyle.NONE -> return
        }

        if (lastNoticeId != 0 && lastNoticeId != noticeId) {
            runCatching { NotificationManagerCompat.from(ctx).cancel(lastNoticeId) }
        }
        lastNoticeId = noticeId

        NotificationManagerCompat.from(ctx).notify(noticeId, notification)
        trace(ctx, "notify id=$noticeId style=$style")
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

    /** 最简诊断：release 包里 Log 会被 R8 删掉，需要时只能落盘。 */
    private fun trace(ctx: Context, line: String) {
        runCatching {
            val f = java.io.File(ctx.filesDir, "notice_trace.log")
            if (f.length() > 8_192) f.delete()
            f.appendText(line + "\n")
        }
    }
}
