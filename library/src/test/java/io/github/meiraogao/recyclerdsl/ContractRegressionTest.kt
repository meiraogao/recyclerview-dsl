package io.github.meiraogao.recyclerdsl

import android.os.Looper
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
class ContractRegressionTest {

    private lateinit var recyclerView: RecyclerView

    @Before
    fun setUp() {
        recyclerView = RecyclerView(ApplicationProvider.getApplicationContext())
    }

    private fun newDsl(onChange: (List<Any>) -> Unit = {}): RecyclerDsl =
        recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
            events { onDataChange(onChange) }
        }

    @Test
    fun `observe 在主线程调用正常订阅并在后台线程调用时明确拒绝`() {
        val flow = MutableStateFlow<List<Any>>(emptyList())
        val manual = ManualDispatcher()
        val dsl = newDsl()
        dsl.diffDispatcher = manual
        dsl.observe(flow, CoroutineScope(Dispatchers.Unconfined))
        manual.runAll()
        assertTrue("主线程调用 observe 应正常挂载 adapter", recyclerView.adapter != null)

        val error = AtomicReference<Throwable>()
        Thread {
            error.set(runCatching { dsl.observe(flow, CoroutineScope(Dispatchers.Unconfined)) }.exceptionOrNull())
        }.apply { start(); join() }

        assertTrue("后台线程调用 observe 应抛 IllegalStateException，实际: ${error.get()}", error.get() is IllegalStateException)
        assertTrue("异常信息应说明主线程约束: ${error.get()?.message}", error.get()!!.message!!.contains("主线程"))
    }

    @Test
    fun `未提交数据的后台 observe 调用不应触碰 View 或挂载 adapter`() {
        val dsl = newDsl()
        assertNull(recyclerView.adapter)

        val flow = MutableStateFlow<List<Any>>(listOf(TextData(1, "bg")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val error = AtomicReference<Throwable>()
        Thread { runCatching { dsl.observe(flow, scope) }.onFailure { error.set(it) } }.apply { start(); join() }

        assertTrue(error.get() is IllegalStateException)
        assertNull("后台 observe 失败前不应把 adapter 挂到 View 上", recyclerView.adapter)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("后台 observe 失败后不应存在有效订阅更新数据", dsl.currentItems.isEmpty())
        scope.cancel()
    }

    @Test
    fun `setup 在非主线程调用时明确抛出主线程约束异常`() {
        val error = AtomicReference<Throwable>()
        Thread { error.set(runCatching { recyclerView.setup {} }.exceptionOrNull()) }.apply { start(); join() }
        assertTrue(error.get() is IllegalStateException)
        assertTrue(error.get()!!.message!!.contains("主线程"))
    }

    @Test
    fun `并发 submitAsync 旧请求 A 计算中时新请求 B 已发起则 A 不落地`() {
        val landedTitles = mutableListOf<String>()
        val dsl = newDsl { list -> landedTitles += (list.first() as TextData).title }
        val manual = ManualDispatcher()
        dsl.diffDispatcher = manual
        dsl.submit(listOf(TextData(1, "initial")))
        landedTitles.clear()

        // A 进入后台 Diff（挂在 manual 队列里尚未算完），此时在同一实例上并发发起 B
        CoroutineScope(Dispatchers.Unconfined).launch {
            dsl.submitAsync(listOf(TextData(2, "A-old")))
        }
        assertTrue("A 的 Diff 应已提交到后台调度器", manual.hasPending)

        CoroutineScope(Dispatchers.Unconfined).launch {
            dsl.submitAsync(listOf(TextData(3, "B-new")))
        }

        // 放行 A 的计算：applyAsync 应因 latestRequestedSeq 已是 B 而丢弃 A，随后计算并落地 B
        manual.runAll()
        shadowOf(Looper.getMainLooper()).idle()
        manual.runAll()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("B-new"), landedTitles)
        assertEquals(listOf(TextData(3, "B-new")), dsl.currentItems)
        assertEquals(1, adapterItemCount())
    }

    @Test
    fun `真实后台线程并发 submitAsync 时慢旧 Diff 算完不落地只落地最新`() {
        val landedTitles = mutableListOf<String>()
        val enteredOldDiff = CountDownLatch(1)
        val releaseOldDiff = CountDownLatch(1)
        val blockOnce = java.util.concurrent.atomic.AtomicBoolean(true)
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
            diff {
                sameItem { old, new ->
                    // 只阻塞 A-old 这次计算的第一次比较，模拟慢 Diff
                    val newItem = new as TextData
                    if (newItem.title == "A-old" && blockOnce.getAndSet(false)) {
                        enteredOldDiff.countDown()
                        releaseOldDiff.await(3, TimeUnit.SECONDS)
                    }
                    (old as TextData).id == newItem.id
                }
            }
            events { onDataChange { list -> landedTitles += (list.first() as TextData).title } }
        }
        dsl.submit(listOf(TextData(1, "initial")))
        landedTitles.clear()

        val oldDone = CountDownLatch(1)
        val newDone = CountDownLatch(1)
        Thread {
            runCatching { runBlocking { dsl.submitAsync(listOf(TextData(2, "A-old"))) } }
            oldDone.countDown()
        }.start()

        // 在驱动主线程消息的同时等 A 进入后台 Diff
        var waitCount = 0
        while (enteredOldDiff.count > 0L && waitCount++ < 200) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals("A 应已进入后台 Diff", 0L, enteredOldDiff.count)

        Thread {
            runCatching { runBlocking { dsl.submitAsync(listOf(TextData(3, "B-new"))) } }
            newDone.countDown()
        }.start()

        // 等 B 在主线程完成取号（latestRequestedSeq 更新）后再放行 A 的旧 Diff
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        releaseOldDiff.countDown()

        var waited = 0
        while ((oldDone.count > 0L || newDone.count > 0L) && waited++ < 400) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0L, oldDone.count)
        assertEquals(0L, newDone.count)
        assertEquals(listOf("B-new"), landedTitles)
        assertEquals(listOf(TextData(3, "B-new")), dsl.currentItems)
    }

    private fun adapterItemCount(): Int = recyclerView.adapter!!.itemCount

    @Test
    fun `setup 中途重复注册失败后装饰器 adapter 与订阅全部回滚`() {
        // 先放一个正常工作的旧实例，验证 setup 失败时不会留下半新半旧的混合状态
        val old = newDsl()
        old.layout { spacing(space = 8) }
        old.submit(listOf(TextData(1, "old")))
        assertEquals(1, recyclerView.itemDecorationCount)

        val flow = MutableStateFlow<List<Any>>(emptyList())
        val observedSizes = mutableListOf<Int>()
        val externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val error = runCatching {
            recyclerView.setup {
                layout { spacing(space = 14) }
                items {
                    item<TextData, TestBinding>(
                        inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                    ) { }
                }
                events { onDataChange { observedSizes += it.size } }
                observe(flow, externalScope)
                submit(listOf(TextData(1, "in-failed-setup"))) // 确保 adapter 已挂载
                items {
                    item<TextData, TestBinding>( // 重复注册抛 IllegalStateException
                        inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                    ) { }
                }
            }
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertEquals("失败后装饰器应全部回滚为 0（旧实例已被释放，新实例装饰器也已回滚）", 0, recyclerView.itemDecorationCount)
        assertNull("失败后失败实例挂载的 adapter 应被卸下", recyclerView.adapter)

        val callbacksBefore = observedSizes.size
        flow.value = listOf(TextData(1, "after"), TextData(2, "failure"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("失败后订阅不应继续响应 Flow", callbacksBefore, observedSizes.size)
        externalScope.cancel()
    }

    @Test
    fun `setup 失败回滚后原样重抛异常且不污染下一次正常 setup`() {
        val marker = IllegalStateException("marker-failure")
        val caught = runCatching {
            recyclerView.setup {
                items {
                    item<TextData, TestBinding>(
                        inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                    ) { }
                }
                submit(listOf(TextData(1, "temp")))
                throw marker
            }
        }.exceptionOrNull()
        assertSame(marker, caught)
        assertNull(recyclerView.adapter)

        val next = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        next.submit(listOf(TextData(2, "ok")))
        assertEquals(1, next.currentItems.size)
        assertFalse(recyclerView.adapter == null)
    }

    /** 同时排空手动 Diff 队列与 Robolectric 主线程消息队列，直到没有待执行 Diff 任务 */
    private fun pumpUntilIdle(manual: ManualDispatcher? = null) {
        repeat(10) {
            manual?.runAll()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `observe 未配置 onError 时单次发射未注册类型只跳过该次且后续正常发射继续更新`() {
        val flow = MutableStateFlow<List<Any>>(emptyList())
        val manual = ManualDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val landedSizes = mutableListOf<Int>()
        val dsl = newDsl { list -> landedSizes += list.size }
        // 先替换 diffDispatcher 再 observe，确保初始空列表也走手动 Diff 队列，避免测试竞态
        dsl.diffDispatcher = manual
        dsl.observe(flow, scope)
        pumpUntilIdle(manual)
        assertEquals(listOf(0), landedSizes)

        // 未注册的 HeaderData 若未捕获会沿 SupervisorJob 抛向主线程未捕获异常处理器；
        // 现在应默认记录错误日志并只跳过这一次发射，订阅本身保持存活
        flow.value = listOf(HeaderData(99, "bad-unregistered"))
        pumpUntilIdle(manual)
        assertEquals("坏数据不应落地", emptyList<Any>(), dsl.currentItems)

        flow.value = listOf(TextData(1, "first-good"))
        pumpUntilIdle(manual)
        assertEquals(listOf(TextData(1, "first-good")), dsl.currentItems)
        assertEquals(1, recyclerView.adapter!!.itemCount)

        flow.value = listOf(TextData(1, "second-good"), TextData(2, "next"))
        pumpUntilIdle(manual)
        assertEquals(2, dsl.currentItems.size)
        assertEquals("坏数据不应触发 onDataChange，落地次数应仅为初始 0、第一次合法 1、第二次合法 2", listOf(0, 1, 2), landedSizes)
        scope.cancel()
    }

    @Test
    fun `observe 配置 onError 时主线程回调异常且后台 scope 下也切回主线程`() {
        val flow = MutableStateFlow<List<Any>>(listOf(HeaderData(7, "bad-header")))
        val errorRef = AtomicReference<Throwable>()
        val errorLooperRef = AtomicReference<Looper>()
        val errorLatch = CountDownLatch(1)
        val landed = mutableListOf<List<Any>>()
        val externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
            events {
                onError { error ->
                    errorRef.set(error)
                    errorLooperRef.set(Looper.myLooper())
                    errorLatch.countDown()
                }
                onDataChange { landed += it }
            }
        }
        // 故意传后台 scope：onError 与 onDataChange 一样必须保证在主线程回调
        dsl.observe(flow, externalScope)

        var waited = 0
        while (errorLatch.count > 0L && waited++ < 500) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals("onError 应在超时前触发", 0L, errorLatch.count)
        assertTrue(errorRef.get() is IllegalStateException)
        assertTrue(errorRef.get()!!.message!!.contains(HeaderData::class.java.name))
        assertEquals(Looper.getMainLooper(), errorLooperRef.get())
        assertEquals("坏数据不应落地", 0, dsl.currentItems.size)

        // 出错之后订阅仍然存活，后续合法发射正常更新列表
        flow.value = listOf(TextData(5, "after-error"))
        waited = 0
        while (dsl.currentItems.size != 1 && waited++ < 500) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(TextData(5, "after-error")), dsl.currentItems)
        assertEquals(listOf(listOf(TextData(5, "after-error"))), landed)

        // release 走 CancellationException 正常取消，不应把取消当错误回调 onError
        dsl.release()
        dsl.release()
        flow.value = listOf(HeaderData(8, "after-release-bad"))
        pumpUntilIdle()
        assertTrue("release 取消及释放后的发射均不应再触发 onError", errorLatch.count == 0L)
        externalScope.cancel()
    }

    @Test
    fun `onError 回调自身抛异常被隔离且后续正常发射继续更新`() {
        val flow = MutableStateFlow<List<Any>>(listOf(HeaderData(1, "bad-header")))
        var onErrorCalls = 0
        val landed = mutableListOf<List<Any>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
            events {
                onError {
                    onErrorCalls++
                    throw IllegalArgumentException("onError-boom")
                }
                onDataChange { landed += it }
            }
        }
        // 同步执行后台 Diff 与主线程发射，便于确定性地断言单次发射完整处理完毕
        dsl.diffDispatcher = Dispatchers.Unconfined
        dsl.observe(flow, scope)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("首帧坏数据应触发一次 onError", 1, onErrorCalls)
        assertEquals("坏数据与抛异常的 onError 都不应改变 currentItems", 0, dsl.currentItems.size)

        flow.value = listOf(TextData(1, "good-after-callback-error"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, onErrorCalls)
        assertEquals(listOf(TextData(1, "good-after-callback-error")), dsl.currentItems)
        assertEquals(listOf(listOf(TextData(1, "good-after-callback-error"))), landed)
        scope.cancel()
    }
}
