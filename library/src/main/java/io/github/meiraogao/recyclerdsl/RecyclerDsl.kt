package io.github.meiraogao.recyclerdsl

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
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
 * - `setup`、`submit`、`observe`、`release` 必须在主线程调用；[submitAsync] 可以在任意线程调用，Diff 在后台线程计算
 * - 同一个 RecyclerView 重复 `setup` 时，旧实例会被自动 [release]；能拿到视图树 LifecycleOwner 时页面销毁（ON_DESTROY）也会自动 [release]，也可提前手动 [release]
 */
class RecyclerDsl internal constructor(view: RecyclerView) {

    /**
     * 弱引用持有 RecyclerView，[ActiveDsl] 对实例也只持弱引用。
     * 业务闭包（onClick / onDataChange / bind 等）常捕获 Activity，而 Activity 又强持 RecyclerView；
     * 只要静态表强持实例，就会形成「静态 Map -> value -> 闭包 -> Activity -> 弱 key」的闭环，导致页面永远无法回收。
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

    /** 视图树生命周期监听：页面 ON_DESTROY 时自动释放订阅、装饰器与 adapter，不等业务手动 release */
    private var boundLifecycle: Lifecycle? = null
    private var lifecycleObserver: LifecycleEventObserver? = null
    private val attachStateListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            // 兼容 setup 时 RecyclerView 尚未挂到窗口（拿不到 LifecycleOwner）的场景，attach 后补绑生命周期
            if (v is RecyclerView) bindLifecycleIfNeeded(v)
            // 兼容自定义容器先 attach 子 View、随后才设置 ViewTreeLifecycleOwner tag 的写法：
            // 仅在本次 attach 后往主线程队列补投一次查找，不在未找到时无限自旋
            if (boundLifecycle == null) postLifecycleBindRetry()
        }

        override fun onViewDetachedFromWindow(v: View) = Unit
    }

    /** 布局或滚动期间不能派发更新，这里记下最新的一次提交，等这一帧结束后再落地（多次提交只保留最后一次） */
    private var pendingSubmit: PendingSubmit? = null
    private var pendingPosted = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingRunnable = object : Runnable {
        override fun run() {
            pendingPosted = false
            if (pendingSubmit == null || released) return
            // 极少数情况下这一帧还没结束：重新排队，等布局真正结束再落地
            if (viewRef.get()?.isComputingLayout == true || dispatchingBatch || drainingQueue) {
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
    internal var released = false
        private set

    /**
     * 请求序号：每次提交在主线程取号，序号更大的请求一定更晚开始落地。
     * [landedSeq] 记的是最后一次真正更新到界面上的请求，后台 Diff 算完回来时用它判断结果是否过期。
     * 两者都只在主线程读写。
     */
    private var requestSeq = 0
    private var landedSeq = 0

    /** 最新已发起（已取号）的请求序号：并发 submitAsync 中后发起的请求先取号，让还在计算或排队的旧请求能发现并已过期 */
    private var latestRequestedSeq = 0

    /** 当前是否正在向 RecyclerView 派发一批 notify（仅主线程读写），期间的重入提交必须排队而不是插入派发 */
    private var dispatchingBatch = false

    /** 当前是否正在外层循环里排空重入提交队列（仅主线程读写），防止 onDataChange 重入造成递归插队 */
    private var drainingQueue = false

    /** 派发通知或 onDataChange 期间产生的重入提交，按 FIFO 等当前批次完整结束后再逐批现算 Diff 落地 */
    private val reentrantQueue = ArrayDeque<PendingSubmit>()

    /** 串行化后台 Diff：同一时刻只算一份，保证落地顺序和调用顺序一致 */
    private val diffMutex = Mutex()

    /** Diff 计算用的调度器，默认后台线程；测试里可以换成手动调度器，用来断言「算完 Diff 才落地」 */
    internal var diffDispatcher: CoroutineDispatcher = Dispatchers.Default

    /** 最近一次实际落地到 adapter 的数据快照（仍在后台计算或排队未落地的提交不会修改它） */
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

    init {
        view.addOnAttachStateChangeListener(attachStateListener)
        // setup 在 setContentView 之后调用时视图树已有 LifecycleOwner，立即绑定 ON_DESTROY 自动释放
        bindLifecycleIfNeeded(view)
        // setup 在 RV 已 attach、但 ViewTreeLifecycleOwner tag 还没打上的窗口期调用时，下一轮主线程再查一次
        if (boundLifecycle == null && !released) postLifecycleBindRetry()
    }

    /** 布局与装饰配置；实例 [release] 后禁止再修改，抛 [IllegalStateException] */
    fun layout(block: LayoutScope.() -> Unit): RecyclerDsl = apply {
        check(!released) { "RecyclerDsl 已经 release，不能再修改 layout 配置" }
        LayoutScope(recyclerView, decorations).apply(block)
    }

    /** 列表项注册：每个数据类型注册一个 item 或 binder；实例 [release] 后禁止再修改 */
    fun items(block: ItemsScope.() -> Unit): RecyclerDsl = apply {
        check(!released) { "RecyclerDsl 已经 release，不能再修改 items 配置" }
        ItemsScope(registry).apply(block)
    }

    /** Diff 配置：自定义身份判断、变化标记、是否检测移动；实例 [release] 后禁止再修改 */
    fun diff(block: DiffScope.() -> Unit): RecyclerDsl = apply {
        check(!released) { "RecyclerDsl 已经 release，不能再修改 diff 配置" }
        diffConfig.apply(block)
    }

    /** 事件配置：点击、数据更新与 observe 异常回调；实例 [release] 后禁止再修改 */
    fun events(block: EventsScope.() -> Unit): RecyclerDsl = apply {
        check(!released) { "RecyclerDsl 已经 release，不能再修改 events 配置" }
        events.apply(block)
    }

    /**
     * 提交数据：校验所有数据类型都已注册，再走 DiffUtil 增量刷新。
     *
     * RecyclerView 正在计算布局或滚动时不能派发更新，这时的提交会记下最新数据，
     * 等这一帧结束后再落地（多次提交只保留最后一次），不会抛异常。
     * 入口立即对列表容器拍快照：调用方在 submit 返回后修改原列表容器，不会影响本次提交。
     *
     * @throws IllegalStateException 存在未注册的数据类型、不在主线程调用、实例已经 [release]，或宿主 LifecycleOwner 已销毁
     */
    fun submit(list: List<Any>): RecyclerDsl = apply {
        check(Looper.myLooper() == Looper.getMainLooper()) { "submit 必须在主线程调用" }
        check(!released) { "RecyclerDsl 已经 release，不能再提交数据" }
        // 兼容 setup 后视图树才挂上或更换 LifecycleOwner：提交前补绑一次；若已是 DESTROYED 会自动 release 并同步报错
        bindLifecycleIfNeeded(recyclerView)
        check(!released) { "宿主 LifecycleOwner 已销毁（DESTROYED），不能提交数据" }
        // 先固化列表容器快照：即使延后到下一帧落地，也只用调用这一刻的数据与类型做校验
        val snapshot = list.toList()
        // 先校验类型：未注册的错误同步抛出，不等到延后提交才暴露
        checkAllRegistered(snapshot)
        val seq = ++requestSeq
        latestRequestedSeq = seq
        if (recyclerView.isComputingLayout) {
            pendingSubmit = PendingSubmit(snapshot, seq)
            schedulePending()
            RecyclerDslLog.d("submit 延后: seq=$seq, size=${snapshot.size}")
            return@apply
        }
        // 有挂起的数据先落地，保证落地顺序和调用顺序一致
        flushPending()
        if (!released) submitSnapshot(snapshot, seq)
    }

    /**
     * 异步提交数据：Diff 在后台线程计算，算完再回主线程落地，适合长列表。
     *
     * 可以在任意线程、任意协程作用域调用；调用入口先在调用线程固化列表容器快照，
     * 类型校验、取请求序号和落地都在主线程完成，Diff 计算在后台完成。
     * 同一实例的后台 Diff 计算串行执行；但取号在进入计算锁之前完成：一旦主线程又发起了更新的提交
     * （[submit] 或更晚发起的 [submitAsync]），尚未落地的旧 [submitAsync] 结果会被丢弃，以最新发起为准。
     *
     * 注意：绑定器的 `key`、`diff { sameItem / changes }`、数据对象的 `equals`
     * 和 payload 的 `extract` 都会在后台线程执行，这些回调里不要碰 UI；
     * 提交之后修改原列表容器不影响本次任务（入口已拍快照），但不要再修改列表内数据对象本身及其字段。
     *
     * @throws IllegalStateException 存在未注册的数据类型，或实例已经 [release]
     */
    suspend fun submitAsync(list: List<Any>): RecyclerDsl {
        check(!released) { "RecyclerDsl 已经 release，不能再提交数据" }
        // 在调用线程入口立即拍容器快照：后台切回主线程可能因布局、锁或主线程繁忙而延后，
        // 若到那时才复制 list，调用方提交后修改原列表就会污染本次任务
        val snapshot = list.toList()
        // 主线程先取号并更新 latestRequestedSeq（不进 diffMutex）：
        // 若放在锁内取号，排在锁外的新请求拿不到号，正在计算的旧请求就永远不知道自己已被取代
        val seq = withContext(Dispatchers.Main.immediate) {
            check(!released) { "RecyclerDsl 已经 release，不能再提交数据" }
            checkAllRegistered(snapshot)
            val assigned = ++requestSeq
            latestRequestedSeq = assigned
            assigned
        }
        RecyclerDslLog.d("submitAsync 发起: seq=$seq, size=${snapshot.size}")

        diffMutex.withLock {
            // 排队等锁期间已有更新的请求取号（或实例已 release）时直接跳过，省掉注定被丢弃的后台 Diff
            val skip = withContext(Dispatchers.Main.immediate) { released || seq < latestRequestedSeq }
            if (skip) {
                if (!released) {
                    RecyclerDslLog.d("submitAsync 跳过过期排队任务: seq=$seq, latestRequested=$latestRequestedSeq")
                }
                return@withLock
            }
            val captured = withContext(Dispatchers.Main.immediate) { captureForAsync(snapshot, seq) } ?: return@withLock
            val result = withContext(diffDispatcher) { ListDiffer.calculate(captured.env) }
            withContext(Dispatchers.Main.immediate) { applyAsync(captured, result) }
        }
        return this
    }

    /**
     * 订阅数据流，每次发射都等价于一次 [submitAsync]：Diff 在后台线程计算。必须在主线程调用。
     *
     * 订阅做了 conflate（标准 conflate 语义）：正在处理的那次会正常完成并落地；
     * 在它处理期间产生的高频发射会合并为一个最新值，随后接着处理。
     *
     * 单次发射失败（如列表里出现未注册类型）不会击垮订阅：默认通过 [RecyclerDslLog.e] 记录带堆栈的错误日志并跳过该次数据，
     * 配置了 `events { onError { ... } }` 时还会在主线程回调异常；后续正常发射可继续更新列表。
     * 协程取消（CancellationException，例如 release 或页面销毁）属于正常生命周期结束，不作为错误处理。
     *
     * @param scope 协程作用域；默认取视图树的 `lifecycleScope`（Activity/Fragment 生命周期销毁时取消），
     * 拿不到 LifecycleOwner 时退化为随视图 detach 自动取消的作用域。
     * 自己传入的作用域本身不随视图 detach 取消，但 `release()`（含自动 release）会取消通过它启动的本次订阅。
     */
    fun observe(flow: Flow<List<Any>>, scope: CoroutineScope? = null): RecyclerDsl = apply {
        check(Looper.myLooper() == Looper.getMainLooper()) { "observe 必须在主线程调用" }
        check(!released) { "RecyclerDsl 已经 release，不能再订阅数据流" }
        bindLifecycleIfNeeded(recyclerView)
        check(!released) { "宿主 LifecycleOwner 已销毁（DESTROYED），不能订阅数据流" }
        attach(recyclerView)
        val target = scope ?: recyclerView.findViewTreeLifecycleOwner()?.lifecycleScope ?: detachScope()
        observeJobs += flow.conflate()
            .onEach { list ->
                // 视图已经被回收、订阅却还没取消时直接丢弃这次发射，避免在视图不存在时继续提交
                if (viewRef.get() == null) return@onEach
                try {
                    submitAsync(list)
                } catch (cancellation: CancellationException) {
                    // 协程取消必须原样抛出以保证挂起链正常终止，绝不能当作业务错误吞掉
                    throw cancellation
                } catch (t: Throwable) {
                    // release 与发射处理竞争时，submitAsync 入口的 check(!released) 也会抛 IllegalStateException；
                    // 实例已释放属于正常生命周期收尾，不再打错误日志或回调 onError
                    if (released) return@onEach
                    // 单次发射的数据异常隔离在本次处理内：记录异常堆栈并回调 onError 后跳过本次数据，
                    // 避免在 launchIn 中未捕获异常导致 SupervisorJob 默认抛向主线程未捕获处理器引发崩溃
                    RecyclerDslLog.e("observe 单次发射处理失败，跳过该次数据: size=${list.size}, reason=${t.message}", t)
                    // errorListener 与 onDataChange 一样统一切回主线程触发，调用方传后台 scope 时也安全
                    withContext(Dispatchers.Main.immediate) {
                        if (!released) {
                            try {
                                events.errorListener?.invoke(t)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (callbackError: Throwable) {
                                // onError 自身抛异常时若继续往外抛仍会在主线程未捕获崩溃，这里兜住并保留堆栈日志
                                RecyclerDslLog.e("onError 回调自身执行异常，已忽略: ${callbackError.message}", callbackError)
                            }
                        }
                    }
                }
            }
            .launchIn(target)
        RecyclerDslLog.d("observe: scope=${target.javaClass.simpleName}")
    }

    /**
     * 释放当前实例：取消 [observe] 订阅、移除本实例加的装饰器、卸下 adapter。
     *
     * 同一个 RecyclerView 重复 `setup`、视图树生命周期走到 ON_DESTROY 时会自动调用；
     * 提前销毁 View 或不再需要列表时也可以手动调用。必须在主线程调用；幂等，释放后不能再修改配置、提交或订阅。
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
        reentrantQueue.clear()
        lifecycleObserver?.let { observer -> boundLifecycle?.removeObserver(observer) }
        lifecycleObserver = null
        boundLifecycle = null
        // 视图已经被回收时没有东西要清理：装饰器、adapter、监听都随视图一起回收了
        viewRef.get()?.let { view ->
            view.removeOnAttachStateChangeListener(attachStateListener)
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

    /** 挂载 adapter，并兜底一个默认布局；同时补绑 setup 后才设置到视图树上的 LifecycleOwner */
    private fun attach(view: RecyclerView) {
        bindLifecycleIfNeeded(view)
        if (released) return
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
        if (released || pending.seq <= landedSeq) {
            if (!released) RecyclerDslLog.d("submit 延后丢弃过期: seq=${pending.seq}, landed=$landedSeq")
            return
        }
        RecyclerDslLog.d("submit 延后落地: seq=${pending.seq}, size=${pending.list.size}")
        // pending 早于后续已排队的提交，放到队首保证按序号先后落地
        reentrantQueue.addFirst(PendingSubmit(pending.list, pending.seq))
        runBatchAndDrain(null)
    }

    private fun schedulePending() {
        if (!pendingPosted) {
            pendingPosted = true
            mainHandler.post(pendingRunnable)
        }
    }

    /** 同步提交入口：先放入队列再触发排空；若当前正在派发批次，只入队不立即改 adapter */
    private fun submitSnapshot(snapshot: List<Any>, seq: Int) {
        reentrantQueue.addLast(PendingSubmit(snapshot, seq))
        runBatchAndDrain(null)
    }

    /**
     * 排空提交队列并执行可选的首个落地动作（供 submitAsync 提交已算好的 DiffResult）。
     * [drainingQueue] 保证重入的 submit 只入队不递归：当前批次的 notify 完整派发完后，下一批才现算 Diff 落地。
     */
    private fun runBatchAndDrain(action: (() -> Unit)?) {
        if (dispatchingBatch || drainingQueue) {
            action?.invoke()
            return
        }
        drainingQueue = true
        try {
            action?.invoke()
            while (reentrantQueue.isNotEmpty() && !released) {
                val next = reentrantQueue.removeFirst()
                applyListNow(next.list, next.seq)
            }
        } finally {
            drainingQueue = false
            if (released) reentrantQueue.clear()
        }
    }

    /** 按当前 currentItems 现算 Diff 并落地一份已固化的列表快照；precomputed 非空时复用后台算好的 DiffResult */
    private fun applyListNow(snapshot: List<Any>, seq: Int, precomputed: DiffUtil.DiffResult? = null) {
        if (released) return
        val view = viewRef.get() ?: return
        if (view.isComputingLayout) {
            // 排空队列期间视图若又进入布局计算，转为延后落地，避免在 onLayout 内直接派发 notify 抛异常
            pendingSubmit = PendingSubmit(snapshot, seq)
            schedulePending()
            return
        }
        attach(view)
        if (released) return
        val oldSize = currentItems.size
        val result = precomputed ?: ListDiffer.calculate(ListDiffer.capture(currentItems, snapshot, registry, diffConfig))
        commit(oldSize, snapshot, seq) { ListDiffer.dispatch(adapter, snapshot, result) }
    }

    /**
     * 落地：替换当前数据、记录序号、派发更新、回调 onDataChange；必须在主线程调用。
     * 状态先更新再派发：保证 AdapterDataObserver 回调里读到的 currentItems 与 adapter 内容一致；
     * 派发期间的重入 submit 已被 submitSnapshot 拦入队列，不会打断本批 notify。
     */
    private fun commit(oldSize: Int, snapshot: List<Any>, seq: Int, dispatch: () -> Unit) {
        currentItems = snapshot
        if (seq > landedSeq) landedSeq = seq
        dispatchingBatch = true
        try {
            dispatch()
        } finally {
            dispatchingBatch = false
        }
        RecyclerDslLog.d("submit 落地: old=$oldSize, new=${snapshot.size}, seq=$seq")
        if (!released) {
            // 先记序号再回调：onDataChange 里如果又提交了数据，这次落地不能被当成「更新的提交」
            events.dataChangeListener?.invoke(snapshot)
        }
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
    private suspend fun captureForAsync(snapshot: List<Any>, seq: Int): AsyncCapture? {
        while (true) {
            if (released) return null
            val view = viewRef.get() ?: return null
            // snapshot 在调用入口已固化；这里兜底校验，防止配置区在提交后被动态改动
            checkAllRegistered(snapshot)
            if (view.isComputingLayout || dispatchingBatch || drainingQueue) {
                awaitFrameEnd()
                continue
            }
            // 有延后的同步提交先落地，保证快照里的旧数据是最新的
            flushPending()
            if (released) return null
            attach(view)
            // attach 内补绑生命周期若发现宿主已 DESTROYED 会自动 release，此时不得再挂载 adapter 或计算 Diff
            if (released) return null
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
            if (view.isComputingLayout || dispatchingBatch || drainingQueue) {
                awaitFrameEnd()
                continue
            }
            // 计算期间可能有同步提交被延后：先落地，再判断先后
            flushPending()
            if (released) return
            if (captured.seq < latestRequestedSeq || landedSeq >= captured.seq) {
                RecyclerDslLog.d(
                    "submitAsync 丢弃过期结果: seq=${captured.seq}, latestRequested=$latestRequestedSeq, landed=$landedSeq"
                )
                return
            }
            runBatchAndDrain {
                applyListNow(captured.snapshot, captured.seq, result)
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

    /** 绑定视图树 LifecycleOwner：页面 ON_DESTROY 自动 release，避免页面销毁后实例仍挂在订阅或静态索引上 */
    private fun bindLifecycleIfNeeded(view: RecyclerView) {
        if (released) return
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle ?: return
        if (lifecycle === boundLifecycle) return
        lifecycleObserver?.let { boundLifecycle?.removeObserver(it) }
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            release()
            return
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                RecyclerDslLog.d("视图树生命周期 ON_DESTROY，自动 release 列表实例")
                release()
            }
        }
        boundLifecycle = lifecycle
        lifecycleObserver = observer
        lifecycle.addObserver(observer)
    }

    private fun postLifecycleBindRetry() {
        mainHandler.post {
            val view = viewRef.get() ?: return@post
            if (!released) bindLifecycleIfNeeded(view)
        }
    }

    /** 拿不到视图树生命周期时，退化为一个随视图 detach 自动取消的作用域（同一实例只创建一次并复用） */
    private fun detachScope(): CoroutineScope {
        fallbackScope?.let { if (it.isActive) return it }
        // 旧作用域已随上次 detach 取消时，先摘掉旧监听再挂新监听，避免反复 detach/attach 累积无效监听
        detachListener?.let { listener -> viewRef.get()?.removeOnAttachStateChangeListener(listener) }
        return CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
            fallbackScope = scope
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewDetachedFromWindow(v: View) = scope.cancel()
                override fun onViewAttachedToWindow(v: View) = Unit
            }
            detachListener = listener
            recyclerView.addOnAttachStateChangeListener(listener)
        }
    }
}

/**
 * 记录每个 RecyclerView 上当前的 DSL 实例，重复 setup 时用来释放旧实例。
 * 只在主线程访问（setup 和 release 都在主线程）。key 与 value 都用弱引用：
 * 若 value 强引用实例，实例内的业务闭包强持 Activity、Activity 再强持作为 key 的 RecyclerView，弱 key 会被反向拖住，条目永远无法回收。
 */
internal object ActiveDsl {
    private val active = WeakHashMap<RecyclerView, WeakReference<RecyclerDsl>>()

    fun release(recyclerView: RecyclerView) {
        active.remove(recyclerView)?.get()?.release()
    }

    fun register(recyclerView: RecyclerView, dsl: RecyclerDsl) {
        // 顺手清理 value 已被回收的空弱引用槽位，避免无意义的 Entry 壳子堆积
        val iterator = active.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.get() == null) iterator.remove()
        }
        val previous = active.put(recyclerView, WeakReference(dsl))?.get()
        if (previous != null && previous !== dsl) {
            previous.release()
        }
    }

    fun unregister(recyclerView: RecyclerView, dsl: RecyclerDsl) {
        if (active[recyclerView]?.get() === dsl) active.remove(recyclerView)
    }
}

/**
 * DSL 入口：在当前 RecyclerView 上搭建列表（必须在主线程调用）。
 * 同一个 RecyclerView 重复 setup 时会先释放旧实例；若本次 `block` 配置中途抛异常、宿主 LifecycleOwner 已销毁，
 * 或在 `block` 内触发了 `release()`，会自动回滚新实例已挂载的装饰器、adapter、订阅与监听后抛出异常，不留下半成品实例。
 */
fun RecyclerView.setup(block: RecyclerDsl.() -> Unit): RecyclerDsl {
    check(Looper.myLooper() == Looper.getMainLooper()) { "setup 必须在主线程调用" }
    ActiveDsl.release(this)
    val instance = RecyclerDsl(this)
    return try {
        // init 绑定视图树生命周期时若发现 LifecycleOwner 已是 DESTROYED 会自动 release，这里拒绝返回已释放实例
        check(!instance.released) { "宿主 LifecycleOwner 已销毁（DESTROYED），不能 setup RecyclerDsl" }
        instance.apply(block)
        // block 内也可能触发 ON_DESTROY 或手动 release；已释放实例不能注册进 ActiveDsl（否则后加装饰器无法移除）
        check(!instance.released) { "RecyclerDsl 在 setup 配置期间已 release（宿主生命周期已销毁或手动调用了 release）" }
        // 配置全部成功后再登记为当前有效实例，避免失败实例进入静态索引
        ActiveDsl.register(this, instance)
        instance
    } catch (t: Throwable) {
        // release 幂等且在主线程执行：移除已加装饰器、取消订阅、卸下本实例 adapter 并移除生命周期监听
        RecyclerDslLog.e("setup 失败，回滚已配置资源: ${t.javaClass.simpleName}: ${t.message}", t)
        runCatching { instance.release() }
            .onFailure { rollbackError -> RecyclerDslLog.e("setup 失败回滚 release 异常", rollbackError) }
        throw t
    }
}
