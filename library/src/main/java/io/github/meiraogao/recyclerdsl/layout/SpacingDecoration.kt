package io.github.meiraogao.recyclerdsl.layout

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 线性列表间距：item 之间留 [space]，第一个 item 顶部留 [first]，最后一个 item 底部留 [last]。
 * 横向列表自动改为左右方向；反向布局时起始侧在末尾，[first] / [last] 跟着换边，外侧边距不会落到列表内部。
 */
internal class SpacingDecoration(
    private val space: Int,
    private val first: Int,
    private val last: Int
) : RecyclerView.ItemDecoration() {

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return
        val lastIndex = (parent.adapter?.itemCount ?: 0) - 1
        val manager = parent.layoutManager as? LinearLayoutManager
        val vertical = manager?.orientation != RecyclerView.HORIZONTAL
        // 起始侧留 first，结束侧留 last，item 之间留 space
        val start = if (position == 0) first else 0
        val end = if (position == lastIndex) last else space
        val reverse = manager?.reverseLayout == true
        val startSide = if (reverse) end else start
        val endSide = if (reverse) start else end
        if (vertical) {
            outRect.top = startSide
            outRect.bottom = endSide
        } else {
            outRect.left = startSide
            outRect.right = endSide
        }
    }
}
