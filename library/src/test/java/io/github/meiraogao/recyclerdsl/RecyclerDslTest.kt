package io.github.meiraogao.recyclerdsl

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import io.github.meiraogao.recyclerdsl.items.ItemBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class RecyclerDslTest {

    private lateinit var recyclerView: RecyclerView

    @Before
    fun setUp() {
        recyclerView = RecyclerView(ApplicationProvider.getApplicationContext())
    }

    @Suppress("UNCHECKED_CAST")
    private fun adapter(): RecyclerView.Adapter<RecyclerView.ViewHolder> =
        recyclerView.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>

    /** 真实走一遍 measure/layout，让 ViewHolder 挂到 RecyclerView 上 */
    private fun layoutRecyclerView() {
        val spec = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        recyclerView.measure(spec, spec)
        recyclerView.layout(0, 0, 1000, 1000)
    }

    private fun recordEvents(): MutableList<String> {
        val events = mutableListOf<String>()
        adapter().registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                events += "changed:$positionStart:$itemCount"
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                events += "inserted:$positionStart:$itemCount"
            }

            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                events += "removed:$positionStart:$itemCount"
            }
        })
        return events
    }

    private fun textItemDsl(log: MutableList<String>) = recyclerView.setup {
        items {
            item<TextData, TestBinding>(
                inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
            ) { data -> log += "bind:${data.title}" }
        }
    }

    @Test
    fun `submit 后能创建并绑定 ViewHolder`() {
        val log = mutableListOf<String>()
        val dsl = textItemDsl(log)
        dsl.submit(listOf(TextData(1, "a"), TextData(2, "b")))

        assertEquals(2, adapter().itemCount)
        assertEquals(listOf(TextData(1, "a"), TextData(2, "b")), dsl.currentItems)
        val holder = adapter().createViewHolder(recyclerView, adapter().getItemViewType(0))
        adapter().bindViewHolder(holder, 0)
        assertEquals(listOf("bind:a"), log)
    }

    @Test
    fun `多类型列表按数据类型分发绑定器`() {
        val log = mutableListOf<String>()
        recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { data -> log += "text:${data.title}" }
                binder(HeaderData::class.java, RecordingBinder(log))
            }
        }.submit(listOf(TextData(1, "a"), HeaderData(1, "h")))

        assertEquals(2, adapter().itemCount)
        assertNotEquals(adapter().getItemViewType(0), adapter().getItemViewType(1))
        adapter().bindViewHolder(adapter().createViewHolder(recyclerView, adapter().getItemViewType(0)), 0)
        adapter().bindViewHolder(adapter().createViewHolder(recyclerView, adapter().getItemViewType(1)), 1)
        assertEquals(listOf("text:a", "bind:h"), log)
    }

    @Test
    fun `提交未注册的数据类型时报错`() {
        val dsl = textItemDsl(mutableListOf())
        val error = assertThrows(IllegalStateException::class.java) {
            dsl.submit(listOf(TextData(1, "a"), HeaderData(1, "h")))
        }
        assertTrue(error.message!!.contains(HeaderData::class.java.name))
        assertTrue(error.message!!.contains(TextData::class.java.name))
    }

    @Test
    fun `同一数据类型重复注册时报错`() {
        val error = assertThrows(IllegalStateException::class.java) {
            recyclerView.setup {
                items {
                    item<TextData, TestBinding>(
                        inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                    ) { }
                    item<TextData, TestBinding>(
                        inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                    ) { }
                }
            }
        }
        assertTrue(error.message!!.contains("只能注册一次"))
    }

    @Test
    fun `submit 在非主线程调用时报错`() {
        val dsl = textItemDsl(mutableListOf())
        val error = AtomicReference<Throwable>()
        Thread {
            error.set(runCatching { dsl.submit(listOf(TextData(1, "a"))) }.exceptionOrNull())
        }.apply { start(); join() }
        assertTrue(error.get() is IllegalStateException)
        assertTrue(error.get()!!.message!!.contains("主线程"))
    }

    @Test
    fun `类型安全的点击回调优先于全局回调`() {
        val log = mutableListOf<String>()
        recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    onClick = { data -> log += "typed:${data.title}" }
                ) { }
            }
            events { onItemClick { _, position -> log += "global:$position" } }
        }.submit(listOf(TextData(1, "a"), TextData(2, "b")))

        layoutRecyclerView()
        recyclerView.findViewHolderForAdapterPosition(1)!!.itemView.performClick()
        assertEquals(listOf("typed:b"), log)
    }

    @Test
    fun `没有类型回调时走全局回调并带上正确位置`() {
        val log = mutableListOf<String>()
        textItemDsl(mutableListOf()).apply {
            events { onItemClick { item, position -> log += "global:$position:${(item as TextData).title}" } }
        }.submit(listOf(TextData(1, "a"), TextData(2, "b")))

        layoutRecyclerView()
        recyclerView.findViewHolderForAdapterPosition(1)!!.itemView.performClick()
        assertEquals(listOf("global:1:b"), log)
    }

    @Test
    fun `自定义绑定器未消费点击时走全局回调`() {
        val log = mutableListOf<String>()
        recyclerView.setup {
            items { binder(HeaderData::class.java, RecordingBinder(log, consumeClick = false)) }
            events { onItemClick { _, position -> log += "global:$position" } }
        }.submit(listOf(HeaderData(1, "h")))

        layoutRecyclerView()
        // 布局时已经做过一次全量绑定，这里只关心点击的回调顺序
        log.clear()
        recyclerView.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        assertEquals(listOf("click:h", "global:0"), log)
    }

    @Test
    fun `自定义变化标记交给自定义绑定器`() {
        val log = mutableListOf<String>()
        val dsl = recyclerView.setup {
            items { binder(HeaderData::class.java, RecordingBinder(log, key = { it.id })) }
            diff { changes { old, new -> if (old != new) setOf("title") else emptySet() } }
        }
        dsl.submit(listOf(HeaderData(1, "a")))
        layoutRecyclerView()
        log.clear()

        dsl.submit(listOf(HeaderData(1, "b")))
        layoutRecyclerView()
        assertEquals(listOf("partial:b:title"), log)
    }

    @Test
    fun `key 相同时走局部刷新而不是删除加插入`() {
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        val events = recordEvents()

        dsl.submit(listOf(TextData(1, "b")))
        assertEquals(listOf("changed:0:1"), events)
    }

    @Test
    fun `diffKey 相同时走局部刷新`() {
        val dsl = recyclerView.setup {
            items {
                item<KeyedData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(KeyedData("k", "a")))
        val events = recordEvents()

        dsl.submit(listOf(KeyedData("k", "b")))
        assertEquals(listOf("changed:0:1"), events)
    }

    @Test
    fun `没有身份标识时内容变化走删除加插入`() {
        val dsl = recyclerView.setup {
            items {
                item<HeaderData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(HeaderData(1, "a")))
        val events = recordEvents()

        dsl.submit(listOf(HeaderData(1, "b")))
        assertEquals(listOf("removed:0:1", "inserted:0:1"), events)
    }

    @Test
    fun `自定义 sameItem 优先于 key`() {
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
            diff { sameItem { _, _ -> false } }
        }
        dsl.submit(listOf(TextData(1, "a")))
        val events = recordEvents()

        dsl.submit(listOf(TextData(1, "b")))
        assertEquals(listOf("removed:0:1", "inserted:0:1"), events)
    }

    @Test
    fun `类型不同时不会判为同一个 item`() {
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
                item<HeaderData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        val events = recordEvents()

        dsl.submit(listOf(HeaderData(1, "a")))
        assertEquals(listOf("removed:0:1", "inserted:0:1"), events)
    }

    @Test
    fun `submit 时回调 onDataChange`() {
        val sizes = mutableListOf<Int>()
        textItemDsl(mutableListOf()).apply {
            events { onDataChange { sizes += it.size } }
        }.submit(listOf(TextData(1, "a")))
        assertEquals(listOf(1), sizes)
    }

    @Test
    fun `observe 订阅后自动提交数据并回调 onDataChange`() {
        val flow = MutableStateFlow<List<Any>>(emptyList())
        val sizes = mutableListOf<Int>()
        val manual = ManualDispatcher()
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
            events { onDataChange { sizes += it.size } }
        }
        dsl.diffDispatcher = manual
        dsl.observe(flow, CoroutineScope(Dispatchers.Unconfined))
        manual.runAll()

        flow.value = listOf(TextData(1, "a"), TextData(2, "b"))
        manual.runAll()

        assertEquals(listOf(0, 2), sizes)
        assertEquals(2, adapter().itemCount)
    }

    @Test
    fun `submitAsync 算完 Diff 才落地`() {
        val manual = ManualDispatcher()
        val sizes = mutableListOf<Int>()
        val dsl = textItemDsl(mutableListOf())
        dsl.diffDispatcher = manual
        dsl.events { onDataChange { sizes += it.size } }
        var finished = false
        CoroutineScope(Dispatchers.Unconfined).launch {
            dsl.submitAsync(listOf(TextData(1, "a"), TextData(2, "b")))
            finished = true
        }

        // Diff 还在排队：数据和 adapter 都不动
        assertTrue(manual.hasPending)
        assertFalse(finished)
        assertTrue(dsl.currentItems.isEmpty())
        assertEquals(0, adapter().itemCount)
        assertTrue(sizes.isEmpty())

        manual.runAll()

        assertTrue(finished)
        assertEquals(2, dsl.currentItems.size)
        assertEquals(2, adapter().itemCount)
        assertEquals(listOf(2), sizes)
    }

    @Test
    fun `submitAsync 计算期间有更新的提交落地时丢弃过期结果`() {
        val manual = ManualDispatcher()
        val sizes = mutableListOf<Int>()
        val dsl = textItemDsl(mutableListOf())
        dsl.diffDispatcher = manual
        dsl.events { onDataChange { sizes += it.size } }
        CoroutineScope(Dispatchers.Unconfined).launch {
            dsl.submitAsync(listOf(TextData(1, "a")))
        }
        assertTrue(manual.hasPending)

        // 计算期间主线程又同步提交了一份更新的数据
        dsl.submit(listOf(TextData(1, "a"), TextData(2, "b")))
        manual.runAll()

        assertEquals(listOf(TextData(1, "a"), TextData(2, "b")), dsl.currentItems)
        assertEquals(listOf(2), sizes)
    }

    @Test
    fun `submitAsync 布局期间提交会等这一帧结束后再落地`() {
        val manual = ManualDispatcher()
        lateinit var dsl: RecyclerDsl
        var submitted = false
        val submittingBinder = object : ItemBinder<TextData, RecyclerView.ViewHolder> {
            override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): RecyclerView.ViewHolder =
                object : RecyclerView.ViewHolder(View(parent.context)) {}

            override fun onBind(holder: RecyclerView.ViewHolder, data: TextData, position: Int) {
                if (submitted) return
                submitted = true
                CoroutineScope(Dispatchers.Unconfined).launch {
                    dsl.submitAsync(listOf(TextData(1, "a"), TextData(2, "b")))
                }
            }
        }
        dsl = recyclerView.setup { items { binder(submittingBinder) } }
        dsl.diffDispatcher = manual
        dsl.submit(listOf(TextData(1, "a")))

        layoutRecyclerView()
        // 布局期间不能派发更新：快照要等这一帧结束才开始拍
        assertEquals(1, dsl.currentItems.size)
        assertFalse(manual.hasPending)

        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manual.hasPending)

        manual.runAll()
        assertEquals(2, dsl.currentItems.size)
        assertEquals(2, adapter().itemCount)
    }

    @Test
    fun `submitAsync 在 release 后不落地`() {
        val manual = ManualDispatcher()
        val dsl = textItemDsl(mutableListOf())
        dsl.diffDispatcher = manual
        CoroutineScope(Dispatchers.Unconfined).launch {
            dsl.submitAsync(listOf(TextData(1, "a")))
        }
        assertTrue(manual.hasPending)

        dsl.release()
        manual.runAll()

        assertTrue(dsl.currentItems.isEmpty())
        assertNull(recyclerView.adapter)
    }

    @Test
    fun `submitAsync 提交未注册的数据类型时报错`() {
        val manual = ManualDispatcher()
        val dsl = textItemDsl(mutableListOf())
        dsl.diffDispatcher = manual
        val error = AtomicReference<Throwable>()
        CoroutineScope(Dispatchers.Unconfined).launch {
            runCatching { dsl.submitAsync(listOf(HeaderData(1, "h"))) }.onFailure { error.set(it) }
        }

        assertTrue(error.get() is IllegalStateException)
        assertTrue(error.get()!!.message!!.contains(HeaderData::class.java.name))
        assertFalse(manual.hasPending)
        assertTrue(dsl.currentItems.isEmpty())
    }

    @Test
    fun `submitAsync 的 Diff 不在主线程计算`() {
        val loopers = CopyOnWriteArrayList<Looper?>()
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
            diff { sameItem { _, _ -> loopers += Looper.myLooper(); false } }
        }
        dsl.submit(listOf(TextData(1, "a")))
        loopers.clear()

        val done = AtomicBoolean(false)
        val error = AtomicReference<Throwable>()
        Thread {
            runCatching { runBlocking { dsl.submitAsync(listOf(TextData(1, "b"))) } }
                .onFailure { error.set(it) }
            done.set(true)
        }.apply { start() }

        // 后台线程算完要回主线程落地，这里不停驱动主线程队列直到结束
        var waited = 0
        while (!done.get() && waited < 400) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
            waited++
        }

        assertNull(error.get())
        assertTrue(done.get())
        assertTrue(loopers.isNotEmpty())
        assertNotEquals(Looper.getMainLooper(), loopers.first())
        assertEquals(1, dsl.currentItems.size)
    }

    @Test
    fun `observe 高频发射合并排队中间值且保留正在计算的结果`() {
        val flow = MutableStateFlow<List<Any>>(emptyList())
        val sizes = mutableListOf<Int>()
        val manual = ManualDispatcher()
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
            events { onDataChange { sizes += it.size } }
        }
        dsl.diffDispatcher = manual
        dsl.observe(flow, CoroutineScope(Dispatchers.Unconfined))
        manual.runAll()
        assertEquals(listOf(0), sizes)

        // conflate 标准语义：size=2 已进入 onEach 开始计算，本次照常落地；
        // 它计算期间发射的 size=3 和 size=4 在队列里合并成 size=4，随后只再落地 size=4
        flow.value = listOf(TextData(1, "a"), TextData(2, "b"))
        flow.value = listOf(TextData(1, "a"), TextData(2, "b"), TextData(3, "c"))
        flow.value = listOf(TextData(1, "a"), TextData(2, "b"), TextData(3, "c"), TextData(4, "d"))
        manual.runAll()

        assertEquals(listOf(0, 2, 4), sizes)
        assertEquals(4, adapter().itemCount)
    }

    @Test
    fun `没有配置布局时兜底线性布局`() {
        textItemDsl(mutableListOf()).submit(listOf(TextData(1, "a")))
        assertTrue(recyclerView.layoutManager is androidx.recyclerview.widget.LinearLayoutManager)
    }

    @Test
    fun `布局期间提交会延后到这一帧结束后落地`() {
        lateinit var dsl: RecyclerDsl
        var submitted = false
        val submittingBinder = object : ItemBinder<TextData, RecyclerView.ViewHolder> {
            override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): RecyclerView.ViewHolder =
                object : RecyclerView.ViewHolder(View(parent.context)) {}

            override fun onBind(holder: RecyclerView.ViewHolder, data: TextData, position: Int) {
                if (submitted) return
                submitted = true
                // 布局期间不能派发更新：这次提交应该延后落地，而不是抛异常
                dsl.submit(listOf(TextData(1, "a"), TextData(2, "b")))
            }
        }
        dsl = recyclerView.setup { items { binder(submittingBinder) } }
        dsl.submit(listOf(TextData(1, "a")))

        layoutRecyclerView()
        assertEquals(1, dsl.currentItems.size)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, dsl.currentItems.size)
        assertEquals(2, adapter().itemCount)
    }

    @Test
    fun `重复 setup 会释放旧实例`() {
        val flow = MutableStateFlow<List<Any>>(emptyList())
        val old = recyclerView.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
            observe(flow, CoroutineScope(Dispatchers.Unconfined))
        }
        old.submit(listOf(TextData(1, "a")))

        val new = recyclerView.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }

        // 旧实例的装饰器、adapter、订阅都被清掉，新实例只加自己的
        assertEquals(1, recyclerView.itemDecorationCount)
        assertNull(recyclerView.adapter)
        flow.value = listOf(TextData(2, "b"))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(new.currentItems.isEmpty())
        assertEquals(listOf(TextData(1, "a")), old.currentItems)
        assertThrows(IllegalStateException::class.java) { old.submit(emptyList()) }
    }

    @Test
    fun `release 后不能再提交数据`() {
        val dsl = recyclerView.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "a")))

        dsl.release()
        assertEquals(0, recyclerView.itemDecorationCount)
        assertNull(recyclerView.adapter)
        val error = assertThrows(IllegalStateException::class.java) { dsl.submit(listOf(TextData(1, "a"))) }
        assertTrue(error.message!!.contains("release"))
        // 重复释放无副作用
        dsl.release()
    }
}
