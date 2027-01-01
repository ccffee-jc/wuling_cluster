# XG10 v1 仪表双端口开放通信协议规范（F510S）

本文档定义车机 Android 端与液晶仪表之间通过 USB CDC-NCM 局域网建立的双端口通信协议，适用于车机投屏、自定义画中画、车身数据读取、故障灯监测及方向盘分页按键联动开发。

---

## 1. 网络拓扑与建连模型

| 角色 | IP 地址 | TCP 角色 | 说明 |
| :--- | :--- | :--- | :--- |
| **车机 Android** | `192.168.2.99` | **TCP Server（监听）** | 监听 `0.0.0.0:10010` 与 `0.0.0.0:10011` |
| **液晶仪表** | `192.168.2.100` | **TCP Client（主动连接）** | 仪表上电后 1–2 秒内主动发起连接；锁车下电自动断开 |

- 仅使用 **2 个固定端口**，每条连接均为全双工双向 TCP Socket：
  - **`TCP 10010`（控制与视频流通道）**：双向传输，车机发送开关指令、显示窗口参数与 MJPEG 视频帧，仪表回复 `ACK` 并主动上报会话状态与心跳。
  - **`TCP 10011`（只读车身与显示状态通道）**：仪表在车身信号、故障灯、分页号或显示状态变化时 **≤ 50 ms 主动推送**（静止时每 1 秒推送心跳）；车机向该连接发送任意 1 字节可立即触发一次最新快照回推，但不支持写入控制。
- **车机端工程建议**：
  - 建议对两路已连接 Socket 设置 **5 秒读超时**（正常每 1–2 秒必有心跳包），防止异常掉电下的半开连接；
  - 仪表断开后车机保持 `ServerSocket` 监听并回到 `accept()`，下次上电即可自动无感重连。

---

## 2. 通用帧格式（20 字节固定小端头）

`10010` 与 `10011` 共用同一套小端字节序帧头：

```c
#define XG10_MAGIC    0x30314758U /* "XG10" */
#define XG10_VERSION  1U

typedef struct __attribute__((packed)) {
    uint32_t magic;       /* 固定 0x30314758 */
    uint8_t  version;     /* 固定 1 */
    uint8_t  msg_type;    /* 消息类型，见第 3、4 节 */
    uint16_t flags;       /* bit 2 (0x0004) = FLAG_WANT_ACK */
    uint32_t seq;         /* 递增帧序号 */
    uint32_t payload_len; /* 后续载荷字节数 */
    uint32_t crc32;       /* 保留字段，填 0 */
} xg10_hdr_t; /* 20 字节 */
```

---

## 3. 端口 `10010`：视频流与显示控制协议

### 3.1 消息总览

| `msg_type` | 名称 | 方向 | 载荷长度 | 说明 |
| :---: | :--- | :---: | :---: | :--- |
| `0x01` | `HELLO_TELEMETRY` | 仪表 → 车机 | `56 B` | 建连首包 + 每 2 s 周期上报 + 状态/分页变化 < 100 ms 主动上报 |
| `0x14` | `SET_GATE` | 车机 → 仪表 | `8 B` | 车机端软控制显示总开关（支持持久化恢复与可选 2 秒欢迎水印） |
| `0x10` | `START_SESSION` | 车机 → 仪表 | `0 B` 或 `12 B` | 开启视频解码会话并配置显示模式与左上角坐标 `(x, y)` |
| `0x21` | `VIDEO_MJPEG` | 车机 → 仪表 | `16 B – 384 KB` | 推送单帧 Baseline YUV420 JPEG 视频数据 |
| `0x12` | `PING` | 车机 → 仪表 | `0 B` | 静止画面保活（刷新 3 秒看门狗），仪表回 `ACK` |
| `0x11` | `STOP_SESSION` | 车机 → 仪表 | `0 B` | 停止显示并立即恢复原厂仪表画面，仪表回 `ACK` |
| `0x15` | `CAPTURE_REQ` | 车机 → 仪表 | `0 B` | 按需只读抓取 Layer 1 显存截屏（不受 `allow_disp` 限制） |
| `0x81` | `ACK` | 仪表 → 车机 | `16 B` | 指令/帧处理结果回执 |
| `0x82` | `CAPTURE_DATA` | 仪表 → 车机 | `20,488 B` | Layer 1 显存截屏分片（`8 B` 分片头 + `20,480 B` BGRA，固定 `120` 片） |

