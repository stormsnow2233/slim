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
    release_name = f"{tag_name} (Build {version_code}) - 高清自适应桌面小组件 · 应用内阅读统计 · 超短分享直达 · Prism 液态玻璃动效"
    release_body = f"""### 拾卷 {tag_name} (Build {version_code}) 更新日志

#### 1. 两款高清自适应桌面阅读统计小组件（2×2 ↔ 4×2 自由缩放）
- **拾卷 · 月度阅读卡**：原生矢量与系统字体渲染，满格无留白零模糊；4×2 展示当月阅读时长、小说字数、漫画页数、已读天数与高 DPI 打卡日历（读过的日期亮起圆点，当天标「今」），缩至 2×2 自动切换为纯原生紧凑数据卡。
- **拾卷 · 阅读热力图**：4×2 展示近 13 周累计统计、连续打卡天数与 13×7 五档亮度贡献热力图；缩至 2×2 自动切换为近 7 周 7×7 大方格矩阵。
- 两款小组件均自动跟随系统深色/浅色模式，点击直达拾卷，零额外依赖体积膨胀。

#### 2. 应用内「阅读统计」中心与 1080p 报告长图
- 侧边栏「设置」上方新增**「统计」**分区，支持 **周报 / 月报 / 年报 / 总览** 自由切换与历史周期翻页。
- 内置可点击柱条查看明细的**阅读趋势柱状图**、**24 小时阅读高峰期与专属画像**、近 13 周热力图、本周期小说/漫画**书单排行**与趣味换算彩蛋。
- 支持一键生成并**保存/分享 1080p 精装阅读报告长图**；小说翻页/滚动字数、漫画去重页数与后台听书时长均自动精准统计。

#### 3. 拾卷专属超短分享链接与剪贴板自动识别（小说 + 漫画）
- **双端一键分享**：小说详情页右上角三点菜单左侧、漫画详情页右上角均新增「分享」按钮，采用压缩紧凑短码（`shijuan://o/<短码>`），体积大幅缩短。
- **点击直达 + 剪贴板口令自动识别**：点击 `shijuan://` 链接可直接唤起拾卷打开对应作品；在微信、QQ 等无法直接点击的场景下，复制分享文案并切回拾卷即自动弹出「发现拾卷分享」提示框，一键直达对应小说或漫画。

#### 4. Prism 主题液态玻璃交互与全套动效升级
- **全应用分段滑块可横向拖动**：设置页翻页方式、下载页「漫画 / 小说」顶栏、统计周期条等分段胶囊全面支持按住横向拖动，附带速度拉伸形变、像素级文字反色遮罩与跨格清脆震动。
- **FlClash 风格过渡与微交互**：新增 Shared-Axis / FadeThrough 页面切换视差、侧边栏深度缩放与逐项交错入场、书架滚动顶栏变化与自动收折悬浮按钮、按压弹簧缩放反馈。
- 精简书摘卡片界面，移除冗余的本章句子选择器，保留更顺手的长按选句与自定义文案编辑体验。

#### 5. 安装包资产与安全校验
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
