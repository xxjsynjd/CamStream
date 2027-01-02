/*
 * camctl.c — Camera Streaming Service 的 Termux 端控制台（C 版）
 *
 * 纯 libc + pthread，不依赖 libobs、不依赖 Python。
 * 编译：gcc -std=gnu11 -O2 -pthread -o camctl camctl.c
 *
 * 子命令：status / config / log / snap / url / update-app / plugin / obs / doctor / web
 * 作者：沈诗淳（xxjsynjd）  https://github.com/xxjsynjd/CamStream
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>	/* strncasecmp */
#include <stdarg.h>
#include <stdint.h>
#include <unistd.h>
#include <termios.h>
#include <poll.h>
#include <errno.h>
#include <ctype.h>
#include <time.h>
#include <signal.h>
#include <fcntl.h>
#include <pthread.h>
#include <sys/types.h>
#include <sys/stat.h>
#include <sys/socket.h>
#include <sys/select.h>
#include <sys/wait.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <dirent.h>

#include "page_html.h"   /* unsigned char page_html[]; unsigned int page_html_len; */

#define VERSION "1.7.175"

static int g_app_port = 12569;
/* 本机 camctl 要连的那台设备：默认本机回环，可用 config --local 指到另一台手机/平板 */
static char g_host[128] = "127.0.0.1";
/* 0 = HTTPS（默认，服务端现在主端口就是 TLS）；1 = 明文 http（兼容老服务端/12568） */
static int g_plain = 0;
static int g_plain_port = 12568;   /* 明文口：只给显式选择用，不再自动兜底 */
/* 证书固定（pinning）
 * 服务端证书是打包在 APP 里的固定自签证书，中间人没有它的私钥，
 * 所以「认指纹」比「认 CA 链」可靠——自签证书本来也过不了链校验。
 * 这里存的是 SPKI 的 SHA-256（base64），直接喂给 curl --pinnedpubkey。
 * 换证书时用环境变量 CAMSTREAM_PIN 覆盖，不必重编。 */
static const char *g_pin =
	"sha256///9eY6UKuj2OGdJDzIJWar6Xj5WauTRJQtMYbbSnTdzE=";
/* HTTPS 连不上时要不要退到明文口。默认 0。
 * 一旦允许自动降级，攻击者只要把 12569 打掉（丢包/RST），
 * 客户端就会自己把口令和令牌换成明文发出去。这条路必须由人显式打开。 */
static int g_allow_plain = 0;
/* 这一轮里已经因为指纹不符拒过连接：pin_alarm 讲清原因了，
 * 上层就别再叠一段「①②③ 服务没启动」误导人。 */
static int g_pin_failed = 0;
static const int DEF_WEB_PORT = 12570;

/* ------------------------------------------------------------------ 输出 */
static char *g_buf = NULL;
static size_t g_len = 0, g_cap = 0;
static int g_capture = 0;

static void capture_reset(void) { g_len = 0; if (g_buf) g_buf[0] = 0; }

static void out_raw(const char *s, size_t n)
{
	if (g_capture) {
		if (g_len + n + 1 > g_cap) {
			size_t nc = g_cap ? g_cap : 4096;
			while (nc < g_len + n + 1) nc *= 2;
			char *p = realloc(g_buf, nc);
			if (!p) return;
			g_buf = p; g_cap = nc;
		}
		memcpy(g_buf + g_len, s, n);
		g_len += n;
		g_buf[g_len] = 0;
	} else {
		fwrite(s, 1, n, stdout);
		fflush(stdout);
	}
}

static void oputs(const char *s)
{
	if (g_capture) { out_raw(s, strlen(s)); return; }
	fputs(s, stdout);
	fflush(stdout);
}

static void of(const char *fmt, ...)
{
	char tmp[4096];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(tmp, sizeof tmp, fmt, ap);
	va_end(ap);
	oputs(tmp);
}

static int tty_color(void)
{
	return (!g_capture && isatty(STDOUT_FILENO));
}

static const char *col(const char *code, const char *s, char *buf, size_t n)
{
	if (!tty_color())
		return s;
	snprintf(buf, n, "\033[%sm%s\033[0m", code, s);
	return buf;
}

#define OKC(s)  col("32", s, (char[4096]){0}, 4096)
#define WNC(s)  col("33", s, (char[4096]){0}, 4096)
#define ERC(s)  col("31", s, (char[4096]){0}, 4096)
#define DMC(s)  col("90", s, (char[4096]){0}, 4096)
#define BDC(s)  col("1",  s, (char[4096]){0}, 4096)

/* ------------------------------------------------------------------ 小工具 */
static const char *env_prefix(void)
{
	const char *p = getenv("PREFIX");
	return (p && *p) ? p : "/data/data/com.termux/files/usr";
}

static const char *home_dir(void)
{
	const char *h = getenv("HOME");
	return (h && *h) ? h : "/data/data/com.termux/files/home";
}

static int file_exists(const char *p)
{
	struct stat st;
	return lstat(p, &st) == 0;
}

static long file_size(const char *p)
{
	struct stat st;
	if (stat(p, &st) != 0) return -1;
	return (long)st.st_size;
}

static int copy_file(const char *src, const char *dst)
{
	int in = open(src, O_RDONLY);
	if (in < 0) return -1;
	int out = open(dst, O_WRONLY | O_CREAT | O_TRUNC, 0700);
	if (out < 0) { close(in); return -1; }
	char buf[65536];
	ssize_t n;
	while ((n = read(in, buf, sizeof buf)) > 0) {
		ssize_t off = 0;
		while (off < n) {
			ssize_t w = write(out, buf + off, (size_t)(n - off));
			if (w < 0) { close(in); close(out); return -1; }
			off += w;
		}
	}
	close(in); close(out);
	return 0;
}

static int mkdir_p(const char *path)
{
	char tmp[1024];
	snprintf(tmp, sizeof tmp, "%s", path);
	for (char *p = tmp + 1; *p; p++) {
		if (*p == '/') {
			*p = 0;
			mkdir(tmp, 0755);
			*p = '/';
		}
	}
	mkdir(tmp, 0755);
	return 0;
}

static int sh_system(const char *cmd)
{
	int rc = system(cmd);
	if (rc == -1) return -1;
	if (WIFEXITED(rc)) return WEXITSTATUS(rc);
	return -1;
}

/* 跑命令并收集输出（含 stderr） */
static int sh_capture(const char *cmd, char *out, size_t n)
{
	if (n == 0) return -1;
	out[0] = 0;
	FILE *p = popen(cmd, "r");
	if (!p) return -1;
	size_t len = 0;
	while (len + 1 < n) {
		size_t r = fread(out + len, 1, n - len - 1, p);
		if (r == 0) break;
		len += r;
	}
	out[len] = 0;
	int rc = pclose(p);
	if (rc == -1) return -1;
	if (WIFEXITED(rc)) return WEXITSTATUS(rc);
	return -1;
}

/* 直接 exec 参数数组，捕获输出 */
static int exec_capture_t(char *const argv[], char *out, size_t n, int timeout_ms)
{
	int fd[2];
	if (pipe(fd) != 0) return -1;
	pid_t pid = fork();
	if (pid < 0) { close(fd[0]); close(fd[1]); return -1; }
	if (pid == 0) {
		dup2(fd[1], STDOUT_FILENO);
		dup2(fd[1], STDERR_FILENO);
		close(fd[0]); close(fd[1]);
		execvp(argv[0], argv);
		_exit(127);
	}
	close(fd[1]);
	size_t len = 0;
	long waited = 0;
	while (len + 1 < n) {
		fd_set rs;
		FD_ZERO(&rs);
		FD_SET(fd[0], &rs);
		struct timeval tv;
		tv.tv_sec = 0;
		tv.tv_usec = 200000;
		int sr = select(fd[0] + 1, &rs, NULL, NULL, &tv);
		if (sr == 0) {
			/* 子进程不吐字也不退出：多半是 am 被 ROM 挂住了 */
			waited += 200;
			if (waited >= timeout_ms) break;
			continue;
		}
		if (sr < 0) break;
		ssize_t r = read(fd[0], out + len, n - len - 1);
		if (r <= 0) break;
		len += (size_t)r;
	}
	out[len] = 0;
	close(fd[0]);
	int st = 0;
	int done = 0;
	for (int i = 0; i < 20; i++) {
		pid_t w = waitpid(pid, &st, WNOHANG);
		if (w == pid || w < 0) { done = 1; break; }
		usleep(100000);
	}
	if (!done) {
		kill(pid, SIGKILL);
		waitpid(pid, &st, 0);
		return 124;      /* 124 = 超时收掉 */
	}
	return WIFEXITED(st) ? WEXITSTATUS(st) : -1;
}

static int exec_capture(char *const argv[], char *out, size_t n)
{
	return exec_capture_t(argv, out, n, 25000);
}

/* ------------------------------------------------------------------ HTTP */
static int tcp_connect(int port, int timeout_ms)
{
	int fd = socket(AF_INET, SOCK_STREAM, 0);
	if (fd < 0) return -1;
	struct sockaddr_in a;
	memset(&a, 0, sizeof a);
	a.sin_family = AF_INET;
	a.sin_port = htons((uint16_t)port);
	if (inet_pton(AF_INET, g_host, &a.sin_addr) != 1) {
		struct addrinfo hints, *res = NULL;
		memset(&hints, 0, sizeof hints);
		hints.ai_family = AF_INET;
		hints.ai_socktype = SOCK_STREAM;
		if (getaddrinfo(g_host, NULL, &hints, &res) == 0 && res) {
			a.sin_addr = ((struct sockaddr_in *)res->ai_addr)->sin_addr;
			freeaddrinfo(res);
		} else {
			a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);   /* 解析不了就退回本机 */
		}
	}

	struct timeval tv;
	tv.tv_sec = timeout_ms / 1000;
	tv.tv_usec = (timeout_ms % 1000) * 1000;
	setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
	setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);

	if (connect(fd, (struct sockaddr *)&a, sizeof a) != 0) {
		close(fd);
		return -1;
	}
	int one = 1;
	setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
	return fd;
}

/* 简易 dechunk：输入 chunked 体，输出还原后的数据 */
static void dechunk(const char *in, size_t n, char **out, size_t *olen)
{
	size_t cap = n + 1, len = 0;
	char *o = malloc(cap);
	if (!o) { *out = NULL; *olen = 0; return; }
	size_t i = 0;
	while (i < n) {
		size_t start = i;
		while (i < n && in[i] != '\r') i++;
		if (i >= n) break;
		char hex[16] = {0};
		size_t hl = i - start;
		if (hl >= sizeof hex) hl = sizeof hex - 1;
		memcpy(hex, in + start, hl);
		size_t sz = (size_t)strtoul(hex, NULL, 16);
		i += 2; /* \r\n */
		if (sz == 0) break;
		if (len + sz + 1 > cap) {
			cap = (len + sz + 1) * 2;
			char *p = realloc(o, cap);
			if (!p) break;
			o = p;
		}
		if (i + sz > n) sz = n - i;
		memcpy(o + len, in + i, sz);
		len += sz;
		i += sz;
		if (i + 1 < n && in[i] == '\r' && in[i + 1] == '\n') i += 2;
	}
	o[len] = 0;
	*out = o;
	*olen = len;
}


/* 走 curl 做 HTTPS：服务端主端口是自签 TLS，链校验必然过不了，
 * 所以 -k 关链校验、--pinnedpubkey 认公钥指纹——校验落在同一条连接上，
 * 不存在「先查一次指纹、再另开一条无校验连接」的空窗。 */

/* 指纹不符是一次「攻击或换证」事件，必须让人看见，且只喊一次免得刷屏。
 * 走 stderr：有些命令的 stdout 会被脚本直接拿去解析，不能掺话。 */
static void pin_alarm(void)
{
	static int once = 0;
	if (once) return;
	once = 1;
	fprintf(stderr, "证书指纹不符，已拒绝连接（这不是网络问题）\n");
	fprintf(stderr, "  服务端出示的公钥和内置指纹对不上：要么有人在中间劫持，要么服务端换了证书。\n");
	fprintf(stderr, "  确认是正常换证，用 CAMSTREAM_PIN='sha256//<新指纹>' 覆盖后再试。\n");
	fprintf(stderr, "  绝不建议改走明文口——那等于把口令直接交出去。\n");
}

static int http_req(const char *method, const char *path, const char *body,
		    char **out, size_t *olen, int timeout_ms);
static int cmd_local(int argc, char **argv);
static int cmd_ident(int argc, char **argv);
static int ident_console(void);

/* ---------------- 通道身份：清单声明 + HMAC 签名（camctl/termux） ---------------- */

static const char CAMCTL_MANIFEST[] =
"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
"<camstream-manifest version=\"2\">\n"
"  <client id=\"camctl-termux\" />\n"
"  <permissions>\n"
"    <permission name=\"stream\" />\n"
"    <permission name=\"snapshot\" />\n"
"    <permission name=\"log\" />\n"
"    <permission name=\"config\" />\n"
"  </permissions>\n"
"</camstream-manifest>\n";

static const char SIGN_PY[] =
"import base64,hmac,hashlib,time,secrets,sys\n"
"f=open(sys.argv[1]).read()\n"
"d=dict(l.split('=',1) for l in f.splitlines() if '=' in l)\n"
"app=d.get('app','camctl/termux')\n"
"key=base64.b64decode(d.get('key',''))\n"
"ts=str(int(time.time()))\n"
"n=secrets.token_hex(8)\n"
"m=app+'\\n'+sys.argv[2]+'\\n'+ts+'\\n'+n\n"
"print(app+'|'+ts+'|'+n+'|'+hmac.new(key,m.encode(),hashlib.sha256).hexdigest())\n";

static char g_cam_pass[160];   /* 已算好的 sha256，不存明文 */
static char g_web_tok[128];    /* 控制台登录换来的网页 token，只在本次进程里 */
static char g_dev_name[96];    /* 设备名称：提示符 <Xiaomi 10S> / [Xiaomi 10S] 用它 */

static void camctl_cfgdir(char *out, size_t sz)
{
	const char *home = getenv("HOME");
	snprintf(out, sz, "%s/.config/camstream", home ? home : ".");
}

/* camctl trust 写下的指纹，一台设备一条（证书每机唯一）。
 * 格式：<host> <sha256//...>，host 不含端口 —— 换端口不影响证书。
 * 优先于编译期内置的那张（内置常量只是老固定证书的遗留，迟早对不上）。 */
static int pin_load(void)
{
	char dir[512], pth[600], line[400];
	camctl_cfgdir(dir, sizeof dir);
	snprintf(pth, sizeof pth, "%s/pin", dir);
	FILE *f = fopen(pth, "r");
	if (!f) return 0;

	int got = 0;
	while (fgets(line, sizeof line, f)) {
		char h[160], pv[220];
		if (sscanf(line, "%159s %219s", h, pv) != 2) continue;
		if (strcmp(h, g_host)) continue;
		static char buf[240];
		if (!strncmp(pv, "sha256//", 8))
			snprintf(buf, sizeof buf, "%s", pv);
		else
			snprintf(buf, sizeof buf, "sha256//%s", pv);
		g_pin = buf;
		got = 1;
		break;
	}
	fclose(f);
	return got;
}

/* 写入（替换同一 host 的旧行，保留其它设备） */
static int pin_save(const char *host, const char *pinv)
{
	char dir[512], pth[600];
	camctl_cfgdir(dir, sizeof dir);
	snprintf(pth, sizeof pth, "%s/pin", dir);
	char cmd[900];
	snprintf(cmd, sizeof cmd, "mkdir -p '%s' && chmod 700 '%s'", dir, dir);
	sh_system(cmd);

	static char keep[32][400];
	int n = 0;
	FILE *f = fopen(pth, "r");
	if (f) {
		while (n < 32 && fgets(keep[n], sizeof keep[n], f)) {
			char h[160];
			if (sscanf(keep[n], "%159s", h) == 1 && !strcmp(h, host))
				continue;          /* 这台设备的旧指纹作废 */
			n++;
		}
		fclose(f);
	}

	f = fopen(pth, "w");
	if (!f) return 0;
	for (int i = 0; i < n; i++) fputs(keep[i], f);
	if (n) {
		size_t l = strlen(keep[n - 1]);
		if (l && keep[n - 1][l - 1] != '\n') fputc('\n', f);
	}
	fprintf(f, "%s %s\n", host, pinv);
	fclose(f);
	snprintf(cmd, sizeof cmd, "chmod 600 '%s'", pth);
	sh_system(cmd);
	return 1;
}

static void camctl_ensure_files(void)
{
	static int done = 0;
	if (done) return;
	done = 1;
	char dir[512], pth[600], cmd[900];
	FILE *f;
	camctl_cfgdir(dir, sizeof dir);
	snprintf(cmd, sizeof cmd, "mkdir -p '%s' && chmod 700 '%s' 2>/dev/null", dir, dir);
	sh_system(cmd);

	snprintf(pth, sizeof pth, "%s/manifest.xml", dir);
	f = fopen(pth, "w");
	if (f) { fwrite(CAMCTL_MANIFEST, 1, strlen(CAMCTL_MANIFEST), f); fclose(f); }

	snprintf(pth, sizeof pth, "%s/sign.py", dir);
	f = fopen(pth, "w");
	if (f) { fwrite(SIGN_PY, 1, strlen(SIGN_PY), f); fclose(f); }
	snprintf(cmd, sizeof cmd, "chmod 600 '%s/manifest.xml' '%s/sign.py' 2>/dev/null", dir, dir);
	sh_system(cmd);
}

static const char *camctl_manifest_b64(void)
{
	static char b64[8192];
	if (b64[0]) return b64;
	char dir[512], pth[600], cmd[1000], out[8192];
	camctl_ensure_files();
	camctl_cfgdir(dir, sizeof dir);
	snprintf(pth, sizeof pth, "%s/manifest.xml", dir);
	snprintf(cmd, sizeof cmd, "base64 -w0 '%s' 2>/dev/null", pth);
	out[0] = 0;
	if (sh_capture(cmd, out, sizeof out) != 0) return b64;
	size_t o = 0;
	for (char *q = out; *q && o + 1 < sizeof b64; q++)
		if (*q != '\n' && *q != '\r' && *q != ' ') b64[o++] = *q;
	b64[o] = 0;
	return b64;
}

/* 生成签名行：app|ts|nonce|sig；无 apppair 时返回空串（只带清单，不带签名） */
static void camctl_sign_line(const char *path, char *out, size_t cap)
{
	out[0] = 0;
	char dir[512], pth[600], cmd[2400], res[512];
	camctl_ensure_files();
	camctl_cfgdir(dir, sizeof dir);
	snprintf(pth, sizeof pth, "%s/apppair.txt", dir);
	if (access(pth, R_OK) != 0) return;
	snprintf(cmd, sizeof cmd, "python3 '%s/sign.py' '%s' '%s' 2>/dev/null",
		 dir, pth, path);
	res[0] = 0;
	if (sh_capture(cmd, res, sizeof res) != 0) return;
	char *nl = strchr(res, '\n');
	if (nl) *nl = 0;
	snprintf(out, cap, "%s", res);
}

/* 裸 socket 用：三行头，带 CRLF */
static void camctl_sig_headers(const char *path, char *out, size_t cap)
{
	out[0] = 0;
	const char *mb = camctl_manifest_b64();
	char line[512];
	camctl_sign_line(path, line, sizeof line);
	snprintf(out, cap, "X-Cam-Manifest: %s\r\n", mb);
	if (!line[0]) return;
	char *app = strtok(line, "|");
	char *ts = strtok(NULL, "|");
	char *n = strtok(NULL, "|");
	char *sg = strtok(NULL, "|");
	if (!app || !ts || !n || !sg) return;
	size_t l = strlen(out);
	snprintf(out + l, cap - l, "X-App-Id: %s\r\nX-App-Sig: ts=%s;nonce=%s;sig=%s\r\n",
		 app, ts, n, sg);
	if (g_cam_pass[0]) {
		l = strlen(out);
		snprintf(out + l, cap - l, "X-Cam-Pass: %s\r\n", g_cam_pass);
	}
	if (g_web_tok[0]) {
		l = strlen(out);
		snprintf(out + l, cap - l, "X-Web-Token: %s\r\n", g_web_tok);
	}
}

/* curl 用：-H 参数串（值里不能有 CRLF） */
static void camctl_curl_hdr(const char *path, char *out, size_t cap)
{
	out[0] = 0;
	const char *mb = camctl_manifest_b64();
	char line[512];
	camctl_sign_line(path, line, sizeof line);
	snprintf(out, cap, " -H 'X-Cam-Manifest: %s'", mb);
	if (!line[0]) return;
	char *app = strtok(line, "|");
	char *ts = strtok(NULL, "|");
	char *n = strtok(NULL, "|");
	char *sg = strtok(NULL, "|");
	if (!app || !ts || !n || !sg) return;
	size_t l = strlen(out);
	snprintf(out + l, cap - l, " -H 'X-App-Id: %s' -H 'X-App-Sig: ts=%s;nonce=%s;sig=%s'",
		 app, ts, n, sg);
	if (g_cam_pass[0]) {
		l = strlen(out);
		snprintf(out + l, cap - l, " -H 'X-Cam-Pass: %s'", g_cam_pass);
	}
	if (g_web_tok[0]) {
		l = strlen(out);
		snprintf(out + l, cap - l, " -H 'X-Web-Token: %s'", g_web_tok);
	}
}

static int cmd_pair(int argc, char **argv)
{
	if (argc < 2 || !argv[1][0]) {
		of("%s\n", "用法：camctl pair <配对码>   （配对码在 APP 主界面显示，10 分钟有效）");
		return 2;
	}
	char path[256];
	snprintf(path, sizeof path, "/api/pair?app=camctl/termux&pair=%s", argv[1]);
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", path, NULL, &b, &n, 10000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("配对失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	/* 服务端回：app=… / key=… / cert=… */
	if (!strstr(b, "key=")) {
		of("%s%s\n", ERC("配对失败："), b);
		free(b);
		return 1;
	}
	char dir[512], pth[600], cmd[900];
	camctl_ensure_files();
	camctl_cfgdir(dir, sizeof dir);
	snprintf(pth, sizeof pth, "%s/apppair.txt", dir);
	FILE *f = fopen(pth, "w");
	if (!f) { of("%s%s\n", ERC("写入失败："), pth); free(b); return 1; }
	fwrite(b, 1, strlen(b), f);
	fclose(f);
	snprintf(cmd, sizeof cmd, "chmod 600 '%s' 2>/dev/null", pth);
	sh_system(cmd);

	char app[80] = "camctl/termux", cert[128] = "";
	for (char *l = strtok(b, "\n"); l; l = strtok(NULL, "\n")) {
		if (!strncmp(l, "app=", 4)) snprintf(app, sizeof app, "%s", l + 4);
		else if (!strncmp(l, "cert=", 5)) snprintf(cert, sizeof cert, "%s", l + 5);
	}
	of("%s%s\n", OKC("已配对："), app);
	if (cert[0]) of("证书指纹：%s\n", cert);
	of("密钥已存到私有目录：%s（权限 600）\n", pth);
	free(b);
	return 0;
}


static int ensure_cam_pass(void);
static void urlenc(const char *in, char *out, size_t cap);


static int json_str(const char *json, const char *key, char *out, size_t n);
static int json_arr_strings(const char *json, const char *key, char out[][64], int max);
static int json_bool(const char *j, const char *key, int dflt);



/* 井号进度条：用真实端口探测驱动，不做假动画 */
static void bar(int pct)
{
	const int cells = 24;
	int n = pct * cells / 100;
	char b[64];
	int o = 0;
	b[o++] = '[';
	for (int i = 0; i < cells; i++) b[o++] = (i < n) ? '#' : ' ';
	b[o++] = ']'; b[o++] = ' '; b[o] = 0;
	fprintf(stdout, "\r%s%3d%%", b, pct);
	fflush(stdout);
}

static int port_up(void)
{
	int fd = tcp_connect(g_app_port, 1200);
	if (fd < 0) return 0;
	close(fd);
	return 1;
}

/* 重启进度：先等它掉线（0→50%），再等它回来（50→100%） */
static int wait_reload(void)
{
	int pct = 0;
	if (!port_up()) {
		pct = 50;
		bar(pct);
	} else {
		int i;
		for (i = 0; i < 50; i++) {           /* 最多 5 秒等它断开 */
			if (!port_up()) { pct = 50; bar(pct); break; }
			bar(i * 50 / 50);
			usleep(100000);
		}
		if (pct < 50) { pct = 50; bar(pct); }
	}
	int ok = 0;
	for (int i = 0; i < 100; i++) {            /* 最多 15 秒等它回来 */
		if (port_up()) { ok = 1; break; }
		bar(50 + i * 45 / 100);
		usleep(150000);
	}
	bar(ok ? 100 : 95);
	fputc('\n', stdout);
	fflush(stdout);
	return ok;
}

/* ---- 交换机式：save config（保存）/ reload（重启） ---- */

static int cmd_save(int argc, char **argv)
{
	if (argc >= 2 && strcmp(argv[1], "config") && strcmp(argv[1], "cfg")) {
		of("%s\n", "用法：camctl save config");
		return 2;
	}
	if (ensure_cam_pass() < 1) { of("%s\n", ERC("未通过口令校验")); return 1; }
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", "/api/save", NULL, &b, &n, 8000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("保存失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	if (strstr(b, "\"ok\":true")) {
		char f[256] = "";
		json_str(b, "file", f, sizeof f);
		of("%s\n", OKC("配置已保存"));
		if (f[0]) of("  快照：%s\n", f);
		of("%s\n", DMC("之后 reload 会先按这份快照恢复，再重启采集"));
	} else {
		of("%s%s\n", ERC("保存失败："), b);
	}
	free(b);
	return 0;
}

static int cmd_reload(int argc, char **argv)
{
	(void)argc; (void)argv;
	if (ensure_cam_pass() < 1) { of("%s\n", ERC("未通过口令校验")); return 1; }
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", "/api/reload", NULL, &b, &n, 10000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("重启失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	if (strstr(b, "\"ok\":true")) {
		of("%s\n", OKC("已下发重启"));
		of("%s\n", DMC("先按 saved.conf 恢复（没有就用当前配置），再重建采集与服务"));
		free(b); b = NULL;
		int ok = wait_reload();
		if (ok) of("%s\n", OKC("服务已回来"));
		else of("%s\n", ERC("等了 15 秒还没回来，查 $PREFIX/tmp 或 /sdcard/CamStream/camstream.log"));
		return 0;
	} else {
		of("%s%s\n", ERC("重启失败："), b);
	}
	free(b);
	return 0;
}

/* ---- 远程配置模式：off / https（浏览器）/ ssh（专用客户端走隧道） ---- */

static void remote_show(const char *mode)
{
	if (!strcmp(mode, "https")) {
		of("%s\n", OKC("远程配置：HTTPS 模式（给浏览器用）"));
		of("  私网内任意浏览器可访问 https://<本机IP>:%d/ ，先输 6 位配对码换 token，再按需输口令\n", g_app_port);
	} else if (!strcmp(mode, "ssh")) {
		of("%s\n", OKC("远程配置：SSH 模式（给专用客户端用）"));
		of("  只认本机回环，远程请先建隧道：ssh -L %d:127.0.0.1:%d <user>@<ip> -p <端口>\n", g_app_port, g_app_port);
		of("  隧道建成后，客户端连 127.0.0.1:%d 即等价本机\n", g_app_port);
	} else {
		of("%s\n", OKC("远程配置：关闭（off）"));
		of("  只有本机 127.0.0.1 能读写 /api/*；局域网/远程一律拒绝\n");
	}
}

static int remote_get(void)
{
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", "/api/remote", NULL, &b, &n, 6000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("读取失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	char mode[32] = "off";
	json_str(b, "mode", mode, sizeof mode);
	free(b);
	remote_show(mode);
	return 0;
}

static int cmd_remote(int argc, char **argv)
{
	if (argc <= 1 || !strcmp(argv[1], "status") || !strcmp(argv[1], "show"))
		return remote_get();

	const char *m = argv[1];
	if (!strcmp(m, "browser") || !strcmp(m, "web") || !strcmp(m, "443")) m = "https";
	if (!strcmp(m, "tunnel") || !strcmp(m, "client")) m = "ssh";
	if (!strcmp(m, "close") || !strcmp(m, "disable") || !strcmp(m, "none")) m = "off";
	if (strcmp(m, "https") && strcmp(m, "ssh") && strcmp(m, "off")) {
		of("%s\n", "用法：camctl remote [https|ssh|off]   （不带参数=看当前）");
		return 2;
	}
	if (ensure_cam_pass() < 1) { of("%s\n", ERC("未通过口令校验")); return 1; }
	char path[128];
	snprintf(path, sizeof path, "/api/remote?mode=%s", m);
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", path, NULL, &b, &n, 8000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("设置失败："), b ? b : "服务未响应");
		if (code == 401 && b && strstr(b, "signature"))
			of("%s\n", DMC("提示：先 camctl pair <配对码>"));
		free(b);
		return 1;
	}
	free(b);
	remote_show(m);
	return 0;
}

/* ---- 网络设置：入站 / 出站规则（对应 APP 的规则表） ---- */

static int net_call(const char *query, char **out, size_t *olen)
{
	char path[1024];
	snprintf(path, sizeof path, "/api/rules?%s", query);
	return http_req("GET", path, NULL, out, olen, 8000);
}

static int net_list(const char *dir)
{
	char q[128];
	if (dir && dir[0]) snprintf(q, sizeof q, "op=list&fmt=text&dir=%s", dir);
	else snprintf(q, sizeof q, "op=list&fmt=text");
	char *b = NULL; size_t n = 0;
	int code = net_call(q, &b, &n);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("读取失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	if (!b[0]) { of("%s\n", DMC("（空，没有规则）")); free(b); return 0; }
	of("%s\n", BDC("序号  方向  动作   状态  地址            端口     名字"));
	/* 服务端一行一条：i \t in/out \t action \t on/off \t addr \t ports \t name */
	for (char *line = strtok(b, "\n"); line; line = strtok(NULL, "\n")) {
		char buf[512];
		snprintf(buf, sizeof buf, "%s", line);
		char *f[7] = {0};
		int k = 0;
		for (char *t = strtok(buf, "\t"); t && k < 7; t = strtok(NULL, "\t")) f[k++] = t;
		if (k >= 4) {
			of("%-5s %-5s %-6s %-5s %-16s %-8s %s\n", f[0], f[1], f[2], f[3],
			   k > 4 ? f[4] : "*", k > 5 ? f[5] : "*", k > 6 ? f[6] : "");
		}
	}
	free(b);
	return 0;
}

static int net_do(int argc, char **argv)
{
	if (argc <= 0) return net_list(NULL);
	const char *c = argv[0];
	if (!strcmp(c, "list") || !strcmp(c, "ls") || !strcmp(c, "display"))
		return net_list(argc > 1 ? argv[1] : NULL);

	int write = strcmp(c, "list") && strcmp(c, "ls") && strcmp(c, "display");
	if (write && ensure_cam_pass() < 1) { of("%s\n", ERC("未通过口令校验")); return 1; }

	char q[1024], enc[256];
	if (!strcmp(c, "add")) {
		if (argc < 4) {
			of("%s\n", "用法：add <in|out> <allow|deny|ask> <地址> [端口] [名字]");
			return 1;
		}
		const char *dir = (!strcmp(argv[1], "out") || !strcmp(argv[1], "1")) ? "out" : "in";
		urlenc(argv[3], enc, sizeof enc);
		snprintf(q, sizeof q, "op=add&dir=%s&action=%s&addr=%s", dir, argv[2], enc);
		if (argc > 4 && argv[4][0]) {
			urlenc(argv[4], enc, sizeof enc);
			size_t l = strlen(q);
			snprintf(q + l, sizeof q - l, "&ports=%s", enc);
		}
		if (argc > 5 && argv[5][0]) {
			urlenc(argv[5], enc, sizeof enc);
			size_t l = strlen(q);
			snprintf(q + l, sizeof q - l, "&name=%s", enc);
		}
	} else if (!strcmp(c, "del") || !strcmp(c, "delete") || !strcmp(c, "rm")) {
		if (argc < 2) { of("%s\n", "用法：del <序号>"); return 1; }
		snprintf(q, sizeof q, "op=del&i=%s", argv[1]);
	} else if (!strcmp(c, "enable") || !strcmp(c, "disable")) {
		if (argc < 2) { of("%s\n", "用法：enable|disable <序号>"); return 1; }
		snprintf(q, sizeof q, "op=%s&i=%s", c, argv[1]);
	} else if (!strcmp(c, "clear")) {
		const char *dir = argc > 1 ? argv[1] : "all";
		snprintf(q, sizeof q, "op=clear&dir=%s", dir);
	} else {
		of("%s\n", ERC("未知子命令，输入 help 看用法"));
		return 1;
	}

	char *b = NULL; size_t n = 0;
	int code = net_call(q, &b, &n);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("设置失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	if (strstr(b, "\"ok\":true")) {
		of("%s\n", OKC("已生效"));
		if (strstr(c, "add") || strstr(c, "del") || strstr(c, "clear"))
			net_list(NULL);
	} else {
		of("%s%s\n", ERC("失败："), b);
	}
	free(b);
	return 0;
}

