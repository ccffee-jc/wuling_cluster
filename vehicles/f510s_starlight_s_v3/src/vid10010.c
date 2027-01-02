/*
 * F510S (AMT630HV100 + FreeRTOS) V1.19-overlay (based on V1.18-h264-probe / V1.17-v2)
 * Base: Official unmodified F510S V1.05 (510S00600HA0740006)
 *
 * Minimal Signal-Triggered RAM Overlay Loader (strictly inside 12 KiB RX cave):
 *   - Advertises CAP_RAM_OVERLAY (0x00000200) in HELLO_TELEMETRY.caps (0x000003FF)
 *   - On-demand RAM module lifecycle via TCP 10010:
 *       MSG_MOD_ALLOC (0x18) -> MSG_MOD_INFO (0x84) + ACK
 *       MSG_MOD_WRITE (0x19) -> ACK
 *       MSG_MOD_ACTIVATE (0x1A, IEEE CRC32 verified + D-Cache/I-Cache/BTAC flushed) -> optional MSG_MOD_DATA (0x85) + ACK
 *       MSG_MOD_CALL (0x1C, zero-copy RX scratch) -> optional MSG_MOD_DATA (0x85) + ACK (skippable with FLAG_NO_ACK)
 *       MSG_MOD_UNLOAD (0x1B) / TCP disconnect -> MOD_OP_UNINIT + LCD restore + 0-leak free
 *   - Zero boot-time execution, zero idle heap footprint, full allow_disp & 3s watchdog protection.
 *   - Preserves 100% of V1.17-v2 MJPEG & V1.18 H.264 probe behavior.
 */

#include <stdint.h>
#include "../include/f510s_mod_abi.h"

/* ---- Original F510S V1.05 verified function signatures ---- */
typedef int32_t (*fn_void_t)(void);
typedef void (*fn_void_proc_t)(void);
typedef uint32_t (*fn_u32_void_t)(void);
typedef void *(*fn_malloc_t)(uint32_t size);
typedef void (*fn_free_t)(void *ptr);
typedef int32_t (*fn_task_create_t)(void (*entry)(void *), const char *name,
                                    uint16_t stack_words, void *param,
                                    uint32_t prio, void **handle);
typedef void (*fn_vtask_delay_t)(uint32_t ticks);

typedef int32_t (*fn_fr_socket_t)(int32_t domain, int32_t type, int32_t proto);
typedef void *(*fn_fr_create_set_t)(void);
typedef void (*fn_fr_delete_set_t)(void *fdset);
typedef void (*fn_fr_fd_set_t)(int32_t sock, void *fdset, uint32_t bits);
typedef void (*fn_fr_fd_clr_t)(int32_t sock, void *fdset, uint32_t bits);
typedef uint32_t (*fn_fr_fd_isset_t)(int32_t sock, void *fdset);
typedef int32_t (*fn_fr_select_t)(void *fdset, uint32_t timeout_ticks);
typedef int32_t (*fn_fr_close_t)(int32_t sock);
typedef int32_t (*fn_fr_setsockopt_t)(int32_t sock, int32_t level, int32_t opt,
                                      const void *val, uint32_t len);
typedef int32_t (*fn_fr_recv_t)(int32_t sock, void *buf, uint32_t len, uint32_t flags);
typedef int32_t (*fn_fr_send_t)(int32_t sock, const void *buf, uint32_t len, uint32_t flags);
typedef void (*fn_ncm_cfg_sock_t)(int32_t sock);
typedef int32_t (*fn_ncm_connect_t)(int32_t sock, uint16_t port);

typedef struct {
    int32_t lTxBufSize; /* +0x00: TX stream buffer size in bytes */
    int32_t lTxWinSize; /* +0x04: TX TCP window in MSS units */
    int32_t lRxBufSize; /* +0x08: RX stream buffer size in bytes */
    int32_t lRxWinSize; /* +0x0C: RX TCP window in MSS units */
} fr_win_props_t; /* sizeof == 16, verified from 0x2008CB88 & 0x200B5814 */

typedef void (*fn_dcache_clean_t)(uint32_t start, uint32_t end);
typedef void *(*fn_mfc_init_t)(int32_t fmt);
typedef void (*fn_mfc_uninit_t)(void *handle);
typedef uint32_t (*fn_clk_get_rate_t)(uint32_t clk_id);
typedef uint32_t (*fn_dwl_read_asic_id_t)(void);
typedef int32_t (*fn_h264dec_init_t)(void **inst, uint32_t no_reorder,
                                     uint32_t freeze_conceal, uint32_t smooth);
typedef void (*fn_h264dec_release_t)(void *inst);

/* Hantro G1 DWLHwConfig_t (96 bytes), verified from 0x201683A4..0x20168590 */
typedef struct {
    uint32_t max_dec_pic_width;       /* +0x00 */
    uint32_t max_pp_out_pic_width;    /* +0x04 */
    uint32_t h264_support;            /* +0x08: 0=none, 1=Base, 2=Main, 3=High */
    uint32_t jpeg_support;            /* +0x0C */
    uint32_t mpeg4_support;           /* +0x10 */
    uint32_t custom_mpeg4_support;    /* +0x14 */
    uint32_t vc1_support;             /* +0x18 */
    uint32_t mpeg2_support;           /* +0x1C */
    uint32_t pp_support;              /* +0x20 */
    uint32_t pp_config;               /* +0x24 */
    uint32_t sorenson_spark_support;  /* +0x28 */
    uint32_t ref_buf_support;         /* +0x2C */
    uint32_t tiled_mode_support;      /* +0x30 */
    uint32_t vp6_support;             /* +0x34 */
    uint32_t vp7_support;             /* +0x38 */
    uint32_t vp8_support;             /* +0x3C */
    uint32_t avs_support;             /* +0x40 */
    uint32_t jpeg_e_support;          /* +0x44 */
    uint32_t rv_support;              /* +0x48 */
    uint32_t mvc_support;             /* +0x4C */
    uint32_t webp_support;            /* +0x50 */
    uint32_t ec_support;              /* +0x54 */
    uint32_t stride_support;          /* +0x58 */
    uint32_t field_dpb_support;       /* +0x5C */
} dwl_hw_cfg_t; /* sizeof == 96 (0x60) */

typedef void (*fn_dwl_read_asic_cfg_t)(dwl_hw_cfg_t *cfg);

typedef struct {
    void     *mfc_handle; /* +0x00 */
    uint32_t  jpg_addr;   /* +0x04 [IN]  CPU VA */
    uint32_t  jpg_size;   /* +0x08 [IN]  bytes */
    uint32_t  y_addr;     /* +0x0C [IN]  out_buf CPU VA / [OUT] decoded Y */
    uint32_t  uv_addr;    /* +0x10 [OUT] decoded UV (NV12) */
    uint32_t  v_addr;     /* +0x14 [OUT] 0 */
    uint32_t  reserved;   /* +0x18 */
    uint16_t  width;      /* +0x1C [OUT] */
    uint16_t  height;     /* +0x1E [OUT] */
    uint16_t  coded_w;    /* +0x20 [OUT] */
    uint16_t  coded_h;    /* +0x22 [OUT] */
    uint32_t  out_fmt;    /* +0x24 [OUT] 0x20001 = YUV420SP (NV12) */
} mfc_jpeg_hdr_t; /* sizeof == 40 (0x28) */

typedef int32_t (*fn_mfc_jpegdec_t)(mfc_jpeg_hdr_t *hdr);

typedef struct {
    int32_t  x;      /* +0x00 */
    int32_t  y;      /* +0x04 */
    uint32_t w;      /* +0x08 */
    uint32_t h;      /* +0x0C */
    uint32_t fmt;    /* +0x10 (0 = YUV420) */
    uint32_t y_addr; /* +0x14 */
    uint32_t u_addr; /* +0x18 */
    uint32_t v_addr; /* +0x1C */
} lcd_osd_sync_cfg_t; /* sizeof == 32 (0x20), verified from 0x20063B2C..0x20063BD4 */

typedef int32_t (*fn_lcd_sync_t)(uint8_t layer);
typedef int32_t (*fn_lcd_size_t)(uint8_t layer, uint32_t w, uint32_t h);
typedef int32_t (*fn_lcd_fmt_t)(uint8_t layer, uint8_t fmt);
typedef int32_t (*fn_lcd_enable_t)(uint8_t layer, uint8_t en);
typedef int32_t (*fn_lcd_pos_t)(uint8_t layer, int32_t x, int32_t y);
typedef int32_t (*fn_lcd_addr_t)(uint8_t layer, uint32_t addr);
typedef int32_t (*fn_lcd_yuv420_t)(uint8_t layer, uint8_t mode);
typedef int32_t (*fn_lcd_vsync_t)(void);
typedef int32_t (*fn_lcd_atomic_flip_t)(uint8_t layer, const lcd_osd_sync_cfg_t *cfg);
typedef int32_t (*fn_lcd_flip_done_t)(uint8_t layer);

typedef int32_t (*fn_vbuf_lock_t)(uint32_t timeout_ticks);
typedef void (*fn_vbuf_unlock_t)(void);
typedef uint32_t (*fn_vbuf_get_free_t)(void);
typedef void (*fn_vbuf_set_disp_t)(uint32_t addr);
typedef void (*fn_vbuf_release_t)(uint32_t addr);
typedef void (*fn_fb_push_t)(void *fb_node);
typedef void (*fn_subpage_t)(void *prev_state, void *cur_state, void *widget);

/* ---- Verified F510S V1.05 symbol addresses ---- */
#define FN_NCMLOG_INIT          ((fn_void_t)0x2008D020U)
#define FN_PVPORT_MALLOC        ((fn_malloc_t)0x200516C0U)
#define FN_VPORT_FREE           ((fn_free_t)0x20051898U)
#define FN_XPORT_GET_FREE_HEAP  ((fn_u32_void_t)0x20051A88U)
#define FN_XTASK_CREATE         ((fn_task_create_t)0x20051D98U)
#define FN_VTASK_DELAY          ((fn_vtask_delay_t)0x200521B8U)
#define FN_XTASK_GET_TICKS      ((fn_u32_void_t)0x200526ACU)
#define FN_ENTER_CRITICAL       ((fn_void_proc_t)0x2005BB74U)
#define FN_EXIT_CRITICAL        ((fn_void_proc_t)0x2005BBC0U)

#define FN_NCM_CFG_SOCK         ((fn_ncm_cfg_sock_t)0x2008CB88U)
#define FN_NCM_CONNECT_HOST     ((fn_ncm_connect_t)0x2008CBF4U)

#define FN_FR_SOCKET            ((fn_fr_socket_t)0x200B4BCCU)
#define FN_FR_CREATE_SET        ((fn_fr_create_set_t)0x200B4CF8U)
#define FN_FR_DELETE_SET        ((fn_fr_delete_set_t)0x200B4D54U)
#define FN_FR_FD_SET            ((fn_fr_fd_set_t)0x200B4D70U)
#define FN_FR_FD_CLR            ((fn_fr_fd_clr_t)0x200B4DD8U)
#define FN_FR_FD_ISSET          ((fn_fr_fd_isset_t)0x200B4E40U)
#define FN_FR_SELECT            ((fn_fr_select_t)0x200B4E94U)
#define FN_FR_CLOSE             ((fn_fr_close_t)0x200B54D4U)
#define FN_FR_SETSOCKOPT        ((fn_fr_setsockopt_t)0x200B56D8U)
#define FN_FR_RECV              ((fn_fr_recv_t)0x200B60F4U)
#define FN_FR_SEND              ((fn_fr_send_t)0x200B6400U)

#define FN_DCACHE_CLEAN         ((fn_dcache_clean_t)0x20083A0CU)
#define FN_DCACHE_CLEAN_INV     ((fn_dcache_clean_t)0x20085A34U)
#define FN_ICACHE_INV_ALL       ((fn_void_proc_t)0x20241FE4U)
#define FN_BPIALL               ((fn_void_proc_t)0x20241FD0U)
#define FN_MFC_JPEGDEC          ((fn_mfc_jpegdec_t)0x200C62C4U)
#define FN_MFC_INIT             ((fn_mfc_init_t)0x200C64C4U)
#define FN_MFC_UNINIT           ((fn_mfc_uninit_t)0x200C65CCU)
#define FN_CLK_GET_RATE         ((fn_clk_get_rate_t)0x2006CB4CU)
#define FN_H264DEC_INIT         ((fn_h264dec_init_t)0x20136648U)
#define FN_H264DEC_RELEASE      ((fn_h264dec_release_t)0x2013691CU)
#define FN_DWL_READ_ASIC_ID     ((fn_dwl_read_asic_id_t)0x201681F0U)
#define FN_DWL_READ_ASIC_CFG    ((fn_dwl_read_asic_cfg_t)0x201687A8U)

#define REG_SYS_MFC_CFG         (*(volatile uint32_t *)0x60000078U)
#define REG_VDEC_SWREG50        (*(volatile uint32_t *)0x712000C8U)
#define REG_VDEC_SWREG54        (*(volatile uint32_t *)0x712000D8U)
#define REG_VDEC_SWREG57        (*(volatile uint32_t *)0x712000E4U)
#define CLK_ID_MFC              23U

