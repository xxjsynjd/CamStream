/*
 * rc_tls.inc —— 插件侧 TLS 客户端（mbedTLS 3.x）+ 证书指纹 pinning
 *
 * 为什么是 pinning 而不是 CA 链：
 * 服务端用的是构建时生成的自签证书，没有公共 CA。客户端在配对时从
 * /api/pair 拿到证书 SHA-256（写进 apppair.txt 的 cert= 行），之后每次
 * 握手只认这一张 —— 自签同样能挡住局域网 ARP 欺骗 / 中间人。
 *
 * 用法（remote-camera.c 里）：
 *   if (rc_parse_url(...) 得到 https) push 一个 https 标记
 *   连接成功 → rc_tls_attach(fd, host)
 *   收发一律用 rc_io_rd / rc_io_wr（内部查表，TLS 连接自动走 mbedtls）
 *   结束 → rc_tls_detach(fd)
 */

#ifdef RC_NO_TLS
/* 没有 mbedTLS 的构建（例如 macOS zig 交叉链）退化成纯明文，
 * 只认 http://，https:// 会在 rc_tls_attach 里被拒绝并打日志。 */
static bool rc_tls_attach(rc_sock_t fd, const char *host)
{
	(void)fd;
	blog(LOG_WARNING,
	     "[remote-camera][TLS] 本构建未内联 mbedTLS，%s 只能走 http://（端口 12568）",
	     host);
	return false;
}
static void rc_tls_detach(rc_sock_t fd) { (void)fd; }
static const char *rc_tls_last_reason(void)
{
	return "本构建没内联 mbedTLS，只能用 http://";
}
static rc_ssize_t rc_io_rd(rc_sock_t fd, void *buf, size_t len)
{
	return recv(fd, (char *)buf, (int)len, 0);
}
static rc_ssize_t rc_io_wr(rc_sock_t fd, const void *buf, size_t len)
{
	return send(fd, (const char *)buf, (int)len, RC_SEND_FLAGS);
}

#else /* 正常构建：mbedTLS */

#include <mbedtls/ssl.h>
#include <mbedtls/entropy.h>
#include <mbedtls/ctr_drbg.h>
#include <mbedtls/x509_crt.h>
#include <mbedtls/sha256.h>
#include <mbedtls/net_sockets.h>
#ifndef _WIN32
#  include <sys/select.h>
#endif

#ifdef _WIN32
#  ifndef strcasecmp
#    define strcasecmp _stricmp
#  endif
#endif

#define RC_TLS_SLOTS 64

/* 最近一次 TLS 挂不上的具体原因：登录/取流失败时要把这句人话带给属性页，
   否则界面只会显示「TLS 握手失败」，其实是"压根没配对"这种完全不同的病因。 */
static char g_tls_reason[200] = "";
static void rc_tls_reason(const char *m)
{
	snprintf(g_tls_reason, sizeof g_tls_reason, "%s", m ? m : "");
}
static const char *rc_tls_last_reason(void)
{
	return g_tls_reason[0] ? g_tls_reason : "TLS 没挂上（原因未记录）";
}

struct rc_tls_slot {
	uint64_t at;   /* 挂上来的时间，槽位不够时淘汰最老的那个 */
	bool used;
	rc_sock_t fd;
	mbedtls_ssl_context ssl;
	mbedtls_ssl_config conf;
	mbedtls_ctr_drbg_context drbg;
	mbedtls_entropy_context ent;
	mbedtls_x509_crt ca;
	char host[128];
};

static struct rc_tls_slot g_tls[RC_TLS_SLOTS];
static pthread_mutex_t g_tls_lock = PTHREAD_MUTEX_INITIALIZER;

/* ---- 非阻塞 socket 的就绪等待 ----
 * rc_connect 把 fd 设成了非阻塞，mbedtls 于是会反复返回 WANT_READ/WRITE。
 * 旧实现直接 continue 自旋：对端只要不回包（半开连接、服务端 TLS 线程卡住、
 * 或是大包被拆成多段），调用线程就 100% CPU 空转且永不返回。OBS 的
 * "设置"属性页恰好就调用这条路径，表现为窗口一片空白、点关闭也没反应。
 * 改成 select 等到就绪再重试，由调用侧按累计时间判超时。 */
