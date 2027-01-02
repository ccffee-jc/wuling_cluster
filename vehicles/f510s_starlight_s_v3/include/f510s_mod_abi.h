#ifndef F510S_MOD_ABI_H
#define F510S_MOD_ABI_H

#include <stdint.h>

#define F510S_MOD_ABI_VERSION   1U

/* Standard module opcodes invoked via mod_entry(api, op, arg, in_buf, in_len, out_ptr, out_len) */
#define MOD_OP_INIT             0x0001U
#define MOD_OP_UNINIT           0x0002U
#define MOD_OP_STOP_VIDEO       0x0003U /* Forced stop from watchdog / allow_disp==0 */
#define MOD_OP_PING             0x0010U /* Smoke test / status query */

/* Reserved H.264 decoder module opcodes */
#define MOD_OP_H264_START       0x0100U
#define MOD_OP_H264_FRAME       0x0101U
#define MOD_OP_H264_STOP        0x0102U
#define MOD_OP_H264_STATS       0x0103U

typedef struct __attribute__((packed)) {
    uint16_t x;
    uint16_t y;
    uint8_t  keep_layer1;
    uint8_t  l1_alpha;
    uint8_t  l0_alpha;
    uint8_t  flags;
    uint32_t blend_reg;
} xg10_start_cfg_t; /* 12 B */

typedef struct {
    uint32_t abi_ver;      /* F510S_MOD_ABI_VERSION (1) */
    uint32_t struct_size;  /* sizeof(mod_api_t) */
    void    *ctx;          /* Opaque vid_state_t* passed to loader callbacks */

    /* FreeRTOS & Cache maintenance (verified F510S V1.05 ROM addresses) */
    void    *(*malloc_fn)(uint32_t size);
    void     (*free_fn)(void *ptr);
    uint32_t (*free_heap_fn)(void);
    uint32_t (*get_ticks_fn)(void);
    void     (*delay_fn)(uint32_t ticks);
    void     (*dcache_clean_fn)(uint32_t start, uint32_t end);
    void     (*dcache_clean_inv_fn)(uint32_t start, uint32_t end);
    void     (*icache_inv_all_fn)(void);
    void     (*bpiall_fn)(void);

    /* Safe LCD presentation helpers shared with vid10010 (enforce allow_disp + AWTK restore + watchdog) */
    uint8_t  (*present_nv12_fn)(void *ctx, uint32_t y_addr, uint32_t uv_addr,
                                uint32_t w, uint32_t h, const xg10_start_cfg_t *cfg);
    void     (*hide_video_fn)(void *ctx);
    int32_t  (*wait_vsync_fn)(void);
    int32_t  (*is_flip_done_fn)(uint8_t layer);
    uint32_t (*get_allow_disp_fn)(void);
    void     (*kick_watchdog_fn)(void *ctx);
} mod_api_t;

typedef int32_t (*fn_mod_entry_t)(const mod_api_t *api, uint32_t op, uint32_t arg,
                                  uint8_t *in_buf, uint32_t in_len,
                                  const uint8_t **out_ptr, uint32_t *out_len);

#endif /* F510S_MOD_ABI_H */