#define FN_LCD_SET_SYNC         ((fn_lcd_sync_t)0x200633BCU)
#define FN_LCD_SET_SIZE         ((fn_lcd_size_t)0x200634E0U)
#define FN_LCD_SET_FMT          ((fn_lcd_fmt_t)0x2006355CU)
#define FN_LCD_ENABLE           ((fn_lcd_enable_t)0x200635ECU)
#define FN_LCD_COEFF_ENABLE     ((fn_lcd_enable_t)0x2006365CU)
#define FN_LCD_SET_POS          ((fn_lcd_pos_t)0x200636CCU)
#define FN_LCD_SET_YADDR        ((fn_lcd_addr_t)0x20063754U)
#define FN_LCD_SET_UADDR        ((fn_lcd_addr_t)0x200637A8U)
#define FN_LCD_SET_VADDR        ((fn_lcd_addr_t)0x200637FCU)
#define FN_LCD_SET_MULT_COEF    ((fn_lcd_addr_t)0x20063850U)
#define FN_LCD_SET_YUV420_MODE  ((fn_lcd_yuv420_t)0x20063948U)
#define FN_LCD_WAIT_VSYNC       ((fn_lcd_vsync_t)0x20063A20U)
#define FN_LCD_ATOMIC_FLIP      ((fn_lcd_atomic_flip_t)0x20063B2CU)
#define FN_LCD_IS_FLIP_DONE     ((fn_lcd_flip_done_t)0x20063BD8U)

#define REG_LCD_BLENDING_CFG    (*(volatile uint32_t *)0x7100008CU)

#define FN_VBUF_LOCK            ((fn_vbuf_lock_t)0x200716CCU)
#define FN_VBUF_UNLOCK          ((fn_vbuf_unlock_t)0x200716E4U)
#define FN_VBUF_GET_FREE        ((fn_vbuf_get_free_t)0x200716F8U)
#define FN_VBUF_SET_DISPLAY     ((fn_vbuf_set_disp_t)0x20071778U)
#define FN_VBUF_RELEASE         ((fn_vbuf_release_t)0x2007180CU)
#define FN_FB_GET_BASE          ((fn_u32_void_t)0x20063C14U)
#define FN_FB_PUSH_READY        ((fn_fb_push_t)0x2006334CU)
#define FN_ORIG_SUBPAGE         ((fn_subpage_t)0x201910F4U)

/* Shared 96-byte control block in verified RW DDR (0x2028C000, outside 12 KiB RX code cave) */
typedef struct {
    volatile uint32_t mode;        /* +0x00: 0=off, 1=rect cutout, 2=luma-key black cutout */
    volatile uint32_t x;           /* +0x04 */
    volatile uint32_t y;           /* +0x08 */
    volatile uint32_t w;           /* +0x0C */
    volatile uint32_t h;           /* +0x10 */
    volatile uint32_t thresh;      /* +0x14: luma-key threshold for mode 2 (1..255, default 24) */
    volatile uint32_t restore_cnt; /* +0x18: >0 force alpha=0xFF on next N AWTK flushes */
    volatile uint32_t allow_disp;  /* +0x1C: 0=disallowed (boot default), 1=allowed */
    volatile uint32_t cur_page;    /* +0x20: current OEM subpage index (0..15) */
    volatile uint32_t page_inited; /* +0x24: 1 once first subpage read */
    volatile uint32_t hist_len;    /* +0x28: number of presses stored in sliding window (0..5) */
    volatile uint32_t toggle_tick; /* +0x2C: tick of last allow_disp toggle */
    volatile uint32_t toggle_cnt;  /* +0x30: total allow_disp toggles */
    volatile uint32_t hist_t[5];   /* +0x34..+0x47: timestamps of last 5 page presses */
    volatile uint8_t  hist_p[5];   /* +0x48..+0x4C: page IDs of last 5 page presses */
    volatile uint8_t  pad[3];
    volatile uint32_t splash_req;  /* +0x50: 1 when allow_disp transitioned 0->1 */
    volatile uint32_t video_state; /* +0x54: 0=OEM, 1=splash, 2=full, 3=PiP, 4=HUD */
    volatile uint32_t last_fb;     /* +0x58: most recently pushed valid AWTK L1 FB VA */
    volatile uint32_t fb_push_seq; /* +0x5C: monotonic counter incremented after each FB push */
} cutout_ctrl_t;

#define SPLASH_HDR_VA           0x2028E000U
#define SPLASH_MAGIC            0x484C5053U /* "SPLH" */

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t dark_addr;
    uint32_t dark_len;
    uint32_t light_addr;
    uint32_t light_len;
    uint32_t duration_ms;
} splash_hdr_t;

#define PAGE_BURST_TOTAL_TICKS  2500U /* Total window from 1st to 5th press <= 2.5 s */
#define PAGE_BURST_COOLDOWN     1000U /* 1.0 s cooldown after toggle against extra 6th press */
#define PAGE_BURST_STEPS        5U    /* 5 presses = 1 full cycle on 5-page cluster */
#define PAGE_BURST_MIN_UNIQUE   5U    /* Must visit all 5 distinct pages in the 5-press cycle */

#define G_CUTOUT                ((cutout_ctrl_t *)0x2028D000U)
#define FB_STRIDE_PIX           1280U
#define FB_HEIGHT_PIX           480U
#define FB_BYTES                (FB_STRIDE_PIX * FB_HEIGHT_PIX * 4U) /* 0x258000 */

/* ---- Verified RAM globals (read-only inspected by us) ---- */
#define REG_MIN_EVER_HEAP       (*(volatile uint32_t *)0x2207EA14U)
#define REG_ALLOC_COUNT         (*(volatile uint32_t *)0x2207EA18U)
#define REG_FREE_COUNT          (*(volatile uint32_t *)0x2207EA1CU)
#define REG_ANIM_DONE           (*(volatile uint8_t  *)0x22080108U)
#define REG_VBUF0_ADDR          (*(volatile uint32_t *)0x2207E874U)
#define REG_VBUF0_STATE         (*(volatile uint32_t *)0x2207E878U)
#define REG_VBUF1_ADDR          (*(volatile uint32_t *)0x2207E87CU)
#define REG_VBUF1_STATE         (*(volatile uint32_t *)0x2207E880U)

/* ---- Verified OEM MCU->SoC vehicle telemetry RAM structs (strictly read-only!) ---- */
#define VEH_PKT10_ADDR          0x2207DF78U /* UART frame 0x10: 112 B main driving/TPMS/ADAS/doors */
#define VEH_PKT10_LEN           112U
#define VEH_PKT11_ADDR          0x2207E4ACU /* UART frame 0x11: 56 B clock/HEV ODO/MCU version */
#define VEH_PKT11_LEN           56U

/* ---- Constants ---- */
#define FR_AF_INET              2
#define FR_SOCK_STREAM          1
#define FR_IPPROTO_TCP          6
#define FR_SO_RCVTIMEO          0
#define FR_SO_SNDTIMEO          1
#define FR_SO_WIN_PROPERTIES    13
#define FR_EV_READ              0x01U
#define FR_EV_EXCEPT            0x04U
#define FR_EV_ALL               0x0FU

#define VID10010_TCP_TX_BUF     37960   /* 26 * 1460 B (OEM default, preserves L1 capture) */
#define VID10010_TCP_TX_WIN     26
#define VID10010_TCP_RX_BUF     186880  /* 128 * 1460 B (enlarged RX buffer for 30fps MJPEG) */
#define VID10010_TCP_RX_WIN     128
#define VID10010_RECV_CHUNK     65536U  /* 64 KB per recv() call (up from 16 KB) */

#define XG10_PORT               10010U
#define XG11_VEH_PORT           10011U
#define XG10_MAGIC              0x30314758U /* "XG10" */
#define XG10_VERSION            1U

#define MSG_HELLO_TELEMETRY     0x01U
#define MSG_VEHICLE_STATE       0x02U
#define MSG_START_SESSION       0x10U
#define MSG_STOP_SESSION        0x11U
#define MSG_PING                0x12U
#define MSG_SET_GATE            0x14U
#define MSG_CAPTURE_REQ         0x15U
#define MSG_H264_PROBE_REQ      0x16U
#define MSG_MOD_ALLOC           0x18U
#define MSG_MOD_WRITE           0x19U
#define MSG_MOD_ACTIVATE        0x1AU
#define MSG_MOD_UNLOAD          0x1BU
#define MSG_MOD_CALL            0x1CU
#define MSG_VIDEO_MJPEG         0x21U
#define MSG_ACK                 0x81U
#define MSG_CAPTURE_DATA        0x82U
#define MSG_H264_PROBE_DATA     0x83U
#define MSG_MOD_INFO            0x84U
#define MSG_MOD_DATA            0x85U

#define SET_GATE_MAGIC          0x00CCFFEEU

#define FLAG_WANT_ACK           0x0004U
#define FLAG_NO_ACK             0x0008U

#define CAP_TELEM               0x00000001U
#define CAP_HW_MJPEG_FULLSCREEN 0x00000002U
#define CAP_PIP_AND_BLEND       0x00000004U
#define CAP_PAGE_GESTURE_GATE   0x00000008U
#define CAP_VEH_10011           0x00000010U
#define CAP_SPLASH_WATERMARK    0x00000020U
#define CAP_HOST_GATE_CTRL      0x00000040U
#define CAP_FB_CAPTURE          0x00000080U
#define CAP_H264_PROBE          0x00000100U
#define CAP_RAM_OVERLAY         0x00000200U

#define MOD_MAX_CODE_SIZE       131072U  /* 128 KiB max executable RAM module */
#define MOD_MAX_RX_SIZE         262144U  /* 256 KiB max zero-copy RX scratch */
#define MOD_MIN_HEAP_HEADROOM   1048576U /* Keep >= 1.0 MiB free heap after module alloc */
#define MOD_MAX_OUT_DATA        65536U   /* 64 KiB max single MSG_MOD_DATA reply */
#define MOD_ALIGN               64U

#define CAPTURE_CHUNK_ROWS      4U
#define CAPTURE_TOTAL_CHUNKS    120U
#define CAPTURE_TIMEOUT_TICKS   2500U
#define CAPTURE_FLAG_REFRESHED  0x0001U

#define VEH_POLL_TICKS          33U    /* 30 Hz max change-push rate (up from 50 ms / 20 Hz) */
#define VEH_HEARTBEAT_TICKS     1000U  /* 1.0 s heartbeat when static */

#define START_FLAG_SET_BLEND    0x01U

#define ERR_DISALLOWED          10U

typedef struct __attribute__((packed)) {
    uint32_t mod_size;
    uint32_t rx_size;
} xg10_mod_alloc_req_t; /* 8 B */

typedef struct __attribute__((packed)) {
    uint32_t abi_ver;
    uint32_t load_addr;
    uint32_t mod_size;
    uint32_t rx_addr;
    uint32_t rx_size;
    uint32_t api_addr;
    uint32_t free_heap;
} xg10_mod_info_t; /* 28 B */

typedef struct __attribute__((packed)) {
    uint32_t code_size;
    uint32_t entry_off;
    uint32_t expected_crc32;
    uint32_t init_arg;
} xg10_mod_activate_req_t; /* 16 B */

typedef struct __attribute__((packed)) {
    uint32_t op;
    uint32_t arg;
} xg10_mod_call_hdr_t; /* 8 B */

typedef struct __attribute__((packed)) {
    uint32_t magic;       /* SET_GATE_MAGIC (0x00CCFFEE) */
    uint8_t  enable;      /* 0=disable, 1=enable */
    uint8_t  play_splash; /* 0=direct, 1=play 2s dark/light Style A splash first */
    uint16_t reserved;
} xg10_set_gate_t; /* 8 B */

#define ERR_OK                  0U
#define ERR_UNSUPPORTED         2U
#define ERR_BUSY                3U
#define ERR_NO_SESSION          4U
#define ERR_OOM                 5U
#define ERR_MFC_INIT            6U
#define ERR_BAD_FRAME           7U
#define ERR_DECODE_FAIL         8U
#define ERR_VBUF_BUSY           9U

#define MFC_FMT_H264            0x68
#define MFC_FMT_JPEG            0x6E
#define MFC_FMT_H264_NOREORDER  0x168
#define MFC_OUT_YUV420SP        0x00020001U
#define H264_PROBE_VERSION      1U

#define MAX_JPEG_SIZE           393216U /* 384 KB */
#define JPEG_ALIGN              64U
#define WATCHDOG_TICKS          3000U   /* 3.0 s without frame or PING -> restore layer 1 */
#define TELEM_PERIOD_TICKS      2000U   /* 2.0 s telemetry */

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint8_t  version;
    uint8_t  msg_type;
    uint16_t flags;
    uint32_t seq;
    uint32_t payload_len;
    uint32_t crc32;
} xg10_hdr_t; /* 20 B */

typedef struct __attribute__((packed)) {
    uint16_t screen_w;
    uint16_t screen_h;
    uint32_t caps;
    uint32_t free_heap;
    uint32_t min_ever_heap;
    uint32_t alloc_count;
    uint32_t free_count;
    uint32_t uptime_ticks;
    uint32_t vbuf0_addr;
    uint32_t vbuf0_state;
    uint32_t vbuf1_addr;
    uint32_t vbuf1_state;
    uint32_t reconnects;
    uint32_t decoded_frames; /* backward-compatible slot with Phase 2 rx_frames */
    uint8_t  anim_done;
    uint8_t  active_mode;    /* 0=idle, 1=session_ready, 2=display_on */
    uint16_t err_frames;
} xg10_telemetry_t; /* 56 B */

typedef struct __attribute__((packed)) {
    uint8_t  req_type;
    uint8_t  err_code;
    uint16_t reserved;
    uint32_t free_heap;
    uint32_t min_ever_heap;
    uint32_t uptime_ticks;
} xg10_ack_t; /* 16 B */

typedef struct __attribute__((packed)) {
    uint16_t chunk_idx;  /* 0..119 */
    uint16_t chunk_y;    /* start row: 0, 4, 8, ..., 476 */
    uint16_t chunk_rows; /* fixed 4 rows */
    uint16_t flags;      /* bit 0: CAPTURE_FLAG_REFRESHED */
} xg10_capture_chunk_t; /* 8 B */

