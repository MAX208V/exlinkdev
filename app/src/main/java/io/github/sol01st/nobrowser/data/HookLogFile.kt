package io.github.sol01st.nobrowser.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * `hook.log` 的唯一写入口。
 *
 * 气泡服务和跳板 Activity 都要往同一个文件追加「直达记录」：气泡写「已发起」，
 * 跳板写「真的起来了 / 退回浏览器 / 失败」。两边各写一份时间戳和截断逻辑
 * 迟早会写歪，所以收拢到这里。
 *
 * 行格式固定为 `HH:mm:ss <tag> <正文>`，[ModuleLog] 依赖这个格式解析。
 */
object HookLogFile {

    private const val MAX_BYTES = 512L * 1024
    private const val KEEP_LINES = 400

    fun append(ctx: Context, tag: String, line: String) {
        runCatching {
            val f = File(ctx.filesDir, "hook.log")
            if (f.length() > MAX_BYTES) {
                val kept = f.readLines().takeLast(KEEP_LINES)
                f.writeText(kept.joinToString("\n") + "\n")
            }
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            f.appendText("$ts $tag $line\n")
        }
    }
}