static int rc_tls_wait(rc_sock_t fd, bool want_write, int ms)
{
	fd_set rs, ws;
	struct timeval tv;

	if (fd == RC_INVALID_SOCK)
		return -1;
	FD_ZERO(&rs);
	FD_ZERO(&ws);
	if (want_write)
		FD_SET(fd, &ws);
	else
		FD_SET(fd, &rs);
	tv.tv_sec = ms / 1000;
	tv.tv_usec = (ms % 1000) * 1000;
	return select((int)fd + 1, want_write ? NULL : &rs,
		      want_write ? &ws : NULL, NULL, &tv);
}

/* ---- BIO：把 mbedtls 挂到已有的阻塞 socket 上 ---- */

static int rc_tls_tx(void *ctx, const unsigned char *buf, size_t len)
{
	rc_sock_t fd = (rc_sock_t)(intptr_t)ctx;
	int n = (int)send(fd, (const char *)buf, (int)len, 0);
	if (n < 0) {
#ifdef _WIN32
		if (WSAGetLastError() == WSAEWOULDBLOCK)
			return MBEDTLS_ERR_SSL_WANT_WRITE;
#else
		if (errno == EAGAIN || errno == EWOULDBLOCK)
			return MBEDTLS_ERR_SSL_WANT_WRITE;
#endif
		return MBEDTLS_ERR_NET_SEND_FAILED;
	}
	return n;
}

static int rc_tls_rx(void *ctx, unsigned char *buf, size_t len)
{
	rc_sock_t fd = (rc_sock_t)(intptr_t)ctx;
	int n = (int)recv(fd, (char *)buf, (int)len, 0);
	if (n < 0) {
#ifdef _WIN32
		if (WSAGetLastError() == WSAEWOULDBLOCK)
			return MBEDTLS_ERR_SSL_WANT_READ;
#else
		if (errno == EAGAIN || errno == EWOULDBLOCK)
			return MBEDTLS_ERR_SSL_WANT_READ;
#endif
		return MBEDTLS_ERR_NET_RECV_FAILED;
	}
	if (n == 0)
		return MBEDTLS_ERR_NET_CONN_RESET; /* peer closed：必须当致命错，
						      报 WANT_READ 会让上层自旋 */
	return n;
}

/* ---- 证书指纹校验（pinning） ---- */

/* mbedTLS 3.x 在 authmode=REQUIRED 且 ca_chain 为空时，报到的是
 * BAD_HS_SERVER_HELLO(-0x7680)，看着像协议问题其实是「没设 CA 却要求验证」。
 * 这里改成行业标准做法：握手阶段不校验证书链（VERIFY_NONE），握手成功后
 * 取出对端叶子证书自己算 SHA-256，和配对时拿到的 cert= 逐字比对，
 * 不一致就把这条连接判死 —— 中间人没有服务端私钥，伪造不出同一张证书。 */
static int rc_tls_pin(mbedtls_ssl_context *ssl, const char *expect)
{
	const mbedtls_x509_crt *peer = mbedtls_ssl_get_peer_cert(ssl);
	unsigned char d[32];
	char hex[80];
	int i;

	if (!peer || !peer->raw.p || peer->raw.len == 0) {
		blog(LOG_ERROR, "[remote-camera][TLS] 对端没给证书，拒绝");
		return -1;
	}
	mbedtls_sha256(peer->raw.p, peer->raw.len, d, 0);
	for (i = 0; i < 32; i++)
		snprintf(hex + i * 2, 3, "%02x", d[i]);
	hex[64] = 0;

	if (!expect || !*expect || strcasecmp(hex, expect) != 0) {
		blog(LOG_ERROR,
		     "[remote-camera][TLS] 证书指纹不匹配！\n  期望 %s\n  实际 %s",
		     expect ? expect : "(空)", hex);
		return -1;
	}
	return 0;
}

