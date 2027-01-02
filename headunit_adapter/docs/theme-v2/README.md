# Wuling Cluster 主题包 V2

车机读取一个 UTF-8 JSON 和二进制资源组成的 ZIP。压缩包根部直接放 manifest.json、layout.json、resources.json，图片和视频封面放 assets/，壁纸 MP4 放 videos/，TTF 或 OTF 放 fonts/。可附加 preview.png 和 variants/。路径使用正斜杠，相对于包根目录。包里不需要 Android 类名、绝对路径或编辑器状态。

- [清单约束](manifest.schema.json) 规定 ID、版本、目标尺寸与 requiredSignals。schemaVersion 固定为 2，minRuntime 指格式能力等级。内容版本 version 单独管理。
- [场景约束](layout.schema.json) 定义有序的 nodes 数组。parentId 为空表示根级，其余必须引用同一包中的节点 ID。ID 唯一、无环、最多 32 层、1000 个节点。
- [资源约束](resources.schema.json) 定义相对路径、字节数、SHA-256。V2 使用资源路径作为 ID。导出仅携带场景与变体所需文件。摘要用于检查传输完整性。
- [信号字典](signals.json) 给出通用字段 ID、旧键以及 F510S 的灯与分页。车速使用 km/h，功率 kW，里程 km，电量 %，胎压 kPa，胎温 °C。轮位 0、1、2、3 分别为左前、右前、左后、右后。
- [最小示例](example/layout.json) 展示分组、车速、单位、灯带和能量条。示例使用系统字体，无外部资源。

## 作品版本和适用范围

编辑器中点击主题名称可修改作者、作品版本与适用车型。投稿版本采用三段十进制数（例如 `1.2.0`），各段为 0 至 9999。作品版本与格式版本、基座版本相互独立。云端以「仓库 ID、作品 ID、版本 ID」定位归档，同名和同包 ID 不代表同一作品。

- `supportedModels` 是经作者确认支持的车型数组。「全部车型」写入 `["F510S","F510C","F410S","EQ100"]` 的快照。旧包缺省时仍可导入和编辑。布局的 `modelId` 与 `variants` 继续决定画布选择。
- `minAppVersionCode` 是最低基座内部版本号，`minAppVersionName` 用于展示。导出时会检查主布局和全部车型变体，取所需的最高等级。主题源不能降低作品已有的版本要求。

下表列出使用主题制作工具发布时的最低要求。工具按正式版提供的能力核对基座版本，检查所有布局、轮播项和必需信号。

| 作品使用的能力 | 最低 `minRuntime` | 最低基座版本号 |
| --- | --- | --- |
| 常规 V2 布局 | 2 | 以清单声明为准 |
| 原有仪表组件、动态素材、玻璃描边 | 2 | 10002（1.0.2） |
| 场景壁纸 | 3 | 10002（1.0.2） |
| `effects`、`native.*` 专用绘制、道路参数、无静态图的实时封面、`media:bay.*` 和 `state:flow_engine_*` 条件、`vehicle.fuel_gauge_percent`、`vehicle.energy_flow_*` 或 `vehicle.*_fuel_l_per_100km` | 4 | 10004（1.0.4） |
| 多行歌词的上、下第 2 至 4 句信号，或歌词省略号 `overflow=ellipsis` | 5 | 10004（1.0.4） |
| `nav.curSegNum`、`nav.mapSpeed`、`nav.nextSegRemainTime`、`nav.roadSpeedRaw`、`nav.routeAllTime` 的绑定、条件或必需信号 | 2，使用 `effects` 时为 4 | 10005（1.0.5） |
| 任一壁纸样式显式设置 `fps` 为 45 或 60 | 3 | 10005（1.0.5） |
| 混动能量流组件 `ENERGY_FLOW`、透明叠加地图组件 `NAV_MAP` | 5 | 10005（1.0.5） |

本地合成组件本身不提高运行时要求。接收端按包内实际节点检查兼容性。投稿前请确认仪表源支持相应等级，应用前还须核对常显车速、信号、画布和资源。

### 混动能量流

原生 `INSTRUMENT` 组件 `ENERGY_FLOW` 使用混动 F510C、F510S、F410S 的 `vehicle.energy_flow_code`。需要支持此组件的运行时 5，旧版基座仅提供能量流信号时不能加载此组件。工况 0 为静止，1–13 显示流动示意。发动机图标直接取 `vehicle.energy_flow_engine_active`，0、3、11、12 显示停止。箭头沿用组件的工况分组，不能据此推断真实功率或发动机转速。纯电、无效码、缺失和失联均不绘制。主题编辑器的混动预览采用模拟工况。

### 透明叠加地图

