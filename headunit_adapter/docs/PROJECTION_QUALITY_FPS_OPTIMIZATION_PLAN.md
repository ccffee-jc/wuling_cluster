# 车机端投屏画质与帧率优化方案（纯 Android 端改造）

> 适用范围：`headunit_adapter/android`（`core-renderer` / `core-protocol` / `app`），支持 F510S、F510C、F410S、EQ100 全车型。  
> 约束前提：**仅修改 Android 车机端代码，不改动仪表端程序与通信协议**，通过常规 APK 升级即可生效。

---

## 1. 背景与优化目标

当前车机端全屏投屏链路存在两个集中影响观感与流畅度的瓶颈：

1. **画质问题（部分图片、文字周围模糊一圈）**：
   - 只要画面存在任意一个受 `PriorityRegions` 保护的活跃灯位/告警，`FrameEncoder` 就会走全 1 量化表（`DQT = 1`）的 `priority_jpeg.cpp`。虽然灯位本身为 Q100，但普通文字、图片、车速与卡片所在的非保护区被预先量化再还原编码，导致单帧 Q78 体积膨胀至 **96~112 KB**。
   - `ReceiverPacing` 要求自动模式单帧 `<= 64 KB` 才允许从 Q78 升至 Q95，导致高画质升级几乎永久锁死，非保护区文字与图标长期停留在 Q66~Q78 的 8x8 DCT 振铃区，呈现“周围模糊一圈”。
   - `nv21.h` 全程启用 `protectColorEdges`，在彩色笔画边缘将色度向中性灰最多衰减 50%，叠加低 Q 振铃后更显发灰发虚。
2. **帧率问题（难以达到 30 fps）**：
   - `priority_jpeg.cpp` 为纯标量 C++ 实现（无 NEON/SIMD），且只要 `mask != null` 就会彻底绕过 `RestartEncoder` 分段复用；同时正式构建（`-PclusterJpeg=restart`）未编入 `turbo_encoder.cpp`，非 F510S 车型或回退路径直接跌落到老旧的 Android `YuvImage`。
   - `ClusterCompositorEngine` 在等待上一帧 `MSG_ACK` 时完全挂起（Stop-and-Wait），导致车机渲染编码耗时与链路/接收端处理耗时完全串行相加。
   - `ReceiverPacing` 连续 3 帧 ACK `>= 40 ms` 即硬锁 20 fps，且恢复需连续 20 帧 `<= 32 ms`，极易长期锁死在低帧率档位；导航道路节拍硬编码为 100 ms（10 fps）。

### 量化目标

| 维度 | 当前基线（实测/代码现状） | 优化后目标 |
| --- | --- | --- |
| 全屏非保护区画质 | 长期锁在 Q78（甚至 Q66~Q73），文字/图标周围明显振铃晕圈 | **动态 Q88~Q90 + 静止 200 ms 自动补发 Q95 精修帧**，文字/图标边缘干净无明显晕圈 |
| 单帧 JPEG 体积（1280x480） | `priority_jpeg` Q78 约 96~112 KB（峰值 150+ KB） | `libjpeg-turbo` Q90 约 **71~77 KB**（下降 ~28%）；静止精修 Q95 约 102~107 KB |
| 单帧编码耗时 | 纯标量 `priority_jpeg`（桌面实测 3.38 ms，车机约 10~30 ms） | NEON `libjpeg-turbo`（桌面实测 **1.17 ms**，单帧 CPU **-65%+**）；F510S 局部变化 `< 1.5 ms` |
| 实车动态帧率 | 通常 15~22 fps，易被 `ReceiverPacing` 锁在 20 fps | **稳定 25~30 fps**（受接收端物理节拍上限约束下尽可能贴近 30 fps） |
| 额外资源开销 | — | 新增线程 **0**，新增常驻内存 **< 0.5 MB**，新增 GC **0**，常规主题 CPU 基本持平或更低 |

---

## 2. 本机基准实测数据（仓库真实 1280x480 仪表截图）

对仓库内 `docs/previews/default_theme_day.png` 与 `default_theme_night.png`（1280x480）实测对比：