### 3.2 `HELLO_TELEMETRY (0x01)` 载荷（56 B）

```c
typedef struct __attribute__((packed)) {
    uint16_t screen_w;       /* 屏幕宽度：1280 */
    uint16_t screen_h;       /* 屏幕高度：480 */
    uint32_t caps;           /* 能力位图，当前为 0x000000FF */
    uint32_t free_heap;      /* 仪表当前空闲堆（字节） */
    uint32_t min_ever_heap;  /* 历史最低空闲堆（字节） */
    uint32_t alloc_count;    /* 内存分配计数 */
    uint32_t free_count;     /* 内存释放计数 */
    uint32_t uptime_ticks;   /* 仪表运行时间（ms） */
    uint32_t vbuf0_addr;     /* 视频缓冲 0 地址 */
    uint32_t vbuf0_state;    /* 缓冲 0 状态（0=空闲, 1=解码中, 2=显示中） */
    uint32_t vbuf1_addr;     /* 视频缓冲 1 地址 */
    uint32_t vbuf1_state;    /* 缓冲 1 状态 */
    uint32_t reconnects;     /* 重连次数 */
    uint32_t decoded_frames; /* 累计成功解码帧数 */
    uint8_t  anim_done;      /* 开机动画是否完成（0=播放中, 1=已完成） */
    uint8_t  active_mode;    /* 位域见下表 */
    uint16_t err_frames;     /* 累计错误帧数 */
} xg10_telemetry_t; /* 56 字节 */
```

- **`active_mode` 位域定义**：
  - `bits[1:0]`：视频显示状态（`0` = 原厂仪表未显示，`1` = 会话已就绪未出首帧，`2` = 正在显示视频）
  - `bits[6:3]`：当前仪表分页号（`0..15`）
  - `bit 7`：显示总开关 `allow_disp`（`0` = 禁止显示，`1` = 允许显示）
- **`caps` 能力位定义（`0x000000FF`）**：
  - `bit 0` 遥测、`bit 1` 全屏 MJPEG、`bit 2` 局部画中画/HUD、`bit 3` 方向盘五分页手势开关、`bit 4` 独立 `10011` 车身通道、`bit 5` 黑白双主题 2 秒欢迎水印、`bit 6` `MSG_SET_GATE` 车机开关控制、`bit 7`（`0x80`）`CAP_FB_CAPTURE` 按需只读 Layer 1 显存截屏。

### 3.3 `SET_GATE (0x14)` 载荷（8 B）

用于车机端持久化记忆恢复或 App 软开关控制仪表显示权限：

```c
#define SET_GATE_MAGIC  0x00CCFFEEU

typedef struct __attribute__((packed)) {
    uint32_t magic;       /* 必须为 0x00CCFFEE，否则返回 err=7 */
    uint8_t  enable;      /* 0=关闭并恢复原厂仪表, 1=开启显示权限 */
    uint8_t  play_splash; /* 0=不播水印直接开启, 1=按原车黑白主题播 2 秒全屏欢迎水印后再回 ACK */
    uint16_t reserved;    /* 填 0 */
} xg10_set_gate_t; /* 8 字节 */
```

- 当 `enable == 1` 且 `anim_done == 0`（原厂开机动画未播完）时，仪表拒绝并返回 `ERR_BUSY (3)`；车机应等待 `TELEM` 中 `anim_done == 1` 后再下发。
- 当 `enable == 1, play_splash == 1` 时，仪表先全屏展示 **2.0 秒**对应黑/白主题的 `power by #ccffee` 欢迎画面，结束后再返回 `ACK (err=0)`，车机收到后立即发送 `START_SESSION` 即可无缝切入视频流。

### 3.4 `START_SESSION (0x10)` 载荷（0 B 或 12 B）

载荷为空（0 B）时等价于全屏独占模式 `(x=0, y=0, keep_layer1=0)`；带 12 B 配置结构体时可自由控制显示模式与窗口位置：

