package io.github.sol01st.nobrowser.core

/**
 * 导入时的合并：重复的覆盖，不重复的新增。
 *
 * 以前导入是「整表替换」，一份只有三条的规则文件会把用户辛苦配的三十条冲掉；
 * 现在按业务键合并，被覆盖的那条**留在原位置**（顺序即匹配优先级，不能随便打乱）。
 */
object RuleMerge {

    data class Result<T>(
        val list: MutableList<T>,
        val added: Int,
        val updated: Int,
    ) {
        val total: Int get() = added + updated
    }

    /** 直达规则的业务键：同一个应用 + 同一种匹配方式 + 同一段匹配内容 = 同一条规则。 */
    fun dispatchKey(rule: DispatchRule): String =
        rule.target.trim().lowercase() + "|" +
            rule.matchMode + "|" +
            normalizeMatch(rule.match)

    private fun normalizeMatch(match: String): String =
        match.replace(Regex("[\\r\\n]+"), " ").trim().replace(Regex("\\s+"), " ").lowercase()

    fun mergeDispatch(
        local: List<DispatchRule>,
        incoming: List<DispatchRule>,
    ): Result<DispatchRule> {
        val out = local.toMutableList()
        val index = HashMap<String, Int>(out.size * 2)
        out.forEachIndexed { i, rule -> index[dispatchKey(rule)] = i }
        var added = 0
        var updated = 0
        for (rule in incoming) {
            if (rule.target.isBlank()) continue
            val key = dispatchKey(rule)
            val at = index[key]
            if (at != null) {
                // 只覆盖内容，保留本地的锁定状态：重导一份规则表不该顺手把锁解开
                out[at] = rule.copy(pinned = out[at].pinned || rule.pinned)
                updated++
            } else {
                index[key] = out.size
                out.add(rule)
                added++
            }
        }
        return Result(out, added, updated)
    }

    /** 接管应用规则按包名判重。 */
    fun mergeApps(local: List<TargetApp>, incoming: List<TargetApp>): Result<TargetApp> {
        val out = local.toMutableList()
        val index = HashMap<String, Int>(out.size * 2)
        out.forEachIndexed { i, app -> index[app.packageName] = i }
        var added = 0
        var updated = 0
        for (app in incoming) {
            if (app.packageName.isBlank()) continue
            val at = index[app.packageName]
            if (at != null) {
                out[at] = app
                updated++
            } else {
                index[app.packageName] = out.size
                out.add(app)
                added++
            }
        }
        return Result(out, added, updated)
    }
}
