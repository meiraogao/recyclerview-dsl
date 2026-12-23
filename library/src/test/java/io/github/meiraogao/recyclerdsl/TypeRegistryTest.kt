package io.github.meiraogao.recyclerdsl

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.items.ItemBinder
import io.github.meiraogao.recyclerdsl.items.TypeRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TypeRegistryTest {

    private val registry = TypeRegistry()

    private fun binder(): ItemBinder<Any, RecyclerView.ViewHolder> =
        object : ItemBinder<Any, RecyclerView.ViewHolder> {
            override fun onCreate(inflater: LayoutInflater, parent: ViewGroup) =
                object : RecyclerView.ViewHolder(View(parent.context)) {}

            override fun onBind(holder: RecyclerView.ViewHolder, data: Any, position: Int) = Unit
        }

    @Test
    fun `注册顺序决定 viewType`() {
        registry.register(TextData::class.java, binder())
        registry.register(HeaderData::class.java, binder())
        assertEquals(0, registry.viewTypeOf(TextData::class.java))
        assertEquals(1, registry.viewTypeOf(HeaderData::class.java))
    }

    @Test
    fun `新增类型不影响已有类型的 viewType`() {
        registry.register(TextData::class.java, binder())
        val before = registry.viewTypeOf(TextData::class.java)
        registry.register(HeaderData::class.java, binder())
        assertEquals(before, registry.viewTypeOf(TextData::class.java))
        assertEquals(1, registry.viewTypeOf(HeaderData::class.java))
    }

    @Test
    fun `未命中时沿父类链回退`() {
        registry.register(BaseData::class.java, binder())
        assertEquals(0, registry.viewTypeOf(TextData::class.java))
        assertTrue(registry.isRegistered(KeyedData::class.java))
    }

    @Test
    fun `精确匹配优先于父类回退`() {
        registry.register(BaseData::class.java, binder())
        registry.register(TextData::class.java, binder())
        assertEquals(1, registry.viewTypeOf(TextData::class.java))
        assertEquals(0, registry.viewTypeOf(HeaderData::class.java))
    }

    @Test
    fun `未注册时抛异常且信息里带已注册类型`() {
        registry.register(TextData::class.java, binder())
        val error = assertThrows(IllegalStateException::class.java) {
            registry.viewTypeOf(HeaderData::class.java)
        }
        assertTrue(error.message!!.contains(HeaderData::class.java.name))
        assertTrue(error.message!!.contains(TextData::class.java.name))
        assertFalse(registry.isRegistered(HeaderData::class.java))
    }

    @Test
    fun `重复注册同一数据类型抛异常`() {
        registry.register(TextData::class.java, binder())
        val error = assertThrows(IllegalStateException::class.java) {
            registry.register(TextData::class.java, binder())
        }
        assertTrue(error.message!!.contains("只能注册一次"))
    }

    @Test
    fun `viewType 越界时抛异常`() {
        registry.register(TextData::class.java, binder())
        assertThrows(IllegalStateException::class.java) { registry.binderAt(3) }
    }
}