static void net_help(void)
{
	of("%s\n", BDC("网络设置命令"));
	of("  %-34s %s\n", "list [in|out]", "列出规则（不带参数=全部）");
	of("  %-34s %s\n", "add <in|out> <allow|deny|ask> <地址> [端口] [名字]", "加一条规则");
	of("  %-34s %s\n", "del <序号>", "删一条");
	of("  %-34s %s\n", "enable|disable <序号>", "启用 / 停用");
	of("  %-34s %s\n", "clear <in|out|all>", "清空某方向或全部");
	of("  %-34s %s\n", "back | exit", "退出子菜单");
	of("  %-34s %s\n", "history [clear]", "本会话历史命令");
	of("%s\n", DMC("直接在外面写：camctl network add in deny 192.168.1.9 12569 屏蔽那台"));
}

/* ---- 行编辑：Ctrl+C 只清行不退出，↑/↓ 翻历史（仿交换机 CLI） ---- */
#define HIST_MAX 200

static char *g_hist[HIST_MAX];
static int   g_hist_n = 0;
static struct termios g_con_old;
static int   g_con_raw = 0;

static void con_raw_off(void)
{
	if (!g_con_raw) return;
	tcsetattr(0, TCSAFLUSH, &g_con_old);
	g_con_raw = 0;
}

static void con_raw_on(void)
{
	if (g_con_raw || !isatty(0)) return;
	struct termios t;
	if (tcgetattr(0, &t) != 0) return;
	g_con_old = t;
	/* ISIG 关掉：Ctrl+C 不再产生 SIGINT，改为一个普通字节交给行编辑器 */
	t.c_lflag &= (unsigned)~(ICANON | ECHO | ISIG | IEXTEN);
	t.c_iflag &= (unsigned)~(IXON | ICRNL);
	t.c_oflag |= OPOST;
	t.c_cc[VMIN] = 1;
	t.c_cc[VTIME] = 0;
	if (tcsetattr(0, TCSAFLUSH, &t) == 0) { g_con_raw = 1; atexit(con_raw_off); }
}

/* 历史落盘：跨会话保留，跟交换机 display history-command 一个意思 */
static char *hist_path(void)
{
	static char p[512];
	const char *home = getenv("HOME");
	if (!home || !*home) { p[0] = 0; return p; }
	snprintf(p, sizeof p, "%s/.config/camstream/history", home);
	return p;
}

static int g_hist_loaded = 0;

static void hist_load(void)
{
	if (g_hist_loaded) return;
	g_hist_loaded = 1;
	char *p = hist_path();
	if (!*p) return;
	FILE *f = fopen(p, "r");
	if (!f) return;
	char line[512];
	while (fgets(line, sizeof line, f) && g_hist_n < HIST_MAX) {
		char *nl = strchr(line, '\n'); if (nl) *nl = 0;
		if (!*line) continue;
		g_hist[g_hist_n++] = strdup(line);
	}
	fclose(f);
}

static void hist_append_file(const char *s)
{
	char *p = hist_path();
	if (!*p) return;
	char dir[512], mc[640];
	snprintf(dir, sizeof dir, "%s/.config/camstream", getenv("HOME"));
	snprintf(mc, sizeof mc, "mkdir -p '%s'", dir);
	if (system(mc) != 0) return;
	FILE *f = fopen(p, "a");
	if (!f) return;
	fprintf(f, "%s\n", s);
	fclose(f);
}

static void hist_file_truncate(void)
{
	char *p = hist_path();
	if (!*p) return;
	FILE *f = fopen(p, "w");
	if (f) fclose(f);
}

/* 环形写满时把落盘文件重写成内存里的最后 HIST_MAX 条，避免无限增长 */
static void hist_rewrite_file(void)
{
	char *p = hist_path();
	if (!*p) return;
	FILE *f = fopen(p, "w");
	if (!f) return;
	for (int i = 0; i < g_hist_n; i++) fprintf(f, "%s\n", g_hist[i]);
	fclose(f);
}

static void hist_add(const char *s)
{
	if (!s || !*s) return;
	if (!strcmp(s, "quit") || !strcmp(s, "exit") || !strcmp(s, "back")) return;  /* 退出类不记 */
	if (g_hist_n > 0 && !strcmp(g_hist[g_hist_n - 1], s)) return;   /* 连续重复不记 */
	if (g_hist_n == HIST_MAX) {
		free(g_hist[0]);
		memmove(&g_hist[0], &g_hist[1], sizeof(char *) * (HIST_MAX - 1));
		g_hist_n--;
		g_hist[g_hist_n++] = strdup(s);
		hist_append_file(s);
		hist_rewrite_file();
		return;
	}
	g_hist[g_hist_n++] = strdup(s);
	hist_append_file(s);
}

static void hist_print(void)
{
	if (!g_hist_n) { of("%s\n", DMC("（本次会话还没有历史命令）")); return; }
	for (int i = 0; i < g_hist_n; i++) of("  %3d  %s\n", i + 1, g_hist[i]);
}

static void hist_clear(void)
{
	for (int i = 0; i < g_hist_n; i++) free(g_hist[i]);
	g_hist_n = 0;
	of("%s\n", OKC("历史记录已清空"));
	hist_file_truncate();
}

/* 控制台里 Ctrl+C 一律不退出：raw 模式把它当普通字节，非 tty 时挡掉 SIGINT */
static int g_intr_depth = 0;

static void con_intr_on(void)
{
	if (g_intr_depth++ == 0) signal(SIGINT, SIG_IGN);
}

static void con_intr_off(void)
{
	if (g_intr_depth > 0 && --g_intr_depth == 0) signal(SIGINT, SIG_DFL);
}

static int con_getc(void)
{
	unsigned char c;
	if (read(0, &c, 1) == 1) return (int)c;
	return EOF;
}

/* ---------------- 行编辑：左右移动光标 + Tab 补全（仿华为交换机） ---------------- */

/* 补全表：命令 + 子命令。华为那种做法——候选唯一就直接补上并加空格，
   候选多个就先把公共前缀补齐，再把候选项另起一行列出来，然后把这一行原样重画。 */
typedef struct { const char *name; const char *sub[14]; } comp_item;

static const comp_item COMP_USER[] = {
	{"display", {"status", "current-configuration", "network", NULL}},
	{"ident", {"show", NULL}},
	{"local", {"show", NULL}},
	{"history", {"clear", NULL}},
	{"system-view", {NULL}},
	{"sys", {NULL}},
	{"help", {NULL}},
	{"quit", {NULL}},
	{NULL, {NULL}}
};

static const comp_item COMP_CFG[] = {
	{"camera", {"0", "1", NULL}},
	{"preset", {"480p", "720p", "1080p", NULL}},
	{"quality", {NULL}},
	{"mode", {"jpeg", "raw", NULL}},
	{"fps", {NULL}},
	{"rot", {"0", "90", "180", "270", NULL}},
	{"port", {NULL}},
	{"ident", {"name", "reset", NULL}},
	{"local", {"address", "clear", NULL}},
	{"network", {NULL}},
	{"remote", {"https", "ssh", "off", NULL}},
	{"save", {"config", NULL}},
	{"reload", {NULL}},
	{"reset", {"password", NULL}},
	{"export", {NULL}},
	{"import", {NULL}},
	{"history", {"clear", NULL}},
	{"return", {NULL}},
	{"ret", {NULL}},
	{"quit", {NULL}},
	{NULL, {NULL}}
};

static const comp_item COMP_NET[] = {
	{"list", {"in", "out", NULL}},
	{"add", {"in", "out", NULL}},
	{"del", {NULL}},
	{"enable", {NULL}},
	{"disable", {NULL}},
	{"clear", {"in", "out", "all", NULL}},
	{"history", {"clear", NULL}},
	{"back", {NULL}},
	{"exit", {NULL}},
	{NULL, {NULL}}
};

static int g_comp_ctx;          /* 0 用户视图 / 1 配置视图 / 2 network 子菜单 */

static const comp_item *comp_table(void)
{
	return g_comp_ctx == 2 ? COMP_NET : (g_comp_ctx == 1 ? COMP_CFG : COMP_USER);
}

/* 粗略显示宽度：三字节以上的 UTF-8 当两列（中文），其余一列 */
static size_t dispw(const char *s, size_t n)
{
	size_t w = 0, i = 0;
	while (i < n) {
		unsigned char c = (unsigned char)s[i];
		int bytes = (c < 0x80) ? 1 : ((c >> 5) == 6 ? 2 : ((c >> 4) == 14 ? 3 : 4));
		w += (bytes >= 3) ? 2 : 1;
		i += (size_t)bytes;
	}
	return w;
}

static size_t u8_prev(const char *s, size_t cur)
{
	if (cur == 0) return 0;
	size_t i = cur - 1;
	while (i > 0 && ((unsigned char)s[i] & 0xC0) == 0x80) i--;
	return i;
}

static size_t u8_next(const char *s, size_t len, size_t cur)
{
	if (cur >= len) return len;
	size_t i = cur + 1;
	while (i < len && ((unsigned char)s[i] & 0xC0) == 0x80) i++;
	return i;
}

/* 原样重画这一行，并把光标摆回编辑位置 */
static void con_paint2(const char *prompt, const char *buf, size_t len, size_t cur)
{
	fputc('\r', stdout);
	fputs("\033[K", stdout);
	oputs(prompt);
	if (len) fwrite(buf, 1, len, stdout);
	size_t back = (cur < len) ? dispw(buf + cur, len - cur) : 0;
	if (back) fprintf(stdout, "\033[%zuD", back);
	fflush(stdout);
}

/* 把 [ws,cur) 换成 s；addspace 时补一个空格 */
static int repl_range(char *buf, size_t cap, size_t *plen, size_t *pcur,
		      size_t ws, size_t cur, const char *s, int addspace)
{
	size_t sl = strlen(s), len = *plen;
	size_t ins = sl + (addspace ? 1u : 0u);
	size_t add = ins - (cur - ws);
	if (len + add + 1 > cap) return 0;
	memmove(buf + ws + ins, buf + cur, len - cur);
	memcpy(buf + ws, s, sl);
	if (addspace) buf[ws + sl] = ' ';
	*plen = len + add;
	buf[*plen] = 0;
	*pcur = ws + ins;
	return 1;
}

/* Tab：补全光标所在的那个词 */
static void comp_apply(char *buf, size_t cap, size_t *plen, size_t *pcur)
{
	size_t len = *plen, cur = *pcur;
	if (cur > len) cur = len;
	size_t ws = cur;
	while (ws > 0 && buf[ws - 1] != ' ' && buf[ws - 1] != '\t') ws--;

	char w[128];
	size_t wl = cur - ws;
	if (wl >= sizeof w) wl = sizeof w - 1;
	memcpy(w, buf + ws, wl);
	w[wl] = 0;

	/* 数一下当前词前面还有几个完整词，0 个=补命令，1 个=补子命令 */
	int ntok = 0;
	size_t firstEnd = 0;
	for (size_t i = 0; i < ws; i++) {
		int sep = (i == 0) || buf[i - 1] == ' ' || buf[i - 1] == '\t';
		if (sep && buf[i] != ' ' && buf[i] != '\t') {
			if (ntok == 0) {
				size_t j = i;
				while (j < ws && buf[j] != ' ' && buf[j] != '\t') j++;
				firstEnd = j;
			}
			ntok++;
		}
	}

	const comp_item *tb = comp_table();
	const char *cand[64];
	int nc = 0;
	if (ntok == 0) {
		for (int i = 0; tb[i].name && nc < 64; i++) cand[nc++] = tb[i].name;
	} else {
		char fw[64];
		size_t fl = firstEnd;
		if (fl >= sizeof fw) fl = sizeof fw - 1;
		memcpy(fw, buf, fl);
		fw[fl] = 0;
		for (int i = 0; tb[i].name; i++) {
			if (!strcmp(tb[i].name, fw)) {
				for (int j = 0; tb[i].sub[j] && nc < 64; j++) cand[nc++] = tb[i].sub[j];
				break;
			}
		}
	}
	if (!nc) { fputc('\a', stdout); fflush(stdout); return; }

	const char *hit[64];
	int nh = 0;
	for (int i = 0; i < nc; i++)
		if (!strncasecmp(cand[i], w, wl)) hit[nh++] = cand[i];
	if (!nh) { fputc('\a', stdout); fflush(stdout); return; }

	if (nh == 1) {
		repl_range(buf, cap, plen, pcur, ws, cur, hit[0], 1);
		return;
	}

	/* 多个候选：先补公共前缀，再把候选另起一行列出来 */
	char lcp[128];
	size_t l = 0;
	while (l + 1 < sizeof lcp) {
		char c0 = hit[0][l];
		if (!c0) break;
		int same = 1;
		for (int i = 1; i < nh; i++)
			if (hit[i][l] != c0) { same = 0; break; }
		if (!same) break;
		lcp[l++] = c0;
	}
	lcp[l] = 0;
	if (l > wl) repl_range(buf, cap, plen, pcur, ws, cur, lcp, 0);
	else *pcur = cur;

	fputc('\n', stdout);
	int col = 0;
	for (int i = 0; i < nh; i++) {
		fprintf(stdout, "  %-24s", hit[i]);
		if (++col % 3 == 0) fputc('\n', stdout);
	}
	if (col % 3) fputc('\n', stdout);
	fflush(stdout);
}

/* 返回行长；-1 = EOF / 主动退出；Ctrl+C 只丢这一行 */
static int con_readline(const char *prompt, char *buf, size_t cap)
{
	con_raw_on();
	char editing[512] = "";
	size_t len = 0, cur = 0;
	int hv = -1;                     /* -1 表示没在翻历史 */
	buf[0] = 0;
	con_paint2(prompt, buf, len, cur);
	while (1) {
		int c = con_getc();
		if (c == EOF) { con_raw_off(); buf[0] = 0; return -1; }
		if (c == 3) {                                          /* Ctrl+C：只清这一行 */
			fputs("^C\n", stdout);
			len = cur = 0; buf[0] = 0; hv = -1;
			con_paint2(prompt, buf, len, cur);
			continue;
		}
		if (c == 4) {                                          /* Ctrl+D：空行时退出 */
			if (len == 0) { fputc('\n', stdout); con_raw_off(); return -1; }
			if (cur < len) {
				memmove(buf + cur, buf + cur + 1, len - cur - 1);
				len--; buf[len] = 0;
				con_paint2(prompt, buf, len, cur);
			}
			continue;
		}
		if (c == '\r' || c == '\n') {
			fputc('\n', stdout); fflush(stdout);
			buf[len] = 0;
			con_raw_off();
			hist_add(buf);
			return (int)len;
		}
		if (c == 127 || c == 8) {                              /* 退格：删光标前一个字符 */
			if (cur > 0) {
				size_t p = u8_prev(buf, cur);
				memmove(buf + p, buf + cur, len - cur);
				len -= cur - p; cur = p; buf[len] = 0;
				con_paint2(prompt, buf, len, cur);
			}
			continue;
		}
		if (c == 1) { cur = 0; con_paint2(prompt, buf, len, cur); continue; }        /* Ctrl+A 行首 */
		if (c == 5) { cur = len; con_paint2(prompt, buf, len, cur); continue; }      /* Ctrl+E 行尾 */
		if (c == 11) { len = cur; buf[len] = 0; con_paint2(prompt, buf, len, cur); continue; }  /* Ctrl+K */
		if (c == 21) {                                          /* Ctrl+U 删到行首 */
			memmove(buf, buf + cur, len - cur);
			len -= cur; cur = 0; buf[len] = 0;
			con_paint2(prompt, buf, len, cur);
			continue;
		}
		if (c == 23) {                                          /* Ctrl+W 删前一个词 */
			size_t p = cur;
			while (p > 0 && buf[p - 1] == ' ') p--;
			while (p > 0 && buf[p - 1] != ' ' && buf[p - 1] != '\t') p = u8_prev(buf, p);
			if (p < cur) {
				memmove(buf + p, buf + cur, len - cur);
				len -= cur - p; cur = p; buf[len] = 0;
				con_paint2(prompt, buf, len, cur);
			}
			continue;
		}
		if (c == 12) { fputs("\033[2J\033[H", stdout); con_paint2(prompt, buf, len, cur); continue; }
		if (c == '\t') {                                        /* Tab 补全 */
			comp_apply(buf, cap, &len, &cur);
			con_paint2(prompt, buf, len, cur);
			continue;
		}
		if (c == 0x1b) {                                       /* 方向键 / Home / End / Delete */
			int a = con_getc();
			if (a != '[' && a != 'O') continue;
			int b = con_getc();
			if (b == 'A' || b == 'B') {
				if (!g_hist_n) continue;
				if (b == 'A') {
					if (hv < 0) { snprintf(editing, sizeof editing, "%s", buf); hv = g_hist_n; }
					if (hv > 0) hv--;
					snprintf(buf, cap, "%s", g_hist[hv]);
				} else {
					if (hv < 0) continue;
					hv++;
					if (hv >= g_hist_n) { hv = -1; snprintf(buf, cap, "%s", editing); }
					else snprintf(buf, cap, "%s", g_hist[hv]);
				}
				len = strlen(buf); cur = len;
				con_paint2(prompt, buf, len, cur);
				continue;
			}
			if (b == 'C') {                                    /* → */
				cur = u8_next(buf, len, cur);
				con_paint2(prompt, buf, len, cur);
				continue;
			}
			if (b == 'D') {                                    /* ← */
				cur = u8_prev(buf, cur);
				con_paint2(prompt, buf, len, cur);
				continue;
			}
			if (b == 'H') { cur = 0; con_paint2(prompt, buf, len, cur); continue; }
			if (b == 'F') { cur = len; con_paint2(prompt, buf, len, cur); continue; }
			if (b == '1' || b == '3' || b == '4') {             /* 1~ 3~ 4~ */
				int d = con_getc();
				if (d != '~') continue;
				if (b == '1') { cur = 0; con_paint2(prompt, buf, len, cur); }
				else if (b == '4') { cur = len; con_paint2(prompt, buf, len, cur); }
				else if (b == '3' && cur < len) {              /* Delete */
					size_t n = u8_next(buf, len, cur);
					memmove(buf + cur, buf + n, len - n);
					len -= n - cur; buf[len] = 0;
					con_paint2(prompt, buf, len, cur);
				}
				continue;
			}
			continue;
		}
		if (c >= 32 && c != 127) {                             /* 普通字符：插在光标处 */
			if (len + 1 < cap) {
				memmove(buf + cur + 1, buf + cur, len - cur);
				buf[cur] = (char)c;
				len++; cur++; buf[len] = 0;
				con_paint2(prompt, buf, len, cur);
			}
		}
	}
}

static int net_console(void)
{
	of("%s\n", BDC("进入网络设置（入站 / 出站规则）"));
	net_list(NULL);
	of("%s\n", DMC("输入 help 看用法，back 退出"));
	con_intr_on();
	hist_load();
	g_comp_ctx = 2;
	while (1) {
		char line[512];
		if (con_readline("net> ", line, sizeof line) < 0) { oputs("\n"); break; }
		char *argv[8] = {0};
		int argc = 0;
		char *save = NULL;
		for (char *t = strtok_r(line, " \t", &save); t && argc < 8; t = strtok_r(NULL, " \t", &save))
			argv[argc++] = t;
		if (!argc) continue;
		if (!strcmp(argv[0], "back") || !strcmp(argv[0], "exit") ||
		    !strcmp(argv[0], "quit")) break;
		if (!strcmp(argv[0], "help") || !strcmp(argv[0], "?")) { net_help(); continue; }
		if (!strcmp(argv[0], "history")) {
			if (argc > 1 && !strcmp(argv[1], "clear")) hist_clear();
			else hist_print();
			continue;
		}
		net_do(argc, argv);
	}
	of("%s\n", DMC("已退出网络设置"));
	con_intr_off();
	return 0;
}

static int cmd_network(int argc, char **argv)
{
	if (argc <= 1) return net_console();
	if (!strcmp(argv[1], "help") || !strcmp(argv[1], "?")) { net_help(); return 0; }
	return net_do(argc - 1, argv + 1);
}

/* ---- 配置口令：隐藏输入、算 hash、进门校验 ---- */

static void read_hidden(const char *prompt, char *out, size_t cap)
{
	out[0] = 0;
	struct termios t, old;
	int tty = isatty(0), have = 0;
	if (tty && tcgetattr(0, &t) == 0) {
		old = t;
		t.c_lflag &= (unsigned)~ECHO;
		if (tcsetattr(0, TCSAFLUSH, &t) == 0) have = 1;
	}
	fputs(prompt, stdout); fflush(stdout);
	size_t o = 0; int c;
	while ((c = getchar()) != EOF && c != '\n' && o + 1 < cap) out[o++] = (char)c;
	out[o] = 0;
	if (have) { tcsetattr(0, TCSAFLUSH, &old); fputc('\n', stdout); }
}

/* sha256("camstream-pass:"+明文) —— 与服务端 Config.checkPass 同算法 */
static void pass_hex(const char *pass, char *out, size_t cap)
{
	out[0] = 0;
	char dir[512], tf[600], cmd[1600], res[128];
	camctl_cfgdir(dir, sizeof dir);
	snprintf(tf, sizeof tf, "%s/.pwtmp", dir);
	FILE *f = fopen(tf, "wb");
	if (!f) return;
	fprintf(f, "camstream-pass:%s", pass);
	fclose(f);
	snprintf(cmd, sizeof cmd, "sha256sum '%s' 2>/dev/null | cut -d' ' -f1", tf);
	res[0] = 0;
	if (sh_capture(cmd, res, sizeof res) == 0) {
		char *nl = strchr(res, '\n'); if (nl) *nl = 0;
		if (strlen(res) == 64) snprintf(out, cap, "%s", res);
	}
	unlink(tf);
}

/* 查服务端有没有设口令：1=有 0=没有 -1=不可达 */
static int server_has_pass(void)
{
	char *b = NULL; size_t n = 0;
	if (http_req("GET", "/api/status", NULL, &b, &n, 6000) != 200) { free(b); return -1; }
	int r = (b && strstr(b, "\"pass\":true")) ? 1 : 0;
	free(b);
	return r;
}

/* 取设备名称：给控制台提示符用。取不到就退回 camstream */
static void dev_fetch_name(void)
{
	char *b = NULL; size_t n = 0;
	char nm[96] = "";
	if (http_req("GET", "/api/name", NULL, &b, &n, 4000) == 200) {
		json_str(b, "name", nm, sizeof nm);
		free(b); b = NULL;
	}
	if (!nm[0] && http_req("GET", "/api/status", NULL, &b, &n, 4000) == 200) {
		json_str(b, "name", nm, sizeof nm);
	}
	free(b);
	if (!nm[0]) { snprintf(g_dev_name, sizeof g_dev_name, "camstream"); return; }
	/* 提示符里放太长会挤爆一行，截到 32 字符 */
	if (strlen(nm) > 32) nm[32] = 0;
	snprintf(g_dev_name, sizeof g_dev_name, "%s", nm);
}

/* 服务端有没有设「控制台登录密码」（/api/web/needs，不需要凭据） */
static int web_needs_console(void)
{
	char *b = NULL; size_t n = 0;
	if (http_req("GET", "/api/web/needs", NULL, &b, &n, 4000) != 200) { free(b); return 0; }
	int r = json_bool(b, "console", 0);
	free(b);
	return r;
}

/* 控制台登录：用登录密码换网页 token。成功 1，失败/放弃 0 */
static int console_login(void)
{
	if (g_web_tok[0]) return 1;
	int need = web_needs_console();
	if (!need) return 1;          /* 服务端没设登录密码：不用拦 */
	char pw[128], enc[400];
	for (int i = 0; i < 3; i++) {
		read_hidden("控制台登录密码：", pw, sizeof pw);
		if (!pw[0]) return 0;
		urlenc(pw, enc, sizeof enc);
		char path[600];
		snprintf(path, sizeof path, "/api/web/login?pass=%s", enc);
		char *b = NULL; size_t n = 0;
		int code = http_req("GET", path, NULL, &b, &n, 6000);
		int ok = (code == 200 && b && strstr(b, "token="));
		if (ok) {
			char *t = strstr(b, "token=");
			t += 6;
			size_t l = 0;
			while (t[l] && t[l] != '\n' && t[l] != '\r' && l + 1 < sizeof g_web_tok) l++;
			memcpy(g_web_tok, t, l);
			g_web_tok[l] = 0;
		}
		free(b);
		if (ok) { of("%s\n", OKC("控制台已登录")); return 1; }
		of("%s\n", ERC("登录密码不对"));
	}
	return 0;
}

/* 有口令就先要口令；返回 1=可继续 0=放弃 -1=服务不可达 */
static int ensure_cam_pass(void)
{
	if (g_cam_pass[0]) return 1;
	int hp = server_has_pass();
	if (hp < 0) return -1;
	if (hp == 0) return 1;
	char pw[128], hx[160];
	for (int i = 0; i < 3; i++) {
		read_hidden("配置口令：", pw, sizeof pw);
		if (!pw[0]) return 0;
		pass_hex(pw, hx, sizeof hx);
		if (!hx[0]) { of("%s\n", ERC("口令哈希失败")); return 0; }
		snprintf(g_cam_pass, sizeof g_cam_pass, "%s", hx);
		char *b = NULL; size_t n = 0;
		int code = http_req("GET", "/api/pass/check", NULL, &b, &n, 6000);
		int ok = (code == 200 && b && strstr(b, "\"ok\":true"));
		free(b);
		if (ok) return 1;
		g_cam_pass[0] = 0;
		of("%s\n", ERC("口令不对"));
	}
	return 0;
}

static void urlenc(const char *in, char *out, size_t cap)
{
	size_t o = 0;
	for (const unsigned char *p = (const unsigned char *)in; *p && o + 4 < cap; p++) {
		unsigned char c = *p;
		if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
		    (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~')
			out[o++] = (char)c;
		else
			o += (size_t)snprintf(out + o, cap - o, "%%%02X", c);
	}
	out[o] = 0;
}

/* camctl passwd [新口令] | passwd --clear */
static int cmd_passwd(int argc, char **argv)
{
	const char *np = NULL;
	int clear = 0;
	if (argc >= 2) {
		if (!strcmp(argv[1], "--clear") || !strcmp(argv[1], "clear")) clear = 1;
		else np = argv[1];
	}
	char p1[128] = "", p2[128] = "";
	if (!clear && !np) {
		read_hidden("新口令：", p1, sizeof p1);
		if (!p1[0]) { of("%s\n", ERC("口令为空，已取消")); return 1; }
		read_hidden("再输一次：", p2, sizeof p2);
		if (strcmp(p1, p2)) { of("%s\n", ERC("两次不一致")); return 1; }
		np = p1;
	}
	char enc[512], path[640];
	if (clear) snprintf(path, sizeof path, "/api/passwd?clear=1");
	else { urlenc(np, enc, sizeof enc); snprintf(path, sizeof path, "/api/passwd?new=%s", enc); }
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", path, NULL, &b, &n, 8000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("设置失败："), b ? b : "服务未响应");
		if (code == 401 || (b && strstr(b, "signature")))
			of("%s\n", DMC("提示：先 camctl pair <配对码>，口令端点要签名"));
		free(b);
		return 1;
	}
	if (clear) { g_cam_pass[0] = 0; of("%s\n", OKC("口令已清除，改配置不再需要口令")); }
	else of("%s\n", OKC("口令已设置；之后 camctl / APP / 网页改配置都要先输它"));
	free(b);
	return 0;
}


/* ---- 重置口令：锁屏验证 → 新口令 ---- */

static void print_lockbox(void)
{
	of("%s\n", DMC("+--------------------------------------+"));
	of("%s\n", DMC("|            锁 屏 验 证               |"));
	of("%s\n", DMC("|  重置口令前必须先验证当前身份        |"));
	of("%s\n", DMC("+--------------------------------------+"));
}

static int rotate_guard(char *tok, size_t cap)
{
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", "/api/guard/request", NULL, &b, &n, 8000);
	free(b);
	if (code != 200) return -1;
	of("%s\n", DMC("请在设备上完成系统锁屏验证（PIN / 图案 / 密码 / 指纹，本机系统界面）"));
	for (int i = 0; i < 90; i++) {
		b = NULL; n = 0;
		code = http_req("GET", "/api/guard/state", NULL, &b, &n, 6000);
		if (code == 200 && b) {
			if (strstr(b, "\"state\":\"ok\"")) {
				char *p = strstr(b, "\"token\":\"");
				if (p) {
					p += 9; size_t j = 0;
					while (*p && *p != '"' && j + 1 < cap) tok[j++] = *p++;
					tok[j] = 0;
				}
				free(b);
				return tok[0] ? 1 : 0;
			}
			if (strstr(b, "\"state\":\"deny\"")) {
				char *r = strstr(b, "\"reason\":\"");
				if (r) {
					r += 10;
					char why[64]; size_t j = 0;
					while (*r && *r != '"' && j + 1 < sizeof why) why[j++] = *r++;
					why[j] = 0;
					if (!strcmp(why, "no_device_credential"))
						of("%s\n", DMC("设备没有设置锁屏（PIN/图案），无法走系统验证"));
					else
						of("%s%s\n", ERC("系统锁屏验证未通过："), why);
				} else {
					of("%s\n", ERC("系统锁屏验证未通过"));
				}
				free(b);
				return 0;
			}
		}
		free(b);
		of(".");
		fflush(stdout);
		sleep(1);
	}
	of("\n%s\n", ERC("等待系统锁屏验证超时"));
	return 0;
}

