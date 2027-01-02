#!/usr/bin/env python3
"""五菱液晶仪表离线模拟器统一启动入口。"""

from __future__ import annotations

import argparse
import asyncio
import signal
import sys
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
if str(BASE_DIR) not in sys.path:
    sys.path.insert(0, str(BASE_DIR))

from core.net_client import DualPortClient
from core.state_machine import ClusterStateMachine
from profiles import create_profile
from ui.web_server import SimulatorWebServer


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="五菱液晶仪表离线模拟器 (XG10 v1 双端口协议 + Web Canvas GUI)"
    )
    parser.add_argument("--model", default="f510c", help="车型 Profile（f510c / f510s；默认: f510c）")
    parser.add_argument("--host", default="127.0.0.1", help="目标车机 IP（默认: 127.0.0.1）")
    parser.add_argument("--port-10010", type=int, default=10010, help="控制/视频端口（默认: 10010）")
    parser.add_argument("--port-10011", type=int, default=10011, help="车身遥测端口（默认: 10011）")
    parser.add_argument("--ui-host", default="127.0.0.1", help="Web GUI 监听地址（默认: 127.0.0.1）")
    parser.add_argument("--ui-port", type=int, default=18080, help="Web GUI 端口（默认: 18080）")
    parser.add_argument("--boot-anim", type=float, default=3.0, help="冷启开机动画时长秒数（默认: 3.0）")
    parser.add_argument("--splash", type=float, default=2.0, help="欢迎水印时长秒数（默认: 2.0）")
    parser.add_argument("--no-strict-hw", action="store_true", help="关闭严格 Baseline/YUV420 硬件校验")
    return parser.parse_args()


async def run_simulator(args: argparse.Namespace) -> None:
    vehicle = create_profile(args.model)
    sm = ClusterStateMachine(
        vehicle=vehicle,
        target_host=args.host,
        port_10010=args.port_10010,
        port_10011=args.port_10011,
        boot_anim_sec=args.boot_anim,
        splash_sec=args.splash,
        strict_hw=not args.no_strict_hw,
    )
    client = DualPortClient(sm)
    web = SimulatorWebServer(sm, host=args.ui_host, port=args.ui_port)

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop_event.set)
        except NotImplementedError:
            pass

    await web.start()
    print(f"[Wuling Cluster Simulator] 车型: {vehicle.model_name} ({vehicle.screen_w}x{vehicle.screen_h})")
    print(f"[Wuling Cluster Simulator] Web GUI : http://{args.ui_host}:{args.ui_port}")
    print(f"[Wuling Cluster Simulator] 目标车机: {args.host}:{args.port_10010} / {args.port_10011}")
    print(f"[Wuling Cluster Simulator] ADB 联调: adb forward tcp:{args.port_10010} tcp:{args.port_10010} && adb forward tcp:{args.port_10011} tcp:{args.port_10011}")

    tasks = [
        asyncio.create_task(sm.run_housekeeping(stop_event)),
        asyncio.create_task(client.run(stop_event)),
    ]
    await stop_event.wait()
    for t in tasks:
        t.cancel()
    await asyncio.gather(*tasks, return_exceptions=True)
    await web.stop()


def main() -> None:
    args = parse_args()
    try:
        asyncio.run(run_simulator(args))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
