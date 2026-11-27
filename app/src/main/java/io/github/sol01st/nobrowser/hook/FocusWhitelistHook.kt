package io.github.sol01st.nobrowser.hook

import android.os.Bundle
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * 放开小米的焦点通知白名单。
 *
 * 背景：没有这一步，ExLink 发的 `miui.focus.param` 只会被当成普通通知，超级岛不显示；
 * 之前能弹，是因为设备上 HyperCeiler 开着「移除焦点通知白名单」替我放行了。
 *
 * 真正的判定在 SystemUI 里（`miui.systemui.notification.NotificationSettingsManager`），
 * 所以作用域要勾「系统界面」（com.android.systemui）。勾上之后由本类接管：
 *
 *  - canShowFocus()        -> true：允许所有应用发焦点通知
 *  - canCustomFocus()      -> true：允许发自定义（大卡片）形态
 *  - HyperOS 3+ 的云端授权回调 -> result_code = 0，等价于「授权通过」
 *
 * 每一步都单独 runCatching：SystemUI 崩了就是黑屏，任何失败都只能是「不生效」，
 * 绝不能把异常抛出去。
 */
object FocusWhitelistHook {

    private const val TAG = "ExLinkNoBrowser"
    private const val SETTINGS_MANAGER = "miui.systemui.notification.NotificationSettingsManager"
    private const val AUTH_CALLBACK =
        "miui.systemui.notification.auth.AuthManager\$AuthServiceCallback\$onAuthResult\$1"

    fun install(module: XposedModule, loader: ClassLoader) {
        val detail = StringBuilder()
        val a = forceTrue(module, loader, SETTINGS_MANAGER, "canShowFocus", detail)
        val b = forceTrue(module, loader, SETTINGS_MANAGER, "canCustomFocus", detail)
        val c = patchAuthResult(module, loader, detail)
        module.log(
            android.util.Log.INFO,
            TAG,
            "focus whitelist: canShowFocus=$a canCustomFocus=$b authCallback=$c | $detail",
        )
    }

    private fun forceTrue(
        module: XposedModule,
        loader: ClassLoader,
        className: String,
        methodName: String,
        detail: StringBuilder,
    ): Boolean = try {
        val cls = loader.loadClass(className)
        val candidates = cls.declaredMethods.filter { it.name == methodName }
        detail.append("[")
            .append(methodName)
            .append(" x").append(candidates.size).append(" ")
            .append(candidates.joinToString(",") { m -> m.parameterTypes.size.toString() })
            .append("] ")
        var count = 0
        candidates.filter { it.returnType == java.lang.Boolean.TYPE }.forEach { m ->
            m.isAccessible = true
            module.hook(m).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? = true
            })
            count++
        }
        count > 0
    } catch (e: Throwable) {
        detail.append("[").append(methodName).append(" ERR ")
            .append(e.javaClass.simpleName).append(": ").append(e.message).append("] ")
        false
    }

    /** HyperOS 3 之后多了一层云端授权，回调里把结果码写死成 0（成功）。 */
    private fun patchAuthResult(
        module: XposedModule,
        loader: ClassLoader,
        detail: StringBuilder,
    ): Boolean = runCatching {
        val cls = loader.loadClass(AUTH_CALLBACK)
        var count = 0
        cls.declaredMethods.filter { it.name == "invokeSuspend" }.forEach { m ->
            m.isAccessible = true
            module.hook(m).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    runCatching {
                        val self = chain.thisObject
                        val field = self.javaClass.getDeclaredField("\$authBundle")
                        field.isAccessible = true
                        (field.get(self) as? Bundle)?.putInt("result_code", 0)
                    }
                    return chain.proceed()
                }
            })
            count++
        }
        count > 0
    }.onFailure {
        detail.append("[auth ERR ").append(it.javaClass.simpleName)
            .append(": ").append(it.message).append("] ")
    }.getOrDefault(false)
}
