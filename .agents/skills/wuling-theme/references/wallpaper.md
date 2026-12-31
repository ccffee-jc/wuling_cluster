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
- App 壁纸编辑预览最高 15 FPS。技能的 Android 模拟截图取静态封面。车机同时最多启动两路可见壁纸视频，播放上限取样式与动态限额的较小值。负载上升时可以继续以较低帧率播放。发送退避、连续编码失败或持续严重拥塞会触发 10 秒封面保护，压力持续时保护可以延长。

整机「编码性能与访问安全」的目标输出帧率范围为 10 至 60，默认 30。App 保存用户设置的目标帧率、自动或手动 JPEG 模式及手动画质（55 至 95），切回自动仍保留手动值。运行时根据最近最多 16 个成功匹配的逐帧确认耗时的第 75 百分位调速，普通档上限可取 60、50、45、40、35、30，拥塞时可降至 25、20、15、10。临时降档不改用户偏好。**35、40、50 只出现在这里的调速档位中，不可写成壁纸档位。** 观察效果时对照[投屏性能读数](signals.md#投屏性能读数)。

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
