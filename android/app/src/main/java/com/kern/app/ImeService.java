package com.kern.app;

import android.content.Context;
import android.content.Intent;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ImeService extends InputMethodService implements KeyboardView.Listener {
    private static final String TAG = "KernIme";
    private static final String WECHAT_PACKAGE = "com.tencent.mm";
    private static volatile ImeService INSTANCE;

    private ChatStore store;
    private PinyinEngine pinyin;
    private ExecutorService io;
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout aiBar;
    private LinearLayout candBar;
    private HorizontalScrollView aiScroll;
    private HorizontalScrollView candScroll;
    private TextView btnAi;
    private TextView tvContext;
    private TextView aiStatusView;
    private KeyboardView keyboard;

    private final StringBuilder composing = new StringBuilder();
    private final List<PinyinEngine.Word> candidates = new ArrayList<>();

    private boolean cnMode = true;
    private boolean shift = false;
    private boolean generating = false;
    private boolean keyboardVisible = false;
    private boolean autoTried = false;
    private int genSeq = 0;
    private long pendingGenId = -1;
    private int pendingSelectedIndex = -1;
    private String pendingSelectedText = null;
    private String activeApp = "";
    private ConversationContext.Session conversation;
    private String pendingScope;
    private String externalDraft;
    private long externalDraftAt;
    private final ReplyDraftTracker draftTracker = new ReplyDraftTracker();
    private EditorInfo currentEditor;
    private String lastInputText = "";
    private String lastCapturedManualText = "";
    private long lastCapturedManualTs = 0;
    private String lastCapturedManualApp = "";
    private String draftContextJson;
    private boolean userDeleting;
    private int editorSession;
    private boolean sending;
    private int sendAttempt;

    private final Runnable inputWatcher = new Runnable() {
        @Override
        public void run() {
            if (!keyboardVisible) return;
            ChatReaderService.refreshIfDue();
            syncConversation();
            String now = currentInputText();
            if (now == null) {
                main.postDelayed(this, 200);
                return;
            }
            String sent = draftTracker.observe(scope(), now, currentContextJson(), composing.length() > 0, userDeleting);
            draftContextJson = draftTracker.context();
            lastInputText = draftTracker.draft();
            if (sent != null) {
                onInputCleared(sent);
                draftTracker.finish();
                draftContextJson = null;
            }
            userDeleting = false;
            main.postDelayed(this, 200);
        }
    };

    private final Runnable autoRunnable = new Runnable() {
        @Override
        public void run() {
            if (!keyboardVisible || generating) return;
            if (!App.autoSuggest(ImeService.this)) return;
            if (aiScroll != null && aiScroll.getVisibility() == View.VISIBLE) return;
            ChatReaderService.refreshNow();
            syncConversation();
            if (contextMessages().isEmpty()) return;
            autoTried = true;
            generate(false);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        store = new ChatStore(this);
        io = Executors.newSingleThreadExecutor();
        pinyin = new PinyinEngine(this);
        pinyin.loadAsync(new Runnable() {
            @Override
            public void run() {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (composing.length() > 0) updateComposing();
                    }
                });
            }
        });
        INSTANCE = this;
    }

    @Override
    public View onCreateInputView() {
        View v = getLayoutInflater().inflate(R.layout.ime_view, null);
        aiBar = v.findViewById(R.id.aiBar);
        candBar = v.findViewById(R.id.candBar);
        aiScroll = v.findViewById(R.id.aiScroll);
        candScroll = v.findViewById(R.id.candScroll);
        btnAi = v.findViewById(R.id.btnAi);
        tvContext = v.findViewById(R.id.tvContext);
        tvContext.setOnClickListener(view -> openContext());
        keyboard = v.findViewById(R.id.keyboard);
        keyboard.setListener(this);
        keyboard.setState(KeyboardView.LAYOUT_QWERTY, false, cnMode ? "中" : "英");
        btnAi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                onAiClicked();
            }
        });
        TextView settings = v.findViewById(R.id.btnSettings);
        settings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                Intent i = new Intent(ImeService.this, SettingsActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }
        });
        updateContextLabel();
        return v;
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        boolean sameEditor = restarting && currentEditor != null && attribute != null
                && currentEditor.fieldId == attribute.fieldId
                && currentEditor.inputType == attribute.inputType
                && currentEditor.imeOptions == attribute.imeOptions
                && java.util.Objects.equals(currentEditor.packageName, attribute.packageName);
        if (sameEditor && keyboardVisible) {
            currentEditor = attribute;
            App.setActiveImePackage(activeApp);
            return;
        }
        editorSession++;
        sending = false;
        draftContextJson = null;
        currentEditor = attribute;
        activeApp = attribute != null && attribute.packageName != null ? attribute.packageName : "";
        App.setActiveImePackage(activeApp);
        conversation = ConversationContext.begin(this, activeApp);
        draftTracker.reset(scope());
        externalDraft = null;

        cancelGeneration();
        finalizePendingGeneration();
        main.removeCallbacks(inputWatcher);
        lastInputText = "";
        composing.setLength(0);
        candidates.clear();
        shift = false;
        autoTried = false;
        if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_QWERTY, false, cnMode ? "中" : "英");
        clearAiBar();
        renderCandidates();
        updateContextLabel();
        ChatReaderService.requestCapture();
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        currentEditor = info;
        keyboardVisible = true;
        updateContextLabel();
        String initial = currentInputText();
        lastInputText = initial == null ? "" : initial;
        draftTracker.remember(scope(), initial, currentContextJson());
        main.removeCallbacks(inputWatcher);
        main.postDelayed(inputWatcher, 500);
        main.removeCallbacks(autoRunnable);
        if (App.autoSuggest(this) && !isSensitive(info)) {
            main.postDelayed(autoRunnable, 1000);
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        main.removeCallbacks(inputWatcher);
        if (keyboardVisible && !lastInputText.isEmpty()) {
            String now = currentInputText();
            if (now != null && now.isEmpty() && !userDeleting && composing.length() == 0) {
                String sent = lastInputText;
                lastInputText = "";
                onInputCleared(sent);
            }
        }
        lastInputText = "";
        keyboardVisible = false;
        main.removeCallbacks(autoRunnable);
        cancelGeneration();
        finalizePendingGeneration();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        App.setActiveImePackage(null);
        super.onFinishInput();
    }

    @Override
    public void onDestroy() {
        INSTANCE = null;
        main.removeCallbacks(inputWatcher);
        main.removeCallbacks(autoRunnable);
        cancelGeneration();
        finalizePendingGeneration();
        if (io != null) io.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    static void onContextUpdated(String pkg) {
        final ImeService s = INSTANCE;
        if (s == null) return;
        s.main.post(new Runnable() {
            @Override
            public void run() {
                if (!pkg.equals(s.activeApp)) return;
                s.syncConversation();
                s.updateContextLabel();
                if (App.autoSuggest(s) && s.keyboardVisible && !s.generating && !s.autoTried
                        && !s.isSensitive(s.currentEditor) && s.aiScroll != null
                        && s.aiScroll.getVisibility() != View.VISIBLE) {
                    s.main.removeCallbacks(s.autoRunnable);
                    s.main.postDelayed(s.autoRunnable, 350);
                }
            }
        });
    }

    static void onConversationResolved(String pkg, String scope) {
        ImeService service = INSTANCE;
        if (service == null || !pkg.equals(service.activeApp)) return;
        service.syncConversation();
    }

    static boolean canReadChat(String pkg) {
        ImeService service = INSTANCE;
        return service != null && service.keyboardVisible && pkg.equals(service.activeApp)
                && !service.isSensitive(service.currentEditor);
    }

    static void onExternalDraftChanged(String pkg, String text) {
        ImeService service = INSTANCE;
        if (service == null || !pkg.equals(service.activeApp) || service.isSensitive(service.currentEditor)) return;
        service.syncConversation();
        service.externalDraft = text.trim();
        service.externalDraftAt = System.currentTimeMillis();
        if (!service.externalDraft.isEmpty() && service.composing.length() == 0) {
            service.lastInputText = service.externalDraft;
            if (service.draftContextJson == null) service.draftContextJson = service.currentContextJson();
            service.draftTracker.remember(service.scope(), service.externalDraft, service.draftContextJson);
        }
    }

    private String scope() { return conversation == null ? "" : conversation.key; }

    private void syncConversation() {
        ConversationContext.Session latest = ConversationContext.current(activeApp);
        if (latest == null) return;
        if (conversation != null && latest.key.equals(conversation.key)) { conversation = latest; return; }
        cancelGeneration();
        finalizePendingGeneration();
        editorSession++;
        sending = false;
        lastInputText = "";
        externalDraft = null;
        draftContextJson = null;
        composing.setLength(0);
        candidates.clear();
        conversation = latest;
        draftTracker.reset(scope());
        autoTried = false;
        clearAiBar();
        renderCandidates();
        updateContextLabel();
    }

    private List<ChatStore.Msg> contextMessages() {
        return ConversationContext.messages(this, store, conversation);
    }

    private void openContext() {
        if (conversation == null || isSensitive(currentEditor)) return;
        cancelGeneration();
        ConversationContext.resumeOnReturn(scope());
        Intent intent = new Intent(this, ContextActivity.class);
        intent.putExtra("scope", scope());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private boolean isSensitive(EditorInfo info) {
        if (info == null) return false;
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        int var = info.inputType & InputType.TYPE_MASK_VARIATION;
        if (cls == InputType.TYPE_CLASS_TEXT && (var == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || var == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || var == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            return true;
        }
        if (cls == InputType.TYPE_CLASS_NUMBER && var == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true;
        return (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0;
    }

    private void updateContextLabel() {
        if (tvContext == null) return;
        String label = conversation == null ? App.appLabel(activeApp) : conversation.label();
        tvContext.setText(label + " · " + contextMessages().size() + " 条 · 查看/编辑 ›");
    }

    private String currentInputText() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return recentExternalDraft();
        try {
            ExtractedText extracted = ic.getExtractedText(new ExtractedTextRequest(), 0);
            if (extracted != null && extracted.text != null && extracted.startOffset == 0) {
                return extracted.text.toString().trim();
            }
            CharSequence before = ic.getTextBeforeCursor(6001, 0);
            CharSequence after = ic.getTextAfterCursor(6001, 0);
            if (before == null || after == null) return recentExternalDraft();
            if (before.length() >= 6001 || after.length() >= 6001) return null;
            String s = (before == null ? "" : before.toString())
                    + (after == null ? "" : after.toString());
            return s.trim();
        } catch (Throwable ignored) {
            return recentExternalDraft();
        }
    }

    private String recentExternalDraft() {
        return externalDraft != null && System.currentTimeMillis() - externalDraftAt < 1500 ? externalDraft : null;
    }

    private boolean hasChatContext() {
        return !contextMessages().isEmpty();
    }

    /** A reply the user actually sent by typing, not one of our candidates. */
    private void captureManualReply(String text, boolean requireChatContext) {
        if (text == null || isSensitive(currentEditor)) return;
        String t = text.trim();
        if (t.isEmpty() || t.length() > 6000) return;
        if (!App.isTargetApp(activeApp) || conversation == null) return;
        if (requireChatContext && conversation.title.isEmpty() && !ConversationContext.edited(this, conversation)
                && !hasChatContext()
                && (draftContextJson == null || "[]".equals(draftContextJson))) return;
        long now = System.currentTimeMillis();
        if (scope().equals(lastCapturedManualApp) && t.equals(lastCapturedManualText)
                && now - lastCapturedManualTs < 2500) return;
        lastCapturedManualApp = scope();
        lastCapturedManualText = t;
        lastCapturedManualTs = now;
        recordExample(t);
        ConversationContext.appendMine(this, store, conversation, t);
        updateContextLabel();
    }

    private void onInputCleared(String sent) {
        if (sent == null) return;
        captureManualReply(sent, !sending);
        finalizeGenerationOnSend(sent);
        draftTracker.finish();
        sending = false;
    }

    private String currentContextJson() {
        return ChatStore.snapshotJson(contextMessages());
    }

    private int resolveSendAction(EditorInfo info) {
        if (info == null) return 0;
        int action = info.imeOptions & EditorInfo.IME_MASK_ACTION;
        if (action == EditorInfo.IME_ACTION_SEND) return action;
        // WeChat reports DONE (and sometimes NONE/UNSPECIFIED) for its multi-line
        // composer, but still accepts an explicit IME_ACTION_SEND request.
        if (WECHAT_PACKAGE.equals(info.packageName)
                && (info.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
                && (action == EditorInfo.IME_ACTION_DONE
                || action == EditorInfo.IME_ACTION_NONE
                || action == EditorInfo.IME_ACTION_UNSPECIFIED)) {
            return EditorInfo.IME_ACTION_SEND;
        }
        return 0;
    }

    private boolean sendCurrentInput() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return false;
        if (composing.length() > 0) {
            commitFirstIfComposing();
            ic = getCurrentInputConnection();
            if (ic == null) return false;
        }
        int action = resolveSendAction(currentEditor);
        if (action == 0) return false;
        try {
            return ic.performEditorAction(action);
        } catch (Throwable e) {
            Log.w(TAG, "sendCurrentInput", e);
            return false;
        }
    }

    /** A send request is learned only after the same editor is observed empty. */
    private void requestSend() {
        if (sending || isSensitive(currentEditor)) return;
        final String startingScope = scope();
        ChatReaderService.refreshNow();
        syncConversation();
        if (!startingScope.equals(scope())) { toast("会话已切换，请重新确认后发送"); return; }
        if (composing.length() > 0) commitFirstIfComposing();
        final String text = currentInputText();
        if (text == null || text.isEmpty()) {
            if (text == null) toast("读取不到当前草稿，无法自动发送");
            return;
        }
        final int session = editorSession;
        final String app = activeApp;
        final String expectedScope = scope();
        final int attempt = ++sendAttempt;
        lastInputText = text;
        if (draftContextJson == null) draftContextJson = currentContextJson();
        sending = true;
        // Wait for the host app to expose its send control after commitText.
        // Retry discovery only; never click twice or mix a click with an editor
        // action after it was dispatched (some hosts send asynchronously).
        trySendControl(text, app, expectedScope, session, attempt, 0);
        main.postDelayed(() -> {
            if (session != editorSession || attempt != sendAttempt || !sending) return;
            String remaining = currentInputText();
            if (remaining != null && remaining.isEmpty()) {
                onInputCleared(text);
                lastInputText = "";
                draftContextJson = null;
            } else if (text.equals(remaining)) {
                toast("未能发送，内容已保留在输入框，可点聊天 App 的发送");
            }
            sending = false;
        }, 2500);
    }

    private void trySendControl(String text, String app, String expectedScope, int session, int attempt, int retry) {
        main.postDelayed(() -> {
            if (session != editorSession || attempt != sendAttempt || !sending
                    || !expectedScope.equals(scope()) || !ConversationContext.isCurrent(expectedScope)) return;
            String remaining = currentInputText();
            if (!text.equals(remaining)) return;
            if (ChatReaderService.sendMessage(app, expectedScope, text)) return;
            if (retry < 2) trySendControl(text, app, expectedScope, session, attempt, retry + 1);
            else if (ConversationContext.isCurrent(expectedScope)) sendCurrentInput();
        }, retry == 0 ? 160 : 300);
    }

    private void rememberDraft() {
        String text = currentInputText();
        if (text == null) return;
        draftTracker.beforeInput(draftContextJson);
        draftTracker.remember(scope(), text, currentContextJson());
        lastInputText = text;
        if (!text.isEmpty() && draftContextJson == null && composing.length() == 0) {
            draftContextJson = currentContextJson();
        }
        if (text.isEmpty()) draftContextJson = null;
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart,
                                  int newSelEnd, int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
                candidatesStart, candidatesEnd);
        if (composing.length() == 0) {
            String text = currentInputText();
            if (text != null && !text.isEmpty()) rememberDraft();
        }
    }

    @Override
    public void onKey(String code) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() == 0 && draftContextJson == null) draftContextJson = currentContextJson();
        draftTracker.beforeInput(draftContextJson);
        userDeleting = false;
        if (code.startsWith("sym:")) {
            commitSymbol(code.substring(4));
            return;
        }
        switch (code) {
            case "BACK":
                if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_QWERTY, shift, cnMode ? "中" : "英");
                return;
            case "DEL":
                doDelete();
                return;
            case "SPACE":
                doSpace();
                return;
            case "ENTER":
                doEnter();
                return;
            case "LANG":
                clearComposing();
                cnMode = !cnMode;
                if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_QWERTY, shift, cnMode ? "中" : "英");
                return;
            case "SHIFT":
                shift = !shift;
                if (keyboard != null) keyboard.setState(keyboard.getKeyboardLayout(), shift, cnMode ? "中" : "英");
                return;
            case "SYM":
                if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_SYMBOLS, false, cnMode ? "中" : "英");
                return;
            case "NUM":
                if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_NUMBERS, false, cnMode ? "中" : "英");
                return;
            case "COMMA":
                commitPunctuation("，", ",");
                return;
            case "PERIOD":
                commitPunctuation("。", ".");
                return;
            default:
                break;
        }
        if (code.length() == 1 && Character.isLetter(code.charAt(0))) {
            if (cnMode) {
                composing.append(code.toLowerCase(Locale.ROOT));
                updateComposing();
            } else {
                String s = shift ? code.toUpperCase(Locale.ROOT) : code;
                ic.commitText(s, 1);
                rememberDraft();
                if (shift) {
                    shift = false;
                    if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_QWERTY, false, cnMode ? "中" : "英");
                }
            }
        } else if (code.length() == 1) {
            commitSymbol(code);
        }
    }

    private void updateComposing() {
        if (candBar == null) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() == 0) {
            ic.setComposingText("", 1);
            ic.finishComposingText();
            candidates.clear();
            renderCandidates();
            return;
        }
        ic.setComposingText(composing.toString(), 1);
        candidates.clear();
        if (pinyin.isReady()) {
            candidates.addAll(pinyin.query(composing.toString(), 16));
        }
        renderCandidates();
    }

    private void renderCandidates() {
        if (candBar == null) return;
        candBar.removeAllViews();
        if (candScroll != null) candScroll.scrollTo(0, 0);
        if (composing.length() == 0) return;
        if (!pinyin.isReady()) {
            addCandHint("拼音词典加载中…");
            return;
        }
        if (candidates.isEmpty()) {
            addCandHint("无候选 · 空格直接上屏");
            return;
        }
        for (int i = 0; i < candidates.size(); i++) {
            final PinyinEngine.Word w = candidates.get(i);
            TextView tv = new TextView(this);
            tv.setText(w.word);
            tv.setTextSize(w.word.length() > 2 ? 18 : 20);
            tv.setTextColor(0xFF1D2230);
            tv.setPadding(dp(13), 0, dp(13), 0);
            tv.setGravity(android.view.Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    commitCandidate(w);
                }
            });
            candBar.addView(tv);
        }
    }

    private void addCandHint(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(13);
        tv.setTextColor(0xFF6B7280);
        tv.setPadding(dp(8), 0, dp(8), 0);
        tv.setGravity(android.view.Gravity.CENTER_VERTICAL);
        candBar.addView(tv);
    }

    private void commitCandidate(PinyinEngine.Word w) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        int consumed = Math.min(w.pinyin.length(), composing.length());
        String remaining = composing.substring(consumed);
        composing.setLength(0);
        candidates.clear();
        ic.commitText(w.word, 1);
        ic.finishComposingText();
        if (!remaining.isEmpty()) {
            composing.append(remaining);
            updateComposing();
        }
        rememberDraft();
        if (shift) {
            shift = false;
            if (keyboard != null) keyboard.setState(keyboard.getKeyboardLayout(), false, cnMode ? "中" : "英");
        }
        renderCandidates();
    }

    private void commitFirstIfComposing() {
        if (composing.length() == 0) return;
        if (!candidates.isEmpty()) {
            commitCandidate(candidates.get(0));
        } else {
            InputConnection ic = getCurrentInputConnection();
            if (ic == null) return;
            String raw = composing.toString();
            composing.setLength(0);
            candidates.clear();
            ic.commitText(raw, 1);
            renderCandidates();
            rememberDraft();
        }
    }

    private void clearComposing() {
        if (composing.length() == 0) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.setComposingText("", 1);
            ic.finishComposingText();
        }
        composing.setLength(0);
        candidates.clear();
        renderCandidates();
        userDeleting = true;
        rememberDraft();
    }

    private void doDelete() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        userDeleting = true;
        if (composing.length() > 0) {
            composing.deleteCharAt(composing.length() - 1);
            updateComposing();
            rememberDraft();
        } else {
            userDeleting = true;
            CharSequence selected = ic.getSelectedText(0);
            if (selected != null && selected.length() > 0) ic.commitText("", 1);
            else ic.deleteSurroundingText(1, 0);
            rememberDraft();
        }
    }

    private void doSpace() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() > 0) {
            commitFirstIfComposing();
        } else {
            ic.commitText(" ", 1);
            rememberDraft();
        }
    }

    private void doEnter() {
        if (App.isTargetApp(activeApp) && !isSensitive(currentEditor)) {
            requestSend();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() > 0) commitFirstIfComposing();
        int action = currentEditor == null ? EditorInfo.IME_ACTION_UNSPECIFIED
                : currentEditor.imeOptions & EditorInfo.IME_MASK_ACTION;
        if (action == EditorInfo.IME_ACTION_UNSPECIFIED || action == EditorInfo.IME_ACTION_NONE) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
        } else ic.performEditorAction(action);
    }

    private void commitPunctuation(String cn, String en) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() > 0) {
            commitFirstIfComposing();
            ic = getCurrentInputConnection();
            if (ic == null) return;
        }
        ic.commitText(cnMode ? cn : en, 1);
        rememberDraft();
    }

    private void commitSymbol(String s) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() > 0) {
            commitFirstIfComposing();
            ic = getCurrentInputConnection();
            if (ic == null) return;
        }
        ic.commitText(s, 1);
        rememberDraft();
        if (keyboard != null) keyboard.setState(KeyboardView.LAYOUT_QWERTY, false, cnMode ? "中" : "英");
    }

    private void recordExample(String reply) {
        if (!App.isTargetApp(activeApp) || conversation == null) return;
        final String ctx = draftContextJson != null ? draftContextJson : currentContextJson();
        final String app = scope();
        final String text = reply;
        io.execute(new Runnable() {
            @Override
            public void run() {
                store.recordExample(app, ctx, text, true);
            }
        });
    }

    /** Close an unsent group without creating a positive training example. */
    private void finalizePendingGeneration() {
        long id = pendingGenId;
        if (id < 0) return;
        int selected = pendingSelectedIndex;
        pendingGenId = -1;
        pendingSelectedIndex = -1;
        pendingSelectedText = null;
        pendingScope = null;
        store.updateGeneration(id, selected, null, "ignored");
    }

    /** On send, distinguish "accepted as-is" from "edited after inserting". */
    private void finalizeGenerationOnSend(String finalText) {
        long id = pendingGenId;
        if (id < 0) return;
        if (!scope().equals(pendingScope)) { finalizePendingGeneration(); return; }
        int selected = pendingSelectedIndex;
        String selectedText = pendingSelectedText;
        pendingGenId = -1;
        pendingSelectedIndex = -1;
        pendingSelectedText = null;
        pendingScope = null;
        if (selected >= 0) {
            if (finalText != null && selectedText != null
                    && !finalText.trim().equals(selectedText.trim())) {
                store.updateGeneration(id, selected, finalText, "edited");
            } else {
                store.updateGeneration(id, selected,
                        finalText != null ? finalText : selectedText, "selected");
            }
        } else {
            store.updateGeneration(id, -1, finalText, "ignored");
        }
    }

    private void onAiClicked() {
        if (generating) {
            cancelGeneration();
            showAiStatus("已取消");
            return;
        }
        generate(true);
    }

    private void cancelGeneration() {
        genSeq++;
        if (!generating) return;
        generating = false;
        ReplyEngine.get().cancel();
        RemoteApi.cancel();
        if (btnAi != null) btnAi.setText("✨ AI 回复");
    }

    private void generate(boolean userTriggered) {
        if (isSensitive(currentEditor)) {
            if (userTriggered) showAiStatus("密码或隐私输入框不使用 AI 回复");
            return;
        }
        ChatReaderService.refreshNow();
        syncConversation();
        if (conversation == null) return;
        // Close the previous group without treating an unsent draft as accepted.
        finalizePendingGeneration();
        final boolean remote = RemoteApi.enabled(this);
        String id = ModelManager.defaultModelId(this);
        String path = ModelManager.resolvePath(this, id);
        if (!remote && path == null) {
            if (userTriggered) showAiStatus("还没有模型：点右上角 ⚙ 下载");
            return;
        }
        if (!remote && ReplyEngine.get().isBusy()) {
            if (userTriggered) showAiStatus("上一轮还在收尾，稍等一下");
            return;
        }
        List<ChatStore.Msg> msgs = contextMessages();
        if (msgs.isEmpty()) {
            if (userTriggered) { showAiStatus("当前会话没有上下文，点右侧「查看/编辑」导入或编辑"); openContext(); }
            return;
        }
        final String contextJson = ChatStore.snapshotJson(msgs);
        final String generationScope = scope();
        List<ChatStore.Example> examples = store.similarExamples(generationScope, contextJson, 3, 80);
        boolean thinking = !remote && ModelManager.isThinking(id);
        final org.json.JSONArray messages = PromptBuilder.messages(msgs, examples, thinking,
                ReplyStyle.current(this),
                App.prefs(this).getString(ReplyStyle.PREF_INSTRUCTION, ""),
                App.prefs(this).getString(ReplyStyle.PREF_EXAMPLES, ""));
        final String prompt = PromptBuilder.chatMl(messages);
        ConversationContext.savePrompt(this, conversation, prompt == null ? "" : prompt);
        if (prompt == null) {
            if (userTriggered) showAiStatus("上下文为空");
            return;
        }
        final int seq = ++genSeq;
        generating = true;
        if (btnAi != null) btnAi.setText("生成中…");
        showAiStatus(remote ? "正在请求第三方 API…" :
                ReplyEngine.get().isLoadedFor(path) ? "正在思考…" : "正在加载模型，首次会慢一些…");
        ReplyEngine.Listener listener = new ReplyEngine.Listener() {
                    @Override
                    public void onStart() {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (seq == genSeq && generating) {
                                    setAiStatus(remote ? "正在请求第三方 API…" : ReplyEngine.get().isLoadedFor(ModelManager.resolvePath(
                                            ImeService.this, ModelManager.defaultModelId(ImeService.this)))
                                            ? "正在思考…" : "正在加载模型，首次会慢一些…");
                                }
                            }
                        });
                    }

                    @Override
                    public void onProgress(final String fullText) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                if (seq != genSeq || !generating) return;
                                String tail = fullText.replace('\n', ' ');
                                if (tail.length() > 90) tail = tail.substring(tail.length() - 90);
                                setAiStatus("生成中… " + tail);
                            }
                        });
                    }

                    @Override
                    public void onDone(final String text, final int code) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                syncConversation();
                                if (seq != genSeq || !generationScope.equals(scope())) return;
                                generating = false;
                                if (btnAi != null) btnAi.setText("✨ AI 回复");
                                if (code == -4) {
                                    showAiStatus("上一轮还没结束，稍等一下再试");
                                    return;
                                }
                                if (code == -3) {
                                    showAiStatus("已取消");
                                    return;
                                }
                                if (code == -2) {
                                    showAiStatus("上下文太长了，先少复制一点对话再试");
                                    return;
                                }
                                if (code != 0) {
                                    String msg = (text == null || text.isEmpty()) ? "生成失败" : text;
                                    if (msg.length() > 80) msg = msg.substring(0, 80);
                                    showAiStatus("生成失败：" + msg);
                                    return;
                                }
                                List<String> cands = PromptBuilder.parseCandidates(text);
                                if (cands.isEmpty()) {
                                    showAiStatus("模型没给出可用候选，再点一次试试");
                                    return;
                                }
                                if (Reranker.isEnabled(ImeService.this)) {
                                    showAiStatus("正在重排候选…");
                                    final List<String> toRank = cands;
                                    io.execute(new Runnable() {
                                        @Override
                                        public void run() {
                                            final List<String> ordered = Reranker.rank(ImeService.this, contextJson, toRank);
                                            main.post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    syncConversation();
                                                    if (seq != genSeq || !generationScope.equals(scope())) return;
                                                    showAiCards(ordered, contextJson);
                                                }
                                            });
                                        }
                                    });
                                } else {
                                    showAiCards(cands, contextJson);
                                }
                            }
                        });
                    }
                };
        if (remote) RemoteApi.submit(this, messages, listener);
        else ReplyEngine.get().submit(path, prompt, 220, 0.8f,
                App.contextSize(this), App.threadCount(this), listener);
    }

    private void clearAiBar() {
        aiStatusView = null;
        if (aiBar != null) aiBar.removeAllViews();
        if (aiScroll != null) aiScroll.setVisibility(View.GONE);
    }

    private void showAiStatus(String s) {
        if (aiBar == null) return;
        aiBar.removeAllViews();
        aiStatusView = new TextView(this);
        aiStatusView.setText(s);
        aiStatusView.setTextSize(14);
        aiStatusView.setTextColor(0xFF4B5563);
        aiStatusView.setPadding(dp(8), dp(8), dp(8), dp(8));
        aiStatusView.setSingleLine(true);
        aiStatusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        aiStatusView.setBackgroundResource(R.drawable.bg_ai_card);
        aiBar.addView(aiStatusView);
        if (aiScroll != null) aiScroll.setVisibility(View.VISIBLE);
    }

    private void setAiStatus(String s) {
        if (aiStatusView != null) {
            aiStatusView.setText(s);
        } else {
            showAiStatus(s);
        }
    }

    private void showAiCards(List<String> cards, String contextJson) {
        if (aiBar == null) return;
        pendingGenId = -1;
        pendingSelectedIndex = -1;
        pendingSelectedText = null;
        pendingScope = scope();
        if (App.isTargetApp(activeApp)) {
            pendingGenId = store.recordGenerationStart(scope(), contextJson, cards);
        }
        aiStatusView = null;
        aiBar.removeAllViews();
        for (int i = 0; i < cards.size(); i++) {
            final int index = i;
            final String s = cards.get(i);
            final String cardScope = scope();
            TextView tv = new TextView(this);
            tv.setText(s);
            tv.setTextSize(15);
            tv.setTextColor(0xFF1D2230);
            tv.setBackgroundResource(R.drawable.bg_ai_card);
            tv.setPadding(dp(12), dp(8), dp(12), dp(8));
            tv.setMaxWidth(dp(260));
            tv.setMaxLines(3);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    insertAi(s, index, true, cardScope);
                }
            });
            tv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View view) {
                    insertAi(s, index, false, cardScope);
                    return true;
                }
            });
            aiBar.addView(tv);
        }
        TextView hint = new TextView(this);
        hint.setText("轻点发送 · 长按编辑");
        hint.setTextSize(11);
        hint.setTextColor(0xFF9AA1AF);
        hint.setPadding(dp(8), dp(8), dp(4), dp(8));
        aiBar.addView(hint);
        if (aiScroll != null) aiScroll.setVisibility(View.VISIBLE);
    }

    private void insertAi(String text, int index, boolean wantSend, String cardScope) {
        ChatReaderService.refreshNow();
        syncConversation();
        if (!cardScope.equals(scope()) || !ConversationContext.isCurrent(cardScope)) {
            toast("会话已切换，请重新生成回复");
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || sending || isSensitive(currentEditor)) return;
        if (draftContextJson == null) draftContextJson = currentContextJson();
        // Treat a recommendation as a complete draft, replacing any old draft.
        // ExtractedText offsets are absolute only when startOffset is zero.
        ic.beginBatchEdit();
        if (composing.length() > 0) {
            ic.setComposingText("", 1);
            ic.finishComposingText();
            composing.setLength(0);
            candidates.clear();
            renderCandidates();
        }
        ExtractedText extracted = ic.getExtractedText(new ExtractedTextRequest(), 0);
        if (extracted != null && extracted.text != null && extracted.startOffset == 0) {
            ic.setSelection(0, extracted.text.length());
        } else {
            CharSequence before = ic.getTextBeforeCursor(10000, 0);
            CharSequence after = ic.getTextAfterCursor(10000, 0);
            if (before == null || after == null) {
                ic.endBatchEdit();
                toast("暂时无法读取输入框，请重新点一下聊天输入框");
                return;
            }
            ic.deleteSurroundingText(before.length(), after.length());
        }
        boolean inserted = ic.commitText(text, 1);
        ic.finishComposingText();
        ic.endBatchEdit();
        if (!inserted) {
            toast("插入失败，请重新点一下聊天输入框");
            return;
        }
        pendingSelectedIndex = index;
        pendingSelectedText = text;
        lastInputText = text;
        draftTracker.remember(scope(), text, draftContextJson);
        clearAiBar();
        if (wantSend) requestSend();
        // Long-press leaves the full draft in the chat editor for normal editing.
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
