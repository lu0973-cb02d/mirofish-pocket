package io.mirofish.pocket;

import static io.mirofish.pocket.FakeServer.finish;
import static io.mirofish.pocket.FakeServer.ok;
import static org.junit.Assert.*;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ModelCallTest {
    private static final String KEY = "test-key-not-real-123456";
    private static final String BODY = "{\"model\":\"m\",\"max_tokens\":1500,\"messages\":[]}";
    private long[] saved;

    @Before public void quick() {
        saved = ModelCall.delays;
        ModelCall.delays = new long[]{5, 10, 15};
    }

    @After public void restore() { ModelCall.delays = saved; }

    private static FakeServer.Reply status(int status, String body) { return new FakeServer.Reply(status, body); }

    private static ModelError fail(FakeServer server) {
        try {
            ModelCall.run(server.url(), KEY, BODY, 5000);
        } catch (ModelError e) {
            return e;
        }
        throw new AssertionError("expected a failure");
    }

    @Test public void classifiesStatusesAndKeepsProviderText() throws Exception {
        Object[][] cases = {
                {401, "{\"error\":{\"message\":\"bad key\"}}", ModelError.Kind.AUTH, 1, "bad key"},
                {403, "{\"message\":\"no access\"}", ModelError.Kind.AUTH, 1, "no access"},
                {404, "{\"error\":\"no such model\"}", ModelError.Kind.MISSING, 1, "no such model"},
                {402, "{\"msg\":\"pay\"}", ModelError.Kind.QUOTA, 1, "pay"},
                {429, "{\"error\":{\"message\":\"x\",\"code\":\"insufficient_quota\"}}", ModelError.Kind.QUOTA, 1, "x"},
                {429, "{\"error\":{\"message\":\"账户余额不足\"}}", ModelError.Kind.QUOTA, 1, "账户余额不足"},
                {429, "slow down", ModelError.Kind.BUSY, 4, "slow down"},
                {500, "<html><style>p{}</style><body><h1>Oops</h1>\n\n  here</body></html>", ModelError.Kind.SERVER, 4, "Oops here"},
                {408, "", ModelError.Kind.SERVER, 4, ""},
                {400, "{\"error\":{\"message\":\"bad request\"}}", ModelError.Kind.REJECTED, 1, "bad request"},
                {200, "{\"error\":{\"message\":\"inside success\"}}", ModelError.Kind.REJECTED, 1, "inside success"},
                {200, "{\"choices\":[{\"message\":{\"content\":\"\"}}]}", ModelError.Kind.EMPTY, 1, ""},
                {200, "{\"choices\":[{\"finish_reason\":\"content_filter\",\"message\":{\"content\":null}}]}", ModelError.Kind.BLOCKED, 1, "内容审核"},
                {200, "{\"choices\":[{\"finish_reason\":\"sensitive\",\"message\":{\"content\":\"半句\"}}]}", ModelError.Kind.BLOCKED, 1, "内容审核"},
                {200, "not json", ModelError.Kind.FORMAT, 1, ""},
        };
        for (Object[] c : cases) {
            try (FakeServer server = new FakeServer(status((int) c[0], (String) c[1]))) {
                ModelError error = fail(server);
                assertEquals(error.getMessage(), c[2], error.kind);
                assertEquals(error.getMessage(), (int) c[3], server.bodies.size());
                assertTrue(error.getMessage(), error.getMessage().contains((String) c[4]));
                if ((int) c[0] != 200) assertTrue(error.getMessage(), error.getMessage().contains("HTTP " + c[0]));
                assertEquals((int) c[3] == 4, error.getMessage().endsWith("（已自动重试 3 次）"));
            }
        }
    }

    @Test public void keyNeverAppearsInErrors() throws Exception {
        String padded = new String(new char[290]).replace('\0', 'a') + " " + KEY + " tail";
        for (String body : new String[]{"{\"error\":{\"message\":\"Incorrect key " + KEY + "\"}}", "<p>" + KEY + "</p>", padded}) {
            try (FakeServer server = new FakeServer(status(401, body))) {
                String message = fail(server).getMessage();
                assertFalse(message, message.contains("test-k"));
                assertTrue(message.length() < 400);
            }
        }
        ModelError error = assertThrows(ModelError.class,
                () -> ModelCall.run("http://127.0.0.1:1/v1/chat/completions", KEY + "\nx", BODY, 1000));
        assertFalse(error.getMessage().contains(KEY));
    }

    @Test public void retriesBusyAndReportsWaits() throws Exception {
        try (FakeServer server = new FakeServer(status(429, ""), status(503, ""), ok("done"))) {
            ModelCall.Session session = new ModelCall.Session();
            List<String> notes = new ArrayList<>();
            session.waiter = (ms, note) -> notes.add(ms + " " + note);
            ModelCall.Result result = ModelCall.run(server.url(), KEY, BODY, 5000, session);
            assertEquals("done", result.text);
            assertEquals(3, result.attempts);
            assertFalse(result.doubled);
            assertEquals(3, session.requests.get());
            assertEquals("5 服务商限流，1 秒后自动重试（第 1/3 次）", notes.get(0));
            assertEquals("10 服务商暂时出错，1 秒后自动重试（第 2/3 次）", notes.get(1));
        }
    }

    @Test public void followsRetryAfter() throws Exception {
        try (FakeServer server = new FakeServer(status(429, "").after("7"), ok("done"))) {
            ModelCall.Session session = new ModelCall.Session();
            List<Long> waits = new ArrayList<>();
            session.waiter = (ms, note) -> waits.add(ms);
            ModelCall.run(server.url(), KEY, BODY, 5000, session);
            assertEquals(Long.valueOf(7000), waits.get(0));
        }
        try (FakeServer server = new FakeServer(status(429, "").after("3600"))) {
            ModelError error = fail(server);
            assertEquals(1, server.bodies.size());
            assertTrue(error.getMessage(), error.getMessage().contains("60 分钟"));
        }
        long date = ModelClient.retryAfter(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
                .format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(120)));
        assertTrue(date > 100000 && date <= 120000);
        assertEquals(-1, ModelClient.retryAfter("soon"));
    }

    @Test public void aRateLimitThatNamesAWaitIsNotAnEmptyAccount() {
        Object[][] cases = {
                {7000L, "{\"error\":{\"message\":\"You exceeded your current quota, check your billing\"}}", 7000L},
                {-1L, "{\"error\":{\"message\":\"Quota exceeded. Please retry in 37.5s.\"}}", 37500L},
                {-1L, "{\"error\":{\"message\":\"quota\",\"details\":[{\"retryDelay\": \"41s\"}]}}", 41000L},
                {-1L, "billing: retry after 2m30s", 150000L},
                {-1L, "quota, retry after 20", 20000L},
        };
        for (Object[] c : cases) {
            ModelError error = ModelClient.failure(429, (long) c[0], (String) c[1], KEY);
            assertEquals((String) c[1], ModelError.Kind.BUSY, error.kind);
            assertEquals((String) c[1], (long) c[2], error.retryAfterMs);
        }
        assertEquals(ModelError.Kind.QUOTA, ModelClient.failure(429, -1, "insufficient_quota", KEY).kind);
        assertEquals(ModelError.Kind.QUOTA, ModelClient.failure(402, 1000, "retry in 5s", KEY).kind);
    }

    @Test public void cancellingInterruptsTheWait() throws Exception {
        ModelCall.delays = new long[]{60000, 60000, 60000};
        try (FakeServer server = new FakeServer(status(500, ""))) {
            ModelCall.Session session = new ModelCall.Session();
            new Thread(() -> {
                ModelCall.sleep(500, () -> false);
                session.cancelled = true;
            }).start();
            long start = System.currentTimeMillis();
            ModelError error = assertThrows(ModelError.class,
                    () -> ModelCall.run(server.url(), KEY, BODY, 5000, session));
            assertEquals(ModelError.Kind.CANCELLED, error.kind);
            assertTrue(System.currentTimeMillis() - start < 5000);
        }
    }

    @Test public void abortDisconnectsARequestInFlight() throws Exception {
        try (FakeServer server = new FakeServer(ok("late").slow(20000))) {
            ModelCall.Session session = new ModelCall.Session();
            new Thread(() -> {
                ModelCall.sleep(700, () -> false);
                session.abort();
            }).start();
            long start = System.currentTimeMillis();
            ModelError error = assertThrows(ModelError.class,
                    () -> ModelCall.run(server.url(), KEY, BODY, 30000, session));
            assertEquals(ModelError.Kind.CANCELLED, error.kind);
            assertTrue(System.currentTimeMillis() - start < 8000);
        }
    }

    @Test public void timeoutAndRefusedConnection() throws Exception {
        try (FakeServer server = new FakeServer(ok("late").slow(1000))) {
            ModelError error = assertThrows(ModelError.class,
                    () -> ModelCall.run(server.url(), KEY, BODY, 100, new ModelCall.Session(), false));
            assertEquals(ModelError.Kind.TIMEOUT, error.kind);
        }
        ModelError error = assertThrows(ModelError.class,
                () -> ModelClient.request("http://127.0.0.1:1/v1/chat/completions", KEY, BODY, 1000));
        assertEquals(ModelError.Kind.NETWORK, error.kind);
        assertTrue(error.getMessage().startsWith("调用失败，"));
        assertEquals(ModelError.Kind.CERTIFICATE,
                ModelClient.classify(new javax.net.ssl.SSLHandshakeException("untrusted")).kind);
    }

    @Test public void doublesOnceWhenTruncated() throws Exception {
        try (FakeServer server = new FakeServer(finish("half", "length"), ok("whole"))) {
            ModelCall.Result result = ModelCall.run(server.url(), KEY, BODY, 5000);
            assertEquals("whole", result.text);
            assertTrue(result.doubled);
            assertEquals(3000, new JSONObject(server.bodies.get(1)).getInt("max_tokens"));
        }
        try (FakeServer server = new FakeServer(finish("half", "length"))) {
            ModelError error = fail(server);
            assertEquals(ModelError.Kind.TRUNCATED, error.kind);
            assertEquals(2, server.bodies.size());
        }
        try (FakeServer server = new FakeServer(finish("half", "length"))) {
            assertThrows(ModelError.class,
                    () -> ModelCall.run(server.url(), KEY, BODY.replace("1500", "9000"), 5000));
            assertEquals(16000, new JSONObject(server.bodies.get(1)).getInt("max_tokens"));
        }
    }

    @Test public void switchesToMaxCompletionTokensAndRemembers() throws Exception {
        try (FakeServer server = new FakeServer(status(400,
                "{\"error\":{\"message\":\"Unsupported parameter: 'max_tokens'. Use 'max_completion_tokens' instead.\"}}"), ok("done"))) {
            ModelCall.run(server.url(), KEY, BODY, 5000);
            ModelCall.run(server.url(), KEY, BODY, 5000);
            assertEquals(3, server.bodies.size());
            for (int i = 1; i < 3; i++) {
                JSONObject sent = new JSONObject(server.bodies.get(i));
                assertEquals(1500, sent.getInt("max_completion_tokens"));
                assertFalse(sent.has("max_tokens"));
            }
        }
    }

    @Test public void httpIsOnlyForTheLocalNetwork() throws Exception {
        for (String host : new String[]{"127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.1.5",
                "169.254.1.1", "::1", "fd00::1", "fc00::1", "fe80::1"})
            assertTrue(host, ModelClient.local(InetAddress.getByName(host)));
        for (String host : new String[]{"8.8.8.8", "172.32.0.1", "192.169.0.1", "100.64.0.1", "0.0.0.0", "2001:db8::1", "fec0::1"})
            assertFalse(host, ModelClient.local(InetAddress.getByName(host)));
        ModelError error = assertThrows(ModelError.class,
                () -> ModelClient.request("http://8.8.8.8/v1/chat/completions", KEY, BODY, 1000));
        assertEquals("公网地址必须使用 https。http 只能用于局域网里的模型。", error.getMessage());
        for (String url : new String[]{"ftp://127.0.0.1/chat/completions", "http://u:p@127.0.0.1/chat/completions",
                "https://a.example/v1/chat/completions?x=1", "https://a.example/v1/chat/completions#f",
                "https://a.example/v1/models", "not a url", "mailto:a@b"})
            assertThrows(url, ModelError.class, () -> ModelClient.address(url));
    }

    @Test public void aSelfSignedServerIsReachedOnlyWithTheAcceptedCertificate() throws Exception {
        Trust.load(RuntimeEnvironment.getApplication());
        try (FakeServer server = FakeServer.secure(ok("好")); FakeServer other = FakeServer.secure(ok("假"))) {
            ModelError refused = fail(server);
            assertEquals(ModelError.Kind.CERTIFICATE, refused.kind);
            assertTrue(refused.getMessage().contains("测试连接"));
            JSONObject reply = ModelClient.probeReply(server.url(), KEY, "m");
            assertEquals("证书不受信任，已停止连接。", reply.getString("error"));
            String fingerprint = reply.getString("certificate");
            assertTrue(fingerprint, fingerprint.matches("([0-9A-F]{2}:){31}[0-9A-F]{2}"));
            assertEquals(fingerprint, ModelClient.modelsReply(server.url(), KEY).getString("certificate"));
            assertTrue("something was sent before the user agreed", server.bodies.isEmpty());

            assertTrue(Trust.accept(URI.create(server.url()), fingerprint));
            assertEquals("好", ModelCall.run(server.url(), KEY, BODY, 5000).text);
            assertFalse(ModelClient.probeReply(server.url(), KEY, "m").has("certificate"));

            // The same address shows another certificate than the accepted one.
            assertTrue(Trust.accept(URI.create(other.url()), fingerprint));
            assertTrue(fail(other).getMessage().startsWith("服务器的证书和你信任过的那张不一样"));
            assertNotEquals(fingerprint, ModelClient.probeReply(other.url(), KEY, "m").getString("certificate"));
            assertTrue(other.bodies.isEmpty());

            assertFalse(Trust.accept(URI.create("https://8.8.8.8/v1/chat/completions"), fingerprint));
            // A public name can be sent to a machine on the local network, so where it leads does not matter.
            for (String name : new String[]{"127.0.0.1", "[fd00::1]", "localhost", "nas", "NAS.local", "box.fritz.lan", "a.home.arpa"})
                assertTrue(name, Trust.localName(name));
            for (String name : new String[]{"api.example.com", "local.example.com", "nas.local.example", "a.lan.", "8.8.8.8.nip.io", null})
                assertFalse(name, Trust.localName(name));
            Trust.forget();
            assertEquals(ModelError.Kind.CERTIFICATE, fail(server).kind);
        }
    }

    @Test public void probeAndModelList() throws Exception {
        try (FakeServer server = new FakeServer(ok("好"))) {
            JSONObject reply = ModelClient.probeReply(server.url(), KEY, "m");
            assertTrue(reply.getBoolean("ok"));
            assertEquals("", reply.getString("note"));
            assertEquals(64, new JSONObject(server.bodies.get(0)).getInt("max_tokens"));
        }
        try (FakeServer server = new FakeServer(finish("", "length"))) {
            JSONObject reply = ModelClient.probeReply(server.url(), KEY, "m");
            assertTrue(reply.getBoolean("ok"));
            assertTrue(reply.getString("note").contains("输出上限"));
            assertEquals(1, server.bodies.size());
        }
        try (FakeServer server = new FakeServer(status(429, "busy"))) {
            assertFalse(ModelClient.probeReply(server.url(), KEY, "m").getBoolean("ok"));
            assertEquals(1, server.bodies.size());
        }
        try (FakeServer server = new FakeServer(status(200, "{\"data\":[{\"id\":\"b\"},{\"id\":\"a\"},{\"id\":\"b\"}]}"))) {
            assertEquals("[\"a\",\"b\"]", ModelClient.modelsReply(server.url(), KEY).getJSONArray("items").toString());
            assertEquals("/v1/models", server.paths.get(0));
        }
        try (FakeServer server = new FakeServer(status(404, "nope"))) {
            assertEquals("这个服务商不提供模型列表，请手动填写模型名称",
                    ModelClient.modelsReply(server.url(), KEY).getString("error"));
        }
    }
}
