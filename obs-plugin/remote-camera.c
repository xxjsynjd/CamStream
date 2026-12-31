/*
 * remote-camera —— 网络摄像头接收源
 *
 * 手机（或其他设备）当服务端推 JPEG 帧，本机 OBS 当客户端拉流、解码、送帧。
 * 支持两种取流方式：
 *
 *   1) MJPEG over HTTP：http://<ip>:<port>/video
 *      —— 兼容 IP Webcam（Android）、motion、mjpg-streamer 等一切吐
 *      multipart/x-mixed-replace 的服务端，也兼容直接吐单张 JPEG 的接口。
 *
 *   2) 裸 TCP 长度前缀：tcp://<ip>:<port>
 *      —— 每帧格式 [4 字节大端长度][JPEG 数据]，适合自写服务端。
 *
 * 解码后统一按 BGRA 送进 OBS（Termux 这套 EGL 上 I420 三平面纹理建不出来）。
 *
 * 作者 / Author：沈诗淳（xxjsynjd） <https://github.com/xxjsynjd>
 * 主页 / 跨平台 ID：信息技术疑难解答 · 项目：CamStream / LanCast / OBS-Studio-For-Termux
 */

#include <sys/stat.h>
#include <time.h>
#include <stdlib.h>
#ifdef _WIN32
#include <direct.h>
#endif	/* Windows 下 util/platform.h 需要先有 struct stat */

#include <obs-module.h>
#include <util/platform.h>
#include <util/bmem.h>
/* 不用 util/threading.h：它依赖 MSVC 内建原子函数，mingw 编不过；
   本项目只用 pthread 的原语，直接用系统头即可 */
#include <pthread.h>
#include <graphics/graphics.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <setjmp.h>
#include <jpeglib.h>

/* 配对自证：X-App-Id / X-App-Sig（HMAC-SHA256），实现在 rc_auth.inc */
#include "rc_auth.inc"

/* ---------------- 跨平台 socket shim ---------------- */

#ifdef _WIN32
#  include <winsock2.h>
#  include <ws2tcpip.h>
typedef SOCKET rc_sock_t;
typedef int rc_ssize_t;
#  define RC_CLOSE(fd) closesocket(fd)
#  define RC_INVALID_SOCK INVALID_SOCKET
#  define RC_SEND_FLAGS 0
#  define RC_EINPROGRESS WSAEWOULDBLOCK
#  define RC_EWOULDBLOCK WSAEWOULDBLOCK
#  define RC_LASTERR() WSAGetLastError()
#else
#  include <unistd.h>
#  include <errno.h>
#  include <fcntl.h>
#  include <netdb.h>
#  include <sys/socket.h>
#  include <sys/types.h>
#  include <sys/select.h>
#  include <netinet/in.h>
#  include <netinet/tcp.h>
#  include <arpa/inet.h>
typedef int rc_sock_t;
typedef ssize_t rc_ssize_t;
#  define RC_CLOSE(fd) close(fd)
#  define RC_INVALID_SOCK (-1)
#  ifdef __APPLE__
#    define RC_SEND_FLAGS 0
#  else
#    define RC_SEND_FLAGS MSG_NOSIGNAL
#  endif
#  define RC_EINPROGRESS EINPROGRESS
#  define RC_EWOULDBLOCK EWOULDBLOCK
#  define RC_LASTERR() errno
#endif

static int rc_set_nonblock(rc_sock_t fd, bool on)
{
#ifdef _WIN32
	u_long arg = on ? 1 : 0;
	return ioctlsocket(fd, FIONBIO, &arg) == 0 ? 0 : -1;
#else
	int flags = fcntl(fd, F_GETFL, 0);
	if (flags < 0)
		return -1;
	flags = on ? (flags | O_NONBLOCK) : (flags & ~O_NONBLOCK);
	return fcntl(fd, F_SETFL, flags);
#endif
}

/* 接收超时，秒 */
static void rc_set_recv_timeout(rc_sock_t fd, int sec)
{
#ifdef _WIN32
	DWORD ms = (DWORD)sec * 1000;
	setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, (const char *)&ms, sizeof(ms));
#else
	struct timeval tv = {sec, 0};
	setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
#endif
}

/* 老版本 libobs（<28）没有 OBS_TEXT_INFO，退回普通说明文本 */
#ifndef LIBOBS_API_MAJOR_VER
#  define LIBOBS_API_MAJOR_VER 0
#endif
#if LIBOBS_API_MAJOR_VER < 28
#  define OBS_TEXT_INFO OBS_TEXT_DEFAULT
#endif

/* 语言判定（定义在文件后段，这里先声明，供属性面板提前调用） */
/* TLS 客户端（mbedTLS + 证书指纹 pinning），依赖上面的 socket shim */
#include "rc_tls.inc"

static const char *rc_tr(const char *zh);
static const char *rc_pass_header(void);
static const char *rc_tok_header(void);
static const char *rc_web_tok_header(void);
static void rc_tok_clear(void);
static void rc_ensure_login(const char *host, int port, bool tls);

#define RC_ID "remote_camera_source"
#define RC_MAX_BUF (8 * 1024 * 1024)

struct rc_data {
	obs_source_t *source;
	pthread_t thread;
	bool thread_valid;
	volatile bool running;
	pthread_mutex_t lock;

	char url[512];
	char audio_url[512];   /* 音频单独地址；空=跟视频同主机端口 */
	char pair_code[32];    /* 配对码（临时，用于 rc_pairui 的按钮重配） */
	char cfg_pass[128];    /* 旧版口令（留着兼容老场景，但已不再参与鉴权） */
	char cfg_user[64];     /* 服务端账号：登录后才能改配置 / 取设备列表 */
	char cfg_pwd[160];     /* 服务端密码 */
	bool log_err_only;
	int scale_denom;
	int timeout_s;

	uint32_t width;
	uint32_t height;

	uint64_t frames;
	uint64_t bytes;
	uint64_t frames_bad;

	/* 服务端日志转发：本插件主动连 /api/log/stream，把每行打到 OBS 日志 + 终端 */
	pthread_t log_thread;
	bool log_thread_valid;

	/* 常驻线程控制：线程只在 create/destroy 建/收，UI 线程永不 join */
	volatile bool active;      /* 是否需要拉流（activate/deactivate 控制） */
	volatile bool log_wanted;  /* 是否需要日志转发 */
	uint32_t gen;              /* url 变更代数，线程据此重连 */

	/* 正在阻塞中的 socket：销毁时 shutdown 打断 recv */
	pthread_mutex_t sock_lock;
	rc_sock_t cur_fd;
	rc_sock_t cur_log_fd;
	rc_sock_t cur_audio_fd;

	pthread_t audio_thread;
	bool audio_thread_valid;
	volatile bool audio_on;
	volatile double audio_gain;

	/* 引用计数：源销毁后线程可能还在收尾（getaddrinfo/select 里），
	   用计数保证 ctx 不会在它们手里被释放，同时销毁路径不必 join 等它们。 */
	pthread_mutex_t ref_lock;
	int refs;
	volatile bool doomed;
	volatile uint64_t out_frames;

	/* 复用缓冲：每帧 malloc/free 1.5MB RGB + 2MB 帧只会把 CPU 送进墙里 */
	uint8_t *rgb_buf;
	size_t rgb_cap;
	uint8_t *rgb_rot;      /* 方向旋转用的第二块缓冲 */
	size_t rgb_rot_cap;
	volatile int local_rot; /* 插件本地顺时针旋转角度 0/90/180/270，由 cfg_rot 决定 */
	uint8_t *rgb_fit;      /* 按画布适配用的第三块缓冲 */
	size_t rgb_fit_cap;
	int fit_mode;          /* 0 = 等比留黑，1 = 铺满裁切 */
	volatile int srv_mode_yuv; /* 服务端采集模式是 yuv：像素已在服务端转过，插件不要再转 */
	struct obs_source_frame frame;
	uint32_t frame_w, frame_h;

	/* 解码耗时统计 */
	uint64_t dec_ns;
	uint64_t dec_cnt;
};

/* ---------------- JPEG 解码 ---------------- */

/* cfg_rot（服务端：画面方向）→ 插件本地顺时针旋转角度。
 *
 * 为什么不再直接吃 JPEG 里的 EXIF：服务端（Camera2 HAL 的 JPEG_ORIENTATION）
 * 通常已经把像素按用户选的角度转正了，却还会在 EXIF 里留一个方向标记。
 * 插件早前照着 EXIF 再转一次，等于多转 90°，画面横躺；而真正改
 * 「服务端：画面方向」时 EXIF 标记并不跟着变，于是「怎么选都一个样」。
 * 现在只按用户选项转：auto/空 = 不转（信任服务端像素）。 */
static int rc_cfg_rot_deg(const char *s)
{
	if (!s || !*s || strcmp(s, "auto") == 0)
		return 0;
	int v = atoi(s);
	v = ((v % 360) + 360) % 360;
	if (v == 90 || v == 180 || v == 270)
		return v;
	return 0;
}

/* ── 阻塞 socket 跟踪 ──
 * 取流/日志两个线程的 recv 都是阻塞调用（超时 5s / 30s）。OBS 退出时如果直接
 * pthread_join，主线程就要陪着等满超时，表现出来就是「OBS 退出卡死」。这里把当前
 * socket 登记进 ctx，销毁路径先 closesocket 打断 recv，再 join，可立刻返回。 */
/* ── 引用计数 ──
 * 一个 ctx 的引用方：源自身（create 时的 1 份）、取流线程、日志线程。
 * 销毁只做「停 + 打断 + 放掉源的那份」，绝不 join：线程自己退出时放掉它的那份，
 * 最后放完的人负责销毁互斥量并 free。这样 OBS 关闭时 UI 线程是毫秒级的。 */
static void rc_retain(struct rc_data *ctx)
{
	pthread_mutex_lock(&ctx->ref_lock);
	ctx->refs++;
	pthread_mutex_unlock(&ctx->ref_lock);
}

static void rc_release(struct rc_data *ctx)
{
	pthread_mutex_lock(&ctx->ref_lock);
	int left = --ctx->refs;
	pthread_mutex_unlock(&ctx->ref_lock);
	if (left > 0)
		return;
	free(ctx->rgb_buf);
	free(ctx->rgb_rot);
	free(ctx->rgb_fit);
	obs_source_frame_free(&ctx->frame);
	pthread_mutex_destroy(&ctx->sock_lock);
	pthread_mutex_destroy(&ctx->ref_lock);
	pthread_mutex_destroy(&ctx->lock);
	bfree(ctx);
}

static void rc_track_fd(struct rc_data *ctx, rc_sock_t fd, bool is_log)
{
	pthread_mutex_lock(&ctx->sock_lock);
	if (is_log)
		ctx->cur_log_fd = fd;
	else
		ctx->cur_fd = fd;
	pthread_mutex_unlock(&ctx->sock_lock);
}

/* true = fd 仍归本线程，由本线程 close；false = 已被销毁路径 close 过了 */
static bool rc_untrack_fd(struct rc_data *ctx, rc_sock_t fd, bool is_log)
{
	bool mine;
	pthread_mutex_lock(&ctx->sock_lock);
	if (is_log) {
		mine = (ctx->cur_log_fd == fd);
		if (mine)
			ctx->cur_log_fd = RC_INVALID_SOCK;
	} else {
		mine = (ctx->cur_fd == fd);
		if (mine)
			ctx->cur_fd = RC_INVALID_SOCK;
	}
	pthread_mutex_unlock(&ctx->sock_lock);
	return mine;
}

/* 只打断、不 close。close 永远由持有该 socket 的线程自己完成。
 *
 * 为什么不能在这里 closesocket：Windows 上从另一个线程 close 一个正在被
 * recv 使用的 SOCKET，winsock 会先释放内部结构，recv 侧再访问它就是访问
 * 已释放内存 —— 表现正好是「切摄像头一秒钟 OBS 进程直接消失」。shutdown
 * 已经足够唤醒阻塞的 recv（Linux/Android 上更是只有它才行）。 */
static void rc_track_audio(struct rc_data *ctx, rc_sock_t fd)
{
	pthread_mutex_lock(&ctx->sock_lock);
	ctx->cur_audio_fd = fd;
	pthread_mutex_unlock(&ctx->sock_lock);
}

static bool rc_untrack_audio(struct rc_data *ctx, rc_sock_t fd)
{
	bool mine;
	pthread_mutex_lock(&ctx->sock_lock);
	mine = (ctx->cur_audio_fd == fd);
	if (mine)
		ctx->cur_audio_fd = RC_INVALID_SOCK;
	pthread_mutex_unlock(&ctx->sock_lock);
	return mine;
}

static bool rc_pair_apply(struct rc_data *ctx, obs_data_t *settings,
			  const char *code);

static void rc_kill_audio(struct rc_data *ctx)
{
	pthread_mutex_lock(&ctx->sock_lock);
	if (ctx->cur_audio_fd != RC_INVALID_SOCK) {
#ifdef _WIN32
		shutdown(ctx->cur_audio_fd, SD_BOTH);
#else
		shutdown(ctx->cur_audio_fd, SHUT_RDWR);
#endif
	}
	pthread_mutex_unlock(&ctx->sock_lock);
}

static void rc_kill_fd(struct rc_data *ctx, bool is_log)
{
	pthread_mutex_lock(&ctx->sock_lock);
	rc_sock_t *slot = is_log ? &ctx->cur_log_fd : &ctx->cur_fd;
	if (*slot != RC_INVALID_SOCK) {
#ifdef _WIN32
		shutdown(*slot, SD_BOTH);
#else
		shutdown(*slot, SHUT_RDWR);
#endif
	}
	pthread_mutex_unlock(&ctx->sock_lock);
}



/* ── CamManifest.xml：客户端本地的权限声明文件（插件安装目录） ── */

static void rc_b64(const char *in, size_t len, char *out, size_t out_sz)
{
	static const char *tbl = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
	size_t i, o = 0;
	for (i = 0; i + 3 <= len && o + 4 < out_sz; i += 3) {
		unsigned v = ((unsigned char)in[i] << 16) | ((unsigned char)in[i+1] << 8) | (unsigned char)in[i+2];
		out[o++] = tbl[(v >> 18) & 63];
		out[o++] = tbl[(v >> 12) & 63];
		out[o++] = tbl[(v >> 6) & 63];
		out[o++] = tbl[v & 63];
	}
	if (o + 4 < out_sz && i < len) {
		unsigned v = (unsigned char)in[i] << 16;
		bool two = (i + 1 < len);
		if (two) v |= (unsigned char)in[i+1] << 8;
		out[o++] = tbl[(v >> 18) & 63];
		out[o++] = tbl[(v >> 12) & 63];
		out[o++] = two ? tbl[(v >> 6) & 63] : '=';
		out[o++] = '=';
	}
	out[o] = 0;
}

/** 返回 "X-Cam-Manifest: <base64>\r\n"，没有文件就返回空串。
 *
 *  两个必须注意的点（都是踩过的坑）：
 *  1) 每次调用重读文件，不缓存 —— 否则把 CamManifest.xml 放到位后必须重启 OBS 才生效。
 *  2) base64 里的 '+' 要转义成 %2B。服务端 CamManifest.decode() 会先按表单语义
 *     URLDecode，裸 '+' 会被还原成空格，base64 随即损坏解码失败，最终被判成
 *     "CamManifest.xml declares no permission"（而不是 missing）。
 */
/* 没放清单文件时的内置默认清单：和 APP 侧 CamManifest.DEFAULT_XML 一致，
 * 只声明 stream / snapshot / log 三项。以前只在 Windows 下找 APPDATA，
 * Linux / Termux / macOS 一律返回空串，于是平板上的取流被服务端判成
 * 「未带 manifest」只拿到 No Signal Input —— 这里补齐 POSIX 路径并加内置兜底。 */
static const char RC_DEFAULT_MANIFEST[] =
	"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
	"<camstream-manifest version=\"2\">\n"
	"  <client id=\"obs-remote-camera\" />\n"
	"  <permissions>\n"
	"    <permission name=\"stream\" />\n"
	"    <permission name=\"snapshot\" />\n"
	"    <permission name=\"log\" />\n"
	"  </permissions>\n"
	"</camstream-manifest>\n";

static const char *rc_manifest_header(void)
{
	static char hdr[8192];
	hdr[0] = 0;

	char path[512];
	const char *appdata = getenv("APPDATA");
	const char *home = getenv("HOME");
	path[0] = 0;
	if (appdata && *appdata) {
		snprintf(path, sizeof path,
			 "%s\\obs-studio\\plugins\\remote-camera\\CamManifest.xml", appdata);
	} else if (home && *home) {
		snprintf(path, sizeof path,
			 "%s/.config/obs-studio/plugins/remote-camera/CamManifest.xml", home);
	}

	const char *src = NULL;
	char xml[4096];
	size_t n = 0;
	FILE *f = path[0] ? fopen(path, "rb") : NULL;
	if (f) {
		n = fread(xml, 1, sizeof(xml) - 1, f);
		fclose(f);
		if (n > 0) {
			xml[n] = 0;
			if (strstr(xml, "camstream-manifest")) src = xml;
		else blog(LOG_WARNING, "[remote-camera] CamManifest.xml 内容不匹配");
		}
	}
	static bool warned_missing = false;
	if (!src) {
		src = RC_DEFAULT_MANIFEST;
		n = strlen(src);
		/* 只提示一次：这段代码每次建连都要跑，重连风暴会把日志窗刷满 */
		if (!warned_missing) {
			warned_missing = true;
			blog(LOG_INFO, "[remote-camera] 未找到 CamManifest.xml（%s），用内置默认清单（此后不再提示）",
			     path[0] ? path : "(无路径)");
		}
	}

	char b64[6144];
	rc_b64(src, n, b64, sizeof(b64));

	/* header 值直接放标准 base64：'+' 在 HTTP 头里本来就是合法字符，
	 * 之前为了兼容 query ?m= 场景转义成 %2B，结果服务端第一步按标准
	 * base64 解码时把 "%2B" 当垃圾字符跳过，解出乱码 → 判成没声明权限，
	 * 于是平板一直被喂 No Signal Input。转义只属于 query，不属于 header。 */
	snprintf(hdr, sizeof hdr, "X-Cam-Manifest: %s\r\n", b64);

	/* 同理：内容没变就不重复刷 */
	static int last_n = -1, last_h = -1;
	if ((int)n != last_n || (int)strlen(hdr) != last_h) {
		last_n = (int)n;
		last_h = (int)strlen(hdr);
		blog(LOG_INFO, "[remote-camera] 已加载 CamManifest.xml（%d 字节，请求头 %d 字节）",
		     last_n, last_h);
	}
	return hdr;
}

struct rc_jpeg_err {
	struct jpeg_error_mgr pub;
	jmp_buf jump;
};

static void rc_jpeg_error_exit(j_common_ptr cinfo)
{
	struct rc_jpeg_err *err = (struct rc_jpeg_err *)cinfo->err;
	longjmp(err->jump, 1);
}

/* 从 APP1(Exif) 里读 Orientation(0x0112)。
 * 服务端 jpeg 模式下"画面方向"只写进这个标签（像素不转），解码端不吃它，
 * 方向设置就永远是白改 —— 网页端靠浏览器吃 EXIF 正常，插件端必须自己转。 */
