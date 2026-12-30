"""Portable component editing. The result is an ordinary V2 subtree, without Studio's private markers."""
from copy import deepcopy
from pathlib import Path
import hashlib

import studio
import templates
from theme_check import require


def frame(doc):
    nodes = doc["nodes"]
    require(isinstance(nodes,list) and nodes and not nodes[0].get("parentId"), "独立组件第一项应为根节点")
    require(len(Scene(nodes).subtree(nodes[0]["id"]))==len(nodes), "独立组件只能含一棵节点树")
    return nodes[0]["transform"]


def new(args,encode):
    require(not args.directory.exists(),"请使用未占用的新组件目录")
    w,h = args.size
    require(0<w<=8192 and 0<h<=8192 and args.name.strip() and len(args.name.encode("utf-16-le"))<=1024,
            "组件需有效名称与 1 至 8192 的宽高")
    root = dict(id="root",label=args.name,locked=False,zIndex=10,components=[dict(type="GROUP")],
                transform=dict(x=0,y=0,width=w,height=h))
    args.directory.mkdir(parents=True)
    with (args.directory/"layout.json").open("xb") as f:
        f.write(encode({"nodes":[root]}))
    print(f"已新建独立组件 {args.name} · 根 ID root · {w}×{h}")


def offset(span, size, anchor):
    # Kotlin divides integers towards zero, including for oversized children.
    return int((span-size)*anchor/2)


