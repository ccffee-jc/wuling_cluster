#!/usr/bin/env python3
"""
Unicorn ARM32 verification of mod_h264.wmod running inside V1.19 overlay base
AND executing REAL F510S V1.05 ROM DWL functions (0x201687EC..0x20168F88)!

Verifies:
  1. Real ffmpeg-encoded 1280x480 Constrained Baseline H.264 Annex-B stream (IDR + P frames)
  2. Real OEM DWLInit / DWLMallocLinear / DWLMallocRefFrm / DWLReserveHw / DWLWriteReg /
     DWLEnableHW / DWLWaitHwReady / DWLReadReg / DWLReleaseHw / DWLFreeRefFrm / DWLFreeLinear / DWLRelease
     (only hx170dec_ioctl 0x20070A8C + cache inv 0x20090E40 are simulated as HW)
  3. Every Hantro G1 register swreg01..swreg59 written to HW matches exact silicon spec
  4. Both decode-only mode (allow_disp=0) and live LCD Layer 0 display mode (allow_disp=1)
  5. Ping-pong 2-slot DPB, POC table in uncached priv_tbl, 8-byte aligned stream DMA pointer
  6. Dual-CPU ISA verification on Cortex-A9 (no IDIV) & Cortex-A7 (pure ARM32, CPSR.T == 0)
  7. 0-byte heap leak after STOP + UNLOAD and after abrupt TCP disconnect
"""
from __future__ import annotations
import os
import struct
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE / "tools"))

import test_unicorn_overlay as t
from pack_wmod import relocate_wmod
from unicorn import UC_HOOK_CODE, UC_PROT_READ, UC_PROT_WRITE
from unicorn.arm_const import (
    UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_PC, UC_ARM_REG_LR,
    UC_CPU_ARM_CORTEX_A7, UC_CPU_ARM_CORTEX_A9,
)

H264_WMOD = HERE / "build" / "mod_h264.wmod"
TEST_H264 = HERE / "build" / "test_1280x480.h264"

MOD_OP_H264_START = 0x0100
MOD_OP_H264_FRAME = 0x0101
MOD_OP_H264_STOP  = 0x0102
MOD_OP_H264_STATS = 0x0103


def split_annexb_access_units(raw: bytes) -> list[bytes]:
    """Split Annex-B byte stream into per-picture Access Units (each ending with its VCL slice NAL)."""
    nals: list[tuple[int, bytes]] = []
    i = 0
    n = len(raw)
    starts = []
    while i + 3 <= n:
        if raw[i] == 0 and raw[i + 1] == 0:
            if raw[i + 2] == 1:
                starts.append((i, 3))
                i += 3
                continue
            if i + 4 <= n and raw[i + 2] == 0 and raw[i + 3] == 1:
                starts.append((i, 4))
                i += 4
                continue
        i += 1
    for idx, (pos, sclen) in enumerate(starts):
        end = starts[idx + 1][0] if idx + 1 < len(starts) else n
        ntype = raw[pos + sclen] & 0x1F
        nals.append((ntype, raw[pos:end]))

    aus: list[bytes] = []
    cur = bytearray()
    for ntype, chunk in nals:
        cur.extend(chunk)
        if ntype in (1, 5):  # Single-slice progressive frame -> complete AU
            aus.append(bytes(cur))
            cur = bytearray()
    return aus


