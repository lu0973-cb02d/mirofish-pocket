package io.mirofish.pocket;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Drives one project until it pauses, fails or finishes. The requests of a round are independent,
 * so several run at once; the thread that called run() alone changes the project, under the lock.
 */
final class Runner {
    static final String USELESS = "这个模型连续返回了不合要求的内容，请换用支持 JSON 的模型";
    private static final String FILTERED = "回答被服务商的内容审核拦下";
    static final String BLOCKED = "这一轮的回答都不能用，其中有被服务商内容审核拦下的。请改写资料，或换用其他服务商";

    /** One decision: an actor on one network ("micro", "forum") or on both at once. */
    private static final class Call {
        final int actor;
        final String part;
        Social feed;
        Studio.Request request;
        ModelCall.Result result;
        ModelError error;
        boolean retried;

        Call(int actor, String part) {
            this.actor = actor;
            this.part = part;
        }
    }

    final ModelCall.Session session = new ModelCall.Session();
    final ReentrantLock lock = new ReentrantLock();
    volatile boolean pause, roundPause, timedOut;
    /** Called after every save, with the lock held. */
    Runnable changed = () -> {};
    /** The last saved state; read it under the lock. */
    volatile JSONObject project;
    volatile String stage = "正在推演";
    /** The project on disk that this run works on; 0 until there is one. */
    volatile long id;

    private JSONObject working;
    private int base;
    private volatile String note = "";
    private volatile int inflight, parallel = 3, round, roundDone, roundTotal, retries;
    private long gate = System.nanoTime();

    Runner() {
        session.waiter = (ms, text) -> {
            note = text;
            boolean waited = ModelCall.sleep(ms, () -> pause || session.aborted)
                    // Another request may have been told to wait longer: everyone waits for that.
                    && ModelCall.sleep(gateLeft(), () -> pause || session.aborted);
            note = "";
            return waited;
        };
        session.onRetry = (error, wait) -> limited(error.kind == ModelError.Kind.BUSY, wait);
    }

    private synchronized long gateLeft() { return Math.max(0, (gate - System.nanoTime()) / 1000000); }

    private synchronized void limited(boolean busy, long wait) {
        retries++;
        if (!busy) return;
        // Requests refused by the same limit count once.
        if (gateLeft() == 0) parallel = Math.max(1, parallel / 2);
        gate = Math.max(gate, System.nanoTime() + wait * 1000000);
    }

    int calls() { return base + session.requests.get(); }

    String status() {
        try {
            return new JSONObject().put("note", note).put("inflight", inflight).put("parallel", parallel)
                    .put("round", round).put("roundDone", roundDone).put("roundTotal", roundTotal).put("calls", calls())
                    .put("retries", retries).put("pausing", pause).put("roundPause", roundPause).toString();
        } catch (JSONException impossible) {
            return "{}";
        }
    }

    Notices.Stop run(Studio studio, JSONObject input, String key) throws Exception {
        ModelCall.current.set(session);
        Studio.guard.set(lock);
        lock.lock();
        try {
            boolean create = "create".equals(input.getString("action"));
            JSONObject p = studio.open(input, key);
            if (p.has("report")) throw new IOException("项目已完成");
            base = p.optInt("calls");
            parallel = p.optInt("parallel", 3);
            working = p;
            id = p.optLong("id");
            p.remove("pausedBy");
            if (!create) studio.store.save(p, p.getLong("id"));
            Notices.Stop reason = Notices.Stop.USER;
            do {
                stage = Notices.stage(p);
                int size = p.getInt("size"), done = p.getJSONArray("events").length();
                if (!Studio.prepared(p)) {
                    serial(studio, p, () -> Studio.prepare(p, key));
                    if (p.optBoolean("review") && done == 0 && Studio.prepared(p) && !pause) {
                        reason = Notices.Stop.REVIEW;
                        break;
                    }
                } else if (done < size * p.getInt("rounds")) {
                    stage = "第 " + (done / size + 1) + "/" + p.getInt("rounds") + " 轮";
                    if (!round(studio, p, key)) break;
                    if (roundPause) {
                        reason = Notices.Stop.ROUND;
                        break;
                    }
                } else {
                    round = roundDone = roundTotal = 0;
                    serial(studio, p, () -> Research.write(p, key));
                }
            } while (!pause && !p.has("report"));
            if (p.has("report")) reason = Notices.Stop.DONE;
            else {
                if (timedOut) reason = Notices.Stop.SYSTEM;
                p.put("pausedBy", timedOut ? "system" : reason == Notices.Stop.REVIEW ? "review"
                        : reason == Notices.Stop.ROUND ? "round" : "user").put("calls", calls());
                studio.store.save(p, p.getLong("id"));
                changed.run();
            }
            return reason;
        } finally {
            lock.unlock();
            Studio.guard.remove();
            ModelCall.current.remove();
            inflight = 0;
        }
    }

