/*
 * Minimal Controlled-Stream Hantro G1 H.264 Hardware Decoder Module (.wmod)
 * Target: F510S (AMT630HV100, Hantro G1 0x67312398, 240 MHz, High Profile, 1920px max, fieldDpb=0, stride=0)
 *
 * Supported stream profile (optimized for low-latency car cluster streaming):
 *   - Annex-B byte stream (0x000001 / 0x00000001 start codes)
 *   - Progressive frames only (frame_mbs_only_flag == 1)
 *   - Baseline / Constrained Baseline (CAVLC, entropy_coding_mode_flag == 0), no B-frames (I + P slices)
 *   - Single short-term reference frame (max_num_ref_frames >= 1; uses 2-slot ping-pong NV12 DPB)
 *   - Dimensions up to 1280x480, 16-pixel macroblock aligned (e.g. 1280x480 = 80x30 MBs)
 *   - Direct zero-copy NV12 presentation via V1.19 safe LCD Layer 0 API (lazy VSYNC + allow_disp + watchdog)
 *
 * Verified F510S V1.05 ROM DWL single-core API (no coreID arg):
 *   DWLInit          0x20168D48
 *   DWLRelease       0x20168DF8
 *   DWLReserveHw     0x20168E24
 *   DWLReleaseHw     0x20168EBC
 *   DWLMallocRefFrm  0x201687EC
 *   DWLFreeRefFrm    0x201687F8
 *   DWLMallocLinear  0x20168804
 *   DWLFreeLinear    0x2016888C
 *   DWLWriteReg      0x201688DC
 *   DWLReadReg       0x2016899C
 *   DWLEnableHW      0x20168A68
 *   DWLWaitHwReady   0x20168C18
 */
#include <stdint.h>
#include "../../include/f510s_mod_abi.h"

#define H264_MOD_MAGIC          0x34363248U /* "H264" */
#define H264_MOD_VER            1U

#define DWL_CLIENT_TYPE_H264    1U

/* Verified F510S V1.05 ROM single-core DWL structures & function pointers */
typedef struct {
    uint32_t client_type;
} dwl_init_param_t;

typedef struct {
    uint32_t *virtual_addr; /* Uncached CPU alias: bus_addr + 0x10000000 */
    uint32_t  bus_addr;     /* Physical DDR address: 0x22xxxxxx */
    uint32_t  size;
} dwl_linear_mem_t;

typedef void    *(*fn_dwl_init_t)(dwl_init_param_t *param);
typedef int32_t  (*fn_dwl_release_t)(const void *dwl);
typedef int32_t  (*fn_dwl_reserve_hw_t)(const void *dwl);
typedef void     (*fn_dwl_release_hw_t)(const void *dwl);
typedef int32_t  (*fn_dwl_malloc_lin_t)(const void *dwl, uint32_t size, dwl_linear_mem_t *info);
typedef void     (*fn_dwl_free_lin_t)(const void *dwl, dwl_linear_mem_t *info);
typedef void     (*fn_dwl_write_reg_t)(const void *dwl, uint32_t offset, uint32_t value);
typedef uint32_t (*fn_dwl_read_reg_t)(const void *dwl, uint32_t offset);
typedef void     (*fn_dwl_enable_hw_t)(const void *dwl, uint32_t offset, uint32_t value);
typedef int32_t  (*fn_dwl_wait_hw_t)(const void *dwl, uint32_t timeout);

#define FN_DWL_INIT             ((fn_dwl_init_t)0x20168D48U)
#define FN_DWL_RELEASE          ((fn_dwl_release_t)0x20168DF8U)
#define FN_DWL_RESERVE_HW       ((fn_dwl_reserve_hw_t)0x20168E24U)
#define FN_DWL_RELEASE_HW       ((fn_dwl_release_hw_t)0x20168EBCU)
#define FN_DWL_MALLOC_REF       ((fn_dwl_malloc_lin_t)0x201687ECU)
#define FN_DWL_FREE_REF         ((fn_dwl_free_lin_t)0x201687F8U)
#define FN_DWL_MALLOC_LIN       ((fn_dwl_malloc_lin_t)0x20168804U)
#define FN_DWL_FREE_LIN         ((fn_dwl_free_lin_t)0x2016888CU)
#define FN_DWL_WRITE_REG        ((fn_dwl_write_reg_t)0x201688DCU)
#define FN_DWL_READ_REG         ((fn_dwl_read_reg_t)0x2016899CU)
#define FN_DWL_ENABLE_HW        ((fn_dwl_enable_hw_t)0x20168A68U)
#define FN_DWL_WAIT_HW          ((fn_dwl_wait_hw_t)0x20168C18U)

/* Hantro G1 verified OEM defaults on AMT630HV100 (extracted from V1.05 H264DecInit) */
#define G1_SWREG02_OEM_DEFAULT  0x00F80110U /* OUTSWAP32|INSWAP32|STRSWAP32|STRENDIAN|OUTENDIAN|CLKGATE|BURST16 */
#define G1_SWREG49_OEM_DEFAULT  0x007FB050U /* 6-tap interp filter [1, -5, 20] */

/* swreg01 IRQ/status bits */
#define G1_DEC_E                0x00000001U
#define G1_DEC_RDY_INT          0x00001000U
#define G1_DEC_BUS_INT          0x00002000U
#define G1_DEC_BUFFER_INT       0x00004000U
#define G1_DEC_ASO_INT          0x00008000U
#define G1_DEC_ERROR_INT        0x00010000U
#define G1_DEC_TIMEOUT_INT      0x00040000U

/* Auxiliary private table layout (matches Linux hantro_h264_dec_priv_tbl) */
#define H264_CABAC_WORDS        (460U * 2U)
#define H264_POC_WORDS          34U
#define H264_SCALING_BYTES      (6U * 16U + 6U * 64U)
#define H264_PRIV_TBL_SIZE      4352U /* >= 3680 + 136 + 480 = 4296 B, 64B aligned */
#define H264_POC_WORD_OFFSET    H264_CABAC_WORDS /* word index 920 -> byte offset 0x0E60 */