```c
typedef struct __attribute__((packed)) {
    uint16_t x;           /* 视频窗口左上角 X 坐标（0..1279，建议偶数） */
    uint16_t y;           /* 视频窗口左上角 Y 坐标（0..479，建议偶数） */
    uint8_t  keep_layer1; /* 0=全屏独占, 1=矩形画中画开窗, 2=全屏暗底抠图HUD */
    uint8_t  l1_alpha;    /* 原厂 UI 亮度系数（0=默认不变, 1..64） */
    uint8_t  l0_alpha;    /* keep_layer1=2 时为暗底抠图阈值（1..255, 默认 24）；其余模式 0=默认, 1..64 */
    uint8_t  flags;       /* 填 0 */
    uint32_t blend_reg;   /* 保留，填 0 */
} xg10_start_cfg_t; /* 12 字节 */
```

- **窗口位置与尺寸规则**：
  - 显示位置 `(x, y)` 由 `START_SESSION` 指定；
  - 显示宽高 `(w, h)` **自动跟随后续 `VIDEO_MJPEG` 帧的图像分辨率**；
  - 须严格满足 **`x + w ≤ 1280`** 且 **`y + h ≤ 480`**，推荐 `w`、`h` 均为 **16 的倍数**；
  - 推荐居中画中画布局：`w × h = 640 × 384`，`x = 320, y = 48, keep_layer1 = 1`；
  - 动态更改位置或缩小窗口尺寸时，无需断开 TCP 连接，依次发送 `STOP_SESSION` → 新 `START_SESSION` → 新分辨率 JPEG 帧即可。

### 3.5 `VIDEO_MJPEG (0x21)` 帧规格

- 必须为标准 **Baseline (`SOF0`) YUV420 (`4:2:0`) JPEG**（关闭 Progressive 渐进编码）；
- 单帧体积上限 **`384 KB`（`393,216` 字节）**，推荐 25–80 KB/帧，稳定支持 **30 fps**；
- 默认 `flags = 0`（不回每帧 ACK 以跑满帧率），首帧或调试时可置 `flags = 0x0004` (`FLAG_WANT_ACK`) 要求回执；
- **安全看门狗**：开启会话后若连续 **3.0 秒**未收到新帧或 `PING`，仪表自动停止显示并恢复原厂画面。

### 3.6 `ACK (0x81)` 载荷（16 B）与错误码

```c
typedef struct __attribute__((packed)) {
    uint8_t  req_type;      /* 对应的请求 msg_type */
    uint8_t  err_code;      /* 见下表 */
    uint16_t reserved;
    uint32_t free_heap;
    uint32_t min_ever_heap;
    uint32_t uptime_ticks;
} xg10_ack_t; /* 16 字节 */
```

| `err_code` | 含义 | 处理建议 |
| :---: | :--- | :--- |
| `0` | 成功 (`ERR_OK`) | 正常继续 |
| `2` | 不支持的消息类型 | 检查 `msg_type` |
| `3` | 仪表忙 / 开机动画未结束 / 显存缓冲未就绪 (`ERR_BUSY`) | 等待 `TELEM` 中 `anim_done == 1` 或首次推帧完成后重试 |
| `4` | 未开启视频会话 (`ERR_NO_SESSION`) | 先发送 `START_SESSION` |
| `5` / `6` | 内存不足 / 解码器初始化失败 | 稍后重试或停止会话 |
| `7` | 参数非法 / 魔数错误 / 非有效 JPEG (`ERR_BAD_FRAME`) | 检查配置字段或 JPEG SOI (`FF D8`) |
| `8` | 硬件解码失败或坐标越界 (`ERR_DECODE_FAIL`) | 检查 Baseline YUV420 及 `x+w≤1280, y+h≤480` |
| `9` | 显存缓冲忙 (`ERR_VBUF_BUSY`) | 丢弃当前帧，正常发送下一帧 |
| `10` | 显示总开关未开启 (`ERR_DISALLOWED`) | 等待方向盘 5 页手势开启或下发 `SET_GATE` |

### 3.7 方向盘手势开关与车机持久化交互建议

- **方向盘物理手势**：在 **2.5 秒滑动窗口**内顺按 5 下遍历全部 5 个不同分页，翻转 `allow_disp (0 ↔ 1)`，触发后自带 **1.0 秒防误触冷却**；`0 → 1` 时仪表自动按当前黑/白主题播放 2 秒欢迎水印。
- **车机持久化联动流程**：
  1. 运行期间收到仪表上报 `allow_disp` 变化时，将 `0` 或 `1` 持久化保存在车机本地（注意：仪表下电断连时**不要**覆盖为 `0`）；
  2. 下次上电重连 `10010` 后，等待 `anim_done == 1`，若本地持久化值为 `1` 且当前 `allow_disp == 0`，自动发送 `MSG_SET_GATE(enable=1, play_splash=0或1)` 恢复画面。

