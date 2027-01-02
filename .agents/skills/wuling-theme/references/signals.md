# 信号与素材联动

`$tool` 指向技能的 `scripts/wctheme.py`。先用 `list categories` 看版本内的全部类别，再筛选具体字段。源码和 App 版本不匹配时，优先核对目标版本的信号表。旧 App 可能拒绝导入含新增字段、条件或壁纸的主题。

```powershell
python -B "$tool" list categories
python -B "$tool" list signals --category vehicle
python -B "$tool" list numeric 胎压
python -B "$tool" list signals 电子眼 --category nav
python -B "$tool" list signals --category app
python -B "$tool" list numeric --category app
python -B "$tool" list conditions 巡航
python -B "$tool" list lamps
```

| 前缀 | 可用信息和边界 |
| --- | --- |
| `vehicle` | 车速、挡位、车辆日期和状态、里程、能耗、门灯、轮胎、智驾、告警及可用的原始字段。未知单位、原始码和声音请求只作诊断。车身门灯位与顶栏灯位可能不同步。 |
| `battery`、`fuel` | 电量、燃油和续航。`fuel.bars` 的 0–100 是原始量程。使用 `powertrain:PHEV` 和 `has:fuel.bars` 过滤无效或无燃油车型。 |
| `lamp` | 各灯位的数值。按亮灭筛选可直接用 `on:turn_left`、`off:turn_left`。`hv_ready` 与 `hv` 区分就绪和高压。多颜色、闪烁和图标请用 `INDICATOR`。 |
| `nav` | 高德道路巡航、路线引导、转向、路口、设施、电子眼、路况、定位、诊断等。`nav.light.*` 取高德灯组，`vehicle.traffic_light` 取车端信号。`CRUISE` 显示车辆巡航状态。不要根据倒计时推算未收到的灯色。 |
| `media` | 歌曲、播放状态、时间、歌词、进度及音乐桥提供的数据。`media.lyric_progress` 显示本句进度百分比。封面使用 `IMAGE` 的 `dynamic=media.cover` 或 `COVER`，氛围背景使用 `BACKGROUND` 的 `dynamic=media.cover_ambient`。 |
| `system`、`app` | 系统日期、时间、应用版本、连接状态及实时性能等。可用 `app.sessionReady`、`app.vehicleFresh`、`app.cpuPercent`、`app.sentQuality`、`app.drawFps` 观察会话、车况、CPU、发送质量和绘制帧率。车端与系统时钟来源不同。应用的操作按钮、管理功能和外部服务仍由 App 提供。 |

## 全屏投屏色彩

「设置 → 连接诊断 → 编码性能与访问安全 → 全屏投屏色彩」适用于官方和自制全屏主题，由基座记住选择。默认「标准 JPEG」使用 0–255 亮度范围，减少混合彩色细线的色度衰减。若实车暗部或高光失去层次，可停车后切到「旧版兼容」对照原有的 16–235 范围和边缘处理。切换会完整重绘一次。没有这个选项的旧基座请按其实际编码路径核对。

主题素材、文字和配色保留原 RGB 值，不要为某一台屏幕统一抬黑、压白或提高饱和度。此选项不改变本机预览、原车画中画或 HUD。灯区仍优先 Q100，4:2:0 仍会让相邻像素共用色度。若彩色细线不清晰，先对照较粗笔画和中性背景。预览与解码样图不能证明仪表面板的最终亮度。

## 投屏性能读数

主题只能读取这些统计。用 `TEXT` 显示数值和文字，用 `list numeric --category app` 核对指针、进度条和数值条件可用的字段。下表列出的字段均可作数值源。

