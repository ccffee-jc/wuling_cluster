"""Export or verify the editor's registry using compiled Debug classes. No device or signing key needed."""
import argparse
import copy
import sys
import json
import os
from pathlib import Path
import subprocess
import tempfile

sys.dont_write_bytecode = True
SKILL = Path(__file__).resolve().parents[1]
MAIN = r"""
import java.util.*;
import org.wulingcluster.theme.*;
import org.wulingcluster.protocol.*;
import org.wulingcluster.sdk.*;
import org.json.*;
class ExportThemeCatalog {
    public static void main(String[] args) {
        var s = Signals.INSTANCE;
        var target = TargetRegistry.INSTANCE;
        var ids = new LinkedHashMap<String, String>();
        var signals = new LinkedHashMap<String, String>();
        var entries = new JSONArray();
        s.getNames().forEach((key,label) -> {
            var id = s.wire(key);
            if (!key.equals(s.legacy(id)) || signals.put(id, label) != null)
                throw new IllegalStateException("Ambiguous binding " + key);
            ids.put(key, id);
            entries.put(new JSONObject().put("id",id).put("legacy",key).put("title",label));
        });
        var numbers = s.getNumeric().stream().map(s::wire).toList();
        if (numbers.size()!=new HashSet<>(numbers).size() || !signals.keySet().containsAll(numbers))
            throw new IllegalStateException("Invalid numeric bindings");
        var labels = new LinkedHashMap<>(s.getConditions());
        var lamps = target.lampLabels();
        var allLamps = new LinkedHashMap<>(lamps);
        allLamps.put("hv", ClusterLampLabels.INSTANCE.getNames().get("hv"));
        allLamps.forEach((key,label) -> {
            if (!numbers.contains("lamp."+key)) throw new IllegalArgumentException(key);
            labels.put("on:"+key, "亮 · "+label);
            labels.put("off:"+key, "灭 · "+label);
        });
        var patterns = new ArrayList<String>();
        s.getComparisons().keySet().forEach(k -> patterns.add(k+":<wire>:<number>"));
        s.getPresence().keySet().forEach(k -> patterns.add(k+":<wire>"));
        var widgets = new JSONObject();
        for (var item : ClusterComponent.values()) {
            var node = SceneFormat.INSTANCE.encode(item.create(item.name().toLowerCase(Locale.ROOT),1280,480));
            widgets.put(item.name(), new JSONObject().put("label",item.getLabel()).put("group",item.getGroup().name())
                .put("groupLabel",item.getGroup().getLabel()).put("node",node));
        }
        var pages = target.pages(target.getEntries().get(0));
        var catalog = new JSONObject().put("signals",signals).put("legacyToWire",ids)
            .put("numeric",numbers).put("lamps",lamps).put("components",widgets)
            .put("pages",pages).put("conditions",new JSONArray(labels.keySet()))
            .put("conditionLabels",labels).put("conditionPatterns",patterns);
        var shapes = new JSONObject();
        var roles = new JSONObject();
        for (var role : TemplateColor.values()) {
            roles.put(role.getKey(), new JSONObject().put("colorDark",role.getDark()).put("colorLight",role.getLight()));
        }
        var basic = new JSONObject();
        org.wulingcluster.hub.ui.StudioStateKt.getTypeLabels().forEach((type,label)->{
            var widget=org.wulingcluster.hub.ui.StudioStateKt.component(type,1280,480);
            var node=SceneFormat.INSTANCE.encode(widget).put("id",type.name().toLowerCase(Locale.ROOT));
            basic.put(type.name(),new JSONObject().put("label",label).put("groupLabel","基础").put("node",node));
        });
        org.wulingcluster.hub.ui.ShapeInspectorKt.getShapeChoices().forEach((id,label)->{
            var widget=org.wulingcluster.hub.ui.ShapeInspectorKt.createShape(id,1280,480);
            var key=id.replace('.','_');
            var node=SceneFormat.INSTANCE.encode(widget).put("id",key);
            shapes.put(key.toUpperCase(Locale.ROOT),new JSONObject().put("label",label).put("groupLabel","图形").put("node",node));
        });
        catalog.put("shapes",shapes).put("colorRoles",roles).put("motions",new JSONArray(
            Arrays.stream(EffectKind.values()).map(Enum::name).toList()));
        var docs = new JSONObject().put("signals",entries).put("numeric",numbers)
            .put("lamps",lamps).put("pages",pages).put("instrumentConditions",InstrumentSignals.INSTANCE.getConditions())
            .put("conditions",labels).put("conditionPatterns",patterns);
        System.out.print(new JSONObject().put("catalog",catalog).put("docs",docs).put("basic",basic)
            .put("wallpaperFps",WallpaperStyle.Companion.getFPS_OPTIONS()));
    }
}
"""