| 编码后端与质量 | 日间图体积 | 夜间图体积 | 单帧编码耗时（x86_64 `-O2`） | 说明 |
| --- | ---: | ---: | ---: | --- |
| 现状 `priority_jpeg` Q78（160 块） | 99.4 KB | 107.8 KB | `3.38 ms` | 纯标量无 SIMD，永久超 `64 KB` 锁死画质 |
| `libjpeg-turbo` 4:2:0 Q78 (`opt=0`) | 50.0 KB | 54.3 KB | `1.07 ms` | — |
| **`libjpeg-turbo` 4:2:0 Q90 (`opt=0`)** | **71.3 KB** | **77.1 KB** | **`1.17 ms`** | **推荐动态档：体积比现状小 28%，速度 2.9x** |
| **`libjpeg-turbo` 4:2:0 Q92 (`opt=0`)** | **78.2 KB** | **84.0 KB** | **`1.21 ms`** | **推荐高画质档：体积仍比现状小 22%** |
| **`libjpeg-turbo` 4:2:0 Q95 (`opt=0`)** | **101.7 KB** | **107.4 KB** | **`1.30 ms`** | **推荐静止精修档：近无损，仅静止补发 1 帧** |
| `libjpeg-turbo` 4:2:0 Q90 (`opt=1`) | 67.6 KB | 73.1 KB | `2.48 ms` | CPU 翻倍仅省 ~4 KB（5%），**明确不开启** |

---

## 3. 优化后链路架构总览

改造前，车机端“画图 + 转 YUV + 编码”与“发送 + 等待 ACK”严格串行；改造后，复用了 `LatestFrameWriter` 已有的双 384 KB 发送槽，实现 **单在途发送 + 后台双槽预编流水线（Render-Ahead Pipeline）**，并将编码器统一切换至 `libjpeg-turbo`（NEON 加速）+ 动静分离画质策略：

```mermaid
flowchart LR
    subgraph Comp["ClusterCompositor 合成线程"]
        A["按需局部/整帧 Canvas 绘制"] --> B["JNI RGBA 转 YUV (弱化/可关边缘降饱和)"]
        B --> C{"编码路径选择"}
        C -->|"F510S 且支持分段 & 局部变化"| D["RestartEncoder (libjpeg-turbo DRI=20)"]
        C -->|"全车型常规帧/整帧/精修帧"| E["TurboEncoder (libjpeg-turbo NEON, FASTDCT=0)"]
        D --> F["质量决策: 动态 Q88~Q90 / 静止 200ms 补发 Q95"]
        E --> F
    end

    subgraph Queue["LatestFrameWriter (既有双 384KB 缓冲槽)"]
        S0["Slot A: 在途发送并等待 ACK"]
        S1["Slot B: 预编最新一帧 (满则限流/关键信号覆写)"]
    end

    subgraph Net["ClusterFrameWriter 发送线程 + TCP 10010"]
        W["in-flight = 1 严格逐帧确认发送"]
    end

    F -->|"in-flight 期间提前写入备用槽"| S1
    S1 -->|"上一帧 ACK 返回瞬间 0ms 接力"| S0
    S0 --> W
    W -->|"MSG_ACK 驱动滑窗 Pacing"| Comp
```

---

## 4. 模块级详细改造设计

### 4.1 编码器路径重构：统一接入 `libjpeg-turbo`，默认停用 `priority_jpeg`

**目标**：消除全 1 量化表带来的码流翻倍、纯标量高耗时及绕过 `RestartEncoder` 的问题，同时让 F510C / F410S / EQ100 与 F510S 的全帧路径全部使用已链接的 `libjpeg-turbo 3.1.3`（不再跌回系统 `YuvImage`）。

1. **构建配置（`headunit_adapter/android/core-renderer/src/main/cpp/CMakeLists.txt`）**：
   - 当 `CLUSTER_JPEG STREQUAL "restart"` 时，**同时编入 `turbo_encoder.cpp`**（不再与 `restart_encoder.cpp` 互斥）：
     ```cmake
     if(CLUSTER_JPEG MATCHES "^(restart|rgba|yuv)$")
         target_sources(cluster_yuv PRIVATE turbo_encoder.cpp)
         if(CLUSTER_JPEG STREQUAL "restart")
             target_sources(cluster_yuv PRIVATE restart_encoder.cpp restart_jni.cpp)
             target_compile_definitions(cluster_yuv PRIVATE CLUSTER_RESTART=1)
         endif()
         ...
     endif()
     ```
   - `libturbojpeg.a` 原本就已静态链接进 `libcluster_yuv.so`，此改动**几乎不增加 APK 体积**。

