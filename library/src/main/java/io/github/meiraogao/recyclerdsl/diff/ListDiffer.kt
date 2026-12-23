package io.github.meiraogao.recyclerdsl.diff

import androidx.recyclerview.widget.DiffUtil
import io.github.meiraogao.recyclerdsl.BaseData
import io.github.meiraogao.recyclerdsl.adapter.DslAdapter
import io.github.meiraogao.recyclerdsl.items.TypeRegistry

/**
 * 增量刷新：算 Diff、替换数据、派发更新。
 *
 * 「是否同一个 item」的优先级：`diff { sameItem }` > 绑定器的 key / [BaseData.diffKey] > 内容相等。
 * 「内容是否相同」固定用 equals，只有不相等时才会计算变化（payload + 自定义标记）。
 */
internal object ListDiffer {

    fun apply(
        adapter: DslAdapter,
        oldList: List<Any>,
        newList: List<Any>,
        registry: TypeRegistry,
        config: DiffScope
    ) {
        val result = DiffUtil.calculateDiff(Callback(oldList, newList, registry, config), config.detectMoves)
        // 先替换数据再派发更新，保证 notify 期间 getItemCount 与数据一致
        adapter.replaceItems(newList)
        result.dispatchUpdatesTo(adapter)
    }

    private class Callback(
        private val oldList: List<Any>,
        private val newList: List<Any>,
        private val registry: TypeRegistry,
        private val config: DiffScope
    ) : DiffUtil.Callback() {

        override fun getOldListSize(): Int = oldList.size

        override fun getNewListSize(): Int = newList.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val old = oldList[oldItemPosition]
            val new = newList[newItemPosition]
            config.sameItem?.let { return it(old, new) }
            // 类型不同就不是同一个 item，交给 DiffUtil 走删除加插入
            if (old.javaClass != new.javaClass) return false
            val oldKey = identityOf(old)
            val newKey = identityOf(new)
            if (oldKey != null && newKey != null) return oldKey == newKey
            // 没有稳定标识时退化为内容相等，避免内容没变的 item 被当成「换了一个」
            return old == new
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            oldList[oldItemPosition] == newList[newItemPosition]

        override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? {
            val old = oldList[oldItemPosition]
            val new = newList[newItemPosition]
            val markers = config.changes?.invoke(old, new).orEmpty()
            val changedPayloads = registry.payloadSpecsOf(new.javaClass)
                .filter { spec -> spec.valueOf(old) != spec.valueOf(new) }
            return ChangeSet(changedPayloads, markers)
                .takeIf { it.payloads.isNotEmpty() || it.markers.isNotEmpty() }
        }

        private fun identityOf(data: Any): Any? =
            registry.binderFor(data.javaClass).keyOf(data) ?: (data as? BaseData)?.diffKey
    }
}
