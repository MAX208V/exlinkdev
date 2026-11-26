package io.github.sol01st.nobrowser.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * libxposed API 102 入口，见 META-INF/xposed/java_init.list。
 */
class HookEntry : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        log(Log.INFO, TAG, "module loaded: " + param.processName)
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        runCatching {
            HookEngine.onPackageLoaded(this, param.packageName, param.defaultClassLoader)
        }.onFailure { log(Log.WARN, TAG, "onPackageLoaded failed", it) }
    }

    /**
     * 系统框架作用域勾上时才会走到这里：hook 剪贴板写入，复制后立刻就能弹气泡，
     * 不依赖任何宿主应用，也不依赖系统的复制直达开关。
     */
    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        runCatching {
            CopyDirectHook.installSystem(this, param.classLoader)
        }.onFailure { log(Log.WARN, TAG, "system clipboard hook failed", it) }
    }

    private companion object {
        const val TAG = "ExLinkNoBrowser"
    }
}