typedef struct __attribute__((packed)) {
    uint32_t probe_ver;          /* +0x00: 1 */
    uint32_t asic_id;            /* +0x04: DWLReadAsicID() */
    uint32_t mfc_clk_hz;         /* +0x08: ulClkGetRate(23) */
    uint32_t sys_mfc_reg;        /* +0x0C: *(volatile uint32_t *)0x60000078 */
    uint32_t vdec_swreg50;       /* +0x10: *(volatile uint32_t *)0x712000C8 (synth cfg 0) */
    uint32_t vdec_swreg54;       /* +0x14: *(volatile uint32_t *)0x712000D8 (synth cfg 1) */
    uint32_t vdec_swreg57;       /* +0x18: *(volatile uint32_t *)0x712000E4 (silicon fuse reg) */
    uint32_t max_dec_pic_w;      /* +0x1C: dwl_cfg.max_dec_pic_width */
    uint32_t h264_support;       /* +0x20: dwl_cfg.h264_support (0=no,1=Base,2=Main,3=High) */
    uint32_t jpeg_support;       /* +0x24: dwl_cfg.jpeg_support */
    uint32_t mpeg4_support;      /* +0x28: dwl_cfg.mpeg4_support */
    uint32_t extra_flags;        /* +0x2C: bit0..1=tiled, bit2..3=ec, bit4=stride, bit5=fieldDpb, bit8..11=refBuf */
    int32_t  h264_init_rc;       /* +0x30: signed H264DecInit(&inst, 1, 0, 1) return code */
    int32_t  mfc_h264_ok;        /* +0x34: 1 if FN_MFC_INIT(0x168) succeeded & uninited cleanly */
    uint32_t heap_before_init;   /* +0x38: free heap before FN_MFC_INIT(0x168) */
    uint32_t heap_during_init;   /* +0x3C: free heap while H.264 handle is alive */
} xg10_h264_probe_t; /* 64 B */

typedef struct __attribute__((packed)) {
    uint32_t uptime_ticks;
    uint32_t seq_changes;
    uint8_t  allow_disp;
    uint8_t  cur_page;
    uint8_t  disp_mode;
    uint8_t  flags; /* bit0=pkt10_chg, bit1=pkt11_chg, bit2=heartbeat/req, bit3=gate_chg */
    uint16_t pkt10_len;
    uint16_t pkt11_len;
    uint8_t  pkt10[VEH_PKT10_LEN];
    uint8_t  pkt11[VEH_PKT11_LEN];
} xg10_vehicle_t; /* 184 B */

typedef struct {
    uint32_t tx_seq;
    uint32_t reconnects;
    uint32_t decoded_frames;
    uint16_t err_frames;
    uint8_t  session_active;
    uint8_t  display_on;
    uint32_t last_activity_tick;
    uint32_t last_telem_tick;
    void    *mfc_handle;
    void    *jpg_raw;
    uint8_t *jpg_buf;
    uint32_t last_disp_buf;
    uint32_t pending_buf; /* vbuf queued to LCD Layer 0 awaiting VSYNC promotion */
    uint32_t disp_w;
    uint32_t disp_h;
    uint16_t win_x;
    uint16_t win_y;
    uint8_t  keep_layer1;
    uint8_t  l1_alpha;
    uint8_t  l0_alpha;
    uint8_t  set_blend;
    uint8_t  blend_saved;
    uint8_t  pad[3];
    uint32_t req_blend_reg;
    uint32_t saved_blend_reg;
    uint32_t last_rep_allow;
    uint32_t last_rep_page;
    /* Signal-triggered RAM overlay module state (zeroed on boot / unload / disconnect) */
    void          *mod_raw;
    uint8_t       *mod_mem;
    uint32_t       mod_size;
    void          *mod_rx_raw;
    uint8_t       *mod_rx;
    uint32_t       mod_rx_size;
    fn_mod_entry_t mod_entry;
    mod_api_t     *mod_api;
    uint8_t        mod_active;
    uint8_t        mod_pad[3];
} vid_state_t;

static void vid10010_task(void *param);
static void veh10011_task(void *param);

static void zero_bytes(uint8_t *dst, uint32_t n) {
    for (uint32_t i = 0; i < n; i++) {
        dst[i] = 0;
    }
}

static uint32_t copy_and_diff(uint8_t *dst, const volatile uint8_t *src, const uint8_t *prev, uint32_t n) {
    uint32_t diff = 0U;
    for (uint32_t i = 0; i < n; i++) {
        uint8_t b = src[i];
        dst[i] = b;
        if (b != prev[i]) {
            diff = 1U;
        }
    }
    return diff;
}

static int32_t send_all(int32_t sock, const uint8_t *buf, uint32_t len) {
    uint32_t sent = 0;
    while (sent < len) {
        int32_t r = FN_FR_SEND(sock, buf + sent, len - sent, 0);
        if (r <= 0) {
            return r;
        }
        sent += (uint32_t)r;
    }
    return (int32_t)sent;
}

static int32_t send_telemetry(int32_t sock, vid_state_t *st) {
    struct __attribute__((packed)) {
        xg10_hdr_t       hdr;
        xg10_telemetry_t body;
    } pkt;

    pkt.hdr.magic       = XG10_MAGIC;
    pkt.hdr.version     = XG10_VERSION;
    pkt.hdr.msg_type    = MSG_HELLO_TELEMETRY;
    pkt.hdr.flags       = 0;
    pkt.hdr.seq         = ++st->tx_seq;
    pkt.hdr.payload_len = (uint32_t)sizeof(xg10_telemetry_t);
    pkt.hdr.crc32       = 0;

    pkt.body.screen_w       = 1280U;
    pkt.body.screen_h       = 480U;
    pkt.body.caps           = CAP_TELEM | CAP_HW_MJPEG_FULLSCREEN | CAP_PIP_AND_BLEND |
                              CAP_PAGE_GESTURE_GATE | CAP_VEH_10011 | CAP_SPLASH_WATERMARK |
                              CAP_HOST_GATE_CTRL | CAP_FB_CAPTURE | CAP_H264_PROBE |
                              CAP_RAM_OVERLAY;
    pkt.body.free_heap      = FN_XPORT_GET_FREE_HEAP();
    pkt.body.min_ever_heap  = REG_MIN_EVER_HEAP;
    pkt.body.alloc_count    = REG_ALLOC_COUNT;
    pkt.body.free_count     = REG_FREE_COUNT;
    pkt.body.uptime_ticks   = FN_XTASK_GET_TICKS();
    pkt.body.vbuf0_addr     = REG_VBUF0_ADDR;
    pkt.body.vbuf0_state    = REG_VBUF0_STATE;
    pkt.body.vbuf1_addr     = REG_VBUF1_ADDR;
    pkt.body.vbuf1_state    = REG_VBUF1_STATE;
    pkt.body.reconnects     = st->reconnects;
    pkt.body.decoded_frames = st->decoded_frames;
    pkt.body.anim_done      = REG_ANIM_DONE;
    {
        uint8_t base_mode = st->display_on ? 2U : (st->session_active ? 1U : 0U);
        uint8_t pg = (uint8_t)(G_CUTOUT->cur_page & 0x0FU);
        uint8_t allow = (G_CUTOUT->allow_disp != 0U) ? 0x80U : 0U;
        pkt.body.active_mode = (uint8_t)(base_mode | (pg << 3U) | allow);
    }
    pkt.body.err_frames     = st->err_frames;

    return send_all(sock, (const uint8_t *)&pkt, (uint32_t)sizeof(pkt));
}

typedef struct __attribute__((packed)) {
    xg10_hdr_t hdr;
    xg10_ack_t body;
} xg10_ack_pkt_t;

static void fill_ack_pkt(xg10_ack_pkt_t *pkt, uint32_t seq, uint8_t req_type, uint8_t err_code) {
    pkt->hdr.magic          = XG10_MAGIC;
    pkt->hdr.version        = XG10_VERSION;
    pkt->hdr.msg_type       = MSG_ACK;
    pkt->hdr.flags          = 0U;
    pkt->hdr.seq            = seq;
    pkt->hdr.payload_len    = (uint32_t)sizeof(xg10_ack_t);
    pkt->hdr.crc32          = 0U;
    pkt->body.req_type      = req_type;
    pkt->body.err_code      = err_code;
    pkt->body.reserved      = 0U;
    pkt->body.free_heap     = FN_XPORT_GET_FREE_HEAP();
    pkt->body.min_ever_heap = REG_MIN_EVER_HEAP;
    pkt->body.uptime_ticks  = FN_XTASK_GET_TICKS();
}

static int32_t send_ack(int32_t sock, uint32_t seq, uint8_t req_type, uint8_t err_code) {
    xg10_ack_pkt_t pkt;
    fill_ack_pkt(&pkt, seq, req_type, err_code);
    return send_all(sock, (const uint8_t *)&pkt, (uint32_t)sizeof(pkt));
}

static int32_t is_valid_fb_pool(uint32_t base, uint32_t fb_addr) {
    if (base < 0x20000000U || base > (0x24000000U - 3U * FB_BYTES)) {
        return 0;
    }
    return (fb_addr == base ||
            fb_addr == (base + FB_BYTES) ||
            fb_addr == (base + 2U * FB_BYTES)) ? 1 : 0;
}

static void apply_cutout_to_fb(uint32_t *fb) {
    uint32_t mode = G_CUTOUT->mode;
    if (mode == 0U || fb == (uint32_t *)0) {
        return;
    }
    if (mode == 1U) {
        uint32_t rx = G_CUTOUT->x;
        uint32_t ry = G_CUTOUT->y;
        uint32_t rw = G_CUTOUT->w;
        uint32_t rh = G_CUTOUT->h;
        if (rx + rw > FB_STRIDE_PIX || ry + rh > FB_HEIGHT_PIX || rw == 0U || rh == 0U) {
            return;
        }
        for (uint32_t row = ry; row < ry + rh; row++) {
            uint32_t *p = fb + row * FB_STRIDE_PIX + rx;
            for (uint32_t col = 0; col < rw; col++) {
                p[col] &= 0x00FFFFFFU; /* Clear Alpha only; preserve OEM RGB for instant restore */
            }
        }
        uint32_t s = (uint32_t)(fb + ry * FB_STRIDE_PIX);
        uint32_t e = (uint32_t)(fb + (ry + rh) * FB_STRIDE_PIX);
        FN_DCACHE_CLEAN(s, e);
    } else if (mode == 2U) {
        uint32_t th = G_CUTOUT->thresh;
        uint32_t total = FB_STRIDE_PIX * FB_HEIGHT_PIX;
        for (uint32_t i = 0; i < total; i++) {
            uint32_t px = fb[i];
            uint32_t b = px & 0xFFU;
            uint32_t g = (px >> 8) & 0xFFU;
            uint32_t r = (px >> 16) & 0xFFU;
            if (r < th && g < th && b < th) {
                fb[i] = px & 0x00FFFFFFU;
            }
        }
        FN_DCACHE_CLEAN((uint32_t)fb, (uint32_t)fb + FB_BYTES);
    }
}

static void apply_cutout_both_fbs(void) {
    uint32_t base = FN_FB_GET_BASE();
    if (base < 0x20000000U || base >= 0x24000000U) {
        return;
    }
    /* OEM AWTK pool (0x20063230) allocates 3 framebuffers: fb0, fb1, fb2 */
    for (uint32_t b = 0; b < 3U; b++) {
        apply_cutout_to_fb((uint32_t *)(base + b * FB_BYTES));
    }
}

static void restore_alpha_both_fbs(uint32_t prev_mode, uint32_t rx, uint32_t ry,
                                   uint32_t rw, uint32_t rh) {
    uint32_t base = FN_FB_GET_BASE();
    if (base < 0x20000000U || base >= 0x24000000U) {
        return;
    }
    for (uint32_t b = 0; b < 3U; b++) {
        uint32_t *fb = (uint32_t *)(base + b * FB_BYTES);
        if (prev_mode == 1U && rx + rw <= FB_STRIDE_PIX && ry + rh <= FB_HEIGHT_PIX && rw > 0U && rh > 0U) {
            for (uint32_t row = ry; row < ry + rh; row++) {
                uint32_t *p = fb + row * FB_STRIDE_PIX + rx;
                for (uint32_t col = 0; col < rw; col++) {
                    p[col] |= 0xFF000000U;
                }
            }
            FN_DCACHE_CLEAN((uint32_t)(fb + ry * FB_STRIDE_PIX),
                            (uint32_t)(fb + (ry + rh) * FB_STRIDE_PIX));
        } else if (prev_mode == 2U) {
            uint32_t total = FB_STRIDE_PIX * FB_HEIGHT_PIX;
            for (uint32_t i = 0; i < total; i++) {
                fb[i] |= 0xFF000000U;
            }
            FN_DCACHE_CLEAN((uint32_t)fb, (uint32_t)fb + FB_BYTES);
        }
    }
}