static int rc_exif_orient(struct jpeg_decompress_struct *c)
{
	jpeg_saved_marker_ptr m;

	for (m = c->marker_list; m; m = m->next) {
		const uint8_t *t, *d;
		bool le;
		uint32_t ifd;
		uint16_t cnt, i;
		int avail;

		if (m->marker != JPEG_APP0 + 1 || m->data_length < 14)
			continue;
		if (memcmp(m->data, "Exif\0\0", 6) != 0)
			continue;

		t = (const uint8_t *)m->data + 6;
		avail = (int)m->data_length - 6;
		if (t[0] == 'I' && t[1] == 'I')
			le = true;
		else if (t[0] == 'M' && t[1] == 'M')
			le = false;
		else
			continue;

#define RC_RD16(q)                                                       \
	(le ? (uint16_t)((q)[0] | ((q)[1] << 8))                         \
	    : (uint16_t)(((q)[0] << 8) | (q)[1]))
#define RC_RD32(q)                                                       \
	(le ? (uint32_t)((q)[0] | ((q)[1] << 8) | ((q)[2] << 16) |       \
			 ((uint32_t)(q)[3] << 24))                       \
	    : (uint32_t)(((uint32_t)(q)[0] << 24) | ((q)[1] << 16) |     \
			 ((q)[2] << 8) | (q)[3]))

		ifd = RC_RD32(t + 4);
		if (ifd + 2 > (uint32_t)avail)
			continue;
		d = t + ifd;
		cnt = RC_RD16(d);
		for (i = 0; i < cnt; i++) {
			const uint8_t *e = d + 2 + (size_t)i * 12;
			if (e + 12 > t + avail)
				break;
			if (RC_RD16(e) != 0x0112)
				continue;
			{
				uint16_t v = RC_RD16(e + 8);
				if (v >= 1 && v <= 8) {
#undef RC_RD16
#undef RC_RD32
					return (int)v;
				}
			}
		}
#undef RC_RD16
#undef RC_RD32
	}
	return 0;
}

/* 把 src（sw x sh，RGB24）按画布 dw x dh 适配后放进 dst，空处填黑。
   目的：旋转只在像素内部发生，输出规格由插件一次性适配好 —— OBS 里的源框、
   位置、缩放、其它源一概不动，就不会出现「整幅画面被拉扁/被缩小」的怪状。 */
static void rc_fit_blit(uint8_t *dst, int dw, int dh, const uint8_t *src, int sw,
			int sh, int crop)
{
	double sx = (double)dw / (double)sw;
	double sy = (double)dh / (double)sh;
	double s = crop ? (sx > sy ? sx : sy) : (sx < sy ? sx : sy);
	int nw = (int)(sw * s + 0.5);
	int nh = (int)(sh * s + 0.5);
	int ox = (dw - nw) >> 1;
	int oy = (dh - nh) >> 1;
	int i, j, c;

	if (nw < 1) nw = 1;
	if (nh < 1) nh = 1;
	memset(dst, 0, (size_t)dw * dh * 3);

	for (j = 0; j < nh; j++) {
		int dy = oy + j;
		double fy = (double)j / s, wy;
		int y0 = (int)fy;
		const uint8_t *r0, *r1;
		uint8_t *d;

		if (dy < 0) continue;
		if (dy >= dh) break;
		if (y0 < 0) y0 = 0;
		if (y0 > sh - 1) y0 = sh - 1;
		wy = fy - y0;
		r0 = src + (size_t)y0 * sw * 3;
		r1 = (y0 + 1 < sh) ? r0 + (size_t)sw * 3 : NULL;
		d = dst + (size_t)dy * dw * 3;

		for (i = 0; i < nw; i++) {
			int dx = ox + i;
			double fx = (double)i / s, wx;
			int x0 = (int)fx;
			bool x1ok;

			if (dx < 0) continue;
			if (dx >= dw) break;
			if (x0 < 0) x0 = 0;
			if (x0 > sw - 1) x0 = sw - 1;
			wx = fx - x0;
			x1ok = (x0 + 1 < sw);

			for (c = 0; c < 3; c++) {
				double v00 = r0[(size_t)x0 * 3 + c];
				double v01 = x1ok ? r0[(size_t)(x0 + 1) * 3 + c] : v00;
				double v10 = r1 ? r1[(size_t)x0 * 3 + c] : v00;
				double v11 = (r1 && x1ok) ? r1[(size_t)(x0 + 1) * 3 + c] : v10;
				double top = v00 + (v01 - v00) * wx;
				double bot = v10 + (v11 - v10) * wx;
				double v = top + (bot - top) * wy;

				d[(size_t)dx * 3 + c] =
					(uint8_t)(v < 0 ? 0 : (v > 255 ? 255 : v));
			}
		}
	}
}

/* 把一张 JPEG 解码并作为异步视频帧送进 OBS */
static bool rc_push_jpeg(struct rc_data *ctx, const uint8_t *jpg, size_t len,
			 int scale_denom)
{
	struct jpeg_decompress_struct cinfo;
	struct rc_jpeg_err jerr;
	uint8_t *rgb = NULL;
	bool ok = false;
	uint64_t dec_t0 = os_gettime_ns();
	int w = 0, h = 0;
	int orient = 0;

	/* 源已经隐藏/正在销毁就别再往 OBS 输出帧了 */
	if (!ctx->running || ctx->doomed)
		return false;

	memset(&cinfo, 0, sizeof(cinfo));
	memset(&jerr, 0, sizeof(jerr));

	cinfo.err = jpeg_std_error(&jerr.pub);
	jerr.pub.error_exit = rc_jpeg_error_exit;

	if (setjmp(jerr.jump)) {
		jpeg_destroy_decompress(&cinfo);
		ctx->frames_bad++;
		static uint64_t lastbad = 0;
		uint64_t t = os_gettime_ns();
		if (t - lastbad > 2000000000ULL) {
			lastbad = t;
			char hex[3 * 16 + 1] = {0};
			for (int i = 0; i < 16; i++)
				snprintf(hex + i * 3, 4, "%02X ",
					 (unsigned char)jpg[i]);
			blog(LOG_WARNING,
			     "[remote-camera] 坏帧 %zu 字节 头=%s 累计坏帧 %llu",
			     len, hex, (unsigned long long)ctx->frames_bad);
		}
		return false;
	}

	jpeg_create_decompress(&cinfo);
	jpeg_mem_src(&cinfo, jpg, (unsigned long)len);
	/* 留一份 APP1，后面读 EXIF 方向 */
	jpeg_save_markers(&cinfo, JPEG_APP0 + 1, 0xFFFF);
	jpeg_read_header(&cinfo, TRUE);
	{
		/* 一根像素都不转：方向由服务端在采集阶段摆正（jpeg 通道现在会真转像素
		   并互换宽高），而且服务端是在「转正之后」才把歌曲信息叠上去的 —— 所以
		   左下角那行歌名、封面始终水平、始终在左下角。插件这边整幅一转，那行字
		   就会跟着歪掉，因此这里必须保持原封不动。EXIF 只用来打一行诊断。 */
		int exif_o = rc_exif_orient(&cinfo);
		orient = 0;
		{
			static int last_o = -1;
			if (exif_o != last_o) {
				last_o = exif_o;
				blog(LOG_INFO,
				     "[remote-camera] JPEG EXIF 方向=%d（仅诊断），插件不转，方向与叠加层都由服务端处理",
				     exif_o);
			}
		}
	}
	cinfo.out_color_space = JCS_RGB;

	if (scale_denom == 2 || scale_denom == 4 || scale_denom == 8) {
		cinfo.scale_num = 1;
		cinfo.scale_denom = scale_denom;
	}

	jpeg_start_decompress(&cinfo);
	w = (int)cinfo.output_width;
	h = (int)cinfo.output_height;

	if (w <= 0 || h <= 0 || w > 8192 || h > 8192) {
		jpeg_abort_decompress(&cinfo);
		jpeg_destroy_decompress(&cinfo);
		ctx->frames_bad++;
		return false;
	}

	size_t need = (size_t)w * h * 3;
	if (ctx->rgb_cap < need) {
		uint8_t *nb = (uint8_t *)realloc(ctx->rgb_buf, need);
		if (!nb) {
			jpeg_abort_decompress(&cinfo);
			jpeg_destroy_decompress(&cinfo);
			return false;
		}
		ctx->rgb_buf = nb;
		ctx->rgb_cap = need;
	}
	rgb = ctx->rgb_buf;

	while (cinfo.output_scanline < cinfo.output_height) {
		uint8_t *row = rgb + (size_t)cinfo.output_scanline * w * 3;
		jpeg_read_scanlines(&cinfo, &row, 1);
	}

	jpeg_finish_decompress(&cinfo);
	jpeg_destroy_decompress(&cinfo);

	/* EXIF 方向落到像素上：3=180°，6=顺时针 90°，8=逆时针 90°。
	   8 号（含镜像的 2/4/5/7）少见，遇到就按不转处理。 */
	if (orient == 3 || orient == 6 || orient == 8) {
		int nw = (orient == 3) ? w : h;
		int nh = (orient == 3) ? h : w;
		size_t need2 = (size_t)nw * nh * 3;

		if (ctx->rgb_rot_cap < need2) {
			uint8_t *nb2 = (uint8_t *)realloc(ctx->rgb_rot, need2);
			if (nb2) {
				ctx->rgb_rot = nb2;
				ctx->rgb_rot_cap = need2;
			}
		}
		if (ctx->rgb_rot && ctx->rgb_rot_cap >= need2) {
			int y, x;
			for (y = 0; y < h; y++) {
				const uint8_t *srow = rgb + (size_t)y * w * 3;
				for (x = 0; x < w; x++) {
					int dx, dy;
					uint8_t *dp2;
					if (orient == 3) {
						dx = w - 1 - x;
						dy = h - 1 - y;
					} else if (orient == 6) {
						dx = h - 1 - y;
						dy = x;
					} else {
						dx = y;
						dy = w - 1 - x;
					}
					dp2 = ctx->rgb_rot +
					      ((size_t)dy * nw + dx) * 3;
					memcpy(dp2, srow + (size_t)x * 3, 3);
				}
			}
			rgb = ctx->rgb_rot;
			w = nw;
			h = nh;
			{
				static int logged = 0;
				if (logged != orient) {
					logged = orient;
					blog(LOG_INFO,
					     "[remote-camera] 按 EXIF 方向 %d 旋转画面 → %dx%d",
					     orient, w, h);
				}
			}
		}
	}

	/* 画面和分辨率一起适配：把转好的视频等比/裁切摆进 OBS 画布，输出尺寸恒为
	   画布尺寸。这样源框和场景里其它东西都不用动，也不会被拉扁。 */
	{
		struct obs_video_info ovi;
		int cw = 0, ch = 0;

		if (obs_get_video_info(&ovi)) {
			cw = (int)ovi.base_width;
			ch = (int)ovi.base_height;
		}
		if (ctx->fit_mode != 2 && cw > 0 && ch > 0 && (cw != w || ch != h)) {
			size_t need3 = (size_t)cw * ch * 3;
			if (ctx->rgb_fit_cap < need3) {
				uint8_t *nb3 = (uint8_t *)realloc(ctx->rgb_fit, need3);
				if (nb3) {
					ctx->rgb_fit = nb3;
					ctx->rgb_fit_cap = need3;
				}
			}
			if (ctx->rgb_fit && ctx->rgb_fit_cap >= need3) {
				rc_fit_blit(ctx->rgb_fit, cw, ch, rgb, w, h,
					    ctx->fit_mode == 1);
				rgb = ctx->rgb_fit;
				w = cw;
				h = ch;
			}
		}
	}

	pthread_mutex_lock(&ctx->lock);
	ctx->width = (uint32_t)w;
	ctx->height = (uint32_t)h;
	pthread_mutex_unlock(&ctx->lock);

	struct obs_source_frame *frame = &ctx->frame;

	if (ctx->frame_w != (uint32_t)w || ctx->frame_h != (uint32_t)h) {
		obs_source_frame_free(frame);
		memset(frame, 0, sizeof(*frame));
		obs_source_frame_init(frame, VIDEO_FORMAT_BGRA, (uint32_t)w,
				      (uint32_t)h);
		ctx->frame_w = (uint32_t)w;
		ctx->frame_h = (uint32_t)h;
	}

	if (frame->data[0]) {
		for (int j = 0; j < h; j++) {
			const uint8_t *sp = rgb + (size_t)j * w * 3;
			uint8_t *dp = frame->data[0] + (size_t)j * frame->linesize[0];
			for (int i = 0; i < w; i++) {
				dp[i * 4 + 0] = sp[i * 3 + 2];
				dp[i * 4 + 1] = sp[i * 3 + 1];
				dp[i * 4 + 2] = sp[i * 3 + 0];
				dp[i * 4 + 3] = 255;
			}
		}

		frame->timestamp = os_gettime_ns();
		{
			/* 抽 1/64 像素算平均亮度：区分「服务端给的是黑帧」和「OBS 渲染不出来」 */
			static uint64_t last_lum = 0;
			uint64_t lt = os_gettime_ns();
			if (lt - last_lum > 2000000000ULL) {
				last_lum = lt;
				double sum = 0; int cnt = 0;
				for (int j = 0; j < h; j += 8) {
					const uint8_t *sp2 = rgb + (size_t)j * w * 3;
					for (int i = 0; i < w; i += 8) {
						sum += (sp2[i*3] + sp2[i*3+1] + sp2[i*3+2]) / 3.0;
						cnt++;
					}
				}
				blog(LOG_INFO, "[remote-camera] 画面亮度 %.1f/255（%dx%d）",
				     cnt ? sum / cnt : -1.0, w, h);
			}
		}
		/* 锁只用来取指针：绝不能在持锁时调用 obs_source_output_video，
		   那是要分配帧、等 async 队列的重活，UI 线程改设置时会一起等在这里。 */
		/* 注意：这里的「能不能输出」必须用独立标志。早前误用了函数返回值 ok，
		   而 ok 初值是 false、只在函数末尾才置 true —— 结果每一帧都被判成
		   "不该输出"直接丢掉，插件侧日志看着正常（亮度/STAT 都对），
		   OBS 画布却永远是黑的。 */
		pthread_mutex_lock(&ctx->lock);
		obs_source_t *src = ctx->source;
		bool can_output = (src && !ctx->doomed);
		pthread_mutex_unlock(&ctx->lock);

		if (can_output) {
			obs_source_output_video(src, frame);
			ctx->out_frames++;
			if ((ctx->out_frames % 200) == 1)
				blog(LOG_INFO,
				     "[remote-camera][OUT按帧] 第 %llu 帧已交给 OBS（%dx%d）",
				     (unsigned long long)ctx->out_frames, w, h);
		} else {
			static uint64_t lastskip = 0;
			uint64_t st = os_gettime_ns();
			if (st - lastskip > 2000000000ULL) {
				lastskip = st;
				blog(LOG_ERROR,
				     "[remote-camera] 输出被跳过：源=%s 已销毁=%d（累计输出 %llu）",
				     src ? "有" : "空", (int)ctx->doomed,
				     (unsigned long long)ctx->out_frames);
			}
		}
		ctx->frames++;
		if ((ctx->frames % 100) == 1)
			blog(LOG_INFO,
			     "[remote-camera] 已收 %llu 帧，尺寸 %dx%d，累计 %.1f MB",
			     (unsigned long long)ctx->frames, w, h,
			     (double)ctx->bytes / (1024.0 * 1024.0));
		ok = true;
	}

	ctx->dec_ns += os_gettime_ns() - dec_t0;
	ctx->dec_cnt++;
	return ok;
}

/* ---------------- 网络 ---------------- */

/* 解析 url，返回 0=http(tcp) 1=tcp；host/port/path 均被填充 */
static int rc_parse_url(const char *url, bool *is_http, bool *tls, char *host,
			size_t hostlen, int *port, char *path, size_t pathlen)
{
	const char *p = url;
	*is_http = true;
	*tls = false;
	snprintf(path, pathlen, "/");

	if (strncmp(p, "http://", 7) == 0) {
		p += 7;
		*is_http = true;
	} else if (strncmp(p, "https://", 8) == 0) {
		p += 8;
		*is_http = true;
		*tls = true;
	} else if (strncmp(p, "tcp://", 6) == 0) {
		p += 6;
		*is_http = false;
	} else {
		*is_http = true;
	}

	/* host[:port][/path] */
	const char *slash = strchr(p, '/');
	size_t hostpart_len = slash ? (size_t)(slash - p) : strlen(p);
	char hostpart[300];
	if (hostpart_len >= sizeof(hostpart))
		return -1;
	memcpy(hostpart, p, hostpart_len);
	hostpart[hostpart_len] = '\0';

	char *colon = strrchr(hostpart, ':');
	*port = *tls ? 443 : (*is_http ? 8080 : 9000);
	if (colon) {
		*colon = '\0';
		*port = atoi(colon + 1);
		if (*port <= 0 || *port > 65535)
			return -1;
	}

	snprintf(host, hostlen, "%s", hostpart);
	if (slash)
		snprintf(path, pathlen, "%s", slash);

	return (host[0] == '\0') ? -1 : 0;
}

/* 带超时的连接；ctx 非空时 socket 一创建就登记，连 select 等待期间
   也能被 rc_kill_fd 的 shutdown 打断（否则销毁时要陪它等满 timeout）。 */
static rc_sock_t rc_connect(struct rc_data *ctx, const char *host, int port,
			    int timeout_s, bool is_log)
{
	struct addrinfo hints, *res = NULL, *rp;
	struct addrinfo lit_ai;
	struct sockaddr_in sin;
	char portstr[16];
	rc_sock_t fd = RC_INVALID_SOCK;
	bool numeric = false;
	uint64_t t0 = os_gettime_ns();

	/* 字面 IP 一律自己算 sockaddr，绝不递给 getaddrinfo。
	   Windows 的 getaddrinfo 即使参数是 "172.19.77.22"，在网络栈抽风/虚拟网卡
	   半死时也可能卡几十秒，而且它是不可取消的 —— 销毁路径会被它整个拖死，
	表现出来就是「点一下摄像头，OBS 半天没反应」。 */
	memset(&sin, 0, sizeof(sin));
	sin.sin_family = AF_INET;
	sin.sin_port = htons((unsigned short)port);
#ifdef _WIN32
	numeric = InetPtonA(AF_INET, host, &sin.sin_addr) == 1;
#else
	numeric = inet_pton(AF_INET, host, &sin.sin_addr) == 1;
#endif

	if (numeric) {
		memset(&lit_ai, 0, sizeof(lit_ai));
		lit_ai.ai_family = AF_INET;
		lit_ai.ai_socktype = SOCK_STREAM;
		lit_ai.ai_protocol = IPPROTO_TCP;
		lit_ai.ai_addr = (struct sockaddr *)&sin;
		lit_ai.ai_addrlen = sizeof(sin);
		rp = &lit_ai;
	} else {
		memset(&hints, 0, sizeof(hints));
		hints.ai_family = AF_UNSPEC;
		hints.ai_socktype = SOCK_STREAM;
		snprintf(portstr, sizeof(portstr), "%d", port);
		if (getaddrinfo(host, portstr, &hints, &res) != 0)
			return RC_INVALID_SOCK;
		rp = res;
	}

	for (; rp; rp = rp->ai_next) {
		/* 已被要求退出就别再尝试下一个地址了 */
		if (ctx && !ctx->running)
			break;

		fd = socket(rp->ai_family, rp->ai_socktype, rp->ai_protocol);
		if (fd == RC_INVALID_SOCK)
			continue;
		if (ctx)
			rc_track_fd(ctx, fd, is_log);

		rc_set_nonblock(fd, true);

		int rc = connect(fd, rp->ai_addr, rp->ai_addrlen);
		if (rc < 0 && RC_LASTERR() == RC_EINPROGRESS) {
			/* 200ms 一片地等，每一片前都看一眼 running：
			   这样销毁时最多 200ms 就能脱身，不用陪满整个 timeout。 */
			int waited = 0, limit = timeout_s * 1000;
			rc = -1;
			while (waited < limit) {
				if (ctx && !ctx->running)
					break;
				fd_set wfds;
				struct timeval tv;
				tv.tv_sec = 0;
				tv.tv_usec = 200 * 1000;
				FD_ZERO(&wfds);
				FD_SET(fd, &wfds);
#ifdef _WIN32
				int sel = select(0, NULL, &wfds, NULL, &tv);
#else
				int sel = select((int)fd + 1, NULL, &wfds, NULL, &tv);
#endif
				if (sel > 0) {
					int soerr = 0;
#ifdef _WIN32
					socklen_t l = sizeof(soerr);
					getsockopt(fd, SOL_SOCKET, SO_ERROR,
						   (char *)&soerr, &l);
#else
					socklen_t l = sizeof(soerr);
					getsockopt(fd, SOL_SOCKET, SO_ERROR,
						   &soerr, &l);
#endif
					rc = soerr == 0 ? 0 : -1;
					break;
				}
				if (sel < 0)
					break;
				waited += 200;
			}
		}

		if (rc == 0) {
			rc_set_nonblock(fd, false);
			int one = 1;
#ifdef _WIN32
			setsockopt(fd, IPPROTO_TCP, TCP_NODELAY,
				   (const char *)&one, sizeof(one));
#else
			setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
#endif
			/* 接收窗口放大：默认 64KB 在 30fps/70KB 帧下会被卡成细碎的小包 */
			{
				int rcv = 1 << 20;
#ifdef _WIN32
				setsockopt(fd, SOL_SOCKET, SO_RCVBUF,
					   (const char *)&rcv, sizeof(rcv));
#else
				setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv,
					   sizeof(rcv));
#endif
			}
			rc_set_recv_timeout(fd, timeout_s);
#ifdef __APPLE__
			setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
#endif
			break;
		}

		if (ctx && !rc_untrack_fd(ctx, fd, is_log)) {
			/* 已被销毁路径打断并置空，close 归对方 */
			fd = RC_INVALID_SOCK;
			break;
		}
		RC_CLOSE(fd);
		fd = RC_INVALID_SOCK;
	}

	if (!numeric && res)
		freeaddrinfo(res);
	blog(LOG_INFO,
	     "[remote-camera][NET] connect %s:%d → %s（%llu ms）", host, port,
	     fd == RC_INVALID_SOCK ? "失败" : "成功",
	     (unsigned long long)((os_gettime_ns() - t0) / 1000000));
	return fd;
}

