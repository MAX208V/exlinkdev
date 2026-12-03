package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.CopyBlockEntry
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 复制直达黑名单。
 *
 * 语义只有一条：**表里的应用复制内容时什么都不弹**（气泡、标准/实时通知、超级岛一起）。
 * 空表 = 不限制，所以这个功能默认是「关」的，不配就和以前一模一样。
 *
 * 每条记录都带着**保存那一刻的应用名**（[CopyBlockEntry.label]）：应用还在时界面用实时名字，
 * 卸载后就用这份快照，于是「已卸载」那一栏也不会只剩一串包名。
 * 打开页面时会顺手把已安装应用的当前名字补录进去，保证快照不会太旧。
 *
 * 勾选立即落盘（[RuleStore.saveCopyBlocklist]），没有「保存」按钮——这里每个开关都是幂等的，
 * 加一步确认只会让用户以为没生效。判定在 App 进程做，改完下一次复制就生效，不用重启宿主。
 *
 * 只影响复制直达，和点击链接的接管（HookEngine 那套）没有任何关系。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CopyBlocklistScreen(store: RuleStore, onBack: () -> Unit) {
    val context = LocalContext.current

    var query by remember { mutableStateOf("") }
    // 本机应用列表读一次就够：页面开着的时候不会变，真变了退出再进
    val installed = remember { InstalledApps.load(context) }
    val installedPkgs = remember(installed) { installed.map { it.pkg }.toSet() }
    var selected by remember { mutableStateOf(store.loadCopyBlocklist().associateBy { it.pkg }) }

    fun persist(next: Map<String, CopyBlockEntry>) {
        selected = next
        store.saveCopyBlocklist(next.values.toList())
    }

    fun toggle(item: InstalledApps.Item) {
        persist(
            if (item.pkg in selected) {
                selected - item.pkg
            } else {
                selected + (item.pkg to CopyBlockEntry(item.pkg, item.label))
            },
        )
    }

    // 名字快照：已安装的应用每次进页面都刷新一遍名字，卸载后才不会显示成旧名字
    LaunchedEffect(installed) {
        val live = installed.associate { it.pkg to it.label }
        var changed = false
        val next = selected.mapValues { (pkg, entry) ->
            val name = live[pkg]
            if (name != null && name != entry.label) {
                changed = true
                entry.copy(label = name)
            } else {
                entry
            }
        }
        if (changed) persist(next)
    }

    // 拉黑过、后来把应用卸了：这些记录还在配置里，要能看见、能删掉
    val missing = remember(selected, installedPkgs) {
        selected.values
            .filter { it.pkg !in installedPkgs }
            .sortedBy { it.label.ifBlank { it.pkg } }
    }

    val list = remember(installed, query, selected) {
        installed
            .filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
            // 已选的排最前：进页面一眼能看到自己拉黑了谁，不用先往下翻
            .sortedWith(compareByDescending<InstalledApps.Item> { it.pkg in selected })
    }

    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    // 选择模式：长按任意一行进来，只做批量处理，不碰单条开关
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }

    // 进出选择模式行高会变（勾选圈 + 开关让位），LazyColumn 按 index 复原会把位置带偏，先记后写
    var savedScroll by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun anchorScroll() {
        savedScroll = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    }

    LaunchedEffect(selecting) {
        val target = savedScroll ?: return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        runCatching { listState.scrollToItem(target.first, target.second) }
        savedScroll = null
    }

    fun exitSelect() {
        anchorScroll()
        selecting = false
        picked = emptySet()
    }

    // 返回键：选择模式下先退出选择，不再一按就离开页面
    BackHandler {
        if (selecting) exitSelect() else onBack()
    }

    /**
     * 全选只作用于当前搜索条件下看得见的行。
     * 搜着的时候把屏幕外的应用也选上，随后「拉黑」会把用户没看见的一堆应用一起拉黑。
     */
    fun visiblePkgs(): Set<String> = list.map { it.pkg }.toSet()

    /** 批量拉黑 / 移出：只动方向相反的那些，已在目标状态的跳过。 */
    fun applyPicked(block: Boolean) {
        val next = selected.toMutableMap()
        var changed = 0
        picked.forEach { pkg ->
            if (block) {
                if (pkg !in next) {
                    next[pkg] = CopyBlockEntry(
                        pkg,
                        installed.firstOrNull { it.pkg == pkg }?.label ?: "",
                    )
                    changed++
                }
            } else if (next.remove(pkg) != null) {
                changed++
            }
        }
        if (changed == 0) {
            HintState.show(if (block) "选中的应用都已在黑名单里" else "选中的应用都不在黑名单里")
            return
        }
        persist(next)
        HintState.show(if (block) "已拉黑 $changed 个应用" else "已移出 $changed 个应用")
        exitSelect()
    }
    // 正红：提示「这个应用已经不在了」，深色底上用稍亮一档，否则会发闷
    val uninstalledColor = if (LocalDarkTheme.current) Color(0xFFEF5350) else Color(0xFFD93A32)

    NxbPageScaffold(
        title = if (selecting) "已选 ${picked.size}" else "黑名单",
        largeTitle = if (selecting) "已选 ${picked.size}" else "黑名单",
        subtitle = if (selecting) "点按选择要处理的应用" else "",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            if (selecting) {
                GlassIconButton(onClick = { exitSelect() }) {
                    Icon(Icons.Default.Close, contentDescription = "退出选择")
                }
            } else {
                GlassIconButton(onClick = onBack) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                }
            }
        },
        actions = {
            if (selecting) {
                // 全选 / 全不选只作用于当前搜索条件下看得见的行
                val keys = visiblePkgs()
                val allPicked = keys.isNotEmpty() && picked.containsAll(keys)
                Box(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MiuixTheme.colorScheme.surface)
                        .clickable {
                            picked = if (allPicked) picked - keys else picked + keys
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        text = if (allPicked) "全不选" else "全选",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                }
                // 拉黑 / 移出分成两颗：单颗智能切换要用户先猜它下一步做什么
                GlassIconButton(onClick = {
                    if (picked.isEmpty()) HintState.show("先选中应用") else applyPicked(true)
                }) {
                    Icon(Icons.Default.Lock, contentDescription = "拉黑选中")
                }
                GlassIconButton(onClick = {
                    if (picked.isEmpty()) HintState.show("先选中应用") else applyPicked(false)
                }) {
                    Icon(Icons.Default.Clear, contentDescription = "移出黑名单")
                }
            }
        },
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
                bottom = listBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 说明卡：三条语义一次说清，避免用户拉黑后以为「点击也失效了」
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    AppText(
                        if (selected.isEmpty()) {
                            "列表为空，所有应用的复制都会触发复制直达"
                        } else {
                            "已选 ${selected.size} 个应用，这些应用复制内容时不再弹出提示"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    AppText(
                        "只影响复制直达（气泡与通知），点击链接的接管不受影响。" +
                            "来源应用识别不到时按放行处理。长按任意应用可多选。",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            item {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索应用名或包名",
                    useLabelAsPlaceholder = true,
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            if (missing.isNotEmpty()) {
                items(missing, key = { "missing:" + it.pkg }) { entry ->
                    NxbCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        cornerRadius = 18.dp,
                        onClick = { persist(selected - entry.pkg) },
                    ) {
                        // 这一行是自绘的：BasicComponent 的 summary 只收纯文本，
                        // 没法只把「已卸载」三个字染成低饱和红。
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                AppText(
                                    // 快照没记到名字的老数据（升级前只存了包名）只能退回包名
                                    entry.label.ifBlank { entry.pkg },
                                    fontSize = 15.sp,
                                )
                                Spacer(Modifier.height(2.dp))
                                Row {
                                    AppText("已卸载", fontSize = 12.sp, color = uninstalledColor)
                                    AppText(
                                        " · 点一下移出黑名单",
                                        fontSize = 12.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            items(list, key = { it.pkg }) { item ->
                val checked = item.pkg in selected
                val isPicked = item.pkg in picked
                NxbCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .animateItem(),
                    cornerRadius = 18.dp,
                    onClick = {
                        if (selecting) {
                            picked = if (isPicked) picked - item.pkg else picked + item.pkg
                        } else {
                            toggle(item)
                        }
                    },
                    onLongClick = {
                        // 长按进选择模式：进来时先选中按住的那一行
                        if (!selecting) {
                            anchorScroll()
                            selecting = true
                            picked = setOf(item.pkg)
                        }
                    },
                ) {
                    Column(
                        Modifier.background(
                            if (selecting && isPicked) {
                                MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
                            } else {
                                Color.Transparent
                            },
                        ),
                    ) {
                        BasicComponent(
                            title = item.label,
                            summary = item.pkg,
                            startAction = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (selecting) {
                                        PickCircle(isPicked)
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    AppIcon(item.pkg, size = 36.dp)
                                }
                            },
                            endActions = {
                                // 选择模式下开关让位：这时点行是选中，不是切换拉黑
                                if (!selecting) {
                                    Switch(
                                        checked = checked,
                                        onCheckedChange = { on ->
                                            if (on) {
                                                persist(
                                                    selected + (
                                                        item.pkg to CopyBlockEntry(item.pkg, item.label)
                                                        ),
                                                )
                                            } else {
                                                persist(selected - item.pkg)
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            }

            if (list.isEmpty() && missing.isEmpty()) {
                item {
                    AppText(
                        "没有匹配的应用",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

/** 选择模式的勾选圈：与规则页同一套观感（20dp 圆、1.5dp 描边、选中后反白对勾）。 */
@Composable
private fun PickCircle(selected: Boolean) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(
                if (selected) MiuixTheme.colorScheme.primary else Color.Transparent,
            )
            .border(
                1.5.dp,
                if (selected) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f)
                },
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = Color.White,
            )
        }
    }
}
