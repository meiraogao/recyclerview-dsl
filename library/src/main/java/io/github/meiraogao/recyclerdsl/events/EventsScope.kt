package io.github.meiraogao.recyclerdsl.events

/**
 * 事件配置区。
 *
 * ```kotlin
 * events {
 *     onItemClick { item, position -> }
 *     onDataChange { items -> }
 * }
 * ```
 */
class EventsScope internal constructor() {

    internal var itemClickListener: ((Any, Int) -> Unit)? = null
        private set

    internal var dataChangeListener: ((List<Any>) -> Unit)? = null
        private set

    /** 全局点击回调；数据类型自己的 `onClick` 返回 true 时不会触发 */
    fun onItemClick(listener: (item: Any, position: Int) -> Unit) {
        itemClickListener = listener
    }

    /** 每次 submit / observe 更新数据后回调 */
    fun onDataChange(listener: (items: List<Any>) -> Unit) {
        dataChangeListener = listener
    }
}