    /**
     * Records why a run ended early, on a fresh copy because a failed step may have left the one
     * in memory half changed. A null error means the user's pause cut a retry wait short.
     */
    void stopped(Studio studio, String error) {
        if (working == null || working.optLong("id") == 0) return;
        lock.lock();
        try {
            JSONObject fresh = studio.store.load(working.getLong("id"));
            fresh.put("calls", calls()).putOpt("boost", working.opt("boost"));
            fresh.put("pausedBy", timedOut ? "system" : error == null ? "user" : "error");
            if (error != null) fresh.put("lastError", Studio.lastError(error));
            studio.store.save(fresh, fresh.getLong("id"));
            project = fresh;
        } catch (IOException | JSONException | RuntimeException unwritable) {
            // The original failure is what the user needs to see.
        } finally {
            lock.unlock();
        }
    }

    private interface Step { void run() throws Exception; }

    private void serial(Studio studio, JSONObject p, Step step) throws Exception {
        inflight = 1;
        try {
            step.run();
        } finally {
            inflight = 0;
        }
        saved(studio, p);
    }

    private void saved(Studio studio, JSONObject p) throws Exception {
        p.put("calls", calls());
        p.remove("lastError");
        studio.store.save(p, p.optLong("id"));
        id = p.optLong("id");
        project = p;
        changed.run();
    }

    /** Returns true once the whole round is committed. */
    private boolean round(Studio studio, JSONObject p, String key) throws Exception {
        int number = p.getJSONArray("events").length() / p.getInt("size") + 1;
        if (p.optBoolean("scheduledMode")) Scenario.inject(p, number);
        ArrayDeque<Call> waiting = new ArrayDeque<>(missing(p));
        round = number;
        roundTotal = planned(p).size();
        roundDone = roundTotal - waiting.size();
        LinkedBlockingQueue<Call> replies = new LinkedBlockingQueue<>();
        ModelError failure = null;
        int flying = 0;
        try {
            for (;;) {
                while (!pause && failure == null && flying < parallel && !waiting.isEmpty() && gateLeft() == 0) {
                    Call call = waiting.poll();
                    if (call.request == null) compose(p, call);
                    call.result = null;
                    call.error = null;
                    inflight = ++flying;
                    new Thread(() -> {
                        try {
                            call.result = Studio.send(call.request, key, session);
                        } catch (ModelError e) {
                            call.error = e;
                        } catch (RuntimeException e) {
                            call.error = new ModelError(ModelError.Kind.NETWORK, "调用失败，请检查网络和服务地址。");
                        } finally {
                            replies.add(call);
                        }
                    }, "pocket-request").start();
                }
                if (flying == 0 && (pause || failure != null || waiting.isEmpty())) break;
                Call call;
                lock.unlock();
                try {
                    call = replies.poll(50, TimeUnit.MILLISECONDS);
                } finally {
                    lock.lock();
                }
                if (call == null) continue;
                inflight = --flying;
                JSONObject answer = null;
                if (call.error == null && call.result != null) {
                    Studio.boost(p, call.request, call.result);
                    answer = json(call.result.text);
                } else if (call.error == null || !call.error.textless()) {
                    ModelError error = call.error != null ? call.error : new ModelError(ModelError.Kind.NETWORK, "调用失败，请检查网络和服务地址。");
                    if (failure == null && !(error.kind == ModelError.Kind.CANCELLED && pause)) failure = error;
                    continue;
                }
                if (answer == null && !call.retried) {
                    call.retried = true;
                    if (!pause && failure == null) waiting.addFirst(call);
                    continue;
                }
                keep(p, call, answer);
                roundDone++;
                saved(studio, p);
            }
        } finally {
            // Only a failure of our own leaves requests behind; their answers could no longer be saved.
            if (flying > 0) session.abort();
        }
        if (missing(p).isEmpty()) {
            String useless = commit(p);
            saved(studio, p);
            if (useless != null) throw new Studio.Unusable(useless);
            return true;
        }
        if (failure != null) throw failure;
        return false;
    }

    /** The single-request step of PocketStudio. Returns why the round had to be thrown away, or null. */
    static String single(JSONObject p, String key) throws Exception {
        if (p.optBoolean("scheduledMode")) Scenario.inject(p, p.getJSONArray("events").length() / p.getInt("size") + 1);
        List<Call> calls = missing(p);
        if (!calls.isEmpty()) {
            Call call = calls.get(0);
            compose(p, call);
            ModelCall.Session session = ModelCall.current.get();
            JSONObject answer = null;
            for (int attempt = 0; attempt < 2 && answer == null; attempt++) {
                call.error = null;
                try {
                    ModelCall.Result result = Studio.send(call.request, key, session);
                    Studio.boost(p, call.request, result);
                    answer = json(result.text);
                } catch (ModelError e) {
                    if (!e.textless()) throw e;
                    call.error = e;
                }
            }
            keep(p, call, answer);
        }
        return missing(p).isEmpty() ? commit(p) : null;
    }

