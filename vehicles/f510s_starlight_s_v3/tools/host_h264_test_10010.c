/*
 * Host-side XG10 TCP 10010 H.264 .wmod Live On-Screen Playback & Max-FPS Benchmark Runner.
 * Runs entirely via V1.19 RAM overlay (zero Flash writes!).
 *
 * Usage:
 *   host_h264_test_10010 <mod_h264.wmod> <stream.h264> [display_en=1] [pace_us=33333] [bench_unpaced=1] [port=10010]
 */
#include <arpa/inet.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#define XG10_MAGIC          0x30314758u
#define XG10_VERSION        1u
#define WMOD_MAGIC          0x444F4D57u
#define WMOD_VERSION        1u

#define MSG_HELLO_TELEMETRY 0x01u
#define MSG_SET_GATE        0x14u
#define MSG_MOD_ALLOC       0x18u
#define MSG_MOD_WRITE       0x19u
#define MSG_MOD_ACTIVATE    0x1Au
#define MSG_MOD_UNLOAD      0x1Bu
#define MSG_MOD_CALL        0x1Cu
#define MSG_ACK             0x81u
#define MSG_MOD_INFO        0x84u
#define MSG_MOD_DATA        0x85u
#define FLAG_NO_ACK         0x0008u
#define CAP_RAM_OVERLAY     0x00000200u
#define SET_GATE_MAGIC      0x00CCFFEEu

#define MOD_OP_H264_START   0x0100u
#define MOD_OP_H264_FRAME   0x0101u
#define MOD_OP_H264_STOP    0x0102u
#define MOD_OP_H264_STATS   0x0103u

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint8_t  version;
    uint8_t  msg_type;
    uint16_t flags;
    uint32_t seq;
    uint32_t payload_len;
    uint32_t crc32;
} xg10_hdr_t;

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t version;
    uint32_t entry_off;
    uint32_t image_size;
    uint32_t mem_size;
    uint32_t rx_hint;
    uint32_t reloc_count;
    uint32_t flags;
} wmod_hdr_t;

typedef struct __attribute__((packed)) {
    uint32_t abi_ver;
    uint32_t load_addr;
    uint32_t mod_size;
    uint32_t rx_addr;
    uint32_t rx_size;
    uint32_t api_addr;
    uint32_t free_heap;
} xg10_mod_info_t;

typedef struct __attribute__((packed)) {
    uint8_t  req_type;
    uint8_t  err_code;
    uint16_t reserved;
    uint32_t free_heap;
    uint32_t min_ever_heap;
    uint32_t uptime_ms;
} xg10_ack_t;

typedef struct __attribute__((packed)) {
    uint32_t magic;
    uint32_t version;
    uint32_t frames_ok;
    uint32_t frames_err;
    uint32_t idr_cnt;
    uint32_t p_cnt;
    uint16_t width;
    uint16_t height;
    uint32_t last_swreg1;
    uint32_t last_dec_ticks;
    uint32_t total_dec_ticks;
    uint32_t y_crc32;
    uint32_t uv_crc32;
    uint8_t  y_sample[8];
    uint32_t free_heap;
    uint32_t dpb0_bus;
    uint32_t dpb1_bus;
    uint32_t last_err_detail;
} h264_stats_t;

