package io.mirofish.pocket;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Rebuild a deterministic view of both networks from completed rounds. */
final class Social {
    private final JSONArray agents, events;
    private final int limit;
    private final int[] boosts, votes;
    private final Map<Integer, JSONObject> connections = new HashMap<>();
    private final JSONArray recalled = new JSONArray();
    private final Set<Integer> visible = new HashSet<>();
    private final int viewer;
    enum Channel { BOTH, MICRO, FORUM }
    private final Channel channel;
    private String browse = "", search = "";

    Social(JSONObject project, int viewer) throws JSONException {
        this(project, viewer, Channel.BOTH);
    }

    Social(JSONObject project, int viewer, Channel channel) throws JSONException {
        this.channel = channel;
        this.viewer = viewer;
        agents = project.getJSONArray("actors");
        events = project.getJSONArray("events");
        limit = events.length() / agents.length() * agents.length();
        boosts = new int[limit];
        votes = new int[limit];
        Map<String, Integer> ballots = new HashMap<>();
        for (int i = 0; i < limit; i++) {
            JSONObject event = events.getJSONObject(i);
            int author = event.getInt("actor");
            int reference = event.optInt("ref") - 1;
            String type = event.optString("type", "post");
            if (reference >= 0) {
                int target = events.getJSONObject(reference).getInt("actor");
                switch (type) {
                    case "follow":
                    case "mute":
                        if (channel != Channel.FORUM && viewer == author) connections.put(target, event);
                        break;
                    case "unfollow":
                    case "unmute":
                        if (channel != Channel.FORUM && viewer == author) connections.remove(target);
                        break;
                    case "repost":
                    case "quote":
                        boosts[reference] += 2;
                        break;
                    case "like":
                        if (ballots.put("like:" + author + ":" + reference, 1) == null) boosts[reference]++;
                        break;
                }
            }
            if (channel == Channel.FORUM && author == viewer && !event.optBoolean("forumIdle")) {
                browse = event.optString("forumType", "");
                search = event.optString("search", "");
                int ref = event.optInt("forumRef");
                if (ref > 0) {
                    int target = events.getJSONObject(ref - 1).getInt("actor");
                    if (browse.equals("follow") || browse.equals("mute"))
                        connections.put(target, new JSONObject().put("type", browse).put("round", event.getInt("round")).put("ref", ref));
                    if (browse.equals("unfollow") || browse.equals("unmute")) connections.remove(target);
                }
            }
            int reply = event.getInt("reply") - 1;
            int vote = event.optInt("vote");
            if (reply >= 0 && vote != 0) {
                Integer old = ballots.put("vote:" + author + ":" + reply, vote);
                votes[reply] += vote - (old == null ? 0 : old);
            }
        }
    }

    JSONObject context(JSONObject project) throws JSONException {
        return context(project, "");
    }

    private String state(int actor) {
        JSONObject event = connections.get(actor);
        return event == null ? "" : event.optString("type");
    }

