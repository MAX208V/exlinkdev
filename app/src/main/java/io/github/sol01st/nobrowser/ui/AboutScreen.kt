package io.github.sol01st.nobrowser.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sol01st.nobrowser.BuildConfig
import io.github.sol01st.nobrowser.data.ModuleState
import io.github.sol01st.nobrowser.data.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.basic.SmallTitle

@Composable
fun AboutScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var checking by remember { mutableStateOf(false) }
    var latest by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun checkUpdate() {
        if (checking) return
        checking = true
        note = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { UpdateChecker.check() }
            checking = false
            when (result) {
                is UpdateChecker.Result.Newer -> {
                    latest = result.version
                    note = "发现新版本 ${result.version}，点击前往下载"
                    openUrl(result.url)
                }

                UpdateChecker.Result.Latest -> {
                    latest = null
                    note = "已是最新版本"
                }

                is UpdateChecker.Result.Failed -> {
                    latest = null
                    note = "检查失败：${result.reason}"
                }
            }
        }
    }

    val deviceName = remember {
        runCatching { Settings.Global.getString(context.contentResolver, "device_name") }
            .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: Build.MODEL
    }
    val androidLine = Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")"

    // 框架信息要问 binder，异步取一次即可：关于页不需要实时状态
    var frameworkLine by remember { mutableStateOf("读取中…") }
    LaunchedEffect(Unit) {
        val info = withContext(Dispatchers.IO) { ModuleState.query() }
        frameworkLine = if (!info.connected) {
            "未连接"
        } else {
            val name = listOfNotNull(info.framework, info.version)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { "已连接" }
            if (info.apiVersion > 0) "$name · API ${info.apiVersion}" else name
        }
    }

    val listState = rememberLazyListState()

    // 和首页一致：大标题上滑折叠成中间小标题
    val scrollBehavior = MiuixScrollBehavior()
    NxbPageScaffold(
        title = "关于",
        largeTitle = "关于",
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
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SmallTitle("设备") }
            item {
                GroupCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LabelValue("设备名称", deviceName)
                        LabelValue("设备型号", Build.MODEL)
                        LabelValue("Android 版本", androidLine)
                        LabelValue("框架服务", frameworkLine)
                    }
                }
            }

            item { SmallTitle("更新") }
            item {
                GroupCard {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        LabelValue("当前版本", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
                    }
                    GroupDivider(startIndent = 16.dp)
                    BasicComponent(
                        title = if (checking) "正在检查…" else "检查更新",
                        summary = note
                            ?: if (latest != null) "发现新版本 $latest" else "从 GitHub 获取最新版本号",
                        enabled = !checking,
                        onClick = { checkUpdate() },
                    )
                    GroupDivider(startIndent = 16.dp)
                    BasicComponent(
                        title = "GitHub 仓库",
                        summary = "SoL01St/exlindev",
                        onClick = { openUrl("https://github.com/SoL01St/exlindev") },
                    )
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