static double now_sec(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static uint32_t crc32_ieee(const uint8_t *data, size_t len) {
    uint32_t crc = 0xFFFFFFFFu;
    for (size_t i = 0; i < len; i++) {
        crc ^= (uint32_t)data[i];
        for (int b = 0; b < 8; b++) {
            uint32_t mask = (uint32_t)(-(int32_t)(crc & 1u));
            crc = (crc >> 1) ^ (0xEDB88320u & mask);
        }
    }
    return ~crc;
}

static int recv_exact(int fd, void *buf, size_t n) {
    uint8_t *p = (uint8_t *)buf;
    size_t got = 0;
    while (got < n) {
        ssize_t r = recv(fd, p + got, n - got, 0);
        if (r <= 0) return -1;
        got += (size_t)r;
    }
    return 0;
}

static int send_all(int fd, const void *buf, size_t n) {
    const uint8_t *p = (const uint8_t *)buf;
    size_t sent = 0;
    while (sent < n) {
        ssize_t w = send(fd, p + sent, n - sent, 0);
        if (w <= 0) return -1;
        sent += (size_t)w;
    }
    return 0;
}

static int send_pkt2(int fd, uint8_t mtype, uint32_t seq, const void *p1, uint32_t l1,
                     const void *p2, uint32_t l2, uint16_t flags) {
    xg10_hdr_t hdr = {
        .magic = XG10_MAGIC, .version = XG10_VERSION,
        .msg_type = mtype, .flags = flags,
        .seq = seq, .payload_len = l1 + l2, .crc32 = 0
    };
    if (send_all(fd, &hdr, sizeof(hdr)) < 0) return -1;
    if (l1 > 0 && send_all(fd, p1, l1) < 0) return -1;
    if (l2 > 0 && send_all(fd, p2, l2) < 0) return -1;
    return 0;
}

static int recv_until_ack(int fd, uint32_t exp_seq, uint8_t exp_req,
                          uint8_t *data_buf, uint32_t data_cap, uint32_t *out_data_len,
                          uint8_t *out_data_type, xg10_ack_t *out_ack) {
    uint8_t scratch[4096];
    if (out_data_len) *out_data_len = 0;
    if (out_data_type) *out_data_type = 0;
    for (;;) {
        xg10_hdr_t hdr;
        if (recv_exact(fd, &hdr, sizeof(hdr)) < 0) return -1;
        if (hdr.magic != XG10_MAGIC || hdr.version != XG10_VERSION || hdr.payload_len > 65536u) return -1;
        uint8_t *dst = scratch;
        uint8_t *heap_tmp = NULL;
        if (hdr.payload_len > sizeof(scratch)) {
            heap_tmp = (uint8_t *)malloc(hdr.payload_len);
            if (!heap_tmp) return -1;
            dst = heap_tmp;
        }
        if (hdr.payload_len > 0 && recv_exact(fd, dst, hdr.payload_len) < 0) {
            free(heap_tmp);
            return -1;
        }
        if ((hdr.msg_type == MSG_MOD_INFO || hdr.msg_type == MSG_MOD_DATA) && hdr.seq == exp_seq) {
            if (data_buf && hdr.payload_len <= data_cap) {
                memcpy(data_buf, dst, hdr.payload_len);
                if (out_data_len) *out_data_len = hdr.payload_len;
                if (out_data_type) *out_data_type = hdr.msg_type;
            }
        } else if (hdr.msg_type == MSG_ACK && hdr.payload_len == sizeof(xg10_ack_t)) {
            xg10_ack_t ack;
            memcpy(&ack, dst, sizeof(ack));
            if (hdr.seq == exp_seq && ack.req_type == exp_req) {
                if (out_ack) *out_ack = ack;
                free(heap_tmp);
                return 0;
            } else if (ack.err_code != 0) {
                fprintf(stderr, "[WARN] Unsolicited error ACK seq=%u req=0x%02X err=%u\n",
                        hdr.seq, ack.req_type, ack.err_code);
            }
        }
        free(heap_tmp);
    }
}

static uint8_t *read_file_all(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    if (!f) { perror("fopen"); return NULL; }
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (sz <= 0 || sz > 16 * 1024 * 1024) { fclose(f); return NULL; }
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) { fclose(f); return NULL; }
    if (fread(buf, 1, (size_t)sz, f) != (size_t)sz) { free(buf); fclose(f); return NULL; }
    fclose(f);
    *out_len = (size_t)sz;
    return buf;
}

typedef struct {
    size_t off;
    size_t len;
} au_span_t;

static int split_aus(const uint8_t *buf, size_t len, au_span_t *out, int max_aus) {
    size_t starts[4096];
    int sclens[4096];
    int n_nals = 0;
    for (size_t i = 0; i + 3 <= len && n_nals < 4096; ) {
        if (buf[i] == 0 && buf[i + 1] == 0) {
            if (buf[i + 2] == 1) { starts[n_nals] = i; sclens[n_nals] = 3; n_nals++; i += 3; continue; }
            if (i + 4 <= len && buf[i + 2] == 0 && buf[i + 3] == 1) {
                starts[n_nals] = i; sclens[n_nals] = 4; n_nals++; i += 4; continue;
            }
        }
        i++;
    }
    int n_aus = 0;
    size_t au_start = 0;
    int in_au = 0;
    for (int i = 0; i < n_nals && n_aus < max_aus; i++) {
        size_t pos = starts[i];
        size_t end = (i + 1 < n_nals) ? starts[i + 1] : len;
        uint8_t ntype = buf[pos + (size_t)sclens[i]] & 0x1Fu;
        if (!in_au) { au_start = pos; in_au = 1; }
        if (ntype == 1u || ntype == 5u) {
            out[n_aus].off = au_start;
            out[n_aus].len = end - au_start;
            n_aus++;
            in_au = 0;
        }
    }
    return n_aus;
}