/* camctl reset password —— 先过系统原生锁屏验证，再写新口令 */
static int cmd_reset(int argc, char **argv)
{
	if (argc < 2 || strcmp(argv[1], "password") && strcmp(argv[1], "pass") && strcmp(argv[1], "pwd")) {
		of("用法：reset password（重置配置口令，先过系统锁屏验证）\n");
		return 1;
	}
	print_lockbox();
	char tok[128] = "", n1[128] = "", n2[128] = "";
	int g = rotate_guard(tok, sizeof tok);
	if (g < 0) {
		of("%s\n", ERC("服务未响应，重置中止（若口令端点要签名，先 camctl pair <配对码>）"));
		return 1;
	}

	if (g == 0) {
		/* 设备没有锁屏凭据时退回当前口令验证，避免在这儿彻底死锁 */
		int hp = server_has_pass();
		if (hp == 1) {
			of("%s\n", DMC("改用当前口令验证（设备未设锁屏）"));
			char cur[128] = "", hx[160] = "";
			read_hidden("当前口令：", cur, sizeof cur);
			if (!cur[0]) { of("%s\n", ERC("验证未完成，已取消")); return 1; }
			pass_hex(cur, hx, sizeof hx);
			char e1[512], e2[512], path[1200];
			read_hidden("新口令：", n1, sizeof n1);
			if (!n1[0]) { of("%s\n", ERC("新口令为空，已取消")); return 1; }
			read_hidden("再输一次新口令：", n2, sizeof n2);
			if (strcmp(n1, n2)) { of("%s\n", ERC("两次不一致，已取消")); return 1; }
			urlenc(hx, e1, sizeof e1);
			urlenc(n1, e2, sizeof e2);
			snprintf(path, sizeof path, "/api/passwd?reset=1&verify=%s&new=%s", e1, e2);
			char *b = NULL; size_t n = 0;
			int code = http_req("GET", path, NULL, &b, &n, 8000);
			if (code != 200 || !b || strstr(b, "\"error\"")) {
				of("%s%s\n", ERC("重置失败："), b ? b : "服务未响应");
				free(b);
				return 1;
			}
			char hx2[160];
			pass_hex(n1, hx2, sizeof hx2);
			snprintf(g_cam_pass, sizeof g_cam_pass, "%s", strstr(b, "\"pass\":false") ? "" : hx2);
			of("%s\n", OKC("口令已重置，本会话改用新口令"));
			free(b);
			return 0;
		}
		of("%s\n", ERC("系统锁屏验证未完成，不可重置"));
		return 1;
	}

	read_hidden("新口令：", n1, sizeof n1);
	if (!n1[0]) { of("%s\n", ERC("新口令为空，已取消")); return 1; }
	read_hidden("再输一次新口令：", n2, sizeof n2);
	if (strcmp(n1, n2)) { of("%s\n", ERC("两次不一致，已取消")); return 1; }

	char e1[512], e2[512], path[1200];
	urlenc(tok, e1, sizeof e1);
	urlenc(n1, e2, sizeof e2);
	snprintf(path, sizeof path, "/api/passwd?reset=1&rtoken=%s&new=%s", e1, e2);

	char *b = NULL; size_t n = 0;
	int code = http_req("GET", path, NULL, &b, &n, 8000);
	if (code != 200 || !b) {
		of("%s%s\n", ERC("重置失败："), b ? b : "服务未响应");
		free(b);
		return 1;
	}
	if (strstr(b, "verify failed") || strstr(b, "\"error\"")) {
		of("%s%s\n", ERC("重置失败："), b);
		free(b);
		return 1;
	}
	if (strstr(b, "\"pass\":false")) {
		g_cam_pass[0] = 0;
		of("%s\n", OKC("口令已清除"));
	} else {
		char hx2[160];
		pass_hex(n1, hx2, sizeof hx2);
		snprintf(g_cam_pass, sizeof g_cam_pass, "%s", hx2);
		of("%s\n", OKC("口令已重置，本会话改用新口令"));
	}
	free(b);
	return 0;
}

static int http_req_https(const char *method, const char *path, const char *body,
			  char **out, size_t *olen, int timeout_ms)
{
	const char *td = getenv("TMPDIR");
	if (!td || !*td) td = "/tmp";

	char tf[320];
	snprintf(tf, sizeof tf, "%s/camctl-http.XXXXXX", td);
	int tfd = mkstemp(tf);
	if (tfd < 0) return -1;
	close(tfd);

	char bf[360] = "";
	char bodypart[420] = "";
	if (body) {
		snprintf(bf, sizeof bf, "%s/camctl-body.XXXXXX", td);
		int bfd = mkstemp(bf);
		if (bfd >= 0) {
			close(bfd);
			FILE *w = fopen(bf, "wb");
			if (w) {
				fwrite(body, 1, strlen(body), w);
				fclose(w);
				snprintf(bodypart, sizeof bodypart,
					 " --data-binary @\"%s\"", bf);
			}
		}
	}

	char cmd[5000];
	char hdr[3000];
	camctl_curl_hdr(path, hdr, sizeof hdr);
	/* -k 只关掉「证书链」校验（自签证书必然过不了），
	 * --pinnedpubkey 才是真正的守门人：公钥对不上，curl 直接 exit 90。
	 * 两者同时用是有效的，已在 curl 7.81/OpenSSL 3 上实测。 */
	snprintf(cmd, sizeof cmd,
		 /* --noproxy '*'：本机/局域网地址绝不能交给 http_proxy 转一圈（设过代理的机器会直接卡死） */
		 "curl -s -k --noproxy '*' --pinnedpubkey '%s' -m %d -X %s%s -o '%s' -w '%%{http_code}'%s "
		 "'https://%s:%d%s' 2>/dev/null",
		 g_pin,
		 timeout_ms / 1000 > 0 ? timeout_ms / 1000 : 2,
		 method ? method : "GET", bodypart, tf, hdr, g_host, g_app_port, path);

	char codebuf[64] = {0};
	int rc = sh_capture(cmd, codebuf, sizeof codebuf);
	if (bf[0]) unlink(bf);

	int code = atoi(codebuf);
	*out = NULL; *olen = 0;
	FILE *r = fopen(tf, "rb");
	if (r) {
		size_t cap = 65536, len = 0;
		char *acc = malloc(cap);
		if (acc) {
			while (1) {
				if (len + 1 >= cap) {
					char *p2 = realloc(acc, cap * 2);
					if (!p2) break;
					acc = p2;
					cap *= 2;
				}
				size_t got = fread(acc + len, 1, cap - len - 1, r);
				if (got == 0) break;
				len += got;
			}
			acc[len] = 0;
			*out = acc;
			*olen = len;
		}
		fclose(r);
	}
	unlink(tf);

	if (rc == 127 || rc == 126) return -3;   /* curl 没装 / 不可执行 */
	if (rc == 90) return -4;                 /* 指纹不符：中间人或换证书了 */
	if (code == 0) return -2;                /* 连不上 / 超时 / 拒绝连接 */
	return code;
}

static int http_req(const char *method, const char *path, const char *body,
		    char **out, size_t *olen, int timeout_ms)
{
	*out = NULL; *olen = 0;
	if (!g_plain) {
		int r = http_req_https(method, path, body, out, olen, timeout_ms);
		/* -4=证书指纹不符：这是攻击特征，绝不能再换明文去送死 */
		if (r == -4) { g_pin_failed = 1; pin_alarm(); return r; }
		if (r != -2 && r != -3) return r;
		/* 其余失败默认到此为止。要退明文必须由人显式开 CAMSTREAM_ALLOW_PLAIN */
		if (!g_allow_plain) return r;
		int sp = g_app_port;
		g_plain = 1;
		/* 先试同端口的明文：APP 的 HTTPS 起不来时会回落成明文，端口不变 */
		r = http_req(method, path, body, out, olen, timeout_ms);
		if (r == -2 && g_plain_port != sp) {
			g_app_port = g_plain_port;
			r = http_req(method, path, body, out, olen, timeout_ms);
		}
		g_app_port = sp;
		g_plain = 0;
		return r;
	}

	int fd = tcp_connect(g_app_port, timeout_ms);
	if (fd < 0) return -2;

	char head[8192];
	size_t blen = body ? strlen(body) : 0;
	char sig[8192];
	camctl_sig_headers(path, sig, sizeof sig);
	snprintf(head, sizeof head,
		 "%s %s HTTP/1.1\r\nHost: %s:%d\r\nUser-Agent: camctl/%s\r\n"
		 "Connection: close\r\nAccept: */*\r\n%s",
		 method, path, g_host, g_app_port, VERSION, sig);
	char extra[128] = "";
	if (body)
		snprintf(extra, sizeof extra,
			 "Content-Type: text/plain\r\nContent-Length: %zu\r\n", blen);
	size_t hl = strlen(head), el = strlen(extra);
	char *req = malloc(hl + el + blen + 8);
	if (!req) { close(fd); return -1; }
	memcpy(req, head, hl);
	memcpy(req + hl, extra, el);
	if (body) memcpy(req + hl + el, body, blen);
	size_t rl = hl + el + blen;
	memcpy(req + rl, "\r\n", 2);
	rl += 2;

	size_t off = 0;
	while (off < rl) {
		ssize_t w = write(fd, req + off, rl - off);
		if (w <= 0) { free(req); close(fd); return -1; }
		off += (size_t)w;
	}
	free(req);

	size_t cap = 65536, len = 0;
	char *acc = malloc(cap);
	if (!acc) { close(fd); return -1; }
	while (1) {
		if (len + 8192 > cap) {
			cap *= 2;
			char *p = realloc(acc, cap);
			if (!p) break;
			acc = p;
		}
		ssize_t r = read(fd, acc + len, cap - len - 1);
		if (r <= 0) break;
		len += (size_t)r;
	}
	close(fd);
	acc[len] = 0;

	char *sep = strstr(acc, "\r\n\r\n");
	if (!sep) { free(acc); return -3; }
	size_t hdrlen = (size_t)(sep - acc) + 4;
	int chunked = 0, code = 0;
	if (sscanf(acc, "HTTP/%*d.%*d %d", &code) != 1) code = 0;
	{
		char *p = acc;
		size_t rem = hdrlen;
		while (rem > 0) {
			char *nl = memchr(p, '\n', rem);
			if (!nl) break;
			size_t ll = (size_t)(nl - p);
			char line[512];
			size_t cp = ll < sizeof line - 1 ? ll : sizeof line - 1;
			memcpy(line, p, cp);
			line[cp] = 0;
			for (char *q = line; *q; q++) *q = (char)tolower((unsigned char)*q);
			if (strstr(line, "transfer-encoding:") && strstr(line, "chunked"))
				chunked = 1;
			rem -= (size_t)(nl - p) + 1;
			p = nl + 1;
		}
	}

	if (code != 200 && code != 0) {
		/* 非 200 也把正文带回去，便于看错误信息 */
	}
	if (chunked) {
		char *dec; size_t dl;
		dechunk(acc + hdrlen, len - hdrlen, &dec, &dl);
		free(acc);
		if (!dec) return -1;
		*out = dec; *olen = dl;
		return code ? code : 200;
	}
	size_t bl = len - hdrlen;
	char *b = malloc(bl + 1);
	if (!b) { free(acc); return -1; }
	memcpy(b, acc + hdrlen, bl);
	b[bl] = 0;
	free(acc);
	*out = b; *olen = bl;
	return code ? code : 200;
}

static int http_alive(void)
{
	char *b; size_t n;
	int rc = http_req("GET", "/api/status", NULL, &b, &n, 2500);
	if (rc == 200) { free(b); return 1; }
	free(b);
	return 0;
}

static int need_alive(void)
{
	if (http_alive()) return 1;
	if (g_pin_failed) return 0;   /* 原因已经说过，不再重复 */
	of("%s https://%s:%d\n", ERC("服务端没响应："), g_host, g_app_port);
	of("%s\n", DMC("  ① 服务没启动：APP 里点「启动服务」或 camctl startservice"));
	of("%s\n", DMC("  ② HTTPS 靠 curl：没装就 pkg install curl"));
	of("%s\n", DMC("  ③ 端口被改过：camctl -P <端口>，或 config --local port <端口>"));
	of("%s\n", DMC("  ④ 确实只有明文口可用：显式开 CAMSTREAM_ALLOW_PLAIN=1（口令会裸奔，慎用）"));
	return 0;
}

/* ------------------------------------------------------------------ JSON */
/**
 * 在扁平 JSON 里找一个 key 的值起点。
 *
 * 必须按「字符串 token 后面跟冒号才是 key」扫一遍，不能直接 strstr：
 * 值里出现的同名字样（比如 "kind":"scene" 里那个 scene）会先被 strstr 撞上，
 * 之后取到的位置又不是冒号，函数就白返回 NULL —— 远程读 /api/create 的返回时
 * 踩过这个坑：场景名一直是空的。
 */
static const char *json_find(const char *j, const char *key)
{
	if (!j || !key) return NULL;
	size_t kl = strlen(key);
	const char *p = j;
	while (*p) {
		if (*p != '"') { p++; continue; }
		const char *s = p + 1, *e = s;
		while (*e && *e != '"') {
			if (*e == '\\' && e[1]) e++;
			e++;
		}
		if (*e != '"') break;
		const char *a = e + 1;
		while (*a == ' ' || *a == '\t' || *a == '\n' || *a == '\r') a++;
		if (*a == ':') {                        /* 后面跟冒号：这才是 key */
			if ((size_t)(e - s) == kl && !strncmp(s, key, kl)) {
				const char *v = a + 1;
				while (*v == ' ' || *v == '\t' || *v == '\n' || *v == '\r') v++;
				return v;
			}
		}
		p = e + 1;                              /* 字符串 token 整体跳过，值里不会再被当 key */
	}
	return NULL;
}

static double json_num(const char *j, const char *key, double dflt)
{
	const char *p = json_find(j, key);
	if (!p) return dflt;
	return strtod(p, NULL);
}

static int json_bool(const char *j, const char *key, int dflt)
{
	const char *p = json_find(j, key);
	if (!p) return dflt;
	if (!strncmp(p, "true", 4)) return 1;
	if (!strncmp(p, "false", 5)) return 0;
	return dflt;
}

static int json_str(const char *j, const char *key, char *out, size_t n)
{
	const char *p = json_find(j, key);
	if (!p || *p != '"') { if (n) out[0] = 0; return 0; }
	p++;
	size_t i = 0;
	while (*p && *p != '"' && i + 1 < n) {
		if (*p == '\\' && p[1]) p++;
		out[i++] = *p++;
	}
	out[i] = 0;
	return 1;
}

/* 读字符串数组：["player","player#2"] —— 实例 id 都很短，够用 */
static int json_arr_strings(const char *j, const char *key, char out[][64], int max)
{
	const char *p = json_find(j, key);
	if (!p || *p != '[') return 0;
	p++;
	int n = 0;
	while (*p && n < max) {
		while (*p && *p != '"' && *p != ']') p++;
		if (*p != '"') break;
		p++;
		int i = 0;
		while (*p && *p != '"' && i < 63) {
			if (*p == '\\' && p[1]) p++;
			out[n][i++] = *p++;
		}
		out[n][i] = 0;
		n++;
		if (*p == '"') p++;
	}
	return n;
}

/* ------------------------------------------------------------------ status */
static void fmt_uptime(double s, char *out, size_t n)
{
	long v = (long)s;
	snprintf(out, n, "%ld:%02ld:%02ld", v / 3600, (v % 3600) / 60, v % 60);
}

static int cmd_status(int argc, char **argv)
{
	(void)argc; (void)argv;
	if (!need_alive()) return 1;
	char *b; size_t n;
	if (http_req("GET", "/api/status", NULL, &b, &n, 5000) != 200) {
		of("%s\n", ERC("读状态失败"));
		free(b);
		return 1;
	}
	char ip[64] = "", preset[32] = "", mode[32] = "", rot[32] = "";
	json_str(b, "ip", ip, sizeof ip);
	json_str(b, "preset", preset, sizeof preset);
	json_str(b, "mode", mode, sizeof mode);
	json_str(b, "rotation", rot, sizeof rot);
	int running = json_bool(b, "running", 0);
	char up[32]; fmt_uptime(json_num(b, "uptime", 0), up, sizeof up);

	{
		char nm[80] = "";
		json_str(b, "name", nm, sizeof nm);
		of("%s %s%s\n", BDC(nm[0] ? nm : "CamStream"), DMC(" · "), g_host);
	}
	of("  %-12s %s\n", "运行", running ? OKC("● 运行中") : WNC("○ 未启动"));
	of("  %-12s %s\n", "地址", ip);
	of("  %-12s %.0f\n", "端口", json_num(b, "port", g_app_port));
	of("  %-12s %.0f fps\n", "帧率", json_num(b, "fps", 0));
	of("  %-12s %.0f x %.0f\n", "分辨率", json_num(b, "width", 0), json_num(b, "height", 0));
	of("  %-12s %.0f\n", "在线客户端", json_num(b, "clients", 0));
	of("  %-12s %.0f\n", "已出帧", json_num(b, "frames", 0));
	of("  %-12s %.0f KB\n", "单帧大小", json_num(b, "jpegBytes", 0) / 1024.0);
	of("  %-12s %s\n", "运行时长", up);
	of("  %-12s %s\n", "摄像头", json_num(b, "camera", 0) == 0 ? "后摄(0)" : "前摄(1)");
	of("  %-12s %s\n", "分辨率档", preset);
	of("  %-12s %.0f\n", "JPEG 质量", json_num(b, "quality", 0));
	of("  %-12s %s\n", "采集模式", mode);
	of("  %-12s %.0f\n", "帧率上限", json_num(b, "maxfps", 0));
	of("  %-12s %s\n", "方向", rot);
	of("\n%shttp://%s:%.0f/video   %shttp://%s:%.0f/snapshot\n",
	   DMC("接入："), ip, json_num(b, "port", 0), DMC("快照："), ip, json_num(b, "port", 0));
	free(b);
	return 0;
}

/* ------------------------------------------------------------------ config */
static const char *opt(int argc, char **argv, const char *flag, int *used)
{
	for (int i = 0; i < argc - 1; i++) {
		if (!strcmp(argv[i], flag)) {
			if (used) *used = i + 1;
			return argv[i + 1];
		}
	}
	if (used) *used = -1;
	return NULL;
}

/* 网络子命令：把「端口 / 绑定地址」从一堆采集参数里分出来。
 * 服务端只有 /api/config?port=NNNN 一个口子，明文兼容口固定是 主口-1，
 * 所以这里只需要 -P 一个参数，别再把 -q/-f 混进来。 */
static int cmd_config_network(int argc, char **argv)
{
	if (!need_alive()) return 1;
	char *b; size_t n;
	if (http_req("GET", "/api/status", NULL, &b, &n, 5000) != 200) { free(b); return 1; }

	const char *pv = opt(argc, argv, "-P", NULL);
	if (!pv) pv = opt(argc, argv, "--port", NULL);
	if (!pv) {
		char ip[64] = "";
		json_str(b, "ip", ip, sizeof ip);
		double port = json_num(b, "port", g_app_port);
		of("%s\n", BDC("网络"));
		of("  %-10s %s\n", "监听地址", ip);
		of("  %-10s %.0f\n", "HTTPS 主口", port);
		of("  %-10s %.0f\n", "HTTP 兼容口", port - 1);
		of("%s\n", DMC("改端口：camctl config network -P <新端口>"));
		free(b);
		return 0;
	}

	int port = atoi(pv);
	if (port < 1024 || port > 65535) {
		of("%s 端口要落在 1024–65535，收到「%s」\n", ERC("参数不对："), pv);
		free(b);
		return 1;
	}

	char path[128];
	snprintf(path, sizeof path, "/api/config?port=%d", port);
	char *r; size_t rn;
	int code = http_req("GET", path, NULL, &r, &rn, 10000);
	free(r);
	if (code != 200) {
		of("%s（HTTP %d）\n", ERC("设置端口失败"), code);
		free(b);
		return 1;
	}
	g_app_port = port;
	/* 服务端只在启动时写 port.txt，改端口这条路上不会更新它；
	 * camctl 自己补写，这样下一次不带 -P 调 camctl 也能自动对上。 */
	{
		const char *home = getenv("HOME");
		if (home && *home) {
			char pth[512], cmd[640];
			snprintf(pth, sizeof pth, "%s/.config/camstream", home);
			snprintf(cmd, sizeof cmd, "mkdir -p '%s'", pth);
			if (system(cmd) == 0) {
				snprintf(pth, sizeof pth, "%s/.config/camstream/port", home);
				FILE *pf = fopen(pth, "w");
				if (pf) { fprintf(pf, "%d\n", port); fclose(pf); }
			}
		}
	}
	of("%s HTTPS %d / 明文 %d\n", OKC("已设置："), port, port - 1);
	if (g_plain)
		of("%s\n", DMC("注意：camctl 现在还在走明文口，切到新端口后请先 camctl config network 确认。"));
	free(b);
	return 0;
}

/* ================= 配置导出 / 导入 / 交互控制台 ================= */

static int cfg_apply_kv(const char *key, const char *val)
{
	char path[512];
	snprintf(path, sizeof path, "/api/config?%s=%s", key, val);
	char *r = NULL; size_t rn = 0;
	int code = http_req("GET", path, NULL, &r, &rn, 10000);
	free(r);
	return code == 200 ? 0 : 1;
}

static void cfg_show_cur(void)
{
	char *b; size_t n;
	if (http_req("GET", "/api/status", NULL, &b, &n, 5000) != 200) { free(b); return; }
	char preset[32] = "", mode[32] = "", rot[32] = "";
	json_str(b, "preset", preset, sizeof preset);
	json_str(b, "mode", mode, sizeof mode);
	json_str(b, "rotation", rot, sizeof rot);
	of("  %-10s %.0f\n", "camera", json_num(b, "camera", 0));
	of("  %-10s %s\n", "preset", preset);
	of("  %-10s %.0f\n", "quality", json_num(b, "quality", 100));
	of("  %-10s %s\n", "mode", mode);
	of("  %-10s %.0f\n", "fps", json_num(b, "maxfps", 20));
	of("  %-10s %s\n", "rotation", rot);
	of("  %-10s %.0f\n", "port", json_num(b, "port", g_app_port));
	free(b);
}

static int cfg_export(const char *file)
{
	char *b; size_t n;
	if (http_req("GET", "/api/status", NULL, &b, &n, 5000) != 200) { free(b); return 1; }
	FILE *f = fopen(file, "w");
	if (!f) { of("%s %s\n", ERC("写不了："), file); free(b); return 1; }
	fprintf(f, "# camstream-config v2\n");
	fprintf(f, "# camctl config import <本文件> 可原样下发\n");
	fprintf(f, "camera=%.0f\n", json_num(b, "camera", 0));
	char s64[64] = "";
	json_str(b, "preset", s64, sizeof s64); fprintf(f, "preset=%s\n", s64);
	fprintf(f, "quality=%.0f\n", json_num(b, "quality", 100));
	json_str(b, "mode", s64, sizeof s64); fprintf(f, "mode=%s\n", s64);
	fprintf(f, "fps=%.0f\n", json_num(b, "maxfps", 20));
	json_str(b, "rotation", s64, sizeof s64); fprintf(f, "rot=%s\n", s64);
	fprintf(f, "port=%.0f\n", json_num(b, "port", g_app_port));
	fclose(f);
	of("%s %s\n", OKC("已导出："), file);
	free(b);
	return 0;
}

static int cfg_import(const char *file)
{
	FILE *f = fopen(file, "r");
	if (!f) { of("%s %s\n", ERC("读不了："), file); return 1; }
	char q[512] = "";
	char line[256];
	int cnt = 0, bad = 0;
	while (fgets(line, sizeof line, f)) {
		char *p = line;
		while (*p == ' ' || *p == '\t') p++;
		if (*p == '#' || *p == '\n' || *p == '\r' || !*p) continue;
		char *eq = strchr(p, '=');
		if (!eq) { bad++; continue; }
		*eq = 0;
		char *v = eq + 1;
		char *e = v + strlen(v);
		while (e > v && (e[-1] == '\n' || e[-1] == '\r' || e[-1] == ' ')) *--e = 0;
		char *k = p, *ke = eq;
		while (ke > k && (ke[-1] == ' ' || ke[-1] == '\t')) *--ke = 0;
		if (!*k || !*v) { bad++; continue; }
		if (cnt++) strncat(q, "&", sizeof q - strlen(q) - 1);
		strncat(q, k, sizeof q - strlen(q) - 1);
		strncat(q, "=", sizeof q - strlen(q) - 1);
		strncat(q, v, sizeof q - strlen(q) - 1);
	}
	fclose(f);
	if (!cnt) { of("%s 文件里没有可用的 key=value\n", ERC("导入失败：")); return 1; }
	char path[1024];
	snprintf(path, sizeof path, "/api/config?%s", q);
	char *r = NULL; size_t rn = 0;
	int code = http_req("GET", path, NULL, &r, &rn, 10000);
	free(r);
	if (code != 200) { of("%s（HTTP %d）\n", ERC("下发失败"), code); return 1; }
	/* 端口若被改，记进 Termux 自己的提示文件 */
	char portv[16] = "";
	char *pp = strstr(q, "port=");
	if (pp) { pp += 5; size_t i = 0; while (*pp && *pp != '&' && i + 1 < sizeof portv) portv[i++] = *pp++; portv[i] = 0; }
	if (portv[0]) {
		int np = atoi(portv);
		if (np > 0 && np < 65536) {
			g_app_port = np;
			const char *home = getenv("HOME");
			if (home && *home) {
				char pth[512], cmd[640];
				snprintf(pth, sizeof pth, "%s/.config/camstream", home);
				snprintf(cmd, sizeof cmd, "mkdir -p '%s'", pth);
				if (system(cmd) == 0) {
					snprintf(pth, sizeof pth, "%s/.config/camstream/port", home);
					FILE *pf = fopen(pth, "w");
					if (pf) { fprintf(pf, "%d\n", np); fclose(pf); }
				}
			}
		}
	}
	of("%s %d 项%s\n", OKC("已导入："), cnt, bad ? "（跳过若干无效行）" : "");
	return 0;
}

/* ---- 交互控制台：提示符仿华为交换机 <camstream> / [camstream] ---- */

/* 提示符：用户视图 <设备名> 青色，配置视图 [设备名] 红色；每行重拼，改名立刻生效 */
static const char *prompt_for(int mode, char *buf, size_t n)
{
	char tag[128];
	snprintf(tag, sizeof tag, mode ? "[%s]" : "<%s>", g_dev_name[0] ? g_dev_name : "camstream");
	if (!tty_color()) { snprintf(buf, n, "%s ", tag); return buf; }
	snprintf(buf, n, "\033[%sm%s\033[0m ", mode ? "1;31" : "1;36", tag);
	return buf;
}

/* 用户视图只读：写命令一律挡在这里，提示先 system-view */
static int cfg_need(int mode, const char *what)
{
	if (mode) return 1;
	of("%s %s 是写操作，用户视图只读 —— 先 system-view 再改\n", ERC("不能执行："), what);
	return 0;
}

static void cfg_console_help(int mode)
{
	char pb[160];
	of("%s %s\n", BDC("当前视图"), prompt_for(mode, pb, sizeof pb));
	if (!mode) {
		of("%s\n", BDC("用户视图（只读）：只能看，不能改"));
		of("  %-26s %s\n", "display status", "看采集/网络参数（dis st）");
		of("  %-26s %s\n", "display current-configuration", "看全部配置（dis cu）");
		of("  %-26s %s\n", "display network", "看规则表");
		of("  %-26s %s\n", "ident show", "看设备名称");
		of("  %-26s %s\n", "local show", "看远端目标");
		of("  %-26s %s\n", "history [clear]", "本会话历史（↑/↓ 翻，clear 清空）");
		of("  %-26s %s\n", "system-view", "输配置口令进配置视图（简写 sys）");
		of("  %-26s %s\n", "quit", "退出控制台（Ctrl+D 同效；Ctrl+C 只清行）");
		of("%s\n", DMC("行编辑：←/→ 移光标，Home/End 行首行尾，Tab 补全（多候选另起一行列出），Ctrl+A/E/U/K/W 见常用快捷键"));
	of("%s\n", DMC("改任何配置都要先 system-view"));
		return;
	}
	of("%s\n", BDC("配置视图（可写）"));
	of("  %-26s %s\n", "camera 0|1", "后摄 / 前摄");
	of("  %-26s %s\n", "preset 480p|720p|1080p", "分辨率档");
	of("  %-26s %s\n", "quality 30-100", "JPEG 质量");
	of("  %-26s %s\n", "mode jpeg|raw", "取流模式");
	of("  %-26s %s\n", "fps 1-60", "帧率上限");
	of("  %-26s %s\n", "rot 0|90|180|270", "旋转");
	of("  %-26s %s\n", "port <端口>", "改端口（1024-65535）");
	of("  %-26s %s\n", "ident [name <新名称>|reset]", "设备标识（不带参进子菜单）");
	of("  %-26s %s\n", "local address <IP> port <端口>", "指定连哪台设备（另一台手机部署时用）");
	of("  %-26s %s\n", "local clear", "改回连本机");
	of("  %-26s %s\n", "network <子命令>", "网络设置（入站/出站规则）");
	of("  %-26s %s\n", "remote [https|ssh|off]", "远程配置模式");
	of("  %-26s %s\n", "save config", "保存当前配置到私有快照");
	of("  %-26s %s\n", "reload", "重启服务（先恢复快照再重建采集）");
	of("  %-26s %s\n", "reset password", "重置配置口令（先过系统原生锁屏验证）");
	of("  %-26s %s\n", "export / import <文件>", "导出 / 导入配置");
	of("  %-26s %s\n", "history [clear]", "本会话历史（↑/↓ 翻，clear 清空）");
	of("  %-26s %s\n", "return", "回到用户视图（简写 ret）");
	of("  %-26s %s\n", "quit", "退出控制台（Ctrl+D 同效；Ctrl+C 只清行）");
}

