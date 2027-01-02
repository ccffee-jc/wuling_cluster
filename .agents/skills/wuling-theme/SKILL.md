---
name: wuling-theme
description: "从空白或已有主题制作、分层编辑、检查、预览并打包五菱仪表 V2 主题。用于星光 F510C、星光 S F510S、宝骏云海 F410S 和云朵 EQ100 的可编辑仪表、信号查询、官方组件拆分、状态动画、视频壁纸帧率、投屏性能读数、车模及 .wctheme.zip 导入排障。维护 wuling_cluster 或同步上游时用于核对主题能力与 Skill 是否一致。"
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
python -B "$tool" list templates
python -B "$tool" list shapes
python -B "$tool" list motions
python -B "$tool" list colors
python -B "$tool" list categories
python -B "$tool" list signals 胎压
python -B "$tool" list signals 歌词
python -B "$tool" list signals --category app
python -B "$tool" list numeric --category nav
python -B "$tool" list conditions 巡航
python -B "$tool" list numeric
python -B "$tool" list conditions 跟车
python -B "$tool" list lamps
```

- APP 的 99 个固定入口共用 `list components`。含 9 个基础节点、多状态图片、1 个车速组预设、7 种图形、48 个原生仪表和 33 个官方模板。`list basic`、`list shapes`、`list instruments`、`list templates` 可分开查。当前源码目录含 574 个数据绑定、389 个数值源、266 个固定条件和 8 种条件表达式。新加的宝骏信号需要配套基座，旧版应用可用范围请以对应版本的目录为准。
- 要编辑组件内部时先读 [分层、状态与行为](references/layers.md)。用 `add 草稿 TPL_MUSIC --id song` 直接生成可编辑音乐卡片，用 `expand 草稿 节点ID` 转换已有原生仪表。用 `tree 草稿 --root song` 取得真实子 ID，再 `edit`。保持原生布局更新时用 `MUSIC`。单独做一张卡片用 `new-component`，成组复用用 `group`、`fit`、`resize`、`save-component`、`insert`。图形、状态、行为和角色色可用 `--state`、`--motion`、`--effects`、`--role` 调整。
- `list categories` 统计当前信号目录。按 `--category` 查各类 `signals` 和 `numeric`，用 `list conditions` 查固定条件与模板。参考 [信号、条件和素材联动](references/signals.md) 区分仪表、导航、媒体与 App 状态。主题只展示 App 公开的数据，无法直接调用所有 App 功能。区分目录支持、模拟验证与实车实际提供。
- `variant 工作目录 F410S` 复制主布局作为单独的云海变体。按实时车型切换局部内容用 `--condition model:F410S`，云朵全布局用 `variant 工作目录 EQ100`，局部用 `--condition model:EQ100`，贯穿灯用 `--condition state:eq100_ambient`。云朵按纯电设计。
- `add` 将组件直接加入草稿。`node` 仅打印 JSON，模板与 `SPEED_GROUP` 返回节点数组，单节点返回对象。重复添加同一组件时自动生成不同 ID，显式 ID 重名会报错。
- `edit` 修改原节点。`edit --replace` 换成任意单节点基础、图形或仪表组件并保留位置和条件。`--set` 可重复指定属性，`--parent` 指定父级，`--page` 和 `--condition` 控制显示。`skin` 可给独立车模导入整套车身与门灯素材。
- `wallpaper` 给 `BACKGROUND` 或 `NAV_BACKDROP` 设置纯色、渐变、图片及 MP4 壁纸。支持无损裁剪、调色、遮罩、日夜和驾驶状态联动。MP4 需要独立封面。当前支持 5、10、15、20、30、45、60 FPS，默认 15。用 [壁纸工具](references/wallpaper.md) 区分素材、节点帧率、绘制模式和实车表现。当前基座首次投屏默认固定 30 FPS，已选的自动、固定 30 或固定 60 保留。App 导入高帧率视频时可另生成无声的 30 FPS 副本，原文件保留。固定档支持符合条件的 29.97、30 FPS 和高帧率视频直接读取 YUV。用[投屏性能读数](references/signals.md#投屏性能读数)核对实际取帧路径、缓存和灯区保护。
- 用户需要观察投屏时，按[投屏性能读数](references/signals.md#投屏性能读数)分别绑定绘制目标、实际绘制、发送和回执频率。绘制模式、JPEG 画质和全屏投屏色彩由基座设置。主题不能修改这些选项。对比预览与仪表色彩时，先核对[投屏色彩设置](references/signals.md#全屏投屏色彩)。可给 `render_theme.py` 加 `--performance-samples` 检查两组模拟数值的排版。
- 生成工作流程、属性、分组、素材、分页规则见 [编辑器用法](references/studio.md) 和 [数据与布局规则](references/authoring.md)。大批量生成时可深拷贝 `references/studio.json` 的 `basic`、`states`、`presets` 和 `references/catalog.json` 的 `components`、`shapes`。UTF-8 写回，保持 ID 唯一和正确的父子关系。
- 场景壁纸至少需要运行时 3、App 1.0.2（10002）。新绘制层、状态行为、角色色、告警与副舱信号、云朵专用资料、油表比例、能量流数据绑定或新增油耗绑定需要运行时 4、App 1.0.4（10004）或更高版本。上/下第 2 至 4 句歌词和歌词省略号需要运行时 5、App 1.0.4（10004）。
- 原生混动能量流 `ENERGY_FLOW` 和透明叠加地图 `NAV_MAP` 需要运行时 5、App 1.0.5（10005）。45、60 FPS 壁纸和[五个新增导航信号](references/signals.md#导航通道与缺值)也需要 App 1.0.5，沿用各自的运行时要求。打包按主布局、全部变体和必需信号提升清单下限，详见[版本要求](references/authoring.md#文件和容量)。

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
# 目标车机仅支持最高 30 FPS 壁纸时，检查主布局、变体和全部轮播项
python -B "$tool" check work/preview.wctheme.zip --max-wallpaper-fps 30
```

