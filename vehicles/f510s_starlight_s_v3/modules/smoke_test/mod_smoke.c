/*
 * Minimal ARM32 RAM overlay smoke-test module (.wmod) for F510S V1.19-overlay.
 * Exercises:
 *   - Relocated .data / .rodata / .bss / function pointer table (R_ARM_ABS32)
 *   - api->malloc_fn / free_fn / free_heap_fn (verifies 0-byte heap leak)
 *   - MOD_OP_INIT / MOD_OP_PING / MOD_OP_STOP_VIDEO / MOD_OP_UNINIT
 *   - Optional synthetic NV12 presentation op (0x0011) to test watchdog & allow_disp enforcement
 */
#include <stdint.h>
#include "../../include/f510s_mod_abi.h"

#define SMOKE_MAGIC         0x534D4F4BU /* "SMOK" */
#define SMOKE_OP_FAKE_NV12  0x0011U

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t abi_ver;
    uint32_t init_arg;
    uint32_t ping_cnt;
    uint32_t stop_cnt;
    uint32_t checksum;
    uint32_t free_heap;
    uint32_t allow_disp;
} smoke_reply_t; /* 32 B */

/* Initialized .data + .rodata + .bss to thoroughly test R_ARM_ABS32 relocation */
static const uint32_t g_salt = 0xA55A1234U;
static uint32_t g_init_arg = 0xDEADBEEFU;
static uint32_t g_ping_cnt = 0U;
static uint32_t g_stop_cnt = 0U;
static void *g_scratch = (void *)0;
static smoke_reply_t g_reply;

static uint32_t fold_bytes(const uint8_t *buf, uint32_t len) {
    uint32_t h = g_salt ^ g_init_arg;
    for (uint32_t i = 0U; i < len; i++) {
        h = (h * 33U) ^ (uint32_t)buf[i];
    }
    return h;
}

/* Function pointer in .data to test relocated code pointer */
static uint32_t (*g_hash_fn)(const uint8_t *, uint32_t) = fold_bytes;

static void fill_reply(const mod_api_t *api, uint32_t checksum) {
    g_reply.magic      = SMOKE_MAGIC;
    g_reply.abi_ver    = api->abi_ver;
    g_reply.init_arg   = g_init_arg;
    g_reply.ping_cnt   = g_ping_cnt;
    g_reply.stop_cnt   = g_stop_cnt;
    g_reply.checksum   = checksum;
    g_reply.free_heap  = api->free_heap_fn();
    g_reply.allow_disp = api->get_allow_disp_fn();
}

__attribute__((section(".mod_entry"), used))
int32_t mod_entry(const mod_api_t *api, uint32_t op, uint32_t arg,
                  uint8_t *in_buf, uint32_t in_len,
                  const uint8_t **out_ptr, uint32_t *out_len) {
    if (api == (const mod_api_t *)0 || api->abi_ver != F510S_MOD_ABI_VERSION) {
        return -1;
    }

    if (op == MOD_OP_INIT) {
        g_init_arg = arg;
        g_ping_cnt = 0U;
        g_stop_cnt = 0U;
        g_scratch  = api->malloc_fn(256U);
        if (g_scratch == (void *)0) {
            return 5; /* ERR_OOM */
        }
        fill_reply(api, g_salt ^ arg);
        if (out_ptr != (const uint8_t **)0 && out_len != (uint32_t *)0) {
            *out_ptr = (const uint8_t *)&g_reply;
            *out_len = (uint32_t)sizeof(g_reply);
        }
        return 0;
    }

    if (op == MOD_OP_PING) {
        g_ping_cnt++;
        uint32_t csum = g_hash_fn(in_buf, in_len) ^ arg;
        fill_reply(api, csum);
        if (out_ptr != (const uint8_t **)0 && out_len != (uint32_t *)0) {
            *out_ptr = (const uint8_t *)&g_reply;
            *out_len = (uint32_t)sizeof(g_reply);
        }
        return 0;
    }

    if (op == SMOKE_OP_FAKE_NV12) {
        /* Test present_nv12_fn safety gate (allow_disp, bounds, watchdog, atomic flip) */
        uint32_t y_addr = (in_len >= 8U) ? *(const uint32_t *)(in_buf + 0U) : 0x22600000U;
        uint32_t u_addr = (in_len >= 8U) ? *(const uint32_t *)(in_buf + 4U) : 0x22696000U;
        uint8_t rc = api->present_nv12_fn(api->ctx, y_addr, u_addr, 1280U, 480U,
                                          (const xg10_start_cfg_t *)0);
        return (int32_t)rc;
    }

    if (op == MOD_OP_STOP_VIDEO) {
        g_stop_cnt++;
        api->hide_video_fn(api->ctx);
        return 0;
    }

    if (op == MOD_OP_UNINIT) {
        api->hide_video_fn(api->ctx);
        if (g_scratch != (void *)0) {
            api->free_fn(g_scratch);
            g_scratch = (void *)0;
        }
        return 0;
    }

    return 2; /* ERR_UNSUPPORTED */
}
