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
        /** 只追加模式下被判成「已经有了」而跳过的条数；覆盖模式恒为 0。 */
        val skipped: Int = 0,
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

    /**
     * 合并直达规则。
     *
     * 默认仍是「重复的覆盖、不重复的新增」（文本粘贴导入沿用这套，方便用户用一份新表更新旧表）。
     * [appendOnly] 打开后变成「只新增、重复的直接跳过」，云仓库导入和备份恢复走这条：
     * 恢复备份不该把本机后来配的规则改掉，而规则名撞车时自动补圈号，两条都留得住。
     */
    fun mergeDispatch(
        local: List<DispatchRule>,
        incoming: List<DispatchRule>,
        appendOnly: Boolean = false,
    ): Result<DispatchRule> {
        val out = local.toMutableList()
        val index = HashMap<String, Int>(out.size * 2)
        out.forEachIndexed { i, rule -> index[dispatchKey(rule)] = i }
        var added = 0
        var updated = 0
        var skipped = 0
        for (rule in incoming) {
            if (rule.target.isBlank()) continue
            val key = dispatchKey(rule)
            val at = index[key]
            if (at != null) {
                if (appendOnly) {
                    skipped++
                    continue
                }
                // 只覆盖内容，保留本地的锁定状态：重导一份规则表不该顺手把锁解开
                out[at] = rule.copy(pinned = out[at].pinned || rule.pinned)
                updated++
            } else {
                index[key] = out.size
                out.add(if (appendOnly) rule.copy(name = uniqueName(rule.name, out.map { it.name })) else rule)
                added++
            }
        }
        return Result(out, added, updated, skipped)
    }

    /** 名称重名时补的圈号，最多到 ⑩；再撞就退化成「名字(11)」「名字(12)」。 */
    private val NAME_MARKS = listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩")

    /**
     * 给新增规则起一个不重复的名字。
     *
     * 空名字不动（列表里会退回显示目标应用名），非空才参与去重，
     * 免得把用户留白的规则突然改成「①」。
     */
    fun uniqueName(name: String, taken: Collection<String>): String {
        val base = name.trim()
        if (base.isEmpty()) return name
        val used = taken.mapTo(HashSet()) { it.trim() }
        if (base !in used) return base
        for (mark in NAME_MARKS) {
            val candidate = base + mark
            if (candidate !in used) return candidate
        }
        // ⑩ 也被占满：退化成「名字(11)」，不引入新的重名
        var n = 11
        while (true) {
            val candidate = "$base($n)"
            if (candidate !in used) return candidate
            n++
        }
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
