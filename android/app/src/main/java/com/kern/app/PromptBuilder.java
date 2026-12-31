package com.kern.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Builds a ChatML prompt for "reply as me" and parses the 3-line answer. */
public final class PromptBuilder {
    private PromptBuilder() {}

    private static final String SYSTEM =
            "你现在就是“我”本人，正在聊天软件里直接回复对方；你不是聊天助理、客服或解释器。\n" +
            "要求：\n" +
            "- 一次给出 3 条候选回复，每条占一行，不要编号、不要解释、不要引号。\n" +
            "- 语气自然、口语化、简短，像真人发消息，通常 30 字以内。\n" +
            "- 紧扣对方刚才说的内容（如果对方连发多条，把它们当成一组，先回应整体重点，不要只机械回复最后一句）；可以回应、追问或表达情绪。\n" +
            "- 保持平等、像有自己生活的普通朋友；不要默认讨好、奉承、卑微或过度热情。\n" +
            "- 不要主动叫“宝贝/宝宝/亲爱的”，不要强行暧昧、表白、认错或黏人；除非聊天记录或我的示例明确是这种关系。\n" +
            "- 可以拒绝、反问或表达不同意见；不必每条都顺着对方；普通聊天不要主动升级关系。\n" +
            "- 参考“我过去的回复风格”，但不要照抄；如果过去的风格与上面的平等原则冲突，以上面为准。\n" +
            "- 不确定的事实不要编造。";

    public static String build(List<ChatStore.Msg> msgs, List<ChatStore.Example> examples, boolean thinking) {
        return build(msgs, examples, thinking, ReplyStyle.DEFAULT, "", "");
    }

    public static String build(List<ChatStore.Msg> msgs, List<ChatStore.Example> examples, boolean thinking,
                               String styleId, String styleInstruction, String styleExamples) {
        return chatMl(messages(msgs, examples, thinking, styleId, styleInstruction, styleExamples));
    }

    public static JSONArray messages(List<ChatStore.Msg> msgs, List<ChatStore.Example> examples, boolean thinking,
                                     String styleId, String styleInstruction, String styleExamples) {
        if (msgs == null || msgs.isEmpty()) return null;

        styleInstruction = styleInstruction == null ? "" : styleInstruction.trim();
        styleExamples = styleExamples == null ? "" : styleExamples.trim();
        if (styleInstruction.length() > 250) styleInstruction = styleInstruction.substring(0, 250);
        if (styleExamples.length() > 600) styleExamples = styleExamples.substring(0, 600);
        boolean hasExtra = !styleInstruction.isEmpty() || !styleExamples.isEmpty();
        int convBudget = hasExtra ? 1200 : 1600;
        int ragBudget = hasExtra ? 250 : 500;

        StringBuilder conv = new StringBuilder();
        int added = 0;
        for (int i = msgs.size() - 1; i >= 0 && added < 14; i--) {
            ChatStore.Msg m = msgs.get(i);
            if (m.text == null || m.text.trim().isEmpty()) continue;
            String line = (m.mine ? "我" : "对方") + "：" + clip(m.text.trim(), 180) + "\n";
            if (conv.length() + line.length() > convBudget) break;
            conv.insert(0, line);
            added++;
        }
        if (conv.length() == 0) return null;

        StringBuilder ex = new StringBuilder();
        int used = 0;
        if (examples != null) {
            for (ChatStore.Example e : examples) {
                if (used >= 2) break;
                String ctx = lastMessages(e.contextJson);
                String line = ctx.isEmpty() ? "我曾发送：" + clip(e.reply, 120) + "\n"
                        : "对话：" + ctx + "\n我：" + clip(e.reply, 120) + "\n";
                if (ex.length() + line.length() > ragBudget) break;
                ex.append(line);
                used++;
            }
        }

        String preset = ReplyStyle.instruction(styleId);
        StringBuilder system = new StringBuilder(SYSTEM);
        if (!preset.isEmpty()) system.append("\n当前风格：").append(preset);
        if (!styleInstruction.isEmpty()) system.append("\n我的额外要求：").append(styleInstruction);
        StringBuilder user = new StringBuilder("【聊天记录】\n").append(conv);
        if (ex.length() > 0) user.append("\n【我过去的回复风格】\n").append(ex);
        if (!styleExamples.isEmpty()) user.append("\n【我希望你参考的回复示例】\n").append(styleExamples);
        user.append("\n请直接输出我现在可以发送的 3 条回复，每行一条：");
        if (thinking) user.append("\n/no_think");
        JSONArray messages = new JSONArray();
        try {
            messages.put(new JSONObject().put("role", "system").put("content", system.toString()));
            messages.put(new JSONObject().put("role", "user").put("content", user.toString()));
        } catch (org.json.JSONException e) {
            throw new IllegalStateException("无法构建 API 请求", e);
        }
        return messages;
    }

