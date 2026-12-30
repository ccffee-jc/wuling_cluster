# 可编辑分层、组件复用和状态行为

`$tool` 是 `scripts/wctheme.py` 的路径。示例使用 PowerShell 7。命令按草稿、节点 ID 修改，正式打包前先用 `check` 检查主布局与变体。示例中的素材应使用有权使用的文件。

## 选择绘制方式

| 需求 | 命令和边界 |
| --- | --- |
| 保持原生组件，跟随基座布局升级 | `add work/demo MUSIC`。树中管理一个节点。 |
| 修改歌名、歌词、封面等内部元素 | `add work/demo TPL_MUSIC --id song`。立即生成普通分组、子节点、条件和绑定，持久化当前布局。 |
| 编辑主题中现有原生组件 | `expand work/demo 原生节点ID`。保持位置、层级、分页和已有子项。先从副本开始，避免反复转换。 |
| 自建组件 | 用 `GROUP`、基础节点、图形和模板组合。`group`、`fit`、`resize`、`save-component` 和 `insert` 支持跨主题复用。 |

`list components` 列出 97 个固定入口。`list templates` 查 32 个原生对应模板及纯布局 `TPL_ALERT_SUMMARY`。`list shapes` 查 7 个图形。`list basic` 含 9 个基础节点及 `STATE_IMAGE`。`list instruments` 查 46 个原生仪表。`list presets` 查车速组。用户的「我的组件」随本机变化，不计入固定入口。`node` 可先输出 JSON，成组的节点返回数组。

### 例一，从空白新增音乐卡和告警摘要

```powershell
python -B "$tool" new work/demo --name "分层练习"
python -B "$tool" add work/demo BACKGROUND --set cornerRadius=0
python -B "$tool" add work/demo SAFETY_BAR
python -B "$tool" add work/demo SPEED_GROUP --id speed --box 60 168 240 180
python -B "$tool" add work/demo TPL_MUSIC --id song --box 350 154 460 196
python -B "$tool" tree work/demo --root song
python -B "$tool" edit work/demo song_song_title --set fontSize=28 --role ink
python -B "$tool" add work/demo TPL_ALERT_SUMMARY --id alarm --box 860 138 360 106
python -B "$tool" add work/demo SHAPE_SEGMENTS --id charge --bind battery.soc --box 875 308 330 30 --set effects.shape.count=24
python -B "$tool" check work/demo --boxes
python -B "$tool" pack work/demo work/layers.wctheme.zip
python -B "$tool" check work/layers.wctheme.zip
```

`tree` 打印节点 ID、标签、实际绘制类型、绑定、条件和画布坐标。`edit --box` 使用父级局部坐标，并受九宫格锚点影响。先查树，再改具体节点。重复插入、嵌套或 ID 冲突会生成不同子 ID。`edit --replace` 仅支持单节点，模板请另行添加。

### 例二，保留原车逻辑并修改分层

```powershell
python -B "$tool" new work/road --name "分层道路" --base nav
python -B "$tool" expand work/road nav_bay
python -B "$tool" expand work/road navigation
python -B "$tool" tree work/road --root navigation
python -B "$tool" expand work/road navigation_nav_lanes
python -B "$tool" tree work/road --root navigation_nav_lanes
python -B "$tool" check work/road
```

- 展开导航全景后再展开道路与车道引导，得到 16 个绘制层。独立 `TPL_ASSIST_ROAD` 有 13 个绘制层。它们各有一个额外根分组。可在对应的绘制层设置 `--set params.roadDashCount=8`、`--set params.roadCarScale=0.9`、`--set params.roadGlow=true`。虚线段数 3 至 12，自车缩放 0.7 至 1。专用绘制层 `native.*` 由基座计算，保留原组件类型和参数，导航待机的专用道路层不适合重复展开。
- 自车层 `native.road.ego` 配置 `assetDark`、`assetLight` 后显示整张车辆图片，门灯联动会停用。需要逐个控制门灯时，使用独立 `CAR`。例如 `expand work/demo car --model F510C` 会将车模固定为选定车型并复制所需图片。要自动切换车型可保留原生 `CAR`，或为不同布局分别指定 `--variant` 和 `--model`。云海和云朵的展开按项目的图层和裁剪规则生成，实际门灯时序仍需实车核验。
- 智能副舱展开后含根在内 86 个节点。故障详情和手动翻页后的提醒分开，建议保留各页原始条件。`alert.active` 代表存在告警，`alert.takeover` 代表告警正在抢占副舱，两个值可能不同。见 [信号说明](signals.md)。采用独立副舱翻页时避免再增加主题页拦截按键。
- 信号、告警优先级、路面投影和灯带绘制仍由基座提供。单个原生仪表拆分前已绑定专用绘制效果时，保留原节点或先在副本中移除效果。未展开的旧主题可照常使用。

## 组合、缩放、另存和插入

从独立组件开始可以使用下面的命令。默认根 ID 为 `root`，`add` 和 `insert` 默认放在根下。对 `save-component` 导出的目录也可以直接 `tree`、`edit` 和 `check --draft`。独立组件目录无需伪造整套仪表清单或添加车速，插入主题后再做整屏检查。

```powershell
python -B "$tool" new-component work/library/battery --name "电量卡" --size 320 110
python -B "$tool" add work/library/battery TEXT --id value --box 0 0 320 60 --bind battery.soc --set "format=%s%%" --role ink
python -B "$tool" add work/library/battery SHAPE_SEGMENTS --id bar --box 8 70 304 24 --bind battery.soc --state '{"conditions":["le:battery.soc:20"],"colorDark":"#F39A22","colorLight":"#A25010"}'
python -B "$tool" tree work/library/battery
python -B "$tool" check work/library/battery --draft
```

