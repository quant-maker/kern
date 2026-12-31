package com.kern.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Human-readable pages and file export use one frozen, private JSONL snapshot. */
public final class ExportPreviewActivity extends Activity {
    private static final int SAVE = 61;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean generations;
    private File snapshot;
    private int count, offset;
    private boolean loading, exporting;
    private String summary = "";
    private LinearLayout root;
    private ScrollView scroll;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        generations = getIntent().getBooleanExtra("generations", false);
        offset = state == null ? 0 : state.getInt("offset", 0);
        String saved = state == null ? null : state.getString("snapshot");
        if (saved != null && saved.matches("kern_preview_[a-zA-Z0-9_.-]+\\.jsonl")) {
            File file = new File(getCacheDir(), saved);
            if (file.isFile()) snapshot = file;
        }
        if (snapshot == null && saved != null) {
            shell("上次预览已被系统清理，请返回设置后重新预览。不会导出未经查看的新记录。");
        } else if (snapshot == null) prepare();
        else loadSummary();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (snapshot != null) state.putString("snapshot", snapshot.getName());
        state.putInt("offset", offset);
    }

    @Override protected void onDestroy() {
        io.shutdown();
        // Cache files may be reclaimed by Android. Keep the current snapshot
        // through configuration changes and the system save-file picker.
        if (isFinishing() && !exporting && snapshot != null) snapshot.delete();
        super.onDestroy();
    }

    private boolean alive() { return !isFinishing() && !isDestroyed(); }

    private void shell(String status) {
        scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(root);
        setContentView(scroll);
        action(root, "‹ 返回设置", this::finish, true);
        text(root, generations ? "候选组预览与导出" : "回复样本预览与导出", 23, true);
        if (!status.isEmpty()) text(root, status, 14, false);
    }

    private void prepare() {
        loading = true;
        shell("正在整理本次导出的快照…");
        io.execute(() -> {
            File file = null;
            try {
                file = File.createTempFile("kern_preview_", ".jsonl", getCacheDir());
                try (Writer writer = new BufferedWriter(new OutputStreamWriter(
                        new FileOutputStream(file), StandardCharsets.UTF_8))) {
                    new ChatStore(this).writeExport(generations, writer);
                }
                final File prepared = file;
                runOnUiThread(() -> {
                    if (!alive()) { prepared.delete(); return; }
                    snapshot = prepared;
                    loadSummary();
                });
            } catch (Exception error) {
                if (file != null) file.delete();
                runOnUiThread(() -> fail("无法读取学习数据，请返回后重试"));
            }
        });
    }

    private void loadSummary() {
        loading = true;
        shell("正在读取导出范围…");
        io.execute(() -> {
            try {
                int total = 0, legacy = 0;
                long first = Long.MAX_VALUE, last = 0;
                Set<String> scopes = new HashSet<>();
                Map<String, Integer> outcomes = new LinkedHashMap<>();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        new FileInputStream(snapshot), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        JSONObject record = new JSONObject(line);
                        total++;
                        String scope = record.optString("app");
                        scopes.add(scope);
                        if (!scope.startsWith("conversation-v1:")) legacy++;
                        long ts = record.optLong("ts");
                        if (ts > 0) { first = Math.min(first, ts); last = Math.max(last, ts); }
                        String result = generations ? ExportSnapshot.outcome(record.optString("outcome"))
                                : record.optBoolean("accepted") ? "已采纳" : "未采纳";
                        outcomes.put(result, outcomes.getOrDefault(result, 0) + 1);
                    }
                }
                StringBuilder info = new StringBuilder("导出范围：全部本地").append(generations ? "候选组" : "回复样本")
                        .append("，共 ").append(total).append(" 条，涉及 ").append(scopes.size()).append(" 个会话/旧版来源。\n");
                if (last > 0) info.append("时间：").append(date(first)).append(" — ").append(date(last)).append('\n');
                for (Map.Entry<String, Integer> result : outcomes.entrySet()) {
                    info.append(result.getKey()).append("：").append(result.getValue()).append(" 条  ");
                }
                if (legacy > 0) info.append("\n其中 ").append(legacy).append(" 条是旧版记录，未区分联系人。");
                info.append("\n每页 10 条，可翻页看全部内容，也可逐条查看原始 JSON。导出文件使用这份快照，后续新记录不会混入。");
                final int size = total;
                final String details = info.toString();
                runOnUiThread(() -> {
                    if (!alive()) return;
                    count = size;
                    summary = details;
                    offset = count == 0 ? 0 : Math.min(offset, (count - 1) / ExportSnapshot.PAGE_SIZE * ExportSnapshot.PAGE_SIZE);
                    loadPage();
                });
            } catch (Exception error) { runOnUiThread(() -> fail("预览快照不可用，请返回后重新打开")); }
        });
    }

    private void loadPage() {
        loading = true;
        shell("正在读取预览…");
        int pageOffset = offset;
        io.execute(() -> {
            try {
                List<String> lines = ExportSnapshot.page(snapshot, pageOffset, ExportSnapshot.PAGE_SIZE);
                runOnUiThread(() -> {
                    if (!alive()) return;
                    loading = false;
                    shell("");
                    text(root, summary, 13, false);
                    text(root, generations ? "每条含：上下文、全部模型候选、点选项、最终回复和反馈结果。"
                            : "每条含：聊天上下文、最终回复、采纳标记和时间。", 14, false);
                    action(root, count == 0 ? "暂无可导出的记录" : "导出这 " + count + " 条 JSONL", this::chooseFile, count > 0);
                    if (count == 0) text(root, "发送回复后，Kern 记录到的样本会显示在这里。", 14, false);
                    pagination();
                    for (int i = 0; i < lines.size(); i++) {
                        final String raw = lines.get(i);
                        try {
                            JSONObject record = new JSONObject(raw);
                            LinearLayout card = new LinearLayout(this);
                            card.setOrientation(LinearLayout.VERTICAL);
                            card.setPadding(dp(12), dp(10), dp(12), dp(12));
                            card.setBackgroundResource(R.drawable.bg_card);
                            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
                            params.bottomMargin = dp(14);
                            root.addView(card, params);
                            text(card, "第 " + (pageOffset + i + 1) + " 条 · " + date(record.optLong("ts")), 15, true);
                            String scope = record.optString("app");
                            ConversationContext.Session session = ConversationContext.find(this, scope);
                            String label = session == null ? "旧版来源/未命名：" + scope
                                    : App.appLabel(session.app) + " · " + session.label() + " · "
                                    + scope.substring(scope.length() - 8);
                            text(card, label, 12, false);
                            text(card, ExportSnapshot.describe(record), 14, false);
                            action(card, "查看本条原始 JSON", () -> showRaw(raw), true);
                        } catch (Exception error) { text(root, "本条格式异常，可查看原始导出文件核对。", 14, false); }
                    }
                    if (!lines.isEmpty()) pagination();
                });
            } catch (Exception error) { runOnUiThread(() -> fail("无法读取预览，请返回后重试")); }
        });
    }

    private void pagination() {
        if (count == 0) return;
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(row);
        action(row, "上一页", () -> { offset -= ExportSnapshot.PAGE_SIZE; loadPage(); }, offset > 0);
        TextView page = new TextView(this);
        page.setText((offset / ExportSnapshot.PAGE_SIZE + 1) + " / "
                + ((count + ExportSnapshot.PAGE_SIZE - 1) / ExportSnapshot.PAGE_SIZE));
        page.setTextSize(13);
        page.setGravity(Gravity.CENTER);
        row.addView(page, new LinearLayout.LayoutParams(0, -2, 1));
        action(row, "下一页", () -> { offset += ExportSnapshot.PAGE_SIZE; loadPage(); }, offset + ExportSnapshot.PAGE_SIZE < count);
    }

    private void showRaw(String raw) {
        ScrollView box = new ScrollView(this);
        TextView view = new TextView(this);
        view.setText(raw);
        view.setTextIsSelectable(true);
        view.setTypeface(android.graphics.Typeface.MONOSPACE);
        view.setTextSize(12);
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
        box.addView(view);
        new AlertDialog.Builder(this).setTitle("原始 JSONL 记录").setView(box).setPositiveButton("关闭", null).show();
    }

    private void chooseFile() {
        if (loading || exporting || snapshot == null || count == 0) return;
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, (generations ? "kern_generations_" : "kern_training_")
                    + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date()) + ".jsonl");
            startActivityForResult(intent, SAVE);
        } catch (Exception error) { toast("无法创建导出文件"); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != SAVE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri destination = data.getData();
        exporting = true;
        io.execute(() -> {
            boolean success = false;
            try (OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                if (output == null || snapshot == null) throw new IOException("Unavailable destination");
                ExportSnapshot.copy(snapshot, output);
                success = true;
            } catch (Exception ignored) {}
            final boolean saved = success;
            runOnUiThread(() -> {
                exporting = false;
                if (alive()) {
                    toast(saved ? "已导出预览中的 " + count + " 条记录" : "导出失败，请重新选择保存位置");
                    if (saved) new AlertDialog.Builder(this).setTitle("导出完成")
                            .setMessage("已保存预览中的 " + count + " 条记录。\n位置：" + destination)
                            .setPositiveButton("返回预览", null).show();
                } else if (snapshot != null && isFinishing()) snapshot.delete();
            });
        });
    }

    private void fail(String message) {
        if (!alive()) return;
        loading = false;
        shell(message);
    }

    private static String date(long ts) {
        return ts <= 0 ? "时间未记录" : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date(ts));
    }

    private void text(LinearLayout parent, String content, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(0xff1d2230);
        view.setTextIsSelectable(true);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setPadding(0, dp(8), 0, dp(8));
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    private void action(LinearLayout parent, String label, Runnable action, boolean enabled) {
        TextView button = new TextView(this);
        button.setText(label);
        button.setTextSize(15);
        button.setTextColor(enabled ? 0xff4a46bd : 0xff9aa1af);
        button.setPadding(dp(8), dp(14), dp(8), dp(14));
        button.setEnabled(enabled);
        button.setOnClickListener(view -> { if (!exporting && !loading) action.run(); });
        // Back must remain available while the snapshot is being prepared.
        if (label.startsWith("‹")) button.setOnClickListener(view -> { if (!exporting) action.run(); });
        parent.addView(button, new LinearLayout.LayoutParams(-2, -2));
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
