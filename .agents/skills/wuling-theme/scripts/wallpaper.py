"""Theme V2 wallpaper rules and MP4 metadata checks. Playback is verified on Android only."""
import json
import re
import uuid

from theme_check import bounded, require

STATES = ("parked", "driving", "charging", "navigation", "cruise", "eco", "eco_plus", "normal", "sport")
KEYS = ("default", "day", "night") + tuple(k + suffix for suffix in ("", "+day", "+night") for k in STATES)
TEXT = {"kind", "fit", "color", "endColor", "overlay", "shade", "asset", "poster"}
BOOL = {"flipX", "flipY", "loop"}
RANGES = {
    "dim": (0, 100), "brightness": (-100, 100), "contrast": (-100, 100), "saturation": (-100, 100),
    "temperature": (-100, 100), "hue": (0, 360), "blur": (0, 30), "opacity": (0, 100),
    "vignette": (0, 100), "overlayOpacity": (0, 100), "shadeAmount": (0, 100), "zoom": (1, 5),
    "offsetX": (-1, 1), "offsetY": (-1, 1), "startMs": (0, 2**63-1), "endMs": (0, 2**63-1),
}
CHOICES = {"rotation": (0, 90, 180, 270), "speed": (.5, .75, 1, 1.25, 1.5, 2), "fps": (5, 10, 15, 20, 30, 45, 60)}


def inspect_video(name, raw):
    """Check a local MP4's video sample descriptions and media header, without unpacking samples."""
    def boxes(buf, start=0):
        while start < len(buf):
            require(start+8 <= len(buf), f"不完整的 MP4 数据块 {name}")
            size = int.from_bytes(buf[start:start+4], "big")
            tag = bytes(buf[start+4:start+8])
            header = 8
            if size == 1:
                size = int.from_bytes(buf[start+8:start+16], "big")
                header = 16
            elif size == 0:
                size = len(buf)-start
            require(header <= size <= len(buf)-start, f"MP4 数据块长度无效 {name}")
            yield tag, buf[start+header:start+size]
            start += size

    def child(buf, tag):
        for key, data in boxes(buf):
            if key == tag:
                return data
        raise ValueError(f"{name} 缺少 MP4 {tag!r}")

    require(raw[4:8] == b"ftyp" and raw[8:12] not in (b"qt  ", b"3gp4", b"3gp5", b"3gp6"),
            f"{name} 需要 MP4 容器")
    movie = memoryview(raw)
    require(any(key == b"mdat" and data for key, data in boxes(movie)), f"视频数据为空 {name}")
    for key, track in boxes(child(movie, b"moov")):
        if key != b"trak":
            continue
        media = child(track, b"mdia")
        if child(media, b"hdlr")[8:12] != b"vide":
            continue
        stsd = child(child(child(media, b"minf"), b"stbl"), b"stsd")
        for codec, entry in boxes(stsd, 8):
            if codec not in (b"avc1", b"avc3", b"hvc1", b"hev1", b"mp4v"):
                continue
            width = int.from_bytes(entry[24:26], "big")
            height = int.from_bytes(entry[26:28], "big")
            require(0 < min(width, height) <= 1088 and max(width, height) <= 1920, f"{name} 视频尺寸无效")
            mdhd = child(media, b"mdhd")
            require(len(mdhd) >= 20 and mdhd[0] in (0, 1), f"{name} 视频头无效")
            pos, end = (20, 32) if mdhd[0] else (12, 20)
            scale = int.from_bytes(mdhd[pos:pos+4], "big")
            duration = int.from_bytes(mdhd[pos+4:end], "big")
            require(len(mdhd) >= end and scale and duration, f"{name} 无法确定视频时长")
            return (duration*1000 + scale-1)//scale
    raise ValueError(f"{name} 未发现支持的视频轨，请使用 H.264 MP4")