`NAV_MAP` 默认尺寸为 420×260，宽或高小于 40 时不绘制。实车至少需要两个有效路线点，无路线时透明。可在绘制组件中设置 `"params": {"safeTopY":104,"edgeFade":true}`。`safeTopY` 为顶栏下缘在画布上的绝对 Y，默认 104，取非负 32 位有符号整数。`edgeFade` 为布尔值，默认开启。关闭后若地图与顶栏重叠，顶部仍保留渐隐与标签避让。编辑器预览使用离线矢量示例。

### 同步歌词

每句使用一个普通 `TEXT` 节点。`Binding.source` 选择相对位置，缺句可用同名信号的 `has:` 条件隐藏。可同时显示前后各四句与当前句。切歌后依据新曲目重新定位，前奏预显首句，越界留空。只有当前一句的来源不提供前后文。`media.lyric_count` 返回曲目的歌词行数，显示几行由布局决定。

| 位置 | 绑定 |
| --- | --- |
| 上四句到上一句 | `media.lyric_prev_4`、`media.lyric_prev_3`、`media.lyric_prev_2`、`media.lyric_prev` |
| 当前句 | `media.lyric_current` |
| 下一句到下四句 | `media.lyric_next`、`media.lyric_next_2`、`media.lyric_next_3`、`media.lyric_next_4` |

新增的六个带数字后缀的文本信号需运行时 5。主布局、车型变体、`requiredSignals`、显示条件和状态样式任意一处引用都生效。三个原有绑定可继续沿用。上述九个绑定的文字可设置 `overflow: "ellipsis"` 显示省略号，此选项也需运行时 5。`SCROLL` 滚动优先。仅凭 1.0.4 版本号无法确定支持，应核对主题运行时。

### 宝骏云朵 EQ100

指定 `modelId: EQ100`、提供 `variants.EQ100`、使用 `model:EQ100` 或 `state:eq100_ambient` 条件，或给车模配置 `lights.ambient`、`combinations["ambient+…"]` 贯穿灯素材时，最低运行时为 4，最低基座为 1.0.4。打包时也检查非当前车型的布局。仅在 `supportedModels` 列出云朵不提高版本下限。

### 高德巡航灯与车道

进入巡航（30407 的 `type=2`）后，80189 可发送有方向的无倒计时绿灯。下例是直行，使用高德原始方向码 4。灯色和两个秒数必须明确给出。普通倒计时归零不能自动变成通行。

```json
{"protocolId":80189,"data":{"trafficLightInfos":[{"dir":4,"trafficLightStatus":4,"redLightCountDownSeconds":0,"greenLightLastSecond":0}]}}
```

建议桥端在上游仍确认通行时每 900 ms 更新整组。无秒方向独立保持最多 3 秒，超时、明确撤灯或离开巡航时清除。空列表 `trafficLightInfos: []` 撤灯。停发数据或直接发送撤灯的旧桥无法维持常显。绿灯尾秒 1–3 仍按已有规则显示黄灯。主题可按方向读取颜色，用 `has:nav.light.straight.seconds` 控制秒数字样。

30424 的 `trafficLaneEnabled=true` 且车道列表有效时，巡航和引导共用车道绘制。保持原始顺序和推荐标志。禁用、清空或到期后移除车道引导，原车驾驶辅助的车道检测保持独立。

## 本地组件与分享

作者选择「合成为组件」后，布局仍包含完整的 `GROUP` 和子节点。模板插入主题时会复制节点和引用的素材，重建 ID 及父子关系，遇到重名的视频槽会分配新名称。修改或删除「我的组件」中的模板不会连带修改已插入的内容。

本地工程 `project.json` 的 `editor` 记录组件根节点和缩放基准。导出和上传仪表商店只写主题布局、清单、预览及资源，省略 `editor`、模板定义和库引用。接收端可以直接编辑展开的分组和子节点，按需重新合成到自己的组件库。原生绘制所需的 `component`、`visual`、`params` 以及 `effects` 随节点保留。

组件内的节点同样计入每个布局的 1000 个节点、32 层上限。单独制作卡片时可以只画卡片。应用完整主题时，每个布局仍要保留不受条件、分页和动画影响的常显置顶车速。

### 官方组件的静态布局

32 种有原生入口的官方组件从[内置组件目录](../../android/core-theme/src/main/resources/org/wulingcluster/theme/components/catalog.json)加载 V2 布局。每份布局只解析一次。未拆分的 `INSTRUMENT` 在文件和节点树中保持原样。编辑画布、预览和投屏使用同一份只读绘制布局，按文档缓存。拆分时直接将相同的布局写为可编辑节点，保留父级关系和显示规则。嵌套的限速牌、服务区等可以继续拆分。渲染内部的临时 ID 不参与编辑或导出。若展开某个组件会超过布局上限，绘制时保留整个原生组件，避免只显示部分子项。

智能副舱、导航顶栏及底栏的相关文字或图形可通过 `params.colorRole` 跟随仪表配色。可用值为 `ink`、`sub`、`divider`、`slot`、`turn`、`lyric`、`fuel`、`mute`。节点同时保存日夜色值。默认色值随金色或蓝色方案切换，在某一模式改成自选颜色后，该模式使用自选值。没有此参数的普通节点保持原配色。发布共享主题时保留绘制参数。

