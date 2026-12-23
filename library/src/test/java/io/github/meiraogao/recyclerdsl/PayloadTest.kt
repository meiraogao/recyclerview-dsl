package io.github.meiraogao.recyclerdsl

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import io.github.meiraogao.recyclerdsl.items.payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PayloadTest {

    private lateinit var recyclerView: RecyclerView

    @Before
    fun setUp() {
        recyclerView = RecyclerView(ApplicationProvider.getApplicationContext())
    }

    private fun layoutRecyclerView() {
        val spec = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        recyclerView.measure(spec, spec)
        recyclerView.layout(0, 0, 1000, 1000)
    }

    @Test
    fun `payload 按擦除后的类型取值与渲染`() {
        val rendered = mutableListOf<String>()
        val spec = payload<TextData, TestBinding, String>(
            extract = { it.title },
            render = { _, title -> rendered += title }
        )
        assertEquals("a", spec.valueOf(TextData(1, "a")))
        spec.renderInto(TestBinding(View(recyclerView.context)), TextData(1, "a"))
        assertEquals(listOf("a"), rendered)
    }

    @Test
    fun `提取结果参与相等比较`() {
        val title = payload<TextData, TestBinding, String>(extract = { it.title }, render = { _, _ -> })
        val same = payload<TextData, TestBinding, String>(extract = { it.title }, render = { _, _ -> })
        // payload 本身按引用区分（两个声明是两个载荷），提取出的值按 equals 比较
        assertNotEquals(title, same)
        assertEquals(title.valueOf(TextData(1, "a")), same.valueOf(TextData(2, "a")))
        assertNotEquals(title.valueOf(TextData(1, "a")), same.valueOf(TextData(2, "b")))
    }

    @Test
    fun `全量绑定渲染所有 payload`() {
        val rendered = mutableListOf<String>()
        recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    payloads = listOf(
                        payload(extract = { it.title }) { _, title -> rendered += "title:$title" },
                        payload(extract = { it.subtitle }) { _, subtitle -> rendered += "subtitle:$subtitle" }
                    )
                )
            }
        }.submit(listOf(TextData(1, "a", "x")))
        layoutRecyclerView()
        assertEquals(listOf("title:a", "subtitle:x"), rendered)
    }

    @Test
    fun `局部刷新只渲染变化的 payload`() {
        val rendered = mutableListOf<String>()
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id },
                    payloads = listOf(
                        payload(extract = { it.title }) { _, title -> rendered += "title:$title" },
                        payload(extract = { it.subtitle }) { _, subtitle -> rendered += "subtitle:$subtitle" }
                    )
                ) { data -> rendered += "full:${data.title}" }
            }
        }
        dsl.submit(listOf(TextData(1, "a", "x")))
        layoutRecyclerView()
        assertEquals(listOf("full:a", "title:a", "subtitle:x"), rendered)

        // 只改 title：Diff 只产出 title 载荷，subtitle 不重新渲染，也不走全量绑定
        rendered.clear()
        dsl.submit(listOf(TextData(1, "b", "x")))
        layoutRecyclerView()
        assertEquals(listOf("title:b"), rendered)
    }

    @Test
    fun `内容没有变化时不重新绑定`() {
        val rendered = mutableListOf<String>()
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id },
                    payloads = listOf(payload(extract = { it.title }) { _, title -> rendered += title })
                )
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        layoutRecyclerView()
        rendered.clear()

        dsl.submit(listOf(TextData(1, "a")))
        layoutRecyclerView()
        assertEquals(emptyList<String>(), rendered)
    }

    @Test
    fun `提取结果可以为 null`() {
        val rendered = mutableListOf<String?>()
        val spec = payload<TextData, TestBinding, String?>(
            extract = { it.subtitle.ifEmpty { null } },
            render = { _, subtitle -> rendered += subtitle }
        )
        assertNull(spec.valueOf(TextData(1, "a")))
        spec.renderInto(TestBinding(View(recyclerView.context)), TextData(1, "a"))
        assertEquals(listOf<String?>(null), rendered)
    }

    @Test
    fun `提取结果从 null 变成有值时触发局部刷新`() {
        val rendered = mutableListOf<String?>()
        val dsl = recyclerView.setup {
            items {
                item<TextData, TestBinding>(
                    inflate = { _, parent, _ -> TestBinding(View(parent.context)) },
                    key = { it.id },
                    payloads = listOf(payload(extract = { it.subtitle.ifEmpty { null } }) { _, subtitle -> rendered += subtitle })
                )
            }
        }
        dsl.submit(listOf(TextData(1, "a")))
        layoutRecyclerView()
        rendered.clear()

        dsl.submit(listOf(TextData(1, "a", "x")))
        layoutRecyclerView()
        assertEquals(listOf<String?>("x"), rendered)
    }
}
