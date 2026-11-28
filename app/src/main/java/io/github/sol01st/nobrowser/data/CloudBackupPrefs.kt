package io.github.sol01st.nobrowser.data

import android.content.Context

/**
 * WebDAV 云备份的连接设置。
 *
 * 单独一个偏好文件（`nxb_webdav`），**不参与 [FullBackup] 快照** ——
 * 否则密码会跟着备份文件一起传到云端，或者随「导出给朋友」泄露。
 *
 * 密码过 [SecretStore] 用 Android Keystore 的 AES/GCM 加密后再落盘；
 * 早期版本写过明文，[load] 会顺手迁移成密文。
 */
object CloudBackupPrefs {

    private const val FILE = "nxb_webdav"
    private const val KEY_SERVER = "server"
    private const val KEY_USER = "user"
    private const val KEY_PASS = "pass"
    private const val KEY_DIR = "dir"
    private const val KEY_AUTO = "auto_upload"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context): DavConfig {
        val p = sp(ctx)
        val raw = p.getString(KEY_PASS, "") ?: ""
        val pass = when {
            raw.isEmpty() -> ""
            else -> {
                val decoded = SecretStore.decrypt(raw)
                if (decoded != null) {
                    decoded
                } else if (!raw.contains(':')) {
                    // 老版本写的明文：读出来继续用，同时升级成密文
                    p.edit().putString(KEY_PASS, SecretStore.encrypt(raw)).commit()
                    raw
                } else {
                    // 密文解不开（换机 / Keystore 被清）：当作没设置，让用户重填
                    ""
                }
            }
        }
        return DavConfig(
            server = p.getString(KEY_SERVER, "") ?: "",
            user = p.getString(KEY_USER, "") ?: "",
            pass = pass,
            dir = p.getString(KEY_DIR, null)?.takeIf { it.isNotBlank() } ?: DavConfig.DEFAULT_DIR,
        )
    }

    fun save(ctx: Context, cfg: DavConfig) {
        // 用 commit()：保存后立刻去点「测试连接」，apply() 的异步写还在路上会读到旧值
        sp(ctx).edit()
            .putString(KEY_SERVER, cfg.server.trim())
            .putString(KEY_USER, cfg.user.trim())
            .putString(KEY_PASS, SecretStore.encrypt(cfg.pass.trim()))
            .putString(KEY_DIR, cfg.dir.trim().ifBlank { DavConfig.DEFAULT_DIR })
            .commit()
    }

    /** 「移除云端配置」：地址、账号、密码、目录和自动上传一起清掉。 */
    fun clear(ctx: Context) {
        sp(ctx).edit().clear().commit()
    }

    /** 自动上传开关，默认关：只在用户明确打开后，本地备份成功才顺带上传。 */
    fun autoUpload(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_AUTO, false)

    fun setAutoUpload(ctx: Context, value: Boolean) {
        sp(ctx).edit().putBoolean(KEY_AUTO, value).commit()
    }
}
