package com.kern.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.LinkedHashMap;
import java.util.Map;

public class SettingsActivity extends Activity {
    private static final int REQ_EXPORT = 41;
    private static final int REQ_IMPORT = 42;
    private static final int REQ_EXPORT_GEN = 43;
    private static final int REQ_IMPORT_RERANK = 44;
    private static final int TEXT = 0xFF1D2230;
    private static final int MUTED = 0xFF6B7280;
    private static final int ACCENT = 0xFF5B5BD6;

    private LinearLayout root;
    private LinearLayout homePage;
    private final Map<String, LinearLayout> pages = new LinkedHashMap<>();
    private String currentPage = "";
    private ScrollView scroll;
    private EditText remoteBaseEdit, remoteKeyEdit, remoteModelEdit;
    private CheckBox remoteCheck;
    private TextView remoteStatus;
    private LinearLayout modelContainer;
    private TextView tvIme, tvPicker, tvA11y, tvLearnCount, tvDiag, tvRerank, tvStorage, tvLocalApi,
            tvApiBase, tvApiKey, tvApiModel, tvStyle, tvClipCtx;
    private EditText styleInstructionEdit, styleExamplesEdit;
    private CheckBox autoCheck, rerankCheck, rerankLowerCheck, clipAutoCheck;
    private ExecutorService io;
    private Handler main;
    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refreshAll();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        io = Executors.newSingleThreadExecutor();
        main = new Handler(Looper.getMainLooper());

