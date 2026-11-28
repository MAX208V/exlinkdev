package io.github.sol01st.nobrowser.data

import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.RulesCodec
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 云端规则。
 *
 * 只做「取一个 JSON 回来并解析成分发规则」，不绑定任何托管服务：
 * 地址由用户自己填，可以是 GitHub raw、自建服务器或局域网文件。
 *
 * 支持三种格式：
 * - 裸数组 `[{...}]`
 * - `{"dispatch": [...]}`（与本模块导出的配置一致）
 * - `{"rules": [...]}`
 */
object CloudRules {

    private const val TIMEOUT_MS = 10_000

    /** 阻塞网络调用，必须在 IO 线程执行。 */
    fun fetch(address: String): List<DispatchRule> {
        val url = address.trim()
        require(url.startsWith("http://") || url.startsWith("https://")) { "地址需以 http(s):// 开头" }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ExLink-Rules")
        }
        try {
            val code = conn.responseCode
            check(code in 200..299) { "服务器返回 $code" }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(text)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 解析规则文本：裸数组 `[{...}]`、`{"dispatch": [...]}`、`{"rules": [...]}`，
     * 以及**单条规则对象** `{...}` 都认（粘贴导入时最常见的就是最后这种）。
     */
    fun parse(text: String): List<DispatchRule> = RulesCodec.parseLoose(text)

    /** 把一批规则编码成可分享的 JSON（给「导出给朋友」用，暂未接 UI）。 */
    fun encode(rules: List<DispatchRule>): String =
        JSONObject().put("dispatch", JSONArray().apply { rules.forEach { put(it.toJson()) } }).toString()
}

/** 官方规则仓库根地址（仓库：https://github.com/SoL01St/exlink-rules）。 */
const val OFFICIAL_RULES_BASE = "https://raw.githubusercontent.com/SoL01St/exlink-rules/main/"

/**
 * 官方仓库里的一个规则包。
 *
 * [count] 只用于列表上的参考，真实条数以拉回来的 JSON 为准；对不上也不影响导入。
 */
data class RulePack(val label: String, val file: String, val count: Int)

/**
 * 内置的官方规则包清单。
 *
 * 故意写死在代码里，而不是运行时先去仓库拉一份 index：少一次请求，
 * 仓库被墙或临时挂掉时，包名和地址仍然能显示出来，用户也还能手填地址。
 */
val OFFICIAL_PACKS: List<RulePack> = listOf(
    RulePack("全部规则", "rules.json", 40),
    RulePack("网盘", "packs/netdisk.json", 9),
    RulePack("电商", "packs/shopping.json", 9),
    RulePack("内容", "packs/content.json", 19),
    RulePack("工具", "packs/tools.json", 3),
)

/** 把包文件名拼成 raw 地址。 */
fun officialUrl(file: String): String = OFFICIAL_RULES_BASE + file