static int cfg_console(void)
{
	if (!need_alive()) return 1;
	if (!console_login()) {
		of("%s\n", ERC("没登录上控制台，已退出"));
		return 1;
	}
	oputs(DMC("CamStream 配置控制台 —— ? 看帮助，quit 退出，Ctrl+C 只清行，Tab 补全，←/→ 移光标\n"));
	con_intr_on();
	hist_load();
	dev_fetch_name();
	of("%s\n", BDC("当前配置"));
	cfg_show_cur();

	int mode = 0;          /* 0 = <camstream>  1 = [camstream] */
	char line[512];

	while (1) {
		char pr[160];
		g_comp_ctx = mode ? 1 : 0;
		if (con_readline(prompt_for(mode, pr, sizeof pr), line, sizeof line) < 0) {
			oputs("\n");
			break;
		}
		char *p = line;
		while (*p == ' ' || *p == '\t') p++;
		char *nl = p + strlen(p);
		while (nl > p && (nl[-1] == '\n' || nl[-1] == '\r' || nl[-1] == ' ')) *--nl = 0;
		if (!*p) continue;

		/* 取第一个词 */
		char cmd[64] = "";
		char rest[448] = "";
		size_t i = 0;
		while (*p && *p != ' ' && *p != '\t' && i + 1 < sizeof cmd) cmd[i++] = *p++;
		cmd[i] = 0;
		while (*p == ' ' || *p == '\t') p++;
		snprintf(rest, sizeof rest, "%s", p);

		if (!strcmp(cmd, "?") || !strcmp(cmd, "help")) { cfg_console_help(mode); continue; }

		if (!strcmp(cmd, "history")) {
			if (!strcmp(rest, "clear")) hist_clear();
			else hist_print();
			continue;
		}

		if (!strcmp(cmd, "quit") || !strcmp(cmd, "exit")) break;

		if (!strcmp(cmd, "return") || !strcmp(cmd, "ret")) {
			if (mode) {
				mode = 0;
				char pb[160];
				prompt_for(0, pb, sizeof pb);
				of("%s 提示符 %s\n", DMC("回到用户视图"), pb);
			}
			continue;
		}

		if (!strcmp(cmd, "save")) {
			if (!cfg_need(mode, "save")) continue;
			char *a2[2];
			a2[0] = (char *)"save";
			a2[1] = rest[0] ? rest : (char *)"config";
			cmd_save(2, a2);
			continue;
		}

		if (!strcmp(cmd, "reload") || !strcmp(cmd, "restart")) {
			if (!cfg_need(mode, "reload")) continue;
			cmd_reload(1, NULL);
			continue;
		}

		if (!strcmp(cmd, "remote")) {
			char *argv[4] = {0};
			int argc = 0;
			char *save = NULL;
			for (char *t = strtok_r(rest, " \t", &save); t && argc < 4; t = strtok_r(NULL, " \t", &save))
				argv[argc++] = t;
			if (argc == 0) remote_get();          /* 不带参＝看，用户视图允许 */
			else if (cfg_need(mode, "remote")) {
				char *a2[3];
				a2[0] = (char *)"remote";
				a2[1] = argv[0];
				a2[2] = NULL;
				cmd_remote(2, a2);
			}
			continue;
		}

		if (!strcmp(cmd, "reset")) {
			char *argv[3] = {0};
			int argc = 1;
			char *save = NULL;
			argv[0] = (char *)"reset";
			for (char *t = strtok_r(rest, " \t", &save); t && argc < 2; t = strtok_r(NULL, " \t", &save))
				argv[argc++] = t;
			argv[argc] = NULL;
			if (!cfg_need(mode, "reset password")) continue;
			cmd_reset(argc, argv);
			continue;
		}

		if (!strcmp(cmd, "ident") || !strcmp(cmd, "device") || !strcmp(cmd, "devname")) {
			char *argv[8] = {0};
			int ac = 1;
			char *sv = NULL;
			argv[0] = (char *)"ident";
			for (char *t = strtok_r(rest, " \t", &sv); t && ac < 7; t = strtok_r(NULL, " \t", &sv))
				argv[ac++] = t;
			int is_show = (ac <= 1) || !strcmp(argv[1], "show");
			if (is_show && !mode) {            /* 用户视图：只看名字 */
				cmd_ident(2, (char *[]){ (char *)"ident", (char *)"show", NULL });
			} else if (!cfg_need(mode, "ident")) {
				continue;
			} else if (ac <= 1) ident_console();     /* 配置视图只敲 ident → 子菜单 */
			else cmd_ident(ac, argv);                /* ident name xxx → 直通 */
			continue;
		}

		if (!strcmp(cmd, "local") || !strcmp(cmd, "target")) {
			char *argv[8] = {0};
			int ac = 1;
			char *sv = NULL;
			argv[0] = (char *)"local";
			for (char *t = strtok_r(rest, " \t", &sv); t && ac < 7; t = strtok_r(NULL, " \t", &sv))
				argv[ac++] = t;
			int is_show = (ac <= 1) || !strcmp(argv[1], "show");
			if (is_show && !mode) cmd_local(2, (char *[]){ (char *)"local", (char *)"show", NULL });
			else if (!cfg_need(mode, "local")) continue;
			else cmd_local(ac, argv);
			continue;
		}

		if (!strcmp(cmd, "network") || !strcmp(cmd, "net")) {
			char *argv[8] = {0};
			int argc = 0;
			char *save = NULL;
			for (char *t = strtok_r(rest, " \t", &save); t && argc < 8; t = strtok_r(NULL, " \t", &save))
				argv[argc++] = t;
			if (!cfg_need(mode, "network")) continue;
			if (argc == 0) net_console();
			else net_do(argc, argv);
			of("%s", "");
			continue;
		}

		if (!strcmp(cmd, "system-view") || !strcmp(cmd, "sys") || !strcmp(cmd, "system")) {
			if (ensure_cam_pass() < 1) { of("%s\n", ERC("未通过口令校验，留在用户视图")); continue; }
			mode = 1;
			char pb[160];
			prompt_for(1, pb, sizeof pb);
			of("%s（可写） 提示符 %s\n", DMC("进入配置视图"), pb);
			continue;
		}

	if (!strcmp(cmd, "display") || !strcmp(cmd, "dis")) {
			if (!strncmp(rest, "cu", 2) || !strcmp(rest, "current-configuration")) {
				of("%s\n", BDC("当前配置"));
				cfg_show_cur();
			} else if (!strncmp(rest, "net", 3)) {
				of("%s\n", BDC("网络规则"));
				net_list(NULL);
			} else {
				of("%s\n", BDC("运行状态"));
				char *b; size_t n;
				if (http_req("GET", "/api/status", NULL, &b, &n, 5000) == 200) {
					char ip[64] = "";
					json_str(b, "ip", ip, sizeof ip);
					of("  %-10s %s\n", "地址", ip);
					of("  %-10s %.0f\n", "端口", json_num(b, "port", g_app_port));
					of("  %-10s %.0f\n", "在线客户端", json_num(b, "clients", 0));
					of("  %-10s %.0f\n", "已出帧", json_num(b, "frames", 0));
					of("  %-10s %.0f fps\n", "实测帧率", json_num(b, "fps", 0));
				}
				free(b);
			}
			continue;
		}

		if (!strcmp(cmd, "status")) {
			of("%s\n", BDC("运行状态"));
			char *b; size_t n;
			if (http_req("GET", "/api/status", NULL, &b, &n, 5000) == 200) {
				char ip[64] = "";
				json_str(b, "ip", ip, sizeof ip);
				of("  %-10s %s\n", "地址", ip);
				of("  %-10s %.0f\n", "端口", json_num(b, "port", g_app_port));
				of("  %-10s %.0f\n", "已出帧", json_num(b, "frames", 0));
				of("  %-10s %.0f fps\n", "实测帧率", json_num(b, "fps", 0));
			}
			free(b);
			continue;
		}

		if (!strcmp(cmd, "export")) {
			if (!cfg_need(mode, "export")) continue;
			if (!rest[0]) { of("%s export <文件>\n", ERC("用法：")); continue; }
			cfg_export(rest);
			continue;
		}
		if (!strcmp(cmd, "import")) {
			if (!cfg_need(mode, "import")) continue;
			if (!rest[0]) { of("%s import <文件>\n", ERC("用法：")); continue; }
			cfg_import(rest);
			continue;
		}
		if (!strcmp(cmd, "save")) {
			if (!cfg_need(mode, "save")) continue;
			const char *home = getenv("HOME");
			char pth[512];
			if (home && *home) {
				snprintf(pth, sizeof pth, "%s/.config/camstream", home);
				char mc[640];
				snprintf(mc, sizeof mc, "mkdir -p '%s'", pth);
				system(mc);
				snprintf(pth, sizeof pth, "%s/.config/camstream/cfg.ini", home);
				cfg_export(pth);
			} else of("%s 没有 HOME\n", ERC("保存失败："));
			continue;
		}

		/* 配置视图下的 set 类命令 */
		struct { const char *name, *key; } setmap[] = {
			{"camera", "cam"}, {"cam", "cam"},
			{"preset", "preset"},
			{"quality", "quality"}, {"q", "quality"},
			{"mode", "mode"},
			{"fps", "fps"},
			{"rot", "rot"}, {"rotation", "rot"},
			{"port", "port"},
		};
		int handled = 0;
		for (size_t k = 0; k < sizeof setmap / sizeof setmap[0]; k++) {
			if (strcmp(cmd, setmap[k].name)) continue;
			if (!rest[0]) { of("%s %s <值>\n", ERC("缺参数："), setmap[k].name); handled = 1; break; }
			if (!mode) { of("%s %s 是写操作，用户视图只读 —— 先 system-view 再改\n", ERC("不能执行："), setmap[k].name); handled = 1; break; }
			if (!strcmp(setmap[k].key, "port")) {
				int np = atoi(rest);
				if (np < 1024 || np > 65535) { of("%s 端口要 1024-65535\n", ERC("参数不对：")); handled = 1; break; }
			}
			if (cfg_apply_kv(setmap[k].key, rest) == 0) {
				of("%s %s=%s\n", OKC("已生效："), setmap[k].key, rest);
				if (!strcmp(setmap[k].key, "port")) {
					g_app_port = atoi(rest);
					const char *home = getenv("HOME");
					if (home && *home) {
						char pth[512], mc[640];
						snprintf(pth, sizeof pth, "%s/.config/camstream", home);
						snprintf(mc, sizeof mc, "mkdir -p '%s'", pth);
						system(mc);
						snprintf(pth, sizeof pth, "%s/.config/camstream/port", home);
						FILE *pf = fopen(pth, "w");
						if (pf) { fprintf(pf, "%s\n", rest); fclose(pf); }
					}
				}
			} else of("%s %s\n", ERC("下发失败："), setmap[k].name);
			handled = 1;
			break;
		}
		if (!handled) of("%s %s（? 看命令）\n", ERC("不认识："), cmd);
	}
	con_intr_off();
	return 0;
}

/* ---- 远端目标：本机 camctl 连哪台设备（另一台手机/平板部署时用） ---- */
static void target_path(char *out, size_t n)
{
	const char *home = getenv("HOME");
	if (!home || !*home) { out[0] = 0; return; }
	snprintf(out, n, "%s/.config/camstream/target", home);
}

/* 返回 1 表示文件里带了端口 */
static int target_load(void)
{
	char p[512];
	target_path(p, sizeof p);
	if (!*p) return 0;
	FILE *f = fopen(p, "r");
	if (!f) return 0;
	char line[256], host[128] = "";
	int port = 0, plain = 0;
	while (fgets(line, sizeof line, f)) {
		if (!strncmp(line, "host=", 5)) { sscanf(line + 5, " %127s", host); }
		else if (!strncmp(line, "port=", 5)) { sscanf(line + 5, " %d", &port); }
		else if (!strncmp(line, "plain=", 6)) { sscanf(line + 6, " %d", &plain); }
	}
	fclose(f);
	if (*host) snprintf(g_host, sizeof g_host, "%s", host);
	if (port > 0 && port < 65536) {
		g_app_port = port;
		g_plain_port = (plain > 0 && plain < 65536) ? plain : (port > 1 ? port - 1 : 12568);
		return 1;
	}
	return 0;
}

static void target_save(void)
{
	char p[512];
	target_path(p, sizeof p);
	if (!*p) return;
	const char *home = getenv("HOME");
	char dir[512], mc[640];
	snprintf(dir, sizeof dir, "%s/.config/camstream", home);
	snprintf(mc, sizeof mc, "mkdir -p '%s'", dir);
	(void)system(mc);
	FILE *f = fopen(p, "w");
	if (!f) return;
	fprintf(f, "host=%s\nport=%d\nplain=%d\n", g_host, g_app_port, g_plain_port);
	fclose(f);
	/* 老版本的 port 文件同步一份，两个来源保持一致 */
	char pp[600];
	snprintf(pp, sizeof pp, "%s/.config/camstream/port", home);
	FILE *pf = fopen(pp, "w");
	if (pf) { fprintf(pf, "%d\n", g_app_port); fclose(pf); }
}

static void target_show(void)
{
	of("%s %s:%d\n", BDC("远端目标"), g_host, g_app_port);
	of("%s %s:%d\n", DMC("  兜底明文口"), g_host, g_plain_port);
	if (!strcmp(g_host, "127.0.0.1"))
		of("%s\n", DMC("  指向本机（这台设备自己跑服务时就是这个）"));
	else
		of("%s\n", DMC("  指向另一台设备：这个地址要能从本机访问到，且服务已启动"));
}

/* 设备标识：名字（网页抬头 / APP 标题 / OBS 源名 / status 的 name 都跟它走） */
static int cmd_ident(int argc, char **argv)
{
	const char *act = (argc > 1) ? argv[1] : "show";
	if (!strcmp(act, "show") || !strcmp(act, "?")) {
		char *b = NULL; size_t n = 0;
		char nm[120] = "";
		if (http_req("GET", "/api/name", NULL, &b, &n, 5000) == 200) json_str(b, "name", nm, sizeof nm);
		free(b);
		of("%s %s\n", BDC("设备名称："), nm[0] ? nm : DMC("(没取到)"));
		of("%s\n", DMC("  用法：ident name <新名称> ｜ ident reset ｜ ident show"));
		return 0;
	}
	if ((!strcmp(act, "reset") || !strcmp(act, "default") || !strcmp(act, "clear")
	     || !strcmp(act, "name") || !strcmp(act, "set"))
	    && ensure_cam_pass() != 1) {
		of("%s\n", ERC("没拿到配置口令，未改名（写操作要先验本人）"));
		return 1;
	}
	if (!strcmp(act, "reset") || !strcmp(act, "default") || !strcmp(act, "clear")) {
		char *b = NULL; size_t n = 0;
		char nm[120] = "";
		if (http_req("GET", "/api/name?n=", NULL, &b, &n, 8000) == 200) json_str(b, "name", nm, sizeof nm);
		of("%s%s\n", (n && strstr(b ? b : "", "\"ok\":true")) ? OKC("已恢复默认名称：") : ERC("恢复失败："),
		   b ? (nm[0] ? nm : b) : "服务未响应");
		free(b);
		return 0;
	}
	if (!strcmp(act, "name") || !strcmp(act, "set")) {
		if (argc < 3) { of("%s ident name <新名称>\n", ERC("用法：")); return 1; }
		char raw[160] = "", enc[520];
		for (int i = 2, o = 0; i < argc && argv[i]; i++) {
			if (o) raw[o++] = ' ';
			for (const char *q = argv[i]; *q && o + 1 < (int)sizeof raw; q++) raw[o++] = *q;
			raw[o] = 0;
		}
		urlenc(raw, enc, sizeof enc);
		char path[640];
		snprintf(path, sizeof path, "/api/name?n=%s", enc);
		char *b = NULL; size_t n = 0;
		int code = http_req("GET", path, NULL, &b, &n, 8000);
		int ok = (code == 200 && b && strstr(b, "\"ok\":true"));
		char nm[120] = "";
		if (b) json_str(b, "name", nm, sizeof nm);
		if (ok) of("%s %s\n", OKC("已改名为："), nm[0] ? nm : raw);
		else of("%s%s\n", ERC("改名失败："), b ? b : "服务未响应");
		free(b);
		return ok ? 0 : 1;
	}
	of("%s ident show | ident name <新名称> | ident reset\n", ERC("用法："));
	return 1;
}

/* 控制台里的「设备标识」子菜单：ident> 提示符，和 network 一样进退 */
static int ident_console(void)
{
	of("%s\n", BDC("进入设备标识（设备名称）"));
	{
		char *a1[2] = {(char *)"ident", NULL};
		cmd_ident(1, a1);
	}
	of("%s\n", DMC("  name <新名称> 改名 ｜ reset 恢复默认 ｜ show 再看 ｜ back 退出"));
	con_intr_on();
	hist_load();
	while (1) {
		char line[512];
		g_comp_ctx = 1;
		if (con_readline("ident> ", line, sizeof line) < 0) { oputs("\n"); break; }
		char *argv[8] = {0};
		int argc = 0;
		char *sv = NULL;
		for (char *t = strtok_r(line, " \t", &sv); t && argc < 8; t = strtok_r(NULL, " \t", &sv))
			argv[argc++] = t;
		if (!argc) continue;
		if (!strcmp(argv[0], "back") || !strcmp(argv[0], "exit") || !strcmp(argv[0], "quit")) break;
		if (!strcmp(argv[0], "history")) {
			if (argc > 1 && !strcmp(argv[1], "clear")) hist_clear();
			else hist_print();
			continue;
		}
		if (!strcmp(argv[0], "help") || !strcmp(argv[0], "?")) {
			of("%s\n", DMC("  show                看当前设备名称"));
			of("%s\n", DMC("  name <新名称>       改名（写操作，要先验配置口令）"));
			of("%s\n", DMC("  reset               恢复默认名称"));
			of("%s\n", DMC("  back                退出设备标识"));
			continue;
		}
		/* 把子菜单命令补上 ident 前缀再交给 cmd_ident */
		char *a2[8] = {0};
		a2[0] = (char *)"ident";
		int ac2 = 1;
		for (int i = 0; i < argc && ac2 < 7; i++) a2[ac2++] = argv[i];
		cmd_ident(ac2, a2);
	}
	of("%s\n", DMC("已退出设备标识"));
	con_intr_off();
	return 0;
}

/* 控制台登录密码：设置 / 清除 / 看状态（网页与命令行共用这一把） */
static int cmd_webpass(int argc, char **argv)
{
	if (argc < 2 || !strcmp(argv[1], "show") || !strcmp(argv[1], "?")) {
		int has = web_needs_console();
		of("%s %s\n", BDC("控制台登录密码："), has ? OKC("已设置") : DMC("没设（进控制台不拦）"));
		of("%s\n", DMC("  用法：camctl webpass <新密码> | webpass clear | webpass show"));
		return 0;
	}
	if (!strcmp(argv[1], "clear") || !strcmp(argv[1], "reset")) {
		char *b = NULL; size_t n = 0;
		int code = http_req("GET", "/api/web/setpass?clear=1", NULL, &b, &n, 6000);
		int ok = (code == 200 && b && strstr(b, "\"ok\":true"));
		of("%s%s\n", ok ? OKC("已清除控制台登录密码：") : ERC("清除失败："), b ? b : "服务未响应");
		free(b);
		return ok ? 0 : 1;
	}
	char enc[600];
	urlenc(argv[1], enc, sizeof enc);
	char path[700];
	snprintf(path, sizeof path, "/api/web/setpass?new=%s", enc);
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", path, NULL, &b, &n, 6000);
	int ok = (code == 200 && b && strstr(b, "\"ok\":true"));
	of("%s%s\n", ok ? OKC("已设置控制台登录密码：") : ERC("设置失败："), b ? b : "服务未响应");
	if (ok) of("%s\n", DMC("  网页进控制台、camctl 进控制台都用这把"));
	free(b);
	return ok ? 0 : 1;
}

/* camctl config --local address <IP> [port <端口>] | show | clear */
static int cmd_local(int argc, char **argv)
{
	if (argc <= 1) { target_show(); return 0; }
	int changed = 0;
	for (int i = 1; i < argc; i++) {
		if (!strcmp(argv[i], "show") || !strcmp(argv[i], "?")) {
			target_show();
		} else if (!strcmp(argv[i], "clear") || !strcmp(argv[i], "reset")) {
			snprintf(g_host, sizeof g_host, "127.0.0.1");
			g_app_port = 12569;
			g_plain_port = 12568;
			changed = 1;
		} else if (!strcmp(argv[i], "address") || !strcmp(argv[i], "-a")) {
			if (i + 1 >= argc) { of("%s config --local address <IP>\n", ERC("用法：")); return 1; }
			const char *h = argv[++i];
			if (!strcmp(h, "0.0.0.0") || !strcmp(h, "::") || !strcmp(h, "*")) {
				of("%s 0.0.0.0 是监听地址；连接要填对端 IP（本机就用 127.0.0.1）\n", ERC("填错了："));
				return 1;
			}
			snprintf(g_host, sizeof g_host, "%s", h);
			changed = 1;
		} else if (!strcmp(argv[i], "port") || !strcmp(argv[i], "-P")) {
			if (i + 1 >= argc) { of("%s config --local port <端口>\n", ERC("用法：")); return 1; }
			int p = atoi(argv[++i]);
			if (p <= 0 || p >= 65536) { of("%s 端口要 1-65535\n", ERC("参数不对：")); return 1; }
			g_app_port = p;
			g_plain_port = (p > 1) ? p - 1 : 12568;
			changed = 1;
		} else {
			of("%s %s\n", ERC("不认识："), argv[i]);
			of("%s\n", DMC("用法：config --local address <IP> port <端口> | show | clear"));
			return 1;
		}
	}
	if (changed) {
		target_save();
		of("%s %s:%d\n", OKC("已保存远端目标："), g_host, g_app_port);
		target_show();
	}
	return 0;
}

static int cmd_config(int argc, char **argv)
{
	if (argc > 1 && (!strcmp(argv[1], "--local") || !strcmp(argv[1], "local") || !strcmp(argv[1], "-l")))
		return cmd_local(argc - 1, argv + 1);
	if (argc > 1 && !strcmp(argv[1], "network"))
		return cmd_config_network(argc - 1, argv + 1);
	if (argc > 1 && !strcmp(argv[1], "export")) {
		if (argc <= 2) { of("%s camctl config export <文件>\n", ERC("用法：")); return 1; }
		return cfg_export(argv[2]);
	}
	if (argc > 1 && !strcmp(argv[1], "import")) {
		if (argc <= 2) { of("%s camctl config import <文件>\n", ERC("用法：")); return 1; }
		return cfg_import(argv[2]);
	}
	if (argc == 1) return cfg_console();
	if (ensure_cam_pass() < 1) { of("%s\n", ERC("未通过口令校验，已取消")); return 1; }
	if (!need_alive()) return 1;
	char *b; size_t n;
	if (http_req("GET", "/api/status", NULL, &b, &n, 5000) != 200) { free(b); return 1; }

	struct { const char *flag, *key; } map[] = {
		{"-c", "cam"}, {"--cam", "cam"},
		{"-p", "preset"}, {"--preset", "preset"},
		{"-q", "quality"}, {"--quality", "quality"},
		{"-m", "mode"}, {"--mode", "mode"},
		{"-f", "fps"}, {"--fps", "fps"},
		{"-r", "rot"}, {"--rot", "rot"},
		{"-P", "port"}, {"--port", "port"},
	};
	int nm = (int)(sizeof map / sizeof map[0]);
	char q[512] = "";
	int cnt = 0, newport = 0;
	for (int i = 0; i < nm; i++) {
		const char *v = opt(argc, argv, map[i].flag, NULL);
		if (!v) continue;
		if (cnt++) strncat(q, "&", sizeof q - strlen(q) - 1);
		strncat(q, map[i].key, sizeof q - strlen(q) - 1);
		strncat(q, "=", sizeof q - strlen(q) - 1);
		strncat(q, v, sizeof q - strlen(q) - 1);
		if (!strcmp(map[i].key, "port")) newport = atoi(v);
	}
	if (cnt == 0) {
		char preset[32] = "", mode[32] = "", rot[32] = "";
		json_str(b, "preset", preset, sizeof preset);
		json_str(b, "mode", mode, sizeof mode);
		json_str(b, "rotation", rot, sizeof rot);
		of("%s\n", BDC("当前参数"));
		of("  %-10s %.0f\n", "camera", json_num(b, "camera", 0));
		of("  %-10s %s\n", "preset", preset);
		of("  %-10s %.0f\n", "quality", json_num(b, "quality", 0));
		of("  %-10s %s\n", "mode", mode);
		of("  %-10s %.0f\n", "maxfps", json_num(b, "maxfps", 0));
		of("  %-10s %s\n", "rotation", rot);
		of("  %-10s %.0f\n", "port", json_num(b, "port", g_app_port));
		free(b);
		return 0;
	}
	if (newport && newport != g_app_port) g_app_port = newport;
	char path[1024];
	snprintf(path, sizeof path, "/api/config?%s", q);
	char *r; size_t rn;
	http_req("GET", path, NULL, &r, &rn, 10000);
	free(r);
	of("%s%s\n", OKC("已下发："), q);
	of("%s\n", DMC("服务端会重启采集，画面断一两秒属正常。"));
	free(b);
	return 0;
}

/* ------------------------------------------------------------------ log */
static int cmd_log(int argc, char **argv)
{
	if (!need_alive()) return 1;
	int follow = 0;
	int lines = 200;
	char *v;
	if ((v = (char *)opt(argc, argv, "-f", NULL)) == NULL)
		v = (char *)opt(argc, argv, "--follow", NULL);
	if (v || (argc > 1 && !strcmp(argv[1], "-f"))) follow = 1;
	for (int i = 0; i < argc; i++)
		if (!strcmp(argv[i], "-f") || !strcmp(argv[i], "--follow")) follow = 1;
	const char *nn = opt(argc, argv, "-n", NULL);
	if (!nn) nn = opt(argc, argv, "--n", NULL);
	if (nn) lines = atoi(nn);
	if (lines < 1) lines = 1;

	char path[128];
	snprintf(path, sizeof path, "/api/log?chars=%d", lines * 200);
	char *b; size_t n;
	if (http_req("GET", path, NULL, &b, &n, 20000) != 200) {
		of("%s\n", ERC("拉日志失败"));
		free(b);
		return 1;
	}
	out_raw(b, n);
	if (n && b[n - 1] != '\n') oputs("\n");
	if (!follow) { free(b); return 0; }

	oputs(DMC("—— 跟踪中，Ctrl+C 退出 ——\n"));
	char *old = b; size_t oldn = n;
	while (1) {
		struct timespec ts = {2, 0};
		nanosleep(&ts, NULL);
		char *t; size_t tn;
		if (http_req("GET", path, NULL, &t, &tn, 20000) != 200) { free(t); continue; }
		if (tn != oldn || (tn && memcmp(t, old, tn < oldn ? tn : oldn))) {
			if (oldn && tn > oldn && !memcmp(t, old, oldn)) {
				out_raw(t + oldn, tn - oldn);
			} else {
				out_raw(t, tn);
			}
			free(old);
			old = t; oldn = tn;
		} else {
			free(t);
		}
	}
	return 0;
}

/* ------------------------------------------------------------------ snap */
static int cmd_snap(int argc, char **argv)
{
	if (!need_alive()) return 1;
	const char *o = opt(argc, argv, "-o", NULL);
	const char *nn = opt(argc, argv, "-n", NULL);
	int count = nn ? atoi(nn) : 1;
	if (count < 1) count = 1;

	char dir[512];
	if (o) snprintf(dir, sizeof dir, "%s", o);
	else snprintf(dir, sizeof dir, "%s/snaps", home_dir());
	mkdir_p(dir);

	for (int i = 0; i < count; i++) {
		char *b; size_t n;
		int rc = http_req("GET", "/snapshot", NULL, &b, &n, 20000);
		if (rc != 200 || n < 100) {
			of("%s\n", ERC("拿到的数据太小，可能服务端没出帧"));
			free(b);
			return 1;
		}
		char ts[64];
		time_t t = time(NULL);
		struct tm tmv;
		localtime_r(&t, &tmv);
		strftime(ts, sizeof ts, "%m%d-%H%M%S", &tmv);
		char p[700];
		snprintf(p, sizeof p, "%s/snap-%s-%02d.jpg", dir, ts, i + 1);
		FILE *f = fopen(p, "wb");
		if (!f) { of("%s\n", ERC("写入失败")); free(b); return 1; }
		fwrite(b, 1, n, f);
		fclose(f);
		of("  %s %s %s\n", OKC("✔"), p, DMC(""));
		of("%s%.0f KB\n", DMC("            "), n / 1024.0);
		free(b);
		if (i + 1 < count) sleep(1);
	}
	return 0;
}

/* ------------------------------------------------------------------ url */
static int cmd_url(int argc, char **argv)
{
	(void)argc; (void)argv;
	if (!need_alive()) return 1;
	char *b; size_t n;
	if (http_req("GET", "/api/status", NULL, &b, &n, 5000) != 200) { free(b); return 1; }
	char ip[64] = "";
	json_str(b, "ip", ip, sizeof ip);
	double port = json_num(b, "port", g_app_port);
	char line[256];
	snprintf(line, sizeof line, "%s://%s:%.0f/video", g_plain ? "http" : "https", ip, port);
	of("OBS 源地址   %s\n", BDC(line));
	snprintf(line, sizeof line, "%s://%s:%.0f/snapshot", g_plain ? "http" : "https", ip, port);
	of("单张快照     %s\n", BDC(line));
	snprintf(line, sizeof line, "%s://%s:%.0f/", g_plain ? "http" : "https", ip, port);
	of("网页控制台   %s\n", BDC(line));
	snprintf(line, sizeof line, "%s://%s:%.0f/api/status", g_plain ? "http" : "https", ip, port);
	of("状态接口     %s\n", DMC(line));
	of("\n%s\n", DMC("OBS → 添加源 → Camera Streaming Service → 填第一行"));
	free(b);
	return 0;
}

/* ------------------------------------------------------------------ 版本 */
static void ver_path(char *p, size_t n)
{
	snprintf(p, n, "%s/.camstream_version", home_dir());
}

static void ver_read(char *out, size_t n)
{
	char p[512];
	ver_path(p, sizeof p);
	FILE *f = fopen(p, "r");
	if (!f) { if (n) out[0] = 0; return; }
	size_t l = fread(out, 1, n - 1, f);
	out[l] = 0;
	fclose(f);
	while (l && (out[l - 1] == '\n' || out[l - 1] == '\r')) out[--l] = 0;
}

static void ver_write(const char *v)
{
	char p[512];
	ver_path(p, sizeof p);
	FILE *f = fopen(p, "w");
	if (!f) return;
	fprintf(f, "%s\n", v);
	fclose(f);
}

/* 把 1.6.7 / v1.7.0 之类拆成数字序列 */
static int ver_cmp(const char *a, const char *b)
{
	long x[8] = {0}, y[8] = {0};
	int ix = 0, iy = 0;
	for (const char *p = a; *p && ix < 8;) {
		if (isdigit((unsigned char)*p)) {
			x[ix++] = strtol(p, (char **)&p, 10);
		} else p++;
	}
	for (const char *p = b; *p && iy < 8;) {
		if (isdigit((unsigned char)*p)) {
			y[iy++] = strtol(p, (char **)&p, 10);
		} else p++;
	}
	for (int i = 0; i < 8; i++) {
		if (x[i] < y[i]) return -1;
		if (x[i] > y[i]) return 1;
	}
	return 0;
}

/* ------------------------------------------------------------------ update-app */
/* ---- Shizuku 静默安装（跟 APP 里「检查更新」同一条通道） ----
 * 只认 rish —— Shizuku 官方提供的 shell 包装，用户自己在 Termux 里 rish 装过一次
 * 才会有。没有它就不猜、不降级，调用方退回系统安装器。 */
static int shz_available(void)
{
	char out[256];
	if (sh_capture("command -v rish 2>/dev/null", out, sizeof out) != 0) return 0;
	return out[0] != 0 && out[0] != '\n';
}

static int shz_install(const char *apk)
{
	char cmd[1400], out[768];
	if (!apk || !*apk) return 0;
	snprintf(cmd, sizeof cmd, "rish -c \"pm install -r '%s'\" 2>&1", apk);
	if (sh_capture(cmd, out, sizeof out) != 0) return 0;
	return strstr(out, "Success") != NULL;
}

static int cmd_update_app(int argc, char **argv)
{
	int check = 0, force = 0;
	for (int i = 1; i < argc; i++) {
		if (!strcmp(argv[i], "--check")) check = 1;
		if (!strcmp(argv[i], "--force")) force = 1;
	}
	const char *gh = "https://github.com/xxjsynjd/CamStream/releases/latest";
	char url[1024] = "";
	char cmd[1200];
	snprintf(cmd, sizeof cmd,
		 "curl -sIL -m 25 -o /dev/null -w '%%{url_effective}' '%s'", gh);
	if (sh_capture(cmd, url, sizeof url) != 0 || !url[0]) {
		of("%s\n", ERC("拿不到最新版本（curl 失败或断网）"));
		return 1;
	}
	const char *tagp = strstr(url, "/tag/");
	char tag[128] = "";
	if (tagp) {
		snprintf(tag, sizeof tag, "%s", tagp + 5);
		char *q = strpbrk(tag, "/?#");
		if (q) *q = 0;
	}
	if (!tag[0]) {
		of("%s\n", ERC("仓库里还没有发布版本"));
		return 1;
	}
	char cur[64];
	ver_read(cur, sizeof cur);
	of("当前记录版本  %s\n", cur[0] ? BDC(cur) : DMC("(未记录)"));
	of("最新发布      %s\n", BDC(tag));

	if (check) {
		if (cur[0] && ver_cmp(cur, tag) >= 0) of("%s\n", OKC("已是最新。"));
		else of("%s\n", WNC("有新版本，去掉 --check 就能装。"));
		return 0;
	}
	if (cur[0] && ver_cmp(cur, tag) >= 0 && !force) {
		of("%s\n", OKC("已是最新（要强制重装加 --force）"));
		return 0;
	}

	char dir[512];
	snprintf(dir, sizeof dir, "%s/storage/downloads", home_dir());
	struct stat st;
	if (stat(dir, &st) != 0) snprintf(dir, sizeof dir, "/sdcard/Download");
	char dst[700];
	snprintf(dst, sizeof dst, "%s/CameraStreamingService-%s.apk", dir, tag);
	/* 资产名带版本号，写死 /latest/download/CameraStreamingService.apk 只会拿到 404 正文
	   （9 字节 "Not Found"），下下来就是 0 KB。这里按 tag 从 expanded_assets 找出真名。 */
	char esc[1200], page[700], apk[256] = "";
	const char *base = "https://github.com/xxjsynjd/CamStream";
	snprintf(page, sizeof page, "%s/releases/expanded_assets/%s", base, tag);
	of("%s\n", DMC("下载中，可能需要半分钟…"));
	snprintf(esc, sizeof esc,
		 "curl -sL -m 40 '%s' | grep -o '/xxjsynjd/CamStream/releases/download/%s/[^\"]*\\.apk' | head -1",
		 page, tag);
	char found[512];
	if (sh_capture(esc, found, sizeof found) == 0 && found[0]) {
		char *nl = strpbrk(found, " \r\n");
		if (nl) *nl = 0;
		snprintf(apk, sizeof apk, "https://github.com%s", found);
	}
	if (!apk[0]) {
		/* 兜底一：这个 tag 只发了 CLI（比如 1.6.89 只挂 camctl/camctl.py），
		   顺着 /releases 列表找最近一个真带 .apk 的版本 */
		snprintf(esc, sizeof esc,
			 "curl -sL -m 40 'https://api.github.com/repos/xxjsynjd/CamStream/releases?per_page=30'"
			 " | grep -o 'https://github.com/xxjsynjd/CamStream/releases/download/[^\"]*\\.apk' | head -1");
		char any[512] = "";
		if (sh_capture(esc, any, sizeof any) == 0 && any[0]) {
			char *nl = strpbrk(any, " \r\n");
			if (nl) *nl = 0;
			snprintf(apk, sizeof apk, "%s", any);
			of("%s\n", WNC("这个版本没挂 APK，改用更早发布的安装包"));
		}
	}
	if (!apk[0]) {
		/* 退路：按版本号猜一次 */
		snprintf(apk, sizeof apk,
			 "https://github.com/xxjsynjd/CamStream/releases/download/%s/CameraStreamingService-%s.apk",
			 tag, tag);
	}
	if (apk[0]) {
		const char *bn = strrchr(apk, '/');
		snprintf(dst, sizeof dst, "%s/%s", dir,
			 bn && bn[1] ? bn + 1 : "CameraStreamingService.apk");
	}
	snprintf(cmd, sizeof cmd, "curl -L -m 180 -o '%s' '%s' 2>&1", dst, apk);
	char res[1024];
	int rc = sh_capture(cmd, res, sizeof res);
	long sz = file_size(dst);
	int pk = 0;
	if (sz > 0) {
		FILE *f = fopen(dst, "rb");
		if (f) { int c = fgetc(f); pk = (c == 'P'); fclose(f); }
	}
	if (rc != 0 || sz < 50 * 1024L || !pk) {
		of("%s\n", ERC("下载失败（不是有效的 APK）"));
		if (sz > 0) of("%s\n", DMC(res));
		unlink(dst);
		return 1;
	}
	of("%s %s（%.0f KB）\n", OKC("已下载"), dst, sz / 1024.0);

	/* 装了 Shizuku 并配了 rish 的话，这里也能静默装，和 APP 里点「检查更新」是同一条通道，
	   不会再多弹一次系统安装器。没 rish 就只能走系统安装器。 */
	if (shz_available() && shz_install(dst)) {
		ver_write(tag);
		of("%s\n", OKC("已通过 Shizuku 静默安装完成，不用在弹窗里点。"));
		return 0;
	}
	if (shz_available())
		of("%s\n", WNC("Shizuku 在，但 pm install 没通过（没授权或降级安装被拒），改用系统安装器"));
	else
		of("%s\n", DMC("没找到 rish（Shizuku 的 shell），这条通道只能用系统安装器；要静默装请回 APP 点「检查更新」"));

	/* 走系统安装器时不写「已装好」：用户可能在弹窗里点取消。
	   以前这里先写版本，下次 --check 就会谎报「已是最新」。 */
	snprintf(cmd, sizeof cmd, "termux-open '%s' >/dev/null 2>&1", dst);
	if (sh_system(cmd) == 0)
		of("%s\n", DMC("已拉起安装器，请在弹窗里点安装；装没装上以 APP 里显示的版本为准。"));
	else
		of("%s\n", WNC("termux-open 不可用，手动安装上面的路径"));
	return 0;
}

