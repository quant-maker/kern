package com.kern.app;

import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Export preview and file bytes must agree, using real ChatStore record serializers. */
public final class ExportCheck {
    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        File snapshot = File.createTempFile("export_check_", ".jsonl", new File(args[0]));
        try {
            StringBuilder expected = new StringBuilder();
            String context = "[{\"mine\":false,\"text\":\"今晚有空吗\"}]";
            for (int i = 0; i < 23; i++) {
                ChatStore.Example record = new ChatStore.Example(i, "conversation-test", context,
                        "回复 " + i + "\n含换行、引号\"和反斜杠\\", true, 1800000000000L + i);
                String raw = record.toJsonLine();
                check(new JSONObject(raw).getString("reply").equals(record.reply), "Serializer lost special characters");
                expected.append(raw).append('\n');
            }
            Files.write(snapshot.toPath(), expected.toString().getBytes(StandardCharsets.UTF_8));
            check(ExportSnapshot.count(snapshot) == 23, "Total count mismatch");
            List<String> shown = new ArrayList<>();
            for (int offset = 0; offset < 23; offset += 10) shown.addAll(ExportSnapshot.page(snapshot, offset, 10));
            check(shown.size() == 23, "Pagination omitted records");
            check(ExportSnapshot.page(snapshot, 20, 10).size() == 3, "Last page count");
            check(ExportSnapshot.page(snapshot, 23, 10).isEmpty(), "Out-of-range page");
            for (int i = 0; i < shown.size(); i++) {
                JSONObject object = new JSONObject(shown.get(i));
                check(object.getString("reply").startsWith("回复 " + i + "\n"), "Page order mismatch");
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ExportSnapshot.copy(snapshot, output);
            check(expected.toString().equals(output.toString("UTF-8")), "Export bytes differ from preview snapshot");
            String example = ExportSnapshot.describe(new JSONObject(shown.get(0)));
            check(example.contains("对方：今晚有空吗") && example.contains("回复 0") && example.contains("已采纳"), "Example preview missing content");
            ChatStore.Generation generation = new ChatStore.Generation(1, "conversation-test", context,
                    "[\"好呀\",\"再说吧\",\"今天不行\"]", 1, "明天再说吧", "edited", 1800000000000L);
            String details = ExportSnapshot.describe(new JSONObject(generation.toJsonLine()));
            check(details.contains("2（点选）：再说吧") && details.contains("编辑后发送") && details.contains("明天再说吧"), "Generation preview missing outcome/final");
            ChatStore.Generation unsent = new ChatStore.Generation(2, "com.tencent.mm", "[]", "[]", -1, null, "ignored", 0);
            check(ExportSnapshot.describe(new JSONObject(unsent.toJsonLine())).contains("未记录最终发送文本"), "Missing final misrepresented");
            System.out.println("Export regression passed: real serializers, all-page coverage, readable fields and byte-identical output");
        } finally { snapshot.delete(); }
    }
}
