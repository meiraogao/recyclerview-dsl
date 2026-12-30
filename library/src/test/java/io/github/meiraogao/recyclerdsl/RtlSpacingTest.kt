package io.github.meiraogao.recyclerdsl

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
class RtlSpacingTest {

    /**
     * Robolectric（含 NATIVE 图形模式）里 View.setLayoutDirection 写入 raw 值后不更新 resolved 方向缓存，
     * 导致 ViewCompat.getLayoutDirection 恒为 LTR（假 RTL）。
     * LinearLayoutManager 的 getLayoutDirection() 本身就是读 ViewCompat.getLayoutDirection(mRecyclerView)，
     * 因此覆写非 final 的 getLayoutDirection() 可让布局管理器与装饰器同时看到一致的 RTL/LTR，走真实几何排布。
     */
    private class DirectionRecyclerView(context: Context, private val direction: Int) : RecyclerView(context) {
        override fun getLayoutDirection(): Int = direction
    }

    private fun newRecyclerView(rtl: Boolean): DirectionRecyclerView =
        DirectionRecyclerView(
            ApplicationProvider.getApplicationContext(),
            if (rtl) ViewCompat.LAYOUT_DIRECTION_RTL else ViewCompat.LAYOUT_DIRECTION_LTR
        ).apply { itemAnimator = null }

    private fun RecyclerView.layout1000() {
        val spec = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        measure(spec, spec)
        layout(0, 0, 1000, 1000)
    }

    private fun RecyclerView.childAt(position: Int): View =
        findViewHolderForAdapterPosition(position)!!.itemView

    private fun RecyclerView.offsetsOf(position: Int): Rect {
        val view = childAt(position)
        val rect = Rect()
        getItemDecorationAt(0).getItemOffsets(rect, view, this, RecyclerView.State())
        return rect
    }

