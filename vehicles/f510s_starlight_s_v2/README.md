# 五菱星光 S（F510S）仪表双端口固件构建工程（`V1.17` / `v2`）

本目录是独立于 [f510s_starlight_s/](../f510s_starlight_s/)（V1.16 实车定版）的 F510S 性能优化工程。构建脚本直接复用 `../f510s_starlight_s/orig_base/` 官方 V1.05 原厂底包与 `../f510s_starlight_s/assets/` 水印图。构建产物输出到 `build/F510S_vid10010_v117_v2.zip`。GitHub Release 使用已实车验证的[归档包](prebuilt/F510S_vid10010_v117_v2.zip)，仪表件号为 `510S00600HA0740006`。

## 相对 V1.16 的 4 项核心改动

1. **原子 LCD 切屏 + 稳态跳过冗余 `SYNC(1)`**：
   - 使用原厂原子切屏接口 `0x20063B2C`（内部在 `vPortEnterCritical / vPortExitCritical` 内完成 `POS/SIZE/FMT/Y/U/V/SYNC(0)` 并置位 `g_lcd_pending[0] = 1`），消除与 LCD ISR 并发写 `0x71000090` 的竞态；
   - 首帧与配置变更时在临界区内触发一次 `FN_LCD_SET_SYNC(1)` 锁存 Layer 1 开关/系数，稳态帧不再调用 `FN_LCD_SET_SYNC(1)`；
   - `stop_video_session()` 与水印切换中的 `FN_LCD_SET_SYNC` 均加入临界区保护。
2. **懒等 `FN_LCD_WAIT_VSYNC()`（流水线隐藏 8.3~16.7 ms 阻塞）**：
   - 切屏后直接记录 `st->pending_buf` 并立即回复 `ACK`，不再在发 `ACK` 前硬等 VSYNC；
   - 下一帧解码取空闲 `vbuf` 前，先查询原厂 `0x20063BD8`（`ark_lcd_is_osd_sync_done(0)`）：若已完成翻页则直接跳过等待并调用 `FN_VBUF_SET_DISPLAY(st->pending_buf)`，若尚未翻页再 `FN_LCD_WAIT_VSYNC()`；
   - `stop_video_session()`（STOP / 3 s 看门狗 / 手势切回 / 断连）在关 Layer 0 后先等一次 VSYNC，再同时释放 `pending_buf` 与 `last_disp_buf`，防止双缓冲泄漏。
3. **扩大 `TCP 10010` 接收缓冲/窗口与单次 `recv` 块大小**：
   - 在 `FN_NCM_CONNECT_HOST` 之前通过 `FreeRTOS_setsockopt(..., 13, ...)` 将 `10010` 的 RX 缓冲/窗口从原厂 `70,080 B / 48 MSS` 提升至 `186,880 B / 128 MSS`（原厂 FreeRTOS+TCP 已启用 RFC 1323 窗口缩放），失败时自动回退 `FN_NCM_CFG_SOCK`；
   - `TX` 缓冲/窗口保持原厂 `37,960 B / 26 MSS` 不变，`TCP 10011` 不变；
   - `recv_exact()` 单次读取上限从 `16 KB` 提升至 `64 KB`。
4. **`TCP 10011` 车况轮询上限提频至 30 Hz**：
   - `VEH_POLL_TICKS` 从 `50U`（20 Hz）调整为 `33U`（30 Hz），静止时仍保持 1 s 心跳。

## 安全边界（与 V1.16 保持一致）

- Bootloader（`0x000024..0x040000`）、`mcuapp.bin`、`BANI`/`ROMA`（`0x3C0000..`）、`NEW_FW_SIZE (0x29B000)` 0 字节改动；
- 原厂 3 处 4 字节 `BL` 挂点（`0x2006BFB0` / `0x200C0350` / `0x201924C4`）位置与逻辑不变，全部代码仍位于 `0x20289000..0x2028BFFF`（12 KiB 纯 RX）。

## 实车验证结果（F510S 星光 S，2026-12-31）

- **离线仿真**：Unicorn ARM32 回归 **20/20 PASS**，字节不变性校验通过。
- **实车刷写**：通过车机 `SGMWFota` 本地离线升级刷入 `F510S_vid10010_v117_v2.zip`（`targetVersion: "V1.17"`，`SHA256: 180ccf84bbbe7ae86be56e01e51352a4ac4a8be4534d99532889fe13cf71c926`），升级成功并正常重启。
  - 注意：刷写前建议先暂停/禁用 `org.wulingcluster.hub`，避免高优先级 `10010` 推流抢占仪表低优先级（Priority 1）`10003` 升级任务。
- **实车对比（同为 ~136.3 KB 帧，`路径=PRIORITY`，`质量=90`，`Q100块=169`）**：
  - `确认P75`：`40–44 ms` -> **`28 ms`**（约 -32%）
  - `确认P95`：`45–48 ms` -> **`29–30 ms`**（约 -36%，单在途理论上限由 ~21 fps 提升至 ~33–34 fps）
  - `TCP 10010`：`ss -tnpi` 确认协商 `wscale:2,8`、`cwnd:262`、`send 277.0 Mbps`（对照 `10011` 仍为 `wscale:1,8`）
  - 稳态连续确认 576 帧（89.16 MB），`超时=0`、`拒绝=0`、`失败=0`

## 本地构建与仿真验证

```bash
cd vehicles/f510s_starlight_s_v2

# 1. 编译、执行逐字节不变性校验并打包 build/F510S_vid10010_v117_v2.zip
python3 build_vid10010.py

# 2. 运行 20 项 Unicorn ARM 离线回归测试
python3 test_unicorn_v3.py
```
