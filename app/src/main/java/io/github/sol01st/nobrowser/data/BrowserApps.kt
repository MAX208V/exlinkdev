package io.github.sol01st.nobrowser.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * 系统里能打开 http 链接的应用，用于「复制直达 → 选择打开的浏览器」。
 *
 * 只做展示用；真正跳转时按包名 setPackage，不会改用户在其他地方的默认应用。
 */
object BrowserApps {

    data class Item(val packageName: String, val label: String)

    fun load(context: Context): List<Item> {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("http://"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        return runCatching {
            pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
                .mapNotNull { it.activityInfo?.applicationInfo }
                .distinctBy { it.packageName }
                .filter { it.packageName != context.packageName && it.enabled }
                .map {
                    Item(
                        it.packageName,
                        runCatching { pm.getApplicationLabel(it).toString() }
                            .getOrDefault(it.packageName),
                    )
                }
                .sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())
    }
}