/* ---------------- 服务端配置下发（camstream /api/config） ---------------- */

struct rc_cfg_req {
	char host[128];
	int port;
	char path[512];
	bool tls;
};

/* 属性页连点会连续触发下发，每次一个 detached 线程。服务端正在重启采集时
 * 连不上，每个线程要等满 3 秒，几十次点击就能堆出几十上百个线程 —— 这也是
 * 「多点几下服务端设置，整个界面就卡住」里很实在的一部分。
 * 这里改成串行 + 合并：同一时刻最多一个在飞，等待期间只保留最后一次请求。 */
static pthread_mutex_t g_cfg_lock = PTHREAD_MUTEX_INITIALIZER;
static bool g_cfg_busy = false;
static bool g_cfg_pending = false;
static char g_cfg_host[128];
static int g_cfg_port = 0;
static char g_cfg_path[512];
static bool g_cfg_tls = false;

/* 取下一个待发请求；没有就清 busy 并返回 NULL */
static struct rc_cfg_req *rc_cfg_next(void)
{
	struct rc_cfg_req *r = NULL;
	pthread_mutex_lock(&g_cfg_lock);
	if (g_cfg_pending) {
		r = (struct rc_cfg_req *)bzalloc(sizeof(*r));
		snprintf(r->host, sizeof(r->host), "%s", g_cfg_host);
		r->port = g_cfg_port;
		r->tls = g_cfg_tls;
		snprintf(r->path, sizeof(r->path), "%s", g_cfg_path);
		g_cfg_pending = false;
	} else {
		g_cfg_busy = false;
	}
	pthread_mutex_unlock(&g_cfg_lock);
	return r;
}

/* 后台线程发一次 GET，不阻塞属性面板 */
static void *rc_cfg_thread(void *param)
{
	struct rc_cfg_req *r = (struct rc_cfg_req *)param;

	while (r) {
	rc_sock_t fd = rc_connect(NULL, r->host, r->port, 3, false);
	if (fd == RC_INVALID_SOCK) {
		blog(LOG_WARNING, "[remote-camera] 配置下发失败：连不上 %s:%d",
		     r->host, r->port);
		bfree(r);
		r = rc_cfg_next();
		continue;
	}

	if (r->tls && !rc_tls_attach(fd, r->host)) {
		blog(LOG_ERROR, "[remote-camera][TLS] 配置下发放弃 TLS，跳过本次");
		RC_CLOSE(fd);
		bfree(r);
		r = rc_cfg_next();
		continue;
	}

	char req[8192];
	/* 没令牌就先登录（账号或网页口令，同一台服务端、同一线程里做，失败也不阻塞 UI） */
	rc_ensure_login(r->host, r->port, r->tls);
	const char *tok_hdr = rc_tok_header();
	const char *web_hdr = rc_web_tok_header();
	blog(LOG_INFO, "[remote-camera] 配置下发 %s（账号令牌 %s ｜ 网页令牌 %s）", r->path,
	     tok_hdr[0] ? "已带" : "缺失", web_hdr[0] ? "已带" : "缺失");
	int n = snprintf(req, sizeof(req),
			 "GET %s HTTP/1.0\r\nHost: %s:%d\r\n"
			 "User-Agent: obs-remote-camera/1.0\r\n"
			 "%s%s%s%s%s"
			 "Connection: close\r\n\r\n",
			 r->path, r->host, r->port, rc_manifest_header(),
			 tok_hdr, web_hdr, rc_pass_header(), rc_pair_headers(r->path));
	if (n > 0 && rc_io_wr(fd, req, (size_t)n) == n) {
		char resp[1024];
		rc_ssize_t got = rc_io_rd(fd, resp, sizeof(resp) - 1);
		if (got > 0) {
			resp[got] = '\0';
			char *body = strstr(resp, "\r\n\r\n");
			body = body ? body + 4 : resp;
			blog(LOG_INFO, "[remote-camera] 已下发 %s → %s",
			     r->path, body);
			if (strstr(body, "login required") ||
			    strstr(body, "bad user or password")) {
				rc_tok_clear();
				blog(LOG_WARNING,
				     "[remote-camera] 服务端要求登录（或账号密码不对），令牌已清除，下次请求重新登录");
			}
		} else {
			blog(LOG_WARNING, "[remote-camera] 下发 %s 无响应", r->path);
		}
	}
	rc_tls_detach(fd);
	RC_CLOSE(fd);
	bfree(r);
	r = rc_cfg_next();
	}

	return NULL;
}

static void rc_post_config(obs_data_t *settings, const char *key, const char *val)
{
	char url[512];
	char host[128], path[512];
	int port = 0;
	bool is_http = true;
	bool tls = false;

	const char *u = obs_data_get_string(settings, "url");
	snprintf(url, sizeof(url), "%s", u ? u : "");
	host[0] = '\0';
	if (rc_parse_url(url, &is_http, &tls, host, sizeof(host), &port, path,
			 sizeof(path)) != 0 || !is_http) {
		blog(LOG_WARNING, "[remote-camera] 服务端地址无效，无法下发 %s", key);
		return;
	}

	struct rc_cfg_req *r = (struct rc_cfg_req *)bzalloc(sizeof(*r));
	snprintf(r->host, sizeof(r->host), "%s", host);
	r->port = port;
	r->tls = tls;
	snprintf(r->path, sizeof(r->path), "/api/config?%s=%s", key, val);

	pthread_mutex_lock(&g_cfg_lock);
	if (g_cfg_busy) {
		/* 已有请求在飞：只留最后这一个，避免线程堆积 */
		snprintf(g_cfg_host, sizeof(g_cfg_host), "%s", host);
		g_cfg_port = port;
		g_cfg_tls = tls;
		snprintf(g_cfg_path, sizeof(g_cfg_path), "%s", r->path);
		g_cfg_pending = true;
		pthread_mutex_unlock(&g_cfg_lock);
		bfree(r);
		blog(LOG_INFO,
		     "[remote-camera] 上一个下发还没完成，%s 合并为待发", key);
		return;
	}
	g_cfg_busy = true;
	pthread_mutex_unlock(&g_cfg_lock);

	pthread_t th;
	if (pthread_create(&th, NULL, rc_cfg_thread, r) == 0) {
		pthread_detach(th);
	} else {
		pthread_mutex_lock(&g_cfg_lock);
		g_cfg_busy = false;
		pthread_mutex_unlock(&g_cfg_lock);
		bfree(r);
	}
}

/* 通用回调：选中具体值就下发，并保留该值以便落盘 */
static bool rc_on_cfg_modified(obs_properties_t *props, obs_property_t *p,
			       obs_data_t *settings)
{
	UNUSED_PARAMETER(props);

	const char *name = obs_property_name(p);
	const char *val = obs_data_get_string(settings, name);
	char vbuf[32];

	/* 「跟随 OBS 画布」：把画布尺寸（如 2160x1215）直接发给服务端，
	   由服务端按这个尺寸裁剪填满并出帧 —— 客户端一行像素都不动。 */
	if (val && strcmp(name, "cfg_preset") == 0 && strcmp(val, "auto") == 0) {
		struct obs_video_info ovi;
		if (obs_get_video_info(&ovi) && ovi.base_width && ovi.base_height) {
			snprintf(vbuf, sizeof(vbuf), "%ux%u", ovi.base_width,
				 ovi.base_height);
			val = vbuf;
		}
	}
	blog(LOG_INFO, "[remote-camera][UI] cfg_modified 进 %s=%s", name, val ? val : "(null)");
	if (!val || val[0] == '\0')
		return false;

	const char *key = NULL;
	if (strcmp(name, "cfg_cam") == 0)
		key = "cam";
	else if (strcmp(name, "cfg_preset") == 0)
		key = "preset";
	else if (strcmp(name, "cfg_quality") == 0)
		key = "quality";
	else if (strcmp(name, "cfg_mode") == 0)
		key = "mode";
	else if (strcmp(name, "cfg_fps") == 0)
		key = "fps";
	else if (strcmp(name, "cfg_rot") == 0)
		key = "rot";
	else if (strcmp(name, "cfg_dual") == 0)
		key = "dual";

	if (key)
		rc_post_config(settings, key, val);
	blog(LOG_INFO, "[remote-camera][UI] cfg_modified 出 %s", key ? key : "(无映射)");

	/* 关键：不再复位成空。值留在 settings 里才会被写进场景配置，
	   否则每次选完就被清空，配置文件里永远是空的。 */
	return false;
}

