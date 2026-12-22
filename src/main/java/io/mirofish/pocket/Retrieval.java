package io.mirofish.pocket;

import java.util.*;
import org.json.*;

/** Project-local sparse TF-IDF, using code points and adjacent pairs for unsegmented text. */
final class Retrieval {
    private static Map<String, Integer> terms(String text) {
        Map<String, Integer> counts = new HashMap<>();
        String previous = "";
        for (int c : text.toLowerCase(Locale.ROOT).codePoints().toArray()) {
            if (!Character.isLetterOrDigit(c)) {
                previous = "";
                continue;
            }
            String token = new String(Character.toChars(c));
            counts.merge(token, 1, Integer::sum);
            if (!previous.isEmpty()) counts.merge(previous + token, 1, Integer::sum);
            previous = token;
        }
        return counts;
    }

    private static double weight(int count, int frequency, int total) {
        return (1 + Math.log(count)) * (1 + Math.log((total + 1.0) / (frequency + 1)));
    }

    static JSONArray rank(JSONArray records, String query) throws JSONException {
        Map<String, Integer> df = new HashMap<>(), q = terms(query);
        List<Map<String, Integer>> docs = new ArrayList<>();
        int n = records.length();
        for (int i = 0; i < n; i++) {
            JSONObject row = records.getJSONObject(i);
            Map<String, Integer> doc = terms(row.optString("角色") + " " + row.optString("论坛") + " " + row.optString("动态")
                    + " " + row.optString("备忘") + " " + row.optString("资料摘录"));
            docs.add(doc);
            for (String term : doc.keySet()) df.merge(term, 1, Integer::sum);
        }
        double[] scores = new double[n];
        List<Integer> order = new ArrayList<>();
        // The query norm is constant across records, so omit it when sorting.
        for (int i = 0; i < n; i++) {
            double dot = 0, norm = 0;
            for (Map.Entry<String, Integer> term : docs.get(i).entrySet()) {
                String t = term.getKey();
                double w = weight(term.getValue(), df.get(t), n);
                norm += w * w;
                if (q.containsKey(t)) dot += w * weight(q.get(t), df.get(t), n);
            }
            if (dot > 0) {
                scores[i] = dot / Math.sqrt(norm);
                order.add(i);
            }
        }
        order.sort((a, b) -> Double.compare(scores[b], scores[a]));
        JSONArray results = new JSONArray();
        for (int i : order.subList(0, Math.min(5, order.size()))) results.put(records.getJSONObject(i));
        return results;
    }
}
