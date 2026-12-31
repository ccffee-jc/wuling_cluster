# 空白画布与组件编辑

## 使用范围

`new` 初始化空画布和独立的主题 ID。与 App 的新建流程一致，草稿没有预放的组件。导航、音乐、智驾、经典仪表、纯车况或自定义组合都可以独立开始。以下命令中 `$tool` 指向 `scripts/wctheme.py`。各段是独立用法，按布局选用，不要把示例的重叠位置全部照搬。

```powershell
python -B "$tool" new work/empty --name "独立仪表"
python -B "$tool" add work/empty BACKGROUND --set cornerRadius=0
python -B "$tool" add work/empty SAFETY_BAR
python -B "$tool" add work/empty SPEED_GROUP --box 80 134 300 225 --id speed
python -B "$tool" edit work/empty speed_value --set bold=true --set fontSize=128
python -B "$tool" add work/empty CAR --id vehicle --box 540 104 200 272
python -B "$tool" add work/empty ENERGY --box 928 108 320 132
python -B "$tool" add work/empty MUSIC --id right --box 916 248 344 180
python -B "$tool" edit work/empty right --replace TIRE_STATUS --box 908 252 352 210
python -B "$tool" check work/empty --boxes
```

## 基础组件和预设

[分层编辑与状态行为](layers.md) 介绍 `TPL_` 可编辑模板和 `SHAPE_` 图形的添加方法、原生节点拆分、编辑树、独立组件文件夹及跨主题复用。

| 类型 | 用法 |
| --- | --- |
| `GROUP` | 空节点或分组。先创建父节点，子项指定 `--parent 组ID`。新子项默认从父级局部原点开始。 |
| `TEXT` | 固定文字用 `--set "format=行驶里程"`。实时数据使用 `--bind vehicle.trip_km --set "format=%s km" --set precision=1`。换绑会重置格式，同步歌词各句之间换绑保留格式。`--bind -` 恢复固定文字。 |
| `IMAGE` | 先把图片复制到主题的 `assets/`，再用 `--set assetDark=assets/night.png --set assetLight=assets/day.png --set imageFit=fit`。可设 `lampKey`。 |
| `STATE_IMAGE` | 用 `--state` 按条件选图，未命中时默认隐藏。状态素材也会进入资源索引。 |
| `BACKGROUND` | 可设置日夜色、图片、圆角和描边。全屏底默认锁定、层级 -100，需直角时指定 `cornerRadius=0`。透明程度用 `opacity` 控制。 |
| `PROGRESS_BAR` | 数值进度条。例 `--bind battery.soc --set min=0 --set max=100 --set cornerRadius=8`。 |
| `ARC_GAUGE` | 弧形表。例 `--bind vehicle.speed --set arcStart=138 --set arcSweep=264 --set stroke=10`。 |
| `LAMP` | 单灯可选 45 个常规灯位之一。整条灯带建议用 `SAFETY_BAR`，或给 `LAMP` 指定 `--set lampKey=ALL_STRIP --box 0 0 1280 104 --set topSafety=true` 并保持常显。默认 48×48 仅适合单灯。`blinkMs` 为毫秒，左右转向跟随车端相位。原厂多状态单灯用 `INDICATOR`。 |
| `PAGE_CARD` | App 内置分页卡片。按实际页号切换，会占用翻页按键。 |
| `VIDEO_SLOT` | 每个可见视频槽用独立 `slotName`，默认 center。为外部通道提供坐标、尺寸和默认圆角，视频内容及合成次序由外部通道和 App 控制，不能靠主题的分页或透明度开关外部视频。 |
| `SPEED_GROUP` | 仅在根级新建，生成 3 个节点。`--id speed` 得到 `speed`、`speed_value` 和 `speed_unit`。初次指定 `--box` 时子项按比例调整，之后可分别编辑。 |

47 个原生仪表组件由 `list instruments` 查询。`--box X Y W H` 默认用 1280×480 的设计坐标，`--parent` 下为局部坐标。非原生设计画布应显式传坐标和大小。`edit` 保留未指定的属性，`--replace` 保留 ID、层级、几何、显示条件与不透明度，使用新组件的样式和绑定，并保留原有或新组件要求的置顶状态。预设和模板是多节点结构，不可用作单节点替换目标。空白画布没有覆盖全屏的背景时，车速组的数字和单位在日间也使用浅色。更换背景后需核对对比度。

## 属性、分组和变体

