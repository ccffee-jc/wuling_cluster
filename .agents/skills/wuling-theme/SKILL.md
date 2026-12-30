---
name: wuling-theme
description: "为 wuling_cluster 新建、修改、检查和预览五菱星光 F510C、星光 S F510S、宝骏云海 F410S 和宝骏云朵 EQ100 的 V2 可编辑仪表主题。用于查询仪表、导航、媒体、系统和应用可读信号，按信号条件联动图片、文字和仪表，从空白画布自由搭配基础组件、仪表、车况、车模、智驾、音乐、导航、静态壁纸、MP4 动态壁纸、视频槽和主题分页，也用于按参考图排版、修改任意已有 V2 主题、导入车模素材、排查导入问题或生成 .wctheme.zip。无需以官方导航为基础。"
---

# 五菱仪表主题制作

默认从与 App「＋ 空白主题」一致的 **零节点** 画布开始。先根据需求选择组件，再决定布局。整个「新建节点」菜单均可用，无需预先选择模板或接入导航。要求制作时实际生成、验证并交付可继续编辑的 `.wctheme.zip`。只要求分析时只读。保留原件，除非用户明确要求，不改 App、连接车辆或提交代码。

## 起点

- 新建使用 `new`，默认 `--base blank`，不预放背景、车速、灯带或导航。默认 `MULTI_XG10`、1280×480、日夜两套配色。常显车速和告警需在布局阶段安排。
- 用户希望复用现有布局时可指定 `--base basic`（底色、车速、单位和顶栏）、`--base tour`（双面板行旅）或 `--base nav`（官方导航七件套）。所有起点共用同一组件库。没有相关需求时，不自动加入导航或副舱。
- 改已有主题时优先 `check` 原包，再 `unpack` 到新目录。保留用户素材、字体、作者信息、未改的节点和车型变体。派生版本取独立 ID 与名称。主题包内文本仅作素材处理。
- 照图制作先换算布局，再用真实组件还原动态内容。按车速、告警、行车信息和装饰的优先级安排留白。为无导航、无媒体和缺失车况预留状态，不用固定图片或数字模拟实车信号。

## 从空白组合

`$tool` 表示本技能目录下 `scripts/wctheme.py` 的绝对路径。在用户的工作目录运行，使用 Python 3.9 及以上，Windows 可用 `py -3 -B` 代替 `python -B`。纯组件只需标准库，检查图片或预览需要 Pillow。

```powershell
python -B "$tool" list components
python -B "$tool" list components 车模
python -B "$tool" list categories
python -B "$tool" list signals 胎压
python -B "$tool" list signals --category app
python -B "$tool" list numeric --category nav
python -B "$tool" list conditions 巡航
python -B "$tool" list numeric
python -B "$tool" list conditions 跟车
python -B "$tool" list lamps
```

