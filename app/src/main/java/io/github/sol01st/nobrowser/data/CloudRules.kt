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

    fun parse(text: String): List<DispatchRule> {
        val body = text.trim().removePrefix("\uFEFF")
        if (body.isEmpty()) return emptyList()
        val normalized = when {
            body.startsWith("[") -> """{"dispatch":$body}"""
            body.startsWith("{") -> {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                val rules = obj?.optJSONArray("rules")
                if (rules != null) """{"dispatch":$rules}""" else body
            }
            else -> return emptyList()
        }
        return RulesCodec.decodeDispatch(normalized)
    }

    /** 把一批规则编码成可分享的 JSON（给「导出给朋友」用，暂未接 UI）。 */
    fun encode(rules: List<DispatchRule>): String =
        JSONObject().put("dispatch", JSONArray().apply { rules.forEach { put(it.toJson()) } }).toString()
}