#### 新增只由现有节点组成的内置模板

入口目录是 `android/core-theme/src/main/resources/org/wulingcluster/theme/components/`，与 APK 一同打包。以[车况告警摘要](../../android/core-theme/src/main/resources/org/wulingcluster/theme/components/alert_summary/layout.json)为例，在 `catalog.json` 的 `components` 数组中登记一项。

```json
{"id": "alert_summary", "group": "SAFETY", "layout": "alert_summary/layout.json"}
```

1. 选定唯一的小写 ID，目录和 ID 同名。分类使用 `SAFETY`、`VEHICLE`、`NAV`、`MEDIA`、`INFO` 或 `GAUGE`。现有原生组件使用 `kind` 标识，普通新模板使用 `id`，不需要新增 Kotlin 枚举或注册绘制类。
2. 在对应目录放置 V2 `layout.json`。首个节点是唯一、未锁定的根 `GROUP`，其名称和宽高决定卡片名称与设计尺寸。其余节点用 `parentId` 挂到组内。模板可以直接使用绑定、可见条件、图形、状态样式和行为。可从已有主题中取一个分组及其后代，将根节点的父级清空，坐标归零，锚点设为左上。
3. 普通模板随附的图像与字体分别放在同目录的 `assets/` 和 `fonts/`，节点使用相对路径。插入会复制相关文件并重写引用。重新构建后，在「官方模板」找到该模板，插入、保存并导出完整主题，核对日夜样式和资源完整性。
4. 具有专用行为的原生条目可另外指定 `compact` 和 `footer` 尺寸变体，`accent` 列出继承原组件强调色的节点 ID。表盘、能源和里程的部分专用叶中，`params.viewBox` 是画笔原始坐标。修改位置时编辑 `transform`。完全自绘文字或图形可以直接使用普通 V2 节点。

#### 副舱与告警信号

`bay.currentPage` 返回 `music`、`trip`、`tires` 或 `faults`。副舱各页用 `media:bay.music`、`media:bay.trip`、`media:bay.tires`、`media:bay.faults` 控制显隐，手动翻页后的提醒用 `media:bay.reminder`。副舱选页、逐轮告警判定和新增故障抢占由基座统一计算。主题可以读取这些结果并自由组合显示。原有安全顶栏与原车告警独立保留。

| 绑定 | 含义 |
| --- | --- |
| `alert.active`、`alert.takeover` | 有未解除的关键故障或胎压异常、当前告警是否正在抢占副舱。手动翻页时二者可能不同 |
| `alert.level`、`alert.type` | 0 正常、1 胎压、2 关键故障，类型分别为 `none`、`tire`、`critical` |
| `alert.title`、`alert.summary`、`alert.message` | 标题、摘要、所有有效条目 |
| `alert.count`、`alert.item.0` 到 `alert.item.9` | 总条数及按优先级排列的各项，多个异常轮位合并为一条胎压告警 |

可在根组使用 `gt:alert.count:0`，每行用 `has:alert.item.0` 等条件。车况失效时告警读数不可用。旧版已展开布局沿用已保存的图层和规则。相同版本号的早期调试包可能缺少新信号和绘制能力，接收端需使用本次构建或更新版本。

## 在仓库根目录打包示例

```bash
python3 -m zipfile -c /tmp/travel.wctheme.zip headunit_adapter/docs/theme-v2/example/*.json
```

将 ZIP 放入车机应用外部文件夹 import_themes，使用“更换主题 → 导入主题”选择。启动时扫描到的新包也会加入库。内置包、正在使用及上一版受保护，点击编辑将创建副本。激活需要显式确认。导出路径位于同一应用外部目录的 exports 下。

## 在车机 App 编辑壁纸

在「主题编辑器 → 壁纸」打开现有背景或新建全屏背景。编辑「官方导航 · 矢量仪表」的副本时，选择「官方导航背景与分隔线」，可单独保留或关闭原有装饰。如果主题包包含单独的车型布局，打开时可选主布局或将指定车型布局复制为独立主题。主布局的修改不会覆盖独立车型布局。图片和 MP4 共用拖动、双指缩放、旋转、镜像、压暗、调色、模糊、渐变遮罩和预设。调整参数会保留原始素材。普通图片节点、地图和外部视频槽各自独立。

