package io.mirofish.pocket;

import java.util.*;
import org.json.*;

/** Project-local ontology, aliases and source-anchored, overlapping document windows. */
final class Schema {
    static JSONArray strings(JSONArray input, int count, int width) throws JSONException {
        Set<String> unique = new LinkedHashSet<>();
        for (int i = 0; input != null && i < input.length() && unique.size() < count; i++) {
            Object item = input.get(i);
            if (!(item instanceof String)) continue;
            String value = ((String)item).trim();
            if (!value.isEmpty() && value.length() <= width) unique.add(value);
        }
        return new JSONArray(unique);
    }

    static String cut(String text, int from, int to) {
        int end = Math.min(to, text.length());
        if (from > 0 && from < text.length() && Character.isLowSurrogate(text.charAt(from))) from--;
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end++;
        return text.substring(from, end);
    }

    static int windows(JSONObject p) throws JSONException {
        return (p.getString("material").length() + 3999) / 4000;
    }

    static String sample(String text) {
        if (text.length() <= 10000) return text;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            int start = (text.length() - 1000) * i / 7;
            b.append(cut(text, start, start + 1000)).append("\n…\n");
        }
        return b.toString();
    }

    static void design(JSONObject p, String key) throws Exception {
        Studio.structured(p, key,
                "为材料设计图谱本体。只输出 JSON，types 是实体类型名数组，每个名称最多12字。"
                + "edges 是关系数组，每项有 fromKind、relation、toKind，类型必须来自 types。"
                + "aliases 是同一实体的别名数组，每项有 name 和 names 字符串数组，禁止推测不存在的别称。",
                new JSONObject().put("角色", p.getJSONArray("actors")), false, result -> ontology(p, result));
    }

    private static void ontology(JSONObject p, JSONObject result) throws JSONException {
        JSONArray types = strings(result.optJSONArray("types"), 24, 12);
        JSONArray edges = new JSONArray(), aliases = new JSONArray();
        JSONArray raw = result.getJSONArray("edges");
        Set<String> valid = new HashSet<>();
        for (int i = 0; i < types.length(); i++) valid.add(types.getString(i));
        for (int i = 0; i < Math.min(36, raw.length()); i++) {
            JSONObject e = raw.optJSONObject(i);
            if (e == null || !valid.contains(e.optString("fromKind")) || !valid.contains(e.optString("toKind"))) continue;
            String relation = Repair.cut(e.optString("relation").trim(), 40);
            if (relation.isEmpty()) continue;
            edges.put(new JSONObject().put("fromKind", e.getString("fromKind")).put("toKind", e.getString("toKind"))
                    .put("relation", relation));
        }
        if (edges.length() == 0) throw new JSONException("ontology");
        raw = result.optJSONArray("aliases");
        String material = p.getString("material");
        Set<String> assigned = new HashSet<>();
        for (int i = 0; raw != null && i < Math.min(32, raw.length()); i++) {
            JSONObject a = raw.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name").trim();
            if (name.isEmpty() || name.length() > 32 || !material.contains(name) || !assigned.add(name)) continue;
            JSONArray candidates = strings(a.optJSONArray("names"), 8, 32), names = new JSONArray();
            for (int j = 0; j < candidates.length(); j++) {
                String alias = candidates.getString(j);
                if (material.contains(alias) && assigned.add(alias)) names.put(alias);
            }
            if (names.length() > 0) aliases.put(new JSONObject().put("name", name).put("names", names));
        }
        p.put("ontology", new JSONObject().put("types", types).put("edges", edges).put("aliases", aliases));
        p.put("indexed", 0);
    }

    static List<String> variants(JSONObject p, String term) throws JSONException {
        List<String> result = new ArrayList<>();
        result.add(term);
        if (!p.has("ontology") || term.isEmpty()) return result;
        JSONArray groups = p.getJSONObject("ontology").getJSONArray("aliases");
        for (int i = 0; i < groups.length(); i++) {
            JSONObject group = groups.getJSONObject(i);
            List<String> names = new ArrayList<>();
            names.add(group.getString("name"));
            JSONArray aliases = group.getJSONArray("names");
            for (int j = 0; j < aliases.length(); j++) names.add(aliases.getString(j));
            for (String name : names) if (term.contains(name)) {
                result.addAll(names);
                break;
            }
        }
        return result;
    }

    static void extract(JSONObject p, String key) throws Exception {
        int index = p.getInt("indexed");
        String material = p.getString("material");
        String block = cut(material, Math.max(0, index * 4000 - 180), (index + 1) * 4000);
        JSONObject schema = p.getJSONObject("ontology");
        Studio.structured(p, key,
                "从当前资料块按本体抽取关系。只返回 JSON 对象，facts 为数组。每项含 from、to、fromKind、toKind、relation、quote。"
                + "关系及两端类型必须符合本体。quote 必须是含两端实体原名的逐字引文，最多180字。最多16项，缺少证据时返回空数组。",
                new JSONObject().put("资料", block).put("本体", schema), false, out -> facts(p, out, index, block));
    }

    private static void facts(JSONObject p, JSONObject out, int index, String block) throws JSONException {
        String material = p.getString("material");
        JSONObject schema = p.getJSONObject("ontology");
        JSONArray raw = out.getJSONArray("facts"), graph = p.getJSONArray("graph"), types = schema.getJSONArray("edges");
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < graph.length(); i++) seen.add(signature(graph.getJSONObject(i)));
        for (int i = 0; i < Math.min(16, raw.length()); i++) {
            JSONObject r = raw.optJSONObject(i);
            if (r == null) continue;
            String a = r.optString("from").trim(), b = r.optString("to").trim(), quote = r.optString("quote").trim();
            if (a.isEmpty() || b.isEmpty() || a.equals(b) || Math.max(a.length(), b.length()) > 32
                    || quote.length() > 180 || !quote.contains(a) || !quote.contains(b) || !block.contains(quote)) continue;
            for (int j = 0; j < types.length(); j++) {
                JSONObject t = types.getJSONObject(j);
                if (!t.getString("fromKind").equals(r.optString("fromKind")) || !t.getString("toKind").equals(r.optString("toKind"))
                        || !t.getString("relation").equals(r.optString("relation"))) continue;
                JSONObject fact = new JSONObject(t.toString()).put("from", a).put("to", b).put("round", 0)
                        .put("origin", "资料摘录").put("quote", quote).put("block", index + 1)
                        .put("offset", material.indexOf(quote, Math.max(0, index * 4000 - 181)));
                if (seen.add(signature(fact))) graph.put(fact);
                break;
            }
        }
        p.put("indexed", index + 1);
    }

    private static String signature(JSONObject e) {
        return e.optString("from") + "|" + e.optString("relation") + "|" + e.optString("to") + "|" + e.optString("quote");
    }
}
