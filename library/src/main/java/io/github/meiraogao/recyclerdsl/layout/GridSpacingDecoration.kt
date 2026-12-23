package io.github.meiraogao.recyclerdsl.layout

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 网格间距：相邻两列之间留 [horizontal]，相邻两行之间留 [vertical]，网格四周不留边距。
 *
 * 间距按两个轴分配，与布局方向无关：
 * - 跨度方向（垂直网格是左右，水平网格是上下）按 spanIndex / spanSize 把间距摊到相邻两格上，首末格不留外边距
 * - 滚动方向只有第一行（水平网格是第一列）不留间距，其余行（列）都留间距；
 *   反向布局时第一行在末尾，间距换到另一侧，保证网格外侧始终不留边距
 */
internal class GridSpacingDecoration(
    private val horizontal: Int,
    private val vertical: Int
) : RecyclerView.ItemDecoration() {

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val manager = parent.layoutManager as? GridLayoutManager ?: return
        val params = view.layoutParams as? GridLayoutManager.LayoutParams ?: return
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return

        val spanCount = manager.spanCount
        val verticalGrid = manager.orientation == RecyclerView.VERTICAL
        val cross = if (verticalGrid) horizontal else vertical
        val main = if (verticalGrid) vertical else horizontal

        // 跨度方向：间距摊到相邻两格上，首末格不留外边距
        val crossStart = cross * params.spanIndex / spanCount
        val crossEnd = cross - cross * (params.spanIndex + params.spanSize) / spanCount
        // 滚动方向：第一行不留间距，其余行留间距；反向布局时第一行在末尾，间距换到另一侧
        val mainSpacing = if (position < firstLineEnd(manager, parent.adapter?.itemCount ?: 0)) 0 else main
        val mainStart = if (manager.reverseLayout) 0 else mainSpacing
        val mainEnd = if (manager.reverseLayout) mainSpacing else 0

        if (verticalGrid) {
            outRect.left = crossStart
            outRect.right = crossEnd
            outRect.top = mainStart
            outRect.bottom = mainEnd
        } else {
            outRect.top = crossStart
            outRect.bottom = crossEnd
            outRect.left = mainStart
            outRect.right = mainEnd
        }
    }

    /**
     * 第一行结束的 position：从 0 开始累加 spanSize，直到占满一行。
     * 遍历的只是首行的几个 item，开销可以忽略；itemCount 兜底，防止 spanSize 返回 0 时死循环。
     */
    private fun firstLineEnd(manager: GridLayoutManager, itemCount: Int): Int {
        var used = 0
        var index = 0
        while (used < manager.spanCount && index < itemCount) {
            used += manager.spanSizeLookup.getSpanSize(index)
            index++
        }
        return index
    }
}
