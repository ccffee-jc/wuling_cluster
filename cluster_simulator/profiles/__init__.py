"""车型 Profile 注册包。"""
from .f510s import create_profile as _create_f510s
from .f510c import create_f510c


def create_profile(model_id: str):
    key = (model_id or "f510s").strip().lower()
    if key in ("f510c", "starlight", "xingguang", "star"):
        return create_f510c()
    return _create_f510s(model_id)
