package party.lm27.app;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeWebViewClient;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.Map;

/**
 * 바뀐 파일만 받는 업데이트: 받아 둔 파일(LMWeb 덮어쓰기 층)이 있는 경로만 그 파일로 답하고,
 * 나머지는 Capacitor 기본(APK 안 파일)에 맡긴다.
 * (Capacitor의 RouteProcessor는 요청마다 공유 값을 바꿔 동시에 오는 요청이 섞일 수 있어서 쓰지 않는다)
 */
class LMWebClient extends BridgeWebViewClient {
    private final Bridge bridge;

    LMWebClient(Bridge bridge) {
        super(bridge);
        this.bridge = bridge;
    }

    @Override
    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
        try {
            WebResourceResponse r = overlay(request);
            if (r != null) return r;
        } catch (Exception ignored) {}
        return super.shouldInterceptRequest(view, request);
    }

    private WebResourceResponse overlay(WebResourceRequest request) throws Exception {
        if (!"GET".equalsIgnoreCase(request.getMethod())) return null;
        Uri u = request.getUrl();
        String local = bridge.getLocalUrl();
        if (local == null || u.getHost() == null) return null;
        Uri app = Uri.parse(local);
        if (!u.getHost().equalsIgnoreCase(app.getHost()) || !String.valueOf(u.getScheme()).equalsIgnoreCase(app.getScheme())) return null;
        Map<String, String> h = request.getRequestHeaders();
        if (h != null) for (String k : h.keySet()) if ("range".equalsIgnoreCase(k)) return null;   // 부분 요청(소리 · 영상)은 기본 처리에 맡긴다
        String path = u.getPath();
        if (path == null || path.isEmpty() || path.equals("/")) path = "/index.html";
        for (String seg : path.split("/")) if (seg.equals("..")) return null;
        File f = LMWeb.file(path);
        if (f == null) return null;
        InputStream in = new FileInputStream(f);
        String mime = mime(path);
        if (mime.equals("text/html")) in = bridge.getLocalServer().getJavaScriptInjectedStream(in);   // Capacitor 연결 스크립트를 넣는다 (기본 처리와 같게)
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-cache");
        return new WebResourceResponse(mime, mime.startsWith("text/") || mime.endsWith("javascript") || mime.endsWith("json") ? "UTF-8" : null, 200, "OK", headers, in);
    }

    private static String mime(String path) {
        String p = path.toLowerCase();
        int dot = p.lastIndexOf('.');
        String ext = dot >= 0 ? p.substring(dot + 1) : "";
        switch (ext) {
            case "html": case "htm": return "text/html";
            case "js": case "mjs": return "application/javascript";
            case "css": return "text/css";
            case "json": case "map": return "application/json";
            case "svg": return "image/svg+xml";
            case "webp": return "image/webp";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "ico": return "image/x-icon";
            case "woff2": return "font/woff2";
            case "woff": return "font/woff";
            case "ttf": return "font/ttf";
            case "mp3": return "audio/mpeg";
            case "ogg": return "audio/ogg";
            case "wav": return "audio/wav";
            case "mp4": return "video/mp4";
            case "wasm": return "application/wasm";
            case "txt": return "text/plain";
        }
        String g = URLConnection.guessContentTypeFromName(p);
        return g != null ? g : "application/octet-stream";
    }
}
