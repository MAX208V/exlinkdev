package io.github.sol01st.nobrowser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.sol01st.nobrowser.data.RestoreGroup
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 恢复前的预览：列出能恢复的四块数据，默认全勾，可只恢复其中几块。
 *
 * 用开关行而不是勾选框：和模块里其它设置页长得一样（HyperOS 的开关语义），
 * 也不至于像一份「清单表格」。
 */
@Composable
fun RestoreDialog(
    title: String,
    detail: String,
    entryCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Set<RestoreGroup>) -> Unit,
) {
    val checked = remember { mutableStateMapOf<RestoreGroup, Boolean>() }
    RestoreGroup.entries.forEach { checked[it] = true }

    AppDialog(onDismiss) {
        AppText(title, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        AppText(
            detail,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        Column {
            RestoreGroup.entries.forEach { group ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        AppText(group.label, fontSize = 14.sp)
                        AppText(
                            group.hint,
                            fontSize = 11.sp,
                            maxLines = 1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Switch(
                        checked = checked[group] == true,
                        onCheckedChange = { checked[group] = it },
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        AppText(
            if (checked.values.all { it }) {
                "这份备份共 $entryCount 项数据"
            } else {
                "只覆盖勾选的部分，其余保持本机现状"
            },
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(14.dp))
        DialogActions {
            DialogAction("取消", onClick = onDismiss)
            DialogAction(
                "恢复",
                primary = true,
                onClick = {
                    val selected = checked.filterValues { it }.keys.toSet()
                    if (selected.isEmpty()) {
                        HintState.show("至少勾选一项")
                    } else {
                        onConfirm(selected)
                    }
                },
            )
        }
    }
}
