# Wuling Cluster 主题包 V2

车机读取一个 UTF-8 JSON 和二进制资源组成的 ZIP。压缩包根部直接放 manifest.json、layout.json、resources.json，图片放 assets/，TTF 或 OTF 放 fonts/。可附加 preview.png 和 variants/。路径使用正斜杠，相对于包根目录。包里不需要 Android 类名、绝对路径或编辑器状态。

- [清单约束](manifest.schema.json) 规定 ID、版本、目标尺寸与 requiredSignals。schemaVersion 固定为 2，minRuntime 指格式能力等级。内容版本 version 单独管理。
- [场景约束](layout.schema.json) 定义有序的 nodes 数组。parentId 为空表示根级，其余必须引用同一包中的节点 ID。ID 唯一、无环、最多 32 层、1000 个节点。
- [资源约束](resources.schema.json) 定义相对路径、字节数、SHA-256。V2 使用资源路径作为 ID。导出仅携带场景与变体所需文件。摘要用于检查传输完整性。
- [信号字典](signals.json) 给出通用字段 ID、旧键以及 F510S 的灯与分页。车速使用 km/h，功率 kW，里程 km，电量 %，胎压 kPa，胎温 °C。轮位 0、1、2、3 分别为左前、右前、左后、右后。
- [最小示例](example/layout.json) 展示分组、车速、单位、灯带和能量条。示例使用系统字体，无外部资源。

## 在仓库根目录打包示例

```bash
python3 -m zipfile -c /tmp/travel.wctheme.zip headunit_adapter/docs/theme-v2/example/*.json
```

将 ZIP 放入车机应用外部文件夹 import_themes，使用“更换主题 → 导入主题”选择。启动时扫描到的新包也会加入库。内置包、正在使用及上一版受保护，点击编辑将创建副本。激活需要显式确认。导出路径位于同一应用外部目录的 exports 下。

## 坐标和显示规则

- 以设计像素为单位，原点在左上角，X 向右，Y 向下。anchor 按左上至右下排列为 0 到 8。每轴选择起点、中点或终点。子节点绝对位置等于父级原点加局部偏移再加锚点差值。中点差值为父尺寸减子尺寸后除以 2，向零取整。改变父尺寸保留子节点自身尺寸。
- 祖先的隐藏、锁定、置顶及条件作用于子树。隐藏或条件失败的节点不显示。锁定只限制编辑。主题同层按 zIndex 升序绘制，等值按 nodes 数组顺序。编辑器反向选取可见项，槽位辅助线不拦截触摸。
- 开启“车速和告警显示在普通视频上方”时，合成顺序为普通主题层 → 普通视频 → 主题置顶层 → 顶层视频。关闭时，普通视频移到主题置顶层上方。顶层视频始终最后合成。详见[视频通道协议](../../android/README.md#2-开放外部视频合成通道)。
- 每个节点含一个主组件，可选一个 Binding 和一个 Visibility。GROUP 表示未挂绘制组件的节点。TEXT 的 format 用 %s 插入内容、%% 表示百分号。固定文字直接使用 format。precision 为 -1 时沿用信号默认格式。颜色接受 #RRGGBB 和 #AARRGGBB。字号为画布像素。imageFit 有 stretch、fit 和 crop。日夜只提供一张图时共用。
- 节点可带 `dynamic` 标记，让该节点在运行时由媒体桥实时内容绘制，而不是烘焙进静态底图。目前支持两个取值：`media.cover`（IMAGE 组件，绘制当前曲目封面，按圆角与 imageFit 裁剪；无曲目或无封面时回退到节点自身资源）与 `media.cover_ambient`（BACKGROUND 组件，绘制由封面实时派生的模糊氛围底图，并叠加随播放漂移的柔光；无封面时回退到 `assetDark`/`assetLight`）。带 `dynamic` 的节点始终按动态层逐帧绘制，并关闭不透明裁剪对其子树的遮挡判断。未识别取值的节点按普通静态节点处理，旧版应用忽略该字段。
- 描边可通过 `borderWidth`（0～64 画布像素，0 为不描边）、`borderColorDark`、`borderColorLight`、`borderOpacity`（0～100，默认 20）描述，沿节点圆角轮廓绘制，用于玻璃胶囊一类的细描边。省略时无描边。
- Visibility.page 为 -1 时常驻，其他取真实页号。condition 支持空字符串、day、night、gear:D、powertrain:EV、on:trunk_open、off:trunk_open、lt:battery.soc:20、gt:vehicle.speed:80 等写法。多个条件可通过父组组合。未开放脚本执行。
- variants 按目标 ID 指向 variants/ 下含 width、height、nodes 的完整布局。选择显式变体后检查比例。同宽高比可映射至实际输出尺寸。缺少必要信号、比例不匹配、存在越界或无常显置顶车速时保留草稿并拒绝应用。不同机型须验证显示和信号，不能仅凭解析成功判断兼容。

## 统一仪表组件库

在主题编辑器点「＋ 新建」或「更换绘制组件」，可按分类或名称搜索。基础文字的「数据源」、数值表的「数值」和节点的「条件」共用信号字典。仪表组件沿用现有分组、分页、置顶、保存和导入导出流程。

| 分类 | 可用组件 |
| --- | --- |
| 安全 | 巡航灯及设定速度、车辆与驾驶辅助中文提示、多状态指示灯、胎压告警、驾驶辅助、安全顶栏 |
| 车辆 | 车型车模及门灯、动力与就绪状态、能源、综合续航、充电 |
| 导航 | 全幅地图（MAP_FULLBLEED，1280×480 真全屏自绘）、全景、转向、车道、限速、红绿灯、电子眼与提醒、剩余行程、路况、服务区、当前道路 |
| 音乐 | 播放卡片、封面、曲名与歌手、同步歌词、进度 |
| 日期和行程 | 日期、行程卡片 |
| 仪表 | 动态指针、弧形拖尾、分段电量条、双向功率条 |

在「模拟车况」选择 F510C 或 F510S，切换巡航、告警、充电或单独开关车门与车灯。模拟车况、示例路线和示例媒体仅供编辑预览。实际主题读取车辆、导航桥及音乐桥提供的数据。巡航和弹窗等事件组件只在收到对应状态时出现。未收录的提示保留编号。车模根据车身字独立显示四门、尾门和灯光。纯电车只显示纯电续航，插混车的综合续航取纯电与燃油续航之和。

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

## 验证

在 headunit_adapter/android 下运行 `gradle :core-theme:testDebugUnitTest :app:assembleDebug :demo-client:assembleDebug :app:lintDebug`。常规单元测试覆盖节点和文件包逻辑。两个带外部素材的测试分别检测 local_oem_themes/f510s_oem_1to1.wctheme.zip 及环境变量 CLUSTER_TEST_EXPORT 指向的实机导出包。仅在缺少相应文件时跳过。这两项测试使用的样本分别为原车 81 节点包和由它修改后导出的 81 节点、68 资源包。
