package io.github.meiraogao.recyclerdsl.sample.compare

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.sample.RowData
import io.github.meiraogao.recyclerdsl.sample.databinding.ItemRowBinding

/** 传统写法：Adapter + ViewHolder + 手写 DiffUtil.Callback */
class TraditionalAdapter : RecyclerView.Adapter<TraditionalAdapter.Holder>() {

    private val items = mutableListOf<RowData>()

    class Holder(val binding: ItemRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.binding.title.text = item.title
        holder.binding.subtitle.text = item.subtitle
    }

    /** 增量刷新：身份判断和内容判断都要自己写，写完再派发更新 */
    fun submit(newItems: List<RowData>) {
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = items.size

            override fun getNewListSize(): Int = newItems.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                items[oldItemPosition].id == newItems[newItemPosition].id

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                items[oldItemPosition] == newItems[newItemPosition]
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }
}

/** 挂到 RecyclerView 上：设置布局管理器，再设置 Adapter */
fun RecyclerView.setupTraditional(): TraditionalAdapter {
    layoutManager = LinearLayoutManager(context)
    return TraditionalAdapter().also { adapter = it }
}
