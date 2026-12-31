/*
 * rc_auth.inc —— 插件侧「配对自证」实现（自包含，不依赖 OpenSSL）
 *
 * 1) 从 apppair.txt 读 APP ID 与 32 字节会话密钥
 *    Windows: %APPDATA%\obs-studio\plugins\remote-camera\apppair.txt
 *    Linux/Termux: $HOME/.config/obs-studio/plugins/remote-camera/apppair.txt
 *    内容两行：app=<包名/证书指纹>  key=<base64 或 64 位 hex>
 *
 * 2) 每次请求生成 X-App-Id + X-App-Sig
 *    sig = HMAC-SHA256(key, app \n path \n ts \n nonce)，ts 秒级、30 秒窗口、nonce 一次性
 *
 * 没配对文件就返回空串：服务端会走「人工授权」老流程，不会把链路弄断。
 */

#include <stdint.h>
#include <time.h>
#include <ctype.h>

/* ---------------- SHA-256 ---------------- */

typedef struct {
	uint32_t h[8];
	uint64_t len;
	unsigned char buf[64];
	uint32_t n;
} rc_sha256;

static const uint32_t RC_K[64] = {
	0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u,
	0x923f82a4u, 0xab1c5ed5u, 0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u,
	0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u, 0xe49b69c1u, 0xefbe4786u,
	0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
	0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u,
	0x06ca6351u, 0x14292967u, 0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u,
	0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u, 0xa2bfe8a1u, 0xa81a664bu,
	0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
	0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au,
	0x5b9cca4fu, 0x682e6ff3u, 0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u,
	0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
};

#define RC_ROTR(x, n) (((x) >> (n)) | ((x) << (32 - (n))))

static void rc_sha_block(rc_sha256 *c, const unsigned char *p)
{
	uint32_t w[64], a, b, d, e, f, g, h, t1, t2, cc;
	int i;

	for (i = 0; i < 16; i++) {
		w[i] = ((uint32_t)p[i * 4] << 24) | ((uint32_t)p[i * 4 + 1] << 16)
		     | ((uint32_t)p[i * 4 + 2] << 8) | (uint32_t)p[i * 4 + 3];
	}
	for (i = 16; i < 64; i++) {
		uint32_t s0 = RC_ROTR(w[i - 15], 7) ^ RC_ROTR(w[i - 15], 18) ^ (w[i - 15] >> 3);
		uint32_t s1 = RC_ROTR(w[i - 2], 17) ^ RC_ROTR(w[i - 2], 19) ^ (w[i - 2] >> 10);
		w[i] = w[i - 16] + s0 + w[i - 7] + s1;
	}

	a = c->h[0]; b = c->h[1]; cc = c->h[2]; d = c->h[3];
	e = c->h[4]; f = c->h[5]; g = c->h[6]; h = c->h[7];

	for (i = 0; i < 64; i++) {
		uint32_t S1 = RC_ROTR(e, 6) ^ RC_ROTR(e, 11) ^ RC_ROTR(e, 25);
		uint32_t ch = (e & f) ^ ((~e) & g);
		uint32_t S0 = RC_ROTR(a, 2) ^ RC_ROTR(a, 13) ^ RC_ROTR(a, 22);
		uint32_t mj = (a & b) ^ (a & cc) ^ (b & cc);
		t1 = h + S1 + ch + RC_K[i] + w[i];
		t2 = S0 + mj;
		h = g; g = f; f = e; e = d + t1;
		d = cc; cc = b; b = a; a = t1 + t2;
	}

	c->h[0] += a; c->h[1] += b; c->h[2] += cc; c->h[3] += d;
	c->h[4] += e; c->h[5] += f; c->h[6] += g; c->h[7] += h;
}

static void rc_sha_init(rc_sha256 *c)
{
	c->h[0] = 0x6a09e667u; c->h[1] = 0xbb67ae85u; c->h[2] = 0x3c6ef372u;
	c->h[3] = 0xa54ff53au; c->h[4] = 0x510e527fu; c->h[5] = 0x9b05688cu;
	c->h[6] = 0x1f83d9abu; c->h[7] = 0x5be0cd19u;
	c->len = 0;
	c->n = 0;
}

