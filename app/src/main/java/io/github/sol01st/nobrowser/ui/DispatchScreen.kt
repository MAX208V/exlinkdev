package io.github.sol01st.nobrowser.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.alpha
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.core.DispatchRule
import io.github.sol01st.nobrowser.core.UrlUtil
import io.github.sol01st.nobrowser.data.CloudRules
import io.github.sol01st.nobrowser.data.RuleInstaller
import io.github.sol01st.nobrowser.data.InstalledApps
import io.github.sol01st.nobrowser.data.RuleStore
import io.github.sol01st.nobrowser.data.ScopeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 启动方式的界面文案。 */
private fun actionLabel(action: String): String = when (action) {
    DispatchRule.OPEN_SEND -> "分享方式"
    DispatchRule.OPEN_SCHEME -> "自定义 Scheme"
    DispatchRule.OPEN_COPY -> "复制后启动"
    else -> "直接启动"
}

/** 匹配模式的界面文案。 */
private fun matchLabel(mode: String): String = when (mode) {
    DispatchRule.MATCH_EXACT -> "精确匹配"
    DispatchRule.MATCH_REGEX -> "正则表达式"
    DispatchRule.MATCH_TEXT -> "文本匹配"
    else -> "域名匹配"
}

/** 摘要里把多行匹配内容压成一行。 */
private fun matchSummary(match: String): String =
    match.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" / ")

private fun actionDescription(action: String): String = when (action) {
    DispatchRule.OPEN_SEND -> "以文本分享的方式交给目标应用，适合解析、下载类工具"
    DispatchRule.OPEN_SCHEME -> "按自定义 Scheme 模板启动，可回填捕获组"
    DispatchRule.OPEN_COPY -> "写入剪贴板后启动目标应用，由用户自行粘贴"
    else -> "以 ACTION_VIEW 交由目标应用处理这条链接"
}

private fun matchDescription(mode: String): String = when (mode) {
    DispatchRule.MATCH_EXACT -> "整条链接完全一致才命中"
    DispatchRule.MATCH_REGEX -> "按正则表达式匹配完整链接"
    DispatchRule.MATCH_TEXT -> "对整段复制内容做正则；内容里没有链接时才生效，适合地址这类纯文本"
    else -> "按域名匹配，子域名一并命中；多个用空格分隔"
}

/**
 * 探测目标应用里能接住链接或分享的入口页面。
 *
 * 直接用 PackageManager 按三类 Intent 反查，比让用户自己拿 dumpsys 找类名靠谱得多；
 * 查不到就返回空表，界面上退化成「由系统解析」。
 */
private fun probeEntries(context: Context, pkg: String): List<Pair<String, String>> {
    if (pkg.isBlank()) return emptyList()
    val pm = context.packageManager
    val found = LinkedHashMap<String, String>()
    val probes = listOf(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply { setPackage(pkg) },
        Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).apply { setPackage(pkg) },
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(pkg)
        },
    )
    for (probe in probes) {
        runCatching {
            pm.queryIntentActivities(probe, 0).forEach { info ->
                val ai = info.activityInfo ?: return@forEach
                if (ai.packageName != pkg) return@forEach
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.name)
                found.putIfAbsent(ai.name, label)
            }
        }
    }
    return found.map { it.key to it.value }
}

/**
 * 分发规则。
 *
 * 规则为空时所有链接仍交给系统浏览器，行为与本功能上线前一致；
 * 只有命中规则的链接才会改投指定应用。
 */