/* Error detail codes recorded in stats.last_err_detail */
#define H264_ERR_NONE           0U
#define H264_ERR_NO_SLICE       1U
#define H264_ERR_NO_SPSPPS      2U
#define H264_ERR_BAD_SPS        3U
#define H264_ERR_BAD_PPS        4U
#define H264_ERR_BAD_SLICE      5U
#define H264_ERR_UNSUP_CABAC    6U
#define H264_ERR_UNSUP_BFRAME   7U
#define H264_ERR_UNSUP_DIM      8U
#define H264_ERR_UNSUP_INTERL   9U
#define H264_ERR_NEED_IDR       10U
#define H264_ERR_OOM_DPB        11U
#define H264_ERR_RESERVE_HW     12U
#define H264_ERR_WAIT_HW        13U
#define H264_ERR_HW_STATUS      14U
#define H264_ERR_DISP_FAIL      15U

#define MAX_DEC_W               1280U
#define MAX_DEC_H               480U
#define MAX_DPB_FRAME_BYTES     (MAX_DEC_W * MAX_DEC_H * 3U / 2U) /* 921,600 B */

typedef struct {
    uint8_t  valid;
    uint8_t  profile_idc;
    uint8_t  sps_id;
    uint8_t  chroma_format_idc;
    uint8_t  log2_max_frame_num_m4;
    uint8_t  pic_order_cnt_type;
    uint8_t  log2_max_poc_lsb_m4;
    uint8_t  delta_pic_order_always_zero;
    uint8_t  max_num_ref_frames;
    uint8_t  frame_mbs_only;
    uint8_t  direct_8x8_inference;
    uint8_t  scaling_matrix_present;
    uint16_t width_mbs;
    uint16_t height_mbs;
} h264_sps_t;

typedef struct {
    uint8_t valid;
    uint8_t pps_id;
    uint8_t sps_id;
    uint8_t entropy_coding_mode;
    uint8_t bottom_field_pic_order_flag;
    uint8_t num_slice_groups_m1;
    uint8_t num_ref_idx_l0_default_m1;
    uint8_t num_ref_idx_l1_default_m1;
    uint8_t weighted_pred_flag;
    uint8_t weighted_bipred_idc;
    int8_t  pic_init_qp_m26;
    int8_t  chroma_qp_index_offset;
    int8_t  second_chroma_qp_index_offset;
    uint8_t deblocking_filter_ctrl_present;
    uint8_t constrained_intra_pred;
    uint8_t redundant_pic_cnt_present;
    uint8_t transform_8x8_mode;
    uint8_t scaling_matrix_present;
} h264_pps_t;

typedef struct {
    uint8_t  nal_ref_idc;
    uint8_t  nal_unit_type;
    uint8_t  slice_type; /* normalized 0..4 (0=P, 1=B, 2=I) */
    uint8_t  pps_id;
    uint16_t frame_num;
    uint16_t idr_pic_id;
    int32_t  poc;
    uint32_t poc_bit_len;
    uint32_t refpic_mk_bit_len;
    uint8_t  num_ref_idx_l0_active;
} h264_slice_t;

typedef struct __attribute__((packed)) {
    uint32_t magic;            /* +0x00: "H264" (0x34363248) */
    uint32_t version;          /* +0x04: 1 */
    uint32_t frames_ok;        /* +0x08 */
    uint32_t frames_err;       /* +0x0C */
    uint32_t idr_cnt;          /* +0x10 */
    uint32_t p_cnt;            /* +0x14 */
    uint16_t width;            /* +0x18 */
    uint16_t height;           /* +0x1A */
    uint32_t last_swreg1;      /* +0x1C */
    uint32_t last_dec_ticks;   /* +0x20 */
    uint32_t total_dec_ticks;  /* +0x24 */
    uint32_t y_crc32;          /* +0x28 */
    uint32_t uv_crc32;         /* +0x2C */
    uint8_t  y_sample[8];      /* +0x30..+0x37: 8 sampled Y pixels across frame */
    uint32_t free_heap;        /* +0x38 */
    uint32_t dpb0_bus;         /* +0x3C */
    uint32_t dpb1_bus;         /* +0x40 */
    uint32_t last_err_detail;  /* +0x44 */
} h264_stats_t; /* 72 B */

typedef struct {
    const void      *dwl;
    dwl_linear_mem_t priv_tbl;
    dwl_linear_mem_t dpb[2];
    uint8_t          started;
    uint8_t          display_en;
    uint8_t          has_cfg;
    uint8_t          has_ref;
    uint8_t          ref_slot;      /* 0 or 1: slot holding previous decoded reference */
    uint8_t          disp_pending;  /* 1 if LCD atomic flip was queued */
    uint16_t         ref_frame_num;
    int32_t          ref_poc;
    int32_t          prev_poc_msb;
    int32_t          prev_poc_lsb;
    uint32_t         frame_num_offset;
    uint16_t         prev_frame_num;
    uint16_t         dpb_w;
    uint16_t         dpb_h;
    uint16_t         pad0;
    xg10_start_cfg_t disp_cfg;
    h264_sps_t       sps;
    h264_pps_t       pps;
    h264_stats_t     stats;
} h264_ctx_t;

static h264_ctx_t g_ctx;

/* ---- Minimal freestanding helpers ---- */
static void zero_mem(void *p, uint32_t n) {
    uint8_t *b = (uint8_t *)p;
    for (uint32_t i = 0U; i < n; i++) {
        b[i] = 0U;
    }
}

static uint32_t crc32_ieee_fast(const uint8_t *data, uint32_t len, uint32_t step) {
    uint32_t crc = 0xFFFFFFFFU;
    for (uint32_t i = 0U; i < len; i += step) {
        crc ^= (uint32_t)data[i];
        for (uint32_t b = 0U; b < 8U; b++) {
            uint32_t mask = (uint32_t)(-(int32_t)(crc & 1U));
            crc = (crc >> 1U) ^ (0xEDB88320U & mask);
        }
    }
    return ~crc;
}

/* ---- RBSP Bitstream Reader (strips 0x00 0x00 0x03 emulation prevention bytes on the fly) ---- */
typedef struct {
    const uint8_t *buf;
    uint32_t       len;
    uint32_t       byte_pos;
    uint8_t        bit_pos;    /* 0..7, MSB first */
    uint8_t        zeros;      /* consecutive 0x00 bytes seen */
    uint8_t        cur_byte;
    uint8_t        eof;
    uint32_t       total_bits; /* RBSP bits consumed */
} bs_t;

static uint8_t bs_fetch_byte(bs_t *bs) {
    while (bs->byte_pos < bs->len) {
        uint8_t v = bs->buf[bs->byte_pos++];
        if (bs->zeros >= 2U && v == 0x03U) {
            bs->zeros = 0U;
            continue; /* Skip EPB */
        }
        bs->zeros = (v == 0x00U) ? (uint8_t)(bs->zeros + 1U) : 0U;
        return v;
    }
    bs->eof = 1U;
    return 0U;
}