def _rule_styles(wall, key):
    require(isinstance(wall, dict) and type(wall.get("decorations", True)) is bool
            and set(wall) <= {"rules", "decorations"}, f"{key} 壁纸参数无效")
    rules = wall["rules"]
    require(isinstance(rules, list) and len(rules) <= len(KEYS), f"{key} 壁纸规则数量无效")
    seen = set()
    for rule in rules:
        condition = rule["whenKey"]
        require(condition in KEYS and condition not in seen and "default" not in seen,
                f"{key} 壁纸条件无效或重复，default 需排在最后")
        seen.add(condition)
        extra = rule.get("additionalStyles", [])
        require(isinstance(extra, list) and len(extra) < 20, f"{key}.{condition} 轮播最多 20 项")
        bounded(rule.get("intervalSeconds", 10), 5, 3600, f"{key}.{condition}.intervalSeconds")
        yield condition, rule["style"]
        for index, style in enumerate(extra, 2):
            yield f"{condition}[{index}]", style


def has_high_fps(wall):
    """Explicit fps values also affect compatibility on static styles."""
    return any(style.get("fps", 15) > 30 for _, style in _rule_styles(wall, "wallpaper"))


def check(wall, key, asset, draft, *, notes=None, max_fps=None):
    for condition, s in _rule_styles(wall, key):
        require(isinstance(s, dict) and set(s) <= TEXT | BOOL | RANGES.keys() | CHOICES.keys(),
                f"{key} 含未支持的壁纸属性")
        for k, value in s.items():
            label = f"{key}.{condition}.{k}"
            if k in RANGES:
                bounded(value, *RANGES[k], label, k not in ("zoom", "offsetX", "offsetY"))
            elif k in CHOICES:
                require((type(value) is int or (k == "speed" and type(value) is float))
                        and value in CHOICES[k], f"{label} 选项无效，可选 {', '.join(map(str, CHOICES[k]))}")
            elif k in BOOL:
                require(type(value) is bool, f"{label} 应为布尔值")
            elif k in TEXT:
                require(type(value) is str, f"{label} 应为字符串")
            if k in ("color", "endColor", "overlay"):
                require(re.fullmatch(r"#[a-fA-F0-9]{6}(?:[a-fA-F0-9]{2})?", value), f"{label} 颜色无效")
        kind = s.get("kind", "image")
        require(kind in ("solid", "gradient", "image", "video") and
                s.get("fit", "crop") in ("crop", "fit", "stretch", "center") and
                s.get("shade", "none") in ("none", "top", "bottom", "left", "right", "center", "edges"),
                f"{key} 壁纸类型、适配或遮罩无效")
        # Android validates explicit playback parameters even on an image or solid style.
        fps = s.get("fps", 15 if kind == "video" else None)
        if fps is not None:
            where = f"{key}.{condition}.fps"
            require(max_fps is None or fps <= max_fps, f"{where} 为 {fps}，超过目标壁纸上限 {max_fps} FPS")
            if fps > 30 and notes is not None:
                notes.append(f"{where} 为 {fps}，最低基座为 1.0.5（10005）。v1.0.4 发布版最高 30 FPS")
        src, poster = s.get("asset"), s.get("poster")
        start, end = s.get("startMs", 0), s.get("endMs", 0)
        require(not end or end > start, f"{key} 结束时间必须晚于起始时间")
        if kind == "video":
            require(draft or (src and poster), f"{key} 需要视频与静态封面")
            if src:
                duration = asset(src, "videos")
                require(start < duration and end <= duration, f"{key} 裁切超出视频时长 {duration} ms")
            if poster:
                asset(poster, "assets")
        else:
            require(not poster, f"{key} 仅视频可附带封面")
            if kind == "image":
                require(draft or src, f"{key} 请选择壁纸图片")
                if src:
                    asset(src, "assets")
            else:
                require(not src, f"{key} 纯色和渐变不接受图片路径")


