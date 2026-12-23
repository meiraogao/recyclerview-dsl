package io.github.meiraogao.recyclerdsl

/**
 * 可选的数据基类：继承它可以用 [diffKey] 提供稳定的身份标识。
 *
 * 库不强制继承，任何类型都可以作为列表数据；不继承时用 `item(key = { ... })` 或
 * 绑定器的 `keyOf` 提供身份标识，两者都没有时 Diff 退化为按内容比较。
 */
open class BaseData {
    /** Diff 身份标识；返回 null 表示没有稳定标识 */
    open val diffKey: Any? get() = null
}
