package com.ncepu.rag.title;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 标题规则引擎（Level 1 / Level 4）。
 *
 * <p>只有一件事：把首问压成 4~16 字的名词短语。命中就完全不用调模型；
 * 没命中返回 null，交给 Level 2；Level 2 也失败时用 {@link #fallback} 截断。
 *
 * <p>词典刻意写死而不是从手册抽：标题是高频路径，确定性比覆盖率重要；
 * 漏掉的词会让 Level 2 兜住，不会出错。
 */
public final class TitleRules {

    private TitleRules() {
    }

    /** 客套/口头语前缀，按长度倒序（先删长的）。 */
    private static final List<String> PREFIXES = List.of(
            "我想知道", "我想问一下", "我想问", "想问一下", "想问", "请问一下", "请问",
            "帮忙看看", "帮我看看", "帮我查一下", "帮我查", "能不能告诉我", "能不能",
            "可以告诉我", "麻烦问一下", "麻烦", "你好", "您好");

    /** 语气词与标点。 */
    private static final List<String> TAILS = List.of(
            "呢", "吗", "啊", "呀", "吧", "嘛", "？", "?", "。", "！", "!", "，", ",", "、");

    /** 实体词 → 规范名；按长度倒序匹配，避免“专业”先于“转专业”。 */
    private static final Map<String, String> ENTITIES = buildEntities();

    /** 意图词 → 标题后缀。 */
    private static final Map<String, String> INTENTS = buildIntents();

    private static Map<String, String> buildEntities() {
        Map<String, String> map = new LinkedHashMap<>();
        String[] words = {
                "转专业", "双学位", "辅修", "休学", "复学", "退学", "保留学籍",
                "奖学金", "助学金", "助学贷款", "勤工助学", "困难补助",
                "图书馆", "自习室", "宿舍", "食堂", "校园卡", "校园网", "网络",
                "选课", "补考", "重修", "考试", "成绩", "绩点", "学分",
                "毕业", "学位", "论文", "答辩", "实习", "保研", "考研",
                "请假", "销假", "医疗", "医保", "体检", "心理", "社团",
                "缴费", "学费", "住宿费", "报到", "入学", "军训", "户籍", "档案"
        };
        for (String w : words) {
            map.put(w, w);
        }
        return map;
    }

    private static Map<String, String> buildIntents() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("什么条件", "条件");
        map.put("哪些条件", "条件");
        map.put("需要什么", "条件");
        map.put("要求", "条件");
        map.put("资格", "条件");
        map.put("几点", "时间");
        map.put("什么时候", "时间");
        map.put("什么时间", "时间");
        map.put("多久", "时间");
        map.put("时间", "时间");
        map.put("怎么申请", "申请流程");
        map.put("如何申请", "申请流程");
        map.put("怎么办理", "办理流程");
        map.put("怎么办", "办理流程");
        map.put("流程", "流程");
        map.put("怎么", "流程");
        map.put("如何", "流程");
        map.put("材料", "材料");
        map.put("带什么", "材料");
        map.put("在哪", "地点");
        map.put("地点", "地点");
        map.put("多少钱", "费用");
        map.put("费用", "费用");
        map.put("规定", "规定");
        return map;
    }

    /**
     * Level 1：命中返回标题，未命中返回 null。
     */
    public static String suggest(String question, int maxChars) {
        String cleaned = clean(question);
        if (cleaned.isEmpty()) {
            return null;
        }
        String entity = null;
        for (Map.Entry<String, String> e : ENTITIES.entrySet()) {
            if (cleaned.contains(e.getKey())) {
                entity = e.getValue();
                break;
            }
        }
        if (entity == null) {
            return null;
        }
        String intent = null;
        for (Map.Entry<String, String> e : INTENTS.entrySet()) {
            if (cleaned.contains(e.getKey())) {
                intent = e.getValue();
                break;
            }
        }
        String title = intent == null ? entity : entity + intent;
        return validate(title, maxChars);
    }

    /**
     * Level 4：清理首问并截断；空内容返回 {@code 新对话}。
     */
    public static String fallback(String question, int maxChars) {
        String cleaned = clean(question);
        if (cleaned.isEmpty()) {
            return "新对话";
        }
        int limit = Math.max(1, maxChars);
        int cp = cleaned.codePointCount(0, cleaned.length());
        if (cp <= limit) {
            return cleaned;
        }
        int end = cleaned.offsetByCodePoints(0, limit);
        return cleaned.substring(0, end);
    }

    /** 去掉客套前后缀、标点与多余空白。 */
    public static String clean(String question) {
        if (question == null) {
            return "";
        }
        String s = question.replace('\n', ' ').replace('\r', ' ').trim();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String p : PREFIXES) {
                if (s.startsWith(p) && s.length() > p.length()) {
                    s = s.substring(p.length()).trim();
                    changed = true;
                }
            }
        }
        changed = true;
        while (changed) {
            changed = false;
            for (String t : TAILS) {
                if (s.endsWith(t) && s.length() > t.length()) {
                    s = s.substring(0, s.length() - t.length()).trim();
                    changed = true;
                }
            }
        }
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    /**
     * Level 2 的结果必须过这里：长度、换行、引号、套话开头、元词。
     *
     * @return 合规标题，或 null（表示不可用，继续降级）
     */
    public static String validate(String raw, int maxChars) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim()
                .replaceAll("^[\"'“”‘’《》「」？?。！!，,、\\s]+", "")
                .replaceAll("[\"'“”‘’《》「」？?。！!，,、\\s]+$", "")
                .replaceAll("\\s+", "");
        if (s.contains("？") || s.contains("?")) {
            return null;
        }
        if (s.isEmpty() || s.contains("\n")) {
            return null;
        }
        if (s.startsWith("根据") || s.startsWith("关于") || s.startsWith("以下")
                || s.startsWith("答案") || s.startsWith("标题") || s.startsWith("问题")) {
            return null;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.contains("助手") || lower.contains("ai") || lower.contains("模型")) {
            return null;
        }
        if (s.contains("：") || s.contains(":")) {
            return null;
        }
        int cp = s.codePointCount(0, s.length());
        if (cp < 4) {
            return null;
        }
        if (cp > maxChars) {
            int end = s.offsetByCodePoints(0, maxChars);
            s = s.substring(0, end);
        }
        return s;
    }
}