static void hide_video_layer(vid_state_t *st) {
    uint32_t prev_cut = G_CUTOUT->mode;
    uint32_t prev_x = G_CUTOUT->x;
    uint32_t prev_y = G_CUTOUT->y;
    uint32_t prev_w = G_CUTOUT->w;
    uint32_t prev_h = G_CUTOUT->h;
    G_CUTOUT->mode = 0U;

    if (prev_cut != 0U) {
        /* Keep layer 0 visible while we arm restore_cnt & drain any in-flight AWTK frame */
        G_CUTOUT->restore_cnt = 4U;
        restore_alpha_both_fbs(prev_cut, prev_x, prev_y, prev_w, prev_h);
        FN_VTASK_DELAY(40U);
        /* Second pass guarantees any AWTK frame that was mid-cutout at STOP is 100% opaque */
        restore_alpha_both_fbs(2U, 0U, 0U, FB_STRIDE_PIX, FB_HEIGHT_PIX);
        FN_LCD_WAIT_VSYNC();
    }

    if (st->display_on || st->blend_saved) {
        /* Restore original LCD blending, coefficients, and AWTK cluster layer 1 */
        if (st->blend_saved) {
            REG_LCD_BLENDING_CFG = st->saved_blend_reg;
            st->blend_saved = 0U;
        }
        FN_LCD_COEFF_ENABLE(0, 0);
        FN_LCD_SET_MULT_COEF(0, 64U);
        FN_LCD_COEFF_ENABLE(1, 0);
        FN_LCD_SET_MULT_COEF(1, 64U);
        FN_LCD_ENABLE(0, 0);
        FN_LCD_ENABLE(1, 1);
        FN_ENTER_CRITICAL();
        FN_LCD_SET_SYNC(1);
        FN_LCD_SET_SYNC(0);
        FN_EXIT_CRITICAL();
        /* Wait one VSYNC so Layer 0 stops scanning before releasing display/pending buffers */
        FN_LCD_WAIT_VSYNC();
        st->display_on = 0U;
    }
    st->disp_w = 0U;
    st->disp_h = 0U;
    G_CUTOUT->video_state = 0U;
}

static void stop_video_session(vid_state_t *st) {
    hide_video_layer(st);
    if (st->pending_buf != 0U || st->last_disp_buf != 0U) {
        if (FN_VBUF_LOCK(50U) == 1) {
            if (st->pending_buf != 0U) {
                FN_VBUF_RELEASE(st->pending_buf);
            }
            if (st->last_disp_buf != 0U && st->last_disp_buf != st->pending_buf) {
                FN_VBUF_RELEASE(st->last_disp_buf);
            }
            FN_VBUF_UNLOCK();
        }
        st->pending_buf = 0U;
        st->last_disp_buf = 0U;
    }
    if (st->mfc_handle != (void *)0) {
        FN_MFC_UNINIT(st->mfc_handle);
        st->mfc_handle = (void *)0;
    }
    if (st->jpg_raw != (void *)0) {
        FN_VPORT_FREE(st->jpg_raw);
        st->jpg_raw = (void *)0;
        st->jpg_buf = (uint8_t *)0;
    }
    st->win_x = 0U;
    st->win_y = 0U;
    st->keep_layer1 = 0U;
    st->l1_alpha = 0U;
    st->l0_alpha = 0U;
    st->set_blend = 0U;
    st->session_active = 0U;
}

/* Display embedded 1280x480 full-screen "power by #ccffee" splash matching OEM dark/light theme.
 * Strictly zero heap allocation: decodes directly from 64-byte aligned DDR splash blob @ 0x2028D000.
 */
static void play_splash_if_requested(vid_state_t *st) {
    if (G_CUTOUT->splash_req == 0U || G_CUTOUT->allow_disp == 0U || REG_ANIM_DONE == 0U) {
        return;
    }
    G_CUTOUT->splash_req = 0U;
    if (st->session_active || st->display_on) {
        return;
    }

    const splash_hdr_t *sh = (const splash_hdr_t *)SPLASH_HDR_VA;
    if (sh->magic != SPLASH_MAGIC) {
        return;
    }
    /* OEM theme flag @ pkt10[+0x68] & 0x3F: 1 = Dark theme (#DAE2E6 text), != 1 = Light theme (#080D11 text) */
    uint8_t theme = (*(const volatile uint8_t *)(VEH_PKT10_ADDR + 0x68U)) & 0x3FU;
    uint32_t jpg_addr = (theme == 1U) ? sh->dark_addr : sh->light_addr;
    uint32_t jpg_len  = (theme == 1U) ? sh->dark_len  : sh->light_len;
    uint32_t dur_ms   = (sh->duration_ms >= 200U && sh->duration_ms <= 5000U) ? sh->duration_ms : 2000U;
    if (jpg_addr == 0U || jpg_len < 16U || jpg_len > MAX_JPEG_SIZE) {
        return;
    }

    void *mfc = FN_MFC_INIT(MFC_FMT_JPEG);
    if (mfc == (void *)0) {
        return;
    }
    if (FN_VBUF_LOCK(10U) != 1) {
        FN_MFC_UNINIT(mfc);
        return;
    }
    if (REG_VBUF0_STATE != 0U && REG_VBUF1_STATE != 0U) {
        FN_VBUF_UNLOCK();
        FN_MFC_UNINIT(mfc);
        return;
    }
    uint32_t out_buf = FN_VBUF_GET_FREE();
    if (out_buf == 0U) {
        FN_VBUF_UNLOCK();
        FN_MFC_UNINIT(mfc);
        return;
    }

    FN_DCACHE_CLEAN(jpg_addr, jpg_addr + jpg_len);
    mfc_jpeg_hdr_t hdr;
    zero_bytes((uint8_t *)&hdr, (uint32_t)sizeof(hdr));
    hdr.mfc_handle = mfc;
    hdr.jpg_addr   = jpg_addr;
    hdr.jpg_size   = jpg_len;
    hdr.y_addr     = out_buf;

    int32_t rc = FN_MFC_JPEGDEC(&hdr);
    if (rc != 0 || hdr.y_addr == 0U || hdr.uv_addr == 0U ||
        hdr.out_fmt != MFC_OUT_YUV420SP || hdr.coded_w == 0U || hdr.coded_h == 0U ||
        hdr.coded_w > 1280U || hdr.coded_h > 480U) {
        FN_VBUF_RELEASE(out_buf);
        FN_VBUF_UNLOCK();
        FN_MFC_UNINIT(mfc);
        return;
    }

    G_CUTOUT->mode = 0U;
    G_CUTOUT->video_state = 1U; /* 1 = Full-screen splash active */
    FN_LCD_SET_POS(0, 0, 0);
    FN_LCD_SET_SIZE(0, (uint32_t)hdr.coded_w, (uint32_t)hdr.coded_h);
    FN_LCD_SET_FMT(0, 0);
    FN_LCD_SET_YUV420_MODE(0, 1);
    FN_LCD_COEFF_ENABLE(0, 0);
    FN_LCD_SET_MULT_COEF(0, 64U);
    FN_LCD_COEFF_ENABLE(1, 0);
    FN_LCD_SET_MULT_COEF(1, 64U);
    FN_LCD_SET_YADDR(0, hdr.y_addr);
    FN_LCD_SET_UADDR(0, hdr.uv_addr);
    FN_LCD_SET_VADDR(0, hdr.v_addr);
    FN_LCD_ENABLE(0, 1);
    FN_LCD_ENABLE(1, 0);
    FN_ENTER_CRITICAL();
    FN_LCD_SET_SYNC(0);
    FN_LCD_SET_SYNC(1);
    FN_EXIT_CRITICAL();
    FN_LCD_WAIT_VSYNC();
    FN_VBUF_SET_DISPLAY(out_buf);
    FN_VBUF_UNLOCK();

    /* Hold splash for dur_ms (2000ms), aborting early if user cancels allow_disp */
    uint32_t elapsed = 0U;
    while (elapsed < dur_ms && G_CUTOUT->allow_disp != 0U) {
        FN_VTASK_DELAY(50U);
        elapsed += 50U;
    }

    /* Cleanly restore OEM layer 1 & free splash vbuf + MFC before handing over to video or idle */
    FN_LCD_ENABLE(1, 1);
    FN_LCD_ENABLE(0, 0);
    FN_ENTER_CRITICAL();
    FN_LCD_SET_SYNC(0);
    FN_LCD_SET_SYNC(1);
    FN_EXIT_CRITICAL();
    FN_LCD_WAIT_VSYNC();
    if (FN_VBUF_LOCK(50U) == 1) {
        FN_VBUF_RELEASE(out_buf);
        FN_VBUF_UNLOCK();
    }
    FN_MFC_UNINIT(mfc);
    G_CUTOUT->video_state = 0U;
}

static void delay_checking_splash(vid_state_t *st, uint32_t total_ms) {
    uint32_t done = 0U;
    while (done < total_ms) {
        play_splash_if_requested(st);
        uint32_t step = (total_ms - done > 100U) ? 100U : (total_ms - done);
        FN_VTASK_DELAY(step);
        done += step;
    }
}

static uint8_t apply_start_cfg(vid_state_t *st, const xg10_start_cfg_t *cfg, uint8_t force_reset) {
    if (cfg != (const xg10_start_cfg_t *)0) {
        uint8_t l0_max = (cfg->keep_layer1 == 2U) ? 255U : 64U;
        if (cfg->x >= 1280U || cfg->y >= 480U || cfg->l1_alpha > 64U || cfg->l0_alpha > l0_max) {
            return ERR_BAD_FRAME;
        }
        uint8_t sb = ((cfg->flags & START_FLAG_SET_BLEND) != 0U) ? 1U : 0U;
        if (force_reset || st->win_x != cfg->x || st->win_y != cfg->y ||
            st->keep_layer1 != cfg->keep_layer1 || st->l1_alpha != cfg->l1_alpha ||
            st->l0_alpha != cfg->l0_alpha || st->set_blend != sb ||
            st->req_blend_reg != cfg->blend_reg) {
            st->win_x = cfg->x;
            st->win_y = cfg->y;
            st->keep_layer1 = cfg->keep_layer1;
            st->l1_alpha = cfg->l1_alpha;
            st->l0_alpha = cfg->l0_alpha;
            st->set_blend = sb;
            st->req_blend_reg = cfg->blend_reg;
            st->disp_w = 0U;
            st->disp_h = 0U;
        }
    } else if (force_reset) {
        st->win_x = 0U;
        st->win_y = 0U;
        st->keep_layer1 = 0U;
        st->l1_alpha = 0U;
        st->l0_alpha = 0U;
        st->set_blend = 0U;
        st->req_blend_reg = 0U;
        st->disp_w = 0U;
        st->disp_h = 0U;
    }
    return ERR_OK;
}

static uint8_t start_video_session(vid_state_t *st, const xg10_start_cfg_t *cfg) {
    if (REG_ANIM_DONE == 0U || st->mod_raw != (void *)0) {
        return ERR_BUSY;
    }
    if (G_CUTOUT->allow_disp == 0U) {
        return ERR_DISALLOWED;
    }
    if (apply_start_cfg(st, cfg, 1U) != ERR_OK) {
        return ERR_BAD_FRAME;
    }

    if (st->jpg_raw == (void *)0) {
        void *raw = FN_PVPORT_MALLOC(MAX_JPEG_SIZE + JPEG_ALIGN);
        if (raw == (void *)0) {
            return ERR_OOM;
        }
        st->jpg_raw = raw;
        uint32_t aligned = ((uint32_t)raw + (JPEG_ALIGN - 1U)) & ~(JPEG_ALIGN - 1U);
        st->jpg_buf = (uint8_t *)aligned;
    }
    if (st->mfc_handle == (void *)0) {
        void *h = FN_MFC_INIT(MFC_FMT_JPEG);
        if (h == (void *)0) {
            FN_VPORT_FREE(st->jpg_raw);
            st->jpg_raw = (void *)0;
            st->jpg_buf = (uint8_t *)0;
            return ERR_MFC_INIT;
        }
        st->mfc_handle = h;
    }
    st->session_active = 1U;
    st->last_activity_tick = FN_XTASK_GET_TICKS();
    return ERR_OK;
}

static void present_nv12_layer0(vid_state_t *st, uint32_t y_addr, uint32_t uv_addr,
                                uint32_t v_addr, uint32_t w, uint32_t h) {
    /* Configure LCD layer 0 (and optional PiP/blending) on first valid frame or config change */
    uint8_t need_cfg = (!st->display_on || st->disp_w != w || st->disp_h != h) ? 1U : 0U;
    if (need_cfg != 0U) {
        if (st->set_blend) {
            if (!st->blend_saved) {
                st->saved_blend_reg = REG_LCD_BLENDING_CFG;
                st->blend_saved = 1U;
            }
            REG_LCD_BLENDING_CFG = st->req_blend_reg;
        }
        FN_LCD_SET_YUV420_MODE(0, 1); /* 1 = Semi-Planar NV12 (separate reg 0x8C from SET_FMT 0x5C) */
        if (st->keep_layer1 != 2U && st->l0_alpha > 0U) {
            FN_LCD_COEFF_ENABLE(0, 1);
            FN_LCD_SET_MULT_COEF(0, st->l0_alpha);
        } else {
            FN_LCD_COEFF_ENABLE(0, 0);
            FN_LCD_SET_MULT_COEF(0, 64U);
        }
        if (st->l1_alpha > 0U) {
            FN_LCD_COEFF_ENABLE(1, 1);
            FN_LCD_SET_MULT_COEF(1, st->l1_alpha);
        } else {
            FN_LCD_COEFF_ENABLE(1, 0);
            FN_LCD_SET_MULT_COEF(1, 64U);
        }
        if (st->keep_layer1 == 1U || st->keep_layer1 == 2U) {
            G_CUTOUT->restore_cnt = 0U;
            G_CUTOUT->x = st->win_x;
            G_CUTOUT->y = st->win_y;
            G_CUTOUT->w = w;
            G_CUTOUT->h = h;
            G_CUTOUT->thresh = (st->l0_alpha > 0U) ? (uint32_t)st->l0_alpha : 24U;
            G_CUTOUT->mode = st->keep_layer1;
            /* Immediately punch alpha hole on all 3 AWTK FBs (even if dashboard is static) */
            apply_cutout_both_fbs();
        } else {
            G_CUTOUT->mode = 0U;
        }
        FN_LCD_ENABLE(0, 1);
        FN_LCD_ENABLE(1, (st->keep_layer1 != 0U) ? 1U : 0U);
        st->display_on = 1U;
        st->disp_w = w;
        st->disp_h = h;
        G_CUTOUT->video_state = (st->keep_layer1 == 0U) ? 2U : ((st->keep_layer1 == 1U) ? 3U : 4U);
    }

    /* Atomic Layer 0 flip via OEM 0x20063B2C: critical POS/SIZE/FMT/Y/U/V/SYNC(0) + g_lcd_pending[0]=1 */
    lcd_osd_sync_cfg_t flip_cfg;
    flip_cfg.x      = (int32_t)st->win_x;
    flip_cfg.y      = (int32_t)st->win_y;
    flip_cfg.w      = w;
    flip_cfg.h      = h;
    flip_cfg.fmt    = 0U; /* 0 = YUV420 */
    flip_cfg.y_addr = y_addr;
    flip_cfg.u_addr = uv_addr;
    flip_cfg.v_addr = v_addr;
    FN_LCD_ATOMIC_FLIP(0, &flip_cfg);

    if (need_cfg != 0U) {
        /* Latch Layer 1 enable/disable/coeff changes atomically on first frame or config change only */
        FN_ENTER_CRITICAL();
        FN_LCD_SET_SYNC(1);
        FN_EXIT_CRITICAL();
    }
}