### 3.8 `CAPTURE_REQ (0x15)` 与 `CAPTURE_DATA (0x82)`（按需只读 Layer 1 显存截屏）

用于诊断、UI 校验与 PiP/HUD 挖孔验收；仅在 `HELLO_TELEMETRY.caps & 0x00000080`（`CAP_FB_CAPTURE`）置位时可用（V1.16+，向后兼容 `XG10_VERSION = 1`）。

- **请求帧 `CAPTURE_REQ (0x15)`（车机 → 仪表）**：
  - 载荷长度必须为 **`0` 字节**；若 `payload_len != 0`，仪表消费完载荷后回复 `ACK (0x81, seq=req.seq, req_type=0x15, err_code=ERR_BAD_FRAME=7)`。
  - **不受 `allow_disp` 限制**：`allow_disp == 0` 时也可抓取原厂仪表画面。
  - **单并发与防双向背压死锁**：主机发出 `CAPTURE_REQ` 后**必须暂停该连接上的其他发送**（如暂停推流/`PING`），立即进入纯读取循环直至收到 `hdr.seq == req.seq` 的终结 `ACK (0x81, req_type=0x15)` 或连接断开；期间仪表主动发送的 `HELLO_TELEMETRY (0x01)` 按 `msg_type` 分流跳过。
- **数据分片帧 `CAPTURE_DATA (0x82)`（仪表 → 车机，共 `20,488 B`）**：
  - 外层 `hdr.seq` **回显请求的 `req.seq`**，`hdr.flags = 0`。
  - 载荷由 `8 B` 分片头与 `20,480 B` 像素数据组成（全部小端序）：

```c
#define CAP_FB_CAPTURE         0x00000080U
#define CAPTURE_CHUNK_ROWS     4U
#define CAPTURE_TOTAL_CHUNKS   120U
#define CAPTURE_FLAG_REFRESHED 0x0001U

typedef struct __attribute__((packed)) {
    uint16_t chunk_idx;  /* 0..119 */
    uint16_t chunk_y;    /* 起始行号：0, 4, 8, ..., 476 */
    uint16_t chunk_rows; /* 固定 4 行 */
    uint16_t flags;      /* bit 0 (0x0001): CAPTURE_FLAG_REFRESHED */
} xg10_capture_chunk_t;  /* 8 字节 */
```

  - 紧随 `xg10_capture_chunk_t` 之后为 `chunk_rows * 1280 * 4 = 20,480 B` 原始像素数据（固定 `1280×480`，小端 ARGB8888 / 内存字节序 `B, G, R, A`，含 PiP/HUD 实时 Alpha 挖孔值）。
  - 全屏固定 **`120` 片**（`chunk_idx = 0..119`，覆盖 `480` 行，总像素字节 `2,457,600 B`）。
- **终结回执帧 `ACK (0x81)` 与超时语义**：
  - 全部 `120` 片完整发出后，仪表发送唯一终结 `ACK (seq=req.seq, req_type=0x15, err_code=ERR_OK=0)`。
  - 若活跃显存缓冲未就绪或未通过地址校验（如尚无首次推帧），仪表直接回复 `ACK (seq=req.seq, req_type=0x15, err_code=ERR_BUSY=3)`。
  - 主机须同时校验：连续收到 `chunk_idx = 0..119`、每片 `hdr.seq == req.seq`、`payload_len == 20,488`、`chunk_y == chunk_idx * 4`、`chunk_rows == 4`，以及收到匹配的终结 `ACK (err_code=0)`；缺片或错误码非 `0` 均判定抓拍失败。
  - 仪表侧抓拍有独立总期限（`2.5 s`，单次写超时 `100 ms`），发送失败或超时会直接断开重连，**不会在半个应用层帧后拼接错误 `ACK`**；且抓拍全过程**不刷新视频会话看门狗**（分片间仍检查 `allow_disp` 与看门狗期限）。
- **非原子快照语义**：本接口为**尽力读取最近推送的 Layer 1 显存（不锁 AWTK 三缓冲）**。若任一分片置位 `CAPTURE_FLAG_REFRESHED (0x0001)`，表示抓拍期间发生了 AWTK 推帧刷新（动态界面可能出现撕裂，静态界面无影响）。

