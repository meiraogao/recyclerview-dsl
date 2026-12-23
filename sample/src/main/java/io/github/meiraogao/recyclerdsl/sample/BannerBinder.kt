package io.github.meiraogao.recyclerdsl.sample

import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import io.github.meiraogao.recyclerdsl.items.ItemBinder

/**
 * 横幅绑定器：演示不用 ViewBinding、自己创建视图的自定义绑定器。
 *
 * 需要自己负责的只有三件事：创建 ViewHolder、全量绑定、提供身份标识（keyOf）。
 */
class BannerBinder : ItemBinder<BannerData, BannerBinder.Holder> {

    class Holder(val textView: TextView) : RecyclerView.ViewHolder(textView)

    override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): Holder {
        val density = parent.context.resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val textView = TextView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(0xFFE3F2FD.toInt())
            setTextColor(0xFF0D47A1.toInt())
            gravity = Gravity.CENTER
        }
        return Holder(textView)
    }

    override fun onBind(holder: Holder, data: BannerData, position: Int) {
        holder.textView.text = data.message
    }

    override fun keyOf(data: BannerData): Any? = data.id
}