- `--set` 形如 `--set label=右仪表 --set zIndex=20 --set locked=false --set visible=true --set topSafety=true --set opacity=90`。每项单独传参，带空格的字段整体加引号。布尔值用小写 true / false。`--set anchor=4` 将锚点设为正中。改变锚点或父级后用 `--box` 明确给出新局部位置，防止画面漂移。`--parent -` 返回根级。
- `--condition` 和 `--page` 对所有基础和仪表组件有效，分组可叠加条件。`--condition always --page -1` 可清除本节点限制。`--variant F510C` 仅写入清单已声明的对应变体。默认只改主布局。用 `variant work/empty F410S` 从当前主布局创建完整变体，再用 `edit work/empty vehicle --variant F410S --box 560 110 180 260` 单独调整。后续主布局修改不会自动同步到已有变体。
- 同层级移序可调整 `zIndex`，等值按 `nodes` 顺序绘制。批量对齐、分布、分组或解组时可直接读写工作副本的 `layout.json`。先用 `check --draft --boxes` 获取世界坐标。保持位置的局部坐标等于原世界位置减去新父级原点及锚点偏移。复制子树需逐个更新 ID、父级和槽名。删除分组前确定保留还是删除子项。重排后重新检查。
- 文字可设 `fontPath`、`fontSize`、`bold`、`align`（left / center / right）和 `overflow`（fit / clip / legacy）。[同步歌词文字](signals.md#多行歌词)还可用 `--set overflow=ellipsis`，需运行时 5。`SCROLL` 优先滚动，要显示省略号先去掉滚动行为。仪表可设 `reverse`、`min`、`max`。切换为油量重置量程为 0–100，其他换绑要复核单位和量程。车速、挡位及重点状态注意日夜对比度和 `accentColor`。开启 `modeTint` 后主题的强调色参与标准模式显示。
- `vehicle.gear_strip`、`vehicle.odo_trip`、`vehicle.soc_range`、`vehicle.odo_short`、`vehicle.powertrain_mode` 和 `vehicle.page_label` 使用内置格式或绘制方式。`vehicle.fault_active` 只检查已识别的故障告警位，返回 0 或 1。READY 单独点亮不会触发，可用 `state:fault_active` 控制显示。原始灯字可用 `vehicle.fault_codes` 查看。要显示车辆提示，优先 `ALERTS` 或 `vehicle.fault_popup`。

## 针对具体用途

文字、图片、灯位、仪表、分组的信号示例见 [信号与联动](signals.md)。

```powershell
python -B "$tool" node TEXT --bind battery.soc --condition lt:battery.soc:20 --set "format=剩余 %s%%"
python -B "$tool" node INDICATOR --set lampKey=hv_ready
python -B "$tool" node LYRICS --page 1 --box 430 306 420 94
python -B "$tool" node MAP_FULLBLEED --box 396 108 488 332 --set visual=nav.card --set params.showFooter=false
python -B "$tool" node IMAGE --set dynamic=media.cover --set assetDark=assets/cover.png
python -B "$tool" skin work/empty vehicle car-art.zip
```

- `node` 仅打印片段。需要落盘时用 `add 工作目录 组件ID`。已存在的元素用 `edit 工作目录 节点ID`。指定 `--set params.字段=值` 可改嵌套对象。选图和字体时先复制有权使用的文件到工作目录，再设置相对路径。
- `MAP_FULLBLEED` 可设 `visual=nav.fullbleed` 或 `visual=nav.card`。卡片版按画布比例居中裁切。项目实现读取 `params.carWidth`、`params.carHeight`、`params.carGround` 以及 `showLimit`、`showTrafficLight`、`showCamera`、`showFooter`、`showCruiseHud` 五个开关。需目标 App 注册相应视觉模块。
- `skin` 针对独立的 `CAR` 组件。车模 ZIP 至少含 `body.png`，可选 `front_left_open.png`、`front_left_close.png`、`brake.png`、`brake+tail.png` 等同尺寸图层。每次导入使用独立素材子目录，最多 512 项，单图 16 MiB，解压合计 88 MiB。替换的是指定车模节点的整套图层。`edit work/empty vehicle --set params.source=builtin` 可改回随车型匹配的内置车模。直接导入单份车模会使该节点在不同车型上共用素材，需要区分外观时分别创建带 `model:F510C`、`model:F510S`、`model:F410S`、`model:EQ100` 条件的节点。
- 宝骏云海与云朵有各自的内置车模。云朵支持日夜前照灯、尾门整车替换图及贯穿灯。自定义车模可使用 `body+tail.png` 和 `ambient.png`，后者映射到 `params.lights.ambient`，尾门打开时自动隐藏。多车型主题可在已有 `vehicle` 节点基础上执行 `variant work/empty EQ100`，再用 `skin work/empty vehicle cloud-art.zip --variant EQ100` 仅替换云朵的车模。
- 需要按键翻自定义页时，可在同一位置分别放置 `MUSIC --page 0`、`TRIP --page 1` 和 `TIRE_STATUS --page 2`。若还希望使用智能副舱的自动跳页策略，则选 `NAV_BAY`，不要同时声明主题页。详见 [数据与布局规则](authoring.md)。
