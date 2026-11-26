package io.github.sol01st.nobrowser.hook

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RulesCodec
import io.github.sol01st.nobrowser.core.UrlUtil
import org.json.JSONObject

/**
 * 接管 HyperOS 的「复制直达」气泡（com.xiaomi.aicr，小米澎湃 AI 引擎）。
 *
 * 设计目标是「官方气泡原样保留，我们自己再叠一条」：
 *
 * 1. 官方那条不碰 —— 改 CueData 只能改 UI，点击执行在 :actionprovider 进程里
 *    按原始 intentUri 重建 Intent，改了也没用。现在改成在它入队后追加一条自己的。
 * 2. 追加的气泡用 Gson 深拷贝官方 cue（字段结构天然兼容），只换标题、图标、
 *    cueId，并在 intentUri 里塞一个 S.exlink_redirect=1 标记。
 *    气泡样式与位置完全由 aicr 自己排布，不需要悬浮窗权限。
 * 3. 点击时在 ContextImpl.startActivity 上分两路：
 *    带标记的 → 换成规则目标应用；不带标记的（官方那条）→ 按设置换浏览器。
 *
 * 类名 gn0 / 方法 g 是 aicr 4.13.2 的混淆结果（日志 tag 即为 BubbleRepository）。
 * 任何一步失败都原样放行，最差退化成小米原本的行为。
 */
object CopyDirectHook {

    private const val TAG = "ExLinkCopyDirect"

    /** 气泡仓库类（4.13.2 混淆名）。 */
    private const val BUBBLE_REPO = "gn0"

    /** gn0.g(List<CueData>, kr3)：cue 入队并决定显示哪几条。 */
    private const val BUBBLE_INSERT = "g"

    private var installed = false

