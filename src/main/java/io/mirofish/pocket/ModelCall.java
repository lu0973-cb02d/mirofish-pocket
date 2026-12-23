package io.mirofish.pocket;

import java.net.HttpURLConnection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.ObjLongConsumer;
import org.json.JSONException;
import org.json.JSONObject;

/** One logical request: retries, the single truncation retry and the max_tokens rename. */
final class ModelCall {
    static long[] delays = {5000, 20000, 60000};
    static final long MAX_WAIT = 300000;
    static final int MAX_OUTPUT = 16000;
    private static final Set<String> completionTokens = ConcurrentHashMap.newKeySet();
    /** Lets a job control requests made deeper down without passing a parameter through every step. */
    static final ThreadLocal<Session> current = new ThreadLocal<>();

    /** Returns false when the user wants to stop waiting. */
    interface Waiter { boolean sleep(long ms, String note); }

    static final class Result {
        final String text;
        final boolean doubled;
        final int attempts;
        Result(String text, boolean doubled, int attempts) {
            this.text = text;
            this.doubled = doubled;
            this.attempts = attempts;
        }
    }

    /** May be shared by several threads; abort() and cancelled can be used from any of them. */
    static final class Session {
        volatile Waiter waiter;
        volatile Runnable onRequest;
        /** Told about each failure that will be retried, with the wait before the next attempt. */
        volatile ObjLongConsumer<ModelError> onRetry;
        /** Gives up waiting between attempts but lets a request already sent finish. */
        volatile boolean cancelled;
        volatile boolean aborted;
        final AtomicInteger requests = new AtomicInteger();
        final Set<HttpURLConnection> live = ConcurrentHashMap.newKeySet();

        Session() { waiter = (ms, note) -> ModelCall.sleep(ms, () -> cancelled || aborted); }

        void abort() {
            aborted = true;
            // Closing a TLS socket writes to the network, which the main thread may not do.
            new Thread(() -> { for (HttpURLConnection conn : live) conn.disconnect(); }, "pocket-abort").start();
        }
    }

    static boolean sleep(long ms, BooleanSupplier stop) {
        long end = System.nanoTime() + ms * 1000000;
        for (;;) {
            if (stop.getAsBoolean()) return false;
            long left = (end - System.nanoTime()) / 1000000;
            if (left <= 0) return true;
            try {
                Thread.sleep(Math.min(200, left));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    static Result run(String endpoint, String key, String body, int timeout) throws ModelError {
        Session session = current.get();
        return run(endpoint, key, body, timeout, session == null ? new Session() : session);
    }

    static Result run(String endpoint, String key, String body, int timeout, Session session) throws ModelError {
        return run(endpoint, key, body, timeout, session, true);
    }

    /** With recover false there are no retries and no larger second attempt (connection test). */
    static Result run(String endpoint, String key, String body, int timeout, Session session, boolean recover) throws ModelError {
        try {
            JSONObject json = new JSONObject(body);
            String memory = endpoint + "\n" + json.optString("model");
            if (completionTokens.contains(memory)) rename(json);
            int retries = 0, attempts = 0;
            boolean doubled = false;
            for (;;) {
                if (session.aborted) throw ModelError.cancelled();
                attempts++;
                session.requests.incrementAndGet();
                Runnable listener = session.onRequest;
                if (listener != null) listener.run();
                try {
                    return new Result(ModelClient.post(endpoint, key, json.toString(), timeout, session), doubled, attempts);
                } catch (ModelError e) {
                    if (e.status == 400 && json.has("max_tokens") && e.getMessage().contains("max_completion_tokens")) {
                        rename(json);
                        completionTokens.add(memory);
                        continue;
                    }
                    if (!recover) throw e;
                    if (e.kind == ModelError.Kind.CERTIFICATE && Trust.local(ModelClient.address(endpoint)))
                        throw e.with("如果是自己的服务，请到「连接」里点「测试连接」，核对后信任它的证书。");
                    if (e.kind == ModelError.Kind.TRUNCATED) {
                        String field = json.has("max_completion_tokens") ? "max_completion_tokens" : "max_tokens";
                        int limit = json.optInt(field);
                        if (doubled || limit <= 0 || limit >= MAX_OUTPUT) throw e;
                        json.put(field, Math.min(limit * 2, MAX_OUTPUT));
                        doubled = true;
                        continue;
                    }
                    if (!e.retryable()) throw e;
                    if (retries >= delays.length) throw e.with("（已自动重试 " + retries + " 次）");
                    long wait = e.retryAfterMs >= 0 ? e.retryAfterMs : delays[retries];
                    if (wait > MAX_WAIT)
                        throw e.with("服务商要求等待约 " + (wait + 59999) / 60000 + " 分钟后再试，请到时再继续。");
                    retries++;
                    String note = reason(e.kind) + "，" + (wait + 999) / 1000 + " 秒后自动重试（第 " + retries + "/" + delays.length + " 次）";
                    ObjLongConsumer<ModelError> retrying = session.onRetry;
                    if (retrying != null) retrying.accept(e, wait);
                    if (!session.waiter.sleep(wait, note) || session.aborted) throw ModelError.cancelled();
                }
            }
        } catch (JSONException e) {
            throw new ModelError(ModelError.Kind.FORMAT, "请求内容格式有误。");
        }
    }

    private static void rename(JSONObject json) throws JSONException {
        if (json.has("max_tokens")) json.put("max_completion_tokens", json.remove("max_tokens"));
    }

    private static String reason(ModelError.Kind kind) {
        if (kind == ModelError.Kind.BUSY) return "服务商限流";
        if (kind == ModelError.Kind.SERVER) return "服务商暂时出错";
        if (kind == ModelError.Kind.TIMEOUT) return "等待超时";
        return "网络连接失败";
    }
}
