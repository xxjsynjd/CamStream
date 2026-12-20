#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
camctl — Camera Streaming Service 的 Termux 端控制台

两种用法：
  1) 命令行：camctl status / config / log / snap / update-app / plugin / obs / doctor
  2) 网页控制端（CLI 风格）：camctl web  → 浏览器打开 http://127.0.0.1:12570
     网页里输入同样的命令，输出实时回显；也可以点快捷按钮。

只依赖 Python 标准库，无需 pip 安装任何东西。
作者：沈诗淳（xxjsynjd）  https://github.com/xxjsynjd/CamStream
"""

import argparse
import html
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
import urllib.request
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

APP_PORT = 12569                 # CamStream 服务端端口
WEB_PORT = 12570                 # 网页控制端端口
GH = "https://github.com/xxjsynjd/CamStream"
RAW = "https://raw.githubusercontent.com/xxjsynjd/CamStream/main/obs-plugin/remote-camera.c"
APK_ASSET = GH + "/releases/latest/download/CameraStreamingService.apk"
PREFIX = os.environ.get("PREFIX", "/data/data/com.termux/files/usr")
HOME = os.path.expanduser("~")
SRC = os.path.join(HOME, "src-rc", "remote-camera.c")
SO = os.path.join(HOME, "src-rc", "remote-camera.so")
PLUG_DIRS = [
    os.path.join(PREFIX, "lib", "obs-plugins"),
    os.path.join(PREFIX, "lib", "obs-modules", "core"),
]
VER_FILE = os.path.join(HOME, ".camstream_version")

# ---------------------------------------------------------------- 输出小工具
_TTY = sys.stdout.isatty()


def c(s, code):
    return ("\033[%sm%s\033[0m" % (code, s)) if _TTY else s


def ok(s):
    return c(s, "32")


def warn(s):
    return c(s, "33")


def err(s):
    return c(s, "31")


def dim(s):
    return c(s, "90")


def bold(s):
    return c(s, "1")


def base():
    return "http://127.0.0.1:%d" % APP_PORT


def http_get(path, timeout=6):
    url = path if path.startswith("http") else base() + path
    req = urllib.request.Request(url, headers={"User-Agent": "camctl/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def http_text(path, timeout=6):
    return http_get(path, timeout).decode("utf-8", "replace")


def http_json(path, timeout=6):
    return json.loads(http_text(path, timeout))


def alive():
    try:
        http_json("/api/status", timeout=3)
        return True
    except Exception:
        return False


def need_alive():
    if alive():
        return True
    print(err("服务端没响应：%s" % base()))
    print(dim("  先在 APP 里点「启动服务」，或检查端口是否被改过（camctl -P）"))
    return False


# ---------------------------------------------------------------- status
FIELDS = [
    ("running", "运行", lambda v: ok("● 运行中") if v else warn("○ 未启动")),
    ("ip", "地址", lambda v: v),
    ("port", "端口", lambda v: v),
    ("fps", "帧率", lambda v: "%s fps" % v),
    ("width", "宽", lambda v: v),
    ("height", "高", lambda v: v),
    ("clients", "在线客户端", lambda v: v),
    ("frames", "已出帧", lambda v: v),
    ("jpegBytes", "单帧字节", lambda v: "%s KB" % round(v / 1024) if isinstance(v, (int, float)) else v),
    ("uptime", "运行时长", lambda v: fmt_up(v)),
    ("camera", "摄像头", lambda v: "后摄(0)" if str(v) == "0" else "前摄(1)"),
    ("preset", "分辨率档", lambda v: v),
    ("quality", "JPEG 质量", lambda v: v),
    ("mode", "采集模式", lambda v: v),
    ("maxfps", "帧率上限", lambda v: v),
    ("rotation", "方向", lambda v: v),
    ("source", "视频源", lambda v: {"cam": "摄像头", "dvd": "DVD 文件夹",
                                    "app": "APP 播放输出"}.get(str(v), v)),
    ("appfile", "正在输出", lambda v: v or "—"),
]


def fmt_up(s):
    try:
        s = int(s)
    except Exception:
        return str(s)
    return "%d:%02d:%02d" % (s // 3600, (s % 3600) // 60, s % 60)


def cmd_status(args):
    if not need_alive():
        return 1
    j = http_json("/api/status")
    print(bold("Camera Streaming Service") + dim("  ·  %s" % base()))
    for k, label, fn in FIELDS:
        if k in j:
            try:
                v = fn(j[k])
            except Exception:
                v = j[k]
            print("  %-12s %s" % (label, v))
    print()
    print(dim("接入：") + "http://%s:%s/video   " % (j.get("ip"), j.get("port")) +
          dim("快照：") + "http://%s:%s/snapshot" % (j.get("ip"), j.get("port")))
    return 0


# ---------------------------------------------------------------- config
def cmd_config(args):
    if not need_alive():
        return 1
    cur = http_json("/api/status")
    q = {}
    mapping = [("cam", "camera"), ("preset", "preset"), ("quality", "quality"),
               ("mode", "mode"), ("fps", "maxfps"), ("rot", "rotation"), ("port", "port"),
               ("source", "source")]
    changed = []
    for arg, key in mapping:
        v = getattr(args, arg, None)
        if v is not None:
            q[key] = v
            changed.append("%s=%s" % (key, v))
    if not changed:
        print(bold("当前参数"))
        for _, key in mapping:
            print("  %-10s %s" % (key, cur.get(key)))
        return 0
    if args.port is not None and str(args.port) != str(cur.get("port")):
        global APP_PORT
        APP_PORT = int(args.port)
    http_text("/api/config?" + "&".join("%s=%s" % (k, v) for k, v in q.items()), timeout=10)
    print(ok("已下发：") + "  ".join(changed))
    print(dim("服务端会重启采集，画面断一两秒属正常。"))
    return 0


# ---------------------------------------------------------------- log
def cmd_log(args):
    if not need_alive():
        return 1
    body = http_text("/api/log?chars=%d" % (args.n * 200))
    if args.follow:
        print(dim("—— 跟踪中，Ctrl+C 退出 ——"))
    sys.stdout.write(body)
    if not body.endswith("\n"):
        print()
    if not args.follow:
        return 0
    last = body[-1:] if body else ""
    try:
        while True:
            time.sleep(1.5)
            try:
                t = http_text("/api/log?chars=%d" % (args.n * 200))
            except Exception:
                time.sleep(2)
                continue
            if t != body:
                # 只打新增部分（简单按尾部重叠对齐）
                if t.startswith(body):
                    add = t[len(body):]
                else:
                    add = t
                if add:
                    sys.stdout.write(add)
                    sys.stdout.flush()
                body = t
    except KeyboardInterrupt:
        print()
        print(dim("已停止跟踪。"))
    return 0


# ---------------------------------------------------------------- snap
def cmd_snap(args):
    if not need_alive():
        return 1
    out_dir = args.out or os.path.join(HOME, "snaps")
    os.makedirs(out_dir, exist_ok=True)
    for i in range(args.count):
        data = http_get("/snapshot", timeout=15)
        if not data or len(data) < 100:
            print(err("拿到的数据太小，可能服务端没出帧"))
            return 1
        p = os.path.join(out_dir, "snap-%s-%02d.jpg" % (time.strftime("%m%d-%H%M%S"), i + 1))
        with open(p, "wb") as f:
            f.write(data)
        print("  %s  %s" % (ok("✔"), p) + dim("  %.0f KB" % (len(data) / 1024)))
        if i + 1 < args.count:
            time.sleep(1)
    return 0


# ---------------------------------------------------------------- url
def cmd_url(args):
    if not need_alive():
        return 1
    j = http_json("/api/status")
    host = "%s:%s" % (j.get("ip"), j.get("port"))
    print("OBS 源地址   " + bold("http://%s/video" % host))
    print("单张快照     " + bold("http://%s/snapshot" % host))
    print("网页控制台   " + bold("http://%s/" % host))
    print("状态接口     " + dim("http://%s/api/status" % host))
    print()
    print(dim("OBS → 添加源 → Camera Streaming Service → 填第一行"))
    return 0


# ---------------------------------------------------------------- 版本
def local_ver():
    try:
        with open(VER_FILE) as f:
            return f.read().strip()
    except Exception:
        return ""


def save_ver(v):
    try:
        with open(VER_FILE, "w") as f:
            f.write(v)
    except Exception:
        pass


def latest_ver(timeout=12):
    """跟 releases/latest 的 302 拿 tag，不走 API，不受限流影响"""
    req = urllib.request.Request(GH + "/releases/latest", headers={"User-Agent": "camctl/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        u = r.geturl()
    m = re.search(r"/tag/([^/?#]+)", u)
    return m.group(1) if m else ""


def apk_asset_any(timeout=20):
    """兜底：最新那个 tag 只发了 CLI 时（比如 1.6.89 只带 camctl/camctl.py），
    就顺着 /releases 列表往前翻，找到最近一个真正带 .apk 资产的版本。"""
    req = urllib.request.Request(GH + "/releases?per_page=30",
                                 headers={"User-Agent": "camctl/1.0",
                                          "Accept": "application/vnd.github+json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        data = json.loads(r.read().decode("utf-8", "replace"))
    for rel in data:
        if rel.get("draft") or rel.get("prerelease"):
            continue
        tag = rel.get("tag_name") or ""
        for a in rel.get("assets") or []:
            name = a.get("name") or ""
            if name.lower().endswith(".apk"):
                return tag, (a.get("browser_download_url") or
                             "https://github.com/xxjsynjd/CamStream/releases/download/%s/%s" % (tag, name))
    return None, None


def apk_asset_url(tag):
    """按 tag 从 releases/expanded_assets 里找出真实的 APK 资产名。
    以前写死 releases/latest/download/CameraStreamingService.apk，可资产名带版本号，
    那个地址直接 404（正文只有 9 字节 "Not Found"），下载出来就是 0 KB。"""
    page = GH + "/releases/expanded_assets/" + tag
    req = urllib.request.Request(page, headers={"User-Agent": "camctl/1.0"})
    with urllib.request.urlopen(req, timeout=20) as r:
        html = r.read().decode("utf-8", "replace")
    m = re.search(r'(/xxjsynjd/CamStream/releases/download/%s/[^"]+\.apk)' % re.escape(tag), html)
    if m:
        return "https://github.com" + m.group(1)
    return None


def ver_num(s):
    return [int(x) for x in re.findall(r"\d+", s or "")][:4]


# ---------------------------------------------------------------- update-app
def cmd_update_app(args):
    try:
        tag = latest_ver()
    except Exception as e:
        print(err("拿不到最新版本：%s" % e))
        return 1
    if not tag:
        print(err("仓库里还没有发布版本"))
        return 1
    cur = local_ver()
    print("当前记录版本  " + (bold(cur) if cur else dim("(未记录)")))
    print("最新发布      " + bold(tag))
    if args.check:
        if cur and ver_num(cur) >= ver_num(tag):
            print(ok("已是最新。"))
        else:
            print(warn("有新版本，去掉 --check 就能装。"))
        return 0
    if cur and ver_num(cur) >= ver_num(tag) and not args.force:
        print(ok("已是最新（要强制重装加 --force）"))
        return 0
    dl = os.path.join(HOME, "storage", "downloads")
    if not os.path.isdir(dl):
        dl = "/sdcard/Download"
    dst = os.path.join(dl, "CameraStreamingService-%s.apk" % tag)
    try:
        asset = apk_asset_url(tag)
    except Exception as e:
        print(err("解析资产地址失败：%s" % e))
        return 1
    if not asset:
        # 这个 tag 只发了 CLI（没挂 APK）→ 往前翻最近一个带 APK 的版本
        atag, asset = apk_asset_any()
        if not asset:
            print(err("这个版本里没找到 APK 资产：%s（往前翻了 30 个版本也没有）" % tag))
            return 1
        print(warn("%s 只发了 CLI，改用最近挂 APK 的 %s" % (tag, atag)))
    print(dim("下载 %s" % asset))
    try:
        req = urllib.request.Request(asset, headers={"User-Agent": "camctl/1.0"})
        with urllib.request.urlopen(req, timeout=90) as r, open(dst, "wb") as f:
            total = 0
            while True:
                b = r.read(65536)
                if not b:
                    break
                f.write(b)
                total += len(b)
                if _TTY:
                    sys.stdout.write("\r  %6.1f KB" % (total / 1024))
                    sys.stdout.flush()
        if _TTY:
            print()
    except Exception as e:
        print(err("下载失败：%s" % e))
        return 1
    size = os.path.getsize(dst)
    head = b""
    try:
        with open(dst, "rb") as f:
            head = f.read(4)
    except Exception:
        pass
    if size < 50 * 1024 or head[:2] != b"PK":
        print(err("下载到的不是 APK（%d 字节，开头 %r），已删除" % (size, head)))
        try:
            os.remove(dst)
        except Exception:
            pass
        return 1
    print(ok("已下载 ") + "%s（%.0f KB）" % (dst, size / 1024))
    save_ver(tag)
    try:
        subprocess.run(["termux-open", dst], check=False, timeout=10)
        print(dim("已拉起安装器，请在弹窗里点安装。"))
    except Exception:
        print(warn("termux-open 不可用，手动安装：%s" % dst))
    return 0


# ---------------------------------------------------------------- plugin
def _run(argv, timeout=180):
    try:
        p = subprocess.run(argv, capture_output=True, text=True, timeout=timeout)
        return p.returncode, (p.stdout or "") + (p.stderr or "")
    except Exception as e:
        return 1, str(e)


def compile_plugin():
    if not os.path.isfile(SRC):
        return 1, "源码不在：%s（先 camctl plugin fetch）" % SRC
    cc = os.path.join(PREFIX, "bin", "gcc")
    argv = [cc, "-std=c11", "-shared", "-fPIC", "-O2", "-o", SO, SRC,
            "-I" + os.path.join(PREFIX, "include"),
            "-I" + os.path.join(PREFIX, "include", "obs"),
            "-L" + os.path.join(PREFIX, "lib"), "-lobs", "-ljpeg", "-lm"]
    return _run(argv)


def install_plugin(quiet=False):
    if not os.path.isfile(SO):
        return 1, "还没编译：%s" % SO
    size = os.path.getsize(SO)
    for d in PLUG_DIRS:
        if not os.path.isdir(d):
            if not quiet:
                print(warn("目录不存在，跳过：%s" % d))
            continue
        dst = os.path.join(d, "remote-camera.so")
        try:
            # core 目录常是指向源码的软链，同 inode 就不用再拷
            if os.path.exists(dst) and os.path.realpath(dst) == os.path.realpath(SO):
                if not quiet:
                    print(dim("  软链已指向：%s" % dst))
                continue
            shutil.copy2(SO, dst)
            if not quiet:
                print(ok("  ✔ ") + dst + dim("  %d B" % size))
        except Exception as e:
            if not quiet:
                print(err("  拷贝失败 %s：%s" % (dst, e)))
    return 0, ""


def cmd_plugin(args):
    act = args.action
    if act == "check":
        for d in PLUG_DIRS:
            dst = os.path.join(d, "remote-camera.so")
            if os.path.islink(dst):
                tgt = os.readlink(dst)
                print("  %s  %s" % (dim("link"), dst))
                print("        → %s" % tgt)
            elif os.path.isfile(dst):
                print("  %s  %s  %s" % (ok("file"), dst, dim("%d B  %s" % (
                    os.path.getsize(dst), time.strftime("%m-%d %H:%M", time.localtime(os.path.getmtime(dst)))))))
            else:
                print("  %s  %s" % (err("missing"), dst))
        if os.path.isfile(SRC):
            print("  源码  %s  %s" % (SRC, dim("%d B  %s" % (
                os.path.getsize(SRC), time.strftime("%m-%d %H:%M", time.localtime(os.path.getmtime(SRC)))))))
        else:
            print("  源码  %s" % err("缺失"))
        return 0

    if act == "fetch":
        print(dim("拉取 %s" % RAW))
        try:
            os.makedirs(os.path.dirname(SRC), exist_ok=True)
            req = urllib.request.Request(RAW, headers={"User-Agent": "camctl/1.0"})
            with urllib.request.urlopen(req, timeout=30) as r:
                data = r.read()
            if len(data) < 1000:
                print(err("下载内容太小，可能 404"))
                return 1
            with open(SRC, "wb") as f:
                f.write(data)
            print(ok("已更新源码 ") + "%d B" % len(data))
            return 0
        except Exception as e:
            print(err("拉取失败：%s" % e))
            return 1

    if act in ("build", "update"):
        if act == "update" and args.fetch:
            cmd_plugin(argparse.Namespace(action="fetch", fetch=False))
        print(dim("编译 remote-camera.c"))
        rc, out = compile_plugin()
        if rc != 0:
            print(err("编译失败："))
            print(out[-1200:])
            return 1
        print(ok("✔ 已生成 ") + SO + dim("  %d B" % os.path.getsize(SO)))
        if act == "update":
            return cmd_plugin(argparse.Namespace(action="install", fetch=False))
        return 0

    if act == "install":
        rc, _ = install_plugin()
        if rc == 0:
            print(ok("插件已就位。") + dim(" 重启 OBS 生效：camctl obs restart"))
        return rc

    print(err("用法：camctl plugin check|fetch|build|install|update [--fetch]"))
    return 2


# ---------------------------------------------------------------- obs
def obs_pids():
    rc, out = _run(["pgrep", "-x", "obs"], timeout=5)
    return [x for x in out.split() if x.strip().isdigit()]


def cmd_obs(args):
    act = args.action
    pids = obs_pids()
    if act == "status":
        if pids:
            print(ok("● OBS 在跑 ") + dim("pid " + ",".join(pids)))
        else:
            print(warn("○ OBS 没运行"))
        return 0
    if act in ("stop", "restart"):
        if pids:
            _run(["pkill", "-TERM", "-x", "obs"], timeout=10)
            for _ in range(20):
                time.sleep(0.4)
                if not obs_pids():
                    break
            print(ok("已停止 OBS"))
        else:
            print(dim("本来就没跑"))
    if act in ("start", "restart"):
        disp = os.environ.get("DISPLAY", ":0")
        if not os.path.exists("/tmp/.X11-unix/X%s" % disp.lstrip(":")):
            print(err("X11 没起来（%s），OBS 会直接 abort。" % disp))
            print(dim("  先在 Termux:X11 里启动桌面，或 export DISPLAY 指向已有显示"))
            return 1
        # 上次异常退出留下的 sentinel 目录会让 OBS 卡在“未正常关闭”
        sent = os.path.join(HOME, ".config", "obs-studio", ".sentinel")
        if os.path.isdir(sent):
            shutil.rmtree(sent, ignore_errors=True)
            print(dim("已清理 .sentinel"))
        log = os.path.join(HOME, "boot", "wlX.log")
        os.makedirs(os.path.dirname(log), exist_ok=True)
        env = dict(os.environ)
        env["DISPLAY"] = disp
        with open(log, "ab") as f:
            subprocess.Popen([os.path.join(PREFIX, "bin", "obs")], stdout=f, stderr=f,
                             start_new_session=True, env=env)
        for _ in range(25):
            time.sleep(0.6)
            if obs_pids():
                break
        if obs_pids():
            print(ok("● OBS 已启动 ") + dim("pid " + ",".join(obs_pids()) + "  日志 " + log))
            return 0
        print(err("OBS 没起来，看日志：%s" % log))
        return 1
    print(err("用法：camctl obs status|start|stop|restart"))
    return 2


# ---------------------------------------------------------------- doctor
def cmd_doctor(args):
    print(bold("环境体检"))
    rows = []

    def add(name, good, detail=""):
        rows.append((name, good, detail))

    add("python3", sys.version_info >= (3, 6), sys.version.split()[0])
    add("服务端端口", alive(), base())
    try:
        j = http_json("/api/status", timeout=3)
        add("服务端版本", True, "运行中 fps=%s %sx%s" % (j.get("fps"), j.get("width"), j.get("height")))
    except Exception:
        pass
    add("gcc", os.path.isfile(os.path.join(PREFIX, "bin", "gcc")), os.path.join(PREFIX, "bin", "gcc"))
    add("插件源码", os.path.isfile(SRC), SRC)
    add("插件已装", any(os.path.exists(os.path.join(d, "remote-camera.so")) for d in PLUG_DIRS), "")
    add("OBS 运行", bool(obs_pids()), ",".join(obs_pids()))
    add("X11", os.path.exists("/tmp/.X11-unix/"), os.environ.get("DISPLAY", ":0"))
    add("存储权限", os.path.isfile("/sdcard/CamStream/camstream.log"), "/sdcard/CamStream/")
    for n, good, d in rows:
        print("  %s %-12s %s" % (ok("✔") if good else warn("✘"), n, dim(d)))
    bad = [n for n, g, _ in rows if not g]
    print()
    if bad:
        print(warn("有 %d 项待处理：%s" % (len(bad), ", ".join(bad))))
    else:
        print(ok("全部正常。"))
    return 0


# ---------------------------------------------------------------- 命令分发
def build_parser():
    p = argparse.ArgumentParser(prog="camctl", description="Camera Streaming Service 的 Termux 控制端")
    p.epilog = ("例：camctl status | camctl config -q 85 -f 20 | camctl log -f | "
                "camctl snap -n 3 | camctl update-app | camctl plugin update | camctl web")
    sub = p.add_subparsers(dest="cmd")

    sub.add_parser("status", help="查看运行状态").set_defaults(fn=cmd_status)

    c = sub.add_parser("config", help="改服务端参数")
    c.add_argument("-c", "--cam",
                   help="视频源设备：0 后摄 / 1 前摄 / app APP 播放输出 / dvd DVD 文件夹")
    c.add_argument("-s", "--source", choices=["cam", "dvd", "app"],
                   help="直接指定视频源（cam 摄像头 / dvd DVD 文件夹 / app APP 播放输出）")
    c.add_argument("-p", "--preset", help="480p / 720p / 1080p / max")
    c.add_argument("-q", "--quality", help="JPEG 质量 40-100")
    c.add_argument("-m", "--mode", help="yuv / jpeg")
    c.add_argument("-f", "--fps", help="帧率上限 5/10/15/20/30")
    c.add_argument("-r", "--rot", help="auto / 0 / 90 / 180 / 270")
    c.add_argument("-P", "--port", help="服务端端口")
    c.set_defaults(fn=cmd_config)

    l = sub.add_parser("log", help="拉服务端日志")
    l.add_argument("-f", "--follow", action="store_true", help="持续跟踪")
    l.add_argument("-n", "--n", type=int, default=200, help="行数，默认 200")
    l.set_defaults(fn=cmd_log)

    s = sub.add_parser("snap", help="抓单帧存 jpg")
    s.add_argument("-o", "--out", help="输出目录，默认 ~/snaps")
    s.add_argument("-n", "--count", type=int, default=1, help="张数")
    s.set_defaults(fn=cmd_snap)

    sub.add_parser("url", help="打印接入地址").set_defaults(fn=cmd_url)

    u = sub.add_parser("update-app", help="检查/安装新版 APP")
    u.add_argument("--check", action="store_true", help="只看版本不动手")
    u.add_argument("--force", action="store_true", help="同版本也重装")
    u.set_defaults(fn=cmd_update_app)

    pl = sub.add_parser("plugin", help="OBS 插件：编译与安装")
    pl.add_argument("action", choices=["check", "fetch", "build", "install", "update"],
                    help="check 看状态 / fetch 拉源码 / build 编译 / install 装 / update 拉+编+装")
    pl.add_argument("--fetch", action="store_true", help="update 时先拉最新源码")
    pl.set_defaults(fn=cmd_plugin)

    o = sub.add_parser("obs", help="OBS 进程控制")
    o.add_argument("action", choices=["status", "start", "stop", "restart"])
    o.set_defaults(fn=cmd_obs)

    sub.add_parser("doctor", help="环境体检").set_defaults(fn=cmd_doctor)

    w = sub.add_parser("web", help="起网页控制端")
    w.add_argument("-p", "--port", type=int, default=WEB_PORT, help="网页端口，默认 12570")
    w.set_defaults(fn=cmd_web)
    return p


CMD_HELP = """可用命令：
  status                     看运行状态
  url                        打印 OBS / 快照 / 网页地址
  config -q 85 -f 20         改参数（-c 摄像头 -p 档位 -q 质量 -m 模式 -f 帧率 -r 方向 -P 端口）
  log                        最近 200 行日志
  log -f                     持续跟踪日志（Ctrl+C 退出）
  snap -n 3                  抓 3 张 jpg 到 ~/snaps
  update-app --check         检查新版 APP
  update-app                 下载并拉起安装器
  plugin check               看插件 .so 状态
  plugin update --fetch       拉最新 C 源码 → gcc 编译 → 装到两个插件目录
  obs restart                重启 OBS（会先清 .sentinel）
  doctor                     环境体检
  help                       显示这段帮助
