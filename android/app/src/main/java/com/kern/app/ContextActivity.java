package com.kern.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Inspect and edit the exact conversation scope from the IME, without adding send buttons. */
public final class ContextActivity extends Activity {
    private ConversationContext.Session session;
    private ChatStore store;
    private LinearLayout root;
    private EditText name, transcript;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new ChatStore(this);
        session = ConversationContext.find(this, state == null ? getIntent().getStringExtra("scope")
                : state.getString("scope"));
        if (session == null) { finish(); return; }
        build();
        if (state != null) {
            name.setText(state.getString("edited_name", session.name));
            transcript.setText(state.getString("edited_context", transcript.getText().toString()));
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("scope", session.key);
        state.putString("edited_name", name.getText().toString());
        state.putString("edited_context", transcript.getText().toString());
        super.onSaveInstanceState(state);
    }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(30));
        scroll.addView(root);
        setContentView(scroll);
        action("‹ 返回聊天", () -> { ConversationContext.selectOnReturn(this, session); finish(); });
        text("当前会话上下文", 23, true);
        text(App.appLabel(session.app) + " · " + session.label() + "\n会话 "
                + session.key.substring(session.key.length() - 8) + " · "
                + ConversationContext.source(this, store, session), 13, false);
        text("这里只使用本会话的上下文和历史回复。联系人名称不等于账号 ID；重新进入聊天默认开新会话，要继续之前的上下文请明确选择已有会话。旧版按 App 共用的数据不会自动带入。", 13, false);
        text("会话备注（例如：工作号 · 小王）", 14, true);
        name = edit(session.name, "可填联系人与账号备注", 1);
        List<ChatStore.Msg> messages = ConversationContext.messages(this, store, session);
        text("本次可用上下文 · " + messages.size() + " 条", 16, true);
        text("每条以「我：」或「对方：」开头，可增删改。保存后将使用编辑内容，自动抓取不会覆盖。只要点「恢复窗口抓取」即可回到实时窗口。", 13, false);
        transcript = edit(ConversationContext.format(messages), "对方：今晚吃什么\n我：都行，你选", 8);
        action("保存当前上下文", () -> {
            if (transcript.length() > 12000) { toast("上下文最多 12000 字"); return; }
            List<ChatStore.Msg> edited = ConversationContext.parseText(transcript.getText().toString());
            if (edited.size() > 40) { toast("最多保留 40 条，请删减后保存"); return; }
            session = ConversationContext.rename(this, session, name.getText().toString());
            ConversationContext.replace(this, session, edited);
            ConversationContext.selectOnReturn(this, session);
            toast("已保存；返回聊天后生成生效");
            build();
        });
        action("将剪贴板内容放入编辑区", () -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
            CharSequence content = clip == null || clip.getItemCount() == 0 ? null
                    : clip.getItemAt(0).coerceToText(this);
            if (content == null || content.length() == 0) { toast("剪贴板没有文本"); return; }
            if (content.length() > 12000) { toast("剪贴板文本过长，请先删减"); return; }
            String old = transcript.getText().toString();
            transcript.setText(old + (old.isEmpty() ? "" : "\n") + content);
            toast("请核对所属会话及说话人，再点保存");
        });
        action("清空当前上下文", () -> new AlertDialog.Builder(this)
                .setMessage("清空本会话上下文，并暂停窗口抓取覆盖；历史学习样本保留。")
                .setNegativeButton("取消", null).setPositiveButton("清空", (dialog, which) -> {
                    ConversationContext.replace(this, session, new java.util.ArrayList<>());
                    ConversationContext.selectOnReturn(this, session);
                    build();
                }).show());
        action("恢复窗口抓取", () -> {
            ConversationContext.useCapture(this, store, session);
            ConversationContext.selectOnReturn(this, session);
            toast("已恢复；返回聊天后重新读取当前窗口");
            build();
        });
        action("开始新会话（不带旧上下文）", () -> {
            ConversationContext.Session fresh = ConversationContext.newSession(this, session.app);
            session = fresh;
            ConversationContext.selectOnReturn(this, session);
            build();
        });
        action("选择已有会话继续", this::chooseSession);
        String prompt = ConversationContext.lastPrompt(this, session);
        text("最近一次生成实际使用的内容", 16, true);
        text(prompt.isEmpty() ? "本会话还没有生成记录。" : prompt, 12, false);
        text("手输、粘贴与学习", 16, true);
        text("不喜欢推荐时，直接在聊天 App 输入框手输或粘贴，再发送即可。Kern 作为当前输入法时可读取这份草稿；检测发送后保存最终版本（最多 6000 字）。只是复制、粘贴但没有发送，不算采纳。密码或隐私输入框不记录。", 13, false);
        List<ChatStore.Example> examples = store.recentExamples(session.key, 5);
        text("本会话最近记录的最终回复 · " + store.countExamples(session.key) + " 条", 15, true);
        if (examples.isEmpty()) text("暂无记录。发送后可回到这里核对；输入框未暴露文本时无法自动学习。", 13, false);
        for (ChatStore.Example example : examples) {
            text(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date(example.ts))
                    + "\n" + example.reply, 14, false);
        }
    }

    private void chooseSession() {
        List<ConversationContext.Session> saved = ConversationContext.saved(this, session.app);
        String[] labels = new String[saved.size()];
        for (int i = 0; i < saved.size(); i++) {
            ConversationContext.Session item = saved.get(i);
            labels[i] = item.label() + " · "
                    + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(item.created))
                    + " · " + item.key.substring(item.key.length() - 6);
        }
        new AlertDialog.Builder(this).setTitle("请核对账号和联系人后选择")
                .setItems(labels, (dialog, which) -> {
                    session = saved.get(which);
                    ConversationContext.selectOnReturn(this, session);
                    build();
                }).setNegativeButton("取消", null).show();
    }

    @Override public void onBackPressed() {
        ConversationContext.selectOnReturn(this, session);
        super.onBackPressed();
    }

    @Override protected void onUserLeaveHint() {
        // Leaving for Home/another app is not a return to the same chat editor.
        ConversationContext.invalidateReturn();
        super.onUserLeaveHint();
    }

    private EditText edit(String value, String hint, int lines) {
        EditText edit = new EditText(this);
        edit.setTextSize(14);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | (lines > 1 ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        edit.setSingleLine(lines == 1);
        edit.setMinLines(lines);
        edit.setMaxLines(lines > 1 ? 15 : 1);
        edit.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        edit.setHint(hint);
        edit.setText(value);
        root.addView(edit, new LinearLayout.LayoutParams(-1, -2));
        return edit;
    }

    private void text(String content, int size, boolean bold) {
        TextView text = new TextView(this);
        text.setText(content);
        text.setTextSize(size);
        text.setTextColor(0xff1d2230);
        text.setTextIsSelectable(true);
        if (bold) text.setTypeface(null, android.graphics.Typeface.BOLD);
        text.setPadding(0, dp(12), 0, dp(8));
        root.addView(text, new ViewGroup.LayoutParams(-1, -2));
    }

    private void action(String label, Runnable action) {
        TextView button = new TextView(this);
        button.setText(label);
        button.setTextSize(15);
        button.setTextColor(0xff4a46bd);
        button.setPadding(dp(8), dp(14), dp(8), dp(14));
        button.setOnClickListener(view -> action.run());
        root.addView(button, new LinearLayout.LayoutParams(-1, -2));
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
