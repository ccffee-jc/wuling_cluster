#!/usr/bin/env python3
"""Offline Wuling Cluster V2 theme workshop. Run with Python 3.9+."""
import argparse
import copy
import hashlib
import io
import json
from pathlib import Path
import re
import stat
import struct
import sys
import uuid
import zipfile

sys.dont_write_bytecode = True
import studio
import components
import templates
import wallpaper
from theme_check import CAT, EXTENDED_LYRICS, KNOWN, require, verify_scene, parse_theme_json as parse

M = 1024 * 1024
RESERVED = {"nav_fullbleed_hud", "music_fullscreen_stage", "apple_triple_cluster"}
DEFAULT_MODELS = ("F510C", "F510S", "F410S", "EQ100")
TARGETS = ("MULTI_XG10", *DEFAULT_MODELS, "ICV224_XG10")
ROOTS = {"manifest.json", "layout.json", "resources.json", "preview.png"}
RUNTIME4_SIGNALS = {
    "vehicle.fuel_gauge_percent", "vehicle.energy_flow_code", "vehicle.energy_flow_engine_active",
    "vehicle.energy_flow_engine", "vehicle.last_50km_fuel_l_per_100km",
    "vehicle.cumulative_fuel_l_per_100km", "vehicle.instant_fuel_l_per_100km",
}
RUNTIME4_SIGNALS.update(k for k in CAT["signals"] if k.startswith("alert.") or k=="bay.currentPage")
RUNTIME4_CONDITIONS = {"state:tire_warning", "state:flow_engine_on", "state:flow_engine_off", "model:EQ100", "state:eq100_ambient"}
APP_105_COMPONENTS = {"ENERGY_FLOW", "NAV_MAP"}
APP_105_SIGNALS = {
    "nav.curSegNum", "nav.mapSpeed", "nav.nextSegRemainTime", "nav.roadSpeedRaw", "nav.routeAllTime",
}


def signal_runtime(key):
    if key in EXTENDED_LYRICS:
        return 5
    return 4 if key in RUNTIME4_SIGNALS else 2


def layout_requirements(doc, required_signals=()):
    """Track runtime and released App versions separately, including hidden nodes and groups."""
    runtime, app = 2, 1
    signals = set(required_signals)
    for node in doc["nodes"]:
        for part in node["components"]:
            if part.get("component") in APP_105_COMPONENTS:
                runtime, app = 5, 10005
            if part.get("overflow") == "ellipsis":
                runtime = 5
            if part["type"] == "INSTRUMENT" or part.get("dynamic") or part.get("borderWidth", 0) > 0:
                app = max(app, 10002)
            params = part.get("params") or {}
            if isinstance(params,str):
                params = parse(params) if params else {}
            if ("effects" in part or part.get("visual","").startswith("native.") or
                    params.get("colorRole") in CAT["colorRoles"] or
                    (part.get("params") not in (None,"") and part.get("component") in ("NAVIGATION","NAV_LANES","ASSIST_ROAD")) or
                    (part.get("dynamic")=="media.cover" and not (part.get("assetDark") or part.get("assetLight")))):
                runtime = max(runtime, 4)
            if part["type"] == "Binding":
                signals.add(part["source"])
            effects = part.get("effects", {})
            signals.update(motion.get("source", "") for motion in effects.get("motions", []))
            conditions = [c for state in effects.get("states", []) for c in state.get("conditions", [])]
            if part["type"] == "Visibility":
                conditions.append(part.get("condition", ""))
            for condition in conditions:
                if condition.startswith("media:bay.") or condition in RUNTIME4_CONDITIONS:
                    runtime = max(runtime, 4)
                signals.add(condition.partition(":")[2].partition(":")[0])
            if part.get("component") == "CAR":
                if params.get("source") and ("ambient" in params.get("lights", {}) or
                        any(k.startswith("ambient+") for k in params.get("combinations", {}))):
                    runtime = max(runtime, 4)
            if "wallpaper" in part:
                runtime = max(runtime, 3)
                app = max(app, 10005 if wallpaper.has_high_fps(part["wallpaper"]) else 10002)
    for signal in signals:
        runtime = max(runtime, signal_runtime(signal))
        if signal in APP_105_SIGNALS:
            app = max(app, 10005)
    return runtime, app


