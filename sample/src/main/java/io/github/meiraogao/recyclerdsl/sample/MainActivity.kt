package io.github.meiraogao.recyclerdsl.sample

import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import io.github.meiraogao.recyclerdsl.RecyclerDsl
import io.github.meiraogao.recyclerdsl.items.payload
import io.github.meiraogao.recyclerdsl.sample.compare.CompareActivity
import io.github.meiraogao.recyclerdsl.sample.databinding.ActivityMainBinding
import io.github.meiraogao.recyclerdsl.sample.databinding.ItemHeaderBinding
import io.github.meiraogao.recyclerdsl.sample.databinding.ItemTextBinding
import io.github.meiraogao.recyclerdsl.setup
import kotlinx.coroutines.flow.MutableStateFlow

private val Int.dp: Int
    get() = (this * Resources.getSystem().displayMetrics.density).toInt()

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // 用 StateFlow 驱动列表：observe 会自动订阅，每次发射等价于一次 submit
    private val dataFlow = MutableStateFlow<List<Any>>(initialData())
    private var nextId = 100L
    private var updateCount = 0
    private lateinit var dsl: RecyclerDsl

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dsl = binding.recyclerView.setup {
            layout {
                linear()
                spacing(space = 8.dp)
            }
            items {
                // 文本 item：声明 payload 后，全量绑定和局部刷新都由 payload 驱动，不需要再写 bind
                item<TextData, ItemTextBinding>(
                    inflate = ItemTextBinding::inflate,
                    key = { it.id },
                    payloads = listOf(
                        payload(extract = { it.title }) { item, title -> item.title.text = title },
                        payload(extract = { it.subtitle }) { item, subtitle -> item.subtitle.text = subtitle }
                    )
                )
                // 分组标题：身份标识来自 BaseData.diffKey，尾随 lambda 里直接用 ViewBinding 的控件
                item<HeaderData, ItemHeaderBinding>(inflate = ItemHeaderBinding::inflate) { data ->
                    headerTitle.text = data.title
                }
                // 横幅：自定义绑定器
                binder(BannerBinder())
            }
            events {
                onItemClick { item, position ->
                    Toast.makeText(
                        this@MainActivity,
                        "点击第 $position 项：${item.javaClass.simpleName}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                onDataChange { items -> binding.countText.text = "共 ${items.size} 项" }
            }
            observe(dataFlow)
        }

        binding.addButton.setOnClickListener {
            val id = nextId++
            dataFlow.value = dataFlow.value + TextData(id, "新增标题 $id", "新增副标题 $id")
        }

        binding.changeButton.setOnClickListener {
            val current = dataFlow.value
            val index = current.indexOfFirst { it is TextData }
            if (index < 0) return@setOnClickListener
            // 只改 title：Diff 只会产出 title 载荷，subtitle 不会重新渲染
            val old = current[index] as TextData
            updateCount++
            dataFlow.value = current.toMutableList().apply {
                this[index] = old.copy(title = "标题已修改 $updateCount")
            }
        }

        binding.removeButton.setOnClickListener {
            val current = dataFlow.value
            val index = current.indexOfLast { it is TextData }
            if (index < 0) return@setOnClickListener
            dataFlow.value = current.filterIndexed { i, _ -> i != index }
        }

        binding.compareButton.setOnClickListener {
            startActivity(Intent(this, CompareActivity::class.java))
        }
    }

    override fun onDestroy() {
        // 库在视图树生命周期 ON_DESTROY 时会自动 release，这里显式释放做双保险（release 幂等）
        if (::dsl.isInitialized) dsl.release()
        super.onDestroy()
    }

    private fun initialData(): List<Any> = listOf(
        HeaderData(1, "基础用法"),
        TextData(11, "标题 1", "副标题 1"),
        TextData(12, "标题 2", "副标题 2"),
        BannerData(13, "点「改标题」看局部刷新：只有标题会重新渲染"),
        HeaderData(2, "更多"),
        TextData(21, "标题 3", "副标题 3"),
        TextData(22, "标题 4", "副标题 4")
    )
}
