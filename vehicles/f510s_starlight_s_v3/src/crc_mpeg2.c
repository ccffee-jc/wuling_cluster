
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
int main(int argc, char **argv) {
    uint32_t tbl[256];
    for (uint32_t i = 0; i < 256; i++) {
        uint32_t c = i << 24;
        for (int b = 0; b < 8; b++) c = (c & 0x80000000U) ? ((c << 1) ^ 0x04c11db7U) : (c << 1);
        tbl[i] = c;
    }
    FILE *fp = fopen(argv[1], "rb");
    fseek(fp, 0, SEEK_END);
    size_t sz = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    uint8_t *b = malloc(sz);
    if (fread(b, 1, sz, fp) != sz) return 2;
    fclose(fp);
    uint32_t c = 0xffffffffU;
    for (size_t i = 0; i < sz; i++) c = (c << 8) ^ tbl[((c >> 24) ^ b[i]) & 0xff];
    printf("%08x\n", c);
    free(b);
    return 0;
}
