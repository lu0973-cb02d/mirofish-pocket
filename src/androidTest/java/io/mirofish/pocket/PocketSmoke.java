package io.mirofish.pocket;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

public class PocketSmoke extends Instrumentation {
    private WebView page;
    private Activity activity;
    private String base;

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

    String eval(String expression) throws Exception {
        ArrayBlockingQueue<String> result = new ArrayBlockingQueue<>(1);
        runOnMainSync(() -> page.evaluateJavascript(expression, result::offer));
        return result.poll(5, TimeUnit.SECONDS);
    }

    private void await(String expression) throws Exception {
        await(expression, 30);
    }

    private void await(String expression, int seconds) throws Exception {
        long end = System.nanoTime() + seconds * 1000000000L;
        do {
            if ("true".equals(eval(expression))) return;
            Thread.sleep(250);
        } while (System.nanoTime() < end);
        throw new AssertionError("Timed out: " + expression);
    }

    void launch() throws Exception {
        Intent launch = new Intent(getTargetContext(), Pocket.class);
        activity = startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(() -> page = find(activity.getWindow().getDecorView()));
    }

    /** Starts the app and adds the two helpers the steps use: confirm everything, and type into a field. */
    private void open() throws Exception {
        launch();
        await("document.getElementById('launch') && document.getElementById('launch').offsetWidth > 0");
        ready();
    }

    private void ready() throws Exception {
        // The buttons do nothing before the last script has run. A new WebView starts with an empty document that is
        // complete as well, so the page itself has to be there.
        await("document.getElementById('launch') && typeof window.PocketModel === 'object' && document.readyState === 'complete'");
        await("window.asked = [], window.confirm = text => { asked.push(text); return true },"
                + "window.type = (id, value) => { el(id).value = value;"
                + "for (const name of ['input', 'change']) el(id).dispatchEvent(new Event(name, {bubbles: true})) }, true");
    }

    private void connect(String address) throws Exception {
        await("type('base','" + address + "'), type('model','test'), type('key','" + options.getString("key") + "'), true");
    }

    boolean serviceRunning() { return SimulationService.running(); }

