package com.kern.app;

import android.content.Context;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Explicit conversation scopes. A display name alone is not a stable contact/account ID. */
public final class ConversationContext {
    private static final String META = "conversation_meta_";
    private static final String OVERRIDE = "conversation_override_";
    private static final String PROMPT = "conversation_prompt_";
    private static Session active;
    private static String resumeKey;

    public static final class Session {
        public final String key, app, name, title;
        public final long created;
        Session(String key, String app, String name, String title, long created) {
            this.key = key; this.app = app; this.name = name; this.title = title; this.created = created;
        }
        public String label() { return !name.isEmpty() ? name : !title.isEmpty() ? title : "未识别联系人"; }
    }

    private ConversationContext() {}

    public static synchronized Session begin(Context context, String app) {
        if (!App.isTargetApp(app)) return null;
        Session resumed = resumeKey == null ? null : find(context, resumeKey);
        resumeKey = null;
        if (resumed != null && app.equals(resumed.app)) active = resumed;
        else active = create(context, app, "");
        return active;
    }

    private static Session create(Context context, String app, String title) {
        Session session = new Session("conversation-v1:" + app + ":" + UUID.randomUUID(),
                app, "", title, System.currentTimeMillis());
        persist(context, session);
        return session;
    }

    public static synchronized Session newSession(Context context, String app) {
        resumeKey = null;
        active = create(context, app, "");
        return active;
    }

    public static synchronized Session current(String app) {
        return active != null && active.app.equals(app) ? active : null;
    }

    public static synchronized boolean isCurrent(String key) {
        return active != null && active.key.equals(key);
    }

    /** A changed visible title starts a NEW scope, never restores by matching names. */
    public static synchronized Session observeTitle(Context context, String key, String title) {
        if (!isCurrent(key)) return null;
        if (title == null) title = "";
        if (title.equals(active.title)) return active;
        // On the first window observation attach the title to the fresh scope.
        if (!active.title.isEmpty()) active = create(context, active.app, title);
        else {
            active = new Session(active.key, active.app, active.name, title, active.created);
            persist(context, active);
        }
        return active;
    }

    public static synchronized void resumeOnReturn(String key) { resumeKey = key; }

    public static synchronized void selectOnReturn(Context context, Session session) {
        active = session;
        resumeKey = session.key;
    }

    public static synchronized void invalidateReturn() { resumeKey = null; }

    public static synchronized Session rename(Context context, Session session, String name) {
        Session renamed = new Session(session.key, session.app, name.trim(), session.title, session.created);
        persist(context, renamed);
        if (isCurrent(session.key)) active = renamed;
        return renamed;
    }

    private static void persist(Context context, Session session) {
        try {
            JSONObject object = new JSONObject().put("app", session.app).put("name", session.name)
                    .put("title", session.title).put("created", session.created);
            App.prefs(context).edit().putString(META + session.key, object.toString()).apply();
        } catch (Exception e) { throw new IllegalStateException("无法保存会话", e); }
    }

    public static Session find(Context context, String key) {
        if (key == null || !key.startsWith("conversation-v1:")) return null;
        try {
            String raw = App.prefs(context).getString(META + key, "");
            if (raw.isEmpty()) return null;
            JSONObject object = new JSONObject(raw);
            String app = object.optString("app");
            if (!App.isTargetApp(app)) return null;
            return new Session(key, app, object.optString("name"), object.optString("title"),
                    object.optLong("created"));
        } catch (Exception ignored) { return null; }
    }

    public static List<Session> saved(Context context, String app) {
        List<Session> sessions = new ArrayList<>();
        for (String key : App.prefs(context).getAll().keySet()) {
            if (!key.startsWith(META)) continue;
            Session session = find(context, key.substring(META.length()));
            if (session != null && app.equals(session.app)) sessions.add(session);
        }
        Collections.sort(sessions, (a, b) -> Long.compare(b.created, a.created));
        return sessions;
    }

    public static boolean edited(Context context, Session session) {
        return session != null && App.prefs(context).contains(OVERRIDE + session.key);
    }