| 要观察什么 | 字段与读法 |
| --- | --- |
| 绘制目标与输入 | `app.frameLimit` 表示当前绘制调度目标。自动模式随调速变化，固定模式正常运行时为 30 或 60。单看这个数无法判断用户选择的模式。`app.vehicleHz` 为车况输入频率，`app.windowMs` 为本次渲染统计窗口的毫秒数。 |
| 绘制与发送 | `app.drawFps`、`app.sendFps`、`app.previewFps` 分别统计绘制、成功写出和本机预览。`app.outputFps` 由协议层另按发送窗口计算。两处发送读数的采样时刻可能不同。 |
| 仪表确认 | `app.confirmation.paced` 为 1 时启用逐帧确认。全屏主题启用抽样回执时为 0，仍有回执。`app.confirmedHz` 为每秒收到的有效回执数，`app.confirmation.outstanding` 为等待回执的帧数，`app.confirmation.waitingMs` 为当前等待时间，`app.confirmation.latestMs` 为最近一次确认耗时。 |
| 延迟与故障 | 结合 `app.delivery.ackSamples` 读 `app.delivery.ackP95Ms`。转向灯变化从接收到写出、到仪表确认分别看 `app.delivery.turnP95Ms`、`app.confirmation.turnP95Ms`。先核对对应的 `app.delivery.turnSamples`、`app.confirmation.turnSamples` 大于 0。另看 `app.delivery.sendFailures`、`app.confirmation.timeouts`、`app.confirmation.rejects`。 |
| 负载与画质 | `app.cpuPercent`、`app.frameP95Ms`、`app.encodeMs`、`app.writeP95Ms` 分别看进程 CPU、帧耗时、编码和写入。`app.loadTier` 是本地降载等级。`app.qualityLimit` 为质量上限，`app.sentQuality` 为已发基础质量。`app.protectedBlocks` 正数表示灯区 Q100 块数，0 表示无保护块，负数表示本帧灯区随整帧降级。 |

`app.sentFrames`、`app.clusterDecodedFrames`、`app.confirmation.total` 和 `app.confirmation.lastAtMs` 虽然显示数字，目录仅支持文字绑定。确认耗时 P75、接收端调速档位、编码路径、静止精修及预编码和覆写次数可在 App 诊断中核对，当前没有对应主题字段。

抽样模式下，连续普通画面每两帧请求一次回执，首帧、转向等关键变化、分段编码探测和静止精修单独确认。不能将回执频率直接翻倍推算实际帧率。诊断页的「仪表解码」按仪表两次上报的累计解码帧数差和运行时间差计算。首次采样、断连或数据过期时显示「—」。此读数与屏幕物理刷新率有区别，目前仅供 App 诊断使用。

主题里的 `app.*` 性能文字约每秒采样一次。若视频停在封面且车况稳定，性能文字本身可能成为主要的重绘来源。`app.frameLimit` 表示当前绘制上限，空闲为 0，仅本机预览时为 10。进程 CPU 的 100% 对应一个逻辑核。灯区 Q100 和整图 JPEG 质量分别统计。

在固定档全屏视频上，静态刻度和未变化的原生胎压、能源卡可复用已画好的像素。车况变化时更新相应卡片，胎压告警、低电量和低油状态直接重绘对应卡片。车速、转向和告警继续使用实时数据。ARM64 设备可在 JPEG 编码时批量跳过量化为零的系数，灯区仍按 Q100 保护。比较 CPU 时请同时检查已发质量、保护块数和实际发送帧率。

以下读数仅在 App 诊断中提供，没有新增主题绑定。

- 分别比较源视频解码、壁纸取帧上限、绘制、编码、发送和仪表解码。按目标跳过表示按时间戳抽帧，例如 60 帧原片在固定 30 档正常播放。过期、新帧替换和取消另计。可对比 YUV 或 GL 的分项耗时。
- 编码前合并、借用画面、缓冲复制和复用 JPEG 用来检查重复工作。复用 JPEG 要求整幅转换后的亮度、色度、灯区掩码与画质均一致，复用次数与实际压缩次数分开计算。大范围变化后短暂跳过比较，继续正常编码。借用期间局部重画可能需要复制旧画面。对比各项时保持主题、帧率和画质一致。
- 仪表 USB 检测只读取当前连接对应的接口，无法读取时显示原因。持续检测到 12 或 1.5 Mbps 时提示检查连接，不会自动复位。协商到 480 Mbps 仍需核对发送和仪表解码帧率。