        ScrollView sv = new ScrollView(this);
        scroll = sv;
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(30));
        sv.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        buildHeader();
        homePage = new LinearLayout(this);
        homePage.setOrientation(LinearLayout.VERTICAL);
        root.addView(homePage);
        buildPage("setup", "启用与权限", "输入法启用、切换和聊天读取权限", () -> buildSetup());
        buildPage("remote", "第三方 API", "接入 OpenAI 兼容服务，切换本地 / API 回复", () -> buildRemoteApi());
        buildPage("models", "本地模型", "下载、导入和切换 GGUF 模型", () -> buildModels());
        buildPage("style", "回复风格与操作", "语气、个人要求、点击发送与长按编辑", () -> {
            buildReplyStyle();
            buildSendSettings();
        });
        buildPage("learning", "记忆与学习", "自动推荐、手动回复学习、上下文和样本导出", () -> {
            buildLearning();
            buildContextManagement();
        });
        buildPage("advanced", "高级设置", "候选重排、本地 API 服务、诊断和数据清理", () -> {
            buildReranker();
            buildLocalApi();
            buildDiagnostics();
            buildStorage();
        });
        buildFooter();
        showPage(savedInstanceState == null ? "" : savedInstanceState.getString("settings_page", ""));
        refreshAll();
    }

    private void buildPage(String id, String title, String subtitle, Runnable build) {
        LinearLayout outer = root;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setVisibility(View.GONE);
        outer.addView(page);
        pages.put(id, page);
        root = page;
        LinearLayout back = new LinearLayout(this);
        addChip(back, "‹ 返回设置", () -> showPage(""));
        page.addView(back);
        build.run();
        root = homePage;
        LinearLayout entry = card(title + "  ›");
        TextView description = tv(subtitle, 13, MUTED, false);
        description.setPadding(0, dp(3), 0, dp(10));
        entry.addView(description);
        entry.setOnClickListener(v -> showPage(id));
        root = outer;
    }

    private void showPage(String id) {
        currentPage = pages.containsKey(id) ? id : "";
        homePage.setVisibility(currentPage.isEmpty() ? View.VISIBLE : View.GONE);
        for (Map.Entry<String, LinearLayout> page : pages.entrySet()) {
            page.getValue().setVisibility(page.getKey().equals(currentPage) ? View.VISIBLE : View.GONE);
        }
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    @Override public void onBackPressed() {
        if (!currentPage.isEmpty()) showPage("");
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("settings_page", currentPage);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAll();
    }

    @Override
    protected void onPause() {
        if (main != null) main.removeCallbacks(refreshTask);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (io != null) io.shutdownNow();
        if (main != null) main.removeCallbacks(refreshTask);
        super.onDestroy();
    }

    private void buildHeader() {
        TextView title = tv("Kern", 30, TEXT, true);
        root.addView(title);
        TextView sub = tv("本地 AI · 0.5.0 · 支持自选第三方 API", 13, MUTED, false);
        sub.setPadding(0, dp(2), 0, dp(18));
        root.addView(sub);
    }

    private void buildRemoteApi() {
        LinearLayout card = card("第三方 API · OpenAI 兼容");
        TextView note = tv("支持提供 /chat/completions 的 OpenAI 兼容服务。启用后，生成回复所需的聊天上下文、风格要求和检索到的历史回复样本会发送至你配置的服务；本地模式默认不发送。", 13, MUTED, false);
        note.setLineSpacing(dp(3), 1f);
        card.addView(note);
        SharedPreferences prefs = App.prefs(this);
        remoteBaseEdit = apiField(card, "Base URL（包含 /v1 等服务前缀）",
                "https://api.example.com/v1", prefs.getString(RemoteApi.BASE, ""), false);
        remoteKeyEdit = apiField(card, "API Key", "填写服务商提供的 Key",
                prefs.getString(RemoteApi.KEY, ""), true);
        remoteModelEdit = apiField(card, "Model", "服务商的模型 ID",
                prefs.getString(RemoteApi.MODEL, ""), false);
        remoteCheck = new CheckBox(this);
        remoteCheck.setText("使用第三方 API 生成键盘回复");
        remoteCheck.setChecked(RemoteApi.enabled(this));
        card.addView(remoteCheck);
        remoteStatus = tv("", 13, MUTED, false);
        remoteStatus.setPadding(0, dp(6), 0, dp(8));
        card.addView(remoteStatus);
        LinearLayout actions = new LinearLayout(this);
        addChip(actions, "保存并应用", () -> {
            String base = remoteBaseEdit.getText().toString().trim();
            String model = remoteModelEdit.getText().toString().trim();
            String key = remoteKeyEdit.getText().toString().trim();
            boolean enabled = remoteCheck.isChecked();
            String error = RemoteApi.validationError(base, model);
            if (enabled && error != null) {
                toast(error);
                return;
            }
            if (key.indexOf('\r') >= 0 || key.indexOf('\n') >= 0) {
                toast("API Key 不能包含换行");
                return;
            }
            App.prefs(this).edit().putString(RemoteApi.BASE, base)
                    .putString(RemoteApi.KEY, key)
                    .putString(RemoteApi.MODEL, model).putBoolean(RemoteApi.ENABLED, enabled).apply();
            refreshRemoteApi();
            toast(enabled ? "已切换为第三方 API" : "已切换为本地模型");
        });
        card.addView(actions);
        refreshRemoteApi();
    }

    private EditText apiField(LinearLayout card, String label, String hint, String value, boolean secret) {
        TextView title = tv(label, 13, TEXT, true);
        title.setPadding(0, dp(12), 0, dp(2));
        card.addView(title);
        EditText edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setTextSize(14);
        edit.setHint(hint);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | (secret
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_URI));
        edit.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        edit.setSaveEnabled(!secret);
        edit.setText(value);
        card.addView(edit, new LinearLayout.LayoutParams(-1, -2));
        return edit;
    }

    private void refreshRemoteApi() {
        if (remoteStatus != null) remoteStatus.setText(RemoteApi.enabled(this)
                ? "当前使用：第三方 API · " + App.prefs(this).getString(RemoteApi.MODEL, "")
                : "当前使用：本地模型");
    }

    private void buildSetup() {
        LinearLayout card = card("三步用起来");

        tvIme = tv("", 14, TEXT, false);
        addStatusRow(card, tvIme, "输入法设置", new Runnable() {
            @Override
            public void run() {
                try {
                    startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
                } catch (Throwable e) {
                    toast("无法打开系统输入法设置");
                }
            }
        });

        tvPicker = tv("", 14, TEXT, false);
        addStatusRow(card, tvPicker, "选择输入法", new Runnable() {
            @Override
            public void run() {
                showPicker();
            }
        });

        tvA11y = tv("", 14, TEXT, false);
        addStatusRow(card, tvA11y, "无障碍设置", new Runnable() {
            @Override
            public void run() {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Throwable e) {
                    toast("无法打开无障碍设置");
                }
            }
        });

        TextView tip = tv("用法：打开微信/QQ/小红书/抖音/飞书/Soul 的聊天窗口 → 调出Kern键盘 → 轻点 AI 候选发送，长按放入输入框编辑。\n" +
                "如果自动读取不生效，先长按复制对方的消息，再点键盘上的「✨ AI 回复」。", 13, MUTED, false);
        tip.setLineSpacing(dp(3), 1f);
        tip.setPadding(0, dp(10), 0, dp(2));
        card.addView(tip);
    }

    private void buildModels() {
        LinearLayout card = card("本地模型");
        modelContainer = new LinearLayout(this);
        modelContainer.setOrientation(LinearLayout.VERTICAL);
        card.addView(modelContainer);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(6), 0, dp(2));
        addChip(row, "导入 GGUF", new Runnable() {
            @Override
            public void run() {
                pickModelFile();
            }
        });
        addChip(row, "刷新", new Runnable() {
            @Override
            public void run() {
                refreshAll();
            }
        });
        card.addView(row);

        TextView note = tv("推荐 Qwen3-4B-Instruct-2507（约 2.38GB，质量最好）。内存紧张或想更快可选 1.7B。下载走 ModelScope，国内网络可用；没有模型时 AI 按钮不会工作。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, dp(8), 0, 0);
        card.addView(note);
    }

    private void buildReranker() {
        LinearLayout card = card("候选重排（可选）");
        tvRerank = tv("", 13, MUTED, false);
        tvRerank.setPadding(0, dp(4), 0, dp(4));
        card.addView(tvRerank);

        TextView note = tv("用 30M 重排器给 3 条 AI 候选打分后重新排序。需要先在 Colab 训练并导出 reranker.onnx；不导入时保持原顺序。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, 0, 0, dp(6));
        card.addView(note);

        rerankCheck = new CheckBox(this);
        rerankCheck.setText("启用候选重排");
        rerankCheck.setTextSize(14);
        rerankCheck.setTextColor(TEXT);
        rerankCheck.setPadding(0, dp(2), 0, dp(2));
        rerankCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                App.prefs(SettingsActivity.this).edit().putBoolean(Reranker.PREF_ENABLED, isChecked).apply();
                Reranker.reset();
                refreshAll();
            }
        });
        card.addView(rerankCheck);

        rerankLowerCheck = new CheckBox(this);
        rerankLowerCheck.setText("分词时小写（Chinese-LERT 开；UER 关）");
        rerankLowerCheck.setTextSize(14);
        rerankLowerCheck.setTextColor(TEXT);
        rerankLowerCheck.setPadding(0, dp(2), 0, dp(2));
        rerankLowerCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                App.prefs(SettingsActivity.this).edit().putBoolean(Reranker.PREF_LOWERCASE, isChecked).apply();
                Reranker.reset();
                refreshAll();
            }
        });
        card.addView(rerankLowerCheck);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        addChip(row, "导入 reranker.onnx", new Runnable() {
            @Override
            public void run() {
                pickRerankerFile();
            }
        });
        addChip(row, "测试重排", new Runnable() {
            @Override
            public void run() {
                testReranker();
            }
        });
        card.addView(row);
    }

    private void buildReplyStyle() {
        LinearLayout card = card("回复风格");
        tvStyle = tv("", 13, TEXT, false);
        tvStyle.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvStyle);

        for (int rowIndex = 0; rowIndex < 2; rowIndex++) {
            LinearLayout presetRow = new LinearLayout(this);
            presetRow.setGravity(Gravity.START);
            for (int j = 0; j < 3; j++) {
                final int index = rowIndex * 3 + j;
                if (index >= ReplyStyle.IDS.length) break;
                addChip(presetRow, ReplyStyle.NAMES[index], new Runnable() {
                    @Override
                    public void run() {
                        setReplyPreset(ReplyStyle.IDS[index]);
                    }
                });
            }
            card.addView(presetRow);
        }

        TextView instructionLabel = tv("我的风格要求（可选，直接写给模型）", 12, MUTED, false);
        instructionLabel.setPadding(0, dp(8), 0, dp(2));
        card.addView(instructionLabel);

        styleInstructionEdit = new EditText(this);
        styleInstructionEdit.setTextSize(13);
        styleInstructionEdit.setTextColor(TEXT);
        styleInstructionEdit.setHintTextColor(MUTED);
        styleInstructionEdit.setHint("例如：别叫我宝贝；不要总顺着对方；可以拒绝；少用感叹号");
        styleInstructionEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        styleInstructionEdit.setSingleLine(false);
        styleInstructionEdit.setMinLines(2);
        styleInstructionEdit.setMaxLines(4);
        styleInstructionEdit.setPadding(dp(8), dp(6), dp(8), dp(6));
        styleInstructionEdit.setText(App.prefs(this).getString(ReplyStyle.PREF_INSTRUCTION, ""));
        card.addView(styleInstructionEdit);

        TextView examplesLabel = tv("示例（可选，每行一条，如：对方：在干嘛 / 我：刚忙完）", 12, MUTED, false);
        examplesLabel.setPadding(0, dp(8), 0, dp(2));
        card.addView(examplesLabel);

        styleExamplesEdit = new EditText(this);
        styleExamplesEdit.setTextSize(13);
        styleExamplesEdit.setTextColor(TEXT);
        styleExamplesEdit.setHintTextColor(MUTED);
        styleExamplesEdit.setHint("对方：在干嘛\n我：刚忙完，怎么了\n对方：晚上出来吗\n我：看情况，我先把手头弄完");
        styleExamplesEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        styleExamplesEdit.setSingleLine(false);
        styleExamplesEdit.setMinLines(4);
        styleExamplesEdit.setMaxLines(8);
        styleExamplesEdit.setPadding(dp(8), dp(6), dp(8), dp(6));
        styleExamplesEdit.setText(App.prefs(this).getString(ReplyStyle.PREF_EXAMPLES, ""));
        card.addView(styleExamplesEdit);

        TextView note = tv("默认是“自然平等”，不会刻意讨好。风格要求和示例只用于每次生成的 prompt，不会立刻修改模型权重；真正的 LoRA 仍需导出样本后在电脑上训练。示例会优先于自动检索的历史回复风格。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, dp(8), 0, dp(6));
        card.addView(note);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        addChip(row, "保存风格", new Runnable() {
            @Override
            public void run() {
                saveReplyStyle();
            }
        });
        card.addView(row);
    }

    private void refreshReplyStyle() {
        if (tvStyle == null) return;
        String id = ReplyStyle.current(this);
        String instruction = App.prefs(this).getString(ReplyStyle.PREF_INSTRUCTION, "");
        String examples = App.prefs(this).getString(ReplyStyle.PREF_EXAMPLES, "");
        StringBuilder sb = new StringBuilder();
        sb.append("当前风格: ").append(ReplyStyle.label(id));
        if (instruction != null && !instruction.trim().isEmpty()) sb.append(" · 已写风格要求");
        if (examples != null && !examples.trim().isEmpty()) sb.append(" · 已填示例");
        tvStyle.setText(sb);
    }

    private void setReplyPreset(String id) {
        App.prefs(this).edit().putString(ReplyStyle.PREF, id).apply();
        refreshReplyStyle();
        toast("风格: " + ReplyStyle.label(id));
    }

    private void saveReplyStyle() {
        if (styleInstructionEdit == null || styleExamplesEdit == null) return;
        String instruction = styleInstructionEdit.getText().toString().trim();
        String examples = styleExamplesEdit.getText().toString().trim();
        App.prefs(this).edit()
                .putString(ReplyStyle.PREF_INSTRUCTION, instruction)
                .putString(ReplyStyle.PREF_EXAMPLES, examples)
                .apply();
        refreshReplyStyle();
        toast("回复风格已保存");
    }

    private void buildSendSettings() {
        LinearLayout card = card("推荐回复操作");
        TextView note = tv("轻点推荐句直接发送；长按放入聊天输入框编辑。\n" +
                "也可以忽略推荐，自己输入后用键盘发送键或聊天 App 的发送按钮发送。\n" +
                "Kern 会记住最终发送的回复，作为以后生成的风格参考。", 14, TEXT, false);
        note.setLineSpacing(dp(4), 1f);
        card.addView(note);
    }

    private void buildContextManagement() {
        LinearLayout card = card("上下文管理");
        tvClipCtx = tv("", 13, TEXT, false);
        tvClipCtx.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvClipCtx);

        clipAutoCheck = new CheckBox(this);
        clipAutoCheck.setText("打开键盘时自动收集剪贴板（微信兜底）");
        clipAutoCheck.setTextSize(14);
        clipAutoCheck.setTextColor(TEXT);
        clipAutoCheck.setPadding(0, dp(4), 0, dp(4));
        clipAutoCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                App.prefs(SettingsActivity.this).edit()
                        .putBoolean(ClipboardContext.PREF_AUTO_MERGE, isChecked).apply();
            }
        });
        card.addView(clipAutoCheck);

        TextView note = tv("微信读不到无障碍文本时，每次复制的聊天会累计到这个 App 的剪贴板上下文，下次生成继续使用；选中候选时也会把“我：...”补进去。开启自动收集后，每次打开键盘会把当前剪贴板合并进来；如果复制了敏感/非聊天内容，请关闭该开关。切换联系人/话题时建议手动清空。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, 0, 0, dp(6));
        card.addView(note);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        addChip(row, "清空剪贴板上下文", new Runnable() {
            @Override
            public void run() {
                ClipboardContext.clearAll(SettingsActivity.this);
                refreshClipContext();
                toast("剪贴板上下文已清空");
            }
        });
        card.addView(row);
    }

    private void refreshClipContext() {
        if (tvClipCtx == null) return;
        tvClipCtx.setText("剪贴板累计: " + ClipboardContext.summary(this));
        if (clipAutoCheck != null) {
            clipAutoCheck.setChecked(ClipboardContext.isAutoMerge(this));
        }
    }

    private void buildLocalApi() {
        LinearLayout card = card("本地 API（给 Moss）");
        tvLocalApi = tv("", 13, TEXT, false);
        tvLocalApi.setPadding(0, dp(4), 0, dp(4));
        tvLocalApi.setTextIsSelectable(true);
        card.addView(tvLocalApi);

        tvApiBase = tv("", 13, TEXT, false);
        tvApiBase.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvApiBase.setTextIsSelectable(true);
        addStatusRow(card, tvApiBase, "复制", new Runnable() {
            @Override
            public void run() {
                copyLocalApiValue("Base URL", LocalApiService.baseUrl(SettingsActivity.this));
            }
        });

        tvApiKey = tv("", 13, TEXT, false);
        tvApiKey.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvApiKey.setTextIsSelectable(true);
        addStatusRow(card, tvApiKey, "复制", new Runnable() {
            @Override
            public void run() {
                copyLocalApiValue("API Key", LocalApiService.ensureKey(SettingsActivity.this));
            }
        });

        tvApiModel = tv("", 13, TEXT, false);
        tvApiModel.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvApiModel.setTextIsSelectable(true);
        addStatusRow(card, tvApiModel, "复制", new Runnable() {
            @Override
            public void run() {
                copyLocalApiValue("Model", LocalApiService.apiModelId(SettingsActivity.this));
            }
        });

        TextView note = tv("`GET /v1/models`（复数，标准 OpenAI 路径）返回当前模型。在 Moss 里把 Base URL、API Key、Model 分别填入对应栏；Moss 的 ASR/TTS/超分仍由 Moss 自己处理。只监听 127.0.0.1，不对局域网开放。服务启动后会常驻通知；停止服务后 Moss 的本地 LLM 会断开。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, dp(4), 0, dp(8));
        card.addView(note);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        addChip(row, "启动本地 API", new Runnable() {
            @Override
            public void run() {
                startLocalApi();
            }
        });
        addChip(row, "停止", new Runnable() {
            @Override
            public void run() {
                stopLocalApi();
            }
        });
        card.addView(row);
    }

    private void buildLearning() {
        LinearLayout card = card("持续学习");
        autoCheck = new CheckBox(this);
        autoCheck.setText("打开键盘时自动生成 3 条回复");
        autoCheck.setTextSize(14);
        autoCheck.setTextColor(TEXT);
        autoCheck.setPadding(0, dp(4), 0, dp(4));
        autoCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                App.prefs(SettingsActivity.this).edit().putBoolean("auto_suggest", isChecked).apply();
            }
        });
        card.addView(autoCheck);

        tvLearnCount = tv("", 13, MUTED, false);
        tvLearnCount.setPadding(0, dp(6), 0, dp(4));
        card.addView(tvLearnCount);

        TextView note = tv("你自己输入的回复、编辑后的回复，以及直接采用的 AI 回复，在输入框发送后清空时记为「上下文 → 我的回复」样本，后续生成会检索相似样本作为参考。未发送的草稿不作为采纳样本。候选组分别记录选中、改写或忽略。全部保存在本机 SQLite。\n" +
                "导出 JSONL 后可以在电脑上做 LoRA / 重排器训练，再把新 GGUF/适配器导回手机。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, 0, 0, dp(8));
        card.addView(note);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        addChip(row, "导出样本", new Runnable() {
            @Override
            public void run() {
                exportTrainingData();
            }
        });
        addChip(row, "导出候选组", new Runnable() {
            @Override
            public void run() {
                exportGenerations();
            }
        });
        card.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.END);
        addChip(row2, "清空学习记录", new Runnable() {
            @Override
            public void run() {
                confirmClear();
            }
        });
        card.addView(row2);
    }

    private void buildStorage() {
        LinearLayout card = card("存储与清理");
        tvStorage = tv("", 13, MUTED, false);
        tvStorage.setPadding(0, dp(4), 0, dp(4));
        card.addView(tvStorage);

        TextView note = tv("「清除全部本地数据」会删除：已下载/导入的所有 GGUF、reranker.onnx、聊天快照/样本/候选组、所有设置。\n" +
                "不会删除：导出的 JSONL、你手动导入的原始文件、APK。清除后如果继续使用键盘，会重新采集聊天数据；要彻底清空建议清除后直接卸载。", 12, MUTED, false);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, 0, 0, dp(8));
        card.addView(note);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        addChip(row, "清除全部本地数据", new Runnable() {
            @Override
            public void run() {
                confirmClearAllLocalData();
            }
        });
        card.addView(row);
    }

    private void buildDiagnostics() {
        LinearLayout card = card("诊断");
        tvDiag = tv("", 11, MUTED, false);
        tvDiag.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvDiag.setLineSpacing(dp(2), 1f);
        tvDiag.setTextIsSelectable(true);
        card.addView(tvDiag);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(8), 0, 0);
        addChip(row, "刷新", new Runnable() {
            @Override
            public void run() {
                refreshAll();
            }
        });
        addChip(row, "复制诊断", new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("Kern诊断", buildDiag()));
                    toast("诊断信息已复制");
                } catch (Throwable e) {
                    toast("复制失败");
                }
            }
        });
        card.addView(row);
    }

    private void buildFooter() {
        TextView footer = tv("隐私：默认使用本地模型；启用第三方 API 后，回复所需的上下文和风格样本会发往你配置的服务。\n" +
                "无障碍服务只读取上面列出的 6 个聊天 App 的当前窗口文字，并在你使用Kern键盘时读取。\n" +
                "本版本由 GitHub Actions 构建。", 12, MUTED, false);
        footer.setLineSpacing(dp(2), 1f);
        footer.setPadding(dp(2), dp(6), dp(2), 0);
        root.addView(footer);
    }

    private LinearLayout card(String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(8));
        card.setBackgroundResource(R.drawable.bg_card);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        card.setLayoutParams(lp);
        TextView t = tv(title, 17, TEXT, true);
        t.setPadding(0, 0, 0, dp(6));
        card.addView(t);
        root.addView(card);
        return card;
    }

    private void addStatusRow(LinearLayout card, TextView tv, String chipText, final Runnable click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tv.setLayoutParams(lp);
        row.addView(tv);
        addChip(row, chipText, click);
        card.addView(row);
    }

    private void addChip(LinearLayout row, String text, final Runnable click) {
        TextView chip = tv(text, 13.5f, ACCENT, false);
        chip.setBackgroundResource(R.drawable.bg_chip);
        chip.setPadding(dp(13), dp(7), dp(13), dp(7));
        chip.setClickable(true);
        chip.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                click.run();
            }
        });
        row.addView(chip);
    }

    private TextView tv(String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        return tv;
    }

    private void refreshAll() {
        if (tvIme == null) return;
        boolean imeOn = false;
        boolean selected = false;
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_INPUT_METHODS);
            imeOn = enabled != null && enabled.contains("com.kern.app");
            String def = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            selected = def != null && def.startsWith("com.kern.app");
        } catch (Throwable ignored) {
        }
        tvIme.setText(imeOn ? "① 输入法已启用" : "① 输入法未启用");
        tvPicker.setText(selected ? "② Kern已是当前输入法" : "② 当前不是Kern，需要在任意输入框里切换");
        tvA11y.setText(ChatReaderService.isEnabled(this)
                ? "③ 无障碍已开启，会自动读取聊天" : "③ 无障碍未开启，读不到聊天历史");

        if (ModelManager.defaultModelId(this).isEmpty()) {
            for (ModelManager.Model m : ModelManager.BUILTIN) {
                if (ModelManager.isReady(this, m)) {
                    ModelManager.setDefault(this, m.id);
                    break;
                }
            }
        }

        renderModels();
        refreshRerank();
        refreshReplyStyle();
        refreshClipContext();
        refreshLocalApi();
        refreshRemoteApi();
        refreshStorage();
        tvLearnCount.setText("已记录 " + storeCount() + " 条样本 / " + storeGenerationCount() + " 组候选");
        autoCheck.setChecked(App.autoSuggest(this));
        tvDiag.setText(buildDiag());

        main.removeCallbacks(refreshTask);
        if (anyDownloadRunning()) main.postDelayed(refreshTask, 2000);
    }

    private int storeCount() {
        try {
            return new ChatStore(this).countExamples();
        } catch (Throwable e) {
            return 0;
        }
    }

    private void refreshRerank() {
        if (tvRerank == null) return;
        boolean has = Reranker.hasModel(this);
        boolean enabled = App.prefs(this).getBoolean(Reranker.PREF_ENABLED, false);
        String s = has
                ? "重排模型已导入（" + ModelManager.humanSize(new File(Reranker.modelPath(this)).length()) + "）"
                : "未导入 reranker.onnx";
        if (enabled) s += has ? " · 已启用" : " · 已勾选但未导入";
        if (Reranker.lastError() != null) s += " · " + Reranker.lastError();
        tvRerank.setText(s);
        rerankCheck.setChecked(enabled);
        rerankLowerCheck.setChecked(Reranker.isLowercase(this));
    }

    private void refreshLocalApi() {
        if (tvLocalApi == null) return;
        String id = ModelManager.defaultModelId(this);
        ModelManager.Model m = id.isEmpty() ? null : ModelManager.find(this, id);
        String key = LocalApiService.ensureKey(this);
        StringBuilder sb = new StringBuilder();
        sb.append("状态: ").append(LocalApiService.isRunning() ? "运行中" : "未启动");
        String err = LocalApiService.lastError(this);
        if (err != null && !err.isEmpty()) sb.append('\n').append(err);
        tvLocalApi.setText(sb);
        if (tvApiBase != null) {
            tvApiBase.setText("Base URL: " + LocalApiService.baseUrl(this));
        }
        if (tvApiKey != null) {
            tvApiKey.setText("API Key: " + key);
        }
        if (tvApiModel != null) {
            String model = LocalApiService.apiModelId(this);
            if (m != null) model += "（" + m.name + "）";
            else model += "（当前未选择模型）";
            tvApiModel.setText("Model: " + model);
        }
    }

    private void startLocalApi() {
        if (ModelManager.defaultModelId(this).isEmpty()) {
            toast("请先在「本地模型」下载或选择 GGUF");
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1001);
            }
            Intent intent = new Intent(this, LocalApiService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
            else startService(intent);
            toast("本地 API 启动中");
            main.postDelayed(refreshTask, 600);
        } catch (Throwable e) {
            toast("启动失败: " + e.getMessage());
        }
    }

    private void stopLocalApi() {
        try {
            stopService(new Intent(this, LocalApiService.class));
            toast("本地 API 已停止");
            main.postDelayed(refreshTask, 400);
        } catch (Throwable e) {
            toast("停止失败: " + e.getMessage());
        }
    }

    private void copyLocalApiValue(String label, String value) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Kern " + label, value));
            toast(label + " 已复制");
        } catch (Throwable e) {
            toast("复制失败: " + e.getMessage());
        }
    }

    private void refreshStorage() {
        if (tvStorage == null) return;
        long bytes = dirSize(App.modelsDir(this));
        tvStorage.setText("模型目录 " + ModelManager.humanSize(bytes)
                + " · 样本 " + storeCount() + " 条 / 候选组 " + storeGenerationCount() + " 组");
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) total += dirSize(c);
        }
        return total;
    }

    private int storeGenerationCount() {
        try {
            return new ChatStore(this).countGenerations();
        } catch (Throwable e) {
            return 0;
        }
    }

    private boolean anyDownloadRunning() {
        for (ModelManager.Model m : ModelManager.BUILTIN) {
            if (ModelManager.isReady(this, m)) continue;
            int s = ModelManager.downloadStatus(this, m);
            if (s == DownloadManager.STATUS_RUNNING || s == DownloadManager.STATUS_PENDING) return true;
        }
        return false;
    }

    private void renderModels() {
        if (modelContainer == null) return;
        modelContainer.removeAllViews();
        String current = ModelManager.defaultModelId(this);
        List<ModelManager.Model> list = new ArrayList<>(Arrays.asList(ModelManager.BUILTIN));
        for (ModelManager.Model m : ModelManager.allModels(this)) {
            if (!m.builtIn) list.add(m);
        }
        for (ModelManager.Model m : list) {
            addModelRow(modelContainer, m, current != null && current.equals(m.id));
        }
    }

    private void addModelRow(LinearLayout container, final ModelManager.Model m, boolean current) {
        boolean exists = ModelManager.isReady(this, m);
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setPadding(0, dp(10), 0, dp(10));

        TextView name = tv(m.name, 14.5f, TEXT, true);
        item.addView(name);

        String status;
        if (m.builtIn) {
            int ds = ModelManager.downloadStatus(this, m);
            if (exists) {
                status = "已下载 " + ModelManager.humanSize(ModelManager.fileFor(this, m).length());
            } else if (ds == DownloadManager.STATUS_RUNNING || ds == DownloadManager.STATUS_PENDING) {
                status = "下载中…（通知栏可看进度）";
            } else if (ds == DownloadManager.STATUS_FAILED) {
                status = "下载失败，可重试";
            } else {
                status = "未下载 · " + m.sizeMb + " MB";
            }
        } else {
            status = "本地文件 · " + ModelManager.humanSize(ModelManager.fileFor(this, m).length());
        }
        if (current && exists) status += " · 当前使用";
        TextView info = tv(status, 12, MUTED, false);
        info.setPadding(0, dp(2), 0, dp(4));
        item.addView(info);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        if (exists) {
            if (!current) {
                addChip(row, "使用", new Runnable() {
                    @Override
                    public void run() {
                        ModelManager.setDefault(SettingsActivity.this, m.id);
                        toast("已切换到 " + m.name);
                        refreshAll();
                    }
                });
            }
            addChip(row, "删除", new Runnable() {
                @Override
                public void run() {
                    confirmDelete(m);
                }
            });
        } else if (m.builtIn) {
            addChip(row, "下载", new Runnable() {
                @Override
                public void run() {
                    startDownload(m);
                }
            });
        }
        item.addView(row);
        container.addView(item);

        View divider = new View(this);
        divider.setBackgroundColor(0xFFE9ECF4);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        divider.setLayoutParams(dlp);
        container.addView(divider);
    }

    private void startDownload(ModelManager.Model m) {
        int st = ModelManager.downloadStatus(this, m);
        if (st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PENDING) {
            toast("正在下载中，通知栏可看进度");
            return;
        }
        String err = ModelManager.download(this, m);
        if (err != null) {
            toast(err);
        } else {
            toast("已开始下载（" + m.sizeMb + " MB），完成后通知栏提示");
            main.postDelayed(refreshTask, 1500);
        }
    }

    private void confirmDelete(final ModelManager.Model m) {
        new AlertDialog.Builder(this)
                .setTitle("删除模型？")
                .setMessage(m.name + " 将从手机删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        ModelManager.delete(SettingsActivity.this, m);
                        toast("已删除");
                        refreshAll();
                    }
                }).show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空学习数据？")
                .setMessage("将删除本机记录的所有聊天上下文和回复样本。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        io.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    new ChatStore(SettingsActivity.this).clearAll();
                                } catch (Throwable ignored) {
                                }
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        toast("已清空");
                                        refreshAll();
                                    }
                                });
                            }
                        });
                    }
                }).show();
    }

    private void confirmClearAllLocalData() {
        new AlertDialog.Builder(this)
                .setTitle("清除全部本地数据？")
                .setMessage("将删除：\n• 已下载/导入的所有 GGUF 模型\n• reranker.onnx\n• 聊天快照、样本、候选组\n• 所有设置\n\n" +
                        "不会删除：导出的 JSONL、你手动导入的原始文件、APK。\n" +
                        "清除后如果继续使用键盘，会重新采集聊天数据；要彻底清空建议清除后直接卸载。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除并重置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clearAllLocalData();
                    }
                }).show();
    }

    private void clearAllLocalData() {
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                for (ModelManager.Model m : ModelManager.BUILTIN) {
                    long id = ModelManager.downloadId(this, m);
                    if (id >= 0) {
                        try {
                            dm.remove(id);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        ReplyEngine.get().reset();
        RemoteApi.cancel();
        Reranker.reset();
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    deleteRecursive(App.modelsDir(SettingsActivity.this));
                    new ChatStore(SettingsActivity.this).clearAll();
                    App.prefs(SettingsActivity.this).edit().clear().apply();
                } catch (Throwable ignored) {
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast("已清除全部本地数据；若要彻底清空，请现在卸载 App");
                        if (remoteBaseEdit != null) remoteBaseEdit.setText("");
                        if (remoteKeyEdit != null) remoteKeyEdit.setText("");
                        if (remoteModelEdit != null) remoteModelEdit.setText("");
                        if (remoteCheck != null) remoteCheck.setChecked(false);
                        refreshAll();
                    }
                });
            }
        });
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }

    private void showPicker() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        } catch (Throwable e) {
            toast("无法打开输入法选择");
        }
    }

    private void pickModelFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT);
        } catch (Throwable e) {
            toast("无法打开文件选择器");
        }
    }

    private void pickRerankerFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT_RERANK);
        } catch (Throwable e) {
            toast("无法打开文件选择器");
        }
    }

    private void testReranker() {
        if (!Reranker.hasModel(this)) {
            toast("还没有导入 reranker.onnx");
            return;
        }
        final String ctx = "[{\"mine\":false,\"text\":\"今晚有空吗？\"},{\"mine\":true,\"text\":\"有啊，怎么了\"}]";
        final List<String> cands = Arrays.asList("可以，几点？", "我看看安排", "今晚可能不行");
        toast("正在测试重排…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                final List<String> ordered = Reranker.rank(SettingsActivity.this, ctx, cands);
                final String err = Reranker.lastError();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        String s = "重排结果：" + ordered.get(0) + " / " + ordered.get(1) + " / " + ordered.get(2);
                        if (err != null) s += "（" + err + "）";
                        toast(s);
                    }
                });
            }
        });
    }

    private void exportTrainingData() {
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            String name = "kern_training_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date()) + ".jsonl";
            i.putExtra(Intent.EXTRA_TITLE, name);
            startActivityForResult(i, REQ_EXPORT);
        } catch (Throwable e) {
            toast("无法创建导出文件");
        }
    }

    private void exportGenerations() {
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            String name = "kern_generations_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date()) + ".jsonl";
            i.putExtra(Intent.EXTRA_TITLE, name);
            startActivityForResult(i, REQ_EXPORT_GEN);
        } catch (Throwable e) {
            toast("无法创建导出文件");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQ_EXPORT) {
            doExport(uri);
        } else if (requestCode == REQ_EXPORT_GEN) {
            doExportGenerations(uri);
        } else if (requestCode == REQ_IMPORT) {
            doImport(uri);
        } else if (requestCode == REQ_IMPORT_RERANK) {
            doImportReranker(uri);
        }
    }

    private void doExport(final Uri uri) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                int n = 0;
                try {
                    List<ChatStore.Example> all = new ChatStore(SettingsActivity.this).allExamples();
                    OutputStream os = getContentResolver().openOutputStream(uri, "w");
                    if (os == null) throw new IllegalStateException("无法写入");
                    BufferedWriter w = new BufferedWriter(new OutputStreamWriter(os, "UTF-8"));
                    for (ChatStore.Example e : all) {
                        w.write(e.toJsonLine());
                        w.newLine();
                        n++;
                    }
                    w.flush();
                    w.close();
                } catch (Throwable e) {
                    final String msg = "导出失败：" + e.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast(msg);
                        }
                    });
                    return;
                }
                final int count = n;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast("已导出 " + count + " 条样本");
                    }
                });
            }
        });
    }

    private void doExportGenerations(final Uri uri) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                int n = 0;
                try {
                    List<ChatStore.Generation> all = new ChatStore(SettingsActivity.this).allGenerations();
                    OutputStream os = getContentResolver().openOutputStream(uri, "w");
                    if (os == null) throw new IllegalStateException("无法写入");
                    BufferedWriter w = new BufferedWriter(new OutputStreamWriter(os, "UTF-8"));
                    for (ChatStore.Generation g : all) {
                        w.write(g.toJsonLine());
                        w.newLine();
                        n++;
                    }
                    w.flush();
                    w.close();
                } catch (Throwable e) {
                    final String msg = "导出失败：" + e.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast(msg);
                        }
                    });
                    return;
                }
                final int count = n;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast("已导出 " + count + " 组候选");
                    }
                });
            }
        });
    }

    private void doImport(final Uri uri) {
        final String display = queryName(uri);
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String name = display == null || display.trim().isEmpty() ? "imported.gguf" : display.trim();
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".gguf")) name = name + ".gguf";
                    File dir = App.modelsDir(SettingsActivity.this);
                    File dst = new File(dir, name);
                    int i = 1;
                    while (dst.exists()) {
                        dst = new File(dir, name.replaceAll("\\.gguf$", "_" + i + ".gguf"));
                        i++;
                    }
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new IllegalStateException("无法读取文件");
                    BufferedInputStream bis = new BufferedInputStream(in);
                    BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(dst));
                    byte[] buf = new byte[1024 * 1024];
                    int r;
                    while ((r = bis.read(buf)) > 0) bos.write(buf, 0, r);
                    bos.flush();
                    bos.close();
                    bis.close();
                    final String finalName = dst.getName();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("已导入 " + finalName + "，点「使用」切换");
                            refreshAll();
                        }
                    });
                } catch (Throwable e) {
                    final String msg = "导入失败：" + e.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast(msg);
                        }
                    });
                }
            }
        });
    }

    private void doImportReranker(final Uri uri) {
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    File dst = new File(App.modelsDir(SettingsActivity.this), Reranker.FILE_NAME);
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new IllegalStateException("无法读取文件");
                    BufferedInputStream bis = new BufferedInputStream(in);
                    BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(dst));
                    byte[] buf = new byte[1024 * 1024];
                    int r;
                    while ((r = bis.read(buf)) > 0) bos.write(buf, 0, r);
                    bos.flush();
                    bos.close();
                    bis.close();
                    Reranker.reset();
                    App.prefs(SettingsActivity.this).edit().putBoolean(Reranker.PREF_ENABLED, true).apply();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("已导入 reranker.onnx 并启用候选重排");
                            refreshAll();
                        }
                    });
                } catch (Throwable e) {
                    final String msg = "导入重排模型失败：" + e.getMessage();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast(msg);
                        }
                    });
                }
            }
        });
    }

    private String queryName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private String buildDiag() {
        StringBuilder sb = new StringBuilder();
        String modelId = ModelManager.defaultModelId(this);
        String path = ModelManager.resolvePath(this, modelId);
        sb.append("模型: ").append(path == null ? "未安装" : path).append('\n');
        sb.append("推理: ").append(ReplyEngine.get().isBusy() ? "生成中" : "空闲");
        if (ReplyEngine.get().getError() != null) sb.append(" · ").append(ReplyEngine.get().getError());
        sb.append('\n');
        sb.append("模型目录: ").append(App.modelsDir(this).getAbsolutePath()).append('\n');
        sb.append("无障碍: ").append(ChatReaderService.isEnabled(this) ? "开" : "关").append('\n');
        sb.append("重排: ").append(Reranker.hasModel(this) ? "已导入" : "未导入");
        sb.append(App.prefs(this).getBoolean(Reranker.PREF_ENABLED, false) ? " / 已启用" : " / 未启用");
        if (Reranker.lastError() != null) sb.append(" / ").append(Reranker.lastError());
        sb.append('\n');
        sb.append("学习数据: ").append(storeCount()).append(" 条样本 / ")
                .append(storeGenerationCount()).append(" 组候选\n");
        long ts = App.prefs(this).getLong("debug_capture_ts", 0);
        sb.append("最近抓取: ").append(ts == 0 ? "无" : new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date(ts))).append('\n');
        String cap = App.prefs(this).getString("debug_capture", "");
        if (cap.isEmpty()) cap = "(还没有抓到聊天记录)";
        sb.append(cap);
        String win = App.prefs(this).getString("debug_windows", "");
        if (!win.isEmpty()) sb.append("\n窗口: ").append(win);
        return sb.toString();
    }

    private void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
