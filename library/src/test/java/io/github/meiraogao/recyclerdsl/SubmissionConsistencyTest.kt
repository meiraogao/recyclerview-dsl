package io.github.meiraogao.recyclerdsl

import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import io.github.meiraogao.recyclerdsl.items.ItemBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class SubmissionConsistencyTest {

    private lateinit var recyclerView: RecyclerView

    @Before
    fun setUp() {
        recyclerView = RecyclerView(ApplicationProvider.getApplicationContext())
    }

    private fun textBinder(): ItemBinder<TextData, RecyclerView.ViewHolder> =
        object : ItemBinder<TextData, RecyclerView.ViewHolder> {
            override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): RecyclerView.ViewHolder {
                val tv = TextView(parent.context)
                return object : RecyclerView.ViewHolder(tv) {}
            }

            override fun onBind(holder: RecyclerView.ViewHolder, data: TextData, position: Int) {
                (holder.itemView as TextView).text = data.title
            }

            override fun keyOf(data: TextData): Any? = data.id
        }

    private fun adapter(): RecyclerView.Adapter<RecyclerView.ViewHolder> = recyclerView.adapter!!

    private fun layoutRecyclerView() {
        val spec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        recyclerView.measure(spec, spec)
        recyclerView.layout(0, 0, 1080, 1920)
    }

    private fun visibleTitles(): List<String> =
        (0 until recyclerView.childCount)
            .map { recyclerView.getChildAt(it) }
            .filter { recyclerView.getChildAdapterPosition(it) != RecyclerView.NO_POSITION }
            .sortedBy { recyclerView.getChildAdapterPosition(it) }
            .map { (it as TextView).text.toString() }

    @Test
    fun `布局期间延后 submit 后修改原列表容器不影响落地快照`() {
        val input = arrayListOf<Any>(TextData(1, "at-submit"))
        var mutated = false
        lateinit var dsl: RecyclerDsl
        val reentrantBinder = object : ItemBinder<TextData, RecyclerView.ViewHolder> {
            override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): RecyclerView.ViewHolder =
                object : RecyclerView.ViewHolder(TextView(parent.context)) {}

            override fun onBind(holder: RecyclerView.ViewHolder, data: TextData, position: Int) {
                if (mutated) return
                mutated = true
                dsl.submit(input)
                // submit 同步返回后立即修改原可变列表：延后落地不能使用这里的修改值
                input[0] = TextData(1, "mutated-after-submit")
            }
        }
        dsl = recyclerView.setup { items { binder(reentrantBinder) } }
        dsl.submit(listOf(TextData(1, "initial")))
        layoutRecyclerView()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf(TextData(1, "at-submit")), dsl.currentItems)
        assertEquals(1, adapter().itemCount)
    }

    @Test
    fun `布局期间延后 submit 后原列表加入未注册类型不会在下帧主线程崩溃`() {
        val input = arrayListOf<Any>(TextData(1, "registered"))
        var mutated = false
        lateinit var dsl: RecyclerDsl
        val reentrantBinder = object : ItemBinder<TextData, RecyclerView.ViewHolder> {
            override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): RecyclerView.ViewHolder =
                object : RecyclerView.ViewHolder(TextView(parent.context)) {}

            override fun onBind(holder: RecyclerView.ViewHolder, data: TextData, position: Int) {
                if (mutated) return
                mutated = true
                dsl.submit(input)
                // 同步校验已基于快照通过；这里加入未注册类型绝不能在下一帧 Handler 里爆发
                input.add(HeaderData(99, "unregistered"))
            }
        }
        dsl = recyclerView.setup { items { binder(reentrantBinder) } }
        dsl.submit(listOf(TextData(1, "initial")))
        layoutRecyclerView()

        // 若未隔离快照，idle() 驱动主线程 Handler 时会直接抛出未注册类型 IllegalStateException
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(TextData(1, "registered")), dsl.currentItems)
        assertEquals(1, adapter().itemCount)
    }

    @Test
    fun `submitAsync 在入口调用线程即拍快照之后修改原列表不影响结果`() {
        val snapshotRead = CountDownLatch(1)
        val inner = arrayListOf<Any>(TextData(1, "at-invocation"), TextData(2, "keep"))
        val snapshotAwareList = object : AbstractList<Any>() {
            override val size: Int get() = inner.size
            override fun get(index: Int): Any = inner[index]
            override fun toArray(): Array<Any?> = Array<Any?>(inner.size) { inner[it] }.also { snapshotRead.countDown() }
        }

        val dsl = recyclerView.setup { items { binder(textBinder()) } }
        val manual = ManualDispatcher()
        dsl.diffDispatcher = manual
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        Thread {
            try {
                runBlocking { dsl.submitAsync(snapshotAwareList) }
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                done.countDown()
            }
        }.start()

        assertTrue("应已在调用线程完成列表快照", snapshotRead.await(2, TimeUnit.SECONDS))
        // 快照完成后原列表改成另一个标题并塞入未注册类型，均不应污染本次 submitAsync
        inner[0] = TextData(1, "mutated-after")
        inner.add(HeaderData(100, "unregistered-after"))

        // 驱动主线程完成 captureForAsync，再手动放行后台 Diff 任务
        var waited = 0
        while (!manual.hasPending && done.count > 0L && waited < 200) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
            waited++
        }
        var rounds = 0
        while (done.count > 0L && rounds++ < 200) {
            manual.runAll()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("submitAsync 应在限定时间内完成", done.await(2, TimeUnit.SECONDS))
        assertEquals(null, failure.get())

        assertEquals(listOf(TextData(1, "at-invocation"), TextData(2, "keep")), dsl.currentItems)
        assertEquals(2, adapter().itemCount)
    }

    @Test
    fun `AdapterDataObserver 回调内重入 submit 后 currentItems adapter 与界面一致`() {
        val innerList = listOf(
            TextData(1, "old"),
            TextData(9, "inner-9"),
            TextData(10, "inner-10"),
            TextData(11, "inner-11")
        )
        val dsl = recyclerView.setup { items { binder(textBinder()) } }
        dsl.submit(listOf(TextData(1, "old"), TextData(2, "remove-me"), TextData(3, "tail")))
        layoutRecyclerView()

        val consistencySamples = mutableListOf<Pair<Int, Int>>()
        val reentered = java.util.concurrent.atomic.AtomicBoolean(false)
        val dataChangeSizes = mutableListOf<Int>()
        dsl.events { onDataChange { list -> dataChangeSizes += list.size } }

        adapter().registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            private fun sample() {
                consistencySamples += dsl.currentItems.size to adapter().itemCount
            }

            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                sample()
                if (reentered.compareAndSet(false, true)) {
                    // 在外层 remove 通知尚未派完时重入提交
                    dsl.submit(innerList)
                }
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = sample()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = sample()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) = sample()
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = sample()
        })

        dsl.submit(listOf(TextData(1, "old"), TextData(3, "tail")))
        layoutRecyclerView()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("重入确实应已触发", reentered.get())
        assertTrue("Observer 回调中 currentItems 应与 adapter 同步", consistencySamples.isNotEmpty())
        consistencySamples.forEach { (currentSize, adapterSize) ->
            assertEquals("Observer 回调中 currentItems 与 adapter.itemCount 应一致", currentSize, adapterSize)
        }
        assertEquals(innerList, dsl.currentItems)
        assertEquals(innerList.size, adapter().itemCount)
        assertEquals(innerList.size, dataChangeSizes.last())
        assertEquals(innerList.map { it.title }, visibleTitles())
    }

    @Test
    fun `Observer 重入结束后再普通 submit 不触发 RecyclerView 一致性崩溃`() {
        val dsl = recyclerView.setup { items { binder(textBinder()) } }
        dsl.submit(listOf(TextData(1, "a"), TextData(2, "b"), TextData(3, "c")))
        layoutRecyclerView()

        val fired = java.util.concurrent.atomic.AtomicBoolean(false)
        adapter().registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                if (fired.compareAndSet(false, true)) {
                    dsl.submit((1..4).map { TextData(10L + it, "inner-$it") })
                }
            }
        })

        dsl.submit(listOf(TextData(1, "a"), TextData(3, "c")))
        layoutRecyclerView()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, dsl.currentItems.size)

        // 重入结束后 500ms 再普通提交（测试中等价推进主线程时间），不得出现 Inconsistency detected
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        dsl.submit(listOf(TextData(7, "next-submit-only-one")))
        layoutRecyclerView()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, dsl.currentItems.size)
        assertEquals(1, adapter().itemCount)
        assertEquals(listOf("next-submit-only-one"), visibleTitles())
    }

    @Test
    fun `onDataChange 重入提交排队执行不递归且顺序与最终状态正确`() {
        var depth = 0
        var maxDepth = 0
        val seenSizes = mutableListOf<Int>()
        lateinit var dsl: RecyclerDsl
        dsl = recyclerView.setup {
            items { binder(textBinder()) }
            events {
                onDataChange { list ->
                    depth++
                    maxDepth = maxOf(maxDepth, depth)
                    seenSizes += list.size
                    if (list.size in 1 until 15) {
                        val next = list.size + 1
                        dsl.submit(List(next) { i -> TextData((i + 1).toLong(), "v$next") })
                    }
                    depth--
                }
            }
        }

        dsl.submit(listOf(TextData(1, "v1")))

        assertEquals("onDataChange 重入 submit 不应递归调用 onDataChange", 1, maxDepth)
        assertEquals((1..15).toList(), seenSizes)
        assertEquals(15, dsl.currentItems.size)
        assertEquals(15, adapter().itemCount)
        layoutRecyclerView()
        assertEquals(15, visibleTitles().size)
    }
}