以下示例只打印节点。分别显示调度目标、绘制、发送、回执频率和累计确认数。用 `has:app.confirmedHz` 过滤缺值可以兼容抽样和逐帧两种模式。

```powershell
python -B "$tool" node TEXT --bind app.frameLimit --condition has:app.frameLimit --set "format=目标 %s fps"
python -B "$tool" node TEXT --bind app.drawFps --condition has:app.drawFps --set "format=绘制 %s fps"
python -B "$tool" node TEXT --bind app.sendFps --condition has:app.sendFps --set "format=发送 %s fps"
python -B "$tool" node TEXT --bind app.confirmedHz --condition has:app.confirmedHz --set "format=回执 %s Hz"
python -B "$tool" node TEXT --bind app.confirmation.total --condition has:app.confirmation.total
```

## 导航通道与缺值

四车型、所有主题共用 `nav.*`。两套高德同时运行时，基座按有效数据选择 **官方高德路线导航 > 原厂高德路线导航 > 官方高德巡航 > 原厂高德巡航**。组件直接使用当前快照，主题无需自行判断优先级。

- 仅打开地图、绑定服务或收到导航开始信号，不会顶掉另一套地图的有效引导。当前导航退出或超时后，另一套地图仍有有效数据就立即接替。切换时沿用原始收包时间，已过期的路线不会恢复。
- `nav.guideSource` 表示 AIDL 或广播等通道，`nav.diagnostics.aidlBound` 表示绑定状态。两套地图都可能使用 AIDL，不能据此判断地图版本。原车服务和广播只有在路口匹配时才互补缺项。
- 能识别来源的路线、巡航、灯组和车道按地图分别维护。未携带来源标记的老版平铺广播无法可靠区分发送者。请按每个字段的有效性控制显示。