    public static List<ChatStore.Msg> messages(Context context, ChatStore store, Session session) {
        if (session == null) return new ArrayList<>();
        if (edited(context, session)) {
            return parseJson(App.prefs(context).getString(OVERRIDE + session.key, "[]"));
        }
        List<ChatStore.Msg> snapshot = store.getSnapshot(session.key);
        return snapshot.isEmpty() ? ClipboardContext.load(context, session.key) : snapshot;
    }

    public static void replace(Context context, Session session, List<ChatStore.Msg> messages) {
        App.prefs(context).edit().putString(OVERRIDE + session.key, ChatStore.snapshotJson(messages)).apply();
    }

    public static void useCapture(Context context, ChatStore store, Session session) {
        App.prefs(context).edit().remove(OVERRIDE + session.key).apply();
        store.saveSnapshot(session.key, new ArrayList<>());
        ClipboardContext.clear(context, session.key);
    }

    public static String source(Context context, ChatStore store, Session session) {
        if (session == null) return "无会话";
        if (edited(context, session)) return "手动编辑（自动抓取不会覆盖）";
        return store.getSnapshot(session.key).isEmpty() ? "手动导入" : "当前窗口抓取";
    }

    public static void appendMine(Context context, ChatStore store, Session session, String text) {
        if (session == null) return;
        if (edited(context, session)) {
            List<ChatStore.Msg> messages = messages(context, store, session);
            messages.add(new ChatStore.Msg(true, text, System.currentTimeMillis()));
            while (messages.size() > 40) messages.remove(0);
            replace(context, session, messages);
        } else if (store.getSnapshot(session.key).isEmpty()) {
            List<ChatStore.Msg> messages = ClipboardContext.load(context, session.key);
            messages.add(new ChatStore.Msg(true, text, System.currentTimeMillis()));
            ClipboardContext.merge(context, session.key, messages);
        }
    }

    public static List<ChatStore.Msg> parseJson(String json) {
        List<ChatStore.Msg> messages = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.optJSONObject(i);
                if (object != null && !object.optString("text").trim().isEmpty()) {
                    messages.add(new ChatStore.Msg(object.optBoolean("mine"), object.optString("text"), 0));
                }
            }
        } catch (Exception ignored) {}
        return messages;
    }

    public static String format(List<ChatStore.Msg> messages) {
        StringBuilder text = new StringBuilder();
        for (ChatStore.Msg message : messages) {
            if (text.length() > 0) text.append('\n');
            text.append(message.mine ? "我：" : "对方：").append(message.text.replace("\n", "\n  "));
        }
        return text.toString();
    }

    public static List<ChatStore.Msg> parseText(String text) {
        List<ChatStore.Msg> messages = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.trim().isEmpty()) continue;
            if (line.startsWith("  ") && !messages.isEmpty()) {
                ChatStore.Msg previous = messages.remove(messages.size() - 1);
                messages.add(new ChatStore.Msg(previous.mine, previous.text + "\n" + line.substring(2), 0));
                continue;
            }
            line = line.trim();
            boolean mine = line.startsWith("我：") || line.startsWith("我:");
            int prefix = mine ? 2 : line.startsWith("对方：") || line.startsWith("对方:") ? 3 : 0;
            String content = line.substring(prefix).trim();
            if (!content.isEmpty()) messages.add(new ChatStore.Msg(mine, content, 0));
        }
        return messages;
    }

    public static void savePrompt(Context context, Session session, String prompt) {
        if (session != null) App.prefs(context).edit().putString(PROMPT + session.key, prompt).apply();
    }

    public static String lastPrompt(Context context, Session session) {
        return session == null ? "" : App.prefs(context).getString(PROMPT + session.key, "");
    }

    public static synchronized void clearAll(Context context) {
        android.content.SharedPreferences.Editor edit = App.prefs(context).edit();
        for (String key : App.prefs(context).getAll().keySet()) {
            if (key.startsWith(META) || key.startsWith(OVERRIDE) || key.startsWith(PROMPT)) edit.remove(key);
        }
        edit.apply();
        active = null;
        resumeKey = null;
    }
}