- 在「场景」点击白天、夜间、充电或其他场景右侧的「设置」，选择图片或 MP4。点击缩略图可调节画面。点击「完成」返回编辑器，或点「应用到仪表」保存并应用整个主题。顶部的日夜预览只改变仪表外观。
- 点「批量选图或视频」可从本机、U 盘、当前主题或系统选择器一次选取最多 20 项。选两项时默认建议第一项用于白天、第二项用于夜间，确认前可以修改。也可选「在同一场景轮播」，或把多个素材分配给同一场景。在「画面」调整轮播顺序、每项间隔与单项效果。每项默认显示 10 秒，包括视频，间隔可选 5 秒至 1 小时。单独设置一个视频时按视频本身的播放选项循环。
- 可将本地 MP4 放到应用外部目录的 `import_assets/videos/`。建议 1280×480、H.264。单文件最多 16 MiB，长边不超过 1920，短边不超过 1088。播放静音，`fps` 可选 5、10、15、20、30、45、60，默认 15，编辑器预览最多 15 FPS。可设置起止毫秒、倍速、循环和静态封面。
- 45、60 FPS 需要 v1.0.5 或更高版本，v1.0.4 发布版最高 30 FPS。面向旧版制作时可用 Skill 的 `check` 或 `pack` 加 `--max-wallpaper-fps 30` 核对所有布局及轮播项。主题只能指定壁纸上限，实际播放还受视频源、App 目标输出和运行负载影响。
- 新场景自动安排优先级，充电优先于驻车，导航优先于行驶，车辆状态和驾驶模式优先于日夜。同一场景的日夜细分条件优先。支持在「高级」调整顺序或恢复推荐顺序。按顺序采用首个匹配项，未匹配时使用默认壁纸或原背景。格式与参数范围见[壁纸字段和制作示例](../../../.agents/skills/wuling-theme/references/wallpaper.md)。
- 仅对可见背景启动播放，同时最多两路。车况和安全灯变化优先刷新，负载上升时降低壁纸帧率，严重拥塞或视频解码失败时使用静态封面。实际解码能力取决于车机。
- 常规导出保留原始素材、编辑参数和规则。「导出静态兼容版」将日间和夜间壁纸分别渲染为 PNG，视频取封面。车辆状态切换和壁纸可编辑参数仅保留在原主题中。该选项只转换壁纸。其他节点所需的运行时等级仍然保留。

## 坐标和显示规则

