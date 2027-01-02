#!/usr/bin/env python3
"""
Strict Unicorn ARM32 regression suite for F510S V1.19 (v3) RAM Overlay firmware (update_vid10010_v119_overlay.bin).
Enforces UC_PROT_READ | UC_PROT_EXEC on 0x20000000..0x2028CFFF (0 writes allowed),
RW only on 4 KB G_CUTOUT (0x2028D000..0x2028DFFF), and RO on splash region (0x2028E000..0x2029BFFF).
Tests all 20 V1.17-v2 scenarios PLUS V1.19 H.264 probe, RAM overlay loader lifecycle,
memory/guard isolation, and Cortex-A9/Cortex-A7 dual-CPU ISA runtime verification (28 tests total).
"""
import os
import struct
import sys
from unicorn import (
    Uc, UC_ARCH_ARM, UC_MODE_ARM, UC_HOOK_CODE,
    UC_PROT_READ, UC_PROT_WRITE, UC_PROT_EXEC, UC_CTL_CPU_MODEL,
)
from unicorn.arm_const import (
    UC_ARM_REG_R0, UC_ARM_REG_R1, UC_ARM_REG_R2, UC_ARM_REG_R3,
    UC_ARM_REG_R4, UC_ARM_REG_R5, UC_ARM_REG_R6, UC_ARM_REG_R7,
    UC_ARM_REG_R8, UC_ARM_REG_R9, UC_ARM_REG_R10, UC_ARM_REG_R11,
    UC_ARM_REG_SP, UC_ARM_REG_LR, UC_ARM_REG_PC, UC_ARM_REG_CPSR,
    UC_CPU_ARM_CORTEX_A7, UC_CPU_ARM_CORTEX_A9,
)

UPD_BIN = os.path.join(os.path.dirname(os.path.abspath(__file__)), "build", "update_vid10010_v119_overlay.bin")
SMOKE_WMOD = os.path.join(os.path.dirname(os.path.abspath(__file__)), "build", "mod_smoke.wmod")
BASE_VA = 0x20000000
FW_OFF = 0x40000
FW_SIZE = 0x0029C000
HOOK1_VA = 0x2006BFB0
HOOK2_VA = 0x200C0350
HOOK3_VA = 0x201924C4
PATCH_VA = 0x20289000
RX_SIZE = 0x00004000
CTRL_VA = PATCH_VA + RX_SIZE          # 0x2028D000
SPLASH_VA = CTRL_VA + 0x00001000      # 0x2028E000
CTRL_RESTORE_CNT = CTRL_VA + 0x18
CTRL_ALLOW_DISP = CTRL_VA + 0x1C
CTRL_SPLASH_REQ = CTRL_VA + 0x50
CTRL_VIDEO_STATE = CTRL_VA + 0x54
CTRL_LAST_FB = CTRL_VA + 0x58
CTRL_FB_PUSH_SEQ = CTRL_VA + 0x5C

RAM_BASE = 0x22000000
RAM_SIZE = 0x01800000  # 24 MB covers FreeRTOS globals, vbuf0/vbuf1, heap, stack, and 3x2.46MB AWTK FBs
FB0_ADDR = 0x23000000
FB_BYTES = 1280 * 480 * 4
STACK_TOP = 0x22F00000
HEAP_START = 0x22400000

XG10_MAGIC = 0x30314758
MSG_TELEM = 0x01
MSG_VEH   = 0x02
MSG_START = 0x10
MSG_STOP = 0x11
MSG_PING = 0x12
MSG_SET_GATE = 0x14
MSG_CAPTURE_REQ = 0x15
MSG_H264_PROBE_REQ = 0x16
MSG_MOD_ALLOC = 0x18
MSG_MOD_WRITE = 0x19
MSG_MOD_ACTIVATE = 0x1A
MSG_MOD_UNLOAD = 0x1B
MSG_MOD_CALL = 0x1C
MSG_MJPEG = 0x21
MSG_ACK = 0x81
MSG_CAPTURE_DATA = 0x82
MSG_H264_PROBE_DATA = 0x83
MSG_MOD_INFO = 0x84
MSG_MOD_DATA = 0x85
FLAG_WANT_ACK = 0x0004
FLAG_NO_ACK = 0x0008
CAP_FB_CAPTURE = 0x00000080
CAP_H264_PROBE = 0x00000100
CAP_RAM_OVERLAY = 0x00000200
CAPTURE_CHUNK_ROWS = 4
CAPTURE_TOTAL_CHUNKS = 120
CAPTURE_CHUNK_BYTES = CAPTURE_CHUNK_ROWS * 1280 * 4
CAPTURE_FLAG_REFRESHED = 0x0001


def pack_pkt(msg_type: int, seq: int, payload: bytes = b"", flags: int = 0) -> bytes:
    return struct.pack("<IBBHIII", XG10_MAGIC, 1, msg_type, flags, seq, len(payload), 0) + payload


def parse_pkts(buf: bytes):
    out = []
    pos = 0
    while pos + 20 <= len(buf):
        magic, ver, mtype, flags, seq, plen, crc = struct.unpack_from("<IBBHIII", buf, pos)
        assert magic == XG10_MAGIC and ver == 1, f"Bad TX header at {pos}: {buf[pos:pos+20].hex()}"
        assert pos + 20 + plen <= len(buf)
        out.append((mtype, flags, seq, buf[pos + 20 : pos + 20 + plen]))
        pos += 20 + plen
    assert pos == len(buf), f"Trailing TX bytes: {len(buf) - pos}"
    return out


