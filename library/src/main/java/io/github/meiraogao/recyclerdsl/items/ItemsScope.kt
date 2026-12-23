package io.github.meiraogao.recyclerdsl.items

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.viewbinding.ViewBinding

/**
 * 列表项注册区：每个数据类型注册一个 [item] 或 [binder]。
 *
 * ```kotlin
 * items {
 *     item<TextData, ItemTextBinding>(
 *         inflate = ItemTextBinding::inflate,
 *         key = { it.id },
 *         payloads = listOf(payload(extract = { it.title }) { binding, title -> binding.title.text = title })
 *     ) { data ->
 *         // 全量绑定，可省略：声明了 payloads 时全量绑定会渲染所有 payload
 *     }
 *     binder(BannerBinder())
 * }
 * ```
 */
class ItemsScope internal constructor(private val registry: TypeRegistry) {

    /**
     * 注册一个基于 ViewBinding 的列表项，类型由调用方显式传入。
     *
     * @param dataClass 数据类型
     * @param inflate ViewBinding 的 inflate 方法引用，例如 `ItemTextBinding::inflate`
     * @param key 身份标识；不传时依次回退到 [io.github.meiraogao.recyclerdsl.BaseData.diffKey] 和内容相等
     * @param payloads 局部刷新载荷；全量绑定时全部渲染，局部绑定时只渲染变化的
     * @param onClick 类型安全的点击回调；不传时走全局 `events { onItemClick { ... } }`
     * @param bind 全量绑定逻辑；声明了 payloads、不需要额外绑定时可以省略
     */
    fun <D : Any, VB : ViewBinding> item(
        dataClass: Class<D>,
        inflate: (LayoutInflater, ViewGroup, Boolean) -> VB,
        key: ((D) -> Any?)? = null,
        payloads: List<Payload<D, VB>> = emptyList(),
        onClick: ((D) -> Unit)? = null,
        bind: ((VB, D) -> Unit)? = null
    ): ItemsScope = apply {
        registry.register(dataClass, BindingBinder(inflate, key, payloads, onClick, bind))
    }

    /** [item] 的 reified 版本：数据类型和 ViewBinding 类型由泛型推断；尾随 lambda 是全量绑定，可以省略 */
    inline fun <reified D : Any, reified VB : ViewBinding> item(
        noinline inflate: (LayoutInflater, ViewGroup, Boolean) -> VB,
        noinline key: ((D) -> Any?)? = null,
        payloads: List<Payload<D, VB>> = emptyList(),
        noinline onClick: ((D) -> Unit)? = null,
        noinline bind: (VB.(D) -> Unit)? = null
    ): ItemsScope = item(
        D::class.java,
        inflate,
        key,
        payloads,
        onClick,
        bind?.let { receiverBind -> { binding: VB, data: D -> binding.receiverBind(data) } }
    )

    /** 注册一个自定义绑定器，类型由调用方显式传入 */
    fun <D : Any> binder(dataClass: Class<D>, itemBinder: ItemBinder<D, *>): ItemsScope = apply {
        registry.register(dataClass, itemBinder)
    }

    /** [binder] 的 reified 版本：数据类型由泛型推断 */
    inline fun <reified D : Any> binder(itemBinder: ItemBinder<D, *>): ItemsScope = binder(D::class.java, itemBinder)
}