下面从例一中的主题另存组件，并在另一主题中插入。

```powershell
python -B "$tool" group work/demo right alarm charge --label "告警与电量"
python -B "$tool" fit work/demo right
python -B "$tool" resize work/demo right 320 180 --mode uniform
python -B "$tool" save-component work/demo right work/library/status
python -B "$tool" new work/second --name "复用示例" --base basic
python -B "$tool" insert work/second work/library/status --id status --box 780 144 380 220
python -B "$tool" check work/second
```

- 合成保留实际位置和上级的显示条件。若跨越具有不同条件或透明度的父组，会新建继承这些规则的中间分组。被锁定的节点或上级应先确认能否解锁。`fit` 按静态子节点范围重算分组框，不包含动画路径。`uniform` 以宽度等比缩放，高度随原比例计算。`free` 同时指定宽高。`container` 只调容器，子级锚点仍会生效。只想平移时用 `edit --box` 保持原来的宽高。
- 保存的目录含一棵以选中节点为根的子树和引用素材。外层父级规则不随子树复制，需要时将父组一同保存。单个组件草稿不要求常显车速，分享给车机时须在完整主题内补齐并 `pack`。插入会重建 ID、复制素材，同路径不同内容将改名，原组件目录与副本互不影响。该目录供 Skill 复用，不直接写入车机「我的组件」。分享包保留可编辑分组，接收方可在 APP 内重新合成。
- `--variant F510S` 可以用于编辑、展开、保存、插入、调整大小和查树。先用 `variant work/demo F510S` 创建该变体。新增变体是当前主布局快照。

## 图形、动画和配色

```powershell
python -B "$tool" list motions
python -B "$tool" list colors
python -B "$tool" add work/second SHAPE_PATH --id hand --box 478 226 106 12 --role turn --set effects.shape.points=[0,0,1,0.5,0,1] --set effects.pivotX=0 --motion '{"kind":"ROTATE","source":"vehicle.speed","inputMin":0,"inputMax":240,"from":-130,"to":130,"smoothingMs":120}'
python -B "$tool" add work/second TEXT --id alert_text --box 390 385 360 40 --bind alert.title --role sub --condition eq:alert.active:1 --state '{"conditions":["state:tire_warning"],"colorDark":"#FFBD46","colorLight":"#905000","fontSize":28}' --motion '{"kind":"SCROLL","durationMs":5400}'
python -B "$tool" edit work/second alert_text --set effects.states.0.fontSize=30
python -B "$tool" check work/second
```

| 设置 | 说明 |
| --- | --- |
| 图形 | `SHAPE_RECT`、`SHAPE_ELLIPSE`、`SHAPE_LINE`、`SHAPE_PATH`、`SHAPE_ARC`、`SHAPE_TICKS`、`SHAPE_SEGMENTS`。线段用两对归一化坐标，路径最多 128 对，数值 0 至 1。分段条绑定数值，`effects.shape.count` 范围 2 至 360。 |
| 状态 | `--state` 可重复，最多 64 条。`conditions` 内最多 16 个条件且必须同时成立，按顺序取第一条匹配项。空条件会匹配所有帧。可设置日夜色、图片、偏移、尺寸、透明度、隐藏、闪烁、文字格式和字号。`--clear-states` 清除状态，`--set effects.hideDefault=true` 在未匹配时隐藏。 |
| 动画 | `--motion` 以 `kind` 为键增加或替换一整条行为。`ROTATE` 角度，`TRANSLATE_X`、`TRANSLATE_Y` 设计像素，`SCALE` 比例 0.01 至 16，`OPACITY` 百分数 0 至 100。`BLINK`、`SCROLL` 使用周期且不绑定数值源，滚动仅用于文字。`durationMs` 为 0 或 100 至 600000，`smoothingMs` 为 0 至 60000。`--clear-motions` 清除全部行为。 |
| 完整效果 | `--effects "@work/style.json"` 替换整个效果对象，`--effects -` 删除效果，含图形本身。`--state`、`--motion` 也支持 `@文件`，可避开旧版 PowerShell 的 JSON 引号问题。选择性编辑用 `--set effects.motions.0.to=120` 等路径。还支持 `pivotX`、`pivotY`、`mirrorX`、`mirrorY`、图片 `clipCorners`，以及兼容节点的 `shadow`。 |
| 配色 | `--role ink` 等角色写入 `params.colorRole` 和对应日夜基准色，跟随 APP 蓝色或金色方案。再用 `--set colorLight=#153551` 只覆盖日间颜色。`--role -` 解除联动并保留当前颜色。驾驶模式强调色独立使用 `modeTint` 与 `accentColor`。 |

多状态图片先复制素材，再添加节点，例如 `add work/demo STATE_IMAGE --id warn --state '{"conditions":["state:tire_warning"],"assetDark":"assets/low.png","assetLight":"assets/low-day.png"}'`。默认隐藏未匹配状态。`--effects` 中可写 `{"shadow":{"dx":2,"dy":3,"blur":4,"colorDark":"#80000000","colorLight":"#60000000"}}`。效果仅用于支持它的绘制节点。常显数字车速不要使用移动、闪烁、镜像或隐藏，动画指针另建图层。

真实导入与日夜、黄金配色、手动翻页、胎压告警的测试方法见 [预览说明](preview.md)。检查分层前后可使用同版本引擎及同一场景截图对比。
