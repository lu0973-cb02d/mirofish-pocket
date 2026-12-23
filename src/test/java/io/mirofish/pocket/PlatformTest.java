package io.mirofish.pocket;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import java.time.Duration;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class PlatformTest {
    @Before public void startFresh() {
        Pocket.rebuilt = -Pocket.STEADY;
    }

    private static Vault.Keys memory() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey key = generator.generateKey();
        return new Vault.Keys() {
            @Override public SecretKey get() { return key; }
            @Override public void delete() {}
        };
    }

    @Test public void vaultKeepsKeysPerServer() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Vault vault = new Vault(context, memory());
        String url = "https://a.example/v1/chat/completions";
        assertTrue(vault.save(url, "key-a"));
        assertEquals("key-a", vault.load("https://A.example:443/other"));
        assertTrue(vault.has(url));
        for (String other : new String[]{"https://b.example/v1", "http://a.example/v1", "https://a.example:8443/v1", "junk"}) {
            assertEquals("", vault.load(other));
            assertFalse(vault.has(other));
        }
        String stored = (String) context.getSharedPreferences("vault", 0).getAll().get("https://a.example:443");
        assertFalse(stored.contains("key-a"));
        context.getSharedPreferences("vault", 0).edit().putString("https://b.example:443", stored).commit();
        assertEquals("", vault.load("https://b.example/v1"));
        vault.forget();
        assertEquals("", vault.load(url));
    }

    @Test public void vaultSurvivesABrokenKeystore() {
        Vault vault = new Vault(RuntimeEnvironment.getApplication(), new Vault.Keys() {
            @Override public SecretKey get() throws Exception { throw new java.security.KeyStoreException(); }
            @Override public void delete() throws Exception { throw new java.security.KeyStoreException(); }
        });
        assertFalse(vault.save("https://a.example", "k"));
        assertEquals("", vault.load("https://a.example"));
        vault.forget();
    }

    @Test public void notificationWording() throws Exception {
        assertEquals("《夜班车》推演完成", Notices.result(Notices.Stop.DONE, "夜班车", null));
        String long_ = new String(new char[200]).replace('\0', '错');
        assertEquals("《夜班车》已停下：" + long_.substring(0, 80), Notices.result(Notices.Stop.ERROR, "夜班车", long_));
        assertEquals("《夜班车》的角色和日程已生成，等你确认", Notices.result(Notices.Stop.REVIEW, "夜班车", null));
        assertEquals("系统时限到了，推演已暂停。打开 App 点「继续」即可接着跑", Notices.result(Notices.Stop.SYSTEM, "夜班车", null));
        assertNull(Notices.result(Notices.Stop.USER, "夜班车", null));
        assertNull(Notices.result(Notices.Stop.ROUND, "夜班车", null));
        JSONObject project = new JSONObject().put("size", 2).put("rounds", 2).put("events", new JSONArray());
        assertEquals("正在准备角色和资料", Notices.stage(project));
        project.put("events", new JSONArray("[1,2,3]"));
        assertEquals("第 2/2 轮", Notices.stage(project));
        project.put("events", new JSONArray("[1,2,3,4]"));
        assertEquals("正在撰写报告", Notices.stage(project));
    }

    @Test public void resultsAreOnlyPostedInTheBackground() {
        Context context = RuntimeEnvironment.getApplication();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        Pocket.foreground = true;
        Notices.post(context, Notices.Stop.DONE, "t", null, null);
        assertEquals(0, Shadows.shadowOf(manager).getAllNotifications().size());
        Pocket.foreground = false;
        Notices.post(context, Notices.Stop.DONE, "t", null, null);
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
    }

    private static WebView page(View view) {
        if (view instanceof WebView) return (WebView) view;
        for (int i = 0; view instanceof ViewGroup && i < ((ViewGroup) view).getChildCount(); i++) {
            WebView found = page(((ViewGroup) view).getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static void lose(Pocket app) {
        WebView page = page(app.getWindow().getDecorView());
        assertTrue(Shadows.shadowOf(page).getWebViewClient().onRenderProcessGone(page, null));
        assertNull(page(app.getWindow().getDecorView()));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void aFileChosenWhileThePageWasLostReachesTheNextOne() throws Exception {
        ActivityController<Pocket> controller = Robolectric.buildActivity(Pocket.class).setup();
        Pocket first = controller.get();
        Uri file = Uri.parse("content://files/1");
        Shadows.shadowOf(first.getContentResolver()).registerInputStream(file,
                new java.io.ByteArrayInputStream("新的资料".getBytes("UTF-8")));
        controller.pause();
        lose(first);
        first.onActivityResult(Documents.READ, Activity.RESULT_OK, new Intent().setData(file));
        for (Thread thread : Thread.getAllStackTraces().keySet()) if (thread.getName().equals("pocket-files")) thread.join();
        controller.resume();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        WebView page = page(controller.get().getWindow().getDecorView());
        assertNotSame(first, controller.get());
        assertNull(Shadows.shadowOf(page).getLastEvaluatedJavascript());
        Shadows.shadowOf(page).getWebViewClient().onPageFinished(page, "");
        assertEquals("window.documentReply(\"新的资料\",\"已导入 1 份资料\")", Shadows.shadowOf(page).getLastEvaluatedJavascript());
        Pocket.foreground = false;
    }

    @Test public void aLostPageIsBuiltAgain() {
        ActivityController<Pocket> controller = Robolectric.buildActivity(Pocket.class).setup();
        Pocket first = controller.get();
        lose(first);
        Pocket second = controller.get();
        assertNotSame(first, second);
        assertNotNull(page(second.getWindow().getDecorView()));

        // Out of sight there is nothing to show yet, and memory is what was short.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11));
        controller.pause();
        lose(second);
        assertSame(second, controller.get());
        controller.resume();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNotSame(second, controller.get());

        // A page that cannot even start is not started for ever.
        Pocket third = controller.get();
        lose(third);
        assertSame(third, controller.get());
        assertTrue(third.isFinishing());
        Pocket.foreground = false;
    }

    @Test public void fileNamesAreCleaned() {
        assertEquals("abc.md", Documents.fileName("../a/b:c?.md"));
        assertEquals("MiroFish.txt", Documents.fileName(" \n "));
        String name = Documents.fileName(new String(new char[300]).replace('\0', 'x') + ".json");
        assertEquals(100, name.length());
        assertTrue(name.endsWith(".json"));
    }
}