2. **编码参数调优（`turbo_encoder.cpp` & `restart_encoder.cpp`）**：
   - 将 `TJPARAM_FASTDCT` 从 `1` 改为 `0`（精确整数 DCT，减少高亮/纯色文字周围的高频量化振铃）。
   - 保持 `TJPARAM_OPTIMIZE` 为 `0`（默认关闭霍夫曼优化），避免编码 CPU 翻倍。
   - `turbo_encoder.cpp` 增加与 `FrameEncoder` 一致的 `maxBytesExclusive` 容量上限校验，防止输出越界。

3. **编码路由重构（`FrameEncoder.kt`）**：
   - **默认关闭 `priority_jpeg` 路由**（可保留 `priorityEncodeEnabled = false` 调试/实验开关，默认不走 `encodePriority`；保留底层代码便于后续按需对照或彻底清理）。
   - 新路由顺序（`FULL_THEME` 1280x480）：
     1. **路径 1（`RestartEncoder`）**：满足 `restartAvailable && allowRestart && (probe || rectCount > 0)` 时优先使用分段复用（因为不再被 `mask != null` 拦截，F510S 行车时可真正发挥增量段编码收益）。
     2. **路径 2（`encodeTurbo`）**：当 `RestartEncoder` 不适用（非 F510S、整帧重绘、变化段 > 60、非全屏模式、或分段失败）且 `jpegMode >= 1` 时，直接调用 `NativeYuvConverter.encodeTurbo(...)` 使用 `libjpeg-turbo` NEON 编码。
     3. **路径 3（`YuvImage` 兜底）**：仅在 `jpegMode == 0`（如 x86_64 模拟器或 `-PclusterJpeg=android` 调试包）或 `encodeTurbo` 异常返回 `<= 0` 时作为兜底。

---

### 4.2 动静分离双档画质（Dynamic Q88~Q90 + Still Q95 精修）

**目标**：动态时保证单帧体积控制在 ~70~80 KB（兼顾清晰度与传输速度），画面停止变化后自动补发 1 帧 Q95 精修，消除文字与图标周围模糊圈。

1. **质量常量调整（`ReceiverPacing.kt` & `JpegBudgetController.kt`）**：
   - 将自动模式默认动态基础质量 `BASE_QUALITY` 从 `78` 提升至 **`88`**（或轻量 UI 场景 **`90`**）：
     - 自动模式 `tier 0`（流畅）：动态目标质量 **`90`**，静止精修目标质量 **`95`**；
     - 自动模式 `tier 1`（轻度拥塞）：动态目标质量 **`86`**，静止精修目标质量 **`92`**；
     - 自动模式 `tier 2`（中度拥塞）：动态目标质量 **`82`**，关闭静止精修；
     - 自动模式 `tier 3/4`（严重拥塞）：质量上限 **`78` / `72`**，关闭静止精修。
   - **移除卡死画质的 `MAX_BASE_BYTES = 64 * 1024` 门槛**：改用实际 ACK 耗时 + `MAX_DETAIL_BYTES = 160 * 1024` 联合判定是否允许静止精修。
   - 手动质量档位语义保持不变：用户手动设定具体 Q 值时，动态与静态均尊重用户设定的上限，不被自动精修强行超限。

