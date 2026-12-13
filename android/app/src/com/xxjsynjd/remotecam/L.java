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
        M.put("sub", new String[]{"手机摄像头 → 局域网 MJPEG 服务\nOBS 的「Camera Streaming Service」源直接拉这个地址\n\n作者：沈诗淳（xxjsynjd）","Phone camera → LAN MJPEG service\nAdd the \"Camera Streaming Service\" source in OBS and pull this address\n\nAuthor: 沈诗淳 (xxjsynjd)","Камера телефона → MJPEG-сервис в локальной сети\nВ OBS добавьте источник «Camera Streaming Service» и укажите этот адрес\n\nАвтор: 沈诗淳 (xxjsynjd)","Caméra du téléphone → service MJPEG sur le réseau local\nDans OBS, ajoutez la source « Camera Streaming Service » et pointez vers cette adresse\n\nAuteur : 沈诗淳 (xxjsynjd)","スマホのカメラ → LAN 内 MJPEG 配信\nOBS で「Camera Streaming Service」ソースを追加し、このアドレスを指定\n\n作者：沈诗淳（xxjsynjd）","Handykamera → MJPEG-Dienst im lokalen Netz\nIn OBS die Quelle „Camera Streaming Service“ hinzufügen und diese Adresse eintragen\n\nAutor: 沈诗淳 (xxjsynjd)","Cámara del móvil → servicio MJPEG en la red local\nEn OBS añade la fuente «Camera Streaming Service» y apunta a esta dirección\n\nAutor: 沈诗淳 (xxjsynjd)","Câmera do celular → serviço MJPEG na rede local\nNo OBS, adicione a fonte «Camera Streaming Service» e aponte para este endereço\n\nAutor: 沈诗淳 (xxjsynjd)"});
        M.put("start", new String[]{"启动服务","Start service","Запустить","Démarrer","開始","Starten","Iniciar","Iniciar"});
        M.put("openConsole", new String[]{"在浏览器打开管理界面","Open console in browser","Открыть консоль в браузере","Ouvrir la console dans le navigateur","ブラウザでコンソールを開く","Konsole im Browser öffnen","Abrir consola en el navegador","Abrir console no navegador"});
        M.put("checkUpdate", new String[]{"检查更新","Check for updates","Проверить обновления","Vérifier les mises à jour","アップデートを確認","Nach Updates suchen","Buscar actualizaciones","Verificar atualizações"});
        M.put("grantSd", new String[]{"授权写入 SD 卡","Grant SD card write","Разрешить запись на SD","Autoriser l’écriture sur la carte SD","SD カードへの書き込みを許可","SD-Schreibzugriff erlauben","Permitir escritura en SD","Permitir gravação no SD"});
        M.put("sdNoNeed", new String[]{"该版本系统不需要单独授权，日志已在 /sdcard/CamStream/","This Android version needs no extra grant; logs are in /sdcard/CamStream/","Эта версия Android не требует отдельного разрешения — журнал уже в /sdcard/CamStream/","Cette version d’Android ne demande aucune autorisation supplémentaire ; les journaux sont dans /sdcard/CamStream/","この Android バージョンでは個別の許可は不要です。ログは /sdcard/CamStream/ にあります","Diese Android-Version braucht keine zusätzliche Freigabe; Logs liegen in /sdcard/CamStream/","Esta versión de Android no necesita permiso adicional; los registros están en /sdcard/CamStream/","Esta versão do Android não exige permissão extra; os logs ficam em /sdcard/CamStream/"});
        M.put("hint", new String[]{"\n管理界面里可以改分辨率、切前后摄、看实时帧率和在线客户端；参数改完立刻生效，不用重启。\n日志与崩溃堆栈会写到 /sdcard/CamStream/camstream.log，没授权时退回应用目录。\n更新从本项目的 GitHub Release 拉取。","\nThe console lets you change resolution, switch cameras, watch FPS and clients; changes take effect immediately.\nLogs and crash traces go to /sdcard/CamStream/camstream.log, falling back to the app directory without the grant.\nUpdates come from this project's GitHub Release.","\nВ консоли можно менять разрешение, переключать камеры, смотреть кадр/с и число клиентов; изменения применяются сразу, перезапуск не нужен.\nЖурнал и стек падения пишутся в /sdcard/CamStream/camstream.log, без разрешения — в каталог приложения.\nОбновления берутся из GitHub Release этого проекта.","\nLa console permet de changer la résolution, de basculer entre les caméras, de suivre les i/s et les clients ; les réglages s’appliquent aussitôt, sans redémarrage.\nLes journaux et traces de plantage vont dans /sdcard/CamStream/camstream.log, ou dans le dossier de l’application sans autorisation.\nLes mises à jour viennent du GitHub Release du projet.","\nコンソールで解像度の変更、前面/背面カメラの切り替え、fps とクライアント数の確認ができます。設定は即時反映され、再起動は不要です。\nログとクラッシュトレースは /sdcard/CamStream/camstream.log に書き込まれ、権限がない場合はアプリ領域に退避します。\n更新は本プロジェクトの GitHub Release から取得します。","\nIn der Konsole lassen sich Auflösung ändern, Kameras wechseln sowie FPS und Clients beobachten; Änderungen wirken sofort, kein Neustart nötig.\nLogs und Absturzspuren gehen nach /sdcard/CamStream/camstream.log, ohne Freigabe in das App-Verzeichnis.\nUpdates kommen aus dem GitHub-Release dieses Projekts.","\nLa consola permite cambiar la resolución, alternar cámaras y ver los FPS y los clientes; los cambios se aplican al instante, sin reiniciar.\nLos registros y trazas de fallo se escriben en /sdcard/CamStream/camstream.log, o en la carpeta de la app sin permiso.\nLas actualizaciones vienen del GitHub Release del proyecto.","\nA consola permite mudar a resolução, alternar câmeras e acompanhar FPS e clientes; as alterações valem na hora, sem reiniciar.\nLogs e rastros de falha vão para /sdcard/CamStream/camstream.log, ou para a pasta do app sem permissão.\nAs atualizações vêm do GitHub Release do projeto."});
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
        M.put("availTitle", new String[]{"发现新版本","Update available","Доступно обновление","Mise à jour disponible","新しいバージョンがあります","Update verfügbar","Actualización disponible","Atualização disponível"});
        M.put("download", new String[]{"下载安装","Download","Скачать","Télécharger","ダウンロード","Herunterladen","Descargar","Baixar"});
        M.put("releasePage", new String[]{"打开发布页","Release page","Открыть страницу релиза","Page de publication","リリースページを開く","Release-Seite öffnen","Abrir página de versión","Abrir página da versão"});
        M.put("later", new String[]{"以后再说","Later","Позже","Plus tard","後で","Später","Más tarde","Depois"});
        M.put("pkgDesc", new String[]{"新版本安装包","New version package","Пакет новой версии","Paquet de la nouvelle version","新バージョンのパッケージ","Paket der neuen Version","Paquete de la nueva versión","Pacote da nova versão"});
        M.put("downloading", new String[]{"已开始下载，完成后在通知栏点安装","Downloading — tap the notification to install","Загрузка начата — нажмите на уведомление, чтобы установить","Téléchargement lancé — touchez la notification pour installer","ダウンロード開始。通知をタップしてインストール","Download läuft — zum Installieren auf die Benachrichtigung tippen","Descargando — toca la notificación para instalar","Baixando — toque na notificação para instalar"});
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
    }



    private L() {
    }

    /** 当前语言索引，按系统语言判断 */
    public static int lang() {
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
