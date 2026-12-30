package com.qingyu.ime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Builds a Qwen3 ChatML prompt for the local OpenAI-compatible API. */
public final class LocalChatPrompt {
    /** Conservative character budget for the 3072-token context. */
    private static final int MAX_CONTENT_CHARS = 2400;
    private static final int MAX_SYSTEM_CHARS = 800;

    private LocalChatPrompt() {}

    private static final class Msg {
        final String role;
        final String content;

        Msg(String role, String content) {
            this.role = role;
            this.content = content;
        }
    }

    public static String build(JSONArray messages, boolean noThink) {
        if (messages == null || messages.length() == 0) return null;
        List<Msg> all = new ArrayList<>();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = normalizeRole(m.optString("role", "user"));
            String content = extractContent(m.opt("content")).trim();
            if (content.isEmpty()) continue;
            all.add(new Msg(role, content));
        }
        if (all.isEmpty()) return null;

        List<Msg> system = new ArrayList<>();
        List<Msg> chat = new ArrayList<>();
        for (Msg m : all) {
            if ("system".equals(m.role)) system.add(m);
            else chat.add(m);
        }

        StringBuilder prompt = new StringBuilder();
        int used = 0;
        if (!system.isEmpty()) {
            int budget = Math.min(MAX_SYSTEM_CHARS, MAX_CONTENT_CHARS);
            for (Msg m : system) {
                if (budget <= 0) break;
                String c = clip(m.content, budget);
                if (c.isEmpty()) continue;
                prompt.append("<|im_start|>system\n").append(c).append("<|im_end|>\n");
                used += c.length();
                budget -= c.length();
            }
        }

        int remaining = MAX_CONTENT_CHARS - used;
        List<Msg> tail = new ArrayList<>();
        for (int i = chat.size() - 1; i >= 0 && remaining > 0; i--) {
            Msg m = chat.get(i);
            String c = clip(m.content, remaining);
            if (c.isEmpty()) continue;
            tail.add(0, new Msg(m.role, c));
            remaining -= c.length();
        }
        if (tail.isEmpty() && system.isEmpty()) return null;

        if (noThink) {
            for (int i = tail.size() - 1; i >= 0; i--) {
                Msg m = tail.get(i);
                if ("user".equals(m.role)) {
                    tail.set(i, new Msg("user", m.content + "\n/no_think"));
                    break;
                }
            }
        }

        for (Msg m : tail) {
            prompt.append("<|im_start|>").append(m.role).append('\n')
                    .append(m.content).append("<|im_end|>\n");
        }
        prompt.append("<|im_start|>assistant\n");
        return prompt.toString();
    }

    private static String normalizeRole(String role) {
        if ("system".equals(role) || "developer".equals(role)) return "system";
        if ("assistant".equals(role)) return "assistant";
        return "user";
    }

    private static String extractContent(Object content) {
        if (content instanceof String) return (String) content;
        if (!(content instanceof JSONArray)) return "";
        JSONArray parts = (JSONArray) content;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            Object p = parts.opt(i);
            if (p instanceof String) {
                add(out, (String) p);
            } else if (p instanceof JSONObject) {
                JSONObject part = (JSONObject) p;
                String type = part.optString("type", "text");
                if ("text".equals(type) || "input_text".equals(type)) {
                    add(out, part.optString("text", ""));
                }
            }
        }
        return out.toString();
    }

    private static void add(StringBuilder out, String text) {
        if (text == null || text.isEmpty()) return;
        if (out.length() > 0) out.append('\n');
        out.append(text);
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        if (max <= 0) return "";
        if (s.length() <= max) return s;
        int end = max;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end);
    }
}