static void bs_init(bs_t *bs, const uint8_t *buf, uint32_t len) {
    bs->buf        = buf;
    bs->len        = len;
    bs->byte_pos   = 0U;
    bs->bit_pos    = 0U;
    bs->zeros      = 0U;
    bs->eof        = 0U;
    bs->total_bits = 0U;
    bs->cur_byte   = bs_fetch_byte(bs);
}

static uint32_t bs_u1(bs_t *bs) {
    if (bs->eof) {
        return 0U;
    }
    uint32_t bit = (uint32_t)((bs->cur_byte >> (7U - bs->bit_pos)) & 1U);
    bs->bit_pos++;
    bs->total_bits++;
    if (bs->bit_pos == 8U) {
        bs->bit_pos = 0U;
        bs->cur_byte = bs_fetch_byte(bs);
    }
    return bit;
}

static uint32_t bs_u(bs_t *bs, uint32_t n) {
    uint32_t v = 0U;
    for (uint32_t i = 0U; i < n; i++) {
        v = (v << 1U) | bs_u1(bs);
    }
    return v;
}

static uint32_t bs_ue(bs_t *bs) {
    uint32_t lz = 0U;
    while (!bs->eof && bs_u1(bs) == 0U && lz < 31U) {
        lz++;
    }
    if (lz == 0U) {
        return 0U;
    }
    return ((1U << lz) - 1U) + bs_u(bs, lz);
}

static int32_t bs_se(bs_t *bs) {
    uint32_t k = bs_ue(bs);
    int32_t v = (int32_t)((k + 1U) >> 1U);
    return (k & 1U) ? v : -v;
}

static void skip_scaling_list(bs_t *bs, uint32_t size) {
    int32_t last = 8;
    int32_t next = 8;
    for (uint32_t j = 0U; j < size; j++) {
        if (next != 0) {
            int32_t delta = bs_se(bs);
            next = (last + delta + 256) & 255;
        }
        last = (next == 0) ? last : next;
    }
}

/* ---- H.264 SPS / PPS / Slice Header Parsers ---- */
static int32_t parse_sps(const uint8_t *nal, uint32_t len, h264_sps_t *sps) {
    if (len < 4U) {
        return -1;
    }
    bs_t bs;
    bs_init(&bs, nal + 1U, len - 1U); /* skip NAL header byte */
    h264_sps_t tmp;
    zero_mem(&tmp, (uint32_t)sizeof(tmp));
    tmp.chroma_format_idc = 1U;

    tmp.profile_idc = (uint8_t)bs_u(&bs, 8U);
    (void)bs_u(&bs, 8U); /* constraint_set_flags */
    (void)bs_u(&bs, 8U); /* level_idc */
    tmp.sps_id = (uint8_t)bs_ue(&bs);

    if (tmp.profile_idc == 100U || tmp.profile_idc == 110U || tmp.profile_idc == 122U ||
        tmp.profile_idc == 244U || tmp.profile_idc == 44U || tmp.profile_idc == 83U ||
        tmp.profile_idc == 86U || tmp.profile_idc == 118U || tmp.profile_idc == 128U) {
        tmp.chroma_format_idc = (uint8_t)bs_ue(&bs);
        if (tmp.chroma_format_idc == 3U) {
            (void)bs_u1(&bs); /* separate_colour_plane_flag */
        }
        (void)bs_ue(&bs); /* bit_depth_luma_minus8 */
        (void)bs_ue(&bs); /* bit_depth_chroma_minus8 */
        (void)bs_u1(&bs); /* qpprime_y_zero_transform_bypass_flag */
        tmp.scaling_matrix_present = (uint8_t)bs_u1(&bs);
        if (tmp.scaling_matrix_present) {
            uint32_t cnt = (tmp.chroma_format_idc != 3U) ? 8U : 12U;
            for (uint32_t i = 0U; i < cnt; i++) {
                if (bs_u1(&bs)) {
                    skip_scaling_list(&bs, (i < 6U) ? 16U : 64U);
                }
            }
        }
    }

    uint32_t l2fn = bs_ue(&bs);
    if (l2fn > 12U) {
        return -1;
    }
    tmp.log2_max_frame_num_m4 = (uint8_t)l2fn;

    uint32_t poct = bs_ue(&bs);
    if (poct > 2U) {
        return -1;
    }
    tmp.pic_order_cnt_type = (uint8_t)poct;
    if (poct == 0U) {
        uint32_t l2poc = bs_ue(&bs);
        if (l2poc > 12U) {
            return -1;
        }
        tmp.log2_max_poc_lsb_m4 = (uint8_t)l2poc;
    } else if (poct == 1U) {
        tmp.delta_pic_order_always_zero = (uint8_t)bs_u1(&bs);
        (void)bs_se(&bs);
        (void)bs_se(&bs);
        uint32_t n_ref = bs_ue(&bs);
        for (uint32_t i = 0U; i < n_ref && i < 256U; i++) {
            (void)bs_se(&bs);
        }
    }

    uint32_t mref = bs_ue(&bs);
    if (mref > 16U) {
        return -1;
    }
    tmp.max_num_ref_frames = (uint8_t)mref;
    (void)bs_u1(&bs); /* gaps_in_frame_num_value_allowed_flag */

    uint32_t w_mbs = bs_ue(&bs) + 1U;
    uint32_t h_map = bs_ue(&bs) + 1U;
    tmp.frame_mbs_only = (uint8_t)bs_u1(&bs);
    if (!tmp.frame_mbs_only) {
        (void)bs_u1(&bs); /* mb_adaptive_frame_field_flag */
    }
    tmp.direct_8x8_inference = (uint8_t)bs_u1(&bs);
    tmp.width_mbs  = (uint16_t)w_mbs;
    tmp.height_mbs = (uint16_t)h_map;
    tmp.valid      = 1U;

    if (bs.eof) {
        return -1;
    }
    *sps = tmp;
    return 0;
}