"""


def run_line(line):
    """给网页控制端用：把一行命令转成输出文本"""
    line = (line or "").strip()
    if not line:
        return ""
    if line in ("help", "?", "-h", "--help"):
        return CMD_HELP
    args = line.split()
    if args and args[0] == "camctl":
        args = args[1:]
    if not args:
        return CMD_HELP
    try:
        ns = build_parser().parse_args(args)
    except SystemExit:
        return "参数不认识。输入 help 看用法。"
    if not hasattr(ns, "fn"):
        return CMD_HELP
    buf = []

    class Cap:
        def write(self, s):
            buf.append(s)

        def flush(self):
            pass

    old = sys.stdout
    sys.stdout = Cap()
    old_tty = globals()["_TTY"]
    globals()["_TTY"] = False
    try:
        ns.fn(ns)
    except SystemExit:
        pass
    except Exception as e:
        buf.append("执行出错：%r\n" % (e,))
    finally:
        sys.stdout = old
        globals()["_TTY"] = old_tty
    return "".join(buf)


# ---------------------------------------------------------------- 网页控制端
PAGE = r"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Cache-Control" content="no-store">
<title>camctl · Camera Stream Service</title>
<style>
:root{--bg:#070b10;--fg:#c9d1d9;--dim:#6b7684;--ok:#3fb950;--warn:#d29922;--err:#f85149;--acc:#58a6ff;--line:#1b2430}
*{box-sizing:border-box}
html,body{height:100%;margin:0}
body{background:var(--bg);color:var(--fg);font:13px/1.55 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;display:flex;flex-direction:column}
header{display:flex;align-items:center;gap:10px;padding:10px 14px;border-bottom:1px solid var(--line);flex-wrap:wrap}
.dot{width:8px;height:8px;border-radius:50%;background:var(--dim)}
.dot.on{background:var(--ok);box-shadow:0 0 8px var(--ok)}
h1{font-size:13px;margin:0;font-weight:600;letter-spacing:.4px}
h1 span{color:var(--dim);font-weight:400}
.st{margin-left:auto;color:var(--dim);font-size:12px}
.lang{background:#111a24;color:var(--fg);border:1px solid var(--line);border-radius:6px;padding:4px 8px;font-size:12px}
main{flex:1;overflow:auto;padding:12px 14px;white-space:pre-wrap;word-break:break-word}
.ln{margin:0}
.echo{color:var(--acc)}
.bar{display:flex;gap:8px;padding:8px 14px;border-top:1px solid var(--line);align-items:center;flex-wrap:wrap}
.bar b{color:var(--ok);font-weight:600}
input{flex:1;min-width:180px;background:#0d141c;color:var(--fg);border:1px solid var(--line);border-radius:6px;padding:8px 10px;font:inherit;outline:none}
input:focus{border-color:var(--acc)}
button{background:#1b2531;color:var(--fg);border:1px solid var(--line);border-radius:6px;padding:7px 10px;font:inherit;cursor:pointer}
button:hover{border-color:var(--acc)}
button.go{background:var(--acc);color:#04121f;border-color:var(--acc);font-weight:600}
.tip{color:var(--dim);font-size:12px;padding:0 14px 10px}
</style>
</head>
<body>
<header>
  <span class="dot" id="dot"></span>
  <h1>camctl <span>· Camera Stream Service</span></h1>
  <span class="st" id="st">--</span>
  <select class="lang" id="lang">
    <option value="zh">中文</option><option value="en">English</option>
    <option value="ru">Русский</option><option value="fr">Français</option>
    <option value="ja">日本語</option><option value="de">Deutsch</option>
    <option value="es">Español</option><option value="pt">Português</option>
  </select>
</header>
<main id="out"></main>
<div class="bar">
  <b>$</b>
  <input id="in" autocomplete="off" spellcheck="false" placeholder="输入命令，回车执行；help 看用法">
  <button class="go" id="run">执行</button>
  <button data-cmd="status">status</button>
  <button data-cmd="log -n 80">log</button>
  <button data-cmd="snap -n 1">snap</button>
  <button data-cmd="update-app --check">update</button>
  <button data-cmd="plugin check">plugin</button>
</div>
<div class="tip" id="tip"></div>
<script>
var TXT = {
  zh:{ph:"输入命令，回车执行；help 看用法",run:"执行",tip:"只在本机监听，局域网内其它设备打不开；命令与 Termux 里 camctl 完全一致。",up:"↑/↓ 翻历史"},
  en:{ph:"Type a command, Enter to run; help for usage",run:"Run",tip:"Localhost only — not reachable from other devices on the LAN. Same commands as camctl in Termux.",up:"↑/↓ history"},
  ru:{ph:"Введите команду, Enter — выполнить; help — справка",run:"Выполнить",tip:"Слушает только localhost; с других устройств в сети недоступно. Команды те же, что camctl в Termux.",up:"↑/↓ история"},
  fr:{ph:"Tapez une commande, Entrée pour exécuter ; help pour l’aide",run:"Exécuter",tip:"Écoute uniquement en localhost, inaccessible depuis les autres appareils du réseau. Mêmes commandes que camctl dans Termux.",up:"↑/↓ historique"},
  ja:{ph:"コマンドを入力して Enter。help で使い方",run:"実行",tip:"localhost のみ待ち受け。LAN 上の他端末からは開けません。コマンドは Termux の camctl と同じです。",up:"↑/↓ 履歴"},
  de:{ph:"Befehl eingeben, Enter zum Ausführen; help für Hilfe",run:"Ausführen",tip:"Lauscht nur auf localhost, von anderen Geräten im LAN nicht erreichbar. Befehle wie camctl in Termux.",up:"↑/↓ Verlauf"},
  es:{ph:"Escribe un comando, Enter para ejecutar; help para ayuda",run:"Ejecutar",tip:"Escucha solo en localhost; no accesible desde otros equipos de la red. Mismos comandos que camctl en Termux.",up:"↑/↓ historial"},
  pt:{ph:"Digite um comando, Enter para executar; help para ajuda",run:"Executar",tip:"Escuta apenas em localhost; inacessível de outros aparelhos da rede. Os mesmos comandos do camctl no Termux.",up:"↑/↓ histórico"}
};
var LANG = "zh";
var hist = [], hi = -1;

function pick(){
  try {
    var s = localStorage.getItem("camctl_lang");
    if (s && TXT[s]) return s;
    var n = (navigator.languages && navigator.languages[0]) || navigator.language || "en";
    n = String(n).toLowerCase();
    var all = ["zh","en","ru","fr","ja","de","es","pt"];
    for (var i=0;i<all.length;i++) if (n.indexOf(all[i])===0) return all[i];
  } catch(e){}
  return "zh";
}

function apply(){
  var t = TXT[LANG] || TXT.zh;
  document.getElementById("in").placeholder = t.ph;
  document.getElementById("run").textContent = t.run;
  document.getElementById("tip").textContent = t.tip + "  " + t.up;
  document.getElementById("lang").value = LANG;
  try { localStorage.setItem("camctl_lang", LANG); } catch(e){}
}

function out(text, cls){
  var m = document.getElementById("out");
  var d = document.createElement("div");
  d.className = "ln" + (cls ? " " + cls : "");
  d.textContent = text;
  m.appendChild(d);
  m.scrollTop = m.scrollHeight;
}

function exec(cmd){
  cmd = (cmd || "").trim();
  if (!cmd) return;
  out("$ " + cmd, "echo");
  hist.push(cmd); hi = -1;
  var req = new XMLHttpRequest();
  req.open("POST", "/exec", true);
  req.onload = function(){
    out(req.responseText || "(无输出)");
  };
  req.onerror = function(){ out("请求失败：控制端还在跑吗？"); };
  req.send(cmd);
}

function poll(){
  try {
    var r = new XMLHttpRequest();
    r.open("GET", "/api/status", true);
    r.timeout = 4000;
    r.onload = function(){
      try {
        var j = JSON.parse(r.responseText);
        document.getElementById("dot").className = "dot" + (j.running ? " on" : "");
        document.getElementById("st").textContent = j.running
          ? (j.ip + ":" + j.port + "  " + j.width + "x" + j.height + "  " + j.fps + "fps  " + j.clients + "c")
          : "offline";
      } catch(e){}
    };
    r.send();
  } catch(e){}
}

LANG = pick(); apply();
document.getElementById("lang").onchange = function(){ LANG = this.value; apply(); };
document.getElementById("run").onclick = function(){ exec(document.getElementById("in").value); document.getElementById("in").value = ""; };
document.getElementById("in").onkeydown = function(e){
  if (e.key === "Enter") { exec(this.value); this.value = ""; }
  else if (e.key === "ArrowUp") { if (hist.length) { hi = hi < 0 ? hist.length-1 : Math.max(0, hi-1); this.value = hist[hi]; e.preventDefault(); } }
  else if (e.key === "ArrowDown") { if (hi >= 0) { hi = Math.min(hist.length-1, hi+1); this.value = hist[hi]; if (hi === hist.length-1) { hi = -1; } e.preventDefault(); } }
};
var btns = document.querySelectorAll("[data-cmd]");
for (var i=0;i<btns.length;i++){
  btns[i].onclick = function(){ exec(this.getAttribute("data-cmd")); };
}
out("camctl 网页控制端就绪。输入 help 查看用法。");
poll(); setInterval(poll, 2000);
</script>
</body>
</html>
"""


