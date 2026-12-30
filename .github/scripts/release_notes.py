"""Add a Chinese changelog to the finished release notes, using only read-only GitHub APIs."""
import html
import json
import os
from pathlib import Path
import re
import sys
from urllib.request import Request, urlopen

SECTIONS = ("🚗 车型与固件", "✨ 新增功能", "🧭 导航优化", "🎨 主题优化",
            "⚡ 性能优化", "🐛 问题修复", "🛠️ 开发工具", "其他更新")
VEHICLE, FEATURE, NAV, THEME, PERF, FIX, TOOLS, OTHER = SECTIONS
SCOPES = {"firmware": VEHICLE, "vehicle": VEHICLE, "nav": NAV, "amap": NAV,
          "theme": THEME, "wallpaper": THEME, "skill": TOOLS, "tools": TOOLS}
TOPICS = (
    (VEHICLE, r"车模|车型识别|件号识别|仪表固件|车型适配"),
    (THEME, r"主题|壁纸|状态灯栏|安全顶栏|编辑器"),
    (NAV, r"高德|导航|(?<!定速)(?<!自适应)巡航|红绿灯|车道引导|电子眼"),
    (FEATURE, r"能量流|油耗|续航|胎压|充电|音乐|歌词"),
)
CONVENTIONAL = re.compile(r"^([a-z]+)(?:\(([^)]+)\))?!?[:：]\s*(.+)$", re.I)
REVERT = re.compile(r"(?:This reverts commit\s+|撤回\s*|撤销\s*|回滚\s*)([a-f0-9]{7,40})\b", re.I)
VERSION = re.compile(r"v(\d+)\.(\d+)\.(\d+)")


def get_json(path):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "wuling-release-notes"}
    if os.environ.get("GITHUB_TOKEN"):
        headers["Authorization"] = "Bearer " + os.environ["GITHUB_TOKEN"]
    url = f"{os.environ['GITHUB_API_URL']}/repos/{os.environ['GITHUB_REPOSITORY']}/{path}"
    with urlopen(Request(url, headers=headers), timeout=8) as response:
        return json.load(response)


def version(tag):
    match = VERSION.fullmatch(tag)
    return tuple(map(int, match.groups())) if match else None


def previous_release(tag):
    """Ignore drafts, prereleases, unpublished tags and newer versions on a rerun."""
    current = version(tag)
    if not current:
        return None
    # A reissued old build may have a newer publication date than its successor.
    previous = None
    page = 1
    while True:
        releases = get_json(f"releases?per_page=100&page={page}")
        for item in releases:
            if item["draft"] or item["prerelease"] or not item["published_at"]:
                continue
            candidate = version(item["tag_name"])
            if candidate and candidate < current and (not previous or candidate > previous[0]):
                previous = (candidate, item["tag_name"])
                if candidate == (*current[:2], current[2] - 1):
                    return previous[1]
        if len(releases) < 100:
            return previous[1] if previous else None
        page += 1


def history(base, sha):
    # The checkout is shallow. Use the immutable build SHA, also for manual runs without a tag.
    commits = []
    page = 1
    while True:
        data = get_json(f"compare/{base}...{sha}?per_page=100&page={page}")
        if page == 1 and data["status"] == "identical":
            return []
        if data["status"] != "ahead" or not data["commits"]:
            raise ValueError("No continuous release history")
        if page == 1:
            expected = data["total_commits"]
            base_sha = data["base_commit"]["sha"]
        elif data["base_commit"]["sha"] != base_sha or data["total_commits"] != expected:
            raise ValueError("Comparison changed during pagination")
        commits.extend(data["commits"])
        if len(commits) >= expected:
            break
        page += 1
    ids = {c["sha"] for c in commits}
    if len(ids) != len(commits) or len(ids) != expected or sha not in ids:
        raise ValueError("Incomplete comparison")
    return commits


def visible_commits(commits):
    # Walk backwards so reverting a revert restores the original entry.
    undone = set()
    kept = []
    for commit in reversed(commits):
        if commit["sha"] in undone:
            continue
        message = commit["commit"]["message"].strip()
        if re.match(r"^(?:revert\b|撤回|撤销|回滚)", message, re.I):
            ref = REVERT.search(message)
            if ref:
                matches = [c["sha"] for c in commits if c["sha"].startswith(ref[1].lower())]
                if len(matches) == 1:
                    undone.add(matches[0])
                    if not re.search(r"部分|保留|partial", message, re.I):
                        continue
            # A rollback of an earlier release is itself a change in this release.
            if re.match(r"^revert\((?:ci|docs|test|build|chore)\)", message, re.I):
                continue
        if len(commit["parents"]) < 2 and message:
            kept.append(message)
    return reversed(kept)


