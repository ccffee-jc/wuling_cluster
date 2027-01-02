#!/usr/bin/env python3
"""
Build F510S (五菱星光 S) V1.19 (v3) RAM Overlay & H.264 upgrade package (based on V1.17-v2).
Strictly based on the official unmodified F510S V1.05 firmware package in ../f510s_starlight_s/orig_base/.
Outputs build/F510S_vid10010_v119_v3.zip along with mod_smoke.wmod and mod_h264.wmod without modifying ../f510s_starlight_s/ or ../f510s_starlight_s_v2/.

Includes a strict build-time ARMv7-A baseline ISA auditor ensuring zero invalid, Thumb,
VFP/NEON, ARMv7VE (udiv/sdiv), ARMv8, or privileged instructions are emitted.
"""
from __future__ import annotations
import hashlib
import os
import re
import shutil
import struct
import subprocess
import zipfile
from pathlib import Path

PROJ = Path(__file__).resolve().parent
BASE_F510S_DIR = PROJ.parent / "f510s_starlight_s"
ORIG_BASE_DIR = BASE_F510S_DIR / "orig_base"
BUILD_DIR = PROJ / "build"

BASE_VA = 0x20000000
FW_FILE_OFF = 0x00040000
HOOK1_VA = 0x2006BFB0
HOOK1_ORIG_INSN = 0xEB00841A  # bl 0x2008D020
HOOK2_VA = 0x200C0350
HOOK2_ORIG_INSN = 0xEBFE8BFD  # bl 0x2006334C (fb_push_ready)
HOOK3_VA = 0x201924C4
HOOK3_ORIG_INSN = 0xEBFFFB0A  # bl 0x201910F4 (update_subpages)
PATCH_VA = 0x20289000
RX_SIZE = 0x00004000
CTRL_VA = PATCH_VA + RX_SIZE          # 0x2028D000
SPLASH_VA = CTRL_VA + 0x00001000      # 0x2028E000
SPLASH_MAGIC = 0x484C5053  # "SPLH"
SPLASH_DURATION_MS = 2000
SPLASH_DARK_JPG = BASE_F510S_DIR / "assets" / "splash_previews" / "splash_styleA_dark.jpg"
SPLASH_LIGHT_JPG = BASE_F510S_DIR / "assets" / "splash_previews" / "splash_styleA_light.jpg"
NEW_FW_SIZE = 0x0029C000  # RX code 0x20289000..0x2028CFFF + RW ctrl 0x2028D000 + Style A dark/light JPEGs @ 0x2028E000..0x2029BFFF

ORIG_UPDATE_BIN_MD5 = "975d8d1caebc6515217837f820991339"
ORIG_MCUAPP_BIN_MD5 = "830d2f32a6117b6ed973e0bd685e71ae"

TARGET_VERSION = "V1.19"
OUT_BIN_NAME = "update_vid10010_v119_overlay.bin"
OUT_ZIP_NAME = "F510S_vid10010_v119_v3.zip"

_CRC_MPEG2_TBL: tuple[int, ...] | None = None

# Strict ARMv7-A baseline (no IDIV/ARMv7VE, no VFP/NEON, no Thumb, no privileged ops)
_ARM_CONDS = ("eq", "ne", "cs", "hs", "cc", "lo", "mi", "pl", "vs", "vc", "hi", "ls", "ge", "lt", "gt", "le", "al")
_ALLOWED_BASE_MNEMONICS = frozenset({
    # Data processing
    "adc", "add", "and", "asr", "bic", "cmn", "cmp", "eor", "lsl", "lsr",
    "mov", "movw", "movt", "mvn", "nop", "orn", "orr", "ror", "rrx",
    "rsb", "rsc", "sbc", "sub", "teq", "tst",
    # Multiply (ARMv7-A integer)
    "mla", "mls", "mul", "smull", "umull", "smlal", "umlal",
    # Bitfield / extend / count
    "bfc", "bfi", "clz", "sbfx", "sxtb", "sxth", "ubfx", "uxtb", "uxth",
    # Branch
    "b", "bl", "blx", "bx",
    # Load / Store (integer)
    "ldm", "ldmia", "ldmib", "ldmda", "ldmdb", "ldmfd",
    "ldr", "ldrb", "ldrd", "ldrh", "ldrsb", "ldrsh",
    "pop", "push",
    "stm", "stmia", "stmib", "stmda", "stmdb", "stmfd",
    "str", "strb", "strd", "strh",
})
_FORBIDDEN_MNEMONIC_PREFIXES = (
    "udiv", "sdiv", "v", "fld", "fst", "fadd", "fsub", "fmul", "fdiv",
    "mcr", "mrc", "cdp", "ldc", "stc", "msr", "mrs", "cps", "svc", "swi",
    "smc", "hvc", "eret", "bkpt", "udf", "wfi", "wfe", "sev", "lda", "stl",
    "crc32", "aes", "sha", "rbit", "rev",
)


