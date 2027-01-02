"""V2 scene checks shared by drafting, importing and packaging.

Match SceneFormat, WidgetEffectsJson, WidgetEffects and Scene.problems in core-theme.
The bundled editable templates are the source of truth for most native visual IDs.
"""
import json
import re
from functools import lru_cache
from pathlib import Path

from theme_check import CAT, bounded, condition_ok, exclusive, f32, parse_theme_json, require

DRAW_KEYS = set((
    "type format assetDark assetLight fontPath fontSize bold align colorDark colorLight accentColor "
    "lampKey blinkMs slotName cornerRadius opacity imageFit min max arcStart arcSweep stroke reverse precision "
    "overflow component modeTint visual params dynamic borderColorDark borderColorLight borderOpacity borderWidth "
    "wallpaper effects"
).split())
SHAPES = {key.removeprefix("SHAPE_") for key in CAT["shapes"]}
ROLES = set(CAT["colorRoles"])
ROAD = {"NAVIGATION", "NAV_LANES", "ASSIST_ROAD"}
METERS = {"NEEDLE", "TRAIL", "SEGMENTS"}
FLOAT_MAX = 3.4028234663852886e38
OUTPUTS = {
    "ROTATE": (-3600, 3600), "TRANSLATE_X": (-8192, 8192), "TRANSLATE_Y": (-8192, 8192),
    "SCALE": (f32(.01), 16), "OPACITY": (0, 100),
    "SCROLL": (-FLOAT_MAX, FLOAT_MAX), "BLINK": (-FLOAT_MAX, FLOAT_MAX),
}


def check_string(value, limit, label):
    require(isinstance(value, str) and len(value.encode("utf-16-le")) <= 2 * limit,
            f"{label} 需为不超过 {limit} 个 UTF-16 单元的文本")


def fields(obj, names, key):
    require(isinstance(obj, dict), f"{key} 必须是对象")
    wrong = set(obj) - set(names.split())
    require(not wrong, f"{key} 不支持字段 {sorted(wrong)}")


def flags(obj, names, key):
    for name in names.split():
        require(name not in obj or type(obj[name]) is bool, f"{key}.{name} 需要布尔值")


def sequence(obj, name, limit, key):
    items = obj.get(name, [])
    require(isinstance(items, list) and len(items) <= limit, f"{key}.{name} 须为数组，最多 {limit} 项")
    return items


def color(value, label):
    require(isinstance(value, str) and re.fullmatch(r"#[0-9a-fA-F]{6}(?:[0-9a-fA-F]{2})?", value),
            f"{label} 请使用 #RRGGBB 或 #AARRGGBB")


def period(value, key):
    bounded(value, 0, 600000, key)
    require(value == 0 or value >= 100, f"{key} 须为 0 或 100 至 600000 毫秒")


@lru_cache(maxsize=1)
def native_pairs():
    # Additional keys used by runtime conversion or older, already expanded layouts.
    table = {
        "native.road.surface": {"ASSIST_ROAD", "NAV_LANES"},
        "native.bay.alerts": {"NAV_BAY"},
        "native.safety.lamps": {"SAFETY_BAR"},
        "native.safety.clock": {"TEXT"},
        "native.car.part": {"IMAGE"}, "native.car.shadow": {"BACKGROUND"},
        "native.needle.blade": {"NEEDLE"},
    }
    directory = Path(__file__).resolve().parents[1] / "assets" / "components"
    require((directory / "catalog.json").is_file(), "Skill 缺少 assets/components/catalog.json，请安装完整目录")
    for path in directory.rglob("*.json"):
        for node in json.loads(path.read_text("utf-8")).get("nodes", []):
            for draw in node["components"]:
                visual = draw.get("visual", "")
                if visual.startswith("native."):
                    table.setdefault(visual, set()).add(draw.get("component", draw["type"]))
    return table


