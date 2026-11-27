package io.github.sol01st.nobrowser.data.notice

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap

/**
 * 把目标应用的图标 rasterize 成位图。
 *
 * 通知的 smallIcon 和超级岛里所有图片槽位都要位图（岛那边再包成 Icon）。
 * 直接塞 AdaptiveIconDrawable 会被系统按不同尺寸裁切，先固定成方图最稳。
 */
object AppIcon {

    /** 128px 足够 56dp 以上的显示；再大的话焦点通知会把它编码进 extras 变大。 */
    private const val SIZE = 192

    fun bitmap(ctx: Context, pkg: String?, size: Int = SIZE): Bitmap? = runCatching {
        if (pkg.isNullOrBlank()) return null
        val pm = ctx.packageManager
        pm.getApplicationIcon(pkg).toBitmap(size, size)
    }.getOrNull()
}
