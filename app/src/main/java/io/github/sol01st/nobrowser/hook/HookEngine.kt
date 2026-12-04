package io.github.sol01st.nobrowser.hook

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import io.github.sol01st.nobrowser.core.BrowserResolver
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.CustomTabs
import io.github.sol01st.nobrowser.core.DefaultRules
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.LinkRule
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * 宿主进程内的拦截引擎。这里不能触碰 Compose / 模块 UI 的任何类。
 *
 * 判定模型（入口白名单）：
 * 1. 应用配了 scope=caller 的规则时，只有登记过的发起方页面（聊天、朋友圈、评论区…）才进入判定，
 *    其它入口一律放行——扫一扫、钱包账单、服务栏、生活服务、小程序这些必须在应用内完成的，
 *    永远不需要写排除名单。
 * 2. 应用没有 caller 规则时，退回按目标 Activity 精确匹配（兼容旧配置与暂未录到发起方的应用）。
 * 3. 取 URL 只在指定字段里取，ExAuto 也只在目标是网页容器时才嗅探。
 * 4. 扫码/长按识别二维码按「发起方类名 + 调用栈」识别，直接放行。
 * 5. 交给浏览器前先把应用自家的外链中转页解包成真实地址。
 */
internal object HookEngine {

    private const val TAG = "ExLinkNoBrowser"
    private const val CONFIG_PATH = "/data/local/tmp/nxb_config.json"
    private val PROCEED = Any()

    /**
     * 扫码 / 长按识别二维码的调用链特征。
     * 微信里「聊天或朋友圈点链接」和「长按识别二维码」用的是同一个发起方（LauncherUI / SnsBrowseUI），
     * 光看 caller 区分不开；但识别一定走扫码插件，栈里会出现这些类。
     * QQ 则是发起方自己就叫 DispatchScanResultActivity。
     */
    private val SCAN_STACK_HINTS = listOf(
        "plugin.scanner", "scanner.ui", "scanner", ".qr.", "qrcode", "qrscan",
        "scanui", "barcode", "qbar", "scanresult", "scanactivity", "dispatchscan",
    )

    /** 嗅探时优先看的链接字段：这些 key 明确表达「要打开的网页」，命中就不必再猜。 */
    private val URL_KEYS = listOf(
        "url", "targetUrl", "target_url", "link", "jumpUrl", "jump_url",
        "extraUrl", "webUrl", "redirectUrl", "loadUrl", "rawUrl",
    )

    /** 日志总开关（由配置顶层的 logging 字段下发），关掉后宿主进程不再写判定日志。 */
    @Volatile
    private var loggingEnabled = true

    private fun d(msg: String) {
        if (!loggingEnabled) return
        Log.d(TAG, msg)
        // 同步推一份给模块 App：日志页读这个，不再依赖 root 读 logcat
        HookLog.write(msg)
    }

    private fun i(msg: String) {
        if (!loggingEnabled) return
        Log.i(TAG, msg)
        HookLog.write(msg)
    }

    @Volatile
    private var currentApp: TargetApp? = null

    /**
     * 链接去向规则（全局，与宿主应用无关）。
     *
     * 空表是默认状态：此时所有链接照旧交给系统浏览器，行为与本功能加入前完全一致。
     */
    @Volatile
    private var dispatchRules: List<DispatchRule> = emptyList()

    /** 全部规则总开关：关掉后所有分发规则都不参与匹配。 */
    @Volatile
    private var rulesEnabled: Boolean = true

    /**
     * 交给浏览器时用 Custom Tabs 打开（设置里的开关，缺省关）。
     *
     * 只作用于 [openExternal] / [openExternalDetached] 这两条「最终给浏览器」的出口；
     * [openByRule] 里分发到具体 App 的分支不看它，否则规则指定的应用会被浏览器顶掉。
     */
    @Volatile
    private var customTabsEnabled: Boolean = false

    /**
     * 设置里指定的浏览器包名（「复制直达 → 浏览器」那一项）。
     *
     * Custom Tabs 必须交给同一个浏览器，否则用户设了夸克却弹去 Chrome。
     * 空串表示跟随系统默认。
     */
    @Volatile
    private var browserPkg: String = ""

    /** 宿主侧缓存的远程配置对象，避免每次拦截都重新跨进程取一遍。 */
    private var remotePrefs: android.content.SharedPreferences? = null

    /** 保留模块入口，选择框拖动后要把位置写回同一份远程配置。 */
    @Volatile
    private var moduleRef: XposedModule? = null

    /** 上次加载的配置指纹，内容变了才重新解析。 */
    @Volatile
    private var configSignature = Int.MIN_VALUE

    /** 上次真正去读远程配置的时间（elapsedRealtime）。 */
    private var lastConfigCheckAt = 0L

    /** 配置检查的最小间隔：一次点击链路里 refreshConfig 会被多处触发，reloadPrefs 还要跨进程。 */
    private val configCheckInterval = 600L

    private var installed = false

    fun onPackageLoaded(module: XposedModule, packageName: String, loader: ClassLoader) {
        if (packageName == Constants.SELF_PACKAGE) return
        moduleRef = module
        val raw = readRawConfig(module)
        val app = decodeRules(raw).firstOrNull { it.packageName == packageName && it.enabled } ?: return
        currentApp = app
        dispatchRules = RulesCodec.decodeDispatch(raw)
        rulesEnabled = RulesCodec.rulesEnabledOf(raw)
        customTabsEnabled = RulesCodec.customTabsOf(raw)
        browserPkg = RulesCodec.browserPkgOf(raw)
        configSignature = signatureOf(raw)
        i("attached to $packageName, rules=${app.rules.size}, ask=${app.askEachTime}, dispatch=${dispatchRules.size}")
        install(module, loader)
    }

    /**
     * 配置只在进程启动时读一次的话，用户改完设置而应用一直挂在后台就永远不生效。
     * 这里每次拦截前对一次配置指纹，变了就重新加载。
     */
    @Synchronized
    private fun refreshConfig(module: XposedModule, packageName: String) {
        // 同一次点击里 hook 会被多方法触发，没必要每次都把远程配置重新读一遍；
        // 600ms 内复用上一次的结果，用户改完设置等下一次点击照样能生效。
        val now = SystemClock.elapsedRealtime()
        if (now - lastConfigCheckAt < configCheckInterval) return
        lastConfigCheckAt = now
        val raw = readRawConfig(module)
        val signature = signatureOf(raw)
        if (signature == configSignature) return
        configSignature = signature
        currentApp = decodeRules(raw).firstOrNull { it.packageName == packageName && it.enabled }
        dispatchRules = RulesCodec.decodeDispatch(raw)
        rulesEnabled = RulesCodec.rulesEnabledOf(raw)
        customTabsEnabled = RulesCodec.customTabsOf(raw)
        browserPkg = RulesCodec.browserPkgOf(raw)
        i("config reloaded for $packageName, ask=${currentApp?.askEachTime}, dispatch=${dispatchRules.size}")
    }