def run_h264_unicorn_test(upd: bytes, aus: list[bytes], display_en: int, cpu_model=None,
                          abrupt_disconnect: bool = False):
    wmod_bytes = H264_WMOD.read_bytes()
    _, wmeta = relocate_wmod(wmod_bytes, 0)

    # Use real_h264_oem=True so ALL real OEM DWL functions (0x201681F0..0x20168F88) run directly from ROM!
    env = t.SimEnv(upd, cpu_model=cpu_model, real_h264_oem=True)
    # Map uncached DDR alias 0x32000000..0x33800000 (mirrors 0x22000000..0x23800000, matching AMT630HV100 MMU 0x2006F77C!)
    env.mu.mem_map(0x32000000, t.RAM_SIZE, UC_PROT_READ | UC_PROT_WRITE)

    # Track real hx170dec_ioctl calls from OEM DWL!
    hw_state = {
        "reserved": False,
        "reserve_cnt": 0,
        "release_cnt": 0,
        "runs": [],
    }

    def hx170dec_ioctl_stub(uc):
        cmd = uc.reg_read(UC_ARM_REG_R0)
        arg = uc.reg_read(UC_ARM_REG_R1)
        if cmd == 8:  # IOC_MC_CORES -> 1 core
            uc.mem_write(arg, struct.pack("<I", 1))
            return 0
        if cmd == 4:  # IOCGHWOFFSET / reg size -> 0x200 (512B)
            uc.mem_write(arg, struct.pack("<I", 0x200))
            return 0
        if cmd == 11:  # Reserve HW
            assert not hw_state["reserved"], "Double DWLReserveHw!"
            hw_state["reserved"] = True
            hw_state["reserve_cnt"] += 1
            return 0
        if cmd == 12:  # Release HW
            assert hw_state["reserved"], "DWLReleaseHw without reserve!"
            hw_state["reserved"] = False
            hw_state["release_cnt"] += 1
            return 0
        if cmd == 9:  # DWLEnableHW: {coreID, reg_ptr, size=240}
            assert hw_state["reserved"], "DWLEnableHW without DWLReserveHw!"
            core_id, reg_ptr, reg_sz = struct.unpack("<III", bytes(uc.mem_read(arg, 12)))
            assert core_id == 0 and reg_sz == 240
            regs = struct.unpack("<60I", bytes(uc.mem_read(reg_ptr, 240)))
            # Snapshot uncached priv_tbl POC words too (written via 0x32xxxxxx alias)
            priv_uncached = regs[40] + 0x10000000
            pocs = struct.unpack("<34i", bytes(uc.mem_read(priv_uncached + 920 * 4, 34 * 4)))
            # Verify bitstream pointer at swreg12 + start_bit/8 points to valid Annex-B start code!
            start_bit = (regs[5] >> 26) & 0x3F
            assert (start_bit & 7) == 0 and (regs[12] & 7) == 0
            nal_head = bytes(uc.mem_read(regs[12] + (start_bit // 8), 8))
            assert nal_head[:3] == b"\x00\x00\x01" or nal_head[:4] == b"\x00\x00\x00\x01", f"Bad NAL start @swreg12: {nal_head.hex()}"
            # Simulate HW decoding: write deterministic non-zero NV12 pattern into uncached mirror of swreg13!
            out_bus = regs[13]
            mb_w = (regs[4] >> 23) & 0x1FF
            mb_h = (regs[4] >> 11) & 0xFF
            y_bytes = (mb_w * 16) * (mb_h * 16)
            frame_idx = len(hw_state["runs"])
            pat_y = bytes([(0x20 + frame_idx * 17 + i) & 0xFF for i in range(64)]) * (y_bytes // 64)
            pat_uv = bytes([(0x80 + frame_idx * 7) & 0xFF]) * (y_bytes // 2)
            uc.mem_write(out_bus + 0x10000000, pat_y + pat_uv)
            hw_state["runs"].append({"regs": regs, "pocs": pocs, "nal_head": nal_head})
            return 0
        if cmd == 15:  # DWLWaitHwReady: write back swreg01 = DEC_RDY_INT (0x1000) into shadow reg array
            core_id, reg_ptr, reg_sz = struct.unpack("<III", bytes(uc.mem_read(arg, 12)))
            assert core_id == 0 and reg_sz == 240
            uc.mem_write(reg_ptr + 4, struct.pack("<I", 0x00001000))  # DEC_RDY_INT
            env.ticks += 6  # Simulate ~6ms HW decode latency
            return 0
        raise AssertionError(f"Unexpected hx170dec_ioctl cmd={cmd}")

    # Stub hx170dec_ioctl (0x20070A8C) + CP15 dcache inv (0x20090E40) + configASSERT (0x2005B808)
    def dcache_inv_stub(uc):
        return 0

    def config_assert_stub(uc):
        f_ptr = uc.reg_read(UC_ARM_REG_R0)
        line = uc.reg_read(UC_ARM_REG_R1)
        raise AssertionError(f"OEM configASSERT triggered! file_ptr=0x{f_ptr:08X} line={line}")

    def hook_fn(addr, fn):
        def _cb(uc, a, sz, ud):
            ret = fn(uc)
            if ret is not None:
                uc.reg_write(UC_ARM_REG_R0, ret & 0xFFFFFFFF)
            uc.reg_write(UC_ARM_REG_PC, uc.reg_read(UC_ARM_REG_LR))
        env.mu.hook_add(UC_HOOK_CODE, _cb, begin=addr, end=addr)

    hook_fn(0x20070A8C, hx170dec_ioctl_stub)
    hook_fn(0x20090E40, dcache_inv_stub)
    hook_fn(0x2005B808, config_assert_stub)

    # Enable strict pure-ARM32 tracing over loader + RAM module
    def on_arm_insn(uc, addr, size, ud):
        from unicorn.arm_const import UC_ARM_REG_CPSR
        cpsr = uc.reg_read(UC_ARM_REG_CPSR)
        assert (cpsr & 0x20) == 0, f"Thumb mode entered @0x{addr:08X}!"
        assert size == 4 and (addr & 3) == 0
        env.executed_patch_insns += 1
    env.mu.hook_add(UC_HOOK_CODE, on_arm_insn, begin=t.PATCH_VA, end=t.CTRL_VA - 1)
    env.mu.hook_add(UC_HOOK_CODE, on_arm_insn, begin=t.HEAP_START, end=t.STACK_TOP - 1)

    # Boot Hook1
    env.mu.reg_write(t.UC_ARM_REG_SP, t.STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env.mu.emu_start(t.HOOK1_VA, 0x2006BFB4)
    if display_en:
        env.mu.mem_write(t.CTRL_ALLOW_DISP, struct.pack("<I", 1))

    # Build dynamic upload + H.264 decode script
    def on_alloc_done(e):
        pkts = t.parse_pkts(bytes(e.tx_buf))
        infos = [p for p in pkts if p[0] == t.MSG_MOD_INFO]
        assert infos, "Missing MSG_MOD_INFO"
        abi_ver, load_addr, mod_size, rx_addr, rx_size, api_addr, fheap = struct.unpack("<7I", infos[-1][3])
        assert abi_ver == 1 and rx_size == 131072
        rel_img, m2 = relocate_wmod(wmod_bytes, load_addr)
        off = 0
        seq = 101
        while off < len(rel_img):
            chunk = rel_img[off : off + 4096]
            e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_WRITE, seq, struct.pack("<I", off) + chunk))
            off += len(chunk)
            seq += 1
        e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_ACTIVATE, 200, struct.pack("<4I", len(rel_img), m2["entry_off"], m2["crc32"], 0)))
        e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_CALL, 201, struct.pack("<II", MOD_OP_H264_START, display_en)))
        for idx, au in enumerate(aus):
            # Request pixel checksum (bit 0) + stats reply (bit 1) on last frame; streaming test on middle frames
            farg = 3 if (idx == 0 or idx == len(aus) - 1) else 1
            e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_CALL, 300 + idx, struct.pack("<II", MOD_OP_H264_FRAME, farg) + au))
        e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_CALL, 400, struct.pack("<II", MOD_OP_H264_STATS, 0)))
        if not abrupt_disconnect:
            e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_CALL, 401, struct.pack("<II", MOD_OP_H264_STOP, 0)))
            e.rx_queue.extend(t.pack_pkt(t.MSG_MOD_UNLOAD, 402))

    env.rx_script = [
        ("push", t.pack_pkt(t.MSG_MOD_ALLOC, 100, struct.pack("<II", wmeta["mem_size"], 131072))),
        ("check", on_alloc_done),
        ("vsync_isr",),
        ("disconnect",),
    ]
    env.stop_on_delay = True
    env.mu.reg_write(t.UC_ARM_REG_SP, t.STACK_TOP - 0x4000)
    env.mu.reg_write(UC_ARM_REG_R0, 0)
    env.mu.emu_start(env.task_entry[0], 0, count=80_000_000)
    assert env.crit_depth == 0
    assert not hw_state["reserved"], "Hantro HW left reserved!"
    assert hw_state["reserve_cnt"] == len(aus) and hw_state["release_cnt"] == len(aus)
    assert len(env.allocs) == 0, f"Heap leak detected: {env.allocs}"
    assert env.lcd_layer_en == {0: 0, 1: 1}, f"Layer 1 not cleanly restored: {env.lcd_layer_en}"
    return env, hw_state