/* ------------------------------------------------------------------ plugin */
static void plugin_paths(char *src, size_t sn, char *so, size_t on,
			 char *d1, size_t n1, char *d2, size_t n2)
{
	const char *p = env_prefix();
	snprintf(src, sn, "%s/src-rc/remote-camera.c", home_dir());
	snprintf(so, on, "%s/src-rc/remote-camera.so", home_dir());
	snprintf(d1, n1, "%s/lib/obs-plugins", p);
	snprintf(d2, n2, "%s/lib/obs-modules/core", p);
}

static int plugin_build(char *err, size_t en)
{
	char src[512], so[512], d1[512], d2[512];
	plugin_paths(src, sizeof src, so, sizeof so, d1, sizeof d1, d2, sizeof d2);
	if (!file_exists(src)) {
		snprintf(err, en, "源码不在：%s（先 camctl plugin fetch）", src);
		return 1;
	}
	const char *p = env_prefix();
	char gcc[512], inc1[512], inc2[512], lib[512];
	snprintf(gcc, sizeof gcc, "%s/bin/gcc", p);
	snprintf(inc1, sizeof inc1, "-I%s/include", p);
	snprintf(inc2, sizeof inc2, "-I%s/include/obs", p);
	snprintf(lib, sizeof lib, "-L%s/lib", p);
	if (!file_exists(gcc)) {
		snprintf(err, en, "找不到编译器：%s（pkg install clang 或 gcc）", gcc);
		return 1;
	}
	char *argv[] = {(char *)gcc, "-std=c11", "-shared", "-fPIC", "-O2", "-o", so, src,
			inc1, inc2, lib, "-lobs", "-ljpeg", "-lm", NULL};
	char obuf[4096];
	int rc = exec_capture(argv, obuf, sizeof obuf);
	if (rc != 0 || !file_exists(so)) {
		snprintf(err, en, "编译失败：\n%s", obuf);
		return 1;
	}
	return 0;
}

static int plugin_install(void)
{
	char src[512], so[512], d1[512], d2[512];
	plugin_paths(src, sizeof src, so, sizeof so, d1, sizeof d1, d2, sizeof d2);
	if (!file_exists(so)) {
		of("%s\n", ERC("还没编译："));
		of("%s\n", so);
		return 1;
	}
	long sz = file_size(so);
	const char *dirs[2] = {d1, d2};
	for (int i = 0; i < 2; i++) {
		if (!file_exists(dirs[i])) {
			of("%s %s\n", WNC("目录不存在，跳过："), dirs[i]);
			continue;
		}
		char dst[700];
		snprintf(dst, sizeof dst, "%s/remote-camera.so", dirs[i]);
		char rso[800], rdst[800];
		int is_link_same = 0;
		if (realpath(so, rso) && realpath(dst, rdst) && !strcmp(rso, rdst))
			is_link_same = 1;
		if (is_link_same) {
			of("%s %s\n", DMC("  软链已指向："), dst);
			continue;
		}
		if (copy_file(so, dst) != 0) {
			of("%s %s\n", ERC("  拷贝失败："), dst);
		} else {
			of("  %s %s %s\n", OKC("✔"), dst, DMC(""));
			of("%s%ld B\n", DMC("        "), sz);
		}
	}
	return 0;
}

static int cmd_plugin(int argc, char **argv)
{
	if (argc < 2) {
		of("%s\n", ERC("用法：camctl plugin check|fetch|build|install|update [--fetch]"));
		return 2;
	}
	const char *act = argv[1];
	char src[512], so[512], d1[512], d2[512];
	plugin_paths(src, sizeof src, so, sizeof so, d1, sizeof d1, d2, sizeof d2);

	if (!strcmp(act, "check")) {
		const char *dirs[2] = {d1, d2};
		for (int i = 0; i < 2; i++) {
			char dst[700];
			snprintf(dst, sizeof dst, "%s/remote-camera.so", dirs[i]);
			struct stat st;
			if (lstat(dst, &st) == 0) {
				if (S_ISLNK(st.st_mode)) {
					char tgt[800] = "";
					ssize_t l = readlink(dst, tgt, sizeof tgt - 1);
					if (l > 0) tgt[l] = 0;
					of("  %s  %s\n", DMC("link"), dst);
					of("        → %s\n", tgt);
				} else {
					char ts[32];
					struct tm tmv;
					localtime_r(&st.st_mtime, &tmv);
					strftime(ts, sizeof ts, "%m-%d %H:%M", &tmv);
					of("  %s  %s  %s\n", OKC("file"), dst, DMC(ts));
					of("%s%ld B\n", DMC("        "), (long)st.st_size);
				}
			} else {
				of("  %s  %s\n", ERC("missing"), dst);
			}
		}
		if (file_exists(src)) {
			long s = file_size(src);
			of("  源码  %s  %s\n", src, DMC(""));
			of("%s%ld B\n", DMC("      "), s);
		} else {
			of("  源码  %s\n", ERC("缺失"));
		}
		return 0;
	}

	if (!strcmp(act, "fetch")) {
		const char *raw = "https://raw.githubusercontent.com/xxjsynjd/CamStream/main/"
				  "obs-plugin/remote-camera.c";
		mkdir_p(home_dir());
		char cmd[1024];
		snprintf(cmd, sizeof cmd, "curl -sSL -m 40 -o '%s' '%s' 2>&1", src, raw);
		char res[1024];
		int rc = sh_capture(cmd, res, sizeof res);
		long s = file_size(src);
		if (rc != 0 || s < 1000) {
			of("%s\n", ERC("拉取失败"));
			of("%s\n", DMC(res));
			return 1;
		}
		of("%s%ld B\n", OKC("已更新源码 "), s);
		return 0;
	}

	if (!strcmp(act, "build") || !strcmp(act, "update")) {
		int do_fetch = 0;
		for (int i = 2; i < argc; i++)
			if (!strcmp(argv[i], "--fetch")) do_fetch = 1;
		if (do_fetch && !strcmp(act, "update")) {
			char *fake[] = {"plugin", "fetch", NULL};
			cmd_plugin(2, fake);
		}
		of("%s\n", DMC("编译 remote-camera.c"));
		char err[4096];
		if (plugin_build(err, sizeof err) != 0) {
			of("%s\n", ERC(err));
			return 1;
		}
		long s = file_size(so);
		of("%s%s %s\n", OKC("✔ 已生成 "), so, DMC(""));
		of("%s%ld B\n", DMC("          "), s);
		if (!strcmp(act, "update")) return plugin_install();
		return 0;
	}

	if (!strcmp(act, "install")) {
		int rc = plugin_install();
		if (rc == 0)
			of("%s%s\n", OKC("插件已就位。"), DMC(" 重启 OBS 生效：camctl obs restart"));
		return rc;
	}

	of("%s\n", ERC("用法：camctl plugin check|fetch|build|install|update [--fetch]"));
	return 2;
}

/* ------------------------------------------------------------------ obs */
static int obs_pids(char *out, size_t n)
{
	int rc = sh_capture("pgrep -x obs 2>/dev/null", out, n);
	/* 有空行就去掉 */
	char *p = strchr(out, '\n');
	if (p) *p = ' ';
	return (rc == 0 && out[0]) ? 1 : 0;
}

static int cmd_obs(int argc, char **argv)
{
	if (argc < 2) {
		of("%s\n", ERC("用法：camctl obs status|start|stop|restart"));
		return 2;
	}
	const char *act = argv[1];
	char pids[256] = "";
	int running = obs_pids(pids, sizeof pids);

	if (!strcmp(act, "status")) {
		if (running) of("%s %s\n", OKC("● OBS 在跑"), DMC(pids));
		else of("%s\n", WNC("○ OBS 没运行"));
		return 0;
	}
	if (!strcmp(act, "stop") || !strcmp(act, "restart")) {
		if (running) {
			sh_system("pkill -TERM -x obs 2>/dev/null");
			for (int i = 0; i < 20; i++) {
				struct timespec ts = {0, 400000000L};
				nanosleep(&ts, NULL);
				if (!obs_pids(pids, sizeof pids)) break;
			}
			of("%s\n", OKC("已停止 OBS"));
		} else {
			of("%s\n", DMC("本来就没跑"));
		}
	}
	if (!strcmp(act, "start") || !strcmp(act, "restart")) {
		const char *disp = getenv("DISPLAY");
		if (!disp) disp = ":0";
		char xsock[128];
		snprintf(xsock, sizeof xsock, "/tmp/.X11-unix/X%s", disp + 1);
		if (!file_exists(xsock)) {
			of("%s%s%s\n", ERC("X11 没起来（"), disp, ERC("），OBS 会直接 abort。"));
			of("%s\n", DMC("  先在 Termux:X11 启动桌面，或 export DISPLAY 指向已有显示"));
			return 1;
		}
		char sent[512];
		snprintf(sent, sizeof sent, "%s/.config/obs-studio/.sentinel", home_dir());
		struct stat st;
		if (lstat(sent, &st) == 0) {
			char cmd[600];
			snprintf(cmd, sizeof cmd, "rm -rf '%s' 2>/dev/null", sent);
			sh_system(cmd);
			of("%s\n", DMC("已清理 .sentinel"));
		}
		char log[512], boots[512];
		snprintf(boots, sizeof boots, "%s/boot", home_dir());
		mkdir_p(boots);
		snprintf(log, sizeof log, "%s/boot/wlX.log", home_dir());

		pid_t pid = fork();
		if (pid == 0) {
			int fd = open(log, O_WRONLY | O_CREAT | O_APPEND, 0644);
			if (fd >= 0) { dup2(fd, 1); dup2(fd, 2); close(fd); }
			setenv("DISPLAY", disp, 1);
			setsid();
			char exe[512];
			snprintf(exe, sizeof exe, "%s/bin/obs", env_prefix());
			execl(exe, "obs", (char *)NULL);
			_exit(127);
		}
		for (int i = 0; i < 25; i++) {
			struct timespec ts = {0, 600000000L};
			nanosleep(&ts, NULL);
			if (obs_pids(pids, sizeof pids)) break;
		}
		if (obs_pids(pids, sizeof pids)) {
			of("%s %s %s\n", OKC("● OBS 已启动"), DMC(pids), DMC(log));
			return 0;
		}
		of("%s%s\n", ERC("OBS 没起来，看日志："), log);
		return 1;
	}
	of("%s\n", ERC("用法：camctl obs status|start|stop|restart"));
	return 2;
}

/* ------------------------------------------------------------------ service */
/* 无头拉起 APP 的摄像头服务：am start-foreground-service，不需要点界面 */
static const char *CAM_SVC = "com.xxjsynjd.remotecam/.CameraServerService";

static int cam_running(void)
{
	char *b; size_t n;
	int rc = http_req("GET", "/api/status", NULL, &b, &n, 3000);
	if (rc != 200) { free(b); return -1; }
	int r = json_bool(b, "running", 0);
	free(b);
	return r;
}

#define CAM_HEADLESS "com.xxjsynjd.remotecam/.HeadlessActivity"

static int am_ctl(const char *cmd, char *out, size_t on)
{
	char *argv[12];
	int i = 0;
	argv[i++] = (char *)"am";
	argv[i++] = (char *)"broadcast";
	argv[i++] = (char *)"-a";
	argv[i++] = (char *)"com.xxjsynjd.remotecam.CTL";
	argv[i++] = (char *)"-n";
	argv[i++] = (char *)"com.xxjsynjd.remotecam/.CtlReceiver";
	argv[i++] = (char *)"--es";
	argv[i++] = (char *)"cmd";
	argv[i++] = (char *)cmd;
	argv[i] = NULL;
	return exec_capture_t(argv, out, on, 8000);
}

static int am_headless(const char *cmd, char *out, size_t on)
{
	char *argv[12];
	int i = 0;
	argv[i++] = (char *)"am";
	argv[i++] = (char *)"start";
	argv[i++] = (char *)"-n";
	argv[i++] = (char *)CAM_HEADLESS;
	argv[i++] = (char *)"--es";
	argv[i++] = (char *)"cmd";
	argv[i++] = (char *)cmd;
	argv[i] = NULL;
	return exec_capture(argv, out, on);
}

static int am_exec(const char *sub, const char *act, char *out, size_t on)
{
	char *argv[10];
	int i = 0;
	argv[i++] = (char *)"am";
	argv[i++] = (char *)sub;
	argv[i++] = (char *)"-n";
	argv[i++] = (char *)CAM_SVC;
	if (act) {
		argv[i++] = (char *)"-a";
		argv[i++] = (char *)act;
	}
	argv[i] = NULL;
	return exec_capture(argv, out, on);
}

static int cmd_service_start(void)
{
	int st = cam_running();
	if (st == 1) {
		of("%s\n", OKC("摄像头服务已在运行，不用重复拉。"));
		return 0;
	}
	char out[2048];
	int rc = am_ctl("start", out, sizeof out);
	if (rc == 124) {
		of("%s\n", WNC("广播已发出，但 am 8 秒没返回（这台 ROM 把广播挂住了），不算失败，继续等采集。"));
	} else if (rc != 0 || strstr(out, "Error") || strstr(out, "Exception")) {
		/* 广播这条路被 ROM 挡了就走无头入口：Termux 跨 UID 起不了别人的
		   Service，但 am start 一个 Activity 可以，Activity 在自己进程里再起服务。
		   APP 完全没启动过（冷启动）时这两条路是仅有的唤醒来路。 */
		of("%s\n", WNC("广播拉起没成，改用无头入口再试："));
		of("%s\n", DMC(out));
		int rc2 = am_headless("start", out, sizeof out);
		if (rc2 == 124) {
			of("%s\n", DMC("无头入口已发出，am 同样没返回，继续等采集。"));
		} else if (rc2 != 0 || strstr(out, "Error") || strstr(out, "Exception")) {
			of("%s\n", ERC("无头入口也失败，am 输出："));
			of("%s\n", DMC(out));
			return 1;
		}
	}
	of("%s\n", DMC("已下发启动指令，等采集就绪…"));
	for (int i = 0; i < 20; i++) {
		struct timespec ts = {0, 500000000L};
		nanosleep(&ts, NULL);
		if (cam_running() == 1) {
			char *b; size_t n;
			char ip[64] = "";
			if (http_req("GET", "/api/status", NULL, &b, &n, 3000) == 200) {
				json_str(b, "ip", ip, sizeof ip);
				of("%s %s\n", OKC("● 已启动"), BDC(ip));
				of("  %dx%d  %.0f fps  端口 %.0f  客户端 %.0f\n",
				   (int)json_num(b, "width", 0), (int)json_num(b, "height", 0),
				   json_num(b, "fps", 0), json_num(b, "port", 0),
				   json_num(b, "clients", 0));
				free(b);
			}
			return 0;
		}
	}
	of("%s\n", WNC("指令已下发，但采集没起来。"));
	of("%s\n", DMC("  常见原因：还没配口令（服务会自退保护）、没相机权限、相机被别的程序占着"));
	of("%s\n", DMC("  想知道卡在哪一步：camctl log"));
	return 1;
}

static int cmd_service_stop(void)
{
	if (cam_running() != 1) {
		of("%s\n", DMC("服务本来就没在运行。"));
		return 0;
	}
	/* 优先让服务自己收摊（/api/stop），旧版本没有这个端点再退回 intent */
	char *b; size_t n;
	int rc = http_req("GET", "/api/stop", NULL, &b, &n, 5000);
	int api_ok = (rc == 200);
	free(b);
	if (api_ok) {
		of("%s\n", OKC("已请求服务自行停止。"));
	} else {
		of("%s\n", WNC("这个 APP 版本还没有 /api/stop，回退到 intent 停止。"));
		char out[2048];
		am_ctl("stop", out, sizeof out);
	}
	for (int i = 0; i < 25; i++) {
		struct timespec ts = {0, 300000000L};
		nanosleep(&ts, NULL);
		if (cam_running() != 1) {
				of("%s\n", DMC("  服务已停，端口已释放。"));
			return 0;
		}
	}
	of("%s\n", ERC("没停下来：请把 APP 升到 1.6.9（带 /api/stop），或手动关掉 APP。"));
	return 1;
}

/* ------------------------------------------------------------------ doctor */

/* 把 Termux 的 $PREFIX/bin 清单写到公共目录，供 APP 的「程序」规则浏览用 */
static int cmd_binlist(int argc, char **argv)
{
	(void)argc; (void)argv;
	const char *prefix = getenv("PREFIX");
	if (!prefix || !*prefix) prefix = "/data/data/com.termux/files/usr";
	char dir[512];
	snprintf(dir, sizeof dir, "%s/bin", prefix);
	DIR *d = opendir(dir);
	if (!d) {
		of("%s\n", ERC("打不开 $PREFIX/bin"));
		return 1;
	}
	char out[512];
	snprintf(out, sizeof out, "/sdcard/CamStream/bin-list.txt");
	mkdir("/sdcard/CamStream", 0777);
	FILE *f = fopen(out, "w");
	if (!f) {
		closedir(d);
		of("%s\n", ERC("写不进 /sdcard/CamStream/bin-list.txt"));
		return 1;
	}
	int n = 0;
	struct dirent *e;
	while ((e = readdir(d)) != NULL) {
		if (e->d_name[0] == '.') continue;
		fprintf(f, "%s\n", e->d_name);
		n++;
	}
	fclose(f);
	closedir(d);
	of("%s %d\n", OKC("已写出"), n);
	of("%s\n", DMC(out));
	return 0;
}

static int cmd_doctor(int argc, char **argv)
{
	(void)argc; (void)argv;
	of("%s\n", BDC("环境体检"));
	char det[512];
	int bad = 0;
#define ROW(good, name, detail) do { \
	of("  %s %s  %s\n", (good) ? OKC("✔") : WNC("✘"), name, DMC(detail)); \
	if (!(good)) bad++; \
} while (0)

	ROW(1, "camctl", VERSION " (C)");
	int alive = http_alive();
	ROW(alive, "服务端端口", "");
	if (alive) {
		char *b; size_t n;
		if (http_req("GET", "/api/status", NULL, &b, &n, 4000) == 200) {
			char ip[64] = "";
			json_str(b, "ip", ip, sizeof ip);
			snprintf(det, sizeof det, "%s fps=%.0f %.0fx%.0f", ip,
				 json_num(b, "fps", 0), json_num(b, "width", 0),
				 json_num(b, "height", 0));
			ROW(1, "服务端", det);
			free(b);
		}
	}
	char gcc[512];
	snprintf(gcc, sizeof gcc, "%s/bin/gcc", env_prefix());
	ROW(file_exists(gcc), "gcc", gcc);
	char src[512], so[512], d1[512], d2[512];
	plugin_paths(src, sizeof src, so, sizeof so, d1, sizeof d1, d2, sizeof d2);
	ROW(file_exists(src), "插件源码", src);
	ROW(file_exists(d1) && file_exists(so), "插件已装", "");
	char pids[256] = "";
	ROW(obs_pids(pids, sizeof pids), "OBS 运行", pids);
	ROW(file_exists("/tmp/.X11-unix"), "X11", getenv("DISPLAY") ? getenv("DISPLAY") : ":0");
	char lg[128] = "/sdcard/CamStream/camstream.log";
	ROW(file_exists(lg), "存储权限", "/sdcard/CamStream/");
	of("\n");
	if (bad) of("%s%d%s\n", WNC("有 "), bad, WNC(" 项待处理"));
	else of("%s\n", OKC("全部正常。"));
#undef ROW
	return 0;
}

/* ------------------------------------------------------------------ 帮助 */
static const char *CMD_HELP =
"camctl " VERSION " — Camera Streaming Service 控制台（C 二进制）\n"
"\n"
"  status                      看运行状态\n"
"  media                       看手机曲库（当前曲目标 *）；media play <序号> 选曲\n"
"  player                      播放控制台：←→ 进度 ±10s  ↑↓ 音量 ±5  回车 下一曲  空格 播放/暂停\n"
"  scene                       看集合 / 场景 / 挂着的媒体源；scene set <名> 切场景；scene inst <player#2> 选源\n"
"  create track player 01      建一路源并绑到场景/集合（--bind-scene <场景> --bind-scenes-collection <集合>）\n"
"  create scene <名> | collection <名>   建场景 / 建集合（不给集合就进当前这一套）\n"
"  delete track|scene|collection ...     删源 / 删场景 / 删集合，参数同 create\n"
"  add mp3 /sdcard/Music       按后缀递归加进当前场景（-d N 限层数；不给目录用当前目录）\n"
"  cd <目录> / cwd / ls [目录]  看和换「当前目录」——跟 APP 命令弹窗、追加本地音频页是同一个\n"
"  gnu find . -name \"*.mp3\"    跑随包编进来的 GNU find（真 find，不是 APP 里那套简化语法）\n"
"  url                         打印 OBS / 快照 / 网页地址\n"
"  startservice                无头拉起 APP 摄像头服务（不用点界面）\n"
"  stopservice                 停止该服务\n"
"  restartservice              先停再起\n"
"  config -q 85 -f 20          改参数（-c 摄像头 -p 档位 -q 质量 -m 模式 -f 帧率 -r 方向 -P 端口）\n"
"  config network              看监听地址与 HTTPS / 明文两个端口\n"
"  webpass [新密码|clear]     设/清控制台登录密码（网页与命令行共用）\n"
"  ident name <新名称>         改设备名称（网页抬头/APP 标题/OBS 源名跟着变）\n"
"  config --local address <IP> port <端口>   指定连哪台设备的哪个端口（另一台手机部署时用）\n"
"  config --local show         看当前远端目标\n"
"  config --local clear        改回连本机 127.0.0.1:12569\n"
"  config network -P 12569     单独改端口（明文兼容口自动为 主口-1）\n"
"  config                      进配置控制台（提示符仿华为 <camstream> / [camstream]）\n"
"  config export <文件>         导出当前配置\n"
"  config import <文件>         从文件导入并下发\n"
"  pair <配对码>               与 APP 配对，之后读状态 / 改配置都带签名\n"
"  trust [--yes] [<公钥指纹>]   信任服务端证书（证书每台设备唯一；换机、重签后要重跑）\n"
"  passwd                      设配置口令（改设置前要输它；--clear 清除）\n"
"  reset password              重置配置口令（先过系统原生锁屏验证）\n"
"  network [子命令]              网络设置（入站/出站规则）：不带参进子菜单，带参直接设\n"
"  remote [https|ssh|off]       远程配置模式：https 给浏览器，ssh 给专用客户端，off 只回环\n"
"  save config                  保存当前配置到私有快照\n"
"  reload                       重启服务（先按快照恢复，再重建采集）\n"
"  log                         最近 200 行日志\n"
"  log -f                      持续跟踪（Ctrl+C 退出）\n"
"  snap -n 3                   抓 3 张 jpg 到 ~/snaps\n"
"  freeze                      冻结画面（保持当前帧）\n"
"  unfreeze                    解冻恢复实时画面\n"
"  zoom 2.5                    直接设定变焦倍数（1.0 为原图）\n"
"  zoomin [步长] | zoomout [步长]  按步长加减，默认 0.5\n"
"  shot                        在设备上拍一张，存 /sdcard/CamStream/shot\n"
"  record start | record stop  开始 / 停止录像（mp4 存 /sdcard/CamStream/rec）\n"
"  update-app --check          检查新版 APP\n"
"  update-app                  下载并拉起安装器\n"
"  plugin check                看插件 .so 状态\n"
"  plugin fetch                拉最新 C 源码\n"
"  plugin build                只编译\n"
"  plugin install              装到两个插件目录\n"
"  plugin update --fetch       拉源码 → 编译 → 安装\n"
"  obs status|start|stop|restart  OBS 进程控制\n"
"  doctor                      环境体检\n"
"  clean-package [-n] [-a -y]  清理装过留下的安装包（只认自己下的；-n 只看不删）\n"
"  web [-p 12570]              起网页控制端（只监听 127.0.0.1）\n"
"  completion bash|zsh|fish    输出 Tab 补全脚本（命令、子命令、选项都能补）\n"
"  completion install [sh]     装进 shell 自己读的补全目录（bash-completion / zsh site-functions / fish vendor），不动 rc\n"
"\n"
"  全局：camctl -P 12569 status   指定服务端端口\n";

/* ------------------------------------------------------------------ web */
static void send_all(int fd, const char *buf, size_t n)
{
	size_t off = 0;
	while (off < n) {
		ssize_t w = write(fd, buf + off, n - off);
		if (w <= 0) return;
		off += (size_t)w;
	}
}

/* HTML 实体转义：任何来自请求的字符串要进响应正文之前先过这一层。
 * /exec 的「不支持的命令：%s」回显的就是请求体第一个词，属于外部可控。 */
static void html_esc(const char *in, char *out, size_t cap)
{
	size_t o = 0;
	for (const char *p = in; p && *p && o + 6 < cap; p++) {
		switch (*p) {
		case '&': memcpy(out + o, "&amp;", 5); o += 5; break;
		case '<': memcpy(out + o, "&lt;", 4); o += 4; break;
		case '>': memcpy(out + o, "&gt;", 4); o += 4; break;
		case '"': memcpy(out + o, "&quot;", 6); o += 6; break;
		case '\'': memcpy(out + o, "&#39;", 5); o += 5; break;
		default: out[o++] = *p;
		}
	}
	out[o] = 0;
}

static void resp(int fd, int code, const char *ctype, const char *body, size_t len)
{
	char h[512];
	const char *csp = (ctype && strstr(ctype, "text/html"))
		? "Content-Security-Policy: default-src 'self'; img-src 'self' data: blob:; "
		  "style-src 'self' 'unsafe-inline'; "
		  "script-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'\r\n"
		: "";
	int n = snprintf(h, sizeof h,
			 "HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %zu\r\n"
			 "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
			 "X-Frame-Options: SAMEORIGIN\r\n%sConnection: close\r\n\r\n",
			 code, code == 200 ? "OK" : "Error", ctype, len, csp);
	send_all(fd, h, (size_t)n);
	if (len) send_all(fd, body, len);
}

static void resp_str(int fd, int code, const char *ctype, const char *s)
{
	resp(fd, code, ctype, s, strlen(s));
}

/* ---------------- shell 补全：bash / zsh / fish 按 Tab 出命令与参数 ----------------
   脚本很薄，候选统一由 `camctl __comp <已输入的词...>` 吐出来，
   补全表只有一份、放在 C 里，以后加命令不用同步改几份脚本。 */

typedef struct {
	const char *name;      /* 命令 */
	const char *desc;      /* 一句话说明，Tab 列表里跟在名字后面的那个 */
	const char *sub;       /* 子命令，空格分隔 */
	const char *subdesc;   /* 子命令说明，跟 sub 一一对应，同样空格分隔（不许带空格） */
	const char *opt;       /* 选项 */
} comp_spec;

#define OPT_ORG "--bind-scene --scene -s --bind-scenes-collection --bind-scene-collection --collection --col -c --type -t --slot -n -h --help"

static const comp_spec COMP_SPEC[] = {
	{"status", "看运行状态", "", "", ""},
	{"media", "曲库：列曲目/选曲", "play dir next prev pause resume stop scan status", "播放第几首 换曲库目录 下一首 上一首 暂停 继续 停 重扫 状态", ""},
	{"player", "播放控制台", "", "", ""},
	{"scene", "集合/场景/源：看与切换", "set inst", "切场景 选源", "--collection --col -c -h --help"},
	{"create", "建集合/场景/源", "track scene collection source", "源 场景 集合 源的别名", OPT_ORG},
	{"delete", "删集合/场景/源", "track scene collection source", "源 场景 集合 源的别名", OPT_ORG},
	{"add", "按后缀批量加曲", "", "", "-d -h --help"},
	{"cd", "换当前目录", "", "", ""},
	{"cwd", "看当前目录", "", "", ""},
	{"ls", "列目录", "", "", ""},
	{"gnu", "随包 GNU find", "", "", ""},
	{"url", "打印 OBS/网页地址", "", "", ""},
	{"startservice", "无头拉起服务", "", "", ""},
	{"stopservice", "停止服务", "", "", ""},
	{"restartservice", "先停再起", "", "", ""},
	{"config", "改参数/进配置台", "network export import", "看网络 导出 导入", "-c -p -q -m -f -r -P --local -h --help"},
	{"webpass", "设/清控制台密码", "clear", "清掉密码", "-h --help"},
	{"ident", "改设备名称", "name show reset", "改名 看 复原", ""},
	{"pair", "与 APP 配对", "", "", ""},
	{"trust", "信任服务端证书", "", "", "--yes -h --help"},
	{"passwd", "设配置口令", "clear", "清掉口令", "--clear -h --help"},
	{"reset", "重置配置口令", "password", "走系统锁屏", ""},
	{"network", "网络入站/出站规则", "list add del enable disable clear history", "列出 加 删 开 关 清空 历史", ""},
	{"remote", "远程配置模式", "https ssh off", "浏览器 专用客户端 关", ""},
	{"save", "保存配置快照", "config", "存一份", ""},
	{"reload", "重启服务", "", "", ""},
	{"log", "看日志", "", "", "-f -h --help"},
	{"snap", "抓图到 ~/snaps", "", "", "-n -h --help"},
	{"freeze", "冻结画面", "", "", ""},
	{"unfreeze", "解冻画面", "", "", ""},
	{"zoom", "设变焦倍数", "", "", ""},
	{"zoomin", "加变焦", "", "", ""},
	{"zoomout", "减变焦", "", "", ""},
	{"shot", "拍一张到相册", "", "", ""},
	{"record", "开始/停止录像", "start stop", "开始 停止", ""},
	{"update-app", "检查/更新 APP", "", "", "--check -h --help"},
	{"plugin", "OBS 插件", "check fetch build install update", "看状态 拉源码 只编译 安装 一条龙", "--fetch -h --help"},
	{"obs", "OBS 进程控制", "status start stop restart", "看 起 停 重启", ""},
	{"doctor", "环境体检", "", "", ""},
	{"clean-package", "清理装过留下的安装包", "", "", "-n -a -y -h --help"},
	{"web", "起网页控制端", "", "", "-p -h --help"},
	{"binlist", "内置二进制清单", "", "", ""},
	{"help", "看这份说明", "", "", ""},
	{"completion", "Tab 补全脚本", "bash zsh fish sh dash install", "bash zsh fish 说明 说明 装到自动目录", ""},
	{NULL, NULL, NULL, NULL, NULL}
};