- 原车 SGMW 接口可提供引导、车道和路况。已核对的德赛西威版可提供下一道路、连续转向、剩余里程与时间、预计到达、服务区、出口和分段路况。分别用 `nav.nextRoadName`、`nav.etaText`、`nav.sapaName`、`nav.exitNameInfo` 等显示。剩余距离以米为单位时用 `nav.routeRemainDis`，直接显示带单位文字用 `nav.routeRemainText`。
- 此版德赛西威接口未提供实时信号灯、车道和电子眼回调。其他通道有有效数据时，`nav:light`、`nav:lanes`、`nav:camera` 可分别显示。分段路况 `nav:traffic` 和剩余红绿灯数 `nav.routeRemainTrafficLightNum` 均不能推算当前灯色或倒计时。
- App 1.0.5 新增五个数值信号，仅在有效路线引导时按上游提供的值显示。`nav.curSegNum` 是当前路段编号，`nav.nextSegRemainTime` 与 `nav.routeAllTime` 分别是下个路段剩余秒数与路线总秒数。`nav.mapSpeed` 和 `nav.roadSpeedRaw` 为地图速度与道路速度原始值，不能代替常显车速 `vehicle.speed` 或限速 `nav.limitedSpeed`。缺值时用 `has:nav.mapSpeed` 等条件隐藏相应文字。
- `NAVIGATION` 提供官方导航全景，`MAP_FULLBLEED` 提供全幅自绘地图，`NAV_MAP` 提供[透明叠加地图](authoring.md#选择组件)。选择组件时以 `list instruments` 为准。定位和路线概览字段不保证能还原整条规划折线。

## 告警和副舱

用 `list signals --category alert` 查 18 个告警字段，`list signals --category bay` 查 `bay.currentPage`，`list conditions 副舱` 查页面状态。`alert.level` 取 0 正常、1 胎压、2 关键故障，`alert.type` 取 `none`、`tire`、`critical`。`alert.count` 将胎压合计为一项。标题、完整信息、副舱简述和前十项明细分别用 `alert.title`、`alert.message`、`alert.summary` 和 `alert.item.0` 至 `alert.item.9`。显示告警摘要可直接放 `TPL_ALERT_SUMMARY`。

`alert.active`、`alert.takeover` 用 1 或 0 表示是否有告警、是否正在抢占副舱。手动翻走后告警可能仍未解除。告警详情用 `media:bay.faults`，提醒用 `media:bay.reminder`，胎压页用 `media:bay.tires`，任一胎压异常用 `state:tire_warning`。`bay.currentPage` 是实际页面 `music`、`trip`、`tires` 或 `faults`，不等于方向盘的翻页计数。分层主题继续由基座判断告警优先级，见 [可编辑组件](layers.md)。

## 云海和云朵的泊车雷达

使用配套新版基座。雷达面板用 `state:parking_radar` 控制显隐，前、后距离用 `vehicle.radar_front_cm`、`vehicle.radar_rear_cm`，分别用 `has:` 条件控制单位。两路距离均为厘米。12 个分区只给颜色状态，不能推算每个分区的距离。

分区信号为 `vehicle.radar_zone_1` 至 `vehicle.radar_zone_12`，0 灭、1 绿、2 黄、3 红。车头向上时从左向右，前排为 9、1、2、3、4、10，后排为 11、5、6、7、8、12。隐藏或无效分区留空。原生导航道路有告警、车道或目标时先画这些内容，自制图层也要为它们留位。`vehicle.rear_sound_requested` 仅表示后方音效请求，不能代替雷达读数。

## 星光、星光 S 和云海的近 50 km 能耗

配套基座支持 F510C、F510S 和 F410S。旧基座可能只为云海提供电耗与综合油耗。用 `has:vehicle.combined_fuel_l_per_100km` 等有效性条件控制读数和单位，保留有效的 0。云朵 EQ100 没有这组数据。

| 主题绑定 | 用途 |
| --- | --- |
| `vehicle.last_50km_electric_kwh_per_100km` | 纯电及混动平均电耗，单位 kWh/100 km，允许负值。`vehicle.avg_electric_raw` 是原始字，例如 571 表示 7.1 |
| `vehicle.last_50km_fuel_l_per_100km` | 混动平均油耗，单位 L/100 km |
| `vehicle.combined_fuel_l_per_100km` | 混动综合油耗，单位 L/100 km。星光 S、云海读独立数值，星光由基座按原车规则折算，主题无需自行计算 |

## 宝骏云海 F410S

- 云海城市领航与其他车型的记忆领航共用 `state:memory_driving`。用 `vehicle.memory_driving` 显示文字，`vehicle.memory_driving_code` 查看原码。自制图标需配合 `model:F410S` 区分含义。
- 在充电中用 `vehicle.charging_power_kw` 和 `vehicle.charge_minutes_remaining`，分别显示功率和预计剩余分钟。仅接枪、已充满或数据无效时隐藏读数。电量条低电量颜色跟随 `on:soc_low`，个性化驾驶模式用 `drive:P`，陡坡缓降用 `state:hdc_green` 或 `state:hdc_red`。

## 宝骏云朵 EQ100

- `model:EQ100` 匹配云朵。按纯电处理，优先展示电量、纯电续航和功率。发动机、油量、燃油续航和油耗组件请仅在混动布局且信号有效时显示。仪表时钟和门灯由云朵专用解码器提供，主题使用标准信号。
- `state:eq100_ambient` 同时要求云朵车身信号有效、贯穿灯亮、尾门关闭。独立车模用 `params.lights.ambient`，独立图片或文字用这个可见条件。不要把贯穿灯当作示宽灯或通用警告灯。
- 原车只有两页或三页的配置，主题仍可编辑五个逻辑页。预览中的 `p4`、`p5` 不代表仪表会上报原生页号 4 或 5。云朵的具体信号和告警需结合对应车辆配置核对。

- 电机转速、电池电压和电池电流分别绑定 `vehicle.motor_speed_rpm`、`vehicle.battery_voltage_v`、`vehicle.battery_current_a`。独立限速用 `state:separate_speed_limit` 和 `vehicle.separate_speed_limit_kmh`，与道路限速、巡航设速分开。车道偏离事件用 `state:lane_departure` 读取原车第 40 号提示，独立等级保持空值。

## 能量流和巡航

- 原生 `ENERGY_FLOW` 需要运行时 5、App 1.0.5。直接绑定下列能量流信号需要运行时 4、App 1.0.4。仅 F510C、F510S、F410S 的有效混动数据有值。纯电、失联或未上报时隐藏，云朵 EQ100 按纯电处理。
- 星光、星光 S、云海混动版用 `vehicle.energy_flow_code` 选择 0–13 的能量流素材。例如 `eq:vehicle.energy_flow_code:3` 只在原厂工况 3 显示。无数据时隐藏图层，工况 0 仍是有效值。
- `vehicle.energy_flow_engine` 显示原厂能量流图中的发动机状态，`vehicle.energy_flow_engine_active` 提供 1 或 0。发动机图标可使用 `state:flow_engine_on` 和 `state:flow_engine_off`。没有有效工况时两个条件都不成立。不要用 EV/HEV 模式替代发动机工作指示，也不要据此推算喷油量。
- `vehicle.cumulative_fuel_l_per_100km` 为星光 F510C 累计平均油耗。`vehicle.instant_fuel_l_per_100km` 只接收独立瞬时读数，目前 XG10 实车帧没有已确认来源。用 `has:vehicle.instant_fuel_l_per_100km` 控制读数和单位同时出现。
- 高德巡航收到明确无秒绿灯时，方向灯条件仍成立，例如 `nav:light.straight.green`。用 `has:nav.light.straight.seconds` 控制数字和秒单位，避免显示 0 秒。巡航车道由 `NAVIGATION`、`NAV_LANES` 和全幅地图按有效车道数据绘制，未指定推荐车道时不高亮。

## 在车机上核对读数

打开「车况数据」中的「查看主题数据」，按字段 ID、旧键或中文名搜索。面板每秒读取一次已有快照，关闭后停止取样。它不启动高德导航，也不主动切歌。仪表告警验证请以实车为准。位置、路线和曲目信息可能涉及个人隐私，分享截图前检查画面。

- 原车上报的页号用 `app.instrumentPage`。`vehicle.cur_page` 在正式画面里跟随主题逻辑分页，车况面板中读取车辆快照。
- `app:connected` 表示 10011 车况通道在线，`app:video` 表示 10010 图像控制通道在线。连接后仍应检查车况新鲜度。
- `vehicle.fault_codes` 是当前已确认故障告警灯的位图，不能替代诊断故障码。查看完整灯字用 `vehicle.lamp_words`。`vehicle.lamp_words_active` 在任意灯字非零时成立，包含 READY。

## 多行歌词

把每句放在独立的 `TEXT` 节点上。`media.lyric_current` 读取当前句，`media.lyric_prev` 和 `media.lyric_next` 读取相邻句。向前或向后再取第 2、3、4 句时追加后缀 `_2`、`_3` 或 `_4`。前奏先显示首句，缺失的相对句留空。原厂只提供单句时仅有当前句可用。歌曲总行数 `media.lyric_count` 和当前行号 `media.lyric_index` 都是读数。

例如为 `TPL_LYRICS` 上下各加一行，保留中间三句的默认样式。给扩展行设置 `has:` 条件和省略号。示例以 420 × 94 的模板为基础，新增两行各预留 26 像素。修改前先确认目标区域有足够空间。

```powershell
python -B "$tool" add work/draft TPL_LYRICS --id verse --box 430 180 420 94
python -B "$tool" add work/draft TEXT --parent verse --id before2 --box 2 -26 416 23 --bind media.lyric_prev_2 --condition has:media.lyric_prev_2 --set fontSize=16 --set align=center --set overflow=ellipsis
python -B "$tool" add work/draft TEXT --parent verse --id after2 --box 2 97 416 23 --bind media.lyric_next_2 --condition has:media.lyric_next_2 --set fontSize=16 --set align=center --set overflow=ellipsis
python -B "$tool" fit work/draft verse
```

每个新增信号和歌词省略号均需要运行时 5。原有三个绑定仍可独立使用。显示条件和状态样式也可以用 `has:media.lyric_next_2` 或 `missing:media.lyric_next_2`，不能用数值比较或作为仪表数值源。换绑相对句时，工具保留文字格式，更新与旧绑定匹配的 `has:` 或当前句的 `media:lyrics` 显示条件，并保留其他自定义条件。当前句改绑邻句时清除随本句滚动。需要覆盖显隐规则时，显式传入 `--condition`。

## 核对本地目录

仓库内先准备对应源码的 Android Debug 编译结果。将 `"$scripts"` 指向技能的 `scripts` 目录，然后执行 `python -B "$scripts/sync_catalog.py" --check`。安装版可追加 `--android-root "路径/headunit_adapter/android"`。检查不一致时说明应用版本和技能目录的差异。仅在维护技能时去掉 `--check` 同步 `references/catalog.json`、`references/studio.json`、模板、车模和工程信号说明，随后重新校验。基础节点和预设见 `references/studio.json`。

## 如何选字段

- `list signals` 的字段可给 `TEXT` 使用。`list numeric` 是可供进度条、指针、弧表和数值比较的子集。布尔状态为数值时，用 `eq:字段:1` 判断开启。`has:字段` 表示数据可用，有效的 0 也可用。`missing:字段` 可显示缺值提示。多个条件可放在父组与子节点，逐级相交。
- 数值比较用 `lt`、`le`、`gt`、`ge`、`eq`、`ne`，依次为小于、小于等于、大于、大于等于、等于、不等于。按字段原单位比较。有效性与是否开启要分别核对。针对浮点量优先使用阈值。文字不能直接和数值比较，查 `list conditions` 选现成条件。
- 独立 `IMAGE` 通过 `--condition` 切换。把素材放进主题目录的 `assets/`，相同坐标叠放条件互斥的图片。`--bind` 不会自动将一个数值转成文件路径。用 `--set assetLight=...` 和 `--set assetDark=...` 配日夜两套图。车身和门灯可整体使用 `skin` 导入。车型差异优先加 `model:F410S`、`model:F510C`、`model:F510S`、`model:EQ100`，只在确定按显示档案加载时使用完整布局变体。
- 下面的 `node` 只打印可用片段。换成 `add 工作目录` 后分别放置并检查冲突。先建立分组，用父条件约束子节点。多向灯组不一定有唯一主灯，逐方向查询 `left`、`straight`、`right` 和 `uturn`。

```powershell
python -B "$tool" node GROUP --id crossing --condition nav:cruise --box 400 110 480 110
python -B "$tool" node GROUP --id left_signal --parent crossing --condition nav:light.left --box 0 0 156 64
python -B "$tool" node IMAGE --parent left_signal --box 0 0 64 64 --set assetDark=assets/red.png --condition eq:nav.light.left.phase:1
python -B "$tool" node IMAGE --parent left_signal --box 0 0 64 64 --set assetDark=assets/green.png --condition eq:nav.light.left.phase:2
python -B "$tool" node IMAGE --parent left_signal --box 0 0 64 64 --set assetDark=assets/yellow.png --condition eq:nav.light.left.phase:3
python -B "$tool" node TEXT --parent left_signal --box 68 0 88 64 --bind nav.light.left.seconds --condition has:nav.light.left.seconds
python -B "$tool" node TEXT --bind nav.camera.name --condition nav:camera
python -B "$tool" node TEXT --bind nav.curRoadName --condition has:nav.curRoadName
python -B "$tool" node TEXT --condition missing:nav.curRoadName --set format=暂无道路
python -B "$tool" node TEXT --bind media.lyric_current --condition has:media.lyric_current
python -B "$tool" node TEXT --bind app.version --condition has:app.version
python -B "$tool" node TEXT --bind system.time
python -B "$tool" node PROGRESS_BAR --bind battery.soc --condition le:battery.soc:20 --set max=100
python -B "$tool" node IMAGE --condition body:front_left --set assetDark=assets/door.png
```

## 验证边界

按 [预览指南](preview.md) 先测有值、缺值、失联、过期与四车型页面布局。模拟输入无法证明某车某版固件、音乐桥或高德实际推送所有字段。原始帧、坐标、目的地和媒体信息按需求使用，分享截图前检查是否含个人信息。不要把未经确认的码解释为车辆故障或控制状态。