    private fun assertDirection(rv: RecyclerView, expectedRtl: Boolean) {
        val expected = if (expectedRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        assertEquals(expected, ViewCompat.getLayoutDirection(rv))
        assertEquals("LayoutManager 必须同步方向，避免假 RTL", expected, rv.layoutManager!!.layoutDirection)
    }

    @Test
    fun `横向线性 spacing 在 LTR RTL 与正反向组合下首尾跟随 adapter position`() {
        for (isRtl in listOf(false, true)) {
            for (reverse in listOf(false, true)) {
                val rv = newRecyclerView(isRtl)
                rv.setup {
                    layout {
                        linear(vertical = false)
                        reverse(reverse)
                        spacing(space = 20, first = 30, last = 50)
                    }
                    items {
                        item<TextData, TestBinding>(
                            inflate = { _, parent, _ ->
                                TestBinding(View(parent.context).apply {
                                    layoutParams = ViewGroup.LayoutParams(100, 60)
                                })
                            }
                        ) { }
                    }
                }.submit((0 until 4).map { TextData(it.toLong(), "t$it") })
                rv.layout1000()
                assertDirection(rv, isRtl)

                val increasesRight = isRtl == reverse
                val pos0 = rv.childAt(0)
                val pos1 = rv.childAt(1)
                val pos2 = rv.childAt(2)
                val pos3 = rv.childAt(3)

                // pos0 入口侧留 first=30；pos0 与 pos1、pos1 与 pos2 之间只留一份 space=20（不叠加双边距）
                if (increasesRight) {
                    assertTrue("pos0 应在 pos1 左侧 ($isRtl, $reverse)", pos0.left < pos1.left)
                    assertEquals(30, pos0.left)
                    assertEquals(20, pos1.left - pos0.right)
                    assertEquals(20, pos2.left - pos1.right)
                    assertEquals(30, rv.offsetsOf(0).left)
                    assertEquals(20, rv.offsetsOf(0).right)
                    assertEquals(0, rv.offsetsOf(1).left)
                    assertEquals(20, rv.offsetsOf(1).right)
                    // 最右侧 pos3 是最后一个 adapter item，外侧（右）留 last=50
                    assertEquals(50, rv.offsetsOf(3).right)
                    assertEquals(0, rv.offsetsOf(3).left)
                    assertTrue(pos3.right > pos2.right)
                } else {
                    assertTrue("pos0 应在 pos1 右侧 ($isRtl, $reverse)", pos0.left > pos1.left)
                    assertEquals(30, rv.width - pos0.right)
                    assertEquals(20, pos0.left - pos1.right)
                    assertEquals(20, pos1.left - pos2.right)
                    assertEquals(30, rv.offsetsOf(0).right)
                    assertEquals(20, rv.offsetsOf(0).left)
                    assertEquals(0, rv.offsetsOf(1).right)
                    assertEquals(20, rv.offsetsOf(1).left)
                    // 最左侧 pos3 是最后一个 adapter item，外侧（左）留 last=50
                    assertEquals(50, rv.offsetsOf(3).left)
                    assertEquals(0, rv.offsetsOf(3).right)
                    assertTrue(pos3.left < pos2.left)
                }
            }
        }
    }

    @Test
    fun `垂直网格 gridSpacing 在 RTL 与正反向组合下四周无外边距且行列间距准确`() {
        for (isRtl in listOf(false, true)) {
            for (reverse in listOf(false, true)) {
                val rv = newRecyclerView(isRtl)
                rv.setup {
                    layout {
                        grid(3)
                        reverse(reverse)
                        gridSpacing(horizontal = 30, vertical = 12)
                    }
                    items {
                        item<TextData, TestBinding>(
                            inflate = { _, parent, _ -> TestBinding(fixedHeightView(parent, 40)) }
                        ) { }
                    }
                }.submit((0 until 6).map { TextData(it.toLong(), "t$it") })
                rv.layout1000()
                assertDirection(rv, isRtl)

                // 按物理 left 排序断言几何不变量：不依赖 spanIndex 在 RTL/反向下是从左还是右开始数
                val rowA = (0..2).map { rv.childAt(it) }.sortedBy { it.left }
                val rowB = (3..5).map { rv.childAt(it) }.sortedBy { it.left }

                assertEquals("左外侧不留边距 ($isRtl, $reverse)", 0, rowA[0].left)
                assertTrue("右外侧不留边距 ($isRtl, $reverse): 实际=${rv.width - rowA[2].right}", abs(rv.width - rowA[2].right) <= 1)
                assertTrue(abs((rowA[1].left - rowA[0].right) - 30) <= 1)
                assertTrue(abs((rowA[2].left - rowA[1].right) - 30) <= 1)
                assertTrue(abs((rowB[1].left - rowB[0].right) - 30) <= 1)
                assertTrue(abs((rowB[2].left - rowB[1].right) - 30) <= 1)

                // 垂直主轴：非反向首 adapter 行贴顶（top=0），反向首 adapter 行贴底（bottom=1000），行间垂直间距 12
                val pos0View = rv.childAt(0)
                val pos3View = rv.childAt(3)
                if (!reverse) {
                    assertEquals("非反向首行贴上且无上外边距", 0, pos0View.top)
                    assertTrue(abs((pos3View.top - pos0View.bottom) - 12) <= 1)
                    assertEquals(0, rv.offsetsOf(0).top)
                    assertEquals(0, rv.offsetsOf(3).bottom)
                } else {
                    assertEquals("反向首行贴底且无下外边距", 1000, pos0View.bottom)
                    assertTrue(abs((pos0View.top - pos3View.bottom) - 12) <= 1)
                    assertEquals(0, rv.offsetsOf(0).bottom)
                    assertEquals(0, rv.offsetsOf(3).top)
                }
            }
        }
    }

    @Test
    fun `水平网格 gridSpacing 在 RTL 与正反向组合下列间距行间距与外侧边距准确`() {
        for (isRtl in listOf(false, true)) {
            for (reverse in listOf(false, true)) {
                val rv = newRecyclerView(isRtl)
                rv.setup {
                    layout {
                        manager(GridLayoutManager(rv.context, 3, RecyclerView.HORIZONTAL, false))
                        reverse(reverse)
                        gridSpacing(horizontal = 30, vertical = 12)
                    }
                    items {
                        item<TextData, TestBinding>(
                            inflate = { _, parent, _ ->
                                TestBinding(View(parent.context).apply {
                                    // 主轴（宽）固定 200 让多列同时上屏；交叉轴（高）MATCH_PARENT 填满各跨度轨道
                                    layoutParams = RecyclerView.LayoutParams(200, ViewGroup.LayoutParams.MATCH_PARENT)
                                })
                            }
                        ) { }
                    }
                }.submit((0 until 9).map { TextData(it.toLong(), "t$it") })
                rv.layout1000()
                assertDirection(rv, isRtl)
                assertEquals(9, rv.childCount)

                // 按物理 left 把可见子项聚成物理列（同列子项 left 完全一致），断言相邻列间距为 30
                val columns = (0 until rv.childCount)
                    .map { rv.getChildAt(it) }
                    .groupBy { it.left }
                    .entries.sortedBy { it.key }
                assertTrue("至少两列同时可见，实测=${columns.size}", columns.size >= 2)
                for (i in 0 until columns.lastIndex) {
                    val currentLeft = columns[i].value.minOf { it.left }
                    val currentRight = columns[i].value.maxOf { it.right }
                    val nextLeft = columns[i + 1].value.minOf { it.left }
                    assertTrue(
                        "相邻物理列间距应为 30 ($isRtl, $reverse): colLeft=$currentLeft nextLeft=$nextLeft",
                        abs((nextLeft - currentRight) - 30) <= 1
                    )
                }

                // 跨度方向（上下）：首行 span 贴顶 0，末行 span 贴底 1000，相邻行间距 12
                val col0Items = (0..2).map { rv.childAt(it) }.sortedBy { it.top }
                assertEquals("首 span 贴顶无上外边距 ($isRtl, $reverse)", 0, col0Items[0].top)
                assertEquals("末 span 贴底无下外边距 ($isRtl, $reverse)", 1000, col0Items[2].bottom)
                assertTrue(abs((col0Items[1].top - col0Items[0].bottom) - 12) <= 1)
                assertTrue(abs((col0Items[2].top - col0Items[1].bottom) - 12) <= 1)

                // 滚动方向首 adapter 列外侧入口不留间距，后续列入口留 30（左挂 left、右挂 right）
                val firstCol = rv.offsetsOf(0)
                assertEquals("首 adapter 列左右装饰总和应为 0", 0, firstCol.left + firstCol.right)
                val secondCol = rv.offsetsOf(3)
                val entryOffset = if (isRtl == reverse) secondCol.left else secondCol.right
                val exitOffset = if (isRtl == reverse) secondCol.right else secondCol.left
                assertEquals(30, entryOffset)
                assertEquals(0, exitOffset)
            }
        }
    }
}
