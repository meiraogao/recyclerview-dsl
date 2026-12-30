# Changelog

## 1.0.2

修复页面泄漏、并发与重入提交一致性、`setup` 失败残留与 RTL 间距问题，并收紧线程与生命周期契约。

### 修复

- 生命周期与内存安全：`ActiveDsl` 改为 key/value 双弱引用并自动清理失效槽位；能拿到视图树 `LifecycleOwner` 时在 `ON_DESTROY` 自动 `release`（含 `setup` 后才 attach 或后设置 `ViewTreeLifecycleOwner` 的补绑场景）；Sample 在 `onDestroy` 显式幂等 `release` 双保险
- 列表快照：`submit` / `submitAsync` 在调用入口立即 `toList()` 固化容器快照，提交后修改原可变列表不再影响本次落地或引发下一帧未注册类型异常
- 重入一致性：先更新 `currentItems` 与序号再派发 `notify`；`AdapterDataObserver` / `onDataChange` 内重入 `submit` 进入 FIFO 队列，当前批次派发完后按序落地且不递归触发 `onDataChange`
- 并发 `submitAsync`：请求序号在进入 Diff 锁之前于主线程分配，后发起的 `submit` / `submitAsync` 会让排队或计算中未落地的旧结果失效，只落地最新请求
- `setup` 原子性与释放保护：`setup` 成功后才登记到 `ActiveDsl`，失败或宿主已销毁 / 块内 `release()` 时完整回滚装饰器、adapter、订阅与监听；`release()` 后禁止再调用 `layout` / `items` / `diff` / `events` / `submit` / `observe`
- `observe` 异常隔离：单次发射失败（如未注册类型）默认输出带堆栈错误日志并跳过，不再导致主线程未捕获崩溃；新增 `events { onError { error -> ... } }` 在主线程回调异常（`onError` 自身异常也会兜底记日志）；协程 `CancellationException` 原样抛出，已释放实例的竞争异常不重复报错
- 间距 RTL 适配：`spacing` 与 `gridSpacing` 适配横向 RTL 与 `reverseLayout` 组合，`first` / `last` 跟随首尾 adapter item 外侧，网格外侧不留多余边距

### 行为与兼容性变化

- 线程约束收紧：`setup`、`submit`、`observe`、`release` 必须在主线程调用，非主线程抛 `IllegalStateException`；只有 `submitAsync` 可以在任意线程调用
- `observe` 的 conflate 明确为 Kotlin 标准语义：正在处理的本次发射会正常算完并落地，处理期间的高频发射合并为一个最新值随后处理（并发多次调用 `submitAsync` 则是「最新发起优先」，未落地的旧请求会被丢弃）
- `observe` 默认 `scope` 使用视图树 `lifecycleScope`（拿不到 `LifecycleOwner` 时才随 View detach 取消）；无论传什么 `scope`，`release()` 都会取消本次订阅
- `List` 容器快照为浅拷贝：提交后不可再修改列表内数据对象本身及其参与 `key` / `equals` / payload `extract` 的字段

### 测试

- 单元测试 72 个（Robolectric，8 个测试类）全部通过；library debug/release 与 sample Lint 0 Error / 0 Fatal
- Redmi Note 7（Android 10）外部 Maven 消费者 Debug / R8 Release instrumentation 与自检各 19/19 通过，RTL 几何与多轮横竖屏堆内存泄漏实测通过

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