2. **静止精修触发机制（`FrameSchedule.kt` & `ClusterCompositorEngine.kt`）**：
   - 新增静止精修状态：
     - 常量：`STILL_REFINE_DELAY_MS = 200L`（画面连续无像素更新达到 200 ms 后触发）。
     - 触发条件（全部满足）：
       1. `mode == FULL_THEME` 且非直通 JPEG；
       2. 无活跃视频壁纸（`!wallpaper.hasVideo`）且无外部视频层（`drawn.count == 0`）；
       3. 当前 `deliveredQuality < stillTargetQuality`（例如最近一次已确认发送的是 Q90，而静止目标为 Q95）；
       4. 链路健康（`pacing.allowsStillRefinement()` 且 `jpegBudgetController.currentConsecutiveFailures() == 0`）；
       5. 距离最近一次画面变化（`lastVisualChangeMs`）已过去 `>= STILL_REFINE_DELAY_MS`。
     - 行为：
       - 到期后唤醒合成线程，**不重画 Canvas、不重转 YUV**（直接复用 `FrameEncoder` 内已有最新完整 NV21/I420 缓冲！），仅用 `stillTargetQuality (Q95)` 执行一次 `encodeTurbo`（耗时 ~1.3 ms）并发送。
       - 该精修帧确认后，`deliveredQuality == 95`，不再重复触发，随后进入 0 fps + 1 Hz `PING` 静态保活。
       - 若 200 ms 倒计时期间发生任意画面变化，直接取消并重置计时，零浪费。

---

### 4.3 像素格式与边缘色度处理优化

**目标**：消除细彩色文字的发灰毛边，并减少每帧多余的内存拷贝与 NEON 指令开销。

1. **调整 `protectColorEdges`（`nv21.h` & `FrameEncoder.kt`）**：
   - 默认将 `FrameEncoder.kt#L106` 的 `protectColorEdges` 改为 **`false`**（或在设置/实验开关中提供选项；若保留轻量抑制，将 `nv21.h#L25` 与 `#L71` 的衰减上限从 `128`（50%）下调为 `32`（12.5%））。
   - 关闭后，细彩色文字与彩色图标不再因强制降饱和产生发灰过渡边，且 RGBA 转 YUV 的 NEON 转换速度可提升约 **15%~25%**。

2. **进阶零拷贝优化（强烈推荐一并实施）：缓存平面从交错 NV21 升级为 I420（Y / Cb / Cr 三平面）**：
   - 现状：`nv21.h` 先用 `vzip1_u8/vzip2_u8` 把 `cr`/`cb` 交错打包成 NV21 写入 `nv21[]`，紧接着 `turbo_encoder.cpp` 和 `restart_encoder.cpp` 又用 `splitVU`（`vld2q_u8`）把交错 `VU` 重新拆回 `cb[]`/`cr[]` 两个独立平面，平白多一次全屏色度读写与 `300 KB` 临时缓冲！
   - 改造：
     - 当 `jpegMode >= 1`（`libjpeg-turbo` / `restart` 可用）时，`FrameEncoder` 内部直接维护 I420 布局（`Y` 600 KB + `Cb` 150 KB + `Cr` 150 KB，总大小仍为 900 KB）。
     - `nv21.h` 提供 `convertI420` 模板，NEON 计算出 `cb`、`cr` 后直接 `vst1_u8` 写入各自平面（省去 `vzip`），`turbo_encoder.cpp` 与 `restart_encoder.cpp` 直接零拷贝传入 `planes = {y, cb, cr}` 给 `tj3CompressFromYUVPlanes8`。
     - 仅在 `YuvImage` 兜底路径时保留原 `convertNv21`。

---

### 4.4 Render-Ahead 双槽流水线（彻底消除等 ACK 期间的车机空转）

**目标**：在不破坏“逐帧确认（in-flight = 1）”与“关键信号实时性”的前提下，将车机端绘制+转码+编码与 USB 传输+接收端处理并行重叠。

#### 关键设计分析（复用现有组件，0 新增线程、0 新增内存槽）

核查现有代码发现，`LatestFrameWriter` 已经内置了两个 `384 KB` 缓冲槽（`buffers[0]`、`buffers[1]`），且 `VideoAckGate.acknowledge()` 在唤醒前已先清零 `pending = null`。当前被锁死纯串行的原因仅在于两处硬阻塞判断（`ClusterCompositorEngine.kt#L905` 与 `#L1728`）将“正在发送/等 ACK”和“备用槽已满”混为一谈。

#### 具体状态机改造

