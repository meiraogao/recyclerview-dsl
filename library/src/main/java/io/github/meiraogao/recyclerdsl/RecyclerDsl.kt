package io.github.meiraogao.recyclerdsl

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.adapter.DslAdapter
import io.github.meiraogao.recyclerdsl.diff.DiffScope
import io.github.meiraogao.recyclerdsl.diff.ListDiffer
import io.github.meiraogao.recyclerdsl.events.EventsScope
import io.github.meiraogao.recyclerdsl.items.ItemsScope
import io.github.meiraogao.recyclerdsl.items.TypeRegistry
import io.github.meiraogao.recyclerdsl.layout.LayoutScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.coroutines.resume

/**
 * ## RecyclerView DSL 控制器
 *
 * 通过 layout / items / diff / events 四个配置区搭建列表，最后用 [submit] 或 [observe] 提交数据：
 *
 * ```kotlin
 * recyclerView.setup {
 *     layout { linear() }
 *     items {
 *         item<TextData, ItemTextBinding>(
 *             inflate = ItemTextBinding::inflate,
 *             key = { it.id }
 *         ) { data ->
 *             title.text = data.title
 *         }
 *     }
 *     events { onItemClick { item, position -> } }
 *     submit(list)
 * }
 * ```
 *
 * 约束：
 * - 一个数据类型只能注册一个绑定器（`item` / `binder` 二选一）
 * - [submit] 必须在主线程调用；[submitAsync] 和 [observe] 可以在任意线程调用，Diff 在后台线程计算
 * - 同一个 RecyclerView 重复 `setup` 时，旧实例会被自动 [release]；页面销毁时也可以手动 [release]
 */
class RecyclerDsl internal constructor(view: RecyclerView) {

    /**
     * 弱引用持有 RecyclerView。
     * [ActiveDsl] 用强引用保存实例；如果实例强引用视图，静态 Map 的 value 会把 key 一直拖住，
     * 页面销毁后 RecyclerView 连同 Context 都无法回收。
     */
    private val viewRef = WeakReference(view)

    /** 视图被回收后所有操作都不再有意义，直接抛异常让调用方看到明确的原因 */
    private val recyclerView: RecyclerView
        get() = viewRef.get() ?: throw IllegalStateException("RecyclerView 已经被回收，这个 RecyclerDsl 不能再使用")

    private val registry = TypeRegistry()
    private val diffConfig = DiffScope()
    private val events = EventsScope()

    /** 本实例通过 layout {} 加到 RecyclerView 上的装饰器，[release] 时移除 */
    private val decorations = mutableListOf<RecyclerView.ItemDecoration>()

    /** [observe] 建立的订阅，[release] 时取消 */
    private val observeJobs = mutableListOf<Job>()

    /** 拿不到视图树生命周期时自建的作用域和 detach 监听，[release] 时一并清理 */
    private var fallbackScope: CoroutineScope? = null
    private var detachListener: View.OnAttachStateChangeListener? = null

    /** 布局或滚动期间不能派发更新，这里记下最新的一次提交，等这一帧结束后再落地（多次提交只保留最后一次） */
    private var pendingSubmit: PendingSubmit? = null
    private var pendingPosted = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingRunnable = object : Runnable {
        override fun run() {
            pendingPosted = false
            if (pendingSubmit == null) return
            // 极少数情况下这一帧还没结束：重新排队，等布局真正结束再落地
            if (viewRef.get()?.isComputingLayout == true) {
                pendingPosted = true
                mainHandler.post(this)
                return
            }
            flushPending()
        }
    }

    /** 延后落地的提交：数据 + 请求序号，序号用来在落地时判断先后 */
    private class PendingSubmit(val list: List<Any>, val seq: Int)

    @Volatile
    private var released = false

    /**
     * 请求序号：每次提交在主线程取号，序号更大的请求一定更晚开始落地。
     * [landedSeq] 记的是最后一次真正更新到界面上的请求，后台 Diff 算完回来时用它判断结果是否过期。
     * 两者都只在主线程读写。
     */
    private var requestSeq = 0
    private var landedSeq = 0

    /** 串行化后台 Diff：同一时刻只算一份，保证落地顺序和调用顺序一致 */
    private val diffMutex = Mutex()

    /** Diff 计算用的调度器，默认后台线程；测试里可以换成手动调度器，用来断言「算完 Diff 才落地」 */
    internal var diffDispatcher: CoroutineDispatcher = Dispatchers.Default