def options(parser):
    from pathlib import Path
    parser.add_argument("--when", choices=KEYS, default="default")
    parser.add_argument("--kind", choices=("solid", "gradient", "image", "video"))
    parser.add_argument("--source", type=Path, help="导入一张本地图片或 MP4")
    parser.add_argument("--poster", type=Path, help="MP4 的本地静态封面")
    target = parser.add_mutually_exclusive_group()
    target.add_argument("--append", action="store_true", help="追加一项到当前场景的轮播列表")
    target.add_argument("--item", type=int, help="编辑或移除指定项，从 1 开始")
    parser.add_argument("--interval-seconds", type=int, help="当前场景的轮播间隔，5 至 3600 秒，默认 10 秒")
    parser.add_argument("--decorations", choices=("on", "off"), help="保留或隐藏官方背景分隔线及环境光")
    parser.add_argument("--remove", action="store_true", help="移除场景，配合 --item 时仅移除指定项")
    parser.add_argument("--first", action="store_true", help="将当前规则排到最前面")
    parser.add_argument("--set", action="append", default=[], metavar="属性=值", help="如 dim=40、zoom=1.5、fps=10")


def update(drawing, args):
    require(drawing.get("component", drawing["type"]) in ("BACKGROUND", "NAV_BACKDROP"),
            "仅支持 BACKGROUND 或 NAV_BACKDROP")
    wall = drawing.setdefault("wallpaper", {"rules": []})
    rules = wall["rules"]
    rule = next((r for r in rules if r["whenKey"] == args.when), None)
    if args.item is not None:
        require(rule, "找不到指定场景")
        bounded(args.item, 1, 1 + len(rule.get("additionalStyles", [])), "--item")
    if args.remove:
        require(not args.append and args.interval_seconds is None, "移除时不能追加或设置间隔")
        require(rule, "找不到要删除的规则")
        if args.item is not None:
            require(rule.get("additionalStyles"), "场景仅剩一项，删除整个场景请单独使用 --remove")
            extra = rule["additionalStyles"]
            if args.item == 1:
                rule["style"] = extra.pop(0)
            else:
                extra.pop(args.item - 2)
            if not extra:
                del rule["additionalStyles"]
            return {}
        rules.remove(rule)
        if not rules:
            del drawing["wallpaper"]
        return {}
    if args.decorations:
        wall["decorations"] = args.decorations == "on"
    if args.append:
        require(args.kind or args.source, "追加时请用 --source 或 --kind 指定新画面")
    if rule is None:
        rule = {"whenKey": args.when, "style": {}}
        rules.insert(len(rules) if args.when == "default" else 0, rule)
    elif args.append:
        extra = rule.setdefault("additionalStyles", [])
        require(len(extra) < 19, "单个场景最多轮播 20 项")
        extra.append({})
    if args.first and args.when != "default":
        rules.remove(rule)
        rules.insert(0, rule)
    if args.interval_seconds is not None:
        rule["intervalSeconds"] = bounded(args.interval_seconds, 5, 3600, "--interval-seconds")
    files = {}

    def save(path, video=False):
        ext = path.suffix.lower()
        require(path.is_file() and path.stat().st_size <= 16*1024*1024, f"找不到文件或超出 16 MiB {path}")
        folder = "videos" if video else "assets"
        key = f"{folder}/wallpaper/{uuid.uuid4().hex}{ext}"
        files[key] = path.read_bytes()
        return key

    styles = [rule["style"], *rule.get("additionalStyles", [])]
    style = styles[-1] if args.append else styles[(args.item or 1) - 1]
    kind = args.kind or (("video" if args.source.suffix.lower() == ".mp4" else "image")
                         if args.source else style.get("kind", "image" if style.get("asset") else "solid"))
    if kind != style.get("kind", "image") or args.source:
        for field in ("asset", "poster", "startMs", "endMs"):
            style.pop(field, None)
    if style.get("kind") == "video" and kind != "video":
        for field in ("fps", "speed", "loop"):
            style.pop(field, None)
    style["kind"] = kind
    if args.source:
        style["asset"] = save(args.source, video=kind == "video")
    if args.poster:
        style["poster"] = save(args.poster)
    for pair in args.set:
        k, eq, v = pair.partition("=")
        require(eq and k not in {"kind", "poster", "asset"}, f"请用 --kind/--source/--poster 或属性=值，收到 {pair}")
        style[k] = v if k in TEXT else json.loads(v)
    require(kind not in ("video", "image") or style.get("asset"), "请通过 --source 指定素材")
    require(kind != "video" or style.get("poster"), "请通过 --poster 指定静态封面")
    return files
