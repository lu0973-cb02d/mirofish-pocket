package io.mirofish.pocket;

import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.*;

final class ReportEvidence {
    private static final Pattern REFERENCE = Pattern.compile("[#＃] *([0-9]+)");

    private static Set<String> pairs(String text) {
        String clean = text.replaceAll("[^\\p{L}\\p{N}]", "");
        Set<String> result = new HashSet<>();
        for (int i = 1; i < clean.length(); i++) result.add(clean.substring(i - 1, i + 1));
        return result;
    }

    private static boolean repeats(String text, JSONArray sections) throws JSONException {
        Set<String> current = pairs(text);
        for (int i = 0; i < sections.length(); i++) {
            String old = sections.getJSONObject(i).getString("text");
            if (old.trim().equals(text.trim())) return true;
            if (current.size() < 18) continue;
            Set<String> prior = pairs(old);
            int sum = current.size() + prior.size();
            prior.retainAll(current);
            if (2 * prior.size() >= 0.75 * sum) return true;
        }
        return false;
    }

    private static void index(Map<String, JSONObject> rows, JSONArray data) throws JSONException {
        for (int i = 0; i < data.length(); i++) {
            JSONObject row = data.getJSONObject(i);
            rows.put(row.getString("编号"), row);
        }
    }

    /** Citations are checked against every public record, not only those the model was shown. */
    static JSONObject section(JSONObject evidence, JSONArray records, JSONArray sections, String text) throws JSONException {
        Map<String, JSONObject> rows = new LinkedHashMap<>();
        index(rows, evidence.getJSONArray("相似记录"));
        index(rows, evidence.getJSONArray("公开记录"));
        JSONArray tools = evidence.getJSONArray("补查结果");
        for (int i = 0; i < tools.length(); i++) {
            JSONObject tool = tools.getJSONObject(i);
            if ("记录".equals(tool.getString("tool")) || "洞察".equals(tool.getString("tool"))) index(rows, tool.getJSONArray("results"));
        }

        Map<String, JSONObject> known = new LinkedHashMap<>(rows);
        index(known, records);

        boolean duplicate = repeats(text, sections);
        JSONArray ids = new JSONArray();
        Set<String> used = new HashSet<>();
        StringBuffer body = new StringBuffer();
        Matcher matcher = REFERENCE.matcher(duplicate ? "" : text);
        while (matcher.find()) {
            String id = matcher.group(1);
            boolean found = known.containsKey(id);
            if (found && used.add(id)) ids.put(Integer.parseInt(id));
            matcher.appendReplacement(body, found ? "#" + id : "〔未找到对应记录〕");
        }
        matcher.appendTail(body);
        if (duplicate) body.append("本节与前文高度重复，已略去重复正文。请核对下方模拟记录。");
        boolean recommended = ids.length() == 0;
        if (recommended) {
            for (JSONObject row : rows.values()) {
                ids.put(row.getInt("编号"));
                if (ids.length() == 3) break;
            }
        }
        StringBuilder note = new StringBuilder(recommended ? "本机选取的参考记录（非模型引用）" : "模型引用的模拟记录");
        for (int i = 0; i < ids.length(); i++) {
            JSONObject row = known.get(ids.getString(i));
            String excerpt = row.optString("动态").trim();
            if (excerpt.isEmpty()) excerpt = row.getString("论坛");
            if (excerpt.codePointCount(0, excerpt.length()) > 70)
                excerpt = excerpt.substring(0, excerpt.offsetByCodePoints(0, 70)) + "…";
            note.append("\n#").append(ids.getInt(i)).append(" · 第 ").append(row.getInt("轮次"))
                    .append(" 轮 · ").append(row.getString("角色")).append(" · ").append(excerpt);
        }
        if (ids.length() == 0) note = new StringBuilder("没有匹配的公开行动，请勿据此推断现实结果。");
        return new JSONObject().put("text", body.toString()).put("sourceNote", note.toString())
                .put("sources", ids).put("suggested", recommended).put("duplicate", duplicate);
    }
}
