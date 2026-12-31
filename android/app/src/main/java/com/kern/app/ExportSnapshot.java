package com.kern.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** A frozen JSONL file is both the preview source and the exported content. */
public final class ExportSnapshot {
    public static final int PAGE_SIZE = 10;
    private ExportSnapshot() {}

    public static List<String> page(File file, int offset, int limit) throws IOException {
        if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid page");
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            int index = 0;
            while ((line = reader.readLine()) != null) {
                if (index++ < offset) continue;
                lines.add(line);
                if (lines.size() == limit) break;
            }
        }
        return lines;
    }

    public static int count(File file) throws IOException {
        int count = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            while (reader.readLine() != null) count++;
        }
        return count;
    }

    public static void copy(File file, OutputStream output) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = input.read(buffer)) != -1) output.write(buffer, 0, length);
        }
        output.flush();
    }

    public static String outcome(String value) {
        if ("selected".equals(value)) return "采纳原句";
        if ("edited".equals(value)) return "编辑后发送";
        if ("ignored".equals(value)) return "未采用候选";
        if ("pending".equals(value)) return "待反馈";
        return value.isEmpty() ? "未标记" : value;
    }

    public static String describe(JSONObject record) {
        StringBuilder text = new StringBuilder("【聊天上下文】\n");
        JSONArray context = record.optJSONArray("context");
        if (context == null || context.length() == 0) text.append("（没有记录上下文）\n");
        else {
            for (int i = 0; i < context.length(); i++) {
                JSONObject message = context.optJSONObject(i);
                if (message != null) text.append(message.optBoolean("mine") ? "我：" : "对方：")
                        .append(message.optString("text")).append('\n');
            }
        }
        JSONArray candidates = record.optJSONArray("candidates");
        if (candidates == null) {
            text.append("\n【最终回复】\n").append(record.optString("reply"));
            text.append("\n\n采纳标记：").append(record.optBoolean("accepted") ? "已采纳" : "未采纳");
        } else {
            int selected = record.optInt("selected", -1);
            text.append("\n【模型候选】\n");
            for (int i = 0; i < candidates.length(); i++) {
                text.append(i + 1).append(i == selected ? "（点选）" : "").append("：")
                        .append(candidates.optString(i)).append('\n');
            }
            text.append("\n结果：").append(outcome(record.optString("outcome")));
            text.append("\n\n【最终回复】\n").append(record.isNull("final")
                    || record.optString("final").isEmpty() ? "（未记录最终发送文本）" : record.optString("final"));
        }
        return text.toString();
    }
}