    /** 防止自己插入的 cue 再次触发插入（同一线程递归保护）。 */
    private val inserting = ThreadLocal<Boolean>()

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        installed = true
        installLaunchHook(module, loader)
        installBubbleInsert(module, loader)
        installBubbleDrag(module, loader)
    }

    // ---------------------------------------------------------------- 插入第二条气泡

    private fun installBubbleInsert(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val repo = loader.loadClass(BUBBLE_REPO)
            val method = insertMethod(repo) ?: error("insert method not found")
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    runCatching { addExtraBubbles(module, chain) }
                        .onFailure { module.log(Log.WARN, TAG, "insert extra failed: $it") }
                    return result
                }
            })
            module.log(Log.INFO, TAG, "bubble insert hooked")
        }.onFailure {
            module.log(
                Log.WARN,
                TAG,
                "bubble insert unavailable: ${it.javaClass.simpleName} ${it.message}",
            )
        }
    }

    private fun insertMethod(cls: Class<*>): java.lang.reflect.Method? =
        cls.declaredMethods.firstOrNull {
            it.name == BUBBLE_INSERT &&
                it.parameterCount == 2 &&
                List::class.java.isAssignableFrom(it.parameterTypes[0])
        }

    /**
     * 官方 cue 入队后，按规则再补一条。
     *
     * 官方那条的目标已经是规则目标时不补（此时它本身就是「在夸克网盘中打开」+ 应用图标，
     * 再叠一条完全一样的气泡没有意义）。
     */
    private fun addExtraBubbles(module: XposedModule, chain: XposedInterface.Chain) {
        if (inserting.get() == true) return
        val args = chain.args
        if (args.size < 2) return
        val cues = args[0] as? List<*> ?: return
        val repo = chain.thisObject ?: return
        val settings = loadSettings(module)
        if (settings.rules.isEmpty()) return
        val method = insertMethod(repo.javaClass) ?: return

        for (cue in cues) {
            if (cue == null) continue
            val url = intentUrlOf(cue) ?: continue
            val rule = UrlUtil.matchDispatch(url, settings.rules, DispatchRule.FROM_COPY) ?: continue
            // 先按设置把官方那条的浏览器换掉（只动 targetPackage 是小米浏览器的 cue）
            rewriteOfficialBrowser(module, cue, settings)
            if (officialTarget(cue) == rule.target) {
                module.log(Log.INFO, TAG, "official bubble already targets " + rule.target)
                continue
            }
            val clone = cloneCue(module, cue, rule) ?: continue
            runCatching {
                inserting.set(true)
                method.isAccessible = true
                method.invoke(repo, listOf(clone), args[1])
                module.log(Log.INFO, TAG, "extra bubble -> " + rule.target + " (" + url + ")")
            }.onFailure { module.log(Log.WARN, TAG, "invoke insert failed: $it") }
            inserting.set(false)
        }
    }

    /**
     * 只改「打开网址」这条能力。
     *
     * 系统里那条气泡的文字和图标来自 cue 自己（targetPackage = com.android.browser），
     * 光在点击层换浏览器，用户看到的还是「在小米浏览器中打开」。这里把标题、图标、
     * intentUri 的 package 一起换掉，气泡就成了「在 Via 中打开」+ Via 图标。
     *
     * 其他能力（获取应用、拨号、短信、网盘…）的 targetPackage 不是浏览器，天然不受影响。
     */
    private fun rewriteOfficialBrowser(module: XposedModule, cue: Any, settings: Settings) {
        if (!settings.fixBrowser) return
        val browser = settings.browserPkg.ifBlank { defaultBrowser() }
        if (browser.isBlank() || browser == Constants.XIAOMI_BROWSER) return
        if (officialTarget(cue) != Constants.XIAOMI_BROWSER) return
        val label = appLabel(browser) ?: return
        runCatching {
            val display = cue.javaClass.getDeclaredField("display")
                .apply { isAccessible = true }.get(cue) ?: return
            display.javaClass.getField("targetPackage").set(display, browser)

            val brief = display.javaClass.getField("briefCard").get(display) ?: return
            brief.javaClass.getField("title").get(brief)?.let {
                it.javaClass.getField("text").set(it, "在" + label + "中打开")
            }
            val icon = brief.javaClass.getField("startIcon").get(brief)
            if (icon != null) {
                icon.javaClass.getField("type").set(icon, "application")
                icon.javaClass.getField("value").set(icon, browser)
            }

            val actions = cue.javaClass.getDeclaredField("actions")
                .apply { isAccessible = true }.get(cue) as? List<*> ?: return
            val item = actions.firstOrNull() ?: return
            val input = call(call(item, "get", "input") ?: return, "getAsJsonObject") ?: return
            val inObj = call(call(input, "get", "in") ?: return, "getAsJsonObject") ?: return
            val old = call(call(inObj, "get", "intentUri") ?: return, "getAsString") as? String
                ?: return
            if (!old.contains("package=")) return
            // 只替换 package，launchFlags / S.open_source 必须原样保留
            call(
                inObj,
                "addProperty",
                "intentUri",
                old.replace(Regex("package=[^;]+"), "package=" + browser),
            )
            module.log(Log.INFO, TAG, "official browser -> " + browser)
        }.onFailure { module.log(Log.WARN, TAG, "rewrite browser failed: $it") }
    }

    private fun appLabel(pkg: String): String? = runCatching {
        val pm = currentApplication()?.packageManager ?: return@runCatching null
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    /** 从 cue.actions[0].input.in.intentUri 里取原始链接。 */
    private fun intentUrlOf(cue: Any): String? = runCatching {
        val actions = cue.javaClass.getDeclaredField("actions").apply { isAccessible = true }
            .get(cue) as? List<*> ?: return@runCatching null
        val item = actions.firstOrNull() ?: return@runCatching null
        val inputEl = call(item, "get", "input") ?: return@runCatching null
        val input = call(inputEl, "getAsJsonObject") ?: return@runCatching null
        val inEl = call(input, "get", "in") ?: return@runCatching null
        val inObj = call(inEl, "getAsJsonObject") ?: return@runCatching null
        val uriEl = call(inObj, "get", "intentUri") ?: return@runCatching null
        val intentUri = call(uriEl, "getAsString") as? String ?: return@runCatching null
        Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME).dataString
            ?.takeIf { it.startsWith("http") }
    }.getOrNull()

    /** 官方 cue 的 display.targetPackage，用来判重。 */
    private fun officialTarget(cue: Any): String? = runCatching {
        val display = cue.javaClass.getDeclaredField("display").apply { isAccessible = true }
            .get(cue) ?: return@runCatching null
        display.javaClass.getField("targetPackage").get(display) as? String
    }.getOrNull()

    /**
     * 深拷贝官方 cue 并改成「打开 XX」。
     *
     * 用 Gson 序列化再反序列化，字段增删都能跟随版本，不用手写每个属性。
     * intentUri 只加一个标记 extra，package 仍指向浏览器 —— 点击时由
     * startActivity 那一层换成规则目标，这样官方和我们的两条互不影响。
     */
    private fun cloneCue(module: XposedModule, cue: Any, rule: DispatchRule): Any? {
        val app = currentApplication() ?: return null
        val pm = app.packageManager
        val info = runCatching { pm.getApplicationInfo(rule.target, 0) }.getOrNull() ?: return null
        val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(rule.target)

        // 模块自身不依赖 Gson，用 aicr 里的那一份（cue 的 classloader 一定看得到）
        val raw = cueToJson(cue) ?: return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        root.put("cueId", root.optString("cueId") + "#exlink_" + System.currentTimeMillis())

        val display = root.optJSONObject("display") ?: return null
        display.put("targetPackage", rule.target)
        display.optJSONObject("briefCard")?.let { brief ->
            brief.optJSONObject("title")?.put("text", "打开" + label)
            brief.put(
                "startIcon",
                JSONObject().put("type", "application").put("value", rule.target),
            )
        }

        val actions = root.optJSONArray("actions")
        if (actions == null || actions.length() == 0) return null
        val input = actions.optJSONObject(0)
            ?.optJSONObject("input")
            ?.optJSONObject("in") ?: return null
        val oldUri = input.optString("intentUri", "")
        val tail = oldUri.lastIndexOf(";end")
        if (tail < 0) return null
        // 保留原串里的 launchFlags / open_source，只在 end 前追加标记
        input.put(
            "intentUri",
            oldUri.substring(0, tail) + ";S." + Constants.EXTRA_CD_REDIRECT + "=1" +
                oldUri.substring(tail),
        )

        return jsonToCue(root.toString(), cue.javaClass)
            ?: run {
                module.log(Log.WARN, TAG, "clone cue failed")
                null
            }
    }

    /** 用 aicr 自带的 Gson 把 cue 序列化成 JSON。 */
    private fun cueToJson(cue: Any): String? = runCatching {
        val gsonClass = cue.javaClass.classLoader.loadClass("com.google.gson.Gson")
        val gson = gsonClass.getDeclaredConstructor().newInstance()
        gsonClass.getMethod("toJson", Any::class.java).invoke(gson, cue) as? String
    }.getOrNull()

    private fun jsonToCue(json: String, cls: Class<*>): Any? = runCatching {
        val gsonClass = cls.classLoader.loadClass("com.google.gson.Gson")
        val gson = gsonClass.getDeclaredConstructor().newInstance()
        gsonClass.getMethod("fromJson", String::class.java, Class::class.java)
            .invoke(gson, json, cls)
    }.getOrNull()

    // ---------------------------------------------------------------- 拖动我们那条气泡

    /** 我们自己插入的 cue 的 cueId 都带这个后缀。 */
    private const val EXLINK_ID_TAG = "#exlink_"

    /** 已装过拖动的视图，避免 setCue 重复执行时反复包装。 */
    private val dragAttached = java.util.WeakHashMap<Any, Boolean>()

    /**
     * 只有我们那条气泡可以拖：长按 260ms 之后开始跟随手指，松手把偏移写回 provider。
     *
     * aicr 的气泡窗口本身就是全屏（com.xiaomi.aicr.bubble.collapsed，
     * frame = 0,0-1156,2510），所以在窗口内平移视图不会被裁掉，不需要悬浮窗权限。
     * 短按照旧走 onTouchEvent 的点击逻辑（listener 返回 false 不消费事件）。
     */
    private fun installBubbleDrag(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val cueClass = loader.loadClass("com.xiaomi.ai.bubble.core.model.CueData")
            val bubbleClass =
                loader.loadClass("com.xiaomi.ai.bubble.core.bubbleview.view.BubbleView")
            val method = bubbleClass.declaredMethods.firstOrNull {
                it.name == "a" && it.parameterCount == 1 && it.parameterTypes[0] == cueClass
            } ?: error("setCue not found")
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    runCatching {
                        maybeAttachDrag(module, chain.thisObject, chain.getArg(0))
                    }.onFailure { module.log(Log.WARN, TAG, "attach drag failed: $it") }
                    return chain.proceed()
                }
            })
            module.log(Log.INFO, TAG, "bubble drag hooked")
        }.onFailure {
            module.log(Log.WARN, TAG, "bubble drag unavailable: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    private fun maybeAttachDrag(module: XposedModule, view: Any?, cue: Any?) {
        if (view !is android.view.View) return
        val cueId = runCatching {
            cue?.javaClass?.getDeclaredField("cueId")?.apply { isAccessible = true }?.get(cue) as? String
        }.getOrNull() ?: return
        if (!cueId.contains(EXLINK_ID_TAG)) return
        if (dragAttached[view] == true) return
        dragAttached[view] = true

        val saved = readBubbleOffset()
        view.translationX = 0f
        view.translationY = saved.second
        attachDrag(module, view)
        module.log(
            Log.INFO,
            TAG,
            "drag attached: cue=" + cueId.takeLast(18) + " y=" + saved.second.toInt() +
                " view=" + view.javaClass.simpleName,
        )
    }

    private fun attachDrag(module: XposedModule, view: android.view.View) {
        var downX = 0f
        var downY = 0f
        var baseX = 0f
        var baseY = 0f
        var armed = false
        var dragging = false
        val arm = Runnable { armed = true }

        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    baseX = v.translationX
                    baseY = v.translationY
                    armed = false
                    dragging = false
                    v.postDelayed(arm, 260)
                    false
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!armed) {
                        val slop = 6f * v.resources.displayMetrics.density
                        if (kotlin.math.abs(ev.rawX - downX) > slop ||
                            kotlin.math.abs(ev.rawY - downY) > slop
                        ) {
                            v.removeCallbacks(arm)
                        }
                        return@setOnTouchListener false
                    }
                    dragging = true
                    val metrics = v.resources.displayMetrics
                    // 只允许上下移动：水平位置由系统排版决定，左右拖会和相邻气泡重叠
                    v.translationY = (baseY + ev.rawY - downY)
                        .coerceIn(-metrics.heightPixels.toFloat(), metrics.heightPixels.toFloat())
                    true
                }

                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL,
                -> {
                    v.removeCallbacks(arm)
                    armed = false
                    val wasDragging = dragging
                    dragging = false
                    if (wasDragging) {
                        writeBubbleOffset(v.translationX, v.translationY)
                        module.log(
                            Log.INFO,
                            TAG,
                            "bubble moved " + v.translationX.toInt() + "," + v.translationY.toInt(),
                        )
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }
        }
    }

    private fun bubbleUri(): Uri =
        Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/bubble")

    private fun readBubbleOffset(): Pair<Float, Float> {
        val app = currentApplication() ?: return 0f to 0f
        return runCatching {
            val bundle = app.contentResolver.call(bubbleUri(), "get_bubble", null, null)
            val raw = bundle?.getString("pos") ?: return 0f to 0f
            val parts = raw.split(',')
            if (parts.size != 2) return 0f to 0f
            (parts[0].trim().toFloatOrNull() ?: 0f) to (parts[1].trim().toFloatOrNull() ?: 0f)
        }.getOrDefault(0f to 0f)
    }

    private fun writeBubbleOffset(dx: Float, dy: Float) {
        val app = currentApplication() ?: return
        runCatching {
            val extras = Bundle().apply {
                putString("pos", String.format(java.util.Locale.US, "%.1f,%.1f", dx, dy))
            }
            app.contentResolver.call(bubbleUri(), "set_bubble", null, extras)
        }
    }

    // ---------------------------------------------------------------- 点击改写

    /**
     * 气泡点击时（:actionprovider 进程）的最后一道改写。
     *
     * - 我们自己那条（带 [Constants.EXTRA_CD_REDIRECT]）→ 换成规则目标应用；
     * - 官方那条（package 指小米浏览器，或隐式但来自剪贴板）→ 按设置换浏览器，
     *   跟随系统默认或用户指定的浏览器包名。
     */
    private fun installLaunchHook(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val ctxImpl = loader.loadClass("android.app.ContextImpl")
            val method = ctxImpl.getDeclaredMethod(
                "startActivity",
                Intent::class.java,
                Bundle::class.java,
            )
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val intent = chain.getArg(0) as? Intent ?: return chain.proceed()
                    val data = intent.dataString ?: intent.data?.toString()
                    if (data == null || !data.startsWith("http")) return chain.proceed()

                    val settings = loadSettings(module)
                    val fixed = if (intent.hasExtra(Constants.EXTRA_CD_REDIRECT)) {
                        val rule = UrlUtil.matchDispatch(data, settings.rules, DispatchRule.FROM_COPY)
                            ?: return chain.proceed()
                        module.log(Log.INFO, TAG, "cd jump -> " + rule.target + " (" + data + ")")
                        buildIntent(rule, data)
                    } else {
                        if (!settings.fixBrowser) return chain.proceed()
                        val current = intent.component?.packageName ?: intent.`package`
                        val fromClipboard = intent.getStringExtra("open_source") == "clipboard_open"
                        val official = current == Constants.XIAOMI_BROWSER ||
                            (current == null && fromClipboard)
                        if (!official) return chain.proceed()
                        val browser = settings.browserPkg.ifBlank { defaultBrowser() }
                        if (browser.isBlank() || browser == Constants.XIAOMI_BROWSER) {
                            return chain.proceed()
                        }
                        module.log(Log.INFO, TAG, "cd browser -> " + browser + " (" + data + ")")
                        Intent(intent).apply {
                            component = null
                            setPackage(browser)
                        }
                    }

                    val args = chain.args.toMutableList()
                    args[0] = fixed
                    return chain.proceed(args.toTypedArray())
                }
            })
            module.log(Log.INFO, TAG, "launch hook installed")
        }.onFailure {
            module.log(Log.WARN, TAG, "launch hook failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /** 当前系统默认浏览器；解析不到返回空串。 */
    private fun defaultBrowser(): String = runCatching {
        val app = currentApplication() ?: return@runCatching ""
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("http://"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        app.packageManager
            .resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName ?: ""
    }.getOrDefault("")

    // ---------------------------------------------------------------- 配置

    private class Settings(
        val rules: List<DispatchRule>,
        val fixBrowser: Boolean,
        val browserPkg: String,
    )

    /** 规则与设置每次都现读，改了马上生效，不用等 aicr 重启。 */
    private fun loadSettings(module: XposedModule): Settings = runCatching {
        val prefs = module.getRemotePreferences(Constants.PREFS_NAME)
        val json = prefs.getString(Constants.PREFS_KEY_RULES, null)
        Settings(
            RulesCodec.decodeDispatch(json),
            RulesCodec.fixBrowserOf(json),
            RulesCodec.browserPkgOf(json),
        )
    }.getOrElse { Settings(emptyList(), true, "") }

    /** 反射按方法名调用，避免直接依赖 aicr 里的 Gson 类型。 */
    private fun call(target: Any, name: String, vararg args: Any?): Any? = runCatching {
        target.javaClass.methods
            .firstOrNull { it.name == name && it.parameterCount == args.size }
            ?.invoke(target, *args)
    }.getOrNull()

    private fun buildIntent(rule: DispatchRule, url: String): Intent {
        val intent = when (rule.action) {
            DispatchRule.OPEN_SEND -> Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            DispatchRule.OPEN_SCHEME -> {
                val expanded = UrlUtil.expandDispatch(url, rule)
                Intent(Intent.ACTION_VIEW, Uri.parse(expanded.ifBlank { rule.scheme }))
            }
            else -> Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }
        if (rule.activity.isNotBlank() && rule.action != DispatchRule.OPEN_SEND) {
            intent.setClassName(rule.target, rule.activity)
        } else {
            intent.setPackage(rule.target)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    /** aicr 进程里拿 Application：ActivityThread 在所有 Android 进程都存在。 */
    private fun currentApplication(): Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? Application
    }.getOrNull()
}
