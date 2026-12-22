package io.mirofish.pocket;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class PocketSmoke extends Instrumentation {
    private WebView page;

    private Bundle options;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        options = args;
        start();
    }

    private WebView find(View view) {
        if (view instanceof WebView) return (WebView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView child = find(group.getChildAt(i));
                if (child != null) return child;
            }
        }
        return null;
    }

    private void await(String expression) throws Exception {
        for (int i = 0; i < 100; i++) {
            ArrayBlockingQueue<String> result = new ArrayBlockingQueue<>(1);
            runOnMainSync(() -> page.evaluateJavascript(expression, result::offer));
            if ("true".equals(result.poll(5, TimeUnit.SECONDS))) return;
            Thread.sleep(250);
        }
        throw new AssertionError(expression);
    }

    // DOM layout alone cannot detect a blank composited WebView.
    private int visibleButtonPixels() throws Exception {
        android.app.UiAutomation automation = getUiAutomation();
        for (int attempt = 0; attempt < 20; attempt++) {
            Thread.sleep(500);
            Bitmap shot = automation.takeScreenshot();
            if (shot == null) continue;
            Bitmap frame = shot.copy(Bitmap.Config.ARGB_8888, false);
            shot.recycle();
            int count = 0;
            for (int y = 0; y < frame.getHeight(); y += 4) {
                for (int x = 0; x < frame.getWidth(); x += 4) {
                    int pixel = frame.getPixel(x, y);
                    if (Math.abs(Color.red(pixel) - 17) < 8
                            && Math.abs(Color.green(pixel) - 97) < 8
                            && Math.abs(Color.blue(pixel) - 79) < 8) count++;
                }
            }
            if (attempt == 19 && count < 500
                    && "true".equals(options.getString("diagnostics"))) {
                // Only the default sample page on a disposable CI device, before input.
                java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
                Bitmap.createScaledBitmap(frame, 180, 400, true).compress(Bitmap.CompressFormat.PNG, 100, data);
                throw new AssertionError("Missing buttons, screenshot=" + android.util.Base64.encodeToString(
                        data.toByteArray(), android.util.Base64.NO_WRAP));
            }
            frame.recycle();
            if (count >= 500) return count;
        }
        throw new AssertionError("No visible Pocket buttons in screen capture");
    }

    private void checkDocuments() throws Exception {
        String text = "夜间公交";
        if (!text.equals(Documents.decode(getTargetContext(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8))))
            throw new AssertionError("UTF-8 import");
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(getTargetContext());
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        try (com.tom_roush.pdfbox.pdmodel.PDDocument doc = new com.tom_roush.pdfbox.pdmodel.PDDocument()) {
            com.tom_roush.pdfbox.pdmodel.PDPage sheet = new com.tom_roush.pdfbox.pdmodel.PDPage();
            doc.addPage(sheet);
            try (com.tom_roush.pdfbox.pdmodel.PDPageContentStream out =
                         new com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, sheet)) {
                out.beginText();
                out.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12);
                out.newLineAtOffset(40, 500);
                out.showText("Night bus");
                out.endText();
            }
            doc.save(data);
        }
        if (!Documents.decode(getTargetContext(), data.toByteArray()).contains("Night bus"))
            throw new AssertionError("PDF text import");
    }

    private void checkLongMemory() throws Exception {
        org.json.JSONArray actors = new org.json.JSONArray(), events = new org.json.JSONArray();
        org.json.JSONObject project = new org.json.JSONObject().put("title", "社区")
                .put("actors", actors).put("events", events).put("news", new org.json.JSONArray());
        for (int i = 0; i < 8; i++)
            actors.put(new org.json.JSONObject().put("name", "person" + i).put("goal", "goal"));
        for (int i = 0; i < 80; i++)
            events.put(new org.json.JSONObject().put("actor", i % 8).put("round", 1 + i / 8)
                    .put("reply", 0).put("forum", "forum").put("action", "action")
                    .put("memory", i == 0 ? "夜班公交" : i % 8 == 0 ? "日常" : "其他角色的备忘"));
        org.json.JSONObject data = new Social(project, 0).context(project, "夜班公交");
        org.json.JSONArray notes = data.getJSONArray("个人记忆");
        if (notes.length() != 3 || notes.getJSONObject(0).getInt("编号") != 1
                || notes.getJSONObject(2).getInt("编号") != 73 || data.toString().contains("其他角色的备忘")
                || data.getJSONArray("公开记录").length() != 16)
            throw new AssertionError("Long memory recall");
        org.json.JSONObject publicData = new Social(project, -1).context(project);
        if (publicData.has("个人记忆") || publicData.getJSONArray("公开记录").length() != 80)
            throw new AssertionError("Analyst archive");
    }

    @Override public void onStart() {
        Bundle output = new Bundle();
        try {
            Intent launch = new Intent(getTargetContext(), Pocket.class);
            Activity activity = startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            runOnMainSync(() -> page = find(activity.getWindow().getDecorView()));
            await("document.getElementById('launch') && document.getElementById('launch').offsetWidth > 0 && typeof window.PocketModel === 'object'");
            int visible = visibleButtonPixels();
            checkDocuments();
            checkLongMemory();
            await("document.getElementById('base').value = 'https://127.0.0.1:1', true");
            for (int orientation : new int[]{ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}) {
                runOnMainSync(() -> activity.setRequestedOrientation(orientation));
                String compare = orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ? ">" : "<";
                await("innerWidth " + compare + " innerHeight && document.getElementById('base').value === 'https://127.0.0.1:1'");
            }
            await("(() => { const el = id => document.getElementById(id);"
                    + "el('model').value='test'; el('key').value='temporary';"
                    + "window.confirm=()=>true; el('quick').click(); el('start').click(); return true })()");
            await("document.getElementById('progress').textContent.includes('调用失败')"
                    + " && !document.getElementById('start').disabled");
            // Only this instrumentation process trusts the ephemeral fixture certificate.
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null);
            byte[] pem = android.util.Base64.decode(options.getString("cert"), android.util.Base64.DEFAULT);
            store.setCertificateEntry("fixture", CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(pem)));
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext tls = SSLContext.getInstance("TLS");
            tls.init(null, trust.getTrustManagers(), null);
            HttpsURLConnection.setDefaultSSLSocketFactory(tls.getSocketFactory());
            int port = Integer.parseInt(options.getString("port"));
            await("document.getElementById('base').value='https://127.0.0.1:" + port
                    + "', document.getElementById('start').click(), true");
            await("document.getElementById('stream').textContent.includes('reply5')"
                    + " && document.getElementById('progress').textContent==='已完成'");
            await("document.getElementById('start').click(), true");
            await("document.getElementById('progress').textContent.includes('429')"
                    + " && document.getElementById('stream').textContent.includes('reply5')");
            await("document.getElementById('question').value='why?', document.getElementById('send').click(), true");
            await("document.getElementById('stream').textContent.includes('reply7')");
            await("el('deep').click(), el('tools').value='1', el('launch').click(), el('earlyPause').click(), true");
            await("!el('workspace').hidden && !el('resume').disabled && !el('continuation').hidden");
            await("el('entityType').value='交通', el('entityType').onchange(), el('entityName').options.length===2");
            await("el('graph').querySelector('textarea').value='保障通勤', el('graph').querySelector('.saveProfile').click(), true");
            await("el('graph').textContent.includes('手动设定 · 保障通勤') && !el('resume').disabled");
            await("el('resume').click(), true");
            await("el('notice').textContent.includes('429') && !el('resume').disabled && !el('continuation').hidden");
            await("el('back').click(), true");
            await("el('library').querySelector('button') !== null");
            await("el('library').querySelector('button').click(), true");
            await("!el('workspace').hidden && el('graph').querySelectorAll('circle').length===3");
            await("el('graph').textContent.includes('前 3 个不同角色') && el('graph').textContent.includes('暂无明确')");
            await("el('facts').textContent.includes('社区拟试行夜间公交') && !el('facts').textContent.includes('河道')");
            await("el('news').value='增加班次', el('resume').click(), true");
            if (!SimulationService.running()) throw new AssertionError("Service did not start");
            if (!activity.moveTaskToBack(true)) throw new AssertionError("Could not background task");
            for (int i = 0; i < 120 && SimulationService.running(); i++) Thread.sleep(250);
            if (SimulationService.running() || activity.hasWindowFocus())
                throw new AssertionError("Background execution");
            try (android.os.ParcelFileDescriptor fd = getUiAutomation().executeShellCommand(
                    "am start -W -f 0x30000000 -n io.mirofish.pocket/.Pocket");
                 java.io.InputStream stream = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                while (stream.read() != -1) { /* wait for foreground */ }
            }
            await("el('outline').textContent.includes('记录「居民」') && el('outline').textContent.includes('图谱「乘客」')");
            await("el('result').textContent.includes('native-report-24') && !el('interview').disabled");
            await("el('events').children.length===9 && el('source').textContent.includes('增加班次')");
            await("el('result').textContent.includes('高度重复') && el('result').textContent.includes('未找到对应记录')"
                    + " && !el('result').textContent.includes('#999') && el('result').textContent.includes('非模型引用')");
            await("el('outline').querySelector('.references button').click(), !el('feed').hidden && el('record-1').classList.contains('selected-record')");
            await("el('person').value='1', el('query').value='private1', el('interview').click(), true");
            await("el('talks').textContent.includes('actor-answer') && !el('remove').disabled");
            await("el('talks').textContent.includes('#2、#5、#8') && el('connections').textContent.includes('暂无生效')");
            await("el('historyAt').value='2', el('historyAt').onchange(), el('connections').textContent.includes('乘客 → 静音 → 居民')"
                    + " && el('connections').textContent.includes('居民 → 关注 → 运营方')");
            await("el('forkAt').value='1', el('forkTotal').value='5', el('fork').click(), true");
            await("el('events').children.length===3 && !el('resume').disabled && !el('continuation').hidden"
                    + " && !el('source').textContent.includes('增加班次') && el('talks').children.length===0"
                    + " && !el('result').textContent.includes('native-report-24') && el('historyAt').options.length===2");
            await("el('remove').click(), true");
            await("!el('projects').hidden && el('library').querySelectorAll('button').length===1");
            await("el('library').querySelector('button').click(), true");
            await("el('events').children.length===9 && el('result').textContent.includes('native-report-24')");
            await("el('remove').click(), true");
            await("!el('projects').hidden && el('library').textContent.includes('还没有项目')");
            await("document.querySelector('[data-tab=home]').click(), el('channels').value='2', el('tools').value='0', el('channels').onchange(), true");
            await("el('cost').textContent.includes('23 次')");
            await("el('launch').click(), true");
            await("el('notice').textContent.includes('429') && el('stage').textContent.includes('短动态已保存') && !el('resume').disabled");
            await("el('back').click(), true");
            await("el('library').querySelector('button') !== null");
            await("el('library').querySelector('button').click(), true");
            await("!el('workspace').hidden && el('stage').textContent.includes('短动态已保存') && el('news').hidden");
            await("el('resume').click(), true");
            await("el('result').textContent.includes('split-49') && !el('remove').disabled && el('events').children.length===9");
            await("el('remove').click(), true");
            await("!el('projects').hidden && el('library').textContent.includes('还没有项目')");
            await("document.querySelector('[data-tab=home]').click(), el('channels').value='3', el('tools').value='2',"
                    + "el('review').value='1', el('forumMinutes').value='180', el('schema').value='1', el('material').value='夜班车'+'甲'.repeat(4010)+'社区开通夜间公交',"
                    + "el('channels').onchange(), el('cost').textContent.includes('42 次')");
            await("el('launch').click(), true");
            await("!el('workspace').hidden && !el('resume').disabled && !el('continuation').hidden"
                    + " && el('graph').textContent.includes('样例小传') && el('events').children.length===0");
            await("el('resume').click(), true");
            await("el('result').textContent.includes('advanced-69') && !el('remove').disabled");
            await("el('events').children.length===6 && el('events').textContent.includes('搜索帖子')"
                    + " && el('facts').textContent.includes('社区开通夜间公交') && !el('facts').textContent.includes('机场')"
                    + " && el('ontology').textContent.includes('夜班车') && !el('ontology').textContent.includes('虚构别称')"
                    + " && el('agentLog').textContent.includes('受访者回答')");
            await("el('person').value='-3', el('person').onchange(), el('subset').querySelectorAll('input')[0].checked=true,"
                    + "el('subset').querySelectorAll('input')[1].checked=true, el('query').value='为什么', el('optimize').click(), true");
            await("el('query').value==='可以举例说明吗' && !el('interview').disabled");
            await("el('interview').click(), true");
            await("el('talks').textContent.includes('batch-72') && !el('deleteReport').disabled");
            await("el('person').value='-1', el('person').onchange(), el('assist').value='1', el('query').value='再查', el('interview').click(), true");
            await("el('talks').textContent.includes('查证完成') && el('talks').textContent.includes('分析师补查 · 2') && !el('deleteReport').disabled");
            await("el('deleteReport').click(), true");
            await("el('talks').textContent.includes('batch-71') && !el('talks').textContent.includes('查证完成') && el('events').children.length===6 && !el('continuation').hidden"
                    + " && el('deleteReport').hidden && !el('remove').disabled");
            await("el('remove').click(), true");
            await("!el('projects').hidden && el('library').textContent.includes('还没有项目')");
            output.putString("stream", "Pocket smoke passed, button samples=" + visible);
            finish(Activity.RESULT_OK, output);
        } catch (Throwable t) {
            output.putString("stream", android.util.Log.getStackTraceString(t));
            finish(Activity.RESULT_CANCELED, output);
        }
    }
}