    /**
     * 配置源，按可靠性排序：
     *  1. 框架远程配置 —— 模块 App 通过 XposedService 写入，宿主读的是同一份，零 root，改完即生效；
     *  2. /data/local/tmp/nxb_config.json —— 老通道，只有 root 用户才写得进去，作为兼容保留；
     *  3. 内置默认规则。
     */
    private fun readRawConfig(module: XposedModule): String? {
        val remote = runCatching {
            val prefs = remotePrefs ?: module.getRemotePreferences(Constants.PREFS_NAME)
                .also { remotePrefs = it }
            // 框架给的这份配置是「进程内的快照」：主进程写完，本进程不重新读文件就永远
            // 看旧值（改完规则要 force-stop 宿主就是这么来的）。先尽量让底层重新读一次
            // （LSPosed 的实现里是 reload()）；拿不到这个方法就维持原来「启动时读一次」
            // 的行为，不会因此变差。
            reloadPrefs(prefs)
            prefs.getString(Constants.PREFS_KEY_RULES, null)
        }.getOrNull()
        if (!remote.isNullOrBlank()) return remote
        return runCatching {
            val file = java.io.File(CONFIG_PATH)
            if (file.exists() && file.canRead()) file.readText() else null
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** 探到过一次 reload() 就缓存 Method，避免每次拦截都做反射查找。 */
    @Volatile private var reloadMethod: java.lang.reflect.Method? = null
    @Volatile private var reloadProbed = false

    /**
     * 让框架给的配置对象重新读一次磁盘。
     *
     * LSPosed 的 SharedPreferences 实现内部有一份内存快照，不重新加载的话 getString
     * 永远返回进程启动时的值——这就是「改完规则要 force-stop 宿主」的来源。不同版本
     * 的方法名可能不一样，所以按名字探测；探测不到就放弃，退化成原来的行为。
     */
    private fun reloadPrefs(prefs: android.content.SharedPreferences) {
        val method = reloadMethod ?: run {
            if (reloadProbed) return
            reloadProbed = true
            runCatching { prefs.javaClass.getMethod("reload") }
                .getOrNull()
                .also { reloadMethod = it } ?: return
        }
        runCatching { method.invoke(prefs) }
    }

    private fun signatureOf(raw: String?): Int =
        raw?.let { it.length * 31 + it.hashCode() } ?: 0

    private fun decodeRules(raw: String?): List<TargetApp> {
        loggingEnabled = RulesCodec.loggingOf(raw)
        val list = RulesCodec.decode(raw ?: DefaultRules.JSON)
        return if (list.isEmpty()) RulesCodec.decode(DefaultRules.JSON) else list
    }

    private fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        installed = true
        // 复制气泡的兜底通道：只在这个被接管的应用进程里 hook 剪贴板写入。
        // 系统框架那条通道可用时它自己会跳过，两条不会同时触发。
        CopyDirectHook.installApp(module, loader)
        val activityClass = runCatching { loader.loadClass("android.app.Activity") }.getOrNull() ?: return
        val hooker = buildHooker(module)
        val intent = Intent::class.java
        val intType = Int::class.javaPrimitiveType!!
        val bundle = Bundle::class.java

        hookMethod(module, activityClass, "startActivity", arrayOf(intent), hooker)
        hookMethod(module, activityClass, "startActivity", arrayOf(intent, bundle), hooker)
        hookMethod(module, activityClass, "startActivityForResult", arrayOf(intent, intType), hooker)
        hookMethod(module, activityClass, "startActivityForResult", arrayOf(intent, intType, bundle), hooker)
    }

    private fun hookMethod(
        module: XposedModule,
        clazz: Class<*>,
        name: String,
        params: Array<Class<*>>,
        hooker: XposedInterface.Hooker,
    ) {
        runCatching {
            val method = clazz.getDeclaredMethod(name, *params)
            module.hook(method).intercept(hooker)
            i("hooked $name/${params.size}")
        }.onFailure { Log.w(TAG, "hook $name failed: $it") }
    }

    private fun buildHooker(module: XposedModule) = object : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val activity = chain.getThisObject() as? Activity
            if (activity != null) {
                runCatching { refreshConfig(module, activity.packageName) }
            }
            val app = currentApp ?: return chain.proceed()
            return try {
                val result = handle(app, chain)
                if (result === PROCEED) chain.proceed() else result
            } catch (t: Throwable) {
                Log.w(TAG, "intercept error", t)
                chain.proceed()
            }
        }
    }

    private fun handle(app: TargetApp, chain: XposedInterface.Chain): Any? {
        val activity = chain.getThisObject() as? Activity ?: return PROCEED
        val args = chain.getArgs()
        if (args.isEmpty()) return PROCEED
        val intent = args[0] as? Intent ?: return PROCEED
        if (intent.getBooleanExtra(Constants.EXTRA_GUARD, false)) return PROCEED

        val bundle = args.getOrNull(args.size - 1) as? Bundle
        val pkg = activity.packageName
        val caller = activity.javaClass.name
        val target = intent.component?.className

        val hasCallerPolicy = app.rules.any { it.enabled && it.isCaller() }
        val callerRules = app.callerRules().filter { it.matches(caller) }
        val targetRules = app.targetRules()

        val matched: List<LinkRule>
        if (hasCallerPolicy) {
            // 入口白名单：没登记的发起方一律放行（扫码、钱包账单、服务栏、小程序都走这里）
            if (callerRules.isEmpty()) {
                d("skip(no-entry) pkg=$pkg caller=$caller target=$target")
                return PROCEED
            }
            // 配了目标容器限制时，目标也必须像网页容器，避免入口页面发起的原生跳转被误拦
            if (targetRules.isNotEmpty() && (target == null || targetRules.none { it.matches(target) })) {
                d("skip(target-mismatch) pkg=$pkg caller=$caller target=$target")
                return PROCEED
            }
            matched = callerRules
        } else {
            if (target == null) {
                d("skip(no-target) pkg=$pkg caller=$caller")
                return PROCEED
            }
            matched = targetRules.filter { it.matches(target) }
            if (matched.isEmpty()) {
                d("skip(no-entry) pkg=$pkg caller=$caller target=$target")
                return PROCEED
            }
        }

        // 长按识别二维码打开网页：保持应用内打开，不弹窗
        if (looksLikeScan(caller)) {
            d("skip(scan) pkg=$pkg caller=$caller target=$target")
            return PROCEED
        }

        val rawUrl = matched.asSequence()
            .mapNotNull { extractUrl(it, intent, bundle, target) }
            .mapNotNull { UrlUtil.normalize(it) }
            .firstOrNull()
        if (rawUrl == null) {
            d("skip(no-url) pkg=$pkg caller=$caller target=$target keys=${matched.joinToString { it.extrasKey }}")
            return PROCEED
        }
        if (!rawUrl.startsWith("http")) return PROCEED

        val activeWhite = app.whiteUrls.filter { it !in app.disabledWhiteUrls }
        if (UrlUtil.matchWhite(rawUrl, activeWhite)) {
            i("whitelisted pkg=$pkg url=$rawUrl")
            return PROCEED
        }

        // 闲鱼 / QQ 邮箱 / 钉钉会把外链包在自家域名下跳转，交给浏览器前解包成真实地址，
        // 否则用户在浏览器里只会看到提示页或接口报错（如 QQ 邮箱的 ret -5002 Invalid url）
        var openUrl = UrlUtil.unwrapRedirect(rawUrl)
        if (openUrl != rawUrl) {
            i("unwrap pkg=$pkg url=$rawUrl to=$openUrl")
        } else if (UrlUtil.isBareRelay(rawUrl)) {
            // QQ 邮箱的 xmsafejump、钉钉的 common_webview.html 都是「空壳中转页」：
            // data 里只有页面地址，真实链接在 Intent 的其它字段里，反过去挖一次
            val sniffed = pickRealUrl(intent, bundle, rawUrl)
            i("relay-bare pkg=$pkg url=$rawUrl sniffed=${sniffed ?: "-"} extras=${dumpExtras(intent, bundle)}")
            if (sniffed == null) {
                // 挖不到真实链接，说明这个中转页本身就是站内页面（QQ 的「邮件详情」
                // 就是 wx.mail.qq.com/list/readtemplate，真实内容在自家 WebView 里取）。
                // 这种情况下拦下来只会把用户丢到浏览器看一个中转页，不如原样放行。
                i("skip(relay-bare) pkg=$pkg url=$rawUrl")
                return PROCEED
            }
            openUrl = sniffed
        }
        i("intercept pkg=$pkg caller=$caller target=$target url=$openUrl")

        // 链接去向：规则表为空时返回 null，后面走的还是原来那条「交给系统浏览器」的路。
        val hit = if (rulesEnabled) {
            UrlUtil.matchDispatch(openUrl, dispatchRules, DispatchRule.FROM_CLICK)
        } else {
            null
        }

        // 短链展开是网络调用，必须离开主线程；展开完可能命中另一条规则，所以再匹配一次。
        if (hit != null && hit.resolve302) {
            Thread {
                val expanded = UrlUtil.followRedirects(openUrl)
                var rule = hit
                // 展开后重新匹配：短链本身看不出目标（m.tb.cn 既可能是淘宝商品，也可能是闲鱼分享），
                // 必须拿**展开后的真实地址**去匹配。以前是拿旧规则套出来的模板结果去匹配，
                // 命中闲鱼规则时地址已经是 taobao://…h5Url=<编码后的闲鱼地址>，提取正则再也匹配不上。
                if (expanded != openUrl && hit.redistribute) {
                    val other = UrlUtil.matchDispatch(expanded, dispatchRules, DispatchRule.FROM_CLICK)
                    if (other != null && other !== hit) rule = other
                }
                // 捕获组取不到时 expandDispatch 返回空串，这里回退到展开后的地址：
                // 拿「spuId=」这种残废模板去启动，目标应用只会自己再跳一次浏览器。
                val finalUrl = UrlUtil.expandDispatch(expanded, rule).ifBlank { expanded }
                val target = rule
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) {
                        // 展开要联网，慢的时候宿主可能已经退出；链接不能就这么丢掉
                        openExternalDetached(activity, finalUrl)
                        return@runOnUiThread
                    }
                    deliver(activity, app, intent, finalUrl, target)
                }
            }.start()
            return null
        }

        val finalUrl = if (hit != null) {
            UrlUtil.expandDispatch(openUrl, hit).ifBlank { openUrl }
        } else {
            openUrl
        }
        deliver(activity, app, intent, finalUrl, hit)
        return null
    }

    /**
     * 拦截后的分发出口。
     *
     * 三条路：问一下再走（弹胶囊）、直接去目标应用、直接去浏览器。
     * 目标为 null 时一切照旧，就是加这个功能之前的行为。
     *
     * 「先询问」是每个应用自己的开关（[TargetApp.askEachTime]），默认开。
     * 打开时胶囊的右半边会显示这条链接命中的目标应用，长按右半边可强制走浏览器。
     */
    private fun deliver(
        activity: Activity,
        app: TargetApp,
        origin: Intent,
        url: String,
        destination: DispatchRule?,
    ) {
        // 宿主不一定在 UI 线程发起 startActivity：QQ 的 WebAccelerator 就整条跑在
        // thread_light_* 线程池里。胶囊是 Dialog、失败提示是 Toast，构造/显示都要求线程
        // 已经有 Looper，否则直接抛 "Can't create handler inside thread ... that has not
        // called Looper.prepare()"，异常被外层 runCatching 吞掉，而 intent 已经被拦下来，
        // 用户看到的就是「点了没反应」。
        //
        // 拦截（返回 null 吞掉原跳转）已经在调用线程同步完成，这里只是选出口，
        // 切到主线程不影响结果，也顺手把 openByRule / openExternal / Toast 都放回主线程。
        if (Looper.myLooper() != Looper.getMainLooper()) {
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    openExternalDetached(activity, url)
                    return@runOnUiThread
                }
                deliver(activity, app, origin, url, destination)
            }
            return
        }
        when {
            app.askEachTime -> showChooser(activity, origin, url, destination)
            destination != null -> openByRule(activity, url, destination)
            else -> openExternal(activity, url)
        }
    }

    /**
     * 按规则把链接交给目标应用。
     *
     * 失败一律回退浏览器：目标没装、目标不收这条链接（没做 App Links 验证）、
     * 启动入口被系统拒绝，这几种情况用户看到的都应该是「浏览器打开了网页」，
     * 而不是点了没反应。
     */
    private fun openByRule(activity: Activity, url: String, rule: DispatchRule) {
        val pkg = rule.target
        runCatching {
            if (pkg.isBlank() || !isPackageInstalled(activity, pkg)) {
                i("target missing: $pkg -> browser")
                openExternal(activity, url)
                return
            }

            val intent = when (rule.action) {
                DispatchRule.OPEN_SEND -> Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                    setPackage(pkg)
                }

                DispatchRule.OPEN_SCHEME -> {
                    val raw = UrlUtil.expandDispatch(url, rule).ifBlank { url }
                    Intent.parseUri(raw, Intent.URI_INTENT_SCHEME).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        // 交给目标应用，别让系统挑；http(s) 深链（得物那类）还要求 BROWSABLE
                        setPackage(pkg)
                        if (raw.startsWith("http", true)) {
                            addCategory(Intent.CATEGORY_BROWSABLE)
                        }
                        putExtra(Constants.EXTRA_GUARD, true)
                    }
                }

                DispatchRule.OPEN_COPY -> {
                    copyToClipboard(activity, url)
                    activity.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(Constants.EXTRA_GUARD, true)
                    }
                }

                else -> Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(Constants.EXTRA_GUARD, true)
                    if (rule.activity.isNotBlank()) {
                        component = android.content.ComponentName(pkg, rule.activity)
                    } else {
                        setPackage(pkg)
                    }
                }
            }

            if (intent == null) {
                i("no launch intent for $pkg -> browser")
                openExternal(activity, url)
                return
            }

            i("dispatch action=${rule.action} pkg=$pkg url=$url")
            var started = startExternalDirect(activity, intent)
            if (!started) {
                // 直连失败时先走宿主自己的 startActivity（可能被 QQ 的确认框拦一下，但至少能起来）
                started = runCatching { activity.startActivity(intent); true }.getOrDefault(false)
            }
            if (!started) {
                dbgToast(activity, "没起来，改用浏览器")
                i("dispatch blocked by host -> browser")
                openExternal(activity, url)
            }
        }.onFailure {
            // ActivityNotFoundException / SecurityException 都走这里，退回浏览器保证有反应
            dbgToast(activity, "失败 ${it.javaClass.simpleName}")
            i("dispatch failed: ${it.javaClass.simpleName} -> browser")
            runCatching { openExternal(activity, url) }
        }
    }

    /** 临时诊断：release 包会删掉 Log，只能靠 Toast 看链路走到哪。 */
    private fun dbgToast(context: Context, msg: String) {
        runCatching {
            android.widget.Toast.makeText(context.applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun isPackageInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun copyToClipboard(context: Context, text: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            // 标记成「自己写的」：不然 OPEN_COPY 写进去的链接会被复制链路再抓一次，弹第二次气泡
            CopyDirectHook.selfWrite {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("link", text))
            }
        }
    }

    /** 这次 startActivity 是不是由「扫码 / 识别二维码」触发的。 */
    private fun looksLikeScan(caller: String): Boolean {
        val c = caller.lowercase()
        if (SCAN_STACK_HINTS.any { c.contains(it) }) return true
        return runCatching {
            Throwable().stackTrace.any { frame ->
                val n = frame.className.lowercase()
                SCAN_STACK_HINTS.any { n.contains(it) }
            }
        }.getOrDefault(false)
    }

    /**
     * 取值策略：
     * - ExDat：只用 intent.data；
     * - ExAuto：data 优先，取不到时在网页容器里嗅探；
     * - 其它：先按指定 key 取，再退化到 intent.data（部分版本的入口只把链接放在 data 上）。
     */
    private fun extractUrl(rule: LinkRule, intent: Intent, bundle: Bundle?, target: String?): String? {
        return when (rule.extrasKey) {
            Constants.KEY_EX_DAT -> intent.dataString
            Constants.KEY_EX_AUTO -> intent.dataString ?: strictSniff(intent, bundle, target)
            else -> intent.getStringExtra(rule.extrasKey)?.takeIf { it.isNotBlank() }
                ?: bundle?.getString(rule.extrasKey)?.takeIf { it.isNotBlank() }
                ?: intent.dataString
        }
    }

    /**
     * 受限嗅探：只对网页容器生效，取值顺序是
     *   1. 常见链接字段（URL_KEYS）——明确表达「要打开哪个网页」，命中即用；
     *   2. 退回 extras / bundle 里第一个 http 串（QQ 邮箱、贴吧这类会把 URL 塞进别的 key）。
     * 不要求「整份 extras 里只有一个链接」：那个约束会把带附加参数的正常跳转判成不可信，
     * 误拦风险改由「入口 caller + 目标 target」双重条件来兜。
     */
    private fun strictSniff(intent: Intent, bundle: Bundle?, target: String?): String? {
        if (!targetLooksWeb(target)) return null
        for (key in URL_KEYS) {
            UrlUtil.findUrl(intent.getStringExtra(key))?.let { return it }
            UrlUtil.findUrl(bundle?.getString(key))?.let { return it }
        }
        intent.extras?.let { extras ->
            for (key in extras.keySet()) {
                UrlUtil.findUrl(runCatching { extras.get(key)?.toString() }.getOrNull())?.let { return it }
            }
        }
        bundle?.let { b ->
            for (key in b.keySet()) {
                UrlUtil.findUrl(runCatching { b.get(key)?.toString() }.getOrNull())?.let { return it }
            }
        }
        return null
    }

    private fun targetLooksWeb(target: String?): Boolean {
        if (target == null) return false
        val t = target.lowercase()
        return t.contains("webview") || t.contains("browser") || t.contains("webactivity") ||
            t.contains("webcontainer") || t.contains("immerse") || t.contains("hybrid")
    }

    /**
     * 空壳中转页兜底：递归挖 Intent / Bundle 里的所有链接，排除中转域名本身和当前 data，
     * 优先取名字像链接的字段（url / target / link…）。
     *
     * 三层都要进：QQ 邮箱把目标地址塞在 extra 的 `i.arg_safe_check_params` 里，它是
     * **HashMap**（toString 以 `{` 开头），旧实现只递归 Bundle、见到 `{` 就跳过，于是
     * 一律判成空壳中转页放行——邮件里的链接全部变成「不拦截、在邮箱内打开」。
     * 现在 Bundle / Map / 集合 / 数组 / JSON 字符串都展开。
     *
     * 两个坑都是实操踩出来的：
     * - QQ 的 ARK 卡片（邮件提醒、公众号、支付卡）会往 extras 塞 `h5_ark_check_config`
     *   这类 JSON，里面是 `cdn.ark.qq.com/devtools/...` 的脚本地址。取出来就会把用户
     *   点的那封邮件换成一个 js 文件，表现成「点了没反应」；
     * - 所以：键名带 config 的整段不看，静态资源后缀也跳过，长度过大的值不解析。
     * 挖不到就返回 null，让调用方保持原地址（原地址至少是用户点的那条）。
     */
    private fun pickRealUrl(intent: Intent, bundle: Bundle?, relayUrl: String): String? {
        val candidates = ArrayList<Pair<String, String>>() // key -> url
        collectCandidates("", intent.extras, 0, relayUrl, candidates)
        collectCandidates("", bundle, 0, relayUrl, candidates)
        if (candidates.isEmpty()) return null
        val preferred = candidates.firstOrNull { (key, _) ->
            key.substringAfterLast('.').lowercase() in URL_KEYS
        }
        return (preferred ?: candidates.first()).second
    }

    /** 遍历一层 Bundle；键名带 config 的是 ARK 卡片的脚本配置，整段不看。 */
    private fun collectCandidates(
        prefix: String,
        b: Bundle?,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (b == null || depth > 3) return
        for (k in b.keySet()) {
            if (k.contains("config", true)) continue
            val v = runCatching { b.get(k) }.getOrNull() ?: continue
            collectValue("$prefix$k", v, depth, relayUrl, out)
        }
    }

    /** 把任意值展开继续找：Bundle / Map / 集合 / 数组 / JSON 对象与数组 / 字符串。 */
    private fun collectValue(
        key: String,
        v: Any?,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (v == null || depth > 5) return
        when (v) {
            is Bundle -> collectCandidates("$key.", v, depth + 1, relayUrl, out)
            is Map<*, *> -> for ((mk, mv) in v) collectValue("$key.$mk", mv, depth + 1, relayUrl, out)
            is Iterable<*> -> {
                var i = 0
                for (item in v) {
                    collectValue("$key[$i]", item, depth + 1, relayUrl, out)
                    i++
                }
            }
            is Array<*> -> v.forEachIndexed { i, item ->
                collectValue("$key[$i]", item, depth + 1, relayUrl, out)
            }
            is org.json.JSONObject -> for (mk in v.keys()) {
                collectValue("$key.$mk", v.opt(mk), depth + 1, relayUrl, out)
            }
            is org.json.JSONArray -> for (i in 0 until v.length()) {
                collectValue("$key[$i]", v.opt(i), depth + 1, relayUrl, out)
            }
            is CharSequence -> addCandidate(key, v.toString(), depth, relayUrl, out)
            else -> {
                val text = runCatching { v.toString() }.getOrNull() ?: return
                addCandidate(key, text, depth, relayUrl, out)
            }
        }
    }

    /** 从一段文本里取候选链接：JSON 先解析再展开，纯文本直接找 http。 */
    private fun addCandidate(
        key: String,
        text: String,
        depth: Int,
        relayUrl: String,
        out: MutableList<Pair<String, String>>,
    ) {
        if (text.isBlank() || text.length > 8192) return
        val head = text.trimStart()
        if (head.startsWith("{") || head.startsWith("[")) {
            val node = runCatching { org.json.JSONTokener(head).nextValue() }.getOrNull()
            if (node != null) {
                collectValue(key, node, depth + 1, relayUrl, out)
                return
            }
        }
        val url = UrlUtil.findUrl(text) ?: return
        if (url == relayUrl) return
        if (UrlUtil.isRelayHost(url)) return
        if (isStaticAsset(url)) return
        out.add(key to url)
    }

    /** 配置里夹带的脚本/图片地址：拦到这些等于没拦，还不如保持原链接。 */
    private fun isStaticAsset(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".map") ||
            path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
            path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".svg") ||
            path.endsWith(".json")
    }

    /** 诊断用：把 extras 里每个字段和值的前 260 个字符打出来（只在空壳中转页这一支调用）。 */
    private fun dumpExtras(intent: Intent, bundle: Bundle?): String {
        val sb = StringBuilder()
        fun put(prefix: String, k: String, v: Any?) {
            if (sb.length > 1400) return
            val text = runCatching { v?.toString() }.getOrNull() ?: return
            if (sb.isNotEmpty()) sb.append(" | ")
            sb.append(prefix).append(k).append('=').append(text.take(260))
        }
        intent.extras?.let { e ->
            for (k in e.keySet()) put("i.", k, runCatching { e.get(k) }.getOrNull())
        }
        bundle?.let { b ->
            for (k in b.keySet()) put("b.", k, runCatching { b.get(k) }.getOrNull())
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    /**
     * 构造「把 [url] 交给浏览器」的 Intent：开关打开且浏览器支持时用 Custom Tabs，否则普通 VIEW。
     *
     * 两边必须长一样——`FLAG_ACTIVITY_NEW_TASK` 和 [Constants.EXTRA_GUARD] 缺一不可，
     * 后者是防止自己的 hook 再拦一遍造成死循环。
     * Custom Tabs 构造失败（浏览器不支持 / 链接不是层级 URL）时静默回退普通 VIEW，
     * 用户看到的仍然是「浏览器打开了网页」。
     */
    private fun browserIntent(context: Context, url: String): Intent {
        if (customTabsEnabled) {
            val custom = CustomTabs.intent(context, url, browserPkg)
            if (custom != null) {
                // 不加 FLAG_ACTIVITY_NEW_TASK：官方要求启动 Custom Tab 时由调用方
                // 不要设 NEW_TASK / NEW_DOCUMENT，否则它会另起一个任务、返回时回不到宿主。
                // 需要 NEW_TASK 的场景（[openExternalDetached]）在那边单独补。
                i("open external via=customtabs url=$url")
                return custom
            }
            d("custom tabs unavailable, fallback to view url=$url")
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(Constants.EXTRA_GUARD, true)
        }
    }

    private fun openExternal(activity: Activity, url: String) {
        runCatching {
            val view = browserIntent(activity, url)
            // Application context 不够：QQ 换过 Instrumentation，execStartActivity 里还会弹
            // 「即将离开QQ 打开其他应用」的确认框。这里直接走 Binder 调 ActivityTaskManager。
            if (!startExternalDirect(activity, view)) {
                // 回退到 context.startActivity：Application context 必须 NEW_TASK。
                // view 可能是 Custom Tabs 分支（刻意没带 NEW_TASK），这里补一份副本，
                // 不污染 activity.startActivity 那条分支。
                val ctx = activity.applicationContext
                if (ctx != null) {
                    ctx.startActivity(Intent(view).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else {
                    activity.startActivity(view)
                }
            }
        }.onFailure { Log.w(TAG, "open external failed", it) }
    }

    /**
     * 宿主 Activity 已经结束时的兜底：拿 application context 直接把链接交给浏览器。
     *
     * 这时候走不了 [startExternalDirect]（要宿主 Activity 的 AppThread），也没有宿主的
     * Instrumentation 可绕，只能按最普通的方式起一次 ACTION_VIEW。失败也无所谓——
     * 至少不是静默什么都没发生。
     */
    private fun openExternalDetached(context: Context, url: String) {
        runCatching {
            val view = browserIntent(context, url)
            // 用 Application context 启动必须带 NEW_TASK（Custom Tabs 分支在上面刻意没加）
            view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.applicationContext.startActivity(view)
            i("open detached (activity gone) url=$url")
        }.onFailure { Log.w(TAG, "open external (detached) failed", it) }
    }

    /**
     * 直接用 Binder 调 ActivityTaskManager.startActivity 启动外部应用。
     *
     * QQ 把 Instrumentation 换成了自己的实现（execStartActivity 里做「即将离开QQ」确认），
     * 所以 Activity / Application context 的 startActivity 都会被它拦一道；只有绕过
     * 应用层的 Instrumentation、直接走系统服务才能不弹框。
     */
    private fun startExternalDirect(activity: Activity, intent: Intent): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        return runCatching {
            // 宿主进程里非 SDK 接口默认受 hidden API 限制，先尝试解除
            runCatching {
                val vm = Class.forName("dalvik.system.VMRuntime").getMethod("getRuntime").invoke(null)
                vm?.javaClass?.getMethod("setHiddenApiExemptions", Array<String>::class.java)
                    ?.invoke(vm, arrayOf("Landroid/app/", "Landroid/os/", "Landroid/content/"))
            }
            val atm = Class.forName("android.app.ActivityTaskManager")
            val service = atm.getMethod("getService").invoke(null) ?: return false
            val atClass = Class.forName("android.app.ActivityThread")
            val appThread = atClass.getDeclaredField("mAppThread").apply { isAccessible = true }
                .get(atClass.getMethod("currentActivityThread").invoke(null))
            val method = service.javaClass.methods
                .filter { it.name == "startActivity" && it.parameterTypes.size >= 10 }
                .maxByOrNull { it.parameterTypes.size } ?: return false
            val types = method.parameterTypes
            val intentIdx = types.indexOfFirst { it == Intent::class.java }
            val callingPkgIdx = types.indexOfFirst { it == String::class.java }
            var intSeen = 0
            val args = types.mapIndexed { index, t ->
                when {
                    t.name == "android.app.IApplicationThread" -> appThread
                    t == Intent::class.java -> intent
                    t == String::class.java -> when (index) {
                        callingPkgIdx -> activity.packageName
                        // intent 后面紧邻的那个 String 是 resolvedType。
                        // ACTION_VIEW 有 data，留空也能解析；但 ACTION_SEND 只有 type、
                        // 没有 data，resolvedType 再留空系统就找不到目标，表现是「点了没反应」。
                        intentIdx + 1 -> intent.type
                        else -> null
                    }
                    // 第一个 int 是 requestCode，第二个是 flags
                    t == Int::class.javaPrimitiveType -> if (intSeen++ == 1) intent.flags else 0
                    t == Long::class.javaPrimitiveType -> 0L
                    t == Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }.toTypedArray()
            method.invoke(service, *args)
            Log.i(TAG, "start external via ATM: ${intent.data}")
            true
        }.onFailure { Log.w(TAG, "ATM start failed, fallback to context", it) }.getOrDefault(false)
    }
    /** 默认落点：可用区域中部偏下，单手拇指的自然位置。 */
    private val DEFAULT_CHOOSER_RATIO = 0.5f to 0.62f

    /** 阴影留白：阴影在这个范围内自绘，窗口尺寸 = 胶囊尺寸 + 2 × 留白。 */
    private const val CHOOSER_SHADOW_DP = 10

    /** 未长按时允许的手指抖动范围，超过就判定为「在滑动列表」而不是在按胶囊。 */
    /** 长按之后移动超过这个距离才算拖动；不到就是「长按不动」→ 右半边用浏览器 */
    private const val CHOOSER_SLOP_DP = 10

    /** 长按多久后进入拖动；只有长按到点才会拖，不按不拖。 */
    private const val CHOOSER_LONG_PRESS_MS = 250L

    /** 允许拖出屏幕的水平余量。 */
    private const val CHOOSER_OVERSCROLL_DP = 16

    /** 图标显示尺寸。 */
    private const val CHOOSER_ICON_DP = 28

    /** 宿主进程自己的位置副本（每个宿主应用各存一份，模块被冻结时兜底）。 */
    private const val LOCAL_POS_PREFS = "exlindev_chooser_pos"
    private const val LOCAL_POS_KEY = "pos"

    /** 本地值还没成功推给模块时置 true，读取时优先用本地值并后台补推。 */
    private const val LOCAL_PENDING_KEY = "pending"

    /** 选择框位置的读写口：宿主进程写不回远程配置（libxposed 在目标进程里只读），走模块的 provider。 */
    private val chooserPosUri = Uri.parse("content://${Constants.CHOOSER_POS_AUTHORITY}/pos")

    /**
     * 本进程最后已知的位置。
     *
     * 位置存在模块进程的 SharedPreferences 里，宿主进程要经 provider / 远程配置去拿；
     * 模块进程被系统回收、正在被拉起、Binder 不可用时两条路都会失败，此时直接回落
     * [DEFAULT_CHOOSER_RATIO] 就是用户看到的「弹回屏幕中间」。这里记一份本进程最近
     * 一次成功读写的位置，只在所有通道都失败时使用。
     *
     * 注意它不是缓存策略：能读到时永远用读到的值，只在全挂时兜底。
     */
    @Volatile
    private var lastKnownChooserRatio: Pair<Float, Float>? = null

    /** 解析 "rx,ry"；长度不对或不是 0~1 的浮点都算无效。 */
    private fun parseChooserRatio(raw: String?): Pair<Float, Float>? {
        val parts = raw?.split(',') ?: return null
        if (parts.size != 2) return null
        val rx = parts[0].trim().toFloatOrNull() ?: return null
        val ry = parts[1].trim().toFloatOrNull() ?: return null
        if (rx !in 0f..1f || ry !in 0f..1f) return null
        return rx to ry
    }

    /** 宿主进程自己的位置副本。模块进程被 ColorOS 冻结时 provider / 远程配置全部不可用，
     *  这里保证本应用至少还记得它上次看到的位置，不会直接跳回屏幕中间。 */
    private fun localPosPrefs(context: Context) =
        context.getSharedPreferences(LOCAL_POS_PREFS, Context.MODE_PRIVATE)

    /** 诊断输出用到的最后一个宿主 Context。 */
    @Volatile
    private var debugCtx: Context? = null

    /**
     * 诊断输出。
     *
     * proguard 的 -assumenosideeffects 会把 android.util.Log 全部删掉，System.err 在
     * HyperOS 上又看不到，所以同时追加到宿主自己的外部私有目录：
     * /sdcard/Android/data/<宿主包名>/files/nxb_pos.log
     */
    private fun dbg(msg: String) {
        System.err.println("[NXB-POS] " + msg)
        runCatching {
            val ctx = debugCtx ?: return
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            val f = java.io.File(dir, "nxb_pos.log")
            if (f.length() > 300_000L) f.writeText("")
            f.appendText(System.currentTimeMillis().toString() + " " + msg + "\n")
        }
    }

    /** 读成功后同步到内存与宿主本地副本；synced=true 表示这一份已经和全局一致。 */
    private fun rememberRatio(context: Context, ratio: Pair<Float, Float>, synced: Boolean) {
        lastKnownChooserRatio = ratio
        runCatching {
            val edit = localPosPrefs(context).edit()
                .putString(LOCAL_POS_KEY, ratio.first.toString() + "," + ratio.second.toString())
            if (synced) edit.putBoolean(LOCAL_PENDING_KEY, false)
            edit.apply()
        }
    }

    /** 把本地未同步的值在后台补推给模块，成功就清掉 pending。 */
    private fun pushPending(context: Context, raw: String?) {
        if (raw.isNullOrEmpty()) return
        runCatching {
            Thread {
                runCatching {
                    val out = context.contentResolver.call(
                        chooserPosUri,
                        "set",
                        null,
                        Bundle().apply { putString("pos", raw) },
                    )
                    if (out?.getBoolean("ok") == true) {
                        localPosPrefs(context).edit().putBoolean(LOCAL_PENDING_KEY, false).apply()
                        dbg("pending 补推成功 raw=" + raw)
                    } else {
                        dbg("pending 补推失败 raw=" + raw)
                    }
                }
            }.start()
        }
    }

    /**
     * 读选择框位置（可用区域内 0~1 的比例）。
     *
     * 顺序：本应用未同步的本地值 → provider → 远程配置 → 本地副本 → 本进程最后已知值
     * → 默认值。每级独立 try，任一级拿到有效值就返回。
     *
     * 位置的唯一权威副本在模块进程的 SharedPreferences 里，宿主只能经 provider 去拿；
     * HyperOS 的 SmartPower 会冻结模块 UID，那一瞬间 provider / 远程配置都可能失败，
     * 所以末级用本应用上次同步过的本地副本兜底，至少不会跳回屏幕中间。
     */
    private fun loadChooserRatio(context: Context): Pair<Float, Float> {
        debugCtx = context.applicationContext
        val prefs = localPosPrefs(context)
        val localRaw = runCatching { prefs.getString(LOCAL_POS_KEY, null) }.getOrNull()
        val pending = runCatching { prefs.getBoolean(LOCAL_PENDING_KEY, false) }.getOrDefault(false)

        // 0. 本应用拖过但没推给模块：先用本地值，再后台补推
        if (pending) {
            parseChooserRatio(localRaw)?.let { ratio ->
                dbg("pending 本地值优先 host=" + context.packageName + " raw=" + localRaw)
                lastKnownChooserRatio = ratio
                pushPending(context, localRaw)
                return ratio
            }
        }

        // 1. 模块的 provider：位置的唯一权威副本
        val viaProvider = runCatching {
            context.contentResolver.call(chooserPosUri, "get", null, null)?.getString("pos")
        }.onFailure { dbg("provider get 抛异常 host=" + context.packageName + ": " + it) }.getOrNull()
        dbg("provider 返回 raw=" + viaProvider)
        parseChooserRatio(viaProvider)?.let {
            rememberRatio(context, it, synced = true)
            return it
        }

        // 2. 远程配置：provider 挂了但模块进程还在时这条可能还通
        val viaRemote = runCatching {
            (remotePrefs ?: moduleRef?.getRemotePreferences(Constants.PREFS_NAME))
                ?.getString(Constants.PREFS_KEY_CHOOSER_POS, null)
        }.onFailure { dbg("remote prefs 抛异常: " + it) }.getOrNull()
        dbg("remote 返回 raw=" + viaRemote)
        parseChooserRatio(viaRemote)?.let {
            rememberRatio(context, it, synced = true)
            return it
        }

        // 3. 宿主自己的副本（上一次同步过的值）
        parseChooserRatio(localRaw)?.let {
            dbg("回落到本地副本 raw=" + localRaw)
            lastKnownChooserRatio = it
            return it
        }

        // 4. 本进程最后已知位置，最后才用默认值
        val fallback = lastKnownChooserRatio
        dbg("全部失败，fallback=" + (fallback ?: DEFAULT_CHOOSER_RATIO))
        return fallback ?: DEFAULT_CHOOSER_RATIO
    }

    private fun saveChooserRatio(context: Context, rx: Float, ry: Float) {
        debugCtx = context.applicationContext
        val safeX = rx.coerceIn(0f, 1f)
        val safeY = ry.coerceIn(0f, 1f)
        val pos = safeX.toString() + "," + safeY.toString()
        lastKnownChooserRatio = safeX to safeY

        // 先落本地并 commit，同时标记 pending：模块推不动时本应用下次仍记得拖到哪
        runCatching {
            localPosPrefs(context).edit()
                .putString(LOCAL_POS_KEY, pos)
                .putBoolean(LOCAL_PENDING_KEY, true)
                .commit()
        }

        val saved = runCatching {
            val out = context.contentResolver.call(
                chooserPosUri,
                "set",
                null,
                Bundle().apply { putString("pos", pos) },
            )
            out?.getBoolean("ok") == true
        }.onFailure { dbg("provider set 抛异常: " + it) }.getOrDefault(false)
        dbg("save pos=" + pos + " provider ok=" + saved)

        if (saved) {
            // provider 已把值写进 Settings.System，本地不再是 pending
            runCatching {
                localPosPrefs(context).edit().putBoolean(LOCAL_PENDING_KEY, false).apply()
            }
        } else {
            // provider 不可用（模块被冻结等）时退回远程配置，模块进程内自己调用仍能写进去
            val viaRemote = runCatching {
                moduleRef?.getRemotePreferences(Constants.PREFS_NAME)
                    ?.edit()
                    ?.putString(Constants.PREFS_KEY_CHOOSER_POS, pos)
                    ?.commit() == true
            }.onFailure { dbg("remote prefs 写入抛异常: " + it) }.getOrDefault(false)
            dbg("save 回退远程配置 ok=" + viaRemote)
        }
    }

    /**
     * 系统默认浏览器的图标。没设默认浏览器时 resolveActivity 会返回系统 ResolverActivity，
     * 那时拿到的图标和真实点击结果对不上，这里直接返回 null 让调用方回退到通用图标。
     */
    private fun defaultBrowserIcon(activity: Activity): Drawable? = runCatching {
        val pkg = BrowserResolver.resolve(activity) ?: return@runCatching null
        activity.packageManager.getApplicationIcon(pkg)
    }.getOrNull()

    /**
     * 横排单胶囊选择框：左段宿主应用图标（= 应用内打开），右段系统默认浏览器图标（= 外部打开）。
     *
     * 阴影不靠 elevation —— 窗口尺寸卡死时 elevation 的阴影会被窗口矩形裁掉，只剩底下一道黑边。
     * 这里照 LinkGo 的做法：View 自己留 10dp padding，在 onDraw 里用 setShadowLayer 画。
     * 圆角取内部高度的一半，所以不论胶囊多高都是正圆端头。
     */
    private fun showChooser(
        activity: Activity,
        origin: Intent,
        url: String,
        destination: DispatchRule? = null,
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            // 宿主页面已经没了：胶囊弹不出来，至少把链接交给浏览器，别吞掉
            openExternalDetached(activity, url)
            return
        }
        runCatching {
            val dark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val density = activity.resources.displayMetrics.density
            fun dp(v: Int) = (v * density + 0.5f).toInt()

            val capsuleFill = if (dark) 0xFF1C1C1E.toInt() else 0xFFFFFFFF.toInt()
            val capsuleStroke = if (dark) 0x28FFFFFF else 0x00000000
            val pressFill = if (dark) 0x1AFFFFFF else 0x0F000000
            val shadowColor = if (dark) 0x78000000 else 0x23000000
            val glyphColor = if (dark) 0xFFF5F5F7.toInt() else 0xFF111114.toInt()
            val dividerColor = if (dark) 0x1FFFFFFF else 0x12000000

            val iconPx = dp(CHOOSER_ICON_DP)

            // 把任意 Drawable（含 AdaptiveIcon）压成固定尺寸位图，ImageView 用 CENTER 就不会被放大
            fun rasterize(source: Drawable): android.graphics.Bitmap {
                val bmp = android.graphics.Bitmap.createBitmap(
                    iconPx,
                    iconPx,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
                val canvas = Canvas(bmp)
                source.setBounds(0, 0, iconPx, iconPx)
                source.draw(canvas)
                return bmp
            }

            val hostIcon = runCatching {
                activity.packageManager.getApplicationIcon(activity.packageName)
            }.getOrNull()
            val hostIconBmp = hostIcon?.let { bmp -> runCatching { rasterize(bmp) }.getOrNull() }

            // 右半边：命中去向规则时换成目标应用的图标，没命中仍是系统默认浏览器。
            // 目标没装或图标取不到时安静退回浏览器图标，不能让整个胶囊因为一次取图标失败就不弹。
            val targetPackage = destination?.target?.takeIf { it.isNotBlank() }
            val targetIcon = targetPackage?.let { pkg ->
                runCatching { activity.packageManager.getApplicationIcon(pkg) }.getOrNull()
            }
            val externalLabel = targetPackage?.let { pkg ->
                runCatching {
                    val info = activity.packageManager.getApplicationInfo(pkg, 0)
                    activity.packageManager.getApplicationLabel(info).toString()
                }.getOrNull()
            } ?: "浏览器打开"
            val browserIcon = defaultBrowserIcon(activity)
            val externalIconBmp = runCatching {
                rasterize(targetIcon ?: browserIcon ?: BrowserGlyphDrawable(glyphColor))
            }.getOrNull()

            val dialog = Dialog(activity)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

            val card = DragCapsule(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                fillColor = capsuleFill
                strokeColor = capsuleStroke
                shadowColorValue = shadowColor
            }

            /** 胶囊的一半：圆角跟着高度走，只保留朝外两侧，按下时铺一层淡色。 */
            fun segmentIcon(
                bitmap: android.graphics.Bitmap?,
                leftSide: Boolean,
                label: String,
                onClick: () -> Unit,
            ): android.widget.ImageView {
                val bg = HalfCapsuleDrawable(leftSide, 0x00000000, pressFill)
                return android.widget.ImageView(activity).apply {
                    setImageBitmap(bitmap)
                    scaleType = android.widget.ImageView.ScaleType.CENTER
                    contentDescription = label
                    background = bg
                    // 高 = 图标 28 + 上下 7×2 = 42dp，与复制气泡（22 + 10×2）等高；
                    // 左右 17dp：每半 17+28+17 = 62dp，整颗可见宽 125dp；上下仍 7dp 保持 42dp 高。
                    // 按下高亮（HalfCapsuleDrawable）内侧本来就是直角、圆角只跟高度走，改宽后自动贴合。
                    setPadding(dp(17), dp(7), dp(17), dp(7))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        // 长按（含拖动）已经被父容器处理过，这一下不再算点击
                        if (card.consumeSuppressedClick()) return@setOnClickListener
                        dialog.dismiss()
                        onClick()
                    }
                }
            }

            val insideSeg = segmentIcon(hostIconBmp, true, "应用内打开") {
                runCatching {
                    val again = Intent(origin).putExtra(Constants.EXTRA_GUARD, true)
                    activity.startActivity(again)
                }.onFailure { Log.w(TAG, "reopen inside failed", it) }
            }
            val externalSeg = segmentIcon(externalIconBmp, false, externalLabel) {
                if (destination != null) openByRule(activity, url, destination) else openExternal(activity, url)
            }
            // 右半边的「这次就想用浏览器」出口：长按 250ms 后不动、直接松手。
            // 以前是挂在 icon 上的 OnLongClickListener（500ms），既跟拖动的 250ms 打架，
            // 按不到 500ms 还会被当成普通点击直接跳目标应用，所以收到父层统一判定。
            card.onLongPressIdle = { rightSide ->
                if (rightSide) {
                    runCatching { dialog.dismiss() }
                    openExternal(activity, url)
                }
            }

            val divider = View(activity).apply { setBackgroundColor(dividerColor) }

            card.addView(
                insideSeg,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            card.addView(
                divider,
                LinearLayout.LayoutParams(dp(1), dp(20)).apply { gravity = Gravity.CENTER_VERTICAL },
            )
            card.addView(
                externalSeg,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )

            dialog.setContentView(card)
            dialog.setCanceledOnTouchOutside(true)

            val win = dialog.window ?: return@runCatching
            win.setBackgroundDrawableResource(android.R.color.transparent)
            win.setGravity(Gravity.TOP or Gravity.START)
            win.attributes = win.attributes.apply { dimAmount = 0.10f }

            val bounds = activity.windowManager.currentWindowMetrics.bounds
            val bars = activity.window?.decorView?.rootWindowInsets
                ?.getInsets(WindowInsets.Type.systemBars())
            val screenW = bounds.width()
            // Dialog 的坐标原点在状态栏下方，可用高度要扣掉系统栏
            val availH = (bounds.height() - (bars?.top ?: 0) - (bars?.bottom ?: 0)).coerceAtLeast(1)

            // 先离线测量、把位置算好再 show，否则会从屏幕正中闪一下再跳过来
            card.measure(
                View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            win.setLayout(
                card.measuredWidth.coerceAtLeast(1),
                card.measuredHeight.coerceAtLeast(1),
            )

            val shadowPad = dp(CHOOSER_SHADOW_DP)
            val overscroll = dp(CHOOSER_OVERSCROLL_DP)
            var maxX = (screenW - (card.measuredWidth - shadowPad * 2)).coerceAtLeast(0)
            var maxY = (availH - (card.measuredHeight - shadowPad * 2)).coerceAtLeast(0)

            // 对外一律用胶囊本身的视觉位置，窗口坐标 = 视觉坐标 - shadowPad
            fun applyPos(x: Int, y: Int) {
                val attrs = win.attributes
                attrs.gravity = Gravity.TOP or Gravity.START
                attrs.x = x.coerceIn(-overscroll, maxX + overscroll) - shadowPad
                attrs.y = y.coerceIn(0, maxY) - shadowPad
                win.attributes = attrs
            }

            val (ratioX, ratioY) = loadChooserRatio(activity)
            applyPos((ratioX * maxX).toInt(), (ratioY * maxY).toInt())

            dialog.show()

            // 真正上屏后按实际尺寸再校正一次边界
            card.post {
                maxX = (screenW - (card.width - shadowPad * 2)).coerceAtLeast(0)
                maxY = (availH - (card.height - shadowPad * 2)).coerceAtLeast(0)
                applyPos((ratioX * maxX).toInt(), (ratioY * maxY).toInt())
            }

            var dragStartX = 0
            var dragStartY = 0
            card.onDragStart = {
                dragStartX = win.attributes.x + shadowPad
                dragStartY = win.attributes.y + shadowPad
            }
            card.onDrag = { dx, dy -> applyPos((dragStartX + dx).toInt(), (dragStartY + dy).toInt()) }
            card.onDragEnd = {
                // 松手吸附：拖出边界或贴到边缘 16dp 以内就归位到边上
                val snap = dp(CHOOSER_OVERSCROLL_DP)
                val current = win.attributes
                var x = current.x + shadowPad
                val y = current.y + shadowPad
                if (x <= snap) x = 0 else if (x >= maxX - snap) x = maxX
                applyPos(x, y)
                val rx = if (maxX > 0) x.toFloat() / maxX else DEFAULT_CHOOSER_RATIO.first
                val ry = if (maxY > 0) y.toFloat() / maxY else DEFAULT_CHOOSER_RATIO.second
                saveChooserRatio(activity, rx, ry)
            }
        }.onFailure { Log.w(TAG, "chooser failed", it) }
    }

    /**
     * 可拖动的横排胶囊。
     *
     * 阴影在 [onDraw] 里用 setShadowLayer 自绘（而不是 elevation，后者会被窗口矩形裁成黑边），
     * 外面留 [CHOOSER_SHADOW_DP] 的 padding 当绘制区；圆角取内部高度的一半。
     *
     * 触摸：只有按住 [CHOOSER_LONG_PRESS_MS] 才会进入拖动。没长按就移动只当成「在滑动宿主列表」，
     * 仅取消长按判定、不位移胶囊，这样就不会在别人列表上滑一下就把胶囊拖走。
     */
    private class DragCapsule(context: Context) : LinearLayout(context) {

        var onDragStart: (() -> Unit)? = null
        var onDrag: ((Float, Float) -> Unit)? = null
        var onDragEnd: (() -> Unit)? = null

        private val density = resources.displayMetrics.density
        private val shadowPadPx = (CHOOSER_SHADOW_DP * density + 0.5f).toInt()
        private val dragSlop = (CHOOSER_SLOP_DP * density + 0.5f).toInt()

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
        }

        private val capsulePath = Path()
        private val capsuleRect = RectF()

        var fillColor: Int = 0
            set(value) {
                field = value
                bgPaint.color = value
                invalidate()
            }

        var strokeColor: Int = 0
            set(value) {
                field = value
                borderPaint.color = value
                invalidate()
            }

        var shadowColorValue: Int = 0
            set(value) {
                field = value
                // 填充色与阴影同色，避免路径抗锯齿边缘叠出纯黑锯齿（LinkGo 的处理）
                shadowPaint.color = value
                shadowPaint.setShadowLayer(8 * density, 0f, 2.5f * density, value)
                invalidate()
            }

        private var downRawX = 0f
        private var downRawY = 0f
        /** 250ms 长按到点：此后这一串手势归本 View 判，子 icon 不能再当点击。 */
        private var longPressed = false
        /** 长按之后真的移动超过阈值了，正在拖动位置。 */
        private var dragging = false
        /** 长按后不动松手的出口；参数 true 表示落点在右半边的 icon 上。 */
        var onLongPressIdle: ((Boolean) -> Unit)? = null
        /**
         * 按下瞬间落在右半边（按屏幕坐标与胶囊中线的位置比，不用按下后可能漂移的当前点）。
         * 之前拿 ACTION_UP 的 ev.x 跟右子 View 的 left 比，坐标系一错就会把左半边判成右边。
         */
        private var downOnRight = false
        /** 右半边已经到点直接把浏览器拉起来了，UP 时不要再重复触发一次。 */
        private var longPressFired = false

        /**
         * 父层已经处理过这串手势（长按 / 拖动），子 View 的点击要吞掉。
         * 短按（<250ms）时不会被置位，点击照常走子 View 自己的 OnClickListener。
         */
        private var suppressClick = false

        fun consumeSuppressedClick(): Boolean {
            val v = suppressClick
            suppressClick = false
            return v
        }

        /** 真正进入拖动：记一次起始窗口位置，之后每帧按相对位移跟随手指。 */
        private fun startDrag() {
            if (dragging) return
            dragging = true
            onDragStart?.invoke()
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        private val longPressRunnable = Runnable {
            if (!longPressed) {
                longPressed = true
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                // 右半边：到点这一下就直接跳系统浏览器，不用等松手。
                // 左半边不动作，继续等手指越过阈值进拖动。
                if (downOnRight) {
                    longPressFired = true
                    suppressClick = true
                    onLongPressIdle?.invoke(true)
                }
            }
        }

        init {
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
            setPadding(shadowPadPx, shadowPadPx, shadowPadPx, shadowPadPx)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            capsuleRect.set(
                paddingLeft.toFloat(),
                paddingTop.toFloat(),
                (w - paddingRight).toFloat(),
                (h - paddingBottom).toFloat(),
            )
            capsulePath.reset()
            val radius = capsuleRect.height() / 2f
            capsulePath.addRoundRect(capsuleRect, radius, radius, Path.Direction.CW)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0 || capsuleRect.height() <= 0f) return
            canvas.drawPath(capsulePath, shadowPaint)
            canvas.drawPath(capsulePath, bgPaint)
            if ((strokeColor ushr 24) != 0) canvas.drawPath(capsulePath, borderPaint)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    longPressed = false
                    longPressFired = false
                    dragging = false
                    suppressClick = false
                    // 落点只看按下瞬间，并按屏幕横坐标与胶囊中线比较：ev.rawX 是绝对坐标，
                    // 不受「父容器拦截前后坐标系是否被 offset」的影响
                    val loc = IntArray(2)
                    getLocationOnScreen(loc)
                    downOnRight = width > 0 && ev.rawX >= loc[0] + width / 2f
                    removeCallbacks(longPressRunnable)
                    postDelayed(longPressRunnable, CHOOSER_LONG_PRESS_MS)
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    val beyond = kotlin.math.abs(dx) > dragSlop || kotlin.math.abs(dy) > dragSlop
                    if (!longPressed) {
                        // 没长按就滑动：只取消长按判定，绝不位移胶囊
                        if (beyond) removeCallbacks(longPressRunnable)
                    } else if (beyond && !dragging) {
                        // 长按之后移动超过阈值才算拖动
                        startDrag()
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longPressRunnable)
            }
            // 长按到点后就由本 View 接管：子 icon 收到 CANCEL，不会再把这次当点击
            return longPressed
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && longPressed &&
                        (kotlin.math.abs(dx) > dragSlop || kotlin.math.abs(dy) > dragSlop)
                    ) {
                        // 长按已经到点、手指首次越过阈值：这一帧就开始拖。
                        // 基准点重置到当前位置，免得胶囊一瞬间跳掉阈值那 10dp。
                        startDrag()
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                    }
                    if (dragging) onDrag?.invoke(ev.rawX - downRawX, ev.rawY - downRawY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    if (dragging) {
                        dragging = false
                        longPressed = false
                        onDragEnd?.invoke()
                    } else if (longPressed) {
                        longPressed = false
                        // 长按后几乎没动：只有按在右半边才交给「系统浏览器打开」。
                        // 子 View 的点击一律吞掉，否则 up 之后它还会按普通点击再跳一次目标应用。
                        suppressClick = true
                        // 到点那次已经跳过就不再重复（右半边）；左半边到点时不动作，这里也只是吞掉点击
                        if (!longPressFired) onLongPressIdle?.invoke(downOnRight)
                    }
                }
            }
            return true
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(longPressRunnable)
            super.onDetachedFromWindow()
        }
    }

    /**
     * 胶囊的一半：只保留朝外一侧的全圆角，半径按实际高度算，所以胶囊变高变矮都贴合。
     */
    private class HalfCapsuleDrawable(
        private val leftSide: Boolean,
        private val normalColor: Int,
        private val pressedColor: Int,
    ) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val rect = RectF()
        private var pressed = false
        private var alphaValue = 255

        override fun draw(canvas: Canvas) {
            val h = bounds.height().toFloat()
            if (h <= 0f) return
            val radius = h / 2f
            rect.set(bounds)
            path.reset()
            val radii = if (leftSide) {
                floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
            } else {
                floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
            }
            path.addRoundRect(rect, radii, Path.Direction.CW)
            paint.color = withAlpha(if (pressed) pressedColor else normalColor)
            canvas.drawPath(path, paint)
        }

        private fun withAlpha(color: Int): Int {
            val a = (color ushr 24) * alphaValue / 255
            return (a shl 24) or (color and 0x00FFFFFF)
        }

        override fun isStateful(): Boolean = true

        override fun onStateChange(state: IntArray): Boolean {
            val now = state.contains(android.R.attr.state_pressed)
            if (now != pressed) {
                pressed = now
                invalidateSelf()
            }
            return true
        }

        override fun setAlpha(alpha: Int) {
            if (alphaValue == alpha) return
            alphaValue = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * 兜底用的通用浏览器图标：圆角窗口 + 顶部地址栏，单色描边，按 bounds 等比缩放。
     * 只在识别不到系统默认浏览器（例如用户设成「每次询问」）时才会用到。
     */
    private class BrowserGlyphDrawable(private val colorInt: Int) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorInt
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val size = minOf(w, h)
            val scale = size / 24f
            val offsetX = bounds.left + (w - size) / 2f
            val offsetY = bounds.top + (h - size) / 2f

            canvas.save()
            canvas.translate(offsetX, offsetY)
            paint.strokeWidth = 1.8f * scale
            val inset = 2.6f * scale
            rect.set(inset, inset, size - inset, size - inset)
            val corner = 4.2f * scale
            canvas.drawRoundRect(rect, corner, corner, paint)
            // 地址栏分隔线
            canvas.drawLine(inset + 0.4f * scale, 9.2f * scale, size - inset - 0.4f * scale, 9.2f * scale, paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
