package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import android.provider.DocumentsContract;

/**
 * 网页点「浏览」→ APP 弹出系统文件夹选择器（SAF）。
 *
 * 选中的目录存进 Config.setDvdDir()，并把来源切到 dvd。
 * SAF 给的是 content:// 树，MediaExtractor 只吃真实路径，
 * 所以这里把 docId 还原成路径：primary:Movies/xxx → /sdcard/Movies/xxx。
 * 非主存储（SD 卡/U 盘）还原不了，明确告诉用户改用主存储目录。
 */
public class PickFolderActivity extends Activity {

    private static final int REQ = 0x51;

    /** dvd = 视频文件夹；player = 播放器曲库 */
    private String target = "dvd";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String t = getIntent() == null ? null : getIntent().getStringExtra("target");
        if ("player".equals(t)) target = "player";
        DiagLog.log("打开文件夹选择器（" + target + "）");
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ);
        } catch (Throwable err) {
            Toast.makeText(this, "打不开文件夹选择器：" + err, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ) { finish(); return; }
        if (res != RESULT_OK || data == null || data.getData() == null) {
            Toast.makeText(this, "没选文件夹，保持原样", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        Uri uri = data.getData();
        String path = toPath(uri);
        if (path == null) {
            Toast.makeText(this, "这个位置不是主存储，取不到真实路径；请选「内部存储」下的目录",
                    Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Config c = new Config(this);
        if ("player".equals(target)) {
            c.setPlayerDir(path);
            Player pl = Player.get(this);
            if (pl != null) pl.setDir(path);
            DiagLog.log("曲库目录已设为 " + path);
            Toast.makeText(this, "曲库文件夹：" + path, Toast.LENGTH_LONG).show();
        } else {
            c.setDvdDir(path);
            c.setSource("dvd");
            DiagLog.log("DVD 目录已设为 " + path);
            Toast.makeText(this, "视频文件夹：" + path + "\n网页上点「应用」生效", Toast.LENGTH_LONG).show();
        }
        finish();
    }

    private String toPath(Uri uri) {
        try {
            String id = DocumentsContract.getTreeDocumentId(uri);
            if (id == null) return null;
            if (id.startsWith("primary:")) {
                String rest = id.substring("primary:".length());
                return rest.length() == 0 ? "/sdcard" : "/sdcard/" + rest;
            }
            if (id.startsWith("home:")) {
                String rest = id.substring("home:".length());
                return rest.length() == 0 ? "/sdcard" : "/sdcard/" + rest;
            }
            return null;
        } catch (Throwable t) {
            DiagLog.log("SAF 还原路径失败：" + t);
            return null;
        }
    }
}
