package party.lm27.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.core.content.FileProvider;
import androidx.core.content.pm.PackageInfoCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 앱 안 업데이트: 새 APK를 앱 캐시에 받고(진행률은 status로 묻는다) 안드로이드 설치 화면을 띄운다.
 * 설치 확인은 언제나 사용자가 누른다. 받는 주소는 GitHub 릴리스 다운로드(https://github.com/…/releases/download/….apk)만 허용한다.
 */
@CapacitorPlugin(name = "LMUpdate")
public class LMUpdatePlugin extends Plugin {
    private volatile String state = "idle";   // idle · downloading · done · error
    private volatile long done = 0, total = -1;
    private volatile String error = "";
    private Thread worker;

    private File apkFile() {
        File dir = new File(getContext().getCacheDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "update.apk");
    }

    private boolean canInstall() {
        if (Build.VERSION.SDK_INT < 26) return true;
        return getContext().getPackageManager().canRequestPackageInstalls();
    }

    // ---------- 화면 방향 (자동 = 폰의 자동 회전 설정을 따름 · 세로 · 가로) ----------
    static void applyOrient(Activity a) {
        String m = a.getSharedPreferences("lm27app", Context.MODE_PRIVATE).getString("orient", "auto");
        a.setRequestedOrientation("port".equals(m) ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            : "land".equals(m) ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_USER);
    }

    /** mode를 주면 바꾸고(auto · port · land), 지금 값을 돌려준다 */
    @PluginMethod
    public void orient(PluginCall call) {
        SharedPreferences sp = getContext().getSharedPreferences("lm27app", Context.MODE_PRIVATE);
        String m = call.getString("mode");
        if ("auto".equals(m) || "port".equals(m) || "land".equals(m)) {
            sp.edit().putString("orient", m).apply();
            getActivity().runOnUiThread(() -> applyOrient(getActivity()));
        }
        JSObject r = new JSObject();
        r.put("mode", sp.getString("orient", "auto"));
        call.resolve(r);
    }

    @PluginMethod
    public void info(PluginCall call) {
        try {
            Context c = getContext();
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            JSObject r = new JSObject();
            r.put("pkg", c.getPackageName());
            r.put("code", PackageInfoCompat.getLongVersionCode(pi));
            r.put("name", pi.versionName);
            r.put("canInstall", canInstall());
            r.put("web", LMWeb.enabled());          // 바뀐 파일만 받는 업데이트를 쓸 수 있는지
            r.put("webCode", LMWeb.code());         // 덮어쓰기 층까지 친 지금 버전 코드
            r.put("webName", LMWeb.name());         // 덮어쓰기 층의 버전 이름 (없으면 빈 칸)
            call.resolve(r);
        } catch (PackageManager.NameNotFoundException e) {
            call.reject("info");
        }
    }

    // ---------- 바뀐 파일만 받는 업데이트 (LMWeb) ----------

    @PluginMethod
    public void webCheck(PluginCall call) {
        new Thread(() -> {
            try { call.resolve(JSObject.fromJSONObject(LMWeb.check())); }
            catch (Exception e) { call.reject(String.valueOf(e.getMessage())); }
        }).start();
    }

    @PluginMethod
    public void webDownload(PluginCall call) { LMWeb.download(); call.resolve(); }

    @PluginMethod
    public void webStatus(PluginCall call) {
        JSObject r = new JSObject();
        r.put("state", LMWeb.state);
        r.put("done", LMWeb.done);
        r.put("total", LMWeb.total);
        r.put("error", LMWeb.error);
        call.resolve(r);
    }

    @PluginMethod
    public void webApply(PluginCall call) {
        try {
            boolean now = Boolean.TRUE.equals(call.getBoolean("now", true));
            LMWeb.apply(now);
            call.resolve();
            if (now) getBridge().reload();   // 새 파일로 첫 화면부터 다시 연다
        } catch (Exception e) { call.reject(String.valueOf(e.getMessage())); }
    }

    @PluginMethod
    public void webOk(PluginCall call) { LMWeb.ok(); call.resolve(); }

    @PluginMethod
    public void download(PluginCall call) {
        String url = call.getString("url", "");
        if (!url.startsWith("https://github.com/") || !url.contains("/releases/download/") || !url.endsWith(".apk")) {
            call.reject("허용되지 않은 주소");
            return;
        }
        if ("downloading".equals(state)) { call.resolve(); return; }
        state = "downloading"; done = 0; total = -1; error = "";
        final File out = apkFile();
        worker = new Thread(() -> {
            HttpURLConnection con = null;
            try {
                String u = url;
                for (int hop = 0; hop < 5; hop++) {   // github.com → 파일 서버로 넘겨준다
                    con = (HttpURLConnection) new URL(u).openConnection();
                    con.setInstanceFollowRedirects(false);
                    con.setConnectTimeout(15000);
                    con.setReadTimeout(30000);
                    int code = con.getResponseCode();
                    if (code >= 300 && code < 400) {
                        String loc = con.getHeaderField("Location");
                        con.disconnect();
                        if (loc == null || !loc.startsWith("https://")) throw new Exception("잘못된 이동");
                        u = loc;
                        continue;
                    }
                    if (code != 200) throw new Exception("HTTP " + code);
                    break;
                }
                total = con.getContentLengthLong();
                File tmp = new File(out.getPath() + ".part");
                try (InputStream in = con.getInputStream(); FileOutputStream fo = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) { fo.write(buf, 0, n); done += n; }
                }
                if (total > 0 && done != total) throw new Exception("받다가 끊김");
                if (out.exists()) out.delete();
                if (!tmp.renameTo(out)) throw new Exception("저장 실패");
                state = "done";
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
                state = "error";
            } finally {
                if (con != null) con.disconnect();
            }
        });
        worker.start();
        call.resolve();
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject r = new JSObject();
        r.put("state", state);
        r.put("done", done);
        r.put("total", total);
        r.put("error", error);
        call.resolve(r);
    }

    @PluginMethod
    public void install(PluginCall call) {
        Context c = getContext();
        File f = apkFile();
        if (!f.exists()) { call.reject("받은 파일이 없음"); return; }
        JSObject r = new JSObject();
        if (!canInstall()) {   // 처음 한 번: 'LM 27이 앱을 설치하도록 허용' 설정 화면
            Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
            s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(s);
            r.put("needPermission", true);
            call.resolve(r);
            return;
        }
        Uri uri = FileProvider.getUriForFile(c, c.getPackageName() + ".fileprovider", f);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
        r.put("needPermission", false);
        call.resolve(r);
    }
}
