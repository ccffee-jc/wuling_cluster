"""Offline component layouts and conversion, following Android OfficialTemplates and ComponentGroups."""
from copy import deepcopy
import hashlib
import json
import math
from pathlib import Path
import re
import struct

from theme_check import CAT, require, f32

ASSETS = Path(__file__).resolve().parents[1] / "assets/components"
MODELS = ("F510C", "F510S", "F410S", "EQ100")
ROADS = ("ASSIST_ROAD", "NAV_LANES")
VARIANTS = ("layout", "compact", "footer")
GROUPS = dict(SAFETY="安全", VEHICLE="车辆", NAV="导航", MEDIA="音乐", INFO="日期和行程", GAUGE="仪表")


def _doc(path):
    return json.loads(path.read_text(encoding="utf-8"))


def _image_name(path, model):
    require(re.fullmatch(rf"assets/(?:navcar/{model}/)?[a-zA-Z0-9_]{{1,128}}\.png", path),
            f"车模素材路径无效 {path}")
    return path.removeprefix("assets/")


def _index(root=ASSETS):
    doc = _doc(root / "catalog.json")
    require(doc["schemaVersion"] == 2, "不支持此模板目录版本")
    out = {}
    for row in doc["components"]:
        name = row.get("kind") or row["id"].upper()
        require(re.fullmatch("[A-Z][A-Z0-9_-]{0,63}", name) and name not in out,
                f"模板 ID 重复或无效 {name}")
        for key in VARIANTS:
            if key == "layout" or key in row:
                require(re.fullmatch(name.lower() + r"/[a-z0-9_-]+\.json", row[key]),
                        f"模板布局路径无效 {row[key]}")
        out[name] = row
    return out


def sync(android_root, check=False):
    """Report repository-relative differences, or refresh only the shipped layout and car assets."""
    src = Path(android_root) / "core-theme/src/main/resources/org/wulingcluster/theme/components"
    expected = {"catalog.json": src / "catalog.json"}
    for entry in _index(src).values():
        for name in VARIANTS:
            if name in entry:
                path = entry[name]
                nodes = _doc(src / path)["nodes"]
                require(nodes and not nodes[0].get("parentId") and _draw(nodes[0])["type"] == "GROUP"
                        and all(n.get("parentId") for n in nodes[1:]), f"分层模板需要唯一根分组 {path}")
                require(set(entry.get("accent", ())) <= {n["id"] for n in nodes}, f"缺少强调色目标 {path}")
                expected[path] = src / path
    for model in MODELS:
        path = f"car/{model}/layout.json"
        expected[path] = src / path
        for n in _doc(src / path)["nodes"]:
            for key in ("assetDark", "assetLight"):
                value = _draw(n).get(key)
                if value:
                    png = _image_name(value, model)
                    expected["car/" + png] = src.parent / png
    unexpected = {p.relative_to(src).as_posix() for p in src.rglob("*.json")} - expected.keys()
    require(not unexpected, f"存在未登记布局，请先核对模板目录 {sorted(unexpected)}")
    actual = {p.relative_to(ASSETS).as_posix() for p in ASSETS.rglob("*") if p.is_file()}
    diff = sorted(actual - expected.keys())
    for key, path in expected.items():
        dst = ASSETS / key
        require(path.is_file() and not path.is_symlink(), f"缺少模板资源 {path}")
        require(ASSETS.resolve() in dst.resolve().parents and not dst.is_symlink(), f"资源路径异常 {key}")
        raw = path.read_bytes()
        if key.endswith(".json"):
            raw = raw.replace(b"\r\n", b"\n")
        if dst.exists():
            before = dst.read_bytes()
            if (before.replace(b"\r\n", b"\n") if key.endswith(".json") else before) == raw:
                continue
        diff.append(key)
        if not check:
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_bytes(raw)
    return sorted(diff)


def _draw(node):
    return next(p for p in node["components"] if p["type"] not in ("Binding", "Visibility"))


def _part(node, key):
    return next((p for p in node["components"] if p["type"] == key), {})


