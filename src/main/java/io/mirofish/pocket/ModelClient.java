package io.mirofish.pocket;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The only way out to the network, so address rules are enforced here whatever the page asks for. */
final class ModelClient {
    private final WebView page;
    private final AtomicBoolean busy = new AtomicBoolean(), checking = new AtomicBoolean();
    private volatile ModelCall.Session running;
    /** The last unknown certificate that was shown to the user, and the server it belongs to. */
    private volatile String offered = "", offeredBy = "";

    ModelClient(WebView page) { this.page = page; }

    @JavascriptInterface public boolean complete(String endpoint, String key, String body) {
        if (!busy.compareAndSet(false, true)) return false;
        ModelCall.Session session = new ModelCall.Session();
        ModelCall.Waiter wait = session.waiter;
        session.waiter = (ms, note) -> {
            script("typeof window.modelNote === 'function' && window.modelNote(" + quote(note) + ")");
            return wait.sleep(ms, note);
        };
        running = session;
        new Thread(() -> {
            String result = "", error = "";
            try {
                result = ModelCall.run(endpoint, key, body, 120000, session).text;
            } catch (ModelError e) {
                error = e.getMessage();
            } finally {
                busy.set(false);
            }
            script("window.modelReply(" + quote(result) + "," + quote(error) + ")");
        }).start();
        return true;
    }

    @JavascriptInterface public void cancel() {
        ModelCall.Session session = running;
        if (session != null) session.cancelled = true;
    }

    @JavascriptInterface public boolean probe(String endpoint, String key, String model) {
        return check(() -> probeReply(endpoint, key, model));
    }

    @JavascriptInterface public boolean models(String endpoint, String key) {
        return check(() -> modelsReply(endpoint, key));
    }

    /** Accepts the certificate the last check found. The page passes back what the user has seen. */
    @JavascriptInterface public boolean trust(String fingerprint) {
        return !fingerprint.isEmpty() && fingerprint.equals(offered) && Trust.accept(URI.create(offeredBy), fingerprint);
    }

    @JavascriptInterface public void distrust() { Trust.forget(); }

    private interface Check { JSONObject run() throws JSONException; }

    private boolean check(Check task) {
        if (!checking.compareAndSet(false, true)) return false;
        new Thread(() -> {
            JSONObject reply = null;
            try {
                reply = task.run();
                offered = reply.optString("certificate");
                offeredBy = reply.optString("server");
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            } finally {
                checking.set(false);
            }
            String json = reply.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
            script("typeof window.connectionReply === 'function' && window.connectionReply(" + json + ")");
        }, "pocket-check").start();
        return true;
    }

    private void script(String js) { page.post(() -> page.evaluateJavascript(js, null)); }