1. **`LatestFrameWriter.kt` 拆分状态属性**：
   - 将原 `val busy: Boolean` 拆分为两个语义清晰的只读属性：
     - `val inFlight: Boolean`：`writing || completed != null`（是否有一帧正在发送或等待 ACK）；
     - `val hasPending: Boolean`：`pending != null`（备用槽里是否已经预编好下一帧等待接力）；
     - 保留 `val busy get() = inFlight || hasPending` 兼容旧调用点。
   - **缓冲所有权与线程安全证明**：
     - 仅 `ClusterCompositor` 线程调用 `offer()` 写入 `buffers[nextSlot]`，并在 `pollWhenSent()` 返回后同步消费 `done.bytes`；
     - 当帧 N 被 `take()` 取出后，`nextSlot` 立即翻转为 `1 - slot_N`，帧 N 的整个发送与等 ACK 周期始终只读 `buffers[slot_N]`；
     - 因此在 `inFlight == true` 期间，`ClusterCompositor` 向 `buffers[1 - slot_N]` 预编帧 N+1（甚至因关键信号变化覆写帧 N+2）完全不会触碰 `buffers[slot_N]`；
     - 帧 N 的 ACK 到达并经 `collectWrite()` 完成 `completeFrame()` 拷贝与 `pollWhenSent()` 清空 `completed` 后，`ready.signal()` 立刻唤醒 `ClusterFrameWriter` 从 `buffers[1 - slot_N]` 取出帧 N+1 直接发出，实现 **0 ms 交接**。

2. **`ClusterCompositorEngine.kt` 放开双槽预编 + 防废编节流**：
   - 将 `submitted: FrameTicket?` 拆分为：
     - `inFlightTicket: FrameTicket?`（当前正在发送/等 ACK 的票据）；
     - `stagedTicket: FrameTicket?`（已预编放入备用槽的票据）；
     - 在 `collectWrite()` 中：当 `inFlightTicket` 确认完成时，若 `stagedTicket != null`，`latest = false`（仅更新 `deliveredJpeg` 与 `pacing.confirmed`，不清空 `delivery.pending`，待 `stagedTicket` 发出后再结单），随后自动把 `inFlightTicket = stagedTicket; stagedTicket = null`。
   - **解除 L905 / L1728 的全停工限制，替换为单槽节流护栏**：
     - 当 `inFlight == true && !hasPending`：**允许**合成线程立即渲染并编码下一帧写入备用槽（实现流水线重叠）；
     - 当 `inFlight == true && hasPending`（备用槽已有预编帧等待发）：
       - **默认暂停合成**（返回 `Long.MAX_VALUE` 等待 ACK 唤醒），**杜绝在慢链路上反复重编覆写同一备用槽浪费 CPU**；
       - **唯一例外（安全实时性优先）**：若检测到 `CriticalFrames` 关键状态跳变（转向灯、故障灯、挡位、倒车/门盖告警等）或 `reset`，允许重画并调用 `offer()` 覆盖备用槽，确保 ACK 一回来立刻发出最新安全画面。
   - **发前二次校验（已存在，保留并强化）**：
     - `writeLatest()` 在备用槽真正准备写入 TCP 前，已逐项复核 `outputEpoch`、`page`、`CriticalFrames.current(...)`、`sessionReady`。若预编帧在等待期间因关键状态过期被判 `STALE`，立即丢弃并唤醒合成线程重画最新帧。
   - **去重校验保护**：
     - `deliveredJpeg.matches(...)` 仅在 `!inFlight` 时允许跳过重复帧（避免误把尚未确认成功的在途帧当作基准）；`inFlight` 期间如果上一帧最终 `FAILED`，`collectWrite()` 会调用 `invalidateOutput()` 一并取消备用槽并触发完整重绘。

---

### 4.5 `ReceiverPacing` 与 `AdaptiveRenderLoad` 节奏策略重调

**目标**：避免正常抖动触发误降档，解除人为低帧率锁死。

1. **`ReceiverPacing.kt` 滑窗化改造**：
   - 保留最近 `12~16` 帧的 ACK 耗时环形数组，以 **P75（或中位数）** 替代单帧硬阈值判断拥塞，过滤偶发单帧抖动。
   - 调整档位表（更细粒度、更合理阈值）：

