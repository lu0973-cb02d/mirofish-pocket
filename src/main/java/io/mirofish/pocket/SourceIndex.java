package io.mirofish.pocket;

import java.util.*;
import org.json.*;

/** Expand terms through the source graph, then rank source passages locally.
 * Never include later simulated actions or other agents' memory in the source index. */
final class SourceIndex {
    static JSONArray search(JSONObject p, String query) throws JSONException {
        String material = p.getString("material");
        List<String> variants = Schema.variants(p, query);
        Set<String> direct = new LinkedHashSet<>(), neighbors = new LinkedHashSet<>();
        JSONArray edges = p.getJSONArray("graph");
        for (int i = 0; i < edges.length(); i++) {
            JSONObject edge = edges.getJSONObject(i);
            if (!edge.has("offset")) continue;
            String from = edge.getString("from"), to = edge.getString("to");
            for (String term : variants) {
                if (term.contains(from) || term.contains(to) || term.contains(edge.getString("relation"))) {
                    direct.add(from);
                    direct.add(to);
                    break;
                }
            }
        }
        for (int i = 0; i < edges.length() && neighbors.size() < 12; i++) {
            JSONObject edge = edges.getJSONObject(i);
            if (!edge.has("offset")) continue;
            String from = edge.getString("from"), to = edge.getString("to");
            if (direct.contains(from)) neighbors.add(to);
            if (direct.contains(to)) neighbors.add(from);
        }
        JSONArray passages = new JSONArray();
        for (int start = 0; start < material.length(); start += 450) {
            int offset = Math.max(0, start - 50);
            if (Character.isLowSurrogate(material.charAt(offset))) offset--;
            String content = Schema.cut(material, offset, start + 450);
            passages.put(new JSONObject().put("位置", offset).put("资料摘录", content));
        }
        String expanded = String.join(" ", variants) + " " + query + " " + String.join(" ", direct)
                + " " + String.join(" ", neighbors);
        return Retrieval.rank(passages, expanded);
    }
}
