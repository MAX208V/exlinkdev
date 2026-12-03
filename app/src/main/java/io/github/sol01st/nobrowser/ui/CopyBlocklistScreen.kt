package io.github.sol01st.nobrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
@Composable
fun CopyBlocklistScreen(store: RuleStore, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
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
    // 低饱和红：提示「这个应用已经不在了」，但不抢标题的颜色。
    // 深色底上要再亮一点，否则 #C99C9C 这种亮度快接近灰字了，看不出是红色。
    val uninstalledColor = if (LocalDarkTheme.current) Color(0xFFCE8282) else Color(0xFFB26A6A)

    NxbPageScaffold(
        title = "黑名单",
        largeTitle = "黑名单",
        scrollBehavior = scrollBehavior,
        navigationIcon = {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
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
                            "来源应用识别不到时按放行处理。",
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
                NxbCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .animateItem(),
                    cornerRadius = 18.dp,
                ) {
                    BasicComponent(
                        title = item.label,
                        summary = item.pkg,
                        startAction = { AppIcon(item.pkg, size = 36.dp) },
                        endActions = {
                            Switch(
                                checked = checked,
                                onCheckedChange = { on ->
                                    if (on) {
                                        persist(
                                            selected + (item.pkg to CopyBlockEntry(item.pkg, item.label)),
                                        )
                                    } else {
                                        persist(selected - item.pkg)
                                    }
                                },
                            )
                        },
                        onClick = { toggle(item) },
                    )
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