/* 别名归一到表里的主名：补全跟执行走同一套叫法 */
static const char *norm_cmd(const char *c)
{
	if (!c) return "";
	if (!strcmp(c, "new")) return "create";
	if (!strcmp(c, "del") || !strcmp(c, "rm")) return "delete";
	if (!strcmp(c, "net")) return "network";
	if (!strcmp(c, "pwd")) return "cwd";
	if (!strcmp(c, "ll")) return "ls";
	if (!strcmp(c, "password")) return "passwd";
	if (!strcmp(c, "cleanpkg") || !strcmp(c, "clean")) return "clean-package";
	if (!strcmp(c, "devname") || !strcmp(c, "device")) return "ident";
	if (!strcmp(c, "loginpass") || !strcmp(c, "wpass")) return "webpass";
	if (!strcmp(c, "restart")) return "reload";
	if (!strcmp(c, "play")) return "player";
	if (!strcmp(c, "songs") || !strcmp(c, "tracks")) return "media";
	if (!strcmp(c, "complete") || !strcmp(c, "comp")) return "completion";
	return c;
}

static const comp_spec *comp_find(const char *c)
{
	const char *n = norm_cmd(c);
	for (int i = 0; COMP_SPEC[i].name; i++)
		if (!strcmp(COMP_SPEC[i].name, n)) return &COMP_SPEC[i];
	return NULL;
}

/* 去重：同一个候选（-h / --help 这种几个命令都有的）只吐一次 */
static char g_comp_seen[8192] = "\n";
static int g_desc;                        /* --desc：输出「候选<TAB>说明」给 zsh/fish */

static int comp_seen(const char *tok, size_t n)
{
	char pat[256];
	if (n + 3 >= sizeof pat) return 0;
	snprintf(pat, sizeof pat, "\n%.*s\n", (int)n, tok);
	if (strstr(g_comp_seen, pat)) return 1;
	if (strlen(g_comp_seen) + n + 1 < sizeof g_comp_seen) {
		strncat(g_comp_seen, tok, n);
		strcat(g_comp_seen, "\n");
	}
	return 0;
}

static void comp_emit(const char *tok, size_t n, const char *desc, size_t dn)
{
	if (comp_seen(tok, n)) return;
	if (g_desc && dn) of("%.*s\t%.*s\n", (int)n, tok, (int)dn, desc);
	else if (g_desc) of("%.*s\t\n", (int)n, tok);
	else of("%.*s\n", (int)n, tok);
}

/* 空格切一份词表，只吐以 pfx 开头的 */
static void comp_words(const char *list, const char *pfx)
{
	if (!list || !*list) return;
	size_t k = strlen(pfx);
	const char *p = list;
	while (*p) {
		while (*p == ' ') p++;
		if (!*p) break;
		const char *s = p;
		while (*p && *p != ' ') p++;
		size_t n = (size_t)(p - s);
		if (k && (n < k || strncmp(s, pfx, k))) continue;
		comp_emit(s, n, "", 0);
	}
}

/* 词表 + 说明表，空格分隔且一一对应；说明里不许有空格 */
static void comp_pairs(const char *list, const char *descs, const char *pfx)
{
	if (!list || !*list) return;
	size_t k = strlen(pfx);
	const char *p = list, *d = descs ? descs : "";
	while (*p) {
		while (*p == ' ') p++;
		if (!*p) break;
		const char *s = p;
		while (*p && *p != ' ') p++;
		size_t n = (size_t)(p - s);

		while (*d == ' ') d++;
		const char *ds = d;
		while (*d && *d != ' ') d++;
		size_t dn = (size_t)(d - ds);

		if (k && (n < k || strncmp(s, pfx, k))) continue;
		comp_emit(s, n, ds, dn);
	}
}

static int is_org(const char *c);   /* 下面 opt_val_type 要用 */

/* labels 这种 {"player#2":"05"} 的对象：键值都取出来 */
static int json_obj_strings(const char *j, const char *key,
                            char kk[][64], char vv[][64], int max)
{
	const char *p = json_find(j, key);
	if (!p || *p != '{') return 0;
	p++;
	int n = 0;
	while (*p && n < max) {
		while (*p && *p != '"' && *p != '}') p++;
		if (*p != '"') break;
		p++;
		int i = 0;
		while (*p && *p != '"' && i < 63) { if (*p == '\\' && p[1]) p++; kk[n][i++] = *p++; }
		kk[n][i] = 0;
		if (*p == '"') p++;
		while (*p && *p != '"' && *p != '}') p++;
		if (*p != '"') break;
		p++;
		i = 0;
		while (*p && *p != '"' && i < 63) { if (*p == '\\' && p[1]) p++; vv[n][i++] = *p++; }
		vv[n][i] = 0;
		if (*p == '"') p++;
		n++;
	}
	return n;
}

/* 动态参数：集合名 / 场景名 / 源名，从 APP 现取。
   400ms 超时，连不上就什么也不给（补全不该为了一行提示卡住）。 */
static void comp_dyn(int which, const char *pfx)
{
	char *b = NULL;
	size_t n = 0;
	if (http_req("GET", "/api/scene", NULL, &b, &n, 400) != 200) { free(b); return; }
	char arr[40][64];
	if (which == 0 || which == 1) {
		const char *key = which == 0 ? "cols" : "scenes";
		const char *lab = which == 0 ? "集合" : "场景";
		int k = json_arr_strings(b, key, arr, 40);
		for (int i = 0; i < k; i++)
			comp_emit(arr[i], strlen(arr[i]), lab, strlen(lab));
	} else if (which == 3) {
		int k = json_arr_strings(b, "insts", arr, 40);
		for (int i = 0; i < k; i++)
			comp_emit(arr[i], strlen(arr[i]), "源", strlen("源"));
	} else {
		/* 源名：有自定义名的给名字（说明里带实例 id），没名字的直接给实例 id */
		static char kk[40][64], vv[40][64];
		int kn = json_obj_strings(b, "labels", kk, vv, 40);
		int k = json_arr_strings(b, "insts", arr, 40);
		for (int i = 0; i < k; i++) {
			const char *nm = NULL;
			for (int j = 0; j < kn; j++)
				if (!strcmp(kk[j], arr[i]) && vv[j][0]) { nm = vv[j]; break; }
			if (nm) comp_emit(nm, strlen(nm), arr[i], strlen(arr[i]));
			else comp_emit(arr[i], strlen(arr[i]), "源", strlen("源"));
		}
	}
	free(b);
}

/* 选项后面该跟什么：按命令区分（-c 在 config 里是摄像头，在 create 里是集合） */
static const char *opt_val_type(const char *c, const char *opt)
{
	if (is_org(c)) {
		if (!strcmp(opt, "--bind-scene") || !strcmp(opt, "--scene") || !strcmp(opt, "-s")) return "scene";
		if (!strcmp(opt, "--bind-scenes-collection") || !strcmp(opt, "--bind-scene-collection") ||
		    !strcmp(opt, "--collection") || !strcmp(opt, "--col") || !strcmp(opt, "-c")) return "collection";
		if (!strcmp(opt, "--type") || !strcmp(opt, "-t")) return "srctype";
		if (!strcmp(opt, "--slot") || !strcmp(opt, "-n")) return "slot";
		return NULL;
	}
	if (!strcmp(c, "scene"))
		return (!strcmp(opt, "--collection") || !strcmp(opt, "--col") || !strcmp(opt, "-c")) ? "collection" : NULL;
	if (!strcmp(c, "add")) return !strcmp(opt, "-d") ? "num" : NULL;
	if (!strcmp(c, "snap")) return !strcmp(opt, "-n") ? "num" : NULL;
	if (!strcmp(c, "web")) return !strcmp(opt, "-p") ? "num" : NULL;
	if (!strcmp(c, "config")) {
		if (!strcmp(opt, "-c")) return "cam";
		if (!strcmp(opt, "-p")) return "preset";
		if (!strcmp(opt, "-m")) return "mode";
		if (!strcmp(opt, "-r")) return "rot";
		if (!strcmp(opt, "-q") || !strcmp(opt, "-f") || !strcmp(opt, "-P")) return "num";
		if (!strcmp(opt, "--local")) return "configlocal";
		return NULL;
	}
	return NULL;
}

/* 一类参数的候选：静态表 or 动态取 */
static void comp_type(const char *type, const char *pfx)
{
	if (!type) return;
	if (!strcmp(type, "kind")) comp_pairs("track scene collection source", "源 场景 集合 源的别名", pfx);
	else if (!strcmp(type, "srctype")) comp_pairs("player mic audio", "媒体播放器 录音设备 同mic", pfx);
	else if (!strcmp(type, "suffix"))
		comp_pairs("mp3 m4a flac wav aac ogg opus mp4 mkv ts", "音频 音频 音频 音频 音频 音频 音频 视频 视频 视频", pfx);
	else if (!strcmp(type, "slot")) comp_pairs("1 2 3 4 5 6 7", "第1路 第2路 第3路 第4路 第5路 第6路 第7路", pfx);
	else if (!strcmp(type, "cam")) comp_pairs("0 1", "后摄 前摄", pfx);
	else if (!strcmp(type, "preset")) comp_pairs("480p 720p 1080p", "480p 720p 1080p", pfx);
	else if (!strcmp(type, "mode")) comp_pairs("jpeg raw", "jpeg raw", pfx);
	else if (!strcmp(type, "rot")) comp_pairs("0 90 180 270", "0度 90度 180度 270度", pfx);
	else if (!strcmp(type, "configlocal")) comp_pairs("address port show clear", "地址 端口 看 改回本机", pfx);
	else if (!strcmp(type, "configsub")) comp_pairs("network export import", "看网络 导出 导入", pfx);
	else if (!strcmp(type, "netsub")) comp_pairs("list add del enable disable clear history", "列出 加 删 开 关 清空 历史", pfx);
	else if (!strcmp(type, "inout")) comp_pairs("in out", "入站 出站", pfx);
	else if (!strcmp(type, "inoutall")) comp_pairs("in out all", "入站 出站 全部", pfx);
	else if (!strcmp(type, "remote")) comp_pairs("https ssh off", "浏览器 专用客户端 关", pfx);
	else if (!strcmp(type, "rec")) comp_pairs("start stop", "开始 停止", pfx);
	else if (!strcmp(type, "obs")) comp_pairs("status start stop restart", "看 起 停 重启", pfx);
	else if (!strcmp(type, "plugin")) comp_pairs("check fetch build install update", "看状态 拉源码 只编译 安装 一条龙", pfx);
	else if (!strcmp(type, "ident")) comp_pairs("name show reset", "改名 看 复原", pfx);
	else if (!strcmp(type, "passwd")) comp_pairs("clear", "清掉口令", pfx);
	else if (!strcmp(type, "reset")) comp_pairs("password", "走系统锁屏", pfx);
	else if (!strcmp(type, "save")) comp_pairs("config", "存一份", pfx);
	else if (!strcmp(type, "mediasub"))
		comp_pairs("play dir next prev pause resume stop scan status",
			   "播放第几首 换曲库目录 下一首 上一首 暂停 继续 停 重扫 状态", pfx);
	else if (!strcmp(type, "scenesub")) comp_pairs("set inst", "切场景 选源", pfx);
	else if (!strcmp(type, "completionsub")) comp_pairs("bash zsh fish sh dash install", "bash zsh fish 说明 说明 装进去", pfx);
	else if (!strcmp(type, "shell")) comp_pairs("bash zsh fish", "bash zsh fish", pfx);
	else if (!strcmp(type, "scene")) comp_dyn(1, pfx);
	else if (!strcmp(type, "collection")) comp_dyn(0, pfx);
	else if (!strcmp(type, "srcname")) comp_dyn(2, pfx);
	else if (!strcmp(type, "inst")) comp_dyn(3, pfx);
	else if (!strcmp(type, "cmd")) {
		size_t k = strlen(pfx);
		for (int i = 0; COMP_SPEC[i].name; i++) {
			const char *nm = COMP_SPEC[i].name;
			size_t ln = strlen(nm);
			if (k && (ln < k || strncmp(nm, pfx, k))) continue;
			comp_emit(nm, ln, COMP_SPEC[i].desc, strlen(COMP_SPEC[i].desc));
		}
	}
	else if (!strcmp(type, "path")) of("%c\n", 1);   /* 标记：这一层要文件名补全 */
	/* num：数字不补 */
}

static int is_org(const char *c)
{
	const char *n = norm_cmd(c);
	return !strcmp(n, "create") || !strcmp(n, "delete");
}

/* 隐藏命令：补全脚本的回调。按已敲完的词判断现在该补哪一层，
   从命令 → 子命令 → 参数 → 选项值，一直补到最后一层。 */
static int cmd_comp(int argc, char **argv)
{
	argc--; argv++;                           /* argv[0] 是 "__comp" 自己 */
	if (argc > 0 && !strcmp(argv[0], "--desc")) { g_desc = 1; argc--; argv++; }
	g_comp_seen[0] = '\n'; g_comp_seen[1] = 0;

	const char *cur = argc > 0 ? argv[argc - 1] : "";
	int done = argc > 0 ? argc - 1 : 0;

	if (done <= 0) { comp_type("cmd", cur); return 0; }

	const char *c = norm_cmd(argv[0]);
	const comp_spec *sp = comp_find(c);

	/* 正在敲选项名 */
	if (cur[0] == '-') {
		comp_words("-h --help", cur);
		if (sp) comp_words(sp->opt, cur);
		return 0;
	}
	/* 上一个词是「要带值的选项」→ 现在补的就是它的值 */
	if (done >= 1) {
		const char *last = argv[done - 1];
		if (last[0] == '-' && last[1]) {
			const char *vt = opt_val_type(c, last);
			if (vt) { comp_type(vt, cur); return 0; }
		}
	}
	if (!sp) return 0;

	/* 数一下前面有几个真正的位置参数（跳过选项和它们的值） */
	int pos = 0;
	for (int i = 0; i < done; i++) {
		const char *w = argv[i];
		if (w[0] == '-' && w[1]) {
			const char *vt = opt_val_type(c, w);
			if (vt && i + 1 < done) i++;
			continue;
		}
		pos++;
	}
	if (pos <= 0) {
		if (!strcmp(c, "add")) { comp_type("suffix", cur); return 0; }
		if (!strcmp(c, "cd") || !strcmp(c, "ls") || !strcmp(c, "gnu")) { comp_type("path", cur); return 0; }
		comp_pairs(sp->sub, sp->subdesc, cur);
		return 0;
	}

	const char *type = NULL;
	if (is_org(c)) {
		if (pos == 1) type = "kind";
		else if (pos == 2) {
			const char *k = argv[1];
			if (!strcmp(k, "track") || !strcmp(k, "tracks") || !strcmp(k, "source") || !strcmp(k, "sources"))
				type = "srctype";
		} else if (pos == 3) {
			const char *k = argv[1];
			if (!strcmp(k, "track") || !strcmp(k, "tracks") || !strcmp(k, "source") || !strcmp(k, "sources"))
				type = "srcname";
		}
	} else if (!strcmp(c, "media")) {
		if (pos == 1) type = "mediasub";
		else if (!strcmp(argv[1], "dir") && pos == 2) type = "path";
		else type = "num";
	} else if (!strcmp(c, "scene")) {
		if (pos == 1) type = "scenesub";
		else if (!strcmp(argv[1], "set")) type = "scene";
		else if (!strcmp(argv[1], "inst")) type = "inst";
	} else if (!strcmp(c, "add")) {
		type = pos == 1 ? "suffix" : "path";
	} else if (!strcmp(c, "cd") || !strcmp(c, "ls") || !strcmp(c, "gnu")) {
		type = "path";
	} else if (!strcmp(c, "config")) {
		if (pos == 1) type = "configsub";
		else if (!strcmp(argv[1], "export") || !strcmp(argv[1], "import")) type = "path";
	} else if (!strcmp(c, "network")) {
		if (pos == 1) type = "netsub";
		else if (!strcmp(argv[1], "list") || !strcmp(argv[1], "add")) type = "inout";
		else if (!strcmp(argv[1], "clear")) type = "inoutall";
	} else if (!strcmp(c, "remote")) {
		type = "remote";
	} else if (!strcmp(c, "record")) {
		if (pos == 1) type = "rec";
	} else if (!strcmp(c, "obs")) {
		if (pos == 1) type = "obs";
	} else if (!strcmp(c, "plugin")) {
		if (pos == 1) type = "plugin";
	} else if (!strcmp(c, "ident")) {
		if (pos == 1) type = "ident";
	} else if (!strcmp(c, "webpass")) {
		type = "passwd";
	} else if (!strcmp(c, "passwd")) {
		type = "passwd";
	} else if (!strcmp(c, "reset")) {
		type = "reset";
	} else if (!strcmp(c, "save")) {
		type = "save";
	} else if (!strcmp(c, "completion")) {
		if (pos == 1) type = "completionsub";
		else if (!strcmp(argv[1], "install")) type = "shell";
	} else if (!strcmp(c, "help")) {
		type = "cmd";
	}
	comp_type(type, cur);
	return 0;
}

static const char COMP_BASH[] =
"# camctl —— bash 补全（Tab 出命令/子命令/选项）\n"
"_camctl_comp() {\n"
"    local cur line want_files=0\n"
"    cur=\"${COMP_WORDS[COMP_CWORD]}\"\n"
"    COMPREPLY=()\n"
"    while IFS= read -r line; do\n"
"        if [ \"$line\" = $'\\001' ]; then want_files=1; continue; fi\n"
"        [ -n \"$line\" ] && COMPREPLY+=(\"$line\")\n"
"    done < <(command camctl __comp \"${COMP_WORDS[@]:1}\" 2>/dev/null)\n"
"    if [ ${#COMPREPLY[@]} -eq 0 ] && [ $want_files -eq 1 ]; then\n"
"        COMPREPLY=($(compgen -f -- \"$cur\"))\n"
"    fi\n"
"}\n"
"complete -F _camctl_comp camctl\n";

static const char COMP_ZSH[] =
"#compdef camctl\n"
"# camctl —— zsh 补全：Tab 列表带一句说明（跟 git 那样）\n"
"_camctl() {\n"
"    local -a cands descs\n"
"    local a b want_files=0\n"
"    while IFS=$'\\t' read -r a b; do\n"
"        [[ $a == $'\\001' ]] && { want_files=1; continue }\n"
"        [[ -n $a ]] || continue\n"
"        cands+=(\"$a\")\n"
"        descs+=(\"${b:-}\")\n"
"    done < <(command camctl __comp --desc ${words[2,-1]} 2>/dev/null)\n"
"    if (( ${#cands} )); then\n"
"        compadd -d descs -a cands\n"
"    elif (( want_files )); then\n"
"        _files\n"
"    fi\n"
"}\n"
"(( $+functions[compdef] )) || { autoload -Uz compinit && compinit }\n"
"compdef _camctl camctl\n";

static const char COMP_FISH[] =
"# camctl —— fish 补全：Tab 列表带一句说明（跟 git 那样）\n"
"function __camctl_comp\n"
"    set -l toks (commandline -opc)\n"
"    set -l cur (commandline -ct)\n"
"    command camctl __comp --desc $toks[2..-1] $cur 2>/dev/null\n"
"end\n"
"# 不加 -f：没候选时让 fish 自己补文件名（cd / ls / add / gnu 要这个兜底）\n"
"complete -c camctl -a '(__camctl_comp)'\n";

static const char COMP_SH_NOTE[] =
"# dash / sh 自己没有可编程的 Tab 补全机制（行编辑钩子不对外），\n"
"# 所以给不了 dash 用的补全脚本 —— 装了也不生效，不是 camctl 偷懒。\n"
"#\n"
"# 想按 Tab 出提示，用这三个里的任意一个：\n"
"#   camctl completion bash    bash\n"
"#   camctl completion zsh     zsh\n"
"#   camctl completion fish    fish\n"
"# 装进启动文件（开新终端生效）：\n"
"#   camctl completion install bash|zsh|fish\n";

static int write_file(const char *path, const char *body)
{
	FILE *f = fopen(path, "w");
	if (!f) return -1;
	fputs(body, f);
	fclose(f);
	return 0;
}

static int shell_from_name(const char *s)
{
	if (!s) return -1;
	if (strstr(s, "bash")) return 0;
	if (strstr(s, "zsh")) return 1;
	if (strstr(s, "fish")) return 2;
	if (!strcmp(s, "sh") || !strcmp(s, "dash") || !strcmp(s, "posix")) return 3;
	return -1;
}

/* 补全定义放进 shell 自己就会扫的目录：
   不往 rc 里塞 source、也不用先 source 什么，开个新终端直接 Tab。
   git 的补全也是这么来的 —— zsh 的 _git、bash-completion 的 git，都是文件，不是 shell 天生认识 git。 */
static void comp_path(int which, char *buf, size_t n, const char **where, const char **tip)
{
	const char *home = getenv("HOME");
	const char *pfx = getenv("PREFIX");
	if (!home || !*home) home = "/data/data/com.termux/files/home";
	if (which == 0) {
		if (pfx && *pfx) snprintf(buf, n, "%s/share/bash-completion/completions/camctl", pfx);
		else snprintf(buf, n, "%s/.local/share/bash-completion/completions/camctl", home);
		*where = "bash-completion";
		*tip = "bash-completion 自动扫这个目录，不用改 ~/.bashrc";
	} else if (which == 1) {
		if (pfx && *pfx) snprintf(buf, n, "%s/share/zsh/site-functions/_camctl", pfx);
		else snprintf(buf, n, "%s/.zfunc/_camctl", home);
		*where = "zsh fpath";
		*tip = "zsh 的 fpath 默认含这个目录，不用改 ~/.zshrc";
	} else {
		snprintf(buf, n, "%s/.config/fish/completions/camctl.fish", home);
		*where = "fish completions";
		*tip = "fish 自动加载 completions 目录，不用改 config.fish";
	}
}

static int dir_ok(const char *p)
{
	struct stat st;
	return p && *p && stat(p, &st) == 0 && S_ISDIR(st.st_mode);
}

/* 装到 shell 自己会读的补全目录：不 source、不改 rc、不碰启动文件 */
static int comp_install(int which)
{
	const char *prefix = getenv("PREFIX");          /* Termux: /data/data/com.termux/files/usr */
	const char *home = getenv("HOME");
	if (!home || !*home) home = ".";

	char dir[640], alt[640], path[768], mk[700];
	dir[0] = alt[0] = 0;
	if (which == 0) {
		if (prefix && *prefix) snprintf(dir, sizeof dir, "%s/share/bash-completion/completions", prefix);
		snprintf(alt, sizeof alt, "%s/.local/share/bash-completion/completions", home);
	} else if (which == 1) {
		if (prefix && *prefix) snprintf(dir, sizeof dir, "%s/share/zsh/site-functions", prefix);
		/* zsh 没有「用户级自动加载」目录，只能进 fpath 里那一处 */
	} else {
		if (prefix && *prefix) snprintf(dir, sizeof dir, "%s/share/fish/vendor_completions.d", prefix);
		snprintf(alt, sizeof alt, "%s/.config/fish/completions", home);
	}

	const char *use = dir_ok(dir) ? dir : NULL;
	if (!use && alt[0]) {
		if (dir_ok(alt)) use = alt;
		else {
			snprintf(mk, sizeof mk, "mkdir -p '%s' 2>/dev/null", alt);
			if (system(mk) == 0 && dir_ok(alt)) use = alt;
		}
	}
	if (!use) {
		of("%s\n", ERC("这台机器没有 shell 会自动读取的补全目录"));
		if (which == 0) of("%s\n", DMC("bash 要 bash-completion：pkg install bash-completion"));
		if (which == 1) of("%s\n", DMC("zsh 的 site-functions 在 zsh 包里，先 pkg install zsh"));
		of("%s camctl completion %s\n", DMC("也可以直接打印脚本自己放："),
		   which == 0 ? "bash" : (which == 1 ? "zsh" : "fish"));
		return 1;
	}

	const char *fname = which == 0 ? "camctl" : (which == 1 ? "_camctl" : "camctl.fish");
	const char *body = which == 0 ? COMP_BASH : (which == 1 ? COMP_ZSH : COMP_FISH);
	snprintf(path, sizeof path, "%s/%s", use, fname);
	if (write_file(path, body) != 0) {
		of("%s %s\n", ERC("写不进去："), path);
		return 1;
	}
	of("%s%s\n", OKC("✔ 已装到："), path);
	if (which == 0) {
		if (strstr(path, ".local/share"))
			of("%s\n", DMC("bash-completion 会自动读这个用户目录（没装先 pkg install bash-completion），不用 source"));
		else
			of("%s\n", DMC("bash-completion 按需加载这个目录，开新终端就认，不用 source、不用改 .bashrc"));
	} else if (which == 1) {
		of("%s\n", DMC("compinit 自动扫 site-functions，开新 zsh 就能用，不用改 .zshrc"));
	} else {
		if (strstr(path, "vendor_completions.d"))
			of("%s\n", DMC("fish 自动加载 vendor_completions.d，开新终端就能用"));
		else
			of("%s\n", DMC("fish 自动加载 ~/.config/fish/completions，开新终端就能用"));
	}
	of("%s\n", DMC("按 Tab 就有：camctl <Tab> / camctl create <Tab>"));
	return 0;
}

static int cmd_completion(int argc, char **argv)
{
	const char *a = argc >= 2 ? argv[1] : NULL;
	if (!a || !*a) {
		/* 不带参就按 $SHELL 猜，省得记参数 */
		int w = shell_from_name(getenv("SHELL"));
		if (w < 0) w = 0;
		oputs(w == 0 ? COMP_BASH : (w == 1 ? COMP_ZSH : (w == 2 ? COMP_FISH : COMP_SH_NOTE)));
		if (w == 3) return 0;
		of("\n%s\n", DMC("装进启动文件：camctl completion install"));
		return 0;
	}
	if (!strcmp(a, "install")) {
		int w = shell_from_name(argc >= 3 ? argv[2] : getenv("SHELL"));
		if (w < 0) w = 0;
		if (w == 3) { oputs(COMP_SH_NOTE); return 1; }
		return comp_install(w);
	}
	int w = shell_from_name(a);
	if (w < 0) {
		of("%s\n", ERC("用法：camctl completion [bash|zsh|fish|install [bash|zsh|fish]]"));
		return 2;
	}
	if (w == 3) { oputs(COMP_SH_NOTE); return 0; }
	oputs(w == 0 ? COMP_BASH : (w == 1 ? COMP_ZSH : COMP_FISH));
	return 0;
}

static int run_cmd(int argc, char **argv);

/* 白名单子命令 */
static const char *ALLOW[] = {
	"status", "config", "pair", "passwd", "password", "reset", "network", "net", "remote", "log", "snap", "url", "update-app", "plugin", "obs", "fingerpoint", "trust", "webpass", "loginpass", "wpass", "ident", "device", "devname",
	"startservice", "stopservice", "restartservice",
	"doctor", "clean-package", "cleanpkg", "help", "?", "-h", "--help",
	"scene", "add", "cwd", "cd", "ls", "gnu",
	"create", "new", "delete", "del", "rm", "completion", NULL
};

static int allowed(const char *w)
{
	for (int i = 0; ALLOW[i]; i++)
		if (!strcmp(w, ALLOW[i])) return 1;
	return 0;
}

/* 把一行文本拆成 argv，执行并把输出捕获到 g_buf */
static void exec_line(const char *line)
{
	char tmp[2048];
	snprintf(tmp, sizeof tmp, "%s", line);
	/* 去掉首尾空白 */
	char *s = tmp;
	while (*s && isspace((unsigned char)*s)) s++;
	char *e = s + strlen(s);
	while (e > s && isspace((unsigned char)e[-1])) *--e = 0;
	if (!*s) { capture_reset(); g_capture = 0; return; }

	char *argv[32];
	int argc = 0;
	char *p = s;
	while (*p && argc < 31) {
		while (*p && isspace((unsigned char)*p)) p++;
		if (!*p) break;
		argv[argc++] = p;
		if (*p == '\'' || *p == '"') {
			char q = *p++;
			argv[argc - 1] = p;
			while (*p && *p != q) p++;
			if (*p) { *p = 0; p++; }
		} else {
			while (*p && !isspace((unsigned char)*p)) p++;
			if (*p) { *p = 0; p++; }
		}
	}
	argv[argc] = NULL;

	const char *head = argv[0];
	if (!strcmp(head, "camctl")) {
		argc--; memmove(argv, argv + 1, (size_t)(argc + 1) * sizeof(char *));
		head = argc > 0 ? argv[0] : "";
	}
	capture_reset();

	if (!head || !*head) { g_capture = 0; return; }

	if (!strcmp(head, "help") || !strcmp(head, "?") || !strcmp(head, "-h") ||
	    !strcmp(head, "--help")) {
		g_capture = 1;
		oputs(CMD_HELP);
		g_capture = 0;
		return;
	}
	if (!allowed(head)) {
		char esc_head[256];
		html_esc(head, esc_head, sizeof esc_head);
		g_capture = 1;
		of("不支持的命令：%s\n（白名单：", esc_head);
		for (int i = 0; ALLOW[i]; i++) of("%s ", ALLOW[i]);
		of("）\n");
		g_capture = 0;
		return;
	}
	g_capture = 1;
	run_cmd(argc, argv);
	g_capture = 0;
}

static void url_decode(char *s)
{
	char *o = s;
	for (char *p = s; *p; p++) {
		if (*p == '%' && p[1] && p[2]) {
			int hi = (p[1] <= '9') ? p[1] - '0' : ((p[1] | 32) - 'a' + 10);
			int lo = (p[2] <= '9') ? p[2] - '0' : ((p[2] | 32) - 'a' + 10);
			if (hi < 0 || hi > 15 || lo < 0 || lo > 15) { *o++ = *p; continue; }
			*o++ = (char)((hi << 4) | lo);
			p += 2;
		} else if (*p == '+') {
			*o++ = ' ';
		} else {
			*o++ = *p;
		}
	}
	*o = 0;
}

