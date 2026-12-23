package io.github.meiraogao.recyclerdsl.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.diff.ChangeSet
import io.github.meiraogao.recyclerdsl.items.PayloadAware
import io.github.meiraogao.recyclerdsl.items.TypeRegistry

/**
 * DSL 内部使用的 adapter：按数据类型从 [TypeRegistry] 取绑定器创建和绑定 ViewHolder。
 * 数据更新统一走 ListDiffer，不要直接改 [items]。
 */
internal class DslAdapter(private val registry: TypeRegistry) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var items: List<Any> = emptyList()
        private set

    var onItemClick: ((Any, Int) -> Unit)? = null

    fun replaceItems(newItems: List<Any>) {
        items = newItems
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = registry.viewTypeOf(items[position].javaClass)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val holder = registry.binderAt(viewType).onCreate(LayoutInflater.from(parent.context), parent)
        // 只在创建时挂一次监听，点击时再取当前位置，避免 ViewHolder 复用后 position 过期
        holder.itemView.setOnClickListener { onViewClicked(holder) }
        return holder
    }

    @Suppress("UNCHECKED_CAST")
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: List<Any>) {
        val data = items[position]
        val itemBinder = registry.binderAt(holder.itemViewType)
        val changeSets = payloads.filterIsInstance<ChangeSet>()
        if (changeSets.isEmpty()) {
            itemBinder.onBind(holder, data, position)
            return
        }
        val change = ChangeSet.merge(changeSets)
        val payloadAware = itemBinder as? PayloadAware<Any, RecyclerView.ViewHolder>
        if (payloadAware != null && change.payloads.isNotEmpty()) {
            payloadAware.renderPayloads(holder, data, change.payloads)
        } else {
            // 自定义绑定器只认变化标记；内置 item 绑定器没有 payload 变化时也走这里，退化为全量绑定
            itemBinder.onBind(holder, data, position, change.markers)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) =
        onBindViewHolder(holder, position, emptyList())

    private fun onViewClicked(holder: RecyclerView.ViewHolder) {
        // bindingAdapterPosition 是当前 adapter 内的位置，被 ConcatAdapter 包装时也不会偏移
        val position = holder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION) return
        val data = items.getOrNull(position) ?: return
        // 类型安全的点击回调优先，未消费时再走全局回调
        if (!registry.binderAt(holder.itemViewType).onItemClick(data)) {
            onItemClick?.invoke(data, position)
        }
    }
}