def _strip_arm_mnemonic(mnemonic: str) -> str:
    m = mnemonic.lower()
    if m in _ALLOWED_BASE_MNEMONICS:
        return m
    # Try stripping optional trailing condition code and/or 's' flag
    candidates = [m]
    for cond in _ARM_CONDS:
        if m.endswith(cond) and len(m) > len(cond):
            stem = m[: -len(cond)]
            candidates.append(stem)
            if stem.endswith("s") and len(stem) > 1:
                candidates.append(stem[:-1])
    if m.endswith("s") and len(m) > 1:
        candidates.append(m[:-1])
    for c in candidates:
        if c in _ALLOWED_BASE_MNEMONICS:
            return c
    return m


def audit_arm_isa(objdump_exe: str, elf_path: Path) -> tuple[int, list[str]]:
    """Disassemble every instruction in .text and enforce strict ARMv7-A baseline ISA."""
    dis = subprocess.check_output([objdump_exe, "-d", str(elf_path)], text=True)
    insn_count = 0
    seen_mnemonics: set[str] = set()
    errors: list[str] = []

    for line in dis.splitlines():
        m = re.match(r"^\s*([0-9a-fA-F]+):\t([0-9a-fA-F ]+?)\s*\t(\S+)(.*)$", line)
        if not m:
            continue
        addr_hex, raw_hex, mnemonic, operands = m.group(1), m.group(2).strip(), m.group(3), m.group(4)
        addr = int(addr_hex, 16)
        if mnemonic in (".word", ".short", ".byte"):
            continue
        insn_count += 1
        seen_mnemonics.add(mnemonic)

        # 1. Must be 32-bit ARM instruction (single 8-hex-digit word) at 4-byte aligned address
        if (addr & 3) != 0 or not re.fullmatch(r"[0-9a-fA-F]{8}", raw_hex):
            errors.append(f"Non-ARM32 / unaligned instruction @0x{addr:08X}: {raw_hex} {mnemonic}{operands}")
            continue

        # 2. Reject any undefined / unpredictable disassembly
        low_line = line.lower()
        if "undefined" in low_line or "unpredictable" in low_line or "illegal" in low_line:
            errors.append(f"Undefined/unpredictable encoding @0x{addr:08X}: {line.strip()}")
            continue

        # 3. Check forbidden prefixes & strict ARMv7-A baseline whitelist
        base = _strip_arm_mnemonic(mnemonic)
        if base not in _ALLOWED_BASE_MNEMONICS:
            errors.append(f"Disallowed mnemonic '{mnemonic}' (base='{base}') @0x{addr:08X}: {line.strip()}")
            continue
        for bad_pfx in _FORBIDDEN_MNEMONIC_PREFIXES:
            if mnemonic.lower().startswith(bad_pfx) and base not in _ALLOWED_BASE_MNEMONICS:
                errors.append(f"Forbidden ISA prefix '{bad_pfx}' @0x{addr:08X}: {line.strip()}")
                continue

        # 4. Reject immediate BLX (unconditional Thumb switch: 0xFAxxxxxx/0xFBxxxxxx); allow only BLX Rm (0x?12FFF3x)
        word = int(raw_hex, 16)
        if base == "blx" and (word & 0x0FFFFFF0) != 0x012FFF30:
            errors.append(f"Immediate BLX (Thumb switch) @0x{addr:08X}: {line.strip()}")

    assert insn_count > 0, "ISA audit found 0 instructions!"
    assert not errors, "ARMv7-A ISA audit FAILED:\n" + "\n".join(errors[:20])
    return insn_count, sorted(seen_mnemonics)


