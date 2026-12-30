package io.github.meiraogao.recyclerdsl.events

/**
 * 事件配置区。
 *
 * ```kotlin
 * events {
 *     onItemClick { item, position -> }
 *     onDataChange { items -> }
 *     onError { error -> }
 * }
 * ```
 */
class EventsScope internal constructor() {

    internal var itemClickListener: ((Any, Int) -> Unit)? = null
        private set

    internal var dataChangeListener: ((List<Any>) -> Unit)? = null
        private set

    internal var errorListener: ((Throwable) -> Unit)? = null
        private set

    /** 全局点击回调；数据类型自己的 `onClick` 返回 true 时不会触发 */
    fun onItemClick(listener: (item: Any, position: Int) -> Unit) {
        itemClickListener = listener
    }

    /** 每次 submit / observe 更新数据后回调 */
    fun onDataChange(listener: (items: List<Any>) -> Unit) {
        dataChangeListener = listener
    }

    /**
     * `observe` 单次发射处理失败时的回调（例如 Flow 发射了未注册的数据类型）。
     * 回调在主线程执行；本次失败数据会被跳过，订阅继续处理后续正常发射。
     * 不配置时仅通过 `RecyclerDslLog.e` 输出带堆栈的错误日志并跳过该次数据；回调自身抛出的非取消异常也会被捕获记日志，不影响后续发射。
     */
    fun onError(listener: (error: Throwable) -> Unit) {
        errorListener = listener
    }
}
