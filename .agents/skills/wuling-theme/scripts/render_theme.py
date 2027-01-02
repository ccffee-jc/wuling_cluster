#!/usr/bin/env python3
"""可选的离线 Android 渲染测试。仅使用受信任的已编译工程和本地依赖。"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
MODULES = ("core-theme", "cluster-sdk", "core-protocol", "theme-visual-nav-fullbleed")
RESOURCES = ("org/wulingcluster/theme/", "assets/f510s_icons/")
COMPONENTS = RESOURCES[0] + "components/"
LAYOUT_PATH = re.compile(r"(?:catalog|[a-z0-9_-]+/[a-z0-9_-]+|car/[A-Z0-9_-]+/layout)\.json")
ANDROID_ALL = "android-all-instrumented-14-robolectric-10818077-i6.jar"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def location(value, option):
    require(value, f"请指定 {option}")
    return Path(value).expanduser().resolve()


def need_file(path):
    require(path.is_file(), f"找不到文件 {path}")
    return path


def classpath(*parts):
    require(all(os.pathsep not in str(p) for p in parts),
            f"Java 类路径中的目录名不能包含 {os.pathsep!r}")
    return os.pathsep.join(map(str, parts))


def kotlin(args):
    cache = location(args.gradle_user_home, "--gradle-user-home")
    if args.gradle_home:
        lib = location(args.gradle_home, "--gradle-home") / "lib"
    else:
        roots = cache / "wrapper/dists"
        lib = next((f.parent for f in sorted(roots.glob(
            "gradle-8.11.1-*/*/gradle-8.11.1/lib/kotlin-compiler-embeddable-*.jar"))), None)
    require(lib and any(lib.glob("kotlin-compiler-embeddable-*.jar")),
            "找不到 Kotlin 编译器，请用 --gradle-home 指向已解压的 Gradle 8.11.1")
    root = cache / "caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.24"
    stdlib = next(root.glob("*/kotlin-stdlib-1.9.24.jar"), None)
    require(stdlib, f"需要 Gradle 缓存中的 Kotlin 标准库 1.9.24，请检查 --gradle-user-home 或 {root}")
    return lib, stdlib


def extract_resources(apk, root, models):
    """只将 APK 中白名单图片、组件布局和车模配置放入渲染类路径。"""
    seen, layouts, total = set(), set(), 0
    with zipfile.ZipFile(apk) as z:
        for entry in z.infolist():
            name = entry.orig_filename
            layout = name.startswith(COMPONENTS) and name.endswith(".json")
            if entry.is_dir() or not (layout or name.startswith(RESOURCES) and name.endswith(".png")):
                continue
            relative = name[len(COMPONENTS):]
            valid = LAYOUT_PATH.fullmatch(relative) if layout else re.fullmatch(r"(?:[\w-]+/)+[\w-]+\.png", name)
            require(valid
                    and not re.search(r"(?i)/(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:/|\.)", name)
                    and not stat.S_ISLNK(entry.external_attr >> 16)
                    and name.casefold() not in seen, f"APK 中的资源路径异常或重复 {name!r}")
            seen.add(name.casefold())
            total += entry.file_size
            require(entry.file_size <= 16 * 1024**2 and total <= 96 * 1024**2
                    and len(seen) <= 4096, "APK 主题资源超出限制")
            dest = root / name
            require(root in dest.resolve().parents, f"资源路径越界 {name!r}")
            dest.parent.mkdir(parents=True, exist_ok=True)
            with z.open(entry) as src, dest.open("xb") as dst:
                if layout:
                    require(entry.file_size <= 2 * 1024**2, f"APK 内置布局过大 {name!r}")
                    raw = src.read()
                    doc = json.loads(raw.decode("utf-8"))
                    key = "components" if relative == "catalog.json" else "nodes"
                    require(isinstance(doc, dict) and isinstance(doc.get(key), list) and doc[key]
                            and all(isinstance(item, dict) for item in doc[key]), f"APK 内置布局无效 {name!r}")
                    layouts.add(relative)
                    dst.write(raw)
                    continue
                header = src.read(8)
                require(header == b"\x89PNG\r\n\x1a\n", f"APK 图片无效 {name!r}")
                dst.write(header)
                shutil.copyfileobj(src, dst)
    for prefix in RESOURCES:
        require(any(n.startswith(prefix) and n.endswith(".png") for n in seen), f"APK 缺少资源 {prefix}*.png")
    require("catalog.json" in layouts, "缺少分层组件目录，请使用含分层组件的 v1.0.5 或更高版本 Debug 构建")
    index = json.loads((root / COMPONENTS / "catalog.json").read_text(encoding="utf-8"))
    require(index.get("schemaVersion") == 2, "不支持的内置组件目录版本")
    expected = {f"car/{model}/layout.json" for model in models}
    for row in index["components"]:
        for field in ("layout", "compact", "footer"):
            if field == "layout" or field in row:
                path = row.get(field)
                require(isinstance(path, str), f"缺少内置布局路径 {field}")
                expected.add(path)
    require(expected <= layouts, f"APK 缺少内置布局 {sorted(expected - layouts)}")
    print(f"已载入 {len(index['components'])} 个模板，{len(layouts)} 份布局与目录 JSON，"
          f"{len(seen) - len(layouts)} 张 PNG", flush=True)


def work_root(out, custom):
    # Windows 上 Robolectric 原生 ICU 库打开含非 ASCII 字符的临时路径时会失败。
    if custom:
        folder = location(custom, "--temp-root")
        require(folder.is_dir(), f"临时目录不存在 {folder}")
    elif os.name == "nt" and (not str(out).isascii() or len(str(out)) > 125):
        folder = Path(tempfile.gettempdir()).resolve()
    else:
        folder = out
    if os.name == "nt":
        require(str(folder).isascii(), "请用 --temp-root 指定仅含 ASCII 字符的临时目录")
    return folder


def preview_copy(archive, stage):
    """Android media codecs are not present in Robolectric. Use a separate poster-only ZIP."""
    with zipfile.ZipFile(archive) as z:
        if not any(p.startswith("videos/") for p in z.namelist()):
            return archive
    import wctheme
    files = wctheme.read_zip(archive)
    dest = stage / "poster-source"
    for name, raw in files.items():
        if name.startswith("videos/") or name == "resources.json":
            continue
        if name == "layout.json" or name.startswith("variants/"):
            layout = wctheme.parse(raw)
            for n in layout["nodes"]:
                for rule in wctheme.studio.drawing(n).get("wallpaper", {}).get("rules", []):
                    for style in [rule["style"], *rule.get("additionalStyles", [])]:
                        if style.get("kind") == "video":
                            style.update(kind="image", asset=style.pop("poster"))
                            for key in ("fps", "speed", "loop", "startMs", "endMs"):
                                style.pop(key, None)
            raw = wctheme.encode(layout)
        path = dest / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(raw)
    result = stage / "poster-only.wctheme.zip"
    wctheme.pack(argparse.Namespace(directory=dest, output=result, preview=None))
    print("原始 ZIP 已通过静态检查。下方模拟导入和截图使用视频封面副本，不能证明原包能播放。", flush=True)
    return result


def render(args):
    archive = need_file(location(args.archive, "ZIP"))
    out = args.output.expanduser().absolute()
    require(not out.exists() and not out.is_symlink(), f"请使用尚不存在的目录 {out}")
    out = out.resolve()
    import wctheme
    subprocess.run([sys.executable, "-B", "-X", "utf8", str(HERE / "wctheme.py"), "check", str(archive)], check=True)
    android = location(args.android_root, "--android-root")
    apk = need_file(android / "app/build/outputs/apk/debug/app-debug.apk")
    metadata = json.loads(need_file(apk.with_name("output-metadata.json")).read_text(encoding="utf-8"))
    version = next((e.get("versionCode") for e in metadata["elements"] if e["outputFile"] == apk.name), None)
    require(type(version) is int and version > 0, "无法确认 debug APK 的版本号")
    classes = [android / mod / "build/tmp/kotlin-classes/debug" for mod in MODULES]
    for folder in classes:
        require(folder.is_dir() and any(folder.rglob("*.class")), f"缺少 debug 编译结果 {folder}")
    sdk = location(args.sdk, "--sdk")
    android_jar = need_file(sdk / "platforms/android-34/android.jar")
    jdk = args.jdk
    if not jdk and shutil.which("javac"):
        jdk = Path(shutil.which("javac")).resolve().parents[1]
    binary = location(jdk, "--jdk") / "bin"
    java, javac = [need_file(binary / (name + (".exe" if os.name == "nt" else "")))
                   for name in ("java", "javac")]
    lib, stdlib = kotlin(args)
    deps = location(args.deps, "--deps")
    need_file(deps / ANDROID_ALL)
    for jars in (("robolectric-4.12.2", "robolectric-4.13"), ("junit-4.13.2",),
                 ("monitor-1.6.1", "monitor-1.7.1"), ("espresso-idling-resource-3.5.1", "espresso-idling-resource-3.6.1")):
        require(any((deps / "lib" / (jar + ".jar")).is_file() for jar in jars), f"缺少依赖 {' 或 '.join(jars)}")

    kotlin_cp = classpath(stdlib, *classes, android_jar)
    tmp_root = work_root(out, args.temp_root)
    out.mkdir(parents=True)
    try:
        with tempfile.TemporaryDirectory(prefix=".render-", dir=tmp_root) as tmp:
            stage = Path(tmp).resolve()
            res, compiled, shots = stage / "res", stage / "classes", stage / "shots"
            compiled.mkdir()
            shots.mkdir()
            preview_archive = preview_copy(archive, stage)
            posters = preview_archive != archive
            extract_resources(apk, res, wctheme.DEFAULT_MODELS)
            runtime_cp = classpath(compiled, deps / "lib/*", res, stdlib, *classes, android_jar)
            jvm = [java, f"-Djava.io.tmpdir={stage}", "-Dfile.encoding=UTF-8",
                   "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
            subprocess.run([*jvm, "-cp", classpath(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-language-version", "1.9",
                            f"-Xfriend-paths={classes[0]}", "-cp", kotlin_cp, "-d", compiled,
                            HERE / "render/Verify.kt"], cwd=stage, check=True)
            subprocess.run([javac, f"-J-Djava.io.tmpdir={stage}", "-proc:none", "-encoding", "UTF-8",
                            "-d", compiled, "-cp", runtime_cp, HERE / "render/ImportSmoke.java"],
                           cwd=stage, check=True)
            subprocess.run([*jvm, f"-DthemeZip={preview_archive}", f"-Dshots={shots}", f"-Dapk={apk}",
                            f"-DperformanceSamples={str(args.performance_samples).lower()}",
                            f"-DappVersionCode={version}", f"-DdefaultModels={','.join(wctheme.DEFAULT_MODELS)}",
                            f"-Dicons={res / 'assets/f510s_icons'}", "-Drobolectric.offline=true",
                            f"-Drobolectric.dependency.dir={deps}", "-Xmx1536m", "-cp", runtime_cp,
                            "org.junit.runner.JUnitCore", "local.ImportSmoke"], cwd=stage, check=True)
            roundtrip = need_file(shots / "roundtrip.wctheme.zip")
            with zipfile.ZipFile(roundtrip) as archive_out:
                declared = json.loads(archive_out.read("manifest.json")).get("supportedModels")
            models = [m for m in (declared or wctheme.DEFAULT_MODELS)
                      if m in wctheme.TARGETS and m != "MULTI_XG10"]
            require(models, "主题没有可预览的车型")
            if posters:
                roundtrip.rename(shots / "poster-only-roundtrip.wctheme.zip")
            frames = list(shots.glob("*.png"))
            scenes = ("day night adas acc120 alert ev idle door reverse charging tires navigation cruise "
                      "cruise-day camera violation interval expired no-media invalid "
                      "fault faults reminder new-alert paused gold regen cruise-lanes "
                      "lyrics-first lyrics-last lyrics-single lyrics-empty").split()
            scenes.extend(f"target-{n}" for n in range(1, 8))
            import theme_check
            scenes.extend(f"p{n}" for n in theme_check.CAT["pages"])
            if args.performance_samples:
                scenes.extend(["fps60", "fps15"])
            expected = [f"{model}-{scene}.png" for model in models for scene in scenes]
            if "EQ100" in models:
                expected.extend(["EQ100-ambient.png", "EQ100-tail.png"])
            missing = [name for name in expected if not (shots / name).is_file()]
            require(not missing, f"车型截图缺失 {missing}")
            for item in shots.iterdir():
                shutil.move(str(item), str(out / item.name))
    except BaseException:
        if out.is_dir() and not any(out.iterdir()):
            out.rmdir()
        raise
    summary = "封面副本，未测试视频解码" if posters else "重新导出的主题包"
    print(f"渲染通过 · {len(frames)} 张截图及{summary} · {out}")
    if args.performance_samples:
        print("fps60、fps15 使用模拟数据，仅验证布局，未测量投屏帧率。")


def main():
    env = os.environ
    parser = argparse.ArgumentParser(description="使用本地 Android debug 工程和 Robolectric 离线导入、导出并渲染 V2 主题")
    parser.add_argument("archive", type=Path, help="*.wctheme.zip")
    parser.add_argument("output", type=Path, help="全新的截图输出目录")
    parser.add_argument("--android-root", default=env.get("WULING_ANDROID_ROOT"),
                        help="含 app、core-theme 等模块的目录，默认 WULING_ANDROID_ROOT")
    parser.add_argument("--deps", default=env.get("WULING_RENDER_DEPS"),
                        help="含 lib/ 和 Android 14 instrumented JAR 的目录，默认 WULING_RENDER_DEPS")
    parser.add_argument("--jdk", default=env.get("JAVA_HOME"), help="JDK 目录，默认 JAVA_HOME 或 PATH 中的 javac")
    parser.add_argument("--sdk", default=env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT"),
                        help="Android SDK 目录，默认 ANDROID_HOME 或 ANDROID_SDK_ROOT")
    parser.add_argument("--gradle-user-home", default=env.get("GRADLE_USER_HOME") or Path.home() / ".gradle",
                        help="Gradle 缓存根目录，默认 GRADLE_USER_HOME 或 ~/.gradle")
    parser.add_argument("--gradle-home", default=env.get("GRADLE_HOME"),
                        help="Gradle 8.11.1 安装目录，默认 GRADLE_HOME 或 wrapper 缓存")
    parser.add_argument("--temp-root", type=Path, help="已有的临时目录，Windows 上请使用简短的 ASCII 路径")
    parser.add_argument("--performance-samples", action="store_true",
                        help="每车型另存 fps60、fps15 两张模拟性能数据截图，仅验证布局")
    render(parser.parse_args())


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        if not stream.isatty():
            stream.reconfigure(encoding="utf-8")
    try:
        main()
    except subprocess.CalledProcessError as exc:
        sys.exit(f"验证失败 · {Path(exc.cmd[0]).name} 退出码 {exc.returncode}，详见上方输出")
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as exc:
        sys.exit(f"验证失败 · {exc}")
