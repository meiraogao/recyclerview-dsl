package io.github.meiraogao.recyclerdsl

import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
class DecorationTest {

    private lateinit var recyclerView: RecyclerView

    @Before
    fun setUp() {
        recyclerView = RecyclerView(ApplicationProvider.getApplicationContext())
    }

    private fun layoutRecyclerView() {
        val spec = android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY)
        recyclerView.measure(spec, spec)
        recyclerView.layout(0, 0, 1000, 1000)
    }

    private fun childAt(position: Int): android.view.View =
        recyclerView.findViewHolderForAdapterPosition(position)!!.itemView

    private fun submitItems(count: Int) {
        recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(fixedHeightView(parent, 20)) }
                ) { }
            }
        }.submit((1..count).map { TextData(it.toLong(), "t$it") })
    }

    @Test
    fun `线性列表间距：首尾与 item 之间`() {
        recyclerView.setup {
            layout { linear(); spacing(space = 10, first = 4, last = 6) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(fixedHeightView(parent, 20)) }
                ) { }
            }
        }.submit((1..3).map { TextData(it.toLong(), "t$it") })
        layoutRecyclerView()

        // item 高 20：第 1 个顶部留 4，item 之间留 10，最后一个底部留 6
        assertEquals(4, recyclerView.getChildAt(0).top)
        assertEquals(34, recyclerView.getChildAt(1).top)
        assertEquals(64, recyclerView.getChildAt(2).top)
        assertEquals(84, recyclerView.getChildAt(2).bottom)
    }

    @Test
    fun `网格间距：列之间留水平间距且四周不留边距`() {
        recyclerView.setup {
            layout { grid(3); gridSpacing(horizontal = 30, vertical = 12) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(fixedHeightView(parent, 20)) }
                ) { }
            }
        }.submit((1..6).map { TextData(it.toLong(), "t$it") })
        layoutRecyclerView()

        val firstRow = (0..2).map { recyclerView.getChildAt(it) }
        val secondRow = (3..5).map { recyclerView.getChildAt(it) }
        // 首列不留左边距，末列不留右边距
        assertEquals(0, firstRow[0].left)
        assertTrue(abs(firstRow[2].right - 1000) <= 1)
        // 相邻两列之间的间距合计为 horizontal（整数布局可能差 1）
        assertTrue(abs((firstRow[1].left - firstRow[0].right) - 30) <= 1)
        assertTrue(abs((firstRow[2].left - firstRow[1].right) - 30) <= 1)
        // 首行不留上间距，行与行之间留 vertical
        assertEquals(0, firstRow[0].top)
        assertTrue(abs((secondRow[0].top - firstRow[0].bottom) - 12) <= 1)
    }

    @Test
    fun `反向线性列表间距：首尾边距跟着换边`() {
        recyclerView.setup {
            layout { linear(); reverse(true); spacing(space = 10, first = 4, last = 6) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(fixedHeightView(parent, 20)) }
                ) { }
            }
        }.submit((1..3).map { TextData(it.toLong(), "t$it") })
        layoutRecyclerView()

        // 反向后 position 0 在最底部：底部留 first，item 之间留 space，最顶部留 last
        assertEquals(996, childAt(0).bottom)
        assertEquals(966, childAt(1).bottom)
        assertEquals(936, childAt(2).bottom)
        assertEquals(910, childAt(2).top - 6)
    }

    @Test
    fun `反向网格间距：首行在底部且外侧不留边距`() {
        recyclerView.setup {
            layout { grid(3); reverse(true); gridSpacing(horizontal = 30, vertical = 12) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(fixedHeightView(parent, 20)) }
                ) { }
            }
        }.submit((1..6).map { TextData(it.toLong(), "t$it") })
        layoutRecyclerView()

        // 第一行（position 0..2）贴在底部且不留外边距，第二行在它上方，行之间留 vertical
        assertEquals(1000, childAt(0).bottom)
        assertEquals(980, childAt(0).top)
        assertEquals(968, childAt(3).bottom)
        assertEquals(948, childAt(3).top)
    }
}
