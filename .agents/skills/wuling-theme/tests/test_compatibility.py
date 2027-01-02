"""Exercise real V2 packing and strict ZIP checks with standard-library fixtures."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import wctheme as theme


def label(source="", condition="", **style):
    node = theme.element("label", "提示", (480, 180, 250, 50), "TEXT", 10, binding=source, **style)
    if condition:
        node["components"].append(dict(type="Visibility", condition=condition))
    return node


def background(fps, carousel=False):
    first = {"kind": "solid", "fps": fps}
    rule = {"whenKey": "default", "style": first}
    if carousel:
        rule.update(style={"kind": "solid"}, additionalStyles=[first])
    return theme.element("wall", "壁纸", (0, 0, 1280, 480), "BACKGROUND", 0, wallpaper={"rules": [rule]})


class CompatibilityTest(unittest.TestCase):
    def setUp(self):
        output = redirect_stdout(io.StringIO())
        output.__enter__()
        self.addCleanup(output.__exit__, None, None, None)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / "variants").mkdir()

    def check_floor(self, runtime, code, *nodes, variant=None, **fields):
        manifest = dict(id="fixture", name="测试", schemaVersion=2, minRuntime=2, width=1280, height=480)
        manifest.update(fields)
        main = theme.starter("basic")
        if variant:
            manifest["variants"] = {"F510S": "variants/F510S.json"}
            layout = dict(width=1280, height=480, nodes=main + [variant])
            (self.root / "variants/F510S.json").write_bytes(theme.encode(layout))
        original = theme.encode(manifest)
        (self.root / "manifest.json").write_bytes(original)
        (self.root / "layout.json").write_bytes(theme.encode({"nodes": main + list(nodes)}))
        archive = self.root / "test.wctheme.zip"
        archive.unlink(missing_ok=True)
        theme.pack(SimpleNamespace(directory=self.root, output=archive, preview=None))
        self.assertEqual((self.root / "manifest.json").read_bytes(), original)
        files, _ = theme.validate(archive)
        packed = theme.parse(files["manifest.json"])
        self.assertEqual((packed["minRuntime"], packed["minAppVersionCode"], packed["minAppVersionName"]),
                         (runtime, code, f"1.0.{code - 10000}"))
        return files

    def test_native_components_and_hidden_variant(self):
        self.check_floor(5, 10005, theme.instrument("ENERGY_FLOW"))
        nav = theme.instrument("NAV_MAP")
        self.check_floor(5, 10005, nav)
        nav["visible"] = False
        self.check_floor(5, 10005, variant=nav)
        self.check_floor(5, 10006, nav, minAppVersionCode=10006)

    def test_map_parameters(self):
        nav = theme.instrument("NAV_MAP")
        for value in ("params.safeTopY=0", "params.edgeFade=false"):
            theme.studio.set_field(nav, value)
        self.check_floor(5, 10005, nav)
        drawing = nav["components"][0]
        drawing["params"] = '{"safeTopY":2147483647,"edgeFade":true}'
        self.check_floor(5, 10005, nav)
        for field, values in (("safeTopY", [-1, 2**31, 1.5, True, "104"]), ("edgeFade", [1, "false"])):
            for value in values:
                with self.subTest(field=field, value=value), self.assertRaisesRegex(ValueError, field):
                    drawing["params"] = {field: value}
                    self.check_floor(5, 10005, nav)

    def test_navigation_sources(self):
        for key in ("nav.curSegNum", "nav.mapSpeed", "nav.nextSegRemainTime", "nav.roadSpeedRaw", "nav.routeAllTime"):
            with self.subTest(key=key):
                self.check_floor(2, 10005, label(key))
                self.check_floor(2, 10005, requiredSignals=[key])
        self.check_floor(2, 10005, label(condition="has:nav.mapSpeed"))
        self.check_floor(2, 10005, variant=label(condition="ge:nav.curSegNum:2"))
        self.check_floor(4, 10005, label(effects={"states": [{"conditions": ["missing:nav.roadSpeedRaw"]}]}))
        self.check_floor(4, 10005, label(effects={"motions": [{"kind": "OPACITY", "source": "nav.routeAllTime"}]}))

    def test_wallpaper_and_carousel(self):
        self.check_floor(3, 10002, background(30))
        self.check_floor(3, 10005, background(45))
        self.check_floor(3, 10005, variant=background(60, carousel=True))
        with self.assertRaisesRegex(ValueError, r"F510S / wall.default\[2\].fps"):
            theme.validate(self.root, max_wallpaper_fps=30)
        with self.assertRaisesRegex(ValueError, "fps"):
            self.check_floor(3, 10005, background(50))

    def test_existing_requirements(self):
        self.check_floor(2, 10002, label("nav.routeRemainTime"))
        self.check_floor(4, 10004, label("vehicle.energy_flow_code"))
        self.check_floor(4, 10004, label(condition="state:flow_engine_off"))
        self.check_floor(4, 10004, modelId="EQ100")
        self.check_floor(5, 10004, label("media.lyric_current", overflow="ellipsis"))
        self.check_floor(5, 10004, requiredSignals=["media.lyric_next_2"])
        self.check_floor(5, 10005, label("media.lyric_prev_4"), variant=background(45))

    def test_underdeclared_archive_is_rejected(self):
        for runtime, node in ((5, theme.instrument("NAV_MAP")), (2, label("nav.mapSpeed")), (3, background(60))):
            files = self.check_floor(runtime, 10005, node)
            manifest = theme.parse(files["manifest.json"])
            manifest.update(minAppVersionCode=10004, minAppVersionName="1.0.4")
            files["manifest.json"] = theme.encode(manifest)
            archive = self.root / "invalid.wctheme.zip"
            with zipfile.ZipFile(archive, "w") as output:
                for key, value in files.items():
                    output.writestr(key, value)
            with self.assertRaisesRegex(ValueError, "10005"):
                theme.validate(archive)


if __name__ == "__main__":
    unittest.main()