/* ---- 从 apppair.txt 读 cert= ---- */

static bool rc_pair_cert(char *out, size_t out_sz)
{
	char path[512];
	const char *appdata = getenv("APPDATA");
	const char *home = getenv("HOME");
	out[0] = 0;

	if (appdata && *appdata) {
		snprintf(path, sizeof path,
			 "%s\\obs-studio\\plugins\\remote-camera\\apppair.txt", appdata);
	} else if (home && *home) {
		snprintf(path, sizeof path,
			 "%s/.config/obs-studio/plugins/remote-camera/apppair.txt", home);
	} else {
		return false;
	}
	FILE *f = fopen(path, "rb");
	if (!f) return false;
	char buf[1024];
	size_t n = fread(buf, 1, sizeof(buf) - 1, f);
	fclose(f);
	buf[n] = 0;
	char *c = strstr(buf, "cert=");
	if (!c) return false;
	c += 5;
	size_t o = 0;
	while (*c && *c != '\n' && *c != '\r' && *c != ' ' && o + 1 < out_sz)
		out[o++] = *c++;
	out[o] = 0;
	return o > 0;
}

/* ---- 连接上 TLS ---- */

static bool rc_tls_attach(rc_sock_t fd, const char *host)
{
	struct rc_tls_slot *s = NULL;
	char cert[80];
	int i, rc;

	if (!rc_pair_cert(cert, sizeof cert)) {
		blog(LOG_WARNING,
		     "[remote-camera][TLS] apppair.txt 里没有 cert=，拒绝走 HTTPS"
		     "（先做一次配对，服务端会下发证书指纹）");
		rc_tls_reason("还没配对：apppair.txt 里没有证书指纹，装上配对码点「立即配对」");
		return false;
	}

	pthread_mutex_lock(&g_tls_lock);
	/* 先清掉占着同一个 fd 号的旧槽：连接反复重连时 fd 会被内核复用，
	   旧槽没摘干净就会让 rc_io_* 查到错的那个 ssl —— 请求被写进别人的
	   会话里（比如视频流），看着像"发出去了但服务端不回"。 */
	for (i = 0; i < RC_TLS_SLOTS; i++) {
		if (g_tls[i].used && g_tls[i].fd == fd) {
			mbedtls_ssl_free(&g_tls[i].ssl);
			mbedtls_x509_crt_free(&g_tls[i].ca);
			mbedtls_ssl_config_free(&g_tls[i].conf);
			mbedtls_ctr_drbg_free(&g_tls[i].drbg);
			mbedtls_entropy_free(&g_tls[i].ent);
			g_tls[i].used = false;
			g_tls[i].fd = RC_INVALID_SOCK;
		}
	}
	for (i = 0; i < RC_TLS_SLOTS; i++) {
		if (!g_tls[i].used) {
			s = &g_tls[i];
			s->used = true;
			s->fd = fd;
			break;
		}
	}
	if (!s) {
		/* 全被占住：淘汰最老的一个槽。以前直接报"槽位耗尽"返回失败，
		   多源同时拉流（视频+音频+日志，两路就是好几条）时第二路永远连不上，
		   OBS 里第二个源一直黑屏。 */
		uint64_t oldest = 0;
		for (i = 0; i < RC_TLS_SLOTS; i++) {
			if (!s || g_tls[i].at < oldest) {
				oldest = g_tls[i].at;
				s = &g_tls[i];
			}
		}
		if (s) {
			blog(LOG_WARNING, "[remote-camera][TLS] 槽位已满，回收最老的 slot=%d（fd=%d）",
			     (int)(s - g_tls), (int)s->fd);
			mbedtls_ssl_close_notify(&s->ssl);
			mbedtls_x509_crt_free(&s->ca);
			mbedtls_ssl_config_free(&s->conf);
			mbedtls_ctr_drbg_free(&s->drbg);
			mbedtls_entropy_free(&s->ent);
			mbedtls_ssl_free(&s->ssl);
		}
	}
	pthread_mutex_unlock(&g_tls_lock);
	if (!s) {
		blog(LOG_ERROR, "[remote-camera][TLS] 槽位耗尽");
		return false;
	}
	s->at = os_gettime_ns();

	s->fd = fd;
	snprintf(s->host, sizeof s->host, "%s", host);
	mbedtls_ssl_init(&s->ssl);
	mbedtls_ssl_config_init(&s->conf);
	mbedtls_ctr_drbg_init(&s->drbg);
	mbedtls_entropy_init(&s->ent);
	mbedtls_x509_crt_init(&s->ca);

	if (mbedtls_ctr_drbg_seed(&s->drbg, mbedtls_entropy_func, &s->ent,
				  (const unsigned char *)"rc-tls", 6) != 0) {
		goto fail;
	}
	if (mbedtls_ssl_config_defaults(&s->conf, MBEDTLS_SSL_IS_CLIENT,
					MBEDTLS_SSL_TRANSPORT_STREAM,
					MBEDTLS_SSL_PRESET_DEFAULT) != 0) {
		goto fail;
	}
	mbedtls_ssl_conf_authmode(&s->conf, MBEDTLS_SSL_VERIFY_NONE);
	mbedtls_ssl_conf_rng(&s->conf, mbedtls_ctr_drbg_random, &s->drbg);
	/* 服务端（Java SSLContext("TLSv1.2")）只开 TLS 1.2，而 mbedTLS 3.6 若编译时
	 * 启用了 TLS 1.3，客户端会在 supported_versions 里声明 1.3，服务端回 1.2 的
	 * ServerHello 后mbedTLS 直接 BAD_HS_SERVER_HELLO（-0x7680）。这里把上限锁到
	 * 1.2：3.x 用 conf_max_tls_version，2.28 用 conf_max_version。 */
#if defined(MBEDTLS_SSL_PROTO_TLS1_3)
	mbedtls_ssl_conf_max_tls_version(&s->conf, MBEDTLS_SSL_VERSION_TLS1_2);
#else
	mbedtls_ssl_conf_max_version(&s->conf, MBEDTLS_SSL_MAJOR_VERSION_3,
				     MBEDTLS_SSL_MINOR_VERSION_3);
#endif

	if (mbedtls_ssl_setup(&s->ssl, &s->conf) != 0)
		goto fail;
	mbedtls_ssl_set_hostname(&s->ssl, host);
	mbedtls_ssl_set_bio(&s->ssl, (void *)(intptr_t)fd, rc_tls_tx, rc_tls_rx, NULL);

	/* 4s 死线：握手必须能失败，否则一次半死连接就把线程永久挂住 */
	uint64_t hs_dl = os_gettime_ns() + 4000000000ULL;
	while ((rc = mbedtls_ssl_handshake(&s->ssl)) != 0) {
		if (rc == MBEDTLS_ERR_SSL_WANT_READ || rc == MBEDTLS_ERR_SSL_WANT_WRITE) {
			if (os_gettime_ns() > hs_dl) {
				blog(LOG_ERROR, "[remote-camera][TLS] 握手超时 4s"
						"（fd=%d，对端不回包）", (int)fd);
				rc_tls_reason("TLS 握手超时 4 秒（对端不回包，地址/端口对不对？）");
				goto fail;
			}
			rc_tls_wait(fd, rc == MBEDTLS_ERR_SSL_WANT_WRITE, 50);
			continue;
		}
		blog(LOG_ERROR, "[remote-camera][TLS] 握手失败 -0x%04x", -rc);
		{
			char m[120];
			snprintf(m, sizeof m, "TLS 握手失败 -0x%04x（%s）", -rc,
				 rc == -0x2700 ? "证书校验没过" : "见 OBS 日志 [TLS] 行");
			rc_tls_reason(m);
		}
		goto fail;
	}

	if (rc_tls_pin(&s->ssl, cert) != 0)
		goto fail;

	blog(LOG_INFO, "[remote-camera][TLS] 已与 %s 建立 %s（证书指纹 %s… pinning 通过）slot=%d fd=%d",
	     host, mbedtls_ssl_get_version(&s->ssl), cert,
	     (int)(s - g_tls), (int)fd);
	return true;

fail:
	mbedtls_x509_crt_free(&s->ca);
	mbedtls_ssl_config_free(&s->conf);
	mbedtls_ctr_drbg_free(&s->drbg);
	mbedtls_entropy_free(&s->ent);
	mbedtls_ssl_free(&s->ssl);
	s->used = false;
	return false;
}