static uint8_t decode_and_display_mjpeg(vid_state_t *st, uint32_t jpg_len) {
    if (G_CUTOUT->allow_disp == 0U) {
        if (st->session_active) {
            stop_video_session(st);
        }
        return ERR_DISALLOWED;
    }
    if (!st->session_active || st->jpg_buf == (uint8_t *)0 || st->mfc_handle == (void *)0) {
        return ERR_NO_SESSION;
    }
    if (jpg_len < 16U || jpg_len > MAX_JPEG_SIZE) {
        st->err_frames++;
        return ERR_BAD_FRAME;
    }
    /* Minimal JPEG SOI check */
    if (st->jpg_buf[0] != 0xFFU || st->jpg_buf[1] != 0xD8U) {
        st->err_frames++;
        return ERR_BAD_FRAME;
    }
    if (REG_ANIM_DONE == 0U) {
        return ERR_BUSY;
    }

    if (FN_VBUF_LOCK(10U) != 1) {
        st->err_frames++;
        return ERR_VBUF_BUSY;
    }

    /* Lazy VSYNC promotion: ensure previous flip completed before recycling the prior display vbuf */
    if (st->pending_buf != 0U) {
        if (FN_LCD_IS_FLIP_DONE(0) == 0) {
            FN_LCD_WAIT_VSYNC();
        }
        FN_VBUF_SET_DISPLAY(st->pending_buf);
        st->last_disp_buf = st->pending_buf;
        st->pending_buf = 0U;
    }

    /* Guard against configASSERT inside video_buf_get_free when both slots are busy */
    if (REG_VBUF0_STATE != 0U && REG_VBUF1_STATE != 0U) {
        FN_VBUF_UNLOCK();
        st->err_frames++;
        return ERR_VBUF_BUSY;
    }

    uint32_t out_buf = FN_VBUF_GET_FREE();
    if (out_buf == 0U) {
        FN_VBUF_UNLOCK();
        st->err_frames++;
        return ERR_VBUF_BUSY;
    }

    /* Clean D-cache for JPEG bitstream so Hantro G1 DMA reads fresh DDR bytes */
    uint32_t jpg_start = (uint32_t)st->jpg_buf;
    FN_DCACHE_CLEAN(jpg_start, jpg_start + jpg_len);

    mfc_jpeg_hdr_t hdr;
    zero_bytes((uint8_t *)&hdr, (uint32_t)sizeof(hdr));
    hdr.mfc_handle = st->mfc_handle;
    hdr.jpg_addr   = jpg_start;
    hdr.jpg_size   = jpg_len;
    hdr.y_addr     = out_buf;

    int32_t rc = FN_MFC_JPEGDEC(&hdr);
    if (rc != 0 || hdr.y_addr == 0U || hdr.uv_addr == 0U ||
        hdr.out_fmt != MFC_OUT_YUV420SP ||
        hdr.coded_w == 0U || hdr.coded_h == 0U ||
        ((uint32_t)st->win_x + (uint32_t)hdr.coded_w) > 1280U ||
        ((uint32_t)st->win_y + (uint32_t)hdr.coded_h) > 480U) {
        FN_VBUF_RELEASE(out_buf);
        FN_VBUF_UNLOCK();
        st->err_frames++;
        return ERR_DECODE_FAIL;
    }

    /* Present decoded NV12 frame on Layer 0 via shared atomic flip path */
    present_nv12_layer0(st, hdr.y_addr, hdr.uv_addr, hdr.v_addr, (uint32_t)hdr.coded_w, (uint32_t)hdr.coded_h);

    /* Defer VSYNC wait & FN_VBUF_SET_DISPLAY promotion to next frame or stop_video_session */
    st->pending_buf = out_buf;
    FN_VBUF_UNLOCK();

    st->decoded_frames++;
    st->last_activity_tick = FN_XTASK_GET_TICKS();
    return ERR_OK;
}

/* Periodic maintenance: splash trigger, gesture cutoff, 3s watchdog & telemetry. */
static int32_t service_timers(int32_t sock, vid_state_t *st) {
    /* Play 2s full-screen watermark BEFORE notifying host of allow=1 so video takes over cleanly after splash */
    if (!st->session_active && G_CUTOUT->splash_req != 0U && G_CUTOUT->allow_disp != 0U) {
        play_splash_if_requested(st);
    }
    uint32_t now = FN_XTASK_GET_TICKS();
    uint32_t cur_allow = G_CUTOUT->allow_disp;
    uint32_t cur_page = G_CUTOUT->cur_page;
    if (st->session_active && (cur_allow == 0U || (uint32_t)(now - st->last_activity_tick) >= WATCHDOG_TICKS)) {
        stop_video_session(st);
    }
    if (st->mod_active != 0U && st->display_on != 0U &&
        (cur_allow == 0U || (uint32_t)(now - st->last_activity_tick) >= WATCHDOG_TICKS)) {
        if (st->mod_entry != (fn_mod_entry_t)0) {
            st->mod_entry(st->mod_api, MOD_OP_STOP_VIDEO, 0U, (uint8_t *)0, 0U,
                          (const uint8_t **)0, (uint32_t *)0);
        }
        hide_video_layer(st);
    }
    if ((uint32_t)(now - st->last_telem_tick) >= TELEM_PERIOD_TICKS ||
        cur_allow != st->last_rep_allow || cur_page != st->last_rep_page) {
        st->last_rep_allow = cur_allow;
        st->last_rep_page = cur_page;
        int32_t sr = send_telemetry(sock, st);
        if (sr <= 0) {
            return sr;
        }
        st->last_telem_tick = now;
    }
    return 1;
}

static void check_capture_session_guard(vid_state_t *st, uint32_t now) {
    if (st->session_active &&
        (G_CUTOUT->allow_disp == 0U || (uint32_t)(now - st->last_activity_tick) >= WATCHDOG_TICKS)) {
        stop_video_session(st);
    }
}

/* Bounded TCP send with capture deadline and live gesture/watchdog enforcement.
 * Returns 1 on full transfer, -1 on error/timeout (caller must drop connection).
 */
static int32_t send_all_bounded(int32_t sock, const uint8_t *buf, uint32_t len,
                                uint32_t cap_start, vid_state_t *st) {
    uint32_t sent = 0U;
    while (sent < len) {
        uint32_t now = FN_XTASK_GET_TICKS();
        check_capture_session_guard(st, now);
        now = FN_XTASK_GET_TICKS();
        if ((uint32_t)(now - cap_start) >= CAPTURE_TIMEOUT_TICKS) {
            return -1;
        }
        int32_t r = FN_FR_SEND(sock, buf + sent, len - sent, 0);
        if (r < 0) {
            return -1;
        }
        if (r == 0) {
            now = FN_XTASK_GET_TICKS();
            check_capture_session_guard(st, now);
            now = FN_XTASK_GET_TICKS();
            if ((uint32_t)(now - cap_start) >= CAPTURE_TIMEOUT_TICKS) {
                return -1;
            }
            continue;
        }
        sent += (uint32_t)r;
    }
    return 1;
}

/* Best-effort L1 framebuffer capture (120 x 4-row chunks, zero heap allocation).
 * Never refreshes st->last_activity_tick so capture cannot extend the 3s video watchdog.
 */
static int32_t handle_capture_req(int32_t sock, uint32_t req_seq,
                                  uint32_t payload_len, vid_state_t *st) {
    if (payload_len != 0U) {
        return send_ack(sock, req_seq, MSG_CAPTURE_REQ, ERR_BAD_FRAME);
    }

    /* Read sequence before last_fb (paired with barrier in hook_fb_push_ready) to never miss refreshes. */
    uint32_t seq_before = G_CUTOUT->fb_push_seq;
    __asm__ volatile("" ::: "memory");
    uint32_t fb = G_CUTOUT->last_fb;
    uint32_t base = FN_FB_GET_BASE();
    if (!is_valid_fb_pool(base, fb)) {
        return send_ack(sock, req_seq, MSG_CAPTURE_REQ, ERR_BUSY);
    }

    struct __attribute__((packed)) {
        xg10_hdr_t           hdr;
        xg10_capture_chunk_t meta;
    } pkt;

    const uint32_t chunk_bytes = CAPTURE_CHUNK_ROWS * FB_STRIDE_PIX * 4U; /* 20,480 B */
    const uint32_t cap_start = FN_XTASK_GET_TICKS();
    const uint8_t *fb_bytes = (const uint8_t *)fb;

    pkt.hdr.magic       = XG10_MAGIC;
    pkt.hdr.version     = XG10_VERSION;
    pkt.hdr.msg_type    = MSG_CAPTURE_DATA;
    pkt.hdr.flags       = 0U;
    pkt.hdr.seq         = req_seq;
    pkt.hdr.payload_len = (uint32_t)sizeof(xg10_capture_chunk_t) + chunk_bytes;
    pkt.hdr.crc32       = 0U;

    for (uint32_t idx = 0U; idx < CAPTURE_TOTAL_CHUNKS; idx++) {
        check_capture_session_guard(st, FN_XTASK_GET_TICKS());

        pkt.meta.chunk_idx  = (uint16_t)idx;
        pkt.meta.chunk_y    = (uint16_t)(idx * CAPTURE_CHUNK_ROWS);
        pkt.meta.chunk_rows = (uint16_t)CAPTURE_CHUNK_ROWS;
        pkt.meta.flags      = (G_CUTOUT->fb_push_seq != seq_before) ? CAPTURE_FLAG_REFRESHED : 0U;

        if (send_all_bounded(sock, (const uint8_t *)&pkt, (uint32_t)sizeof(pkt), cap_start, st) <= 0) {
            return -1;
        }
        if (send_all_bounded(sock, fb_bytes + idx * chunk_bytes, chunk_bytes, cap_start, st) <= 0) {
            return -1;
        }
        if (((idx + 1U) & 3U) == 0U && (idx + 1U) < CAPTURE_TOTAL_CHUNKS) {
            FN_VTASK_DELAY(1U);
        }
    }

    xg10_ack_pkt_t ack;
    fill_ack_pkt(&ack, req_seq, MSG_CAPTURE_REQ, ERR_OK);
    return send_all_bounded(sock, (const uint8_t *)&ack, (uint32_t)sizeof(ack), cap_start, st);
}

/* Read-only, on-demand H.264 hardware capability probe (zero LCD/vbuf side effects).
 * Strictly requires idle VDEC (REG_ANIM_DONE != 0 && !st->session_active) and never
 * refreshes st->last_activity_tick.
 */
