package io.github.sol01st.nobrowser.data.notice

import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * 这台机器到底能不能显示超级岛。
 *
 * 判断三件事，缺一件就不该把「小米超级岛」放进下拉里——否则用户选了没反应，
 * 只会以为功能坏了。
 *
 *  - 是不是小米设备
 *  - 系统有没有声明 support_dynamic_island（Settings.Global，本机 =1）
 *  - 焦点通知协议版本（Settings.System 的 notification_focus_protocol，本机 =3）
 */
object IslandSupport {

    /** focus-api 1.4 的 buildV3 走的是协议 3，协议 2 也能读，更低的基本没有岛。 */
    private const val MIN_PROTOCOL = 2

    fun isAvailable(ctx: Context): Boolean = isXiaomiDevice() && protocol(ctx) >= MIN_PROTOCOL &&
        runCatching {
            Settings.Global.getInt(ctx.contentResolver, "support_dynamic_island", 0) == 1
        }.getOrDefault(false)

    fun protocol(ctx: Context): Int = runCatching {
        Settings.System.getInt(ctx.contentResolver, "notification_focus_protocol", 0)
    }.getOrDefault(0)

    fun isXiaomiDevice(): Boolean =
        Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            !systemProperty("ro.mi.os.version.name").isNullOrBlank() ||
            !systemProperty("ro.miui.ui.version.name").isNullOrBlank()

    private fun systemProperty(key: String): String? = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        cls.getMethod("get", String::class.java).invoke(null, key) as? String
    }.getOrNull()
}
