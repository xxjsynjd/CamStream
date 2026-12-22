/*
 * 配对（/api/pair）界面与落盘：把配对码换成 app / key / cert 写进 apppair.txt
 *
 * 背景：走 HTTPS 时插件必须知道服务端的证书指纹（apppair.txt 的 cert= 行），
 * 否则会直接拒绝建链（"apppair.txt 里没有 cert="）。而手机上那张证书是自签的，
 * 只能靠一次配对把指纹取回来。
 *
 * 做法：配对码由服务端 /api/pair 接口兑换，返回三行纯文本：
 *     app=<APP ID>
 *     key=<base64 32 字节>
 *     cert=<SHA-256 指纹>
 * 这里用系统 curl（Termux / Windows 10+ 都自带）去取，避免插件再写一套 TLS 代码：
 *     curl -s -k "https://<host>:<port>/api/pair?app=..&pair=.."
 */

static void rc_pair_file_path(char *out, size_t sz)
{
	const char *appdata = getenv("APPDATA");
	const char *home = getenv("HOME");
	if (appdata && *appdata) {
		snprintf(out, sz,
			 "%s\\obs-studio\\plugins\\remote-camera\\apppair.txt",
			 appdata);
	} else if (home && *home) {
		snprintf(out, sz,
			 "%s/.config/obs-studio/plugins/remote-camera/apppair.txt",
			 home);
	} else {
		out[0] = 0;
	}
}

static bool rc_pair_file_write(const char *app, const char *key,
			       const char *cert)
{
	char path[512];
	rc_pair_file_path(path, sizeof path);
	if (!path[0])
		return false;

	/* 目录可能还不存在（插件设置目录首次使用时没有） */
	char dir[512];
	snprintf(dir, sizeof dir, "%s", path);
	char *slash = strrchr(dir, '/');
#ifdef _WIN32
	char *bslash = strrchr(dir, '\\');
	if (!slash || (bslash && bslash > slash))
		slash = bslash;
#endif
	if (slash) {
		*slash = 0;
		char cmd[600];
#ifdef _WIN32
		snprintf(cmd, sizeof cmd, "if not exist \"%s\" mkdir \"%s\"", dir, dir);
#else
		snprintf(cmd, sizeof cmd, "mkdir -p '%s' 2>/dev/null", dir);
#endif
		if (system(cmd) != 0) { /* 建目录失败也继续试写，写不进去会报 fopen 失败 */
		}
	}

	FILE *f = fopen(path, "wb");
	if (!f) {
		blog(LOG_ERROR, "[remote-camera] 配对文件写不进去：%s", path);
		return false;
	}
	fprintf(f, "app=%s\nkey=%s\ncert=%s\n", app, key, cert);
	fclose(f);
	blog(LOG_INFO, "[remote-camera] 配对已保存：%s（app=%s cert=%s）", path,
	     app, cert);
	return true;
}

