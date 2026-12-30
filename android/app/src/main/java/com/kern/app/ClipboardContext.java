package com.kern.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-turn clipboard fallback context. One independent buffer per chat app.
 * This is deliberately local-only and only grows when the user actually uses
 * the clipboard fallback in Kern.
 */
public final class ClipboardContext {
    private static final String PREFIX = "clip_ctx_";
    private static final int MAX_MESSAGES = 30;
    public static final String PREF_AUTO_MERGE = "clip_auto_merge";

    private ClipboardContext() {}

    public static boolean isAutoMerge(Context c) {
        return App.prefs(c).getBoolean(PREF_AUTO_MERGE, false);
    }

    public static List<ChatStore.Msg> load(Context c, String app) {
        ArrayList<ChatStore.Msg> out = new ArrayList<>();
        if (app == null || app.isEmpty()) return out;
        try {
            String raw = App.prefs(c).getString(PREFIX + app, "");
            if (raw == null || raw.isEmpty()) return out;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String text = o.optString("text", "").trim();
                if (text.isEmpty()) continue;
                out.add(new ChatStore.Msg(o.optBoolean("mine", false), text, o.optLong("ts", 0)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * Merge a newly copied batch with the existing per-app history.
     * Handles the common cases: incremental copy, full-transcript re-copy, and
     * overlapping tails. Empty batch just returns the existing buffer.
     */
    public static List<ChatStore.Msg> merge(Context c, String app, List<ChatStore.Msg> batch) {
        if (app == null || app.isEmpty()) return batch == null ? new ArrayList<>() : batch;
        List<ChatStore.Msg> old = load(c, app);
        if (batch == null || batch.isEmpty()) return old;
        List<ChatStore.Msg> out;
        if (old.isEmpty()) {
            out = new ArrayList<>(batch);
        } else if (endsWith(old, batch)) {
            out = old;
        } else if (containsContiguous(batch, old)) {
            // The user copied a longer transcript that contains the old buffer.
            out = new ArrayList<>(batch);
        } else if (containsContiguous(old, batch)) {
            out = old;
        } else {
            int overlap = longestSuffixPrefix(old, batch);
            out = new ArrayList<>(old);
            for (int i = overlap; i < batch.size(); i++) out.add(batch.get(i));
        }
        out = tail(out);
        save(c, app, out);
        return out;
    }

    public static void appendMine(Context c, String app, String text) {
        if (app == null || app.isEmpty() || text == null || text.trim().isEmpty()) return;
        List<ChatStore.Msg> list = load(c, app);
        if (list.isEmpty()) return;
        list.add(new ChatStore.Msg(true, text.trim(), System.currentTimeMillis()));
        save(c, app, tail(list));
    }

    public static int count(Context c, String app) {
        return load(c, app).size();
    }

    public static String summary(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            SharedPreferences sp = App.prefs(c);
            for (String key : sp.getAll().keySet()) {
                if (!key.startsWith(PREFIX)) continue;
                String app = key.substring(PREFIX.length());
                int n = count(c, app);
                if (n <= 0) continue;
                if (sb.length() > 0) sb.append(" / ");
                sb.append(App.appLabel(app)).append(" ").append(n).append(" 条");
            }
        } catch (Throwable ignored) {
        }
        return sb.length() == 0 ? "无" : sb.toString();
    }

    public static void clearAll(Context c) {
        try {
            SharedPreferences sp = App.prefs(c);
            SharedPreferences.Editor e = sp.edit();
            for (String key : sp.getAll().keySet()) {
                if (key.startsWith(PREFIX)) e.remove(key);
            }
            e.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void save(Context c, String app, List<ChatStore.Msg> msgs) {
        try {
            JSONArray arr = new JSONArray();
            for (ChatStore.Msg m : msgs) {
                JSONObject o = new JSONObject();
                o.put("mine", m.mine);
                o.put("text", m.text);
                o.put("ts", m.ts);
                arr.put(o);
            }
            App.prefs(c).edit().putString(PREFIX + app, arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private static List<ChatStore.Msg> tail(List<ChatStore.Msg> msgs) {
        if (msgs.size() <= MAX_MESSAGES) return msgs;
        return new ArrayList<>(msgs.subList(msgs.size() - MAX_MESSAGES, msgs.size()));
    }

    private static boolean endsWith(List<ChatStore.Msg> haystack, List<ChatStore.Msg> needle) {
        if (needle.isEmpty() || needle.size() > haystack.size()) return false;
        int offset = haystack.size() - needle.size();
        for (int i = 0; i < needle.size(); i++) {
            if (!same(haystack.get(offset + i), needle.get(i))) return false;
        }
        return true;
    }

    private static boolean containsContiguous(List<ChatStore.Msg> haystack, List<ChatStore.Msg> needle) {
        if (needle.isEmpty()) return false;
        if (needle.size() > haystack.size()) return false;
        for (int start = 0; start + needle.size() <= haystack.size(); start++) {
            boolean ok = true;
            for (int i = 0; i < needle.size(); i++) {
                if (!same(haystack.get(start + i), needle.get(i))) {
                    ok = false;
                    break;
                }
            }
            if (ok) return true;
        }
        return false;
    }

    private static int longestSuffixPrefix(List<ChatStore.Msg> old, List<ChatStore.Msg> batch) {
        int max = Math.min(old.size(), batch.size());
        for (int k = max; k > 0; k--) {
            boolean ok = true;
            for (int i = 0; i < k; i++) {
                if (!same(old.get(old.size() - k + i), batch.get(i))) {
                    ok = false;
                    break;
                }
            }
            if (ok) return k;
        }
        return 0;
    }

    private static boolean same(ChatStore.Msg a, ChatStore.Msg b) {
        return a != null && b != null && a.mine == b.mine
                && a.text != null && a.text.equals(b.text);
    }
}
