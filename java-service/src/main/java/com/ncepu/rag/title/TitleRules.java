package com.ncepu.rag.title;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 标题规则引擎（Level 1 / Level 4）。
 *
 * <p>只有一件事：把首问压成 4~16 字的名词短语。命中就完全不用调模型；
 * 没命中返回 null，交给 Level 2；Level 2 也失败时用 {@link #fallback} 截断。
 *
 * <p>只接受能完整匹配的简单问法，避免丢失限定词或第二个意图。
 */
public final class TitleRules {

    private TitleRules() {
    }

    /** 客套/口头语前缀，保留表示资格的“能不能”。 */
    private static final List<String> PREFIXES = List.of(
            "我想知道", "我想问一下", "我想问", "想问一下", "想问", "请问一下", "请问",
            "帮忙看看", "帮我看看", "帮我查一下", "帮我查", "能不能告诉我", "告诉我",
            "可以告诉我", "麻烦问一下", "麻烦", "你好", "您好");

    /** 语气词与标点。 */
    private static final List<String> TAILS = List.of(
            "呢", "吗", "啊", "呀", "吧", "嘛", "？", "?", "。", "！", "!", "，", ",", "、");

    private static final Set<String> ENTITIES = Set.of(
            "转专业", "双学位", "辅修", "休学", "复学", "退学", "保留学籍",
            "奖学金", "助学金", "助学贷款", "勤工助学", "困难补助",
            "图书馆", "自习室", "宿舍", "食堂", "校园卡", "校园网", "网络",
            "选课", "补考", "重修", "考试", "成绩", "绩点", "学分",
            "毕业", "学位", "论文", "答辩", "实习", "保研", "考研",
            "请假", "销假", "医疗", "医保", "体检", "心理", "社团",
            "缴费", "学费", "住宿费", "报到", "入学", "军训", "户籍", "档案");

    /** 必须完整匹配实体之后的问法，避免把“怎么查成绩”一类问题概括为“流程”。 */
    private static final Map<String, String> INTENTS = Map.ofEntries(
            Map.entry("什么条件", "条件"), Map.entry("哪些条件", "条件"),
            Map.entry("需要什么条件", "条件"), Map.entry("需要哪些条件", "条件"),
            Map.entry("条件", "条件"), Map.entry("要求", "要求"), Map.entry("资格", "资格"),
            Map.entry("什么时候", "时间"), Map.entry("什么时间", "时间"), Map.entry("时间", "时间"),
            Map.entry("几点开门", "开门时间"), Map.entry("几点关门", "关门时间"),
            Map.entry("几点闭馆", "闭馆时间"), Map.entry("几点熄灯", "熄灯时间"),
            Map.entry("晚上几点熄灯", "熄灯时间"),
            Map.entry("怎么连接", "连接方法"), Map.entry("如何连接", "连接方法"),
            Map.entry("连不上", "无法连接"), Map.entry("连不上怎么办", "无法连接"),
            Map.entry("怎么申请", "申请流程"), Map.entry("如何申请", "申请流程"),
            Map.entry("怎么办理", "办理流程"), Map.entry("流程", "流程"),
            Map.entry("材料", "材料"), Map.entry("需要什么材料", "材料"),
            Map.entry("需要哪些材料", "材料"), Map.entry("带什么", "材料"),
            Map.entry("在哪", "地点"), Map.entry("在哪里", "地点"), Map.entry("地点", "地点"),
            Map.entry("多少钱", "费用"), Map.entry("费用", "费用"), Map.entry("规定", "规定"));

    /** 单句中只替换疑问形式，保留主语和动作。排除“不能”“不需要”等反问。 */
    private static final Pattern YES_NO = Pattern.compile(
            "([\\p{IsHan}]{2,12}?)(?<![不没否还])"
                    + "(还?能不能|可不可以|会不会影响|还?可以|还能|能(?=申请|补办|同时|退|抵)|还?需要|会影响)"
                    + "([\\p{IsHan}]{2,12}?)(吗?)[？?。！!]*");

    /** 只处理完整的简单问句。其他问题交给模型看原文。 */
    public static String suggest(String question, int maxChars) {
        if (question == null) {
            return null;
        }
        var match = YES_NO.matcher(question.strip());
        // “能不能”等正反问句可以省略“吗”，陈述句不能据此改成疑问。
        if (match.matches() && (match.group(2).contains("不") || !match.group(4).isEmpty())) {
            String modal = switch (match.group(2)) {
                case "会影响", "会不会影响" -> "是否影响";
                case "需要", "还需要" -> "是否" + match.group(2);
                default -> "能否";
            };
            String title = clean(match.group(1) + modal + match.group(3));
            if (title.codePointCount(0, title.length()) <= maxChars) {
                return title;
            }
        }
        String cleaned = clean(question);
        if (ENTITIES.contains(cleaned) && cleaned.codePointCount(0, cleaned.length()) >= 4) {
            return validate(cleaned, maxChars);
        }
        for (String entity : ENTITIES) {
            if (cleaned.startsWith(entity)) {
                String intent = INTENTS.get(cleaned.substring(entity.length()));
                if (intent != null) {
                    return validate(entity + intent, maxChars);
                }
            }
        }
        return null;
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
            // 超长时优先保留完整分句，避免留下“……，每次都”之类的残句。
            int boundary = Math.max(s.lastIndexOf('，'), s.lastIndexOf(','));
            if (boundary > 0 && s.codePointCount(0, boundary) >= 4) {
                s = s.substring(0, boundary).strip();
            }
            if (s.endsWith("的") && s.codePointCount(0, s.length()) > 4 && !s.endsWith("目的")) {
                s = s.substring(0, s.length() - 1);
            }
        }
        return s.isEmpty() ? null : s;
    }
}