    /** 最近一次提交的数据快照 */
    var currentItems: List<Any> = emptyList()
        private set

    private val adapterLazy = lazy {
        DslAdapter(registry).also { created ->
            viewRef.get()?.adapter = created
            // 点击时再读取最新配置，避免 events 写在 submit 之后时失效
            created.onItemClick = { item, position -> events.itemClickListener?.invoke(item, position) }
        }
    }
    private val adapter: DslAdapter by adapterLazy

    /** 布局与装饰配置 */
    fun layout(block: LayoutScope.() -> Unit): RecyclerDsl = apply {
        LayoutScope(recyclerView, decorations).apply(block)
    }

    /** 列表项注册：每个数据类型注册一个 item 或 binder */
    fun items(block: ItemsScope.() -> Unit): RecyclerDsl = apply {
        ItemsScope(registry).apply(block)
    }

    /** Diff 配置：自定义身份判断、变化标记、是否检测移动 */
    fun diff(block: DiffScope.() -> Unit): RecyclerDsl = apply { diffConfig.apply(block) }

    /** 事件配置：点击与数据提交回调 */
    fun events(block: EventsScope.() -> Unit): RecyclerDsl = apply { events.apply(block) }

    /**
     * 提交数据：校验所有数据类型都已注册，再走 DiffUtil 增量刷新。
     *
     * RecyclerView 正在计算布局或滚动时不能派发更新，这时的提交会记下最新数据，
     * 等这一帧结束后再落地（多次提交只保留最后一次），不会抛异常。
     *
     * @throws IllegalStateException 存在未注册的数据类型、不在主线程调用，或实例已经 [release]
     */
    fun submit(list: List<Any>): RecyclerDsl = apply {
        check(Looper.myLooper() == Looper.getMainLooper()) { "submit 必须在主线程调用" }
        check(!released) { "RecyclerDsl 已经 release，不能再提交数据" }
        // 先校验类型：未注册的错误同步抛出，不等到延后提交才暴露
        checkAllRegistered(list)
        val seq = ++requestSeq
        if (recyclerView.isComputingLayout) {
            pendingSubmit = PendingSubmit(list, seq)
            if (!pendingPosted) {
                pendingPosted = true
                mainHandler.post(pendingRunnable)
            }
            RecyclerDslLog.d("submit 延后: size=${list.size}")
            return@apply
        }
        // 有挂起的数据先落地，保证落地顺序和调用顺序一致
        flushPending()
        applyList(list, seq)
    }

    /**
     * 异步提交数据：Diff 在后台线程计算，算完再回主线程落地，适合长列表。
     *
     * 可以在任意线程、任意协程作用域调用；类型校验、拍快照、落地都在主线程完成。
     * 同一实例的多次 [submitAsync] 串行执行；如果计算期间主线程又落地了更新的提交
     * （[submit] 或更晚的 [submitAsync]），这次的结果会被丢弃，以最新提交为准。
     *
     * 注意：绑定器的 `key`、`diff { sameItem / changes }`、数据对象的 `equals`
     * 和 payload 的 `extract` 都会在后台线程执行，这些回调里不要碰 UI；
     * 提交之后不要再修改传入的数据对象。
     *
     * @throws IllegalStateException 存在未注册的数据类型，或实例已经 [release]
     */
    suspend fun submitAsync(list: List<Any>): RecyclerDsl {
        check(!released) { "RecyclerDsl 已经 release，不能再提交数据" }
        diffMutex.withLock {
            val captured = withContext(Dispatchers.Main.immediate) { captureForAsync(list) } ?: return@withLock
            val result = withContext(diffDispatcher) { ListDiffer.calculate(captured.env) }
            withContext(Dispatchers.Main.immediate) { applyAsync(captured, result) }
        }
        return this
    }

    /**
     * 订阅数据流，每次发射都等价于一次 [submitAsync]：Diff 在后台线程计算。
     *
     * 订阅做了 conflate：后台计算期间的高频发射只保留最新值，中间值不会落地。
     *
     * @param scope 协程作用域；默认取视图树的 lifecycleScope，视图 detach 时自动取消订阅。
     * 自己传入的作用域不会随视图 detach 取消，需要调用方管理。
     */
    fun observe(flow: Flow<List<Any>>, scope: CoroutineScope? = null): RecyclerDsl = apply {
        check(!released) { "RecyclerDsl 已经 release，不能再订阅数据流" }
        attach(recyclerView)
        val target = scope ?: recyclerView.findViewTreeLifecycleOwner()?.lifecycleScope ?: detachScope()
        observeJobs += flow.conflate()
            .onEach { list ->
                // 视图已经被回收、订阅却还没取消时直接丢弃这次发射，避免在视图不存在时继续提交
                if (viewRef.get() == null) return@onEach
                submitAsync(list)
            }
            .launchIn(target)
        RecyclerDslLog.d("observe: scope=${target.javaClass.simpleName}")
    }

