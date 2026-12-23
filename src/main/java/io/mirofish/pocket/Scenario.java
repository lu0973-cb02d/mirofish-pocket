package io.mirofish.pocket;

import org.json.*;
import java.util.*;

/** Virtual time is derived from the committed slot, never from the device clock. */
final class Scenario {
    static int bounded(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    static void prepare(JSONObject p, String key) throws Exception {
        JSONArray agents = p.getJSONArray("actors");
        int first = p.optInt("configured");
        JSONArray batch = new JSONArray();
        for (int i = first; i < Math.min(first + 8, agents.length()); i++) batch.put(agents.get(i));
        String task = "为本批角色按输入顺序制定仿真日程，按身份给出不同作息和观点。只返回 JSON。"
                + "profiles 每人一项，name 必须原样，bio 人物小传，stance 立场，start 和 end 为0到23点，允许跨夜，相同为全天，"
                + "micro 和 forum 为两平台每次活跃概率百分数0到100，delay 为反应延迟分钟数0到59，influence 为1到5。"
                + "格式 {\"profiles\":[{\"name\":\"姓名\",\"bio\":\"小传\",\"stance\":\"中立\",\"start\":7,\"end\":23,\"micro\":65,\"forum\":40,\"delay\":10,\"influence\":2}]}。"
                + (first == 0 ? "同一对象增加 events 数组，最多5项 {round:轮次,text:假设的外部事件}，topics 字符串数组和 direction 讨论方向。" : "");
        Studio.structured(p, key, task, new JSONObject()
                .put("参与者", batch).put("轮数", p.getInt("rounds")).put("每轮分钟", p.getInt("minutes")),
                false, result -> configure(p, batch, first, result));
    }

    private static void configure(JSONObject p, JSONArray batch, int first, JSONObject result) throws JSONException {
        JSONArray profiles = result.getJSONArray("profiles");
        Map<String, JSONObject> named = new HashMap<>();
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject raw = profiles.optJSONObject(i);
            if (raw != null) named.put(Repair.cut(raw.optString("name").trim(), 20), raw);
        }
        int found = 0;
        for (int i = 0; i < batch.length(); i++) if (named.containsKey(batch.getJSONObject(i).getString("name"))) found++;
        if (found == 0) throw new JSONException("profiles");
        for (int i = 0; i < batch.length(); i++) {
            JSONObject actor = batch.getJSONObject(i), raw = named.get(actor.getString("name"));
            actor.put("profile", profile(actor, raw));
        }
        if (first == 0) {
            JSONArray queue = new JSONArray(), events = result.optJSONArray("events");
            for (int i = 0; events != null && i < Math.min(events.length(), 5); i++) {
                JSONObject event = events.optJSONObject(i);
                if (event == null) continue;
                Integer round = Repair.integer(event.opt("round"));
                String text = Repair.cut(event.optString("text").trim(), 500);
                if (round != null && round >= 1 && round <= p.getInt("rounds") && !text.isEmpty())
                    queue.put(new JSONObject().put("round", (int) round).put("text", text));
            }
            p.put("scheduled", queue).put("topics", Schema.strings(result.optJSONArray("topics"), 10, 48))
                    .put("direction", result.optString("direction", "").trim());
        }
        p.put("configured", first + batch.length());
    }

    /** A missing actor or setting gets a middle-of-the-road default, noted in "fixed". */
    private static JSONObject profile(JSONObject actor, JSONObject raw) throws JSONException {
        JSONArray fixed = new JSONArray();
        boolean absent = raw == null;
        if (absent) raw = new JSONObject();
        String bio = Repair.text(raw, "bio", 400, "小传", fixed), stance = Repair.text(raw, "stance", 80, "立场", fixed);
        JSONObject config = new JSONObject()
                .put("bio", bio.isEmpty() ? Repair.cut(actor.getString("goal"), 400) : bio)
                .put("stance", stance.isEmpty() ? "中立" : stance);
        String[] fields = {"start", "end", "micro", "forum", "delay", "influence"};
        int[] usual = {8, 23, 60, 40, 10, 2}, most = {23, 23, 100, 100, 59, 5};
        boolean defaulted = bio.isEmpty() || stance.isEmpty();
        for (int i = 0; i < fields.length; i++) {
            Integer value = Repair.integer(raw.opt(fields[i]));
            if (value == null) defaulted = true;
            config.put(fields[i], bounded(value == null ? usual[i] : value, fields[i].equals("influence") ? 1 : 0, most[i]));
        }
        if (absent) fixed.put("日程里没有这个角色，使用默认日程");
        else if (defaulted) fixed.put("日程缺少部分设置，已用默认值");
        if (fixed.length() > 0) config.put("fixed", fixed);
        return config;
    }

    static int minute(JSONObject p, int round, boolean forum) {
        return p.optInt("startHour", 8) * 60 + (round - 1) * p.optInt(forum ? "forumMinutes" : "minutes", 60);
    }

    static boolean active(JSONObject p, int round, int actor, boolean forum) throws JSONException {
        if (!p.optBoolean("scheduledMode")) return true;
        JSONObject cfg = p.getJSONArray("actors").getJSONObject(actor).getJSONObject("profile");
        int hour = minute(p, round, forum) / 60 % 24, start = cfg.getInt("start"), end = cfg.getInt("end");
        if (start < end ? hour < start || hour >= end : hour >= end && hour < start) return false;
        int rate = cfg.getInt(forum ? "forum" : "micro");
        if (rate == 100 || rate == 0) return rate == 100;
        double weight = hour < 6 ? 0.05 : hour < 9 ? 0.4 : hour < 19 ? 0.7 : hour < 23 ? 1.5 : 0.5;
        long seed = p.getLong("seed") ^ ((long) round * 1000003 + actor * 31337L + (forum ? 7919 : 0));
        return new Random(seed).nextDouble() * 100 < rate * weight;
    }

    static void inject(JSONObject p, int round) throws JSONException {
        JSONArray scheduled = p.optJSONArray("scheduled"), news = p.getJSONArray("news");
        for (int i = 0; scheduled != null && i < scheduled.length(); i++) {
            JSONObject n = scheduled.getJSONObject(i);
            if (n.getInt("round") != round) continue;
            boolean exists = false;
            for (int j = 0; j < news.length(); j++) if (news.getJSONObject(j).optInt("scheduleId", -1) == i) exists = true;
            if (!exists) news.put(new JSONObject().put("round", round).put("scheduleId", i)
                    .put("text", "模拟事件 · " + n.getString("text")));
        }
    }

    static void time(JSONObject p, JSONObject context, int actor, int round, boolean forum) throws JSONException {
        if (!p.optBoolean("scheduledMode")) return;
        int minute = minute(p, round, forum) + p.getJSONArray("actors").getJSONObject(actor)
                .getJSONObject("profile").getInt("delay");
        context.put("模拟时间", String.format(Locale.ROOT, "第%d天 %02d:%02d", 1 + minute / 1440, minute / 60 % 24, minute % 60))
                .put("热点", p.getJSONArray("topics")).put("方向", p.getString("direction"));
    }

    static JSONObject idle(int actor, int round) throws JSONException {
        return new JSONObject().put("actor", actor).put("round", round).put("ref", 0).put("type", "pass")
                .put("reply", 0).put("vote", 0).put("action", "").put("forum", "").put("memory", "")
                .put("microIdle", true).put("forumIdle", true);
    }
}
