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
        map.put("怎么连接", "连接方法");
        map.put("如何连接", "连接方法");
        map.put("连不上", "无法连接");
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
        // 只有实体、没有意图时，短实体（如「奖学金」「校园卡」）交给 Level2 精炼，
        // 避免规则层抢答出过于笼统的标题
        if (intent == null && entity.codePointCount(0, entity.length()) < 4) {
            return null;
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
     * Level 2 结果的**结构化清洗**（不做内容审查）。
     *
     * <p>P11 调整：降级的初衷是"请求过大/超时别把队列拖死"，不是替模型挑内容。
     * 所以这里只做三件事：取第一行、去掉首尾引号与尾部标点、按码点截断。
     * 出现"根据/关于"、冒号、问号、AI 等字样**不降级**，由提示词去约束。
     *
     * @return 清洗后的标题；清洗后为空才返回 null（交给 Level 4）
     */
    public static String validate(String raw, int maxChars) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip();
        int newline = s.indexOf('\n');
        if (newline >= 0) {
            s = s.substring(0, newline).strip();
        }
        s = s.replaceAll("^[\\s\"'“”‘’《》「」\\[\\]（）()【】]+", "")
                .replaceAll("[\\s\"'“”‘’《》「」\\[\\]（）()【】]+$", "")
                .replaceAll("[。！？!?，,、；;：:.]+$", "")
                .strip();
        if (s.isEmpty()) {
            return null;
        }
        int cp = s.codePointCount(0, s.length());
        if (cp > maxChars) {
            s = s.substring(0, s.offsetByCodePoints(0, maxChars)).strip();
        }
        return s.isEmpty() ? null : s;
    }
}