---

## 4. 端口 `10011`：独立车身数据与显示状态协议

### 4.1 `MSG_VEHICLE_STATE (0x02)` 载荷（184 B）

```c
typedef struct __attribute__((packed)) {
    uint32_t uptime_ticks; /* +0x00: 仪表运行时间（ms） */
    uint32_t seq_changes;  /* +0x04: 状态变化累计计数 */
    uint8_t  allow_disp;   /* +0x08: 显示总开关（0=关, 1=开） */
    uint8_t  cur_page;     /* +0x09: 当前仪表分页号（实车循环 0,1,2,4,5） */
    uint8_t  disp_mode;    /* +0x0A: 当前屏幕显示状态（见下表） */
    uint8_t  flags;        /* +0x0B: bit0=pkt10变, bit1=pkt11变, bit2=心跳/按需拉取, bit3=状态/分页变 */
    uint16_t pkt10_len;    /* +0x0C: 固定 112 */
    uint16_t pkt11_len;    /* +0x0E: 固定 56 */
    uint8_t  pkt10[112];   /* +0x10..+0x7F: 主车身实时帧（112 B） */
    uint8_t  pkt11[56];    /* +0x80..+0xB7: 次级时钟/版本/HEV 里程帧（56 B） */
} xg10_vehicle_t; /* 184 字节 */
```

- **`disp_mode (+0x0A)` 枚举**：
  - `0` = 原厂仪表（未显示自定义画面）
  - `1` = 正在播放 2 秒全屏欢迎水印
  - `2` = 全屏独占视频显示中（`keep_layer1 = 0`）
  - `3` = 局部画中画显示中（`keep_layer1 = 1`）
  - `4` = 全屏暗底抠图 HUD 显示中（`keep_layer1 = 2`）

### 4.2 核心车身信号偏移表（小端序）