def export(root):
    classes = [root / m / "build/tmp/kotlin-classes/debug" for m in ("cluster-sdk","core-protocol","core-theme","app")]
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home()/".gradle")) / "caches/modules-2/files-2.1"
    for folder in classes:
        if not folder.is_dir():
            raise SystemExit(f"请先编译 :app:assembleDebug 和 :core-theme:testDebugUnitTest，缺少 {folder}")
    for coord in ("org.jetbrains.kotlin/kotlin-stdlib/1.9.24", "org.json/json/20231013"):
        where = cache / coord
        jar = next(where.glob(f"*/{where.parent.name}-{where.name}.jar"), None)
        if jar is None:
            raise SystemExit(f"请先在项目运行 Gradle 单元测试，缺少 {coord}")
        classes.append(jar)
    with tempfile.TemporaryDirectory() as tmp:
        java = Path(tmp)/"ExportThemeCatalog.java"
        java.write_text(MAIN,encoding="utf-8")
        raw = subprocess.check_output(["java","-Dfile.encoding=UTF-8","-Dstdout.encoding=UTF-8",
                                       "--class-path",os.pathsep.join(map(str,classes)),str(java)])
    return json.loads(raw.decode("utf-8"))

def check_layout_schema(path, catalog, fps):
    """Cross-check hand-maintained options before writing generated data."""
    from wallpaper import CHOICES
    if not path.is_file():
        raise SystemExit(f"缺少 V2 布局规范 {path}")
    defs = json.loads(path.read_bytes()).get("$defs", {})
    expected = {
        ("drawing", "component"): list(catalog["components"]),
        ("motion", "kind"): catalog["motions"],
        ("shape", "kind"): [name.removeprefix("SHAPE_") for name in catalog["shapes"]],
        ("wallpaperStyle", "fps"): fps,
        ("wallpaperStyle", "rotation"): list(CHOICES["rotation"]),
        ("wallpaperStyle", "speed"): list(CHOICES["speed"]),
    }
    errors = []
    if fps != list(CHOICES["fps"]):
        errors.append(f"wallpaper.py 帧率 {CHOICES['fps']}，App 为 {fps}")
    for (section, field), values in expected.items():
        enum = defs.get(section, {}).get("properties", {}).get(field, {}).get("enum")
        if not isinstance(enum, list) or sorted(enum) != sorted(values):
            errors.append(f"{path.name} {section}.{field} 为 {enum}，预期 {values}")
    if errors:
        raise SystemExit("请先同步以下选项，再校验或生成目录\n" + "\n".join(errors))


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--android-root",type=Path,default=SKILL.parents[2]/"headunit_adapter/android")
    cli.add_argument("--check",action="store_true",help="只对比，不修改文件")
    args = cli.parse_args()
    root = args.android_root.resolve()
    output = export(root)
    catalog = output["catalog"]
    check_layout_schema(root.parent/"docs/theme-v2/layout.schema.json", catalog, output["wallpaperFps"])
    catalog["canvas"] = [1280,480]
    catalog["official"] = ["NAV_BACKDROP","NAV_LEFT_WING","NAVIGATION","NAV_RIGHT_WING","NAV_BAY","NAV_ODO","NAV_TOP_BAR"]
    if not set(catalog["official"]) <= set(catalog["components"]):
        raise SystemExit("官方导航组件已变化，请复核默认位置")
    studio_path = SKILL/"references/studio.json"
    studio = json.loads(studio_path.read_text(encoding="utf-8"))
    studio["basic"] = output["basic"]
    # A state image is a normal editor image with an initially hidden fallback.
    image = copy.deepcopy(studio["basic"]["IMAGE"])
    image["label"] = image["node"]["label"] = "多状态图片"
    image["node"]["id"] = "state_image"
    image["node"]["components"][0]["effects"] = {"hideDefault": True}
    studio["states"] = {"STATE_IMAGE":image}
    studio["aliases"]["STATE_IMAGE"] = "状态图 条件图片"
    import templates
    changes = templates.sync(root, check=args.check)
    bad = [str(path) for path in changes] if args.check else []
    for path, obj in ((SKILL/"references/catalog.json",catalog), (studio_path,studio),
                      (root.parent/"docs/theme-v2/signals.json",output["docs"])):
        if args.check:
            if not path.is_file():
                bad.append(f"缺少 {path}")
                continue
            old = json.loads(path.read_text(encoding="utf-8"))
            mismatches = [k for k in sorted(set(old)|set(obj)) if old.get(k)!=obj.get(k)]
            if mismatches:
                bad.append(f"{path}: {', '.join(mismatches)}")
        else:
            if not path.is_file() or json.loads(path.read_bytes()) != obj:
                path.write_bytes((json.dumps(obj,indent=2,sort_keys=True,ensure_ascii=False)+"\n").encode("utf-8"))
    if bad:
        raise SystemExit("字典与编译产物不一致\n"+"\n".join(bad))
    print("  ".join(f"{k}={len(catalog[k])}" for k in ("signals","numeric","conditions","lamps","components","conditionPatterns","shapes","motions","colorRoles")))
    menus = [studio["basic"],studio["presets"],studio["states"],catalog["components"],catalog["shapes"],templates.palette()]
    if len(set().union(*menus)) != sum(map(len, menus)):
        raise SystemExit("组件 ID 重复")
    print(f"templates={len(menus[-1])}  entries={sum(map(len, menus))}")
    print("wallpaperFps=" + ",".join(map(str, output["wallpaperFps"])))
if __name__ == "__main__":
    main()