class SimEnv:
    def __init__(self, upd_bytes: bytes, cpu_model=None, real_h264_oem: bool = False):
        self.mu = Uc(UC_ARCH_ARM, UC_MODE_ARM)
        if cpu_model is not None:
            self.mu.ctl_set_cpu_model(cpu_model)
        self.real_h264_oem = real_h264_oem
        # Strict RX on FW code [0x20000000..0x2028BFFF], RW ONLY on 4 KB shared ctrl [0x2028C000..0x2028CFFF],
        # and Strict RO on embedded splash JPEGs [0x2028D000..0x2029AFFF]
        rx_len = CTRL_VA - BASE_VA
        splash_off = SPLASH_VA - BASE_VA
        self.mu.mem_map(BASE_VA, rx_len, UC_PROT_READ | UC_PROT_EXEC)
        self.mu.mem_map(CTRL_VA, 0x00001000, UC_PROT_READ | UC_PROT_WRITE)
        self.mu.mem_map(SPLASH_VA, FW_SIZE - splash_off, UC_PROT_READ)
        self.mu.mem_write(BASE_VA, upd_bytes[FW_OFF : FW_OFF + rx_len])
        self.mu.mem_write(CTRL_VA, upd_bytes[FW_OFF + rx_len : FW_OFF + splash_off])
        self.mu.mem_write(SPLASH_VA, upd_bytes[FW_OFF + splash_off : FW_OFF + FW_SIZE])
        # RWX RAM (matches real AMT630HV100 MMU 0x2006F758: 0x20000000..0x23FFFFFF has XN=0, Domain 0=Manager)
        self.mu.mem_map(RAM_BASE, RAM_SIZE, UC_PROT_READ | UC_PROT_WRITE | UC_PROT_EXEC)
        # SYSCTL MMIO 0x60000000 (4 KB) for read-only 0x60000078 snapshot
        self.mu.mem_map(0x60000000, 0x1000, UC_PROT_READ | UC_PROT_WRITE)
        self.mu.mem_write(0x60000078, struct.pack("<I", 0x00000000))
        # LCD MMIO 0x71000000 (4 KB) with original blending reg 0x7100008C = 0x00001000
        self.mu.mem_map(0x71000000, 0x1000, UC_PROT_READ | UC_PROT_WRITE)
        self.mu.mem_write(0x7100008C, struct.pack("<I", 0x00001000))
        # VDEC Hantro G1 MMIO 0x71200000 (4 KB)
        self.mu.mem_map(0x71200000, 0x1000, UC_PROT_READ | UC_PROT_WRITE)
        # Default simulated VDEC device struct (matches OEM 0x20070D78..0x20070DA0)
        vdec_dev_va = 0x22090000
        self.mu.mem_write(0x2207EA24, struct.pack("<I", vdec_dev_va))
        self.mu.mem_write(vdec_dev_va, struct.pack("<IIIIII", 0x71200000, 0, 1, 1, 0x71200000, 0x200))
        self.set_vdec_regs(
            swreg0=0x67311158,
            swreg50=(3 << 24) | (1 << 28) | 1920,
            swreg54=(1 << 11) | (1 << 10),
            swreg57=(1 << 31) | (1 << 27) | (1 << 15),
        )
        self.fb_push_calls = []
        self.subpage_calls = []
        self.probe_clk_hz = 300_000_000
        self.probe_h264_rc = 0
        self.probe_h264_handles = set()
        self.oem_printf_logs = []
        self.executed_patch_insns = 0

        # Initialize live-matching RAM globals
        self.free_heap = 4171904
        self.min_heap = 3718336
        self.vbuf0_addr = 0x22181080
        self.vbuf1_addr = 0x222AD0C0
        self.mu.mem_write(0x2207EA14, struct.pack("<III", self.min_heap, 2200, 1980))
        self.mu.mem_write(0x22080108, b"\x01")  # anim_done = 1
        self.mu.mem_write(0x2207E874, struct.pack("<IIII", self.vbuf0_addr, 0, self.vbuf1_addr, 0))

        self.ticks = 10000
        self.tick_step = 10
        self.heap_ptr = HEAP_START
        self.allocs = {}
        self.freed_blocks = []
        self.mfc_handles = set()
        self.vbuf_locked = 0
        self.crit_depth = 0
        self.lcd_layer_en = {0: 0, 1: 1}
        self.lcd_pending = {0: 0, 1: 0}
        self.lcd_events = []
        self.dcache_events = []
        self.mfc_calls = []
        self.mfc_force_fail = False
        self.mfc_force_fmt = 0x20001
        self.mfc_out_w = 1280
        self.mfc_out_h = 480
        self.task_entry = None
        self.ncmlog_called = False
        self.rx_queue = bytearray()
        self.rx_script = []  # list of actions triggered on select()
        self.tx_buf = bytearray()
        self.sock_closed = 0
        self.sockopts = []
        self.fd_sets = []
        self.ncm_cfg_calls = 0
        self.fail_win_opt = False
        self.connected = False
        self.select_timeouts = []
        self.recv_asks = []
        self.send_calls = 0
        self.send_stall_after = None
        self.send_max_chunk = None
        self.on_send = None
        self.stop_on_delay = False
        self.delay_calls = []
        self.hook_stubs()

    def set_vdec_regs(self, swreg0: int, swreg50: int, swreg54: int, swreg57: int = 0, swreg100: int = 0):
        self.vdec_swreg0 = swreg0
        self.vdec_swreg50 = swreg50
        self.vdec_swreg54 = swreg54
        self.vdec_swreg57 = swreg57
        self.mu.mem_write(0x71200000, struct.pack("<I", swreg0))
        self.mu.mem_write(0x712000C8, struct.pack("<I", swreg50))
        self.mu.mem_write(0x712000D8, struct.pack("<I", swreg54))
        self.mu.mem_write(0x712000E4, struct.pack("<I", swreg57))
        self.mu.mem_write(0x71200190, struct.pack("<I", swreg100))

    def vbuf_states(self):
        _, s0, _, s1 = struct.unpack("<IIII", bytes(self.mu.mem_read(0x2207E874, 16)))
        return s0, s1

    def set_vbuf_states(self, s0: int, s1: int):
        self.mu.mem_write(0x2207E874, struct.pack("<IIII", self.vbuf0_addr, s0, self.vbuf1_addr, s1))

    def hook_stubs(self):
        stubs = {
            0x2008D020: self._ncmlog_init,
            0x200516C0: self._pvPortMalloc,
            0x20051898: self._vPortFree,
            0x20051A88: self._xPortGetFreeHeapSize,
            0x20051D98: self._xTaskCreate,
            0x200521B8: self._vTaskDelay,
            0x200526AC: self._xTaskGetTickCount,
            0x2005BB74: self._enter_critical,
            0x2005BBC0: self._exit_critical,
            0x2008CB88: self._ncm_cfg_sock,
            0x2008CBF4: self._ncm_connect_host,
            0x200B4BCC: self._fr_socket,
            0x200B4CF8: self._fr_create_set,
            0x200B4D54: self._fr_delete_set,
            0x200B4D70: self._fr_fd_set,
            0x200B4DD8: self._fr_fd_clr,
            0x200B4E40: self._fr_fd_isset,
            0x200B4E94: self._fr_select,
            0x200B54D4: self._fr_close,
            0x200B56D8: self._fr_setsockopt,
            0x200B60F4: self._fr_recv,
            0x200B6400: self._fr_send,
            0x20083A0C: self._dcache_clean,
            0x20085A34: self._dcache_clean_inv,
            0x20241FE4: self._icache_inv_all,
            0x20241FD0: self._bpiall,
            0x200C62C4: self._mfc_jpegdec,
            0x2006CB4C: self._clk_get_rate,
            0x2004FDF8: self._oem_printf,
            0x20083A60: self._dwl_cache_sync,
            0x200633BC: self._lcd_sync,
            0x200634E0: self._lcd_size,
            0x2006355C: self._lcd_fmt,
            0x200635EC: self._lcd_enable,
            0x2006365C: self._lcd_coeff_en,
            0x200636CC: self._lcd_pos,
            0x20063754: self._lcd_yaddr,
            0x200637A8: self._lcd_uaddr,
            0x200637FC: self._lcd_vaddr,
            0x20063850: self._lcd_mult_coef,
            0x20063948: self._lcd_yuv420,
            0x20063A20: self._lcd_vsync,
            0x20063B2C: self._lcd_atomic_flip,
            0x20063BD8: self._lcd_is_flip_done,
            0x200716CC: self._vbuf_lock,
            0x200716E4: self._vbuf_unlock,
            0x200716F8: self._vbuf_get_free,
            0x20071778: self._vbuf_set_display,
            0x2007180C: self._vbuf_release,
            0x20063C14: self._fb_get_base,
            0x2006334C: self._fb_push_ready,
            0x201910F4: self._orig_subpage,
        }
        if not self.real_h264_oem:
            stubs[0x200C64C4] = self._mfc_init
            stubs[0x200C65CC] = self._mfc_uninit
            stubs[0x20136648] = self._h264dec_init
            stubs[0x2013691C] = self._h264dec_release
            stubs[0x201681F0] = self._dwl_read_asic_id
            stubs[0x201687A8] = self._dwl_read_asic_cfg
        self._stubs = stubs

        def on_code(uc, addr, size, ud):
            fn = stubs.get(addr)
            if fn is not None:
                ret = fn(uc)
                if ret is not None:
                    uc.reg_write(UC_ARM_REG_R0, ret & 0xFFFFFFFF)
                uc.reg_write(UC_ARM_REG_PC, uc.reg_read(UC_ARM_REG_LR))

        for addr in stubs:
            self.mu.hook_add(UC_HOOK_CODE, on_code, begin=addr, end=addr)

    def _assert_not_critical(self, api_name: str):
        assert self.crit_depth == 0, f"Blocking/unsafe API {api_name} called inside critical section (depth={self.crit_depth})!"

    def _enter_critical(self, uc):
        self.crit_depth += 1
        return None

    def _exit_critical(self, uc):
        assert self.crit_depth > 0, "Unbalanced vPortExitCritical!"
        self.crit_depth -= 1
        return None

    def _ncmlog_init(self, uc):
        self.ncmlog_called = True
        return 0

    def _pvPortMalloc(self, uc):
        self._assert_not_critical("pvPortMalloc")
        sz = uc.reg_read(UC_ARM_REG_R0)
        ptr = self.heap_ptr
        self.heap_ptr = (self.heap_ptr + sz + 15) & ~15
        self.allocs[ptr] = sz
        self.free_heap -= sz
        return ptr

    def _vPortFree(self, uc):
        self._assert_not_critical("vPortFree")
        ptr = uc.reg_read(UC_ARM_REG_R0)
        assert ptr in self.allocs, f"Invalid/double vPortFree(0x{ptr:08X})"
        sz = self.allocs.pop(ptr)
        self.freed_blocks.append((ptr, ptr + sz))
        self.free_heap += sz
        return 0

    def _xPortGetFreeHeapSize(self, uc):
        return self.free_heap

    def _xTaskCreate(self, uc):
        entry = uc.reg_read(UC_ARM_REG_R0)
        name_ptr = uc.reg_read(UC_ARM_REG_R1)
        stack_w = uc.reg_read(UC_ARM_REG_R2)
        name = bytes(uc.mem_read(name_ptr, 16)).split(b"\x00")[0].decode()
        if not hasattr(self, "tasks"):
            self.tasks = []
        self.tasks.append((entry, name, stack_w))
        if self.task_entry is None:
            self.task_entry = (entry, name, stack_w)
        return 1

    def _vTaskDelay(self, uc):
        self._assert_not_critical("vTaskDelay")
        d = uc.reg_read(UC_ARM_REG_R0)
        self.delay_calls.append(d)
        self.ticks += d
        # Only stop simulation on the reconnect backoff delay (1000-2000ms), not startup stagger before connect or 40ms drain!
        if self.stop_on_delay and d >= 1000 and getattr(self, "connected", False):
            uc.emu_stop()
        return 0

    def _xTaskGetTickCount(self, uc):
        return self.ticks

    def _ncm_cfg_sock(self, uc):
        self.ncm_cfg_calls += 1
        return 0

    def _ncm_connect_host(self, uc):
        self._assert_not_critical("ncm_connect_host")
        port = uc.reg_read(UC_ARM_REG_R1)
        exp = getattr(self, "expected_port", 10010)
        assert port == exp, f"Wrong port {port} (expected {exp})"
        self.connected = True
        return 0

    def _fr_socket(self, uc):
        return 0x22010000

    def _fr_create_set(self, uc):
        return 0x22020000

    def _fr_delete_set(self, uc):
        return 0

    def _fr_fd_set(self, uc):
        sock = uc.reg_read(UC_ARM_REG_R0)
        fdset = uc.reg_read(UC_ARM_REG_R1)
        bits = uc.reg_read(UC_ARM_REG_R2)
        self.fd_sets.append((sock, fdset, bits))
        return 0

    def _fr_fd_clr(self, uc):
        return 0

    def _fr_fd_isset(self, uc):
        return self._last_ev_bits

    def _fr_select(self, uc):
        self._assert_not_critical("FreeRTOS_select")
        timeout = uc.reg_read(UC_ARM_REG_R1)
        self.select_timeouts.append(timeout)
        self.ticks += self.tick_step
        if len(self.rx_queue) > 0:
            self._last_ev_bits = 0x01  # FR_EV_READ
            return 1
        while self.rx_script:
            act = self.rx_script[0]
            if act[0] == "push":
                self.rx_script.pop(0)
                self.rx_queue.extend(act[1])
                break
            elif act[0] == "tick":
                self.rx_script.pop(0)
                self.ticks += act[1]
                continue
            elif act[0] == "vsync_isr":
                self.rx_script.pop(0)
                self.lcd_pending[0] = 0
                self.lcd_pending[1] = 0
                continue
            elif act[0] == "set_vbuf":
                self.rx_script.pop(0)
                self.set_vbuf_states(act[1], act[2])
                continue
            elif act[0] == "mfc_dim":
                self.rx_script.pop(0)
                self.mfc_out_w, self.mfc_out_h = act[1], act[2]
                continue
            elif act[0] == "set_allow":
                self.rx_script.pop(0)
                self.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", act[1]))
                continue
            elif act[0] == "mem_write":
                self.rx_script.pop(0)
                self.mu.mem_write(act[1], act[2])
                continue
            elif act[0] == "mfc_fail":
                self.rx_script.pop(0)
                self.mfc_force_fail = act[1]
                continue
            elif act[0] == "disconnect":
                self.rx_script.pop(0)
                self._last_ev_bits = 0x04  # FR_EV_EXCEPT
                return 1
            elif act[0] == "check":
                self.rx_script.pop(0)
                act[1](self)
                if len(self.rx_queue) > 0:
                    break
                continue
            elif act[0] == "idle":
                if act[1] > 1:
                    self.rx_script[0] = ("idle", act[1] - 1)
                else:
                    self.rx_script.pop(0)
                self._last_ev_bits = 0
                return 0
        if len(self.rx_queue) > 0:
            self._last_ev_bits = 0x01  # FR_EV_READ
            return 1
        self._last_ev_bits = 0
        return 0

    def _fr_close(self, uc):
        self.sock_closed += 1
        return 0

    def _fr_setsockopt(self, uc):
        sock = uc.reg_read(UC_ARM_REG_R0)
        level = uc.reg_read(UC_ARM_REG_R1)
        opt = uc.reg_read(UC_ARM_REG_R2)
        val_ptr = uc.reg_read(UC_ARM_REG_R3)
        val_len = struct.unpack("<I", bytes(uc.mem_read(uc.reg_read(UC_ARM_REG_SP), 4)))[0]
        if opt == 13:
            # FreeRTOS+TCP opt 13 (FREERTOS_SO_WIN_PROPERTIES) MUST be called BEFORE connect!
            assert not self.connected, "FR_SO_WIN_PROPERTIES called AFTER connect (would fail on real FW)!"
            assert val_len == 16, f"Bad FR_SO_WIN_PROPERTIES len={val_len}"
            val = struct.unpack("<iiii", bytes(uc.mem_read(val_ptr, 16)))
            self.sockopts.append((sock, level, opt, val))
            if self.fail_win_opt:
                return -22  # -pdFREERTOS_EINVAL
            return 0
        val = struct.unpack("<I", bytes(uc.mem_read(val_ptr, 4)))[0] if val_len == 4 else None
        self.sockopts.append((sock, level, opt, val))
        return 0

    def _fr_recv(self, uc):
        self._assert_not_critical("FreeRTOS_recv")
        dst = uc.reg_read(UC_ARM_REG_R1)
        ask = uc.reg_read(UC_ARM_REG_R2)
        self.recv_asks.append(ask)
        if len(self.rx_queue) == 0:
            return -1
        take = min(ask, len(self.rx_queue))
        # Verify dst write range [dst, dst + take) does NOT overlap any freed heap block (UAF guard)
        for f_start, f_end in self.freed_blocks:
            if dst < f_end and (dst + take) > f_start:
                raise AssertionError(
                    f"UAF in fr_recv: write [0x{dst:08X}, 0x{dst + take:08X}) overlaps freed block [0x{f_start:08X}, 0x{f_end:08X})"
                )
        chunk = bytes(self.rx_queue[:take])
        del self.rx_queue[:take]
        uc.mem_write(dst, chunk)
        return take

    def _fr_send(self, uc):
        self._assert_not_critical("FreeRTOS_send")
        src = uc.reg_read(UC_ARM_REG_R1)
        n = uc.reg_read(UC_ARM_REG_R2)
        raw = bytes(uc.mem_read(src, n))
        if self.on_send is not None:
            res = self.on_send(self, raw)
            if res is not None:
                if res > 0:
                    self.tx_buf.extend(raw[:res])
                return res & 0xFFFFFFFF
        if self.send_stall_after is not None and self.send_calls >= self.send_stall_after:
            self.ticks += 100
            return 0
        self.send_calls += 1
        take = min(n, self.send_max_chunk) if self.send_max_chunk else n
        self.tx_buf.extend(raw[:take])
        return take

    def _dcache_clean(self, uc):
        s = uc.reg_read(UC_ARM_REG_R0)
        e = uc.reg_read(UC_ARM_REG_R1)
        assert s % 64 == 0, f"Buffer not 64B aligned: 0x{s:08X}"
        assert e > s
        self.dcache_events.append((s, e))
        return 0

    def _dcache_clean_inv(self, uc):
        s = uc.reg_read(UC_ARM_REG_R0)
        e = uc.reg_read(UC_ARM_REG_R1)
        assert e > s
        self.dcache_events.append(("clean_inv", s, e))
        return 0

    def _icache_inv_all(self, uc):
        self.icache_inv_calls = getattr(self, "icache_inv_calls", 0) + 1
        return 0

    def _bpiall(self, uc):
        self.bpiall_calls = getattr(self, "bpiall_calls", 0) + 1
        return 0

    def _mfc_init(self, uc):
        self._assert_not_critical("mfc_init")
        fmt = uc.reg_read(UC_ARM_REG_R0)
        assert fmt in (0x6E, 0x68, 0x168), f"Unexpected mfc_init fmt=0x{fmt:X}"
        if fmt in (0x68, 0x168):
            if self.probe_h264_rc != 0:
                return 0
            # Simulate realistic H264DecInit heap footprint (9184 + 36 + 16 = 9236 B)
            sz = 9236
            ptr = self.heap_ptr
            self.heap_ptr = (self.heap_ptr + sz + 15) & ~15
            self.allocs[ptr] = sz
            self.free_heap -= sz
            self.mfc_handles.add(ptr)
            return ptr
        h = 0x22030000 + len(self.mfc_handles) * 16
        self.mfc_handles.add(h)
        return h

    def _mfc_uninit(self, uc):
        self._assert_not_critical("mfc_uninit")
        h = uc.reg_read(UC_ARM_REG_R0)
        assert h in self.mfc_handles
        self.mfc_handles.remove(h)
        if h in self.allocs:
            sz = self.allocs.pop(h)
            self.freed_blocks.append((h, h + sz))
            self.free_heap += sz
        return 0

    def _clk_get_rate(self, uc):
        clk_id = uc.reg_read(UC_ARM_REG_R0)
        assert clk_id == 23, f"Unexpected clk_id={clk_id}"
        return self.probe_clk_hz

    def _oem_printf(self, uc):
        fmt_ptr = uc.reg_read(UC_ARM_REG_R0)
        try:
            s = bytes(uc.mem_read(fmt_ptr, 64)).split(b"\x00")[0].decode("ascii", "replace")
        except Exception:
            s = f"<0x{fmt_ptr:08X}>"
        self.oem_printf_logs.append(s)
        return 0

    def _dwl_cache_sync(self, uc):
        return 0

    def _dwl_read_asic_id(self, uc):
        return self.vdec_swreg0

    def _dwl_read_asic_cfg(self, uc):
        cfg_ptr = uc.reg_read(UC_ARM_REG_R0)
        w = (self.vdec_swreg50 & 0x7FF) + ((self.vdec_swreg54 >> 3) & 0x1800)
        h264_sup = (self.vdec_swreg50 >> 24) & 0x3
        jpeg_sup = (self.vdec_swreg50 >> 28) & 0x1
        if jpeg_sup and ((self.vdec_swreg50 >> 22) & 0x1):
            jpeg_sup = 2
        mpeg4_sup = (self.vdec_swreg50 >> 26) & 0x3
        ref_buf = (self.vdec_swreg50 >> 20) & 0x1
        tiled = (self.vdec_swreg54 >> 17) & 0x3
        ec = (self.vdec_swreg54 >> 12) & 0x3
        stride = (self.vdec_swreg54 >> 11) & 0x1
        field_dpb = (self.vdec_swreg54 >> 10) & 0x1
        buf = bytearray(96)
        struct.pack_into("<I", buf, 0x00, w)
        struct.pack_into("<I", buf, 0x08, h264_sup)
        struct.pack_into("<I", buf, 0x0C, jpeg_sup)
        struct.pack_into("<I", buf, 0x10, mpeg4_sup)
        struct.pack_into("<I", buf, 0x2C, ref_buf)
        struct.pack_into("<I", buf, 0x30, tiled)
        struct.pack_into("<I", buf, 0x54, ec)
        struct.pack_into("<I", buf, 0x58, stride)
        struct.pack_into("<I", buf, 0x5C, field_dpb)
        uc.mem_write(cfg_ptr, bytes(buf))
        return 0

    def _h264dec_init(self, uc):
        self._assert_not_critical("H264DecInit")
        inst_ptr = uc.reg_read(UC_ARM_REG_R0)
        no_reorder = uc.reg_read(UC_ARM_REG_R1)
        freeze_conc = uc.reg_read(UC_ARM_REG_R2)
        smooth = uc.reg_read(UC_ARM_REG_R3)
        assert no_reorder == 1 and freeze_conc == 0 and smooth == 1
        if self.probe_h264_rc == 0:
            h = 0x22040000 + len(self.probe_h264_handles) * 16
            self.probe_h264_handles.add(h)
            uc.mem_write(inst_ptr, struct.pack("<I", h))
            return 0
        uc.mem_write(inst_ptr, struct.pack("<I", 0))
        return self.probe_h264_rc & 0xFFFFFFFF

    def _h264dec_release(self, uc):
        self._assert_not_critical("H264DecRelease")
        h = uc.reg_read(UC_ARM_REG_R0)
        assert h in self.probe_h264_handles, f"Invalid H264DecRelease(0x{h:08X})"
        self.probe_h264_handles.remove(h)
        return 0

    def _mfc_jpegdec(self, uc):
        self._assert_not_critical("mfc_jpegdec")
        hp = uc.reg_read(UC_ARM_REG_R0)
        mfc_h, jpg_a, jpg_sz, y_in = struct.unpack("<IIII", bytes(uc.mem_read(hp, 16)))
        assert mfc_h in self.mfc_handles
        assert jpg_a % 64 == 0
        assert y_in in (self.vbuf0_addr, self.vbuf1_addr)
        # Verify dcache_clean was just called on [jpg_a, jpg_a + jpg_sz]
        assert self.dcache_events and self.dcache_events[-1] == (jpg_a, jpg_a + jpg_sz)
        self.mfc_calls.append((jpg_a, jpg_sz, y_in))
        if self.mfc_force_fail:
            return -1
        # Simulate Hantro G1 filling output fields (exact offsets verified from 0x200C6404..0x200C64A0)
        y_out = y_in + 0x10000000
        uv_out = y_out + self.mfc_out_w * self.mfc_out_h
        uc.mem_write(hp + 0x0C, struct.pack("<III", y_out, uv_out, 0))
        uc.mem_write(hp + 0x1C, struct.pack("<HHHHI", self.mfc_out_w, self.mfc_out_h, self.mfc_out_w, self.mfc_out_h, self.mfc_force_fmt))
        return 0

    def _lcd_sync(self, uc):
        assert self.crit_depth > 0, "FN_LCD_SET_SYNC called OUTSIDE critical section (0x71000090 RMW race with LCD ISR)!"
        self.lcd_events.append(("sync", uc.reg_read(UC_ARM_REG_R0)))
        return 0

    def _lcd_size(self, uc):
        self.lcd_events.append(("size", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1), uc.reg_read(UC_ARM_REG_R2)))
        return 0

    def _lcd_fmt(self, uc):
        self.lcd_events.append(("fmt", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_enable(self, uc):
        l = uc.reg_read(UC_ARM_REG_R0)
        e = uc.reg_read(UC_ARM_REG_R1)
        self.lcd_layer_en[l] = e
        self.lcd_events.append(("en", l, e))
        return 0

    def _lcd_coeff_en(self, uc):
        self.lcd_events.append(("coeff_en", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_mult_coef(self, uc):
        self.lcd_events.append(("mult_coef", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_pos(self, uc):
        self.lcd_events.append(("pos", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1), uc.reg_read(UC_ARM_REG_R2)))
        return 0

    def _lcd_yaddr(self, uc):
        self.lcd_events.append(("yaddr", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_uaddr(self, uc):
        self.lcd_events.append(("uaddr", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_vaddr(self, uc):
        self.lcd_events.append(("vaddr", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_yuv420(self, uc):
        self.lcd_events.append(("yuv420", uc.reg_read(UC_ARM_REG_R0), uc.reg_read(UC_ARM_REG_R1)))
        return 0

    def _lcd_vsync(self, uc):
        self._assert_not_critical("FN_LCD_WAIT_VSYNC")
        self.lcd_pending[0] = 0
        self.lcd_pending[1] = 0
        self.lcd_events.append(("vsync",))
        return 0

    def _lcd_atomic_flip(self, uc):
        # OEM 0x20063B2C enters critical section internally, sets POS/SIZE/FMT/Y/U/V/SYNC(layer) + pending=1, exits
        self._assert_not_critical("FN_LCD_ATOMIC_FLIP")
        layer = uc.reg_read(UC_ARM_REG_R0) & 0xFF
        cfg_ptr = uc.reg_read(UC_ARM_REG_R1)
        x, y, w, h, fmt, y_addr, u_addr, v_addr = struct.unpack("<iiIIIIII", bytes(uc.mem_read(cfg_ptr, 32)))
        assert layer in (0, 1)
        self.lcd_events.append(("pos", layer, x, y))
        self.lcd_events.append(("size", layer, w, h))
        self.lcd_events.append(("fmt", layer, fmt))
        self.lcd_events.append(("yaddr", layer, y_addr))
        self.lcd_events.append(("uaddr", layer, u_addr))
        self.lcd_events.append(("vaddr", layer, v_addr))
        self.lcd_events.append(("sync", layer))
        self.lcd_events.append(("atomic_flip", layer, x, y, w, h, fmt, y_addr))
        self.lcd_pending[layer] = 1
        return 0

    def _lcd_is_flip_done(self, uc):
        # OEM 0x20063BD8 enters critical section internally, returns 1 iff g_lcd_pending[layer] == 0
        self._assert_not_critical("FN_LCD_IS_FLIP_DONE")
        layer = uc.reg_read(UC_ARM_REG_R0) & 0xFF
        done = 1 if self.lcd_pending.get(layer, 0) == 0 else 0
        self.lcd_events.append(("is_flip_done", layer, done))
        return done

    def _vbuf_lock(self, uc):
        self._assert_not_critical("vbuf_lock")
        self.vbuf_locked += 1
        return 1

    def _vbuf_unlock(self, uc):
        assert self.vbuf_locked > 0, "Unbalanced vbuf_unlock"
        self.vbuf_locked -= 1
        return 0

    def _vbuf_get_free(self, uc):
        s0, s1 = self.vbuf_states()
        if s0 == 0:
            self.set_vbuf_states(1, s1)
            return self.vbuf0_addr
        if s1 == 0:
            self.set_vbuf_states(s0, 1)
            return self.vbuf1_addr
        raise AssertionError("video_buf_get_free called when BOTH buffers busy (would trigger configASSERT)!")

    def _vbuf_set_display(self, uc):
        addr = uc.reg_read(UC_ARM_REG_R0)
        s0, s1 = self.vbuf_states()
        if addr == self.vbuf0_addr:
            if s1 == 2:
                s1 = 0
            s0 = 2
        elif addr == self.vbuf1_addr:
            if s0 == 2:
                s0 = 0
            s1 = 2
        else:
            raise AssertionError(f"Bad vbuf_set_display addr: 0x{addr:08X}")
        self.set_vbuf_states(s0, s1)
        return 0

    def _vbuf_release(self, uc):
        addr = uc.reg_read(UC_ARM_REG_R0)
        s0, s1 = self.vbuf_states()
        if addr == self.vbuf0_addr:
            s0 = 0
        elif addr == self.vbuf1_addr:
            s1 = 0
        else:
            raise AssertionError(f"Bad vbuf_release addr: 0x{addr:08X}")
        self.set_vbuf_states(s0, s1)
        return 0

    def _fb_get_base(self, uc):
        return FB0_ADDR

    def _fb_push_ready(self, uc):
        self.fb_push_calls.append(uc.reg_read(UC_ARM_REG_R0))
        return 0

    def _orig_subpage(self, uc):
        self.subpage_calls.append((
            uc.reg_read(UC_ARM_REG_R0),
            uc.reg_read(UC_ARM_REG_R1),
            uc.reg_read(UC_ARM_REG_R2),
        ))
        return 0


def run_task_scenario(
    upd,
    script,
    allow_init=1,
    fail_win_opt=False,
    cpu_model=None,
    real_h264_oem=False,
    vdec_regs=None,
    trace_arm_isa=False,
    anim_done=1,
    probe_h264_rc=0,
):
    env = SimEnv(upd, cpu_model=cpu_model, real_h264_oem=real_h264_oem)
    env.fail_win_opt = fail_win_opt
    env.probe_h264_rc = probe_h264_rc
    if anim_done != 1:
        env.mu.mem_write(0x22080108, bytes([anim_done]))
    if vdec_regs is not None:
        env.set_vdec_regs(*vdec_regs)
    if trace_arm_isa:
        def on_patch_insn(uc, addr, size, ud):
            cpsr = uc.reg_read(UC_ARM_REG_CPSR)
            assert (cpsr & 0x20) == 0, f"Thumb mode (CPSR.T=1) entered at 0x{addr:08X}!"
            assert size == 4 and (addr & 3) == 0, f"Non-ARM32 insn at 0x{addr:08X} (size={size})"
            env.executed_patch_insns += 1
        env.mu.hook_add(UC_HOOK_CODE, on_patch_insn, begin=PATCH_VA, end=CTRL_VA - 1)
        env.mu.hook_add(UC_HOOK_CODE, on_patch_insn, begin=HEAP_START, end=STACK_TOP - 1)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env.mu.emu_start(HOOK1_VA, 0x2006BFB4)
    assert env.task_entry is not None
    # Verify boot default allow_disp is ALWAYS 0!
    assert struct.unpack("<I", bytes(env.mu.mem_read(CTRL_ALLOW_DISP, 4)))[0] == 0
    if allow_init:
        env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", allow_init))
    entry_va = env.task_entry[0]

    env.rx_script = list(script)
    env.stop_on_delay = True
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x4000)
    env.mu.reg_write(UC_ARM_REG_R0, 0)
    env.mu.emu_start(entry_va, 0, count=50_000_000)
    assert env.crit_depth == 0, f"Leaked critical section depth={env.crit_depth}"
    return env


def main():
    upd = open(UPD_BIN, "rb").read()

    # Test 1: Caller context at 0x2006BFB0 preserves callee-saved regs + calls ncmlog_init + spawns vid10010
    env = SimEnv(upd)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    for r, v in [(UC_ARM_REG_R4, 0x11111111), (UC_ARM_REG_R5, 0x22222222),
                 (UC_ARM_REG_R6, 0x33333333), (UC_ARM_REG_R7, 0x44444444),
                 (UC_ARM_REG_R8, 0x55555555), (UC_ARM_REG_R9, 0x66666666),
                 (UC_ARM_REG_R10, 0x77777777), (UC_ARM_REG_R11, 0x88888888)]:
        env.mu.reg_write(r, v)
    env.mu.emu_start(HOOK1_VA, HOOK1_VA + 4)
    assert env.ncmlog_called
    assert env.mu.reg_read(UC_ARM_REG_R0) == 0
    assert env.task_entry[1] == "vid10010" and env.task_entry[2] == 4096
    assert len(env.tasks) == 2 and env.tasks[1][1] == "veh10011" and env.tasks[1][2] == 1024
    assert env.mu.reg_read(UC_ARM_REG_R4) == 0x11111111 and env.mu.reg_read(UC_ARM_REG_R11) == 0x88888888
    print("[PASS 1/20] Hook1 caller context, return value, pure-RX & dual-task creation (vid10010 + veh10011)")

    # Test 2: Full happy-path MJPEG streaming + ping-pong + anti-black-screen + STOP restore
    fake_jpg1 = b"\xFF\xD8\xFF\xE0" + b"\x11" * 4096 + b"\xFF\xD9"
    fake_jpg2 = b"\xFF\xD8\xFF\xE0" + b"\x22" * 2048 + b"\xFF\xD9"
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 1)),
        ("push", pack_pkt(MSG_MJPEG, 2, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("push", pack_pkt(MSG_MJPEG, 3, fake_jpg2, flags=0)),  # fast path, no ACK
        ("push", pack_pkt(MSG_PING, 4)),
        ("push", pack_pkt(MSG_STOP, 5)),
        ("disconnect",),
    ])
    pkts = parse_pkts(bytes(env.tx_buf))
    assert [p[0] for p in pkts] == [MSG_TELEM, MSG_ACK, MSG_ACK, MSG_ACK, MSG_ACK], [p[0] for p in pkts]
    assert pkts[1][3][:2] == bytes([MSG_START, 0])
    assert pkts[2][3][:2] == bytes([MSG_MJPEG, 0]) and pkts[2][2] == 2
    assert pkts[3][3][:2] == bytes([MSG_PING, 0])
    assert pkts[4][3][:2] == bytes([MSG_STOP, 0])
    assert len(env.mfc_calls) == 2
    assert env.mfc_calls[0][2] == env.vbuf0_addr and env.mfc_calls[1][2] == env.vbuf1_addr
    en_seq = [e for e in env.lcd_events if e[0] == "en"]
    assert en_seq == [("en", 0, 1), ("en", 1, 0), ("en", 0, 0), ("en", 1, 1)], en_seq
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and env.vbuf_locked == 0
    assert len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 2/20] Full MJPEG lifecycle (ping-pong vbuf0/vbuf1, LCD layer 0/1 toggle, 0 leaks)")

    # Test 3: Bad JPEG SOI + MFC decode fail + Both vbuf busy guard (no configASSERT!)
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 10)),
        ("push", pack_pkt(MSG_MJPEG, 11, b"\x00\x00" + b"\xAA" * 64, flags=FLAG_WANT_ACK)),
        ("mfc_fail", True),
        ("push", pack_pkt(MSG_MJPEG, 12, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("mfc_fail", False),
        ("set_vbuf", 1, 2),  # both slots busy!
        ("push", pack_pkt(MSG_MJPEG, 13, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("set_vbuf", 0, 0),
        ("push", pack_pkt(MSG_STOP, 14)),
        ("disconnect",),
    ])
    pkts = parse_pkts(bytes(env.tx_buf))
    errs = [(p[2], p[3][0], p[3][1]) for p in pkts if p[0] == MSG_ACK]
    assert errs == [
        (10, MSG_START, 0),
        (11, MSG_MJPEG, 7),  # ERR_BAD_FRAME
        (12, MSG_MJPEG, 8),  # ERR_DECODE_FAIL
        (13, MSG_MJPEG, 9),  # ERR_VBUF_BUSY (caught BEFORE video_buf_get_free!)
        (14, MSG_STOP, 0),
    ], errs
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_locked == 0 and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 3/20] Bad SOI, MFC error, and dual-vbuf-busy assert guard (layer 0 never flashed)")

    # Test 4: 3-second Watchdog auto-restores original cluster layer 1 without STOP_SESSION
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 20)),
        ("push", pack_pkt(MSG_MJPEG, 21, fake_jpg1)),
        ("tick", 3100),
        ("idle", 2),
        ("disconnect",),
    ])
    en_seq = [e for e in env.lcd_events if e[0] == "en"]
    assert en_seq == [("en", 0, 1), ("en", 1, 0), ("en", 0, 0), ("en", 1, 1)], en_seq
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 4/20] 3-second watchdog auto-restores original cluster & frees all resources")

    # Test 5: Sudden TCP disconnect mid-stream immediately restores original cluster layer 1
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 30)),
        ("push", pack_pkt(MSG_MJPEG, 31, fake_jpg1)),
        ("disconnect",),
    ])
    en_seq = [e for e in env.lcd_events if e[0] == "en"]
    assert en_seq == [("en", 0, 1), ("en", 1, 0), ("en", 0, 0), ("en", 1, 1)], en_seq
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 5/20] Sudden TCP disconnect auto-restores layer 1 & zero leaks")

    # Test 6: Mid-frame stall watchdog aborts cleanly (no UAF on freed jpg_buf!)
    partial_hdr = struct.pack("<IBBHIII", XG10_MAGIC, 1, MSG_MJPEG, 0, 40, 10000, 0)
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 39)),
        ("push", partial_hdr + b"\xFF\xD8" + b"\x55" * 100),
        ("tick", 3100),
        ("idle", 1),
    ])
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    assert env.sock_closed == 1
    print("[PASS 6/20] Mid-frame stall watchdog aborts cleanly with zero UAF & clean reconnect")

    # Test 7: PiP partial window (320, 48, 640x384), keep_layer1=1, 0x7100008C override & restore, OOB guard
    pip_cfg = struct.pack("<HHBBBBI", 320, 48, 1, 0, 0, 1, 0x00000000)
    env = run_task_scenario(upd, [
        ("mfc_dim", 640, 384),
        ("push", pack_pkt(MSG_START, 50, pip_cfg)),
        ("push", pack_pkt(MSG_MJPEG, 51, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("mfc_dim", 1280, 480),
        ("push", pack_pkt(MSG_MJPEG, 52, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("push", pack_pkt(MSG_STOP, 53)),
        ("disconnect",),
    ])
    pkts = parse_pkts(bytes(env.tx_buf))
    errs = [(p[2], p[3][0], p[3][1]) for p in pkts if p[0] == MSG_ACK]
    assert errs == [
        (50, MSG_START, 0),
        (51, MSG_MJPEG, 0),
        (52, MSG_MJPEG, 8),  # ERR_DECODE_FAIL (OOB window blocked!)
        (53, MSG_STOP, 0),
    ], errs
    assert ("pos", 0, 320, 48) in env.lcd_events
    assert ("size", 0, 640, 384) in env.lcd_events
    en_seq = [e for e in env.lcd_events if e[0] == "en"]
    assert en_seq == [("en", 0, 1), ("en", 1, 1), ("en", 0, 0), ("en", 1, 1)], en_seq
    final_blend = struct.unpack("<I", bytes(env.mu.mem_read(0x7100008C, 4)))[0]
    assert final_blend == 0x00001000, f"Blend reg not restored: 0x{final_blend:08X}"
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 7/20] PiP window (320,48,640x384), keep_layer1=1, 0x7100008C restore, OOB guard")

    # Test 8: Hook2 (0x200C0350 fb_push_ready) rect cutout & luma-key HUD + RGB preservation
    env = SimEnv(upd)
    fb_node = 0x22040000
    env.mu.mem_write(fb_node + 8, struct.pack("<I", FB0_ADDR))
    p_out = FB0_ADDR + (10 * 1280 + 10) * 4
    p_in1 = FB0_ADDR + (100 * 1280 + 400) * 4
    p_in2 = FB0_ADDR + (100 * 1280 + 401) * 4
    env.mu.mem_write(p_out, struct.pack("<I", 0xFF112233))
    env.mu.mem_write(p_in1, struct.pack("<I", 0xFF05080A))
    env.mu.mem_write(p_in2, struct.pack("<I", 0xFFEEEEEE))
    env.mu.mem_write(CTRL_VA, struct.pack("<IIIIII", 1, 320, 48, 640, 384, 24))
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_R0, fb_node)
    env.mu.emu_start(HOOK2_VA, HOOK2_VA + 4, count=5_000_000)
    assert env.fb_push_calls == [fb_node]
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_out, 4)))[0] == 0xFF112233
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_in1, 4)))[0] == 0x0005080A
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_in2, 4)))[0] == 0x00EEEEEE

    env.mu.mem_write(p_out, struct.pack("<I", 0xFF112233))
    env.mu.mem_write(p_in1, struct.pack("<I", 0xFF05080A))
    env.mu.mem_write(p_in2, struct.pack("<I", 0xFFEEEEEE))
    env.mu.mem_write(CTRL_VA, struct.pack("<IIIIII", 2, 0, 0, 1280, 480, 24))
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_R0, fb_node)
    env.mu.emu_start(HOOK2_VA, HOOK2_VA + 4, count=20_000_000)
    assert env.fb_push_calls == [fb_node, fb_node]
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_out, 4)))[0] == 0xFF112233
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_in1, 4)))[0] == 0x0005080A
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_in2, 4)))[0] == 0xFFEEEEEE
    print("[PASS 8/20] Hook2 (0x200C0350) rect cutout & full-screen luma-key HUD + RGB preservation")

    # Test 9: Race-free restore_cnt + luma-key thresh=140 (>64) accepted
    lk_cfg = struct.pack("<HHBBBBI", 0, 0, 2, 0, 140, 0, 0)
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 60, lk_cfg)),
        ("push", pack_pkt(MSG_MJPEG, 61, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("push", pack_pkt(MSG_STOP, 62)),
        ("disconnect",),
    ])
    pkts = parse_pkts(bytes(env.tx_buf))
    errs = [(p[2], p[3][0], p[3][1]) for p in pkts if p[0] == MSG_ACK]
    assert errs == [(60, MSG_START, 0), (61, MSG_MJPEG, 0), (62, MSG_STOP, 0)], errs
    assert 40 in env.delay_calls, f"Missing 40ms stop drain delay: {env.delay_calls}"
    rcnt = struct.unpack("<I", bytes(env.mu.mem_read(CTRL_RESTORE_CNT, 4)))[0]
    assert rcnt == 4, f"Expected restore_cnt=4, got {rcnt}"
    fb_node = 0x22040000
    env.mu.mem_write(fb_node + 8, struct.pack("<I", FB0_ADDR))
    p_stale = FB0_ADDR + (50 * 1280 + 50) * 4
    env.mu.mem_write(p_stale, struct.pack("<I", 0x00123456))
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_R0, fb_node)
    env.mu.emu_start(HOOK2_VA, HOOK2_VA + 4, count=20_000_000)
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_stale, 4)))[0] == 0xFF123456
    assert struct.unpack("<I", bytes(env.mu.mem_read(CTRL_RESTORE_CNT, 4)))[0] == 3
    print("[PASS 9/20] Luma-key thresh=140 (>64) + race-free restore_cnt in-flight alpha recovery")

    # Test 10: Steering-wheel 5-page burst toggle (Hook3 @ 0x201924C4) + live display gate
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 70)),
        ("disconnect",),
    ], allow_init=0)
    pkts = parse_pkts(bytes(env.tx_buf))
    assert [p[3][:2] for p in pkts if p[0] == MSG_ACK] == [bytes([MSG_START, 10])]

    env = SimEnv(upd)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.emu_start(HOOK1_VA, HOOK1_VA + 4)
    prev_st, cur_st, wid = 0x22050000, 0x22050100, 0x22050200

    def trigger_page(pg, dt_ms):
        env.ticks += dt_ms
        env.mu.mem_write(cur_st + 0x40, struct.pack("<I", (pg & 0xF) << 1))
        env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
        env.mu.reg_write(UC_ARM_REG_R0, prev_st)
        env.mu.reg_write(UC_ARM_REG_R1, cur_st)
        env.mu.reg_write(UC_ARM_REG_R2, wid)
        env.mu.emu_start(HOOK3_VA, HOOK3_VA + 4)
        return struct.unpack("<I", bytes(env.mu.mem_read(CTRL_ALLOW_DISP, 4)))[0]

    assert trigger_page(0, 100) == 0
    for p in (1, 2, 4, 5, 0):
        assert trigger_page(p, 650) == 0
    assert trigger_page(1, 3000) == 0
    for p in (0, 1, 0, 1, 0):
        assert trigger_page(p, 200) == 0
    assert trigger_page(1, 1500) == 0
    assert trigger_page(2, 350) == 0
    assert trigger_page(4, 350) == 0
    assert trigger_page(5, 350) == 0
    assert trigger_page(0, 350) == 1
    assert struct.unpack("<I", bytes(env.mu.mem_read(CTRL_SPLASH_REQ, 4)))[0] == 0
    assert env.subpage_calls[-1] == (prev_st, cur_st, wid)
    assert trigger_page(1, 200) == 1
    assert trigger_page(2, 900) == 1
    assert trigger_page(4, 300) == 1
    assert trigger_page(5, 300) == 1
    assert trigger_page(0, 300) == 1
    assert trigger_page(1, 300) == 0

    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 80)),
        ("push", pack_pkt(MSG_MJPEG, 81, fake_jpg1)),
        ("set_allow", 0),
        ("idle", 2),
        ("disconnect",),
    ], allow_init=1)
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 10/20] Sliding 2.5s 5-page gate (0->1->2->4->5->0, >2.5s reject, 1s cooldown, live cutoff)")

    # Test 11: Isolated read-only veh10011 task on TCP 10011 (168B OEM vehicle snapshot)
    env = SimEnv(upd)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env.mu.emu_start(HOOK1_VA, 0x2006BFB4)
    veh_entry = env.tasks[1][0]
    p10 = bytearray(112)
    struct.pack_into("<I", p10, 0x14, 12345)
    struct.pack_into("<I", p10, 0x18, 456)
    struct.pack_into("<H", p10, 0x1C, 88)
    p10[0x2A] = 76
    p10[0x3C] = ord("D")
    p11 = bytearray(56)
    p11[4], p11[8], p11[9] = 1, 22, 30
    env.mu.mem_write(0x2207DF78, bytes(p10))
    env.mu.mem_write(0x2207E4AC, bytes(p11))

    p10_spd95 = bytearray(p10)
    struct.pack_into("<H", p10_spd95, 0x1C, 95)

    env.expected_port = 10011
    env.tick_step = 33
    env.rx_script = [
        ("idle", 3),
        ("mem_write", 0x2207DF78, bytes(p10_spd95)),
        ("idle", 2),
        ("tick", 1000),
        ("idle", 1),
        ("disconnect",),
    ]
    env.stop_on_delay = True
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x8000)
    env.mu.reg_write(UC_ARM_REG_R0, 0)
    env.mu.emu_start(veh_entry, 0, count=20_000_000)
    vpkts = parse_pkts(bytes(env.tx_buf))
    assert len(vpkts) == 3, f"Expected 3 vehicle packets (init + delta + heartbeat), got {len(vpkts)}"
    assert all(p[0] == MSG_VEH and len(p[3]) == 184 for p in vpkts)
    fl0, l10, l11 = struct.unpack_from("<BHH", vpkts[0][3], 11)
    assert (fl0, l10, l11) == (0x07, 112, 56)
    assert vpkts[0][3][16:128] == bytes(p10)
    assert vpkts[0][3][128:184] == bytes(p11)
    chg1, fl1 = struct.unpack_from("<IxxxB", vpkts[1][3], 4)
    assert chg1 == 1 and fl1 == 0x01
    assert struct.unpack_from("<H", vpkts[1][3], 16 + 0x1C)[0] == 95
    chg2, fl2 = struct.unpack_from("<IxxxB", vpkts[2][3], 4)
    assert chg2 == 1 and fl2 == 0x04
    assert len(env.allocs) == 0 and env.sock_closed == 1
    print("[PASS 11/20] Isolated TCP 10011 veh10011 task (184B snapshot, delta push, 1s heartbeat, 0 heap)")

    # Test 12: Welcome splash silently suppressed (0 splash decodes, 0 blocking 2s hold, immediate video start)
    sh_magic, dark_va, dark_len, light_va, light_len, dur_ms = struct.unpack_from("<6I", upd, FW_OFF + (SPLASH_VA - BASE_VA))
    assert sh_magic == 0x484C5053 and dur_ms == 2000 and dark_va % 64 == 0 and light_va % 64 == 0
    for theme_val, label in [(1, "DARK"), (0, "LIGHT")]:
        env = SimEnv(upd)
        env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
        env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
        env.mu.emu_start(HOOK1_VA, 0x2006BFB4)
        env.mu.mem_write(0x2207DF78 + 0x68, bytes([theme_val]))
        env.rx_script = [
            ("mem_write", CTRL_ALLOW_DISP, struct.pack("<I", 1)),
            ("mem_write", CTRL_SPLASH_REQ, struct.pack("<I", 1)),
            ("idle", 2),
            ("push", pack_pkt(MSG_START, 90, struct.pack("<HHBBBBI", 320, 48, 1, 0, 0, 0, 0))),
            ("mfc_dim", 640, 384),
            ("push", pack_pkt(MSG_MJPEG, 91, fake_jpg1, flags=FLAG_WANT_ACK)),
            ("disconnect",),
        ]
        env.stop_on_delay = True
        env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x4000)
        env.mu.reg_write(UC_ARM_REG_R0, 0)
        env.mu.emu_start(env.task_entry[0], 0, count=60_000_000)
        assert env.crit_depth == 0
        assert len(env.mfc_calls) == 1, f"{label}: expected video-only decode (no splash), got {env.mfc_calls}"
        assert env.delay_calls.count(50) == 0, f"{label}: splash hold delay must not run: {env.delay_calls}"
        assert struct.unpack("<I", bytes(env.mu.mem_read(CTRL_SPLASH_REQ, 4)))[0] == 0
        assert env.lcd_layer_en == {0: 0, 1: 1}
        assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
        assert struct.unpack("<I", bytes(env.mu.mem_read(CTRL_VIDEO_STATE, 4)))[0] == 0
    print("[PASS 12/20] Welcome splash suppressed (0 splash decodes, 0 2s hold, flash layout unchanged, 0 leaks)")

    # Test 13: MSG_SET_GATE (0x14) host persistence control + triple-buffer fb0/fb1/fb2 cutout & restore
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_SET_GATE, 100, struct.pack("<IBBH", 0xDEADBEEF, 1, 0, 0))),
        ("mem_write", 0x22080108, b"\x00"),
        ("push", pack_pkt(MSG_SET_GATE, 101, struct.pack("<IBBH", 0x00CCFFEE, 1, 1, 0))),
        ("mem_write", 0x22080108, b"\x01"),
        ("push", pack_pkt(MSG_SET_GATE, 102, struct.pack("<IBBH", 0x00CCFFEE, 1, 0, 0))),
        ("push", pack_pkt(MSG_START, 103)),
        ("push", pack_pkt(MSG_MJPEG, 104, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("push", pack_pkt(MSG_SET_GATE, 105, struct.pack("<IBBH", 0x00CCFFEE, 0, 0, 0))),
        ("disconnect",),
    ], allow_init=0)
    acks = [(p[2], p[3][0], p[3][1]) for p in parse_pkts(bytes(env.tx_buf)) if p[0] == MSG_ACK]
    assert acks == [
        (100, MSG_SET_GATE, 7),
        (101, MSG_SET_GATE, 3),
        (102, MSG_SET_GATE, 0),
        (103, MSG_START, 0),
        (104, MSG_MJPEG, 0),
        (105, MSG_SET_GATE, 0),
    ], acks
    assert len(env.mfc_calls) == 1
    assert struct.unpack("<I", bytes(env.mu.mem_read(CTRL_ALLOW_DISP, 4)))[0] == 0
    assert env.lcd_layer_en == {0: 0, 1: 1} and env.vbuf_states() == (0, 0) and len(env.allocs) == 0

    env = SimEnv(upd)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env.mu.emu_start(HOOK1_VA, 0x2006BFB4)
    env.mu.mem_write(0x2207DF78 + 0x68, b"\x01")
    env.rx_script = [
        ("push", pack_pkt(MSG_SET_GATE, 110, struct.pack("<IBBH", 0x00CCFFEE, 1, 1, 0))),
        ("push", pack_pkt(MSG_START, 111)),
        ("push", pack_pkt(MSG_MJPEG, 112, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("disconnect",),
    ]
    env.stop_on_delay = True
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x4000)
    env.mu.reg_write(UC_ARM_REG_R0, 0)
    env.mu.emu_start(env.task_entry[0], 0, count=60_000_000)
    acks2 = [(p[2], p[3][0], p[3][1]) for p in parse_pkts(bytes(env.tx_buf)) if p[0] == MSG_ACK]
    assert acks2 == [(110, MSG_SET_GATE, 0), (111, MSG_START, 0), (112, MSG_MJPEG, 0)], acks2
    assert len(env.mfc_calls) == 1, f"MSG_SET_GATE(play_splash=1) must skip splash and only decode video: {env.mfc_calls}"
    assert env.delay_calls.count(50) == 0
    assert env.lcd_layer_en == {0: 0, 1: 1} and env.vbuf_states() == (0, 0) and len(env.allocs) == 0

    env = SimEnv(upd)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env.mu.emu_start(HOOK1_VA, 0x2006BFB4)
    env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 1))
    p_fb2 = FB0_ADDR + 2 * FB_BYTES + (60 * 1280 + 340) * 4
    env.mu.mem_write(p_fb2, struct.pack("<I", 0xFF223344))
    env.rx_script = [
        ("push", pack_pkt(MSG_START, 120, struct.pack("<HHBBBBI", 320, 48, 1, 0, 0, 0, 0))),
        ("mfc_dim", 640, 384),
        ("push", pack_pkt(MSG_MJPEG, 121, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("disconnect",),
    ]
    env.stop_on_delay = True
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x4000)
    env.mu.reg_write(UC_ARM_REG_R0, 0)
    env.mu.emu_start(env.task_entry[0], 0, count=60_000_000)
    assert struct.unpack("<I", bytes(env.mu.mem_read(p_fb2, 4)))[0] == 0xFF223344
    fb2_cleans = [e for e in env.dcache_events if FB0_ADDR + 2 * FB_BYTES <= e[0] < FB0_ADDR + 3 * FB_BYTES]
    assert len(fb2_cleans) >= 2, f"Expected fb2 cutout+restore dcache_clean, got {fb2_cleans}"
    print("[PASS 13/20] MSG_SET_GATE + triple-buffer fb0/fb1/fb2 cutout & restore verified")

    def init_env_with_hook1():
        e = SimEnv(upd)
        e.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
        e.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
        e.mu.emu_start(HOOK1_VA, 0x2006BFB4)
        return e

    def push_fb_via_hook2(e, fb_addr, fb_node=0x22040000):
        e.mu.mem_write(fb_node + 8, struct.pack("<I", fb_addr))
        e.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
        e.mu.reg_write(UC_ARM_REG_R0, fb_node)
        e.mu.emu_start(HOOK2_VA, HOOK2_VA + 4, count=5_000_000)

    def run_vid_task(e, script, count=80_000_000):
        e.rx_script = list(script)
        e.stop_on_delay = True
        e.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x4000)
        e.mu.reg_write(UC_ARM_REG_R0, 0)
        e.mu.emu_start(e.task_entry[0], 0, count=count)
        assert e.crit_depth == 0

    # Test 14: Normal L1 capture under allow_disp=0 via Hook2 push into fb1 (with partial send chunking)
    env = init_env_with_hook1()
    assert struct.unpack("<II", bytes(env.mu.mem_read(CTRL_LAST_FB, 8))) == (0, 0)
    fb1 = FB0_ADDR + FB_BYTES
    probes = [
        ((0, 0), 0xFF112233),
        ((1279, 3), 0x80AABBCC),
        ((640, 240), 0x00445566),
        ((0, 476), 0xFFDEADB0),
        ((1279, 479), 0xFFCAFE01),
    ]
    for (px, py), val in probes:
        env.mu.mem_write(fb1 + (py * 1280 + px) * 4, struct.pack("<I", val))
    push_fb_via_hook2(env, fb1)
    assert struct.unpack("<II", bytes(env.mu.mem_read(CTRL_LAST_FB, 8))) == (fb1, 1)
    env.send_max_chunk = 8192
    run_vid_task(env, [
        ("push", pack_pkt(MSG_CAPTURE_REQ, 140)),
        ("disconnect",),
    ])
    assert (0x22010000, 0, 0, 100) in env.sockopts, f"Missing FR_SO_RCVTIMEO=100: {env.sockopts}"
    assert (0x22010000, 0, 1, 100) in env.sockopts, f"Missing FR_SO_SNDTIMEO=100: {env.sockopts}"
    pkts = parse_pkts(bytes(env.tx_buf))
    assert pkts[0][0] == MSG_TELEM
    telem_caps = struct.unpack_from("<I", pkts[0][3], 4)[0]
    assert telem_caps == 0x000003FF, f"Expected caps=0x3FF, got 0x{telem_caps:08X}"
    data_pkts = [p for p in pkts if p[0] == MSG_CAPTURE_DATA]
    ack_pkts = [p for p in pkts if p[0] == MSG_ACK]
    assert len(data_pkts) == CAPTURE_TOTAL_CHUNKS
    assert len(ack_pkts) == 1 and ack_pkts[0][2] == 140 and ack_pkts[0][3][:2] == bytes([MSG_CAPTURE_REQ, 0])
    assembled = bytearray()
    for idx, (mtype, hflags, seq, body) in enumerate(data_pkts):
        assert mtype == MSG_CAPTURE_DATA and hflags == 0 and seq == 140
        assert len(body) == 8 + CAPTURE_CHUNK_BYTES
        c_idx, c_y, c_rows, c_flags = struct.unpack_from("<HHHH", body, 0)
        assert (c_idx, c_y, c_rows, c_flags) == (idx, idx * CAPTURE_CHUNK_ROWS, CAPTURE_CHUNK_ROWS, 0)
        assembled.extend(body[8:])
    assert bytes(assembled) == bytes(env.mu.mem_read(fb1, FB_BYTES))
    for (px, py), val in probes:
        off = (py * 1280 + px) * 4
        assert struct.unpack_from("<I", assembled, off)[0] == val
    assert env.delay_calls.count(1) == 29
    assert len(env.allocs) == 0 and len(env.mfc_handles) == 0 and env.vbuf_states() == (0, 0)
    print("[PASS 14/20] L1 capture under allow_disp=0 (120 chunks, exact pixels, caps=0xFF, SNDTIMEO=100, 0 leaks)")

    # Test 15: Capture parameter/pool validation + CAPTURE_FLAG_REFRESHED on concurrent fb_push_seq bump
    env = init_env_with_hook1()
    push_fb_via_hook2(env, 0x23000100)
    assert struct.unpack("<II", bytes(env.mu.mem_read(CTRL_LAST_FB, 8))) == (0, 0)
    run_vid_task(env, [
        ("push", pack_pkt(MSG_CAPTURE_REQ, 150, b"\x01\x02\x03\x04")),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 151)),
        ("mem_write", CTRL_LAST_FB, struct.pack("<I", 0x23000100)),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 152)),
        ("mem_write", CTRL_LAST_FB, struct.pack("<I", 0x24000000)),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 153)),
        ("mem_write", CTRL_LAST_FB, struct.pack("<I", FB0_ADDR + 3 * FB_BYTES)),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 154)),
        ("disconnect",),
    ])
    pkts15a = parse_pkts(bytes(env.tx_buf))
    assert not any(p[0] == MSG_CAPTURE_DATA for p in pkts15a)
    errs15a = [(p[2], p[3][0], p[3][1]) for p in pkts15a if p[0] == MSG_ACK]
    assert errs15a == [
        (150, MSG_CAPTURE_REQ, 7),
        (151, MSG_CAPTURE_REQ, 3),
        (152, MSG_CAPTURE_REQ, 3),
        (153, MSG_CAPTURE_REQ, 3),
        (154, MSG_CAPTURE_REQ, 3),
    ], errs15a

    env = init_env_with_hook1()
    push_fb_via_hook2(env, FB0_ADDR)
    bumped = [False]
    def on_send_refresh(e, data):
        if not bumped[0] and len(data) == 28 and data[:4] == b"XG10" and data[5] == MSG_CAPTURE_DATA:
            idx = struct.unpack_from("<H", data, 20)[0]
            if idx == 50:
                bumped[0] = True
                e.mu.mem_write(CTRL_FB_PUSH_SEQ, struct.pack("<I", 2))
        return None
    env.on_send = on_send_refresh
    run_vid_task(env, [
        ("push", pack_pkt(MSG_CAPTURE_REQ, 155)),
        ("disconnect",),
    ])
    pkts15b = parse_pkts(bytes(env.tx_buf))
    d15b = [p for p in pkts15b if p[0] == MSG_CAPTURE_DATA]
    a15b = [p for p in pkts15b if p[0] == MSG_ACK]
    assert len(d15b) == CAPTURE_TOTAL_CHUNKS and len(a15b) == 1 and a15b[0][3][:2] == bytes([MSG_CAPTURE_REQ, 0])
    for idx, p in enumerate(d15b):
        fl = struct.unpack_from("<H", p[3], 6)[0]
        exp_fl = 0 if idx <= 50 else CAPTURE_FLAG_REFRESHED
        assert fl == exp_fl, f"Chunk {idx}: expected flags=0x{exp_fl:X}, got 0x{fl:X}"
    assert len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 15/20] Capture validation (ERR_BAD_FRAME/ERR_BUSY, pool guard, CAPTURE_FLAG_REFRESHED)")

    # Test 16: Bounded timeout, mid-capture allow_disp=0 immediate stop, and non-extending watchdog
    env = init_env_with_hook1()
    push_fb_via_hook2(env, FB0_ADDR)
    env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 1))
    cap_off = [None]
    stall_state = [0]
    stall_ms = [0]
    def on_send_stall(e, data):
        if len(data) == 28 and data[:4] == b"XG10" and data[5] == MSG_CAPTURE_DATA:
            idx = struct.unpack_from("<H", data, 20)[0]
            if idx == 0 and cap_off[0] is None:
                cap_off[0] = len(e.tx_buf)
            if idx == 5:
                stall_state[0] = 1
            return None
        if stall_state[0] == 1 and len(data) == CAPTURE_CHUNK_BYTES:
            stall_state[0] = 2
            return 512
        if stall_state[0] == 2:
            e.ticks += 100
            stall_ms[0] += 100
            return 0
        return None
    env.on_send = on_send_stall
    run_vid_task(env, [
        ("push", pack_pkt(MSG_START, 160)),
        ("push", pack_pkt(MSG_MJPEG, 161, fake_jpg1)),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 162)),
    ])
    assert env.sock_closed == 1
    assert 2400 <= stall_ms[0] <= 2700
    assert cap_off[0] is not None
    assert len(env.tx_buf) == cap_off[0] + 5 * (20 + 8 + CAPTURE_CHUNK_BYTES) + 28 + 512
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0

    env = init_env_with_hook1()
    push_fb_via_hook2(env, FB0_ADDR)
    env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 1))
    restore_at_chunk = [None]
    def on_send_cutoff(e, data):
        if len(data) == 28 and data[:4] == b"XG10" and data[5] == MSG_CAPTURE_DATA:
            idx = struct.unpack_from("<H", data, 20)[0]
            if idx == 10:
                e.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 0))
            elif idx > 10 and e.lcd_layer_en == {0: 0, 1: 1} and restore_at_chunk[0] is None:
                restore_at_chunk[0] = idx
        return None
    env.on_send = on_send_cutoff
    run_vid_task(env, [
        ("push", pack_pkt(MSG_START, 163)),
        ("push", pack_pkt(MSG_MJPEG, 164, fake_jpg1)),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 165)),
        ("disconnect",),
    ])
    assert restore_at_chunk[0] is not None and restore_at_chunk[0] <= 11
    pkts16b = parse_pkts(bytes(env.tx_buf))
    assert len([p for p in pkts16b if p[0] == MSG_CAPTURE_DATA]) == CAPTURE_TOTAL_CHUNKS
    assert [p[3][:2] for p in pkts16b if p[0] == MSG_ACK and p[2] == 165] == [bytes([MSG_CAPTURE_REQ, 0])]
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0

    env = init_env_with_hook1()
    push_fb_via_hook2(env, FB0_ADDR)
    env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 1))
    pre_disc_state = []
    run_vid_task(env, [
        ("push", pack_pkt(MSG_START, 166)),
        ("push", pack_pkt(MSG_MJPEG, 167, fake_jpg1)),
        ("tick", 2000),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 168)),
        ("tick", 1100),
        ("idle", 2),
        ("check", lambda e: pre_disc_state.append((dict(e.lcd_layer_en), e.vbuf_states(), len(e.allocs), len(e.mfc_handles)))),
        ("disconnect",),
    ])
    assert pre_disc_state == [({0: 0, 1: 1}, (0, 0), 0, 0)]
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0

    env = init_env_with_hook1()
    push_fb_via_hook2(env, FB0_ADDR)
    env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 1))
    wd_at_chunk = [None]
    def on_send_wd_mid(e, data):
        if len(data) == 28 and data[:4] == b"XG10" and data[5] == MSG_CAPTURE_DATA:
            idx = struct.unpack_from("<H", data, 20)[0]
            if idx == 10:
                e.ticks += 1100
            elif idx > 10 and e.lcd_layer_en == {0: 0, 1: 1} and wd_at_chunk[0] is None:
                wd_at_chunk[0] = idx
        return None
    env.on_send = on_send_wd_mid
    run_vid_task(env, [
        ("push", pack_pkt(MSG_START, 169)),
        ("push", pack_pkt(MSG_MJPEG, 170, fake_jpg1)),
        ("tick", 2000),
        ("push", pack_pkt(MSG_CAPTURE_REQ, 171)),
        ("disconnect",),
    ])
    assert wd_at_chunk[0] is not None and wd_at_chunk[0] <= 11
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0

    env = init_env_with_hook1()
    env.mu.mem_write(CTRL_ALLOW_DISP, struct.pack("<I", 1))
    hdr_only = struct.pack("<IBBHIII", XG10_MAGIC, 1, MSG_MJPEG, 0, 174, 1024, 0)
    run_vid_task(env, [
        ("push", pack_pkt(MSG_START, 172)),
        ("push", pack_pkt(MSG_MJPEG, 173, fake_jpg1)),
        ("tick", 2950),
        ("push", hdr_only),
        ("idle", 12),
        ("push", b"\xFF\xD8" + b"\x44" * 1022),
    ])
    assert env.sock_closed == 1
    assert len(env.freed_blocks) == 1
    assert any(act[0] == "push" for act in env.rx_script)
    assert env.lcd_layer_en == {0: 0, 1: 1}
    assert env.vbuf_states() == (0, 0) and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 16/20] Bounded 2.5s stall abort, mid-capture allow_disp=0 stop, non-extending watchdog & header->payload UAF guard")

    # =========================================================================
    # V1.17-v2 Targeted Regression Tests (Tests 17-20)
    # =========================================================================

    # Test 17: Atomic flip (0x20063B2C) + steady-state zero SYNC(1) + Lazy VSYNC fast path (0 waits across 5 frames!)
    snap_before_stop = []
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 200)),
        ("push", pack_pkt(MSG_MJPEG, 201, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("vsync_isr",),  # hardware 60Hz VSYNC completes between frame 1 and frame 2
        ("push", pack_pkt(MSG_MJPEG, 202, fake_jpg2, flags=FLAG_WANT_ACK)),
        ("vsync_isr",),
        ("push", pack_pkt(MSG_MJPEG, 203, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("vsync_isr",),
        ("push", pack_pkt(MSG_MJPEG, 204, fake_jpg2, flags=FLAG_WANT_ACK)),
        ("vsync_isr",),
        ("push", pack_pkt(MSG_MJPEG, 205, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("check", lambda e: snap_before_stop.append((
            [ev for ev in e.lcd_events if ev[0] == "vsync"],
            [ev for ev in e.lcd_events if ev == ("sync", 1)],
            [ev for ev in e.lcd_events if ev[0] == "atomic_flip"],
            [ev for ev in e.lcd_events if ev[0] == "is_flip_done"],
            e.vbuf_states(),
        ))),
        ("push", pack_pkt(MSG_STOP, 206)),
        ("disconnect",),
    ])
    assert len(snap_before_stop) == 1
    vsyncs_stream, sync1_stream, flips_stream, flip_done_stream, vbuf_mid = snap_before_stop[0]
    # ZERO blocking FN_LCD_WAIT_VSYNC calls during steady-state 5-frame stream when VSYNC arrived between frames!
    assert len(vsyncs_stream) == 0, f"Expected 0 VSYNC waits in lazy fast-path, got {vsyncs_stream}"
    # Layer-1 SYNC(1) called ONCE (frame 1 to latch Layer 1 disable), NEVER on frames 2..5!
    assert len(sync1_stream) == 1, f"Expected exactly 1 SYNC(1) on first frame only, got {sync1_stream}"
    # All 5 frames flipped atomically via OEM 0x20063B2C
    assert len(flips_stream) == 5, f"Expected 5 atomic flips, got {len(flips_stream)}"
    # Frames 2..5 each queried 0x20063BD8 and got done=1
    assert flip_done_stream == [("is_flip_done", 0, 1)] * 4, flip_done_stream
    # After frame 5 (before STOP): vbuf1 is DISPLAY (2) and vbuf0 is ALLOCATED/pending (1)
    assert vbuf_mid == (1, 2), f"Expected (1, 2) with pending vbuf0 & display vbuf1, got {vbuf_mid}"
    # Strict ping-pong across all 5 frames
    assert [c[2] for c in env.mfc_calls] == [
        env.vbuf0_addr, env.vbuf1_addr, env.vbuf0_addr, env.vbuf1_addr, env.vbuf0_addr
    ]
    # STOP must have waited 1 VSYNC and released BOTH vbuf0 and vbuf1!
    assert [ev for ev in env.lcd_events if ev[0] == "vsync"] == [("vsync",)]
    assert env.vbuf_states() == (0, 0) and env.vbuf_locked == 0 and len(env.allocs) == 0
    print("[PASS 17/20] V1.17-v2 atomic flip (0x20063B2C), single first-frame SYNC(1) & 0-wait lazy VSYNC fast-path")

    # Test 18: Back-to-back burst (no VSYNC between frames) + dual-occupied vbuf STOP/disconnect/decode-fail/re-START
    # 18a) Back-to-back frames without vsync_isr: MUST call FN_LCD_WAIT_VSYNC() before recycling vbuf, then STOP frees both!
    burst_snap = []
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 210)),
        ("push", pack_pkt(MSG_MJPEG, 211, fake_jpg1, flags=FLAG_WANT_ACK)),
        # NO vsync_isr! Frame 2 arrives while frame 1 flip is still pending -> MUST wait VSYNC!
        ("push", pack_pkt(MSG_MJPEG, 212, fake_jpg2, flags=FLAG_WANT_ACK)),
        # After Frame 2, BOTH vbuf0 (state=2 display) and vbuf1 (state=1 pending) are occupied!
        ("check", lambda e: burst_snap.append((
            e.vbuf_states(),
            [ev for ev in e.lcd_events if ev[0] == "is_flip_done"],
            [ev for ev in e.lcd_events if ev[0] == "vsync"],
        ))),
        # Sudden disconnect right while BOTH buffers are occupied (no MSG_STOP)!
        ("disconnect",),
    ])
    assert burst_snap == [((2, 1), [("is_flip_done", 0, 0)], [("vsync",)])], burst_snap
    # Disconnect stop_video_session MUST wait one more VSYNC and free BOTH vbuf0 and vbuf1!
    assert len([ev for ev in env.lcd_events if ev[0] == "vsync"]) == 2
    assert env.vbuf_states() == (0, 0) and env.vbuf_locked == 0 and len(env.allocs) == 0 and len(env.mfc_handles) == 0

    # 18b) Frame 2 fails decode after Frame 1 pending promotion, Frame 3 recovers, then mid-stream re-START to PiP
    pip_cfg2 = struct.pack("<HHBBBBI", 320, 48, 1, 0, 0, 0, 0)
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 220)),
        ("push", pack_pkt(MSG_MJPEG, 221, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("vsync_isr",),
        ("mfc_fail", True),
        ("push", pack_pkt(MSG_MJPEG, 222, fake_jpg2, flags=FLAG_WANT_ACK)),  # promotes vbuf0, fails on vbuf1, releases vbuf1
        ("mfc_fail", False),
        ("push", pack_pkt(MSG_MJPEG, 223, fake_jpg2, flags=FLAG_WANT_ACK)),  # recovers cleanly using vbuf1!
        ("vsync_isr",),
        # Re-START mid-stream (fullscreen -> PiP) WITHOUT MSG_STOP!
        ("mfc_dim", 640, 384),
        ("push", pack_pkt(MSG_START, 224, pip_cfg2)),
        ("push", pack_pkt(MSG_MJPEG, 225, fake_jpg1, flags=FLAG_WANT_ACK)),
        ("push", pack_pkt(MSG_STOP, 226)),
        ("disconnect",),
    ])
    acks18b = [(p[2], p[3][0], p[3][1]) for p in parse_pkts(bytes(env.tx_buf)) if p[0] == MSG_ACK]
    assert acks18b == [
        (220, MSG_START, 0),
        (221, MSG_MJPEG, 0),
        (222, MSG_MJPEG, 8),  # ERR_DECODE_FAIL
        (223, MSG_MJPEG, 0),  # clean recovery!
        (224, MSG_START, 0),  # mid-stream re-START
        (225, MSG_MJPEG, 0),  # PiP frame
        (226, MSG_STOP, 0),
    ], acks18b
    assert env.vbuf_states() == (0, 0) and env.vbuf_locked == 0 and len(env.allocs) == 0 and len(env.mfc_handles) == 0
    print("[PASS 18/20] V1.17-v2 burst VSYNC safety, dual-vbuf disconnect leak guard, decode-fail recovery & mid-stream re-START")

    # Test 19: TCP 10010 FR_SO_WIN_PROPERTIES (186880 B / 128 MSS RX, 37960 B / 26 MSS TX), fallback & 64 KB recv chunk
    big_jpg = b"\xFF\xD8\xFF\xE0" + b"\x77" * 98300 + b"\xFF\xD9"  # 98,306 B (> 64 KB)
    env = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 230)),
        ("push", pack_pkt(MSG_MJPEG, 231, big_jpg, flags=FLAG_WANT_ACK)),
        ("push", pack_pkt(MSG_STOP, 232)),
        ("disconnect",),
    ])
    win_opts = [o for o in env.sockopts if o[2] == 13]
    assert win_opts == [(0x22010000, 0, 13, (37960, 26, 186880, 128))], f"Unexpected win_opts: {win_opts}"
    assert env.ncm_cfg_calls == 0, f"FN_NCM_CFG_SOCK should not be called when setsockopt(13) succeeds: {env.ncm_cfg_calls}"
    # Verify recv_exact requested 65536 B on the 98 KB frame (2 chunks: 65536 + 32770)
    assert 65536 in env.recv_asks and (len(big_jpg) - 65536) in env.recv_asks, f"Unexpected recv_asks: {env.recv_asks}"

    # Verify fallback to FN_NCM_CFG_SOCK when setsockopt(13) fails
    env_fb = run_task_scenario(upd, [("disconnect",)], fail_win_opt=True)
    assert env_fb.ncm_cfg_calls == 1, f"Expected fallback FN_NCM_CFG_SOCK call=1, got {env_fb.ncm_cfg_calls}"
    print("[PASS 19/20] V1.17-v2 TCP 10010 186KB/128-MSS RX window before connect, fallback & 64KB recv_exact chunk")

    # Test 20: TCP 10011 polls at 33 ms (30 Hz) and preserves OEM FN_NCM_CFG_SOCK (no RX inflation on 10011)
    env = SimEnv(upd)
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env.mu.emu_start(HOOK1_VA, 0x2006BFB4)
    veh_entry = env.tasks[1][0]
    env.expected_port = 10011
    env.tick_step = 33
    env.rx_script = [("idle", 3), ("disconnect",)]
    env.stop_on_delay = True
    env.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x8000)
    env.mu.reg_write(UC_ARM_REG_R0, 0)
    env.mu.emu_start(veh_entry, 0, count=20_000_000)
    assert env.ncm_cfg_calls == 1, f"Expected veh10011 to keep FN_NCM_CFG_SOCK, got {env.ncm_cfg_calls}"
    assert not any(o[2] == 13 for o in env.sockopts), f"veh10011 must not call setsockopt(13): {env.sockopts}"
    assert env.select_timeouts and all(t == 33 for t in env.select_timeouts), f"Expected 33ms poll timeout, got {env.select_timeouts}"
    print("[PASS 20/23] V1.17-v2 TCP 10011 33ms (30 Hz) poll cadence & untouched OEM socket config")

    # Test 21: H.264 Probe protocol & safety guards (allow_disp=0, bad payload, busy anim/session, watchdog isolation)
    # 21a) Works when allow_disp == 0, returns exact 64B MSG_H264_PROBE_DATA + terminal ACK, 0 LCD/vbuf/heap side effects
    env = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_H264_PROBE_REQ, 301)),
            ("push", pack_pkt(MSG_H264_PROBE_REQ, 302, b"\x01\x02")),  # bad non-zero payload -> ERR_BAD_FRAME
            ("disconnect",),
        ],
        allow_init=0,
    )
    pkts21 = parse_pkts(bytes(env.tx_buf))
    assert [p[0] for p in pkts21] == [MSG_TELEM, MSG_H264_PROBE_DATA, MSG_ACK, MSG_ACK], [p[0] for p in pkts21]
    assert pkts21[1][2] == 301 and len(pkts21[1][3]) == 64
    p21 = struct.unpack("<IIIIIIIIIIIIiiII", pkts21[1][3])
    (
        probe_ver, asic_id, mfc_clk_hz, sys_mfc_reg, sw50, sw54, sw57,
        max_w, h264_sup, jpeg_sup, mpeg4_sup, extra_flags,
        h264_rc, mfc_ok, heap_before, heap_during,
    ) = p21
    assert probe_ver == 1 and asic_id == 0x67311158 and mfc_clk_hz == 300_000_000 and sys_mfc_reg == 0
    assert sw50 == ((3 << 24) | (1 << 28) | 1920) and sw54 == ((1 << 11) | (1 << 10))
    assert sw57 == ((1 << 31) | (1 << 27) | (1 << 15))
    assert max_w == 1920 and h264_sup == 3 and jpeg_sup == 1 and mpeg4_sup == 0
    assert extra_flags == ((1 << 4) | (1 << 5))
    assert h264_rc == 0 and mfc_ok == 1 and heap_before - heap_during == 9236
    ack301 = struct.unpack("<BBHIII", pkts21[2][3])
    assert pkts21[2][2] == 301 and ack301[:2] == (MSG_H264_PROBE_REQ, 0) and ack301[3] == heap_before
    ack302 = struct.unpack("<BBHIII", pkts21[3][3])
    assert pkts21[3][2] == 302 and ack302[:2] == (MSG_H264_PROBE_REQ, 7)  # ERR_BAD_FRAME
    assert len(env.lcd_events) == 0 and env.vbuf_states() == (0, 0)
    assert len(env.allocs) == 0 and len(env.mfc_handles) == 0 and len(env.probe_h264_handles) == 0

    # 21b) Guarded against anim_done == 0 (ERR_BUSY=3)
    env_anim = run_task_scenario(upd, [("push", pack_pkt(MSG_H264_PROBE_REQ, 303)), ("disconnect",)], allow_init=0, anim_done=0)
    acks_anim = [(p[2], p[3][0], p[3][1]) for p in parse_pkts(bytes(env_anim.tx_buf)) if p[0] == MSG_ACK]
    assert acks_anim == [(303, MSG_H264_PROBE_REQ, 3)], acks_anim

    # 21c) Guarded against active MJPEG session (ERR_BUSY=3) and does NOT extend 3s watchdog
    env_busy = run_task_scenario(upd, [
        ("push", pack_pkt(MSG_START, 310)),
        ("push", pack_pkt(MSG_MJPEG, 311, fake_jpg1)),
        ("tick", 2000),
        ("push", pack_pkt(MSG_H264_PROBE_REQ, 312)),  # must return ERR_BUSY and NOT reset last_activity_tick
        ("tick", 1200),  # total 3200ms since frame 311 -> watchdog MUST fire!
        ("idle", 2),
        ("disconnect",),
    ])
    acks_busy = [(p[2], p[3][0], p[3][1]) for p in parse_pkts(bytes(env_busy.tx_buf)) if p[0] == MSG_ACK]
    assert acks_busy == [(310, MSG_START, 0), (312, MSG_H264_PROBE_REQ, 3)], acks_busy
    assert env_busy.lcd_layer_en == {0: 0, 1: 1} and len(env_busy.allocs) == 0 and len(env_busy.mfc_handles) == 0
    print("[PASS 21/23] H.264 probe protocol, allow_disp=0, ERR_BAD_FRAME/ERR_BUSY guards & watchdog isolation")

    # Test 22: REAL OEM H264DecInit / H264DecRelease / DWL / FN_MFC_INIT(0x168) / FN_MFC_UNINIT execution in Unicorn!
    # 22a) Silicon has H.264 High Profile enabled in BOTH swreg50 and swreg57 fuse register
    fuse_on = (1 << 31) | (1 << 27) | (1 << 15)  # H264 fuse + JPEG fuse + 1920px width fuse
    env_real_ok = run_task_scenario(
        upd,
        [("push", pack_pkt(MSG_H264_PROBE_REQ, 320)), ("disconnect",)],
        allow_init=0,
        real_h264_oem=True,
        vdec_regs=(0x67311158, (3 << 24) | (1 << 28) | 1920, (1 << 11) | (1 << 10), fuse_on),
    )
    pkts22a = parse_pkts(bytes(env_real_ok.tx_buf))
    assert [p[0] for p in pkts22a] == [MSG_TELEM, MSG_H264_PROBE_DATA, MSG_ACK], [p[0] for p in pkts22a]
    p22a = struct.unpack("<IIIIIIIIIIIIiiII", pkts22a[1][3])
    assert p22a[0] == 1 and p22a[1] == 0x67311158 and p22a[2] == 300_000_000
    assert p22a[4] == ((3 << 24) | (1 << 28) | 1920) and p22a[6] == fuse_on
    assert p22a[7] == 1920 and p22a[8] == 3 and p22a[9] == 1
    assert p22a[12] == 0, f"Expected real OEM H264DecInit rc=0, got {p22a[12]}"
    assert p22a[13] == 1, f"Expected real OEM FN_MFC_INIT(0x168) ok=1, got {p22a[13]}"
    live_heap_delta = p22a[14] - p22a[15]
    assert live_heap_delta == (9184 + 36 + 16), f"Unexpected real OEM H264DecInit heap delta: {live_heap_delta}"
    ack320 = struct.unpack("<BBHIII", pkts22a[2][3])
    assert ack320[:2] == (MSG_H264_PROBE_REQ, 0) and ack320[3] == p22a[14]
    assert len(env_real_ok.allocs) == 0, f"Real OEM H264DecInit/Release leaked heap blocks: {env_real_ok.allocs}"

    # 22b) Silicon has H.264 fuse DISABLED (swreg57 bit31=0, JPEG fuse bit27=1): MUST return -1000, 0 crash, 0 leak
    fuse_no_h264 = (1 << 27) | (1 << 15)  # JPEG only, H264 fuse = 0
    env_real_no = run_task_scenario(
        upd,
        [("push", pack_pkt(MSG_H264_PROBE_REQ, 321)), ("disconnect",)],
        allow_init=0,
        real_h264_oem=True,
        vdec_regs=(0x67311158, (3 << 24) | (1 << 28) | 1920, 0, fuse_no_h264),
    )
    pkts22b = parse_pkts(bytes(env_real_no.tx_buf))
    assert [p[0] for p in pkts22b] == [MSG_TELEM, MSG_H264_PROBE_DATA, MSG_ACK], [p[0] for p in pkts22b]
    p22b = struct.unpack("<IIIIIIIIIIIIiiII", pkts22b[1][3])
    assert p22b[1] == 0x67311158 and p22b[6] == fuse_no_h264
    assert p22b[7] == 1920 and p22b[8] == 0 and p22b[9] == 1
    assert p22b[12] == -1000, f"Expected real OEM H264DecInit rc=-1000 (FORMAT_NOT_SUPPORTED), got {p22b[12]}"
    assert p22b[13] == 0 and p22b[14] == p22b[15]
    assert len(env_real_no.allocs) == 0, f"Heap leak on H264 unsupported path: {env_real_no.allocs}"
    print(f"[PASS 22/23] REAL OEM H264DecInit/DWL/MFC execution verified (H264=ON rc=0 delta={live_heap_delta}B; fuse OFF rc=-1000; 0 leaks)")

    # Test 23: Strict dual-CPU target ISA execution (Cortex-A9 without IDIV + Cortex-A7 target class)
    for cpu_name, cpu_id in [("Cortex-A9 (strict ARMv7-A, no IDIV)", UC_CPU_ARM_CORTEX_A9),
                             ("Cortex-A7 (AMT630HV100 target)", UC_CPU_ARM_CORTEX_A7)]:
        env_cpu = run_task_scenario(
            upd,
            [
                ("push", pack_pkt(MSG_H264_PROBE_REQ, 330)),
                ("disconnect",),
            ],
            allow_init=0,
            cpu_model=cpu_id,
            real_h264_oem=True,
            vdec_regs=(0x67311158, (3 << 24) | (1 << 28) | 1920, (1 << 11) | (1 << 10), fuse_on),
            trace_arm_isa=True,
        )
        pkts23 = parse_pkts(bytes(env_cpu.tx_buf))
        assert [p[0] for p in pkts23] == [MSG_TELEM, MSG_H264_PROBE_DATA, MSG_ACK]
        assert struct.unpack("<IIIIIIIIIIIIiiII", pkts23[1][3])[12] == 0
        assert env_cpu.executed_patch_insns > 500
        assert len(env_cpu.allocs) == 0

        # Also exercise full MJPEG + STOP path on this exact CPU model
        env_cpu2 = run_task_scenario(
            upd,
            [
                ("push", pack_pkt(MSG_START, 331)),
                ("push", pack_pkt(MSG_MJPEG, 332, fake_jpg1, flags=FLAG_WANT_ACK)),
                ("vsync_isr",),
                ("push", pack_pkt(MSG_MJPEG, 333, fake_jpg2, flags=FLAG_WANT_ACK)),
                ("push", pack_pkt(MSG_STOP, 334)),
                ("disconnect",),
            ],
            allow_init=1,
            cpu_model=cpu_id,
            trace_arm_isa=True,
        )
        assert env_cpu2.executed_patch_insns > 1000 and len(env_cpu2.allocs) == 0
    print("[PASS 23/28] Strict dual-CPU ISA execution PASS on Cortex-A9 (no IDIV) & Cortex-A7 (pure ARM32, CPSR.T=0)")

    # ---- Overlay Loader Tests (24..28) ----
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "tools"))
    from pack_wmod import relocate_wmod

    smoke_wmod_bytes = open(SMOKE_WMOD, "rb").read()
    _, smoke_meta = relocate_wmod(smoke_wmod_bytes, 0)
    MOD_OP_PING = 0x0010
    SMOKE_OP_FAKE_NV12 = 0x0011

    def make_upload_callback(seq_base: int, init_arg: int, corrupt_byte: bool = False,
                             bad_entry: bool = False, after_pkts=None):
        def _cb(e):
            pkts = parse_pkts(bytes(e.tx_buf))
            infos = [p for p in pkts if p[0] == MSG_MOD_INFO]
            assert infos, "Missing MSG_MOD_INFO after MSG_MOD_ALLOC"
            abi_ver, load_addr, mod_size, rx_addr, rx_size, api_addr, fheap = struct.unpack("<7I", infos[-1][3])
            assert abi_ver == 1 and (load_addr & 63) == 0 and mod_size >= smoke_meta["mem_size"]
            rel_img, meta = relocate_wmod(smoke_wmod_bytes, load_addr)
            if corrupt_byte:
                ba = bytearray(rel_img)
                ba[16] ^= 0xFF
                rel_img = bytes(ba)
            # Upload in two chunks to test offset writes
            mid = len(rel_img) // 2
            e.rx_queue.extend(pack_pkt(MSG_MOD_WRITE, seq_base + 1, struct.pack("<I", 0) + rel_img[:mid]))
            e.rx_queue.extend(pack_pkt(MSG_MOD_WRITE, seq_base + 2, struct.pack("<I", mid) + rel_img[mid:]))
            entry_off = (meta["entry_off"] + 2) if bad_entry else meta["entry_off"]
            e.rx_queue.extend(pack_pkt(
                MSG_MOD_ACTIVATE, seq_base + 3,
                struct.pack("<4I", len(rel_img), entry_off, meta["crc32"], init_arg)
            ))
            if after_pkts:
                for p in after_pkts:
                    e.rx_queue.extend(p)
        return _cb

    # Test 24: Full RAM .wmod lifecycle (ALLOC -> chunked WRITE -> cache flush + ACTIVATE -> PING with relocs -> UNLOAD 0-leak)
    ping_payload = b"hello-f510s-h264!"
    init_arg = 0x13572468
    ping_arg = 0xCAFEBABE
    exp_h = 0xA55A1234 ^ init_arg
    for b in ping_payload:
        exp_h = ((exp_h * 33) & 0xFFFFFFFF) ^ b
    exp_csum = exp_h ^ ping_arg

    env24 = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 400, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(400, init_arg, after_pkts=[
                pack_pkt(MSG_MOD_CALL, 410, struct.pack("<II", MOD_OP_PING, ping_arg) + ping_payload),
                pack_pkt(MSG_MOD_CALL, 411, struct.pack("<II", MOD_OP_PING, 0) + b"", flags=FLAG_NO_ACK),
                pack_pkt(MSG_MOD_UNLOAD, 412),
            ])),
            ("disconnect",),
        ],
        allow_init=0,
    )
    pkts24 = parse_pkts(bytes(env24.tx_buf))
    assert getattr(env24, "icache_inv_calls", 0) == 1, "Expected icache_inv_all once on ACTIVATE"
    assert getattr(env24, "bpiall_calls", 0) == 1, "Expected bpiall once on ACTIVATE"
    mod_datas = [(p[2], p[3]) for p in pkts24 if p[0] == MSG_MOD_DATA]
    assert len(mod_datas) == 3, f"Expected 3 MSG_MOD_DATA (INIT + 2 PINGs), got {len(mod_datas)}"
    r_init = struct.unpack("<8I", mod_datas[0][1])
    assert r_init[0] == 0x534D4F4B and r_init[1] == 1 and r_init[2] == init_arg and r_init[3] == 0 and r_init[5] == (0xA55A1234 ^ init_arg)
    r_p1 = struct.unpack("<8I", mod_datas[1][1])
    assert r_p1[0] == 0x534D4F4B and r_p1[3] == 1 and r_p1[5] == exp_csum, f"Bad relocated hash reply: {r_p1}"
    r_p2 = struct.unpack("<8I", mod_datas[2][1])
    assert r_p2[3] == 2
    acks24 = {p[2]: (p[3][0], p[3][1]) for p in pkts24 if p[0] == MSG_ACK}
    assert acks24[400] == (MSG_MOD_ALLOC, 0)
    assert acks24[401] == (MSG_MOD_WRITE, 0) and acks24[402] == (MSG_MOD_WRITE, 0)
    assert acks24[403] == (MSG_MOD_ACTIVATE, 0) and acks24[410] == (MSG_MOD_CALL, 0)
    assert acks24[412] == (MSG_MOD_UNLOAD, 0)
    assert len(env24.allocs) == 0, f"Heap leak after UNLOAD: {env24.allocs}"
    print("[PASS 24/28] RAM .wmod full lifecycle (ALLOC->reloc->WRITE->cache flush->ACTIVATE->PING->UNLOAD, 0 leaks)")

    # Test 25: Security & rejection gates (CRC mismatch, misaligned entry, OOB write, mutual exclusion, anim_done=0, OOM)
    env25a = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 500, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(500, 1, corrupt_byte=True, after_pkts=[
                pack_pkt(MSG_START, 510),  # Must reject ERR_BUSY while mod allocated
                pack_pkt(MSG_MOD_WRITE, 511, struct.pack("<I", 99999) + b"AAAA"),  # OOB -> ERR_BAD_FRAME
                pack_pkt(MSG_MOD_UNLOAD, 512),
            ])),
            ("disconnect",),
        ],
        allow_init=1,
    )
    acks25a = {p[2]: (p[3][0], p[3][1]) for p in parse_pkts(bytes(env25a.tx_buf)) if p[0] == MSG_ACK}
    assert acks25a[503] == (MSG_MOD_ACTIVATE, 7), f"Corrupt CRC must fail ERR_BAD_FRAME: {acks25a[503]}"
    assert getattr(env25a, "icache_inv_calls", 0) == 0, "Must NEVER flush/jump on bad CRC!"
    assert acks25a[510] == (MSG_START, 3), f"MJPEG must fail ERR_BUSY while mod allocated: {acks25a[510]}"
    assert acks25a[511] == (MSG_MOD_WRITE, 7), f"OOB write must fail ERR_BAD_FRAME: {acks25a[511]}"
    assert acks25a[512] == (MSG_MOD_UNLOAD, 0) and len(env25a.allocs) == 0

    env25b = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 520, struct.pack("<II", 4096, 4096))),  # anim_done=0 -> ERR_BUSY
            ("disconnect",),
        ],
        allow_init=1,
        anim_done=0,
    )
    acks25b = {p[2]: (p[3][0], p[3][1]) for p in parse_pkts(bytes(env25b.tx_buf)) if p[0] == MSG_ACK}
    assert acks25b[520] == (MSG_MOD_ALLOC, 3) and len(env25b.allocs) == 0

    env25c = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 530, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(530, 1, bad_entry=True)),
            ("disconnect",),
        ],
        allow_init=0,
    )
    acks25c = {p[2]: (p[3][0], p[3][1]) for p in parse_pkts(bytes(env25c.tx_buf)) if p[0] == MSG_ACK}
    assert acks25c[533] == (MSG_MOD_ACTIVATE, 7) and getattr(env25c, "icache_inv_calls", 0) == 0
    assert len(env25c.allocs) == 0
    print("[PASS 25/28] Overlay security gates (CRC reject, misaligned entry reject, OOB write, MJPEG mutual exclusion, anim_done=0)")

    # Test 26: Display gate (allow_disp=0 reject, allow_disp=1 present_nv12, allow_disp 1->0 auto STOP_VIDEO, 3s watchdog auto STOP_VIDEO)
    nv12_addrs = struct.pack("<II", 0x22600000, 0x22696000)
    mid_states26 = []
    env26 = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 600, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(600, 7, after_pkts=[
                # 1) allow_disp=0 -> must fail ERR_DISALLOWED (10)
                pack_pkt(MSG_MOD_CALL, 610, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs),
            ])),
            ("set_allow", 1),
            # 2) allow_disp=1 -> present_nv12 succeeds, Layer 0 ON, Layer 1 OFF
            ("push", pack_pkt(MSG_MOD_CALL, 611, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs)),
            ("check", lambda e: mid_states26.append(("shown", dict(e.lcd_layer_en), sum(1 for ev in e.lcd_events if ev == ("yaddr", 0, 0x22600000))))),
            # 3) allow_disp -> 0 -> service_timers automatically calls MOD_OP_STOP_VIDEO & restores Layer 1
            ("set_allow", 0),
            ("idle", 2),
            ("check", lambda e: mid_states26.append(("after_gate_off", dict(e.lcd_layer_en)))),
            # 4) Re-enable allow_disp=1, show frame again, then let 3s watchdog fire
            ("set_allow", 1),
            ("push", pack_pkt(MSG_MOD_CALL, 612, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs)),
            ("tick", 3100),
            ("idle", 2),
            ("check", lambda e: mid_states26.append(("after_wd", dict(e.lcd_layer_en)))),
            ("push", pack_pkt(MSG_MOD_CALL, 613, struct.pack("<II", MOD_OP_PING, 0))),
            ("push", pack_pkt(MSG_MOD_UNLOAD, 614)),
            ("disconnect",),
        ],
        allow_init=0,
    )
    pkts26 = parse_pkts(bytes(env26.tx_buf))
    acks26 = {p[2]: (p[3][0], p[3][1]) for p in pkts26 if p[0] == MSG_ACK}
    assert acks26[610] == (MSG_MOD_CALL, 10), f"Expected ERR_DISALLOWED(10), got {acks26[610]}"
    assert acks26[611] == (MSG_MOD_CALL, 0) and acks26[612] == (MSG_MOD_CALL, 0)
    assert mid_states26[0] == ("shown", {0: 1, 1: 0}, 1), mid_states26
    assert mid_states26[1] == ("after_gate_off", {0: 0, 1: 1}), mid_states26
    assert mid_states26[2] == ("after_wd", {0: 0, 1: 1}), mid_states26
    ping26 = [struct.unpack("<8I", p[3]) for p in pkts26 if p[0] == MSG_MOD_DATA and p[2] == 613][0]
    assert ping26[4] == 2, f"Expected stop_cnt==2 (gate_off + watchdog), got {ping26[4]}"
    assert len(env26.allocs) == 0
    print("[PASS 26/28] Overlay display gate + allow_disp=0 cutoff + 3s watchdog auto MOD_OP_STOP_VIDEO & Layer 1 restore")

    # Test 27: Abrupt TCP disconnect while RAM module is actively displaying -> auto UNINIT, Layer 1 restore, 0 heap leak
    env27 = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 700, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(700, 99, after_pkts=[
                pack_pkt(MSG_MOD_CALL, 710, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs),
            ])),
            ("disconnect",),
        ],
        allow_init=1,
    )
    assert env27.lcd_layer_en == {0: 0, 1: 1}, f"Layer 1 not restored on disconnect: {env27.lcd_layer_en}"
    assert len(env27.allocs) == 0, f"Heap leaked on disconnect auto-unload: {env27.allocs}"
    print("[PASS 27/28] Abrupt TCP disconnect auto-unloads active RAM module, restores Layer 1, 0 leaks")

    # Test 28: Dual-CPU ISA runtime verification (Cortex-A9 no-IDIV + Cortex-A7) executing BOTH V1.19 loader AND relocated RAM .wmod
    for cpu_name, cpu_id in [("Cortex-A9", UC_CPU_ARM_CORTEX_A9), ("Cortex-A7", UC_CPU_ARM_CORTEX_A7)]:
        env28 = run_task_scenario(
            upd,
            [
                ("push", pack_pkt(MSG_MOD_ALLOC, 800, struct.pack("<II", smoke_meta["mem_size"], 4096))),
                ("check", make_upload_callback(800, 0x42, after_pkts=[
                    pack_pkt(MSG_MOD_CALL, 810, struct.pack("<II", MOD_OP_PING, 0x11) + b"ARMv7-A"),
                    pack_pkt(MSG_MOD_UNLOAD, 811),
                ])),
                ("disconnect",),
            ],
            allow_init=0,
            cpu_model=cpu_id,
            trace_arm_isa=True,
        )
        assert env28.executed_patch_insns > 1000 and len(env28.allocs) == 0
    print("[PASS 28/31] Dual-CPU ISA runtime execution PASS on Cortex-A9 & Cortex-A7 (loader + relocated RAM .wmod, CPSR.T=0)")

    # =========================================================================
    # Power-Off Safety & Anti-Starvation Regression Tests (Tests 29-31)
    # =========================================================================

    # Test 29: veh10011 & vid10010 MUST NOT register FR_EV_WRITE (0x02) on FreeRTOS_FD_SET
    # (prevents Priority-2 busy-spin starving OEM Priority-1 awtk monitor / GPIO95 / wavplay IG-OFF / ncmupdate / IDLE)
    env29_veh = SimEnv(upd)
    env29_veh.mu.reg_write(UC_ARM_REG_SP, STACK_TOP)
    env29_veh.mu.reg_write(UC_ARM_REG_LR, 0x2006BFB4)
    env29_veh.mu.emu_start(HOOK1_VA, 0x2006BFB4)
    env29_veh.expected_port = 10011
    env29_veh.tick_step = 33
    env29_veh.rx_script = [("idle", 2), ("disconnect",)]
    env29_veh.stop_on_delay = True
    env29_veh.mu.reg_write(UC_ARM_REG_SP, STACK_TOP - 0x8000)
    env29_veh.mu.reg_write(UC_ARM_REG_R0, 0)
    env29_veh.mu.emu_start(env29_veh.tasks[1][0], 0, count=20_000_000)
    assert env29_veh.fd_sets == [(0x22010000, 0x22020000, 0x05)], f"veh10011 bad FD_SET bits (must be READ|EXCEPT=0x05, NO WRITE=0x02): {env29_veh.fd_sets}"
    assert (0x22010000, 0, 0, 500) in env29_veh.sockopts, f"Missing veh10011 RCVTIMEO=500: {env29_veh.sockopts}"
    assert (0x22010000, 0, 1, 500) in env29_veh.sockopts, f"Missing veh10011 SNDTIMEO=500: {env29_veh.sockopts}"

    env29_vid = run_task_scenario(upd, [("disconnect",)], allow_init=0)
    assert env29_vid.fd_sets == [(0x22010000, 0x22020000, 0x05)], f"vid10010 bad FD_SET bits: {env29_vid.fd_sets}"
    print("[PASS 29/31] veh10011 & vid10010 FD_SET=0x05 (no eSELECT_WRITE busy-spin) + veh10011 SNDTIMEO=500")

    # Test 30: IG-OFF (REG_ANIM_DONE 1->0) immediately restores Layer 1 for BOTH MJPEG and H.264 overlay,
    # blocks PING from extending watchdog, and immediately pushes telemetry with anim_done=0
    mid30a = []
    env30a = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_START, 900)),
            ("push", pack_pkt(MSG_MJPEG, 901, fake_jpg1, flags=FLAG_WANT_ACK)),
            ("check", lambda e: mid30a.append(("mjpeg_on", dict(e.lcd_layer_en)))),
            # IG OFF clears REG_ANIM_DONE (0x22080108) -> 0
            ("mem_write", 0x22080108, b"\x00"),
            # Even if a PING arrives before idle, service_timers right after PING stops session & pushes anim_done=0 telemetry
            ("push", pack_pkt(MSG_PING, 902)),
            ("idle", 1),
            ("check", lambda e: mid30a.append(("after_igoff", dict(e.lcd_layer_en), e.vbuf_states(), len(e.allocs), len(e.mfc_handles)))),
            ("disconnect",),
        ],
        allow_init=1,
    )
    assert mid30a[0] == ("mjpeg_on", {0: 1, 1: 0}), mid30a
    assert mid30a[1] == ("after_igoff", {0: 0, 1: 1}, (0, 0), 0, 0), mid30a
    telems30a = [p[3] for p in parse_pkts(bytes(env30a.tx_buf)) if p[0] == MSG_TELEM]
    assert len(telems30a) >= 2 and telems30a[0][52] == 1 and telems30a[-1][52] == 0, f"Expected immediate anim_done=0 telemetry: {[t[52] for t in telems30a]}"

    # 30a-2) MJPEG frame arriving right when REG_ANIM_DONE dropped to 0 stops session immediately & returns ERR_BUSY(3)
    mid30a2 = []
    env30a2 = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_START, 905)),
            ("push", pack_pkt(MSG_MJPEG, 906, fake_jpg1, flags=FLAG_WANT_ACK)),
            ("mem_write", 0x22080108, b"\x00"),
            ("push", pack_pkt(MSG_MJPEG, 907, fake_jpg2, flags=FLAG_WANT_ACK)),
            ("check", lambda e: mid30a2.append((dict(e.lcd_layer_en), e.vbuf_states(), len(e.allocs)))),
            ("disconnect",),
        ],
        allow_init=1,
    )
    acks30a2 = {p[2]: (p[3][0], p[3][1]) for p in parse_pkts(bytes(env30a2.tx_buf)) if p[0] == MSG_ACK}
    assert acks30a2[907] == (MSG_MJPEG, 3), f"Expected ERR_BUSY(3) on anim_done=0 MJPEG: {acks30a2}"
    assert mid30a2 == [({0: 0, 1: 1}, (0, 0), 0)], mid30a2

    # 30b) H.264 overlay active -> REG_ANIM_DONE drops 1->0 -> present_nv12 hides Layer 0 & returns ERR_BUSY,
    # service_timers calls MOD_OP_STOP_VIDEO & pushes anim_done=0 telemetry, MOD_OP_PING does NOT keep display alive
    mid30b = []
    env30b = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 910, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(910, 7, after_pkts=[
                pack_pkt(MSG_MOD_CALL, 920, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs),
            ])),
            ("check", lambda e: mid30b.append(("h264_on", dict(e.lcd_layer_en)))),
            # IG OFF clears REG_ANIM_DONE -> 0; host sends another frame + ping
            ("mem_write", 0x22080108, b"\x00"),
            ("push", pack_pkt(MSG_MOD_CALL, 921, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs)),
            ("check", lambda e: mid30b.append(("after_frame_igoff", dict(e.lcd_layer_en)))),
            # Re-test idle cutoff when no frame arrives after IG OFF (only MOD_OP_PING)
            ("mem_write", 0x22080108, b"\x01"),
            ("push", pack_pkt(MSG_MOD_CALL, 922, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs)),
            ("check", lambda e: mid30b.append(("h264_on2", dict(e.lcd_layer_en)))),
            ("mem_write", 0x22080108, b"\x00"),
            ("push", pack_pkt(MSG_MOD_CALL, 923, struct.pack("<II", MOD_OP_PING, 0))),
            ("idle", 1),
            ("check", lambda e: mid30b.append(("after_ping_igoff", dict(e.lcd_layer_en)))),
            ("push", pack_pkt(MSG_MOD_CALL, 924, struct.pack("<II", MOD_OP_PING, 0))),
            ("push", pack_pkt(MSG_MOD_UNLOAD, 925)),
            ("disconnect",),
        ],
        allow_init=1,
    )
    pkts30b = parse_pkts(bytes(env30b.tx_buf))
    acks30b = {p[2]: (p[3][0], p[3][1]) for p in pkts30b if p[0] == MSG_ACK}
    assert acks30b[920] == (MSG_MOD_CALL, 0)
    assert acks30b[921] == (MSG_MOD_CALL, 3), f"Expected ERR_BUSY(3) on present_nv12 when anim_done=0: {acks30b[921]}"
    assert acks30b[922] == (MSG_MOD_CALL, 0)
    assert mid30b[0] == ("h264_on", {0: 1, 1: 0}), mid30b
    assert mid30b[1] == ("after_frame_igoff", {0: 0, 1: 1}), mid30b
    assert mid30b[2] == ("h264_on2", {0: 1, 1: 0}), mid30b
    assert mid30b[3] == ("after_ping_igoff", {0: 0, 1: 1}), mid30b
    ping30b = [struct.unpack("<8I", p[3]) for p in pkts30b if p[0] == MSG_MOD_DATA and p[2] == 924][0]
    assert ping30b[4] >= 1, f"Expected MOD_OP_STOP_VIDEO called on IG-OFF, got stop_cnt={ping30b[4]}"
    telems30b = [p[3] for p in pkts30b if p[0] == MSG_TELEM]
    assert any(t[52] == 0 for t in telems30b), "Expected immediate anim_done=0 telemetry in H.264 mode"
    assert len(env30b.allocs) == 0
    print("[PASS 30/31] IG-OFF (REG_ANIM_DONE 1->0) immediate Layer 1 restore + PING guard + immediate telemetry (MJPEG & H.264)")

    # Test 31: H.264 overlay mid-frame TCP stall (recv_exact got>0 && got<need) watchdog abort & immediate IG-OFF/allow_disp=0 cutoff
    # 31a) Partial MSG_MOD_CALL payload stalls >3s while H.264 is displaying -> MUST fire STOP_VIDEO, restore Layer 1, close socket, 0 leaks
    partial_mod_hdr = struct.pack("<IBBHIII", XG10_MAGIC, 1, MSG_MOD_CALL, 0, 950, 4096, 0)
    env31a = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 940, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(940, 11, after_pkts=[
                pack_pkt(MSG_MOD_CALL, 945, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs),
            ])),
            # Send header + only 100 bytes of 4096-byte payload, then stall >3s (no FIN/RST)
            ("push", partial_mod_hdr + b"\x11" * 100),
            ("tick", 3100),
            ("idle", 1),
        ],
        allow_init=1,
    )
    assert env31a.sock_closed == 1, "Mid-frame H.264 stall must abort recv_exact and close socket"
    assert env31a.lcd_layer_en == {0: 0, 1: 1}, f"Mid-frame H.264 stall left Layer 0 ON: {env31a.lcd_layer_en}"
    assert len(env31a.allocs) == 0, f"Mid-frame H.264 stall leaked heap: {env31a.allocs}"

    # 31b) Mid-packet IG-OFF (REG_ANIM_DONE -> 0) hides Layer 0 IMMEDIATELY (<3s) before stall watchdog closes socket
    mid31b = []
    env31b = run_task_scenario(
        upd,
        [
            ("push", pack_pkt(MSG_MOD_ALLOC, 960, struct.pack("<II", smoke_meta["mem_size"], 4096))),
            ("check", make_upload_callback(960, 12, after_pkts=[
                pack_pkt(MSG_MOD_CALL, 965, struct.pack("<II", SMOKE_OP_FAKE_NV12, 0) + nv12_addrs),
            ])),
            ("push", partial_mod_hdr + b"\x22" * 100),
            ("mem_write", 0x22080108, b"\x00"),
            ("idle", 2),
            ("check", lambda e: mid31b.append(("mid_pkt_igoff", dict(e.lcd_layer_en), e.sock_closed))),
            ("tick", 3100),
            ("idle", 1),
        ],
        allow_init=1,
    )
    assert mid31b == [("mid_pkt_igoff", {0: 0, 1: 1}, 0)], f"Expected immediate Layer 1 restore mid-packet before 3s disconnect: {mid31b}"
    assert env31b.sock_closed == 1 and env31b.lcd_layer_en == {0: 0, 1: 1} and len(env31b.allocs) == 0
    print("[PASS 31/31] H.264 overlay mid-frame stall 3s abort + immediate mid-packet IG-OFF Layer 1 restore (0 leaks)")

    print("\nF510S_VID10010_V119_OVERLAY_UNICORN_31_OF_31_ALL_PASS")


if __name__ == "__main__":
    main()