#### `pkt10`（112 B，位于 `xg10_vehicle_t` 载荷 `+0x10` 起）
| `pkt10` 偏移 | 类型 | 信号含义 | 换算公式 / 取值说明 |
| :---: | :---: | :--- | :--- |
| `+0x01` | `u8` | 车型动力类型 | `0` = EV，`1` = PHEV |
| `+0x08` | `u32` | 指示灯与故障位图 1 | 见 4.3 节 |
| `+0x0C` | `u32` | 指示灯与故障位图 2 | 见 4.3 节 |
| `+0x10` | `u32` | 四车门/尾门/外部灯光位图 | 按位表示门盖与刹车/远近光/转向等 |
| `+0x14` | `u32` | 总里程 ODO | 单位：`km` |
| `+0x18` | `u32` | 小计里程 Trip | `raw / 10.0`（单位：`km`） |
| `+0x1C` | `u16` | 车速 | 单位：`km/h` |
| `+0x20` | `u16` | 实时输出/回馈功率 | 原始值分辨率 `0.1 kW`，零点偏置 `1020`；实际功率 `((int)(raw & 0x7FFF) - 1020) / 10.0`（单位：`kW`） |
| `+0x26` | `u16` | 纯电续航 | 单位：`km` |
| `+0x28` | `u16` | 剩余充电时间（F410S） | 固件 `ChrgRemainTim` (`0x2019E4E0`/`0x20193694`) 实锤：单位**分钟**（`h=raw/60, m=raw%60`），`0xFFFF` 无效 |
| `+0x2A` | `u8` | 动力电池 SOC | `0..100`（单位：`%`） |
| `+0x2C` | `u16` | 近 50 km 平均油耗 | 混动 F510S、F510C、F410S，除以 10 得 L/100 km。`0xFFFF` 无效 |
| `+0x2E` | `u16` | 近 50 km 平均电耗 | F510S、F510C、F410S 纯电与混动。先排除 `0xFFFF`，再按 `(min(raw, 1023) - 500) / 10.0` 得 kWh/100 km，范围 −50.0 至 52.3 |
| `+0x30` | `u16` | 综合油耗原值 | 仅 F510S、F410S 混动直接读取，除以 10 得 L/100 km，`0xFFFF` 无效。F410S 实测 `35→36` 对应 `3.5→3.6 L/100 km`。F510C 使用下方折算规则 |
| `+0x32` | `u16` | 累计平均油耗 | 仅确认 F510C 混动，除以 10 得 L/100 km。`0xFFFF` 无效（F410S 主固件 AWTK 未读取 `+0x32/+0x34/+0x36`，仅 `Page4` 静态样式无绑定） |
| `+0x38` | `u16` | 燃油续航（PHEV） | 单位：`km` |
| `+0x3A` | `u8` | PHEV 油量原始值 | `fuelBars` 保留原始值。F510C / F510S 的油表在 0–7 时为空，8–50 除以 100，51–90 除以 91，91–100 满表。低于 15 时用红色，图标另读灯字。条长不表示实际剩余升数。 |
| `+0x3B` | `u8` | 驾驶模式 | ASCII 字符（如 `'N'` = 标准模式） |
| `+0x3C` | `u8` | 主挡位 | ASCII 字符：`'P'` / `'R'` / `'N'` / `'D'` |
| `+0x3D` | `u8` | 原厂能量流 EngyFlw | 混动 F510S、F510C、F410S，0–13 有效。其他值不推断发动机状态 |
| `+0x3E` | `u8` | 实时功率百分比 | `(int)raw - 100`（范围 `-100%..+100%`） |
| `+0x40` | `u32` | 分页状态字 | `(w >> 1) & 0x0F` = 当前分页号；`bit 5` = 滚轮切换提示 |
| `+0x44` | `u8` | 仪表故障/提示文字弹窗 ID | `0` = 无弹窗，非 `0` = 存在弹窗 |
| `+0x46` | `u8` | ADAS 接管/碰撞弹窗 ID | `0` = 无弹窗，非 `0` = 存在弹窗 |
| `+0x48` | `u16` | 四轮独立胎压状态 | 左前 `bits[2:0]`、右前 `bits[5:3]`、左后 `bits[10:8]`、右后 `bits[13:11]`。F510S/C 中 `0` 正常，`1/4` 触发单轮警示，`2/3` 不显示数值。`5..7` 含义待确认，保留原码并隐藏读数。胎压总灯独立读取 `+0x08 bit 28`。 |
| `+0x4A..+0x4D` | `u8[4]` | 四轮实时胎压（LF/RF/LR/RR） | F510S/C 显示 `min(350, (raw * 138 + 50) / 100)`，按整数除法换算为 kPa。350 为显示上限，告警由原车状态决定。其他车型沿用 `(raw * 137 + 50) / 100`。 |
| `+0x4E` / `+0x4F` | `u8` / `u8` | 胎压页状态及轮询胎温 | F510S/C 的 `+0x4E bit 2` 置位时四轮无读数，不触发单轮警示。`+0x4E & 0x03` 表示轮位（0..3 每 0.5 s 轮询），`+0x4F` 温度为 `(raw * 65 + 50) / 100 - 40` °C，读数恢复后等待各轮重新轮询。 |
| `+0x50..+0x57` | `u8[8]` | 告警提示音触发位图 | 仪表各类报警蜂鸣状态 |
| `+0x58..+0x5D` | `u8[6]` | 超声波雷达 12 分区等级（F410S 固件实锤） | 每区 3 bit（`0`=关, `1`=绿 `radar_DG*/RG*`, `2`=黄 `DY*/RY*`, `3`=红 `DR*/RR*`），按 `word58`/`word5C` 打包：D1..D4=`word58[2:0,5:3,10:8,13:11]`、D5..D8=`word58[18:16,21:19,26:24,29:27]`、D9..D12=`word5C[2:0,5:3,10:8,13:11]` |
| `+0x5E` / `+0x5F` | `u8` / `u8` | 前/后雷达最近障碍距离（F410S 固件实锤） | `word5C[23:16]`=`+0x5E` 前雷达（`radar_DFtest`/`RFtest`），`word5C[31:24]`=`+0x5F` 后雷达（`radar_DRtest`/`RRtest`），均按 `%dcm` 显示；`0`/`0xFE`/`0xFF` 无障碍/无效（固件显示阈值 `1..100` 显，`101..120` 滞回，`0` 或 `>=121` 隐） |
| `+0x60..+0x67` | `u8[8]` | ADAS / ACC 巡航与目标状态 | 巡航状态、设定车速、目标类型、车道与红绿灯；F410S 实测 `word60.bits[29..31]` 与 VHAL `0x21417007[5]`（城市领航 NOHD）逐秒同步：`acc=1,work=4,mem=2` 为城市领航激活，`acc=0,work=5,mem=1` 为待命，`acc=1,work=0,mem=0` 为定速巡航 ACC |
| `+0x68` | `u8` | 仪表黑白主题标志 | `(val & 0x3F) == 1` 为黑底（夜间），`!= 1` 为白底（白天） |

