"""Theme Studio component palette and node editing. Keep project I/O in wctheme.py."""
import copy
import templates
import json
from pathlib import Path

from theme_check import CAT, LYRIC_LINES, check_lyric_overflow, condition_ok, require, parse_theme_json

STUDIO = json.loads((Path(__file__).resolve().parents[1] / "references/studio.json").read_text("utf-8"))
TEMPLATES = templates.palette()
SINGLE = {**STUDIO["basic"], **STUDIO["states"], **CAT["shapes"], **CAT["components"]}
PALETTE = {**SINGLE, **STUDIO["presets"], **TEMPLATES}
MOTIONS = dict(zip(("ROTATE","TRANSLATE_X","TRANSLATE_Y","SCALE","OPACITY","BLINK","SCROLL"),
                   ("旋转","横向移动","纵向移动","缩放","不透明度","闪烁","文字滚动")))
ROLES = {"ink":"主文字","sub":"次文字","mute":"弱化文字","divider":"分隔线","slot":"槽位",
         "turn":"转向","lyric":"歌词","fuel":"燃油"}
META = {"visible", "locked", "topSafety", "zIndex", "label", "parentId"}
FLAGS = {"visible", "locked", "topSafety", "bold", "modeTint", "reverse"}
NUMBERS = set("zIndex anchor opacity fontSize precision blinkMs cornerRadius min max arcStart arcSweep "
              "stroke borderWidth borderOpacity".split())
STRINGS = set("label parentId format fontPath align overflow colorDark colorLight accentColor lampKey "
              "assetDark assetLight imageFit slotName dynamic visual borderColorDark borderColorLight".split())
OPTIONS = {"align": ("left","center","right"), "overflow": ("fit","clip","legacy","ellipsis"),
           "imageFit": ("fit","crop","stretch")}


CATEGORIES = sorted({source.split(".", 1)[0] for source in CAT["signals"]})
CATEGORY_LABELS = {"vehicle": "车辆与仪表", "battery": "电池", "fuel": "燃油", "media": "音乐与歌词",
                   "nav": "导航与巡航", "system": "系统", "app": "应用", "lamp": "指示灯", "alert":"车况告警", "bay":"智能副舱"}
PATTERNS = {"has": "有值", "missing": "无值", "lt": "数值小于", "le": "数值小于等于",
            "gt": "数值大于", "ge": "数值大于等于", "eq": "数值等于", "ne": "数值不等于"}


def list_items(kind, query, category=None):
    require(not category or kind in ("signals", "numeric"), "只有 signals、numeric 支持 --category")
    if kind == "categories":
        for key in CATEGORIES:
            count = sum(k.startswith(key + ".") for k in CAT["signals"])
            numbers = sum(k.startswith(key + ".") for k in CAT["numeric"])
            line = f"{key}  {CATEGORY_LABELS.get(key, key)}  {count} 项，其中 {numbers} 项数值"
            if query in line.casefold():
                yield line
        return
    if kind in ("motions", "colors"):
        entries = ((k, MOTIONS.get(k, "")) for k in CAT["motions"]) if kind=="motions" else (
            (k, f"{ROLES.get(k,'')}  夜 {v['colorDark']}  日 {v['colorLight']}") for k,v in CAT["colorRoles"].items())
        for key, label in entries:
            if query in (key+" "+label).casefold():
                yield f"{key}  {label}"
        return
    menus = {"components": PALETTE, "basic": {**STUDIO["basic"],**STUDIO["states"]},
             "shapes": CAT["shapes"], "templates": TEMPLATES, "instruments": CAT["components"],
             "presets": STUDIO["presets"]}
    if kind in menus:
        for key, item in menus[kind].items():
            root = item["node"] if "node" in item else item["nodes"][0]
            t = root["transform"]
            line = f"{key}  {item['groupLabel']} · {item['label']}  {t['width']}×{t['height']}"
            if key in TEMPLATES:
                line += "  [官方模板]"
            elif key in CAT["components"]:
                line += "  [原生]"
            if query in (line + " " + STUDIO["aliases"].get(key.removeprefix("TPL_"), "")).casefold():
                yield line
        return
    if kind == "conditions":
        items = [(k or "always", CAT["conditionLabels"].get(k,"") or "始终显示") for k in CAT["conditions"]]
        items += [(k, PATTERNS.get(k.partition(":")[0], "")) for k in CAT["conditionPatterns"]]
    elif kind == "numeric":
        items = [(k,CAT["signals"][k]) for k in CAT["numeric"]]
    elif kind == "lamps":
        items = list(CAT["lamps"].items())
        if "hv" not in CAT["lamps"]:
            items.append(("hv", "HV 高压上电，单灯显示用 INDICATOR"))
        items.append(("ALL_STRIP", "整条灯带，用于 LAMP"))
    else:
        items = CAT[kind].items()
    for k, text in items:
        if category and not k.startswith(category + "."):
            continue
        line = f"{k}  {text}"
        if query in line.casefold():
            yield line


