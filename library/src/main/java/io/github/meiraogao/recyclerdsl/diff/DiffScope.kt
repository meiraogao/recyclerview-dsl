package io.github.meiraogao.recyclerdsl.diff

/**
 * Diff 配置区。
 *
 * ```kotlin
 * diff {
 *     sameItem { old, new -> (old as TextData).id == (new as TextData).id }
 *     changes { old, new -> setOf("title") }
 *     detectMoves(false)
 * }
 * ```
 */
class DiffScope internal constructor() {

    internal var sameItem: ((old: Any, new: Any) -> Boolean)? = null
        private set

    internal var changes: ((old: Any, new: Any) -> Set<Any>)? = null
        private set

    internal var detectMoves: Boolean = true
        private set

    /** 自定义「是否同一个 item」，优先级高于 key 和内容相等 */
    fun sameItem(block: (old: Any, new: Any) -> Boolean) {
        sameItem = block
    }

    /** 自定义变化标记，交给自定义绑定器的 `onBind(holder, data, position, changes)` 处理 */
    fun changes(block: (old: Any, new: Any) -> Set<Any>) {
        changes = block
    }

    /** 是否让 DiffUtil 检测移动，默认开启 */
    fun detectMoves(enable: Boolean) {
        detectMoves = enable
    }
}
