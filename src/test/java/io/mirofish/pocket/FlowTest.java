package io.mirofish.pocket;

import static org.junit.Assert.*;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The simulation flow and its storage, against real SQLite and a model that answers by content. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FlowTest {
    private static final String URL = "https://model.example/v1/chat/completions";

    private static final class Ask {
        String kind, system, user;
        JSONObject context;
        int limit, number;
    }

    /** Returns text, or throws to fail the request. */
    private interface Script { String answer(Ask ask) throws Exception; }

    private final List<Ask> asks = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger flying = new AtomicInteger(), peak = new AtomicInteger(), count = new AtomicInteger();
    private volatile Script script = a -> normal(a);
    private volatile long delay;
    private volatile boolean doubled;
    private Studio.Model real;
    private Context context;
    private Studio studio;

    @Before public void start() {
        context = RuntimeEnvironment.getApplication();
        real = Studio.model;
        Studio.model = (url, key, body, timeout, session) -> {
            session.requests.incrementAndGet();
            int now = flying.incrementAndGet();
            peak.accumulateAndGet(now, Math::max);
            try {
                Ask ask = read(body);
                asks.add(ask);
                if (delay > 0) Thread.sleep(delay);
                return new ModelCall.Result(script.answer(ask), doubled, doubled ? 2 : 1);
            } catch (ModelError e) {
                throw e;
            } catch (Exception e) {
                throw new AssertionError(e);
            } finally {
                flying.decrementAndGet();
            }
        };
        studio = new Studio(context);
    }

    @After public void stop() {
        Studio.model = real;
        studio.close();
    }

    private Ask read(String body) throws JSONException {
        JSONObject json = new JSONObject(body);
        Ask ask = new Ask();
        ask.system = json.getJSONArray("messages").getJSONObject(0).getString("content");
        ask.user = json.getJSONArray("messages").getJSONObject(1).getString("content");
        ask.context = new JSONObject(ask.user);
        ask.limit = json.getInt("max_tokens");
        ask.number = count.incrementAndGet();
        String s = ask.system;
        ask.kind = s.contains("抽取恰好") ? "actors" : s.contains("仅扮演指定角色") ? "both" : s.contains("短动态平台决策") ? "micro"
                : s.contains("论坛动作") ? "forum" : s.contains("规划恰好三节") ? "outline" : s.contains("复述前文") ? "section" : "other";
        return ask;
    }

    private static String who(Ask a) throws JSONException { return a.context.getJSONObject("指定角色").getString("name"); }

    private static String normal(Ask a) throws JSONException {
        switch (a.kind) {
            case "actors": {
                JSONArray actors = new JSONArray();
                for (int i = 0; i < 16; i++) actors.put(new JSONObject().put("name", "角色" + i).put("goal", "目标" + i)
                        .put("target", "角色" + (i + 1) % 3).put("relation", "合作"));
                return new JSONObject().put("actors", actors).toString();
            }
            case "both":
                return new JSONObject().put("action", "发言-r" + a.context.getInt("轮次") + "-" + who(a)).put("forum", "帖子")
                        .put("type", "post").put("ref", 0).put("vote", 0).put("reply", 0).put("memory", "备忘").toString();
            case "micro":
                return new JSONObject().put("action", "动态-r" + a.context.getInt("轮次") + "-" + who(a)).put("type", "post")
                        .put("memory", "短备忘").toString();
            case "forum":
                return new JSONObject().put("forum", "论坛-r" + a.context.getInt("轮次") + "-" + who(a)).put("forumType", "post")
                        .put("memory", "论坛备忘").toString();
            case "outline":
                return "{\"sections\":[{\"title\":\"一\",\"query\":\"角色0\"},{\"title\":\"二\",\"query\":\"角色1\"},{\"title\":\"三\",\"query\":\"角色2\"}]}";
            default:
                return "正文 #1";
        }
    }

    private JSONObject input(int size, int rounds) throws JSONException {
        return new JSONObject().put("action", "create").put("title", "夜班车").put("material", "社区讨论夜间公交。".repeat(30))
                .put("size", size).put("rounds", rounds).put("model", "m").put("url", URL);
    }

    private static JSONObject step(JSONObject project) throws JSONException {
        return new JSONObject().put("action", "step").put("id", project.getLong("id")).put("url", project.getString("url"))
                .put("model", project.getString("model"));
    }

    /** A project with actors and no rounds yet. */
    private JSONObject prepared(int size, int rounds, boolean split) throws Exception {
        Runner runner = new Runner();
        assertEquals(Notices.Stop.REVIEW, runner.run(studio, input(size, rounds).put("split", split).put("review", true), "k"));
        asks.clear();
        count.set(0);
        return runner.project;
    }

    private Notices.Stop run(Runner runner, JSONObject project) throws Exception {
        return runner.run(studio, step(project), "k");
    }

    /** Runs exactly one round and returns the saved project. */
    private JSONObject oneRound(JSONObject project) throws Exception {
        Runner runner = new Runner();
        runner.roundPause = true;
        assertEquals(Notices.Stop.ROUND, run(runner, project));
        return studio.store.load(project.getLong("id"));
    }

    private int decisions() {
        synchronized (asks) {
            return (int) asks.stream().filter(a -> a.kind.equals("both") || a.kind.equals("micro") || a.kind.equals("forum")).count();
        }
    }

    private int number(String sql) {
        try (Cursor c = studio.store.getWritableDatabase().rawQuery(sql, null)) {
            c.moveToFirst();
            return c.getInt(0);
        }
    }

    // 1. Version 1 storage

    private JSONObject legacy() throws Exception {
        JSONArray actors = new JSONArray(), events = new JSONArray(), graph = new JSONArray();
        for (int i = 0; i < 3; i++) actors.put(new JSONObject().put("name", "角色" + i).put("goal", "目标").put("kind", "角色")
                .put("source", "").put("target", "").put("relation", ""));
        for (int i = 0; i < 4; i++) events.put(new JSONObject().put("actor", i % 3).put("round", 1 + i / 3).put("reply", 0)
                .put("ref", 0).put("type", "post").put("action", "旧动态" + i).put("forum", "旧帖" + i).put("memory", "旧备忘"));
        graph.put(new JSONObject().put("from", "角色0").put("to", "角色1").put("relation", "合作").put("round", 0).put("origin", "角色假设"));
        JSONObject project = new JSONObject().put("title", "旧项目").put("material", "资料").put("size", 3).put("rounds", 2)
                .put("split", false).put("tools", false).put("model", "m").put("url", URL).put("events", events).put("graph", graph)
                .put("actors", actors).put("news", new JSONArray()).put("interviews", new JSONArray()).put("review", false)
                .put("custom", "保留");
        studio.close();
        context.deleteDatabase("studio.db");
        SQLiteDatabase db = context.openOrCreateDatabase("studio.db", 0, null);
        db.execSQL("CREATE TABLE projects(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, data TEXT)");
        ContentValues row = new ContentValues();
        row.put("title", "旧项目");
        row.put("data", project.toString());
        db.insertOrThrow("projects", null, row);
        row.put("title", "坏数据");
        row.put("data", "{broken");
        db.insertOrThrow("projects", null, row);
        db.setVersion(1);
        db.close();
        studio = new Studio(context);
        return project.put("id", 1);
    }

    @Test public void versionOneProjectsOpenContinueAndSplit() throws Exception {
        JSONObject old = legacy();
        JSONArray items = studio.execute(new JSONObject().put("action", "list"), "").getJSONArray("items");
        assertEquals(2, items.length());
        assertEquals("failed", items.getJSONObject(0).getString("state"));
        JSONObject item = items.getJSONObject(1);
        assertEquals(1, item.getInt("done"));
        assertEquals(3, item.getInt("size"));
        assertEquals("paused", item.getString("state"));
        assertEquals(0, item.getLong("updated"));
        assertFalse(item.getBoolean("hasReport"));
        JSONObject open = studio.execute(new JSONObject().put("action", "open").put("id", 1), "");
        for (java.util.Iterator<String> keys = old.keys(); keys.hasNext(); ) {
            String key = keys.next();
            assertEquals(key, old.get(key).toString(), open.get(key).toString());
        }
        // The half-finished second round only asks the two actors that have not spoken.
        JSONObject after = oneRound(old);
        assertEquals(2, decisions());
        assertEquals(6, after.getJSONArray("events").length());
        assertEquals("保留", after.getString("custom"));
        assertEquals("旧动态3", after.getJSONArray("events").getJSONObject(3).getString("action"));
        assertEquals(6, number("SELECT count(*) FROM rows WHERE project=1 AND kind='events'"));
        assertEquals(0, number("SELECT instr(data,'\"events\"') FROM projects WHERE id=1"));
        assertEquals(0, number("SELECT instr(data,'\"graph\"') FROM projects WHERE id=1"));
    }

    @Test public void oldDraftBecomesPending() throws Exception {
        legacy();
        JSONObject project = studio.store.load(1);
        project.put("split", true).put("draft", new JSONObject().put("actor", 1).put("round", 2).put("reply", 0).put("ref", 0)
                .put("type", "post").put("action", "草稿").put("microMemory", "草稿备忘"));
        studio.store.save(project, 1);
        JSONObject loaded = studio.store.load(1);
        assertFalse(loaded.has("draft"));
        assertEquals("草稿", loaded.getJSONObject("pending").getJSONObject("items").getJSONObject("1")
                .getJSONObject("micro").getString("action"));
        JSONObject after = oneRound(loaded);
        assertEquals(3, decisions());
        assertEquals("草稿", after.getJSONArray("events").getJSONObject(4).getString("action"));
        assertEquals("短动态 · 草稿备忘 / 论坛 · 论坛备忘", after.getJSONArray("events").getJSONObject(4).getString("memory"));
    }

    @Test public void failedMigrationWriteRollsBack() throws Exception {
        legacy();
        JSONObject project = studio.store.load(1);
        SQLiteDatabase db = studio.store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER fail BEFORE INSERT ON rows WHEN NEW.seq=3 BEGIN SELECT RAISE(ABORT,'disk'); END");
        String before;
        try (Cursor c = db.rawQuery("SELECT data FROM projects WHERE id=1", null)) {
            c.moveToFirst();
            before = c.getString(0);
        }
        project.put("title", "改过");
        assertThrows(RuntimeException.class, () -> studio.store.save(project, 1));
        assertEquals(0, number("SELECT count(*) FROM rows"));
        try (Cursor c = db.rawQuery("SELECT title,data FROM projects WHERE id=1", null)) {
            c.moveToFirst();
            assertEquals("旧项目", c.getString(0));
            assertEquals(before, c.getString(1));
        }
    }

    @Test public void newerDatabaseIsRefusedAndKept() throws Exception {
        legacy();
        studio.store.getWritableDatabase().setVersion(9);
        studio.close();
        Studio again = new Studio(context);
        Store.Newer refused = assertThrows(Store.Newer.class, () -> again.store.load(1));
        assertEquals("这些项目由更新版本的 App 保存，请安装新版后再打开", refused.getMessage());
        SQLiteDatabase db = context.openOrCreateDatabase("studio.db", 0, null);
        assertEquals(9, db.getVersion());
        try (Cursor c = db.rawQuery("SELECT count(*) FROM projects", null)) {
            c.moveToFirst();
            assertEquals(2, c.getInt(0));
        }
        db.close();
    }

    // 2. Parallel rounds

    @Test public void parallelRoundsKeepOrderAndIsolation() throws Exception {
        JSONObject project = prepared(16, 3, true);
        delay = 15;
        peak.set(0);
        Runner runner = new Runner();
        runner.roundPause = false;
        JSONObject input = step(project).put("parallel", 4);
        script = a -> {
            if (a.kind.equals("outline")) runner.pause = true;
            return normal(a);
        };
        runner.run(studio, input, "k");
        JSONObject done = studio.store.load(project.getLong("id"));
        assertEquals(4, peak.get());
        assertEquals(96, decisions());
        JSONArray events = done.getJSONArray("events");
        assertEquals(48, events.length());
        for (int i = 0; i < 48; i++) {
            JSONObject e = events.getJSONObject(i);
            assertEquals(i % 16, e.getInt("actor"));
            assertEquals(1 + i / 16, e.getInt("round"));
            assertEquals("动态-r" + (1 + i / 16) + "-角色" + i % 16, e.getString("action"));
            assertEquals("论坛-r" + (1 + i / 16) + "-角色" + i % 16, e.getString("forum"));
        }
        synchronized (asks) {
            for (Ask a : asks) {
                if (!a.kind.equals("micro") && !a.kind.equals("forum")) continue;
                int round = a.context.getInt("轮次");
                assertFalse(a.user.contains("动态-r" + round + "-"));
                assertFalse(a.user.contains("论坛-r" + round + "-"));
            }
        }
        assertFalse(done.has("pending"));
        assertEquals("paused", Store.state(done));
        assertEquals("user", done.getString("pausedBy"));
        // One request prepared the actors, 96 the rounds, one the outline.
        assertEquals(98, done.getInt("calls"));
    }

    @Test public void sameRoundRequestsShareTheirBeginning() throws Exception {
        JSONObject project = prepared(3, 2, false);
        oneRound(project);
        String a = asks.get(0).system + asks.get(0).user, b = asks.get(1).system + asks.get(1).user;
        int same = 0;
        while (same < Math.min(a.length(), b.length()) && a.charAt(same) == b.charAt(same)) same++;
        assertNotEquals(a, b);
        assertTrue(same + "", same - asks.get(0).system.length() > project.getString("material").length());
    }

    // 3. Failure in the middle of a round

    @Test public void failedRequestKeepsTheOthersAndResumesTheRest() throws Exception {
        JSONObject project = prepared(8, 1, false);
        delay = 30;
        script = a -> {
            if (a.number == 3) throw new ModelError(ModelError.Kind.AUTH, "密钥无效");
            return normal(a);
        };
        Runner runner = new Runner();
        assertThrows(ModelError.class, () -> run(runner, project));
        runner.stopped(studio, "密钥无效");
        JSONObject stopped = studio.store.load(project.getLong("id"));
        int sent = decisions(), saved = stopped.getJSONObject("pending").getJSONObject("items").length();
        assertTrue(sent >= 3 && sent < 8);
        assertEquals(sent - 1, saved);
        assertEquals("密钥无效", stopped.getJSONObject("lastError").getString("text"));
        assertEquals("error", stopped.getString("pausedBy"));
        assertEquals(1 + sent, stopped.getInt("calls"));
        assertEquals("failed", studio.store.list(0).getJSONObject(0).getString("state"));
        asks.clear();
        script = a -> normal(a);
        JSONObject done = oneRound(stopped);
        assertEquals(8 - saved, decisions());
        assertEquals(8, done.getJSONArray("events").length());
        assertFalse(done.has("lastError"));
        assertFalse(done.has("pending"));
    }

    @Test public void listAndOpenAnswerWhileSomethingElseRuns() throws Exception {
        long id = prepared(3, 1, false).getLong("id");
        Studio.busy.set(true);
        try {
            JSONArray items = new JSONObject(studio.read("{\"action\":\"list\"}")).getJSONArray("items");
            assertEquals(id, items.getJSONObject(0).getLong("id"));
            assertEquals(id, new JSONObject(studio.read("{\"action\":\"open\",\"id\":" + id + "}")).getLong("id"));
            // Anything that writes stays behind the busy flag.
            assertTrue(new JSONObject(studio.read("{\"action\":\"delete\",\"id\":" + id + "}")).has("error"));
            assertFalse(studio.dispatch("{\"action\":\"delete\",\"id\":" + id + "}", ""));
        } finally {
            Studio.busy.set(false);
        }
        assertEquals(id, studio.store.load(id).getLong("id"));
    }

    @Test public void onlyTheProjectOfTheRunningJobIsListedAsRunning() throws Exception {
        JSONObject project = prepared(3, 1, false);
        project.remove("pausedBy");
        long id = project.getLong("id");
        studio.store.save(project, id);
        assertEquals("running", studio.store.list(id).getJSONObject(0).getString("state"));
        assertEquals("paused", studio.store.list(id + 1).getJSONObject(0).getString("state"));
    }

    @Test public void rateLimitHalvesParallelism() throws Exception {
        JSONObject project = prepared(8, 1, false);
        Runner runner = new Runner();
        script = a -> {
            if (a.number == 1) {
                runner.session.onRetry.accept(new ModelError(ModelError.Kind.BUSY, "限流"), 200L);
                runner.session.onRetry.accept(new ModelError(ModelError.Kind.BUSY, "限流"), 200L);
            }
            return normal(a);
        };
        runner.roundPause = true;
        runner.run(studio, step(project).put("parallel", 4), "k");
        JSONObject status = new JSONObject(runner.status());
        assertEquals(2, status.getInt("parallel"));
        assertEquals(2, status.getInt("retries"));
        assertEquals(8, status.getInt("roundDone"));
        assertEquals(8, status.getInt("roundTotal"));
        assertEquals(1, status.getInt("round"));
    }

    // 4. Pausing

    @Test public void pauseSavesWhatWasInFlight() throws Exception {
        JSONObject project = prepared(8, 2, false);
        delay = 50;
        Runner runner = new Runner();
        script = a -> {
            runner.pause = true;
            return normal(a);
        };
        assertEquals(Notices.Stop.USER, run(runner, project));
        JSONObject paused = studio.store.load(project.getLong("id"));
        assertTrue(decisions() <= 3);
        assertEquals(decisions(), paused.getJSONObject("pending").getJSONObject("items").length());
        assertEquals(0, paused.getJSONArray("events").length());
        assertEquals("user", paused.getString("pausedBy"));
    }

    @Test public void pauseAfterRoundStopsOnceTheRoundIsIn() throws Exception {
        JSONObject project = prepared(3, 3, false);
        JSONObject done = oneRound(project);
        assertEquals(3, done.getJSONArray("events").length());
        assertEquals("round", done.getString("pausedBy"));
        // Switched on during preparation, it stops after the first round.
        Runner fresh = new Runner();
        fresh.roundPause = true;
        assertEquals(Notices.Stop.ROUND, fresh.run(studio, input(3, 3), "k"));
        assertEquals(3, fresh.project.getJSONArray("events").length());
    }

    // 5. Salvaging answers

    private JSONArray decided(String... answers) throws Exception {
        JSONObject project = prepared(3, 2, false);
        script = a -> a.kind.equals("both") && a.context.getInt("轮次") == 2
                ? answers[Integer.parseInt(who(a).substring(2)) % answers.length] : normal(a);
        oneRound(project);
        JSONArray events = oneRound(project).getJSONArray("events");
        JSONArray second = new JSONArray();
        for (int i = 3; i < 6; i++) second.put(events.getJSONObject(i));
        return second;
    }

    private JSONObject one(String answer) throws Exception {
        return decided(answer, "{\"type\":\"pass\",\"forum\":\"好\",\"memory\":\"\"}", "{\"type\":\"pass\",\"forum\":\"好\",\"memory\":\"\"}")
                .getJSONObject(0);
    }

    private static String answer(Object... pairs) throws JSONException {
        JSONObject json = new JSONObject().put("action", "动态").put("forum", "帖子").put("type", "post").put("memory", "备忘");
        for (int i = 0; i < pairs.length; i += 2) json.put((String) pairs[i], pairs[i + 1]);
        return json.toString();
    }

    private static boolean noted(JSONObject event, String part) {
        return event.has("fixed") && event.optJSONArray("fixed").toString().contains(part);
    }

    @Test public void longTextIsCutBetweenCharacters() throws Exception {
        JSONObject e = one(answer("action", "长".repeat(299) + "😀尾", "memory", "记".repeat(200), "forum", "帖".repeat(301)));
        assertEquals("长".repeat(299), e.getString("action"));
        assertEquals(160, e.getString("memory").length());
        assertEquals(300, e.getString("forum").length());
        assertTrue(noted(e, "动态过长") && noted(e, "备忘过长") && noted(e, "论坛正文过长"));
    }

    @Test public void missingMemoryIsEmpty() throws Exception {
        JSONObject e = one("{\"type\":\"post\",\"action\":\"动态\",\"forum\":\"帖\"}");
        assertEquals("", e.getString("memory"));
        assertTrue(noted(e, "缺少备忘"));
    }

    @Test public void missingBodyMeansSilence() throws Exception {
        JSONObject e = one("{\"type\":\"quote\",\"ref\":2,\"memory\":\"m\",\"forum\":\"帖\"}");
        assertEquals("pass", e.getString("type"));
        assertEquals(0, e.getInt("ref"));
        assertTrue(noted(e, "缺少正文，按不发言处理"));
    }

    @Test public void invisibleOrOwnReferencesBecomeNoAction() throws Exception {
        JSONObject e = one(answer("type", "like", "ref", 12, "reply", 1, "vote", 1));
        assertEquals("pass", e.getString("type"));
        assertEquals(0, e.getInt("ref"));
        assertEquals(0, e.getInt("reply"));
        assertEquals(0, e.getInt("vote"));
        assertEquals("备忘", e.getString("memory"));
        assertTrue(noted(e, "引用了看不到的记录 #12，按不行动处理"));
        assertTrue(noted(e, "引用了自己的记录 #1，按不行动处理"));
    }

    @Test public void mismatchedReferenceAndVotes() throws Exception {
        JSONArray e = decided(answer("type", "unfollow", "ref", 2), answer("reply", 1, "vote", 7), answer("vote", 1));
        assertEquals("pass", e.getJSONObject(0).getString("type"));
        assertTrue(noted(e.getJSONObject(0), "没有可撤销的关注或静音"));
        assertEquals(1, e.getJSONObject(1).getInt("vote"));
        assertTrue(noted(e.getJSONObject(1), "投票值超出范围"));
        assertEquals(0, e.getJSONObject(2).getInt("vote"));
        assertTrue(noted(e.getJSONObject(2), "没有目标的投票已归零"));
    }

    @Test public void typeWordsAndNumberStringsAreUnderstood() throws Exception {
        JSONArray e = decided(answer("type", " 点赞 ", "ref", "2"), answer("type", "REPOST", "ref", "#1", "reply", "1"),
                answer("type", "跳舞"));
        assertEquals("like", e.getJSONObject(0).getString("type"));
        assertEquals(2, e.getJSONObject(0).getInt("ref"));
        assertFalse(e.getJSONObject(0).has("fixed"));
        assertEquals("repost", e.getJSONObject(1).getString("type"));
        assertEquals(1, e.getJSONObject(1).getInt("reply"));
        assertEquals("pass", e.getJSONObject(2).getString("type"));
        assertTrue(noted(e.getJSONObject(2), "无法识别的动作类型「跳舞」"));
    }

    @Test public void nonJsonIsAskedOnceMoreThenSkipped() throws Exception {
        JSONObject e = one("好的，我会发帖。");
        assertEquals("pass", e.getString("type"));
        assertTrue(noted(e, "回答不是要求的 JSON"));
        assertFalse(e.has("unparsed"));
        // Two rounds of three, plus the second try for the unreadable one.
        assertEquals(7, decisions());
    }

    @Test public void aRoundWithoutAnyJsonDoesNotCount() throws Exception {
        JSONObject project = prepared(3, 1, false);
        script = a -> "不会 JSON";
        Runner runner = new Runner();
        Studio.Unusable e = assertThrows(Studio.Unusable.class, () -> run(runner, project));
        assertEquals(Runner.USELESS, e.getMessage());
        runner.stopped(studio, e.getMessage());
        JSONObject after = studio.store.load(project.getLong("id"));
        assertEquals(0, after.getJSONArray("events").length());
        assertFalse(after.has("pending"));
        assertEquals(6, decisions());
    }

    @Test public void anAnswerTheServiceWithheldSaysSo() throws Exception {
        JSONObject project = prepared(3, 1, false), other = prepared(3, 1, false);
        script = a -> {
            if (who(a).equals("角色0")) throw new ModelError(ModelError.Kind.BLOCKED, "拦下了");
            return normal(a);
        };
        JSONObject e = oneRound(project).getJSONArray("events").getJSONObject(0);
        assertEquals("pass", e.getString("type"));
        assertTrue(noted(e, "回答被服务商的内容审核拦下，按不行动处理"));
        assertFalse(e.has("unparsed"));
        assertEquals(4, decisions());
        script = a -> { throw new ModelError(ModelError.Kind.BLOCKED, "拦下了"); };
        assertEquals(Runner.BLOCKED, assertThrows(Studio.Unusable.class, () -> run(new Runner(), other)).getMessage());
    }

    @Test public void splitAnswersAreSalvagedPerNetwork() throws Exception {
        JSONObject project = prepared(3, 1, true);
        script = a -> a.kind.equals("forum") ? "{\"forumType\":\"评论\",\"forum\":\"好\",\"reply\":9,\"memory\":\"f\"}" : normal(a);
        JSONObject e = oneRound(project).getJSONArray("events").getJSONObject(0);
        assertEquals("post", e.getString("type"));
        assertEquals("pass", e.getString("forumType"));
        assertEquals("", e.getString("forum"));
        assertTrue(noted(e, "论坛：引用了看不到的记录 #9"));
    }

    @Test public void preparationRetriesOnceAndOutlineAndScheduleAreFilled() throws Exception {
        AtomicInteger actorTries = new AtomicInteger();
        script = a -> {
            if (a.kind.equals("actors") && actorTries.incrementAndGet() == 1) return "抱歉";
            if (a.system.contains("仿真日程"))
                return "{\"profiles\":[{\"name\":\"角色0\",\"bio\":\"b\",\"stance\":\"s\",\"start\":\"0\",\"end\":0,\"micro\":100,\"forum\":100,\"delay\":0,\"influence\":1}]}";
            if (a.kind.equals("outline")) return "{\"sections\":[{\"title\":\"只有一节\",\"query\":\"角色0\"}]}";
            if (a.kind.equals("section")) return "长".repeat(9000);
            return normal(a);
        };
        Runner runner = new Runner();
        assertEquals(Notices.Stop.DONE, runner.run(studio, input(3, 1).put("scheduledMode", true), "k"));
        assertEquals(2, actorTries.get());
        JSONObject p = runner.project;
        assertTrue(p.getJSONArray("actors").getJSONObject(1).getJSONObject("profile").getJSONArray("fixed")
                .getString(0).contains("默认日程"));
        assertEquals(3, p.getJSONArray("plan").length());
        assertEquals("观点传播", p.getJSONArray("plan").getJSONObject(1).getString("title"));
        assertFalse(p.getJSONArray("plan").getJSONObject(1).getString("query").isEmpty());
        assertEquals(Research.LONGEST, p.getJSONArray("sections").getJSONObject(0).getString("text").length());
        assertTrue(p.getString("report").contains("依据说明：共 "));
        assertTrue(p.getString("report").contains("参考了全部"));
        assertEquals("done", studio.store.list(0).getJSONObject(0).getString("state"));
    }

    // 6. Output limits and switching models

    @Test public void truncationIsRememberedPerCategory() throws Exception {
        JSONObject project = prepared(3, 2, false);
        assertEquals(1500, limit(project));
        doubled = true;
        oneRound(project);
        doubled = false;
        JSONObject after = studio.store.load(project.getLong("id"));
        assertEquals(3000, after.getJSONObject("boost").getInt("decision"));
        asks.clear();
        oneRound(after);
        assertEquals(3000, asks.get(0).limit);
        assertEquals(1024, Studio.request(after, "t", new JSONObject(), true).limit);
        assertEquals(16000, Studio.request(after.put("output", 4), "t", new JSONObject().put("本体", 1), false).limit);
    }

    private int limit(JSONObject project) throws Exception {
        return Studio.request(studio.store.load(project.getLong("id")), "t", new JSONObject(), false).limit;
    }

    @Test public void switchingModelsIsLoggedAndMismatchHasACode() throws Exception {
        JSONObject project = prepared(3, 2, false);
        oneRound(project);
        JSONObject change = new JSONObject().put("action", "switchModel").put("id", project.getLong("id"))
                .put("url", URL).put("model", "n");
        JSONObject after = studio.execute(change, "");
        JSONArray log = after.getJSONArray("modelLog");
        assertEquals(2, log.length());
        assertEquals("m", log.getJSONObject(0).getString("model"));
        assertEquals("n", log.getJSONObject(1).getString("model"));
        assertEquals(3, log.getJSONObject(1).getInt("from"));
        assertEquals(0, log.getJSONObject(1).getInt("sections"));
        assertThrows(Studio.ModelChanged.class, () -> studio.execute(step(project), "k"));
        // A project from before the log gets the current connection as its first entry.
        after.remove("modelLog");
        studio.store.save(after, project.getLong("id"));
        assertEquals("n", studio.execute(change.put("model", "o"), "").getJSONArray("modelLog").getJSONObject(0).getString("model"));
    }

    @Test public void everythingAfterASwitchNamesItsModel() throws Exception {
        JSONObject project = prepared(3, 2, false);
        assertFalse(oneRound(project).getJSONArray("events").getJSONObject(0).has("model"));
        // Round 2 stops after one answer, and the project goes on with another model.
        script = a -> {
            if (!who(a).equals("角色0")) throw new ModelError(ModelError.Kind.QUOTA, "余额不足");
            Thread.sleep(100);
            return normal(a);
        };
        Runner runner = new Runner();
        assertThrows(ModelError.class, () -> run(runner, project));
        runner.stopped(studio, "余额不足");
        assertEquals(1, studio.store.load(project.getLong("id")).getJSONObject("pending").getJSONObject("items").length());
        script = a -> normal(a);
        JSONObject n = studio.execute(new JSONObject().put("action", "switchModel").put("id", project.getLong("id"))
                .put("url", URL).put("model", "n"), "");
        assertEquals(Notices.Stop.DONE, run(new Runner(), n));
        studio.execute(step(n).put("action", "interview").put("actor", 1).put("question", "为什么"), "k");
        JSONObject done = studio.store.load(project.getLong("id"));
        JSONArray events = done.getJSONArray("events");
        assertFalse(events.getJSONObject(2).has("model"));
        assertEquals("m", events.getJSONObject(3).getString("model"));
        assertEquals("n", events.getJSONObject(4).getString("model"));
        assertEquals("n", events.getJSONObject(5).getString("model"));
        assertEquals("n", done.getJSONArray("sections").getJSONObject(0).getString("model"));
        assertEquals("n", done.getJSONArray("interviews").getJSONObject(0).getString("model"));
        assertEquals(4, done.getString("report").split("（模型 n）", -1).length);
        assertTrue(done.getString("report").contains("换过 1 次模型，没有标明模型的内容出自最初的 m。"));
    }

    @Test public void aTurnAnsweredByTwoModelsNamesBoth() throws Exception {
        JSONObject project = prepared(3, 1, true);
        script = a -> {
            if (a.kind.equals("forum") || !who(a).equals("角色0")) throw new ModelError(ModelError.Kind.QUOTA, "余额不足");
            Thread.sleep(100);
            return normal(a);
        };
        Runner runner = new Runner();
        assertThrows(ModelError.class, () -> run(runner, project));
        runner.stopped(studio, "余额不足");
        script = a -> normal(a);
        JSONObject n = studio.execute(new JSONObject().put("action", "switchModel").put("id", project.getLong("id"))
                .put("url", URL).put("model", "n"), "");
        JSONArray events = oneRound(n).getJSONArray("events");
        assertEquals("m / n", events.getJSONObject(0).getString("model"));
        assertEquals("n", events.getJSONObject(1).getString("model"));
    }

    // 7. Report evidence

    @Test public void reportSamplingKeepsBusyRecordsAndRealNumbers() throws Exception {
        JSONObject project = prepared(3, 30, false);
        script = a -> {
            if (a.kind.equals("both")) {
                int round = a.context.getInt("轮次");
                // Record 20 (round 7) draws reposts from everyone else later.
                if (round == 9 && !who(a).equals("角色1")) return answer("type", "repost", "ref", 20);
                return normal(a);
            }
            if (a.kind.equals("section")) return "见 #20 和 #" + 44 + "，还有 #999。" + a.number;
            return normal(a);
        };
        for (int i = 0; i < 30; i++) oneRound(project);
        Ask[] outline = new Ask[1];
        Runner runner = new Runner();
        assertEquals(Notices.Stop.DONE, run(runner, studio.store.load(project.getLong("id"))));
        synchronized (asks) {
            for (Ask a : asks) if (a.kind.equals("outline")) outline[0] = a;
        }
        JSONArray shown = outline[0].context.getJSONArray("公开记录");
        assertEquals(48, shown.length());
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < 48; i++) ids.add(shown.getJSONObject(i).getInt("编号"));
        assertTrue(ids.contains(20) && ids.contains(1) && ids.contains(90));
        List<Integer> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        assertEquals(sorted, ids);
        JSONObject p = runner.project;
        assertEquals(90, p.getJSONObject("sampling").getInt("total"));
        assertEquals(48, p.getJSONObject("sampling").getInt("used"));
        assertTrue(p.getString("report").contains("参考了其中 48 条"));
        String text = p.getJSONArray("sections").getJSONObject(0).getString("text");
        assertTrue(text, text.contains("#20") && text.contains("#44") && text.contains("〔未找到对应记录〕") && !text.contains("#999"));
    }

    @Test public void citationsOfUnsampledRecordsSurvive() throws Exception {
        JSONArray records = new JSONArray();
        for (int i = 1; i <= 100; i++) records.put(new JSONObject().put("编号", i).put("轮次", 1).put("角色", "甲").put("论坛", "话" + i));
        JSONObject evidence = new JSONObject().put("相似记录", new JSONArray()).put("公开记录", Research.sample(records))
                .put("补查结果", new JSONArray());
        int missing = 0;
        for (int i = 1; i <= 100 && missing == 0; i++) {
            boolean shown = false;
            JSONArray sample = evidence.getJSONArray("公开记录");
            for (int j = 0; j < sample.length(); j++) shown |= sample.getJSONObject(j).getInt("编号") == i;
            if (!shown) missing = i;
        }
        assertEquals("#" + missing, ReportEvidence.section(evidence, records, new JSONArray(), "#" + missing).getString("text"));
    }

    // 8. Only what changed is written

    private void watchWrites() {
        SQLiteDatabase db = studio.store.getWritableDatabase();
        db.execSQL("CREATE TABLE written(bytes INTEGER)");
        for (String event : new String[]{"INSERT", "UPDATE"}) {
            db.execSQL("CREATE TRIGGER w_" + event + " AFTER " + event + " ON rows BEGIN INSERT INTO written VALUES(length(CAST(NEW.data AS BLOB))); END");
        }
    }

    @Test public void savingWritesOnlyChangedRows() throws Exception {
        JSONObject project = prepared(3, 2, false);
        oneRound(project);
        long id = project.getLong("id");
        watchWrites();
        JSONObject loaded = studio.store.load(id);
        studio.store.save(loaded, id);
        assertEquals(0, number("SELECT count(*) FROM written"));
        loaded.getJSONArray("graph").getJSONObject(0).put("until", 2);
        loaded.getJSONArray("events").put(new JSONObject().put("actor", 0).put("round", 2));
        studio.store.save(loaded, id);
        assertEquals(2, number("SELECT count(*) FROM written"));
        int rows = number("SELECT count(*) FROM rows");
        loaded.getJSONArray("events").remove(loaded.getJSONArray("events").length() - 1);
        studio.store.save(loaded, id);
        assertEquals(rows - 1, number("SELECT count(*) FROM rows"));
    }

    @Test public void onlyALocalServerMayBeUsedWithoutAKey() throws Exception {
        assertThrows(java.io.IOException.class, () -> studio.execute(input(3, 1), ""));
        JSONObject local = input(3, 1).put("url", "http://192.168.1.10:11434/v1/chat/completions");
        assertEquals(3, studio.execute(local, "").getJSONArray("actors").length());
    }

    // 9. Size

    @Test public void savingARoundOfALargeProjectStaysSmall() throws Exception {
        JSONObject project = prepared(16, 72, true);
        long id = project.getLong("id");
        JSONArray events = project.getJSONArray("events"), graph = project.getJSONArray("graph");
        for (int i = 0; i < 16 * 71; i++) {
            events.put(new JSONObject().put("actor", i % 16).put("round", 1 + i / 16).put("reply", 0).put("ref", 0).put("type", "post")
                    .put("action", "动态内容".repeat(40)).put("forum", "论坛内容".repeat(40)).put("memory", "备忘".repeat(40))
                    .put("recalled", new JSONArray().put(1).put(2)));
            graph.put(new JSONObject().put("from", "角色0").put("to", "角色1").put("relation", "回复").put("round", 1 + i / 16)
                    .put("origin", "模拟行动").put("record", i + 1).put("target", 1));
        }
        studio.store.save(project, id);
        watchWrites();
        for (int i = 0; i < 16; i++) {
            events.put(new JSONObject(events.getJSONObject(i).toString()).put("round", 72));
            graph.put(new JSONObject(graph.getJSONObject(i).toString()).put("round", 72));
        }
        long start = System.nanoTime();
        studio.store.save(project, id);
        long ms = (System.nanoTime() - start) / 1000000;
        int bytes = number("SELECT sum(bytes) FROM written"), head = number("SELECT length(CAST(data AS BLOB)) FROM projects WHERE id=" + id);
        System.out.println("round save: " + ms + " ms, rows " + number("SELECT count(*) FROM written") + " = " + bytes
                + " bytes, project row " + head + " bytes, archive " + project.toString().getBytes("UTF-8").length + " bytes");
        assertEquals(32, number("SELECT count(*) FROM written"));
        assertTrue(bytes + head < 100000);
        start = System.nanoTime();
        assertEquals(1152, studio.store.load(id).getJSONArray("events").length());
        System.out.println("load: " + (System.nanoTime() - start) / 1000000 + " ms");
        start = System.nanoTime();
        project.put("calls", 1);
        studio.store.save(project, id);
        System.out.println("per-answer save: " + (System.nanoTime() - start) / 1000000 + " ms");
    }
}
