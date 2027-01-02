#!/usr/bin/env python3
"""
Pack a freestanding ARMv7-A --emit-relocs ELF (linked at VA 0x00000000 with -mword-relocations)
into a relocatable .wmod bundle, with strict ARMv7-A baseline ISA auditing.

.wmod binary layout (little-endian):
  0x00: u32 magic       = 0x444F4D57 ("WMOD")
  0x04: u32 version     = 1
  0x08: u32 entry_off   (4-byte aligned entry offset inside image)
  0x0C: u32 image_size  (bytes of .text + .rodata + .data)
  0x10: u32 mem_size    (total RAM needed: image_size + .bss, 16-byte aligned)
  0x14: u32 rx_hint     (suggested rx_buf size for MSG_MOD_ALLOC)
  0x18: u32 reloc_count (number of u32 R_ARM_ABS32 offsets following header)
  0x1C: u32 flags       (reserved = 0)
  0x20: u32 reloc_offsets[reloc_count]
  ... : u8  image_bytes[image_size]
"""
from __future__ import annotations
import argparse
import re
import struct
import subprocess
import zlib
from pathlib import Path

WMOD_MAGIC = 0x444F4D57  # "WMOD"
WMOD_VERSION = 1

# Strict ARMv7-A baseline ISA whitelist (matches build_vid10010.py)
_ARM_CONDS = ("eq", "ne", "cs", "hs", "cc", "lo", "mi", "pl", "vs", "vc", "hi", "ls", "ge", "lt", "gt", "le", "al")
_ALLOWED_BASE_MNEMONICS = frozenset({
    "adc", "add", "and", "asr", "bic", "cmn", "cmp", "eor", "lsl", "lsr",
    "mov", "movw", "movt", "mvn", "nop", "orn", "orr", "ror", "rrx",
    "rsb", "rsc", "sbc", "sub", "teq", "tst",
    "mla", "mls", "mul", "smull", "umull", "smlal", "umlal",
    "bfc", "bfi", "clz", "sbfx", "sxtb", "sxth", "sxtab", "sxtah", "ubfx", "uxtb", "uxth", "uxtab", "uxtah",
    "b", "bl", "blx", "bx",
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

# ARM ELF relocation type IDs
R_ARM_NONE = 0
R_ARM_PC24 = 1
R_ARM_ABS32 = 2
R_ARM_REL32 = 3
R_ARM_CALL = 28
R_ARM_JUMP24 = 29
R_ARM_TARGET1 = 38
R_ARM_V4BX = 40
R_ARM_PREL31 = 42

PCREL_OR_NOP_RELOCS = {R_ARM_NONE, R_ARM_PC24, R_ARM_REL32, R_ARM_CALL, R_ARM_JUMP24, R_ARM_V4BX, R_ARM_PREL31}
ABS32_RELOCS = {R_ARM_ABS32, R_ARM_TARGET1}

SHT_SYMTAB = 2
SHT_REL = 9
SHT_RELA = 4
SHN_UNDEF = 0
SHN_ABS = 0xFFF1


def _strip_arm_mnemonic(mnemonic: str) -> str:
    m = mnemonic.lower()
    if m in _ALLOWED_BASE_MNEMONICS:
        return m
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

        if (addr & 3) != 0 or not re.fullmatch(r"[0-9a-fA-F]{8}", raw_hex):
            errors.append(f"Non-ARM32 / unaligned insn @0x{addr:08X}: {raw_hex} {mnemonic}{operands}")
            continue
        word = int(raw_hex, 16)
        if (word >> 28) == 0xF:
            errors.append(f"Unconditional/NEON/BLX-imm insn @0x{addr:08X}: 0x{word:08X} {mnemonic}{operands}")
            continue
        low_m = mnemonic.lower()
        if low_m.startswith(_FORBIDDEN_MNEMONIC_PREFIXES):
            errors.append(f"Forbidden insn @0x{addr:08X}: {mnemonic}{operands}")
            continue
        base_m = _strip_arm_mnemonic(low_m)
        if base_m not in _ALLOWED_BASE_MNEMONICS:
            errors.append(f"Non-whitelisted insn @0x{addr:08X}: {mnemonic} (base={base_m}){operands}")
            continue
        if base_m == "blx" and (word & 0x0FFFFFF0) != 0x012FFF30:
            errors.append(f"Non-register BLX @0x{addr:08X}: 0x{word:08X} {mnemonic}{operands}")

    if insn_count == 0:
        errors.append("No instructions found in ELF disassembly")
    if errors:
        raise RuntimeError("ARMv7-A ISA audit FAILED:\n  " + "\n  ".join(errors[:20]))
    return insn_count, sorted(seen_mnemonics)


def parse_elf_relocs(elf_bytes: bytes) -> tuple[int, int, int, bytes, list[int]]:
    if elf_bytes[:4] != b"\x7fELF" or elf_bytes[4] != 1 or elf_bytes[5] != 1:
        raise ValueError("Expected 32-bit little-endian ELF")
    (e_entry, e_phoff, e_shoff, e_flags, e_ehsize, e_phentsize, e_phnum,
     e_shentsize, e_shnum, e_shstrndx) = struct.unpack_from("<IIIIHHHHHH", elf_bytes, 24)

    shdrs = []
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        sh = struct.unpack_from("<IIIIIIIIII", elf_bytes, off)
        shdrs.append({
            "idx": i, "name_off": sh[0], "type": sh[1], "flags": sh[2],
            "addr": sh[3], "offset": sh[4], "size": sh[5], "link": sh[6],
            "info": sh[7], "addralign": sh[8], "entsize": sh[9],
        })

    shstr = elf_bytes[shdrs[e_shstrndx]["offset"] : shdrs[e_shstrndx]["offset"] + shdrs[e_shstrndx]["size"]]
    for sh in shdrs:
        end = shstr.index(b"\x00", sh["name_off"])
        sh["name"] = shstr[sh["name_off"]:end].decode("ascii", "replace")

    # Find allocatable sections (.text, .rodata, .data, .bss)
    alloc_secs = [s for s in shdrs if (s["flags"] & 0x2) and s["size"] > 0]
    if not alloc_secs:
        raise ValueError("No SHF_ALLOC sections found")
    image_end = 0
    mem_end = 0
    for s in alloc_secs:
        sec_end = s["addr"] + s["size"]
        mem_end = max(mem_end, sec_end)
        if s["type"] != 8:  # != SHT_NOBITS
            image_end = max(image_end, sec_end)
    image_end = (image_end + 3) & ~3
    mem_end = (mem_end + 15) & ~15

    image = bytearray(image_end)
    for s in alloc_secs:
        if s["type"] != 8:  # PROGBITS
            image[s["addr"] : s["addr"] + s["size"]] = elf_bytes[s["offset"] : s["offset"] + s["size"]]

    # Load symbol tables
    symtabs = {}
    for s in shdrs:
        if s["type"] == SHT_SYMTAB:
            syms = []
            cnt = s["size"] // s["entsize"]
            for i in range(cnt):
                st_name, st_value, st_size, st_info, st_other, st_shndx = struct.unpack_from(
                    "<IIIBBH", elf_bytes, s["offset"] + i * s["entsize"]
                )
                syms.append((st_name, st_value, st_size, st_info, st_shndx))
            symtabs[s["idx"]] = syms

    # Collect relocations in ALLOC sections
    alloc_idx = {s["idx"] for s in alloc_secs}
    reloc_offsets: set[int] = set()
    for s in shdrs:
        if s["type"] not in (SHT_REL, SHT_RELA):
            continue
        if s["info"] not in alloc_idx:
            continue
        syms = symtabs[s["link"]]
        cnt = s["size"] // s["entsize"]
        for i in range(cnt):
            if s["type"] == SHT_REL:
                r_offset, r_info = struct.unpack_from("<II", elf_bytes, s["offset"] + i * s["entsize"])
            else:
                r_offset, r_info, _ = struct.unpack_from("<IIi", elf_bytes, s["offset"] + i * s["entsize"])
            r_type = r_info & 0xFF
            r_sym = r_info >> 8
            if r_type in PCREL_OR_NOP_RELOCS:
                continue
            if r_type in ABS32_RELOCS:
                _, st_val, _, _, st_shndx = syms[r_sym]
                if st_shndx == SHN_ABS:
                    continue
                if st_shndx == SHN_UNDEF:
                    raise RuntimeError(f"Undefined symbol relocation @0x{r_offset:08X}")
                if (r_offset & 3) != 0 or r_offset + 4 > image_end:
                    raise RuntimeError(f"Relocation offset out of range: 0x{r_offset:08X}")
                reloc_offsets.add(r_offset)
                continue
            raise RuntimeError(
                f"Unsupported relocation type {r_type} @0x{r_offset:08X} in {s['name']} "
                f"(hint: compile with -mword-relocations -fno-pic -fno-pie)"
            )

    return e_entry, image_end, mem_end, bytes(image), sorted(reloc_offsets)


def pack_wmod(elf_path: Path, out_path: Path, rx_hint: int, objdump_exe: str) -> dict:
    insn_cnt, mnemonics = audit_arm_isa(objdump_exe, elf_path)
    entry_off, image_size, mem_size, image, relocs = parse_elf_relocs(elf_path.read_bytes())
    if (entry_off & 3) != 0 or entry_off >= image_size:
        raise RuntimeError(f"Invalid entry_off=0x{entry_off:X} for image_size={image_size}")

    hdr = struct.pack(
        "<IIIIIIII",
        WMOD_MAGIC, WMOD_VERSION, entry_off, image_size, mem_size, rx_hint, len(relocs), 0
    )
    rel_blob = struct.pack(f"<{len(relocs)}I", *relocs) if relocs else b""
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(hdr + rel_blob + image)
    return {
        "entry_off": entry_off,
        "image_size": image_size,
        "mem_size": mem_size,
        "rx_hint": rx_hint,
        "reloc_count": len(relocs),
        "insn_count": insn_cnt,
        "mnemonic_count": len(mnemonics),
    }


def relocate_wmod(wmod_bytes: bytes, load_addr: int) -> tuple[bytes, dict]:
    magic, ver, entry_off, image_size, mem_size, rx_hint, reloc_count, flags = struct.unpack_from("<IIIIIIII", wmod_bytes, 0)
    if magic != WMOD_MAGIC or ver != WMOD_VERSION:
        raise ValueError(f"Invalid WMOD header: magic=0x{magic:08X} ver={ver}")
    rel_end = 32 + reloc_count * 4
    relocs = struct.unpack_from(f"<{reloc_count}I", wmod_bytes, 32) if reloc_count else ()
    img = bytearray(wmod_bytes[rel_end : rel_end + image_size])
    if len(img) != image_size:
        raise ValueError("Truncated WMOD image")
    for off in relocs:
        val = struct.unpack_from("<I", img, off)[0]
        struct.pack_into("<I", img, off, (val + load_addr) & 0xFFFFFFFF)
    crc = zlib.crc32(img) & 0xFFFFFFFF
    return bytes(img), {
        "entry_off": entry_off,
        "image_size": image_size,
        "mem_size": mem_size,
        "rx_hint": rx_hint,
        "reloc_count": reloc_count,
        "crc32": crc,
    }


def main() -> int:
    ap = argparse.ArgumentParser(description="Pack relocatable ARM32 ELF into .wmod")
    ap.add_argument("elf", type=Path)
    ap.add_argument("out", type=Path)
    ap.add_argument("--rx-hint", type=int, default=4096)
    ap.add_argument("--objdump", default="arm-linux-gnueabihf-objdump")
    args = ap.parse_args()
    info = pack_wmod(args.elf, args.out, args.rx_hint, args.objdump)
    print(
        f"[WMOD] {args.out.name}: image={info['image_size']} B, mem={info['mem_size']} B, "
        f"entry=0x{info['entry_off']:X}, relocs={info['reloc_count']}, "
        f"ISA PASS ({info['insn_count']} ARM32 insns, {info['mnemonic_count']} mnemonics)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
