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

#ifdef _WIN32
#  ifndef strcasecmp
#    define strcasecmp _stricmp
#  endif
#endif

#define RC_TLS_SLOTS 8

struct rc_tls_slot {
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
		return MBEDTLS_ERR_SSL_WANT_READ; /* peer closed，交给上层判 0 长度 */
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
		return false;
	}

	pthread_mutex_lock(&g_tls_lock);
	for (i = 0; i < RC_TLS_SLOTS; i++) {
		if (!g_tls[i].used) {
			s = &g_tls[i];
			s->used = true;
			break;
		}
	}
	pthread_mutex_unlock(&g_tls_lock);
	if (!s) {
		blog(LOG_ERROR, "[remote-camera][TLS] 槽位耗尽");
		return false;
	}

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

	while ((rc = mbedtls_ssl_handshake(&s->ssl)) != 0) {
		if (rc == MBEDTLS_ERR_SSL_WANT_READ || rc == MBEDTLS_ERR_SSL_WANT_WRITE)
			continue;
		blog(LOG_ERROR, "[remote-camera][TLS] 握手失败 -0x%04x", -rc);
		goto fail;
	}

	if (rc_tls_pin(&s->ssl, cert) != 0)
		goto fail;

	blog(LOG_INFO, "[remote-camera][TLS] 已与 %s 建立 %s（证书指纹 %s… pinning 通过）",
	     host, mbedtls_ssl_get_version(&s->ssl), cert);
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

	while (1) {
		n = mbedtls_ssl_read(&s->ssl, (unsigned char *)buf, len);
		if (n == MBEDTLS_ERR_SSL_WANT_READ || n == MBEDTLS_ERR_SSL_WANT_WRITE)
			continue;
		if (n == MBEDTLS_ERR_SSL_PEER_CLOSE_NOTIFY)
			return 0;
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

	while (1) {
		n = mbedtls_ssl_write(&s->ssl, (const unsigned char *)buf, len);
		if (n == MBEDTLS_ERR_SSL_WANT_READ || n == MBEDTLS_ERR_SSL_WANT_WRITE)
			continue;
		if (n < 0)
			return -1;
		return n;
	}
}

#endif /* RC_NO_TLS */
