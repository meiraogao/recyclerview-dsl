package io.github.meiraogao.recyclerdsl.items

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import io.github.meiraogao.recyclerdsl.RecyclerDslLog

/**
 * 内置的 ViewBinding 绑定器，由 `item(...)` 创建。
 *
 * 全量绑定的顺序是先执行 bind，再渲染所有 payload：payload 声明的区域以 payload 渲染为准，
 * 这样即使 bind 里也写了同一块视图，也不会出现两套逻辑互相覆盖。
 * 局部刷新只渲染变化的 payload，不执行 bind。
 */
internal class BindingBinder<D : Any, VB : ViewBinding>(
    private val inflate: (LayoutInflater, ViewGroup, Boolean) -> VB,
    private val key: ((D) -> Any?)?,
    private val payloads: List<Payload<D, VB>>,
    private val onClick: ((D) -> Unit)?,
    private val bind: ((VB, D) -> Unit)?
) : ItemBinder<D, BindingBinder.Holder<VB>>, PayloadAware<D, BindingBinder.Holder<VB>> {

    class Holder<VB : ViewBinding>(val binding: VB) : RecyclerView.ViewHolder(binding.root)

    /** 局部刷新跳过 bind 的提示只打一次，避免长列表里刷屏；绑定都在主线程，不需要同步 */
    private var partialBindLogged = false

    override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): Holder<VB> =
        Holder(inflate(inflater, parent, false))

    override fun onBind(holder: Holder<VB>, data: D, position: Int) {
        bind?.invoke(holder.binding, data)
        payloads.forEach { it.renderInto(holder.binding, data) }
    }

    override fun renderPayloads(holder: Holder<VB>, data: D, payloads: List<Payload<*, *>>) {
        logSkippedBind(data)
        payloads.forEach { it.renderInto(holder.binding, data) }
    }

    override fun keyOf(data: D): Any? = key?.invoke(data)

    override fun onItemClick(data: D): Boolean {
        val listener = onClick ?: return false
        listener(data)
        return true
    }

    /** 该绑定器声明的 payload 列表，供 Diff 计算变化 */
    internal fun payloadSpecs(): List<Payload<D, VB>> = payloads

    /** 声明了 bind 却走局部刷新时提示一次：bind 里会变的字段必须用 payload 覆盖，否则界面上不会更新 */
    private fun logSkippedBind(data: D) {
        if (bind == null || partialBindLogged) return
        partialBindLogged = true
        RecyclerDslLog.d("局部刷新跳过 bind: ${data.javaClass.name}，只渲染变化的 payload；bind 里会变的字段要用 payload 覆盖")
    }
}
