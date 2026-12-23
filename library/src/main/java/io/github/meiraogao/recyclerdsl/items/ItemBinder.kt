package io.github.meiraogao.recyclerdsl.items

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/**
 * 列表项绑定器：负责创建 ViewHolder 和把数据绑定到视图。
 *
 * 大多数场景用 `item<Data, ViewBinding>` 就够了；需要自定义 ViewHolder、非 ViewBinding 视图
 * 或自己处理局部刷新时，实现这个接口并用 `binder(...)` 注册。
 *
 * @param D 数据类型
 * @param VH ViewHolder 类型
 */
interface ItemBinder<D : Any, VH : RecyclerView.ViewHolder> {

    fun onCreate(inflater: LayoutInflater, parent: ViewGroup): VH

    /** 全量绑定 */
    fun onBind(holder: VH, data: D, position: Int)

    /**
     * 局部绑定：[changes] 是 `diff { changes { old, new -> ... } }` 产出的变化标记。
     * 默认退化为全量绑定；内置的 `item` 绑定器不依赖它，改由 payload 局部渲染。
     */
    fun onBind(holder: VH, data: D, position: Int, changes: Set<Any>) = onBind(holder, data, position)

    /** 身份标识；返回 null 表示没有稳定标识，Diff 退化为按内容比较 */
    fun keyOf(data: D): Any? = null

    /** 类型安全的点击回调；返回 true 表示已消费，不再触发全局 onItemClick */
    fun onItemClick(data: D): Boolean = false
}

/** 内部：支持按 payload 局部渲染的绑定器，由内置的 ViewBinding 绑定器实现 */
internal interface PayloadAware<D : Any, VH : RecyclerView.ViewHolder> {
    fun renderPayloads(holder: VH, data: D, payloads: List<Payload<*, *>>)
}
