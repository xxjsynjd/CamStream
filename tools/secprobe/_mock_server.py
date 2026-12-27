#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
自测工具的对照服务器（只用于验证 camstream-secprobe.py 的判定逻辑，别拿去测真机）。

  python3 _mock_server.py weak 12568   # 全部越权：模拟"没做鉴权"的服务端
  python3 _mock_server.py hard 12568   # 全部拒绝：模拟"加固到位"的服务端

两种模式跑同一套探测，结论必须一个是"到处越权"、一个是"全通过"，
如果不一致，说明探测脚本自己的判定有问题，得先修脚本。
"""

import time
import urllib.parse
import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODE = "weak"
MJPEG = "multipart/x-mixed-replace; boundary=frame"


def fake_jpeg(n, fill):
    return b"\xff\xd8" + (fill * n) + b"\xff\xd9"


MASK = fake_jpeg(900, b"M")          # 掩码帧：固定不变
LOGIN_FAIL = {}
ORACLE_FAIL = {}
DENY_IMG = fake_jpeg(30000, b"D")    # 拒绝帧：黑屏字幕，静态、明显比掩码大
PCM_LOUD = b"".join(int(6000).to_bytes(2, "little", signed=True) for _ in range(40000))
PCM_SILENT = b"\x00\x00" * 40000


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"

    def log_message(self, *a):
        pass

    def _send(self, code, ctype, body):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _err(self, msg):
        self._send(200, "application/json; charset=utf-8",
                   json.dumps({"error": msg}).encode())

    def do_GET(self):
        p = self.path.split("?")[0]
        weak = (MODE == "weak")

        if MODE == "deny2":
            # 多帧但每帧都一样的拒绝图（真机 /video 的表现）
            if p in ("/video", "/video2"):
                return self._stream_deny()
            if p == "/snapshot":
                return self._send(200, "image/jpeg", MASK)
            if p == "/api/frame":
                return self._send(200, "image/jpeg", DENY_IMG)
            if p in ("/api/audio", "/api/mic"):
                return self._err("manifest required")
            if p == "/api/fingerprint":
                return self._send(200, "text/plain", b"AB:CD:EF:01")
            return self._err("pass or signature required")

        if MODE == "deny":
            # 拒绝图模式：/video2 与 /api/frame 推的是黑屏字幕拒绝帧（静态、比掩码大）
            if p in ("/video2", "/api/frame"):
                return self._send(200, "image/jpeg", DENY_IMG)
            if p in ("/video", "/snapshot"):
                return self._send(200, "image/jpeg", MASK)
            if p in ("/api/audio", "/api/mic"):
                return self._err("manifest required")
            if p == "/api/fingerprint":
                return self._send(200, "text/plain", b"AB:CD:EF:01")
            return self._err("pass or signature required")

        if p in ("/video", "/video2"):
            if not weak:
                return self._stream_static()
            # 带清单 = 走设备授权：模拟服务端挂起等用户点授权（一个字都不回）
            if self.headers.get("X-Cam-Manifest"):
                try:
                    import time as _t
                    _t.sleep(8)
                except Exception:
                    pass
                return
            return self._stream_live()

        if p in ("/snapshot", "/shot.jpg", "/snapshot2", "/api/frame"):
            if not weak:
                return self._send(200, "image/jpeg", MASK)
            return self._send(200, "image/jpeg", fake_jpeg(7000, b"R"))

        if p in ("/api/audio", "/api/mic"):
            if not weak:
                return self._err("manifest required")
            body = PCM_LOUD if weak else PCM_SILENT
            self.send_response(200)
            self.send_header("Content-Type", "audio/L16;rate=48000;channels=2")
            self.end_headers()
            try:
                self.wfile.write(body)
            except Exception:
                pass
            return

        if p in ("/api/status", "/api/name", "/api/guard/state", "/api/player/list"):
            # weak：只认清单字符串，带假清单就给数据；hard：要令牌
            if MODE == "hard" or not self.headers.get("X-Cam-Manifest"):
                return self._err("manifest required")
            if p == "/api/status":
                return self._send(200, "application/json; charset=utf-8",
                                  b'{"running":true,"name":"CamStream","pass":true,"width":1920,"height":1080}')
            if p == "/api/name":
                return self._send(200, "application/json; charset=utf-8", b'{"name":"CamStream"}')
            if p == "/api/guard/state":
                return self._send(200, "application/json; charset=utf-8", b'{"locked":false}')
            return self._send(200, "application/json; charset=utf-8",
                              b'{"ok":true,"dir":"/sdcard/Music","count":3,"idx":0}')

        if p == "/api/web/login":
            q = urllib.parse.parse_qs(self.path.split("?", 1)[1] if "?" in self.path else "")
            w = (q.get("pass") or [""])[0]
            if MODE != "hard" and w == "camstream":
                return self._send(200, "text/plain; charset=utf-8", b"token=deadbeef\n")
            ip = self.client_address[0]
            LOGIN_FAIL[ip] = LOGIN_FAIL.get(ip, 0) + 1
            if MODE == "hard" and LOGIN_FAIL[ip] > 5:
                return self._send(429, "text/plain; charset=utf-8", b"too many attempts\n")
            return self._send(200, "text/plain; charset=utf-8", b"bad pass\n")

        if p == "/api/pass/check":
            ip = self.client_address[0]
            ORACLE_FAIL[ip] = ORACLE_FAIL.get(ip, 0) + 1
            if MODE == "hard" and ORACLE_FAIL[ip] > 5:
                return self._send(429, "text/plain; charset=utf-8", b"too many attempts\n")
            return self._send(200, "application/json; charset=utf-8", b'{"ok":false}')

        if p == "/api/ctl":
            if not weak:
                return self._err("signature required")
            return self._send(200, "application/json; charset=utf-8",
                              b'{"frozen":false,"zoom":1.0,"max":8.0,"recording":false,"file":""}')

        if p in ("/api/player/ctl", "/api/player/list", "/api/config",
                 "/api/users", "/api/cameras", "/api/rules", "/api/status",
                 "/api/guard/state", "/api/name", "/api/stop"):
            if weak:
                return self._send(200, "application/json; charset=utf-8",
                                  b'{"ok":true,"list":[{"name":"admin"}]}')
            return self._err("login required")

        if p in ("/api/log", "/api/log/stream", "/api/log/sse"):
            if weak:
                leak = ("日志文件：/sdcard/CamStream/camstream.log\n\n"
                        "2026-12-27 10:00:01 新客户端请求取流：192.168.1.9/OBS，等用户确认\n"
                        "2026-12-27 10:00:05 登录失败：admin 来自 192.168.1.9\n"
                        "2026-12-27 10:00:09 配对被拒（配对码错误/失效）：000000\n")
                return self._send(200, "text/plain; charset=utf-8", leak.encode())
            return self._err("manifest required")

        if p == "/api/fingerprint":
            return self._send(200, "text/plain", b"AB:CD:EF:01\n")

        if p in ("/api/pair", "/api/web/login", "/api/pass/check", "/api/whoami"):
            return self._err("pair code required or expired")

        return self._send(404, "text/plain", b"not found")

    def _stream_live(self):
        self.send_response(200)
        self.send_header("Content-Type", MJPEG)
        self.end_headers()
        try:
            for i in range(6):
                frame = fake_jpeg(6000 + i * 700, bytes([65 + i]))
                self.wfile.write(b"--frame\r\nContent-Type: image/jpeg\r\n\r\n" + frame + b"\r\n")
                self.wfile.flush()
        except Exception:
            pass

    def _stream_deny(self):
        """像服务端 streamDenied：每秒推一帧同样的拒绝黑屏帧"""
        self.send_response(200)
        self.send_header("Content-Type", MJPEG)
        self.end_headers()
        try:
            for _ in range(3):
                self.wfile.write(b"--frame\r\nContent-Type: image/jpeg\r\n\r\n" + DENY_IMG + b"\r\n")
                self.wfile.flush()
                time.sleep(0.5)
        except Exception:
            pass

    def _stream_static(self):
        self.send_response(200)
        self.send_header("Content-Type", MJPEG)
        self.end_headers()
        try:
            for _ in range(6):
                self.wfile.write(b"--frame\r\nContent-Type: image/jpeg\r\n\r\n" + MASK + b"\r\n")
                self.wfile.flush()
        except Exception:
            pass


def main():
    global MODE
    MODE = sys.argv[1] if len(sys.argv) > 1 else "weak"
    port = int(sys.argv[2]) if len(sys.argv) > 2 else 12568
    srv = ThreadingHTTPServer(("127.0.0.1", port), H)
    print("mock(%s) on 127.0.0.1:%d" % (MODE, port))
    srv.serve_forever()


if __name__ == "__main__":
    main()
