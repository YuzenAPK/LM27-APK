package party.lm27.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.content.pm.PackageInfoCompat;


import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 바뀐 게임 파일만 받는 업데이트 (덮어쓰기 층).
 *
 * - 빌드마다 워크플로가 게임 파일을 GitHub Pages에 올린다: f/<sha256> 파일들 + manifest.json + manifest.sig
 * - manifest.sig는 APK 서명 키(같은 키)로 만든 서명이다. 앱은 자기 APK 서명 인증서로 확인하므로
 *   APK 서명 키를 가진 사람만 업데이트를 낼 수 있다 (전체 APK 업데이트와 같은 조건)
 * - 받은 파일은 앱 저장 공간 lmweb/obj/<sha256>에 두고, APK 안 파일과 다른 경로만 그 파일로 바꿔 보여 준다 (LMWebClient)
 * - 안드로이드 코드가 바뀐 빌드(native 값이 다름)는 이 방식으로 받지 않는다 → 전체 APK 업데이트
 * - 새 APK를 설치하면 덮어쓰기 층을 비운다. 덮어쓰기 층으로 두 번 켰는데 게임이 시작되지 않으면(webOk 없음) 버린다
 */
final class LMWeb {
    private static Context ctx;
    private static File root, objDir, stateFile;
    private static volatile Map<String, String> overlay = new HashMap<>();   // 요청 경로 → sha256
    private static Map<String, String> builtin;                               // APK 안 파일 경로 → sha256
    private static long apkCode;
    private static long webCode;
    private static long stagedCode;   // '나중에 적용'으로 저장해 둔 판 (다음 실행부터 보임)
    private static String webName = "";

    // webCheck가 고른 새 목록 (webDownload · webApply가 쓴다)
    private static JSONObject pending;
    private static Map<String, Long> need = new LinkedHashMap<>();   // 받을 sha256 → 크기

    // 받기 진행 상황
    static volatile String state = "idle";   // idle · downloading · done · error
    static volatile long done = 0, total = 0;
    static volatile String error = "";

    private LMWeb() {}