def encode(obj):
    return (json.dumps(obj, ensure_ascii=False, allow_nan=False, indent=2) + "\n").encode("utf-8")


def safe(name, directory=False):
    parts = name.split("/")
    require(0 < len(name.encode("utf-16-le")) <= 512 and not re.search(r'[\x00-\x1f\x7f-\x9f<>:"\\|?*]',name)
            and all(p.strip() and not p.endswith((".", " ")) and not
                    re.fullmatch(r"(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\..*)?",p) for p in parts),
            f"不支持的文件路径 {name!r}")
    if directory:
        return
    ext = Path(name).suffix.lower()
    require(name in ROOTS or (name.startswith("variants/") and name.endswith(".json")) or
            (name.startswith("assets/") and ext in (".png", ".jpg", ".jpeg", ".webp")) or
            (name.startswith("videos/") and ext == ".mp4") or
            (name.startswith("fonts/") and ext in (".ttf", ".otf")), f"包中无法使用 {name}")
    return (4 if name.endswith(".json") else 16) * M


def read_zip(path):
    require(path.stat().st_size <= 100*M, "主题压缩包超过 100 MiB")
    data, seen, total = {}, set(), 0
    with zipfile.ZipFile(path) as z:
        require(len(z.infolist()) <= 1024, "ZIP 超出 1024 项")
        for item in z.infolist():
            key = item.filename.rstrip("/")
            require(key.casefold() not in seen and not stat.S_ISLNK(item.external_attr >> 16), f"重复路径或链接 {key}")
            seen.add(key.casefold())
            if item.is_dir():
                safe(key, directory=True)
                require(item.file_size == 0, f"异常目录 {key}")
                continue
            total += item.file_size
            require(item.file_size <= safe(key) and total <= 96*M, f"ZIP 条目超限 {key}")
            require(item.compress_type in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED) and not item.flag_bits & 1,
                    f"请使用无密码 ZIP，压缩方式为 deflate 或 store，检查 {key}")
            data[key] = z.read(item)
    return data