    public static String chatMl(JSONArray messages) {
        if (messages == null || messages.length() == 0) return null;
        StringBuilder prompt = new StringBuilder();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            prompt.append("<|im_start|>").append(message.optString("role")).append('\n')
                    .append(message.optString("content")).append("<|im_end|>\n");
        }
        return prompt.append("<|im_start|>assistant\n").toString();
    }

    private static String lastMessages(String contextJson) {
        if (contextJson == null) return "";
        try {
            JSONArray arr = new JSONArray(contextJson);
            int start = Math.max(0, arr.length() - 2);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (sb.length() > 0) sb.append(" / ");
                sb.append(o.optBoolean("mine") ? "我：" : "对方：");
                sb.append(clip(o.optString("text"), 80));
            }
            return sb.toString();
        } catch (Throwable e) {
            return clip(contextJson, 100);
        }
    }

    public static List<String> parseCandidates(String raw) {
        ArrayList<String> out = new ArrayList<>();
        if (raw == null) return out;
        String s = raw.replace("<|im_end|>", "").replace("<|endoftext|>", "");
        int close = s.lastIndexOf("</think>");
        if (close >= 0) s = s.substring(close + 8);
        else if (s.contains("<think>")) s = s.substring(s.lastIndexOf("<think>") + 7);
        s = s.trim();

        LinkedHashSet<String> seen = new LinkedHashSet<>();
        String[] lines = s.split("\\r?\\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            t = t.replaceFirst("^\\s*(?:\\d+\\s*[.、)）]|[①②③④⑤⑥]|[-*•])\\s*", "");
            t = stripQuotes(t);
            if (t.isEmpty() || t.length() > 300) continue;
            if (t.startsWith("以下是") && (t.contains("候选") || t.contains("回复"))) continue;
            if (t.startsWith("候选回复") || t.startsWith("解释：") || t.startsWith("说明：")) continue;
            seen.add(t);
        }
        out.addAll(seen);
        if (out.isEmpty() && !s.isEmpty()) {
            for (String part : s.split("\\s*\\|\\|?\\s*")) {
                String t = stripQuotes(part.trim());
                if (!t.isEmpty()) {
                    seen.add(t);
                    if (seen.size() >= 3) break;
                }
            }
            out.clear();
            out.addAll(seen);
        }
        if (out.size() > 3) return new ArrayList<>(out.subList(0, 3));
        return out;
    }

    private static String stripQuotes(String t) {
        while (t.length() >= 2 && isQuote(t.charAt(0)) && isQuote(t.charAt(t.length() - 1))) {
            t = t.substring(1, t.length() - 1).trim();
        }
        if (!t.isEmpty() && (t.charAt(0) == '"' || t.charAt(0) == '“' || t.charAt(0) == '「')) {
            t = t.substring(1).trim();
        }
        if (!t.isEmpty()) {
            char c = t.charAt(t.length() - 1);
            if (c == '"' || c == '”' || c == '」') t = t.substring(0, t.length() - 1).trim();
        }
        return t;
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '“' || c == '”' || c == '\'' || c == '‘' || c == '’'
                || c == '「' || c == '」' || c == '『' || c == '』';
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ');
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
