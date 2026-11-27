package io.github.sol01st.nobrowser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.BubbleOverlayService
import io.github.sol01st.nobrowser.data.KeepAlive
import io.github.sol01st.nobrowser.data.LauncherIconManager
import io.github.sol01st.nobrowser.data.RootShell
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import io.github.sol01st.nobrowser.data.ThemePrefs
import io.github.sol01st.nobrowser.data.UiPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 沿 ContextWrapper 逐层解包到 Activity，普通 `as? Activity` 在主题包装下会拿不到。 */
private fun Context.findActivity(): androidx.activity.ComponentActivity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
        if (ctx is androidx.activity.ComponentActivity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

private fun themeTitle(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色模式"
    ThemeMode.DARK -> "深色模式"
}

@Composable
fun SettingsScreen(
    store: RuleStore,
    listState: LazyListState,
    barState: TopAppBarState,
    onOpenAbout: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenBackup: () -> Unit,
) {
    val context = LocalContext.current

    fun toast(msg: String) = HintState.show(msg)

    // 桌面图标开关的当前状态直接从 PackageManager 读，不额外存 pref，避免和系统不同步
    var launcherVisible by remember { mutableStateOf(LauncherIconManager.isVisible(context)) }
    var hideRecents by remember { mutableStateOf(UiPrefs.hideRecents(context)) }
    val backupCount = remember { store.backups().size }

    // ===== 复制直达 =====
    val configScope = rememberCoroutineScope()

    // 用 root 的 am start 加速启动：默认关，关着就完全不碰 su
    var rootBoost by remember { mutableStateOf(store.loadRootBoost()) }

    fun setRootBoost(enabled: Boolean) {
        rootBoost = enabled
        store.saveRootBoost(enabled)
        configScope.launch {
            val json = store.exportJson(store.load())
            withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
        }
        if (!enabled) {
            toast("已关闭，不再使用 su")
            return
        }
        // 打开时就地探测一次，让 KernelSU/Magisk 的授权框在界面上弹出来；
        // 等用户点气泡时才第一次请求的话，框多半看不到还会超时，表现成「开了也没用」。
        toast("正在请求 root 授权…")
        configScope.launch {
            val ok = withContext(Dispatchers.IO) { RootShell.hasRoot(refresh = true) }
            toast(
                if (ok) {
                    "已获得 root，气泡会走 am start 启动"
                } else {
                    "未获得 root：请在 KernelSU 里把「ExLink」设为允许后再打开本开关"
                },
            )
        }
    }

    // 保活两项都是「系统状态」而不是本地开关：点开关只是跳系统页，回到前台再读真实值。
    // 两个坑：
    //  1. HyperOS 写 doze 白名单是异步的，刚 resume 读到的往往还是旧值 → 600ms 后再读一次；
    //  2. 从系统页返回有时只走 ON_START（分屏 / 多窗口），所以两个事件都刷。
    var ignoringBattery by remember {
        mutableStateOf(KeepAlive.ignoringBatteryOptimizations(context))
    }
    var autoStart by remember { mutableStateOf(KeepAlive.autoStartEnabled(context)) }

    // LocalContext 可能被主题包了一层 ContextWrapper，逐层解包再注册生命周期监听
    val hostActivity = remember(context) { context.findActivity() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    DisposableEffect(hostActivity) {
        val refresh = Runnable {
            ignoringBattery = KeepAlive.ignoringBatteryOptimizations(context)
            autoStart = KeepAlive.autoStartEnabled(context)
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME ||
                event == androidx.lifecycle.Lifecycle.Event.ON_START
            ) {
                refresh.run()
                mainHandler.removeCallbacksAndMessages(null)
                mainHandler.postDelayed(refresh, 600)
            }
        }
        hostActivity?.lifecycle?.addObserver(observer)
        onDispose {
            hostActivity?.lifecycle?.removeObserver(observer)
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    // 和首页一致：官方 TopAppBar + MiuixScrollBehavior，大标题上滑折叠成中间小标题
    // state 由 AppRoot 持有，进出二级页返回时折叠比例跟着列表位置一起恢复
    val scrollBehavior = MiuixScrollBehavior(state = barState)

    NxbPageScaffold(
        title = "设置",
        largeTitle = "设置",
        scrollBehavior = scrollBehavior,
    ) { barHeight ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = 0.dp,
                end = 0.dp,
                top = barHeight + 10.dp,
                // 底栏是浮层，不参与 Scaffold padding：这里显式让开底栏高度
                bottom = listBottomPadding(100.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // ===== 外观 =====
            item { SmallTitle("外观") }
            item {
                GroupCard {
                    GlassDropdownPreference(
                        title = "主题模式",
                        items = ThemeMode.entries.map { themeTitle(it) },
                        selectedIndex = ThemeMode.entries.indexOf(ThemeState.mode),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            val mode = ThemeMode.entries[index]
                            ThemeState.mode = mode
                            ThemePrefs.save(context, mode)
                        },
                    )
                }
            }

            // ===== 应用 =====
            item { SmallTitle("应用") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "忽略电池优化",
                        summary = if (ignoringBattery) {
                            "系统在省电策略里对本应用没有限制"
                        } else {
                            "点开关去系统设置里选「无限制」"
                        },
                        endActions = {
                            Switch(
                                checked = ignoringBattery,
                                onCheckedChange = {
                                    context.startActivity(
                                        KeepAlive.batteryOptimizationIntent(context),
                                    )
                                },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "允许自启动",
                        summary = "后台清理后，各应用胶囊拖动位置会不一致；如需统一，请授予自启动权限",
                        endActions = {
                            Switch(
                                checked = autoStart,
                                onCheckedChange = {
                                    context.startActivity(KeepAlive.appDetailsIntent(context))
                                },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "隐藏后台卡片",
                        summary = if (hideRecents) {
                            "最近任务里看不到本应用的卡片"
                        } else {
                            "开启后，多任务界面不再显示本应用的卡片"
                        },
                        endActions = {
                            Switch(
                                checked = hideRecents,
                                onCheckedChange = { hide ->
                                    hideRecents = hide
                                    UiPrefs.setHideRecents(context, hide)
                                    // 立刻作用到当前任务，不用重开应用。appTasks 只包含本应用的，
                                    // 改别人的任务需要系统权限，这里也没必要。
                                    runCatching {
                                        val am = context.getSystemService(android.app.ActivityManager::class.java)
                                        am?.appTasks?.forEach { it.setExcludeFromRecents(hide) }
                                    }
                                },
                            )
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "隐藏桌面图标",
                        summary = if (launcherVisible) {
                            "开启后桌面不再显示图标"
                        } else {
                            "已隐藏 · 请从 LSPosed 模块设置右下角「打开」进入本应用"
                        },
                        endActions = {
                            Switch(
                                checked = !launcherVisible,
                                onCheckedChange = { hide ->
                                    val ok = LauncherIconManager.setVisible(context, !hide)
                                    launcherVisible = LauncherIconManager.isVisible(context)
                                    // 成功不打扰，只在切换失败时提示
                                    if (!ok) toast("切换失败，请重试")
                                },
                            )
                        },
                    )
                }
            }

            // ===== 复制直达 =====
            item { SmallTitle("复制直达") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "用 root 加速启动",
                        summary = if (rootBoost) {
                            "点气泡时先走 su 的 am start；未授权时不影响其他功能"
                        } else {
                            "默认不碰 root，靠系统接口启动目标应用"
                        },
                        endActions = {
                            Switch(checked = rootBoost, onCheckedChange = { setRootBoost(it) })
                        },
                    )
                }
            }

            // ===== 备份与恢复 =====
            item { SmallTitle("数据") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "备份与恢复",
                        summary = if (backupCount == 0) {
                            "导出 / 导入规则文件、立即备份"
                        } else {
                            "导出 / 导入规则文件 · 已有 $backupCount 份备份"
                        },
                        endActions = { NxbArrow() },
                        onClick = onOpenBackup,
                    )
                }
            }

            // ===== 日志 =====
            item { SmallTitle("日志") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "模块日志",
                        summary = "查看每次跳转的拦截 / 放行原因",
                        endActions = { NxbArrow() },
                        onClick = onOpenLogs,
                    )
                }
            }

            // ===== 关于 =====
            item { SmallTitle("关于") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "版本 ${BuildConfig.VERSION_NAME}",
                        summary = "检查更新、GitHub 仓库",
                        endActions = { NxbArrow() },
                        onClick = onOpenAbout,
                    )
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
