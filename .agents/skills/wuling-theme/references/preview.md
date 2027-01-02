# 在电脑上验证 App 导入和画面

制作、检查和打包不依赖 Android 工程。真实渲染需要本机已有的匹配工程、APK、编译结果和离线依赖。用 `scripts/render_theme.py --help` 查看路径参数。只使用用户信任的工程和依赖，文件来自主题时只读取主题数据。

## 定位本机环境

1. 优先用当前项目和环境变量 `WULING_ANDROID_ROOT`、`WULING_RENDER_DEPS`，或以参数明确指定。Windows 已使用过本项目时，可在用户的 `WorkBuddy/*/wuling_cluster/headunit_adapter/android` 和 `Documents/Codex/*/*/work/road-native` 中分别查找工程和测试依赖。多份工程时按用户指定的目标版本核对。不要将个人路径写入可分享的主题包。
2. `--android-root` 指向含 `app`、`core-theme`、`cluster-sdk`、`core-protocol`、`theme-visual-nav-fullbleed` 的目录。当前导航样例需要 v1.0.5 源码或更新构建。构建对应版本的 Debug APK 时加 `-PclusterVersionName=1.0.5 -PclusterVersionCode=10005`。需要同一次构建的 `app/build/outputs/apk/debug/app-debug.apk`、同目录的 `output-metadata.json` 和后四个模块的 `build/tmp/kotlin-classes/debug`。工具读取该 APK 的实际版本号验证最低基座要求。请核实构建是否对应目标源码，早期同版本号构建可能缺少分层功能。
3. 参考环境为 JDK 21、Android SDK platform 34、Gradle 8.11.1 和 Gradle 缓存中的 Kotlin 标准库 1.9.24。脚本读取 `JAVA_HOME`、`ANDROID_HOME` 或 `ANDROID_SDK_ROOT`、`GRADLE_USER_HOME`、`GRADLE_HOME`。也可传 `--jdk`、`--sdk`、`--gradle-user-home`、`--gradle-home`。Windows 的原生绘图库需要短且只含 ASCII 的临时路径，必要时传 `--temp-root` 指向这样的已有目录。
4. `--deps` 指向已有的 Robolectric 缓存目录。根部要有 `android-all-instrumented-14-robolectric-10818077-i6.jar`。其 `lib/` 下需有 Robolectric 4.12.2、JUnit 4.13.2 及传递依赖、原生绘图库，并包含从 AndroidX 的 monitor 1.6.1 和 espresso-idling-resource 3.5.1 两个 AAR 取出的 `classes.jar`，分别命名为 `monitor-1.6.1.jar` 和 `espresso-idling-resource-3.5.1.jar`。技能包不附带这些二进制文件。

## 分层组件与原生组件

预览器从 Debug APK 加载图片和 `org/wulingcluster/theme/components/` 下的 JSON，逐一检查目录引用与车模配置。当前有 33 个模板，含导航紧凑版、页脚和四车型车模在内共 41 份 JSON（含目录）。若提示缺少布局，请核对 APK 与编译目录的构建来源。请勿混用其他版本的布局文件。

48 个原生仪表中，32 个有对应的分层模板，`CAR` 另可按车型展开。其余 15 个保留整体绘制，例如 `ENERGY_FLOW`、`NAV_LIGHT`、`NAV_TURN`、`MAP_FULLBLEED`、`NAV_MAP`。第 33 个模板 `TPL_ALERT_SUMMARY` 是纯布局。带独立效果、壁纸或专用绘制层的节点还有[展开限制](layers.md)。原生能量流、透明叠加地图和多行歌词扩展需核对运行时 5。`NAV_MAP` 预览固定绘制离线示例，不加载真实路线和瓦片，也无法验证 `safeTopY`、`edgeFade` 实车效果。

比较改动前后效果时，分别渲染原包与展开后的主题。对照同车型、同场景的截图。已展开的节点来自主题包，保留的原生组件使用目标 APK 内的布局。例如副舱的故障卡与提醒需分别看 `faults` 和 `reminder`，只看正常行驶无法验证。车模自定义整车图和原生门灯的联动行为也要分别确认。

