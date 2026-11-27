package io.github.sol01st.nobrowser.core

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 「这条链接最后会交给谁」的唯一解析入口。
 *
 * 之前气泡、通知、hook 三处各写一套，结果同一条链接在气泡上显示 `Via`，
 * 在通知 / 超级岛上却变成写死的「浏览器」——因为通知那套直接用
 * `resolveActivity(..., MATCH_DEFAULT_ONLY)`，用户没设系统默认浏览器时拿不到
 * 唯一答案（返回 null 或系统选择器），随后就落进「浏览器」这条兜底文案。
 *
 * 这里统一成气泡那套更稳的探法：
 *  1. 先拿真实链接试一次；
 *  2. 拿不到再用一个没有任何应用声明过的链接（example.com）试——有些链接只有
 *     某个 App 认，直接解析会失败，但浏览器本身是有的；
 *  3. 系统意图选择器（ResolverActivity / IntentResolver）不算浏览器，当作拿不到，
 *     否则会出现「用 选择器 打开」这种鬼名字。
 */
object BrowserResolver {

    private const val PROBE_URL = "https://www.example.com"

    /** 系统选择器、`android` 这类不是浏览器，统一判掉。 */
    private fun isResolver(pkg: String?, cls: String?): Boolean {
        if (pkg.isNullOrBlank()) return true
        if (pkg == "android") return true
        if (pkg.contains("intentresolver", ignoreCase = true)) return true
        if (pkg.contains("resolver", ignoreCase = true)) return true
        if (cls?.contains("Resolver", ignoreCase = true) == true) return true
        return false
    }

    /**
     * 能处理这条链接的浏览器包名；解析不到返回 null。
     *
     * 不传 url 时按「系统默认浏览器」处理（内部只用 example.com 探一次）。
     */
    fun resolve(ctx: Context, url: String? = null): String? {
        val pm = ctx.packageManager

        fun probe(link: String): String? = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            val info = pm.resolveActivity(intent, 0)?.activityInfo ?: return@runCatching null
            if (isResolver(info.packageName, info.name)) null else info.packageName
        }.getOrNull()

        val link = url?.let { UrlUtil.findUri(it) ?: it }.orEmpty()
        if (link.isNotBlank()) probe(link)?.let { return it }
        return probe(PROBE_URL)
    }

    /** 包名对应的显示名；拿不到返回 null，由调用方决定兜底文案。 */
    fun label(ctx: Context, pkg: String?): String? {
        if (pkg.isNullOrBlank()) return null
        return runCatching {
            val pm = ctx.packageManager
            pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
