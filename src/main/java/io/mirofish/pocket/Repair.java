package io.mirofish.pocket;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Salvages paid answers that miss the requested format. Every correction is noted in Chinese. */
final class Repair {
    private static final Map<String, String> TYPES = new HashMap<>();

    static {
        String[] names = {
            "post 发帖 发布 发动态 发贴 publish create tweet", "pass 不发言 不行动 跳过 沉默 观望 无 none skip idle nothing do_nothing",
            "like 点赞 赞 upvote_post favorite", "repost 转发 retweet reshare share", "quote 引用 引用转发 quote_post",
            "follow 关注", "unfollow 取消关注 取关", "mute 静音 屏蔽 block", "unmute 取消静音 解除静音 unblock",
            "comment 评论 回复 reply respond", "vote 投票 upvote downvote", "search 搜索 查找", "user 用户 查看用户 profile",
            "trend 热门 趋势 热点 trending hot", "refresh 刷新"};
        for (String line : names) {
            String[] words = line.split(" ");
            for (String word : words) TYPES.put(word, words[0]);
        }
    }

    /** Null when the word is not recognised. */
    static String type(String raw) { return TYPES.get(raw.trim().toLowerCase(Locale.ROOT)); }

    static String cut(String text, int max) {
        if (text.length() <= max) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }

    static boolean has(JSONObject answer, String field) {
        Object value = answer.opt(field);
        return value instanceof String || value instanceof Number;
    }

    /** Trimmed text, empty when missing, shortened when too long. */
    static String text(JSONObject answer, String field, int max, String label, JSONArray fixed) {
        if (!has(answer, field)) return "";
        String text = String.valueOf(answer.opt(field)).trim();
        if (text.length() <= max) return text;
        fixed.put(label + "过长，已截短");
        return cut(text, max);
    }

    /** Accepts "12" and "#12" as numbers; null for anything else. */
    static Integer integer(Object value) {
        if (value instanceof Number) return ((Number) value).intValue();
        if (!(value instanceof String)) return null;
        String text = ((String) value).trim();
        return text.matches("[#＃+]?-?[0-9]{1,9}") ? Integer.valueOf(text.replaceAll("[#＃+]", "")) : null;
    }

    /** Missing means 0; unreadable values are noted. */
    static int number(JSONObject answer, String field, String label, JSONArray fixed) {
        Object value = answer.opt(field);
        if (value == null || value == JSONObject.NULL || "".equals(value)) return 0;
        Integer number = integer(value);
        if (number != null) return number;
        fixed.put(label + "不是数字，按 0 处理");
        return 0;
    }
}