    static synchronized void init(Context c) {
        if (ctx != null) return;
        ctx = c.getApplicationContext();
        root = new File(ctx.getFilesDir(), "lmweb");
        objDir = new File(root, "obj");
        stateFile = new File(root, "state.json");
        objDir.mkdirs();
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            apkCode = PackageInfoCompat.getLongVersionCode(pi);
        } catch (Exception e) { apkCode = 0; }
        for (File f : objDir.listFiles()) if (f.getName().endsWith(".part")) f.delete();
        try {
            if (!stateFile.exists()) return;
            JSONObject s = new JSONObject(readAll(new java.io.FileInputStream(stateFile)));
            int tries = s.optInt("pending", 0);
            if (s.optLong("apkCode") != apkCode || tries >= 2 || !BuildConfig.LM_NATIVE.equals(s.optString("native"))) {
                drop();   // 새 APK이거나, 두 번 켜도 게임이 시작되지 않았으면 APK 안 파일로 돌아간다
                return;
            }
            Map<String, String> m = new HashMap<>();
            JSONObject map = s.getJSONObject("map");
            for (Iterator<String> it = map.keys(); it.hasNext(); ) {
                String p = it.next(), sha = map.getString(p);
                if (!new File(objDir, sha).isFile()) { drop(); return; }
                m.put(p, sha);
            }
            overlay = m;
            webCode = s.optLong("code");
            webName = s.optString("name");
            s.put("pending", tries + 1);
            writeState(s);
            gc(new HashSet<>(m.values()));   // 예전 판에만 쓰던 파일 정리
        } catch (Exception e) {
            drop();
        }
    }

    /** 게임이 정상으로 시작됨 (앱 스크립트가 부른다) */
    static synchronized void ok() {
        try {
            if (!stateFile.exists()) return;
            JSONObject s = new JSONObject(readAll(new java.io.FileInputStream(stateFile)));
            if (s.optInt("pending", 0) != 0) { s.put("pending", 0); writeState(s); }
        } catch (Exception ignored) {}
    }

    static void drop() {
        overlay = new HashMap<>();
        webCode = 0; webName = "";
        if (stateFile != null) stateFile.delete();
        gc(new HashSet<>());
    }

    /** 이 경로를 받아 둔 파일로 바꿔 보여 줄지: 있으면 그 파일, 없으면 null (APK 안 파일을 쓴다) */
    static File file(String path) {
        String sha = overlay.get(path);
        return sha == null ? null : new File(objDir, sha);
    }

    static boolean active() { return !overlay.isEmpty(); }

    static long apkCode() { return apkCode; }
    static long code() { return Math.max(stagedCode, Math.max(webCode, apkCode)); }
    static String name() { return webName; }
    static boolean enabled() { return BuildConfig.LM_WEB_BASE.startsWith("https://"); }

    /**
     * 새 목록을 받아 서명을 확인하고, 받아야 할 파일을 고른다.
     * 결과: {update:false} · {update:false, native:false}(안드로이드 코드가 바뀜 → 전체 APK) · {update:true, code, name, size}
     */
    static synchronized JSONObject check() throws Exception {
        JSONObject r = new JSONObject();
        if (!enabled()) { r.put("update", false); r.put("off", true); return r; }
        byte[] man = get(BuildConfig.LM_WEB_BASE + "manifest.json", 8 << 20);
        byte[] sig = android.util.Base64.decode(new String(get(BuildConfig.LM_WEB_BASE + "manifest.sig", 8192), "UTF-8").trim(), android.util.Base64.DEFAULT);
        if (!verify(man, sig)) throw new Exception("목록 서명이 맞지 않음");
        JSONObject m = new JSONObject(new String(man, "UTF-8"));
        if (!BuildConfig.LM_NATIVE.equals(m.optString("native"))) { r.put("update", false); r.put("native", false); return r; }
        long code = m.getLong("code");
        r.put("code", code);
        r.put("name", m.optString("name"));
        if (code <= code()) { r.put("update", false); return r; }
        Map<String, String> base = builtin();
        Map<String, Long> n = new LinkedHashMap<>();
        long size = 0;
        boolean changed = false;
        JSONObject files = m.getJSONObject("files");
        for (Iterator<String> it = files.keys(); it.hasNext(); ) {
            String p = it.next();
            JSONArray e = files.getJSONArray(p);
            String sha = e.getString(0);
            if (!sha.matches("[0-9a-f]{64}")) throw new Exception("잘못된 목록");
            String cur = overlay.containsKey(p) ? overlay.get(p) : base.get(p);
            if (sha.equals(cur)) continue;
            changed = true;
            if (n.containsKey(sha) || new File(objDir, sha).isFile()) continue;   // 이미 받아 둔 내용
            long sz = e.getLong(1);
            n.put(sha, sz);
            size += sz;
        }
        if (!changed) { r.put("update", false); return r; }   // 다시 빌드했을 뿐 내용이 같으면 알리지 않는다
        pending = m;
        need = n;
        r.put("update", true);
        r.put("size", size);
        return r;
    }

    static synchronized void download() {
        if ("downloading".equals(state)) return;
        if (pending == null) { state = "error"; error = "먼저 확인하세요"; return; }
        final Map<String, Long> list = new LinkedHashMap<>(need);
        long t = 0;
        for (long v : list.values()) t += v;
        total = t; done = 0; error = ""; state = "downloading";
        new Thread(() -> {
            try {
                for (Map.Entry<String, Long> e : list.entrySet()) fetchObj(e.getKey());
                state = "done";
            } catch (Exception ex) {
                error = String.valueOf(ex.getMessage());
                state = "error";
            }
        }).start();
    }

    /** 받은 파일로 덮어쓰기 층을 바꾼다. now=false면 저장만 하고 다음에 앱을 켤 때 적용한다 (게임 도중 파일이 섞이지 않게) */
    static synchronized void apply(boolean now) throws Exception {
        if (pending == null || !"done".equals(state)) throw new Exception("아직 다 받지 않음");
        Map<String, String> base = builtin();
        Map<String, String> m = new HashMap<>();
        JSONObject map = new JSONObject();
        JSONObject files = pending.getJSONObject("files");
        for (Iterator<String> it = files.keys(); it.hasNext(); ) {
            String p = it.next(), sha = files.getJSONArray(p).getString(0);
            if (sha.equals(base.get(p))) continue;   // APK 안 파일과 같으면 그대로 쓴다
            if (!new File(objDir, sha).isFile()) throw new Exception("빠진 파일");
            m.put(p, sha);
            map.put(p, sha);
        }
        JSONObject s = new JSONObject();
        s.put("apkCode", apkCode);
        s.put("native", BuildConfig.LM_NATIVE);
        s.put("code", pending.getLong("code"));
        s.put("name", pending.optString("name"));
        s.put("map", map);
        s.put("pending", 0);
        writeState(s);
        Set<String> keep = new HashSet<>(m.values());
        if (now) {
            overlay = m;
            webCode = pending.getLong("code");
            webName = pending.optString("name");
        } else {
            keep.addAll(overlay.values());   // 지금 보고 있는 파일은 이번 실행이 끝날 때까지 남긴다
            stagedCode = pending.getLong("code");
        }
        gc(keep);
        pending = null;
        need = new LinkedHashMap<>();
        state = "idle";
    }

    // ---------- 안쪽 ----------

    private static void fetchObj(String sha) throws Exception {
        File out = new File(objDir, sha), tmp = new File(objDir, sha + ".part");
        if (out.isFile()) return;
        HttpURLConnection con = open(BuildConfig.LM_WEB_BASE + "f/" + sha);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = con.getInputStream(); FileOutputStream fo = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) { fo.write(buf, 0, n); md.update(buf, 0, n); done += n; }
        } finally { con.disconnect(); }
        if (!hex(md.digest()).equals(sha)) { tmp.delete(); throw new Exception("받은 파일이 목록과 다름"); }
        if (!tmp.renameTo(out)) throw new Exception("저장 실패");
    }

    private static HttpURLConnection open(String u) throws Exception {
        if (!u.startsWith(BuildConfig.LM_WEB_BASE)) throw new Exception("허용되지 않은 주소");
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
            con.setInstanceFollowRedirects(false);
            con.setUseCaches(false);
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
            if (code != 200) { con.disconnect(); throw new Exception("HTTP " + code); }
            return con;
        }
        throw new Exception("이동이 너무 많음");
    }

    private static byte[] get(String u, int max) throws Exception {
        HttpURLConnection con = open(u + "?t=" + System.currentTimeMillis());
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > max) throw new Exception("너무 큼"); }
            return bo.toByteArray();
        } finally { con.disconnect(); }
    }

    @SuppressWarnings("deprecation")
    private static boolean verify(byte[] data, byte[] sig) {
        try {
            PackageManager pm = ctx.getPackageManager();
            android.content.pm.Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                sigs = pi.signingInfo.getApkContentsSigners();
            } else {
                PackageInfo pi = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length != 1) return false;
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(sigs[0].toByteArray()));
            java.security.Signature v = java.security.Signature.getInstance("SHA256withRSA");
            v.initVerify(cert.getPublicKey());
            v.update(data);
            return v.verify(sig);
        } catch (Exception e) {
            return false;
        }
    }

    private static synchronized Map<String, String> builtin() throws Exception {
        if (builtin != null) return builtin;
        Map<String, String> m = new HashMap<>();
        try (InputStream in = ctx.getAssets().open("public/lm27-files.json")) {
            JSONObject files = new JSONObject(readAll(in)).getJSONObject("files");
            for (Iterator<String> it = files.keys(); it.hasNext(); ) {
                String p = it.next();
                m.put(p, files.getJSONArray(p).getString(0));
            }
        }
        builtin = m;
        return m;
    }

    private static void gc(Set<String> keep) {
        File[] fs = objDir == null ? null : objDir.listFiles();
        if (fs == null) return;
        for (File f : fs) if (!keep.contains(f.getName()) && (pending == null || !need.containsKey(f.getName()))) f.delete();
    }

    private static void writeState(JSONObject s) throws Exception {
        File tmp = new File(root, "state.json.tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) { fo.write(s.toString().getBytes("UTF-8")); fo.getFD().sync(); }
        if (!tmp.renameTo(stateFile)) throw new Exception("상태 저장 실패");
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = i.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