static void *client_thread(void *arg)
{
	int fd = (int)(intptr_t)arg;
	char req[8192];
	size_t len = 0;
	while (len + 1 < sizeof req) {
		ssize_t r = read(fd, req + len, sizeof req - len - 1);
		if (r <= 0) break;
		len += (size_t)r;
		if (strstr(req, "\r\n\r\n")) {
			char *cli = strstr(req, "Content-Length:");
			if (!cli) cli = strstr(req, "content-length:");
			if (cli) {
				size_t need = (size_t)atoi(cli + 15);
				char *he = strstr(req, "\r\n\r\n") + 4;
				if ((size_t)(he - req) + need <= len) break;
			} else break;
		}
	}
	req[len] = 0;

	char method[16] = "", path[256] = "";
	sscanf(req, "%15s %255s", method, path);
	char qbuf[512] = "";
	char *q = strchr(path, '?');
	if (q) { snprintf(qbuf, sizeof qbuf, "%s", q + 1); *q = 0; }

	if (!strcmp(method, "GET")) {
		if (!strcmp(path, "/") || !strcmp(path, "/index.html") || !strcmp(path, "/cli")) {
			resp(fd, 200, "text/html; charset=utf-8", (const char *)page_html, page_html_len);
		} else if (!strcmp(path, "/health")) {
			resp_str(fd, 200, "text/plain; charset=utf-8", "ok");
		} else if (!strcmp(path, "/fs")) {
			char want[512] = "/data/data/com.termux/files/usr/bin";
			char *pp = strstr(qbuf, "path=");
			if (pp) {
				snprintf(want, sizeof want, "%s", pp + 5);
				char *amp = strchr(want, '&');
				if (amp) *amp = 0;
				url_decode(want);
			}
			/* 只允许 Termux 自己的目录和 /sdcard，避免变成任意文件读取 */
			if (strncmp(want, "/data/data/com.termux/", 22) != 0
					&& strncmp(want, "/sdcard", 7) != 0
					&& strncmp(want, "/storage", 8) != 0) {
				resp_str(fd, 403, "text/plain; charset=utf-8", "denied");
			} else {
				DIR *d = opendir(want);
				if (!d) {
					resp_str(fd, 404, "text/plain; charset=utf-8", "no such dir");
				} else {
					size_t cap = 256 * 1024, off = 0;
					char *buf = malloc(cap);
					if (!buf) { closedir(d); resp_str(fd, 500, "text/plain", "oom"); }
					else {
						struct dirent *e;
						while (buf && (e = readdir(d)) != NULL) {
							if (e->d_name[0] == '.') continue;
							char full[1024];
							snprintf(full, sizeof full, "%s/%s", want, e->d_name);
							struct stat st;
							int isdir = (stat(full, &st) == 0 && S_ISDIR(st.st_mode));
							if (off + 256 > cap) {
								while (off + 256 > cap) cap *= 2;
								char *nb = realloc(buf, cap);
								if (!nb) break;
								buf = nb;
							}
							int n = snprintf(buf + off, cap - off, "%c %s %ld\n",
									isdir ? 'D' : 'F', e->d_name,
									(long)(stat(full, &st) == 0 ? st.st_size : 0));
							if (n > 0) off += (size_t)n;
						}
						closedir(d);
						resp(fd, 200, "text/plain; charset=utf-8", buf, off);
						free(buf);
					}
				}
			}
		} else if (!strcmp(path, "/api/status")) {
			char *b; size_t n;
			int rc = http_req("GET", "/api/status", NULL, &b, &n, 4000);
			if (rc == 200) {
				resp(fd, 200, "application/json; charset=utf-8", b, n);
			} else {
				const char *e = "{\"running\":false,\"error\":\"server offline\"}";
				resp_str(fd, 502, "application/json; charset=utf-8", e);
			}
			free(b);
		} else {
			resp_str(fd, 404, "text/plain; charset=utf-8", "not found");
		}
	} else if (!strcmp(method, "POST") && !strcmp(path, "/exec")) {
		char *he = strstr(req, "\r\n\r\n");
		char body[2048] = "";
		if (he) {
			he += 4;
			size_t avail = len - (size_t)(he - req);
			snprintf(body, sizeof body, "%.*s", (int)(avail > 2047 ? 2047 : avail), he);
		}
		exec_line(body);
		resp(fd, 200, "text/plain; charset=utf-8", g_buf ? g_buf : "(无输出)", g_len);
	} else {
		resp_str(fd, 404, "text/plain; charset=utf-8", "not found");
	}
	close(fd);
	return NULL;
}


/* web -d：脱离终端常驻，日志写 $TMPDIR/camctl-web.log */
static void daemonize_web(void)
{
	pid_t pid = fork();
	if (pid > 0) {
		of("%s %d\n", OKC("已转后台 pid="), (int)pid);
		of("%s\n", DMC("日志：$TMPDIR/camctl-web.log"));
		_exit(0);
	}
	if (pid < 0) return;
	setsid();
	const char *tmp = getenv("TMPDIR");
	char lp[512];
	snprintf(lp, sizeof lp, "%s/camctl-web.log", tmp && *tmp ? tmp : "/tmp");
	int fd = open(lp, O_WRONLY | O_CREAT | O_APPEND, 0600);
	if (fd >= 0) { dup2(fd, 1); dup2(fd, 2); if (fd > 2) close(fd); }
	close(0);
	chdir("/");
}

static int has_flag(int argc, char **argv, const char *f)
{
	for (int i = 1; i < argc; i++) if (argv[i] && !strcmp(argv[i], f)) return 1;
	return 0;
}

static int cmd_web(int argc, char **argv)
{
	int port = DEF_WEB_PORT;
	const char *p = opt(argc, argv, "-p", NULL);
	if (!p) p = opt(argc, argv, "--port", NULL);
	if (p) port = atoi(p);
	if (port <= 0 || port > 65535) port = DEF_WEB_PORT;

	if (has_flag(argc, argv, "-d") || has_flag(argc, argv, "--daemon")) daemonize_web();

	int fd = socket(AF_INET, SOCK_STREAM, 0);
	if (fd < 0) { of("%s\n", ERC("socket 失败")); return 1; }
	int one = 1;
	setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
	struct sockaddr_in a;
	memset(&a, 0, sizeof a);
	a.sin_family = AF_INET;
	a.sin_port = htons((uint16_t)port);
	a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);   /* 只监听本机 */
	if (bind(fd, (struct sockaddr *)&a, sizeof a) != 0) {
		of("%s%d%s\n", ERC("端口起不来 "), port, ERC("（被占用？）"));
		close(fd);
		return 1;
	}
	if (listen(fd, 16) != 0) { close(fd); return 1; }

	of("%s%s http://127.0.0.1:%d\n", OKC("网页控制端已启动 "), BDC(""), port);
	of("%s\n", DMC("  只监听本机；Ctrl+C 停。"));
	signal(SIGPIPE, SIG_IGN);

	while (1) {
		struct sockaddr_in c;
		socklen_t cl = sizeof c;
		int cfd = accept(fd, (struct sockaddr *)&c, &cl);
		if (cfd < 0) {
			if (errno == EINTR) continue;
			break;
		}
		struct timeval tv = {5, 0};
		setsockopt(cfd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
		setsockopt(cfd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
		pthread_t th;
		if (pthread_create(&th, NULL, client_thread, (void *)(intptr_t)cfd) != 0) {
			/* 起不了线程就同步跑 */
			client_thread((void *)(intptr_t)cfd);
		} else {
			pthread_detach(th);
		}
	}
	close(fd);
	return 0;
}

/* ------------------------------------------------------------------ 控制 */
static int cmd_ctl(const char *op, const char *arg)
{
	char path[256];
	if (arg && *arg) snprintf(path, sizeof path, "/api/ctl?op=%s&v=%s", op, arg);
	else             snprintf(path, sizeof path, "/api/ctl?op=%s", op);

	if (!need_alive()) return 1;
	char *b; size_t n;
	int code = http_req("GET", path, NULL, &b, &n, 8000);
	if (code != 200) {
		of("%s\n", ERC("命令没发出去"));
		free(b);
		return 1;
	}
	of("%s\n", b);
	free(b);
	return 0;
}


/* 服务端 TLS 证书指纹（SHA-256，64 位 hex）
 * 为什么不用 HTTP 端点：直连 TLS 拿到的是对端真实证书，
 * 和插件 mbedtls / APP Java 侧算的是同一份 DER 摘要，天然对齐。 */
static int cmd_fingerpoint(int argc, char **argv)
{
	char host[128] = "127.0.0.1";
	int port = g_app_port;
	if (argc > 1) {
		char tmp[128];
		snprintf(tmp, sizeof tmp, "%s", argv[1]);
		char *colon = strchr(tmp, ':');
		if (colon) {
			*colon = 0;
			port = atoi(colon + 1);
		}
		if (tmp[0]) snprintf(host, sizeof host, "%s", tmp);
	}

	char cmd[640];
	/* s_client 的 stdout 混有 "Connecting to ..." 这类行，x509 直接读会解析失败
	 * 退化成空输入的摘要在 (e3b0c442…)。所以先用 awk 只截 PEM 块。 */
	snprintf(cmd, sizeof cmd,
		 "timeout 8 openssl s_client -connect %s:%d </dev/null 2>/dev/null"
		 " | awk '/BEGIN CERTIFICATE/,/END CERTIFICATE/'"
		 " | openssl x509 -outform DER 2>/dev/null"
		 " | sha256sum | cut -d' ' -f1",
		 host, port);

	char out[160] = {0};
	if (sh_capture(cmd, out, sizeof out) != 0 || strlen(out) < 64 ||
	    strncmp(out, "e3b0c442", 8) == 0) {
		of("%s\n", ERC("拿不到证书指纹：确认服务端已以 HTTPS 启动（camctl status 看端口）"));
		return 1;
	}
	/* sha256sum 输出 64 hex + "\n"（cut 后带换行） */
	out[64] = 0;
	for (int i = 0; i < 64; i++) {
		if (out[i] >= 'A' && out[i] <= 'F') out[i] += 32;
	}
	of("证书指纹（%s:%d）\n%s\n", host, port, out);
	of("%s\n", DMC("  · 配对响应里 cert= 那一行就是这个值"));
	of("cert=%s\n", out);
	return 0;
}

/* camctl trust [--yes] [<SPKI base64>]
 * 证书改成每台设备唯一之后，内置常量必然对不上。这里把「信任哪张证书」
 * 变成一次显式动作：
 *   - 不给参数：现场问服务端要证书，算好两种指纹，打印出来让人和 APP 里
 *     显示的「TLS 证书指纹」逐字核对，确认后才写入。
 *   - 给 SPKI：直接录入（适合从 APP 设置页复制）。
 * 指纹存 ~/.config/camstream/pin，之后所有 HTTPS 请求都用它做 --pinnedpubkey。 */
static int cmd_trust(int argc, char **argv)
{
	char dir[512], pth[600];
	camctl_cfgdir(dir, sizeof dir);
	snprintf(pth, sizeof pth, "%s/pin", dir);

	int yes = 0, argi = 1;
	for (; argi < argc; argi++) {
		if (!strcmp(argv[argi], "-y") || !strcmp(argv[argi], "--yes")) yes = 1;
		else break;
	}

	char spki[200] = {0};
	char certhex[80] = {0};

	if (argi < argc && argv[argi] && *argv[argi]) {
		/* 手工录入：SPKI 的 base64 是 43~44 个字符。
		 * 不做这个检查的话，「camctl trust 192.168.0.1」会被当成指纹存进去，
		 * 之后全线连不上，还查不出原因。 */
		size_t L = strlen(argv[argi]);
		if (L < 40 || L > 64) {
			of("%s\n", ERC("这不是公钥指纹（应为 43~44 个 base64 字符）"));
			of("%s\n", DMC("  用法：camctl trust          # 现场取证书，核对后写入"));
			of("%s\n", DMC("        camctl trust <SPKI>   # 从 APP 设置页复制的公钥指纹"));
			return 1;
		}
		snprintf(spki, sizeof spki, "%s", argv[argi]);
	} else {
		const char *td = getenv("TMPDIR");
		if (!td || !*td) td = "/tmp";
		char tmp[320];
		snprintf(tmp, sizeof tmp, "%s/camctl-trust.XXXXXX", td);
		int fd = mkstemp(tmp);
		if (fd < 0) {
			of("%s\n", ERC("建不了临时文件"));
			return 1;
		}
		close(fd);

		char cmd[1200];
		/* 先抓证书。s_client 的 stdout 混着 "depth=/verify" 等噪声，
		 * 只截 PEM 块，否则后面 openssl x509 会解析成空 */
		snprintf(cmd, sizeof cmd,
			 "timeout 10 openssl s_client -connect %s:%d </dev/null 2>/dev/null"
			 " | awk '/BEGIN CERTIFICATE/,/END CERTIFICATE/' > '%s'",
			 g_host, g_app_port, tmp);
		sh_system(cmd);

		/* 1) 整证书 SHA-256：和 APP 里显示的「证书指纹」是同一样东西 */
		snprintf(cmd, sizeof cmd,
			 "openssl x509 -in '%s' -outform DER 2>/dev/null"
			 " | sha256sum | cut -d' ' -f1", tmp);
		sh_capture(cmd, certhex, sizeof certhex);
		if (strlen(certhex) >= 64) {
			certhex[64] = 0;
			for (int i = 0; i < 64; i++)
				if (certhex[i] >= 'A' && certhex[i] <= 'F') certhex[i] += 32;
		} else {
			certhex[0] = 0;
		}

		/* 2) 公钥 SPKI 的 SHA-256 base64：curl --pinnedpubkey 认这个 */
		snprintf(cmd, sizeof cmd,
			 "openssl x509 -in '%s' -pubkey -noout 2>/dev/null"
			 " | openssl pkey -pubin -outform DER 2>/dev/null"
			 " | openssl dgst -sha256 -binary | base64 | tr -d '\\n'", tmp);
		sh_capture(cmd, spki, sizeof spki);
		unlink(tmp);

		if (strlen(spki) < 20 || !certhex[0]) {
			of("%s\n", ERC("拿不到服务端证书：确认 HTTPS 已启动（camctl status 看端口）"));
			return 1;
		}

		of("服务端 %s:%d 出示的证书\n", g_host, g_app_port);
		of("  整证书 SHA-256  %s\n", certhex);
		of("  公钥 SPKI       %s\n", spki);
		of("%s\n", DMC("  请和 APP 日志/界面里「TLS 证书指纹」那串逐字比对，必须一致。"));

		if (!yes) {
			of("确认信任这张证书？[y/N] ");
			fflush(stdout);
			char ans[16] = {0};
			if (!fgets(ans, sizeof ans, stdin) || (ans[0] != 'y' && ans[0] != 'Y')) {
				of("%s\n", DMC("已取消，没有改动任何东西。"));
				return 1;
			}
		}
	}

	/* 落盘：按 host 分条，同机重跑覆盖本机那条，不动别的设备 */
	{
		char pv[240];
		if (!strncmp(spki, "sha256//", 8))
			snprintf(pv, sizeof pv, "%s", spki);
		else
			snprintf(pv, sizeof pv, "sha256//%s", spki);
		if (!pin_save(g_host, pv)) {
			of("%s\n", ERC("写不了指纹文件："));
			of("  %s\n", pth);
			return 1;
		}
	}

	of("%s\n", OKC("已信任并保存"));
	of("  pin=%s\n", pth);
	of("  设备=%s\n", g_host);
	of("%s\n", DMC("  之后所有 HTTPS 请求都会校验证张证书；指纹不符会直接拒绝，不会退回明文。"));
	if (certhex[0]) of("%s\n", DMC("  （整证书指纹见上，日后换证书需要再跑一次 camctl trust）"));
	return 0;
}

/* ---- 手机媒体播放器：CLI 两个入口（media = 曲库/选曲，player = 播放控制台） ---- */

/* 读接口：带清单头就够（camctl_sig_headers 自动带） */
static char *pget(const char *route, const char *qs)
{
	char path[600];
	if (qs && *qs) snprintf(path, sizeof path, "%s?%s", route, qs);
	else snprintf(path, sizeof path, "%s", route);
	char *b = NULL; size_t n = 0;
	int code = http_req("GET", path, NULL, &b, &n, 6000);
	if (code == 200 && b && !strstr(b, "\"error\"")) return b;
	free(b);
	return NULL;
}

/* 写接口：被关卡挡了就补一次配置口令，再重试 */
static char *pctl(const char *qs)
{
	char *b = pget("/api/player/ctl", qs);
	if (b) return b;
	if (ensure_cam_pass() < 1) return NULL;
	return pget("/api/player/ctl", qs);
}

static void ms2str(long long ms, char *out, size_t n)
{
	if (ms < 0) ms = 0;
	long long s = ms / 1000;
	snprintf(out, n, "%02lld:%02lld", s / 60, s % 60);
}

/* 从 list JSON 里取第 k 个条目名字（1 起） */
static int pl_name_at(const char *j, int k, char *out, size_t n)
{
	const char *p = j;
	for (int i = 1; i <= k; i++) {
		p = strstr(p, "\"name\"");
		if (!p) return 0;
		p += 6;
		while (*p == ' ' || *p == '\t') p++;
		if (*p != ':') return 0;
		p++;
		while (*p == ' ' || *p == '\t') p++;
		if (*p != '"') return 0;
		p++;
		if (i < k) {                      /* 不是最后一条：跳过本条名字到下一对引号 */
			p = strchr(p, '"');
			if (!p) return 0;
			p++;
		}
	}
	size_t o = 0;
	while (*p && *p != '"' && o + 1 < n) {
		if (*p == '\\' && p[1]) p++;
		out[o++] = *p++;
	}
	out[o] = 0;
	return 1;
}

/* 宽容解析：找 "key" 后跳过空格冒号，取带引号的字符串（服务端/第三方 JSON 都可能带空格） */
static int jstr_find(const char *j, const char *key, char *out, size_t n)
{
	if (!j) return 0;
	char pat[64];
	snprintf(pat, sizeof pat, "\"%s\"", key);
	const char *p = strstr(j, pat);
	if (!p) return 0;
	p += strlen(pat);
	while (*p == ' ' || *p == '\t') p++;
	if (*p != ':') return 0;
	p++;
	while (*p == ' ' || *p == '\t') p++;
	if (*p != '"') return 0;
	p++;
	size_t o = 0;
	while (*p && *p != '"' && o + 1 < n) {
		if (*p == '\\' && p[1]) p++;
		out[o++] = *p++;
	}
	out[o] = 0;
	return 1;
}

static void url_enc(const char *in, char *out, size_t n)
{
	size_t o = 0;
	static const char *hex = "0123456789ABCDEF";
	for (const unsigned char *p = (const unsigned char *)in; *p && o + 4 < n; p++) {
		unsigned char c = *p;
		if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
		    || c == '/' || c == '.' || c == '-' || c == '_' || c == '~') {
			out[o++] = (char)c;
		} else {
			out[o++] = '%';
			out[o++] = hex[c >> 4];
			out[o++] = hex[c & 15];
		}
	}
	out[o] = 0;
}

/* ---- 场景 / 媒体源 / 目录 / 批量加曲：跟 APP 里那套一层不差 ---- */

/* 从 JSON 里取一个字符串数组（"key":["a","b"]），最多 max 个，每个最多 cap-1 字节 */
static int jarr_strs(const char *j, const char *key, char out[][128], int max)
{
	if (!j || !key) return 0;
	char pat[64];
	snprintf(pat, sizeof pat, "\"%s\"", key);
	const char *p = strstr(j, pat);
	if (!p) return 0;
	p = strchr(p, '[');
	if (!p) return 0;
	p++;
	int n = 0;
	while (n < max) {
		while (*p && *p != '"' && *p != ']') p++;
		if (*p != '"') break;
		p++;
		size_t o = 0;
		while (*p && *p != '"' && o + 1 < 128) {
			if (*p == '\\' && p[1]) p++;
			out[n][o++] = *p++;
		}
		out[n][o] = 0;
		if (*p == '"') p++;
		n++;
	}
	return n;
}

/* 当前目录（跟 APP 命令弹窗 / 追加本地音频页共用一份） */
static char *cwd_fetch(void)
{
	char *b = pget("/api/cwd", NULL);
	if (!b) return NULL;
	char cw[512] = "";
	if (jstr_find(b, "cwd", cw, sizeof cw) && cw[0]) {
		free(b);
		return strdup(cw);
	}
	free(b);
	return NULL;
}

static int cmd_cwd(int argc, char **argv)
{
	(void)argc; (void)argv;
	char *cw = cwd_fetch();
	if (!cw) { of("%s\n", ERC("取不到当前目录：服务没启动，或这个版本的 APP 还没有 /api/cwd")); return 1; }
	oputs(cw);
	oputs("\n");
	free(cw);
	return 0;
}

static int cmd_cd(int argc, char **argv)
{
	if (argc < 2 || !argv[1][0]) return cmd_cwd(0, NULL);
	char enc[1200], qs[1400];
	url_enc(argv[1], enc, sizeof enc);
	snprintf(qs, sizeof qs, "a=set&d=%s", enc);
	char *b = pget("/api/cwd", qs);
	if (!b) { of("%s %s\n", ERC("进不去："), argv[1]); return 1; }
	char cw[512] = "";
	jstr_find(b, "cwd", cw, sizeof cw);
	oputs(cw);
	oputs("\n");
	free(b);
	return 0;
}

static int cmd_ls(int argc, char **argv)
{
	char qs[1400] = "a=ls";
	if (argc >= 2 && argv[1][0]) {
		char enc[1200];
		url_enc(argv[1], enc, sizeof enc);
		snprintf(qs, sizeof qs, "a=ls&d=%s", enc);
	}
	char *b = pget("/api/cwd", qs);
	if (!b) { of("%s\n", ERC("这个目录打不开")); return 1; }
	char dir[512] = "";
	jstr_find(b, "dir", dir, sizeof dir);
	{
		static char items[400][128];
		int n = jarr_strs(b, "items", items, 400);
		int total = (int)json_num(b, "total", n);
		of("%s %s（%d 项）\n", BDC("目录："), dir, total);
		for (int k = 0; k < n; k++) {
			int isdir = items[k][0] && items[k][strlen(items[k]) - 1] == '/';
			of("  %s%s%s\n", isdir ? OKC("") : "", items[k], isdir ? "" : "");
		}
		if (total > n) of("%s\n", DMC("（只列了前 400 项）"));
	}
	free(b);
	return 0;
}

/**
 * gnu：把后面的参数原样交给随包编进来的 GNU find（$PREFIX/bin/gnu-find）。
 *
 * 这就是 APP 命令弹窗里 ":gnu ..." 在 Termux 侧的等价物 —— 同一个二进制、
 * 同一套参数，所以在终端里先试、再在 APP 里用，结果一致。
 * 二进制由 APP 首次执行 :gnu 时投放到 $PREFIX/bin/gnu-find；也可以用
 * 环境变量 CAMCTL_GNU_FIND 指到别处。
 */
static int cmd_gnu(int argc, char **argv)
{
	const char *bin = getenv("CAMCTL_GNU_FIND");
	char buf[512];
	if (!bin || !*bin) {
		const char *px = getenv("PREFIX");
		snprintf(buf, sizeof buf, "%s/bin/gnu-find",
		         (px && *px) ? px : "/data/data/com.termux/files/usr");
		bin = buf;
	}
	if (access(bin, X_OK) != 0) {
		of("%s\n", ERC("本机还没有 gnu-find —— 在 APP 命令弹窗里敲一次 :gnu 就会自动装到 $PREFIX/bin/gnu-find"));
		return 127;
	}
	if (argc < 2) {
		of("%s\n", "用法：camctl gnu find . -name \"*.mp3\" -print");
		of("%s\n", "（参数原样透传给 GNU find，不经过 APP）");
		return 2;
	}
	char **av = calloc((size_t)argc + 2, sizeof(char *));
	if (!av) return 1;
	av[0] = (char *)bin;
	for (int i = 1; i < argc; i++) av[i] = argv[i];
	av[argc] = NULL;
	size_t cap = 1u << 20;
	char *out = malloc(cap);
	if (!out) { free(av); return 1; }
	int rc = exec_capture_t(av, out, cap, 60000);
	of("%s", out);
	free(out);
	free(av);
	return rc;
}


/* 场景 / 媒体源：跟 APP 的「集合 → 场景 → 源」三层对着看 */
static int cmd_scene(int argc, char **argv)
{
	if (argc >= 2 && (!strcmp(argv[1], "help") || !strcmp(argv[1], "?") ||
			  !strcmp(argv[1], "-h") || !strcmp(argv[1], "--help"))) {
		oputs("用法：camctl scene                  看集合 / 场景 / 几路媒体源，当前项标 *\n"
		      "      camctl scene --collection <集合>  看指定的那一套（不给就看当前集合）\n"
		      "      camctl scene set <场景名>     切场景（APP 开着会一起切过去）\n"
		      "      camctl scene inst <实例id>    选当前在编辑哪一路（player / player#2 …）\n");
		return 0;
	}
	/* --collection：create 建完想把那一套拎出来看一眼时用，不带就看当前集合 */
	const char *colq = NULL;
	for (int i = 1; i < argc; i++)
		if ((!strcmp(argv[i], "--collection") || !strcmp(argv[i], "--col") || !strcmp(argv[i], "-c"))
		    && i + 1 < argc) colq = argv[++i];
	char qs[1000] = "";
	char enc[700];
	int hasq = 0;
	if (colq) {
		url_enc(colq, enc, sizeof enc);
		snprintf(qs + strlen(qs), sizeof qs - strlen(qs), "col=%s", enc);
		hasq = 1;
	}
	if (argc >= 3 && !strcmp(argv[1], "set")) {
		url_enc(argv[2], enc, sizeof enc);
		snprintf(qs + strlen(qs), sizeof qs - strlen(qs), "%sa=set&name=%s", hasq ? "&" : "", enc);
		hasq = 1;
	} else if (argc >= 3 && (!strcmp(argv[1], "inst") || !strcmp(argv[1], "source"))) {
		url_enc(argv[2], enc, sizeof enc);
		snprintf(qs + strlen(qs), sizeof qs - strlen(qs), "inst=%s", enc);
		hasq = 1;
	} else if (argc >= 2 && argv[1][0] != '-' && strcmp(argv[1], "show") && strcmp(argv[1], "list")) {
		of("%s camctl scene [--collection 集合] | scene set <名字> | scene inst <player|player#2>\n",
		   ERC("用法："));
		return 2;
	}
	char *b = pget("/api/scene", qs[0] ? qs : NULL);
	if (!b) {
		of("%s\n", ERC("取不到场景：服务没启动，或这个版本的 APP 还没有 /api/scene"));
		return 1;
	}
	char colName[160] = "", sc[160] = "", inst[160] = "";
	jstr_find(b, "col", colName, sizeof colName);
	jstr_find(b, "scene", sc, sizeof sc);
	jstr_find(b, "inst", inst, sizeof inst);
	int cnt = (int)json_num(b, "count", 0);
	of("%s %s\n", BDC("集合："), colName);
	{
		static char sn[64][128], ins[64][128];
		int ns = jarr_strs(b, "scenes", sn, 64);
		int ni = jarr_strs(b, "insts", ins, 64);
		of("%s\n", BDC("场景："));
		for (int k = 0; k < ns; k++)
			of("  %s %s%s\n", (!strcmp(sn[k], sc) ? OKC("*") : " "), sn[k],
			   !strcmp(sn[k], sc) ? "   ← 当前" : "");
		of("%s（%s，%d 首）\n", BDC("这一场的媒体源："), inst, cnt);
		for (int k = 0; k < ni; k++) {
			/* labels 里存的是「这一路叫什么」，跟 APP 的重命名同一个字段 */
			char lab[160] = "";
			json_str(b, ins[k], lab, sizeof lab);
			of("  %s %s%s%s%s\n", (!strcmp(ins[k], inst) ? OKC("*") : " "), ins[k],
			   lab[0] ? "（" : "", lab[0] ? lab : "", lab[0] ? "）" : "");
		}
		if (ni == 0) of("  %s\n", DMC("（这一场没挂播放器源）"));
		if (ns <= 1) of("%s\n", DMC("只有一场：APP 里「加场景」之后再来看"));
	}
	free(b);
	return 0;
}

/* ---------------- 集合 / 场景 / 源：create 与 delete 两族 ---------------- */

static const char ORGANIZE_HELP[] =
"用法：camctl create track <类型> [名字] [--bind-scene 场景] [--bind-scenes-collection 集合]\n"
"      camctl create scene <场景名> [--bind-scenes-collection 集合]\n"
"      camctl create collection <集合名>\n"
"      camctl delete track <类型> [名字] [--bind-scene 场景] [--bind-scenes-collection 集合]\n"
"      camctl delete scene <场景名> [--bind-scenes-collection 集合]\n"
"      camctl delete collection <集合名>\n"
"\n"
"  类型：player（媒体播放器）/ mic（录音设备，一个场景只挂一路）\n"
"  名字：这一路源叫什么，跟 APP 里重命名一个意思 —— 叫 01 就叫 01，不是轨道号；\n"
"        不给名字就留自动名（播放器 / 播放器 2 …），位置由程序挑第一个空位。\n"
"        真要指定物理位置，用 --slot 3 或 player#3 这种写法。\n"
"  --bind-scene              绑到哪个场景；没有就自动建（自带一路播放器源）\n"
"  --bind-scenes-collection  绑到哪个集合；没有就自动建\n"
"\n"
"  例：camctl create track player 背景乐 --bind-scene test --bind-scenes-collection 019\n"
"      camctl create track player 01 --bind-scene test --bind-scenes-collection 019\n"
"      camctl create track mic 采访麦 --bind-scene 采访 --bind-scenes-collection 019\n"
"      camctl create track player 第二路 --slot 2 --bind-scene test --bind-scenes-collection 019\n"
"      camctl delete track player 背景乐 --bind-scene test --bind-scenes-collection 019\n"
"\n"
"  同名同号已经存在就按成功算，不会重复加；看现状用 camctl scene\n"
;

/* 编号：01 / 1 / #2 / player#2 都认；player 与 mic 不带号算第 1 路 */
static int slot_parse(const char *s)
{
	if (!s || !*s) return 1;
	if (!strncasecmp(s, "player#", 7)) { int n = atoi(s + 7); return n < 1 ? 1 : n; }
	if (!strncasecmp(s, "player", 6)) return 1;
	if (s[0] == '#') { int n = atoi(s + 1); return n < 1 ? 1 : n; }
	int n = atoi(s);
	return n < 1 ? 1 : n;
}

/* 源类型：只有播放器与录音设备两种（录音设备一个场景一路） */
static const char *type_norm(const char *t)
{
	if (!t || !*t) return "player";
	if (!strcasecmp(t, "mic") || !strcasecmp(t, "audio") || !strcasecmp(t, "麦克风") ||
	    !strcasecmp(t, "录音设备")) return "mic";
	return "player";
}

