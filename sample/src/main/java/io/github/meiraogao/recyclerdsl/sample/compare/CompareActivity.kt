package io.github.meiraogao.recyclerdsl.sample.compare

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import io.github.meiraogao.recyclerdsl.RecyclerDsl
import io.github.meiraogao.recyclerdsl.sample.RowData
import io.github.meiraogao.recyclerdsl.sample.databinding.ActivityCompareBinding
import kotlin.math.max

/**
 * 代码量对比页：同一个列表，上面是传统写法，下面是 RecyclerViewDsl 写法。
 *
 * 页面上的源码和行数都来自真实参与编译的文件（由 generateCompareSources 任务生成），不是手写文案。
 */
class CompareActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCompareBinding
    private lateinit var traditionalAdapter: TraditionalAdapter
    private lateinit var dsl: RecyclerDsl
    private var rows: List<RowData> = initialRows()
    private var refreshCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCompareBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 源码用等宽字体展示，行数取自构建任务的统计结果
        binding.traditionalCode.apply {
            typeface = Typeface.MONOSPACE
            text = CompareSources.TRADITIONAL_CODE
        }
        binding.dslCode.apply {
            typeface = Typeface.MONOSPACE
            text = CompareSources.DSL_CODE
        }
        binding.traditionalLabel.text = "传统写法 · ${CompareSources.TRADITIONAL_LINES} 行"
        binding.dslLabel.text = "RecyclerViewDsl · ${CompareSources.DSL_LINES} 行"

        // 条形长度按行数等比分配，两根条放在同一个刻度下
        val maxLines = max(CompareSources.TRADITIONAL_LINES, CompareSources.DSL_LINES)
        binding.traditionalBar.setWeight(CompareSources.TRADITIONAL_LINES.toFloat())
        binding.traditionalBarSpacer.setWeight((maxLines - CompareSources.TRADITIONAL_LINES).toFloat())
        binding.dslBar.setWeight(CompareSources.DSL_LINES.toFloat())
        binding.dslBarSpacer.setWeight((maxLines - CompareSources.DSL_LINES).toFloat())

        // 两个列表渲染同一份数据
        traditionalAdapter = binding.traditionalList.setupTraditional()
        dsl = binding.dslList.setupDsl()
        render(rows)

        binding.refreshButton.setOnClickListener {
            refreshCount++
            // 只改第一条的标题：两种写法都走 DiffUtil，不会整表重建
            rows = rows.mapIndexed { index, row ->
                if (index == 0) row.copy(title = "标题已刷新 $refreshCount") else row
            }
            render(rows)
        }
    }

    private fun render(rows: List<RowData>) {
        traditionalAdapter.submit(rows)
        dsl.submit(rows)
    }

    override fun onDestroy() {
        // 生命周期 ON_DESTROY 已会自动 release，这里提前显式释放（幂等）确保 adapter 立即解绑
        if (::dsl.isInitialized) dsl.release()
        super.onDestroy()
    }

    private fun initialRows(): List<RowData> = (1..8).map { RowData(it.toLong(), "标题 $it", "副标题 $it") }

    private fun View.setWeight(weight: Float) {
        layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { this.weight = weight }
    }
}