static obs_property_t *rc_add_cfg_list(obs_properties_t *props, const char *name,
				       const char *label)
{
	obs_property_t *p = obs_properties_add_list(
		props, name, label, OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(p, rc_tr("保持不变"), "");
	obs_property_set_modified_callback(p, rc_on_cfg_modified);
	return p;
}

/* 同步拉服务端 /cameras，把内置前后摄和 USB 外接相机填进下拉。
   解析失败（旧版服务端没有这个端点）就退回前后摄两项。 */
/* ---- 改配置口令 ----
 * APP 里设了"改配置口令"之后，所有 /api/config 请求必须带 X-Cam-Pass，
 * 否则服务端统一回 {"error":"pass or signature required"}。
 * 以前插件没有这个头，所以分辨率/质量/模式/方向 全都在服务端被拒，
 * 界面看着改了，画面一点没变。 */
static pthread_mutex_t g_pass_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_cfg_pass[128] = "";

static void rc_pass_store(const char *pass)
{
	pthread_mutex_lock(&g_pass_lock);
	snprintf(g_cfg_pass, sizeof(g_cfg_pass), "%s", pass ? pass : "");
	pthread_mutex_unlock(&g_pass_lock);
}

/* 返回 "X-Cam-Pass: xxx\r\n" 或空串 */
static const char *rc_pass_header(void)
{
	static char hdr[192];
	bool has;

	pthread_mutex_lock(&g_pass_lock);
	has = g_cfg_pass[0] != '\0';
	if (has)
		snprintf(hdr, sizeof(hdr), "X-Cam-Pass: %s\r\n", g_cfg_pass);
	else
		hdr[0] = '\0';
	pthread_mutex_unlock(&g_pass_lock);
	return hdr;
}

/* ---- 登录与令牌（两条路并存，跟网页的两套写法对齐）----
 * 1) 账号登录（APP 内置网页 index.html 那套）：
 *      GET /api/login?user=<账号>&pass=<密码>  → JSON {"ok":true,"token":"..."}
 *      头部 X-Cam-Token，12 小时，令牌落盘（重启 OBS 不用重登）
 * 2) 网页登录（Termux 独立网页 page.html 那套）：
 *      GET /api/web/login?pass=<控制台登录密码> → 纯文本 "token=<hex>\n"
 *      头部 X-Web-Token，8 小时，不落盘（服务端只留当前一个，重登即作废）
 *    先用空口令试一次（APP 没设控制台密码的机器会直接发令牌），失败再输密码。
 *
 * index.html 的 api() 是两个头一起带，插件照做：谁有令牌就带谁，
 * 哪个令牌都拿不到才算登录失败（看到 login required 就两把一起清掉重登）。
 */
static pthread_mutex_t g_tok_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_cam_user[64] = "";
static char g_cam_pwd[160] = "";
static char g_cam_tok[128] = "";    /* 账号令牌：/api/login 换来的，X-Cam-Token */
static char g_web_tok[160] = "";    /* 网页令牌：/api/web/login 换来的，X-Web-Token */
/* 令牌签发时间（epoch 秒）：账号令牌 12 小时、网页令牌 8 小时，
   落盘后重启 OBS 不用重新登录，过期了才重新换。0 表示不知道签发时间
   （老版本的 credentials.txt 没有这一行）。 */
static long g_cam_tok_ts = 0;
static long g_web_tok_ts = 0;
#define RC_TOK_TTL (12 * 3600)
#define RC_WEB_TOK_TTL (8 * 3600)

/* 上一次登录尝试的人话结果：属性页第二行直接显示，不用去翻日志 */
static pthread_mutex_t g_login_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_login_msg[200] = "还没试过登录";
static long g_login_try_ts = 0;
/* 上一次真正发出去的配对码：同一个码只试一次，避免把服务端刷到 5 次作废 */
static char g_pair_last[32] = "";
/* 上一次配对到底发了什么码、服务端怎么回的：直接摆在属性页上，
   不用让用户去翻 OBS 日志才知道差在哪一位 */
static char g_pair_msg[512] = "";

static void rc_login_msg(const char *m)
{
	pthread_mutex_lock(&g_login_lock);
	snprintf(g_login_msg, sizeof(g_login_msg), "%s", m ? m : "");
	pthread_mutex_unlock(&g_login_lock);
}

static void rc_cred_store(const char *user, const char *pwd)
{
	pthread_mutex_lock(&g_tok_lock);
	const char *u = user ? user : "";
	const char *p = pwd ? pwd : "";
	/* 凭据没变就不要清令牌：OBS 的密码型输入框在属性页回写时经常塞空串，
	   以前每回写一次就把 12 小时令牌打掉，表现就是「改个摄像头就断流」。 */
	bool changed = strcmp(g_cam_user, u) != 0 || strcmp(g_cam_pwd, p) != 0;
	snprintf(g_cam_user, sizeof(g_cam_user), "%s", u);
	snprintf(g_cam_pwd, sizeof(g_cam_pwd), "%s", p);
	if (changed)
		g_cam_tok[0] = '\0';
	pthread_mutex_unlock(&g_tok_lock);
}

/* ---- 凭据落盘（1.8.9）----
 * 不依赖源设置：源设置里的 cfg_user / cfg_pwd 会被 OBS 属性页刷新回灌空串，
 * 这里另外存一份到 plugin_config/remote-camera/credentials.txt，
 * 规则是「非空才覆盖，留空=沿用」，重启 OBS 也还在。 */
/* 递归建目录：不用 os_mkdirs —— 交叉编译那套 obs.def 只导入 22 个 libobs 符号，
   多一个就要重新做导入库，这里自己实现更省事。 */
static void rc_mkdir_p(const char *dir)
{
	char tmp[512];
	snprintf(tmp, sizeof tmp, "%s", dir);
	for (char *q = tmp + 1; *q; ++q) {
		if (*q == '/' || *q == '\\') {
			char c = *q;
			*q = 0;
#ifdef _WIN32
			_mkdir(tmp);
#else
			mkdir(tmp, 0700);
#endif
			*q = c;
		}
	}
#ifdef _WIN32
	_mkdir(tmp);
#else
	mkdir(tmp, 0700);
#endif
}

static bool g_cred_loaded = false;
static char g_cred_dir[512];

static void rc_cred_dir_init(void)
{
	if (g_cred_dir[0])
		return;
	const char *appdata = getenv("APPDATA");
	const char *home = getenv("HOME");
	if (appdata && *appdata)
		snprintf(g_cred_dir, sizeof g_cred_dir,
			 "%s/obs-studio/plugin_config/remote-camera", appdata);
	else if (home && *home)
		snprintf(g_cred_dir, sizeof g_cred_dir,
			 "%s/.config/obs-studio/plugin_config/remote-camera", home);
}

static void rc_cred_file_load(void)
{
	if (g_cred_loaded)
		return;
	g_cred_loaded = true;
	rc_cred_dir_init();
	if (!g_cred_dir[0])
		return;
	char f[600];
	snprintf(f, sizeof f, "%s/credentials.txt", g_cred_dir);
	FILE *fp = fopen(f, "rb");
	if (!fp)
		return;
	char buf[512] = {0};
	size_t n = fread(buf, 1, sizeof(buf) - 1, fp);
	fclose(fp);
	if (!n)
		return;
	buf[n] = 0;
	char *nl = strchr(buf, '\n');
	if (!nl)
		return;
	*nl = 0;
	char *pwd = nl + 1;
	char *nl2 = strchr(pwd, '\n');
	if (nl2)
		*nl2 = 0;
	/* 第 3、4 行是网页令牌和签发时间，第 5 行要有 WEB 标记；
	   没有标记的是老版本写在这儿的账号令牌——账号令牌现在不落盘，
	   捡回来发出去只会 401，直接丢。 */
	char *tok = nl2 ? nl2 + 1 : NULL;
	char *ts = NULL;
	char *mark = NULL;
	if (tok) {
		char *nl3 = strchr(tok, '\n');
		if (nl3) {
			*nl3 = 0;
			ts = nl3 + 1;
			char *nl4 = strchr(ts, '\n');
			if (nl4) {
				*nl4 = 0;
				mark = nl4 + 1;
				char *nl5 = strchr(mark, '\n');
				if (nl5)
					*nl5 = 0;
			}
		}
	}
	long tsv = (ts && *ts) ? strtol(ts, NULL, 10) : 0;
	bool is_web = mark && strcmp(mark, "WEB") == 0;
	bool fresh = is_web && tsv > 0 && (long)time(NULL) - tsv < RC_WEB_TOK_TTL;
	pthread_mutex_lock(&g_tok_lock);
	if (!g_cam_user[0])
		snprintf(g_cam_user, sizeof(g_cam_user), "%s", buf);
	if (!g_cam_pwd[0])
		snprintf(g_cam_pwd, sizeof(g_cam_pwd), "%s", pwd);
	if (!g_web_tok[0] && tok && *tok && fresh) {
		snprintf(g_web_tok, sizeof(g_web_tok), "%s", tok);
		g_web_tok_ts = tsv;
	}
	pthread_mutex_unlock(&g_tok_lock);
	blog(LOG_INFO,
	     "[remote-camera] 已从磁盘载入服务端凭据（账号 %s，网页令牌 %s）", buf,
	     (tok && *tok && fresh)
		     ? "随凭据一起恢复"
		     : ((tok && *tok) ? "有但不可用（过期或旧格式）" : "无"));
}

static void rc_cred_file_save(void)
{
	rc_cred_dir_init();
	if (!g_cred_dir[0])
		return;
	rc_mkdir_p(g_cred_dir);
	char f[600];
	snprintf(f, sizeof f, "%s/credentials.txt", g_cred_dir);
	FILE *fp = fopen(f, "wb");
	if (!fp)
		return;
	pthread_mutex_lock(&g_tok_lock);
	/* 第 3、4 行只放「网页令牌」（index.html 存 localStorage 的那把），
	   第 5 行的 WEB 标记用来区分老版本写在这里的账号令牌。
	   账号令牌按 sessionStorage 语义不落盘，第 3 行对它是空的。 */
	fprintf(fp, "%s\n%s\n%s\n%ld\nWEB\n", g_cam_user, g_cam_pwd, g_web_tok,
		g_web_tok[0] ? g_web_tok_ts : 0L);
	pthread_mutex_unlock(&g_tok_lock);
	fclose(fp);
#ifndef _WIN32
	chmod(f, 0600);
#endif
	blog(LOG_INFO, "[remote-camera] 服务端凭据已保存到 %s", f);
}

static void rc_tok_clear(void)
{
	pthread_mutex_lock(&g_tok_lock);
	g_cam_tok[0] = '\0';
	g_cam_tok_ts = 0;
	g_web_tok[0] = '\0';
	g_web_tok_ts = 0;
	pthread_mutex_unlock(&g_tok_lock);
	rc_cred_file_save();   /* 磁盘上那份令牌也跟着作废，免得重启又拿旧令牌去撞 */
}

/* 返回 "X-Cam-Token: xxx\r\n" 或空串（账号令牌，APP 内置网页 index.html 用的就是它） */
static const char *rc_tok_header(void)
{
	static char hdr[192];

	pthread_mutex_lock(&g_tok_lock);
	if (g_cam_tok[0])
		snprintf(hdr, sizeof(hdr), "X-Cam-Token: %s\r\n", g_cam_tok);
	else
		hdr[0] = '\0';
	pthread_mutex_unlock(&g_tok_lock);
	return hdr;
}

/* 返回 "X-Web-Token: xxx\r\n" 或空串（网页令牌，page.html 那套）。
 * index.html 的 api() 是两个头一起带，插件照做：服务端两个都认，谁有就用谁。 */
static const char *rc_web_tok_header(void)
{
	static char hdr[192];

	pthread_mutex_lock(&g_tok_lock);
	if (g_web_tok[0])
		snprintf(hdr, sizeof(hdr), "X-Web-Token: %s\r\n", g_web_tok);
	else
		hdr[0] = '\0';
	pthread_mutex_unlock(&g_tok_lock);
	return hdr;
}

/* URL 编码：账号密码可能带 @ : / 等字符 */
static void rc_urlenc(const char *in, char *out, size_t cap)
{
	static const char *hex = "0123456789ABCDEF";
	size_t o = 0;

	for (; in && *in && o + 4 < cap; in++) {
		unsigned char c = (unsigned char)*in;
		if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
		    (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' ||
		    c == '~') {
			out[o++] = (char)c;
		} else {
			out[o++] = '%';
			out[o++] = hex[c >> 4];
			out[o++] = hex[c & 0x0f];
		}
	}
	if (cap) out[o < cap ? o : cap - 1] = '\0';
}

/* 从 /api/web/login 的纯文本回包里抠 "token=" 那一行（与网页 page.html 同款解析） */
static bool rc_web_tok_parse(const char *body, char *out, size_t cap)
{
	const char *p = body;

	out[0] = '\0';
	while (p && *p) {
		if (strncmp(p, "token=", 6) == 0) {
			const char *v = p + 6;
			size_t i = 0;
			while (*v && *v != '\n' && *v != '\r' && *v != ' ' &&
			       *v != '\t' && i + 1 < cap)
				out[i++] = *v++;
			out[i] = '\0';
			return i > 0;
		}
		p = strchr(p, '\n');
		if (p)
			p++;
	}
	return false;
}

/* 发一次网页同款登录：GET /api/web/login?pass=<口令> → 纯文本 "token=..."
 * 成功把令牌写进 g_web_tok 并落盘（对应 index.html 里那把存 localStorage 的
 * WEB_TOKEN）；失败把服务端原话塞进 msg。
 * 必须在后台线程里调（会阻塞）。 */
static bool rc_web_login_once(const char *host, int port, bool tls,
			      const char *pass, char *msg, size_t msgcap)
{
	char ep[640], req[1400], resp[2048], tok[160];
	rc_sock_t fd;
	size_t total = 0;
	bool ok = false;

	rc_urlenc(pass ? pass : "", ep, sizeof ep);

	fd = rc_connect(NULL, host, port, 3, false);
	if (fd == RC_INVALID_SOCK) {
		if (msg && msgcap)
			snprintf(msg, msgcap, "连不上服务端（地址/端口/防火墙）");
		return false;
	}
	if (tls && !rc_tls_attach(fd, host)) {
		RC_CLOSE(fd);
		if (msg && msgcap)
			snprintf(msg, msgcap, "%s", rc_tls_last_reason());
		return false;
	}

	int n = snprintf(req, sizeof(req),
			 "GET /api/web/login?pass=%s HTTP/1.0\r\n"
			 "Host: %s:%d\r\n"
			 "User-Agent: obs-remote-camera/1.1\r\n"
			 "Connection: close\r\n\r\n",
			 ep, host, port);
	if (n > 0 && n < (int)sizeof(req) && rc_io_wr(fd, req, (size_t)n) == n) {
		while (total < sizeof(resp) - 1) {
			rc_ssize_t got = rc_io_rd(fd, resp + total,
						  sizeof(resp) - 1 - total);
			if (got <= 0)
				break;
			total += (size_t)got;
		}
		resp[total] = '\0';
		char *body = strstr(resp, "\r\n\r\n");
		body = body ? body + 4 : resp;
		if (rc_web_tok_parse(body, tok, sizeof tok)) {
			pthread_mutex_lock(&g_tok_lock);
			snprintf(g_web_tok, sizeof(g_web_tok), "%s", tok);
			g_web_tok_ts = (long)time(NULL);
			pthread_mutex_unlock(&g_tok_lock);
			/* 网页令牌不落盘：服务端只留当前一个，重登即作废，存下来反而会拿旧令牌去撞 */
			blog(LOG_INFO,
			     "[remote-camera] 网页登录成功（口令%s，令牌 %d 位）",
			     (pass && *pass) ? "非空" : "为空", (int)strlen(tok));
			if (msg && msgcap)
				snprintf(msg, msgcap, "已按网页那套登录（令牌 %d 位）",
					 (int)strlen(tok));
			ok = true;
		} else {
			char trimmed[160];
			snprintf(trimmed, sizeof trimmed, "%.120s", body);
			blog(LOG_WARNING,
			     "[remote-camera] 网页登录失败（口令%s）→ %s",
			     (pass && *pass) ? "非空" : "为空", trimmed);
			if (msg && msgcap) {
				if (strstr(body, "local network only"))
					snprintf(msg, msgcap,
						 "服务端只接受局域网内登录（这台看着不像私网）");
				else if (strstr(body, "bad pass"))
					snprintf(msg, msgcap, "控制台登录密码不对");
				else
					snprintf(msg, msgcap,
						 "登录没成（服务端回：%.80s）", trimmed);
			}
		}
	}
	rc_tls_detach(fd);
	RC_CLOSE(fd);
	return ok;
}

/* 账号登录（与 APP 内置网页 index.html 一致）：
 *   GET /api/login?user=<账号>&pass=<密码> → {"ok":true,"token":"...","role":"..."}
 * 令牌 12 小时，请求头 X-Cam-Token。必须在后台线程里调（会阻塞）。 */
static bool rc_user_login(const char *host, int port, bool tls,
			  const char *user, const char *pwd,
			  char *msg, size_t msgcap)
{
	char eu[256], ep[640], req[1400], resp[2048];
	rc_sock_t fd;
	size_t total = 0;
	bool ok = false;

	rc_urlenc(user ? user : "", eu, sizeof eu);
	rc_urlenc(pwd ? pwd : "", ep, sizeof ep);

	fd = rc_connect(NULL, host, port, 3, false);
	if (fd == RC_INVALID_SOCK) {
		if (msg && msgcap)
			snprintf(msg, msgcap, "连不上服务端（地址/端口/防火墙）");
		return false;
	}
	if (tls && !rc_tls_attach(fd, host)) {
		RC_CLOSE(fd);
		if (msg && msgcap)
			snprintf(msg, msgcap, "%s", rc_tls_last_reason());
		return false;
	}

	int n = snprintf(req, sizeof(req),
			 "GET /api/login?user=%s&pass=%s HTTP/1.0\r\n"
			 "Host: %s:%d\r\n"
			 "User-Agent: obs-remote-camera/1.2\r\n"
			 "Connection: close\r\n\r\n",
			 eu, ep, host, port);
	if (n > 0 && n < (int)sizeof(req) && rc_io_wr(fd, req, (size_t)n) == n) {
		while (total < sizeof(resp) - 1) {
			rc_ssize_t got = rc_io_rd(fd, resp + total,
						  sizeof(resp) - 1 - total);
			if (got <= 0)
				break;
			total += (size_t)got;
		}
		resp[total] = '\0';
		char *tk = strstr(resp, "\"token\":\"");
		if (tk) {
			tk += 9;
			char tmp[160];
			size_t i = 0;
			while (*tk && *tk != '"' && i < sizeof(tmp) - 1)
				tmp[i++] = *tk++;
			tmp[i] = '\0';
			if (i > 0) {
				pthread_mutex_lock(&g_tok_lock);
				snprintf(g_cam_tok, sizeof(g_cam_tok), "%s", tmp);
				g_cam_tok_ts = (long)time(NULL);
				pthread_mutex_unlock(&g_tok_lock);
				/* 与网页 index.html 对齐：账号令牌同 sessionStorage，
				   只在本次运行有效、不落盘；重启靠属性页存的账号密码自动重登 */
				rc_cred_file_save();   /* 只回写账号密码，令牌不写 */
				blog(LOG_INFO,
				     "[remote-camera] 账号登录成功 %s（令牌 %d 位，仅本次运行有效）",
				     user, (int)i);
				if (msg && msgcap)
					snprintf(msg, msgcap,
						 "已登录账号 %s（令牌 %d 位，本次运行有效）",
						 user, (int)i);
				ok = true;
			}
		} else {
			char *body = strstr(resp, "\r\n\r\n");
			body = body ? body + 4 : "no response";
			blog(LOG_WARNING, "[remote-camera] 账号登录失败 %s → %s", user,
			     body);
			if (msg && msgcap)
				snprintf(msg, msgcap, "账号或密码不对（服务端回：%.80s）",
					 body);
		}
	}
	rc_tls_detach(fd);
	RC_CLOSE(fd);
	return ok;
}

/* 登录一次，两条路都走（就是网页的两套：APP 内置 index.html 用账号，page.html 用控制台口令）：
 *   1. 属性页填了账号 → 先走 /api/login 账号登录（带角色，12 小时）
 *   2. 没账号或账号登不进 → 走 /api/web/login：先空口令（没设密码的机器直接发令牌），
 *      失败再拿属性页那把当控制台登录密码试（8 小时）
 * 只要拿到任意一个令牌就算成功，后续请求两个头一起带。 */
static bool rc_login(const char *host, int port, bool tls)
{
	char user[64], pwd[160], msg[240];
	bool ok = false;

	pthread_mutex_lock(&g_tok_lock);
	snprintf(user, sizeof(user), "%s", g_cam_user);
	snprintf(pwd, sizeof(pwd), "%s", g_cam_pwd);
	pthread_mutex_unlock(&g_tok_lock);

	msg[0] = '\0';

	if (!user[0]) {
		/* 网页 index.html 的登录框第一格就是账号，账号是必填项。
		   插件这边把话说明白，再留口令兜底（page.html 那套只认口令）。 */
		snprintf(msg, sizeof msg,
			 "账号必填：账号那格空着，改配置 / 设备列表都过不了；只填口令只能看画面");
	}

	if (user[0]) {
		char m2[240];
		m2[0] = '\0';
		if (rc_user_login(host, port, tls, user, pwd, m2, sizeof m2))
			ok = true;
		else if (m2[0])
			snprintf(msg, sizeof msg, "%s", m2);
	}

	if (!ok) {
		char m3[240];
		m3[0] = '\0';
		if (rc_web_login_once(host, port, tls, "", m3, sizeof m3)) {
			ok = true;
			if (!msg[0] && m3[0])
				snprintf(msg, sizeof msg, "%s", m3);
		} else if (pwd[0]) {
			/* 这格在账号模式里是账号密码，在网页模式里就是控制台登录密码 */
			char m4[240];
			m4[0] = '\0';
			if (rc_web_login_once(host, port, tls, pwd, m4, sizeof m4)) {
				ok = true;
				if (!msg[0] && m4[0])
					snprintf(msg, sizeof msg, "%s", m4);
			} else if (m4[0]) {
				snprintf(msg, sizeof msg, "%s", m4);
			}
		} else if (m3[0]) {
			snprintf(msg, sizeof msg, "%s", m3);
		}
	}

	if (ok && !user[0]) {
		/* 只有网页令牌：读状态、拉流可以，改配置仍会被 /api/config 拒 */
		snprintf(msg, sizeof msg,
			 "网页令牌已登录（未填账号：改配置 / 设备列表不可用）");
	}
	rc_login_msg(msg[0] ? msg : "登录没成（服务端没回 token）");
	return ok;
}

/* 有令牌就直接用；没有就登录一次 */
static void rc_ensure_login(const char *host, int port, bool tls)
{
	bool has;
	pthread_mutex_lock(&g_tok_lock);
	has = g_cam_tok[0] != '\0' || g_web_tok[0] != '\0';
	pthread_mutex_unlock(&g_tok_lock);
	if (!has)
		rc_login(host, port, tls);
}

/* ---- 设备列表缓存：属性页绝不在 UI 线程上做网络 I/O ----
 *
 * rc_get_properties 跑在 OBS 的 Qt 主线程里。以前这里同步 connect + TLS
 * 握手 + 读 /cameras，链路一旦半死就把整个界面冻在属性页里：窗口空白、
 * 日志只剩 "get_properties 进"、连关都关不掉。现在 UI 只读内存缓存，
 * 真正抓取丢给后台线程；缓存没有就先拿前后摄顶上，属性页永远秒开。
 */
#define RC_CAM_MAX 16

static pthread_mutex_t g_cam_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_cam_names[RC_CAM_MAX][96];
static char g_cam_ids[RC_CAM_MAX][32];
static int g_cam_n = 0;
static char g_cam_url[512] = "";
static uint64_t g_cam_ts = 0;
static bool g_cam_busy = false;

struct rc_cam_job {
	char url[512];
};

/* 一次 /cameras 抓取。返回解析到的条目数（0 = 失败/空）。
 * tls=false 时走明文口，用于 HTTPS 会话读不到字节时的兜底。 */
static int rc_cam_try(const char *host, int port, bool tls,
		      char names[][96], char ids[][32], int max_n)
{
	rc_sock_t fd = rc_connect(NULL, host, port, 2, false);
	char req[2048];
	int len, n = 0;

	if (fd == RC_INVALID_SOCK)
		return 0;

	if (tls && !rc_tls_attach(fd, host)) {
		RC_CLOSE(fd);
		return 0;
	}

	rc_ensure_login(host, port, tls);
	len = snprintf(req, sizeof(req),
		       "GET /cameras HTTP/1.0\r\nHost: %s:%d\r\n"
		       "User-Agent: obs-remote-camera/1.0\r\n"
		       "%s%s%s%s%s"
		       "Connection: close\r\n\r\n",
		       host, port, rc_manifest_header(),
		       rc_tok_header(), rc_web_tok_header(), rc_pass_header(),
		       rc_pair_headers("/cameras"));
	if (len > 0 && len < (int)sizeof(req) &&
	    rc_io_wr(fd, req, (size_t)len) == len) {
		char resp[8192];
		size_t total = 0;
		while (total < sizeof(resp) - 1) {
			rc_ssize_t got = rc_io_rd(fd, resp + total,
						  sizeof(resp) - 1 - total);
			if (got <= 0)
				break;
			total += (size_t)got;
		}
		resp[total] = '\0';

		char *body = strstr(resp, "\r\n\r\n");
		body = body ? body + 4 : resp;

		if (strstr(body, "login required") ||
		    strstr(body, "bad user or password")) {
			rc_tok_clear();
			blog(LOG_WARNING,
			     "[remote-camera] 取设备列表被要求登录，令牌已清除");
			rc_tls_detach(fd);
			RC_CLOSE(fd);
			return 0;
		}

		/* [{"id":"0","facing":"back",...,"label":"后置摄像头"},...] */
		char *q = body;
		while (n < max_n && (q = strstr(q, "\"id\":\"")) != NULL) {
			q += 6;
			char idbuf[32];
			size_t il = 0;
			while (*q && *q != '"' && il < sizeof(idbuf) - 1)
				idbuf[il++] = *q++;
			idbuf[il] = '\0';
			if (!il)
				break;

			char lbuf[96];
			lbuf[0] = '\0';
			char *l = strstr(q, "\"label\":\"");
			char *brace = strchr(q, '}');
			if (l && brace && l < brace) {
				l += 9;
				size_t ll = 0;
				while (*l && *l != '"' &&
				       ll < sizeof(lbuf) - 1)
					lbuf[ll++] = *l++;
				lbuf[ll] = '\0';
			}
			snprintf(ids[n], 32, "%s", idbuf);
			snprintf(names[n], 96, "%s", lbuf);
			n++;
		}
	}

	rc_tls_detach(fd);
	RC_CLOSE(fd);
	return n;
}

static void *rc_cam_fetch_thr(void *arg)
{
	struct rc_cam_job *job = (struct rc_cam_job *)arg;
	char host[128] = "?";
	char path[512];
	int port = 0;
	bool is_http = true;
	bool tls = false;
	char names[RC_CAM_MAX][96];
	char ids[RC_CAM_MAX][32];
	int n = 0;

	memset(names, 0, sizeof(names));
	memset(ids, 0, sizeof(ids));

	if (rc_parse_url(job->url, &is_http, &tls, host, sizeof(host), &port,
			 path, sizeof(path)) == 0 &&
	    is_http) {
		n = rc_cam_try(host, port, tls, names, ids, RC_CAM_MAX);
		if (n == 0 && tls) {
			/* 从前这里会自动退回明文口 12568 拿设备列表。那正是降级攻击
			   想要的结果：攻击者只要让 HTTPS 读不到数据，就能把客户端挤
			   到明文链路上去。设备列表只是元数据，不值得为它破一次
			   pinning。确实想用明文，把地址显式写成 http:// 即可。 */
			blog(LOG_WARNING,
			     "[remote-camera] HTTPS 读不到设备列表；已启用证书 pinning，"
			     "拒绝自动退回明文口（确需明文请显式使用 http:// 地址）");
		}
	}

	pthread_mutex_lock(&g_cam_lock);
	if (n > 0) {
		memcpy(g_cam_names, names, sizeof(g_cam_names));
		memcpy(g_cam_ids, ids, sizeof(g_cam_ids));
		g_cam_n = n;
		snprintf(g_cam_url, sizeof(g_cam_url), "%s", job->url);
		g_cam_ts = os_gettime_ns();
	}
	g_cam_busy = false;
	pthread_mutex_unlock(&g_cam_lock);

	blog(LOG_INFO, "[remote-camera] 服务端设备列表：%s:%d 共 %d 个（后台缓存）",
	     host, port, n);
	bfree(job);
	return NULL;
}

/* 后台刷新：force=false 时 10s 内不重复；同一时刻只跑一个 */
static void rc_cam_kick(const char *url, bool force)
{
	struct rc_cam_job *job;
	pthread_t th;

	if (!url || !*url)
		return;

	pthread_mutex_lock(&g_cam_lock);
	if (g_cam_busy) {
		pthread_mutex_unlock(&g_cam_lock);
		return;
	}
	if (!force && g_cam_ts && strcmp(g_cam_url, url) == 0 &&
	    os_gettime_ns() - g_cam_ts < 10000000000ULL) {
		pthread_mutex_unlock(&g_cam_lock);
		return;
	}
	g_cam_busy = true;
	pthread_mutex_unlock(&g_cam_lock);

	job = bzalloc(sizeof(*job));
	snprintf(job->url, sizeof(job->url), "%s", url);
	if (pthread_create(&th, NULL, rc_cam_fetch_thr, job) != 0) {
		bfree(job);
		pthread_mutex_lock(&g_cam_lock);
		g_cam_busy = false;
		pthread_mutex_unlock(&g_cam_lock);
		return;
	}
	pthread_detach(th);
}

static void rc_fill_cam_list(const char *url, obs_property_t *cam, int timeout_s)
{
	char names[RC_CAM_MAX][96];
	char ids[RC_CAM_MAX][32];
	int n = 0, i;

	UNUSED_PARAMETER(timeout_s);

	if (!cam)
		return;

	obs_property_list_clear(cam);
	obs_property_list_add_string(cam, rc_tr("保持不变"), "");

	pthread_mutex_lock(&g_cam_lock);
	if (url && *url && g_cam_n > 0 && strcmp(g_cam_url, url) == 0) {
		n = g_cam_n;
		memcpy(names, g_cam_names, sizeof(names));
		memcpy(ids, g_cam_ids, sizeof(ids));
	}
	pthread_mutex_unlock(&g_cam_lock);

	if (n == 0) {
		/* 缓存空（刚启动 / 换了地址）：先用前后摄顶上，完整列表由后台取 */
		obs_property_list_add_string(cam, rc_tr("后摄（id 0）"), "0");
		obs_property_list_add_string(cam, rc_tr("前摄（id 1）"), "1");
		rc_cam_kick(url, false);
		return;
	}

	for (i = 0; i < n; i++) {
		char disp[192];
		if (names[i][0])
			snprintf(disp, sizeof(disp), "%s（id %s）", names[i],
				 ids[i]);
		else
			snprintf(disp, sizeof(disp), "id %s", ids[i]);
		obs_property_list_add_string(cam, disp, ids[i]);
	}
	rc_cam_kick(url, false);
}

static bool rc_on_refresh_cam(obs_properties_t *props, obs_property_t *prop,
			      void *data)
{
	UNUSED_PARAMETER(prop);
	UNUSED_PARAMETER(props);
	struct rc_data *ctx = (struct rc_data *)data;
	/* 刷新走后台；这里必须返回 false —— 返回 true 会让 OBS 重建整个
	   属性页，滚动条会一路弹回顶部（点一次跳一次，很难用）。
	   列表在后台刷新完成后，关掉重开设置即可看到最新结果。 */
	rc_cam_kick(ctx ? ctx->url : "", true);
	blog(LOG_INFO, "[remote-camera] 已提交后台刷新设备列表（不重建属性页）");
	return false;
}


/* 从缓冲区里剥出一张完整 JPEG 并解码，循环处理黏包 */
/* multipart/x-mixed-replace 里每帧都带 Content-Length，
   按长度切帧才可靠：手机端 JPEG 带 Exif（APP1 里有缩略图，含自己的 FF D8…FF D9），
   用 SOI/EOI 扫会把缩略图的 EOI 当成整帧结束，切出半张图，解码全失败。 */
static bool rc_memfind(const uint8_t *p, size_t n, const char *pat)
{
	size_t pl = strlen(pat);
	if (n < pl)
		return false;
	for (size_t i = 0; i + pl <= n; i++)
		if (memcmp(p + i, pat, pl) == 0)
			return true;
	return false;
}

static void rc_drain_jpegs(struct rc_data *ctx, uint8_t *buf, size_t *len,
			   int scale_denom)
{
	const char *cl_key = "Content-Length:";
	size_t key_len = strlen(cl_key);

	while (*len > 0) {
		/* 优先走 multipart + Content-Length */
		uint8_t *hd = NULL;
		for (size_t i = 0; i + key_len <= *len; i++) {
			if (memcmp(buf + i, cl_key, key_len) == 0) {
				hd = buf + i;
				break;
			}
		}

		if (hd) {
			size_t hoff = (size_t)(hd - buf);
			long flen = 0;
			size_t k = hoff + key_len;
			while (k < *len && buf[k] == ' ')
				k++;
			bool num_ok = false;
			while (k < *len && buf[k] >= '0' && buf[k] <= '9') {
				flen = flen * 10 + (buf[k] - '0');
				k++;
				num_ok = true;
			}
			if (!num_ok)
				return; /* 头部还没收全 */

			/* 找这一帧头部结束的空行 */
			size_t body = 0;
			bool body_ok = false;
			for (size_t i = k; i + 4 <= *len; i++) {
				if (buf[i] == '\r' && buf[i + 1] == '\n' &&
				    buf[i + 2] == '\r' && buf[i + 3] == '\n') {
					body = i + 4;
					body_ok = true;
					break;
				}
			}
			if (!body_ok)
				return;

			if (flen <= 0 || (size_t)flen > 16u * 1024u * 1024u) {
				/* 长度离谱：丢掉这段头，避免死循环 */
				memmove(buf, buf + body, *len - body);
				*len -= body;
				continue;
			}
			if (*len - body < (size_t)flen)
				return; /* 数据还没收够 */

			ctx->bytes += (size_t)flen;
			rc_push_jpeg(ctx, buf + body, (size_t)flen, scale_denom);

			size_t adv = body + (size_t)flen;
			memmove(buf, buf + adv, *len - adv);
			*len -= adv;
			continue;
		}

		/* 没有 Content-Length（裸流/其它格式）：退回 SOI/EOI 扫描 */
		size_t soi = 0;
		while (soi + 1 < *len && !(buf[soi] == 0xFF && buf[soi + 1] == 0xD8))
			soi++;
		if (soi + 1 >= *len) {
			*len = 0;
			return;
		}
		if (soi > 0) {
			memmove(buf, buf + soi, *len - soi);
			*len -= soi;
		}
		size_t eoi = 2;
		while (eoi + 1 < *len && !(buf[eoi] == 0xFF && buf[eoi + 1] == 0xD9))
			eoi++;
		if (eoi + 1 >= *len)
			return;
		size_t jlen = eoi + 2;
		ctx->bytes += jlen;
		rc_push_jpeg(ctx, buf, jlen, scale_denom);
		memmove(buf, buf + jlen, *len - jlen);
		*len -= jlen;
	}
}

static void rc_nap_log(struct rc_data *ctx, int ms);

/* MJPEG / HTTP 模式 */
/* 网页预览的写法是 /video?t=<时间戳>&wt=<令牌> —— <img> 加不了请求头，
 * 令牌只能挂在查询串上。插件这里照同一套：拉流地址也带上 wt，
 * 这样服务端不管是认头还是认查询串都能放行（网页刷新后插件不会突然掉流）。 */
static void rc_path_with_token(const char *path, char *out, size_t cap)
{
	char tok[160];

	pthread_mutex_lock(&g_tok_lock);
	/* /video 的 wt 只认网页令牌（WebAuth）；账号令牌挂头上就够 */
	snprintf(tok, sizeof(tok), "%s", g_web_tok[0] ? g_web_tok : "");
	pthread_mutex_unlock(&g_tok_lock);

	if (!tok[0] || !path || !*path || strstr(path, "wt=")) {
		snprintf(out, cap, "%s", path ? path : "/");
		return;
	}
	snprintf(out, cap, "%s%swt=%s", path,
		 strchr(path, '?') ? "&" : "?", tok);
}

static void rc_run_http(struct rc_data *ctx, const char *host, int port,
			const char *path, uint32_t gen, bool tls)
{
	rc_sock_t fd = rc_connect(ctx, host, port, ctx->timeout_s, false);
	if (fd == RC_INVALID_SOCK) {
		blog(LOG_WARNING, "[remote-camera] 连不上 %s:%d", host, port);
		return;
	}
	if (tls && !rc_tls_attach(fd, host)) {
		blog(LOG_ERROR, "[remote-camera][TLS] 建链失败，2 秒后重连");
		if (rc_untrack_fd(ctx, fd, false)) RC_CLOSE(fd);
		rc_nap_log(ctx, 2000);
		return;
	}

	char req[8192];
	int n = snprintf(req, sizeof(req),
			 "GET %s HTTP/1.0\r\n"
			 "Host: %s:%d\r\n"
			 "User-Agent: obs-remote-camera/1.0\r\n"
			 "Accept: */*\r\n"
			 "%s%s%s%s"
			 "Connection: close\r\n\r\n",
			 path, host, port, rc_manifest_header(),
			 rc_tok_header(), rc_web_tok_header(), rc_pair_headers(path));
	if (rc_io_wr(fd, req, (size_t)n) != n) {
		blog(LOG_WARNING, "[remote-camera] 发送 HTTP 请求失败");
		if (rc_untrack_fd(ctx, fd, false)) { rc_tls_detach(fd); RC_CLOSE(fd); }
		return;
	}

	blog(LOG_INFO, "[remote-camera] 已连接 %s://%s:%d%s", tls ? "https" : "http",
	     host, port, path);

	size_t cap = 1 << 20, len = 0;
	uint8_t *buf = (uint8_t *)malloc(cap);
	if (!buf) {
		if (rc_untrack_fd(ctx, fd, false)) { rc_tls_detach(fd); RC_CLOSE(fd); }
		return;
	}

	/* 先把响应头吃干净再当流用。
	 *
	 * 服务端拒绝时（入站规则拒绝 / 设备授权没放行 / 签名要求）回的是 HTTP/1.0 200
	 * 加一段 text/html 再关连接；旧代码不认头，直接当裸流扫 SOI，一帧都扫不到就
	 * 静默断开重连，日志里只剩每秒一条「已连接」——黑屏就是这么来的，还看不出
	 * 原因。这里认头、认 Content-Type，不是 multipart 就把正文前 400 字节打出来。 */
	{
		char hh[2048];
		size_t hl = 0;
		bool head_done = false;
		while (ctx->running && hl + 1 < sizeof(hh)) {
			rc_ssize_t r = rc_io_rd(fd, hh + hl, 1);
			if (r <= 0) break;
			hl++;
			if (hl >= 4 && memcmp(hh + hl - 4, "\r\n\r\n", 4) == 0) {
				head_done = true;
				break;
			}
		}
		hh[hl] = 0;
		if (!head_done) {
			blog(LOG_WARNING, "[remote-camera] 响应头不完整（%u 字节）就断了", (unsigned)hl);
			free(buf);
			if (rc_untrack_fd(ctx, fd, false)) { rc_tls_detach(fd); RC_CLOSE(fd); }
			rc_nap_log(ctx, 3000);
			return;
		}
		bool multipart = strstr(hh, "multipart/x-mixed-replace") != NULL;
		if (!multipart) {
			char line[200];
			size_t i = 0;
			while (i < hl && i < sizeof(line) - 1 && hh[i] != '\r' && hh[i] != '\n')
				i++;
			line[i] = 0;
			char body[400];
			size_t bl = 0;
			while (bl + 1 < sizeof(body)) {
				rc_ssize_t r = rc_io_rd(fd, body + bl, 1);
				if (r <= 0) break;
				bl++;
			}
			body[bl] = 0;
			for (size_t k = 0; k < bl; k++)
				if (body[k] == '\r' || body[k] == '\n' || body[k] == '\t') body[k] = ' ';
			blog(LOG_WARNING,
			     "[remote-camera] 服务端没给 MJPEG 流：%s ｜ 正文：%s", line, bl ? body : "(空)");
			free(buf);
			if (rc_untrack_fd(ctx, fd, false)) { rc_tls_detach(fd); RC_CLOSE(fd); }
			rc_nap_log(ctx, 3000);
			return;
		}
	}

	uint64_t stat_t0 = os_gettime_ns();
	size_t stat_bytes = 0;
	uint64_t stat_frames = ctx->frames;
	uint64_t stat_bad = ctx->frames_bad;

	while (ctx->running && ctx->active && ctx->gen == gen) {
		if (len + 65536 > cap) {
			if (cap >= RC_MAX_BUF) {
				blog(LOG_WARNING, "[remote-camera] 缓冲超限，丢数据重来");
				len = 0;
			} else {
				size_t ncap = cap * 2;
				uint8_t *nb = (uint8_t *)realloc(buf, ncap);
				if (!nb)
					break;
				buf = nb;
				cap = ncap;
			}
		}

		rc_ssize_t r = rc_io_rd(fd, buf + len, cap - len);
		if (r <= 0) {
			if (r < 0 && (RC_LASTERR() == RC_EWOULDBLOCK))
				blog(LOG_WARNING, "[remote-camera] 读超时 %ds，重连",
				     ctx->timeout_s);
			break;
		}
		len += (size_t)r;

		rc_drain_jpegs(ctx, buf, &len, ctx->scale_denom);

		/* 每秒一行取流速率：区分「服务端发得慢」还是「本地解码慢」 */
		stat_bytes += (size_t)r;
		uint64_t now = os_gettime_ns();
		if (now - stat_t0 >= 1000000000ULL) {
			uint64_t fr = ctx->frames - stat_frames;
			double dec_ms = ctx->dec_cnt
						? (double)ctx->dec_ns /
							  (double)ctx->dec_cnt / 1e6
						: 0.0;
			ctx->dec_ns = 0;
			ctx->dec_cnt = 0;
			blog(LOG_INFO,
			     "[remote-camera][STAT] %.1fs 读到 %.1f KB / %llu 帧（%.1f fps），坏帧 %llu，解码 %.1f ms/帧，残余缓冲 %zu KB",
			     (double)(now - stat_t0) / 1e9,
			     (double)stat_bytes / 1024.0,
			     (unsigned long long)fr,
			     (unsigned long long)(ctx->frames_bad - stat_bad),
			     (double)fr * 1e9 / (double)(now - stat_t0), dec_ms,
			     len / 1024);
			blog(LOG_INFO,
			     "[remote-camera][OUT] 累计输出 %llu 次，OBS 侧宽高 %u x %u",
			     (unsigned long long)ctx->out_frames,
			     (unsigned)obs_source_get_width(ctx->source),
			     (unsigned)obs_source_get_height(ctx->source));
			stat_t0 = now;
			stat_bytes = 0;
			stat_frames = ctx->frames;
		}
	}

	free(buf);
	if (rc_untrack_fd(ctx, fd, false)) { rc_tls_detach(fd); RC_CLOSE(fd); }
}

/* 裸 TCP 长度前缀模式：[4 字节大端长度][JPEG] */
static void rc_run_tcp(struct rc_data *ctx, const char *host, int port,
		       uint32_t gen)
{
	rc_sock_t fd = rc_connect(ctx, host, port, ctx->timeout_s, false);
	if (fd == RC_INVALID_SOCK) {
		blog(LOG_WARNING, "[remote-camera] 连不上 %s:%d", host, port);
		return;
	}

	blog(LOG_INFO, "[remote-camera] 已连接 tcp://%s:%d", host, port);

	uint8_t *payload = NULL;
	size_t payload_cap = 0;

	while (ctx->running && ctx->active && ctx->gen == gen) {
		uint8_t hdr[4];
		size_t got = 0;
		while (got < 4 && ctx->running && ctx->active && ctx->gen == gen) {
			rc_ssize_t r = rc_io_rd(fd, hdr + got, 4 - got);
			if (r <= 0)
				goto done;
			got += (size_t)r;
		}

		uint32_t flen = ((uint32_t)hdr[0] << 24) | ((uint32_t)hdr[1] << 16) |
				((uint32_t)hdr[2] << 8) | (uint32_t)hdr[3];
		if (flen == 0 || flen > RC_MAX_BUF) {
			blog(LOG_WARNING, "[remote-camera] 帧长度异常 %u，断线", flen);
			break;
		}

		if (flen > payload_cap) {
			uint8_t *np = (uint8_t *)realloc(payload, flen);
			if (!np)
				break;
			payload = np;
			payload_cap = flen;
		}

		size_t need = flen, off = 0;
		while (off < need && ctx->running && ctx->active && ctx->gen == gen) {
			rc_ssize_t r = rc_io_rd(fd, payload + off, need - off);
			if (r <= 0)
				goto done;
			off += (size_t)r;
		}

		ctx->bytes += flen;
		rc_push_jpeg(ctx, payload, flen, ctx->scale_denom);
	}

done:
	free(payload);
	if (rc_untrack_fd(ctx, fd, false)) { rc_tls_detach(fd); RC_CLOSE(fd); }
}

/* ---------------- 服务端日志转发 ---------------- */

/*
 * 主动连服务端的 /api/log/stream（纯文本长连接），逐行转发：
 *   - 写进 OBS 日志（blog）
 *   - 同时写 stderr，OBS 从终端启动时直接滚在 Termux 里
 * 断线后每 3 秒重连一次，直到源被关闭。
 */
static bool rc_is_error_line(const char *s)
{
	static const char *kw[] = {
		"报错", "异常", "错误", "失败", "崩溃", "看门狗", "重开采集",
		"无新帧", "ERROR", "Error", "Exception", "exception", "failed",
		"FAIL", " E/", " W/"
	};
	for (size_t i = 0; i < sizeof(kw) / sizeof(kw[0]); i++)
		if (strstr(s, kw[i]))
			return true;
	return false;
}

/* 退避等待：只受 running 打断。
 *
 * 以前这里还看 log_wanted，原本想问的是「日志转发关掉时别干等」——可这个函数
 * 是所有取流/音频线程共用的退避，而 log_wanted 默认 false，于是它们的重连退避
 * 全变成零等待：连接一失败就立刻再连，13ms 一轮，日志刷屏、CPU 打满、画面不刷新。
 * 日志线程要的「可打断」单独用 rc_nap_log_nw。 */
static void rc_nap_log(struct rc_data *ctx, int ms)
{
	int step = 100;
	for (int t = 0; t < ms && ctx->running; t += step)
		os_sleep_ms(step);
}

/* 日志线程专用：关掉日志转发时立刻返回，不必等满重连间隔 */
static void rc_nap_log_nw(struct rc_data *ctx, int ms)
{
	int step = 100;
	for (int t = 0; t < ms && ctx->running && ctx->log_wanted; t += step)
		os_sleep_ms(step);
}

static void *rc_log_thread(void *param)
{
	struct rc_data *ctx = (struct rc_data *)param;
	char line[1024];
	size_t linelen = 0;
	char last_ts[24] = "";

	while (ctx->running) {
		if (!ctx->log_wanted) {
			/* 这里不能用 rc_nap_log：它一进来就发现 log_wanted=false 直接返回，
			   会变成 100% CPU 的空转。未开启时老老实实睡 100ms。 */
			os_sleep_ms(100);
			continue;
		}
		bool is_http = true;
		bool tls = false;
		char host[256] = {0};
		char path[256] = {0};
		char url[512];
		int port = 0;

		pthread_mutex_lock(&ctx->lock);
		snprintf(url, sizeof(url), "%s", ctx->url);
		pthread_mutex_unlock(&ctx->lock);

		if (rc_parse_url(url, &is_http, &tls, host, sizeof(host), &port, path,
				 sizeof(path)) != 0 ||
		    !is_http || port <= 0) {
			rc_nap_log_nw(ctx, 3000);
			continue;
		}

		rc_sock_t fd = rc_connect(ctx, host, port, 5, true);
		if (fd == RC_INVALID_SOCK) {
			rc_nap_log_nw(ctx, 3000);
			continue;
		}
		if (tls && !rc_tls_attach(fd, host)) {
			blog(LOG_ERROR, "[remote-camera][TLS] 日志流建链失败");
			if (rc_untrack_fd(ctx, fd, true)) RC_CLOSE(fd);
			rc_nap_log_nw(ctx, 3000);
			continue;
		}
		rc_set_recv_timeout(fd, 30); /* 服务端只在有日志时才发数据，超时太短会一直重连 */

		char req[8192];
		snprintf(req, sizeof req,
			 "GET /api/log/stream HTTP/1.1\r\n"
			 "Host: camstream\r\n"
			 "User-Agent: obs-remote-camera/1.0\r\n"
			 "%s%s%sAccept: text/plain\r\n"
			 "Connection: close\r\n\r\n",
			 rc_manifest_header(), rc_tok_header(), rc_web_tok_header());
		if (rc_io_wr(fd, req, strlen(req)) <= 0) {
			if (rc_untrack_fd(ctx, fd, true)) { rc_tls_detach(fd); RC_CLOSE(fd); }
			rc_nap_log_nw(ctx, 3000);
			continue;
		}

		blog(LOG_INFO, "[remote-camera] 日志流已连上 %s:%d", host, port);

		bool in_header = true;
		int nl = 0;
		linelen = 0;

		char buf[4096];
		while (ctx->running && ctx->log_wanted) {
			rc_ssize_t n = rc_io_rd(fd, buf, sizeof(buf));
			if (n <= 0)
				break;
			for (rc_ssize_t i = 0; i < n; i++) {
				char c = buf[i];
				if (in_header) {
					if (c == '\n') {
						if (++nl >= 2) {
							in_header = false;
							nl = 0;
						}
					} else if (c != '\r') {
						nl = 0;
					}
					continue;
				}
				if (c == '\n') {
					line[linelen] = '\0';
					if (linelen > 0) {
						bool dup = false;
						if (linelen >= 18 && line[2] == '-' &&
						    line[5] == ' ' && line[8] == ':') {
							char ts[24];
							memset(ts, 0, sizeof(ts));
							memcpy(ts, line, 18);
							if (last_ts[0] &&
							    strcmp(ts, last_ts) <= 0)
								dup = true;
							else
								memcpy(last_ts, ts, 19);
						}
						if (!dup && (!ctx->log_err_only ||
							     rc_is_error_line(line))) {
							blog(LOG_INFO,
							     "[camstream] %s", line);
							fprintf(stderr,
								"[camstream] %s\n",
								line);
						}
					}
					linelen = 0;
				} else if (c != '\r' &&
					   linelen < sizeof(line) - 1) {
					line[linelen++] = c;
				}
			}
		}

		if (rc_untrack_fd(ctx, fd, true)) { rc_tls_detach(fd); RC_CLOSE(fd); }
		if (ctx->running && ctx->log_wanted)
			blog(LOG_DEBUG, "[remote-camera] 日志流断开，1 秒后重连");
		rc_nap_log(ctx, 1000);
	}
	blog(LOG_INFO, "[remote-camera] 日志线程退出");
	rc_release(ctx);
	return NULL;
}

static void *rc_thread(void *param)
{
	struct rc_data *ctx = (struct rc_data *)param;

	while (ctx->running) {
		if (!ctx->active) {
			os_sleep_ms(100);
			continue;
		}

		char url[512];
		uint32_t gen;
		pthread_mutex_lock(&ctx->lock);
		snprintf(url, sizeof(url), "%s", ctx->url);
		gen = ctx->gen;
		pthread_mutex_unlock(&ctx->lock);

		if (url[0]) {
			bool is_http = true;
			bool tls = false;
			char host[300], path[256];
			int port = 0;

			if (rc_parse_url(url, &is_http, &tls, host, sizeof(host), &port,
					 path, sizeof(path)) == 0) {
				if (is_http) {
					char path2[512];
					rc_path_with_token(path, path2, sizeof(path2));
					rc_run_http(ctx, host, port, path2, gen, tls);
				} else {
					rc_run_tcp(ctx, host, port, gen);
				}
			} else {
				blog(LOG_ERROR, "[remote-camera] 地址无效：%s", url);
			}
		}

		/* url 变了就跳过退避，立刻用新地址重连 */
		if (ctx->gen != gen)
			continue;

		/* 2 秒退避，避免服务端没起来时刷屏（可被 active/running 打断） */
		for (int i = 0; i < 20 && ctx->running && ctx->active; i++)
			os_sleep_ms(100);
	}

	blog(LOG_INFO, "[remote-camera] 取流线程退出");
	rc_release(ctx);
	return NULL;
}

/* 常驻线程：只在 create 时创建、destroy 时回收。
   activate/deactivate/update 一律只改标志位并把阻塞的 socket 打断，
   绝不在 UI 线程里 pthread_join —— 那是前面几轮卡死的共同根因。 */
static void rc_thread_ensure(struct rc_data *ctx)
{
	if (ctx->thread_valid || ctx->doomed)
		return;
	ctx->running = true;
	rc_retain(ctx);
	if (pthread_create(&ctx->thread, NULL, rc_thread, ctx) == 0) {
		ctx->thread_valid = true;
		blog(LOG_INFO, "[remote-camera] 取流线程已创建 url=%s", ctx->url);
	} else {
		rc_release(ctx);
		blog(LOG_ERROR, "[remote-camera] 取流线程创建失败");
	}
}

/* 让线程立刻回到主循环重读 url（不 join） */
static void rc_thread_resync(struct rc_data *ctx)
{
	rc_thread_ensure(ctx);
	rc_kill_fd(ctx, false);
	blog(LOG_INFO, "[remote-camera][UI] deactivate 出");
}

/* ---------------- obs 接口 ---------------- */

struct rc_tr_entry {
	const char *zh, *en, *ru, *fr, *ja, *de, *es, *pt;
};

/* 全部界面文案：中 / 英 / 俄 / 法 / 日 / 德 / 西 / 葡 */
static const struct rc_tr_entry RC_TR_TAB[] = {
	{"服务端地址（http://ip:8080/video 或 tcp://ip:9000）",
	 "Server URL (http://ip:8080/video or tcp://ip:9000)",
	 "Адрес сервера (http://ip:8080/video или tcp://ip:9000)",
	 "Adresse du serveur (http://ip:8080/video ou tcp://ip:9000)",
	 "サーバー URL（http://ip:8080/video または tcp://ip:9000）",
	 "Server-URL (http://ip:8080/video oder tcp://ip:9000)",
	 "Dirección del servidor (http://ip:8080/video o tcp://ip:9000)",
	 "Endereço do servidor (http://ip:8080/video ou tcp://ip:9000)"},
	{"主动抓服务端日志（/api/log/stream）→ 打到 OBS 日志和 Termux 终端",
	 "Pull server log (/api/log/stream) → OBS log and terminal",
	 "Тянуть журнал сервера (/api/log/stream) → в журнал OBS и терминал",
	 "Récupérer le journal du serveur (/api/log/stream) → journal OBS et terminal",
	 "サーバーログを取得（/api/log/stream）→ OBS ログとターミナルへ",
	 "Server-Log abrufen (/api/log/stream) → OBS-Log und Terminal",
	 "Traer el registro del servidor (/api/log/stream) → registro de OBS y terminal",
	 "Puxar o log do servidor (/api/log/stream) → log do OBS e terminal"},
	{"只输出错误（过滤掉状态类日志，只看报错/异常/失败/看门狗）",
	 "Errors only (drop status lines, keep errors/exceptions/watchdog)",
	 "Только ошибки (без статусных строк: ошибки/исключения/сбои/вотчдог)",
	 "Erreurs uniquement (sans les lignes d’état : erreurs/exceptions/échecs/watchdog)",
	 "エラーのみ（状態行を除外し、エラー/例外/失敗/ウォッチドッグだけ表示）",
	 "Nur Fehler (Statuszeilen ausblenden, nur Fehler/Ausnahmen/Abstürze/Watchdog)",
	 "Solo errores (oculta líneas de estado; errores/excepciones/fallos/watchdog)",
	 "Só erros (oculta linhas de status; erros/exceções/falhas/watchdog)"},
	{"解码缩放",
	 "Decode scale",
	 "Масштаб декодирования",
	 "Échelle de décodage",
	 "デコード倍率",
	 "Dekodier-Skalierung",
	 "Escala de decodificación",
	 "Escala de decodificação"},
	{"1/1（原尺寸，最清晰也最吃 CPU）",
	 "1/1 (native, sharpest, heaviest)",
	 "1/1 (нативно, чётче всего и тяжелее для CPU)",
	 "1/1 (native, la plus nette et la plus lourde)",
	 "1/1（原寸・最も精細／最も CPU 負荷大）",
	 "1/1 (nativ, schärfste und CPU-lastigste)",
	 "1/1 (nativa, la más nítida y la que más CPU consume)",
	 "1/1 (nativa, mais nítida e mais pesada)"},
	{"1/2（推荐）",
	 "1/2 (recommended)",
	 "1/2 (рекомендуется)",
	 "1/2 (recommandé)",
	 "1/2（推奨）",
	 "1/2 (empfohlen)",
	 "1/2 (recomendado)",
	 "1/2 (recomendado)"},
	{"1/4（省 CPU）",
	 "1/4 (lighter CPU)",
	 "1/4 (легче для CPU)",
	 "1/4 (plus léger pour le CPU)",
	 "1/4（CPU 負荷を抑える）",
	 "1/4 (weniger CPU)",
	 "1/4 (menos CPU)",
	 "1/4 (menos CPU)"},
	{"1/8（最省）",
	 "1/8 (lightest)",
	 "1/8 (самый лёгкий)",
	 "1/8 (le plus léger)",
	 "1/8（最も軽い）",
	 "1/8 (leichteste)",
	 "1/8 (la más ligera)",
	 "1/8 (mais leve)"},
	{"读超时（秒）",
	 "Read timeout (s)",
	 "Тайм-аут чтения (с)",
	 "Délai de lecture (s)",
	 "読み取りタイムアウト（秒）",
	 "Lese-Timeout (s)",
	 "Tiempo de espera de lectura (s)",
	 "Tempo limite de leitura (s)"},
	{"服务端：摄像头",
	 "Server: camera",
	 "Сервер: камера",
	 "Serveur : caméra",
	 "サーバー：カメラ",
	 "Server: Kamera",
	 "Servidor: cámara",
	 "Servidor: câmera"},
	{"后摄（id 0）",
	 "Back (id 0)",
	 "Задняя (id 0)",
	 "Arrière (id 0)",
	 "背面（id 0）",
	 "Hinten (id 0)",
	 "Trasera (id 0)",
	 "Traseira (id 0)"},
	{"前摄（id 1）",
	 "Front (id 1)",
	 "Передняя (id 1)",
	 "Avant (id 1)",
	 "前面（id 1）",
	 "Vorne (id 1)",
	 "Delantera (id 1)",
	 "Frontal (id 1)"},
	{"服务端：分辨率",
	 "Server: resolution",
	 "Сервер: разрешение",
	 "Serveur : résolution",
	 "サーバー：解像度",
	 "Server: Auflösung",
	 "Servidor: resolución",
	 "Servidor: resolução"},
	{"最高（max）",
	 "Max",
	 "Максимум (max)",
	 "Max",
	 "最大（max）",
	 "Maximum (max)",
	 "Máx.",
	 "Máx."},
	{"服务端：JPEG 质量",
	 "Server: JPEG quality",
	 "Сервер: качество JPEG",
	 "Serveur : qualité JPEG",
	 "サーバー：JPEG 品質",
	 "Server: JPEG-Qualität",
	 "Servidor: calidad JPEG",
	 "Servidor: qualidade JPEG"},
	{"服务端：采集模式",
	 "Server: capture mode",
	 "Сервер: режим захвата",
	 "Serveur : mode de capture",
	 "サーバー：撮影モード",
	 "Server: Aufnahmemodus",
	 "Servidor: modo de captura",
	 "Servidor: modo de captura"},
	{"yuv（App 内转码，稳）",
	 "yuv (in-app transcode, stable)",
	 "yuv (перекодирование в приложении, стабильно)",
	 "yuv (transcodage dans l’app, stable)",
	 "yuv（アプリ内で変換・安定）",
	 "yuv (Transkodierung in der App, stabil)",
	 "yuv (transcodificación en la app, estable)",
	 "yuv (transcodificação no app, estável)"},
	{"jpeg（HAL 直出，部分机型会崩）",
	 "jpeg (direct HAL, may crash on some phones)",
	 "jpeg (напрямую из HAL, на части телефонов падает)",
	 "jpeg (direct du HAL, plante sur certains téléphones)",
	 "jpeg（HAL 直接・一部機種で落ちる）",
	 "jpeg (direkt aus HAL, stürzt auf manchen Geräten ab)",
	 "jpeg (directo del HAL, puede fallar en algunos móviles)",
	 "jpeg (direto do HAL, pode travar em alguns aparelhos)"},
	{"服务端：帧率上限",
	 "Server: FPS limit",
	 "Сервер: предел кадр/с",
	 "Serveur : limite i/s",
	 "サーバー：fps 上限",
	 "Server: FPS-Limit",
	 "Servidor: límite de FPS",
	 "Servidor: limite de FPS"},
	{"服务端：画面方向",
	 "Server: rotation",
	 "Сервер: ориентация",
	 "Serveur : orientation",
	 "サーバー：向き",
	 "Server: Ausrichtung",
	 "Servidor: orientación",
	 "Servidor: orientação"},
	{"自动（按传感器）",
	 "Auto (sensor)",
	 "Авто (по датчику)",
	 "Auto (capteur)",
	 "自動（センサー）",
	 "Auto (Sensor)",
	 "Auto (sensor)",
	 "Auto (sensor)"},
	{"90° 顺时针",
	 "90° clockwise",
	 "90° по часовой",
	 "90° horaire",
	 "90° 時計回り",
	 "90° im Uhrzeigersinn",
	 "90° horario",
	 "90° horário"},
	{"270° 顺时针",
	 "270° clockwise",
	 "270° по часовой",
	 "270° horaire",
	 "270° 時計回り",
	 "270° im Uhrzeigersinn",
	 "270° horario",
	 "270° horário"},
	{"保持不变",
	 "Keep unchanged",
	 "Не менять",
	 "Inchangé",
	 "変更しない",
	 "Unverändert",
	 "Sin cambios",
	 "Manter"},
	{"Camera Streaming Service · 作者：沈诗淳（xxjsynjd）\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · by 沈诗淳 (xxjsynjd)\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · автор: 沈诗淳 (xxjsynjd)\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · par 沈诗淳 (xxjsynjd)\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · 作者：沈诗淳（xxjsynjd）\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · von 沈诗淳 (xxjsynjd)\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · por 沈诗淳 (xxjsynjd)\ngithub.com/xxjsynjd/CamStream",
	 "Camera Streaming Service · por 沈诗淳 (xxjsynjd)\ngithub.com/xxjsynjd/CamStream"},
	{"http:// 走 MJPEG（兼容 IP Webcam / mjpg-streamer）；tcp:// 走 [4字节长度][JPEG] 裸帧。下面几项直接调服务端的 /api/config，改完服务端会重启采集，画面断一两秒后自动重连。",
	 "http:// streams MJPEG (works with IP Webcam / mjpg-streamer); tcp:// streams [4-byte length][JPEG] raw frames. The items below post to the server's /api/config; the server restarts capture and the feed reconnects in a second or two.",
	 "http:// — MJPEG (совместимо с IP Webcam / mjpg-streamer); tcp:// — сырые кадры [4 байта длины][JPEG]. Пункты ниже пишут в /api/config сервера; сервер перезапускает захват, поток переподключается через секунду-две.",
	 "http:// diffuse du MJPEG (compatible IP Webcam / mjpg-streamer) ; tcp:// diffuse des images brutes [4 octets de longueur][JPEG]. Les réglages ci-dessous écrivent dans /api/config du serveur ; le serveur relance la capture et le flux se reconnecte en une ou deux secondes.",
	 "http:// は MJPEG（IP Webcam / mjpg-streamer 互換）、tcp:// は [4 バイト長][JPEG] の生フレーム。以下の項目はサーバーの /api/config を直接叩きます。変更後サーバーが撮影を再起動し、1〜2 秒で自動再接続します。",
	 "http:// nutzt MJPEG (kompatibel zu IP Webcam / mjpg-streamer); tcp:// nutzt rohe Frames als [4-Byte-Länge][JPEG]. Die Einträge unten schreiben in /api/config des Servers; der Server startet die Aufnahme neu, der Stream verbindet sich nach ein bis zwei Sekunden wieder.",
	 "http:// transmite MJPEG (compatible con IP Webcam / mjpg-streamer); tcp:// transmite fotogramas crudos [4 bytes de longitud][JPEG]. Los ajustes de abajo escriben en /api/config del servidor; el servidor reinicia la captura y el flujo se reconecta en uno o dos segundos.",
	 "http:// envia MJPEG (compatível com IP Webcam / mjpg-streamer); tcp:// envia quadros crus [4 bytes de tamanho][JPEG]. Os itens abaixo gravam em /api/config do servidor; o servidor reinicia a captura e o fluxo reconecta em um ou dois segundos."},
	{"Camera Streaming Service — OBS 摄像头拉流源（MJPEG over HTTP / 长度前缀 TCP）",
	 "Camera Streaming Service — OBS camera source (MJPEG over HTTP / length-prefixed TCP)",
	 "Camera Streaming Service — источник камеры для OBS (MJPEG over HTTP / TCP с префиксом длины)",
	 "Camera Streaming Service — source caméra pour OBS (MJPEG sur HTTP / TCP avec préfixe de longueur)",
	 "Camera Streaming Service — OBS 用カメラ取り込みソース（MJPEG over HTTP / 長さ前置 TCP）",
	 "Camera Streaming Service — OBS-Kameraquelle (MJPEG über HTTP / längenpräfixiertes TCP)",
	 "Camera Streaming Service — fuente de cámara para OBS (MJPEG por HTTP / TCP con prefijo de longitud)",
	 "Camera Streaming Service — fonte de câmera para OBS (MJPEG via HTTP / TCP com prefixo de tamanho)"},
};

/* 界面语言索引：0 中文 1 英文 2 俄文 3 法文 4 日文 5 德文 6 西文 7 葡文 */
static int rc_lang(void)
{
	const char *loc = obs_get_locale();
	if (!loc || !loc[0])
		loc = getenv("LANG");
	if (!loc || !loc[0])
		return 1;
	if (!strncmp(loc, "zh", 2)) return 0;
	if (!strncmp(loc, "ru", 2)) return 2;
	if (!strncmp(loc, "fr", 2)) return 3;
	if (!strncmp(loc, "ja", 2)) return 4;
	if (!strncmp(loc, "de", 2)) return 5;
	if (!strncmp(loc, "es", 2)) return 6;
	if (!strncmp(loc, "pt", 2)) return 7;
	return 1;
}

/* 按中文原文查表，取当前语言；查不到就原样返回中文。 */
static const char *rc_tr(const char *zh)
{
	int i = rc_lang();
	int n = (int)(sizeof(RC_TR_TAB) / sizeof(RC_TR_TAB[0]));
	for (int k = 0; k < n; k++) {
		if (strcmp(RC_TR_TAB[k].zh, zh) != 0)
			continue;
		const char *s = RC_TR_TAB[k].en;
		switch (i) {
		case 0: s = RC_TR_TAB[k].zh; break;
		case 2: s = RC_TR_TAB[k].ru; break;
		case 3: s = RC_TR_TAB[k].fr; break;
		case 4: s = RC_TR_TAB[k].ja; break;
		case 5: s = RC_TR_TAB[k].de; break;
		case 6: s = RC_TR_TAB[k].es; break;
		case 7: s = RC_TR_TAB[k].pt; break;
		}
		if (!s || !s[0]) s = RC_TR_TAB[k].en;
		return s;
	}
	return zh;
}

static const char *rc_get_name(void *unused)
{
	UNUSED_PARAMETER(unused);
	return "Camera Streaming Service";
}

/* 每块 1024 帧（48k/2ch/16bit = 4096 字节），约 21 ms */
#define RC_AUDIO_CHUNK 4096

static uint64_t rc_aud_base = 0;
static uint64_t rc_aud_frames = 0;
static uint64_t rc_aud_bytes = 0;
static uint64_t rc_aud_tick_ns = 0;
static int rc_aud_psh = 0;

static void rc_audio_push(struct rc_data *ctx, uint8_t *p, int bytes)
{
	pthread_mutex_lock(&ctx->lock);
	obs_source_t *src = ctx->source;
	pthread_mutex_unlock(&ctx->lock);
	if (!src)
		return;
	int frames = bytes / 4;
	if (frames <= 0)
		return;

	short *sm = (short *)p;
	double g = ctx->audio_gain;
	if (g <= 0.0)
		return;
	if (g != 1.0) {
		for (int i = 0; i < frames * 2; i++) {
			double v = sm[i] * g;
			if (v > 32767.0) v = 32767.0;
			if (v < -32768.0) v = -32768.0;
			sm[i] = (short)v;
		}
	}

	struct obs_source_audio a;
	memset(&a, 0, sizeof(a));
	a.data[0] = p;
	a.frames = (uint32_t)frames;
	a.speakers = SPEAKERS_STEREO;
	a.format = AUDIO_FORMAT_16BIT;
	a.samples_per_sec = 48000;
	if (!rc_aud_base)
		rc_aud_base = os_gettime_ns();
	a.timestamp = rc_aud_base + (uint64_t)(rc_aud_frames * 1000000000ULL / 48000ULL);
	obs_source_output_audio(src, &a);
	rc_aud_frames += frames;
	rc_aud_bytes += bytes;
	rc_aud_psh++;

	uint64_t now = os_gettime_ns();
	if (!rc_aud_tick_ns)
		rc_aud_tick_ns = now;
	if (now - rc_aud_tick_ns >= 1000000000ULL) {
		rc_aud_tick_ns = now;
		/* 每秒对一次表：按帧数算出的时间与真实时钟差过 500 ms 就重设基准。
		   这样即使中途卡顿、丢帧，时间轴也不会慢慢漂到 OBS 的丢弃线之外。 */
		uint64_t span = (uint64_t)(rc_aud_frames * 1000000000ULL / 48000ULL);
		int64_t drift = (int64_t)(now - (rc_aud_base + span));
		if (drift > 500000000LL || drift < -500000000LL)
			rc_aud_base = (now > span) ? now - span : 0;
		blog(LOG_INFO,
		     "[remote-camera] 音频喂入：本秒 %d 块，累计 %.2f MB / %llu 帧，mixers=0x%x",
		     rc_aud_psh, (double)rc_aud_bytes / 1048576.0,
		     (unsigned long long)rc_aud_frames,
		     (unsigned)obs_source_get_audio_mixers(src));
		rc_aud_psh = 0;
	}
}

/* 拉 /api/audio 裸 PCM 的常驻线程：audio_on 决定连不连 */
static void *rc_audio_thread(void *param)
{
	struct rc_data *ctx = (struct rc_data *)param;
	uint8_t *buf = (uint8_t *)malloc(RC_AUDIO_CHUNK * 4);
	uint8_t *hdr = (uint8_t *)malloc(RC_AUDIO_CHUNK);
	if (!buf || !hdr) {
		free(buf);
		free(hdr);
		rc_release(ctx);
		return NULL;
	}

	while (ctx->running) {
		if (!ctx->audio_on) {
			rc_nap_log(ctx, 300);
			continue;
		}

		char host[300], path[300];
		int port = 0;
		bool is_http = true, tls = false;
		const char *src = ctx->audio_url[0] ? ctx->audio_url : ctx->url;
		if (rc_parse_url(src, &is_http, &tls, host, sizeof(host), &port,
				 path, sizeof(path)) != 0 || !is_http) {
			rc_nap_log(ctx, 1000);
			continue;
		}

		rc_sock_t fd = rc_connect(ctx, host, port, ctx->timeout_s, false);
		if (fd == RC_INVALID_SOCK) {
			rc_nap_log(ctx, 1000);
			continue;
		}
		rc_track_audio(ctx, fd);
		/* 新连接：音频时间戳从头对齐。
		   这两个是全局静态量，跨重连不清零的话，App 重启造成的空档
		   不会被补进时间轴，累计时间越落越后，OBS 输出端会把这些音频
		   当作「过期」整块丢掉 —— 而监听那条路不校验时间戳，照样能听见，
		   于是就成了「监听有声音、录制没声音」。 */
		rc_aud_base = 0;
		rc_aud_frames = 0;
		if (tls && !rc_tls_attach(fd, host)) {
			rc_untrack_audio(ctx, fd);
			RC_CLOSE(fd);
			rc_nap_log(ctx, 2000);
			continue;
		}

		char req[8192];
		int n = snprintf(req, sizeof(req),
				 "GET /api/audio HTTP/1.0\r\n"
				 "Host: %s:%d\r\n"
				 "User-Agent: obs-remote-camera/1.0\r\n"
				 "Accept: audio/L16\r\n"
				 "%s%s%s%s"
				 "Connection: close\r\n\r\n",
				 host, port, rc_manifest_header(),
				 rc_tok_header(), rc_web_tok_header(),
				 rc_pair_headers("/api/audio"));
		if (n <= 0 || rc_io_wr(fd, req, (size_t)n) != n) {
			rc_untrack_audio(ctx, fd);
			rc_tls_detach(fd);
			RC_CLOSE(fd);
			blog(LOG_WARNING, "[remote-camera] 音频请求发送失败 %s:%d，1 秒后重连", host, port);
			rc_nap_log(ctx, 1000);
			continue;
		}

		int hlen = 0, ok = 0;
		while (ctx->running && ctx->audio_on) {
			if (hlen >= RC_AUDIO_CHUNK - 1)
				break;
			rc_ssize_t r = rc_io_rd(fd, hdr + hlen, RC_AUDIO_CHUNK - 1 - hlen);
			if (r <= 0)
				break;
			hlen += (int)r;
			hdr[hlen] = 0;
			if (strstr((char *)hdr, "\r\n\r\n")) {
				ok = 1;
				break;
			}
		}
		if (!ok) {
			rc_untrack_audio(ctx, fd);
			rc_tls_detach(fd);
			RC_CLOSE(fd);
			rc_nap_log(ctx, 1000);
			continue;
		}
		char *body = strstr((char *)hdr, "\r\n\r\n");
		if (body) {
			body += 4;
			int bl = (int)(hlen - (body - (char *)hdr));
			if (bl >= 4) {
				int use = bl - (bl % 4);
				rc_audio_push(ctx, (uint8_t *)body, use);
			}
		}

		blog(LOG_INFO, "[remote-camera] 音频流已连上 %s:%d", host, port);
		int have = 0;
		uint64_t bytes = 0;
		while (ctx->running && ctx->audio_on) {
			rc_ssize_t r = rc_io_rd(fd, buf + have, (size_t)(RC_AUDIO_CHUNK * 4 - have));
			if (r <= 0)
				break;
			have += (int)r;
			bytes += (size_t)r;
			while (have >= RC_AUDIO_CHUNK) {
				rc_audio_push(ctx, buf, RC_AUDIO_CHUNK);
				memmove(buf, buf + RC_AUDIO_CHUNK, (size_t)(have - RC_AUDIO_CHUNK));
				have -= RC_AUDIO_CHUNK;
			}
		}
		blog(LOG_INFO, "[remote-camera] 音频流断开（收到 %.1f KB）", bytes / 1024.0);

		rc_untrack_audio(ctx, fd);
		rc_tls_detach(fd);
		RC_CLOSE(fd);
	}

	free(buf);
	free(hdr);
	rc_release(ctx);
	return NULL;
}

/* ---- 账号密码统一入口（1.8.13）----
 * 以前这段只写在 rc_create 里，于是：新建源时账号是空的 → 之后在属性页填
 * 账号密码点确定，走的是 rc_update，压根不经过这里 → g_cam_user 永远空 →
 * 界面永远「账号未设置」，登录请求也永远不会发。这是真 bug。 */
static void rc_creds_apply(struct rc_data *ctx, obs_data_t *settings)
{
	rc_cred_file_load();
	const char *cu = obs_data_get_string(settings, "cfg_user");
	const char *cp = obs_data_get_string(settings, "cfg_pwd");
	if (cu && *cu)
		snprintf(ctx->cfg_user, sizeof(ctx->cfg_user), "%.63s", cu);
	if (cp && *cp)
		snprintf(ctx->cfg_pwd, sizeof(ctx->cfg_pwd), "%.159s", cp);
	if (!ctx->cfg_user[0]) {
		pthread_mutex_lock(&g_tok_lock);
		snprintf(ctx->cfg_user, sizeof(ctx->cfg_user), "%s", g_cam_user);
		snprintf(ctx->cfg_pwd, sizeof(ctx->cfg_pwd), "%s", g_cam_pwd);
		pthread_mutex_unlock(&g_tok_lock);
	}
	bool cred_changed = strcmp(ctx->cfg_user, g_cam_user) != 0 ||
			    strcmp(ctx->cfg_pwd, g_cam_pwd) != 0;
	rc_cred_store(ctx->cfg_user, ctx->cfg_pwd);
	if (cred_changed && ctx->cfg_user[0])
		rc_cred_file_save();
	/* 回写：属性页再次打开时账号能看见、密码显示成圆点 */
	obs_data_set_string(settings, "cfg_user", ctx->cfg_user);
	obs_data_set_string(settings, "cfg_pwd", ctx->cfg_pwd);
	blog(LOG_INFO,
	     "[remote-camera] 凭据状态：账号=%s 密码=%s（留空=沿用已保存的）",
	     ctx->cfg_user[0] ? "已设" : "空", ctx->cfg_pwd[0] ? "已设" : "空");
}

/* 登录尝试（定义在下面，rc_create / rc_update 都要用） */
static void rc_login_async(struct rc_data *ctx, const char *why);

static void *rc_create(obs_data_t *settings, obs_source_t *source)
{
	blog(LOG_INFO, "[remote-camera][UI] create 进 (build=1.8.31-full-decode)");
	struct rc_data *ctx = (struct rc_data *)bzalloc(sizeof(*ctx));
	ctx->source = source;
	pthread_mutex_init(&ctx->lock, NULL);
	pthread_mutex_init(&ctx->sock_lock, NULL);
	pthread_mutex_init(&ctx->ref_lock, NULL);
	ctx->refs = 1; /* 源自己这一份 */
	ctx->cur_fd = RC_INVALID_SOCK;
	ctx->cur_log_fd = RC_INVALID_SOCK;
	ctx->cur_audio_fd = RC_INVALID_SOCK;
	ctx->audio_gain = 1.0;
	ctx->audio_on = obs_data_get_bool(settings, "audio_feed");
	{
		double g = obs_data_get_double(settings, "audio_gain");
		if (g > 0.0)
			ctx->audio_gain = g;
	}
	ctx->scale_denom = 1;
	ctx->timeout_s = 5;

	/* 先把磁盘上的凭据/令牌捞回内存，再把设置里的账号密码落一遍 */
	rc_creds_apply(ctx, settings);

	/* create 阶段 source 还没绑定到 ctx，obs_source_update 会空转，
	   所以这里先把 url 读进来，日志开关也在这里拉起 */
	const char *u0 = obs_data_get_string(settings, "url");
	if (u0)
		snprintf(ctx->url, sizeof(ctx->url), "%s", u0);
	const char *au0 = obs_data_get_string(settings, "audio_url");
	if (au0)
		snprintf(ctx->audio_url, sizeof(ctx->audio_url), "%s", au0);
	/* url 已经进 ctx 了，这时候发登录才有地址可用 */
	{
		bool need;
		pthread_mutex_lock(&g_tok_lock);
		need = !g_cam_tok[0] && !g_web_tok[0];   /* 账号令牌、网页令牌都没有才登 */
		pthread_mutex_unlock(&g_tok_lock);
		if (need)
			rc_login_async(ctx, "create");
	}
	/* create 阶段 update 是空转的，开关必须在这里先读一次 */
	ctx->log_err_only = obs_data_get_bool(settings, "log_err_only");
	ctx->local_rot = rc_cfg_rot_deg(obs_data_get_string(settings, "cfg_rot"));
	ctx->srv_mode_yuv =
		strcmp(obs_data_get_string(settings, "cfg_mode"), "yuv") == 0;
	{
		const char *fm = obs_data_get_string(settings, "cfg_fit");
		ctx->fit_mode = (fm && strcmp(fm, "crop") == 0) ? 1
				 : ((fm && strcmp(fm, "raw") == 0) ? 2 : 0);
	}
	snprintf(ctx->cfg_pass, sizeof(ctx->cfg_pass), "%s",
		 obs_data_get_string(settings, "cfg_pass"));
	rc_pass_store(ctx->cfg_pass);
	blog(LOG_INFO, "[remote-camera] create 诊断: url=%s log_feed=%d",
	     ctx->url, (int)obs_data_get_bool(settings, "log_feed"));
	/* 两个线程都在这里一次性创建、常驻到 destroy；是否真正连流由
	   active / log_wanted 决定，所以属性变更时不需要停线程、不需要 join。 */
	ctx->log_wanted = obs_data_get_bool(settings, "log_feed");
	ctx->running = true;
	rc_thread_ensure(ctx);
	rc_retain(ctx);
	if (pthread_create(&ctx->log_thread, NULL, rc_log_thread, ctx) == 0) {
		ctx->log_thread_valid = true;
		if (ctx->log_wanted)
			blog(LOG_INFO, "[remote-camera] 已开启服务端日志转发");
	} else {
		rc_release(ctx);
		blog(LOG_ERROR, "[remote-camera] 日志线程创建失败");
	}

	rc_retain(ctx);
	obs_source_set_audio_mixers(source, 0x3F);
	blog(LOG_INFO, "[remote-camera] 混音器已强制置为 0x%x（读回 0x%x）",
	     (unsigned)0x3F, (unsigned)obs_source_get_audio_mixers(source));
	if (pthread_create(&ctx->audio_thread, NULL, rc_audio_thread, ctx) == 0) {
		ctx->audio_thread_valid = true;
		blog(LOG_INFO, "[remote-camera] 音频线程已创建（%s）",
		     ctx->audio_on ? "开启，去拉 /api/audio" : "待命");
	} else {
		rc_release(ctx);
		blog(LOG_ERROR, "[remote-camera] 音频线程创建失败");
	}

	obs_source_update(source, settings);
	blog(LOG_INFO, "[remote-camera][UI] create 出");
	return ctx;
}

static void rc_destroy(void *data)
{
	blog(LOG_INFO, "[remote-camera][UI] destroy 进");
	struct rc_data *ctx = (struct rc_data *)data;

	/* 不 join。先停标志、打断阻塞点、把 source 摘掉，然后放掉源这一份引用。
	   线程若还卡在 getaddrinfo/select 里，它自己会带着引用退场；
	   最后放完引用的人负责 free —— UI 线程在这里是毫秒级返回的。 */
	ctx->log_wanted = false;
	ctx->audio_on = false;
	ctx->active = false;
	ctx->running = false;
	rc_kill_fd(ctx, true);
	rc_kill_fd(ctx, false);
	rc_kill_audio(ctx);

	pthread_mutex_lock(&ctx->lock);
	ctx->doomed = true;
	ctx->source = NULL;
	pthread_mutex_unlock(&ctx->lock);

	rc_release(ctx);
	blog(LOG_INFO, "[remote-camera][UI] destroy 出");
}

/* ---- 登录尝试（1.8.11 / 1.8.12）----
 * 属性页跑在 Qt 主线程，这里绝不做网络 I/O（见下面设备列表那段教训）：
 * 一律丢后台 detach 线程去换令牌，换到就当场写盘。
 * 两个入口都会走到 rc_login_async()：
 *   1) 用户点「立即登录」；
 *   2) rc_update() 里发现「账号密码齐了但没有令牌」——也就是点确定/应用瞬间自动登一次。
 */
struct rc_login_job {
	char url[512];
	char why[24];
};

static void *rc_login_thr(void *arg)
{
	struct rc_login_job *job = (struct rc_login_job *)arg;
	char host[128] = "?";
	char path[256] = "";
	int port = 0;
	bool is_http = true;
	bool tls = false;

	if (rc_parse_url(job->url, &is_http, &tls, host, sizeof host, &port,
			 path, sizeof path) == 0 &&
	    is_http && port > 0) {
		bool ok = rc_login(host, port, tls);
		blog(LOG_INFO, "[remote-camera] 登录尝试（%s）%s:%d → %s",
		     job->why[0] ? job->why : "?", host, port,
		     ok ? "成功，令牌已落盘" : "失败，看上面那行的原因");
	} else {
		blog(LOG_WARNING,
		     "[remote-camera] 登录尝试（%s）：服务端地址解析不出来（%s）",
		     job->why[0] ? job->why : "?", job->url);
		rc_login_msg("地址填得不对，登录请求发不出去");
	}
	bfree(job);
	return NULL;
}

/* 去抖 4 秒：update 会被 OBS 反复调用，没有这道闸会把服务端刷成 5 次错误作废 */
static void rc_login_async(struct rc_data *ctx, const char *why)
{
	if (!ctx) return;
	rc_cred_file_load();

	long now = (long)time(NULL);
	pthread_mutex_lock(&g_login_lock);
	bool too_soon = g_login_try_ts > 0 && (now - g_login_try_ts) < 4;
	if (!too_soon)
		g_login_try_ts = now;
	pthread_mutex_unlock(&g_login_lock);
	if (too_soon)
		return;

	struct rc_login_job *job = bzalloc(sizeof(*job));
	snprintf(job->why, sizeof job->why, "%s", why ? why : "");
	pthread_mutex_lock(&ctx->lock);
	snprintf(job->url, sizeof job->url, "%s", ctx->url);
	pthread_mutex_unlock(&ctx->lock);

	pthread_t t;
	if (pthread_create(&t, NULL, rc_login_thr, job) != 0) {
		bfree(job);
		blog(LOG_WARNING, "[remote-camera] 登录线程起不来");
		return;
	}
	pthread_detach(t);
	blog(LOG_INFO, "[remote-camera] 发起登录（%s）：%s",
	     job->why[0] ? job->why : "?", job->url);
}

static bool rc_on_login_clicked(obs_properties_t *props, obs_property_t *p,
				void *data)
{
	UNUSED_PARAMETER(props);
	UNUSED_PARAMETER(p);
	rc_login_async((struct rc_data *)data, "按钮");
	return true;
}

static void rc_update(void *data, obs_data_t *settings)
{
	blog(LOG_INFO, "[remote-camera][UI] update 进");
	struct rc_data *ctx = (struct rc_data *)data;
	const char *url = obs_data_get_string(settings, "url");
	const char *scale = obs_data_get_string(settings, "scale");
	int timeout_s = (int)obs_data_get_int(settings, "timeout");

	char old_url[512], new_url[512];
	pthread_mutex_lock(&ctx->lock);
	snprintf(old_url, sizeof(old_url), "%s", ctx->url);
	snprintf(ctx->url, sizeof(ctx->url), "%s", url ? url : "");
	ctx->timeout_s = timeout_s > 0 ? timeout_s : 5;
	if (strcmp(old_url, ctx->url) != 0)
		ctx->gen++;   /* 线程看到代数变化会重连 */
	/* 一律按原始像素解码。以前默认 1/2 解码，服务端送 1920x1080 到这儿就只剩
	   960x540 —— OBS 里源尺寸跟着缩一半，画面又小又糊，还会被框拉变形。 */
	UNUSED_PARAMETER(scale);
	ctx->scale_denom = 1;
	snprintf(new_url, sizeof(new_url), "%s", ctx->url);
	pthread_mutex_unlock(&ctx->lock);

	/* 线程是常驻的，这里只改标志：
	   - 地址变了 → gen++ 并打断当前连接，线程自己用新地址重连
	   - 显示中 → active=true
	   - 日志开关变了 → log_wanted 跟着变，并打断日志流
	   全程没有一个 pthread_join，UI 线程不会再被拖住。 */
	bool url_changed = strcmp(old_url, new_url) != 0;

	rc_thread_ensure(ctx);
	if (obs_source_showing(ctx->source))
		ctx->active = true;
	if (url_changed)
		rc_kill_fd(ctx, false);

	/* 属性页点确定/应用走的是 update，账号密码必须在这里也落一遍：
	   以前这段只在 create 里，新建源之后填的账号永远进不了 g_cam_user，
	   界面就永远是「账号未设置」，登录请求也永远不会发出去。 */
	rc_creds_apply(ctx, settings);

	ctx->log_err_only = obs_data_get_bool(settings, "log_err_only");
	/* 方向：属性页点了确定就立刻按新角度转，不用重连服务端 */
	ctx->local_rot = rc_cfg_rot_deg(obs_data_get_string(settings, "cfg_rot"));
	ctx->srv_mode_yuv =
		strcmp(obs_data_get_string(settings, "cfg_mode"), "yuv") == 0;
	{
		const char *fm = obs_data_get_string(settings, "cfg_fit");
		ctx->fit_mode = (fm && strcmp(fm, "crop") == 0) ? 1
				 : ((fm && strcmp(fm, "raw") == 0) ? 2 : 0);
	}

	{
		const char *au = obs_data_get_string(settings, "audio_url");
		char olda[512];
		pthread_mutex_lock(&ctx->lock);
		snprintf(olda, sizeof(olda), "%s", ctx->audio_url);
		snprintf(ctx->audio_url, sizeof(ctx->audio_url), "%s", au ? au : "");
		bool a_changed = strcmp(olda, ctx->audio_url) != 0;
		pthread_mutex_unlock(&ctx->lock);
		if (a_changed)
			rc_kill_audio(ctx);
	}

	const char *pc = obs_data_get_string(settings, "pair_code");
	if (pc && *pc) {
		/* 配对码必须是 6 位数字：输入框里带空格、带换行、粘成 "123 456"
		   都会被服务端判成错码，而服务端连续错 5 次就把码作废。这里先洗一遍。 */
		char code[32];
		size_t k = 0;
		for (const char *q = pc; *q && k + 1 < sizeof code; q++) {
			if (*q >= '0' && *q <= '9')
				code[k++] = *q;
		}
		code[k] = 0;
		if (k != 6) {
			blog(LOG_WARNING,
			     "[remote-camera] 配对码不是 6 位数字（收到 %d 位：\"%s\"），没发请求",
			     (int)k, pc);
			rc_login_msg("配对码不是 6 位数字，没发请求（别带空格/换行）");
		} else if (strcmp(code, g_pair_last) != 0) {
			/* 同一个码只试一次：以前 update 每被调一次就重发一次，
			   一个旧码能被连发 5 次，服务端直接作废，后面永远配不上。 */
			snprintf(g_pair_last, sizeof g_pair_last, "%s", code);
			snprintf(ctx->pair_code, sizeof ctx->pair_code, "%s", code);
			blog(LOG_INFO, "[remote-camera] 收到配对码 %s，开始配对…", code);
			if (rc_pair_apply(ctx, settings, code))
				obs_data_set_string(settings, "pair_code", "");
		}
	}
	bool want_audio = obs_data_get_bool(settings, "audio_feed");
	double gain = obs_data_get_double(settings, "audio_gain");
	ctx->audio_gain = gain > 0.0 ? gain : 1.0;
	if (want_audio != ctx->audio_on) {
		ctx->audio_on = want_audio;
		rc_kill_audio(ctx);
		blog(LOG_INFO, "[remote-camera] %s手机音频输出",
		     want_audio ? "已开启" : "已关闭");
	}

	bool want_log = obs_data_get_bool(settings, "log_feed");
	if (want_log != ctx->log_wanted) {
		ctx->log_wanted = want_log;
		rc_kill_fd(ctx, true);
		if (want_log)
			blog(LOG_INFO, "[remote-camera] 已开启服务端日志转发");
		else
			blog(LOG_INFO, "[remote-camera] 已关闭服务端日志转发");
	}
	/* 点确定/应用时补一次：改了账号密码但还没令牌，就立刻发请求并落盘 */
	{
		bool need;
		pthread_mutex_lock(&g_tok_lock);
		need = !g_cam_tok[0] && !g_web_tok[0];   /* 账号令牌、网页令牌都没有才登 */
		pthread_mutex_unlock(&g_tok_lock);
		if (need)
			rc_login_async(ctx, "update");
	}
	blog(LOG_INFO, "[remote-camera][UI] update 出");
}

/* 显式 save/load：不实现 save 时，属性面板的改动不会被物化到场景 JSON */
static void rc_load(void *data, obs_data_t *settings)
{
	rc_update(data, settings);
}

static void rc_save(void *data, obs_data_t *settings)
{
	struct rc_data *ctx = (struct rc_data *)data;
	if (!ctx)
		return;
	obs_data_set_string(settings, "url", ctx->url);
	obs_data_set_bool(settings, "log_feed", ctx->log_wanted);
	obs_data_set_bool(settings, "log_err_only", ctx->log_err_only);
	obs_data_set_bool(settings, "audio_feed", ctx->audio_on);
	obs_data_set_string(settings, "audio_url", ctx->audio_url);
	obs_data_set_string(settings, "cfg_pass", ctx->cfg_pass);
	obs_data_set_string(settings, "cfg_user", ctx->cfg_user);
	obs_data_set_string(settings, "cfg_pwd", ctx->cfg_pwd);
	obs_data_set_double(settings, "audio_gain", ctx->audio_gain);
}

static void rc_get_defaults(obs_data_t *settings)
{
	obs_data_set_default_string(settings, "url", "http://192.168.1.100:8080/video");
	obs_data_set_default_string(settings, "scale", "1");
	obs_data_set_default_int(settings, "timeout", 5);
	obs_data_set_default_string(settings, "cfg_cam", "");
	obs_data_set_default_string(settings, "cfg_preset", "");
	obs_data_set_default_string(settings, "cfg_quality", "");
	obs_data_set_default_string(settings, "cfg_mode", "");
	obs_data_set_default_string(settings, "cfg_fps", "");
	obs_data_set_default_string(settings, "cfg_rot", "");
	obs_data_set_default_string(settings, "cfg_fit", "raw");
	obs_data_set_default_string(settings, "cfg_dual", "");
	obs_data_set_default_string(settings, "cfg_pass", "");
	obs_data_set_default_string(settings, "cfg_user", "");
	obs_data_set_default_string(settings, "cfg_pwd", "");
	obs_data_set_default_bool(settings, "log_feed", false);
	obs_data_set_default_bool(settings, "log_err_only", false);
	obs_data_set_default_bool(settings, "audio_feed", true);
	obs_data_set_default_double(settings, "audio_gain", 1.0);
	obs_data_set_default_string(settings, "audio_url", "");
	obs_data_set_default_string(settings, "pair_code", "");
}

#include "rc_pairui.inc"

static bool rc_on_pair_clicked(obs_properties_t *props, obs_property_t *p,
			       void *data)
{
	UNUSED_PARAMETER(props);
	UNUSED_PARAMETER(p);
	struct rc_data *ctx = (struct rc_data *)data;
	if (!ctx) return false;
	char msg[512] = {0};
	/* 按钮是明确的人工动作：清掉"已试过"的记录，允许对同一个码再发一次 */
	g_pair_last[0] = 0;
	rc_pair_do(ctx, ctx->pair_code, msg, sizeof msg);
	blog(LOG_INFO, "[remote-camera] 按钮配对：%s", msg);
	snprintf(g_pair_msg, sizeof g_pair_msg, "%s", msg);
	return true;
}

static obs_properties_t *rc_get_properties(void *data)
{
	blog(LOG_INFO, "[remote-camera][UI] get_properties 进");
	struct rc_data *ctx = (struct rc_data *)data;
	obs_properties_t *props = obs_properties_create();

	/* 第一行回显登录状态：凭据有没有、令牌有没有、还能用多久，一眼看出问题在哪 */
	{
		rc_cred_file_load();
		char st[360];
		char who[80];
		char tok_st[160];
		long now = (long)time(NULL);
		pthread_mutex_lock(&g_tok_lock);
		snprintf(who, sizeof who, "%s",
			 g_cam_user[0] ? g_cam_user : "（空｜账号必填，留空改配置不可用）");
		if (g_cam_tok[0]) {
			long left = g_cam_tok_ts > 0
					    ? RC_TOK_TTL - (now - g_cam_tok_ts)
					    : RC_TOK_TTL;
			if (left < 0)
				left = 0;
			snprintf(tok_st, sizeof tok_st,
				 "账号令牌已登录（剩 %ld 分钟）%s", left / 60,
				 g_web_tok[0] ? "＋网页令牌" : "");
		} else if (g_web_tok[0]) {
			long left = g_web_tok_ts > 0
					    ? RC_WEB_TOK_TTL - (now - g_web_tok_ts)
					    : RC_WEB_TOK_TTL;
			if (left < 0)
				left = 0;
			snprintf(tok_st, sizeof tok_st,
				 "网页令牌已登录（剩 %ld 分钟）", left / 60);
		} else {
			snprintf(tok_st, sizeof tok_st,
				 "未登录（还没换过令牌，看下面「立即登录」的结果）");
		}
		pthread_mutex_unlock(&g_tok_lock);
		snprintf(st, sizeof st, "登录状态：%s ｜ 账号：%s", tok_st, who);
		obs_properties_add_text(props, "login_state", st, OBS_TEXT_INFO);
	}

	obs_properties_add_button(
		props, "do_login",
		rc_tr("立即登录（有账号走账号登录，没账号走控制台口令，都不用等画面起来）"),
		rc_on_login_clicked);

	/* 第二行：上一次登录尝试到底成没成、卡在哪 —— 不用去翻 OBS 日志 */
	{
		char lm[240];
		pthread_mutex_lock(&g_login_lock);
		snprintf(lm, sizeof lm, "上次登录：%s", g_login_msg);
		pthread_mutex_unlock(&g_login_lock);
		obs_properties_add_text(props, "login_last", lm, OBS_TEXT_INFO);
	}

	obs_properties_add_text(props, "url",
				rc_tr("服务端地址（http://ip:8080/video 或 tcp://ip:9000）"),
				OBS_TEXT_DEFAULT);

	obs_properties_add_text(props, "pair_code",
				rc_tr("配对码（手机 APP / 网页控制台里显示的 6 位数字，填好点确定即自动配对）"),
				OBS_TEXT_DEFAULT);
	obs_properties_add_button(props, "do_pair",
				  rc_tr("立即配对（用上面已保存的配对码重配一次）"),
				  rc_on_pair_clicked);

	{
		char pm[600];
		pthread_mutex_lock(&g_login_lock);
		snprintf(pm, sizeof pm, "上次配对：%s",
			 g_pair_msg[0] ? g_pair_msg : "还没试过");
		pthread_mutex_unlock(&g_login_lock);
		obs_properties_add_text(props, "pair_last", pm, OBS_TEXT_INFO);
	}

	obs_properties_add_bool(
		props, "log_feed",
		rc_tr("主动抓服务端日志（/api/log/stream）→ 打到 OBS 日志和 Termux 终端"));

	obs_properties_add_bool(
		props, "log_err_only",
		rc_tr("只输出错误（过滤掉状态类日志，只看报错/异常/失败/看门狗）"));

	obs_properties_add_text(props, "audio_url",
				rc_tr("音频服务地址（http(s)://ip:端口，可指向另一台手机；留空则跟上面视频同地址）"),
				OBS_TEXT_DEFAULT);

	obs_properties_add_bool(
		props, "audio_feed",
		rc_tr("接收手机音频（/api/audio 裸 PCM 48k 立体声）→ 当本源的声音，手机自己不发声"));
	obs_properties_add_float_slider(
		props, "audio_gain",
		rc_tr("音频增益（1.0 原音量，0.0 静音）"), 0.0, 4.0, 0.05);

	/* 解码缩放不做成选项：源尺寸必须原样交给 OBS，否则画面会被缩掉一半 */

	obs_properties_add_int(props, "timeout", rc_tr("读超时（秒）"), 1, 30, 1);

	obs_properties_add_text(
		props, "cfg_user",
		rc_tr("服务端账号（必填，和 APP 内置网页登录第一格一样；留空则改配置/设备列表都不可用，只能靠网页控制台口令看画面）"),
		OBS_TEXT_DEFAULT);
	obs_properties_add_text(
		props, "cfg_pwd",
		rc_tr("服务端密码（账号的密码；账号留空时这一格当网页控制台口令用）"),
		OBS_TEXT_PASSWORD);

	obs_property_t *cam = rc_add_cfg_list(props, "cfg_cam",
					      rc_tr("服务端：摄像头"));
	/* 打开属性页时按当前地址同步读一次设备列表（含 USB 外接相机） */
	rc_fill_cam_list(ctx ? ctx->url : "", cam, 1);
	obs_properties_add_button(props, "cfg_cam_refresh",
				  rc_tr("重新读取服务端设备列表"),
				  rc_on_refresh_cam);

	obs_property_t *preset = rc_add_cfg_list(
		props, "cfg_preset", rc_tr("服务端：输出尺寸（服务端按此裁剪出图）"));
	obs_property_list_add_string(preset, rc_tr("跟随 OBS 画布（推荐，无黑边）"), "auto");
	obs_property_list_add_string(preset, "480p", "480p");
	obs_property_list_add_string(preset, "720p", "720p");
	obs_property_list_add_string(preset, "1080p", "1080p");
	obs_property_list_add_string(preset, rc_tr("最高（max）"), "max");

	obs_property_t *quality = rc_add_cfg_list(
		props, "cfg_quality", rc_tr("服务端：JPEG 质量"));
	obs_property_list_add_string(quality, "50", "50");
	obs_property_list_add_string(quality, "60", "60");
	obs_property_list_add_string(quality, "70", "70");
	obs_property_list_add_string(quality, "80", "80");
	obs_property_list_add_string(quality, "90", "90");
	obs_property_list_add_string(quality, "100", "100");

	obs_property_t *mode = rc_add_cfg_list(props, "cfg_mode",
					       rc_tr("服务端：采集模式"));
	obs_property_list_add_string(mode, rc_tr("yuv（App 内转码，稳）"), "yuv");
	obs_property_list_add_string(mode, rc_tr("jpeg（HAL 直出，部分机型会崩）"), "jpeg");

	obs_property_t *fps = rc_add_cfg_list(props, "cfg_fps",
					      rc_tr("服务端：帧率上限"));
	obs_property_list_add_string(fps, "5 fps", "5");
	obs_property_list_add_string(fps, "10 fps", "10");
	obs_property_list_add_string(fps, "15 fps", "15");
	obs_property_list_add_string(fps, "20 fps", "20");
	obs_property_list_add_string(fps, "30 fps", "30");

	obs_property_t *rot = rc_add_cfg_list(props, "cfg_rot",
					      rc_tr("服务端：画面方向"));
	obs_property_list_add_string(rot, rc_tr("自动（按传感器）"), "auto");
	obs_property_list_add_string(rot, "0°", "0");
	obs_property_list_add_string(rot, rc_tr("90° 顺时针"), "90");
	obs_property_list_add_string(rot, "180°", "180");
	obs_property_list_add_string(rot, rc_tr("270° 顺时针"), "270");

	obs_property_t *fit = rc_add_cfg_list(
		props, "cfg_fit", rc_tr("画面适配（转完怎么放进画布）"));
	obs_property_list_add_string(fit, rc_tr("原始尺寸（分辨率跟视频一起变）"), "raw");
	obs_property_list_add_string(fit, rc_tr("铺满裁切（填满画布）"), "crop");
	obs_property_list_add_string(fit, rc_tr("等比留黑（不裁，留黑边）"), "fit");

	obs_property_t *dual = rc_add_cfg_list(props, "cfg_dual",
					       rc_tr("服务端：双采集（前后同开）"));
	obs_property_list_add_string(dual, rc_tr("开启：第二路走 /video2"), "1");
	obs_property_list_add_string(dual, rc_tr("关闭"), "0");

	obs_properties_add_text(
		props, "about_author",
		rc_tr("Camera Streaming Service · 作者：沈诗淳（xxjsynjd）\n"
		      "github.com/xxjsynjd/CamStream"),
		OBS_TEXT_INFO);

	obs_properties_add_text(
		props, "hint",
		rc_tr("http:// 走 MJPEG（兼容 IP Webcam / mjpg-streamer）；"
		      "tcp:// 走 [4字节长度][JPEG] 裸帧。"
		      "下面几项直接调服务端的 /api/config，改完服务端会重启采集，"
		      "画面断一两秒后自动重连。"),
		OBS_TEXT_INFO);

	blog(LOG_INFO, "[remote-camera][UI] get_properties 出");
	return props;
}

static void rc_activate(void *data)
{
	blog(LOG_INFO, "[remote-camera][UI] activate 进");
	struct rc_data *ctx = (struct rc_data *)data;
	ctx->active = true;
	rc_thread_resync(ctx);
	/* 日志线程若被关过，重新开时立刻连上 */
	if (ctx->log_thread_valid && ctx->log_wanted)
		rc_kill_fd(ctx, true);
	blog(LOG_INFO, "[remote-camera][UI] activate 出");
}

static void rc_deactivate(void *data)
{
	blog(LOG_INFO, "[remote-camera][UI] deactivate 进");
	struct rc_data *ctx = (struct rc_data *)data;
	ctx->active = false;
	/* 不 join：只把阻塞中的 socket 打断，线程自己回到主循环等待 */
	rc_kill_fd(ctx, false);
}

static uint32_t rc_get_width(void *data)
{
	struct rc_data *ctx = (struct rc_data *)data;
	pthread_mutex_lock(&ctx->lock);
	uint32_t w = ctx->width > 0 ? ctx->width : 1280;
	pthread_mutex_unlock(&ctx->lock);
	return w;
}

static uint32_t rc_get_height(void *data)
{
	struct rc_data *ctx = (struct rc_data *)data;
	pthread_mutex_lock(&ctx->lock);
	uint32_t h = ctx->height > 0 ? ctx->height : 720;
	pthread_mutex_unlock(&ctx->lock);
	return h;
}

/* 源列表图标：OBS_ICON_TYPE_CUSTOM 时由前端调这俩取路径，
 * 深色主题用亮线条版、浅色主题用深线条版，两版都在 data 目录里。 */
static char *rc_icon_lookup(const char *name)
{
	const char *pfx = getenv("PREFIX");
	const char *home = getenv("HOME");
	char buf[512];

	/* 1) Termux 安装布局：$PREFIX/share/obs/obs-plugins/remote-camera/ */
	if (pfx && *pfx) {
		snprintf(buf, sizeof buf, "%s/share/obs/obs-plugins/remote-camera/%s", pfx, name);
		if (access(buf, R_OK) == 0)
			return bstrdup(buf);
	}
	/* 2) 用户级插件目录：~/.config/obs-studio/plugins/remote-camera/ */
	if (home && *home) {
		snprintf(buf, sizeof buf, "%s/.config/obs-studio/plugins/remote-camera/%s", home, name);
		if (access(buf, R_OK) == 0)
			return bstrdup(buf);
	}
	/* 3) 兜底写死 Termux 前缀，再退回 OBS 自己解析的模块目录 */
	snprintf(buf, sizeof buf, "/data/data/com.termux/files/usr/share/obs/obs-plugins/remote-camera/%s", name);
	if (access(buf, R_OK) == 0)
		return bstrdup(buf);
	return obs_module_file(name);
}

static const char *rc_icon_dark(void *type_data)
{
	UNUSED_PARAMETER(type_data);
	return rc_icon_lookup("icon-dark.svg");
}

static const char *rc_icon_light(void *type_data)
{
	UNUSED_PARAMETER(type_data);
	return rc_icon_lookup("icon-light.svg");
}

struct obs_source_info remote_camera_source = {
	.id = RC_ID,
	.type = OBS_SOURCE_TYPE_INPUT,
	.output_flags = OBS_SOURCE_ASYNC_VIDEO | OBS_SOURCE_AUDIO,
	.icon_type = OBS_ICON_TYPE_CUSTOM,
	.get_dark_icon = rc_icon_dark,
	.get_light_icon = rc_icon_light,
	.get_name = rc_get_name,
	.create = rc_create,
	.destroy = rc_destroy,
	.update = rc_update,
	.save = rc_save,
	.load = rc_load,
	.get_defaults = rc_get_defaults,
	.get_properties = rc_get_properties,
	.activate = rc_activate,
	.deactivate = rc_deactivate,
	.get_width = rc_get_width,
	.get_height = rc_get_height,
};

OBS_DECLARE_MODULE()

bool obs_module_load(void)
{
#ifdef _WIN32
	WSADATA wsa;
	if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) {
		blog(LOG_ERROR, "[remote-camera] WSAStartup 失败");
		return false;
	}
#endif
	obs_register_source(&remote_camera_source);
	blog(LOG_INFO, "[remote-camera] 插件加载完成，源 ID: %s", RC_ID);
	{
		char *d = rc_icon_lookup("icon-dark.svg");
		char *l = rc_icon_lookup("icon-light.svg");
		blog(LOG_INFO, "[remote-camera] 图标路径 dark=%s（存在=%d） light=%s（存在=%d）",
		     d ? d : "(null)", d && access(d, R_OK) == 0,
		     l ? l : "(null)", l && access(l, R_OK) == 0);
		bfree(d);
		bfree(l);
	}
	return true;
}

const char *obs_module_name(void)
{
	return "Camera Streaming Service";
}

const char *obs_module_author(void)
{
	return "沈诗淳（xxjsynjd）";
}

const char *obs_module_description(void)
{
	return rc_tr("Camera Streaming Service — OBS 摄像头拉流源（MJPEG over HTTP / 长度前缀 TCP）");
}