static struct rc_tls_slot *rc_tls_find(rc_sock_t fd)
{
	int i;
	for (i = 0; i < RC_TLS_SLOTS; i++) {
		if (g_tls[i].used && g_tls[i].fd == fd)
			return &g_tls[i];
	}
	return NULL;
}

static void rc_tls_detach(rc_sock_t fd)
{
	struct rc_tls_slot *s;
	pthread_mutex_lock(&g_tls_lock);
	s = rc_tls_find(fd);
	if (s) {
		mbedtls_ssl_close_notify(&s->ssl);
		mbedtls_x509_crt_free(&s->ca);
		mbedtls_ssl_config_free(&s->conf);
		mbedtls_ctr_drbg_free(&s->drbg);
		mbedtls_entropy_free(&s->ent);
		mbedtls_ssl_free(&s->ssl);
		s->fd = RC_INVALID_SOCK;
		s->used = false;
	}
	pthread_mutex_unlock(&g_tls_lock);
}

/* ---- 统一的读写入口：TLS / 明文透明 ---- */

static rc_ssize_t rc_io_rd(rc_sock_t fd, void *buf, size_t len)
{
	struct rc_tls_slot *s;
	int n;

	pthread_mutex_lock(&g_tls_lock);
	s = rc_tls_find(fd);
	pthread_mutex_unlock(&g_tls_lock);
	if (!s)
		return recv(fd, (char *)buf, (int)len, 0);

	uint64_t rd_dl = os_gettime_ns() + 3000000000ULL;
	while (1) {
		n = mbedtls_ssl_read(&s->ssl, (unsigned char *)buf, len);
		if (n == MBEDTLS_ERR_SSL_WANT_READ || n == MBEDTLS_ERR_SSL_WANT_WRITE) {
			if (os_gettime_ns() > rd_dl)
				return -1; /* 3s 无数据：交给上层当连接失效 */
			rc_tls_wait(fd, n == MBEDTLS_ERR_SSL_WANT_WRITE, 50);
			continue;
		}
		if (n == MBEDTLS_ERR_SSL_PEER_CLOSE_NOTIFY)
			return 0;
		if (n == MBEDTLS_ERR_NET_CONN_RESET)
			return 0; /* 对端直接断：按 EOF 处理，别当异常刷屏 */
		if (n < 0)
			return -1;
		return n;
	}
}

static rc_ssize_t rc_io_wr(rc_sock_t fd, const void *buf, size_t len)
{
	struct rc_tls_slot *s;
	int n;

	pthread_mutex_lock(&g_tls_lock);
	s = rc_tls_find(fd);
	pthread_mutex_unlock(&g_tls_lock);
	if (!s)
		return send(fd, (const char *)buf, (int)len, RC_SEND_FLAGS);

	uint64_t wr_dl = os_gettime_ns() + 3000000000ULL;
	while (1) {
		n = mbedtls_ssl_write(&s->ssl, (const unsigned char *)buf, len);
		if (n == MBEDTLS_ERR_SSL_WANT_READ || n == MBEDTLS_ERR_SSL_WANT_WRITE) {
			if (os_gettime_ns() > wr_dl)
				return -1;
			rc_tls_wait(fd, n == MBEDTLS_ERR_SSL_WANT_WRITE, 50);
			continue;
		}
		if (n < 0)
			return -1;
		return n;
	}
}

#endif /* RC_NO_TLS */
