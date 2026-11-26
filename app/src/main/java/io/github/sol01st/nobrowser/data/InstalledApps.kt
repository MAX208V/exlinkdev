package io.github.sol01st.nobrowser.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo

/** 手机上可启动的应用列表。 */
object InstalledApps {

    /**
     * 一条应用记录。
     *
     * [system] 用来在选择器里区分「用户应用」和「系统应用」——
     * 系统应用也有能接链接的（比如系统框架、部分预装工具），所以两个分类都要能选。
     */
    data class Item(val label: String, val pkg: String, val system: Boolean = false)

    fun load(context: Context): List<Item> {
        val pm = context.packageManager
        val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
        val found = LinkedHashMap<String, Item>()

        fun add(info: ApplicationInfo?) {
            if (info == null) return
            if (info.packageName == context.packageName) return
            val label = runCatching { info.loadLabel(pm).toString() }
                .getOrDefault(info.packageName)
            val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            found.putIfAbsent(info.packageName, Item(label, info.packageName, system))
        }

        // 1) 有桌面入口的应用（用户装的基本都在这里）
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0).forEach { add(it.activityInfo?.applicationInfo) }
        }
        // 2) 全量补一遍：系统应用大多没有桌面图标，但同样可能接链接
        runCatching {
            pm.getInstalledApplications(0).forEach { add(it) }
        }

        // 中文按拼音排（Collator），英文按字母；直接 String 排序中文会乱
        return found.values.sortedWith { a, b -> collator.compare(a.label, b.label) }
    }
}