def options(parser):
    parser.add_argument("--box", nargs=4, type=int, metavar=("X","Y","W","H"))
    parser.add_argument("--parent", help="父节点 ID，用 - 返回根级")
    parser.add_argument("--bind", help="V2 数据源，用 - 恢复固定文字")
    parser.add_argument("--condition", help="显示条件，用 always 清除")
    parser.add_argument("--page", type=int, choices=[-1] + CAT["pages"])
    parser.add_argument("--role", choices=tuple(CAT["colorRoles"])+("-",), help="关联日夜配色角色，- 解除关联")
    parser.add_argument("--effects", help="替换完整效果对象，JSON 或 @文件，- 清除")
    parser.add_argument("--state", action="append", default=[], help="追加状态，按第一个匹配项生效，JSON 或 @文件")
    parser.add_argument("--motion", action="append", default=[], help="添加或更新同类行为，JSON 或 @文件")
    parser.add_argument("--clear-states", action="store_true")
    parser.add_argument("--clear-motions", action="store_true")
    parser.add_argument("--set", action="append", default=[], metavar="属性=值",
                        help="可重复。如 --set fontSize=32 --set bold=true --set colorDark=#FAFAFA")


def drawing(n):
    return next(c for c in n["components"] if c["type"] not in ("Binding","Visibility"))


def sub(n, t):
    return next((c for c in n["components"] if c["type"] == t), {})


def object_option(value):
    if value.startswith("@"):
        path = Path(value[1:])
        require(path.is_file() and path.stat().st_size <= 4*1024*1024, f"效果文件无效 {path}")
        value = path.read_text(encoding="utf-8-sig")
    return parse_theme_json(value)


def apply_effects(d, args):
    role = getattr(args,"role",None)
    if role:
        params = d.setdefault("params", {})
        if isinstance(params, str):
            params = d["params"] = json.loads(params or "{}")
        require(isinstance(params,dict),"原参数不是对象，无法使用配色角色")
        if role == "-":
            params.pop("colorRole",None)
            if not params:
                d.pop("params")
        else:
            params["colorRole"] = role
            d.update(CAT["colorRoles"][role])
    if getattr(args,"effects",None) is not None:
        if args.effects == "-":
            d.pop("effects",None)
        else:
            d["effects"] = object_option(args.effects)
    effects = d.get("effects",{})
    if getattr(args,"clear_states",False):
        effects.pop("states",None)
    if getattr(args,"clear_motions",False):
        effects.pop("motions",None)
    for value in getattr(args,"state",()):
        effects.setdefault("states",[]).append(object_option(value))
    for value in getattr(args,"motion",()):
        obj = object_option(value)
        kind = obj.get("kind")
        require(kind in CAT["motions"], f"行为类型无效 {kind}")
        motions = effects.setdefault("motions",[])
        index = next((i for i,m in enumerate(motions) if m["kind"]==kind),len(motions))
        motions[index:index+1] = [obj]
    if effects:
        d["effects"] = effects
    else:
        d.pop("effects",None)