class Scene:
    def __init__(self, nodes, width=1280, height=480):
        require(isinstance(nodes,(list,tuple)) and len(nodes)<=1000,"组件树超过 1000 个节点")
        self.nodes = {n["id"]:n for n in nodes}
        require(len(self.nodes)==len(nodes) and "" not in self.nodes, "节点 ID 为空或重复")
        self.boxes = {"":(0,0,width,height)}
        self.lineage = {"":[]}
        self.locked = set()
        for key in self.nodes:
            chain = []
            parent = key
            while parent not in self.boxes:
                require(parent in self.nodes and parent not in chain, "上级缺失或成环")
                chain.append(parent)
                parent = self.nodes[parent].get("parentId","")
            while chain:
                child = chain.pop()
                n = self.nodes[child]
                t = n["transform"]
                x,y,w,h = self.boxes[parent]
                a = t.get("anchor",0)
                self.boxes[child] = (x+t["x"]+offset(w,t["width"],a%3),
                                     y+t["y"]+offset(h,t["height"],a//3),t["width"],t["height"])
                self.lineage[child] = self.lineage[parent]+[parent] if parent else []
                if parent in self.locked or n.get("locked",studio.drawing(n)["type"]=="BACKGROUND"):
                    self.locked.add(child)
                parent = child

    def subtree(self, key):
        require(key in self.nodes,f"找不到节点 {key}")
        return [self.nodes[key]]+[n for k,n in self.nodes.items() if key in self.lineage[k]]

    def bounds(self, keys):
        rects = [self.boxes[k] for k in keys]
        require(rects,"没有可用的子节点")
        x = min(r[0] for r in rects)
        y = min(r[1] for r in rects)
        return (x,y,max(r[0]+r[2] for r in rects)-x,max(r[1]+r[3] for r in rects)-y)


def has_backdrop(nodes, width=1280, height=480):
    scene = Scene(nodes,width,height)
    for key,n in scene.nodes.items():
        d = studio.drawing(n)
        if d["type"] not in ("BACKGROUND","IMAGE") and d.get("component")!="NAV_BACKDROP":
            continue
        x,y,w,h = scene.boxes[key]
        if x<=0 and y<=0 and x+w>=width and y+h>=height and all(
                a.get("visible",True) and studio.drawing(a).get("opacity",100)>0 and
                studio.sub(a,"Visibility").get("condition")!="night"
                for a in (scene.nodes[k] for k in scene.lineage[key]+[key])):
            return True
    return False


def place(node, box, parent_box):
    x,y,w,h = box
    px,py,pw,ph = parent_box
    t = node["transform"]
    a = t.get("anchor",0)
    t.update(x=x-px-offset(pw,w,a%3),y=y-py-offset(ph,h,a//3),width=w,height=h)


def combine(scene, nodes, ident, label, selection):
    keys = set(selection)
    require(keys and keys <= scene.nodes.keys() and ident and ident not in scene.nodes, "选择无效或分组 ID 已存在")
    roots = [k for k in scene.nodes if k in keys and keys.isdisjoint(scene.lineage[k])]
    require(scene.locked.isdisjoint(roots),"请先解除节点或上级的锁定")
    bounds = scene.bounds(k for k in scene.nodes if k in keys or not keys.isdisjoint(scene.lineage[k]))
    x,y,w,h = bounds
    branches = [scene.lineage[k] for k in roots]
    common = []
    for level in zip(*branches):
        if len(set(level)) != 1:
            break
        common.append(level[0])
    parent = common[-1] if common else ""
    root = dict(id=ident,label=label or ident,parentId=parent,locked=False,
                zIndex=min(scene.nodes[k].get("zIndex",10) for k in roots),
                transform={},components=[dict(type="GROUP")])
    place(root,bounds,scene.boxes[parent])
    nodes.append(root)
    # Moving a selection out of different branches must preserve inherited page, opacity and conditions.
    wrappers = {}
    used = set(scene.nodes) | {ident}
    for key in roots:
        pid = ident
        for ancestor in scene.lineage[key][len(common):]:
            a = scene.nodes[ancestor]
            opacity = studio.drawing(a).get("opacity",100)
            vis = studio.sub(a,"Visibility")
            if a.get("visible",True) and opacity==100 and not a.get("topSafety") and not vis:
                continue
            if ancestor not in wrappers:
                uid = ident[:96]+"_branch_"+str(len(wrappers)+1)
                while uid in used:
                    uid += "_"
                wrappers[ancestor] = uid
                used.add(uid)
                parts = [dict(type="GROUP",opacity=opacity)]
                if vis:
                    parts.append(deepcopy(vis))
                nodes.append(dict(id=uid,parentId=pid,label=a.get("label",ancestor),visible=a.get("visible",True),
                                  topSafety=a.get("topSafety",False),zIndex=a.get("zIndex",10),components=parts,
                                  transform=dict(x=0,y=0,width=w,height=h)))
            pid = wrappers[ancestor]
        n = scene.nodes[key]
        n["parentId"] = pid
        place(n,scene.boxes[key],bounds)
    return [ident]


def fit(scene,key):
    group = scene.subtree(key)
    root = group[0]
    require(studio.drawing(root)["type"]=="GROUP" and key not in scene.locked, "请选择未锁定的分组")
    bounds = scene.bounds(n["id"] for n in group[1:])
    place(root,bounds,scene.boxes[root.get("parentId","")])
    for n in group[1:]:
        if n.get("parentId")==key:
            place(n,scene.boxes[n["id"]],bounds)
    return [key]


def references(nodes):
    # Only visit drawable data, never interpret labels and text as file paths.
    def walk(value):
        if isinstance(value,dict):
            for k,v in value.items():
                if k not in {"format","slotName","label","source","condition"}:
                    yield from walk(v)
        elif isinstance(value,list):
            for v in value:
                yield from walk(v)
        elif isinstance(value,str) and value.startswith(("assets/","fonts/","videos/")):
            yield value
    for n in nodes:
        d = studio.drawing(n)
        if isinstance(d.get("params"),str) and d["params"].lstrip().startswith("{"):
            import json
            d["params"] = json.loads(d["params"])
        yield from walk(d)


def save(scene,key,output,files,encode):
    """Write only a selected subtree and its referenced assets to a new directory."""
    nodes = deepcopy(scene.subtree(key))
    root = nodes[0]
    root["parentId"] = ""
    root["transform"].update(x=0,y=0,anchor=0)
    data = {"layout.json":encode({"nodes":nodes})}
    for path in sorted(set(references(nodes))):
        require(path in files,f"未收录引用 {path}")
        data[path]=files[path]
    require(not output.exists(),"请使用未占用的新组件目录")
    output.mkdir(parents=True)
    for path,raw in data.items():
        dest = output/path
        dest.parent.mkdir(parents=True,exist_ok=True)
        with dest.open("xb") as f:
            f.write(raw)
    print(f"已保存组件 {key} · {len(nodes)} 节点 · {len(data)-1} 个素材 · {output}")


def insert(root,nodes,args,parse,safe):
    src = args.source.resolve()
    total = 0
    def read(path):
        nonlocal total
        limit = safe(path)
        p = (src/path).resolve()
        require(src in p.parents and p.is_file() and p.stat().st_size<=limit,f"组件文件无效 {path}")
        total += p.stat().st_size
        require(total<=96*1024*1024,"组件资源总量超限")
        return p.read_bytes()
    part = parse(read("layout.json"))["nodes"]
    require(0<len(part)<=1000 and not part[0].get("parentId"),"需要单根组件目录")
    require(len(part)+len(nodes)<=1000,"插入后总节点数会超过 1000 个")
    require(len(Scene(part).subtree(part[0]["id"]))==len(part),"组件含多个根节点")
    added = templates.remap(part,args.id,nodes)
    assets = {}
    mapping = {}
    for old in sorted(set(references(added))):
        raw = read(old)
        target = (root/old).resolve()
        require(root in target.parents,"目标素材越界")
        name = old
        if target.exists() and (not target.is_file() or target.stat().st_size!=len(raw) or target.read_bytes()!=raw):
            name = old.split("/")[0]+"/component_"+hashlib.sha256(raw).hexdigest()+Path(old).suffix.lower()
            target = (root/name).resolve()
            require(root in target.parents,"目标素材越界")
        mapping[old] = name
        if target.exists():
            require(target.is_file() and target.stat().st_size==len(raw) and target.read_bytes()==raw,f"素材冲突 {name}")
        else:
            assets[name] = raw
    def rewrite(obj):
        if isinstance(obj,dict):
            return {k:v if k in {"format","slotName","label","source","condition"} else rewrite(v) for k,v in obj.items()}
        if isinstance(obj,list):
            return [rewrite(v) for v in obj]
        return mapping.get(obj,obj) if isinstance(obj,str) else obj
    for n in added:
        n["components"] = rewrite(n["components"])
    if args.box and len(added)>1:
        templates.resize(added,args.id,*args.box[2:],mode="free")
    studio.configure(added[0],args)
    nodes.extend(added)
    return [n["id"] for n in added],assets


def commands(cmds,models):
    p=cmds.add_parser("new-component",help="新建独立组件，按局部坐标制作，不要求车速")
    p.add_argument("directory",type=Path)
    p.add_argument("--name",required=True)
    p.add_argument("--size",nargs=2,type=int,metavar=("W","H"),default=(320,160))
    for cmd,help_text in (("expand","原生仪表转可编辑分层"), ("resize","调整分组及子节点大小"),
                          ("group","合成组件，保留位置与继承条件"), ("fit","分组适应内容"),
                          ("save-component","另存选中节点及其素材到新目录"), ("insert","复用已保存组件"),
                          ("tree","查看编辑树、节点 ID、绑定、条件与实际位置")):
        p=cmds.add_parser(cmd,help=help_text)
        p.add_argument("directory",type=Path)
        p.add_argument("--variant")
        if cmd=="tree":
            p.add_argument("--root",help="只列指定子树")
            continue
        if cmd=="insert":
            p.add_argument("source",type=Path)
            p.add_argument("--id",required=True,help="新根节点 ID")
            p.set_defaults(replace=None)
            studio.options(p)
            continue
        p.add_argument("id")
        if cmd=="group":
            p.add_argument("selection",nargs="+")
            p.add_argument("--label")
        if cmd=="save-component":
            p.add_argument("output",type=Path)
        if cmd=="expand":
            p.add_argument("--model",choices=models)
        if cmd=="resize":
            p.add_argument("width",type=int)
            p.add_argument("height",type=int)
            p.add_argument("--mode",choices=("uniform","free","container"),default="uniform")


def tree(scene,key):
    if key:
        require(key in scene.nodes, f"找不到节点 {key}")
    children = {}
    for ident,node in scene.nodes.items():
        children.setdefault(node.get("parentId",""),[]).append(ident)
    stack = [key] if key else list(reversed(children.get("",[])))
    while stack:
        ident = stack.pop()
        stack.extend(reversed(children.get(ident,[])))
        n=scene.nodes[ident]
        d=studio.drawing(n)
        vis=studio.sub(n,"Visibility")
        shape = d.get("effects",{}).get("shape")
        kind = "SHAPE_"+shape.get("kind","RECT") if shape is not None else d.get("component",d["type"])
        info=[kind,d.get("visual"),studio.sub(n,"Binding").get("source"),vis.get("condition")]
        fx=d.get("effects",{})
        for i,state in enumerate(fx.get("states",[])):
            info.append(f"state[{i}]=" + ("&".join(state.get("conditions",[])) or "always"))
        info.extend(m["kind"] for m in fx.get("motions",[]))
        if vis.get("page",-1)>=0:
            info.append(f"page={vis['page']}")
        print("  "*len(scene.lineage[ident])+ident+"  "+n.get("label","")+"  "+
              " ".join(filter(None,info))+"  "+str(scene.boxes[ident]))
