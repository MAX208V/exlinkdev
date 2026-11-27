package io.github.sol01st.nobrowser.data.notice

import android.content.Context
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
 * 取决于小米那边的白名单——这就是 [ShizukuBridge] 存在的理由。
 *
 * 结构上分两态：
 *  - smallIslandArea：摄像头旁边那一小块，只放图标
 *  - bigIslandArea：展开后的大卡片，左边图标右边标题
 * 另外 iconTextInfo 是下拉通知栏展开时用的普通通知形态，和岛是两个独立分支。
 */
object IslandNotice {

    fun extras(
        ctx: Context,
        title: String,
        content: String,
        glow: Boolean,
        taskId: String,
    ): Bundle =
        FocusNotification.buildV3 {
            val logo = Icon.createWithResource(ctx, R.drawable.ic_notice_link)
            val logoKey = createPicture("key_logo", logo)

            // 每条链接都是一个独立的岛任务：notifyId 相同的话，小米会把后一条当成
            // 前一条的更新，用户滑掉之后就不再浮出来了。
            this.notifyId = taskId
            updatable = false
            ticker = title
            tickerPic = logoKey
            islandFirstFloat = true
            enableFloat = true
            if (glow) outEffectSrc = "outer_glow"

            island {
                islandProperty = 1

                bigIslandArea {
                    imageTextInfoLeft {
                        type = 1
                        picInfo = PicInfo().apply {
                            type = 1
                            pic = logoKey
                        }
                    }
                    imageTextInfoRight {
                        type = 3
                        textInfo = TextInfo().apply { this.title = title }
                    }
                }

                smallIslandArea {
                    picInfo = PicInfo().apply {
                        type = 1
                        pic = logoKey
                    }
                }
            }

            // 通知栏展开态：没有这一段，焦点通知拿不到标题，会显示成空白卡片
            iconTextInfo {
                this.title = title
                this.content = content
                animIconInfo {
                    type = 0
                    src = logoKey
                }
            }

            picInfo {
                type = 1
                pic = logoKey
                picDark = logoKey
            }
        }
}