    private static JSONObject json(String text) {
        try {
            return Studio.parse(text);
        } catch (JSONException e) {
            return null;
        }
    }

    /** Every request of the current round, in actor order. Actors already in events are done. */
    private static List<Call> planned(JSONObject p) throws JSONException {
        int size = p.getInt("size"), done = p.getJSONArray("events").length(), number = done / size + 1;
        List<Call> calls = new ArrayList<>();
        for (int actor = done % size; actor < size; actor++) {
            if (!p.optBoolean("split")) calls.add(new Call(actor, "both"));
            else {
                if (Scenario.active(p, number, actor, false)) calls.add(new Call(actor, "micro"));
                if (Scenario.active(p, number, actor, true)) calls.add(new Call(actor, "forum"));
            }
        }
        return calls;
    }

    private static List<Call> missing(JSONObject p) throws JSONException {
        JSONObject pending = p.optJSONObject("pending");
        if (pending != null && pending.optInt("round") != p.getJSONArray("events").length() / p.getInt("size") + 1) {
            p.remove("pending");
            pending = null;
        }
        List<Call> calls = planned(p);
        if (pending == null) return calls;
        List<Call> left = new ArrayList<>();
        for (Call call : calls) {
            JSONObject item = pending.getJSONObject("items").optJSONObject(String.valueOf(call.actor));
            if (item == null || !item.has(call.part)) left.add(call);
        }
        return left;
    }

    /** Builds the request of one call. Each gets its own view, which remembers what it was shown. */
    private static void compose(JSONObject p, Call call) throws Exception {
        int actor = call.actor, number = p.getJSONArray("events").length() / p.getInt("size") + 1;
        JSONObject ctx;
        String task;
        if (call.part.equals("both")) {
            call.feed = new Social(p, actor);
            ctx = call.feed.context(p).put("轮次", number);
            task = "仅扮演指定角色，针对关系对象和上一轮公开行动作出决策。在短消息平台发动态，在论坛回复或发帖。动态 type 可取 post、pass、like、repost、quote、follow、mute、unfollow、unmute。前两项 ref 为0，取消关注或解除静音必须使用我的关系中对应状态的 ref，其他操作填写可见的他人记录编号。结合个人记忆调整行为，不公开私人备忘。首轮只能 post 或 pass。vote 为对论坛回复目标的投票 -1、0、1，无目标为0。"
                    + "只输出 JSON，格式为 {\"action\":\"动态内容或操作说明，最多300字\",\"forum\":\"论坛观点，最多300字\",\"type\":\"post\",\"ref\":0,\"vote\":0,\"reply\":0,\"memory\":\"留给自己的备忘，最多160字\"}。reply 填要回复的上一轮或更早的记录编号，无则填 0。";
        } else {
            boolean forum = call.part.equals("forum");
            call.feed = new Social(p, actor, forum ? Social.Channel.FORUM : Social.Channel.MICRO);
            ctx = call.feed.context(p).put("轮次", number).put("平台", forum ? "论坛" : "短动态");
            Scenario.time(p, ctx, actor, number, forum);
            String role = "只扮演指定角色，不公开私人备忘。只输出 JSON。";
            task = forum ? role +
                    "论坛动作 forumType 可为 post、comment、vote、search、user、trend、refresh、pass、follow、mute、unfollow、unmute。"
                    + "search 和 user 用 query 指定下次优先查看的词或角色；关注静音用 forumRef 指向他人记录，撤销用我的关系中 ref。"
                    + "字段 forum 为帖子或评论正文，最多300字，reply 为评论或投票的目标编号，无目标填0。"
                    + "vote 为对回复目标的投票 -1、0 或 1，没有目标填0。memory 为私人备忘，最多160字。"
                    : role + "在短动态平台决策。type 可为 post、pass、like、quote、repost、follow、mute、unfollow、unmute。"
                    + "首轮只能 post 或 pass。前两种 ref 为0，撤销操作使用我的关系中的 ref，其余选择可见他人记录编号。"
                    + "字段 action 为内容或操作说明，最多300字；memory 为私人备忘，最多160字。";
        }
        call.request = Studio.request(p, task, ctx, false);
    }