1. 草稿阶段允许零节点、暂缺车速、图片待选。成品必须通过不带 `--draft` 的严格检查，每个布局都需有常显置顶的数字车速或具备相同能力的左翼。核对告警、显示条件、变体、图层、素材和分页。布置表盘时允许合理重叠，仍要目视确认。
2. 有匹配的本地 Android 构建和依赖时，按 [模拟导入与预览](references/preview.md) 运行 `scripts/render_theme.py`。检查四车型日夜、三位车速、巡航多方向灯、电子眼、开门、充电、七类目标、无媒体、失联、告警和五个主题页。缺少环境时明确仅完成静态检查，说明缺项。模拟截图不证明实车信号、外部视频或方向盘按键正常。
3. 用新文件名生成成品，如 `python -B "$tool" pack work/draft outputs/travel.wctheme.zip --preview work/shots/F510C-adas.png`。无实渲预览时省略 `--preview`。对最终 ZIP 再 `check`，有条件时复验导入。
4. 交付主题、预览和实际验证范围。用户可停车后在 App「更换主题 → 导入主题 → 预览与管理 → 应用」使用。保留 `.wctheme.zip` 扩展名，导入与启用是两个步骤。

## 维护项目时同步 Skill

1. 每轮修改项目或拉取上游新提交后，核对本轮差异对信号、车型、编辑器、主题格式、渲染、预览和版本兼容的影响。以目标分支已经包含的源码为准。只读分析时仅报告差异，未合并的功能不列为已支持。
2. 用相同源码的 Debug 编译结果运行 `python -B "$scripts/sync_catalog.py" --check`。其中 `$scripts` 为技能的脚本目录，安装版另传 `--android-root` 指向 `headunit_adapter/android`。比对数据目录、模板、车模、壁纸档位和 V2 布局规范。此检查不能代替核对源码中的行为、版本门槛和默认值。
3. 有差异时同步仓库 Skill、脚本、预览样例和相关规范。需要重新生成目录时才省略 `--check`。复核生成差异，再运行检查和受影响的主题用例。用 `python -B -m unittest discover -s "$scripts/../tests"` 验证打包与版本兼容性。已安装本机副本时先核对其独立改动，再同步并复验。不把本机路径、测试产物或备份装入分发包。
