"""Mirror one signed GitHub APK to the public Gitee update repository."""
import errno
import hashlib
import json
import os
import re
import secrets
import socket
import ssl
import sys
import time
from contextlib import contextmanager
from http.client import HTTPException, HTTPSConnection
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

REPO = "cc_ff_ee/wuling_cluster_update"
API = f"/api/v5/repos/{REPO}/releases"
WEB = f"https://gitee.com/{REPO}"
PUBLIC_HEADERS = {"User-Agent": "WulingClusterHub", "Accept-Encoding": "identity"}
API_TIMEOUT = 30
METADATA_WRITE_TIMEOUT = 90
UPLOAD_TIMEOUT = 300
DOWNLOAD_TIMEOUT = 180
BACKOFF = (5, 15, 30)


class NotReady(Exception):
    """A public read may lag behind a completed Gitee write."""


def log(message):
    print(f"[Gitee] {message}", flush=True)


def failure(error):
    # Never print exception messages, request bodies, signed URLs or remote text.
    if isinstance(error, HTTPError):
        hints = {
            400: "请求参数错误", 401: "身份验证失败", 403: "访问被拒绝",
            404: "资源不可见或尚未就绪", 408: "请求超时", 409: "资源冲突",
            413: "请求体过大", 422: "参数校验失败或资源冲突", 429: "请求限流",
        }
        hint = hints.get(error.code, "服务端或网关异常" if 500 <= error.code < 600 else "非预期响应")
        return f"HTTP {error.code} {hint}"
    if isinstance(error, URLError):
        return failure(error.reason) if isinstance(error.reason, Exception) else "URL 请求失败"
    if isinstance(error, socket.gaierror):
        return "DNS 解析失败"
    if isinstance(error, ssl.SSLCertVerificationError):
        return "TLS 证书验证失败"
    if isinstance(error, ssl.SSLError):
        return "TLS 握手或加密传输失败"
    if isinstance(error, TimeoutError):
        return "网络超时"
    if isinstance(error, ConnectionRefusedError):
        return "TCP 连接被拒绝"
    if isinstance(error, ConnectionError):
        return f"连接中断 ({type(error).__name__})"
    if isinstance(error, OSError) and error.errno in (errno.ENETUNREACH, errno.EHOSTUNREACH):
        return "网络或目标主机不可达"
    if isinstance(error, (json.JSONDecodeError, UnicodeDecodeError)):
        return "接口响应不是有效的 JSON"
    if isinstance(error, NotReady):
        return "远端版本、附件或校验值尚未符合预期"
    return type(error).__name__


@contextmanager
def phase(label):
    # Time the actual operation, without a second probe that could use a different route.
    started = time.monotonic()
    log(f"{label} 开始")
    try:
        yield
    except (OSError, HTTPException, ValueError):
        log(f"{label} 未完成，耗时 {time.monotonic() - started:.1f}s")
        raise
    log(f"{label} 完成，耗时 {time.monotonic() - started:.1f}s")


def retry_delay(attempt, error):
    delay = BACKOFF[attempt - 1]
    if isinstance(error, HTTPError) and error.code == 429 and error.headers:
        retry_after = error.headers.get("Retry-After", "")
        if re.fullmatch(r"[0-9]+", retry_after):
            if len(retry_after) > 5 or int(retry_after) > 120:
                sys.exit("Gitee 限流要求等待超过 120s，停止本次同步，稍后可单独重跑 sync-gitee。")
            delay = max(delay, int(retry_after))
    return delay


def stage(label, action, *, confirm=None, wait_for_file=False):
    """Retry one operation. An uncertain write must be reconciled before another POST/PATCH."""
    attempts = 3 if confirm else len(BACKOFF) + 1
    for attempt in range(1, attempts + 1):
        step = f"{label} {attempt}/{attempts}"
        start = time.monotonic()
        log(f"{step} 开始")
        try:
            result = action()
        except (OSError, HTTPException, ValueError, NotReady) as error:
            code = error.code if isinstance(error, HTTPError) else None
            reason = failure(error)
            log(f"{step} 失败 {reason}，耗时 {time.monotonic() - start:.1f}s")
            conflict = confirm is not None and code in (409, 422)
            transient = (code is None or code in (408, 429) or 500 <= code < 600
                         or (wait_for_file and code == 404))
            if not transient and not conflict:
                hint = ""
                if code in (401, 403):
                    hint = ("，请检查 GITEE_TOKEN、仓库发行版权限和访问策略" if confirm else
                            "，本次请求未携带令牌，请检查公开访问权限和下载限制")
                sys.exit(f"Gitee {label}失败 ({reason}){hint}。")
            if attempt == attempts and not confirm:
                break
            delay = retry_delay(attempt, error)
            if confirm:
                # Allow the release/attachment listing to catch up. A failed lookup
                # never counts as evidence that the write needs repeating.
                for pause in (delay, 5):
                    log(f"{label} 结果待确认，{pause}s 后回查")
                    time.sleep(pause)
                    current = stage(f"回查{label}", confirm)
                    if current is not None:
                        log(f"{label} 已生效，跳过重复写入")
                        return current
                if conflict or attempt == attempts:
                    break
            else:
                log(f"{label} {delay}s 后重试")
                time.sleep(delay)
        else:
            log(f"{step} 完成，耗时 {time.monotonic() - start:.1f}s")
            return result
    sys.exit(f"GitHub 正式版已发布。Gitee {label}未完成 ({reason})，可单独重跑 sync-gitee。")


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
        with urlopen(Request(f"https://gitee.com{API}/tags/{tag}", headers=PUBLIC_HEADERS),
                     timeout=API_TIMEOUT) as response:
            with phase("读取版本响应并解析 JSON"):
                result = json.load(response)
            log("未查到该标签" if result is None else "已收到版本数据")
            return result
    except HTTPError as error:
        if error.code != 404:
            raise
        log("匿名查询返回 HTTP 404，未查到该标签或仓库不可见")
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
    client = HTTPSConnection("gitee.com", timeout=API_TIMEOUT)
    try:
        started = time.monotonic()
        with phase(f"连接 Gitee API（DNS、TCP、TLS，超时 {API_TIMEOUT}s）"):
            client.connect()
        timeout = UPLOAD_TIMEOUT if apk is not None else METADATA_WRITE_TIMEOUT
        client.sock.settimeout(timeout)
        content = f"APK {apk.stat().st_size} 字节" if apk is not None else "版本信息"
        with phase(f"发送{content}（超时 {timeout}s）"):
            client.request(method, API + path, data, {"Content-Type": mime, "User-Agent": "WulingClusterHub"})
        if apk is not None:
            elapsed = time.monotonic() - started
            timeout = max(API_TIMEOUT, UPLOAD_TIMEOUT - elapsed)
            client.sock.settimeout(timeout)
        with phase(f"等待 Gitee 返回响应头（超时 {timeout:.1f}s）"):
            response = client.getresponse()
        if response.status not in (200, 201):
            raise HTTPError("https://gitee.com" + API + path, response.status, "Gitee API",
                            getattr(response, "headers", {}), None)
        log(f"写入响应 HTTP {response.status}")
        # Only creation needs a response body. Attachment and PATCH are verified by reads.
        if not path:
            with phase("读取新建版本响应并解析 JSON"):
                return json.load(response)
    finally:
        client.close()