static int32_t parse_pps(const uint8_t *nal, uint32_t len, h264_pps_t *pps) {
    if (len < 2U) {
        return -1;
    }
    bs_t bs;
    bs_init(&bs, nal + 1U, len - 1U);
    h264_pps_t tmp;
    zero_mem(&tmp, (uint32_t)sizeof(tmp));

    tmp.pps_id = (uint8_t)bs_ue(&bs);
    tmp.sps_id = (uint8_t)bs_ue(&bs);
    tmp.entropy_coding_mode = (uint8_t)bs_u1(&bs);
    tmp.bottom_field_pic_order_flag = (uint8_t)bs_u1(&bs);
    tmp.num_slice_groups_m1 = (uint8_t)bs_ue(&bs);
    if (tmp.num_slice_groups_m1 != 0U) {
        return -1;
    }
    tmp.num_ref_idx_l0_default_m1 = (uint8_t)bs_ue(&bs);
    tmp.num_ref_idx_l1_default_m1 = (uint8_t)bs_ue(&bs);
    tmp.weighted_pred_flag = (uint8_t)bs_u1(&bs);
    tmp.weighted_bipred_idc = (uint8_t)bs_u(&bs, 2U);
    tmp.pic_init_qp_m26 = (int8_t)bs_se(&bs);
    (void)bs_se(&bs); /* pic_init_qs_minus26 */
    tmp.chroma_qp_index_offset = (int8_t)bs_se(&bs);
    tmp.second_chroma_qp_index_offset = tmp.chroma_qp_index_offset;
    tmp.deblocking_filter_ctrl_present = (uint8_t)bs_u1(&bs);
    tmp.constrained_intra_pred = (uint8_t)bs_u1(&bs);
    tmp.redundant_pic_cnt_present = (uint8_t)bs_u1(&bs);

    /* Optional High-profile PPS extension before rbsp_trailing_bits */
    if (!bs.eof) {
        uint32_t rem_bytes = bs.len - bs.byte_pos;
        if (rem_bytes > 1U || (rem_bytes == 1U && bs.bit_pos < 6U)) {
            uint8_t peek = bs.cur_byte & (uint8_t)((1U << (8U - bs.bit_pos)) - 1U);
            uint8_t stop_only = (uint8_t)(1U << (7U - bs.bit_pos));
            if (!(rem_bytes == 0U && peek == stop_only)) {
                tmp.transform_8x8_mode = (uint8_t)bs_u1(&bs);
                tmp.scaling_matrix_present = (uint8_t)bs_u1(&bs);
                if (tmp.scaling_matrix_present) {
                    uint32_t cnt = 6U + (tmp.transform_8x8_mode ? 2U : 0U);
                    for (uint32_t i = 0U; i < cnt; i++) {
                        if (bs_u1(&bs)) {
                            skip_scaling_list(&bs, (i < 6U) ? 16U : 64U);
                        }
                    }
                }
                tmp.second_chroma_qp_index_offset = (int8_t)bs_se(&bs);
            }
        }
    }

    tmp.valid = 1U;
    *pps = tmp;
    return 0;
}

static int32_t parse_slice_header(const uint8_t *nal, uint32_t len,
                                  const h264_sps_t *sps, const h264_pps_t *pps,
                                  h264_ctx_t *ctx, h264_slice_t *sl) {
    if (len < 3U) {
        return -1;
    }
    zero_mem(sl, (uint32_t)sizeof(*sl));
    sl->nal_ref_idc   = (uint8_t)((nal[0] >> 5U) & 3U);
    sl->nal_unit_type = (uint8_t)(nal[0] & 0x1FU);

    bs_t bs;
    bs_init(&bs, nal + 1U, len - 1U);

    (void)bs_ue(&bs); /* first_mb_in_slice */
    uint32_t stype = bs_ue(&bs);
    if (stype >= 5U) {
        stype -= 5U;
    }
    sl->slice_type = (uint8_t)stype;
    sl->pps_id     = (uint8_t)bs_ue(&bs);

    uint32_t fn_bits = (uint32_t)sps->log2_max_frame_num_m4 + 4U;
    sl->frame_num = (uint16_t)bs_u(&bs, fn_bits);

    if (sl->nal_unit_type == 5U) {
        sl->idr_pic_id = (uint16_t)bs_ue(&bs);
    }

    /* POC syntax & exact bit length for swreg09.POC_LENGTH */
    uint32_t poc_start = bs.total_bits;
    if (sps->pic_order_cnt_type == 0U) {
        uint32_t poc_bits = (uint32_t)sps->log2_max_poc_lsb_m4 + 4U;
        int32_t max_poc_lsb = (int32_t)(1U << poc_bits);
        int32_t poc_lsb = (int32_t)bs_u(&bs, poc_bits);
        if (pps->bottom_field_pic_order_flag) {
            (void)bs_se(&bs);
        }
        int32_t poc_msb;
        if (sl->nal_unit_type == 5U) {
            poc_msb = 0;
        } else if ((poc_lsb < ctx->prev_poc_lsb) && ((ctx->prev_poc_lsb - poc_lsb) >= (max_poc_lsb >> 1))) {
            poc_msb = ctx->prev_poc_msb + max_poc_lsb;
        } else if ((poc_lsb > ctx->prev_poc_lsb) && ((poc_lsb - ctx->prev_poc_lsb) > (max_poc_lsb >> 1))) {
            poc_msb = ctx->prev_poc_msb - max_poc_lsb;
        } else {
            poc_msb = ctx->prev_poc_msb;
        }
        sl->poc = poc_msb + poc_lsb;
        if (sl->nal_ref_idc != 0U) {
            ctx->prev_poc_msb = poc_msb;
            ctx->prev_poc_lsb = poc_lsb;
        }
    } else if (sps->pic_order_cnt_type == 2U) {
        uint32_t max_fn = 1U << fn_bits;
        if (sl->nal_unit_type == 5U) {
            ctx->frame_num_offset = 0U;
            sl->poc = 0;
        } else {
            if (ctx->prev_frame_num > sl->frame_num) {
                ctx->frame_num_offset += max_fn;
            }
            uint32_t abs_fn = ctx->frame_num_offset + (uint32_t)sl->frame_num;
            sl->poc = (sl->nal_ref_idc != 0U) ? (int32_t)(2U * abs_fn) : (int32_t)(2U * abs_fn - 1U);
        }
    }
    sl->poc_bit_len = bs.total_bits - poc_start;

    if (pps->redundant_pic_cnt_present) {
        (void)bs_ue(&bs);
    }

    sl->num_ref_idx_l0_active = (uint8_t)(pps->num_ref_idx_l0_default_m1 + 1U);
    if (sl->slice_type == 0U) { /* P slice */
        if (bs_u1(&bs)) { /* num_ref_idx_active_override_flag */
            sl->num_ref_idx_l0_active = (uint8_t)(bs_ue(&bs) + 1U);
        }
        /* ref_pic_list_modification() for P slice */
        if (bs_u1(&bs)) {
            for (uint32_t k = 0U; k < 32U; k++) {
                uint32_t mod_idc = bs_ue(&bs);
                if (mod_idc == 3U) {
                    break;
                }
                (void)bs_ue(&bs);
            }
        }
        if (pps->weighted_pred_flag) {
            /* pred_weight_table() for P slice */
            (void)bs_ue(&bs); /* luma_log2_weight_denom */
            if (sps->chroma_format_idc != 0U) {
                (void)bs_ue(&bs); /* chroma_log2_weight_denom */
            }
            for (uint32_t i = 0U; i < (uint32_t)sl->num_ref_idx_l0_active; i++) {
                if (bs_u1(&bs)) {
                    (void)bs_se(&bs);
                    (void)bs_se(&bs);
                }
                if (sps->chroma_format_idc != 0U && bs_u1(&bs)) {
                    (void)bs_se(&bs); (void)bs_se(&bs);
                    (void)bs_se(&bs); (void)bs_se(&bs);
                }
            }
        }
    }

    /* dec_ref_pic_marking() exact bit length for swreg08.REFPIC_MK_LEN */
    uint32_t mk_start = bs.total_bits;
    if (sl->nal_ref_idc != 0U) {
        if (sl->nal_unit_type == 5U) {
            (void)bs_u1(&bs); /* no_output_of_prior_pics_flag */
            (void)bs_u1(&bs); /* long_term_reference_flag */
        } else {
            if (bs_u1(&bs)) { /* adaptive_ref_pic_marking_mode_flag */
                for (uint32_t k = 0U; k < 32U; k++) {
                    uint32_t op = bs_ue(&bs);
                    if (op == 0U) {
                        break;
                    }
                    if (op == 1U || op == 3U) (void)bs_ue(&bs);
                    if (op == 2U) (void)bs_ue(&bs);
                    if (op == 3U || op == 6U) (void)bs_ue(&bs);
                    if (op == 4U) (void)bs_ue(&bs);
                }
            }
        }
    }
    sl->refpic_mk_bit_len = bs.total_bits - mk_start;

    if (bs.eof) {
        return -1;
    }
    return 0;
}

