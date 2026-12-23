# Changelog

## 1.0.1

### 核心

- 新增 `submitAsync(list)`：Diff 在后台线程计算，算完回主线程落地；可以在任意线程调用，同一实例串行执行，计算期间有更新的提交落地时丢弃这次结果
- `observe` 改为在后台计算 Diff，并对订阅做 conflate：高频发射只保留最新值
- Diff 拆成「主线程拍快照 / 后台纯计算 / 主线程落地」三步，后台线程不再访问注册表
- 单元测试 45 个（Robolectric），新增异步提交、过期结果丢弃、布局期间延后、release 后不落地、后台线程计算、observe conflate 的用例

## 1.0.0

首个版本。

### 核心

- `RecyclerView.setup { }` DSL 入口，四个配置区：`layout` / `items` / `diff` / `events`
- `submit(list)` 校验类型已注册后走 DiffUtil 增量刷新；`observe(flow, scope)` 订阅 `Flow` 并切回主线程提交
- `submit` 在 RecyclerView 计算布局或滚动期间会记下最新数据，等这一帧结束后再落地（多次提交只保留最后一次），不再抛异常
- 同一个 RecyclerView 重复 `setup` 时自动 `release` 旧实例（取消订阅、移除装饰器、卸下 adapter），也可以手动 `release()`
- 多类型注册表 `TypeRegistry`：一个数据类型一个绑定器，viewType 按注册顺序固定，未命中时沿父类链回退

### 绑定

- `item<D, VB>`：ViewBinding 列表项，尾随 lambda 里直接用控件；只声明 payloads 时可以省略全量绑定
- `binder<D>`：自定义 `ItemBinder`，可选实现变化标记绑定和类型安全的点击
- `payload(extract, render)`：局部刷新载荷，全量绑定渲染全部，局部绑定只渲染变化的；提取结果可以为 `null`

### 布局

- `linear` / `grid` / `staggered` / `manager` / `reverse` / `animator` / `noAnimator` / `decoration`
- `spacing`：线性列表间距，首尾边距可单独设置
- `gridSpacing`：网格间距，按 spanIndex / spanSize 分摊，四周不留边距

### 其他

- `BaseData`：可选基类，用 `diffKey` 提供身份标识
- `RecyclerDslLog`：错误日志始终输出，调试日志由 `debugEnabled` 控制（默认关闭）
- 不使用反射，不依赖 `kotlin-reflect`，AAR 不带混淆规则
- 单元测试 38 个（Robolectric），覆盖注册表、payload、Diff 事件、点击分发、间距装饰、延后提交和 release
