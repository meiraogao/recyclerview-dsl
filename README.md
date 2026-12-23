# recyclerview-dsl

用 DSL 快速搭建 RecyclerView：布局、列表项绑定、Diff 增量刷新、payload 局部刷新、多类型列表。

| 项目 | 值 |
| --- | --- |
| 包名 | `io.github.meiraogao.recyclerdsl` |
| minSdk / compileSdk | 21 / 34 |
| Kotlin / AGP / JDK | 1.9.24 / 8.5.2 / 17 |
| 分发方式 | JitPack |
| 许可证 | Apache-2.0 |

## 特性

- 四个配置区：`layout` / `items` / `diff` / `events`，最后用 `submit` / `submitAsync` / `observe` 提交数据
- 两种绑定方式：`item`（ViewBinding，尾随 lambda 里直接用控件）、`binder`（自定义 `ItemBinder`，可以自己创建视图）
- 多类型列表：一个数据类型一个绑定器，未注册的类型在 `submit` 时直接报错，异常信息带类名和已注册类型
- 内置 DiffUtil：`key` / `keyOf` / `BaseData.diffKey` / 内容相等四层身份判断，不用手写 `DiffUtil.Callback`
- payload 局部刷新：把「会变化的一小部分」声明成 payload，Diff 时只渲染变化的部分
- 后台 Diff：`submitAsync` 和 `observe` 把 Diff 放到后台线程计算，算完回主线程落地；`observe` 的高频发射只保留最新值
- 间距装饰器：线性列表和网格各一个，反向布局下首尾边距自动换边
- 不使用反射：不依赖 `kotlin-reflect`，AAR 不带混淆规则，业务方开 R8 不需要加 keep

## 安装

```groovy
// settings.gradle
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url 'https://jitpack.io' }
    }
}
```

```groovy
// app/build.gradle
dependencies {
    implementation 'com.github.meiraogao:recyclerview-dsl:1.0.1'
}
```

- 坐标是 `com.github.meiraogao:recyclerview-dsl:<tag>`，不带模块名：仓库里只有 `:library` 会发布产物，JitPack 会把它收敛成根坐标
- tag 必须和根 `build.gradle` 里的 `publishVersion` 一致（默认 `1.0.1`，可用 `-PpublishVersion=xxx` 覆盖）
- 构建状态以 <https://jitpack.io/#meiraogao/recyclerview-dsl> 为准
- 使用 `item` 需要在 app 里开启 ViewBinding：`android { buildFeatures { viewBinding true } }`

库会以 `api` 透出 RecyclerView 1.3.2、ViewBinding 和 kotlinx-coroutines-core；`Dispatchers.Main` 与视图树生命周期只在库内部使用。

## 快速开始

```kotlin
data class TextData(val id: Long, val title: String, val subtitle: String)
```

```kotlin
recyclerView.setup {
    layout {
        linear()
        spacing(space = 8.dp)
    }
    items {
        item<TextData, ItemTextBinding>(
            inflate = ItemTextBinding::inflate,
            key = { it.id }
        ) { data ->
            title.text = data.title
            subtitle.text = data.subtitle
        }
    }
    events {
        onItemClick { item, position -> }
    }
    submit(list)
}
```

数据不强制继承任何基类，`List<Any>` 里可以混放多种数据类型。

## API 一览

| 入口 | 说明 |
| --- | --- |
| `recyclerView.setup { }` | DSL 入口，返回 `RecyclerDsl` |
| `layout { linear(vertical = true) }` | 线性布局 |
| `layout { grid(spanCount) { position -> spanSize } }` | 网格布局，返回值是每个 item 占的列数 |
| `layout { staggered(spanCount, vertical = true) }` | 瀑布流 |
| `layout { manager(layoutManager) }` | 直接指定布局管理器 |
| `layout { reverse(enable) }` | 反向布局，对线性、网格、瀑布流都生效 |
| `layout { animator(animator) }` / `noAnimator()` | item 动画 |
| `layout { decoration(decoration) }` | 自定义分割线 |
| `layout { spacing(space, first, last) }` | 线性列表间距，item 之间留 `space`，首尾留 `first` / `last` |
| `layout { gridSpacing(horizontal, vertical) }` | 网格间距，相邻两列留 `horizontal`，相邻两行留 `vertical`，四周不留边距 |
| `items { item<D, VB>(inflate, key, payloads, onClick) { data -> } }` | ViewBinding 列表项 |
| `items { binder<D>(itemBinder) }` | 自定义绑定器 |
| `diff { sameItem { old, new -> } }` | 自定义「是否同一个 item」，优先级最高 |
| `diff { changes { old, new -> setOf(...) } }` | 自定义变化标记，交给自定义绑定器的 `onBind(holder, data, position, changes)` |
| `diff { detectMoves(false) }` | 关闭移动检测（默认开启） |
| `events { onItemClick { item, position -> } }` | 全局点击回调；数据类型自己的 `onClick` 消费后不再触发 |
| `events { onDataChange { items -> } }` | 每次 `submit` / `submitAsync` / `observe` 更新数据后回调 |
| `submit(list)` | 校验类型已注册，再走 DiffUtil 增量刷新；必须在主线程调用；RecyclerView 计算布局或滚动期间会延后到这一帧结束后落地 |
| `submitAsync(list)` | 挂起函数：Diff 在后台线程计算，算完回主线程落地；可以在任意线程调用；计算期间有更新的提交落地时丢弃这次结果 |
| `observe(flow, scope)` | 订阅 `Flow<List<Any>>`，默认用视图树的 `lifecycleScope`；每次发射等价于一次 `submitAsync`，高频发射只保留最新值 |
| `currentItems` | 最近一次提交的数据快照 |
| `release()` | 取消 `observe` 订阅、移除本实例加的装饰器、卸下 adapter；重复 `setup` 时自动调用 |