/* ---- Annex-B NAL Scanner ---- */
static uint32_t find_start_code(const uint8_t *buf, uint32_t len, uint32_t from, uint32_t *sc_len) {
    for (uint32_t i = from; i + 3U <= len; i++) {
        if (buf[i] == 0x00U && buf[i + 1U] == 0x00U) {
            if (buf[i + 2U] == 0x01U) {
                *sc_len = 3U;
                return i;
            }
            if (i + 4U <= len && buf[i + 2U] == 0x00U && buf[i + 3U] == 0x01U) {
                *sc_len = 4U;
                return i;
            }
        }
    }
    *sc_len = 0U;
    return len;
}

/* ---- DPB & Hardware Lifecycle ---- */
static void free_dpb(h264_ctx_t *ctx) {
    for (uint32_t i = 0U; i < 2U; i++) {
        if (ctx->dpb[i].virtual_addr != (uint32_t *)0) {
            FN_DWL_FREE_REF(ctx->dwl, &ctx->dpb[i]);
            ctx->dpb[i].virtual_addr = (uint32_t *)0;
            ctx->dpb[i].bus_addr     = 0U;
            ctx->dpb[i].size         = 0U;
        }
    }
    ctx->dpb_w    = 0U;
    ctx->dpb_h    = 0U;
    ctx->has_ref  = 0U;
    ctx->ref_slot = 0U;
    ctx->disp_pending = 0U;
    ctx->stats.dpb0_bus = 0U;
    ctx->stats.dpb1_bus = 0U;
}

static int32_t ensure_dpb(h264_ctx_t *ctx, uint16_t w, uint16_t h) {
    if (ctx->dpb[0].virtual_addr != (uint32_t *)0 && ctx->dpb_w == w && ctx->dpb_h == h) {
        return 0;
    }
    free_dpb(ctx);
    uint32_t frame_bytes = (uint32_t)w * (uint32_t)h;
    frame_bytes += frame_bytes >> 1U; /* NV12 = W * H * 3 / 2 */
    frame_bytes = (frame_bytes + 63U) & ~63U;
    if (frame_bytes == 0U || frame_bytes > MAX_DPB_FRAME_BYTES) {
        return -1;
    }
    for (uint32_t i = 0U; i < 2U; i++) {
        if (FN_DWL_MALLOC_REF(ctx->dwl, frame_bytes, &ctx->dpb[i]) != 0 ||
            ctx->dpb[i].bus_addr == 0U) {
            free_dpb(ctx);
            return -1;
        }
        zero_mem(ctx->dpb[i].virtual_addr, frame_bytes);
    }
    ctx->dpb_w = w;
    ctx->dpb_h = h;
    ctx->stats.dpb0_bus = ctx->dpb[0].bus_addr;
    ctx->stats.dpb1_bus = ctx->dpb[1].bus_addr;
    return 0;
}

static void stop_h264_session(const mod_api_t *api, h264_ctx_t *ctx) {
    api->hide_video_fn(api->ctx);
    free_dpb(ctx);
    ctx->started      = 0U;
    ctx->display_en   = 0U;
    ctx->has_cfg      = 0U;
    ctx->sps.valid    = 0U;
    ctx->pps.valid    = 0U;
    ctx->prev_poc_msb = 0;
    ctx->prev_poc_lsb = 0;
    ctx->frame_num_offset = 0U;
    ctx->prev_frame_num   = 0U;
}

