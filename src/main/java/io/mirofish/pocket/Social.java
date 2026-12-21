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
    private final Map<Integer, String> connections = new HashMap<>();
    private final Set<Integer> visible = new HashSet<>();
    private final int viewer;

    Social(JSONObject project, int viewer) throws JSONException {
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
                        if (viewer == author) connections.put(target, type);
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
            int reply = event.getInt("reply") - 1;
            int vote = event.optInt("vote");
            if (reply >= 0 && vote != 0) {
                Integer old = ballots.put("vote:" + author + ":" + reply, vote);
                votes[reply] += vote - (old == null ? 0 : old);
            }
        }
    }

    JSONObject context(JSONObject project) throws JSONException {
        List<JSONObject> posts = new ArrayList<>();
        JSONArray notes = new JSONArray();
        for (int i = 0; i < limit; i++) {
            JSONObject e = events.getJSONObject(i);
            int author = e.getInt("actor");
            if (viewer == author) notes.put(e.getString("memory"));
            if ("mute".equals(connections.get(author))) continue;
            visible.add(i + 1);
            int score = e.getInt("round") + boosts[i] + votes[i];
            if ("follow".equals(connections.get(author))) score += 10;
            String type = e.optString("type", "post");
            JSONObject post = new JSONObject().put("编号", i + 1).put("论坛", e.getString("forum"))
                    .put("回复", e.getInt("reply")).put("论坛得票", votes[i])
                    .put("轮次", e.getInt("round")).put("角色", agents.getJSONObject(author).getString("name"))
                    .put("排序分", score).put("传播分", boosts[i]);
            if (!type.equals("mute") && !type.equals("pass")) {
                post.put("动态类型", type).put("关联", e.optInt("ref")).put("动态", e.getString("action"));
            }
            posts.add(post);
        }
        if (viewer >= 0) posts.sort(Comparator.comparingInt((JSONObject o) -> o.optInt("排序分")).reversed());
        JSONObject data = new JSONObject().put("外部事件", project.getJSONArray("news"))
                .put("关系图", agents).put("公开记录", new JSONArray(posts));
        if (viewer >= 0) data.put("指定角色", agents.getJSONObject(viewer)).put("个人记忆", notes);
        return data;
    }

    void record(JSONObject response, JSONObject event) throws JSONException {
        String type = response.optString("type", "post");
        int ref = response.optInt("ref"), reply = event.getInt("reply"), vote = response.optInt("vote");
        if (reply != 0 && !visible.contains(reply)) throw new JSONException("unknown reply");
        if (vote < -1 || vote > 1 || (vote != 0 && reply == 0)) throw new JSONException("vote");
        switch (type) {
            case "post":
            case "pass":
                ref = 0;
                break;
            case "follow":
            case "mute":
            case "like":
            case "quote":
            case "repost":
                if (!visible.contains(ref) || events.getJSONObject(ref - 1).getInt("actor") == viewer)
                    throw new JSONException("unknown reference");
                break;
            default:
                throw new JSONException("type");
        }
        event.put("ref", ref).put("type", type).put("vote", vote);
        events.put(event);
    }
}
