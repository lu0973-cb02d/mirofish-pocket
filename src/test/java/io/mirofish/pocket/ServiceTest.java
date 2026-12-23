package io.mirofish.pocket;

import static org.junit.Assert.*;

import android.app.Activity;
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