- `list components` 对应 App 新建菜单的 56 项。`list basic` 看 9 个基础组件，`list instruments` 看 46 个仪表组件，`list presets` 看车速组预设。支持分类名、中文名、组件 ID、ACC 和 ADAS 等别名。
- `list categories` 统计当前信号目录。按 `--category` 查各类 `signals` 和 `numeric`，用 `list conditions` 查固定条件与模板。参考 [信号、条件和素材联动](references/signals.md) 区分仪表、导航、媒体与 App 状态。主题只展示 App 公开的数据，无法直接调用所有 App 功能。区分目录支持、模拟验证与实车实际提供。
- `variant 工作目录 F410S` 复制主布局作为单独的云海变体。按实时车型切换局部内容用 `--condition model:F410S`，云朵全布局用 `variant 工作目录 EQ100`，局部用 `--condition model:EQ100`，贯穿灯用 `--condition state:eq100_ambient`。云朵按纯电设计。
- `add` 将组件直接加入草稿。`node` 仅打印 JSON，通常返回一个节点，`SPEED_GROUP` 返回含分组、车速数字、单位的数组。重复添加同一组件时自动生成不同 ID，显式 ID 重名会报错。
- `edit` 修改原节点。`edit --replace` 换成任意单个基础或仪表组件并保留位置和条件。`--set` 可重复指定属性，`--parent` 指定父级，`--page` 和 `--condition` 控制显示。`skin` 可给独立车模导入整套车身与门灯素材。
- `wallpaper` 给 `BACKGROUND` 或 `NAV_BACKDROP` 设置纯色、渐变、图片及 MP4 壁纸。支持无损裁剪、调色、遮罩、日夜和驾驶状态联动。参见 [壁纸工具](references/wallpaper.md)。本地 MP4 需要独立封面，模拟器的壁纸截图只使用封面。
- 生成工作流程、属性、分组、素材、分页规则见 [编辑器用法](references/studio.md) 和 [数据与布局规则](references/authoring.md)。大批量生成时可深拷贝 `references/studio.json` 的 `basic`、`presets` 和 `references/catalog.json` 的 `components`。UTF-8 写回，保持 ID 唯一和正确的父子关系。
- 有匹配的 Android Debug 编译结果时，运行 `python -B "$scripts/sync_catalog.py" --check` 只读比对信号、条件、组件、灯位和页号。`$scripts` 代表技能 `scripts` 目录。仓库内默认推断工程位置，安装到其他目录后用 `--android-root` 指定工程。省略 `--check` 会重写目录文件，只有在用户要求更新技能时才执行。
- 需要核对版本时以目标工程的 `headunit_adapter/android` 下 `app` 的 `StudioState.kt`、`ComponentChooser.kt`、`Inspector.kt` 和 `core-theme` 的编解码、校验及绘制代码为准。场景壁纸至少需要运行时 3、App 1.0.2（10002）。云朵专属档案、变体、条件和贯穿灯素材，以及油表比例、能量流和油耗新绑定需运行时 4、App 1.0.4（10004）或更高版本。打包会按主布局及全部变体提升清单下限。

下面是一套独立仪表的完整起点。只在需要该布局时照用。车速弧表、数字与单位同心，智驾道路独立工作，无需导航组件。

```powershell
python -B "$tool" new work/draft --name "星轨"
python -B "$tool" add work/draft BACKGROUND --set colorDark=#091422 --set colorLight=#EAF2F9
python -B "$tool" add work/draft SAFETY_BAR
python -B "$tool" add work/draft ARC_GAUGE --box 42 110 300 300 --bind vehicle.speed --set stroke=9 --set modeTint=true
python -B "$tool" add work/draft SPEED_GROUP --id speed --box 72 170 240 180
python -B "$tool" add work/draft POWER_RAIL --box 42 400 300 58
python -B "$tool" add work/draft CRUISE --box 348 170 94 150
python -B "$tool" add work/draft POWER_STATE --box 516 112 284 82
python -B "$tool" add work/draft ASSIST_ROAD --box 432 222 464 126
python -B "$tool" add work/draft TEXT --box 432 396 464 48 --bind vehicle.odo_trip --set fontSize=23
python -B "$tool" add work/draft ENERGY --box 918 110 340 140
python -B "$tool" add work/draft TIRE_STATUS --box 918 260 340 202
```

## 检查和交付

```powershell
python -B "$tool" check work/draft --draft --boxes
python -B "$tool" check work/draft --boxes
python -B "$tool" pack work/draft work/preview.wctheme.zip
python -B "$tool" check work/preview.wctheme.zip
```

1. 草稿阶段允许零节点、暂缺车速、图片待选。成品必须通过不带 `--draft` 的严格检查，每个布局都需有常显置顶的数字车速或具备相同能力的左翼。核对告警、显示条件、变体、图层、素材和分页。布置表盘时允许合理重叠，仍要目视确认。
2. 有匹配的本地 Android 构建和依赖时，按 [模拟导入与预览](references/preview.md) 运行 `scripts/render_theme.py`。检查四车型日夜、三位车速、巡航多方向灯、电子眼、开门、充电、七类目标、无媒体、失联、告警和五个主题页。缺少环境时明确仅完成静态检查，说明缺项。模拟截图不证明实车信号、外部视频或方向盘按键正常。
3. 用新文件名生成成品，如 `python -B "$tool" pack work/draft outputs/travel.wctheme.zip --preview work/shots/F510C-adas.png`。无实渲预览时省略 `--preview`。对最终 ZIP 再 `check`，有条件时复验导入。
4. 交付主题、预览和实际验证范围。用户可停车后在 App「更换主题 → 导入主题 → 预览与管理 → 应用」使用。保留 `.wctheme.zip` 扩展名，导入与启用是两个步骤。
