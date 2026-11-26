package io.github.sol01st.nobrowser.data

import android.content.Context
import io.github.sol01st.nobrowser.core.DispatchRule

/**
 * 导入规则时按「目标应用是否装了」自动开关。
 *
 * 一份规则文件里往往混着已装和没装的应用（比如阿里云盘、移动云盘），
 * 未安装的规则留着开关打开只会让气泡点了没反应，所以导入时直接按当前设备校正：
 * 装了 → 打开，没装 → 关闭。规则本身不删，用户装了应用后再手动打开即可。
 */
object RuleInstaller {

    fun adjust(context: Context, rules: List<DispatchRule>): List<DispatchRule> =
        rules.map { rule ->
            val installed = isInstalled(context, rule.target)
            if (rule.enabled == installed) rule else rule.copy(enabled = installed)
        }

    fun isInstalled(context: Context, pkg: String): Boolean = runCatching {
        if (pkg.isBlank()) return false
        context.packageManager.getApplicationInfo(pkg, 0)
        true
    }.getOrDefault(false)
}
