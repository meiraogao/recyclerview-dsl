package io.github.meiraogao.recyclerdsl.diff

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.BaseData
import io.github.meiraogao.recyclerdsl.adapter.DslAdapter
import io.github.meiraogao.recyclerdsl.items.ItemBinder
import io.github.meiraogao.recyclerdsl.items.Payload
import io.github.meiraogao.recyclerdsl.items.TypeRegistry

/**
 * 增量刷新：算 Diff、替换数据、派发更新。
 *
 * 为了让 Diff 能在后台线程计算，流程拆成三步：
 * 1. [capture]（主线程）：把注册表里的绑定器、payload 和 diff 配置拍成 [Environment] 快照。
 *    TypeRegistry 内部有 HashMap 缓存，只允许主线程访问，计算阶段不能直接读它。
 * 2. [calculate]（任意线程）：纯计算，只读快照。
 * 3. [dispatch]（主线程）：替换数据并派发更新。
 *
 * 「是否同一个 item」的优先级：`diff { sameItem }` > 绑定器的 key / [BaseData.diffKey] > 内容相等。
 * 「内容是否相同」固定用 equals，只有不相等时才会计算变化（payload + 自定义标记）。
 */
internal object ListDiffer {

    /**
     * 一次 Diff 需要的全部输入。主线程拍好快照后，计算阶段不再依赖注册表和配置，
     * 因此绑定器的 key、`sameItem`、`changes`、payload 的 extract 都可能在后台线程执行。
     */
    internal class Environment(
        val oldList: List<Any>,
        val newList: List<Any>,
        private val binders: Map<Class<*>, ItemBinder<Any, RecyclerView.ViewHolder>>,
        private val payloadSpecs: Map<Class<*>, List<Payload<*, *>>>,
        internal val sameItem: ((old: Any, new: Any) -> Boolean)?,
        internal val changes: ((old: Any, new: Any) -> Set<Any>)?,
        val detectMoves: Boolean
    ) {
        internal fun identityOf(data: Any): Any? =
            binders.getValue(data.javaClass).keyOf(data) ?: (data as? BaseData)?.diffKey

        internal fun payloadSpecsOf(dataClass: Class<*>): List<Payload<*, *>> =
            payloadSpecs[dataClass].orEmpty()
    }

    /** 主线程：按新旧列表里出现过的数据类型拍快照 */
    fun capture(
        oldList: List<Any>,
        newList: List<Any>,
        registry: TypeRegistry,
        config: DiffScope
    ): Environment {
        // 两个列表里出现过的类型都要拍：Diff 会拿旧数据取身份标识、拿新数据取 payload
        val classes = LinkedHashSet<Class<*>>()
        oldList.forEach { classes += it.javaClass }
        newList.forEach { classes += it.javaClass }
        val binders = classes.associateWith { registry.binderFor(it) }
        val payloadSpecs = classes.associateWith { registry.payloadSpecsOf(it) }
        return Environment(
            oldList = oldList,
            newList = newList,
            binders = binders,
            payloadSpecs = payloadSpecs,
            sameItem = config.sameItem,
            changes = config.changes,
            detectMoves = config.detectMoves
        )
    }

    /** 纯计算，可以在任意线程执行 */
    fun calculate(env: Environment): DiffUtil.DiffResult =
        DiffUtil.calculateDiff(Callback(env), env.detectMoves)

    /** 主线程：先替换数据再派发更新，保证 notify 期间 getItemCount 与数据一致 */
    fun dispatch(adapter: DslAdapter, newList: List<Any>, result: DiffUtil.DiffResult) {
        adapter.replaceItems(newList)
        result.dispatchUpdatesTo(adapter)
    }

    private class Callback(private val env: Environment) : DiffUtil.Callback() {

        override fun getOldListSize(): Int = env.oldList.size

        override fun getNewListSize(): Int = env.newList.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val old = env.oldList[oldItemPosition]
            val new = env.newList[newItemPosition]
            env.sameItem?.let { return it(old, new) }
            // 类型不同就不是同一个 item，交给 DiffUtil 走删除加插入
            if (old.javaClass != new.javaClass) return false
            val oldKey = env.identityOf(old)
            val newKey = env.identityOf(new)
            if (oldKey != null && newKey != null) return oldKey == newKey
            // 没有稳定标识时退化为内容相等，避免内容没变的 item 被当成「换了一个」
            return old == new
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            env.oldList[oldItemPosition] == env.newList[newItemPosition]

        override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? {
            val old = env.oldList[oldItemPosition]
            val new = env.newList[newItemPosition]
            val markers = env.changes?.invoke(old, new).orEmpty()
            val changedPayloads = env.payloadSpecsOf(new.javaClass)
                .filter { spec -> spec.valueOf(old) != spec.valueOf(new) }
            return ChangeSet(changedPayloads, markers)
                .takeIf { it.payloads.isNotEmpty() || it.markers.isNotEmpty() }
        }
    }
}
