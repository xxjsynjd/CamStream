package com.xxjsynjd.remotecam;

import java.util.HashMap;
import java.util.Locale;

/**
 * 界面多语言：中文 / English / Русский / Français / 日本語 / Deutsch / Español / Português。
 * 跟随系统语言，认不出就退回英文。不依赖 res/values，避免打包资源适配。
 */
public final class L {

    public static final int ZH = 0, EN = 1, RU = 2, FR = 3, JA = 4, DE = 5, ES = 6, PT = 7;
    public static final String[] CODES = {"zh", "en", "ru", "fr", "ja", "de", "es", "pt"};

    private static final HashMap<String, String[]> M = new HashMap<String, String[]>();

    static {
        M.put("mmMode", new String[]{"多视频源时使用","When the scene has several video sources","Когда в сцене несколько видеоисточников","Quand la scène a plusieurs sources vidéo","シーンに複数の映像ソースがあるとき","Bei mehreren Videoquellen in der Szene","Cuando la escena tiene varias fuentes de vídeo","Quando a cena tem várias fontes de vídeo"});
        M.put("mmScene", new String[]{"场景模式","Scene mode","Режим сцены","Mode scène","シーンモード","Szenenmodus","Modo escena","Modo cena"});
        M.put("mmSingle", new String[]{"单信号模式","Single-signal mode","Режим одного сигнала","Mode signal unique","単信号モード","Einzelsignalmodus","Modo señal única","Modo sinal único"});
        M.put("npVideo", new String[]{
            "在视频画面中显示歌曲信息",
            "Show track info on the video",
            "Показывать сведения о треке на видео",
            "Afficher les infos du titre sur la vidéo",
            "映像に曲情報を表示",
            "Titelinfo im Video anzeigen",
            "Mostrar datos de la canción en el vídeo",
            "Mostrar dados da música no vídeo"});

        M.put("npVideoHint", new String[]{
            "开着的时候，歌名、艺术家、专辑和封面直接画进 /video 的画面里，推流和录屏不用再叠一层浏览器源；代价是每帧多一次解码加编码，帧率和画质会略降一点。关掉就回到直转原始帧。",
            "When on, the title, artist, album and cover are drawn into the /video frames themselves — no extra browser source needed for streaming or recording. The cost is one decode plus encode per frame, so fps and quality drop slightly. Turn it off for raw pass-through.",
            "Если включено, название, исполнитель, альбом и обложка рисуются прямо в кадрах /video — отдельный браузерный источник не нужен. За это платим декодированием и кодированием каждого кадра, поэтому fps и качество чуть ниже. Выключите для прямой передачи.",
            "Activé, le titre, l’artiste, l’album et la pochette sont dessinés dans les images /video — plus besoin de source navigateur pour diffuser ou enregistrer. En contrepartie, un décodage et un encodage par image : fps et qualité légèrement en baisse. Désactivez pour le passage brut.",
            "オンのとき、曲名・アーティスト・アルバム・ジャケットを /video のフレームに直接描きます。配信や録画でブラウザソースを重ねる必要はありません。代わりにフレームごとにデコードとエンコードが入るため、fps と画質は少し下がります。オフにすると生フレームのままです。",
            "Ist das an, werden Titel, Interpret, Album und Cover direkt in die /video-Bilder gezeichnet – eine zusätzliche Browser-Quelle ist nicht nötig. Dafür wird jedes Bild dekodiert und neu kodiert, fps und Qualität sinken etwas. Aus = unbearbeitete Durchleitung.",
            "Activado, el título, artista, álbum y portada se dibujan en los fotogramas de /video: no hace falta una fuente de navegador para emitir o grabar. A cambio, cada fotograma se decodifica y codifica, así que bajan un poco los fps y la calidad. Desactívalo para el paso directo.",
            "Ligado, título, artista, álbum e capa são desenhados nos quadros do /video — não precisa de fonte de navegador para transmitir ou gravar. Em troca, cada quadro é decodificado e recodificado, então fps e qualidade caem um pouco. Desligue para repasse direto."});

        M.put("mmHint", new String[]{"单信号模式下，网页端与 OBS 插件的「设备」下拉里会多出场景里的每一路信号，选哪一路就只看哪一路（只影响该客户端，不改服务端输出）。","In single-signal mode the device dropdown in the web console and the OBS plugin also lists every source in the scene; picking one shows only that source for that client, without changing the server output.","В режиме одного сигнала в списке «устройств» веб-консоли и плагина OBS появятся все источники сцены; выбранный показывается только этому клиенту и не меняет вывод сервера.","En mode signal unique, la liste « appareil » de la console web et du plugin OBS affiche chaque source de la scène ; la source choisie n’est vue que par ce client, sans changer la sortie du serveur.","単信号モードでは、Web コンソールと OBS プラグインの「デバイス」一覧にシーン内の各ソースが並びます。選んだものだけがそのクライアントに表示され、サーバー側の出力は変わりません。","Im Einzelsignalmodus listet das Geräte-Menü von Web-Konsole und OBS-Plugin jede Quelle der Szene; die gewählte Quelle sieht nur dieser Client, die Serverausgabe bleibt gleich.","En modo señal única, el desplegable de dispositivos de la consola web y del plugin de OBS lista cada fuente de la escena; la elegida solo la ve ese cliente, sin cambiar la salida del servidor.","No modo sinal único, a lista de dispositivos da consola web e do plugin do OBS mostra cada fonte da cena; a escolhida aparece só para esse cliente, sem mudar a saída do servidor."});
        M.put("sub", new String[]{"手机摄像头 → 局域网 MJPEG 服务\nOBS 的「Camera Streaming Service」源直接拉这个地址\n\n作者：沈诗淳（xxjsynjd）","Phone camera → LAN MJPEG service\nAdd the \"Camera Streaming Service\" source in OBS and pull this address\n\nAuthor: 沈诗淳 (xxjsynjd)","Камера телефона → MJPEG-сервис в локальной сети\nВ OBS добавьте источник «Camera Streaming Service» и укажите этот адрес\n\nАвтор: 沈诗淳 (xxjsynjd)","Caméra du téléphone → service MJPEG sur le réseau local\nDans OBS, ajoutez la source « Camera Streaming Service » et pointez vers cette adresse\n\nAuteur : 沈诗淳 (xxjsynjd)","スマホのカメラ → LAN 内 MJPEG 配信\nOBS で「Camera Streaming Service」ソースを追加し、このアドレスを指定\n\n作者：沈诗淳（xxjsynjd）","Handykamera → MJPEG-Dienst im lokalen Netz\nIn OBS die Quelle „Camera Streaming Service“ hinzufügen und diese Adresse eintragen\n\nAutor: 沈诗淳 (xxjsynjd)","Cámara del móvil → servicio MJPEG en la red local\nEn OBS añade la fuente «Camera Streaming Service» y apunta a esta dirección\n\nAutor: 沈诗淳 (xxjsynjd)","Câmera do celular → serviço MJPEG na rede local\nNo OBS, adicione a fonte «Camera Streaming Service» e aponte para este endereço\n\nAutor: 沈诗淳 (xxjsynjd)"});
        M.put("start", new String[]{"启动服务","Start service","Запустить","Démarrer","開始","Starten","Iniciar","Iniciar"});
        M.put("openConsole", new String[]{"在浏览器打开管理界面","Open console in browser","Открыть консоль в браузере","Ouvrir la console dans le navigateur","ブラウザでコンソールを開く","Konsole im Browser öffnen","Abrir consola en el navegador","Abrir console no navegador"});
        M.put("checkUpdate", new String[]{"检查更新","Check for updates","Проверить обновления","Vérifier les mises à jour","アップデートを確認","Nach Updates suchen","Buscar actualizaciones","Verificar atualizações"});
        M.put("grantSd", new String[]{"授权写入 SD 卡","Grant SD card write","Разрешить запись на SD","Autoriser l’écriture sur la carte SD","SD カードへの書き込みを許可","SD-Schreibzugriff erlauben","Permitir escritura en SD","Permitir gravação no SD"});
        M.put("sdNoNeed", new String[]{"该版本系统不需要单独授权，日志已在 /sdcard/CamStream/","This Android version needs no extra grant; logs are in /sdcard/CamStream/","Эта версия Android не требует отдельного разрешения — журнал уже в /sdcard/CamStream/","Cette version d’Android ne demande aucune autorisation supplémentaire ; les journaux sont dans /sdcard/CamStream/","この Android バージョンでは個別の許可は不要です。ログは /sdcard/CamStream/ にあります","Diese Android-Version braucht keine zusätzliche Freigabe; Logs liegen in /sdcard/CamStream/","Esta versión de Android no necesita permiso adicional; los registros están en /sdcard/CamStream/","Esta versão do Android não exige permissão extra; os logs ficam em /sdcard/CamStream/"});
        M.put("hint", new String[]{"\n管理界面里可以改分辨率、切前后摄、看实时帧率和在线客户端；参数改完立刻生效，不用重启。\n日志与崩溃堆栈会写到 /sdcard/CamStream/camstream.log，没授权时退回应用目录。\n更新从本项目的 GitHub、Gitee、极狐 GitLab、AtomGit 四个发行版平台拉取，取版本号最高的那个。","\nThe console lets you change resolution, switch cameras, watch FPS and clients; changes take effect immediately.\nLogs and crash traces go to /sdcard/CamStream/camstream.log, falling back to the app directory without the grant.\nUpdates come from this project's releases on GitHub, Gitee, Jihu GitLab and AtomGit; the highest version wins.","\nВ консоли можно менять разрешение, переключать камеры, смотреть кадр/с и число клиентов; изменения применяются сразу, перезапуск не нужен.\nЖурнал и стек падения пишутся в /sdcard/CamStream/camstream.log, без разрешения — в каталог приложения.\nОбновления берутся из релизов проекта на GitHub, Gitee, Jihu GitLab и AtomGit — выбирается старшая версия.","\nLa console permet de changer la résolution, de basculer entre les caméras, de suivre les i/s et les clients ; les réglages s’appliquent aussitôt, sans redémarrage.\nLes journaux et traces de plantage vont dans /sdcard/CamStream/camstream.log, ou dans le dossier de l’application sans autorisation.\nLes mises à jour viennent des publications du projet sur GitHub, Gitee, Jihu GitLab et AtomGit ; la version la plus haute l’emporte.","\nコンソールで解像度の変更、前面/背面カメラの切り替え、fps とクライアント数の確認ができます。設定は即時反映され、再起動は不要です。\nログとクラッシュトレースは /sdcard/CamStream/camstream.log に書き込まれ、権限がない場合はアプリ領域に退避します。\n更新は GitHub / Gitee / 極狐 GitLab / AtomGit のリリースから取得し、いちばん新しい版を採用します。","\nIn der Konsole lassen sich Auflösung ändern, Kameras wechseln sowie FPS und Clients beobachten; Änderungen wirken sofort, kein Neustart nötig.\nLogs und Absturzspuren gehen nach /sdcard/CamStream/camstream.log, ohne Freigabe in das App-Verzeichnis.\nUpdates kommen aus den Releases des Projekts auf GitHub, Gitee, Jihu GitLab und AtomGit; die höchste Version gewinnt.","\nLa consola permite cambiar la resolución, alternar cámaras y ver los FPS y los clientes; los cambios se aplican al instante, sin reiniciar.\nLos registros y trazas de fallo se escriben en /sdcard/CamStream/camstream.log, o en la carpeta de la app sin permiso.\nLas actualizaciones vienen de las versiones del proyecto en GitHub, Gitee, Jihu GitLab y AtomGit; gana la versión más alta.","\nA consola permite mudar a resolução, alternar câmeras e acompanhar FPS e clientes; as alterações valem na hora, sem reiniciar.\nLogs e rastros de falha vão para /sdcard/CamStream/camstream.log, ou para a pasta do app sem permissão.\nAs atualizações vêm das versões do projeto no GitHub, Gitee, Jihu GitLab e AtomGit; vence a versão mais alta."});
        M.put("noPerm", new String[]{"没有相机权限没法干活","Camera permission is required","Без разрешения на камеру работать нельзя","L’autorisation caméra est indispensable","カメラ権限がないと動作できません","Ohne Kamera-Berechtigung geht es nicht","Sin permiso de cámara no puede funcionar","Sem permissão de câmera não funciona"});
        M.put("stop", new String[]{"停止服务","Stop service","Остановить","Arrêter","停止","Stoppen","Detener","Parar"});
        M.put("running", new String[]{"● 运行中","● Running","● Работает","● En cours","● 実行中","● Läuft","● En ejecución","● Em execução"});
        M.put("obsUrl", new String[]{"OBS 地址：","OBS URL: ","Адрес OBS: ","URL OBS : ","OBS アドレス：","OBS-Adresse: ","Dirección OBS: ","Endereço OBS: "});
        M.put("consoleUrl", new String[]{"管理界面：","Console: ","Консоль: ","Console : ","コンソール：","Konsole: ","Consola: ","Console: "});
        M.put("notRunning", new String[]{"○ 未启动","○ Not running","○ Остановлено","○ Arrêté","○ 停止中","○ Nicht gestartet","○ Detenido","○ Parado"});
        M.put("sdOk", new String[]{"● SD 卡可写：","● SD card writable: ","● Запись на SD разрешена: ","● Carte SD inscriptible : ","● SD カード書き込み可：","● SD-Karte beschreibbar: ","● SD escribible: ","● SD gravável: "});
        M.put("sdNo", new String[]{"○ 未授权 SD 卡，日志现在写 ","○ No SD grant, logs go to ","○ Нет разрешения на SD, журнал пишется в ","○ Pas d’accès SD, journaux dans ","○ SD 未許可、ログは次に書き込み ","○ Keine SD-Freigabe, Logs nach ","○ Sin permiso SD, registros en ","○ Sem permissão de SD, logs em "});
        M.put("checking", new String[]{"正在检查更新…","Checking for updates…","Проверка обновлений…","Vérification des mises à jour…","アップデートを確認中…","Suche nach Updates…","Buscando actualizaciones…","Verificando atualizações…"});
        M.put("checkFailPrefix", new String[]{"检查更新失败：","Update check failed: ","Не удалось проверить обновления: ","Échec de la vérification : ","アップデート確認に失敗：","Update-Prüfung fehlgeschlagen: ","Error al buscar actualizaciones: ","Falha ao verificar atualizações: "});
        M.put("noRelease", new String[]{"仓库里还没有发布版本（Release）","No release published in the repository yet","В репозитории ещё нет ни одного релиза","Aucune version publiée dans le dépôt","リポジトリにまだリリースがありません","Im Repository gibt es noch kein Release","El repositorio aún no tiene ninguna versión","O repositório ainda não tem nenhuma versão"});
        M.put("upToDatePrefix", new String[]{"已是最新版本 v","Already up to date: v","Уже последняя версия: v","Déjà à jour : v","最新バージョンです v","Bereits aktuell: v","Ya está al día: v","Já está atualizado: v"});
        M.put("currentPrefix", new String[]{"当前版本：v","Current: v","Текущая версия: v","Version actuelle : v","現在のバージョン：v","Aktuell: v","Versión actual: v","Versão atual: v"});
        M.put("latestPrefix", new String[]{"最新版本：v","Latest: v","Последняя версия: v","Dernière version : v","最新バージョン：v","Neueste: v","Última versión: v","Última versão: v"});
        M.put("srcPrefix", new String[]{"来源：","From: ","Источник: ","Source : ","取得元：","Quelle: ","Origen: ","Origem: "});
        M.put("srcAllPrefix", new String[]{"各源版本：","Sources: ","Версии по источникам: ","Versions par source : ","各ソースの版：","Quellen: ","Versiones por fuente: ","Versões por fonte: "});
        M.put("mirrorTitle", new String[]{"下载镜像","Download mirror","Зеркало загрузки","Miroir de téléchargement","ダウンロード元","Download-Spiegel","Espejo de descarga","Espelho de download"});
        M.put("autoPick", new String[]{"智能选择下载源（GitHub → Gitee → 极狐 GitLab → AtomGit，取版本号最高的源）","Choose the download source automatically (GitHub → Gitee → Jihu GitLab → AtomGit; highest version wins)","Выбирать источник загрузки автоматически (GitHub → Gitee → Jihu GitLab → AtomGit, берётся старшая версия)","Choisir automatiquement la source de téléchargement (GitHub → Gitee → Jihu GitLab → AtomGit, la version la plus haute l’emporte)","ダウンロード元を自動選択（GitHub → Gitee → 極狐 GitLab → AtomGit、いちばん新しい版を採用）","Downloadquelle automatisch wählen (GitHub → Gitee → Jihu GitLab → AtomGit; höchste Version gewinnt)","Elegir la fuente de descarga automáticamente (GitHub → Gitee → Jihu GitLab → AtomGit; gana la versión más alta)","Escolher a origem do download automaticamente (GitHub → Gitee → Jihu GitLab → AtomGit; vence a versão mais alta)"});
        M.put("mirrorFallback", new String[]{"这个源没挂这版的安装包，已自动改用能下的地址（国内走镜像）","This mirror has no package for this version — using a working source instead","У этого зеркала нет пакета этой версии — используем рабочий источник","Ce miroir n’a pas le paquet de cette version — on utilise une autre source","このミラーにはこの版のパッケージが無いため、別の取得先を使います","Dieser Spiegel hat kein Paket dieser Version — andere Quelle wird benutzt","Este espejo no tiene el paquete de esta versión; se usa otra fuente","Este espelho não tem o pacote desta versão; usando outra origem"});
        M.put("noApkSuffix", new String[]{"（这版无包）"," (no package)"," (нет пакета)"," (pas de paquet)","（この版はパッケージ無し）"," (kein Paket)"," (sin paquete)"," (sem pacote)"});
        M.put("availTitle", new String[]{"发现新版本","Update available","Доступно обновление","Mise à jour disponible","新しいバージョンがあります","Update verfügbar","Actualización disponible","Atualização disponível"});
        M.put("download", new String[]{"下载安装","Download","Скачать","Télécharger","ダウンロード","Herunterladen","Descargar","Baixar"});
        M.put("releasePage", new String[]{"打开发布页","Release page","Открыть страницу релиза","Page de publication","リリースページを開く","Release-Seite öffnen","Abrir página de versión","Abrir página da versão"});
        M.put("later", new String[]{"以后再说","Later","Позже","Plus tard","後で","Später","Más tarde","Depois"});
        M.put("pkgDesc", new String[]{"新版本安装包","New version package","Пакет новой версии","Paquet de la nouvelle version","新バージョンのパッケージ","Paket der neuen Version","Paquete de la nueva versión","Pacote da nova versão"});
        M.put("downloaded", new String[]{"安装包下载完成","Package downloaded","Пакет загружен","Paquet téléchargé","パッケージをダウンロードしました","Paket heruntergeladen","Paquete descargado","Pacote baixado"});
        M.put("downloadedTip", new String[]{"安装器已拉起；点这条通知回到 CamStream","Installer opened; tap to return to CamStream","Установщик открыт; нажмите, чтобы вернуться","Installateur ouvert ; appuyez pour revenir","インストーラーを開きました。タップで戻る","Installer geöffnet; tippen zum Zurückkehren","Instalador abierto; toca para volver","Instalador aberto; toque para voltar"});
        M.put("downloading", new String[]{"正在下载安装包，完成后会自动拉起安装","Downloading the package; the installer opens automatically when it finishes","Загрузка пакета; установщик откроется автоматически по завершении","Téléchargement du paquet ; l’installateur s’ouvrira automatiquement à la fin","パッケージをダウンロード中。完了後に自動でインストーラーが開きます","Paket wird geladen; der Installer öffnet sich danach automatisch","Descargando el paquete; el instalador se abrirá solo al terminar","Baixando o pacote; o instalador abrirá sozinho ao terminar"});
        M.put("needInstallPerm", new String[]{"需要允许「安装未知应用」才能自动装；正在跳转设置，允许后回到应用会接着装","Allow installing unknown apps to continue; opening settings now — come back and it keeps going","Разрешите установку из неизвестных источников; открываем настройки — вернитесь, и установка продолжится","Autorisez l’installation d’applications inconnues ; ouverture des réglages, revenez et l’installation reprend","「不明なアプリのインストール」を許可すると続行します。設定を開きます。戻れば自動で続きます","Erlaube die Installation unbekannter Apps; Einstellungen werden geöffnet — komm zurück, dann geht es weiter","Permite instalar apps desconocidas; abriendo ajustes, vuelve y la instalación sigue","Permita instalar apps desconhecidas; abrindo ajustes, volte e a instalação continua"});
        M.put("installPermDenied", new String[]{"还没允许安装未知应用；安装包已存到下载目录 %s，可手动安装","Unknown-app install is still blocked; the package is in Downloads as %s","Установка из неизвестных источников не разрешена; пакет лежит в Загрузках: %s","L’installation d’apps inconnues reste bloquée ; le paquet est dans Téléchargements : %s","「不明なアプリのインストール」が未許可です。パッケージはダウンロードに %s として保存済み","Installation unbekannter Apps bleibt gesperrt; das Paket liegt in Downloads: %s","Sigue bloqueada la instalación de apps desconocidas; el paquete está en Descargas: %s","A instalação de apps desconhecidas continua bloqueada; o pacote está em Downloads: %s"});
        M.put("shzNeedPerm", new String[]{"Shizuku 还没授权，正在请求；允许后自动继续安装","Shizuku is not authorised yet — requesting now; installation continues once you allow it","Shizuku ещё не разрешён — запрашиваем доступ; установка продолжится после разрешения","Shizuku n’est pas encore autorisé — demande en cours ; l’installation reprendra après votre accord","Shizuku が未許可です。今リクエストしています。許可すると自動で続行します","Shizuku ist noch nicht freigegeben — Anfrage läuft; nach dem Erlauben geht es weiter","Shizuku aún no está autorizado; solicitando permiso, la instalación sigue al permitirlo","O Shizuku ainda não foi autorizado; solicitando agora, a instalação continua após permitir"});
        M.put("shzDenied", new String[]{"Shizuku 授权被拒绝，改用系统安装器","Shizuku permission denied — falling back to the system installer","Доступ Shizuku отклонён — используем системный установщик","Autorisation Shizuku refusée — retour à l’installateur système","Shizuku の許可が拒否されたため、システムのインストーラーを使います","Shizuku-Freigabe abgelehnt — System-Installer wird verwendet","Permiso de Shizuku denegado; se usa el instalador del sistema","Permissão do Shizuku negada; usando o instalador do sistema"});
        M.put("shzInstalling", new String[]{"正在通过 Shizuku 静默安装…","Installing silently via Shizuku…","Тихая установка через Shizuku…","Installation silencieuse via Shizuku…","Shizuku でサイレントインストール中…","Stille Installation über Shizuku…","Instalando en silencio con Shizuku…","Instalando em silêncio via Shizuku…"});
        M.put("shzDone", new String[]{"已通过 Shizuku 装好新版本","New version installed via Shizuku","Новая версия установлена через Shizuku","Nouvelle version installée via Shizuku","Shizuku 経由で新しい版をインストールしました","Neue Version über Shizuku installiert","Nueva versión instalada con Shizuku","Nova versão instalada via Shizuku"});
        M.put("shzFail", new String[]{"Shizuku 安装失败，改用系统安装器","Shizuku install failed — falling back to the system installer","Установка через Shizuku не удалась — используем системный установщик","Échec de l’installation via Shizuku — retour à l’installateur système","Shizuku でのインストールに失敗。システムのインストーラーを使います","Installation über Shizuku fehlgeschlagen — System-Installer wird verwendet","Falló la instalación con Shizuku; se usa el instalador del sistema","Falha na instalação via Shizuku; usando o instalador do sistema"});
        M.put("shzConnecting", new String[]{"正在连接 Shizuku…","Connecting to Shizuku…","Соединяемся с Shizuku…","Connexion à Shizuku…","Shizuku に接続しています…","Verbindung zu Shizuku…","Conectando con Shizuku…","Conectando ao Shizuku…"});
        M.put("shzNoBinder", new String[]{"Shizuku 没在运行（或没连上），改用系统安装器","Shizuku isn’t running (or not connected) — using the system installer","Shizuku не запущен (или нет связи) — используем системный установщик","Shizuku n’est pas lancé (ou non connecté) — installateur système","Shizuku が起動していない（未接続）ため、システムのインストーラーを使います","Shizuku läuft nicht (oder keine Verbindung) — System-Installer wird verwendet","Shizuku no está en marcha (o sin conexión); se usa el instalador del sistema","O Shizuku não está em execução (ou sem conexão); usando o instalador do sistema"});
        M.put("mirrorTry", new String[]{"正在换镜像 ","Trying mirror ","Пробуем зеркало ","Essai du miroir ","ミラーを切り替え中 ","Wechsle Spiegel ","Probando espejo ","Trocando espelho "});
        M.put("dlFailPrefix", new String[]{"下载失败：","Download failed: ","Не удалось скачать: ","Échec du téléchargement : ","ダウンロード失敗：","Download fehlgeschlagen: ","Error al descargar: ","Falha no download: "});
        M.put("aclTitle", new String[]{"允许使用摄像头吗？","Allow camera access?","Разрешить доступ к камере?","Autoriser l’accès à la caméra ?","カメラの使用を許可しますか？","Kamerazugriff erlauben?","¿Permitir el acceso a la cámara?","Permitir acesso à câmera?"});
        M.put("aclDevice", new String[]{"设备：","Device: ","Устройство: ","Appareil : ","デバイス：","Gerät: ","Dispositivo: ","Dispositivo: "});
        M.put("aclProgram", new String[]{"程序：","Program: ","Программа: ","Programme : ","プログラム：","Programm: ","Programa: ","Programa: "});
        M.put("aclAllow", new String[]{"允许","Allow","Разрешить","Autoriser","許可","Erlauben","Permitir","Permitir"});
        M.put("aclOnce", new String[]{"仅本次使用","Just this once","Только сейчас","Cette fois seulement","今回のみ","Nur diesmal","Solo esta vez","Só desta vez"});
        M.put("aclDeny", new String[]{"取消并拉黑","Cancel & block","Отмена и в чёрный список","Annuler et bloquer","キャンセルしてブロック","Abbrechen & sperren","Cancelar y bloquear","Cancelar e bloquear"});
        M.put("aclTimeoutPrefix", new String[]{"","","","","","","",""});
        M.put("aclTimeoutSuffix", new String[]{" 秒后自动拒绝"," s left, then auto-deny"," с — затем автозапрет"," s avant refus automatique"," 秒後に自動拒否"," s bis zur automatischen Ablehnung"," s para rechazo automático"," s até negar automaticamente"});
        M.put("aclDeniedHint", new String[]{"该设备未获授权访问摄像头","This device is not allowed to access the camera","Этому устройству доступ к камере запрещён","Cet appareil n’est pas autorisé à accéder à la caméra","このデバイスはカメラへのアクセスを許可されていません","Dieses Gerät darf nicht auf die Kamera zugreifen","Este dispositivo no tiene permiso para acceder a la cámara","Este dispositivo não tem permissão para acessar a câmera"});
        M.put("aclManage", new String[]{"权限管理","Access control","Доступ","Autorisations","アクセス権限","Zugriffskontrolle","Control de acceso","Controle de acesso"});
        M.put("aclEmpty", new String[]{"还没有任何设备记录","No devices recorded yet","Записей пока нет","Aucun appareil enregistré","まだ記録がありません","Noch keine Geräte","Aún sin registros","Nenhum dispositivo registrado"});
        M.put("aclCountPrefix", new String[]{"记录数：","Records: ","Записей: ","Enregistrements : ","記録数：","Einträge: ","Registros: ","Registros: "});
        M.put("aclClearAll", new String[]{"清空全部","Clear all","Очистить всё","Tout effacer","すべて削除","Alle löschen","Borrar todo","Limpar tudo"});
        M.put("aclClearConfirm", new String[]{"清空后所有设备都要重新确认","Every device will have to ask again","Все устройства повторно запросят доступ","Tous les appareils devront redemander","すべてのデバイスが再確認になります","Alle Geräte müssen erneut bestätigen","Todos los dispositivos deberán confirmar de nuevo","Todos precisarão confirmar de novo"});
        M.put("aclSetAllow", new String[]{"设为允许","Set to allow","Разрешить","Autoriser","許可に設定","Auf erlauben","Permitir","Definir como permitir"});
        M.put("aclSetDeny", new String[]{"拉黑","Block","В чёрный список","Bloquer","ブロック","Sperren","Bloquear","Bloquear"});
        M.put("aclRemove", new String[]{"删除这条","Remove this","Удалить запись","Supprimer cette entrée","この記録を削除","Diesen Eintrag entfernen","Eliminar este registro","Remover este registro"});
        M.put("cancel", new String[]{"取消","Cancel","Отмена","Annuler","キャンセル","Abbrechen","Cancelar","Cancelar"});
        M.put("ok", new String[]{"确定","OK","ОК","OK","OK","OK","OK","OK"});
        M.put("propGroupPlayback", new String[]{"播放","Playback",null,null,null,null,null,null});
        M.put("propGroupDecoding", new String[]{"解码","Decoding",null,null,null,null,null,null});
        M.put("propGroupAudio", new String[]{"音频","Audio",null,null,null,null,null,null});
        M.put("propGroupDevice", new String[]{"设备","Device",null,null,null,null,null,null});
        M.put("propGroupFfmpeg", new String[]{"FFmpeg 选项","FFmpeg options",null,null,null,null,null,null});
        M.put("propLoop", new String[]{"循环","Loop",null,null,null,null,null,null});
        M.put("propAutoActive", new String[]{"当源被激活时自动激活播放","Restart playback when source becomes active",null,null,null,null,null,null});
        M.put("propHwDecode", new String[]{"可用时使用硬件解码","Use hardware decoding when available",null,null,null,null,null,null});
        M.put("propTrackFmt", new String[]{"音轨：第 %1$d 轨（共 %2$d 轨）","Audio track: %1$d of %2$d",null,null,null,null,null,null});
        M.put("propTrackItemFmt", new String[]{"音轨 %d","Track %d",null,null,null,null,null,null});
        M.put("propSceneTracksFmt", new String[]{"本场景曲目：%1$d 首 · %2$s","Tracks in this scene: %1$d · %2$s",null,null,null,null,null,null});
        M.put("propFfmpeg", new String[]{"使用下列 FFmpeg 选项","Use custom FFmpeg options",null,null,null,null,null,null});
        M.put("propFfmpegHint", new String[]{"勾上后手机端用内置 ffmpeg 真执行这些参数（同 Termux 的做法：可执行文件放 APK 的 lib 目录，用 ProcessBuilder 起进程），解出来的 48 kHz 双声道 PCM 直接进播放与推流链路。","When enabled the phone really runs these options with the bundled ffmpeg (same idea as Termux: the binary ships inside the APK lib dir and is started with ProcessBuilder); the decoded 48 kHz stereo PCM goes straight into playback and streaming.",null,null,null,null,null,null});
        M.put("propFfmpegReady", new String[]{"内置 FFmpeg 可用","Bundled FFmpeg available",null,null,null,null,null,null});
        M.put("propFfmpegMissing", new String[]{"本安装包未带内置 FFmpeg，选项只会保存并交给插件","This build has no bundled FFmpeg; options are only stored and passed to the plugin",null,null,null,null,null,null});
        M.put("propFfmpegEngine", new String[]{"引擎","Engine",null,null,null,null,null,null});
        M.put("propFfmpegBroken", new String[]{"内置 FFmpeg 存在但无法执行（系统拒绝 exec）","Bundled FFmpeg is present but cannot be executed (exec denied)",null,null,null,null,null,null});
        M.put("micOffDesc", new String[]{"采集未开启（打开麦克风源后这里显示实际设备参数）","Capture is off — enable the mic source to see the actual device parameters",null,null,null,null,null,null});
        M.put("qssLoad", new String[]{"加载 OBS QSS 样式表","Load OBS QSS theme",null,null,null,null,null,null});
        M.put("qssClear", new String[]{"恢复默认样式","Reset to default theme",null,null,null,null,null,null});
        M.put("qssLoadedFmt", new String[]{"已套用样式（%d 处颜色）","Theme applied (%d colors)",null,null,null,null,null,null});
        M.put("qssNoColor", new String[]{"这个文件里没认出颜色，换 OBS 的主题 .obt 或 .qss 试试","No colors found in this file — try an OBS theme .obt or .qss",null,null,null,null,null,null});
        M.put("qssFail", new String[]{"加载样式失败：","Failed to load theme: ",null,null,null,null,null,null});
        M.put("qssReset", new String[]{"已恢复默认样式","Default theme restored",null,null,null,null,null,null});
        M.put("close", new String[]{"关闭","Close","Закрыть","Fermer","閉じる","Schließen","Cerrar","Fechar"});
        M.put("allowPopup", new String[]{"允许后台弹窗（授权用）","Allow background pop-ups (for access prompts)","Разрешить всплывающие окна в фоне","Autoriser les fenêtres en arrière-plan","バックグラウンド表示を許可（権限確認用）","Hintergrund-Popups erlauben (für Zugriffsabfragen)","Permitir ventanas en segundo plano","Permitir janelas em segundo plano"});
        M.put("aclWhen", new String[]{"选择让我什么时候看到这个通知","Choose when I see this notification","Когда показывать это уведомление","Choisir quand afficher cette notification","この通知を表示するタイミング","Wann diese Benachrichtigung erscheinen soll","Elegir cuándo ver esta notificación","Escolher quando ver esta notificação"});
        M.put("aclWhy", new String[]{"我为什么会看到这条通知？","Why am I seeing this notification?","Почему я вижу это уведомление?","Pourquoi cette notification ?","この通知が表示される理由？","Warum sehe ich diese Benachrichtigung?","¿Por qué veo esta notificación?","Por que vejo esta notificação?"});
        M.put("aclWhyBody", new String[]{"有设备正在向本机摄像头请求画面。为了不让别人偷看，只有你确认过的设备才能取流——这条通知就是来征求你同意的。选「允许」后该设备永久不用再问；选「仅本次使用」只放行这一次；选「取消并拉黑」以后一律拒绝，对方只会看到 Permission denied 的黑屏。","A device is requesting footage from this camera. So nobody can peek without you, only devices you approve may pull frames — this notification asks for that approval. Allow: never ask again. Just once: only this session. Cancel & block: always refuse, and the client only sees a black Permission denied frame.","Устройство запрашивает изображение с этой камеры. Чтобы никто не подсматривал, кадры получают только одобрённые устройства — это уведомление и есть запрос согласия. «Разрешить» — больше не спросит. «Только сейчас» — лишь на этот сеанс. «Отмена и в чёрный список» — всегда отказ, клиент увидит чёрный кадр Permission denied.","Un appareil demande à lire cette caméra. Pour éviter tout espionnage, seuls les appareils que vous approuvez peuvent récupérer des images — cette notification sert à recueillir votre accord. Autoriser : plus de question. Cette fois seulement : juste cette session. Annuler et bloquer : refus permanent, le client ne verra qu’un écran noir Permission denied.","デバイスがこのカメラの映像を要求しています。のぞき見を防ぐため、承認済みのデバイスだけが取得できます。この通知はその許可を求めるものです。許可：以後確認しません。今回のみ：このセッションだけ。キャンセルしてブロック：以後すべて拒否し、相手には黒い Permission denied 画面だけを返します。","Ein Gerät möchte Bilder von dieser Kamera abrufen. Damit niemand heimlich zusieht, dürfen nur freigegebene Geräte Bilder holen — diese Benachrichtigung holt Ihre Zustimmung ein. Erlauben: nie wieder fragen. Nur diesmal: nur diese Sitzung. Abbrechen & sperren: dauerhaft ablehnen, der Client sieht nur ein schwarzes Permission-denied-Bild.","Un dispositivo solicita imágenes de esta cámara. Para que nadie espíe, solo los dispositivos que apruebes pueden obtener imágenes: esta notificación pide esa aprobación. Permitir: no volverá a preguntar. Solo esta vez: únicamente esta sesión. Cancelar y bloquear: siempre se rechaza y el cliente solo verá un cuadro negro Permission denied.","Um dispositivo está pedindo imagens desta câmera. Para ninguém espiar, só dispositivos aprovados recebem imagens — esta notificação pede essa aprovação. Permitir: não pergunta mais. Só desta vez: apenas esta sessão. Cancelar e bloquear: sempre recusa e o cliente só vê um quadro preto Permission denied."});
        M.put("aclLevel0", new String[]{"从不显示通知","Never show notifications","Не показывать уведомления","Ne jamais afficher","通知を表示しない","Nie benachrichtigen","No mostrar nunca","Nunca mostrar"});
        M.put("aclLevel1", new String[]{"静默进通知栏（不响）","Silent, notification bar only","Тихо, только в панель","Silencieux, barre seulement","通知バーのみ（無音）","Still, nur Leiste","Silencioso, solo barra","Silencioso, só na barra"});
        M.put("aclLevel2", new String[]{"默认提醒","Default alert","Обычное напоминание","Alerte par défaut","標準の通知","Standardhinweis","Aviso normal","Aviso padrão"});
        M.put("aclLevel3", new String[]{"优先：横幅并响一声","Priority: banner and a sound","Приоритет: баннер и звук","Priorité : bannière et son","優先：バナーと音","Priorität: Banner und Ton","Prioridad: banner y sonido","Prioridade: banner e som"});
        M.put("rulesTitle", new String[]{"站点与请求规则","Site & request rules","Правила сайтов и запросов","Règles de sites et de requêtes","サイトとリクエストの規則","Website- und Anforderungsregeln","Reglas de sitios y solicitudes","Regras de sites e solicitações"});
        M.put("rulesIn", new String[]{"入站请求","Inbound requests","Входящие запросы","Requêtes entrantes","受信リクエスト","Eingehende Anfragen","Solicitudes entrantes","Solicitações de entrada"});
        M.put("rulesOut", new String[]{"出站请求","Outbound requests","Исходящие запросы","Requêtes sortantes","送信リクエスト","Ausgehende Anfragen","Solicitudes salientes","Solicitações de saída"});
        M.put("rulesNone", new String[]{"无","none","нет","aucune","なし","keine","ninguna","nenhuma"});
        M.put("rulesEmpty", new String[]{"还没有任何规则","No rules yet","Правил пока нет","Aucune règle","規則はまだありません","Noch keine Regeln","Aún no hay reglas","Ainda sem regras"});
        M.put("rulesNewIn", new String[]{"新建入站规则","New inbound rule","Новое входящее правило","Nouvelle règle entrante","受信規則を新規作成","Neue eingehende Regel","Nueva regla entrante","Nova regra de entrada"});
        M.put("rulesNewOut", new String[]{"新建出站规则","New outbound rule","Новое исходящее правило","Nouvelle règle sortante","送信規則を新規作成","Neue ausgehende Regel","Nueva regla saliente","Nova regra de saída"});
        M.put("rulesDel", new String[]{"删除","Delete","Удалить","Supprimer","削除","Löschen","Eliminar","Excluir"});
        M.put("rulesRename", new String[]{"重命名","Rename","Переименовать","Renommer","名前を変更","Umbenennen","Renombrar","Renomear"});
        M.put("rulesRenameOne", new String[]{"重命名只能选一条规则","Select exactly one rule to rename","Для переименования выберите одну запись","Sélectionnez une seule règle","名前変更は1件のみ選択","Zum Umbenennen genau eine Regel wählen","Selecciona una sola regla","Selecione apenas uma regra"});
        M.put("rulesExport", new String[]{"导出规则","Export rules","Экспорт правил","Exporter les règles","規則をエクスポート","Regeln exportieren","Exportar reglas","Exportar regras"});
        M.put("rulesImport", new String[]{"导入规则","Import rules","Импорт правил","Importer les règles","規則をインポート","Regeln importieren","Importar reglas","Importar regras"});
        M.put("rulesExportOk", new String[]{"已导出到 ","Exported to ","Экспортировано в ","Exporté vers ","エクスポート先： ","Exportiert nach ","Exportado a ","Exportado para "});
        M.put("rulesExportFail", new String[]{"导出失败： ","Export failed: ","Ошибка экспорта: ","Échec de l’export : ","エクスポート失敗： ","Export fehlgeschlagen: ","Error al exportar: ","Falha ao exportar: "});
        M.put("rulesImportOk", new String[]{"已导入","Imported","Импортировано","Importé","インポートしました","Importiert","Importado","Importado"});
        M.put("rulesImportFail", new String[]{"导入失败： ","Import failed: ","Ошибка импорта: ","Échec de l’import : ","インポート失敗： ","Import fehlgeschlagen: ","Error al importar: ","Falha ao importar: "});
        M.put("rulesSelected", new String[]{"已选 ","Selected: ","Выбрано: ","Sélection : ","選択： ","Ausgewählt: ","Seleccionados: ","Selecionados: "});
        M.put("rulesName", new String[]{"名称","Name","Имя","Nom","名前","Name","Nombre","Nome"});
        M.put("rulesAddr", new String[]{"地址","Address","Адрес","Adresse","アドレス","Adresse","Dirección","Endereço"});
        M.put("rulesPorts", new String[]{"端口","Ports","Порты","Ports","ポート","Ports","Puertos","Portas"});
        M.put("rulesNote", new String[]{"备注","Note","Примечание","Note","メモ","Notiz","Nota","Nota"});
        M.put("rulesEnabled", new String[]{"启用","Enabled","Включено","Activée","有効","Aktiv","Activada","Ativada"});
        M.put("rulesSave", new String[]{"保存","Save","Сохранить","Enregistrer","保存","Speichern","Guardar","Salvar"});
        M.put("rulesAllow", new String[]{"允许","Allow","Разрешить","Autoriser","許可","Erlauben","Permitir","Permitir"});
        M.put("rulesDeny", new String[]{"拒绝","Block","Запретить","Refuser","拒否","Sperren","Denegar","Negar"});
        M.put("rulesAsk", new String[]{"质询","Ask","Спрашивать","Demander","確認","Nachfragen","Preguntar","Perguntar"});
        M.put("rulesAddrHint", new String[]{"192.168.0.0/24、192.168.0.5 或 *","192.168.0.0/24, 192.168.0.5 or *","192.168.0.0/24, 192.168.0.5 или *","192.168.0.0/24, 192.168.0.5 ou *","192.168.0.0/24、192.168.0.5 または *","192.168.0.0/24, 192.168.0.5 oder *","192.168.0.0/24, 192.168.0.5 o *","192.168.0.0/24, 192.168.0.5 ou *"});
        M.put("rulesPortsHint", new String[]{"12569、1000-2000 或 *","12569, 1000-2000 or *","12569, 1000-2000 или *","12569, 1000-2000 ou *","12569、1000-2000 または *","12569, 1000-2000 oder *","12569, 1000-2000 o *","12569, 1000-2000 ou *"});
        M.put("rulesUnnamed", new String[]{"(未命名)","(unnamed)","(без имени)","(sans nom)","(無題)","(ohne Namen)","(sin nombre)","(sem nome)"});
        M.put("rulesEdit", new String[]{"编辑","Edit","Изменить","Modifier","編集","Bearbeiten","Editar","Editar"});
        M.put("rulesNew", new String[]{"新建","New","Создать","Nouveau","新規","Neu","Nueva","Nova"});
        M.put("rulesDeleteConfirm", new String[]{"确定删除 ","Delete ","Удалить ","Supprimer ","削除しますか： ","Löschen: ","Eliminar ","Excluir "});
        M.put("rulesSettings", new String[]{"设置","Settings","Настройки","Réglages","設定","Einstellungen","Ajustes","Configurações"});
        M.put("rulesOutBlocked", new String[]{"被出站规则拒绝","Blocked by an outbound rule","Заблокировано исходящим правилом","Bloqué par une règle sortante","送信規則でブロック","Durch ausgehende Regel blockiert","Bloqueado por regla saliente","Bloqueado por regra de saída"});
        M.put("rulesFilter", new String[]{"筛选条件","Filter by","Условие отбора","Filtrer par","絞り込み条件","Filter nach","Filtrar por","Filtrar por"});
        M.put("rulesKindWeb", new String[]{"网站","Website","Сайт","Site web","ウェブサイト","Website","Sitio web","Site"});
        M.put("rulesKindProgram", new String[]{"程序","Program","Программа","Programme","プログラム","Programm","Programa","Programa"});
        M.put("rulesBrowse", new String[]{"浏览","Browse","Обзор","Parcourir","参照","Durchsuchen","Examinar","Procurar"});
        M.put("rulesBrowseTermux", new String[]{"Termux 二进制列表","Termux binaries","Список бинарников Termux","Binaires Termux","Termux のバイナリ一覧","Termux-Binärdateien","Binarios de Termux","Binários do Termux"});
        M.put("rulesBrowseLocal", new String[]{"本地文件（/sdcard/CamStream）","Local files (/sdcard/CamStream)","Локальные файлы (/sdcard/CamStream)","Fichiers locaux (/sdcard/CamStream)","ローカルファイル（/sdcard/CamStream）","Lokale Dateien (/sdcard/CamStream)","Archivos locales (/sdcard/CamStream)","Arquivos locais (/sdcard/CamStream)"});
        M.put("rulesProgramHint", new String[]{"/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl","/data/data/com.termux/files/usr/bin/curl"});
        M.put("rulesBinListMissing", new String[]{"还没有二进制清单：先在 camctl 里执行 binlist","No binary list yet — run binlist in camctl","Списка ещё нет: выполните binlist в camctl","Pas encore de liste : lancez binlist dans camctl","一覧がありません：camctl で binlist を実行","Noch keine Liste: binlist in camctl ausführen","Aún no hay lista: ejecuta binlist en camctl","Ainda sem lista: rode binlist no camctl"});
        M.put("rulesUp", new String[]{"上一级","up","вверх","niveau supérieur","上位","übergeordnet","subir","subir"});
        M.put("rulesFsOffline", new String[]{"camctl web 没在跑，先用离线清单（建议在 Termux 执行 camctl web 后重试）","camctl web is not running, using the offline list (start camctl web and retry)","camctl web не запущен, используется офлайн-список (запустите camctl web)","camctl web inactif, liste hors ligne utilisée (lancez camctl web)","camctl web 未実行のためオフライン一覧を使用（camctl web を起動してください）","camctl web läuft nicht, Offline-Liste wird genutzt (camctl web starten)","camctl web no está activo, se usa la lista offline (inicia camctl web)","camctl web não está ativo, usando a lista offline (inicie camctl web)"});
        M.put("rulesOffline", new String[]{"离线","offline","офлайн","hors ligne","オフライン","offline","sin conexión","offline"});
        M.put("rulesScanning", new String[]{"正在扫描…","scanning…","сканирование…","analyse…","スキャン中…","wird gescannt…","escaneando…","verificando…"});
        M.put("bioTitle", new String[]{"请验证身份以继续","Verify it is you to continue","Подтвердите личность","Vérifiez votre identité","本人確認をしてください","Identität bestätigen","Verifica tu identidad","Confirme a sua identidade"});
        M.put("bioSub", new String[]{"请输入锁屏密码，或用指纹/人脸解锁","Enter your screen lock PIN/password, or use fingerprint/face","Введите пароль блокировки или отпечаток/лицо","Saisissez le code de déverrouillage ou empreinte/visage","ロック解除の暗証番号か指紋/顔認証","Sperrbildschirm-PIN oder Fingerabdruck/Gesicht","Introduce el PIN de bloqueo o huella/rostro","Introduza o PIN de bloqueio ou impressão digital/rosto"});
        M.put("rulesDelNone", new String[]{"先勾选要删除的规则","Select the rules to delete first","Сначала отметьте правила","Sélectionnez d'abord les règles","削除する規則を選択してください","Zuerst Regeln auswählen","Primero marca las reglas","Primeiro marca as regras"});
        M.put("rulesDelUnit", new String[]{"条规则？","rules?","правил?","règles ?","件のルール？","Regeln?","reglas?","regras?"});
        M.put("rulesDelDone", new String[]{"已删除 ","Deleted ","Удалено ","Supprimé ","削除件数 ","Gelöscht ","Eliminadas ","Eliminadas "});
        M.put("setManage", new String[]{"集合管理","Set manager","Наборы","Gestion des ensembles","セット管理","Set-Verwaltung","Gestor de conjuntos","Gerenciar conjuntos"});
        M.put("autoRotate", new String[]{"自动切换集合","Auto-rotate sets","Автопереключение наборов","Rotation auto des ensembles","セット自動切替","Sets automatisch wechseln","Rotación automática de conjuntos","Alternar conjuntos automaticamente"});
        M.put("rescanLib", new String[]{"重新扫描曲库","Rescan library","Пересканировать библиотеку","Rescanner la bibliothèque","ライブラリを再スキャン","Bibliothek neu scannen","Reescanear biblioteca","Reexaminar biblioteca"});
        M.put("libDir", new String[]{"曲库文件夹","Library folder","Папка библиотеки","Dossier de la bibliothèque","ライブラリフォルダー","Bibliotheksordner","Carpeta de la biblioteca","Pasta da biblioteca"});
        M.put("dirHint", new String[]{"填目录绝对路径，例如 /sdcard/Music、/sdcard/Download、/storage/emulated/0/我的歌","Enter an absolute path, e.g. /sdcard/Music, /sdcard/Download, /storage/emulated/0/MyMusic","Укажите абсолютный путь, например /sdcard/Music, /sdcard/Download","Entrez un chemin absolu, par ex. /sdcard/Music, /sdcard/Download","絶対パスを入力してください（例 /sdcard/Music、/sdcard/Download）","Absoluten Pfad eingeben, z. B. /sdcard/Music, /sdcard/Download","Introduce una ruta absoluta, p. ej. /sdcard/Music, /sdcard/Download","Informe um caminho absoluto, ex. /sdcard/Music, /sdcard/Download"});
        M.put("browseEllipsis", new String[]{"浏览…","Browse…","Обзор…","Parcourir…","参照…","Durchsuchen…","Examinar…","Procurar…"});
        M.put("plImport", new String[]{"导入播放列表（M3U8，导入即播放）","Import playlist (M3U8, plays at once)","Импорт плейлиста (M3U8, сразу играет)","Importer une liste (M3U8, lecture immédiate)","プレイリストを読み込む（M3U8、すぐ再生）","Playlist importieren (M3U8, spielt sofort)","Importar lista (M3U8, reproduce al importar)","Importar lista (M3U8, toca ao importar)"});
        M.put("plAddSong", new String[]{"添加单曲","Add track","Добавить трек","Ajouter un titre","曲を追加","Titel hinzufügen","Añadir pista","Adicionar faixa"});
        M.put("plAddDir", new String[]{"追加文件夹","Append folder","Добавить папку","Ajouter un dossier","フォルダを追加","Ordner anhängen","Añadir carpeta","Adicionar pasta"});
        M.put("appendDepth", new String[]{"这个文件夹里的曲目怎么加？","How should this folder be added?","Как добавить эту папку?","Comment ajouter ce dossier ?","このフォルダの曲をどう追加しますか？","Wie soll dieser Ordner hinzugefügt werden?","¿Cómo añadir esta carpeta?","Como adicionar esta pasta?"});
        M.put("appendRecur", new String[]{"连子文件夹一起（递归）","Include subfolders (recursive)","С подпапками (рекурсивно)","Avec les sous-dossiers (récursif)","サブフォルダも含める（再帰）","Mit Unterordnern (rekursiv)","Con subcarpetas (recursivo)","Com subpastas (recursivo)"});
        M.put("appendFlat", new String[]{"只要这一层","This level only","Только этот уровень","Ce niveau seulement","この階層のみ","Nur diese Ebene","Solo este nivel","Apenas este nível"});
        M.put("appendDupTitle", new String[]{"有 %d 首已经在列表里了","%d of them are already in the list","%d из них уже в списке","%d sont déjà dans la liste","%d 件は既にリストにあります","%d davon sind schon in der Liste","%d ya están en la lista","%d já estão na lista"});
        M.put("appendAddAll2", new String[]{"都再加一遍","Add all again","Добавить все снова","Tout réajouter","すべて重複して追加","Alle erneut hinzufügen","Añadir todo otra vez","Adicionar tudo de novo"});
        M.put("appendSkipDup", new String[]{"跳过重复的","Skip duplicates","Пропустить повторы","Ignorer les doublons","重複を飛ばす","Duplikate überspringen","Omitir duplicados","Ignorar duplicados"});
        M.put("appendDone", new String[]{"追加 %d 首（跳过 %d 首重复）","Added %d (%d duplicates skipped)","Добавлено %d (пропущено %d)","%d ajoutés (%d ignorés)","%d 件追加（%d 件スキップ）","%d hinzugefügt (%d übersprungen)","%d añadidos (%d omitidos)","%d adicionados (%d ignorados)"});
        M.put("appendEmpty", new String[]{"这个文件夹里没有可用的音频","No playable audio in this folder","В этой папке нет аудио","Aucun audio lisible ici","このフォルダに再生できる音声がありません","Kein abspielbares Audio in diesem Ordner","No hay audio reproducible aquí","Nenhum áudio tocável nesta pasta"});
        M.put("plExport", new String[]{"导出播放列表（M3U8）","Export playlist (M3U8)","Экспорт плейлиста (M3U8)","Exporter la liste (M3U8)","プレイリストを書き出す（M3U8）","Playlist exportieren (M3U8)","Exportar lista (M3U8)","Exportar lista (M3U8)"});
        M.put("micEnable", new String[]{"启用麦克风输入（手机 MIC → /api/mic，给 OBS 当麦克风源）","Enable mic input (phone MIC → /api/mic, as an OBS mic source)","Включить микрофон (MIC → /api/mic, как источник для OBS)","Activer le micro (MIC → /api/mic, source pour OBS)","マイク入力を有効化（MIC → /api/mic、OBS のマイク源）","Mikrofon aktivieren (MIC → /api/mic, als OBS-Mikrofonquelle)","Activar micrófono (MIC → /api/mic, como fuente en OBS)","Ativar microfone (MIC → /api/mic, como fonte no OBS)"});
        M.put("micPerm", new String[]{"请先允许录音权限，再回来打开这个开关","Allow the recording permission first, then turn this on","Сначала разрешите запись звука, потом включите","Autorisez d’abord l’enregistrement audio, puis activez","先に録音権限を許可してから、このスイッチを入れてください","Zuerst die Aufnahmeberechtigung erlauben, dann einschalten","Permite primero el permiso de grabación y luego actívalo","Permita a gravação primeiro e depois ative"});
        M.put("pairGen", new String[]{"生成配对码（清单 / OBS 插件 / 网页通用）","Generate pairing code (manifest / OBS plugin / web)","Создать код сопряжения (манифест / плагин OBS / веб)","Générer un code d’appairage (manifeste / plugin OBS / web)","ペアリングコードを生成（マニフェスト／OBS プラグイン／Web）","Kopplungscode erzeugen (Manifest / OBS-Plugin / Web)","Generar código de emparejamiento (manifiesto / plugin OBS / web)","Gerar código de emparelhamento (manifesto / plugin OBS / web)"});
        M.put("pairTitle", new String[]{"配对码（10 分钟内有效 · 用一次作废）","Pairing code (valid 10 min · single use)","Код сопряжения (10 минут · одноразовый)","Code d’appairage (10 min · usage unique)","ペアリングコード（10 分有効・1 回限り）","Kopplungscode (10 Min. · einmalig)","Código de emparejamiento (10 min · un solo uso)","Código de emparelhamento (10 min · uso único)"});
        M.put("pairMsg", new String[]{"OBS 插件：源属性里填这个码 → 确定，插件会自动取回密钥和证书指纹\n浏览器控制台：http://手机IP:8080/api/web/pair?pair=","OBS plugin: paste this code into the source properties → OK; the plugin fetches the key and cert fingerprint automatically\nWeb console: http://PHONE-IP:8080/api/web/pair?pair=","Плагин OBS: вставьте код в свойства источника → ОК; плагин сам получит ключ и отпечаток сертификата\nВеб-консоль: http://IP-ТЕЛЕФОНА:8080/api/web/pair?pair=","Plugin OBS : collez ce code dans les propriétés de la source → OK ; le plugin récupère la clé et l’empreinte\nConsole web : http://IP-DU-TÉLÉPHONE:8080/api/web/pair?pair=","OBS プラグイン：ソースのプロパティにこのコードを入れて OK を押すと、鍵と証明書フィンガープリントを自動取得します\nWeb コンソール：http://端末IP:8080/api/web/pair?pair=","OBS-Plugin: Code in die Quelleneigenschaften einfügen → OK, das Plugin holt Schlüssel und Zertifikatsfingerabdruck\nWeb-Konsole: http://GERÄTE-IP:8080/api/web/pair?pair=","Plugin OBS: pega este código en las propiedades de la fuente → OK; el plugin obtiene la clave y la huella del certificado\nConsola web: http://IP-DEL-MÓVIL:8080/api/web/pair?pair=","Plugin OBS: cole este código nas propriedades da fonte → OK; o plugin busca a chave e a impressão do certificado\nConsole web: http://IP-DO-CELULAR:8080/api/web/pair?pair="});
        M.put("copy", new String[]{"复制","Copy","Копировать","Copier","コピー","Kopieren","Copiar","Copiar"});
        M.put("copied", new String[]{"已复制 %s","Copied %s","Скопировано %s","Copié : %s","コピーしました %s","Kopiert: %s","Copiado %s","Copiado %s"});
        M.put("setNew", new String[]{"新建集合（把当前队列存进去）","New set (save the current queue)","Новый набор (сохранить очередь)","Nouvel ensemble (enregistrer la file)","新規セット（現在のキューを保存）","Neues Set (aktuelle Warteschlange speichern)","Nuevo conjunto (guardar la cola)","Novo conjunto (salvar a fila)"});
        M.put("setRename", new String[]{"重命名当前集合","Rename current set","Переименовать набор","Renommer l’ensemble","現在のセットを改名","Aktuelles Set umbenennen","Renombrar conjunto actual","Renomear conjunto atual"});
        M.put("setDelete", new String[]{"删除当前集合","Delete current set","Удалить набор","Supprimer l’ensemble","現在のセットを削除","Aktuelles Set löschen","Eliminar conjunto actual","Excluir conjunto atual"});
        M.put("setImport", new String[]{"从 M3U8 导入为新集合","Import M3U8 as a new set","Импорт M3U8 как новый набор","Importer un M3U8 comme nouvel ensemble","M3U8 を新規セットとして読み込む","M3U8 als neues Set importieren","Importar M3U8 como conjunto nuevo","Importar M3U8 como novo conjunto"});
        M.put("setExport", new String[]{"导出当前集合为 M3U8","Export current set as M3U8","Экспорт набора в M3U8","Exporter l’ensemble en M3U8","現在のセットを M3U8 で書き出す","Aktuelles Set als M3U8 exportieren","Exportar conjunto actual como M3U8","Exportar conjunto atual como M3U8"});
        M.put("setsTitle", new String[]{"播放列表集合（当前：%s，共 %d 套）","Playlist sets (current: %s, %d total)","Наборы плейлистов (текущий: %s, всего %d)","Ensembles de listes (actuel : %s, %d au total)","プレイリストセット（現在：%s、全 %d）","Playlist-Sets (aktuell: %s, %d gesamt)","Conjuntos de listas (actual: %s, %d en total)","Conjuntos de listas (atual: %s, %d no total)"});
        M.put("setNamePrompt", new String[]{"新建集合名称","New set name","Имя нового набора","Nom du nouvel ensemble","新規セット名","Name des neuen Sets","Nombre del nuevo conjunto","Nome do novo conjunto"});
        M.put("copySuffix", new String[]{"副本","copy","копия","copie","のコピー","Kopie","copia","cópias"});
        M.put("del", new String[]{"删除","Delete","Удалить","Supprimer","削除","Löschen","Eliminar","Excluir"});
        M.put("cancel", new String[]{"取消","Cancel","Отмена","Annuler","キャンセル","Abbrechen","Cancelar","Cancelar"});
        M.put("ok", new String[]{"确定","OK","ОК","OK","OK","OK","Aceptar","OK"});
        M.put("close", new String[]{"关闭","Close","Закрыть","Fermer","閉じる","Schließen","Cerrar","Fechar"});
        M.put("listNoName", new String[]{"播放列表上面没有名字","The playlist has no name","У плейлиста нет имени","La liste n’a pas de nom","プレイリストに名前がありません","Die Playlist hat keinen Namen","La lista no tiene nombre","A lista não tem nome"});
        M.put("listNoFile", new String[]{"列表里没有手机能打开的文件（路径可能是别的机器的）","No file in this list can be opened here (paths may belong to another machine)","В списке нет файлов, доступных этому устройству (пути могли быть с другого устройства)","Aucun fichier de la liste n’est ouvrable ici (chemins d’une autre machine)","この端末で開けるファイルがありません（別端末のパスの可能性）","Keine Datei der Liste ist hier öffnbar (Pfade evtl. von anderem Gerät)","Ningún archivo de la lista se puede abrir aquí (rutas de otro equipo)","Nenhum arquivo da lista abre aqui (caminhos de outro aparelho)"});
        M.put("notPlaying", new String[]{"未在播放","Not playing","Не воспроизводится","Aucune lecture","再生していません","Wird nicht abgespielt","No se reproduce","Não está tocando"});
        M.put("play", new String[]{"播放","Play","Играть","Lire","再生","Abspielen","Reproducir","Tocar"});
        M.put("pause", new String[]{"暂停","Pause","Пауза","Pause","一時停止","Pause","Pausa","Pausar"});
        M.put("prev", new String[]{"上一曲","Previous","Предыдущий","Précédent","前の曲","Vorheriger","Anterior","Anterior"});
        M.put("next", new String[]{"下一曲","Next","Следующий","Suivant","次の曲","Nächster","Siguiente","Próxima"});
        M.put("stopPlay", new String[]{"停止","Stop","Стоп","Arrêter","停止","Stopp","Detener","Parar"});
        M.put("restart", new String[]{"从头","From start","С начала","Depuis le début","最初から","Von vorn","Desde el inicio","Do início"});
        M.put("volume", new String[]{"音量","Volume","Громкость","Volume","音量","Lautstärke","Volumen","Volume"});
        M.put("audioBus", new String[]{"音频（每路音源的输出 / 监听）","Audio (output / monitor per source)","Звук (выход / монитор для каждого источника)","Audio (sortie / écoute par source)","オーディオ（音源ごとの出力 / モニター）","Audio (Ausgabe / Monitor je Quelle)","Audio (salida / monitor por fuente)","Áudio (saída / monitor por fonte)"});
        M.put("srcMic", new String[]{"麦克风","Microphone","Микрофон","Microphone","マイク","Mikrofon","Micrófono","Microfone"});
        M.put("srcPlayer", new String[]{"播放器","Player","Плеер","Lecteur","プレーヤー","Player","Reproductor","Player"});
        M.put("outMode", new String[]{"输出","Output","Выход","Sortie","出力","Ausgabe","Salida","Saída"});
        M.put("monMode", new String[]{"监听","Monitor","Монитор","Écoute","モニター","Monitor","Monitor","Monitor"});
        M.put("hideTrack", new String[]{"隐藏该轨道","Hide this track","Скрыть дорожку","Masquer cette piste","このトラックを隠す","Diese Spur ausblenden","Ocultar esta pista","Ocultar esta faixa"});
        M.put("showTrack", new String[]{"显示该轨道","Show this track","Показать дорожку","Afficher cette piste","このトラックを表示","Diese Spur einblenden","Mostrar esta pista","Mostrar esta faixa"});
        M.put("lockVol", new String[]{"锁定音量","Lock volume","Заблокировать громкость","Verrouiller le volume","音量をロック","Lautstärke sperren","Bloquear el volumen","Bloquear o volume"});
        M.put("unlockVol", new String[]{"解锁音量","Unlock volume","Разблокировать громкость","Déverrouiller le volume","音量のロックを解除","Lautstärke entsperren","Desbloquear el volumen","Desbloquear o volume"});
        M.put("lockTag", new String[]{"🔒 ","🔒 ","🔒 ","🔒 ","🔒 ","🔒 ","🔒 ","🔒 "});
        M.put("mixerOpts", new String[]{"选项","Options","Параметры","Options","オプション","Optionen","Opciones","Opções"});
        M.put("showHidden", new String[]{"显示隐藏轨道","Show hidden tracks","Показать скрытые дорожки","Afficher les pistes masquées","非表示のトラックを表示","Verborgene Spuren zeigen","Mostrar pistas ocultas","Mostrar faixas ocultas"});
        M.put("noHidden", new String[]{"没有隐藏的轨道","No hidden tracks","Скрытых дорожек нет","Aucune piste masquée","非表示のトラックはありません","Keine verborgenen Spuren","No hay pistas ocultas","Nenhuma faixa oculta"});
        M.put("allHidden", new String[]{"所有轨道都已隐藏，用下方的「选项」恢复","All tracks are hidden — use Options below to restore","Все дорожки скрыты — верните их через «Параметры» ниже","Toutes les pistes sont masquées — utilisez « Options » ci-dessous","すべてのトラックが非表示です。下の「オプション」から戻せます","Alle Spuren sind ausgeblendet — unten über „Optionen“ wiederherstellen","Todas las pistas están ocultas: usa «Opciones» abajo","Todas as faixas estão ocultas — use «Opções» abaixo"});
        M.put("advMixer", new String[]{"高级混音器设置","Advanced mixer","Дополнительный микшер","Mixeur avancé","詳細ミキサー","Erweiterter Mixer","Mezclador avanzado","Mixer avançado"});
        /* ---- 首次启动的隐私政策（华为应用市场要求） ---- */
        M.put("privacyTitle", new String[]{"隐私政策","Privacy Policy",null,null,null,null,null,null});
        M.put("privacyAgree", new String[]{"同意并继续","Agree and continue",null,null,null,null,null,null});
        M.put("privacyDeny", new String[]{"不同意并退出","Disagree and exit",null,null,null,null,null,null});
        M.put("privacyMore", new String[]{"查看完整隐私政策","Read the full policy",null,null,null,null,null,null});
        /* ---- 权限用途说明（申请权限前用 Toast 告知用途，vivo / 华为要求） ---- */
        M.put("permCamBody", new String[]{"相机权限用于采集画面，只在你自己的局域网内共享给 OBS 或浏览器，不上传服务器；拒绝不影响其它功能。","Camera is used to capture the picture and share it inside your own Wi-Fi only, never uploaded; declining keeps other features working.",null,null,null,null,null,null});
        M.put("permMicBody", new String[]{"麦克风权限用于采集现场声音，与画面一起在局域网内共享，不录音存档、不上传服务器。","Microphone is used to capture sound and share it with the video inside your own Wi-Fi; it is never recorded or uploaded.",null,null,null,null,null,null});
        M.put("permNotiBody", new String[]{"通知权限用于显示「服务正在运行」的常驻通知，方便你随时从通知栏停止服务。","Notifications show the persistent “service running” notice so you can stop the service from the notification bar.",null,null,null,null,null,null});
        /* ---- 播放列表选项卡（播放列表 / 播放列表场景集合） ---- */
        M.put("plTabSets", new String[]{"播放列表场景集合","Playlist set scenes",null,null,null,null,null,null});
        M.put("propsTitle", new String[]{"属性","Properties",null,null,null,null,null,null});
        M.put("propOutput", new String[]{"输出到局域网（给 OBS / 浏览器）","Output to the LAN (OBS / browsers)",null,null,null,null,null,null});
        M.put("propMonitor", new String[]{"本地监听（本机扬声器/耳机）","Monitor locally (speaker / headphones)",null,null,null,null,null,null});
        M.put("propMute", new String[]{"静音","Mute",null,null,null,null,null,null});
        M.put("propGain", new String[]{"增益","Gain",null,null,null,null,null,null});
        M.put("propSync", new String[]{"同步延迟","Sync delay",null,null,null,null,null,null});
        M.put("propMicInfo", new String[]{"手机麦克风 · 48 kHz · 2 声道；开关在面板上点这一行。","Phone microphone · 48 kHz · 2 ch. Toggle it by tapping the row in the panel.",null,null,null,null,null,null});
        M.put("propPlInfo", new String[]{"播放列表源 · 当前 %d 首 · 集合：%s。切歌与循环在「播放列表」页。","Player source · %d track(s) · set: %s. Switch tracks on the Playlist tab.",null,null,null,null,null,null});
        M.put("plTabSources", new String[]{"播放源","Sources",null,null,null,null,null,null});
        M.put("srcPlayer", new String[]{"媒体播放器","Media player",null,null,null,null,null,null});
        M.put("srcMic", new String[]{"麦克风","Microphone",null,null,null,null,null,null});
        M.put("srcRemove", new String[]{"移除哪个源","Remove which source","Какой источник убрать","Retirer quelle source","どのソースを削除","Welche Quelle entfernen","Quitar qué fuente","Remover qual fonte"});
        M.put("srcPick", new String[]{"切换要编辑的媒体源","Switch the media source to edit",null,null,null,null,null,null});
        M.put("srcNoTrack", new String[]{"这个源还没有曲目：先在播放列表里给它加歌","This source has no tracks yet — add some in Playlist",null,null,null,null,null,null});
        M.put("playOn", new String[]{"播放中","playing",null,null,null,null,null,null});
        M.put("srcHint3", new String[]{"点一行选中它（播放列表跟着它）；点眼睛切这一路的可见性；双击或长按开属性。↑↓ 调顺序，+ − 增删。","Tap a row to select it (Playlist follows); tap the eye to toggle its visibility; double-tap or long-press for properties. ↑↓ reorder, + − add/remove.",null,null,null,null,null,null});
        M.put("srcEdit", new String[]{"正在编辑","Editing","Редактируется","En cours d'édition","編集中","In Bearbeitung","Editando","Editando"});
        M.put("srcAdd", new String[]{"添加源","Add source",null,null,null,null,null,null});
        M.put("srcAddNone", new String[]{"所有源都已经在这个场景里了","Every source is already in this scene",null,null,null,null,null,null});
        M.put("srcMicAlready", new String[]{
            "这个场景里已经有一路录音设备了（一个场景只挂一路）。要换输入设备去「设置 · 音频 · 录音设备（麦克风）」；要把这一路从场景里去掉，用源列表下面的减号。",
            "This scene already has a recording device — a scene can hold only one. Change the input in Settings · Audio · Recording device (mic); remove it from the scene with the minus button under the source list.",
            null,null,null,null,null,null});
        M.put("srcKeepPlayer", new String[]{"播放器源不能移除，至少要留一个源","The player source stays — a scene needs at least one source",null,null,null,null,null,null});
        M.put("srcHint", new String[]{"点一行启用或停用；↑↓ 调顺序，+ − 增删。这里列的就是当前场景实际输出的那几路。","Tap a row to toggle it; ↑↓ reorder, + − add/remove. These are the sources this scene actually outputs.",null,null,null,null,null,null});
        M.put("sceneHint", new String[]{"点一下切到这个场景（按它挂的源启停播放器与麦克风）；长按可改名或删除。","Tap to switch (its sources start or stop the player and mic); long-press to rename or delete.",null,null,null,null,null,null});
        M.put("devSection", new String[]{"集合级设备","Collection-level devices",null,null,null,null,null,null});
        M.put("devAudio", new String[]{"录音设备（麦克风）","Recording device (mic)",null,null,null,null,null,null});
        M.put("devHint", new String[]{"属于整套集合，切集合才跟着变；场景里挂的源是另一层。","Belongs to the whole collection and follows it when you switch collections; the sources inside a scene are a different layer.",null,null,null,null,null,null});
        M.put("sceneSection", new String[]{"场景","Scenes",null,null,null,null,null,null});
        M.put("sceneNew", new String[]{"新建场景","New scene",null,null,null,null,null,null});
        M.put("sceneNewOk", new String[]{"场景已新建","Scene created",null,null,null,null,null,null});
        M.put("sceneNameFmt", new String[]{"场景","Scene",null,null,null,null,null,null});
        M.put("sceneDel", new String[]{"删除场景","Delete scene",null,null,null,null,null,null});
        M.put("sceneKeepOne", new String[]{"至少要留一个场景","At least one scene must remain",null,null,null,null,null,null});
        M.put("srcCountFmt", new String[]{"%d 个源","%d sources",null,null,null,null,null,null});
        M.put("recDevices", new String[]{"录音设备","Recording devices",null,null,null,null,null,null});
        M.put("recMic", new String[]{"麦克风（手机 MIC）","Microphone (phone MIC)",null,null,null,null,null,null});
        M.put("recOn", new String[]{"已启用","On",null,null,null,null,null,null});
        M.put("recOff", new String[]{"已停用","Off",null,null,null,null,null,null});
        M.put("listCountFmt", new String[]{"%d 首 · 集合：%s","%d track(s) · set: %s",null,null,null,null,null,null});
        M.put("trackCountFmt", new String[]{"%d 首","%d track(s)",null,null,null,null,null,null});
        M.put("privacyOpenWeb", new String[]{"在浏览器打开","Open in browser",null,null,null,null,null,null});
        M.put("termuxUpdate", new String[]{"更新Termux终端CamCtl(Camera Streaming Service Controller)控制台程序","Update the Termux CamCtl (Camera Streaming Service Controller) console program",null,null,null,null,null,null});
        M.put("termuxSetup", new String[]{"安装Termux终端(自动初始化环境)","Install Termux terminal (auto-initialize environment)",null,null,null,null,null,null});
        M.put("termuxSetupWarnTitle", new String[]{"安装 Termux 终端 / 初始化环境","Install Termux / initialize environment",null,null,null,null,null,null});
        M.put("termuxSetupWarnBody", new String[]{"这一步会用到两样东西，先确认你清楚：\n\n· ADB —— 只有当 Termux 还没装、或者没打开 Allow External Apps 时才需要。这两种情况下 APP 自己送不进命令，只能用 ADB 装包，或用 adb shell run-as com.termux 去改它的配置。\n· Termux 的 Allow External Apps 权限（~/.termux/termux.properties 里的 allow-external-apps = true）—— APP 靠它把命令送进 Termux 执行。\n\n继续之后：已经装了 Termux 就自动写入这项配置并刷新 camctl；没装则打开官方下载页，并把 adb 安装命令复制到剪贴板。","Two things are involved here, make sure you are fine with them:\n\n· ADB — only needed when Termux is not installed yet, or Allow External Apps is still off. In those two cases the app cannot push commands in by itself, so you either install the package over ADB or flip Termux's config with adb shell run-as com.termux.\n· Termux's Allow External Apps permission (allow-external-apps = true in ~/.termux/termux.properties) — this is what lets the app hand commands to Termux.\n\nIf you continue: with Termux installed it writes that setting and refreshes camctl; without it, the official download page opens and the adb install command is copied to the clipboard.",null,null,null,null,null,null});
        M.put("termuxSetupGo", new String[]{"继续","Continue",null,null,null,null,null,null});
        M.put("adbInject", new String[]{"ADB 注入 Termux 配置（无线调试）","Inject Termux config over ADB (wireless debugging)",null,null,null,null,null,null});
        M.put("adbPairTitle", new String[]{"配对无线调试","Pair wireless debugging",null,null,null,null,null,null});
        M.put("adbPairBody", new String[]{"先在 设置 → 系统 → 开发者选项 → 无线调试 里点「使用配对码配对设备」，把弹窗里的 6 位配对码填到下面。配对窗口一关就失效。\n\n配对成功后，APP 会用 run-as com.termux 直接改写 allow-external-apps，之后不用再碰 ADB。","Open Settings → System → Developer options → Wireless debugging, tap \"Pair device with pairing code\" and enter the 6-digit code below. The code dies once that dialog closes.\n\nOnce paired, the app writes allow-external-apps via run-as com.termux and you never need ADB again.",null,null,null,null,null,null});
        M.put("adbPairHint", new String[]{"6 位配对码","6-digit pairing code",null,null,null,null,null,null});
        M.put("adbPairOk", new String[]{"开始配对","Pair now",null,null,null,null,null,null});
        M.put("adbPairBadCode", new String[]{"配对码要 6 位","The pairing code has 6 digits",null,null,null,null,null,null});
        M.put("adbInjectDone", new String[]{"已注入 Termux 配置","Termux config injected",null,null,null,null,null,null});
        M.put("notifyChannel", new String[]{"操作过程","Operation progress",null,null,null,null,null,null});
        M.put("notifyChannelDesc", new String[]{"配置 Termux 时的步骤说明与确认","Step-by-step notes and confirmations while configuring Termux",null,null,null,null,null,null});
        M.put("ntBeforeTitle", new String[]{"即将改写 Termux 配置","About to rewrite the Termux config",null,null,null,null,null,null});
        M.put("ntBeforeBody", new String[]{"要改的：termux.properties 第 21 行 → allow-external-apps = true；第 1-20 行那段模板注释一个字不动。\n\n为什么改：APP 要把 camctl 命令送进 Termux 执行，必须由 Termux 自己允许「外部应用调用」，这个开关就是它唯一的准入凭据；不开，任何命令都送不进去。","What: line 21 of termux.properties → allow-external-apps = true. The template comments on lines 1-20 stay untouched.\n\nWhy: for the app to hand camctl commands to Termux, Termux itself has to allow external callers; that switch is the only admission ticket. Without it nothing gets in.",null,null,null,null,null,null});
        M.put("ntAfterTitle", new String[]{"Termux 配置已改好","Termux config updated",null,null,null,null,null,null});
        M.put("ntAfterBody", new String[]{"接下来要装 camctl（Camera Streaming Service Controller）—— 它是 Termux 端的命令行控制台：查运行状态、开停相机、改网络与端口、抓日志、更新 APP、导出导入配置，口令和视图权限跟 APP 里那套完全一致。\n\n装它只是往 ~/.termux 同级的 $PREFIX/bin 里放一个可执行文件，不改任何系统设置。","Next is camctl (Camera Streaming Service Controller) — the command-line console on the Termux side: check status, start/stop the camera, change network and ports, pull logs, update the app, export/import config; it shares the exact same passwords and view permissions as the app.\n\nInstalling it only drops one executable into $PREFIX/bin — no system settings are touched.",null,null,null,null,null,null});
        M.put("ntAskTitle", new String[]{"Termux 那边装好了吗？","Is the Termux side ready?",null,null,null,null,null,null});
        M.put("ntAskBody", new String[]{"Termux 本体和它需要的组件如果已经就绪，点「已就绪，继续」，APP 接着把 camctl 装进去；还没好就点「先不继续」，回头再弄。这一步只在本机应用内传递，不需要任何提权通道。","If Termux and its components are in place, tap \"Ready, continue\" and the app installs camctl; otherwise tap \"Not now\". This check stays inside the app — no privilege channel involved.",null,null,null,null,null,null});
        M.put("ntAskOk", new String[]{"已就绪，继续","Ready, continue",null,null,null,null,null,null});
        M.put("ntAskNo", new String[]{"先不继续","Not now",null,null,null,null,null,null});
        M.put("ntToastRun", new String[]{"运行：%s","Run: %s",null,null,null,null,null,null});
        M.put("ntToastNext", new String[]{"运行完成请在通知面板点击下一步。","When it finishes, tap next in the notification panel.",null,null,null,null,null,null});
        M.put("guideTitle", new String[]{"操作指导","Guided steps",null,null,null,null,null,null});
        M.put("guideBody", new String[]{"接下来会改 Termux 里的配置、装 camctl，并且用语音把每一步念给你听：哪一屏选哪一项、生成出来的地址是哪一条、为什么这么选。\n\n此文案由沈诗淳[江苏商贸职业学院-人工智能-计算机网络(2503)]策划。\n\n如果不想指导，可以选下面那句「我已知道操作步骤，请不要指导我操作。」，之后就不再弹框、也不再念；想恢复，长按「安装Termux终端(自动初始化环境)」按钮。","Next we touch the Termux config and install camctl, and read each step out loud: which entry to pick on each screen, which URL comes out of it, and why that choice.\n\nThis script is planned by Shen Shichun [Jiangsu Vocational College of Commerce - School of AI - Computer Networks, class 2503].\n\nIf you would rather not be guided, pick \"I know the steps, skip the guidance.\" below; no more dialogs and no more speech. To turn it back on, long-press the install button.",null,null,null,null,null,null});
        M.put("guideOk", new String[]{"继续，听指导","Continue with guidance",null,null,null,null,null,null});
        M.put("guideSkip", new String[]{"我已知道操作步骤，请不要指导我操作。","I know the steps, skip the guidance.",null,null,null,null,null,null});
        M.put("guideOffToast", new String[]{"操作指导已关闭（长按「安装Termux终端」可恢复）","Guidance off. Long-press the install button to restore.",null,null,null,null,null,null});
        M.put("guideOnToast", new String[]{"操作指导已开启","Guidance on",null,null,null,null,null,null});
        M.put("guideBackTitle", new String[]{"重新打开操作指导？","Turn guidance back on?",null,null,null,null,null,null});
        M.put("guideBackBody", new String[]{"打开后，下次初始化 Termux 前会再问一次要不要听指导，并继续语音播报换源要点。","Once on, the next Termux setup asks again and resumes the spoken mirror guidance.",null,null,null,null,null,null});
        M.put("guideBackOk", new String[]{"打开指导","Turn on",null,null,null,null,null,null});
        M.put("speakCredit", new String[]{"这段文案由沈诗淳，江苏商贸职业学院，人工智能学院，计算机网络二五零三班，策划。以后不想听指导，就在操作前弹出的警告框里选，我已知道操作步骤，请不要指导我操作。","This script is planned by Shen Shichun, Jiangsu Vocational College of Commerce, School of Artificial Intelligence, Computer Networks class 2503. If you stop wanting guidance, choose the skip option in the warning box before the next run.",null,null,null,null,null,null});
        M.put("ntProgTitle", new String[]{"初始化 Termux 环境","Setting up Termux",null,null,null,null,null,null});
        M.put("ntProgStep1", new String[]{"正在确认 Termux 命令通道（后台执行，不用管它）","Checking the Termux command channel (background, nothing to do)",null,null,null,null,null,null});
        M.put("ntProgStep2", new String[]{"正在后台安装 camctl 控制台程序","Installing the camctl console in the background",null,null,null,null,null,null});
        M.put("ntProgStep3", new String[]{"正在写配置、检查 curl 与 base64","Writing config, checking curl and base64",null,null,null,null,null,null});
        M.put("ntProgDone", new String[]{"Termux 环境初始化完成","Termux environment ready",null,null,null,null,null,null});
        M.put("speakRepo", new String[]{
                "换源这么点。第一屏问你要镜像组还是单条镜像，直接回车，默认就是镜像组，旁边写着推荐。"
              + "第二屏问用哪一组的镜像，方向键往下走到第三项，Mirrors in Chinese Mainland，按空格打上星号，再回车。"
              + "定下来以后主库是 https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main，root 库是 termux-root，图形库是 termux-x11，都挂在清华 TUNA 下面。"
              + "为什么是它：官方源在境外，国内直连常只有几十 KB 每秒甚至超时；TUNA 有国内节点，同一批包能到几 MB 每秒；每小时同步一次上游，包不会版本对不上；而且走 HTTPS，pkg 的签名校验照旧生效。"
              + "要是想钉死一条，就在第一屏选 Single mirror，列表里挑 mirrors.tuna.tsinghua.edu.cn 那一行，描述是 Mirror by Tsinghua University TUNA Association。",
                "Here is exactly what to tap. Screen one asks whether you want a mirror group or a single mirror, just press enter, the group option is preselected and marked recommended. "
              + "Screen two asks which group, move down to the third entry, Mirrors in Chinese Mainland, hit space to put the star on it, then enter. "
              + "After that the main repo is https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main, root is termux-root and x11 is termux-x11, all under Tsinghua TUNA. "
              + "Why this one: the official mirrors sit outside China where direct links crawl at tens of kilobytes or time out; TUNA has domestic nodes serving the same packages at megabytes; it syncs upstream hourly so versions never drift; and it is HTTPS, so pkg signature checks still apply. "
              + "If you would rather pin one mirror, pick Single mirror on screen one and choose the mirrors.tuna.tsinghua.edu.cn row, described as Mirror by Tsinghua University TUNA Association.",
                null,null,null,null,null,null});
        M.put("adbInjectFail", new String[]{"注入没成功","Injection failed",null,null,null,null,null,null});
        M.put("termuxAutoInstall", new String[]{"没检测到 Termux，正在自动下载并按 ABI 拉起安装…","Termux not found: downloading and launching the installer automatically…",null,null,null,null,null,null});
        M.put("termuxDownloading", new String[]{"正在下载 Termux","Downloading Termux",null,null,null,null,null,null});
        M.put("termuxDownloadFail", new String[]{"Termux 下载/安装没成功","Termux download/install failed",null,null,null,null,null,null});
        M.put("termuxInstallPrompt", new String[]{"请在系统安装界面点「安装」，装完会自动继续初始化","Tap Install in the system installer — initialization continues automatically",null,null,null,null,null,null});
        M.put("termuxAllowInstall", new String[]{"需要先允许本应用安装应用，请打开开关后回来再点一次","Allow this app to install packages first, then come back and tap again",null,null,null,null,null,null});
        M.put("termuxWorking", new String[]{"正在和 Termux 通信…","Talking to Termux…",null,null,null,null,null,null});
        M.put("quit", new String[]{"退出应用","Quit",null,null,null,null,null,null});
        M.put("video", new String[]{"视频","Video",null,null,null,null,null,null});
        M.put("audio", new String[]{"声音","Audio",null,null,null,null,null,null});
        M.put("bossKey", new String[]{"老板键","Boss key",null,null,null,null,null,null});
        M.put("bossHint", new String[]{"OBS 那套全局热键：接上外接键盘后，在任意界面按组合键都会立即停止推流并回到桌面。需要先开启「无障碍」权限。","OBS-style global hotkey: with an external keyboard attached, the shortcut works on any screen and instantly stops streaming and returns to the home screen. Requires the Accessibility permission.",null,null,null,null,null,null});
        M.put("optBossOn", new String[]{"启用老板键","Enable boss key",null,null,null,null,null,null});
        M.put("bossPress", new String[]{"连按次数","Press count",null,null,null,null,null,null});
        M.put("vRotation", new String[]{"旋转","Rotation",null,null,null,null,null,null});
        M.put("vRotAuto", new String[]{"自动（跟随设备）","Auto (follow device)",null,null,null,null,null,null});
        M.put("aMic", new String[]{"麦克风音频","Microphone audio",null,null,null,null,null,null});
        M.put("aGuideMute", new String[]{"静音语音提示","Mute voice prompts",null,null,null,null,null,null});
        M.put("aBusInfo", new String[]{"音频总线：48 kHz / 立体声（固定）","Audio bus: 48 kHz / stereo (fixed)",null,null,null,null,null,null});
        M.put("vHint", new String[]{"采集与输出尺寸、帧率、方向。","Capture size, frame rate and orientation.",null,null,null,null,null,null});
        M.put("bossHotkey", new String[]{"全局热键","Global hotkey",null,null,null,null,null,null});
        M.put("bossAccOk", new String[]{"无障碍权限：已开启","Accessibility: enabled",null,null,null,null,null,null});
        M.put("bossAccNo", new String[]{"无障碍权限：未开启","Accessibility: not enabled",null,null,null,null,null,null});
        M.put("bossKbOk", new String[]{"外接键盘：已检测到","External keyboard: detected",null,null,null,null,null,null});
        M.put("bossKbNo", new String[]{"外接键盘：未检测到（热键不生效）","External keyboard: not detected (hotkey inactive)",null,null,null,null,null,null});
        M.put("bossGrantToast", new String[]{"老板键要「无障碍」权限：请在设置里打开「老板键（全局热键）」，回来即可生效","Boss key needs Accessibility: enable \"Boss key (global hotkey)\" in Settings, then come back",null,null,null,null,null,null});
        M.put("bossFrontHint", new String[]{"没有键盘时：APP 在前台，连按音量下键也能触发。","Without a keyboard: pressing volume-down repeatedly works while this app is in front.",null,null,null,null,null,null});
        M.put("vFilter", new String[]{"缩放滤波器","Scaling filter",null,null,null,null,null,null});
        M.put("vfDisable", new String[]{"Disabled（点采样，最锐利）","Disabled (point sample, sharpest)",null,null,null,null,null,null});
        M.put("vfBilinear", new String[]{"Bilinear（默认）","Bilinear (default)",null,null,null,null,null,null});
        M.put("vfBicubic", new String[]{"Bicubic（更平滑）","Bicubic (smoother)",null,null,null,null,null,null});
        M.put("vfLanczos", new String[]{"Lanczos（细节保留最好）","Lanczos (best detail)",null,null,null,null,null,null});
        M.put("vfArea", new String[]{"Area（缩小时最干净）","Area (cleanest when shrinking)",null,null,null,null,null,null});
        M.put("optDynRate", new String[]{"动态码率","Dynamic bitrate",null,null,null,null,null,null});
        M.put("dynRateNow", new String[]{"当前画质：","Current quality: ",null,null,null,null,null,null});
        M.put("dynRateHint", new String[]{"按实际发送速度自动升降画质：卡了降、顺了升","Quality follows the real send speed: drops when it lags, climbs when it is fine",null,null,null,null,null,null});
        M.put("aGlobalDevs", new String[]{"全局音频设备","Global audio devices",null,null,null,null,null,null});
        M.put("aMicDev", new String[]{"麦克风","Microphone / Aux",null,null,null,null,null,null});
        M.put("aAudioDev", new String[]{"播放器音频","Desktop audio (in-app player)",null,null,null,null,null,null});
        M.put("aMonDev", new String[]{"监听设备","Monitoring device",null,null,null,null,null,null});
        M.put("monDevSwitched", new String[]{"监听已切到","Monitoring switched to",null,null,null,null,null,null});
        M.put("monDevOffKept", new String[]{"监听已关（各轨道的监听开关保留）","Monitoring off (per-track switches kept)",null,null,null,null,null,null});
        M.put("monDevNone", new String[]{"这一页没枚举到任何输出设备（系统偶尔会这样）。退出重进一次，或者插上耳机 / 连上蓝牙再看。","No output device was enumerated on this page (the system does this now and then). Leave and reopen it, or plug in a headset / connect Bluetooth.",null,null,null,null,null,null});
        M.put("aDevOff", new String[]{"已禁用","Disabled",null,null,null,null,null,null});
        M.put("aDevDefault", new String[]{"默认设备","Default device",null,null,null,null,null,null});
        M.put("aMonHint", new String[]{"监听把采到的声音播到你选的输出上；用扬声器监听得离远点，不然会啸叫。","Monitoring plays captured audio to the output you pick; keep your distance from the speakers or it will howl.",null,null,null,null,null,null});
        M.put("terminal", new String[]{"终端","Terminal",null,null,null,null,null,null});
        M.put("termDesc", new String[]{"Termux 是这台手机上的命令行终端；下面这几个按钮管的就是它和 camctl 的对接。","Termux is the command line on this phone; these buttons wire it up to camctl.",null,null,null,null,null,null});
        M.put("termState", new String[]{"状态：","Status: ",null,null,null,null,null,null});
        M.put("termOk", new String[]{"Termux 已安装，RUN_COMMAND 权限已给","Termux installed, RUN_COMMAND granted",null,null,null,null,null,null});
        M.put("termNoApp", new String[]{"没装 Termux（点最下面那个按钮装）","Termux is not installed (use the last button)",null,null,null,null,null,null});
        M.put("termNoPerm", new String[]{"Termux 已装，但 RUN_COMMAND 权限没给","Termux installed, RUN_COMMAND not granted",null,null,null,null,null,null});
        M.put("termNoSvc", new String[]{"Termux 服务没起来，去 Termux 里开一次","Termux service not running, open Termux once",null,null,null,null,null,null});
        M.put("termNoReply", new String[]{"Termux 没回执（部分系统如此）","No reply from Termux (normal on some ROMs)",null,null,null,null,null,null});
        M.put("termHint", new String[]{"第一次用建议顺序：安装 Termux 终端 → ADB 注入 Termux 配置 → 更新 camctl；之后只要「在 Termux 终端打开控制台」就能进配置视图。长按「安装 Termux 终端」可以重新打开使用指导。","First run: Install Termux → Inject config over ADB → Update camctl. After that, \"Open console in Termux\" is enough. Long-press the install button to reopen the guide.",null,null,null,null,null,null});
        M.put("outAudio", new String[]{"音频编码","Audio encoding",null,null,null,null,null,null});
        M.put("aReconnectHint", new String[]{"改动对之后建立的音频连接生效，已连着的（例如 OBS 的音频源）重连一次即可。","Changes apply to new audio connections; reconnect an existing one (e.g. OBS audio source) to pick it up.",null,null,null,null,null,null});
        M.put("outResOut", new String[]{"输出分辨率（编码尺寸）","Output (scaled) resolution",null,null,null,null,null,null});
        M.put("outResSrc", new String[]{"跟随采集","Same as capture",null,null,null,null,null,null});
        M.put("aRate", new String[]{"采样率","Sample rate",null,null,null,null,null,null});
        M.put("aCh", new String[]{"声道","Channels",null,null,null,null,null,null});
        M.put("aChStereo", new String[]{"立体声","Stereo",null,null,null,null,null,null});
        M.put("aChMono", new String[]{"单声道","Mono",null,null,null,null,null,null});
        M.put("srcUnreachable", new String[]{"未取到","not reached",null,null,null,null,null,null});
        M.put("optStatsOnStart", new String[]{"启动时显示一次状态","Open the stats dialog on startup",null,null,null,null,null,null});
        M.put("optHideCapture", new String[]{"截屏/录屏时隐藏本界面（自己也截不了图）","Hide this window from screen capture (screenshots will be blank)",null,null,null,null,null,null});
        M.put("optBgOnStart", new String[]{"启动后直接进后台","Minimize to background when started",null,null,null,null,null,null});
        M.put("statsTitle", new String[]{"状态","Stats",null,null,null,null,null,null});
        M.put("optDevName", new String[]{"设备名称","Device name",null,null,null,null,null,null});
        M.put("devNameHint", new String[]{"显示在标题栏，留空就用默认名","Shown in the title bar; leave empty for the default",null,null,null,null,null,null});
        M.put("optAutoStart", new String[]{"打开应用就自动开始推流","Start streaming when the app opens",null,null,null,null,null,null});
        M.put("optBgOnBack", new String[]{"按返回键只退到后台（服务不停）","Back key only sends the app to background",null,null,null,null,null,null});
        M.put("optKeepAwake", new String[]{"界面打开时保持屏幕常亮","Keep the screen on while the UI is open",null,null,null,null,null,null});
        M.put("optBootStart", new String[]{"开机登录后自动启动服务","Start the service automatically after boot",null,null,null,null,null,null});
        M.put("sceneEditor", new String[]{"场景编辑器","Scene editor",null,null,null,null,null,null});
        M.put("sceneLayout", new String[]{"画面布局","Layout",null,null,null,null,null,null});
        M.put("camSrc", new String[]{"摄像头","Camera",null,null,null,null,null,null});
        M.put("camSrcSub", new String[]{"固定底层 · 不可删","Fixed bottom layer",null,null,null,null,null,null});
        M.put("camSrcTip", new String[]{"摄像头是场景的必备底层，一直铺满整幅，不能在源列表里删掉或隐藏","The camera is the mandatory bottom layer of a scene: always full-frame, cannot be removed or hidden",null,null,null,null,null,null});
        M.put("sceneSize", new String[]{"场景画面尺寸","Scene canvas size",null,null,null,null,null,null});
        M.put("sizeIn", new String[]{"输入尺寸","Input size",null,null,null,null,null,null});
        M.put("sizeEdge", new String[]{"按右下边缘自动（裁掉空边）","Auto from right/bottom edge",null,null,null,null,null,null});
        M.put("startup", new String[]{"启动","Startup",null,null,null,null,null,null});
        M.put("notices", new String[]{"确认提示","Confirmations",null,null,null,null,null,null});
        M.put("optAutoCheck", new String[]{"启动时自动检查更新（没新版不打扰）","Check for updates on startup (silent unless there is one)",null,null,null,null,null,null});
        M.put("optConfirmExit", new String[]{"退出前确认","Confirm before exiting",null,null,null,null,null,null});
        M.put("optConfirmStart", new String[]{"开始推流前确认","Warn before starting the stream",null,null,null,null,null,null});
        M.put("optConfirmStop", new String[]{"停止推流前确认","Warn before stopping the stream",null,null,null,null,null,null});
        M.put("exitAskTitle", new String[]{"退出应用","Exit the app",null,null,null,null,null,null});
        M.put("exitAskBody", new String[]{"服务在跑的时候退出，推流会断掉。确定退出？","Leaving while the service runs will cut the stream. Exit anyway?",null,null,null,null,null,null});
        M.put("startAskTitle", new String[]{"开始推流","Start streaming",null,null,null,null,null,null});
        M.put("startAskBody", new String[]{"确定启动相机推流服务？","Start the camera streaming service?",null,null,null,null,null,null});
        M.put("stopAskTitle", new String[]{"停止推流","Stop streaming",null,null,null,null,null,null});
        M.put("stopAskBody", new String[]{"确定停止相机推流服务？","Stop the camera streaming service?",null,null,null,null,null,null});
        M.put("general", new String[]{"通用","General",null,null,null,null,null,null});
        M.put("language", new String[]{"语言","Language",null,null,null,null,null,null});
        M.put("langSystem", new String[]{"跟随系统","Follow system",null,null,null,null,null,null});
        M.put("uiStyle", new String[]{"界面样式","Interface style",null,null,null,null,null,null});
        M.put("about", new String[]{"关于","About",null,null,null,null,null,null});
        M.put("aboutVer", new String[]{"版本 %1$s（versionCode %2$d）","Version %1$s (versionCode %2$d)",null,null,null,null,null,null});
        M.put("aboutPkg", new String[]{"包名 %1$s","Package %1$s",null,null,null,null,null,null});
        M.put("settings", new String[]{"设置","Settings",null,null,null,null,null,null});
        M.put("storage", new String[]{"存储","Storage",null,null,null,null,null,null});
        M.put("back", new String[]{"\u2039 返回","\u2039 Back",null,null,null,null,null,null});
        M.put("cleanupApkDesc", new String[]{"只列出本机已经装过、且版本不比已装版本新的 .apk（更新包、随包下发的 Termux 安装包等）。点一下先给清单，确认后才删。","Only .apk files whose package is already installed on this device and whose versionCode is not newer are listed. Tap to see the list first; nothing is deleted before you confirm.",null,null,null,null,null,null});
        M.put("cleanupApk", new String[]{"清理已安装的安装包","Clean up installed APKs",null,null,null,null,null,null});
        M.put("cleanupApkNone", new String[]{"没有可清理的安装包","Nothing to clean",null,null,null,null,null,null});
        M.put("cleanupApkAsk", new String[]{"找到 %1$d 个已经装过的安装包，共 %2$s：\n\n%3$s\n\n删掉这些文件？","Found %1$d APKs that are already installed, total %2$s:\n\n%3$s\n\nDelete them?",null,null,null,null,null,null});
        M.put("cleanupApkDone", new String[]{"已清理 %1$d 个，释放 %2$s","Cleaned %1$d file(s), freed %2$s",null,null,null,null,null,null});
        M.put("cleanupApkSome", new String[]{"已清理 %1$d 个（释放 %2$s），还有 %3$d 个删不掉","Cleaned %1$d (%2$s freed), %3$d could not be deleted",null,null,null,null,null,null});
        M.put("termuxUpdateDone", new String[]{"已在 Termux 新会话里执行更新 —— 看到 CAMCTL_OK 就是成功","Update started in a new Termux session — CAMCTL_OK means it worked",null,null,null,null,null,null});
        M.put("cleanPkgs", new String[]{"清理装过留下的安装包","Clean up leftover installers",null,null,null,null,null,null});
        M.put("cleanDone", new String[]{"已清理安装包","Installers cleaned",null,null,null,null,null,null});
        M.put("cleanScanning", new String[]{"正在扫描安装包","Scanning for installers",null,null,null,null,null,null});
        M.put("cleanDeleting", new String[]{"正在删除安装包","Deleting installers",null,null,null,null,null,null});
        M.put("cleanDeletingN", new String[]{"正在删除安装包 %1$d/%2$d","Deleting installers %1$d/%2$d",null,null,null,null,null,null});
        M.put("cleanFailed", new String[]{"清理没做完：%1$s","Cleanup did not finish: %1$s",null,null,null,null,null,null});
        M.put("termuxSetupDone", new String[]{"已在 Termux 新会话里初始化 —— 看到 ENV_DONE 就是成功","Init started in a new Termux session — ENV_DONE means it worked",null,null,null,null,null,null});
        M.put("termuxFailed", new String[]{"操作没成功","Operation failed",null,null,null,null,null,null});
        M.put("termuxNeedTermux", new String[]{"没检测到 Termux：adb 安装命令已复制到剪贴板，同时打开官方下载页","Termux not found: the adb install command is on the clipboard and the official download page is opening",null,null,null,null,null,null});
        M.put("termuxManualTitle", new String[]{"需要先打开 Allow External Apps","Allow External Apps has to be enabled first",null,null,null,null,null,null});
        M.put("termuxManualBody", new String[]{"Termux 拒绝了外部命令，通常是 allow-external-apps 没开，或者 Termux 进程被系统冻结了。\n\n手动改：在 Termux 里往 ~/.termux/termux.properties 加一行 allow-external-apps = true，然后把 Termux 的会话 Kill 掉重开。\n\n或者用 ADB（命令已复制到剪贴板）：","Termux refused the external command, usually because allow-external-apps is off or the Termux process was frozen by the system.\n\nManual fix: add the line allow-external-apps = true to ~/.termux/termux.properties inside Termux, then kill the Termux session and reopen it.\n\nOr use ADB (command already copied to the clipboard):",null,null,null,null,null,null});
        M.put("termuxConsole", new String[]{"在 Termux 终端打开控制台","Open console in Termux",null,null,null,null,null,null});
        M.put("termuxConsoleCopy", new String[]{"没能在 Termux 里直接打开，已把 camctl 复制到剪贴板，粘到 Termux 里执行即可","Could not open Termux directly; camctl has been copied to the clipboard — paste it in Termux",null,null,null,null,null,null});
        M.put("goSettings", new String[]{"去设置","Open settings",null,null,null,null,null,null});
        M.put("termuxNoPermVoice", new String[]{"缺少 Termux 命令执行权限。有的系统会直接弹授权框，点始终允许即可；Android 13 一类不会弹框，需要用无线调试或电脑执行 adb 授权。","Missing the Termux command-execution permission. Some systems show the grant dialog — tap Allow all the time. Android 13 and similar never show it, so grant it via wireless debugging or adb from a computer.",null,null,null,null,null,null});
        M.put("termuxNoPermTitle", new String[]{"缺「Termux 命令执行」权限","Missing the Termux command-execution grant",null,null,null,null,null,null});
        M.put("termuxNoPermBody", new String[]{"这是 Termux 定义的独立权限，不是存储/相机那类。\n\n系统会不会弹框看版本：Android 16 会把它当「其他权限」弹出来，点「始终允许」即可；Android 13 一类不会弹——这个权限没声明权限组，系统归不了类就静默拒绝，你只会看到「没权限」。\n\n不弹框时 APP 会自己走无线调试：先在 设置 → 开发者选项 里打开「无线调试」并完成配对，再回来点「用无线调试重试」。\n\n如果是 Android 10 及以下：既没有弹框，也没有无线调试，只能走下面那条 adb 命令（或者有 root 的话 su -c 执行同一条）。\n\n手边有电脑（USB 连上、已开 USB 调试）：\nadb shell pm grant com.xxjsynjd.remotecam com.termux.permission.RUN_COMMAND\n\n也可以去 设置 → 应用 → CamStream → 权限 翻一下，有些 ROM 会把它列在「其他权限」里。","This is a permission declared by Termux itself, not a normal storage/camera one.\n\nWhether a dialog appears depends on the OS version: Android 16 shows it under \"other permissions\" — tap Allow all the time; Android 13 and similar never show it (the permission declares no group, so the system cannot classify it and silently denies).\n\nWhen no dialog appears, the app grants it over wireless debugging: turn on Wireless debugging in Settings -> Developer options, finish pairing, then tap Retry via wireless debugging.\n\nOn Android 10 and below there is neither a dialog nor wireless debugging, so only the adb command below works (or su -c with the same command if rooted).\n\nWith a computer at hand (USB connected, USB debugging on):\nadb shell pm grant com.xxjsynjd.remotecam com.termux.permission.RUN_COMMAND\n\nSome ROMs also list it under Settings -> Apps -> CamStream -> Permissions -> Other permissions.",null,null,null,null,null,null});
        M.put("termuxAdbTrying", new String[]{"正在通过无线调试授权 Termux 通道…","Granting the Termux channel over wireless debugging…",null,null,null,null,null,null});
        M.put("termuxAdbGranted", new String[]{"已通过无线调试授予 Termux 权限","Termux permission granted via wireless debugging",null,null,null,null,null,null});
        M.put("termuxRetryAdb", new String[]{"用无线调试重试","Retry via wireless debugging",null,null,null,null,null,null});
        M.put("termuxNoSvcTitle", new String[]{"Termux 服务起不来","Termux service did not start",null,null,null,null,null,null});
        M.put("termuxNoSvcBody", new String[]{"APP 发出去的调用根本没被 Termux 接住，通常两种原因：\n\n1. Termux 进程已经被系统回收 —— 先手动打开一次 Termux，让它跑起来，再回 APP 重试。\n2. 装的是应用商店版 Termux，那个版本把外部调用能力去掉了 —— 换成 GitHub 或 F-Droid 版。","The call never reached Termux. Usually one of two things:\n\n1. Termux was reaped by the system — open Termux once, leave it running, then retry.\n2. The installed Termux is a store build with external invocation removed — switch to the GitHub or F-Droid build.",null,null,null,null,null,null});
        M.put("termuxMissing", new String[]{"没装 Termux。camctl config 已复制到剪贴板，装好 Termux 后粘进去执行","Termux is not installed. camctl config has been copied — paste it in Termux once installed",null,null,null,null,null,null});
        M.put("termuxNoPerm", new String[]{"缺「Termux 命令执行」授权。弹框里点允许；没弹框就去 设置 → 应用 → CamStream → 权限（小米在「其他权限」）里打开，再回来重试。camctl config 已复制到剪贴板","Missing the Termux command-execution grant. Allow it in the dialog; if no dialog appears, open Settings → Apps → CamStream → Permissions (on MIUI: Other permissions), enable it and retry. camctl config is already copied",null,null,null,null,null,null});
        M.put("privacyPolicy", new String[]{"隐私政策","Privacy Policy",null,null,null,null,null,null});
        M.put("manual", new String[]{"使用说明","User Manual",null,null,null,null,null,null});
        M.put("srcExport", new String[]{"源代码（离线）","Source code (offline)",null,null,null,null,null,null});
        M.put("srcExportBtn", new String[]{"导出源代码（离线包）","Export source (offline)",null,null,null,null,null,null});
        M.put("srcExportDesc", new String[]{
                "这个安装包带着整个版本库：%1$s 次提交 / %2$s 个 tag，最新 %3$s，源码包 %4$.1f MB。导出后在电脑上 git clone 这个文件就是一个完整仓库，不用联网，历史提交和每个 tag 都在。",
                "This build carries the whole repository: %1$s commits / %2$s tags, latest %3$s, %4$.1f MB. Unzip and `git clone` the bundle to get a complete repo offline — full history and every tag.",
                null,null,null,null,null,null});
        M.put("srcExportHow", new String[]{
                "导出的 zip 里是 camstream-history.bundle + SHA-MAP.txt + BUILD_INFO.txt + README.txt。\n还原：git clone camstream-history.bundle camstream",
                "The exported zip holds camstream-history.bundle + SHA-MAP.txt + BUILD_INFO.txt + README.txt.\nRestore: git clone camstream-history.bundle camstream",
                null,null,null,null,null,null});
        M.put("srcExportOk", new String[]{"已导出源码包（%1$.1f MB）","Source package exported (%1$.1f MB)",null,null,null,null,null,null});
        M.put("srcExportFail", new String[]{"导出失败：","Export failed: ",null,null,null,null,null,null});
        M.put("cmdTitle", new String[]{"命令","Command",null,null,null,null,null,null});
        M.put("cmdTip", new String[]{"命令（按类型批量递归导入）","Command (batch recursive import)",null,null,null,null,null,null});
        M.put("cmdRun", new String[]{"执行","Run",null,null,null,null,null,null});
        M.put("cmdHint", new String[]{"add audio Music","add audio Music",null,null,null,null,null,null});
        M.put("cmdHelpBtn", new String[]{"完整用法","Full help",null,null,null,null,null,null});
        M.put("cmdHelpTitle", new String[]{"命令用法","Command help",null,null,null,null,null,null});
        M.put("cmdHelp", new String[]{
                "一行命令，按类型把任意目录里的东西递归拉进当前场景。\n\n例子：\n  add audio Music\n  add video DCIM/Camera\n  scan mp3 Music\n\n类型写 audio / video / all，也可以直接写后缀（mp3,flac,mp4）。点「完整用法」看全部参数。\n\n目录也能切，跟 Termux 一样：cd Music / cd .. / cd - / pwd / ls。\n\n想用真 find 就加 gnu：\n  gnu find -name \"*.mp3\" -print\n  gnu find -maxdepth 2 -type f -name \"*.flac\" -print\n这条会把参数原样交给随包编进来的 GNU find（findutils 4.9），在本机直接跑，输出里存在的文件直接追加进当前场景。",
                "One line per import: pull a whole folder tree of one type into the current scene.\n\nExamples:\n  add audio Music\n  add video DCIM/Camera\n  scan mp3 Music\n\nType is audio / video / all, or a suffix list (mp3,flac,mp4). Tap \"Full help\" for every option.\n\nNavigation works like Termux too: cd Music / cd .. / cd - / pwd / ls.\n\nFor real find, prefix with gnu:\n  gnu find -name \"*.mp3\" -print\n  gnu find -maxdepth 2 -type f -name \"*.flac\" -print\nThe arguments go straight to the bundled GNU find (findutils 4.9) running locally, and existing files from its output are appended to the current scene.",
                null,null,null,null,null,null});
        M.put("cmdExecTitle", new String[]{"find -exec 输出","find -exec output",null,null,null,null,null,null});
        M.put("cmdExecDone", new String[]{"已执行，%d 行输出","Done, %d lines",null,null,null,null,null,null});
        M.put("cmdGnuRunning", new String[]{"GNU find 正在跑…","Running GNU find…",null,null,null,null,null,null});
        M.put("cmdGnuFail", new String[]{"没跑起来：%1$s","Did not run: %1$s",null,null,null,null,null,null});
        M.put("cmdScanTitle", new String[]{"扫描结果","Scan result",null,null,null,null,null,null});
        M.put("cmdScanFmt", new String[]{"扫到 %1$d 个文件：\n\n%2$s","Found %1$d files:\n\n%2$s",null,null,null,null,null,null});
        M.put("cmdNoMatch", new String[]{"没扫到符合条件的文件","No matching files",null,null,null,null,null,null});
        M.put("cmdBadDir", new String[]{"目录不存在：%1$s","No such folder: %1$s",null,null,null,null,null,null});
        M.put("cmdCdOk", new String[]{"当前目录：%1$s","Now in: %1$s",null,null,null,null,null,null});
        M.put("cmdNoPrev", new String[]{"没有上一个目录可回","No previous folder to go back to",null,null,null,null,null,null});
        M.put("cmdLsTitle", new String[]{"目录内容","Folder contents",null,null,null,null,null,null});
        M.put("cmdLsEmpty", new String[]{"（空目录）","(empty)",null,null,null,null,null,null});
        M.put("cmdLsMore", new String[]{"…还有 %1$d 项","…and %1$d more",null,null,null,null,null,null});
        M.put("cmdLsDenied", new String[]{"读不了这个目录：%1$s","Cannot read this folder: %1$s",null,null,null,null,null,null});
        M.put("cmdUnknown", new String[]{"不认识的命令：%1$s（敲 help 看用法）","Unknown command: %1$s (try help)",null,null,null,null,null,null});
        M.put("cmdEmpty", new String[]{"先敲个命令，比如 add audio Music","Type a command first, e.g. add audio Music",null,null,null,null,null,null});
        M.put("pickCmdPh", new String[]{"/ 搜本层　: 跑命令（回车执行）","/ filter here   : run a command (Enter)",null,null,null,null,null,null});
        M.put("pickCmdHint", new String[]{
                "例：/mp3 只留本层名字带 mp3 的；:find -name \"*.mp3\" -exec add {} \\; 从当前目录往下递归全挑出来。认 -name / -iname / -maxdepth / -type f / -o。要真 find 就写 :gnu find …（随包的 GNU find，本机直接跑）。-exec 后面跟的不是 add，就真执行：find 只管筛，命令交给 /system/bin/sh，所以 * 通配符、| 管道、> 重定向都认（如 -exec ls -l {} \\; 列出每个命中，-exec cp {} /sdcard/bak/ \\; 逐个拷）。另有 :cd / :pwd / :ls / :help。",
                "e.g. /mp3 keeps files here whose name contains mp3; :find -name \"*.mp3\" -exec add {} \\; walks everything below and picks them all. Supports -name / -iname / -maxdepth / -type f / -o. For real find use :gnu find … (the bundled GNU find, run locally). If the word after -exec is not add, it really runs: find only filters, the command goes to /system/bin/sh, so * globs, | pipes and > redirects work (e.g. -exec ls -l {} \\; lists each hit, -exec cp {} /sdcard/bak/ \\; copies each).",
                null,null,null,null,null,null});
        M.put("pickLsHint", new String[]{"这个页面本来就在列当前目录；要看别的目录用 :cd 路径","This page already lists the current folder; use :cd <path> to go elsewhere",null,null,null,null,null,null});
        M.put("pickAddHint", new String[]{"add / scan 在播放列表页的命令弹窗里用；这里只用 :gnu 和 :find 挑文件","add / scan live in the playlist command bar; here use :gnu or :find to pick files",null,null,null,null,null,null});
        M.put("pickCmdRunning", new String[]{"正在搜索…","Searching…",null,null,null,null,null,null});
        M.put("pickCmdFound", new String[]{"匹配 %1$d 个文件，已全部勾上","%1$d files matched, all selected",null,null,null,null,null,null});
        M.put("pickCmdTooMany", new String[]{"匹配 %1$d 个（到上限了，再用 -maxdepth 缩范围）","%1$d matched (hit the cap — narrow it with -maxdepth)",null,null,null,null,null,null});
        M.put("pickCmdBad", new String[]{"这条命令看不懂：只认 -name / -iname / -maxdepth / -type f / -o / -exec add {} \\;","Can't parse that: only -name / -iname / -maxdepth / -type f / -o / -exec add {} \\; are understood",null,null,null,null,null,null});
        M.put("pickFilterFound", new String[]{"本层匹配 %1$d 个","%1$d matched here",null,null,null,null,null,null});
        M.put("srcExportNone", new String[]{"这个安装包没带源码包（构建时不在 git 仓库里，或跳过了生成步骤）","This build carries no source package (built outside a git repo, or the step was skipped)",null,null,null,null,null,null});
        M.put("privacyBody", new String[]{
                "使用前请阅读以下要点，完整条款点下方链接：\n\n"
                + "· 本应用是局域网音视频推流工具，摄像头画面与麦克风声音只在你指定的局域网内传输，不上传到任何服务器。\n"
                + "· 需要摄像头、麦克风权限才能采集；不启动推流时不会采集。\n"
                + "· 会读取本机设备名称与局域网 IP，用于在控制台和 OBS 插件里标识这台设备，仅保存在本机。\n"
                + "· 会在本机写入日志 /sdcard/CamStream/camstream.log，用于排查问题，不会自动上传。\n"
                + "· 播放曲库时只读取你选择的本地音频文件，仅在本机播放。\n"
                + "· 不集成第三方统计、广告或追踪 SDK。\n"
                + "· 可随时在系统设置中撤回权限；不同意本政策将无法使用本应用。",
                "Please read the key points below. The full terms are behind the link.\n\n"
                + "\u00b7 CamStream is a LAN-only streaming tool. Camera frames and microphone audio travel only inside the local network you choose and are never uploaded to any server.\n"
                + "\u00b7 Camera and microphone permissions are required for capture; nothing is captured while streaming is stopped.\n"
                + "\u00b7 The device name and LAN IP are read to identify this device in the console and the OBS plugin, and are stored on this device only.\n"
                + "\u00b7 A local log is written to /sdcard/CamStream/camstream.log for troubleshooting and is never uploaded automatically.\n"
                + "\u00b7 When playing a library, only the local audio files you picked are read, and playback stays on this device.\n"
                + "\u00b7 No third-party analytics, advertising or tracking SDK is included.\n"
                + "\u00b7 Permissions can be revoked in system settings at any time; without consent this app cannot be used.",
                null,null,null,null,null,null});

        M.put("mixerTitle", new String[]{"高级混音器","Advanced mixer","Дополнительный микшер","Mixeur avancé","詳細ミキサー","Erweiterter Mixer","Mezclador avanzado","Mixer avançado"});
        M.put("mixerTip", new String[]{"输出 = 这一路送去 OBS；监听 = 这一路在手机扬声器出声；同步偏移用来对齐音画。","Output = send this source to OBS; Monitor = play it on the phone speaker; Sync offset aligns audio with video.","Выход = отправить источник в OBS; Монитор = звук в динамике телефона; Смещение синхронизации выравнивает звук и видео.","Sortie = envoyer cette source vers OBS ; Écoute = la jouer sur le haut-parleur du téléphone ; le décalage de synchro aligne son et image.","出力 = この音源を OBS へ送る、モニター = スマホのスピーカーで鳴らす、同期オフセットは音ズレ補正。","Ausgabe = diese Quelle an OBS senden; Monitor = über den Handylautsprecher wiedergeben; Sync-Versatz gleicht Bild und Ton an.","Salida = enviar esta fuente a OBS; Monitor = reproducirla en el altavoz del móvil; el desfase de sincronía alinea audio y vídeo.","Saída = enviar esta fonte ao OBS; Monitor = tocar no alto-falante do celular; o deslocamento de sincronia alinha áudio e vídeo."});
        M.put("muteSrc", new String[]{"静音","Mute","Без звука","Muet","ミュート","Stumm","Silenciar","Mudo"});
        M.put("syncOffset", new String[]{"同步偏移(ms) ","Sync offset (ms) ","Смещение (мс) ","Décalage (ms) ","同期オフセット(ms) ","Sync-Versatz (ms) ","Desfase (ms) ","Deslocamento (ms) "});
        M.put("micMonitorWarn", new String[]{"监听麦克风会啸叫，请戴耳机","Monitoring the mic will feed back — use headphones","Мониторинг микрофона даст свист — наденьте наушники","Écouter le micro provoque un larsen — mettez un casque","マイクをモニターするとハウリングします。ヘッドホンを使ってください","Mikrofon-Monitoring erzeugt Rückkopplung — Kopfhörer benutzen","Monitorear el micro acopla — usa auriculares","Monitorar o microfone gera microfonia — use fones"});
        M.put("usersBtn", new String[]{"用户与账号","Users & accounts","","","","","",""});
        M.put("accounts", new String[]{"账户","Accounts",null,null,null,null,null,null});
        M.put("accDesc", new String[]{"这里的账号是网页端 / OBS 连进来时登录用的；只有这个 APP 能建号、改密码、删号，网页端不能自助注册。","These accounts are what the web console and OBS log in with. Only this app can create, reset or delete them; the web side cannot self-register.",null,null,null,null,null,null});
        M.put("accState", new String[]{"共 %d 个账号（管理员 %d 个）","%d account(s), %d admin",null,null,null,null,null,null});
        M.put("usersTitle", new String[]{"账号（只有 APP 能建号）","Accounts (only this app can create users)","","","","","",""});
        M.put("usersAdd", new String[]{"新增账号","Add account","","","","","",""});
        M.put("usersName", new String[]{"账号名","Account name","","","","","",""});
        M.put("usersPass", new String[]{"密码（至少 4 位）","Password (min 4)","","","","","",""});
        M.put("usersIsAdmin", new String[]{"设为管理员","Make administrator","","","","","",""});
        M.put("usersReset", new String[]{"重设密码","Reset password","","","","","",""});
        M.put("usersDel", new String[]{"删除账号","Delete account","","","","","",""});
        M.put("usersOps", new String[]{"对该账号做什么","Choose an action","","","","","",""});
        M.put("usersCreated", new String[]{"已创建账号：","Account created: ","","","","","",""});
        M.put("usersDeleted", new String[]{"已删除账号：","Account deleted: ","","","","","",""});
        M.put("usersPassOk", new String[]{"密码已更新","Password updated","","","","","",""});
        M.put("usersFail", new String[]{"操作失败：","Failed: ","","","","","",""});
        M.put("usersNeedName", new String[]{"账号名和密码都要填","Name and password are required","","","","","",""});
        M.put("roleAdmin", new String[]{"管理员","admin","","","","","",""});
        M.put("roleUser", new String[]{"普通用户","user","","","","","",""});
        M.put("cfgPass", new String[]{"配置口令","Config password","Пароль настроек","Mot de passe de configuration","設定パスワード","Konfigurationspasswort","Contraseña de configuración","Senha de configuração"});
        M.put("needPass", new String[]{"需要口令","Password required","Нужен пароль","Mot de passe requis","パスワードが必要","Passwort nötig","Se requiere contraseña","Senha necessária"});
        M.put("passHint", new String[]{"这台设备设了配置口令，改设置前先输入（口令只在本地算成哈希，明文不出内存）","This device has a config password; enter it before changing settings (hashed locally, never leaves memory in clear)","На устройстве задан пароль настроек; введите его перед изменением (хеш считается локально)","Un mot de passe est défini ; saisissez-le avant de modifier (haché localement)","この端末には設定パスワードがあります。変更前に入力してください（ハッシュは端末内のみ）","Dieses Gerät hat ein Konfigurationspasswort; vor Änderungen eingeben (nur lokal gehasht)","Este dispositivo tiene contraseña; introdúzcala antes de cambiar (hash local)","Este aparelho tem senha; insira antes de alterar (hash local)"});
        M.put("overlayGrant", new String[]{"后台启动授权：悬浮窗","Background start grant: overlay","Разрешение работы в фоне: поверх окон","Autorisation d’arrière-plan : superposition","バックグラウンド起動の許可：オーバーレイ","Hintergrundstart: Overlay","Permiso en segundo plano: superposición","Permissão em segundo plano: sobreposição"});
        M.put("passEmptyCancel", new String[]{"口令为空，已取消","Empty password, cancelled","Пустой пароль, отменено","Mot de passe vide, annulé","パスワードが空のため中止","Leeres Passwort, abgebrochen","Contraseña vacía, cancelado","Senha vazia, cancelado"});
        M.put("nameBad", new String[]{"名字为空或已存在","Name is empty or already exists","Имя пустое или уже занято","Nom vide ou déjà utilisé","名前が空か既に存在します","Name leer oder schon vorhanden","Nombre vacío o ya existe","Nome vazio ou já existe"});
        M.put("noKeyValue", new String[]{"文件里没有可用的 key=value","No usable key=value in the file","В файле нет пригодных key=value","Aucun key=value exploitable dans le fichier","ファイルに有効な key=value がありません","Keine brauchbaren key=value in der Datei","No hay key=value válidos en el archivo","Nenhum key=value útil no arquivo"});
        M.put("readFileFail", new String[]{"读不到这个文件","Cannot read this file","Не удалось прочитать файл","Impossible de lire ce fichier","このファイルを読めません","Datei nicht lesbar","No se puede leer este archivo","Não foi possível ler o arquivo"});
        M.put("saveUiFail", new String[]{"打不开保存界面：","Cannot open the save dialog: ","Не удалось открыть сохранение: ","Impossible d’ouvrir l’enregistrement : ","保存画面を開けません：","Speichern-Dialog nicht öffenbar: ","No se puede abrir el guardado: ","Não foi possível abrir o salvamento: "});
        M.put("pickUiFail", new String[]{"打不开选择界面：","Cannot open the picker: ","Не удалось открыть выбор: ","Impossible d’ouvrir le sélecteur : ","選択画面を開けません：","Auswahl-Dialog nicht öffenbar: ","No se puede abrir el selector: ","Não foi possível abrir o seletor: "});
        M.put("grantUiFail", new String[]{"打开授权设置失败：","Cannot open permission settings: ","Не удалось открыть настройки разрешений: ","Impossible d’ouvrir les autorisations : ","権限設定を開けません：","Berechtigungen nicht öffenbar: ","No se pueden abrir los permisos: ","Não foi possível abrir as permissões: "});
        M.put("importFail", new String[]{"导入失败：","Import failed: ","Импорт не удался: ","Échec de l’import : ","読み込み失敗：","Import fehlgeschlagen: ","Error al importar: ","Falha ao importar: "});
        M.put("exportFail", new String[]{"导出失败：","Export failed: ","Экспорт не удался: ","Échec de l’export : ","書き出し失敗：","Export fehlgeschlagen: ","Error al exportar: ","Falha ao exportar: "});
        M.put("pushFail", new String[]{"下发失败：","Apply failed: ","Не удалось применить: ","Échec de l’envoi : ","適用失敗：","Übermittlung fehlgeschlagen: ","Error al aplicar: ","Falha ao aplicar: "});
        M.put("delNone", new String[]{"删不掉（只剩这一套或不存在）","Cannot delete (last set, or missing)","Не удалить (последний набор или нет такого)","Suppression impossible (dernier ensemble)","削除できません（最後のセットか存在しません）","Nicht löschbar (letztes Set oder fehlt)","No se puede eliminar (último conjunto o no existe)","Não é possível excluir (último conjunto ou inexistente)"});
        M.put("importedItems", new String[]{"已导入 %d 项","Imported %d item(s)","Импортировано %d","%d élément(s) importé(s)","%d 件を読み込みました","%d importiert","Importados %d","%d importado(s)"});
        M.put("plTitle", new String[]{"媒体播放器（%s）","Media player (%s)","Медиаплеер (%s)","Lecteur média (%s)","メディアプレーヤー（%s）","Mediaplayer (%s)","Reproductor (%s)","Reprodutor (%s)"});
        M.put("plTitleCount", new String[]{"媒体播放器（%s，共 %d 首）","Media player (%s, %d track(s))","Медиаплеер (%s, %d трек.)","Lecteur média (%s, %d piste(s))","メディアプレーヤー（%s、全 %d 曲）","Mediaplayer (%s, %d Titel)","Reproductor (%s, %d pista(s))","Reprodutor (%s, %d faixa(s))"});
        M.put("plSearchHint", new String[]{"搜索歌曲（输中文直接筛）","Search tracks","Поиск треков","Rechercher un titre","曲を検索","Titel suchen","Buscar pistas","Procurar faixas"});
        M.put("loopSeq", new String[]{"顺序播放","Play in order","По порядку","Lecture dans l'ordre","順番に再生","Der Reihe nach","En orden","Em ordem"});
        M.put("loopList", new String[]{"列表循环","Loop playlist","Цикл плейлиста","Boucler la liste","リストをリピート","Liste wiederholen","Repetir lista","Repetir lista"});
        M.put("loopOne", new String[]{"单曲循环","Loop one","Повтор одного","Répéter un titre","1曲リピート","Einen Titel wiederholen","Repetir una","Repetir uma"});
        M.put("loopShuff", new String[]{"随机播放","Shuffle","Случайно","Aléatoire","シャッフル","Zufällig","Aleatorio","Aleatório"});
        M.put("loopAB", new String[]{"A-B 循环","A-B loop","Цикл A-B","Boucle A-B","A-B リピート","A-B-Schleife","Bucle A-B","Loop A-B"});
        M.put("abSetA", new String[]{"A 点 %s（再点一下定 B）","A at %s (tap again for B)","Точка A %s (ещё раз для B)","Point A %s (encore pour B)","A 点 %s（もう一度で B）","Punkt A %s (nochmal für B)","Punto A %s (otra vez para B)","Ponto A %s (toque de novo para B)"});
        M.put("abSetAB", new String[]{"A-B 循环 %s – %s（再点一下取消）","A-B loop %s – %s (tap again to clear)","Цикл A-B %s – %s (ещё раз — отмена)","Boucle A-B %s – %s (encore pour annuler)","A-B リピート %s – %s（もう一度で解除）","A-B-Schleife %s – %s (nochmal zum Aufheben)","Bucle A-B %s – %s (otra vez para cancelar)","Loop A-B %s – %s (toque de novo para cancelar)"});
        M.put("abCleared", new String[]{"已取消 A-B 循环","A-B loop cleared","Цикл A-B отменён","Boucle A-B annulée","A-B リピートを解除しました","A-B-Schleife aufgehoben","Bucle A-B cancelado","Loop A-B cancelado"});
        M.put("abNoTrack", new String[]{"先放一首再设 A 点","Play a track first","Сначала включите трек","Lancez d'abord une piste","先に曲を再生してください","Erst einen Titel abspielen","Reproduce una pista primero","Toque uma faixa primeiro"});
        M.put("abBTooEarly", new String[]{"B 点必须在 A 点之后","B must come after A","B должна быть после A","B doit venir après A","B は A より後に","B muss nach A liegen","B debe ir después de A","B deve vir depois de A"});
        M.put("libCount", new String[]{"曲库：%d 首","Library: %d track(s)","Библиотека: %d трек.","Bibliothèque : %d piste(s)","ライブラリ：%d 曲","Bibliothek: %d Titel","Biblioteca: %d pista(s)","Biblioteca: %d faixa(s)"});
        M.put("listTitle", new String[]{"播放列表（%d 首 · 集合：%s）","Playlist (%d track(s) · set: %s)","Плейлист (%d трек. · набор: %s)","Liste (%d piste(s) · ensemble : %s)","プレイリスト（%d 曲・セット：%s）","Playlist (%d Titel · Set: %s)","Lista (%d pista(s) · conjunto: %s)","Lista (%d faixa(s) · conjunto: %s)"});
        M.put("importedFmt", new String[]{"已导入 %d 首并开始播放","Imported %d track(s) and started","Импортировано %d трек., воспроизведение","%d piste(s) importée(s), lecture lancée","%d 曲を読み込み、再生を開始しました","%d Titel importiert, Wiedergabe gestartet","%d pista(s) importada(s), reproduciendo","%d faixa(s) importada(s), tocando"});
        M.put("exportedFmt", new String[]{"已导出 %d 首","Exported %d track(s)","Экспортировано %d трек.","%d piste(s) exportée(s)","%d 曲を書き出しました","%d Titel exportiert","%d pista(s) exportada(s)","%d faixa(s) exportada(s)"});
        M.put("newSetFmt", new String[]{"已新建集合「%s」并开始播放","New set “%s” created and playing","Набор «%s» создан, играет","Ensemble « %s » créé, lecture en cours","セット「%s」を作成し再生を開始","Set „%s“ erstellt, Wiedergabe läuft","Conjunto «%s» creado, reproduciendo","Conjunto “%s” criado, tocando"});
        M.put("delKeepOne", new String[]{"删除「%s」？至少保留一套集合。","Delete “%s”? At least one set must remain.","Удалить «%s»? Нужен хотя бы один набор.","Supprimer « %s » ? Au moins un ensemble doit rester.","「%s」を削除しますか？セットは最低 1 つ必要です。","„%s“ löschen? Mindestens ein Set muss bleiben.","¿Eliminar «%s»? Debe quedar al menos un conjunto.","Excluir “%s”? Pelo menos um conjunto deve ficar."});
        M.put("browseOpenFail", new String[]{"打不开文件夹选择器：","Cannot open the folder picker: ","Не удалось открыть выбор папки: ","Impossible d’ouvrir le sélecteur de dossier : ","フォルダー選択を開けません：","Ordnerauswahl nicht öffenbar: ","No se puede abrir el selector de carpeta: ","Não foi possível abrir o seletor de pasta: "});
        M.put("noFolderKept", new String[]{"没选文件夹，保持原样","No folder chosen, unchanged","Папка не выбрана, без изменений","Aucun dossier choisi, inchangé","フォルダー未選択のため変更なし","Kein Ordner gewählt, unverändert","Sin carpeta, sin cambios","Nenhuma pasta escolhida, inalterado"});
        M.put("noPrimaryPath", new String[]{"这个位置不是主存储，取不到真实路径；请选「内部存储」下的目录","This location is not primary storage, so no real path; choose a folder under Internal storage","Это не основное хранилище, реальный путь недоступен; выберите папку во «Внутренней памяти»","Cet emplacement n’est pas le stockage principal ; choisissez un dossier dans « Stockage interne »","ここは主ストレージではないため実パスを取得できません。「内部ストレージ」内を選んでください","Kein Hauptspeicher; bitte einen Ordner im „Internen Speicher“ wählen","No es almacenamiento principal; elija una carpeta en «Almacenamiento interno»","Não é o armazenamento principal; escolha uma pasta em «Armazenamento interno»"});
        M.put("libDirSet", new String[]{"曲库文件夹：%s","Library folder: %s","Папка библиотеки: %s","Dossier de la bibliothèque : %s","ライブラリフォルダー：%s","Bibliotheksordner: %s","Carpeta de la biblioteca: %s","Pasta da biblioteca: %s"});
        M.put("dvdDirSet", new String[]{"视频文件夹：%s\n网页上点「应用」生效","Video folder: %s\nTap Apply in the web console to take effect","Папка видео: %s\nНажмите «Применить» в веб-консоли","Dossier vidéo : %s\nCliquez sur « Appliquer » dans la console web","ビデオフォルダー：%s\nWeb コンソールで「適用」を押すと反映されます","Videoordner: %s\nIm Web-Konsolen „Anwenden“ drücken","Carpeta de vídeo: %s\nPulse «Aplicar» en la consola web","Pasta de vídeos: %s\nToque em «Aplicar» no console web"});
        M.put("minutesHint", new String[]{"分钟（0=整轮）","Minutes (0 = whole round)","Минуты (0 = весь круг)","Minutes (0 = tour complet)","分（0＝1 巡）","Minuten (0 = ganzer Durchlauf)","Minutos (0 = ronda completa)","Minutos (0 = rodada completa)"});
        M.put("plShowMultiTip", new String[]{"勾上几项就显示几项，可以随便组合","Tick whatever each row should show — they combine","Отметьте, что показывать в каждой строке — можно вместе","Cochez ce que chaque ligne doit afficher — combinables","行に表示する項目を選んでください（組み合わせ可）","Ankreuzen, was jede Zeile zeigt — beliebig kombinierbar","Marca lo que muestra cada fila — se combinan","Marque o que cada linha mostra — combinam entre si"});
        M.put("plShowNameOnly", new String[]{"显示文件名","Show file name","Показывать имя файла","Afficher le nom du fichier","ファイル名を表示","Dateiname anzeigen","Mostrar nombre de archivo","Mostrar nome do arquivo"});
        M.put("plShowMetaOnly", new String[]{"显示技术参数（时长/码率/采样率）","Show technical details (length / bitrate / rate)","Показывать параметры (длительность / битрейт / частота)","Afficher les détails techniques (durée / débit / fréquence)","技術情報を表示（長さ/ビットレート/サンプルレート）","Technik anzeigen (Länge / Bitrate / Rate)","Mostrar datos técnicos (duración / bitrate / tasa)","Mostrar dados técnicos (duração / bitrate / taxa)"});
        M.put("plShowSongOnly", new String[]{"显示歌曲信息（歌名/歌手/专辑）","Show song info (title / artist / album)","Показывать данные песни (название / исполнитель / альбом)","Afficher les infos du morceau (titre / artiste / album)","曲情報を表示（曲名/アーティスト/アルバム）","Songinfos anzeigen (Titel / Interpret / Album)","Mostrar datos de la canción (título / artista / álbum)","Mostrar dados da música (título / artista / álbum)"});
        M.put("plShowCoverOnly", new String[]{"显示封面","Show cover art","Показывать обложку","Afficher la pochette","ジャケットを表示","Cover anzeigen","Mostrar portada","Mostrar capa"});
        M.put("npTitle", new String[]{"OBS 元数据页","OBS metadata page","Страница метаданных для OBS","Page métadonnées pour OBS","OBS 用メタデータページ","Metadaten-Seite für OBS","Página de metadatos para OBS","Página de metadados para OBS"});
        M.put("plShowTip", new String[]{"显示编辑器：每行显示什么","Display: what each row shows",null,null,null,null,null,null});
        M.put("plShowName", new String[]{"只有文件名","File name only",null,null,null,null,null,null});
        M.put("plShowNameMeta", new String[]{"文件名 + FFprobe 元数据","File name + FFprobe metadata",null,null,null,null,null,null});
        M.put("plShowMeta", new String[]{"只有 FFprobe 元数据","FFprobe metadata only",null,null,null,null,null,null});
        M.put("plShowDone", new String[]{"已切换显示方式","Display mode changed",null,null,null,null,null,null});
        M.put("metaProbing", new String[]{"正在读取…","probing…",null,null,null,null,null,null});
        M.put("metaNone", new String[]{"读不到元数据","no metadata",null,null,null,null,null,null});
        M.put("plDelTip", new String[]{"删除勾选的曲目","Delete checked tracks",null,null,null,null,null,null});
        M.put("plDelNone", new String[]{"先在左边勾选要删的曲目（外接键盘可以按住 Ctrl 点行）","Check the tracks to delete first (with a keyboard hold Ctrl and tap rows)",null,null,null,null,null,null});
        M.put("plDelConfirm", new String[]{"要删掉勾选的 %d 首吗？删了之后这个场景的列表里就没有它们了。","Delete the %d checked tracks? They will be removed from this scene's list.",null,null,null,null,null,null});
        M.put("plDelOk", new String[]{"删除","Delete",null,null,null,null,null,null});
        M.put("plDelDone", new String[]{"已删 %d 首","Deleted %d tracks",null,null,null,null,null,null});
        M.put("plCheckedN", new String[]{"已勾选 %d 首（点行还是播放，点左边的勾改选择）","%d checked (tap a row to play, tap the box to change)",null,null,null,null,null,null});
        M.put("plCheckedCleared", new String[]{"顺序变了，已清空勾选","Order changed — selection cleared",null,null,null,null,null,null});
        M.put("plDragMoving", new String[]{"拖动中，松手落到那一行","Dragging — drop it on a row",null,null,null,null,null,null});
        M.put("plSelAll", new String[]{"全选","Select all",null,null,null,null,null,null});
        M.put("plSelAllTip", new String[]{"勾上当前场景的全部曲目","Check every track in this scene",null,null,null,null,null,null});
        M.put("plSelInv", new String[]{"反选","Invert",null,null,null,null,null,null});
        M.put("plSelInvTip", new String[]{"勾选反转：没勾的勾上，勾上的取消","Invert the selection",null,null,null,null,null,null});
        M.put("plSelNone", new String[]{"清除","Clear",null,null,null,null,null,null});
        M.put("plSelNoneTip", new String[]{"清空所有勾选","Clear the selection",null,null,null,null,null,null});
        M.put("plDragMiss", new String[]{"没落在列表上，位置没改","Dropped outside the list — nothing moved",null,null,null,null,null,null});
        M.put("plDragHint", new String[]{"长按一行可以拖动排序","Long-press a row to drag it around",null,null,null,null,null,null});
        M.put("srcDragHint", new String[]{"长按一行可以拖动排序（↑↓ 也还在）","Long-press a row to drag it (the arrows still work)",null,null,null,null,null,null});
        M.put("playlist", new String[]{"播放列表","Playlist","Плейлист","Playlist","プレイリスト","Playlist","Lista de reproducción","Lista de reprodução"});
        M.put("libEmptyFmt", new String[]{"曲库为空（%s）","Library is empty (%s)","Библиотека пуста (%s)","Bibliothèque vide (%s)","ライブラリが空です（%s）","Bibliothek ist leer (%s)","Biblioteca vacía (%s)","Biblioteca vazia (%s)"});
        M.put("battery", new String[]{"电池","Battery","Батарея","Batterie","バッテリー","Akku","Batería","Bateria"});
        M.put("exportCfg", new String[]{"导出配置到文件","Export config to file","Экспорт настроек в файл","Exporter la configuration","設定をファイルに書き出す","Konfiguration in Datei exportieren","Exportar configuración","Exportar configuração"});
        M.put("importCfg", new String[]{"从文件导入配置","Import config from file","Импорт настроек из файла","Importer la configuration","ファイルから設定を読み込む","Konfiguration aus Datei importieren","Importar configuración","Importar configuração"});
        M.put("importSetName", new String[]{"导入集合","Imported set","Импортированный набор","Ensemble importé","読み込みセット","Importiertes Set","Conjunto importado","Conjunto importado"});
    }