## 列表项绑定

### `item`：ViewBinding

```kotlin
items {
    item<TextData, ItemTextBinding>(
        inflate = ItemTextBinding::inflate,
        key = { it.id },
        onClick = { data -> }
    ) { data ->
        title.text = data.title
        subtitle.text = data.subtitle
    }
}
```

- `inflate` 传 ViewBinding 的 `inflate` 方法引用
- `key` 是身份标识；不传时依次回退到 `BaseData.diffKey` 和内容相等
- 尾随 lambda 是全量绑定，可以省略

### `binder`：自定义绑定器

需要自己创建视图、自己处理局部刷新时，实现 `ItemBinder`：

```kotlin
class BannerBinder : ItemBinder<BannerData, BannerBinder.Holder> {

    class Holder(val textView: TextView) : RecyclerView.ViewHolder(textView)

    override fun onCreate(inflater: LayoutInflater, parent: ViewGroup): Holder = ...

    override fun onBind(holder: Holder, data: BannerData, position: Int) {
        holder.textView.text = data.message
    }

    override fun keyOf(data: BannerData): Any? = data.id
}
```

```kotlin
items { binder(BannerBinder()) }
```

可选重写：`onBind(holder, data, position, changes)` 处理 `diff { changes { } }` 产出的变化标记，`onItemClick(data)` 做类型安全的点击并返回是否消费。

## payload 局部刷新

把「会变化的一小部分」声明成 payload，Diff 时比较新旧数据各自提取出的值，只有不相等的 payload 才会进入局部刷新：

```kotlin
item<TextData, ItemTextBinding>(
    inflate = ItemTextBinding::inflate,
    key = { it.id },
    payloads = listOf(
        payload(extract = { it.title }) { binding, title -> binding.title.text = title },
        payload(extract = { it.subtitle }) { binding, subtitle -> binding.subtitle.text = subtitle }
    )
)
```

- 声明了 payloads 时，全量绑定会渲染所有 payload（顺序是先执行 `bind`，再渲染 payload），局部绑定只渲染变化的 payload
- 局部刷新不执行 `bind`，所以会变的字段都要用 payload 覆盖，否则界面不会更新
- 提取结果必须正确实现 `equals`，`data class` 天然满足
- 提取结果可以为 `null`
- payload 按引用区分：同一个字段只声明一次，不要重复声明

## Diff 规则

「是否同一个 item」的优先级：`diff { sameItem }` > 绑定器的 `key` / `keyOf` / `BaseData.diffKey` > 内容相等。

- 类型不同一定不是同一个 item，走删除加插入
- 没有稳定标识时退化为内容相等：内容变了就当作换了一个 item
- 「内容是否相同」固定用 `equals`，不相等时才计算变化（payload + 自定义标记）

## Flow 驱动

```kotlin
val dataFlow = MutableStateFlow<List<Any>>(emptyList())

recyclerView.setup {
    items { ... }
    observe(dataFlow)
}
```

`observe` 的作用域默认取视图树的 `lifecycleScope`，拿不到时退化为一个随视图 detach 自动取消的作用域；也可以自己传 `scope`。每次发射都等价于一次 `submitAsync`：Diff 在后台线程计算，订阅做了 conflate，高频发射只保留最新值。

不用 Flow 时可以直接调用挂起函数：

```kotlin
lifecycleScope.launch { dsl.submitAsync(list) }
```

`submitAsync` 可以在任意线程调用。同一实例的多次调用串行执行；计算期间如果主线程又落地了更新的提交（`submit` 或更晚的 `submitAsync`），这次结果会被丢弃，以最新提交为准。

## 日志

错误日志（注册冲突、类型未注册、布局未设置）始终输出；调试日志默认关闭，`submit` 在部分业务里频率很高，需要排查时再打开：

```kotlin
RecyclerDslLog.debugEnabled = true
```

## 限制

- 同一个 RecyclerView 重复 `setup` 会先 `release` 旧实例（取消订阅、移除装饰器、卸下 adapter）；页面销毁时也可以手动 `release()`，释放后不能再 `submit` / `submitAsync` / `observe`
- 一个数据类型只能注册一个绑定器，重复注册抛 `IllegalStateException`
- `submit` 必须在主线程调用；`submitAsync` / `observe` 可以在任意线程调用
- `submitAsync` / `observe` 的 Diff 在后台线程计算：绑定器的 `key`、`diff { sameItem / changes }`、数据的 `equals` 和 payload 的 `extract` 都在后台线程执行，不要在这些回调里碰 UI；提交之后不要再改数据对象
- 库只处理列表本身，不含下拉刷新、加载更多、多选等业务能力
- AAR 不含资源

## 示例

```bash
./gradlew :sample:installDebug
```

示例 App 有两个页面：

- 列表页：多类型列表、payload 局部刷新、StateFlow 驱动
- 代码量对比页：同一个列表，传统 Adapter 写法和 DSL 写法并排展示，行数由构建任务从真实源码统计

## 许可证

[Apache License 2.0](LICENSE)
