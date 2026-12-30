package io.github.meiraogao.recyclerdsl

import android.app.Activity
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.lang.ref.WeakReference

/** 测试用带 LifecycleRegistry 的 Activity：验证库绑定视图树生命周期后的 ON_DESTROY 自动释放 */
class LifecycleOwnerActivity : Activity(), LifecycleOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onPause() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }
}

@RunWith(RobolectricTestRunner::class)
class LifecycleReleaseTest {

    private fun createHost(): Triple<ActivityController<LifecycleOwnerActivity>, LifecycleOwnerActivity, RecyclerView> {
        val controller = Robolectric.buildActivity(LifecycleOwnerActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val rv = RecyclerView(activity)
        root.addView(rv)
        activity.setContentView(root)
        root.setViewTreeLifecycleOwner(activity)
        assertEquals("视图树应能拿到 LifecycleOwner", activity, rv.findViewTreeLifecycleOwner())
        return Triple(controller, activity, rv)
    }

    @Test
    fun `页面销毁 ON_DESTROY 自动释放订阅装饰器与 adapter`() {
        val (controller, _, rv) = createHost()
        val flow = MutableStateFlow<List<Any>>(emptyList())
        var dataCallbacks = 0
        val dsl = rv.setup {
            layout { linear(); spacing(space = 10) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
            events { onDataChange { dataCallbacks++ } }
            observe(flow)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(rv.adapter)
        assertEquals(1, rv.itemDecorationCount)
        assertEquals(1, dataCallbacks)

        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("ON_DESTROY 自动 release 应卸下 adapter", rv.adapter)
        assertEquals("ON_DESTROY 自动 release 应移除装饰器", 0, rv.itemDecorationCount)
        assertEquals(0, rv.adapter?.itemCount ?: 0)

        flow.value = listOf(TextData(1, "after-destroy"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("销毁后默认 observe 不应再更新数据", 0, dsl.currentItems.size)
        assertThrows(IllegalStateException::class.java) { dsl.submit(listOf(TextData(1, "x"))) }
    }

    @Test
    fun `setup 时未 attach 的 RecyclerView 在 attach 到宿主后补绑生命周期并自动释放`() {
        val controller = Robolectric.buildActivity(LifecycleOwnerActivity::class.java).setup()
        val activity = controller.get()
        val parent = FrameLayout(activity)
        // 真实 Activity 惯例：父容器先设置好 ViewTreeLifecycleOwner，再添加子 RV
        parent.setViewTreeLifecycleOwner(activity)
        val rv = RecyclerView(activity) // 先创建但未挂到窗口，findViewTreeLifecycleOwner 为空
        val dsl = rv.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        assertNotNull(rv.adapter)

        // 挂到带 LifecycleOwner 的视图树中触发 attach，随后销毁 Activity
        activity.setContentView(parent)
        parent.addView(rv)
        shadowOf(Looper.getMainLooper()).idle()

        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("attach 后应补绑生命周期并在销毁时卸下 adapter", rv.adapter)
    }

    @Test
    fun `attach 后才设置 ViewTreeLifecycleOwner tag 也能在下一轮主线程补绑`() {
        val controller = Robolectric.buildActivity(LifecycleOwnerActivity::class.java).setup()
        val activity = controller.get()
        val rv = RecyclerView(activity)
        activity.setContentView(rv) // 先 attach，此时 rv 自己还没有 tag
        val dsl = rv.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        rv.setViewTreeLifecycleOwner(activity) // 同一轮同步代码稍后才打 tag
        shadowOf(Looper.getMainLooper()).idle() // 驱动补投的主线程任务完成绑定

        controller.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("补绑后 ON_DESTROY 应自动 release 卸下 adapter", rv.adapter)
    }

    @Test
    fun `手动 release 会注销生命周期监听且幂等`() {
        val (controller, _, rv) = createHost()
        val dsl = rv.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        dsl.release()
        dsl.release()
        assertNull(rv.adapter)
        assertThrows(IllegalStateException::class.java) { dsl.submit(emptyList()) }
        controller.close()
    }

    @Test
    fun `setup 时宿主 LifecycleOwner 已 DESTROYED 直接失败回滚且不污染后续 setup`() {
        val rv = RecyclerView(ApplicationProvider.getApplicationContext())
        val destroyedOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }.apply {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        rv.setViewTreeLifecycleOwner(destroyedOwner)
        assertEquals(Lifecycle.State.DESTROYED, destroyedOwner.lifecycle.currentState)

        val error = assertThrows(IllegalStateException::class.java) {
            rv.setup {
                layout { spacing(space = 10) }
                items {
                    item<TextData, TestBinding>(
                        inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                        key = { it.id }
                    ) { }
                }
            }
        }
        assertTrue("异常信息应指出宿主已销毁: ${error.message}", error.message!!.contains("DESTROYED"))
        assertEquals("已销毁宿主上的失败 setup 不得残留装饰器", 0, rv.itemDecorationCount)
        assertNull("已销毁宿主上的失败 setup 不得残留 adapter", rv.adapter)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, rv.itemDecorationCount)

        // 换绑一个存活的生命周期后再次 setup，验证失败实例没有污染 ActiveDsl 或留下重复监听
        val aliveOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }.apply { registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE) }
        rv.setViewTreeLifecycleOwner(aliveOwner)
        val next = rv.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
        }
        next.submit(listOf(TextData(1, "ok")))
        assertEquals(1, rv.itemDecorationCount)
        assertNotNull(rv.adapter)
        assertEquals(listOf(TextData(1, "ok")), next.currentItems)
    }

    @Test
    fun `setup 块内手动 release 视为失败回滚且 release 后配置方法一律拒绝`() {
        val (controller, _, rv) = createHost()
        assertThrows(IllegalStateException::class.java) {
            rv.setup {
                layout { spacing(space = 10) }
                release()
            }
        }
        assertEquals(0, rv.itemDecorationCount)
        assertNull(rv.adapter)

        val dsl = rv.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
        }
        dsl.submit(listOf(TextData(1, "before")))
        dsl.release()
        assertEquals(0, rv.itemDecorationCount)
        assertNull(rv.adapter)

        // release 幂等直接 return，若允许继续 layout 会把装饰器永久挂在 RV 上无法移除，因此四个配置区都必须拒绝
        assertThrows(IllegalStateException::class.java) { dsl.layout { spacing(space = 20) } }
        assertThrows(IllegalStateException::class.java) {
            dsl.items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
        }
        assertThrows(IllegalStateException::class.java) { dsl.diff { detectMoves(false) } }
        assertThrows(IllegalStateException::class.java) { dsl.events { onDataChange { } } }
        assertEquals("release 后修改 layout 不得重新添加装饰器", 0, rv.itemDecorationCount)
        assertNull(rv.adapter)
        controller.close()
    }

