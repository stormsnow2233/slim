# -*- coding: utf-8 -*-
"""
拾卷 (Shijuan) 全自动发版脚本
==================================
功能清单：
1. 自动从 app/build.gradle.kts 提取当前的 versionName 与 versionCode；
2. 校验 build 产物与 output-metadata.json，防止旧包混淆；
3. 复制并重命名为 Shijuan-v{versionName}.apk，计算文件体积与 SHA-256 校验和；
4. 自动在 slim 仓库执行 git add / commit / tag / push；
5. 免明文密码：通过 Windows 凭据管理器 (CredReadW) 自动提取 GitHub 访问令牌；
6. 自动调用 GitHub REST API 创建 Release 并上传 APK 资产（支持本地 50001 代理与直连自动切换）；
7. 自动同步更新 shijuanweb 官网 index.html 中的版本号、大小、文件名，并推送至 GitHub Pages。

用法：
    python publish.py               # 交互式或读取当前版本自动发版
    python publish.py --build       # 自动先执行 ./gradlew.bat assembleRelease 编译打包
"""

import sys
import os
import re
import json
import shutil
import hashlib
import ctypes
import subprocess
import urllib.request
import urllib.error
import urllib.parse

# 项目路径配置
PROJECT_DIR = os.path.dirname(os.path.abspath(__file__))
GRADLE_KTS = os.path.join(PROJECT_DIR, "app", "build.gradle.kts")
RELEASE_OUTPUT_DIR = os.path.join(PROJECT_DIR, "app", "build", "outputs", "apk", "release")
SRC_APK = os.path.join(RELEASE_OUTPUT_DIR, "app-release.apk")
METADATA_JSON = os.path.join(RELEASE_OUTPUT_DIR, "output-metadata.json")
WEB_DIR = r"c:\Users\Administrator\Desktop\shijuanweb"
REPO = "stormsnow2233/slim"
PROXY_URL = "http://127.0.0.1:50001"


# --- 1. 跨平台读取 GitHub Token（Windows 凭据管理器 / Linux ~/.git-credentials / GITHUB_TOKEN） ---
def _read_windows_github_token():
    if sys.platform != "win32":
        return None
    from ctypes import wintypes

    class CREDENTIAL(ctypes.Structure):
        _fields_ = [
            ('Flags', wintypes.DWORD),
            ('Type', wintypes.DWORD),
            ('TargetName', wintypes.LPWSTR),
            ('Comment', wintypes.LPWSTR),
            ('LastWritten', wintypes.FILETIME),
            ('CredentialBlobSize', wintypes.DWORD),
            ('CredentialBlob', ctypes.POINTER(ctypes.c_byte)),
            ('Persist', wintypes.DWORD),
            ('AttributeCount', wintypes.DWORD),
            ('Attributes', ctypes.c_void_p),
            ('TargetAlias', wintypes.LPWSTR),
            ('UserName', wintypes.LPWSTR),
        ]

    PCREDENTIAL = ctypes.POINTER(CREDENTIAL)
    advapi32 = ctypes.WinDLL('advapi32', use_last_error=True)
    CredReadW = advapi32.CredReadW
    CredReadW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, ctypes.POINTER(PCREDENTIAL)]
    CredReadW.restype = wintypes.BOOL
    CredFree = advapi32.CredFree
    CredFree.argtypes = [ctypes.c_void_p]

    targets = [
        'git:https://stormsnow2233@github.com',
        'GitHub - https://api.github.com/stormsnow2233',
        'git:https://github.com'
    ]
    for target in targets:
        pcred = PCREDENTIAL()
        if CredReadW(target, 1, 0, ctypes.byref(pcred)):
            blob_size = pcred.contents.CredentialBlobSize
            raw_bytes = ctypes.string_at(pcred.contents.CredentialBlob, blob_size)
            CredFree(pcred)
            try:
                token = raw_bytes.decode('utf-16le').strip()
            except Exception:
                token = raw_bytes.decode('utf-8', errors='ignore').strip()
            if token and len(token) > 10:
                return token
    return None