static int32_t handle_h264_probe_req(int32_t sock, uint32_t req_seq,
                                     uint32_t payload_len, vid_state_t *st) {
    if (payload_len != 0U) {
        return send_ack(sock, req_seq, MSG_H264_PROBE_REQ, ERR_BAD_FRAME);
    }
    if (REG_ANIM_DONE == 0U || st->session_active != 0U || st->mod_active != 0U) {
        return send_ack(sock, req_seq, MSG_H264_PROBE_REQ, ERR_BUSY);
    }

    struct __attribute__((packed)) {
        xg10_hdr_t        hdr;
        xg10_h264_probe_t body;
    } pkt;
    zero_bytes((uint8_t *)&pkt, (uint32_t)sizeof(pkt));

    pkt.hdr.magic       = XG10_MAGIC;
    pkt.hdr.version     = XG10_VERSION;
    pkt.hdr.msg_type    = MSG_H264_PROBE_DATA;
    pkt.hdr.flags       = 0U;
    pkt.hdr.seq         = req_seq;
    pkt.hdr.payload_len = (uint32_t)sizeof(xg10_h264_probe_t);
    pkt.hdr.crc32       = 0U;

    pkt.body.probe_ver   = H264_PROBE_VERSION;
    pkt.body.mfc_clk_hz  = FN_CLK_GET_RATE(CLK_ID_MFC);
    pkt.body.sys_mfc_reg = REG_SYS_MFC_CFG;

    uint32_t asic_id = FN_DWL_READ_ASIC_ID();
    pkt.body.asic_id = asic_id;

    dwl_hw_cfg_t cfg;
    zero_bytes((uint8_t *)&cfg, (uint32_t)sizeof(cfg));
    FN_DWL_READ_ASIC_CFG(&cfg);

    if (asic_id != 0xFFFFFFFFU) {
        pkt.body.vdec_swreg50 = REG_VDEC_SWREG50;
        pkt.body.vdec_swreg54 = REG_VDEC_SWREG54;
        pkt.body.vdec_swreg57 = REG_VDEC_SWREG57;
    }

    pkt.body.max_dec_pic_w = cfg.max_dec_pic_width;
    pkt.body.h264_support  = cfg.h264_support;
    pkt.body.jpeg_support  = cfg.jpeg_support;
    pkt.body.mpeg4_support = cfg.mpeg4_support;
    pkt.body.extra_flags   =
        (cfg.tiled_mode_support & 0x03U) |
        ((cfg.ec_support & 0x03U) << 2U) |
        ((cfg.stride_support & 0x01U) << 4U) |
        ((cfg.field_dpb_support & 0x01U) << 5U) |
        ((cfg.ref_buf_support & 0x0FU) << 8U);

    /* 1. Direct H264DecInit(noOutputReordering=1, freezeConceal=0, displaySmoothing=1) for exact rc */
    void *h264_inst = (void *)0;
    int32_t raw_rc = FN_H264DEC_INIT(&h264_inst, 1U, 0U, 1U);
    int32_t rc = (int32_t)(int16_t)raw_rc;
    pkt.body.h264_init_rc = rc;
    if (rc == 0 && h264_inst != (void *)0) {
        FN_H264DEC_RELEASE(h264_inst);
    }

    /* 2. Test OEM FN_MFC_INIT(0x168) / FN_MFC_UNINIT wrapper & measure exact live heap footprint */
    uint32_t heap_before = FN_XPORT_GET_FREE_HEAP();
    pkt.body.heap_before_init = heap_before;
    pkt.body.heap_during_init = heap_before;
    pkt.body.mfc_h264_ok      = 0;

    if (rc == 0) {
        void *mfc = FN_MFC_INIT(MFC_FMT_H264_NOREORDER);
        if (mfc != (void *)0) {
            pkt.body.heap_during_init = FN_XPORT_GET_FREE_HEAP();
            pkt.body.mfc_h264_ok      = 1;
            FN_MFC_UNINIT(mfc);
        }
    }

    if (send_all(sock, (const uint8_t *)&pkt, (uint32_t)sizeof(pkt)) <= 0) {
        return -1;
    }
    return send_ack(sock, req_seq, MSG_H264_PROBE_REQ, ERR_OK);
}

/* Read exact `need` bytes into `dst` (or discard if dst == NULL).
 * Runs watchdog & telemetry cleanly while waiting for data.
 * Only refreshes video activity when touch_activity != 0 (active MJPEG payload).
 * Returns 1 on success, <= 0 on disconnect/error.
 */
static int32_t recv_exact(int32_t sock, void *fdset, vid_state_t *st,
                          uint8_t *dst, uint32_t need, uint8_t touch_activity) {
    uint8_t discard[256];
    uint32_t got = 0U;
    uint8_t guard_jpg = (touch_activity != 0U || (dst != (uint8_t *)0 && dst == st->jpg_buf)) ? 1U : 0U;

    while (got < need) {
        int32_t ev = FN_FR_SELECT(fdset, 100U);
        if (ev < 0) {
            return -1;
        }
        if (ev > 0) {
            uint32_t bits = FN_FR_FD_ISSET(sock, fdset);
            if ((bits & FR_EV_EXCEPT) != 0U) {
                return -1;
            }
            if ((bits & FR_EV_READ) != 0U) {
                uint32_t rem = need - got;
                uint8_t *target;
                uint32_t ask;
                if (dst != (uint8_t *)0) {
                    target = dst + got;
                    ask = (rem > VID10010_RECV_CHUNK) ? VID10010_RECV_CHUNK : rem;
                } else {
                    target = discard;
                    ask = (rem > sizeof(discard)) ? (uint32_t)sizeof(discard) : rem;
                }
                int32_t r = FN_FR_RECV(sock, target, ask, 0);
                if (r <= 0) {
                    return -1;
                }
                got += (uint32_t)r;
                if (touch_activity && st->session_active) {
                    st->last_activity_tick = FN_XTASK_GET_TICKS();
                }
            }
        }
        if (got == 0U) {
            /* Idle between frames: run watchdog + 2s telemetry */
            if (service_timers(sock, st) <= 0) {
                return -1;
            }
            if (guard_jpg && (!st->session_active || st->jpg_buf != dst)) {
                /* Session stopped (watchdog/allow_disp=0) while waiting for payload: abort to prevent UAF */
                return -1;
            }
        } else {
            /* Mid-frame stall: if watchdog fires, abort recv immediately to avoid UAF on jpg_buf */
            uint32_t now = FN_XTASK_GET_TICKS();
            if (st->session_active && (uint32_t)(now - st->last_activity_tick) >= WATCHDOG_TICKS) {
                stop_video_session(st);
                return -1;
            }
        }
    }
    return 1;
}

/* ---- Signal-Triggered RAM Overlay Loader (V1.19, zero boot/idle footprint) ---- */
static uint32_t crc32_ieee(const uint8_t *data, uint32_t len) {
    uint32_t crc = 0xFFFFFFFFU;
    for (uint32_t i = 0U; i < len; i++) {
        crc ^= (uint32_t)data[i];
        for (uint32_t b = 0U; b < 8U; b++) {
            uint32_t mask = (uint32_t)(-(int32_t)(crc & 1U));
            crc = (crc >> 1U) ^ (0xEDB88320U & mask);
        }
    }
    return ~crc;
}

static uint8_t mod_api_present_nv12(void *ctx, uint32_t y_addr, uint32_t uv_addr,
                                    uint32_t w, uint32_t h, const xg10_start_cfg_t *cfg) {
    vid_state_t *st = (vid_state_t *)ctx;
    if (st == (vid_state_t *)0) {
        return ERR_BAD_FRAME;
    }
    if (G_CUTOUT->allow_disp == 0U) {
        if (st->display_on) {
            hide_video_layer(st);
        }
        return ERR_DISALLOWED;
    }
    if (REG_ANIM_DONE == 0U) {
        return ERR_BUSY;
    }
    if (y_addr == 0U || uv_addr == 0U || w == 0U || h == 0U ||
        apply_start_cfg(st, cfg, 0U) != ERR_OK ||
        ((uint32_t)st->win_x + w) > 1280U || ((uint32_t)st->win_y + h) > 480U) {
        return ERR_BAD_FRAME;
    }
    present_nv12_layer0(st, y_addr, uv_addr, 0U, w, h);
    st->decoded_frames++;
    st->last_activity_tick = FN_XTASK_GET_TICKS();
    return ERR_OK;
}

static void mod_api_hide_video(void *ctx) {
    if (ctx != (void *)0) {
        hide_video_layer((vid_state_t *)ctx);
    }
}

static uint32_t mod_api_get_allow_disp(void) {
    return G_CUTOUT->allow_disp;
}

static void mod_api_kick_watchdog(void *ctx) {
    if (ctx != (void *)0) {
        ((vid_state_t *)ctx)->last_activity_tick = FN_XTASK_GET_TICKS();
    }
}

static void init_mod_api(mod_api_t *api, vid_state_t *st) {
    static const mod_api_t tmpl = {
        F510S_MOD_ABI_VERSION,
        (uint32_t)sizeof(mod_api_t),
        (void *)0,
        FN_PVPORT_MALLOC,
        FN_VPORT_FREE,
        FN_XPORT_GET_FREE_HEAP,
        FN_XTASK_GET_TICKS,
        FN_VTASK_DELAY,
        FN_DCACHE_CLEAN,
        FN_DCACHE_CLEAN_INV,
        FN_ICACHE_INV_ALL,
        FN_BPIALL,
        mod_api_present_nv12,
        mod_api_hide_video,
        FN_LCD_WAIT_VSYNC,
        FN_LCD_IS_FLIP_DONE,
        mod_api_get_allow_disp,
        mod_api_kick_watchdog
    };
    const uint32_t *src = (const uint32_t *)&tmpl;
    uint32_t *dst = (uint32_t *)api;
    for (uint32_t i = 0U; i < (uint32_t)(sizeof(mod_api_t) / 4U); i++) {
        dst[i] = src[i];
    }
    api->ctx = (void *)st;
    st->mod_api = api;
}

static void unload_ram_module(vid_state_t *st) {
    if (st->mod_active != 0U && st->mod_entry != (fn_mod_entry_t)0) {
        st->mod_entry(st->mod_api, MOD_OP_UNINIT, 0U, (uint8_t *)0, 0U,
                      (const uint8_t **)0, (uint32_t *)0);
    }
    st->mod_active = 0U;
    st->mod_entry  = (fn_mod_entry_t)0;
    if (st->display_on || st->blend_saved) {
        hide_video_layer(st);
    }
    if (st->mod_rx_raw != (void *)0) {
        FN_VPORT_FREE(st->mod_rx_raw);
        st->mod_rx_raw  = (void *)0;
        st->mod_rx      = (uint8_t *)0;
        st->mod_rx_size = 0U;
    }
    if (st->mod_raw != (void *)0) {
        FN_VPORT_FREE(st->mod_raw);
        st->mod_raw  = (void *)0;
        st->mod_mem  = (uint8_t *)0;
        st->mod_size = 0U;
    }
}

static int32_t send_mod_data(int32_t sock, uint32_t seq, const uint8_t *data, uint32_t len) {
    xg10_hdr_t hdr;
    hdr.magic       = XG10_MAGIC;
    hdr.version     = XG10_VERSION;
    hdr.msg_type    = MSG_MOD_DATA;
    hdr.flags       = 0U;
    hdr.seq         = seq;
    hdr.payload_len = len;
    hdr.crc32       = 0U;
    if (send_all(sock, (const uint8_t *)&hdr, (uint32_t)sizeof(hdr)) <= 0) {
        return -1;
    }
    if (len > 0U && send_all(sock, data, len) <= 0) {
        return -1;
    }
    return 1;
}

__attribute__((noinline))
static int32_t drain_and_ack(int32_t sock, void *fdset, vid_state_t *st,
                             uint32_t seq, uint8_t req_type, uint32_t skip_len, uint8_t err) {
    if (skip_len > 0U && recv_exact(sock, fdset, st, (uint8_t *)0, skip_len, 0U) <= 0) {
        return -1;
    }
    return send_ack(sock, seq, req_type, err);
}

static uint8_t rc_to_err(int32_t rc) {
    return (rc == 0) ? ERR_OK : ((rc > 0 && rc <= 255) ? (uint8_t)rc : ERR_DECODE_FAIL);
}

__attribute__((noinline))
static int32_t handle_mod_alloc(int32_t sock, void *fdset, uint32_t seq,
                                uint32_t payload_len, vid_state_t *st) {
    xg10_mod_alloc_req_t req;
    if (payload_len != (uint32_t)sizeof(req)) {
        return drain_and_ack(sock, fdset, st, seq, MSG_MOD_ALLOC, payload_len, ERR_BAD_FRAME);
    }
    if (recv_exact(sock, fdset, st, (uint8_t *)&req, (uint32_t)sizeof(req), 0U) <= 0) {
        return -1;
    }
    if (REG_ANIM_DONE == 0U || st->session_active != 0U || st->mod_raw != (void *)0) {
        return send_ack(sock, seq, MSG_MOD_ALLOC, ERR_BUSY);
    }
    if (req.mod_size < 64U || req.mod_size > MOD_MAX_CODE_SIZE || req.rx_size > MOD_MAX_RX_SIZE) {
        return send_ack(sock, seq, MSG_MOD_ALLOC, ERR_BAD_FRAME);
    }
    if (FN_XPORT_GET_FREE_HEAP() < req.mod_size + req.rx_size + (MOD_ALIGN * 2U) + MOD_MIN_HEAP_HEADROOM) {
        return send_ack(sock, seq, MSG_MOD_ALLOC, ERR_OOM);
    }
    void *raw = FN_PVPORT_MALLOC(req.mod_size + MOD_ALIGN);
    if (raw == (void *)0) {
        return send_ack(sock, seq, MSG_MOD_ALLOC, ERR_OOM);
    }
    void *rx_raw = (void *)0;
    uint8_t *rx_aligned = (uint8_t *)0;
    if (req.rx_size > 0U) {
        rx_raw = FN_PVPORT_MALLOC(req.rx_size + MOD_ALIGN);
        if (rx_raw == (void *)0) {
            FN_VPORT_FREE(raw);
            return send_ack(sock, seq, MSG_MOD_ALLOC, ERR_OOM);
        }
        rx_aligned = (uint8_t *)(((uint32_t)rx_raw + (MOD_ALIGN - 1U)) & ~(MOD_ALIGN - 1U));
    }
    uint8_t *aligned = (uint8_t *)(((uint32_t)raw + (MOD_ALIGN - 1U)) & ~(MOD_ALIGN - 1U));
    zero_bytes(aligned, req.mod_size);
    st->mod_raw     = raw;
    st->mod_mem     = aligned;
    st->mod_size    = req.mod_size;
    st->mod_rx_raw  = rx_raw;
    st->mod_rx      = rx_aligned;
    st->mod_rx_size = req.rx_size;
    st->mod_entry   = (fn_mod_entry_t)0;
    st->mod_active  = 0U;

    struct __attribute__((packed)) {
        xg10_hdr_t      hdr;
        xg10_mod_info_t body;
    } pkt;
    pkt.hdr.magic       = XG10_MAGIC;
    pkt.hdr.version     = XG10_VERSION;
    pkt.hdr.msg_type    = MSG_MOD_INFO;
    pkt.hdr.flags       = 0U;
    pkt.hdr.seq         = seq;
    pkt.hdr.payload_len = (uint32_t)sizeof(xg10_mod_info_t);
    pkt.hdr.crc32       = 0U;
    pkt.body.abi_ver    = F510S_MOD_ABI_VERSION;
    pkt.body.load_addr  = (uint32_t)aligned;
    pkt.body.mod_size   = req.mod_size;
    pkt.body.rx_addr    = (uint32_t)rx_aligned;
    pkt.body.rx_size    = req.rx_size;
    pkt.body.api_addr   = (uint32_t)st->mod_api;
    pkt.body.free_heap  = FN_XPORT_GET_FREE_HEAP();
    if (send_all(sock, (const uint8_t *)&pkt, (uint32_t)sizeof(pkt)) <= 0) {
        return -1;
    }
    return send_ack(sock, seq, MSG_MOD_ALLOC, ERR_OK);
}