    /**
     * 释放当前实例：取消 [observe] 订阅、移除本实例加的装饰器、卸下 adapter。
     *
     * 同一个 RecyclerView 重复 `setup` 时会自动调用；页面销毁、不再需要列表时也可以手动调用。
     * 必须在主线程调用；重复调用无副作用，释放后不能再 [submit] / [observe]。
     */
    fun release() {
        if (released) return
        // 释放要改 RecyclerView 和 ActiveDsl，两者都只能在主线程动
        check(Looper.myLooper() == Looper.getMainLooper()) { "release 必须在主线程调用" }
        released = true
        observeJobs.forEach { it.cancel() }
        observeJobs.clear()
        fallbackScope?.cancel()
        fallbackScope = null
        mainHandler.removeCallbacks(pendingRunnable)
        pendingSubmit = null
        pendingPosted = false
        // 视图已经被回收时没有东西要清理：装饰器、adapter、监听都随视图一起回收了
        viewRef.get()?.let { view ->
            detachListener?.let { view.removeOnAttachStateChangeListener(it) }
            decorations.forEach { view.removeItemDecoration(it) }
            // adapter 可能还没创建过；外部换过 adapter 时也不动它
            if (adapterLazy.isInitialized() && view.adapter === adapterLazy.value) {
                view.adapter = null
            }
            ActiveDsl.unregister(view, this)
        }
        detachListener = null
        decorations.clear()
        RecyclerDslLog.d("release")
    }

    /** 挂载 adapter，并兜底一个默认布局 */
    private fun attach(view: RecyclerView) {
        adapter
        if (view.layoutManager == null) {
            view.layoutManager = LinearLayoutManager(view.context)
        }
    }

    /** 落地延后的提交：布局或滚动期间记下的那份数据 */
    private fun flushPending() {
        val pending = pendingSubmit ?: return
        pendingSubmit = null
        mainHandler.removeCallbacks(pendingRunnable)
        pendingPosted = false
        RecyclerDslLog.d("submit 延后落地: size=${pending.list.size}")
        applyList(pending.list, pending.seq)
    }

    /** 校验、Diff、替换数据、派发更新、回调，全部在主线程同步完成 */
    private fun applyList(list: List<Any>, seq: Int) {
        // 延后提交落地时视图可能已经被回收：直接丢弃，避免在 Handler 回调里抛异常
        val view = viewRef.get() ?: return
        attach(view)
        // 存一份快照：调用方之后改动传入的可变集合，不会让 Diff 的旧数据和 adapter 里的数据悄悄不一致
        val snapshot = list.toList()
        val oldSize = currentItems.size
        val result = ListDiffer.calculate(ListDiffer.capture(currentItems, snapshot, registry, diffConfig))
        commit(oldSize, snapshot, seq) { ListDiffer.dispatch(adapter, snapshot, result) }
    }

    /** 落地：派发更新、替换当前数据、记录序号、回调 onDataChange；必须在主线程调用 */
    private fun commit(oldSize: Int, snapshot: List<Any>, seq: Int, dispatch: () -> Unit) {
        dispatch()
        currentItems = snapshot
        // 先记序号再回调：onDataChange 里如果又提交了数据，这次落地不能被当成「更新的提交」
        landedSeq = seq
        RecyclerDslLog.d("submit: old=$oldSize, new=${snapshot.size}")
        events.dataChangeListener?.invoke(snapshot)
    }

    /** 后台 Diff 的输入：请求序号、落地前的旧数据量、新数据快照、Diff 环境 */
    private class AsyncCapture(
        val seq: Int,
        val oldSize: Int,
        val snapshot: List<Any>,
        val env: ListDiffer.Environment
    )