@Composable
fun DispatchScreen(
    store: RuleStore,
    listState: LazyListState,
    barState: TopAppBarState,
    /** 编辑态需要收起底栏，避免遮挡表单。 */
    onEditingChange: (Boolean) -> Unit = {},
    /** 由 AppRoot 的共用加号递增：值变化时进入「新建规则」。 */
    addRequest: Int = 0,
    /** 已安装应用清单由 AppRoot 在后台线程加载好传进来。
     *  原来这里 `remember { InstalledApps.load(context) }` 是在主线程同步查 PackageManager
     *  （全量应用 + Collator 排序），每进一次规则页都重跑一遍，切 Tab 就会卡一下。 */
    installed: List<InstalledApps.Item> = emptyList(),
) {
    var rules by remember { mutableStateOf(store.loadDispatch()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var cloudOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var testOpen by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var rulesEnabled by remember { mutableStateOf(store.loadRulesEnabled()) }
    var pendingDelete by remember { mutableStateOf<Int?>(null) }
    val context = LocalContext.current

    val names = remember(installed) { installed.associate { it.pkg to it.label } }

    val isEditing = editing != null
    LaunchedEffect(isEditing) { onEditingChange(isEditing) }

    // 共用加号在 AppRoot：只认「计数变了」，页面重建时把当前值当基线，
    // 否则从别的 Tab 切回来会莫名其妙又进新建态。
    val addBaseline = remember { addRequest }
    LaunchedEffect(addRequest) {
        if (addRequest != addBaseline) editing = -1
    }

    val scope = rememberCoroutineScope()

    /**
     * 落盘 + 下发。
     *
     * 只写 SharedPreferences 不生效：宿主进程读的是 LSPosed 的远程配置，
     * 必须再走一次 publishConfig，否则要等下次重启作用域才看得到新规则。
     */
    fun commit(list: MutableList<DispatchRule>) {
        rules = list
        store.saveDispatch(list)
        scope.launch {
            val json = store.exportJson(store.load())
            val ok = withContext(Dispatchers.IO) { ScopeManager.publishConfig(context, json) }
            if (!ok) HintState.show("配置下发失败：LSPosed 未连接，且没有 root 权限")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }
                val list = text?.let { CloudRules.parse(it) } ?: emptyList()
                if (list.isEmpty()) {
                    HintState.show("文件里没有可用的规则")
                } else {
                    // 按本机安装情况自动开关：没装的应用导入后默认关闭
                    val adjusted = RuleInstaller.adjust(context, list)
                    commit((rules + adjusted).toMutableList())
                    val off = adjusted.count { !it.enabled }
                    HintState.show(
                        if (off > 0) {
                            "已导入 ${adjusted.size} 条，$off 条目标应用未安装，已关闭"
                        } else {
                            "已导入 ${adjusted.size} 条规则"
                        },
                    )
                }
            }.onFailure { HintState.show("导入失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = CloudRules.encode(rules)
                context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                HintState.show("已导出 ${rules.size} 条规则")
            }.onFailure { HintState.show("导出失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    /**
     * 列表页与编辑页之间的横滑转场。
     *
     * 参数照抄 AppRoot 的 route 转场（进二级页新页从右侧推入、旧页轻微左移淡出），
     * 这样规则编辑页的进入节奏和应用页进编辑页、设置页进二级页完全一致。
     * 之前这里是直接 return 换一整页，视觉上是硬切，所以看着生硬。
     */
    AnimatedContent(
        // 用「是否处于编辑态」当作动画键：新增保存后索引会从 -1 变成 0，
        // 如果拿索引当键，保存成功会白滑一次转场
        targetState = editing != null,
        transitionSpec = {
            val forward = !initialState
            if (forward) {
                (
                    slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it } +
                        fadeIn(tween(180))
                    ) togetherWith (
                    slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 6 } +
                        fadeOut(tween(160))
                    )
            } else {
                (
                    slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 6 } +
                        fadeIn(tween(180))
                    ) togetherWith (
                    slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it } +
                        fadeOut(tween(160))
                    )
            }
        },
        label = "dispatchEditing",
        modifier = Modifier.fillMaxSize(),
    ) { isEditing ->
        val index = editing ?: 0
        if (isEditing) {
            DispatchEditScreen(
                initial = rules.getOrNull(index) ?: DispatchRule(),
                isNew = index < 0,
                installed = installed,
                onCancel = { editing = null },
                onDelete = {
                    val list = rules.toMutableList()
                    if (index in list.indices) list.removeAt(index)
                    commit(list)
                    editing = null
                    HintState.show("已删除")
                },
                onSave = { raw ->
                    val list = rules.toMutableList()
                    val saved = raw.copy(name = uniqueName(raw, rules, index, names))
                    // 新规则插到最前面：规则一多，最后加的那条要往下翻才能看到
                    if (index in list.indices) list[index] = saved else list.add(0, saved)
                    commit(list)
                    // 新增保存后转为编辑态：用户可能还要继续改，不退回列表；索引跟着置顶后变 0
                    if (index < 0) editing = 0
                    HintState.show("已保存")
                },
            )
        } else {

    pendingDelete?.let { idx ->
        val target = rules.getOrNull(idx)
        AppDialog({ pendingDelete = null }) {
            AppText("删除规则", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            val title = target?.let { r -> r.name.ifBlank { names[r.target] ?: r.target } } ?: ""
            AppText("「" + title + "」会被删除。", fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                DialogAction("取消", onClick = { pendingDelete = null })
                DialogAction(
                    "删除",
                    primary = true,
                    onClick = {
                        val list = rules.toMutableList()
                        if (idx in list.indices) list.removeAt(idx)
                        commit(list)
                        pendingDelete = null
                        HintState.show("已删除")
                    },
                )
            }
        }
    }

    if (testOpen) {
        TestDialog(
            rules = rules,
            names = names,
            rulesEnabled = rulesEnabled,
            onDismiss = { testOpen = false },
        )
    }

    if (menuOpen) {
        AppDialog({ menuOpen = false }) {
            AppText("规则管理", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            BasicComponent(
                title = "从云端导入",
                summary = "填入规则源地址，批量获取",
                onClick = {
                    menuOpen = false
                    cloudOpen = true
                },
            )
            GroupDivider()
            BasicComponent(
                title = "本地导入",
                summary = "从文件读取规则 JSON",
                onClick = {
                    menuOpen = false
                    importLauncher.launch(arrayOf("application/json", "text/plain"))
                },
            )
            GroupDivider()
            BasicComponent(
                title = "本地导出",
                summary = "把当前 ${rules.size} 条规则写入文件",
                onClick = {
                    menuOpen = false
                    exportLauncher.launch("exlink-rules.json")
                },
            )
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DialogAction("关闭", onClick = { menuOpen = false })
            }
        }
    }

    if (cloudOpen) {
        CloudImportDialog(
            onDismiss = { cloudOpen = false },
            onImport = { imported ->
                val adjusted = RuleInstaller.adjust(context, imported)
                commit((rules + adjusted).toMutableList())
                cloudOpen = false
                val off = adjusted.count { !it.enabled }
                HintState.show(
                    if (off > 0) {
                        "已导入 ${adjusted.size} 条，$off 条目标应用未安装，已关闭"
                    } else {
                        "已导入 ${adjusted.size} 条规则"
                    },
                )
            },
        )
    }

    val scrollBehavior = MiuixScrollBehavior(state = barState)

    NxbPageScaffold(
        title = "点击和复制应用直达",
        largeTitle = "点击和复制应用直达",
        scrollBehavior = scrollBehavior,
        // 副标题只留一行：两行时折叠后小标题和两行说明会挤在一起，观感很乱
        subtitle = "点击：被接管应用内触发；复制：任意应用触发",
        // 新增规则的加号不在这里画：提到 AppRoot 层与应用页共用同一颗，
        // Tab 用 Crossfade 切换时两边同时存在，各画一颗会叠出"闪一下"。
        actions = {
            GlassIconButton(onClick = { testOpen = true }) {
                Icon(Icons.Default.PlayArrow, contentDescription = "测试规则")
            }
            GlassIconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "导入导出")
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
                bottom = listBottomPadding(170.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SmallTitle("直达规则") }

            item {
                GroupCard {
                    BasicComponent(
                        title = "规则总开关",
                        summary = if (rulesEnabled) {
                            "关闭后所有直达规则暂停生效，配置保留"
                        } else {
                            "已暂停，链接一律交给浏览器"
                        },
                        endActions = {
                            Switch(
                                checked = rulesEnabled,
                                onCheckedChange = { on ->
                                    rulesEnabled = on
                                    store.saveRulesEnabled(on)
                                    scope.launch {
                                        val json = store.exportJson(store.load())
                                        withContext(Dispatchers.IO) {
                                            ScopeManager.publishConfig(context, json)
                                        }
                                    }

                                },
                            )
                        },
                    )
                    GroupDivider()
                    // 官方 SearchBar：胶囊底 + 放大镜 + 自带 SearchCleanup 清除钮，
                    // 样式和系统搜索框一致，不用自己拼 × 图标
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                        SearchBar(
                            inputField = {
                                InputField(
                                    query = search,
                                    onQueryChange = { search = it },
                                    onSearch = { },
                                    expanded = false,
                                    onExpandedChange = { },
                                    label = "搜索名称或域名",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            },
                            expanded = false,
                            onExpandedChange = { },
                        ) { }
                    }
                }
            }

            if (rules.isEmpty()) {
                item {
                    GroupCard {
                        BasicComponent(
                            title = "尚未配置直达规则",
                            summary = "当前所有链接仍交由系统浏览器打开",
                            onClick = { editing = -1 },
                        )
                    }
                }
            } else {
                // 只影响显示顺序：匹配仍按列表原有顺序（顺序即优先级），
                // 排序不会把某条规则提成更高优先。
                val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
                val visible = rules.withIndex()
                    .filter { (_, r) ->
                        search.isBlank() ||
                            r.name.contains(search, true) ||
                            r.match.contains(search, true) ||
                            r.target.contains(search, true) ||
                            (names[r.target] ?: "").contains(search, true)
                    }
                    .sortedWith { x, y ->
                        val nx = x.value.name.ifBlank { names[x.value.target] ?: x.value.target }
                        val ny = y.value.name.ifBlank { names[y.value.target] ?: y.value.target }
                        collator.compare(nx, ny)
                    }

                if (visible.isEmpty()) {
                    item {
                        GroupCard {
                            BasicComponent(
                                title = "没有匹配的规则",
                                summary = "换个名称、域名或应用名试试",
                            )
                        }
                    }
                } else {
                    item {
                        GroupCard {
                            visible.forEachIndexed { i, entry ->
                                if (i > 0) GroupDivider()
                                val index = entry.index
                                val rule = entry.value
                                CompactRuleRow(
                                    dimmed = !rulesEnabled,
                                    title = rule.name.ifBlank { names[rule.target] ?: rule.target },
                                    summary = "${matchLabel(rule.matchMode)} " +
                                        "${matchSummary(rule.match)} · ${actionLabel(rule.action)}",
                                    pkg = rule.target,
                                    enabled = rule.enabled,
                                    onToggle = { enabled ->
                                        val list = rules.toMutableList()
                                        list[index] = rule.copy(enabled = enabled)
                                        commit(list)
                                    },
                                    onClick = { editing = index },
                                    onLongClick = { pendingDelete = index },
                                )
                            }
                        }
                    }
                }
            }

            item { SmallTitle("说明") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "未命中的链接不受影响",
                        summary = "只有匹配成功的链接会改投，其余保持原有行为",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "与拦截规则相互独立",
                        summary = "「应用」页决定哪些跳转被拦截，此处决定拦截后的去向",
                    )
                }
            }
        }
    }
        }
    }
}