def check_drawing(d, key, notes):
    wrong = set(d) - DRAW_KEYS
    require(not wrong, f"{key} 未知绘制属性 {sorted(wrong)}")
    flags(d, "bold reverse modeTint", key)
    if "blinkMs" in d:
        bounded(d["blinkMs"], 0, 2147483647, key + ".blinkMs")
    for name, options in (("align", ("left", "center", "right")), ("overflow", ("fit", "clip", "legacy", "ellipsis")),
                          ("imageFit", ("fit", "contain", "crop", "stretch"))):
        require(name not in d or d[name] in options, f"{key}.{name} 不支持 {d.get(name)}")
    for name, limit in (("slotName", 128), ("visual", 128), ("dynamic", 64), ("format", 512)):
        check_string(d.get(name, ""), limit, key + "." + name)
    ident = d.get("component", d["type"])
    visual = d.get("visual", "")
    if visual.startswith("native."):
        pairs = native_pairs().get(visual)
        require(pairs and ident in pairs, f"{key} 未知或与 {ident} 不匹配的原生绘制 {visual}")
        if visual == "native.road.ego" and (d.get("assetDark") or d.get("assetLight")):
            notes.append(f"{key} 已指定道路整车图，原厂门灯叠加将停用")
    elif visual in ("nav.card", "nav.fullbleed"):
        require(ident == "MAP_FULLBLEED", f"{key} {visual} 仅适用于 MAP_FULLBLEED")
    elif visual:
        notes.append(f"{key} 使用额外绘制 {visual}，请确认目标基座已注册")
    params = d.get("params")
    if params is None:
        params = {}
    if isinstance(params, str):
        # V2 archives can contain a JSON-encoded object instead of an inline one.
        params = parse_theme_json(params) if params else {}
    require(isinstance(params, dict), f"{key}.params 需要 JSON 对象")
    if "colorRole" in params:
        require(isinstance(params["colorRole"], str) and params["colorRole"] in ROLES,
                f"{key} 无效配色角色，请选用 {', '.join(sorted(ROLES))}")
    if ident == "NAV_MAP":
        bounded(params.get("safeTopY", 104), 0, 2147483647, key + ".params.safeTopY")
        flags(params, "edgeFade", key + ".params")
    if ident in ROAD:
        flags(params, "roadGlow", key)
        bounded(params.get("roadDashCount", 7), 3, 12, key + ".roadDashCount")
        bounded(params.get("roadCarScale", 1), f32(.7), 1, key + ".roadCarScale", False)
        for suffix in ("Dark", "Light"):
            for field in ("roadPavement", "roadDash", "roadRail", "roadEdge", "roadWash"):
                name = field + suffix
                if name in params and params[name] != "":
                    color(params[name], key + "." + name)


def check_shape(s, d, key):
    fields(s, "kind points filled count majorEvery length gap", key)
    require(d["type"] == "BACKGROUND" and not d.get("dynamic"), f"{key} 图形只能用于普通背景")
    kind = s.get("kind", "RECT")
    require(isinstance(kind, str) and kind in SHAPES, f"{key} 图形类型错误 {kind}")
    flags(s, "filled", key)
    bounded(s.get("count", 11), 2, 360, key + ".count")
    bounded(s.get("majorEvery", 5), 1, 360, key + ".majorEvery")
    bounded(s.get("length", 10), .1, 2048, key + ".length", False)
    bounded(s.get("gap", 3), 0, 1024, key + ".gap", False)
    points = sequence(s, "points", 256, key)
    require(not points or (kind == "LINE" and len(points) == 4) or
            (kind == "PATH" and len(points) >= 4 and len(points) % 2 == 0),
            f"{key} LINE 需要两个点，PATH 需要 2 至 128 个点，使用 [x1,y1,x2,y2,…]")
    for coordinate in points:
        bounded(coordinate, 0, 1, key + ".points", False)


def check_state(state, d, key, asset, notes):
    fields(state, "conditions assetDark assetLight colorDark colorLight dx dy width height opacity "
                  "fontSize hidden format blinkMs", key)
    flags(state, "hidden", key)
    period(state.get("blinkMs", 0), key + ".blinkMs")
    rules = sequence(state, "conditions", 16, key)
    for i, cond in enumerate(rules):
        check_string(cond, 256, key + ".conditions")
        require(cond and condition_ok(cond) and cond not in rules[:i], f"{key} 条件无效或重复 {cond!r}")
        if any(exclusive(cond, other) for other in rules[:i]):
            notes.append(f"{key} 多项条件互相冲突，无法同时满足")
    for name, lo, hi in (("dx", -8192, 8192), ("dy", -8192, 8192), ("width", 1, 8192),
                         ("height", 1, 8192), ("opacity", 0, 100)):
        if name in state:
            bounded(state[name], lo, hi, key + "." + name)
    if "format" in state or "fontSize" in state:
        require(d["type"] == "TEXT", f"{key} 只有文字可设置状态格式或字号")
        check_string(state.get("format", ""), 512, key + ".format")
        bounded(state.get("fontSize", 24), 1, 512, key + ".fontSize", False)
    for mode in ("Dark", "Light"):
        tone = state.get("color" + mode, "")
        if tone != "":
            color(tone, key + ".color" + mode)
        path = state.get("asset" + mode, "")
        check_string(path, 256, key + ".asset" + mode)
        if path:
            require(d["type"] == "IMAGE" or (d["type"] == "BACKGROUND" and "shape" not in d["effects"]),
                    f"{key} 状态素材只能用于图片或普通背景")
            require(not re.search(r"[\x7f-\x9f]", path), f"{key} 状态素材含控制字符")
            # Include even hidden or unreachable branches in the archive's resource index.
            asset(path, "assets")


