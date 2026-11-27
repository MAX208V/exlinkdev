package io.github.sol01st.nobrowser.data.notice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Bundle
import com.xzakota.hyper.notification.focus.FocusNotification
import com.xzakota.hyper.notification.island.model.PicInfo
import com.xzakota.hyper.notification.island.model.TextInfo
import io.github.sol01st.nobrowser.R

/**
 * 小米超级岛的参数构造。
 *
 * 全部走 miui.focus.param 这个 extras，不需要任何权限；能不能真的显示成卡片，
 * 取决于小米那边的白名单（见设置页的说明）。
 *
 * 实测出来的对应关系（每一处都只能放一个东西，且不是按字段名想当然）：
 *  - `iconTextInfo.title`：状态栏胶囊右边那串字。写标题会让胶囊很长，所以只放应用名。
 *  - `iconTextInfo.content`：下拉通知栏展开时的正文。
 *  - `bigIslandArea.textInfo`：大卡片里的两行字（标题 + 副标题）。
 *  - `bigIslandArea.imageTextInfoLeft`：大卡片左侧的图标。
 *  - 顶层 `picInfo`：大卡片**右侧**那一枚图。`imageTextInfoRight` 传什么都被它盖掉。
 *  - `smallIslandArea.picInfo`：岛收缩态的那一枚图标。
 *
 * 另外两个坑：顶层 `picInfo` 不能删（缺了整张卡都不出现）；
 * `islandTimeout` 单位是毫秒，填秒数会让岛一闪而过。
 */
object IslandNotice {

    fun extras(
        ctx: Context,
        title: String,
        content: String,
        appName: String,
        appIcon: Bitmap?,
        glow: Boolean,
        taskId: String,
        timeoutSec: Int,
    ): Bundle =
        FocusNotification.buildV3 {
            // 卡片上那一行字：只放应用名，长了胶囊会跟着变宽
            val cardTitle = title
            val logo = appIcon?.let { Icon.createWithBitmap(it) }
                ?: Icon.createWithResource(ctx, R.drawable.ic_notice_link)
            val logoKey = createPicture("key_logo", logo)
            // 卡片右侧的「前往」小箭头
            val arrowKey = createPicture(
                "key_arrow",
                Icon.createWithResource(ctx, R.drawable.ic_notice_arrow),
            )

            // 每条链接都是一个独立的岛任务：notifyId 相同的话，小米会把后一条当成
            // 前一条的更新，用户滑掉之后就不再浮出来了。
            this.notifyId = taskId
            updatable = false

            ticker = appName
            tickerPic = logoKey
            islandFirstFloat = true
            enableFloat = true
            if (timeoutSec > 0) timeout = timeoutSec
            if (glow) outEffectSrc = "outer_glow"

            island {
                islandProperty = 1
                if (timeoutSec > 0) islandTimeout = timeoutSec * 1000

                bigIslandArea {
                    // 左：目标应用图标
                    imageTextInfoLeft {
                        type = 1
                        picInfo = PicInfo().apply {
                            type = 1
                            pic = logoKey
                        }
                    }
                    // 文字走 imageTextInfoRight（type=3 是文本），照抄 InstallerX 的结构。
                    // 之前用 bigIslandArea.textInfo 放两行，胶囊会被这行内容撑到满屏。
                    imageTextInfoRight {
                        type = 3
                        textInfo {
                            this.title = cardTitle
                        }
                    }
                }

                smallIslandArea {
                    picInfo = PicInfo().apply {
                        type = 1
                        pic = logoKey
                    }
                }
            }

            // 展开成通知栏时用短名，避免标题把整条撑长
            iconTextInfo {
                this.title = appName
                this.content = content
                animIconInfo {
                    type = 0
                    src = logoKey
                }
            }

            // 顶层主图 = 大卡片右侧那一枚，这里换成箭头
            picInfo {
                type = 1
                pic = arrowKey
                picDark = arrowKey
            }
        }
}
