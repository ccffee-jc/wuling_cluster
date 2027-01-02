# 主题编排速查

## 选择组件

[信号与联动](signals.md) 说明了如何定位字段和配置图片。以匹配版本的 `catalog.json` 为准。`components` 包含仪表初始节点，`signals` 是可绑定源，`numeric` 是数值子集。`lamps` 提供灯位键，`lamp.*` 另提供可读数值。`conditions`、`conditionLabels` 和 `conditionPatterns` 供查条件，`official` 是官方导航七件套。字段与条件区分大小写。新建用 V2 ID，`legacyToWire` 供查旧名。

| 用户目标 | 选用方式 |
| --- | --- |
| 沿用官方导航 | `nav` 已含 `NAV_BACKDROP`、`NAV_LEFT_WING`、`NAVIGATION`、`NAV_RIGHT_WING`、`NAV_BAY`、`NAV_ODO`、`NAV_TOP_BAR`。左翼自带车速、功率和巡航，全景自带道路、车模、提示和目标，避免叠放同一信息。 |
| 从空白加车模 | 用 `CAR` 自动匹配车身和门灯。需要智驾道路和跟车距离用 `ASSIST_ROAD`，需要导航全景用 `NAVIGATION`。仅要前车用 `FRONT_TARGET`。 |
| 分拆导航 | `NAV_TURN`、`NAV_LANES`、`NAV_LIMIT`、`NAV_LIGHT`、`NAV_EVENTS`、`NAV_TRIP`、`NAV_TRAFFIC`、`NAV_SERVICE`、`NAV_ROAD` 按需放置。全幅地图 `MAP_FULLBLEED` 依赖 App 注册对应绘制模块，须留意与置顶信息的关系。 |
| 透明叠加地图 | `add work/draft NAV_MAP --set params.safeTopY=104 --set params.edgeFade=true`。默认 420×260，宽或高小于 40 时不绘制。`safeTopY` 是顶栏下缘在画布上的绝对 Y，默认 104，取非负整数。`edgeFade` 默认开启，设为 `false` 仍会避让侵入地图区域的顶栏。无有效路线时透明。 |
| 智驾与安全 | 按需要安排 `CRUISE`、`ALERTS`、`ROAD_MESSAGES`、`TAKEOVER`、`REAR_WARNING`、`LANE_DEPARTURE`、`LANE_CHANGE`、`DRIVER_ASSIST`、`TIRE_STATUS`。用 `NAV_TOP_BAR` 或 `SAFETY_BAR` 留出固定安全区。选用基础灯带时，给 `LAMP` 指定 `--set lampKey=ALL_STRIP --box 0 0 1280 104 --set topSafety=true`，自身及父级保持常显。单灯用 `INDICATOR` 指定 `lampKey`，READY 用 `hv_ready`，高压指示用特殊键 `hv`。 |
| 动力与能源 | `POWER_STATE`、`ENERGY`、`RANGE`、`CHARGING`、`NAV_RIGHT_WING`。油量原始值 `fuel.bars` 有效范围 0–100，油表指示采用分段映射，不能直接当升数。燃油行可用 `powertrain:PHEV` 条件，功率与功率百分比分别用 `vehicle.power`、`vehicle.power_pct`。 |
| 混动能量流 | 原生组件 `ENERGY_FLOW` 可单独拖拽和缩放，默认 900×30，使用运行时 5。混动 F510S、F510C、F410S 有效时自动显示，纯电、无效值和失联时隐藏。预留区域可用 `missing:vehicle.energy_flow_code` 显示替代内容。发动机图标采用原厂工作指示，箭头为工况示意。 |
| 音乐、行程和翻页 | 智能副舱 `NAV_BAY` 复用音乐、行程和胎压。独立卡片有 `MUSIC`、`TRIP`，也可用 `COVER`、`TRACK`、`LYRICS`、`MUSIC_PROGRESS`。可用[相对句绑定](signals.md#多行歌词)单独排版前后各四句。实际可用句数取决于歌曲的同步歌词。 |
| 自制仪表 | `NEEDLE`、`TRAIL`、`SEGMENTS` 和基础弧表、进度条都要数值源和合理量程。`POWER_RAIL` 仅使用功率百分比。`modeTint` 用于支持模式配色的组件。 |

复合组件由 App 自行绘制。主题能调节点位置、尺寸、可见性，内部字体、间距及颜色取决于该组件实现。如果要求局部改色或调字号，先核对渲染代码，可用拆分组件实现的再拆。保持用户需要的联动和告警能力。

## 可执行的基础布局示例

以下示例复用四个基础节点。从零节点开始可参考 [编辑器用法](studio.md)。先用 `new work/draft --base basic --name "远行"`。把下列 Python 放在工作目录运行，首个参数传入 `wctheme.py` 的绝对路径。每次从新的 basic 目录开始，或先移除将要替换的同名节点。

```python
from pathlib import Path
from copy import deepcopy
import json, sys
cat = json.loads((Path(sys.argv[1]).resolve().parents[1] / "references/catalog.json").read_text("utf8"))
p = Path("work/draft/layout.json")
doc = json.loads(p.read_text("utf8"))
for key, box in [
    ("CAR", (540, 104, 200, 272)),
    ("NAV_ODO", (380, 418, 520, 32)),
    ("NAV_RIGHT_WING", (900, 104, 380, 126)),
    ("NAV_BAY", (936, 230, 304, 220)),
    ("POWER_RAIL", (44, 364, 280, 54)),
]:
    n = deepcopy(cat["components"][key]["node"])
    n["transform"] = dict(zip(("x", "y", "width", "height"), box))
    doc["nodes"].append(n)
p.write_text(json.dumps(doc, ensure_ascii=False, indent=2), encoding="utf8")
```

## 节点和坐标

主布局是带 `nodes` 数组的对象。每个节点有唯一 `id`、`transform` 和 `components`，可设置 `label`、`parentId`、`locked`、`visible`、`topSafety`、`zIndex`。一个绘制组件可搭配至多一个 `Binding` 和一个 `Visibility`。例如只在插混车显示燃油续航的独立文字节点如下。先确认位置空闲。

```json
{
  "id": "fuel_range_text",
  "label": "燃油续航",
  "transform": {"x": 912, "y": 154, "width": 320, "height": 42, "anchor": 0},
  "components": [
    {"type": "TEXT", "format": "燃油续航  %s km", "fontSize": 25, "overflow": "fit", "colorDark": "#E7F6FF", "colorLight": "#162F40"},
    {"type": "Binding", "source": "fuel.range"},
    {"type": "Visibility", "condition": "powertrain:PHEV", "page": -1}
  ]
}
```

- 原点左上，坐标向右、向下增加。`anchor` 按九宫格从左上 0 到右下 8，4 居中。有效位置为父级原点加局部位置及锚点偏移。父组继承隐藏、置顶、条件和锁定，不透明度逐级相乘。同层按 `zIndex` 升序及节点顺序绘制。
- 每个布局必须有常显、可见、有效不透明度大于零且 `topSafety=true` 的 `NAV_LEFT_WING` 或绑定 `vehicle.speed` 且格式含 `%s` 的 `TEXT`。父级和自身不得有显示条件或指定分页。两种模式的车速颜色都要可读。保留单位、三位数空间和顶栏展开高度，避免大面积置顶背景盖住告警。另核对视频层级及车机设置。
- 固定文字原样显示。绑定数据时，`TEXT` 的 `format` 用 `%s` 插值，`%%` 为百分号。`precision` 为 -1 到 4。颜色写 `#RRGGBB` 或 `#AARRGGBB`。多次使用同一组件时换新 ID。普通绘制类型有 `GROUP`、`BACKGROUND`、`IMAGE`、`TEXT`、`ARC_GAUGE`、`PROGRESS_BAR`、`LAMP`、`PAGE_CARD`、`VIDEO_SLOT`。仪表组件的绘制类型是 `INSTRUMENT`。

## 状态、分页和车型

- `Visibility.condition` 为空表示不按状态筛选。可用 `night`、`day`、`gear:D`、`drive:E`（经济）、`drive:e`（经济+）、`state:charging`、`on:turn_left`、`body:front_left` 等。数值阈值写成 `lt:battery.soc:20` 或 `gt:vehicle.speed:80`，只支持数值源。多个条件通过嵌套父组求交集。车身数据无效时开关两种条件都可能不成立。
- `Visibility.page` 缺省或 -1 表示不按页筛选。支持 0、1、2、4、5，跳过 3。选择主题分页时让不同页的卡片复用同一区域，安全信息始终在页外。有效单页条件也可能占用翻页键。使用智能副舱独立翻页时检查所有生效的父组和 `PAGE_CARD`。副舱实际顺序、隐藏项、媒体可用性和告警会影响显示。
- 自动识别档案 `MULTI_XG10` 共用主布局。若要随实际车型区分局部显示，优先用 `model:F510C`、`model:F510S`、`model:F410S` 和 `model:EQ100` 条件，或让内置车模匹配。`manifest.variants` 按显示档案 ID 选择完整的 `variants/*.json`，每份含 `width`、`height` 和 `nodes`。不要依赖车型数据实时切换整个变体。
- 车门有 `front_left`、`front_right`、`rear_left`、`rear_right`、`tail`，分别支持 `open` 和 `close`。灯光有 `low_beam`、`high_beam`、`turn_left`、`turn_right`、`position`、`rear_fog`、`brake`、`reverse`。车模示宽灯键 `position` 与灯带键 `side_marker` 不同。云朵额外支持 `ambient` 贯穿灯，打开尾门时隐藏。
- 自定义 `CAR` 用 `params` 对象，例 `{"source":"custom","body":"assets/car.png","doors":{"front_left":{"open":"assets/fl.png"}},"lights":{"brake":"assets/stop.png"}}`。选配 `combinations` 的键如 `brake+tail`。同一车模全部位图要共用画布尺寸及基准点，透明区域留空。使用内置车模时可省略 `params`。

## 文件和容量

`manifest.json` 中保留 `schemaVersion=2` 和独立 ID。普通主题使用 `minRuntime=2`，有[壁纸规则](wallpaper.md)的主题至少需要 `minRuntime=3`、`minAppVersionCode=10002`、`minAppVersionName=1.0.2`。

普通仪表组件、动态内容和边框至少需要 APP 1.0.2，打包会记录相应下限。`requiredSignals` 只声明主题真正依赖的信号，上限 512 条，不能将整个可用信号目录复制进清单。

以下内容需要 `minRuntime=4`、`minAppVersionCode=10004`、`minAppVersionName=1.0.4` 或更高版本。

- 使用 [分层图形、状态和行为](layers.md)、`native.*` 专用绘制、`params.colorRole`、道路参数或无静态回退的实时封面。
- 使用 `alert.*`、`bay.currentPage`、`media:bay.*` 或 `state:tire_warning`。
- 指定 `modelId=EQ100`、声明 `EQ100` 变体、使用 `model:EQ100` 或 `state:eq100_ambient` 条件，或在独立车模中加入 `ambient` 灯图层或组合。通用主题仅在 `supportedModels` 列出云朵不会因此提高下限。
- 使用 `vehicle.fuel_gauge_percent`、[能量流或油耗新字段](signals.md#能量流和巡航)，包括 `requiredSignals`、绑定和可见条件。发动机状态条件 `state:flow_engine_on` 和 `state:flow_engine_off` 也有相同要求。

`media.lyric_prev_2` 至 `media.lyric_prev_4`、`media.lyric_next_2` 至 `media.lyric_next_4` 或歌词文字的 `overflow=ellipsis` 需要 `minRuntime=5`。最低基座版本号仍为 10004，需同时确认运行时等级。

以下内容需要 `minAppVersionCode=10005`、`minAppVersionName=1.0.5` 或更高版本。

- 原生 `ENERGY_FLOW`、`NAV_MAP` 组件需要 `minRuntime=5`。
- [壁纸](wallpaper.md)显式配置 45 或 60 FPS 需要 `minRuntime=3`。静态样式和轮播项也会检查。
- [五个新增导航信号](signals.md#导航通道与缺值)用于绑定、必需信号或显示条件时沿用 `minRuntime=2`，用于状态条件或动画数据源时按 `effects` 要求使用 `minRuntime=4`。

工具按主布局及所有变体检查。打包会在 ZIP 内提升清单下限，保留更高的版本号。检查已有 ZIP 时声明过低会报错，需先解包再重新打包。

图片放 `assets/` 下，支持 PNG、WebP、JPG、JPEG。普通 `IMAGE` 至少提供 `assetDark` 或 `assetLight`，多状态图片也可只配置状态图。`imageFit` 用 `fit`、`crop` 或 `stretch`。动态封面用 `media.cover`，可提供静态回退图；无回退图时需要运行时 4，并自行安排无封面占位，背景氛围用 `media.cover_ambient`，会增加动态绘制。字体用 `fonts/*.ttf` 或 `fonts/*.otf`，确认字形、来源和使用授权。只需要系统字体时省略 `fontPath`。

`pack` 读取主布局和变体引用，重建 `resources.json`，不收集旧预览、未引用素材或编辑器状态。需要封面时显式传 `--preview`。每份 JSON 最多 4 MiB，单个二进制文件最多 16 MiB，图片最多 8,388,608 像素。整个 ZIP 解压后最多 96 MiB 和 1024 项，工具还为 App 再导出预留空间。使用相对路径和正斜杠。优先小素材，避免不必要的全屏透明图层。
