# 五菱星光 S（F510S）仪表双端口固件构建工程（`V1.19` / `v3`）

本目录是独立于 [f510s_starlight_s/](../f510s_starlight_s/)（`V1.16` 稳定基线）与 [f510s_starlight_s_v2/](../f510s_starlight_s_v2/)（`V1.17` / `v2`）的 F510S `v3` 固件工程，引入 **按信号热加载 RAM Overlay 底座 + Hantro G1 H.264 硬解投屏模块（`mod_h264.wmod`）**。

> 注：`V1.18` 为内部 Hantro VDEC 硬件探测过渡版本，未作为独立公开版本保留，因此 `v3` 正式刷机版本号为 **`V1.19`**。

构建脚本直接复用 `../f510s_starlight_s/orig_base/` 官方 V1.05 原厂底包与 `../f510s_starlight_s/assets/` 水印图，不改动旧车型目录及 CI 发布流；构建产物输出到 `build/F510S_vid10010_v119_v3.zip` 与 `build/mod_h264.wmod`，实车验证定版已归档在 `prebuilt/F510S_vid10010_v119_v3.zip`（配套 `mod_h264.wmod` 已同步内置于车机基座 `headunit_adapter/android/app/src/main/assets/overlays/f510s_h264.wmod`）。

## 相对 `V1.17`（`v2`）的核心能力升级

1. **安全可控的 RAM 按信号热加载架构（默认 0 驻留、物理防砖）**：
   - 经反汇编核验 F510S V1.05 启动 MMU 页表（`0x2006F758..0x2006F7D8`），64 MiB DDR 节表属性为 `0x00041C0E`（`XN=0` 可执行），并复用原厂 `D-Cache Clean`（`0x20083A0C`）、`I-Cache Inv`（`0x20241FE4`）与 `BTAC Flush`（`0x20241FD0`）。
   - Flash 底包 100% 兼容 `V1.17-v2` 全套 MJPEG 投屏与原厂看门狗/手势切回逻辑；开机不加载任何 H.264 代码、不占堆内存。
   - 仅当车机基座通过 `TCP 10010` 下发热加载信号时，才在 RAM 分配并激活 `.wmod` 模块；关闭开关、TCP 断连或看门狗触发时自动卸载并释放全部堆内存，立即回归纯稳定底包。
2. **XG10 向下兼容协议扩展（`CAP_RAM_OVERLAY = 0x00000200`）**：
   - `HELLO_TELEMETRY.caps` 更新为 `0x000003FF`，老版基座无缝兼容 MJPEG。
   - 新增模块生命周期消息（定义见 `include/f510s_mod_abi.h`）：
     - `MSG_MOD_ALLOC (0x18)` -> `MSG_MOD_INFO (0x84)`（校验开机动画完成、无活跃 MJPEG、剩余堆 ≥ 1.0 MiB 后分配 64B 对齐可执行内存与零拷贝 RX 缓冲）
     - `MSG_MOD_WRITE (0x19)`（写入车机端重定位后的 `.wmod` 镜像）
     - `MSG_MOD_ACTIVATE (0x1A)`（IEEE CRC32 校验 + 缓存刷洗 + 执行 `MOD_OP_INIT`）
     - `MSG_MOD_CALL (0x1C)`（调用 `MOD_OP_PING` / `H264_START` / `H264_FRAME` / `H264_STOP`，支持 `FLAG_NO_ACK = 0x0008` 低延迟流式投递）
     - `MSG_MOD_UNLOAD (0x1B)`（反初始化、恢复原厂 Layer 1 并释放内存）
3. **Hantro G1 H.264 硬解热加载模块（`modules/h264_dec/mod_h264.c`）**：
   - 驱动 AMT630HV100 原厂 Hantro G1（`0x67312398`）硬件解码 1280×480 H.264 Annex-B 码流，直出 NV12 经原厂安全原子切屏与懒等 VSYNC 路径送显 Layer 0；
   - 支持单帧最大 `128 KiB`、内置 `MOD_OP_PING` 喂狗保活，并支持与 MJPEG 同一 TCP 连接下无断连热切换（实测切换耗时 20–60 ms）。

## 安全边界

- Bootloader（`0x000024..0x040000`）、`mcuapp.bin`、`BANI`/`ROMA`（`0x3C0000..`）0 字节改动；
- 原厂 3 处 4 字节 `BL` 挂点（`0x2006BFB0` / `0x200C0350` / `0x201924C4`）位置不变，底包 RX 代码区位于 `0x20289000..0x2028CFFF`（16 KiB 纯 RX，实际占用 `12,716 B`），通过构建期严格 ARMv7-A 基线 ISA 审计（0 条 Thumb / VFP / NEON / `udiv`/`sdiv` / 特权指令）。

## 实车验证结果（F510S 星光 S，2027-01-02）

- **离线仿真**：Unicorn ARM32 回归 **28/28 PASS**（`test_unicorn_overlay.py`）+ H.264 模块仿真 **3/3 PASS**（`test_unicorn_h264.py`），含 Cortex-A9（无 IDIV）与 Cortex-A7 双核执行验证。
- **实车刷写**：通过车机 `SGMWFota` 离线刷入 `prebuilt/F510S_vid10010_v119_v3.zip`（`targetVersion: "V1.19"`，`SHA256: e06211a6a910688bf944702aeaa00535beb75e469b7bd9ae925779f79dd291a9`），升级成功并正常重启。
  - 注意：刷写前建议先暂停/关闭车机基座投屏，避免高优先级 `10010` 推流抢占仪表低优先级 `10003` 升级任务。
- **实车 60 FPS 三场景对比（1280×480，固定 60 FPS，H.264 vs MJPEG）**：
  - MP4 60FPS 视频壁纸：H.264 **`57.4–58.3 fps`**（帧均值 `9.5 KB`）vs MJPEG `27.8 fps`（`177 KB`），提升 **+106%**
  - 纯矢量高频动画：H.264 **`55.8 fps`**（`7.3 KB`）vs MJPEG `40.3 fps`（`102 KB`），提升 **+38%**
  - 位图序列帧精灵：H.264 **`43.5 fps`**（`8.9 KB`）vs MJPEG `35.7 fps`（`135 KB`），提升 **+22%**
- **稳定性与 30 FPS 日常档位**：
  - 60 FPS 连续烤机 65 秒（2,600+ 帧）：0 崩溃、0 断连、0 异常回退原厂、0 拒绝；
  - 固定 30 FPS 档位（8 Mbps，全范围色彩）：稳态 `28.9 fps`、单帧 `34.5 KB`、最近回执 `15 ms`、GC=0、车机基座整机 CPU 占比约 8%（单核合计 63%–75%）。

## 本地构建与仿真验证

```bash
cd vehicles/f510s_starlight_s_v3

# 1. 构建 V1.19 (v3) 底包 + mod_smoke.wmod + mod_h264.wmod，并执行 ARMv7-A ISA 审计
python3 build_vid10010.py

# 2. 运行 28 项底包+热加载 Unicorn 回归测试与 H.264 模块仿真测试
uv run --offline --with unicorn python3 test_unicorn_overlay.py
uv run --offline --with unicorn python3 test_unicorn_h264.py
```
