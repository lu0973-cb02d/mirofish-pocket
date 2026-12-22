package io.mirofish.pocket;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Typed local tools. A proposed query can only read this project's public data. */
final class Research {
    static JSONObject collect(JSONObject project, JSONObject section) throws JSONException {
        JSONObject source = new Social(project, -1).context(project);
        JSONArray events = source.getJSONArray("公开记录");
        JSONArray actors = source.getJSONArray("关系图");
        JSONArray selected = new JSONArray(), stats = new JSONArray();
        String query = section.getString("query");
        List<Integer> hits = new ArrayList<>();
        int[] comments = new int[actors.length()];
        int[] shares = new int[actors.length()];
        int[] reactions = new int[actors.length()];
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            int author = i % actors.length();
            if (event.getInt("回复") > 0) comments[author]++;
            String type = event.optString("动态类型");
            if ("quote".equals(type) || "repost".equals(type)) shares[author]++;
            reactions[author] += event.getInt("传播分");
            if (event.getString("角色").contains(query) || event.getString("论坛").contains(query)
                    || event.optString("动态").contains(query)) hits.add(i);
        }
        for (int i = 0; i < actors.length(); i++) {
            stats.put(new JSONObject().put("角色", actors.getJSONObject(i).getString("name"))
                    .put("论坛回复", comments[i]).put("转发及引用", shares[i]).put("传播分", reactions[i]));
        }
        // Include both ends of a reply or quote and retain original record numbers.
        boolean[] include = new boolean[events.length()];
        for (int i : hits) {
            include[i] = true;
            JSONObject row = events.getJSONObject(i);
            for (String field : new String[]{"回复", "关联"}) {
                int parent = row.optInt(field);
                if (parent > 0) include[parent - 1] = true;
            }
        }
        for (int i = 0; i < events.length(); i++) {
            if (include[i] || hits.isEmpty()) selected.put(events.getJSONObject(i));
        }
        return source.put("相似记录", Retrieval.rank(events, query))
                .put("图谱证据", Knowledge.lookup(project, query))
                .put("公开记录", selected).put("命中数量", hits.size())
                .put("全局统计", stats).put("当前章节", section);
    }

    static JSONArray outline(String response) throws JSONException {
        JSONArray plan = Studio.parse(response).getJSONArray("sections");
        if (plan.length() != 3) throw new JSONException("sections");
        JSONArray clean = new JSONArray();
        for (int i = 0; i < 3; i++) {
            JSONObject item = plan.getJSONObject(i);
            clean.put(new JSONObject().put("title", Studio.text(item, "title", 48))
                    .put("query", Studio.text(item, "query", 32)));
        }
        return clean;
    }

    static void write(JSONObject project, String key) throws Exception {
        if (!project.has("plan")) {
            String response = Studio.ask(project, key,
                    "为推演报告规划恰好三节，分别覆盖关键转折、观点传播、风险与验证。每节指定一个在公开记录中出现的角色全名或关键词用于检索。"
                    + "只输出 JSON，格式为 {\"sections\":[{\"title\":\"章节标题\",\"query\":\"检索词\"}]}。",
                    new Social(project, -1).context(project), true);
            project.put("plan", outline(response)).put("sections", new JSONArray());
            return;
        }
        JSONArray plan = project.getJSONArray("plan"), sections = project.getJSONArray("sections");
        JSONObject current = plan.getJSONObject(sections.length());
        JSONObject evidence = collect(project, current).put("报告提纲", plan);
        JSONArray trace = project.optJSONArray("trace");
        if (trace == null) trace = new JSONArray();
        int number = sections.length() + 1;
        JSONArray observations = new JSONArray();
        for (int i = 0; i < trace.length(); i++) {
            JSONObject item = trace.getJSONObject(i);
            if (item.getInt("section") == number) observations.put(item);
        }
        evidence.put("补查结果", observations);
        boolean more = project.optBoolean("tools") && trace.length() < 2;
        String options = more ? "如需补查，可只输出一个JSON对象，tool为记录或图谱，query为短关键词，"
                + "例如 {\"tool\":\"记录\",\"query\":\"关键词\"}。已有证据足够时直接写正文。" : "";
        String[] focus = {"比较最早和最新的行动，指出一个转折。只有一轮时明确尚无法判断变化。",
                "只分析谁回复或传播了谁的观点，若无人互动就指出传播证据不足。",
                "只写一个未解决的风险和可测量的验证方法，不预测结果。"};
        JSONArray previous = new JSONArray();
        for (int i = 0; i < sections.length(); i++) {
            String body = sections.getJSONObject(i).getString("text");
            previous.put(body.substring(0, Math.min(180, body.length())));
        }
        evidence.put("前文摘要", previous);
        String text = Studio.ask(project, key, focus[number - 1]
                + "不要复述前文。用 #编号 引用相关公开记录，例如 #1。禁止编造数据。只写正文，中文120字以内。" + options, evidence, true);
        if (project.optBoolean("tools") && (text.trim().startsWith("{") || text.trim().startsWith("```json"))) {
            JSONObject call = Studio.parse(text);
            String tool = Studio.text(call, "tool", 8), query = Studio.text(call, "query", 32);
            if (!more || !(tool.equals("记录") || tool.equals("图谱"))) throw new JSONException("tool");
            JSONArray result = tool.equals("图谱") ? Knowledge.lookup(project, query)
                    : Retrieval.rank(new Social(project, -1).context(project).getJSONArray("公开记录"), query);
            trace.put(new JSONObject().put("section", number).put("tool", tool).put("query", query)
                    .put("count", result.length()).put("results", result));
            project.put("trace", trace);
            return;
        }
        sections.put(ReportEvidence.section(evidence, sections, text).put("title", current.getString("title"))
                .put("query", current.getString("query")).put("hits", evidence.getInt("命中数量")));
        if (sections.length() == plan.length()) {
            StringBuilder report = new StringBuilder();
            for (int i = 0; i < sections.length(); i++) {
                JSONObject part = sections.getJSONObject(i);
                report.append(part.getString("title")).append("\n\n").append(part.getString("text")).append("\n\n");
                if (part.has("sourceNote")) report.append(part.getString("sourceNote")).append("\n\n");
            }
            project.put("report", report.toString().trim());
        }
    }
}
