package io.github.meiraogao.recyclerdsl.sample

import io.github.meiraogao.recyclerdsl.BaseData

/** 文本 item：演示 payload 局部刷新，身份标识由 item 的 key 提供 */
data class TextData(val id: Long, val title: String, val subtitle: String)

/** 分组标题：演示可选基类 BaseData，身份标识由 diffKey 提供 */
data class HeaderData(val id: Long, val title: String) : BaseData() {
    override val diffKey: Any? get() = id
}

/** 横幅：演示自定义 ItemBinder，身份标识由 keyOf 提供 */
data class BannerData(val id: Long, val message: String)

/** 对比页面用的行数据：传统写法和 DSL 写法渲染同一份数据 */
data class RowData(val id: Long, val title: String, val subtitle: String)