    void rotate(boolean landscape) {
        runOnMainSync(() -> activity.setRequestedOrientation(landscape
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
    }

    /** The job has to finish while the app is out of sight. */
    void finishInBackground() throws Exception {
        if (!activity.moveTaskToBack(true)) throw new AssertionError("Could not background task");
        for (int i = 0; i < 240 && serviceRunning(); i++) Thread.sleep(250);
        if (serviceRunning() || activity.hasWindowFocus()) throw new AssertionError("Background execution");
        try (android.os.ParcelFileDescriptor fd = getUiAutomation().executeShellCommand(
                "am start -W -f 0x30000000 -n io.mirofish.pocket/.Pocket");
             java.io.InputStream stream = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) {
            while (stream.read() != -1) { /* wait for foreground */ }
        }
    }

    /** A project as version 1 of the database kept it: one table, everything in one text. */
    private void seedOldDatabase() throws Exception {
        org.json.JSONArray actors = new org.json.JSONArray(), events = new org.json.JSONArray();
        for (int i = 0; i < 3; i++) {
            actors.put(new org.json.JSONObject().put("name", "旧角色" + i).put("goal", "旧目标").put("kind", "角色")
                    .put("target", "").put("relation", "").put("source", ""));
            events.put(new org.json.JSONObject().put("actor", i).put("round", 1).put("type", "post").put("ref", 0)
                    .put("reply", 0).put("vote", 0).put("action", "旧动态" + i).put("forum", "旧帖子").put("memory", "旧备忘"));
        }
        org.json.JSONObject project = new org.json.JSONObject().put("title", "旧版项目").put("material", "旧版资料")
                .put("size", 3).put("rounds", 1).put("model", "test").put("url", "https://127.0.0.1:1/v1/chat/completions")
                .put("actors", actors).put("events", events).put("graph", new org.json.JSONArray())
                .put("news", new org.json.JSONArray()).put("interviews", new org.json.JSONArray());
        try (SQLiteDatabase db = getTargetContext().openOrCreateDatabase("studio.db", Context.MODE_PRIVATE, null)) {
            db.execSQL("CREATE TABLE projects(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, data TEXT)");
            db.execSQL("INSERT INTO projects(title,data) VALUES(?,?)", new Object[]{"旧版项目", project.toString()});
            db.setVersion(1);
        }
    }

    private int savedKeys() {
        return getTargetContext().getSharedPreferences("vault", Context.MODE_PRIVATE).getAll().size();
    }

    /** Databases, preferences and WebView storage: none may hold the key as text. */
    private void noPlainKey(File file) throws Exception {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) noPlainKey(child);
        if (!file.isFile()) return;
        String bytes = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        for (java.nio.charset.Charset charset : new java.nio.charset.Charset[]{StandardCharsets.UTF_8, StandardCharsets.UTF_16LE})
            if (bytes.contains(new String(options.getString("key").getBytes(charset), StandardCharsets.ISO_8859_1)))
                throw new AssertionError("Plain key in " + file);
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

    private static final String STOPPED = "el('lastError').textContent.includes('HTTP 503')"
            + " && el('lastError').textContent.includes('已自动重试 3 次') && el('stage').textContent.includes('出错后已停下')"
            + " && el('news').hidden && !el('pauses').offsetParent && !el('resume').disabled";
    private static final String EMPTY_LIBRARY = "!el('projects').hidden && el('library').textContent.includes('还没有项目')";
    private static final String DEFAULT_MATERIAL = "type('material', el('material').defaultValue), ";

    private void openFirstProject(String listed) throws Exception {
        await("el('back').click(), true");
        await("el('library').querySelector('button') && el('library').textContent.includes('" + listed + "')");
        await("el('library').querySelector('button').click(), true");
    }

    private void removeProject() throws Exception {
        await("el('remove').click(), true");
        await(EMPTY_LIBRARY);
    }

    private void newProject(String title, int channels, int tools) throws Exception {
        await("document.querySelector('[data-tab=home]').click(), el('deep').click(), type('subject','" + title + "'),"
                + "type('size','3'), type('count','3'), type('channels','" + channels + "'), type('tools','" + tools + "'),"
                + "type('review','0'), type('schema','0'), true");
    }

    private void checkOldDatabase() throws Exception {
        await("document.querySelector('[data-tab=projects]').click(), true");
        await("el('library').textContent.includes('旧版项目') && el('library').textContent.includes('已暂停 · 1/1 轮')");
        await("el('library').querySelector('button').click(), true");
        await("!el('workspace').hidden && el('events').children.length===3 && el('events').textContent.includes('旧动态2')"
                + " && el('graph').textContent.includes('旧角色1')");
        removeProject();
        await("document.querySelector('[data-tab=home]').click(), true");
    }

    private void checkConnection() throws Exception {
        connect("https://127.0.0.1:1");
        for (boolean landscape : new boolean[]{true, false}) {
            rotate(landscape);
            await("innerWidth " + (landscape ? ">" : "<") + " innerHeight && el('base').value === 'https://127.0.0.1:1'");
        }
        await("el('quick').click(), el('start').click(), true");
        await("el('progress').textContent.includes('调用失败') && !el('start').disabled");
        connect(base);
        await("document.querySelector('[data-tab=settings]').click(), el('probe').click(), true");
        await("el('checkResult').textContent.includes('证书不受信任') && el('trust').offsetParent"
                + " && el('fingerprint').textContent==='" + options.getString("fingerprint") + "'");
        await("!PocketModel.trust('00:11') && !PocketModel.trust('')");
        await("el('trust').click(), true");
        await("el('checkResult').textContent.includes('连接正常') && !el('trust').offsetParent");
        await("type('model','redirect'), el('probe').click(), true");
        await("el('checkResult').textContent.includes('HTTP 302')");
        await("type('model','test'), true");
        await("el('listModels').click(), true");
        await("!el('modelChoice').hidden && el('modelPick').options.length===3");
        await("type('modelPick','test2'), el('model').value==='test2'");
        await("type('model','test'), document.querySelector('[data-tab=home]').click(), true");
    }

    private void checkQuick() throws Exception {
        await("el('start').click(), true");
        await("el('stream').textContent.includes('quick-总结') && el('progress').textContent==='已完成'");
        await("type('material','拒绝这份资料'), el('start').click(), true");
        await("el('progress').textContent.includes('HTTP 400') && el('progress').textContent.includes('已保留上次结果')"
                + " && el('stream').textContent.includes('quick-总结') && !el('send').disabled");
        await("type('question','why?'), el('send').click(), true");
        await("el('stream').textContent.includes('quick-answer') && !el('forget').disabled");
        await("el('forget').click(), el('stream').textContent===''");
    }

    /** Failure and resume, pause after a round, background run, report, interview and branches. */
    private void checkMainProject() throws Exception {
        newProject("主线", 1, 1);
        await(DEFAULT_MATERIAL + "el('launch').click(), el('earlyPause').click(), true");
        await("!el('workspace').hidden && !el('resume').disabled && !el('continuation').hidden"
                + " && el('stage').textContent.includes('已保存进度')");
        await("el('entityType').value='交通', el('entityType').onchange(), el('entityName').options.length===2");
        await("el('graph').querySelector('textarea').value='保障通勤', el('graph').querySelector('.saveProfile').click(), true");
        await("el('graph').textContent.includes('手动设定 · 保障通勤') && !el('resume').disabled");
        await("el('resume').click(), true");
        await(STOPPED);
        openFirstProject("出错停下");
        await("!el('workspace').hidden && el('graph').querySelectorAll('circle').length===3");
        await("el('graph').textContent.includes('前 3 个不同角色') && el('graph').textContent.includes('暂无明确')");
        await("el('facts').textContent.includes('社区拟试行夜间公交') && !el('facts').textContent.includes('河道')");
        await(STOPPED);
        await("el('resume').click(), el('roundPause').click(), true");
        await("el('roundPause').textContent==='取消本轮后暂停'");
        await("el('stage').textContent.includes('本轮结束后已暂停') && el('events').children.length===3"
                + " && el('lastError').hidden && !el('news').hidden && !el('resume').disabled");
        await("el('news').value='增加班次', el('resume').click(), true");
        if (!serviceRunning()) throw new AssertionError("Service did not start");
        finishInBackground();
        await("el('outline').textContent.includes('记录「居民」') && el('outline').textContent.includes('图谱「乘客」')");
        await("el('result').textContent.includes('native-report') && !el('interview').disabled");
        await("el('events').children.length===9 && el('source').textContent.includes('增加班次')");
        await("el('result').textContent.includes('高度重复') && el('result').textContent.includes('未找到对应记录')"
                + " && !el('result').textContent.includes('#999') && el('result').textContent.includes('非模型引用')");
        await("el('outline').querySelector('.references button').click(), !el('feed').hidden && el('record-1').classList.contains('selected-record')");
        await("el('person').value='1', el('query').value='private1', el('interview').click(), true");
        await("el('talks').textContent.includes('actor-answer') && !el('remove').disabled");
        await("el('talks').textContent.includes('#2、#5、#8') && el('connections').textContent.includes('暂无生效')");
        await("el('historyAt').value='2', el('historyAt').onchange(), el('connections').textContent.includes('乘客 → 静音 → 居民')"
                + " && el('connections').textContent.includes('居民 → 关注 → 运营方')");
        // The system file picker would leave the app, so only what is handed to it is checked.
        await("window.PocketFiles = {saveAs: (name, mime, text) => { window[mime === 'application/json' ? 'config' : 'markdown'] = text }},"
                + "el('export').click(), el('configExport').click(), true");
        await("markdown.includes('## 行动记录') && markdown.includes('增加班次') && JSON.parse(config).actors.length===3"
                + " && el('source').textContent.includes(JSON.parse(config).material)"
                + " && !(markdown + config).includes('" + options.getString("key") + "') && !config.includes('127.0.0.1')");
        await("el('forkAt').value='1', el('forkTotal').value='5', el('fork').click(), true");
        await("el('events').children.length===3 && !el('resume').disabled && !el('continuation').hidden"
                + " && !el('source').textContent.includes('增加班次') && el('talks').children.length===0"
                + " && !el('result').textContent.includes('native-report') && el('historyAt').options.length===2");
        await("el('remove').click(), true");
        await("!el('projects').hidden && el('library').querySelectorAll('button').length===1");
        await("el('library').querySelector('button').click(), true");
        await("el('events').children.length===9 && el('result').textContent.includes('native-report')");
        removeProject();
    }

    /** One request per network, repaired answers, and another model after a failure. */
    private void checkTwoNetworks() throws Exception {
        newProject("双平台", 2, 0);
        await("el('cost').textContent.includes('23 次')");
        await("el('launch').click(), true");
        await("!el('workspace').hidden && " + STOPPED);
        openFirstProject("出错停下");
        await("!el('workspace').hidden && " + STOPPED);
        await("asked.length = 0, type('model','test2'), el('resume').click(), true");
        await("asked.some(text => text.includes('之前用的是 test，现在是 test2'))");
        await("el('result').textContent.includes('split-运营方') && !el('remove').disabled && el('events').children.length===9", 60);
        await("['引用了看不到的记录 #999', '动态过长，已截短', '已自动修正'].every(text => el('events').textContent.includes(text))"
                + " && el('result').textContent.includes('经过自动修正') && el('source').textContent.includes('test2')");
        removeProject();
        await("type('model','test'), true");
    }

    private void checkAdvanced() throws Exception {
        newProject("高级", 3, 2);
        await("type('review','1'), type('forumMinutes','180'), type('schema','1'),"
                + "type('material','夜班车'+'甲'.repeat(4010)+'社区开通夜间公交'), el('cost').textContent.includes('42 次')");
        await("el('launch').click(), true");
        await("!el('workspace').hidden && !el('resume').disabled && !el('continuation').hidden"
                + " && el('stage').textContent.includes('确认后点继续')"
                + " && el('graph').textContent.includes('样例小传') && el('events').children.length===0", 60);
        await("el('resume').click(), true");
        await("el('result').textContent.includes('advanced-运营方') && !el('remove').disabled", 60);
        await("el('events').children.length===6 && el('events').textContent.includes('搜索帖子')"
                + " && el('facts').textContent.includes('社区开通夜间公交') && !el('facts').textContent.includes('机场')"
                + " && el('ontology').textContent.includes('夜班车') && !el('ontology').textContent.includes('虚构别称')"
                + " && el('agentLog').textContent.includes('受访者回答')");
        await("el('person').value='-3', el('person').onchange(), el('subset').querySelectorAll('input')[0].checked=true,"
                + "el('subset').querySelectorAll('input')[1].checked=true, el('query').value='为什么', el('optimize').click(), true");
        await("el('query').value==='可以举例说明吗' && !el('interview').disabled");
        await("el('interview').click(), true");
        await("el('talks').textContent.includes('batch-居民') && !el('deleteReport').disabled");
        await("el('person').value='-1', el('person').onchange(), el('assist').value='1', el('query').value='再查', el('interview').click(), true");
        await("el('talks').textContent.includes('查证完成') && el('talks').textContent.includes('分析师补查 · 2') && !el('deleteReport').disabled");
        await("el('deleteReport').click(), true");
        await("el('talks').textContent.includes('batch-乘客') && !el('talks').textContent.includes('查证完成') && el('events').children.length===6"
                + " && !el('continuation').hidden && el('deleteReport').hidden && !el('remove').disabled");
        removeProject();
    }

    /** Ends while round 2 is waiting for the model; finishing the instrumentation kills the process. */
    private void leaveRunning(String title) throws Exception {
        connect(base);
        newProject(title, 1, 0);
        await(DEFAULT_MATERIAL + "el('remember').checked || el('remember').click(), true");
        long written = System.nanoTime();
        await("el('launch').click(), true");
        await("el('stage').textContent.includes('第 2/3 轮') && el('stage').textContent.includes('同时请求 3 个')"
                + " && el('events').children.length===3");
        if (savedKeys() != 1) throw new AssertionError("Key was not saved");
        // WebView writes localStorage a few seconds late.
        Thread.sleep(Math.max(0, 8000 - (System.nanoTime() - written) / 1000000));
        noPlainKey(getTargetContext().getDataDir());
    }

    /** The system may end the page's own process at any time. Neither the app nor its job may go with it. */
    private void losePage() throws Exception {
        if (Build.VERSION.SDK_INT < 29) return;
        ActivityMonitor next = addMonitor(Pocket.class.getName(), null, false);
        runOnMainSync(() -> {
            if (!page.getWebViewRenderProcess().terminate()) throw new AssertionError("The page is still there");
        });
        activity = next.waitForActivityWithTimeout(20000);
        removeMonitor(next);
        if (activity == null) throw new AssertionError("The page did not come back");
        runOnMainSync(() -> page = find(activity.getWindow().getDecorView()));
        ready();
    }

    private void resumeAfterRestart() throws Exception {
        await("el('key').value==='" + options.getString("key") + "' && el('remember').checked && el('model').value==='test'");
        await("document.querySelector('[data-tab=projects]').click(), true");
        await("el('library').textContent.includes('重启续跑') && el('library').textContent.includes('已暂停 · 1/3 轮')");
        await("el('library').querySelector('button').click(), true");
        await("!el('workspace').hidden && el('events').children.length===3 && !el('resume').disabled");
        await("type('query','还没问出口'), true");
        Thread.sleep(500);
        await("el('resume').click(), true");
        losePage();
        await("el('result').textContent.includes('restart-运营方') && el('events').children.length===9 && !el('remove').disabled"
                + " && el('query').value==='还没问出口'", 60);
        // Unchecking deletes what was saved, and a key typed afterwards stays in memory only.
        await("el('remember').click(), type('key','" + options.getString("key") + "'), !el('remember').checked");
        if (savedKeys() != 0) throw new AssertionError("Key was not deleted");
        Thread.sleep(8000);
    }

    private void checkForgotten() throws Exception {
        await("el('base').value.includes('127.0.0.1') && el('key').value==='' && !el('remember').checked");
        await("document.querySelector('[data-tab=projects]').click(), true");
        await("el('library').textContent.includes('重启续跑') && el('library').textContent.includes('已完成 · 3/3 轮')");
        if (savedKeys() != 0) throw new AssertionError("Unchecked key was saved");
        noPlainKey(getTargetContext().getDataDir());
    }

    /** By now the job has been ended by the system, started again and finished without the app being opened. */
    private void checkRevived() throws Exception {
        await("document.querySelector('[data-tab=projects]').click(), true");
        await("el('library').textContent.includes('自动续跑') && !el('library').textContent.includes('已暂停')");
        await("el('library').querySelector('button').click(), true");
        await("el('result').textContent.includes('restart-运营方') && el('events').children.length===9 && !el('remove').disabled");
        if (!SimulationService.unfinished(getTargetContext()).getAll().isEmpty()) throw new AssertionError("Still marked as unfinished");
    }

    String run(String phase) throws Exception {
        // The process under test retries quickly; the counts stay those of a release build.
        ModelCall.delays = new long[]{200, 200, 200};
        base = "https://127.0.0.1:" + options.getString("port");
        if (phase.equals("main")) seedOldDatabase();
        open();
        switch (phase) {
            case "main": {
                int visible = visibleButtonPixels();
                checkDocuments();
                checkLongMemory();
                checkOldDatabase();
                checkConnection();
                checkQuick();
                checkMainProject();
                checkTwoNetworks();
                checkAdvanced();
                return "button samples=" + visible;
            }
            case "keep": leaveRunning("重启续跑"); break;
            case "resume": resumeAfterRestart(); break;
            case "forgot": checkForgotten(); break;
            case "leave": leaveRunning("自动续跑"); break;
            case "revived": checkRevived(); break;
            default: throw new AssertionError("Unknown phase " + phase);
        }
        return "";
    }

    @Override public void onStart() {
        Bundle output = new Bundle();
        try {
            String detail = run(options.getString("phase"));
            output.putString("stream", "Pocket smoke passed " + detail);
            finish(Activity.RESULT_OK, output);
        } catch (Throwable t) {
            String screen = "";
            try {
                screen = "\n界面文字：" + eval("document.body.innerText.slice(0, 3000)");
            } catch (Exception unavailable) {
                // The failure itself is what matters.
            }
            output.putString("stream", android.util.Log.getStackTraceString(t) + screen);
            finish(Activity.RESULT_CANCELED, output);
        }
    }
}
