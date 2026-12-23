package io.github.meiraogao.recyclerdsl

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import io.github.meiraogao.recyclerdsl.items.ItemBinder
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/** 测试用 ViewBinding：不需要 AGP 生成的类，inflate 由调用方传入的 lambda 提供 */
class TestBinding(private val rootView: View) : ViewBinding {
    override fun getRoot(): View = rootView
}

data class TextData(val id: Long, val title: String, val subtitle: String = "") : BaseData()

data class HeaderData(val id: Long, val title: String) : BaseData()

/** 用 diffKey 提供身份标识的数据 */
data class KeyedData(override val diffKey: Any, val title: String) : BaseData()

/** 记录绑定与点击过程的自定义绑定器 */
class RecordingBinder(
    private val log: MutableList<String>,
    private val key: ((HeaderData) -> Any?)? = null,
    private val consumeClick: Boolean = false
) : ItemBinder<HeaderData, RecyclerView.ViewHolder> {

    override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(View(parent.context)) {}

    override fun onBind(holder: RecyclerView.ViewHolder, data: HeaderData, position: Int) {
        log += "bind:${data.title}"
    }

    override fun onBind(holder: RecyclerView.ViewHolder, data: HeaderData, position: Int, changes: Set<Any>) {
        log += "partial:${data.title}:${changes.joinToString(",")}"
    }

    override fun keyOf(data: HeaderData): Any? = key?.invoke(data)

    override fun onItemClick(data: HeaderData): Boolean {
        log += "click:${data.title}"
        return consumeClick
    }
}

/** 固定高度的测试 item 视图，用于断言装饰器偏移 */
fun fixedHeightView(parent: ViewGroup, height: Int): View =
    View(parent.context).apply {
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
    }

/**
 * 手动调度的协程调度器：任务先排队，由测试决定什么时候执行，
 * 用来断言「Diff 算完之前界面不动、算完才落地」。
 */
class ManualDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()

    val hasPending: Boolean get() = synchronized(queue) { queue.isNotEmpty() }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(queue) { queue.addLast(block) }
    }

    /** 依次执行队列里的任务，执行期间新排进来的任务也会执行；[limit] 只用来防止死循环 */
    fun runAll(limit: Int = 20) {
        repeat(limit) {
            val next = synchronized(queue) { queue.removeFirstOrNull() } ?: return
            next.run()
        }
    }
}