- 以设计像素为单位，原点在左上角，X 向右，Y 向下。anchor 按左上至右下排列为 0 到 8。每轴选择起点、中点或终点。子节点绝对位置等于父级原点加局部偏移再加锚点差值。中点差值为父尺寸减子尺寸后除以 2，向零取整。改变普通分组的尺寸保留子节点自身尺寸。组件整体缩放由编辑器换算并写入各子节点。
- 祖先的隐藏、锁定、置顶及条件作用于子树。隐藏或条件失败的节点不显示。锁定只限制编辑。主题同层按 zIndex 升序绘制，等值按 nodes 数组顺序。编辑器反向选取可见项，槽位辅助线不拦截触摸。
- 开启“车速和告警显示在普通视频上方”时，合成顺序为普通主题层 → 普通视频 → 主题置顶层 → 顶层视频。关闭时，普通视频移到主题置顶层上方。顶层视频始终最后合成。详见[视频通道协议](../../android/README.md#2-开放外部视频合成通道)。
- 每个节点含一个主组件，可选一个 Binding 和一个 Visibility。GROUP 表示未挂绘制组件的节点。TEXT 的 format 用 %s 插入内容、%% 表示百分号。固定文字直接使用 format。precision 为 -1 时沿用信号默认格式。颜色接受 #RRGGBB 和 #AARRGGBB。字号为画布像素。imageFit 有 stretch、fit 和 crop。日夜只提供一张图时共用。
- 节点可带 `dynamic` 标记，让该节点在运行时由媒体桥实时内容绘制，而不是烘焙进静态底图。目前支持两个取值：`media.cover`（IMAGE 组件，绘制当前曲目封面，按圆角与 imageFit 裁剪；无曲目或无封面时回退到节点自身资源）与 `media.cover_ambient`（BACKGROUND 组件，绘制由封面实时派生的模糊氛围底图，并叠加随播放漂移的柔光；无封面时回退到 `assetDark`/`assetLight`）。带 `dynamic` 的节点始终按动态层逐帧绘制，并关闭不透明裁剪对其子树的遮挡判断。未识别取值的节点按普通静态节点处理，旧版应用忽略该字段。
- 描边可通过 `borderWidth`（0～64 画布像素，0 为不描边）、`borderColorDark`、`borderColorLight`、`borderOpacity`（0～100，默认 20）描述，沿节点圆角轮廓绘制，用于玻璃胶囊一类的细描边。省略时无描边。
- Visibility.page 为 -1 时常驻，其他取真实页号。condition 支持空字符串、day、night、gear:D、powertrain:EV、on:trunk_open、off:trunk_open、lt:battery.soc:20、gt:vehicle.speed:80 等写法。多个条件可通过父组组合。未开放脚本执行。
- variants 按目标 ID 指向 variants/ 下含 width、height、nodes 的完整布局。选择显式变体后检查比例。同宽高比可映射至实际输出尺寸。缺少必要信号、比例不匹配、存在越界或无常显置顶车速时保留草稿并拒绝应用。不同机型须验证显示和信号，不能仅凭解析成功判断兼容。

## 图形、状态样式和行为

运行时 4 仍使用 V2 布局。把 `effects` 写在 `components` 数组里的绘制项上，`Binding` 和 `Visibility` 保留为独立项。适用类型包括 `TEXT`、`IMAGE`、`BACKGROUND`、`PROGRESS_BAR`、`ARC_GAUGE`，以及 `NEEDLE`、`TRAIL`、`SEGMENTS`、`POWER_RAIL` 四种仪表。带壁纸或绑定灯位的节点请使用原有专用属性。

### 图形

普通 `BACKGROUND` 可设 `effects.shape`。图形沿用绘制项的 `colorDark`、`colorLight`、`stroke`、`cornerRadius` 和描边。下表中的参数放在 `shape` 里，起始角度 `arcStart` 和弧长角度 `arcSweep` 放在绘制项上。

| `kind` | 设置方法 |
| --- | --- |
| `RECT`、`ELLIPSE`、`ARC` | 矩形、椭圆、圆弧。`filled` 控制填充，填充圆弧得到扇形。 |
| `LINE`、`PATH` | `points` 依次填写 0 到 1 的局部坐标 `[x1,y1,x2,y2,...]`。直线用两个点，路径用 2 至 128 个点。省略时分别采用水平中心线和三角形。填充路径至少需要三个点。 |
| `TICKS` | `count` 设刻度数，`majorEvery` 设主刻度间隔，`length` 设主刻度长度。整圈首尾只画一次。 |
| `SEGMENTS` | `count` 设分段数，`gap` 设间距。可用独立的 `Binding` 绑定数值并在绘制项中设置 `min`、`max`。省略绑定时全部点亮。 |

### 镜像、图片圆角与阴影

在节点的「镜像与阴影」内选择水平镜像 `mirrorX` 或垂直镜像 `mirrorY`，翻转轴穿过节点中心。旋转与缩放继续使用指定的变换中心。镜像车速文字不能作为唯一的常显车速。普通图片调整圆角时会设置 `effects.clipCorners`，半径由绘制项的 `cornerRadius` 指定。未开启裁剪的旧图片保留原外观，实时封面沿用原有圆角规则。

文字、图片、普通背景及除分段条以外的基础图形可配置 `effects.shadow`。阴影跟随实际内容的透明轮廓，图片和背景会在节点内留出投影空间。日夜阴影色支持 `#AARRGGBB`，横纵偏移范围均为 ±64 像素，模糊半径为 0.5 至 32 像素。以下示例为绘制项中的效果对象。

```json
{
  "mirrorX": true,
  "clipCorners": true,
  "shadow": {"colorDark": "#80000000", "colorLight": "#60000000", "dx": 2, "dy": 3, "blur": 4}
}
```

### 状态样式与多状态图片

`states` 按顺序选取第一条满足全部 `conditions` 的规则。最多 64 条，每条最多 16 个不同的非空条件，沿用 `Visibility.condition` 语法。省略条件或传入空列表表示始终满足。未匹配时沿用节点默认属性，设 `hideDefault: true` 可改成隐藏。

例如星光 S 左转向灯有四种门位组合。以下单个 `IMAGE` 绘制项让最具体的组合优先，左转向灯熄灭或车身信号失效时不显示。四张图都需列入资源索引。

```json
{
  "type": "IMAGE",
  "imageFit": "fit",
  "effects": {
    "hideDefault": true,
    "states": [
      {"conditions": ["body:turn_left", "body:front_left", "body:tail"], "assetDark": "assets/left_front_tail.png"},
      {"conditions": ["body:turn_left", "body:front_left"], "assetDark": "assets/left_front.png"},
      {"conditions": ["body:turn_left", "body:tail"], "assetDark": "assets/left_tail.png"},
      {"conditions": ["body:turn_left"], "assetDark": "assets/left.png"}
    ]
  }
}
```

状态可覆盖日夜图片、颜色、偏移 `dx/dy`、宽高和不透明度，也可以通过 `hidden` 隐藏或用 `blinkMs` 指定闪烁周期。日夜只设一张图或一种颜色时两者共用。只有普通背景和图片可换图，只有文字可改 `fontSize` 和 `format`。偏移和宽高只影响当前绘制项。不透明度与原节点和祖先的不透明度相乘。实际转向灯应跟随报文相位，不要叠加本地闪烁。

### 行为

`motions` 每种行为最多一项。以下绘制项把 0 至 240 km/h 映射为绕图片下部中心旋转的指针。另需保留独立的常显车速数字。

```json
{
  "type": "IMAGE",
  "assetDark": "assets/needle.png",
  "effects": {
    "pivotX": 0.5,
    "pivotY": 0.8,
    "motions": [
      {"kind": "ROTATE", "source": "vehicle.speed", "inputMin": 0, "inputMax": 240, "from": -130, "to": 130, "smoothingMs": 150}
    ]
  }
}
```

- `ROTATE` 用度，`TRANSLATE_X`、`TRANSLATE_Y` 用像素，`SCALE` 用倍数，`OPACITY` 用 0 至 100 的百分数。变换中心 `pivotX/pivotY` 按节点宽高归一化，默认在正中。
- `source` 使用数值信号的 V2 ID。`inputMin` 必须小于 `inputMax`，超出范围的读数按端点处理。缺值时停用该项变换。省略信号时，`durationMs` 为 0 表示固定在 `from`，正值表示按周期从 `from` 到 `to` 循环。`smoothingMs` 控制平滑时间。
- `BLINK` 和文字专用的 `SCROLL` 只用计时器，省略或清空 `source`。周期单位为毫秒，可选 100 至 600000。0 表示使用默认周期，闪烁为 1000，滚动为 5000。
- 主车速应始终可见、置顶、保留 `%s`。带运动、滚动、闪烁、隐藏或改变显示范围的车速节点不能单独满足常显车速校验。请检查日夜三位数车速、告警和视频交叠区域。

## 统一仪表组件库

在主题编辑器点「＋ 新建」或「更换绘制组件」，可按分类或名称搜索。基础文字的「数据源」、数值表的「数值」和节点的「条件」共用信号字典。仪表组件沿用现有分组、分页、置顶、保存和导入导出流程。

| 分类 | 可用组件 |
| --- | --- |
| 安全 | 巡航灯及设定速度、车辆与驾驶辅助中文提示、多状态指示灯、胎压告警、驾驶辅助、安全顶栏、官方三态安全顶栏、路面中文提示、接管、后碰撞、车道偏离与变道指示 |
| 车辆 | 车型车模及门灯、动力与就绪状态、能源、综合续航、充电、智驾道路、前方目标、官方左翼、官方右翼和官方导航背景 |
| 导航 | 全幅地图（MAP_FULLBLEED，1280×480 真全屏自绘）、全景、转向、车道、限速、红绿灯、电子眼与提醒、剩余行程、路况、服务区、当前道路 |
| 音乐 | 播放卡片、封面、曲名与歌手、同步歌词（默认三行）、进度、官方智能副舱 |
| 日期和行程 | 日期、行程卡片、官方总里程与小计 |
| 仪表 | 动态指针、弧形拖尾、分段电量条、双向功率条 |

在「模拟车况」选择 F510C、F510S、F410S 或 EQ100，切换巡航、告警、充电、智驾和接管，或单独开关车门与车灯。模拟车况、示例路线和示例媒体仅供编辑预览。实际主题读取车辆、导航桥及音乐桥提供的数据。巡航和弹窗等事件组件只在收到对应状态时出现。未收录的提示保留编号。车模根据车身字独立显示四门、尾门和灯光。纯电车只显示纯电续航，插混车的综合续航取纯电与燃油续航之和。

### 官方导航组件

复制或导出「官方导航 · 矢量仪表」后，可分别编辑背景 `NAV_BACKDROP`、左翼 `NAV_LEFT_WING`、中央全景 `NAVIGATION`、右翼 `NAV_RIGHT_WING`、副舱 `NAV_BAY`、里程 `NAV_ODO` 和顶栏 `NAV_TOP_BAR`。在 1280×480 的空白画布中添加这些组件时会沿用官方位置。背景默认锁定，可在图层中解锁。旧副本保留原布局。

- 应用主题前，请保留一个常显且视频置顶的左翼，或一个符合相同要求的车速数字。三态顶栏会按灯位展开。全屏视频仅保留灯位。
- `NAVIGATION` 与 `NAV_LANES` 共用官方道路、车模、智驾目标和提示避让逻辑。独立的 `ASSIST_ROAD` 不依赖导航连接。也可单独摆放 `FRONT_TARGET`、`ROAD_MESSAGES`、`TAKEOVER`、`REAR_WARNING`、`LANE_DEPARTURE`、`LANE_CHANGE`。图标按车型和有效信号出现，未知目标不画猜测图标。
- `NAV_BAY` 与官方导航共用副舱设置。方向盘翻页遵循面板顺序、隐藏项和媒体可用性。告警优先，解除后恢复。主题已使用有效分页条件或分页卡片时，按键优先翻主题页，以免一次切换两处。
- 副舱、`MUSIC` 和 `LYRICS` 支持上一句、当前句和下一句。当前长句随播放进度横向滚动。媒体只提供单行时，仅显示可用的一行。

在 V2 节点的 `components` 数组中使用 `INSTRUMENT`。以下片段展示按驾驶模式切换配色、绑定车速的指针。

```json
[
  {"type": "INSTRUMENT", "component": "NEEDLE", "min": 0, "max": 180, "modeTint": true},
  {"type": "Binding", "source": "vehicle.speed"}
]
```

- 组件标识见 [layout.schema.json](layout.schema.json) 中的 `component`。原厂多状态灯 `INDICATOR` 还需指定单个 `lampKey`。使用 `hv_ready` 表示 READY，`hv` 表示高压上电。
- 显示条件见 [signals.json](signals.json) 中的 `instrumentConditions`。条件区分大小写，`drive:E` 为经济，`drive:e` 为经济+。车身信号无效时，开和关两种条件均不成立。
- 旧版应用无法识别 `INSTRUMENT`。交换包含此组件的主题时，接收端也需要支持本组件库。导入旧主题时保留原有节点，需要的仪表组件可自行添加。

### 官方模板保留的绘制与信号

官方模板将可调整的文字、图片、进度等展开为普通子节点。需要车型判断、原车图标、动态避让或告警优先级的子节点仍用 `INSTRUMENT`。编辑已有布局时请保留这些子节点的 `component` 与 `visual` 配对。

| `component` | `visual` | 保留的能力 |
| --- | --- | --- |
| `NEEDLE` | `native.needle.blade` | 椭圆表盘或非线性油表的指针杆 |
| `TRAIL` | `native.trail.band`、`native.trail.tip` | 动态拖尾和端点，需保持量程一致 |
| `POWER_RAIL` | `native.power.rail` | 沿用功率方向校验的双向柱 |
| `CRUISE` | `native.cruise.indicator`、`native.cruise.ring` | 巡航工作灯和速度环 |
| `ENERGY` | `native.fuel` | 原车油量图标 |
| `ALERTS` | `native.alert.vehicle`、`native.alert.assist` | 车辆和辅助驾驶两路提示 |
| `ASSIST_ROAD`、`NAV_LANES` | `native.road.*` | 共用投影和避让的独立道路图层，旧包的 `native.road.surface` 仍兼容 |
| `NAV_TOP_BAR`、`SAFETY_BAR` | 分别用 `native.top.lamps`、`native.safety.lamps` | 原车灯带、挡位等 |
| `NAV_BAY` | `native.bay.spectrum`、`native.bay.progress` | 播放频谱和进度光效。旧包的 `native.bay.alerts` 继续绘制胎压页、故障详情和翻页提醒 |

文字、图片和图形也可以使用专用绘制。官方左翼、右翼、总里程和小计分别使用 `native.dial.*`、`native.energy.*`、`native.odo.*` 以保留原厂光效、字形和动态间距。限速牌的外圈、底色和数字分别使用 `native.nav.limitRim`、`native.nav.limitFace`、`native.nav.limitLabel`。分段条使用 `native.gauge.segments` 保留未点亮轨道。以上标识随对应节点保存，不依赖本地组件库。

- 副舱音乐组和行程组分别使用 `media:bay.music` 与 `media:bay.trip` 条件。它们读取副舱当前选中的面板。请保留承载副舱行为的 `NAV_BAY` 子节点，并检查主题分页是否占用方向盘翻页键。
- 油表数字可绑定 `vehicle.fuel_gauge_percent`。插混车油量有效时，它按原车分段刻度换算成整数百分比。绘制原车油量条仍用 `fuel.bars` 和 0 至 100 的量程，避免重复换算。
- `NAVIGATION`、`NAV_LANES`、`ASSIST_ROAD` 的道路绘制项在 `params` 中接受 `roadGlow`、`roadDashCount`（3 至 12）、`roadCarScale`（0.7 至 1）。路面、虚线、引导线、边界、推荐车道底色分别使用 `roadPavement`、`roadDash`、`roadRail`、`roadEdge`、`roadWash` 后接 `Dark` 或 `Light`。省略时跟随色板。车辆报告的智驾标线和告警颜色仍由车辆状态决定。
- `native.road.ego` 可指定 `assetDark` 和 `assetLight` 的整车图。只提供一张时会复用。定位和缩放由道路投影处理。使用整车图会停用原厂门灯叠加，清除两张图片即可恢复。
- `MAP_FULLBLEED` 可选 `nav.fullbleed` 全幅或 `nav.card` 圆角卡片。`params` 中的 `carWidth`、`carHeight`、`carGround` 使用 1280×480 地图坐标。`showLimit`、`showTrafficLight`、`showCamera`、`showFooter` 和 `showCruiseHud` 控制限速、红绿灯、电子眼、行程和巡航提示。

### 内置车模展开

内置部件按车型放在 `components/car/<车型>/layout.json`。图片坐标相对原始车身，`assets/` 对应内置素材资源根目录，图层顺序与门灯条件由同一份文件提供。

转换独立 `CAR` 节点时，F510S 生成 31 个 `IMAGE`，F510C 生成 26 个 `IMAGE`。两种车模都另有一个地面阴影。F410S 和 EQ100 使用各自的内置车模。如需转换为独立图层，请先在自定义车模中选择「套用内置素材 / 导入 ZIP」并选择对应车型，再转换组件。云朵的贯穿灯随尾门打开而隐藏。导航道路内随透视变化的车模仍由道路节点绘制。

- `native.car.part` 使用包内原始 PNG。各图可以有不同的尺寸。相同层级按布局顺序绘制。保留 `params` 里的原始矩形、偏移和缩放参数，编辑位置与大小时调整节点的 `transform`。这样可以保留光束、轮胎接地点和非整数像素采样位置。
- `native.car.shadow` 使用独立的 `BACKGROUND` 绘制渐变阴影。门灯由各图的 `effects` 和 `body:`、`body_off:` 组合条件控制。车身信号失效时保留闭门姿态。分享时会带上暂时隐藏的图片。
- 原生节点和已转换的旧图层保持原样。直接展开内置车模可保留全部原始部件。下节的等尺寸要求适用于自定义素材套件。

## 自定义车模

`INSTRUMENT` 的 `CAR` 组件默认按车型显示内置车模。自定义时设 `params.source` 为 `custom`，由主题提供图片。只需要一张车身底图。工作室允许暂存没有底图的草稿，应用、导出及导入自定义车模时需要底图。接收主题的应用需支持该功能，旧版可能仍显示内置车模。

```json
{
  "type": "INSTRUMENT",
  "component": "CAR",
  "params": {
    "source": "custom",
    "body": "assets/car/body.png",
    "doors": {
      "front_left": {
        "open": "assets/car/front_left_open.png",
        "close": "assets/car/front_left_close.png"
      }
    },
    "lights": { "brake": "assets/car/brake.png" },
    "combinations": { "brake+tail": "assets/car/brake+tail.png" }
  }
}
```

### 素材 ZIP

在车模属性中导入素材 ZIP。压缩包内只放图片，按文件名自动分配图层，可含子目录。完整主题使用「我的主题 → 导入主题」，需包含三份 JSON 和资源索引。工作室导出完整主题时会生成资源索引，带上未亮的灯、组合图及暂时切回内置的自定义配置。

| 图层 | 文件名示例 | 可用名称 |
| --- | --- | --- |
| 车身底图 | `body.png` | `body`，只画固定部分 |
| 车门 | `front_left_open.png`、`tail_close.png` | `front_left`、`front_right`、`rear_left`、`rear_right`、`tail`，加 `_open` 或 `_close` |
| 车灯 | `low_beam.png`、`brake.png` | `low_beam`、`high_beam`、`turn_left`、`turn_right`、`position`、`rear_fog`、`brake`、`reverse`、`ambient`（云朵贯穿灯） |
| 组合图 | `body+tail.png`、`turn_left+front_left+tail.png` | 车身或灯名后接一个或多个 `+门名`，每扇门只能指定一次 |

- 所有图片使用同一宽高和原点，保留透明边距。支持 PNG、WebP、JPEG，叠加层推荐透明 PNG。整个车模在节点矩形内等比居中，位置和尺寸由节点统一控制。单图最多 16 MiB、8,388,608 像素。素材 ZIP 解压总量最多 88 MiB，完整主题另有总量限制。
- 绘制顺序为车身、各扇门、车灯。每扇门只画对应状态的图，每盏灯只在亮起时绘制，未配置的图层跳过。转向灯跟随报文相位。F510C、F510S、F410S 和 EQ100 支持门灯信号。自定义车模在信号失效时只画基础车身，和有效的全零帧有别。
- 组合图替换单个图层。例子中的 `brake+tail` 只在尾门打开且刹车灯亮时替换普通刹车灯。额外打开其他车门不会取消匹配。优先匹配门数最多的图，数量相同时按门位掩码从小到大选择（左前 1、右前 2、左后 4、右后 8、尾门 32）。无匹配时使用普通图。
- 例如要让左转向灯随左前门和尾门改变位置，可以准备 `turn_left.png`、`turn_left+front_left.png`、`turn_left+tail.png`、`turn_left+front_left+tail.png`。同一组合调换门名顺序仍算重复。
- 从「套用内置素材 / 导入 ZIP」生成的星光 S 模板为 144 × 190，星光为 140 × 121。替换其中一层时保持原尺寸。整套重新制作时可以选择其他尺寸。

## 验证

在 headunit_adapter/android 下运行 `gradle :core-theme:testDebugUnitTest :app:assembleDebug :demo-client:assembleDebug :app:lintDebug`。常规单元测试覆盖节点和文件包逻辑。两个带外部素材的测试分别检测 local_oem_themes/f510s_oem_1to1.wctheme.zip 及环境变量 CLUSTER_TEST_EXPORT 指向的实机导出包。仅在缺少相应文件时跳过。这两项测试使用的样本分别为原车 81 节点包和由它修改后导出的 81 节点、68 资源包。
