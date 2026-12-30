"""Mirror one signed GitHub APK to the public Gitee update repository."""
import hashlib
import json
import os
import re
import secrets
import sys
import time
from http.client import HTTPException, HTTPSConnection
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

REPO = "cc_ff_ee/wuling_cluster_update"
API = f"/api/v5/repos/{REPO}/releases"
WEB = f"https://gitee.com/{REPO}"
PUBLIC_HEADERS = {"User-Agent": "WulingClusterHub", "Accept-Encoding": "identity"}


def changelog(notes):
    # Keep the app-facing summary. Never copy file lists, installation instructions
    # or the detailed commit history from the GitHub release template.
    _, _, text = notes.replace("\r", "").partition("### 本次更新\n")
    text = text.split("<details>")[0].split("### 附件说明")[0].strip()
    if not text:
        text = "五菱仪表基座正式版更新。"
    if len(text) > 3800:
        text = text[:3800].rsplit("\n", 1)[0] + "\n\n更多内容请查看 GitHub 发行说明。"
    return "### 本次更新\n\n" + text


def lookup(tag):
    # A missing tag can return either 200 with JSON null or 404.
    try:
        with urlopen(Request(f"https://gitee.com{API}/tags/{tag}", headers=PUBLIC_HEADERS), timeout=15) as response:
            return json.load(response)
    except HTTPError as error:
        if error.code != 404:
            raise
        return None


def write(method, path, fields=None, apk=None):
    # The token is sent only in the request body to this host. Never follow
    # redirects, log response bodies, or pass credentials to the public CDN.
    token = os.environ["GITEE_TOKEN"]
    if apk is None:
        mime = "application/json"
        data = json.dumps(dict(fields, access_token=token), ensure_ascii=False).encode()
    else:
        boundary = secrets.token_hex(24)
        mime = f"multipart/form-data; boundary={boundary}"
        header = (f'--{boundary}\r\nContent-Disposition: form-data; name="access_token"\r\n\r\n'
                  f'{token}\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; '
                  f'filename="{apk.name}"\r\nContent-Type: application/vnd.android.package-archive\r\n\r\n')
        data = header.encode() + apk.read_bytes() + f"\r\n--{boundary}--\r\n".encode()
    client = HTTPSConnection("gitee.com", timeout=90)
    try:
        client.request(method, API + path, data, {"Content-Type": mime, "User-Agent": "WulingClusterHub"})
        response = client.getresponse()
        if response.status in (401, 403):
            sys.exit(f"Gitee 写入被拒绝 (HTTP {response.status})，请检查 GITEE_TOKEN 及仓库发行版权限。")
        if response.status not in (200, 201):
            raise HTTPError("https://gitee.com" + API + path, response.status, "Gitee API", {}, None)
        return json.load(response)
    finally:
        client.close()


def sync(tag, apk, digest, summary, body):
    fields = dict(tag_name=tag, name=f"Wuling Cluster {tag}")
    release = lookup(tag)
    if release is None:
        release = write("POST", "", dict(fields, body=summary, target_commitish="master", prerelease=True))
    if release["tag_name"] != tag:
        sys.exit("Gitee 返回的版本标签不匹配。")
    path = f"/{int(release['id'])}"
    url = f"{WEB}/releases/download/{tag}/{apk.name}"
    assets = [a for a in release["assets"] if not a["browser_download_url"].startswith(WEB + "/archive/")]
    if not assets and release["prerelease"]:
        write("POST", path + "/attach_files", apk=apk)
    elif len(assets) != 1 or assets[0]["name"] != apk.name or assets[0]["browser_download_url"] != url:
        sys.exit("Gitee 同名版本的附件不符合要求，保留原发行版。")

    # Verify the same anonymous link that the head unit will use. Never delete
    # an existing APK, even when a previous run ended mid-upload.
    with urlopen(Request(url, headers=PUBLIC_HEADERS), timeout=60) as response:
        remote = response.read(apk.stat().st_size + 1)
    if hashlib.sha256(remote).hexdigest() != digest:
        print("Gitee 匿名下载的 APK 校验失败，未转为正式版。")
        raise OSError("Gitee APK checksum mismatch")
    if release["prerelease"] or release["body"].replace("\r", "").strip() != body:
        write("PATCH", path, dict(fields, body=body, prerelease=False))
    published = lookup(tag)
    if (not published or published["prerelease"] or published["tag_name"] != tag
            or published["body"].replace("\r", "").strip() != body
            or not any(a["name"] == apk.name and a["browser_download_url"] == url
                       for a in published["assets"])):
        raise OSError("Gitee release not visible yet")


def main():
    if not os.environ.get("GITEE_TOKEN"):
        sys.exit("未配置 GITEE_TOKEN，GitHub 正式版已发布，可稍后单独重跑 sync-gitee。")
    root = Path(os.environ["RUNNER_TEMP"])
    tag = os.environ["RELEASE_TAG"]
    code = int(os.environ["VERSION_CODE"])
    release = json.loads((root / "github-release.json").read_text(encoding="utf-8"))
    stable = re.fullmatch(r"v(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)", tag)
    if (not stable or release["tagName"] != tag or release["isDraft"] or release["isPrerelease"]
            or not 0 < code <= 2_100_000_000
            or code != int(stable[1]) * 10000 + int(stable[2]) * 100 + int(stable[3])):
        sys.exit("仅支持同步已正式发布的同名版本。")
    apk = root / f"WulingClusterHub-{tag}.apk"
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    if digest != os.environ["APK_SHA256"]:
        sys.exit("GitHub 下载的 APK 与构建时的签名 APK 校验值不同，停止同步。")
    summary = changelog(release["body"])
    body = f"{summary}\n\nversionCode: {code}\nsize: {apk.stat().st_size}\nSHA256: {digest}"
    # Retry the tag lookup, not a blind POST, after ambiguous network failures.
    for delay in (0, 5, 15):
        time.sleep(delay)
        try:
            sync(tag, apk, digest, summary, body)
            print(f"Gitee 发布与匿名下载校验通过：{WEB}/releases/tag/{tag}")
            return
        except HTTPError as error:
            print(f"Gitee HTTP {error.code}")
        except (OSError, HTTPException, ValueError) as error:
            print(f"Gitee 网络或文件校验失败 ({type(error).__name__})")
    sys.exit("GitHub 正式版已发布。Gitee 同步失败，请单独重跑 sync-gitee。")


if __name__ == "__main__":
    main()