def inspect_asset(name, raw):
    if name.startswith("videos/"):
        return wallpaper.inspect_video(name, raw)
    if name.startswith("fonts/"):
        require(len(raw) > 12 and raw[:4] in (b"\x00\x01\x00\x00",b"OTTO",b"true"), f"字体格式错误 {name}")
        count = int.from_bytes(raw[4:6],"big")
        require(0 < count <= min(4095,(len(raw)-12)//16), f"字体表损坏 {name}")
        tags = set()
        for k in range(count):
            tag, _, offset, size = struct.unpack_from(">4sIII",raw,12+k*16)
            require(tag not in tags and 12+16*count <= offset and offset+size <= len(raw), f"字体表重复或越界 {name}")
            require(size >= {b"head":54,b"maxp":6,b"cmap":4}.get(tag,0), f"字体表不完整 {name}")
            tags.add(tag)
        require({b"head",b"maxp",b"cmap",b"hmtx",b"hhea"} <= tags and
                ({b"glyf",b"loca"} <= tags or tags & {b"CFF ",b"CFF2"}), f"字体缺少字形或必要表 {name}")
        return
    try:
        from PIL import Image
    except ImportError:
        raise ValueError("含图片或预览的主题需要 Pillow，纯组件主题可只用标准库")
    with Image.open(io.BytesIO(raw)) as im:
        require(im.format in ({"PNG"} if name=="preview.png" else {"PNG","JPEG","WEBP"})
                and im.width*im.height <= 8388608, f"图片格式或像素数不符 {name}")
        im.load()
        return im.size


def validate(path, preview=None, *, draft=False, overlay=None, max_wallpaper_fps=None):
    """For a directory, compute a fresh resource index. For an archive, verify its actual index."""
    require(path.is_file() or path.is_dir(), f"主题路径不存在 {path}")
    data = read_zip(path) if path.is_file() else None
    root = path.resolve()
    files, sizes, resources, notes = {}, {}, [], []
    def read(key):
        if key in files:
            return files[key]
        limit = safe(key)
        if overlay and key in overlay:
            raw = overlay[key]
        elif data is not None:
            require(key in data, f"ZIP 缺少 {key}")
            raw = data[key]
        else:
            p = (root/key).resolve()
            require(root in p.parents and p.is_file() and p.stat().st_size <= limit, f"找不到或文件超限 {key}")
            raw = p.read_bytes()
        require(len(raw) <= limit and sum(map(len,files.values())) + len(raw) <= 96*M, f"文件超限 {key}")
        files[key] = raw
        return raw
    def asset(key, folder):
        require(key.startswith(folder + "/"), f"{key} 应位于 {folder}/")
        if key not in sizes:
            sizes[key] = inspect_asset(key, read(key))
        return sizes[key]

    if data is None and not (root/"manifest.json").exists() and (root/"layout.json").is_file():
        require(draft, "这是独立组件目录。使用 check 目录 --draft，或先 insert 到完整主题再打包")
        layout = parse(read("layout.json"))
        frame = components.frame(layout)
        rows = verify_scene(layout,frame["width"],frame["height"],"独立组件",asset,notes,draft=True,
                            standalone=True, max_wallpaper_fps=max_wallpaper_fps)
        print(f"独立组件 · {len(rows)} 节点 · {len(sizes)} 素材")
        for note in dict.fromkeys(notes):
            print("提醒",note)
        return files,rows
    manifest = parse(read("manifest.json"))
    ident = manifest["id"]
    require(re.fullmatch(r"[A-Za-z0-9_-]{1,128}",ident) and manifest["name"].strip(), "主题 ID 或名称错误")
    runtime = manifest.get("minRuntime", 1)
    require(manifest["schemaVersion"] == 2 and type(runtime) is int and 1 <= runtime <= 5,
            "仅支持 V2，minRuntime 须为 1 至 5 的整数")
    if ident.startswith("preset_") or ident in RESERVED:
        notes.append("内置 ID 会被应用重命名。新主题建议换用独立 ID")
    for field,limit in (("version",64),("minAppVersionName",64),("name",256),("author",256),
                        ("description",8192),("modelId",64)):
        value = manifest.get(field,"")
        require(isinstance(value,str) and len(value.encode("utf-16-le"))<=2*limit, f"清单字段 {field} 格式或长度有误")
    models = manifest.get("supportedModels",[])
    require(isinstance(models,list) and len(models)<=32 and
            all(isinstance(k,str) and re.fullmatch("[A-Za-z0-9_-]{1,64}",k) for k in models)
            and len(set(models))==len(models),"适用车型无效或重复")
    notices = manifest.get("thirdPartyNotices",[])
    require(isinstance(notices,list) and len(notices)<=64 and all(isinstance(v,str) for v in notices),
            "第三方声明应为至多 64 条文本")
    needs = manifest.get("requiredSignals",[])
    require(isinstance(needs,list) and len(needs) <= 512, "清单最多声明 512 个必需信号")
    require(set(needs) <= KNOWN,
            "requiredSignals 包含未知信号，查 list signals")
    main = parse(read("layout.json"))
    scene = verify_scene(main, manifest["width"], manifest["height"], "主布局", asset, notes, draft,
                         max_wallpaper_fps=max_wallpaper_fps)
    variants = manifest.get("variants",{})
    # The app may populate supportedModels for a generic theme. Only explicit targeting needs EQ100 support.
    eq100 = manifest.get("modelId") == "EQ100" or "EQ100" in variants
    require(isinstance(variants,dict) and len(variants)<=32, "变体数量或类型错误")
    floor, app_floor = layout_requirements(main, needs)
    if eq100:
        floor = max(floor, 4)
    for target, key in variants.items():
        require(re.fullmatch("[A-Za-z0-9_-]{1,64}",target),f"变体 ID 无效 {target}")
        require(key.startswith("variants/") and key.endswith(".json"), f"变体路径错误 {key}")
        if target not in TARGETS:
            notes.append(f"当前车型档案可能无法匹配 {target}")
        variant = parse(read(key))
        verify_scene(variant,variant["width"],variant["height"],target,asset,notes,draft,
                     max_wallpaper_fps=max_wallpaper_fps)
        variant_runtime, variant_app = layout_requirements(variant)
        floor = max(floor, variant_runtime)
        app_floor = max(app_floor, variant_app)

    code = manifest.get("minAppVersionCode", 1)
    require(type(code) is int and 1 <= code <= 2147483647, "minAppVersionCode 须为正整数")
    declared = max(runtime, floor)
    wanted = max(code, app_floor, 10004 if declared >= 4 else 1)
    name = (f"{wanted // 10000}.{wanted // 100 % 100}.{wanted % 100}"
            if wanted>=10000 else manifest.get("minAppVersionName",""))
    if runtime<floor or code<wanted or manifest.get("minAppVersionName","")!=name:
        if data is None:
            manifest.update(minRuntime=declared, minAppVersionCode=wanted, minAppVersionName=name)
            files["manifest.json"] = encode(manifest)
            notes.append(f"打包时将声明 minRuntime={declared}，最低 App 版本 {name}（{wanted}），布局保持 V2")
        elif floor >= 3 or declared >= 4 or app_floor >= 10005:
            require(False, f"此主题须声明 minRuntime={declared}、minAppVersionCode={wanted}、minAppVersionName={name}")
        else:
            notes.append("旧主题兼容导入，重新打包时将补齐版本下限")
    if any(key.startswith("videos/") for key in sizes):
        notes.append("仅校验 MP4 结构、尺寸与时长，解码及播放需使用新版 App 确认")
    for key in sorted(set(sizes) | set(variants.values())):
        raw = files[key]
        resources.append(dict(id=key,path=key,type=key.split("/")[0],size=len(raw),sha256=hashlib.sha256(raw).hexdigest()))
    require(len(resources)<=1020 and sum(r["size"] for r in resources) < 88*M,"超出应用重新导出的资源限制")
    if data is not None:
        entries = parse(read("resources.json"))["resources"]
        require(isinstance(entries, list) and all(x["id"]==x["path"] and isinstance(x["sha256"],str)
                for x in entries), "资源索引须含一致的 id、path 和有效 sha256 字段")
        expect = {x["path"]:x for x in entries}
        require(len(expect)==len(entries), "索引有重复项")
        require(set(expect)=={r["path"] for r in resources}, "资源索引和主题引用不一致")
        for r in resources:
            x = expect.get(r["path"],{})
            require(x.get("id")==r["path"] and r["sha256"]==x.get("sha256") and
                    x.get("size",r["size"])==r["size"], f"索引、大小或 SHA-256 不匹配 {r['path']}")
        if "preview.png" in data:
            inspect_asset("preview.png",read("preview.png"))
        extras = data.keys()-files.keys()
        require(not extras, f"V2 主题包含未引用的文件 {sorted(extras)[:5]}")
    else:
        files["resources.json"]=encode({"resources":resources})
        if (path/"project.json").exists():
            notes.append("目录含应用内部 project.json，本工具读取根部 manifest.json 和 layout.json")
        if preview:
            require(preview.stat().st_size<=16*M,"预览超过 16 MiB")
            files["preview.png"]=preview.read_bytes()
            inspect_asset("preview.png",files["preview.png"])
    require(len({k.casefold() for k in files})==len(files) and len(files)<=1024 and
            sum(map(len,files.values()))<=96*M and len(files["resources.json"])<=4*M,
            "包容量过大或路径仅有大小写差异")
    print(f"{manifest['name']} · {ident} · {len(scene)} 节点 · {len(resources)} 资源 · {len(variants)} 变体")
    for note in dict.fromkeys(notes):
        print("提醒",note)
    return files if data is None else data, scene


def instrument(key, box=None):
    n = copy.deepcopy(CAT["components"][key]["node"])
    if box:
        n["transform"] = dict(zip(("x","y","width","height"),box))
    return n


def element(key, label, box, kind, z, top=False, binding="", **style):
    parts = [dict(type=kind, **style)]
    if binding:
        parts.append({"type":"Binding","source":binding})
    return dict(id=key,label=label,transform=dict(zip(("x","y","width","height"),box)),
                components=parts,topSafety=top,zIndex=z)


def starter(mode):
    if mode=="blank":
        return []
    if mode=="nav":
        return [instrument(k) for k in CAT["official"]]
    def text(key,label,box,fmt,size,source="",accent=False,bold=False):
        return element(key,label,box,"TEXT",16,True,source,format=fmt,fontSize=size,bold=bold,
                       overflow="fit",colorDark="#67DFD0" if accent else "#F3F7FB",
                       colorLight="#126B67" if accent else "#142639")
    bg=element("base","日夜底色",(0,0,1280,480),"BACKGROUND",0,
               colorDark="#080F16",colorLight="#EBF2F6",cornerRadius=0)
    bg["locked"]=True
    digits=text("velocity","数字车速",(18,142,338,154),"%s",146,"vehicle.speed",bold=True)
    unit=text("kmh","车速单位",(100,300,174,31),"km/h",23,accent=True)
    if mode=="basic":
        return [bg,digits,unit,instrument("NAV_TOP_BAR")]
    result=[bg]
    for key,x in (("left",16),("right",912)):
        result.append(element(key+"_card","日夜面板",(x,108,352,356),"BACKGROUND",1,
                              colorDark="#101E29",colorLight="#FAFDFE",cornerRadius=25,
                              borderWidth=1,borderColorDark="#6DCAC6",borderColorLight="#1A817E",borderOpacity=32))
    digits["transform"].update(x=29,y=169,width=233,height=147)
    unit["transform"].update(x=54,y=136,width=182,height=32)
    unit["components"][0].update(format="车速  ·  km/h",fontSize=21)
    result += [digits,unit,instrument("CRUISE",(268,157,84,144)),
               instrument("POWER_RAIL",(40,353,304,60)),
               instrument("NAVIGATION"),instrument("NAV_ODO"),instrument("NAV_RIGHT_WING",(914,110,348,116)),
               instrument("NAV_BAY",(936,230,304,220)),instrument("NAV_TOP_BAR")]
    return result


def new(args):
    p = args.directory
    require(not p.exists(), "请给出尚不存在的工作目录")
    ident = args.id or "custom_" + uuid.uuid4().hex
    require(re.fullmatch(r"[A-Za-z0-9_-]{1,128}",ident) and not ident.startswith("preset_")
            and ident not in RESERVED and args.name.strip(), "请使用有效的独立主题 ID 和名称")
    require(len(args.name.encode("utf-16-le"))<=512 and len(args.author.encode("utf-16-le"))<=512 and
            0<len(args.model.encode("utf-16-le"))<=128, "名称、作者或车型信息无效")
    doc = dict(id=ident,name=args.name,modelId=args.model,width=1280,height=480,schemaVersion=2,
               minRuntime=2,version="1.0.0",author=args.author,requiredSignals=[] if args.base=="blank" else ["vehicle.speed"],variants={})
    p.mkdir(parents=True)
    for key,value in [("manifest",doc),("layout",{"nodes":starter(args.base)}),("resources",{"resources":[]})]:
        (p/(key+".json")).write_bytes(encode(value))
    validate(p, draft=args.base=="blank")


def pack(args):
    require(args.directory.is_dir(),"请指定解包后的主题目录")
    dst = args.output
    require(dst.name.lower().endswith(".wctheme.zip") and not dst.exists(),"输出应是新的 *.wctheme.zip")
    files,_ = validate(args.directory,args.preview,max_wallpaper_fps=getattr(args, "max_wallpaper_fps", None))
    buf = io.BytesIO()
    with zipfile.ZipFile(buf,"w") as arc:
        for k,v in sorted(files.items()):
            arc.writestr(zipfile.ZipInfo(k),v,compress_type=zipfile.ZIP_DEFLATED)
    dst.parent.mkdir(parents=True,exist_ok=True)
    require(buf.tell()<=100*M,"主题压缩包超过 100 MiB")
    with dst.open("xb") as out:
        out.write(buf.getbuffer())
    print(f"已打包 {dst} · {dst.stat().st_size} 字节")


def unpack(args):
    require(args.archive.is_file() and not args.directory.exists(),"需要主题 ZIP 和全新目标目录")
    items=read_zip(args.archive)
    require({"manifest.json","layout.json"} <= items.keys(),"不是根层含清单和布局的主题包")
    require(parse(items["manifest.json"]).get("schemaVersion")==2,"仅支持 V2，请先在应用导出 V2")
    root=args.directory.resolve()
    root.mkdir(parents=True)
    for name,raw in items.items():
        f=root/name
        require(root in f.resolve().parents,"不支持的路径")
        f.parent.mkdir(parents=True,exist_ok=True)
        with f.open("xb") as out:
            out.write(raw)
    print(f"已解包 {len(items)} 项。修改前请检查源包，打包时按引用重建资源索引。")


def create_variant(args):
    """Clone the editable main layout and include its dimensions in the new variant."""
    root = args.directory.resolve()
    require(root.is_dir() and not (root/"project.json").exists(), "请指定新建或解包的工作目录")
    manifest = root/"manifest.json"
    require(not manifest.is_symlink() and manifest.stat().st_size <= safe("manifest.json"), "清单无效")
    # Compare against the unmodified draft, not the in-memory manifest prepared for packing.
    original = manifest.read_bytes()
    data, _ = validate(root, draft=True, overlay={"manifest.json": original})
    doc = parse(original)
    variants = doc.setdefault("variants", {})
    key = f"variants/{args.target}.json"
    require(args.target not in variants and key.casefold() not in {v.casefold() for v in variants.values()},
            f"此变体或路径已存在 {args.target}")
    layout = parse(data["layout.json"])
    layout.update(width=doc["width"], height=doc["height"])
    variants[args.target] = key
    replace_files(root, manifest, original, encode(doc), {key: encode(layout)})
    print(f"已从主布局创建 {key}，后续编辑指定 --variant {args.target}")


def update(args):
    """Validate a candidate layout before replacing the draft. Never edit a ZIP or an internal App project."""
    root = args.directory.resolve()
    require(root.is_dir() and not (root/"project.json").exists(), "请指定新建或解包的工作目录")
    key = "layout.json"
    standalone = not (root/"manifest.json").exists()
    require(not (standalone and args.variant), "独立组件没有车型变体，请在主题中选择变体")
    if args.variant:
        manifest = root/"manifest.json"
        require(not manifest.is_symlink() and manifest.stat().st_size <= safe("manifest.json"), "清单无效")
        key = parse(manifest.read_bytes()).get("variants",{}).get(args.variant)
        require(key and key.startswith("variants/") and key.endswith(".json"), "清单未定义此变体")
    limit = safe(key)
    dest = root/key
    require(root in dest.resolve().parents and not dest.is_symlink() and dest.is_file()
            and dest.stat().st_size <= limit, f"待编辑布局无效 {key}")
    original = dest.read_bytes()
    doc = parse(original)
    assets = {}
    if standalone:
        frame = components.frame(doc)
        if args.command in ("add","insert") and args.parent is None:
            args.parent = doc["nodes"][0]["id"]
    if args.command in ("tree","group","fit","save-component","insert","expand","resize"):
        manifest = root/"manifest.json"
        if standalone:
            info = frame
        else:
            require(not manifest.is_symlink() and manifest.stat().st_size <= safe("manifest.json"),"清单无效")
            info = parse(manifest.read_bytes())
        w,h = (doc["width"],doc["height"]) if args.variant else (info["width"],info["height"])
        nodes = doc["nodes"]
        scene = components.Scene(nodes,w,h)
        if args.command=="tree":
            return components.tree(scene,args.root)
        if args.command=="save-component":
            files,_ = validate(root,draft=True)
            return components.save(scene,args.id,args.output,files,encode)
        if args.command=="insert":
            ids,assets = components.insert(root,nodes,args,parse,safe)
        elif args.command=="group":
            ids = components.combine(scene,nodes,args.id,args.label,args.selection)
        elif args.command=="fit":
            ids = components.fit(scene,args.id)
        else:
            require(args.id in scene.nodes and args.id not in scene.locked,"请选择存在且未锁定的节点")
            if args.command=="resize":
                templates.resize(nodes,args.id,args.width,args.height,args.mode)
                ids = [args.id]
            else:
                model = args.model or args.variant or info.get("modelId")
                ids = templates.expand(nodes,args.id,model if model in DEFAULT_MODELS else None,assets)
    elif args.command == "wallpaper":
        n = next((n for n in doc["nodes"] if n["id"] == args.id), None)
        require(n, f"找不到节点 {args.id}")
        assets = wallpaper.update(studio.drawing(n), args)
        ids = [n["id"]]
    elif args.command == "skin":
        from skin_import import read_skin
        n = next((n for n in doc["nodes"] if n["id"] == args.id), None)
        require(n and studio.drawing(n).get("component")=="CAR", "请指定独立 CAR 节点的 ID")
        d = studio.drawing(n)
        params = d.get("params",{})
        if isinstance(params,str):
            params = parse(params) if params else {}
        require(isinstance(params,dict), "车模参数格式异常")
        next_params, assets = read_skin(args.zip, inspect_asset)
        d["params"] = {k:v for k,v in params.items() if k not in ("source","body","doors","lights","combinations")}
        d["params"].update(next_params)
        ids = [n["id"]]
    else:
        if args.command=="add" and args.key=="SPEED_GROUP":
            info_file = root/"manifest.json"
            if standalone:
                m = frame
            else:
                require(not info_file.is_symlink() and info_file.stat().st_size<=safe("manifest.json"),"清单无效")
                m = parse(info_file.read_bytes()) if not args.variant else doc
            args.canvas = (m["width"],m["height"])
        ids = studio.change(doc, args)
    # Reusing a skin on a second vehicle layout may reference the same bytes.
    for name,raw in list(assets.items()):
        safe(name)
        target = (root/name).resolve()
        require(root in target.parents,"目标素材越界")
        if target.exists():
            require(target.is_file() and target.stat().st_size==len(raw) and target.read_bytes()==raw,
                    f"已有同名不同内容的素材 {name}")
            del assets[name]
    replace_files(root, dest, original, encode(doc), assets)
    details = ", ".join(ids) if len(ids)<=6 else f"{ids[0]} 等 {len(ids)} 个节点，用 tree 查看"
    print(f"已更新 {key} · {details}")


def replace_files(root, dest, original, candidate, assets):
    key = dest.relative_to(root).as_posix()
    validate(root, draft=True, overlay={key:candidate, **assets})
    require(dest.read_bytes() == original, "文件已被其他程序修改，请重新加载")
    staged = dest.with_name("." + uuid.uuid4().hex + ".tmp")
    created = []
    try:
        for name, data in assets.items():
            target = root/name
            require(root in target.resolve().parents, "素材路径越界")
            target.parent.mkdir(parents=True, exist_ok=True)
            with target.open("xb") as f:
                created.append(target)
                f.write(data)
        with staged.open("xb") as f:
            created.append(staged)
            f.write(candidate)
        staged.replace(dest)
    except BaseException:
        for f in reversed(created):
            f.unlink(missing_ok=True)
        raise


def main():
    if hasattr(sys.stdout,"reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    cli=argparse.ArgumentParser(description="五菱仪表 V2 主题制作与静态校验")
    cmds=cli.add_subparsers(dest="command",required=True)
    components.commands(cmds,DEFAULT_MODELS)
    p=cmds.add_parser("new",help="新建可编辑工作目录")
    p.add_argument("directory",type=Path)
    p.add_argument("--name",required=True)
    p.add_argument("--base",choices=("blank","basic","nav","tour"),default="blank",help="默认 blank，从零节点开始")
    p.add_argument("--model",default="MULTI_XG10",help="显示档案，默认 MULTI_XG10，可选 " + "、".join(TARGETS))
    p.add_argument("--author",default="user")
    p.add_argument("--id")
    p=cmds.add_parser("variant",help="从主布局复制一份独立车型变体")
    p.add_argument("directory",type=Path)
    p.add_argument("target",choices=TARGETS)
    p=cmds.add_parser("list",help="查组件、条件和信号，支持中文与编辑器别名")
    p.add_argument("kind",choices=("components","basic","instruments","presets","templates","shapes","motions","colors","categories","signals","numeric","conditions","lamps"))
    p.add_argument("query",nargs="?",default="")
    p.add_argument("--category",choices=studio.CATEGORIES,help="按前缀筛选 signals 或 numeric，查 list categories")
    for name, help_text in (("node","打印节点，预设与分层模板返回节点数组"),("add","在工作目录添加节点"),
                            ("edit","编辑或替换现有节点"),("skin","给独立 CAR 节点导入整套车模 ZIP"),
                            ("wallpaper","设置背景图片、视频、压暗与联动条件")):
        p=cmds.add_parser(name,help=help_text)
        if name!="node":
            p.add_argument("directory", type=Path)
            p.add_argument("--variant", help="目标变体 ID，默认只改主布局")
        if name in ("edit","skin","wallpaper"):
            p.add_argument("id")
            if name=="wallpaper":
                wallpaper.options(p)
                continue
            if name=="skin":
                p.add_argument("zip",type=Path)
                continue
            p.add_argument("--replace",choices=tuple(studio.SINGLE))
        else:
            p.add_argument("key",choices=tuple(studio.PALETTE))
            p.add_argument("--id")
        studio.options(p)
    target = argparse.ArgumentParser(add_help=False)
    target.add_argument("--max-wallpaper-fps", type=int, choices=wallpaper.CHOICES["fps"],
                        help="按目标基座的壁纸帧率上限检查所有布局，超出就停止，不改素材或投屏设置")
    p=cmds.add_parser("check",help="检查 ZIP 或项目目录",parents=[target])
    p.add_argument("path",type=Path)
    p.add_argument("--boxes",action="store_true")
    p.add_argument("--draft",action="store_true",help="允许空白及未完成布局，不表示可应用")
    p=cmds.add_parser("pack",help="收集引用资源并生成 V2 主题包",parents=[target])
    p.add_argument("directory",type=Path)
    p.add_argument("output",type=Path)
    p.add_argument("--preview",type=Path)
    p=cmds.add_parser("unpack",help="取出 V2 主题供修改")
    p.add_argument("archive",type=Path)
    p.add_argument("directory",type=Path)
    args=cli.parse_args()
    if args.command=="new-component":
        components.new(args,encode)
    elif args.command=="list":
        for line in studio.list_items(args.kind,args.query.strip().casefold(),args.category):
            print(line)
    elif args.command=="node":
        from layer_check import check_drawing
        nodes=studio.create(args)
        for node in nodes:
            check_drawing(studio.drawing(node), node["id"], [])
        print(encode(nodes[0] if len(nodes)==1 else nodes).decode("utf-8"),end="")
    elif args.command in ("add","edit","skin","wallpaper","tree","group","fit","save-component","insert","expand","resize"):
        update(args)
    elif args.command=="check":
        _,rows=validate(args.path,draft=args.draft,max_wallpaper_fps=args.max_wallpaper_fps)
        if args.boxes:
            for key,typ,x,y,w,h,visible,top,page,cond in rows:
                print(f"{key}  {typ}  ({x},{y}) {w}×{h}  visible={visible} top={top} page={page} {cond}")
        print("草稿结构检查通过，交付前仍需严格检查" if args.draft else "静态检查通过")
    else:
        {"new":new,"variant":create_variant,"pack":pack,"unpack":unpack}[args.command](args)


if __name__=="__main__":
    try:
        main()
    except StopIteration:
        sys.exit("处理失败 · 节点缺少有效绘制组件")
    except (ValueError,KeyError,TypeError,AttributeError,IndexError,OverflowError,RuntimeError,OSError,zipfile.BadZipFile) as exc:
        sys.exit(f"处理失败 · {exc}")
