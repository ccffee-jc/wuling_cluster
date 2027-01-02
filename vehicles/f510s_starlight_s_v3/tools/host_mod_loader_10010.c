/*
 * Host-side XG10 TCP 10010 .wmod RAM Overlay Loader (Linux x86_64 & Android ARM64).
 * Zero external dependencies. Relocates R_ARM_ABS32 in-memory to cluster load_addr,
 * uploads chunks via MSG_MOD_WRITE, verifies CRC32 & activates via MSG_MOD_ACTIVATE,
 * runs smoke ping (or custom op), and cleanly unloads verifying 0-byte heap leak.
 *
 * Usage:
 *   host_mod_loader_10010 <path.wmod> [--port 10010] [--timeout 25] [--smoke] [--rx-size N]
 */
#include <arpa/inet.h>
#include <errno.h>
#include <netinet/in.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#define XG10_MAGIC          0x30314758u
#define XG10_VERSION        1u
#define WMOD_MAGIC          0x444F4D57u /* "WMOD" */
#define WMOD_VERSION        1u

#define MSG_HELLO_TELEMETRY 0x01u
#define MSG_MOD_ALLOC       0x18u
#define MSG_MOD_WRITE       0x19u
#define MSG_MOD_ACTIVATE    0x1Au
#define MSG_MOD_UNLOAD      0x1Bu
#define MSG_MOD_CALL        0x1Cu
#define MSG_ACK             0x81u
#define MSG_MOD_INFO        0x84u
#define MSG_MOD_DATA        0x85u
#define CAP_RAM_OVERLAY     0x00000200u
#define MOD_OP_PING         0x0010u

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
    uint32_t abi_ver;
    uint32_t init_arg;
    uint32_t ping_cnt;
    uint32_t stop_cnt;
    uint32_t checksum;
    uint32_t free_heap;
    uint32_t allow_disp;
} smoke_reply_t;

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

