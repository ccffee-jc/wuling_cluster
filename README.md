<p align="center">
  <img src="docs/previews/app_icon.png" alt="Wuling Cluster Icon" width="120" />
</p>

# Wuling Cluster（五菱液晶仪表工程）

面向五菱系列车型的液晶仪表固件扩展、Android 车机聚合基座（`WulingClusterHub`）、XG10 双端口开放通信协议与离线仿真模拟器工程。

> [!WARNING]
> **风险自负声明**：刷写仪表固件及车机端改造属于非官方行为，存在操作失误导致升级失败、系统异常或影响质保的风险。**请务必严格核对车型与固件版本，一切操作风险与后果由使用者自行承担**；行驶过程中请勿分心操作车机，确保行车安全。

---

## 核心特性

- **双端口开放协议（XG10）**：
  - `TCP 10010`：视频流投屏（APP 默认 30 fps，目标上限可调至 60 fps，`1280×480` Baseline YUV420 JPEG，支持全屏主题、局部画中画 PiP、暗底抠图 HUD 及 L1 显存截屏）。
  - `TCP 10011`：实时车身遥测、13 路车模门灯状态、四轮胎压与 45 项仪表指示灯。
- **原厂安全保护与回退**：Bootloader 与原厂核心分区 0 改动；内置 3 秒看门狗断流自动回退原车仪表，并支持原车方向盘分页手势随时恢复原车显示。
- **Android 车机聚合基座 & V2 主题工作室**：内置官方高德 9.5 矢量导航与流光翼境主题，支持可视化编辑画布、图片/MP4 场景壁纸混播、自定义车模门灯联动及 `.wctheme.zip` 导入导出。
- **[车机仪表商店](headunit_adapter/android/README.md#仪表商店与主题分享)** 在「设置 → 仪表源」填写可信的 HTTPS 地址，即可浏览、预览、点赞、下载和分享 V2 主题。支持按车型和基座版本筛选，未配置时仍可使用本地主题。
- **开放生态与离线开发**：对外提供 Android AIDL（车况订阅 + 普通/顶层双通道外部视频 `Surface`）、本地 WebSocket（`10021`）/ TCP（`10020`）接口及零依赖 Python 离线仪表模拟器。

---

## 效果预览（默认主题：官方导航 · 矢量仪表）

以下为默认内置主题（`1280×480` 原生输出）在日间与夜间模式下的实际渲染效果：

**白天模式（城市导航 · 红绿灯倒计时 / 电子眼 / 车道引导）**

![默认主题白天效果](docs/previews/default_theme_day.png)

**黑夜模式（高速导航 · 出口看板 / 区间测速 / 服务区提示）**

![默认主题黑夜效果](docs/previews/default_theme_night.png)

---

## 当前支持车型

**请先核对车型、仪表件号和原厂底包。** 星光 F510C 的两个分支不能互刷。星光 V1.16 与云朵的包内目标版本都为 `5.10.11`，仅凭版本号无法选包。

| 车型与适用说明 | 仪表件号 | 原厂底包 | 本次固件 | 验证范围 |
| --- | --- | --- | --- | --- |
| [五菱星光 S · F510S](vehicles/f510s_starlight_s_v2/) | `510S00600HA0740006` | V1.05 | [V1.17 v2](vehicles/f510s_starlight_s_v2/prebuilt/F510S_vid10010_v117_v2.zip) | 已实车验证 |
| [五菱星光 · F510C 老版](vehicles/f510c_starlight/) | `510C00600HA0340009` | V1.14 | [V1.16](vehicles/f510c_starlight/prebuilt/F510C_vid10010_ic_V1.16.zip) | 仅离线验证 |
| [五菱星光 · F510C 新版](vehicles/f510c_starlight/) | `510C00600HA0520006` | V2.05 | [ic_V2.27](vehicles/f510c_starlight/prebuilt/F510C_vid10010_ic_V2.27.zip) | 仅离线验证 |
| [宝骏云朵 · EQ100 LV2](vehicles/eq100_yunduo/) | `Q10000600HA0140006` | v1.11（包内 `5.10.09`） | [5.10.11](vehicles/eq100_yunduo/prebuilt/EQ100_vid10010_ic_5.10.11.zip) | 仅离线验证 |
| [宝骏云海 · F410S](vehicles/f410s_yunhai/) | `410S00600HA0140002` | V1.09 | [V1.11](vehicles/f410s_yunhai/prebuilt/F410S_vid10010_v1.11.zip) | 仅离线验证 |

---

## 固件刷入与基座安装指南

### 1. 刷前准备

1. **确保存储空间充足**：保持车机**内置存储至少有 8 GB 以上可用空间**，避免升级校验或解压失败。
2. **准备 FAT32 格式 U 盘**：使用空 U 盘并将其**格式化为 FAT32 文件系统**（**必须为 FAT32**，不建议使用 NTFS 或 exFAT）。
3. **核对并获取固件包**。按[车型表](#当前支持车型)只下载对应的一份 ZIP。使用 GitHub Release 附件时，按同一版本的 `SHA256SUMS.txt` 核对文件。若无法确认适用分支或校验不符，请勿刷写。
4. **暂停投屏**。已使用基座的车辆在升级前先停止投屏，避免视频传输占用升级链路。

### 2. 刷入仪表固件

1. **解压到 U 盘根目录**：将对应车型的升级包**直接解压到 FAT32 U 盘的根目录**下（确保升级文件位于根目录，不要额外套一层文件夹）。
2. **插入副驾侧 USB 口**：车辆上电后，将 U 盘插入**靠近副驾一侧的车机 USB 接口**。
3. **等待刷入完成**：车机识别升级包后会自动开始刷入仪表固件。**刷入期间请保持车辆通电，切勿断电、熄火或拔出 U 盘**。
4. **重启生效**：等待升级提示完成、仪表重启生效后，再安全拔出 U 盘。

> 如需恢复原厂仪表固件，可按同样流程刷入对应车型的官方未修改原厂底包。

### 3. 通过 ADB 安装车机基座软件

仪表固件刷入完成后，通过 ADB 将车机基座 App（`WulingClusterHub`）安装到车机上即可使用：

```bash
# 连接车机 ADB 后安装基座 APK（可从 GitHub Releases 下载官方签名版，或本地自行编译）
adb install -r WulingClusterHub.apk
```

安装完成后在车机打开基座 App，确认首页识别到对应车型并建立连接，即可开启仪表投屏、切换主题或配置导航/壁纸。本地编译方式详见 [headunit_adapter/android/README.md](headunit_adapter/android/README.md)。

> **官方 Release APK 签名证书 SHA-256 指纹**（可用于核验安装包未被第三方二次打包篡改）：
> ```text
> 19:FE:34:5B:08:5B:9C:3C:94:5C:72:00:91:EA:6C:63:C1:85:D6:33:D8:C6:9F:43:F7:5D:5A:BF:1C:E4:D2:17
> ```

### 4. 在车机上更新基座

首次使用需先安装支持在线更新的正式签名版。打开「设置 → 关于 → 软件更新」可查看版本、手动检查更新、阅读更新日志和选择下载线路。自动模式优先访问 [Gitee 发行版](https://gitee.com/cc_ff_ee/wuling_cluster_update/releases)，必要时回退至 GitHub。默认在应用前台每天自动检查一次，可随时关闭。

仪表连接正常、车辆静止且挂入 P 挡后，应用才会弹出更新提醒并允许开始下载和安装。下载完成后会核对 SHA-256、包名、版本和签名。首次安装可能需要按系统提示开启安装权限，返回应用后再点击安装。更新仅涉及基座 APK，仪表固件仍需按照车型单独处理。

维护者使用原有 `Release Signed APK` 工作流发布。GitHub 正式版发布成功后，`sync-gitee` 使用仓库 Actions Secret `GITEE_TOKEN` 同步同一份 APK、中文更新日志和校验信息。匿名下载校验通过后才将 Gitee 预发布转为正式版。同步失败时可单独重跑该作业，构建演练不会同步。

---

## 目录结构

```text
wuling_cluster/
├── vehicles/                      # 车型仪表固件源码、预编译刷机包与回归测试
│   ├── eq100_yunduo/              # 宝骏云朵（EQ100 LV2）5.10.11 预编译包与校验说明
│   ├── f410s_yunhai/              # 宝骏云海（F410S）V1.11 预编译包与 V1.10 构建工程
│   ├── f510c_starlight/           # 五菱星光（F510C）V1.16、ic_V2.27 两个分支
│   ├── f510s_starlight_s/         # 五菱星光 S（F510S）历史固件、原厂底包与构建资源
│   └── f510s_starlight_s_v2/      # 五菱星光 S（F510S）V1.17 v2 固件与 Unicorn 仿真
├── headunit_adapter/              # 车机端适配工程
│   ├── docs/                      # XG10 通信协议规范、V2 主题包规范与性能基线
│   ├── native_tools/              # 车机端 C 命令行调试与抓拍工具
│   └── android/                   # Android 车机聚合基座（WulingClusterHub）与开放 SDK
└── cluster_simulator/             # 零依赖离线液晶仪表模拟器（1280×480 Web GUI + 协议验收）
```

## 文档入口

- [仪表商店与主题分享](headunit_adapter/android/README.md#仪表商店与主题分享)
- 双端口通信协议与信号位表规范：[headunit_adapter/docs/XG10_PROTOCOL.md](headunit_adapter/docs/XG10_PROTOCOL.md)
- Android 车机基座、开放 SDK 与编译指南：[headunit_adapter/android/README.md](headunit_adapter/android/README.md)
- V2 `.wctheme` 主题包格式与信号字典：[headunit_adapter/docs/theme-v2/README.md](headunit_adapter/docs/theme-v2/README.md)
- 离线液晶仪表模拟器使用说明：[cluster_simulator/README.md](cluster_simulator/README.md)

---

## 生态与交流群

- **LingFans 菱粉交流群②**（QQ 群：`1092334229`）：菱粉桌面与相关软件交流
- **哨了个兵二群**（QQ 群：`1071294032`）：车机哨兵模式与驻车监控
- **五菱互联投屏**（QQ 群：`1035045046`）：五菱互联交流（如需 iOS 车控软件与行车分析软件，进群联系橘佬）

## 贡献者清单

感谢各位开发与共创伙伴（排名不分先后）：

50car 开发者：`亮哥`（[syloox](https://github.com/syloox)） · hplay、wuling、mate 开发者：`橘子王`（[H-BL](https://github.com/H-BL)） · wcast、wplay 开发者：`悲伤的洋芋粑`（[lihangpotato](https://github.com/lihangpotato)） · 菱粉桌面开发者：`stargazer`（[Fromnowon](https://github.com/Fromnowon)） · 哨了个兵开发者：`#ccffee`（[ccffee-jc](https://github.com/ccffee-jc)） · F410S 宝骏云海适配开发者：[hanwei87](https://github.com/hanwei87) · 什么都会的：`电筒猫（猫姐）`

---

## 开源协议与免责声明

- **开源协议**：本项目自研代码基于 [MIT License](LICENSE) 开源，可自由使用、修改与分发，请保留原始版权与许可声明。
- **第三方组件声明**：启用分段 JPEG 编码的 Android 构建包含 `libjpeg-turbo`（遵循对应开源许可；*This software is based in part on the work of the Independent JPEG Group.*）。
- **原厂资源与免责声明**：仓库中涉及的原厂底包及车辆原有固件组件版权归原车厂所有，本项目仅面向车友技术学习与个人实车研究适配，**不对因刷写固件、修改系统或不当使用造成的任何直接或间接损失承担责任，一切风险由使用者自行承担**。
