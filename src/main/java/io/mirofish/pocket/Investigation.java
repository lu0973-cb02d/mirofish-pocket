package io.mirofish.pocket;

import java.util.*;
import org.json.*;

/** Each model-selected tool runs against one project. Interviews use a separate saved step. */
final class Investigation {
    static int remaining(JSONObject p, JSONArray trace) {
        int limit = p.optInt("budget", p.optBoolean("tools") ? 2 : 0);
        return limit - p.optInt("toolSpent", trace.length());
    }

    static String options(int left) {
        if (left < 1) return "";
        return "如需补查，只返回一项 JSON，例如 {\"tool\":\"记录\",\"query\":\"短关键词\"}。"
                + "可用工具为记录、图谱、全景、洞察、原文。全景含历史关系，洞察可用 queries 字符串数组拆分最多三项。"
                + (left >= 2 ? "还可用采访，actor 填角色全名，query 填采访问题。" : "")
                + "不需要工具时直接写正文。";
    }

    static JSONObject chat(JSONObject p, String key, JSONObject context) throws Exception {
        // Isolated tool ledger. Never replace saved report progress or expose prior private conversations.
        JSONObject workspace = new JSONObject();
        for (String field : new String[]{"actors", "events", "news", "material", "title", "graph",
                "model", "url", "size", "ontology", "scheduledMode", "advanced"}) {
            if (p.has(field)) workspace.put(field, p.get(field));
        }
        JSONArray trace = new JSONArray();
        workspace.put("budget", 2).put("trace", trace);
        for (int i = 0; i < 3; i++) {
            int left = remaining(workspace, trace);
            String response = Studio.ask(p, key, "作为报告分析师直接回答问题，引用记录编号，明确区分模拟结果和事实。"
                    + options(left), context.put("补查结果", trace), true);
            if (!response.startsWith("{") && !response.startsWith("```json"))
                return new JSONObject().put("answer", Repair.cut(response, Research.LONGEST)).put("trace", trace);
            call(workspace, trace, 0, Studio.parse(response));
            if (workspace.has("pendingInterview")) interview(workspace, key);
        }
        throw new JSONException("analyst budget");
    }

    static void interview(JSONObject p, String key) throws Exception {
        JSONObject job = p.getJSONObject("pendingInterview");
        int id = job.getInt("actor");
        String question = job.getString("query");
        JSONObject data = new Social(p, id).context(p, question);
        String answer = Repair.cut(Studio.ask(p, key, "作为指定角色接受采访，只根据参与过的模拟回答。不要透露私人备忘。限200字。",
                data.put("采访提问", question), true), Research.LONGEST);
        JSONArray result = new JSONArray().put(new JSONObject()
                .put("角色", p.getJSONArray("actors").getJSONObject(id).getString("name")).put("回答", answer));
        p.getJSONArray("trace").put(job.put("results", result).put("count", 1));
        p.put("toolSpent", p.getInt("toolSpent") + 1);
        p.remove("pendingInterview");
    }

    static void call(JSONObject p, JSONArray trace, int number, JSONObject call) throws Exception {
        int left = remaining(p, trace);
        if (left < 1) throw new JSONException("tool budget");
        String tool = Studio.text(call, "tool", 8);
        String query = Studio.text(call, "query", tool.equals("采访") ? 300 : 64);
        JSONObject item = new JSONObject().put("time", System.currentTimeMillis()).put("section", number).put("tool", tool).put("query", query);
        JSONArray results = new JSONArray();
        int spent = p.optInt("toolSpent", trace.length()) + 1;
        switch (tool) {
            case "采访":
                if (left < 2) throw new JSONException("interview budget");
                JSONArray actors = p.getJSONArray("actors");
                int actor = -1;
                for (int i = 0; i < actors.length(); i++)
                    if (actors.getJSONObject(i).getString("name").equals(call.optString("actor"))) actor = i;
                if (actor < 0) throw new JSONException("unknown actor");
                p.put("pendingInterview", item.put("actor", actor));
                break;
            case "图谱":
                results = Knowledge.lookup(p, query);
                break;
            case "全景":
                JSONArray graph = p.getJSONArray("graph");
                int historical = 0;
                for (int i = 0; i < graph.length(); i++) if (graph.getJSONObject(i).has("until")) historical++;
                results.put(new JSONObject().put("关系总数", graph.length()).put("失效关系数", historical)
                        .put("匹配关系", Knowledge.lookup(p, query)).put("事件时间线", p.getJSONArray("news")));
                break;
            case "原文":
                String material = p.getString("material");
                for (String term : Schema.variants(p, query)) {
                    for (int at = material.indexOf(term); at >= 0 && results.length() < 6;
                            at = material.indexOf(term, at + term.length())) {
                        results.put(new JSONObject().put("位置", at)
                                .put("资料摘录", Schema.cut(material, Math.max(0, at - 80), at + term.length() + 80)));
                    }
                }
                if (results.length() == 0) results = SourceIndex.search(p, query);
                break;
            case "洞察": case "记录":
                JSONArray records = new Social(p, -1).context(p).getJSONArray("公开记录");
                JSONArray queries = tool.equals("洞察") ? Schema.strings(call.optJSONArray("queries"), 3, 48) : new JSONArray();
                if (queries.length() == 0) queries.put(query);
                Set<Integer> seen = new HashSet<>();
                for (int i = 0; i < queries.length(); i++) {
                    String terms = String.join(" ", Schema.variants(p, queries.getString(i)));
                    JSONArray matches = Retrieval.rank(records, terms);
                    for (int j = 0; j < matches.length(); j++) {
                        JSONObject match = matches.getJSONObject(j);
                        if (seen.add(match.getInt("编号"))) results.put(match);
                    }
                }
                item.put("queries", queries);
                break;
            default: throw new JSONException("unknown tool");
        }
        if (!tool.equals("采访")) trace.put(item.put("count", results.length()).put("results", results));
        p.put("trace", trace).put("toolSpent", spent);
    }
}