/* ---- Core Hantro G1 H.264 Single-Frame Hardware Decode ---- */
static int32_t decode_h264_au(const mod_api_t *api, h264_ctx_t *ctx,
                              uint8_t *in_buf, uint32_t in_len, uint32_t flags_arg) {
    if (!ctx->started || ctx->dwl == (const void *)0 || in_buf == (uint8_t *)0 || in_len < 5U) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_NO_SLICE;
        return 7; /* ERR_BAD_FRAME */
    }

    /* 1. Scan Annex-B Access Unit: parse any SPS/PPS and locate first VCL slice NAL (type 1 or 5) */
    uint32_t pos = 0U;
    uint32_t slice_sc_off = in_len;
    const uint8_t *slice_nal = (const uint8_t *)0;
    uint32_t slice_nal_len = 0U;

    while (pos < in_len) {
        uint32_t sc_len = 0U;
        uint32_t sc_off = find_start_code(in_buf, in_len, pos, &sc_len);
        if (sc_len == 0U) {
            break;
        }
        uint32_t nal_start = sc_off + sc_len;
        uint32_t next_sc_len = 0U;
        uint32_t nal_end = find_start_code(in_buf, in_len, nal_start, &next_sc_len);
        if (nal_start < nal_end) {
            uint8_t ntype = in_buf[nal_start] & 0x1FU;
            uint32_t nlen = nal_end - nal_start;
            if (ntype == 7U) {
                if (parse_sps(in_buf + nal_start, nlen, &ctx->sps) != 0) {
                    ctx->stats.frames_err++;
                    ctx->stats.last_err_detail = H264_ERR_BAD_SPS;
                    return 7;
                }
            } else if (ntype == 8U) {
                if (parse_pps(in_buf + nal_start, nlen, &ctx->pps) != 0) {
                    ctx->stats.frames_err++;
                    ctx->stats.last_err_detail = H264_ERR_BAD_PPS;
                    return 7;
                }
            } else if (ntype == 5U || ntype == 1U) {
                if (slice_nal == (const uint8_t *)0) {
                    slice_sc_off  = sc_off;
                    slice_nal     = in_buf + nal_start;
                    slice_nal_len = nlen;
                }
            }
        }
        pos = nal_end;
    }

    if (slice_nal == (const uint8_t *)0) {
        /* SPS/PPS-only config packet: succeed silently */
        if (ctx->sps.valid || ctx->pps.valid) {
            return 0;
        }
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_NO_SLICE;
        return 7;
    }
    if (!ctx->sps.valid || !ctx->pps.valid) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_NO_SPSPPS;
        return 7;
    }

    /* 2. Validate hardware & controlled-stream constraints */
    uint16_t pic_w = (uint16_t)(ctx->sps.width_mbs * 16U);
    uint16_t pic_h = (uint16_t)(ctx->sps.height_mbs * 16U);
    if (!ctx->sps.frame_mbs_only) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_UNSUP_INTERL;
        return 2;
    }
    if (pic_w == 0U || pic_h == 0U || pic_w > MAX_DEC_W || pic_h > MAX_DEC_H) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_UNSUP_DIM;
        return 2;
    }
    if (ctx->pps.entropy_coding_mode != 0U) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_UNSUP_CABAC;
        return 2;
    }

    h264_slice_t sl;
    if (parse_slice_header(slice_nal, slice_nal_len, &ctx->sps, &ctx->pps, ctx, &sl) != 0) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_BAD_SLICE;
        return 7;
    }
    if (sl.slice_type == 1U) { /* B-slice not supported in low-latency 0-reorder pipeline */
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_UNSUP_BFRAME;
        return 2;
    }
    uint8_t is_idr = (sl.nal_unit_type == 5U) ? 1U : 0U;
    if (!is_idr && sl.slice_type == 0U && !ctx->has_ref) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_NEED_IDR;
        return 8;
    }

    /* 3. Ensure 2-slot NV12 DPB allocated & wait for previous LCD flip before reusing target slot */
    if (ensure_dpb(ctx, pic_w, pic_h) != 0) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_OOM_DPB;
        return 5; /* ERR_OOM */
    }

    uint8_t cur_slot = ctx->has_ref ? (uint8_t)(ctx->ref_slot ^ 1U) : 0U;
    if (ctx->disp_pending && ctx->display_en) {
        if (api->is_flip_done_fn(0U) == 0) {
            api->wait_vsync_fn();
        }
        ctx->disp_pending = 0U;
    }

    uint32_t cur_bus = ctx->dpb[cur_slot].bus_addr;
    uint32_t ref_bus = ctx->has_ref ? ctx->dpb[ctx->ref_slot].bus_addr : cur_bus;

    /* 4. Prepare stream DMA pointer (8-byte aligned for Hantro G1) & clean D-cache */
    uint32_t raw_strm_va = (uint32_t)(in_buf + slice_sc_off);
    uint32_t raw_strm_len = in_len - slice_sc_off;
    uint32_t aligned_va   = raw_strm_va & ~7U;
    uint32_t lead_bytes   = raw_strm_va & 7U;
    uint32_t strm_start_bit = lead_bytes * 8U;
    uint32_t hw_strm_len    = raw_strm_len + lead_bytes;

    uint32_t clean_start = aligned_va & ~63U;
    uint32_t clean_end   = (aligned_va + hw_strm_len + 63U) & ~63U;
    api->dcache_clean_fn(clean_start, clean_end);

    /* 5. Update uncached priv_tbl POC entries (swreg40) */
    volatile uint32_t *poc_tbl = (volatile uint32_t *)(ctx->priv_tbl.virtual_addr + H264_POC_WORD_OFFSET);
    for (uint32_t i = 0U; i < H264_POC_WORDS; i++) {
        poc_tbl[i] = 0U;
    }
    if (ctx->has_ref) {
        poc_tbl[0] = (uint32_t)ctx->ref_poc;
        poc_tbl[1] = (uint32_t)ctx->ref_poc;
    }
    poc_tbl[32] = (uint32_t)sl.poc;
    poc_tbl[33] = (uint32_t)sl.poc;

    /* 6. Reserve Hantro G1 hardware, program swreg02..swreg59, trigger decode & wait IRQ */
    uint32_t t0 = api->get_ticks_fn();
    if (FN_DWL_RESERVE_HW(ctx->dwl) != 0) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_RESERVE_HW;
        return 3; /* ERR_BUSY */
    }

    uint32_t regs[60];
    zero_mem(regs, (uint32_t)sizeof(regs));

    regs[2] = G1_SWREG02_OEM_DEFAULT;
    /* swreg03: DEC_MODE=0 (H.264), RLC_MODE=0 (VLC), raster NV12 output, deblocking on, WRITE_MVS=0 */
    regs[3] = 0x00000000U;
    /* swreg04: PIC_MB_WIDTH[31:23], PIC_MB_HEIGHT_P[18:11], REF_FRAMES[4:0] */
    uint32_t ref_frames = (ctx->sps.max_num_ref_frames > 0U) ? (uint32_t)ctx->sps.max_num_ref_frames : 1U;
    regs[4] = (((uint32_t)ctx->sps.width_mbs & 0x1FFU) << 23U) |
              (((uint32_t)ctx->sps.height_mbs & 0xFFU) << 11U) |
              (ref_frames & 0x1FU);
    /* swreg05: STRM_START_BIT[31:26], TYPE1_QUANT_E[25], FIELDPIC_FLAG_E[24], CH_QP_OFFSET[23:19], CH_QP_OFFSET2[18:14] */
    regs[5] = ((strm_start_bit & 0x3FU) << 26U) |
              (((uint32_t)ctx->pps.chroma_qp_index_offset & 0x1FU) << 19U) |
              (((uint32_t)ctx->pps.second_chroma_qp_index_offset & 0x1FU) << 14U);
    /* swreg06: START_CODE_E[31]=1, INIT_QP[30:25], STREAM_LEN[23:0] */
    uint32_t init_qp = (uint32_t)((int32_t)ctx->pps.pic_init_qp_m26 + 26) & 0x3FU;
    regs[6] = (1U << 31U) | (init_qp << 25U) | (hw_strm_len & 0x00FFFFFFU);
    /* swreg07: CABAC_E[31]=0, BW[30]=0, DIR_8X8[29], WP[28], WBP[27:26], FRAMENUM_LEN[20:16], FRAMENUM[15:0] */
    uint32_t fn_len = (uint32_t)ctx->sps.log2_max_frame_num_m4 + 4U;
    regs[7] = (((uint32_t)ctx->sps.direct_8x8_inference & 1U) << 29U) |
              (((uint32_t)ctx->pps.weighted_pred_flag & 1U) << 28U) |
              (((uint32_t)ctx->pps.weighted_bipred_idc & 3U) << 26U) |
              ((fn_len & 0x1FU) << 16U) |
              ((uint32_t)sl.frame_num & 0xFFFFU);
    /* swreg08: CONST_INTRA[31], FILT_CTRL[30], RDPIC[29], 8X8TRANS[28], REFPIC_MK_LEN[27:17], IDR[16], IDR_ID[15:0] */
    regs[8] = (((uint32_t)ctx->pps.constrained_intra_pred & 1U) << 31U) |
              (((uint32_t)ctx->pps.deblocking_filter_ctrl_present & 1U) << 30U) |
              (((uint32_t)ctx->pps.redundant_pic_cnt_present & 1U) << 29U) |
              (((uint32_t)ctx->pps.transform_8x8_mode & 1U) << 28U) |
              ((sl.refpic_mk_bit_len & 0x7FFU) << 17U) |
              ((uint32_t)is_idr << 16U) |
              ((uint32_t)sl.idr_pic_id & 0xFFFFU);
    /* swreg09: PPS_ID[31:24], REFIDX1_ACTIVE[23:19], REFIDX0_ACTIVE[18:14], POC_LENGTH[7:0] */
    uint32_t r0_act = (uint32_t)ctx->pps.num_ref_idx_l0_default_m1 + 1U;
    uint32_t r1_act = (uint32_t)ctx->pps.num_ref_idx_l1_default_m1 + 1U;
    regs[9] = (((uint32_t)ctx->pps.pps_id & 0xFFU) << 24U) |
              ((r1_act & 0x1FU) << 19U) |
              ((r0_act & 0x1FU) << 14U) |
              (sl.poc_bit_len & 0xFFU);

    regs[12] = aligned_va;  /* RLC_VLC_BASE (1:1 DDR physical address on AMT630HV100) */
    regs[13] = cur_bus;     /* DEC_OUT_BASE (NV12 Y plane; UV at cur_bus + pic_w * pic_h) */

    /* swreg14..29: REFER0_BASE..REFER15_BASE (slot 0 = ref_bus, unused slots also valid bus addr) */
    for (uint32_t i = 14U; i <= 29U; i++) {
        regs[i] = ref_bus;
    }
    /* swreg30: REFER0_NBR[31:16] = prev reference frame_num */
    regs[30] = ctx->has_ref ? (((uint32_t)ctx->ref_frame_num & 0xFFFFU) << 16U) : 0U;
    regs[38] = 0U;                                   /* REFER_LTERM_E = 0 */
    regs[39] = ctx->has_ref ? 0xC0000000U : 0U;      /* REFER_VALID_E: ref0 top+bottom valid */
    regs[40] = ctx->priv_tbl.bus_addr;               /* QTABLE_BASE (CABAC + POC + scaling) */
    regs[41] = ctx->priv_tbl.bus_addr;               /* DIR_MV_BASE (unused when WRITE_MVS_E=0) */
    regs[49] = G1_SWREG49_OEM_DEFAULT;               /* 6-tap interp filter [1, -5, 20] */

    for (uint32_t i = 2U; i < 60U; i++) {
        FN_DWL_WRITE_REG(ctx->dwl, i * 4U, regs[i]);
    }
    FN_DWL_ENABLE_HW(ctx->dwl, 4U, G1_DEC_E);

    int32_t wrc = FN_DWL_WAIT_HW(ctx->dwl, 200U);
    uint32_t swreg1 = FN_DWL_READ_REG(ctx->dwl, 4U);
    FN_DWL_RELEASE_HW(ctx->dwl);
    uint32_t dt = api->get_ticks_fn() - t0;

    ctx->stats.last_swreg1    = swreg1;
    ctx->stats.last_dec_ticks = dt;
    ctx->stats.width          = pic_w;
    ctx->stats.height         = pic_h;

    if (wrc != 0) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_WAIT_HW;
        return 8; /* ERR_DECODE_FAIL */
    }
    if ((swreg1 & G1_DEC_RDY_INT) == 0U ||
        (swreg1 & (G1_DEC_BUS_INT | G1_DEC_ERROR_INT | G1_DEC_TIMEOUT_INT)) != 0U) {
        ctx->stats.frames_err++;
        ctx->stats.last_err_detail = H264_ERR_HW_STATUS;
        return 8; /* ERR_DECODE_FAIL */
    }

    /* 7. Update DPB reference state */
    if (sl.nal_ref_idc != 0U) {
        ctx->has_ref       = 1U;
        ctx->ref_slot      = cur_slot;
        ctx->ref_frame_num = sl.frame_num;
        ctx->ref_poc       = sl.poc;
    }
    ctx->prev_frame_num = sl.frame_num;

    ctx->stats.frames_ok++;
    ctx->stats.total_dec_ticks += dt;
    if (is_idr) {
        ctx->stats.idr_cnt++;
    } else {
        ctx->stats.p_cnt++;
    }
    ctx->stats.last_err_detail = H264_ERR_NONE;

    /* Optional pixel verification checksums (when flags_arg bit 0 == 1) read via uncached alias */
    if ((flags_arg & 1U) != 0U) {
        uint32_t y_bytes  = (uint32_t)pic_w * (uint32_t)pic_h;
        uint32_t uv_bytes = y_bytes >> 1U;
        const uint8_t *y_ptr  = (const uint8_t *)ctx->dpb[cur_slot].virtual_addr;
        const uint8_t *uv_ptr = y_ptr + y_bytes;
        ctx->stats.y_crc32  = crc32_ieee_fast(y_ptr, y_bytes, 64U);
        ctx->stats.uv_crc32 = crc32_ieee_fast(uv_ptr, uv_bytes, 64U);
        uint32_t stride = y_bytes >> 3U;
        for (uint32_t k = 0U; k < 8U; k++) {
            ctx->stats.y_sample[k] = y_ptr[k * stride + 16U];
        }
    }

    /* 8. Present decoded NV12 directly on LCD Layer 0 when display_en == 1 */
    if (ctx->display_en != 0U) {
        uint32_t y_bytes = (uint32_t)pic_w * (uint32_t)pic_h;
        uint8_t drc = api->present_nv12_fn(
            api->ctx, cur_bus, cur_bus + y_bytes, (uint32_t)pic_w, (uint32_t)pic_h,
            ctx->has_cfg ? &ctx->disp_cfg : (const xg10_start_cfg_t *)0
        );
        if (drc != 0U) {
            ctx->stats.last_err_detail = H264_ERR_DISP_FAIL;
            return (int32_t)drc;
        }
        ctx->disp_pending = 1U;
    }

    return 0;
}

