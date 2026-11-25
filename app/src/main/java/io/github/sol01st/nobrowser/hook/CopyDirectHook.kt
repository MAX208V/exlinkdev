package io.github.sol01st.nobrowser.hook

import android.app.Application
import android.content.Intent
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
 * 小米这套的实现是一条协议调用：
 *   ActionCoreProvider.call(method, arg, extras) -> Bundle
 * 响应里 `target_out` 是一段 JSON 字符串，其中 `copyDirectData` 又是一段 JSON，
 * 结构对应 aicr 的 CopyDirectData（title / description / iconUri / intentUri）。
 * 气泡的外观和点击目标都取自这四个字段，所以改这里就能把「在小米浏览器中打开」
 * 换成规则指定的应用，且不碰系统进程、不需要任何额外权限。
 *
 * 任何一步拿不到预期结构都原样返回，最差退化成小米原本的行为。
 * 字段与类名在 aicr 4.13.2 上核对过（ActionCoreProvider 与 CopyDirectData 均未混淆）。
 */
object CopyDirectHook {

    private const val TAG = "ExLinkCopyDirect"

    private const val PROVIDER_CLASS =
        "com.xiaomi.aicr.hce_framework.protocol.action.com.xiaomi.aicr.actionprovider.ActionCoreProvider"

    /** 复制直达请求的协议标识，出现在 call() 的第一个参数里。 */
    private const val ACTION_TAG = "[com.xiaomi.aicr/context/get_copy_direct_data]"

    private var installed = false

