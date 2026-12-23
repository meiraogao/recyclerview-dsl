package io.github.meiraogao.recyclerdsl.diff

import io.github.meiraogao.recyclerdsl.items.Payload

/**
 * 一个 item 的变化描述：变化的 payload 列表 + 自定义变化标记。
 * 作为 DiffUtil 的 payload 对象交给 adapter，局部绑定时再拆开用。
 */
internal class ChangeSet(
    val payloads: List<Payload<*, *>>,
    val markers: Set<Any>
) {
    companion object {
        /** DiffUtil 可能把同一个 item 的多次 payload 合并成一个列表，这里统一去重 */
        fun merge(sets: List<ChangeSet>): ChangeSet {
            val payloads = LinkedHashSet<Payload<*, *>>()
            val markers = LinkedHashSet<Any>()
            sets.forEach { set ->
                payloads.addAll(set.payloads)
                markers.addAll(set.markers)
            }
            return ChangeSet(payloads.toList(), markers)
        }
    }
}
