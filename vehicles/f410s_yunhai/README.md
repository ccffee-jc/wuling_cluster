# 宝骏云海（`F410S`）仪表双端口固件适配工程

> [!WARNING]
> **风险自负声明**：刷写仪表固件属于非官方行为，刷入前必须确认实车仪表硬件型号为 **`F410S / HV10410S`**（而非 `F411S / HV10411S`），并妥善保存同源原厂底包作回退用。一切操作风险由使用者自行承担。

## 当前预编译包 V1.11

[F410S_vid10010_v1.11.zip](prebuilt/F410S_vid10010_v1.11.zip) 适用于仪表件号 `410S00600HA0140002`，文件大小 11,126,746 字节，SHA-256 为 `a5774364cfb370b37fb8373b03daaaf56e7bb260cd447236796d70e1392c1f4d`。

`update_config.txt` 的目标版本为 `V1.11`，`instrument_versions.txt` 保留 `SW:V1.09`。本次使用从 V1.10 还原并按原厂 V1.09 的 MD5 核对过的底包镜像。V1.11 仅完成离线校验和仿真，尚未实车验证。下文的构建脚本、回归命令和实车记录对应 V1.10。

## 目标原厂底包

请将官方未修改的 `F410S` `V1.09` 升级目录（含 `instrument.zip`、`update_config.txt`、`instrument_versions.txt`、`md5.txt`）放入 `orig_base/`（或通过环境变量 `F410S_ORIG_BASE` 指定只读目录）：

- `UPDF` 硬件标签：`HV10410S`（固件内件号串 `410S00600HA0140002`）
- `update.bin`：`20,228,032 B`，MD5 `ad67fe652fb02d19abc415de5fff6871`，原厂 `fw_sz=0x0028BB2C`
- `mcuapp.bin`：`210,128 B`，MD5 `5d2486ce3af895a7448bb4d41e14ba1e`
- `instrument.zip`：`11,086,643 B`，MD5 `f008d91176c0d31c7e7971fceb8a7e3c`

## 内存与 Hook 布局（避开 `F410S` 主固件尾 `0x2028BB2C`）

| 区域 / Hook | 地址 | 说明 |
| :--- | :--- | :--- |
| `HOOK1` (`ncmlog_init`) | `0x2006BFD0` | 原指令 `0xEB0084C4` (`bl 0x2008D2E8`) |
| `HOOK2` (`fb_push_ready`) | `0x200C0618` | 原指令 `0xEBFE8B4B` (`bl 0x2006334C`) |
| `HOOK3` (`update_subpages`) | `0x201927E4` | 原指令 `0xEBFFFB0A` (`bl 0x20191414`) |
| `PATCH_VA` (12 KiB RX) | `0x20290000..0x20292FFF` | 纯只读代码与常量 |
| `CTRL_VA` (4 KiB RW) | `0x20293000..0x20293FFF` | `G_CUTOUT` 运行时控制块 |
| `SPLASH_VA` (56 KiB RO) | `0x20294000..0x202A1FFF` | 风格 A 黑/白双主题 2 秒欢迎水印（复用 `f510s_starlight_s/assets/splash_previews/`） |
| `NEW_FW_SIZE` | `0x002A2000` | 原厂 `0x0028BB2C` → 扩展后 `0x002A2000` |
| `REG_MIN_EVER_HEAP` 等 | `0x2207EA28/2C/30` | 相对 `F510S` 整体 `+0x14` |

`Bootloader`、`mcuapp.bin`、`BANI`、`ROMA` 与原厂 `10001–10003` 端口保持 **0 字节改动**。

## V1.10 实车验证状态（24 款 600km 纯电灵眸智驾）

- 车机平台：`ro.vendor.jenkins_target_device = F410S`，`ro.vehicle.code = 410S0061`，Android `9`（`V4.03.05`），中控 `1920×1080`。
- 车机↔仪表链路：`usb1 = 192.168.2.99/24`，仪表 `192.168.2.100` 延迟约 `6.0 ms`、0 丢包，`10000–10011` 端口无冲突。
- 实机 `cmd=112` 回包核对：MCU/零件号 `26154258`、仪表软件号 `410S00600HA0140002`（与上述底包逐字符一致）。
- 方向盘分页：实车确认为 **5 页循环**（与 `PAGE_BURST_STEPS = 5` / `PAGE_BURST_MIN_UNIQUE = 5` 一致）。
- 验证情况：离线构建校验通过；Unicorn ARM32 回归 **16/16 PASS**；`cluster_simulator` 协议验证 **13/13 PASS**；已在宝骏云海 `F410S` 实车刷写并可正常使用（注：车机预装高德 `9.1.0.600087` 时红绿灯显示仍在校准排查中）。

## V1.10 离线构建与回归命令

```bash
cd vehicles/f410s_yunhai

# 1. 编译并打包 build/F410S_vid10010_v110.zip（默认读取 ./orig_base/，也可传 F410S_ORIG_BASE=/path/to/update）
python3 build_vid10010.py

# 2. 运行 16 项 Unicorn ARM 离线回归测试
python3 test_unicorn_f410s.py
```
