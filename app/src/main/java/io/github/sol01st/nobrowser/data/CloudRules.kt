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

/** 官方规则仓库（仓库：https://github.com/SoL01St/exlink-rules）。 */
const val OFFICIAL_RULES_URL = "https://raw.githubusercontent.com/SoL01St/exlink-rules/main/rules.json"

/** jsDelivr 镜像：raw.githubusercontent 在国内经常连不上，主源失败时切这里。 */
const val OFFICIAL_RULES_MIRROR =
    "https://cdn.jsdelivr.net/gh/SoL01St/exlink-rules@main/rules.json"

/**
 * 拉官方仓库：先主源，失败再走镜像。
 *
 * 返回「规则 + 实际来源名」，界面据此告诉用户这批是从主源还是镜像拿的
 * —— 镜像有几分钟缓存，条数可能落后，用户需要知道。
 */
fun fetchOfficial(): Pair<List<DispatchRule>, String> {
    var last: Throwable? = null
    for ((label, url) in listOf("官方仓库" to OFFICIAL_RULES_URL, "jsDelivr 镜像" to OFFICIAL_RULES_MIRROR)) {
        val list = runCatching { CloudRules.fetch(url) }
            .onFailure { last = it }
            .getOrNull()
        if (list != null && list.isNotEmpty()) return list to label
        if (list != null) last = IllegalStateException("$label 返回 0 条")
    }
    throw last ?: IllegalStateException("获取失败")
}