static void fill_stats_reply(const mod_api_t *api, h264_ctx_t *ctx,
                             const uint8_t **out_ptr, uint32_t *out_len) {
    ctx->stats.magic     = H264_MOD_MAGIC;
    ctx->stats.version   = H264_MOD_VER;
    ctx->stats.free_heap = api->free_heap_fn();
    if (out_ptr != (const uint8_t **)0 && out_len != (uint32_t *)0) {
        *out_ptr = (const uint8_t *)&ctx->stats;
        *out_len = (uint32_t)sizeof(ctx->stats);
    }
}

__attribute__((section(".mod_entry"), used))
int32_t mod_entry(const mod_api_t *api, uint32_t op, uint32_t arg,
                  uint8_t *in_buf, uint32_t in_len,
                  const uint8_t **out_ptr, uint32_t *out_len) {
    if (api == (const mod_api_t *)0 || api->abi_ver != F510S_MOD_ABI_VERSION) {
        return -1;
    }

    if (op == MOD_OP_INIT) {
        zero_mem(&g_ctx, (uint32_t)sizeof(g_ctx));
        dwl_init_param_t ip;
        ip.client_type = DWL_CLIENT_TYPE_H264;
        g_ctx.dwl = FN_DWL_INIT(&ip);
        if (g_ctx.dwl == (const void *)0) {
            return 6; /* ERR_MFC_INIT */
        }
        if (FN_DWL_MALLOC_LIN(g_ctx.dwl, H264_PRIV_TBL_SIZE, &g_ctx.priv_tbl) != 0 ||
            g_ctx.priv_tbl.virtual_addr == (uint32_t *)0) {
            FN_DWL_RELEASE(g_ctx.dwl);
            g_ctx.dwl = (const void *)0;
            return 5; /* ERR_OOM */
        }
        zero_mem(g_ctx.priv_tbl.virtual_addr, H264_PRIV_TBL_SIZE);
        fill_stats_reply(api, &g_ctx, out_ptr, out_len);
        return 0;
    }

    if (op == MOD_OP_PING || op == MOD_OP_H264_STATS) {
        if (op == MOD_OP_PING && g_ctx.started != 0U && g_ctx.display_en != 0U) {
            api->kick_watchdog_fn(api->ctx);
        }
        fill_stats_reply(api, &g_ctx, out_ptr, out_len);
        return 0;
    }

    if (op == MOD_OP_H264_START) {
        if (g_ctx.dwl == (const void *)0) {
            return 4; /* ERR_NO_SESSION */
        }
        stop_h264_session(api, &g_ctx);
        g_ctx.display_en = (uint8_t)(arg & 1U);
        if (g_ctx.display_en != 0U && api->get_allow_disp_fn() == 0U) {
            return 10; /* ERR_DISALLOWED */
        }
        if (in_buf != (uint8_t *)0 && in_len == (uint32_t)sizeof(xg10_start_cfg_t)) {
            const uint8_t *s = in_buf;
            uint8_t *d = (uint8_t *)&g_ctx.disp_cfg;
            for (uint32_t i = 0U; i < (uint32_t)sizeof(xg10_start_cfg_t); i++) {
                d[i] = s[i];
            }
            g_ctx.has_cfg = 1U;
        }
        g_ctx.started = 1U;
        fill_stats_reply(api, &g_ctx, out_ptr, out_len);
        return 0;
    }

    if (op == MOD_OP_H264_FRAME) {
        int32_t rc = decode_h264_au(api, &g_ctx, in_buf, in_len, arg);
        if ((arg & 2U) != 0U) { /* optional per-frame stats reply */
            fill_stats_reply(api, &g_ctx, out_ptr, out_len);
        }
        return rc;
    }

    if (op == MOD_OP_H264_STOP || op == MOD_OP_STOP_VIDEO) {
        stop_h264_session(api, &g_ctx);
        return 0;
    }

    if (op == MOD_OP_UNINIT) {
        stop_h264_session(api, &g_ctx);
        if (g_ctx.priv_tbl.virtual_addr != (uint32_t *)0) {
            FN_DWL_FREE_LIN(g_ctx.dwl, &g_ctx.priv_tbl);
            g_ctx.priv_tbl.virtual_addr = (uint32_t *)0;
            g_ctx.priv_tbl.bus_addr     = 0U;
        }
        if (g_ctx.dwl != (const void *)0) {
            FN_DWL_RELEASE(g_ctx.dwl);
            g_ctx.dwl = (const void *)0;
        }
        return 0;
    }

    return 2; /* ERR_UNSUPPORTED */
}
