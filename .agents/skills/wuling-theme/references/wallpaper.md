# 壁纸设置

在主布局或指定的车型变体中，给一个 `BACKGROUND` 或 `NAV_BACKDROP` 节点添加壁纸。默认空白主题先新建背景，已有官方导航副本直接选背景组件。独立的外部视频槽只接收外部画面。

## 例子

```powershell
python -B "$tool" add work/draft BACKGROUND --id wall
python -B "$tool" wallpaper work/draft wall --source "work/山景.jpg" --set dim=38 --set zoom=1.3 --set offsetX=-0.2
python -B "$tool" wallpaper work/draft wall --append --source "work/海景.jpg" --interval-seconds 15
python -B "$tool" wallpaper work/draft wall --item 2 --set dim=28
python -B "$tool" wallpaper work/draft wall --when day --kind gradient --set color=#E4ECF4 --set endColor=#C9E3DD
python -B "$tool" wallpaper work/draft wall --when parked+night --source work/loop.mp4 --poster work/poster.jpg --set fps=10 --set dim=40
python -B "$tool" wallpaper work/draft wall --when parked+night --set startMs=500 --set endMs=3500 --set speed=1.25
python -B "$tool" wallpaper work/draft wall --when navigation --kind solid --set color=#172334
python -B "$tool" wallpaper work/draft wall --when cruise+night --kind solid --set color=#102637
python -B "$tool" check work/draft --draft
```

用 `--variant F510C` 指定变体。`--source` 复制素材并保留原文件，后续编辑同一条件时省略来源便能沿用旧素材。视频需明确给出一张图片作 `--poster`，用于未播放、降载和模拟场景。新条件默认排在最前，`--first` 可提升已有条件，`--remove` 移除当前条件。官方导航的环境光和分隔线由 `--decorations on` 或 `off` 控制。

## 设置和检查帧率

在主布局中设置视频上限可用第一条命令。第二条命令把 F510S 变体里已有轮播的第二项改为 45 FPS。最后两条分别检查已打包主题和在打包前限制目标档位，按目标车机选用。

```powershell
python -B "$tool" wallpaper work/draft wall --source work/loop.mp4 --poster work/poster.jpg --set fps=60
python -B "$tool" wallpaper work/draft wall --variant F510S --item 2 --set fps=45
python -B "$tool" check work/preview.wctheme.zip --max-wallpaper-fps 30
python -B "$tool" pack work/draft work/compatible.wctheme.zip --max-wallpaper-fps 30
```

- 视频上限可选 5、10、15、20、30、45、60 FPS，省略时为 15。修改上限不会插帧、转换视频或改变 App 的投屏设置。把视频改成图片、纯色或渐变时，工具会清掉原来的视频播放参数，保留调色与裁剪。
- 目标为 v1.0.4 发布版时选 30 或更低。45、60 FPS 需要包含 `b3cbc9c` 帧率改动或具备同等能力的基座。场景壁纸的清单下限仍从运行时 3 起算，单看版本号或运行时无法保证支持高帧率。
- 默认检查会提示高帧率所在的布局、节点、场景和轮播序号。指定 `--max-wallpaper-fps` 后遇到超限项就报错，打包时不生成文件。第一项直接显示场景名，后续项从 `[2]` 起。旧版也校验静态样式显式写入的 `fps`。此参数只检查壁纸档位，其他组件和信号仍需核对版本。
- App 壁纸编辑预览最高 15 FPS。技能的 Android 模拟截图取静态封面。车机同时最多启动两路可见壁纸视频。
- App 导入时可勾选生成 30 帧副本，默认关闭。按整段平均帧率判断，超过 30 FPS 的素材经车机转成无声 AVC 副本，保留原文件、分辨率和方向。副本仍要通过文件大小和时长校验。原片不超过 30 FPS 时按原流程导入。Skill 的打包命令不转码。

## 车机绘制模式

本地测试版在「编码性能与访问安全」中提供「绘制模式」。该偏好保存在车机上，导入主题时不会随包切换。未保存或设置无效时默认固定 30 FPS。已有的自动、固定 30 和固定 60 选择会保留。能导入 60 FPS 视频壁纸的旧版基座也可能没有此选项。

| 模式 | 绘制与壁纸 |
| --- | --- |
| 自动 | 沿用用户的目标帧率，按回执调节绘制上限。负载增大时，壁纸可降到 15、8 或 5 FPS。连续严重卡顿时会切换到封面至少 10 秒。 |
| 固定 30 FPS（默认） | 约每 33.3 毫秒调度一次绘制，适合先测试持续播放。 |
| 固定 60 FPS | 约每 16.7 毫秒调度一次绘制，适合检查高帧率视频和复杂主题的性能。耗电和发热可能上升。 |

固定模式下，回执延迟本身不会触发壁纸降帧或封面保护。绘制与传输分开，实际绘制、发送和仪表解码都可能低于目标。抽样回执、关键状态优先、发送失败和内存保护仍生效。支持温度监测的系统在严重发热时可临时降载。切回自动可继续使用原来的目标帧率。

