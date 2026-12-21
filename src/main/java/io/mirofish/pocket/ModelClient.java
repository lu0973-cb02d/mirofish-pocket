package io.mirofish.pocket;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

final class ModelClient {
    private final WebView page;
    private final AtomicBoolean busy = new AtomicBoolean();

    ModelClient(WebView page) { this.page = page; }

    @JavascriptInterface public boolean complete(String endpoint, String key, String body) {
        if (!busy.compareAndSet(false, true)) return false;
        new Thread(() -> {
            String result = "", error = "";
            HttpsURLConnection conn = null;
            try {
                URI uri = URI.create(endpoint);
                if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                        || uri.getQuery() != null || uri.getFragment() != null || !uri.getPath().endsWith("/chat/completions"))
                    throw new IllegalArgumentException();
                conn = (HttpsURLConnection) uri.toURL().openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(120000);
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("Authorization", "Bearer " + key);
                try (OutputStream output = conn.getOutputStream()) {
                    output.write(body.getBytes(StandardCharsets.UTF_8));
                }
                int status = conn.getResponseCode();
                if (status != 200) error = "模型接口返回 HTTP " + status;
                else try (Reader input = new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)) {
                    StringBuilder data = new StringBuilder();
                    char[] chunk = new char[4096];
                    int n;
                    while ((n = input.read(chunk)) != -1) {
                        if (data.length() + n > 1000000) throw new IOException();
                        data.append(chunk, 0, n);
                    }
                    result = new JSONObject(data.toString()).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content").trim();
                    if (result.isEmpty() || result.equals("null")) error = "模型没有返回文本";
                }
            } catch (Exception e) {
                error = "调用失败，请检查网络、服务地址和模型响应格式。";
            } finally {
                if (conn != null) conn.disconnect();
                busy.set(false);
            }
            String callback = "window.modelReply(" + JSONObject.quote(result) + "," + JSONObject.quote(error) + ")";
            page.post(() -> page.evaluateJavascript(callback, null));
        }).start();
        return true;
    }
}