/* 返回是否成功；msg 里给一句人话结果 */
static bool rc_pair_do(struct rc_data *ctx, const char *code, char *msg,
		       size_t msg_sz)
{
	char host[128] = {0}, path[256] = {0};
	int port = 8080;
	bool is_http = true, tls = false;

	if (!code || !*code) {
		snprintf(msg, msg_sz, "配对码为空：先在手机上打开 APP/网页，看那 6 位数字");
		return false;
	}

	/* rc_parse_url 成功返回 0、失败返回 -1。这里原来写成 !rc_parse_url(...)，
	   等于"解析成功就报错"——配对从发版起一次都没成功过。 */
	if (rc_parse_url(ctx->url, &is_http, &tls, host, sizeof host, &port,
			 path, sizeof path) != 0 || port <= 0) {
		snprintf(msg, msg_sz, "服务端地址解析不出来：%s", ctx->url);
		return false;
	}
	/* 明文口（主口-1）也能配，但配对下发的是 HTTPS 用的指纹，统一走 +1 的那一口 */
	if (!tls) {
		port = (port == 8079) ? 8080 : port;
	}

	char app_id[96];
	snprintf(app_id, sizeof app_id, "obs-remote-camera");
	/* 引号必须按平台分：
	 *   POSIX 下用单引号没问题；Windows 的 cmd.exe 不认单引号，而且 URL 里的
	 *   & 会被当成命令分隔符（'a&b' 会被拆成两条命令）——必须用双引号包住，
	 *   重定向也换成 2>NUL。这一条不改，Windows 上配对永远是「没拿到响应」。 */
	char url[640], cmd[1024];
	snprintf(url, sizeof url,
		 "https://%s:%d/api/pair?app=%s&pair=%s", host, port, app_id, code);
#ifdef _WIN32
	snprintf(cmd, sizeof cmd, "curl -s -k --max-time 10 \"%s\" 2>NUL", url);
#else
	snprintf(cmd, sizeof cmd, "curl -s -k --max-time 10 '%s' 2>/dev/null", url);
#endif

	FILE *p = popen(cmd, "r");
	if (!p) {
		snprintf(msg, msg_sz, "调不起 curl：确认系统里有 curl（Termux: pkg install curl）");
		return false;
	}
	char buf[1024];
	size_t n = fread(buf, 1, sizeof(buf) - 1, p);
	pclose(p);
	if (n == 0) {
		/* HTTPS 没响应时退回明文口（服务端两个端口共用同一套路由）：
		   自签证书还没拿到指纹时，明文口是唯一能走通的路。 */
		if (port > 1) {
			char url2[640], cmd2[1024];
			snprintf(url2, sizeof url2,
				 "http://%s:%d/api/pair?app=%s&pair=%s", host,
				 port - 1, app_id, code);
#ifdef _WIN32
			snprintf(cmd2, sizeof cmd2,
				 "curl -s --max-time 10 \"%s\" 2>NUL", url2);
#else
			snprintf(cmd2, sizeof cmd2,
				 "curl -s --max-time 10 '%s' 2>/dev/null", url2);
#endif
			blog(LOG_INFO,
			     "[remote-camera] HTTPS 没响应，改走明文口：%s", url2);
			FILE *q = popen(cmd2, "r");
			if (q) {
				n = fread(buf, 1, sizeof(buf) - 1, q);
				pclose(q);
				buf[n] = 0;
			}
		}
		if (n == 0) {
			snprintf(msg, msg_sz,
				 "没拿到响应：%s:%d 和明文口都连不上，或配对码已过期（手机上看新的 6 位）",
				 host, port);
			return false;
		}
	}
	buf[n] = 0;

	if (strstr(buf, "pair code required") || strstr(buf, "pair failed") ||
	    strstr(buf, "local network only")) {
		snprintf(msg, msg_sz, "服务端拒绝：%s", buf);
		return false;
	}

	char *ka = strstr(buf, "key=");
	char *ca = strstr(buf, "cert=");
	char *aa = strstr(buf, "app=");
	if (!ka || !ca) {
		snprintf(msg, msg_sz, "响应看不懂：%.200s", buf);
		return false;
	}

	char key[128] = {0}, cert[128] = {0}, app[128] = {0};
	ka += 4;
	size_t i = 0;
	while (ka[i] && ka[i] != '\n' && ka[i] != '\r' && i + 1 < sizeof key)
		key[i] = ka[i], i++;
	i = 0;
	ca += 5;
	while (ca[i] && ca[i] != '\n' && ca[i] != '\r' && i + 1 < sizeof cert)
		cert[i] = ca[i], i++;
	if (aa) {
		aa += 4;
		i = 0;
		while (aa[i] && aa[i] != '\n' && aa[i] != '\r' && i + 1 < sizeof app)
			app[i] = aa[i], i++;
	}
	if (!app[0])
		snprintf(app, sizeof app, "%s", app_id);

	if (!rc_pair_file_write(app, key, cert)) {
		snprintf(msg, msg_sz, "配对拿到了，但 apppair.txt 写不进去（看 OBS 日志）");
		return false;
	}

	snprintf(msg, msg_sz, "配对成功：app=%s，证书指纹已记录（可直接用 https://%s:%d/video）",
		 app, host, port);
	blog(LOG_INFO, "[remote-camera] 配对成功：app=%s cert=%s", app, cert);
	return true;
}

/* 把设置里的配对码用掉：成功则顺手把地址切到 https 主口 */
static bool rc_pair_apply(struct rc_data *ctx, obs_data_t *settings,
			  const char *code)
{
	char msg[512] = {0};
	if (rc_pair_do(ctx, code, msg, sizeof msg)) {
		blog(LOG_INFO, "[remote-camera] %s", msg);

		char host[128] = {0}, path[256] = {0};
		int port = 8080;
		bool is_http = true, tls = false;
		/* 同上：成功是 0，原来这里写成 if (rc_parse_url(...)) → 永远不进，
		   配对成功后地址也不会自动切到 https。 */
		if (rc_parse_url(ctx->url, &is_http, &tls, host, sizeof host, &port,
				 path, sizeof path) == 0) {
			char u[512];
			snprintf(u, sizeof u, "https://%s:%d/video", host,
				 port == 8079 ? 8080 : port);
			obs_data_set_string(settings, "url", u);
			snprintf(ctx->url, sizeof ctx->url, "%s", u);
			snprintf(u, sizeof u, "https://%s:%d", host,
				 port == 8079 ? 8080 : port);
			obs_data_set_string(settings, "audio_url", u);
			snprintf(ctx->audio_url, sizeof ctx->audio_url, "%s", u);
			blog(LOG_INFO, "[remote-camera] 地址已切到 %s",
			     ctx->url);
			if (ctx->audio_thread_valid)
				rc_kill_audio(ctx);
			/* 地址换了必须打断现有连接并让线程重连，否则还挂在旧 socket 上 */
			pthread_mutex_lock(&ctx->lock);
			ctx->gen++;
			pthread_mutex_unlock(&ctx->lock);
			rc_kill_fd(ctx, false);
		}
		return true;
	}
	/* 失败就把输入框里的码清掉：留着的话每次 update 都拿这个旧码再打一次，
	   服务端「连续错 5 次」直接作废，后面填对也配不上。 */
	obs_data_set_string(settings, "pair_code", "");
	blog(LOG_WARNING, "[remote-camera] 配对没成：%s", msg);
	{
		char m[240];
		snprintf(m, sizeof m, "配对没成：%s", msg);
		rc_login_msg(m);
	}
	return false;
}
