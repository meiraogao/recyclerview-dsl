package io.github.meiraogao.recyclerdsl.layout

import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import io.github.meiraogao.recyclerdsl.RecyclerDslLog

/**
 * 布局与装饰配置区。
 *
 * ```kotlin
 * layout {
 *     linear()                    // 垂直线性布局，横向传 false
 *     grid(3) { position -> 1 }   // 3 列，返回每个 item 占的列数
 *     staggered(2)                // 瀑布流 2 列
 *     reverse(true)               // 反向布局
 *     spacing(8.dp)               // 线性列表间距
 *     gridSpacing(8.dp)           // 网格间距
 *     noAnimator()                // 关闭动画
 * }
 * ```
 */
class LayoutScope internal constructor(
    private val recyclerView: RecyclerView,
    private val addedDecorations: MutableList<RecyclerView.ItemDecoration>
) {

    fun linear(vertical: Boolean = true) {
        recyclerView.layoutManager = LinearLayoutManager(recyclerView.context, orientation(vertical), false)
    }

    fun grid(spanCount: Int, spanSize: (position: Int) -> Int = { 1 }) {
        recyclerView.layoutManager = GridLayoutManager(recyclerView.context, spanCount).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int = spanSize(position)
            }
        }
    }

    fun staggered(spanCount: Int, vertical: Boolean = true) {
        recyclerView.layoutManager = StaggeredGridLayoutManager(spanCount, orientation(vertical)).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
        }
    }

    /** 直接指定布局管理器 */
    fun manager(layoutManager: RecyclerView.LayoutManager) {
        recyclerView.layoutManager = layoutManager
    }

    /** 反向布局，对线性、网格、瀑布流都生效 */
    fun reverse(enable: Boolean) {
        when (val current = recyclerView.layoutManager) {
            // GridLayoutManager 也是 LinearLayoutManager
            is LinearLayoutManager -> current.reverseLayout = enable
            is StaggeredGridLayoutManager -> current.reverseLayout = enable
            else -> RecyclerDslLog.e("reverse() 需要先调用 linear / grid / staggered / manager 设置布局")
        }
    }

    fun animator(animator: RecyclerView.ItemAnimator?) {
        recyclerView.itemAnimator = animator
    }

    fun noAnimator() {
        recyclerView.itemAnimator = null
    }

    fun decoration(decoration: RecyclerView.ItemDecoration) {
        recyclerView.addItemDecoration(decoration)
        // 记下本实例加过的装饰器：release() 时原样移除，重复 setup 不会把间距叠加
        addedDecorations += decoration
    }

    /** 线性列表间距：item 之间留 [space]，首尾额外留 [first] / [last]；适配反向布局与横向 RTL */
    fun spacing(space: Int, first: Int = space, last: Int = space) {
        decoration(SpacingDecoration(space, first, last))
    }

    /** 网格间距：列之间留 [horizontal]，行之间留 [vertical]，网格四周不留边距；适配反向布局与 RTL */
    fun gridSpacing(horizontal: Int, vertical: Int = horizontal) {
        decoration(GridSpacingDecoration(horizontal, vertical))
    }

    private fun orientation(vertical: Boolean): Int =
        if (vertical) RecyclerView.VERTICAL else RecyclerView.HORIZONTAL
}