class WebHandler(BaseHTTPRequestHandler):
    server_version = "camctl/1.0"

    def log_message(self, fmt, *a):
        pass

    def _send(self, code, body, ctype="text/plain; charset=utf-8"):
        if isinstance(body, str):
            body = body.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "SAMEORIGIN")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = self.path.split("?")[0]
        if path in ("/", "/index.html", "/cli"):
            return self._send(200, PAGE, "text/html; charset=utf-8")
        if path == "/api/status":
            try:
                return self._send(200, http_get("/api/status"), "application/json")
            except Exception as e:
                return self._send(502, json.dumps({"running": False, "error": str(e)}), "application/json")
        if path == "/health":
            return self._send(200, "ok")
        return self._send(404, "not found")

    def do_POST(self):
        if self.path.split("?")[0] != "/exec":
            return self._send(404, "not found")
        try:
            n = int(self.headers.get("Content-Length") or 0)
            body = self.rfile.read(min(n, 4096)).decode("utf-8", "replace")
        except Exception:
            body = ""
        # 只接受白名单子命令，避免被拿来当任意 shell 用
        head = body.strip().split()[0] if body.strip() else ""
        if head == "camctl":
            body = body.strip()[6:].strip()
            head = body.split()[0] if body else ""
        allow = {"status", "config", "log", "snap", "url", "update-app", "plugin",
                 "obs", "doctor", "help", "?", "-h", "--help"}
        if head not in allow:
            # head 来自请求体，是可被外部控制的字符串：回显前先做 HTML 转义，
            # 万一将来把 Content-Type 改成 text/html 也不会变成反射型 XSS
            return self._send(400, "不支持的命令：%s\n（白名单：%s）"
                              % (html.escape(head), " ".join(sorted(allow))))
        return self._send(200, run_line(body))


