package io.github.meiraogao.recyclerdsl.layout

import android.graphics.Rect
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 网格间距：相邻两列之间留 [horizontal]，相邻两行之间留 [vertical]，网格四周不留边距。
 *
 * - 跨度方向（垂直网格是列、水平网格是行）按 spanIndex / spanSize 把间距摊到相邻两格上，最外两格不留外边距；
 *   垂直网格在 RTL 下 spanIndex 从右往左递增，因此把跨度偏移映射到物理 left/right 时需要随 RTL 对调。
 * - 滚动方向只有第一行（水平网格是第一列）不留间距，其余行（列）都留间距；
 *   第一行在物理左/上还是在右/下由 reverseLayout 与 RTL 共同决定，保证网格外侧始终不留边距。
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

        if (verticalGrid) {
            // 垂直网格：实测 RTL 下 spanIndex=0 在最右列，因此 RTL 时把 crossStart/crossEnd 对调到 left/right
            val isRtl = ViewCompat.getLayoutDirection(parent) == ViewCompat.LAYOUT_DIRECTION_RTL
            outRect.left = if (isRtl) crossEnd else crossStart
            outRect.right = if (isRtl) crossStart else crossEnd
            // 行滚动方向只看 reverseLayout：非反向时非首行间距留在 top，反向时首行在底部、间距留在 bottom
            outRect.top = if (manager.reverseLayout) 0 else mainSpacing
            outRect.bottom = if (manager.reverseLayout) mainSpacing else 0
            return
        }

        // 水平网格：跨度方向是上下（top/bottom），不随 RTL 翻转
        outRect.top = crossStart
        outRect.bottom = crossEnd
        // 滚动主轴（列）与线性横向一致：increasesRight 时非首列间距留在 left，否则留在 right
        val isRtl = ViewCompat.getLayoutDirection(parent) == ViewCompat.LAYOUT_DIRECTION_RTL
        val increasesRight = isRtl == manager.reverseLayout
        if (increasesRight) {
            outRect.left = mainSpacing
            outRect.right = 0
        } else {
            outRect.left = 0
            outRect.right = mainSpacing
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