def has_apk(release, apk, url, *, allow_pending=False):
    assets = [a for a in release["assets"] if not a["browser_download_url"].startswith(WEB + "/archive/")]
    if not assets and (release["prerelease"] or allow_pending):
        return False
    if len(assets) != 1 or assets[0]["name"] != apk.name or assets[0]["browser_download_url"] != url:
        sys.exit("Gitee 同名版本的附件不符合要求，保留原发行版。")
    return True


def verify_download(url, size, digest):
    started = time.monotonic()
    with urlopen(Request(url, headers=PUBLIC_HEADERS), timeout=DOWNLOAD_TIMEOUT) as response:
        redirected = getattr(response, "url", url) != url
        log(f"匿名下载收到响应头，重定向={'是' if redirected else '否'}，耗时 {time.monotonic() - started:.1f}s")
        with phase(f"读取匿名下载内容（超时 {DOWNLOAD_TIMEOUT}s）"):
            remote = response.read(size + 1)
    log(f"匿名下载收到 {len(remote)}/{size} 字节")
    if len(remote) != size or hashlib.sha256(remote).hexdigest() != digest:
        if remote[:128].lstrip().startswith(b"<"):
            log("下载返回网页或 XML，请检查匿名下载、登录或访问限制")
        log(("APK 大小不匹配" if len(remote) != size else "APK SHA256 不匹配") + "，保留远端原状")
        raise NotReady()


def sync(tag, apk, digest, summary, body):
    fields = dict(tag_name=tag, name=f"Wuling Cluster {tag}")
    url = f"{WEB}/releases/download/{tag}/{apk.name}"
    release = stage("查询版本", lambda: lookup(tag))
    if release is None:
        draft = dict(fields, body=summary, target_commitish="master", prerelease=True)
        release = stage("创建预发布", lambda: write("POST", "", draft), confirm=lambda: lookup(tag))
    if not release or release["tag_name"] != tag:
        sys.exit("Gitee 返回的版本标签不匹配。")
    path = f"/{int(release['id'])}"

    def refresh():
        current = lookup(tag)
        if not current:
            raise NotReady()
        if current["tag_name"] != tag or current["id"] != release["id"]:
            sys.exit("Gitee 版本标识已变化，停止同步。")
        return current

    def confirm_upload():
        current = refresh()
        return current if has_apk(current, apk, url) else None

    def is_published(current):
        return not current["prerelease"] and current["body"].replace("\r", "").strip() == body

    def confirm_publish():
        current = refresh()
        if not has_apk(current, apk, url, allow_pending=True):
            raise NotReady()
        return current if is_published(current) else None

    def verify_release():
        if confirm_publish() is None:
            raise NotReady()

    if has_apk(release, apk, url):
        log("已有同名 APK，跳过上传")
    else:
        recovered = stage("上传 APK", lambda: write("POST", path + "/attach_files", apk=apk),
                          confirm=confirm_upload)
        if recovered is not None:
            release = recovered

    # Verify the same anonymous link that the head unit will use. Never delete
    # an existing APK, even when a previous run ended mid-upload.
    stage("匿名下载并校验 SHA256", lambda: verify_download(url, apk.stat().st_size, digest),
          wait_for_file=True)
    if not is_published(release):
        final = dict(fields, body=body, prerelease=False)
        stage("发布正式版和更新日志", lambda: write("PATCH", path, final), confirm=confirm_publish)
    stage("复核正式版和附件", verify_release)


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
    log(f"{tag} GitHub 正式 APK 校验通过，{apk.stat().st_size} 字节")
    sync(tag, apk, digest, summary, body)
    log(f"发布与匿名下载校验通过 {WEB}/releases/tag/{tag}")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        # Malformed API responses may place remote strings in exception messages.
        sys.exit(f"Gitee 同步异常终止 ({failure(error)})，请核对上一步的响应格式与配置。")