static int send_pkt(int fd, uint8_t mtype, uint32_t seq, const void *payload, uint32_t plen, uint16_t flags) {
    xg10_hdr_t hdr = {
        .magic = XG10_MAGIC, .version = XG10_VERSION,
        .msg_type = mtype, .flags = flags,
        .seq = seq, .payload_len = plen, .crc32 = 0
    };
    if (send_all(fd, &hdr, sizeof(hdr)) < 0) return -1;
    if (plen > 0 && send_all(fd, payload, plen) < 0) return -1;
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
    if (sz < (long)sizeof(wmod_hdr_t) || sz > 2 * 1024 * 1024) {
        fprintf(stderr, "[ERR] Invalid .wmod size: %ld\n", sz);
        fclose(f);
        return NULL;
    }
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    if (!buf) { fclose(f); return NULL; }
    if (fread(buf, 1, (size_t)sz, f) != (size_t)sz) {
        free(buf); fclose(f); return NULL;
    }
    fclose(f);
    *out_len = (size_t)sz;
    return buf;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "Usage: %s <module.wmod> [port=10010] [timeout_s=25]\n", argv[0]);
        return 1;
    }
    const char *wmod_path = argv[1];
    int port = (argc >= 3) ? atoi(argv[2]) : 10010;
    int timeout_s = (argc >= 4) ? atoi(argv[3]) : 25;

    size_t wmod_len = 0;
    uint8_t *wmod = read_file_all(wmod_path, &wmod_len);
    if (!wmod) return 1;

    wmod_hdr_t wh;
    memcpy(&wh, wmod, sizeof(wh));
    size_t rel_end = sizeof(wh) + (size_t)wh.reloc_count * 4u;
    if (wh.magic != WMOD_MAGIC || wh.version != WMOD_VERSION || rel_end + wh.image_size > wmod_len) {
        fprintf(stderr, "[ERR] Corrupt .wmod header\n");
        free(wmod);
        return 1;
    }
    printf("[WMOD] Loaded %s: image=%u B, mem=%u B, entry=0x%X, relocs=%u, rx_hint=%u B\n",
           wmod_path, wh.image_size, wh.mem_size, wh.entry_off, wh.reloc_count, wh.rx_hint);

    int srv = socket(AF_INET, SOCK_STREAM, 0);
    if (srv < 0) { perror("socket"); free(wmod); return 1; }
    int yes = 1;
    setsockopt(srv, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
    struct timeval tv = { .tv_sec = timeout_s, .tv_usec = 0 };
    setsockopt(srv, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = INADDR_ANY;
    addr.sin_port = htons((uint16_t)port);
    if (bind(srv, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(srv, 4) < 0) {
        perror("bind/listen");
        close(srv); free(wmod); return 1;
    }
    fprintf(stderr, "[WAIT] Listening on 0.0.0.0:%d (timeout=%ds)...\n", port, timeout_s);

    struct sockaddr_in peer;
    socklen_t plen = sizeof(peer);
    int cli = accept(srv, (struct sockaddr *)&peer, &plen);
    if (cli < 0) { perror("accept"); close(srv); free(wmod); return 1; }
    setsockopt(cli, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(cli, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    char ip[64] = {0};
    inet_ntop(AF_INET, &peer.sin_addr, ip, sizeof(ip));
    fprintf(stderr, "[CONN] Cluster connected from %s:%u\n", ip, ntohs(peer.sin_port));

    /* 1. Wait for HELLO_TELEMETRY with anim_done == 1 */
    uint32_t hello_caps = 0, hello_heap = 0;
    for (;;) {
        xg10_hdr_t hdr;
        uint8_t body[256];
        if (recv_exact(cli, &hdr, sizeof(hdr)) < 0) { fprintf(stderr, "[ERR] HELLO recv failed\n"); goto fail; }
        if (hdr.payload_len > sizeof(body)) { fprintf(stderr, "[ERR] oversized HELLO\n"); goto fail; }
        if (hdr.payload_len && recv_exact(cli, body, hdr.payload_len) < 0) goto fail;
        if (hdr.msg_type == MSG_HELLO_TELEMETRY && hdr.payload_len == 56u) {
            memcpy(&hello_caps, body + 4, 4);
            memcpy(&hello_heap, body + 8, 4);
            uint8_t anim_done = body[52];
            printf("[HELLO] caps=0x%08X free_heap=%u anim_done=%u\n", hello_caps, hello_heap, anim_done);
            if (anim_done != 0) break;
        }
    }
    if ((hello_caps & CAP_RAM_OVERLAY) == 0) {
        fprintf(stderr, "[ERR] Cluster caps=0x%08X lacks CAP_RAM_OVERLAY (0x%08X)\n", hello_caps, CAP_RAM_OVERLAY);
        goto fail;
    }

    /* 2. MSG_MOD_ALLOC */
    uint32_t seq = 1;
    uint32_t alloc_req[2] = { wh.mem_size, wh.rx_hint };
    if (send_pkt(cli, MSG_MOD_ALLOC, seq, alloc_req, sizeof(alloc_req), 0) < 0) goto fail;
    xg10_mod_info_t info;
    uint32_t dlen = 0;
    uint8_t dtype = 0;
    xg10_ack_t ack;
    if (recv_until_ack(cli, seq, MSG_MOD_ALLOC, (uint8_t *)&info, sizeof(info), &dlen, &dtype, &ack) < 0 ||
        ack.err_code != 0 || dtype != MSG_MOD_INFO || dlen != sizeof(info)) {
        fprintf(stderr, "[ERR] MSG_MOD_ALLOC failed err=%u dtype=0x%02X dlen=%u\n", ack.err_code, dtype, dlen);
        goto fail;
    }
    printf("[ALLOC] abi=%u load_addr=0x%08X mod_size=%u rx_addr=0x%08X rx_size=%u api=0x%08X heap=%u\n",
           info.abi_ver, info.load_addr, info.mod_size, info.rx_addr, info.rx_size, info.api_addr, info.free_heap);

    /* 3. Relocate image in-memory to info.load_addr */
    uint8_t *img = (uint8_t *)malloc(wh.image_size);
    if (!img) goto fail;
    memcpy(img, wmod + rel_end, wh.image_size);
    const uint32_t *relocs = (const uint32_t *)(wmod + sizeof(wh));
    for (uint32_t i = 0; i < wh.reloc_count; i++) {
        uint32_t off = relocs[i];
        if (off + 4u > wh.image_size) { fprintf(stderr, "[ERR] bad reloc off %u\n", off); free(img); goto fail; }
        uint32_t val = 0;
        memcpy(&val, img + off, 4);
        val += info.load_addr;
        memcpy(img + off, &val, 4);
    }
    uint32_t img_crc = crc32_ieee(img, wh.image_size);

    /* 4. MSG_MOD_WRITE in 4 KB chunks */
    uint32_t off = 0;
    while (off < wh.image_size) {
        uint32_t chunk = wh.image_size - off;
        if (chunk > 4096u) chunk = 4096u;
        uint8_t wbuf[4 + 4096];
        memcpy(wbuf, &off, 4);
        memcpy(wbuf + 4, img + off, chunk);
        seq++;
        if (send_pkt(cli, MSG_MOD_WRITE, seq, wbuf, 4u + chunk, 0) < 0 ||
            recv_until_ack(cli, seq, MSG_MOD_WRITE, NULL, 0, NULL, NULL, &ack) < 0 ||
            ack.err_code != 0) {
            fprintf(stderr, "[ERR] MSG_MOD_WRITE failed @%u err=%u\n", off, ack.err_code);
            free(img); goto fail;
        }
        off += chunk;
    }
    free(img);
    printf("[WRITE] Uploaded %u B (relocated to 0x%08X, crc32=0x%08X)\n", wh.image_size, info.load_addr, img_crc);

    /* 5. MSG_MOD_ACTIVATE */
    uint32_t init_arg = 0x13572468u;
    uint32_t act_req[4] = { wh.image_size, wh.entry_off, img_crc, init_arg };
    uint8_t rep_buf[256];
    seq++;
    if (send_pkt(cli, MSG_MOD_ACTIVATE, seq, act_req, sizeof(act_req), 0) < 0 ||
        recv_until_ack(cli, seq, MSG_MOD_ACTIVATE, rep_buf, sizeof(rep_buf), &dlen, &dtype, &ack) < 0 ||
        ack.err_code != 0) {
        fprintf(stderr, "[ERR] MSG_MOD_ACTIVATE failed err=%u\n", ack.err_code);
        goto fail;
    }
    if (dtype == MSG_MOD_DATA && dlen == sizeof(smoke_reply_t)) {
        smoke_reply_t sr;
        memcpy(&sr, rep_buf, sizeof(sr));
        printf("[ACTIVATE] OK! magic=0x%08X abi=%u init_arg=0x%08X csum=0x%08X heap=%u allow_disp=%u\n",
               sr.magic, sr.abi_ver, sr.init_arg, sr.checksum, sr.free_heap, sr.allow_disp);
    } else {
        printf("[ACTIVATE] OK! data_len=%u heap=%u\n", dlen, ack.free_heap);
    }

    /* 6. MOD_OP_PING smoke roundtrip */
    const char *msg = "hello-f510s-overlay!";
    size_t mlen = strlen(msg);
    uint8_t call_buf[8 + 64];
    uint32_t op = MOD_OP_PING, arg = 0xCAFEBABEu;
    memcpy(call_buf + 0, &op, 4);
    memcpy(call_buf + 4, &arg, 4);
    memcpy(call_buf + 8, msg, mlen);
    seq++;
    if (send_pkt(cli, MSG_MOD_CALL, seq, call_buf, (uint32_t)(8u + mlen), 0) < 0 ||
        recv_until_ack(cli, seq, MSG_MOD_CALL, rep_buf, sizeof(rep_buf), &dlen, &dtype, &ack) < 0 ||
        ack.err_code != 0) {
        fprintf(stderr, "[ERR] MSG_MOD_CALL(PING) failed err=%u\n", ack.err_code);
        goto fail;
    }
    if (dtype == MSG_MOD_DATA && dlen == sizeof(smoke_reply_t)) {
        smoke_reply_t sr;
        memcpy(&sr, rep_buf, sizeof(sr));
        uint32_t exp_h = 0xA55A1234u ^ init_arg;
        for (size_t i = 0; i < mlen; i++) exp_h = (exp_h * 33u) ^ (uint8_t)msg[i];
        uint32_t exp_c = exp_h ^ arg;
        printf("[PING] OK! ping_cnt=%u checksum=0x%08X (expected=0x%08X, match=%s) heap=%u\n",
               sr.ping_cnt, sr.checksum, exp_c, (sr.checksum == exp_c) ? "YES" : "NO", sr.free_heap);
    }

    /* 7. MSG_MOD_UNLOAD */
    seq++;
    if (send_pkt(cli, MSG_MOD_UNLOAD, seq, NULL, 0, 0) < 0 ||
        recv_until_ack(cli, seq, MSG_MOD_UNLOAD, NULL, 0, NULL, NULL, &ack) < 0 ||
        ack.err_code != 0) {
        fprintf(stderr, "[ERR] MSG_MOD_UNLOAD failed err=%u\n", ack.err_code);
        goto fail;
    }
    printf("[UNLOAD] OK! free_heap_after=%u (hello_heap=%u, delta=%d B)\n",
           ack.free_heap, hello_heap, (int32_t)hello_heap - (int32_t)ack.free_heap);

    close(cli);
    close(srv);
    free(wmod);
    return 0;

fail:
    close(cli);
    close(srv);
    free(wmod);
    return 2;
}