static int organize(int del, int argc, char **argv)
{
	const char *kind, *type = "player", *nm = NULL, *scn = NULL, *colp = NULL;
	int slot = 1, pos = 0, has_slot = 0;

	if (argc >= 2 && (!strcmp(argv[1], "help") || !strcmp(argv[1], "?") || !strcmp(argv[1], "-h"))) {
		oputs(ORGANIZE_HELP);
		return 0;
	}
	if (argc < 2) { oputs(ORGANIZE_HELP); return 2; }
	kind = argv[1];
	if (!strcmp(kind, "track") || !strcmp(kind, "tracks") ||
	    !strcmp(kind, "source") || !strcmp(kind, "sources")) kind = "track";
	else if (!strcmp(kind, "scene") || !strcmp(kind, "scenes")) kind = "scene";
	else if (!strcmp(kind, "collection") || !strcmp(kind, "collections") ||
		 !strcmp(kind, "col") || !strcmp(kind, "cols")) kind = "collection";
	else { oputs(ORGANIZE_HELP); return 2; }

	for (int i = 2; i < argc; i++) {
		const char *t = argv[i];
		if (!strcmp(t, "--bind-scene") || !strcmp(t, "--scene") || !strcmp(t, "-s")) {
			if (i + 1 < argc) scn = argv[++i];
			continue;
		}
		if (!strcmp(t, "--bind-scenes-collection") || !strcmp(t, "--bind-scene-collection") ||
		    !strcmp(t, "--bind-scenes-collections") || !strcmp(t, "--bind-scene-collections") ||
		    !strcmp(t, "--scene-collection") || !strcmp(t, "--scenes-collection") ||
		    !strcmp(t, "--bind-collection") ||
		    !strcmp(t, "--collection") || !strcmp(t, "--col") || !strcmp(t, "-c")) {
			if (i + 1 < argc) colp = argv[++i];
			continue;
		}
		if (!strcmp(t, "--type") || !strcmp(t, "-t")) { if (i + 1 < argc) type = argv[++i]; continue; }
		if (!strcmp(t, "--slot") || !strcmp(t, "-n")) {
			if (i + 1 < argc) { slot = slot_parse(argv[++i]); has_slot = 1; }
			continue;
		}
		/* 不认的选项就地报错：以前是静默跳过，结果「参数没生效」也照样把源加上去，
		   看着就像「CLI 里没写的也变成写了」 */
		if (t[0] == '-') {
			of("%s %s\n", ERC("不认的选项："), t);
			of("%s\n", DMC("一个参数都没生效，什么都没动。绑集合写 --bind-scenes-collection（也认 --bind-scene-collection / -c）"));
			return 2;
		}
		if (!strcmp(kind, "track")) {
			if (pos == 0) { type = t; pos = 1; }
			else if (pos == 1) {
				/* 第二个位置参数是「这一路源的名字」，不是轨道号 —— 名字爱叫 01 就叫 01。
				   只有 #2 / player#2 这种写法才当显式位置（给老脚本留个后门） */
				if (t[0] == '#' || !strncmp(t, "player#", 7)) {
					slot = slot_parse(t);
					has_slot = 1;
				} else {
					nm = t;
				}
				pos = 2;
			}
		} else if (pos == 0) { nm = t; pos = 1; }
	}
	type = type_norm(type);
	if (!strcmp(kind, "track") && pos == 0) {
		of("%s camctl %s track <player|mic> [名字] [--bind-scene 场景] [--bind-scenes-collection 集合]\n",
		   ERC("用法："), del ? "delete" : "create");
		of("%s\n", DMC("  名字是这一路源叫什么（跟 APP 里重命名一个意思），位置由程序挑空位；"));
		of("%s\n", DMC("  要指定物理位置才写 --slot 3 或 player#3。"));
		return 2;
	}

	char enc[1200], qs[4200];
	char nb[1300] = "", sb[1300] = "", cb[1300] = "";
	if (colp && *colp) { url_enc(colp, enc, sizeof enc); snprintf(cb, sizeof cb, "&col=%s", enc); }
	if (scn && *scn) { url_enc(scn, enc, sizeof enc); snprintf(sb, sizeof sb, "&scene=%s", enc); }
	if (nm && *nm) { url_enc(nm, enc, sizeof enc); snprintf(nb, sizeof nb, "&name=%s", enc); }
	char sl[40] = "";
	if (has_slot) snprintf(sl, sizeof sl, "&slot=%d", slot);
	snprintf(qs, sizeof qs, "kind=%s&type=%s%s%s%s%s", kind, type, sl, cb, sb, nb);

	const char *route = del ? "/api/delete" : "/api/create";
	char *r = pget(route, qs);
	if (!r) {
		/* 写接口多半是被配置口令挡了：补一次口令再试，跟 player / save 一个路子。
		   server_has_pass 返回 -1 说明服务根本没应，别再拿口令当替罪羊 */
		int ep = ensure_cam_pass();
		if (ep < 0) {
			of("%s\n", ERC("没连上 APP：服务没启动，或者端口不对（先 camctl status 看一眼）"));
			return 1;
		}
		if (ep < 1) { of("%s\n", ERC("没通过口令校验，什么都没动")); return 1; }
		r = pget(route, qs);
	}
	if (!r) {
		of("%s\n", ERC("没连上 APP：服务没启动，或这个版本的 APP 还没有 /api/create"));
		of("%s\n", DMC("（老版本 APP 请先 update-app）"));
		return 1;
	}
	int ok = json_bool(r, "ok", 0);
	int created = json_bool(r, "created", 0);
	int renam = json_bool(r, "renamed", 0);
	char rcol[200] = "", rsc[200] = "", rins[200] = "", rnm[200] = "", why[400] = "";
	char srcs[16][64];
	int nsrc;
	json_str(r, "col", rcol, sizeof rcol);
	json_str(r, "scene", rsc, sizeof rsc);
	json_str(r, "inst", rins, sizeof rins);
	json_str(r, "name", rnm, sizeof rnm);
	json_str(r, "why", why, sizeof why);
	nsrc = json_arr_strings(r, "sources", srcs, 16);
	free(r);
	if (!ok) {
		of("%s %s\n", ERC("没成："), why[0] ? why : "APP 说不行，但没给原因");
		return 1;
	}
	/* 回显以服务器返回为准；万一没带回来就退回命令行给的名字，不至于打空 */
	if (!rcol[0] && colp) snprintf(rcol, sizeof rcol, "%s", colp);
	if (!rsc[0] && scn) snprintf(rsc, sizeof rsc, "%s", scn);
	if (del) {
		if (!strcmp(kind, "collection"))
			of("%s集合 %s（里面的场景和曲目一起没了）\n", OKC("✔ 已删除："), rcol);
		else if (!strcmp(kind, "scene"))
			of("%s集合 %s / 场景 %s\n", OKC("✔ 已删除："), rcol, rsc);
		else if (rnm[0])
			of("%s集合 %s / 场景 %s / 源「%s」（%s）\n", OKC("✔ 已删除："), rcol, rsc, rnm, rins);
		else
			of("%s集合 %s / 场景 %s / 源 %s\n", OKC("✔ 已删除："), rcol, rsc,
			   rins[0] ? rins : (nm ? nm : ""));
		of("%s%s\n", DMC("看现状：camctl scene --collection "), DMC(rcol));
		return 0;
	}
	if (!strcmp(kind, "collection")) {
		if (!rcol[0] && nm) snprintf(rcol, sizeof rcol, "%s", nm);
		of("%s集合 %s%s\n", OKC(created ? "✔ 已新建：" : "✔ 已经有："), rcol,
		   created ? "" : "（没重复建）");
	} else if (!strcmp(kind, "scene")) {
		if (!rsc[0] && nm) snprintf(rsc, sizeof rsc, "%s", nm);
		of("%s集合 %s / 场景 %s%s\n", OKC(created ? "✔ 已新建：" : "✔ 已经有："), rcol, rsc,
		   created ? "（自带一路播放器源）" : "（没重复建）");
	} else {
		if (!rnm[0] && nm) snprintf(rnm, sizeof rnm, "%s", nm);
		int at = slot_parse(rins);
		const char *head = created ? "✔ 已创建：" : (renam ? "✔ 名字挂上了：" : "✔ 已经有：");
		const char *tail = created ? "" : (renam ? "，这一路本来就在，这次只补了名字" : "，本次没有改动");
		if (rnm[0])
			of("%s集合 %s / 场景 %s / 源「%s」（%s，第 %d 路%s）%s\n",
			   OKC(head), rcol, rsc, rnm, rins, at,
			   !strcmp(type, "mic") ? "，录音设备" : "", tail);
		else
			of("%s集合 %s / 场景 %s / 源 %s（第 %d 路%s）%s\n",
			   OKC(head), rcol, rsc, rins, at,
			   !strcmp(type, "mic") ? "，录音设备" : "", tail);
		if (nsrc > 0) {
			of("%s", DMC("  这一场现在挂着："));
			for (int k = 0; k < nsrc; k++) of("%s%s", k ? "、" : "", srcs[k]);
			of("\n");
		} else {
			of("%s\n", DMC("  这一场现在一路源都没有"));
		}
		if (!created && !renam)
			of("  %s\n", DMC("要换位置先 delete 再 create；播放列表跟实例走，不会因为重新建丢曲"));
		if (!created && !renam)
			of("  %s\n", DMC("APP 在后台时界面不刷新，回前台（或下拉）才看到；上面这行的实例名才是真的"));
	}
	of("%s%s\n", DMC("看现状：camctl scene --collection "), DMC(rcol));
	return 0;
}

/* 按后缀递归扫目录，把命中的音视频追加进当前场景当前那一路 */
static int cmd_add(int argc, char **argv)
{
	if (argc >= 2 && (!strcmp(argv[1], "help") || !strcmp(argv[1], "?"))) {
		oputs("用法：camctl add [类型|后缀] [目录...] [-d 层数]\n"
		      "  类型：audio / video / all（默认 audio），也可以直接写后缀 mp3,flac,mp4\n"
		      "  目录：不给就用当前目录（camctl cwd 那个），-d N 限递归层数，默认 8\n"
		      "  例：camctl add mp3 /sdcard/Music -d 3\n"
		      "      camctl add all . -d 2\n");
		return 0;
	}
	const char *ext = "audio";
	int depth = 8;
	static char dirs[16][512];
	int nd = 0;
	int took_type = 0;
	for (int i = 1; i < argc; i++) {
		const char *t = argv[i];
		if (!strcmp(t, "-d") || !strcmp(t, "--depth")) {
			if (i + 1 < argc) depth = atoi(argv[++i]);
			continue;
		}
		if (t[0] == '-' && t[1] && !isdigit((unsigned char)t[1])) continue;
		int looks_type = (!took_type && !strchr(t, '/') && strcmp(t, ".") && strcmp(t, ".."));
		if (looks_type && t[0] != '/') {
			ext = t;
			took_type = 1;
			continue;
		}
		if (nd < 16) snprintf(dirs[nd++], 512, "%s", t);
	}
	if (depth < 0) depth = 0;
	if (depth > 32) depth = 32;
	if (nd == 0) {
		char *cw = cwd_fetch();
		if (!cw) { of("%s\n", ERC("没给目录，也取不到当前目录")); return 1; }
		snprintf(dirs[nd++], 512, "%s", cw);
		free(cw);
	}
	char eenc[256];
	url_enc(ext, eenc, sizeof eenc);
	int total_added = 0;
	for (int k = 0; k < nd; k++) {
		char denc[1200], qs[1800];
		url_enc(dirs[k], denc, sizeof denc);
		snprintf(qs, sizeof qs, "d=%s&ext=%s&depth=%d", denc, eenc, depth);
		char *r = pget("/api/player/add", qs);
		if (!r) { of("%s %s\n", ERC("加不了："), dirs[k]); continue; }
		int sc0 = (int)json_num(r, "scanned", 0);
		int ad = (int)json_num(r, "added", 0);
		int cnt = (int)json_num(r, "count", 0);
		char scn[160] = "", ins[160] = "";
		jstr_find(r, "scene", scn, sizeof scn);
		jstr_find(r, "inst", ins, sizeof ins);
		of("%s %s：扫到 %d 个，进库 %d 首（%s / %s 现在共 %d 首）\n",
		   OKC("✔"), dirs[k], sc0, ad, scn, ins, cnt);
		total_added += ad;
		free(r);
	}
	of("%s 合计进库 %d 首\n", BDC("加完："), total_added);
	return total_added > 0 ? 0 : 1;
}

static int cmd_media(int argc, char **argv)
{
	if (argc >= 2 && (!strcmp(argv[1], "help") || !strcmp(argv[1], "?"))) {
		oputs("用法：camctl media                列出曲库（当前曲目标 *）\n"
		      "      camctl media play <序号>  播放第 N 首（从 1 数）\n"
		      "      camctl media dir <路径>  换曲库目录（/sdcard/Music、/storage/emulated/0/我的歌 都行）\n"
		      "      camctl media next|prev|pause|resume|stop|scan|status\n");
		return 0;
	}

	char *st = pget("/api/player/status", NULL);
	if (!st) { of("%s\n", ERC("取不到播放状态：服务没启动或清单不对")); return 1; }
	int idx = (int)json_num(st, "idx", -1);
	int count = (int)json_num(st, "count", 0);
	double pos = json_num(st, "pos", 0), dur = json_num(st, "dur", 0);
	int vol = (int)json_num(st, "vol", 100);
	int playing = json_bool(st, "playing", 0);
	char file[256] = "";
	jstr_find(st, "file", file, sizeof file);
	char d1[16], d2[16];
	ms2str((long long)pos, d1, sizeof d1);
	ms2str((long long)dur, d2, sizeof d2);
	of("%s %s  [%d/%d]  %s\n", BDC("当前："), file[0] ? file : "(无)", idx + 1, count,
	   playing ? OKC("播放中") : DMC("已暂停"));
	of("%s %s / %s   音量 %d%%\n", BDC("进度："), d1, d2, vol);

	if (argc >= 2) {
		const char *a = argv[1];
		char qs[128];
		if (!strcmp(a, "play")) {
			if (argc < 3) { of("%s\n", ERC("用法：camctl media play <序号>")); return 2; }
			int k = atoi(argv[2]);
			if (k < 1 || k > count) { of("%s 序号要 1-%d\n", ERC("越界："), count); return 2; }
			snprintf(qs, sizeof qs, "a=play&i=%d", k - 1);
			char *r = pctl(qs);
			free(r);
			of("%s 第 %d 首\n", OKC("已切到："), k);
			free(st);
			return 0;
		}
		if (!strcmp(a, "dir")) {
			if (argc < 3) { of("%s\n", ERC("用法：camctl media dir <目录绝对路径>")); free(st); return 2; }
			char enc[512], qs2[640];
			url_enc(argv[2], enc, sizeof enc);
			snprintf(qs2, sizeof qs2, "a=dir&d=%s", enc);
			char *r = pctl(qs2);
			free(r);
			free(st);
			usleep(300000);
			return cmd_media(1, NULL);
		}
		if (!strcmp(a, "next")) { char *r = pctl("a=next"); free(r); free(st); return 0; }
		if (!strcmp(a, "prev")) { char *r = pctl("a=prev"); free(r); free(st); return 0; }
		if (!strcmp(a, "pause")) { char *r = pctl("a=pause"); free(r); free(st); return 0; }
		if (!strcmp(a, "resume")) { char *r = pctl("a=resume"); free(r); free(st); return 0; }
		if (!strcmp(a, "stop")) { char *r = pctl("a=stop"); free(r); free(st); return 0; }
		if (!strcmp(a, "scan")) {
			if (!pctl("a=scan")) { free(st); return 1; }
			free(st);
			return cmd_media(1, NULL);
		}
		if (!strcmp(a, "status")) { free(st); return 0; }
		of("%s camctl media | media play <序号> | next | prev | pause | resume | stop | scan\n", ERC("不认识："));
		free(st);
		return 2;
	}

	free(st);
	char *li = pget("/api/player/list", NULL);
	if (!li) { of("%s\n", ERC("取不到曲库")); return 1; }
	char dir[256] = "";
	jstr_find(li, "dir", dir, sizeof dir);
	of("%s %s（%d 首）\n", BDC("曲库："), dir, count);
	for (int k = 1; k <= count; k++) {
		char nm[256];
		if (!pl_name_at(li, k, nm, sizeof nm)) break;
		of("  %s%3d  %s\n", (k - 1 == idx ? OKC("*") : " "), k, nm);
	}
	if (count == 0)
		of("%s\n", DMC("曲库是空的：把文件放进该目录，再 camctl media scan"));
	of("%s\n", DMC("选曲：camctl media play <序号>；遥控：camctl player"));
	free(li);
	return 0;
}

/* 播放控制台：进度条 + 左右键改进度 / 上下键改音量 / 回车下一曲 */
static void draw_player(const char *file, long long pos, long long dur, int vol, int playing,
			int idx, int count, int first)
{
	const int W = 40;
	int fill = 0;
	if (dur > 0) fill = (int)((pos * W) / dur);
	if (fill < 0) fill = 0;
	if (fill > W) fill = W;
	char pb[W + 8];
	for (int i = 0; i < W; i++) pb[i] = (i < fill) ? '#' : '-';
	pb[W] = 0;
	char t1[16], t2[16];
	ms2str(pos, t1, sizeof t1);
	ms2str(dur, t2, sizeof t2);

	if (first) oputs("\n\n\n\n\n");
	oputs("\033[5A");
	of("\033[K%s %s\n", BDC("媒体播放"), playing ? OKC("播放中") : DMC("已暂停"));
	of("\033[K%s [%d/%d] %s\n", BDC("曲目"), idx + 1, count, file && file[0] ? file : "(无)");
	of("\033[K%s %s [%s] %s\n", BDC("进度"), t1, pb, t2);
	of("\033[K%s %d%%\n", BDC("音量"), vol);
	of("\033[K%s\n", DMC("←→ 进度 ±10s   ↑↓ 音量 ±5   回车 下一曲   空格 播放/暂停   q 退出"));
	fflush(stdout);
}

static int cmd_player(int argc, char **argv)
{
	(void)argc; (void)argv;
	char *st = pget("/api/player/status", NULL);
	if (!st) { of("%s\n", ERC("取不到播放状态：服务没启动或清单不对")); return 1; }
	free(st);

	if (!isatty(0)) { of("%s\n", ERC("播放控制台需要交互终端")); return 1; }
	con_intr_on();
	con_raw_on();

	long long pos = 0, dur = 0;
	int vol = 100, playing = 0, idx = -1, count = 0;
	char file[256] = "";
	int first = 1, dead = 0;

	while (!dead) {
		/* 刷新一次状态 */
		char *s2 = pget("/api/player/status", NULL);
		if (s2) {
			pos = (long long)json_num(s2, "pos", 0);
			dur = (long long)json_num(s2, "dur", 0);
			vol = (int)json_num(s2, "vol", 100);
			playing = json_bool(s2, "playing", 0);
			idx = (int)json_num(s2, "idx", -1);
			count = (int)json_num(s2, "count", 0);
			file[0] = 0;
			jstr_find(s2, "file", file, sizeof file);
			free(s2);
		}
		draw_player(file, pos, dur, vol, playing, idx, count, first);
		first = 0;

		struct pollfd pfd = { 0, POLLIN, 0 };
		int pr = poll(&pfd, 1, 500);
		if (pr <= 0) continue;

		int c = con_getc();
		if (c == EOF) break;
		if (c == 'q' || c == 27) {                       /* q / ESC：等下区分方向键 */
			if (c == 27) {
				int a = con_getc();
				if (a != '[' && a != 'O') continue;
				int b = con_getc();
				char qs[96];
				if (b == 'C') {                          /* → 前进 10 秒 */
					if (dur > 0) { long long t = pos + 10000; if (t > dur) t = dur;
						snprintf(qs, sizeof qs, "a=seek&ms=%lld", t); char *r = pctl(qs); free(r);
						/* 客户端先按目标位置画，别等下一次刷新把人看成「回原点」 */
						pos = t; draw_player(file, pos, dur, vol, playing, idx, count, first); }
				} else if (b == 'D') {                   /* ← 后退 10 秒 */
					long long t = pos - 10000; if (t < 0) t = 0;
					snprintf(qs, sizeof qs, "a=seek&ms=%lld", t); char *r = pctl(qs); free(r);
					pos = t; draw_player(file, pos, dur, vol, playing, idx, count, first);
				} else if (b == 'A') {                   /* ↑ 音量 +5 */
					int v = vol + 5; if (v > 100) v = 100;
					snprintf(qs, sizeof qs, "a=vol&v=%d", v); char *r = pctl(qs); free(r);
				} else if (b == 'B') {                   /* ↓ 音量 -5 */
					int v = vol - 5; if (v < 0) v = 0;
					snprintf(qs, sizeof qs, "a=vol&v=%d", v); char *r = pctl(qs); free(r);
				}
				continue;
			}
			break;
		}
		if (c == '\n' || c == '\r') {                    /* 回车：下一曲 */
			char *r = pctl("a=next");
			if (!r) { dead = 1; break; }
			free(r);
			first = 1;                                   /* 换曲后重画整块 */
			oputs("\033[5A\033[K\n\033[K\n\033[K\n\033[K\n\033[K\n");
			continue;
		}
		if (c == ' ') {                                  /* 空格：播放/暂停 */
			vol = vol;
			char *r = pctl(playing ? "a=pause" : "a=resume");
			if (!r) { dead = 1; break; }
			free(r);
			continue;
		}
	}
	con_raw_off();
	con_intr_off();
	oputs("\n");
	return dead ? 1 : 0;
}

/* ------------------------------------------------------------------ 清理安装包 */
/* 与 APP 里「清理装过留下的安装包」同一口径：只认自己下过的东西，按文件名严格匹配，
 * 用户自己放进来的包一个都不碰。纯本地文件操作，不需要服务在跑、不需要口令。 */

static int pkg_endswith(const char *s, const char *suf)
{
	size_t a = strlen(s), b = strlen(suf);
	return a >= b && strcmp(s + a - b, suf) == 0;
}

static int pkg_is_ours(const char *n)
{
	if (!n) return 0;
	if (!strncmp(n, "CameraStreamingService", 22)
	    && (pkg_endswith(n, ".apk") || pkg_endswith(n, ".apk.part")))
		return 1;
	if (!strncmp(n, "termux-app_", 11) && pkg_endswith(n, ".apk"))
		return 1;
	if (!strncmp(n, "LanCast-", 8)
	    && (pkg_endswith(n, ".apk") || pkg_endswith(n, ".apk.part")))
		return 1;
	if (!strcmp(n, "camctl-aarch64.new") || !strcmp(n, "camctl-aarch64.new.part"))
		return 1;
	return 0;
}

struct pkgcl_st {
	int dry, all, yes;
	int hits, gone, fail;
	unsigned long long bytes;
};

static void pkgcl_walk(const char *dir, int depth, int maxd, struct pkgcl_st *st)
{
	DIR *d = opendir(dir);
	if (!d) return;
	struct dirent *e;
	char p[512];
	while ((e = readdir(d)) != NULL) {
		if (!strcmp(e->d_name, ".") || !strcmp(e->d_name, "..")) continue;
		snprintf(p, sizeof p, "%s/%s", dir, e->d_name);
		struct stat sb;
		if (lstat(p, &sb) != 0) continue;
		if (S_ISDIR(sb.st_mode)) {
			if (depth < maxd) pkgcl_walk(p, depth + 1, maxd, st);
			continue;
		}
		if (!S_ISREG(sb.st_mode) || sb.st_size <= 0) continue;
		int ours = pkg_is_ours(e->d_name);
		if (!ours && !(st->all && pkg_endswith(e->d_name, ".apk"))) continue;
		if (!ours && !st->yes) {
			of("  %s %-44s %.1f MB\n", WNC("先不动"),
			   e->d_name, sb.st_size / 1048576.0);
			continue;
		}
		st->hits++;
		if (st->dry) {
			of("  %s %-44s %.1f MB\n", DMC("可删"), e->d_name, sb.st_size / 1048576.0);
			st->bytes += (unsigned long long) sb.st_size;
			continue;
		}
		if (unlink(p) == 0) {
			st->gone++;
			st->bytes += (unsigned long long) sb.st_size;
			of("  %s %-44s %.1f MB\n", OKC("已删"), e->d_name, sb.st_size / 1048576.0);
		} else {
			st->fail++;
			of("  %s %-44s %s\n", ERC("删不掉"), e->d_name, strerror(errno));
		}
	}
	closedir(d);
}

static int cmd_clean_package(int argc, char **argv)
{
	struct pkgcl_st st;
	memset(&st, 0, sizeof st);
	for (int i = 1; i < argc; i++) {
		const char *a = argv[i];
		if (!strcmp(a, "-n") || !strcmp(a, "--dry") || !strcmp(a, "--dry-run"))
			st.dry = 1;
		else if (!strcmp(a, "-a") || !strcmp(a, "--all"))
			st.all = 1;
		else if (!strcmp(a, "-y") || !strcmp(a, "--yes"))
			st.yes = 1;
		else if (!strcmp(a, "-h") || !strcmp(a, "--help")) {
			of("用法：camctl clean-package [-n] [-a [-y]]\n"
			   "  不带参数  删掉自己下过的安装包残留\n"
			   "            CameraStreamingService-*.apk / termux-app_*.apk / LanCast-*.apk / camctl-aarch64.new\n"
			   "  -n        只看会删哪些，不动手\n"
			   "  -a        连别的 .apk 一起看（不加 -y 只列不删，加了 -y 才删）\n"
			   "  -y        确认 -a 模式真的删\n"
			   "  扫这些地方：/sdcard/Download（含子目录 2 层）、/sdcard/CamStream、~/storage/downloads、~ 顶层\n");
			return 0;
		} else {
			of("%s\n", ERC("用法：camctl clean-package [-n] [-a [-y]]"));
			return 2;
		}
	}

	char h1[512] = "", h2[512] = "";
	const char *hm = home_dir();
	if (hm && *hm) {
		snprintf(h1, sizeof h1, "%s", hm);
		snprintf(h2, sizeof h2, "%s/storage/downloads", hm);
	}

	const char *dirs[4];
	int maxd[4];
	int nd = 0;
	dirs[nd] = "/sdcard/Download";   maxd[nd++] = 2;
	dirs[nd] = "/sdcard/CamStream";  maxd[nd++] = 1;
	if (h2[0] && file_exists(h2)) { dirs[nd] = h2; maxd[nd++] = 1; }
	if (h1[0]) { dirs[nd] = h1; maxd[nd++] = 0; }

	of("%s\n", DMC(st.dry ? "只列不删（-n）：" : "开始清理安装包"));
	for (int i = 0; i < nd; i++) pkgcl_walk(dirs[i], 0, maxd[i], &st);

	double mb = st.bytes / 1048576.0;
	if (!st.hits && !st.fail) {
		if (st.all && !st.yes)
			of("%s\n", WNC("上面那些要加 -y 才会删"));
		else
			of("%s\n", OKC("没有可清理的安装包"));
		return 0;
	}
	if (st.dry)
		of("%s %d 个，共 %.1f MB —— 去掉 -n 才真删\n", OKC("可清："), st.hits, mb);
	else
		of("%s %d 个，释放 %.1f MB\n", OKC("已清理"), st.gone, mb);
	if (st.fail) {
		of("%s%d 个删不掉（在别的应用沙盒里，或存储权限没给）\n",
		   WNC("注意："), st.fail);
		return 1;
	}
	return 0;
}

/* ------------------------------------------------------------------ 分发 */
static int run_cmd(int argc, char **argv)
{
	if (argc <= 0) return 0;
	const char *c = argv[0];
	if (!strcmp(c, "status")) return cmd_status(argc, argv);
	if (!strcmp(c, "config")) return cmd_config(argc, argv);
	if (!strcmp(c, "pair")) return cmd_pair(argc, argv);
	if (!strcmp(c, "passwd") || !strcmp(c, "password")) return cmd_passwd(argc, argv);
	if (!strcmp(c, "reset")) return cmd_reset(argc, argv);
	if (!strcmp(c, "network") || !strcmp(c, "net")) return cmd_network(argc, argv);
	if (!strcmp(c, "remote")) return cmd_remote(argc, argv);
	if (!strcmp(c, "save")) return cmd_save(argc, argv);
	if (!strcmp(c, "reload") || !strcmp(c, "restart")) return cmd_reload(argc, argv);
	if (!strcmp(c, "log")) return cmd_log(argc, argv);
	if (!strcmp(c, "snap")) return cmd_snap(argc, argv);
	if (!strcmp(c, "url")) return cmd_url(argc, argv);
	if (!strcmp(c, "fingerpoint")) return cmd_fingerpoint(argc, argv);
	if (!strcmp(c, "trust")) return cmd_trust(argc, argv);
	if (!strcmp(c, "update-app")) return cmd_update_app(argc, argv);
	if (!strcmp(c, "plugin")) return cmd_plugin(argc, argv);
	if (!strcmp(c, "obs")) return cmd_obs(argc, argv);
	if (!strcmp(c, "doctor")) return cmd_doctor(argc, argv);
	if (!strcmp(c, "clean-package") || !strcmp(c, "cleanpkg") || !strcmp(c, "clean"))
		return cmd_clean_package(argc, argv);
	if (!strcmp(c, "binlist")) return cmd_binlist(argc, argv);
	if (!strcmp(c, "freeze")) return cmd_ctl("freeze", NULL);
	if (!strcmp(c, "unfreeze")) return cmd_ctl("unfreeze", NULL);
	if (!strcmp(c, "zoom")) {
		if (argc < 2) { of("%s\n", ERC("用法：camctl zoom 2.5")); return 2; }
		return cmd_ctl("zoom", argv[1]);
	}
	if (!strcmp(c, "zoomin")) return cmd_ctl("zoomin", argc > 1 ? argv[1] : NULL);
	if (!strcmp(c, "zoomout")) return cmd_ctl("zoomout", argc > 1 ? argv[1] : NULL);
	if (!strcmp(c, "shot")) return cmd_ctl("shot", NULL);
	if (!strcmp(c, "record")) {
		if (argc < 2) { of("%s\n", ERC("用法：camctl record start | stop")); return 2; }
		if (!strcmp(argv[1], "start")) return cmd_ctl("record_start", NULL);
		if (!strcmp(argv[1], "stop")) return cmd_ctl("record_stop", NULL);
		of("%s\n", ERC("用法：camctl record start | stop"));
		return 2;
	}
	/* 注意：run_cmd 的 argv[0] 就是子命令本身，别再 -1/+1 挪一次，否则密码会被当成没有 */
	if (!strcmp(c, "ident") || !strcmp(c, "device") || !strcmp(c, "devname")) return cmd_ident(argc, argv);
	if (!strcmp(c, "webpass") || !strcmp(c, "loginpass") || !strcmp(c, "wpass")) return cmd_webpass(argc, argv);
	if (!strcmp(c, "startservice")) return cmd_service_start();
	if (!strcmp(c, "stopservice")) return cmd_service_stop();
	if (!strcmp(c, "restartservice")) {
		cmd_service_stop();
		struct timespec ts = {2, 0};
		nanosleep(&ts, NULL);
		return cmd_service_start();
	}
	if (!strcmp(c, "scene") || !strcmp(c, "scenes")) return cmd_scene(argc, argv);
	if (!strcmp(c, "create") || !strcmp(c, "new")) return organize(0, argc, argv);
	if (!strcmp(c, "delete") || !strcmp(c, "del") || !strcmp(c, "rm")) return organize(1, argc, argv);
	if (!strcmp(c, "add")) return cmd_add(argc, argv);
	if (!strcmp(c, "cwd") || !strcmp(c, "pwd")) return cmd_cwd(argc, argv);
	if (!strcmp(c, "cd")) return cmd_cd(argc, argv);
	if (!strcmp(c, "ls") || !strcmp(c, "ll")) return cmd_ls(argc, argv);
	if (!strcmp(c, "gnu")) return cmd_gnu(argc, argv);
	if (!strcmp(c, "media") || !strcmp(c, "songs") || !strcmp(c, "tracks")) return cmd_media(argc, argv);
	if (!strcmp(c, "player") || !strcmp(c, "play")) return cmd_player(argc, argv);
	if (!strcmp(c, "completion") || !strcmp(c, "complete") || !strcmp(c, "comp"))
		return cmd_completion(argc, argv);
	if (!strcmp(c, "__comp")) return cmd_comp(argc, argv);
	if (!strcmp(c, "web")) return cmd_web(argc, argv);
	of("%s\n", ERC("不认识的命令，输入 help"));
	return 2;
}

int main(int argc, char **argv)
{
	int start = 1;

	{
		const char *penv = getenv("CAMSTREAM_PIN");
		if (penv && *penv) {
			static char pin_env[300];
			if (!strncmp(penv, "sha256//", 8))
				snprintf(pin_env, sizeof pin_env, "%s", penv);
			else
				snprintf(pin_env, sizeof pin_env, "sha256//%s", penv);
			g_pin = pin_env;
		}
	}
	{
		const char *aenv = getenv("CAMSTREAM_ALLOW_PLAIN");
		if (aenv && *aenv && strcmp(aenv, "0")) g_allow_plain = 1;
	}
	/* --allow-plain：显式允许退明文口。从 argv 里摘掉，免得被当成子命令 */
	for (int i = 1; i < argc; i++) {
		if (argv[i] && !strcmp(argv[i], "--allow-plain")) {
			g_allow_plain = 1;
			for (int j = i; j < argc - 1; j++) argv[j] = argv[j + 1];
			argc--; i--;
		}
	}
	int port_explicit = 0;
	/* 先读 config --local 存的远端目标，命令行的 -P 再盖上去 */
	int tgt = target_load();
	/* 优先级：CAMSTREAM_PIN 环境变量 > ~/.config/camstream/pin > 内置常量。
	 * 必须等 target_load 定了 g_host 再读，否则按错误的 host 找指纹。 */
	pin_load();
	if (argc > 1 && (!strcmp(argv[1], "-P") || !strcmp(argv[1], "--port"))) {
		if (argc > 2) { g_app_port = atoi(argv[2]); start = 3; port_explicit = 1; }
	}
	if (!port_explicit && !tgt) {
		/* 1.6.40 起 APP 的设置文件全搬进 /data/data/<pkg>/files/cfg，
		 * Termux 读不到那份 port.txt，所以端口提示改存 Termux 自己的
		 * ~/.config/camstream/port；旧路径留着做一次兼容回退。 */
		char pth[512];
		const char *home = getenv("HOME");
		if (home && *home) {
			snprintf(pth, sizeof pth, "%s/.config/camstream/port", home);
			FILE *pf = fopen(pth, "r");
			if (pf) {
				int p = 0;
				if (fscanf(pf, "%d", &p) == 1 && p > 0 && p < 65536) g_app_port = p;
				fclose(pf);
			}
		}
		FILE *pf = fopen("/sdcard/CamStream/port.txt", "r");
		if (pf) {
			int p = 0;
			if (fscanf(pf, "%d", &p) == 1 && p > 0 && p < 65536 && g_app_port == 12569)
				g_app_port = p;
			fclose(pf);
		}
	}
	if (argc > start && (!strcmp(argv[start], "help") || !strcmp(argv[start], "?") ||
			     !strcmp(argv[start], "-h") || !strcmp(argv[start], "--help"))) {
		oputs(CMD_HELP);
		return 0;
	}
	if (argc <= start) {
		oputs(CMD_HELP);
		return 0;
	}
	setvbuf(stdout, NULL, _IOLBF, 0);
	return run_cmd(argc - start, argv + start);
}