**云朵 EQ100 LV2**　同为 XG10 的 184 字节载荷，`pkt10` 仅传前 112 字节，`pkt11` 前 20 字节有效，后 36 字节补零。`pkt11[2..19]` 可包含件号 `Q10000600HA0140006`。云朵使用独立的 `Eq100Decoder`，不能套用上表的星光字段。主题取 `pkt10[0x6C]` 低 6 位，车身状态在 `+0x2C..+0x2E`，电量在 `+0x30`，页状态在 `+0x36`。胎压原码在 `+0x3A..+0x3D`，按整数除法 `raw * 138 / 100` 换算。云朵不读取混动油耗和能量流。

**混动能量流与油耗**　`pkt10[1] == 1` 时，从 184 字节载荷的 `0x4D` 读取能量流。SDK 和 JSON 的 `energyFlowCode` 对应工况。原厂能量流图在 0、3、11、12 显示发动机停止，其余有效工况显示工作，`energyFlowEngineActive` 按这一规则生成。无效码、缺失、失联和纯电车型均返回空值。该指示与 EV/HEV 模式、READY 和发动机故障灯相互独立，不能用来证明发动机转速、喷油或物理启停。

`last50KmFuelLPer100Km` 和 `cumulativeFuelLPer100Km` 分别表示近 50 km 和累计平均。保留 `avgFuelRaw` 原值。只有独立数据源明确提供以 L/100 km 为单位的非负读数时，SDK 才能接收 `instantFuelLPer100Km`。本次核对的 XG10 固件没有已确认的瞬时油耗字段，实车适配器保留空值，不从平均油耗、能量流、功率或里程变化计算。

`last50KmElectricKwhPer100Km` 直接使用平均电耗字。混动车的 `combinedFuelLPer100Km` 依车型取值。F510S 和 F410S 从 `combinedFuelRaw` 换算，独立于油耗、电耗两项平均值。F510C 的 `combinedFuelRaw` 始终为空，综合油耗取 `max(0, 平均油耗 + 平均电耗 × 系数)`，电耗非负时系数 0.2869，负值时 0.3215，最终保留一位小数。例：油耗原值 19、电耗原值 571 对应 1.9 L/100 km、7.1 kWh/100 km 和综合 3.9 L/100 km。

F510C 的两个原值只有一个为 `0xFFFF` 时，仅使用另一项的贡献。两项均为 `0xFFFF`、快照缺字段或车况失联时综合油耗为空。SDK 从 JSON 还原时用原值重新换算。纯电版不显示油耗，EQ100 不使用这些字节换算能耗。

近 50 km 能耗的核对依据包括 F510S V1.05、V1.17 的电耗与综合油耗函数（`0x20195C1C`、`0x201962B4`），F510C V2.25（`0x2019399C`、`0x20193D04`）及 V1.14 的显示逻辑，以及 F410S V1.10 适配包保留的原车绘制路径（电耗 `0x201962B0`）。F510S 与 F410S 有累计页静态资源，尚未确认累计油耗取值，未沿用 F510C 的偏移。

SDK 和 JSON 快照保留四个 `tireAlert` 原码与 `tirePageUnavailable` 标志。无读数时，适配器将对应的 `tireKpa` 置为 `0`、`tireTempC` 置为 `-127`。展示时使用 `tirePressureKpa(i)` 和 `tireTemperatureC(i)`，返回 `null` 表示暂不可用，包括车况已失联的情况。`-40 °C` 是有效温度。

#### `pkt11`（56 B，位于 `xg10_vehicle_t` 载荷 `+0x80` 起）
| `pkt11` 偏移 | 类型 | 信号含义 | 说明 |
| :---: | :---: | :--- | :--- |
| `+0x06..+0x0A` | `u8[5]` | 仪表实时日期与时钟 | 依次为：月、日、时、分、秒 |
| `+0x0C..+0x0D` | `u8[2]` | MCU 版本号 | 小/大版本号 |
| `+0x18..+0x2A` | `char[]` | 仪表软件号字符串 | 以 `\0` 结尾 ASCII 字符串 |
| `+0x2C` | `u32` | HEV 里程 | 单位：`km` |