__attribute__((noinline))
static int32_t handle_mod_write(int32_t sock, void *fdset, uint32_t seq,
                                uint32_t payload_len, vid_state_t *st) {
    if (payload_len < 4U) {
        return drain_and_ack(sock, fdset, st, seq, MSG_MOD_WRITE, payload_len, ERR_BAD_FRAME);
    }
    uint32_t offset = 0U;
    if (recv_exact(sock, fdset, st, (uint8_t *)&offset, 4U, 0U) <= 0) {
        return -1;
    }
    uint32_t n = payload_len - 4U;
    if (st->mod_mem == (uint8_t *)0 || st->mod_active != 0U ||
        offset > st->mod_size || n > (st->mod_size - offset)) {
        uint8_t err = (st->mod_mem == (uint8_t *)0) ? ERR_NO_SESSION :
                      (st->mod_active != 0U ? ERR_BUSY : ERR_BAD_FRAME);
        return drain_and_ack(sock, fdset, st, seq, MSG_MOD_WRITE, n, err);
    }
    if (n > 0U && recv_exact(sock, fdset, st, st->mod_mem + offset, n, 0U) <= 0) {
        return -1;
    }
    return send_ack(sock, seq, MSG_MOD_WRITE, ERR_OK);
}

__attribute__((noinline))
static int32_t handle_mod_activate(int32_t sock, void *fdset, uint32_t seq,
                                   uint32_t payload_len, vid_state_t *st) {
    xg10_mod_activate_req_t req;
    if (payload_len != (uint32_t)sizeof(req)) {
        return drain_and_ack(sock, fdset, st, seq, MSG_MOD_ACTIVATE, payload_len, ERR_BAD_FRAME);
    }
    if (recv_exact(sock, fdset, st, (uint8_t *)&req, (uint32_t)sizeof(req), 0U) <= 0) {
        return -1;
    }
    if (st->mod_mem == (uint8_t *)0) {
        return send_ack(sock, seq, MSG_MOD_ACTIVATE, ERR_NO_SESSION);
    }
    if (st->mod_active != 0U || st->session_active != 0U || REG_ANIM_DONE == 0U) {
        return send_ack(sock, seq, MSG_MOD_ACTIVATE, ERR_BUSY);
    }
    if (req.code_size < 4U || req.code_size > st->mod_size ||
        (req.entry_off & 3U) != 0U || req.entry_off >= req.code_size ||
        crc32_ieee(st->mod_mem, req.code_size) != req.expected_crc32) {
        return send_ack(sock, seq, MSG_MOD_ACTIVATE, ERR_BAD_FRAME);
    }

    /* Architectural ARMv7-A self-modifying code sequence via verified V1.05 ROM routines */
    uint32_t base = (uint32_t)st->mod_mem;
    FN_DCACHE_CLEAN(base, base + st->mod_size);
    FN_ICACHE_INV_ALL();
    FN_BPIALL();

    fn_mod_entry_t entry = (fn_mod_entry_t)(base + req.entry_off);
    const uint8_t *out_ptr = (const uint8_t *)0;
    uint32_t out_len = 0U;
    int32_t rc = entry(st->mod_api, MOD_OP_INIT, req.init_arg, (uint8_t *)0, 0U, &out_ptr, &out_len);
    if (rc == 0) {
        st->mod_entry  = entry;
        st->mod_active = 1U;
    }
    if (out_len > 0U && out_ptr != (const uint8_t *)0 && out_len <= MOD_MAX_OUT_DATA) {
        if (send_mod_data(sock, seq, out_ptr, out_len) <= 0) {
            return -1;
        }
    }
    return send_ack(sock, seq, MSG_MOD_ACTIVATE, rc_to_err(rc));
}

__attribute__((noinline))
static int32_t handle_mod_call(int32_t sock, void *fdset, uint32_t seq, uint16_t flags,
                               uint32_t payload_len, vid_state_t *st) {
    if (payload_len < (uint32_t)sizeof(xg10_mod_call_hdr_t)) {
        return drain_and_ack(sock, fdset, st, seq, MSG_MOD_CALL, payload_len, ERR_BAD_FRAME);
    }
    xg10_mod_call_hdr_t ch;
    if (recv_exact(sock, fdset, st, (uint8_t *)&ch, (uint32_t)sizeof(ch), 0U) <= 0) {
        return -1;
    }
    uint32_t n = payload_len - (uint32_t)sizeof(ch);
    if (st->mod_active == 0U || st->mod_entry == (fn_mod_entry_t)0 || n > st->mod_rx_size) {
        return drain_and_ack(sock, fdset, st, seq, MSG_MOD_CALL, n,
                             (st->mod_active == 0U) ? ERR_NO_SESSION : ERR_BAD_FRAME);
    }
    if (n > 0U && recv_exact(sock, fdset, st, st->mod_rx, n, 0U) <= 0) {
        return -1;
    }
    const uint8_t *out_ptr = (const uint8_t *)0;
    uint32_t out_len = 0U;
    int32_t rc = st->mod_entry(st->mod_api, ch.op, ch.arg,
                               (n > 0U) ? st->mod_rx : (uint8_t *)0, n,
                               &out_ptr, &out_len);
    if (out_len > 0U && out_ptr != (const uint8_t *)0 && out_len <= MOD_MAX_OUT_DATA) {
        if (send_mod_data(sock, seq, out_ptr, out_len) <= 0) {
            return -1;
        }
    }
    if ((flags & FLAG_NO_ACK) != 0U && rc == 0 && out_len == 0U) {
        return 1;
    }
    return send_ack(sock, seq, MSG_MOD_CALL, rc_to_err(rc));
}

static void vid10010_task(void *param) {
    (void)param;
    /* All mutable state lives on the FreeRTOS task stack (0x22xxxxxx RW heap) */
    vid_state_t st;
    mod_api_t api;
    zero_bytes((uint8_t *)&st, (uint32_t)sizeof(st));
    init_mod_api(&api, &st);

    for (;;) {
        void *fdset = FN_FR_CREATE_SET();
        int32_t sock = FN_FR_SOCKET(FR_AF_INET, FR_SOCK_STREAM, FR_IPPROTO_TCP);
        if (sock == 0 || sock == -1 || fdset == (void *)0) {
            if (sock != 0 && sock != -1) {
                FN_FR_CLOSE(sock);
            }
            if (fdset != (void *)0) {
                FN_FR_DELETE_SET(fdset);
            }
            FN_VTASK_DELAY(2000U);
            continue;
        }

        /* Enlarge TCP 10010 RX stream buffer & RFC 1323 scaled window BEFORE connect.
         * Keep OEM TX buffer/window unchanged; fall back to FN_NCM_CFG_SOCK on failure.
         */
        fr_win_props_t win_props;
        win_props.lTxBufSize = VID10010_TCP_TX_BUF;
        win_props.lTxWinSize = VID10010_TCP_TX_WIN;
        win_props.lRxBufSize = VID10010_TCP_RX_BUF;
        win_props.lRxWinSize = VID10010_TCP_RX_WIN;
        if (FN_FR_SETSOCKOPT(sock, 0, FR_SO_WIN_PROPERTIES, &win_props, (uint32_t)sizeof(win_props)) != 0) {
            FN_NCM_CFG_SOCK(sock);
        }

        if (FN_NCM_CONNECT_HOST(sock, XG10_PORT) != 0) {
            FN_FR_CLOSE(sock);
            FN_FR_DELETE_SET(fdset);
            delay_checking_splash(&st, 2000U);
            continue;
        }

        uint32_t rcv_to = 100U;
        uint32_t snd_to = 100U;
        FN_FR_SETSOCKOPT(sock, 0, FR_SO_RCVTIMEO, &rcv_to, 4U);
        if (FN_FR_SETSOCKOPT(sock, 0, FR_SO_SNDTIMEO, &snd_to, 4U) != 0) {
            FN_FR_CLOSE(sock);
            FN_FR_DELETE_SET(fdset);
            delay_checking_splash(&st, 2000U);
            continue;
        }
        FN_FR_FD_SET(sock, fdset, FR_EV_READ | FR_EV_EXCEPT);

        st.reconnects++;
        st.last_telem_tick = FN_XTASK_GET_TICKS();
        st.last_activity_tick = st.last_telem_tick;
        st.last_rep_allow = G_CUTOUT->allow_disp;
        st.last_rep_page = G_CUTOUT->cur_page;

        if (send_telemetry(sock, &st) > 0) {
            for (;;) {
                xg10_hdr_t hdr;
                if (recv_exact(sock, fdset, &st, (uint8_t *)&hdr, (uint32_t)sizeof(hdr), 0U) <= 0) {
                    break;
                }
                if (hdr.magic != XG10_MAGIC || hdr.version != XG10_VERSION ||
                    hdr.payload_len > MAX_JPEG_SIZE) {
                    /* Framing desync or oversized packet: drop & reconnect cleanly */
                    break;
                }

                if (hdr.msg_type == MSG_VIDEO_MJPEG) {
                    if (st.session_active && st.jpg_buf != (uint8_t *)0 && hdr.payload_len > 0U) {
                        if (recv_exact(sock, fdset, &st, st.jpg_buf, hdr.payload_len, 1U) <= 0) {
                            break;
                        }
                        uint8_t err = decode_and_display_mjpeg(&st, hdr.payload_len);
                        if ((hdr.flags & FLAG_WANT_ACK) != 0U || err != ERR_OK) {
                            if (send_ack(sock, hdr.seq, hdr.msg_type, err) <= 0) {
                                break;
                            }
                        }
                    } else {
                        if (hdr.payload_len > 0U &&
                            recv_exact(sock, fdset, &st, (uint8_t *)0, hdr.payload_len, 0U) <= 0) {
                            break;
                        }
                        if ((hdr.flags & FLAG_WANT_ACK) != 0U) {
                            if (send_ack(sock, hdr.seq, hdr.msg_type, ERR_NO_SESSION) <= 0) {
                                break;
                            }
                        }
                    }
                } else if (hdr.msg_type == MSG_CAPTURE_REQ) {
                    if (hdr.payload_len > 0U &&
                        recv_exact(sock, fdset, &st, (uint8_t *)0, hdr.payload_len, 0U) <= 0) {
                        break;
                    }
                    if (handle_capture_req(sock, hdr.seq, hdr.payload_len, &st) <= 0) {
                        break;
                    }
                } else if (hdr.msg_type == MSG_H264_PROBE_REQ) {
                    if (hdr.payload_len > 0U &&
                        recv_exact(sock, fdset, &st, (uint8_t *)0, hdr.payload_len, 0U) <= 0) {
                        break;
                    }
                    if (handle_h264_probe_req(sock, hdr.seq, hdr.payload_len, &st) <= 0) {
                        break;
                    }
                } else if (hdr.msg_type == MSG_MOD_ALLOC) {
                    if (handle_mod_alloc(sock, fdset, hdr.seq, hdr.payload_len, &st) <= 0) {
                        break;
                    }
                } else if (hdr.msg_type == MSG_MOD_WRITE) {
                    if (handle_mod_write(sock, fdset, hdr.seq, hdr.payload_len, &st) <= 0) {
                        break;
                    }
                } else if (hdr.msg_type == MSG_MOD_ACTIVATE) {
                    if (handle_mod_activate(sock, fdset, hdr.seq, hdr.payload_len, &st) <= 0) {
                        break;
                    }
                } else if (hdr.msg_type == MSG_MOD_UNLOAD) {
                    if (hdr.payload_len > 0U &&
                        recv_exact(sock, fdset, &st, (uint8_t *)0, hdr.payload_len, 0U) <= 0) {
                        break;
                    }
                    unload_ram_module(&st);
                    if (send_ack(sock, hdr.seq, MSG_MOD_UNLOAD, ERR_OK) <= 0) {
                        break;
                    }
                } else if (hdr.msg_type == MSG_MOD_CALL) {
                    if (handle_mod_call(sock, fdset, hdr.seq, hdr.flags, hdr.payload_len, &st) <= 0) {
                        break;
                    }
                } else {
                    xg10_start_cfg_t cfg;
                    xg10_set_gate_t sg;
                    uint8_t has_cfg = 0U;
                    uint8_t has_sg = 0U;
                    if (hdr.msg_type == MSG_START_SESSION && hdr.payload_len == (uint32_t)sizeof(cfg)) {
                        if (recv_exact(sock, fdset, &st, (uint8_t *)&cfg, (uint32_t)sizeof(cfg), 0U) <= 0) {
                            break;
                        }
                        has_cfg = 1U;
                    } else if (hdr.msg_type == MSG_SET_GATE && hdr.payload_len == (uint32_t)sizeof(sg)) {
                        if (recv_exact(sock, fdset, &st, (uint8_t *)&sg, (uint32_t)sizeof(sg), 0U) <= 0) {
                            break;
                        }
                        has_sg = 1U;
                    } else if (hdr.payload_len > 0U) {
                        if (recv_exact(sock, fdset, &st, (uint8_t *)0, hdr.payload_len, 0U) <= 0) {
                            break;
                        }
                    }

                    uint8_t err = ERR_UNSUPPORTED;
                    if (hdr.msg_type == MSG_START_SESSION) {
                        err = start_video_session(&st, has_cfg ? &cfg : (const xg10_start_cfg_t *)0);
                    } else if (hdr.msg_type == MSG_STOP_SESSION) {
                        stop_video_session(&st);
                        err = ERR_OK;
                    } else if (hdr.msg_type == MSG_PING) {
                        if (st.session_active) {
                            st.last_activity_tick = FN_XTASK_GET_TICKS();
                        }
                        err = ERR_OK;
                    } else if (hdr.msg_type == MSG_SET_GATE) {
                        if (!has_sg || sg.magic != SET_GATE_MAGIC || sg.enable > 1U || sg.play_splash > 1U) {
                            err = ERR_BAD_FRAME;
                        } else if (sg.enable == 0U) {
                            G_CUTOUT->allow_disp = 0U;
                            G_CUTOUT->splash_req = 0U;
                            if (st.mod_active != 0U && st.display_on != 0U && st.mod_entry != (fn_mod_entry_t)0) {
                                st.mod_entry(st.mod_api, MOD_OP_STOP_VIDEO, 0U, (uint8_t *)0, 0U,
                                             (const uint8_t **)0, (uint32_t *)0);
                            }
                            stop_video_session(&st);
                            err = ERR_OK;
                        } else if (REG_ANIM_DONE == 0U) {
                            err = ERR_BUSY;
                        } else {
                            G_CUTOUT->allow_disp = 1U;
                            if (sg.play_splash != 0U && !st.session_active && !st.display_on) {
                                G_CUTOUT->splash_req = 1U;
                                play_splash_if_requested(&st);
                            } else {
                                G_CUTOUT->splash_req = 0U;
                            }
                            err = ERR_OK;
                        }
                    }

                    if (send_ack(sock, hdr.seq, hdr.msg_type, err) <= 0) {
                        break;
                    }
                }

                if (service_timers(sock, &st) <= 0) {
                    break;
                }
            }
        }

        /* Disconnect safety: ALWAYS unload RAM module, restore original cluster layer 1 & free resources */
        unload_ram_module(&st);
        stop_video_session(&st);
        FN_FR_FD_CLR(sock, fdset, FR_EV_ALL);
        FN_FR_CLOSE(sock);
        FN_FR_DELETE_SET(fdset);
        FN_VTASK_DELAY(2000U);
    }
}