## 视频封面预览

Robolectric 没有车机的硬件解码器。含 MP4 的 ZIP 先按原始清单、素材与视频头校验。脚本再单独生成临时封面副本，保留裁剪和调色规则，移除帧率、倍速、循环和起止时间，用它进行模拟导入、导出和截图。回读文件名为 `poster-only-roundtrip.wctheme.zip`，不可用它替换原始动态主题。此项不验证 App 的 MP4 导入、循环、掉帧、回退和真实硬件解码。

## 运行并检查

将 `$scripts` 指向技能的 `scripts` 目录，`$android` 与 `$deps` 对应前述路径。输出目录必须尚不存在。

```powershell
python -B "$scripts/render_theme.py" work/preview.wctheme.zip work/shots --android-root "$android" --deps "$deps"
# 原始包含 MP4 时请使用 work/shots/poster-only-roundtrip.wctheme.zip
python -B "$scripts/wctheme.py" check work/shots/roundtrip.wctheme.zip
# 可选，在常规截图之外增加两组性能读数，输出到新目录
python -B "$scripts/render_theme.py" work/preview.wctheme.zip work/shots-fps --android-root "$android" --deps "$deps" --performance-samples
```

脚本先静态校验，再在 Robolectric Android 34 隔离应用环境里运行项目的 `ThemeRepository` 和 `ThemeCanvasRenderer`。它确认导入、导出、重导入的节点一致，并检查及激活自动档案和 `supportedModels` 声明的本地已知车型。未声明时默认检查 F510C、F510S、F410S 和 EQ100。模拟启用只发生在测试进程中。`roundtrip.wctheme.zip` 供复核，交付时仍用原始包。每个适用车型生成 44 张 1280×480 的 PNG，云朵纯电车型额外生成两张，四车型合计 178 张。固定输入只会触发主题已包含的节点。

| 文件后缀 | 目视检查 |
| --- | --- |
| `day`、`night` | 日夜对比度、导航和音乐，速度单位与时间是否重叠 |
| `fps60`、`fps15`（可选） | 与 `night` 对照，检查绘制目标、绘制与发送帧率、确认频率、降载级别和等待状态的数值、单位与条件显隐 |
| `adas`、`acc120` | 目标车、巡航状态、三位数车速和设定值的位置 |
| `alert` | 接管、偏离等告警能否读全，和胎压页是否冲突 |
| `fault`、`faults` | 单次整车故障，以及叠加安全气囊故障和单轮胎压异常时的摘要、计数和详情 |
| `reminder`、`new-alert` | 手动切到行程页后故障仍有提醒，加入新故障后重新显示详情。这里模拟已确认的告警掩码 |
| `paused`、`gold` | 暂停播放时的长歌名和无封面占位，夜间金色主题与 `night` 的蓝色对比 |
| `lyrics-first`、`lyrics-last` | 歌词首尾仅显示存在的邻句。对照 `day`、`night` 中段的前后各四句，检查相对位置和长句省略 |
| `lyrics-single`、`lyrics-empty` | 有曲目但仅提供当前句、有曲目无歌词。与 `no-media` 的无曲目区别检查 |
| `regen` | 负功率、回收侧指示和第二排状态灯 |
| `ev` | 纯电布局、行程卡，检查燃油行和混动能量流是否隐藏 |
| `idle`、`door` | 无导航、驻车、开门和近光，顶栏和车模是否合适 |
| `EQ100-ambient`、`EQ100-tail` | 云朵独有。保持贯穿灯信号，比较尾门关闭和打开时的车身与灯光，尾门打开后贯穿灯应隐藏 |
| `reverse`、`charging`、`tires` | 倒挡与制动和转向灯、充电中、低压高压和缺失轮胎 |
| `target-1` 至 `target-7` | 分别输入小车、货车、骑行者、行人、锥桶、客车、未分类目标，ACC 关闭 |
| `navigation`、`cruise`、`cruise-day` | 长路名、服务区、车道、路况、巡航四方向信号灯与日夜壁纸 |
| `cruise-lanes` | 同时输入巡航信号灯、车道和跟车目标，核对导航道路分层、图标和车道线 |
| `camera`、`violation`、`interval` | 人行道拍照名称、无名称的违停细类、区间均速与余程 |
| `expired`、`no-media`、`invalid` | 灯组和电子眼到期、音乐源关闭、车况失联及多字段缺失 |
| `p0`、`p1`、`p2`、`p4`、`p5` | 对五个逻辑页分别截图。检查页内重复、空白或遮挡，另测真实翻页顺序 |