static int query_stats(int cli, uint32_t *seq, h264_stats_t *st, xg10_ack_t *ack) {
    uint32_t hdr[2] = { MOD_OP_H264_STATS, 0u };
    uint32_t dlen = 0;
    uint8_t dtype = 0;
    (*seq)++;
    if (send_pkt2(cli, MSG_MOD_CALL, *seq, hdr, sizeof(hdr), NULL, 0, 0) < 0) return -1;
    if (recv_until_ack(cli, *seq, MSG_MOD_CALL, (uint8_t *)st, sizeof(*st), &dlen, &dtype, ack) < 0) return -1;
    return (ack->err_code == 0 && dlen == sizeof(*st)) ? 0 : -1;
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "Usage: %s <mod_h264.wmod> <stream.h264> [display_en=1] [pace_us=33333] [bench_unpaced=1] [port=10010]\n", argv[0]);
        return 1;
    }
    const char *wmod_path = argv[1];
    const char *h264_path = argv[2];
    uint32_t display_en = (argc >= 4) ? (uint32_t)atoi(argv[3]) : 1u;
    int pace_us = (argc >= 5) ? atoi(argv[4]) : 33333;
    int bench_unpaced = (argc >= 6) ? atoi(argv[5]) : 1;
    int port = (argc >= 7) ? atoi(argv[6]) : 10010;

    size_t wmod_len = 0, h264_len = 0;
    uint8_t *wmod = read_file_all(wmod_path, &wmod_len);
    uint8_t *h264 = read_file_all(h264_path, &h264_len);
    if (!wmod || !h264) return 1;

    wmod_hdr_t wh;
    memcpy(&wh, wmod, sizeof(wh));
    size_t rel_end = sizeof(wh) + (size_t)wh.reloc_count * 4u;
    if (wh.magic != WMOD_MAGIC || wh.version != WMOD_VERSION || rel_end + wh.image_size > wmod_len) {
        fprintf(stderr, "[ERR] Bad .wmod header\n"); return 1;
    }
    au_span_t aus[1024];
    int n_aus = split_aus(h264, h264_len, aus, 1024);
    printf("[H264] %s: %zu B, %d AUs (avg %.1f KB/frame), display_en=%u, pace=%dus, bench_unpaced=%d\n",
           h264_path, h264_len, n_aus, n_aus ? (h264_len / 1024.0 / n_aus) : 0.0, display_en, pace_us, bench_unpaced);

    int srv = socket(AF_INET, SOCK_STREAM, 0);
    int yes = 1;
    setsockopt(srv, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
    struct timeval tv = { .tv_sec = 25, .tv_usec = 0 };
    setsockopt(srv, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = INADDR_ANY;
    addr.sin_port = htons((uint16_t)port);
    if (bind(srv, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(srv, 4) < 0) {
        perror("bind/listen"); return 1;
    }
    struct sockaddr_in peer;
    socklen_t plen = sizeof(peer);
    int cli = accept(srv, (struct sockaddr *)&peer, &plen);
    if (cli < 0) { perror("accept"); return 1; }
    setsockopt(cli, IPPROTO_TCP, TCP_NODELAY, &yes, sizeof(yes));
    setsockopt(cli, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(cli, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    uint32_t hello_caps = 0, hello_heap = 0;
    for (;;) {
        xg10_hdr_t hdr;
        uint8_t body[256];
        if (recv_exact(cli, &hdr, sizeof(hdr)) < 0) return 2;
        if (hdr.payload_len > sizeof(body)) return 2;
        if (hdr.payload_len && recv_exact(cli, body, hdr.payload_len) < 0) return 2;
        if (hdr.msg_type == MSG_HELLO_TELEMETRY && hdr.payload_len == 56u) {
            memcpy(&hello_caps, body + 4, 4);
            memcpy(&hello_heap, body + 8, 4);
            if (body[52]) break;
        }
    }
    printf("[HELLO] caps=0x%08X free_heap=%u\n", hello_caps, hello_heap);
    if ((hello_caps & CAP_RAM_OVERLAY) == 0) return 2;

    uint32_t seq = 1;
    xg10_ack_t ack;
    uint32_t dlen = 0;
    uint8_t dtype = 0;

    if (display_en) {
        struct __attribute__((packed)) { uint32_t magic; uint8_t en; uint8_t splash; uint16_t r; } sg = { SET_GATE_MAGIC, 1, 0, 0 };
        send_pkt2(cli, MSG_SET_GATE, seq, &sg, sizeof(sg), NULL, 0, 0);
        if (recv_until_ack(cli, seq, MSG_SET_GATE, NULL, 0, NULL, NULL, &ack) < 0 || ack.err_code != 0) {
            fprintf(stderr, "[ERR] MSG_SET_GATE(1) failed err=%u\n", ack.err_code); return 2;
        }
    }

    /* 1. ALLOC + RELOC + WRITE + ACTIVATE */
    seq++;
    uint32_t alloc_req[2] = { wh.mem_size, wh.rx_hint };
    xg10_mod_info_t info;
    if (send_pkt2(cli, MSG_MOD_ALLOC, seq, alloc_req, sizeof(alloc_req), NULL, 0, 0) < 0 ||
        recv_until_ack(cli, seq, MSG_MOD_ALLOC, (uint8_t *)&info, sizeof(info), &dlen, &dtype, &ack) < 0 ||
        ack.err_code != 0) {
        fprintf(stderr, "[ERR] ALLOC failed err=%u\n", ack.err_code); return 2;
    }

    uint8_t *img = (uint8_t *)malloc(wh.image_size);
    memcpy(img, wmod + rel_end, wh.image_size);
    const uint32_t *relocs = (const uint32_t *)(wmod + sizeof(wh));
    for (uint32_t i = 0; i < wh.reloc_count; i++) {
        uint32_t v = 0;
        memcpy(&v, img + relocs[i], 4);
        v += info.load_addr;
        memcpy(img + relocs[i], &v, 4);
    }
    uint32_t crc = crc32_ieee(img, wh.image_size);

    for (uint32_t off = 0; off < wh.image_size; ) {
        uint32_t chunk = wh.image_size - off;
        if (chunk > 4096u) chunk = 4096u;
        seq++;
        if (send_pkt2(cli, MSG_MOD_WRITE, seq, &off, 4, img + off, chunk, 0) < 0 ||
            recv_until_ack(cli, seq, MSG_MOD_WRITE, NULL, 0, NULL, NULL, &ack) < 0 ||
            ack.err_code != 0) {
            fprintf(stderr, "[ERR] WRITE failed @%u\n", off); return 2;
        }
        off += chunk;
    }
    free(img);

    h264_stats_t st;
    uint32_t act_req[4] = { wh.image_size, wh.entry_off, crc, 0 };
    seq++;
    if (send_pkt2(cli, MSG_MOD_ACTIVATE, seq, act_req, sizeof(act_req), NULL, 0, 0) < 0 ||
        recv_until_ack(cli, seq, MSG_MOD_ACTIVATE, (uint8_t *)&st, sizeof(st), &dlen, &dtype, &ack) < 0 ||
        ack.err_code != 0) {
        fprintf(stderr, "[ERR] ACTIVATE failed err=%u\n", ack.err_code); return 2;
    }

    uint32_t start_hdr[2] = { MOD_OP_H264_START, display_en };
    seq++;
    if (send_pkt2(cli, MSG_MOD_CALL, seq, start_hdr, sizeof(start_hdr), NULL, 0, 0) < 0 ||
        recv_until_ack(cli, seq, MSG_MOD_CALL, (uint8_t *)&st, sizeof(st), &dlen, &dtype, &ack) < 0 ||
        ack.err_code != 0) {
        fprintf(stderr, "[ERR] H264_START failed err=%u\n", ack.err_code); return 2;
    }

    /* Phase A: Live paced on-screen playback (FLAG_NO_ACK true streaming! bench_unpaced>1 => loop count) */
    int phase_a_loops = (bench_unpaced > 1) ? bench_unpaced : 1;
    if (pace_us > 0) {
        double t0 = now_sec();
        int sent_idx = 0;
        for (int lp = 0; lp < phase_a_loops; lp++) {
            for (int i = 0; i < n_aus; i++) {
                double target = t0 + (double)sent_idx * ((double)pace_us * 1e-6);
                double now = now_sec();
                if (target > now) usleep((useconds_t)((target - now) * 1e6));
                uint32_t call_hdr[2] = { MOD_OP_H264_FRAME, 0u };
                seq++;
                if (send_pkt2(cli, MSG_MOD_CALL, seq, call_hdr, sizeof(call_hdr),
                              h264 + aus[i].off, (uint32_t)aus[i].len, FLAG_NO_ACK) < 0) {
                    fprintf(stderr, "[ERR] Phase A send failed @%d\n", sent_idx); return 2;
                }
                sent_idx++;
            }
        }
        if (query_stats(cli, &seq, &st, &ack) < 0) { fprintf(stderr, "[ERR] Phase A stats failed\n"); return 2; }
        double dt = now_sec() - t0;
        printf("[PHASE A: PACED %s] %u frames in %.3fs (%.2f FPS), err=%u, idr=%u, p=%u, swreg1=0x%08X, avg_hw_dec=%.2fms, heap=%u\n",
               display_en ? "ON-SCREEN" : "DECODE-ONLY",
               st.frames_ok, dt, st.frames_ok / dt, st.frames_err, st.idr_cnt, st.p_cnt,
               st.last_swreg1, st.frames_ok ? (double)st.total_dec_ticks / st.frames_ok : 0.0, st.free_heap);
    }

    /* Phase B: Unpaced Max-Throughput FPS Benchmark (only when bench_unpaced == 1) */
    if (bench_unpaced == 1) {
        uint32_t prev_ok = st.frames_ok;
        uint32_t prev_ticks = st.total_dec_ticks;
        double t0 = now_sec();
        for (int i = 0; i < n_aus; i++) {
            uint32_t call_hdr[2] = { MOD_OP_H264_FRAME, 0u };
            seq++;
            if (send_pkt2(cli, MSG_MOD_CALL, seq, call_hdr, sizeof(call_hdr),
                          h264 + aus[i].off, (uint32_t)aus[i].len, FLAG_NO_ACK) < 0) {
                fprintf(stderr, "[ERR] Phase B send failed @%d\n", i); return 2;
            }
        }
        if (query_stats(cli, &seq, &st, &ack) < 0) { fprintf(stderr, "[ERR] Phase B stats failed\n"); return 2; }
        double dt = now_sec() - t0;
        uint32_t d_ok = st.frames_ok - prev_ok;
        uint32_t d_ticks = st.total_dec_ticks - prev_ticks;
        double mbps = (double)h264_len * 8.0 / (dt * 1e6);
        printf("[PHASE B: UNPACED MAX-FPS %s] %u frames in %.3fs = %.2f FPS (%.2f Mbps), err=%u, avg_hw_dec=%.2fms, heap=%u\n",
               display_en ? "ON-SCREEN" : "DECODE-ONLY",
               d_ok, dt, d_ok / dt, mbps, st.frames_err, d_ok ? (double)d_ticks / d_ok : 0.0, st.free_heap);
    }

    /* Phase C: Clean STOP + UNLOAD + Restore OEM cluster gate */
    uint32_t stop_hdr[2] = { MOD_OP_H264_STOP, 0 };
    seq++;
    send_pkt2(cli, MSG_MOD_CALL, seq, stop_hdr, sizeof(stop_hdr), NULL, 0, 0);
    recv_until_ack(cli, seq, MSG_MOD_CALL, NULL, 0, NULL, NULL, &ack);

    seq++;
    send_pkt2(cli, MSG_MOD_UNLOAD, seq, NULL, 0, NULL, 0, 0);
    recv_until_ack(cli, seq, MSG_MOD_UNLOAD, NULL, 0, NULL, NULL, &ack);
    printf("[UNLOAD] err=%u free_heap_after=%u (hello_heap=%u, tcp_delta=%d B)\n",
           ack.err_code, ack.free_heap, hello_heap, (int32_t)hello_heap - (int32_t)ack.free_heap);

    if (display_en) {
        struct __attribute__((packed)) { uint32_t magic; uint8_t en; uint8_t splash; uint16_t r; } sg = { SET_GATE_MAGIC, 0, 0, 0 };
        seq++;
        send_pkt2(cli, MSG_SET_GATE, seq, &sg, sizeof(sg), NULL, 0, 0);
        recv_until_ack(cli, seq, MSG_SET_GATE, NULL, 0, NULL, NULL, &ack);
    }

    close(cli);
    close(srv);
    return (st.frames_err == 0 && st.frames_ok > 0) ? 0 : 3;
}