static void veh10011_task(void *param) {
    (void)param;
    uint32_t tx_seq = 0U;
    uint32_t seq_changes = 0U;

    /* Stagger slightly behind vid10010 startup */
    FN_VTASK_DELAY(2500U);

    for (;;) {
        int32_t sock = FN_FR_SOCKET(FR_AF_INET, FR_SOCK_STREAM, FR_IPPROTO_TCP);
        if (sock < 0) {
            FN_VTASK_DELAY(2000U);
            continue;
        }

        FN_NCM_CFG_SOCK(sock);

        uint32_t rcv_to = 500U;
        FN_FR_SETSOCKOPT(sock, 0, FR_SO_RCVTIMEO, &rcv_to, (uint32_t)sizeof(rcv_to));

        if (FN_NCM_CONNECT_HOST(sock, XG11_VEH_PORT) != 0) {
            FN_FR_CLOSE(sock);
            FN_VTASK_DELAY(2000U);
            continue;
        }

        void *fdset = FN_FR_CREATE_SET();
        if (fdset == (void *)0) {
            FN_FR_CLOSE(sock);
            FN_VTASK_DELAY(2000U);
            continue;
        }
        FN_FR_FD_SET(sock, fdset, FR_EV_ALL);

        struct __attribute__((packed)) {
            xg10_hdr_t     hdr;
            xg10_vehicle_t body;
        } pkt;
        uint8_t prev10[VEH_PKT10_LEN];
        uint8_t prev11[VEH_PKT11_LEN];
        uint8_t rx_tmp[32];
        zero_bytes(prev10, VEH_PKT10_LEN);
        zero_bytes(prev11, VEH_PKT11_LEN);

        uint8_t prev_allow = 0xFFU;
        uint8_t prev_page = 0xFFU;
        uint8_t prev_mode = 0xFFU;
        uint32_t last_send_tick = 0U;
        uint8_t first = 1U;

        for (;;) {
            uint8_t force_send = first;
            if (!first) {
                int32_t ev = FN_FR_SELECT(fdset, VEH_POLL_TICKS);
                if (ev < 0) {
                    break;
                }
                if (ev > 0) {
                    uint32_t bits = FN_FR_FD_ISSET(sock, fdset);
                    if ((bits & FR_EV_EXCEPT) != 0U) {
                        break;
                    }
                    if ((bits & FR_EV_READ) != 0U) {
                        int32_t r = FN_FR_RECV(sock, rx_tmp, (uint32_t)sizeof(rx_tmp), 0);
                        if (r <= 0) {
                            break;
                        }
                        force_send = 1U;
                    }
                }
            }

            uint32_t now = FN_XTASK_GET_TICKS();
            uint32_t d10 = copy_and_diff(pkt.body.pkt10, (const volatile uint8_t *)VEH_PKT10_ADDR, prev10, VEH_PKT10_LEN);
            uint32_t d11 = copy_and_diff(pkt.body.pkt11, (const volatile uint8_t *)VEH_PKT11_ADDR, prev11, VEH_PKT11_LEN);
            uint8_t cur_allow = (uint8_t)(G_CUTOUT->allow_disp & 1U);
            uint8_t cur_page  = (uint8_t)(G_CUTOUT->cur_page & 0x0FU);
            uint8_t cur_mode  = (uint8_t)(G_CUTOUT->video_state & 0x0FU);
            uint8_t gate_chg  = (cur_allow != prev_allow || cur_page != prev_page || cur_mode != prev_mode) ? 1U : 0U;

            uint8_t fl = 0U;
            if (first) {
                fl = 0x07U;
            } else {
                if (d10) fl |= 0x01U;
                if (d11) fl |= 0x02U;
                if (force_send || (uint32_t)(now - last_send_tick) >= VEH_HEARTBEAT_TICKS) fl |= 0x04U;
                if (gate_chg) fl |= 0x08U;
            }

            if (fl != 0U) {
                if (!first && (d10 || d11 || gate_chg)) {
                    seq_changes++;
                }
                pkt.hdr.magic       = XG10_MAGIC;
                pkt.hdr.version     = XG10_VERSION;
                pkt.hdr.msg_type    = MSG_VEHICLE_STATE;
                pkt.hdr.flags       = 0U;
                pkt.hdr.seq         = ++tx_seq;
                pkt.hdr.payload_len = (uint32_t)sizeof(xg10_vehicle_t);
                pkt.hdr.crc32       = 0U;

                pkt.body.uptime_ticks = now;
                pkt.body.seq_changes  = seq_changes;
                pkt.body.allow_disp   = cur_allow;
                pkt.body.cur_page     = cur_page;
                pkt.body.disp_mode    = cur_mode;
                pkt.body.flags        = fl;
                pkt.body.pkt10_len    = VEH_PKT10_LEN;
                pkt.body.pkt11_len    = VEH_PKT11_LEN;

                if (send_all(sock, (const uint8_t *)&pkt, (uint32_t)sizeof(pkt)) <= 0) {
                    break;
                }
                for (uint32_t i = 0; i < VEH_PKT10_LEN; i++) prev10[i] = pkt.body.pkt10[i];
                for (uint32_t i = 0; i < VEH_PKT11_LEN; i++) prev11[i] = pkt.body.pkt11[i];
                prev_allow = cur_allow;
                prev_page  = cur_page;
                prev_mode  = cur_mode;
                last_send_tick = now;
                first = 0U;
            }
        }

        FN_FR_FD_CLR(sock, fdset, FR_EV_ALL);
        FN_FR_CLOSE(sock);
        FN_FR_DELETE_SET(fdset);
        FN_VTASK_DELAY(1000U);
    }
}

__attribute__((used))
void hook_fb_push_ready(void *fb_node) {
    if (fb_node != (void *)0) {
        uint32_t *fb = *(uint32_t **)((uint8_t *)fb_node + 8U);
        if (G_CUTOUT->mode != 0U) {
            apply_cutout_to_fb(fb);
        } else if (G_CUTOUT->restore_cnt != 0U) {
            if (fb != (uint32_t *)0) {
                uint32_t total = FB_STRIDE_PIX * FB_HEIGHT_PIX;
                for (uint32_t i = 0; i < total; i++) {
                    fb[i] |= 0xFF000000U;
                }
                FN_DCACHE_CLEAN((uint32_t)fb, (uint32_t)fb + FB_BYTES);
            }
            G_CUTOUT->restore_cnt--;
        }
        uint32_t fb_addr = (uint32_t)fb;
        if (fb_addr != 0U && is_valid_fb_pool(FN_FB_GET_BASE(), fb_addr)) {
            G_CUTOUT->last_fb = fb_addr;
            __asm__ volatile("" ::: "memory");
            G_CUTOUT->fb_push_seq++;
        }
    }
    FN_FB_PUSH_READY(fb_node);
}

static uint32_t popcount16(uint32_t m) {
    uint32_t c = 0U;
    m &= 0xFFFFU;
    while (m != 0U) {
        c += (m & 1U);
        m >>= 1U;
    }
    return c;
}

__attribute__((used))
void hook_subpage_update(void *prev_state, void *cur_state, void *widget) {
    if (cur_state != (void *)0) {
        uint32_t w40 = *(volatile uint32_t *)((uint8_t *)cur_state + 0x40U);
        uint32_t page = (w40 >> 1U) & 0x0FU;
        if (G_CUTOUT->page_inited == 0U) {
            G_CUTOUT->cur_page = page;
            G_CUTOUT->page_inited = 1U;
        } else if (page != G_CUTOUT->cur_page) {
            uint32_t now = FN_XTASK_GET_TICKS();
            G_CUTOUT->cur_page = page;

            /* 1.0 s cooldown after a toggle: ignore extra presses so 6th click won't bleed into next burst */
            if (G_CUTOUT->toggle_cnt > 0U &&
                (uint32_t)(now - G_CUTOUT->toggle_tick) < PAGE_BURST_COOLDOWN) {
                G_CUTOUT->hist_len = 0U;
            } else {
                uint32_t len = G_CUTOUT->hist_len;
                if (len < PAGE_BURST_STEPS) {
                    G_CUTOUT->hist_t[len] = now;
                    G_CUTOUT->hist_p[len] = (uint8_t)page;
                    len++;
                    G_CUTOUT->hist_len = len;
                } else {
                    for (uint32_t k = 0; k < PAGE_BURST_STEPS - 1U; k++) {
                        G_CUTOUT->hist_t[k] = G_CUTOUT->hist_t[k + 1U];
                        G_CUTOUT->hist_p[k] = G_CUTOUT->hist_p[k + 1U];
                    }
                    G_CUTOUT->hist_t[PAGE_BURST_STEPS - 1U] = now;
                    G_CUTOUT->hist_p[PAGE_BURST_STEPS - 1U] = (uint8_t)page;
                }

                if (len == PAGE_BURST_STEPS &&
                    (uint32_t)(G_CUTOUT->hist_t[PAGE_BURST_STEPS - 1U] - G_CUTOUT->hist_t[0]) <= PAGE_BURST_TOTAL_TICKS) {
                    uint32_t mask = 0U;
                    for (uint32_t k = 0; k < PAGE_BURST_STEPS; k++) {
                        mask |= (1U << (G_CUTOUT->hist_p[k] & 0x0FU));
                    }
                    if (popcount16(mask) >= PAGE_BURST_MIN_UNIQUE) {
                        uint32_t new_allow = G_CUTOUT->allow_disp ^ 1U;
                        G_CUTOUT->allow_disp = new_allow;
                        G_CUTOUT->splash_req = new_allow; /* Trigger 2s full-screen watermark on 0->1 only */
                        G_CUTOUT->toggle_cnt++;
                        G_CUTOUT->toggle_tick = now;
                        G_CUTOUT->hist_len = 0U;
                    }
                }
            }
        }
    }
    FN_ORIG_SUBPAGE(prev_state, cur_state, widget);
}

__attribute__((section(".entry"), used))
int32_t hook_ncmlog_init(void) {
    /* 0. Zero shared control block before AWTK/task uses it (boot default allow_disp = 0) */
    zero_bytes((uint8_t *)G_CUTOUT, (uint32_t)sizeof(cutout_ctrl_t));
    G_CUTOUT->thresh = 24U;

    /* 1. Call original ncmlog_init() untouched */
    int32_t ret = FN_NCMLOG_INIT();

    /* 2. Spawn vid10010 task (16 KB stack = 4096 words, priority 3) */
    static const char task_name[] = "vid10010";
    FN_XTASK_CREATE(vid10010_task, task_name, 4096U, (void *)0, 3U, (void **)0);

    /* 3. Spawn isolated read-only veh10011 telemetry task (4 KB stack = 1024 words, priority 2) */
    static const char veh_task_name[] = "veh10011";
    FN_XTASK_CREATE(veh10011_task, veh_task_name, 1024U, (void *)0, 2U, (void **)0);

    return ret;
}
