package io.mirofish.pocket;

import static org.junit.Assert.*;

import android.app.NotificationManager;
import android.content.Context;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class PlatformTest {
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
        Notices.post(context, Notices.Stop.DONE, "t", null);
        assertEquals(0, Shadows.shadowOf(manager).getAllNotifications().size());
        Pocket.foreground = false;
        Notices.post(context, Notices.Stop.DONE, "t", null);
        assertEquals(1, Shadows.shadowOf(manager).getAllNotifications().size());
    }

    @Test public void fileNamesAreCleaned() {
        assertEquals("abc.md", Documents.fileName("../a/b:c?.md"));
        assertEquals("MiroFish.txt", Documents.fileName(" \n "));
        String name = Documents.fileName(new String(new char[300]).replace('\0', 'x') + ".json");
        assertEquals(100, name.length());
        assertTrue(name.endsWith(".json"));
    }
}
