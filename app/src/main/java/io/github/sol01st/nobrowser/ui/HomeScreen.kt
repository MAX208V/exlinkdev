package io.github.sol01st.nobrowser.ui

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 模块状态色：激活绿、未激活红、检测中灰。 */
private val StatusOk = Color(0xFF34C759)
private val StatusBad = Color(0xFFE5484D)
private val StatusUnknown = Color(0xFF8E8E93)

/**
 * 首页：模块状态大卡片 + 概览。
 *
 * 状态检测沿用应用页原来那块「模块已激活」的判断（[io.github.sol01st.nobrowser.data.ModuleState]），
 * 只是搬到这里做成 LSPosed 那样的一整张卡片，一眼能看到模块有没有在跑。
 */
@Composable
fun HomeScreen(
    moduleEnabled: Boolean?,
    enabledApps: Int,
    rulesCount: Int,
    rulesOn: Boolean,
    askOnClick: Boolean,
    listState: LazyListState,
    barState: TopAppBarState,
    onRefresh: () -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior(state = barState)
    NxbPageScaffold(
        title = "首页",
        largeTitle = "不用内置浏览器打开",
        subtitle = "点链接、复制链接，都按你的规则走",
        fallbackBarHeight = 196.dp,
        scrollBehavior = scrollBehavior,
        actions = {
            GlassIconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "刷新状态")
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
                bottom = listBottomPadding(110.dp),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { StatusCard(moduleEnabled) }

            item { SmallTitle("概览") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "已接管应用",
                        summary = if (enabledApps > 0) {
                            "$enabledApps 个应用里的链接点击会先经过本模块"
                        } else {
                            "还没有接管任何应用，去「应用」页打开开关"
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "应用直达规则",
                        summary = when {
                            rulesCount == 0 -> "还没有规则，去「规则」页新增"
                            rulesOn -> "$rulesCount 条规则生效中"
                            else -> "$rulesCount 条规则，总开关已关闭"
                        },
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "点击与复制",
                        summary = buildString {
                            append(if (askOnClick) "点链接先询问" else "点链接直接跳")
                            append(" · ")
                            append(if (rulesOn) "复制后按规则直达" else "复制后不响应")
                        },
                    )
                }
            }

            item { SmallTitle("状态说明") }
            item {
                GroupCard {
                    BasicComponent(
                        title = "怎么算激活",
                        summary = "LSPosed 里启用本模块，作用域勾选「系统框架」和要接管的应用，重启应用后生效",
                    )
                    GroupDivider()
                    BasicComponent(
                        title = "改了规则不生效",
                        summary = "重启一次被接管的应用；系统框架相关的改动要重启手机",
                    )
                }
            }
        }
    }
}

/** LSPosed 风格的大状态卡片：左侧应用图标，右侧标题 + 说明 + 状态点。 */
@Composable
private fun StatusCard(state: Boolean?) {
    val (title, detail, dot) = when (state) {
        true -> Triple(
            "模块已激活",
            "LSPosed 已启用本模块，作用域内应用重启后生效",
            StatusOk,
        )
        false -> Triple(
            "模块未激活",
            "在 LSPosed 里启用本模块，并勾选「系统框架」与要接管的应用",
            StatusBad,
        )
        else -> Triple("正在检测…", "读取模块状态中", StatusUnknown)
    }

    GroupCard(Modifier.padding(top = 6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(io.github.sol01st.nobrowser.core.Constants.SELF_PACKAGE, size = 44.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                AppText(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                AppText(
                    detail,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Box(
                Modifier
                    .size(10.dp)
                    .background(dot, CircleShape),
            )
        }
    }
}
