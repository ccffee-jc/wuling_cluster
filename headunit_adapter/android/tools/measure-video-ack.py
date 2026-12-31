#!/usr/bin/env python3
"""Measure XG10 video ACKs on usb1 without saving packet data.

  python3 measure-video-ack.py --serial 192.168.2.3:15558 --seconds 60 --csv ack.csv
  python3 measure-video-ack.py --pcap-input headers.pcap --seconds 60

Timing is from the first outgoing JPEG header to the received application ACK
on the device interface. The device clock supplies both timestamps. The filter
only sees messages starting at a TCP payload boundary. Split/coalesced headers,
capture loss and the sampling boundaries can leave requests or ACKs unmatched.
"""
import argparse
import csv
from dataclasses import dataclass
from math import ceil
import shlex
import struct
import subprocess
import sys
from typing import Optional

FILTER = ("tcp port 10010 and host 192.168.2.100 and "
          "tcp[((tcp[12] & 0xf0) >> 2):4] = 0x58473130")
PEER = bytes([192, 168, 2, 100])
VIDEO, PING, ACK = 0x21, 0x12, 0x81
NAMES = {VIDEO: "MJPEG", PING: "PING"}
# Endianness and nanoseconds per tick for classic pcap.
FORMATS = {bytes.fromhex(key): value for key, value in {
    "d4c3b2a1": ("<", 1000), "a1b2c3d4": (">", 1000),
    "4d3cb2a1": ("<", 1), "a1b23c4d": (">", 1),
}.items()}


@dataclass
class Request:
    kind: int
    seq: int
    sent_ns: int
    size: int
    want_ack: bool
    ack_ns: Optional[int] = None
    error: Optional[int] = None

    @property
    def latency_ms(self):
        return (self.ack_ns - self.sent_ns) / 1e6 if self.ack_ns is not None else None


def packets(stream):
    header = stream.read(24)
    if len(header) != 24 or header[:4] not in FORMATS:
        raise ValueError("expected a classic pcap stream (check tcpdump access)")
    endian, unit = FORMATS[header[:4]]
    if struct.unpack_from(endian + "I", header, 20)[0] != 1:
        raise ValueError("expected Ethernet link type")
    record = struct.Struct(endian + "IIII")
    while True:
        raw = stream.read(record.size)
        if not raw:
            break
        if len(raw) != record.size:
            raise ValueError("incomplete pcap record header")
        sec, fraction, captured, _ = record.unpack(raw)
        if captured > 262144:
            raise ValueError("invalid pcap record length")
        packet = stream.read(captured)
        if len(packet) != captured:
            raise ValueError("incomplete pcap packet")
        yield sec * 1_000_000_000 + fraction * unit, packet[:146]


def measure(stream):
    requests = {}
    unmatched = {VIDEO: 0, PING: 0}
    for now, packet in packets(stream):
        if (len(packet) < 54 or packet[12:14] != b'\x08\x00' or
                packet[14] >> 4 != 4 or packet[23] != 6):
            continue
        tcp = 14 + (packet[14] & 15) * 4
        if tcp < 34 or len(packet) < tcp + 20:
            continue
        src, dst = struct.unpack_from("!HH", packet, tcp)
        start = tcp + (packet[tcp + 12] >> 4) * 4
        end = 14 + struct.unpack_from("!H", packet, 16)[0]
        data = packet[start:min(end, start + 22)]
        if len(data) < 20 or data[:5] != b"XG10\x01":
            continue
        kind, flags, seq, size = struct.unpack_from("<BHII", data, 5)
        if kind in NAMES and src == 10010 and packet[30:34] == PEER:
            # Keep the first transmission time across TCP retransmissions.
            key = (dst, kind, seq)
            requests.setdefault(key, Request(kind, seq, now, size, kind == PING or bool(flags & 4)))
        elif (kind == ACK and size == 16 and len(data) >= 22 and
              dst == 10010 and packet[26:30] == PEER and data[20] in NAMES):
            requested, error = data[20:22]
            frame = requests.get((src, requested, seq))
            if frame is None:
                unmatched[requested] += 1
            elif frame.ack_ns is None and now >= frame.sent_ns:
                frame.ack_ns = now
                frame.error = error
    return list(requests.values()), unmatched


def summary(values):
    ordered = sorted(values)
    n = len(ordered)
    if not n:
        return "n/a"
    quantiles = " ".join(f"P{p}={ordered[ceil(n*p/100)-1]:.3f}" for p in (50, 75, 95))
    return f"mean={sum(ordered)/n:.3f} {quantiles} max={ordered[-1]:.3f}"


def report(requests, unmatched, seconds, csv_path):
    print(f"Window {seconds}s, device interface timestamps, TCP payload starts only")
    for kind, name in NAMES.items():
        group = [f for f in requests if f.kind == kind]
        ok = [f for f in group if f.error == 0]
        rejected = sum(f.error not in (0, None) for f in group)
        missing = sum(f.want_ack and f.ack_ns is None for f in group)
        print(f"{name}: sent={len(group)} ok={len(ok)} rejected={rejected} "
              f"missing={missing} no_ack_requested={sum(not f.want_ack for f in group)} "
              f"unmatched_acks={unmatched[kind]}")
        if kind == VIDEO:
            print(f"  sent_fps={len(group)/seconds:.3f} confirmed_fps={len(ok)/seconds:.3f}")
            print(f"  JPEG bytes total={sum(f.size for f in group)} "
                  f"{summary([f.size for f in group])}")
        print(f"  successful ACK ms {summary([f.latency_ms for f in ok])}")
    if csv_path:
        with open(csv_path, "w", encoding="utf-8", newline="") as output:
            writer = csv.writer(output)
            writer.writerow(["type", "seq", "sent_ns", "ack_ns", "ack_ms", "bytes",
                             "want_ack", "error_code"])
            for f in requests:
                writer.writerow([NAMES[f.kind], f.seq, f.sent_ns, f.ack_ns, f.latency_ms,
                                 f.size, int(f.want_ack), f.error])


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--serial", help="explicit adb serial")
    source.add_argument("--pcap-input", help="existing Ethernet pcap file (offline analysis)")
    parser.add_argument("--seconds", type=int, required=True, help="capture duration, used as FPS denominator")
    parser.add_argument("--csv", help="write request/ACK timing metadata only")
    args = parser.parse_args()
    if args.seconds <= 0:
        parser.error("--seconds must be positive")
    if args.pcap_input:
        with open(args.pcap_input, "rb") as stream:
            requests, unmatched = measure(stream)
    else:
        remote = (f"timeout -s INT {args.seconds} tcpdump -i usb1 -p -nn -U -s 146 -w - "
                  + shlex.quote(FILTER))
        with subprocess.Popen(["adb", "-s", args.serial, "shell", "-T", remote],
                              stdout=subprocess.PIPE) as capture:
            requests, unmatched = measure(capture.stdout)
            if capture.wait() not in (0, 124, 130):
                raise ValueError(f"adb/tcpdump exit code {capture.returncode}")
    report(requests, unmatched, args.seconds, args.csv)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as exc:
        sys.exit(f"measure-video-ack: {exc}")
