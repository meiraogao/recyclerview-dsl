package io.github.meiraogao.recyclerdsl.layout

import android.graphics.Rect
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 线性列表间距：item 之间留 [space]，第一个 item 的逻辑入口侧（纵向为顶部）留 [first]，最后一个 item 的逻辑出口侧留 [last]。
 * 横向列表自动改为左右方向并适配 RTL：无论正反向还是左右布局方向，[first] 始终落在第一个 adapter item 的逻辑起始侧，
 * [last] 落在最后一个 item 的结束侧，item 之间始终留 [space]。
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
        // 沿 adapter position 递增方向看：首 item 的入口边留 first，出口边留 space（末 item 的出口边改为 last）
        val adapterStart = if (position == 0) first else 0
        val adapterEnd = if (position == lastIndex) last else space
        val reverse = manager?.reverseLayout == true
        if (vertical) {
            // 纵向主轴为 top->bottom，不受 RTL 影响，仅 reverseLayout 翻转 position 递增方向
            outRect.top = if (reverse) adapterEnd else adapterStart
            outRect.bottom = if (reverse) adapterStart else adapterEnd
            return
        }

        val isRtl = ViewCompat.getLayoutDirection(parent) == ViewCompat.LAYOUT_DIRECTION_RTL
        // 横向：LTR 非反向与 RTL 反向时 position 递增方向都向右；LTR 反向与 RTL 非反向时向左
        val increasesRight = isRtl == reverse
        if (increasesRight) {
            outRect.left = adapterStart
            outRect.right = adapterEnd
        } else {
            outRect.right = adapterStart
            outRect.left = adapterEnd
        }
    }
}