def cmd_web(args):
    global WEB_PORT
    WEB_PORT = args.port
    try:
        srv = ThreadingHTTPServer(("127.0.0.1", WEB_PORT), WebHandler)
    except OSError as e:
        print(err("端口 %d 起不来：%s" % (WEB_PORT, e)))
        return 1
    print(ok("网页控制端已启动 ") + bold("http://127.0.0.1:%d" % WEB_PORT))
    print(dim("  只监听本机；Termux 里 Ctrl+C 停。APP 状态：%s" % base()))
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print()
        print(dim("已停止。"))
    finally:
        srv.server_close()
    return 0


def main():
    global APP_PORT
    argv = sys.argv[1:]
    if argv and argv[0] in ("-P", "--port") and len(argv) > 1:
        APP_PORT = int(argv[1])
        argv = argv[2:]
    if argv and argv[0] in ("help", "?", "-h", "--help"):
        print(CMD_HELP)
        return 0
    p = build_parser()
    ns = p.parse_args(argv)
    if not hasattr(ns, "fn"):
        print(CMD_HELP)
        return 0
    if getattr(ns, "port", None) and getattr(ns, "fn", None) is not cmd_web and ns.cmd == "config":
        APP_PORT = int(ns.port)
    try:
        return ns.fn(ns)
    except KeyboardInterrupt:
        print()
        return 130


if __name__ == "__main__":
    sys.exit(main())