    fun install(module: XposedModule, loader: ClassLoader) {
        if (installed) return
        installed = true
        runCatching {
            val clazz = loader.loadClass(PROVIDER_CLASS)
            val method = clazz.getDeclaredMethod(
                "call",
                String::class.java,
                String::class.java,
                Bundle::class.java,
            )
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    return runCatching { rewrite(module, chain, result) }.getOrDefault(result)
                }
            })
            module.log(Log.INFO, TAG, "hooked ActionCoreProvider.call")
        }.onFailure {
            module.log(Log.WARN, TAG, "hook unavailable: ${it.javaClass.simpleName} ${it.message}")
        }
        installBubbleProbe(module, loader)
        installLaunchHook(module, loader)
    }

    /**
     * 真正决定「点了去哪」的一层。
     *
     * 气泡点击时，cognitionService 里的 CueData 只用来画 UI；实际执行发生在
     * com.xiaomi.aicr:actionprovider 进程，那边按原始 intentUri 重新构造 Intent
     * （实测就是 pkg=com.android.browser 的 ACTION_VIEW），所以改 CueData 只能改文字和图标。
     *
     * 这里在 ContextImpl.startActivity 上做最后一道改写：data 是 http、且规则命中
     * （来源含复制）就换成目标应用的 Intent，没命中原样放行。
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
                    val rule = runCatching {
                        UrlUtil.matchDispatch(data, loadRules(module), DispatchRule.FROM_COPY)
                    }.getOrNull()
                    if (rule == null) {
                        module.log(Log.INFO, TAG, "launch pass " + intent)
                        return chain.proceed()
                    }
                    val fixed = buildIntent(rule, data)
                    module.log(
                        Log.INFO,
                        TAG,
                        "launch rewrite " + (intent.component?.packageName ?: intent.`package`) +
                            " -> " + rule.target + " (" + data + ")",
                    )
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

    /**
     * 诊断用：气泡真正渲染时拿到的 CueData 才是 UI 数据源。
     *
     * 4.13.2 上 ActionProvider 那条链没被触发（复制直达直接走决定框架），
     * 所以先挂在 BubbleView.a(CueData) 上，把实际数据打出来再决定改哪一层。
     */
    private fun installBubbleProbe(module: XposedModule, loader: ClassLoader) {
        runCatching {
            val cueClass = loader.loadClass("com.xiaomi.ai.bubble.core.model.CueData")
            val bubbleClass = loader.loadClass("com.xiaomi.ai.bubble.core.bubbleview.view.BubbleView")
            val method = bubbleClass.getDeclaredMethod("a", cueClass)
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val cue = chain.getArg(0)
                    runCatching {
                        module.log(Log.INFO, TAG, "bubble=" + describe(cue).take(1200))
                        val r = rewriteCue(module, cue)
                        module.log(Log.INFO, TAG, "rewrite result=" + r)
                    }.onFailure { module.log(Log.WARN, TAG, "rewrite cue failed: $it") }
                    return chain.proceed()
                }
            })
            module.log(Log.INFO, TAG, "bubble probe hooked")
        }.onFailure {
            module.log(Log.WARN, TAG, "bubble probe failed: ${it.javaClass.simpleName} ${it.message}")
        }
    }

    /**
     * 改 CueData：actions 里的 intentUri 决定点击去哪，display 决定气泡长什么样。
     *
     * 4.13.2 的复制直达走 resolve_intent（不是 get_copy_direct_data），
     * 所以真正要在渲染前把这一份数据换掉。
     */
    private fun rewriteCue(module: XposedModule, cue: Any?): String {
        if (cue == null) return "null cue"
        val actionsField = runCatching {
            cue.javaClass.getDeclaredField("actions").apply { isAccessible = true }
        }.getOrNull() ?: return "no actions field"
        val rawActions = runCatching { actionsField.get(cue) }.getOrNull() ?: return "actions null"
        val actions = rawActions as? List<*> ?: return "actions type=" + rawActions.javaClass.name
        if (actions.isEmpty()) return "actions empty"
        for (i in actions.indices) {
            // 4.13.2 的 actions 里是 Gson 的 JsonObject，不是 JSON 字符串
            val item = actions[i] ?: return "item $i null"
            if (!item.javaClass.name.endsWith("JsonObject")) {
                return "item $i type=" + item.javaClass.name
            }
            val inputEl = call(item, "get", "input") ?: return "item $i no input"
            val input = call(inputEl, "getAsJsonObject") ?: return "item $i input not object"
            val inEl = call(input, "get", "in") ?: return "item $i no in"
            val inObj = call(inEl, "getAsJsonObject") ?: return "item $i in not object"
            val uriEl = call(inObj, "get", "intentUri") ?: return "item $i no intentUri"
            val intentUri = call(uriEl, "getAsString") as? String
                ?: return "item $i intentUri not string"
            val url = runCatching {
                Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME).dataString
            }.getOrNull()
            if (url == null || !url.startsWith("http")) return "item $i url=" + url
            val rules = loadRules(module)
            val rule = UrlUtil.matchDispatch(url, rules, DispatchRule.FROM_COPY)
                ?: return "no rule for $url (rules=" + rules.size + ")"
            val app = currentApplication() ?: return "no app context"
            val pm = app.packageManager
            val info = runCatching { pm.getApplicationInfo(rule.target, 0) }.getOrNull()
                ?: return "target not installed: " + rule.target
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(rule.target)

            // JsonObject 本身可变，直接改字段即可，不用替换列表元素
            //
            // intentUri 尽量只替换 package，保留原来的 launchFlags / S.open_source：
            // 用 Intent.toUri 重新生成会丢掉这些参数，小米的 resolve_intent 解析失败后
            // 会退回原始 URL（也就是又进了小米浏览器）。
            val newUri = if (
                rule.action == DispatchRule.OPEN_VIEW &&
                rule.activity.isBlank() &&
                intentUri.contains("package=")
            ) {
                intentUri.replace(Regex("package=[^;]+"), "package=" + rule.target)
            } else {
                buildIntent(rule, url).toUri(Intent.URI_INTENT_SCHEME)
            }
            call(inObj, "addProperty", "intentUri", newUri)
            rewriteDisplay(cue, rule, label, module)
            return "ok " + rule.target + " (" + newUri.take(120) + ")"
        }
        return "no match"
    }

    /** 反射按方法名调用，避免直接依赖 aicr 里的 Gson 类型。 */
    private fun call(target: Any, name: String, vararg args: Any?): Any? = runCatching {
        target.javaClass.methods
            .firstOrNull { it.name == name && it.parameterCount == args.size }
            ?.invoke(target, *args)
    }.getOrNull()

    private fun rewriteDisplay(
        cue: Any,
        rule: DispatchRule,
        label: String,
        module: XposedModule,
    ) {
        val displayField = cue.javaClass.getDeclaredField("display").apply { isAccessible = true }
        val display = displayField.get(cue) ?: return
        val dClass = display.javaClass
        runCatching {
            dClass.getField("targetPackage").set(display, rule.target)
        }.onFailure { module.log(Log.WARN, TAG, "targetPackage: $it") }
        val brief = runCatching { dClass.getField("briefCard").get(display) }.getOrNull()
            ?: return module.log(Log.INFO, TAG, "no briefCard")
        val bClass = brief.javaClass
        runCatching {
            val title = bClass.getField("title").get(brief)
            title?.javaClass?.getField("text")?.set(title, "在" + label + "中打开")
        }.onFailure { module.log(Log.WARN, TAG, "title: $it") }
        // 图标必须 type 与 value 成对改：
        // aicr 的 IconLoader.d(type, value, imageView) 按 type 分派，
        // 原数据的 type 多是 "url"（抓站点 favicon），只改 value 会被当成网络地址，
        // 加载失败只能显示占位图。type="application" 的 value 就是包名，
        // 走 PackageManager.getApplicationIcon，正好是要的效果。
        runCatching {
            val iconField = bClass.getField("startIcon")
            val existing = iconField.get(brief)
            val icon = existing ?: iconField.type
                .getConstructor(String::class.java, String::class.java)
                .newInstance("application", rule.target)
                .also { iconField.set(brief, it) }
            val iconClass = icon.javaClass
            iconClass.getField("type").set(icon, "application")
            iconClass.getField("value").set(icon, rule.target)
        }.onFailure { module.log(Log.WARN, TAG, "icon: $it") }

        module.log(
            Log.INFO,
            TAG,
            "display title=" + runCatching {
                bClass.getField("title").get(brief)?.let {
                    it.javaClass.getField("text").get(it)
                }
            }.getOrNull() + " icon=" + runCatching {
                val icon = bClass.getField("startIcon").get(brief)
                    ?: return@runCatching "null"
                val c = icon.javaClass
                c.getField("type").get(icon).toString() + ":" +
                    c.getField("value").get(icon).toString()
            }.getOrElse { "err " + it.message },
        )
    }

    private fun describe(value: Any?): String {
        if (value == null) return "null"
        return runCatching {
            val sb = StringBuilder(value.javaClass.name).append('{')
            value.javaClass.declaredFields.forEach { f ->
                if (java.lang.reflect.Modifier.isStatic(f.modifiers)) return@forEach
                runCatching {
                    f.isAccessible = true
                    sb.append(f.name).append('=').append(f.get(value)).append("; ")
                }
            }
            sb.append('}').toString()
        }.getOrDefault(value.toString())
    }

    private fun rewrite(module: XposedModule, chain: XposedInterface.Chain, result: Any?): Any? {
        val action = chain.getArg(0) as? String ?: return result
        // 诊断阶段放宽到 copy_direct：先确认复制直达到底走哪条 action
        if (!action.contains("copy_direct")) return result
        module.log(Log.INFO, TAG, "call action=" + action.take(120) + " result=" + result?.javaClass?.simpleName)
        if (!action.contains(ACTION_TAG)) return result
        val response = result as? Bundle ?: return result
        module.log(Log.INFO, TAG, "bundle keys=" + response.keySet())
        val targetRaw = response.get("target_out")
        module.log(Log.INFO, TAG, "target_out=" + targetRaw?.javaClass?.simpleName)
        val targetText = response.getString("target_out") ?: return result
        val target = JSONObject(targetText)
        val copyDirectText = target.optString("copyDirectData", "")
        if (copyDirectText.isBlank()) {
            module.log(Log.INFO, TAG, "no copyDirectData, keys=" + target.keys().asSequence().toList())
            return result
        }
        val copyDirect = JSONObject(copyDirectText)
        val rawIntent = copyDirect.optString("intentUri", "")
        if (rawIntent.isBlank()) {
            module.log(Log.INFO, TAG, "no intentUri, keys=" + copyDirect.keys().asSequence().toList())
            return result
        }
        val url = runCatching {
            Intent.parseUri(rawIntent, Intent.URI_INTENT_SCHEME).dataString
        }.getOrNull()?.takeIf { it.startsWith("http") }
        if (url == null) {
            module.log(Log.INFO, TAG, "url parse failed: " + rawIntent.take(160))
            return result
        }

        val rules = loadRules(module)
        val rule = UrlUtil.matchDispatch(url, rules, DispatchRule.FROM_COPY)
        if (rule == null) {
            module.log(Log.INFO, TAG, "no rule for $url (rules=${rules.size})")
            return result
        }
        val app = currentApplication() ?: return result
        val pm = app.packageManager
        val info = runCatching { pm.getApplicationInfo(rule.target, 0) }.getOrNull() ?: return result
        val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(rule.target)

        copyDirect.put("intentUri", buildIntent(rule, url).toUri(Intent.URI_INTENT_SCHEME))
        copyDirect.put("title", "在" + label + "中打开")
        copyDirect.put("description", "")
        if (info.icon != 0) {
            copyDirect.put("iconUri", "android.resource://" + rule.target + "/" + info.icon)
        }
        target.put("copyDirectData", copyDirect.toString())
        response.putString("target_out", target.toString())
        module.log(Log.INFO, TAG, "copy direct -> " + rule.target + " (" + url + ")")
        return response
    }

    /** 规则在每次命中时现读，改了规则不用等 aicr 重启。 */
    private fun loadRules(module: XposedModule): List<DispatchRule> = runCatching {
        val prefs = module.getRemotePreferences(Constants.PREFS_NAME)
        RulesCodec.decodeDispatch(prefs.getString(Constants.PREFS_KEY_RULES, null))
    }.getOrDefault(emptyList())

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
