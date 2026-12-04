package io.github.sol01st.nobrowser.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent

/**
 * 「用 Custom Tabs 打开」的唯一构造入口。
 *
 * Custom Tabs 和普通 `ACTION_VIEW` 的区别只体现在 Intent 上：同一个浏览器，
 * 收到 [androidx.browser.customtabs.CustomTabsIntent] 构造的 Intent 就收起顶栏/地址栏，
 * 当成宿主应用的一部分来展示（保留返回动画、页面配色、隐私分离）。
 * 所以我们不需要（也不能）自己起一个 Activity——只是换一种 Intent 递给同一个浏览器。
 *
 * 三条原则：
 *  1. **不硬依赖**目标浏览器支持。Custom Tabs 是「浏览器可选实现」，
 *     老实用 `ACTION_VIEW` 的浏览器收到这个 Intent 只会开一个普通网页，不会崩；
 *     所以拿不到支持证据时由调用方决定要不要回退（见 [isSupported]）。
 *  2. **指定浏览器优先**。开了「复制直达 → 指定浏览器」的时候，Custom Tabs 也必须给同一个包，
 *     否则会出现「设了夸克，Custom Tabs 却弹去 Chrome」。
 *  3. **必须带防重复标记**。宿主进程里 hook 的是 `Activity.startActivity`，
 *     我们自己发出去的 Intent 再被拦一次就会死循环，[Constants.EXTRA_GUARD] 就是为此准备的。
 */
object CustomTabs {

    /** Custom Tabs 的 service action，官方库里的常量值，这里不引用它避免依赖内部实现。 */
    private const val ACTION_CUSTOM_TABS_SERVICE = "android.support.customtabs.action.CustomTabsService"

    /** 发起方包名。`CustomTabsIntent.launchUrl` 内部就是写这个 key，直接 startActivity 时要自己补。 */
    private const val EXTRA_APPLICATION_ID = "android.support.customtabs.extra.APPLICATION_ID"

    /**
     * 目标浏览器是不是声明了 Custom Tabs 支持。
     *
     * 只看「有没有应用提供 [ACTION_CUSTOM_TABS_SERVICE]」：这是 Chrome 官方定义的判据，
     * Chrome / Edge / 夸克 / Via / Firefox 等都会声明。系统里的「网页浏览」选择框
     * 或纯 WebView 壳不会声明，于是自然落到普通 `ACTION_VIEW`。
     *
     * [pkg] 为空时表示「只要有任意浏览器声明支持就算可用」——此时不固定包名，
     * 由系统按默认浏览器解析；非空时必须是这个包自己声明。
     */
    fun isSupported(context: Context, pkg: String? = null): Boolean {
        val services = queryServices(context)
        if (services.isEmpty()) return false
        if (pkg.isNullOrBlank()) return true
        return services.any { it.serviceInfo?.packageName == pkg }
    }

    /**
     * 构造「用 Custom Tabs 打开 [url]」的 Intent；不可用时返回 null，调用方回退普通 VIEW。
     *
     * [browserPkg] 非空时只交给这个浏览器（对应设置里的「指定浏览器」）；
     * [toolbarColor] 用于把顶栏染成宿主应用的主色（暂时不传，留个口子）。
     */
    fun intent(
        context: Context,
        url: String,
        browserPkg: String? = null,
        toolbarColor: Int? = null,
    ): Intent? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        if (!uri.isHierarchical) return null

        val target = resolveBrowser(context, browserPkg)
        // 有明确浏览器时，必须是它自己声明支持；没有明确浏览器（系统没设默认）
        // 就退一步：只要这台机器上任意一个应用支持，就让系统去挑。
        if (!isSupported(context, target)) return null

        return runCatching {
            val builder = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setUrlBarHidingEnabled(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_ON)
            // 顶栏配色：只在调用方明确给了颜色时才设。用 ColorSchemeParams 而不是
            // 早已 deprecated 的 setToolbarColor（后者在深色模式下会被系统直接忽略）。
            if (toolbarColor != null) {
                builder.setDefaultColorSchemeParams(
                    CustomTabColorSchemeParams.Builder().setToolbarColor(toolbarColor).build(),
                )
            }
            builder.build().intent
                .setData(uri)
                .apply {
                    // 交给浏览器，别让系统在「打开的应用」选择框里挑；深链同样需要 BROWSABLE
                    if (target != null) setPackage(target)
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    putExtra(Constants.EXTRA_GUARD, true)
                    // 从宿主应用发起时把来源带出去，浏览器据此决定「返回应用」的行为。
                    // 模块自己的进程里不要带：那个包名不是用户的应用，只是刷新提示条的宿主。
                    if (context.packageName != Constants.SELF_PACKAGE) {
                        @Suppress("DEPRECATION")
                        putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://${context.packageName}"))
                    }
                    // CustomTabsIntent.launchUrl() 会自动补这一项，我们直接 startActivity 就得自己加。
                    // 浏览器靠它识别「谁发起的」，没有的话「返回应用」/会话校验会退化。
                    putExtra(EXTRA_APPLICATION_ID, context.packageName)
                }
        }.getOrNull()
    }

    /**
     * 真正要承接的浏览器：设置里指定的优先，其次系统默认，最后交给系统解析。
     *
     * 指定的浏览器没装时直接当作「没指定」，免得 setPackage 了一个不存在的包导致
     * ActivityNotFoundException——那种情况下用户看到的是点了没反应。
     */
    private fun resolveBrowser(context: Context, browserPkg: String?): String? {
        val preferred = browserPkg?.trim().orEmpty()
        if (preferred.isNotEmpty() && isInstalled(context, preferred)) return preferred
        return BrowserResolver.resolve(context)
    }

    private fun isInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /** 保留给以后做「首选项列表」用：系统里所有声明了 Custom Tabs 的应用。 */
    @Suppress("unused")
    fun supportedPackages(context: Context): List<ResolveInfo> = queryServices(context)

    /**
     * 查出所有声明 [ACTION_CUSTOM_TABS_SERVICE] 的 service。
     *
     * 13 起要换成带 flags 的重载，两个重载的 flags 类型不同（Int / ResolveInfoFlags），
     * 不能写成一个表达式，只能分两支。`MATCH_ALL` 保证「只声明了支持、没开默认」的浏览器也算进来。
     */
    private fun queryServices(context: Context): List<ResolveInfo> {
        val pm = context.packageManager
        return runCatching {
            val probe = Intent(ACTION_CUSTOM_TABS_SERVICE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(probe, PackageManager.MATCH_ALL)
            }
        }.getOrDefault(emptyList())
    }
}