    private static String quote(String text) {
        return JSONObject.quote(text).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    static JSONObject probeReply(String endpoint, String key, String model) throws JSONException {
        JSONObject reply = new JSONObject().put("kind", "probe");
        String body = new JSONObject().put("model", model).put("stream", false).put("max_tokens", 64)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "只回复一个字：好")))
                .toString();
        long start = System.nanoTime();
        String note = "";
        try {
            ModelCall.run(endpoint, key, body, 60000, new ModelCall.Session(), false);
        } catch (ModelError e) {
            if (e.kind != ModelError.Kind.TRUNCATED && e.kind != ModelError.Kind.EMPTY)
                return certificate(reply, e, endpoint).put("ok", false).put("error", e.getMessage());
            note = "连接正常。这个模型会先思考再回答，建议把输出上限调大。";
        }
        return reply.put("ok", true).put("ms", (System.nanoTime() - start) / 1000000).put("note", note);
    }

    /** Adds the certificate of a server that the user may decide to trust. */
    private static JSONObject certificate(JSONObject reply, ModelError error, String endpoint) throws JSONException {
        if (error.kind != ModelError.Kind.CERTIFICATE) return reply;
        URI uri = URI.create(endpoint);
        String shown = Trust.local(uri) ? Trust.shown(uri) : "";
        return shown.isEmpty() ? reply : reply.put("certificate", shown).put("server", endpoint);
    }

    static JSONObject modelsReply(String endpoint, String key) throws JSONException {
        JSONObject reply = new JSONObject().put("kind", "models");
        try {
            address(endpoint);
            String url = endpoint.substring(0, endpoint.length() - "/chat/completions".length()) + "/models";
            String body = exchange(URI.create(url), key, null, 30000, 4000000, new ModelCall.Session());
            JSONObject response = new JSONObject(body);
            if (!response.has("data") && !response.isNull("error")) throw failure(200, -1, body, key);
            JSONArray data = response.getJSONArray("data");
            TreeSet<String> ids = new TreeSet<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                String id = item == null ? "" : item.optString("id").trim();
                if (!id.isEmpty()) ids.add(id);
            }
            JSONArray items = new JSONArray();
            for (String id : ids) if (items.length() < 500) items.put(id);
            return reply.put("items", items);
        } catch (ModelError e) {
            return certificate(reply, e, endpoint)
                    .put("error", e.status == 404 ? "这个服务商不提供模型列表，请手动填写模型名称" : e.getMessage());
        } catch (JSONException e) {
            return reply.put("error", "模型列表的格式不兼容，请手动填写模型名称");
        }
    }

    static String request(String endpoint, String key, String body) throws ModelError {
        return request(endpoint, key, body, 120000);
    }

    static String request(String endpoint, String key, String body, int timeout) throws ModelError {
        return ModelCall.run(endpoint, key, body, timeout).text;
    }

    /** A single attempt. Everything except ModelCall should go through request(). */
    static String post(String endpoint, String key, String body, int timeout, ModelCall.Session session) throws ModelError {
        String data = exchange(address(endpoint), key, body, timeout, 1000000, session);
        try {
            JSONObject response = new JSONObject(data);
            Object error = response.opt("error");
            if (!response.has("choices") && (error instanceof JSONObject || error instanceof String && !((String) error).isEmpty()))
                throw failure(200, -1, data, key);
            JSONObject choice = response.getJSONArray("choices").getJSONObject(0);
            String finish = choice.optString("finish_reason");
            if ("length".equals(finish))
                throw new ModelError(ModelError.Kind.TRUNCATED,
                        "模型的回答到达输出上限被截断。请在连接设置里调大「输出上限」，或换用更简洁的模型。");
            // "sensitive" is Zhipu's word for it. Whatever text there is has been cut or replaced.
            if ("content_filter".equals(finish) || "sensitive".equals(finish))
                throw new ModelError(ModelError.Kind.BLOCKED, "回答被服务商的内容审核拦下了。请改写资料，或换用其他服务商。");
            JSONObject message = choice.getJSONObject("message");
            String result = message.isNull("content") ? "" : message.getString("content").trim();
            if (result.isEmpty() || result.equals("null")) throw new ModelError(ModelError.Kind.EMPTY, "模型没有返回文本");
            return result;
        } catch (JSONException e) {
            throw new ModelError(ModelError.Kind.FORMAT, "模型回复格式不兼容，请检查 Chat Completions 接口。");
        }
    }

    static URI address(String endpoint) throws ModelError {
        URI uri;
        try {
            uri = new URI(endpoint);
        } catch (URISyntaxException | NullPointerException e) {
            throw badAddress();
        }
        String scheme = uri.getScheme();
        if (!("https".equals(scheme) || "http".equals(scheme)) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || !uri.getPath().endsWith("/chat/completions"))
            throw badAddress();
        return uri;
    }

    private static ModelError badAddress() {
        return new ModelError(ModelError.Kind.REJECTED,
                "服务地址不正确：需要以 /chat/completions 结尾，且不能带用户名、查询参数或 #。");
    }

    static boolean local(InetAddress address) {
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()) return true;
        byte[] raw = address.getAddress();
        // isSiteLocalAddress covers the three private IPv4 ranges; IPv6 unique local needs its own test.
        return raw.length == 4 ? address.isSiteLocalAddress() : (raw[0] & 0xfe) == 0xfc;
    }

    private static String exchange(URI uri, String key, String body, int timeout, int limit, ModelCall.Session session)
            throws ModelError {
        HttpURLConnection conn = null;
        boolean plain = "http".equals(uri.getScheme());
        String accepted = plain ? null : Trust.accepted(uri);
        try {
            if (plain) for (InetAddress address : InetAddress.getAllByName(uri.getHost()))
                if (!local(address)) throw new ModelError(ModelError.Kind.REJECTED,
                        "公网地址必须使用 https。http 只能用于局域网里的模型。");
            // A system proxy would carry a cleartext key off the local network, and shows a certificate of its own.
            conn = (HttpURLConnection) (plain || accepted != null
                    ? uri.toURL().openConnection(Proxy.NO_PROXY) : uri.toURL().openConnection());
            if (accepted != null) Trust.only((HttpsURLConnection) conn, accepted);
            session.live.add(conn);
            if (session.aborted) throw ModelError.cancelled();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(timeout);
            if (!key.isEmpty()) {
                // The platform's own complaint about a bad header would quote the key.
                if (key.chars().anyMatch(c -> c < 32 || c > 126))
                    throw new ModelError(ModelError.Kind.AUTH, "密钥里有换行或其他无法发送的字符，请重新粘贴。");
                conn.setRequestProperty("Authorization", "Bearer " + key);
            }
            if (body != null) {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream output = conn.getOutputStream()) {
                    output.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = conn.getResponseCode();
            if (status != 200) {
                String raw = "";
                try (InputStream error = conn.getErrorStream()) {
                    if (error != null) raw = head(error, 8192);
                } catch (IOException unreadable) {
                    // The status alone still says what happened.
                }
                throw failure(status, retryAfter(conn.getHeaderField("Retry-After")), raw, key);
            }
            try (Reader input = new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)) {
                StringBuilder data = new StringBuilder();
                char[] chunk = new char[4096];
                int n;
                while ((n = input.read(chunk)) != -1) {
                    if (data.length() + n > limit) throw new ModelError(ModelError.Kind.FORMAT, "模型返回内容过长，请重试。");
                    data.append(chunk, 0, n);
                }
                return data.toString();
            }
        } catch (ModelError e) {
            throw e;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            if (session.aborted) throw ModelError.cancelled();
            // Exception texts are never shown: they may repeat headers.
            ModelError error = classify(e);
            throw error.kind != ModelError.Kind.CERTIFICATE || accepted == null ? error
                    : new ModelError(error.kind, "服务器的证书和你信任过的那张不一样，已停止连接。");
        } finally {
            if (conn != null) {
                session.live.remove(conn);
                conn.disconnect();
            }
        }
    }

    static ModelError classify(Exception e) {
        if (e instanceof SocketTimeoutException) return new ModelError(ModelError.Kind.TIMEOUT, "模型请求超时，请稍后再试。");
        if (e instanceof SSLException) {
            boolean certificate = e instanceof SSLHandshakeException || e instanceof SSLPeerUnverifiedException;
            boolean dropped = false;
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof CertificateException) certificate = true;
                if (cause instanceof EOFException || cause instanceof SocketException) dropped = true;
            }
            if (certificate && !dropped) return new ModelError(ModelError.Kind.CERTIFICATE, "证书不受信任，已停止连接。");
        }
        return new ModelError(ModelError.Kind.NETWORK, "调用失败，请检查网络和服务地址。");
    }

    private static String head(InputStream stream, int limit) throws IOException {
        byte[] data = new byte[limit];
        int size = 0, n;
        while (size < limit && (n = stream.read(data, size, limit - size)) != -1) size += n;
        return new String(data, 0, size, StandardCharsets.UTF_8);
    }

    static long retryAfter(String value) {
        if (value == null) return -1;
        value = value.trim();
        if (value.matches("\\d{1,9}")) return Long.parseLong(value) * 1000;
        try {
            long at = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
            return Math.max(0, at - System.currentTimeMillis());
        } catch (DateTimeParseException e) {
            return -1;
        }
    }

    private static final Pattern WAIT = Pattern.compile(
            "(?:retry (?:in|after) |retrydelay\"?\\s*:\\s*\"?)((?:\\d+(?:\\.\\d+)?(?:ms|h|m|s)?)+)");
    private static final Pattern PART = Pattern.compile("(\\d+(?:\\.\\d+)?)(ms|h|m|s)?");

    /** The wait named in an error text such as "retry in 2m30s" or "retryDelay": "37s", or -1. */
    private static long bodyWait(String lower) {
        Matcher found = WAIT.matcher(lower);
        if (!found.find()) return -1;
        double ms = 0;
        for (Matcher part = PART.matcher(found.group(1)); part.find(); ) {
            String unit = part.group(2) == null ? "s" : part.group(2);
            ms += Double.parseDouble(part.group(1))
                    * (unit.equals("ms") ? 1 : unit.equals("s") ? 1000 : unit.equals("m") ? 60000 : 3600000);
        }
        return (long) Math.ceil(ms);
    }

    static ModelError failure(int status, long retryAfterMs, String raw, String key) {
        String lower = raw.toLowerCase(Locale.ROOT);
        boolean unpaid = lower.matches("(?s).*(quota|billing|余额|欠费|arrears|insufficient.balance).*");
        // A wait given by the provider means a rate limit, even when the text mentions quota or billing.
        long hinted = status == 429 ? retryAfterMs >= 0 ? retryAfterMs : bodyWait(lower) : -1;
        if (hinted >= 0) {
            unpaid = false;
            retryAfterMs = hinted;
        }
        ModelError.Kind kind;
        String text;
        if (status == 401 || status == 403) {
            kind = ModelError.Kind.AUTH;
            text = "密钥无效，或没有这个模型的权限";
        } else if (status == 404) {
            kind = ModelError.Kind.MISSING;
            text = "地址路径或模型名称不对";
        } else if (status == 402 || (status == 429 || status == 200) && unpaid) {
            kind = ModelError.Kind.QUOTA;
            text = "额度用完或账户欠费";
        } else if (status == 429 || status == 200 && lower.matches("(?s).*(rate.?limit|too many requests|限流).*")) {
            kind = ModelError.Kind.BUSY;
            text = "服务商正在限流";
        } else if (status >= 500 || status == 408) {
            kind = ModelError.Kind.SERVER;
            text = "服务商暂时出错";
        } else {
            kind = ModelError.Kind.REJECTED;
            text = "服务商拒绝了这次请求";
        }
        String detail = detail(raw, key);
        return new ModelError(kind, status, retryAfterMs,
                text + "（HTTP " + status + "）。" + (detail.isEmpty() ? "" : "服务商说明：" + detail));
    }

    private static String detail(String raw, String key) {
        String text = "";
        try {
            String source = raw.trim();
            JSONObject json = source.startsWith("[") ? new JSONArray(source).getJSONObject(0) : new JSONObject(source);
            Object error = json.opt("error");
            if (error instanceof JSONObject) text = ((JSONObject) error).optString("message");
            if (text.isEmpty()) text = json.optString("message");
            if (text.isEmpty() && error instanceof String) text = (String) error;
            if (text.isEmpty()) text = json.optString("msg");
        } catch (JSONException notJson) {
            // Fall through to the plain text.
        }
        if (text.isEmpty()) text = raw.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ").replaceAll("<[^>]*>", " ");
        // Remove the key before shortening, so that no part of it can survive the cut.
        for (String secret : new String[]{key, key.trim()}) {
            if (secret.isEmpty()) continue;
            text = text.replace(secret, "***");
            for (int n = secret.length() - 1; n >= 6; n--)
                if (text.endsWith(secret.substring(0, n))) {
                    text = text.substring(0, text.length() - n) + "***";
                    break;
                }
        }
        text = text.replaceAll("\\s+", " ").trim();
        if (text.length() <= 300) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(299)) ? 299 : 300);
    }
}
