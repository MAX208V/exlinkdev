package io.github.sol01st.nobrowser.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.core.Constants
import io.github.sol01st.nobrowser.core.TargetApp
import io.github.sol01st.nobrowser.data.BubbleOverlayService
import io.github.sol01st.nobrowser.data.LauncherIconManager
import io.github.sol01st.nobrowser.data.RootShell
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import io.github.sol01st.nobrowser.data.ThemePrefs
import io.github.sol01st.nobrowser.data.NoticePrefs
import io.github.sol01st.nobrowser.data.UiPrefs
import io.github.sol01st.nobrowser.data.notice.NoticePresenter
import io.github.sol01st.nobrowser.data.notice.LiveNotice
import io.github.sol01st.nobrowser.data.notice.NoticeStyle
import io.github.sol01st.nobrowser.data.notice.IslandSupport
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


private const val HYPERCEILER_PKG = "com.sevtinge.hyperceiler"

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

    // ===== 通知 =====
    var noticeStyle by remember { mutableStateOf(NoticePrefs.style(context)) }
    var pendingStyle by remember { mutableStateOf(NoticeStyle.STANDARD) }
    var islandGlow by remember { mutableStateOf(NoticePrefs.islandGlow(context)) }
    // 三个通知样式共用一个自动清除时长
    var autoClearSec by remember { mutableStateOf(NoticePrefs.autoClearSeconds(context)) }
    val autoClearOptions = remember {
        listOf(3 to "3 秒", 5 to "5 秒", 10 to "10 秒", 30 to "30 秒", 0 to "不自动清除")
    }
    // 设备能力：非小米、没声明超级岛、协议太低时，这一项直接不出现
    val islandAvailable = remember { IslandSupport.isAvailable(context) }
    val noticeOptions = remember(islandAvailable) {
        buildList {
            add(NoticeStyle.NONE to "无")
            add(NoticeStyle.STANDARD to "标准通知")
            // Android 16 才有 Live Updates，低版本上这一档和标准通知完全一样，索性不列
            if (LiveNotice.supported()) add(NoticeStyle.LIVE to "实时通知")
            if (islandAvailable) add(NoticeStyle.MI_ISLAND to "小米超级岛")
        }
    }
    // 大卡片能不能显示，取决于系统界面里的焦点通知白名单有没有被放开。
    // 我们自己的 hook 走不通（类在 MIUSystemUIPlugin.apk 的独立 ClassLoader 里），
    // 只能靠 HyperCeiler 这类工具。这里仅检测装没装——它的开关值在私有 prefs 里读不到。
    val hyperCeilerInstalled = remember {
        runCatching {
            context.packageManager.getApplicationInfo(HYPERCEILER_PKG, 0)
        }.isSuccess
    }

    fun hasNoticePermission(): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED

    fun applyNoticeStyle(style: NoticeStyle) {
        noticeStyle = style
        NoticePrefs.setStyle(context, style)
    }

    // 用户选了非「无」才去要权限：一进设置页就弹框太粗暴
    val noticePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            applyNoticeStyle(pendingStyle)
        } else {
            // 被系统标成 USER_FIXED 时再调一次 requestPermission 也不会弹框，只能去设置页开。
            // 判断依据：Activity 明确表示「不该再问了」。
            val activity = context as? android.app.Activity
            val canAskAgain = activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.POST_NOTIFICATIONS,
            ) == true
            if (canAskAgain) {
                toast("未授予通知权限，保持「无」")
            } else {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
                toast("去通知设置里打开 ExLink 的通知，再回来选一次")
            }
        }
    }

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

            // ===== 通知 =====
            item { SmallTitle("通知") }
            item {
                GroupCard {
                    GlassDropdownPreference(
                        title = "通知样式",
                        items = noticeOptions.map { it.second },
                        selectedIndex = noticeOptions.indexOfFirst { it.first == noticeStyle }
                            .coerceAtLeast(0),
                        backdrop = LocalGlassBackdrop.current,
                        onSelectedIndexChange = { index ->
                            val picked = noticeOptions[index].first
                            if (picked == NoticeStyle.NONE) {
                                applyNoticeStyle(picked)
                            } else if (hasNoticePermission()) {
                                applyNoticeStyle(picked)
                            } else {
                                // 先记下来，授权回来再落盘：没权限却存成「标准通知」的话，
                                // 之后的复制会静默失败，用户会以为功能坏了。
                                pendingStyle = picked
                                noticePermissionLauncher.launch(
                                    Manifest.permission.POST_NOTIFICATIONS,
                                )
                            }
                        },
                    )
                    if (noticeStyle != NoticeStyle.NONE) {
                        GroupDivider()
                        GlassDropdownPreference(
                            title = "自动清除通知",
                            items = autoClearOptions.map { it.second },
                            selectedIndex = autoClearOptions.indexOfFirst { it.first == autoClearSec }
                                .coerceAtLeast(0),
                            backdrop = LocalGlassBackdrop.current,
                            onSelectedIndexChange = { index ->
                                val seconds = autoClearOptions[index].first
                                autoClearSec = seconds
                                NoticePrefs.setAutoClearSeconds(context, seconds)
                            },
                        )
                    }
                    if (noticeStyle == NoticeStyle.MI_ISLAND) {
                        GroupDivider()
                        BasicComponent(
                            title = "需要移除焦点通知白名单",
                            summary = "系统只放行自家应用。需在 HyperCeiler 开启「移除焦点通知白名单」后生效；" +
                                (
                                    if (hyperCeilerInstalled) {
                                        "已检测到 HyperCeiler"
                                    } else {
                                        "未检测到 HyperCeiler，需先安装"
                                    }
                                    ),
                        )
                        GroupDivider()
                        BasicComponent(
                            title = "外发光",
                            summary = if (islandGlow) "岛边缘带一圈光晕" else "默认不发光",
                            endActions = {
                                Switch(
                                    checked = islandGlow,
                                    onCheckedChange = { on ->
                                        islandGlow = on
                                        NoticePrefs.setIslandGlow(context, on)
                                    },
                                )
                            },
                        )
                    }
                    GroupDivider()
                    BasicComponent(
                        title = "常驻通知",
                        summary = "复制气泡靠前台服务运行，系统要求必须留一条通知；点这里可以去关掉它，关掉后复制气泡照常工作",
                        endActions = { NxbArrow() },
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        .putExtra(Settings.EXTRA_CHANNEL_ID, "bubble_overlay")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure { toast("打不开系统通知设置，请手动到应用通知里关") }
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "发送测试通知",
                        summary = if (noticeStyle == NoticeStyle.NONE) {
                            "先选一个通知样式"
                        } else {
                            "用一条示例链接验证通知能否显示"
                        },
                        onClick = {
                            when {
                                noticeStyle == NoticeStyle.NONE -> toast("先选一个通知样式")
                                !hasNoticePermission() -> toast("还没有通知权限")
                                else -> {
                                    NoticePresenter.push(context, "", "https://example.com/test")
                                    toast("已发送，下拉通知栏看看")
                                }
                            }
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