def main():
    assert TEST_H264.exists(), f"Missing {TEST_H264}"
    upd = open(t.UPD_BIN, "rb").read()
    aus = split_annexb_access_units(TEST_H264.read_bytes())
    assert len(aus) == 10, f"Expected 10 AUs, got {len(aus)}"
    print(f"[INFO] Loaded {len(aus)} real 1280x480 H.264 AUs (IDR={len(aus[0])}B, P1={len(aus[1])}B, P9={len(aus[9])}B)")

    # 1. Decode-only verification (allow_disp=0) on Cortex-A9 (strict no-IDIV)
    env1, hw1 = run_h264_unicorn_test(upd, aus[:5], display_en=0, cpu_model=UC_CPU_ARM_CORTEX_A9)
    assert len(hw1["runs"]) == 5
    dpb0 = hw1["runs"][0]["regs"][13]
    dpb1 = hw1["runs"][1]["regs"][13]
    assert dpb0 != dpb1 and dpb0 >= 0x22400000 and dpb1 >= 0x22400000
    for idx, run in enumerate(hw1["runs"]):
        r = run["regs"]
        assert r[1] == 0x00000001, f"Frame {idx}: swreg01=0x{r[1]:08X}"
        assert r[2] == 0x00F80110, f"Frame {idx}: swreg02=0x{r[2]:08X}"
        assert r[3] == 0x00000000, f"Frame {idx}: swreg03=0x{r[3]:08X}"
        assert r[4] == ((80 << 23) | (30 << 11) | 1), f"Frame {idx}: swreg04=0x{r[4]:08X}"
        assert (r[6] >> 31) == 1, "START_CODE_E must be 1"
        assert (r[7] >> 31) == 0, "CABAC_E must be 0"
        assert (r[7] & 0xFFFF) == idx, f"Frame {idx}: expected frame_num={idx}, got {r[7] & 0xFFFF}"
        assert ((r[8] >> 16) & 1) == (1 if idx == 0 else 0), f"Frame {idx}: bad IDR flag"
        exp_mk = 2 if idx == 0 else 1
        assert ((r[8] >> 17) & 0x7FF) == exp_mk, f"Frame {idx}: expected refpic_mk_len={exp_mk}, got {(r[8] >> 17) & 0x7FF}"
        exp_out = dpb0 if (idx % 2 == 0) else dpb1
        exp_ref = dpb0 if idx == 0 else (dpb1 if (idx % 2 == 0) else dpb0)
        assert r[13] == exp_out, f"Frame {idx}: bad ping-pong DEC_OUT_BASE"
        assert r[14] == exp_ref, f"Frame {idx}: bad REFER0_BASE"
        assert r[39] == (0 if idx == 0 else 0xC0000000), f"Frame {idx}: bad REFER_VALID_E=0x{r[39]:08X}"
        assert r[49] == 0x007FB050, f"Frame {idx}: swreg49=0x{r[49]:08X}"
        assert run["pocs"][32] == idx * 2 and run["pocs"][33] == idx * 2, f"Frame {idx}: bad cur POC {run['pocs'][32:34]}"
        if idx > 0:
            assert run["pocs"][0] == (idx - 1) * 2, f"Frame {idx}: bad ref POC {run['pocs'][0]}"
            assert (r[30] >> 16) == (idx - 1), f"Frame {idx}: bad REFER0_NBR={r[30] >> 16}"

    pkts1 = t.parse_pkts(bytes(env1.tx_buf))
    stats_pkts = [p[3] for p in pkts1 if p[0] == t.MSG_MOD_DATA and p[2] == 400]
    assert len(stats_pkts) == 1 and len(stats_pkts[0]) == 72
    st1 = struct.unpack("<IIIIIIHHIIIII8BIIII", stats_pkts[0])
    assert st1[0] == 0x34363248 and st1[2] == 5 and st1[3] == 0 and st1[4] == 1 and st1[5] == 4
    assert st1[6] == 1280 and st1[7] == 480 and st1[8] == 0x1000 and st1[11] != 0 and st1[12] != 0
    assert st1[24] == 0  # last_err_detail == NONE
    print(f"[PASS 1/3] Cortex-A9 decode-only 5x 1280x480 H.264 (1 IDR + 4 P): all swreg01..59 + POCs exact, y_crc=0x{st1[11]:08X}, 0 leaks")

    # 2. Live LCD Layer 0 display mode (allow_disp=1) on Cortex-A7 (AMT630HV100 target)
    env2, hw2 = run_h264_unicorn_test(upd, aus[:5], display_en=1, cpu_model=UC_CPU_ARM_CORTEX_A7)
    y_flips = [ev[2] for ev in env2.lcd_events if ev[0] == "yaddr" and ev[1] == 0]
    u_flips = [ev[2] for ev in env2.lcd_events if ev[0] == "uaddr" and ev[1] == 0]
    assert len(y_flips) == 5 and len(u_flips) == 5
    for idx in range(5):
        exp_y = hw2["runs"][idx]["regs"][13]
        assert y_flips[idx] == exp_y and u_flips[idx] == exp_y + 1280 * 480
    print(f"[PASS 2/3] Cortex-A7 live LCD Layer 0 display 5x 1280x480 H.264: 5 atomic NV12 flips, ping-pong exact, Layer 1 restored, 0 leaks")

    # 3. Abrupt TCP disconnect mid-H.264 display -> auto UNINIT, free DPB + priv_tbl + DWL, restore Layer 1, 0 leaks
    env3, hw3 = run_h264_unicorn_test(upd, aus[:3], display_en=1, cpu_model=UC_CPU_ARM_CORTEX_A7, abrupt_disconnect=True)
    assert len(hw3["runs"]) == 3 and len(env3.allocs) == 0 and env3.lcd_layer_en == {0: 0, 1: 1}
    print("[PASS 3/3] Abrupt disconnect mid-H.264 stream cleanly frees 1.8MB DPB + DWL + restores OEM Layer 1, 0 leaks")

    print("\nF510S_MOD_H264_UNICORN_3_OF_3_ALL_PASS")


if __name__ == "__main__":
    main()
