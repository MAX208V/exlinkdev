package io.github.sol01st.nobrowser.data.notice

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Shizuku 侧的全部脏活。
 *
 * 为什么需要它：小米对第三方焦点通知做了一道云端白名单校验，没在白名单里的应用
 * 发出去只会是普通通知，进不了超级岛。已知的绕法是「在发通知的那一瞬间让
 * com.xiaomi.xmsf 断网」——校验请求发不出去，系统按离线放行处理。
 *
 * 断网用的是 netd 的防火墙链（FIREWALL_CHAIN_OEM_DENY_3），接口在
 * android.net.IConnectivityManager 里，普通应用没有权限调，所以才需要 Shizuku。
 *
 * 这里全部走反射：IConnectivityManager 是隐藏类，编译期拿不到，只能按名字找。
 */
object ShizukuBridge {

    /** IConnectivityManager.FIREWALL_CHAIN_OEM_DENY_3，注释里标的 9 就是它。 */
    private const val CHAIN_OEM_DENY_3 = 9

    /** FIREWALL_RULE_DEFAULT = 0（放行/无规则），FIREWALL_RULE_DENY = 2（拒绝）。 */
    private const val RULE_DEFAULT = 0
    private const val RULE_DENY = 2

    private const val XMSF_PACKAGE = "com.xiaomi.xmsf"

    /** server 是否活着。 */
    fun pingBinder(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** server 活着且已经授权。 */
    fun ready(): Boolean = pingBinder() &&
        runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    fun requestPermission(requestCode: Int = 1001) {
        runCatching { Shizuku.requestPermission(requestCode) }
    }

    /** 小米推送服务的 uid；没装就返回 null，此时绕过逻辑直接跳过。 */
    fun xmsfUid(ctx: Context): Int? = runCatching {
        ctx.packageManager.getPackageUid(XMSF_PACKAGE, 0)
    }.getOrNull()

    /**
     * 关掉某个 uid 的网络。返回 true 表示调用成功（不代表已经生效，netd 是异步的）。
     *
     * 先 setFirewallChainEnabled 再 setUidFirewallRule：链没开的时候加规则不报错，
     * 但也不生效，所以每次都得把链打开一次。
     */
    fun block(uid: Int): Boolean = runCatching {
        val mgr = connectivityManager() ?: return false
        val cls = mgr.javaClass
        cls.getMethod(
            "setFirewallChainEnabled",
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).invoke(mgr, CHAIN_OEM_DENY_3, true)
        cls.getMethod(
            "setUidFirewallRule",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(mgr, CHAIN_OEM_DENY_3, uid, RULE_DENY)
        true
    }.getOrDefault(false)

    /** 把规则改回 DEFAULT。注意不要顺手把整条链关掉——别的应用可能也在用这条链。 */
    fun restore(uid: Int): Boolean = runCatching {
        val mgr = connectivityManager() ?: return false
        mgr.javaClass.getMethod(
            "setUidFirewallRule",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(mgr, CHAIN_OEM_DENY_3, uid, RULE_DEFAULT)
        true
    }.getOrDefault(false)

    private fun connectivityManager(): Any? = runCatching {
        val binder: IBinder = SystemServiceHelper.getSystemService("connectivity")
        val stub = Class.forName("android.net.IConnectivityManager\$Stub")
        stub.getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(binder))
    }.getOrNull()
}