def check_motion(motion, d, key, seen):
    fields(motion, "kind source inputMin inputMax from to durationMs smoothingMs", key)
    kind = motion.get("kind")
    require(isinstance(kind, str) and kind in OUTPUTS and kind not in seen,
            f"{key} 行为类型缺失、未知或重复 {kind}")
    seen.add(kind)
    source = motion.get("source", "")
    require(source == "" or (kind not in ("SCROLL", "BLINK") and source in CAT["numeric"]),
            f"{key} 需要数值信号，SCROLL、BLINK 不能绑定信号")
    require(kind != "SCROLL" or d["type"] == "TEXT", f"{key} 只有文字可滚动")
    inputs = [bounded(motion.get(name, default), -FLOAT_MAX, FLOAT_MAX, key + "." + name, False)
              for name, default in (("inputMin", 0), ("inputMax", 100))]
    require(f32(inputs[0]) < f32(inputs[1]), f"{key} 要求 inputMin < inputMax")
    period(motion.get("durationMs", 0), key + ".durationMs")
    bounded(motion.get("smoothingMs", 0), 0, 60000, key + ".smoothingMs")
    lo, hi = OUTPUTS[kind]
    for name, default in (("from", 0), ("to", 100)):
        bounded(motion.get(name, default), lo, hi, key + "." + name, False)


def check_effects(d, key, asset, notes):
    if "effects" not in d:
        return
    fx = d["effects"]
    fields(fx, "shape states motions pivotX pivotY hideDefault mirrorX mirrorY clipCorners shadow", key + ".effects")
    kind = d["type"]
    allowed = (kind in ("BACKGROUND", "IMAGE", "TEXT", "ARC_GAUGE", "PROGRESS_BAR") or
               d.get("component") in METERS | {"POWER_RAIL"})
    require(allowed and "wallpaper" not in d and not d.get("lampKey"), f"{key} 节点不支持 effects")
    flags(fx, "hideDefault mirrorX mirrorY clipCorners", key)
    require(not fx.get("clipCorners") or kind == "IMAGE", f"{key} 圆角裁剪只适用于图片")
    for name in ("pivotX", "pivotY"):
        bounded(fx.get(name, .5), 0, 1, key + "." + name, False)
    if "shape" in fx:
        check_shape(fx["shape"], d, key + ".shape")
    if "shadow" in fx:
        s = fx["shadow"]
        fields(s, "dx dy blur colorDark colorLight", key + ".shadow")
        require(kind in ("TEXT", "IMAGE") or (kind == "BACKGROUND" and not d.get("dynamic")
                and fx.get("shape", {}).get("kind") != "SEGMENTS"), f"{key} 此节点不支持阴影")
        for name in ("colorDark", "colorLight"):
            if name in s:
                color(s[name], key + ".shadow." + name)
        bounded(s.get("blur", 4), .5, 32, key + ".shadow.blur", False)
        for name in ("dx", "dy"):
            bounded(s.get(name, 0), -64, 64, key + ".shadow." + name, False)
    states = sequence(fx, "states", 64, key)
    for i, state in enumerate(states):
        check_state(state, d, f"{key}.states[{i}]", asset, notes)
        if not state.get("conditions") and i < len(states) - 1:
            notes.append(f"{key}.states[{i}] 无条件匹配，后面的状态不会触发")
    if not states and fx.get("hideDefault"):
        notes.append(f"{key} 隐藏默认外观但未设置状态，此节点不会出现")
    seen = set()
    for i, motion in enumerate(sequence(fx, "motions", 7, key)):
        check_motion(motion, d, f"{key}.motions[{i}]", seen)


def guarantees_speed(fx):
    if any(fx.get(name) for name in ("mirrorX", "mirrorY", "hideDefault", "motions")):
        return False
    for state in fx.get("states", []):
        if (any(state.get(name) for name in ("hidden", "blinkMs", "dx", "dy", "width", "height")) or
                state.get("opacity", 100) < 100 or "%s" not in state.get("format", "%s") or
                any(re.fullmatch("#00[0-9a-fA-F]{6}", state.get(k, "")) for k in ("colorDark", "colorLight"))):
            return False
    return True


def solid_cover(d, rules, mode):
    fx = d.get("effects", {})
    shape = fx.get("shape", {})
    tone = d.get("colorDark" if mode == "night" else "colorLight", "#000000")
    return (d["type"] == "BACKGROUND" and d.get("cornerRadius", 14) == 0 and
            not any(d.get(k) for k in ("wallpaper", "assetDark", "assetLight", "dynamic")) and
            "shadow" not in fx and not any(fx.get(k) for k in ("hideDefault", "states", "motions")) and
            shape.get("kind", "RECT") == "RECT" and shape.get("filled", True) and
            (len(tone) == 7 or tone.upper().startswith("#FF")) and all(c == mode for c in rules))


def fully_obscured(speed_layers, covers):
    return bool(speed_layers) and all(
        any(order > rank and u <= x and v <= y and right >= x2 and bottom >= y2
            for order, (u, v, right, bottom) in covers)
        for rank, (x, y, x2, y2) in speed_layers
    )