| Tier | 触发降档条件（滑窗 P75 连续 2 次超线） | 恢复升档条件（滑窗 P75 连续 8 帧达标） | FPS 上限 | 自动动态质量 | 允许静止 Q95 |
| :---: | --- | --- | :---: | :---: | :---: |
| 0 | — | — | **30** | **90** | 是（Q95） |
| 1 | `P75 >= 48 ms` | `P75 <= 38 ms` | **25** | **86** | 是（Q92） |
| 2 | `P75 >= 68 ms` | `P75 <= 52 ms` | **20** | **82** | 否 |
| 3 | `P75 >= 100 ms` | `P75 <= 75 ms` | **15** | **78** | 否 |
| 4 | `P75 >= 160 ms` | `P75 <= 115 ms` | **10** | **72** | 否 |

   - 相比旧表（`40 ms` 连续 3 帧直接腰斩到 20 fps，且 20 帧 `<= 32 ms` 才能恢复），新表彻底消除“一抖就锁 20 fps 再也回不来”的问题。

2. **放宽硬编码低频节拍**：
   - `ClusterCompositorEngine.kt#L1938`：官方导航道路动画 `NAV_ROAD_TICK_INTERVAL_MS` 从 `100L`（10 fps）调整为 **`50L`（20 fps）** 或 **`33L`（30 fps，随 `load.tier` 阶梯降为 50 ms / 100 ms）**；
   - `AdaptiveRenderLoad.kt`：
     - `roadMs` 从 `(100, 125, 200)` 调整为 `(50, 80, 125)`（或 `(33, 66, 125)`）；
     - `motionMs` 维持 `(33, 50, 100)`；
     - `wallpaperFps` 在 `tier == 0` 跟随 `ceiling`（最高 30 fps），`tier == 1` 从 `10` 放宽至 `15`。

---

### 4.6 诊断观测与回滚开关

为便于实车灰度验证与 A/B 对比，在「设置 → 连接诊断」与 `Performance.kt` 中补充轻量观测字段（仅整型计数，无额外分配）：

- **当前编码路径标识**：`TURBO` / `RESTART` / `ANDROID` / `PRIORITY`；
- **当前画质阶段**：`动态 Q90` / `静止精修 Q95`；
- **流水线指标**：`preEncodedFrames`（预编命中数）、`preEncodeOverwrites`（因关键信号覆写数）、`avgEncodeMs`、`avgDrawMs`、`ackP75Ms`；
- 保留编码策略内部开关（如 `enablePriorityJpeg = false`、`enableStillRefine = true`、`enableRenderAhead = true`），便于通过 Debug 广播或构建开关秒级 A/B 对比与回滚。

---

## 5. 负载与资源影响评估

| 资源维度 | 变化评估 | 依据与护栏 |
| --- | --- | --- |
| **车机编码 CPU** | **大幅下降（单帧 -65%~80%，每秒总计 -40%~50%）** | NEON `libjpeg-turbo` 取代纯标量 `priority_jpeg`，且恢复 F510S `RestartEncoder` 分段复用 |
| **车机绘制 CPU** | 常规局部动态基本持平（`-10% ~ +5%` 单核）；全屏视频/壁纸约 **`+10% ~ +25%` 单核** | 来自实际产出帧率从 15~22 fps 提升到 25~30 fps；单槽节流避免无效预编；85% CPU 保护线仍生效 |
| **车机常驻内存** | **< 0.5 MB**（采用 I420 零拷贝后约 **0.15 MB**） | 复用 `LatestFrameWriter` 原有 2 x 384 KB 槽与 `FrameEncoder` 既有缓冲 |
| **Java GC 压力** | **0 新增** | 全链路无新增逐帧堆对象分配 |
| **新增线程** | **0** | 复用既有 `ClusterCompositor` + `ClusterFrameWriter` |
| **USB/TCP 带宽** | 同帧率下 **-28%**；满帧 28 fps 时约 `2.15 MB/s`（相对现状 ~1.94 MB/s 仅 +10%） | 远低于 USB 2.0 CDC-NCM 实际带宽上限 |
| **静态空闲负载** | **0 变化** | 静止 200 ms 补发 1 帧 Q95 后立即回归 0 fps + 1 Hz `PING` |

---

## 6. 分步实施清单

建议按以下 4 个可独立提交、可独立验证的 PR / 阶段推进：