def _read_git_credentials_token():
    cred_path = os.path.expanduser("~/.git-credentials")
    if not os.path.isfile(cred_path):
        return None
    try:
        with open(cred_path, "r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or "github.com" not in line:
                    continue
                parsed = urllib.parse.urlparse(line)
                if parsed.password and len(parsed.password) > 10:
                    return urllib.parse.unquote(parsed.password)
    except Exception:
        return None
    return None


def get_github_token():
    """跨平台提取 GitHub Token 或 PAT"""
    return (
        os.environ.get("GITHUB_TOKEN")
        or _read_windows_github_token()
        or _read_git_credentials_token()
    )


def get_network_opener():
    """配置优先走本地梯子，降级走直连的 HTTP 请求器"""
    proxy_handler = urllib.request.ProxyHandler({
        'http': PROXY_URL,
        'https': PROXY_URL,
    })
    try:
        opener = urllib.request.build_opener(proxy_handler)
        req = urllib.request.Request("https://api.github.com", headers={"User-Agent": "Test"})
        opener.open(req, timeout=3)
        print(f"[网络] 成功连接本地代理 {PROXY_URL}")
        return opener
    except Exception:
        print("[网络] 本地代理不可用，自动切换为直连")
        return urllib.request.build_opener()


def parse_app_version():
    """解析 app/build.gradle.kts 中的 versionCode 和 versionName"""
    with open(GRADLE_KTS, "r", encoding="utf-8") as f:
        content = f.read()

    vc_match = re.search(r'versionCode\s*=\s*(\d+)', content)
    vn_match = re.search(r'versionName\s*=\s*"([^"]+)"', content)

    if not vc_match or not vn_match:
        raise ValueError("无法在 app/build.gradle.kts 中解析到 versionCode 或 versionName！")

    return int(vc_match.group(1)), vn_match.group(1)


def build_apk():
    """调用 Gradle 构建正式包"""
    print("[编译] 正在执行 assembleRelease ...")
    gradlew = os.path.join(PROJECT_DIR, "gradlew.bat" if sys.platform == "win32" else "gradlew")
    res = subprocess.run([gradlew, "assembleRelease", "--no-daemon"], cwd=PROJECT_DIR)
    if res.returncode != 0:
        print("[错误] Gradle 构建失败！")
        sys.exit(1)


def main():
    auto_build = "--build" in sys.argv
    version_code, version_name = parse_app_version()
    tag_name = f"v{version_name}"
    target_apk_name = f"Shijuan-{tag_name}.apk"
    dst_apk = os.path.join(PROJECT_DIR, target_apk_name)

    print("=" * 60)
    print(f"  拾卷 (Shijuan) 发布工具 - 目标版本: {tag_name} (Build {version_code})")
    print("=" * 60)

    if auto_build or not os.path.exists(SRC_APK):
        build_apk()

    # 1. 验证 APK 与元数据
    if not os.path.exists(SRC_APK):
        print(f"[错误] 未找到构建产物: {SRC_APK}")
        sys.exit(1)

    if os.path.exists(METADATA_JSON):
        with open(METADATA_JSON, "r", encoding="utf-8") as f:
            meta = json.load(f)
            elements = meta.get("elements", [])
            if elements:
                build_vc = elements[0].get("versionCode")
                build_vn = elements[0].get("versionName")
                if build_vc != version_code or build_vn != version_name:
                    print(f"[警告] 构建包元数据 ({build_vn}/{build_vc}) 与 gradle.kts ({version_name}/{version_code}) 不一致！建议重新 build。")

    shutil.copy2(SRC_APK, dst_apk)
    with open(dst_apk, "rb") as f:
        apk_bytes = f.read()
    apk_size = len(apk_bytes)
    apk_sha256 = hashlib.sha256(apk_bytes).hexdigest()
    apk_mb = apk_size / (1024 * 1024)

    print(f"[产物] 已生成 {dst_apk}")
    print(f"       大小: {apk_size} 字节 ({apk_mb:.2f} MB)")
    print(f"       SHA-256: {apk_sha256}")

    # 2. 检查 Git 凭据
    token = get_github_token()
    if not token:
        print("[错误] 无法获取 GitHub Token，请配置 GITHUB_TOKEN 环境变量、~/.git-credentials 或 Windows 凭据管理器。")
        sys.exit(1)
    print(f"[凭据] 成功获取 GitHub 授权令牌 (长度: {len(token)})")

    # 3. 提交代码并打标签（可通过 --skip-git 跳过）
    if "--skip-git" not in sys.argv:
        print(f"[Git] 提交并推送至远程分支与标签 {tag_name}...")
        subprocess.run(["git", "add", "-A"], cwd=PROJECT_DIR, check=True)
        subprocess.run(["git", "commit", "-m", f"chore(release): release {tag_name} (Build {version_code})"], cwd=PROJECT_DIR)
        subprocess.run(["git", "tag", "-f", tag_name], cwd=PROJECT_DIR, check=True)
        subprocess.run(["git", "push", "origin", "master"], cwd=PROJECT_DIR, check=True)
        subprocess.run(["git", "push", "origin", tag_name, "-f"], cwd=PROJECT_DIR, check=True)
    else:
        print(f"[Git] 已跳过推送，直接为远程标签 {tag_name} 创建 Release 并上传 APK...")

    # 4. 创建或更新 GitHub Release
    opener = get_network_opener()
    release_name = f"{tag_name} (Build {version_code}) - 全局自定义字体 · 读完时间线与金边封面 · 阅读器窄边框与菜单修复"
    release_body = f"""### 拾卷 {tag_name} (Build {version_code}) 更新日志

#### 1. 全局自定义字体 + 阅读器独立字体导入
- **全局字体切换**：在「设置 → 主题与字体」顶部新增**全局字体**卡片，支持内置 4 套免体积预设（`默认` / `宋体` / `黑体` / `等宽`）及导入任意本地 `.ttf` / `.otf` / `.ttc` 字体文件（含魔数校验与实时效果预览），书架、统计、设置与阅读器即时生效无需重启。
- **阅读器独立覆盖**：阅读器设置面板同样支持一键导入、预览、切换与删除自定义字体，覆盖左右翻页、日漫、仿真翻书与上下滚动全 4 种模式。

#### 2. Apple Books 风格「已读完」金边封面、自定义读完日期与读完时间线
- **已读完香槟金边框**：标记「已读完」的小说与漫画在书架、详情页与时间线中自动点亮香槟金渐变边框与右上角「已读完」徽章（墨水屏自动适配高对比黑白边框）。
- **自定义读完日期**：小说与漫画详情页新增「标记已读完」按钮，支持选今天 / 昨天或通过系统日历设定任意历史读完日期，也可随时修改或取消。
- **读完时间线**：侧边栏「统计」顶部新增**「时间线」**分页，按年/月倒序呈现所有已读完作品，带金色时间轴竖轨，点击日期可编辑、点击卡片直达书详。

#### 3. 小说阅读器体验优化与关键 Bug 修复
- **修复阅读器点击无法唤出菜单的问题**：修复长按选句手势拦截单击事件导致分页与滚动模式下无法单击唤出工具栏或左右翻页的问题，现单击唤出菜单/翻页与长按选句划线完全兼容。
- **收窄阅读器边框 + 左右边距自由调节**：默认左右边距由 `22dp` 收窄为更舒展的 `14dp`，并在阅读设置面板新增 `4dp – 32dp`「左右边距」滑块实时调节。

#### 4. 安装包资产与安全校验
- **官方标准安装包**：`{target_apk_name}`
- **文件大小**：{apk_size} 字节 ({apk_mb:.2f} MB)
- **SHA-256 校验码**：`{apk_sha256}`
- **签名状态**：官方正式签名 (keystore/shijuan.jks)
"""

    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github.v3+json",
        "User-Agent": "ShijuanReleaseBot/1.0"
    }

    create_url = f"https://api.github.com/repos/{REPO}/releases"
    payload = {
        "tag_name": tag_name,
        "target_commitish": "master",
        "name": release_name,
        "body": release_body,
        "draft": False,
        "prerelease": False
    }

    upload_url_tmpl = None
    try:
        req = urllib.request.Request(create_url, data=json.dumps(payload).encode("utf-8"), headers={**headers, "Content-Type": "application/json"})
        resp = opener.open(req)
        rel_data = json.loads(resp.read().decode("utf-8"))
        print(f"[Release] 发布创建成功: {rel_data.get('html_url')}")
        upload_url_tmpl = rel_data.get("upload_url", "")
    except urllib.error.HTTPError as e:
        print(f"[Release] 创建接口返回 HTTP {e.code}，正在查询已有 Release...")
        get_req = urllib.request.Request(f"https://api.github.com/repos/{REPO}/releases/tags/{tag_name}", headers=headers)
        resp = opener.open(get_req)
        rel_data = json.loads(resp.read().decode("utf-8"))
        upload_url_tmpl = rel_data.get("upload_url", "")
        print(f"[Release] 已获取已有 Release: {rel_data.get('html_url')}")

    # 5. 上传 APK 文件资产
    if upload_url_tmpl:
        upload_base = upload_url_tmpl.split("{")[0]
        upload_url = f"{upload_base}?name={target_apk_name}"
        upload_headers = {
            **headers,
            "Content-Type": "application/vnd.android.package-archive",
            "Content-Length": str(apk_size)
        }
        upload_req = urllib.request.Request(upload_url, data=apk_bytes, headers=upload_headers)
        try:
            up_resp = opener.open(upload_req)
            asset_info = json.loads(up_resp.read().decode("utf-8"))
            print(f"[上传] 安装包上传成功: {asset_info.get('browser_download_url')}")
        except urllib.error.HTTPError as e:
            print(f"[警告] 资源上传接口返回 HTTP {e.code} (若已存在同名资源需先删除后重传)")

    # 6. 同步更新官方落地页 shijuanweb
    web_index = os.path.join(WEB_DIR, "index.html")
    if os.path.exists(web_index):
        print("[官网] 正在更新 shijuanweb...")
        with open(web_index, "r", encoding="utf-8") as f:
            html = f.read()

        html = re.sub(r'v\d+\.\d+', tag_name, html)
        html = re.sub(r'Shijuan-v\d+\.\d+\.apk', target_apk_name, html)
        html = re.sub(r'Build \d+', f'Build {version_code}', html)
        html = re.sub(r'<span>约 \d+(\.\d+)? MB</span>', f'<span>约 {apk_mb:.1f} MB</span>', html)
        html = re.sub(r'<span class="hash-code">[a-f0-9]{64}</span>', f'<span class="hash-code">{apk_sha256}</span>', html)

        with open(web_index, "w", encoding="utf-8") as f:
            f.write(html)

        subprocess.run(["git", "add", "index.html"], cwd=WEB_DIR, check=True)
        subprocess.run(["git", "commit", "-m", f"chore(website): update latest release info to {tag_name} (Build {version_code})"], cwd=WEB_DIR)
        subprocess.run(["git", "push", "origin", "main"], cwd=WEB_DIR, check=True)
        print("[官网] 官方落地页同步推送到 GitHub Pages 成功！")

    print("\n" + "=" * 60)
    print(f"🎉 全部发布流程执行完成！版本: {tag_name} (Build {version_code})")
    print("=" * 60)


if __name__ == "__main__":
    main()
