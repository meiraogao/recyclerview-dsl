package io.github.meiraogao.recyclerdsl.items

import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.RecyclerDslLog

/**
 * 数据类型与 [ItemBinder] 的注册表。
 *
 * 规则：
 * - 一个数据类型只能注册一个绑定器，重复注册直接抛异常
 * - 查找时先精确匹配，未命中时沿父类链回退，可以给基类注册兜底绑定器
 * - viewType 就是注册顺序的序号，只追加不重排，保证 adapter 里的 viewType 稳定
 */
class TypeRegistry internal constructor() {

    private val binders = LinkedHashMap<Class<*>, ItemBinder<*, *>>()
    private val registeredTypes = ArrayList<Class<*>>()
    private val viewTypeOfRegistered = HashMap<Class<*>, Int>()
    private val resolvedViewTypes = HashMap<Class<*>, Int>()

    fun register(dataClass: Class<*>, itemBinder: ItemBinder<*, *>): TypeRegistry {
        if (viewTypeOfRegistered.containsKey(dataClass)) {
            val message = "数据类型 ${dataClass.name} 已经注册过绑定器，一个数据类型只能注册一次"
            RecyclerDslLog.e(message)
            throw IllegalStateException(message)
        }
        binders[dataClass] = itemBinder
        viewTypeOfRegistered[dataClass] = registeredTypes.size
        registeredTypes.add(dataClass)
        // 新注册的类型可能成为某些子类的回退目标，之前缓存的解析结果要作废
        resolvedViewTypes.clear()
        return this
    }

    /** @return 该数据类型（含父类回退）是否已有绑定器 */
    fun isRegistered(dataClass: Class<*>): Boolean = resolveOrNull(dataClass) != null

    /** @throws IllegalStateException 数据类型及其父类都没有注册绑定器 */
    fun viewTypeOf(dataClass: Class<*>): Int = resolveOrNull(dataClass)
        ?: throw IllegalStateException(
            "数据类型 ${dataClass.name} 没有注册 item/binder，已注册: ${registeredTypeNames()}"
        )

    fun registeredTypeNames(): List<String> = registeredTypes.map { it.name }

    internal fun binderAt(viewType: Int): ItemBinder<Any, RecyclerView.ViewHolder> {
        val dataClass = registeredTypes.getOrNull(viewType)
            ?: throw IllegalStateException("viewType $viewType 越界，已注册: ${registeredTypeNames()}")
        @Suppress("UNCHECKED_CAST")
        return binders[dataClass] as? ItemBinder<Any, RecyclerView.ViewHolder>
            ?: throw IllegalStateException("viewType $viewType 对应的绑定器丢失: ${dataClass.name}")
    }

    internal fun binderFor(dataClass: Class<*>): ItemBinder<Any, RecyclerView.ViewHolder> =
        binderAt(viewTypeOf(dataClass))

    /** 该数据类型声明的 payload 列表，供 Diff 计算变化 */
    internal fun payloadSpecsOf(dataClass: Class<*>): List<Payload<*, *>> =
        (binderFor(dataClass) as? BindingBinder<*, *>)?.payloadSpecs() ?: emptyList()

    private fun resolveOrNull(dataClass: Class<*>): Int? {
        resolvedViewTypes[dataClass]?.let { return it }
        val index = viewTypeOfRegistered[dataClass] ?: fallbackViewType(dataClass) ?: return null
        resolvedViewTypes[dataClass] = index
        return index
    }

    private fun fallbackViewType(dataClass: Class<*>): Int? {
        var current: Class<*>? = dataClass.superclass
        while (current != null && current != Any::class.java) {
            viewTypeOfRegistered[current]?.let { return it }
            current = current.superclass
        }
        return null
    }
}