    /**
     * 主线程：为一次后台 Diff 拍快照。布局期间不能派发更新，等这一帧结束再拍。
     *
     * @return null 表示实例已释放或视图已回收，调用方直接结束
     */
    private suspend fun captureForAsync(list: List<Any>): AsyncCapture? {
        while (true) {
            if (released) return null
            val view = viewRef.get() ?: return null
            // 未注册的类型在这里就报错，不等到布局结束
            checkAllRegistered(list)
            if (view.isComputingLayout) {
                awaitFrameEnd()
                continue
            }
            // 有延后的同步提交先落地，保证快照里的旧数据是最新的
            flushPending()
            attach(view)
            // 存一份快照：调用方之后改动传入的可变集合，不会让 Diff 的旧数据和 adapter 里的数据悄悄不一致
            val snapshot = list.toList()
            // 序号和快照一起取：序号更小的请求一定更早拍快照
            val seq = ++requestSeq
            val env = ListDiffer.capture(currentItems, snapshot, registry, diffConfig)
            return AsyncCapture(seq, currentItems.size, snapshot, env)
        }
    }

    /**
     * 主线程：把后台算好的 Diff 落地。布局期间等这一帧结束；
     * 如果这期间已经有更新的提交落地，这次结果作废（以最新提交为准）。
     */
    private suspend fun applyAsync(captured: AsyncCapture, result: DiffUtil.DiffResult) {
        while (true) {
            if (released) {
                RecyclerDslLog.d("submitAsync 丢弃: 实例已 release")
                return
            }
            val view = viewRef.get() ?: run {
                RecyclerDslLog.d("submitAsync 丢弃: 视图已回收")
                return
            }
            if (view.isComputingLayout) {
                awaitFrameEnd()
                continue
            }
            // 计算期间可能有同步提交被延后：先落地，再判断先后
            flushPending()
            if (landedSeq >= captured.seq) {
                RecyclerDslLog.d("submitAsync 丢弃过期结果: seq=${captured.seq}, landed=$landedSeq")
                return
            }
            commit(captured.oldSize, captured.snapshot, captured.seq) {
                ListDiffer.dispatch(adapter, captured.snapshot, result)
            }
            return
        }
    }

    /** 等这一帧结束：往主线程队列尾部插一个任务，它执行时前面的布局消息已经处理完 */
    private suspend fun awaitFrameEnd() = suspendCancellableCoroutine<Unit> { cont ->
        val runnable = Runnable { if (cont.isActive) cont.resume(Unit) }
        mainHandler.post(runnable)
        cont.invokeOnCancellation { mainHandler.removeCallbacks(runnable) }
    }

    private fun checkAllRegistered(list: List<Any>) {
        val missing = list.firstOrNull { !registry.isRegistered(it.javaClass) } ?: return
        val message = "数据类型 ${missing.javaClass.name} 没有注册 item/binder，已注册: ${registry.registeredTypeNames()}"
        RecyclerDslLog.e(message)
        throw IllegalStateException(message)
    }

    /** 拿不到视图树生命周期时，退化为一个随视图 detach 自动取消的作用域 */
    private fun detachScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
            fallbackScope = scope
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewDetachedFromWindow(v: View) = scope.cancel()
                override fun onViewAttachedToWindow(v: View) = Unit
            }
            detachListener = listener
            recyclerView.addOnAttachStateChangeListener(listener)
        }
}

/**
 * 记录每个 RecyclerView 上当前的 DSL 实例，重复 setup 时用来释放旧实例。
 * 只在主线程访问（setup 和 release 都在主线程）。key 是弱引用，value 强引用实例，
 * 因此实例只能弱引用视图（见 [RecyclerDsl.viewRef]），否则条目永远不会被回收。
 */
internal object ActiveDsl {
    private val active = WeakHashMap<RecyclerView, RecyclerDsl>()

    fun release(recyclerView: RecyclerView) {
        active.remove(recyclerView)?.release()
    }

    fun register(recyclerView: RecyclerView, dsl: RecyclerDsl) {
        active[recyclerView] = dsl
    }

    fun unregister(recyclerView: RecyclerView, dsl: RecyclerDsl) {
        if (active[recyclerView] === dsl) active.remove(recyclerView)
    }
}

/** DSL 入口：在当前 RecyclerView 上搭建列表；同一个 RecyclerView 重复 setup 时会先释放旧实例 */
fun RecyclerView.setup(block: RecyclerDsl.() -> Unit): RecyclerDsl {
    ActiveDsl.release(this)
    return RecyclerDsl(this).also { instance ->
        ActiveDsl.register(this, instance)
        instance.apply(block)
    }
}