    JSONObject context(JSONObject project, String question) throws JSONException {
        List<JSONObject> posts = new ArrayList<>();
        JSONArray notes = new JSONArray();
        for (int i = 0; i < limit; i++) {
            JSONObject e = events.getJSONObject(i);
            int author = e.getInt("actor");
            if (e.optBoolean("microIdle") && e.optBoolean("forumIdle")) continue;
            if (channel == Channel.MICRO && e.optBoolean("microIdle") || channel == Channel.FORUM && e.optBoolean("forumIdle")) continue;
            if (viewer == author) notes.put(new JSONObject().put("编号", i + 1)
                    .put("轮次", e.getInt("round")).put("备忘", channel == Channel.FORUM ? e.optString("forumMemory", e.getString("memory"))
                            : channel == Channel.MICRO ? e.optString("microMemory", e.getString("memory")) : e.getString("memory")));
            if ("mute".equals(state(author))) continue;
            if (channel == Channel.FORUM && e.getString("forum").isEmpty()) continue;

            int score = e.getInt("round") + (channel == Channel.FORUM ? 0 : boosts[i])
                    + (channel == Channel.MICRO ? 0 : votes[i]);
            if ("follow".equals(state(author))) score += 10;
            JSONObject profile = agents.getJSONObject(author).optJSONObject("profile");
            if (viewer >= 0 && profile != null) score += profile.optInt("influence", 1) - 1;
            if (browse.equals("trend")) score += votes[i] * 5;
            if (browse.equals("refresh")) score = i;
            if (!search.isEmpty() && (browse.equals("user") ? agents.getJSONObject(author).getString("name") :
                    e.getString("forum")).contains(search)) score += 1000;
            String type = e.optString("type", "post");
            JSONObject post = new JSONObject().put("编号", i + 1).put("论坛", e.getString("forum"))
                    .put("回复", e.getInt("reply")).put("论坛得票", votes[i])
                    .put("轮次", e.getInt("round")).put("角色", agents.getJSONObject(author).getString("name"))
                    .put("排序分", score).put("传播分", boosts[i]);
            if (!type.equals("mute") && !type.equals("unmute") && !type.equals("pass")) {
                post.put("动态类型", type).put("关联", e.optInt("ref")).put("动态", e.getString("action"));
            }
            if (channel == Channel.MICRO) {
                if (!post.has("动态")) continue;
                for (String field : new String[]{"论坛", "回复", "论坛得票"}) post.remove(field);
            } else if (channel == Channel.FORUM) {
                for (String field : new String[]{"动态", "动态类型", "关联", "传播分"}) post.remove(field);
            }
            if (!post.has("动态") && post.optString("论坛").isEmpty()) continue;
            posts.add(post);
        }
        if (viewer >= 0) posts.sort(Comparator.comparingInt((JSONObject o) -> o.optInt("排序分")).reversed());
        JSONObject data = new JSONObject().put("外部事件", project.getJSONArray("news"))
                .put("关系图", agents).put("公开记录", new JSONArray(posts));
        if (viewer < 0) return data;
        JSONObject agent = agents.getJSONObject(viewer);
        JSONArray news = project.getJSONArray("news");
        String query = question.isEmpty() ? agent.getString("goal") + " " + project.getString("title")
                + (news.length() == 0 ? "" : " " + news.getJSONObject(news.length() - 1).optString("text")) : question;
        query = String.join(" ", Schema.variants(project, search.isEmpty() ? query : search));
        if (project.has("ontology"))
            data.put("相关原文", SourceIndex.search(project, agent.getString("name") + " " + query));
        JSONArray memories = new JSONArray();
        int recent = Math.max(0, notes.length() - 2);
        JSONArray older = new JSONArray();
        for (int i = 0; i < recent; i++) older.put(notes.get(i));
        JSONArray matches = Retrieval.rank(older, query);
        for (int i = 0; i < Math.min(3, matches.length()); i++) memories.put(matches.get(i));
        for (int i = recent; i < notes.length(); i++) memories.put(notes.get(i));
        for (int i = 0; i < memories.length(); i++) recalled.put(memories.getJSONObject(i).getInt("编号"));

        JSONArray network = new JSONArray();
        for (int i = 0; i < agents.length(); i++) {
            JSONObject link = connections.get(i);
            if (link != null) network.put(new JSONObject().put("角色", agents.getJSONObject(i).getString("name"))
                    .put("状态", state(i)).put("起始轮次", link.getInt("round")).put("ref", link.getInt("ref")));
        }
        // Keep high-ranked items, relevant older posts and fresh posts. The analyst sees the full archive.
        if (posts.size() > 16) {
            Map<Integer, JSONObject> selected = new java.util.LinkedHashMap<>();
            for (JSONObject post : posts.subList(0, 6)) selected.put(post.getInt("编号"), post);
            JSONArray ranked = Retrieval.rank(data.getJSONArray("公开记录"), query);
            for (int i = 0; i < ranked.length(); i++) {
                JSONObject post = ranked.getJSONObject(i);
                selected.put(post.getInt("编号"), post);
            }
            posts.sort(Comparator.comparingInt((JSONObject o) -> o.optInt("编号")).reversed());
            for (JSONObject post : posts) {
                if (selected.size() == 16) break;
                selected.put(post.getInt("编号"), post);
            }
            data.put("公开记录", new JSONArray(selected.values()));
        }
        JSONArray shown = data.getJSONArray("公开记录");
        visible.clear();
        for (int i = 0; i < shown.length(); i++) visible.add(shown.getJSONObject(i).getInt("编号"));
        data.put("指定角色", agent).put("个人记忆", memories).put("我的关系", network);
        return data;
    }

    /** Micro-blog action: sets action, type and ref, turning anything impossible into "pass". */
    void micro(JSONObject answer, JSONObject event, JSONArray fixed) throws JSONException {
        String action = Repair.text(answer, "action", 300, "动态", fixed);
        String raw = answer.optString("type").trim(), type = Repair.type(raw);
        if (raw.isEmpty()) {
            type = action.isEmpty() ? "pass" : "post";
            fixed.put(action.isEmpty() ? "缺少动作类型，按不行动处理" : "缺少动作类型，按发帖处理");
        } else if (type == null || !type.matches("post|pass|like|repost|quote|follow|mute|unfollow|unmute")) {
            fixed.put("无法识别的动作类型「" + Repair.cut(raw, 20) + "」，按不行动处理");
            type = "pass";
            action = "";
        }
        int ref = type.equals("post") || type.equals("pass") ? 0 : Repair.number(answer, "ref", "引用编号", fixed);
        if (!type.equals("post") && !type.equals("pass")) {
            String problem = type.startsWith("un") ? inactive(type, ref) : unseen(ref);
            if (problem != null) {
                fixed.put(problem + "，按不行动处理");
                type = "pass";
                ref = 0;
                action = "";
            }
        }
        if (action.isEmpty() && (type.equals("post") || type.equals("quote"))) {
            fixed.put("缺少正文，按不发言处理");
            type = "pass";
            ref = 0;
        }
        event.put("action", action).put("recalled", recalled).put("ref", ref).put("type", type).put("vote", 0);
    }

