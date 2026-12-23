package io.mirofish.pocket;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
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
            int author = (event.getInt("编号") - 1) % actors.length();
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
        java.util.Set<Integer> include = new java.util.HashSet<>();
        for (int i : hits) {
            include.add(events.getJSONObject(i).getInt("编号"));
            JSONObject row = events.getJSONObject(i);
            for (String field : new String[]{"回复", "关联"}) {
                int parent = row.optInt(field);
                if (parent > 0) include.add(parent);
            }
        }
        for (int i = 0; i < events.length(); i++) {
            if (include.contains(events.getJSONObject(i).getInt("编号")) || hits.isEmpty()) selected.put(events.getJSONObject(i));
        }
        if (project.has("ontology")) source.put("相关原文", SourceIndex.search(project, query));
        return source.put("相似记录", Retrieval.rank(events, String.join(" ", Schema.variants(project, query))))
                .put("图谱证据", Knowledge.lookup(project, query))
                .put("公开记录", selected).put("命中数量", hits.size())
                .put("全局统计", stats).put("当前章节", section);
    }

    static final int SAMPLE = 48, LONGEST = 4000;

    /**
     * At most SAMPLE records for one prompt: up to half are those that drew most reaction, then the
     * earliest and latest few, then an even spread over the rest. Kept in record order.
     */
    static JSONArray sample(JSONArray records) throws JSONException {
        int n = records.length();
        if (n <= SAMPLE) return records;
        Map<Integer, Integer> replies = new HashMap<>();
        for (int i = 0; i < n; i++) replies.merge(records.getJSONObject(i).optInt("回复"), 1, Integer::sum);
        int[] score = new int[n];
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            JSONObject row = records.getJSONObject(i);
            score[i] = row.optInt("传播分") + Math.abs(row.optInt("论坛得票")) + replies.getOrDefault(row.getInt("编号"), 0);
            if (score[i] > 0) order.add(i);
        }
        order.sort((a, b) -> Integer.compare(score[b], score[a]));
        TreeSet<Integer> chosen = new TreeSet<>(order.subList(0, Math.min(SAMPLE / 2, order.size())));
        for (int i = 0; i < 4; i++) {
            chosen.add(i);
            chosen.add(n - 1 - i);
        }
        List<Integer> rest = new ArrayList<>();
        for (int i = 0; i < n; i++) if (!chosen.contains(i)) rest.add(i);
        // Record numbers follow rounds, so even steps through them cover the rounds evenly.
        int wanted = SAMPLE - chosen.size();
        for (int i = 0; i < wanted; i++) chosen.add(rest.get((int) ((long) i * rest.size() / wanted)));
        JSONArray sample = new JSONArray();
        for (int i : chosen) sample.put(records.get(i));
        return sample;
    }

    private static JSONArray records(JSONObject project) throws JSONException {
        return new Social(project, -1).context(project).getJSONArray("公开记录");
    }

    /** Surplus sections are dropped; missing ones get a default title and the busiest speakers. */
    static JSONArray outline(JSONObject answer, JSONObject project) throws JSONException {
        JSONArray plan = answer.getJSONArray("sections");
        Map<String, Integer> spoken = new LinkedHashMap<>();
        JSONArray records = records(project), actors = project.getJSONArray("actors");
        for (int i = 0; i < records.length(); i++) spoken.merge(records.getJSONObject(i).getString("角色"), 1, Integer::sum);
        List<String> speakers = new ArrayList<>(spoken.keySet());
        speakers.sort((a, b) -> Integer.compare(spoken.get(b), spoken.get(a)));
        for (int i = 0; i < actors.length(); i++) speakers.add(actors.getJSONObject(i).getString("name"));
        String[] titles = {"关键转折", "观点传播", "风险与验证"};
        JSONArray clean = new JSONArray();
        for (int i = 0; i < 3; i++) {
            JSONObject item = plan.optJSONObject(i);
            if (item == null) item = new JSONObject();
            JSONArray fixed = new JSONArray();
            String title = Repair.text(item, "title", 48, "标题", fixed), query = Repair.text(item, "query", 48, "检索词", fixed);
            if (title.isEmpty()) {
                title = titles[i];
                fixed.put("缺少标题，已用默认标题");
            }
            if (query.isEmpty()) {
                query = speakers.get(i % speakers.size());
                fixed.put("缺少检索词，已用发言最多的角色名");
            }
            JSONObject section = new JSONObject().put("title", title).put("query", query);
            if (fixed.length() > 0) section.put("fixed", fixed);
            clean.put(section);
        }
        return clean;
    }

    private static JSONObject sampling(JSONArray records) throws JSONException {
        return new JSONObject().put("total", records.length()).put("used", Math.min(SAMPLE, records.length()));
    }

    /** Tells the reader what the report rests on. */
    private static String basis(JSONObject project) throws JSONException {
        JSONObject sampling = project.optJSONObject("sampling");
        if (sampling == null) project.put("sampling", sampling = sampling(records(project)));
        int total = sampling.getInt("total"), used = sampling.getInt("used");
        StringBuilder note = new StringBuilder("依据说明：共 ").append(total).append(" 条公开记录。规划提纲时参考了")
                .append(total <= SAMPLE ? "全部 " + total + " 条" : "其中 " + used + " 条（互动最多的优先）")
                .append("；写各节时按关键词检索全部记录。");
        JSONArray log = project.optJSONArray("modelLog"), events = project.getJSONArray("events");
        int switches = 0, fixed = 0;
        for (int i = 1; log != null && i < log.length(); i++) {
            JSONObject entry = log.getJSONObject(i);
            if (entry.optInt("from") > 0 || entry.optInt("sections") > 0) switches++;
        }
        for (int i = 0; i < events.length(); i++) if (events.getJSONObject(i).has("fixed")) fixed++;
        if (switches > 0) note.append("本项目中途换过 ").append(switches).append(" 次模型，没有标明模型的内容出自最初的 ")
                .append(log.getJSONObject(0).getString("model")).append("。");
        if (fixed > 0) note.append("其中 ").append(fixed).append(" 条记录的模型回答经过自动修正。");
        return note.toString();
    }

    static void write(JSONObject project, String key) throws Exception {
        if (project.has("pendingInterview")) {
            Investigation.interview(project, key);
            return;
        }
        if (!project.has("plan")) {
            JSONObject context = new Social(project, -1).context(project);
            JSONObject sampling = sampling(context.getJSONArray("公开记录"));
            Studio.structured(project, key,
                    "为推演报告规划恰好三节，分别覆盖关键转折、观点传播、风险与验证。每节指定一个在公开记录中出现的角色全名或关键词用于检索。"
                    + "只输出 JSON，格式为 {\"sections\":[{\"title\":\"章节标题\",\"query\":\"检索词\"}]}。",
                    context, true, answer -> project.put("plan", outline(answer, project)).put("sections", new JSONArray())
                            .put("sampling", sampling));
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
        String options = observations.length() >= 5 ? "" : Investigation.options(Investigation.remaining(project, trace));
        String[] focus = {"比较最早和最新的行动，指出一个转折。只有一轮时明确尚无法判断变化。",
                "只分析谁回复或传播了谁的观点，若无人互动就指出传播证据不足。",
                "只写一个未解决的风险和可测量的验证方法，不预测结果。"};
        JSONArray previous = new JSONArray();
        for (int i = 0; i < sections.length(); i++) {
            String body = sections.getJSONObject(i).getString("text");
            previous.put(Repair.cut(body, 180));
        }
        evidence.put("前文摘要", previous);
        String text = Studio.ask(project, key, focus[number - 1]
                + "不要复述前文。用 #编号 引用相关公开记录，例如 #1。禁止编造数据。只写正文，中文120字以内。" + options, evidence, true);
        if (project.optBoolean("tools") && (text.trim().startsWith("{") || text.trim().startsWith("```json"))) {
            if (observations.length() >= 5) throw new JSONException("section budget");
            Investigation.call(project, trace, number, Studio.parse(text));
            return;
        }
        sections.put(Studio.signed(project, ReportEvidence.section(evidence, records(project), sections, Repair.cut(text, LONGEST))
                .put("title", current.getString("title")).put("query", current.getString("query")).put("hits", evidence.getInt("命中数量"))));
        if (sections.length() == plan.length()) {
            StringBuilder report = new StringBuilder();
            for (int i = 0; i < sections.length(); i++) {
                JSONObject part = sections.getJSONObject(i);
                report.append(part.getString("title"));
                if (part.has("model")) report.append("（模型 ").append(part.getString("model")).append("）");
                report.append("\n\n").append(part.getString("text")).append("\n\n");
                if (part.has("sourceNote")) report.append(part.getString("sourceNote")).append("\n\n");
            }
            project.put("report", report.append(basis(project)).toString());
        }
    }
}
