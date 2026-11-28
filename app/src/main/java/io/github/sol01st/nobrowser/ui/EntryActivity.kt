package io.github.sol01st.nobrowser.ui

/**
 * 唯一对外的入口 Activity。
 *
 * manifest 里它带 `android.intent.action.MAIN` +
 * `de.robv.android.xposed.category.MODULE_SETTINGS`，也就是 LSPosed 管理器
 * 解析「模块设置 / 右下角打开」时找的那个组件（见框架的 getSettingsIntent，
 * 解析顺序：MODULE_SETTINGS → CATEGORY_INFO → CATEGORY_LAUNCHER）。
 *
 * 桌面图标（`.Launcher` alias）也指向这里，所以隐藏桌面图标之后
 * LSPosed 里的入口不受影响。真正的界面仍是 [MainActivity]，这里只是转发入口。
 *
 * 另有一个常驻别名 `.InfoEntry`（MAIN + CATEGORY_INFO + CATEGORY_DEFAULT）也指向这里，
 * 专门给 `PackageManager.getLaunchIntentForPackage()` 用：隐藏桌面图标后
 * `.Launcher` 整个被禁用，系统设置「打开」、第三方启动器 / 快捷方式 / 自动化
 * 就只能靠它找到本模块。它不带 CATEGORY_LAUNCHER，所以桌面不会多出图标。
 */
class EntryActivity : MainActivity()