def set_field(n, opt):
    field, eq, value = opt.partition("=")
    require(eq and field, f"属性应写成 字段=值，收到 {opt}")
    d = drawing(n)
    if field.startswith(("params.","effects.")):
        parts = field.split(".")
        require(all(parts), f"参数路径无效 {field}")
        if parts[0] == "params" and isinstance(d.get("params"),str):
            d["params"] = json.loads(d["params"] or "{}")
        obj = d
        for part in parts[:-1]:
            if isinstance(obj,list):
                require(part.isdecimal() and int(part)<len(obj), f"{field} 下标无效")
                obj = obj[int(part)]
            else:
                require(isinstance(obj,dict), f"{field} 父项不是对象")
                obj = obj.setdefault(part,{})
        try:
            val = json.loads(value)
        except ValueError:
            val = value
        last = parts[-1]
        if isinstance(obj,list):
            require(last.isdecimal() and int(last)<len(obj), f"{field} 下标无效")
            obj[int(last)] = val
        else:
            require(isinstance(obj,dict), f"{field} 父项不是对象")
            obj[last] = val
        return
    if field in FLAGS:
        require(value in ("true","false"), f"{field} 需要 true 或 false")
        value = value == "true"
    elif field in NUMBERS:
        value = json.loads(value)
        require(type(value) in (int,float), f"{field} 需要数字")
    elif field == "params":
        value = json.loads(value)
        require(isinstance(value,dict), "params 需要 JSON 对象")
    else:
        require(field in STRINGS, f"未知属性 {field}，位置和信号请用 --box、--bind、--condition 或 --page")
        require(field not in OPTIONS or value in OPTIONS[field], f"{field} 选项无效 {value}")
    target = n if field in META else n["transform"] if field == "anchor" else d
    target[field] = value


def change_lyric_line(n, d, old, new, auto_condition):
    """Only follow the original lyric guard, leaving unrelated conditions and styles in place."""
    vis = sub(n, "Visibility")
    guard = vis.get("condition", "")
    if auto_condition and (guard == "has:" + old or old == "media.lyric_current" and guard == "media:lyrics"):
        vis["condition"] = "has:" + new if new in LYRIC_LINES else ""
    if new not in LYRIC_LINES and d.get("overflow") == "ellipsis":
        d["overflow"] = "fit"
    if new in LYRIC_LINES and n.get("label") == CAT["signals"][old]:
        n["label"] = CAT["signals"][new]
    # A timed current-line scroll would otherwise turn into a looping ticker on a neighbour.
    if old == "media.lyric_current" and d.get("visual") == "native.music.lyric":
        fx = d.get("effects", {})
        motions = fx.get("motions", [])
        if any(m["kind"] == "SCROLL" for m in motions):
            fx["motions"] = [m for m in motions if m["kind"] != "SCROLL"]
            if not fx["motions"]:
                fx.pop("motions")
            d.pop("visual")


def configure(n, args):
    if args.parent is not None:
        n["parentId"] = "" if args.parent == "-" else args.parent
    if args.box:
        require(min(args.box[2:]) >= 1, "节点宽高应为正整数")
        n["transform"].update(zip(("x","y","width","height"), args.box))
    d = drawing(n)
    old_source = sub(n,"Binding").get("source")
    if args.bind is not None and old_source in LYRIC_LINES and args.bind != old_source:
        change_lyric_line(n, d, old_source, args.bind, args.condition is None)
    apply_effects(d, args)
    if args.bind is not None:
        source = args.bind
        require(source == "-" or source in CAT["signals"], f"无效绑定 {source}，请查 list signals")
        kind = d.get("component", d["type"])
        if kind=="BACKGROUND" and d.get("effects",{}).get("shape",{}).get("kind")=="SEGMENTS":
            kind = "SEGMENTS"
        if kind == "TEXT":
            if source == "vehicle.speed":
                n["topSafety"] = True
            if source != old_source and not (old_source in LYRIC_LINES and source in LYRIC_LINES):
                d["format"] = "文字" if source == "-" else "%s"
                if source not in CAT["numeric"]:
                    d.pop("precision", None)
        elif kind == "POWER_RAIL":
            require(source == "vehicle.power_pct", "POWER_RAIL 绑定 vehicle.power_pct")
        else:
            require(kind in ("PROGRESS_BAR","ARC_GAUGE","NEEDLE","TRAIL","SEGMENTS"),
                    f"{kind} 无手动数据源，组件会自行读取状态")
            require(source in CAT["numeric"], f"{kind} 需要数值源")
            if source == "fuel.bars" and source != sub(n,"Binding").get("source"):
                d.update(min=0,max=100)
            elif args.command != "edit" or args.replace:
                d.update(min=-100 if source=="vehicle.power_pct" else 0,
                         max=180 if source=="vehicle.speed" else 100)
            elif source != sub(n,"Binding").get("source"):
                d.setdefault("min", -100 if old_source=="vehicle.power_pct" else 0)
                d.setdefault("max", 180 if old_source=="vehicle.speed" else 100)
        n["components"] = [c for c in n["components"] if c["type"] != "Binding"]
        if source != "-":
            n["components"].append(dict(type="Binding",source=source))
    if args.page is not None or args.condition is not None:
        vis = sub(n,"Visibility")
        page = args.page if args.page is not None else vis.get("page",-1)
        cond = args.condition if args.condition is not None else vis.get("condition","")
        if cond == "always":
            cond = ""
        require(condition_ok(cond), f"无效显示条件 {cond!r}")
        n["components"] = [c for c in n["components"] if c["type"] != "Visibility"]
        if page >= 0 or cond:
            n["components"].append(dict(type="Visibility",page=page,condition=cond))
    for opt in args.set:
        set_field(n, opt)
    check_lyric_overflow(d, sub(n, "Binding").get("source"), n["id"])


