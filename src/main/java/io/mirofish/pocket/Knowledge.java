package io.mirofish.pocket;

import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Source-backed triples and derived simulation edges share a timeline, but not provenance. */
final class Knowledge {
    private static final int MAX_FACTS = 16;

    static void seed(JSONObject p, JSONObject graph) throws JSONException {
        JSONArray facts = new JSONArray();
        JSONArray actors = p.getJSONArray("actors");
        for (int i = 0; i < actors.length(); i++) {
            JSONObject actor = actors.getJSONObject(i);
            if (actor.getString("target").isEmpty()) continue;
            facts.put(edge(actor.getString("name"), actor.getString("relation"), actor.getString("target"), 0)
                    .put("origin", "角色假设"));
        }
        String material = p.getString("material");
        JSONArray extracted = graph.optJSONArray("facts");
        Set<String> seen = new HashSet<>();
        if (extracted != null) {
            for (int i = 0; i < Math.min(MAX_FACTS, extracted.length()); i++) {
                JSONObject triple = extracted.optJSONObject(i);
                if (triple == null) continue;
                String from = triple.optString("from").trim(), to = triple.optString("to").trim();
                String relation = triple.optString("relation").trim(), source = triple.optString("quote").trim();
                if (source.length() < 2 || source.length() > 180 || !material.contains(source)
                        || from.isEmpty() || to.isEmpty() || from.length() > 32 || to.length() > 32
                        || from.equals(to) || relation.isEmpty() || relation.length() > 40
                        || !source.contains(from) || !source.contains(to)) continue;
                JSONObject fact = edge(from, relation, to, 0);
                if (!seen.add(fact.toString())) continue;
                for (String key : new String[]{"fromKind", "toKind"}) {
                    String kind = triple.optString(key).trim();
                    if (!kind.isEmpty() && kind.length() <= 12) fact.put(key, kind);
                }
                facts.put(fact.put("origin", "资料摘录").put("quote", source)
                        .put("offset", material.indexOf(source)));
            }
        }
        p.put("graph", facts);
    }

    private static JSONObject edge(String from, String relation, String to, int round) throws JSONException {
        return new JSONObject().put("from", from).put("to", to).put("relation", relation).put("round", round);
    }

    static void remember(JSONObject p, JSONObject event) throws JSONException {
        JSONArray actors = p.getJSONArray("actors"), events = p.getJSONArray("events");
        String author = actors.getJSONObject(event.getInt("actor")).getString("name");
        for (String key : new String[]{"ref", "reply", "forumRef"}) {
            int target = event.optInt(key);
            if (target == 0) continue;
            int index = events.getJSONObject(target - 1).getInt("actor");
            String other = actors.getJSONObject(index).getString("name");
            String channel = key.equals("ref") ? "短动态" : "论坛";
            String relation = key.equals("reply") ? (event.optString("forumType").equals("vote") ? "投票" : "回复")
                    : event.getString(key.equals("ref") ? "type" : "forumType");
            if (relation.equals("follow") || relation.equals("unfollow") || relation.equals("mute")) {
                JSONArray graph = p.getJSONArray("graph");
                for (int i = graph.length() - 1; i >= 0; i--) {
                    JSONObject old = graph.getJSONObject(i);
                    if (old.has("record") && "follow".equals(old.optString("relation")) && !old.has("until")
                            && channel.equals(old.optString("channel", "短动态")) && author.equals(old.optString("from"))
                            && other.equals(old.optString("to"))) {
                        old.put("until", event.getInt("round"));
                        break;
                    }
                }
            }
            if (relation.equals("mute") || relation.equals("unmute")) continue;
            p.getJSONArray("graph").put(edge(author, relation, other, event.getInt("round"))
                    .put("channel", channel).put("origin", "模拟行动").put("record", events.length()).put("target", target));
        }
    }

    // Walk up to two hops, with the original event and source markers intact.
    static JSONArray lookup(JSONObject project, String keyword) throws JSONException {
        JSONArray facts = project.getJSONArray("graph"), result = new JSONArray();
        java.util.List<String> variants = Schema.variants(project, keyword);
        Set<String> related = new HashSet<>();
        Set<Integer> included = new HashSet<>();
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < facts.length() && result.length() < 32; i++) {
                JSONObject fact = facts.getJSONObject(i);
                String left = fact.getString("from"), right = fact.getString("to");
                boolean match = pass == 1 && (related.contains(left) || related.contains(right));
                if (pass == 0) for (String term : variants) {
                    if (left.contains(term) || right.contains(term) || fact.getString("relation").contains(term)
                            || fact.optString("quote").contains(term)) { match = true; break; }
                }
                if (!match || !included.add(i)) continue;
                result.put(fact);
                if (pass == 0) {
                    related.add(left);
                    related.add(right);
                }
            }
        }
        return result;
    }
}