### Step 1：编入 `turbo_encoder.cpp` 并默认切换 `libjpeg-turbo` + 调优 `protectColorEdges`
- 修改文件：
  - `headunit_adapter/android/core-renderer/src/main/cpp/CMakeLists.txt`
  - `headunit_adapter/android/core-renderer/src/main/cpp/turbo_encoder.cpp`
  - `headunit_adapter/android/core-renderer/src/main/cpp/restart_encoder.cpp`
  - `headunit_adapter/android/core-renderer/src/main/cpp/nv21.h`（及 `native_yuv_encoder.cpp`，可选同步落地 I420 零拷贝）
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/FrameEncoder.kt`
- 验收效果：全车型切入 NEON `libjpeg-turbo`，单帧体积降 ~28%、编码耗时降 ~65%，F510S 恢复 `RestartEncoder`。

### Step 2：落地动静分离双档画质（Q90 动态 + 200 ms Q95 静止精修）与滑窗 `ReceiverPacing`
- 修改文件：
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/ReceiverPacing.kt`
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/FrameSchedule.kt`
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/JpegBudgetController.kt`
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/ClusterCompositorEngine.kt`
- 验收效果：彻底消除“文字/图片周围模糊一圈”，不再被 64 KB 门槛和 40 ms 抖动锁死画质与帧率。

### Step 3：落地 Render-Ahead 双槽流水线 + 放宽导航/负载节拍
- 修改文件：
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/LatestFrameWriter.kt`
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/ClusterCompositorEngine.kt`
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/AdaptiveRenderLoad.kt`
  - `headunit_adapter/android/core-renderer/src/main/java/org/wulingcluster/renderer/Performance.kt`
- 验收效果：消除等 ACK 期间车机空转，动态帧率冲上 25~30 fps，且保持关键安全帧零延迟抢占。

### Step 4：补齐诊断指标与全量回归测试
- 更新/新增测试文件：
  - `core-renderer/src/test/java/org/wulingcluster/renderer/JpegBudgetPolicyTest.kt`
  - `core-renderer/src/test/java/org/wulingcluster/renderer/FrameScheduleTest.kt`
  - `core-renderer/src/test/java/org/wulingcluster/renderer/NavCompositorPolicyTest.kt`
  - 新增 `ReceiverPacingTest.kt`（滑窗升降档、边界抖动防抖、静止精修许可）
  - 新增 `LatestFrameWriterPipelineTest.kt`（单在途 + 备用槽预编、ACK 0 ms 接力、关键帧覆写、发送失败清空备用槽、缓冲无竞态）
  - `core-renderer/src/test/cpp/restart_encoder_test.cpp`（若改 I420 同步补充 C++ 像素一致性单测）

---

## 7. 验证与验收标准

### 1. 自动化测试命令
```bash
# C++ 编码器主机回归
cd headunit_adapter/android && tools/test-restart.sh

# JVM 单元测试与 Release/Benchmark 构建（必须显式带 -PclusterJpeg=restart）
cd headunit_adapter/android && ./gradlew -PclusterJpeg=restart \
  :core-renderer:testDebugUnitTest \
  :core-protocol:testDebugUnitTest \
  :core-theme:testDebugUnitTest \
  :app:assembleBenchmark
```

### 2. 实车对照验收清单（遵循 `CPU_BASELINE.md` 方法）
使用同一辆车、同一主题（分别测**官方导航**、**自制多图多文字主题**、**动态视频壁纸主题**），对比改造前后 Benchmark APK：

1. **画质验收**：
   - 使用 `ACTION_DUMP_SENT_JPEG` 抓取静态与动态帧，放大 200% 检查细文字、图标边缘与纯色背景交界处，确认无明显 8x8 块状晕圈和灰边；
   - 核实静止 200 ms 后确实补发 1 帧 Q95 且随后恢复 0 fps 保活。
2. **帧率与延迟验收**：
   - 持续动画/车速变化/视频壁纸下，记录诊断页实际发送 FPS、编码均值耗时、`ackP75Ms` 与 `tier` 驻留分布；
   - 实测转向灯、故障弹窗、挡位切换的显示响应，确认预编槽被 `CriticalFrames` 正确覆盖，无旧帧滞后感。
3. **负载与稳定性验收**：
   - 连续行车/台架压力运行 30 分钟，对比改造前后进程 CPU%（参考 `CPU_BASELINE.md`）、RSS/PSS 内存与 GC 次数；
   - 验证断线重连、五连翻切换原车再恢复、熄火唤醒后，流水线与质量状态正常复位无卡死。
