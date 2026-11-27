package io.github.sol01st.nobrowser.data.notice

/**
 * 命中之后额外显示的通知形态。
 *
 * [NONE] 就是原来的样子：只弹右下角气泡，一条通知都不发。
 * 其余三档都是「气泡 + 通知」并存，通知只是多一条看得见的入口。
 */
enum class NoticeStyle(val key: String) {
    NONE("none"),
    STANDARD("standard"),
    LIVE("live"),
    MI_ISLAND("island"),
    ;

    companion object {
        fun of(key: String?): NoticeStyle = entries.firstOrNull { it.key == key } ?: NONE
    }
}