def topic(text):
    return next((section for section, pattern in TOPICS if re.search(pattern, text)), None)


def entries(message):
    subject, _, body = message.partition("\n")
    match = CONVENTIONAL.fullmatch(subject)
    if not match:
        yield OTHER, subject
        return
    kind, scope, title = match.groups()
    kind, scope = kind.lower(), (scope or "").lower()
    if kind in {"test", "tests", "ci", "docs", "build", "chore", "style"}:
        return
    if kind == "revert":
        yield OTHER, title
    elif kind == "perf":
        yield PERF, title
    elif kind == "fix":
        yield NAV if SCOPES.get(scope) == NAV else FIX, title
    elif scope in SCOPES:
        yield SCOPES[scope], title
    elif kind == "feat":
        # A broad Hub commit can describe several independent features. Keep complete
        # sentences (including limitations) instead of guessing from individual words.
        parts = []
        for line in re.split(r"[。\n]", body):
            line = line.strip(" \t-*")
            if not line or len(line) > 180 or line.startswith(("同步 SDK", "测试", "验证", "Signed-off-by:", "Co-authored-by:")):
                continue
            section = topic(line)
            if section:
                parts.append((section, line))
        if len({section for section, _ in parts}) > 1:
            yield from parts
        else:
            yield topic(title) or FEATURE, title
    else:
        yield OTHER, subject


def plain(text):
    # Commit text is data, never shell or active Markdown.
    text = " ".join(text.split())
    text = re.sub(r"[\u202a-\u202e\u2066-\u2069]", "", text)
    escaped = re.sub(r"([\\`*_\[\]~|!#])", r"\\\1", html.escape(text, quote=False))
    return escaped.replace("@", "@\u200b")


def changelog(base, sha, commits, repo):
    groups = {name: [] for name in SECTIONS}
    seen = set()
    for message in visible_commits(commits):
        for section, text in entries(message):
            key = re.sub(r"[\s。！!]+", "", text).casefold()
            if key and key not in seen:
                seen.add(key)
                groups[section].append("- " + plain(text))
    lines = ["### 本次更新", ""]
    for section, items in groups.items():
        if items:
            lines.extend([f"#### {section}", "", *items, ""])
    compare = f"[查看 {base} 以来的完整差异]({repo}/compare/{base}...{sha})"
    lines.extend(["<details>", f"<summary>完整提交记录（{len(commits)} 笔）</summary>", ""])
    for c in reversed(commits):
        oid = c["sha"]
        subject = c["commit"]["message"].partition("\n")[0] or "无标题"
        lines.append(f"- [`{oid[:7]}`]({repo}/commit/{oid}) {plain(subject)}")
    lines.extend(["", "</details>", "", compare])
    result = "\n".join(lines)
    # Large histories must not exceed the release body limit or displace the file list.
    if len(result.encode()) > 90000:
        return f"### 本次更新\n\n共 {len(commits)} 笔提交。{compare}"
    return result


def main(path):
    base = previous_release(os.environ["RELEASE_TAG"])
    if not base:
        print("未找到上一正式版，保留原发布说明。")
        return
    sha = os.environ["GITHUB_SHA"]
    commits = history(base, sha)
    if not commits:
        print("没有新增提交，保留原发布说明。")
        return
    repo = f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}"
    summary = changelog(base, sha, commits, repo)
    original = path.read_text(encoding="utf-8")
    heading, separator, rest = original.partition("\n\n")
    if not separator or not rest.strip() or rest.startswith("### 本次更新"):
        raise ValueError("Missing release template")
    # Do not open the original for writing. Even a hard timeout must leave it usable.
    temporary = path.with_suffix(".md.tmp")
    temporary.write_text(f"{heading}\n\n{summary}\n\n{rest}", encoding="utf-8")
    temporary.replace(path)


if __name__ == "__main__":
    try:
        main(Path(sys.argv[1]))
    except (OSError, ValueError, KeyError, TypeError) as error:
        # Avoid printing authentication details or response bodies to the workflow log.
        sys.exit(f"无法生成更新日志 ({type(error).__name__})")