static void rc_sha_update(rc_sha256 *c, const void *data, size_t len)
{
	const unsigned char *p = (const unsigned char *)data;
	c->len += (uint64_t)len;

	while (len > 0) {
		uint32_t need = 64 - c->n;
		uint32_t take = len < need ? (uint32_t)len : need;
		memcpy(c->buf + c->n, p, take);
		c->n += take;
		p += take;
		len -= take;
		if (c->n == 64) {
			rc_sha_block(c, c->buf);
			c->n = 0;
		}
	}
}

static void rc_sha_final(rc_sha256 *c, unsigned char out[32])
{
	unsigned char pad[72];
	uint32_t padn = (c->n < 56) ? (56 - c->n) : (120 - c->n);
	uint64_t bits = c->len * 8u;
	int i;

	memset(pad, 0, sizeof(pad));
	pad[0] = 0x80;
	rc_sha_update(c, pad, padn);

	unsigned char lenb[8];
	for (i = 0; i < 8; i++) lenb[i] = (unsigned char)(bits >> (56 - i * 8));
	rc_sha_update(c, lenb, 8);

	for (i = 0; i < 8; i++) {
		out[i * 4]     = (unsigned char)(c->h[i] >> 24);
		out[i * 4 + 1] = (unsigned char)(c->h[i] >> 16);
		out[i * 4 + 2] = (unsigned char)(c->h[i] >> 8);
		out[i * 4 + 3] = (unsigned char)(c->h[i]);
	}
}

static void rc_hmac_sha256(const unsigned char *key, size_t keylen,
			   const void *msg, size_t msglen, unsigned char out[32])
{
	unsigned char k[64], ipad[64], opad[64], tmp[32];
	rc_sha256 c;
	size_t i;

	memset(k, 0, sizeof(k));
	if (keylen > 64) {
		rc_sha256 kc;
		rc_sha_init(&kc);
		rc_sha_update(&kc, key, keylen);
		rc_sha_final(&kc, k);
	} else {
		memcpy(k, key, keylen);
	}
	for (i = 0; i < 64; i++) {
		ipad[i] = (unsigned char)(k[i] ^ 0x36);
		opad[i] = (unsigned char)(k[i] ^ 0x5c);
	}

	rc_sha_init(&c);
	rc_sha_update(&c, ipad, 64);
	rc_sha_update(&c, msg, msglen);
	rc_sha_final(&c, tmp);

	rc_sha_init(&c);
	rc_sha_update(&c, opad, 64);
	rc_sha_update(&c, tmp, 32);
	rc_sha_final(&c, out);
}

/* ---------------- base64 解码 ---------------- */

static int rc_b64_value(char c)
{
	if (c >= 'A' && c <= 'Z') return c - 'A';
	if (c >= 'a' && c <= 'z') return c - 'a' + 26;
	if (c >= '0' && c <= '9') return c - '0' + 52;
	if (c == '+') return 62;
	if (c == '/') return 63;
	return -1;
}

/** 解码到 out（最多 cap 字节）；返回实际字节数，失败返回 -1 */
static int rc_b64_decode(const char *s, unsigned char *out, int cap)
{
	int o = 0;
	unsigned v = 0;
	int bits = 0;
	for (; *s; s++) {
		if (*s == '=' || *s == '\r' || *s == '\n' || *s == ' ' || *s == '\t') continue;
		int d = rc_b64_value(*s);
		if (d < 0) return -1;
		v = (v << 6) | (unsigned)d;
		bits += 6;
		if (bits >= 8) {
			bits -= 8;
			if (o >= cap) return -1;
			out[o++] = (unsigned char)((v >> bits) & 0xff);
		}
	}
	return o;
}

/* ---------------- 配对文件 ---------------- */

/* 64 位 hex 转 32 字节密钥；不是 hex 就按 base64 解
 * 先把空白全部剔掉再判断，避免「hex 里被折行/夹杂空格」和「前后有多余字符」误判。 */