## 可选的帧率与确认示例

加 `--performance-samples` 后，每个车型多两张截图，四车型合计 186 张。两个场景各注入 34 个模拟性能值，供主题读取，脚本不会给主题额外添加仪表。主题未绑定相关字段时，两张图可能完全相同。可按[投屏性能读数](signals.md#投屏性能读数)中的示例添加文字节点。

| 模拟场景 | 绘制目标 | 绘制 / 发送 / 本机预览（帧/秒） | 仪表确认（次/秒） | 待确认帧 / 等待时间 | 本地降载等级 |
| --- | --- | --- | --- | --- | --- |
| `fps60` | 60 | 60 / 58 / 10 | 29 | 0 / 0 ms | 0 |
| `fps15` | 30 | 30 / 15 / 2 | 8 | 1 / 45 ms | 2 |

两组都模拟抽样回执，`app.confirmation.paced` 都为假。`fps15` 表示绘制 30 FPS、成功发送 15 FPS。主题应分别标注这两个值。回执频率用 Hz 标注。截图不会调整 App 的投屏设置、启动视频解码或模拟调速过程，也不能证明实车能达到 60 帧。

## 从模拟截图到实车验证

- **近 50 km 能耗**。绑定电耗、油耗和综合油耗后，星光与星光 S 的 `day` 样例依次显示 7.1、1.9、3.9，云海为 14.3、5.2、4.7。`ev` 只保留电耗，`invalid` 与云朵三项都应为空。示例值仅用于核对排版与绑定。

- **车型与能量流**。F510C、F510S、F410S 用 `day` 的混动工况 8 对照 `idle` 的工况 0，再查 `ev` 与 `invalid`。这些是独立静帧，未遍历全部 14 种工况，也无法证明工况切换后及时清除旧画面。EQ100 只模拟纯电。F410S 和 EQ100 的车模素材缺失时可能回退到示意车模。云朵的逻辑页 4、5 不模拟原车页码。
- **导航与媒体**。模拟路线包含路段编号 3、下段剩余 52 秒、路线总时间 1200 秒、地图速度原始值 62 和道路速度原始值 68。灯组、电子眼和车道也使用固定输入，无法证明目标车机能收到相同数据。对照[导航通道与缺值](signals.md#导航通道与缺值)核实实车来源。App 编辑器可切换路线导航、道路巡航、区间测速、提醒过期和无导航等场景。歌词滚动需在播放中观察，可用编辑器切换完整歌词、长句、单句、无歌词及拖动进度。
- **常规截图**使用固定示例值，包括版本 DEMO、CPU 17.5%、发送质量 90、绘制 20 帧每秒。系统时间来自模拟环境。未注入的字段可能为空，使用 `has:` 的节点可能隐藏。
- **实车核对**。停车时在同一车型、同一主题下分别观察静止页面和持续动画，按可用的[绘制模式](wallpaper.md#车机绘制模式)分别记录 USB 协商速率、绘制目标、源视频解码、按目标跳过、过期、替换、取消、绘制、编码、发送、仪表解码及回执频率，见[投屏性能读数](signals.md#投屏性能读数)。静止页面可跳过重复帧。另核对实际翻页、灯光变化、歌词滚动、视频合成与恢复。固定 30 档用同一段高帧率原片和 30 帧副本对照，分开记录首页可见和后台时的 CPU、取帧路径、借用画面与缓冲复制次数。检查裁剪起点、循环边界、暂停恢复、顶栏与灯区清晰度。报告中分开列出静态检查、模拟导入与截图、实车验证结果。

若自定义字体在 Windows 临时目录发生锁定、依赖缺失或版本 API 不一致，保留具体报错，区分模拟环境故障与主题问题。
