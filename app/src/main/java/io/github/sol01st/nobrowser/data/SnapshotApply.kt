package io.github.sol01st.nobrowser.data

import android.content.Context
import io.github.sol01st.nobrowser.core.TargetApp

/**
 * 把一份备份落到配置里。
 *
 * 「备份与恢复」和「备份记录」两个页面都要恢复，逻辑放这里免得两边各写一遍、
 * 以后改一处忘另一处。
 */
object SnapshotApply {

    /**
     * 全量或分组恢复：写回偏好 → 钉住内置规则版本 → 读回新的应用列表。
     *
     * 不在这里发配置（[publish] 会走 Binder 阻塞调用），调用方放到 IO 线程去做。
     */
    fun applyFull(
        context: Context,
        store: RuleStore,
        snap: FullBackup.Snapshot,
        groups: Set<RestoreGroup> = RestoreGroup.ALL,
    ): MutableList<TargetApp> {
        FullBackup.restoreGroups(context, snap, groups)
        store.pinRulesVersion()
        return store.load()
    }

    /** 旧格式（只含规则）导入。 */
    fun applyRules(store: RuleStore, parsed: List<TargetApp>): MutableList<TargetApp> {
        store.save(parsed.toMutableList())
        return parsed.toMutableList()
    }

    /** 让 Xposed 侧立刻看到新配置；阻塞，必须在 IO 线程调用。 */
    fun publish(context: Context, store: RuleStore, apps: List<TargetApp>): Boolean =
        ScopeManager.publishConfig(context, store.exportJson(apps))
}
