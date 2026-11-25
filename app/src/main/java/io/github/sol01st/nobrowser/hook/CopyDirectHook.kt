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
    }

    private fun rewrite(module: XposedModule, chain: XposedInterface.Chain, result: Any?): Any? {
        val action = chain.getArg(0) as? String ?: return result
        if (!action.contains(ACTION_TAG)) return result
        val response = result as? Bundle ?: return result
        val targetText = response.getString("target_out") ?: return result
        val target = JSONObject(targetText)
        val copyDirectText = target.optString("copyDirectData", "")
        if (copyDirectText.isBlank()) return result
        val copyDirect = JSONObject(copyDirectText)
        val rawIntent = copyDirect.optString("intentUri", "")
        if (rawIntent.isBlank()) return result
        val url = runCatching {
            Intent.parseUri(rawIntent, Intent.URI_INTENT_SCHEME).dataString
        }.getOrNull()?.takeIf { it.startsWith("http") } ?: return result

        val rule = UrlUtil.matchDispatch(url, loadRules(module), DispatchRule.FROM_COPY) ?: return result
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