def _find_exe(bin_dir: Path, name: str) -> Path | None:
    for cand in (bin_dir / f"{name}.exe", bin_dir / name):
        if cand.is_file():
            return cand
    return None


def _detect_arm_toolchain() -> dict[str, object]:
    gnu_cc = shutil.which("arm-linux-gnueabihf-gcc")
    gnu_objdump = shutil.which("arm-linux-gnueabihf-objdump")
    gnu_objcopy = shutil.which("arm-linux-gnueabihf-objcopy")
    if gnu_cc and gnu_objdump and gnu_objcopy:
        return {
            "kind": "gnu",
            "cc": gnu_cc,
            "ld": gnu_cc,
            "objdump": gnu_objdump,
            "objcopy": gnu_objcopy,
        }

    cand_bins: list[Path] = []
    if os.environ.get("ANDROID_NDK_BIN"):
        cand_bins.append(Path(os.environ["ANDROID_NDK_BIN"]))
    ndk_roots: list[Path] = []
    for var in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "NDK_HOME"):
        if os.environ.get(var):
            ndk_roots.append(Path(os.environ[var]))
    sdk_roots: list[Path] = []
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(var):
            sdk_roots.append(Path(os.environ[var]))
    if os.environ.get("LOCALAPPDATA"):
        sdk_roots.append(Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk")
    for sdk in sdk_roots:
        ndk_parent = sdk / "ndk"
        if ndk_parent.is_dir():
            ndk_roots.extend(sorted(ndk_parent.iterdir(), reverse=True))
    for ndk in ndk_roots:
        prebuilt = ndk / "toolchains" / "llvm" / "prebuilt"
        if prebuilt.is_dir():
            for p in sorted(prebuilt.iterdir(), reverse=True):
                b = p / "bin"
                if b.is_dir():
                    cand_bins.append(b)

    for bin_dir in cand_bins:
        cc = _find_exe(bin_dir, "clang")
        ld = _find_exe(bin_dir, "ld.lld")
        objdump = _find_exe(bin_dir, "llvm-objdump")
        objcopy = _find_exe(bin_dir, "llvm-objcopy")
        if cc and ld and objdump and objcopy:
            return {
                "kind": "llvm",
                "cc": str(cc),
                "ld": str(ld),
                "objdump": str(objdump),
                "objcopy": str(objcopy),
            }

    clang = shutil.which("clang")
    lld = shutil.which("ld.lld")
    llvm_objdump = shutil.which("llvm-objdump")
    llvm_objcopy = shutil.which("llvm-objcopy")
    if clang and lld and llvm_objdump and llvm_objcopy:
        return {
            "kind": "llvm",
            "cc": clang,
            "ld": lld,
            "objdump": llvm_objdump,
            "objcopy": llvm_objcopy,
        }

    raise RuntimeError(
        "No ARMv7 cross toolchain found: install arm-linux-gnueabihf-gcc or Android NDK clang/ld.lld."
    )


def _find_sym_va(nm_out: str, sym_name: str) -> int | None:
    for ln in nm_out.splitlines():
        parts = ln.split()
        if len(parts) >= 2 and parts[-1] == sym_name:
            return int(parts[0], 16)
    return None


def _get_crc_mpeg2_table() -> tuple[int, ...]:
    global _CRC_MPEG2_TBL
    if _CRC_MPEG2_TBL is None:
        tbl = []
        for i in range(256):
            c = i << 24
            for _ in range(8):
                c = (((c << 1) ^ 0x04C11DB7) & 0xFFFFFFFF) if (c & 0x80000000) else ((c << 1) & 0xFFFFFFFF)
            tbl.append(c)
        _CRC_MPEG2_TBL = tuple(tbl)
    return _CRC_MPEG2_TBL


def crc32_mpeg2_py(buf: bytes | bytearray) -> int:
    tbl = _get_crc_mpeg2_table()
    c = 0xFFFFFFFF
    for b in buf:
        c = ((c << 8) & 0xFFFFFFFF) ^ tbl[((c >> 24) ^ b) & 0xFF]
    return c


def ensure_crc_helper() -> Path | None:
    gcc = shutil.which("gcc")
    if not gcc:
        return None
    helper = BUILD_DIR / ("_crc_mpeg2.exe" if os.name == "nt" else "_crc_mpeg2")
    if not helper.exists():
        src = PROJ / "src" / "crc_mpeg2.c"
        subprocess.check_call([gcc, "-O2", str(src), "-o", str(helper)])
    return helper


def fast_crc32_mpeg2(buf: bytearray) -> int:
    helper = ensure_crc_helper()
    if helper is None:
        return crc32_mpeg2_py(buf)
    tmp = BUILD_DIR / "_crc_tmp_probe.bin"
    tmp.write_bytes(buf)
    try:
        out = subprocess.check_output([str(helper), str(tmp)], text=True).strip()
    finally:
        if tmp.exists():
            tmp.unlink()
    return int(out, 16)


def md5_bytes(data: bytes) -> str:
    return hashlib.md5(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""):
            h.update(ch)
    return h.hexdigest()


def encode_arm_bl(src_va: int, dst_va: int) -> int:
    delta = dst_va - (src_va + 8)
    assert delta % 4 == 0
    imm24 = (delta >> 2) & 0x00FFFFFF
    return 0xEB000000 | imm24


def load_orig_binaries() -> tuple[bytes, bytes]:
    inst_zip = ORIG_BASE_DIR / "instrument.zip"
    assert inst_zip.is_file(), f"Missing official base archive: {inst_zip}"
    with zipfile.ZipFile(inst_zip, "r") as zf:
        orig_upd = zf.read("update.bin")
        orig_mcu = zf.read("mcuapp.bin")
    assert md5_bytes(orig_upd) == ORIG_UPDATE_BIN_MD5, "Official update.bin MD5 mismatch!"
    assert md5_bytes(orig_mcu) == ORIG_MCUAPP_BIN_MD5, "Official mcuapp.bin MD5 mismatch!"
    return orig_upd, orig_mcu


def compile_patch() -> tuple[bytes, int, int]:
    BUILD_DIR.mkdir(parents=True, exist_ok=True)
    c_src = PROJ / "src" / "vid10010.c"
    ld_src = PROJ / "src" / "vid10010.ld"
    obj = BUILD_DIR / "vid10010.o"
    elf = BUILD_DIR / "vid10010.elf"
    raw = BUILD_DIR / "vid10010.bin"

    tc = _detect_arm_toolchain()
    print(f"[TC] Using {tc['kind']} toolchain: cc={tc['cc']}")
    if tc["kind"] == "gnu":
        subprocess.check_call([
            str(tc["cc"]),
            "-marm", "-march=armv7-a", "-msoft-float", "-mno-unaligned-access",
            "-Os", "-Wall", "-Wextra", "-Werror",
            "-ffreestanding", "-fno-builtin", "-fno-pic", "-fno-pie",
            "-fno-stack-protector", "-fno-asynchronous-unwind-tables",
            "-c", str(c_src), "-o", str(obj),
        ])
        subprocess.check_call([
            str(tc["ld"]),
            "-marm", "-march=armv7-a", "-msoft-float",
            "-static", "-nostdlib", "-Wl,--build-id=none", "-T", str(ld_src),
            str(obj), "-o", str(elf),
        ])
    else:
        subprocess.check_call([
            str(tc["cc"]),
            "--target=armv7a-linux-gnueabi",
            "-marm", "-march=armv7-a", "-mfloat-abi=soft", "-mno-unaligned-access",
            "-Os", "-Wall", "-Wextra", "-Werror",
            "-ffreestanding", "-fno-builtin", "-fno-pic", "-fno-pie",
            "-fno-stack-protector", "-fno-asynchronous-unwind-tables",
            "-fno-exceptions", "-fno-unwind-tables",
            "-c", str(c_src), "-o", str(obj),
        ])
        subprocess.check_call([
            str(tc["ld"]),
            "--build-id=none", "-nostdlib", "-static",
            "-T", str(ld_src),
            str(obj), "-o", str(elf),
        ])

    sec = subprocess.check_output([str(tc["objdump"]), "-h", str(elf)], text=True)
    for bad_sec in (".interp", ".dynamic", ".got", ".rel.", ".data", ".bss"):
        assert bad_sec not in sec, f"Unexpected section {bad_sec} in ELF:\n{sec}"
    nm = subprocess.check_output([str(tc["objdump"]), "-t", str(elf)], text=True)
    assert "*UND*" not in nm, f"Undefined symbols in ELF:\n{nm}"
    entry_va = _find_sym_va(nm, "hook_ncmlog_init")
    assert entry_va == PATCH_VA, f"Bad entry VA: {entry_va}"
    hook2_dst_va = _find_sym_va(nm, "hook_fb_push_ready")
    assert hook2_dst_va is not None and PATCH_VA < hook2_dst_va < CTRL_VA, f"Bad hook_fb_push_ready VA: {hook2_dst_va}"
    hook3_dst_va = _find_sym_va(nm, "hook_subpage_update")
    assert hook3_dst_va is not None and PATCH_VA < hook3_dst_va < CTRL_VA, f"Bad hook_subpage_update VA: {hook3_dst_va}"

    insn_cnt, mnems = audit_arm_isa(str(tc["objdump"]), elf)
    print(f"[ISA] ARMv7-A baseline audit PASS: {insn_cnt} ARM32 insns, {len(mnems)} unique mnemonics (0 Thumb/VFP/IDIV/priv)")

    subprocess.check_call([str(tc["objcopy"]), "-O", "binary", str(elf), str(raw)])
    code = raw.read_bytes()
    assert 0 < len(code) <= RX_SIZE, f"Patch code size exceeds {RX_SIZE // 1024} KB RX region: {len(code)}"
    print(f"[OK] Compiled pure-RX vid10010.bin: {len(code)} bytes @ 0x{PATCH_VA:08X} (limit={RX_SIZE}B, fb_hook=0x{hook2_dst_va:08X}, subpage_hook=0x{hook3_dst_va:08X})")
    return code, hook2_dst_va, hook3_dst_va


def make_upgrade_zip(out_zip: Path, target_version: str, mcuapp_bytes: bytes, update_bytes: bytes):
    orig_cfg = (ORIG_BASE_DIR / "update_config.txt").read_bytes()
    assert b'"targetVersion": "V1.05"' in orig_cfg
    assert b"\r\n" in orig_cfg
    new_cfg = orig_cfg.replace(b'"targetVersion": "V1.05"', f'"targetVersion": "{target_version}"'.encode("ascii"))
    orig_ver = (ORIG_BASE_DIR / "instrument_versions.txt").read_bytes()

    inst_zip_path = BUILD_DIR / f"_inst_probe_{target_version}.zip"
    with zipfile.ZipFile(inst_zip_path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        zf.writestr("mcuapp.bin", mcuapp_bytes)
        zf.writestr("update.bin", update_bytes)
    inst_bytes = inst_zip_path.read_bytes()
    inst_md5 = md5_bytes(inst_bytes).upper().encode("ascii")

    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        dir_info = zipfile.ZipInfo("update/")
        dir_info.external_attr = (0o40755 << 16) | 0x10
        zf.writestr(dir_info, b"")
        zf.writestr("update/instrument.zip", inst_bytes, compress_type=zipfile.ZIP_DEFLATED)
        zf.writestr("update/instrument_versions.txt", orig_ver, compress_type=zipfile.ZIP_STORED)
        zf.writestr("update/md5.txt", inst_md5, compress_type=zipfile.ZIP_STORED)
        zf.writestr("update/update_config.txt", new_cfg, compress_type=zipfile.ZIP_DEFLATED)

    print(f"[PKG] {out_zip.name}")
    print(f"      size={out_zip.stat().st_size} B  sha256={sha256_file(out_zip)}")
    print(f"      instrument.zip md5={inst_md5.decode()}  update.bin md5={md5_bytes(update_bytes)}")


def main():
    BUILD_DIR.mkdir(parents=True, exist_ok=True)
    orig_upd, orig_mcu = load_orig_binaries()

    chk_orig = bytearray(orig_upd)
    orig_crc = struct.unpack_from("<I", chk_orig, 0x0C)[0]
    struct.pack_into("<I", chk_orig, 0x0C, 0)
    assert fast_crc32_mpeg2(chk_orig) == orig_crc
    print(f"[OK] Verified official orig update.bin CRC=0x{orig_crc:08X}")

    patch_code, hook2_dst_va, hook3_dst_va = compile_patch()

    patched = bytearray(orig_upd)
    hook1_off = FW_FILE_OFF + (HOOK1_VA - BASE_VA)
    cur_insn = struct.unpack_from("<I", patched, hook1_off)[0]
    assert cur_insn == HOOK1_ORIG_INSN
    new_insn = encode_arm_bl(HOOK1_VA, PATCH_VA)
    struct.pack_into("<I", patched, hook1_off, new_insn)
    print(f"[OK] Patched Hook1 @0x{HOOK1_VA:08X}: 0x{cur_insn:08X} -> 0x{new_insn:08X} (bl 0x{PATCH_VA:08X})")

    hook2_off = FW_FILE_OFF + (HOOK2_VA - BASE_VA)
    cur_insn2 = struct.unpack_from("<I", patched, hook2_off)[0]
    assert cur_insn2 == HOOK2_ORIG_INSN, f"Bad Hook2 orig insn: 0x{cur_insn2:08X}"
    new_insn2 = encode_arm_bl(HOOK2_VA, hook2_dst_va)
    struct.pack_into("<I", patched, hook2_off, new_insn2)
    print(f"[OK] Patched Hook2 @0x{HOOK2_VA:08X}: 0x{cur_insn2:08X} -> 0x{new_insn2:08X} (bl 0x{hook2_dst_va:08X})")

    hook3_off = FW_FILE_OFF + (HOOK3_VA - BASE_VA)
    cur_insn3 = struct.unpack_from("<I", patched, hook3_off)[0]
    assert cur_insn3 == HOOK3_ORIG_INSN, f"Bad Hook3 orig insn: 0x{cur_insn3:08X}"
    new_insn3 = encode_arm_bl(HOOK3_VA, hook3_dst_va)
    struct.pack_into("<I", patched, hook3_off, new_insn3)
    print(f"[OK] Patched Hook3 @0x{HOOK3_VA:08X}: 0x{cur_insn3:08X} -> 0x{new_insn3:08X} (bl 0x{hook3_dst_va:08X})")

    cave_start = FW_FILE_OFF + (PATCH_VA - BASE_VA)
    cave_end = FW_FILE_OFF + NEW_FW_SIZE
    assert all(b in (0x00, 0xFF) for b in patched[cave_start:cave_end]), "Target cave not empty!"
    patched[cave_start:cave_end] = b"\x00" * (cave_end - cave_start)
    patched[cave_start : cave_start + len(patch_code)] = patch_code

    dark_jpg = SPLASH_DARK_JPG.read_bytes()
    light_jpg = SPLASH_LIGHT_JPG.read_bytes()
    assert dark_jpg[:2] == b"\xFF\xD8" and light_jpg[:2] == b"\xFF\xD8"
    dark_va = SPLASH_VA + 0x40
    light_va = (dark_va + len(dark_jpg) + 0x3F) & ~0x3F
    splash_end_va = light_va + len(light_jpg)
    assert splash_end_va <= BASE_VA + NEW_FW_SIZE, f"Splash overflows NEW_FW_SIZE: 0x{splash_end_va:08X}"
    splash_hdr = struct.pack("<6I", SPLASH_MAGIC, dark_va, len(dark_jpg), light_va, len(light_jpg), SPLASH_DURATION_MS)
    sh_off = FW_FILE_OFF + (SPLASH_VA - BASE_VA)
    d_off = FW_FILE_OFF + (dark_va - BASE_VA)
    l_off = FW_FILE_OFF + (light_va - BASE_VA)
    patched[sh_off : sh_off + len(splash_hdr)] = splash_hdr
    patched[d_off : d_off + len(dark_jpg)] = dark_jpg
    patched[l_off : l_off + len(light_jpg)] = light_jpg
    print(f"[OK] Embedded Style A splash @0x{SPLASH_VA:08X}: dark={len(dark_jpg)}B @0x{dark_va:08X}, light={len(light_jpg)}B @0x{light_va:08X}, dur={SPLASH_DURATION_MS}ms")

    assert struct.unpack_from("<I", patched, 0x20)[0] == 0x00288099
    struct.pack_into("<I", patched, 0x20, NEW_FW_SIZE)

    struct.pack_into("<I", patched, 0x0C, 0)
    new_crc = fast_crc32_mpeg2(patched)
    struct.pack_into("<I", patched, 0x0C, new_crc)
    print(f"[OK] Recomputed UPDF CRC: 0x{orig_crc:08X} -> 0x{new_crc:08X}")

    # Strict byte-level invariance checks
    assert len(patched) == len(orig_upd)
    assert patched[0x000000:0x00000C] == orig_upd[0x000000:0x00000C]
    assert patched[0x000010:0x000020] == orig_upd[0x000010:0x000020]
    assert patched[0x000024:0x040000] == orig_upd[0x000024:0x040000], "Bootloader / UPDF table modified!"
    assert patched[0x040000:hook1_off] == orig_upd[0x040000:hook1_off]
    assert patched[hook1_off + 4 : hook2_off] == orig_upd[hook1_off + 4 : hook2_off]
    assert patched[hook2_off + 4 : hook3_off] == orig_upd[hook2_off + 4 : hook3_off]
    assert patched[hook3_off + 4 : cave_start] == orig_upd[hook3_off + 4 : cave_start]
    assert patched[cave_end:0x3C0000] == orig_upd[cave_end:0x3C0000]
    assert patched[0x3C0000:] == orig_upd[0x3C0000:], "BANI/ROMA must be 100% untouched!"

    patched_bin_path = BUILD_DIR / OUT_BIN_NAME
    patched_bin_path.write_bytes(patched)

    out_zip = BUILD_DIR / OUT_ZIP_NAME
    make_upgrade_zip(out_zip, TARGET_VERSION, orig_mcu, bytes(patched))

    # Also build and ISA-audit the relocatable RAM modules (.wmod)
    build_wmod("smoke_test", [PROJ / "modules" / "smoke_test" / "mod_smoke.c"], BUILD_DIR / "mod_smoke.wmod", rx_hint=4096)
    build_wmod("h264_dec", [PROJ / "modules" / "h264_dec" / "mod_h264.c"], BUILD_DIR / "mod_h264.wmod", rx_hint=131072)
    print(f"[ALL PASS] {TARGET_VERSION} ({OUT_ZIP_NAME}) + mod_smoke.wmod + mod_h264.wmod built cleanly with strict ARMv7-A ISA audit.")


def build_wmod(name: str, src_files: list[Path], out_wmod: Path, rx_hint: int = 4096) -> Path:
    cc = shutil.which("arm-linux-gnueabihf-gcc") or shutil.which("arm-none-eabi-gcc")
    objdump = shutil.which("arm-linux-gnueabihf-objdump") or shutil.which("arm-none-eabi-objdump")
    assert cc and objdump, "Missing ARM32 cross toolchain"
    ld_script = PROJ / "modules" / "mod_common.ld"
    objs: list[Path] = []
    for src in src_files:
        obj = BUILD_DIR / f"{name}_{src.stem}.o"
        subprocess.run([
            cc, "-marm", "-march=armv7-a", "-msoft-float", "-mno-unaligned-access",
            "-mword-relocations", "-Os", "-ffreestanding", "-fno-builtin",
            "-fno-pic", "-fno-pie", "-fno-stack-protector", "-fno-unwind-tables",
            "-fno-asynchronous-unwind-tables", "-fno-jump-tables",
            "-Wall", "-Wextra", "-Werror", "-c", str(src), "-o", str(obj),
        ], check=True)
        objs.append(obj)
    elf = BUILD_DIR / f"{name}.elf"
    subprocess.run([
        cc, "-marm", "-march=armv7-a", "-msoft-float", "-nostdlib", "-no-pie",
        "-Wl,-q", "-T", str(ld_script), *(str(o) for o in objs), "-lgcc", "-o", str(elf),
    ], check=True)
    subprocess.run([
        "python3", str(PROJ / "tools" / "pack_wmod.py"),
        str(elf), str(out_wmod), "--rx-hint", str(rx_hint), "--objdump", objdump,
    ], check=True)
    return out_wmod


if __name__ == "__main__":
    main()