压测时保持同一主题、相同素材和倍速，分别记录各档的[投屏性能读数](signals.md#投屏性能读数)。例如使用 60 FPS 原片和 1 倍速时，若节点仍用默认 15 FPS，即使选择固定 60，壁纸每秒也最多取 15 帧。先将该场景对应的节点或轮播项设为 `fps=60`，再对比各档。固定 30 时，60 FPS 的视频会按时间戳选取部分源帧，保持正常播放速度。源视频仍可能解码 60 帧，若要减少源解码量，可对比 30 帧副本。

固定投屏、正常负载时，以下两类素材可尝试从硬件解码器直接读取 YUV。这里的节点帧率指壁纸设置，和投屏绘制档位分开计算。

- 常速 30 FPS 素材要求节点至少 30 FPS。识别范围为 29 ≤ 源帧率 < 31，兼容 29.97 和部分解码器截断后的 29。实际取帧仍按时间戳。
- 高帧率素材要求节点至少 45 FPS，且源帧率乘倍速至少 45 FPS。读不到源帧率时也要求节点至少 45 FPS。

建议用 1280×480 的 SDR 视频和同尺寸节点测试。宽高均为偶数，填充选裁剪或拉伸，保持完全不透明、原尺寸、无旋转、无偏移和镜像。可压暗。需要缩放、模糊或复杂调色时保留设计效果，由 GL 处理。解码器输出不支持的色彩标记、像素格式或取帧失败时，App 会按原进度切回 GL。生成 30 FPS 副本后也要看诊断中的实际取帧路径。

自动模式下用户目标为 30 至 60 FPS，默认 30，旧设置低于 30 时按 30 读取。App 根据最近最多 16 次有效回执的 P75 调速，上限可取 60、50、45、40、35、30。**35、40、50 不可写成壁纸档位。** 早期逐帧确认版的目标范围为 10 至 60，拥塞时可降至 25、20、15、10。JPEG 质量独立设置，切回自动画质仍保留手动值（55 至 95）。

## 同一场景轮播

在同一个 `--when` 场景中用 `--append` 追加图片或带封面的 MP4。单个场景最多 20 项，`--interval-seconds` 设置这一场景的统一切换间隔，默认 10 秒，范围为 5 至 3600 秒。省略 `--item` 时编辑首项，用 `--item 2` 编辑第二项。用 `--remove --item 1` 删除首项，下一项自动补位。单独使用 `--remove` 会删除整个场景。

## 数据规则

- `wallpaper` 放在绘制组件中。其 `decorations` 为布尔值，`rules` 是有序数组，元素为 `{"whenKey":"day","style":{"kind":"solid","color":"#D8E8EF"}}`。取首个匹配项，不能重复条件。未匹配时沿用旧背景。
- 每条规则的 `style` 保留首项，`additionalStyles` 数组按顺序放后续各项，`intervalSeconds` 与 `style` 同级。每项都可独立裁剪、调色和设置播放参数。静态兼容导出和不支持轮播的旧版壁纸读取器取首项，静态视频画面使用其封面。
- 共用的 `default` 始终放在末尾。可单独设 `night`、`day`，也可设 `parked`、`charging`、`driving`、`navigation`、`cruise`、`eco`、`eco_plus`、`normal`、`sport`，后九项支持 `+day` 或 `+night` 后缀，合计 30 个唯一条件。`navigation` 表示路线导航，`cruise` 表示高德道路巡航，车辆定速巡航或 ACC 不触发它。旧版 App 可能无法导入含巡航规则的主题。充电和驻车同时匹配时，将更具体的充电规则排在前面。
- `style.kind` 支持 `solid`、`gradient`、`image`、`video`。图像的 `asset` 与 MP4 的 `poster` 位于 `assets/`。MP4 的 `asset` 在 `videos/`，单文件不超过 16 MiB，长边不超过 1920，短边不超过 1088。建议 1280×480 H.264，播放时忽略音轨。壁纸节点区域最多 2,097,152 像素。
- `pack` 检查主布局和所有车型变体。只要其中一份使用场景壁纸，包内最低要求就会提升至运行时 3、App 1.0.2（10002），布局保持 V2。需要旧版支持时，在新版 App 使用静态兼容导出。它会保留日夜画面，舍去动态视频和车辆状态切换。模拟脚本生成的封面副本仍需运行时 3，使用云朵专属功能等更高版本特性时保留更高下限。

## 可重复使用的 --set 参数

| 参数 | 参数值 |
| --- | --- |
| `fit` | `crop`、`fit`、`stretch`、`center` |
| `zoom`、`offsetX`、`offsetY` | 1 至 5 倍，偏移为 -1 至 1 |
| `rotation`、`flipX`、`flipY` | 0、90、180、270 度，翻转使用 true 或 false |
| `color`、`endColor`、`overlay` | 起始、结束、蒙层颜色，使用 #RRGGBB 或 #AARRGGBB |
| `brightness`、`contrast`、`saturation`、`temperature` | -100 至 100 |
| `dim`、`opacity`、`vignette`、`overlayOpacity`、`shadeAmount` | 0 至 100 |
| `hue`、`blur` | 色相 0 至 360，模糊 0 至 30 |
| `shade` | `none`、`top`、`bottom`、`left`、`right`、`center`、`edges` |
| `startMs`、`endMs`、`loop` | 起止毫秒，结束为 0 时播放到结尾。循环默认 true |
| `fps`、`speed` | 上限 5、10、15、20、30、45、60 FPS，默认 15。需要兼容旧版 App 时选 30 FPS 或更低。倍速 0.5、0.75、1、1.25、1.5、2 |