static int rc_key_from_text(const char *t, unsigned char key[32])
{
	char tidy[192];
	size_t n = 0, i;
	for (i = 0; t[i] && n + 1 < sizeof tidy; i++)
		if (!isspace((unsigned char)t[i])) tidy[n++] = t[i];
	tidy[n] = 0;

	if (n == 64) {
		int j;
		for (j = 0; j < 32; j++) {
			unsigned hi, lo;
			char a = tidy[j * 2], b = tidy[j * 2 + 1];
			if (!isxdigit((unsigned char)a) || !isxdigit((unsigned char)b)) return -1;
			hi = (unsigned)(isdigit((unsigned char)a) ? a - '0' : (tolower((unsigned char)a) - 'a' + 10));
			lo = (unsigned)(isdigit((unsigned char)b) ? b - '0' : (tolower((unsigned char)b) - 'a' + 10));
			key[j] = (unsigned char)((hi << 4) | lo);
		}
		return 32;
	}
	int got = rc_b64_decode(tidy, key, 32);
	return got == 32 ? 32 : -1;
}

static bool rc_pair_load(char *app, size_t app_sz, unsigned char key[32])
{
	char path[512];
	const char *appdata = getenv("APPDATA");
	const char *home = getenv("HOME");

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
	if (n == 0) return false;
	buf[n] = 0;

	char *a = strstr(buf, "app=");
	char *k = strstr(buf, "key=");
	if (!a || !k) {
		blog(LOG_WARNING, "[remote-camera] apppair.txt 缺 app= 或 key=");
		return false;
	}
	a += 4;
	size_t o = 0;
	while (*a && *a != '\n' && *a != '\r' && o + 1 < app_sz) app[o++] = *a++;
	app[o] = 0;
	if (o == 0) return false;

	/* key 只取本行：配对文件是 app= / key= / cert= 三行，
	 * 原先把 "key=" 之后的整段（含下一行 cert=）都丢给解析器，
	 * 密钥永远校验不过 → 配对等于白做。 */
	k += 4;
	while (*k == ' ' || *k == '\t') k++;
	char kbuf[256];
	size_t ko = 0;
	while (*k && *k != '\n' && *k != '\r' && ko + 1 < sizeof kbuf) kbuf[ko++] = *k++;
	while (ko > 0 && (kbuf[ko - 1] == ' ' || kbuf[ko - 1] == '\t')) ko--;
	kbuf[ko] = 0;
	if (ko == 0 || rc_key_from_text(kbuf, key) != 32) {
		blog(LOG_WARNING, "[remote-camera] apppair.txt 里的 key 不是 32 字节（读到的 key 长度 %d）",
		     (int)ko);
		return false;
	}
	blog(LOG_INFO, "[remote-camera] 已加载配对身份：%s", app);
	return true;
}

/** 生成 "X-App-Id: ...\r\nX-App-Sig: ...\r\n"；未配对返回空串 */
static const char *rc_pair_headers(const char *path)
{
	static char hdr[512];
	hdr[0] = 0;

	char app[160];
	unsigned char key[32];
	if (!rc_pair_load(app, sizeof app, key)) return hdr;

	long ts = (long)time(NULL);
	char nonce[32];
	static bool seeded = false;
	if (!seeded) {
		srand((unsigned)ts);
		seeded = true;
	}
	snprintf(nonce, sizeof nonce, "%08lx%08x", (unsigned long)ts, (unsigned)rand());

	char msg[640];
	snprintf(msg, sizeof msg, "%s\n%s\n%ld\n%s", app, path, ts, nonce);

	unsigned char mac[32];
	rc_hmac_sha256(key, 32, msg, strlen(msg), mac);

	char hex[80];
	int i;
	for (i = 0; i < 32; i++) snprintf(hex + i * 2, sizeof(hex) - (size_t)i * 2, "%02x", mac[i]);
	hex[64] = 0;

	snprintf(hdr, sizeof hdr,
		 "X-App-Id: %s\r\nX-App-Sig: ts=%ld;nonce=%s;sig=%s\r\n", app, ts, nonce, hex);
	return hdr;
}
