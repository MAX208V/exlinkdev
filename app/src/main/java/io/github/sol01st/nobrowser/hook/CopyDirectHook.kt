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
        installClipboardTrigger(module, loader)
    }

    // ---------------------------------------------------------------- 插入第二条气泡

    private fun installBubbleInsert(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val repo = loader.loadClass(BUBBLE_REPO)
            val method = insertMethod(repo) ?: error("insert method not found")
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    // 官方那条要在渲染前改：g() 里就把 cue 交给视图了，proceed 之后再改字段对已画的
                    // 标题/图标无效（第一版放 after 就是这个原因，气泡永远显示小米浏览器）。
                    val pending = chain.args.getOrNull(0) as? List<*>
                    if (pending != null) {
                        runCatching { rewriteOfficialBubbles(module, pending) }
                            .onFailure { module.log(Log.WARN, TAG, "rewrite official failed: $it") }
                    }
                    return chain.proceed()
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

    private fun rewriteOfficialBubbles(module: XposedModule, cues: List<*>) {
        val settings = loadSettings(module)
        if (!settings.fixBrowser) return
        for (cue in cues) {
            if (cue == null) continue
            rewriteOfficialBrowser(module, cue, settings)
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

    /** 我们插入的那几条气泡的视图，用来在 onTouchEvent 里区分能不能拖。 */
    private val ourBubbles: MutableSet<Any> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Any, Boolean>())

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
                        // 双保险：g() 里改一次，真正绑到视图前再改一次。
                        // BubbleView.a(CueData) 是设置气泡内容的地方，这里改一定会生效。
                        rewriteOfficialBrowser(module, chain.getArg(0) ?: return@runCatching, loadSettings(module))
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
        ourBubbles.add(view)
        module.log(Log.INFO, TAG, "drag registered")
        module.log(
            Log.INFO,
            TAG,
            "drag attached: cue=" + cueId.takeLast(18) + " y=" + saved.second.toInt() +
                " view=" + view.javaClass.simpleName,
        )
    }

    /** 拖动状态：按 view 存一份，长按 220ms 之后才进入拖动。 */
    private class DragState {
        var downY = 0f
        var baseY = 0f
        var armed = false
        var dragging = false
        var arm: Runnable? = null
    }

    private val dragStates = java.util.WeakHashMap<android.view.View, DragState>()

    /**
     * 直接 hook BubbleView.onTouchEvent，而不是 setOnTouchListener。
     *
     * aicr 自己在 onTouchEvent 里处理点击和滑动，listener 返回 false 之后事件会被它消费，
     * 长按期间很难抢到后续 MOVE（上一版拖不动就是这个原因）。
     */
    private fun installBubbleTouch(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val bubbleClass =
                loader.loadClass("com.xiaomi.ai.bubble.core.bubbleview.view.BubbleView")
            val method = bubbleClass.getDeclaredMethod(
                "onTouchEvent",
                android.view.MotionEvent::class.java,
            )
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val view = chain.thisObject
                    val event = chain.getArg(0) as? android.view.MotionEvent
                    if (view is android.view.View && event != null && ourBubbles.contains(view)) {
                        val consumed = runCatching { handleDrag(module, view, event) }
                            .getOrDefault(false)
                        if (consumed) return true
                    }
                    return chain.proceed()
                }
            })
            module.log(Log.INFO, TAG, "bubble touch hooked")
        }.onFailure {
            module.log(
                Log.WARN,
                TAG,
                "bubble touch unavailable: ${it.javaClass.simpleName} ${it.message}",
            )
        }
    }

    private fun handleDrag(
        module: XposedModule,
        view: android.view.View,
        event: android.view.MotionEvent,
    ): Boolean {
        val state = dragStates.getOrPut(view) { DragState() }
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                state.downY = event.rawY
                state.baseY = view.translationY
                state.armed = false
                state.dragging = false
                val arm = Runnable { state.armed = true }
                state.arm = arm
                view.postDelayed(arm, 220)
                module.log(Log.INFO, TAG, "drag down")
                return false
            }

            android.view.MotionEvent.ACTION_MOVE -> {
                if (!state.armed) {
                    val slop = 8f * view.resources.displayMetrics.density
                    if (kotlin.math.abs(event.rawY - state.downY) > slop) {
                        state.arm?.let { view.removeCallbacks(it) }
                    }
                    return false
                }
                state.dragging = true
                val limit = view.resources.displayMetrics.heightPixels.toFloat()
                view.translationY = (state.baseY + event.rawY - state.downY).coerceIn(-limit, limit)
                return true
            }

            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL,
            -> {
                state.arm?.let { view.removeCallbacks(it) }
                state.armed = false
                val moved = state.dragging
                state.dragging = false
                if (moved) {
                    writeBubbleOffset(0f, view.translationY)
                    module.log(Log.INFO, TAG, "bubble moved y=" + view.translationY.toInt())
                    return true
                }
                return false
            }
        }
        return false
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

    // ---------------------------------------------------------------- 剪贴板触发（自绘气泡）

    /** 同一段文本 2 秒内只弹一次：系统写入侧和 aicr 读取侧会各来一次。 */
    private var lastClipText: String = ""
    private var lastClipAt: Long = 0L

    /**
     * aicr 读剪贴板时触发，不需要系统框架作用域。
     *
     * 每次复制 aivs 都会读一次剪贴板（日志可证），所以这条兜底已经能覆盖日常使用；
     * 勾了系统框架时还会额外挂 [installSystemClipboardTrigger]，两条都在时靠去重合并。
     */
    private fun installClipboardTrigger(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val cm = loader.loadClass("android.content.ClipboardManager")
            val method = cm.getDeclaredMethod("getPrimaryClip")
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    runCatching { notifyClipboard(module, textOf(result)) }
                    return result
                }
            })
            module.log(Log.INFO, TAG, "clipboard trigger hooked (aicr)")
        }.onFailure {
            module.log(Log.WARN, TAG, "clipboard trigger failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /** system_server 侧的剪贴板写入触发（作用域要勾「系统框架」）。 */
    fun installSystemClipboardTrigger(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val cls = loader.loadClass("com.android.server.clipboard.ClipboardService")
            var count = 0
            cls.declaredMethods.filter {
                it.name.startsWith("setPrimaryClip") &&
                    it.parameterTypes.any { p ->
                        android.content.ClipData::class.java.isAssignableFrom(p)
                    }
            }.forEach { method ->
                module.hook(method).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        runCatching {
                            chain.args.forEach { arg ->
                                if (arg is android.content.ClipData) {
                                    notifyClipboard(module, textOf(arg))
                                }
                            }
                        }
                        return chain.proceed()
                    }
                })
                count++
            }
            module.log(Log.INFO, TAG, "system clipboard hooked: $count")
        }.onFailure {
            module.log(Log.WARN, TAG, "system clipboard failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /**
     * 从剪贴板内容里取链接。
     *
     * 分享出来的文本几乎都是「标题 + 链接」这种格式（淘宝、京东、抖音、小红书都是），
     * 直接要求整段以 http 开头会一条都匹配不上，所以这里抓正文里的第一段 http(s) 链接。
     */
    private fun textOf(value: Any?): String? = runCatching {
        val clip = value as? android.content.ClipData ?: return@runCatching null
        if (clip.itemCount == 0) return@runCatching null
        val item = clip.getItemAt(0)
        val raw = item.text?.toString()
            ?: item.coerceToText(anyContext() ?: return@runCatching null)?.toString()
        val text = raw?.trim() ?: return@runCatching null
        val link = Regex("https?://[^\\s\\u4e00-\\u9fa5]+").find(text)?.value ?: text
        link.trim().takeIf { it.startsWith("http") && it.length <= 4096 }
    }.getOrNull()

    private fun notifyClipboard(module: XposedModule, text: String?) {
        if (text.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        if (text == lastClipText && now - lastClipAt < 2000) return
        lastClipText = text
        lastClipAt = now
        val settings = loadSettings(module)
        if (!settings.bubble) return
        val rule = UrlUtil.matchDispatch(text, settings.rules, DispatchRule.FROM_COPY) ?: return
        showBubble(module, rule.target, text)
    }

    private fun showBubble(module: XposedModule, pkg: String, url: String) {
        val app = anyContext() ?: return
        runCatching {
            val extras = Bundle().apply {
                putString("url", url)
                putString("pkg", pkg)
            }
            val identity = android.os.Binder.clearCallingIdentity()
            try {
                app.contentResolver.call(
                    Uri.parse("content://" + Constants.CHOOSER_POS_AUTHORITY + "/show"),
                    "show",
                    null,
                    extras,
                )
                module.log(Log.INFO, TAG, "bubble show -> " + pkg)
            } finally {
                android.os.Binder.restoreCallingIdentity(identity)
            }
        }.onFailure { module.log(Log.WARN, TAG, "show bubble failed: $it") }
    }

    /** system_server 里拿不到 Application，退回 ActivityThread.getSystemContext()。 */
    private fun anyContext(): android.content.Context? {
        currentApplication()?.let { return it }
        return runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as? android.content.Context
        }.getOrNull()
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
        val bubble: Boolean,
    )

    /** 规则与设置每次都现读，改了马上生效，不用等 aicr 重启。 */
    private fun loadSettings(module: XposedModule): Settings = runCatching {
        val prefs = module.getRemotePreferences(Constants.PREFS_NAME)
        val json = prefs.getString(Constants.PREFS_KEY_RULES, null)
        Settings(
            RulesCodec.decodeDispatch(json),
            RulesCodec.fixBrowserOf(json),
            RulesCodec.browserPkgOf(json),
            RulesCodec.bubbleOverlayOf(json),
        )
    }.getOrElse { Settings(emptyList(), true, "", false) }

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