    /** Checks one answer and files it under "pending". A null answer means nothing usable came back. */
    private static void keep(JSONObject p, Call call, JSONObject answer) throws JSONException {
        int number = p.getJSONArray("events").length() / p.getInt("size") + 1;
        boolean unparsed = answer == null;
        if (unparsed) answer = new JSONObject().put("type", "pass").put("forumType", "pass").put("memory", "");
        JSONArray fixed = new JSONArray();
        JSONObject part = new JSONObject();
        if (!call.part.equals("forum")) part.put("actor", call.actor).put("round", number).put("reply", 0);
        if (call.part.equals("both")) call.feed.both(answer, part, fixed);
        else if (call.part.equals("micro")) call.feed.micro(answer, part, fixed);
        else call.feed.forum(answer, part, fixed);
        if (!Repair.has(answer, "memory")) fixed.put("缺少备忘，记为空");
        part.put(call.part.equals("micro") ? "microMemory" : call.part.equals("forum") ? "forumMemory" : "memory",
                Repair.text(answer, "memory", 160, "备忘", fixed));
        part.put("model", p.getString("model"));
        if (unparsed) {
            String why = call.error == null ? "回答不是要求的 JSON"
                    : call.error.kind == ModelError.Kind.BLOCKED ? FILTERED : "模型没有返回文本";
            part.put("unparsed", why).put("fixed", new JSONArray().put(why + "，按不行动处理"));
        } else if (fixed.length() > 0) part.put("fixed", fixed);
        JSONObject pending = p.optJSONObject("pending");
        if (pending == null) p.put("pending", pending = new JSONObject().put("round", number).put("items", new JSONObject()));
        JSONObject items = pending.getJSONObject("items"), item = items.optJSONObject(String.valueOf(call.actor));
        if (item == null) items.put(String.valueOf(call.actor), item = new JSONObject());
        item.put(call.part, part);
    }

    /**
     * Turns a completed round into events, in actor order because record n belongs to actor (n-1) % size.
     * When not one answer could be read, discards the round and returns why.
     */
    private static String commit(JSONObject p) throws JSONException {
        JSONArray events = p.getJSONArray("events");
        int size = p.getInt("size"), first = events.length() % size, number = events.length() / size + 1;
        JSONObject pending = p.optJSONObject("pending");
        JSONObject items = pending == null ? new JSONObject() : pending.getJSONObject("items");
        boolean any = false, usable = first > 0, blocked = false;
        for (java.util.Iterator<String> actors = items.keys(); actors.hasNext(); ) {
            JSONObject item = items.getJSONObject(actors.next());
            for (java.util.Iterator<String> parts = item.keys(); parts.hasNext(); ) {
                JSONObject part = item.getJSONObject(parts.next());
                any = true;
                if (!part.has("unparsed")) usable = true;
                if (part.optString("unparsed").equals(FILTERED)) blocked = true;
            }
        }
        p.remove("pending");
        if (any && !usable) return blocked ? BLOCKED : USELESS;
        for (int actor = first; actor < size; actor++) {
            JSONObject item = items.optJSONObject(String.valueOf(actor));
            JSONObject event = combine(item == null ? new JSONObject() : item, actor, number);
            if (!Studio.switched(p)) event.remove("model");
            events.put(event);
            Knowledge.remember(p, event);
        }
        return null;
    }

    private static JSONObject combine(JSONObject item, int actor, int number) throws JSONException {
        JSONArray fixed = new JSONArray();
        JSONObject both = item.optJSONObject("both"), micro = item.optJSONObject("micro"), forum = item.optJSONObject("forum");
        JSONObject event = both != null ? both : micro != null ? micro : Scenario.idle(actor, number);
        String before = event.optString("model");
        notes(fixed, event, micro != null ? "短动态：" : "");
        if (micro != null && forum == null)
            event.put("forumIdle", true).put("forum", "").put("memory", event.getString("microMemory"));
        if (forum != null) {
            notes(fixed, forum, "论坛：");
            for (java.util.Iterator<String> keys = forum.keys(); keys.hasNext(); ) {
                String field = keys.next();
                if (!field.equals("fixed") && !field.equals("unparsed")) event.put(field, forum.get(field));
            }
            String memory = forum.getString("forumMemory");
            event.put("memory", micro != null ? "短动态 · " + event.getString("microMemory") + " / 论坛 · " + memory : memory);
            if (!before.isEmpty() && !before.equals(event.optString("model"))) event.put("model", before + " / " + event.optString("model"));
        }
        event.remove("unparsed");
        event.remove("fixed");
        if (fixed.length() > 0) event.put("fixed", fixed);
        return event;
    }

    private static void notes(JSONArray all, JSONObject part, String label) throws JSONException {
        JSONArray fixed = part.optJSONArray("fixed");
        for (int i = 0; fixed != null && i < fixed.length(); i++) all.put(label + fixed.getString(i));
    }
}