def _load(row, variant="layout"):
    return _doc(ASSETS / row[variant])["nodes"]


def palette():
    entries = {}
    for name, row in _index().items():
        root = _load(row)[0]
        native = CAT["components"].get(name)
        group = native["group"] if native else row["group"]
        x, y = root["transform"]["width"], root["transform"]["height"]
        coord = native["node"]["transform"] if native else {"x": (1280-x)//2, "y": (480-y)//2}
        root["transform"].update(x=coord["x"], y=coord["y"])
        root["id"] = "tpl_" + name.lower()
        entries["TPL_" + name] = dict(group=group, groupLabel="官方模板 · " + GROUPS[group],
                                      label=root["label"], node=root)
    return entries


def _short(s):
    if len(s.encode("utf-16-le")) <= 512:
        return s
    return s[:90] + "_" + hashlib.sha256(s.encode()).hexdigest()[:16]


def _available(base, used):
    ident = _short(base)
    i = 2
    while ident in used:
        ident = _short(f"{base}_{i}")
        i += 1
    return ident


def remap(nodes, ident, existing=()):
    """Copy a rooted component. Only id and parentId are node references in V2."""
    used = {n["id"] for n in existing}
    require(nodes and ident and ident.strip() and ident not in used and _short(ident) == ident,
            f"组件 ID 已存在或无效 {ident}")
    mapping = {nodes[0]["id"]: ident}
    used.add(ident)
    for n in nodes[1:]:
        key = n["id"]
        require(key not in mapping, f"组件内 ID 重复 {key}")
        new_id = _available(f"{ident}_{key}", used)
        mapping[key] = new_id
        used.add(new_id)
    result = deepcopy(nodes)
    for i, n in enumerate(result):
        n["id"] = mapping[n["id"]]
        if i:
            require(n.get("parentId") in mapping, f"组件子节点缺少内部父节点 {n['id']}")
            n["parentId"] = mapping[n["parentId"]]
        else:
            n["parentId"] = ""
    return result


def _unlocked(nodes, ident):
    by_id = {n["id"]: n for n in nodes}
    require(ident in by_id, f"找不到节点 {ident}")
    seen = set()
    key = ident
    while key:
        require(key in by_id and key not in seen, f"父节点缺失或循环 {key}")
        n = by_id[key]
        require(not n.get("locked", _draw(n)["type"] == "BACKGROUND"), f"请先解锁节点 {key}")
        seen.add(key)
        key = n.get("parentId")
    return by_id[ident]


def _round(x):
    return math.floor(x + .5)


def _clamp(x, low, high):
    return min(high, max(low, x))


def _scaled(d, key, factor, low, high, default=None, integer=False):
    if key not in d and default is None:
        return
    v = d.get(key, default) * factor
    d[key] = _clamp(_round(v) if integer else v, low, high)


def _styles(draw, sx, sy):
    # Android ComponentDesign and WidgetEffects.scaled scale pixels, never pivots, angles or timing.
    k = min(sx, sy)
    _scaled(draw, "fontSize", k, 1, 512, 24)
    _scaled(draw, "stroke", k, .1, 512, 12)
    _scaled(draw, "cornerRadius", k, 0, 4096, 14)
    _scaled(draw, "borderWidth", k, 0, 64)
    fx = draw.get("effects", {})
    if "shadow" in fx:
        _scaled(fx["shadow"], "dx", sx, -64, 64, 2)
        _scaled(fx["shadow"], "dy", sy, -64, 64, 3)
        _scaled(fx["shadow"], "blur", k, .5, 32, 4)
    if "shape" in fx:
        _scaled(fx["shape"], "length", k, .1, 2048, 10)
        _scaled(fx["shape"], "gap", k, 0, 1024, 3)
    for st in fx.get("states", ()):
        _scaled(st, "dx", sx, -8192, 8192, integer=True)
        _scaled(st, "dy", sy, -8192, 8192, integer=True)
        _scaled(st, "width", sx, 1, 8192, integer=True)
        _scaled(st, "height", sy, 1, 8192, integer=True)
        _scaled(st, "fontSize", k, 1, 512)
    for motion in fx.get("motions", ()):
        if motion["kind"] in ("TRANSLATE_X", "TRANSLATE_Y"):
            axis = sx if motion["kind"] == "TRANSLATE_X" else sy
            _scaled(motion, "from", axis, -8192, 8192, 0)
            _scaled(motion, "to", axis, -8192, 8192, 100)


def _axis(t, parent, after, pos, dim, scale, anchor):
    old_room = parent[dim] - t[dim]
    size = max(1, _round(t[dim]*scale))
    require(size <= 8192, "缩放后子节点超过 8192 像素")
    offset = _round(t.get(pos, 0)*scale)
    room = after[dim] - size
    if room >= 0 and 0 <= t.get(pos, 0) + old_room*anchor//2 <= old_room:
        pivot = room*anchor//2
        offset = _clamp(offset, -pivot, room-pivot)
    t[pos], t[dim] = offset, size


def resize(nodes, ident, width, height=None, mode="uniform"):
    """Resize one group in place. Uniform follows the editor and derives height from width."""
    root = _unlocked(nodes, ident)
    require(_draw(root)["type"] == "GROUP", "请选择分组或已展开的模板")
    require(mode in ("uniform", "free", "container"), f"无法识别的缩放模式 {mode}")
    require(type(width) is int and 1 <= width <= 8192, "组件宽度应为 1 至 8192")
    frame = root["transform"]
    sx = width / frame["width"]
    if mode == "uniform":
        height = max(1, _round(sx * frame["height"]))
    require(type(height) is int and 1 <= height <= 8192, "组件高度应为 1 至 8192")
    sy = sx if mode == "uniform" else height / frame["height"]
    if (width, height) == (frame["width"], frame["height"]):
        return [ident]
    if mode == "container":
        frame.update(width=width, height=height)
        return [ident]
    children = {}
    for n in nodes:
        children.setdefault(n.get("parentId"), []).append(n)
    changes = {ident: deepcopy(root)}
    changes[ident]["transform"].update(width=width, height=height)
    pending = [root]
    while pending:
        old = pending.pop()
        new = changes[old["id"]]
        for child in children.get(old["id"], ()):
            require(child["id"] not in changes, "组件存在重复 ID 或循环引用")
            n = deepcopy(child)
            t = n["transform"]
            a = t.get("anchor", 0)
            _axis(t, old["transform"], new["transform"], "x", "width", sx, a % 3)
            _axis(t, old["transform"], new["transform"], "y", "height", sy, a // 3)
            _styles(_draw(n), sx, sy)
            changes[n["id"]] = n
            pending.append(child)
    nodes[:] = [changes.get(n["id"], n) for n in nodes]
    return list(changes)


def _road(nodes, width, height):
    # The message strip follows the fitted road projection rather than the entire panel.
    root = nodes[0]["transform"]
    sx, sy = width/root["width"], height/root["height"]
    scale = min(width/496, height/120)
    top = (height - 120*scale)/2
    start = (root["height"] - 120)/2
    for n in nodes[1:]:
        t = n["transform"]
        msg = _draw(n).get("visual") == "native.road.messages"
        t.update(x=_round(t["x"]*sx), y=_round(top + (t["y"]-start)*scale if msg else t["y"]*sy),
                 width=max(1, _round(t["width"]*sx)), height=max(1, _round(t["height"]*(scale if msg else sy))))
    root.update(width=width, height=height)


def _source(n):
    return _part(n, "Binding").get("source")


def _input_style(n, source):
    fx = _draw(n)["effects"]
    if _source(n) == source:
        return fx
    states = fx.get("states", [])
    if _source(n) == "battery.soc":
        states = [s for s in states if not (len(s["conditions"]) == 1 and
                                           s["conditions"][0].startswith("le:battery.soc:"))]
    if source == "fuel.bars":
        states.insert(0, dict(conditions=["lt:fuel.bars:15"], colorDark="#EF4444", colorLight="#EF4444"))
    if states:
        fx["states"] = states
    else:
        fx.pop("states", None)
    return fx


def _gauge(nodes, source, base):
    kind = _draw(source)["component"]
    if kind == "POWER_RAIL":
        return
    wire = _source(source)
    require(wire in CAT["numeric"], "仪表展开需要数值源")
    m = dict(_draw(base), **_draw(source))
    lo = _draw(source).get("min", -100 if wire == "vehicle.power_pct" else 0)
    hi = _draw(source).get("max", 180 if wire == "vehicle.speed" else 100)
    if wire == "fuel.bars" and (lo, hi) == (0, 8):
        hi = 100  # Legacy 8-step fuel gauges are upgraded on import by ThemeSchema.readMax.
    require(lo < hi, "仪表量程无效")
    reverse = m.get("reverse", False)
    start, sweep = m["arcStart"], m["arcSweep"]
    w, h = nodes[0]["transform"]["width"], nodes[0]["transform"]["height"]
    actual = source["transform"]
    sx = actual["width"]/w
    sy = actual["height"]/h
    stroke = _clamp(m["stroke"]/min(sx,sy), .1, 512)
    arc = min(stroke, min(w,h)/3)
    original = min(_draw(base)["stroke"], min(w,h)/3)
    radius = w/2 - arc
    ratio = radius / (w/2 - original)
    for n in nodes[1:]:
        d = _draw(n)
        t = n["transform"]
        bound = _part(n, "Binding")
        _part(n, "Visibility")["condition"] = "has:" + wire
        if kind == "SEGMENTS":
            _input_style(n, wire)
            bound.update(source=wire)
            d.update(min=lo, max=hi, reverse=reverse)
        elif kind == "TRAIL":
            d.update(arcStart=start, arcSweep=sweep)
            if n["id"] == "track":
                delta = _round(arc/2) - _round(original/2)
                d["stroke"] = arc
                t.update(x=t["x"]+delta, y=t["y"]+delta, width=t["width"]-2*delta, height=t["height"]-2*delta)
            else:
                bound.update(source=wire)
                d.update(stroke=stroke, min=lo, max=hi, reverse=reverse)
        elif n["id"] == "blade":
            if actual["width"] != actual["height"] or (wire == "fuel.bars" and (lo, hi) == (0,100)):
                t.update(x=0, y=0, width=w, height=h)
                n["label"] = "指针 · 原生刻度"
                n["components"] = [dict(_draw(base), visual="native.needle.blade", min=lo, max=hi,
                                        arcStart=start, arcSweep=sweep, stroke=stroke, reverse=reverse,
                                        accentColor=m["accentColor"], modeTint=_draw(source).get("modeTint", False)),
                                   dict(type="Binding", source=wire),
                                   dict(type="Visibility", condition="has:" + wire)]
                continue
            fx = _input_style(n, wire)
            pivot = fx["pivotX"]
            tail = _round(pivot*t["width"]*ratio)
            length = _round((1-pivot)*t["width"]*ratio) + tail
            half = t["height"]//2 if ratio == 1 else max(1, _round(min(arc*.45, radius*.045)))
            a = math.fmod(start, 360)
            b = a + _clamp(sweep, -360, 360)
            for motion in fx["motions"]:
                if motion["kind"] == "ROTATE":
                    motion.update(source=wire, inputMin=lo, inputMax=hi)
                    motion["from"], motion["to"] = (b, a) if reverse else (a, b)
                    if wire not in ("vehicle.speed", "vehicle.power_pct"):
                        motion.pop("smoothingMs", None)
            t.update(x=t["x"]+_round(pivot*t["width"])-tail, y=t["y"]+t["height"]//2-half,
                     width=length, height=2*half)
            fx["pivotX"] = tail/length
        elif n["id"] in ("hub", "rim", "dot"):
            if n["id"] == "hub":
                _input_style(n, wire)
            half = max(1, _round(t["width"]*.5*ratio))
            t.update(x=t["x"]+t["width"]//2-half, y=t["y"]+t["height"]//2-half, width=2*half, height=2*half)


def _definition(source):
    d = _draw(source)
    kind = d["component"]
    row = _index()[kind]
    base = CAT["components"][kind]["node"]
    t = source["transform"]
    variant = "layout"
    if kind == "NAV_LIMIT" and t["width"] == t["height"] == 40:
        variant = "compact"
    if kind in ("NAV_TRIP", "NAV_SERVICE") and d.get("visual") == "native.nav.footer":
        variant = "footer"
    nodes = _load(row, variant)
    if kind in ROADS:
        _road(nodes, t["width"], t["height"])
    accent = d.get("accentColor", "#2F7CF6")
    tint = d.get("modeTint", False)
    changed = accent != _draw(base)["accentColor"]
    retint = tint != _draw(base).get("modeTint", False)
    gauge = row.get("family") == "gauge"
    if changed or retint:
        for n in nodes[1:]:
            if n["id"] not in row.get("accent", ()):
                continue
            item = _draw(n)
            if retint or not gauge:
                item["modeTint"] = tint
            if changed or not gauge:
                item["accentColor"] = accent
                if not gauge or item["type"] != "INSTRUMENT":
                    item.update(colorDark=accent, colorLight=accent)
    if gauge:
        original = _draw(base)
        custom = (changed or retint or _source(source) != _source(base) or
                  any(t[k] != base["transform"][k] for k in ("width", "height")) or
                  any(d.get(k, original[k]) != original[k]
                      for k in ("min", "max", "stroke", "arcStart", "arcSweep", "reverse")))
        if custom:
            _gauge(nodes, source, base)
    resize(nodes, nodes[0]["id"], t["width"], t["height"], "free")
    return nodes


def _place(parts, source, existing):
    out = remap(parts, source["id"], existing)
    group = out[0]
    dz = source.get("zIndex", 10) - group.get("zIndex", 10)
    for key in ("parentId", "label", "zIndex", "topSafety", "visible", "locked"):
        if key in source:
            group[key] = source[key]
    group["transform"] = deepcopy(source["transform"])
    if _part(source, "Visibility"):
        group["components"] = [_draw(group), deepcopy(_part(source, "Visibility"))]
    draw = _draw(source)
    if "opacity" in draw:
        _draw(group)["opacity"] = draw["opacity"]
    for n in out[1:]:
        n["zIndex"] = n.get("zIndex", 10) + dz
        part = _draw(n)
        if (draw.get("params") and part.get("component") in ROADS and
                not part.get("visual", "").endswith(".messages")):
            part["params"] = deepcopy(draw["params"])
    return out


def create(args, existing=()):
    """Construct a TPL_ component. Meter inputs and road options are applied before conversion."""
    from studio import configure, TEMPLATES
    root = deepcopy(TEMPLATES[args.key]["node"])
    name = args.key.removeprefix("TPL_")
    ident = args.id or _available(root["id"], {n["id"] for n in existing})
    if name in CAT["components"]:
        source = deepcopy(CAT["components"][name]["node"])
        source["id"] = ident
        if args.parent and args.parent != "-":
            source["transform"].update(x=0, y=0)
        configure(source, args)
        require(not _draw(source).get("effects"), "请在模板展开后给具体绘制子节点添加效果")
        return _place(_definition(source), source, existing)
    nodes = _load(_index()[name])
    if args.box:
        resize(nodes, nodes[0]["id"], *args.box[2:], mode="free")
    out = remap(nodes, ident, existing)
    out[0]["transform"] = root["transform"]
    if args.parent and args.parent != "-":
        out[0]["transform"].update(x=0, y=0)
    previous = out[0].get("zIndex", 10)
    configure(out[0], args)
    for n in out[1:]:
        n["zIndex"] = n.get("zIndex", 10) + out[0].get("zIndex", 10) - previous
    return out


def expand(nodes, ident, model=None, files=None):
    """Replace a native instrument with its group. Existing child nodes keep their original IDs."""
    source = _unlocked(nodes, ident)
    draw = _draw(source)
    kind = draw.get("component")
    visual = draw.get("visual", "")
    require(draw["type"] == "INSTRUMENT" and (kind == "CAR" or kind in _index()),
            f"{ident} 不是可展开的原生组件")
    require(not visual.startswith("native.") or
            (kind in ("NAV_TRIP", "NAV_SERVICE") and visual == "native.nav.footer"),
            f"{ident} 已是专用绘制层，无需继续展开")
    require("effects" not in draw and "wallpaper" not in draw, "带有独立效果或壁纸的组件请保留原生节点")
    staged = {}
    if kind == "CAR":
        parts = _car(source, model, staged)
        require(not staged or files is not None, "车模展开需要草稿素材目录")
    else:
        parts = _definition(source)
    out = _place(parts, source, [n for n in nodes if n is not source])
    require(len(nodes) + len(out) <= 1001, "展开后总节点数会超过 1000 个")
    if staged:
        require(all(k not in files or files[k] == v for k,v in staged.items()), "车模素材与现有文件冲突")
        files.update(staged)
    at = nodes.index(source)
    nodes[at:at+1] = out
    return [n["id"] for n in out]


_DOORS = {"front_left":"左前门", "front_right":"右前门", "rear_left":"左后门", "rear_right":"右后门", "tail":"尾门"}
_LIGHTS = {"low_beam":"近光灯", "high_beam":"远光灯", "turn_left":"左转向", "turn_right":"右转向",
           "position":"示宽灯", "rear_fog":"后雾灯", "brake":"刹车灯", "reverse":"倒车灯", "ambient":"贯穿灯（云朵）"}


def _custom_car(params, width, height):
    from theme_check import skin_paths
    skin_paths(params, "CAR")
    variants = {}
    for key, value in params.get("combinations", {}).items():
        part, *doors = key.split("+")
        mask = sum(1 << list(_DOORS).index(d) for d in doors)
        variants.setdefault(part, []).append((-len(doors), mask, doors, value))

    def alternatives(key, on):
        return [dict(conditions=on + ["body:" + d for d in doors], assetDark=asset)
                for _, _, doors, asset in sorted(variants.get(key, []))]

    parts = []

    def part(key, label, fallback, states):
        if not states and not fallback:
            return
        image = dict(type="IMAGE", imageFit="fit", assetDark=fallback, cornerRadius=0)
        if states:
            image["effects"] = dict(states=states, hideDefault=not fallback)
        parts.append(dict(id=key, label=label, transform=dict(x=0, y=0, width=width, height=height),
                          components=[image]))

    part("body", "车身底图", params["body"], alternatives("body", []))
    for door, label in _DOORS.items():
        poses = params.get("doors", {}).get(door, {})
        states = [dict(conditions=[op + door], assetDark=poses[pose])
                  for pose, op in (("open", "body:"), ("close", "body_off:")) if poses.get(pose)]
        part(door, label, "", states)
    for light, label in _LIGHTS.items():
        on = ["state:eq100_ambient" if light == "ambient" else "body:" + light]
        states = alternatives(light, on)
        value = params.get("lights", {}).get(light)
        if value:
            states.append(dict(conditions=on, assetDark=value))
        part(light, label, "", states)
    return parts


def _car_image(path, model, files, t, height):
    rel = _image_name(path, model)
    src = ASSETS / "car" / rel
    require((ASSETS / "car").resolve() in src.resolve().parents, "车模来源路径异常")
    raw = src.read_bytes()
    require(raw.startswith(b"\x89PNG\r\n\x1a\n") and struct.unpack(">II",raw[16:24]) == (t["width"], t["height"]),
            f"原厂图层尺寸不符 {rel}")
    # IMAGE has no source-rect option. Keep the same rows as NavCarLayer.drawHeight.
    if height < t["height"]:
        import io
        try:
            from PIL import Image
        except ImportError:
            raise ValueError("拆分云朵车模需要 Pillow")
        out = io.BytesIO()
        with Image.open(io.BytesIO(raw)) as im:
            im.crop((0, 0, im.width, height)).save(out, format="PNG")
        raw = out.getvalue()
    name = f"assets/car/{model}/{hashlib.sha256(raw).hexdigest()[:12]}_{src.name}"
    files[name] = raw
    return name


def _builtin_car(model, width, height, files):
    """Use NavCarLayout draw order and the renderer's wheel-relative projection on all four models."""
    require(model in MODELS, "拆分内置车模请明确选择 F510S、F510C、F410S 或 EQ100，自动切换车型请保留 CAR")
    layers = _doc(ASSETS / "car" / model / "layout.json")["nodes"]
    base = next(n["transform"] for n in layers if _draw(n).get("params", {}).get("carBase"))
    half = 40 if model == "EQ100" else base["width"]/2
    scale = f32(114 / {"EQ100":75, "F410S":74}.get(model, base["height"]-12))
    reach = max([-n["transform"]["y"] for n in layers if _draw(n).get("params", {}).get("beam")] + [0])
    beam = min(scale, f32(138/reach)) if reach else scale
    factor = f32(min(width/200, height/272))
    pad_x, pad_y = (width-f32(200*factor))/2, (height-f32(272*factor))/2
    cx, ground = width/2, f32(pad_y + f32(252*factor))

    def place(n, left, top, right, bottom, part):
        x = _clamp(math.floor(cx + left*factor), 0, width-1)
        y = _clamp(math.floor(ground + top*factor), 0, height-1)
        w = _clamp(math.ceil(cx + right*factor)-x, 1, width-x)
        h = _clamp(math.ceil(ground + bottom*factor)-y, 1, height-y)
        inset = dict(w=w, h=h, x=x, y=y, padX=pad_x, padY=pad_y, scale=factor)
        if part:
            inset.update(l=left, t=top, r=right, b=bottom)
        n["transform"] = dict(x=x, y=y, width=w, height=h)
        _draw(n).update(visual="native.car.part" if part else "native.car.shadow", params=inset, overflow="fit",
                        colorDark="#00000000", colorLight="#00000000")

    shadow = dict(id="shadow", label="地面阴影", locked=False, components=[dict(type="BACKGROUND", cornerRadius=0)])
    rx, ry, cy = 31*114*50/56/44, 6*114/49, -2*114/49
    place(shadow, -rx, cy-ry, rx, cy+ry, False)
    for layer in layers:
        t, image = layer["transform"], _draw(layer)
        flags = image.get("params", {})
        h = min(86, t["height"]) if model == "EQ100" and flags.get("carBase") else t["height"]
        for key in ("assetDark", "assetLight"):
            if image.get(key):
                image[key] = _car_image(image[key], model, files, t, h)
        dx = t["x"] - half
        yscale = beam if flags.get("beam") and t["y"] < 0 else scale
        # Match Kotlin's single-precision intermediate values to retain the original filter phase.
        place(layer, f32(dx*scale), f32(f32(t["y"]*yscale)-114), f32((dx+t["width"])*scale),
              f32(f32((t["y"]+h)*scale)-114), True)
    return [shadow] + layers


def _car(source, model, files):
    raw = _draw(source).get("params") or {}
    if isinstance(raw, str):
        raw = json.loads(raw) if raw.strip().startswith("{") else {}
    w, h = source["transform"]["width"], source["transform"]["height"]
    if raw.get("source") == "custom":
        layers = _custom_car(raw, w, h)
    else:
        layers = _builtin_car(model, w, h, files)
    frame = dict(id="template_root", label=source.get("label", "车模"), zIndex=10,
                 transform=dict(x=0, y=0, width=w, height=h), components=[dict(type="GROUP", overflow="fit")])
    for layer in layers:
        layer.update(parentId=frame["id"], zIndex=10)
    return [frame] + layers