    private L() {
    }

    /** 手动指定的语言（-1 = 跟随系统），由设置页写完 Config 后调 setLang */
    private static int forced = -1;

    public static void setLang(int i) {
        forced = (i >= 0 && i < CODES.length) ? i : -1;
    }

    /** 当前语言索引：手动指定优先，否则按系统语言判断 */
    public static int lang() {
        if (forced >= 0) return forced;
        Locale l = Locale.getDefault();
        if (l == null) return EN;
        String c = l.getLanguage();
        if (c == null) return EN;
        c = c.toLowerCase(Locale.ROOT);
        if (c.startsWith("zh")) return ZH;
        if (c.startsWith("ru")) return RU;
        if (c.startsWith("fr")) return FR;
        if (c.startsWith("ja")) return JA;
        if (c.startsWith("de")) return DE;
        if (c.startsWith("es")) return ES;
        if (c.startsWith("pt")) return PT;
        return EN;
    }

    /** 按 key 取当前语言文案；缺词退回英文，再退回 key 本身。 */
    public static String t(String key) {
        String[] v = M.get(key);
        if (v == null) return key;
        int i = lang();
        String s = v[i];
        if (s == null || s.length() == 0) s = v[EN];
        return s;
    }

    /** 指定语言取文案，供预览/调试用 */
    public static String t(String key, int lang) {
        String[] v = M.get(key);
        if (v == null) return key;
        if (lang < 0 || lang >= v.length) lang = EN;
        String s = v[lang];
        return (s == null || s.length() == 0) ? v[EN] : s;
    }
}
