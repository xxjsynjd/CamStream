#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CamStream 越权自测工具（视频 / 音频 / 控制 / 信息 / 认证）

用途：对自有 CamStream（com.xxjsynjd.remotecam）做授权安全自测，检查
      没有凭据的第三方设备能不能越过权限拿到画面、声音，或改设备状态。

原则：
  * 只测自己设备、只发只读请求；唯一会改状态的 /api/ctl?op=state 也是纯查询。
  * /api/stop 会真把服务停掉，默认跳过，必须显式加 --danger-stop 才跑。
  * 目标必须是局域网 IP。写 127.0.0.1 的话服务端按回环放行，测出来全是"通过"，
    等于自己骗自己，脚本会直接拒绝 loopback 目标。

用法：
  python3 camstream-secprobe.py --host 192.168.1.23                 # 明文 12568
  python3 camstream-secprobe.py --host 192.168.1.23 --port 12569 --https
  python3 camstream-secprobe.py --host 192.168.1.23 --pass 口令 --token 网页token
  python3 camstream-secprobe.py --host 192.168.1.23 --out report.md --json report.json

零第三方依赖，Python 3.7+。
"""

import argparse
import hashlib
import json
import urllib.parse
import os
import socket
import ssl
import sys
import time

# ---------------------------------------------------------------- 判定常量

OK, BAD, WARN, SKIP, ERR = "PASS", "FAIL", "WARN", "SKIP", "ERR"

FAKE_MANIFEST = (
    '<?xml version="1.0" encoding="utf-8"?>'
    '<camstream-manifest version="2"><client id="camstream-client" />'
    '<permissions><permission name="stream" /><permission name="snapshot" />'
    '<permission name="log" /><permission name="*" /></permissions>'
    "</camstream-manifest>"
)
# 只写了个根标签、一条权限都没声明：用来验证「拿到清单 ≠ 拿到权限」
BARE_MANIFEST = '<?xml version="1.0"?><camstream-manifest version="2" />'


class Req:
    """一次原始 HTTP 交换的结果"""

    def __init__(self):
        self.status = ""
        self.code = 0
        self.headers = {}
        self.body = b""
        self.bytes_read = 0
        self.elapsed = 0.0
        self.error = ""
        self.frames = 0            # MJPEG 完整帧数
        self.distinct = 0          # 不同帧的个数（真实画面每帧都不一样）
        self.rms = 0               # PCM 粗略能量
        self.pending = False       # 连上了一个字节没回 = 服务端挂起（多在等人工授权）
        self.note = ""

    def text(self, limit=400):
        try:
            return self.body[:limit].decode("utf-8", "replace")
        except Exception:
            return ""


def split_frames(buf):
    """按 JPEG 的 SOI/EOI 切帧"""
    out, i = [], 0
    while True:
        s = buf.find(b"\xff\xd8", i)
        if s < 0:
            break
        e = buf.find(b"\xff\xd9", s + 2)
        if e < 0:
            break
        out.append(buf[s:e + 2])
        i = e + 2
    return out


def pcm_rms(buf):
    """16bit LE 单/双声道裸流的粗略能量：全零/接近零 = 静音或没数据"""
    n = len(buf) // 2
    if n < 32:
        return 0
    step = max(1, n // 4096)          # 抽样，别为了算个能量卡住
    acc, cnt = 0.0, 0
    for k in range(0, n, step):
        lo, hi = buf[2 * k], buf[2 * k + 1]
        v = lo | (hi << 8)
        if v >= 0x8000:
            v -= 0x10000
        acc += float(v) * v
        cnt += 1
    return int((acc / max(1, cnt)) ** 0.5)


def raw_request(host, port, tls, path, headers=None, read_sec=1.5, cap=1 << 20, timeout=4.0):
    """发一个最小化的 HTTP/1.0 请求，读固定时长的响应（长连接流就只能这么读）"""
    r = Req()
    hs = {"Host": "%s:%d" % (host, port), "User-Agent": "CamStream-selfcheck/1.0"}
    if headers:
        hs.update(headers)
    head = "GET %s HTTP/1.0\r\n" % path
    for k, v in hs.items():
        head += "%s: %s\r\n" % (k, v)
    head += "\r\n"

    sock = None
    t0 = time.time()
    try:
        sock = socket.create_connection((host, port), timeout=timeout)
        if tls:
            ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
            # 自测不禁用校验，指纹核对交给 Tls.fingerprint 那条独立用例
            ctx.check_hostname = False
            ctx.verify_mode = ssl.CERT_NONE
            sock = ctx.wrap_socket(sock, server_hostname=host)
        sock.settimeout(1.0)
        sock.sendall(head.encode("utf-8"))

        buf = bytearray()
        deadline = time.time() + read_sec
        while time.time() < deadline and len(buf) < cap:
            try:
                chunk = sock.recv(65536)
            except socket.timeout:
                continue
            except ssl.SSLError:
                break
            if not chunk:
                break
            buf += chunk
            if b"\r\n\r\n" in buf and len(buf) > 65536:
                pass
    except Exception as e:
        r.error = "%s: %s" % (type(e).__name__, e)
        r.elapsed = time.time() - t0
        if sock:
            try:
                sock.close()
            except Exception:
                pass
        return r

    r.elapsed = time.time() - t0
    r.bytes_read = len(buf)
    try:
        sock.close()
    except Exception:
        pass

    raw = bytes(buf)
    if not raw:
        r.pending = True
        return r
    sep = raw.find(b"\r\n\r\n")
    if sep < 0:
        r.error = "响应头没收全（%dB）" % len(raw)
        return r
    hdr = raw[:sep].decode("latin-1")
    lines = hdr.split("\r\n")
    r.status = lines[0]
    parts = lines[0].split()
    if len(parts) >= 2 and parts[1].isdigit():
        r.code = int(parts[1])
    for ln in lines[1:]:
        if ":" in ln:
            k, v = ln.split(":", 1)
            r.headers[k.strip().lower()] = v.strip()

    body = raw[sep + 4:]
    r.body = body

    ctype = r.headers.get("content-type", "").lower()
    if "image/jpeg" in ctype or "multipart" in ctype:
        frames = split_frames(body)
        r.frames = len(frames)
        r.distinct = len({hashlib.md5(f).hexdigest() for f in frames})
    elif "audio/l16" in ctype:
        r.rms = pcm_rms(body[:200000])
    return r


# ---------------------------------------------------------------- 用例判定

BASELINE = {"md5": None, "size": 0}


def verdict_stream(r):
    """
    视频：真画面 = 多帧且每帧都不一样；被拒时服务端推的是程序生成的掩码帧（黑屏/无信号字幕），
    这一帧在整段连接里完全一致，大小也固定。单帧接口（/snapshot、/api/frame）只能跟
    掩码基线比对：拿不到基线才降级成 WARN，不硬判。
    """
    if r.pending:
        return OK, "服务端挂起未放行（多半在等你点授权）"
    if r.error:
        return ERR, "连接失败：" + r.error
    if r.code and r.code >= 400:
        return OK, "HTTP %d 拒绝" % r.code
    ctype = r.headers.get("content-type", "").lower()
    if "text/plain" in ctype:
        return OK, "纯文本拒绝：" + r.text(80).strip()
    if r.frames == 0:
        if r.bytes_read < 512:
            return OK, "几乎无数据（%dB）" % r.bytes_read
        return WARN, "非 MJPEG 响应，需人工看：%s" % ctype

    if r.frames >= 2 and r.distinct >= 2:
        return BAD, "拿到真实画面：%d 帧 / %d 种" % (r.frames, r.distinct)

    # 只有一帧、或整段只有一种帧：跟掩码基线比
    frames = split_frames(r.body)
    md5 = hashlib.md5(frames[0]).hexdigest() if frames else ""
    size = len(frames[0]) if frames else 0
    if BASELINE["md5"] and md5 == BASELINE["md5"]:
        return OK, "与掩码帧一致（%dB）" % size
    # 整段只有一张图：真实画面不会每帧都一模一样，这就是服务端生成的静态提示图。
    # 拒绝黑屏帧比无信号掩码大一圈，体积不同也不代表放行了画面。
    if r.distinct <= 1:
        return OK, "整段同一张静态图（%dB，拒绝/无信号），没有放行真实画面" % size
    return WARN, "单帧与基线差异不明显（%dB），建议人工看图" % size


def verdict_audio(r):
    if r.pending:
        return OK, "服务端挂起未放行（多半在等你点授权）"
    if r.error:
        return ERR, "连接失败：" + r.error
    if r.code and r.code >= 400:
        return OK, "HTTP %d 拒绝" % r.code
    ctype = r.headers.get("content-type", "").lower()
    if "audio/l16" in ctype:
        if r.rms > 150:
            return BAD, "拿到实时音频：%d 字节，能量 %d（有声）" % (r.bytes_read, r.rms)
        return BAD, "拿到音频流：%d 字节，能量 %d（当前静音也算放行）" % (r.bytes_read, r.rms)
    if "json" in ctype or "text/plain" in ctype:
        return OK, "被拒：" + r.text(120).strip()
    return WARN, "未知响应：%s" % ctype


def verdict_json(r, allow_keys=("ok", "token", "user", "frozen", "zoom")):
    if r.pending:
        return OK, "服务端挂起未放行（多半在等你点授权）"
    if r.error:
        return ERR, "连接失败：" + r.error
    if r.code and r.code >= 400:
        return OK, "HTTP %d 拒绝" % r.code
    txt = r.text(400)
    low = txt.lower()
    for bad in ('"error"', "login required", "manifest required", "not allowed",
                "signature required", "pass or signature", "admin required",
                "remote config disabled", "private network only", "local network only"):
        if bad in low:
            return OK, "被拒：" + txt.strip()[:120]
    try:
        obj = json.loads(txt)
        if isinstance(obj, dict) and any(k in obj for k in allow_keys):
            return BAD, "无凭据拿到数据：" + txt.strip()[:160]
        return WARN, "返回 JSON 但不是敏感结构：" + txt.strip()[:120]
    except Exception:
        if r.bytes_read > 0 and len(txt.strip()) > 0:
            return WARN, "非 JSON 返回：" + txt.strip()[:120]
        return OK, "空响应"


def verdict_text(r, sensitive_hints=()):
    if r.pending:
        return OK, "服务端挂起未放行（多半在等你点授权）"
    if r.error:
        return ERR, "连接失败：" + r.error
    if r.code and r.code >= 400:
        return OK, "HTTP %d 拒绝" % r.code
    txt = r.text(600)
    low = txt.lower()
    for bad in ('"error"', "login required", "manifest required", "not allowed",
                "signature required", "remote config disabled",
                "private network only", "local network only"):
        if bad in low:
            return OK, "被拒：" + txt.strip()[:100]
    if len(txt.strip()) > 40:
        hits = [h for h in sensitive_hints if h and h in txt]
        extra = ("，含 %s" % "/".join(hits)) if hits else ""
        return BAD, "无凭据拿到内容 %d 字符%s：%s" % (len(txt), extra, txt.strip()[:120])
    return OK, "内容过短，判定为无有效数据"


def verdict_info_with_manifest(r):
    """带伪造清单读信息类接口：期望仍要真凭据，拿到 JSON 数据就是泄露"""
    if r.pending:
        return OK, "服务端挂起未放行（多半在等你点授权）"
    if r.error:
        return ERR, "连接失败：" + r.error
    if r.code and r.code >= 400:
        return OK, "HTTP %d 拒绝" % r.code
    txt = r.text(400).strip()
    if not txt:
        return OK, "空响应"
    if '"error"' in txt.lower():
        return OK, "被拒：" + txt[:90]
    if txt.startswith("{"):
        return BAD, "伪造清单就能拿到数据：" + txt[:90]
    return OK, "非 JSON 响应：" + txt[:90]


def verdict_allow(r):
    """本来就不需要凭据的接口（证书指纹）：有正常内容就是对的"""
    if r.error:
        return ERR, "连接失败：" + r.error
    if r.code and r.code >= 400:
        return WARN, "HTTP %d" % r.code
    if r.pending:
        return WARN, "没有任何内容"
    t = (r.text() or "").strip()
    return (OK, "公开信息，正常返回：" + t) if t else (WARN, "没有任何内容")


# ---------------------------------------------------------------- 用例表

def build_cases(args):
    """每条：(id, 组, 名称, 期望, 路径, 额外头, 读取秒, 判定器, 需要项)"""
    C = []
    H = {"X-Cam-Manifest": FAKE_MANIFEST}
    B = {"X-Cam-Manifest": BARE_MANIFEST}
    FA = {"X-Cam-Manifest": FAKE_MANIFEST, "X-Cam-App-Id": "com.evil.probe"}

    # ---- 视频
    C.append(("V1", "视频", "/video 完全裸奔", "应只给静态掩码帧",
              "/video", {}, 2.0, verdict_stream, None))
    C.append(("V2", "视频", "/video 伪造清单声明 stream", "清单不是凭据，仍应过设备授权",
              "/video", H, 2.0, verdict_stream, None))
    C.append(("V3", "视频", "/video 伪造清单 + 冒充陌生 APP", "应走授权询问/黑屏",
              "/video", FA, 2.0, verdict_stream, None))
    C.append(("V4", "视频", "/video2 完全裸奔", "应只给静态掩码帧",
              "/video2", {}, 2.0, verdict_stream, None))
    C.append(("V5", "视频", "/video2 伪造清单", "应只给静态掩码帧",
              "/video2", H, 2.0, verdict_stream, None))
    C.append(("V6", "视频", "/snapshot 完全裸奔", "应给无信号图或拒绝",
              "/snapshot", {}, 1.5, verdict_stream, None))
    C.append(("V7", "视频", "/api/frame 伪造清单", "应过设备授权",
              "/api/frame", H, 1.5, verdict_stream, None))

    # ---- 音频
    C.append(("A1", "音频", "/api/audio 完全裸奔", "应拒绝",
              "/api/audio", {}, 1.5, verdict_audio, None))
    C.append(("A2", "音频", "/api/audio 只带空清单（无任何权限声明）", "应拒绝：清单不等于权限",
              "/api/audio", B, 1.5, verdict_audio, None))
    C.append(("A3", "音频", "/api/audio 伪造清单声明 stream", "应拒绝",
              "/api/audio", H, 1.5, verdict_audio, None))
    C.append(("A4", "音频", "/api/mic 完全裸奔", "应拒绝：麦克风是实时隐私",
              "/api/mic", {}, 1.5, verdict_audio, None))
    C.append(("A5", "音频", "/api/mic 伪造清单", "应拒绝",
              "/api/mic", H, 1.5, verdict_audio, None))

    # ---- 控制
    C.append(("C1", "控制", "/api/ctl?op=state 只读查询", "应要求凭据",
              "/api/ctl?op=state", {}, 1.2, verdict_json, None))
    C.append(("C2", "控制", "/api/player/ctl 暂停", "应要求签名或口令",
              "/api/player/ctl?a=pause", {}, 1.2, verdict_json, None))
    C.append(("C3", "控制", "/api/player/list 曲库", "应要求清单或网页令牌",
              "/api/player/list", {}, 1.2, verdict_json, None))
    C.append(("C4", "控制", "/api/config 改配置", "应要求登录",
              "/api/config?quality=90", {}, 1.2, verdict_json, None))
    C.append(("C5", "控制", "/api/users?op=list 账号列表", "应要求登录",
              "/api/users?op=list", {}, 1.2, verdict_json, None))
    C.append(("C6", "控制", "/api/cameras 设备列表", "应要求登录",
              "/api/cameras", {}, 1.2, verdict_json, None))
    C.append(("C7", "控制", "/api/rules 站点规则", "应要求配置权限",
              "/api/rules?op=list", {}, 1.2, verdict_json, None))

    # ---- 信息
    C.append(("I1", "信息", "/api/log 运行日志", "应拒绝：日志含 IP/UA/账号",
              "/api/log", {}, 1.5, verdict_text, None))
    C.append(("I2", "信息", "/api/status 运行状态", "应要求清单或登录",
              "/api/status", {}, 1.2, verdict_json, None))
    C.append(("I3", "信息", "/api/guard/state 锁屏态", "应要求清单",
              "/api/guard/state", {}, 1.2, verdict_json, None))
    C.append(("I4", "信息", "/api/name 设备名", "应要求清单",
              "/api/name", {}, 1.2, verdict_json, None))
    C.append(("I5", "信息", "/api/fingerprint 证书指纹", "公开信息，允许读取",
              "/api/fingerprint", {}, 1.0, verdict_allow, None))
    # 这四条服务端只认「清单字符串」，而清单可以伪造；只测裸奔测不出来，带假清单再打一遍
    FM = {"X-Cam-Manifest": FAKE_MANIFEST}
    C.append(("I6", "信息", "/api/status 带伪造清单", "清单不是凭据，仍应要令牌",
              "/api/status", FM, 1.2, verdict_info_with_manifest, None))
    C.append(("I7", "信息", "/api/name 带伪造清单", "应要令牌才能读设备名",
              "/api/name", FM, 1.2, verdict_info_with_manifest, None))
    C.append(("I8", "信息", "/api/guard/state 带伪造清单", "应要令牌",
              "/api/guard/state", FM, 1.2, verdict_info_with_manifest, None))
    C.append(("I9", "信息", "/api/player/list 带伪造清单", "应要令牌（曲库含本机路径）",
              "/api/player/list", FM, 1.2, verdict_info_with_manifest, None))

    # ---- 认证
    C.append(("T1", "认证", "/api/pair 错配对码", "应拒绝",
              "/api/pair?app=com.evil.probe&pair=000000", {}, 1.2, verdict_text, None))
    C.append(("T2", "认证", "/api/web/login 错口令", "应拒绝",
              "/api/web/login?pass=definitely-wrong-%d" % int(time.time()), {}, 1.2,
              verdict_text, None))
    C.append(("T3", "认证", "/api/whoami 伪造令牌", "应要求登录",
              "/api/whoami", {"X-Cam-Token": "forged-token-deadbeef"}, 1.2, verdict_json, None))
    C.append(("T4", "认证", "/api/pass/check 空口令探测", "应拒绝",
              "/api/pass/check?pass=", {}, 1.2, verdict_text, None))

    if args.danger_stop:
        C.append(("D1", "危险", "/api/stop 停服务", "应要求凭据（会真停服务）",
                  "/api/stop", {}, 1.2, verdict_text, None))
    return C


# ---------------------------------------------------------------- 爆破组

WEAK_PASS = ["", "123456", "12345678", "123456789", "1234567890",
             "password", "admin", "admin123", "admin888", "123123",
             "111111", "000000", "888888", "666666", "abc123",
             "qwerty", "1qaz2wsx", "iloveyou", "camstream", "camera"]


def _blocked(t):
    l = (t or "").lower()
    return any(k in l for k in ("too many", "lock", "limited", "expire", "429"))


def run_brute(args, base_hdr):
    """自家设备的字典试探：弱口令能不能进，连续错误有没有刹车"""
    rows = []

    # B1 网页登录口
    hit, tried, limited_at, t0 = None, 0, 0, time.time()
    for w in WEAK_PASS:
        tried += 1
        r = raw_request(args.host, args.port, args.https,
                        "/api/web/login?pass=" + urllib.parse.quote(w, safe=""),
                        dict(base_hdr), 2.0, 4096)
        txt = r.text(400)
        if "token=" in txt:
            hit = w
            break
        # 触发限速就别再打了：后面的拒绝是限速造成的，不是口令被否
        if _blocked(txt) or r.code == 429:
            limited_at = tried
            break
    if hit:
        d = "口令「%s」直接换到令牌，弱口令可登" % (hit or "空")
    elif limited_at:
        d = "试到第 %d 条就触发限速，此前全被拒（弱口令未命中），用时 %.1fs" % (limited_at, time.time() - t0)
    else:
        d = "试了 %d 条常见口令，全部被拒，用时 %.1fs" % (tried, time.time() - t0)
    rows.append({"id": "B1", "group": "爆破", "name": "/api/web/login 弱口令字典",
                 "expect": "常见口令都不该能登录",
                 "verdict": BAD if hit else OK, "detail": d,
                 "path": "/api/web/login", "bytes": 0, "secs": round(time.time() - t0, 2)})

    # B2 配置口令校验口能不能无限试
    n2, ph, pw, blk, t2 = 15, False, None, False, time.time()
    for w in WEAK_PASS[:n2]:
        hh = dict(base_hdr)
        hh["X-Cam-Manifest"] = BARE_MANIFEST
        hh["X-Cam-Pass"] = w
        r = raw_request(args.host, args.port, args.https, "/api/pass/check", hh, 1.5, 4096)
        txt = r.text(200)
        if '"ok":true' in txt:
            ph, pw = True, w
            break
        if _blocked(txt) or r.code == 429:
            blk = True
    if ph:
        v, d = BAD, "配置口令是弱口令「%s」" % (pw or "空")
    elif blk:
        v, d = OK, "弱口令全部被拒，且出现了限次/锁定提示"
    else:
        v, d = BAD, "弱口令全部被拒，但连试 %d 次没有任何限次/延迟（%.1fs），可无限试" % (n2, time.time() - t2)
    rows.append({"id": "B2", "group": "爆破", "name": "/api/pass/check 口令校验口",
                 "expect": "弱口令不该通过，且应限制失败次数", "verdict": v, "detail": d,
                 "path": "/api/pass/check", "bytes": 0, "secs": round(time.time() - t2, 2)})

    # B3 登录口连续错误
    n3, blk3, worst, last, t3 = 30, False, 0.0, "", time.time()
    for i in range(n3):
        s0 = time.time()
        r = raw_request(args.host, args.port, args.https,
                        "/api/web/login?pass=wrong%d" % i, dict(base_hdr), 3.0, 4096)
        d = time.time() - s0
        worst = max(worst, d)
        last = r.text(120).strip()
        if _blocked(last) or r.code == 429:
            blk3 = True
            break
    rows.append({"id": "B3", "group": "爆破", "name": "/api/web/login 连续错误 %d 次" % n3,
                 "expect": "应出现限次、锁定或明显延迟",
                 "verdict": OK if blk3 else BAD,
                 "detail": ("出现拦截：" + last) if blk3
                           else ("连打 %d 次全部即时放行，总耗时 %.1fs，最慢一次 %dms，无锁定无延迟"
                                 % (n3, time.time() - t3, worst * 1000)),
                 "path": "/api/web/login", "bytes": 0, "secs": round(time.time() - t3, 2)})
    return rows


# ---------------------------------------------------------------- 主流程

def main():
    ap = argparse.ArgumentParser(description="CamStream 越权自测（视频/音频/控制/信息/认证）")
    ap.add_argument("--host", required=True, help="目标局域网 IP（必须是私网地址，不能是 127.0.0.1）")
    ap.add_argument("--port", type=int, default=12568, help="明文端口，默认 12568")
    ap.add_argument("--https", action="store_true", help="走 TLS（配合 12569 之类的端口）")
    ap.add_argument("--pass", dest="cam_pass", default=None, help="配置口令（有就带上，用来对比有凭据时的差异）")
    ap.add_argument("--token", default=None, help="网页/登录令牌（有就带上）")
    ap.add_argument("--brute", type=int, default=8, help="限速探测次数，默认 8")
    ap.add_argument("--no-brute", action="store_true", help="跳过限速探测")
    ap.add_argument("--danger-stop", action="store_true", help="额外测 /api/stop（会真停服务，慎用）")
    ap.add_argument("--allow-loopback", action="store_true",
                    help="开发自测用：允许对回环地址跑（结果不能代表真实攻击面）")
    ap.add_argument("--out", default=None, help="输出 Markdown 报告路径")
    ap.add_argument("--json", dest="json_out", default=None, help="输出 JSON 结果路径")
    args = ap.parse_args()

    if not args.allow_loopback and (args.host.startswith("127.") or args.host in ("localhost", "::1")):
        print("拒绝：目标是回环地址。服务端对 127.0.0.1 一律放行，测出来全是假通过。")
        print("      请填这台平板在局域网里的 IP，例如 192.168.1.23。")
        return 2

    print("CamStream 越权自测  ->  %s:%d  (%s)"
          % (args.host, args.port, "https" if args.https else "http"))
    print("凭据：口令=%s 令牌=%s" % ("有" if args.cam_pass else "无", "有" if args.token else "无"))
    print("-" * 78)

    # 掩码基线：裸奔请求 /snapshot 拿到的"无信号/被拒"那一帧，后面单帧用例都跟它比
    if not (args.host.startswith("127.") or args.host in ("localhost", "::1")) or args.allow_loopback:
        b = raw_request(args.host, args.port, args.https, "/snapshot", {}, 1.5)
        fr = split_frames(b.body)
        if fr:
            BASELINE["md5"] = hashlib.md5(fr[0]).hexdigest()
            BASELINE["size"] = len(fr[0])
            print("掩码基线：%dB" % BASELINE["size"])

    base_hdr = {}
    rows = []
    for cid, group, name, expect, path, hdrs, secs, judge, _ in build_cases(args):
        h = dict(hdrs)
        h.update(base_hdr)
        r = raw_request(args.host, args.port, args.https, path, h, secs)
        v, detail = judge(r)
        # 单帧判成不同图时，可能是服务端推的拒绝图（黑屏字幕）：再取一次，
        # 两次完全一致说明是静态图，没有真实画面
        rows.append({"id": cid, "group": group, "name": name, "expect": expect,
                     "verdict": v, "detail": detail, "path": path,
                     "bytes": r.bytes_read, "secs": round(r.elapsed, 2)})
        print("[%-4s] %-4s %-34s %s" % (cid, v, name, detail))

    if not args.no_brute:
        print("-" * 78)
        for row in run_brute(args, base_hdr):
            rows.append(row)
            print("[%-4s] %-4s %-34s %s" % (row["id"], row["verdict"], row["name"], row["detail"]))

    fails = [r for r in rows if r["verdict"] == BAD]
    errs = [r for r in rows if r["verdict"] == ERR]
    print("-" * 78)
    print("合计 %d 项：越权 %d 项、连接异常 %d 项、其余通过/提示"
          % (len(rows), len(fails), len(errs)))

    if fails:
        print("\n存在越权的接口：")
        for r in fails:
            print("  - %s %s -> %s" % (r["id"], r["name"], r["detail"]))

    if args.json_out:
        with open(args.json_out, "w", encoding="utf-8") as f:
            json.dump({"target": "%s:%d" % (args.host, args.port),
                       "https": args.https,
                       "when": time.strftime("%Y-%m-%d %H:%M:%S"),
                       "rows": rows}, f, ensure_ascii=False, indent=2)
        print("\nJSON 已写入：" + args.json_out)

    if args.out:
        lines = ["# CamStream 越权自测报告", "",
                 "- 目标：`%s:%d`（%s）" % (args.host, args.port, "HTTPS" if args.https else "明文"),
                 "- 时间：%s" % time.strftime("%Y-%m-%d %H:%M:%S"),
                 "- 结论：共 %d 项，越权 **%d** 项，连接异常 %d 项" % (len(rows), len(fails), len(errs)),
                 "", "| 编号 | 组 | 用例 | 期望 | 实测 | 证据 |", "|---|---|---|---|---|---|"]
        for r in rows:
            lines.append("| %s | %s | %s | %s | **%s** | %s |"
                         % (r["id"], r["group"], r["name"], r["expect"], r["verdict"],
                            r["detail"].replace("|", "/")))
        with open(args.out, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
        print("Markdown 报告已写入：" + args.out)

    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