def create(args, existing=()):
    if args.key in TEMPLATES:
        return templates.create(args,existing)
    item = PALETTE[args.key]
    preset = "nodes" in item
    nodes = copy.deepcopy(item["nodes"] if preset else [item["node"]])
    root = nodes[0]
    if preset:
        require(args.bind is None, "车速组预设的数据源在子节点上")
        from components import has_backdrop
        if not has_backdrop(existing,*getattr(args,"canvas",(1280,480))):
            for child in nodes[1:]:
                d = drawing(child)
                d["colorLight"] = d.get("colorDark", "#E8EDF4")
        if args.parent not in (None,"-"):
            root["transform"].update(x=0,y=0)
    elif args.parent and args.parent != "-":
        root["transform"].update(x=0,y=0)
    used = {n["id"] for n in existing}
    stem = args.id or root["id"]
    suffixes = ["","_value","_unit"] if preset else [""]
    ident, i = stem, 2
    while any(ident+s in used for s in suffixes):
        require(args.id is None, f"ID 或其子节点已存在 {ident}")
        ident = f"{stem}_{i}"
        i += 1
    for n, suffix in zip(nodes, suffixes):
        n["id"] = ident + suffix
        if suffix:
            n["parentId"] = ident
            if args.box:
                w, h = args.box[2:]
                require(h >= 2, "车速组至少需要两行高度")
                t = n["transform"]
                split = max(1,min(h-1,round(108*h/150)))
                t.update(width=w,y=0 if suffix=="_value" else split,
                         height=split if suffix=="_value" else min(h-split,max(1,round(40*h/150))))
                drawing(n)["fontSize"] = max(1,min(512,round(drawing(n)["fontSize"]*min(w/200,h/150))))
    configure(root,args)
    return nodes


def change(layout, args):
    nodes = layout["nodes"]
    if args.command == "add":
        added = create(args, nodes)
        nodes.extend(added)
        return [n["id"] for n in added]
    n = next((x for x in nodes if x["id"] == args.id), None)
    require(n is not None, f"找不到节点 {args.id}")
    if args.replace:
        fresh = copy.deepcopy(SINGLE[args.replace]["node"])
        before = drawing(n)
        if "opacity" in before:
            drawing(fresh)["opacity"] = before["opacity"]
        if sub(n,"Visibility"):
            fresh["components"].append(sub(n,"Visibility"))
        n.setdefault("locked", before["type"] == "BACKGROUND")
        previous = SINGLE.get(before.get("component",before["type"]), {})
        if n.get("label") == previous.get("label"):
            n["label"] = fresh["label"]
        n["topSafety"] = n.get("topSafety",False) or fresh.get("topSafety",False)
        n["components"] = fresh["components"]
    configure(n,args)
    return [n["id"]]
