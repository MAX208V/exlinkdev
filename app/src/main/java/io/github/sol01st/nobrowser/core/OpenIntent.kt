package io.github.sol01st.nobrowser.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 把「命中规则 + 一条链接」翻译成真正要启动的 Intent。
 *
 * 气泡那边走 [io.github.sol01st.nobrowser.hook.HookEngine.openByRule]，
 * 通知这边走这里——两边必须是同一套翻译，否则会出现
 * 「点气泡能进百度网盘、点通知只停在 ExLink / 只开浏览器」这种不一致。
 *
 * 关键一条：规则里只要有 `template` 或 `scheme`，就以它为准，哪怕 action 写的是 view。
 * 百度网盘那条规则就是 action=view + template=`bdnetdisk://n/action.SHARE_LINK?...`，
 * 它根本不接受 ACTION_VIEW + https，只认自家 scheme。
 *
 * 返回的 Intent 不带 FLAG_ACTIVITY_NEW_TASK：调用方要么是 Activity，
 * 要么交给 ForwardActivity 跳板去启动。
 *
 * 「最终落到浏览器」的那几支（无规则 / 目标没装 / 复制动作拉不起目标）统一走
 * [web]，由它按设置决定用 Custom Tabs 还是普通 VIEW——和 HookEngine 的出口保持同一套语义。
 */
object OpenIntent {

    fun build(ctx: Context, url: String, rule: DispatchRule?): Intent {
        val pkg = rule?.target?.takeIf { it.isNotBlank() }
        if (rule == null) return web(ctx, url)

        return when (rule.action) {
            DispatchRule.OPEN_SEND -> Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
                if (pkg != null) setPackage(pkg)
            }

            DispatchRule.OPEN_COPY -> {
                val launch = pkg?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
                launch ?: web(ctx, url)
            }

            // view 和 scheme 合并处理：先看模板，再退回普通 VIEW
            else -> {
                val deep = runCatching { UrlUtil.expandDispatch(url, rule) }.getOrNull().orEmpty()
                val fromTemplate = if (deep.isNotBlank() && deep != url) {
                    parseDeep(deep, pkg)
                } else {
                    null
                }
                fromTemplate ?: plain(url, rule, pkg)
            }
        }
    }

    private fun parseDeep(raw: String, pkg: String?): Intent? = runCatching {
        Intent.parseUri(raw, Intent.URI_INTENT_SCHEME).apply {
            // http(s) 深链（得物那类）要求 BROWSABLE
            if (raw.startsWith("http", true)) addCategory(Intent.CATEGORY_BROWSABLE)
            // parseUri 有时不带包名，补上免得系统挑别的应用
            if (getPackage().isNullOrBlank() && pkg != null) setPackage(pkg)
            putExtra(Constants.EXTRA_GUARD, true)
        }
    }.getOrNull()

    private fun plain(url: String, rule: DispatchRule, pkg: String?): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            if (pkg != null) {
                if (rule.activity.isNotBlank()) component = ComponentName(pkg, rule.activity)
                else setPackage(pkg)
            }
            putExtra(Constants.EXTRA_GUARD, true)
        }

    /**
     * 交给浏览器。开了 Custom Tabs 且浏览器支持时用它，否则普通 VIEW。
     *
     * 这里不看分发规则：调用到 [web] 的时候已经确定「没有规则 / 规则落空」，
     * 剩下的只是挑一个浏览器形态。
     */
    private fun web(ctx: Context, url: String): Intent {
        val config = currentConfig(ctx)
        if (RulesCodec.customTabsOf(config)) {
            val custom = CustomTabs.intent(ctx, url, RulesCodec.browserPkgOf(config))
            if (custom != null) return custom
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }

    /**
     * 读模块自己的配置。
     *
     * 和 [io.github.sol01st.nobrowser.data.RuleStore] 用的是同一个 SharedPreferences 文件
     * （模块 App 进程里就是本地文件），这里直接读，避免为了拿两个布尔值再构造一个 RuleStore。
     */
    private fun currentConfig(ctx: Context): String? = runCatching {
        ctx.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(Constants.PREFS_KEY_RULES, null)
    }.getOrNull()
}