### 4.3 故障与状态指示灯精确位表

#### `pkt10[+0x08]`（`xg10_vehicle_t +0x18`，小端 `u32`）
| Bit | 指示灯 / 异常告警 | Bit | 指示灯 / 异常告警 |
| :---: | :--- | :---: | :--- |
| `bit 1` | 示廓灯 (`SideMarker`) | `bit 15` | 动力电池加热 (`BatteryHeat`) |
| `bit 2` | 近光灯 (`LowBeam`) | `bit 16` | 能量回收 (`PowerRecycle`) |
| `bit 4` | 后雾灯 (`RearFog`) | `bit 20` | 电子手刹驻车 (`EPBWork`) |
| `bit 5` | 前雾灯 (`FrontFog`) | `bit 21` | **电子手刹故障 (`EPBFault`)** |
| `bit 6` | 左转向灯 (`TurnLeft`) | `bit 22` | 自动驻车工作 (`AVHWork`) |
| `bit 7` | 右转向灯 (`TurnRight`) | `bit 23` | **自动驻车故障 (`AVHFault`)** |
| `bit 8` | **车门未关 (`DoorOpen`)** | `bit 24` | **动力功率受限 (`DrivingPowerLimit`)** |
| `bit 9` | **前机盖未关 (`HoodOpen`)** | `bit 25` | **整车绝缘故障 (`VehicleInsulatedFault`)** |
| `bit 10` | **尾门未关 (`TrailDoorOpen`)** | `bit 26` | **电子真空泵故障 (`EVP`)** |
| `bit 11` | 充电枪已连接 (`ChargingLine`) | `bit 27` | **转向助力故障 (`EPSFault`)** |
| `bit 12` | 充电状态 (`ChargingStatus`) | `bit 28` | **胎压异常总灯 (`TirePressure`)** |
| `bit 13` | **低电量告警 (`BatterySoc Low`)** | `bit 29` | **ABS 故障 (`ABS`)** |
| `bit 14` | **12V 蓄电池故障 (`Battery12VFault`)** | `bit 30` | **制动系统故障 (`BrakeSystem`)** |

#### `pkt10[+0x0C]`（`xg10_vehicle_t +0x1C`，小端 `u32`）
| Bit | 指示灯 / 异常告警 | Bit | 指示灯 / 异常告警 |
| :---: | :--- | :---: | :--- |
| `bit 0` | **电池热失控严重告警 (`BatteryThermalRunaway`)** | `bit 9` | ESC/ESP 介入 (`ESCWork`) |
| `bit 1` | **电机过热 (`MotorOverHeat`)** | `bit 10` | ESC/ESP 关闭 (`ESCOff`) |
| `bit 2` | **整车系统故障 (`VehicleFault`)** | `bit 11` | `READY` / 高压上电 (`HV`) |
| `bit 3` | **安全气囊故障 (`AirBag`)** | `bit 12` | **发动机故障 (`EngineFault`)** |
| `bit 4` | **主驾安全带未系 (`SeatBelt`)** | `bit 13` | **机油压力异常 (`EngOilPrs`)** |
| `bit 5` | **副驾安全带未系 (`SeatBelt2`)** | `bit 14` | **冷却液水温过高 (`WaterOverheat`)** |
| `bit 6` | 防盗认证 (`Antitheft`) | `bit 15` | **颗粒捕捉器告警 (`GPF`)** |
| `bit 8` | 灯光/车道辅助关闭 (`LAMOff`) | `bit 16` | **变速器/传动故障 (`TransMlf`)** |

### 4.4 方向盘分页键事件与方向解析

- 仪表方向盘分页键每次按下/滚动时，`cur_page` 在序列 `[0, 1, 2, 4, 5]` 中循环步进，并经 `10011`（≤ 50 ms）与 `10010`（≤ 100 ms）实时上报：
  - `cur_page != last_page` 即代表一次分页按键触发；
  - 沿 `0 → 1 → 2 → 4 → 5 → 0` 顺序前进为**下翻 / 下一项**，逆序为**上翻 / 上一项**；
  - 单次或常规频率操作不会触发 2.5 秒五分页总开关，可供车机 App 直接复用为切换视图/卡片的物理按键；
  - 音量、切歌、语音等车机侧方向盘按键可由车机 Android 本地监听，并结合 `10010` 的 `MSG_SET_GATE (0x14)` 实现与仪表联动。
