"""F510C（五菱星光）仪表车型 Profile（XG10 双端口模拟器）。
字段布局/灯位表沿用 F510S 的 XG10 v1 定义；车型标识与默认遥测改为 F510C 演示值。
这些数值只是离线模拟器的示例车况，不代表实车数据。"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Dict

from .f510s import F510SVehicleModel


@dataclass
class F510CVehicleModel(F510SVehicleModel):
    model_id: str = "f510c"
    model_name: str = "五菱星光 F510C（仪表模拟器）"
    sw_version: str = "F510C-V227"
    # Representative demo values matching the F510C custom-theme preview.
    gear: str = "D"
    drive_mode: str = "N"
    speed_kmh: int = 68
    power_kw: int = 32
    power_pct: int = 32
    soc: int = 78
    ev_range_km: int = 126
    fuel_range_km: int = 412
    fuel_bars: int = 5
    odo_km: int = 23456
    trip_km: float = 126.4
    hev_odo_km: int = 4210
    lamps: Dict[str, bool] = field(default_factory=lambda: {"hv_ready": True})


def create_f510c() -> F510CVehicleModel:
    return F510CVehicleModel()
