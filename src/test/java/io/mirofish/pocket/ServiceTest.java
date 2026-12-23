package io.mirofish.pocket;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.webkit.WebView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowService;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ServiceTest {
    private long[] saved;

    @Before public void slow() {
        saved = ModelCall.delays;
        ModelCall.delays = new long[]{60000, 60000, 60000};
    }

    @After public void restore() { ModelCall.delays = saved; }

    private JSONObject run(boolean timeout) throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (FakeServer server = new FakeServer(new FakeServer.Reply(500, ""))) {
            SimulationService.Control control = new SimulationService.Control(context);
            String input = new JSONObject().put("action", "create").put("title", "夜班车").put("material", "资料")
                    .put("size", 3).put("rounds", 1).put("model", "m").put("url", server.url()).toString();
            assertTrue(control.start(input, "test-key"));
            SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
            service.onStartCommand(new Intent(), 0, 1);
            for (int i = 0; i < 200 && server.bodies.isEmpty(); i++) Thread.sleep(50);
            Thread.sleep(500);
            assertTrue(SimulationService.running());
            if (timeout) {
                service.onTimeout(1, 1);
                assertTrue(Shadows.shadowOf(service).isForegroundStopped());
                assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
            } else control.pause();
            for (int i = 0; i < 100 && SimulationService.running(); i++) Thread.sleep(50);
            assertFalse(SimulationService.running());
            assertEquals(1, server.bodies.size());
            assertFalse(Studio.busy.get());
            return new JSONObject(control.snapshot());
        }
    }

    @Test public void pauseEndsARetryWait() throws Exception {
        assertEquals("已停止等待。", run(false).getString("error"));
    }

    @Test public void pausingARetryWaitOfASavedProjectIsNotAFailure() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (FakeServer server = new FakeServer(new FakeServer.Reply(500, "")); Store store = new Store(context)) {
            JSONObject project = new JSONObject().put("title", "夜班车").put("material", "资料").put("size", 3)
                    .put("rounds", 1).put("model", "m").put("url", server.url()).put("events", new JSONArray())
                    .put("news", new JSONArray()).put("interviews", new JSONArray());
            store.save(project, 0);
            SimulationService.Control control = new SimulationService.Control(context);
            assertTrue(control.start(new JSONObject().put("action", "step").put("id", project.getLong("id"))
                    .put("url", server.url()).put("model", "m").toString(), "test-key"));
            SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
            service.onStartCommand(new Intent(), 0, 1);
            for (int i = 0; i < 200 && server.bodies.isEmpty(); i++) Thread.sleep(50);
            Thread.sleep(500);
            control.pause();
            for (int i = 0; i < 100 && SimulationService.running(); i++) Thread.sleep(50);
            assertEquals("", new JSONObject(control.snapshot()).getString("error"));
            JSONObject stopped = store.load(project.getLong("id"));
            assertEquals("user", stopped.getString("pausedBy"));
            assertFalse(stopped.has("lastError"));
        }
    }

    @Test public void aWaitingPageCommandSaysSoAndCanBeCancelled() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        WebView page = new WebView(activity);
        activity.setContentView(page);
        try (FakeServer server = new FakeServer(new FakeServer.Reply(500, ""))) {
            JSONObject input = new JSONObject().put("action", "create").put("title", "夜班车").put("material", "资料")
                    .put("size", 3).put("rounds", 1).put("model", "m").put("url", server.url());
            Studio studio = new Studio(page);
            assertTrue(studio.dispatch(input.toString(), "test-key"));
            assertTrue(evaluated(page, "studioNote").contains("自动重试"));
            studio.cancel();
            assertTrue(evaluated(page, "studioReply").contains("已停止等待"));
            assertEquals(1, server.bodies.size());
            assertFalse(Studio.busy.get());
        }
    }

    /** What the last process left behind: a project in the middle of round 1, or only the wish to start one. */
    private static JSONObject interrupted(Context context, String url, int tries) throws Exception {
        JSONObject project = new JSONObject().put("title", "夜班车").put("material", "资料").put("size", 3).put("rounds", 1)
                .put("model", "m").put("url", url).put("events", new JSONArray()).put("news", new JSONArray())
                .put("interviews", new JSONArray());
        try (Store store = new Store(context)) { store.save(project, 0); }
        SimulationService.unfinished(context).edit().putInt("tries", tries).putString("input", new JSONObject()
                .put("action", "step").put("id", project.getLong("id")).put("title", "夜班车").put("url", url)
                .put("model", "m").toString()).commit();
        return project;
    }

    private static Notification notice(Context context) {
        return Shadows.shadowOf(context.getSystemService(NotificationManager.class)).getNotification(Notices.RESULT_ID);
    }

    private static String text(Notification notice) { return notice.extras.getString(Notification.EXTRA_TEXT); }

    @Test public void aJobEndedWithItsProcessGoesOn() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (FakeServer server = new FakeServer(new FakeServer.Reply(401, "")); Store store = new Store(context)) {
            long id = interrupted(context, server.url(), 2).getLong("id");
            SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
            // Android starts the service again without an intent. The local model needs no key.
            assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1));
            for (int i = 0; i < 100 && SimulationService.running(); i++) Thread.sleep(50);
            assertFalse(SimulationService.running());
            assertEquals(1, server.bodies.size());
            assertTrue(store.load(id).getJSONObject("lastError").getString("text").contains("401"));
            // The job has ended, so nothing is left to go on with.
            assertTrue(SimulationService.unfinished(context).getAll().isEmpty());
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 2));
            assertEquals(1, server.bodies.size());
        }
    }

    @Test public void whatIsNeededToGoOnIsKeptWithoutTheKey() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        try (FakeServer server = new FakeServer(new FakeServer.Reply(500, ""))) {
            SimulationService.Control control = new SimulationService.Control(context);
            assertTrue(control.start(new JSONObject().put("action", "create").put("title", "夜班车").put("material", "资料")
                    .put("size", 3).put("rounds", 1).put("model", "m").put("url", server.url())
                    .put("injection", "增加班次").toString(), "secret-key"));
            SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
            service.onStartCommand(new Intent(), 0, 1);
            control.pauseAfterRound(true);
            String kept = SimulationService.unfinished(context).getAll().toString();
            assertTrue(kept, kept.contains("夜班车") && kept.contains("roundPause=true"));
            assertFalse(kept, kept.contains("secret-key") || kept.contains("增加班次"));
            // Whoever pauses does not want it to start again by itself.
            control.pause();
            assertTrue(SimulationService.unfinished(context).getAll().isEmpty());
            for (int i = 0; i < 100 && SimulationService.running(); i++) Thread.sleep(50);
        }
    }

    @Test public void saysSoWhenItCannotGoOn() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Object[][] cases = {{"https://a.example/v1/chat/completions", 0, "密钥没有保存在本机"},
                {"http://127.0.0.1:1/v1/chat/completions", 3, "几次都没有进展"}};
        for (Object[] c : cases) {
            interrupted(context, (String) c[0], (int) c[1]);
            SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1));
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
            String text = text(notice(context));
            assertTrue(text, text.startsWith("《夜班车》被系统中断了") && text.contains((String) c[2]));
            assertFalse(SimulationService.running());
            assertFalse(Studio.busy.get());
            assertTrue(SimulationService.unfinished(context).getAll().isEmpty());
        }
    }

    @Test public void saysWhatIsLeftWhenThereIsNoProjectYet() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        SimulationService.unfinished(context).edit().putString("input", new JSONObject().put("action", "create")
                .put("title", "夜班车").put("material", "资料").put("url", "https://a.example/v1/chat/completions").toString()).commit();
        SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
        service.onStartCommand(null, 0, 1);
        String text = text(notice(context));
        assertTrue(text, text.startsWith("《夜班车》还没建好就被系统中断了。") && text.contains("「开始多角色推演」"));
        assertFalse(text, text.contains("保存了") || text.contains("「继续」"));
        assertTrue(SimulationService.unfinished(context).getAll().isEmpty());
    }

    @Test public void waitsForTheUserWhileTheAppDoesSomethingElse() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        interrupted(context, "http://127.0.0.1:1/v1/chat/completions", 0);
        SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
        Studio.busy.set(true);
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1));
            assertTrue(Studio.busy.get());
        } finally {
            Studio.busy.set(false);
        }
        assertFalse(SimulationService.running());
        assertEquals("接着跑", notice(context).actions[0].title.toString());
        assertTrue(text(notice(context)).contains("等它做完"));
        assertFalse(SimulationService.unfinished(context).getAll().isEmpty());
    }

    @Implements(Service.class) public static class Refused extends ShadowService {
        static String reason;

        @Implementation @Override protected void startForeground(int id, Notification notification) {
            throw new IllegalStateException(reason);
        }
    }

    @Config(sdk = 34, shadows = Refused.class)
    @Test public void offersAButtonWhenAndroidRefusesTheRestart() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        interrupted(context, "http://127.0.0.1:1/v1/chat/completions", 0);
        SimulationService service = Robolectric.buildService(SimulationService.class).create().get();
        Refused.reason = "not allowed from the background";
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1));
        Notification notice = notice(context);
        assertEquals("接着跑", notice.actions[0].title.toString());
        Intent again = Shadows.shadowOf(notice.actions[0].actionIntent).getSavedIntent();
        assertEquals("resume", again.getAction());
        // The button still has everything it needs.
        assertFalse(SimulationService.unfinished(context).getAll().isEmpty());

        // Only opening the app gives it more time today, so there is no button for that.
        Refused.reason = "Time limit already exhausted for foreground service type dataSync";
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 2));
        assertNull(notice(context).actions);
        assertTrue(text(notice(context)).contains("6 小时"));
    }

    private static String evaluated(WebView page, String wanted) throws InterruptedException {
        String script = null;
        for (int i = 0; i < 100; i++) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            script = Shadows.shadowOf(page).getLastEvaluatedJavascript();
            if (script != null && script.contains(wanted)) return script;
            Thread.sleep(50);
        }
        return String.valueOf(script);
    }

    @Test public void timeLimitStopsTheServiceAndSaysWhy() throws Exception {
        assertTrue(run(true).getString("error").contains("每天最多运行 6 小时"));
    }
}
