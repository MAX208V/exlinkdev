package io.github.sol01st.nobrowser.ui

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
    /** 编辑态需要收起底栏，避免遮挡表单。 */
    onEditingChange: (Boolean) -> Unit = {},
) {
    var rules by remember { mutableStateOf(store.loadDispatch()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var cloudOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var testOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val installed = remember { InstalledApps.load(context) }
    val names = remember(installed) { installed.associate { it.pkg to it.label } }

    val isEditing = editing != null
    LaunchedEffect(isEditing) { onEditingChange(isEditing) }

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
                onSave = { rule ->
                    val list = rules.toMutableList()
                    // 新规则插到最前面：规则一多，最后加的那条要往下翻才能看到
                    if (index in list.indices) list[index] = rule else list.add(0, rule)
                    commit(list)
                    // 新增保存后转为编辑态：用户可能还要继续改，不退回列表；索引跟着置顶后变 0
                    if (index < 0) editing = 0
                    HintState.show("已保存")
                },
            )
        } else {

    if (testOpen) {
        TestDialog(
            rules = rules,
            names = names,
            onDismiss = { testOpen = false },
        )
    }

    if (menuOpen) {
        AppDialog({ menuOpen = false }) {
            AppText("规则管理", fontSize = 18.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(10.dp))
            BasicComponent(
                title = "新增规则",
                summary = "按链接特征指定目标应用与启动方式",
                onClick = {
                    menuOpen = false
                    editing = -1
                },
            )
            GroupDivider()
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

    val scrollBehavior = MiuixScrollBehavior()

    NxbPageScaffold(
        title = "规则",
        largeTitle = "规则",
        scrollBehavior = scrollBehavior,
        // 副标题只留一行：两行时折叠后小标题和两行说明会挤在一起，观感很乱
        subtitle = "命中规则的链接改投指定应用",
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
                bottom = listBottomPadding(100.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                GroupCard {
                    BasicComponent(
                        title = "新增规则",
                        summary = "按链接特征指定目标应用与启动方式",
                        onClick = { editing = -1 },
                    )
                }
            }

            item { SmallTitle("分发规则") }

            if (rules.isEmpty()) {
                item {
                    GroupCard {
                        BasicComponent(
                            title = "尚未配置分发规则",
                            summary = "当前所有链接仍交由系统浏览器打开",
                            onClick = { editing = -1 },
                        )
                    }
                }
            } else {
                item {
                    GroupCard {
                        rules.forEachIndexed { index, rule ->
                            if (index > 0) GroupDivider()
                            CompactRuleRow(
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
                            )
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

/** 单条规则的编辑页。 */
@Composable
private fun DispatchEditScreen(
    initial: DispatchRule,
    isNew: Boolean,
    installed: List<InstalledApps.Item>,
    onCancel: () -> Unit,
    onSave: (DispatchRule) -> Unit,
) {
    var rule by remember { mutableStateOf(initial) }
    var pickerOpen by remember { mutableStateOf(false) }
    var entryOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // 目标应用一换就重新探测，结果很少，直接同步查
    val entries = remember(rule.target) { probeEntries(context, rule.target) }
    var rewriteOpen by remember {
        mutableStateOf(initial.template.isNotBlank() || initial.extract.isNotBlank())
    }

    // 没有这一行，侧滑返回会直接从编辑页退到桌面
    BackHandler { onCancel() }

    val scrollBehavior = MiuixScrollBehavior()
    val scroll = rememberScrollState()

    val actionItems = listOf("直接启动", "分享方式", "自定义 Scheme", "复制后启动")
    val actionValues = listOf(
        DispatchRule.OPEN_VIEW,
        DispatchRule.OPEN_SEND,
        DispatchRule.OPEN_SCHEME,
        DispatchRule.OPEN_COPY,
    )
    val matchItems = listOf("域名匹配", "精确匹配", "正则表达式")
    val matchValues = listOf(
        DispatchRule.MATCH_HOST,
        DispatchRule.MATCH_EXACT,
        DispatchRule.MATCH_REGEX,
    )

    fun submit() {
        when {
            rule.target.isBlank() -> HintState.show("请先选择目标应用")
            rule.match.isBlank() -> HintState.show("请填写匹配内容")
            else -> onSave(rule)
        }
    }

    NxbPageScaffold(
        title = if (isNew) "新增规则" else "编辑规则",
        largeTitle = if (isNew) "新增规则" else "编辑规则",
        scrollBehavior = scrollBehavior,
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
                            DispatchRule.MATCH_EXACT -> "输入完整链接，多个用空格分隔"
                            else -> "输入域名或关键词，多个用空格分隔"
                        },
                        useLabelAsPlaceholder = true,
                        singleLine = rule.matchMode != DispatchRule.MATCH_REGEX,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    AppText(
                        matchDescription(rule.matchMode),
                        fontSize = 12.sp,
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
                // 触发来源跟匹配模式、启动方式一样是下拉：放在同一张卡里，属于核心选项，不算高级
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
                if (rule.action != DispatchRule.OPEN_COPY) {
                    GroupDivider()
                    BasicComponent(
                        title = "指定入口页面",
                        summary = rule.activity.ifBlank { "留空则由系统按链接类型解析" },
                        endActions = { NxbArrow() },
                        onClick = { entryOpen = true },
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
                    title = "展开短链接",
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

            Spacer(Modifier.height(32.dp))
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
    val filtered = remember(installed, query) {
        if (query.isBlank()) {
            installed
        } else {
            val q = query.trim()
            installed.filter { it.label.contains(q, true) || it.pkg.contains(q, true) }
        }
    }

    AppDialog(onDismiss) {
        AppText("选择目标应用", fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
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
@Composable
private fun CompactRuleRow(
    title: String,
    summary: String,
    pkg: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
        Switch(checked = enabled, onCheckedChange = onToggle)
    }
}

/** 全局测试：输入一条链接，看它会被哪条规则接走，不真正启动应用。 */
@Composable
private fun TestDialog(
    rules: List<DispatchRule>,
    names: Map<String, String>,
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
                    val url = UrlUtil.normalize(input.trim())
                    result = when {
                        url == null -> "未识别到有效链接"
                        rules.isEmpty() -> "当前没有启用中的规则，将交由系统浏览器打开"
                        else -> {
                            val hit = UrlUtil.matchDispatch(url, rules, DispatchRule.FROM_CLICK)
                            if (hit == null) {
                                "未命中：该链接将交由系统浏览器打开"
                            } else {
                                val label = names[hit.target] ?: hit.target
                                val finalUrl = UrlUtil.expandDispatch(url, hit)
                                "命中 → ${actionLabel(hit.action)}｜${label}\n最终链接：${finalUrl}"
                            }
                        }
                    }
                },
            )
        }
    }
}