    @Test
    fun `setup 后视图树 LifecycleOwner 变为已销毁时 submit 与 observe 拒绝执行且不挂载 adapter`() {
        val rv = RecyclerView(ApplicationProvider.getApplicationContext()) // 未 attach，setup 时无 LifecycleOwner
        val dsl = rv.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id }
                ) { }
            }
        }
        val destroyedOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }.apply {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        // 只改 tag、不触发 attach/detach，用来验证 submit/observe/attach 入口的主动补绑检查
        rv.setViewTreeLifecycleOwner(destroyedOwner)

        val submitError = assertThrows(IllegalStateException::class.java) {
            dsl.submit(listOf(TextData(1, "after-owner-destroy")))
        }
        assertTrue("submit 应明确提示宿主已销毁: ${submitError.message}", submitError.message!!.contains("DESTROYED"))
        assertNull("已销毁宿主上提交失败不得残留 adapter", rv.adapter)
        assertEquals(0, dsl.currentItems.size)
        assertThrows(IllegalStateException::class.java) {
            dsl.observe(MutableStateFlow(emptyList()))
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(rv.adapter)
    }

    /**
     * 在独立方法栈帧里创建并销毁页面，避免测试方法局部变量把 Activity / RecyclerView 强引用留在栈上干扰 GC。
     * 闭包刻意捕获 Activity 字段（等价 sample 的 binding / this@MainActivity 写法）。
     */
    private fun createDestroyedPageAndReferences(): Pair<WeakReference<LifecycleOwnerActivity>, WeakReference<RecyclerView>> {
        val controller = Robolectric.buildActivity(LifecycleOwnerActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val rv = RecyclerView(activity)
        root.addView(rv)
        activity.setContentView(root)
        root.setViewTreeLifecycleOwner(activity)

        rv.setup {
            layout { spacing(space = 8) }
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) }
                ) { }
            }
            events { onItemClick { _, _ -> activity.title = "leak-check" } }
        }.submit(listOf(TextData(1, "a")))

        val activityRef = WeakReference(activity)
        val rvRef = WeakReference(rv)
        controller.destroy()
        return activityRef to rvRef
    }

    @Test
    fun `页面销毁后即使闭包捕获 Activity 也不被静态索引泄漏`() {
        val (activityRef, rvRef) = createDestroyedPageAndReferences()
        repeat(10) {
            if (activityRef.get() == null && rvRef.get() == null) return@repeat
            System.gc()
            Thread.sleep(30)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertNull("Activity 应可被 GC 回收", activityRef.get())
        assertNull("RecyclerView 应可被 GC 回收", rvRef.get())
    }
}
