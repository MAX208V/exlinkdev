package io.github.sol01st.nobrowser.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.sol01st.nobrowser.core.Constants

/**
 * libxposed API 102 入口，见 META-INF/xposed/java_init.list。
 */
class HookEntry : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        log(Log.INFO, TAG, "module loaded: " + param.processName)
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        runCatching {
            // 复制直达的宿主是澎湃 AI 引擎，它不参与拦截规则，单独挂一条管线
            if (param.packageName == Constants.COPY_DIRECT_HOST) {
                CopyDirectHook.install(this, param.defaultClassLoader)
            }
            HookEngine.onPackageLoaded(this, param.packageName, param.defaultClassLoader)
        }.onFailure { log(Log.WARN, TAG, "onPackageLoaded failed", it) }
    }

    private companion object {
        const val TAG = "ExLinkNoBrowser"
    }
}
