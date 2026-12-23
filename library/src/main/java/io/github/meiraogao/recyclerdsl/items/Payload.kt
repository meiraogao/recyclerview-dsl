package io.github.meiraogao.recyclerdsl.items

import androidx.viewbinding.ViewBinding

/**
 * 局部刷新载荷：把「数据里会变化的一小部分」建模成一个可比较的值。
 *
 * ```kotlin
 * payload(extract = { data: TextData -> data.title }) { binding, title ->
 *     binding.title.text = title
 * }
 * ```
 *
 * Diff 时比较新旧数据各自提取出的值，只有不相等的载荷才会进入局部刷新，
 * 因此提取结果必须正确实现 equals（data class 天然满足）。提取结果可以为 null。
 */
class Payload<D : Any, VB : ViewBinding> internal constructor(
    private val extractor: (D) -> Any?,
    private val renderer: (VB, Any?) -> Unit
) {

    /** 内部：按擦除后的类型取值，供 Diff 比较 */
    internal fun valueOf(data: Any): Any? {
        @Suppress("UNCHECKED_CAST")
        return extractor(data as D)
    }

    /** 内部：按擦除后的类型渲染，供局部刷新使用 */
    internal fun renderInto(binding: ViewBinding, data: Any) {
        @Suppress("UNCHECKED_CAST")
        renderer(binding as VB, valueOf(data))
    }

    companion object {
        fun <D : Any, VB : ViewBinding, P> of(
            extract: (D) -> P,
            render: (VB, P) -> Unit
        ): Payload<D, VB> = Payload(
            extractor = { data -> extract(data) },
            renderer = { binding, value ->
                @Suppress("UNCHECKED_CAST")
                render(binding, value as P)
            }
        )
    }
}

/** 声明一个局部刷新载荷，参数含义与 [Payload.of] 一致 */
fun <D : Any, VB : ViewBinding, P> payload(
    extract: (D) -> P,
    render: (VB, P) -> Unit
): Payload<D, VB> = Payload.of(extract, render)
