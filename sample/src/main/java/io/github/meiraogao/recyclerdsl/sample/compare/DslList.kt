package io.github.meiraogao.recyclerdsl.sample.compare

import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.RecyclerDsl
import io.github.meiraogao.recyclerdsl.sample.RowData
import io.github.meiraogao.recyclerdsl.sample.databinding.ItemRowBinding
import io.github.meiraogao.recyclerdsl.setup

/** RecyclerViewDsl 写法：同一个列表，布局、绑定、Diff 一次配好 */
fun RecyclerView.setupDsl(): RecyclerDsl = setup {
    layout { linear() }
    items {
        item<RowData, ItemRowBinding>(
            inflate = ItemRowBinding::inflate,
            key = { it.id }
        ) { data ->
            title.text = data.title
            subtitle.text = data.subtitle
        }
    }
}