/**
 * 名称去重：留空时用目标应用名，重名时在后面补（1）（2）…
 *
 * [exclude] 是当前正在编辑的那条在原列表里的下标（新增时传 -1）。
 */
private fun uniqueName(
    rule: DispatchRule,
    all: List<DispatchRule>,
    exclude: Int,
    names: Map<String, String>,
): String {
    val base = rule.name.trim().ifBlank { names[rule.target] ?: rule.target }
    val taken = all.mapIndexedNotNull { i, r ->
        if (i == exclude) null else r.name.trim()
    }.toMutableSet()
    if (base !in taken) return base
    var n = 1
    while ("$base（$n）" in taken) n++
    return "$base（$n）"
}

/** 单条规则的编辑页。 */
@Composable
private fun DispatchEditScreen(
    initial: DispatchRule,
    isNew: Boolean,
    installed: List<InstalledApps.Item>,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSave: (DispatchRule) -> Unit,
) {
    var rule by remember { mutableStateOf(initial) }
    var pickerOpen by remember { mutableStateOf(false) }
    var entryOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // 自检用的示例链接：默认拿剪贴板里能认出来的那条，用户也可以自己改
    var sample by remember {
        mutableStateOf(
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                UrlUtil.findUri(cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()).orEmpty()
            }.getOrDefault(""),
        )
    }
    // 目标应用一换就重新探测，结果很少，直接同步查
    val entries = remember(rule.target) { probeEntries(context, rule.target) }
    var rewriteOpen by remember {
        mutableStateOf(initial.template.isNotBlank() || initial.extract.isNotBlank())
    }

    // 没有这一行，侧滑返回会直接从编辑页退到桌面
    BackHandler { onCancel() }

    val scrollBehavior = MiuixScrollBehavior()
    val scroll = rememberScrollState()

    // 自检框自己记焦点：键盘弹起后 Compose 只把它贴到视口底边，
    // 下面那两行结果照样会被键盘盖住，这里再往上顶一段把它带出来
    val sampleInteraction = remember { MutableInteractionSource() }
    val sampleFocused by sampleInteraction.collectIsFocusedAsState()
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(sampleFocused, imeVisible) {
        if (sampleFocused && imeVisible) {
            delay(180)
            val extra = (170 * density.density).toInt()
            val target = (scroll.value + extra).coerceAtMost(scroll.maxValue)
            if (target > scroll.value) scroll.animateScrollTo(target)
        }
    }

    val actionItems = listOf("直接启动", "分享方式", "自定义 Scheme", "复制后启动")
    val actionValues = listOf(
        DispatchRule.OPEN_VIEW,
        DispatchRule.OPEN_SEND,
        DispatchRule.OPEN_SCHEME,
        DispatchRule.OPEN_COPY,
    )
    val matchItems = listOf("域名匹配", "精确匹配", "正则表达式", "文本匹配")
    val matchValues = listOf(
        DispatchRule.MATCH_HOST,
        DispatchRule.MATCH_EXACT,
        DispatchRule.MATCH_REGEX,
        DispatchRule.MATCH_TEXT,
    )

    fun submit() {
        val check = matchCheck(rule.match, rule.matchMode)
        when {
            rule.target.isBlank() -> HintState.show("请先选择目标应用")
            rule.match.isBlank() -> HintState.show("请填写匹配内容")
            !check.ok -> HintState.show(check.message)
            else -> onSave(rule)
        }
    }

    NxbPageScaffold(
        title = if (isNew) "新增规则" else "编辑规则",
        largeTitle = if (isNew) "新增规则" else "编辑规则",
        scrollBehavior = scrollBehavior,
        // 这一页全是输入框，键盘弹起时必须让出高度，否则最后一个框（保存前自检）会被盖住
        imeAware = true,
        navigationIcon = {
            GlassIconButton(onClick = onCancel) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
        },
        actions = {
            // 蓝色胶囊底，但不要勾号，只留「保存」两个字
            Row(
                modifier = Modifier
                    .padding(end = 10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MiuixTheme.colorScheme.primary)
                    .clickable { submit() }
                    .padding(horizontal = 18.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    "保存",
                    fontSize = 15.sp,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
    ) { _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScroll(scroll)
                // 顶部留白用固定值：折叠时顶栏变矮，内容位置不能跟着跳
                .padding(top = 186.dp)
                .padding(bottom = listBottomPadding(40.dp)),
        ) {
            SmallTitle("规则名称")
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        value = rule.name,
                        onValueChange = { rule = rule.copy(name = it) },
                        label = "留空则显示目标应用名",
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    AppText(
                        "规则列表里显示的名字，方便区分同一个应用的多条规则",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            SmallTitle("匹配条件")
            GroupCard {
                GlassDropdownPreference(
                    title = "匹配模式",
                    items = matchItems,
                    selectedIndex = matchValues.indexOf(rule.matchMode).coerceAtLeast(0),
                    backdrop = LocalGlassBackdrop.current,
                    onSelectedIndexChange = { rule = rule.copy(matchMode = matchValues[it]) },
                )
                GroupDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        value = rule.match,
                        onValueChange = { rule = rule.copy(match = it) },
                        label = when (rule.matchMode) {
                            DispatchRule.MATCH_REGEX -> "输入正则表达式"
                            DispatchRule.MATCH_TEXT -> "输入文本正则，例如 省|市|区|路|号"
                            DispatchRule.MATCH_EXACT -> "输入完整链接，多个用空格分隔"
                            else -> "输入域名或关键词，多个用空格分隔"
                        },
                        useLabelAsPlaceholder = true,
                        singleLine = rule.matchMode != DispatchRule.MATCH_REGEX &&
                            rule.matchMode != DispatchRule.MATCH_TEXT,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    val check = matchCheck(rule.match, rule.matchMode)
                    AppText(
                        if (check.ok) "✓ ${check.message}" else "✗ ${check.message}",
                        fontSize = 12.sp,
                        color = if (check.ok) {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        } else {
                            Color(0xFFD9534F)
                        },
                    )
                    val sug = check.suggest
                    if (sug != null && sug != rule.match) {
                        Spacer(Modifier.height(4.dp))
                        AppText(
                            "点这里换成 $sug",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { rule = rule.copy(match = sug) },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    AppText(
                        matchDescription(rule.matchMode),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            SmallTitle("目标应用")
            GroupCard {
                BasicComponent(
                    title = rule.target.takeIf { it.isNotBlank() }?.let { pkg ->
                        installed.firstOrNull { it.pkg == pkg }?.label ?: pkg
                    } ?: "选择目标应用",
                    summary = rule.target.ifBlank { "从已安装应用中选择" },
                    startAction = if (rule.target.isNotBlank()) {
                        { AppIcon(rule.target, size = 36.dp) }
                    } else {
                        null
                    },
                    endActions = { NxbArrow() },
                    onClick = { pickerOpen = true },
                )
                if (rule.action != DispatchRule.OPEN_COPY) {
                    GroupDivider()
                    BasicComponent(
                        title = "指定入口页面",
                        summary = rule.activity.ifBlank { "留空则由系统按链接类型解析" },
                        endActions = { NxbArrow() },
                        onClick = { entryOpen = true },
                    )
                }
                // 触发来源跟匹配模式一样是下拉：放在启动方式之前，改完来源再改动作
                GroupDivider()
                GlassDropdownPreference(
                    title = "触发来源",
                    items = listOf("点击与复制", "仅点击", "仅复制"),
                    selectedIndex = when (rule.source) {
                        DispatchRule.FROM_CLICK -> 1
                        DispatchRule.FROM_COPY -> 2
                        else -> 0
                    },
                    backdrop = LocalGlassBackdrop.current,
                    onSelectedIndexChange = { picked ->
                        rule = rule.copy(
                            source = when (picked) {
                                1 -> DispatchRule.FROM_CLICK
                                2 -> DispatchRule.FROM_COPY
                                else -> DispatchRule.FROM_BOTH
                            },
                        )
                    },
                )
                GroupDivider()
                GlassDropdownPreference(
                    title = "启动方式",
                    items = actionItems,
                    selectedIndex = actionValues.indexOf(rule.action).coerceAtLeast(0),
                    backdrop = LocalGlassBackdrop.current,
                    onSelectedIndexChange = { rule = rule.copy(action = actionValues[it]) },
                )
                GroupDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    AppText(
                        actionDescription(rule.action),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (rule.action == DispatchRule.OPEN_SCHEME) {
                GroupCard(Modifier.padding(top = 10.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        TextField(
                            value = rule.scheme,
                            onValueChange = { rule = rule.copy(scheme = it) },
                            label = "Scheme 模板，如 xhsdiscover://item/{1}",
                            useLabelAsPlaceholder = true,
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            SmallTitle("高级选项")
            GroupCard {
                BasicComponent(
                    title = "解析短链接",
                    summary = "跟随 302 取得最终地址后再参与匹配",
                    endActions = {
                        Switch(
                            checked = rule.resolve302,
                            onCheckedChange = { rule = rule.copy(resolve302 = it) },
                        )
                    },
                )
                GroupDivider()
                BasicComponent(
                    title = "解析后二次匹配",
                    summary = "解析出的地址命中其他规则时，改用该规则",
                    endActions = {
                        Switch(
                            checked = rule.redistribute,
                            onCheckedChange = { rule = rule.copy(redistribute = it) },
                        )
                    },
                )
                GroupDivider()
                BasicComponent(
                    title = "跳转后复制链接",
                    summary = "启动目标应用的同时把链接写入剪贴板",
                    endActions = {
                        Switch(
                            checked = rule.copyAfter,
                            onCheckedChange = { rule = rule.copy(copyAfter = it) },
                        )
                    },
                )
                GroupDivider()
                BasicComponent(
                    title = "链接重写",
                    summary = if (rewriteOpen) "已展开，留空表示不改写" else "正则提取与模板拼接",
                    endActions = { NxbArrow() },
                    onClick = { rewriteOpen = !rewriteOpen },
                )
                if (rewriteOpen) {
                    GroupDivider()
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        TextField(
                            value = rule.extract,
                            onValueChange = { rule = rule.copy(extract = it) },
                            label = "提取用正则（留空取整条链接）",
                            useLabelAsPlaceholder = true,
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        TextField(
                            value = rule.template,
                            onValueChange = { rule = rule.copy(template = it) },
                            label = "重写模板，如 {url} 或 https://x/{1}",
                            useLabelAsPlaceholder = true,
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        AppText(
                            "可用变量：{url} {scheme} {host} {path} {query} {1} {2}",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            SmallTitle("保存前自检")
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    TextField(
                        value = sample,
                        onValueChange = { sample = it },
                        label = "粘一条真实链接试试",
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        interactionSource = sampleInteraction,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    val targetLabel = if (rule.target.isBlank()) {
                        "（还没选目标应用）"
                    } else {
                        remember(rule.target) {
                            runCatching {
                                context.packageManager.getApplicationLabel(
                                    context.packageManager.getApplicationInfo(rule.target, 0),
                                ).toString()
                            }.getOrDefault(rule.target)
                        }
                    }
                    val inScope = remember(rule.target) { ScopeManager.readScope()?.contains(rule.target) }
                    val self = selfCheck(sample, rule, targetLabel, inScope)
                    AppText(
                        (if (self.ok) "✓ " else "✗ ") + self.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (self.ok) MiuixTheme.colorScheme.primary else Color(0xFFD9534F),
                    )
                    Spacer(Modifier.height(4.dp))
                    AppText(
                        self.detail,
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (!isNew) {
                GroupCard(Modifier.padding(top = 10.dp)) {
                    BasicComponent(
                        title = "删除这条规则",
                        summary = "删除后立即生效，规则不可恢复",
                        onClick = { confirmDelete = true },
                    )
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }

    if (confirmDelete) {
        AppDialog({ confirmDelete = false }) {
            AppText("删除规则", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            AppText(
                "「" + (rule.name.ifBlank { rule.target }) + "」会被删除。",
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DialogAction("取消", onClick = { confirmDelete = false })
                DialogAction(
                    "删除",
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                )
            }
        }
    }

    if (entryOpen) {
        AppDialog({ entryOpen = false }) {
            AppText("指定入口页面", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            AppText(
                "「直接启动」「分享方式」有效，留空由系统按链接类型解析",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                item {
                    BasicComponent(
                        title = "由系统解析",
                        summary = if (rule.activity.isBlank()) "当前选择" else "清空指定入口",
                        onClick = {
                            rule = rule.copy(activity = "")
                            entryOpen = false
                        },
                    )
                }
                if (entries.isEmpty()) {
                    item {
                        BasicComponent(
                            title = "该应用没有可探测的入口",
                            summary = "未声明 VIEW 或 SEND 时保持留空即可",
                        )
                    }
                } else {
                    items(entries, key = { it.first }) { entry ->
                        BasicComponent(
                            title = entry.second,
                            summary = if (entry.first == rule.activity) "当前选择" else entry.first,
                            onClick = {
                                rule = rule.copy(activity = entry.first)
                                entryOpen = false
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DialogAction("关闭", onClick = { entryOpen = false })
            }
        }
    }

    if (pickerOpen) {
        AppPickerDialog(
            installed = installed,
            selected = rule.target,
            onDismiss = { pickerOpen = false },
            onPick = { item ->
                // 名字为空、或还等于上一个应用的显示名（说明是自动带出来的名），换应用时跟着改；
                // 用户自己起过名字就保留，不然改完目标应用列表里还是旧名字
                val oldLabel = installed.firstOrNull { it.pkg == rule.target }?.label
                val autoNamed = rule.name.isBlank() || rule.name == oldLabel
                rule = rule.copy(
                    target = item.pkg,
                    name = if (autoNamed) item.label else rule.name,
                )
                pickerOpen = false
            },
        )
    }
}

@Composable
private fun AppPickerDialog(
    installed: List<InstalledApps.Item>,
    selected: String,
    onDismiss: () -> Unit,
    onPick: (InstalledApps.Item) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    // 0=全部 1=用户 2=系统：系统应用默认混在几百条里，分开列才找得到
    var category by remember { mutableStateOf(0) }
    val pool = remember(installed, category) {
        when (category) {
            1 -> installed.filter { !it.system }
            2 -> installed.filter { it.system }
            else -> installed
        }
    }
    val filtered = remember(pool, query) {
        if (query.isBlank()) {
            pool
        } else {
            val q = query.trim()
            pool.filter { it.label.contains(q, true) || it.pkg.contains(q, true) }
        }
    }

    AppDialog(onDismiss) {
        AppText("选择目标应用", fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("全部应用", "用户", "系统").forEachIndexed { index, label ->
                val on = category == index
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (on) MiuixTheme.colorScheme.primary
                            else MiuixTheme.colorScheme.surfaceContainer,
                        )
                        .clickable { category = index }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    AppText(
                        label,
                        fontSize = 13.sp,
                        color = if (on) Color.White else MiuixTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        TextField(
            value = query,
            onValueChange = { query = it },
            label = "搜索应用名或包名",
            useLabelAsPlaceholder = true,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        if (filtered.isEmpty()) {
            AppText(
                "没有匹配的应用",
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                items(filtered, key = { it.pkg }) { item ->
                    BasicComponent(
                        title = item.label,
                        summary = if (item.pkg == selected) "当前选择" else item.pkg,
                        startAction = { AppIcon(item.pkg, size = 32.dp) },
                        onClick = { onPick(item) },
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DialogAction("取消", onClick = onDismiss)
        }
    }
}

/**
 * 云端规则导入。
 *
 * 地址完全由用户提供，模块不内置任何托管点，也不做任何上报。
 */
@Composable
private fun CloudImportDialog(
    onDismiss: () -> Unit,
    onImport: (List<DispatchRule>) -> Unit,
) {
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var fetched by remember { mutableStateOf<List<DispatchRule>>(emptyList()) }
    val scope = rememberCoroutineScope()

    fun load() {
        if (busy) return
        busy = true
        message = null
        fetched = emptyList()
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { CloudRules.fetch(address) } }
            busy = false
            result.onSuccess { list ->
                fetched = list
                message = if (list.isEmpty()) "没有解析到有效规则" else "解析到 ${list.size} 条规则"
            }.onFailure {
                message = "获取失败：${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    AppDialog(onDismiss) {
        AppText("从云端导入", fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        AppText(
            "填入返回 JSON 的地址，支持裸数组、dispatch 或 rules 结构",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        TextField(
            value = address,
            onValueChange = {
                address = it
                message = null
                fetched = emptyList()
            },
            label = "https://…/rules.json",
            useLabelAsPlaceholder = true,
            singleLine = false,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        message?.let {
            AppText(it, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(10.dp))
        }
        if (fetched.isNotEmpty()) {
            LazyColumn(Modifier.heightIn(max = 260.dp)) {
                items(fetched, key = { it.target + it.match }) { rule ->
                    BasicComponent(
                        title = rule.name.ifBlank { rule.target },
                        summary = "${matchLabel(rule.matchMode)} ${matchSummary(rule.match)} · " +
                            actionLabel(rule.action),
                        startAction = { AppIcon(rule.target, size = 32.dp) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DialogAction("关闭", onClick = onDismiss)
            Spacer(Modifier.width(4.dp))
            DialogAction(
                if (busy) "获取中…" else "获取",
                primary = fetched.isEmpty(),
                onClick = { load() },
            )
            if (fetched.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                DialogAction("添加 ${fetched.size} 条", primary = true, onClick = { onImport(fetched) })
            }
        }
    }
}

/** 页面级全宽主按钮：执行测试、保存规则都用它，和列表里的行式入口区分开。 */
@Composable
private fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tap = rememberTapHaptics()
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (enabled) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                },
            )
            .clickable(enabled = enabled) {
                tap()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) {
                Color.White
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
        )
    }
}

/** 紧凑规则行：图标 28dp + 两行文字 + 开关，一行约 56dp，规则多时也能一屏看十来条。 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun CompactRuleRow(
    title: String,
    summary: String,
    pkg: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    dimmed: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 总开关关闭时：整行压暗、点按不进编辑、开关也不让动；
            // 但长按删除要留着 —— 暂停期间照样可以清理不要的规则
            .alpha(if (dimmed) 0.4f else 1f)
            .combinedClickable(
                onClick = { if (!dimmed) onClick() },
                onLongClick = onLongClick,
            )
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(pkg, size = 28.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            AppText(title, fontSize = 15.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            AppText(
                summary,
                fontSize = 12.sp,
                maxLines = 1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = if (dimmed) null else onToggle,
            enabled = !dimmed,
            // 总开关关闭时开关本身也再淡一档，否则那抹蓝色比灰掉的文字还抢眼
            modifier = Modifier.alpha(if (dimmed) 0.6f else 1f),
        )
        NxbArrowStrong()
    }
}

/** 全局测试：输入一条链接，看它会被哪条规则接走，不真正启动应用。 */
@Composable
private fun TestDialog(
    rules: List<DispatchRule>,
    names: Map<String, String>,
    rulesEnabled: Boolean = true,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }

    AppDialog(onDismiss) {
        AppText("测试规则", fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        AppText(
            "按当前启用中的规则判断去向，不会真正启动应用",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        TextField(
            value = input,
            onValueChange = {
                input = it
                result = null
            },
            label = "输入链接或复制内容",
            useLabelAsPlaceholder = true,
            singleLine = false,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        AppText(
            result ?: "等待测试",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DialogAction("关闭", onClick = onDismiss)
            Spacer(Modifier.width(4.dp))
            DialogAction(
                "执行测试",
                primary = true,
                onClick = {
                    // 输入可以是链接，也可以是一段地址/口令（文本规则据此匹配）
                    val raw = input.trim()
                    result = when {
                        raw.isEmpty() -> "先输入链接或一段文本"
                        !rulesEnabled -> "规则总开关已关闭，实际不会命中任何规则"
                        rules.isEmpty() -> "当前没有启用中的规则，将交由系统浏览器打开"
                        else -> {
                            val hit = UrlUtil.matchDispatch(raw, rules, DispatchRule.FROM_CLICK)
                            if (hit == null) {
                                "未命中：该链接将交由系统浏览器打开"
                            } else {
                                val label = names[hit.target] ?: hit.target
                                val finalUrl = UrlUtil.expandDispatch(raw, hit).ifBlank {
                                    "（提示：规则要求的字段没提取到，实际会回退原链接）"
                                }
                                "命中 → ${actionLabel(hit.action)}｜${label}\n最终链接：${finalUrl}"
                            }
                        }
                    }
                },
            )
        }
    }
}

/** 匹配栏的即时校验结果：ok=false 时把问题直接写出来，别等保存完才发现永远不命中。 */
private data class MatchCheck(
    val ok: Boolean,
    val message: String,
    /** 建议值：用户贴了整条链接时，一键换成纯域名。 */
    val suggest: String? = null,
)

private fun matchCheck(match: String, mode: String): MatchCheck {
    val v = match.trim()
    if (v.isEmpty()) {
        return MatchCheck(false, "这一栏决定什么样的链接会被接住，先填一个试试")
    }
    if (mode == DispatchRule.MATCH_REGEX || mode == DispatchRule.MATCH_TEXT) {
        val err = runCatching { Regex(v) }.exceptionOrNull()
        return if (err == null) {
            MatchCheck(true, "正则语法正确，保存后立即生效")
        } else {
            MatchCheck(false, "正则语法错误：" + (err.message ?: "无法编译").take(80))
        }
    }
    val first = v.substringBefore(' ').trim()
    val host = UrlUtil.hostOf(first)
    if (mode == DispatchRule.MATCH_HOST) {
        if (first.contains("://") && !host.isNullOrBlank()) {
            return MatchCheck(true, "这是整条链接，域名是 $host", suggest = host)
        }
        if (host.isNullOrBlank() && v.contains('/')) {
            return MatchCheck(false, "域名匹配只比域名，带 / 路径不会命中；只写主机名即可")
        }
        return MatchCheck(true, "保存后立即生效")
    }
    return MatchCheck(true, "保存后立即生效")
}

/** 保存前自检：用一条真实链接走完整匹配，把「会不会命中、最后交给谁」当场说清楚。 */
private data class SelfCheck(val ok: Boolean, val title: String, val detail: String)

private fun selfCheck(sample: String, rule: DispatchRule, targetLabel: String, inScope: Boolean?): SelfCheck {
    val text = sample.trim()
    if (text.isEmpty()) {
        return SelfCheck(false, "还没有示例链接", "复制一条准备测试的链接，粘到上面，这里会告诉你它会不会命中")
    }
    if (rule.target.isBlank()) {
        return SelfCheck(false, "还没选目标应用", "先在上面选一个目标应用，自检才有意义")
    }
    val from = if (rule.source == DispatchRule.FROM_CLICK) DispatchRule.FROM_CLICK else DispatchRule.FROM_COPY
    val hit = UrlUtil.matchDispatch(text, listOf(rule.copy(enabled = true)), from)
    if (hit == null) {
        return SelfCheck(
            false,
            "这条规则接不住它",
            when (rule.matchMode) {
                DispatchRule.MATCH_HOST -> "域名匹配只比主机名，链接里的路径和参数不参与"
                DispatchRule.MATCH_EXACT -> "精确匹配要求整条链接完全一致"
                DispatchRule.MATCH_REGEX, DispatchRule.MATCH_TEXT -> "正则没匹配上，先看匹配栏下面的语法提示"
                else -> "检查匹配模式与内容是否对得上"
            },
        )
    }
    val finalUrl = UrlUtil.expandDispatch(text, rule, sample).ifBlank { UrlUtil.findUri(text) ?: text }
    val scopeNote = when {
        inScope == null -> "（读不到作用域，无法确认是否已勾选）"
        !inScope && rule.source != DispatchRule.FROM_COPY -> "；注意：${targetLabel}不在 LSPosed 作用域，点击链路不会生效"
        else -> ""
    }
    return SelfCheck(
        true,
        "命中 → 交给 $targetLabel",
        "最终地址：$finalUrl$scopeNote",
    )
}