    private String unseen(int ref) throws JSONException {
        if (!visible.contains(ref)) return "引用了看不到的记录 #" + ref;
        return events.getJSONObject(ref - 1).getInt("actor") == viewer ? "引用了自己的记录 #" + ref : null;
    }

    private String inactive(String type, int ref) throws JSONException {
        if (ref >= 1 && ref <= limit) {
            JSONObject link = connections.get(events.getJSONObject(ref - 1).getInt("actor"));
            if (link != null && link.getInt("ref") == ref && type.equals("un" + link.getString("type"))) return null;
        }
        return "没有可撤销的关注或静音 #" + ref;
    }

    private int vote(JSONObject answer, JSONArray fixed) {
        int vote = Repair.number(answer, "vote", "投票值", fixed);
        if (vote >= -1 && vote <= 1) return vote;
        vote = Math.max(-1, Math.min(1, vote));
        fixed.put("投票值超出范围，已改为 " + vote);
        return vote;
    }

    /** One answer covering both networks. */
    void both(JSONObject answer, JSONObject event, JSONArray fixed) throws JSONException {
        micro(answer, event, fixed);
        String forum = Repair.text(answer, "forum", 300, "论坛正文", fixed);
        int reply = Repair.number(answer, "reply", "回复编号", fixed), vote = vote(answer, fixed);
        String problem = reply == 0 ? null : unseen(reply);
        if (problem != null) {
            fixed.put(problem + "，按不行动处理");
            forum = "";
            reply = vote = 0;
        } else {
            if (vote != 0 && reply == 0) {
                fixed.put("没有目标的投票已归零");
                vote = 0;
            }
            if (forum.isEmpty() && vote == 0) {
                fixed.put("论坛缺少正文，按不发言处理");
                reply = 0;
            }
        }
        event.put("forum", forum).put("reply", reply).put("vote", vote);
    }

    void forum(JSONObject answer, JSONObject event, JSONArray fixed) throws JSONException {
        String content = Repair.text(answer, "forum", 300, "论坛正文", fixed);
        String raw = answer.optString("forumType").trim(), type = Repair.type(raw), problem = null;
        if (raw.isEmpty()) {
            type = content.isEmpty() ? "pass" : "post";
            fixed.put(content.isEmpty() ? "缺少论坛动作，按不行动处理" : "缺少论坛动作，按发帖处理");
        } else if (type == null || type.equals("like") || type.equals("repost") || type.equals("quote")) {
            problem = "无法识别的论坛动作「" + Repair.cut(raw, 20) + "」";
            type = "pass";
        }
        int reply = Repair.number(answer, "reply", "回复编号", fixed), vote = vote(answer, fixed), ref = 0;
        String query = "";
        if (problem == null && reply != 0) problem = unseen(reply);
        if (problem == null) switch (type) {
            case "follow": case "mute":
                ref = Repair.number(answer, "forumRef", "引用编号", fixed);
                problem = unseen(ref);
                break;
            case "unfollow": case "unmute":
                ref = Repair.number(answer, "forumRef", "引用编号", fixed);
                problem = inactive(type, ref);
                break;
            case "user": case "search":
                query = Repair.text(answer, "query", 48, "检索词", fixed);
                if (query.isEmpty()) problem = "缺少检索词";
                break;
            case "comment": case "vote":
                if (reply == 0) problem = "评论或投票没有目标";
                else if (type.equals("comment") && content.isEmpty()) problem = "缺少正文";
                break;
            case "post":
                if (content.isEmpty()) problem = "缺少正文";
                break;
            default:
        }
        if (problem != null) {
            fixed.put(problem + "，按不行动处理");
            type = "pass";
            reply = vote = ref = 0;
        }
        if (vote != 0 && reply == 0) {
            fixed.put("没有目标的投票已归零");
            vote = 0;
        }
        if (!query.isEmpty()) event.put("search", query);
        event.put("forumIdle", false).put("forumType", type).put("forumRef", ref)
                .put("forum", type.equals("post") || type.equals("comment") ? content : "")
                .put("reply", reply).put("vote", vote).put("forumRecalled", recalled);
    }
}
